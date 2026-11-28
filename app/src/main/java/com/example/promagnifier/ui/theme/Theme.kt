package com.example.promagnifier.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val MagnifierYellow = Color(0xFFFFD600)
val MagnifierCyan = Color(0xFF4DD0E1)
val ControlBackground = Color(0xCC000000)

private val colors = darkColorScheme(
    primary = MagnifierYellow,
    onPrimary = Color.Black,
    primaryContainer = Color(0xFF3A3000),
    onPrimaryContainer = MagnifierYellow,
    secondary = MagnifierCyan,
    onSecondary = Color.Black,
    secondaryContainer = Color(0xFF0E3A40),
    onSecondaryContainer = Color.White,
    background = Color.Black,
    onBackground = Color.White,
    surface = Color(0xFF121212),
    onSurface = Color.White,
    surfaceVariant = Color(0xFF2A2A2A),
    onSurfaceVariant = Color(0xFFE0E0E0),
    surfaceContainerLow = Color(0xFF161616),
    surfaceContainer = Color(0xFF1C1C1C),
    surfaceContainerHigh = Color(0xFF242424),
    outline = Color(0xFF9E9E9E),
    error = Color(0xFFFF6E6E),
)

@Composable
fun ProMagnifierTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = colors, typography = Typography(), content = content)
}
