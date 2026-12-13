package com.example.camera.engine

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraConstrainedHighSpeedCaptureSession
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureFailure
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.DynamicRangeProfiles
import android.hardware.camera2.params.Face
import android.hardware.camera2.params.MeteringRectangle
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.hardware.camera2.params.TonemapCurve
import android.media.Image
import android.media.ImageReader
import android.media.MediaActionSound
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.os.SystemClock
import android.util.Range
import android.util.Size
import android.view.Surface
import androidx.core.content.ContextCompat
import com.example.camera.model.AspectRatioOption
import com.example.camera.model.CameraDeviceInfo
import com.example.camera.model.CameraFilter
import com.example.camera.model.CameraLogProfile
import com.example.camera.model.CameraMode
import com.example.camera.model.CameraSceneMode
import com.example.camera.model.CameraSettingsState
import com.example.camera.model.CapturedMediaItem
import com.example.camera.model.DetectedFaceBox
import com.example.camera.model.FlashMode
import com.example.camera.model.FocusModeOption
import com.example.camera.model.HighSpeedProfileConfig
import com.example.camera.model.LensFacing
import com.example.camera.model.MediaKind
import com.example.camera.model.MeteringMode
import com.example.camera.model.MoreSubMode
import com.example.camera.model.PhotoFormatOption
import com.example.camera.model.ProControlsState
import com.example.camera.model.ProFormatOption
import com.example.camera.model.VideoCaptureTelemetry
import com.example.camera.model.VideoFormatOption
import com.example.camera.model.WhiteBalancePreset
import com.example.camera.ai.NightSkyDenoiseEngine
import com.example.camera.processing.CameraLogEngine
import com.example.camera.processing.ImageProcessingPipeline
import com.example.camera.storage.MediaStoreRepository
import com.example.camera.storage.VideoOutputTarget
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs

interface CameraEngineCallbacks {
    fun onPreviewSizeChosen(size: Size, sensorOrientationDeg: Int, isFront: Boolean)
    fun onHistogramUpdated(bins: List<Float>)
    fun onCaptureStarted()
    fun onMediaSaved(item: CapturedMediaItem)
    fun onBurstProgress(count: Int)
    fun onPanoramaProgress(count: Int)
    fun onLongExposureProgress(remainingSec: Int, totalSec: Int) = Unit
    fun onProcessingBanner(message: String?)
    fun onRecordingStateChanged(recording: Boolean)
    fun onVideoTelemetryUpdated(telemetry: VideoCaptureTelemetry) = Unit
    fun onFacesDetected(faces: List<DetectedFaceBox>) = Unit
    fun onError(message: String)
}

internal fun mapCamera2FacesToNormalized(
    faces: Array<Face>?,
    activeArray: Rect?,
    cropRegion: Rect?,
    sensorOrientationDeg: Int,
    displayRotation: Int,
    isFrontCamera: Boolean
): List<DetectedFaceBox> {
    if (faces.isNullOrEmpty()) return emptyList()
    val refRect = cropRegion?.takeIf { it.width() > 0 && it.height() > 0 }
        ?: activeArray?.takeIf { it.width() > 0 && it.height() > 0 }
        ?: return emptyList()
    val displayDeg = when (displayRotation) {
        Surface.ROTATION_90 -> 90
        Surface.ROTATION_180 -> 180
        Surface.ROTATION_270 -> 270
        else -> 0
    }
    val cwDeg = if (isFrontCamera) {
        (sensorOrientationDeg + displayDeg) % 360
    } else {
        (sensorOrientationDeg - displayDeg + 360) % 360
    }
    val refW = refRect.width().toFloat()
    val refH = refRect.height().toFloat()

    fun transformPoint(sx: Float, sy: Float): Pair<Float, Float> {
        var (dx, dy) = when (cwDeg) {
            90 -> (1f - sy) to sx
            180 -> (1f - sx) to (1f - sy)
            270 -> sy to (1f - sx)
            else -> sx to sy
        }
        if (isFrontCamera) {
            dx = 1f - dx
        }
        return dx.coerceIn(0f, 1f) to dy.coerceIn(0f, 1f)
    }

    return faces.mapNotNull { face ->
        val b = face.bounds ?: return@mapNotNull null
        val nx1 = ((b.left - refRect.left) / refW).coerceIn(0f, 1f)
        val ny1 = ((b.top - refRect.top) / refH).coerceIn(0f, 1f)
        val nx2 = ((b.right - refRect.left) / refW).coerceIn(0f, 1f)
        val ny2 = ((b.bottom - refRect.top) / refH).coerceIn(0f, 1f)
        if (nx2 <= nx1 || ny2 <= ny1) return@mapNotNull null
        val (x1, y1) = transformPoint(nx1, ny1)
        val (x2, y2) = transformPoint(nx2, ny2)
        val l = minOf(x1, x2)
        val r = maxOf(x1, x2)
        val t = minOf(y1, y2)
        val bt = maxOf(y1, y2)
        if (r - l < 0.02f || bt - t < 0.02f) return@mapNotNull null
        DetectedFaceBox(
            id = face.id,
            left = l,
            top = t,
            right = r,
            bottom = bt,
            score = face.score
        )
    }
}

