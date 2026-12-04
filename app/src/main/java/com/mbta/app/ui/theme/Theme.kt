package com.mbta.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import com.mbta.app.model.AppThemeMode

// 눈이 편안하고 시인성 높은 네이비 · 베이지 테마 (다크: 딥 네이비 + 웜 베이지 / 라이트: 웜 베이지 + 딥 네이비)
private val DarkColorScheme = darkColorScheme(
    primary = Color(0xFFE6D5B8),
    onPrimary = Color(0xFF132036),
    primaryContainer = Color(0xFF24385A),
    onPrimaryContainer = Color(0xFFF6EFE2),
    secondary = Color(0xFFC9B79C),
    onSecondary = Color(0xFF132036),
    background = Color(0xFF0E1624),
    onBackground = Color(0xFFF2ECE1),
    surface = Color(0xFF152033),
    onSurface = Color(0xFFF2ECE1),
    surfaceVariant = Color(0xFF1E2C44),
    onSurfaceVariant = Color(0xFFB9B4A8),
    outline = Color(0xFF314360),
    error = Color(0xFFF08A7E),
    errorContainer = Color(0xFF4A2328)
)

private val LightColorScheme = lightColorScheme(
    primary = Color(0xFF1B355B),
    onPrimary = Color(0xFFFAF7F0),
    primaryContainer = Color(0xFFDCE4F0),
    onPrimaryContainer = Color(0xFF122645),
    secondary = Color(0xFF3A5478),
    onSecondary = Color(0xFFFAF7F0),
    background = Color(0xFFF5F0E6),
    onBackground = Color(0xFF182438),
    surface = Color(0xFFFAF7F0),
    onSurface = Color(0xFF182438),
    surfaceVariant = Color(0xFFEAE2D3),
    onSurfaceVariant = Color(0xFF556073),
    outline = Color(0xFFD2C8B6),
    error = Color(0xFFC94A4A),
    errorContainer = Color(0xFFF9DFDD)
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
