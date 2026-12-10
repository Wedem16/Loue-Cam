package com.example.camera.engine

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaRecorder
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import android.util.Range
import android.util.Size
import android.view.Surface
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs

data class RecordedVideoStats(
    val requestedFps: Int,
    val measuredCaptureFps: Float,
    val encodedOutputFps: Float,
    val encodedFrames: Int,
    val droppedFrames: Int,
    val droppedPercent: Float,
    val startupLatencyMs: Long,
    val avSyncDriftMs: Long,
    val durationMs: Long,
    val verifiedTrackFps: Float?,
    val encoderName: String,
    val isHardwareAccelerated: Boolean
)

/**
 * Low-latency hardware-accelerated MediaCodec + MediaMuxer + PersistentInputSurface recorder.
 * Keeping the Surface attached to the CameraCaptureSession before Record is pressed cuts recording
 * startup delay from ~800ms down to ~20ms and maintains true steady 60fps frame delivery.
 */
class HardwareVideoRecorder {

    companion object {
        private const val TAG = "HardwareVideoRecorder"

        internal data class VideoCodecConfigurePlan(
            val mimeType: String,
            val preferredCodecName: String?,
            val width: Int,
            val height: Int,
            val targetFps: Int,
            val bitrateBps: Int,
            val verifiedProfileLevel: VerifiedProfileLevel?,
            val includeOperatingRate: Boolean,
            val includeLowLatency: Boolean,
            val includeVbrMode: Boolean,
            val includeTenBitColorMetadata: Boolean,
            val iFrameIntervalSec: Int = 1
        )

        internal fun buildMediaFormatForPlan(plan: VideoCodecConfigurePlan): MediaFormat {
            return MediaFormat.createVideoFormat(plan.mimeType, plan.width, plan.height).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, plan.bitrateBps)
                setInteger(MediaFormat.KEY_FRAME_RATE, plan.targetFps)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, plan.iFrameIntervalSec)

