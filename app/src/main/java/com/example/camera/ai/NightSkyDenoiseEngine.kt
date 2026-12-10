package com.example.camera.ai

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.hardware.camera2.CameraCharacteristics
import android.media.Image
import android.os.Build
import android.os.SystemClock
import com.example.camera.model.NightSkyDenoiseMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.nio.FloatBuffer
import java.util.Locale
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

data class RawSensorNoiseProfile(
    val timestampMs: Long,
    val measuredDarkSigma: Float,
    val detectedRawHotPixels: Int,
    val medianDarkNormalized: Float
)

data class NightSkySceneAnalysis(
    val isNightSkyScene: Boolean,
    val darkFraction: Float,
    val upperSkyDarkFraction: Float,
    val deepBlueOrBlackFraction: Float,
    val brightFraction: Float,
    val medianLuma: Float,
    val estimatedLumaNoise: Float,
    val estimatedChromaNoise: Float
)

data class NightSkyDenoiseResult(
    val bitmap: Bitmap,
    val wasApplied: Boolean,
    val isNightSkyDetected: Boolean,
    val starsPreservedCount: Int,
    val hotPixelsRepairedCount: Int,
    val noiseReductionPercent: Int,
    val usedMultiFrame: Boolean,
    val usedRawCalibration: Boolean,
    val hardwareBackend: String,
    val processingTimeMs: Long,
    val summary: String
)

/**
 * AI Night Sky Denoising & Star Preservation engine.
 *
 * Pipeline:
 * 1. Scene analysis & optional RAW sensor dark-noise floor calibration.
 * 2. Multi-frame temporal outlier rejection (when Night/burst frames exist).
 * 3. Impulse hot-pixel & isolated random white-dot repair (protects PSF multi-pixel stars).
 * 4. Astronomical PSF genuine star likelihood map (locks real stars, brightness, color & position).
 * 5. ONNX Neural Detail Restore (NNAPI NPU/GPU when supported, safe CPU fallback) blended outside stars.
 * 6. Star-aware edge-preserving YCbCr bilateral sky & chroma denoiser keeping dark skies natural.
 */
object NightSkyDenoiseEngine {

    private const val DETAIL_MODEL_ASSET = "models/honor_detail_restore_net.onnx"
    private const val MAX_WORKING_EDGE_PX = 3072

    private val sessionMutex = Mutex()
    private val env: OrtEnvironment by lazy { OrtEnvironment.getEnvironment() }

    @Volatile private var nnSession: OrtSession? = null
    @Volatile private var backendName: String = "CPU"
    @Volatile private var latestRawNoiseProfile: RawSensorNoiseProfile? = null

    /**
     * Records measured dark noise variance & isolated hot pixels from a 16-bit Camera2 RAW_SENSOR image
     * when RAW or RAW+JPG capture is enabled, calibrating spatial thresholds to the actual sensor.
     */
    fun recordRawSensorNoiseSample(
        rawImage: Image,
        characteristics: CameraCharacteristics
    ): RawSensorNoiseProfile? {
        return runCatching {
            val plane = rawImage.planes.firstOrNull() ?: return null
            val w = rawImage.width
            val h = rawImage.height
            if (w < 16 || h < 16) return null

            val blackLevel = characteristics.get(CameraCharacteristics.SENSOR_BLACK_LEVEL_PATTERN)
                ?.let { pat -> (0 until 4).map { pat.getOffsetForIndex(it % 2, it / 2) }.average().toFloat() }
                ?: 64f
            val whiteLevel = (characteristics.get(CameraCharacteristics.SENSOR_INFO_WHITE_LEVEL) ?: 1023)
                .toFloat().coerceAtLeast(blackLevel + 100f)
            val span = (whiteLevel - blackLevel).coerceAtLeast(1f)

            val buf = plane.buffer.duplicate()
            val rowStride = plane.rowStride
            val darkDiffs = ArrayList<Float>(1024)
            var darkSum = 0.0
            var darkCount = 0
            var rawHotCount = 0

            val stepY = max(4, h / 64)
            val stepX = max(4, w / 64)
            val topHalfLimit = (h * 0.6f).toInt().coerceIn(8, h - 4)

            for (y in 4 until topHalfLimit step stepY) {
                val rowBase = y * rowStride
                for (x in 4 until (w - 4) step stepX) {
                    val off = rowBase + x * 2
                    val nOff = (y + 2) * rowStride + x * 2
                    val eOff = rowBase + (x + 2) * 2
                    if (nOff + 1 >= buf.limit() || eOff + 1 >= buf.limit()) continue

                    val cVal = ((buf.get(off).toInt() and 0xFF) or ((buf.get(off + 1).toInt() and 0xFF) shl 8))
                    val nVal = ((buf.get(nOff).toInt() and 0xFF) or ((buf.get(nOff + 1).toInt() and 0xFF) shl 8))
                    val eVal = ((buf.get(eOff).toInt() and 0xFF) or ((buf.get(eOff + 1).toInt() and 0xFF) shl 8))

                    val nc = ((cVal - blackLevel) / span).coerceIn(0f, 1f)
                    val nn = ((nVal - blackLevel) / span).coerceIn(0f, 1f)
                    val ne = ((eVal - blackLevel) / span).coerceIn(0f, 1f)

                    if (nn < 0.14f && ne < 0.14f) {
                        val nbAvg = 0.5f * (nn + ne)
                        if (nc - nbAvg > 0.16f && abs(nn - ne) < 0.04f) {
                            rawHotCount++
                        } else if (nc < 0.18f) {
                            darkDiffs.add(abs(nc - nn))
                            darkSum += nc
                            darkCount++
                        }
                    }
                }
            }

            val sigma = if (darkDiffs.isNotEmpty()) {
                darkDiffs.sort()
                (darkDiffs[darkDiffs.size / 2] * 1.4826f).coerceIn(0.01f, 0.12f)
            } else {
                0.025f
            }
            val profile = RawSensorNoiseProfile(
                timestampMs = System.currentTimeMillis(),
                measuredDarkSigma = sigma,
                detectedRawHotPixels = rawHotCount,
                medianDarkNormalized = if (darkCount > 0) (darkSum / darkCount).toFloat() else 0.04f
            )
            latestRawNoiseProfile = profile
            profile
        }.getOrNull()
    }

