package com.example.camera.processing

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.hardware.camera2.params.RggbChannelVector
import android.media.Image
import android.os.Build
import com.example.camera.ai.NightSkyDenoiseEngine
import com.example.camera.model.AspectRatioOption
import com.example.camera.model.CameraFilter
import com.example.camera.model.CameraLogProfile
import com.example.camera.model.NightSkyDenoiseMode
import com.example.camera.model.PhotoFormatOption
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

object ImageProcessingPipeline {

    fun computeLumaHistogram(image: Image, bins: Int = 64): List<Float> {
        val yPlane = image.planes.firstOrNull() ?: return List(bins) { 0f }
        val buffer = yPlane.buffer
        val rowStride = yPlane.rowStride
        val pixelStride = yPlane.pixelStride
        val width = image.width
        val height = image.height
        if (width <= 0 || height <= 0) return List(bins) { 0f }

        val counts = IntArray(bins)
        val stepX = (width / 64).coerceAtLeast(2)
        val stepY = (height / 48).coerceAtLeast(2)
        var totalSamples = 0

        for (y in 0 until height step stepY) {
            val rowOffset = y * rowStride
            for (x in 0 until width step stepX) {
                val index = rowOffset + x * pixelStride
                if (index < buffer.limit()) {
                    val luma = buffer.get(index).toInt() and 0xFF
                    val bin = ((luma * bins) / 256).coerceIn(0, bins - 1)
                    counts[bin]++
                    totalSamples++
                }
            }
        }

        if (totalSamples == 0) return List(bins) { 0f }
        val maxBin = counts.maxOrNull()?.coerceAtLeast(1) ?: 1
        return counts.map { (it.toFloat() / maxBin.toFloat()).coerceIn(0f, 1f) }
    }

    fun computeBitmapLumaHistogram(bitmap: Bitmap, bins: Int = 64): List<Float> {
        val w = bitmap.width
        val h = bitmap.height
        if (w <= 0 || h <= 0) return List(bins) { 0f }
        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        val counts = IntArray(bins)
        for (px in pixels) {
            val r = (px ushr 16) and 0xFF
            val g = (px ushr 8) and 0xFF
            val b = px and 0xFF
            val luma = ((54 * r + 183 * g + 19 * b) shr 8).coerceIn(0, 255)
            val bin = ((luma * bins) / 256).coerceIn(0, bins - 1)
            counts[bin]++
        }
        val maxBin = counts.maxOrNull()?.coerceAtLeast(1) ?: 1
        return counts.map { (it.toFloat() / maxBin.toFloat()).coerceIn(0f, 1f) }
    }

    fun underwaterColorMatrix(): ColorMatrix = ColorMatrix(
        floatArrayOf(
            1.28f, 0.14f, 0.0f, 0f, 10f,
            0.0f, 1.02f, 0.04f, 0f, 0f,
            0.0f, -0.04f, 0.90f, 0f, -4f,
            0f, 0f, 0f, 1f, 0f
        )
    )

    fun colorMatrixForFilter(filter: CameraFilter): ColorMatrix {
        return when (filter) {
            CameraFilter.ORIGINAL -> ColorMatrix()
            CameraFilter.KODAK_PORTRA -> ColorMatrix(
                floatArrayOf(
                    1.08f, 0.04f, -0.02f, 0f, 8f,
                    0.02f, 1.04f, 0.01f, 0f, 4f,
                    -0.02f, 0.04f, 0.94f, 0f, 6f,
                    0f, 0f, 0f, 1f, 0f
                )
            )
            CameraFilter.FUJI_VELVIA -> ColorMatrix().apply {
                setSaturation(1.42f)
                postConcat(
                    ColorMatrix(
                        floatArrayOf(
                            1.10f, 0f, 0f, 0f, -8f,
                            0f, 1.12f, 0f, 0f, -6f,
                            0f, 0.03f, 1.16f, 0f, -6f,
                            0f, 0f, 0f, 1f, 0f
                        )
                    )
                )
            }
            CameraFilter.CINE_TEAL_ORANGE -> ColorMatrix(
                floatArrayOf(
                    1.18f, -0.04f, -0.08f, 0f, 6f,
                    0.02f, 1.02f, 0.04f, 0f, -2f,
                    -0.08f, 0.14f, 1.18f, 0f, 10f,
                    0f, 0f, 0f, 1f, 0f
                )
            )
            CameraFilter.LEICA_MONOCHROM -> ColorMatrix().apply {
                setSaturation(0f)
                postConcat(
                    ColorMatrix(
                        floatArrayOf(
                            1.22f, 0f, 0f, 0f, -18f,
                            0f, 1.22f, 0f, 0f, -18f,
                            0f, 0f, 1.22f, 0f, -18f,
                            0f, 0f, 0f, 1f, 0f
                        )
                    )
                )
            }
            CameraFilter.KODAK_GOLD -> ColorMatrix(
                floatArrayOf(
                    1.18f, 0.08f, -0.04f, 0f, 10f,
                    0.02f, 1.08f, -0.02f, 0f, 6f,
                    -0.04f, 0f, 0.84f, 0f, -4f,
                    0f, 0f, 0f, 1f, 0f
                )
            )
            CameraFilter.CYBER_NEON -> ColorMatrix(
                floatArrayOf(
                    1.15f, -0.06f, 0.18f, 0f, -8f,
                    -0.04f, 0.95f, 0.12f, 0f, 0f,
                    0.12f, 0.16f, 1.28f, 0f, 12f,
                    0f, 0f, 0f, 1f, 0f
                )
            )
            CameraFilter.BLEACH_BYPASS -> ColorMatrix().apply {
                setSaturation(0.45f)
                postConcat(
                    ColorMatrix(
                        floatArrayOf(
                            1.28f, 0f, 0f, 0f, -24f,
                            0f, 1.28f, 0f, 0f, -24f,
                            0f, 0f, 1.28f, 0f, -22f,
                            0f, 0f, 0f, 1f, 0f
                        )
                    )
                )
            }
            CameraFilter.VINTAGE_70S -> ColorMatrix(
                floatArrayOf(
                    1.08f, 0.12f, 0.02f, 0f, 12f,
                    0.04f, 0.98f, 0.02f, 0f, 10f,
                    0f, 0.06f, 0.78f, 0f, 14f,
                    0f, 0f, 0f, 1f, 0f
                )
            )
            CameraFilter.NORDIC_COOL -> ColorMatrix().apply {
                setSaturation(0.75f)
                postConcat(
                    ColorMatrix(
                        floatArrayOf(
                            0.90f, 0f, 0.04f, 0f, -4f,
                            0f, 1.00f, 0.06f, 0f, 2f,
                            0.04f, 0.08f, 1.18f, 0f, 10f,
                            0f, 0f, 0f, 1f, 0f
                        )
                    )
                )
            }
            CameraFilter.AMBER -> ColorMatrix(
                floatArrayOf(
                    1.18f, 0.06f, 0f, 0f, 12f,
                    0f, 1.04f, 0f, 0f, 4f,
                    0f, 0f, 0.80f, 0f, -2f,
                    0f, 0f, 0f, 1f, 0f
                )
            )
            CameraFilter.MOONLIGHT -> ColorMatrix().apply {
                setSaturation(0.82f)
                postConcat(
                    ColorMatrix(
                        floatArrayOf(
                            0.84f, 0f, 0.06f, 0f, -10f,
                            0f, 0.94f, 0.08f, 0f, -4f,
                            0.08f, 0.12f, 1.26f, 0f, 12f,
                            0f, 0f, 0f, 1f, 0f
                        )
                    )
                )
            }
            CameraFilter.PASTEL_SOFT -> ColorMatrix().apply {
                setSaturation(0.88f)
                postConcat(
                    ColorMatrix(
                        floatArrayOf(
                            0.98f, 0.04f, 0.02f, 0f, 18f,
                            0.02f, 0.96f, 0.04f, 0f, 16f,
                            0.02f, 0.02f, 1.02f, 0f, 20f,
                            0f, 0f, 0f, 1f, 0f
                        )
                    )
                )
            }
            CameraFilter.VIVID -> ColorMatrix().apply { setSaturation(1.45f) }
            CameraFilter.CINEMA -> ColorMatrix(
                floatArrayOf(
                    0.96f, 0.04f, 0.02f, 0f, -6f,
                    0.02f, 1.04f, 0.04f, 0f, 0f,
                    0.04f, 0.08f, 1.14f, 0f, 8f,
                    0f, 0f, 0f, 1f, 0f
                )
            )
            CameraFilter.NOIR -> ColorMatrix().apply {
                setSaturation(0f)
                postConcat(
                    ColorMatrix(
                        floatArrayOf(
                            1.38f, 0f, 0f, 0f, -40f,
                            0f, 1.38f, 0f, 0f, -40f,
                            0f, 0f, 1.38f, 0f, -40f,
                            0f, 0f, 0f, 1f, 0f
                        )
                    )
                )
            }
        }
    }

