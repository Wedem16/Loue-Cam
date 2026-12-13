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
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Remove
import androidx.compose.material.icons.outlined.WbSunny
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.ui.theme.CrispOffWhite
import com.example.ui.theme.MutedSlate
import com.example.ui.theme.StudioAmber
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Formats hardware exposure compensation steps into a crisp EV string (e.g. "+1.3", "-0.7", "0.0").
 */
fun formatExposureEv(steps: Int, stepSize: Float): String {
    val safeStep = if (stepSize > 0f && stepSize.isFinite()) stepSize else (1f / 3f)
    val ev = steps * safeStep
    return when {
        abs(ev) < 0.05f -> "0.0"
        ev > 0f -> String.format(Locale.US, "+%.1f", ev)
        else -> String.format(Locale.US, "%.1f", ev)
    }
}

/**
 * Computes a comfortable ~1/3 EV nudge step count for +/- quick buttons on any sensor step granularity.
 */
fun exposureNudgeSteps(stepSize: Float): Int {
    val safeStep = if (stepSize > 0f && stepSize.isFinite()) stepSize else (1f / 3f)
    return (0.33f / safeStep).roundToInt().coerceAtLeast(1)
}

/**
 * Maps a vertical touch fraction [0f = top/brightest .. 1f = bottom/darkest] to an integer EV step.
 */
fun verticalFractionToExposureStep(fractionFromTop: Float, minStep: Int, maxStep: Int): Int {
    if (maxStep <= minStep) return minStep
    val clamped = fractionFromTop.coerceIn(0f, 1f)
    val normalizedFromBottom = 1f - clamped
    return (minStep + normalizedFromBottom * (maxStep - minStep)).roundToInt().coerceIn(minStep, maxStep)
}

/**
 * Floating viewfinder Exposure (EV) control rail.
 * Works across Video, RAW Video, Photo, Night, Portrait, and Auto-Pro modes — including live
 * adjustment while video recording is active without restarting the camera session.
 */
