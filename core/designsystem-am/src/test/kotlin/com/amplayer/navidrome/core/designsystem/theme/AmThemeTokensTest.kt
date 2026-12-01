package com.amplayer.navidrome.core.designsystem.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.amplayer.navidrome.core.designsystem.components.amBottomChromeHeight
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AmThemeTokensTest {

    @Test
    fun `three-tier color palettes match Apple Music UI spec tokens`() {
        assertFalse(AmLightColors.isDark)
        assertFalse(AmLightColors.isOled)
        assertEquals(Color(0xFFFA233B), AmLightColors.brandPrimary)
        assertEquals(Color(0xFFFFFFFF), AmLightColors.bgCanvas)
        assertEquals(Color(0xFFF2F2F7), AmLightColors.bgGroupedPrimary)
        assertEquals(Color(0xFFFFFFFF), AmLightColors.surfaceCard)
        assertEquals(Color(0xFFF2F2F7), AmLightColors.surfaceElevated)
        assertEquals(Color(0xFF000000), AmLightColors.labelPrimary)

        assertTrue(AmDarkColors.isDark)
        assertFalse(AmDarkColors.isOled)
        assertEquals(Color(0xFFFB5C74), AmDarkColors.brandPrimary)
        assertEquals(Color(0xFF000000), AmDarkColors.bgCanvas)
        assertEquals(Color(0xFF1C1C1E), AmDarkColors.surfaceCard)
        assertEquals(Color(0xFF2C2C2E), AmDarkColors.surfaceElevated)
        assertEquals(Color(0xFFFFFFFF), AmDarkColors.labelPrimary)

        assertTrue(AmOledBlackColors.isDark)
        assertTrue(AmOledBlackColors.isOled)
        assertEquals(Color(0xFFFB5C74), AmOledBlackColors.brandPrimary)
        assertEquals(Color(0xFF000000), AmOledBlackColors.bgCanvas)
        assertEquals(Color(0xFF0C0C0E), AmOledBlackColors.surfaceCard)
        assertEquals(Color(0xFF16161A), AmOledBlackColors.surfaceElevated)
    }

    @Test
    fun `amColorsFor resolves SYSTEM, LIGHT, DARK, and OLED_BLACK accurately`() {
        assertEquals(AmLightColors, amColorsFor(AmThemeMode.SYSTEM, systemInDarkTheme = false))
        assertEquals(AmDarkColors, amColorsFor(AmThemeMode.SYSTEM, systemInDarkTheme = true))
        assertEquals(AmLightColors, amColorsFor(AmThemeMode.LIGHT, systemInDarkTheme = true))
        assertEquals(AmDarkColors, amColorsFor(AmThemeMode.DARK, systemInDarkTheme = false))
        assertEquals(AmOledBlackColors, amColorsFor(AmThemeMode.OLED_BLACK, systemInDarkTheme = false))
    }

    @Test
    fun `typography ramp covers all 11 steps and tabularNumbers sets tnum`() {
        val t = DefaultAmTypography
        assertEquals(34.sp, t.largeTitle.fontSize)
        assertEquals(FontWeight.Bold, t.largeTitle.fontWeight)
        assertEquals(17.sp, t.navInlineTitle.fontSize)
        assertEquals(FontWeight.SemiBold, t.navInlineTitle.fontWeight)
        assertEquals(28.sp, t.title1.fontSize)
        assertEquals(22.sp, t.title2.fontSize)
        assertEquals(20.sp, t.title3.fontSize)
        assertEquals(17.sp, t.headline.fontSize)
        assertEquals(16.sp, t.body.fontSize)
        assertEquals(14.sp, t.subhead.fontSize)
        assertEquals(12.sp, t.caption1.fontSize)
        assertEquals(10.sp, t.badgeMicro.fontSize)
        assertEquals(28.sp, t.lyricsMain.fontSize)

        assertEquals("tnum", t.caption1.tabularNumbers.fontFeatureSettings)
        assertEquals("tnum", t.body.tabularNumbers.fontFeatureSettings)
    }

    @Test
    fun `bottom chrome clearance accounts for MiniPlayer and navigation bar insets`() {
        val withoutMini = amBottomChromeHeight(showMiniPlayer = false, navigationBarBottom = 24.dp)
        val withMini = amBottomChromeHeight(showMiniPlayer = true, navigationBarBottom = 24.dp)

        assertEquals(100.dp, withoutMini)
        assertEquals(151.dp, withMini)
        assertTrue(withMini > withoutMini)
    }
}
