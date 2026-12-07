package com.example.camera.cloud

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import com.example.ai.GeminiPhotoEnhancer
import com.example.camera.model.PhotoFormatOption
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.ConnectionSpec
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.URI
import java.util.concurrent.TimeUnit

sealed interface CloudUploadOutcome {
    data class Success(
        val imageBytes: ByteArray,
        val mimeType: String,
        val extension: String,
        val width: Int,
        val height: Int,
        val serverDeletedTemp: Boolean,
        val modelName: String
    ) : CloudUploadOutcome

    data class RetryableFailure(val reason: String) : CloudUploadOutcome
    data class PermanentFailure(val reason: String) : CloudUploadOutcome
}

data class PreparedUploadPayload(
    val bytes: ByteArray,
    val mimeType: String,
    val extension: String,
    val width: Int,
    val height: Int
)

object CloudBackendClient {

    const val MAX_UPLOAD_BYTES = 24 * 1024 * 1024
    const val MAX_SOURCE_STREAM_BYTES = 50 * 1024 * 1024
    const val MAX_UPLOAD_EDGE_PX = 2560
    const val UPLOAD_JPEG_QUALITY = 92

    private val ALLOWED_SOURCE_MIMES = setOf(
        "image/jpeg",
        "image/jpg",
        "image/png",
        "image/webp",
        "image/heic",
        "image/heif"
    )

    private val ALLOWED_RESPONSE_MIMES = mapOf(
        "image/jpeg" to "jpg",
        "image/jpg" to "jpg",
        "image/png" to "png",
        "image/webp" to "webp"
    )

    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectionSpecs(listOf(ConnectionSpec.MODERN_TLS, ConnectionSpec.COMPATIBLE_TLS))
            .connectTimeout(25, TimeUnit.SECONDS)
            .writeTimeout(90, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .callTimeout(150, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }

    /**
     * Enforces strict HTTPS backend URL validation:
     * - Rejects empty strings, http://, ftp://, query strings, fragments, and embedded credentials
     */
    fun isValidHttpsBackendUrl(rawUrl: String): Boolean {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty() || trimmed.any { it.isWhitespace() }) return false
        return try {
            val uri = URI(trimmed)
            val scheme = uri.scheme?.lowercase()
            val host = uri.host
            scheme == "https" &&
                !host.isNullOrBlank() &&
                uri.userInfo.isNullOrEmpty() &&
                uri.query == null &&
                uri.fragment == null
        } catch (_: Exception) {
            false
        }
    }

    fun normalizeBaseUrl(rawUrl: String): String {
        return rawUrl.trim().trimEnd('/')
    }

    /**
     * Validates source image MIME/size and produces a balanced high-detail upload payload
     * capped cleanly without crushing skin texture, hair, or pinpoint stars.
     */
    suspend fun prepareImageForUpload(
        context: Context,
        sourceUri: Uri
    ): Result<PreparedUploadPayload> = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        val reportedMime = resolver.getType(sourceUri)?.lowercase()
        if (reportedMime != null && reportedMime !in ALLOWED_SOURCE_MIMES) {
            return@withContext Result.failure(
                IllegalArgumentException("Unsupported source format ($reportedMime). Allowed: JPEG, PNG, WebP, HEIC.")
            )
        }

        val streamSize = runCatching {
            resolver.openAssetFileDescriptor(sourceUri, "r")?.use { it.length }
        }.getOrNull() ?: -1L
        if (streamSize > MAX_SOURCE_STREAM_BYTES) {
            return@withContext Result.failure(
                IllegalArgumentException("Source image exceeds ${MAX_SOURCE_STREAM_BYTES / (1024 * 1024)} MB safety limit.")
            )
        }

        val decoded = GeminiPhotoEnhancer.decodeScaledOrientedBitmap(
            context = context,
            uri = sourceUri,
            maxEdgePx = MAX_UPLOAD_EDGE_PX
        ) ?: return@withContext Result.failure(
            IllegalStateException("Unable to read or decode source photo.")
        )

