package com.example

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.NetworkType
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import androidx.work.workDataOf
import com.example.camera.cloud.AutoEnhanceUploadWorker
import com.example.camera.cloud.CloudBackendClient
import com.example.camera.cloud.CloudEnhancementScheduler
import com.example.camera.cloud.EnhancementQueueStore
import com.example.camera.model.EnhancementJobRecord
import com.example.camera.model.EnhancementStatus
import com.example.camera.model.PhotoFormatOption
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class CloudAiEnhancementTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("optic600_prefs", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("optic600_ai_queue", Context.MODE_PRIVATE).edit().clear().commit()
        WorkManagerTestInitHelper.initializeTestWorkManager(context)
    }

    @Test
    fun backendUrlValidator_enforcesHttpsOnlyAndRejectsCleartext() {
        assertTrue(CloudBackendClient.isValidHttpsBackendUrl("https://cam-ai.example.com"))
        assertTrue(CloudBackendClient.isValidHttpsBackendUrl("https://api.example.com:8443/honor"))
        assertFalse(CloudBackendClient.isValidHttpsBackendUrl("http://cam-ai.example.com"))
        assertFalse(CloudBackendClient.isValidHttpsBackendUrl("https://user:pass@cam-ai.example.com"))
        assertFalse(CloudBackendClient.isValidHttpsBackendUrl("https://cam-ai.example.com?token=123"))
        assertFalse(CloudBackendClient.isValidHttpsBackendUrl(""))
        assertFalse(CloudBackendClient.isValidHttpsBackendUrl("not a url"))
    }

    @Test
    fun queueStore_persistsAndUpdatesJobStatuses() {
        val store = EnhancementQueueStore(context)
        val record = EnhancementJobRecord(
            id = "job_101",
            originalUri = "content://media/external/images/media/101",
            originalFileName = "OPTIC600_ORIG.jpg",
            status = EnhancementStatus.QUEUED,
            modeLabel = "Night sky"
        )
        store.upsert(record)
        assertEquals(EnhancementStatus.QUEUED, store.getById("job_101")?.status)

        store.updateStatus("job_101", EnhancementStatus.PROCESSING)
        val reloaded = EnhancementQueueStore(context)
        assertEquals(EnhancementStatus.PROCESSING, reloaded.getById("job_101")?.status)

        reloaded.updateStatus(
            id = "job_101",
            status = EnhancementStatus.ENHANCED,
            enhancedUri = "content://media/external/images/media/202",
            enhancedFileName = "OPTIC600_AI_ENH_202.jpg",
            summary = "Cloud AI (night sky) · Temp deleted on server"
        )
        val finalRecord = EnhancementQueueStore(context).getById("job_101")
        assertNotNull(finalRecord)
        assertEquals(EnhancementStatus.ENHANCED, finalRecord?.status)
        assertEquals("OPTIC600_AI_ENH_202.jpg", finalRecord?.enhancedFileName)
    }

    @Test
    fun scheduler_enqueuesPersistentWorkWithConnectedConstraint() {
        val sourceUri = Uri.parse("content://media/external/images/media/55")
        val record = CloudEnhancementScheduler.enqueuePhotoEnhancement(
            context = context,
            sourceUri = sourceUri,
            fileName = "OPTIC600_55.jpg",
            sceneMode = "night_sky",
            preserveStars = true,
            outputFormat = PhotoFormatOption.JPEG_MAX,
            backendBaseUrl = "https://cam-ai.example.com"
        )

        val infos = WorkManager.getInstance(context)
            .getWorkInfosByTag(record.id)
            .get()
        assertEquals(1, infos.size)
        val info = infos.first()
        assertEquals(WorkInfo.State.ENQUEUED, info.state)
        assertEquals(NetworkType.CONNECTED, info.constraints.requiredNetworkType)
    }

    @Test
    fun worker_failsSafelyWhenConsentMissingWithoutTouchingOriginal() = runTest {
        val store = EnhancementQueueStore(context)
        store.upsert(
            EnhancementJobRecord(
                id = "job_no_consent",
                originalUri = "content://media/external/images/media/77",
                originalFileName = "OPTIC600_77.jpg",
                status = EnhancementStatus.QUEUED
            )
        )

        val worker = TestListenableWorkerBuilder<AutoEnhanceUploadWorker>(context)
            .setInputData(
                workDataOf(
                    AutoEnhanceUploadWorker.KEY_JOB_ID to "job_no_consent",
                    AutoEnhanceUploadWorker.KEY_SOURCE_URI to "content://media/external/images/media/77",
                    AutoEnhanceUploadWorker.KEY_FILE_NAME to "OPTIC600_77.jpg",
                    AutoEnhanceUploadWorker.KEY_BACKEND_URL to "https://cam-ai.example.com"
                )
            )
            .build()

        val result = worker.doWork()
        assertTrue(result is ListenableWorker.Result.Failure)
        val updated = store.getById("job_no_consent")
        assertEquals(EnhancementStatus.FAILED, updated?.status)
        assertTrue(updated?.errorMessage?.contains("Original preserved", ignoreCase = true) == true)
    }
}
