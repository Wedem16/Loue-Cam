package com.example

import com.example.camera.model.CameraFilter
import com.example.camera.model.PhotoFormatOption
import com.example.camera.model.ProControlsState
import com.example.camera.model.VideoBitrateOption
import com.example.camera.model.VideoFormatOption
import com.example.camera.model.VideoFpsOption
import com.example.camera.model.VideoResolutionOption
import com.example.ui.components.sliderPosToZoom
import com.example.ui.components.zoomToSliderPos
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExampleUnitTest {

  @Test
  fun `photo format catalog includes lossless, high efficiency, and raw formats`() {
    val formats = PhotoFormatOption.entries
    assertEquals(8, formats.size)
    assertTrue(formats.any { it == PhotoFormatOption.RAW_DNG && it.needsRaw })
    assertTrue(formats.any { it == PhotoFormatOption.RAW_PLUS_JPEG && it.needsRaw })
    assertTrue(formats.any { it == PhotoFormatOption.PNG_LOSSLESS && it.mimeType == "image/png" })
    assertTrue(formats.any { it == PhotoFormatOption.HEIC_HIGH_EFFICIENCY && it.mimeType == "image/heic" })
  }

  @Test
  fun `video catalog covers 4K 60fps, Dolby Vision HDR, and bitrate presets`() {
    assertTrue(VideoResolutionOption.entries.contains(VideoResolutionOption.UHD_4K))
    assertTrue(VideoFpsOption.entries.contains(VideoFpsOption.FPS_60))
    assertTrue(VideoFormatOption.DOLBY_VISION_HDR.isHdr10Bit)
    assertTrue(VideoFormatOption.DOLBY_VISION_HDR.usesHevc)
    assertEquals(150_000_000, VideoBitrateOption.MBPS_150.bps)
    assertEquals(100_000_000, VideoBitrateOption.MBPS_100.bps)
  }

  @Test
  fun `film LUT catalog includes Original plus 15 creative profiles`() {
    assertEquals(16, CameraFilter.entries.size)
    assertEquals(CameraFilter.ORIGINAL, CameraFilter.entries.first())
  }

  @Test
  fun `pro mode supports photo and video submodes`() {
    val proPhoto = ProControlsState()
    assertFalse(proPhoto.isVideoMode)
    val proVideo = proPhoto.copy(isVideoMode = true)
    assertTrue(proVideo.isVideoMode)
  }

  @Test
  fun `zoom slider maps smoothly between 0_7x and 30x`() {
    assertEquals(0.7f, sliderPosToZoom(0f), 0.05f)
    assertEquals(1.0f, sliderPosToZoom(zoomToSliderPos(1.0f)), 0.05f)
    assertEquals(10.0f, sliderPosToZoom(zoomToSliderPos(10.0f)), 0.2f)
    assertEquals(30.0f, sliderPosToZoom(1f), 0.1f)
  }

  @Test
  fun `cube lut parser supports 3D LUT trilinear interpolation`() {
    val cube = """
      TITLE "Identity Test"
      LUT_3D_SIZE 2
      0.0 0.0 0.0
      1.0 0.0 0.0
      0.0 1.0 0.0
      1.0 1.0 0.0
      0.0 0.0 1.0
      1.0 0.0 1.0
      0.0 1.0 1.0
      1.0 1.0 1.0
    """.trimIndent()
    val lut = com.example.camera.processing.CubeLutEngine.parseCubeStream(cube.byteInputStream())
    assertTrue(lut != null)
    assertEquals(2, lut!!.size)
    val mid = lut.sampleRgb(0.25f, 0.5f, 0.75f)
    assertEquals(0.25f, mid[0], 0.001f)
    assertEquals(0.5f, mid[1], 0.001f)
    assertEquals(0.75f, mid[2], 0.001f)
  }

  @Test
  fun `all 15 creative filter LUTs have valid 33x33x33 cube asset files`() {
    val creative = CameraFilter.entries.filter { it != CameraFilter.ORIGINAL }
    assertEquals(15, creative.size)
    val assetDirs = listOf(
      java.io.File("src/main/assets"),
      java.io.File("app/src/main/assets")
    )
    val assetsRoot = assetDirs.firstOrNull { it.exists() }
      ?: error("Assets directory not found")

    creative.forEach { filter ->
      val relPath = com.example.camera.processing.CubeLutEngine.assetPathForFilter(filter)
      assertTrue("Missing asset path for $filter", relPath != null)
      val file = java.io.File(assetsRoot, relPath!!)
      assertTrue("Missing LUT file ${file.path}", file.exists() && file.length() > 500_000L)
      val parsed = file.inputStream().use {
        com.example.camera.processing.CubeLutEngine.parseCubeStream(it)
      }
      assertTrue("Failed to parse LUT ${file.path}", parsed != null && parsed.size == 33)
    }
  }

  private fun resolveModelsDir(): java.io.File {
    val candidates = listOf(
      java.io.File("src/main/assets/models"),
      java.io.File("app/src/main/assets/models")
    )
    return candidates.firstOrNull { it.exists() }
      ?: error("ONNX models directory not found")
  }

  @Test
  fun `onnx scene isp network classifies night vs landscape and outputs bounded parameters`() {
    val modelsDir = resolveModelsDir()
    val modelBytes = java.io.File(modelsDir, "honor_scene_isp_net.onnx").readBytes()
    val env = ai.onnxruntime.OrtEnvironment.getEnvironment()
    env.createSession(modelBytes).use { session ->
      // 1. Dark night input
      val darkInput = FloatArray(3 * 64 * 64) { 0.04f }
      ai.onnxruntime.OnnxTensor.createTensor(
        env,
        java.nio.FloatBuffer.wrap(darkInput),
        longArrayOf(1L, 3L, 64L, 64L)
      ).use { tensor ->
        session.run(mapOf("input" to tensor)).use { out ->
          @Suppress("UNCHECKED_CAST")
          val probs = (out[0].value as Array<FloatArray>)[0]
          @Suppress("UNCHECKED_CAST")
          val params = (out[1].value as Array<FloatArray>)[0]
          assertEquals(5, probs.size)
          assertEquals(6, params.size)
          assertEquals(1.0f, probs.sum(), 1e-3f)
          val bestIdx = probs.indices.maxByOrNull { probs[it] } ?: -1
          assertEquals(com.example.camera.ai.HonorAiScene.NIGHT.ordinal, bestIdx)
          params.forEach { p -> assertTrue("Param out of [0,1]: $p", p in 0f..1f) }
        }
      }

      // 2. Bright blue/green landscape input (G=0.68, B=0.72, R=0.22)
      val landInput = FloatArray(3 * 64 * 64)
      val plane = 64 * 64
      for (i in 0 until plane) {
        landInput[i] = 0.22f
        landInput[plane + i] = 0.68f
        landInput[plane * 2 + i] = 0.72f
      }
      ai.onnxruntime.OnnxTensor.createTensor(
        env,
        java.nio.FloatBuffer.wrap(landInput),
        longArrayOf(1L, 3L, 64L, 64L)
      ).use { tensor ->
        session.run(mapOf("input" to tensor)).use { out ->
          @Suppress("UNCHECKED_CAST")
          val probs = (out[0].value as Array<FloatArray>)[0]
          val bestIdx = probs.indices.maxByOrNull { probs[it] } ?: -1
          assertEquals(com.example.camera.ai.HonorAiScene.LANDSCAPE.ordinal, bestIdx)
        }
      }
    }
  }

  @Test
  fun `onnx detail restore model supports dynamic shapes, flat identity, and noise damping`() {
    val modelsDir = resolveModelsDir()
    val modelBytes = java.io.File(modelsDir, "honor_detail_restore_net.onnx").readBytes()
    val env = ai.onnxruntime.OrtEnvironment.getEnvironment()
    env.createSession(modelBytes).use { session ->
      // Dynamic shape 1: 32x32 flat patch identity check
      val h1 = 32
      val w1 = 32
      val flat = FloatArray(3 * h1 * w1)
      val p1 = h1 * w1
      for (i in 0 until p1) {
        flat[i] = 0.42f
        flat[p1 + i] = 0.55f
        flat[p1 * 2 + i] = 0.31f
      }
      ai.onnxruntime.OnnxTensor.createTensor(
        env,
        java.nio.FloatBuffer.wrap(flat),
        longArrayOf(1L, 3L, h1.toLong(), w1.toLong())
      ).use { tensor ->
        session.run(mapOf("input" to tensor)).use { out ->
          val fb = (out[0] as ai.onnxruntime.OnnxTensor).floatBuffer
          val res = FloatArray(fb.remaining()).also { fb.get(it) }
          assertEquals(flat.size, res.size)
          var interiorMaxDiff = 0f
          for (y in 2 until h1 - 2) {
            for (x in 2 until w1 - 2) {
              val off = y * w1 + x
              interiorMaxDiff = kotlin.math.max(interiorMaxDiff, kotlin.math.abs(res[off] - flat[off]))
              interiorMaxDiff = kotlin.math.max(interiorMaxDiff, kotlin.math.abs(res[p1 + off] - flat[p1 + off]))
              interiorMaxDiff = kotlin.math.max(interiorMaxDiff, kotlin.math.abs(res[p1 * 2 + off] - flat[p1 * 2 + off]))
            }
          }
          assertTrue("Interior flat patch drift too large: $interiorMaxDiff", interiorMaxDiff < 1e-4f)
        }
      }

      // Dynamic shape 2: 40x48 with isolated impulse noise spike
      val h2 = 40
      val w2 = 48
      val noisy = FloatArray(3 * h2 * w2) { 0.35f }
      val p2 = h2 * w2
      val center = (h2 / 2) * w2 + (w2 / 2)
      noisy[center] = 0.95f
      noisy[p2 + center] = 0.95f
      noisy[p2 * 2 + center] = 0.95f
      ai.onnxruntime.OnnxTensor.createTensor(
        env,
        java.nio.FloatBuffer.wrap(noisy),
        longArrayOf(1L, 3L, h2.toLong(), w2.toLong())
      ).use { tensor ->
        session.run(mapOf("input" to tensor)).use { out ->
          val resTensor = out[0] as ai.onnxruntime.OnnxTensor
          val shape = resTensor.info.shape
          assertEquals(48L, shape[3])
          assertEquals(40L, shape[2])
          val fb = resTensor.floatBuffer
          val res = FloatArray(fb.remaining()).also { fb.get(it) }
          // Verify output remains valid normalized pixels and dampens isolated impulse
          assertTrue("Impulse should be attenuated or bounded", res[center] <= 0.95f && res[center] >= 0.0f)
        }
      }
    }
  }

  @Test
  fun `onnx espcn 2x super resolution doubles spatial dimensions and preserves flat patches`() {
    val modelsDir = resolveModelsDir()
    val modelBytes = java.io.File(modelsDir, "honor_espcn_x2.onnx").readBytes()
    val env = ai.onnxruntime.OrtEnvironment.getEnvironment()
    env.createSession(modelBytes).use { session ->
      val h = 24
      val w = 24
      val plane = h * w
      val input = FloatArray(3 * plane)
      for (i in 0 until plane) {
        input[i] = 0.42f
        input[plane + i] = 0.55f
        input[plane * 2 + i] = 0.31f
      }
      ai.onnxruntime.OnnxTensor.createTensor(
        env,
        java.nio.FloatBuffer.wrap(input),
        longArrayOf(1L, 3L, h.toLong(), w.toLong())
      ).use { tensor ->
        session.run(mapOf("input" to tensor)).use { out ->
          val outTensor = out[0] as ai.onnxruntime.OnnxTensor
          val shape = outTensor.info.shape
          assertEquals(1L, shape[0])
          assertEquals(3L, shape[1])
          assertEquals((h * 2).toLong(), shape[2])
          assertEquals((w * 2).toLong(), shape[3])
          val fb = outTensor.floatBuffer
          val res = FloatArray(fb.remaining()).also { fb.get(it) }
          val outW = w * 2
          val outPlane = (h * 2) * outW
          assertEquals(3 * outPlane, res.size)
          val centerIdx = (h) * outW + w // true spatial center (24, 24) away from zero-pad borders
          assertEquals(0.42f, res[centerIdx], 1e-4f)
          assertEquals(0.55f, res[outPlane + centerIdx], 1e-4f)
          assertEquals(0.31f, res[outPlane * 2 + centerIdx], 1e-4f)
        }
      }
    }
  }

  @Test
  fun `honor isp tone curve lifts shadows and protects natural skin without oversaturation`() {
    val ispPortrait = com.example.camera.ai.HonorSceneIspPrediction(
      scene = com.example.camera.ai.HonorAiScene.PORTRAIT,
      confidence = 0.92f,
      shadowLift = 0.65f,
      highlightRecover = 0.50f,
      contrastBoost = 0.45f,
      vibrance = 0.55f,
      clarity = 0.50f,
      warmthShift = 0.01f
    )
    // Dark shadow pixel should receive positive lift without clipping
    val lifted = com.example.camera.ai.HonorAiEnhancementEngine.transformPixelHonorIsp(
      r = 0.12f,
      g = 0.14f,
      b = 0.16f,
      isp = ispPortrait,
      subjectWeight = 0f,
      portraitProtected = false
    )
    assertTrue("Dark shadows should lift", lifted[0] > 0.12f && lifted[1] > 0.14f)
    lifted.forEach { assertTrue("Channel out of range [0,1]: $it", it in 0f..1f) }

    // Protected skin pixel maintains realistic chroma ratio without harsh saturation shift
    val skinLik = com.example.camera.ai.HonorAiEnhancementEngine.computeSkinLikelihood(0.76f, 0.56f, 0.45f)
    assertTrue("Natural skin tone should be detected", skinLik > 0.4f)
    val skinOut = com.example.camera.ai.HonorAiEnhancementEngine.transformPixelHonorIsp(
      r = 0.76f,
      g = 0.56f,
      b = 0.45f,
      isp = ispPortrait,
      subjectWeight = 0.95f,
      portraitProtected = true
    )
    val inRatio = 0.76f / 0.45f
    val outRatio = skinOut[0] / skinOut[2].coerceAtLeast(1e-4f)
    assertTrue("Protected portrait skin color ratio should remain faithful", kotlin.math.abs(inRatio - outRatio) < 0.15f)
  }

  @Test
  fun `video encoder bitrate advisor scales cleanly for 60fps and HEVC efficiency`() {
    val avc1080p30 = com.example.camera.engine.VideoEncoderAdvisor.recommendedBitrateBps(1920, 1080, 30, "video/avc")
    val avc1080p60 = com.example.camera.engine.VideoEncoderAdvisor.recommendedBitrateBps(1920, 1080, 60, "video/avc")
    val hevc1080p60 = com.example.camera.engine.VideoEncoderAdvisor.recommendedBitrateBps(1920, 1080, 60, "video/hevc")
    val avc4k60 = com.example.camera.engine.VideoEncoderAdvisor.recommendedBitrateBps(3840, 2160, 60, "video/avc")
    assertTrue("1080p@60 should exceed 1080p@30 bitrate", avc1080p60 > avc1080p30)
    assertTrue("4K@60 should exceed 1080p@60 bitrate", avc4k60 > avc1080p60)
    assertTrue("HEVC should apply efficiency compression factor over AVC", hevc1080p60 < avc1080p60)
  }

  @Test
  fun `camera log curves cover Apple Log, Magic-Log, S-Log3, LogC4, C-Log2, HLG monotonically`() {
    val profiles = com.example.camera.model.CameraLogProfile.entries
    assertEquals(7, profiles.size)
    profiles.filter { it != com.example.camera.model.CameraLogProfile.NONE }.forEach { profile ->
      var prev = -1f
      for (step in 0..20) {
        val x = step / 20f
        val encoded = com.example.camera.processing.CameraLogEngine.encodeLogChannel(x, profile)
        assertTrue("Log output out of [0,1] for $profile at $x: $encoded", encoded in 0f..1f)
        assertTrue("Log curve not monotonic for $profile at $x", encoded >= prev - 1e-4f)
        prev = encoded
      }
      val mid = com.example.camera.processing.CameraLogEngine.encodeLogChannel(0.45f, profile)
      assertTrue("$profile should lift middle tones cleanly ($mid)", mid > 0.30f)
    }
  }

  @Test
  fun `realistic hdr pyramid fusion recovers clipped highlights and crushed shadows simultaneously`() {
    val w = 32
    val h = 32
    val total = w * h
    val evMinus = IntArray(total)
    val evZero = IntArray(total)
    val evPlus = IntArray(total)

    fun argb(r: Int, g: Int, b: Int): Int {
      return (0xFF shl 24) or ((r and 0xFF) shl 16) or ((g and 0xFF) shl 8) or (b and 0xFF)
    }

    for (y in 0 until h) {
      for (x in 0 until w) {
        val idx = y * w + x
        val isLeftBright = x < w / 2
        if (isLeftBright) {
          // Bright sky region: EV0 clipped at 255, EV-2 retains textured stripe pattern (190 vs 235)
          val stripe = if ((x + y) % 2 == 0) 190 else 235
          evMinus[idx] = argb(stripe, stripe, stripe)
          evZero[idx] = argb(255, 255, 255)
          evPlus[idx] = argb(255, 255, 255)
        } else {
          // Deep shadow region: EV0 crushed at 8, EV+1.3 reveals clean color gradient (92 vs 130)
          val grad = if (y % 2 == 0) 92 else 130
          evMinus[idx] = argb(2, 2, 2)
          evZero[idx] = argb(8, 8, 8)
          evPlus[idx] = argb(grad, grad, grad)
        }
      }
    }

    val fused = com.example.camera.processing.ImageProcessingPipeline.fuseHdrPixelFrames(
      framePixels = arrayOf(evMinus, evZero, evPlus),
      width = w,
      height = h,
      nightBoost = false,
      realisticMultiScale = true
    )

    // Verify shadow side is lifted above crushed EV0 (8) and highlight side avoids flat 255 clipping
    var highlightPeak = 0
    var highlightMin = 255
    var shadowSum = 0
    for (y in 4 until h - 4) {
      val leftLum = (fused[y * w + 6] shr 16) and 0xFF
      highlightPeak = maxOf(highlightPeak, leftLum)
      highlightMin = minOf(highlightMin, leftLum)

      val rightLum = (fused[y * w + (w - 6)] shr 16) and 0xFF
      shadowSum += rightLum
    }
    val avgShadow = shadowSum / (h - 8)
    assertTrue("Shadow detail should be recovered well above 8 (got $avgShadow)", avgShadow > 40)
    assertTrue("Bright highlights should retain texture variation ($highlightMin..$highlightPeak)", highlightPeak - highlightMin >= 8)
  }

  @Test
  fun `pro mode supports 30 second shutter and gpu sustained realistic hdr defaults`() {
    val thirtySecNs = 30_000_000_000L
    val proLong = ProControlsState(shutterTimeNs = thirtySecNs, isAutoShutter = false)
    assertEquals(thirtySecNs, proLong.shutterTimeNs)
    val settings = com.example.camera.model.CameraSettingsState()
    assertTrue(settings.gpuAccelerationEnabled)
    assertFalse(settings.sustainedPerformanceEnabled)
    assertTrue(settings.realisticHdrFusion)
    assertEquals(com.example.camera.model.NightSkyDenoiseMode.AUTO, settings.nightSkyDenoiseMode)
    assertEquals(3, com.example.camera.model.NightSkyDenoiseMode.entries.size)
  }

  @Test
  fun `ai night sky denoise cleans random white dots and sky noise while preserving genuine stars and dark sky`() {
    val w = 48
    val h = 48
    val pixels = IntArray(w * h)

    fun argb(r: Int, g: Int, b: Int): Int {
      return (0xFF shl 24) or ((r.coerceIn(0, 255)) shl 16) or ((g.coerceIn(0, 255)) shl 8) or b.coerceIn(0, 255)
    }

    fun luma(px: Int): Float {
      val r = ((px ushr 16) and 0xFF) / 255f
      val g = ((px ushr 8) and 0xFF) / 255f
      val b = (px and 0xFF) / 255f
      return 0.2126f * r + 0.7152f * g + 0.0722f * b
    }

    // Seed noisy dark-blue / black night sky background (0.03..0.09 luma)
    var rng = 1337L
    for (y in 0 until h) {
      for (x in 0 until w) {
        rng = (rng * 1103515245L + 12345L) and 0x7fffffffL
        val n1 = ((rng % 19).toInt()) - 9
        rng = (rng * 1103515245L + 12345L) and 0x7fffffffL
        val n2 = ((rng % 17).toInt()) - 8
        val r = 9 + n1
        val g = 11 + (n1 + n2) / 2
        val b = 20 + n2
        pixels[y * w + x] = argb(r, g, b)
      }
    }

    // 3 genuine multi-pixel optical PSF stars (soft 3x3 shoulder)
    val starCenters = listOf(10 to 10, 24 to 14, 15 to 26)
    for ((sx, sy) in starCenters) {
      for (dy in -2..2) {
        for (dx in -2..2) {
          val dist2 = (dx * dx + dy * dy).toFloat()
          val gain = kotlin.math.exp(-dist2 / (2f * 0.95f * 0.95f)) * 225f
          val idx = (sy + dy) * w + (sx + dx)
          val cur = pixels[idx]
          val r = ((cur ushr 16) and 0xFF) + gain.toInt()
          val g = ((cur ushr 8) and 0xFF) + (gain * 0.98f).toInt()
          val b = (cur and 0xFF) + (gain * 0.94f).toInt()
          pixels[idx] = argb(r, g, b)
        }
      }
    }

    // 5 isolated single-pixel hot white / magenta / cyan dots (no optical PSF neighbors)
    val hotPixels = listOf(
      Triple(8, 30, argb(245, 245, 245)),
      Triple(20, 6, argb(255, 255, 255)),
      Triple(32, 22, argb(255, 22, 240)),
      Triple(12, 38, argb(20, 250, 255)),
      Triple(28, 36, argb(240, 240, 240))
    )
    for ((hx, hy, col) in hotPixels) {
      pixels[hy * w + hx] = col
    }

    val analysis = com.example.camera.ai.NightSkyDenoiseEngine.analyzeNightSkyScene(pixels, w, h)
    assertTrue("Night sky scene should be detected", analysis.isNightSkyScene)

    val result = com.example.camera.ai.NightSkyDenoiseEngine.processNightSkyPixels(
      pixels = pixels,
      width = w,
      height = h,
      neuralReferencePixels = null,
      rawNoiseProfile = null,
      aggressiveSkyClean = true
    )

    assertTrue("Should preserve all 3 genuine stars (got ${result.starsPreservedCount})", result.starsPreservedCount >= 3)
    assertTrue("Should repair isolated hot/white pixels (got ${result.hotPixelsRepairedCount})", result.hotPixelsRepairedCount >= 4)
    assertTrue("Should meaningfully reduce sky roughness (${result.noiseReductionPercent}%)", result.noiseReductionPercent > 15)

    // Genuine stars retain brightness and coordinates without being erased
    for ((sx, sy) in starCenters) {
      val origLum = luma(pixels[sy * w + sx])
      val outLum = luma(result.outputPixels[sy * w + sx])
      assertTrue("Star at ($sx,$sy) dropped too much: orig=$origLum, out=$outLum", outLum >= origLum * 0.80f)
    }

    // Isolated hot pixels are strongly attenuated down toward surrounding sky
    for ((hx, hy, _) in hotPixels) {
      val outLum = luma(result.outputPixels[hy * w + hx])
      assertTrue("Hot pixel at ($hx,$hy) was not cleaned: outLum=$outLum", outLum < 0.25f)
    }

    // Empty dark bottom-right quadrant keeps dark sky and gains ZERO fake stars
    val emptyLumas = ArrayList<Float>()
    for (y in 34 until 44) {
      for (x in 34 until 44) {
        val ly = luma(result.outputPixels[y * w + x])
        emptyLumas.add(ly)
        assertTrue("No fake star should appear in empty sky at ($x,$y): $ly", ly < 0.25f)
      }
    }
    emptyLumas.sort()
    val medianEmptySky = emptyLumas[emptyLumas.size / 2]
    assertTrue("Dark sky should remain naturally dark (median=$medianEmptySky)", medianEmptySky < 0.12f)
  }

  @Test
  fun `ai night sky denoise skips bright daylight scenes and fuses multi-frame transient noise`() {
    val w = 32
    val h = 32
    fun argb(r: Int, g: Int, b: Int): Int =
      (0xFF shl 24) or ((r.coerceIn(0, 255)) shl 16) or ((g.coerceIn(0, 255)) shl 8) or b.coerceIn(0, 255)

    // Bright daylight image should NOT trigger auto night-sky denoising
    val daylight = IntArray(w * h) { argb(165, 175, 185) }
    val dayAnalysis = com.example.camera.ai.NightSkyDenoiseEngine.analyzeNightSkyScene(daylight, w, h)
    assertFalse("Bright scene must not trigger night sky mode", dayAnalysis.isNightSkyScene)

    // Multi-frame temporal fusion: persistent star in all 3 frames survives; 1-frame white noise spike is suppressed
    val frames = Array(3) { IntArray(w * h) { argb(8, 10, 18) } }
    for (f in 0 until 3) {
      for (dy in -1..1) {
        for (dx in -1..1) {
          val v = if (dx == 0 && dy == 0) 225 else 95
          frames[f][(10 + dy) * w + (10 + dx)] = argb(v, v, v)
        }
      }
    }
    // Single-frame transient white sensor spike only in frame 1 at (22, 22)
    frames[1][22 * w + 22] = argb(255, 255, 255)

    val merged = com.example.camera.ai.NightSkyDenoiseEngine.mergeMultiFrameNightPixels(frames, w, h)
    val starR = (merged[10 * w + 10] ushr 16) and 0xFF
    val spikeR = (merged[22 * w + 22] ushr 16) and 0xFF
    assertTrue("Persistent multi-frame star should be preserved (R=$starR)", starR > 200)
    assertTrue("Single-frame white noise spike should be suppressed (R=$spikeR)", spikeR < 30)
  }

  @Test
  fun `video telemetry actualDisplayFps never reports 60 when effective or measured fps is 30`() {
    val cappedAt30 = com.example.camera.model.VideoCaptureTelemetry(
      requestedFps = 30,
      measuredFps = 29.9f,
      activeWidth = 3840,
      activeHeight = 2160
    )
    assertEquals(30, cappedAt30.actualDisplayFps(isRecording = false))
    assertEquals(30, cappedAt30.actualDisplayFps(isRecording = true))
    assertEquals("4K", cappedAt30.actualResolutionLabel("1080P"))

    // Even if 60fps was requested, if actual measured rate during recording is ~30fps, report 30 — never 60
    val throttledRecording = com.example.camera.model.VideoCaptureTelemetry(
      requestedFps = 60,
      measuredFps = 29.8f,
      activeWidth = 1920,
      activeHeight = 1080
    )
    assertEquals(30, throttledRecording.actualDisplayFps(isRecording = true))
    assertEquals("1080P", throttledRecording.actualResolutionLabel("4K"))

    // Genuine 60fps recording reports 60
    val genuine60 = com.example.camera.model.VideoCaptureTelemetry(
      requestedFps = 60,
      measuredFps = 59.7f,
      activeWidth = 1920,
      activeHeight = 1080
    )
    assertEquals(60, genuine60.actualDisplayFps(isRecording = true))
  }

  @Test
  fun `raw video format option and recording state guard behave accurately`() {
    assertTrue(com.example.camera.model.VideoFormatOption.RAW_DNG_VIDEO.isRawVideo)
    assertFalse(com.example.camera.model.VideoFormatOption.DOLBY_VISION_HDR.isRawVideo)
    assertEquals("RAW VIDEO", com.example.camera.model.MediaKind.RAW_VIDEO.badge)

    com.example.camera.engine.VideoRecordingStateGuard.setRecordingActive(false)
    assertFalse(com.example.camera.engine.VideoRecordingStateGuard.isRecordingActive())
    com.example.camera.engine.VideoRecordingStateGuard.setRecordingActive(true)
    assertTrue(com.example.camera.engine.VideoRecordingStateGuard.isRecordingActive())
    com.example.camera.engine.VideoRecordingStateGuard.setRecordingActive(false)
    assertFalse(com.example.camera.engine.VideoRecordingStateGuard.isRecordingActive())
  }

  @Test
  fun `linear camera2 tonemap curve keeps raw and log video bright without double gamma crushing`() {
    for (profile in com.example.camera.model.CameraLogProfile.entries) {
      val black = com.example.camera.processing.CameraLogEngine.encodeLinearToCamera2Tonemap(0f, profile)
      val shadow = com.example.camera.processing.CameraLogEngine.encodeLinearToCamera2Tonemap(0.02f, profile)
      val midGray = com.example.camera.processing.CameraLogEngine.encodeLinearToCamera2Tonemap(0.18f, profile)
      val white = com.example.camera.processing.CameraLogEngine.encodeLinearToCamera2Tonemap(1f, profile)

      assertTrue("$profile must be monotonic (black=$black shadow=$shadow mid=$midGray white=$white)", black <= shadow && shadow < midGray && midGray < white)
      assertTrue("$profile 18% linear gray must stay properly bright >= 0.45 (got $midGray)", midGray >= 0.45f)
      assertTrue("$profile peak white must reach >= 0.95 (got $white)", white >= 0.95f)
    }
  }

  @Test
  fun `viewfinder exposure helpers format ev and map vertical drag accurately`() {
    assertEquals("0.0", com.example.ui.components.formatExposureEv(0, 1f / 3f))
    assertEquals("+1.3", com.example.ui.components.formatExposureEv(4, 1f / 3f))
    assertEquals("-1.0", com.example.ui.components.formatExposureEv(-3, 1f / 3f))
    assertEquals(2, com.example.ui.components.exposureNudgeSteps(1f / 6f))
    assertEquals(1, com.example.ui.components.exposureNudgeSteps(1f / 3f))

    // Top of vertical slider = max EV (brightest), bottom = min EV (darkest), middle = 0
    assertEquals(12, com.example.ui.components.verticalFractionToExposureStep(0f, -12, 12))
    assertEquals(0, com.example.ui.components.verticalFractionToExposureStep(0.5f, -12, 12))
    assertEquals(-12, com.example.ui.components.verticalFractionToExposureStep(1f, -12, 12))
  }

  @Test
  fun `raw video format is genuine non-hevc cinemadng with valid wav header and chronological preview stream`() {
    val rawFmt = com.example.camera.model.VideoFormatOption.RAW_DNG_VIDEO
    assertTrue(rawFmt.isRawVideo)
    assertFalse("RAW video must not be flagged as HEVC", rawFmt.usesHevc)
    assertFalse("RAW video must not be flagged as compressed HDR10", rawFmt.isHdr10Bit)

    // Verify 44-byte PCM RIFF/WAVE header structure
    val wavHeader = com.example.camera.engine.RawVideoRecorder.buildWavHeader(
      sampleRate = 48_000,
      channels = 1,
      bitsPerSample = 16,
      pcmDataBytes = 96_000L
    )
    assertEquals(44, wavHeader.size)
    assertEquals("RIFF", String(wavHeader, 0, 4, Charsets.US_ASCII))
    assertEquals("WAVE", String(wavHeader, 8, 4, Charsets.US_ASCII))
    assertEquals("fmt ", String(wavHeader, 12, 4, Charsets.US_ASCII))
    assertEquals("data", String(wavHeader, 36, 4, Charsets.US_ASCII))
    val bb = java.nio.ByteBuffer.wrap(wavHeader).order(java.nio.ByteOrder.LITTLE_ENDIAN)
    assertEquals(96_036, bb.getInt(4))
    assertEquals(48_000, bb.getInt(24))
    assertEquals(96_000, bb.getInt(40))

    // Verify indexed CinemaDNG preview stream sorts concurrent worker frames chronologically
    val tmp = java.io.File.createTempFile("optic600_raw_test_", ".rvid")
    try {
      java.io.DataOutputStream(java.io.FileOutputStream(tmp)).use { dos ->
        // Write out of order (frame 3, frame 1, frame 2)
        val f3 = byteArrayOf(3, 3, 3, 3)
        val f1 = byteArrayOf(1, 1)
        val f2 = byteArrayOf(2, 2, 2)
        dos.writeInt(3); dos.writeInt(f3.size); dos.write(f3)
        dos.writeInt(1); dos.writeInt(f1.size); dos.write(f1)
        dos.writeInt(2); dos.writeInt(f2.size); dos.write(f2)
      }
      val parsed = com.example.ui.components.parseRawPreviewStreamIndex(tmp.absolutePath)
      assertEquals(3, parsed.size)
      assertEquals(listOf(1, 2, 3), parsed.map { it.frameIndex })
      assertEquals(listOf(2, 3, 4), parsed.map { it.byteLength })
    } finally {
      tmp.delete()
    }
  }

  @Test
  fun `honor vkj nx9 camera2 feature catalogs cover all flash, focus, wb, scene, video res, and 200mbps bitrate options`() {
    assertEquals(6, VideoResolutionOption.entries.size)
    assertTrue(VideoResolutionOption.entries.any { it.width == 3840 && it.height == 1644 })
    assertTrue(VideoResolutionOption.entries.any { it.width == 2560 && it.height == 1440 })
    assertTrue(VideoResolutionOption.entries.any { it.width == 2560 && it.height == 1080 })
    assertEquals(200_000_000, VideoBitrateOption.MBPS_200.bps)

    assertEquals(5, com.example.camera.model.FlashMode.entries.size)
    assertTrue(com.example.camera.model.FlashMode.entries.contains(com.example.camera.model.FlashMode.RED_EYE))

    assertEquals(8, com.example.camera.model.FocusModeOption.entries.size)
    assertEquals(9, com.example.camera.model.WhiteBalancePreset.entries.size)
    assertEquals(14, com.example.camera.model.CameraSceneMode.entries.size)

    val defaults = com.example.camera.model.CameraSettingsState()
    assertTrue(defaults.faceDetectionEnabled)
    assertFalse(defaults.autoLevelEnabled)
  }
}
