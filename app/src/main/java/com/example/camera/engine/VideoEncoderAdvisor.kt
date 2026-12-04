package com.example.camera.engine

import android.content.Context
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build
import android.os.PowerManager
import android.util.Range
import android.util.Size
import com.example.camera.model.CameraDeviceInfo
import com.example.camera.model.VideoBitrateOption
import com.example.camera.model.VideoFormatOption
import kotlin.math.roundToInt

data class ResolvedVideoEncoderConfig(
    val mimeType: String,
    val codecName: String?,
    val isHardwareAccelerated: Boolean,
    val size: Size,
    val targetFps: Int,
    val fpsRange: Range<Int>,
    val bitrateBps: Int,
    val useTenBitProfile: Boolean,
    val isWebm: Boolean,
    val downgradeNote: String? = null
)

object VideoEncoderAdvisor {

    fun findBestHardwareEncoder(
        mimeType: String,
        width: Int,
        height: Int,
        fps: Int
    ): Pair<MediaCodecInfo, Boolean>? {
        return try {
            val list = MediaCodecList(MediaCodecList.REGULAR_CODECS)
            val candidates = list.codecInfos.filter { info ->
                info.isEncoder && info.supportedTypes.any { it.equals(mimeType, ignoreCase = true) }
            }
            if (candidates.isEmpty()) return null

            val sorted = candidates.sortedByDescending { info ->
                var score = 0
                if (isCodecHardwareAccelerated(info)) score += 100
                val caps = runCatching { info.getCapabilitiesForType(mimeType).videoCapabilities }.getOrNull()
                if (caps != null && caps.areSizeAndRateSupported(width, height, fps.toDouble())) {
                    score += 50
                } else if (caps != null && caps.isSizeSupported(width, height)) {
                    score += 15
                }
                score
            }
            val chosen = sorted.first()
            chosen to isCodecHardwareAccelerated(chosen)
        } catch (_: Exception) {
            null
        }
    }

