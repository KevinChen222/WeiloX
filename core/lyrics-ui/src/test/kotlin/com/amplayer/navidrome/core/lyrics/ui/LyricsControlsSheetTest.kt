package com.amplayer.navidrome.core.lyrics.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.core.designsystem.theme.AmShapes
import com.amplayer.navidrome.core.designsystem.theme.amConcentricInnerRadius
import com.amplayer.navidrome.core.liquidglass.tuning.LiquidGlassFaceRecipe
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
        assertEquals(0f, computeLyricsControlsSheetAlpha(progress = 0.001f), 1e-4f)
        assertEquals(1f, computeLyricsControlsSheetAlpha(progress = 0.5f), 1e-4f)
        assertEquals(1f, computeLyricsControlsSheetAlpha(progress = 1.2f), 1e-4f)

        assertFalse(shouldSampleLyricsControlsBackdrop(progress = 0f))
        assertFalse(shouldSampleLyricsControlsBackdrop(progress = 0.001f))
        assertFalse(shouldSampleLyricsControlsBackdrop(progress = 0.01f))
        assertFalse(shouldSampleLyricsControlsBackdrop(progress = Float.NaN))
        assertTrue(shouldSampleLyricsControlsBackdrop(progress = 0.05f))
        assertTrue(shouldSampleLyricsControlsBackdrop(progress = 1f))

        assertTrue(computeLyricsControlsSheetScale(progress = Float.NaN, closing = false).isFinite())
        assertEquals(0f, computeLyricsControlsSheetAlpha(progress = Float.NaN), 1e-4f)
    }

    @Test
    fun `zero opacity boundary stays completely clean with zero rim fill scrim or sampling`() {
        val boundaryInputs = listOf(Float.NaN, Float.NEGATIVE_INFINITY, -0.5f, 0f, 0.0005f, 0.001f, 0.01f)
        for (p in boundaryInputs) {
            val frame = computeLyricsControlsSheetOpticalFrame(p)
            assertEquals("Expected Hidden frame at progress=$p", LyricsControlsSheetOpticalFrame.Hidden, frame)
            assertFalse("Must not sample backdrop at progress=$p", frame.sampleBackdrop)
            assertEquals(0f, frame.liveLayerAlpha, 1e-6f)
            assertEquals(0f, frame.fallbackLayerAlpha, 1e-6f)
            assertEquals(0f, frame.blurWeight, 1e-6f)
            assertEquals(0f, frame.refractionWeight, 1e-6f)
            assertEquals(0f, frame.faceWeight, 1e-6f)
            assertEquals(0f, frame.surfaceFillWeight, 1e-6f)
            assertEquals(0f, frame.rimAlpha, 1e-6f)
            assertEquals(0f, frame.contentAlpha, 1e-6f)
            assertEquals(0f, frame.scrimAlphaFraction, 1e-6f)
        }
    }

    @Test
    fun `mid transition optical ramp eliminates unblurred sharp bleed while content is visible`() {
        // Early feather frames keep content hidden so no sheet text collides with emerging glass.
        val earlyFrame = computeLyricsControlsSheetOpticalFrame(0.08f)
        assertTrue(earlyFrame.sampleBackdrop)
        assertTrue(earlyFrame.liveLayerAlpha in 0.1f..0.99f)
        assertEquals(0f, earlyFrame.contentAlpha, 1e-6f)

        // By progress = 0.12f, the live backdrop layer is fully opaque (zero raw sharp bleed-through).
        for (step in 12..100) {
            val p = step / 100f
            val frame = computeLyricsControlsSheetOpticalFrame(p)
            assertTrue("Backdrop must stay active at p=$p", frame.sampleBackdrop)
            assertEquals("Live layer must stay fully opaque (zero unblurred bleed) at p=$p", 1f, frame.liveLayerAlpha, 1e-6f)
            if (frame.contentAlpha > 0f) {
                assertEquals("Fallback layer must be solid before content appears at p=$p", 1f, frame.fallbackLayerAlpha, 1e-6f)
                assertTrue("Backdrop blur must already soften lyrics (>= 0.75) before content appears at p=$p", frame.blurWeight >= 0.75f)
                assertTrue("Surface dark veil must already obscure background (>= 0.70) at p=$p", frame.surfaceFillWeight >= 0.70f)
            }
        }

        // Mid-transition points (0.42f open n=52 and 0.56f close f8) have full blur and full live opacity.
        val midOpen = computeLyricsControlsSheetOpticalFrame(0.42f)
        assertEquals(1f, midOpen.liveLayerAlpha, 1e-6f)
        assertEquals(1f, midOpen.blurWeight, 1e-4f)
        assertTrue(midOpen.contentAlpha in 0.1f..0.4f)

        val midClose = computeLyricsControlsSheetOpticalFrame(0.56f)
        assertEquals(1f, midClose.liveLayerAlpha, 1e-6f)
        assertEquals(1f, midClose.blurWeight, 1e-6f)
        assertEquals(1f, midClose.surfaceFillWeight, 1e-6f)

        // Monotonicity across 0..1 guarantees C0-continuous reversal with zero 1-frame jump.
        var prev = computeLyricsControlsSheetOpticalFrame(0f)
        for (i in 1..100) {
            val curr = computeLyricsControlsSheetOpticalFrame(i / 100f)
            assertTrue(curr.liveLayerAlpha >= prev.liveLayerAlpha)
            assertTrue(curr.fallbackLayerAlpha >= prev.fallbackLayerAlpha)
            assertTrue(curr.blurWeight >= prev.blurWeight)
            assertTrue(curr.refractionWeight >= prev.refractionWeight)
            assertTrue(curr.faceWeight >= prev.faceWeight)
            assertTrue(curr.surfaceFillWeight >= prev.surfaceFillWeight)
            assertTrue(curr.rimAlpha >= prev.rimAlpha)
            assertTrue(curr.contentAlpha >= prev.contentAlpha)
            assertTrue(curr.scrimAlphaFraction >= prev.scrimAlphaFraction)
            prev = curr
        }
    }

    @Test
    fun `quantized blur radius and vibrancy face recipe scale cleanly without boundary pops`() {
        assertEquals(8.dp, resolveLyricsControlsSheetBlurDp(LiquidOpticsPresets.Default.surfaceDefault.blurRadius, LiquidOpticsPresets.Default.contextMenuPanel.blurRadius))
        assertEquals(18.dp, resolveLyricsControlsSheetBlurDp(LiquidOpticsPresets.TintedDefault.surfaceDefault.blurRadius, LiquidOpticsPresets.TintedDefault.contextMenuPanel.blurRadius))

        assertEquals(0f, quantizeLyricsSheetBlurPx(maxBlurPx = 28f, blurWeight = 0f), 1e-6f)
        assertEquals(0f, quantizeLyricsSheetBlurPx(maxBlurPx = 28f, blurWeight = 0.001f), 1e-6f)
        assertEquals(0f, quantizeLyricsSheetBlurPx(maxBlurPx = Float.NaN, blurWeight = 0.5f), 1e-6f)
        assertEquals(14f, quantizeLyricsSheetBlurPx(maxBlurPx = 28f, blurWeight = 0.5f), 1e-6f)
        assertEquals(28f, quantizeLyricsSheetBlurPx(maxBlurPx = 28f, blurWeight = 1f), 1e-6f)
        // Small blur ceilings (< quantization step) must clamp cleanly without throwing.
        assertEquals(1.5f, quantizeLyricsSheetBlurPx(maxBlurPx = 1.5f, blurWeight = 0.5f), 1e-6f)

        val target = LiquidGlassFaceRecipe.DarkLarge
        assertEquals(LiquidGlassFaceRecipe.Disabled, computeLyricsControlsSheetFaceRecipe(target, faceWeight = 0f, applyVibrancy = true))
        assertEquals(LiquidGlassFaceRecipe.Disabled, computeLyricsControlsSheetFaceRecipe(target, faceWeight = 0.5f, applyVibrancy = false))
        val midFace = computeLyricsControlsSheetFaceRecipe(target, faceWeight = 0.5f, applyVibrancy = true)
        assertTrue(midFace.enabled)
        assertEquals(target.faceFillAlpha * 0.5f, midFace.faceFillAlpha, 0.02f)
        assertEquals(target, computeLyricsControlsSheetFaceRecipe(target, faceWeight = 1f, applyVibrancy = true))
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
