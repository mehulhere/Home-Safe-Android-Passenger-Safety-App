package com.routeguard.app.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val DarkColors = darkColorScheme(
    primary = Color(0xFF31E981),
    onPrimary = Color(0xFF00210F),
    secondary = Color(0xFFFFC857),
    background = Color(0xFF07110D),
    surface = Color(0xFF102019),
    error = Color(0xFFFF6B6B),
)

private val LightColors = lightColorScheme(
    primary = Color(0xFF006D3B),
    secondary = Color(0xFF765A00),
    background = Color(0xFFF4FFF7),
    surface = Color.White,
)

@Composable
fun RouteGuardTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = if (isSystemInDarkTheme()) DarkColors else LightColors, content = content)
}

