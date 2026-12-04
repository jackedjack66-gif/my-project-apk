package com.nexchat.app.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val LightColors = lightColorScheme(
    primary = Color(0xFF2E4BC7),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFDDE3FF),
    onPrimaryContainer = Color(0xFF0B1B5E),
    secondary = Color(0xFF1B7F79),
    secondaryContainer = Color(0xFFCDEFEA),
    onSecondaryContainer = Color(0xFF00201E),
    background = Color(0xFFF4F6F9),
    surface = Color(0xFFFFFFFF),
    surfaceVariant = Color(0xFFE6EAF0),
    onSurfaceVariant = Color(0xFF434B58),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFFA9B9FF),
    onPrimary = Color(0xFF0E1E6B),
    primaryContainer = Color(0xFF2A3A8C),
    onPrimaryContainer = Color(0xFFDDE3FF),
    secondary = Color(0xFF7FD6CE),
    secondaryContainer = Color(0xFF0B4A46),
    onSecondaryContainer = Color(0xFFCDEFEA),
    background = Color(0xFF12161E),
    surface = Color(0xFF181D27),
    surfaceVariant = Color(0xFF262D3A),
    onSurfaceVariant = Color(0xFFC3CAD6),
)

@Composable
fun NexTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (isSystemInDarkTheme()) DarkColors else LightColors,
        content = content
    )
}
