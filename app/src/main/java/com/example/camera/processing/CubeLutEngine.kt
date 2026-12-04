package com.example.camera.processing

import android.content.Context
import android.graphics.Bitmap
import com.example.camera.model.CameraFilter
import java.io.BufferedInputStream
import java.io.InputStream
import kotlin.math.floor

data class CubeLut3D(
    val size: Int,
    val data: FloatArray
) {
    fun sampleRgb(r: Float, g: Float, b: Float): FloatArray {
        val n = size
        val maxIdx = (n - 1).toFloat()
        val rf = (r.coerceIn(0f, 1f) * maxIdx)
        val gf = (g.coerceIn(0f, 1f) * maxIdx)
        val bf = (b.coerceIn(0f, 1f) * maxIdx)

        val r0 = floor(rf).toInt().coerceIn(0, n - 1)
        val g0 = floor(gf).toInt().coerceIn(0, n - 1)
        val b0 = floor(bf).toInt().coerceIn(0, n - 1)
        val r1 = (r0 + 1).coerceAtMost(n - 1)
        val g1 = (g0 + 1).coerceAtMost(n - 1)
        val b1 = (b0 + 1).coerceAtMost(n - 1)

        val dr = rf - r0
        val dg = gf - g0
        val db = bf - b0

        val out = FloatArray(3)
        sampleInto(r0, g0, b0, r1, g1, b1, dr, dg, db, out)
        return out
    }

    internal fun sampleInto(
        r0: Int,
        g0: Int,
        b0: Int,
        r1: Int,
        g1: Int,
        b1: Int,
        dr: Float,
        dg: Float,
        db: Float,
        out: FloatArray
    ) {
        val n = size
        val n2 = n * n

        val i000 = (b0 * n2 + g0 * n + r0) * 3
        val i100 = (b0 * n2 + g0 * n + r1) * 3
        val i010 = (b0 * n2 + g1 * n + r0) * 3
        val i110 = (b0 * n2 + g1 * n + r1) * 3
        val i001 = (b1 * n2 + g0 * n + r0) * 3
        val i101 = (b1 * n2 + g0 * n + r1) * 3
        val i011 = (b1 * n2 + g1 * n + r0) * 3
        val i111 = (b1 * n2 + g1 * n + r1) * 3

        val omr = 1f - dr
        val omg = 1f - dg
        val omb = 1f - db

        for (c in 0..2) {
            val c00 = data[i000 + c] * omr + data[i100 + c] * dr
            val c10 = data[i010 + c] * omr + data[i110 + c] * dr
            val c01 = data[i001 + c] * omr + data[i101 + c] * dr
            val c11 = data[i011 + c] * omr + data[i111 + c] * dr

            val c0 = c00 * omg + c10 * dg
            val c1 = c01 * omg + c11 * dg

            out[c] = (c0 * omb + c1 * db).coerceIn(0f, 1f)
        }
    }
}

object CubeLutEngine {

    @Volatile
    private var cachedFilter: CameraFilter? = null

    @Volatile
    private var cachedLut: CubeLut3D? = null

    fun assetPathForFilter(filter: CameraFilter): String? {
        return when (filter) {
            CameraFilter.ORIGINAL -> null
            CameraFilter.KODAK_PORTRA -> "luts/kodak_portra.cube"
            CameraFilter.FUJI_VELVIA -> "luts/fuji_velvia.cube"
            CameraFilter.CINE_TEAL_ORANGE -> "luts/cine_teal_orange.cube"
            CameraFilter.LEICA_MONOCHROM -> "luts/leica_monochrom.cube"
            CameraFilter.KODAK_GOLD -> "luts/kodak_gold.cube"
            CameraFilter.CYBER_NEON -> "luts/cyber_neon.cube"
            CameraFilter.BLEACH_BYPASS -> "luts/bleach_bypass.cube"
            CameraFilter.VINTAGE_70S -> "luts/vintage_70s.cube"
            CameraFilter.NORDIC_COOL -> "luts/nordic_cool.cube"
            CameraFilter.AMBER -> "luts/amber.cube"
            CameraFilter.MOONLIGHT -> "luts/moonlight.cube"
            CameraFilter.PASTEL_SOFT -> "luts/pastel_soft.cube"
            CameraFilter.VIVID -> "luts/vivid.cube"
            CameraFilter.CINEMA -> "luts/cinema.cube"
            CameraFilter.NOIR -> "luts/noir.cube"
        }
    }

    @Synchronized
    fun loadLut(context: Context, filter: CameraFilter): CubeLut3D? {
        val assetPath = assetPathForFilter(filter) ?: return null
        if (cachedFilter == filter && cachedLut != null) {
            return cachedLut
        }
        val parsed = runCatching {
            context.assets.open(assetPath).use { stream ->
                parseCubeStream(stream)
            }
        }.getOrNull()
        if (parsed != null) {
            cachedFilter = filter
            cachedLut = parsed
        }
        return parsed
    }

