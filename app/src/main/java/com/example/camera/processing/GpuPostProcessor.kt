package com.example.camera.processing

import android.graphics.Bitmap
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES20
import android.opengl.GLES30
import android.opengl.GLUtils
import android.os.Build
import com.example.camera.model.CameraLogProfile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/**
 * Hardware-accelerated OpenGL ES 3.0 + EGL14 offscreen GPU image pipeline.
 * Runs 3D LUT trilinear hardware texture lookups, logarithmic OETF encoding
 * (Apple Log, Magic-Log, S-Log3, LogC4, C-Log2, HLG), and filmic HDR tone mapping
 * directly on the mobile GPU with zero CPU per-pixel bottlenecks.
 */
object GpuPostProcessor {

    private val gpuLock = Any()

    private val VERTEX_SHADER = """
        #version 300 es
        layout(location = 0) in vec2 aPos;
        layout(location = 1) in vec2 aUv;
        out vec2 vUv;
        void main() {
            vUv = aUv;
            gl_Position = vec4(aPos, 0.0, 1.0);
        }
    """.trimIndent()

    private val FRAGMENT_SHADER = """
        #version 300 es
        precision highp float;
        precision highp sampler3D;

        in vec2 vUv;
        out vec4 fragColor;

        uniform sampler2D uSrcTex;
        uniform sampler3D uLutTex;
        uniform float uLutSize;
        uniform int uHasLut;
        uniform int uLogMode;
        uniform int uApplyHdrRollOff;
        uniform float uSatRetain;
        uniform mat4 uColorMat;
        uniform vec4 uColorOffset;

        float encodeLog(float c, int m) {
            float lin = pow(clamp(c, 0.0, 1.0), 2.2);
            if (m == 1) {
                // Apple Log
                float r = lin * 2.2;
                return clamp(0.0855 * log2(r + 0.052) + 0.56, 0.05, 0.96);
            }
            if (m == 2) {
                // HONOR Magic-Log
                return clamp(0.245 * (log(1.0 + lin * 79.8) / 2.302585) + 0.11, 0.06, 0.95);
            }
            if (m == 3) {
                // Sony S-Log3
                float r = lin * 1.4;
                return clamp((420.0 + (log((r + 0.01) / 0.19) / 2.302585) * 261.5) / 1023.0, 0.09, 0.94);
            }
            if (m == 4) {
                // ARRI LogC4
                float r = lin * 1.6;
                float v = 0.258 * (log(155.8 * r + 1.0) / 5.0549) + 0.062 + 0.16 * (r / (r + 0.35));
                return clamp(v * 1.25, 0.07, 0.95);
            }
            if (m == 5) {
                // Canon C-Log2
                float r = lin * 1.85;
                return clamp(0.09286 + 0.24136 * (log(87.1 * r + 1.0) / 2.302585), 0.08, 0.95);
            }
            if (m == 6) {
                // HLG BT.2100
                float x = clamp(lin, 0.0, 1.0);
                if (x <= 0.08333) return sqrt(3.0 * x);
                return clamp(0.17883 * log(12.0 * x - 0.28467) + 0.55991, 0.0, 1.0);
            }
            return c;
        }

        void main() {
            vec4 px = texture(uSrcTex, vUv);
            vec4 transformed = uColorMat * vec4(px.rgb, 1.0) + uColorOffset;
            vec3 rgb = clamp(transformed.rgb, 0.0, 1.0);

            if (uHasLut == 1) {
                vec3 lutUv = (rgb * (uLutSize - 1.0) + 0.5) / uLutSize;
                rgb = clamp(texture(uLutTex, lutUv).rgb, 0.0, 1.0);
            }

            if (uApplyHdrRollOff == 1 && uLogMode == 0) {
                float lum = dot(rgb, vec3(0.2126, 0.7152, 0.0722));
                float shadowLift = 1.0 + 0.10 * pow(1.0 - clamp(lum / 0.36, 0.0, 1.0), 1.6);
                float hiShoulder = 1.0 - 0.07 * pow(clamp((lum - 0.68) / 0.32, 0.0, 1.0), 2.0);
                rgb = clamp(rgb * shadowLift * hiShoulder, 0.0, 1.0);
            }

            if (uLogMode > 0) {
                vec3 lg = vec3(
                    encodeLog(rgb.r, uLogMode),
                    encodeLog(rgb.g, uLogMode),
                    encodeLog(rgb.b, uLogMode)
                );
                float y = dot(lg, vec3(0.2126, 0.7152, 0.0722));
                rgb = clamp(mix(vec3(y), lg, uSatRetain), 0.0, 1.0);
            }

            fragColor = vec4(rgb, px.a);
        }
    """.trimIndent()

