package com.example.camera.engine

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.Image
import android.media.MediaRecorder
import android.net.Uri
import android.os.SystemClock
import android.util.Size
import com.example.camera.storage.MediaStoreRepository
import com.example.camera.storage.VideoOutputTarget
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.pow
import kotlin.math.roundToInt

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
    val audioUri: Uri?,
    val previewStreamPath: String?,
    val framesWritten: Int,
    val framesDropped: Int,
    val totalFrames: Int,
    val droppedPercent: Float,
    val measuredFps: Float,
    val targetFps: Int,
    val durationMs: Long,
    val startupLatencyMs: Long,
    val size: Size,
    val orientationDeg: Int
)

/**
 * Genuine 16-bit Bayer CinemaDNG RAW video recorder using Camera2 ImageFormat.RAW_SENSOR + DngCreator.
 *
 * Saves every captured sensor frame as a true uncompressed 16-bit Adobe .DNG file inside
 * `Documents/Optic600_RAW/<clip>/` alongside synchronized 48kHz 16-bit PCM `AUDIO.wav` and
 * `clip_meta.json`, while writing a lightweight indexed preview stream in app cache for instant
 * smooth in-app video playback (zero Gallery still-picture spam and zero fake HEVC transcoding).
 */
class RawVideoRecorder(
    private val context: Context,
    private val storage: MediaStoreRepository
) {
    private val ioExecutor = Executors.newFixedThreadPool(3) { r ->
        Thread(r, "Optic600DngWriter").apply {
            priority = Thread.NORM_PRIORITY
            isDaemon = true
        }
    }
    private val isActive = AtomicBoolean(false)
    private val inFlightSlots = Semaphore(4)

    private val pendingImages = ConcurrentHashMap<Long, Image>()
    private val pendingResults = ConcurrentHashMap<Long, TotalCaptureResult>()
    private val previewWriteLock = Any()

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

    private var previewStreamFile: File? = null
    private var previewStreamOut: DataOutputStream? = null

    // Synchronized uncompressed PCM WAV audio recorder
    private val audioRecording = AtomicBoolean(false)
    private var audioThread: Thread? = null
    private var audioTarget: VideoOutputTarget? = null
    @Volatile private var audioRecordedBytes: Long = 0L

    fun isRecording(): Boolean = isActive.get()

    fun start(
        chars: CameraCharacteristics,
        size: Size,
        effectiveTargetFps: Int,
        orientationDegrees: Int,
        recordAudio: Boolean,
        onProgress: (RawVideoProgress) -> Unit
    ): String {
        clearPendingBuffers()
        closePreviewStreamQuietly()
        stopAudioCaptureQuietly(discard = true)

        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val folder = "OPTIC600_RAW_$stamp"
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

        // Prepare fast in-app playback preview stream in app cache (auto-pruned to last 6 clips)
        val cacheDir = File(context.cacheDir, "raw_previews").apply { mkdirs() }
        pruneOldPreviewCaches(cacheDir, keepLatest = 5)
        val pFile = File(cacheDir, "$folder.rvid")
        previewStreamFile = pFile
        previewStreamOut = runCatching {
            DataOutputStream(BufferedOutputStream(FileOutputStream(pFile), 32 * 1024))
        }.getOrNull()

        isActive.set(true)

        if (recordAudio) {
            startPcmWavAudioCapture(folder)
        }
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
        if (pendingImages.size >= 4) {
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

        if (pendingResults.size > 20) {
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
            runCatching { image.close() }
            framesDropped.incrementAndGet()
            maybeEmitProgress(sensorTsNs, countedAsWritten = false)
            return
        }

        val seqIndex = frameSequenceCounter.incrementAndGet()
        val folder = sequenceFolderName
        val orient = orientationDeg

        ioExecutor.execute {
            var thumbBitmap: Bitmap? = null
            try {
                // Fast ~1.5ms 2x2 Bayer subsample directly from 16-bit RAW_SENSOR buffer
                // for both DNG embedded thumbnail and smooth in-app CinemaDNG video playback
                thumbBitmap = demosaicFastBayerPreview(image, chars, result, orient)

                // Rewind RAW buffer before DngCreator reads it!
                runCatching { image.planes[0].buffer.rewind() }

                val saved = storage.saveRawVideoDngFrame(
                    sequenceFolderName = folder,
                    frameIndex = seqIndex,
                    characteristics = chars,
                    captureResult = result,
                    rawImage = image,
                    orientationDeg = orient,
                    thumbnail = thumbBitmap
                )
                if (saved != null) {
                    firstFrameUri.compareAndSet(null, saved.first)
                    framesWritten.incrementAndGet()
                    if (thumbBitmap != null) {
                        appendPreviewFrame(seqIndex, thumbBitmap)
                    }
                    maybeEmitProgress(sensorTsNs, countedAsWritten = true)
                } else {
                    framesDropped.incrementAndGet()
                }
            } catch (_: Exception) {
                framesDropped.incrementAndGet()
            } finally {
                thumbBitmap?.let { if (!it.isRecycled) it.recycle() }
                runCatching { image.close() }
                inFlightSlots.release()
            }
        }
    }

    private fun appendPreviewFrame(frameIndex: Int, bmp: Bitmap) {
        val baos = ByteArrayOutputStream(12 * 1024)
        if (!bmp.compress(Bitmap.CompressFormat.JPEG, 82, baos)) return
        val bytes = baos.toByteArray()
        synchronized(previewWriteLock) {
            val out = previewStreamOut ?: return
            runCatching {
                out.writeInt(frameIndex)
                out.writeInt(bytes.size)
                out.write(bytes)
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

        // Wait cleanly for in-flight DNG disk writes (max 2.5s)
        val acquired = runCatching { inFlightSlots.tryAcquire(4, 2500L, TimeUnit.MILLISECONDS) }.getOrDefault(false)
        if (acquired) {
            inFlightSlots.release(4)
        }

        val savedAudioUri = stopAudioCaptureQuietly(discard = discard)
        val previewPath = closePreviewStreamQuietly(deleteIfDiscard = discard)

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

        if (!discard && written > 0) {
            val metaJson = """
                {
                  "format": "CinemaDNG 16-bit Bayer RAW",
                  "folder": "$sequenceFolderName",
                  "width": ${rawSize.width},
                  "height": ${rawSize.height},
                  "framesWritten": $written,
                  "framesDropped": $dropped,
                  "targetFps": $targetFps,
                  "measuredFps": ${String.format(Locale.US, "%.2f", measuredFps)},
                  "durationMs": $durationMs,
                  "orientationDeg": $orientationDeg,
                  "hasAudioWav": ${savedAudioUri != null}
                }
            """.trimIndent()
            storage.saveRawVideoMetadataFile(sequenceFolderName, metaJson)
        }

        val summary = RawVideoSummary(
            sequenceFolderName = sequenceFolderName,
            firstFrameUri = if (discard) null else firstFrameUri.get(),
            audioUri = if (discard) null else savedAudioUri,
            previewStreamPath = if (discard || written == 0) null else previewPath,
            framesWritten = written,
            framesDropped = dropped,
            totalFrames = total,
            droppedPercent = dropPct,
            measuredFps = measuredFps,
            targetFps = targetFps,
            durationMs = durationMs,
            startupLatencyMs = startupLatencyMs,
            size = rawSize,
            orientationDeg = orientationDeg
        )
        progressListener = null
        return summary
    }

    fun release() {
        isActive.set(false)
        clearPendingBuffers()
        stopAudioCaptureQuietly(discard = true)
        closePreviewStreamQuietly(deleteIfDiscard = true)
        runCatching { ioExecutor.shutdownNow() }
    }

    private fun clearPendingBuffers() {
        pendingImages.values.forEach { img -> runCatching { img.close() } }
        pendingImages.clear()
        pendingResults.clear()
    }

    private fun closePreviewStreamQuietly(deleteIfDiscard: Boolean = false): String? {
        val file = synchronized(previewWriteLock) {
            runCatching { previewStreamOut?.flush() }
            runCatching { previewStreamOut?.close() }
            previewStreamOut = null
            previewStreamFile
        }
        if (deleteIfDiscard) {
            runCatching { file?.delete() }
            previewStreamFile = null
            return null
        }
        return file?.takeIf { it.exists() && it.length() > 0L }?.absolutePath
    }

    private fun pruneOldPreviewCaches(dir: File, keepLatest: Int) {
        val files = dir.listFiles()?.sortedByDescending { it.lastModified() } ?: return
        files.drop(keepLatest).forEach { runCatching { it.delete() } }
    }

    @SuppressLint("MissingPermission")
    private fun startPcmWavAudioCapture(folder: String) {
        val sampleRate = 48_000
        val channelConfig = AudioFormat.CHANNEL_IN_MONO
        val encoding = AudioFormat.ENCODING_PCM_16BIT
        val minBuf = AudioRecord.getMinBufferSize(sampleRate, channelConfig, encoding)
        if (minBuf <= 0) return

        val target = storage.createRawAudioWavTarget(folder) ?: return
        audioTarget = target
        audioRecordedBytes = 0L
        audioRecording.set(true)

        audioThread = Thread({
            var recorder: AudioRecord? = null
            try {
                recorder = AudioRecord(
                    MediaRecorder.AudioSource.CAMCORDER,
                    sampleRate,
                    channelConfig,
                    encoding,
                    maxOf(minBuf * 2, 16_384)
                )
                if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                    return@Thread
                }
                FileOutputStream(target.fileDescriptor.fileDescriptor).use { fos ->
                    // Reserve 44-byte RIFF/WAVE header (patched cleanly on stop)
                    fos.write(buildWavHeader(sampleRate = sampleRate, channels = 1, bitsPerSample = 16, pcmDataBytes = 0L))
                    val pcmBuf = ByteArray(8192)
                    recorder.startRecording()
                    while (audioRecording.get()) {
                        val read = recorder.read(pcmBuf, 0, pcmBuf.size)
                        if (read > 0) {
                            fos.write(pcmBuf, 0, read)
                            audioRecordedBytes += read.toLong()
                        }
                    }
                    fos.flush()
                    // Patch final RIFF/DATA sizes at file offset 0
                    val channel = fos.channel
                    channel.position(0L)
                    channel.write(
                        ByteBuffer.wrap(
                            buildWavHeader(
                                sampleRate = sampleRate,
                                channels = 1,
                                bitsPerSample = 16,
                                pcmDataBytes = audioRecordedBytes
                            )
                        )
                    )
                }
            } catch (_: Exception) {
            } finally {
                runCatching { recorder?.stop() }
                runCatching { recorder?.release() }
            }
        }, "Optic600RawAudio").apply {
            isDaemon = true
            start()
        }
    }

    private fun stopAudioCaptureQuietly(discard: Boolean): Uri? {
        audioRecording.set(false)
        runCatching { audioThread?.join(800L) }
        audioThread = null
        val target = audioTarget
        audioTarget = null
        if (target == null) return null
        return if (discard || audioRecordedBytes <= 0L) {
            storage.discardVideoOutput(target)
            null
        } else {
            storage.finalizeVideoOutput(target)
            target.uri
        }
    }

    companion object {
        /**
         * Builds a standard 44-byte uncompressed PCM RIFF/WAVE header.
         */
        fun buildWavHeader(
            sampleRate: Int,
            channels: Int,
            bitsPerSample: Int,
            pcmDataBytes: Long
        ): ByteArray {
            val byteRate = sampleRate * channels * (bitsPerSample / 8)
            val blockAlign = (channels * (bitsPerSample / 8)).toShort()
            val dataLen = pcmDataBytes.coerceAtMost(Int.MAX_VALUE.toLong() - 36L).toInt()
            val riffChunkSize = 36 + dataLen
            return ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
                put('R'.code.toByte()); put('I'.code.toByte()); put('F'.code.toByte()); put('F'.code.toByte())
                putInt(riffChunkSize)
                put('W'.code.toByte()); put('A'.code.toByte()); put('V'.code.toByte()); put('E'.code.toByte())
                put('f'.code.toByte()); put('m'.code.toByte()); put('t'.code.toByte()); put(' '.code.toByte())
                putInt(16) // PCM fmt chunk size
                putShort(1) // AudioFormat = 1 (PCM)
                putShort(channels.toShort())
                putInt(sampleRate)
                putInt(byteRate)
                putShort(blockAlign)
                putShort(bitsPerSample.toShort())
                put('d'.code.toByte()); put('a'.code.toByte()); put('t'.code.toByte()); put('a'.code.toByte())
                putInt(dataLen)
            }.array()
        }

        /**
         * Ultra-fast (~1.5ms) 2x2 Bayer RAW_SENSOR subsampled demosaic directly from the 16-bit
         * Camera2 RAW_SENSOR buffer. Applies sensor black-level subtraction, white-balance gains,
         * and standard Rec.709/sRGB gamma so both DNG embedded thumbnails and in-app CinemaDNG
         * playback look bright, accurate, and properly oriented.
         */
        fun demosaicFastBayerPreview(
            rawImage: Image,
            chars: CameraCharacteristics,
            result: TotalCaptureResult,
            orientationDeg: Int,
            targetLongEdge: Int = 360
        ): Bitmap? {
            val plane = rawImage.planes.firstOrNull() ?: return null
            val width = rawImage.width
            val height = rawImage.height
            if (width < 4 || height < 4) return null

            val rowStride = plane.rowStride
            val srcBuf = plane.buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)

            val longEdge = maxOf(width, height)
            val quadStep = ((longEdge.toFloat() / targetLongEdge.toFloat()) / 2f)
                .roundToInt()
                .coerceAtLeast(1)
            val stridePx = quadStep * 2
            val outW = (width / stridePx).coerceAtLeast(2)
            val outH = (height / stridePx).coerceAtLeast(2)

            val cfa = chars.get(CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT)
                ?: CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_RGGB
            val whiteLevel = (chars.get(CameraCharacteristics.SENSOR_INFO_WHITE_LEVEL) ?: 1023)
                .coerceAtLeast(255)
                .toFloat()
            val blp = chars.get(CameraCharacteristics.SENSOR_BLACK_LEVEL_PATTERN)
            val blackLevel = if (blp != null) {
                (blp.getOffsetForIndex(0, 0) + blp.getOffsetForIndex(0, 1) +
                    blp.getOffsetForIndex(1, 0) + blp.getOffsetForIndex(1, 1)) / 4f
            } else {
                64f
            }
            val dynRange = (whiteLevel - blackLevel).coerceAtLeast(1f)

            val gains = result.get(CaptureResult.COLOR_CORRECTION_GAINS)
            val rawGainR = gains?.red?.takeIf { it.isFinite() && it > 0.2f } ?: 1.85f
            val rawGainG = gains?.let { (it.greenEven + it.greenOdd) * 0.5f }
                ?.takeIf { it.isFinite() && it > 0.2f } ?: 1.0f
            val rawGainB = gains?.blue?.takeIf { it.isFinite() && it > 0.2f } ?: 1.65f
            val gainNorm = rawGainG.coerceAtLeast(0.2f)
            val gR = (rawGainR / gainNorm).coerceIn(0.6f, 3.2f)
            val gG = 1.0f
            val gB = (rawGainB / gainNorm).coerceIn(0.6f, 3.2f)

            // Gamma LUT for fast 0..255 mapping
            val lutSize = 1024
            val gammaLut = IntArray(lutSize + 1) { idx ->
                val lin = idx.toFloat() / lutSize.toFloat()
                val srgb = if (lin <= 0.0031308f) {
                    12.92f * lin
                } else {
                    1.055f * lin.pow(1f / 2.2f) - 0.055f
                }
                (srgb * 255f).roundToInt().coerceIn(0, 255)
            }

            val pixels = IntArray(outW * outH)
            val limitBytes = srcBuf.capacity()
            for (oy in 0 until outH) {
                val sy = (oy * stridePx) and 0x7FFFFFFE // even row
                val row0 = sy * rowStride
                val row1 = (sy + 1).coerceAtMost(height - 1) * rowStride
                val rowOutOff = oy * outW
                for (ox in 0 until outW) {
                    val sx = (ox * stridePx) and 0x7FFFFFFE // even col
                    val off00 = row0 + sx * 2
                    val off01 = row0 + (sx + 1) * 2
                    val off10 = row1 + sx * 2
                    val off11 = row1 + (sx + 1) * 2
                    if (off11 + 2 > limitBytes) continue

                    val p00 = (srcBuf.getShort(off00).toInt() and 0xFFFF)
                    val p01 = (srcBuf.getShort(off01).toInt() and 0xFFFF)
                    val p10 = (srcBuf.getShort(off10).toInt() and 0xFFFF)
                    val p11 = (srcBuf.getShort(off11).toInt() and 0xFFFF)

                    val rRaw: Float
                    val gRaw: Float
                    val bRaw: Float
                    when (cfa) {
                        CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_GRBG -> {
                            gRaw = (p00 + p11) * 0.5f; rRaw = p01.toFloat(); bRaw = p10.toFloat()
                        }
                        CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_GBRG -> {
                            gRaw = (p00 + p11) * 0.5f; bRaw = p01.toFloat(); rRaw = p10.toFloat()
                        }
                        CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_BGGR -> {
                            bRaw = p00.toFloat(); gRaw = (p01 + p10) * 0.5f; rRaw = p11.toFloat()
                        }
                        else -> { // RGGB
                            rRaw = p00.toFloat(); gRaw = (p01 + p10) * 0.5f; bRaw = p11.toFloat()
                        }
                    }

                    val rLin = (((rRaw - blackLevel) / dynRange) * gR).coerceIn(0f, 1f)
                    val gLin = (((gRaw - blackLevel) / dynRange) * gG).coerceIn(0f, 1f)
                    val bLin = (((bRaw - blackLevel) / dynRange) * gB).coerceIn(0f, 1f)

                    val ri = gammaLut[(rLin * lutSize).toInt().coerceIn(0, lutSize)]
                    val gi = gammaLut[(gLin * lutSize).toInt().coerceIn(0, lutSize)]
                    val bi = gammaLut[(bLin * lutSize).toInt().coerceIn(0, lutSize)]
                    pixels[rowOutOff + ox] = (0xFF shl 24) or (ri shl 16) or (gi shl 8) or bi
                }
            }

            val rawBmp = Bitmap.createBitmap(pixels, outW, outH, Bitmap.Config.ARGB_8888)
            val normRot = ((orientationDeg % 360) + 360) % 360
            if (normRot == 0) return rawBmp

            val matrix = Matrix().apply { postRotate(normRot.toFloat()) }
            val rotated = Bitmap.createBitmap(rawBmp, 0, 0, rawBmp.width, rawBmp.height, matrix, true)
            if (rotated !== rawBmp) rawBmp.recycle()
            return rotated
        }
    }
}
