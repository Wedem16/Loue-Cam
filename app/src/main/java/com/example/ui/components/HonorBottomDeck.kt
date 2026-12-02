package com.example.ui.components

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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.FaceRetouchingNatural
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material.icons.outlined.Videocam
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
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
import com.example.camera.model.CameraMode
import com.example.camera.model.CameraUiState
import com.example.camera.model.LensFacing
import com.example.camera.model.MoreSubMode
import com.example.ui.theme.CrispOffWhite
import com.example.ui.theme.GraphiteSurface
import com.example.ui.theme.MutedSlate
import com.example.ui.theme.ObsidianCanvas
import com.example.ui.theme.RecordCrimson
import com.example.ui.theme.StudioAmber
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable
fun ViewfinderZoomAndSideTools(
    uiState: CameraUiState,
    onSelectLens: (CameraDeviceInfo) -> Unit,
    onZoomChange: (Float) -> Unit,
    onToggleAiEnhance: () -> Unit,
    onToggleFilmLut: () -> Unit,
    onOpenAiEditor: () -> Unit,
    modifier: Modifier = Modifier
) {
    val activeCam = uiState.activeCamera
    val rearLenses = uiState.probedCameras.filter { it.facing == LensFacing.REAR }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 10.dp)
    ) {
        // Floating zoom pill centered at bottom of viewfinder (Screenshots 7 & 8)
        Row(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .clip(RoundedCornerShape(22.dp))
                .background(Color(0x8A262629))
                .padding(horizontal = 4.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (activeCam?.facing == LensFacing.REAR && rearLenses.size > 1) {
                rearLenses.forEach { lens ->
                    val active = lens.cameraId == activeCam.cameraId && uiState.zoomRatio <= 1.15f
                    ZoomCircleBadge(
                        text = lens.zoomBadge,
                        selected = active,
                        testTag = "zoom_lens_${lens.cameraId}",
                        onClick = { onSelectLens(lens) }
                    )
                }
            }

            val presets = if (uiState.activeMode == CameraMode.PRO) {
                listOf(0.6f, 1.0f, 2.0f)
            } else {
                listOf(0.6f, 1.0f, 2.0f, 4.0f)
            }
            val maxZoom = activeCam?.zoomRatioRange?.endInclusive ?: 8f
            val minZoom = activeCam?.zoomRatioRange?.start ?: 1f

            presets.filter { it >= minZoom - 0.1f && it <= maxZoom + 0.1f || it == 1.0f }
                .forEach { preset ->
                    val isSelected = abs(uiState.zoomRatio - preset) < 0.25f
                    val label = when {
                        preset == 1.0f -> if (isSelected) {
                            String.format(Locale.US, "%.0fx", uiState.zoomRatio).let {
                                if (abs(uiState.zoomRatio - 1.0f) < 0.08f) "1x"
                                else String.format(Locale.US, "%.1fx", uiState.zoomRatio)
                            }
                        } else "1"
                        preset < 1f -> "0.6"
                        else -> "${preset.toInt()}"
                    }
                    ZoomCircleBadge(
                        text = label,
                        selected = isSelected,
                        testTag = "zoom_pill_$preset",
                        onClick = {
                            val clamped = preset.coerceIn(minZoom, maxZoom)
                            onZoomChange(clamped)
                        }
                    )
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
                        .clickable(onClick = onToggleAiEnhance)
                        .testTag("vf_ai_enhance_button"),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Outlined.FaceRetouchingNatural,
                        contentDescription = "AI Enhance",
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
            .padding(horizontal = 8.dp, vertical = 6.dp)
            .testTag(testTag),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            color = if (selected) StudioAmber else CrispOffWhite,
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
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
    onQuickSwitchVideo: () -> Unit,
    onOpenQuickPreview: () -> Unit,
    modifier: Modifier = Modifier
) {
    val haptic = LocalHapticFeedback.current
    val isMoreGrid = uiState.activeMode == CameraMode.MORE && uiState.activeMoreSubMode == MoreSubMode.NONE
    val isVideoLike = uiState.activeMode == CameraMode.VIDEO ||
        (uiState.activeMode == CameraMode.MORE &&
            (uiState.activeMoreSubMode == MoreSubMode.SLOW_MO ||
                uiState.activeMoreSubMode == MoreSubMode.TIME_LAPSE))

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

                // Honor-style Shutter Button (White circle for Photo/Pro, Red circle/square for Video)
                Box(
                    modifier = Modifier
                        .size(76.dp)
                        .clip(CircleShape)
                        .border(
                            width = 2.5.dp,
                            color = if (isVideoLike) Color(0x66FFFFFF) else Color(0x55FFFFFF),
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
                    } else {
                        Box(
                            modifier = Modifier
                                .size(62.dp)
                                .clip(CircleShape)
                                .background(if (isVideoLike) RecordCrimson else CrispOffWhite)
                        )
                    }
                }

                // Right button: Video camcorder in Pro mode (Screenshot 8), Camera Switch in Photo/Video (Screenshots 2, 7)
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .background(GraphiteSurface)
                        .clickable {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            if (uiState.activeMode == CameraMode.PRO) {
                                onQuickSwitchVideo()
                            } else {
                                onSwitchFacing()
                            }
                        }
                        .testTag("right_deck_action_button"),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = if (uiState.activeMode == CameraMode.PRO) {
                            Icons.Outlined.Videocam
                        } else {
                            Icons.Outlined.Sync
                        },
                        contentDescription = if (uiState.activeMode == CameraMode.PRO) {
                            "Switch to Video"
                        } else {
                            "Switch Camera"
                        },
                        tint = CrispOffWhite,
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