@Composable
fun ViewfinderExposureControl(
    exposureCompSteps: Int,
    minStep: Int,
    maxStep: Int,
    stepSize: Float,
    highlightForRaw: Boolean,
    onExposureChange: (Int) -> Unit,
    onResetExposure: () -> Unit,
    modifier: Modifier = Modifier
) {
    if (maxStep <= minStep) return

    var expanded by remember { mutableStateOf(false) }
    val isAdjusted = exposureCompSteps != 0
    val evText = remember(exposureCompSteps, stepSize) { formatExposureEv(exposureCompSteps, stepSize) }
    val nudge = remember(stepSize) { exposureNudgeSteps(stepSize) }

    val latestMin by rememberUpdatedState(minStep)
    val latestMax by rememberUpdatedState(maxStep)
    val latestOnChange by rememberUpdatedState(onExposureChange)

    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        AnimatedVisibility(
            visible = expanded,
            enter = fadeIn() + expandVertically(expandFrom = Alignment.CenterVertically),
            exit = fadeOut() + shrinkVertically(shrinkTowards = Alignment.CenterVertically)
        ) {
            Column(
                modifier = Modifier
                    .width(56.dp)
                    .clip(RoundedCornerShape(28.dp))
                    .background(Color(0xCC141418))
                    .border(
                        width = 1.dp,
                        color = if (isAdjusted || highlightForRaw) {
                            StudioAmber.copy(alpha = 0.65f)
                        } else {
                            Color.White.copy(alpha = 0.16f)
                        },
                        shape = RoundedCornerShape(28.dp)
                    )
                    .padding(vertical = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                // Live numeric EV readout
                Text(
                    text = evText,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        fontSize = 11.sp
                    ),
                    color = if (isAdjusted) StudioAmber else CrispOffWhite,
                    modifier = Modifier.testTag("viewfinder_ev_value")
                )

                // Quick brighten (+) button (>= 48dp accessible hit area)
                Box(
                    modifier = Modifier
                        .size(48.dp, 36.dp)
                        .clip(CircleShape)
                        .clickable {
                            latestOnChange((exposureCompSteps + nudge).coerceIn(minStep, maxStep))
                        }
                        .testTag("viewfinder_ev_plus_button"),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Add,
                        contentDescription = stringResource(R.string.cd_exposure_increase),
                        tint = if (exposureCompSteps < maxStep) CrispOffWhite else MutedSlate.copy(alpha = 0.4f),
                        modifier = Modifier.size(18.dp)
                    )
                }

                // Vertical tactile drag & tap exposure track
                Box(
                    modifier = Modifier
                        .width(48.dp)
                        .height(152.dp)
                        .pointerInput(Unit) {
                            detectTapGestures { offset ->
                                val frac = (offset.y / size.height.toFloat().coerceAtLeast(1f)).coerceIn(0f, 1f)
                                latestOnChange(verticalFractionToExposureStep(frac, latestMin, latestMax))
                            }
                        }
                        .pointerInput(Unit) {
                            detectVerticalDragGestures { change, _ ->
                                change.consume()
                                val frac = (change.position.y / size.height.toFloat().coerceAtLeast(1f)).coerceIn(0f, 1f)
                                latestOnChange(verticalFractionToExposureStep(frac, latestMin, latestMax))
                            }
                        }
                        .testTag("viewfinder_ev_slider"),
                    contentAlignment = Alignment.Center
                ) {
                    Canvas(modifier = Modifier.matchParentSize()) {
                        val cx = size.width / 2f
                        val padY = 12.dp.toPx()
                        val trackTop = padY
                        val trackBottom = (size.height - padY).coerceAtLeast(trackTop + 1f)
                        val trackSpan = trackBottom - trackTop

                        val rangeSpan = (maxStep - minStep).coerceAtLeast(1).toFloat()
                        val zeroNormFromBottom = ((0 - minStep).toFloat() / rangeSpan).coerceIn(0f, 1f)
                        val zeroY = trackBottom - zeroNormFromBottom * trackSpan

                        val valNormFromBottom = ((exposureCompSteps - minStep).toFloat() / rangeSpan).coerceIn(0f, 1f)
                        val thumbY = trackBottom - valNormFromBottom * trackSpan

                        // Base subtle rail
                        drawLine(
                            color = CrispOffWhite.copy(alpha = 0.24f),
                            start = Offset(cx, trackTop),
                            end = Offset(cx, trackBottom),
                            strokeWidth = 3.dp.toPx(),
                            cap = StrokeCap.Round
                        )

                        // Fine EV stop ticks
                        val tickCount = 9
                        for (i in 0 until tickCount) {
                            val ty = trackTop + (i.toFloat() / (tickCount - 1)) * trackSpan
                            val isCenter = i == tickCount / 2
                            val halfTick = if (isCenter) 9.dp.toPx() else 4.dp.toPx()
                            drawLine(
                                color = if (isCenter) CrispOffWhite.copy(alpha = 0.65f) else CrispOffWhite.copy(alpha = 0.22f),
                                start = Offset(cx - halfTick, ty),
                                end = Offset(cx + halfTick, ty),
                                strokeWidth = if (isCenter) 1.5.dp.toPx() else 1.dp.toPx(),
                                cap = StrokeCap.Round
                            )
                        }

                        // Glowing amber active EV bar from neutral 0.0 to current EV
                        if (exposureCompSteps != 0) {
                            drawLine(
                                color = StudioAmber,
                                start = Offset(cx, zeroY),
                                end = Offset(cx, thumbY),
                                strokeWidth = 3.5.dp.toPx(),
                                cap = StrokeCap.Round
                            )
                        }

                        // Thumb halo & sun core
                        drawCircle(
                            color = Color(0xE6141418),
                            radius = 10.dp.toPx(),
                            center = Offset(cx, thumbY)
                        )
                        drawCircle(
                            color = if (isAdjusted) StudioAmber else CrispOffWhite,
                            radius = 7.dp.toPx(),
                            center = Offset(cx, thumbY)
                        )
                        drawCircle(
                            color = Color(0xFF141418),
                            radius = 2.5.dp.toPx(),
                            center = Offset(cx, thumbY)
                        )
                    }
                }

                // Quick darken (-) button
                Box(
                    modifier = Modifier
                        .size(48.dp, 36.dp)
                        .clip(CircleShape)
                        .clickable {
                            latestOnChange((exposureCompSteps - nudge).coerceIn(minStep, maxStep))
                        }
                        .testTag("viewfinder_ev_minus_button"),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Remove,
                        contentDescription = stringResource(R.string.cd_exposure_decrease),
                        tint = if (exposureCompSteps > minStep) CrispOffWhite else MutedSlate.copy(alpha = 0.4f),
                        modifier = Modifier.size(18.dp)
                    )
                }

                // One-tap Reset to 0.0 EV when adjusted
                if (isAdjusted) {
                    Box(
                        modifier = Modifier
                            .sizeIn(minWidth = 48.dp, minHeight = 32.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(StudioAmber.copy(alpha = 0.18f))
                            .clickable(onClick = onResetExposure)
                            .padding(horizontal = 6.dp, vertical = 4.dp)
                            .testTag("viewfinder_ev_reset_button"),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "0.0",
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 10.sp
                            ),
                            color = StudioAmber
                        )
                    }
                }
            }
        }

        // Primary EV toggle pill (always >= 48dp touch target)
        Box(
            modifier = Modifier
                .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                .clip(RoundedCornerShape(24.dp))
                .background(
                    if (expanded || isAdjusted) Color(0xCC1E1C18) else Color(0x99242428)
                )
                .border(
                    width = 1.dp,
                    color = when {
                        expanded || isAdjusted -> StudioAmber.copy(alpha = 0.85f)
                        highlightForRaw -> StudioAmber.copy(alpha = 0.55f)
                        else -> Color.White.copy(alpha = 0.14f)
                    },
                    shape = RoundedCornerShape(24.dp)
                )
                .clickable { expanded = !expanded }
                .padding(horizontal = 8.dp, vertical = 6.dp)
                .testTag("viewfinder_ev_button"),
            contentAlignment = Alignment.Center
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(1.dp)
            ) {
                Icon(
                    imageVector = if (expanded) Icons.Outlined.Close else Icons.Outlined.WbSunny,
                    contentDescription = stringResource(R.string.cd_exposure_toggle),
                    tint = if (expanded || isAdjusted || highlightForRaw) StudioAmber else CrispOffWhite,
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    text = if (isAdjusted) evText else stringResource(R.string.exposure_label_ev),
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 10.sp
                    ),
                    color = if (isAdjusted || highlightForRaw) StudioAmber else CrispOffWhite.copy(alpha = 0.9f)
                )
            }
        }
    }
}
