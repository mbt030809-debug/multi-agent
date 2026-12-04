package com.mbta.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import com.mbta.app.model.AppThemeMode

// 눈이 편안한 베이지 · 브라운 테마 (블루라이트를 줄인 에스프레소 브라운 & 웜 베이지)
private val DarkColorScheme = darkColorScheme(
    primary = Color(0xFFDFC5A4),
    onPrimary = Color(0xFF1E1712),
    primaryContainer = Color(0xFF3D3127),
    onPrimaryContainer = Color(0xFFF3E8D8),
    secondary = Color(0xFFC4A484),
    onSecondary = Color(0xFF1E1712),
    background = Color(0xFF1A1512),
    onBackground = Color(0xFFEDE3D5),
    surface = Color(0xFF231D19),
    onSurface = Color(0xFFEDE3D5),
    surfaceVariant = Color(0xFF2E2620),
    onSurfaceVariant = Color(0xFFB5A695),
    outline = Color(0xFF473B31),
    error = Color(0xFFE58A7B),
    errorContainer = Color(0xFF4A2622)
)

private val LightColorScheme = lightColorScheme(
    primary = Color(0xFF5C3D2E),
    onPrimary = Color(0xFFFAF6EE),
    primaryContainer = Color(0xFFE2D2BE),
    onPrimaryContainer = Color(0xFF3A2419),
    secondary = Color(0xFF8C6A52),
    onSecondary = Color(0xFFFAF6EE),
    background = Color(0xFFF4EDE2),
    onBackground = Color(0xFF2A201A),
    surface = Color(0xFFFAF6EE),
    onSurface = Color(0xFF2A201A),
    surfaceVariant = Color(0xFFEAE0D0),
    onSurfaceVariant = Color(0xFF6B5B4E),
    outline = Color(0xFFCFC2B0),
    error = Color(0xFFB84A39),
    errorContainer = Color(0xFFF7DFDA)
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
