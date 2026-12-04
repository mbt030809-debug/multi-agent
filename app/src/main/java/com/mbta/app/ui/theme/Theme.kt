package com.mbta.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import com.mbta.app.model.AppThemeMode

// SEED Design 토큰 계층(bg-layer-default → floating → fill, semantic contrast)을 반영한 네이비 메인 테마
private val DarkColorScheme = darkColorScheme(
    primary = Color(0xFF5B9BFF),
    onPrimary = Color(0xFF081226),
    primaryContainer = Color(0xFF1B3159),
    onPrimaryContainer = Color(0xFFEAF2FF),
    secondary = Color(0xFF7CC4FA),
    onSecondary = Color(0xFF081226),
    background = Color(0xFF0B1220),
    onBackground = Color(0xFFEDF3FC),
    surface = Color(0xFF111B2E),
    onSurface = Color(0xFFEDF3FC),
    surfaceVariant = Color(0xFF1A2740),
    onSurfaceVariant = Color(0xFFA8B9D6),
    outline = Color(0xFF2B3E5E),
    error = Color(0xFFF87171),
    errorContainer = Color(0xFF4A1D24)
)

private val LightColorScheme = lightColorScheme(
    primary = Color(0xFF163A70),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFD6E4FA),
    onPrimaryContainer = Color(0xFF0D254A),
    secondary = Color(0xFF2B5B9E),
    onSecondary = Color(0xFFFFFFFF),
    background = Color(0xFFF4F7FC),
    onBackground = Color(0xFF101E36),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF101E36),
    surfaceVariant = Color(0xFFE6EDF7),
    onSurfaceVariant = Color(0xFF4E6282),
    outline = Color(0xFFC3D0E5),
    error = Color(0xFFDC2626),
    errorContainer = Color(0xFFFEE2E2)
)

@Composable
fun MbtATheme(
    themeMode: AppThemeMode = AppThemeMode.DARK,
    content: @Composable () -> Unit
) {
    val useDark = when (themeMode) {
        AppThemeMode.DARK -> true
        AppThemeMode.LIGHT -> false
        AppThemeMode.SYSTEM -> isSystemInDarkTheme()
    }

    MaterialTheme(
        colorScheme = if (useDark) DarkColorScheme else LightColorScheme,
        content = content
    )
}
