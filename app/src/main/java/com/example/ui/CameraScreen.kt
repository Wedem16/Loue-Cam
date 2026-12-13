package com.example.ui

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.os.Build
import android.os.PowerManager
import android.util.Size
import android.view.Surface
import android.view.TextureView
import android.view.WindowManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CameraAlt
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.R
import com.example.ai.AiPhotoEditorViewModel
import com.example.camera.model.AspectRatioOption
import com.example.camera.model.CameraFilter
import com.example.camera.model.CameraLogProfile
import com.example.camera.model.CameraMode
import com.example.camera.model.CameraUiState
import com.example.camera.model.MoreSubMode
import com.example.camera.model.VideoFormatOption
import com.example.camera.processing.CameraLogEngine
import com.example.camera.processing.ImageProcessingPipeline
import com.example.camera.viewmodel.CameraViewModel
import com.example.ui.components.AiEnhancementStatusPill
import com.example.ui.components.AiPhotoEditorSheet
import com.example.ui.components.CloudAiConsentDialog
import com.example.ui.components.DraggableFloatingShutter
import com.example.ui.components.EnhancementQueueSheet
import com.example.ui.components.FilterStripBar
import com.example.ui.components.HardwareDiagnosticsSheet
import com.example.ui.components.HonorBottomDeck
import com.example.ui.components.HonorTopBar
import com.example.ui.components.MoreModesOverlay
import com.example.ui.components.ProModeOverlay
import com.example.ui.components.QuickControlsDrawerOverlay
import com.example.ui.components.QuickPreviewSheet
import com.example.ui.components.SettingsScreen
import com.example.ui.components.VideoSpecificationsSheet
import com.example.ui.components.ViewfinderExposureControl
import com.example.ui.components.ViewfinderOverlays
import com.example.ui.components.ViewfinderZoomAndSideTools
import com.example.ui.theme.CharcoalDeck
import com.example.ui.theme.CrispOffWhite
import com.example.ui.theme.GraphiteSurface
import com.example.ui.theme.MutedSlate
import com.example.ui.theme.ObsidianCanvas
import com.example.ui.theme.RecordCrimson
import com.example.ui.theme.SettingsCardSurface
import com.example.ui.theme.SlateBorder
import com.example.ui.theme.StudioAmber
import com.example.ui.theme.TelemetryEmerald

