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
import com.example.camera.cloud.CloudBackendClient
import com.example.camera.cloud.CloudUploadOutcome
import com.example.camera.model.PhotoFormatOption
import com.google.firebase.Firebase
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.ImagePart
import com.google.firebase.ai.type.QuotaExceededException
import com.google.firebase.ai.type.RequestTimeoutException
import com.google.firebase.ai.type.ResponseModality
import com.google.firebase.ai.type.ServerException
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import kotlin.math.max

/**
 * Photo decoding/encoding helpers and Gemini AI photo enhancement/editing via Firebase AI Logic
 * (with optional custom HTTPS backend routing when configured by the user).
 */
object GeminiPhotoEnhancer {

    private const val TAG = "GeminiPhotoEnhancer"
    private const val IMAGE_MODEL = "gemini-nano-banana-2.1"
    const val MAX_INPUT_EDGE_PX = 1536
    const val DEFAULT_TIMEOUT_MS = 90_000L
    private const val MAX_IN_MEMORY_STREAM_BYTES = 32 * 1024 * 1024

    const val AUTO_ENHANCE_NATURAL_PROMPT =
        "Subtly and naturally enhance this photograph: improve clarity and fine details, reduce image noise and compression artifacts, and balance exposure and dynamic range naturally. Preserve exact facial identity, facial structure, natural skin texture, hair, clothing, and background details without artificial smoothing, oversharpening, or oversaturation."

    const val NIGHT_SKY_ENHANCE_PROMPT =
        "Naturally clean this night photograph: remove random white/colored sensor noise and hot pixels in dark skies while strictly preserving genuine stars, star brightness, natural night-sky darkness, foreground subjects, and original composition. Do NOT invent fake stars, over-brighten the sky, or create HDR halos."

    private val imageEditModel: GenerativeModel by lazy {
        Firebase.ai.generativeModel(
            modelName = IMAGE_MODEL,
            generationConfig = generationConfig {
                responseModalities = listOf(ResponseModality.IMAGE)
            }
        )
    }