    private fun safeMaxEdgePx(defaultMax: Int, lowHeapMax: Int): Int {
        val maxMem = Runtime.getRuntime().maxMemory()
        return if (maxMem in 1L..268_435_456L) lowHeapMax else defaultMax
    }

    /**
     * Performs star-preserving temporal fusion across multiple Night/Long-Exposure frames
     * before spatial denoising, removing single-frame random white/color spikes while keeping persistent stars.
     * Decodes one bitmap at a time and recycles immediately to prevent OutOfMemoryError on 192MB heaps.
     */
    suspend fun mergeMultiFrameNightSkyBytes(
        frameBytesList: List<ByteArray>,
        nightSkyMode: NightSkyDenoiseMode
    ): ByteArray? = withContext(Dispatchers.Default) {
        if (frameBytesList.size <= 1 || nightSkyMode == NightSkyDenoiseMode.OFF) return@withContext null

        try {
            val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(frameBytesList.first(), 0, frameBytesList.first().size, boundsOpts)
            val maxDim = maxOf(boundsOpts.outWidth, boundsOpts.outHeight)
            val maxEdgeLimit = safeMaxEdgePx(defaultMax = 2560, lowHeapMax = 1600)
            var sampleSize = 1
            while (maxDim / sampleSize > maxEdgeLimit) {
                sampleSize *= 2
            }

            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }

            var refW = 0
            var refH = 0
            val framePixelsList = ArrayList<IntArray>(frameBytesList.size)

            for (bytes in frameBytesList) {
                val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts) ?: continue
                try {
                    if (refW == 0) {
                        refW = bmp.width
                        refH = bmp.height
                    }
                    if (bmp.width == refW && bmp.height == refH) {
                        val arr = IntArray(refW * refH)
                        bmp.getPixels(arr, 0, refW, 0, 0, refW, refH)
                        framePixelsList.add(arr)
                    }
                } finally {
                    if (!bmp.isRecycled) bmp.recycle()
                }
            }

            if (framePixelsList.size < 2 || refW < 8 || refH < 8) {
                return@withContext null
            }

            val frames = framePixelsList.toTypedArray()
            framePixelsList.clear()

            val analysis = analyzeNightSkyScene(frames[0], refW, refH)
            if (nightSkyMode == NightSkyDenoiseMode.AUTO && !analysis.isNightSkyScene) {
                return@withContext null
            }