@Composable
fun CameraScreen(
    viewModel: CameraViewModel,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val previewAspectRatio by viewModel.previewAspectRatio.collectAsStateWithLifecycle()
    val previewSize by viewModel.previewSize.collectAsStateWithLifecycle()

    val requiredPermissions = rememberRequiredPermissions()
    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        val camGranted = grants[Manifest.permission.CAMERA]
            ?: hasPermission(context, Manifest.permission.CAMERA)
        val audioGranted = grants[Manifest.permission.RECORD_AUDIO]
            ?: hasPermission(context, Manifest.permission.RECORD_AUDIO)
        val legacyStorageGranted = if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) {
            grants[Manifest.permission.WRITE_EXTERNAL_STORAGE]
                ?: hasPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE)
        } else {
            true
        }
        val locationGranted = hasPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION)
        viewModel.updatePermissions(camGranted, audioGranted, legacyStorageGranted, locationGranted)
    }

    val locationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        viewModel.updatePermissions(
            hasCamera = uiState.hasCameraPermission,
            hasAudio = uiState.hasAudioPermission,
            hasLegacyStorage = uiState.hasLegacyStoragePermission,
            hasLocation = granted
        )
    }

    LaunchedEffect(Unit) {
        val cam = hasPermission(context, Manifest.permission.CAMERA)
        val audio = hasPermission(context, Manifest.permission.RECORD_AUDIO)
        val legacy = if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) {
            hasPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE)
        } else {
            true
        }
        val loc = hasPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION)
        viewModel.updatePermissions(cam, audio, legacy, loc)
        if (!cam) {
            permissionLauncher.launch(requiredPermissions)
        }
    }

    DisposableEffect(lifecycleOwner) {
        viewModel.bindLifecycleOwner(lifecycleOwner)
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    viewModel.onLifecycleResume(getDisplayRotation(context))
                }
                Lifecycle.Event.ON_PAUSE -> {
                    viewModel.onLifecyclePause()
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            viewModel.bindLifecycleOwner(null)
        }
    }

    DisposableEffect(uiState.settings.sustainedPerformanceEnabled, uiState.isRecording, context) {
        val activity = context as? Activity
        val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        // Never throttle CPU/GPU clocks with sustainedPerformanceMode during active video recording
        val enableSustained = uiState.settings.sustainedPerformanceEnabled && !uiState.isRecording
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N &&
            activity != null &&
            powerManager?.isSustainedPerformanceModeSupported == true
        ) {
            runCatching {
                activity.window.setSustainedPerformanceMode(enableSustained)
            }
        }
        onDispose {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N &&
                activity != null &&
                powerManager?.isSustainedPerformanceModeSupported == true
            ) {
                runCatching { activity.window.setSustainedPerformanceMode(false) }
            }
        }
    }

    if (uiState.showSettingsScreen) {
        SettingsScreen(
            uiState = uiState,
            onBack = { viewModel.setSettingsScreenVisible(false) },
            onUpdateSettings = viewModel::updateSettings,
            onSetPhotoFormat = viewModel::setPhotoFormat,
            onToggleAutoAiEnhance = viewModel::toggleAiEnhance,
            onSetNightSkyDenoise = viewModel::setNightSkyDenoiseMode,
            onSetVideoResFps = viewModel::setVideoResolutionAndFps,
            onSetVideoFormat = viewModel::setVideoFormat,
            onSetVideoBitrate = viewModel::setVideoBitrate,
            onSelectLogProfile = { profile -> viewModel.selectLogProfile(profile, fromProMode = false) },
            onToggleOis = viewModel::setOisEnabled,
            onRequestLocationTag = {
                if (!hasPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION)) {
                    locationPermissionLauncher.launch(Manifest.permission.ACCESS_COARSE_LOCATION)
                }
            },
            onOpenDiagnostics = { viewModel.setDiagnosticsSheetVisible(true) },
            onRestoreDefaults = viewModel::restoreDefaultSettings,
            onSaveBackendUrl = viewModel::setBackendBaseUrl,
            onOpenCloudConsent = viewModel::openCloudConsentPrompt,
            onRevokeCloudConsent = viewModel::revokeCloudAiConsent
        )
    } else {
        BoxWithConstraints(
            modifier = modifier
                .fillMaxSize()
                .background(ObsidianCanvas)
        ) {
            val isExpandedWidth = maxWidth >= 720.dp

            if (!uiState.hasCameraPermission) {
                PermissionRequestView(
                    onRequestPermissions = { permissionLauncher.launch(requiredPermissions) },
                    modifier = Modifier
                        .fillMaxSize()
                        .statusBarsPadding()
                        .navigationBarsPadding()
                )
            } else if (isExpandedWidth) {
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .statusBarsPadding()
                        .navigationBarsPadding()
                ) {
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                    ) {
                        HonorTopBar(
                            uiState = uiState,
                            onToggleAiScan = viewModel::toggleAiEnhance,
                            onCycleFlash = viewModel::cycleFlashMode,
                            onToggleFilterStrip = viewModel::toggleFilterStrip,
                            onTogglePhotoHdr = viewModel::togglePhotoHdr,
                            onToggleLivePhoto = viewModel::toggleLivePhoto,
                            onToggleQuickDrawer = viewModel::toggleQuickControlsDrawer,
                            onCycleProFormat = viewModel::cycleProFormat,
                            onOpenVideoSpecPicker = viewModel::toggleVideoSpecPicker,
                            onOpenDiagnostics = { viewModel.setDiagnosticsSheetVisible(true) },
                            onOpenSettings = { viewModel.setSettingsScreenVisible(true) }
                        )
                        CameraViewfinderArea(
                            uiState = uiState,
                            previewAspectRatio = previewAspectRatio,
                            previewSize = previewSize,
                            viewModel = viewModel,
                            context = context,
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth()
                        )
                    }

                    Column(
                        modifier = Modifier
                            .width(340.dp)
                            .fillMaxHeight()
                            .background(ObsidianCanvas),
                        verticalArrangement = Arrangement.Bottom
                    ) {
                        HonorBottomDeck(
                            uiState = uiState,
                            onSelectMode = viewModel::selectMode,
                            onToggleQuickDrawer = viewModel::toggleQuickControlsDrawer,
                            onShutterClick = viewModel::onShutterClick,
                            onShutterLongPress = viewModel::onShutterLongPressBurst,
                            onSwitchFacing = viewModel::switchCameraFacing,
                            onToggleProVideo = { viewModel.toggleProVideoMode() },
                            onOpenQuickPreview = { viewModel.setQuickPreviewSheetVisible(true) }
                        )
                    }
                }
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .statusBarsPadding()
                        .navigationBarsPadding()
                ) {
                    HonorTopBar(
                        uiState = uiState,
                        onToggleAiScan = viewModel::toggleAiEnhance,
                        onCycleFlash = viewModel::cycleFlashMode,
                        onToggleFilterStrip = viewModel::toggleFilterStrip,
                        onTogglePhotoHdr = viewModel::togglePhotoHdr,
                        onToggleLivePhoto = viewModel::toggleLivePhoto,
                        onToggleQuickDrawer = viewModel::toggleQuickControlsDrawer,
                        onCycleProFormat = viewModel::cycleProFormat,
                        onOpenVideoSpecPicker = viewModel::toggleVideoSpecPicker,
                        onOpenDiagnostics = { viewModel.setDiagnosticsSheetVisible(true) },
                        onOpenSettings = { viewModel.setSettingsScreenVisible(true) }
                    )

                    CameraViewfinderArea(
                        uiState = uiState,
                        previewAspectRatio = previewAspectRatio,
                        previewSize = previewSize,
                        viewModel = viewModel,
                        context = context,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                    )

                    HonorBottomDeck(
                        uiState = uiState,
                        onSelectMode = viewModel::selectMode,
                        onToggleQuickDrawer = viewModel::toggleQuickControlsDrawer,
                        onShutterClick = viewModel::onShutterClick,
                        onShutterLongPress = viewModel::onShutterLongPressBurst,
                        onSwitchFacing = viewModel::switchCameraFacing,
                        onToggleProVideo = { viewModel.toggleProVideoMode() },
                        onOpenQuickPreview = { viewModel.setQuickPreviewSheetVisible(true) }
                    )
                }
            }

            // Countdown Timer Overlay (when Timer 2s/5s/10s is active)
            if (uiState.countdownRemainingSec > 0) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color(0x66000000)),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "${uiState.countdownRemainingSec}",
                        style = MaterialTheme.typography.displaySmall,
                        color = StudioAmber,
                        fontSize = 72.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            // Screen-off recording power-save dim overlay (after 2 min recording)
            if (uiState.isScreenDimmedForRecording) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color(0xF5000000))
                        .clickable { viewModel.onTapToFocus(0.5f, 0.5f) },
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "Screen-off Recording Active\nTap screen to wake viewfinder",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MutedSlate,
                        textAlign = TextAlign.Center
                    )
                }
            }

            // Status / HDR / Processing Banner
            val bannerText = uiState.processingBannerText ?: uiState.statusMessage
            AnimatedVisibility(
                visible = bannerText != null,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .padding(top = 60.dp, start = 20.dp, end = 20.dp)
            ) {
                if (bannerText != null) {
                    Text(
                        text = bannerText,
                        style = MaterialTheme.typography.labelMedium,
                        color = CrispOffWhite,
                        modifier = Modifier
                            .clip(RoundedCornerShape(12.dp))
                            .background(SettingsCardSurface.copy(alpha = 0.94f))
                            .border(1.dp, StudioAmber.copy(alpha = 0.7f), RoundedCornerShape(12.dp))
                            .padding(horizontal = 14.dp, vertical = 8.dp)
                            .testTag("status_banner")
                    )
                }
            }
        }
    }

    if (uiState.showVideoSpecPicker) {
        VideoSpecificationsSheet(
            uiState = uiState,
            onSelectResFps = viewModel::setVideoResolutionAndFps,
            onSelectFormat = viewModel::setVideoFormat,
            onSelectBitrate = viewModel::setVideoBitrate,
            onSelectLogProfile = { profile -> viewModel.selectLogProfile(profile, fromProMode = false) },
            onToggleOis = { viewModel.setOisEnabled(!uiState.settings.oisEnabled) },
            onToggleEis = { viewModel.updateSettings { it.copy(eisEnabled = !it.eisEnabled) } },
            onToggleHorizonLock = {
                viewModel.updateSettings {
                    val next = !it.horizonLockEnabled
                    it.copy(horizonLockEnabled = next, eisEnabled = if (next) true else it.eisEnabled)
                }
            },
            onCropMarginChange = { m -> viewModel.updateSettings { it.copy(eisCropMarginPercent = m) } },
            onDismiss = viewModel::toggleVideoSpecPicker
        )
    }

    if (uiState.showDiagnosticsSheet) {
        HardwareDiagnosticsSheet(
            uiState = uiState,
            onSelectCamera = viewModel::selectCameraDevice,
            onDismiss = { viewModel.setDiagnosticsSheetVisible(false) }
        )
    }

    if (uiState.showQuickPreviewSheet) {
        QuickPreviewSheet(
            uiState = uiState,
            onEnhanceOffline = { uri, done -> viewModel.enhancePhotoOffline(uri, done) },
            onRetryCloudEnhancement = viewModel::retryEnhancementJob,
            onOpenAiEditor = { uri -> viewModel.openAiEditor(uri) },
            onDismiss = { viewModel.setQuickPreviewSheetVisible(false) }
        )
    }

    if (uiState.showAiEditorSheet) {
        val aiEditorViewModel: AiPhotoEditorViewModel = viewModel()
        AiPhotoEditorSheet(
            targetUri = uiState.aiEditorTargetUri,
            editorViewModel = aiEditorViewModel,
            onSaveEditedJpeg = viewModel::saveAiEditedJpeg,
            onDismiss = { viewModel.closeAiEditor() }
        )
    }

    if (uiState.showCloudConsentDialog) {
        CloudAiConsentDialog(
            pendingFileName = uiState.pendingConsentFileName,
            backendUrl = uiState.settings.backendBaseUrl,
            onAllowCloudAi = { viewModel.grantCloudAiConsent(allowCloudUpload = true) },
            onUseOfflineOnly = { viewModel.grantCloudAiConsent(allowCloudUpload = false) },
            onDisableAutoAi = {
                viewModel.grantCloudAiConsent(
                    allowCloudUpload = false,
                    disableAutoEnhanceCompletely = true
                )
            },
            onDismiss = viewModel::dismissCloudConsentDialog
        )
    }

    if (uiState.showEnhancementQueueSheet) {
        EnhancementQueueSheet(
            jobs = uiState.enhancementJobs,
            onRetryJob = viewModel::retryEnhancementJob,
            onPreviewEnhancedUri = { _ ->
                viewModel.setEnhancementQueueSheetVisible(false)
                viewModel.setQuickPreviewSheetVisible(true)
            },
            onClearCompleted = viewModel::clearCompletedEnhancementJobs,
            onOpenSettings = { viewModel.setSettingsScreenVisible(true) },
            onDismiss = { viewModel.setEnhancementQueueSheetVisible(false) }
        )
    }
}

