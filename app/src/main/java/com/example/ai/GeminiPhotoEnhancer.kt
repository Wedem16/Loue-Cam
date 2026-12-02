package com.example.ai

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import android.util.Log
import com.example.camera.model.PhotoFormatOption
import com.google.firebase.Firebase
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.ImagePart
import com.google.firebase.ai.type.QuotaExceededException
import com.google.firebase.ai.type.ResponseModality
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.ByteArrayOutputStream
import kotlin.math.max

object GeminiPhotoEnhancer {

    private const val TAG = "GeminiPhotoEnhancer"
    const val MAX_INPUT_EDGE_PX = 1536
    const val DEFAULT_TIMEOUT_MS = 60_000L

    const val AUTO_ENHANCE_NATURAL_PROMPT =
        "Subtly and naturally enhance this photograph: balance exposure, gently lift deep shadows without blowing highlights, and refine true-to-life color fidelity. Do NOT oversharpen edges, do NOT create HDR halos or crunchiness, and do NOT oversaturate colors. Preserve soft filmic micro-contrast, natural textures, and authentic skin tones."

    // Lazy initialization per Firebase AI Logic contract so Firebase.ai is only evaluated after App Check setup.
    private val imageEditModel: GenerativeModel by lazy {
        Firebase.ai.generativeModel(
            modelName = "gemini-nano-banana-2.1",
            generationConfig = generationConfig {
                responseModalities = listOf(ResponseModality.IMAGE)
            }
        )
    }