    fun isGpuHardwareAvailable(): Boolean {
        if (Build.FINGERPRINT.contains("generic", ignoreCase = true) && Build.HARDWARE.contains("ranchu", ignoreCase = true)) {
            // Ranchu supports GLES 3.0 SwiftShader/Host GPU too, so test real EGL display
        }
        return runCatching {
            val dpy = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            dpy != EGL14.EGL_NO_DISPLAY
        }.getOrDefault(false)
    }

    /**
     * Renders [srcBitmap] on an offscreen OpenGL ES 3.0 FBO applying [colorMatrix20],
     * optional hardware 3D [lut], [logProfile], and realistic HDR filmic shoulder.
     * Returns null if GPU EGL initialization fails on a headless test device so callers can fall back to CPU.
     */
    fun processBitmapOnGpu(
        srcBitmap: Bitmap,
        colorMatrix20: FloatArray?,
        lut: CubeLut3D?,
        logProfile: CameraLogProfile,
        applyRealisticHdrRollOff: Boolean
    ): Bitmap? = synchronized(gpuLock) {
        val w = srcBitmap.width
        val h = srcBitmap.height
        if (w <= 0 || h <= 0) return null

        var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
        var context: EGLContext = EGL14.EGL_NO_CONTEXT
        var surface: EGLSurface = EGL14.EGL_NO_SURFACE
        var program = 0
        val textures = IntArray(2)
        var fbo = 0

        try {
            display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            if (display == EGL14.EGL_NO_DISPLAY) return null
            val version = IntArray(2)
            if (!EGL14.eglInitialize(display, version, 0, version, 1)) return null

            val configAttribs = intArrayOf(
                EGL14.EGL_RENDERABLE_TYPE, 0x0040, // EGL_OPENGL_ES3_BIT_KHR
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_NONE
            )
            val configs = arrayOfNulls<EGLConfig>(1)
            val numConfigs = IntArray(1)
            if (!EGL14.eglChooseConfig(display, configAttribs, 0, configs, 0, 1, numConfigs, 0) || numConfigs[0] <= 0) {
                return null
            }
            val config = configs[0] ?: return null

            val ctxAttribs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE)
            context = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT, ctxAttribs, 0)
            if (context == EGL14.EGL_NO_CONTEXT) return null

