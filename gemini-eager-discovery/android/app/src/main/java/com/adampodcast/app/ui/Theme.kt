package com.adampodcast.app.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val AccentAmber = Color(0xFFF59E0B)
val AccentAmberDark = Color(0xFFD97706)
val BgDark = Color(0xFF101418)
val SurfaceDark = Color(0xFF1A2128)
val SurfaceAlt = Color(0xFF232C35)
val TextPrimary = Color(0xFFEEF2F5)
val TextSecondary = Color(0xFF9DB0C2)
val PositiveGreen = Color(0xFF22C55E)
val NegativeRed = Color(0xFFEF4444)

private val AppDarkColors = darkColorScheme(
    primary = AccentAmber,
    onPrimary = Color(0xFF111111),
    secondary = Color(0xFF38BDF8),
    onSecondary = Color(0xFF0A141C),
    background = BgDark,
    onBackground = TextPrimary,
    surface = SurfaceDark,
    onSurface = TextPrimary,
    surfaceVariant = SurfaceAlt,
    onSurfaceVariant = TextSecondary
)

@Composable
fun AdamPodcastTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = AppDarkColors,
        content = content
    )
}