    fun parseCubeStream(input: InputStream): CubeLut3D? {
        val reader = BufferedInputStream(input, 65536).bufferedReader(Charsets.US_ASCII)
        var size = -1
        var table: FloatArray? = null
        var cursor = 0
        val tmpFloats = FloatArray(3)

        reader.forEachLine { rawLine ->
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith('#')) return@forEachLine
            if (line.startsWith("TITLE", ignoreCase = true) ||
                line.startsWith("DOMAIN_MIN", ignoreCase = true) ||
                line.startsWith("DOMAIN_MAX", ignoreCase = true) ||
                line.startsWith("LUT_1D_SIZE", ignoreCase = true)
            ) {
                return@forEachLine
            }
            if (line.startsWith("LUT_3D_SIZE", ignoreCase = true)) {
                val parsedSize = line.substringAfter("LUT_3D_SIZE").trim().toIntOrNull()
                if (parsedSize != null && parsedSize in 2..129) {
                    size = parsedSize
                    table = FloatArray(parsedSize * parsedSize * parsedSize * 3)
                    cursor = 0
                }
                return@forEachLine
            }

            val tbl = table ?: return@forEachLine
            if (cursor + 2 >= tbl.size) return@forEachLine
            if (parseThreeFloats(line, tmpFloats)) {
                tbl[cursor++] = tmpFloats[0]
                tbl[cursor++] = tmpFloats[1]
                tbl[cursor++] = tmpFloats[2]
            }
        }

        val resolvedTable = table ?: return null
        if (size <= 1 || cursor < resolvedTable.size) return null
        return CubeLut3D(size = size, data = resolvedTable)
    }

    private fun parseThreeFloats(line: String, out: FloatArray): Boolean {
        val firstSpace = line.indexOf(' ')
        if (firstSpace <= 0) return false
        var s2 = firstSpace + 1
        while (s2 < line.length && line[s2] == ' ') s2++
        val secondSpace = line.indexOf(' ', s2)
        if (secondSpace <= s2) return false
        var s3 = secondSpace + 1
        while (s3 < line.length && line[s3] == ' ') s3++
        if (s3 >= line.length) return false

        val r = line.substring(0, firstSpace).toFloatOrNull() ?: return false
        val g = line.substring(s2, secondSpace).toFloatOrNull() ?: return false
        val b = line.substring(s3).toFloatOrNull() ?: return false
        out[0] = r.coerceIn(0f, 1f)
        out[1] = g.coerceIn(0f, 1f)
        out[2] = b.coerceIn(0f, 1f)
        return true
    }

    fun applyToBitmapInPlace(bitmap: Bitmap, lut: CubeLut3D, heightLimit: Int = bitmap.height) {
        val w = bitmap.width
        val h = heightLimit.coerceIn(0, bitmap.height)
        if (w <= 0 || h <= 0) return

        val rowPixels = IntArray(w)
        val n = lut.size
        val maxIdx = (n - 1).toFloat()
        val sampled = FloatArray(3)
        val inv255 = 1f / 255f

        for (y in 0 until h) {
            bitmap.getPixels(rowPixels, 0, w, 0, y, w, 1)
            for (x in 0 until w) {
                val px = rowPixels[x]
                val a = px and (0xFF shl 24)
                val rf = ((px ushr 16) and 0xFF) * inv255 * maxIdx
                val gf = ((px ushr 8) and 0xFF) * inv255 * maxIdx
                val bf = (px and 0xFF) * inv255 * maxIdx

                val r0 = floor(rf).toInt().coerceIn(0, n - 1)
                val g0 = floor(gf).toInt().coerceIn(0, n - 1)
                val b0 = floor(bf).toInt().coerceIn(0, n - 1)
                val r1 = (r0 + 1).coerceAtMost(n - 1)
                val g1 = (g0 + 1).coerceAtMost(n - 1)
                val b1 = (b0 + 1).coerceAtMost(n - 1)

                lut.sampleInto(
                    r0, g0, b0, r1, g1, b1,
                    rf - r0, gf - g0, bf - b0,
                    sampled
                )
                val outR = (sampled[0] * 255f + 0.5f).toInt().coerceIn(0, 255)
                val outG = (sampled[1] * 255f + 0.5f).toInt().coerceIn(0, 255)
                val outB = (sampled[2] * 255f + 0.5f).toInt().coerceIn(0, 255)
                rowPixels[x] = a or (outR shl 16) or (outG shl 8) or outB
            }
            bitmap.setPixels(rowPixels, 0, w, 0, y, w, 1)
        }
    }
}
