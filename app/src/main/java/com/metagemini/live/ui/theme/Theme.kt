package com.metagemini.live.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val DarkPalette = darkColorScheme(
    primary = Color(0xFF60A5FA),
    onPrimary = Color(0xFF061529),
    primaryContainer = Color(0xFF1D4ED8),
    onPrimaryContainer = Color(0xFFDBEAFE),
    secondary = Color(0xFF34D399),
    onSecondary = Color(0xFF052E1C),
    tertiary = Color(0xFFA78BFA),
    background = Color(0xFF090B10),
    onBackground = Color(0xFFF3F4F6),
    surface = Color(0xFF111520),
    onSurface = Color(0xFFF3F4F6),
    surfaceVariant = Color(0xFF1C2333),
    onSurfaceVariant = Color(0xFF9CA3AF),
    error = Color(0xFFF87171),
    onError = Color(0xFF3B0A0A),
)

@Composable
fun MetaGeminiTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = DarkPalette,
        content = content,
    )
}