    suspend fun editBitmapWithGemini(
        context: Context,
        inputBitmap: Bitmap,
        prompt: String,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS
    ): Result<Bitmap> {
        if (inputBitmap.isRecycled) {
            return Result.failure(IllegalStateException("Selected photo is no longer available in memory. Please re-select the photo."))
        }
        if (prompt.isBlank()) {
            return Result.failure(IllegalArgumentException("Enter a prompt describing how to edit the photo."))
        }

        val prefs = context.getSharedPreferences("optic600_prefs", Context.MODE_PRIVATE)
        val backendUrl = prefs.getString("cloud_backend_base_url", null).orEmpty()
        val consentGranted = prefs.getBoolean("cloud_ai_consent_granted", false)

        val normalizedInput = withContext(Dispatchers.Default) {
            prepareBitmapForInference(inputBitmap)
        }

        // If the user explicitly configured a custom HTTPS backend and consented, honor that endpoint.
        if (consentGranted && CloudBackendClient.isValidHttpsBackendUrl(backendUrl)) {
            return try {
                withTimeout(timeoutMs) {
                    CloudBackendClient.editBitmapOverHttps(
                        backendBaseUrl = backendUrl,
                        inputBitmap = normalizedInput,
                        prompt = prompt
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "HTTPS AI studio edit failed", e)
                Result.failure(IllegalStateException(e.localizedMessage ?: "Cloud AI photo editing failed."))
            }
        }

        // Default cloud AI path: Firebase AI Logic (Gemini API + App Check, no API key required)
        return try {
            val response = withTimeout(timeoutMs) {
                imageEditModel.generateContent(
                    content {
                        image(normalizedInput)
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
                Result.failure(
                    IllegalStateException("Gemini did not return an edited image. Try rephrasing your prompt.")
                )
            }
        } catch (e: TimeoutCancellationException) {
            Log.e(TAG, "Gemini image edit timed out after ${timeoutMs}ms", e)
            Result.failure(IllegalStateException("Image editing timed out after ${timeoutMs / 1000}s. Please try again."))
        } catch (e: QuotaExceededException) {
            Log.e(TAG, "Gemini quota exceeded during image edit", e)
            Result.failure(IllegalStateException("Rate limit or quota exceeded. Please try again later."))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Firebase AI image editing failed", e)
            Result.failure(IllegalStateException(e.localizedMessage ?: "Gemini photo editing failed."))
        }
    }

    suspend fun enhanceUriWithFirebaseAi(
        context: Context,
        sourceUri: Uri,
        mode: String,
        preserveStars: Boolean,
        outputFormat: PhotoFormatOption = PhotoFormatOption.JPEG_MAX
    ): CloudUploadOutcome {
        val decoded = decodeScaledOrientedBitmap(
            context = context,
            uri = sourceUri,
            maxEdgePx = MAX_INPUT_EDGE_PX
        ) ?: return CloudUploadOutcome.PermanentFailure("Unable to decode captured photo for Gemini enhancement.")

        val normalizedInput = withContext(Dispatchers.Default) {
            prepareBitmapForInference(decoded)
        }
        if (normalizedInput !== decoded && !decoded.isRecycled) {
            decoded.recycle()
        }

        val instruction = if (mode == "night_sky" || preserveStars) {
            NIGHT_SKY_ENHANCE_PROMPT
        } else {
            AUTO_ENHANCE_NATURAL_PROMPT
        }

        return try {
            val response = withTimeout(DEFAULT_TIMEOUT_MS) {
                imageEditModel.generateContent(
                    content {
                        image(normalizedInput)
                        text(instruction)
                    }
                )
            }
            val editedBitmap = response.candidates.firstOrNull()
                ?.content?.parts?.filterIsInstance<ImagePart>()
                ?.firstOrNull()?.image
                ?: return CloudUploadOutcome.PermanentFailure("Gemini returned no enhanced image output.")

            val (bytes, mime, ext) = encodeBitmap(editedBitmap, outputFormat)
            val width = editedBitmap.width
            val height = editedBitmap.height
            if (!editedBitmap.isRecycled) {
                editedBitmap.recycle()
            }
            CloudUploadOutcome.Success(
                imageBytes = bytes,
                mimeType = mime,
                extension = ext,
                width = width,
                height = height,
                serverDeletedTemp = false,
                modelName = IMAGE_MODEL
            )
        } catch (e: TimeoutCancellationException) {
            Log.w(TAG, "Gemini enhancement timed out; eligible for WorkManager retry", e)
            CloudUploadOutcome.RetryableFailure("Gemini enhancement timed out")
        } catch (e: RequestTimeoutException) {
            Log.w(TAG, "Gemini request timed out; eligible for WorkManager retry", e)
            CloudUploadOutcome.RetryableFailure("Gemini request timed out")
        } catch (e: QuotaExceededException) {
            Log.w(TAG, "Gemini quota exceeded; eligible for WorkManager retry", e)
            CloudUploadOutcome.RetryableFailure("Rate limit exceeded")
        } catch (e: IOException) {
            Log.w(TAG, "Network I/O error during Gemini enhancement; eligible for WorkManager retry", e)
            CloudUploadOutcome.RetryableFailure(e.localizedMessage ?: "Offline or network interrupted")
        } catch (e: ServerException) {
            Log.e(TAG, "Gemini server exception during enhancement", e)
            if (GeminiSceneAdvisor.isTransientAiFailure(e)) {
                CloudUploadOutcome.RetryableFailure(e.localizedMessage ?: "Temporary Gemini server overload")
            } else {
                CloudUploadOutcome.PermanentFailure(e.localizedMessage ?: "Firebase AI / App Check configuration error")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Gemini enhancement failed", e)
            CloudUploadOutcome.PermanentFailure(e.localizedMessage ?: "Gemini enhancement failed")
        } finally {
            if (!normalizedInput.isRecycled) {
                normalizedInput.recycle()
            }
        }
    }

    private fun prepareBitmapForInference(bitmap: Bitmap): Bitmap {
        val scaled = scaleDownIfNeeded(bitmap, MAX_INPUT_EDGE_PX, recycleSource = false)
        val isSoftwareArgb = scaled.config == Bitmap.Config.ARGB_8888
        if (isSoftwareArgb) return scaled
        return scaled.copy(Bitmap.Config.ARGB_8888, false) ?: scaled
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

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            try {
                val source = ImageDecoder.createSource(resolver, uri)
                val decoded = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                    val maxDim = max(info.size.width, info.size.height)
                    if (maxDim > maxEdgePx && maxDim > 0) {
                        val ratio = maxEdgePx.toFloat() / maxDim.toFloat()
                        decoder.setTargetSize(
                            (info.size.width * ratio).toInt().coerceAtLeast(1),
                            (info.size.height * ratio).toInt().coerceAtLeast(1)
                        )
                    }
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                }
                val softwareArgb = if (decoded.config != Bitmap.Config.ARGB_8888) {
                    val copied = decoded.copy(Bitmap.Config.ARGB_8888, false)
                    if (copied != null && copied !== decoded) {
                        decoded.recycle()
                    }
                    copied ?: decoded
                } else {
                    decoded
                }
                return@withContext scaleDownIfNeeded(softwareArgb, maxEdgePx, recycleSource = true)
            } catch (e: Exception) {
                Log.w(TAG, "ImageDecoder failed for $uri, falling back to BitmapFactory", e)
            }
        }

        try {
            val bytes = resolver.openInputStream(uri)?.use { stream ->
                readStreamWithLimit(stream, MAX_IN_MEMORY_STREAM_BYTES)
            }
            if (bytes != null) {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                if (bounds.outWidth > 0 && bounds.outHeight > 0) {
                    val sampleSize = calculateInSampleSize(bounds.outWidth, bounds.outHeight, maxEdgePx)
                    val decodeOpts = BitmapFactory.Options().apply {
                        inSampleSize = sampleSize
                        inPreferredConfig = Bitmap.Config.ARGB_8888
                    }
                    val rawBitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts)
                    if (rawBitmap != null) {
                        val oriented = applyExifOrientation(ByteArrayInputStream(bytes), rawBitmap)
                        return@withContext scaleDownIfNeeded(oriented, maxEdgePx, recycleSource = true)
                    }
                }
            }

            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            resolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, bounds)
            }
            if (bounds.outWidth > 0 && bounds.outHeight > 0) {
                val sampleSize = calculateInSampleSize(bounds.outWidth, bounds.outHeight, maxEdgePx)
                val decodeOpts = BitmapFactory.Options().apply {
                    inSampleSize = sampleSize
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                }
                val rawBitmap = resolver.openInputStream(uri)?.use { stream ->
                    BitmapFactory.decodeStream(stream, null, decodeOpts)
                }
                if (rawBitmap != null) {
                    val oriented = resolver.openInputStream(uri)?.use { exifStream ->
                        applyExifOrientation(exifStream, rawBitmap)
                    } ?: rawBitmap
                    return@withContext scaleDownIfNeeded(oriented, maxEdgePx, recycleSource = true)
                }
            }
            null
        } catch (e: Exception) {
            Log.e(TAG, "Failed to decode photo URI: $uri", e)
            null
        }
    }

    fun scaleDownIfNeeded(
        bitmap: Bitmap,
        maxEdge: Int,
        recycleSource: Boolean = false
    ): Bitmap {
        val w = bitmap.width
        val h = bitmap.height
        val longest = max(w, h)
        if (longest <= maxEdge || longest <= 0) return bitmap
        val scale = maxEdge.toFloat() / longest.toFloat()
        val targetW = (w * scale).toInt().coerceAtLeast(1)
        val targetH = (h * scale).toInt().coerceAtLeast(1)
        val scaled = Bitmap.createScaledBitmap(bitmap, targetW, targetH, true)
        if (recycleSource && scaled !== bitmap) {
            bitmap.recycle()
        }
        return scaled
    }

    private fun readStreamWithLimit(stream: InputStream, maxBytes: Int): ByteArray? {
        val buffer = ByteArray(16 * 1024)
        val out = ByteArrayOutputStream()
        var total = 0
        while (true) {
            val read = stream.read(buffer)
            if (read == -1) break
            total += read
            if (total > maxBytes) {
                return null
            }
            out.write(buffer, 0, read)
        }
        return out.toByteArray()
    }

    private fun applyExifOrientation(stream: InputStream, bitmap: Bitmap): Bitmap {
        val orientation = try {
            ExifInterface(stream).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL
            )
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