    suspend fun editBitmapWithGemini(
        inputBitmap: Bitmap,
        prompt: String,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS
    ): Result<Bitmap> {
        return try {
            val response = withTimeout(timeoutMs) {
                imageEditModel.generateContent(
                    content {
                        image(inputBitmap)
                        text(prompt)
                    }
                )
            }

            val editedBitmap = response.candidates.firstOrNull()
                ?.content?.parts?.filterIsInstance<ImagePart>()
                ?.firstOrNull()?.image

            if (editedBitmap != null) {
                Result.success(editedBitmap)
            } else {
                val modelMessage = response.text?.takeIf { it.isNotBlank() }
                    ?: "Gemini did not return an edited image."
                Result.failure(IllegalStateException(modelMessage))
            }
        } catch (_: TimeoutCancellationException) {
            Log.e(TAG, "Gemini photo edit timed out")
            Result.failure(IllegalStateException("Photo editing timed out after ${timeoutMs / 1000} seconds."))
        } catch (e: QuotaExceededException) {
            Log.e(TAG, "Gemini quota exceeded", e)
            Result.failure(
                IllegalStateException(
                    "Quota exceeded. Gemini image editing requires an active Firebase Blaze plan or available quota."
                )
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Gemini photo edit failed", e)
            Result.failure(IllegalStateException(e.localizedMessage ?: "AI photo editing failed."))
        }
    }

    suspend fun encodeBitmap(
        bitmap: Bitmap,
        photoFormat: PhotoFormatOption = PhotoFormatOption.JPEG_STANDARD
    ): Triple<ByteArray, String, String> = withContext(Dispatchers.IO) {
        val out = ByteArrayOutputStream()
        when (photoFormat) {
            PhotoFormatOption.PNG_LOSSLESS -> {
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                Triple(out.toByteArray(), "image/png", "png")
            }
            PhotoFormatOption.WEBP_LOSSLESS -> {
                val fmt = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    Bitmap.CompressFormat.WEBP_LOSSLESS
                } else {
                    @Suppress("DEPRECATION")
                    Bitmap.CompressFormat.WEBP
                }
                bitmap.compress(fmt, 100, out)
                Triple(out.toByteArray(), "image/webp", "webp")
            }
            PhotoFormatOption.WEBP_HIGH,
            PhotoFormatOption.HEIC_HIGH_EFFICIENCY -> {
                val fmt = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    Bitmap.CompressFormat.WEBP_LOSSY
                } else {
                    @Suppress("DEPRECATION")
                    Bitmap.CompressFormat.WEBP
                }
                bitmap.compress(fmt, 92, out)
                Triple(out.toByteArray(), "image/webp", "webp")
            }
            PhotoFormatOption.JPEG_MAX -> {
                bitmap.compress(Bitmap.CompressFormat.JPEG, 100, out)
                Triple(out.toByteArray(), "image/jpeg", "jpg")
            }
            PhotoFormatOption.JPEG_STANDARD,
            PhotoFormatOption.RAW_DNG,
            PhotoFormatOption.RAW_PLUS_JPEG -> {
                bitmap.compress(Bitmap.CompressFormat.JPEG, 95, out)
                Triple(out.toByteArray(), "image/jpeg", "jpg")
            }
        }
    }

    suspend fun decodeScaledOrientedBitmap(
        context: Context,
        uri: Uri,
        maxEdgePx: Int = MAX_INPUT_EDGE_PX
    ): Bitmap? = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            resolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, bounds)
            }

            if (bounds.outWidth > 0 && bounds.outHeight > 0) {
                val sampleSize = calculateInSampleSize(
                    bounds.outWidth,
                    bounds.outHeight,
                    maxEdgePx
                )
                val decodeOpts = BitmapFactory.Options().apply {
                    inSampleSize = sampleSize
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                }
                val rawBitmap = resolver.openInputStream(uri)?.use { stream ->
                    BitmapFactory.decodeStream(stream, null, decodeOpts)
                }
                if (rawBitmap != null) {
                    val oriented = applyExifOrientation(context, uri, rawBitmap)
                    return@withContext scaleDownIfNeeded(oriented, maxEdgePx)
                }
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val source = ImageDecoder.createSource(resolver, uri)
                val decoded = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                    val maxDim = max(info.size.width, info.size.height)
                    if (maxDim > maxEdgePx) {
                        val ratio = maxEdgePx.toFloat() / maxDim.toFloat()
                        decoder.setTargetSize(
                            (info.size.width * ratio).toInt().coerceAtLeast(1),
                            (info.size.height * ratio).toInt().coerceAtLeast(1)
                        )
                    }
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                }
                return@withContext decoded
            }
            null
        } catch (e: Exception) {
            Log.e(TAG, "Failed to decode photo URI: $uri", e)
            null
        }
    }

    fun scaleDownIfNeeded(bitmap: Bitmap, maxEdge: Int): Bitmap {
        val w = bitmap.width
        val h = bitmap.height
        val longest = max(w, h)
        if (longest <= maxEdge || longest <= 0) return bitmap
        val scale = maxEdge.toFloat() / longest.toFloat()
        val targetW = (w * scale).toInt().coerceAtLeast(1)
        val targetH = (h * scale).toInt().coerceAtLeast(1)
        val scaled = Bitmap.createScaledBitmap(bitmap, targetW, targetH, true)
        if (scaled !== bitmap) {
            bitmap.recycle()
        }
        return scaled
    }

    private fun applyExifOrientation(context: Context, uri: Uri, bitmap: Bitmap): Bitmap {
        val resolver = context.contentResolver
        val orientation = try {
            resolver.openInputStream(uri)?.use { stream ->
                ExifInterface(stream).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL
                )
            } ?: ExifInterface.ORIENTATION_NORMAL
        } catch (_: Exception) {
            ExifInterface.ORIENTATION_NORMAL
        }

        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.preScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.preScale(1f, -1f)
            else -> return bitmap
        }

        return try {
            val rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
            if (rotated !== bitmap) {
                bitmap.recycle()
            }
            rotated
        } catch (_: Exception) {
            bitmap
        }
    }

    private fun calculateInSampleSize(width: Int, height: Int, maxEdge: Int): Int {
        var inSampleSize = 1
        while (max(width / inSampleSize, height / inSampleSize) > maxEdge * 2) {
            inSampleSize *= 2
        }
        return inSampleSize
    }
}