    fun isCodecHardwareAccelerated(info: MediaCodecInfo): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            return info.isHardwareAccelerated && !info.isSoftwareOnly
        }
        val name = info.name.lowercase()
        return !name.startsWith("omx.google.") && !name.startsWith("c2.android.")
    }

    fun maxHardwareEncoderFps(width: Int, height: Int, mimeType: String = MediaFormat.MIMETYPE_VIDEO_HEVC): Int {
        val mimesToCheck = listOf(mimeType, MediaFormat.MIMETYPE_VIDEO_AVC).distinct()
        var bestMax = 0
        for (mime in mimesToCheck) {
            val found = findBestHardwareEncoder(mime, width, height, 60)?.first ?: continue
            val caps = runCatching { found.getCapabilitiesForType(mime).videoCapabilities }.getOrNull() ?: continue
            if (!caps.isSizeSupported(width, height)) continue
            if (caps.areSizeAndRateSupported(width, height, 60.0)) {
                bestMax = maxOf(bestMax, 60)
            } else if (caps.areSizeAndRateSupported(width, height, 30.0)) {
                bestMax = maxOf(bestMax, 30)
            } else {
                bestMax = maxOf(bestMax, 24)
            }
        }
        return if (bestMax > 0) bestMax else 30
    }

    fun resolveVideoConfig(
        info: CameraDeviceInfo,
        desiredWidth: Int,
        desiredHeight: Int,
        desiredFps: Int,
        desiredFormat: VideoFormatOption,
        desiredBitrate: VideoBitrateOption,
        autoFps: Boolean,
        hasActiveTenBitDynamicProfile: Boolean,
        isEfficientHevcToggle: Boolean
    ): ResolvedVideoEncoderConfig {
        val requestedSize = selectClosestCameraVideoSize(info.supportedVideoSizes, desiredWidth, desiredHeight)
        var chosenSize = requestedSize
        var chosenFps = desiredFps
        var downgradeNote: String? = null

        val maxCamFpsAtRequested = info.maxSupportedFpsForSize(requestedSize.width, requestedSize.height)
        if (desiredFps > maxCamFpsAtRequested) {
            // Try matching a 60fps-capable resolution (e.g. 1080p@60) before dropping FPS, or adjust clearly
            val fhd = selectClosestCameraVideoSize(info.supportedVideoSizes, 1920, 1080)
            val maxCamFpsAtFhd = info.maxSupportedFpsForSize(fhd.width, fhd.height)
            if (desiredFps >= 60 && maxCamFpsAtFhd >= 60) {
                chosenSize = fhd
                chosenFps = 60
                downgradeNote = "${requestedSize.height}p capped at ${maxCamFpsAtRequested}fps by hardware — switched to 1080p@60fps"
            } else {
                chosenFps = maxCamFpsAtRequested
                downgradeNote = "Hardware max ${maxCamFpsAtRequested}fps at ${requestedSize.height}p"
            }
        }

        // Resolve MIME cleanly with hardware fallback
        val wantsVp9 = desiredFormat == VideoFormatOption.VP9_WEBM &&
            findBestHardwareEncoder(MediaFormat.MIMETYPE_VIDEO_VP9, chosenSize.width, chosenSize.height, chosenFps) != null
        val wantsAv1 = desiredFormat == VideoFormatOption.AV1_HDR &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
            findBestHardwareEncoder("video/av01", chosenSize.width, chosenSize.height, chosenFps) != null
        val wantsHevc = (!wantsVp9 && !wantsAv1) &&
            (desiredFormat.usesHevc || isEfficientHevcToggle ||
                desiredFormat == VideoFormatOption.AV1_HDR || desiredFormat == VideoFormatOption.VP9_WEBM)

        val candidateMime = when {
            wantsVp9 -> MediaFormat.MIMETYPE_VIDEO_VP9
            wantsAv1 -> "video/av01"
            wantsHevc -> MediaFormat.MIMETYPE_VIDEO_HEVC
            else -> MediaFormat.MIMETYPE_VIDEO_AVC
        }

        var encoderPair = findBestHardwareEncoder(candidateMime, chosenSize.width, chosenSize.height, chosenFps)
        var resolvedMime = candidateMime
        if (encoderPair == null && candidateMime != MediaFormat.MIMETYPE_VIDEO_AVC) {
            resolvedMime = MediaFormat.MIMETYPE_VIDEO_AVC
            encoderPair = findBestHardwareEncoder(resolvedMime, chosenSize.width, chosenSize.height, chosenFps)
        }

        // Verify encoder VideoCapabilities supports chosenSize @ chosenFps
        val videoCaps = encoderPair?.first?.let { codec ->
            runCatching { codec.getCapabilitiesForType(resolvedMime).videoCapabilities }.getOrNull()
        }
        if (videoCaps != null && !videoCaps.areSizeAndRateSupported(chosenSize.width, chosenSize.height, chosenFps.toDouble())) {
            val fhd = selectClosestCameraVideoSize(info.supportedVideoSizes, 1920, 1080)
            if (chosenFps >= 60 &&
                info.maxSupportedFpsForSize(fhd.width, fhd.height) >= 60 &&
                videoCaps.areSizeAndRateSupported(fhd.width, fhd.height, 60.0)
            ) {
                chosenSize = fhd
                chosenFps = 60
                downgradeNote = downgradeNote ?: "Encoder supports 60fps up to 1080p — adjusted to 1080p@60fps"
            } else if (videoCaps.areSizeAndRateSupported(chosenSize.width, chosenSize.height, 30.0)) {
                chosenFps = 30
                downgradeNote = downgradeNote ?: "Encoder capped at 30fps for ${chosenSize.width}×${chosenSize.height}"
            } else if (resolvedMime != MediaFormat.MIMETYPE_VIDEO_AVC) {
                // H.264 HW fallback if HEVC high-rate isn't supported at 60fps
                val avc = findBestHardwareEncoder(MediaFormat.MIMETYPE_VIDEO_AVC, chosenSize.width, chosenSize.height, chosenFps)
                val avcCaps = avc?.first?.let { runCatching { it.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC).videoCapabilities }.getOrNull() }
                if (avc != null && avcCaps?.areSizeAndRateSupported(chosenSize.width, chosenSize.height, chosenFps.toDouble()) == true) {
                    encoderPair = avc
                    resolvedMime = MediaFormat.MIMETYPE_VIDEO_AVC
                }
            }
        }

        val selectedRange = selectAeTargetFpsRange(
            supportedRanges = info.supportedAeFpsRanges,
            desiredFps = chosenFps,
            autoFps = autoFps
        )
        val rawBitrate = if (desiredBitrate.bps > 0) {
            desiredBitrate.bps
        } else {
            recommendedBitrateBps(chosenSize.width, chosenSize.height, chosenFps, resolvedMime)
        }
        val clampedBitrate = videoCaps?.bitrateRange?.let { range ->
            rawBitrate.coerceIn(range.lower, range.upper)
        } ?: rawBitrate

        return ResolvedVideoEncoderConfig(
            mimeType = resolvedMime,
            codecName = encoderPair?.first?.name,
            isHardwareAccelerated = encoderPair?.second == true,
            size = chosenSize,
            targetFps = chosenFps,
            fpsRange = selectedRange,
            bitrateBps = clampedBitrate,
            useTenBitProfile = hasActiveTenBitDynamicProfile &&
                resolvedMime == MediaFormat.MIMETYPE_VIDEO_HEVC &&
                desiredFormat.isHdr10Bit,
            isWebm = wantsVp9,
            downgradeNote = downgradeNote
        )
    }

    internal fun selectAeTargetFpsRange(
        supportedRanges: List<Range<Int>>,
        desiredFps: Int,
        autoFps: Boolean
    ): Range<Int> {
        if (supportedRanges.isEmpty()) return Range(desiredFps, desiredFps)
        return if (!autoFps) {
            // Fixed locked frame rate e.g. [60, 60] guarantees steady frame delivery without dipping to 24-30fps
            supportedRanges.firstOrNull { it.lower == desiredFps && it.upper == desiredFps }
                ?: supportedRanges.filter { it.upper == desiredFps }.maxByOrNull { it.lower }
                ?: supportedRanges.filter { it.upper >= desiredFps }.minByOrNull { it.upper - it.lower }
                ?: supportedRanges.filter { it.upper <= desiredFps }.maxByOrNull { it.upper }
                ?: supportedRanges.first()
        } else {
            supportedRanges.filter { it.upper == desiredFps }.minByOrNull { it.lower }
                ?: supportedRanges.firstOrNull { it.upper <= desiredFps }
                ?: supportedRanges.first()
        }
    }

    internal fun recommendedBitrateBps(width: Int, height: Int, fps: Int, mimeType: String): Int {
        val base = when {
            width >= 3840 && fps >= 60 -> 85_000_000
            width >= 3840 -> 52_000_000
            width >= 1920 && fps >= 60 -> 34_000_000
            width >= 1920 -> 18_000_000
            fps >= 60 -> 18_000_000
            else -> 10_000_000
        }
        return if (mimeType == MediaFormat.MIMETYPE_VIDEO_HEVC) {
            (base * 0.82f).roundToInt()
        } else {
            base
        }
    }

    private fun selectClosestCameraVideoSize(sizes: List<Size>, w: Int, h: Int): Size {
        if (sizes.isEmpty()) return Size(w, h)
        return sizes.firstOrNull { (it.width == w && it.height == h) || (it.width == h && it.height == w) }
            ?: sizes.firstOrNull { it.width <= w && it.height <= h }
            ?: sizes.last()
    }

    fun currentThermalStatusLabel(context: Context): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return "Nominal"
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return "Nominal"
        return when (pm.currentThermalStatus) {
            PowerManager.THERMAL_STATUS_NONE -> "Optimal"
            PowerManager.THERMAL_STATUS_LIGHT -> "Warm (Light)"
            PowerManager.THERMAL_STATUS_MODERATE -> "Moderate Load"
            PowerManager.THERMAL_STATUS_SEVERE,
            PowerManager.THERMAL_STATUS_CRITICAL,
            PowerManager.THERMAL_STATUS_EMERGENCY,
            PowerManager.THERMAL_STATUS_SHUTDOWN -> "Thermal Throttle"
            else -> "Nominal"
        }
    }
}
