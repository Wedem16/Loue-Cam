package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.camera.model.CameraDeviceInfo
import com.example.camera.model.CameraLogProfile
import com.example.camera.model.CameraSceneMode
import com.example.camera.model.CameraUiState
import com.example.camera.model.FocusModeOption
import com.example.camera.model.MeteringMode
import com.example.camera.model.ProControlsState
import com.example.camera.model.WhiteBalancePreset
import com.example.ui.theme.CharcoalDeck
import com.example.ui.theme.CrispOffWhite
import com.example.ui.theme.DeepAmberContainer
import com.example.ui.theme.GraphiteSurface
import com.example.ui.theme.MutedSlate
import com.example.ui.theme.RecordCrimson
import com.example.ui.theme.SlateBorder
import com.example.ui.theme.StudioAmber
import java.util.Locale
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.roundToInt

@Composable
fun ProModeOverlay(
    uiState: CameraUiState,
    onSelectParam: (Int) -> Unit,
    onUpdatePro: ((ProControlsState) -> ProControlsState) -> Unit,
    onSelectLog: (CameraLogProfile) -> Unit,
    onToggleProVideo: (Boolean) -> Unit,
    onResetPro: () -> Unit,
    onOpenDiagnostics: () -> Unit,
    modifier: Modifier = Modifier
) {
    val cam = uiState.activeCamera
    val pro = uiState.proControls

    Box(modifier = modifier.fillMaxSize()) {
        // Screenshot 8 Top-left crisp white filled live histogram
        if (uiState.showHistogram) {
            ProHistogramWidget(
                bins = uiState.telemetry.lumaHistogram,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(14.dp)
                    .testTag("pro_histogram_widget")
            )
        }

        // Top-center Pro Photo / Pro Video mode toggle
        Row(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 10.dp)
                .clip(RoundedCornerShape(22.dp))
                .background(Color(0x9E1C1C1F))
                .border(1.dp, SlateBorder, RoundedCornerShape(22.dp))
                .padding(3.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            ProSubModePill(
                label = "PHOTO",
                selected = !pro.isVideoMode,
                accentColor = StudioAmber,
                enabled = !uiState.isRecording,
                testTag = "pro_submode_photo",
                onClick = { onToggleProVideo(false) }
            )
            ProSubModePill(
                label = "VIDEO",
                selected = pro.isVideoMode,
                accentColor = RecordCrimson,
                enabled = !uiState.isRecording,
                testTag = "pro_submode_video",
                onClick = { onToggleProVideo(true) }
            )
        }

        // Screenshot 8 Top-right (i) Info & Reset buttons
        Column(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onOpenDiagnostics)
                    .testTag("pro_info_button"),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Outlined.Info,
                    contentDescription = "Camera2 Level 3 Info",
                    tint = CrispOffWhite,
                    modifier = Modifier.size(22.dp)
                )
            }
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onResetPro)
                    .testTag("pro_reset_button"),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Outlined.Refresh,
                    contentDescription = "Reset Pro Controls",
                    tint = CrispOffWhite,
                    modifier = Modifier.size(22.dp)
                )
            }
        }

        // Bottom Pro Sliders + 8-Column M | ISO | S | EV | AF | WB | SCN | LOG bar
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(bottom = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            AnimatedVisibility(visible = uiState.selectedProParamIndex in 0..7) {
                ProActiveSliderStrip(
                    selectedIndex = uiState.selectedProParamIndex,
                    cameraInfo = cam,
                    proState = pro,
                    onUpdatePro = onUpdatePro,
                    onSelectLog = onSelectLog
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color(0x55000000))
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 6.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                ProParamCell(
                    label = "M",
                    value = pro.meteringMode.label.take(3).uppercase(),
                    selected = uiState.selectedProParamIndex == 0,
                    manual = pro.meteringMode != MeteringMode.MATRIX,
                    testTag = "pro_cell_m",
                    onClick = { onSelectParam(0) },
                    modifier = Modifier.defaultMinSize(minWidth = 50.dp)
                )
                ProParamCell(
                    label = "ISO",
                    value = if (pro.isAutoIso) "AUTO" else formatProIso(pro.iso),
                    selected = uiState.selectedProParamIndex == 1,
                    manual = !pro.isAutoIso,
                    testTag = "pro_cell_iso",
                    onClick = { onSelectParam(1) },
                    modifier = Modifier.defaultMinSize(minWidth = 52.dp)
                )
                ProParamCell(
                    label = "S",
                    value = if (pro.isAutoShutter) "AUTO" else formatProShutter(pro.shutterTimeNs),
                    selected = uiState.selectedProParamIndex == 2,
                    manual = !pro.isAutoShutter,
                    testTag = "pro_cell_shutter",
                    onClick = { onSelectParam(2) },
                    modifier = Modifier.defaultMinSize(minWidth = 56.dp)
                )
                ProParamCell(
                    label = "EV•",
                    value = formatProEv(pro.exposureCompSteps, cam?.exposureCompStep ?: 0.33f),
                    selected = uiState.selectedProParamIndex == 3,
                    manual = pro.exposureCompSteps != 0,
                    testTag = "pro_cell_ev",
                    onClick = { onSelectParam(3) },
                    modifier = Modifier.defaultMinSize(minWidth = 50.dp)
                )
                val afLabel = if (!pro.isAutoFocus && pro.focusMode == FocusModeOption.CONTINUOUS_PICTURE) {
                    "MF"
                } else {
                    pro.focusMode.shortLabel
                }
                ProParamCell(
                    label = "AF",
                    value = afLabel,
                    selected = uiState.selectedProParamIndex == 4,
                    manual = pro.focusMode != FocusModeOption.CONTINUOUS_PICTURE || !pro.isAutoFocus,
                    testTag = "pro_cell_af",
                    onClick = { onSelectParam(4) },
                    modifier = Modifier.defaultMinSize(minWidth = 52.dp)
                )
                val wbLabel = when {
                    pro.wbPreset == WhiteBalancePreset.MANUAL || !pro.isAutoWb -> "${pro.whiteBalanceKelvin}K"
                    else -> pro.wbPreset.shortLabel
                }
                ProParamCell(
                    label = "WB",
                    value = wbLabel,
                    selected = uiState.selectedProParamIndex == 5,
                    manual = pro.wbPreset != WhiteBalancePreset.AUTO || !pro.isAutoWb,
                    testTag = "pro_cell_wb",
                    onClick = { onSelectParam(5) },
                    modifier = Modifier.defaultMinSize(minWidth = 56.dp)
                )
                ProParamCell(
                    label = "SCN",
                    value = pro.sceneMode.shortLabel,
                    selected = uiState.selectedProParamIndex == 6,
                    manual = pro.sceneMode != CameraSceneMode.AUTO,
                    testTag = "pro_cell_scene",
                    onClick = { onSelectParam(6) },
                    modifier = Modifier.defaultMinSize(minWidth = 54.dp)
                )
                ProParamCell(
                    label = "LOG",
                    value = if (pro.logProfile == CameraLogProfile.NONE) "709" else pro.logProfile.shortLabel,
                    selected = uiState.selectedProParamIndex == 7,
                    manual = pro.logProfile != CameraLogProfile.NONE,
                    testTag = "pro_cell_log",
                    onClick = { onSelectParam(7) },
                    modifier = Modifier.defaultMinSize(minWidth = 52.dp)
                )
            }
        }
    }
}

