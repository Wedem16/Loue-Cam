package com.example.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.outlined.VolumeOff
import androidx.compose.material.icons.outlined.AspectRatio
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.CenterFocusStrong
import androidx.compose.material.icons.outlined.Face
import androidx.compose.material.icons.outlined.Flip
import androidx.compose.material.icons.outlined.GridOn
import androidx.compose.material.icons.outlined.HdrOn
import androidx.compose.material.icons.outlined.HighQuality
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.LocationOn
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material.icons.outlined.NightsStay
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material.icons.outlined.PhotoSizeSelectActual
import androidx.compose.material.icons.outlined.ScreenLockPortrait
import androidx.compose.material.icons.outlined.SettingsBackupRestore
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material.icons.outlined.Straighten
import androidx.compose.material.icons.outlined.ThumbUp
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.material.icons.outlined.TouchApp
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.VideoSettings
import androidx.compose.material.icons.outlined.WbSunny
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.camera.model.AspectRatioOption
import com.example.camera.model.CameraLogProfile
import com.example.camera.model.CameraSettingsState
import com.example.camera.model.CameraUiState
import com.example.camera.model.GridOverlayType
import com.example.camera.model.NightSkyDenoiseMode
import com.example.camera.model.PhotoFormatOption
import com.example.camera.model.VideoBitrateOption
import com.example.camera.model.VideoFormatOption
import com.example.camera.model.VideoFpsOption
import com.example.camera.model.VideoResolutionOption
import com.example.ui.theme.CrispOffWhite
import com.example.ui.theme.DimSlate
import com.example.ui.theme.GraphiteSurface
import com.example.ui.theme.MutedSlate
import com.example.ui.theme.ObsidianCanvas
import com.example.ui.theme.SettingsCardSurface
import com.example.ui.theme.SlateBorder
import com.example.ui.theme.StudioAmber
import com.example.ui.theme.TelemetryEmerald

private enum class SettingsPickerDialog {
    NONE,
    STATUS_BAR,
    AI_BUTTON,
    PHOTO_ASPECT,
    PHOTO_FORMAT,
    FOCAL_LENGTH,
    NIGHT_SKY_DENOISE,
    VIDEO_SPECS,
    VIDEO_FORMAT,
    VIDEO_BITRATE,
    VIDEO_ASPECT,
    VIDEO_EIS,
    LOG_PROFILE,
    TIMER,
    QUICK_LAUNCH
}

