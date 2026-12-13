package com.example.camera.model

import android.hardware.camera2.CameraMetadata
import android.net.Uri
import android.util.Range
import android.util.Size

enum class HardwareLevel(val label: String) {
    LEVEL_3("LEVEL 3"),
    FULL("FULL"),
    LIMITED("LIMITED"),
    LEGACY("LEGACY"),
    EXTERNAL("EXTERNAL"),
    UNKNOWN("UNKNOWN")
}

enum class LensFacing(val label: String) {
    REAR("Rear"),
    FRONT("Front")
}

enum class CameraMode(val label: String) {
    NIGHT("NIGHT"),
    PORTRAIT("PORTRAIT"),
    PHOTO("PHOTO"),
    VIDEO("VIDEO"),
    PRO("PRO"),
    MORE("MORE")
}

enum class MoreSubMode(val label: String) {
    NONE("NONE"),
    MULTI_VIDEO("MULTI-VIDEO"),
    SLOW_MO("SLOW-MO"),
    PANORAMA("PANORAMA"),
    TIME_LAPSE("TIME-LAPSE"),
    UNDERWATER("UNDERWATER"),
    SUPER_MACRO("SUPER MACRO"),
    HIGH_RES("HIGH-RES"),
    SCAN_DOCUMENT("SCAN DOCUMENT")
}

enum class FlashMode(val label: String) {
    OFF("Off"),
    AUTO("Auto"),
    ON("On"),
    RED_EYE("Red-Eye"),
    TORCH("Torch")
}

enum class FocusModeOption(
    val shortLabel: String,
    val label: String,
    val camera2AfMode: Int
) {
    CONTINUOUS_PICTURE("AF-C", "Continuous Picture", CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE),
    CONTINUOUS_VIDEO("AF-V", "Continuous Video", CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_VIDEO),
    AUTO("AF-S", "Single Auto", CameraMetadata.CONTROL_AF_MODE_AUTO),
    MACRO("Macro", "Macro Close-up", CameraMetadata.CONTROL_AF_MODE_MACRO),
    INFINITY("Inf ∞", "Infinity Focus", CameraMetadata.CONTROL_AF_MODE_OFF),
    LOCKED("AF-L", "Focus Locked", CameraMetadata.CONTROL_AF_MODE_OFF),
    EDOF("EDOF", "Extended Depth", CameraMetadata.CONTROL_AF_MODE_EDOF),
    MANUAL("MF", "Manual Focus", CameraMetadata.CONTROL_AF_MODE_OFF)
}

enum class WhiteBalancePreset(
    val shortLabel: String,
    val label: String,
    val camera2AwbMode: Int
) {
    AUTO("AWB", "Auto", CameraMetadata.CONTROL_AWB_MODE_AUTO),
    MANUAL("Kelvin", "Manual (1000–15000K)", CameraMetadata.CONTROL_AWB_MODE_OFF),
    INCANDESCENT("Incan", "Incandescent", CameraMetadata.CONTROL_AWB_MODE_INCANDESCENT),
    FLUORESCENT("Fluor", "Fluorescent", CameraMetadata.CONTROL_AWB_MODE_FLUORESCENT),
    WARM_FLUORESCENT("W-Flr", "Warm Fluorescent", CameraMetadata.CONTROL_AWB_MODE_WARM_FLUORESCENT),
    DAYLIGHT("Day", "Daylight", CameraMetadata.CONTROL_AWB_MODE_DAYLIGHT),
    CLOUDY_DAYLIGHT("Cloudy", "Cloudy Daylight", CameraMetadata.CONTROL_AWB_MODE_CLOUDY_DAYLIGHT),
    TWILIGHT("Twil", "Twilight", CameraMetadata.CONTROL_AWB_MODE_TWILIGHT),
    SHADE("Shade", "Shade", CameraMetadata.CONTROL_AWB_MODE_SHADE)
}

