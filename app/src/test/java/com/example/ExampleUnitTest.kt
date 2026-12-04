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
  fun `all 15 creative filter LUTs have valid 65x65x65 cube asset files`() {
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
      assertTrue("Missing LUT file ${file.path}", file.exists() && file.length() > 5_000_000L)
      val parsed = file.inputStream().use {
        com.example.camera.processing.CubeLutEngine.parseCubeStream(it)
      }
      assertTrue("Failed to parse LUT ${file.path}", parsed != null && parsed.size == 65)
    }
  }
}
