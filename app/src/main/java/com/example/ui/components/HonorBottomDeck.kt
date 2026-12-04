package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.FaceRetouchingNatural
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.Videocam
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.example.camera.model.CameraDeviceInfo
import com.example.camera.model.CameraFilter
import com.example.camera.model.CameraMode
import com.example.camera.model.CameraUiState
import com.example.camera.model.LensFacing
import com.example.camera.model.MoreSubMode
import com.example.ui.theme.CharcoalDeck
import com.example.ui.theme.CrispOffWhite
import com.example.ui.theme.GraphiteSurface
import com.example.ui.theme.MutedSlate
import com.example.ui.theme.ObsidianCanvas
import com.example.ui.theme.RecordCrimson
import com.example.ui.theme.SlateBorder
import com.example.ui.theme.StudioAmber
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt

@Composable
fun ViewfinderZoomAndSideTools(
    uiState: CameraUiState,
    onSelectLens: (CameraDeviceInfo) -> Unit,
    onZoomChange: (Float) -> Unit,
    onTriggerAiButtonAction: () -> Unit,
    onToggleFilmLut: () -> Unit,
    onSelectFilter: (CameraFilter) -> Unit,
    onOpenAiEditor: () -> Unit,
    modifier: Modifier = Modifier
) {
    val activeCam = uiState.activeCamera
    val isFront = activeCam?.facing == LensFacing.FRONT
    var showZoomSlider by remember(isFront) { mutableStateOf(false) }

    val presets = if (isFront) {
        listOf(1.0f, 2.0f)
    } else {
        listOf(0.7f, 1.0f, 2.0f, 5.0f, 10.0f, 30.0f)
    }
    val selectedPreset = presets.minByOrNull { preset ->
        abs(ln(uiState.zoomRatio.coerceAtLeast(0.5f).toDouble()) - ln(preset.toDouble()))
    } ?: 1.0f

    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 10.dp)
    ) {
        Column(
            modifier = Modifier.align(Alignment.BottomCenter),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            AnimatedVisibility(visible = showZoomSlider && !isFront) {
                ZoomPrecisionSliderBar(
                    currentZoom = uiState.zoomRatio,
                    onZoomChange = onZoomChange,
                    onClose = { showZoomSlider = false }
                )
            }

            if (uiState.settings.recommendFilters &&
                uiState.activeFilter == CameraFilter.ORIGINAL &&
                !uiState.isRecording &&
                (uiState.activeMode == CameraMode.PHOTO ||
                    uiState.activeMode == CameraMode.PORTRAIT ||
                    uiState.activeMode == CameraMode.NIGHT)
            ) {
                val suggested = when (uiState.activeMode) {
                    CameraMode.NIGHT -> CameraFilter.MOONLIGHT
                    CameraMode.PORTRAIT -> CameraFilter.KODAK_PORTRA
                    else -> CameraFilter.CINE_TEAL_ORANGE
                }
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(16.dp))
                        .background(Color(0xA81C1C1E))
                        .border(1.dp, StudioAmber.copy(alpha = 0.55f), RoundedCornerShape(16.dp))
                        .clickable { onSelectFilter(suggested) }
                        .padding(horizontal = 10.dp, vertical = 5.dp)
                        .testTag("recommended_lut_chip"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(10.dp)
                            .clip(CircleShape)
                            .background(Color(suggested.swatchHex))
                    )
                    Text(
                        text = "Try ${suggested.label}",
                        style = MaterialTheme.typography.labelSmall,
                        color = StudioAmber
                    )
                }
            }

            // Floating zoom pill centered at bottom of viewfinder: 0.7 | 1x | 2 | 5 | 10 | 30
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(24.dp))
                    .background(Color(0x9A222226))
                    .border(1.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(24.dp))
                    .padding(horizontal = 4.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                presets.forEach { preset ->
                    val isSelected = abs(preset - selectedPreset) < 0.05f
                    val label = if (isSelected) {
                        formatZoomReadout(uiState.zoomRatio)
                    } else if (preset < 1f) {
                        "0.7"
                    } else {
                        "${preset.toInt()}"
                    }
                    val presetTag = if (preset < 1f) "zoom_pill_0_7" else "zoom_pill_${preset.toInt()}x"
                    ZoomCircleBadge(
                        text = label,
                        selected = isSelected,
                        testTag = presetTag,
                        onClick = {
                            if (isSelected && !isFront) {
                                showZoomSlider = !showZoomSlider
                            } else {
                                onZoomChange(preset)
                            }
                        }
                    )
                }

                if (!isFront) {
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .background(if (showZoomSlider) Color(0xCC4A4A50) else Color.Transparent)
                            .clickable { showZoomSlider = !showZoomSlider }
                            .testTag("zoom_slider_toggle_button"),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = if (showZoomSlider) Icons.Outlined.Close else Icons.Outlined.Tune,
                            contentDescription = "Zoom 0.7x to 30x slider",
                            tint = if (showZoomSlider) StudioAmber else CrispOffWhite.copy(alpha = 0.85f),
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }
        }

        // Right-edge floating AI Studio, AI Enhance & Film LUT buttons (Screenshot 7)
        if (uiState.activeMode == CameraMode.PHOTO || uiState.activeMode == CameraMode.PORTRAIT) {
            Column(
                modifier = Modifier.align(Alignment.BottomEnd),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .background(Color(0x99303034))
                        .border(1.dp, StudioAmber.copy(alpha = 0.55f), CircleShape)
                        .clickable(onClick = onOpenAiEditor)
                        .testTag("vf_ai_studio_button"),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Outlined.AutoAwesome,
                        contentDescription = "AI Photo Editor",
                        tint = StudioAmber,
                        modifier = Modifier.size(22.dp)
                    )
                }

                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .background(Color(0x99303034))
                        .clickable(onClick = onTriggerAiButtonAction)
                        .testTag("vf_ai_enhance_button"),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Outlined.FaceRetouchingNatural,
                        contentDescription = uiState.settings.aiButtonAction,
                        tint = if (uiState.isAiEnhanceEnabled) StudioAmber else CrispOffWhite,
                        modifier = Modifier.size(22.dp)
                    )
                }

                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .background(Color(0x99303034))
                        .clickable(onClick = onToggleFilmLut)
                        .testTag("vf_film_lut_button"),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Movie,
                        contentDescription = "Film LUT Simulation",
                        tint = if (uiState.isFilmLutEnabled) StudioAmber else CrispOffWhite,
                        modifier = Modifier.size(22.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun ZoomPrecisionSliderBar(
    currentZoom: Float,
    onZoomChange: (Float) -> Unit,
    onClose: () -> Unit
) {
    val sliderPos = remember(currentZoom) { zoomToSliderPos(currentZoom) }
    Column(
        modifier = Modifier
            .widthIn(max = 310.dp)
            .fillMaxWidth(0.84f)
            .clip(RoundedCornerShape(18.dp))
            .background(CharcoalDeck.copy(alpha = 0.92f))
            .border(1.dp, SlateBorder, RoundedCornerShape(18.dp))
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Zoom ${formatZoomReadout(currentZoom)}",
                style = MaterialTheme.typography.labelLarge,
                color = StudioAmber,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = "0.7x – 30x",
                style = MaterialTheme.typography.labelSmall,
                color = MutedSlate,
                modifier = Modifier.clickable(onClick = onClose)
            )
        }
        Slider(
            value = sliderPos,
            onValueChange = { pos -> onZoomChange(sliderPosToZoom(pos)) },
            colors = SliderDefaults.colors(
                thumbColor = StudioAmber,
                activeTrackColor = StudioAmber,
                inactiveTrackColor = SlateBorder
            ),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("zoom_precision_slider")
        )
    }
}

