package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.CenterFocusWeak
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material.icons.outlined.Face
import androidx.compose.material.icons.outlined.FlashAuto
import androidx.compose.material.icons.outlined.FlashOff
import androidx.compose.material.icons.outlined.FlashOn
import androidx.compose.material.icons.outlined.GridOff
import androidx.compose.material.icons.outlined.GridOn
import androidx.compose.material.icons.outlined.Highlight
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.MicOff
import androidx.compose.material.icons.outlined.NightsStay
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material.icons.outlined.RemoveRedEye
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Straighten
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.camera.model.AspectRatioOption
import com.example.camera.model.CameraFilter
import com.example.camera.model.CameraLogProfile
import com.example.camera.model.CameraMode
import com.example.camera.model.CameraUiState
import com.example.camera.model.FlashMode
import com.example.camera.model.GridOverlayType
import com.example.camera.model.MoreSubMode
import com.example.camera.model.NightSkyDenoiseMode
import com.example.camera.model.PhotoFormatOption
import com.example.camera.model.VideoBitrateOption
import com.example.camera.model.VideoFormatOption
import com.example.camera.model.VideoFpsOption
import com.example.camera.model.VideoResolutionOption
import com.example.ui.theme.CharcoalDeck
import com.example.ui.theme.CrispOffWhite
import com.example.ui.theme.DeepAmberContainer
import com.example.ui.theme.GraphiteSurface
import com.example.ui.theme.MutedSlate
import com.example.ui.theme.ObsidianCanvas
import com.example.ui.theme.SettingsCardSurface
import com.example.ui.theme.SlateBorder
import com.example.ui.theme.StudioAmber
import com.example.ui.theme.TelemetryEmerald