@Composable
private fun ProHistogramWidget(
    bins: List<Float>,
    modifier: Modifier = Modifier
) {
    Canvas(
        modifier = modifier
            .width(108.dp)
            .height(42.dp)
    ) {
        if (bins.isEmpty()) return@Canvas
        val w = size.width
        val h = size.height
        val step = w / bins.size.toFloat()

        val path = Path().apply {
            moveTo(0f, h)
            bins.forEachIndexed { idx, v ->
                lineTo(idx * step, h - (v.coerceIn(0f, 1f) * h))
            }
            lineTo(w, h)
            close()
        }
        drawPath(path = path, color = CrispOffWhite.copy(alpha = 0.88f))
    }
}

@Composable
private fun ProParamCell(
    label: String,
    value: String,
    selected: Boolean,
    manual: Boolean,
    testTag: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .defaultMinSize(minHeight = 48.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(if (selected) Color(0x8828282C) else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(vertical = 4.dp, horizontal = 2.dp)
            .testTag(testTag),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = if (selected || manual) StudioAmber else CrispOffWhite.copy(alpha = 0.85f),
            fontSize = 10.sp
        )
        Text(
            text = value,
            style = MaterialTheme.typography.labelLarge,
            color = if (selected) StudioAmber else CrispOffWhite,
            fontWeight = FontWeight.SemiBold,
            fontSize = 11.5.sp,
            maxLines = 1
        )
    }
}

