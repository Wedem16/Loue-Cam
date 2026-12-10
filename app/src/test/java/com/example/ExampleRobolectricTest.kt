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
}
