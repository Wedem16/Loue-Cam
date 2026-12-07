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
}
