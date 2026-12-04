package com.example.camera.engine

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraConstrainedHighSpeedCaptureSession
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureFailure
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.DynamicRangeProfiles
import android.hardware.camera2.params.MeteringRectangle
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.hardware.camera2.params.TonemapCurve
import android.media.Image
import android.media.ImageReader
import android.media.MediaActionSound
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.util.Range
import android.util.Size
import android.view.Surface
import com.example.camera.model.AspectRatioOption
import com.example.camera.model.CameraDeviceInfo
import com.example.camera.model.CameraFilter
import com.example.camera.model.CameraMode
import com.example.camera.model.CameraSettingsState
import com.example.camera.model.CapturedMediaItem
import com.example.camera.model.FlashMode
import com.example.camera.model.HighSpeedProfileConfig
import com.example.camera.model.LensFacing
import com.example.camera.model.MediaKind
import com.example.camera.model.MeteringMode
import com.example.camera.model.MoreSubMode
import com.example.camera.model.PhotoFormatOption
import com.example.camera.model.ProControlsState
import com.example.camera.model.ProFormatOption
import com.example.camera.model.VideoFormatOption
import com.example.camera.processing.ImageProcessingPipeline
import com.example.camera.storage.MediaStoreRepository
import com.example.camera.storage.VideoOutputTarget
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

interface CameraEngineCallbacks {
    fun onPreviewSizeChosen(size: Size, sensorOrientationDeg: Int, isFront: Boolean)
    fun onHistogramUpdated(bins: List<Float>)
    fun onCaptureStarted()
    fun onMediaSaved(item: CapturedMediaItem)
    fun onBurstProgress(count: Int)
    fun onPanoramaProgress(count: Int)
    fun onProcessingBanner(message: String?)
    fun onRecordingStateChanged(recording: Boolean)
    fun onError(message: String)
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

    @Volatile private var cameraGeneration: Long = 0L
    @Volatile private var isOpeningCamera: Boolean = false
    @Volatile private var openingCameraId: String? = null

    private var backgroundThread: HandlerThread? = null
    private var backgroundHandler: Handler? = null

    @Volatile private var cameraDevice: CameraDevice? = null
    @Volatile private var captureSession: CameraCaptureSession? = null
    private var previewBuilder: CaptureRequest.Builder? = null

    private var surfaceTexture: SurfaceTexture? = null
    private var previewSurface: Surface? = null
    private var jpegReader: ImageReader? = null
    private var rawReader: ImageReader? = null
    private var lumaReader: ImageReader? = null

    private var mediaRecorder: MediaRecorder? = null
    private var activeVideoTarget: VideoOutputTarget? = null
    private var isRecordingVideo = false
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

    private var lastHistogramTimestampMs = 0L

    fun startBackgroundThread() {
        if (backgroundThread != null) return
        backgroundThread = HandlerThread("Optic600CameraThread").also {
            it.start()
            backgroundHandler = Handler(it.looper)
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
            settingsState.videoAspectRatio != settings.videoAspectRatio ||
            settingsState.photoAspectRatio != settings.photoAspectRatio ||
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
            if (isRecordingVideo) {
                stopVideoRecordingInternal(discard = true)
            }
            closeSessionAndReaders()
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
        jpegReader?.close()
        jpegReader = null
        rawReader?.close()
        rawReader = null
        lumaReader?.close()
        lumaReader = null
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

        val previewSize = chooseOptimalPreviewSize(info, isVideo)
        texture.setDefaultBufferSize(previewSize.width, previewSize.height)
        val pSurface = Surface(texture)
        previewSurface = pSurface
        callbacks.onPreviewSizeChosen(
            previewSize,
            info.sensorOrientationDeg,
            info.facing == LensFacing.FRONT
        )

        if (isSlowMo) {
            createHighSpeedPreviewSession(device, pSurface, activeHighSpeedProfile!!, handler, expectedGeneration)
            return
        }

        isSlowMoSession = false
        val outputs = mutableListOf<Surface>(pSurface)
        val effectiveFmt = effectivePhotoFormat()

        if (!isVideo) {
            val photoSize = choosePhotoOutputSize(info)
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
        }

        if (expectedGeneration != cameraGeneration || cameraDevice !== device) {
            closeSessionAndReaders()
            return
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
                    session.setRepeatingRequest(req, null, handler)
                } catch (_: IllegalStateException) {
                } catch (e: Exception) {
                    if (expectedGeneration == cameraGeneration) {
                        callbacks.onError("Preview start failed: ${e.message}")
                    }
                }
            }

            override fun onConfigureFailed(session: CameraCaptureSession) {
                if (expectedGeneration == cameraGeneration) {
                    callbacks.onError("Camera2 session configuration failed")
                }
            }
        }