enum class CameraSceneMode(
    val label: String,
    val shortLabel: String,
    val camera2SceneMode: Int
) {
    AUTO("Auto", "AUTO", CameraMetadata.CONTROL_SCENE_MODE_DISABLED),
    ACTION("Action", "ACTN", CameraMetadata.CONTROL_SCENE_MODE_ACTION),
    PORTRAIT("Portrait", "PORT", CameraMetadata.CONTROL_SCENE_MODE_PORTRAIT),
    LANDSCAPE("Landscape", "LAND", CameraMetadata.CONTROL_SCENE_MODE_LANDSCAPE),
    NIGHT("Night", "NGHT", CameraMetadata.CONTROL_SCENE_MODE_NIGHT),
    NIGHT_PORTRAIT("Night Portrait", "N-PT", CameraMetadata.CONTROL_SCENE_MODE_NIGHT_PORTRAIT),
    THEATRE("Theatre", "THTR", CameraMetadata.CONTROL_SCENE_MODE_THEATRE),
    BEACH("Beach", "BCH", CameraMetadata.CONTROL_SCENE_MODE_BEACH),
    SNOW("Snow", "SNOW", CameraMetadata.CONTROL_SCENE_MODE_SNOW),
    SUNSET("Sunset", "SNST", CameraMetadata.CONTROL_SCENE_MODE_SUNSET),
    FIREWORKS("Fireworks", "FWRK", CameraMetadata.CONTROL_SCENE_MODE_FIREWORKS),
    SPORTS("Sports", "SPRT", CameraMetadata.CONTROL_SCENE_MODE_SPORTS),
    PARTY("Party", "PRTY", CameraMetadata.CONTROL_SCENE_MODE_PARTY),
    CANDLELIGHT("Candlelight", "CNDL", CameraMetadata.CONTROL_SCENE_MODE_CANDLELIGHT)
}

data class DetectedFaceBox(
    val id: Int,
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val score: Int
)

enum class GridOverlayType(val label: String) {
    NONE("Off"),
    THIRDS("3×3"),
    GOLDEN("Golden"),
    CROSSHAIR("Cross")
}

enum class AspectRatioOption(val label: String, val ratio: Float) {
    RATIO_4_3("4:3", 4f / 3f),
    RATIO_16_9("16:9", 16f / 9f),
    RATIO_1_1("1:1", 1f),
    RATIO_FULL("Full", 20f / 9f)
}

enum class NightSkyDenoiseMode(val label: String, val description: String) {
    AUTO("Auto", "Automatically cleans high-ISO sky noise & hot pixels in Night Mode or starry dark skies"),
    ON("On", "Always apply star-preserving AI sky denoising on low-light & night captures"),
    OFF("Off", "Keep raw sensor grain & dark sky pixels unprocessed")
}

enum class VideoResolutionOption(val label: String, val shortLabel: String, val width: Int, val height: Int) {
    UHD_4K("4K UHD (3840×2160)", "4K", 3840, 2160),
    UHD_4K_CINE("4K Cinema 21:9 (3840×1644)", "4K 21:9", 3840, 1644),
    QHD_1440("2K QHD (2560×1440)", "2K QHD", 2560, 1440),
    FHD_CINE("2K Cinema 21:9 (2560×1080)", "2K 21:9", 2560, 1080),
    FHD_1080("1080p FHD (1920×1080)", "1080P", 1920, 1080),
    HD_720("720p HD (1280×720)", "720P", 1280, 720)
}

enum class VideoFpsOption(val fps: Int, val label: String) {
    FPS_24(24, "24 fps"),
    FPS_30(30, "30 fps"),
    FPS_60(60, "60 fps")
}

