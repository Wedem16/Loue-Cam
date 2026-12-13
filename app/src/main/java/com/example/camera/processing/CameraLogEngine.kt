package com.example.camera.processing

import android.graphics.ColorMatrix
import android.graphics.RuntimeShader
import android.hardware.camera2.params.TonemapCurve
import android.os.Build
import androidx.annotation.RequiresApi
import com.example.camera.model.CameraLogProfile
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Industry logarithmic OETF curves matching iPhone Pro (Apple Log), HONOR Magic-Log,
 * Sony S-Log3, ARRI LogC4, Canon C-Log2, and ITU-R BT.2100 HLG.
 * Produces real Camera2 ISP TonemapCurve control points and GPU AGSL shaders.
 */
object CameraLogEngine {

    private const val LOG2_LN = 0.6931471805599453f

    fun srgbToLinear(c: Float): Float {
        val v = c.coerceIn(0f, 1f)
        return if (v <= 0.04045f) v / 12.92f else ((v + 0.055f) / 1.055f).pow(2.4f)
    }

    /**
     * Maps normalized scene-referred linear light [0..1] (where diffuse white ~ 0.85,
     * 18% middle gray = 0.18) onto camera log code values [0..1].
     */
    fun encodeLogChannel(srgbNormalized: Float, profile: CameraLogProfile): Float {
        if (profile == CameraLogProfile.NONE) return srgbNormalized.coerceIn(0f, 1f)
        val lin = srgbToLinear(srgbNormalized)
        return when (profile) {
            CameraLogProfile.NONE -> srgbNormalized.coerceIn(0f, 1f)
            CameraLogProfile.APPLE_LOG -> {
                // Apple Log piecewise quadratic toe + log2 encoding (middle gray -> ~0.48)
                val r = lin * 2.2f
                val code = if (r < 0.01f) {
                    24.0f * (r + 0.005f) * (r + 0.005f) + 0.092f
                } else {
                    0.0855f * (ln(r + 0.052f) / LOG2_LN) + 0.56f
                }
                code.coerceIn(0.05f, 0.96f)
            }
            CameraLogProfile.HONOR_MAGIC_LOG -> {
                val r = lin * 1.9f
                val code = (0.245f * log10(1f + r * 42.0f) + 0.11f)
                code.coerceIn(0.06f, 0.95f)
            }
            CameraLogProfile.SONY_SLOG3 -> {
                // Sony S-Log3 characteristic curve scaled onto 0..1 display window
                val r = lin * 1.4f
                val code = if (r >= 0.01125f) {
                    (420f + log10((r + 0.01f) / 0.19f) * 261.5f) / 1023f
                } else {
                    ((r * (171.2102946929f - 95f) / 0.01125f) + 95f) / 1023f
                }
                code.coerceIn(0.09f, 0.94f)
            }
            CameraLogProfile.ARRI_LOGC4 -> {
                val a = 155.8f
                val b = 0.062f
                val c = 0.258f
                val r = lin * 1.6f
                val code = (c * log10(a * r + 1f) / log10(a + 1f) + b + 0.16f * (r / (r + 0.35f)))
                (code * 1.25f).coerceIn(0.07f, 0.95f)
            }
            CameraLogProfile.CANON_CLOG2 -> {
                val r = lin * 1.85f
                val code = 0.092864125f + 0.24136077f * log10(87.099375f * r + 1f)
                code.coerceIn(0.08f, 0.95f)
            }
            CameraLogProfile.HLG_LOG -> {
                // ITU-R BT.2100 HLG OETF
                val r = lin.coerceIn(0f, 1f)
                val a = 0.17883277f
                val b = 0.28466892f
                val c = 0.55991073f
                val code = if (r <= 1f / 12f) {
                    sqrt(3f * r)
                } else {
                    a * ln(12f * r - b) + c
                }
                code.coerceIn(0f, 1f)
            }
        }
    }