@Composable
private fun CameraViewfinderArea(
    uiState: CameraUiState,
    previewAspectRatio: Float,
    previewSize: Size,
    viewModel: CameraViewModel,
    context: Context,
    modifier: Modifier = Modifier
) {
    val isMoreGrid = uiState.activeMode == CameraMode.MORE && uiState.activeMoreSubMode == MoreSubMode.NONE
    val isVideo = uiState.activeMode == CameraMode.VIDEO ||
        (uiState.activeMode == CameraMode.PRO && uiState.proControls.isVideoMode) ||
        (uiState.activeMode == CameraMode.MORE &&
            (uiState.activeMoreSubMode == MoreSubMode.SLOW_MO ||
                uiState.activeMoreSubMode == MoreSubMode.TIME_LAPSE ||
                uiState.activeMoreSubMode == MoreSubMode.MULTI_VIDEO))
    val isUnderwater = uiState.activeMode == CameraMode.MORE && uiState.activeMoreSubMode == MoreSubMode.UNDERWATER

    val displayRotation = getDisplayRotation(context)
    val sensorOrientationDeg = uiState.activeCamera?.sensorOrientationDeg ?: 90
    val latestPreviewSize by rememberUpdatedState(previewSize)
    val latestSensorOrientation by rememberUpdatedState(sensorOrientationDeg)
    val latestZoomRatio by rememberUpdatedState(uiState.zoomRatio)
    var textureViewRef by remember { mutableStateOf<TextureView?>(null) }

    var lastAppliedTransformKey by remember { mutableStateOf("") }
    // Collect WITHOUT `by` delegation so reading `telemetryState.value` strictly inside
    // graphicsLayer {} NEVER triggers CameraViewfinderArea recomposition!
    val telemetryState = viewModel.telemetryFlow.collectAsStateWithLifecycle()

    LaunchedEffect(
        uiState.activeMode,
        uiState.proControls.isVideoMode,
        uiState.showHistogram,
        uiState.isRecording,
        textureViewRef
    ) {
        // Never stall the GL/Surface queue with TextureView.getBitmap during active video recording
        val sampleVideoHistogram = uiState.activeMode == CameraMode.PRO &&
            uiState.proControls.isVideoMode &&
            uiState.showHistogram &&
            !uiState.isRecording
        if (!sampleVideoHistogram) return@LaunchedEffect
        while (true) {
            val tv = textureViewRef
            if (tv != null && tv.isAvailable) {
                val bmp = tv.getBitmap(64, 48)
                if (bmp != null) {
                    viewModel.updateHistogramFromBitmap(bmp)
                    bmp.recycle()
                }
            }
            kotlinx.coroutines.delay(250L)
        }
    }

    val activeLogProfile = uiState.activeLogProfile
    val hdrRollOffPreview = uiState.isPhotoHdrEnabled && uiState.settings.realisticHdrFusion && !isVideo
    val liveFilterEffect = remember(
        uiState.activeFilter,
        isUnderwater,
        activeLogProfile,
        uiState.settings.gpuAccelerationEnabled,
        hdrRollOffPreview
    ) {
        val hasVisualEffect = uiState.activeFilter != CameraFilter.ORIGINAL ||
            isUnderwater ||
            activeLogProfile != CameraLogProfile.NONE ||
            hdrRollOffPreview
        if (!hasVisualEffect) {
            null
        } else {
            val matrix = ImageProcessingPipeline.colorMatrixForFilter(uiState.activeFilter)
            if (isUnderwater) {
                matrix.postConcat(ImageProcessingPipeline.underwaterColorMatrix())
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && uiState.settings.gpuAccelerationEnabled) {
                val shader = CameraLogEngine.createAgslPreviewShader(
                    profile = activeLogProfile,
                    realisticHdrRollOff = hdrRollOffPreview,
                    colorMatrixValues = matrix.array
                )
                android.graphics.RenderEffect
                    .createRuntimeShaderEffect(shader, "inputShader")
                    .asComposeRenderEffect()
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                (uiState.activeFilter != CameraFilter.ORIGINAL || isUnderwater || activeLogProfile != CameraLogProfile.NONE)
            ) {
                if (activeLogProfile != CameraLogProfile.NONE) {
                    matrix.postConcat(CameraLogEngine.previewColorMatrixForLog(activeLogProfile))
                }
                android.graphics.RenderEffect
                    .createColorFilterEffect(ColorMatrixColorFilter(matrix))
                    .asComposeRenderEffect()
            } else {
                null
            }
        }
    }

    Box(
        modifier = modifier
            .clipToBounds()
            .background(ObsidianCanvas)
            .pointerInput(isMoreGrid) {
                if (!isMoreGrid) {
                    detectTransformGestures { _, _, zoom, _ ->
                        if (zoom != 1f) {
                            viewModel.updateZoomRatio(latestZoomRatio * zoom)
                        }
                    }
                }
            }
            .pointerInput(isMoreGrid) {
                if (!isMoreGrid) {
                    detectTapGestures { offset ->
                        val nx = (offset.x / size.width.toFloat().coerceAtLeast(1f)).coerceIn(0f, 1f)
                        val ny = (offset.y / size.height.toFloat().coerceAtLeast(1f)).coerceIn(0f, 1f)
                        viewModel.onTapToFocus(nx, ny)
                    }
                }
            }
            .testTag("camera_viewfinder_box"),
        contentAlignment = Alignment.Center
    ) {
        val hwMaxZoom = uiState.activeCamera?.zoomRatioRange?.endInclusive ?: 8f
        val residualZoomScale = if (uiState.zoomRatio > hwMaxZoom) {
            (uiState.zoomRatio / hwMaxZoom).coerceIn(1f, 30f)
        } else {
            1f
        }
        // Only apply preview software-EIS crop/transform when Horizon Lock is active (or in Photo mode);
        // during standard Video recording, hardware OIS/EIS stabilizes cleanly with zero GPU transform overhead!
        val applySoftwarePreviewEis = uiState.settings.eisEnabled &&
            uiState.zoomRatio >= 0.95f &&
            (!isVideo || uiState.settings.horizonLockEnabled)
        val eisScale = if (applySoftwarePreviewEis) {
            1f + (uiState.settings.eisCropMarginPercent / 100f) * 0.65f
        } else {
            1f
        }
        val previewScale = eisScale * residualZoomScale

        BoxWithConstraints(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center
        ) {
            val availW = maxWidth
            val availH = maxHeight
            val isPortraitDisplay = displayRotation == Surface.ROTATION_0 ||
                displayRotation == Surface.ROTATION_180
            val selectedRatioOption = if (isVideo) {
                uiState.settings.videoAspectRatio
            } else {
                uiState.settings.photoAspectRatio
            }

            val availRatio = (availW.value / availH.value.coerceAtLeast(1f)).coerceIn(0.35f, 2.8f)
            val normalizedLongRatio = if (availRatio >= 1f) availRatio else (1f / availRatio)
            LaunchedEffect(normalizedLongRatio) {
                viewModel.updateFullViewportRatio(normalizedLongRatio)
            }
            val targetRatio = when (selectedRatioOption) {
                AspectRatioOption.RATIO_4_3 -> if (isPortraitDisplay) 3f / 4f else 4f / 3f
                AspectRatioOption.RATIO_16_9 -> if (isPortraitDisplay) 9f / 16f else 16f / 9f
                AspectRatioOption.RATIO_1_1 -> 1f
                AspectRatioOption.RATIO_FULL -> availRatio
            }.coerceIn(0.4f, 2.5f)

            val (frameWidth, frameHeight) = if (availRatio > targetRatio) {
                (availH * targetRatio) to availH
            } else {
                availW to (availW / targetRatio)
            }

            Box(
                modifier = Modifier
                    .width(frameWidth)
                    .height(frameHeight)
                    .clipToBounds()
            ) {
                AndroidView(
                    factory = { ctx ->
                        TextureView(ctx).apply {
                            textureViewRef = this
                            surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                                override fun onSurfaceTextureAvailable(
                                    surface: SurfaceTexture,
                                    width: Int,
                                    height: Int
                                ) {
                                    val rot = getDisplayRotation(ctx)
                                    viewModel.onSurfaceTextureAvailable(surface, rot)
                                    configureTextureTransform(
                                        textureView = this@apply,
                                        viewWidth = width,
                                        viewHeight = height,
                                        bufferSize = latestPreviewSize,
                                        sensorOrientationDeg = latestSensorOrientation,
                                        displayRotation = rot
                                    )
                                }

                                override fun onSurfaceTextureSizeChanged(
                                    surface: SurfaceTexture,
                                    width: Int,
                                    height: Int
                                ) {
                                    configureTextureTransform(
                                        textureView = this@apply,
                                        viewWidth = width,
                                        viewHeight = height,
                                        bufferSize = latestPreviewSize,
                                        sensorOrientationDeg = latestSensorOrientation,
                                        displayRotation = getDisplayRotation(ctx)
                                    )
                                }

                                override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
                                    if (textureViewRef === this@apply) {
                                        textureViewRef = null
                                    }
                                    viewModel.onSurfaceTextureDestroyed()
                                    return true
                                }

                                override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit
                            }
                        }
                    },
                    update = { textureView ->
                        if (textureViewRef !== textureView) {
                            textureViewRef = textureView
                        }
                        if (textureView.width > 0 && textureView.height > 0) {
                            val key = "${textureView.width}x${textureView.height}_${previewSize.width}x${previewSize.height}_${sensorOrientationDeg}_$displayRotation"
                            if (key != lastAppliedTransformKey) {
                                lastAppliedTransformKey = key
                                configureTextureTransform(
                                    textureView = textureView,
                                    viewWidth = textureView.width,
                                    viewHeight = textureView.height,
                                    bufferSize = previewSize,
                                    sensorOrientationDeg = sensorOrientationDeg,
                                    displayRotation = displayRotation
                                )
                            }
                        }
                    },
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            scaleX = previewScale
                            scaleY = previewScale
                            if (applySoftwarePreviewEis) {
                                val t = telemetryState.value
                                translationX = t.eisOffsetX * size.width
                                translationY = t.eisOffsetY * size.height
                                rotationZ = t.horizonCompensationDeg
                            } else {
                                translationX = 0f
                                translationY = 0f
                                rotationZ = 0f
                            }
                            renderEffect = liveFilterEffect
                        }
                        .testTag("camera_texture_view")
                )

                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S && uiState.activeFilter != CameraFilter.ORIGINAL) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color(uiState.activeFilter.swatchHex).copy(alpha = 0.14f))
                    )
                }

                if (uiState.isCapturing) {
                    // Subtle perimeter pulse avoids dark scrim flicker over live camera frames
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .border(2.dp, CrispOffWhite.copy(alpha = 0.78f))
                    )
                }

                if (!isMoreGrid) {
                    ViewfinderOverlays(
                        gridOverlay = uiState.settings.gridOverlay,
                        showLevelOverlay = uiState.settings.levelEnabled,
                        isEisActive = uiState.settings.eisEnabled,
                        isHorizonLockActive = uiState.settings.horizonLockEnabled,
                        eisCropMarginPercent = uiState.settings.eisCropMarginPercent,
                        telemetryFlow = viewModel.telemetryFlow,
                        focusReticle = uiState.focusReticle,
                        detectedFacesFlow = viewModel.detectedFacesFlow,
                        showFaceBoxes = uiState.settings.faceDetectionEnabled && !uiState.isRecording
                    )
                }

                // Isolated Live Video Telemetry HUD — collects liveVideoTelemetryFlow directly so 500ms updates
                // NEVER recompose CameraScreen or CameraViewfinderArea!
                if (uiState.isRecording) {
                    VideoLiveTelemetryBadge(
                        telemetryFlow = viewModel.liveVideoTelemetryFlow,
                        fallbackResShortLabel = uiState.settings.videoResolution.shortLabel,
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .padding(10.dp)
                    )
                }
            }
        }

        // Active sub-mode chip when launched from MORE (e.g. SLOW-MO, TIME-LAPSE, PANORAMA, etc.)
        if (uiState.activeMode == CameraMode.MORE && uiState.activeMoreSubMode != MoreSubMode.NONE) {
            Row(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 10.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color(0x991C1C1E))
                    .clickable { viewModel.selectMode(CameraMode.MORE) }
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = uiState.activeMoreSubMode.label,
                    style = MaterialTheme.typography.labelMedium,
                    color = StudioAmber
                )
                Text(
                    text = "×",
                    style = MaterialTheme.typography.labelMedium,
                    color = CrispOffWhite
                )
            }
        }

        // Active Cloud AI Enhancement Status Pill (Processing / Queued / Enhanced / Failed)
        if (uiState.enhancementJobs.isNotEmpty() && !isMoreGrid) {
            AiEnhancementStatusPill(
                jobs = uiState.enhancementJobs,
                onClick = { viewModel.setEnhancementQueueSheetVisible(true) },
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = if (uiState.activeMode == CameraMode.PRO) 58.dp else 10.dp, end = 12.dp)
            )
        }

        // Active Log profile & GPU badge pill when Log curve is enabled
        if (uiState.activeLogProfile != CameraLogProfile.NONE) {
            val padTop = if (uiState.activeMode == CameraMode.PRO) 58.dp else 10.dp
            Text(
                text = "${uiState.activeLogProfile.shortLabel}${if (uiState.settings.gpuAccelerationEnabled) " · GPU" else ""}",
                style = MaterialTheme.typography.labelSmall,
                color = StudioAmber,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = padTop)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color(0xA6000000))
                    .border(1.dp, StudioAmber.copy(alpha = 0.6f), RoundedCornerShape(12.dp))
                    .padding(horizontal = 10.dp, vertical = 4.dp)
                    .testTag("viewfinder_log_gpu_badge")
            )
        }

        // Floating REC / BURST / PANORAMA status pill (isolated from parent recomposition)
        if (uiState.isRecording || uiState.burstCount > 0 || uiState.panoramaFrameCount > 0) {
            val pillTopPad = if (uiState.activeMode == CameraMode.PRO) 60.dp else 12.dp
            if (uiState.isRecording) {
                RecordingTimerStatusPill(
                    elapsedSecFlow = viewModel.recordingElapsedSecFlow,
                    telemetryFlow = viewModel.liveVideoTelemetryFlow,
                    fallbackResShortLabel = uiState.settings.videoResolution.shortLabel,
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = pillTopPad)
                )
            } else {
                Row(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = pillTopPad)
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color(0xC0141418))
                        .border(1.dp, StudioAmber.copy(alpha = 0.75f), RoundedCornerShape(14.dp))
                        .padding(horizontal = 12.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    if (uiState.burstCount > 0) {
                        Text(
                            text = "BURST ×${uiState.burstCount}",
                            style = MaterialTheme.typography.labelLarge,
                            color = StudioAmber,
                            fontWeight = FontWeight.SemiBold
                        )
                    } else {
                        Text(
                            text = "PANORAMA ${uiState.panoramaFrameCount}/4",
                            style = MaterialTheme.typography.labelLarge,
                            color = StudioAmber,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
        }

        // Active 30s Long Exposure Progress Pill
        if (uiState.longExposureRemainingSec > 0) {
            Text(
                text = "EXPOSING ${uiState.longExposureRemainingSec}s / ${uiState.longExposureTotalSec}s · Tap shutter to save now",
                style = MaterialTheme.typography.labelMedium,
                color = CrispOffWhite,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .align(Alignment.Center)
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color(0xC8141418))
                    .border(1.dp, StudioAmber, RoundedCornerShape(14.dp))
                    .padding(horizontal = 14.dp, vertical = 8.dp)
                    .testTag("long_exposure_timer_label")
            )
        }

        // Pro Mode Overlay (Screenshot 8)
        if (uiState.activeMode == CameraMode.PRO) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 78.dp)
            ) {
                ViewfinderZoomAndSideTools(
                    uiState = uiState,
                    onSelectLens = viewModel::selectCameraDevice,
                    onZoomChange = viewModel::updateZoomRatio,
                    onTriggerAiButtonAction = viewModel::triggerConfiguredAiButtonAction,
                    onToggleFilmLut = viewModel::toggleFilmLut,
                    onSelectFilter = viewModel::selectFilter,
                    onOpenAiEditor = { viewModel.openAiEditor() }
                )
            }
            ProModeOverlay(
                uiState = uiState,
                onSelectParam = viewModel::setSelectedProParamIndex,
                onUpdatePro = viewModel::updateProControls,
                onSelectLog = { profile -> viewModel.selectLogProfile(profile, fromProMode = true) },
                onToggleProVideo = { isVid -> viewModel.toggleProVideoMode(isVid) },
                onResetPro = viewModel::resetProControls,
                onOpenDiagnostics = { viewModel.setDiagnosticsSheetVisible(true) }
            )
        } else if (!isMoreGrid && !uiState.showQuickControlsDrawer) {
            // Zoom & Right Side Tools (Screenshot 7)
            ViewfinderZoomAndSideTools(
                uiState = uiState,
                onSelectLens = viewModel::selectCameraDevice,
                onZoomChange = viewModel::updateZoomRatio,
                onTriggerAiButtonAction = viewModel::triggerConfiguredAiButtonAction,
                onToggleFilmLut = viewModel::toggleFilmLut,
                onSelectFilter = viewModel::selectFilter,
                onOpenAiEditor = { viewModel.openAiEditor() },
                modifier = Modifier.align(Alignment.BottomCenter)
            )
        }

        // Live Filter Strip
        FilterStripBar(
            visible = uiState.showFilterStrip && !isMoreGrid,
            activeFilter = uiState.activeFilter,
            onSelectFilter = viewModel::selectFilter,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 64.dp)
        )

        // Frosted Quick Control Drawer (Screenshot 2)
        QuickControlsDrawerOverlay(
            uiState = uiState,
            onCycleFlash = viewModel::cycleFlashMode,
            onOpenVideoSpecs = viewModel::toggleVideoSpecPicker,
            onCycleAspectRatio = {
                val options = AspectRatioOption.entries
                if (isVideo) {
                    val vidOpts = listOf(AspectRatioOption.RATIO_16_9, AspectRatioOption.RATIO_FULL)
                    val next = vidOpts[(vidOpts.indexOf(uiState.settings.videoAspectRatio) + 1) % vidOpts.size]
                    viewModel.updateSettings { it.copy(videoAspectRatio = next) }
                } else {
                    val next = options[(options.indexOf(uiState.settings.photoAspectRatio) + 1) % options.size]
                    viewModel.updateSettings { it.copy(photoAspectRatio = next) }
                }
            },
            onToggleMuteAudio = {
                viewModel.updateSettings { it.copy(muteAudioAndShutter = !it.muteAudioAndShutter) }
            },
            onToggleFilters = viewModel::toggleFilterStrip,
            onCycleGridlines = viewModel::cycleGridOverlay,
            onToggleLevel = viewModel::toggleLevelOverlay,
            onToggleAutoLevel = viewModel::toggleAutoLevel,
            onToggleFaceDetection = viewModel::toggleFaceDetection,
            onToggleFullRes = viewModel::toggleFullResolution,
            onCyclePhotoFormat = viewModel::cyclePhotoFormat,
            onToggleAiEnhance = viewModel::toggleAiEnhance,
            onCycleNightSkyDenoise = viewModel::cycleNightSkyDenoiseMode,
            onCycleTimer = {
                val cycle = listOf(0, 2, 5, 10)
                val next = cycle[(cycle.indexOf(uiState.settings.timerSeconds) + 1) % cycle.size]
                viewModel.updateSettings { it.copy(timerSeconds = next) }
            },
            onOpenSettings = { viewModel.setSettingsScreenVisible(true) },
            onCollapse = viewModel::toggleQuickControlsDrawer,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 6.dp)
        )

        // Draggable Floating Shutter (when enabled in Settings)
        if (uiState.settings.floatingShutterEnabled && !isMoreGrid) {
            DraggableFloatingShutter(
                onClick = viewModel::onShutterClick,
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .padding(end = 18.dp)
            )
        }

        // Live Adjustable Exposure (EV) slider on viewfinder (works in RAW Video, Video, Photo, Night, Portrait & during recording)
        val isManualAeLocked = uiState.activeMode == CameraMode.PRO &&
            (!uiState.proControls.isAutoIso || !uiState.proControls.isAutoShutter)
        if (!isMoreGrid && !uiState.showQuickControlsDrawer && !isManualAeLocked) {
            val evRange = uiState.activeCamera?.exposureCompRange
            val evMin = evRange?.lower ?: -12
            val evMax = evRange?.upper ?: 12
            val evStep = uiState.activeCamera?.exposureCompStep ?: (1f / 3f)
            val isRawOrLogVideo = isVideo && (
                uiState.settings.videoFormat == VideoFormatOption.RAW_DNG_VIDEO ||
                    uiState.activeLogProfile != CameraLogProfile.NONE
                )
            ViewfinderExposureControl(
                exposureCompSteps = uiState.proControls.exposureCompSteps,
                minStep = evMin,
                maxStep = evMax,
                stepSize = evStep,
                highlightForRaw = isRawOrLogVideo,
                onExposureChange = viewModel::setExposureCompSteps,
                onResetExposure = viewModel::resetExposureComp,
                modifier = if (uiState.settings.floatingShutterEnabled) {
                    Modifier
                        .align(Alignment.CenterStart)
                        .padding(start = 12.dp)
                } else {
                    Modifier
                        .align(Alignment.CenterEnd)
                        .padding(end = 12.dp)
                }
            )
        }

        // 3x3 MORE Modes Grid Overlay (Screenshot 1)
        if (isMoreGrid) {
            MoreModesOverlay(
                activeCamera = uiState.activeCamera,
                onSelectSubMode = viewModel::selectMoreSubMode
            )
        }
    }
}