                if (plan.includeVbrMode) {
                    setInteger(
                        MediaFormat.KEY_BITRATE_MODE,
                        MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR
                    )
                }
                if (plan.includeOperatingRate) {
                    setInteger(MediaFormat.KEY_PRIORITY, 0)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                        setInteger(MediaFormat.KEY_OPERATING_RATE, plan.targetFps)
                    }
                }
                if (plan.includeLowLatency && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
                }
                // Always pair KEY_PROFILE with a verified KEY_LEVEL from CodecCapabilities.profileLevels
                if (plan.verifiedProfileLevel != null) {
                    setInteger(MediaFormat.KEY_PROFILE, plan.verifiedProfileLevel.profile)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                        setInteger(MediaFormat.KEY_LEVEL, plan.verifiedProfileLevel.level)
                    }
                }
                if (plan.includeTenBitColorMetadata && Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                    setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT2020)
                    setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_HLG)
                    setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_FULL)
                }
            }
        }
    }

    private data class ConfiguredCodecResult(
        val codec: MediaCodec,
        val effectiveConfig: ResolvedVideoEncoderConfig
    )

    private val lock = Any()
    private var encoderThread: HandlerThread? = null
    private var encoderHandler: Handler? = null
    private var audioThread: Thread? = null

    private var persistentSurface: Surface? = null
    private var preparedSurfaceSize: Pair<Int, Int>? = null
    private var preparedConfig: ResolvedVideoEncoderConfig? = null

    private var videoCodec: MediaCodec? = null
    private var audioCodec: MediaCodec? = null
    private var audioRecord: AudioRecord? = null
    private var mediaMuxer: MediaMuxer? = null

    private val isRecording = AtomicBoolean(false)
    private val muxerStarted = AtomicBoolean(false)
    private var videoTrackIndex = -1
    private var audioTrackIndex = -1
    private var includeAudio = false
    private var isTimeLapse = false
    private var timeLapseSpeedFactor = 2.0

    private val pendingMuxerPackets = ArrayList<Triple<Boolean, ByteBuffer, MediaCodec.BufferInfo>>()

    private val encodedVideoFrames = AtomicInteger(0)
    private val firstVideoPtsUs = AtomicLong(-1L)
    private val lastVideoPtsUs = AtomicLong(-1L)
    private val firstAudioPtsUs = AtomicLong(-1L)
    private var startRecordingRealtimeMs: Long = 0L

    private fun ensureEncoderThread(): Handler {
        encoderThread?.let { t ->
            if (t.isAlive) encoderHandler?.let { return it }
        }
        val t = HandlerThread("Optic600VideoEnc", android.os.Process.THREAD_PRIORITY_URGENT_DISPLAY).apply {
            start()
        }
        encoderThread = t
        val h = Handler(t.looper)
        encoderHandler = h
        return h
    }

    fun currentPreparedConfig(): ResolvedVideoEncoderConfig? = synchronized(lock) { preparedConfig }

    /**
     * Pre-creates or reuses the PersistentInputSurface matching the session size so
     * Camera2 can include it in the initial CaptureSession output list cleanly.
     */
    fun getOrCreatePersistentSurface(width: Int, height: Int): Surface {
        synchronized(lock) {
            val existing = persistentSurface
            if (existing != null && existing.isValid) {
                preparedSurfaceSize = width to height
                return existing
            }
            val created = MediaCodec.createPersistentInputSurface()
            persistentSurface = created
            preparedSurfaceSize = width to height
            return created
        }
    }

    /**
     * Pre-configures and binds the hardware MediaCodec video encoder to the PersistentInputSurface
     * BEFORE the user presses Record so recording startup is near-instant.
     */
    fun prewarmEncoder(
        config: ResolvedVideoEncoderConfig,
        enableAudio: Boolean,
        hasAudioPermission: Boolean,
        noiseReductionAudio: Boolean,
        isTimeLapseMode: Boolean,
        supportedAeFpsRanges: List<Range<Int>> = emptyList(),
        autoFps: Boolean = false
    ): Result<Surface> = runCatching {
        val encHandler = ensureEncoderThread()
        synchronized(lock) {
            if (isRecording.get()) {
                return@runCatching persistentSurface!!
            }
            releaseCodecsOnlyLocked()

            val surface = getOrCreatePersistentSurface(config.size.width, config.size.height)
            val configured = createConfiguredVideoCodec(
                config = config,
                surface = surface,
                encHandler = encHandler,
                supportedAeFpsRanges = supportedAeFpsRanges,
                autoFps = autoFps
            )
            videoCodec = configured.codec
            preparedConfig = configured.effectiveConfig
            includeAudio = enableAudio && hasAudioPermission && !isTimeLapseMode
            isTimeLapse = isTimeLapseMode

            if (includeAudio) {
                prepareAudioPipelineLocked(noiseReductionAudio)
            }
            surface
        }
    }

    private fun buildVideoCodecCallback(): MediaCodec.Callback {
        return object : MediaCodec.Callback() {
            override fun onInputBufferAvailable(codec: MediaCodec, index: Int) = Unit

            override fun onOutputFormatChanged(codec: MediaCodec, format: MediaFormat) {
                if (!isRecording.get()) return
                handleTrackFormatChanged(isVideo = true, format = format)
            }

            override fun onOutputBufferAvailable(
                codec: MediaCodec,
                index: Int,
                info: MediaCodec.BufferInfo
            ) {
                if (!isRecording.get()) {
                    runCatching { codec.releaseOutputBuffer(index, false) }
                    return
                }
                val outBuf = try {
                    codec.getOutputBuffer(index)
                } catch (_: Exception) {
                    null
                }
                if (outBuf != null && (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 && info.size > 0) {
                    val adjPts = normalizeVideoPtsUs(info.presentationTimeUs)
                    info.presentationTimeUs = adjPts
                    encodedVideoFrames.incrementAndGet()
                    writeEncodedSample(isVideo = true, buffer = outBuf, info = info)
                }
                try {
                    codec.releaseOutputBuffer(index, false)
                } catch (_: Exception) {
                }
            }

            override fun onError(codec: MediaCodec, e: MediaCodec.CodecException) {
                Log.w(TAG, "MediaCodec async error (${e.errorCode}): ${e.message}")
            }
        }
    }

    private fun instantiateVideoEncoder(mimeType: String, preferredCodecName: String?): MediaCodec {
        if (!preferredCodecName.isNullOrBlank()) {
            try {
                return MediaCodec.createByCodecName(preferredCodecName)
            } catch (_: Exception) {
            }
        }
        return MediaCodec.createEncoderByType(mimeType)
    }

    private fun buildAttemptPlans(config: ResolvedVideoEncoderConfig): List<Pair<VideoCodecConfigurePlan, String>> {
        val plans = mutableListOf<Pair<VideoCodecConfigurePlan, String>>()

        // Tier 1: Requested mime/codec with capability-verified profile+level & optional low-latency hints
        plans += VideoCodecConfigurePlan(
            mimeType = config.mimeType,
            preferredCodecName = config.codecName,
            width = config.size.width,
            height = config.size.height,
            targetFps = config.targetFps,
            bitrateBps = config.bitrateBps,
            verifiedProfileLevel = null, // resolved against active codec's CodecCapabilities at configure time
            includeOperatingRate = config.isHardwareAccelerated && config.targetFps >= 60,
            includeLowLatency = true,
            includeVbrMode = true,
            includeTenBitColorMetadata = config.useTenBitProfile,
            iFrameIntervalSec = if (config.isAllIntraRawFallback) 0 else 1
        ) to "primary-verified"

        // Tier 2: Requested mime/codec with stripped baseline keys (avoids driver BAD_VALUE on profile/latency/operating-rate)
        plans += VideoCodecConfigurePlan(
            mimeType = config.mimeType,
            preferredCodecName = config.codecName,
            width = config.size.width,
            height = config.size.height,
            targetFps = config.targetFps,
            bitrateBps = config.bitrateBps,
            verifiedProfileLevel = null,
            includeOperatingRate = false,
            includeLowLatency = false,
            includeVbrMode = false,
            includeTenBitColorMetadata = false
        ) to "primary-baseline"

        // Tier 3: Hardware AVC fallback at requested size/fps (handles encoders where HEVC/VP9/AV1 configure fails)
        if (config.mimeType != MediaFormat.MIMETYPE_VIDEO_AVC) {
            val avc = VideoEncoderAdvisor.findBestHardwareEncoder(
                MediaFormat.MIMETYPE_VIDEO_AVC,
                config.size.width,
                config.size.height,
                config.targetFps
            )
            plans += VideoCodecConfigurePlan(
                mimeType = MediaFormat.MIMETYPE_VIDEO_AVC,
                preferredCodecName = avc?.first?.name,
                width = config.size.width,
                height = config.size.height,
                targetFps = config.targetFps,
                bitrateBps = VideoEncoderAdvisor.recommendedBitrateBps(
                    config.size.width,
                    config.size.height,
                    config.targetFps,
                    MediaFormat.MIMETYPE_VIDEO_AVC
                ),
                verifiedProfileLevel = null,
                includeOperatingRate = false,
                includeLowLatency = false,
                includeVbrMode = false,
                includeTenBitColorMetadata = false
            ) to "avc-baseline"
        }

        // Tier 4: Safe compatibility AVC fallback (1080p/720p@30fps with aligned dimensions)
        val safeW = minOf(config.size.width, 1920)
        val safeH = minOf(config.size.height, 1080)
        val safeFps = minOf(config.targetFps, 30)
        plans += VideoCodecConfigurePlan(
            mimeType = MediaFormat.MIMETYPE_VIDEO_AVC,
            preferredCodecName = null,
            width = safeW,
            height = safeH,
            targetFps = safeFps,
            bitrateBps = VideoEncoderAdvisor.recommendedBitrateBps(
                safeW,
                safeH,
                safeFps,
                MediaFormat.MIMETYPE_VIDEO_AVC
            ),
            verifiedProfileLevel = null,
            includeOperatingRate = false,
            includeLowLatency = false,
            includeVbrMode = false,
            includeTenBitColorMetadata = false
        ) to "avc-compat-30fps"

        // Tier 5: Universal 720p@30fps AVC baseline
        plans += VideoCodecConfigurePlan(
            mimeType = MediaFormat.MIMETYPE_VIDEO_AVC,
            preferredCodecName = null,
            width = 1280,
            height = 720,
            targetFps = 30,
            bitrateBps = 10_000_000,
            verifiedProfileLevel = null,
            includeOperatingRate = false,
            includeLowLatency = false,
            includeVbrMode = false,
            includeTenBitColorMetadata = false
        ) to "avc-720p-universal"

        return plans
    }

    private fun resolveRuntimeValidatedPlan(
        codec: MediaCodec,
        rawPlan: VideoCodecConfigurePlan,
        tierTag: String,
        useTenBit: Boolean
    ): VideoCodecConfigurePlan {
        val codecInfo = runCatching { codec.codecInfo }.getOrNull() ?: return rawPlan
        val caps = runCatching { codecInfo.getCapabilitiesForType(rawPlan.mimeType) }.getOrNull()
            ?: return rawPlan
        val vCaps = caps.videoCapabilities

        var w = rawPlan.width
        var h = rawPlan.height
        var fps = rawPlan.targetFps
        var bitrate = rawPlan.bitrateBps

        if (vCaps != null) {
            if (!vCaps.isSizeSupported(w, h)) {
                val aligned = VideoEncoderAdvisor.alignDimensionsForCodec(
                    width = w,
                    height = h,
                    widthAlignment = vCaps.widthAlignment,
                    heightAlignment = vCaps.heightAlignment,
                    minWidth = vCaps.supportedWidths.lower,
                    maxWidth = vCaps.supportedWidths.upper,
                    minHeight = vCaps.supportedHeights.lower,
                    maxHeight = vCaps.supportedHeights.upper
                )
                w = aligned.width
                h = aligned.height
            }
            if (!vCaps.areSizeAndRateSupported(w, h, fps.toDouble())) {
                val rates = runCatching { vCaps.getSupportedFrameRatesFor(w, h) }.getOrNull()
                if (rates != null) {
                    fps = fps.toDouble().coerceIn(rates.lower.coerceAtLeast(15.0), rates.upper).toInt()
                } else if (fps > 30) {
                    fps = 30
                }
            }
            bitrate = bitrate.coerceIn(vCaps.bitrateRange.lower, vCaps.bitrateRange.upper)
        }

        val profileLevel = if (tierTag == "primary-verified") {
            VideoEncoderAdvisor.findSupportedProfileLevel(caps, rawPlan.mimeType, useTenBit)
        } else {
            null
        }
        val lowLatency = rawPlan.includeLowLatency && VideoEncoderAdvisor.supportsLowLatency(caps)
        val vbrSupported = rawPlan.includeVbrMode && runCatching {
            caps.encoderCapabilities?.isBitrateModeSupported(MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR) == true
        }.getOrDefault(false)

        return rawPlan.copy(
            width = w,
            height = h,
            targetFps = fps,
            bitrateBps = bitrate,
            verifiedProfileLevel = profileLevel,
            includeLowLatency = lowLatency,
            includeVbrMode = vbrSupported
        )
    }

    private fun createConfiguredVideoCodec(
        config: ResolvedVideoEncoderConfig,
        surface: Surface,
        encHandler: Handler,
        supportedAeFpsRanges: List<Range<Int>> = emptyList(),
        autoFps: Boolean = false
    ): ConfiguredCodecResult {
        val plans = buildAttemptPlans(config)
        var lastError: Throwable? = null

        for ((rawPlan, tierTag) in plans) {
            var codec: MediaCodec? = null
            try {
                codec = instantiateVideoEncoder(rawPlan.mimeType, rawPlan.preferredCodecName)
                val validatedPlan = resolveRuntimeValidatedPlan(
                    codec = codec,
                    rawPlan = rawPlan,
                    tierTag = tierTag,
                    useTenBit = config.useTenBitProfile && rawPlan.includeTenBitColorMetadata
                )
                val format = buildMediaFormatForPlan(validatedPlan)

                // MUST register MediaCodec.Callback BEFORE configure() in Uninitialized state
                codec.setCallback(buildVideoCodecCallback(), encHandler)
                codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                codec.setInputSurface(surface)

                val actualInfo = runCatching { codec.codecInfo }.getOrNull()
                val isHw = actualInfo?.let { VideoEncoderAdvisor.isCodecHardwareAccelerated(it) }
                    ?: config.isHardwareAccelerated
                val effectiveFpsRange = when {
                    supportedAeFpsRanges.isNotEmpty() -> VideoEncoderAdvisor.selectAeTargetFpsRange(
                        supportedRanges = supportedAeFpsRanges,
                        desiredFps = validatedPlan.targetFps,
                        autoFps = autoFps
                    )
                    validatedPlan.targetFps == config.targetFps -> config.fpsRange
                    else -> Range(validatedPlan.targetFps, validatedPlan.targetFps)
                }
                val trueTargetFps = minOf(validatedPlan.targetFps, effectiveFpsRange.upper)
                val fallbackNote = when {
                    config.downgradeNote != null -> config.downgradeNote
                    trueTargetFps < config.targetFps || validatedPlan.width != config.size.width ->
                        "Encoder active at ${validatedPlan.width}×${validatedPlan.height} @ ${trueTargetFps}fps"
                    else -> null
                }
                val effectiveConfig = config.copy(
                    mimeType = validatedPlan.mimeType,
                    codecName = actualInfo?.name ?: rawPlan.preferredCodecName ?: config.codecName,
                    isHardwareAccelerated = isHw,
                    size = Size(validatedPlan.width, validatedPlan.height),
                    targetFps = trueTargetFps,
                    fpsRange = effectiveFpsRange,
                    bitrateBps = validatedPlan.bitrateBps,
                    useTenBitProfile = validatedPlan.includeTenBitColorMetadata &&
                        validatedPlan.verifiedProfileLevel != null,
                    downgradeNote = fallbackNote
                )
                if (tierTag != "primary-verified") {
                    Log.i(TAG, "Video encoder configured via fallback tier '$tierTag': ${effectiveConfig.codecName} ${validatedPlan.width}x${validatedPlan.height}@${trueTargetFps}fps")
                }
                return ConfiguredCodecResult(codec, effectiveConfig)
            } catch (t: Throwable) {
                lastError = t
                Log.w(TAG, "Video MediaCodec configure tier '$tierTag' failed (${rawPlan.mimeType} ${rawPlan.width}x${rawPlan.height}@${rawPlan.targetFps}fps): ${t.message}")
                if (codec != null) {
                    runCatching { codec.reset() }
                    runCatching { codec.release() }
                }
            }
        }

        throw IllegalStateException(
            "Unable to configure any video MediaCodec encoder (${config.mimeType} ${config.size.width}x${config.size.height}@${config.targetFps}fps)",
            lastError
        )
    }

    @SuppressLint("MissingPermission")
    private fun prepareAudioPipelineLocked(noiseReductionAudio: Boolean) {
        val sampleRate = 48_000
        val channelConfig = AudioFormat.CHANNEL_IN_MONO
        val encoding = AudioFormat.ENCODING_PCM_16BIT
        val minBuf = AudioRecord.getMinBufferSize(sampleRate, channelConfig, encoding)
            .coerceAtLeast(4096)

        val source = if (noiseReductionAudio) {
            MediaRecorder.AudioSource.VOICE_RECOGNITION
        } else {
            MediaRecorder.AudioSource.CAMCORDER
        }
        val rec = try {
            AudioRecord(source, sampleRate, channelConfig, encoding, minBuf * 2)
        } catch (_: Exception) {
            runCatching {
                AudioRecord(MediaRecorder.AudioSource.MIC, sampleRate, channelConfig, encoding, minBuf * 2)
            }.getOrNull()
        }
        if (rec == null || rec.state != AudioRecord.STATE_INITIALIZED) {
            rec?.release()
            includeAudio = false
            return
        }

        val aCodec = try {
            val aFormat = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sampleRate, 1).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, 192_000)
            }
            MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).apply {
                configure(aFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Primary AAC configure failed, retrying baseline: ${t.message}")
            runCatching {
                val fallbackFormat = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sampleRate, 1).apply {
                    setInteger(MediaFormat.KEY_BIT_RATE, 128_000)
                }
                MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).apply {
                    configure(fallbackFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                }
            }.getOrNull()
        }

        if (aCodec == null) {
            runCatching { rec.release() }
            includeAudio = false
            return
        }

        audioRecord = rec
        audioCodec = aCodec
    }

    fun startRecording(
        outputPfd: ParcelFileDescriptor,
        orientationHintDeg: Int,
        config: ResolvedVideoEncoderConfig,
        enableAudio: Boolean,
        hasAudioPermission: Boolean,
        noiseReductionAudio: Boolean,
        isTimeLapseMode: Boolean,
        supportedAeFpsRanges: List<Range<Int>> = emptyList(),
        autoFps: Boolean = false
    ): Result<Unit> = runCatching {
        val encHandler = ensureEncoderThread()
        synchronized(lock) {
            if (isRecording.get()) return@runCatching
            val existingCfg = preparedConfig
            val needsPrepare = videoCodec == null ||
                existingCfg == null ||
                existingCfg.size != config.size ||
                existingCfg.targetFps != config.targetFps ||
                existingCfg.mimeType != config.mimeType
            if (needsPrepare) {
                releaseCodecsOnlyLocked()
                val surface = getOrCreatePersistentSurface(config.size.width, config.size.height)
                val configured = createConfiguredVideoCodec(
                    config = config,
                    surface = surface,
                    encHandler = encHandler,
                    supportedAeFpsRanges = supportedAeFpsRanges,
                    autoFps = autoFps
                )
                videoCodec = configured.codec
                preparedConfig = configured.effectiveConfig
                includeAudio = enableAudio && hasAudioPermission && !isTimeLapseMode
                isTimeLapse = isTimeLapseMode
                if (includeAudio) {
                    prepareAudioPipelineLocked(noiseReductionAudio)
                }
            }

            val vCodec = videoCodec ?: error("Video codec not initialized")
            val activeCfg = preparedConfig ?: config
            val muxerFormat = if (activeCfg.isWebm && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                MediaMuxer.OutputFormat.MUXER_OUTPUT_WEBM
            } else {
                MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4
            }
            val muxer = MediaMuxer(outputPfd.fileDescriptor, muxerFormat).apply {
                setOrientationHint(((orientationHintDeg % 360) + 360) % 360)
            }
            mediaMuxer = muxer
            muxerStarted.set(false)
            videoTrackIndex = -1
            audioTrackIndex = -1
            pendingMuxerPackets.clear()
            encodedVideoFrames.set(0)
            firstVideoPtsUs.set(-1L)
            lastVideoPtsUs.set(-1L)
            firstAudioPtsUs.set(-1L)
            startRecordingRealtimeMs = SystemClock.elapsedRealtime()

            // Callback was already registered BEFORE configure() inside createConfiguredVideoCodec
            isRecording.set(true)
            vCodec.start()

            // Force an immediate keyframe at start so seeking & thumbnails never stall
            runCatching {
                vCodec.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) })
            }

            if (includeAudio && audioCodec != null && audioRecord != null) {
                startAudioLoopLocked()
            }
        }
    }

    private fun normalizeVideoPtsUs(rawPtsUs: Long): Long {
        val base = firstVideoPtsUs.get()
        val initializedBase = if (base < 0L) {
            firstVideoPtsUs.compareAndSet(-1L, rawPtsUs)
            firstVideoPtsUs.get()
        } else {
            base
        }
        val rel = (rawPtsUs - initializedBase).coerceAtLeast(0L)
        val scaled = if (isTimeLapse) (rel / timeLapseSpeedFactor).toLong() else rel
        while (true) {
            val prev = lastVideoPtsUs.get()
            val monotonic = if (prev >= 0L && scaled <= prev) prev + 1L else scaled
            if (lastVideoPtsUs.compareAndSet(prev, monotonic)) return monotonic
        }
    }

    private fun startAudioLoopLocked() {
        val rec = audioRecord ?: return
        val aCodec = audioCodec ?: return

        // Start AudioCodec + AudioRecord inside the dedicated audio thread so video recording start has ZERO audio-init lag
        audioThread = Thread({
            val startedOk = runCatching {
                aCodec.start()
                rec.startRecording()
            }.isSuccess
            if (!startedOk) {
                synchronized(lock) {
                    includeAudio = false
                    val muxer = mediaMuxer
                    if (muxer != null && !muxerStarted.get() && videoTrackIndex >= 0) {
                        tryStartMuxerAndFlushLocked(muxer)
                    }
                }
                return@Thread
            }
            val pcmBuf = ByteArray(2048)
            val aOutInfo = MediaCodec.BufferInfo()
            var lastAudioOutPts = -1L

            while (isRecording.get()) {
                val readBytes = rec.read(pcmBuf, 0, pcmBuf.size)
                if (readBytes > 0) {
                    val inIdx = try {
                        aCodec.dequeueInputBuffer(10_000L)
                    } catch (_: Exception) {
                        -1
                    }
                    if (inIdx >= 0) {
                        val inBuf = aCodec.getInputBuffer(inIdx)
                        if (inBuf != null) {
                            inBuf.clear()
                            val toCopy = readBytes.coerceAtMost(inBuf.remaining())
                            inBuf.put(pcmBuf, 0, toCopy)
                            val rawUs = System.nanoTime() / 1000L
                            val base = firstAudioPtsUs.get()
                            val initBase = if (base < 0L) {
                                firstAudioPtsUs.compareAndSet(-1L, rawUs)
                                firstAudioPtsUs.get()
                            } else {
                                base
                            }
                            val ptsUs = (rawUs - initBase).coerceAtLeast(0L)
                            try {
                                aCodec.queueInputBuffer(inIdx, 0, toCopy, ptsUs, 0)
                            } catch (_: Exception) {
                            }
                        }
                    }
                }
                drainAudioOutput(aCodec, aOutInfo, false) { pts ->
                    val mono = if (lastAudioOutPts >= 0L && pts <= lastAudioOutPts) lastAudioOutPts + 1L else pts
                    lastAudioOutPts = mono
                    mono
                }
            }

            // Signal audio EOS
            val eosIdx = runCatching { aCodec.dequeueInputBuffer(10_000L) }.getOrDefault(-1)
            if (eosIdx >= 0) {
                runCatching {
                    aCodec.queueInputBuffer(eosIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                }
            }
            drainAudioOutput(aCodec, aOutInfo, true) { pts ->
                val mono = if (lastAudioOutPts >= 0L && pts <= lastAudioOutPts) lastAudioOutPts + 1L else pts
                lastAudioOutPts = mono
                mono
            }
        }, "Optic600AudioEnc").apply {
            priority = Thread.MAX_PRIORITY
            start()
        }
    }

    private fun drainAudioOutput(
        aCodec: MediaCodec,
        info: MediaCodec.BufferInfo,
        drainEos: Boolean,
        monotonicFn: (Long) -> Long
    ) {
        val timeout = if (drainEos) 10_000L else 0L
        var loops = 0
        while (loops < 32) {
            loops++
            val idx = try {
                aCodec.dequeueOutputBuffer(info, timeout)
            } catch (_: Exception) {
                return
            }
            when {
                idx == MediaCodec.INFO_TRY_AGAIN_LATER -> return
                idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    handleTrackFormatChanged(isVideo = false, format = aCodec.outputFormat)
                }
                idx >= 0 -> {
                    val outBuf = aCodec.getOutputBuffer(idx)
                    if (outBuf != null && (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 && info.size > 0) {
                        info.presentationTimeUs = monotonicFn(info.presentationTimeUs)
                        writeEncodedSample(isVideo = false, buffer = outBuf, info = info)
                    }
                    aCodec.releaseOutputBuffer(idx, false)
                    if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) return
                }
                else -> return
            }
        }
    }

    private fun handleTrackFormatChanged(isVideo: Boolean, format: MediaFormat) {
        synchronized(lock) {
            val muxer = mediaMuxer ?: return
            if (muxerStarted.get()) return
            if (isVideo && videoTrackIndex < 0) {
                videoTrackIndex = muxer.addTrack(format)
            } else if (!isVideo && audioTrackIndex < 0) {
                audioTrackIndex = muxer.addTrack(format)
            }
            val videoReady = videoTrackIndex >= 0
            val audioReady = !includeAudio || audioTrackIndex >= 0
            if (videoReady && audioReady) {
                tryStartMuxerAndFlushLocked(muxer)
            }
        }
    }

    private fun tryStartMuxerAndFlushLocked(muxer: MediaMuxer) {
        if (muxerStarted.get()) return
        muxer.start()
        muxerStarted.set(true)
        for ((isVid, copyBuf, pktInfo) in pendingMuxerPackets) {
            val trackIdx = if (isVid) videoTrackIndex else audioTrackIndex
            if (trackIdx >= 0) {
                runCatching { muxer.writeSampleData(trackIdx, copyBuf, pktInfo) }
            }
        }
        pendingMuxerPackets.clear()
    }

    private fun writeEncodedSample(
        isVideo: Boolean,
        buffer: ByteBuffer,
        info: MediaCodec.BufferInfo
    ) {
        synchronized(lock) {
            val muxer = mediaMuxer ?: return
            if (!muxerStarted.get()) {
                // If video already ready and 18 packets piled up waiting for slow audio init, start muxer immediately
                if (pendingMuxerPackets.size < 40) {
                    val copy = ByteBuffer.allocateDirect(info.size)
                    val dup = buffer.duplicate()
                    dup.position(info.offset)
                    dup.limit(info.offset + info.size)
                    copy.put(dup)
                    copy.flip()
                    val copyInfo = MediaCodec.BufferInfo().apply {
                        set(0, info.size, info.presentationTimeUs, info.flags)
                    }
                    pendingMuxerPackets.add(Triple(isVideo, copy, copyInfo))
                    return
                } else if (videoTrackIndex >= 0) {
                    includeAudio = false
                    tryStartMuxerAndFlushLocked(muxer)
                } else {
                    return
                }
            }
            val trackIdx = if (isVideo) videoTrackIndex else audioTrackIndex
            if (trackIdx >= 0) {
                val dup = buffer.duplicate()
                dup.position(info.offset)
                dup.limit(info.offset + info.size)
                runCatching { muxer.writeSampleData(trackIdx, dup, info) }
            }
        }
    }

    fun stopRecordingAndCollectStats(
        requestedFps: Int,
        cameraDeliveredFrames: Int,
        cameraLostFrames: Int,
        startupLatencyMs: Long
    ): RecordedVideoStats {
        isRecording.set(false)
        runCatching { videoCodec?.signalEndOfInputStream() }
        // Brief flush window so last encoded frames enter MediaMuxer before stop
        SystemClock.sleep(80)

        runCatching { audioThread?.join(500) }
        audioThread = null

        val encodedCount: Int
        val durationUs: Long
        val avDriftMs: Long
        val cfg: ResolvedVideoEncoderConfig?

        synchronized(lock) {
            runCatching { audioRecord?.stop() }
            runCatching { audioRecord?.release() }
            audioRecord = null

            runCatching { audioCodec?.stop() }
            runCatching { audioCodec?.release() }
            audioCodec = null

            runCatching { videoCodec?.stop() }
            runCatching { videoCodec?.release() }
            videoCodec = null

            val muxer = mediaMuxer
            if (muxer != null) {
                if (muxerStarted.get()) {
                    runCatching { muxer.stop() }
                }
                runCatching { muxer.release() }
            }
            mediaMuxer = null
            muxerStarted.set(false)
            pendingMuxerPackets.clear()

            encodedCount = encodedVideoFrames.get()
            durationUs = lastVideoPtsUs.get().coerceAtLeast(1L)
            val vFirst = firstVideoPtsUs.get()
            val aFirst = firstAudioPtsUs.get()
            avDriftMs = if (vFirst >= 0L && aFirst >= 0L) abs(vFirst - aFirst) / 1000L else 0L
            cfg = preparedConfig
            preparedConfig = null
        }

        val durSec = (durationUs / 1_000_000f).coerceAtLeast(0.05f)
        val encodedFps = (encodedCount.toFloat() / durSec).coerceAtLeast(0f)
        val totalCamFrames = maxOf(cameraDeliveredFrames + cameraLostFrames, encodedCount)
        val estDropped = maxOf(cameraLostFrames, (totalCamFrames - encodedCount).coerceAtLeast(0))
        val dropPct = if (totalCamFrames > 0) (estDropped * 100f / totalCamFrames).coerceIn(0f, 100f) else 0f
        val camCaptureFps = if (cameraDeliveredFrames > 0) (cameraDeliveredFrames / durSec) else encodedFps

        return RecordedVideoStats(
            requestedFps = requestedFps,
            measuredCaptureFps = camCaptureFps,
            encodedOutputFps = encodedFps,
            encodedFrames = encodedCount,
            droppedFrames = estDropped,
            droppedPercent = dropPct,
            startupLatencyMs = startupLatencyMs,
            avSyncDriftMs = avDriftMs,
            durationMs = durationUs / 1000L,
            verifiedTrackFps = null,
            encoderName = cfg?.codecName ?: "Hardware MediaCodec",
            isHardwareAccelerated = cfg?.isHardwareAccelerated ?: true
        )
    }

    fun inspectFinalizedVideoMetadata(fd: ParcelFileDescriptor?): Float? {
        if (fd == null) return null
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(fd.fileDescriptor)
            var measuredTrackFps: Float? = null
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("video/")) {
                    if (fmt.containsKey(MediaFormat.KEY_FRAME_RATE)) {
                        measuredTrackFps = fmt.getInteger(MediaFormat.KEY_FRAME_RATE).toFloat()
                    }
                    extractor.selectTrack(i)
                    var count = 0
                    var firstTs = -1L
                    var lastTs = -1L
                    while (count < 2400) {
                        val ts = extractor.sampleTime
                        if (ts < 0L) break
                        if (firstTs < 0L) firstTs = ts
                        lastTs = ts
                        count++
                        if (!extractor.advance()) break
                    }
                    if (count >= 4 && lastTs > firstTs) {
                        measuredTrackFps = ((count - 1) * 1_000_000f) / (lastTs - firstTs).toFloat()
                    }
                    break
                }
            }
            measuredTrackFps
        } catch (_: Exception) {
            null
        } finally {
            runCatching { extractor.release() }
        }
    }

    private fun releaseCodecsOnlyLocked() {
        runCatching { audioRecord?.release() }
        audioRecord = null
        runCatching { audioCodec?.release() }
        audioCodec = null
        runCatching { videoCodec?.release() }
        videoCodec = null
        preparedConfig = null
    }

    fun releaseAll() {
        synchronized(lock) {
            isRecording.set(false)
            releaseCodecsOnlyLocked()
            runCatching { mediaMuxer?.release() }
            mediaMuxer = null
            runCatching { persistentSurface?.release() }
            persistentSurface = null
            preparedSurfaceSize = null
        }
        encoderThread?.quitSafely()
        encoderThread = null
        encoderHandler = null
    }
}
