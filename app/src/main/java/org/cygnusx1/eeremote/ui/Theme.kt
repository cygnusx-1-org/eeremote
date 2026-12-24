package org.cygnusx1.eeremote.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

// Electric Eel's blue and gold
private val DarkColors = darkColorScheme(
    primary = Color(0xFF29B6FF), onPrimary = Color(0xFF00233A), primaryContainer = Color(0xFF0B4A74), onPrimaryContainer = Color(0xFFD3EDFF),
    secondary = Color(0xFFFFB300), onSecondary = Color(0xFF3A2600), secondaryContainer = Color(0xFF5B4000), onSecondaryContainer = Color(0xFFFFE2A8),
    background = Color(0xFF080D1A), onBackground = Color(0xFFE2E7F3), surface = Color(0xFF080D1A), onSurface = Color(0xFFE2E7F3),
    surfaceContainer = Color(0xFF141B2D), surfaceContainerHigh = Color(0xFF1B2439), surfaceContainerHighest = Color(0xFF28334D),
    surfaceContainerLow = Color(0xFF0F1524), onSurfaceVariant = Color(0xFFA9B4CC), outline = Color(0xFF5A6785), outlineVariant = Color(0xFF2F3B57),
)

private val LightColors = lightColorScheme(
    primary = Color(0xFF00629B), onPrimary = Color.White, primaryContainer = Color(0xFFCDE8FF), onPrimaryContainer = Color(0xFF001E33),
    secondary = Color(0xFF7C5800), onSecondary = Color.White, secondaryContainer = Color(0xFFFFDEA2), onSecondaryContainer = Color(0xFF271900),
    background = Color(0xFFF6F8FD), onBackground = Color(0xFF161B26), surface = Color(0xFFF6F8FD), onSurface = Color(0xFF161B26),
    surfaceContainer = Color(0xFFE6EBF5), surfaceContainerHigh = Color(0xFFDDE3EF), surfaceContainerHighest = Color(0xFFCBD4E5),
    surfaceContainerLow = Color(0xFFEEF2FA), onSurfaceVariant = Color(0xFF465067), outline = Color(0xFF76819A), outlineVariant = Color(0xFFC2CADB),
)

@Composable
fun RemoteTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = if (isSystemInDarkTheme()) DarkColors else LightColors, content = content)
}