class Camera2Engine(
    private val context: Context,
    private val storage: MediaStoreRepository,
    private val callbacks: CameraEngineCallbacks
) {
    private val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val openCloseLock = Semaphore(1)
    private val actionSound = MediaActionSound()
    private val hwVideoRecorder = HardwareVideoRecorder()
    private val rawVideoRecorder = RawVideoRecorder(context, storage)
    private val videoCodecExecutor = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "Optic600VideoLifecycle").apply {
            priority = Thread.NORM_PRIORITY
            isDaemon = true
        }
    }
    private val recordingTransitionInFlight = AtomicBoolean(false)
    @Volatile private var shutterSoundLoadedAtMs = 0L
    @Volatile private var lastShutterSoundPlayedMs = 0L

    init {
        scope.launch(Dispatchers.IO) {
            runCatching {
                actionSound.load(MediaActionSound.SHUTTER_CLICK)
                shutterSoundLoadedAtMs = SystemClock.elapsedRealtime()
            }
        }
    }

    @Volatile private var cameraGeneration: Long = 0L
    @Volatile private var isOpeningCamera: Boolean = false
    @Volatile private var openingCameraId: String? = null

    private var backgroundThread: HandlerThread? = null
    private var backgroundHandler: Handler? = null
    private var rawVideoThread: HandlerThread? = null
    private var rawVideoHandler: Handler? = null

    @Volatile private var cameraDevice: CameraDevice? = null
    @Volatile private var captureSession: CameraCaptureSession? = null
    private var previewBuilder: CaptureRequest.Builder? = null

    private var surfaceTexture: SurfaceTexture? = null
    private var previewSurface: Surface? = null
    private var activePersistentVideoSurface: Surface? = null
    private var activeVideoEncoderConfig: ResolvedVideoEncoderConfig? = null
    private var usingHardwareCodecRecorder = false
    @Volatile private var isRawVideoSession = false
    @Volatile private var activeRawVideoSize: Size? = null
    @Volatile private var activeRawVideoTargetFps: Int = 24
    private var rawVideoReader: ImageReader? = null
    private var recordPressRealtimeMs = 0L
    private var firstRecordedFrameSeen = false
    private var startupLatencyMs = 0L
    private val camFramesDuringRec = AtomicInteger(0)
    private val camLostFramesDuringRec = AtomicInteger(0)
    @Volatile private var lastSensorFrameNs = 0L
    @Volatile private var rollingWindowStartNs = 0L
    @Volatile private var rollingWindowFrames = 0
    @Volatile private var lastTelemetryPushMs = 0L

    private var jpegReader: ImageReader? = null
    private var rawReader: ImageReader? = null
    private var lumaReader: ImageReader? = null

    private var mediaRecorder: MediaRecorder? = null
    private var activeVideoTarget: VideoOutputTarget? = null
    @Volatile private var isRecordingVideo = false
    private var isSlowMoSession = false
    @Volatile private var isStillReaderHeic = false

    private var currentCameraInfo: CameraDeviceInfo? = null
    private var currentCharacteristics: CameraCharacteristics? = null
    private var currentMode: CameraMode = CameraMode.PHOTO
    private var currentSubMode: MoreSubMode = MoreSubMode.NONE
    private var useFullRes: Boolean = false
    private var isPhotoHdrEnabled: Boolean = true
    private var activeFilter: CameraFilter = CameraFilter.ORIGINAL
    private var flashMode: FlashMode = FlashMode.OFF
    private var zoomRatio: Float = 1.0f
    private var proState: ProControlsState = ProControlsState()
    private var settingsState: CameraSettingsState = CameraSettingsState()
    private var activeHighSpeedProfile: HighSpeedProfileConfig? = null
    private var displayRotation: Int = Surface.ROTATION_0
    @Volatile private var fullViewportRatio: Float = AspectRatioOption.RATIO_FULL.ratio

    private val pendingRawResults = ConcurrentHashMap<Long, TotalCaptureResult>()
    private val pendingRawImages = ConcurrentHashMap<Long, Image>()
    private val multiFrameLock = Any()
    private var expectedMergeCount = 0
    private var mergeModeTag: MediaKind = MediaKind.HDR
    private val collectedMergeFrames = mutableListOf<ByteArray>()

    private var isBurstCaptureActive = false
    private var burstCapturedCount = 0

    private var isPanoramaRecording = false
    private val panoramaFrames = mutableListOf<ByteArray>()

    @Volatile private var isLongExposureActive = false
    @Volatile private var stopLongExposureEarlyRequested = false
    @Volatile private var pendingLongExpDeferred: CompletableDeferred<ByteArray?>? = null
    private var longExposureJob: Job? = null

    private var lastHistogramTimestampMs = 0L
    @Volatile private var captureRollDegSnapshot: Float = 0f
    @Volatile private var lastFacePushMs: Long = 0L
    @Volatile private var hadDetectedFacesLastFrame: Boolean = false

    private val previewFaceDetectCallback = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(
            session: CameraCaptureSession,
            request: CaptureRequest,
            result: TotalCaptureResult
        ) {
            if (isRecordingVideo || !settingsState.faceDetectionEnabled) return
            val now = SystemClock.elapsedRealtime()
            if (now - lastFacePushMs < 110L) return
            lastFacePushMs = now
            val info = currentCameraInfo ?: return
            val activeArray = currentCharacteristics?.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
            val cropRect = result.get(CaptureResult.SCALER_CROP_REGION)
            val rawFaces = result.get(CaptureResult.STATISTICS_FACES)
            val mapped = mapCamera2FacesToNormalized(
                faces = rawFaces,
                activeArray = activeArray,
                cropRegion = cropRect,
                sensorOrientationDeg = info.sensorOrientationDeg,
                displayRotation = displayRotation,
                isFrontCamera = info.facing == LensFacing.FRONT
            )
            if (mapped.isNotEmpty() || hadDetectedFacesLastFrame) {
                hadDetectedFacesLastFrame = mapped.isNotEmpty()
                callbacks.onFacesDetected(mapped)
            }
        }
    }

    fun startBackgroundThread() {
        if (backgroundThread == null) {
            backgroundThread = HandlerThread(
                "Optic600CameraThread",
                Process.THREAD_PRIORITY_URGENT_DISPLAY
            ).also {
                it.start()
                backgroundHandler = Handler(it.looper)
            }
        }
        if (rawVideoThread == null) {
            rawVideoThread = HandlerThread(
                "Optic600RawSensorThread",
                Process.THREAD_PRIORITY_DEFAULT
            ).also {
                it.start()
                rawVideoHandler = Handler(it.looper)
            }
        }
    }

    fun stopBackgroundThread() {
        backgroundThread?.quitSafely()
        try {
            backgroundThread?.join(500)
        } catch (_: InterruptedException) {
        } finally {
            backgroundThread = null
            backgroundHandler = null
        }
        rawVideoThread?.quitSafely()
        try {
            rawVideoThread?.join(500)
        } catch (_: InterruptedException) {
        } finally {
            rawVideoThread = null
            rawVideoHandler = null
        }
    }

    fun attachSurfaceTexture(texture: SurfaceTexture, rotation: Int) {
        surfaceTexture = texture
        displayRotation = rotation
        val info = currentCameraInfo
        if (info != null && cameraDevice == null && !isOpeningCamera) {
            openCameraInternal()
        } else if (cameraDevice != null && captureSession == null) {
            createCaptureSession(cameraGeneration)
        }
    }

    fun detachSurfaceTexture() {
        closeCamera()
        surfaceTexture = null
    }

    @SuppressLint("MissingPermission")
    fun configureAndOpen(
        cameraInfo: CameraDeviceInfo,
        mode: CameraMode,
        subMode: MoreSubMode,
        fullRes: Boolean,
        photoHdr: Boolean,
        filter: CameraFilter,
        flash: FlashMode,
        zoom: Float,
        pro: ProControlsState,
        settings: CameraSettingsState,
        highSpeedProfile: HighSpeedProfileConfig?,
        rotation: Int
    ) {
        val rawRequested = if (mode == CameraMode.PRO) {
            pro.format == ProFormatOption.RAW || pro.format == ProFormatOption.RAW_JPG
        } else {
            settings.photoFormat.needsRaw
        }
        val prevRawRequested = if (currentMode == CameraMode.PRO) {
            proState.format == ProFormatOption.RAW || proState.format == ProFormatOption.RAW_JPG
        } else {
            settingsState.photoFormat.needsRaw
        }
        val needsReopen = currentCameraInfo?.cameraId != cameraInfo.cameraId
        val needsNewSession = needsReopen ||
            currentMode != mode ||
            currentSubMode != subMode ||
            useFullRes != fullRes ||
            rawRequested != prevRawRequested ||
            settingsState.photoFormat != settings.photoFormat ||
            proState.format != pro.format ||
            proState.isVideoMode != pro.isVideoMode ||
            settingsState.videoResolution != settings.videoResolution ||
            settingsState.videoFps != settings.videoFps ||
            settingsState.videoFormat != settings.videoFormat ||
            settingsState.videoBitrate != settings.videoBitrate ||
            settingsState.muteAudioAndShutter != settings.muteAudioAndShutter ||
            settingsState.audioNoiseReduction != settings.audioNoiseReduction ||
            activeHighSpeedProfile?.id != highSpeedProfile?.id

        currentCameraInfo = cameraInfo
        currentMode = mode
        currentSubMode = subMode
        useFullRes = fullRes || (mode == CameraMode.MORE && subMode == MoreSubMode.HIGH_RES)
        isPhotoHdrEnabled = photoHdr
        activeFilter = filter
        flashMode = flash
        zoomRatio = zoom
        proState = pro
        settingsState = settings
        activeHighSpeedProfile = highSpeedProfile
        displayRotation = rotation

        if (surfaceTexture == null) return

        if (needsReopen) {
            closeCamera()
            openCameraInternal()
        } else if (cameraDevice == null) {
            if (!isOpeningCamera || openingCameraId != cameraInfo.cameraId) {
                openCameraInternal()
            }
        } else if (needsNewSession || captureSession == null) {
            closeSessionAndReaders()
            createCaptureSession(cameraGeneration)
        } else {
            updateRepeatingPreviewParams()
        }
    }

    fun updateLiveControls(
        photoHdr: Boolean,
        filter: CameraFilter,
        flash: FlashMode,
        zoom: Float,
        pro: ProControlsState,
        settings: CameraSettingsState,
        rotation: Int
    ) {
        isPhotoHdrEnabled = photoHdr
        activeFilter = filter
        flashMode = flash
        zoomRatio = zoom
        proState = pro
        settingsState = settings
        displayRotation = rotation
        updateRepeatingPreviewParams()
    }

    fun updateFullViewportRatio(ratio: Float) {
        if (ratio in 1.1f..2.6f) {
            fullViewportRatio = ratio
        }
    }

    private fun releaseOpenLockIfPending(flag: AtomicBoolean) {
        if (flag.compareAndSet(true, false)) {
            openCloseLock.release()
        }
    }

    @SuppressLint("MissingPermission")
    private fun openCameraInternal() {
        val info = currentCameraInfo ?: return
        if (surfaceTexture == null) return
        if (isOpeningCamera && openingCameraId == info.cameraId) return

        startBackgroundThread()
        val handler = backgroundHandler ?: return

        var acquired = false
        val callbackHoldsLock = AtomicBoolean(false)
        try {
            acquired = openCloseLock.tryAcquire(2000, TimeUnit.MILLISECONDS)
            if (!acquired) {
                callbacks.onError("Camera lock timeout during open")
                return
            }
            if (surfaceTexture == null) {
                return
            }
            if (cameraDevice != null && currentCameraInfo?.cameraId == info.cameraId) {
                return
            }

            val myGen = ++cameraGeneration
            isOpeningCamera = true
            openingCameraId = info.cameraId
            currentCharacteristics = cameraManager.getCameraCharacteristics(info.cameraId)
            callbackHoldsLock.set(true)
            acquired = false // ownership transferred to StateCallback

            cameraManager.openCamera(
                info.cameraId,
                object : CameraDevice.StateCallback() {
                    override fun onOpened(device: CameraDevice) {
                        isOpeningCamera = false
                        openingCameraId = null
                        try {
                            if (myGen != cameraGeneration || surfaceTexture == null || backgroundHandler == null) {
                                try {
                                    device.close()
                                } catch (_: Exception) {
                                }
                                return
                            }
                            cameraDevice = device
                            createCaptureSession(myGen)
                        } finally {
                            releaseOpenLockIfPending(callbackHoldsLock)
                        }
                    }

                    override fun onDisconnected(device: CameraDevice) {
                        isOpeningCamera = false
                        openingCameraId = null
                        if (cameraDevice === device) {
                            cameraDevice = null
                        }
                        try {
                            device.close()
                        } catch (_: Exception) {
                        }
                        releaseOpenLockIfPending(callbackHoldsLock)
                    }

                    override fun onError(device: CameraDevice, error: Int) {
                        isOpeningCamera = false
                        openingCameraId = null
                        if (cameraDevice === device) {
                            cameraDevice = null
                        }
                        try {
                            device.close()
                        } catch (_: Exception) {
                        }
                        releaseOpenLockIfPending(callbackHoldsLock)
                        callbacks.onError("Camera2 device error ($error)")
                    }

                    override fun onClosed(device: CameraDevice) {
                        if (cameraDevice === device) {
                            cameraDevice = null
                        }
                        releaseOpenLockIfPending(callbackHoldsLock)
                    }
                },
                handler
            )
        } catch (_: SecurityException) {
            isOpeningCamera = false
            openingCameraId = null
            releaseOpenLockIfPending(callbackHoldsLock)
            callbacks.onError("Camera permission missing")
        } catch (e: CameraAccessException) {
            isOpeningCamera = false
            openingCameraId = null
            releaseOpenLockIfPending(callbackHoldsLock)
            callbacks.onError("Unable to access camera ${info.cameraId}: ${e.reason}")
        } catch (e: Exception) {
            isOpeningCamera = false
            openingCameraId = null
            releaseOpenLockIfPending(callbackHoldsLock)
            callbacks.onError("Failed to open camera: ${e.message}")
        } finally {
            if (acquired) {
                openCloseLock.release()
            }
        }
    }

    fun closeCamera() {
        cameraGeneration++
        isOpeningCamera = false
        openingCameraId = null
        var acquired = false
        try {
            acquired = openCloseLock.tryAcquire(2500, TimeUnit.MILLISECONDS)
            stopLongExposureEarlyRequested = true
            isLongExposureActive = false
            longExposureJob?.cancel()
            longExposureJob = null
            pendingLongExpDeferred?.complete(null)
            pendingLongExpDeferred = null
            callbacks.onLongExposureProgress(0, 0)
            if (isRecordingVideo) {
                stopVideoRecordingInternal(discard = true)
            }
            VideoRecordingStateGuard.setRecordingActive(false)
            closeSessionAndReaders()
            hwVideoRecorder.releaseAll()
            rawVideoRecorder.release()
            activePersistentVideoSurface = null
            activeVideoEncoderConfig = null
            isRawVideoSession = false
            activeRawVideoSize = null
            try {
                cameraDevice?.close()
            } catch (_: Exception) {
            }
            cameraDevice = null
        } catch (_: InterruptedException) {
        } finally {
            if (acquired) {
                openCloseLock.release()
            }
        }
    }

    private fun closeSessionAndReaders() {
        try {
            captureSession?.stopRepeating()
        } catch (_: Exception) {
        }
        try {
            captureSession?.close()
        } catch (_: Exception) {
        }
        captureSession = null
        previewBuilder = null
        previewSurface?.release()
        previewSurface = null
        activePersistentVideoSurface = null
        jpegReader?.close()
        jpegReader = null
        rawReader?.close()
        rawReader = null
        rawVideoReader?.close()
        rawVideoReader = null
        lumaReader?.close()
        lumaReader = null
        isRawVideoSession = false
        if (!isRecordingVideo) {
            try {
                mediaRecorder?.reset()
                mediaRecorder?.release()
            } catch (_: Exception) {
            }
            mediaRecorder = null
            activeVideoTarget?.let { storage.discardVideoOutput(it) }
            activeVideoTarget = null
        }
        clearPendingRawBuffers()
    }

    private fun isVideoCategory(): Boolean {
        return currentMode == CameraMode.VIDEO ||
            (currentMode == CameraMode.PRO && proState.isVideoMode) ||
            (currentMode == CameraMode.MORE &&
                (currentSubMode == MoreSubMode.SLOW_MO ||
                    currentSubMode == MoreSubMode.TIME_LAPSE ||
                    currentSubMode == MoreSubMode.MULTI_VIDEO))
    }

    private fun effectivePhotoFormat(): PhotoFormatOption {
        if (currentMode == CameraMode.PRO) {
            return when (proState.format) {
                ProFormatOption.JPG -> PhotoFormatOption.JPEG_STANDARD
                ProFormatOption.JPG_MAX -> PhotoFormatOption.JPEG_MAX
                ProFormatOption.PNG -> PhotoFormatOption.PNG_LOSSLESS
                ProFormatOption.WEBP -> PhotoFormatOption.WEBP_HIGH
                ProFormatOption.HEIC -> PhotoFormatOption.HEIC_HIGH_EFFICIENCY
                ProFormatOption.RAW -> PhotoFormatOption.RAW_DNG
                ProFormatOption.RAW_JPG -> PhotoFormatOption.RAW_PLUS_JPEG
            }
        }
        return settingsState.photoFormat
    }

    private fun effectiveLogProfile(): CameraLogProfile {
        if (currentMode == CameraMode.PRO && proState.logProfile != CameraLogProfile.NONE) {
            return proState.logProfile
        }
        if (settingsState.logProfile != CameraLogProfile.NONE) {
            return settingsState.logProfile
        }
        if (isVideoCategory() && settingsState.videoFormat == VideoFormatOption.LOG_CINE_10BIT) {
            return CameraLogProfile.HONOR_MAGIC_LOG
        }
        return CameraLogProfile.NONE
    }

    private fun createCaptureSession(expectedGeneration: Long = cameraGeneration) {
        if (expectedGeneration != cameraGeneration) return
        val device = cameraDevice ?: return
        val info = currentCameraInfo ?: return
        val texture = surfaceTexture ?: return
        val handler = backgroundHandler ?: return

        val isSlowMo = currentMode == CameraMode.MORE &&
            currentSubMode == MoreSubMode.SLOW_MO &&
            info.supportsConstrainedHighSpeed &&
            activeHighSpeedProfile != null
        val isVideo = isVideoCategory()

        if (isSlowMo) {
            val previewSize = chooseSynchronizedVideoPreviewSize(
                info = info,
                targetVideoSize = activeHighSpeedProfile!!.size,
                targetFps = activeHighSpeedProfile!!.targetFps
            )
            texture.setDefaultBufferSize(previewSize.width, previewSize.height)
            val pSurface = Surface(texture)
            previewSurface = pSurface
            callbacks.onPreviewSizeChosen(
                previewSize,
                info.sensorOrientationDeg,
                info.facing == LensFacing.FRONT
            )
            createHighSpeedPreviewSession(device, pSurface, activeHighSpeedProfile!!, handler, expectedGeneration)
            return
        }

        isSlowMoSession = false
        val isTimeLapse = currentMode == CameraMode.MORE && currentSubMode == MoreSubMode.TIME_LAPSE
        val isSlowMoFallback = currentMode == CameraMode.MORE && currentSubMode == MoreSubMode.SLOW_MO
        val isRawVideoMode = isVideo && settingsState.videoFormat.isRawVideo
        val canRunTrueRawSensor = isRawVideoMode && info.supportsRawVideo && info.rawVideoSize != null

        // Step 1: Resolve VideoCapture config FIRST so Preview is 100% synchronized to exact size, aspect, & FPS!
        var dynamicProfile: Long? = null
        val synchronizedVideoSize: Size
        val synchronizedVideoFps: Int

        if (isVideo && canRunTrueRawSensor) {
            val rawSz = info.rawVideoSize!!
            val rawTargetFps = minOf(settingsState.videoFps.fps, info.maxRawVideoFps).coerceIn(5, 30)
            isRawVideoSession = true
            activeRawVideoSize = rawSz
            activeRawVideoTargetFps = rawTargetFps
            activePersistentVideoSurface = null
            activeVideoEncoderConfig = null
            dynamicProfile = null // Camera2 RAW_SENSOR requires STANDARD dynamic range profile
            synchronizedVideoSize = rawSz
            synchronizedVideoFps = rawTargetFps

            callbacks.onVideoTelemetryUpdated(
                VideoCaptureTelemetry(
                    requestedFps = rawTargetFps,
                    measuredFps = 0f,
                    encoderName = "CinemaDNG 16-bit Bayer",
                    thermalStatusLabel = VideoEncoderAdvisor.currentThermalStatusLabel(context),
                    isHardwareAccelerated = true,
                    activeWidth = rawSz.width,
                    activeHeight = rawSz.height,
                    activeResolutionLabel = "${rawSz.width}×${rawSz.height}",
                    activeFormatLabel = "RAW .DNG",
                    isRawVideo = true
                )
            )
        } else if (isVideo) {
            isRawVideoSession = false
            activeRawVideoSize = null
            dynamicProfile = resolveDynamicRangeProfile(info, isVideo = true)
            val resolvedCfg = VideoEncoderAdvisor.resolveVideoConfig(
                info = info,
                desiredWidth = settingsState.videoResolution.width,
                desiredHeight = settingsState.videoResolution.height,
                desiredFps = if (isSlowMoFallback) 60 else settingsState.videoFps.fps,
                desiredFormat = settingsState.videoFormat,
                desiredBitrate = settingsState.videoBitrate,
                autoFps = settingsState.autoFps && !isSlowMoFallback,
                hasActiveTenBitDynamicProfile = dynamicProfile != null,
                isEfficientHevcToggle = settingsState.efficientVideoFormat
            )
            val hasAudioPerm = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED
            val prewarmRes = hwVideoRecorder.prewarmEncoder(
                config = resolvedCfg,
                enableAudio = !settingsState.muteAudioAndShutter && !isTimeLapse,
                hasAudioPermission = hasAudioPerm,
                noiseReductionAudio = settingsState.audioNoiseReduction,
                isTimeLapseMode = isTimeLapse,
                supportedAeFpsRanges = info.supportedAeFpsRanges,
                autoFps = settingsState.autoFps && !isSlowMoFallback
            )
            val effectiveCfg = hwVideoRecorder.currentPreparedConfig() ?: resolvedCfg
            activeVideoEncoderConfig = effectiveCfg
            val persistentSurface = prewarmRes.getOrNull()
            activePersistentVideoSurface = if (persistentSurface != null && persistentSurface.isValid) {
                persistentSurface
            } else {
                null
            }
            synchronizedVideoSize = effectiveCfg.size
            synchronizedVideoFps = effectiveCfg.targetFps

            val downgradeMsg = if (isRawVideoMode) {
                "This lens does not support 16-bit RAW_SENSOR — switch to Rear Main lens for CinemaDNG RAW"
            } else {
                effectiveCfg.downgradeNote
            }
            if (downgradeMsg != null) {
                callbacks.onError(downgradeMsg)
            }
            callbacks.onVideoTelemetryUpdated(
                VideoCaptureTelemetry(
                    requestedFps = effectiveCfg.targetFps,
                    measuredFps = 0f,
                    encoderName = effectiveCfg.codecName ?: "HW MediaCodec",
                    thermalStatusLabel = VideoEncoderAdvisor.currentThermalStatusLabel(context),
                    isHardwareAccelerated = effectiveCfg.isHardwareAccelerated,
                    activeWidth = effectiveCfg.size.width,
                    activeHeight = effectiveCfg.size.height,
                    activeResolutionLabel = effectiveCfg.resolutionShortLabel,
                    activeFormatLabel = settingsState.videoFormat.shortLabel,
                    isRawVideo = false,
                    downgradeReason = downgradeMsg
                )
            )
        } else {
            isRawVideoSession = false
            activeRawVideoSize = null
            activePersistentVideoSurface = null
            activeVideoEncoderConfig = null
            synchronizedVideoSize = choosePhotoOutputSize(info)
            synchronizedVideoFps = 30
        }

        // Step 2: Configure Preview Surface synchronized with resolved VideoCapture / Photo target
        val previewSize = if (isVideo) {
            chooseSynchronizedVideoPreviewSize(info, synchronizedVideoSize, synchronizedVideoFps)
        } else {
            chooseOptimalPreviewSize(info, isVideo = false)
        }
        texture.setDefaultBufferSize(previewSize.width, previewSize.height)
        val pSurface = Surface(texture)
        previewSurface = pSurface
        callbacks.onPreviewSizeChosen(
            previewSize,
            info.sensorOrientationDeg,
            info.facing == LensFacing.FRONT
        )

        val outputs = mutableListOf<Surface>(pSurface)
        val effectiveFmt = effectivePhotoFormat()

        if (!isVideo) {
            val photoSize = synchronizedVideoSize
            val useNativeHeic = effectiveFmt == PhotoFormatOption.HEIC_HIGH_EFFICIENCY &&
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
                info.supportsHeicPhoto
            isStillReaderHeic = useNativeHeic
            val stillFormat = if (useNativeHeic) ImageFormat.HEIC else ImageFormat.JPEG

            val jReader = ImageReader.newInstance(
                photoSize.width,
                photoSize.height,
                stillFormat,
                6
            ).apply {
                setOnImageAvailableListener({ reader ->
                    val image = reader.acquireNextImage() ?: return@setOnImageAvailableListener
                    handleJpegImage(image)
                }, handler)
            }
            jpegReader = jReader
            outputs.add(jReader.surface)

            val wantsRaw = effectiveFmt.needsRaw && info.supportsRawDng
            if (wantsRaw) {
                val rawSize = info.supportedRawSizes.firstOrNull()
                if (rawSize != null) {
                    val rReader = ImageReader.newInstance(
                        rawSize.width,
                        rawSize.height,
                        ImageFormat.RAW_SENSOR,
                        2
                    ).apply {
                        setOnImageAvailableListener({ reader ->
                            val image = reader.acquireNextImage() ?: return@setOnImageAvailableListener
                            handleRawImage(image)
                        }, handler)
                    }
                    rawReader = rReader
                    outputs.add(rReader.surface)
                }
            }

            val yuvReader = ImageReader.newInstance(320, 240, ImageFormat.YUV_420_888, 2).apply {
                setOnImageAvailableListener({ reader ->
                    val image = reader.acquireLatestImage() ?: return@setOnImageAvailableListener
                    val now = System.currentTimeMillis()
                    if (now - lastHistogramTimestampMs >= 110L) {
                        lastHistogramTimestampMs = now
                        val bins = ImageProcessingPipeline.computeLumaHistogram(image)
                        callbacks.onHistogramUpdated(bins)
                    }
                    image.close()
                }, handler)
            }
            lumaReader = yuvReader
            outputs.add(yuvReader.surface)
        } else if (isRawVideoSession && activeRawVideoSize != null) {
            val rawSz = activeRawVideoSize!!
            val rawCbHandler = rawVideoHandler ?: handler
            val rReader = ImageReader.newInstance(
                rawSz.width,
                rawSz.height,
                ImageFormat.RAW_SENSOR,
                6
            ).apply {
                setOnImageAvailableListener({ reader ->
                    val image = reader.acquireNextImage() ?: return@setOnImageAvailableListener
                    rawVideoRecorder.onRawImageAvailable(image)
                }, rawCbHandler)
            }
            rawVideoReader = rReader
            outputs.add(rReader.surface)
        } else {
            activePersistentVideoSurface?.let { ps ->
                if (ps.isValid) outputs.add(ps)
            }
        }

        val sessionCallback = object : CameraCaptureSession.StateCallback() {
            override fun onConfigured(session: CameraCaptureSession) {
                if (expectedGeneration != cameraGeneration || cameraDevice !== device) {
                    try {
                        session.close()
                    } catch (_: Exception) {
                    }
                    return
                }
                captureSession = session
                try {
                    val req = previewBuilder?.build() ?: return
                    session.setRepeatingRequest(req, activeRepeatingCaptureCallback(), handler)
                } catch (_: IllegalStateException) {
                } catch (e: Exception) {
                    if (expectedGeneration == cameraGeneration) {
                        callbacks.onError("Preview start failed: ${e.message}")
                    }
                }
            }

            override fun onConfigureFailed(session: CameraCaptureSession) {
                // Retry once without persistent surface if HAL rejects 3-stream / persistent surface config
                if (isVideo && activePersistentVideoSurface != null) {
                    activePersistentVideoSurface = null
                    closeSessionAndReaders()
                    createCaptureSessionWithoutPersistentSurface(expectedGeneration)
                    return
                }
                if (expectedGeneration == cameraGeneration) {
                    callbacks.onError("Camera2 session configuration failed")
                }
            }
        }

        try {
            val template = when {
                isRawVideoSession -> CameraDevice.TEMPLATE_PREVIEW
                isVideo -> CameraDevice.TEMPLATE_RECORD
                else -> CameraDevice.TEMPLATE_PREVIEW
            }
            val builder = device.createCaptureRequest(template).apply {
                addTarget(pSurface)
                lumaReader?.surface?.let { addTarget(it) }
            }
            previewBuilder = builder
            applyCommonRequestSettings(builder, info, isVideo)

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val configs = outputs.map { surface ->
                    OutputConfiguration(surface).apply {
                        // Apply 10-bit HDR dynamic range ONLY to the hardware video encoder surface,
                        // keeping TextureView preview fast 8-bit SDR so GPU never stalls tone-mapping preview frames!
                        val isVideoEncoderSurface = surface === activePersistentVideoSurface
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                            dynamicProfile != null &&
                            isVideoEncoderSurface
                        ) {
                            setDynamicRangeProfile(dynamicProfile)
                        }
                    }
                }
                val executor = Executor { command -> handler.post(command) }
                device.createCaptureSession(
                    SessionConfiguration(
                        SessionConfiguration.SESSION_REGULAR,
                        configs,
                        executor,
                        sessionCallback
                    )
                )
            } else {
                @Suppress("DEPRECATION")
                device.createCaptureSession(outputs, sessionCallback, handler)
            }
        } catch (_: IllegalStateException) {
            closeSessionAndReaders()
        } catch (e: Exception) {
            closeSessionAndReaders()
            if (expectedGeneration == cameraGeneration) {
                callbacks.onError("Session error: ${e.message}")
            }
        }
    }

    private fun createCaptureSessionWithoutPersistentSurface(expectedGeneration: Long) {
        if (expectedGeneration != cameraGeneration) return
        val device = cameraDevice ?: return
        val info = currentCameraInfo ?: return
        val texture = surfaceTexture ?: return
        val handler = backgroundHandler ?: return
        val previewSize = chooseOptimalPreviewSize(info, true)
        texture.setDefaultBufferSize(previewSize.width, previewSize.height)
        val pSurface = Surface(texture)
        previewSurface = pSurface
        val dynamicProfile = resolveDynamicRangeProfile(info, true)
        try {
            val builder = device.createCaptureRequest(CameraDevice.TEMPLATE_RECORD).apply {
                addTarget(pSurface)
            }
            previewBuilder = builder
            applyCommonRequestSettings(builder, info, true)
            val cb = object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(session: CameraCaptureSession) {
                    captureSession = session
                    runCatching { session.setRepeatingRequest(builder.build(), activeRepeatingCaptureCallback(), handler) }
                }
                override fun onConfigureFailed(session: CameraCaptureSession) {
                    callbacks.onError("Camera2 video session configuration failed")
                }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val cfg = OutputConfiguration(pSurface).apply {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && dynamicProfile != null) {
                        setDynamicRangeProfile(dynamicProfile)
                    }
                }
                val executor = Executor { cmd -> handler.post(cmd) }
                device.createCaptureSession(
                    SessionConfiguration(SessionConfiguration.SESSION_REGULAR, listOf(cfg), executor, cb)
                )
            } else {
                @Suppress("DEPRECATION")
                device.createCaptureSession(listOf(pSurface), cb, handler)
            }
        } catch (_: Exception) {
        }
    }

    private fun resolveDynamicRangeProfile(info: CameraDeviceInfo, isVideo: Boolean): Long? {
        if (!isVideo || Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return null
        if (!info.supportsTenBitHdrVideo || info.supportedDynamicRangeProfiles.isEmpty()) return null
        val supported = info.supportedDynamicRangeProfiles
        return when (settingsState.videoFormat) {
            VideoFormatOption.RAW_DNG_VIDEO -> {
                // Use 10-bit HLG10 dynamic range when supported for wide-latitude RAW-grade video grading
                if (supported.contains(DynamicRangeProfiles.HLG10)) {
                    DynamicRangeProfiles.HLG10
                } else {
                    null
                }
            }
            VideoFormatOption.DOLBY_VISION_HDR -> {
                listOf(
                    DynamicRangeProfiles.DOLBY_VISION_10B_HDR_OEM,
                    DynamicRangeProfiles.DOLBY_VISION_10B_HDR_REF,
                    DynamicRangeProfiles.DOLBY_VISION_8B_HDR_OEM,
                    DynamicRangeProfiles.HLG10
                ).firstOrNull { supported.contains(it) }
            }
            VideoFormatOption.HDR10_PLUS -> {
                listOf(
                    DynamicRangeProfiles.HDR10_PLUS,
                    DynamicRangeProfiles.HDR10,
                    DynamicRangeProfiles.HLG10
                ).firstOrNull { supported.contains(it) }
            }
            VideoFormatOption.HDR10_STATIC -> {
                listOf(
                    DynamicRangeProfiles.HDR10,
                    DynamicRangeProfiles.HLG10
                ).firstOrNull { supported.contains(it) }
            }
            VideoFormatOption.HLG10_HDR,
            VideoFormatOption.LOG_CINE_10BIT,
            VideoFormatOption.AV1_HDR -> {
                if (supported.contains(DynamicRangeProfiles.HLG10)) DynamicRangeProfiles.HLG10 else null
            }
            VideoFormatOption.VP9_WEBM,
            VideoFormatOption.HEVC_STANDARD,
            VideoFormatOption.H264_HIGH,
            VideoFormatOption.H264_AVC -> null
        }
    }

    private fun createHighSpeedPreviewSession(
        device: CameraDevice,
        pSurface: Surface,
        hsProfile: HighSpeedProfileConfig,
        handler: Handler,
        expectedGeneration: Long = cameraGeneration
    ) {
        if (expectedGeneration != cameraGeneration || cameraDevice !== device) return
        isSlowMoSession = true
        val target = storage.createVideoOutputTarget(prefix = "OPTIC600_SLOMO")
        if (target == null) {
            callbacks.onError("Unable to prepare MediaStore file for slow motion")
            return
        }
        activeVideoTarget = target

        val recorder = createMediaRecorder(
            videoSize = hsProfile.size,
            fps = hsProfile.targetFps,
            target = target,
            includeAudio = false,
            isTimeLapse = false
        )
        mediaRecorder = recorder
        val recorderSurface = recorder.surface

        try {
            @Suppress("DEPRECATION")
            device.createConstrainedHighSpeedCaptureSession(
                listOf(pSurface, recorderSurface),
                object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(session: CameraCaptureSession) {
                        if (expectedGeneration != cameraGeneration || cameraDevice !== device) {
                            try {
                                session.close()
                            } catch (_: Exception) {
                            }
                            return
                        }
                        captureSession = session
                        val hsSession = session as? CameraConstrainedHighSpeedCaptureSession ?: return
                        try {
                            val builder = device.createCaptureRequest(CameraDevice.TEMPLATE_RECORD).apply {
                                addTarget(pSurface)
                                addTarget(recorderSurface)
                                set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, hsProfile.fpsRange)
                                set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                            }
                            previewBuilder = builder
                            val requests = hsSession.createHighSpeedRequestList(builder.build())
                            hsSession.setRepeatingBurst(requests, null, handler)
                        } catch (_: IllegalStateException) {
                        } catch (e: Exception) {
                            if (expectedGeneration == cameraGeneration) {
                                callbacks.onError("High-speed preview failed: ${e.message}")
                            }
                        }
                    }

                    override fun onConfigureFailed(session: CameraCaptureSession) {
                        if (expectedGeneration == cameraGeneration) {
                            callbacks.onError("Constrained high-speed session failed")
                        }
                    }
                },
                handler
            )
        } catch (_: IllegalStateException) {
        } catch (e: Exception) {
            if (expectedGeneration == cameraGeneration) {
                callbacks.onError("Slow-motion init error: ${e.message}")
            }
        }
    }

    private fun activeRepeatingCaptureCallback(): CameraCaptureSession.CaptureCallback? {
        return when {
            isRecordingVideo && isRawVideoSession -> rawVideoCaptureCallback
            isRecordingVideo -> videoFrameTelemetryCallback
            settingsState.faceDetectionEnabled && currentCameraInfo?.supportsFaceDetection == true ->
                previewFaceDetectCallback
            else -> null
        }
    }

    private fun updateRepeatingPreviewParams() {
        val session = captureSession ?: return
        val builder = previewBuilder ?: return
        val info = currentCameraInfo ?: return
        val handler = backgroundHandler ?: return

        val isVideo = isVideoCategory()
        applyCommonRequestSettings(builder, info, isVideo)

        try {
            if (isSlowMoSession && session is CameraConstrainedHighSpeedCaptureSession) {
                val requests = session.createHighSpeedRequestList(builder.build())
                session.setRepeatingBurst(requests, null, handler)
            } else {
                session.setRepeatingRequest(builder.build(), activeRepeatingCaptureCallback(), handler)
            }
        } catch (_: Exception) {
        }
    }

    private fun resolveTargetVideoFpsRange(info: CameraDeviceInfo): Range<Int> {
        if (isRawVideoSession) {
            return VideoEncoderAdvisor.selectAeTargetFpsRange(
                supportedRanges = info.supportedAeFpsRanges,
                desiredFps = activeRawVideoTargetFps.coerceIn(5, 30),
                autoFps = settingsState.autoFps
            )
        }
        activeVideoEncoderConfig?.let { return it.fpsRange }
        val isSlowMoFallback = currentMode == CameraMode.MORE && currentSubMode == MoreSubMode.SLOW_MO
        val desiredFps = if (isSlowMoFallback) 60 else settingsState.videoFps.fps
        return VideoEncoderAdvisor.selectAeTargetFpsRange(
            supportedRanges = info.supportedAeFpsRanges,
            desiredFps = desiredFps,
            autoFps = settingsState.autoFps && !isSlowMoFallback
        )
    }

    private fun applyCommonRequestSettings(
        builder: CaptureRequest.Builder,
        info: CameraDeviceInfo,
        isVideo: Boolean
    ) {
        // Optical Image Stabilization (real hardware OIS when supported & enabled)
        val canUseOis = settingsState.oisEnabled && info.hasOisHardwareReported
        builder.set(
            CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE,
            if (canUseOis) {
                CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON
            } else {
                CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_OFF
            }
        )

        // HAL CONTROL_VIDEO_STABILIZATION_MODE_ON frequently caps sensors at 30fps and is incompatible with RAW_SENSOR.
        // At 60fps: use API 33+ PREVIEW_STABILIZATION if reported, otherwise keep zero-latency Gyro EIS so 60fps never throttles!
        val effectiveTargetFps = activeVideoEncoderConfig?.targetFps ?: settingsState.videoFps.fps
        val stabMode = if (isVideo && !isRawVideoSession && settingsState.eisEnabled) {
            val previewStabMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_PREVIEW_STABILIZATION
            } else {
                -1
            }
            when {
                previewStabMode != -1 && info.availableVideoStabilizationModes.contains(previewStabMode) ->
                    previewStabMode
                effectiveTargetFps < 60 &&
                    info.availableVideoStabilizationModes.contains(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON) ->
                    CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON
                else -> CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF
            }
        } else {
            CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF
        }
        builder.set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, stabMode)

        if (isVideo && isRawVideoSession) {
            // True unprocessed Bayer RAW: disable destructive ISP sharpening & spatial denoising
            builder.set(CaptureRequest.EDGE_MODE, CaptureRequest.EDGE_MODE_OFF)
            builder.set(CaptureRequest.NOISE_REDUCTION_MODE, CaptureRequest.NOISE_REDUCTION_MODE_OFF)
        } else {
            builder.set(
                CaptureRequest.EDGE_MODE,
                if (!isVideo && settingsState.smartCapture) {
                    CaptureRequest.EDGE_MODE_HIGH_QUALITY
                } else {
                    CaptureRequest.EDGE_MODE_FAST
                }
            )
            builder.set(
                CaptureRequest.NOISE_REDUCTION_MODE,
                if (!isVideo && settingsState.smartCapture) {
                    CaptureRequest.NOISE_REDUCTION_MODE_HIGH_QUALITY
                } else {
                    CaptureRequest.NOISE_REDUCTION_MODE_FAST
                }
            )
        }

        val activeLog = effectiveLogProfile()
        // For true Camera2 RAW_SENSOR sessions, sensor output is always pure linear unprocessed Bayer RAW
        // regardless of tonemap; keep viewfinder preview bright via TONEMAP_MODE_FAST unless an explicit Log curve is active.
        val effectiveRawFlatLog = if (isVideo && isRawVideoSession && activeLog == CameraLogProfile.NONE) {
            CameraLogProfile.NONE
        } else {
            activeLog
        }
        if (effectiveRawFlatLog != CameraLogProfile.NONE) {
            val modes = currentCharacteristics?.get(CameraCharacteristics.TONEMAP_AVAILABLE_TONE_MAP_MODES)
            if (modes?.contains(CaptureRequest.TONEMAP_MODE_CONTRAST_CURVE) == true) {
                builder.set(CaptureRequest.TONEMAP_MODE, CaptureRequest.TONEMAP_MODE_CONTRAST_CURVE)
                builder.set(
                    CaptureRequest.TONEMAP_CURVE,
                    CameraLogEngine.buildCamera2TonemapCurve(effectiveRawFlatLog, info.tonemapMaxCurvePoints)
                )
            }
        } else {
            val modes = currentCharacteristics?.get(CameraCharacteristics.TONEMAP_AVAILABLE_TONE_MAP_MODES)
            if (modes?.contains(CaptureRequest.TONEMAP_MODE_FAST) == true) {
                builder.set(CaptureRequest.TONEMAP_MODE, CaptureRequest.TONEMAP_MODE_FAST)
            }
        }

        if (isVideo && !isSlowMoSession) {
            builder.set(
                CaptureRequest.CONTROL_CAPTURE_INTENT,
                if (isRawVideoSession) {
                    CaptureRequest.CONTROL_CAPTURE_INTENT_PREVIEW
                } else {
                    CaptureRequest.CONTROL_CAPTURE_INTENT_VIDEO_RECORD
                }
            )
            builder.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, resolveTargetVideoFpsRange(info))
            builder.set(CaptureRequest.CONTROL_AWB_LOCK, settingsState.lockWhiteBalance)
        } else {
            builder.set(CaptureRequest.CONTROL_AWB_LOCK, false)
        }

        // Metering Mode (Matrix / Center / Spot)
        if (currentMode == CameraMode.PRO) {
            when (proState.meteringMode) {
                MeteringMode.MATRIX -> builder.set(CaptureRequest.CONTROL_AE_REGIONS, null)
                MeteringMode.CENTER, MeteringMode.SPOT -> {
                    val activeArray = currentCharacteristics?.get(
                        CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE
                    )
                    if (activeArray != null) {
                        val frac = if (proState.meteringMode == MeteringMode.SPOT) 0.10f else 0.28f
                        val hw = (activeArray.width() * frac).toInt()
                        val hh = (activeArray.height() * frac).toInt()
                        val cx = activeArray.centerX()
                        val cy = activeArray.centerY()
                        builder.set(
                            CaptureRequest.CONTROL_AE_REGIONS,
                            arrayOf(
                                MeteringRectangle(
                                    Rect(cx - hw, cy - hh, cx + hw, cy + hh),
                                    MeteringRectangle.METERING_WEIGHT_MAX
                                )
                            )
                        )
                    }
                }
            }
        }

        val useManualAe = currentMode == CameraMode.PRO &&
            info.supportsManualSensor &&
            (!proState.isAutoIso || !proState.isAutoShutter)

        val useSceneMode = currentMode == CameraMode.PRO &&
            !useManualAe &&
            proState.sceneMode != CameraSceneMode.AUTO &&
            info.availableSceneModes.contains(proState.sceneMode.camera2SceneMode)

        if (useManualAe) {
            builder.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
            builder.set(CaptureRequest.CONTROL_SCENE_MODE, CaptureRequest.CONTROL_SCENE_MODE_DISABLED)
            builder.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
            val isoRange = info.isoRange
            val targetIso = if (isoRange != null) {
                proState.iso.coerceIn(isoRange.lower, isoRange.upper)
            } else {
                proState.iso
            }
            val expRange = info.exposureTimeRangeNs
            val targetExp = if (expRange != null) {
                proState.shutterTimeNs.coerceIn(expRange.lower, expRange.upper)
            } else {
                proState.shutterTimeNs
            }
            builder.set(CaptureRequest.SENSOR_SENSITIVITY, targetIso)
            builder.set(CaptureRequest.SENSOR_EXPOSURE_TIME, targetExp)
        } else {
            if (useSceneMode) {
                builder.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_USE_SCENE_MODE)
                builder.set(CaptureRequest.CONTROL_SCENE_MODE, proState.sceneMode.camera2SceneMode)
            } else {
                builder.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                builder.set(CaptureRequest.CONTROL_SCENE_MODE, CaptureRequest.CONTROL_SCENE_MODE_DISABLED)
            }
            val aeMode = when {
                !info.hasFlash || flashMode == FlashMode.OFF || flashMode == FlashMode.TORCH ->
                    CaptureRequest.CONTROL_AE_MODE_ON
                flashMode == FlashMode.AUTO -> CaptureRequest.CONTROL_AE_MODE_ON_AUTO_FLASH
                flashMode == FlashMode.ON -> CaptureRequest.CONTROL_AE_MODE_ON_ALWAYS_FLASH
                flashMode == FlashMode.RED_EYE -> {
                    if (info.availableAeModes.contains(CaptureRequest.CONTROL_AE_MODE_ON_AUTO_FLASH_REDEYE)) {
                        CaptureRequest.CONTROL_AE_MODE_ON_AUTO_FLASH_REDEYE
                    } else {
                        CaptureRequest.CONTROL_AE_MODE_ON_AUTO_FLASH
                    }
                }
                else -> CaptureRequest.CONTROL_AE_MODE_ON
            }
            builder.set(CaptureRequest.CONTROL_AE_MODE, aeMode)
            val evClamped = proState.exposureCompSteps.coerceIn(
                info.exposureCompRange.lower,
                info.exposureCompRange.upper
            )
            builder.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, evClamped)
        }

        if (info.hasFlash && flashMode == FlashMode.TORCH) {
            builder.set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_TORCH)
        } else {
            builder.set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_OFF)
        }

        // Focus (all 8 Camera2 focus modes)
        val isSuperMacro = currentMode == CameraMode.MORE && currentSubMode == MoreSubMode.SUPER_MACRO
        if (currentMode == CameraMode.PRO) {
            val fMode = if (!proState.isAutoFocus && proState.focusMode == FocusModeOption.CONTINUOUS_PICTURE) {
                FocusModeOption.MANUAL
            } else {
                proState.focusMode
            }
            when (fMode) {
                FocusModeOption.MANUAL -> {
                    if (info.minFocusDistance > 0f) {
                        builder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
                        builder.set(
                            CaptureRequest.LENS_FOCUS_DISTANCE,
                            proState.focusDistance.coerceIn(0f, info.minFocusDistance)
                        )
                    } else {
                        builder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_AUTO)
                    }
                }
                FocusModeOption.INFINITY -> {
                    builder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
                    if (info.minFocusDistance > 0f) {
                        builder.set(CaptureRequest.LENS_FOCUS_DISTANCE, 0f)
                    }
                }
                FocusModeOption.LOCKED -> {
                    builder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
                    if (info.minFocusDistance > 0f) {
                        builder.set(
                            CaptureRequest.LENS_FOCUS_DISTANCE,
                            proState.focusDistance.coerceIn(0f, info.minFocusDistance)
                        )
                    }
                }
                else -> {
                    val requestedAf = fMode.camera2AfMode
                    val fallbackAf = if (isVideo) {
                        CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO
                    } else {
                        CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE
                    }
                    val resolvedAf = if (info.availableAfModes.isEmpty() || info.availableAfModes.contains(requestedAf)) {
                        requestedAf
                    } else {
                        fallbackAf
                    }
                    builder.set(CaptureRequest.CONTROL_AF_MODE, resolvedAf)
                }
            }
        } else if (isSuperMacro) {
            val macroAf = if (info.availableAfModes.isEmpty() ||
                info.availableAfModes.contains(CaptureRequest.CONTROL_AF_MODE_MACRO)
            ) {
                CaptureRequest.CONTROL_AF_MODE_MACRO
            } else {
                CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE
            }
            builder.set(CaptureRequest.CONTROL_AF_MODE, macroAf)
        } else {
            val afMode = if (isVideo) {
                CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO
            } else {
                CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE
            }
            builder.set(CaptureRequest.CONTROL_AF_MODE, afMode)
        }

        // White Balance (all 9 presets + 1000K-15000K manual Kelvin)
        val useManualKelvin = currentMode == CameraMode.PRO &&
            (proState.wbPreset == WhiteBalancePreset.MANUAL || !proState.isAutoWb) &&
            info.supportsManualPostProcessing
        if (useManualKelvin) {
            builder.set(CaptureRequest.CONTROL_AWB_MODE, CaptureRequest.CONTROL_AWB_MODE_OFF)
            builder.set(
                CaptureRequest.COLOR_CORRECTION_MODE,
                CaptureRequest.COLOR_CORRECTION_MODE_TRANSFORM_MATRIX
            )
            builder.set(
                CaptureRequest.COLOR_CORRECTION_GAINS,
                ImageProcessingPipeline.kelvinToRggbGains(proState.whiteBalanceKelvin)
            )
        } else if (currentMode == CameraMode.PRO && proState.wbPreset != WhiteBalancePreset.AUTO) {
            val requestedAwb = proState.wbPreset.camera2AwbMode
            val resolvedAwb = if (info.availableAwbModes.isEmpty() || info.availableAwbModes.contains(requestedAwb)) {
                requestedAwb
            } else {
                CaptureRequest.CONTROL_AWB_MODE_AUTO
            }
            builder.set(CaptureRequest.COLOR_CORRECTION_MODE, CaptureRequest.COLOR_CORRECTION_MODE_FAST)
            builder.set(CaptureRequest.CONTROL_AWB_MODE, resolvedAwb)
        } else {
            builder.set(CaptureRequest.COLOR_CORRECTION_MODE, CaptureRequest.COLOR_CORRECTION_MODE_FAST)
            builder.set(CaptureRequest.CONTROL_AWB_MODE, CaptureRequest.CONTROL_AWB_MODE_AUTO)
        }

        // Hardware Face Detection (active in live preview; paused during video recording for zero frame drops)
        val wantFaces = settingsState.faceDetectionEnabled &&
            info.supportsFaceDetection &&
            !isRecordingVideo &&
            !isSlowMoSession
        val faceDetectMode = when {
            !wantFaces -> CaptureRequest.STATISTICS_FACE_DETECT_MODE_OFF
            info.availableFaceDetectModes.contains(CaptureRequest.STATISTICS_FACE_DETECT_MODE_SIMPLE) ->
                CaptureRequest.STATISTICS_FACE_DETECT_MODE_SIMPLE
            info.availableFaceDetectModes.contains(CaptureRequest.STATISTICS_FACE_DETECT_MODE_FULL) ->
                CaptureRequest.STATISTICS_FACE_DETECT_MODE_FULL
            else -> CaptureRequest.STATISTICS_FACE_DETECT_MODE_OFF
        }
        builder.set(CaptureRequest.STATISTICS_FACE_DETECT_MODE, faceDetectMode)

        val effectiveZoom = if (isSuperMacro) maxOf(zoomRatio, 2.0f) else zoomRatio
        applyZoomToBuilder(builder, info, effectiveZoom)
    }

    private fun computeHardwareAndResidualZoom(info: CameraDeviceInfo, requestedZoom: Float): Pair<Float, Float> {
        val maxUserZoom = if (info.facing == LensFacing.REAR) 30.0f else maxOf(8.0f, info.zoomRatioRange.endInclusive)
        val minUserZoom = if (info.facing == LensFacing.REAR) 0.7f else 1.0f
        val userZoom = requestedZoom.coerceIn(minUserZoom, maxUserZoom)
        val hwZoom = userZoom.coerceIn(info.zoomRatioRange.start, info.zoomRatioRange.endInclusive)
        val residual = if (userZoom > hwZoom) (userZoom / hwZoom).coerceIn(1.0f, 30.0f) else 1.0f
        return hwZoom to residual
    }

    private fun applyZoomToBuilder(
        builder: CaptureRequest.Builder,
        info: CameraDeviceInfo,
        zoom: Float
    ) {
        val (clamped, _) = computeHardwareAndResidualZoom(info, zoom)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            builder.set(CaptureRequest.CONTROL_ZOOM_RATIO, clamped)
        } else {
            val activeArray = currentCharacteristics?.get(
                CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE
            ) ?: return
            val cropW = (activeArray.width() / clamped).toInt().coerceAtLeast(1)
            val cropH = (activeArray.height() / clamped).toInt().coerceAtLeast(1)
            val left = (activeArray.width() - cropW) / 2
            val top = (activeArray.height() - cropH) / 2
            builder.set(
                CaptureRequest.SCALER_CROP_REGION,
                Rect(left, top, left + cropW, top + cropH)
            )
        }
    }

    fun triggerTapToFocus(normX: Float, normY: Float) {
        val session = captureSession ?: return
        val builder = previewBuilder ?: return
        val info = currentCameraInfo ?: return
        val handler = backgroundHandler ?: return
        val activeArray = currentCharacteristics?.get(
            CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE
        ) ?: return

        val x = (normX.coerceIn(0f, 1f) * activeArray.width()).toInt()
        val y = (normY.coerceIn(0f, 1f) * activeArray.height()).toInt()
        val halfSize = (minOf(activeArray.width(), activeArray.height()) * 0.08f).toInt()
        val rect = Rect(
            (x - halfSize).coerceAtLeast(0),
            (y - halfSize).coerceAtLeast(0),
            (x + halfSize).coerceAtMost(activeArray.width()),
            (y + halfSize).coerceAtMost(activeArray.height())
        )
        val metering = arrayOf(MeteringRectangle(rect, MeteringRectangle.METERING_WEIGHT_MAX))

        try {
            builder.set(CaptureRequest.CONTROL_AF_REGIONS, metering)
            builder.set(CaptureRequest.CONTROL_AE_REGIONS, metering)
            builder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_AUTO)
            builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_START)
            session.capture(builder.build(), null, handler)
            builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_IDLE)
            applyCommonRequestSettings(builder, info, isVideoCategory())
            session.setRepeatingRequest(builder.build(), activeRepeatingCaptureCallback(), handler)
        } catch (_: Exception) {
        }
    }

    fun captureStillOrMode(autoLevelRollDeg: Float = 0f) {
        captureRollDegSnapshot = autoLevelRollDeg
        if (isVideoCategory()) {
            toggleVideoRecording()
            return
        }
        if (isLongExposureActive) {
            stopLongExposureEarlyRequested = true
            return
        }
        val manualLongShutter = currentMode == CameraMode.PRO &&
            !proState.isAutoShutter &&
            proState.shutterTimeNs >= 800_000_000L
        when {
            manualLongShutter -> startLongExposureCapture(proState.shutterTimeNs)
            currentMode == CameraMode.NIGHT -> captureMultiFrameMerge(MediaKind.NIGHT, "Merging Night frames...")
            currentMode == CameraMode.PHOTO && isPhotoHdrEnabled ->
                captureMultiFrameMerge(MediaKind.HDR, "Merging Smart HDR...")
            currentMode == CameraMode.MORE && currentSubMode == MoreSubMode.PANORAMA -> {
                capturePanoramaStepOrFinish()
            }
            else -> captureSinglePhoto()
        }
    }

    private fun startLongExposureCapture(requestedDurationNs: Long) {
        val device = cameraDevice ?: return
        val session = captureSession ?: return
        val info = currentCameraInfo ?: return
        val jReader = jpegReader ?: return
        val handler = backgroundHandler ?: return

        val clampedNs = requestedDurationNs.coerceIn(800_000_000L, 30_000_000_000L)
        val totalSec = ((clampedNs / 1_000_000_000.0).toInt()).coerceIn(1, 30)
        val halMaxNs = info.exposureTimeRangeNs?.upper ?: 0L
        val supportsSingleHardwareLongShutter = info.supportsManualSensor && halMaxNs >= clampedNs

        isLongExposureActive = true
        stopLongExposureEarlyRequested = false
        playShutterSoundIfAllowed()
        callbacks.onCaptureStarted()
        callbacks.onLongExposureProgress(totalSec, totalSec)

        longExposureJob?.cancel()
        longExposureJob = scope.launch {
            try {
                if (supportsSingleHardwareLongShutter) {
                    val frameFuture = CompletableDeferred<ByteArray?>()
                    pendingLongExpDeferred = frameFuture
                    callbacks.onProcessingBanner("Long Shutter ${totalSec}s (Hardware Sensor)...")
                    val singleReq = device.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                        addTarget(jReader.surface)
                        applyCommonRequestSettings(this, info, isVideo = false)
                        set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
                        val iso = info.isoRange?.let { proState.iso.coerceIn(it.lower, it.upper) } ?: proState.iso
                        set(CaptureRequest.SENSOR_SENSITIVITY, iso)
                        set(CaptureRequest.SENSOR_EXPOSURE_TIME, clampedNs)
                        set(CaptureRequest.SENSOR_FRAME_DURATION, clampedNs + 33_000_000L)
                        set(CaptureRequest.JPEG_ORIENTATION, computeJpegOrientation(info))
                        set(CaptureRequest.JPEG_QUALITY, 98.toByte())
                    }.build()
                    session.capture(singleReq, null, handler)

                    val startMs = SystemClock.elapsedRealtime()
                    val totalMs = clampedNs / 1_000_000L
                    while (!frameFuture.isCompleted && !stopLongExposureEarlyRequested) {
                        val elapsedMs = SystemClock.elapsedRealtime() - startMs
                        val remSec = (((totalMs - elapsedMs).coerceAtLeast(0L) + 900L) / 1000L).toInt().coerceIn(0, totalSec)
                        callbacks.onLongExposureProgress(remSec, totalSec)
                        if (elapsedMs > totalMs + 6000L) break
                        delay(250L)
                    }
                    val capturedBytes = withTimeoutOrNull(3500L) { frameFuture.await() }
                    pendingLongExpDeferred = null
                    callbacks.onLongExposureProgress(0, 0)
                    callbacks.onProcessingBanner(null)
                    if (capturedBytes != null) {
                        saveProcessedPhoto(capturedBytes, MediaKind.JPEG)
                    } else {
                        callbacks.onError("Long shutter timed out waiting for sensor")
                    }
                } else {
                    // Computational multi-frame long exposure across full 1s..30s duration
                    val subFrames = mutableListOf<ByteArray>()
                    val subExpNs = if (halMaxNs > 0L) {
                        halMaxNs.coerceIn(120_000_000L, 1_000_000_000L)
                    } else {
                        350_000_000L
                    }
                    val totalMs = clampedNs / 1_000_000L
                    val startMs = SystemClock.elapsedRealtime()

                    while (!stopLongExposureEarlyRequested &&
                        cameraDevice === device &&
                        captureSession === session
                    ) {
                        val elapsedMs = SystemClock.elapsedRealtime() - startMs
                        if (elapsedMs >= totalMs && subFrames.isNotEmpty()) break

                        val remSec = (((totalMs - elapsedMs).coerceAtLeast(0L) + 900L) / 1000L).toInt().coerceIn(1, totalSec)
                        callbacks.onLongExposureProgress(remSec, totalSec)
                        callbacks.onProcessingBanner("Exposing ${totalSec}s · ${remSec}s left (${subFrames.size} frames)")

                        val frameFuture = CompletableDeferred<ByteArray?>()
                        pendingLongExpDeferred = frameFuture
                        val subReq = device.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                            addTarget(jReader.surface)
                            applyCommonRequestSettings(this, info, isVideo = false)
                            if (info.supportsManualSensor && info.exposureTimeRangeNs != null) {
                                set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
                                val iso = info.isoRange?.let { proState.iso.coerceIn(it.lower, it.upper) } ?: proState.iso
                                set(CaptureRequest.SENSOR_SENSITIVITY, iso)
                                set(CaptureRequest.SENSOR_EXPOSURE_TIME, subExpNs.coerceIn(info.exposureTimeRangeNs.lower, info.exposureTimeRangeNs.upper))
                            }
                            set(CaptureRequest.EDGE_MODE, CaptureRequest.EDGE_MODE_FAST)
                            set(CaptureRequest.NOISE_REDUCTION_MODE, CaptureRequest.NOISE_REDUCTION_MODE_FAST)
                            set(CaptureRequest.JPEG_ORIENTATION, computeJpegOrientation(info))
                            set(CaptureRequest.JPEG_QUALITY, 94.toByte())
                        }.build()
                        session.capture(subReq, null, handler)

                        val frame = withTimeoutOrNull(3500L) { frameFuture.await() }
                        pendingLongExpDeferred = null
                        if (frame != null) {
                            subFrames.add(frame)
                        } else {
                            delay(120L)
                        }
                        if (subFrames.size >= 48) {
                            // Wait out remaining countdown without blowing RAM, capturing periodic samples every ~650ms
                            val remainWait = totalMs - (SystemClock.elapsedRealtime() - startMs)
                            if (remainWait > 0L && !stopLongExposureEarlyRequested) {
                                delay(minOf(remainWait, 650L))
                            }
                        }
                    }

                    callbacks.onLongExposureProgress(0, 0)
                    if (subFrames.isNotEmpty()) {
                        callbacks.onProcessingBanner("Integrating ${subFrames.size} Long-Exposure Frames...")
                        val merged = ImageProcessingPipeline.mergeLongExposureFrames(subFrames)
                        callbacks.onProcessingBanner(null)
                        if (merged != null) {
                            saveProcessedPhoto(merged, MediaKind.NIGHT)
                        }
                    } else {
                        callbacks.onProcessingBanner(null)
                        callbacks.onError("Long exposure captured no frames")
                    }
                }
            } catch (e: Exception) {
                callbacks.onLongExposureProgress(0, 0)
                callbacks.onProcessingBanner(null)
                callbacks.onError("Long exposure error: ${e.message}")
            } finally {
                pendingLongExpDeferred = null
                isLongExposureActive = false
                stopLongExposureEarlyRequested = false
                callbacks.onLongExposureProgress(0, 0)
            }
        }
    }

    private fun playShutterSoundIfAllowed() {
        if (settingsState.muteAudioAndShutter) return
        val loadedAt = shutterSoundLoadedAtMs
        val now = SystemClock.elapsedRealtime()
        // Wait until SoundPool finishes async load and debounce bursts to avoid wrong state: 2 errors
        if (loadedAt <= 0L || now - loadedAt < 180L || now - lastShutterSoundPlayedMs < 220L) {
            return
        }
        lastShutterSoundPlayedMs = now
        try {
            actionSound.play(MediaActionSound.SHUTTER_CLICK)
        } catch (_: Exception) {
        }
    }

    private fun captureSinglePhoto() {
        val device = cameraDevice ?: return
        val session = captureSession ?: return
        val info = currentCameraInfo ?: return
        val jReader = jpegReader ?: return
        val handler = backgroundHandler ?: return

        playShutterSoundIfAllowed()
        callbacks.onCaptureStarted()

        val effectiveFmt = effectivePhotoFormat()
        val wantsRaw = effectiveFmt.needsRaw && info.supportsRawDng
        val rawOnly = effectiveFmt == PhotoFormatOption.RAW_DNG && wantsRaw && rawReader != null
        try {
            val stillBuilder = device.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                if (!rawOnly) {
                    addTarget(jReader.surface)
                }
                if (wantsRaw && rawReader != null) {
                    addTarget(rawReader!!.surface)
                }
                applyCommonRequestSettings(this, info, isVideo = false)
                set(CaptureRequest.JPEG_ORIENTATION, computeJpegOrientation(info))
                set(
                    CaptureRequest.JPEG_QUALITY,
                    if (effectiveFmt == PhotoFormatOption.JPEG_MAX ||
                        effectiveFmt == PhotoFormatOption.PNG_LOSSLESS ||
                        effectiveFmt == PhotoFormatOption.WEBP_LOSSLESS
                    ) 100.toByte() else 98.toByte()
                )
                if (info.hasFlash && flashMode == FlashMode.ON) {
                    set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_SINGLE)
                }
            }

            session.capture(
                stillBuilder.build(),
                object : CameraCaptureSession.CaptureCallback() {
                    override fun onCaptureCompleted(
                        session: CameraCaptureSession,
                        request: CaptureRequest,
                        result: TotalCaptureResult
                    ) {
                        val timestamp = result.get(TotalCaptureResult.SENSOR_TIMESTAMP)
                        if (timestamp != null && wantsRaw && rawReader != null) {
                            pendingRawResults[timestamp] = result
                            tryWritePairedRawDng(timestamp)
                        }
                    }

                    override fun onCaptureFailed(
                        session: CameraCaptureSession,
                        request: CaptureRequest,
                        failure: CaptureFailure
                    ) {
                        callbacks.onError("Capture failed (${failure.reason})")
                    }
                },
                handler
            )
        } catch (e: Exception) {
            callbacks.onError("Photo capture error: ${e.message}")
        }
    }

    fun captureBurstSequence(frameCount: Int = 6) {
        val device = cameraDevice ?: return
        val session = captureSession ?: return
        val info = currentCameraInfo ?: return
        val jReader = jpegReader ?: return
        val handler = backgroundHandler ?: return

        isBurstCaptureActive = true
        burstCapturedCount = 0
        playShutterSoundIfAllowed()
        callbacks.onCaptureStarted()
        callbacks.onBurstProgress(0)

        try {
            val requests = (0 until frameCount).map {
                device.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                    addTarget(jReader.surface)
                    applyCommonRequestSettings(this, info, isVideo = false)
                    set(CaptureRequest.JPEG_ORIENTATION, computeJpegOrientation(info))
                    set(CaptureRequest.JPEG_QUALITY, 90.toByte())
                }.build()
            }
            session.captureBurst(
                requests,
                object : CameraCaptureSession.CaptureCallback() {
                    override fun onCaptureSequenceCompleted(
                        session: CameraCaptureSession,
                        sequenceId: Int,
                        frameNumber: Long
                    ) {
                        isBurstCaptureActive = false
                    }
                },
                handler
            )
        } catch (e: Exception) {
            isBurstCaptureActive = false
            callbacks.onError("Burst capture failed: ${e.message}")
        }
    }

    private fun captureMultiFrameMerge(kind: MediaKind, banner: String) {
        val device = cameraDevice ?: return
        val session = captureSession ?: return
        val info = currentCameraInfo ?: return
        val jReader = jpegReader ?: return
        val handler = backgroundHandler ?: return

        val evRange = info.exposureCompRange
        val stepSize = info.exposureCompStep.coerceAtLeast(0.1f)
        val hdrUnderEv = ((-2.0f / stepSize).toInt()).coerceIn(evRange.lower, -1)
        val hdrOverEv = ((1.3f / stepSize).toInt()).coerceIn(1, evRange.upper)
        val nightMidEv = ((0.7f / stepSize).toInt()).coerceIn(1, evRange.upper)
        val nightBrightEv = ((1.3f / stepSize).toInt()).coerceIn(nightMidEv, evRange.upper)
        val brackets = if (kind == MediaKind.NIGHT) {
            // Balanced 0 / +EV exposure protects natural dark night sky instead of blowing out brightness
            listOf(0, 0, nightMidEv)
        } else {
            listOf(hdrUnderEv, 0, hdrOverEv)
        }

        synchronized(multiFrameLock) {
            collectedMergeFrames.clear()
            expectedMergeCount = brackets.size
            mergeModeTag = kind
        }

        playShutterSoundIfAllowed()
        callbacks.onCaptureStarted()
        callbacks.onProcessingBanner(banner)

        try {
            val requests = brackets.map { ev ->
                device.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                    addTarget(jReader.surface)
                    applyCommonRequestSettings(this, info, isVideo = false)
                    // Fast ISP & AWB lock in burst avoids shutter lag & inter-frame color flicker
                    set(CaptureRequest.EDGE_MODE, CaptureRequest.EDGE_MODE_FAST)
                    set(CaptureRequest.NOISE_REDUCTION_MODE, CaptureRequest.NOISE_REDUCTION_MODE_FAST)
                    set(CaptureRequest.CONTROL_AWB_LOCK, true)
                    set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                    set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, ev)
                    set(CaptureRequest.JPEG_ORIENTATION, computeJpegOrientation(info))
                    set(CaptureRequest.JPEG_QUALITY, 97.toByte())
                }.build()
            }
            session.captureBurst(requests, null, handler)
        } catch (e: Exception) {
            synchronized(multiFrameLock) { expectedMergeCount = 0 }
            callbacks.onProcessingBanner(null)
            callbacks.onError("${kind.badge} capture failed: ${e.message}")
        }
    }

    private fun capturePanoramaStepOrFinish() {
        if (!isPanoramaRecording) {
            isPanoramaRecording = true
            panoramaFrames.clear()
            callbacks.onPanoramaProgress(1)
            captureSinglePhoto()
        } else if (panoramaFrames.size < 4) {
            callbacks.onPanoramaProgress(panoramaFrames.size + 1)
            captureSinglePhoto()
        } else {
            finishPanoramaStitch()
        }
    }

    fun finishPanoramaStitch() {
        val frames = panoramaFrames.toList()
        isPanoramaRecording = false
        panoramaFrames.clear()
        callbacks.onPanoramaProgress(0)
        if (frames.isEmpty()) return
        callbacks.onProcessingBanner("Stitching Panorama...")
        scope.launch {
            val stitched = ImageProcessingPipeline.stitchPanoramaFrames(frames)
            callbacks.onProcessingBanner(null)
            if (stitched != null) {
                val loc = if (settingsState.locationTagEnabled) storage.getLastKnownCoarseLocation() else null
                val saved = storage.saveJpegBytes(stitched, prefix = "OPTIC600_PANO", location = loc)
                if (saved != null) {
                    callbacks.onMediaSaved(
                        CapturedMediaItem(
                            uri = saved.first,
                            fileName = saved.second,
                            kind = MediaKind.PANORAMA,
                            timestampMs = System.currentTimeMillis(),
                            metadataSummary = "${frames.size}-Frame Panorama"
                        )
                    )
                }
            }
        }
    }

    fun toggleVideoRecording() {
        val handler = backgroundHandler
        if (handler != null) {
            if (!recordingTransitionInFlight.compareAndSet(false, true)) return
            handler.post {
                try {
                    if (isRecordingVideo) {
                        stopVideoRecordingInternal(discard = false)
                    } else {
                        startVideoRecordingInternal()
                    }
                } finally {
                    recordingTransitionInFlight.set(false)
                }
            }
        } else {
            if (isRecordingVideo) {
                stopVideoRecordingInternal(discard = false)
            } else {
                startVideoRecordingInternal()
            }
        }
    }

    private fun resolveVideoOutputSize(info: CameraDeviceInfo): Size {
        val desired = settingsState.videoResolution
        val videoSizes = info.supportedVideoSizes
        if (videoSizes.isEmpty()) return Size(1920, 1080)
        val exact = videoSizes.firstOrNull {
            (it.width == desired.width && it.height == desired.height) ||
                (it.width == desired.height && it.height == desired.width)
        }
        return exact ?: info.supportedVideoProfiles.firstOrNull()?.size ?: videoSizes.first()
    }

    private val rawVideoCaptureCallback = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(
            session: CameraCaptureSession,
            request: CaptureRequest,
            result: TotalCaptureResult
        ) {
            if (!isRecordingVideo || !isRawVideoSession) return
            rawVideoRecorder.onCaptureResultAvailable(result)
        }
    }

    private val videoFrameTelemetryCallback = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(
            session: CameraCaptureSession,
            request: CaptureRequest,
            result: TotalCaptureResult
        ) {
            if (!isRecordingVideo) return
            val frameCount = camFramesDuringRec.incrementAndGet()
            if (!firstRecordedFrameSeen) {
                firstRecordedFrameSeen = true
                startupLatencyMs = (SystemClock.elapsedRealtime() - recordPressRealtimeMs).coerceAtLeast(1L)
            }
            val sensorTs = result.get(TotalCaptureResult.SENSOR_TIMESTAMP) ?: SystemClock.elapsedRealtimeNanos()
            val cfg = activeVideoEncoderConfig
            val targetFps = cfg?.targetFps ?: settingsState.videoFps.fps
            val prevTs = lastSensorFrameNs
            if (prevTs > 0L) {
                val deltaNs = sensorTs - prevTs
                val expectedNs = 1_000_000_000L / targetFps.coerceAtLeast(1)
                if (deltaNs > (expectedNs * 1.65).toLong()) {
                    val missed = ((deltaNs / expectedNs) - 1L).toInt().coerceAtLeast(1)
                    camLostFramesDuringRec.addAndGet(missed)
                }
            }
            lastSensorFrameNs = sensorTs

            if (rollingWindowStartNs == 0L) {
                rollingWindowStartNs = sensorTs
                rollingWindowFrames = 0
            }
            rollingWindowFrames++

            val nowMs = SystemClock.elapsedRealtime()
            val windowNs = sensorTs - rollingWindowStartNs
            if (nowMs - lastTelemetryPushMs >= 500L && windowNs >= 350_000_000L) {
                lastTelemetryPushMs = nowMs
                val measuredFps = ((rollingWindowFrames * 1_000_000_000.0) / windowNs.toDouble()).toFloat()
                rollingWindowStartNs = sensorTs
                rollingWindowFrames = 0
                val lost = camLostFramesDuringRec.get()
                val total = frameCount + lost
                val dropPct = if (total > 0) (lost * 100f / total).coerceIn(0f, 100f) else 0f
                callbacks.onVideoTelemetryUpdated(
                    VideoCaptureTelemetry(
                        requestedFps = targetFps,
                        measuredFps = measuredFps,
                        droppedFrames = lost,
                        totalFrames = total,
                        droppedPercent = dropPct,
                        startupLatencyMs = startupLatencyMs,
                        encoderName = cfg?.codecName ?: "HW MediaCodec",
                        thermalStatusLabel = VideoEncoderAdvisor.currentThermalStatusLabel(context),
                        isHardwareAccelerated = cfg?.isHardwareAccelerated ?: true,
                        activeWidth = cfg?.size?.width ?: settingsState.videoResolution.width,
                        activeHeight = cfg?.size?.height ?: settingsState.videoResolution.height,
                        activeResolutionLabel = cfg?.resolutionShortLabel ?: settingsState.videoResolution.shortLabel,
                        activeFormatLabel = if (isRawVideoSession) {
                            if (cfg?.useTenBitProfile == true) "RAW 10-bit" else "RAW PRO"
                        } else {
                            settingsState.videoFormat.shortLabel
                        },
                        isRawVideo = isRawVideoSession,
                        downgradeReason = cfg?.downgradeNote
                    )
                )
            }
        }

        override fun onCaptureBufferLost(
            session: CameraCaptureSession,
            request: CaptureRequest,
            target: Surface,
            frameNumber: Long
        ) {
            if (isRecordingVideo && target === activePersistentVideoSurface) {
                camLostFramesDuringRec.incrementAndGet()
            }
        }
    }

    private fun startRawVideoRecordingInternal() {
        val info = currentCameraInfo ?: return
        val chars = currentCharacteristics ?: return
        val session = captureSession ?: return
        val builder = previewBuilder ?: return
        val rReader = rawVideoReader ?: return
        val handler = backgroundHandler ?: return
        val rawSize = activeRawVideoSize ?: info.rawVideoSize ?: return
        val targetFps = activeRawVideoTargetFps.coerceIn(5, 30)
        val hasAudioPerm = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED

        rawVideoRecorder.start(
            chars = chars,
            size = rawSize,
            effectiveTargetFps = targetFps,
            orientationDegrees = computeJpegOrientation(info),
            recordAudio = !settingsState.muteAudioAndShutter && hasAudioPerm,
            onProgress = { progress ->
                val total = progress.framesWritten + progress.framesDropped
                val dropPct = if (total > 0) (progress.framesDropped * 100f / total).coerceIn(0f, 100f) else 0f
                callbacks.onVideoTelemetryUpdated(
                    VideoCaptureTelemetry(
                        requestedFps = progress.targetFps,
                        measuredFps = progress.measuredFps,
                        droppedFrames = progress.framesDropped,
                        totalFrames = total,
                        droppedPercent = dropPct,
                        encoderName = "CinemaDNG 16-bit Bayer",
                        thermalStatusLabel = VideoEncoderAdvisor.currentThermalStatusLabel(context),
                        isHardwareAccelerated = true,
                        activeWidth = progress.size.width,
                        activeHeight = progress.size.height,
                        activeResolutionLabel = "${progress.size.width}×${progress.size.height}",
                        activeFormatLabel = "RAW .DNG",
                        isRawVideo = true,
                        rawFramesWritten = progress.framesWritten
                    )
                )
            }
        )

        try {
            builder.addTarget(rReader.surface)
            applyCommonRequestSettings(builder, info, isVideo = true)
            isRecordingVideo = true
            VideoRecordingStateGuard.setRecordingActive(true)
            session.setRepeatingRequest(builder.build(), rawVideoCaptureCallback, handler)
            callbacks.onRecordingStateChanged(true)
        } catch (e: Exception) {
            isRecordingVideo = false
            VideoRecordingStateGuard.setRecordingActive(false)
            runCatching { builder.removeTarget(rReader.surface) }
            rawVideoRecorder.stopAndFinalize(discard = true)
            callbacks.onError("CinemaDNG RAW video start failed: ${e.message}")
        }
    }

    private fun stopRawVideoRecordingInternal(discard: Boolean) {
        val builder = previewBuilder
        val session = captureSession
        val rReader = rawVideoReader
        val handler = backgroundHandler
        isRecordingVideo = false
        VideoRecordingStateGuard.setRecordingActive(false)
        callbacks.onRecordingStateChanged(false)

        if (builder != null && rReader != null && session != null && handler != null) {
            runCatching {
                builder.removeTarget(rReader.surface)
                currentCameraInfo?.let { applyCommonRequestSettings(builder, it, isVideo = true) }
                session.setRepeatingRequest(builder.build(), activeRepeatingCaptureCallback(), handler)
            }
        }

        scope.launch(Dispatchers.IO) {
            val summary = rawVideoRecorder.stopAndFinalize(discard = discard)
            if (!discard) {
                callbacks.onVideoTelemetryUpdated(
                    VideoCaptureTelemetry(
                        requestedFps = summary.targetFps,
                        measuredFps = summary.measuredFps,
                        droppedFrames = summary.framesDropped,
                        totalFrames = summary.totalFrames,
                        droppedPercent = summary.droppedPercent,
                        startupLatencyMs = summary.startupLatencyMs,
                        encoderName = "CinemaDNG 16-bit Bayer",
                        thermalStatusLabel = VideoEncoderAdvisor.currentThermalStatusLabel(context),
                        isHardwareAccelerated = true,
                        activeWidth = summary.size.width,
                        activeHeight = summary.size.height,
                        activeResolutionLabel = "${summary.size.width}×${summary.size.height}",
                        activeFormatLabel = "RAW .DNG",
                        isRawVideo = true,
                        rawFramesWritten = summary.framesWritten
                    )
                )
                val firstUri = summary.firstFrameUri
                if (firstUri != null && summary.framesWritten > 0) {
                    val fpsTxt = String.format(Locale.US, "%.1ffps", summary.measuredFps)
                    val audioTag = if (summary.audioUri != null) " + WAV" else ""
                    callbacks.onMediaSaved(
                        CapturedMediaItem(
                            uri = firstUri,
                            fileName = "${summary.sequenceFolderName} (${summary.framesWritten} .DNG)",
                            kind = MediaKind.RAW_VIDEO,
                            timestampMs = System.currentTimeMillis(),
                            metadataSummary = "16-bit CinemaDNG RAW · ${summary.size.width}×${summary.size.height} · $fpsTxt · ${summary.framesWritten} DNG$audioTag · Documents/Optic600_RAW",
                            isVideo = true,
                            rawSequenceFolderName = summary.sequenceFolderName,
                            rawPreviewStreamPath = summary.previewStreamPath,
                            rawAudioUri = summary.audioUri,
                            rawFrameCount = summary.framesWritten,
                            rawFps = summary.measuredFps.coerceAtLeast(1f),
                            rawOrientationDeg = summary.orientationDeg
                        )
                    )
                } else {
                    callbacks.onError("CinemaDNG RAW captured 0 .dng frames")
                }
            }
        }
    }

    private fun startVideoRecordingInternal() {
        val device = cameraDevice ?: return
        val info = currentCameraInfo ?: return
        val pSurface = previewSurface ?: return
        val handler = backgroundHandler ?: return

        if (isRawVideoSession && rawVideoReader != null) {
            startRawVideoRecordingInternal()
            return
        }
        if (settingsState.videoFormat.isRawVideo) {
            callbacks.onError("16-bit CinemaDNG RAW requires Rear Main RAW sensor — switch to Rear Main lens")
            return
        }

        recordPressRealtimeMs = SystemClock.elapsedRealtime()
        firstRecordedFrameSeen = false
        startupLatencyMs = 0L
        camFramesDuringRec.set(0)
        camLostFramesDuringRec.set(0)
        lastSensorFrameNs = 0L
        rollingWindowStartNs = 0L
        rollingWindowFrames = 0
        lastTelemetryPushMs = 0L

        if (isSlowMoSession) {
            try {
                mediaRecorder?.start()
                isRecordingVideo = true
                VideoRecordingStateGuard.setRecordingActive(true)
                callbacks.onRecordingStateChanged(true)
            } catch (e: Exception) {
                VideoRecordingStateGuard.setRecordingActive(false)
                callbacks.onError("Slow-mo recording failed: ${e.message}")
                activeVideoTarget?.let { storage.discardVideoOutput(it) }
                activeVideoTarget = null
            }
            return
        }

        val isTimeLapse = currentMode == CameraMode.MORE && currentSubMode == MoreSubMode.TIME_LAPSE
        val isSlowMoFallback = currentMode == CameraMode.MORE && currentSubMode == MoreSubMode.SLOW_MO
        val isMultiVideo = currentMode == CameraMode.MORE && currentSubMode == MoreSubMode.MULTI_VIDEO
        val prefix = when {
            isSlowMoFallback -> "OPTIC600_SLOMO"
            isTimeLapse -> "OPTIC600_TL"
            isMultiVideo -> "OPTIC600_MULTI"
            settingsState.videoFormat == VideoFormatOption.RAW_DNG_VIDEO -> "OPTIC600_RAW"
            settingsState.videoFormat == VideoFormatOption.DOLBY_VISION_HDR -> "OPTIC600_DOLBY_HDR"
            settingsState.videoFormat == VideoFormatOption.LOG_CINE_10BIT -> "OPTIC600_LOG"
            settingsState.videoFormat == VideoFormatOption.AV1_HDR -> "OPTIC600_AV1"
            settingsState.videoFormat == VideoFormatOption.VP9_WEBM -> "OPTIC600_VP9"
            settingsState.videoFormat.isHdr10Bit -> "OPTIC600_HDR10"
            else -> "OPTIC600_VID"
        }

        val dynamicProfile = resolveDynamicRangeProfile(info, isVideo = true)
        val cfg = activeVideoEncoderConfig ?: VideoEncoderAdvisor.resolveVideoConfig(
            info = info,
            desiredWidth = settingsState.videoResolution.width,
            desiredHeight = settingsState.videoResolution.height,
            desiredFps = if (isSlowMoFallback) 60 else settingsState.videoFps.fps,
            desiredFormat = settingsState.videoFormat,
            desiredBitrate = settingsState.videoBitrate,
            autoFps = settingsState.autoFps && !isSlowMoFallback,
            hasActiveTenBitDynamicProfile = dynamicProfile != null,
            isEfficientHevcToggle = settingsState.efficientVideoFormat
        ).also { activeVideoEncoderConfig = it }

        val target = storage.createVideoOutputTarget(
            prefix = prefix,
            mimeType = if (cfg.isWebm) "video/webm" else "video/mp4",
            extension = if (cfg.isWebm) "webm" else "mp4"
        )
        if (target == null) {
            callbacks.onError("Cannot create MediaStore video output")
            return
        }
        activeVideoTarget = target

        val includeAudio = !settingsState.muteAudioAndShutter && !isTimeLapse
        val hasAudioPerm = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED

        // Primary Fast Path: Zero-Lag PersistentInputSurface + Pre-warmed Hardware MediaCodec (no session tear-down!)
        val persistentSurface = activePersistentVideoSurface
        val existingSession = captureSession
        val existingBuilder = previewBuilder
        if (persistentSurface != null &&
            persistentSurface.isValid &&
            existingSession != null &&
            existingBuilder != null
        ) {
            val started = hwVideoRecorder.startRecording(
                outputPfd = target.fileDescriptor,
                orientationHintDeg = computeJpegOrientation(info),
                config = cfg,
                enableAudio = includeAudio,
                hasAudioPermission = hasAudioPerm,
                noiseReductionAudio = settingsState.audioNoiseReduction,
                isTimeLapseMode = isTimeLapse,
                supportedAeFpsRanges = info.supportedAeFpsRanges,
                autoFps = settingsState.autoFps && !isSlowMoFallback
            )
            if (started.isSuccess) {
                try {
                    val effectiveCfg = hwVideoRecorder.currentPreparedConfig() ?: cfg
                    activeVideoEncoderConfig = effectiveCfg
                    usingHardwareCodecRecorder = true
                    existingBuilder.addTarget(persistentSurface)
                    applyCommonRequestSettings(existingBuilder, info, isVideo = true)
                    isRecordingVideo = true
                    VideoRecordingStateGuard.setRecordingActive(true)
                    existingSession.setRepeatingRequest(existingBuilder.build(), videoFrameTelemetryCallback, handler)
                    callbacks.onRecordingStateChanged(true)
                    return
                } catch (_: Exception) {
                    usingHardwareCodecRecorder = false
                    isRecordingVideo = false
                    VideoRecordingStateGuard.setRecordingActive(false)
                    runCatching { existingBuilder.removeTarget(persistentSurface) }
                    hwVideoRecorder.stopRecordingAndCollectStats(cfg.targetFps, 0, 0, 0L)
                }
            }
        }

        // Fallback Path: Standard MediaRecorder CaptureSession (guaranteed compatibility on legacy HALs)
        usingHardwareCodecRecorder = false
        val recorder = createMediaRecorder(
            videoSize = cfg.size,
            fps = cfg.targetFps,
            target = target,
            includeAudio = includeAudio && hasAudioPerm,
            isTimeLapse = isTimeLapse
        )
        mediaRecorder = recorder
        val recorderSurface = recorder.surface

        try {
            captureSession?.stopRepeating()
            captureSession?.close()
            captureSession = null

            val builder = device.createCaptureRequest(CameraDevice.TEMPLATE_RECORD).apply {
                addTarget(pSurface)
                addTarget(recorderSurface)
                applyCommonRequestSettings(this, info, isVideo = true)
            }
            previewBuilder = builder

            val expectedGen = cameraGeneration
            val sessionCallback = object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(session: CameraCaptureSession) {
                    if (expectedGen != cameraGeneration || cameraDevice !== device) {
                        try {
                            session.close()
                        } catch (_: Exception) {
                        }
                        return
                    }
                    captureSession = session
                    try {
                        session.setRepeatingRequest(builder.build(), videoFrameTelemetryCallback, handler)
                        recorder.start()
                        isRecordingVideo = true
                        VideoRecordingStateGuard.setRecordingActive(true)
                        callbacks.onRecordingStateChanged(true)
                    } catch (e: Exception) {
                        VideoRecordingStateGuard.setRecordingActive(false)
                        callbacks.onError("Video start error: ${e.message}")
                        stopVideoRecordingInternal(discard = true)
                    }
                }

                override fun onConfigureFailed(session: CameraCaptureSession) {
                    if (expectedGen == cameraGeneration) {
                        callbacks.onError("Video session configuration failed")
                    }
                    stopVideoRecordingInternal(discard = true)
                }
            }

            val outputs = listOf(pSurface, recorderSurface)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val configs = outputs.map { s ->
                    OutputConfiguration(s).apply {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && dynamicProfile != null) {
                            setDynamicRangeProfile(dynamicProfile)
                        }
                    }
                }
                val executor = Executor { cmd -> handler.post(cmd) }
                device.createCaptureSession(
                    SessionConfiguration(
                        SessionConfiguration.SESSION_REGULAR,
                        configs,
                        executor,
                        sessionCallback
                    )
                )
            } else {
                @Suppress("DEPRECATION")
                device.createCaptureSession(outputs, sessionCallback, handler)
            }
        } catch (e: Exception) {
            callbacks.onError("Video record init failed: ${e.message}")
            stopVideoRecordingInternal(discard = true)
        }
    }

    private fun stopVideoRecordingInternal(discard: Boolean) {
        if (isRawVideoSession && rawVideoRecorder.isRecording()) {
            stopRawVideoRecordingInternal(discard = discard)
            return
        }

        val target = activeVideoTarget
        val wasHwCodec = usingHardwareCodecRecorder
        val cfg = activeVideoEncoderConfig
        val persistentSurface = activePersistentVideoSurface
        val handler = backgroundHandler
        val info = currentCameraInfo
        isRecordingVideo = false
        usingHardwareCodecRecorder = false
        VideoRecordingStateGuard.setRecordingActive(false)
        callbacks.onRecordingStateChanged(false)

        if (wasHwCodec) {
            // Immediately remove video encoder surface from repeating preview -> ZERO viewfinder stall!
            val builder = previewBuilder
            val session = captureSession
            if (builder != null && persistentSurface != null && session != null && handler != null) {
                runCatching {
                    builder.removeTarget(persistentSurface)
                    currentCameraInfo?.let { applyCommonRequestSettings(builder, it, isVideo = true) }
                    session.setRepeatingRequest(builder.build(), activeRepeatingCaptureCallback(), handler)
                }
            }

            val requestedFps = cfg?.targetFps ?: settingsState.videoFps.fps
            val deliveredSnapshot = camFramesDuringRec.get()
            val lostSnapshot = camLostFramesDuringRec.get()
            val startupSnapshot = startupLatencyMs
            val isRawSnapshot = isRawVideoSession
            val isTimeLapseSnapshot = currentMode == CameraMode.MORE && currentSubMode == MoreSubMode.TIME_LAPSE
            val isSlowMoFallbackSnapshot = currentMode == CameraMode.MORE && currentSubMode == MoreSubMode.SLOW_MO
            val muteSnapshot = settingsState.muteAudioAndShutter
            val audioNrSnapshot = settingsState.audioNoiseReduction
            val autoFpsSnapshot = settingsState.autoFps && !isSlowMoFallbackSnapshot
            val formatShortSnapshot = settingsState.videoFormat.shortLabel
            val resShortSnapshot = settingsState.videoResolution.shortLabel
            val resWidthSnapshot = settingsState.videoResolution.width
            val resHeightSnapshot = settingsState.videoResolution.height
            activeVideoTarget = null

            // Offload codec stop, muxer flush, MediaExtractor verification, and next encoder pre-warm
            // completely off Camera2's backgroundHandler so the viewfinder NEVER freezes on stop!
            videoCodecExecutor.execute {
                val recStats = hwVideoRecorder.stopRecordingAndCollectStats(
                    requestedFps = requestedFps,
                    cameraDeliveredFrames = deliveredSnapshot,
                    cameraLostFrames = lostSnapshot,
                    startupLatencyMs = startupSnapshot
                )

                if (target != null) {
                    if (discard) {
                        storage.discardVideoOutput(target)
                    } else {
                        val verifiedTrackFps = hwVideoRecorder.inspectFinalizedVideoMetadata(target.fileDescriptor)
                        storage.finalizeVideoOutput(target)
                        val displayFps = verifiedTrackFps ?: recStats.encodedOutputFps
                        callbacks.onVideoTelemetryUpdated(
                            VideoCaptureTelemetry(
                                requestedFps = requestedFps,
                                measuredFps = displayFps,
                                droppedFrames = recStats.droppedFrames,
                                totalFrames = recStats.encodedFrames + recStats.droppedFrames,
                                droppedPercent = recStats.droppedPercent,
                                startupLatencyMs = recStats.startupLatencyMs,
                                avSyncDriftMs = recStats.avSyncDriftMs,
                                encoderName = recStats.encoderName,
                                thermalStatusLabel = VideoEncoderAdvisor.currentThermalStatusLabel(context),
                                isHardwareAccelerated = recStats.isHardwareAccelerated,
                                activeWidth = cfg?.size?.width ?: resWidthSnapshot,
                                activeHeight = cfg?.size?.height ?: resHeightSnapshot,
                                activeResolutionLabel = cfg?.resolutionShortLabel ?: resShortSnapshot,
                                activeFormatLabel = if (isRawSnapshot) {
                                    if (cfg?.useTenBitProfile == true) "RAW 10-bit" else "RAW PRO"
                                } else {
                                    formatShortSnapshot
                                },
                                isRawVideo = isRawSnapshot,
                                downgradeReason = cfg?.downgradeNote
                            )
                        )
                        emitSavedVideoItem(
                            target = target,
                            cfg = cfg,
                            actualFps = displayFps,
                            droppedPercent = recStats.droppedPercent,
                            startupMs = recStats.startupLatencyMs
                        )
                    }
                }

                // Re-warm next hardware encoder in background so next Record press is also instant
                if (!discard && cfg != null && info != null) {
                    val hasAudioPerm = ContextCompat.checkSelfPermission(
                        context,
                        Manifest.permission.RECORD_AUDIO
                    ) == PackageManager.PERMISSION_GRANTED
                    val rewarm = hwVideoRecorder.prewarmEncoder(
                        config = cfg,
                        enableAudio = !muteSnapshot && !isTimeLapseSnapshot,
                        hasAudioPermission = hasAudioPerm,
                        noiseReductionAudio = audioNrSnapshot,
                        isTimeLapseMode = isTimeLapseSnapshot,
                        supportedAeFpsRanges = info.supportedAeFpsRanges,
                        autoFps = autoFpsSnapshot
                    )
                    if (rewarm.isFailure && handler != null) {
                        handler.post {
                            if (cameraDevice != null && surfaceTexture != null) {
                                closeSessionAndReaders()
                                createCaptureSession(cameraGeneration)
                            }
                        }
                    }
                }
            }
            return
        }

        val recorder = mediaRecorder
        try {
            recorder?.stop()
        } catch (_: Exception) {
        }
        try {
            recorder?.reset()
            recorder?.release()
        } catch (_: Exception) {
        }
        mediaRecorder = null
        activeVideoTarget = null

        if (target != null) {
            if (discard) {
                storage.discardVideoOutput(target)
            } else {
                scope.launch(Dispatchers.IO) {
                    val verifiedFps = hwVideoRecorder.inspectFinalizedVideoMetadata(target.fileDescriptor)
                    storage.finalizeVideoOutput(target)
                    val effectiveActualFps = verifiedFps ?: cfg?.targetFps?.toFloat() ?: settingsState.videoFps.fps.toFloat()
                    emitSavedVideoItem(
                        target = target,
                        cfg = cfg,
                        actualFps = effectiveActualFps,
                        droppedPercent = 0f,
                        startupMs = startupLatencyMs
                    )
                }
            }
        }

        if (!discard && cameraDevice != null && surfaceTexture != null) {
            closeSessionAndReaders()
            createCaptureSession(cameraGeneration)
        }
    }

    private fun emitSavedVideoItem(
        target: VideoOutputTarget,
        cfg: ResolvedVideoEncoderConfig?,
        actualFps: Float,
        droppedPercent: Float,
        startupMs: Long
    ) {
        val isSlowMoMode = isSlowMoSession ||
            (currentMode == CameraMode.MORE && currentSubMode == MoreSubMode.SLOW_MO)
        val isMultiVideoMode = currentMode == CameraMode.MORE && currentSubMode == MoreSubMode.MULTI_VIDEO
        val kind = when {
            isSlowMoMode -> MediaKind.SLOW_MO
            settingsState.videoFormat == VideoFormatOption.RAW_DNG_VIDEO -> MediaKind.RAW_VIDEO
            settingsState.videoFormat == VideoFormatOption.DOLBY_VISION_HDR -> MediaKind.DOLBY_HDR_VIDEO
            else -> MediaKind.VIDEO
        }
        val modeTag = when {
            currentMode == CameraMode.PRO && proState.isVideoMode -> "PRO · "
            isMultiVideoMode -> "MULTI-VIDEO · "
            else -> ""
        }
        val resLabel = cfg?.resolutionShortLabel ?: settingsState.videoResolution.shortLabel
        val formatLabel = if (settingsState.videoFormat.isRawVideo) {
            if (cfg?.useTenBitProfile == true) "RAW 10-bit" else "RAW PRO"
        } else {
            settingsState.videoFormat.shortLabel
        }
        val fpsFormatted = if (actualFps > 1f) {
            String.format(Locale.US, "%.1ffps", actualFps)
        } else {
            "${cfg?.targetFps ?: settingsState.videoFps.fps}fps"
        }
        val meta = if (isSlowMoSession) {
            activeHighSpeedProfile?.label ?: "Slow-Mo"
        } else {
            "${modeTag}$resLabel · $fpsFormatted · $formatLabel · drop ${String.format(Locale.US, "%.1f%%", droppedPercent)} · start ${startupMs}ms"
        }
        callbacks.onMediaSaved(
            CapturedMediaItem(
                uri = target.uri,
                fileName = target.fileName,
                kind = kind,
                timestampMs = System.currentTimeMillis(),
                metadataSummary = meta,
                isVideo = true
            )
        )
    }

    private fun hasVideoEncoder(mimeType: String): Boolean {
        return try {
            MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.any { codec ->
                codec.isEncoder && codec.supportedTypes.any { it.equals(mimeType, ignoreCase = true) }
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun createMediaRecorder(
        videoSize: Size,
        fps: Int,
        target: VideoOutputTarget,
        includeAudio: Boolean,
        isTimeLapse: Boolean
    ): MediaRecorder {
        val recorder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            MediaRecorder(context)
        } else {
            @Suppress("DEPRECATION")
            MediaRecorder()
        }
        val info = currentCameraInfo
        val fmt = settingsState.videoFormat
        val supportsVp9 = fmt == VideoFormatOption.VP9_WEBM && hasVideoEncoder("video/x-vnd.on2.vp9")
        val supportsAv1 = fmt == VideoFormatOption.AV1_HDR &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
            hasVideoEncoder("video/av01")
        val useHevc = (!supportsVp9 && !supportsAv1) &&
            (fmt.usesHevc || settingsState.efficientVideoFormat ||
                fmt == VideoFormatOption.AV1_HDR || fmt == VideoFormatOption.VP9_WEBM)

        val rawBitrateBps = if (settingsState.videoBitrate.bps > 0) {
            settingsState.videoBitrate.bps
        } else {
            when {
                videoSize.width >= 3840 && fps >= 60 -> 80_000_000
                videoSize.width >= 3840 -> 50_000_000
                fps >= 120 -> 40_000_000
                fps >= 60 -> 28_000_000
                else -> 16_000_000
            }
        }

        val targetMime = when {
            supportsVp9 -> MediaFormat.MIMETYPE_VIDEO_VP9
            supportsAv1 -> "video/av01"
            useHevc -> MediaFormat.MIMETYPE_VIDEO_HEVC
            else -> MediaFormat.MIMETYPE_VIDEO_AVC
        }
        val selectedEncoder = VideoEncoderAdvisor.findBestHardwareEncoder(
            targetMime,
            videoSize.width,
            videoSize.height,
            fps
        )
        val encoderCaps = selectedEncoder?.first?.let { codec ->
            runCatching { codec.getCapabilitiesForType(targetMime) }.getOrNull()
        }
        val clampedBitrateBps = encoderCaps?.videoCapabilities?.bitrateRange?.let { range ->
            rawBitrateBps.coerceIn(range.lower, range.upper)
        } ?: rawBitrateBps

        fun configureRecorder(
            rec: MediaRecorder,
            useBaselineFallback: Boolean
        ) {
            rec.reset()
            if (includeAudio) {
                try {
                    rec.setAudioSource(
                        if (settingsState.audioNoiseReduction) {
                            MediaRecorder.AudioSource.VOICE_RECOGNITION
                        } else {
                            MediaRecorder.AudioSource.MIC
                        }
                    )
                } catch (_: Exception) {
                    runCatching { rec.setAudioSource(MediaRecorder.AudioSource.MIC) }
                }
            }
            rec.setVideoSource(MediaRecorder.VideoSource.SURFACE)
            val fallbackHevc = !useBaselineFallback && useHevc
            val fallbackVp9 = !useBaselineFallback && supportsVp9
            val fallbackAv1 = !useBaselineFallback && supportsAv1
            rec.setOutputFormat(
                if (fallbackVp9) MediaRecorder.OutputFormat.WEBM else MediaRecorder.OutputFormat.MPEG_4
            )
            rec.setOutputFile(target.fileDescriptor.fileDescriptor)
            rec.setVideoEncoder(
                when {
                    fallbackVp9 -> MediaRecorder.VideoEncoder.VP9
                    fallbackAv1 && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE ->
                        MediaRecorder.VideoEncoder.AV1
                    fallbackHevc -> MediaRecorder.VideoEncoder.HEVC
                    else -> MediaRecorder.VideoEncoder.H264
                }
            )
            if (!useBaselineFallback && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && (fallbackHevc || !fallbackVp9 && !fallbackAv1)) {
                val verified = VideoEncoderAdvisor.findSupportedProfileLevel(
                    codecCaps = encoderCaps,
                    mimeType = targetMime,
                    useTenBitProfile = fallbackHevc && fmt.isHdr10Bit
                )
                if (verified != null) {
                    runCatching { rec.setVideoEncodingProfileLevel(verified.profile, verified.level) }
                }
            }

            if (includeAudio) {
                try {
                    rec.setAudioEncoder(
                        if (fallbackVp9) MediaRecorder.AudioEncoder.VORBIS else MediaRecorder.AudioEncoder.AAC
                    )
                    rec.setAudioEncodingBitRate(192_000)
                    rec.setAudioSamplingRate(48_000)
                } catch (_: Exception) {
                }
            }

            rec.setVideoEncodingBitRate(clampedBitrateBps)
            rec.setVideoFrameRate(if (useBaselineFallback) minOf(fps, 30) else fps)
            if (isTimeLapse) {
                rec.setCaptureRate(2.0)
            }
            rec.setVideoSize(videoSize.width, videoSize.height)
            if (info != null) {
                rec.setOrientationHint(computeJpegOrientation(info))
            }
            rec.prepare()
        }

        return try {
            configureRecorder(recorder, useBaselineFallback = false)
            recorder
        } catch (_: Exception) {
            configureRecorder(recorder, useBaselineFallback = true)
            recorder
        }
    }

    private fun handleJpegImage(image: Image) {
        val bytes = try {
            val buffer = image.planes[0].buffer
            ByteArray(buffer.remaining()).also { buffer.get(it) }
        } finally {
            image.close()
        }

        val longExpWaiter = pendingLongExpDeferred
        if (longExpWaiter != null && !longExpWaiter.isCompleted) {
            longExpWaiter.complete(bytes)
            return
        }

        if (isPanoramaRecording) {
            panoramaFrames.add(bytes)
            if (panoramaFrames.size >= 4) {
                finishPanoramaStitch()
            }
            return
        }

        var readyFrames: List<ByteArray>? = null
        var mergeKind = MediaKind.HDR
        val isCollecting = synchronized(multiFrameLock) {
            if (expectedMergeCount > 0) {
                collectedMergeFrames.add(bytes)
                if (collectedMergeFrames.size >= expectedMergeCount) {
                    readyFrames = collectedMergeFrames.toList()
                    mergeKind = mergeModeTag
                    collectedMergeFrames.clear()
                    expectedMergeCount = 0
                }
                true
            } else {
                false
            }
        }

        if (isCollecting) {
            val framesToMerge = readyFrames ?: return
            callbacks.onProcessingBanner("Fusing ${mergeKind.badge} Pyramid...")
            scope.launch {
                val merged = ImageProcessingPipeline.mergeHdrFrames(
                    framesToMerge,
                    nightBoost = mergeKind == MediaKind.NIGHT,
                    realisticHdrFusion = settingsState.realisticHdrFusion,
                    nightSkyDenoiseMode = settingsState.nightSkyDenoiseMode
                )
                callbacks.onProcessingBanner(null)
                if (merged != null) {
                    saveProcessedPhoto(merged, mergeKind)
                }
            }
            return
        }

        val isBurst = isBurstCaptureActive
        if (isBurst) {
            burstCapturedCount++
            callbacks.onBurstProgress(burstCapturedCount)
        }

        val kind = when {
            isBurst -> MediaKind.BURST
            currentMode == CameraMode.PORTRAIT -> MediaKind.PORTRAIT
            else -> MediaKind.JPEG
        }
        scope.launch {
            saveProcessedPhoto(bytes, kind)
        }
    }

    private suspend fun saveProcessedPhoto(bytes: ByteArray, kind: MediaKind) {
        val info = currentCameraInfo
        val mirrorFront = info?.facing == LensFacing.FRONT && settingsState.mirrorFrontCamera
        val watermark = if (settingsState.watermarkEnabled) {
            val focal = "${settingsState.focalLengthMm}mm"
            val ap = info?.referenceSpec?.apertureLabel ?: "f/1.9"
            "$focal · $ap · ISO ${proState.iso}"
        } else {
            null
        }
        val scanDoc = currentMode == CameraMode.MORE && currentSubMode == MoreSubMode.SCAN_DOCUMENT
        val underwater = currentMode == CameraMode.MORE && currentSubMode == MoreSubMode.UNDERWATER
        val portraitBokeh = kind == MediaKind.PORTRAIT
        val activeLog = effectiveLogProfile()
        val applyHdrRollOff = (kind == MediaKind.HDR || (currentMode == CameraMode.PHOTO && isPhotoHdrEnabled)) &&
            settingsState.realisticHdrFusion &&
            activeLog == CameraLogProfile.NONE
        val effectiveFmt = effectivePhotoFormat()
        val (_, residualZoom) = if (info != null) computeHardwareAndResidualZoom(info, zoomRatio) else (1f to 1f)
        val autoLevelDeg = if (settingsState.autoLevelEnabled &&
            abs(captureRollDegSnapshot) >= 0.4f &&
            abs(captureRollDegSnapshot) <= 45f
        ) {
            captureRollDegSnapshot
        } else {
            0f
        }
        val hasPixelTransform = activeFilter != CameraFilter.ORIGINAL ||
            activeLog != CameraLogProfile.NONE ||
            applyHdrRollOff ||
            settingsState.photoAspectRatio != AspectRatioOption.RATIO_4_3 ||
            mirrorFront ||
            !watermark.isNullOrBlank() ||
            scanDoc ||
            underwater ||
            portraitBokeh ||
            residualZoom > 1.02f ||
            abs(autoLevelDeg) >= 0.4f

        val location = if (settingsState.locationTagEnabled) storage.getLastKnownCoarseLocation() else null
        val prefix = when (kind) {
            MediaKind.HDR -> "OPTIC600_HDR"
            MediaKind.NIGHT -> "OPTIC600_NIGHT"
            MediaKind.BURST -> "OPTIC600_BURST"
            MediaKind.PORTRAIT -> "OPTIC600_PORTRAIT"
            else -> "OPTIC600"
        }

        val (finalBytes, mimeType, extension, outKind) = if (isStillReaderHeic && !hasPixelTransform) {
            listOf(bytes, "image/heic", "heic", MediaKind.HEIC)
        } else {
            val processed = ImageProcessingPipeline.postProcessCapturedJpeg(
                rawBytes = bytes,
                filter = activeFilter,
                aspectRatio = settingsState.photoAspectRatio,
                mirrorHorizontal = mirrorFront,
                watermarkText = watermark,
                scanDocumentBoost = scanDoc,
                photoFormat = effectiveFmt,
                digitalZoomScale = residualZoom,
                context = context,
                portraitBokeh = portraitBokeh,
                underwaterBoost = underwater,
                logProfile = activeLog,
                useGpuAcceleration = settingsState.gpuAccelerationEnabled,
                applyRealisticHdrRollOff = applyHdrRollOff,
                fullViewportRatio = fullViewportRatio,
                autoLevelRollDeg = autoLevelDeg
            )
            val resolvedFmt = if (effectiveFmt == PhotoFormatOption.HEIC_HIGH_EFFICIENCY) {
                PhotoFormatOption.WEBP_HIGH
            } else if (effectiveFmt == PhotoFormatOption.RAW_DNG || effectiveFmt == PhotoFormatOption.RAW_PLUS_JPEG) {
                PhotoFormatOption.JPEG_STANDARD
            } else {
                effectiveFmt
            }
            val resolvedKind = when {
                kind == MediaKind.HDR || kind == MediaKind.NIGHT || kind == MediaKind.BURST || kind == MediaKind.PORTRAIT -> kind
                resolvedFmt == PhotoFormatOption.PNG_LOSSLESS -> MediaKind.PNG
                resolvedFmt == PhotoFormatOption.WEBP_LOSSLESS || resolvedFmt == PhotoFormatOption.WEBP_HIGH -> MediaKind.WEBP
                else -> MediaKind.JPEG
            }
            listOf(processed, resolvedFmt.mimeType, resolvedFmt.extension, resolvedKind)
        }

        @Suppress("UNCHECKED_CAST")
        val saved = storage.savePhotoBytes(
            bytes = finalBytes as ByteArray,
            mimeType = mimeType as String,
            extension = extension as String,
            prefix = prefix,
            location = location
        )
        if (saved != null) {
            val resLabel = choosePhotoOutputSize(info).let { "${it.width}×${it.height}" }
            callbacks.onMediaSaved(
                CapturedMediaItem(
                    uri = saved.first,
                    fileName = saved.second,
                    kind = outKind as MediaKind,
                    timestampMs = System.currentTimeMillis(),
                    metadataSummary = "$resLabel · ${effectiveFmt.shortLabel} · ${info?.lensTitle ?: "Camera2"}"
                )
            )
        }
    }

    private fun handleRawImage(image: Image) {
        val timestamp = image.timestamp
        pendingRawImages[timestamp] = image
        tryWritePairedRawDng(timestamp)
    }

    private fun tryWritePairedRawDng(timestamp: Long) {
        val result = pendingRawResults[timestamp] ?: return
        val image = pendingRawImages[timestamp] ?: return
        val chars = currentCharacteristics ?: return
        val info = currentCameraInfo ?: return

        pendingRawResults.remove(timestamp)
        pendingRawImages.remove(timestamp)

        val orientation = computeJpegOrientation(info)
        scope.launch {
            try {
                NightSkyDenoiseEngine.recordRawSensorNoiseSample(image, chars)
                val saved = storage.saveRawDng(chars, result, image, orientation)
                if (saved != null) {
                    callbacks.onMediaSaved(
                        CapturedMediaItem(
                            uri = saved.first,
                            fileName = saved.second,
                            kind = MediaKind.RAW_DNG,
                            timestampMs = System.currentTimeMillis(),
                            metadataSummary = "DNG RAW · ${info.lensTitle}"
                        )
                    )
                }
            } finally {
                image.close()
            }
        }
    }

    private fun clearPendingRawBuffers() {
        pendingRawImages.values.forEach {
            try {
                it.close()
            } catch (_: Exception) {
            }
        }
        pendingRawImages.clear()
        pendingRawResults.clear()
    }

    private fun choosePhotoOutputSize(info: CameraDeviceInfo?): Size {
        if (info == null) return Size(4080, 3060)
        return if (useFullRes) {
            info.fullResPhotoSize
                ?: info.supportedJpegSizes.firstOrNull()
                ?: info.binnedPhotoSize
                ?: Size(1920, 1080)
        } else {
            info.binnedPhotoSize
                ?: info.supportedJpegSizes.firstOrNull()
                ?: Size(1920, 1080)
        }
    }

    private fun chooseSynchronizedVideoPreviewSize(
        info: CameraDeviceInfo,
        targetVideoSize: Size,
        targetFps: Int
    ): Size {
        val candidates = info.supportedPreviewSizes
        if (candidates.isEmpty()) return Size(minOf(targetVideoSize.width, 1920), minOf(targetVideoSize.height, 1080))
        val targetAspect = targetVideoSize.width.toFloat() / targetVideoSize.height.coerceAtLeast(1).toFloat()
        val maxPreviewW = minOf(targetVideoSize.width, 1920)
        val maxPreviewH = minOf(targetVideoSize.height, 1440)

        // Prefer preview streams that match video aspect ratio, stay <= video size & <= 1080p, AND sustain targetFps
        val fpsCapable = candidates.filter { sz ->
            val maxFps = info.supportedPreviewMaxFpsBySize["${sz.width}x${sz.height}"] ?: 60
            sz.width <= maxPreviewW && sz.height <= maxPreviewH && maxFps >= targetFps
        }
        val bounded = fpsCapable.ifEmpty {
            candidates.filter { it.width <= maxPreviewW && it.height <= maxPreviewH }
        }.ifEmpty { candidates }

        return bounded.minByOrNull { sz ->
            val ratio = sz.width.toFloat() / sz.height.coerceAtLeast(1).toFloat()
            // Prefer lightweight 720p preview during 4K or 60fps video to slash TextureView GPU copy overhead by >55%
            // while the recorded video stream stays at full native 4K / 1080p!
            val isHeavyVideo = targetVideoSize.width >= 3840 || targetFps >= 60
            val idealW = if (isHeavyVideo) minOf(maxPreviewW, 1280) else minOf(maxPreviewW, 1440)
            abs(ratio - targetAspect) * 2000f + abs(sz.width - idealW)
        } ?: bounded.first()
    }

    private fun chooseOptimalPreviewSize(info: CameraDeviceInfo, isVideo: Boolean): Size {
        val candidates = info.supportedPreviewSizes
        if (candidates.isEmpty()) return Size(1920, 1080)
        if (isVideo) {
            val targetVideo = activeVideoEncoderConfig?.size ?: resolveVideoOutputSize(info)
            val targetFps = activeVideoEncoderConfig?.targetFps ?: settingsState.videoFps.fps
            return chooseSynchronizedVideoPreviewSize(info, targetVideo, targetFps)
        }
        val captureTarget = choosePhotoOutputSize(info)
        val targetAspect = captureTarget.width.toFloat() / captureTarget.height.coerceAtLeast(1).toFloat()
        return candidates
            .filter { it.width <= 1920 && it.height <= 1440 }
            .minByOrNull { size ->
                val ratio = size.width.toFloat() / size.height.coerceAtLeast(1).toFloat()
                abs(ratio - targetAspect) * 1000f + abs(size.width - 1440)
            } ?: candidates.first()
    }

    private fun computeJpegOrientation(info: CameraDeviceInfo): Int {
        val deviceDeg = when (displayRotation) {
            Surface.ROTATION_0 -> 0
            Surface.ROTATION_90 -> 90
            Surface.ROTATION_180 -> 180
            Surface.ROTATION_270 -> 270
            else -> 0
        }
        return if (info.facing == LensFacing.FRONT) {
            (info.sensorOrientationDeg + deviceDeg) % 360
        } else {
            (info.sensorOrientationDeg - deviceDeg + 360) % 360
        }
    }
}
