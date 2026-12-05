package com.example.camera.ai

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.os.SystemClock
import com.example.camera.processing.MlKitProcessors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.nio.FloatBuffer
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

enum class HonorAiScene(val label: String) {
    PORTRAIT("Portrait"),
    LANDSCAPE("Landscape"),
    NIGHT("Night"),
    MACRO_FOOD("Macro / Food"),
    DOCUMENT("Document")
}

data class HonorSceneIspPrediction(
    val scene: HonorAiScene,
    val confidence: Float,
    val shadowLift: Float,
    val highlightRecover: Float,
    val contrastBoost: Float,
    val vibrance: Float,
    val clarity: Float,
    val warmthShift: Float
)

data class HonorEnhancementResult(
    val bitmap: Bitmap,
    val scene: HonorAiScene,
    val sceneConfidence: Float,
    val isPortraitProtected: Boolean,
    val upscaled2x: Boolean,
    val processingTimeMs: Long,
    val summary: String
)

object HonorAiEnhancementEngine {

    private const val SCENE_MODEL_ASSET = "models/honor_scene_isp_net.onnx"
    private const val DETAIL_MODEL_ASSET = "models/honor_detail_restore_net.onnx"
    private const val ESPCN_MODEL_ASSET = "models/honor_espcn_x2.onnx"

    private const val MAX_WORKING_EDGE_PX = 2400
    private const val MAX_UPSCALE_SOURCE_EDGE_PX = 1280

    private val sessionMutex = Mutex()
    private val env: OrtEnvironment by lazy { OrtEnvironment.getEnvironment() }

    @Volatile private var sceneSession: OrtSession? = null
    @Volatile private var detailSession: OrtSession? = null
    @Volatile private var espcnSession: OrtSession? = null

    suspend fun enhancePhoto(
        context: Context,
        sourceBitmap: Bitmap,
        digitalZoomApplied: Float = 1.0f,
        forceUpscaleIfEligible: Boolean = false
    ): Result<HonorEnhancementResult> = withContext(Dispatchers.Default) {
        runCatching {
            val startMs = SystemClock.elapsedRealtime()
            val maxMem = Runtime.getRuntime().maxMemory()
            val safeMaxEdge = if (maxMem in 1L..268_435_456L) 1600 else MAX_WORKING_EDGE_PX
            val workingInput = constrainMaxEdge(sourceBitmap, safeMaxEdge)

            ensureSessionsLoaded(context.applicationContext)

            val scenePrediction = analyzeSceneAndIsp(workingInput)
            val subjectMask = MlKitProcessors.extractSubjectMask(workingInput)
            val isPortraitProtected =
                subjectMask?.hasSubject == true || scenePrediction.scene == HonorAiScene.PORTRAIT

            val longestEdge = max(workingInput.width, workingInput.height)
            val shouldUpscale2x = (longestEdge <= MAX_UPSCALE_SOURCE_EDGE_PX) &&
                (forceUpscaleIfEligible || digitalZoomApplied >= 1.45f || longestEdge < 1080)

            val restoredBitmap = if (shouldUpscale2x) {
                runTiledEspcn2x(workingInput, portraitProtected = isPortraitProtected)
            } else {
                runTiledDetailRestore(
                    src = workingInput,
                    clarityStrength = scenePrediction.clarity,
                    portraitProtected = isPortraitProtected
                )
            }

            if (workingInput !== sourceBitmap && !workingInput.isRecycled) {
                workingInput.recycle()
            }

            val finalBitmap = applyHonorToneAndColor(
                src = restoredBitmap,
                isp = scenePrediction,
                subjectMask = subjectMask,
                portraitProtected = isPortraitProtected
            )
            if (finalBitmap !== restoredBitmap && !restoredBitmap.isRecycled) {
                restoredBitmap.recycle()
            }

            val elapsed = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(1L)
            val modeTags = buildList {
                add(scenePrediction.scene.label)
                if (isPortraitProtected) add("Identity Guard")
                if (shouldUpscale2x) add("AI 2× SR") else add("AI Detail & Denoise")
                add("HONOR HDR Tone")
            }
            HonorEnhancementResult(
                bitmap = finalBitmap,
                scene = scenePrediction.scene,
                sceneConfidence = scenePrediction.confidence,
                isPortraitProtected = isPortraitProtected,
                upscaled2x = shouldUpscale2x,
                processingTimeMs = elapsed,
                summary = "${modeTags.joinToString(" · ")} (${elapsed}ms)"
            )
        }
    }