enum class VideoFormatOption(
    val label: String,
    val shortLabel: String,
    val description: String,
    val usesHevc: Boolean,
    val isHdr10Bit: Boolean,
    val isWebm: Boolean = false,
    val isRawVideo: Boolean = false
) {
    RAW_DNG_VIDEO(
        label = "RAW Video (16-bit CinemaDNG)",
        shortLabel = "RAW .DNG",
        description = "Genuine 16-bit Bayer .DNG frame sequence + PCM WAV audio in Documents/Optic600_RAW",
        usesHevc = false,
        isHdr10Bit = false,
        isRawVideo = true
    ),
    DOLBY_VISION_HDR(
        label = "Dolby Vision HDR",
        shortLabel = "Dolby HDR",
        description = "10-bit Dolby Vision dynamic metadata HDR (HEVC)",
        usesHevc = true,
        isHdr10Bit = true
    ),
    HDR10_PLUS(
        label = "HDR10+ (10-bit)",
        shortLabel = "HDR10+",
        description = "10-bit PQ dynamic tone mapping (HEVC)",
        usesHevc = true,
        isHdr10Bit = true
    ),
    HDR10_STATIC(
        label = "HDR10 (PQ 10-bit)",
        shortLabel = "HDR10",
        description = "10-bit SMPTE ST 2084 static HDR (HEVC)",
        usesHevc = true,
        isHdr10Bit = true
    ),
    HLG10_HDR(
        label = "HLG10 HDR",
        shortLabel = "HLG10",
        description = "10-bit Hybrid Log-Gamma broadcast HDR (HEVC)",
        usesHevc = true,
        isHdr10Bit = true
    ),
    LOG_CINE_10BIT(
        label = "LOG Cinema (10-bit)",
        shortLabel = "LOG 10-bit",
        description = "Flat wide-gamut 10-bit HEVC log curve for color grading",
        usesHevc = true,
        isHdr10Bit = true
    ),
    AV1_HDR(
        label = "AV1 (10-bit High Efficiency)",
        shortLabel = "AV1",
        description = "Next-gen royalty-free AV1 codec (falls back to HEVC if unsupported)",
        usesHevc = false,
        isHdr10Bit = true
    ),
    VP9_WEBM(
        label = "VP9 (WebM)",
        shortLabel = "VP9 WebM",
        description = "Open-standard WebM container with VP9 video",
        usesHevc = false,
        isHdr10Bit = false,
        isWebm = true
    ),
    HEVC_STANDARD(
        label = "HEVC (H.265)",
        shortLabel = "HEVC",
        description = "Efficient format · ~35% smaller file size",
        usesHevc = true,
        isHdr10Bit = false
    ),
    H264_HIGH(
        label = "H.264 High Profile",
        shortLabel = "AVC High",
        description = "High-profile H.264 MP4 for desktop editing compatibility",
        usesHevc = false,
        isHdr10Bit = false
    ),
    H264_AVC(
        label = "H.264 (AVC Standard)",
        shortLabel = "H.264",
        description = "Universal SDR compatibility across all players",
        usesHevc = false,
        isHdr10Bit = false
    )
}

enum class VideoBitrateOption(val label: String, val shortLabel: String, val bps: Int) {
    AUTO("Auto (Adaptive)", "Auto", 0),
    MBPS_200("200 Mbps (Cinema Max)", "200M", 200_000_000),
    MBPS_150("150 Mbps (Pro Master)", "150M", 150_000_000),
    MBPS_100("100 Mbps (Master)", "100M", 100_000_000),
    MBPS_60("60 Mbps (High)", "60M", 60_000_000),
    MBPS_35("35 Mbps (Balanced)", "35M", 35_000_000),
    MBPS_15("15 Mbps (Compact)", "15M", 15_000_000)
}

enum class CameraFilter(val label: String, val swatchHex: Long) {
    ORIGINAL("Original", 0xFFD9DCE0),
    KODAK_PORTRA("Portra 400", 0xFFE8B48A),
    FUJI_VELVIA("Velvia 50", 0xFF39A97E),
    CINE_TEAL_ORANGE("Teal & Orange", 0xFF2EA8B8),
    LEICA_MONOCHROM("Leica Mono", 0xFF9EA4AD),
    KODAK_GOLD("Gold 200", 0xFFF2BC57),
    CYBER_NEON("Cyberpunk", 0xFFD946EF),
    BLEACH_BYPASS("Bleach", 0xFF7D8590),
    VINTAGE_70S("70s Retro", 0xFFC88B52),
    NORDIC_COOL("Nordic Cold", 0xFF6B9AC4),
    AMBER("Honor Amber", 0xFFF7A900),
    MOONLIGHT("Moonlight", 0xFF4F6DF5),
    PASTEL_SOFT("Soft Pastel", 0xFFE5A4B4),
    VIVID("Vivid", 0xFFFF6B4A),
    CINEMA("Cinema", 0xFF5690A8),
    NOIR("Noir", 0xFF454950)
}