@Composable
private fun ProActiveSliderStrip(
    selectedIndex: Int,
    cameraInfo: CameraDeviceInfo?,
    proState: ProControlsState,
    onUpdatePro: ((ProControlsState) -> ProControlsState) -> Unit,
    onSelectLog: (CameraLogProfile) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(CharcoalDeck.copy(alpha = 0.9f))
            .border(1.dp, SlateBorder, RoundedCornerShape(16.dp))
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        when (selectedIndex) {
            0 -> {
                MeteringMode.entries.forEach { mode ->
                    val active = proState.meteringMode == mode
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 48.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (active) DeepAmberContainer else GraphiteSurface)
                            .border(1.dp, if (active) StudioAmber else SlateBorder, RoundedCornerShape(10.dp))
                            .clickable { onUpdatePro { it.copy(meteringMode = mode) } },
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = mode.label,
                            style = MaterialTheme.typography.labelMedium,
                            color = if (active) StudioAmber else CrispOffWhite
                        )
                    }
                }
            }
            1 -> {
                // Logarithmic ISO slider for full hardware range (e.g., ISO 100 – 102400 on HONOR VKJ-NX9)
                val lower = (cameraInfo?.isoRange?.lower ?: 100).coerceAtLeast(25)
                val upper = (cameraInfo?.isoRange?.upper ?: 102400).coerceAtLeast(lower + 100)
                val logMin = ln(lower.toDouble())
                val logMax = ln(upper.toDouble())
                val clampedIso = proState.iso.coerceIn(lower, upper)
                val frac = ((ln(clampedIso.toDouble()) - logMin) / (logMax - logMin)).toFloat().coerceIn(0f, 1f)
                val isoPresets = listOf(100, 200, 400, 800, 1600, 3200, 6400, 12800, 25600, 51200, 102400)
                    .filter { it in lower..upper }
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        isoPresets.forEach { preset ->
                            val isSelected = !proState.isAutoIso &&
                                kotlin.math.abs(proState.iso - preset) <= (preset * 0.08).roundToInt().coerceAtLeast(20)
                            Box(
                                modifier = Modifier
                                    .defaultMinSize(minWidth = 44.dp, minHeight = 32.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(if (isSelected) DeepAmberContainer else GraphiteSurface)
                                    .border(1.dp, if (isSelected) StudioAmber else SlateBorder, RoundedCornerShape(8.dp))
                                    .clickable {
                                        onUpdatePro { it.copy(iso = preset, isAutoIso = false) }
                                    }
                                    .padding(horizontal = 8.dp, vertical = 4.dp)
                                    .testTag("pro_iso_preset_$preset"),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = formatProIso(preset),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (isSelected) StudioAmber else CrispOffWhite,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Slider(
                            value = frac,
                            onValueChange = { f ->
                                val rawIso = exp(logMin + f * (logMax - logMin)).roundToInt()
                                val snapped = when {
                                    rawIso >= 10000 -> ((rawIso + 250) / 500) * 500
                                    rawIso >= 1000 -> ((rawIso + 50) / 100) * 100
                                    else -> ((rawIso + 12) / 25) * 25
                                }.coerceIn(lower, upper)
                                onUpdatePro { it.copy(iso = snapped, isAutoIso = false) }
                            },
                            colors = SliderDefaults.colors(thumbColor = StudioAmber, activeTrackColor = StudioAmber),
                            modifier = Modifier
                                .weight(1f)
                                .testTag("pro_iso_slider")
                        )
                        ProAutoResetChip(proState.isAutoIso) {
                            onUpdatePro { it.copy(isAutoIso = !it.isAutoIso) }
                        }
                    }
                }
            }
            2 -> {
                val minNs = (cameraInfo?.exposureTimeRangeNs?.lower ?: 100_000L).coerceAtLeast(10_000L)
                val maxNs = 30_000_000_000L
                val logMin = ln(minNs.toDouble())
                val logMax = ln(maxNs.toDouble().coerceAtLeast(minNs + 1.0))
                val frac = ((ln(proState.shutterTimeNs.coerceIn(minNs, maxNs).toDouble()) - logMin) / (logMax - logMin))
                    .toFloat().coerceIn(0f, 1f)
                val shutterPresetsNs = listOf(
                    100_000L to "1/10000",
                    250_000L to "1/4000",
                    1_000_000L to "1/1000",
                    4_000_000L to "1/250",
                    16_666_667L to "1/60",
                    66_666_667L to "1/15",
                    250_000_000L to "1/4",
                    1_000_000_000L to "1s",
                    4_000_000_000L to "4s",
                    10_000_000_000L to "10s",
                    15_000_000_000L to "15s",
                    30_000_000_000L to "30s"
                ).filter { (ns, _) -> ns >= minNs }
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        shutterPresetsNs.forEach { (presetNs, label) ->
                            val isSelected = !proState.isAutoShutter &&
                                kotlin.math.abs(proState.shutterTimeNs - presetNs) <= (presetNs * 0.12).toLong().coerceAtLeast(25_000L)
                            Box(
                                modifier = Modifier
                                    .defaultMinSize(minWidth = 44.dp, minHeight = 32.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(if (isSelected) DeepAmberContainer else GraphiteSurface)
                                    .border(1.dp, if (isSelected) StudioAmber else SlateBorder, RoundedCornerShape(8.dp))
                                    .clickable {
                                        onUpdatePro { it.copy(shutterTimeNs = presetNs, isAutoShutter = false) }
                                    }
                                    .padding(horizontal = 8.dp, vertical = 4.dp)
                                    .testTag("pro_shutter_preset_$label"),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = label,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (isSelected) StudioAmber else CrispOffWhite,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Slider(
                            value = frac,
                            onValueChange = { f ->
                                val ns = exp(logMin + f * (logMax - logMin)).toLong()
                                onUpdatePro { it.copy(shutterTimeNs = ns, isAutoShutter = false) }
                            },
                            colors = SliderDefaults.colors(thumbColor = StudioAmber, activeTrackColor = StudioAmber),
                            modifier = Modifier
                                .weight(1f)
                                .testTag("pro_shutter_slider")
                        )
                        ProAutoResetChip(proState.isAutoShutter) {
                            onUpdatePro { it.copy(isAutoShutter = !it.isAutoShutter) }
                        }
                    }
                    if (!proState.isAutoShutter && proState.shutterTimeNs >= 1_000_000_000L) {
                        Text(
                            text = "Long exposure ${formatProShutter(proState.shutterTimeNs)} · Tap shutter to save early",
                            style = MaterialTheme.typography.labelSmall,
                            color = StudioAmber
                        )
                    }
                }
            }
            3 -> {
                val lower = cameraInfo?.exposureCompRange?.lower ?: -24
                val upper = cameraInfo?.exposureCompRange?.upper ?: 24
                val span = (upper - lower).coerceAtLeast(1)
                val frac = ((proState.exposureCompSteps - lower).toFloat() / span.toFloat()).coerceIn(0f, 1f)
                Slider(
                    value = frac,
                    onValueChange = { f ->
                        onUpdatePro { it.copy(exposureCompSteps = (lower + f * span).roundToInt()) }
                    },
                    colors = SliderDefaults.colors(thumbColor = StudioAmber, activeTrackColor = StudioAmber),
                    modifier = Modifier.weight(1f)
                )
                ProAutoResetChip(proState.exposureCompSteps == 0, "0 EV") {
                    onUpdatePro { it.copy(exposureCompSteps = 0) }
                }
            }
            4 -> {
                // All 8 Camera2 Focus Modes (AF-C, AF-V, AF-S, Macro, Infinity, Locked, EDOF, Manual) + MF diopter slider
                val hwAf = cameraInfo?.availableAfModes.orEmpty()
                val visibleFocusModes = FocusModeOption.entries.filter { mode ->
                    when (mode) {
                        FocusModeOption.MANUAL,
                        FocusModeOption.INFINITY,
                        FocusModeOption.LOCKED -> (cameraInfo?.minFocusDistance ?: 10f) > 0f
                        else -> hwAf.isEmpty() || hwAf.contains(mode.camera2AfMode)
                    }
                }
                val maxFocus = (cameraInfo?.minFocusDistance ?: 10f).coerceAtLeast(0.5f)
                val frac = (proState.focusDistance / maxFocus).coerceIn(0f, 1f)
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        visibleFocusModes.forEach { mode ->
                            val active = proState.focusMode == mode &&
                                (mode != FocusModeOption.CONTINUOUS_PICTURE || proState.isAutoFocus)
                            Box(
                                modifier = Modifier
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 36.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(if (active) DeepAmberContainer else GraphiteSurface)
                                    .border(1.dp, if (active) StudioAmber else SlateBorder, RoundedCornerShape(8.dp))
                                    .clickable {
                                        onUpdatePro {
                                            it.copy(
                                                focusMode = mode,
                                                isAutoFocus = mode != FocusModeOption.MANUAL &&
                                                    mode != FocusModeOption.INFINITY &&
                                                    mode != FocusModeOption.LOCKED,
                                                focusDistance = if (mode == FocusModeOption.INFINITY) 0f else it.focusDistance
                                            )
                                        }
                                    }
                                    .padding(horizontal = 10.dp, vertical = 6.dp)
                                    .testTag("pro_focus_mode_${mode.name}"),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = mode.shortLabel,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (active) StudioAmber else CrispOffWhite,
                                    fontWeight = if (active) FontWeight.Bold else FontWeight.Medium
                                )
                            }
                        }
                    }
                    if (proState.focusMode == FocusModeOption.MANUAL || !proState.isAutoFocus) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = "∞",
                                style = MaterialTheme.typography.labelMedium,
                                color = MutedSlate
                            )
                            Slider(
                                value = frac,
                                onValueChange = { f ->
                                    onUpdatePro {
                                        it.copy(
                                            focusDistance = f * maxFocus,
                                            focusMode = FocusModeOption.MANUAL,
                                            isAutoFocus = false
                                        )
                                    }
                                },
                                colors = SliderDefaults.colors(thumbColor = StudioAmber, activeTrackColor = StudioAmber),
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("pro_focus_slider")
                            )
                            Text(
                                text = "Macro",
                                style = MaterialTheme.typography.labelSmall,
                                color = MutedSlate
                            )
                        }
                    }
                }
            }
            5 -> {
                // All 9 White Balance Presets + Full Manual Kelvin Slider (1000K – 15000K)
                val hwAwb = cameraInfo?.availableAwbModes.orEmpty()
                val visiblePresets = WhiteBalancePreset.entries.filter { preset ->
                    preset == WhiteBalancePreset.AUTO ||
                        preset == WhiteBalancePreset.MANUAL ||
                        hwAwb.isEmpty() ||
                        hwAwb.contains(preset.camera2AwbMode)
                }
                val minK = 1000f
                val maxK = 15000f
                val frac = ((proState.whiteBalanceKelvin - minK) / (maxK - minK)).coerceIn(0f, 1f)
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        visiblePresets.forEach { preset ->
                            val active = proState.wbPreset == preset
                            Box(
                                modifier = Modifier
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 36.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(if (active) DeepAmberContainer else GraphiteSurface)
                                    .border(1.dp, if (active) StudioAmber else SlateBorder, RoundedCornerShape(8.dp))
                                    .clickable {
                                        onUpdatePro {
                                            it.copy(
                                                wbPreset = preset,
                                                isAutoWb = preset != WhiteBalancePreset.MANUAL
                                            )
                                        }
                                    }
                                    .padding(horizontal = 10.dp, vertical = 6.dp)
                                    .testTag("pro_wb_preset_${preset.name}"),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = preset.shortLabel,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (active) StudioAmber else CrispOffWhite,
                                    fontWeight = if (active) FontWeight.Bold else FontWeight.Medium
                                )
                            }
                        }
                    }
                    if (proState.wbPreset == WhiteBalancePreset.MANUAL || !proState.isAutoWb) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = "1000K",
                                style = MaterialTheme.typography.labelSmall,
                                color = MutedSlate
                            )
                            Slider(
                                value = frac,
                                onValueChange = { f ->
                                    val k = (((minK + f * (maxK - minK)) / 100f).roundToInt() * 100)
                                        .coerceIn(1000, 15000)
                                    onUpdatePro {
                                        it.copy(
                                            whiteBalanceKelvin = k,
                                            wbPreset = WhiteBalancePreset.MANUAL,
                                            isAutoWb = false
                                        )
                                    }
                                },
                                colors = SliderDefaults.colors(thumbColor = StudioAmber, activeTrackColor = StudioAmber),
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("pro_wb_kelvin_slider")
                            )
                            Text(
                                text = "15000K",
                                style = MaterialTheme.typography.labelSmall,
                                color = MutedSlate
                            )
                        }
                    }
                }
            }
            6 -> {
                // All 14 Camera2 Hardware Scene Modes
                val hwScenes = cameraInfo?.availableSceneModes.orEmpty()
                val visibleScenes = CameraSceneMode.entries.filter { sc ->
                    sc == CameraSceneMode.AUTO || hwScenes.isEmpty() || hwScenes.contains(sc.camera2SceneMode)
                }
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    visibleScenes.forEach { scene ->
                        val active = proState.sceneMode == scene
                        Box(
                            modifier = Modifier
                                .defaultMinSize(minWidth = 56.dp, minHeight = 42.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (active) DeepAmberContainer else GraphiteSurface)
                                .border(1.dp, if (active) StudioAmber else SlateBorder, RoundedCornerShape(10.dp))
                                .clickable {
                                    onUpdatePro {
                                        it.copy(
                                            sceneMode = scene,
                                            isAutoIso = if (scene != CameraSceneMode.AUTO) true else it.isAutoIso,
                                            isAutoShutter = if (scene != CameraSceneMode.AUTO) true else it.isAutoShutter
                                        )
                                    }
                                }
                                .padding(horizontal = 10.dp, vertical = 6.dp)
                                .testTag("pro_scene_chip_${scene.name}"),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = scene.label,
                                style = MaterialTheme.typography.labelMedium,
                                color = if (active) StudioAmber else CrispOffWhite,
                                fontWeight = if (active) FontWeight.Bold else FontWeight.Medium
                            )
                        }
                    }
                }
            }
            7 -> {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    CameraLogProfile.entries.forEach { profile ->
                        val active = proState.logProfile == profile
                        Row(
                            modifier = Modifier
                                .defaultMinSize(minHeight = 44.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (active) DeepAmberContainer else GraphiteSurface)
                                .border(1.dp, if (active) StudioAmber else SlateBorder, RoundedCornerShape(10.dp))
                                .clickable { onSelectLog(profile) }
                                .padding(horizontal = 10.dp, vertical = 6.dp)
                                .testTag("pro_log_chip_${profile.name}"),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(10.dp)
                                    .clip(CircleShape)
                                    .background(Color(profile.swatchHex))
                            )
                            Text(
                                text = profile.shortLabel,
                                style = MaterialTheme.typography.labelMedium,
                                color = if (active) StudioAmber else CrispOffWhite,
                                fontWeight = if (active) FontWeight.Bold else FontWeight.Medium
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ProSubModePill(
    label: String,
    selected: Boolean,
    accentColor: Color,
    enabled: Boolean,
    testTag: String,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .defaultMinSize(minWidth = 68.dp, minHeight = 42.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(if (selected) accentColor else Color.Transparent)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 6.dp)
            .testTag(testTag),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = if (selected) {
                if (accentColor == RecordCrimson) CrispOffWhite else Color.Black
            } else {
                CrispOffWhite.copy(alpha = 0.8f)
            },
            fontWeight = FontWeight.SemiBold,
            fontSize = 11.5.sp
        )
    }
}

@Composable
private fun ProAutoResetChip(
    isAuto: Boolean,
    label: String = "AUTO",
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .defaultMinSize(minWidth = 54.dp, minHeight = 48.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(if (isAuto) StudioAmber else GraphiteSurface)
            .border(1.dp, if (isAuto) StudioAmber else SlateBorder, RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = if (isAuto) Color.Black else CrispOffWhite
        )
    }
}

private fun formatProShutter(ns: Long): String {
    val sec = ns / 1_000_000_000.0
    return when {
        sec >= 0.99 -> {
            val rounded = sec.roundToInt()
            if (kotlin.math.abs(sec - rounded) < 0.08) {
                "${rounded}s"
            } else {
                String.format(Locale.US, "%.1fs", sec)
            }
        }
        sec >= 0.25 -> String.format(Locale.US, "%.1fs", sec)
        else -> {
            val denom = (1.0 / sec).roundToInt().coerceAtLeast(1)
            "1/$denom"
        }
    }
}

private fun formatProIso(iso: Int): String = when {
    iso >= 10000 -> "${iso / 1000}K"
    else -> "$iso"
}

private fun formatProEv(steps: Int, stepSize: Float): String {
    val ev = steps * stepSize
    return if (steps == 0) "0" else String.format(Locale.US, "%+.1f", ev)
}
