package com.cobrakeys.app.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val Green = Color(0xFF2EE66B)
val Gold = Color(0xFFF5D547)
val Background = Color(0xFF0A0F0C)
val Card = Color(0xFF121A15)

private val scheme = darkColorScheme(
    primary = Green,
    onPrimary = Color(0xFF03210E),
    primaryContainer = Color(0xFF17432A),
    onPrimaryContainer = Color(0xFFCFF7DD),
    secondary = Gold,
    onSecondary = Color(0xFF2B2400),
    background = Background,
    onBackground = Color(0xFFE6F0EA),
    surface = Background,
    onSurface = Color(0xFFE6F0EA),
    surfaceVariant = Card,
    onSurfaceVariant = Color(0xFF9DB5A8),
    surfaceContainer = Card,
    surfaceContainerHigh = Color(0xFF18221C),
    surfaceContainerHighest = Color(0xFF1E2A23),
    surfaceContainerLow = Card,
    outline = Color(0xFF3A4C42),
    outlineVariant = Color(0xFF24332B),
    error = Color(0xFFE5484D),
)

@Composable
fun CobraTheme(content: @Composable () -> Unit) = MaterialTheme(colorScheme = scheme, content = content)
