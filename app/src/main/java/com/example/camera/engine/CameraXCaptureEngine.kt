package com.example.camera.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.media.MediaActionSound
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.util.Size
import android.view.Surface
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.AspectRatio
import androidx.camera.core.Camera
import androidx.camera.core.CameraFilter as CameraXFilter
import androidx.camera.core.CameraInfo
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.SurfaceOrientedMeteringPointFactory
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionFilter
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.example.camera.model.AspectRatioOption
import com.example.camera.model.CameraDeviceInfo
import com.example.camera.model.CameraFilter
import com.example.camera.model.CameraMode
import com.example.camera.model.CameraSettingsState
import com.example.camera.model.CapturedMediaItem
import com.example.camera.model.FlashMode
import com.example.camera.model.LensFacing
import com.example.camera.model.MediaKind
import com.example.camera.model.PhotoFormatOption
import com.example.camera.processing.ImageProcessingPipeline
import com.example.camera.storage.MediaStoreRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Jetpack CameraX still capture & live viewfinder engine for PHOTO and PORTRAIT modes.
 * Renders onto the app's TextureView SurfaceTexture so AGSL/LUT/EIS transforms and overlays
 * stay identical across CameraX and Camera2 sessions.
 */
class CameraXCaptureEngine(
    private val context: Context,
    private val storage: MediaStoreRepository,
    private val callbacks: CameraEngineCallbacks
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val analysisExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private val captureExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val actionSound = MediaActionSound()

    @Volatile private var shutterSoundLoadedAtMs = 0L
    @Volatile private var lastShutterSoundPlayedMs = 0L

    private var cameraProvider: ProcessCameraProvider? = null
    private var boundCamera: Camera? = null
    private var previewUseCase: Preview? = null
    private var imageCaptureUseCase: ImageCapture? = null
    private var analysisUseCase: ImageAnalysis? = null

    private var surfaceTexture: SurfaceTexture? = null
    private var activeSurface: Surface? = null
    private var lifecycleOwner: LifecycleOwner? = null

    private var currentCameraInfo: CameraDeviceInfo? = null
    private var currentMode: CameraMode = CameraMode.PHOTO
    private var isPhotoHdrEnabled: Boolean = true
    private var activeFilter: CameraFilter = CameraFilter.ORIGINAL
    private var flashMode: FlashMode = FlashMode.OFF
    private var zoomRatio: Float = 1.0f
    private var exposureCompSteps: Int = 0
    private var settingsState: CameraSettingsState = CameraSettingsState()
    private var displayRotation: Int = Surface.ROTATION_0

    @Volatile private var isBound: Boolean = false
    @Volatile private var lastHistogramMs: Long = 0L
    @Volatile private var lastFacePushMs: Long = 0L
    @Volatile private var hadFacesLastFrame: Boolean = false
    private var bindGeneration: Long = 0L

    init {
        scope.launch(Dispatchers.IO) {
            runCatching {
                actionSound.load(MediaActionSound.SHUTTER_CLICK)
                shutterSoundLoadedAtMs = SystemClock.elapsedRealtime()
            }
        }
    }

    fun attachSurfaceTexture(texture: SurfaceTexture, rotation: Int) {
        surfaceTexture = texture
        displayRotation = rotation
    }

    fun detachSurfaceTexture() {
        surfaceTexture = null
        unbindSync()
    }

    fun setLifecycleOwner(owner: LifecycleOwner?) {
        lifecycleOwner = owner
    }

    fun isActive(): Boolean = isBound && boundCamera != null && imageCaptureUseCase != null

    fun bind(
        owner: LifecycleOwner,
        cameraInfo: CameraDeviceInfo,
        mode: CameraMode,
        photoHdr: Boolean,
        filter: CameraFilter,
        flash: FlashMode,
        zoom: Float,
        exposureCompSteps: Int = 0,
        settings: CameraSettingsState,
        rotation: Int,
        onFallbackToCamera2: () -> Unit
    ) {
        lifecycleOwner = owner
        currentCameraInfo = cameraInfo
        currentMode = mode
        isPhotoHdrEnabled = photoHdr
        activeFilter = filter
        flashMode = flash
        zoomRatio = zoom
        this.exposureCompSteps = exposureCompSteps
        settingsState = settings
        displayRotation = rotation

        if (surfaceTexture == null) {
            return
        }

        val generation = ++bindGeneration
        val providerFuture = ProcessCameraProvider.getInstance(context)
        providerFuture.addListener({
            if (generation != bindGeneration || surfaceTexture == null) {
                return@addListener
            }
            try {
                val provider = providerFuture.get()
                cameraProvider = provider
                bindUseCasesOnMain(provider, owner, cameraInfo, onFallbackToCamera2)
            } catch (err: Exception) {
                Log.w(TAG, "CameraX ProcessCameraProvider unavailable; falling back to Camera2", err)
                isBound = false
                onFallbackToCamera2()
            }
        }, ContextCompat.getMainExecutor(context))
    }

    @OptIn(ExperimentalCamera2Interop::class)
    private fun bindUseCasesOnMain(
        provider: ProcessCameraProvider,
        owner: LifecycleOwner,
        cameraInfo: CameraDeviceInfo,
        onFallbackToCamera2: () -> Unit
    ) {
        val st = surfaceTexture ?: return
        try {
            provider.unbindAll()
            activeSurface?.release()
            activeSurface = null

            val targetAspect = when (settingsState.photoAspectRatio) {
                AspectRatioOption.RATIO_16_9,
                AspectRatioOption.RATIO_FULL -> AspectRatio.RATIO_16_9
                AspectRatioOption.RATIO_4_3,
                AspectRatioOption.RATIO_1_1 -> AspectRatio.RATIO_4_3
            }

            val wantRatio = if (targetAspect == AspectRatio.RATIO_16_9) 16f / 9f else 4f / 3f
            val aspectStrategy = if (targetAspect == AspectRatio.RATIO_16_9) {
                AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY
            } else {
                AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY
            }

            val previewSelector = ResolutionSelector.Builder()
                .setAspectRatioStrategy(aspectStrategy)
                .setResolutionStrategy(
                    ResolutionStrategy(
                        if (targetAspect == AspectRatio.RATIO_16_9) Size(1920, 1080) else Size(1440, 1080),
                        ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER
                    )
                )
                .build()

            val captureResolutionSelector = ResolutionSelector.Builder()
                .setAspectRatioStrategy(aspectStrategy)
                .setResolutionStrategy(ResolutionStrategy.HIGHEST_AVAILABLE_STRATEGY)
                .setResolutionFilter(
                    ResolutionFilter { supportedSizes, _ ->
                        val matching = supportedSizes.filter { sz ->
                            val longEdge = maxOf(sz.width, sz.height).toFloat()
                            val shortEdge = minOf(sz.width, sz.height).coerceAtLeast(1).toFloat()
                            kotlin.math.abs((longEdge / shortEdge) - wantRatio) <= 0.08f
                        }
                        val pool = matching.ifEmpty { supportedSizes }
                        pool.sortedByDescending { it.width.toLong() * it.height.toLong() }
                    }
                )
                .build()

            val analysisSelector = ResolutionSelector.Builder()
                .setAspectRatioStrategy(aspectStrategy)
                .setResolutionStrategy(
                    ResolutionStrategy(
                        Size(640, 480),
                        ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER
                    )
                )
                .build()

            val previewBuilder = Preview.Builder()
                .setResolutionSelector(previewSelector)
                .setTargetRotation(displayRotation)

            val activeArrayRect = runCatching {
                val cm = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
                cm.getCameraCharacteristics(cameraInfo.cameraId)
                    .get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
            }.getOrNull()

            Camera2Interop.Extender(previewBuilder).apply {
                setCaptureRequestOption(
                    CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE,
                    if (settingsState.eisEnabled) {
                        CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON
                    } else {
                        CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF
                    }
                )
                setCaptureRequestOption(
                    CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE,
                    if (settingsState.oisEnabled && cameraInfo.hasOisHardwareReported) {
                        CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON
                    } else {
                        CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_OFF
                    }
                )
                val faceMode = when {
                    !settingsState.faceDetectionEnabled || !cameraInfo.supportsFaceDetection ->
                        CaptureRequest.STATISTICS_FACE_DETECT_MODE_OFF
                    cameraInfo.availableFaceDetectModes.contains(CaptureRequest.STATISTICS_FACE_DETECT_MODE_SIMPLE) ->
                        CaptureRequest.STATISTICS_FACE_DETECT_MODE_SIMPLE
                    cameraInfo.availableFaceDetectModes.contains(CaptureRequest.STATISTICS_FACE_DETECT_MODE_FULL) ->
                        CaptureRequest.STATISTICS_FACE_DETECT_MODE_FULL
                    else -> CaptureRequest.STATISTICS_FACE_DETECT_MODE_OFF
                }
                setCaptureRequestOption(CaptureRequest.STATISTICS_FACE_DETECT_MODE, faceMode)
                if (faceMode != CaptureRequest.STATISTICS_FACE_DETECT_MODE_OFF) {
                    setSessionCaptureCallback(object : CameraCaptureSession.CaptureCallback() {
                        override fun onCaptureCompleted(
                            session: CameraCaptureSession,
                            request: CaptureRequest,
                            result: TotalCaptureResult
                        ) {
                            if (!settingsState.faceDetectionEnabled) return
                            val now = SystemClock.elapsedRealtime()
                            if (now - lastFacePushMs < 110L) return
                            lastFacePushMs = now
                            val mapped = mapCamera2FacesToNormalized(
                                faces = result.get(CaptureResult.STATISTICS_FACES),
                                activeArray = activeArrayRect,
                                cropRegion = result.get(CaptureResult.SCALER_CROP_REGION),
                                sensorOrientationDeg = cameraInfo.sensorOrientationDeg,
                                displayRotation = displayRotation,
                                isFrontCamera = cameraInfo.facing == LensFacing.FRONT
                            )
                            if (mapped.isNotEmpty() || hadFacesLastFrame) {
                                hadFacesLastFrame = mapped.isNotEmpty()
                                callbacks.onFacesDetected(mapped)
                            }
                        }
                    })
                }
            }

            val preview = previewBuilder.build()
            preview.setSurfaceProvider(ContextCompat.getMainExecutor(context)) { request ->
                val currentTexture = surfaceTexture
                if (currentTexture == null) {
                    request.willNotProvideSurface()
                    return@setSurfaceProvider
                }
                val res = request.resolution
                currentTexture.setDefaultBufferSize(res.width, res.height)
                callbacks.onPreviewSizeChosen(
                    Size(res.width, res.height),
                    cameraInfo.sensorOrientationDeg,
                    cameraInfo.facing == LensFacing.FRONT
                )
                val surface = Surface(currentTexture)
                activeSurface = surface
                request.provideSurface(surface, ContextCompat.getMainExecutor(context)) {
                    if (activeSurface === surface) {
                        activeSurface = null
                    }
                    surface.release()
                }
            }

            val captureBuilder = ImageCapture.Builder()
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
                .setResolutionSelector(captureResolutionSelector)
                .setTargetRotation(displayRotation)
                .setFlashMode(mapFlashMode(flashMode))
                .setJpegQuality(
                    if (settingsState.photoFormat == PhotoFormatOption.JPEG_MAX) 100 else 98
                )

            val imageCapture = captureBuilder.build()

            val imageAnalysis = ImageAnalysis.Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .setResolutionSelector(analysisSelector)
                .build().also { analysis ->
                    analysis.setAnalyzer(analysisExecutor) { proxy ->
                        processHistogramFrame(proxy)
                    }
                }

            val selector = CameraSelector.Builder()
                .requireLensFacing(
                    if (cameraInfo.facing == LensFacing.FRONT) {
                        CameraSelector.LENS_FACING_FRONT
                    } else {
                        CameraSelector.LENS_FACING_BACK
                    }
                )
                .addCameraFilter(CameraXFilter { availableInfos: List<CameraInfo> ->
                    val exact = availableInfos.filter { info ->
                        runCatching { Camera2CameraInfo.from(info).cameraId == cameraInfo.cameraId }
                            .getOrDefault(false)
                    }
                    exact.ifEmpty { availableInfos }
                })
                .build()

            val camera = provider.bindToLifecycle(
                owner,
                selector,
                preview,
                imageCapture,
                imageAnalysis
            )

            boundCamera = camera
            previewUseCase = preview
            imageCaptureUseCase = imageCapture
            analysisUseCase = imageAnalysis
            isBound = true

            applyLiveControls(
                photoHdr = isPhotoHdrEnabled,
                filter = activeFilter,
                flash = flashMode,
                zoom = zoomRatio,
                exposureCompSteps = exposureCompSteps,
                settings = settingsState,
                rotation = displayRotation
            )
        } catch (err: Exception) {
            Log.w(TAG, "CameraX bindToLifecycle failed for camera ${cameraInfo.cameraId}; falling back to Camera2", err)
            isBound = false
            boundCamera = null
            onFallbackToCamera2()
        }
    }

    fun applyLiveControls(
        photoHdr: Boolean,
        filter: CameraFilter,
        flash: FlashMode,
        zoom: Float,
        exposureCompSteps: Int = this.exposureCompSteps,
        settings: CameraSettingsState,
        rotation: Int
    ) {
        isPhotoHdrEnabled = photoHdr
        activeFilter = filter
        flashMode = flash
        zoomRatio = zoom
        this.exposureCompSteps = exposureCompSteps
        settingsState = settings
        displayRotation = rotation

        imageCaptureUseCase?.flashMode = mapFlashMode(flash)
        imageCaptureUseCase?.targetRotation = rotation

        val cam = boundCamera ?: return
        val zoomState = cam.cameraInfo.zoomState.value
        val hwMin = zoomState?.minZoomRatio ?: 1.0f
        val hwMax = zoomState?.maxZoomRatio ?: 8.0f
        cam.cameraControl.setZoomRatio(zoom.coerceIn(hwMin, hwMax))
        cam.cameraControl.enableTorch(flash == FlashMode.TORCH && cam.cameraInfo.hasFlashUnit())

        val expState = cam.cameraInfo.exposureState
        if (expState.isExposureCompensationSupported) {
            val range = expState.exposureCompensationRange
            val clamped = exposureCompSteps.coerceIn(range.lower, range.upper)
            cam.cameraControl.setExposureCompensationIndex(clamped)
        }
    }

    fun triggerTapToFocus(normX: Float, normY: Float) {
        val cam = boundCamera ?: return
        val point = SurfaceOrientedMeteringPointFactory(1f, 1f).createPoint(
            normX.coerceIn(0f, 1f),
            normY.coerceIn(0f, 1f)
        )
        val action = FocusMeteringAction.Builder(
            point,
            FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE
        )
            .setAutoCancelDuration(4, TimeUnit.SECONDS)
            .build()
        cam.cameraControl.startFocusAndMetering(action)
    }

    fun captureStillPhoto(autoLevelRollDeg: Float = 0f) {
        val capture = imageCaptureUseCase ?: run {
            callbacks.onError("CameraX capture session not ready")
            return
        }
        val camInfo = currentCameraInfo
        val snapshotFilter = activeFilter
        val snapshotMode = currentMode
        val snapshotHdr = isPhotoHdrEnabled
        val snapshotSettings = settingsState
        val snapshotZoom = zoomRatio
        val isFront = camInfo?.facing == LensFacing.FRONT

        callbacks.onCaptureStarted()
        playShutterSoundIfSafe()

        capture.takePicture(
            captureExecutor,
            object : ImageCapture.OnImageCapturedCallback() {
                override fun onCaptureSuccess(image: ImageProxy) {
                    scope.launch {
                        try {
                            val rawCapture = extractRawJpegAndRotation(image)
                            image.close()

                            if (rawCapture == null || rawCapture.first.isEmpty()) {
                                withContext(Dispatchers.Main) {
                                    callbacks.onError("Failed to read CameraX captured photo buffer")
                                }
                                return@launch
                            }
                            val (jpegBytes, rotationDeg) = rawCapture

                            val digitalZoomCrop = computeDigitalZoomCropFactor(
                                camInfo = camInfo,
                                requestedZoom = snapshotZoom
                            )

                            val effectiveFmt = when (snapshotSettings.photoFormat) {
                                PhotoFormatOption.RAW_DNG,
                                PhotoFormatOption.RAW_PLUS_JPEG -> PhotoFormatOption.JPEG_STANDARD
                                else -> snapshotSettings.photoFormat
                            }

                            val finalBytes = ImageProcessingPipeline.postProcessCapturedJpeg(
                                rawBytes = jpegBytes,
                                filter = snapshotFilter,
                                aspectRatio = snapshotSettings.photoAspectRatio,
                                mirrorHorizontal = isFront && snapshotSettings.mirrorFrontCamera,
                                watermarkText = if (snapshotSettings.watermarkEnabled) {
                                    buildWatermarkLabel(camInfo, snapshotMode)
                                } else {
                                    null
                                },
                                scanDocumentBoost = false,
                                photoFormat = effectiveFmt,
                                digitalZoomScale = digitalZoomCrop,
                                context = context,
                                portraitBokeh = snapshotMode == CameraMode.PORTRAIT,
                                useGpuAcceleration = snapshotSettings.gpuAccelerationEnabled,
                                applyRealisticHdrRollOff = snapshotHdr && snapshotSettings.realisticHdrFusion,
                                rotationDegrees = rotationDeg,
                                autoLevelRollDeg = if (snapshotSettings.autoLevelEnabled) autoLevelRollDeg else 0f
                            )

                            val resolvedFmt = if (effectiveFmt == PhotoFormatOption.HEIC_HIGH_EFFICIENCY) {
                                PhotoFormatOption.WEBP_HIGH
                            } else {
                                effectiveFmt
                            }
                            val outMime = resolvedFmt.mimeType
                            val outExt = resolvedFmt.extension

                            val outBounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                            BitmapFactory.decodeByteArray(finalBytes, 0, finalBytes.size, outBounds)

                            val location = if (snapshotSettings.locationTagEnabled) {
                                withContext(Dispatchers.IO) { storage.getLastKnownCoarseLocation() }
                            } else {
                                null
                            }

                            val saved = storage.savePhotoBytes(
                                bytes = finalBytes,
                                mimeType = outMime,
                                extension = outExt,
                                prefix = if (snapshotMode == CameraMode.PORTRAIT) "OPTIC600_PORTRAIT" else "OPTIC600",
                                location = location
                            )

                            withContext(Dispatchers.Main) {
                                if (saved != null) {
                                    val (uri, fileName) = saved
                                    val kind = when {
                                        snapshotMode == CameraMode.PORTRAIT -> MediaKind.PORTRAIT
                                        snapshotHdr -> MediaKind.HDR
                                        else -> when (resolvedFmt) {
                                            PhotoFormatOption.PNG_LOSSLESS -> MediaKind.PNG
                                            PhotoFormatOption.WEBP_LOSSLESS,
                                            PhotoFormatOption.WEBP_HIGH -> MediaKind.WEBP
                                            PhotoFormatOption.HEIC_HIGH_EFFICIENCY -> MediaKind.HEIC
                                            else -> MediaKind.JPEG
                                        }
                                    }
                                    val dimsLabel = if (outBounds.outWidth > 0 && outBounds.outHeight > 0) {
                                        "${outBounds.outWidth}×${outBounds.outHeight}"
                                    } else {
                                        "CameraX"
                                    }
                                    callbacks.onMediaSaved(
                                        CapturedMediaItem(
                                            uri = uri,
                                            fileName = fileName,
                                            kind = kind,
                                            timestampMs = System.currentTimeMillis(),
                                            metadataSummary = "$dimsLabel · ${outExt.uppercase()} · CameraX · ${String.format(java.util.Locale.US, "%.1fx", snapshotZoom)}",
                                            isVideo = false
                                        )
                                    )
                                } else {
                                    callbacks.onError("Failed to save captured photo to MediaStore")
                                }
                            }
                        } catch (err: Exception) {
                            runCatching { image.close() }
                            withContext(Dispatchers.Main) {
                                callbacks.onError("CameraX post-processing failed: ${err.localizedMessage ?: "unknown"}")
                            }
                        }
                    }
                }

                override fun onError(exception: ImageCaptureException) {
                    mainHandler.post {
                        callbacks.onError("CameraX capture failed: ${exception.message ?: exception.imageCaptureError}")
                    }
                }
            }
        )
    }

    fun unbindSync() {
        bindGeneration++
        isBound = false
        val action = Runnable {
            try {
                cameraProvider?.unbindAll()
            } catch (_: Exception) {
            }
            boundCamera = null
            previewUseCase = null
            imageCaptureUseCase = null
            analysisUseCase = null
            activeSurface?.release()
            activeSurface = null
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            action.run()
        } else {
            mainHandler.post(action)
        }
    }

    fun release() {
        unbindSync()
        runCatching { actionSound.release() }
        runCatching { analysisExecutor.shutdown() }
        runCatching { captureExecutor.shutdown() }
    }

    private fun processHistogramFrame(proxy: ImageProxy) {
        try {
            val now = SystemClock.elapsedRealtime()
            if (now - lastHistogramMs < 260L) return
            lastHistogramMs = now
            val yPlane = proxy.planes.firstOrNull() ?: return
            val buffer = yPlane.buffer
            val rowStride = yPlane.rowStride
            val width = proxy.width
            val height = proxy.height
            if (width <= 0 || height <= 0) return

            val bins = FloatArray(64)
            var count = 0
            val stepY = (height / 24).coerceAtLeast(1)
            val stepX = (width / 24).coerceAtLeast(1)
            var y = 0
            while (y < height) {
                var x = 0
                val rowOffset = y * rowStride
                while (x < width) {
                    val idx = rowOffset + x
                    if (idx in 0 until buffer.limit()) {
                        val luma = buffer.get(idx).toInt() and 0xFF
                        bins[(luma * 63) / 255] += 1f
                        count++
                    }
                    x += stepX
                }
                y += stepY
            }
            if (count > 0) {
                val maxBin = bins.maxOrNull()?.coerceAtLeast(1f) ?: 1f
                callbacks.onHistogramUpdated(bins.map { (it / maxBin).coerceIn(0f, 1f) })
            }
        } catch (_: Exception) {
        } finally {
            proxy.close()
        }
    }

    private fun extractRawJpegAndRotation(image: ImageProxy): Pair<ByteArray, Int>? {
        val plane = image.planes.firstOrNull() ?: return null
        val buffer = plane.buffer
        val raw = ByteArray(buffer.remaining())
        buffer.get(raw)
        return raw to image.imageInfo.rotationDegrees
    }

    private fun computeDigitalZoomCropFactor(camInfo: CameraDeviceInfo?, requestedZoom: Float): Float {
        val cam = boundCamera ?: return 1f
        val hwMax = cam.cameraInfo.zoomState.value?.maxZoomRatio
            ?: camInfo?.zoomRatioRange?.endInclusive
            ?: 8f
        return if (requestedZoom > hwMax && hwMax > 0f) {
            (requestedZoom / hwMax).coerceIn(1f, 30f)
        } else {
            1f
        }
    }

    private fun buildWatermarkLabel(camInfo: CameraDeviceInfo?, mode: CameraMode): String {
        val spec = camInfo?.referenceSpec
        val focal = spec?.equivalentFocalMm ?: 23
        val ap = spec?.apertureLabel ?: "f/1.9"
        return "OPTIC 600 · ${focal}mm $ap · ${mode.label}"
    }

    private fun mapFlashMode(mode: FlashMode): Int = when (mode) {
        FlashMode.OFF, FlashMode.TORCH -> ImageCapture.FLASH_MODE_OFF
        FlashMode.AUTO, FlashMode.RED_EYE -> ImageCapture.FLASH_MODE_AUTO
        FlashMode.ON -> ImageCapture.FLASH_MODE_ON
    }

    private fun playShutterSoundIfSafe() {
        if (settingsState.muteAudioAndShutter) return
        val now = SystemClock.elapsedRealtime()
        if (shutterSoundLoadedAtMs == 0L || now - shutterSoundLoadedAtMs < 80L) return
        if (now - lastShutterSoundPlayedMs < 150L) return
        lastShutterSoundPlayedMs = now
        scope.launch(Dispatchers.IO) {
            runCatching { actionSound.play(MediaActionSound.SHUTTER_CLICK) }
        }
    }

    companion object {
        private const val TAG = "CameraXCaptureEngine"
    }
}
