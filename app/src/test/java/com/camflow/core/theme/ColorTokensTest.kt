package com.camflow.core.theme

import androidx.compose.ui.graphics.Color
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ColorTokensTest {

    @Test
    fun `indoor studio palette matches locked SKILL tokens`() {
        val c = camFlowColorsFor(AppThemeMode.INDOOR_STUDIO)
        assertTrue(c.isDark)
        assertEquals(Color(0xFF18181B), c.bgCanvas)
        assertEquals(Color(0xFF222226), c.bgSurface)
        assertEquals(Color(0xFF2C2C32), c.bgSurfaceSubtle)
        assertEquals(Color(0xFF35353D), c.borderDefault)
        assertEquals(Color(0xFFF4F4F5), c.textPrimary)
        assertEquals(Color(0xFFA1A1AA), c.textSecondary)
        assertEquals(Color(0xFFFF6B2B), c.accentPrimary)
        assertEquals(Color(0xFF22C55E), c.statusSuccess)
        assertEquals(Color(0xFFF59E0B), c.statusWarning)
        assertEquals(Color(0xFFEF4444), c.statusError)
        assertEquals(Color(0xFF38BDF8), c.statusInfo)
    }

    @Test
    fun `outdoor daylight palette matches locked WCAG AAA SKILL tokens`() {
        val c = camFlowColorsFor(AppThemeMode.OUTDOOR_DAYLIGHT)
        assertFalse(c.isDark)
        assertEquals(Color(0xFFF5F5F2), c.bgCanvas)
        assertEquals(Color(0xFFFFFFFF), c.bgSurface)
        assertEquals(Color(0xFFE8E8E3), c.bgSurfaceSubtle)
        assertEquals(Color(0xFFBDBDB5), c.borderDefault)
        assertEquals(Color(0xFF09090B), c.textPrimary)
        assertEquals(Color(0xFF47474F), c.textSecondary)
        assertEquals(Color(0xFFD9480F), c.accentPrimary)
        assertEquals(Color(0xFF15803D), c.statusSuccess)
        assertEquals(Color(0xFFB45309), c.statusWarning)
        assertEquals(Color(0xFFB91C1C), c.statusError)
        assertEquals(Color(0xFF0369A1), c.statusInfo)
    }

    @Test
    fun `night darkroom palette matches locked pure OLED SKILL tokens`() {
        val c = camFlowColorsFor(AppThemeMode.NIGHT_DARKROOM)
        assertTrue(c.isDark)
        assertEquals(Color(0xFF000000), c.bgCanvas)
        assertEquals(Color(0xFF0F0D0D), c.bgSurface)
        assertEquals(Color(0xFF1A1515), c.bgSurfaceSubtle)
        assertEquals(Color(0xFF2B2121), c.borderDefault)
        assertEquals(Color(0xFFE6C9B8), c.textPrimary)
        assertEquals(Color(0xFF9E7D70), c.textSecondary)
        assertEquals(Color(0xFFDC2626), c.accentPrimary)
        assertEquals(Color(0xFF16A34A), c.statusSuccess)
        assertEquals(Color(0xFFD97706), c.statusWarning)
        assertEquals(Color(0xFFF87171), c.statusError)
        assertEquals(Color(0xFFEA580C), c.statusInfo)
    }

    @Test
    fun `qr quiet zone is immutable pure white across all three themes`() {
        for (mode in AppThemeMode.entries) {
            val palette = camFlowColorsFor(mode)
            assertEquals(Color(0xFFFFFFFF), palette.qrBackground, "QR background must be #FFFFFF in $mode")
            assertEquals(Color(0xFF09090B), palette.qrForeground, "QR foreground must be #09090B in $mode")
        }
    }

    @Test
    fun `four segment storage bar colors map to semantic status tokens in all themes`() {
        for (mode in AppThemeMode.entries) {
            val palette = camFlowColorsFor(mode)
            assertEquals(palette.statusSuccess, palette.storageUploaded)
            assertEquals(palette.statusInfo, palette.storageKept)
            assertEquals(palette.statusWarning, palette.storagePending)
            assertEquals(palette.statusError, palette.storageTrash)
        }
    }
}