@Composable
fun HonorTopBar(
    uiState: CameraUiState,
    onToggleAiScan: () -> Unit,
    onCycleFlash: () -> Unit,
    onToggleFilterStrip: () -> Unit,
    onTogglePhotoHdr: () -> Unit,
    onToggleLivePhoto: () -> Unit,
    onToggleQuickDrawer: () -> Unit,
    onCycleProFormat: () -> Unit,
    onOpenVideoSpecPicker: () -> Unit,
    onOpenDiagnostics: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier
) {
    val activeCam = uiState.activeCamera
    val isMoreGrid = uiState.activeMode == CameraMode.MORE && uiState.activeMoreSubMode == MoreSubMode.NONE
    val isVideo = uiState.activeMode == CameraMode.VIDEO ||
        (uiState.activeMode == CameraMode.PRO && uiState.proControls.isVideoMode) ||
        (uiState.activeMode == CameraMode.MORE &&
            (uiState.activeMoreSubMode == MoreSubMode.SLOW_MO ||
                uiState.activeMoreSubMode == MoreSubMode.TIME_LAPSE ||
                uiState.activeMoreSubMode == MoreSubMode.MULTI_VIDEO))

    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(ObsidianCanvas)
            .padding(horizontal = 14.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (isMoreGrid) {
            // Screenshot 1 MORE mode top bar: Edit on left, Info (i) on right
            TopIconButton(
                testTag = "more_edit_button",
                onClick = onOpenSettings
            ) {
                Icon(
                    imageVector = Icons.Outlined.EditNote,
                    contentDescription = "Camera Settings",
                    tint = CrispOffWhite,
                    modifier = Modifier.size(24.dp)
                )
            }
            TopIconButton(
                testTag = "diagnostics_button",
                onClick = onOpenDiagnostics
            ) {
                Icon(
                    imageVector = Icons.Outlined.Info,
                    contentDescription = "Camera2 Level 3 Diagnostics",
                    tint = CrispOffWhite,
                    modifier = Modifier.size(22.dp)
                )
            }
        } else {
            // Left icons
            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (uiState.activeMode == CameraMode.PHOTO || uiState.activeMode == CameraMode.PORTRAIT || uiState.activeMode == CameraMode.NIGHT) {
                    TopIconButton(
                        testTag = "top_ai_scan_button",
                        onClick = onToggleAiScan
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.CenterFocusWeak,
                            contentDescription = "Auto AI Enhance after capture",
                            tint = if (uiState.isAiEnhanceEnabled) StudioAmber else MutedSlate,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }
                if (activeCam?.hasFlash == true) {
                    val flashIcon = when (uiState.flashMode) {
                        FlashMode.OFF -> Icons.Outlined.FlashOff
                        FlashMode.AUTO -> Icons.Outlined.FlashAuto
                        FlashMode.ON -> Icons.Outlined.FlashOn
                        FlashMode.RED_EYE -> Icons.Outlined.RemoveRedEye
                        FlashMode.TORCH -> Icons.Outlined.Highlight
                    }
                    TopIconButton(
                        testTag = "top_flash_button",
                        onClick = onCycleFlash
                    ) {
                        Icon(
                            imageVector = flashIcon,
                            contentDescription = "Flash",
                            tint = if (uiState.flashMode != FlashMode.OFF) StudioAmber else CrispOffWhite,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }
            }

            // Right icons matching exact Screenshots 2, 7, 8
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (isVideo) {
                    if (uiState.settings.customizeStatusBarShowFilter) {
                        TopIconButton(
                            testTag = "top_filters_button",
                            onClick = onToggleFilterStrip
                        ) {
                            FiltersTripleCircleIcon(
                                tint = if (uiState.activeFilter != CameraFilter.ORIGINAL) StudioAmber else CrispOffWhite
                            )
                        }
                    }

                    // Display ACTUAL hardware-resolved / measured resolution & FPS (never show 60 when recording at 30)
                    Row(
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .clickable(onClick = onOpenVideoSpecPicker)
                            .padding(horizontal = 8.dp)
                            .testTag("top_video_spec_button"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        if (uiState.activeLogProfile != CameraLogProfile.NONE) {
                            Text(
                                text = uiState.activeLogProfile.shortLabel.uppercase(),
                                style = MaterialTheme.typography.labelSmall,
                                color = TelemetryEmerald,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.testTag("top_log_badge")
                            )
                        }
                        if (uiState.settings.videoFormat.isRawVideo) {
                            Text(
                                text = "RAW",
                                style = MaterialTheme.typography.labelSmall,
                                color = TelemetryEmerald,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.testTag("top_raw_video_badge")
                            )
                        } else if (uiState.settings.videoFormat.isHdr10Bit) {
                            Text(
                                text = uiState.settings.videoFormat.shortLabel.uppercase(),
                                style = MaterialTheme.typography.labelSmall,
                                color = StudioAmber,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        val vt = uiState.liveVideoTelemetry
                        val cam = uiState.activeCamera
                        val hwSupportedMaxFps = cam?.maxSupportedFpsForSize(
                            uiState.settings.videoResolution.width,
                            uiState.settings.videoResolution.height
                        ) ?: uiState.settings.videoFps.fps
                        val effectiveFps = if (vt.activeWidth > 0) {
                            vt.actualDisplayFps(uiState.isRecording)
                        } else {
                            minOf(uiState.settings.videoFps.fps, hwSupportedMaxFps)
                        }
                        val effectiveResLabel = if (vt.activeWidth > 0) {
                            vt.actualResolutionLabel(uiState.settings.videoResolution.shortLabel)
                        } else {
                            uiState.settings.videoResolution.shortLabel
                        }
                        val specLabel = if (uiState.activeMoreSubMode == MoreSubMode.SLOW_MO) {
                            uiState.selectedHighSpeedProfile?.label ?: "$effectiveResLabel · $effectiveFps"
                        } else {
                            "$effectiveResLabel · $effectiveFps"
                        }
                        Text(
                            text = specLabel,
                            style = MaterialTheme.typography.titleMedium,
                            color = CrispOffWhite,
                            fontSize = 15.sp,
                            modifier = Modifier.testTag("top_video_spec_label")
                        )
                    }
                } else if (uiState.activeMode == CameraMode.PRO) {
                    // Screenshot 8: JPG / RAW / RAW+JPG badge
                    Box(
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .clickable(onClick = onCycleProFormat)
                            .padding(horizontal = 8.dp)
                            .testTag("top_pro_format_button"),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = uiState.proControls.format.label,
                            style = MaterialTheme.typography.labelLarge,
                            color = if (uiState.proControls.format != com.example.camera.model.ProFormatOption.JPG) {
                                StudioAmber
                            } else {
                                CrispOffWhite
                            },
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                } else {
                    // Screenshot 7 PHOTO mode: Filters, HDR, Live Photo
                    if (uiState.settings.customizeStatusBarShowFilter) {
                        TopIconButton(
                            testTag = "top_filters_button",
                            onClick = onToggleFilterStrip
                        ) {
                            FiltersTripleCircleIcon(
                                tint = if (uiState.activeFilter != CameraFilter.ORIGINAL) StudioAmber else CrispOffWhite
                            )
                        }
                    }
                    if (uiState.settings.customizeStatusBarShowHdr) {
                        TopIconButton(
                            testTag = "top_hdr_button",
                            onClick = onTogglePhotoHdr
                        ) {
                            HdrBadgeIcon(active = uiState.isPhotoHdrEnabled)
                        }
                    }
                    TopIconButton(
                        testTag = "top_live_photo_button",
                        onClick = onToggleLivePhoto
                    ) {
                        LivePhotoRingIcon(active = uiState.isLivePhotoEnabled)
                    }
                    if (uiState.activeMode == CameraMode.NIGHT &&
                        uiState.settings.nightSkyDenoiseMode != NightSkyDenoiseMode.OFF
                    ) {
                        Text(
                            text = "STAR AI",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (uiState.settings.nightSkyDenoiseMode == NightSkyDenoiseMode.ON) StudioAmber else TelemetryEmerald,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(Color(0x66222226))
                                .padding(horizontal = 6.dp, vertical = 3.dp)
                                .testTag("top_night_sky_ai_badge")
                        )
                    }
                }

                // Quick Control Drawer dots+chevron icon (matches Screenshots 2, 7, 8)
                TopIconButton(
                    testTag = "top_quick_drawer_button",
                    onClick = onToggleQuickDrawer
                ) {
                    QuickDotsChevronIcon(expanded = uiState.showQuickControlsDrawer)
                }
            }
        }
    }
}

@Composable
fun QuickControlsDrawerOverlay(
    uiState: CameraUiState,
    onCycleFlash: () -> Unit,
    onOpenVideoSpecs: () -> Unit,
    onCycleAspectRatio: () -> Unit,
    onToggleMuteAudio: () -> Unit,
    onToggleFilters: () -> Unit,
    onCycleGridlines: () -> Unit,
    onToggleLevel: () -> Unit,
    onToggleAutoLevel: () -> Unit = {},
    onToggleFaceDetection: () -> Unit = {},
    onToggleFullRes: () -> Unit,
    onCyclePhotoFormat: () -> Unit,
    onToggleAiEnhance: () -> Unit,
    onCycleNightSkyDenoise: () -> Unit = {},
    onCycleTimer: () -> Unit,
    onOpenSettings: () -> Unit,
    onCollapse: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isVideo = uiState.activeMode == CameraMode.VIDEO ||
        (uiState.activeMode == CameraMode.PRO && uiState.proControls.isVideoMode) ||
        (uiState.activeMode == CameraMode.MORE &&
            (uiState.activeMoreSubMode == MoreSubMode.SLOW_MO ||
                uiState.activeMoreSubMode == MoreSubMode.TIME_LAPSE ||
                uiState.activeMoreSubMode == MoreSubMode.MULTI_VIDEO))

    AnimatedVisibility(
        visible = uiState.showQuickControlsDrawer,
        enter = fadeIn() + expandVertically(expandFrom = Alignment.Bottom),
        exit = fadeOut() + shrinkVertically(shrinkTowards = Alignment.Bottom),
        modifier = modifier
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp),
            horizontalAlignment = Alignment.End
        ) {
            // Floating Gear Settings button right above top-right of drawer (Screenshot 2)
            Box(
                modifier = Modifier
                    .padding(bottom = 10.dp)
                    .size(48.dp)
                    .clip(CircleShape)
                    .background(Color(0x883A3A3E))
                    .border(1.dp, Color.White.copy(alpha = 0.16f), CircleShape)
                    .clickable(onClick = onOpenSettings)
                    .testTag("drawer_settings_gear_button"),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Outlined.Settings,
                    contentDescription = "Settings",
                    tint = CrispOffWhite,
                    modifier = Modifier.size(22.dp)
                )
            }

            // Frosted Translucent Drawer Card (Screenshot 2)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(26.dp))
                    .background(Color(0xD8525258))
                    .border(1.dp, Color.White.copy(alpha = 0.15f), RoundedCornerShape(26.dp))
                    .padding(horizontal = 16.dp, vertical = 12.dp)
                    .testTag("quick_controls_drawer"),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(28.dp)
                        .clickable(onClick = onCollapse),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Outlined.KeyboardArrowDown,
                        contentDescription = "Collapse quick drawer",
                        tint = CrispOffWhite.copy(alpha = 0.8f),
                        modifier = Modifier.size(24.dp)
                    )
                }

                Spacer(modifier = Modifier.height(6.dp))

                // Row 1 (4 items)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly
                ) {
                    QuickTile(
                        label = "Flash",
                        active = uiState.flashMode != FlashMode.OFF,
                        testTag = "qd_flash",
                        onClick = onCycleFlash
                    ) {
                        val icon = when (uiState.flashMode) {
                            FlashMode.OFF -> Icons.Outlined.FlashOff
                            FlashMode.AUTO -> Icons.Outlined.FlashAuto
                            FlashMode.ON -> Icons.Outlined.FlashOn
                            FlashMode.RED_EYE -> Icons.Outlined.RemoveRedEye
                            FlashMode.TORCH -> Icons.Outlined.Highlight
                        }
                        Icon(
                            imageVector = icon,
                            contentDescription = null,
                            tint = if (uiState.flashMode != FlashMode.OFF) StudioAmber else CrispOffWhite,
                            modifier = Modifier.size(24.dp)
                        )
                    }

                    if (isVideo) {
                        QuickTile(
                            label = "Specifications",
                            active = false,
                            testTag = "qd_specifications",
                            onClick = onOpenVideoSpecs
                        ) {
                            val vt = uiState.liveVideoTelemetry
                            val cam = uiState.activeCamera
                            val hwMaxFps = cam?.maxSupportedFpsForSize(
                                uiState.settings.videoResolution.width,
                                uiState.settings.videoResolution.height
                            ) ?: uiState.settings.videoFps.fps
                            val effRes = if (vt.activeWidth > 0) {
                                vt.actualResolutionLabel(uiState.settings.videoResolution.shortLabel)
                            } else {
                                uiState.settings.videoResolution.shortLabel
                            }
                            val effFps = if (vt.activeWidth > 0) {
                                vt.actualDisplayFps(uiState.isRecording)
                            } else {
                                minOf(uiState.settings.videoFps.fps, hwMaxFps)
                            }
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(
                                    text = effRes,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = CrispOffWhite,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = "${effFps}fps",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = StudioAmber,
                                    fontSize = 10.sp
                                )
                            }
                        }
                    } else {
                        val resText = if (uiState.useFullResolution) "200MP" else "12.4M"
                        QuickTile(
                            label = "Resolution",
                            active = uiState.useFullResolution,
                            testTag = "qd_resolution",
                            onClick = onToggleFullRes
                        ) {
                            Text(
                                text = resText,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (uiState.useFullResolution) StudioAmber else CrispOffWhite,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }

                    val ratioText = if (isVideo) {
                        uiState.settings.videoAspectRatio.label
                    } else {
                        uiState.settings.photoAspectRatio.label
                    }
                    QuickTile(
                        label = "Ratio",
                        active = false,
                        testTag = "qd_ratio",
                        onClick = onCycleAspectRatio
                    ) {
                        Box(
                            modifier = Modifier
                                .border(1.4.dp, CrispOffWhite, RoundedCornerShape(4.dp))
                                .padding(horizontal = 5.dp, vertical = 2.dp)
                        ) {
                            Text(
                                text = ratioText,
                                style = MaterialTheme.typography.labelSmall,
                                color = CrispOffWhite,
                                fontSize = 10.sp
                            )
                        }
                    }

                    if (isVideo) {
                        val muted = uiState.settings.muteAudioAndShutter
                        QuickTile(
                            label = "Audio",
                            active = !muted,
                            testTag = "qd_audio",
                            onClick = onToggleMuteAudio
                        ) {
                            Icon(
                                imageVector = if (muted) Icons.Outlined.MicOff else Icons.Outlined.Mic,
                                contentDescription = null,
                                tint = if (muted) MutedSlate else CrispOffWhite,
                                modifier = Modifier.size(24.dp)
                            )
                        }
                    } else {
                        val t = uiState.settings.timerSeconds
                        QuickTile(
                            label = if (t == 0) "Timer" else "${t}s",
                            active = t > 0,
                            testTag = "qd_timer",
                            onClick = onCycleTimer
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Timer,
                                contentDescription = null,
                                tint = if (t > 0) StudioAmber else CrispOffWhite,
                                modifier = Modifier.size(24.dp)
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))

                // Row 2 (3 items left-aligned like Screenshot 2 + placeholder slot for symmetry)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly
                ) {
                    QuickTile(
                        label = "Filters",
                        active = uiState.activeFilter != CameraFilter.ORIGINAL,
                        testTag = "qd_filters",
                        onClick = onToggleFilters
                    ) {
                        FiltersTripleCircleIcon(
                            tint = if (uiState.activeFilter != CameraFilter.ORIGINAL) StudioAmber else CrispOffWhite
                        )
                    }

                    val gridActive = uiState.settings.gridOverlay != GridOverlayType.NONE
                    QuickTile(
                        label = "Gridlines",
                        active = gridActive,
                        testTag = "qd_gridlines",
                        onClick = onCycleGridlines
                    ) {
                        Icon(
                            imageVector = if (gridActive) Icons.Outlined.GridOn else Icons.Outlined.GridOff,
                            contentDescription = null,
                            tint = if (gridActive) StudioAmber else CrispOffWhite,
                            modifier = Modifier.size(24.dp)
                        )
                    }

                    QuickTile(
                        label = "Level",
                        active = uiState.settings.levelEnabled,
                        testTag = "qd_level",
                        onClick = onToggleLevel
                    ) {
                        SpiritLevelIcon(
                            tint = if (uiState.settings.levelEnabled) StudioAmber else CrispOffWhite
                        )
                    }

                    QuickTile(
                        label = "Faces",
                        active = uiState.settings.faceDetectionEnabled,
                        testTag = "qd_face_detect",
                        onClick = onToggleFaceDetection
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Face,
                            contentDescription = "Hardware Face Detection",
                            tint = if (uiState.settings.faceDetectionEnabled) StudioAmber else CrispOffWhite,
                            modifier = Modifier.size(24.dp)
                        )
                    }
                }

                if (!isVideo) {
                    Spacer(modifier = Modifier.height(16.dp))

                    // Row 3: Photo Format, Auto AI Enhance, Night Sky AI, Auto-Level
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceEvenly
                    ) {
                        val fmt = uiState.settings.photoFormat
                        QuickTile(
                            label = "Format",
                            active = fmt != PhotoFormatOption.JPEG_STANDARD,
                            testTag = "qd_photo_format",
                            onClick = onCyclePhotoFormat
                        ) {
                            Text(
                                text = fmt.shortLabel,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (fmt != PhotoFormatOption.JPEG_STANDARD) StudioAmber else CrispOffWhite,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1
                            )
                        }

                        QuickTile(
                            label = "Auto AI",
                            active = uiState.isAiEnhanceEnabled,
                            testTag = "qd_auto_enhance",
                            onClick = onToggleAiEnhance
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.AutoAwesome,
                                contentDescription = null,
                                tint = if (uiState.isAiEnhanceEnabled) StudioAmber else CrispOffWhite,
                                modifier = Modifier.size(24.dp)
                            )
                        }

                        val nightMode = uiState.settings.nightSkyDenoiseMode
                        QuickTile(
                            label = if (nightMode == NightSkyDenoiseMode.AUTO) "Night Sky" else "Night ${nightMode.label}",
                            active = nightMode != NightSkyDenoiseMode.OFF,
                            testTag = "qd_night_sky_denoise",
                            onClick = onCycleNightSkyDenoise
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.NightsStay,
                                contentDescription = "AI Night Sky Denoise (${nightMode.label})",
                                tint = when (nightMode) {
                                    NightSkyDenoiseMode.ON -> StudioAmber
                                    NightSkyDenoiseMode.AUTO -> TelemetryEmerald
                                    NightSkyDenoiseMode.OFF -> MutedSlate
                                },
                                modifier = Modifier.size(24.dp)
                            )
                        }

                        QuickTile(
                            label = "Auto-Lvl",
                            active = uiState.settings.autoLevelEnabled,
                            testTag = "qd_auto_level",
                            onClick = onToggleAutoLevel
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Straighten,
                                contentDescription = "Auto-Level Horizon Straightening",
                                tint = if (uiState.settings.autoLevelEnabled) StudioAmber else CrispOffWhite,
                                modifier = Modifier.size(24.dp)
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(6.dp))
            }
        }
    }
}

