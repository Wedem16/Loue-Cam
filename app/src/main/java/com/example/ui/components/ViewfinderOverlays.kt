package com.example.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.camera.model.DetectedFaceBox
import com.example.camera.model.FocusReticleState
import com.example.camera.model.GridOverlayType
import com.example.camera.model.TelemetryState
import com.example.ui.theme.CrispOffWhite
import com.example.ui.theme.StudioAmber
import com.example.ui.theme.TelemetryEmerald
import kotlinx.coroutines.flow.StateFlow

@Composable
fun ViewfinderOverlays(
    gridOverlay: GridOverlayType,
    showLevelOverlay: Boolean,
    isEisActive: Boolean,
    isHorizonLockActive: Boolean,
    eisCropMarginPercent: Int,
    telemetryFlow: StateFlow<TelemetryState>,
    focusReticle: FocusReticleState,
    detectedFacesFlow: StateFlow<List<DetectedFaceBox>>? = null,
    showFaceBoxes: Boolean = false,
    modifier: Modifier = Modifier
) {
    // Collect into State WITHOUT delegating (`by`) so reading `.value` inside
    // Canvas only triggers lightweight draw invalidation — NEVER recomposition!
    val telemetryState = telemetryFlow.collectAsStateWithLifecycle()
    val facesState = detectedFacesFlow?.collectAsStateWithLifecycle()

    Box(modifier = modifier.fillMaxSize()) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height

            val gridColor = CrispOffWhite.copy(alpha = 0.28f)
            when (gridOverlay) {
                GridOverlayType.THIRDS -> {
                    drawLine(gridColor, Offset(w / 3f, 0f), Offset(w / 3f, h), strokeWidth = 1.dp.toPx())
                    drawLine(gridColor, Offset(2f * w / 3f, 0f), Offset(2f * w / 3f, h), strokeWidth = 1.dp.toPx())
                    drawLine(gridColor, Offset(0f, h / 3f), Offset(w, h / 3f), strokeWidth = 1.dp.toPx())
                    drawLine(gridColor, Offset(0f, 2f * h / 3f), Offset(w, 2f * h / 3f), strokeWidth = 1.dp.toPx())
                }
                GridOverlayType.GOLDEN -> {
                    val phi1 = 0.382f
                    val phi2 = 0.618f
                    drawLine(gridColor, Offset(w * phi1, 0f), Offset(w * phi1, h), strokeWidth = 1.dp.toPx())
                    drawLine(gridColor, Offset(w * phi2, 0f), Offset(w * phi2, h), strokeWidth = 1.dp.toPx())
                    drawLine(gridColor, Offset(0f, h * phi1), Offset(w, h * phi1), strokeWidth = 1.dp.toPx())
                    drawLine(gridColor, Offset(0f, h * phi2), Offset(w, h * phi2), strokeWidth = 1.dp.toPx())
                }
                GridOverlayType.CROSSHAIR -> {
                    val cx = w / 2f
                    val cy = h / 2f
                    val arm = 22.dp.toPx()
                    drawLine(StudioAmber.copy(alpha = 0.55f), Offset(cx - arm, cy), Offset(cx + arm, cy), strokeWidth = 1.2.dp.toPx())
                    drawLine(StudioAmber.copy(alpha = 0.55f), Offset(cx, cy - arm), Offset(cx, cy + arm), strokeWidth = 1.2.dp.toPx())
                }
                GridOverlayType.NONE -> Unit
            }

            // Subtle Horizon Lock / EIS crop margin indicator corners only when Horizon Lock is active
            if (isEisActive && isHorizonLockActive) {
                val insetFrac = (eisCropMarginPercent / 100f) * 0.5f
                val insetX = w * insetFrac
                val insetY = h * insetFrac
                val frameColor = TelemetryEmerald.copy(alpha = 0.55f)
                val cornerLen = 14.dp.toPx()
                val stroke = 1.5.dp.toPx()
                val left = insetX
                val top = insetY
                val right = w - insetX
                val bottom = h - insetY

                drawLine(frameColor, Offset(left, top), Offset(left + cornerLen, top), strokeWidth = stroke)
                drawLine(frameColor, Offset(left, top), Offset(left, top + cornerLen), strokeWidth = stroke)
                drawLine(frameColor, Offset(right, top), Offset(right - cornerLen, top), strokeWidth = stroke)
                drawLine(frameColor, Offset(right, top), Offset(right, top + cornerLen), strokeWidth = stroke)
                drawLine(frameColor, Offset(left, bottom), Offset(left + cornerLen, bottom), strokeWidth = stroke)
                drawLine(frameColor, Offset(left, bottom), Offset(left, bottom - cornerLen), strokeWidth = stroke)
                drawLine(frameColor, Offset(right, bottom), Offset(right - cornerLen, bottom), strokeWidth = stroke)
                drawLine(frameColor, Offset(right, bottom), Offset(right, bottom - cornerLen), strokeWidth = stroke)
            }

            // Hardware Face Detection Corner Brackets (live Camera2 STATISTICS_FACES)
            if (showFaceBoxes && facesState != null) {
                val faces = facesState.value
                val faceStroke = 2.dp.toPx()
                val faceColor = StudioAmber.copy(alpha = 0.92f)
                faces.forEach { face ->
                    val fl = face.left * w
                    val ft = face.top * h
                    val fr = face.right * w
                    val fb = face.bottom * h
                    val bw = fr - fl
                    val bh = fb - ft
                    if (bw > 8f && bh > 8f) {
                        val cl = (minOf(bw, bh) * 0.22f).coerceIn(8.dp.toPx(), 24.dp.toPx())
                        drawRect(
                            color = StudioAmber.copy(alpha = 0.06f),
                            topLeft = Offset(fl, ft),
                            size = Size(bw, bh)
                        )
                        drawLine(faceColor, Offset(fl, ft), Offset(fl + cl, ft), strokeWidth = faceStroke, cap = StrokeCap.Round)
                        drawLine(faceColor, Offset(fl, ft), Offset(fl, ft + cl), strokeWidth = faceStroke, cap = StrokeCap.Round)
                        drawLine(faceColor, Offset(fr, ft), Offset(fr - cl, ft), strokeWidth = faceStroke, cap = StrokeCap.Round)
                        drawLine(faceColor, Offset(fr, ft), Offset(fr, ft + cl), strokeWidth = faceStroke, cap = StrokeCap.Round)
                        drawLine(faceColor, Offset(fl, fb), Offset(fl + cl, fb), strokeWidth = faceStroke, cap = StrokeCap.Round)
                        drawLine(faceColor, Offset(fl, fb), Offset(fl, fb - cl), strokeWidth = faceStroke, cap = StrokeCap.Round)
                        drawLine(faceColor, Offset(fr, fb), Offset(fr - cl, fb), strokeWidth = faceStroke, cap = StrokeCap.Round)
                        drawLine(faceColor, Offset(fr, fb), Offset(fr, fb - cl), strokeWidth = faceStroke, cap = StrokeCap.Round)
                    }
                }
            }

            // Center Spirit Level matching Screenshot 2/7/8
            if (showLevelOverlay) {
                val telemetry = telemetryState.value
                val cx = w / 2f
                val cy = h / 2f
                val levelColor = if (telemetry.isLevelAligned) TelemetryEmerald else CrispOffWhite.copy(alpha = 0.72f)
                val baseColor = CrispOffWhite.copy(alpha = 0.25f)
                val barHalf = 42.dp.toPx()
                val gap = 12.dp.toPx()

                drawLine(baseColor, Offset(cx - barHalf - 16.dp.toPx(), cy), Offset(cx - barHalf + 4.dp.toPx(), cy), strokeWidth = 1.2.dp.toPx())
                drawLine(baseColor, Offset(cx + barHalf - 4.dp.toPx(), cy), Offset(cx + barHalf + 16.dp.toPx(), cy), strokeWidth = 1.2.dp.toPx())

                val rollAngle = if (isHorizonLockActive) 0f else -telemetry.rollDeg.coerceIn(-45f, 45f)
                rotate(degrees = rollAngle, pivot = Offset(cx, cy)) {
                    drawLine(
                        color = levelColor,
                        start = Offset(cx - barHalf, cy),
                        end = Offset(cx - gap, cy),
                        strokeWidth = 1.5.dp.toPx(),
                        cap = StrokeCap.Round
                    )
                    drawLine(
                        color = levelColor,
                        start = Offset(cx + gap, cy),
                        end = Offset(cx + barHalf, cy),
                        strokeWidth = 1.5.dp.toPx(),
                        cap = StrokeCap.Round
                    )
                    drawCircle(
                        color = levelColor,
                        radius = 18.dp.toPx(),
                        center = Offset(cx, cy),
                        style = Stroke(width = 1.2.dp.toPx())
                    )
                }
            }

            // Tap-to-Focus Amber Reticle
            if (focusReticle.visible) {
                val fx = focusReticle.normalizedX * w
                val fy = focusReticle.normalizedY * h
                val boxSize = 58.dp.toPx()
                drawRect(
                    color = StudioAmber,
                    topLeft = Offset(fx - boxSize / 2f, fy - boxSize / 2f),
                    size = Size(boxSize, boxSize),
                    style = Stroke(width = 1.8.dp.toPx())
                )
                drawCircle(
                    color = StudioAmber,
                    radius = 3.dp.toPx(),
                    center = Offset(fx, fy)
                )
            }
        }
    }
}
