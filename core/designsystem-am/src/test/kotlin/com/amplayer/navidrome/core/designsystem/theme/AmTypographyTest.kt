package com.amplayer.navidrome.core.designsystem.theme

import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import org.junit.Assert.assertEquals
import org.junit.Test

class AmTypographyTest {

    @Test
    fun `createAmTypography defaults cleanly to FontFamily Default across all 11 styles`() {
        val typography = createAmTypography()

        assertEquals(DefaultAmTypography, typography)
        val allStyles = typography.allElevenStyles()
        assertEquals(11, allStyles.size)
        allStyles.forEach { style ->
            assertEquals(FontFamily.Default, style.fontFamily)
        }
    }

    @Test
    fun `createAmTypography applies custom FontFamily to all 11 styles while preserving metrics`() {
        val customFamily = FontFamily.Serif
        val typography = createAmTypography(customFamily)

        typography.allElevenStyles().forEach { style ->
            assertEquals(customFamily, style.fontFamily)
        }

        // Verify weights, sizes, line heights, and letter spacing remain intact.
        assertEquals(DefaultAmTypography.largeTitle.fontWeight, typography.largeTitle.fontWeight)
        assertEquals(DefaultAmTypography.largeTitle.fontSize, typography.largeTitle.fontSize)
        assertEquals(DefaultAmTypography.largeTitle.lineHeight, typography.largeTitle.lineHeight)
        assertEquals(DefaultAmTypography.largeTitle.letterSpacing, typography.largeTitle.letterSpacing)

        assertEquals(FontWeight.SemiBold, typography.headline.fontWeight)
        assertEquals(17.sp, typography.headline.fontSize)
        assertEquals(FontWeight.Normal, typography.body.fontWeight)
        assertEquals(16.sp, typography.body.fontSize)
        assertEquals(FontWeight.Bold, typography.lyricsMain.fontWeight)
        assertEquals(28.sp, typography.lyricsMain.fontSize)
    }

    @Test
    fun `tabularNumbers preserves active custom fontFamily alongside tnum feature`() {
        val customFamily = FontFamily.Monospace
        val typography = createAmTypography(customFamily)

        val tabularCaption = typography.caption1.tabularNumbers
        assertEquals(customFamily, tabularCaption.fontFamily)
        assertEquals("tnum", tabularCaption.fontFeatureSettings)
    }

    @Test
    fun `toMaterial3Typography propagates custom fontFamily to every Material 3 slot`() {
        val customFamily = FontFamily.Cursive
        val m3 = createAmTypography(customFamily).toMaterial3Typography()

        val allM3Styles = listOf(
            m3.displayLarge,
            m3.displayMedium,
            m3.displaySmall,
            m3.headlineLarge,
            m3.headlineMedium,
            m3.headlineSmall,
            m3.titleLarge,
            m3.titleMedium,
            m3.titleSmall,
            m3.bodyLarge,
            m3.bodyMedium,
            m3.bodySmall,
            m3.labelLarge,
            m3.labelMedium,
            m3.labelSmall,
        )
        allM3Styles.forEach { style ->
            assertEquals(customFamily, style.fontFamily)
        }
    }

    private fun AmTypography.allElevenStyles() = listOf(
        largeTitle,
        navInlineTitle,
        title1,
        title2,
        title3,
        headline,
        body,
        subhead,
        caption1,
        badgeMicro,
        lyricsMain,
    )
}