@Composable
fun FilterStripBar(
    visible: Boolean,
    activeFilter: CameraFilter,
    onSelectFilter: (CameraFilter) -> Unit,
    modifier: Modifier = Modifier
) {
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(),
        exit = fadeOut(),
        modifier = modifier
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 6.dp)
                .clip(RoundedCornerShape(18.dp))
                .background(Color(0xD818181B))
                .border(1.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(18.dp))
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 10.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            CameraFilter.entries.forEach { filter ->
                val selected = filter == activeFilter
                Column(
                    modifier = Modifier
                        .defaultMinSize(minWidth = 72.dp, minHeight = 56.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (selected) DeepAmberContainer else GraphiteSurface)
                        .border(
                            1.dp,
                            if (selected) StudioAmber else SlateBorder,
                            RoundedCornerShape(12.dp)
                        )
                        .clickable { onSelectFilter(filter) }
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                        .testTag("filter_chip_${filter.name}"),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Box(
                        modifier = Modifier
                            .size(16.dp)
                            .clip(CircleShape)
                            .background(Color(filter.swatchHex))
                            .border(
                                1.dp,
                                if (selected) StudioAmber else Color.White.copy(alpha = 0.35f),
                                CircleShape
                            )
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = filter.label,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (selected) StudioAmber else CrispOffWhite,
                        maxLines = 1
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VideoSpecificationsSheet(
    uiState: CameraUiState,
    onSelectResFps: (VideoResolutionOption, VideoFpsOption) -> Unit,
    onSelectFormat: (VideoFormatOption) -> Unit,
    onSelectBitrate: (VideoBitrateOption) -> Unit,
    onSelectLogProfile: (CameraLogProfile) -> Unit,
    onToggleOis: () -> Unit,
    onToggleEis: () -> Unit,
    onToggleHorizonLock: () -> Unit,
    onCropMarginChange: (Int) -> Unit,
    onDismiss: () -> Unit
) {
    val s = uiState.settings
    val activeCam = uiState.activeCamera

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = SettingsCardSurface,
        contentColor = CrispOffWhite
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp)
                .testTag("video_spec_sheet"),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text(
                text = "Video Specifications & HDR Codecs",
                style = MaterialTheme.typography.titleLarge,
                color = CrispOffWhite
            )

            // Resolution (4K, 4K 21:9, 2K QHD, 2K 21:9, 1080p, 720p) — reflects verified Camera2 StreamConfigurationMap capabilities
            Text("Resolution", style = MaterialTheme.typography.labelMedium, color = MutedSlate)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                VideoResolutionOption.entries.forEach { res ->
                    val isSupportedRes = activeCam == null || activeCam.supportsVideoResolution(res.width, res.height)
                    val maxFpsForRes = activeCam?.maxSupportedFpsForSize(res.width, res.height) ?: 60
                    val selected = s.videoResolution == res
                    SpecChip(
                        title = res.shortLabel,
                        subtitle = if (isSupportedRes) "up to ${maxFpsForRes}fps" else "Unsupported",
                        selected = selected,
                        enabled = isSupportedRes,
                        testTag = "spec_res_${res.shortLabel}",
                        onClick = { onSelectResFps(res, s.videoFps) }
                    )
                }
            }

            // Frame Rate — 60 FPS is ONLY available when hardware CameraCharacteristics + StreamConfigurationMap + Encoder verify support
            val supportedFpsForSelectedRes = activeCam?.supportedFpsForResolution(
                s.videoResolution.width,
                s.videoResolution.height
            ).orEmpty()
            val is60SupportedHere = activeCam == null || supportedFpsForSelectedRes.contains(60)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Frame Rate", style = MaterialTheme.typography.labelMedium, color = MutedSlate)
                Text(
                    text = if (is60SupportedHere) {
                        "${s.videoResolution.shortLabel} 60fps HW Ready"
                    } else {
                        "${s.videoResolution.shortLabel} max 30fps on this lens"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = if (is60SupportedHere) TelemetryEmerald else StudioAmber
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                // Only show 60 FPS option when supported by the active camera hardware at the selected resolution
                val visibleFpsOptions = VideoFpsOption.entries.filter { fps ->
                    fps != VideoFpsOption.FPS_60 || is60SupportedHere
                }
                visibleFpsOptions.forEach { fps ->
                    val isSupportedFps = activeCam == null ||
                        supportedFpsForSelectedRes.isEmpty() ||
                        supportedFpsForSelectedRes.contains(fps.fps)
                    val selected = s.videoFps == fps
                    val sub = when {
                        !isSupportedFps -> "Unsupported"
                        fps == VideoFpsOption.FPS_60 -> "${s.videoResolution.shortLabel} 60fps"
                        fps == VideoFpsOption.FPS_24 -> "Cinema"
                        else -> "Standard"
                    }
                    SpecChip(
                        title = "${fps.fps} FPS",
                        subtitle = sub,
                        selected = selected,
                        enabled = isSupportedFps,
                        testTag = "spec_fps_${fps.fps}",
                        onClick = { onSelectResFps(s.videoResolution, fps) },
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            // Video Format (RAW CinemaDNG, Dolby Vision HDR, HDR10+, HDR10, HLG10, LOG, AV1, VP9 WebM, HEVC, H.264)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Video Format & RAW / HDR", style = MaterialTheme.typography.labelMedium, color = MutedSlate)
                val capBadge = when {
                    activeCam?.supportsRawVideo == true -> "16-bit CinemaDNG · ${activeCam.maxRawVideoFps}fps"
                    activeCam?.supportsTenBitHdrVideo == true -> "10-bit HDR"
                    else -> "8-bit Video"
                }
                Text(
                    text = capBadge,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (activeCam?.supportsRawVideo == true || activeCam?.supportsTenBitHdrVideo == true) TelemetryEmerald else StudioAmber
                )
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                VideoFormatOption.entries.forEach { fmt ->
                    val selected = s.videoFormat == fmt
                    val sub = when {
                        fmt.isRawVideo -> if (activeCam?.supportsRawVideo == true) "16-bit .DNG" else "Rear RAW"
                        fmt.isWebm -> "WebM VP9"
                        fmt == VideoFormatOption.AV1_HDR -> "AV1"
                        fmt.isHdr10Bit -> "10-bit HDR"
                        fmt.usesHevc -> "H.265"
                        else -> "AVC"
                    }
                    SpecChip(
                        title = fmt.shortLabel,
                        subtitle = sub,
                        selected = selected,
                        testTag = "spec_fmt_${fmt.name}",
                        onClick = { onSelectFormat(fmt) }
                    )
                }
            }

            // Log Color Profile (iPhone Apple Log, HONOR Magic-Log, Sony S-Log3, ARRI LogC4, Canon C-Log2, HLG)
            Text("Log Color Profile (Wide Dynamic Latitude)", style = MaterialTheme.typography.labelMedium, color = MutedSlate)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                CameraLogProfile.entries.forEach { profile ->
                    val selected = s.logProfile == profile
                    SpecChip(
                        title = profile.shortLabel,
                        subtitle = if (profile == CameraLogProfile.NONE) "Rec.709" else "14-stop Log",
                        selected = selected,
                        testTag = "spec_log_${profile.name}",
                        onClick = { onSelectLogProfile(profile) }
                    )
                }
            }

            // Bitrate (Auto, 150M, 100M, 60M, 35M, 15M)
            Text("Video Bitrate", style = MaterialTheme.typography.labelMedium, color = MutedSlate)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                VideoBitrateOption.entries.forEach { br ->
                    val selected = s.videoBitrate == br
                    SpecChip(
                        title = br.shortLabel,
                        subtitle = if (br == VideoBitrateOption.AUTO) "Adaptive" else "CBR/VBR",
                        selected = selected,
                        testTag = "spec_br_${br.shortLabel}",
                        onClick = { onSelectBitrate(br) }
                    )
                }
            }

            // Optical Image Stabilization (OIS)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Optical IS (OIS)", style = MaterialTheme.typography.titleMedium, color = CrispOffWhite)
                    Text(
                        text = if (activeCam?.hasOisHardwareReported == true) {
                            "Hardware OIS supported on this lens"
                        } else {
                            "Hardware OIS not reported — uses Gyro EIS"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (activeCam?.hasOisHardwareReported == true) TelemetryEmerald else MutedSlate
                    )
                }
                Switch(
                    checked = s.oisEnabled,
                    onCheckedChange = { onToggleOis() },
                    modifier = Modifier.testTag("video_spec_ois_switch"),
                    colors = SwitchDefaults.colors(checkedThumbColor = CrispOffWhite, checkedTrackColor = StudioAmber)
                )
            }

            // Gyroscope EIS & Horizon Lock
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Gyroscope EIS", style = MaterialTheme.typography.titleMedium, color = CrispOffWhite)
                    Text("Electronic gyro stabilization", style = MaterialTheme.typography.bodySmall, color = MutedSlate)
                }
                Switch(
                    checked = s.eisEnabled,
                    onCheckedChange = { onToggleEis() },
                    modifier = Modifier.testTag("video_spec_eis_switch"),
                    colors = SwitchDefaults.colors(checkedThumbColor = CrispOffWhite, checkedTrackColor = StudioAmber)
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Horizon Lock", style = MaterialTheme.typography.titleMedium, color = CrispOffWhite)
                    Text("Crop margin: ${s.eisCropMarginPercent}%", style = MaterialTheme.typography.bodySmall, color = MutedSlate)
                }
                Switch(
                    checked = s.horizonLockEnabled,
                    onCheckedChange = { onToggleHorizonLock() },
                    colors = SwitchDefaults.colors(checkedThumbColor = CrispOffWhite, checkedTrackColor = TelemetryEmerald)
                )
            }

            Slider(
                value = s.eisCropMarginPercent.toFloat(),
                onValueChange = { onCropMarginChange(it.toInt()) },
                valueRange = 10f..25f,
                steps = 2,
                colors = SliderDefaults.colors(thumbColor = StudioAmber, activeTrackColor = StudioAmber, inactiveTrackColor = SlateBorder)
            )
        }
    }
}