@Composable
private fun RecordingTimerStatusPill(
    elapsedSecFlow: kotlinx.coroutines.flow.StateFlow<Long>,
    telemetryFlow: kotlinx.coroutines.flow.StateFlow<com.example.camera.model.VideoCaptureTelemetry>,
    fallbackResShortLabel: String,
    modifier: Modifier = Modifier
) {
    val totalSec by elapsedSecFlow.collectAsStateWithLifecycle()
    val vt by telemetryFlow.collectAsStateWithLifecycle()
    val timeStr = String.format(java.util.Locale.US, "%02d:%02d", totalSec / 60L, totalSec % 60L)
    val resLabel = vt.actualResolutionLabel(fallbackResShortLabel)
    val rawTag = if (vt.isRawVideo) "RAW · " else ""
    val actualFps = vt.actualDisplayFps(isRecording = true)
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(Color(0xC0141418))
            .border(1.dp, RecordCrimson.copy(alpha = 0.85f), RoundedCornerShape(14.dp))
            .padding(horizontal = 12.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(RecordCrimson)
        )
        Text(
            text = "REC $timeStr · $rawTag$resLabel · ${actualFps}fps",
            style = MaterialTheme.typography.labelLarge,
            color = CrispOffWhite,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.testTag("rec_timer_label")
        )
    }
}

