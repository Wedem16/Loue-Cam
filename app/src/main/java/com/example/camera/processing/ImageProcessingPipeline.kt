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
import com.example.camera.model.AspectRatioOption
import com.example.camera.model.CameraFilter
import com.example.camera.model.PhotoFormatOption
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.pow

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
        underwaterBoost: Boolean = false
    ): ByteArray = withContext(Dispatchers.Default) {
        val safeDigitalZoom = digitalZoomScale.coerceIn(1.0f, 30.0f)
        val needsEdit = filter != CameraFilter.ORIGINAL ||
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
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 4096) {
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

        // Apply mirror if front camera mirror enabled
        val oriented = if (mirrorHorizontal) {
            val matrix = Matrix().apply { preScale(-1f, 1f) }
            Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true).also {
                if (it != decoded) decoded.recycle()
            }
        } else {
            decoded
        }

        // Aspect ratio crop
        val aspectCropped = cropToAspect(oriented, aspectRatio).also {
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

        val outBitmap = Bitmap.createBitmap(
            sourceForRender.width,
            sourceForRender.height + footerHeight,
            Bitmap.Config.ARGB_8888
        )
        val canvas = Canvas(outBitmap)

        val cubeLut = if (context != null && filter != CameraFilter.ORIGINAL) {
            CubeLutEngine.loadLut(context, filter)
        } else {
            null
        }

        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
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
        paint.colorFilter = ColorMatrixColorFilter(matrix)
        canvas.drawBitmap(sourceForRender, 0f, 0f, paint)
        val imageAreaHeight = sourceForRender.height
        sourceForRender.recycle()

        if (cubeLut != null) {
            CubeLutEngine.applyToBitmapInPlace(outBitmap, cubeLut, heightLimit = imageAreaHeight)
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
                outBitmap.compress(Bitmap.CompressFormat.JPEG, 94, output)
            }
        }
        outBitmap.recycle()
        output.toByteArray()
    }

    private fun cropToAspect(src: Bitmap, option: AspectRatioOption): Bitmap {
        if (option == AspectRatioOption.RATIO_4_3) return src
        val w = src.width
        val h = src.height
        val targetRatio = if (w >= h) option.ratio else 1f / option.ratio
        val currentRatio = w.toFloat() / h.toFloat()
        return if (kotlin.math.abs(currentRatio - targetRatio) < 0.02f) {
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

    suspend fun mergeHdrFrames(frameBytesList: List<ByteArray>, nightBoost: Boolean = false): ByteArray? =
        withContext(Dispatchers.Default) {
            if (frameBytesList.isEmpty()) return@withContext null
            if (frameBytesList.size == 1) return@withContext frameBytesList.first()

            val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(frameBytesList.first(), 0, frameBytesList.first().size, boundsOpts)
            val maxDim = maxOf(boundsOpts.outWidth, boundsOpts.outHeight)
            var sampleSize = 1
            while (maxDim / sampleSize > 2560) {
                sampleSize *= 2
            }

            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }

            val bitmaps = frameBytesList.mapNotNull { bytes ->
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts)
            }
            if (bitmaps.isEmpty()) return@withContext frameBytesList.first()
            if (bitmaps.size == 1) {
                val out = ByteArrayOutputStream()
                bitmaps.first().compress(Bitmap.CompressFormat.JPEG, 95, out)
                bitmaps.first().recycle()
                return@withContext out.toByteArray()
            }

            val width = bitmaps.first().width
            val height = bitmaps.first().height
            val pixelCount = width * height

            val compatibleBitmaps = bitmaps.filter { it.width == width && it.height == height }
            val framePixels = Array(compatibleBitmaps.size) { idx ->
                IntArray(pixelCount).also { buf ->
                    compatibleBitmaps[idx].getPixels(buf, 0, width, 0, 0, width, height)
                }
            }
            compatibleBitmaps.forEach { it.recycle() }

            val mergedPixels = IntArray(pixelCount)
            val sigmaSq2 = 2.0 * 0.22 * 0.22
            val gain = if (nightBoost) 1.24 else 1.0

            for (i in 0 until pixelCount) {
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

            val mergedBitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            mergedBitmap.setPixels(mergedPixels, 0, width, 0, 0, width, height)
            val output = ByteArrayOutputStream()
            mergedBitmap.compress(Bitmap.CompressFormat.JPEG, 94, output)
            mergedBitmap.recycle()
            output.toByteArray()
        }

    fun kelvinToRggbGains(kelvin: Int): RggbChannelVector {
        val temp = kelvin.coerceIn(2500, 8500) / 100.0
        val red = if (temp <= 66.0) {
            1.0f
        } else {
            (329.698727446 * (temp - 60.0).pow(-0.1332047592) / 255.0).toFloat().coerceIn(0.5f, 2.5f)
        }
        val green = if (temp <= 66.0) {
            ((99.4708025861 * ln(temp) - 161.1195681661) / 255.0).toFloat().coerceIn(0.5f, 2.0f)
        } else {
            ((288.1221695283 * (temp - 60.0).pow(-0.0755148492)) / 255.0).toFloat().coerceIn(0.5f, 2.0f)
        }
        val blue = when {
            temp >= 66.0 -> 1.0f
            temp <= 19.0 -> 0.4f
            else -> ((138.5177312231 * ln(temp - 10.0) - 305.0447927307) / 255.0).toFloat().coerceIn(0.4f, 2.2f)
        }
        val gNorm = green.coerceAtLeast(0.4f)
        val rGain = (2.0f - red / gNorm).coerceIn(0.8f, 3.0f)
        val bGain = (2.0f - blue / gNorm).coerceIn(0.8f, 3.0f)
        return RggbChannelVector(rGain, 1.0f, 1.0f, bGain)
    }
}