@Composable
private fun SpecChip(
    title: String,
    subtitle: String,
    selected: Boolean,
    testTag: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    Column(
        modifier = modifier
            .defaultMinSize(minWidth = 88.dp, minHeight = 52.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(
                when {
                    !enabled -> GraphiteSurface.copy(alpha = 0.45f)
                    selected -> DeepAmberContainer
                    else -> GraphiteSurface
                }
            )
            .border(
                1.dp,
                when {
                    !enabled -> SlateBorder.copy(alpha = 0.4f)
                    selected -> StudioAmber
                    else -> SlateBorder
                },
                RoundedCornerShape(12.dp)
            )
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp)
            .testTag(testTag),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelLarge,
            color = when {
                !enabled -> MutedSlate.copy(alpha = 0.6f)
                selected -> StudioAmber
                else -> CrispOffWhite
            }
        )
        Text(
            text = subtitle,
            style = MaterialTheme.typography.labelSmall,
            color = if (enabled) MutedSlate else MutedSlate.copy(alpha = 0.55f)
        )
    }
}

@Composable
private fun QuickTile(
    label: String,
    active: Boolean,
    testTag: String,
    onClick: () -> Unit,
    iconContent: @Composable () -> Unit
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier
            .width(74.dp)
            .clickable(onClick = onClick)
            .testTag(testTag)
    ) {
        Box(
            modifier = Modifier
                .size(54.dp)
                .clip(CircleShape)
                .background(if (active) Color(0xFF45454A) else Color(0xFF6B6B72)),
            contentAlignment = Alignment.Center
        ) {
            iconContent()
        }
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = CrispOffWhite,
            fontSize = 11.sp,
            textAlign = TextAlign.Center,
            maxLines = 1
        )
    }
}