enum class CameraLogProfile(
    val label: String,
    val shortLabel: String,
    val description: String,
    val chromaRetention: Float,
    val swatchHex: Long
) {
    NONE(
        label = "Standard (Rec.709)",
        shortLabel = "REC.709",
        description = "Standard contrast curve ready for sharing",
        chromaRetention = 1.0f,
        swatchHex = 0xFF9EA4AD
    ),
    APPLE_LOG(
        label = "Apple Log (iPhone Pro)",
        shortLabel = "Apple Log",
        description = "Wide-latitude iPhone Pro logarithmic curve preserving 14+ stops",
        chromaRetention = 0.78f,
        swatchHex = 0xFFE5A93C
    ),
    HONOR_MAGIC_LOG(
        label = "HONOR Magic-Log",
        shortLabel = "Magic-Log",
        description = "HONOR flat wide-gamut curve for clean highlight roll-off",
        chromaRetention = 0.82f,
        swatchHex = 0xFFF7A900
    ),
    SONY_SLOG3(
        label = "Sony S-Log3 Cine",
        shortLabel = "S-Log3",
        description = "Cinema flat log curve with deep shadow latitude",
        chromaRetention = 0.74f,
        swatchHex = 0xFF56B4E9
    ),
    ARRI_LOGC4(
        label = "ARRI LogC4 Film",
        shortLabel = "LogC4",
        description = "Filmic log response with balanced midtones and highlights",
        chromaRetention = 0.76f,
        swatchHex = 0xFF7FD1AE
    ),
    CANON_CLOG2(
        label = "Canon C-Log2",
        shortLabel = "C-Log2",
        description = "Organic cinema log with skin-accurate color gradation",
        chromaRetention = 0.80f,
        swatchHex = 0xFFEC7A62
    ),
    HLG_LOG(
        label = "Hybrid Log-Gamma (HLG)",
        shortLabel = "HLG",
        description = "Broadcast HDR curve compatible across SDR and HDR displays",
        chromaRetention = 0.94f,
        swatchHex = 0xFF9B8CFF
    )
}

enum class PhotoFormatOption(
    val label: String,
    val shortLabel: String,
    val description: String,
    val mimeType: String,
    val extension: String,
    val needsRaw: Boolean = false
) {
    JPEG_STANDARD(
        label = "JPEG (Standard 94%)",
        shortLabel = "JPG",
        description = "Fast universal JPEG with natural tonal balance",
        mimeType = "image/jpeg",
        extension = "jpg"
    ),
    JPEG_MAX(
        label = "JPEG Ultra (100% Quality)",
        shortLabel = "JPG 100%",
        description = "Minimal compression JPEG preserving full sensor micro-detail",
        mimeType = "image/jpeg",
        extension = "jpg"
    ),
    PNG_LOSSLESS(
        label = "PNG Lossless (Uncompressed)",
        shortLabel = "PNG",
        description = "Lossless 24-bit RGB with zero JPEG compression artifacts",
        mimeType = "image/png",
        extension = "png"
    ),
    WEBP_LOSSLESS(
        label = "WebP Lossless",
        shortLabel = "WebP-L",
        description = "Lossless WebP archival format (~26% smaller than PNG)",
        mimeType = "image/webp",
        extension = "webp"
    ),
    WEBP_HIGH(
        label = "WebP High Efficiency (92%)",
        shortLabel = "WebP",
        description = "Modern high-efficiency photo format for crisp detail",
        mimeType = "image/webp",
        extension = "webp"
    ),
    HEIC_HIGH_EFFICIENCY(
        label = "HEIF / HEIC",
        shortLabel = "HEIC",
        description = "Hardware HEIF photo stream (falls back to WebP if unsupported)",
        mimeType = "image/heic",
        extension = "heic"
    ),
    RAW_DNG(
        label = "RAW (DNG 16-bit)",
        shortLabel = "RAW",
        description = "Unprocessed Bayer sensor DNG for desktop grading (JPG if unsupported)",
        mimeType = "image/x-adobe-dng",
        extension = "dng",
        needsRaw = true
    ),
    RAW_PLUS_JPEG(
        label = "RAW + JPEG",
        shortLabel = "RAW+JPG",
        description = "Simultaneous 16-bit RAW DNG + ready-to-share JPEG",
        mimeType = "image/jpeg",
        extension = "jpg",
        needsRaw = true
    )
}

enum class MeteringMode(val label: String) {
    MATRIX("Matrix"),
    CENTER("Center"),
    SPOT("Spot")
}

enum class ProFormatOption(val label: String) {
    JPG("JPG"),
    JPG_MAX("JPG 100"),
    PNG("PNG"),
    WEBP("WEBP"),
    HEIC("HEIC"),
    RAW("RAW"),
    RAW_JPG("RAW+JPG")
}

data class VideoProfileConfig(
    val id: String,
    val label: String,
    val size: Size,
    val targetFps: Int,
    val fpsRange: Range<Int>,
    val isDefault: Boolean = false
)

data class HighSpeedProfileConfig(
    val id: String,
    val label: String,
    val size: Size,
    val targetFps: Int,
    val fpsRange: Range<Int>
)

