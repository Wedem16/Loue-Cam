package com.example.camera.probe

import android.content.Context
import android.graphics.ImageFormat
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.params.DynamicRangeProfiles
import android.hardware.camera2.params.StreamConfigurationMap
import android.media.MediaRecorder
import android.os.Build
import android.util.Range
import android.util.Size
import com.example.camera.engine.VideoEncoderAdvisor
import com.example.camera.model.CameraDeviceInfo
import com.example.camera.model.HardwareLevel
import com.example.camera.model.HighSpeedProfileConfig
import com.example.camera.model.Honor600ReferenceSpecs
import com.example.camera.model.LensFacing
import com.example.camera.model.VideoProfileConfig
import kotlin.math.abs
import kotlin.math.roundToInt

class CameraCapabilityProber(private val context: Context) {

    fun probeAllCameras(): List<CameraDeviceInfo> {
        val manager = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
            ?: return emptyList()

        val ids = try {
            manager.cameraIdList.toList()
        } catch (_: Exception) {
            emptyList()
        }
        val concurrentSets: Set<Set<String>> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                manager.concurrentCameraIds
            } catch (_: Exception) {
                emptySet()
            }
        } else {
            emptySet()
        }

        val rearIds = mutableListOf<String>()
        val results = mutableListOf<CameraDeviceInfo>()

        for (cameraId in ids) {
            val chars = try {
                manager.getCameraCharacteristics(cameraId)
            } catch (_: Exception) {
                continue
            }

            val facingInt = chars.get(CameraCharacteristics.LENS_FACING)
                ?: CameraCharacteristics.LENS_FACING_BACK
            if (facingInt == CameraCharacteristics.LENS_FACING_EXTERNAL) {
                continue
            }
            val facing = if (facingInt == CameraCharacteristics.LENS_FACING_FRONT) {
                LensFacing.FRONT
            } else {
                rearIds.add(cameraId)
                LensFacing.REAR
            }

            val hwLevelInt = chars.get(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL)
            val hardwareLevel = when (hwLevelInt) {
                CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_3 -> HardwareLevel.LEVEL_3
                CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_FULL -> HardwareLevel.FULL
                CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LIMITED -> HardwareLevel.LIMITED
                CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LEGACY -> HardwareLevel.LEGACY
                CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_EXTERNAL -> HardwareLevel.EXTERNAL
                else -> HardwareLevel.UNKNOWN
            }

            val capabilities = chars.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)
                ?.toSet() ?: emptySet()
            val supportsManualSensor = capabilities.contains(
                CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR
            )
            val supportsManualPost = capabilities.contains(
                CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_POST_PROCESSING
            )
            val supportsRawCap = capabilities.contains(
                CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_RAW
            )
            val supportsHighSpeedCap = capabilities.contains(
                CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_CONSTRAINED_HIGH_SPEED_VIDEO
            )

            val supportsTenBitHdr = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                capabilities.contains(
                    CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_DYNAMIC_RANGE_TEN_BIT
                )
            } else {
                false
            }
            val dynamicRangeProfiles = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && supportsTenBitHdr) {
                chars.get(CameraCharacteristics.REQUEST_AVAILABLE_DYNAMIC_RANGE_PROFILES)
                    ?.supportedProfiles
                    ?.toList()
                    ?: listOf(DynamicRangeProfiles.STANDARD)
            } else {
                emptyList()
            }

            val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            val standardJpegSizes = map?.getOutputSizes(ImageFormat.JPEG)?.toList().orEmpty()
            val highResJpegSizes = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                map?.getHighResolutionOutputSizes(ImageFormat.JPEG)?.toList().orEmpty()
            } else {
                emptyList()
            }
            val allJpegSizes = (standardJpegSizes + highResJpegSizes)
                .distinctBy { "${it.width}x${it.height}" }
                .sortedByDescending { it.width.toLong() * it.height.toLong() }

            val rawSizes = map?.getOutputSizes(ImageFormat.RAW_SENSOR)?.toList().orEmpty()
                .sortedByDescending { it.width.toLong() * it.height.toLong() }
            val supportsHeicPhoto = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && map != null) {
                try {
                    map.isOutputSupportedFor(ImageFormat.HEIC) &&
                        !map.getOutputSizes(ImageFormat.HEIC).isNullOrEmpty()
                } catch (_: Exception) {
                    false
                }
            } else {
                false
            }
            val previewSizes = map?.getOutputSizes(SurfaceTexture::class.java)?.toList().orEmpty()
                .sortedByDescending { it.width.toLong() * it.height.toLong() }

            val sensorArraySize = chars.get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE)
            val maxJpegPixels = allJpegSizes.firstOrNull()?.let { it.width.toLong() * it.height.toLong() } ?: 0L
            val sensorPixels = sensorArraySize?.let { it.width.toLong() * it.height.toLong() } ?: maxJpegPixels
            val reportedMp = (maxOf(maxJpegPixels, sensorPixels) / 1_000_000.0)

            val binnedSize = selectBinnedPhotoSize(standardJpegSizes, facing)
            val fullResSize = selectFullResPhotoSize(allJpegSizes, binnedSize)

            val aeFpsRanges = chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
                ?.toList()
                .orEmpty()
                .sortedByDescending { it.upper }

            val videoSizes = map?.getOutputSizes(MediaRecorder::class.java)?.toList().orEmpty()
                .sortedByDescending { it.width.toLong() * it.height.toLong() }

            val previewMaxFpsBySize = computePreviewMaxFpsBySize(map, previewSizes, aeFpsRanges)
            val videoFpsBySize = computeSupportedFpsBySize(map, videoSizes, previewSizes, previewMaxFpsBySize, aeFpsRanges)
            val videoProfiles = buildSupportedVideoProfiles(videoSizes, aeFpsRanges, videoFpsBySize)
            val (rawVideoSize, maxRawVideoFps) = computeRawVideoCapability(
                map = map,
                supportsRaw = supportsRawCap,
                rawSizes = rawSizes,
                aeFpsRanges = aeFpsRanges
            )
            val highSpeedProfiles = if (supportsHighSpeedCap && map != null) {
                buildSupportedHighSpeedProfiles(map)
            } else {
                emptyList()
            }

            val apertures = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_APERTURES)
            val focalLengths = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)
            val aperture = apertures?.firstOrNull()
            val focalLengthMm = focalLengths?.firstOrNull()

            val oisModes = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION)
            val hasOisHardware = oisModes?.any {
                it != CameraCharacteristics.LENS_OPTICAL_STABILIZATION_MODE_OFF
            } == true
            val stabModes = chars.get(CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES)
                ?.toList().orEmpty()

            // Rear camera flash only
            val flashAvailable = (facing == LensFacing.REAR) &&
                (chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true)

            val physicalIds = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                chars.physicalCameraIds.toList()
            } else {
                emptyList()
            }

            val maxDigitalZoom = (chars.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM) ?: 1f)
                .coerceAtLeast(1f)
            val zoomRatioRange = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val range = chars.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)
                if (range != null) range.lower..range.upper else 1f..maxDigitalZoom
            } else {
                1f..maxDigitalZoom
            }

            val evRange = chars.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE)
                ?: Range(0, 0)
            val evStep = chars.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP)?.toFloat() ?: 0f

            // Compute exact horizontal & vertical optical view angles (FOV) from physical sensor size & focal length
            val physSize = chars.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
            val (hFovDeg, vFovDeg) = if (physSize != null && focalLengthMm != null && focalLengthMm > 0f) {
                val h = Math.toDegrees(2.0 * kotlin.math.atan((physSize.width / (2.0 * focalLengthMm)))).toFloat()
                val v = Math.toDegrees(2.0 * kotlin.math.atan((physSize.height / (2.0 * focalLengthMm)))).toFloat()
                h to v
            } else {
                0f to 0f
            }
            val tonemapMaxPoints = (chars.get(CameraCharacteristics.TONEMAP_MAX_CURVE_POINTS) ?: 64).coerceAtLeast(16)
            val faceDetectModes = chars.get(CameraCharacteristics.STATISTICS_INFO_AVAILABLE_FACE_DETECT_MODES)
                ?.toList().orEmpty()
            val maxFaceCount = chars.get(CameraCharacteristics.STATISTICS_INFO_MAX_FACE_COUNT) ?: 0
            val supportsFaceDetect = maxFaceCount > 0 && faceDetectModes.any {
                it != CameraCharacteristics.STATISTICS_FACE_DETECT_MODE_OFF
            }
            val sceneModes = chars.get(CameraCharacteristics.CONTROL_AVAILABLE_SCENE_MODES)
                ?.toList().orEmpty()
            val awbModes = chars.get(CameraCharacteristics.CONTROL_AWB_AVAILABLE_MODES)
                ?.toList().orEmpty()
            val afModes = chars.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)
                ?.toList().orEmpty()
            val aeModes = chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_MODES)
                ?.toList().orEmpty()

            val lensBadge = deriveZoomBadge(facing, focalLengthMm, rearIds.indexOf(cameraId))
            val lensTitle = deriveLensTitle(facing, lensBadge, aperture, focalLengthMm)

            results.add(
                CameraDeviceInfo(
                    cameraId = cameraId,
                    facing = facing,
                    hardwareLevel = hardwareLevel,
                    isLevel3Supported = hardwareLevel == HardwareLevel.LEVEL_3,
                    lensTitle = lensTitle,
                    zoomBadge = lensBadge,
                    sensorOrientationDeg = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90,
                    physicalCameraIds = physicalIds,
                    sensorPixelArray = sensorArraySize,
                    reportedMegapixels = reportedMp,
                    aperture = aperture,
                    focalLengthMm = focalLengthMm,
                    hasFlash = flashAvailable,
                    hasOisHardwareReported = hasOisHardware,
                    supportsManualSensor = supportsManualSensor,
                    supportsManualPostProcessing = supportsManualPost,
                    supportsRawDng = supportsRawCap && rawSizes.isNotEmpty(),
                    supportsHeicPhoto = supportsHeicPhoto,
                    supportsConstrainedHighSpeed = supportsHighSpeedCap && highSpeedProfiles.isNotEmpty(),
                    supportsTenBitHdrVideo = supportsTenBitHdr,
                    supportsConcurrentDualCamera = concurrentSets.any { it.contains(cameraId) && it.size >= 2 },
                    supportedDynamicRangeProfiles = dynamicRangeProfiles,
                    binnedPhotoSize = binnedSize,
                    fullResPhotoSize = fullResSize,
                    supportedJpegSizes = allJpegSizes,
                    supportedRawSizes = rawSizes,
                    supportedPreviewSizes = previewSizes,
                    supportedVideoSizes = videoSizes,
                    supportedAeFpsRanges = aeFpsRanges,
                    supportedVideoProfiles = videoProfiles,
                    supportedHighSpeedProfiles = highSpeedProfiles,
                    supportedVideoFpsBySize = videoFpsBySize,
                    supportedPreviewMaxFpsBySize = previewMaxFpsBySize,
                    rawVideoSize = rawVideoSize,
                    maxRawVideoFps = maxRawVideoFps,
                    availableVideoStabilizationModes = stabModes,
                    isoRange = chars.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE),
                    exposureTimeRangeNs = chars.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE),
                    minFocusDistance = chars.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f,
                    maxDigitalZoom = maxDigitalZoom,
                    zoomRatioRange = zoomRatioRange,
                    exposureCompRange = evRange,
                    exposureCompStep = evStep,
                    referenceSpec = if (facing == LensFacing.REAR) {
                        Honor600ReferenceSpecs.REAR_SPEC
                    } else {
                        Honor600ReferenceSpecs.FRONT_SPEC
                    },
                    horizontalViewAngleDeg = hFovDeg,
                    verticalViewAngleDeg = vFovDeg,
                    tonemapMaxCurvePoints = tonemapMaxPoints,
                    supportsFaceDetection = supportsFaceDetect,
                    maxFaceCount = maxFaceCount,
                    availableFaceDetectModes = faceDetectModes,
                    availableSceneModes = sceneModes,
                    availableAwbModes = awbModes,
                    availableAfModes = afModes,
                    availableAeModes = aeModes
                )
            )
        }

        return results.sortedWith(
            compareBy<CameraDeviceInfo> { it.facing != LensFacing.REAR }
                .thenBy { it.cameraId.toIntOrNull() ?: Int.MAX_VALUE }
        )
    }

    private fun selectBinnedPhotoSize(standardSizes: List<Size>, facing: LensFacing): Size? {
        if (standardSizes.isEmpty()) return null
        val targetPixels = if (facing == LensFacing.REAR) 12_400_000L else 12_500_000L
        val standardCandidates = standardSizes.filter {
            val px = it.width.toLong() * it.height.toLong()
            px in 1_000_000L..20_000_000L
        }
        val pool = standardCandidates.ifEmpty { standardSizes }
        return pool.minByOrNull { abs(it.width.toLong() * it.height.toLong() - targetPixels) }
    }

    private fun selectFullResPhotoSize(allSizes: List<Size>, binnedSize: Size?): Size? {
        val largest = allSizes.firstOrNull() ?: return null
        val largestPx = largest.width.toLong() * largest.height.toLong()
        val binnedPx = binnedSize?.let { it.width.toLong() * it.height.toLong() } ?: 0L
        return if (largestPx > (binnedPx * 1.5).toLong() && largestPx >= 24_000_000L) {
            largest
        } else {
            null
        }
    }

    private fun computePreviewMaxFpsBySize(
        map: StreamConfigurationMap?,
        previewSizes: List<Size>,
        aeFpsRanges: List<Range<Int>>
    ): Map<String, Int> {
        val aeMaxFps = aeFpsRanges.maxOfOrNull { it.upper } ?: 30
        val out = linkedMapOf<String, Int>()
        for (sz in previewSizes) {
            val minDurNs = runCatching {
                map?.getOutputMinFrameDuration(SurfaceTexture::class.java, sz) ?: 0L
            }.getOrDefault(0L)
            val fpsCap = if (minDurNs > 0L) {
                val rawFps = (1_000_000_000.0 / minDurNs.toDouble()).roundToInt()
                if (rawFps >= 56) 60 else rawFps
            } else {
                aeMaxFps
            }
            out["${sz.width}x${sz.height}"] = minOf(aeMaxFps, fpsCap)
        }
        return out
    }

    private fun computeRawVideoCapability(
        map: StreamConfigurationMap?,
        supportsRaw: Boolean,
        rawSizes: List<Size>,
        aeFpsRanges: List<Range<Int>>
    ): Pair<Size?, Int> {
        if (!supportsRaw || rawSizes.isEmpty()) return null to 0
        // Prefer a 16:9 or 4:3 RAW_SENSOR size >= 1920px wide with lowest pixel count for sustained DNG frame rate
        val preferred = rawSizes
            .filter { it.width >= 1920 && it.height >= 1080 }
            .minByOrNull { it.width.toLong() * it.height.toLong() }
            ?: rawSizes.minByOrNull { it.width.toLong() * it.height.toLong() }
            ?: rawSizes.first()
        val aeMaxFps = aeFpsRanges.maxOfOrNull { it.upper } ?: 30
        val minDurNs = runCatching {
            map?.getOutputMinFrameDuration(ImageFormat.RAW_SENSOR, preferred) ?: 0L
        }.getOrDefault(0L)
        val stallDurNs = runCatching {
            map?.getOutputStallDuration(ImageFormat.RAW_SENSOR, preferred) ?: 0L
        }.getOrDefault(0L)
        val effectiveFrameNs = maxOf(minDurNs, stallDurNs)
        val sensorRawFps = if (effectiveFrameNs > 0L) {
            (1_000_000_000.0 / effectiveFrameNs.toDouble()).roundToInt().coerceIn(5, 30)
        } else {
            minOf(aeMaxFps, 24)
        }
        return preferred to minOf(aeMaxFps, sensorRawFps).coerceIn(5, 30)
    }

    private fun computeSupportedFpsBySize(
        map: StreamConfigurationMap?,
        videoSizes: List<Size>,
        previewSizes: List<Size>,
        previewMaxFpsBySize: Map<String, Int>,
        aeFpsRanges: List<Range<Int>>
    ): Map<String, List<Int>> {
        val aeMaxFps = aeFpsRanges.maxOfOrNull { it.upper } ?: 30
        val has60FpsAeRange = aeFpsRanges.any { it.upper >= 60 }
        val targets = listOf(
            Size(3840, 2160),
            Size(3840, 1644),
            Size(2560, 1440),
            Size(2560, 1080),
            Size(1920, 1080),
            Size(1280, 720)
        )
        val out = linkedMapOf<String, List<Int>>()
        for (target in targets) {
            val matched = findMatchingVideoSize(videoSizes, target.width, target.height) ?: continue
            val minDurNs = runCatching {
                map?.getOutputMinFrameDuration(MediaRecorder::class.java, matched) ?: 0L
            }.getOrDefault(0L)
            val sensorFpsCap = if (minDurNs > 0L) {
                (1_000_000_000.0 / minDurNs.toDouble()).roundToInt()
            } else {
                aeMaxFps
            }
            // Verify a synchronized Preview (SurfaceTexture) stream exists that can ALSO sustain 60fps
            val targetAspect = matched.width.toFloat() / matched.height.coerceAtLeast(1).toFloat()
            val previewFpsCapForAspect = previewSizes
                .filter { p ->
                    val pAspect = p.width.toFloat() / p.height.coerceAtLeast(1).toFloat()
                    abs(pAspect - targetAspect) <= 0.12f && p.width <= matched.width && p.width <= 1920
                }
                .maxOfOrNull { p -> previewMaxFpsBySize["${p.width}x${p.height}"] ?: 30 }
                ?: aeMaxFps
            val encoderFpsCap = VideoEncoderAdvisor.maxHardwareEncoderFps(matched.width, matched.height)
            // Tolerate small sensor jitter around 16.7ms (56fps+ counts as 60fps capable)
            val normalizedCamCap = if (sensorFpsCap >= 56) 60 else sensorFpsCap
            val effectiveMax = minOf(aeMaxFps, normalizedCamCap, previewFpsCapForAspect, encoderFpsCap)
            val fpsOptions = buildList {
                if (aeFpsRanges.any { it.upper >= 24 } || effectiveMax >= 24) add(24)
                add(30)
                if (effectiveMax >= 60 && has60FpsAeRange) add(60)
            }.distinct()
            out["${matched.width}x${matched.height}"] = fpsOptions
        }
        return out
    }

    private fun buildSupportedVideoProfiles(
        videoSizes: List<Size>,
        aeFpsRanges: List<Range<Int>>,
        videoFpsBySize: Map<String, List<Int>>
    ): List<VideoProfileConfig> {
        val profiles = mutableListOf<VideoProfileConfig>()
        val maxStandardFpsRange = aeFpsRanges.firstOrNull { it.upper <= 30 }
            ?: aeFpsRanges.minByOrNull { it.upper }
            ?: Range(30, 30)

        val range60 = aeFpsRanges.firstOrNull { it.lower == 60 && it.upper == 60 }
            ?: aeFpsRanges.filter { it.upper == 60 }.maxByOrNull { it.lower }
            ?: aeFpsRanges.firstOrNull { it.upper >= 60 }

        val range30 = aeFpsRanges.firstOrNull { it.lower == 30 && it.upper == 30 }
            ?: aeFpsRanges.firstOrNull { it.upper == 30 }
            ?: maxStandardFpsRange

        // 4K @ verified hardware FPS
        findMatchingVideoSize(videoSizes, 3840, 2160)?.let { uhdSize ->
            val supportedAt4k = videoFpsBySize["${uhdSize.width}x${uhdSize.height}"].orEmpty()
            if (supportedAt4k.contains(60) && range60 != null) {
                profiles.add(
                    VideoProfileConfig(
                        id = "4k_60",
                        label = "4K · 60",
                        size = uhdSize,
                        targetFps = 60,
                        fpsRange = range60
                    )
                )
            }
            profiles.add(
                VideoProfileConfig(
                    id = "4k_${range30.upper}",
                    label = "4K · ${range30.upper}",
                    size = uhdSize,
                    targetFps = range30.upper,
                    fpsRange = range30,
                    isDefault = false
                )
            )
        }

        // 1080p @ 60fps default (when verified by StreamConfigurationMap & VideoCapabilities)
        findMatchingVideoSize(videoSizes, 1920, 1080)?.let { fhdSize ->
            val supportedAtFhd = videoFpsBySize["${fhdSize.width}x${fhdSize.height}"].orEmpty()
            val can60 = supportedAtFhd.contains(60) && range60 != null
            val fpsRange = if (can60) range60!! else range30
            val fpsVal = fpsRange.upper.coerceAtMost(60)
            profiles.add(
                VideoProfileConfig(
                    id = "1080p_$fpsVal",
                    label = "1080P · $fpsVal",
                    size = fhdSize,
                    targetFps = fpsVal,
                    fpsRange = fpsRange,
                    isDefault = true
                )
            )
            if (can60 && range30.upper != fpsVal) {
                profiles.add(
                    VideoProfileConfig(
                        id = "1080p_${range30.upper}",
                        label = "1080P · ${range30.upper}",
                        size = fhdSize,
                        targetFps = range30.upper,
                        fpsRange = range30
                    )
                )
            }
        }

        // 720p @ 60fps
        findMatchingVideoSize(videoSizes, 1280, 720)?.let { hdSize ->
            val supportedAtHd = videoFpsBySize["${hdSize.width}x${hdSize.height}"].orEmpty()
            val can60 = supportedAtHd.contains(60) && range60 != null
            val fpsRange = if (can60) range60!! else range30
            val fpsVal = fpsRange.upper.coerceAtMost(60)
            profiles.add(
                VideoProfileConfig(
                    id = "720p_$fpsVal",
                    label = "720P · $fpsVal",
                    size = hdSize,
                    targetFps = fpsVal,
                    fpsRange = fpsRange
                )
            )
        }

        if (profiles.isEmpty() && videoSizes.isNotEmpty()) {
            val best = videoSizes.firstOrNull { it.width <= 1920 } ?: videoSizes.first()
            profiles.add(
                VideoProfileConfig(
                    id = "${best.width}x${best.height}_${range30.upper}",
                    label = "${best.height}P · ${range30.upper}",
                    size = best,
                    targetFps = range30.upper,
                    fpsRange = range30,
                    isDefault = true
                )
            )
        }

        return profiles
    }

    private fun buildSupportedHighSpeedProfiles(map: StreamConfigurationMap): List<HighSpeedProfileConfig> {
        val highSpeedSizes = try {
            map.highSpeedVideoSizes?.toList().orEmpty()
        } catch (_: Exception) {
            emptyList()
        }
        if (highSpeedSizes.isEmpty()) return emptyList()

        val result = mutableListOf<HighSpeedProfileConfig>()
        val targetFpsList = listOf(120, 240)
        for (targetFps in targetFpsList) {
            var bestSize: Size? = null
            var bestRange: Range<Int>? = null
            for (size in highSpeedSizes.sortedByDescending { it.width.toLong() * it.height.toLong() }) {
                val ranges = try {
                    map.getHighSpeedVideoFpsRangesFor(size)?.toList().orEmpty()
                } catch (_: Exception) {
                    emptyList()
                }
                val match = ranges.firstOrNull { it.upper == targetFps }
                    ?: ranges.firstOrNull { it.upper >= targetFps }
                if (match != null) {
                    bestSize = size
                    bestRange = match
                    break
                }
            }
            if (bestSize != null && bestRange != null) {
                result.add(
                    HighSpeedProfileConfig(
                        id = "hs_${bestSize.height}p_$targetFps",
                        label = "${bestSize.height}P · ${bestRange.upper}fps",
                        size = bestSize,
                        targetFps = bestRange.upper,
                        fpsRange = bestRange
                    )
                )
            }
        }
        return result
    }

    private fun findMatchingVideoSize(sizes: List<Size>, w: Int, h: Int): Size? {
        return sizes.firstOrNull { it.width == w && it.height == h }
            ?: sizes.firstOrNull { it.width == h && it.height == w }
    }

    private fun deriveZoomBadge(facing: LensFacing, focalLengthMm: Float?, rearIndex: Int): String {
        if (facing == LensFacing.FRONT) return "1x"
        if (rearIndex == 0) return "1x"
        val fl = focalLengthMm ?: return "L${rearIndex + 1}"
        return when {
            fl < 2.8f -> "0.7"
            fl > 8.0f -> "4"
            else -> "${((fl / 5.0f) * 10f).roundToInt() / 10f}"
        }
    }

    private fun deriveLensTitle(
        facing: LensFacing,
        badge: String,
        aperture: Float?,
        focalLengthMm: Float?
    ): String {
        val apertureStr = aperture?.let { "f/$it" } ?: if (facing == LensFacing.REAR) "f/1.9" else "f/2.0"
        return if (facing == LensFacing.REAR) {
            val focalStr = focalLengthMm?.let { String.format("%.1fmm", it) } ?: "23mm eq."
            "$badge Rear ($focalStr · $apertureStr)"
        } else {
            "Front ($apertureStr · 21mm eq.)"
        }
    }
}