            // 1x1 Pbuffer + explicit FBO for full image size avoids Pbuffer dimension limits on some GPUs
            val surfAttribs = intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE)
            surface = EGL14.eglCreatePbufferSurface(display, config, surfAttribs, 0)
            if (surface == EGL14.EGL_NO_SURFACE) return null
            if (!EGL14.eglMakeCurrent(display, surface, surface, context)) return null

            val maxTex = IntArray(1)
            GLES30.glGetIntegerv(GLES30.GL_MAX_TEXTURE_SIZE, maxTex, 0)
            if (w > maxTex[0] || h > maxTex[0]) return null

            program = buildProgram(VERTEX_SHADER, FRAGMENT_SHADER)
            if (program == 0) return null

            GLES30.glGenTextures(2, textures, 0)
            val srcTex = textures[0]
            val dstTex = textures[1]
            var lutTex = 0

            // Upload source bitmap
            GLES30.glBindTexture(GLES20.GL_TEXTURE_2D, srcTex)
            GLES30.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES30.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES30.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, srcBitmap, 0)

            // Allocate destination FBO texture
            GLES30.glBindTexture(GLES20.GL_TEXTURE_2D, dstTex)
            GLES30.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_NEAREST)
            GLES30.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_NEAREST)
            GLES30.glTexImage2D(
                GLES20.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8, w, h, 0,
                GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null
            )

            val fboArr = IntArray(1)
            GLES30.glGenFramebuffers(1, fboArr, 0)
            fbo = fboArr[0]
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo)
            GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, dstTex, 0)
            if (GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER) != GLES30.GL_FRAMEBUFFER_COMPLETE) {
                return null
            }

            if (lut != null) {
                lutTex = upload3dLutTexture(lut)
            }

            GLES30.glViewport(0, 0, w, h)
            GLES30.glUseProgram(program)

            val quadBuf = createQuadBuffer()
            quadBuf.position(0)
            GLES30.glEnableVertexAttribArray(0)
            GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 16, quadBuf)
            quadBuf.position(2)
            GLES30.glEnableVertexAttribArray(1)
            GLES30.glVertexAttribPointer(1, 2, GLES30.GL_FLOAT, false, 16, quadBuf)

            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES20.GL_TEXTURE_2D, srcTex)
            GLES30.glUniform1i(GLES30.glGetUniformLocation(program, "uSrcTex"), 0)

            if (lutTex != 0 && lut != null) {
                GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
                GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, lutTex)
                GLES30.glUniform1i(GLES30.glGetUniformLocation(program, "uLutTex"), 1)
                GLES30.glUniform1f(GLES30.glGetUniformLocation(program, "uLutSize"), lut.size.toFloat())
                GLES30.glUniform1i(GLES30.glGetUniformLocation(program, "uHasLut"), 1)
            } else {
                GLES30.glUniform1f(GLES30.glGetUniformLocation(program, "uLutSize"), 2.0f)
                GLES30.glUniform1i(GLES30.glGetUniformLocation(program, "uHasLut"), 0)
            }

            val logModeInt = when (logProfile) {
                CameraLogProfile.NONE -> 0
                CameraLogProfile.APPLE_LOG -> 1
                CameraLogProfile.HONOR_MAGIC_LOG -> 2
                CameraLogProfile.SONY_SLOG3 -> 3
                CameraLogProfile.ARRI_LOGC4 -> 4
                CameraLogProfile.CANON_CLOG2 -> 5
                CameraLogProfile.HLG_LOG -> 6
            }
            GLES30.glUniform1i(GLES30.glGetUniformLocation(program, "uLogMode"), logModeInt)
            GLES30.glUniform1i(GLES30.glGetUniformLocation(program, "uApplyHdrRollOff"), if (applyRealisticHdrRollOff) 1 else 0)
            GLES30.glUniform1f(GLES30.glGetUniformLocation(program, "uSatRetain"), logProfile.chromaRetention)

            val cm = colorMatrix20 ?: floatArrayOf(
                1f, 0f, 0f, 0f, 0f,
                0f, 1f, 0f, 0f, 0f,
                0f, 0f, 1f, 0f, 0f,
                0f, 0f, 0f, 1f, 0f
            )
            // Column-major 4x4 matrix
            val mat4 = floatArrayOf(
                cm[0], cm[5], cm[10], cm[15],
                cm[1], cm[6], cm[11], cm[16],
                cm[2], cm[7], cm[12], cm[17],
                cm[3], cm[8], cm[13], cm[18]
            )
            GLES30.glUniformMatrix4fv(GLES30.glGetUniformLocation(program, "uColorMat"), 1, false, mat4, 0)
            GLES30.glUniform4f(
                GLES30.glGetUniformLocation(program, "uColorOffset"),
                cm[4] / 255f,
                cm[9] / 255f,
                cm[14] / 255f,
                cm[19] / 255f
            )

            GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)

            val pixelBuf = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder())
            GLES30.glReadPixels(0, 0, w, h, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, pixelBuf)
            pixelBuf.rewind()

            val outBmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            outBmp.copyPixelsFromBuffer(pixelBuf)

            if (lutTex != 0) {
                GLES30.glDeleteTextures(1, intArrayOf(lutTex), 0)
            }
            return outBmp
        } catch (_: Throwable) {
            return null
        } finally {
            if (fbo != 0) runCatching { GLES30.glDeleteFramebuffers(1, intArrayOf(fbo), 0) }
            runCatching { GLES30.glDeleteTextures(2, textures, 0) }
            if (program != 0) runCatching { GLES30.glDeleteProgram(program) }
            if (display != EGL14.EGL_NO_DISPLAY) {
                EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                if (surface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, surface)
                if (context != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, context)
                EGL14.eglTerminate(display)
            }
        }
    }

    private fun upload3dLutTexture(lut: CubeLut3D): Int {
        val sz = lut.size
        val data = lut.data
        val rgba = ByteArray(sz * sz * sz * 4)
        var i = 0
        var o = 0
        val count = sz * sz * sz
        while (i < count) {
            val sIdx = i * 3
            rgba[o++] = (data[sIdx].coerceIn(0f, 1f) * 255f + 0.5f).toInt().toByte()
            rgba[o++] = (data[sIdx + 1].coerceIn(0f, 1f) * 255f + 0.5f).toInt().toByte()
            rgba[o++] = (data[sIdx + 2].coerceIn(0f, 1f) * 255f + 0.5f).toInt().toByte()
            rgba[o++] = 0xFF.toByte()
            i++
        }
        val buf = ByteBuffer.allocateDirect(rgba.size).order(ByteOrder.nativeOrder()).apply {
            put(rgba)
            rewind()
        }
        val arr = IntArray(1)
        GLES30.glGenTextures(1, arr, 0)
        val texId = arr[0]
        GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, texId)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_R, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexImage3D(
            GLES30.GL_TEXTURE_3D, 0, GLES30.GL_RGBA8, sz, sz, sz, 0,
            GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, buf
        )
        return texId
    }

    private fun createQuadBuffer(): FloatBuffer {
        // Flip V because GL readPixels starts bottom-left matching bitmap row-0 top when reading FBO with (0,0)-(1,1) -> use standard UV (0,0 top-left in bitmap upload)
        val coords = floatArrayOf(
            -1f, -1f, 0f, 0f,
             1f, -1f, 1f, 0f,
            -1f,  1f, 0f, 1f,
             1f,  1f, 1f, 1f
        )
        return ByteBuffer.allocateDirect(coords.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
            put(coords)
            rewind()
        }
    }

    private fun buildProgram(vertSrc: String, fragSrc: String): Int {
        val vs = compileShader(GLES30.GL_VERTEX_SHADER, vertSrc)
        if (vs == 0) return 0
        val fs = compileShader(GLES30.GL_FRAGMENT_SHADER, fragSrc)
        if (fs == 0) {
            GLES30.glDeleteShader(vs)
            return 0
        }
        val prog = GLES30.glCreateProgram()
        GLES30.glAttachShader(prog, vs)
        GLES30.glAttachShader(prog, fs)
        GLES30.glLinkProgram(prog)
        GLES30.glDeleteShader(vs)
        GLES30.glDeleteShader(fs)
        val status = IntArray(1)
        GLES30.glGetProgramiv(prog, GLES30.GL_LINK_STATUS, status, 0)
        if (status[0] == 0) {
            GLES30.glDeleteProgram(prog)
            return 0
        }
        return prog
    }

    private fun compileShader(type: Int, src: String): Int {
        val shader = GLES30.glCreateShader(type)
        GLES30.glShaderSource(shader, src)
        GLES30.glCompileShader(shader)
        val status = IntArray(1)
        GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, status, 0)
        if (status[0] == 0) {
            GLES30.glDeleteShader(shader)
            return 0
        }
        return shader
    }
}