        try {
            val out = ByteArrayOutputStream()
            val (format, mime, ext) = if (reportedMime == "image/webp" && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                Triple(Bitmap.CompressFormat.WEBP_LOSSY, "image/webp", "webp")
            } else {
                Triple(Bitmap.CompressFormat.JPEG, "image/jpeg", "jpg")
            }

            var quality = UPLOAD_JPEG_QUALITY
            decoded.compress(format, quality, out)
            while (out.size() > MAX_UPLOAD_BYTES && quality > 74) {
                out.reset()
                quality -= 6
                decoded.compress(format, quality, out)
            }

            val bytes = out.toByteArray()
            if (bytes.isEmpty() || bytes.size > MAX_UPLOAD_BYTES) {
                return@withContext Result.failure(
                    IllegalStateException("Prepared upload payload exceeds backend upload limit.")
                )
            }
            Result.success(
                PreparedUploadPayload(
                    bytes = bytes,
                    mimeType = mime,
                    extension = ext,
                    width = decoded.width,
                    height = decoded.height
                )
            )
        } finally {
            if (!decoded.isRecycled) {
                decoded.recycle()
            }
        }
    }

    suspend fun enhancePhotoOverHttps(
        context: Context,
        backendBaseUrl: String,
        sourceUri: Uri,
        mode: String,
        preserveStars: Boolean,
        outputFormat: PhotoFormatOption = PhotoFormatOption.JPEG_MAX
    ): CloudUploadOutcome = withContext(Dispatchers.IO) {
        if (!isValidHttpsBackendUrl(backendBaseUrl)) {
            return@withContext CloudUploadOutcome.PermanentFailure(
                "Invalid backend URL. Configure a valid https:// server URL in Settings."
            )
        }

        val payload = prepareImageForUpload(context, sourceUri).getOrElse { err ->
            return@withContext CloudUploadOutcome.PermanentFailure(
                err.localizedMessage ?: "Failed preparing image for upload."
            )
        }

        val endpoint = "${normalizeBaseUrl(backendBaseUrl)}/api/v1/enhance"
        val body = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart(
                "image",
                "capture.${payload.extension}",
                payload.bytes.toRequestBody(payload.mimeType.toMediaType())
            )
            .addFormDataPart("mode", mode)
            .addFormDataPart("preserve_stars", preserveStars.toString())
            .addFormDataPart("keep_skin_texture", "true")
            .build()

        executeImageRequest(
            endpoint = endpoint,
            multipartBody = body,
            targetFormat = outputFormat
        )
    }

    suspend fun editBitmapOverHttps(
        backendBaseUrl: String,
        inputBitmap: Bitmap,
        prompt: String
    ): Result<Bitmap> = withContext(Dispatchers.IO) {
        if (!isValidHttpsBackendUrl(backendBaseUrl)) {
            return@withContext Result.failure(
                IllegalStateException("Configure your HTTPS AI Backend URL in Settings before using Cloud Studio edits, or tap HONOR AI (Offline).")
            )
        }
        val normalized = GeminiPhotoEnhancer.scaleDownIfNeeded(inputBitmap, MAX_UPLOAD_EDGE_PX, recycleSource = false)
        val out = ByteArrayOutputStream()
        normalized.compress(Bitmap.CompressFormat.JPEG, UPLOAD_JPEG_QUALITY, out)
        val jpegBytes = out.toByteArray()

        val endpoint = "${normalizeBaseUrl(backendBaseUrl)}/api/v1/edit"
        val body = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("image", "edit_source.jpg", jpegBytes.toRequestBody("image/jpeg".toMediaType()))
            .addFormDataPart("prompt", prompt.take(800))
            .build()

        when (val outcome = executeImageRequest(endpoint, body, PhotoFormatOption.JPEG_MAX)) {
            is CloudUploadOutcome.Success -> {
                val bmp = BitmapFactory.decodeByteArray(outcome.imageBytes, 0, outcome.imageBytes.size)
                if (bmp != null) {
                    Result.success(bmp)
                } else {
                    Result.failure(IllegalStateException("Backend returned an unreadable image."))
                }
            }
            is CloudUploadOutcome.RetryableFailure -> Result.failure(IllegalStateException(outcome.reason))
            is CloudUploadOutcome.PermanentFailure -> Result.failure(IllegalStateException(outcome.reason))
        }
    }

    private fun executeImageRequest(
        endpoint: String,
        multipartBody: MultipartBody,
        targetFormat: PhotoFormatOption
    ): CloudUploadOutcome {
        return try {
            val request = Request.Builder()
                .url(endpoint)
                .post(multipartBody)
                .header("Accept", "image/jpeg, image/png, image/webp")
                .header("X-Client-App", "Optic600-Android")
                .build()

            httpClient.newCall(request).execute().use { response ->
                val code = response.code
                val respBytes = response.body?.bytes()
                if (!response.isSuccessful) {
                    val serverError = extractErrorMessage(respBytes)
                        ?: "Server returned HTTP $code"
                    return when {
                        code == 408 || code == 429 || code >= 500 ->
                            CloudUploadOutcome.RetryableFailure(serverError)
                        else ->
                            CloudUploadOutcome.PermanentFailure(serverError)
                    }
                }

                if (respBytes == null || respBytes.size < 256) {
                    return CloudUploadOutcome.RetryableFailure("Backend returned an empty response.")
                }

                val contentType = response.header("Content-Type")
                    ?.substringBefore(';')
                    ?.trim()
                    ?.lowercase()
                val mappedExt = ALLOWED_RESPONSE_MIMES[contentType]
                    ?: return CloudUploadOutcome.PermanentFailure(
                        "Invalid response image format: ${contentType ?: "unknown"}"
                    )

                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(respBytes, 0, respBytes.size, bounds)
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
                    return CloudUploadOutcome.PermanentFailure("Backend returned corrupted image data.")
                }

                val (finalBytes, finalMime, finalExt) = transcodeIfNeeded(
                    rawBytes = respBytes,
                    rawMime = contentType ?: "image/jpeg",
                    rawExt = mappedExt,
                    targetFormat = targetFormat
                )

                CloudUploadOutcome.Success(
                    imageBytes = finalBytes,
                    mimeType = finalMime,
                    extension = finalExt,
                    width = bounds.outWidth,
                    height = bounds.outHeight,
                    serverDeletedTemp = response.header("X-Temp-File-Deleted").equals("true", ignoreCase = true),
                    modelName = response.header("X-AI-Model") ?: "HONOR Cloud AI"
                )
            }
        } catch (e: SocketTimeoutException) {
            CloudUploadOutcome.RetryableFailure("HTTPS upload timed out: ${e.localizedMessage ?: "timeout"}")
        } catch (e: IOException) {
            CloudUploadOutcome.RetryableFailure("Network error during upload: ${e.localizedMessage ?: "offline"}")
        } catch (e: Exception) {
            CloudUploadOutcome.PermanentFailure(e.localizedMessage ?: "Unexpected HTTPS upload error")
        }
    }

    private fun transcodeIfNeeded(
        rawBytes: ByteArray,
        rawMime: String,
        rawExt: String,
        targetFormat: PhotoFormatOption
    ): Triple<ByteArray, String, String> {
        val desiredMime = when (targetFormat) {
            PhotoFormatOption.PNG_LOSSLESS -> "image/png"
            PhotoFormatOption.WEBP_LOSSLESS,
            PhotoFormatOption.WEBP_HIGH -> "image/webp"
            else -> "image/jpeg"
        }
        if (rawMime == desiredMime) {
            return Triple(rawBytes, rawMime, rawExt)
        }
        val bmp = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size)
            ?: return Triple(rawBytes, rawMime, rawExt)
        return try {
            val out = ByteArrayOutputStream()
            when (targetFormat) {
                PhotoFormatOption.PNG_LOSSLESS -> {
                    bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
                    Triple(out.toByteArray(), "image/png", "png")
                }
                PhotoFormatOption.WEBP_LOSSLESS -> {
                    val fmt = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        Bitmap.CompressFormat.WEBP_LOSSLESS
                    } else {
                        @Suppress("DEPRECATION")
                        Bitmap.CompressFormat.WEBP
                    }
                    bmp.compress(fmt, 100, out)
                    Triple(out.toByteArray(), "image/webp", "webp")
                }
                PhotoFormatOption.WEBP_HIGH -> {
                    val fmt = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        Bitmap.CompressFormat.WEBP_LOSSY
                    } else {
                        @Suppress("DEPRECATION")
                        Bitmap.CompressFormat.WEBP
                    }
                    bmp.compress(fmt, 94, out)
                    Triple(out.toByteArray(), "image/webp", "webp")
                }
                else -> {
                    bmp.compress(Bitmap.CompressFormat.JPEG, 96, out)
                    Triple(out.toByteArray(), "image/jpeg", "jpg")
                }
            }
        } finally {
            if (!bmp.isRecycled) bmp.recycle()
        }
    }

    private fun extractErrorMessage(bytes: ByteArray?): String? {
        if (bytes == null || bytes.isEmpty()) return null
        return try {
            val json = JSONObject(bytes.decodeToString())
            json.optString("error").takeIf { it.isNotBlank() }
        } catch (_: Exception) {
            null
        }
    }
}