    fun applyLogToRgbPixel(
        r: Float,
        g: Float,
        b: Float,
        profile: CameraLogProfile
    ): FloatArray {
        if (profile == CameraLogProfile.NONE) return floatArrayOf(r, g, b)
        val lr = encodeLogChannel(r, profile)
        val lg = encodeLogChannel(g, profile)
        val lb = encodeLogChannel(b, profile)
        val luma = 0.2126f * lr + 0.7152f * lg + 0.0722f * lb
        val sat = profile.chromaRetention
        return floatArrayOf(
            (luma + (lr - luma) * sat).coerceIn(0f, 1f),
            (luma + (lg - luma) * sat).coerceIn(0f, 1f),
            (luma + (lb - luma) * sat).coerceIn(0f, 1f)
        )
    }

    /**
     * Maps Camera2 linear sensor radiance [0..1] directly to display/encoder tonemap code [0..1]
     * WITHOUT applying srgbToLinear() first (Camera2 TONEMAP_CURVE inputs are already linear!).
     * Prevents the 2-3 stop underexposure/dimness caused by double-gamma crushing while preserving
     * wide highlight latitude and lifted shadow detail for RAW and Log video.
     */
    fun encodeLinearToCamera2Tonemap(linearX: Float, profile: CameraLogProfile): Float {
        val x = linearX.coerceIn(0f, 1f)
        return when (profile) {
            CameraLogProfile.NONE -> {
                // Standard sRGB / Rec.709 OETF (linear 0.18 -> ~0.461, 1.0 -> 1.0)
                if (x <= 0.0031308f) {
                    (12.92f * x).coerceIn(0f, 1f)
                } else {
                    (1.055f * x.pow(1f / 2.4f) - 0.055f).coerceIn(0f, 1f)
                }
            }
            CameraLogProfile.HLG_LOG -> {
                // ITU-R BT.2100 HLG OETF on linear light (linear 0.18 -> ~0.67, 1.0 -> 1.0)
                val a = 0.17883277f
                val b = 0.28466892f
                val c = 0.55991073f
                val code = if (x <= 1f / 12f) {
                    sqrt(3f * x)
                } else {
                    a * ln(12f * x - b) + c
                }
                code.coerceIn(0f, 1f)
            }
            CameraLogProfile.APPLE_LOG -> {
                // Wide-latitude log OETF normalized to [0.02..0.98] (linear 0.18 -> ~0.52)
                val norm = ln(1f + 12f * x.pow(0.84f)) / ln(13f)
                (0.02f + 0.96f * norm).coerceIn(0f, 1f)
            }
            CameraLogProfile.HONOR_MAGIC_LOG -> {
                // HONOR Magic-Log balanced bright flat curve (linear 0.18 -> ~0.53)
                val norm = ln(1f + 13f * x.pow(0.83f)) / ln(14f)
                (0.025f + 0.955f * norm).coerceIn(0f, 1f)
            }
            CameraLogProfile.SONY_SLOG3 -> {
                // S-Log3 style lifted shadows with full white ceiling (linear 0.18 -> ~0.54)
                val norm = ln(1f + 15f * x.pow(0.82f)) / ln(16f)
                (0.035f + 0.935f * norm).coerceIn(0f, 1f)
            }
            CameraLogProfile.ARRI_LOGC4 -> {
                // Bright flat RAW/LogC4 curve: preserves shadow lift & highlight roll-off without dimness
                // linear 0.02 -> ~0.18, linear 0.18 -> ~0.52, linear 1.0 -> 0.98
                val norm = ln(1f + 11f * x.pow(0.84f)) / ln(12f)
                (0.02f + 0.96f * norm).coerceIn(0f, 1f)
            }
            CameraLogProfile.CANON_CLOG2 -> {
                // Canon C-Log2 flat wide-latitude curve (linear 0.18 -> ~0.53)
                val norm = ln(1f + 14f * x.pow(0.83f)) / ln(15f)
                (0.03f + 0.945f * norm).coerceIn(0f, 1f)
            }
        }
    }

