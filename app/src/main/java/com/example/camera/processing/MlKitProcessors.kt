package com.example.camera.processing

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import com.example.ai.GeminiPhotoEnhancer
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.segmentation.Segmentation
import com.google.mlkit.vision.segmentation.SegmentationMask
import com.google.mlkit.vision.segmentation.selfie.SelfieSegmenterOptions
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.nio.FloatBuffer
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.hypot

object MlKitProcessors {

    data class SubjectMask(
        val width: Int,
        val height: Int,
        val weights: FloatArray,
        val hasSubject: Boolean
    )

    suspend fun extractSubjectMask(src: Bitmap): SubjectMask? = withContext(Dispatchers.Default) {
        val segmenter = runCatching {
            val options = SelfieSegmenterOptions.Builder()
                .setDetectorMode(SelfieSegmenterOptions.SINGLE_IMAGE_MODE)
                .build()
            Segmentation.getClient(options)
        }.getOrNull() ?: return@withContext null
        val mask: SegmentationMask? = try {
            val inputImage = InputImage.fromBitmap(src, 0)
            suspendCancellableCoroutine { cont ->
                segmenter.process(inputImage)
                    .addOnSuccessListener { result ->
                        if (cont.isActive) cont.resume(result)
                    }
                    .addOnFailureListener {
                        if (cont.isActive) cont.resume(null)
                    }
            }
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { segmenter.close() }
        }

        val maskW = mask?.width ?: 0
        val maskH = mask?.height ?: 0
        val maskBuf: FloatBuffer? = mask?.buffer?.apply { rewind() }?.asFloatBuffer()
        if (maskBuf == null || maskW <= 0 || maskH <= 0) {
            return@withContext null
        }

        var maxConf = 0f
        var highConfCount = 0
        val arr = FloatArray(maskW * maskH)
        for (i in arr.indices) {
            val v = maskBuf.get().coerceIn(0f, 1f)
            arr[i] = v
            if (v > maxConf) maxConf = v
            if (v >= 0.55f) highConfCount++
        }
        val coverage = highConfCount.toFloat() / arr.size.coerceAtLeast(1).toFloat()
        SubjectMask(
            width = maskW,
            height = maskH,
            weights = arr,
            hasSubject = maxConf >= 0.48f && coverage >= 0.025f
        )
    }

    suspend fun applyPortraitBokeh(src: Bitmap): Bitmap = withContext(Dispatchers.Default) {
        val subjectMask = extractSubjectMask(src)
        val w = src.width
        val h = src.height
        val blurred = createSmoothBokehBitmap(src)

        val maskW = subjectMask?.width ?: 0
        val maskH = subjectMask?.height ?: 0
        val maskFloats = subjectMask?.weights
        val hasSubject = subjectMask?.hasSubject == true

        val srcPixels = IntArray(w * h)
        val blurPixels = IntArray(w * h)
        src.getPixels(srcPixels, 0, w, 0, 0, w, h)
        blurred.getPixels(blurPixels, 0, w, 0, 0, w, h)
        blurred.recycle()

        val outPixels = IntArray(w * h)
        val cx = w * 0.5f
        val cy = h * 0.44f
        val maxRad = hypot(w * 0.5f, h * 0.5f).coerceAtLeast(1f)

        for (y in 0 until h) {
            val rowOff = y * w
            val my = if (hasSubject && maskFloats != null) ((y * maskH) / h).coerceIn(0, maskH - 1) else 0
            for (x in 0 until w) {
                val idx = rowOff + x
                val alpha = if (hasSubject && maskFloats != null) {
                    val mx = ((x * maskW) / w).coerceIn(0, maskW - 1)
                    val conf = maskFloats[my * maskW + mx]
                    ((conf - 0.32f) / 0.42f).coerceIn(0f, 1f)
                } else {
                    // Graceful optical radial shallow depth-of-field bokeh fallback when no person is in frame
                    val distNorm = (hypot(x - cx, y - cy) / maxRad).coerceIn(0f, 1f)
                    (1f - ((distNorm - 0.28f) / 0.48f)).coerceIn(0f, 1f)
                }

                val fg = srcPixels[idx]
                val bg = blurPixels[idx]
                val fgR = (fg ushr 16) and 0xFF
                val fgG = (fg ushr 8) and 0xFF
                val fgB = fg and 0xFF
                val bgR = (bg ushr 16) and 0xFF
                val bgG = (bg ushr 8) and 0xFF
                val bgB = bg and 0xFF

                val r = (fgR * alpha + bgR * (1f - alpha)).toInt().coerceIn(0, 255)
                val g = (fgG * alpha + bgG * (1f - alpha)).toInt().coerceIn(0, 255)
                val b = (fgB * alpha + bgB * (1f - alpha)).toInt().coerceIn(0, 255)
                outPixels[idx] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
        }

        Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply {
            setPixels(outPixels, 0, w, 0, 0, w, h)
        }
    }

    private fun createSmoothBokehBitmap(src: Bitmap): Bitmap {
        val smallW = (src.width / 10).coerceAtLeast(32)
        val smallH = (src.height / 10).coerceAtLeast(32)
        val down = Bitmap.createScaledBitmap(src, smallW, smallH, true)
        val pass2 = Bitmap.createScaledBitmap(down, (smallW / 2).coerceAtLeast(16), (smallH / 2).coerceAtLeast(16), true)
        down.recycle()
        val upMid = Bitmap.createScaledBitmap(pass2, smallW, smallH, true)
        pass2.recycle()
        return Bitmap.createScaledBitmap(upMid, src.width, src.height, true).also {
            upMid.recycle()
        }
    }

    suspend fun extractDocumentText(context: Context, uri: Uri): Result<String> =
        withContext(Dispatchers.Default) {
            val bmp = GeminiPhotoEnhancer.decodeScaledOrientedBitmap(context, uri, maxEdgePx = 1600)
                ?: return@withContext Result.failure(IllegalArgumentException("Unable to decode image for OCR"))

            val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
            try {
                val inputImage = InputImage.fromBitmap(bmp, 0)
                val text = suspendCancellableCoroutine { cont ->
                    recognizer.process(inputImage)
                        .addOnSuccessListener { visionText ->
                            if (cont.isActive) cont.resume(visionText.text.trim())
                        }
                        .addOnFailureListener { err ->
                            if (cont.isActive) cont.resumeWithException(err)
                        }
                }
                if (text.isEmpty()) {
                    Result.failure(IllegalStateException("No readable text detected in this image."))
                } else {
                    Result.success(text)
                }
            } catch (e: Exception) {
                Result.failure(e)
            } finally {
                runCatching { recognizer.close() }
                if (!bmp.isRecycled) bmp.recycle()
            }
        }
}
