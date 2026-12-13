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

data class VerifiedProfileLevel(
    val profile: Int,
    val level: Int
)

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
    val isAllIntraRawFallback: Boolean = false,
    val downgradeNote: String? = null
) {
    val resolutionShortLabel: String
        get() = when {
            size.width >= 3840 || size.height >= 3840 -> "4K"
            size.width >= 1920 || size.height >= 1920 -> "1080P"
            size.width >= 1280 || size.height >= 1280 -> "720P"
            else -> "${minOf(size.width, size.height)}P"
        }
}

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

        val isAllIntraRawFallback = desiredFormat.isRawVideo

        // Resolve MIME cleanly with hardware fallback
        val wantsVp9 = desiredFormat == VideoFormatOption.VP9_WEBM &&
            findBestHardwareEncoder(MediaFormat.MIMETYPE_VIDEO_VP9, chosenSize.width, chosenSize.height, chosenFps) != null
        val wantsAv1 = desiredFormat == VideoFormatOption.AV1_HDR &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
            findBestHardwareEncoder("video/av01", chosenSize.width, chosenSize.height, chosenFps) != null
        val wantsHevc = (!wantsVp9 && !wantsAv1) &&
            (desiredFormat.usesHevc || isAllIntraRawFallback || isEfficientHevcToggle ||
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
        var videoCaps = encoderPair?.first?.let { codec ->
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
                    videoCaps = avcCaps
                }
            }
        }

        // Ensure chosenSize is strictly supported/aligned for VideoCapabilities so MediaCodec::configure never fails BAD_VALUE
        if (videoCaps != null && !videoCaps.isSizeSupported(chosenSize.width, chosenSize.height)) {
            chosenSize = selectSupportedVideoSizeForCaps(videoCaps, chosenSize, info.supportedVideoSizes)
            val fallbackRates = runCatching { videoCaps.getSupportedFrameRatesFor(chosenSize.width, chosenSize.height) }.getOrNull()
            if (fallbackRates != null && chosenFps.toDouble() > fallbackRates.upper) {
                chosenFps = fallbackRates.upper.toInt().coerceIn(15, 60)
            }
        }

        val selectedRange = selectAeTargetFpsRange(
            supportedRanges = info.supportedAeFpsRanges,
            desiredFps = chosenFps,
            autoFps = autoFps
        )
        // Never report targetFps higher than the hardware AE range upper bound
        if (selectedRange.upper < chosenFps) {
            chosenFps = selectedRange.upper
            downgradeNote = downgradeNote ?: "Sensor AE FPS range capped at ${selectedRange.upper}fps"
        }

        val rawBitrate = when {
            isAllIntraRawFallback -> {
                val rawProBase = if (chosenSize.width >= 3840) 100_000_000 else 55_000_000
                if (desiredBitrate.bps > rawProBase) desiredBitrate.bps else rawProBase
            }
            desiredBitrate.bps > 0 -> desiredBitrate.bps
            else -> recommendedBitrateBps(chosenSize.width, chosenSize.height, chosenFps, resolvedMime)
        }
        val clampedBitrate = videoCaps?.bitrateRange?.let { range ->
            rawBitrate.coerceIn(range.lower, range.upper)
        } ?: rawBitrate

        val codecCaps = encoderPair?.first?.let { codec ->
            runCatching { codec.getCapabilitiesForType(resolvedMime) }.getOrNull()
        }
        val allowTenBit = hasActiveTenBitDynamicProfile &&
            resolvedMime == MediaFormat.MIMETYPE_VIDEO_HEVC &&
            (desiredFormat.isHdr10Bit || isAllIntraRawFallback) &&
            findSupportedProfileLevel(
                codecCaps,
                resolvedMime,
                useTenBitProfile = true
            ) != null

        return ResolvedVideoEncoderConfig(
            mimeType = resolvedMime,
            codecName = encoderPair?.first?.name,
            isHardwareAccelerated = encoderPair?.second == true,
            size = chosenSize,
            targetFps = chosenFps,
            fpsRange = selectedRange,
            bitrateBps = clampedBitrate,
            useTenBitProfile = allowTenBit,
            isWebm = wantsVp9,
            isAllIntraRawFallback = isAllIntraRawFallback,
            downgradeNote = downgradeNote
        )
    }

    internal fun findSupportedProfileLevel(
        codecCaps: MediaCodecInfo.CodecCapabilities?,
        mimeType: String,
        useTenBitProfile: Boolean
    ): VerifiedProfileLevel? {
        if (codecCaps == null) return null
        val levels = codecCaps.profileLevels ?: return null
        if (levels.isEmpty()) return null

        val preferredProfiles: List<Int> = when {
            useTenBitProfile && mimeType == MediaFormat.MIMETYPE_VIDEO_HEVC && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O -> {
                listOfNotNull(
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10HDR10Plus else null,
                    MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10HDR10,
                    MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10
                )
            }
            mimeType == MediaFormat.MIMETYPE_VIDEO_HEVC -> {
                listOf(MediaCodecInfo.CodecProfileLevel.HEVCProfileMain)
            }
            mimeType == MediaFormat.MIMETYPE_VIDEO_AVC -> {
                listOf(
                    MediaCodecInfo.CodecProfileLevel.AVCProfileHigh,
                    MediaCodecInfo.CodecProfileLevel.AVCProfileMain,
                    MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline
                )
            }
            else -> emptyList()
        }

        for (targetProfile in preferredProfiles) {
            val best = levels.filter { it.profile == targetProfile && it.level > 0 }
                .maxByOrNull { it.level }
            if (best != null) {
                return VerifiedProfileLevel(profile = best.profile, level = best.level)
            }
        }
        return null
    }

    internal fun supportsLowLatency(codecCaps: MediaCodecInfo.CodecCapabilities?): Boolean {
        if (codecCaps == null) return false
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
            runCatching { codecCaps.isFeatureSupported(MediaCodecInfo.CodecCapabilities.FEATURE_LowLatency) }
                .getOrDefault(false)
    }

    internal fun alignDimensionsForCodec(
        width: Int,
        height: Int,
        widthAlignment: Int,
        heightAlignment: Int,
        minWidth: Int,
        maxWidth: Int,
        minHeight: Int,
        maxHeight: Int
    ): Size {
        val wAlign = widthAlignment.coerceAtLeast(2)
        val hAlign = heightAlignment.coerceAtLeast(2)
        val safeMinW = minWidth.coerceAtLeast(wAlign)
        val safeMaxW = maxWidth.coerceAtLeast(safeMinW)
        val safeMinH = minHeight.coerceAtLeast(hAlign)
        val safeMaxH = maxHeight.coerceAtLeast(safeMinH)

        val clampedW = width.coerceIn(safeMinW, safeMaxW)
        val clampedH = height.coerceIn(safeMinH, safeMaxH)
        var alignedW = (clampedW / wAlign) * wAlign
        if (alignedW < safeMinW) {
            alignedW = ((safeMinW + wAlign - 1) / wAlign) * wAlign
        }
        var alignedH = (clampedH / hAlign) * hAlign
        if (alignedH < safeMinH) {
            alignedH = ((safeMinH + hAlign - 1) / hAlign) * hAlign
        }
        return Size(alignedW.coerceIn(safeMinW, safeMaxW), alignedH.coerceIn(safeMinH, safeMaxH))
    }

    private fun selectSupportedVideoSizeForCaps(
        videoCaps: MediaCodecInfo.VideoCapabilities,
        target: Size,
        cameraSizes: List<Size>
    ): Size {
        val candidates = buildList {
            add(target)
            addAll(cameraSizes.sortedByDescending { it.width * it.height })
            add(Size(1920, 1080))
            add(Size(1280, 720))
            add(Size(640, 480))
        }
        for (cand in candidates) {
            if (videoCaps.isSizeSupported(cand.width, cand.height)) {
                return cand
            }
            val aligned = alignDimensionsForCodec(
                width = cand.width,
                height = cand.height,
                widthAlignment = videoCaps.widthAlignment,
                heightAlignment = videoCaps.heightAlignment,
                minWidth = videoCaps.supportedWidths.lower,
                maxWidth = videoCaps.supportedWidths.upper,
                minHeight = videoCaps.supportedHeights.lower,
                maxHeight = videoCaps.supportedHeights.upper
            )
            if (videoCaps.isSizeSupported(aligned.width, aligned.height)) {
                return aligned
            }
        }
        return alignDimensionsForCodec(
            width = target.width,
            height = target.height,
            widthAlignment = videoCaps.widthAlignment,
            heightAlignment = videoCaps.heightAlignment,
            minWidth = videoCaps.supportedWidths.lower,
            maxWidth = videoCaps.supportedWidths.upper,
            minHeight = videoCaps.supportedHeights.lower,
            maxHeight = videoCaps.supportedHeights.upper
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

    @Volatile private var cachedThermalLabel: String = "Nominal"
    @Volatile private var lastThermalCheckMs: Long = 0L

    fun currentThermalStatusLabel(context: Context): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return "Nominal"
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastThermalCheckMs < 5000L && lastThermalCheckMs > 0L) {
            return cachedThermalLabel
        }
        lastThermalCheckMs = now
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return cachedThermalLabel
        cachedThermalLabel = when (pm.currentThermalStatus) {
            PowerManager.THERMAL_STATUS_NONE -> "Optimal"
            PowerManager.THERMAL_STATUS_LIGHT -> "Warm (Light)"
            PowerManager.THERMAL_STATUS_MODERATE -> "Moderate Load"
            PowerManager.THERMAL_STATUS_SEVERE,
            PowerManager.THERMAL_STATUS_CRITICAL,
            PowerManager.THERMAL_STATUS_EMERGENCY,
            PowerManager.THERMAL_STATUS_SHUTDOWN -> "Thermal Throttle"
            else -> "Nominal"
        }
        return cachedThermalLabel
    }
}
