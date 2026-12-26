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

        // Album Detail: top 0%..37.2% (stageFraction*0.62) keeps full clarity, solid by stageFraction*1.02
        val clearStop = albumSpec.centerStops[1]
        val solidStop = albumSpec.centerStops[albumSpec.centerStops.lastIndex - 1]
        assertEquals(0.60f * 0.62f, clearStop.fraction, 1e-4f)
        assertEquals(0f, clearStop.color.alpha, 1e-4f)
        assertEquals(0.60f * 1.02f, solidStop.fraction, 1e-4f)
        assertEquals(1f, solidStop.color.alpha, 1e-4f)
        assertFalse(albumSpec.isLightBackdrop)
        assertEquals(Color.White, albumSpec.primaryInk)

        // Now Playing on pure-white cover: gentle hue-matched top scrim (peak <= 0.20) clearing by 20%,
        // continuous melt through 88%..100% with visibly lighter bottom anchor than achromatic AlbumDetail.
        assertTrue(playerSpec.topScrimStops.isNotEmpty())
        assertTrue(playerSpec.topScrimStops.first().color.alpha in 0.15f..0.22f)
        assertEquals(0f, playerSpec.topScrimStops.last().color.alpha, 1e-4f)

        val albumBottomTone = HctColorMath.argbToHct(albumSpec.stableBackdropColor.toArgb()).tone
        val playerBottomTone = HctColorMath.argbToHct(playerSpec.bottomAnchorColor.toArgb()).tone
        assertTrue("Achromatic AlbumDetail tone ($albumBottomTone) must stay in 17.5..22.5", albumBottomTone in 17.0..23.0)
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
    fun `top status bar scrim stays off on low-medium covers and stage fraction unifies 1_1 to 3_4`() {
        val darkScrim = AnimatedArtworkEdgeSampler.computeTopStatusBarScrimPeakAlpha(0.10f)
        val midScrim = AnimatedArtworkEdgeSampler.computeTopStatusBarScrimPeakAlpha(0.60f)
        val thresholdScrim = AnimatedArtworkEdgeSampler.computeTopStatusBarScrimPeakAlpha(0.78f)
        val brightScrim = AnimatedArtworkEdgeSampler.computeTopStatusBarScrimPeakAlpha(0.89f)
        val whiteScrim = AnimatedArtworkEdgeSampler.computeTopStatusBarScrimPeakAlpha(1.00f)

        assertEquals(0f, darkScrim, 1e-4f)
        assertEquals(0f, midScrim, 1e-4f)
        assertEquals(0f, thresholdScrim, 1e-4f)
        assertTrue("Very bright cover (>0.78) gets gentle top scrim ($brightScrim)", brightScrim in 0.05f..0.15f)
        assertTrue("Pure white cover peaks <= 0.22 ($whiteScrim)", whiteScrim in 0.16f..0.22f)

        // Low/medium cover produces empty Now Playing topScrimStops (no dark bar at top)
        val darkSample = AnimatedArtworkEdgeSampler.sampleEdges(solidPixels(32, 32, 0xFF284C72.toInt()), 32, 32)
        assertTrue(AnimatedArtworkEdgeSampler.buildNowPlayingMeltSpec(darkSample).topScrimStops.isEmpty())

        // 1080x2400 phone viewport (aspect = 0.45): 1:1 square unifies to 3:4 full-bleed stage (0.60)
        val albumSquare = AnimatedArtworkEdgeSampler.computeVideoStageHeightFraction(1.0f, 0.45f, isNowPlaying = false)
        val albumTall = AnimatedArtworkEdgeSampler.computeVideoStageHeightFraction(0.75f, 0.45f, isNowPlaying = false)
        val albumVeryTallViewport = AnimatedArtworkEdgeSampler.computeVideoStageHeightFraction(1.0f, 0.42f, isNowPlaying = false)
        val playerSquare = AnimatedArtworkEdgeSampler.computeVideoStageHeightFraction(1.0f, 0.45f, isNowPlaying = true)
        val playerTall = AnimatedArtworkEdgeSampler.computeVideoStageHeightFraction(0.75f, 0.45f, isNowPlaying = true)

        assertEquals(0.60f, albumSquare, 1e-3f)
        assertEquals(0.60f, albumTall, 1e-3f)
        assertEquals(0.56f, albumVeryTallViewport, 1e-3f)
        assertEquals(0.504f, playerSquare, 1e-3f)
        assertEquals(0.60f, playerTall, 1e-3f)
    }

    @Test
    fun `buildAlbumStops anchors dynamically to stageFraction and adaptive tone keeps WCAG contrast`() {
        val skyBlue = Color(0xFF70B5E8)
        val stops50 = AnimatedArtworkEdgeSampler.buildAlbumStops(skyBlue, stageFraction = 0.50f)
        val stops60 = AnimatedArtworkEdgeSampler.buildAlbumStops(skyBlue, stageFraction = 0.60f)

        assertEquals(0.50f * 0.62f, stops50[1].fraction, 1e-4f)
        assertEquals(0.50f * 1.02f, stops50[stops50.lastIndex - 1].fraction, 1e-4f)
        assertEquals(0.60f * 0.62f, stops60[1].fraction, 1e-4f)
        assertEquals(0.60f * 1.02f, stops60[stops60.lastIndex - 1].fraction, 1e-4f)
        for (i in 1 until stops50.size) {
            assertTrue("Stops must be strictly non-decreasing", stops50[i].fraction >= stops50[i - 1].fraction)
            assertTrue("Alpha must be monotonically non-decreasing", stops50[i].color.alpha >= stops50[i - 1].color.alpha)
        }

        // Bright colorful cover lifts adaptive tone to atmospheric ~28..38 while keeping WCAG >= 4.5:1
        val brightBlueSample = AnimatedArtworkEdgeSampler.sampleEdges(solidPixels(64, 64, 0xFF70B5E8.toInt()), 64, 64)
        val brightOrangeSample = AnimatedArtworkEdgeSampler.sampleEdges(solidPixels(64, 64, 0xFFF28B44.toInt()), 64, 64)
        val darkSample = AnimatedArtworkEdgeSampler.sampleEdges(solidPixels(64, 64, 0xFF15171A.toInt()), 64, 64)

        val brightBlueSpec = AnimatedArtworkEdgeSampler.buildAlbumDetailMeltSpec(brightBlueSample)
        val brightOrangeSpec = AnimatedArtworkEdgeSampler.buildAlbumDetailMeltSpec(brightOrangeSample)
        val darkSpec = AnimatedArtworkEdgeSampler.buildAlbumDetailMeltSpec(darkSample)

        val blueTone = HctColorMath.argbToHct(brightBlueSpec.stableBackdropColor.toArgb()).tone
        val orangeTone = HctColorMath.argbToHct(brightOrangeSpec.stableBackdropColor.toArgb()).tone
        val darkTone = HctColorMath.argbToHct(darkSpec.stableBackdropColor.toArgb()).tone

        assertTrue("Bright colorful blue tone ($blueTone) should lift into atmospheric ~28..38", blueTone in 28.0..39.0)
        assertTrue("Bright colorful orange tone ($orangeTone) should lift into atmospheric ~28..38", orangeTone in 28.0..39.0)
        assertTrue("Dark achromatic cover tone ($darkTone) should stay deep (~17.5..22)", darkTone in 17.0..22.5)

        assertTrue(
            "White ink on blue backdrop must keep WCAG >= 4.5:1",
            HctColorMath.contrastRatio(Color.White, brightBlueSpec.stableBackdropColor) >= 4.5,
        )
        assertTrue(
            "White ink on orange backdrop must keep WCAG >= 4.5:1",
            HctColorMath.contrastRatio(Color.White, brightOrangeSpec.stableBackdropColor) >= 4.5,
        )
    }
}