@Composable
private fun TopIconButton(
    testTag: String,
    onClick: () -> Unit,
    content: @Composable () -> Unit
) {
    Box(
        modifier = Modifier
            .size(48.dp)
            .clip(CircleShape)
            .clickable(onClick = onClick)
            .testTag(testTag),
        contentAlignment = Alignment.Center
    ) {
        content()
    }
}

@Composable
fun FiltersTripleCircleIcon(tint: Color) {
    Canvas(modifier = Modifier.size(22.dp)) {
        val r = size.minDimension * 0.27f
        val cx = size.width / 2f
        val cy = size.height / 2f
        val stroke = Stroke(width = 1.6.dp.toPx())
        drawCircle(tint, radius = r, center = Offset(cx, cy - r * 0.55f), style = stroke)
        drawCircle(tint, radius = r, center = Offset(cx - r * 0.6f, cy + r * 0.45f), style = stroke)
        drawCircle(tint, radius = r, center = Offset(cx + r * 0.6f, cy + r * 0.45f), style = stroke)
    }
}

@Composable
fun HdrBadgeIcon(active: Boolean) {
    val color = if (active) StudioAmber else CrispOffWhite
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = "HDR",
            style = MaterialTheme.typography.labelMedium,
            color = color,
            fontWeight = FontWeight.Bold,
            fontSize = 11.sp
        )
    }
}