data class Honor600SensorSpec(
    val marketingLabel: String,
    val sensorFormat: String,
    val pixelPitchMicrons: String,
    val apertureLabel: String,
    val equivalentFocalMm: Int,
    val defaultBinnedMp: String,
    val fullResMp: String?
)

object Honor600ReferenceSpecs {
    val REAR_SPEC = Honor600SensorSpec(
        marketingLabel = "200 MP Sensor (12.4 MP Binned Default)",
        sensorFormat = "1/1.4\"",
        pixelPitchMicrons = "0.56 µm",
        apertureLabel = "f/1.9",
        equivalentFocalMm = 23,
        defaultBinnedMp = "12.4 MP",
        fullResMp = "200 MP"
    )

    val FRONT_SPEC = Honor600SensorSpec(
        marketingLabel = "12.5 MP Front",
        sensorFormat = "Front CMOS",
        pixelPitchMicrons = "Standard",
        apertureLabel = "f/2.0",
        equivalentFocalMm = 21,
        defaultBinnedMp = "12.5 MP",
        fullResMp = null
    )
}

data class CameraDeviceInfo(
    val cameraId: String,
    val facing: LensFacing,
    val hardwareLevel: HardwareLevel,
    val isLevel3Supported: Boolean,
    val lensTitle: String,
    val zoomBadge: String,
    val sensorOrientationDeg: Int,
    val physicalCameraIds: List<String>,
    val sensorPixelArray: Size?,
    val reportedMegapixels: Double,
    val aperture: Float?,
    val focalLengthMm: Float?,
    val hasFlash: Boolean,
    val hasOisHardwareReported: Boolean,
    val supportsManualSensor: Boolean,
    val supportsManualPostProcessing: Boolean,
    val supportsRawDng: Boolean,
    val supportsHeicPhoto: Boolean = false,
    val supportsConstrainedHighSpeed: Boolean,
    val supportsTenBitHdrVideo: Boolean,
    val supportsConcurrentDualCamera: Boolean = false,
    val supportedDynamicRangeProfiles: List<Long>,
    val binnedPhotoSize: Size?,
    val fullResPhotoSize: Size?,
    val supportedJpegSizes: List<Size>,
    val supportedRawSizes: List<Size>,
    val supportedPreviewSizes: List<Size>,
    val supportedVideoSizes: List<Size>,
    val supportedAeFpsRanges: List<Range<Int>>,
    val supportedVideoProfiles: List<VideoProfileConfig>,
    val supportedHighSpeedProfiles: List<HighSpeedProfileConfig>,
    val supportedVideoFpsBySize: Map<String, List<Int>> = emptyMap(),
    val supportedPreviewMaxFpsBySize: Map<String, Int> = emptyMap(),
    val rawVideoSize: Size? = null,
    val maxRawVideoFps: Int = 0,
    val availableVideoStabilizationModes: List<Int> = emptyList(),
    val isoRange: Range<Int>?,
    val exposureTimeRangeNs: Range<Long>?,
    val minFocusDistance: Float,
    val maxDigitalZoom: Float,
    val zoomRatioRange: ClosedFloatingPointRange<Float>,
    val exposureCompRange: Range<Int>,
    val exposureCompStep: Float,
    val referenceSpec: Honor600SensorSpec,
    val horizontalViewAngleDeg: Float = 0f,
    val verticalViewAngleDeg: Float = 0f,
    val tonemapMaxCurvePoints: Int = 64,
    val supportsFaceDetection: Boolean = false,
    val maxFaceCount: Int = 0,
    val availableFaceDetectModes: List<Int> = emptyList(),
    val availableSceneModes: List<Int> = emptyList(),
    val availableAwbModes: List<Int> = emptyList(),
    val availableAfModes: List<Int> = emptyList(),
    val availableAeModes: List<Int> = emptyList()
) {
    fun supportedFpsForResolution(width: Int, height: Int): List<Int> {
        val exact = supportedVideoFpsBySize["${width}x${height}"]
            ?: supportedVideoFpsBySize["${height}x${width}"]
        if (!exact.isNullOrEmpty()) return exact.sorted()
        val matchingProfiles = supportedVideoProfiles.filter {
            (it.size.width == width && it.size.height == height) ||
                (it.size.width == height && it.size.height == width)
        }.map { it.targetFps }.distinct().sorted()
        if (matchingProfiles.isNotEmpty()) return matchingProfiles
        // If resolution itself is present in supportedVideoSizes but not pre-mapped, check AE FPS caps conservatively (never assume 60fps)
        val hasSize = supportsVideoResolution(width, height)
        if (!hasSize) return emptyList()
        val aeMax = supportedAeFpsRanges.maxOfOrNull { it.upper } ?: 30
        return buildList {
            if (aeMax >= 24) add(24)
            if (aeMax >= 30) add(30)
        }.ifEmpty { listOf(30) }
    }

    fun supportsVideoResolution(width: Int, height: Int): Boolean {
        if (supportedVideoFpsBySize.containsKey("${width}x${height}") ||
            supportedVideoFpsBySize.containsKey("${height}x${width}")
        ) {
            return true
        }
        return supportedVideoSizes.any {
            (it.width == width && it.height == height) ||
                (it.width == height && it.height == width)
        }
    }

    fun supportsVideoSpec(width: Int, height: Int, fps: Int): Boolean {
        return supportedFpsForResolution(width, height).contains(fps)
    }

    fun maxSupportedFpsForSize(width: Int, height: Int): Int {
        val supported = supportedFpsForResolution(width, height)
        return supported.maxOrNull() ?: 30
    }

    val supportsRawVideo: Boolean
        get() = supportsRawDng && (rawVideoSize != null || supportedRawSizes.isNotEmpty())

    val canUseFullResToggle: Boolean
        get() = fullResPhotoSize != null &&
            binnedPhotoSize != null &&
            (fullResPhotoSize.width * fullResPhotoSize.height > binnedPhotoSize.width * binnedPhotoSize.height)
}

