package com.example.camera.cloud

import android.content.Context
import android.net.Uri
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.WorkerParameters
import com.example.camera.model.EnhancementStatus
import com.example.camera.model.PhotoFormatOption
import com.example.camera.storage.MediaStoreRepository

class AutoEnhanceUploadWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        // Never compete with active Camera2 video recording for CPU/NPU/storage bandwidth
        if (com.example.camera.engine.VideoRecordingStateGuard.isRecordingActive()) {
            return Result.retry()
        }

        val queueStore = EnhancementQueueStore(applicationContext)
        val storage = MediaStoreRepository(applicationContext)
        val prefs = applicationContext.getSharedPreferences("optic600_prefs", Context.MODE_PRIVATE)

        val jobId = inputData.getString(KEY_JOB_ID)
            ?: return Result.failure()
        val sourceUriString = inputData.getString(KEY_SOURCE_URI)
            ?: return failJob(queueStore, jobId, "Missing captured photo URI.")
        val sourceUri = runCatching { Uri.parse(sourceUriString) }.getOrElse {
            return failJob(queueStore, jobId, "Invalid source photo URI.")
        }

        val consentGranted = prefs.getBoolean("cloud_ai_consent_granted", false)
        val cloudAutoEnabled = prefs.getBoolean("cloud_auto_enhance_enabled", true)
        if (!consentGranted || !cloudAutoEnabled) {
            return failJob(queueStore, jobId, "Cloud AI upload consent not active. Original preserved.")
        }

        val backendUrl = prefs.getString("cloud_backend_base_url", null)
            ?.takeIf { it.isNotBlank() }
            ?: inputData.getString(KEY_BACKEND_URL).orEmpty()

        val mode = inputData.getString(KEY_SCENE_MODE) ?: "auto"
        val preserveStars = inputData.getBoolean(KEY_PRESERVE_STARS, true)
        val outputFormat = runCatching {
            PhotoFormatOption.valueOf(inputData.getString(KEY_OUTPUT_FORMAT) ?: PhotoFormatOption.JPEG_MAX.name)
        }.getOrDefault(PhotoFormatOption.JPEG_MAX)

        // Verify original still exists in MediaStore; never overwrite or delete it.
        val sourceReadable = runCatching {
            applicationContext.contentResolver.openInputStream(sourceUri)?.use { true } ?: false
        }.getOrDefault(false)
        if (!sourceReadable) {
            return failJob(queueStore, jobId, "Original photo is no longer readable.")
        }

        queueStore.updateStatus(
            id = jobId,
            status = EnhancementStatus.PROCESSING,
            errorMessage = null,
            attemptCount = runAttemptCount + 1
        )

        val outcome = if (CloudBackendClient.isValidHttpsBackendUrl(backendUrl)) {
            CloudBackendClient.enhancePhotoOverHttps(
                context = applicationContext,
                backendBaseUrl = backendUrl,
                sourceUri = sourceUri,
                mode = mode,
                preserveStars = preserveStars,
                outputFormat = outputFormat
            )
        } else {
            com.example.ai.GeminiPhotoEnhancer.enhanceUriWithFirebaseAi(
                context = applicationContext,
                sourceUri = sourceUri,
                mode = mode,
                preserveStars = preserveStars,
                outputFormat = outputFormat
            )
        }

        return when (outcome) {
            is CloudUploadOutcome.Success -> {
                val locationTag = prefs.getBoolean("location_tag", false)
                val location = if (locationTag) storage.getLastKnownCoarseLocation() else null
                val saved = storage.savePhotoBytes(
                    bytes = outcome.imageBytes,
                    mimeType = outcome.mimeType,
                    extension = outcome.extension,
                    prefix = "OPTIC600_AI_ENH",
                    location = location
                )
                if (saved != null) {
                    val (enhancedUri, enhancedName) = saved
                    val summary = buildString {
                        append("Gemini AI (${mode.replace('_', ' ')}) · ${outcome.width}×${outcome.height}")
                        if (outcome.serverDeletedTemp) {
                            append(" · Temp deleted on server")
                        }
                    }
                    queueStore.updateStatus(
                        id = jobId,
                        status = EnhancementStatus.ENHANCED,
                        enhancedUri = enhancedUri.toString(),
                        enhancedFileName = enhancedName,
                        summary = summary,
                        errorMessage = null,
                        attemptCount = runAttemptCount + 1
                    )
                    Result.success(
                        Data.Builder()
                            .putString(KEY_JOB_ID, jobId)
                            .putString(KEY_ENHANCED_URI, enhancedUri.toString())
                            .putString(KEY_ENHANCED_FILE_NAME, enhancedName)
                            .build()
                    )
                } else {
                    failJob(queueStore, jobId, "Could not save enhanced photo to gallery. Original preserved.")
                }
            }

            is CloudUploadOutcome.RetryableFailure -> {
                if (runAttemptCount < MAX_RETRY_ATTEMPTS) {
                    queueStore.updateStatus(
                        id = jobId,
                        status = EnhancementStatus.QUEUED,
                        errorMessage = "Waiting for network / retry (${outcome.reason})",
                        attemptCount = runAttemptCount + 1
                    )
                    Result.retry()
                } else {
                    failJob(queueStore, jobId, "${outcome.reason} (original preserved)")
                }
            }

            is CloudUploadOutcome.PermanentFailure -> {
                failJob(queueStore, jobId, "${outcome.reason} (original preserved)")
            }
        }
    }

    private fun failJob(
        store: EnhancementQueueStore,
        jobId: String,
        message: String
    ): Result {
        store.updateStatus(
            id = jobId,
            status = EnhancementStatus.FAILED,
            errorMessage = message,
            attemptCount = runAttemptCount + 1
        )
        return Result.failure(
            Data.Builder()
                .putString(KEY_JOB_ID, jobId)
                .putString(KEY_ERROR_MESSAGE, message)
                .build()
        )
    }

    companion object {
        const val KEY_JOB_ID = "job_id"
        const val KEY_SOURCE_URI = "source_uri"
        const val KEY_FILE_NAME = "file_name"
        const val KEY_SCENE_MODE = "scene_mode"
        const val KEY_PRESERVE_STARS = "preserve_stars"
        const val KEY_OUTPUT_FORMAT = "output_format"
        const val KEY_BACKEND_URL = "backend_url"
        const val KEY_ENHANCED_URI = "enhanced_uri"
        const val KEY_ENHANCED_FILE_NAME = "enhanced_file_name"
        const val KEY_ERROR_MESSAGE = "error_message"

        private const val MAX_RETRY_ATTEMPTS = 5
    }
}