@Composable
fun SettingsScreen(
    uiState: CameraUiState,
    onBack: () -> Unit,
    onUpdateSettings: ((CameraSettingsState) -> CameraSettingsState) -> Unit,
    onSetPhotoFormat: (PhotoFormatOption) -> Unit,
    onToggleAutoAiEnhance: () -> Unit,
    onSetNightSkyDenoise: (NightSkyDenoiseMode) -> Unit = {},
    onSetVideoResFps: (VideoResolutionOption, VideoFpsOption) -> Unit,
    onSetVideoFormat: (VideoFormatOption) -> Unit,
    onSetVideoBitrate: (VideoBitrateOption) -> Unit,
    onSelectLogProfile: (CameraLogProfile) -> Unit,
    onToggleOis: (Boolean) -> Unit,
    onRequestLocationTag: () -> Unit,
    onOpenDiagnostics: () -> Unit,
    onRestoreDefaults: () -> Unit,
    onSaveBackendUrl: (String) -> Boolean = { true },
    onOpenCloudConsent: () -> Unit = {},
    onRevokeCloudConsent: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    BackHandler(onBack = onBack)

    val s = uiState.settings
    var activePicker by remember { mutableStateOf(SettingsPickerDialog.NONE) }
    var showAboutDialog by remember { mutableStateOf(false) }
    var showBackendUrlDialog by remember { mutableStateOf(false) }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(ObsidianCanvas)
            .statusBarsPadding()
            .navigationBarsPadding()
            .testTag("settings_screen")
    ) {
        // Header: < Settings (Screenshots 3, 4, 5, 6)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onBack)
                    .testTag("settings_back_button"),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Outlined.KeyboardArrowLeft,
                    contentDescription = "Back to camera",
                    tint = CrispOffWhite,
                    modifier = Modifier.size(30.dp)
                )
            }
            Spacer(modifier = Modifier.width(4.dp))
            Text(
                text = "Settings",
                style = MaterialTheme.typography.titleLarge,
                color = CrispOffWhite,
                fontSize = 22.sp
            )
        }

        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // GENERAL Section (Screenshot 3)
            item { SettingsSectionTitle("GENERAL") }
            item {
                SettingsGroupCard {
                    SettingsSwitchRow(
                        icon = Icons.Outlined.PhotoSizeSelectActual,
                        title = "Watermark",
                        subtitle = if (s.watermarkEnabled) "OPTIC 600 EXIF footer active" else "Tap toggle to stamp lens & ISO",
                        checked = s.watermarkEnabled,
                        testTag = "setting_watermark",
                        onCheckedChange = { v -> onUpdateSettings { it.copy(watermarkEnabled = v) } }
                    )
                    CardDivider()
                    SettingsSwitchRow(
                        icon = Icons.Outlined.SettingsBackupRestore,
                        title = "Remember settings",
                        subtitle = "Keep mode, video format, and Pro preferences",
                        checked = s.rememberSettings,
                        testTag = "setting_remember",
                        onCheckedChange = { v -> onUpdateSettings { it.copy(rememberSettings = v) } }
                    )
                    CardDivider()
                    SettingsNavRow(
                        icon = Icons.Outlined.Tune,
                        title = "Customize status bar",
                        trailingValue = null,
                        testTag = "setting_status_bar",
                        onClick = { activePicker = SettingsPickerDialog.STATUS_BAR }
                    )
                    CardDivider()
                    SettingsSwitchRow(
                        icon = Icons.Outlined.CenterFocusStrong,
                        title = "Auto lens switching",
                        subtitle = "Switch macro/wide lens automatically",
                        checked = s.autoLensSwitching,
                        testTag = "setting_auto_lens",
                        onCheckedChange = { v -> onUpdateSettings { it.copy(autoLensSwitching = v) } }
                    )
                    CardDivider()
                    SettingsNavRow(
                        icon = Icons.Outlined.AutoAwesome,
                        title = "In-camera AI button actions",
                        trailingValue = s.aiButtonAction,
                        testTag = "setting_ai_actions",
                        onClick = { activePicker = SettingsPickerDialog.AI_BUTTON }
                    )
                    CardDivider()
                    SettingsSwitchRow(
                        icon = Icons.Outlined.Bolt,
                        title = "GPU shader acceleration",
                        subtitle = "OpenGL ES 3.0 LUT/Log/HDR post-processing & API 33+ AGSL viewfinder.",
                        checked = s.gpuAccelerationEnabled,
                        testTag = "setting_gpu_accel",
                        onCheckedChange = { v -> onUpdateSettings { it.copy(gpuAccelerationEnabled = v) } }
                    )
                    CardDivider()
                    SettingsSwitchRow(
                        icon = Icons.Outlined.Speed,
                        title = "Sustained performance (No throttling)",
                        subtitle = "Keep GPU/NPU clocks steady for 60fps video and 30s long exposures.",
                        checked = s.sustainedPerformanceEnabled,
                        testTag = "setting_sustained_perf",
                        onCheckedChange = { v -> onUpdateSettings { it.copy(sustainedPerformanceEnabled = v) } }
                    )
                }
            }

            // PHOTO Section (Screenshot 3)
            item { SettingsSectionTitle("PHOTO") }
            item {
                SettingsGroupCard {
                    SettingsNavRow(
                        icon = Icons.Outlined.AspectRatio,
                        title = "Aspect ratio",
                        trailingValue = s.photoAspectRatio.label,
                        testTag = "setting_photo_aspect",
                        onClick = { activePicker = SettingsPickerDialog.PHOTO_ASPECT }
                    )
                    CardDivider()
                    SettingsNavRow(
                        icon = Icons.Outlined.PhotoSizeSelectActual,
                        title = "Photo format",
                        trailingValue = s.photoFormat.shortLabel,
                        testTag = "setting_photo_format",
                        onClick = { activePicker = SettingsPickerDialog.PHOTO_FORMAT }
                    )
                    CardDivider()
                    SettingsNavRow(
                        icon = Icons.Outlined.CenterFocusStrong,
                        title = "Focal length",
                        trailingValue = "${s.focalLengthMm}mm",
                        testTag = "setting_focal_length",
                        onClick = { activePicker = SettingsPickerDialog.FOCAL_LENGTH }
                    )
                    CardDivider()
                    SettingsSwitchRow(
                        icon = Icons.Outlined.PhotoCamera,
                        title = "Smart capture",
                        subtitle = "Auto scene & motion shutter optimization",
                        checked = s.smartCapture,
                        testTag = "setting_smart_capture",
                        onCheckedChange = { v -> onUpdateSettings { it.copy(smartCapture = v) } }
                    )
                    CardDivider()
                    SettingsSwitchRow(
                        icon = Icons.Outlined.ThumbUp,
                        title = "Recommend filters",
                        subtitle = "When AI photography is on, suitable filters will be recommended based on your usage habits.",
                        checked = s.recommendFilters,
                        testTag = "setting_recommend_filters",
                        onCheckedChange = { v -> onUpdateSettings { it.copy(recommendFilters = v) } }
                    )
                    CardDivider()
                    SettingsSwitchRow(
                        icon = Icons.Outlined.AutoAwesome,
                        title = "Auto AI enhance after capture",
                        subtitle = "Offline HONOR 600 ONNX AI engine (scene ISP, detail & HDR tone, portrait identity guard) — saves enhanced copy separately.",
                        checked = uiState.isAiEnhanceEnabled,
                        testTag = "setting_auto_ai_enhance",
                        onCheckedChange = { onToggleAutoAiEnhance() }
                    )
                    CardDivider()
                    SettingsNavRow(
                        icon = Icons.Outlined.NightsStay,
                        title = "AI Night Sky Denoise",
                        trailingValue = s.nightSkyDenoiseMode.label,
                        subtitle = "Preserve real stars & clean random white/color noise in dark skies",
                        testTag = "setting_night_sky_denoise",
                        onClick = { activePicker = SettingsPickerDialog.NIGHT_SKY_DENOISE }
                    )
                    CardDivider()
                    SettingsSwitchRow(
                        icon = Icons.Outlined.HdrOn,
                        title = "Realistic Smart-HDR fusion",
                        subtitle = "Multi-frame -2/0/+1.3 EV Laplacian pyramid fusion & natural highlight roll-off.",
                        checked = s.realisticHdrFusion,
                        testTag = "setting_realistic_hdr",
                        onCheckedChange = { v -> onUpdateSettings { it.copy(realisticHdrFusion = v) } }
                    )
                    CardDivider()
                    SettingsSwitchRow(
                        icon = Icons.Outlined.AutoAwesome,
                        title = "Keep original photo with AI Enhance",
                        subtitle = "Save unedited original separately in gallery alongside enhanced capture.",
                        checked = s.keepOriginalWithAi,
                        testTag = "setting_keep_original",
                        onCheckedChange = { v -> onUpdateSettings { it.copy(keepOriginalWithAi = v) } }
                    )
                    CardDivider()
                    SettingsSwitchRow(
                        icon = Icons.Outlined.AutoAwesome,
                        title = "Cloud AI background queue (Gemini)",
                        subtitle = "Enhances captures via Firebase AI Logic (Gemini API) or custom HTTPS backend when online; retries via WorkManager when offline.",
                        checked = s.cloudAutoEnhanceEnabled,
                        testTag = "setting_cloud_auto_enhance",
                        onCheckedChange = { v ->
                            if (v && !s.cloudAiConsentGranted) {
                                onOpenCloudConsent()
                            } else {
                                onUpdateSettings { it.copy(cloudAutoEnhanceEnabled = v) }
                            }
                        }
                    )
                    CardDivider()
                    SettingsNavRow(
                        icon = Icons.Outlined.Tune,
                        title = "Custom HTTPS AI backend (Optional)",
                        trailingValue = if (com.example.camera.cloud.CloudBackendClient.isValidHttpsBackendUrl(s.backendBaseUrl)) {
                            "Custom HTTPS"
                        } else {
                            "Gemini AI"
                        },
                        subtitle = s.backendBaseUrl.ifBlank { "Using Firebase AI Logic (Gemini API) by default; tap to override with a custom HTTPS server" },
                        testTag = "setting_backend_url",
                        onClick = { showBackendUrlDialog = true }
                    )
                    CardDivider()
                    SettingsNavRow(
                        icon = Icons.Outlined.Info,
                        title = "Cloud AI upload consent & retention",
                        trailingValue = if (s.cloudAiConsentGranted) "Allowed" else "Off / Local",
                        subtitle = if (s.cloudAiConsentGranted) {
                            "Tap to review policy or revoke upload consent"
                        } else {
                            "Tap to review HTTPS upload, retention & deletion rules"
                        },
                        testTag = "setting_cloud_consent",
                        onClick = {
                            if (s.cloudAiConsentGranted) {
                                onRevokeCloudConsent()
                            } else {
                                onOpenCloudConsent()
                            }
                        }
                    )
                }
            }

            // VIDEO Section (Screenshot 4 + Dolby Vision HDR, Bitrate, 4K, 60fps, EIS)
            item { SettingsSectionTitle("VIDEO") }
            item {
                SettingsGroupCard {
                    val activeCam = uiState.activeCamera
                    val hwMaxFps = activeCam?.maxSupportedFpsForSize(s.videoResolution.width, s.videoResolution.height)
                        ?: s.videoFps.fps
                    val actualSettingsFps = minOf(s.videoFps.fps, hwMaxFps)
                    SettingsNavRow(
                        icon = Icons.Outlined.VideoSettings,
                        title = "Specifications",
                        trailingValue = "${s.videoResolution.shortLabel} [$actualSettingsFps fps]",
                        testTag = "setting_video_specs",
                        onClick = { activePicker = SettingsPickerDialog.VIDEO_SPECS }
                    )
                    CardDivider()
                    SettingsNavRow(
                        icon = Icons.Outlined.HdrOn,
                        title = "Video format & RAW / HDR",
                        trailingValue = s.videoFormat.shortLabel,
                        testTag = "setting_video_format",
                        onClick = { activePicker = SettingsPickerDialog.VIDEO_FORMAT }
                    )
                    CardDivider()
                    SettingsNavRow(
                        icon = Icons.Outlined.Tune,
                        title = "Log color profile",
                        trailingValue = s.logProfile.shortLabel,
                        subtitle = "Apple Log, Magic-Log, S-Log3, LogC4, C-Log2, HLG",
                        testTag = "setting_log_profile",
                        onClick = { activePicker = SettingsPickerDialog.LOG_PROFILE }
                    )
                    CardDivider()
                    SettingsNavRow(
                        icon = Icons.Outlined.HighQuality,
                        title = "Video bitrate",
                        trailingValue = s.videoBitrate.shortLabel,
                        testTag = "setting_video_bitrate",
                        onClick = { activePicker = SettingsPickerDialog.VIDEO_BITRATE }
                    )
                    CardDivider()
                    SettingsNavRow(
                        icon = Icons.Outlined.AspectRatio,
                        title = "Aspect ratio",
                        trailingValue = s.videoAspectRatio.label,
                        testTag = "setting_video_aspect",
                        onClick = { activePicker = SettingsPickerDialog.VIDEO_ASPECT }
                    )
                    CardDivider()
                    SettingsNavRow(
                        icon = Icons.Outlined.Straighten,
                        title = "Stabilization (OIS & EIS)",
                        trailingValue = when {
                            s.oisEnabled && s.eisEnabled && s.horizonLockEnabled -> "OIS+EIS+Lock"
                            s.oisEnabled && s.eisEnabled -> "OIS + EIS"
                            s.oisEnabled -> "OIS"
                            s.eisEnabled && s.horizonLockEnabled -> "EIS + Horizon"
                            s.eisEnabled -> "EIS ${s.eisCropMarginPercent}%"
                            else -> "Off"
                        },
                        testTag = "setting_video_eis",
                        onClick = { activePicker = SettingsPickerDialog.VIDEO_EIS }
                    )
                    CardDivider()
                    SettingsSwitchRow(
                        icon = Icons.Outlined.Speed,
                        title = "Auto FPS",
                        subtitle = "Automatically adjust frame rate to improve video quality in low-light conditions.",
                        checked = s.autoFps,
                        testTag = "setting_auto_fps",
                        onCheckedChange = { v -> onUpdateSettings { it.copy(autoFps = v) } }
                    )
                    CardDivider()
                    SettingsSwitchRow(
                        icon = Icons.Outlined.WbSunny,
                        title = "Lock white balance",
                        subtitle = "Lock white balance while recording video to avoid colour cast in different lighting conditions.",
                        checked = s.lockWhiteBalance,
                        testTag = "setting_lock_wb",
                        onCheckedChange = { v -> onUpdateSettings { it.copy(lockWhiteBalance = v) } }
                    )
                    CardDivider()
                    SettingsSwitchRow(
                        icon = Icons.Outlined.Movie,
                        title = "Efficient video format",
                        subtitle = "Reduces video file size by 35% (HEVC). Some devices may not support this video format.",
                        checked = s.efficientVideoFormat || s.videoFormat.usesHevc,
                        testTag = "setting_efficient_format",
                        onCheckedChange = { v ->
                            onUpdateSettings {
                                it.copy(
                                    efficientVideoFormat = v,
                                    videoFormat = if (v && !it.videoFormat.usesHevc) {
                                        VideoFormatOption.HEVC_STANDARD
                                    } else if (!v && it.videoFormat == VideoFormatOption.HEVC_STANDARD) {
                                        VideoFormatOption.H264_AVC
                                    } else {
                                        it.videoFormat
                                    }
                                )
                            }
                        }
                    )
                    CardDivider()
                    SettingsSwitchRow(
                        icon = Icons.Outlined.ScreenLockPortrait,
                        title = "Screen-off recording",
                        subtitle = "During recording, if there is no operation for 2 minutes and the device stays stable, the screen will automatically turn off to extend the recording time.",
                        checked = s.screenOffRecording,
                        testTag = "setting_screen_off_rec",
                        onCheckedChange = { v -> onUpdateSettings { it.copy(screenOffRecording = v) } }
                    )
                }
            }

            // OTHER Section (Screenshots 5 & 6)
            item { SettingsSectionTitle("OTHER") }
            item {
                SettingsGroupCard {
                    SettingsSwitchRow(
                        icon = Icons.Outlined.AutoAwesome,
                        title = "AI camera",
                        subtitle = "In rear video recording mode, intelligently recognize the shooting scene and recommend the best shooting method for you.",
                        checked = s.aiCameraEnabled,
                        testTag = "setting_ai_camera",
                        onCheckedChange = { v -> onUpdateSettings { it.copy(aiCameraEnabled = v) } }
                    )
                }
            }
            item {
                SettingsGroupCard {
                    SettingsNavRow(
                        icon = Icons.Outlined.Timer,
                        title = "Timer",
                        trailingValue = if (s.timerSeconds == 0) "Off" else "${s.timerSeconds}s",
                        testTag = "setting_timer",
                        onClick = { activePicker = SettingsPickerDialog.TIMER }
                    )
                    CardDivider()
                    SettingsNavRow(
                        icon = Icons.Outlined.Bolt,
                        title = "Quick launch",
                        trailingValue = null,
                        subtitle = "Set the quick launch method.",
                        testTag = "setting_quick_launch",
                        onClick = { activePicker = SettingsPickerDialog.QUICK_LAUNCH }
                    )
                    CardDivider()
                    SettingsSwitchRow(
                        icon = Icons.Outlined.GridOn,
                        title = "Gridlines",
                        subtitle = null,
                        checked = s.gridOverlay != GridOverlayType.NONE,
                        testTag = "setting_gridlines",
                        onCheckedChange = { v ->
                            onUpdateSettings {
                                it.copy(gridOverlay = if (v) GridOverlayType.THIRDS else GridOverlayType.NONE)
                            }
                        }
                    )
                    CardDivider()
                    SettingsSwitchRow(
                        icon = Icons.Outlined.Straighten,
                        title = "Level",
                        subtitle = "Display live gyroscope spirit level on viewfinder.",
                        checked = s.levelEnabled,
                        testTag = "setting_level",
                        onCheckedChange = { v -> onUpdateSettings { it.copy(levelEnabled = v) } }
                    )
                    CardDivider()
                    SettingsSwitchRow(
                        icon = Icons.Outlined.Straighten,
                        title = "Auto-level photos",
                        subtitle = "Automatically straighten tilted photo horizons using gyro roll angle.",
                        checked = s.autoLevelEnabled,
                        testTag = "setting_auto_level",
                        onCheckedChange = { v -> onUpdateSettings { it.copy(autoLevelEnabled = v) } }
                    )
                    CardDivider()
                    SettingsSwitchRow(
                        icon = Icons.Outlined.Face,
                        title = "Face detection",
                        subtitle = "Real-time Camera2 hardware face tracking boxes on viewfinder.",
                        checked = s.faceDetectionEnabled,
                        testTag = "setting_face_detection",
                        onCheckedChange = { v -> onUpdateSettings { it.copy(faceDetectionEnabled = v) } }
                    )
                    CardDivider()
                    SettingsSwitchRow(
                        icon = Icons.AutoMirrored.Outlined.VolumeOff,
                        title = "Mute",
                        subtitle = null,
                        checked = s.muteAudioAndShutter,
                        testTag = "setting_mute",
                        onCheckedChange = { v -> onUpdateSettings { it.copy(muteAudioAndShutter = v) } }
                    )
                    CardDivider()
                    SettingsSwitchRow(
                        icon = Icons.Outlined.Flip,
                        title = "Mirror reflection",
                        subtitle = "Front camera only.",
                        checked = s.mirrorFrontCamera,
                        testTag = "setting_mirror",
                        onCheckedChange = { v -> onUpdateSettings { it.copy(mirrorFrontCamera = v) } }
                    )
                    CardDivider()
                    SettingsSwitchRow(
                        icon = Icons.Outlined.TouchApp,
                        title = "Floating shutter",
                        subtitle = "Add a movable shutter button.",
                        checked = s.floatingShutterEnabled,
                        testTag = "setting_floating_shutter",
                        onCheckedChange = { v -> onUpdateSettings { it.copy(floatingShutterEnabled = v) } }
                    )
                    CardDivider()
                    SettingsSwitchRow(
                        icon = Icons.Outlined.LocationOn,
                        title = "Location tag",
                        subtitle = "Tag photos and videos with location information.",
                        checked = s.locationTagEnabled,
                        testTag = "setting_location_tag",
                        onCheckedChange = { v ->
                            if (v) onRequestLocationTag()
                            onUpdateSettings { it.copy(locationTagEnabled = v) }
                        }
                    )
                }
            }

            // Feedback (Camera2 Level 3 Diagnostics) & About Card (Screenshot 6)
            item {
                SettingsGroupCard {
                    SettingsNavRow(
                        icon = Icons.Outlined.Info,
                        title = "Feedback & Hardware Probe",
                        trailingValue = uiState.activeCamera?.hardwareLevel?.label,
                        testTag = "setting_feedback_diag",
                        onClick = onOpenDiagnostics
                    )
                    CardDivider()
                    SettingsNavRow(
                        icon = Icons.Outlined.PhotoCamera,
                        title = "About",
                        trailingValue = null,
                        testTag = "setting_about",
                        onClick = { showAboutDialog = true }
                    )
                }
            }

            // Restore defaults bottom pill button (Screenshot 6)
            item {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 6.dp, bottom = 28.dp)
                        .defaultMinSize(minHeight = 52.dp)
                        .clip(RoundedCornerShape(26.dp))
                        .background(SettingsCardSurface)
                        .clickable(onClick = onRestoreDefaults)
                        .testTag("setting_restore_defaults"),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "Restore defaults",
                        style = MaterialTheme.typography.titleMedium,
                        color = StudioAmber,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
        }
    }

    // Sub-pickers for every row
    if (activePicker == SettingsPickerDialog.VIDEO_SPECS) {
        VideoSpecificationsSheet(
            uiState = uiState,
            onSelectResFps = onSetVideoResFps,
            onSelectFormat = onSetVideoFormat,
            onSelectBitrate = onSetVideoBitrate,
            onSelectLogProfile = onSelectLogProfile,
            onToggleOis = { onToggleOis(!s.oisEnabled) },
            onToggleEis = { onUpdateSettings { it.copy(eisEnabled = !it.eisEnabled) } },
            onToggleHorizonLock = {
                onUpdateSettings {
                    val next = !it.horizonLockEnabled
                    it.copy(horizonLockEnabled = next, eisEnabled = if (next) true else it.eisEnabled)
                }
            },
            onCropMarginChange = { m -> onUpdateSettings { it.copy(eisCropMarginPercent = m) } },
            onDismiss = { activePicker = SettingsPickerDialog.NONE }
        )
    }

    if (activePicker == SettingsPickerDialog.LOG_PROFILE) {
        SingleSelectSheet(
            title = "Camera Log Color Profile",
            options = CameraLogProfile.entries.map { profile ->
                Triple(profile.label, profile.description, s.logProfile == profile) to {
                    onSelectLogProfile(profile)
                    activePicker = SettingsPickerDialog.NONE
                }
            },
            onDismiss = { activePicker = SettingsPickerDialog.NONE }
        )
    }

    if (activePicker == SettingsPickerDialog.VIDEO_FORMAT) {
        val activeCam = uiState.activeCamera
        SingleSelectSheet(
            title = "Video Format & RAW / HDR",
            options = VideoFormatOption.entries.map { fmt ->
                val desc = if (fmt.isRawVideo) {
                    if (activeCam?.supportsRawVideo == true) {
                        val sz = activeCam.rawVideoSize
                        val resTxt = if (sz != null) "${sz.width}×${sz.height}" else "RAW"
                        "Genuine 16-bit Bayer .DNG sequence ($resTxt @ up to ${activeCam.maxRawVideoFps}fps) + WAV audio in Documents/Optic600_RAW"
                    } else {
                        "Genuine 16-bit CinemaDNG .DNG sequence (uses Rear Main RAW_SENSOR lens)"
                    }
                } else {
                    fmt.description
                }
                Triple(fmt.label, desc, s.videoFormat == fmt) to {
                    onSetVideoFormat(fmt)
                    activePicker = SettingsPickerDialog.NONE
                }
            },
            onDismiss = { activePicker = SettingsPickerDialog.NONE }
        )
    }

    if (activePicker == SettingsPickerDialog.VIDEO_BITRATE) {
        SingleSelectSheet(
            title = "Video Bitrate",
            options = VideoBitrateOption.entries.map {
                Triple(
                    it.label,
                    if (it.bps == 0) "Auto-scaled by resolution & FPS" else "${it.bps / 1_000_000} Mbps target stream",
                    s.videoBitrate == it
                ) to {
                    onSetVideoBitrate(it)
                    activePicker = SettingsPickerDialog.NONE
                }
            },
            onDismiss = { activePicker = SettingsPickerDialog.NONE }
        )
    }

    if (activePicker == SettingsPickerDialog.PHOTO_FORMAT) {
        val activeCam = uiState.activeCamera
        SingleSelectSheet(
            title = "Photo Output Format",
            options = PhotoFormatOption.entries.map { opt ->
                val availabilitySuffix = when {
                    opt.needsRaw && activeCam?.supportsRawDng != true -> " (RAW unsupported on lens)"
                    opt == PhotoFormatOption.HEIC_HIGH_EFFICIENCY && activeCam?.supportsHeicPhoto != true -> " (WebP fallback on lens)"
                    else -> ""
                }
                Triple(opt.label, "${opt.description}$availabilitySuffix", s.photoFormat == opt) to {
                    onSetPhotoFormat(opt)
                    activePicker = SettingsPickerDialog.NONE
                }
            },
            onDismiss = { activePicker = SettingsPickerDialog.NONE }
        )
    }

    if (activePicker == SettingsPickerDialog.PHOTO_ASPECT || activePicker == SettingsPickerDialog.VIDEO_ASPECT) {
        val isVid = activePicker == SettingsPickerDialog.VIDEO_ASPECT
        val list = if (isVid) listOf(AspectRatioOption.RATIO_16_9, AspectRatioOption.RATIO_FULL) else AspectRatioOption.entries
        SingleSelectSheet(
            title = if (isVid) "Video Aspect Ratio" else "Photo Aspect Ratio",
            options = list.map { opt ->
                val current = if (isVid) s.videoAspectRatio else s.photoAspectRatio
                Triple(opt.label, "Frame ratio ${opt.label}", current == opt) to {
                    onUpdateSettings {
                        if (isVid) it.copy(videoAspectRatio = opt) else it.copy(photoAspectRatio = opt)
                    }
                    activePicker = SettingsPickerDialog.NONE
                }
            },
            onDismiss = { activePicker = SettingsPickerDialog.NONE }
        )
    }

    if (activePicker == SettingsPickerDialog.FOCAL_LENGTH) {
        SingleSelectSheet(
            title = "Default Focal Length",
            options = listOf(23, 28, 35, 50).map { mm ->
                Triple("${mm}mm", if (mm == 23) "Native 1x Sensor" else "Optical/Sensor Crop", s.focalLengthMm == mm) to {
                    onUpdateSettings { it.copy(focalLengthMm = mm) }
                    activePicker = SettingsPickerDialog.NONE
                }
            },
            onDismiss = { activePicker = SettingsPickerDialog.NONE }
        )
    }

    if (activePicker == SettingsPickerDialog.NIGHT_SKY_DENOISE) {
        SingleSelectSheet(
            title = "AI Night Sky Denoise",
            options = NightSkyDenoiseMode.entries.map { mode ->
                Triple(mode.label, mode.description, s.nightSkyDenoiseMode == mode) to {
                    onSetNightSkyDenoise(mode)
                    activePicker = SettingsPickerDialog.NONE
                }
            },
            onDismiss = { activePicker = SettingsPickerDialog.NONE }
        )
    }

    if (activePicker == SettingsPickerDialog.TIMER) {
        SingleSelectSheet(
            title = "Shutter Timer",
            options = listOf(0, 2, 5, 10).map { sec ->
                Triple(if (sec == 0) "Off" else "$sec seconds", "Countdown before capture", s.timerSeconds == sec) to {
                    onUpdateSettings { it.copy(timerSeconds = sec) }
                    activePicker = SettingsPickerDialog.NONE
                }
            },
            onDismiss = { activePicker = SettingsPickerDialog.NONE }
        )
    }

    if (activePicker == SettingsPickerDialog.AI_BUTTON) {
        SingleSelectSheet(
            title = "In-Camera AI Button Action",
            options = listOf("AI Enhance", "Film LUT", "Document Scan").map { act ->
                Triple(act, "Action triggered by right-edge shortcut", s.aiButtonAction == act) to {
                    onUpdateSettings { it.copy(aiButtonAction = act) }
                    activePicker = SettingsPickerDialog.NONE
                }
            },
            onDismiss = { activePicker = SettingsPickerDialog.NONE }
        )
    }

    if (activePicker == SettingsPickerDialog.QUICK_LAUNCH) {
        SingleSelectSheet(
            title = "Quick Launch Method",
            options = listOf("Double-press Volume Down", "Double-press Power", "Off").map { opt ->
                Triple(opt, "System launch preference", s.quickLaunchAction == opt) to {
                    onUpdateSettings { it.copy(quickLaunchAction = opt) }
                    activePicker = SettingsPickerDialog.NONE
                }
            },
            onDismiss = { activePicker = SettingsPickerDialog.NONE }
        )
    }

    if (activePicker == SettingsPickerDialog.STATUS_BAR) {
        StatusBarCustomizeSheet(
            showHdr = s.customizeStatusBarShowHdr,
            showFilters = s.customizeStatusBarShowFilter,
            onToggleHdr = { onUpdateSettings { it.copy(customizeStatusBarShowHdr = !it.customizeStatusBarShowHdr) } },
            onToggleFilters = { onUpdateSettings { it.copy(customizeStatusBarShowFilter = !it.customizeStatusBarShowFilter) } },
            onDismiss = { activePicker = SettingsPickerDialog.NONE }
        )
    }

    if (activePicker == SettingsPickerDialog.VIDEO_EIS) {
        EisStabilizationSheet(
            oisEnabled = s.oisEnabled,
            hasOisHardware = uiState.activeCamera?.hasOisHardwareReported == true,
            eisEnabled = s.eisEnabled,
            horizonLock = s.horizonLockEnabled,
            cropMargin = s.eisCropMarginPercent,
            onToggleOis = { onToggleOis(!s.oisEnabled) },
            onToggleEis = { onUpdateSettings { it.copy(eisEnabled = !it.eisEnabled) } },
            onToggleHorizon = {
                onUpdateSettings {
                    val next = !it.horizonLockEnabled
                    it.copy(horizonLockEnabled = next, eisEnabled = if (next) true else it.eisEnabled)
                }
            },
            onMarginChange = { m -> onUpdateSettings { it.copy(eisCropMarginPercent = m) } },
            onDismiss = { activePicker = SettingsPickerDialog.NONE }
        )
    }

    if (showAboutDialog) {
        AlertDialog(
            onDismissRequest = { showAboutDialog = false },
            containerColor = SettingsCardSurface,
            titleContentColor = CrispOffWhite,
            textContentColor = MutedSlate,
            title = { Text("Optic 600 Camera") },
            text = {
                Text(
                    "Calibrated for Honor 600 (200MP 1/1.4\" f/1.9 23mm rear / 12.5MP f/2.0 21mm front) on Android 17 (API 37).\n\n" +
                        "Engine: Camera2 Level 3 + Sustained Performance + OpenGL ES 3.0 & AGSL GPU Shaders\n" +
                        "Pro Shutter & Log: 1/8000s to 30s long exposure; Apple Log, Magic-Log, S-Log3, LogC4, C-Log2 & HLG\n" +
                        "Smart-HDR: 3-Bracket EV (-2/0/+1.3) anti-ghosting 4-level Laplacian pyramid fusion\n" +
                        "Offline AI: ONNX Runtime Mobile (Scene ISP + Detail Restore + 2× ESPCN SR + Portrait Identity Guard)\n" +
                        "Photo Formats: JPG 94%, JPG 100%, PNG Lossless, WebP Lossless, WebP High Efficiency, HEIC/HEIF, RAW DNG, RAW+JPG\n" +
                        "Stabilization: Hardware OIS (when supported) + Gyroscope EIS & Horizon Lock\n" +
                        "Video: True 60/30fps low-latency hardware MediaCodec, Dolby Vision HDR, HDR10+, HDR10, HLG10, LOG 10-bit, AV1, VP9 WebM, HEVC, H.264."
                )
            },
            confirmButton = {
                TextButton(onClick = { showAboutDialog = false }) {
                    Text("Close", color = StudioAmber)
                }
            }
        )
    }

    if (showBackendUrlDialog) {
        BackendUrlConfigDialog(
            initialUrl = s.backendBaseUrl,
            onSave = onSaveBackendUrl,
            onDismiss = { showBackendUrlDialog = false }
        )
    }
}

