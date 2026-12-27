package com.routeguard.app.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import com.routeguard.app.R

internal val SignalBlue = Color(0xFF164EC9)
internal val SignalInk = Color(0xFF101E38)
internal val SignalMuted = Color(0xFF455773)
internal val SignalRed = Color(0xFFB42038)
internal val SignalAmber = Color(0xFF894802)

internal val SignalFont = FontFamily(
    Font(R.font.geist_400, FontWeight.Normal),
    Font(R.font.geist_500, FontWeight.Medium),
    Font(R.font.geist_600, FontWeight.SemiBold),
    Font(R.font.geist_700, FontWeight.Bold),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFFADC7FF),
    onPrimary = Color(0xFF062C78),
    primaryContainer = Color(0xFF163C85),
    onPrimaryContainer = Color(0xFFE5EEFF),
    secondary = Color(0xFFB7C9EA),
    secondaryContainer = Color(0xFF254575),
    onSecondaryContainer = Color(0xFFE1EBFF),
    background = Color(0xFF0B1629),
    surface = SignalInk,
    surfaceContainerHighest = Color(0xFF203351),
    error = Color(0xFFFFB2BB),
)

private val LightColors = lightColorScheme(
    primary = SignalBlue,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFDCE8FF),
    onPrimaryContainer = SignalInk,
    secondary = SignalMuted,
    secondaryContainer = Color(0xFFDEE9FF),
    onSecondaryContainer = Color(0xFF103893),
    background = Color(0xFFF5F8FF),
    onBackground = SignalInk,
    surface = Color.White,
    onSurface = SignalInk,
    surfaceContainerHighest = Color(0xFFE9F0FC),
    error = SignalRed,
)

@Composable
fun RouteGuardTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = if (isSystemInDarkTheme()) DarkColors else LightColors, content = content)
}
