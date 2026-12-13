package com.example.camera.viewmodel

import android.app.Application
import android.content.Context
import android.graphics.SurfaceTexture
import android.net.Uri
import android.util.Size
import android.view.Surface
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.viewModelScope
import com.example.ai.GeminiPhotoEnhancer
import com.example.camera.ai.HonorAiEnhancementEngine
import com.example.camera.ai.NightSkyDenoiseEngine
import com.example.camera.cloud.CloudBackendClient
import com.example.camera.cloud.CloudEnhancementScheduler
import com.example.camera.cloud.EnhancementQueueStore
import com.example.camera.engine.Camera2Engine
import com.example.camera.engine.CameraEngineCallbacks
import com.example.camera.engine.CameraXCaptureEngine
import com.example.camera.model.AspectRatioOption
import com.example.camera.model.CameraDeviceInfo
import com.example.camera.model.CameraFilter
import com.example.camera.model.CameraLogProfile
import com.example.camera.model.CameraMode
import com.example.camera.model.CameraSceneMode
import com.example.camera.model.CameraSettingsState
import com.example.camera.model.CameraUiState
import com.example.camera.model.CapturedMediaItem
import com.example.camera.model.DetectedFaceBox
import com.example.camera.model.EnhancementJobRecord
import com.example.camera.model.EnhancementStatus
import com.example.camera.model.FlashMode
import com.example.camera.model.FocusModeOption
import com.example.camera.model.FocusReticleState
import com.example.camera.model.GridOverlayType
import com.example.camera.model.HighSpeedProfileConfig
import com.example.camera.model.LensFacing
import com.example.camera.model.MediaKind
import com.example.camera.model.MeteringMode
import com.example.camera.model.MoreSubMode
import com.example.camera.model.NightSkyDenoiseMode
import com.example.camera.model.PhotoFormatOption
import com.example.camera.model.ProControlsState
import com.example.camera.model.ProFormatOption
import com.example.camera.model.TelemetryState
import com.example.camera.model.VideoBitrateOption
import com.example.camera.model.VideoCaptureTelemetry
import com.example.camera.model.VideoFormatOption
import com.example.camera.model.VideoFpsOption
import com.example.camera.model.VideoResolutionOption
import com.example.camera.model.WhiteBalancePreset
import com.example.camera.probe.CameraCapabilityProber
import com.example.camera.sensor.SensorTelemetryManager
import com.example.camera.storage.MediaStoreRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class CameraViewModel(application: Application) : AndroidViewModel(application) {

    private val prefs = application.getSharedPreferences("optic600_prefs", Context.MODE_PRIVATE)
    private val prober = CameraCapabilityProber(application)
    private val storage = MediaStoreRepository(application)
    private val sensorTelemetry = SensorTelemetryManager(application)
    private val queueStore = EnhancementQueueStore(application)

    private val _uiState = MutableStateFlow(CameraUiState())
    val uiState: StateFlow<CameraUiState> = _uiState.asStateFlow()

    val telemetryFlow: StateFlow<TelemetryState> = sensorTelemetry.telemetry

    private val _recordingElapsedSecFlow = MutableStateFlow(0L)
    val recordingElapsedSecFlow: StateFlow<Long> = _recordingElapsedSecFlow.asStateFlow()

    private val _liveVideoTelemetryFlow = MutableStateFlow(VideoCaptureTelemetry())
    val liveVideoTelemetryFlow: StateFlow<VideoCaptureTelemetry> = _liveVideoTelemetryFlow.asStateFlow()

    private val _detectedFacesFlow = MutableStateFlow<List<DetectedFaceBox>>(emptyList())
    val detectedFacesFlow: StateFlow<List<DetectedFaceBox>> = _detectedFacesFlow.asStateFlow()

    private val _previewAspectRatio = MutableStateFlow(3f / 4f)
    val previewAspectRatio: StateFlow<Float> = _previewAspectRatio.asStateFlow()

    private val _previewSize = MutableStateFlow(Size(1440, 1080))
    val previewSize: StateFlow<Size> = _previewSize.asStateFlow()

    private var recordingTimerJob: Job? = null
    private var countdownJob: Job? = null
    private var focusHideJob: Job? = null
    private var statusClearJob: Job? = null
    private var autoEnhanceJob: Job? = null
    private var currentDisplayRotation: Int = Surface.ROTATION_0
    private var isResumed: Boolean = false
    private var lifecycleOwner: LifecycleOwner? = null
    private var activeSurfaceTexture: SurfaceTexture? = null
    private var useCameraXActive: Boolean = false
    private val surfacedEnhancedJobs = mutableSetOf<String>()

    private val engineCallbacks = object : CameraEngineCallbacks {
        override fun onPreviewSizeChosen(size: Size, sensorOrientationDeg: Int, isFront: Boolean) {
            _previewSize.value = size
            val isPortraitDisplay = currentDisplayRotation == Surface.ROTATION_0 ||
                currentDisplayRotation == Surface.ROTATION_180
            val sensorIsRotated = sensorOrientationDeg == 90 || sensorOrientationDeg == 270
            val swapDimensions = isPortraitDisplay == sensorIsRotated
            val displayW = if (swapDimensions) size.height else size.width
            val displayH = if (swapDimensions) size.width else size.height
            val ratio = displayW.toFloat() / displayH.coerceAtLeast(1).toFloat()
            _previewAspectRatio.value = ratio.coerceIn(0.45f, 2.2f)
        }

        override fun onHistogramUpdated(bins: List<Float>) {
            sensorTelemetry.updateHistogram(bins)
        }

        override fun onCaptureStarted() {
            _uiState.update { it.copy(isCapturing = true) }
            viewModelScope.launch {
                delay(160)
                _uiState.update { it.copy(isCapturing = false) }
            }
        }

        override fun onMediaSaved(item: CapturedMediaItem) {
            _uiState.update { state ->
                val updatedHistory = (listOf(item) + state.capturedHistory).take(24)
                state.copy(
                    latestMedia = item,
                    capturedHistory = updatedHistory,
                    isCapturing = false
                )
            }
            postTransientStatus("Saved ${item.kind.badge}: ${item.fileName}")

            val stateSnapshot = _uiState.value
            val nightModePref = stateSnapshot.settings.nightSkyDenoiseMode
            val isNightCapture = item.kind == MediaKind.NIGHT ||
                stateSnapshot.activeMode == CameraMode.NIGHT
            val shouldAutoEnhance = !item.isVideo &&
                !stateSnapshot.isRecording &&
                item.kind !in listOf(
                    MediaKind.AI_EDIT,
                    MediaKind.BURST,
                    MediaKind.RAW_DNG,
                    MediaKind.RAW_VIDEO,
                    MediaKind.PANORAMA
                ) && (
                    stateSnapshot.isAiEnhanceEnabled ||
                        nightModePref == NightSkyDenoiseMode.ON ||
                        (nightModePref == NightSkyDenoiseMode.AUTO && isNightCapture)
                )
            if (shouldAutoEnhance) {
                handlePostCaptureAutoEnhance(item, isNightCapture)
            }
        }

        override fun onBurstProgress(count: Int) {
            _uiState.update { it.copy(burstCount = count) }
            if (count >= 6) {
                viewModelScope.launch {
                    delay(900)
                    _uiState.update { it.copy(burstCount = 0) }
                }
            }
        }

        override fun onPanoramaProgress(count: Int) {
            _uiState.update { it.copy(panoramaFrameCount = count) }
        }

        override fun onLongExposureProgress(remainingSec: Int, totalSec: Int) {
            _uiState.update {
                it.copy(
                    longExposureRemainingSec = remainingSec,
                    longExposureTotalSec = totalSec
                )
            }
        }

        override fun onProcessingBanner(message: String?) {
            _uiState.update { it.copy(processingBannerText = message) }
        }

        override fun onRecordingStateChanged(recording: Boolean) {
            sensorTelemetry.isRecordingVideo = recording
            if (recording) {
                // Immediately cancel any background on-device photo AI job so video encoder gets full CPU/NPU headroom
                autoEnhanceJob?.cancel()
                autoEnhanceJob = null
                _detectedFacesFlow.value = emptyList()
            }
            _recordingElapsedSecFlow.value = 0L
            _uiState.update {
                it.copy(
                    isRecording = recording,
                    recordingElapsedMs = 0L,
                    isScreenDimmedForRecording = false,
                    processingBannerText = if (recording) null else it.processingBannerText
                )
            }
            recordingTimerJob?.cancel()
            if (recording) {
                recordingTimerJob = viewModelScope.launch {
                    val startMs = android.os.SystemClock.elapsedRealtime()
                    while (true) {
                        delay(1000L)
                        val elapsedMs = android.os.SystemClock.elapsedRealtime() - startMs
                        _recordingElapsedSecFlow.value = elapsedMs / 1000L
                        val shouldDim = _uiState.value.settings.screenOffRecording && elapsedMs >= 120_000L
                        if (shouldDim && !_uiState.value.isScreenDimmedForRecording) {
                            _uiState.update { it.copy(isScreenDimmedForRecording = true) }
                        }
                    }
                }
            }
        }

        override fun onVideoTelemetryUpdated(telemetry: VideoCaptureTelemetry) {
            _liveVideoTelemetryFlow.value = telemetry
            // Only mutate monolithic _uiState when NOT actively recording so 500ms telemetry ticks
            // never trigger full-screen CameraScreen recompositions during capture!
            if (!_uiState.value.isRecording) {
                _uiState.update { it.copy(liveVideoTelemetry = telemetry) }
            }
        }

        override fun onFacesDetected(faces: List<DetectedFaceBox>) {
            _detectedFacesFlow.value = faces
        }

        override fun onError(message: String) {
            _uiState.update { it.copy(isCapturing = false, processingBannerText = null) }
            postTransientStatus(message)
        }
    }

    private val engine = Camera2Engine(application, storage, engineCallbacks)
    private val cameraXEngine = CameraXCaptureEngine(application, storage, engineCallbacks)

    init {
        val loadedSettings = loadPersistedSettings()
        sensorTelemetry.eisEnabled = loadedSettings.eisEnabled
        sensorTelemetry.horizonLockEnabled = loadedSettings.horizonLockEnabled
        sensorTelemetry.cropMarginPercent = loadedSettings.eisCropMarginPercent
        val initialJobs = queueStore.getAll()
        initialJobs.filter { it.status == EnhancementStatus.ENHANCED }.forEach {
            surfacedEnhancedJobs.add(it.id)
        }
        _uiState.update { state ->
            val nextState = if (loadedSettings.rememberSettings) {
                loadPersistedSessionState(state, loadedSettings)
            } else {
                state.copy(
                    settings = loadedSettings,
                    isAiEnhanceEnabled = loadedSettings.autoAiEnhance
                )
            }
            nextState.copy(
                activeLogProfile = computeEffectiveLogProfile(nextState),
                enhancementJobs = initialJobs
            )
        }

        viewModelScope.launch {
            EnhancementQueueStore.updatesFlow.collect { jobs ->
                applyUpdatedEnhancementJobs(jobs)
            }
        }

        // Note: Viewfinder reads telemetryFlow directly in graphicsLayer/overlays so sensor events
        // never trigger full CameraScreen + AndroidView recomposition on every frame.
        viewModelScope.launch {
            sensorTelemetry.telemetry.collect { latestTel ->
                if (_uiState.value.showHistogram || _uiState.value.settings.levelEnabled) {
                    _uiState.update { state ->
                        if (state.isRecording) state else state.copy(telemetry = latestTel)
                    }
                }
            }
        }
        probeHardwareCapabilities()
    }

    fun probeHardwareCapabilities() {
        val probed = prober.probeAllCameras()
        val remember = _uiState.value.settings.rememberSettings
        val savedCameraId = if (remember) prefs.getString("session_camera_id", null) else null
        val savedFacing = if (remember) prefs.getString("session_lens_facing", null) else null
        val savedHsId = if (remember) prefs.getString("session_hs_profile_id", null) else null
        val defaultRear = probed.firstOrNull { it.facing == LensFacing.REAR } ?: probed.firstOrNull()
        _uiState.update { state ->
            val currentCam = probed.firstOrNull { it.cameraId == savedCameraId }
                ?: probed.firstOrNull { it.facing.name == savedFacing }
                ?: defaultRear
                ?: state.activeCamera
            val restoredHs = currentCam?.supportedHighSpeedProfiles?.firstOrNull { it.id == savedHsId }
                ?: currentCam?.supportedHighSpeedProfiles?.firstOrNull()
            val clampedZoom = if (currentCam?.facing == LensFacing.FRONT) {
                state.zoomRatio.coerceIn(1.0f, maxOf(8.0f, currentCam.zoomRatioRange.endInclusive))
            } else {
                state.zoomRatio.coerceIn(0.7f, 30.0f)
            }
            val (clampedRes, clampedFps) = clampVideoSpecToHardware(
                cam = currentCam,
                desiredRes = state.settings.videoResolution,
                desiredFps = state.settings.videoFps
            )
            val clampedSettings = state.settings.copy(
                videoResolution = clampedRes,
                videoFps = clampedFps
            )
            state.copy(
                probedCameras = probed,
                activeCamera = currentCam,
                useFullResolution = state.useFullResolution && (currentCam?.canUseFullResToggle == true),
                flashMode = if (currentCam?.hasFlash == true) state.flashMode else FlashMode.OFF,
                zoomRatio = clampedZoom,
                selectedHighSpeedProfile = restoredHs,
                settings = clampedSettings,
                proControls = seedProDefaults(currentCam, state.proControls)
            )
        }
    }

    fun updatePermissions(
        hasCamera: Boolean,
        hasAudio: Boolean,
        hasLegacyStorage: Boolean,
        hasLocation: Boolean
    ) {
        _uiState.update {
            it.copy(
                hasCameraPermission = hasCamera,
                hasAudioPermission = hasAudio,
                hasLegacyStoragePermission = hasLegacyStorage,
                hasLocationPermission = hasLocation
            )
        }
        if (hasCamera && isResumed) {
            openActiveCamera()
        }
    }

    fun bindLifecycleOwner(owner: LifecycleOwner?) {
        lifecycleOwner = owner
        cameraXEngine.setLifecycleOwner(owner)
        if (owner != null && _uiState.value.hasCameraPermission && isResumed && activeSurfaceTexture != null) {
            openActiveCamera()
        }
    }

    fun onLifecycleResume(rotation: Int) {
        isResumed = true
        currentDisplayRotation = rotation
        sensorTelemetry.start()
        _uiState.update { it.copy(enhancementJobs = queueStore.getAll()) }
        if (_uiState.value.hasCameraPermission) {
            openActiveCamera()
        }
    }

    fun onLifecyclePause() {
        isResumed = false
        recordingTimerJob?.cancel()
        countdownJob?.cancel()
        sensorTelemetry.stop()
        cameraXEngine.unbindSync()
        useCameraXActive = false
        engine.closeCamera()
        engine.stopBackgroundThread()
    }

    fun onSurfaceTextureAvailable(surfaceTexture: SurfaceTexture, rotation: Int) {
        currentDisplayRotation = rotation
        activeSurfaceTexture = surfaceTexture
        if (shouldUseCameraX(_uiState.value)) {
            engine.detachSurfaceTexture()
            cameraXEngine.attachSurfaceTexture(surfaceTexture, rotation)
        } else {
            cameraXEngine.detachSurfaceTexture()
            engine.attachSurfaceTexture(surfaceTexture, rotation)
        }
        if (_uiState.value.hasCameraPermission && isResumed) {
            openActiveCamera()
        }
    }

    fun onSurfaceTextureDestroyed() {
        activeSurfaceTexture = null
        cameraXEngine.detachSurfaceTexture()
        engine.detachSurfaceTexture()
    }

    fun updateFullViewportRatio(ratio: Float) {
        engine.updateFullViewportRatio(ratio)
    }

    private fun shouldUseCameraX(state: CameraUiState): Boolean {
        val owner = lifecycleOwner ?: return false
        if (!owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return false
        if (state.isRecording) return false
        if (state.settings.photoFormat.needsRaw || state.useFullResolution) return false
        if (state.flashMode == FlashMode.RED_EYE) return false
        return (state.activeMode == CameraMode.PHOTO || state.activeMode == CameraMode.PORTRAIT) &&
            state.activeMoreSubMode == MoreSubMode.NONE
    }

    private fun openActiveCamera() {
        val s = _uiState.value
        val cam = s.activeCamera ?: return
        val st = activeSurfaceTexture ?: return
        val owner = lifecycleOwner
        if (shouldUseCameraX(s) && owner != null) {
            engine.detachSurfaceTexture()
            useCameraXActive = true
            cameraXEngine.attachSurfaceTexture(st, currentDisplayRotation)
            cameraXEngine.bind(
                owner = owner,
                cameraInfo = cam,
                mode = s.activeMode,
                photoHdr = s.isPhotoHdrEnabled,
                filter = s.activeFilter,
                flash = s.flashMode,
                zoom = s.zoomRatio,
                exposureCompSteps = s.proControls.exposureCompSteps,
                settings = s.settings,
                rotation = currentDisplayRotation,
                onFallbackToCamera2 = {
                    useCameraXActive = false
                    activeSurfaceTexture?.let { fallbackSurface ->
                        engine.attachSurfaceTexture(fallbackSurface, currentDisplayRotation)
                        engine.configureAndOpen(
                            cameraInfo = cam,
                            mode = s.activeMode,
                            subMode = s.activeMoreSubMode,
                            fullRes = s.useFullResolution,
                            photoHdr = s.isPhotoHdrEnabled,
                            filter = s.activeFilter,
                            flash = s.flashMode,
                            zoom = s.zoomRatio,
                            pro = s.proControls,
                            settings = s.settings,
                            highSpeedProfile = s.selectedHighSpeedProfile,
                            rotation = currentDisplayRotation
                        )
                    }
                }
            )
            return
        }

        useCameraXActive = false
        cameraXEngine.detachSurfaceTexture()
        engine.attachSurfaceTexture(st, currentDisplayRotation)
        engine.configureAndOpen(
            cameraInfo = cam,
            mode = s.activeMode,
            subMode = s.activeMoreSubMode,
            fullRes = s.useFullResolution,
            photoHdr = s.isPhotoHdrEnabled,
            filter = s.activeFilter,
            flash = s.flashMode,
            zoom = s.zoomRatio,
            pro = s.proControls,
            settings = s.settings,
            highSpeedProfile = s.selectedHighSpeedProfile,
            rotation = currentDisplayRotation
        )
    }

    fun selectMode(mode: CameraMode) {
        val state = _uiState.value
        if (state.isRecording) return
        if (mode == CameraMode.VIDEO) {
            autoEnhanceJob?.cancel()
            autoEnhanceJob = null
        }
        _uiState.update {
            val updated = it.copy(
                activeMode = mode,
                activeMoreSubMode = if (mode == CameraMode.MORE) {
                    if (it.activeMoreSubMode == MoreSubMode.NONE) MoreSubMode.NONE else it.activeMoreSubMode
                } else {
                    MoreSubMode.NONE
                },
                showQuickControlsDrawer = false,
                showVideoSpecPicker = false,
                selectedProParamIndex = -1,
                processingBannerText = if (mode == CameraMode.VIDEO) null else it.processingBannerText,
                useFullResolution = if (mode == CameraMode.PHOTO || mode == CameraMode.PRO) {
                    it.useFullResolution
                } else {
                    false
                }
            )
            updated.copy(activeLogProfile = computeEffectiveLogProfile(updated))
        }
        persistSessionIfEnabled()
        if (mode != CameraMode.MORE || _uiState.value.activeMoreSubMode != MoreSubMode.NONE) {
            openActiveCamera()
        }
    }

    fun selectMoreSubMode(subMode: MoreSubMode) {
        val state = _uiState.value
        if (state.isRecording) return
        val cam = state.activeCamera
        if (subMode == MoreSubMode.SLOW_MO && (cam == null || !cam.supportsConstrainedHighSpeed)) {
            postTransientStatus("Slow-Mo 60fps active (120/240fps hardware unsupported on lens)")
        } else if (subMode == MoreSubMode.HIGH_RES && (cam == null || !cam.canUseFullResToggle)) {
            val maxSize = cam?.supportedJpegSizes?.firstOrNull()
            val label = if (maxSize != null) "${maxSize.width}×${maxSize.height}" else "maximum resolution"
            postTransientStatus("High-Res active ($label max sensor output)")
        } else if (subMode == MoreSubMode.MULTI_VIDEO && cam?.supportsConcurrentDualCamera != true) {
            postTransientStatus("Multi-Video active (concurrent dual-cam unsupported — single-stream recording)")
        }
        _uiState.update {
            it.copy(
                activeMode = CameraMode.MORE,
                activeMoreSubMode = subMode,
                useFullResolution = subMode == MoreSubMode.HIGH_RES,
                showQuickControlsDrawer = false
            )
        }
        persistSessionIfEnabled()
        openActiveCamera()
    }

    fun switchCameraFacing() {
        val state = _uiState.value
        if (state.isRecording) return
        val current = state.activeCamera ?: return
        val targetFacing = if (current.facing == LensFacing.REAR) LensFacing.FRONT else LensFacing.REAR
        val nextCam = state.probedCameras.firstOrNull { it.facing == targetFacing } ?: return
        selectCameraDevice(nextCam)
    }

    fun selectCameraDevice(camera: CameraDeviceInfo) {
        if (_uiState.value.isRecording) return
        _uiState.update { state ->
            val defaultHs = camera.supportedHighSpeedProfiles.firstOrNull()
            val nextSubMode = state.activeMoreSubMode
            val initialZoom = if (camera.facing == LensFacing.REAR && camera.zoomBadge == "0.7") {
                0.7f
            } else {
                camera.zoomRatioRange.start.coerceAtLeast(1.0f)
            }
            val (clampedRes, clampedFps) = clampVideoSpecToHardware(
                cam = camera,
                desiredRes = state.settings.videoResolution,
                desiredFps = state.settings.videoFps
            )
            state.copy(
                activeCamera = camera,
                activeMoreSubMode = nextSubMode,
                useFullResolution = false,
                flashMode = if (camera.hasFlash) state.flashMode else FlashMode.OFF,
                zoomRatio = initialZoom,
                selectedHighSpeedProfile = defaultHs,
                settings = state.settings.copy(
                    videoResolution = clampedRes,
                    videoFps = clampedFps
                ),
                proControls = seedProDefaults(camera, state.proControls)
            )
        }
        _detectedFacesFlow.value = emptyList()
        persistSessionIfEnabled()
        openActiveCamera()
    }

    fun toggleFullResolution() {
        val cam = _uiState.value.activeCamera ?: return
        if (!cam.canUseFullResToggle) {
            postTransientStatus("Full-sensor 200MP mode unavailable on this camera ID")
            return
        }
        _uiState.update { it.copy(useFullResolution = !it.useFullResolution) }
        persistSessionIfEnabled()
        openActiveCamera()
    }

    fun togglePhotoHdr() {
        _uiState.update { it.copy(isPhotoHdrEnabled = !it.isPhotoHdrEnabled) }
        persistSessionIfEnabled()
        syncLiveEngineControls()
    }

    fun toggleLivePhoto() {
        _uiState.update { it.copy(isLivePhotoEnabled = !it.isLivePhotoEnabled) }
        persistSessionIfEnabled()
        postTransientStatus(
            if (_uiState.value.isLivePhotoEnabled) "Live Photo motion buffer active" else "Live Photo off"
        )
    }

    fun toggleAiEnhance() {
        val next = !_uiState.value.isAiEnhanceEnabled
        _uiState.update { state ->
            val updatedSettings = state.settings.copy(autoAiEnhance = next)
            if (updatedSettings.rememberSettings) {
                persistSettings(updatedSettings)
            }
            state.copy(
                isAiEnhanceEnabled = next,
                settings = updatedSettings
            )
        }
        postTransientStatus(
            if (next) {
                "HONOR AI Enhance ON (Offline ONNX Engine)"
            } else {
                "Auto AI Enhance OFF"
            }
        )
    }

    fun toggleFilmLut() {
        val nextStrip = !_uiState.value.showFilterStrip
        _uiState.update {
            it.copy(
                showFilterStrip = nextStrip,
                isFilmLutEnabled = nextStrip || it.activeFilter != CameraFilter.ORIGINAL,
                showQuickControlsDrawer = false,
                showVideoSpecPicker = false
            )
        }
    }

    fun selectFilter(filter: CameraFilter) {
        _uiState.update {
            it.copy(
                activeFilter = filter,
                isFilmLutEnabled = filter != CameraFilter.ORIGINAL
            )
        }
        persistSessionIfEnabled()
        syncLiveEngineControls()
    }

    fun toggleFilterStrip() {
        _uiState.update {
            it.copy(
                showFilterStrip = !it.showFilterStrip,
                showQuickControlsDrawer = false,
                showVideoSpecPicker = false
            )
        }
    }

    fun toggleQuickControlsDrawer() {
        _uiState.update {
            it.copy(
                showQuickControlsDrawer = !it.showQuickControlsDrawer,
                showFilterStrip = false,
                showVideoSpecPicker = false
            )
        }
    }

    fun toggleVideoSpecPicker() {
        _uiState.update {
            it.copy(
                showVideoSpecPicker = !it.showVideoSpecPicker,
                showQuickControlsDrawer = false,
                showFilterStrip = false
            )
        }
    }

    fun setSettingsScreenVisible(visible: Boolean) {
        _uiState.update {
            it.copy(
                showSettingsScreen = visible,
                showQuickControlsDrawer = false,
                showVideoSpecPicker = false
            )
        }
    }

    fun setSelectedProParamIndex(index: Int) {
        _uiState.update {
            it.copy(selectedProParamIndex = if (it.selectedProParamIndex == index) -1 else index)
        }
    }

    fun resetProControls() {
        val cam = _uiState.value.activeCamera
        _uiState.update { state ->
            val updated = state.copy(
                proControls = seedProDefaults(cam, ProControlsState(isVideoMode = state.proControls.isVideoMode)),
                selectedProParamIndex = -1
            )
            updated.copy(activeLogProfile = computeEffectiveLogProfile(updated))
        }
        persistSessionIfEnabled()
        openActiveCamera()
        postTransientStatus("Pro parameters reset to Auto")
    }

    fun toggleProVideoMode(videoMode: Boolean? = null) {
        val state = _uiState.value
        if (state.isRecording) return
        val nextVideo = videoMode ?: !state.proControls.isVideoMode
        if (state.proControls.isVideoMode == nextVideo) return
        if (nextVideo) {
            autoEnhanceJob?.cancel()
            autoEnhanceJob = null
        }
        _uiState.update {
            val updated = it.copy(
                activeMode = CameraMode.PRO,
                activeMoreSubMode = MoreSubMode.NONE,
                proControls = it.proControls.copy(isVideoMode = nextVideo),
                showQuickControlsDrawer = false,
                showVideoSpecPicker = false,
                processingBannerText = if (nextVideo) null else it.processingBannerText
            )
            updated.copy(activeLogProfile = computeEffectiveLogProfile(updated))
        }
        persistSessionIfEnabled()
        openActiveCamera()
        val (effRes, effFps) = clampVideoSpecToHardware(
            cam = state.activeCamera,
            desiredRes = state.settings.videoResolution,
            desiredFps = state.settings.videoFps
        )
        postTransientStatus(
            if (nextVideo) {
                "Pro Video ready (${effRes.shortLabel} · ${effFps.fps}fps)"
            } else {
                "Pro Photo mode"
            }
        )
    }

    fun cycleProFormat() {
        val cam = _uiState.value.activeCamera
        val available = ProFormatOption.entries.filter { option ->
            when (option) {
                ProFormatOption.RAW, ProFormatOption.RAW_JPG -> cam?.supportsRawDng == true
                ProFormatOption.HEIC -> cam?.supportsHeicPhoto == true
                else -> true
            }
        }
        val currentIdx = available.indexOf(_uiState.value.proControls.format).coerceAtLeast(0)
        val next = available[(currentIdx + 1) % available.size]
        _uiState.update { it.copy(proControls = it.proControls.copy(format = next)) }
        persistSessionIfEnabled()
        postTransientStatus("Pro format: ${next.label}")
        openActiveCamera()
    }

    fun selectLogProfile(profile: CameraLogProfile, fromProMode: Boolean = false) {
        _uiState.update { state ->
            val updated = if (fromProMode || state.activeMode == CameraMode.PRO) {
                state.copy(proControls = state.proControls.copy(logProfile = profile))
            } else {
                val updatedSettings = state.settings.copy(logProfile = profile)
                if (updatedSettings.rememberSettings) persistSettings(updatedSettings)
                state.copy(settings = updatedSettings)
            }
            updated.copy(activeLogProfile = computeEffectiveLogProfile(updated))
        }
        persistSessionIfEnabled()
        syncLiveEngineControls()
        postTransientStatus(
            if (profile == CameraLogProfile.NONE) {
                "Color Profile: Standard Rec.709"
            } else {
                "Log Profile Active: ${profile.label}"
            }
        )
    }

    fun updateProControls(transform: (ProControlsState) -> ProControlsState) {
        _uiState.update { state ->
            val updated = state.copy(proControls = transform(state.proControls))
            updated.copy(activeLogProfile = computeEffectiveLogProfile(updated))
        }
        persistSessionIfEnabled()
        syncLiveEngineControls()
    }

    fun setExposureCompSteps(steps: Int) {
        val range = _uiState.value.activeCamera?.exposureCompRange
        val clamped = if (range != null && range.upper > range.lower) {
            steps.coerceIn(range.lower, range.upper)
        } else {
            steps.coerceIn(-12, 12)
        }
        if (_uiState.value.proControls.exposureCompSteps == clamped) return
        _uiState.update { state ->
            state.copy(proControls = state.proControls.copy(exposureCompSteps = clamped))
        }
        persistSessionIfEnabled()
        syncLiveEngineControls()
    }

    fun resetExposureComp() {
        setExposureCompSteps(0)
    }

    fun cycleFlashMode() {
        val cam = _uiState.value.activeCamera ?: return
        if (!cam.hasFlash) {
            postTransientStatus("Flash available on rear camera only")
            return
        }
        val order = FlashMode.entries
        val prev = _uiState.value.flashMode
        val next = order[(prev.ordinal + 1) % order.size]
        _uiState.update { it.copy(flashMode = next) }
        persistSessionIfEnabled()
        postTransientStatus("Flash: ${next.label}")
        if (prev == FlashMode.RED_EYE || next == FlashMode.RED_EYE) {
            openActiveCamera()
        } else {
            syncLiveEngineControls()
        }
    }

    fun updateZoomRatio(newZoom: Float) {
        val state = _uiState.value
        val cam = state.activeCamera ?: return

        if (cam.facing == LensFacing.FRONT) {
            val maxFront = maxOf(8.0f, cam.zoomRatioRange.endInclusive)
            val clamped = newZoom.coerceIn(1.0f, maxFront)
            _uiState.update { it.copy(zoomRatio = clamped) }
            persistSessionIfEnabled()
            syncLiveEngineControls()
            return
        }

        val targetZoom = newZoom.coerceIn(0.7f, 30.0f)
        val rearCams = state.probedCameras.filter { it.facing == LensFacing.REAR }

        if (!state.isRecording && targetZoom < 0.95f && cam.zoomRatioRange.start >= 0.95f) {
            val ultrawide = rearCams.firstOrNull { c ->
                c.cameraId != cam.cameraId && (
                    c.zoomRatioRange.start < 0.95f ||
                        c.zoomBadge == "0.7" ||
                        ((c.focalLengthMm ?: 99f) < (cam.focalLengthMm ?: 0f) * 0.75f)
                    )
            }
            if (ultrawide != null) {
                _uiState.update {
                    it.copy(
                        activeCamera = ultrawide,
                        zoomRatio = targetZoom,
                        flashMode = if (ultrawide.hasFlash) it.flashMode else FlashMode.OFF,
                        proControls = seedProDefaults(ultrawide, it.proControls)
                    )
                }
                persistSessionIfEnabled()
                openActiveCamera()
                return
            }
        } else if (!state.isRecording && targetZoom >= 0.99f && cam.zoomBadge == "0.7" && cam.zoomRatioRange.endInclusive < 2.0f) {
            val mainRear = rearCams.firstOrNull { it.zoomBadge == "1x" }
                ?: rearCams.firstOrNull { it.cameraId != cam.cameraId }
            if (mainRear != null) {
                _uiState.update {
                    it.copy(
                        activeCamera = mainRear,
                        zoomRatio = targetZoom,
                        flashMode = if (mainRear.hasFlash) it.flashMode else FlashMode.OFF,
                        proControls = seedProDefaults(mainRear, it.proControls)
                    )
                }
                persistSessionIfEnabled()
                openActiveCamera()
                return
            }
        }

        _uiState.update { it.copy(zoomRatio = targetZoom) }
        persistSessionIfEnabled()
        syncLiveEngineControls()
    }

    fun updateSettings(transform: (CameraSettingsState) -> CameraSettingsState) {
        val prev = _uiState.value.settings
        val next = transform(prev)
        sensorTelemetry.eisEnabled = next.eisEnabled
        sensorTelemetry.horizonLockEnabled = next.horizonLockEnabled
        sensorTelemetry.cropMarginPercent = next.eisCropMarginPercent

        val newZoom = if (next.focalLengthMm != prev.focalLengthMm) {
            when (next.focalLengthMm) {
                28 -> 1.2f
                35 -> 1.5f
                50 -> 2.2f
                else -> 1.0f
            }
        } else {
            _uiState.value.zoomRatio
        }

        _uiState.update {
            val updated = it.copy(settings = next, zoomRatio = newZoom)
            updated.copy(activeLogProfile = computeEffectiveLogProfile(updated))
        }
        if (next.rememberSettings) {
            persistSettings(next)
            persistSessionIfEnabled()
        } else {
            prefs.edit().putBoolean("remember", false).apply()
        }
        prefs.edit()
            .putBoolean("cloud_auto_enhance_enabled", next.cloudAutoEnhanceEnabled)
            .putBoolean("cloud_ai_consent_granted", next.cloudAiConsentGranted)
            .putBoolean("cloud_ai_consent_declined", next.cloudAiConsentDeclined)
            .putString("cloud_backend_base_url", next.backendBaseUrl)
            .apply()
        if (!next.faceDetectionEnabled) {
            _detectedFacesFlow.value = emptyList()
        }
        val needsSession = prev.videoResolution != next.videoResolution ||
            prev.videoFps != next.videoFps ||
            prev.videoFormat != next.videoFormat ||
            prev.videoAspectRatio != next.videoAspectRatio ||
            prev.photoAspectRatio != next.photoAspectRatio ||
            prev.photoFormat != next.photoFormat ||
            (useCameraXActive && prev.faceDetectionEnabled != next.faceDetectionEnabled)
        if (needsSession) {
            openActiveCamera()
        } else {
            syncLiveEngineControls()
        }
    }

    fun setPhotoFormat(format: PhotoFormatOption) {
        val cam = _uiState.value.activeCamera
        when {
            format.needsRaw && cam?.supportsRawDng != true -> {
                postTransientStatus("RAW DNG unsupported on Camera ${cam?.cameraId ?: "0"} — JPEG fallback active")
            }
            format == PhotoFormatOption.HEIC_HIGH_EFFICIENCY && cam?.supportsHeicPhoto != true -> {
                postTransientStatus("HEIC hardware stream unavailable — saving WebP high-efficiency")
            }
            else -> {
                postTransientStatus("Photo format: ${format.label}")
            }
        }
        updateSettings { it.copy(photoFormat = format) }
    }

    fun cyclePhotoFormat() {
        val cam = _uiState.value.activeCamera
        val available = PhotoFormatOption.entries.filter { opt ->
            when {
                opt.needsRaw -> cam?.supportsRawDng == true
                opt == PhotoFormatOption.HEIC_HIGH_EFFICIENCY -> cam?.supportsHeicPhoto == true
                else -> true
            }
        }
        val currentIdx = available.indexOf(_uiState.value.settings.photoFormat).coerceAtLeast(0)
        val next = available[(currentIdx + 1) % available.size]
        setPhotoFormat(next)
    }

    fun setNightSkyDenoiseMode(mode: NightSkyDenoiseMode) {
        updateSettings { it.copy(nightSkyDenoiseMode = mode) }
        postTransientStatus("AI Night Sky Denoise: ${mode.label}")
    }

    fun cycleNightSkyDenoiseMode() {
        val modes = NightSkyDenoiseMode.entries
        val next = modes[(_uiState.value.settings.nightSkyDenoiseMode.ordinal + 1) % modes.size]
        setNightSkyDenoiseMode(next)
    }

    private fun clampVideoSpecToHardware(
        cam: CameraDeviceInfo?,
        desiredRes: VideoResolutionOption,
        desiredFps: VideoFpsOption
    ): Pair<VideoResolutionOption, VideoFpsOption> {
        if (cam == null) return desiredRes to desiredFps
        val resolvedRes = if (cam.supportsVideoResolution(desiredRes.width, desiredRes.height)) {
            desiredRes
        } else {
            VideoResolutionOption.entries.firstOrNull {
                cam.supportsVideoResolution(it.width, it.height)
            } ?: VideoResolutionOption.FHD_1080
        }
        val supportedFps = cam.supportedFpsForResolution(resolvedRes.width, resolvedRes.height)
        val resolvedFps = if (supportedFps.isEmpty() || supportedFps.contains(desiredFps.fps)) {
            desiredFps
        } else {
            val maxSupported = supportedFps.filter { it <= desiredFps.fps }.maxOrNull()
                ?: supportedFps.maxOrNull()
                ?: 30
            VideoFpsOption.entries.minByOrNull { kotlin.math.abs(it.fps - maxSupported) }
                ?: VideoFpsOption.FPS_30
        }
        return resolvedRes to resolvedFps
    }

    fun setVideoResolutionAndFps(res: VideoResolutionOption, fps: VideoFpsOption) {
        val cam = _uiState.value.activeCamera
        val (clampedRes, clampedFps) = clampVideoSpecToHardware(cam, res, fps)
        if (clampedRes != res || clampedFps != fps) {
            postTransientStatus(
                "${res.shortLabel} ${fps.fps}fps unsupported on Camera ${cam?.cameraId ?: "0"} — set to ${clampedRes.shortLabel} · ${clampedFps.fps}fps"
            )
        }
        updateSettings { it.copy(videoResolution = clampedRes, videoFps = clampedFps) }
    }

    fun setVideoFormat(format: VideoFormatOption) {
        val state = _uiState.value
        val cam = state.activeCamera
        when {
            format.isRawVideo -> {
                if (cam?.supportsRawVideo == true) {
                    val sz = cam.rawVideoSize
                    val resTxt = if (sz != null) "${sz.width}×${sz.height}" else "Bayer RAW"
                    postTransientStatus("16-bit CinemaDNG RAW ($resTxt @ ${cam.maxRawVideoFps}fps · .DNG + WAV)")
                } else {
                    val rawCapableRear = state.probedCameras.firstOrNull {
                        it.facing == LensFacing.REAR && it.supportsRawVideo
                    } ?: state.probedCameras.firstOrNull { it.supportsRawVideo }
                    if (rawCapableRear != null) {
                        _uiState.update {
                            it.copy(
                                activeCamera = rawCapableRear,
                                zoomRatio = 1.0f,
                                proControls = seedProDefaults(rawCapableRear, it.proControls)
                            )
                        }
                        postTransientStatus("Switched to Camera ${rawCapableRear.cameraId} for 16-bit CinemaDNG .DNG RAW")
                    } else {
                        postTransientStatus("Camera hardware does not expose 16-bit RAW_SENSOR for CinemaDNG")
                    }
                }
            }
            format.isHdr10Bit && cam?.supportsTenBitHdrVideo == false -> {
                postTransientStatus("${format.shortLabel} selected (10-bit HEVC fallback if hardware lacks 10-bit camera pipeline)")
            }
        }
        updateSettings {
            it.copy(
                videoFormat = format,
                efficientVideoFormat = format.usesHevc
            )
        }
    }

    fun setVideoBitrate(bitrate: VideoBitrateOption) {
        updateSettings { it.copy(videoBitrate = bitrate) }
    }

    fun setOisEnabled(enabled: Boolean) {
        val cam = _uiState.value.activeCamera
        if (enabled && cam?.hasOisHardwareReported == false) {
            postTransientStatus("OIS hardware not reported on Camera ${cam.cameraId} — Gyro EIS active")
        } else if (enabled) {
            postTransientStatus("Hardware OIS enabled on Camera ${cam?.cameraId ?: "0"}")
        } else {
            postTransientStatus("Hardware OIS off")
        }
        updateSettings { it.copy(oisEnabled = enabled) }
    }

    fun selectHighSpeedProfile(profile: HighSpeedProfileConfig) {
        _uiState.update { it.copy(selectedHighSpeedProfile = profile) }
        persistSessionIfEnabled()
        if (_uiState.value.activeMode == CameraMode.MORE &&
            _uiState.value.activeMoreSubMode == MoreSubMode.SLOW_MO
        ) {
            openActiveCamera()
        }
    }

    fun restoreDefaultSettings() {
        val defaults = CameraSettingsState()
        sensorTelemetry.eisEnabled = defaults.eisEnabled
        sensorTelemetry.horizonLockEnabled = defaults.horizonLockEnabled
        sensorTelemetry.cropMarginPercent = defaults.eisCropMarginPercent
        val defaultRear = _uiState.value.probedCameras.firstOrNull { it.facing == LensFacing.REAR }
            ?: _uiState.value.activeCamera
        _uiState.update {
            it.copy(
                activeCamera = defaultRear,
                activeMode = CameraMode.PHOTO,
                activeMoreSubMode = MoreSubMode.NONE,
                useFullResolution = false,
                isPhotoHdrEnabled = true,
                isLivePhotoEnabled = false,
                isFilmLutEnabled = false,
                activeFilter = CameraFilter.ORIGINAL,
                showHistogram = true,
                flashMode = FlashMode.OFF,
                settings = defaults,
                isAiEnhanceEnabled = defaults.autoAiEnhance,
                zoomRatio = 1.0f,
                proControls = seedProDefaults(defaultRear, ProControlsState()),
                selectedProParamIndex = -1
            )
        }
        prefs.edit().clear().apply()
        openActiveCamera()
        postTransientStatus("Settings restored to defaults")
    }

    fun cycleGridOverlay() {
        val order = GridOverlayType.entries
        val next = order[(_uiState.value.settings.gridOverlay.ordinal + 1) % order.size]
        updateSettings { it.copy(gridOverlay = next) }
    }

    fun toggleLevelOverlay() {
        updateSettings { it.copy(levelEnabled = !it.levelEnabled) }
    }

    fun toggleAutoLevel() {
        val next = !_uiState.value.settings.autoLevelEnabled
        updateSettings { it.copy(autoLevelEnabled = next) }
        postTransientStatus(if (next) "Auto-Level Horizon Straightening ON" else "Auto-Level OFF")
    }

    fun toggleFaceDetection() {
        val next = !_uiState.value.settings.faceDetectionEnabled
        updateSettings { it.copy(faceDetectionEnabled = next) }
        postTransientStatus(if (next) "Hardware Face Detection ON" else "Face Detection OFF")
    }

    fun toggleHistogram() {
        _uiState.update { it.copy(showHistogram = !it.showHistogram) }
        persistSessionIfEnabled()
    }

    fun onTapToFocus(normX: Float, normY: Float) {
        if (_uiState.value.isScreenDimmedForRecording) {
            _uiState.update { it.copy(isScreenDimmedForRecording = false) }
            return
        }
        _uiState.update {
            it.copy(focusReticle = FocusReticleState(normX, normY, visible = true))
        }
        if (useCameraXActive && cameraXEngine.isActive()) {
            cameraXEngine.triggerTapToFocus(normX, normY)
        } else {
            engine.triggerTapToFocus(normX, normY)
        }
        focusHideJob?.cancel()
        focusHideJob = viewModelScope.launch {
            delay(1800)
            _uiState.update { it.copy(focusReticle = it.focusReticle.copy(visible = false)) }
        }
    }

    fun onShutterClick() {
        val state = _uiState.value
        val isVideoMode = state.isRecording ||
            state.activeMode == CameraMode.VIDEO ||
            (state.activeMode == CameraMode.PRO && state.proControls.isVideoMode) ||
            (state.activeMode == CameraMode.MORE &&
                (state.activeMoreSubMode == MoreSubMode.SLOW_MO ||
                    state.activeMoreSubMode == MoreSubMode.TIME_LAPSE ||
                    state.activeMoreSubMode == MoreSubMode.MULTI_VIDEO))
        val captureAction = {
            val rollDeg = if (_uiState.value.settings.autoLevelEnabled) {
                sensorTelemetry.telemetry.value.rollDeg
            } else {
                0f
            }
            if (useCameraXActive && cameraXEngine.isActive() && !isVideoMode && state.longExposureRemainingSec == 0) {
                cameraXEngine.captureStillPhoto(autoLevelRollDeg = rollDeg)
            } else {
                engine.captureStillOrMode(autoLevelRollDeg = rollDeg)
            }
        }
        if (isVideoMode || state.longExposureRemainingSec > 0) {
            engine.captureStillOrMode()
            return
        }
        val timerSec = state.settings.timerSeconds
        if (timerSec <= 0) {
            captureAction()
        } else {
            if (countdownJob?.isActive == true) {
                countdownJob?.cancel()
                _uiState.update { it.copy(countdownRemainingSec = 0) }
                return
            }
            countdownJob = viewModelScope.launch {
                for (sec in timerSec downTo 1) {
                    _uiState.update { it.copy(countdownRemainingSec = sec) }
                    delay(1000)
                }
                _uiState.update { it.copy(countdownRemainingSec = 0) }
                captureAction()
            }
        }
    }

    fun onShutterLongPressBurst() {
        val state = _uiState.value
        if (state.activeMode == CameraMode.PHOTO) {
            val rollDeg = if (state.settings.autoLevelEnabled) sensorTelemetry.telemetry.value.rollDeg else 0f
            if (useCameraXActive && cameraXEngine.isActive()) {
                cameraXEngine.captureStillPhoto(autoLevelRollDeg = rollDeg)
            } else {
                engine.captureBurstSequence(frameCount = 6)
            }
        }
    }

    fun setDiagnosticsSheetVisible(visible: Boolean) {
        _uiState.update { it.copy(showDiagnosticsSheet = visible) }
    }

    fun setQuickPreviewSheetVisible(visible: Boolean) {
        _uiState.update { it.copy(showQuickPreviewSheet = visible) }
    }

    fun openAiEditor(uri: Uri? = null) {
        val state = _uiState.value
        val resolvedUri = uri
            ?: state.latestMedia?.takeUnless { it.isVideo }?.uri
            ?: state.capturedHistory.firstOrNull { !it.isVideo }?.uri
        _uiState.update {
            it.copy(
                showAiEditorSheet = true,
                aiEditorTargetUri = resolvedUri,
                showQuickPreviewSheet = false,
                showQuickControlsDrawer = false,
                showFilterStrip = false
            )
        }
    }

    fun closeAiEditor() {
        _uiState.update { it.copy(showAiEditorSheet = false) }
    }

    fun updateHistogramFromBitmap(bitmap: android.graphics.Bitmap) {
        val bins = com.example.camera.processing.ImageProcessingPipeline.computeBitmapLumaHistogram(bitmap)
        sensorTelemetry.updateHistogram(bins)
    }

    fun triggerConfiguredAiButtonAction() {
        when (_uiState.value.settings.aiButtonAction) {
            "Film LUT" -> toggleFilmLut()
            "Document Scan" -> selectMoreSubMode(MoreSubMode.SCAN_DOCUMENT)
            else -> toggleAiEnhance()
        }
    }

    fun saveAiEditedJpeg(
        jpegBytes: ByteArray,
        promptUsed: String,
        onComplete: (Uri?) -> Unit = {}
    ) {
        viewModelScope.launch {
            val location = if (_uiState.value.settings.locationTagEnabled && _uiState.value.hasLocationPermission) {
                withContext(Dispatchers.IO) { storage.getLastKnownCoarseLocation() }
            } else {
                null
            }
            val saved = storage.saveJpegBytes(
                bytes = jpegBytes,
                prefix = "OPTIC600_AI",
                location = location
            )
            if (saved != null) {
                val (uri, fileName) = saved
                val shortPrompt = promptUsed.trim().take(48)
                val item = CapturedMediaItem(
                    uri = uri,
                    fileName = fileName,
                    kind = MediaKind.AI_EDIT,
                    timestampMs = System.currentTimeMillis(),
                    metadataSummary = "Gemini AI Edit · \"$shortPrompt\"",
                    isVideo = false
                )
                _uiState.update { state ->
                    val updatedHistory = (listOf(item) + state.capturedHistory).take(24)
                    state.copy(
                        latestMedia = item,
                        capturedHistory = updatedHistory
                    )
                }
                postTransientStatus("Saved AI Edit: $fileName")
                onComplete(uri)
            } else {
                postTransientStatus("Failed to save AI edited photo to MediaStore")
                onComplete(null)
            }
        }
    }

    private fun handlePostCaptureAutoEnhance(
        originalItem: CapturedMediaItem,
        isNightCapture: Boolean
    ) {
        val settings = _uiState.value.settings
        if (settings.cloudAutoEnhanceEnabled && _uiState.value.isAiEnhanceEnabled) {
            if (!settings.cloudAiConsentGranted && !settings.cloudAiConsentDeclined) {
                _uiState.update {
                    it.copy(
                        showCloudConsentDialog = true,
                        pendingConsentCaptureUri = originalItem.uri,
                        pendingConsentFileName = originalItem.fileName
                    )
                }
                return
            }
            if (settings.cloudAiConsentGranted) {
                enqueueCloudWorkManagerJob(originalItem, isNightCapture)
                return
            }
        }
        autoEnhanceCapturedPhoto(originalItem)
    }

    private fun enqueueCloudWorkManagerJob(
        originalItem: CapturedMediaItem,
        isNightCapture: Boolean,
        existingJobId: String? = null
    ) {
        val state = _uiState.value
        val sceneMode = when {
            isNightCapture || originalItem.kind == MediaKind.NIGHT -> "night_sky"
            originalItem.kind == MediaKind.PORTRAIT || state.activeMode == CameraMode.PORTRAIT -> "portrait"
            else -> "auto"
        }
        val preserveStars = isNightCapture || state.settings.nightSkyDenoiseMode != NightSkyDenoiseMode.OFF
        val record = CloudEnhancementScheduler.enqueuePhotoEnhancement(
            context = getApplication(),
            sourceUri = originalItem.uri,
            fileName = originalItem.fileName,
            sceneMode = sceneMode,
            preserveStars = preserveStars,
            outputFormat = state.settings.photoFormat,
            backendBaseUrl = state.settings.backendBaseUrl,
            existingJobId = existingJobId
        )
        _uiState.update { current ->
            val updated = listOf(record) + current.enhancementJobs.filterNot { it.id == record.id }
            current.copy(enhancementJobs = updated.take(40))
        }
        postTransientStatus("Queued AI Enhancement for ${originalItem.fileName}")
    }

    private fun applyUpdatedEnhancementJobs(jobs: List<EnhancementJobRecord>) {
        var newlyCompletedItem: CapturedMediaItem? = null
        jobs.forEach { job ->
            if (job.status == EnhancementStatus.ENHANCED &&
                job.enhancedUri != null &&
                surfacedEnhancedJobs.add(job.id)
            ) {
                val enhUri = runCatching { Uri.parse(job.enhancedUri) }.getOrNull()
                val origUri = runCatching { Uri.parse(job.originalUri) }.getOrNull()
                if (enhUri != null) {
                    val alreadyInHistory = _uiState.value.capturedHistory.any { it.uri == enhUri }
                    if (!alreadyInHistory) {
                        newlyCompletedItem = CapturedMediaItem(
                            uri = enhUri,
                            fileName = job.enhancedFileName ?: "OPTIC600_AI_ENH.jpg",
                            kind = MediaKind.AI_EDIT,
                            timestampMs = job.updatedAtMs,
                            metadataSummary = job.summary ?: "HONOR Cloud AI Enhanced",
                            isVideo = false,
                            pairedOriginalUri = origUri,
                            aiEnhancementSummary = job.summary
                        )
                    }
                }
            }
        }

        _uiState.update { state ->
            val updatedHistory = if (newlyCompletedItem != null) {
                (listOf(newlyCompletedItem!!) + state.capturedHistory).take(24)
            } else {
                state.capturedHistory
            }
            state.copy(
                enhancementJobs = jobs,
                latestMedia = newlyCompletedItem ?: state.latestMedia,
                capturedHistory = updatedHistory
            )
        }
        newlyCompletedItem?.let { item ->
            postTransientStatus("AI Enhanced saved: ${item.fileName}")
        }
    }

    fun grantCloudAiConsent(allowCloudUpload: Boolean, disableAutoEnhanceCompletely: Boolean = false) {
        val pendingUri = _uiState.value.pendingConsentCaptureUri
        val pendingName = _uiState.value.pendingConsentFileName
        updateSettings { s ->
            when {
                disableAutoEnhanceCompletely -> s.copy(
                    autoAiEnhance = false,
                    cloudAutoEnhanceEnabled = false,
                    cloudAiConsentGranted = false,
                    cloudAiConsentDeclined = true
                )
                allowCloudUpload -> s.copy(
                    autoAiEnhance = true,
                    cloudAutoEnhanceEnabled = true,
                    cloudAiConsentGranted = true,
                    cloudAiConsentDeclined = false
                )
                else -> s.copy(
                    autoAiEnhance = true,
                    cloudAutoEnhanceEnabled = false,
                    cloudAiConsentGranted = false,
                    cloudAiConsentDeclined = true
                )
            }
        }
        _uiState.update {
            it.copy(
                isAiEnhanceEnabled = !disableAutoEnhanceCompletely,
                showCloudConsentDialog = false,
                pendingConsentCaptureUri = null,
                pendingConsentFileName = null
            )
        }

        if (disableAutoEnhanceCompletely) {
            postTransientStatus("Auto AI Enhance disabled")
            return
        }

        if (allowCloudUpload) {
            if (pendingUri != null) {
                val pendingItem = _uiState.value.capturedHistory.firstOrNull { it.uri == pendingUri }
                    ?: CapturedMediaItem(
                        uri = pendingUri,
                        fileName = pendingName ?: "OPTIC600.jpg",
                        kind = MediaKind.JPEG,
                        timestampMs = System.currentTimeMillis(),
                        metadataSummary = "Original"
                    )
                enqueueCloudWorkManagerJob(
                    originalItem = pendingItem,
                    isNightCapture = _uiState.value.activeMode == CameraMode.NIGHT
                )
            } else {
                postTransientStatus("Cloud AI consent saved (Gemini API ready)")
            }
        } else {
            postTransientStatus("On-device AI only mode active (no cloud uploads)")
            if (pendingUri != null) {
                enhancePhotoOffline(pendingUri)
            }
        }
    }

    fun dismissCloudConsentDialog() {
        _uiState.update {
            it.copy(
                showCloudConsentDialog = false,
                pendingConsentCaptureUri = null,
                pendingConsentFileName = null
            )
        }
    }

    fun openCloudConsentPrompt() {
        _uiState.update { it.copy(showCloudConsentDialog = true) }
    }

    fun revokeCloudAiConsent() {
        CloudEnhancementScheduler.cancelAllPending(getApplication())
        updateSettings {
            it.copy(
                cloudAiConsentGranted = false,
                cloudAiConsentDeclined = true,
                cloudAutoEnhanceEnabled = false
            )
        }
        postTransientStatus("Cloud AI consent revoked — originals stay local")
    }

    fun setBackendBaseUrl(rawUrl: String): Boolean {
        val trimmed = rawUrl.trim()
        if (trimmed.isNotEmpty() && !CloudBackendClient.isValidHttpsBackendUrl(trimmed)) {
            postTransientStatus("Backend URL must start with https:// and contain no spaces")
            return false
        }
        val normalized = if (trimmed.isEmpty()) "" else CloudBackendClient.normalizeBaseUrl(trimmed)
        updateSettings { it.copy(backendBaseUrl = normalized) }
        postTransientStatus(
            if (normalized.isEmpty()) "Cloud backend URL cleared" else "HTTPS backend configured"
        )
        return true
    }

    fun retryEnhancementJob(jobId: String) {
        val job = _uiState.value.enhancementJobs.firstOrNull { it.id == jobId }
            ?: queueStore.getById(jobId)
            ?: return
        val sourceUri = runCatching { Uri.parse(job.originalUri) }.getOrNull() ?: return
        val settings = _uiState.value.settings
        if (!settings.cloudAiConsentGranted) {
            _uiState.update {
                it.copy(
                    showCloudConsentDialog = true,
                    pendingConsentCaptureUri = sourceUri,
                    pendingConsentFileName = job.originalFileName
                )
            }
            return
        }
        val syntheticItem = CapturedMediaItem(
            uri = sourceUri,
            fileName = job.originalFileName,
            kind = MediaKind.JPEG,
            timestampMs = job.createdAtMs,
            metadataSummary = "Original"
        )
        enqueueCloudWorkManagerJob(
            originalItem = syntheticItem,
            isNightCapture = job.modeLabel.contains("Night", ignoreCase = true),
            existingJobId = job.id
        )
    }

    fun setEnhancementQueueSheetVisible(visible: Boolean) {
        _uiState.update { it.copy(showEnhancementQueueSheet = visible) }
    }

    fun clearCompletedEnhancementJobs() {
        queueStore.clearCompleted()
    }

    private fun autoEnhanceCapturedPhoto(originalItem: CapturedMediaItem) {
        autoEnhanceJob?.cancel()
        autoEnhanceJob = viewModelScope.launch {
            enhancePhotoInternal(
                sourceUri = originalItem.uri,
                originalItem = originalItem,
                deleteOriginalIfSettingOff = true,
                runHonorAiIfNotNight = _uiState.value.isAiEnhanceEnabled,
                onComplete = {}
            )
        }
    }

    fun enhancePhotoOffline(
        sourceUri: Uri,
        onComplete: (CapturedMediaItem?) -> Unit = {}
    ) {
        val existing = _uiState.value.capturedHistory.firstOrNull { it.uri == sourceUri }
        viewModelScope.launch {
            enhancePhotoInternal(
                sourceUri = sourceUri,
                originalItem = existing,
                deleteOriginalIfSettingOff = false,
                runHonorAiIfNotNight = true,
                onComplete = onComplete
            )
        }
    }

    private suspend fun enhancePhotoInternal(
        sourceUri: Uri,
        originalItem: CapturedMediaItem?,
        deleteOriginalIfSettingOff: Boolean,
        runHonorAiIfNotNight: Boolean,
        onComplete: (CapturedMediaItem?) -> Unit
    ) {
        _uiState.update { it.copy(processingBannerText = "AI Imaging Engine Analyzing Scene...") }

        val maxMem = Runtime.getRuntime().maxMemory()
        val fullDecodeEdge = if (maxMem in 1L..268_435_456L) 2880 else 4608
        val sourceBitmap = GeminiPhotoEnhancer.decodeScaledOrientedBitmap(
            context = getApplication(),
            uri = sourceUri,
            maxEdgePx = fullDecodeEdge
        )
        if (sourceBitmap == null) {
            _uiState.update { it.copy(processingBannerText = null) }
            postTransientStatus("AI Enhance skipped (unsupported source format)")
            onComplete(null)
            return
        }

        val stateBefore = _uiState.value
        val nightModePref = stateBefore.settings.nightSkyDenoiseMode
        val isNightCapture = originalItem?.kind == MediaKind.NIGHT ||
            stateBefore.activeMode == CameraMode.NIGHT

        if (nightModePref != NightSkyDenoiseMode.OFF) {
            _uiState.update { it.copy(processingBannerText = "AI Night Sky Denoise (Preserving Stars)...") }
            val nightResult = NightSkyDenoiseEngine.denoiseNightSkyBitmap(
                context = getApplication(),
                sourceBitmap = sourceBitmap,
                mode = nightModePref,
                isNightModeCapture = isNightCapture
            )
            val nightRes = nightResult.getOrNull()
            if (nightRes != null && nightRes.wasApplied) {
                if (!sourceBitmap.isRecycled && nightRes.bitmap !== sourceBitmap) {
                    sourceBitmap.recycle()
                }
                val stateSnapshot = _uiState.value
                val outputFormat = when (stateSnapshot.settings.photoFormat) {
                    PhotoFormatOption.RAW_DNG,
                    PhotoFormatOption.RAW_PLUS_JPEG -> PhotoFormatOption.JPEG_MAX
                    else -> stateSnapshot.settings.photoFormat
                }
                val (bytes, mimeType, ext) = GeminiPhotoEnhancer.encodeBitmap(nightRes.bitmap, outputFormat)
                val widthOut = nightRes.bitmap.width
                val heightOut = nightRes.bitmap.height
                if (!nightRes.bitmap.isRecycled) nightRes.bitmap.recycle()

                val location = if (stateSnapshot.settings.locationTagEnabled && stateSnapshot.hasLocationPermission) {
                    withContext(Dispatchers.IO) { storage.getLastKnownCoarseLocation() }
                } else {
                    null
                }
                val saved = storage.savePhotoBytes(
                    bytes = bytes,
                    mimeType = mimeType,
                    extension = ext,
                    prefix = "OPTIC600_NIGHT_AI",
                    location = location
                )
                if (saved != null) {
                    val (uri, fileName) = saved
                    val keepOriginal = !deleteOriginalIfSettingOff || _uiState.value.settings.keepOriginalWithAi
                    if (!keepOriginal && originalItem != null) {
                        storage.deleteMediaUri(originalItem.uri)
                    }
                    val aiItem = CapturedMediaItem(
                        uri = uri,
                        fileName = fileName,
                        kind = MediaKind.AI_EDIT,
                        timestampMs = System.currentTimeMillis(),
                        metadataSummary = "${widthOut}×${heightOut} · Night Sky AI · ${nightRes.starsPreservedCount} stars · ${ext.uppercase()}",
                        isVideo = false,
                        pairedOriginalUri = if (keepOriginal) (originalItem?.pairedOriginalUri ?: sourceUri) else null,
                        aiEnhancementSummary = nightRes.summary
                    )
                    _uiState.update { state ->
                        val baseHistory = if (keepOriginal || originalItem == null) {
                            state.capturedHistory
                        } else {
                            state.capturedHistory.filterNot { it.uri == originalItem.uri }
                        }
                        state.copy(
                            latestMedia = aiItem,
                            capturedHistory = (listOf(aiItem) + baseHistory).take(24),
                            processingBannerText = null
                        )
                    }
                    postTransientStatus(
                        "Night Sky Denoised · ${nightRes.starsPreservedCount} stars kept (${nightRes.processingTimeMs}ms)"
                    )
                    onComplete(aiItem)
                } else {
                    _uiState.update { it.copy(processingBannerText = null) }
                    postTransientStatus("Night Sky save failed — preserved original photo")
                    onComplete(null)
                }
                return
            }
        }

        if (!runHonorAiIfNotNight) {
            if (!sourceBitmap.isRecycled) sourceBitmap.recycle()
            _uiState.update { it.copy(processingBannerText = null) }
            onComplete(null)
            return
        }

        _uiState.update { it.copy(processingBannerText = "HONOR AI Engine Enhancing (Offline ONNX)...") }
        val hwMax = stateBefore.activeCamera?.zoomRatioRange?.endInclusive ?: 1f
        val digitalZoom = if (stateBefore.zoomRatio > hwMax) stateBefore.zoomRatio / hwMax else 1f
        val result = HonorAiEnhancementEngine.enhancePhoto(
            context = getApplication(),
            sourceBitmap = sourceBitmap,
            digitalZoomApplied = digitalZoom
        )
        if (!sourceBitmap.isRecycled) {
            sourceBitmap.recycle()
        }

        result.onSuccess { res ->
            val stateSnapshot = _uiState.value
            val outputFormat = when (stateSnapshot.settings.photoFormat) {
                PhotoFormatOption.RAW_DNG,
                PhotoFormatOption.RAW_PLUS_JPEG -> PhotoFormatOption.JPEG_MAX
                else -> stateSnapshot.settings.photoFormat
            }
            val (bytes, mimeType, ext) = GeminiPhotoEnhancer.encodeBitmap(res.bitmap, outputFormat)
            val widthOut = res.bitmap.width
            val heightOut = res.bitmap.height
            if (!res.bitmap.isRecycled) res.bitmap.recycle()

            val location = if (stateSnapshot.settings.locationTagEnabled && stateSnapshot.hasLocationPermission) {
                withContext(Dispatchers.IO) { storage.getLastKnownCoarseLocation() }
            } else {
                null
            }
            val saved = storage.savePhotoBytes(
                bytes = bytes,
                mimeType = mimeType,
                extension = ext,
                prefix = "OPTIC600_HONOR_AI",
                location = location
            )

            if (saved != null) {
                val (uri, fileName) = saved
                val keepOriginal = !deleteOriginalIfSettingOff || _uiState.value.settings.keepOriginalWithAi
                if (!keepOriginal && originalItem != null) {
                    storage.deleteMediaUri(originalItem.uri)
                }
                val aiItem = CapturedMediaItem(
                    uri = uri,
                    fileName = fileName,
                    kind = MediaKind.AI_EDIT,
                    timestampMs = System.currentTimeMillis(),
                    metadataSummary = "${widthOut}×${heightOut} · HONOR AI (${res.scene.label}) · ${ext.uppercase()}",
                    isVideo = false,
                    pairedOriginalUri = if (keepOriginal) (originalItem?.pairedOriginalUri ?: sourceUri) else null,
                    aiEnhancementSummary = res.summary
                )
                _uiState.update { state ->
                    val baseHistory = if (keepOriginal || originalItem == null) {
                        state.capturedHistory
                    } else {
                        state.capturedHistory.filterNot { it.uri == originalItem.uri }
                    }
                    state.copy(
                        latestMedia = aiItem,
                        capturedHistory = (listOf(aiItem) + baseHistory).take(24),
                        processingBannerText = null
                    )
                }
                postTransientStatus("HONOR AI Enhanced: ${res.scene.label} (${res.processingTimeMs}ms)")
                onComplete(aiItem)
            } else {
                _uiState.update { it.copy(processingBannerText = null) }
                postTransientStatus("HONOR AI save failed — preserved original photo")
                onComplete(null)
            }
        }.onFailure { err ->
            _uiState.update { it.copy(processingBannerText = null) }
            postTransientStatus("HONOR AI failed: ${err.localizedMessage ?: "unknown error"}")
            onComplete(null)
        }
    }

    fun setAboutDialogVisible(visible: Boolean) {
        _uiState.update { it.copy(showAboutDialog = visible) }
    }

    private fun syncLiveEngineControls() {
        val s = _uiState.value
        if (useCameraXActive && cameraXEngine.isActive()) {
            cameraXEngine.applyLiveControls(
                photoHdr = s.isPhotoHdrEnabled,
                filter = s.activeFilter,
                flash = s.flashMode,
                zoom = s.zoomRatio,
                exposureCompSteps = s.proControls.exposureCompSteps,
                settings = s.settings,
                rotation = currentDisplayRotation
            )
        } else {
            engine.updateLiveControls(
                photoHdr = s.isPhotoHdrEnabled,
                filter = s.activeFilter,
                flash = s.flashMode,
                zoom = s.zoomRatio,
                pro = s.proControls,
                settings = s.settings,
                rotation = currentDisplayRotation
            )
        }
    }

    private fun postTransientStatus(msg: String) {
        _uiState.update { it.copy(statusMessage = msg) }
        statusClearJob?.cancel()
        statusClearJob = viewModelScope.launch {
            delay(2800)
            _uiState.update { it.copy(statusMessage = null) }
        }
    }

    private fun computeEffectiveLogProfile(state: CameraUiState): CameraLogProfile {
        if (state.activeMode == CameraMode.PRO && state.proControls.logProfile != CameraLogProfile.NONE) {
            return state.proControls.logProfile
        }
        if (state.settings.logProfile != CameraLogProfile.NONE) {
            return state.settings.logProfile
        }
        val isVideo = state.activeMode == CameraMode.VIDEO ||
            (state.activeMode == CameraMode.PRO && state.proControls.isVideoMode)
        if (isVideo && state.settings.videoFormat == VideoFormatOption.LOG_CINE_10BIT) {
            return CameraLogProfile.HONOR_MAGIC_LOG
        }
        return CameraLogProfile.NONE
    }

    private fun seedProDefaults(
        camera: CameraDeviceInfo?,
        existing: ProControlsState
    ): ProControlsState {
        if (camera == null) return existing
        val midIso = camera.isoRange?.let { ((it.lower + it.upper) / 4).coerceIn(it.lower, it.upper) }
            ?: existing.iso
        val resolvedIso = if (existing.isAutoIso) {
            midIso
        } else {
            camera.isoRange?.let { existing.iso.coerceIn(it.lower, it.upper) } ?: existing.iso
        }

        val midShutter = camera.exposureTimeRangeNs?.let {
            20_000_000L.coerceIn(it.lower, it.upper)
        } ?: existing.shutterTimeNs
        // Support up to 30 seconds manual shutter across all cameras via computational stacking
        val resolvedShutter = if (existing.isAutoShutter) {
            midShutter
        } else {
            val minExp = camera.exposureTimeRangeNs?.lower ?: 50_000L
            existing.shutterTimeNs.coerceIn(minExp, 30_000_000_000L)
        }

        val defaultFocus = (camera.minFocusDistance * 0.25f).coerceAtLeast(0f)
        val resolvedFocus = if (existing.isAutoFocus) {
            defaultFocus
        } else {
            existing.focusDistance.coerceIn(0f, camera.minFocusDistance.coerceAtLeast(0f))
        }
        val clampedEv = existing.exposureCompSteps.coerceIn(
            camera.exposureCompRange.lower,
            camera.exposureCompRange.upper
        )
        return existing.copy(
            iso = resolvedIso,
            shutterTimeNs = resolvedShutter,
            focusDistance = resolvedFocus,
            whiteBalanceKelvin = existing.whiteBalanceKelvin.coerceIn(1000, 15000),
            exposureCompSteps = clampedEv
        )
    }

    private fun persistSessionIfEnabled() {
        val state = _uiState.value
        if (!state.settings.rememberSettings) return
        val pro = state.proControls
        prefs.edit()
            .putString("session_active_mode", state.activeMode.name)
            .putString("session_more_sub_mode", state.activeMoreSubMode.name)
            .putString("session_camera_id", state.activeCamera?.cameraId)
            .putString("session_lens_facing", state.activeCamera?.facing?.name)
            .putFloat("session_zoom_ratio", state.zoomRatio)
            .putString("session_filter", state.activeFilter.name)
            .putBoolean("session_photo_hdr", state.isPhotoHdrEnabled)
            .putBoolean("session_live_photo", state.isLivePhotoEnabled)
            .putString("session_flash_mode", state.flashMode.name)
            .putBoolean("session_full_res", state.useFullResolution)
            .putBoolean("session_show_histogram", state.showHistogram)
            .putString("session_hs_profile_id", state.selectedHighSpeedProfile?.id)
            .putBoolean("pro_is_video", pro.isVideoMode)
            .putString("pro_metering", pro.meteringMode.name)
            .putInt("pro_iso", pro.iso)
            .putLong("pro_shutter_ns", pro.shutterTimeNs)
            .putFloat("pro_focus_dist", pro.focusDistance)
            .putInt("pro_wb_kelvin", pro.whiteBalanceKelvin)
            .putInt("pro_ev_steps", pro.exposureCompSteps)
            .putBoolean("pro_auto_iso", pro.isAutoIso)
            .putBoolean("pro_auto_shutter", pro.isAutoShutter)
            .putBoolean("pro_auto_focus", pro.isAutoFocus)
            .putString("pro_focus_mode", pro.focusMode.name)
            .putBoolean("pro_auto_wb", pro.isAutoWb)
            .putString("pro_wb_preset", pro.wbPreset.name)
            .putString("pro_scene_mode", pro.sceneMode.name)
            .putString("pro_format", pro.format.name)
            .putString("pro_log_profile", pro.logProfile.name)
            .apply()
    }

    private fun loadPersistedSessionState(
        base: CameraUiState,
        loadedSettings: CameraSettingsState
    ): CameraUiState {
        val savedMode = runCatching {
            CameraMode.valueOf(prefs.getString("session_active_mode", CameraMode.PHOTO.name)!!)
        }.getOrDefault(CameraMode.PHOTO)
        val savedSubMode = runCatching {
            MoreSubMode.valueOf(prefs.getString("session_more_sub_mode", MoreSubMode.NONE.name)!!)
        }.getOrDefault(MoreSubMode.NONE)
        val savedFilter = runCatching {
            CameraFilter.valueOf(prefs.getString("session_filter", CameraFilter.ORIGINAL.name)!!)
        }.getOrDefault(CameraFilter.ORIGINAL)
        val savedFlash = runCatching {
            FlashMode.valueOf(prefs.getString("session_flash_mode", FlashMode.OFF.name)!!)
        }.getOrDefault(FlashMode.OFF)
        val savedPro = ProControlsState(
            isVideoMode = prefs.getBoolean("pro_is_video", false),
            meteringMode = runCatching {
                MeteringMode.valueOf(prefs.getString("pro_metering", MeteringMode.MATRIX.name)!!)
            }.getOrDefault(MeteringMode.MATRIX),
            iso = prefs.getInt("pro_iso", 200),
            shutterTimeNs = prefs.getLong("pro_shutter_ns", 20_000_000L).coerceIn(50_000L, 30_000_000_000L),
            focusDistance = prefs.getFloat("pro_focus_dist", 0f),
            whiteBalanceKelvin = prefs.getInt("pro_wb_kelvin", 5200).coerceIn(1000, 15000),
            exposureCompSteps = prefs.getInt("pro_ev_steps", 0),
            isAutoIso = prefs.getBoolean("pro_auto_iso", true),
            isAutoShutter = prefs.getBoolean("pro_auto_shutter", true),
            isAutoFocus = prefs.getBoolean("pro_auto_focus", true),
            focusMode = runCatching {
                FocusModeOption.valueOf(prefs.getString("pro_focus_mode", FocusModeOption.CONTINUOUS_PICTURE.name)!!)
            }.getOrDefault(FocusModeOption.CONTINUOUS_PICTURE),
            isAutoWb = prefs.getBoolean("pro_auto_wb", true),
            wbPreset = runCatching {
                WhiteBalancePreset.valueOf(prefs.getString("pro_wb_preset", WhiteBalancePreset.AUTO.name)!!)
            }.getOrDefault(WhiteBalancePreset.AUTO),
            sceneMode = runCatching {
                CameraSceneMode.valueOf(prefs.getString("pro_scene_mode", CameraSceneMode.AUTO.name)!!)
            }.getOrDefault(CameraSceneMode.AUTO),
            format = runCatching {
                ProFormatOption.valueOf(prefs.getString("pro_format", ProFormatOption.JPG.name)!!)
            }.getOrDefault(ProFormatOption.JPG),
            logProfile = runCatching {
                CameraLogProfile.valueOf(prefs.getString("pro_log_profile", CameraLogProfile.NONE.name)!!)
            }.getOrDefault(CameraLogProfile.NONE)
        )
        val savedZoom = prefs.getFloat("session_zoom_ratio", 1.0f).coerceIn(0.7f, 30.0f)

        return base.copy(
            settings = loadedSettings,
            activeMode = savedMode,
            activeMoreSubMode = if (savedMode == CameraMode.MORE) savedSubMode else MoreSubMode.NONE,
            activeFilter = savedFilter,
            isFilmLutEnabled = savedFilter != CameraFilter.ORIGINAL,
            isPhotoHdrEnabled = prefs.getBoolean("session_photo_hdr", true),
            isLivePhotoEnabled = prefs.getBoolean("session_live_photo", false),
            isAiEnhanceEnabled = loadedSettings.autoAiEnhance,
            flashMode = savedFlash,
            useFullResolution = prefs.getBoolean("session_full_res", false),
            showHistogram = prefs.getBoolean("session_show_histogram", true),
            zoomRatio = savedZoom,
            proControls = savedPro
        )
    }

    private fun persistSettings(s: CameraSettingsState) {
        prefs.edit()
            .putBoolean("watermark", s.watermarkEnabled)
            .putBoolean("remember", s.rememberSettings)
            .putBoolean("status_hdr", s.customizeStatusBarShowHdr)
            .putBoolean("status_filter", s.customizeStatusBarShowFilter)
            .putBoolean("auto_lens", s.autoLensSwitching)
            .putString("ai_action", s.aiButtonAction)
            .putBoolean("gpu_accel", s.gpuAccelerationEnabled)
            .putBoolean("sustained_perf", s.sustainedPerformanceEnabled)
            .putString("photo_aspect", s.photoAspectRatio.name)
            .putString("photo_format", s.photoFormat.name)
            .putInt("focal_mm", s.focalLengthMm)
            .putBoolean("smart_capture", s.smartCapture)
            .putBoolean("realistic_hdr", s.realisticHdrFusion)
            .putBoolean("recommend_filters", s.recommendFilters)
            .putBoolean("auto_ai_enhance", s.autoAiEnhance)
            .putString("night_sky_denoise", s.nightSkyDenoiseMode.name)
            .putBoolean("keep_orig_ai", s.keepOriginalWithAi)
            .putBoolean("cloud_auto_enhance_enabled", s.cloudAutoEnhanceEnabled)
            .putBoolean("cloud_ai_consent_granted", s.cloudAiConsentGranted)
            .putBoolean("cloud_ai_consent_declined", s.cloudAiConsentDeclined)
            .putString("cloud_backend_base_url", s.backendBaseUrl)
            .putString("vid_res", s.videoResolution.name)
            .putString("vid_fps", s.videoFps.name)
            .putString("vid_format", s.videoFormat.name)
            .putString("vid_bitrate", s.videoBitrate.name)
            .putString("vid_aspect", s.videoAspectRatio.name)
            .putString("log_profile", s.logProfile.name)
            .putBoolean("auto_fps", s.autoFps)
            .putBoolean("lock_wb", s.lockWhiteBalance)
            .putBoolean("eff_format", s.efficientVideoFormat)
            .putBoolean("screen_off_rec", s.screenOffRecording)
            .putBoolean("audio_nr", s.audioNoiseReduction)
            .putBoolean("ois", s.oisEnabled)
            .putBoolean("eis", s.eisEnabled)
            .putBoolean("horizon_lock", s.horizonLockEnabled)
            .putInt("eis_margin", s.eisCropMarginPercent)
            .putBoolean("ai_cam", s.aiCameraEnabled)
            .putInt("timer", s.timerSeconds)
            .putString("quick_launch", s.quickLaunchAction)
            .putString("grid", s.gridOverlay.name)
            .putBoolean("level", s.levelEnabled)
            .putBoolean("auto_level", s.autoLevelEnabled)
            .putBoolean("face_detect", s.faceDetectionEnabled)
            .putBoolean("mute", s.muteAudioAndShutter)
            .putBoolean("mirror_front", s.mirrorFrontCamera)
            .putBoolean("floating_shutter", s.floatingShutterEnabled)
            .putBoolean("location_tag", s.locationTagEnabled)
            .apply()
    }

    private fun loadPersistedSettings(): CameraSettingsState {
        val cloudAuto = prefs.getBoolean("cloud_auto_enhance_enabled", true)
        val cloudConsent = prefs.getBoolean("cloud_ai_consent_granted", false)
        val cloudDeclined = prefs.getBoolean("cloud_ai_consent_declined", false)
        val backendUrl = prefs.getString("cloud_backend_base_url", "") ?: ""
        if (!prefs.getBoolean("remember", true)) {
            return CameraSettingsState(
                rememberSettings = false,
                cloudAutoEnhanceEnabled = cloudAuto,
                cloudAiConsentGranted = cloudConsent,
                cloudAiConsentDeclined = cloudDeclined,
                backendBaseUrl = backendUrl
            )
        }
        return CameraSettingsState(
            watermarkEnabled = prefs.getBoolean("watermark", false),
            rememberSettings = prefs.getBoolean("remember", true),
            customizeStatusBarShowHdr = prefs.getBoolean("status_hdr", true),
            customizeStatusBarShowFilter = prefs.getBoolean("status_filter", true),
            autoLensSwitching = prefs.getBoolean("auto_lens", true),
            aiButtonAction = prefs.getString("ai_action", "AI Enhance") ?: "AI Enhance",
            gpuAccelerationEnabled = prefs.getBoolean("gpu_accel", true),
            sustainedPerformanceEnabled = prefs.getBoolean("sustained_perf", true),
            photoAspectRatio = runCatching {
                AspectRatioOption.valueOf(prefs.getString("photo_aspect", AspectRatioOption.RATIO_4_3.name)!!)
            }.getOrDefault(AspectRatioOption.RATIO_4_3),
            photoFormat = runCatching {
                PhotoFormatOption.valueOf(prefs.getString("photo_format", PhotoFormatOption.JPEG_STANDARD.name)!!)
            }.getOrDefault(PhotoFormatOption.JPEG_STANDARD),
            focalLengthMm = prefs.getInt("focal_mm", 23),
            smartCapture = prefs.getBoolean("smart_capture", true),
            realisticHdrFusion = prefs.getBoolean("realistic_hdr", true),
            recommendFilters = prefs.getBoolean("recommend_filters", true),
            autoAiEnhance = prefs.getBoolean("auto_ai_enhance", true),
            nightSkyDenoiseMode = runCatching {
                NightSkyDenoiseMode.valueOf(prefs.getString("night_sky_denoise", NightSkyDenoiseMode.AUTO.name)!!)
            }.getOrDefault(NightSkyDenoiseMode.AUTO),
            keepOriginalWithAi = prefs.getBoolean("keep_orig_ai", true),
            cloudAutoEnhanceEnabled = cloudAuto,
            cloudAiConsentGranted = cloudConsent,
            cloudAiConsentDeclined = cloudDeclined,
            backendBaseUrl = backendUrl,
            videoResolution = runCatching {
                VideoResolutionOption.valueOf(prefs.getString("vid_res", VideoResolutionOption.UHD_4K.name)!!)
            }.getOrDefault(VideoResolutionOption.UHD_4K),
            videoFps = runCatching {
                VideoFpsOption.valueOf(prefs.getString("vid_fps", VideoFpsOption.FPS_30.name)!!)
            }.getOrDefault(VideoFpsOption.FPS_30),
            videoFormat = runCatching {
                VideoFormatOption.valueOf(prefs.getString("vid_format", VideoFormatOption.DOLBY_VISION_HDR.name)!!)
            }.getOrDefault(VideoFormatOption.DOLBY_VISION_HDR),
            videoBitrate = runCatching {
                VideoBitrateOption.valueOf(prefs.getString("vid_bitrate", VideoBitrateOption.MBPS_60.name)!!)
            }.getOrDefault(VideoBitrateOption.MBPS_60),
            videoAspectRatio = runCatching {
                AspectRatioOption.valueOf(prefs.getString("vid_aspect", AspectRatioOption.RATIO_16_9.name)!!)
            }.getOrDefault(AspectRatioOption.RATIO_16_9),
            logProfile = runCatching {
                CameraLogProfile.valueOf(prefs.getString("log_profile", CameraLogProfile.NONE.name)!!)
            }.getOrDefault(CameraLogProfile.NONE),
            autoFps = prefs.getBoolean("auto_fps", false),
            lockWhiteBalance = prefs.getBoolean("lock_wb", false),
            efficientVideoFormat = prefs.getBoolean("eff_format", false),
            screenOffRecording = prefs.getBoolean("screen_off_rec", false),
            audioNoiseReduction = prefs.getBoolean("audio_nr", true),
            oisEnabled = prefs.getBoolean("ois", false),
            eisEnabled = prefs.getBoolean("eis", true),
            horizonLockEnabled = prefs.getBoolean("horizon_lock", false),
            eisCropMarginPercent = prefs.getInt("eis_margin", 15),
            aiCameraEnabled = prefs.getBoolean("ai_cam", true),
            timerSeconds = prefs.getInt("timer", 0),
            quickLaunchAction = prefs.getString("quick_launch", "Double-press Volume Down") ?: "Double-press Volume Down",
            gridOverlay = runCatching {
                GridOverlayType.valueOf(prefs.getString("grid", GridOverlayType.NONE.name)!!)
            }.getOrDefault(GridOverlayType.NONE),
            levelEnabled = prefs.getBoolean("level", true),
            autoLevelEnabled = prefs.getBoolean("auto_level", false),
            faceDetectionEnabled = prefs.getBoolean("face_detect", true),
            muteAudioAndShutter = prefs.getBoolean("mute", false),
            mirrorFrontCamera = prefs.getBoolean("mirror_front", true),
            floatingShutterEnabled = prefs.getBoolean("floating_shutter", false),
            locationTagEnabled = prefs.getBoolean("location_tag", false)
        )
    }

    override fun onCleared() {
        super.onCleared()
        onLifecyclePause()
        cameraXEngine.release()
    }
}
