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

    private const val MAX_WORKING_EDGE_PX = 4608
    private const val LOW_HEAP_WORKING_EDGE_PX = 2880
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
            val safeMaxEdge = if (maxMem in 1L..268_435_456L) LOW_HEAP_WORKING_EDGE_PX else MAX_WORKING_EDGE_PX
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
                runTiledEspcn2x(workingInput)
            } else {
                runTiledDetailRestore(
                    src = workingInput,
                    isp = scenePrediction,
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

    /**
     * Memory-safe strip-accumulated tiled ONNX detail restore & edge-preserving crispness pass.
     * Avoids allocating 4 full-frame FloatArrays (~200MB at 12.6MP) by only buffering one active
     * tile row strip (<= 256 rows) and writing completed rows directly to the output Bitmap.
     */
    private fun runTiledDetailRestore(
        src: Bitmap,
        isp: HonorSceneIspPrediction,
        portraitProtected: Boolean
    ): Bitmap {
        val session = detailSession ?: return src
        val w = src.width
        val h = src.height
        val srcPixels = IntArray(w * h)
        src.getPixels(srcPixels, 0, w, 0, 0, w, h)

        val tileSize = 256
        val overlap = 16
        val step = tileSize - overlap * 2

        val stripCapacity = w * tileSize
        val stripR = FloatArray(stripCapacity)
        val stripG = FloatArray(stripCapacity)
        val stripB = FloatArray(stripCapacity)
        val stripW = FloatArray(stripCapacity)

        val isNightScene = isp.scene == HonorAiScene.NIGHT
        val smoothBlend = when {
            isNightScene -> 0.78f
            portraitProtected -> 0.56f
            else -> 0.54f
        }
        val edgeBlend = when {
            isNightScene -> 0.42f
            portraitProtected -> 0.30f
            else -> 0.24f
        }
        val crispGain = when {
            isNightScene -> 0.10f
            portraitProtected -> 0.12f
            else -> (0.20f + isp.clarity * 0.14f).coerceIn(0.18f, 0.30f)
        }

        val outBitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val rowOut = IntArray(w)
        val inv255 = 1f / 255f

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
                    val imgY = y0 + ty
                    val pixRow = imgY * w
                    val stripRow = ty * w
                    val tileRow = ty * tw
                    val ym1 = max(0, imgY - 1) * w
                    val yp1 = min(h - 1, imgY + 1) * w

                    for (tx in 0 until tw) {
                        val wx = featherWeight(tx, tw, x0 > 0, x1 < w, overlap)
                        val weight = wx * wy
                        val imgX = x0 + tx
                        val pIdx = pixRow + imgX
                        val sIdx = stripRow + imgX
                        val tIdx = tileRow + tx

                        val orig = srcPixels[pIdx]
                        val inR = ((orig ushr 16) and 0xFF) * inv255
                        val inG = ((orig ushr 8) and 0xFF) * inv255
                        val inB = (orig and 0xFF) * inv255

                        // Measure local edge detail so crisp foliage/grass/text stays native 4K sharp
                        val xm1 = max(0, imgX - 1)
                        val xp1 = min(w - 1, imgX + 1)
                        val inLum = 0.299f * inR + 0.587f * inG + 0.114f * inB
                        val nTop = packedLuma(srcPixels[ym1 + imgX])
                        val nBot = packedLuma(srcPixels[yp1 + imgX])
                        val nLft = packedLuma(srcPixels[pixRow + xm1])
                        val nRgt = packedLuma(srcPixels[pixRow + xp1])
                        val detailDelta = abs(inLum - 0.25f * (nTop + nBot + nLft + nRgt))
                        val detailMask = ((detailDelta - 0.010f) / 0.055f).coerceIn(0f, 1f)
                        val adaptiveBlend = smoothBlend + (edgeBlend - smoothBlend) * detailMask

                        val nnR = tileOut[tIdx]
                        val nnG = tileOut[planeSize + tIdx]
                        val nnB = tileOut[planeSize * 2 + tIdx]

                        stripR[sIdx] += (inR + (nnR - inR) * adaptiveBlend) * weight
                        stripG[sIdx] += (inG + (nnG - inG) * adaptiveBlend) * weight
                        stripB[sIdx] += (inB + (nnB - inB) * adaptiveBlend) * weight
                        stripW[sIdx] += weight
                    }
                }
                if (x1 >= w) break
                x0 += step
            }

            val doneRows = if (y1 >= h) th else step
            for (ty in 0 until doneRows) {
                val imgY = y0 + ty
                val stripRow = ty * w
                val pixRow = imgY * w
                val ym1 = max(0, imgY - 1) * w
                val yp1 = min(h - 1, imgY + 1) * w

                for (x in 0 until w) {
                    val sIdx = stripRow + x
                    val invW = if (stripW[sIdx] > 1e-6f) 1f / stripW[sIdx] else 1f
                    var r = (stripR[sIdx] * invW).coerceIn(0f, 1f)
                    var g = (stripG[sIdx] * invW).coerceIn(0f, 1f)
                    var b = (stripB[sIdx] * invW).coerceIn(0f, 1f)

                    // Halo-free optical 4K micro-detail recovery on textured non-skin regions
                    if (crispGain > 0.01f && x > 0 && x < w - 1 && imgY > 0 && imgY < h - 1) {
                        val orig = srcPixels[pixRow + x]
                        val oR = ((orig ushr 16) and 0xFF) * inv255
                        val oG = ((orig ushr 8) and 0xFF) * inv255
                        val oB = (orig and 0xFF) * inv255
                        val skinAtten = if (portraitProtected) 1f - 0.80f * computeSkinLikelihood(oR, oG, oB) else 1f
                        val oLum = 0.299f * oR + 0.587f * oG + 0.114f * oB
                        val avg4 = 0.25f * (
                            packedLuma(srcPixels[ym1 + x]) +
                                packedLuma(srcPixels[yp1 + x]) +
                                packedLuma(srcPixels[pixRow + x - 1]) +
                                packedLuma(srcPixels[pixRow + x + 1])
                            )
                        val hp = oLum - avg4
                        if (abs(hp) > 0.008f) {
                            val clampedHp = hp.coerceIn(-0.055f, 0.055f)
                            val delta = clampedHp * crispGain * skinAtten
                            r = (r + delta).coerceIn(0f, 1f)
                            g = (g + delta).coerceIn(0f, 1f)
                            b = (b + delta).coerceIn(0f, 1f)
                        }
                    }

                    val ir = (r * 255f + 0.5f).toInt().coerceIn(0, 255)
                    val ig = (g * 255f + 0.5f).toInt().coerceIn(0, 255)
                    val ib = (b * 255f + 0.5f).toInt().coerceIn(0, 255)
                    rowOut[x] = (0xFF shl 24) or (ir shl 16) or (ig shl 8) or ib
                }
                outBitmap.setPixels(rowOut, 0, w, 0, imgY, w, 1)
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

        return outBitmap
    }

    private fun runTiledEspcn2x(src: Bitmap): Bitmap {
        val session = espcnSession ?: return Bitmap.createScaledBitmap(src, src.width * 2, src.height * 2, true)
        val w = src.width
        val h = src.height
        val outW = w * 2
        val outH = h * 2
        val srcPixels = IntArray(w * h)
        src.getPixels(srcPixels, 0, w, 0, 0, w, h)

        val tileSize = 160
        val overlap = 12
        val step = tileSize - overlap * 2
        val srTileH = tileSize * 2
        val srStep = step * 2

        val stripCapacity = outW * srTileH
        val stripR = FloatArray(stripCapacity)
        val stripG = FloatArray(stripCapacity)
        val stripB = FloatArray(stripCapacity)
        val stripW = FloatArray(stripCapacity)

        val outBitmap = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        val rowOut = IntArray(outW)

        var y0 = 0
        while (y0 < h) {
            val y1 = min(h, y0 + tileSize)
            val th = y1 - y0
            val srTh = th * 2
            var x0 = 0
            while (x0 < w) {
                val x1 = min(w, x0 + tileSize)
                val tw = x1 - x0

                val tileInput = extractTileNchw(srcPixels, w, x0, y0, tw, th)
                val tileOut = runSpatialModel(session, tileInput, tw, th)

                val srTw = tw * 2
                val srOverlap = overlap * 2
                val planeSize = srTw * srTh

                for (ty in 0 until srTh) {
                    val wy = featherWeight(ty, srTh, y0 > 0, y1 < h, srOverlap)
                    val dstRow = ty * outW
                    val srcRow = ty * srTw
                    for (tx in 0 until srTw) {
                        val wx = featherWeight(tx, srTw, x0 > 0, x1 < w, srOverlap)
                        val weight = wx * wy
                        val sIdx = dstRow + (x0 * 2 + tx)
                        val tIdx = srcRow + tx

                        stripR[sIdx] += tileOut[tIdx] * weight
                        stripG[sIdx] += tileOut[planeSize + tIdx] * weight
                        stripB[sIdx] += tileOut[planeSize * 2 + tIdx] * weight
                        stripW[sIdx] += weight
                    }
                }
                if (x1 >= w) break
                x0 += step
            }

            val doneRows = if (y1 >= h) srTh else srStep
            for (ty in 0 until doneRows) {
                val outY = y0 * 2 + ty
                val stripRow = ty * outW
                for (x in 0 until outW) {
                    val sIdx = stripRow + x
                    val invW = if (stripW[sIdx] > 1e-6f) 1f / stripW[sIdx] else 1f
                    val r = (stripR[sIdx] * invW * 255f + 0.5f).toInt().coerceIn(0, 255)
                    val g = (stripG[sIdx] * invW * 255f + 0.5f).toInt().coerceIn(0, 255)
                    val b = (stripB[sIdx] * invW * 255f + 0.5f).toInt().coerceIn(0, 255)
                    rowOut[x] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                }
                outBitmap.setPixels(rowOut, 0, outW, 0, outY, outW, 1)
            }

            if (y1 >= h) break
            val carryRows = srTh - srStep
            if (carryRows > 0) {
                val srcStart = srStep * outW
                val copyCount = carryRows * outW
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

        return outBitmap
    }

    private fun packedLuma(px: Int): Float {
        val r = ((px ushr 16) and 0xFF)
        val g = ((px ushr 8) and 0xFF)
        val b = (px and 0xFF)
        return (77 * r + 150 * g + 29 * b) * (1f / (256f * 255f))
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
        val row = IntArray(w)
        val outBitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)

        val hasMask = subjectMask != null && subjectMask.hasSubject
        val maskW = subjectMask?.width ?: 0
        val maskH = subjectMask?.height ?: 0
        val maskArr = subjectMask?.weights

        for (y in 0 until h) {
            src.getPixels(row, 0, w, 0, y, w, 1)
            val my = if (hasMask) ((y * maskH) / h).coerceIn(0, maskH - 1) else 0
            for (x in 0 until w) {
                val px = row[x]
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
                row[x] = (0xFF shl 24) or (outR shl 16) or (outG shl 8) or outB
            }
            outBitmap.setPixels(row, 0, w, 0, y, w, 1)
        }

        return outBitmap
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

        // 1. Adaptive shadow lift & bright airy highlight roll-off (preserves clean daylight luminance)
        val shadowGain = if (luma < 0.44f) {
            val weight = (1f - luma / 0.44f).pow(1.45f)
            val liftAmp = when (isp.scene) {
                HonorAiScene.NIGHT -> 0.22f + isp.shadowLift * 0.18f
                HonorAiScene.PORTRAIT -> 0.12f + isp.shadowLift * 0.14f
                else -> 0.08f + isp.shadowLift * 0.11f
            }
            1f + weight * liftAmp * (1f - 0.20f * skinWeight)
        } else {
            1f
        }

        val highlightCompress = if (luma > 0.78f) {
            val t = ((luma - 0.78f) / 0.22f).coerceIn(0f, 1f)
            val recoverAmp = 0.035f + isp.highlightRecover * 0.065f
            1f - t * t * recoverAmp
        } else {
            1f
        }

        val hdrLuma = (luma * shadowGain * highlightCompress).coerceIn(0f, 1f)
        // Protect dark foliage/shadows (<0.38) so lifted dark detail is never pushed back down
        val shadowProtect = ((hdrLuma - 0.08f) / 0.30f).coerceIn(0f, 1f)
        val contrastStrength = (0.03f + isp.contrastBoost * 0.08f) *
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
            HonorAiScene.LANDSCAPE -> 0.11f + isp.vibrance * 0.12f
            HonorAiScene.MACRO_FOOD -> 0.13f + isp.vibrance * 0.12f
            HonorAiScene.DOCUMENT -> 0.02f
            HonorAiScene.PORTRAIT -> 0.07f + isp.vibrance * 0.07f
            HonorAiScene.NIGHT -> 0.09f + isp.vibrance * 0.09f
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