internal fun zoomToSliderPos(zoom: Float): Float {
    val z = zoom.coerceIn(0.7f, 30.0f)
    return if (z <= 1.0f) {
        ((z - 0.7f) / 0.3f) * 0.15f
    } else {
        (0.15f + (ln(z.toDouble()) / ln(30.0)).toFloat() * 0.85f).coerceIn(0.15f, 1.0f)
    }
}

internal fun sliderPosToZoom(pos: Float): Float {
    val p = pos.coerceIn(0f, 1f)
    val raw = if (p <= 0.15f) {
        0.7f + (p / 0.15f) * 0.3f
    } else {
        30.0.pow(((p - 0.15f) / 0.85f).toDouble()).toFloat()
    }
    return ((raw * 10f).roundToInt() / 10f).coerceIn(0.7f, 30.0f)
}

private fun formatZoomReadout(zoom: Float): String {
    return when {
        zoom < 0.99f -> String.format(Locale.US, "%.1fx", zoom)
        abs(zoom - 1.0f) < 0.05f -> "1x"
        abs(zoom - zoom.roundToInt().toFloat()) < 0.05f -> "${zoom.roundToInt()}x"
        else -> String.format(Locale.US, "%.1fx", zoom)
    }
}

@Composable
private fun ZoomCircleBadge(
    text: String,
    selected: Boolean,
    testTag: String,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .defaultMinSize(minWidth = 34.dp, minHeight = 34.dp)
            .clip(CircleShape)
            .background(if (selected) Color(0xCC4A4A50) else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 7.dp, vertical = 6.dp)
            .testTag(testTag),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            color = if (selected) StudioAmber else CrispOffWhite,
            fontSize = 11.5.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun HonorBottomDeck(
    uiState: CameraUiState,
    onSelectMode: (CameraMode) -> Unit,
    onToggleQuickDrawer: () -> Unit,
    onShutterClick: () -> Unit,
    onShutterLongPress: () -> Unit,
    onSwitchFacing: () -> Unit,
    onToggleProVideo: () -> Unit,
    onOpenQuickPreview: () -> Unit,
    modifier: Modifier = Modifier
) {
    val haptic = LocalHapticFeedback.current
    val isMoreGrid = uiState.activeMode == CameraMode.MORE && uiState.activeMoreSubMode == MoreSubMode.NONE
    val isVideoLike = uiState.activeMode == CameraMode.VIDEO ||
        (uiState.activeMode == CameraMode.PRO && uiState.proControls.isVideoMode) ||
        (uiState.activeMode == CameraMode.MORE &&
            (uiState.activeMoreSubMode == MoreSubMode.SLOW_MO ||
                uiState.activeMoreSubMode == MoreSubMode.TIME_LAPSE ||
                uiState.activeMoreSubMode == MoreSubMode.MULTI_VIDEO))

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(ObsidianCanvas)
            .padding(bottom = 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // Centered upward chevron ^ above mode strip (Screenshots 7 & 8)
        if (!isMoreGrid) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(26.dp)
                    .clickable(onClick = onToggleQuickDrawer)
                    .testTag("bottom_chevron_drawer_toggle"),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Outlined.KeyboardArrowUp,
                    contentDescription = "Open Quick Controls",
                    tint = Color(0xFF7A7A80),
                    modifier = Modifier.size(20.dp)
                )
            }
        }

        // Horizontal Mode Strip: NIGHT | PORTRAIT | PHOTO | VIDEO | PRO | MORE
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 18.dp, vertical = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(20.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically
        ) {
            CameraMode.entries.forEach { mode ->
                val selected = mode == uiState.activeMode
                Text(
                    text = mode.label,
                    style = MaterialTheme.typography.titleMedium,
                    color = if (selected) StudioAmber else CrispOffWhite.copy(alpha = 0.85f),
                    fontSize = 14.sp,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    modifier = Modifier
                        .defaultMinSize(minHeight = 44.dp)
                        .clickable {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onSelectMode(mode)
                        }
                        .padding(horizontal = 4.dp, vertical = 10.dp)
                        .testTag("mode_${mode.name.lowercase()}")
                )
            }
        }

        if (uiState.isRecording) {
            Text(
                text = "REC ${formatTimerMs(uiState.recordingElapsedMs)}",
                style = MaterialTheme.typography.labelLarge,
                color = RecordCrimson,
                modifier = Modifier
                    .padding(bottom = 4.dp)
                    .testTag("rec_timer_label")
            )
        } else if (uiState.longExposureRemainingSec > 0) {
            Text(
                text = "EXPOSING ${uiState.longExposureRemainingSec}s / ${uiState.longExposureTotalSec}s · TAP TO SAVE",
                style = MaterialTheme.typography.labelLarge,
                color = StudioAmber,
                modifier = Modifier
                    .padding(bottom = 4.dp)
                    .testTag("long_exposure_timer_label")
            )
        } else if (uiState.burstCount > 0) {
            Text(
                text = "BURST ×${uiState.burstCount}",
                style = MaterialTheme.typography.labelLarge,
                color = StudioAmber,
                modifier = Modifier.padding(bottom = 4.dp)
            )
        } else if (uiState.panoramaFrameCount > 0) {
            Text(
                text = "PANORAMA ${uiState.panoramaFrameCount}/4",
                style = MaterialTheme.typography.labelLarge,
                color = StudioAmber,
                modifier = Modifier.padding(bottom = 4.dp)
            )
        }

        // Bottom Shutter Row (hidden when 3x3 MORE grid is open, matching Screenshot 1)
        if (!isMoreGrid) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 32.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Circular Gallery Thumbnail (Screenshots 2, 7, 8)
                val latest = uiState.latestMedia
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .background(GraphiteSurface)
                        .border(1.dp, Color.White.copy(alpha = 0.25f), CircleShape)
                        .clickable(onClick = onOpenQuickPreview)
                        .testTag("gallery_thumb_button"),
                    contentAlignment = Alignment.Center
                ) {
                    if (latest != null) {
                        if (latest.isVideo) {
                            Icon(
                                imageVector = Icons.Outlined.PlayArrow,
                                contentDescription = "Video preview",
                                tint = StudioAmber,
                                modifier = Modifier.size(24.dp)
                            )
                        } else {
                            AsyncImage(
                                model = latest.uri,
                                contentDescription = "Last capture",
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.matchParentSize()
                            )
                        }
                    } else {
                        Icon(
                            imageVector = Icons.Outlined.PhotoLibrary,
                            contentDescription = "Open Gallery",
                            tint = MutedSlate,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }

                // Honor-style Shutter Button (White circle for Photo/Pro Photo, Red circle/square for Video/Pro Video, Amber square for Long Exposure)
                Box(
                    modifier = Modifier
                        .size(76.dp)
                        .clip(CircleShape)
                        .border(
                            width = 2.5.dp,
                            color = if (uiState.longExposureRemainingSec > 0) {
                                StudioAmber
                            } else if (isVideoLike) {
                                Color(0x66FFFFFF)
                            } else {
                                Color(0x55FFFFFF)
                            },
                            shape = CircleShape
                        )
                        .padding(5.dp)
                        .combinedClickable(
                            onClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                onShutterClick()
                            },
                            onLongClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                onShutterLongPress()
                            }
                        )
                        .testTag("shutter_button"),
                    contentAlignment = Alignment.Center
                ) {
                    if (isVideoLike && uiState.isRecording) {
                        Box(
                            modifier = Modifier
                                .size(28.dp)
                                .clip(RoundedCornerShape(6.dp))
                                .background(RecordCrimson)
                        )
                    } else if (uiState.longExposureRemainingSec > 0) {
                        Box(
                            modifier = Modifier
                                .size(28.dp)
                                .clip(RoundedCornerShape(6.dp))
                                .background(StudioAmber)
                        )
                    } else {
                        Box(
                            modifier = Modifier
                                .size(62.dp)
                                .clip(CircleShape)
                                .background(if (isVideoLike) RecordCrimson else CrispOffWhite)
                        )
                    }
                }

                // Right button: Pro Video/Photo toggle in Pro mode (Screenshot 8), Camera Switch in Photo/Video
                val isPro = uiState.activeMode == CameraMode.PRO
                val isProVideo = isPro && uiState.proControls.isVideoMode
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .background(GraphiteSurface)
                        .then(
                            if (isProVideo) Modifier.border(1.5.dp, StudioAmber, CircleShape)
                            else Modifier
                        )
                        .clickable(enabled = !uiState.isRecording) {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            if (isPro) {
                                onToggleProVideo()
                            } else {
                                onSwitchFacing()
                            }
                        }
                        .testTag("right_deck_action_button"),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = when {
                            isProVideo -> Icons.Outlined.PhotoCamera
                            isPro -> Icons.Outlined.Videocam
                            else -> Icons.Outlined.Sync
                        },
                        contentDescription = when {
                            isProVideo -> "Switch to Pro Photo"
                            isPro -> "Switch to Pro Video"
                            else -> "Switch Camera"
                        },
                        tint = if (isProVideo) StudioAmber else CrispOffWhite,
                        modifier = Modifier.size(22.dp)
                    )
                }
            }
        }
    }
}

@Composable
fun DraggableFloatingShutter(
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    var offsetX by remember { mutableFloatStateOf(0f) }
    var offsetY by remember { mutableFloatStateOf(0f) }

    Box(
        modifier = modifier
            .offset { IntOffset(offsetX.roundToInt(), offsetY.roundToInt()) }
            .size(58.dp)
            .clip(CircleShape)
            .background(Color(0xAA1C1C1E))
            .border(2.dp, StudioAmber, CircleShape)
            .pointerInput(Unit) {
                detectDragGestures { change, dragAmount ->
                    change.consume()
                    offsetX += dragAmount.x
                    offsetY += dragAmount.y
                }
            }
            .clickable(onClick = onClick)
            .testTag("floating_shutter_button"),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .size(42.dp)
                .clip(CircleShape)
                .background(CrispOffWhite.copy(alpha = 0.9f))
        )
    }
}

private fun formatTimerMs(ms: Long): String {
    val totalSec = ms / 1000L
    val m = totalSec / 60L
    val s = totalSec % 60L
    return String.format(Locale.US, "%02d:%02d", m, s)
}