data class ProControlsState(
    val isVideoMode: Boolean = false,
    val meteringMode: MeteringMode = MeteringMode.MATRIX,
    val iso: Int = 200,
    val shutterTimeNs: Long = 20_000_000L, // 1/50s
    val focusDistance: Float = 0f,
    val focusMode: FocusModeOption = FocusModeOption.CONTINUOUS_PICTURE,
    val whiteBalanceKelvin: Int = 5200,
    val wbPreset: WhiteBalancePreset = WhiteBalancePreset.AUTO,
    val sceneMode: CameraSceneMode = CameraSceneMode.AUTO,
    val exposureCompSteps: Int = 0,
    val isAutoIso: Boolean = true,
    val isAutoShutter: Boolean = true,
    val isAutoFocus: Boolean = true,
    val isAutoWb: Boolean = true,
    val format: ProFormatOption = ProFormatOption.JPG,
    val logProfile: CameraLogProfile = CameraLogProfile.NONE
)

data class CameraSettingsState(
    // General
    val watermarkEnabled: Boolean = false,
    val rememberSettings: Boolean = true,
    val customizeStatusBarShowHdr: Boolean = true,
    val customizeStatusBarShowFilter: Boolean = true,
    val autoLensSwitching: Boolean = true,
    val aiButtonAction: String = "AI Enhance",
    val gpuAccelerationEnabled: Boolean = true,
    val sustainedPerformanceEnabled: Boolean = false,
    // Photo
    val photoAspectRatio: AspectRatioOption = AspectRatioOption.RATIO_4_3,
    val photoFormat: PhotoFormatOption = PhotoFormatOption.JPEG_STANDARD,
    val focalLengthMm: Int = 23,
    val smartCapture: Boolean = true,
    val realisticHdrFusion: Boolean = true,
    val recommendFilters: Boolean = true,
    val autoAiEnhance: Boolean = true,
    val nightSkyDenoiseMode: NightSkyDenoiseMode = NightSkyDenoiseMode.AUTO,
    val keepOriginalWithAi: Boolean = true,
    // Cloud HTTPS AI Enhancement & Consent
    val cloudAutoEnhanceEnabled: Boolean = true,
    val cloudAiConsentGranted: Boolean = false,
    val cloudAiConsentDeclined: Boolean = false,
    val backendBaseUrl: String = "",
    // Video
    val videoResolution: VideoResolutionOption = VideoResolutionOption.UHD_4K,
    val videoFps: VideoFpsOption = VideoFpsOption.FPS_30,
    val videoFormat: VideoFormatOption = VideoFormatOption.HEVC_STANDARD,
    val videoBitrate: VideoBitrateOption = VideoBitrateOption.AUTO,
    val videoAspectRatio: AspectRatioOption = AspectRatioOption.RATIO_16_9,
    val logProfile: CameraLogProfile = CameraLogProfile.NONE,
    val autoFps: Boolean = false,
    val lockWhiteBalance: Boolean = false,
    val efficientVideoFormat: Boolean = false,
    val screenOffRecording: Boolean = false,
    val audioNoiseReduction: Boolean = true,
    // Stabilization (Hardware OIS when supported + Gyroscope EIS + Horizon Lock)
    val oisEnabled: Boolean = false,
    val eisEnabled: Boolean = true,
    val horizonLockEnabled: Boolean = false,
    val eisCropMarginPercent: Int = 15,
    // Other
    val aiCameraEnabled: Boolean = true,
    val timerSeconds: Int = 0,
    val quickLaunchAction: String = "Double-press Volume Down",
    val gridOverlay: GridOverlayType = GridOverlayType.NONE,
    val levelEnabled: Boolean = true,
    val autoLevelEnabled: Boolean = false,
    val faceDetectionEnabled: Boolean = true,
    val muteAudioAndShutter: Boolean = false,
    val mirrorFrontCamera: Boolean = true,
    val floatingShutterEnabled: Boolean = false,
    val locationTagEnabled: Boolean = false
)

