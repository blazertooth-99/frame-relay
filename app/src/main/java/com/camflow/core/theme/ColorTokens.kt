package com.camflow.core.theme

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color

enum class AppThemeMode {
    INDOOR_STUDIO,
    OUTDOOR_DAYLIGHT,
    NIGHT_DARKROOM,
}

@Immutable
data class CamFlowColors(
    val mode: AppThemeMode,
    val isDark: Boolean,
    val bgCanvas: Color,
    val bgSurface: Color,
    val bgSurfaceSubtle: Color,
    val borderDefault: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val accentPrimary: Color,
    val statusSuccess: Color,
    val statusWarning: Color,
    val statusError: Color,
    val statusInfo: Color,
    val storageUploaded: Color = statusSuccess,
    val storageKept: Color = statusInfo,
    val storagePending: Color = statusWarning,
    val storageTrash: Color = statusError,
    val qrBackground: Color = QR_QUIET_ZONE_WHITE,
    val qrForeground: Color = QR_MODULE_BLACK,
) {
    companion object {
        val QR_QUIET_ZONE_WHITE: Color = Color(0xFFFFFFFF)
        val QR_MODULE_BLACK: Color = Color(0xFF09090B)
    }
}

val IndoorStudioColors = CamFlowColors(
    mode = AppThemeMode.INDOOR_STUDIO,
    isDark = true,
    bgCanvas = Color(0xFF18181B),
    bgSurface = Color(0xFF222226),
    bgSurfaceSubtle = Color(0xFF2C2C32),
    borderDefault = Color(0xFF35353D),
    textPrimary = Color(0xFFF4F4F5),
    textSecondary = Color(0xFFA1A1AA),
    accentPrimary = Color(0xFFFF6B2B),
    statusSuccess = Color(0xFF22C55E),
    statusWarning = Color(0xFFF59E0B),
    statusError = Color(0xFFEF4444),
    statusInfo = Color(0xFF38BDF8),
)

val OutdoorDaylightColors = CamFlowColors(
    mode = AppThemeMode.OUTDOOR_DAYLIGHT,
    isDark = false,
    bgCanvas = Color(0xFFF5F5F2),
    bgSurface = Color(0xFFFFFFFF),
    bgSurfaceSubtle = Color(0xFFE8E8E3),
    borderDefault = Color(0xFFBDBDB5),
    textPrimary = Color(0xFF09090B),
    textSecondary = Color(0xFF47474F),
    accentPrimary = Color(0xFFD9480F),
    statusSuccess = Color(0xFF15803D),
    statusWarning = Color(0xFFB45309),
    statusError = Color(0xFFB91C1C),
    statusInfo = Color(0xFF0369A1),
)

val NightDarkroomColors = CamFlowColors(
    mode = AppThemeMode.NIGHT_DARKROOM,
    isDark = true,
    bgCanvas = Color(0xFF000000),
    bgSurface = Color(0xFF0F0D0D),
    bgSurfaceSubtle = Color(0xFF1A1515),
    borderDefault = Color(0xFF2B2121),
    textPrimary = Color(0xFFE6C9B8),
    textSecondary = Color(0xFF9E7D70),
    accentPrimary = Color(0xFFDC2626),
    statusSuccess = Color(0xFF16A34A),
    statusWarning = Color(0xFFD97706),
    statusError = Color(0xFFF87171),
    statusInfo = Color(0xFFEA580C),
)

fun camFlowColorsFor(mode: AppThemeMode): CamFlowColors = when (mode) {
    AppThemeMode.INDOOR_STUDIO -> IndoorStudioColors
    AppThemeMode.OUTDOOR_DAYLIGHT -> OutdoorDaylightColors
    AppThemeMode.NIGHT_DARKROOM -> NightDarkroomColors
}
