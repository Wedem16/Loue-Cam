package com.example

import android.content.Context
import android.media.MediaCodecInfo
import android.media.MediaFormat
import androidx.test.core.app.ApplicationProvider
import com.example.camera.engine.HardwareVideoRecorder
import com.example.camera.engine.VerifiedProfileLevel
import com.example.camera.engine.VideoEncoderAdvisor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExampleRobolectricTest {

  @Test
  fun `read string from context`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val appName = context.getString(R.string.app_name)
    assertEquals("Optic 600", appName)
  }

  @Test
  fun `alignDimensionsForCodec enforces codec alignment and clamps within supported bounds`() {
    val aligned = VideoEncoderAdvisor.alignDimensionsForCodec(
      width = 1923,
      height = 1085,
      widthAlignment = 16,
      heightAlignment = 16,
      minWidth = 176,
      maxWidth = 3840,
      minHeight = 144,
      maxHeight = 2160
    )
    assertEquals(0, aligned.width % 16)
    assertEquals(0, aligned.height % 16)
    assertEquals(1920, aligned.width)
    assertEquals(1072, aligned.height)
  }

  @Test
  fun `video MediaFormat plan pairs profile and level when verified and strips optional keys on baseline fallback`() {
    val verifiedPlan = HardwareVideoRecorder.Companion.VideoCodecConfigurePlan(
      mimeType = MediaFormat.MIMETYPE_VIDEO_HEVC,
      preferredCodecName = "c2.qti.hevc.encoder",
      width = 1920,
      height = 1080,
      targetFps = 60,
      bitrateBps = 28_000_000,
      verifiedProfileLevel = VerifiedProfileLevel(
        profile = MediaCodecInfo.CodecProfileLevel.HEVCProfileMain,
        level = MediaCodecInfo.CodecProfileLevel.HEVCMainTierLevel51
      ),
      includeOperatingRate = true,
      includeLowLatency = true,
      includeVbrMode = true,
      includeTenBitColorMetadata = false
    )
    val verifiedFormat = HardwareVideoRecorder.buildMediaFormatForPlan(verifiedPlan)
    assertEquals(MediaCodecInfo.CodecProfileLevel.HEVCProfileMain, verifiedFormat.getInteger(MediaFormat.KEY_PROFILE))
    assertEquals(MediaCodecInfo.CodecProfileLevel.HEVCMainTierLevel51, verifiedFormat.getInteger(MediaFormat.KEY_LEVEL))
    assertEquals(1, verifiedFormat.getInteger(MediaFormat.KEY_LOW_LATENCY))
    assertEquals(60, verifiedFormat.getInteger(MediaFormat.KEY_OPERATING_RATE))

    val baselineFallbackPlan = verifiedPlan.copy(
      mimeType = MediaFormat.MIMETYPE_VIDEO_AVC,
      verifiedProfileLevel = null,
      includeOperatingRate = false,
      includeLowLatency = false,
      includeVbrMode = false,
      includeTenBitColorMetadata = false
    )
    val baselineFormat = HardwareVideoRecorder.buildMediaFormatForPlan(baselineFallbackPlan)
    assertFalse(baselineFormat.containsKey(MediaFormat.KEY_PROFILE))
    assertFalse(baselineFormat.containsKey(MediaFormat.KEY_LEVEL))
    assertFalse(baselineFormat.containsKey(MediaFormat.KEY_LOW_LATENCY))
    assertFalse(baselineFormat.containsKey(MediaFormat.KEY_OPERATING_RATE))
    assertFalse(baselineFormat.containsKey(MediaFormat.KEY_PRIORITY))
    assertTrue(baselineFormat.containsKey(MediaFormat.KEY_COLOR_FORMAT))
    assertEquals(1920, baselineFormat.getInteger(MediaFormat.KEY_WIDTH))
    assertEquals(1080, baselineFormat.getInteger(MediaFormat.KEY_HEIGHT))
  }

  @Test
  fun `honorAiEnhancementEngine preserves full resolution above 2400px without shrinking`() = kotlinx.coroutines.runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    // 2520x3360 exceeds the previous 2400px downscale cap and crosses multiple 256px tile rows & columns
    val srcW = 2520
    val srcH = 3360
    val srcBitmap = android.graphics.Bitmap.createBitmap(srcW, srcH, android.graphics.Bitmap.Config.ARGB_8888)
    // Paint daylight landscape pattern (sky + textured dark-green hillside with crisp high-contrast edges)
    val row = IntArray(srcW)
    for (y in 0 until srcH) {
      val isSky = y < srcH / 2
      for (x in 0 until srcW) {
        row[x] = if (isSky) {
          android.graphics.Color.rgb(115, 180, 245)
        } else {
          val leafEdge = if ((x + y) % 4 == 0) 35 else 0
          android.graphics.Color.rgb(58 + leafEdge, 112 + leafEdge, 48 + leafEdge / 2)
        }
      }
      srcBitmap.setPixels(row, 0, srcW, 0, y, srcW, 1)
    }

    val result = com.example.camera.ai.HonorAiEnhancementEngine.enhancePhoto(
      context = context,
      sourceBitmap = srcBitmap
    )
    assertTrue("HONOR AI enhancement should succeed", result.isSuccess)
    val enhanced = result.getOrThrow().bitmap
    // Critical: must stay exact native 2520x3360 (must NOT shrink down to 1800x2400)
    assertEquals(srcW, enhanced.width)
    assertEquals(srcH, enhanced.height)
    // Verify texture contrast across a tile seam row (y = 240) & interior foliage
    val c1 = enhanced.getPixel(400, srcH / 2 + 240)
    val c2 = enhanced.getPixel(402, srcH / 2 + 240)
    val g1 = android.graphics.Color.green(c1)
    val g2 = android.graphics.Color.green(c2)
    assertTrue("Crisp leaf edge contrast must be preserved (g1=$g1, g2=$g2)", kotlin.math.abs(g1 - g2) >= 12)
    srcBitmap.recycle()
    enhanced.recycle()
  }

  @Test
  fun `postProcessCapturedJpeg preserves exact 3072x4096 orientation when rotating 90 degrees`() = kotlinx.coroutines.runBlocking {
    val sensorBmp = android.graphics.Bitmap.createBitmap(4096, 3072, android.graphics.Bitmap.Config.ARGB_8888)
    sensorBmp.eraseColor(android.graphics.Color.rgb(90, 140, 210))
    val baos = java.io.ByteArrayOutputStream()
    sensorBmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 96, baos)
    sensorBmp.recycle()

    val processed = com.example.camera.processing.ImageProcessingPipeline.postProcessCapturedJpeg(
      rawBytes = baos.toByteArray(),
      filter = com.example.camera.model.CameraFilter.ORIGINAL,
      aspectRatio = com.example.camera.model.AspectRatioOption.RATIO_4_3,
      mirrorHorizontal = false,
      watermarkText = null,
      rotationDegrees = 90
    )
    val outBounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
    android.graphics.BitmapFactory.decodeByteArray(processed, 0, processed.size, outBounds)
    assertEquals(3072, outBounds.outWidth)
    assertEquals(4096, outBounds.outHeight)
  }

  private fun sampleCameraDeviceInfo(
    supportedVideoFpsBySize: Map<String, List<Int>>,
    supportedAeFpsRanges: List<android.util.Range<Int>>,
    supportsRawDng: Boolean = true,
    rawVideoSize: android.util.Size? = android.util.Size(4000, 3000)
  ): com.example.camera.model.CameraDeviceInfo {
    return com.example.camera.model.CameraDeviceInfo(
      cameraId = "0",
      facing = com.example.camera.model.LensFacing.REAR,
      hardwareLevel = com.example.camera.model.HardwareLevel.LEVEL_3,
      isLevel3Supported = true,
      lensTitle = "Main 23mm",
      zoomBadge = "1x",
      sensorOrientationDeg = 90,
      physicalCameraIds = emptyList(),
      sensorPixelArray = android.util.Size(4000, 3000),
      reportedMegapixels = 12.0,
      aperture = 1.9f,
      focalLengthMm = 5.4f,
      hasFlash = true,
      hasOisHardwareReported = true,
      supportsManualSensor = true,
      supportsManualPostProcessing = true,
      supportsRawDng = supportsRawDng,
      supportsConstrainedHighSpeed = false,
      supportsTenBitHdrVideo = true,
      supportedDynamicRangeProfiles = emptyList(),
      binnedPhotoSize = android.util.Size(4000, 3000),
      fullResPhotoSize = null,
      supportedJpegSizes = listOf(android.util.Size(4000, 3000)),
      supportedRawSizes = if (supportsRawDng && rawVideoSize != null) listOf(rawVideoSize) else emptyList(),
      supportedPreviewSizes = listOf(android.util.Size(1920, 1080), android.util.Size(1280, 720)),
      supportedVideoSizes = listOf(android.util.Size(3840, 2160), android.util.Size(1920, 1080), android.util.Size(1280, 720)),
      supportedAeFpsRanges = supportedAeFpsRanges,
      supportedVideoProfiles = emptyList(),
      supportedHighSpeedProfiles = emptyList(),
      supportedVideoFpsBySize = supportedVideoFpsBySize,
      supportedPreviewMaxFpsBySize = mapOf("1920x1080" to 60, "1280x720" to 60),
      rawVideoSize = rawVideoSize,
      maxRawVideoFps = if (supportsRawDng && rawVideoSize != null) 24 else 0,
      availableVideoStabilizationModes = listOf(0, 1),
      isoRange = android.util.Range(50, 3200),
      exposureTimeRangeNs = android.util.Range(100_000L, 1_000_000_000L),
      minFocusDistance = 10f,
      maxDigitalZoom = 10f,
      zoomRatioRange = 1f..10f,
      exposureCompRange = android.util.Range(-12, 12),
      exposureCompStep = 0.25f,
      referenceSpec = com.example.camera.model.Honor600ReferenceSpecs.REAR_SPEC
    )
  }

  @Test
  fun `camera device gates 60fps strictly per resolution and detects raw video capability`() {
    val camWithFhd60Only = sampleCameraDeviceInfo(
      supportedVideoFpsBySize = mapOf(
        "3840x2160" to listOf(24, 30),
        "1920x1080" to listOf(24, 30, 60)
      ),
      supportedAeFpsRanges = listOf(android.util.Range(15, 30), android.util.Range(30, 30), android.util.Range(60, 60)),
      supportsRawDng = true,
      rawVideoSize = android.util.Size(4000, 3000)
    )
    assertTrue(camWithFhd60Only.supportsVideoSpec(1920, 1080, 60))
    assertFalse(camWithFhd60Only.supportsVideoSpec(3840, 2160, 60))
    assertTrue(camWithFhd60Only.supportsVideoSpec(3840, 2160, 30))
    assertTrue(camWithFhd60Only.supportsRawVideo)

    val camNoRaw = sampleCameraDeviceInfo(
      supportedVideoFpsBySize = mapOf("1920x1080" to listOf(24, 30)),
      supportedAeFpsRanges = listOf(android.util.Range(15, 30), android.util.Range(30, 30)),
      supportsRawDng = false,
      rawVideoSize = null
    )
    assertFalse(camNoRaw.supportsVideoSpec(1920, 1080, 60))
    assertFalse(camNoRaw.supportsRawVideo)
  }

  @Test
  fun `videoEncoderAdvisor enforces hardware AE fps caps and configures All-I RAW fallback`() {
    // 1) Camera supports 4K@30 and 1080p@60 -> requesting 4K@60 cleanly switches to 1080p@60 with downgradeNote
    val camFhd60 = sampleCameraDeviceInfo(
      supportedVideoFpsBySize = mapOf(
        "3840x2160" to listOf(24, 30),
        "1920x1080" to listOf(24, 30, 60)
      ),
      supportedAeFpsRanges = listOf(android.util.Range(30, 30), android.util.Range(60, 60))
    )
    val resolvedFhd60 = VideoEncoderAdvisor.resolveVideoConfig(
      info = camFhd60,
      desiredWidth = 3840,
      desiredHeight = 2160,
      desiredFps = 60,
      desiredFormat = com.example.camera.model.VideoFormatOption.H264_AVC,
      desiredBitrate = com.example.camera.model.VideoBitrateOption.MBPS_60,
      autoFps = false,
      hasActiveTenBitDynamicProfile = false,
      isEfficientHevcToggle = false
    )
    assertEquals(1920, resolvedFhd60.size.width)
    assertEquals(1080, resolvedFhd60.size.height)
    assertEquals(60, resolvedFhd60.targetFps)
    assertEquals(60, resolvedFhd60.fpsRange.upper)
    assertTrue(resolvedFhd60.downgradeNote != null)

    // 2) Camera whose AE FPS ranges top out at 30fps MUST cap targetFps to 30 even if 60 requested
    val cam30Only = sampleCameraDeviceInfo(
      supportedVideoFpsBySize = mapOf("1920x1080" to listOf(24, 30, 60)),
      supportedAeFpsRanges = listOf(android.util.Range(15, 30), android.util.Range(30, 30))
    )
    val resolvedCapped = VideoEncoderAdvisor.resolveVideoConfig(
      info = cam30Only,
      desiredWidth = 1920,
      desiredHeight = 1080,
      desiredFps = 60,
      desiredFormat = com.example.camera.model.VideoFormatOption.H264_AVC,
      desiredBitrate = com.example.camera.model.VideoBitrateOption.MBPS_35,
      autoFps = false,
      hasActiveTenBitDynamicProfile = false,
      isEfficientHevcToggle = false
    )
    assertEquals(30, resolvedCapped.targetFps)
    assertEquals(30, resolvedCapped.fpsRange.upper)

    // 3) RAW_DNG_VIDEO produces All-I high-bitrate fallback config and I-frame interval 0 in MediaFormat
    val resolvedRawFallback = VideoEncoderAdvisor.resolveVideoConfig(
      info = camFhd60,
      desiredWidth = 3840,
      desiredHeight = 2160,
      desiredFps = 30,
      desiredFormat = com.example.camera.model.VideoFormatOption.RAW_DNG_VIDEO,
      desiredBitrate = com.example.camera.model.VideoBitrateOption.MBPS_35,
      autoFps = false,
      hasActiveTenBitDynamicProfile = true,
      isEfficientHevcToggle = false
    )
    assertTrue(resolvedRawFallback.isAllIntraRawFallback)
    assertTrue("All-I RAW 4K bitrate should be high (>=100Mbps)", resolvedRawFallback.bitrateBps >= 100_000_000)

    val allIntraPlan = HardwareVideoRecorder.Companion.VideoCodecConfigurePlan(
      mimeType = MediaFormat.MIMETYPE_VIDEO_HEVC,
      preferredCodecName = null,
      width = 1920,
      height = 1080,
      targetFps = 30,
      bitrateBps = 75_000_000,
      verifiedProfileLevel = null,
      includeOperatingRate = false,
      includeLowLatency = false,
      includeVbrMode = false,
      includeTenBitColorMetadata = false,
      iFrameIntervalSec = 0
    )
    val allIntraFormat = HardwareVideoRecorder.buildMediaFormatForPlan(allIntraPlan)
    assertEquals(0, allIntraFormat.getInteger(MediaFormat.KEY_I_FRAME_INTERVAL))
  }

  @Test
  fun `extended 1000K to 15000K white balance, 512-pt tonemap curve, and auto-level straighten work cleanly`() {
    val lowKelvin1000 = com.example.camera.processing.ImageProcessingPipeline.kelvinToRggbGains(1000)
    val neutral5500 = com.example.camera.processing.ImageProcessingPipeline.kelvinToRggbGains(5500)
    val highKelvin15000 = com.example.camera.processing.ImageProcessingPipeline.kelvinToRggbGains(15000)
    // Camera WB compensation: low Kelvin (warm source) boosts blue to cool; high Kelvin (cool source) boosts red to warm
    assertTrue("1000K WB compensation should boost blue over red", lowKelvin1000.blue > lowKelvin1000.red)
    assertTrue("15000K WB compensation should boost red over blue", highKelvin15000.red > highKelvin15000.blue)
    assertTrue("All gains must be finite positive", lowKelvin1000.red > 0f && neutral5500.greenEven > 0f && highKelvin15000.blue > 0f)

    // Tonemap curve scales smoothly up to 128 points when hardware reports 512 max curve points
    val highResCurve = com.example.camera.processing.CameraLogEngine.buildCamera2TonemapCurve(
      com.example.camera.model.CameraLogProfile.ARRI_LOGC4,
      maxCurvePoints = 512
    )
    assertEquals(128, highResCurve.getPointCount(android.hardware.camera2.params.TonemapCurve.CHANNEL_RED))
    assertEquals(128, highResCurve.getPointCount(android.hardware.camera2.params.TonemapCurve.CHANNEL_GREEN))
    assertEquals(128, highResCurve.getPointCount(android.hardware.camera2.params.TonemapCurve.CHANNEL_BLUE))

    // Auto-level straighten preserves exact dimensions, respects deadzone, and inscribes all 4 corners strictly inside source
    val src = android.graphics.Bitmap.createBitmap(400, 300, android.graphics.Bitmap.Config.ARGB_8888)
    assertTrue("Sub-deadzone tilt should return original bitmap", com.example.camera.processing.ImageProcessingPipeline.applyAutoLevelStraighten(src, 0.2f) === src)
    val deg = 8.5f
    val zoom = com.example.camera.processing.ImageProcessingPipeline.computeAutoLevelInscribedZoom(400, 300, deg)
    assertTrue("Zoom factor must exceed 1.0 to crop rotated corners", zoom > 1.15f)
    val rad = Math.toRadians(deg.toDouble())
    val cosA = kotlin.math.cos(rad)
    val sinA = kotlin.math.sin(rad)
    // Verify all 4 destination corners inverse-map strictly inside [-200, 200] x [-150, 150] (zero black wedges)
    for (sx in listOf(-200.0, 200.0)) {
      for (sy in listOf(-150.0, 150.0)) {
        val ix = (sx * cosA + sy * sinA) / zoom
        val iy = (-sx * sinA + sy * cosA) / zoom
        assertTrue("Inverse-mapped corner x=$ix must stay strictly inside [-200, 200]", kotlin.math.abs(ix) < 200.0)
        assertTrue("Inverse-mapped corner y=$iy must stay strictly inside [-150, 150]", kotlin.math.abs(iy) < 150.0)
      }
    }
    val leveled = com.example.camera.processing.ImageProcessingPipeline.applyAutoLevelStraighten(src, deg)
    assertEquals(400, leveled.width)
    assertEquals(300, leveled.height)
    assertFalse("Leveled bitmap must be a new straightened frame", leveled === src)
    src.recycle()
    leveled.recycle()
  }
}