data class TelemetryState(
    val lumaHistogram: List<Float> = List(64) { 0f },
    val pitchDeg: Float = 0f,
    val rollDeg: Float = 0f,
    val isLevelAligned: Boolean = false,
    val eisOffsetX: Float = 0f,
    val eisOffsetY: Float = 0f,
    val horizonCompensationDeg: Float = 0f,
    val gyroMagnitudeRadSec: Float = 0f,
    val hasGyroscopeSensor: Boolean = false
)

enum class MediaKind(val badge: String) {
    JPEG("JPEG"),
    PNG("PNG"),
    WEBP("WEBP"),
    HEIC("HEIC"),
    RAW_DNG("DNG RAW"),
    HDR("HDR"),
    BURST("BURST"),
    NIGHT("NIGHT"),
    PORTRAIT("PORTRAIT"),
    PANORAMA("PANORAMA"),
    VIDEO("VIDEO"),
    DOLBY_HDR_VIDEO("DOLBY HDR"),
    RAW_VIDEO("RAW VIDEO"),
    SLOW_MO("SLOW-MO"),
    AI_EDIT("AI EDIT")
}

data class VideoCaptureTelemetry(
    val requestedFps: Int = 30,
    val measuredFps: Float = 0f,
    val droppedFrames: Int = 0,
    val totalFrames: Int = 0,
    val droppedPercent: Float = 0f,
    val startupLatencyMs: Long = 0L,
    val avSyncDriftMs: Long = 0L,
    val encoderName: String = "",
    val thermalStatusLabel: String = "Nominal",
    val isHardwareAccelerated: Boolean = true,
    val activeWidth: Int = 0,
    val activeHeight: Int = 0,
    val activeResolutionLabel: String = "",
    val activeFormatLabel: String = "",
    val isRawVideo: Boolean = false,
    val rawFramesWritten: Int = 0,
    val downgradeReason: String? = null
) {
    /**
     * Always reports the actual configured/measured FPS — never reports 60 FPS when
     * the effective hardware/encoder stream is capped at 30 FPS or measuring ~30 FPS.
     */
    fun actualDisplayFps(isRecording: Boolean): Int {
        val effectiveCap = requestedFps.coerceAtLeast(1)
        if (isRecording && measuredFps >= 1f) {
            // Never claim 60 when measured rate is clearly ~30fps or lower
            val rounded = kotlin.math.round(measuredFps).toInt().coerceAtLeast(1)
            return rounded.coerceAtMost(effectiveCap)
        }
        return effectiveCap
    }

    fun actualResolutionLabel(fallback: String): String {
        if (activeResolutionLabel.isNotBlank()) return activeResolutionLabel
        if (activeWidth > 0 && activeHeight > 0) {
            return when {
                activeWidth >= 3840 || activeHeight >= 3840 -> "4K"
                activeWidth >= 1920 || activeHeight >= 1920 -> "1080P"
                activeWidth >= 1280 || activeHeight >= 1280 -> "720P"
                else -> "${minOf(activeWidth, activeHeight)}P"
            }
        }
        return fallback
    }
}

enum class EnhancementStatus(val label: String) {
    QUEUED("Queued"),
    PROCESSING("Processing"),
    ENHANCED("Enhanced"),
    FAILED("Failed")
}

