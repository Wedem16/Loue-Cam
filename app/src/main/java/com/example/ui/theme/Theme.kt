package com.example.ui.theme

import android.app.Activity
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat

private val OpticDarkColorScheme = darkColorScheme(
    primary = StudioAmber,
    onPrimary = ObsidianCanvas,
    primaryContainer = DeepAmberContainer,
    onPrimaryContainer = WarmAmberGlow,
    secondary = TelemetryEmerald,
    onSecondary = ObsidianCanvas,
    tertiary = RecordCrimson,
    onTertiary = CrispOffWhite,
    tertiaryContainer = DeepCrimsonContainer,
    onTertiaryContainer = CrispOffWhite,
    background = ObsidianCanvas,
    onBackground = CrispOffWhite,
    surface = SettingsCardSurface,
    onSurface = CrispOffWhite,
    surfaceVariant = GraphiteSurface,
    onSurfaceVariant = MutedSlate,
    outline = SlateBorder,
    error = RecordCrimson,
    onError = CrispOffWhite
)

@Composable
fun Optic600Theme(
    content: @Composable () -> Unit
) {
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window
            if (window != null) {
                WindowCompat.getInsetsController(window, view).apply {
                    isAppearanceLightStatusBars = false
                    isAppearanceLightNavigationBars = false
                }
            }
        }
    }

    MaterialTheme(
        colorScheme = OpticDarkColorScheme,
        typography = OpticTypography,
        content = content
    )
}
