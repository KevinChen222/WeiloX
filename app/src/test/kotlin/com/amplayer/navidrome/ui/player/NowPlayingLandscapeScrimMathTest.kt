package com.amplayer.navidrome.ui.player

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import com.amplayer.navidrome.core.designsystem.components.AnimatedArtworkTransitionMath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NowPlayingLandscapeScrimMathTest {

    @Test
    fun `inactive or NaN handoff produces zero-overdraw scrim profile`() {
        val zero = NowPlayingLandscapeScrimMath.resolveProfile(backdropLuminance = 0.95f, handoffProgress = 0f)
        assertFalse(zero.isActive)
        assertEquals(0f, zero.topVeilAlpha, 1e-6f)
        assertEquals(0f, zero.bottomPeakAlpha, 1e-6f)
        assertEquals(0f, zero.rightPanelPeakAlpha, 1e-6f)

        val belowThreshold = NowPlayingLandscapeScrimMath.resolveProfile(
            backdropLuminance = 0.95f,
            handoffProgress = AnimatedArtworkTransitionMath.VISIBLE_THRESHOLD,
        )
        assertFalse(belowThreshold.isActive)

        val nan = NowPlayingLandscapeScrimMath.resolveProfile(backdropLuminance = Float.NaN, handoffProgress = Float.NaN)
        assertFalse(nan.isActive)
    }

    @Test
    fun `active bright dynamic artwork scrim maintains WCAG contrast at least 4_5 to 1 for artist and lyrics`() {
        val brightProfile = NowPlayingLandscapeScrimMath.resolveProfile(
            backdropLuminance = 1.0f,
            handoffProgress = 1.0f,
        )
        assertTrue(brightProfile.isActive)

        // Worst-case pure white video frame (#FFFFFF)
        val leftBottomBg = compositeOver(Color.Black.copy(alpha = brightProfile.bottomPeakAlpha), Color.White)
        val artistInkOverLeftBottom = compositeOver(
            Color.White.copy(alpha = NOW_PLAYING_ARTIST_BRIGHT_MAX_ALPHA),
            leftBottomBg,
        )
        val leftArtistContrast = wcagContrastRatio(artistInkOverLeftBottom, leftBottomBg)
        assertTrue(
            "Left-side artist contrast ($leftArtistContrast) must be >= 4.5:1 over bright dynamic artwork",
            leftArtistContrast >= 4.5f,
        )

        // Right-side lyrics pane gets top veil + horizontal right scrim over pure white video
        val rightCombinedAlpha = 1f - (1f - brightProfile.topVeilAlpha) * (1f - brightProfile.rightPanelPeakAlpha)
        val rightPaneBg = compositeOver(Color.Black.copy(alpha = rightCombinedAlpha), Color.White)
        val activeLyricsContrast = wcagContrastRatio(Color.White, rightPaneBg)
        val secondaryLyricsInk = compositeOver(Color.White.copy(alpha = 0.74f), rightPaneBg)
        val secondaryLyricsContrast = wcagContrastRatio(secondaryLyricsInk, rightPaneBg)
        assertTrue(
            "Right-side active lyrics contrast ($activeLyricsContrast) must be >= 4.5:1",
            activeLyricsContrast >= 4.5f,
        )
        assertTrue(
            "Right-side secondary lyrics contrast ($secondaryLyricsContrast) must be >= 4.5:1",
            secondaryLyricsContrast >= 4.5f,
        )
    }

    @Test
    fun `multi-stop S-curve gradients are smooth monotonic and adapt to backdrop luminance`() {
        val darkProfile = NowPlayingLandscapeScrimMath.resolveProfile(backdropLuminance = 0.05f, handoffProgress = 1f)
        val brightProfile = NowPlayingLandscapeScrimMath.resolveProfile(backdropLuminance = 0.90f, handoffProgress = 1f)
        assertTrue(brightProfile.bottomPeakAlpha > darkProfile.bottomPeakAlpha)
        assertTrue(brightProfile.rightPanelPeakAlpha > darkProfile.rightPanelPeakAlpha)

        val vStops = NowPlayingLandscapeScrimMath.buildVerticalScrimStops(brightProfile)
        val hStops = NowPlayingLandscapeScrimMath.buildHorizontalScrimStops(brightProfile)
        assertEquals(9, vStops.size)
        assertEquals(9, hStops.size)

        assertSmoothMonotonicStops(vStops)
        assertSmoothMonotonicStops(hStops)

        // Upper-left artwork zone stays clear of the horizontal right-panel scrim
        assertEquals(0f, hStops[0].second.alpha, 1e-6f)
        assertEquals(0f, hStops[1].second.alpha, 1e-6f)
    }

    private fun assertSmoothMonotonicStops(stops: Array<Pair<Float, Color>>) {
        for (i in 1 until stops.size) {
            assertTrue("Stop positions must increase", stops[i].first > stops[i - 1].first)
            val delta = stops[i].second.alpha - stops[i - 1].second.alpha
            assertTrue("Stop alpha must be non-decreasing (delta=$delta)", delta >= -1e-6f)
            assertTrue("No hard step allowed between adjacent S-curve stops (delta=$delta)", delta <= 0.22f)
        }
    }

    private fun compositeOver(fg: Color, bg: Color): Color {
        val a = fg.alpha.coerceIn(0f, 1f)
        return Color(
            red = fg.red * a + bg.red * (1f - a),
            green = fg.green * a + bg.green * (1f - a),
            blue = fg.blue * a + bg.blue * (1f - a),
            alpha = 1f,
        )
    }

    private fun wcagContrastRatio(c1: Color, c2: Color): Float {
        val l1 = c1.luminance()
        val l2 = c2.luminance()
        val lighter = maxOf(l1, l2)
        val darker = minOf(l1, l2)
        return (lighter + 0.05f) / (darker + 0.05f)
    }
}