data class EnhancementJobRecord(
    val id: String,
    val originalUri: String,
    val originalFileName: String,
    val enhancedUri: String? = null,
    val enhancedFileName: String? = null,
    val status: EnhancementStatus,
    val modeLabel: String = "Auto",
    val summary: String? = null,
    val errorMessage: String? = null,
    val attemptCount: Int = 0,
    val createdAtMs: Long = System.currentTimeMillis(),
    val updatedAtMs: Long = System.currentTimeMillis()
)

data class CapturedMediaItem(
    val uri: Uri,
    val fileName: String,
    val kind: MediaKind,
    val timestampMs: Long,
    val metadataSummary: String,
    val isVideo: Boolean = false,
    val pairedOriginalUri: Uri? = null,
    val aiEnhancementSummary: String? = null,
    val rawSequenceFolderName: String? = null,
    val rawPreviewStreamPath: String? = null,
    val rawAudioUri: Uri? = null,
    val rawFrameCount: Int = 0,
    val rawFps: Float = 0f,
    val rawOrientationDeg: Int = 0
) {
    val isRawVideoSequence: Boolean
        get() = kind == MediaKind.RAW_VIDEO && rawFrameCount > 0 && !rawPreviewStreamPath.isNullOrBlank()
}

data class FocusReticleState(
    val normalizedX: Float,
    val normalizedY: Float,
    val visible: Boolean = false
)

data class CameraUiState(
    val hasCameraPermission: Boolean = false,
    val hasAudioPermission: Boolean = false,
    val hasLegacyStoragePermission: Boolean = true,
    val hasLocationPermission: Boolean = false,
    val probedCameras: List<CameraDeviceInfo> = emptyList(),
    val activeCamera: CameraDeviceInfo? = null,
    val activeMode: CameraMode = CameraMode.PHOTO,
    val activeMoreSubMode: MoreSubMode = MoreSubMode.NONE,
    val useFullResolution: Boolean = false,
    val isPhotoHdrEnabled: Boolean = true,
    val isLivePhotoEnabled: Boolean = false,
    val isAiEnhanceEnabled: Boolean = true,
    val isFilmLutEnabled: Boolean = false,
    val activeFilter: CameraFilter = CameraFilter.ORIGINAL,
    val activeLogProfile: CameraLogProfile = CameraLogProfile.NONE,
    val showFilterStrip: Boolean = false,
    val showQuickControlsDrawer: Boolean = false,
    val showVideoSpecPicker: Boolean = false,
    val showSettingsScreen: Boolean = false,
    val showDiagnosticsSheet: Boolean = false,
    val showQuickPreviewSheet: Boolean = false,
    val showAiEditorSheet: Boolean = false,
    val aiEditorTargetUri: Uri? = null,
    val showAboutDialog: Boolean = false,
    val showCloudConsentDialog: Boolean = false,
    val pendingConsentCaptureUri: Uri? = null,
    val pendingConsentFileName: String? = null,
    val showEnhancementQueueSheet: Boolean = false,
    val enhancementJobs: List<EnhancementJobRecord> = emptyList(),
    val showHistogram: Boolean = true,
    val flashMode: FlashMode = FlashMode.OFF,
    val settings: CameraSettingsState = CameraSettingsState(),
    val proControls: ProControlsState = ProControlsState(),
    val selectedProParamIndex: Int = -1,
    val zoomRatio: Float = 1.0f,
    val selectedHighSpeedProfile: HighSpeedProfileConfig? = null,
    val isRecording: Boolean = false,
    val recordingElapsedMs: Long = 0L,
    val isScreenDimmedForRecording: Boolean = false,
    val liveVideoTelemetry: VideoCaptureTelemetry = VideoCaptureTelemetry(),
    val isCapturing: Boolean = false,
    val countdownRemainingSec: Int = 0,
    val longExposureRemainingSec: Int = 0,
    val longExposureTotalSec: Int = 0,
    val burstCount: Int = 0,
    val panoramaFrameCount: Int = 0,
    val processingBannerText: String? = null,
    val telemetry: TelemetryState = TelemetryState(),
    val focusReticle: FocusReticleState = FocusReticleState(0.5f, 0.5f, visible = false),
    val latestMedia: CapturedMediaItem? = null,
    val capturedHistory: List<CapturedMediaItem> = emptyList(),
    val statusMessage: String? = null
)
