package com.amplayer.navidrome.core.designsystem.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AnimatedArtworkEdgeSamplerTest {

    private fun solidPixels(width: Int, height: Int, argb: Int): IntArray =
        IntArray(width * height) { argb }

    @Test
    fun `pure white cover preserves white seam edges and yields distinct F000 vs F340 melt curves`() {
        val pixels = solidPixels(64, 64, 0xFFFFFFFF.toInt())
        val sample = AnimatedArtworkEdgeSampler.sampleEdges(pixels, 64, 64)

        assertTrue(sample.isAchromatic)
        assertFalse(sample.hasHorizontalHueSplit)
        assertTrue("Bottom edge of white cover must stay bright (not muddy gray)", sample.bottomLuminance > 0.90f)

        val albumSpec = AnimatedArtworkEdgeSampler.buildAlbumDetailMeltSpec(sample)
        val playerSpec = AnimatedArtworkEdgeSampler.buildNowPlayingMeltSpec(sample)

        // F000: top 0%..35% keeps full clarity, 65%..100% stabilizes into deep charcoal (~#292929)
        assertEquals(0f, albumSpec.centerStops.first { it.fraction == 0.35f }.color.alpha, 1e-4f)
        assertEquals(1f, albumSpec.centerStops.first { it.fraction == 0.65f }.color.alpha, 1e-4f)
        assertFalse(albumSpec.isLightBackdrop)
        assertEquals(Color.White, albumSpec.primaryInk)

        // F340: soft top scrim at 0% clearing by 18%, feet at 45% remain bright/lightly veiled,
        // continuous melt through 88%..100% with visibly lighter bottom anchor than F000.
        assertTrue(playerSpec.topScrimStops.first().color.alpha > 0.25f)
        assertEquals(0f, playerSpec.topScrimStops.last().color.alpha, 1e-4f)
        val albumAt45 = albumSpec.centerStops.first { it.fraction == 0.45f }.color.alpha
        val playerAt45 = playerSpec.centerStops.first { it.fraction == 0.45f }.color.alpha
        assertTrue("AlbumDetail must darken much earlier at 45% ($albumAt45) than NowPlaying ($playerAt45)", albumAt45 > playerAt45 + 0.2f)

        val albumBottomTone = HctColorMath.argbToHct(albumSpec.stableBackdropColor.toArgb()).tone
        val playerBottomTone = HctColorMath.argbToHct(playerSpec.bottomAnchorColor.toArgb()).tone
        assertTrue("NowPlaying bottom tone ($playerBottomTone) must be brighter than AlbumDetail ($albumBottomTone)", playerBottomTone > albumBottomTone + 10.0)
    }

    @Test
    fun `high-contrast white background with dark center subject avoids muddy gray seam halo`() {
        val w = 64
        val h = 64
        val pixels = IntArray(w * h) { idx ->
            val x = idx % w
            val y = idx / w
            // Large dark center subject (x in 14..50, y in 14..50) surrounded by pure white background
            if (x in 14..50 && y in 14..50) 0xFF141414.toInt() else 0xFFFFFFFF.toInt()
        }
        val sample = AnimatedArtworkEdgeSampler.sampleEdges(pixels, w, h)

        assertTrue("Seam strips must sample white surround rather than dark center subject", sample.bottomLuminance > 0.85f)
        assertTrue(HctColorMath.relativeLuminance(sample.leftEdgeColor) > 0.85)
        assertTrue(HctColorMath.relativeLuminance(sample.rightEdgeColor) > 0.85)
        assertTrue(sample.isAchromatic)
    }

    @Test
    fun `pure dark cover is NOT falsely stripped by letterbox detector`() {
        val pixels = solidPixels(64, 64, 0xFF060606.toInt())
        val bounds = AnimatedArtworkEdgeSampler.detectContentBounds(pixels, 64, 64)

        assertEquals(0, bounds.left)
        assertEquals(0, bounds.top)
        assertEquals(64, bounds.right)
        assertEquals(64, bounds.bottom)
    }

    @Test
    fun `black letterbox bars and transparent margins are trimmed to effective artwork bounds`() {
        val w = 64
        val h = 64
        val pixels = IntArray(w * h) { idx ->
            val x = idx % w
            val y = idx / w
            when {
                y < 8 || y >= 56 -> 0xFF000000.toInt() // Top & bottom black letterbox bars
                x < 6 || x >= 58 -> 0x00000000 // Left & right transparent margins
                else -> 0xFF2B6CB0.toInt() // Real blue artwork inside
            }
        }
        val bounds = AnimatedArtworkEdgeSampler.detectContentBounds(pixels, w, h)
        assertEquals(6, bounds.left)
        assertEquals(8, bounds.top)
        assertEquals(58, bounds.right)
        assertEquals(56, bounds.bottom)

        val sample = AnimatedArtworkEdgeSampler.sampleEdges(pixels, w, h)
        assertFalse("Trimmed blue artwork must not be misclassified as achromatic black", sample.isAchromatic)
        val blueHct = HctColorMath.argbToHct(sample.bottomEdgeColor.toArgb())
        assertTrue("Expected blue hue in [220, 290], got ${blueHct.hue}", blueHct.hue in 220.0..290.0)
    }

    @Test
    fun `colorful left-warm right-cool split-tone cover preserves horizontal hue difference`() {
        val w = 64
        val h = 64
        val pixels = IntArray(w * h) { idx ->
            val x = idx % w
            if (x < w / 2) 0xFFE86A2C.toInt() else 0xFF1F7AE0.toInt()
        }
        val sample = AnimatedArtworkEdgeSampler.sampleEdges(pixels, w, h)

        assertFalse(sample.isAchromatic)
        assertTrue("Split-tone cover must detect horizontal hue split", sample.hasHorizontalHueSplit)

        val albumSpec = AnimatedArtworkEdgeSampler.buildAlbumDetailMeltSpec(sample)
        val playerSpec = AnimatedArtworkEdgeSampler.buildNowPlayingMeltSpec(sample)
        assertTrue(albumSpec.hasHorizontalHueSplit)
        assertTrue(playerSpec.hasHorizontalHueSplit)

        val leftHue = HctColorMath.argbToHct(albumSpec.leftSideStops.last().color.toArgb()).hue
        val rightHue = HctColorMath.argbToHct(albumSpec.rightSideStops.last().color.toArgb()).hue
        assertTrue(
            "Left warm ($leftHue) and right cool ($rightHue) hues must remain distinct",
            HctColorMath.hueDistance(leftHue, rightHue) >= 40.0,
        )
    }

    @Test
    fun `temporal tone smoother filters single-frame highlight spike but tracks sustained scene shift`() {
        val smoother = EdgeToneTemporalSmoother(sustainedFramesRequired = 3, followStepFraction = 0.5f)
        val darkBlue = Color(0xFF1B3A6B)
        val brightFlash = Color(0xFFFDFDFD)
        val warmRed = Color(0xFF9E2A2B)

        val initial = smoother.update(darkBlue)
        assertEquals(darkBlue, initial)

        // Single-frame flash spike must be ignored (returns settled color unchanged)
        val afterSpike = smoother.update(brightFlash)
        assertEquals(darkBlue, afterSpike)

        // Returning to base tone resets pending counter
        val backToBase = smoother.update(darkBlue)
        assertEquals(darkBlue, backToBase)

        // Sustained shift across 3 consecutive frames begins smoothly following warmRed
        assertEquals(darkBlue, smoother.update(warmRed))
        assertEquals(darkBlue, smoother.update(warmRed))
        val shifted = smoother.update(warmRed)
        assertTrue("Sustained shift must move red channel toward warmRed", shifted.red > darkBlue.red + 0.1f)
    }

    @Test
    fun `top status bar scrim boosts over pure white covers and stage fraction preserves aspect ratio`() {
        val darkScrim = AnimatedArtworkEdgeSampler.computeTopStatusBarScrimPeakAlpha(0.10f)
        val midScrim = AnimatedArtworkEdgeSampler.computeTopStatusBarScrimPeakAlpha(0.60f)
        val whiteScrim = AnimatedArtworkEdgeSampler.computeTopStatusBarScrimPeakAlpha(1.00f)

        assertEquals(0.28f, darkScrim, 1e-4f)
        assertEquals(0.28f, midScrim, 1e-4f)
        assertEquals(0.36f, whiteScrim, 1e-4f)
        assertTrue("White cover top scrim must exceed baseline", whiteScrim > darkScrim)

        // 1080x2400 phone viewport (aspect = 0.45): 1:1 square vs 3:4 tall video stage fractions
        val albumSquare = AnimatedArtworkEdgeSampler.computeVideoStageHeightFraction(1.0f, 0.45f, isNowPlaying = false)
        val albumTall = AnimatedArtworkEdgeSampler.computeVideoStageHeightFraction(0.75f, 0.45f, isNowPlaying = false)
        val playerSquare = AnimatedArtworkEdgeSampler.computeVideoStageHeightFraction(1.0f, 0.45f, isNowPlaying = true)
        val playerTall = AnimatedArtworkEdgeSampler.computeVideoStageHeightFraction(0.75f, 0.45f, isNowPlaying = true)

        assertEquals(0.45f, albumSquare, 1e-3f)
        assertEquals(0.60f, albumTall, 1e-3f)
        assertEquals(0.504f, playerSquare, 1e-3f)
        assertEquals(0.60f, playerTall, 1e-3f)
    }
}