    suspend fun postProcessCapturedJpeg(
        rawBytes: ByteArray,
        filter: CameraFilter,
        aspectRatio: AspectRatioOption,
        mirrorHorizontal: Boolean,
        watermarkText: String?,
        scanDocumentBoost: Boolean = false,
        photoFormat: PhotoFormatOption = PhotoFormatOption.JPEG_STANDARD,
        digitalZoomScale: Float = 1.0f,
        context: Context? = null,
        portraitBokeh: Boolean = false,
        underwaterBoost: Boolean = false,
        logProfile: CameraLogProfile = CameraLogProfile.NONE,
        useGpuAcceleration: Boolean = true,
        applyRealisticHdrRollOff: Boolean = false,
        fullViewportRatio: Float = AspectRatioOption.RATIO_FULL.ratio,
        rotationDegrees: Int = 0,
        autoLevelRollDeg: Float = 0f
    ): ByteArray = withContext(Dispatchers.Default) {
        val safeDigitalZoom = digitalZoomScale.coerceIn(1.0f, 30.0f)
        val normRotation = ((rotationDegrees % 360) + 360) % 360
        val effectiveAutoLevelDeg = if (abs(autoLevelRollDeg) in 0.4f..45f) autoLevelRollDeg else 0f
        val needsEdit = normRotation != 0 ||
            effectiveAutoLevelDeg != 0f ||
            filter != CameraFilter.ORIGINAL ||
            logProfile != CameraLogProfile.NONE ||
            applyRealisticHdrRollOff ||
            aspectRatio != AspectRatioOption.RATIO_4_3 ||
            mirrorHorizontal ||
            !watermarkText.isNullOrBlank() ||
            scanDocumentBoost ||
            portraitBokeh ||
            underwaterBoost ||
            safeDigitalZoom > 1.02f ||
            (photoFormat != PhotoFormatOption.JPEG_STANDARD &&
                photoFormat != PhotoFormatOption.RAW_DNG &&
                photoFormat != PhotoFormatOption.RAW_PLUS_JPEG)

        if (!needsEdit) return@withContext rawBytes

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, bounds)
        val maxMem = Runtime.getRuntime().maxMemory()
        val maxDecodeEdge = if (maxMem in 1L..268_435_456L) 3200 else 6144
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > maxDecodeEdge) {
            sample *= 2
        }
        val decoded = BitmapFactory.decodeByteArray(
            rawBytes,
            0,
            rawBytes.size,
            BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
        ) ?: return@withContext rawBytes

        // Apply orientation rotation, mirror, and Auto-Level horizon straightening cleanly
        val baseOriented = if (normRotation != 0 || mirrorHorizontal) {
            val matrix = Matrix()
            if (normRotation != 0) {
                matrix.postRotate(normRotation.toFloat())
            }
            if (mirrorHorizontal) {
                matrix.postScale(-1f, 1f)
            }
            Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true).also {
                if (it != decoded) decoded.recycle()
            }
        } else {
            decoded
        }
        val oriented = if (effectiveAutoLevelDeg != 0f) {
            applyAutoLevelStraighten(baseOriented, -effectiveAutoLevelDeg).also {
                if (it != baseOriented) baseOriented.recycle()
            }
        } else {
            baseOriented
        }

        // Aspect ratio crop
        val aspectCropped = cropToAspect(oriented, aspectRatio, fullViewportRatio).also {
            if (it != oriented) oriented.recycle()
        }

        // Residual digital zoom crop (when requested zoom e.g. 30x exceeds hardware zoom max)
        val cropped = if (safeDigitalZoom > 1.02f) {
            cropCenterForDigitalZoom(aspectCropped, safeDigitalZoom).also {
                if (it != aspectCropped) aspectCropped.recycle()
            }
        } else {
            aspectCropped
        }

        val sourceForRender = if (portraitBokeh) {
            MlKitProcessors.applyPortraitBokeh(cropped).also {
                if (it != cropped) cropped.recycle()
            }
        } else {
            cropped
        }

        val footerHeight = if (!watermarkText.isNullOrBlank()) {
            (sourceForRender.height * 0.065f).toInt().coerceIn(54, 140)
        } else {
            0
        }

        val cubeLut = if (context != null && filter != CameraFilter.ORIGINAL) {
            CubeLutEngine.loadLut(context, filter)
        } else {
            null
        }

        val matrix = if (cubeLut == null) colorMatrixForFilter(filter) else ColorMatrix()
        if (underwaterBoost) {
            matrix.postConcat(underwaterColorMatrix())
        }
        if (scanDocumentBoost) {
            matrix.postConcat(
                ColorMatrix(
                    floatArrayOf(
                        1.32f, 0f, 0f, 0f, -20f,
                        0f, 1.32f, 0f, 0f, -20f,
                        0f, 0f, 1.32f, 0f, -20f,
                        0f, 0f, 0f, 1f, 0f
                    )
                )
            )
        }

        val needsShaderPass = filter != CameraFilter.ORIGINAL ||
            logProfile != CameraLogProfile.NONE ||
            underwaterBoost ||
            scanDocumentBoost ||
            applyRealisticHdrRollOff

        val gpuBitmap = if (useGpuAcceleration && needsShaderPass) {
            GpuPostProcessor.processBitmapOnGpu(
                srcBitmap = sourceForRender,
                colorMatrix20 = matrix.array,
                lut = cubeLut,
                logProfile = logProfile,
                applyRealisticHdrRollOff = applyRealisticHdrRollOff
            )
        } else {
            null
        }

        val outBitmap = Bitmap.createBitmap(
            sourceForRender.width,
            sourceForRender.height + footerHeight,
            Bitmap.Config.ARGB_8888
        )
        val canvas = Canvas(outBitmap)

        if (gpuBitmap != null) {
            canvas.drawBitmap(gpuBitmap, 0f, 0f, null)
            gpuBitmap.recycle()
            sourceForRender.recycle()
        } else {
            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            paint.colorFilter = ColorMatrixColorFilter(matrix)
            canvas.drawBitmap(sourceForRender, 0f, 0f, paint)
            val imageAreaHeight = sourceForRender.height
            sourceForRender.recycle()

            if (cubeLut != null) {
                CubeLutEngine.applyToBitmapInPlace(outBitmap, cubeLut, heightLimit = imageAreaHeight)
            }
            if (applyRealisticHdrRollOff && logProfile == CameraLogProfile.NONE) {
                applyRealisticHdrRollOffCpuInPlace(outBitmap, heightLimit = imageAreaHeight)
            }
            if (logProfile != CameraLogProfile.NONE) {
                applyLogProfileCpuInPlace(outBitmap, logProfile, heightLimit = imageAreaHeight)
            }
        }

        if (footerHeight > 0 && !watermarkText.isNullOrBlank()) {
            val bgPaint = Paint().apply { color = Color.parseColor("#0D0F12") }
            canvas.drawRect(
                0f,
                (outBitmap.height - footerHeight).toFloat(),
                outBitmap.width.toFloat(),
                outBitmap.height.toFloat(),
                bgPaint
            )
            val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                textSize = footerHeight * 0.36f
            }
            val accentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#F7A900")
                textSize = footerHeight * 0.38f
                isFakeBoldText = true
            }
            val baseline = outBitmap.height - footerHeight * 0.36f
            canvas.drawText("OPTIC 600", footerHeight * 0.45f, baseline, accentPaint)
            val rightW = textPaint.measureText(watermarkText)
            canvas.drawText(
                watermarkText,
                (outBitmap.width - rightW - footerHeight * 0.45f).coerceAtLeast(footerHeight * 3.5f),
                baseline,
                textPaint
            )
        }

        val output = ByteArrayOutputStream()
        when (photoFormat) {
            PhotoFormatOption.PNG_LOSSLESS -> {
                outBitmap.compress(Bitmap.CompressFormat.PNG, 100, output)
            }
            PhotoFormatOption.WEBP_LOSSLESS -> {
                val fmt = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    Bitmap.CompressFormat.WEBP_LOSSLESS
                } else {
                    @Suppress("DEPRECATION")
                    Bitmap.CompressFormat.WEBP
                }
                outBitmap.compress(fmt, 100, output)
            }
            PhotoFormatOption.WEBP_HIGH,
            PhotoFormatOption.HEIC_HIGH_EFFICIENCY -> {
                val fmt = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    Bitmap.CompressFormat.WEBP_LOSSY
                } else {
                    @Suppress("DEPRECATION")
                    Bitmap.CompressFormat.WEBP
                }
                outBitmap.compress(fmt, 92, output)
            }
            PhotoFormatOption.JPEG_MAX -> {
                outBitmap.compress(Bitmap.CompressFormat.JPEG, 100, output)
            }
            PhotoFormatOption.JPEG_STANDARD,
            PhotoFormatOption.RAW_DNG,
            PhotoFormatOption.RAW_PLUS_JPEG -> {
                outBitmap.compress(Bitmap.CompressFormat.JPEG, 98, output)
            }
        }
        outBitmap.recycle()
        output.toByteArray()
    }

    private fun applyLogProfileCpuInPlace(bitmap: Bitmap, profile: CameraLogProfile, heightLimit: Int) {
        val w = bitmap.width
        val h = heightLimit.coerceIn(0, bitmap.height)
        val row = IntArray(w)
        val inv255 = 1f / 255f
        for (y in 0 until h) {
            bitmap.getPixels(row, 0, w, 0, y, w, 1)
            for (x in 0 until w) {
                val px = row[x]
                val a = px and (0xFF shl 24)
                val r = ((px ushr 16) and 0xFF) * inv255
                val g = ((px ushr 8) and 0xFF) * inv255
                val b = (px and 0xFF) * inv255
                val encoded = CameraLogEngine.applyLogToRgbPixel(r, g, b, profile)
                val outR = (encoded[0] * 255f + 0.5f).toInt().coerceIn(0, 255)
                val outG = (encoded[1] * 255f + 0.5f).toInt().coerceIn(0, 255)
                val outB = (encoded[2] * 255f + 0.5f).toInt().coerceIn(0, 255)
                row[x] = a or (outR shl 16) or (outG shl 8) or outB
            }
            bitmap.setPixels(row, 0, w, 0, y, w, 1)
        }
    }

    private fun applyRealisticHdrRollOffCpuInPlace(bitmap: Bitmap, heightLimit: Int) {
        val w = bitmap.width
        val h = heightLimit.coerceIn(0, bitmap.height)
        val row = IntArray(w)
        val inv255 = 1f / 255f
        for (y in 0 until h) {
            bitmap.getPixels(row, 0, w, 0, y, w, 1)
            for (x in 0 until w) {
                val px = row[x]
                val a = px and (0xFF shl 24)
                val r = ((px ushr 16) and 0xFF) * inv255
                val g = ((px ushr 8) and 0xFF) * inv255
                val b = (px and 0xFF) * inv255
                val lum = 0.2126f * r + 0.7152f * g + 0.0722f * b
                val shadowLift = 1f + 0.10f * (1f - (lum / 0.36f).coerceIn(0f, 1f)).pow(1.6f)
                val hiShoulder = 1f - 0.07f * ((lum - 0.68f) / 0.32f).coerceIn(0f, 1f).pow(2f)
                val scale = shadowLift * hiShoulder
                val outR = ((r * scale).coerceIn(0f, 1f) * 255f + 0.5f).toInt()
                val outG = ((g * scale).coerceIn(0f, 1f) * 255f + 0.5f).toInt()
                val outB = ((b * scale).coerceIn(0f, 1f) * 255f + 0.5f).toInt()
                row[x] = a or (outR shl 16) or (outG shl 8) or outB
            }
            bitmap.setPixels(row, 0, w, 0, y, w, 1)
        }
    }

    private fun cropToAspect(
        src: Bitmap,
        option: AspectRatioOption,
        fullViewportRatio: Float = AspectRatioOption.RATIO_FULL.ratio
    ): Bitmap {
        val w = src.width
        val h = src.height
        val longRatio = when (option) {
            AspectRatioOption.RATIO_FULL -> fullViewportRatio.coerceIn(1.33f, 2.5f)
            else -> option.ratio
        }
        val targetRatio = if (w >= h) longRatio else 1f / longRatio
        val currentRatio = w.toFloat() / h.toFloat()
        return if (abs(currentRatio - targetRatio) < 0.02f) {
            src
        } else if (currentRatio > targetRatio) {
            val newW = (h * targetRatio).toInt().coerceIn(1, w)
            val x = (w - newW) / 2
            Bitmap.createBitmap(src, x, 0, newW, h)
        } else {
            val newH = (w / targetRatio).toInt().coerceIn(1, h)
            val y = (h - newH) / 2
            Bitmap.createBitmap(src, 0, y, w, newH)
        }
    }

    internal fun cropCenterForDigitalZoom(src: Bitmap, zoomScale: Float): Bitmap {
        val safeZoom = zoomScale.coerceIn(1.0f, 30.0f)
        if (safeZoom <= 1.02f) return src
        val w = src.width
        val h = src.height
        val cropW = (w / safeZoom).toInt().coerceIn(64.coerceAtMost(w), w)
        val cropH = (h / safeZoom).toInt().coerceIn(64.coerceAtMost(h), h)
        val x = ((w - cropW) / 2).coerceAtLeast(0)
        val y = ((h - cropH) / 2).coerceAtLeast(0)
        return Bitmap.createBitmap(src, x, y, cropW, cropH)
    }

    suspend fun stitchPanoramaFrames(frames: List<ByteArray>): ByteArray? = withContext(Dispatchers.Default) {
        if (frames.isEmpty()) return@withContext null
        if (frames.size == 1) return@withContext frames.first()

        val opts = BitmapFactory.Options().apply {
            inSampleSize = 4
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val bitmaps = frames.mapNotNull { BitmapFactory.decodeByteArray(it, 0, it.size, opts) }
        if (bitmaps.isEmpty()) return@withContext frames.first()

        val sliceHeight = bitmaps.minOf { it.height }
        val totalWidth = bitmaps.sumOf { (it.width * 0.72f).toInt().coerceAtLeast(1) }
        val pano = Bitmap.createBitmap(totalWidth, sliceHeight, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(pano)
        var xCursor = 0f
        for (bmp in bitmaps) {
            val sliceW = (bmp.width * 0.72f).toInt().coerceAtLeast(1)
            val srcRect = android.graphics.Rect(
                (bmp.width - sliceW) / 2,
                0,
                (bmp.width + sliceW) / 2,
                sliceHeight.coerceAtMost(bmp.height)
            )
            val dstRect = android.graphics.RectF(xCursor, 0f, xCursor + sliceW, sliceHeight.toFloat())
            canvas.drawBitmap(bmp, srcRect, dstRect, null)
            xCursor += sliceW
            bmp.recycle()
        }
        val out = ByteArrayOutputStream()
        pano.compress(Bitmap.CompressFormat.JPEG, 92, out)
        pano.recycle()
        out.toByteArray()
    }

    /**
     * Merges sequential hardware sub-exposures captured across a long shutter duration (e.g. up to 30s)
     * using noise-reduced linear averaging + soft highlight light-trail preservation.
     */
    suspend fun mergeLongExposureFrames(frameBytesList: List<ByteArray>): ByteArray? =
        withContext(Dispatchers.Default) {
            if (frameBytesList.isEmpty()) return@withContext null
            if (frameBytesList.size == 1) return@withContext frameBytesList.first()

            val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(frameBytesList.first(), 0, frameBytesList.first().size, boundsOpts)
            val maxDim = maxOf(boundsOpts.outWidth, boundsOpts.outHeight)
            var sampleSize = 1
            while (maxDim / sampleSize > 2800) {
                sampleSize *= 2
            }
            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }

            var refW = 0
            var refH = 0
            var accR: FloatArray? = null
            var accG: FloatArray? = null
            var accB: FloatArray? = null
            var maxLumaPx: IntArray? = null
            var count = 0

            for (bytes in frameBytesList) {
                val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts) ?: continue
                if (refW == 0) {
                    refW = bmp.width
                    refH = bmp.height
                    val n = refW * refH
                    accR = FloatArray(n)
                    accG = FloatArray(n)
                    accB = FloatArray(n)
                    maxLumaPx = IntArray(n)
                }
                if (bmp.width == refW && bmp.height == refH) {
                    val n = refW * refH
                    val row = IntArray(n)
                    bmp.getPixels(row, 0, refW, 0, 0, refW, refH)
                    val rArr = accR!!
                    val gArr = accG!!
                    val bArr = accB!!
                    val mArr = maxLumaPx!!
                    for (i in 0 until n) {
                        val px = row[i]
                        val r = ((px ushr 16) and 0xFF) / 255f
                        val g = ((px ushr 8) and 0xFF) / 255f
                        val b = (px and 0xFF) / 255f
                        // Integrate in approximate linear domain so highlights stay luminous & smooth
                        rArr[i] += r * r
                        gArr[i] += g * g
                        bArr[i] += b * b

                        val prev = mArr[i]
                        val prevLum = ((prev ushr 16) and 0xFF) * 54 + ((prev ushr 8) and 0xFF) * 183 + (prev and 0xFF) * 19
                        val curLum = ((px ushr 16) and 0xFF) * 54 + ((px ushr 8) and 0xFF) * 183 + (px and 0xFF) * 19
                        if (curLum > prevLum) {
                            mArr[i] = px
                        }
                    }
                    count++
                }
                bmp.recycle()
            }

            if (count == 0 || accR == null || accG == null || accB == null || maxLumaPx == null) {
                return@withContext frameBytesList.first()
            }

            val n = refW * refH
            val outPx = IntArray(n)
            val invCount = 1f / count.toFloat()
            val inv255 = 1f / 255f
            for (i in 0 until n) {
                val avgR = sqrt((accR[i] * invCount).coerceIn(0f, 1f))
                val avgG = sqrt((accG[i] * invCount).coerceIn(0f, 1f))
                val avgB = sqrt((accB[i] * invCount).coerceIn(0f, 1f))

                val pk = maxLumaPx[i]
                val pkR = ((pk ushr 16) and 0xFF) * inv255
                val pkG = ((pk ushr 8) and 0xFF) * inv255
                val pkB = (pk and 0xFF) * inv255

                // Subtle 14% light-trail blend when peak highlights noticeably exceed water/sky average
                val blendedR = avgR * 0.86f + pkR * 0.14f
                val blendedG = avgG * 0.86f + pkG * 0.14f
                val blendedB = avgB * 0.86f + pkB * 0.14f

                // Soft filmic highlight compression so bright trails never clip into flat white
                val lum = 0.2126f * blendedR + 0.7152f * blendedG + 0.0722f * blendedB
                val shoulder = if (lum > 0.78f) 1f - 0.10f * ((lum - 0.78f) / 0.22f).coerceIn(0f, 1f).pow(2f) else 1f

                val oR = ((blendedR * shoulder).coerceIn(0f, 1f) * 255f + 0.5f).toInt()
                val oG = ((blendedG * shoulder).coerceIn(0f, 1f) * 255f + 0.5f).toInt()
                val oB = ((blendedB * shoulder).coerceIn(0f, 1f) * 255f + 0.5f).toInt()
                outPx[i] = (0xFF shl 24) or (oR shl 16) or (oG shl 8) or oB
            }

            val mergedBmp = Bitmap.createBitmap(refW, refH, Bitmap.Config.ARGB_8888)
            mergedBmp.setPixels(outPx, 0, refW, 0, 0, refW, refH)
            val output = ByteArrayOutputStream()
            mergedBmp.compress(Bitmap.CompressFormat.JPEG, 96, output)
            mergedBmp.recycle()
            output.toByteArray()
        }

    /**
     * Multi-scale 4-level Laplacian/Gaussian Pyramid HDR Exposure Fusion (Mertens et al.)
     * with anti-ghosting coarse translation alignment and realistic filmic highlight roll-off.
     */
    suspend fun mergeHdrFrames(
        frameBytesList: List<ByteArray>,
        nightBoost: Boolean = false,
        realisticHdrFusion: Boolean = true,
        nightSkyDenoiseMode: NightSkyDenoiseMode = NightSkyDenoiseMode.AUTO
    ): ByteArray? =
        withContext(Dispatchers.Default) {
            if (frameBytesList.isEmpty()) return@withContext null
            if (frameBytesList.size == 1) return@withContext frameBytesList.first()

            if (nightBoost && nightSkyDenoiseMode != NightSkyDenoiseMode.OFF) {
                val starPreservedMerge = NightSkyDenoiseEngine.mergeMultiFrameNightSkyBytes(
                    frameBytesList = frameBytesList,
                    nightSkyMode = nightSkyDenoiseMode
                )
                if (starPreservedMerge != null) {
                    return@withContext starPreservedMerge
                }
            }

            try {
                val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(frameBytesList.first(), 0, frameBytesList.first().size, boundsOpts)
                val maxDim = maxOf(boundsOpts.outWidth, boundsOpts.outHeight)
                val maxMem = Runtime.getRuntime().maxMemory()
                val maxEdgeLimit = when {
                    maxMem in 1L..268_435_456L -> 1600
                    maxMem <= 402_653_184L -> 2048
                    else -> 2880
                }
                var sampleSize = 1
                while (maxDim / sampleSize > maxEdgeLimit) {
                    sampleSize *= 2
                }

                val decodeOpts = BitmapFactory.Options().apply {
                    inSampleSize = sampleSize
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                }

                var width = 0
                var height = 0
                val framePixelsList = ArrayList<IntArray>(frameBytesList.size)
                for (bytes in frameBytesList) {
                    val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts) ?: continue
                    try {
                        if (width == 0) {
                            width = bmp.width
                            height = bmp.height
                        }
                        if (bmp.width == width && bmp.height == height) {
                            val buf = IntArray(width * height)
                            bmp.getPixels(buf, 0, width, 0, 0, width, height)
                            framePixelsList.add(buf)
                        }
                    } finally {
                        if (!bmp.isRecycled) bmp.recycle()
                    }
                }

                if (framePixelsList.isEmpty()) return@withContext frameBytesList.first()
                if (framePixelsList.size == 1) return@withContext frameBytesList.first()

                val framePixels = framePixelsList.toTypedArray()
                framePixelsList.clear()

                val mergedPixels = fuseHdrPixelFrames(
                    framePixels = framePixels,
                    width = width,
                    height = height,
                    nightBoost = nightBoost,
                    realisticMultiScale = realisticHdrFusion
                )

                val mergedBitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                try {
                    mergedBitmap.setPixels(mergedPixels, 0, width, 0, 0, width, height)
                    val output = ByteArrayOutputStream()
                    mergedBitmap.compress(Bitmap.CompressFormat.JPEG, 97, output)
                    output.toByteArray()
                } finally {
                    if (!mergedBitmap.isRecycled) mergedBitmap.recycle()
                }
            } catch (_: OutOfMemoryError) {
                frameBytesList.first()
            }
        }

    /**
     * Pure-Kotlin Smart HDR pyramid fusion entry point (unit-testable on JVM without Bitmap).
     * Combines coarse translation registration, de-ghosting, Mertens quality weights
     * (exposedness + local contrast + saturation), 4-level Laplacian pyramid blending,
     * and realistic filmic highlight/shadow roll-off matching flagship computational HDR.
     */
    internal fun fuseHdrPixelFrames(
        framePixels: Array<IntArray>,
        width: Int,
        height: Int,
        nightBoost: Boolean = false,
        realisticMultiScale: Boolean = true
    ): IntArray {
        val count = framePixels.size
        val n = width * height
        if (count == 0 || n == 0) return IntArray(0)
        if (count == 1) return framePixels[0].copyOf()

        if (!realisticMultiScale || width < 16 || height < 16) {
            return simpleWeightedHdrFallback(framePixels, n, nightBoost)
        }

        // Convert to float RGB channels & align non-reference frames to middle reference frame
        val refIdx = count / 2
        val inv255 = 1f / 255f

        val framesR = Array(count) { f -> FloatArray(n) }
        val framesG = Array(count) { f -> FloatArray(n) }
        val framesB = Array(count) { f -> FloatArray(n) }
        val lumas = Array(count) { f -> FloatArray(n) }
        val meanLuma = FloatArray(count)

        for (f in 0 until count) {
            val pxArr = framePixels[f]
            val rArr = framesR[f]
            val gArr = framesG[f]
            val bArr = framesB[f]
            val yArr = lumas[f]
            var sumY = 0.0
            for (i in 0 until n) {
                val px = pxArr[i]
                val r = ((px ushr 16) and 0xFF) * inv255
                val g = ((px ushr 8) and 0xFF) * inv255
                val b = (px and 0xFF) * inv255
                rArr[i] = r
                gArr[i] = g
                bArr[i] = b
                val y = 0.2126f * r + 0.7152f * g + 0.0722f * b
                yArr[i] = y
                sumY += y
            }
            meanLuma[f] = (sumY / n.toDouble()).toFloat().coerceAtLeast(0.01f)
        }

        // Coarse handheld alignment (±6px) on strided grid using gain-normalized luma
        val refMean = meanLuma[refIdx]
        val refLuma = lumas[refIdx]
        for (f in 0 until count) {
            if (f == refIdx) continue
            val ratio = (refMean / meanLuma[f]).coerceIn(0.25f, 4.0f)
            val (dx, dy) = findCoarseAlignmentShift(refLuma, lumas[f], ratio, width, height, maxShift = 6)
            if (dx != 0 || dy != 0) {
                shiftBufferInPlace(framesR[f], width, height, dx, dy)
                shiftBufferInPlace(framesG[f], width, height, dx, dy)
                shiftBufferInPlace(framesB[f], width, height, dx, dy)
                shiftBufferInPlace(lumas[f], width, height, dx, dy)
            }
        }

        // Compute normalized Mertens + Ghost-rejection weight maps per frame
        val weights = Array(count) { FloatArray(n) }
        val weightSum = FloatArray(n)

        for (f in 0 until count) {
            val rArr = framesR[f]
            val gArr = framesG[f]
            val bArr = framesB[f]
            val yArr = lumas[f]
            val wArr = weights[f]
            val lumaRatio = (refMean / meanLuma[f]).coerceIn(0.25f, 4.0f)

            for (y in 0 until height) {
                val rowOff = y * width
                val ym1 = max(0, y - 1) * width
                val yp1 = min(height - 1, y + 1) * width
                for (x in 0 until width) {
                    val idx = rowOff + x
                    val r = rArr[idx]
                    val g = gArr[idx]
                    val b = bArr[idx]

                    // 1. Well-exposedness around natural midtone (peaks at 0.5)
                    val dr = r - 0.5f
                    val dg = g - 0.5f
                    val db = b - 0.5f
                    val wellExp = exp(-(dr * dr + dg * dg + db * db) / (2f * 0.23f * 0.23f))

                    // 2. Local contrast (4-neighbor Laplacian magnitude)
                    val xm1 = max(0, x - 1)
                    val xp1 = min(width - 1, x + 1)
                    val lap = abs(4f * yArr[idx] - yArr[ym1 + x] - yArr[yp1 + x] - yArr[rowOff + xm1] - yArr[rowOff + xp1])
                    val contrastWeight = 0.25f + (lap * 2.5f).coerceAtMost(1.5f)

                    // 3. Moderate saturation bonus (ignores clipped neutrals cleanly)
                    val mean = (r + g + b) / 3f
                    val sat = sqrt(((r - mean) * (r - mean) + (g - mean) * (g - mean) + (b - mean) * (b - mean)) / 3f)
                    val satWeight = 0.45f + sat * 0.55f

                    // 4. Anti-ghosting penalty against reference frame (in unsaturated reference regions)
                    val ghostPenalty = if (f == refIdx) {
                        1.0f
                    } else {
                        val rY = refLuma[idx]
                        if (rY in 0.08f..0.88f) {
                            val expectedY = (yArr[idx] * lumaRatio).coerceIn(0f, 1f)
                            val diff = abs(expectedY - rY)
                            if (diff > 0.24f) exp(-((diff - 0.24f) * 6.0f)) else 1.0f
                        } else {
                            1.0f
                        }
                    }

                    val w = (wellExp * contrastWeight * satWeight * ghostPenalty) + 1e-4f
                    wArr[idx] = w
                    weightSum[idx] += w
                }
            }
        }

        for (f in 0 until count) {
            val wArr = weights[f]
            for (i in 0 until n) {
                wArr[i] /= weightSum[i]
            }
        }

        // Release intermediate luma planes before allocating Laplacian pyramid buffers
        for (f in 0 until count) {
            lumas[f] = FloatArray(0)
        }

        // Build 4-level Gaussian/Laplacian pyramid fusion per RGB channel, releasing each plane after use
        val numLevels = 4
        val outR = fuseChannelPyramid(framesR, weights, width, height, numLevels)
        for (f in 0 until count) framesR[f] = FloatArray(0)
        val outG = fuseChannelPyramid(framesG, weights, width, height, numLevels)
        for (f in 0 until count) framesG[f] = FloatArray(0)
        val outB = fuseChannelPyramid(framesB, weights, width, height, numLevels)
        for (f in 0 until count) framesB[f] = FloatArray(0)

        // Realistic computational Smart-HDR tone finishing:
        // preserve natural skin & midtones, recover deep shadows cleanly without washing black floor,
        // and apply smooth AgX/filmic highlight roll-off so skies and light sources keep rich color.
        val outPixels = IntArray(n)
        for (i in 0 until n) {
            val r = outR[i].coerceIn(0f, 1f)
            val g = outG[i].coerceIn(0f, 1f)
            val b = outB[i].coerceIn(0f, 1f)

            val lum = 0.2126f * r + 0.7152f * g + 0.0722f * b
            val shadowStrength = if (nightBoost) 0.22f else 0.11f
            val shadowBoost = if (lum < 0.36f) {
                1f + shadowStrength * ((0.36f - lum) / 0.36f).pow(1.45f)
            } else {
                1f
            }
            val hiCompress = if (lum > 0.72f) {
                1f - 0.09f * ((lum - 0.72f) / 0.28f).pow(1.9f)
            } else {
                1f
            }
            // Subtle micro-contrast S-curve around 0.48 so HDR stays dimensional, never flat/muddy
            val toneScale = shadowBoost * hiCompress
            val tr = (r * toneScale).coerceIn(0f, 1f)
            val tg = (g * toneScale).coerceIn(0f, 1f)
            val tb = (b * toneScale).coerceIn(0f, 1f)

            val outLum = 0.2126f * tr + 0.7152f * tg + 0.0722f * tb
            val contrastGain = if (outLum in 0.18f..0.75f) 1.03f else 1.0f
            val fr = ((tr - outLum) * 1.04f + outLum * contrastGain).coerceIn(0f, 1f)
            val fg = ((tg - outLum) * 1.04f + outLum * contrastGain).coerceIn(0f, 1f)
            val fb = ((tb - outLum) * 1.04f + outLum * contrastGain).coerceIn(0f, 1f)

            val ir = (fr * 255f + 0.5f).toInt().coerceIn(0, 255)
            val ig = (fg * 255f + 0.5f).toInt().coerceIn(0, 255)
            val ib = (fb * 255f + 0.5f).toInt().coerceIn(0, 255)
            outPixels[i] = (0xFF shl 24) or (ir shl 16) or (ig shl 8) or ib
        }
        return outPixels
    }

    private fun simpleWeightedHdrFallback(framePixels: Array<IntArray>, n: Int, nightBoost: Boolean): IntArray {
        val mergedPixels = IntArray(n)
        val sigmaSq2 = 2.0 * 0.22 * 0.22
        val gain = if (nightBoost) 1.18 else 1.0
        for (i in 0 until n) {
            var sumR = 0.0
            var sumG = 0.0
            var sumB = 0.0
            var sumW = 0.0
            for (f in framePixels.indices) {
                val px = framePixels[f][i]
                val r = ((px ushr 16) and 0xFF) / 255.0
                val g = ((px ushr 8) and 0xFF) / 255.0
                val b = (px and 0xFF) / 255.0
                val wr = exp(-((r - 0.5) * (r - 0.5)) / sigmaSq2)
                val wg = exp(-((g - 0.5) * (g - 0.5)) / sigmaSq2)
                val wb = exp(-((b - 0.5) * (b - 0.5)) / sigmaSq2)
                val weight = (wr * wg * wb) + 0.001
                sumR += r * weight
                sumG += g * weight
                sumB += b * weight
                sumW += weight
            }
            val outR = (((sumR / sumW) * gain).coerceIn(0.0, 1.0) * 255.0).toInt()
            val outG = (((sumG / sumW) * gain).coerceIn(0.0, 1.0) * 255.0).toInt()
            val outB = (((sumB / sumW) * gain).coerceIn(0.0, 1.0) * 255.0).toInt()
            mergedPixels[i] = (0xFF shl 24) or (outR shl 16) or (outG shl 8) or outB
        }
        return mergedPixels
    }

    private fun findCoarseAlignmentShift(
        refLuma: FloatArray,
        movLuma: FloatArray,
        gainRatio: Float,
        w: Int,
        h: Int,
        maxShift: Int
    ): Pair<Int, Int> {
        var bestDx = 0
        var bestDy = 0
        var bestCost = Double.MAX_VALUE
        val step = max(4, min(w, h) / 48)
        for (dy in -maxShift..maxShift step 2) {
            for (dx in -maxShift..maxShift step 2) {
                var sad = 0.0
                var samples = 0
                for (y in maxShift until (h - maxShift) step step) {
                    val rowRef = y * w
                    val rowMov = (y + dy) * w
                    for (x in maxShift until (w - maxShift) step step) {
                        val refVal = refLuma[rowRef + x]
                        val movVal = (movLuma[rowMov + x + dx] * gainRatio).coerceIn(0f, 1f)
                        sad += abs(refVal - movVal)
                        samples++
                    }
                }
                val avg = if (samples > 0) sad / samples else Double.MAX_VALUE
                if (avg < bestCost) {
                    bestCost = avg
                    bestDx = dx
                    bestDy = dy
                }
            }
        }
        return bestDx to bestDy
    }

    private fun shiftBufferInPlace(buf: FloatArray, w: Int, h: Int, dx: Int, dy: Int) {
        val copy = buf.copyOf()
        for (y in 0 until h) {
            val sy = (y + dy).coerceIn(0, h - 1)
            val dstRow = y * w
            val srcRow = sy * w
            for (x in 0 until w) {
                val sx = (x + dx).coerceIn(0, w - 1)
                buf[dstRow + x] = copy[srcRow + sx]
            }
        }
    }

    private fun fuseChannelPyramid(
        channels: Array<FloatArray>,
        weights: Array<FloatArray>,
        width: Int,
        height: Int,
        levels: Int
    ): FloatArray {
        val count = channels.size
        // Dimensions per level
        val widths = IntArray(levels)
        val heights = IntArray(levels)
        widths[0] = width
        heights[0] = height
        for (l in 1 until levels) {
            widths[l] = max(2, (widths[l - 1] + 1) / 2)
            heights[l] = max(2, (heights[l - 1] + 1) / 2)
        }

        val fusedPyr = Array(levels) { l -> FloatArray(widths[l] * heights[l]) }

        for (f in 0 until count) {
            var curImg = channels[f]
            var curWgt = weights[f]

            for (l in 0 until levels - 1) {
                val cw = widths[l]
                val ch = heights[l]
                val nw = widths[l + 1]
                val nh = heights[l + 1]

                val downImg = downsample2x(curImg, cw, ch, nw, nh)
                val upImg = upsample2x(downImg, nw, nh, cw, ch)
                val downWgt = downsample2x(curWgt, cw, ch, nw, nh)

                val outLevel = fusedPyr[l]
                for (i in 0 until (cw * ch)) {
                    val lap = curImg[i] - upImg[i]
                    outLevel[i] += lap * curWgt[i]
                }

                curImg = downImg
                curWgt = downWgt
            }

            // Coarsest residual level
            val last = levels - 1
            val lastOut = fusedPyr[last]
            for (i in lastOut.indices) {
                lastOut[i] += curImg[i] * curWgt[i]
            }
        }

        // Collapse fused Laplacian pyramid back up
        var recon = fusedPyr[levels - 1]
        for (l in (levels - 2) downTo 0) {
            val cw = widths[l]
            val ch = heights[l]
            val nw = widths[l + 1]
            val nh = heights[l + 1]
            val up = upsample2x(recon, nw, nh, cw, ch)
            val lap = fusedPyr[l]
            val nextRecon = FloatArray(cw * ch)
            for (i in nextRecon.indices) {
                nextRecon[i] = up[i] + lap[i]
            }
            recon = nextRecon
        }
        return recon
    }

    private fun downsample2x(src: FloatArray, sw: Int, sh: Int, dw: Int, dh: Int): FloatArray {
        val dst = FloatArray(dw * dh)
        for (y in 0 until dh) {
            val sy = min(sh - 1, y * 2)
            val sy1 = min(sh - 1, sy + 1)
            val row0 = sy * sw
            val row1 = sy1 * sw
            val dRow = y * dw
            for (x in 0 until dw) {
                val sx = min(sw - 1, x * 2)
                val sx1 = min(sw - 1, sx + 1)
                dst[dRow + x] = 0.25f * (src[row0 + sx] + src[row0 + sx1] + src[row1 + sx] + src[row1 + sx1])
            }
        }
        return dst
    }

    private fun upsample2x(src: FloatArray, sw: Int, sh: Int, dw: Int, dh: Int): FloatArray {
        val dst = FloatArray(dw * dh)
        for (y in 0 until dh) {
            val fy = y * 0.5f
            val y0 = fy.toInt().coerceIn(0, sh - 1)
            val y1 = min(sh - 1, y0 + 1)
            val wy = fy - y0
            val omy = 1f - wy
            val row0 = y0 * sw
            val row1 = y1 * sw
            val dRow = y * dw
            for (x in 0 until dw) {
                val fx = x * 0.5f
                val x0 = fx.toInt().coerceIn(0, sw - 1)
                val x1 = min(sw - 1, x0 + 1)
                val wx = fx - x0
                val omx = 1f - wx
                val top = src[row0 + x0] * omx + src[row0 + x1] * wx
                val bot = src[row1 + x0] * omx + src[row1 + x1] * wx
                dst[dRow + x] = top * omy + bot * wy
            }
        }
        return dst
    }

    /**
     * Computes the minimum zoom-in scale factor (>= 1.0) so rotating a [width] x [height] photo by
     * [correctionDeg] fills the original frame cleanly with zero black corner wedges.
     */
    fun computeAutoLevelInscribedZoom(width: Int, height: Int, correctionDeg: Float): Float {
        val clampedDeg = abs(correctionDeg.coerceIn(-45f, 45f))
        if (clampedDeg < 0.35f || width <= 0 || height <= 0) return 1f
        val w = width.toDouble()
        val h = height.toDouble()
        val rad = Math.toRadians(clampedDeg.toDouble())
        val sinA = kotlin.math.sin(rad)
        val cosA = kotlin.math.cos(rad)
        val scaleW = (w * cosA + h * sinA) / w
        val scaleH = (h * cosA + w * sinA) / h
        return (max(scaleW, scaleH) * 1.01).toFloat().coerceIn(1f, 2.25f)
    }

    /**
     * Straightens a tilted photo by rotating by [correctionDeg] and scaling to the largest
     * inscribed clean rectangle in a single allocation so zero black corner wedges appear (Auto-Level).
     */
    fun applyAutoLevelStraighten(src: Bitmap, correctionDeg: Float): Bitmap {
        val clampedDeg = correctionDeg.coerceIn(-45f, 45f)
        if (abs(clampedDeg) < 0.35f) return src
        val zoomIn = computeAutoLevelInscribedZoom(src.width, src.height, clampedDeg)

        val out = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val matrix = Matrix().apply {
            postTranslate(-src.width / 2f, -src.height / 2f)
            postRotate(clampedDeg)
            postScale(zoomIn, zoomIn)
            postTranslate(src.width / 2f, src.height / 2f)
        }
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        canvas.drawBitmap(src, matrix, paint)
        return out
    }

    fun kelvinToRggbGains(kelvin: Int): RggbChannelVector {
        // Full hardware Kelvin range 1000K (candlelight/deep warm) to 15000K (deep sky/cool)
        val temp = kelvin.coerceIn(1000, 15000) / 100.0
        val red = if (temp <= 66.0) {
            1.0f
        } else {
            (329.698727446 * (temp - 60.0).pow(-0.1332047592) / 255.0).toFloat().coerceIn(0.45f, 2.5f)
        }
        val green = if (temp <= 66.0) {
            ((99.4708025861 * ln(temp.coerceAtLeast(10.0)) - 161.1195681661) / 255.0).toFloat().coerceIn(0.35f, 2.0f)
        } else {
            ((288.1221695283 * (temp - 60.0).pow(-0.0755148492)) / 255.0).toFloat().coerceIn(0.45f, 2.0f)
        }
        val blue = when {
            temp >= 66.0 -> 1.0f
            temp <= 19.0 -> 0.25f
            else -> ((138.5177312231 * ln(temp - 10.0) - 305.0447927307) / 255.0).toFloat().coerceIn(0.25f, 2.2f)
        }
        val gNorm = green.coerceAtLeast(0.35f)
        val rGain = (2.0f - red / gNorm).coerceIn(0.75f, 3.4f)
        val bGain = (2.0f - blue / gNorm).coerceIn(0.75f, 3.4f)
        return RggbChannelVector(rGain, 1.0f, 1.0f, bGain)
    }
}