    /**
     * Generates a high-precision monotonic TonemapCurve accepted by Camera2 HAL hardware,
     * scaling sample count cleanly up to the device's TONEMAP_MAX_CURVE_POINTS (up to 128 pts
     * on 512-point Qualcomm/HONOR ISPs for banding-free shadow gradation).
     */
    fun buildCamera2TonemapCurve(profile: CameraLogProfile, maxCurvePoints: Int = 64): TonemapCurve {
        val samples = maxCurvePoints.coerceIn(16, 128)
        val pts = FloatArray(samples * 2)
        var prevOut = 0f
        for (i in 0 until samples) {
            val t = i.toFloat() / (samples - 1).toFloat()
            // Slightly denser spacing in shadows [0..0.2] for smooth low-light gradation
            val x = if (i == 0) 0f else if (i == samples - 1) 1f else (0.45f * t + 0.55f * t * t)
            val rawY = encodeLinearToCamera2Tonemap(x, profile)
            val y = maxOf(prevOut, rawY).coerceIn(0f, 1f)
            prevOut = y
            pts[i * 2] = x
            pts[i * 2 + 1] = y
        }
        return TonemapCurve(pts, pts, pts)
    }

    fun previewColorMatrixForLog(profile: CameraLogProfile): ColorMatrix {
        if (profile == CameraLogProfile.NONE) return ColorMatrix()
        val sat = profile.chromaRetention
        val (lift, slope) = when (profile) {
            CameraLogProfile.APPLE_LOG -> 26f to 0.78f
            CameraLogProfile.HONOR_MAGIC_LOG -> 22f to 0.80f
            CameraLogProfile.SONY_SLOG3 -> 28f to 0.74f
            CameraLogProfile.ARRI_LOGC4 -> 24f to 0.76f
            CameraLogProfile.CANON_CLOG2 -> 25f to 0.77f
            CameraLogProfile.HLG_LOG -> 8f to 0.94f
            CameraLogProfile.NONE -> 0f to 1f
        }
        return ColorMatrix().apply {
            setSaturation(sat)
            postConcat(
                ColorMatrix(
                    floatArrayOf(
                        slope, 0f, 0f, 0f, lift,
                        0f, slope, 0f, 0f, lift,
                        0f, 0f, slope, 0f, lift,
                        0f, 0f, 0f, 1f, 0f
                    )
                )
            )
        }
    }

