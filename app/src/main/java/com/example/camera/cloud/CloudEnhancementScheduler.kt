package com.example.camera.cloud

import android.content.Context
import android.net.Uri
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.example.camera.model.EnhancementJobRecord
import com.example.camera.model.EnhancementStatus
import com.example.camera.model.PhotoFormatOption
import java.util.UUID
import java.util.concurrent.TimeUnit

object CloudEnhancementScheduler {

    const val TAG_CLOUD_ENHANCE = "honor_cloud_ai_enhance"

    fun enqueuePhotoEnhancement(
        context: Context,
        sourceUri: Uri,
        fileName: String,
        sceneMode: String,
        preserveStars: Boolean,
        outputFormat: PhotoFormatOption,
        backendBaseUrl: String,
        existingJobId: String? = null
    ): EnhancementJobRecord {
        val jobId = existingJobId ?: "enh_${UUID.randomUUID()}"
        val record = EnhancementJobRecord(
            id = jobId,
            originalUri = sourceUri.toString(),
            originalFileName = fileName,
            status = EnhancementStatus.QUEUED,
            modeLabel = sceneMode.replace('_', ' ').replaceFirstChar { it.uppercase() }
        )

        val store = EnhancementQueueStore(context)
        store.upsert(record)

        val inputData = Data.Builder()
            .putString(AutoEnhanceUploadWorker.KEY_JOB_ID, jobId)
            .putString(AutoEnhanceUploadWorker.KEY_SOURCE_URI, sourceUri.toString())
            .putString(AutoEnhanceUploadWorker.KEY_FILE_NAME, fileName)
            .putString(AutoEnhanceUploadWorker.KEY_SCENE_MODE, sceneMode)
            .putBoolean(AutoEnhanceUploadWorker.KEY_PRESERVE_STARS, preserveStars)
            .putString(AutoEnhanceUploadWorker.KEY_OUTPUT_FORMAT, outputFormat.name)
            .putString(AutoEnhanceUploadWorker.KEY_BACKEND_URL, backendBaseUrl)
            .build()

        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()

        val workRequest = OneTimeWorkRequestBuilder<AutoEnhanceUploadWorker>()
            .setConstraints(constraints)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.SECONDS)
            .setInputData(inputData)
            .addTag(TAG_CLOUD_ENHANCE)
            .addTag(jobId)
            .build()

        WorkManager.getInstance(context).enqueueUniqueWork(
            uniqueWorkName(jobId),
            if (existingJobId != null) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP,
            workRequest
        )
        return record
    }

    fun cancelAllPending(context: Context) {
        WorkManager.getInstance(context).cancelAllWorkByTag(TAG_CLOUD_ENHANCE)
    }

    private fun uniqueWorkName(jobId: String): String = "optic600_$jobId"
}
