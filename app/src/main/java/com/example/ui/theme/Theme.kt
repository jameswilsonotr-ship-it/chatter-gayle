package com.example.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp

private val VoxStudioDarkColorScheme = darkColorScheme(
    primary = NeonCyan,
    onPrimary = ObsidianBg,
    primaryContainer = NeonCyanContainer,
    onPrimaryContainer = NeonCyan,
    secondary = MarmaladeAmber,
    onSecondary = ObsidianBg,
    secondaryContainer = MarmaladeAmberContainer,
    onSecondaryContainer = MarmaladeAmber,
    tertiary = TelemetryEmerald,
    onTertiary = ObsidianBg,
    tertiaryContainer = TelemetryEmeraldContainer,
    onTertiaryContainer = TelemetryEmerald,
    background = ObsidianBg,
    onBackground = TextPrimary,
    surface = ConsoleSurface,
    onSurface = TextPrimary,
    surfaceVariant = ConsoleSurfaceHigh,
    onSurfaceVariant = TextSecondary,
    surfaceContainerLowest = ObsidianBg,
    surfaceContainerLow = ConsoleSurface,
    surfaceContainer = ConsoleSurfaceHigh,
    surfaceContainerHigh = ConsoleSurfaceHighest,
    outline = ConsoleBorderBright,
    outlineVariant = ConsoleBorder,
    error = TelemetryCritical,
    onError = TextPrimary,
    errorContainer = TelemetryCriticalContainer,
    onErrorContainer = TelemetryCritical,
)

private val VoxStudioShapes = Shapes(
    extraSmall = RoundedCornerShape(4.dp),
    small = RoundedCornerShape(6.dp),
    medium = RoundedCornerShape(10.dp),
    large = RoundedCornerShape(14.dp),
    extraLarge = RoundedCornerShape(18.dp),
)

@Composable
fun VoxStudioTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = VoxStudioDarkColorScheme,
        typography = VoxTypography,
        shapes = VoxStudioShapes,
        content = content,
    )
}

@Composable
fun MyApplicationTheme(content: @Composable () -> Unit) {
    VoxStudioTheme(content = content)
}