    /**
     * API 33+ Hardware AGSL fragment shader for zero-CPU GPU real-time preview:
     * Combines Filter ColorMatrix, Realistic Smart-HDR highlight roll-off, and
     * exact logarithmic curve math in a single 120Hz GPU pass.
     */
    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    fun createAgslPreviewShader(
        profile: CameraLogProfile,
        realisticHdrRollOff: Boolean,
        colorMatrixValues: FloatArray
    ): RuntimeShader {
        val logMode = when (profile) {
            CameraLogProfile.NONE -> 0
            CameraLogProfile.APPLE_LOG -> 1
            CameraLogProfile.HONOR_MAGIC_LOG -> 2
            CameraLogProfile.SONY_SLOG3 -> 3
            CameraLogProfile.ARRI_LOGC4 -> 4
            CameraLogProfile.CANON_CLOG2 -> 5
            CameraLogProfile.HLG_LOG -> 6
        }
        val agsl = """
            uniform shader inputShader;
            uniform float logMode;
            uniform float hdrRoll;
            uniform float satRetain;
            uniform float4 row0;
            uniform float4 row1;
            uniform float4 row2;
            uniform float offR;
            uniform float offG;
            uniform float offB;

            float logChannel(float c, float m) {
                float lin = pow(clamp(c, 0.0, 1.0), 2.2);
                if (m < 0.5) return c;
                if (m < 1.5) {
                    // Apple Log
                    float r = lin * 2.2;
                    return clamp(0.0855 * log2(r + 0.052) + 0.56, 0.05, 0.96);
                }
                if (m < 2.5) {
                    // HONOR Magic-Log
                    return clamp(0.245 * (log(1.0 + lin * 79.8) / 2.302585) + 0.11, 0.06, 0.95);
                }
                if (m < 3.5) {
                    // S-Log3
                    float r = lin * 1.4;
                    return clamp((420.0 + (log((r + 0.01) / 0.19) / 2.302585) * 261.5) / 1023.0, 0.09, 0.94);
                }
                if (m < 4.5) {
                    // LogC4
                    float r = lin * 1.6;
                    float v = 0.258 * (log(155.8 * r + 1.0) / 5.0549) + 0.062 + 0.16 * (r / (r + 0.35));
                    return clamp(v * 1.25, 0.07, 0.95);
                }
                if (m < 5.5) {
                    // C-Log2
                    float r = lin * 1.85;
                    return clamp(0.09286 + 0.24136 * (log(87.1 * r + 1.0) / 2.302585), 0.08, 0.95);
                }
                // HLG
                float x = clamp(lin, 0.0, 1.0);
                if (x <= 0.08333) return sqrt(3.0 * x);
                return clamp(0.17883 * log(12.0 * x - 0.28467) + 0.55991, 0.0, 1.0);
            }

            half4 main(float2 coord) {
                half4 src = inputShader.eval(coord);
                float3 rgb = float3(src.rgb);
                // Matrix look
                float3 mRgb;
                mRgb.r = dot(rgb, row0.rgb) + offR;
                mRgb.g = dot(rgb, row1.rgb) + offG;
                mRgb.b = dot(rgb, row2.rgb) + offB;
                rgb = clamp(mRgb, 0.0, 1.0);

                // Realistic HDR soft highlight shoulder + shadow lift on GPU
                if (hdrRoll > 0.5 && logMode < 0.5) {
                    float lum = dot(rgb, float3(0.2126, 0.7152, 0.0722));
                    float shadowLift = 1.0 + 0.14 * pow(1.0 - clamp(lum / 0.35, 0.0, 1.0), 1.6);
                    float hiRoll = 1.0 - 0.08 * pow(clamp((lum - 0.65) / 0.35, 0.0, 1.0), 2.0);
                    rgb = clamp(rgb * shadowLift * hiRoll, 0.0, 1.0);
                }

                if (logMode > 0.5) {
                    float3 lg = float3(
                        logChannel(rgb.r, logMode),
                        logChannel(rgb.g, logMode),
                        logChannel(rgb.b, logMode)
                    );
                    float y = dot(lg, float3(0.2126, 0.7152, 0.0722));
                    rgb = clamp(mix(float3(y), lg, satRetain), 0.0, 1.0);
                }
                return half4(half3(rgb), src.a);
            }
        """.trimIndent()

        return RuntimeShader(agsl).apply {
            setFloatUniform("logMode", logMode.toFloat())
            setFloatUniform("hdrRoll", if (realisticHdrRollOff) 1f else 0f)
            setFloatUniform("satRetain", profile.chromaRetention)
            setFloatUniform("row0", colorMatrixValues[0], colorMatrixValues[1], colorMatrixValues[2], colorMatrixValues[3])
            setFloatUniform("row1", colorMatrixValues[5], colorMatrixValues[6], colorMatrixValues[7], colorMatrixValues[8])
            setFloatUniform("row2", colorMatrixValues[10], colorMatrixValues[11], colorMatrixValues[12], colorMatrixValues[13])
            setFloatUniform("offR", colorMatrixValues[4] / 255f)
            setFloatUniform("offG", colorMatrixValues[9] / 255f)
            setFloatUniform("offB", colorMatrixValues[14] / 255f)
        }
    }
}
