package com.example.camera.engine

import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.TotalCaptureResult
import android.media.Image
import android.net.Uri
import android.os.SystemClock
import android.util.Size
import com.example.camera.storage.MediaStoreRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

data class RawVideoProgress(
    val framesWritten: Int,
    val framesDropped: Int,
    val measuredFps: Float,
    val targetFps: Int,
    val size: Size
)

data class RawVideoSummary(
    val sequenceFolderName: String,
    val firstFrameUri: Uri?,
    val framesWritten: Int,
    val framesDropped: Int,
    val totalFrames: Int,
    val droppedPercent: Float,
    val measuredFps: Float,
    val targetFps: Int,
    val durationMs: Long,
    val startupLatencyMs: Long,
    val size: Size
)

/**
 * Genuine 16-bit Bayer CinemaDNG RAW video recorder using Camera2 ImageFormat.RAW_SENSOR + DngCreator.
 *
 * Uses bounded I/O concurrency and backpressure-aware frame dropping so writing full sensor Bayer
 * frames to storage never blocks the Camera2 handler thread, stalls preview, or causes OOM.
 */
class RawVideoRecorder(
    private val storage: MediaStoreRepository
) {
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val isActive = AtomicBoolean(false)
    private val inFlightSlots = Semaphore(3)

    private val pendingImages = ConcurrentHashMap<Long, Image>()
    private val pendingResults = ConcurrentHashMap<Long, TotalCaptureResult>()

    private val frameSequenceCounter = AtomicInteger(0)
    private val framesWritten = AtomicInteger(0)
    private val framesDropped = AtomicInteger(0)
    private val firstFrameUri = AtomicReference<Uri?>(null)

    @Volatile private var sequenceFolderName: String = ""
    @Volatile private var characteristics: CameraCharacteristics? = null
    @Volatile private var orientationDeg: Int = 90
    @Volatile private var targetFps: Int = 24
    @Volatile private var rawSize: Size = Size(1920, 1080)
    @Volatile private var pressRealtimeMs: Long = 0L
    @Volatile private var firstFrameSeen: Boolean = false
    @Volatile private var startupLatencyMs: Long = 0L
    @Volatile private var firstSensorTsNs: Long = 0L
    @Volatile private var lastSensorTsNs: Long = 0L
    @Volatile private var rollingStartNs: Long = 0L
    @Volatile private var rollingCount: Int = 0
    @Volatile private var lastProgressPushMs: Long = 0L
    @Volatile private var progressListener: ((RawVideoProgress) -> Unit)? = null

    fun isRecording(): Boolean = isActive.get()

    fun start(
        chars: CameraCharacteristics,
        size: Size,
        effectiveTargetFps: Int,
        orientationDegrees: Int,
        onProgress: (RawVideoProgress) -> Unit
    ): String {
        clearPendingBuffers()
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val folder = "OPTIC600_RAW_VID_$stamp"
        sequenceFolderName = folder
        characteristics = chars
        rawSize = size
        targetFps = effectiveTargetFps.coerceIn(5, 30)
        orientationDeg = orientationDegrees
        pressRealtimeMs = SystemClock.elapsedRealtime()
        firstFrameSeen = false
        startupLatencyMs = 0L
        firstSensorTsNs = 0L
        lastSensorTsNs = 0L
        rollingStartNs = 0L
        rollingCount = 0
        lastProgressPushMs = 0L
        frameSequenceCounter.set(0)
        framesWritten.set(0)
        framesDropped.set(0)
        firstFrameUri.set(null)
        progressListener = onProgress
        isActive.set(true)
        return folder
    }

    fun onRawImageAvailable(image: Image) {
        if (!isActive.get()) {
            runCatching { image.close() }
            return
        }
        val ts = image.timestamp
        if (!firstFrameSeen) {
            firstFrameSeen = true
            startupLatencyMs = (SystemClock.elapsedRealtime() - pressRealtimeMs).coerceAtLeast(1L)
        }
        if (firstSensorTsNs == 0L) firstSensorTsNs = ts
        lastSensorTsNs = ts

        // Evict stale unmatched images so ImageReader maxImages never starves
        if (pendingImages.size >= 3) {
            val oldestKey = pendingImages.keys.minOrNull()
            if (oldestKey != null) {
                pendingImages.remove(oldestKey)?.let { stale ->
                    runCatching { stale.close() }
                    framesDropped.incrementAndGet()
                }
            }
        }

        val matchingResult = pendingResults.remove(ts)
        if (matchingResult != null) {
            dispatchDngWrite(image, matchingResult, ts)
        } else {
            pendingImages[ts] = image
        }
    }

    fun onCaptureResultAvailable(result: TotalCaptureResult) {
        if (!isActive.get()) return
        val ts = result.get(TotalCaptureResult.SENSOR_TIMESTAMP) ?: return

        if (pendingResults.size > 16) {
            val oldest = pendingResults.keys.minOrNull()
            if (oldest != null) pendingResults.remove(oldest)
        }

        val matchingImage = pendingImages.remove(ts)
        if (matchingImage != null) {
            dispatchDngWrite(matchingImage, result, ts)
        } else {
            pendingResults[ts] = result
        }
    }

    private fun dispatchDngWrite(image: Image, result: TotalCaptureResult, sensorTsNs: Long) {
        val chars = characteristics
        if (chars == null || !inFlightSlots.tryAcquire()) {
            // Storage backpressure: cleanly drop & close RAW frame so preview & camera never freeze
            runCatching { image.close() }
            framesDropped.incrementAndGet()
            maybeEmitProgress(sensorTsNs, countedAsWritten = false)
            return
        }

        val seqIndex = frameSequenceCounter.incrementAndGet()
        val folder = sequenceFolderName
        val orient = orientationDeg

        ioScope.launch {
            try {
                val saved = storage.saveRawVideoDngFrame(
                    sequenceFolderName = folder,
                    frameIndex = seqIndex,
                    characteristics = chars,
                    captureResult = result,
                    rawImage = image,
                    orientationDeg = orient
                )
                if (saved != null) {
                    firstFrameUri.compareAndSet(null, saved.first)
                    framesWritten.incrementAndGet()
                    maybeEmitProgress(sensorTsNs, countedAsWritten = true)
                } else {
                    framesDropped.incrementAndGet()
                }
            } catch (_: Exception) {
                framesDropped.incrementAndGet()
            } finally {
                runCatching { image.close() }
                inFlightSlots.release()
            }
        }
    }

    private fun maybeEmitProgress(sensorTsNs: Long, countedAsWritten: Boolean) {
        if (rollingStartNs == 0L) {
            rollingStartNs = sensorTsNs
            rollingCount = 0
        }
        if (countedAsWritten) {
            rollingCount++
        }
        val nowMs = SystemClock.elapsedRealtime()
        val windowNs = sensorTsNs - rollingStartNs
        if (nowMs - lastProgressPushMs >= 450L && windowNs >= 300_000_000L) {
            lastProgressPushMs = nowMs
            val measured = ((rollingCount * 1_000_000_000.0) / windowNs.toDouble()).toFloat()
            rollingStartNs = sensorTsNs
            rollingCount = 0
            progressListener?.invoke(
                RawVideoProgress(
                    framesWritten = framesWritten.get(),
                    framesDropped = framesDropped.get(),
                    measuredFps = measured,
                    targetFps = targetFps,
                    size = rawSize
                )
            )
        }
    }

    fun stopAndFinalize(discard: Boolean = false): RawVideoSummary {
        isActive.set(false)
        clearPendingBuffers()

        // Wait briefly for in-flight DNG disk writes to finish cleanly (max 1.5s)
        val acquired = runCatching { inFlightSlots.tryAcquire(3, 1500L, TimeUnit.MILLISECONDS) }.getOrDefault(false)
        if (acquired) {
            inFlightSlots.release(3)
        }

        val written = framesWritten.get()
        val dropped = framesDropped.get()
        val total = written + dropped
        val dropPct = if (total > 0) (dropped * 100f / total).coerceIn(0f, 100f) else 0f
        val durationMs = if (lastSensorTsNs > firstSensorTsNs) {
            ((lastSensorTsNs - firstSensorTsNs) / 1_000_000L).coerceAtLeast(1L)
        } else {
            (SystemClock.elapsedRealtime() - pressRealtimeMs).coerceAtLeast(1L)
        }
        val measuredFps = if (written > 0) {
            (written.toFloat() / (durationMs / 1000f).coerceAtLeast(0.05f)).coerceAtMost(targetFps.toFloat())
        } else {
            0f
        }
        val summary = RawVideoSummary(
            sequenceFolderName = sequenceFolderName,
            firstFrameUri = if (discard) null else firstFrameUri.get(),
            framesWritten = written,
            framesDropped = dropped,
            totalFrames = total,
            droppedPercent = dropPct,
            measuredFps = measuredFps,
            targetFps = targetFps,
            durationMs = durationMs,
            startupLatencyMs = startupLatencyMs,
            size = rawSize
        )
        progressListener = null
        return summary
    }

    fun release() {
        isActive.set(false)
        clearPendingBuffers()
        ioScope.coroutineContext.cancelChildren()
    }

    private fun clearPendingBuffers() {
        pendingImages.values.forEach { img -> runCatching { img.close() } }
        pendingImages.clear()
        pendingResults.clear()
    }
}