@Composable
private fun SettingsSectionTitle(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.labelMedium,
        color = MutedSlate,
        fontSize = 12.sp,
        modifier = Modifier.padding(start = 12.dp, top = 8.dp, bottom = 2.dp)
    )
}

@Composable
private fun SettingsGroupCard(content: @Composable () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(SettingsCardSurface)
            .padding(vertical = 4.dp)
    ) {
        content()
    }
}

@Composable
private fun CardDivider() {
    HorizontalDivider(
        color = Color(0xFF2C2C2E),
        thickness = 0.5.dp,
        modifier = Modifier.padding(start = 52.dp, end = 16.dp)
    )
}

@Composable
private fun SettingsNavRow(
    icon: ImageVector,
    title: String,
    trailingValue: String?,
    subtitle: String? = null,
    testTag: String,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 56.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .testTag(testTag),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = CrispOffWhite.copy(alpha = 0.85f),
            modifier = Modifier.size(22.dp)
        )
        Spacer(modifier = Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = CrispOffWhite,
                fontSize = 16.sp
            )
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MutedSlate,
                    fontSize = 12.sp
                )
            }
        }
        if (trailingValue != null) {
            Text(
                text = trailingValue,
                style = MaterialTheme.typography.bodyMedium,
                color = MutedSlate,
                modifier = Modifier.padding(end = 4.dp)
            )
        }
        Icon(
            imageVector = Icons.AutoMirrored.Outlined.KeyboardArrowRight,
            contentDescription = null,
            tint = DimSlate,
            modifier = Modifier.size(20.dp)
        )
    }
}