            val merged = mergeMultiFrameNightPixels(frames, refW, refH)
            val outBmp = Bitmap.createBitmap(refW, refH, Bitmap.Config.ARGB_8888)
            try {
                outBmp.setPixels(merged, 0, refW, 0, 0, refW, refH)
                val baos = ByteArrayOutputStream()
                outBmp.compress(Bitmap.CompressFormat.JPEG, 96, baos)
                baos.toByteArray()
            } finally {
                if (!outBmp.isRecycled) outBmp.recycle()
            }
        } catch (_: OutOfMemoryError) {
            null
        }
    }

    suspend fun denoiseNightSkyBitmap(
        context: Context,
        sourceBitmap: Bitmap,
        mode: NightSkyDenoiseMode,
        isNightModeCapture: Boolean = false
    ): Result<NightSkyDenoiseResult> = withContext(Dispatchers.Default) {
        runCatching {
            val startMs = SystemClock.elapsedRealtime()
            if (mode == NightSkyDenoiseMode.OFF) {
                return@runCatching NightSkyDenoiseResult(
                    bitmap = sourceBitmap,
                    wasApplied = false,
                    isNightSkyDetected = false,
                    starsPreservedCount = 0,
                    hotPixelsRepairedCount = 0,
                    noiseReductionPercent = 0,
                    usedMultiFrame = false,
                    usedRawCalibration = false,
                    hardwareBackend = "Bypassed",
                    processingTimeMs = 1L,
                    summary = "AI Night Sky Denoise Off"
                )
            }

            val maxWorking = safeMaxEdgePx(defaultMax = MAX_WORKING_EDGE_PX, lowHeapMax = 1920)
            val workingInput = constrainMaxEdge(sourceBitmap, maxWorking)
            val w = workingInput.width
            val h = workingInput.height
            val pixels = IntArray(w * h)
            workingInput.getPixels(pixels, 0, w, 0, 0, w, h)

            val analysis = analyzeNightSkyScene(pixels, w, h)
            val shouldRun = when (mode) {
                NightSkyDenoiseMode.ON -> true
                NightSkyDenoiseMode.AUTO ->
                    analysis.isNightSkyScene || (isNightModeCapture && analysis.darkFraction >= 0.14f)
                NightSkyDenoiseMode.OFF -> false
            }

            if (!shouldRun) {
                if (workingInput !== sourceBitmap && !workingInput.isRecycled) {
                    workingInput.recycle()
                }
                val elapsed = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(1L)
                return@runCatching NightSkyDenoiseResult(
                    bitmap = sourceBitmap,
                    wasApplied = false,
                    isNightSkyDetected = false,
                    starsPreservedCount = 0,
                    hotPixelsRepairedCount = 0,
                    noiseReductionPercent = 0,
                    usedMultiFrame = false,
                    usedRawCalibration = false,
                    hardwareBackend = "Auto-Skipped",
                    processingTimeMs = elapsed,
                    summary = "Daylight / bright scene (${elapsed}ms)"
                )
            }

            val recentRaw = latestRawNoiseProfile?.takeIf {
                (System.currentTimeMillis() - it.timestampMs) <= 20_000L
            }

            ensureSessionLoaded(context.applicationContext)
            val neuralReference = runTiledNeuralDenoiseIfAvailable(pixels, w, h)

            val processStats = processNightSkyPixels(
                pixels = pixels,
                width = w,
                height = h,
                neuralReferencePixels = neuralReference,
                rawNoiseProfile = recentRaw,
                aggressiveSkyClean = (mode == NightSkyDenoiseMode.ON || analysis.isNightSkyScene)
            )

            val outBmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            outBmp.setPixels(processStats.outputPixels, 0, w, 0, 0, w, h)
            if (workingInput !== sourceBitmap && !workingInput.isRecycled) {
                workingInput.recycle()
            }

            val elapsed = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(1L)
            val activeBackend = if (neuralReference != null) backendName else "CPU Fallback"
            val summary = buildString {
                append("AI Night Sky Denoise ($activeBackend)")
                append(" · ${processStats.starsPreservedCount} stars preserved")
                if (processStats.hotPixelsRepairedCount > 0) {
                    append(" · ${processStats.hotPixelsRepairedCount} hot px fixed")
                }
                if (recentRaw != null) {
                    append(" · RAW calibrated")
                }
                append(" · -${processStats.noiseReductionPercent}% sky noise (${elapsed}ms)")
            }

            NightSkyDenoiseResult(
                bitmap = outBmp,
                wasApplied = true,
                isNightSkyDetected = analysis.isNightSkyScene,
                starsPreservedCount = processStats.starsPreservedCount,
                hotPixelsRepairedCount = processStats.hotPixelsRepairedCount,
                noiseReductionPercent = processStats.noiseReductionPercent,
                usedMultiFrame = isNightModeCapture,
                usedRawCalibration = recentRaw != null,
                hardwareBackend = activeBackend,
                processingTimeMs = elapsed,
                summary = summary
            )
        }
    }

    private suspend fun ensureSessionLoaded(appContext: Context) {
        if (nnSession != null) return
        sessionMutex.withLock {
            if (nnSession != null) return
            val loaded = runCatching {
                val modelBytes = appContext.assets.open(DETAIL_MODEL_ASSET).use { it.readBytes() }
                // Try NNAPI (GPU/NPU acceleration) on Android 10+; fall back seamlessly to optimized multi-thread CPU
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    runCatching {
                        val nnapiOpts = OrtSession.SessionOptions().apply {
                            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                            addNnapi()
                        }
                        val sess = env.createSession(modelBytes, nnapiOpts)
                        backendName = "NNAPI GPU/NPU"
                        sess
                    }.getOrNull()
                } else {
                    null
                } ?: run {
                    val cpuOpts = OrtSession.SessionOptions().apply {
                        setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                        setIntraOpNumThreads(Runtime.getRuntime().availableProcessors().coerceIn(2, 4))
                    }
                    backendName = "CPU-ONNX"
                    env.createSession(modelBytes, cpuOpts)
                }
            }.getOrNull()
            nnSession = loaded
        }
    }

    private fun runTiledNeuralDenoiseIfAvailable(
        pixels: IntArray,
        w: Int,
        h: Int
    ): IntArray? {
        val session = nnSession ?: return null
        return runCatching {
            val tileSize = 256
            val overlap = 12
            val step = tileSize - overlap * 2

            val stripCapacity = w * tileSize
            val stripR = FloatArray(stripCapacity)
            val stripG = FloatArray(stripCapacity)
            val stripB = FloatArray(stripCapacity)
            val stripW = FloatArray(stripCapacity)
            val outPixels = IntArray(w * h)

            var y0 = 0
            while (y0 < h) {
                val y1 = min(h, y0 + tileSize)
                val th = y1 - y0
                var x0 = 0
                while (x0 < w) {
                    val x1 = min(w, x0 + tileSize)
                    val tw = x1 - x0

                    val plane = tw * th
                    val nchw = FloatArray(plane * 3)
                    for (ty in 0 until th) {
                        val rowOff = (y0 + ty) * w + x0
                        val outOff = ty * tw
                        for (tx in 0 until tw) {
                            val px = pixels[rowOff + tx]
                            val idx = outOff + tx
                            nchw[idx] = ((px ushr 16) and 0xFF) / 255f
                            nchw[plane + idx] = ((px ushr 8) and 0xFF) / 255f
                            nchw[plane * 2 + idx] = (px and 0xFF) / 255f
                        }
                    }

                    val tensor = OnnxTensor.createTensor(
                        env,
                        FloatBuffer.wrap(nchw),
                        longArrayOf(1L, 3L, th.toLong(), tw.toLong())
                    )
                    val tileOut = tensor.use { inp ->
                        session.run(mapOf("input" to inp)).use { out ->
                            val fb = (out[0] as OnnxTensor).floatBuffer
                            FloatArray(fb.remaining()).also { fb.get(it) }
                        }
                    }

                    for (ty in 0 until th) {
                        val wy = featherWeight(ty, th, y0 > 0, y1 < h, overlap)
                        val stripRow = ty * w
                        val srcRow = ty * tw
                        for (tx in 0 until tw) {
                            val wx = featherWeight(tx, tw, x0 > 0, x1 < w, overlap)
                            val wt = wx * wy
                            val sIdx = stripRow + x0 + tx
                            val tIdx = srcRow + tx
                            stripR[sIdx] += tileOut[tIdx] * wt
                            stripG[sIdx] += tileOut[plane + tIdx] * wt
                            stripB[sIdx] += tileOut[plane * 2 + tIdx] * wt
                            stripW[sIdx] += wt
                        }
                    }
                    if (x1 >= w) break
                    x0 += step
                }

                val doneRows = if (y1 >= h) th else step
                for (ty in 0 until doneRows) {
                    val dstRow = (y0 + ty) * w
                    val stripRow = ty * w
                    for (x in 0 until w) {
                        val sIdx = stripRow + x
                        val invW = if (stripW[sIdx] > 1e-6f) 1f / stripW[sIdx] else 1f
                        val r = (stripR[sIdx] * invW * 255f + 0.5f).toInt().coerceIn(0, 255)
                        val g = (stripG[sIdx] * invW * 255f + 0.5f).toInt().coerceIn(0, 255)
                        val b = (stripB[sIdx] * invW * 255f + 0.5f).toInt().coerceIn(0, 255)
                        outPixels[dstRow + x] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                    }
                }

                if (y1 >= h) break
                val carryRows = th - step
                if (carryRows > 0) {
                    val srcStart = step * w
                    val copyCount = carryRows * w
                    System.arraycopy(stripR, srcStart, stripR, 0, copyCount)
                    System.arraycopy(stripG, srcStart, stripG, 0, copyCount)
                    System.arraycopy(stripB, srcStart, stripB, 0, copyCount)
                    System.arraycopy(stripW, srcStart, stripW, 0, copyCount)
                    stripR.fill(0f, copyCount, stripCapacity)
                    stripG.fill(0f, copyCount, stripCapacity)
                    stripB.fill(0f, copyCount, stripCapacity)
                    stripW.fill(0f, copyCount, stripCapacity)
                } else {
                    stripR.fill(0f)
                    stripG.fill(0f)
                    stripB.fill(0f)
                    stripW.fill(0f)
                }
                y0 += step
            }

            outPixels
        }.getOrNull()
    }

    internal data class PixelDenoiseOutput(
        val outputPixels: IntArray,
        val starsPreservedCount: Int,
        val hotPixelsRepairedCount: Int,
        val noiseReductionPercent: Int
    )

    internal fun analyzeNightSkyScene(
        pixels: IntArray,
        width: Int,
        height: Int
    ): NightSkySceneAnalysis {
        val n = width * height
        if (n == 0 || width < 4 || height < 4) {
            return NightSkySceneAnalysis(false, 0f, 0f, 0f, 0f, 0f, 0f, 0f)
        }
        val step = max(1, min(width, height) / 140)
        val lumaSamples = ArrayList<Float>(4096)
        val darkDiffSamples = ArrayList<Float>(2048)
        val darkChromaDiffSamples = ArrayList<Float>(2048)

        var totalSamples = 0
        var darkCount = 0
        var brightCount = 0
        var deepBlueOrBlackCount = 0
        var upperTotal = 0
        var upperDark = 0
        val upperLimit = (height * 0.58f).toInt()
        val inv255 = 1f / 255f

        for (y in 1 until (height - 1) step step) {
            val rowOff = y * width
            for (x in 1 until (width - 1) step step) {
                val px = pixels[rowOff + x]
                val r = ((px ushr 16) and 0xFF) * inv255
                val g = ((px ushr 8) and 0xFF) * inv255
                val b = (px and 0xFF) * inv255
                val lum = 0.2126f * r + 0.7152f * g + 0.0722f * b
                lumaSamples.add(lum)
                totalSamples++

                if (lum < 0.20f) darkCount++
                if (lum > 0.65f) brightCount++
                if (lum < 0.24f && b >= r * 0.80f) deepBlueOrBlackCount++

                if (y < upperLimit) {
                    upperTotal++
                    if (lum < 0.22f) upperDark++
                }

                if (lum < 0.24f) {
                    val nxPx = pixels[rowOff + x + 1]
                    val nr = ((nxPx ushr 16) and 0xFF) * inv255
                    val ng = ((nxPx ushr 8) and 0xFF) * inv255
                    val nb = (nxPx and 0xFF) * inv255
                    val nLum = 0.2126f * nr + 0.7152f * ng + 0.0722f * nb
                    darkDiffSamples.add(abs(lum - nLum))

                    val cb1 = -0.168736f * r - 0.331264f * g + 0.5f * b
                    val cr1 = 0.5f * r - 0.418688f * g - 0.081312f * b
                    val cb2 = -0.168736f * nr - 0.331264f * ng + 0.5f * nb
                    val cr2 = 0.5f * nr - 0.418688f * ng - 0.081312f * nb
                    darkChromaDiffSamples.add(0.5f * (abs(cb1 - cb2) + abs(cr1 - cr2)))
                }
            }
        }

        if (totalSamples == 0) {
            return NightSkySceneAnalysis(false, 0f, 0f, 0f, 0f, 0f, 0f, 0f)
        }
        lumaSamples.sort()
        val medianLuma = lumaSamples[lumaSamples.size / 2]
        val darkFraction = darkCount.toFloat() / totalSamples
        val upperSkyDarkFraction = if (upperTotal > 0) upperDark.toFloat() / upperTotal else darkFraction
        val deepBlueOrBlackFraction = deepBlueOrBlackCount.toFloat() / totalSamples
        val brightFraction = brightCount.toFloat() / totalSamples

        val estLumaNoise = if (darkDiffSamples.isNotEmpty()) {
            darkDiffSamples.sort()
            (darkDiffSamples[darkDiffSamples.size / 2] * 1.4826f).coerceIn(0.004f, 0.14f)
        } else {
            0.012f
        }
        val estChromaNoise = if (darkChromaDiffSamples.isNotEmpty()) {
            darkChromaDiffSamples.sort()
            (darkChromaDiffSamples[darkChromaDiffSamples.size / 2] * 1.4826f).coerceIn(0.004f, 0.14f)
        } else {
            0.012f
        }

        val isNightSky = (darkFraction >= 0.36f && medianLuma < 0.25f && brightFraction < 0.25f) ||
            (upperSkyDarkFraction >= 0.46f && deepBlueOrBlackFraction >= 0.32f && medianLuma < 0.28f)

        return NightSkySceneAnalysis(
            isNightSkyScene = isNightSky,
            darkFraction = darkFraction,
            upperSkyDarkFraction = upperSkyDarkFraction,
            deepBlueOrBlackFraction = deepBlueOrBlackFraction,
            brightFraction = brightFraction,
            medianLuma = medianLuma,
            estimatedLumaNoise = estLumaNoise,
            estimatedChromaNoise = estChromaNoise
        )
    }

    /**
     * Temporal Night Sky fusion across aligned frames without duplicating full-resolution FloatArrays.
     * Preserves consistent astronomical point sources present in >=2 frames while rejecting
     * transient single-frame white sensor noise spikes & high-ISO shot noise.
     */
    internal fun mergeMultiFrameNightPixels(
        frames: Array<IntArray>,
        width: Int,
        height: Int
    ): IntArray {
        val count = frames.size
        val n = width * height
        if (count == 0 || n == 0) return IntArray(0)
        if (count == 1) return frames[0].copyOf()

        val inv255 = 1f / 255f
        val ds = if (width >= 64 && height >= 64) 4 else 1
        val dw = (width / ds).coerceAtLeast(1)
        val dh = (height / ds).coerceAtLeast(1)

        fun buildThumbLuma(pxArr: IntArray): FloatArray {
            val out = FloatArray(dw * dh)
            for (ty in 0 until dh) {
                val sy = (ty * ds).coerceAtMost(height - 1)
                val srcRow = sy * width
                val dstRow = ty * dw
                for (tx in 0 until dw) {
                    val sx = (tx * ds).coerceAtMost(width - 1)
                    val px = pxArr[srcRow + sx]
                    val r = ((px ushr 16) and 0xFF) * inv255
                    val g = ((px ushr 8) and 0xFF) * inv255
                    val b = (px and 0xFF) * inv255
                    out[dstRow + tx] = 0.2126f * r + 0.7152f * g + 0.0722f * b
                }
            }
            return out
        }

        val shiftX = IntArray(count)
        val shiftY = IntArray(count)
        val refThumb = buildThumbLuma(frames[0])
        val scaledMaxShift = max(1, 6 / ds)
        for (f in 1 until count) {
            val movThumb = buildThumbLuma(frames[f])
            val (tdx, tdy) = findNightAlignmentShift(refThumb, movThumb, dw, dh, maxShift = scaledMaxShift)
            shiftX[f] = tdx * ds
            shiftY[f] = tdy * ds
        }

        val outPixels = IntArray(n)
        val valsY = FloatArray(count)
        val valsR = FloatArray(count)
        val valsG = FloatArray(count)
        val valsB = FloatArray(count)

        for (y in 0 until height) {
            val rowBase = y * width
            for (x in 0 until width) {
                val outIdx = rowBase + x
                for (f in 0 until count) {
                    val sy = (y + shiftY[f]).coerceIn(0, height - 1)
                    val sx = (x + shiftX[f]).coerceIn(0, width - 1)
                    val px = frames[f][sy * width + sx]
                    val r = ((px ushr 16) and 0xFF) * inv255
                    val g = ((px ushr 8) and 0xFF) * inv255
                    val b = (px and 0xFF) * inv255
                    valsR[f] = r
                    valsG[f] = g
                    valsB[f] = b
                    valsY[f] = 0.2126f * r + 0.7152f * g + 0.0722f * b
                }

                // Copy & sort Y for median without mutating parallel RGB arrays
                val sortedY = valsY.copyOf()
                sortedY.sort()
                val medY = sortedY[count / 2]

                var sumR = 0f
                var sumG = 0f
                var sumB = 0f
                var sumW = 0f
                for (f in 0 until count) {
                    val diff = abs(valsY[f] - medY)
                    val w = if (diff > 0.08f && medY < 0.22f) {
                        0.02f
                    } else {
                        exp(-(diff * diff) / (2f * 0.045f * 0.045f)).coerceAtLeast(0.05f)
                    }
                    sumR += valsR[f] * w
                    sumG += valsG[f] * w
                    sumB += valsB[f] * w
                    sumW += w
                }
                val r = (sumR / sumW * 255f + 0.5f).toInt().coerceIn(0, 255)
                val g = (sumG / sumW * 255f + 0.5f).toInt().coerceIn(0, 255)
                val b = (sumB / sumW * 255f + 0.5f).toInt().coerceIn(0, 255)
                outPixels[outIdx] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        return outPixels
    }

    /**
     * Core Night Sky Denoising + Star Preservation + Hot Pixel Correction pixel processor.
     * Optimized for low memory footprint on 192MB heaps and directly testable on JVM.
     */
    internal fun processNightSkyPixels(
        pixels: IntArray,
        width: Int,
        height: Int,
        neuralReferencePixels: IntArray? = null,
        rawNoiseProfile: RawSensorNoiseProfile? = null,
        aggressiveSkyClean: Boolean = true
    ): PixelDenoiseOutput {
        val n = width * height
        if (n == 0 || width < 5 || height < 5) {
            return PixelDenoiseOutput(pixels.copyOf(), 0, 0, 0)
        }

        val inv255 = 1f / 255f
        val rBuf = FloatArray(n)
        val gBuf = FloatArray(n)
        val bBuf = FloatArray(n)
        val yBuf = FloatArray(n)

        for (i in 0 until n) {
            val px = pixels[i]
            val r = ((px ushr 16) and 0xFF) * inv255
            val g = ((px ushr 8) and 0xFF) * inv255
            val b = (px and 0xFF) * inv255
            rBuf[i] = r
            gBuf[i] = g
            bBuf[i] = b
            yBuf[i] = 0.2126f * r + 0.7152f * g + 0.0722f * b
        }

        val sceneStats = analyzeNightSkyScene(pixels, width, height)
        val baseNoiseSigma = max(
            sceneStats.estimatedLumaNoise,
            rawNoiseProfile?.measuredDarkSigma ?: 0.018f
        ).coerceIn(0.014f, 0.14f)

        val beforeSkyVar = measureDarkSkyRoughness(yBuf, width, height)

        // Step 1: Hot pixel & single-pixel random white/color dot correction
        // Uses compact sparse patch lists instead of copying 4 full-resolution FloatArrays.
        val hotFixedCount = repairHotPixelsAndWhiteSpecks(
            rBuf = rBuf,
            gBuf = gBuf,
            bBuf = bBuf,
            yBuf = yBuf,
            w = width,
            h = height,
            noiseSigma = baseNoiseSigma
        )

        // Step 2: Detect genuine multi-pixel astronomical point sources (stars) & build protection mask [0..1]
        val (starMap, starCount) = computeStarLikelihoodMap(
            yBuf = yBuf,
            w = width,
            h = height,
            noiseSigma = baseNoiseSigma
        )

        // Step 3: Blend optional ONNX neural denoise strictly outside stars and bright architectural edges
        if (neuralReferencePixels != null && neuralReferencePixels.size == n) {
            for (i in 0 until n) {
                val starProt = starMap[i]
                if (starProt >= 0.72f) continue
                val origY = yBuf[i]
                val skyWeight = (1f - ((origY - 0.10f) / 0.30f).coerceIn(0f, 0.85f))
                val blend = (1f - starProt) * skyWeight * 0.55f
                if (blend <= 0.02f) continue

                val nnPx = neuralReferencePixels[i]
                val nr = ((nnPx ushr 16) and 0xFF) * inv255
                val ng = ((nnPx ushr 8) and 0xFF) * inv255
                val nb = (nnPx and 0xFF) * inv255

                rBuf[i] = rBuf[i] * (1f - blend) + nr * blend
                gBuf[i] = gBuf[i] * (1f - blend) + ng * blend
                bBuf[i] = bBuf[i] * (1f - blend) + nb * blend
                yBuf[i] = 0.2126f * rBuf[i] + 0.7152f * gBuf[i] + 0.0722f * bBuf[i]
            }
        }

        // Step 4: Edge-preserving star-aware YCbCr sky denoising (reuses rBuf/gBuf in place for Cb/Cr)
        val outPixels = applyStarAwareSkyBilateral(
            origPixels = pixels,
            rBuf = rBuf,
            gBuf = gBuf,
            bBuf = bBuf,
            yBuf = yBuf,
            starMap = starMap,
            w = width,
            h = height,
            noiseSigma = baseNoiseSigma,
            chromaSigma = max(sceneStats.estimatedChromaNoise, baseNoiseSigma * 1.15f),
            aggressive = aggressiveSkyClean
        )

        val afterSkyVar = measureDarkSkyRoughnessFromArgb(outPixels, width, height)
        val reductionPct = if (beforeSkyVar > 1e-6f) {
            (((beforeSkyVar - afterSkyVar) / beforeSkyVar) * 100f).toInt().coerceIn(0, 99)
        } else {
            0
        }

        return PixelDenoiseOutput(
            outputPixels = outPixels,
            starsPreservedCount = starCount,
            hotPixelsRepairedCount = hotFixedCount,
            noiseReductionPercent = reductionPct
        )
    }

    private fun repairHotPixelsAndWhiteSpecks(
        rBuf: FloatArray,
        gBuf: FloatArray,
        bBuf: FloatArray,
        yBuf: FloatArray,
        w: Int,
        h: Int,
        noiseSigma: Float
    ): Int {
        var cap = 256
        var fixCount = 0
        var fixIdx = IntArray(cap)
        var fixR = FloatArray(cap)
        var fixG = FloatArray(cap)
        var fixB = FloatArray(cap)

        val nbY = FloatArray(8)
        val nbR = FloatArray(8)
        val nbG = FloatArray(8)
        val nbB = FloatArray(8)
        val impulseThreshold = max(0.055f, noiseSigma * 2.4f)
        val colorHotThreshold = max(0.11f, noiseSigma * 3.2f)

        for (y in 1 until h - 1) {
            val ym1 = (y - 1) * w
            val y0 = y * w
            val yp1 = (y + 1) * w
            for (x in 1 until w - 1) {
                val idx = y0 + x
                val cY = yBuf[idx]
                val cR = rBuf[idx]
                val cG = gBuf[idx]
                val cB = bBuf[idx]

                val nCoords = intArrayOf(
                    ym1 + x - 1, ym1 + x, ym1 + x + 1,
                    y0 + x - 1,           y0 + x + 1,
                    yp1 + x - 1, yp1 + x, yp1 + x + 1
                )
                var maxNbY = 0f
                var secondMaxNbY = 0f
                var maxNbR = 0f
                var maxNbG = 0f
                var maxNbB = 0f
                for (k in 0 until 8) {
                    val ni = nCoords[k]
                    val ny = yBuf[ni]
                    nbY[k] = ny
                    nbR[k] = rBuf[ni]
                    nbG[k] = gBuf[ni]
                    nbB[k] = bBuf[ni]
                    if (ny >= maxNbY) {
                        secondMaxNbY = maxNbY
                        maxNbY = ny
                    } else if (ny > secondMaxNbY) {
                        secondMaxNbY = ny
                    }
                    if (nbR[k] > maxNbR) maxNbR = nbR[k]
                    if (nbG[k] > maxNbG) maxNbG = nbG[k]
                    if (nbB[k] > maxNbB) maxNbB = nbB[k]
                }

                nbY.sort()
                val medY = 0.5f * (nbY[3] + nbY[4])
                if (medY > 0.36f) continue

                val excessOverMax = cY - maxNbY
                val excessOverMed = cY - medY
                val hasStarHalos = (maxNbY - medY > 0.035f) &&
                    (secondMaxNbY - medY > 0.018f) &&
                    (excessOverMax < excessOverMed * 0.62f)

                val isWhiteHotImpulse = !hasStarHalos &&
                    excessOverMax > impulseThreshold &&
                    excessOverMed > impulseThreshold * 1.15f &&
                    (maxNbY - medY) < max(0.032f, excessOverMed * 0.28f)

                val isChromaHotImpulse = !hasStarHalos && medY < 0.25f && (
                    ((cR - maxNbR) > colorHotThreshold && (maxNbR - medY) < 0.04f) ||
                    ((cG - maxNbG) > colorHotThreshold && (maxNbG - medY) < 0.04f) ||
                    ((cB - maxNbB) > colorHotThreshold && (maxNbB - medY) < 0.04f)
                )

                val isMildDarkWhiteSpeck = !hasStarHalos &&
                    medY < 0.16f &&
                    excessOverMax > max(0.030f, noiseSigma * 1.55f) &&
                    (maxNbY - medY) < 0.022f

                if (isWhiteHotImpulse || isChromaHotImpulse || isMildDarkWhiteSpeck) {
                    nbR.sort()
                    nbG.sort()
                    nbB.sort()
                    if (fixCount == cap) {
                        cap *= 2
                        fixIdx = fixIdx.copyOf(cap)
                        fixR = fixR.copyOf(cap)
                        fixG = fixG.copyOf(cap)
                        fixB = fixB.copyOf(cap)
                    }
                    fixIdx[fixCount] = idx
                    fixR[fixCount] = 0.5f * (nbR[3] + nbR[4])
                    fixG[fixCount] = 0.5f * (nbG[3] + nbG[4])
                    fixB[fixCount] = 0.5f * (nbB[3] + nbB[4])
                    fixCount++
                }
            }
        }

        for (i in 0 until fixCount) {
            val idx = fixIdx[i]
            val rr = fixR[i]
            val gg = fixG[i]
            val bb = fixB[i]
            rBuf[idx] = rr
            gBuf[idx] = gg
            bBuf[idx] = bb
            yBuf[idx] = 0.2126f * rr + 0.7152f * gg + 0.0722f * bb
        }
        return fixCount
    }

    /**
     * Identifies authentic astronomical point-spread-function (PSF) stars and builds a soft
     * spatial protection mask [0f..1f] over each star's core and subtle halo.
     */
    internal fun computeStarLikelihoodMap(
        yBuf: FloatArray,
        w: Int,
        h: Int,
        noiseSigma: Float
    ): Pair<FloatArray, Int> {
        val starMap = FloatArray(w * h)
        var starCount = 0
        val minPeakAboveBg = max(0.045f, noiseSigma * 2.2f)
        val ringBg = FloatArray(16)

        for (y in 2 until h - 2) {
            val rowOff = y * w
            for (x in 2 until w - 2) {
                val cIdx = rowOff + x
                val cY = yBuf[cIdx]
                if (cY < 0.08f) continue

                // Quick 3x3 local peak check
                var isLocalPeak = true
                var nbAboveCount = 0
                var ring1Sum = 0f
                var maxNb = 0f
                for (dy in -1..1) {
                    val rOff = (y + dy) * w
                    for (dx in -1..1) {
                        if (dx == 0 && dy == 0) continue
                        val ny = yBuf[rOff + x + dx]
                        if (ny > cY + 0.002f) {
                            isLocalPeak = false
                            break
                        }
                        if (ny > maxNb) maxNb = ny
                        ring1Sum += ny
                    }
                    if (!isLocalPeak) break
                }
                if (!isLocalPeak) continue
                val ring1Mean = ring1Sum / 8f

                // Outer 5x5 annulus (16 pixels) measures surrounding sky floor
                var k = 0
                for (dy in -2..2) {
                    val rOff = (y + dy) * w
                    for (dx in -2..2) {
                        if (abs(dx) == 2 || abs(dy) == 2) {
                            ringBg[k++] = yBuf[rOff + x + dx]
                        }
                    }
                }
                ringBg.sort()
                val outerSkyMed = 0.5f * (ringBg[7] + ringBg[8])
                val ring2Mean = (ringBg[4] + ringBg[5] + ringBg[6] + ringBg[7] + ringBg[8] + ringBg[9]) / 6f

                // Background must look like a dark/twilight sky (not a bright daylight specular surface)
                if (outerSkyMed > 0.28f) continue
                val peakContrast = cY - outerSkyMed
                if (peakContrast < minPeakAboveBg) continue

                // PSF check: genuine optical stars raise >=2 neighbors above the outer sky floor AND decay radially
                val haloThresh = outerSkyMed + max(0.012f, peakContrast * 0.10f)
                for (dy in -1..1) {
                    val rOff = (y + dy) * w
                    for (dx in -1..1) {
                        if (dx == 0 && dy == 0) continue
                        if (yBuf[rOff + x + dx] >= haloThresh) nbAboveCount++
                    }
                }
                val monotonicPsf = cY >= ring1Mean && ring1Mean > ring2Mean + 0.004f
                val isGenuineStar = (nbAboveCount >= 2 && monotonicPsf) ||
                    (peakContrast >= 0.35f && nbAboveCount >= 1 && maxNb > outerSkyMed + 0.04f)

                if (isGenuineStar) {
                    starCount++
                    // Soft protection footprint radius 3 px around verified star centroid
                    for (dy in -3..3) {
                        val py = y + dy
                        if (py !in 0 until h) continue
                        val pRow = py * w
                        for (dx in -3..3) {
                            val px = x + dx
                            if (px !in 0 until w) continue
                            val d2 = dx * dx + dy * dy
                            if (d2 > 9) continue
                            val weight = when {
                                d2 <= 2 -> 1.0f
                                d2 <= 5 -> 0.80f
                                else -> 0.40f
                            }
                            val pIdx = pRow + px
                            if (weight > starMap[pIdx]) {
                                starMap[pIdx] = weight
                            }
                        }
                    }
                }
            }
        }
        return starMap to starCount
    }

    private fun applyStarAwareSkyBilateral(
        origPixels: IntArray,
        rBuf: FloatArray,
        gBuf: FloatArray,
        bBuf: FloatArray,
        yBuf: FloatArray,
        starMap: FloatArray,
        w: Int,
        h: Int,
        noiseSigma: Float,
        chromaSigma: Float,
        aggressive: Boolean
    ): IntArray {
        val n = w * h
        // Reuse rBuf and gBuf in place as cbBuf and crBuf to avoid two extra full-res FloatArrays
        val cbBuf = rBuf
        val crBuf = gBuf
        for (i in 0 until n) {
            val r = rBuf[i]
            val g = gBuf[i]
            val b = bBuf[i]
            cbBuf[i] = -0.168736f * r - 0.331264f * g + 0.5f * b
            crBuf[i] = 0.5f * r - 0.418688f * g - 0.081312f * b
        }

        val outPixels = IntArray(n)
        val radius = 2
        val lumaSigma = max(0.025f, noiseSigma * if (aggressive) 1.55f else 1.25f)
        val invTwoSigmaYSq = 1f / (2f * lumaSigma * lumaSigma)
        val invTwoChromaYSq = 1f / (2f * (lumaSigma * 2.1f) * (lumaSigma * 2.1f))
        val cRangeSigma = max(0.045f, chromaSigma * 2.2f)
        val invTwoSigmaCSq = 1f / (2f * cRangeSigma * cRangeSigma)

        // Spatial kernel lookup for 5x5 window (radius = 2)
        val spatialW = FloatArray(25)
        for (dy in -radius..radius) {
            for (dx in -radius..radius) {
                val dist2 = (dx * dx + dy * dy).toFloat()
                spatialW[(dy + radius) * 5 + (dx + radius)] = exp(-dist2 / 4.5f)
            }
        }

        for (y in 0 until h) {
            val rowOff = y * w
            for (x in 0 until w) {
                val idx = rowOff + x
                val starProt = starMap[idx]
                val cY = yBuf[idx]
                val cCb = cbBuf[idx]
                val cCr = crBuf[idx]

                // Full preservation inside star core OR very bright daytime highlights
                if (starProt >= 0.96f || cY >= 0.58f) {
                    outPixels[idx] = origPixels[idx]
                    continue
                }

                var sumY = 0f
                var sumWY = 0f
                var sumCb = 0f
                var sumCr = 0f
                var sumWC = 0f

                for (dy in -radius..radius) {
                    val py = (y + dy).coerceIn(0, h - 1)
                    val pRow = py * w
                    val kBase = (dy + radius) * 5
                    for (dx in -radius..radius) {
                        val px = (x + dx).coerceIn(0, w - 1)
                        val kIdx = pRow + px
                        if (starMap[kIdx] > 0.35f && starProt < 0.20f) continue

                        val sp = spatialW[kBase + (dx + radius)]
                        val dY = yBuf[kIdx] - cY
                        val wy = sp * exp(-(dY * dY) * invTwoSigmaYSq)
                        sumY += yBuf[kIdx] * wy
                        sumWY += wy

                        val dCb = cbBuf[kIdx] - cCb
                        val dCr = crBuf[kIdx] - cCr
                        val wc = sp *
                            exp(-(dY * dY) * invTwoChromaYSq) *
                            exp(-((dCb * dCb + dCr * dCr) * 0.5f) * invTwoSigmaCSq)
                        sumCb += cbBuf[kIdx] * wc
                        sumCr += crBuf[kIdx] * wc
                        sumWC += wc
                    }
                }

                val filtY = if (sumWY > 1e-5f) sumY / sumWY else cY
                val filtCb = if (sumWC > 1e-5f) sumCb / sumWC else cCb
                val filtCr = if (sumWC > 1e-5f) sumCr / sumWC else cCr

                val darkZoneWeight = (1f - ((cY - 0.14f) / 0.38f).coerceIn(0f, 0.72f))
                val lumaBlend = (1f - starProt) * darkZoneWeight * (if (aggressive) 0.90f else 0.72f)
                val chromaBlend = (1f - starProt) * (if (cY < 0.36f) 0.95f else 0.65f)

                val finalY = (cY * (1f - lumaBlend) + filtY * lumaBlend).coerceIn(0f, 1f)
                val finalCb = cCb * (1f - chromaBlend) + filtCb * chromaBlend
                val finalCr = cCr * (1f - chromaBlend) + filtCr * chromaBlend

                val outR = (finalY + 1.402f * finalCr).coerceIn(0f, 1f)
                val outG = (finalY - 0.344136f * finalCb - 0.714136f * finalCr).coerceIn(0f, 1f)
                val outB = (finalY + 1.772f * finalCb).coerceIn(0f, 1f)

                val ir = (outR * 255f + 0.5f).toInt().coerceIn(0, 255)
                val ig = (outG * 255f + 0.5f).toInt().coerceIn(0, 255)
                val ib = (outB * 255f + 0.5f).toInt().coerceIn(0, 255)
                outPixels[idx] = (0xFF shl 24) or (ir shl 16) or (ig shl 8) or ib
            }
        }
        return outPixels
    }

    private fun measureDarkSkyRoughness(yBuf: FloatArray, w: Int, h: Int): Float {
        var sum = 0.0
        var count = 0
        val step = max(1, min(w, h) / 96)
        for (y in 1 until (h - 1) step step) {
            val rowOff = y * w
            for (x in 1 until (w - 1) step step) {
                val c = yBuf[rowOff + x]
                if (c < 0.25f) {
                    val lap = abs(
                        4f * c -
                            yBuf[(y - 1) * w + x] -
                            yBuf[(y + 1) * w + x] -
                            yBuf[rowOff + x - 1] -
                            yBuf[rowOff + x + 1]
                    )
                    sum += lap
                    count++
                }
            }
        }
        return if (count > 0) (sum / count).toFloat() else 0f
    }

    private fun measureDarkSkyRoughnessFromArgb(pixels: IntArray, w: Int, h: Int): Float {
        fun lumAt(idx: Int): Float {
            val px = pixels[idx]
            val r = ((px ushr 16) and 0xFF) / 255f
            val g = ((px ushr 8) and 0xFF) / 255f
            val b = (px and 0xFF) / 255f
            return 0.2126f * r + 0.7152f * g + 0.0722f * b
        }

        var sum = 0.0
        var count = 0
        val step = max(1, min(w, h) / 96)
        for (y in 1 until (h - 1) step step) {
            val rowOff = y * w
            for (x in 1 until (w - 1) step step) {
                val c = lumAt(rowOff + x)
                if (c < 0.25f) {
                    val lap = abs(
                        4f * c -
                            lumAt((y - 1) * w + x) -
                            lumAt((y + 1) * w + x) -
                            lumAt(rowOff + x - 1) -
                            lumAt(rowOff + x + 1)
                    )
                    sum += lap
                    count++
                }
            }
        }
        return if (count > 0) (sum / count).toFloat() else 0f
    }

    private fun findNightAlignmentShift(
        refLuma: FloatArray,
        movLuma: FloatArray,
        w: Int,
        h: Int,
        maxShift: Int
    ): Pair<Int, Int> {
        var bestDx = 0
        var bestDy = 0
        var bestCost = Double.MAX_VALUE
        val step = max(2, min(w, h) / 36)
        for (dy in -maxShift..maxShift) {
            for (dx in -maxShift..maxShift) {
                var sad = 0.0
                var samples = 0
                for (y in maxShift until (h - maxShift) step step) {
                    val rowRef = y * w
                    val rowMov = (y + dy) * w
                    for (x in maxShift until (w - maxShift) step step) {
                        sad += abs(refLuma[rowRef + x] - movLuma[rowMov + x + dx])
                        samples++
                    }
                }
                val avg = if (samples > 0) sad / samples else Double.MAX_VALUE
                if (avg < bestCost) {
                    bestCost = avg
                    bestDx = dx
                    bestDy = dy
                }
            }
        }
        return bestDx to bestDy
    }

    private fun featherWeight(
        pos: Int,
        len: Int,
        hasPrevTile: Boolean,
        hasNextTile: Boolean,
        overlap: Int
    ): Float {
        if (overlap <= 0) return 1f
        var w = 1f
        if (hasPrevTile && pos < overlap) {
            w = min(w, (pos + 0.5f) / overlap.toFloat())
        }
        val distFromEnd = len - 1 - pos
        if (hasNextTile && distFromEnd < overlap) {
            w = min(w, (distFromEnd + 0.5f) / overlap.toFloat())
        }
        return w.coerceIn(0.02f, 1f)
    }

    private fun constrainMaxEdge(src: Bitmap, maxEdge: Int): Bitmap {
        val curMax = max(src.width, src.height)
        if (curMax <= maxEdge) return src
        val scale = maxEdge.toFloat() / curMax.toFloat()
        val nw = (src.width * scale).toInt().coerceAtLeast(1)
        val nh = (src.height * scale).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(src, nw, nh, true)
    }
}
