package com.amplayer.navidrome.core.designsystem.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.amplayer.navidrome.core.designsystem.DesignSystemContract
import com.amplayer.navidrome.core.designsystem.components.amBottomChromeHeight
import kotlin.math.pow
import kotlin.math.roundToInt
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

    @Test
    fun `calibrated light contrast tokens preserve brandPrimary, glass borders, onArtwork, and dark palettes`() {
        assertEquals(Color(DesignSystemContract.BRAND_RED_LIGHT_HEX), AmLightColors.brandPrimary)
        assertEquals(Color(DesignSystemContract.BRAND_RED_DARK_HEX), AmDarkColors.brandPrimary)
        assertEquals(Color(DesignSystemContract.BRAND_RED_DARK_HEX), AmOledBlackColors.brandPrimary)

        assertEquals(Color(0xFFCC1429), AmLightColors.brandText)
        assertEquals(Color(0xFFFB5C74), AmDarkColors.brandText)
        assertEquals(Color(0xFFFB5C74), AmOledBlackColors.brandText)

        assertEquals(0xBD3C3C43.toInt(), AmLightColors.labelSecondary.toArgb())
        assertEquals(Color(0xFFD70015), AmLightColors.destructive)

        // Protected Light hairline/border/on-artwork tokens remain unchanged.
        assertEquals(Color(0xFF3C3C43).copy(alpha = 0.29f), AmLightColors.separatorHairline)
        assertEquals(Color.Black.copy(alpha = 0.08f), AmLightColors.glassBorderHighlight)
        assertEquals(Color.Black.copy(alpha = 0.08f), AmLightColors.artworkBorder)
        assertEquals(Color.White.copy(alpha = 0.96f), AmLightColors.onArtworkPrimary)
        assertEquals(Color.White.copy(alpha = 0.58f), AmLightColors.onArtworkSecondary)

        // Existing Dark and OLED palettes remain completely untouched.
        assertEquals(Color(0xFFEBEBF5).copy(alpha = 0.60f), AmDarkColors.labelSecondary)
        assertEquals(Color(0xFFFF453A), AmDarkColors.destructive)
        assertEquals(Color(0xFF545458).copy(alpha = 0.60f), AmDarkColors.separatorHairline)
        assertEquals(Color.White.copy(alpha = 0.14f), AmDarkColors.glassBorderHighlight)
        assertEquals(Color.White.copy(alpha = 0.12f), AmDarkColors.artworkBorder)
        assertEquals(Color.White.copy(alpha = 0.96f), AmDarkColors.onArtworkPrimary)
        assertEquals(Color.White.copy(alpha = 0.58f), AmDarkColors.onArtworkSecondary)

        assertEquals(Color(0xFFEBEBF5).copy(alpha = 0.58f), AmOledBlackColors.labelSecondary)
        assertEquals(Color(0xFFFF453A), AmOledBlackColors.destructive)
        assertEquals(Color(0xFF38383C).copy(alpha = 0.55f), AmOledBlackColors.separatorHairline)
        assertEquals(Color.White.copy(alpha = 0.12f), AmOledBlackColors.glassBorderHighlight)
        assertEquals(Color.White.copy(alpha = 0.12f), AmOledBlackColors.artworkBorder)
        assertEquals(Color.White.copy(alpha = 0.96f), AmOledBlackColors.onArtworkPrimary)
        assertEquals(Color.White.copy(alpha = 0.58f), AmOledBlackColors.onArtworkSecondary)
    }

    @Test
    fun `wcag srgb relative luminance contrast ratio meets AA across Light, Dark, and OLED`() {
        // Sanity check contrast math against WCAG reference endpoints.
        assertEquals(21.0, wcagContrastRatio(Color.Black, Color.White), 1e-6)
        assertEquals(1.0, wcagContrastRatio(Color.White, Color.White), 1e-6)

        val palettes = listOf(
            "Light" to AmLightColors,
            "Dark" to AmDarkColors,
            "OLED" to AmOledBlackColors,
        )

        for ((name, colors) in palettes) {
            val secondaryOnCard = wcagContrastRatio(colors.labelSecondary, colors.surfaceCard)
            val secondaryOnGrouped = wcagContrastRatio(colors.labelSecondary, colors.bgGroupedPrimary)
            assertTrue(
                "$name labelSecondary on surfaceCard expected >= 4.5:1, got ${"%.2f".format(secondaryOnCard)}:1",
                secondaryOnCard >= WCAG_AA_NORMAL_TEXT,
            )
            assertTrue(
                "$name labelSecondary on bgGroupedPrimary expected >= 4.5:1, got ${"%.2f".format(secondaryOnGrouped)}:1",
                secondaryOnGrouped >= WCAG_AA_NORMAL_TEXT,
            )

            val brandTextOnCard = wcagContrastRatio(colors.brandText, colors.surfaceCard)
            val brandTextOnGrouped = wcagContrastRatio(colors.brandText, colors.bgGroupedPrimary)
            val brandContainerOnCanvas = compositeOverOpaque8Bit(colors.brandContainer, colors.bgCanvas)
            val brandTextOnContainer = wcagContrastRatio(colors.brandText, brandContainerOnCanvas)
            assertTrue(
                "$name brandText on surfaceCard expected >= 4.5:1, got ${"%.2f".format(brandTextOnCard)}:1",
                brandTextOnCard >= WCAG_AA_NORMAL_TEXT,
            )
            assertTrue(
                "$name brandText on bgGroupedPrimary expected >= 4.5:1, got ${"%.2f".format(brandTextOnGrouped)}:1",
                brandTextOnGrouped >= WCAG_AA_NORMAL_TEXT,
            )
            assertTrue(
                "$name brandText on brandContainer expected >= 4.5:1, got ${"%.2f".format(brandTextOnContainer)}:1",
                brandTextOnContainer >= WCAG_AA_NORMAL_TEXT,
            )

            val destructiveOnCard = wcagContrastRatio(colors.destructive, colors.surfaceCard)
            val destructiveOnGrouped = wcagContrastRatio(colors.destructive, colors.bgGroupedPrimary)
            assertTrue(
                "$name destructive on surfaceCard expected >= 4.5:1, got ${"%.2f".format(destructiveOnCard)}:1",
                destructiveOnCard >= WCAG_AA_NORMAL_TEXT,
            )
            assertTrue(
                "$name destructive on bgGroupedPrimary expected >= 4.5:1, got ${"%.2f".format(destructiveOnGrouped)}:1",
                destructiveOnGrouped >= WCAG_AA_NORMAL_TEXT,
            )
        }
    }

    private companion object {
        const val WCAG_AA_NORMAL_TEXT: Double = 4.5

        fun compositeOverOpaque8Bit(foreground: Color, opaqueBackground: Color): Color {
            val bgArgb = opaqueBackground.toArgb()
            require(((bgArgb ushr 24) and 0xFF) == 0xFF) {
                "Background must be opaque 8-bit sRGB"
            }
            val fgArgb = foreground.toArgb()
            val alpha = ((fgArgb ushr 24) and 0xFF) / 255.0
            val fgR = (fgArgb ushr 16) and 0xFF
            val fgG = (fgArgb ushr 8) and 0xFF
            val fgB = fgArgb and 0xFF
            val bgR = (bgArgb ushr 16) and 0xFF
            val bgG = (bgArgb ushr 8) and 0xFF
            val bgB = bgArgb and 0xFF
            val r = (fgR * alpha + bgR * (1.0 - alpha)).roundToInt().coerceIn(0, 255)
            val g = (fgG * alpha + bgG * (1.0 - alpha)).roundToInt().coerceIn(0, 255)
            val b = (fgB * alpha + bgB * (1.0 - alpha)).roundToInt().coerceIn(0, 255)
            return Color(red = r, green = g, blue = b, alpha = 0xFF)
        }

        fun wcagContrastRatio(foreground: Color, opaqueBackground: Color): Double {
            val effectiveFg = compositeOverOpaque8Bit(foreground, opaqueBackground)
            val l1 = relativeLuminance8Bit(effectiveFg)
            val l2 = relativeLuminance8Bit(opaqueBackground)
            val lighter = maxOf(l1, l2)
            val darker = minOf(l1, l2)
            return (lighter + 0.05) / (darker + 0.05)
        }

        fun relativeLuminance8Bit(opaqueColor: Color): Double {
            val argb = opaqueColor.toArgb()
            val r = srgbChannelToLinear((argb ushr 16) and 0xFF)
            val g = srgbChannelToLinear((argb ushr 8) and 0xFF)
            val b = srgbChannelToLinear(argb and 0xFF)
            return 0.2126 * r + 0.7152 * g + 0.0722 * b
        }

        fun srgbChannelToLinear(channel8Bit: Int): Double {
            val c = channel8Bit / 255.0
            return if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
        }
    }
}