@Composable
private fun SettingsSwitchRow(
    icon: ImageVector,
    title: String,
    subtitle: String?,
    checked: Boolean,
    testTag: String,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 56.dp)
            .clickable { onCheckedChange(!checked) }
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .testTag(testTag),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = CrispOffWhite.copy(alpha = 0.85f),
            modifier = Modifier.size(22.dp)
        )
        Spacer(modifier = Modifier.width(14.dp))
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 12.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = CrispOffWhite,
                fontSize = 16.sp
            )
            if (subtitle != null) {
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MutedSlate,
                    fontSize = 12.sp,
                    lineHeight = 16.sp
                )
            }
        }
        HonorAmberSwitch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun HonorAmberSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Box(
        modifier = Modifier
            .width(50.dp)
            .height(28.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(if (checked) StudioAmber else Color(0xFF48484C))
            .clickable { onCheckedChange(!checked) }
            .padding(3.dp),
        contentAlignment = if (checked) Alignment.CenterEnd else Alignment.CenterStart
    ) {
        Box(
            modifier = Modifier
                .size(22.dp)
                .clip(CircleShape)
                .background(CrispOffWhite),
            contentAlignment = Alignment.Center
        ) {
            if (checked) {
                Box(
                    modifier = Modifier
                        .width(2.dp)
                        .height(8.dp)
                        .clip(RoundedCornerShape(1.dp))
                        .background(StudioAmber)
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SingleSelectSheet(
    title: String,
    options: List<Pair<Triple<String, String, Boolean>, () -> Unit>>,
    onDismiss: () -> Unit
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = SettingsCardSurface,
        contentColor = CrispOffWhite
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(title, style = MaterialTheme.typography.titleLarge, color = CrispOffWhite)
            Spacer(modifier = Modifier.height(4.dp))
            options.forEach { (meta, action) ->
                val (label, desc, selected) = meta
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 52.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(if (selected) Color(0xFF2C2618) else GraphiteSurface)
                        .border(1.dp, if (selected) StudioAmber else SlateBorder, RoundedCornerShape(14.dp))
                        .clickable(onClick = action)
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(label, style = MaterialTheme.typography.titleMedium, color = CrispOffWhite)
                        Text(desc, style = MaterialTheme.typography.bodySmall, color = MutedSlate)
                    }
                    RadioButton(
                        selected = selected,
                        onClick = action,
                        colors = RadioButtonDefaults.colors(selectedColor = StudioAmber, unselectedColor = MutedSlate)
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun StatusBarCustomizeSheet(
    showHdr: Boolean,
    showFilters: Boolean,
    onToggleHdr: () -> Unit,
    onToggleFilters: () -> Unit,
    onDismiss: () -> Unit
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = SettingsCardSurface,
        contentColor = CrispOffWhite
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text("Customize Status Bar", style = MaterialTheme.typography.titleLarge, color = CrispOffWhite)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Show HDR quick toggle", style = MaterialTheme.typography.titleMedium)
                HonorAmberSwitch(checked = showHdr, onCheckedChange = { onToggleHdr() })
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Show Filters quick toggle", style = MaterialTheme.typography.titleMedium)
                HonorAmberSwitch(checked = showFilters, onCheckedChange = { onToggleFilters() })
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EisStabilizationSheet(
    oisEnabled: Boolean,
    hasOisHardware: Boolean,
    eisEnabled: Boolean,
    horizonLock: Boolean,
    cropMargin: Int,
    onToggleOis: () -> Unit,
    onToggleEis: () -> Unit,
    onToggleHorizon: () -> Unit,
    onMarginChange: (Int) -> Unit,
    onDismiss: () -> Unit
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = SettingsCardSurface,
        contentColor = CrispOffWhite
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text("Stabilization (OIS & Gyro EIS)", style = MaterialTheme.typography.titleLarge, color = CrispOffWhite)
            Text(
                text = if (hasOisHardware) {
                    "Optical lens stabilization (OIS) + Gyroscope EIS & Horizon Lock supported."
                } else {
                    "Camera probe reports no OIS hardware on this sensor — Gyroscope EIS & Horizon Lock handle stabilization."
                },
                style = MaterialTheme.typography.bodySmall,
                color = if (hasOisHardware) TelemetryEmerald else StudioAmber
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Optical IS (OIS)", style = MaterialTheme.typography.titleMedium)
                    Text(
                        text = if (hasOisHardware) "Hardware lens actuator active" else "Software fallback to Gyro EIS",
                        style = MaterialTheme.typography.bodySmall,
                        color = MutedSlate
                    )
                }
                HonorAmberSwitch(checked = oisEnabled, onCheckedChange = { onToggleOis() })
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Gyroscope EIS", style = MaterialTheme.typography.titleMedium)
                HonorAmberSwitch(checked = eisEnabled, onCheckedChange = { onToggleEis() })
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Horizon Lock", style = MaterialTheme.typography.titleMedium)
                HonorAmberSwitch(checked = horizonLock, onCheckedChange = { onToggleHorizon() })
            }
            Text("EIS Crop Margin: $cropMargin%", style = MaterialTheme.typography.labelMedium, color = TelemetryEmerald)
            Slider(
                value = cropMargin.toFloat(),
                onValueChange = { onMarginChange(it.toInt()) },
                valueRange = 10f..25f,
                steps = 2,
                colors = SliderDefaults.colors(thumbColor = StudioAmber, activeTrackColor = StudioAmber)
            )
        }
    }
}