        val dynamicProfile = resolveDynamicRangeProfile(info, isVideo)

        try {
            val template = if (isVideo) CameraDevice.TEMPLATE_RECORD else CameraDevice.TEMPLATE_PREVIEW
            val builder = device.createCaptureRequest(template).apply {
                addTarget(pSurface)
                lumaReader?.surface?.let { addTarget(it) }
            }
            previewBuilder = builder
            applyCommonRequestSettings(builder, info, isVideo)

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val configs = outputs.map { surface ->
                    OutputConfiguration(surface).apply {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && dynamicProfile != null) {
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

    private fun resolveDynamicRangeProfile(info: CameraDeviceInfo, isVideo: Boolean): Long? {
        if (!isVideo || Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return null
        if (!info.supportsTenBitHdrVideo || info.supportedDynamicRangeProfiles.isEmpty()) return null
        val supported = info.supportedDynamicRangeProfiles
        return when (settingsState.videoFormat) {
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
                session.setRepeatingRequest(builder.build(), null, handler)
            }
        } catch (_: Exception) {
        }
    }

    private fun resolveTargetVideoFpsRange(info: CameraDeviceInfo): Range<Int> {
        val isSlowMoFallback = currentMode == CameraMode.MORE && currentSubMode == MoreSubMode.SLOW_MO
        val desiredFps = if (isSlowMoFallback) 60 else settingsState.videoFps.fps
        val ranges = info.supportedAeFpsRanges
        if (ranges.isEmpty()) return Range(30, 30)
        return if (settingsState.autoFps && !isSlowMoFallback) {
            ranges.firstOrNull { it.lower < it.upper && it.upper == desiredFps }
                ?: ranges.firstOrNull { it.upper <= desiredFps }
                ?: ranges.first()
        } else {
            ranges.firstOrNull { it.lower == desiredFps && it.upper == desiredFps }
                ?: ranges.firstOrNull { it.upper == desiredFps }
                ?: ranges.firstOrNull { it.upper <= desiredFps }
                ?: ranges.last()
        }
    }

    private fun applyCommonRequestSettings(
        builder: CaptureRequest.Builder,
        info: CameraDeviceInfo,
        isVideo: Boolean
    ) {
        // Optical Image Stabilization (real hardware OIS when supported & enabled) + EIS
        val canUseOis = settingsState.oisEnabled && info.hasOisHardwareReported
        builder.set(
            CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE,
            if (canUseOis) {
                CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON
            } else {
                CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_OFF
            }
        )
        builder.set(
            CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE,
            if (isVideo && settingsState.eisEnabled) {
                CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON
            } else {
                CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF
            }
        )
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

        if (isVideo && !isSlowMoSession) {
            builder.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, resolveTargetVideoFpsRange(info))
            builder.set(CaptureRequest.CONTROL_AWB_LOCK, settingsState.lockWhiteBalance)
            if (settingsState.videoFormat == VideoFormatOption.LOG_CINE_10BIT) {
                val modes = currentCharacteristics?.get(CameraCharacteristics.TONEMAP_AVAILABLE_TONE_MAP_MODES)
                if (modes?.contains(CaptureRequest.TONEMAP_MODE_CONTRAST_CURVE) == true) {
                    val flatLogCurve = floatArrayOf(
                        0.0f, 0.04f,
                        0.25f, 0.36f,
                        0.50f, 0.56f,
                        0.75f, 0.78f,
                        1.0f, 0.96f
                    )
                    builder.set(CaptureRequest.TONEMAP_MODE, CaptureRequest.TONEMAP_MODE_CONTRAST_CURVE)
                    builder.set(
                        CaptureRequest.TONEMAP_CURVE,
                        TonemapCurve(flatLogCurve, flatLogCurve, flatLogCurve)
                    )
                }
            }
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

        if (useManualAe) {
            builder.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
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
            val aeMode = when {
                !info.hasFlash || flashMode == FlashMode.OFF || flashMode == FlashMode.TORCH ->
                    CaptureRequest.CONTROL_AE_MODE_ON
                flashMode == FlashMode.AUTO -> CaptureRequest.CONTROL_AE_MODE_ON_AUTO_FLASH
                flashMode == FlashMode.ON -> CaptureRequest.CONTROL_AE_MODE_ON_ALWAYS_FLASH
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

        // Focus
        val isSuperMacro = currentMode == CameraMode.MORE && currentSubMode == MoreSubMode.SUPER_MACRO
        if (currentMode == CameraMode.PRO && !proState.isAutoFocus && info.minFocusDistance > 0f) {
            builder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
            builder.set(
                CaptureRequest.LENS_FOCUS_DISTANCE,
                proState.focusDistance.coerceIn(0f, info.minFocusDistance)
            )
        } else if (isSuperMacro) {
            builder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_MACRO)
        } else {
            val afMode = if (isVideo) {
                CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO
            } else {
                CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE
            }
            builder.set(CaptureRequest.CONTROL_AF_MODE, afMode)
        }

        // White Balance
        if (currentMode == CameraMode.PRO && !proState.isAutoWb && info.supportsManualPostProcessing) {
            builder.set(CaptureRequest.CONTROL_AWB_MODE, CaptureRequest.CONTROL_AWB_MODE_OFF)
            builder.set(
                CaptureRequest.COLOR_CORRECTION_MODE,
                CaptureRequest.COLOR_CORRECTION_MODE_TRANSFORM_MATRIX
            )
            builder.set(
                CaptureRequest.COLOR_CORRECTION_GAINS,
                ImageProcessingPipeline.kelvinToRggbGains(proState.whiteBalanceKelvin)
            )
        } else {
            builder.set(CaptureRequest.CONTROL_AWB_MODE, CaptureRequest.CONTROL_AWB_MODE_AUTO)
        }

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
            session.setRepeatingRequest(builder.build(), null, handler)
        } catch (_: Exception) {
        }
    }

    fun captureStillOrMode() {
        if (isVideoCategory()) {
            toggleVideoRecording()
            return
        }
        when {
            currentMode == CameraMode.NIGHT -> captureMultiFrameMerge(MediaKind.NIGHT, "Merging Night frames...")
            currentMode == CameraMode.PHOTO && isPhotoHdrEnabled ->
                captureMultiFrameMerge(MediaKind.HDR, "Merging HDR frames...")
            currentMode == CameraMode.MORE && currentSubMode == MoreSubMode.PANORAMA -> {
                capturePanoramaStepOrFinish()
            }
            else -> captureSinglePhoto()
        }
    }

    private fun playShutterSoundIfAllowed() {
        if (!settingsState.muteAudioAndShutter) {
            try {
                actionSound.play(MediaActionSound.SHUTTER_CLICK)
            } catch (_: Exception) {
            }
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
                    ) 100.toByte() else 96.toByte()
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
        val lowEv = (evRange.lower / 2).coerceAtLeast(evRange.lower)
        val highEv = (evRange.upper / 2).coerceAtMost(evRange.upper)
        val brackets = if (kind == MediaKind.NIGHT) listOf(0, highEv, highEv) else listOf(lowEv, 0, highEv)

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
                    set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                    set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, ev)
                    set(CaptureRequest.JPEG_ORIENTATION, computeJpegOrientation(info))
                    set(CaptureRequest.JPEG_QUALITY, 92.toByte())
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
        if (isRecordingVideo) {
            stopVideoRecordingInternal(discard = false)
        } else {
            startVideoRecordingInternal()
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

    private fun startVideoRecordingInternal() {
        val device = cameraDevice ?: return
        val info = currentCameraInfo ?: return
        val pSurface = previewSurface ?: return
        val handler = backgroundHandler ?: return

        if (isSlowMoSession) {
            try {
                mediaRecorder?.start()
                isRecordingVideo = true
                callbacks.onRecordingStateChanged(true)
            } catch (e: Exception) {
                callbacks.onError("Slow-mo recording failed: ${e.message}")
                activeVideoTarget?.let { storage.discardVideoOutput(it) }
                activeVideoTarget = null
            }
            return
        }

        val isTimeLapse = currentMode == CameraMode.MORE && currentSubMode == MoreSubMode.TIME_LAPSE
        val targetSize = resolveVideoOutputSize(info)
        val fpsRange = resolveTargetVideoFpsRange(info)
        val targetFps = fpsRange.upper

        val isSlowMoFallback = currentMode == CameraMode.MORE && currentSubMode == MoreSubMode.SLOW_MO
        val isMultiVideo = currentMode == CameraMode.MORE && currentSubMode == MoreSubMode.MULTI_VIDEO
        val prefix = when {
            isSlowMoFallback -> "OPTIC600_SLOMO"
            isTimeLapse -> "OPTIC600_TL"
            isMultiVideo -> "OPTIC600_MULTI"
            settingsState.videoFormat == VideoFormatOption.DOLBY_VISION_HDR -> "OPTIC600_DOLBY_HDR"
            settingsState.videoFormat == VideoFormatOption.LOG_CINE_10BIT -> "OPTIC600_LOG"
            settingsState.videoFormat == VideoFormatOption.AV1_HDR -> "OPTIC600_AV1"
            settingsState.videoFormat == VideoFormatOption.VP9_WEBM -> "OPTIC600_VP9"
            settingsState.videoFormat.isHdr10Bit -> "OPTIC600_HDR10"
            else -> "OPTIC600_VID"
        }

        val useWebm = settingsState.videoFormat == VideoFormatOption.VP9_WEBM &&
            hasVideoEncoder("video/x-vnd.on2.vp9")
        val target = storage.createVideoOutputTarget(
            prefix = prefix,
            mimeType = if (useWebm) "video/webm" else "video/mp4",
            extension = if (useWebm) "webm" else "mp4"
        )
        if (target == null) {
            callbacks.onError("Cannot create MediaStore video output")
            return
        }
        activeVideoTarget = target

        val includeAudio = !settingsState.muteAudioAndShutter && !isTimeLapse
        val recorder = createMediaRecorder(
            videoSize = targetSize,
            fps = targetFps,
            target = target,
            includeAudio = includeAudio,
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
                        session.setRepeatingRequest(builder.build(), null, handler)
                        recorder.start()
                        isRecordingVideo = true
                        callbacks.onRecordingStateChanged(true)
                    } catch (e: Exception) {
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

            val dynamicProfile = resolveDynamicRangeProfile(info, isVideo = true)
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
        val target = activeVideoTarget
        val recorder = mediaRecorder
        isRecordingVideo = false
        callbacks.onRecordingStateChanged(false)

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
                storage.finalizeVideoOutput(target)
                val isSlowMoMode = isSlowMoSession ||
                    (currentMode == CameraMode.MORE && currentSubMode == MoreSubMode.SLOW_MO)
                val isMultiVideoMode = currentMode == CameraMode.MORE && currentSubMode == MoreSubMode.MULTI_VIDEO
                val kind = when {
                    isSlowMoMode -> MediaKind.SLOW_MO
                    settingsState.videoFormat == VideoFormatOption.DOLBY_VISION_HDR -> MediaKind.DOLBY_HDR_VIDEO
                    else -> MediaKind.VIDEO
                }
                val modeTag = when {
                    currentMode == CameraMode.PRO && proState.isVideoMode -> "PRO · "
                    isMultiVideoMode -> "MULTI-VIDEO · "
                    else -> ""
                }
                val meta = if (isSlowMoSession) {
                    activeHighSpeedProfile?.label ?: "Slow-Mo"
                } else if (isSlowMoMode) {
                    "${settingsState.videoResolution.shortLabel} · 60fps Slow-Mo"
                } else {
                    "${modeTag}${settingsState.videoResolution.shortLabel} · ${settingsState.videoFps.fps}fps · ${settingsState.videoFormat.shortLabel} · ${settingsState.videoBitrate.shortLabel}"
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
        }

        if (!discard && cameraDevice != null && surfaceTexture != null) {
            closeSessionAndReaders()
            createCaptureSession(cameraGeneration)
        }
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

        return recorder.apply {
            if (includeAudio) {
                try {
                    setAudioSource(
                        if (settingsState.audioNoiseReduction) {
                            MediaRecorder.AudioSource.VOICE_RECOGNITION
                        } else {
                            MediaRecorder.AudioSource.MIC
                        }
                    )
                } catch (_: Exception) {
                    runCatching { setAudioSource(MediaRecorder.AudioSource.MIC) }
                }
            }
            setVideoSource(MediaRecorder.VideoSource.SURFACE)
            setOutputFormat(
                if (supportsVp9) MediaRecorder.OutputFormat.WEBM else MediaRecorder.OutputFormat.MPEG_4
            )
            setOutputFile(target.fileDescriptor.fileDescriptor)
            setVideoEncoder(
                when {
                    supportsVp9 -> MediaRecorder.VideoEncoder.VP9
                    supportsAv1 && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE ->
                        MediaRecorder.VideoEncoder.AV1
                    useHevc -> MediaRecorder.VideoEncoder.HEVC
                    else -> MediaRecorder.VideoEncoder.H264
                }
            )
            if (useHevc && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                try {
                    val profile = when (fmt) {
                        VideoFormatOption.HDR10_PLUS -> MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10HDR10Plus
                        VideoFormatOption.HDR10_STATIC -> MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10HDR10
                        VideoFormatOption.DOLBY_VISION_HDR,
                        VideoFormatOption.HLG10_HDR,
                        VideoFormatOption.LOG_CINE_10BIT -> MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10
                        else -> MediaCodecInfo.CodecProfileLevel.HEVCProfileMain
                    }
                    setVideoEncodingProfileLevel(profile, MediaCodecInfo.CodecProfileLevel.HEVCMainTierLevel51)
                } catch (_: Exception) {
                }
            } else if (!supportsVp9 && !supportsAv1 && !useHevc && fmt == VideoFormatOption.H264_HIGH &&
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
            ) {
                try {
                    setVideoEncodingProfileLevel(
                        MediaCodecInfo.CodecProfileLevel.AVCProfileHigh,
                        MediaCodecInfo.CodecProfileLevel.AVCLevel51
                    )
                } catch (_: Exception) {
                }
            }

            if (includeAudio) {
                try {
                    setAudioEncoder(
                        if (supportsVp9) MediaRecorder.AudioEncoder.VORBIS else MediaRecorder.AudioEncoder.AAC
                    )
                    setAudioEncodingBitRate(192_000)
                    setAudioSamplingRate(48_000)
                } catch (_: Exception) {
                }
            }

            val bitrateBps = if (settingsState.videoBitrate.bps > 0) {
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
            setVideoEncodingBitRate(bitrateBps)
            setVideoFrameRate(fps)
            if (isTimeLapse) {
                setCaptureRate(2.0)
            }
            setVideoSize(videoSize.width, videoSize.height)
            if (info != null) {
                setOrientationHint(computeJpegOrientation(info))
            }
            prepare()
        }
    }

    private fun handleJpegImage(image: Image) {
        val bytes = try {
            val buffer = image.planes[0].buffer
            ByteArray(buffer.remaining()).also { buffer.get(it) }
        } finally {
            image.close()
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
            callbacks.onProcessingBanner("Processing ${mergeKind.badge}...")
            scope.launch {
                val merged = ImageProcessingPipeline.mergeHdrFrames(
                    framesToMerge,
                    nightBoost = mergeKind == MediaKind.NIGHT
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
        val effectiveFmt = effectivePhotoFormat()
        val (_, residualZoom) = if (info != null) computeHardwareAndResidualZoom(info, zoomRatio) else (1f to 1f)
        val hasPixelTransform = activeFilter != CameraFilter.ORIGINAL ||
            settingsState.photoAspectRatio != AspectRatioOption.RATIO_4_3 ||
            mirrorFront ||
            !watermark.isNullOrBlank() ||
            scanDoc ||
            underwater ||
            portraitBokeh ||
            residualZoom > 1.02f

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
                underwaterBoost = underwater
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

    private fun chooseOptimalPreviewSize(info: CameraDeviceInfo, isVideo: Boolean): Size {
        val candidates = info.supportedPreviewSizes
        if (candidates.isEmpty()) return Size(1920, 1080)
        val targetAspect = if (isVideo) {
            settingsState.videoAspectRatio.ratio
        } else {
            settingsState.photoAspectRatio.ratio
        }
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