@Composable
private fun VideoLiveTelemetryBadge(
    telemetryFlow: kotlinx.coroutines.flow.StateFlow<com.example.camera.model.VideoCaptureTelemetry>,
    fallbackResShortLabel: String,
    modifier: Modifier = Modifier
) {
    val vt by telemetryFlow.collectAsStateWithLifecycle()
    val resTxt = vt.actualResolutionLabel(fallbackResShortLabel)
    val fpsTxt = if (vt.measuredFps >= 1f) {
        String.format(java.util.Locale.US, "%.1f fps", vt.measuredFps.coerceAtMost(vt.requestedFps.toFloat()))
    } else {
        "${vt.actualDisplayFps(isRecording = true)} fps"
    }
    val dropTxt = String.format(java.util.Locale.US, "%.1f%% drop", vt.droppedPercent)
    val modeTxt = when {
        vt.isRawVideo -> vt.activeFormatLabel.ifBlank { "RAW" }
        vt.isHardwareAccelerated -> "HW"
        else -> "SW"
    }
    Text(
        text = "$resTxt · $fpsTxt · $dropTxt · $modeTxt · ${vt.thermalStatusLabel}",
        style = MaterialTheme.typography.labelSmall,
        color = CrispOffWhite,
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(Color(0xA6000000))
            .border(
                1.dp,
                if (vt.isRawVideo) TelemetryEmerald.copy(alpha = 0.7f) else StudioAmber.copy(alpha = 0.55f),
                RoundedCornerShape(8.dp)
            )
            .padding(horizontal = 8.dp, vertical = 4.dp)
            .testTag("video_live_fps_badge")
    )
}

