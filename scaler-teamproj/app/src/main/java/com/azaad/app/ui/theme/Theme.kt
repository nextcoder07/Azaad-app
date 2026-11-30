package com.azaad.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import com.azaad.app.data.preferences.AppThemeMode

data class AzaadSemanticColors(
    val success: Color,
    val warning: Color,
    val border: Color,
)

val LocalAzaadColors = staticCompositionLocalOf {
    AzaadSemanticColors(
        success = LightSuccess,
        warning = LightWarning,
        border = LightBorder,
    )
}

private val LightColorScheme = lightColorScheme(
    primary = LightPrimary,
    onPrimary = Color.White,
    primaryContainer = LightPrimaryContainer,
    onPrimaryContainer = LightTextPrimary,
    background = LightBackground,
    onBackground = LightTextPrimary,
    surface = LightSurface,
    onSurface = LightTextPrimary,
    surfaceVariant = LightBackground,
    onSurfaceVariant = LightTextSecondary,
    outline = LightBorder,
    error = LightError,
    onError = Color.White,
)

private val DarkColorScheme = darkColorScheme(
    primary = DarkPrimary,
    onPrimary = DarkBackground,
    primaryContainer = DarkPrimaryContainer,
    onPrimaryContainer = DarkTextPrimary,
    background = DarkBackground,
    onBackground = DarkTextPrimary,
    surface = DarkSurface,
    onSurface = DarkTextPrimary,
    surfaceVariant = DarkBackground,
    onSurfaceVariant = DarkTextSecondary,
    outline = DarkBorder,
    error = DarkError,
    onError = DarkBackground,
)

@Composable
fun AzaadTheme(
    themeMode: AppThemeMode = AppThemeMode.SYSTEM,
    content: @Composable () -> Unit,
) {
    val isDark = when (themeMode) {
        AppThemeMode.SYSTEM -> isSystemInDarkTheme()
        AppThemeMode.LIGHT -> false
        AppThemeMode.DARK -> true
    }
    val colors = if (isDark) DarkColorScheme else LightColorScheme
    val semanticColors = if (isDark) {
        AzaadSemanticColors(success = DarkSuccess, warning = DarkWarning, border = DarkBorder)
    } else {
        AzaadSemanticColors(success = LightSuccess, warning = LightWarning, border = LightBorder)
    }

    CompositionLocalProvider(LocalAzaadColors provides semanticColors) {
        MaterialTheme(
            colorScheme = colors,
            typography = AzaadTypography,
            content = content,
        )
    }
}