@Composable
fun LivePhotoRingIcon(active: Boolean) {
    val color = if (active) StudioAmber else CrispOffWhite
    Canvas(modifier = Modifier.size(22.dp)) {
        val r = size.minDimension * 0.42f
        val center = Offset(size.width / 2f, size.height / 2f)
        drawCircle(
            color = color,
            radius = r,
            center = center,
            style = Stroke(
                width = 1.6.dp.toPx(),
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(5f, 4f), 0f)
            )
        )
        drawCircle(color = color, radius = r * 0.55f, center = center, style = Stroke(1.4.dp.toPx()))
        if (!active) {
            drawLine(color, Offset(2f, 2f), Offset(size.width - 2f, size.height - 2f), strokeWidth = 1.8.dp.toPx())
        }
    }
}

@Composable
fun QuickDotsChevronIcon(expanded: Boolean) {
    val tint = if (expanded) StudioAmber else CrispOffWhite
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Icon(
            imageVector = if (expanded) Icons.Outlined.KeyboardArrowDown else Icons.Outlined.KeyboardArrowUp,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(14.dp)
        )
        Canvas(modifier = Modifier.size(width = 18.dp, height = 10.dp)) {
            val cols = 3
            val rows = 2
            val dx = size.width / (cols - 1).coerceAtLeast(1)
            val dy = size.height / (rows - 1).coerceAtLeast(1)
            for (r in 0 until rows) {
                for (c in 0 until cols) {
                    drawCircle(
                        color = tint,
                        radius = 1.7.dp.toPx(),
                        center = Offset(c * dx, r * dy)
                    )
                }
            }
        }
    }
}

@Composable
fun SpiritLevelIcon(tint: Color) {
    Canvas(modifier = Modifier.size(24.dp)) {
        val cx = size.width / 2f
        val cy = size.height / 2f
        val r = size.minDimension * 0.4f
        drawArc(
            color = tint,
            startAngle = 200f,
            sweepAngle = 140f,
            useCenter = false,
            style = Stroke(width = 2.dp.toPx())
        )
        drawLine(tint, Offset(cx - r * 1.1f, cy), Offset(cx + r * 1.1f, cy), strokeWidth = 2.dp.toPx())
        drawArc(
            color = tint,
            startAngle = 20f,
            sweepAngle = 140f,
            useCenter = false,
            style = Stroke(
                width = 1.8.dp.toPx(),
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(5f, 4f), 0f)
            )
        )
    }
}