@Composable
private fun PermissionRequestView(
    onRequestPermissions: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier.padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 460.dp)
                .clip(RoundedCornerShape(24.dp))
                .background(CharcoalDeck)
                .border(1.dp, SlateBorder, RoundedCornerShape(24.dp))
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(64.dp)
                    .clip(RoundedCornerShape(18.dp))
                    .background(GraphiteSurface),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Outlined.CameraAlt,
                    contentDescription = null,
                    tint = StudioAmber,
                    modifier = Modifier.size(32.dp)
                )
            }

            Text(
                text = stringResource(R.string.permission_camera_title),
                style = MaterialTheme.typography.titleLarge,
                color = CrispOffWhite,
                textAlign = TextAlign.Center
            )

            Text(
                text = stringResource(R.string.permission_camera_body),
                style = MaterialTheme.typography.bodyMedium,
                color = MutedSlate,
                textAlign = TextAlign.Center
            )

            Spacer(modifier = Modifier.height(4.dp))

            Button(
                onClick = onRequestPermissions,
                colors = ButtonDefaults.buttonColors(
                    containerColor = StudioAmber,
                    contentColor = ObsidianCanvas
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 52.dp)
                    .testTag("grant_camera_permission_button")
            ) {
                Text(
                    text = stringResource(R.string.permission_grant_cta),
                    style = MaterialTheme.typography.labelLarge
                )
            }
        }
    }
}