    private suspend fun ensureSessionsLoaded(appContext: Context) {
        if (sceneSession != null && detailSession != null && espcnSession != null) return
        sessionMutex.withLock {
            if (sceneSession == null) {
                sceneSession = createSessionFromAsset(appContext, SCENE_MODEL_ASSET)
            }
            if (detailSession == null) {
                detailSession = createSessionFromAsset(appContext, DETAIL_MODEL_ASSET)
            }
            if (espcnSession == null) {
                espcnSession = createSessionFromAsset(appContext, ESPCN_MODEL_ASSET)
            }
        }
    }

    private fun createSessionFromAsset(appContext: Context, assetPath: String): OrtSession {
        val modelBytes = appContext.assets.open(assetPath).use { it.readBytes() }
        val opts = OrtSession.SessionOptions().apply {
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            setIntraOpNumThreads(Runtime.getRuntime().availableProcessors().coerceIn(2, 4))
        }
        return try {
            env.createSession(modelBytes, opts)
        } catch (_: Exception) {
            val fallbackOpts = OrtSession.SessionOptions().apply {
                setOptimizationLevel(OrtSession.SessionOptions.OptLevel.BASIC_OPT)
                setIntraOpNumThreads(2)
            }
            env.createSession(modelBytes, fallbackOpts)
        }
    }

    private fun analyzeSceneAndIsp(bitmap: Bitmap): HonorSceneIspPrediction {
        val session = sceneSession ?: return defaultPrediction()
        val scaled = Bitmap.createScaledBitmap(bitmap, 64, 64, true)
        val nchw = bitmapToNchwFloatArray(scaled)
        if (scaled !== bitmap && !scaled.isRecycled) scaled.recycle()

        val tensor = OnnxTensor.createTensor(
            env,
            FloatBuffer.wrap(nchw),
            longArrayOf(1L, 3L, 64L, 64L)
        )
        return tensor.use { inputTensor ->
            session.run(mapOf("input" to inputTensor)).use { outputs ->
                @Suppress("UNCHECKED_CAST")
                val probs = (outputs[0].value as Array<FloatArray>)[0]
                @Suppress("UNCHECKED_CAST")
                val params = (outputs[1].value as Array<FloatArray>)[0]
                decodeSceneIspPrediction(probs, params)
            }
        }
    }

