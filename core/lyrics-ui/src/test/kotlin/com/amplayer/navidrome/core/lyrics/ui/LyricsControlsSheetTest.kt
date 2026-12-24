package com.amplayer.navidrome.core.lyrics.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.core.designsystem.theme.AmShapes
import com.amplayer.navidrome.core.designsystem.theme.amConcentricInnerRadius
import com.amplayer.navidrome.core.liquidglass.tuning.LiquidOpticsPresets
import kotlin.math.max
import kotlin.math.min
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricsControlsSheetTest {

    @Test
    fun `lyrics controls sheet uses dark readable live and static fallback fills`() {
        val liveFill = LyricsControlsSheetColors.resolveFillColor(isLiveGlass = true)
        val fallbackFill = LyricsControlsSheetColors.resolveFillColor(isLiveGlass = false)

        assertEquals(Color(0xFF1A1A20).copy(alpha = 0.48f), liveFill)
        assertEquals(Color(0xFF1A1A20).copy(alpha = 0.86f), fallbackFill)
        assertTrue(fallbackFill.alpha > liveFill.alpha)

        // Over mid-tone artwork (#808080), dark live fill keeps white sheet text clearly legible
        val liveOverMidArtwork = alphaBlendOver(liveFill, Color(0xFF808080))
        assertTrue(
            "Expected live WCAG contrast >= 4.5:1 over mid artwork, got ${wcagContrast(Color.White, liveOverMidArtwork)}",
            wcagContrast(Color.White, liveOverMidArtwork) >= 4.5f,
        )

        // Even over pure white artwork, sheet scrim + dark live fill exceeds WCAG AA 4.5:1
        val liveWithScrimOverWhite = alphaBlendOver(
            liveFill,
            alphaBlendOver(LyricsControlsSheetColors.ScrimColor, Color.White),
        )
        assertTrue(
            "Expected live+scrim WCAG contrast >= 4.5:1 over white, got ${wcagContrast(Color.White, liveWithScrimOverWhite)}",
            wcagContrast(Color.White, liveWithScrimOverWhite) >= 4.5f,
        )

        // Over pure white artwork on API 29-32 static fallback (no blur), fallback fill preserves high contrast
        val fallbackOverWhite = alphaBlendOver(fallbackFill, Color.White)
        assertTrue(
            "Expected static fallback WCAG contrast >= 10:1 over white, got ${wcagContrast(Color.White, fallbackOverWhite)}",
            wcagContrast(Color.White, fallbackOverWhite) >= 10.0f,
        )
    }

    @Test
    fun `lyrics sheet and button optics presets match Clear default and Tinted regular vs on-artwork blur`() {
        assertEquals(6.dp, LiquidOpticsPresets.Default.surfaceDefault.blurRadius)
        assertEquals(2.dp, LiquidOpticsPresets.Default.onArtworkButton.blurRadius)
        assertEquals(14.dp, LiquidOpticsPresets.TintedDefault.surfaceDefault.blurRadius)
        assertEquals(6.dp, LiquidOpticsPresets.TintedDefault.onArtworkButton.blurRadius)
    }

    @Test
    fun `lyrics controls sheet corners align to FloatingSheetCard and concentric inner actions`() {
        assertEquals(AmShapes.FloatingSheetCardRadius, LyricsControlsSheetTokens.CardCornerRadius)
        assertEquals(26.dp, LyricsControlsSheetTokens.CardCornerRadius)
        assertEquals(
            amConcentricInnerRadius(
                outer = AmShapes.FloatingSheetCardRadius,
                inset = LyricsControlsSheetTokens.ContentPaddingVertical,
            ),
            LyricsControlsSheetTokens.ActionButtonCornerRadius,
        )
        assertEquals(12.dp, LyricsControlsSheetTokens.ActionButtonCornerRadius)
    }

    @Test
    fun `lyrics controls sheet open and close transforms stay continuous and gate backdrop sampling`() {
        assertEquals(0.92f, computeLyricsControlsSheetScale(progress = 0f, closing = false), 1e-4f)
        assertEquals(0.96f, computeLyricsControlsSheetScale(progress = 0.5f, closing = false), 1e-4f)
        assertEquals(1f, computeLyricsControlsSheetScale(progress = 1f, closing = false), 1e-4f)
        assertEquals(0.94f, computeLyricsControlsSheetScale(progress = 0f, closing = true), 1e-4f)
        assertEquals(0.97f, computeLyricsControlsSheetScale(progress = 0.5f, closing = true), 1e-4f)

        assertEquals(0f, computeLyricsControlsSheetAlpha(progress = 0f), 1e-4f)
        assertEquals(0.5f, computeLyricsControlsSheetAlpha(progress = 0.5f), 1e-4f)
        assertEquals(1f, computeLyricsControlsSheetAlpha(progress = 1.2f), 1e-4f)

        assertFalse(shouldSampleLyricsControlsBackdrop(progress = 0f))
        assertFalse(shouldSampleLyricsControlsBackdrop(progress = 0.01f))
        assertFalse(shouldSampleLyricsControlsBackdrop(progress = Float.NaN))
        assertTrue(shouldSampleLyricsControlsBackdrop(progress = 0.05f))
        assertTrue(shouldSampleLyricsControlsBackdrop(progress = 1f))

        assertTrue(computeLyricsControlsSheetScale(progress = Float.NaN, closing = false).isFinite())
        assertEquals(0f, computeLyricsControlsSheetAlpha(progress = Float.NaN), 1e-4f)
    }

    private fun alphaBlendOver(foreground: Color, background: Color): Color {
        val a = foreground.alpha.coerceIn(0f, 1f)
        val inv = 1f - a
        return Color(
            red = (foreground.red * a + background.red * inv).coerceIn(0f, 1f),
            green = (foreground.green * a + background.green * inv).coerceIn(0f, 1f),
            blue = (foreground.blue * a + background.blue * inv).coerceIn(0f, 1f),
            alpha = 1f,
        )
    }

    private fun wcagContrast(c1: Color, c2: Color): Float {
        val l1 = c1.luminance()
        val l2 = c2.luminance()
        val hi = max(l1, l2)
        val lo = min(l1, l2)
        return (hi + 0.05f) / (lo + 0.05f)
    }
}