private fun rememberRequiredPermissions(): Array<String> {
    val perms = mutableListOf(
        Manifest.permission.CAMERA,
        Manifest.permission.RECORD_AUDIO
    )
    if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) {
        perms.add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
    }
    return perms.toTypedArray()
}

private fun hasPermission(context: Context, permission: String): Boolean {
    return ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
}

@Suppress("DEPRECATION")
private fun getDisplayRotation(context: Context): Int {
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        runCatching { context.display.rotation }.getOrDefault(Surface.ROTATION_0)
    } else {
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
        wm?.defaultDisplay?.rotation ?: Surface.ROTATION_0
    }
}

private fun configureTextureTransform(
    textureView: TextureView,
    viewWidth: Int,
    viewHeight: Int,
    bufferSize: Size,
    sensorOrientationDeg: Int,
    displayRotation: Int
) {
    if (viewWidth <= 0 || viewHeight <= 0 || bufferSize.width <= 0 || bufferSize.height <= 0) return

    val viewW = viewWidth.toFloat()
    val viewH = viewHeight.toFloat()
    val matrix = Matrix()
    val viewRect = RectF(0f, 0f, viewW, viewH)
    val centerX = viewRect.centerX()
    val centerY = viewRect.centerY()

    val isPortraitDisplay = displayRotation == Surface.ROTATION_0 ||
        displayRotation == Surface.ROTATION_180
    val sensorIsRotated = sensorOrientationDeg == 90 || sensorOrientationDeg == 270
    val swapDimensions = isPortraitDisplay == sensorIsRotated
    val bufferDisplayW = (if (swapDimensions) bufferSize.height else bufferSize.width).toFloat()
    val bufferDisplayH = (if (swapDimensions) bufferSize.width else bufferSize.height).toFloat()

    if (displayRotation == Surface.ROTATION_90 || displayRotation == Surface.ROTATION_270) {
        val bufferRect = RectF(0f, 0f, bufferSize.height.toFloat(), bufferSize.width.toFloat())
        bufferRect.offset(centerX - bufferRect.centerX(), centerY - bufferRect.centerY())
        matrix.setRectToRect(viewRect, bufferRect, Matrix.ScaleToFit.FILL)
        val scale = maxOf(
            viewH / bufferSize.height.toFloat(),
            viewW / bufferSize.width.toFloat()
        )
        matrix.postScale(scale, scale, centerX, centerY)
        matrix.postRotate((90 * (displayRotation - 2)).toFloat(), centerX, centerY)
    } else {
        if (displayRotation == Surface.ROTATION_180) {
            matrix.postRotate(180f, centerX, centerY)
        }
        val targetPxPerBuf = maxOf(viewW / bufferDisplayW, viewH / bufferDisplayH)
        val sx = (targetPxPerBuf * bufferDisplayW) / viewW
        val sy = (targetPxPerBuf * bufferDisplayH) / viewH
        matrix.postScale(sx, sy, centerX, centerY)
    }

    textureView.setTransform(matrix)
}