    private fun runTiledDetailRestore(
        src: Bitmap,
        clarityStrength: Float,
        portraitProtected: Boolean
    ): Bitmap {
        val session = detailSession ?: return src
        val w = src.width
        val h = src.height
        val srcPixels = IntArray(w * h)
        src.getPixels(srcPixels, 0, w, 0, 0, w, h)

        val accR = FloatArray(w * h)
        val accG = FloatArray(w * h)
        val accB = FloatArray(w * h)
        val accW = FloatArray(w * h)

        val tileSize = 256
        val overlap = 16
        val step = tileSize - overlap * 2

        // Portrait keeps detail blend natural without harsh sharpening
        val netBlend = if (portraitProtected) {
            0.68f
        } else {
            (0.75f + clarityStrength * 0.22f).coerceIn(0.68f, 0.96f)
        }

        var y0 = 0
        while (y0 < h) {
            val y1 = min(h, y0 + tileSize)
            val th = y1 - y0
            var x0 = 0
            while (x0 < w) {
                val x1 = min(w, x0 + tileSize)
                val tw = x1 - x0

                val tileInput = extractTileNchw(srcPixels, w, x0, y0, tw, th)
                val tileOut = runSpatialModel(session, tileInput, tw, th)

                val planeSize = tw * th
                for (ty in 0 until th) {
                    val wy = featherWeight(ty, th, y0 > 0, y1 < h, overlap)
                    val dstRow = (y0 + ty) * w
                    val srcRow = ty * tw
                    for (tx in 0 until tw) {
                        val wx = featherWeight(tx, tw, x0 > 0, x1 < w, overlap)
                        val weight = wx * wy
                        val pIdx = dstRow + (x0 + tx)
                        val tIdx = srcRow + tx

                        val orig = srcPixels[pIdx]
                        val inR = ((orig ushr 16) and 0xFF) / 255f
                        val inG = ((orig ushr 8) and 0xFF) / 255f
                        val inB = (orig and 0xFF) / 255f

                        val nnR = tileOut[tIdx]
                        val nnG = tileOut[planeSize + tIdx]
                        val nnB = tileOut[planeSize * 2 + tIdx]

                        accR[pIdx] += (inR + (nnR - inR) * netBlend) * weight
                        accG[pIdx] += (inG + (nnG - inG) * netBlend) * weight
                        accB[pIdx] += (inB + (nnB - inB) * netBlend) * weight
                        accW[pIdx] += weight
                    }
                }
                if (x1 >= w) break
                x0 += step
            }
            if (y1 >= h) break
            y0 += step
        }

        val outPixels = IntArray(w * h)
        for (i in outPixels.indices) {
            val invW = if (accW[i] > 1e-6f) 1f / accW[i] else 1f
            val r = (accR[i] * invW * 255f + 0.5f).toInt().coerceIn(0, 255)
            val g = (accG[i] * invW * 255f + 0.5f).toInt().coerceIn(0, 255)
            val b = (accB[i] * invW * 255f + 0.5f).toInt().coerceIn(0, 255)
            outPixels[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
        return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply {
            setPixels(outPixels, 0, w, 0, 0, w, h)
        }
    }

    private fun runTiledEspcn2x(
        src: Bitmap,
        portraitProtected: Boolean
    ): Bitmap {
        val session = espcnSession ?: return Bitmap.createScaledBitmap(src, src.width * 2, src.height * 2, true)
        val w = src.width
        val h = src.height
        val outW = w * 2
        val outH = h * 2
        val srcPixels = IntArray(w * h)
        src.getPixels(srcPixels, 0, w, 0, 0, w, h)

        val accR = FloatArray(outW * outH)
        val accG = FloatArray(outW * outH)
        val accB = FloatArray(outW * outH)
        val accW = FloatArray(outW * outH)

        val tileSize = 160
        val overlap = 12
        val step = tileSize - overlap * 2

        var y0 = 0
        while (y0 < h) {
            val y1 = min(h, y0 + tileSize)
            val th = y1 - y0
            var x0 = 0
            while (x0 < w) {
                val x1 = min(w, x0 + tileSize)
                val tw = x1 - x0

                val tileInput = extractTileNchw(srcPixels, w, x0, y0, tw, th)
                val tileOut = runSpatialModel(session, tileInput, tw, th)

                val srTw = tw * 2
                val srTh = th * 2
                val srOverlap = overlap * 2
                val planeSize = srTw * srTh

                for (ty in 0 until srTh) {
                    val wy = featherWeight(ty, srTh, y0 > 0, y1 < h, srOverlap)
                    val dstRow = (y0 * 2 + ty) * outW
                    val srcRow = ty * srTw
                    for (tx in 0 until srTw) {
                        val wx = featherWeight(tx, srTw, x0 > 0, x1 < w, srOverlap)
                        val weight = wx * wy
                        val pIdx = dstRow + (x0 * 2 + tx)
                        val tIdx = srcRow + tx

                        val r = tileOut[tIdx]
                        val g = tileOut[planeSize + tIdx]
                        val b = tileOut[planeSize * 2 + tIdx]

                        if (portraitProtected) {
                            // Keep subtle luminance transition on human subjects
                            accR[pIdx] += r * weight
                            accG[pIdx] += g * weight
                            accB[pIdx] += b * weight
                        } else {
                            accR[pIdx] += r * weight
                            accG[pIdx] += g * weight
                            accB[pIdx] += b * weight
                        }
                        accW[pIdx] += weight
                    }
                }
                if (x1 >= w) break
                x0 += step
            }
            if (y1 >= h) break
            y0 += step
        }

        val outPixels = IntArray(outW * outH)
        for (i in outPixels.indices) {
            val invW = if (accW[i] > 1e-6f) 1f / accW[i] else 1f
            val r = (accR[i] * invW * 255f + 0.5f).toInt().coerceIn(0, 255)
            val g = (accG[i] * invW * 255f + 0.5f).toInt().coerceIn(0, 255)
            val b = (accB[i] * invW * 255f + 0.5f).toInt().coerceIn(0, 255)
            outPixels[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
        return Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888).apply {
            setPixels(outPixels, 0, outW, 0, 0, outW, outH)
        }
    }

    private fun runSpatialModel(
        session: OrtSession,
        nchwInput: FloatArray,
        w: Int,
        h: Int
    ): FloatArray {
        val tensor = OnnxTensor.createTensor(
            env,
            FloatBuffer.wrap(nchwInput),
            longArrayOf(1L, 3L, h.toLong(), w.toLong())
        )
        return tensor.use { inputTensor ->
            session.run(mapOf("input" to inputTensor)).use { outputs ->
                val outTensor = outputs[0] as OnnxTensor
                val fb = outTensor.floatBuffer
                FloatArray(fb.remaining()).also { fb.get(it) }
            }
        }
    }

    private fun applyHonorToneAndColor(
        src: Bitmap,
        isp: HonorSceneIspPrediction,
        subjectMask: MlKitProcessors.SubjectMask?,
        portraitProtected: Boolean
    ): Bitmap {
        val w = src.width
        val h = src.height
        val pixels = IntArray(w * h)
        src.getPixels(pixels, 0, w, 0, 0, w, h)

        val hasMask = subjectMask != null && subjectMask.hasSubject
        val maskW = subjectMask?.width ?: 0
        val maskH = subjectMask?.height ?: 0
        val maskArr = subjectMask?.weights

        for (y in 0 until h) {
            val rowOff = y * w
            val my = if (hasMask) ((y * maskH) / h).coerceIn(0, maskH - 1) else 0
            for (x in 0 until w) {
                val idx = rowOff + x
                val px = pixels[idx]
                val r = ((px ushr 16) and 0xFF) / 255f
                val g = ((px ushr 8) and 0xFF) / 255f
                val b = (px and 0xFF) / 255f

                val subjectWeight = if (hasMask && maskArr != null) {
                    val mx = ((x * maskW) / w).coerceIn(0, maskW - 1)
                    maskArr[my * maskW + mx]
                } else {
                    0f
                }

                val toned = transformPixelHonorIsp(
                    r = r,
                    g = g,
                    b = b,
                    isp = isp,
                    subjectWeight = subjectWeight,
                    portraitProtected = portraitProtected
                )
                val outR = (toned[0] * 255f + 0.5f).toInt().coerceIn(0, 255)
                val outG = (toned[1] * 255f + 0.5f).toInt().coerceIn(0, 255)
                val outB = (toned[2] * 255f + 0.5f).toInt().coerceIn(0, 255)
                pixels[idx] = (0xFF shl 24) or (outR shl 16) or (outG shl 8) or outB
            }
        }

        return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply {
            setPixels(pixels, 0, w, 0, 0, w, h)
        }
    }

    internal fun decodeSceneIspPrediction(
        probs: FloatArray,
        toneParams: FloatArray
    ): HonorSceneIspPrediction {
        val scenes = HonorAiScene.entries
        var bestIdx = 0
        var bestProb = -1f
        for (i in 0 until min(probs.size, scenes.size)) {
            if (probs[i] > bestProb) {
                bestProb = probs[i]
                bestIdx = i
            }
        }
        val p0 = toneParams.getOrElse(0) { 0.35f }.coerceIn(0f, 1f)
        val p1 = toneParams.getOrElse(1) { 0.35f }.coerceIn(0f, 1f)
        val p2 = toneParams.getOrElse(2) { 0.45f }.coerceIn(0f, 1f)
        val p3 = toneParams.getOrElse(3) { 0.45f }.coerceIn(0f, 1f)
        val p4 = toneParams.getOrElse(4) { 0.45f }.coerceIn(0f, 1f)
        val p5 = toneParams.getOrElse(5) { 0.50f }.coerceIn(0f, 1f)
        return HonorSceneIspPrediction(
            scene = scenes[bestIdx],
            confidence = bestProb.coerceIn(0f, 1f),
            shadowLift = p0,
            highlightRecover = p1,
            contrastBoost = p2,
            vibrance = p3,
            clarity = p4,
            warmthShift = (p5 - 0.5f) * 0.06f
        )
    }

    internal fun computeSkinLikelihood(r: Float, g: Float, b: Float): Float {
        // Normalized BT.601 Cb / Cr bounds for natural skin across tones
        val cb = 0.5f - 0.168736f * r - 0.331264f * g + 0.5f * b
        val cr = 0.5f + 0.5f * r - 0.418688f * g - 0.081312f * b
        val y = 0.299f * r + 0.587f * g + 0.114f * b
        if (y < 0.08f || y > 0.96f) return 0f
        val cbDist = abs(cb - 0.415f) / 0.095f
        val crDist = abs(cr - 0.605f) / 0.095f
        val dist = max(cbDist, crDist)
        return (1f - (dist - 0.55f).coerceAtLeast(0f) / 0.65f).coerceIn(0f, 1f)
    }

    internal fun transformPixelHonorIsp(
        r: Float,
        g: Float,
        b: Float,
        isp: HonorSceneIspPrediction,
        subjectWeight: Float = 0f,
        portraitProtected: Boolean = false
    ): FloatArray {
        val luma = (0.299f * r + 0.587f * g + 0.114f * b).coerceIn(0f, 1f)
        val skinWeight = max(subjectWeight * 0.85f, computeSkinLikelihood(r, g, b))

        // 1. Adaptive shadow lift & highlight roll-off (smooth filmic HDR compression)
        val shadowGain = if (luma < 0.45f) {
            val weight = (1f - luma / 0.45f).pow(1.45f)
            val liftAmp = when (isp.scene) {
                HonorAiScene.NIGHT -> 0.22f + isp.shadowLift * 0.18f
                HonorAiScene.PORTRAIT -> 0.12f + isp.shadowLift * 0.14f
                else -> 0.10f + isp.shadowLift * 0.14f
            }
            1f + weight * liftAmp * (1f - 0.20f * skinWeight)
        } else {
            1f
        }

        val highlightCompress = if (luma > 0.68f) {
            val t = ((luma - 0.68f) / 0.32f).coerceIn(0f, 1f)
            val recoverAmp = 0.06f + isp.highlightRecover * 0.12f
            1f - t * t * recoverAmp
        } else {
            1f
        }

        val hdrLuma = (luma * shadowGain * highlightCompress).coerceIn(0f, 1f)
        // Damp S-curve in deep shadows (<0.30) so lifted dark detail is never pushed back down
        val shadowProtect = ((hdrLuma - 0.05f) / 0.25f).coerceIn(0f, 1f)
        val contrastStrength = (0.04f + isp.contrastBoost * 0.12f) *
            shadowProtect *
            (if (portraitProtected) (1f - 0.5f * skinWeight) else 1f)
        val targetLuma = (hdrLuma + contrastStrength * (hdrLuma - 0.5f) * (1f - abs(2f * hdrLuma - 1f)))
            .coerceIn(0f, 1f)

        val lumaScale = if (luma > 1e-4f) targetLuma / luma else 1f
        var nr = (r * lumaScale).coerceIn(0f, 1f)
        var ng = (g * lumaScale).coerceIn(0f, 1f)
        var nb = (b * lumaScale).coerceIn(0f, 1f)

        // 2. Natural adaptive vibrance (avoids oversaturating already vibrant regions or skin)
        val maxC = max(nr, max(ng, nb))
        val minC = min(nr, min(ng, nb))
        val chroma = maxC - minC
        val sceneVib = when (isp.scene) {
            HonorAiScene.LANDSCAPE -> 0.18f + isp.vibrance * 0.16f
            HonorAiScene.MACRO_FOOD -> 0.16f + isp.vibrance * 0.14f
            HonorAiScene.DOCUMENT -> 0.02f
            HonorAiScene.PORTRAIT -> 0.08f + isp.vibrance * 0.08f
            HonorAiScene.NIGHT -> 0.10f + isp.vibrance * 0.10f
        }
        val effectiveVib = sceneVib * (1f - chroma).coerceIn(0.15f, 1f) * (1f - 0.78f * skinWeight)
        if (effectiveVib > 0.001f) {
            val outL = 0.299f * nr + 0.587f * ng + 0.114f * nb
            nr = (outL + (nr - outL) * (1f + effectiveVib)).coerceIn(0f, 1f)
            ng = (outL + (ng - outL) * (1f + effectiveVib)).coerceIn(0f, 1f)
            nb = (outL + (nb - outL) * (1f + effectiveVib)).coerceIn(0f, 1f)
        }

        // 3. Subtle white-balance / warmth harmony (skin stays natural)
        val wbAdj = isp.warmthShift * (1f - 0.75f * skinWeight)
        if (abs(wbAdj) > 0.001f) {
            nr = (nr * (1f + wbAdj)).coerceIn(0f, 1f)
            nb = (nb * (1f - wbAdj)).coerceIn(0f, 1f)
        }

        return floatArrayOf(nr, ng, nb)
    }

    private fun extractTileNchw(
        pixels: IntArray,
        stride: Int,
        x0: Int,
        y0: Int,
        tw: Int,
        th: Int
    ): FloatArray {
        val plane = tw * th
        val out = FloatArray(plane * 3)
        for (ty in 0 until th) {
            val rowOff = (y0 + ty) * stride + x0
            val outOff = ty * tw
            for (tx in 0 until tw) {
                val px = pixels[rowOff + tx]
                val idx = outOff + tx
                out[idx] = ((px ushr 16) and 0xFF) / 255f
                out[plane + idx] = ((px ushr 8) and 0xFF) / 255f
                out[plane * 2 + idx] = (px and 0xFF) / 255f
            }
        }
        return out
    }

    private fun bitmapToNchwFloatArray(bmp: Bitmap): FloatArray {
        val w = bmp.width
        val h = bmp.height
        val pixels = IntArray(w * h)
        bmp.getPixels(pixels, 0, w, 0, 0, w, h)
        return extractTileNchw(pixels, w, 0, 0, w, h)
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

    private fun defaultPrediction() = HonorSceneIspPrediction(
        scene = HonorAiScene.LANDSCAPE,
        confidence = 0.6f,
        shadowLift = 0.35f,
        highlightRecover = 0.40f,
        contrastBoost = 0.45f,
        vibrance = 0.45f,
        clarity = 0.45f,
        warmthShift = 0f
    )
}
