package com.camflow.core.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

val LocalCamFlowColors = staticCompositionLocalOf<CamFlowColors> {
    IndoorStudioColors
}

object CamFlowThemeTokens {
    val colors: CamFlowColors
        @Composable
        @ReadOnlyComposable
        get() = LocalCamFlowColors.current
}

private fun CamFlowColors.toMaterialColorScheme(): ColorScheme {
    val onAccent = Color(0xFFFFFFFF)
    return if (isDark) {
        darkColorScheme(
            primary = accentPrimary,
            onPrimary = onAccent,
            secondary = statusInfo,
            onSecondary = bgCanvas,
            background = bgCanvas,
            onBackground = textPrimary,
            surface = bgSurface,
            onSurface = textPrimary,
            surfaceVariant = bgSurfaceSubtle,
            onSurfaceVariant = textSecondary,
            outline = borderDefault,
            error = statusError,
            onError = Color(0xFFFFFFFF),
        )
    } else {
        lightColorScheme(
            primary = accentPrimary,
            onPrimary = onAccent,
            secondary = statusInfo,
            onSecondary = Color(0xFFFFFFFF),
            background = bgCanvas,
            onBackground = textPrimary,
            surface = bgSurface,
            onSurface = textPrimary,
            surfaceVariant = bgSurfaceSubtle,
            onSurfaceVariant = textSecondary,
            outline = borderDefault,
            error = statusError,
            onError = Color(0xFFFFFFFF),
        )
    }
}

@Composable
fun CamFlowTheme(
    themeMode: AppThemeMode = AppThemeMode.INDOOR_STUDIO,
    content: @Composable () -> Unit,
) {
    val camFlowColors = camFlowColorsFor(themeMode)
    CompositionLocalProvider(LocalCamFlowColors provides camFlowColors) {
        MaterialTheme(
            colorScheme = camFlowColors.toMaterialColorScheme(),
            typography = CamFlowTypography,
            content = content,
        )
    }
}
