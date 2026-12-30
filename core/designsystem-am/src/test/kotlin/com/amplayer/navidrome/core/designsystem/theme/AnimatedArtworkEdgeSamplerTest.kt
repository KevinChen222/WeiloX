package com.amplayer.navidrome.core.designsystem.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AnimatedArtworkEdgeSamplerTest {

    private fun solidPixels(width: Int, height: Int, argb: Int): IntArray =
        IntArray(width * height) { argb }

    @Test
    fun `feather SSOT constants and per-screen split preserve monotonic S-curve`() {
        assertEquals(0.26f, AnimatedArtworkEdgeSampler.ALBUM_DETAIL_FEATHER_BOTTOM_FRACTION, 1e-5f)
        assertEquals(0.22f, AnimatedArtworkEdgeSampler.NOW_PLAYING_FEATHER_BOTTOM_FRACTION, 1e-5f)
        assertEquals(
            AnimatedArtworkEdgeSampler.ALBUM_DETAIL_FEATHER_BOTTOM_FRACTION,
            AnimatedArtworkEdgeSampler.FEATHER_BOTTOM_FRACTION,
            1e-5f,
        )
        val fracs = AnimatedArtworkEdgeSampler.FEATHER_STOP_FRACTIONS
        val alphas = AnimatedArtworkEdgeSampler.FEATHER_STOP_ALPHAS
        assertEquals(fracs.size, alphas.size)
        assertEquals(0f, fracs.first(), 1e-5f)
        assertEquals(1f, fracs.last(), 1e-5f)
        assertEquals(1f, alphas.first(), 1e-5f)
        assertEquals(0f, alphas.last(), 1e-5f)
        for (i in 1 until fracs.size) {
            assertTrue("Feather fractions must increase", fracs[i] >= fracs[i - 1])
            assertTrue("Feather alphas must decrease monotonically", alphas[i] <= alphas[i - 1])
        }
    }

    @Test
    fun `deep-sea dark blue cover preserves deep tone without gray fog and matches AlbumDetail vs NowPlaying`() {
        // SZA SOS-style deep ocean blue (~Tone 14..16, chromatic navy)
        val sosDeepBlue = 0xFF0E253A.toInt()
        val sample = AnimatedArtworkEdgeSampler.sampleEdges(solidPixels(64, 64, sosDeepBlue), 64, 64)
        val edgeHct = HctColorMath.argbToHct(sample.bottomEdgeColor.toArgb())

        assertFalse("Deep ocean blue must remain chromatic", sample.isAchromatic)
        assertTrue("SOS deep blue raw tone (${edgeHct.tone}) expected in 10..24", edgeHct.tone in 10.0..24.0)

        val albumSpec = AnimatedArtworkEdgeSampler.buildAlbumDetailMeltSpec(sample)
        val playerSpec = AnimatedArtworkEdgeSampler.buildNowPlayingMeltSpec(sample)

        val albumTone = HctColorMath.argbToHct(albumSpec.stableBackdropColor.toArgb()).tone
        val playerBottomTone = HctColorMath.argbToHct(playerSpec.bottomAnchorColor.toArgb()).tone
        val playerSeamTone = HctColorMath.argbToHct(playerSpec.midBridgeColor.toArgb()).tone

        // Faithfully preserved (never washed upward into ~33/46 gray fog)
        assertTrue("Album tone ($albumTone) must stay faithful to raw edge (${edgeHct.tone})", abs(albumTone - edgeHct.tone) <= 1.2)
        assertTrue("NowPlaying bottom tone ($playerBottomTone) must not wash upward", playerBottomTone <= edgeHct.tone + 1.2)
        assertTrue("Seam tone ($playerSeamTone) must never exceed bottom edge tone (${edgeHct.tone})", playerSeamTone <= edgeHct.tone + 0.8)
        assertTrue(
            "AlbumDetail ($albumTone) and NowPlaying ($playerBottomTone) base tones must align within 2.0",
            abs(albumTone - playerBottomTone) <= 2.0,
        )
        assertTrue(HctColorMath.contrastRatio(Color.White, albumSpec.stableBackdropColor) >= 4.5)
        assertTrue(HctColorMath.contrastRatio(Color.White, playerSpec.bottomAnchorColor) >= 4.5)
        assertTrue(HctColorMath.contrastRatio(Color.White, playerSpec.midBridgeColor) >= 4.5)
    }

    @Test
    fun `pure black and ultra-dark gray covers apply gentle anti-crush floor without brightening upward`() {
        val pureBlackSample = AnimatedArtworkEdgeSampler.sampleEdges(solidPixels(64, 64, 0xFF000000.toInt()), 64, 64)
        val ultraDarkSample = AnimatedArtworkEdgeSampler.sampleEdges(solidPixels(64, 64, 0xFF15171A.toInt()), 64, 64)

        for (sample in listOf(pureBlackSample, ultraDarkSample)) {
            assertTrue(sample.isAchromatic)
            val edgeHct = HctColorMath.argbToHct(sample.bottomEdgeColor.toArgb())
            val anchorTone = AnimatedArtworkEdgeSampler.resolveAdaptiveAnchorTone(edgeHct, isAchromatic = true)
            val seamTone = AnimatedArtworkEdgeSampler.resolveAdaptiveSeamTone(edgeHct, anchorTone)

            assertTrue("Anti-crush anchorTone ($anchorTone) must land in 9.0..10.2", anchorTone in 9.0..10.2)
            assertTrue("Seam tone ($seamTone) must stay <= max(edge, 8.5) and <= anchorTone", seamTone <= maxOf(edgeHct.tone, 8.5) + 1e-6 && seamTone <= anchorTone + 1e-6)

            val albumSpec = AnimatedArtworkEdgeSampler.buildAlbumDetailMeltSpec(sample)
            val playerSpec = AnimatedArtworkEdgeSampler.buildNowPlayingMeltSpec(sample)
            val albumTone = HctColorMath.argbToHct(albumSpec.stableBackdropColor.toArgb()).tone
            val playerTone = HctColorMath.argbToHct(playerSpec.bottomAnchorColor.toArgb()).tone
            val midTone = HctColorMath.argbToHct(playerSpec.midBridgeColor.toArgb()).tone

            assertTrue("Dark cover must stay deep (< 12.0), got album=$albumTone player=$playerTone", albumTone < 12.0 && playerTone < 12.0)
            assertTrue("Seam must not brighten above anchor (mid=$midTone, anchor=$playerTone)", midTone <= playerTone + 0.8)
            assertTrue(abs(albumTone - playerTone) <= 2.0)
            assertTrue(HctColorMath.contrastRatio(Color.White, albumSpec.stableBackdropColor) >= 4.5)
            assertTrue(HctColorMath.contrastRatio(Color.White, playerSpec.bottomAnchorColor) >= 4.5)
            assertTrue(HctColorMath.contrastRatio(Color.White, playerSpec.midBridgeColor) >= 4.5)
        }
    }

    @Test
    fun `high-saturation colorful covers preserve rich chroma, zero-fog seam, and WCAG contrast`() {
        val vividBlue = 0xFF1F7AE0.toInt()
        val vividOrange = 0xFFF28B44.toInt()
        val vividCrimson = 0xFFC92A2A.toInt()

        for (argb in listOf(vividBlue, vividOrange, vividCrimson)) {
            val sample = AnimatedArtworkEdgeSampler.sampleEdges(solidPixels(64, 64, argb), 64, 64)
            assertFalse(sample.isAchromatic)
            val edgeHct = HctColorMath.argbToHct(sample.bottomEdgeColor.toArgb())

            val albumSpec = AnimatedArtworkEdgeSampler.buildAlbumDetailMeltSpec(sample)
            val playerSpec = AnimatedArtworkEdgeSampler.buildNowPlayingMeltSpec(sample)

            val albumHct = HctColorMath.argbToHct(albumSpec.stableBackdropColor.toArgb())
            val playerHct = HctColorMath.argbToHct(playerSpec.bottomAnchorColor.toArgb())
            val seamHct = HctColorMath.argbToHct(playerSpec.midBridgeColor.toArgb())

            assertTrue("Colorful cover must preserve strong chroma (${playerHct.chroma})", playerHct.chroma >= 30.0)
            assertTrue("Colorful cover anchor tone (${playerHct.tone}) must compress into 26..42.5", playerHct.tone in 26.0..42.5)
            assertTrue("Seam tone (${seamHct.tone}) must never exceed bottom edge tone (${edgeHct.tone})", seamHct.tone <= edgeHct.tone + 0.8)
            assertTrue(abs(albumHct.tone - playerHct.tone) <= 2.0)
            assertTrue(HctColorMath.contrastRatio(Color.White, albumSpec.stableBackdropColor) >= 4.5)
            assertTrue(HctColorMath.contrastRatio(Color.White, playerSpec.bottomAnchorColor) >= 4.5)
            assertTrue(HctColorMath.contrastRatio(Color.White, playerSpec.midBridgeColor) >= 4.5)
        }
    }

    @Test
    fun `pure white and high-key covers cap smoothly with unified AlbumDetail and NowPlaying tones`() {
        val whiteSample = AnimatedArtworkEdgeSampler.sampleEdges(solidPixels(64, 64, 0xFFFFFFFF.toInt()), 64, 64)
        assertTrue(whiteSample.isAchromatic)
        assertFalse(whiteSample.hasHorizontalHueSplit)
        assertTrue("Bottom edge of white cover must stay bright", whiteSample.bottomLuminance > 0.90f)

        val albumSpec = AnimatedArtworkEdgeSampler.buildAlbumDetailMeltSpec(whiteSample)
        val playerSpec = AnimatedArtworkEdgeSampler.buildNowPlayingMeltSpec(whiteSample)

        // Album Detail stops remain anchored to stageFraction (0.60f)
        val clearStop = albumSpec.centerStops[1]
        val solidStop = albumSpec.centerStops[albumSpec.centerStops.lastIndex - 1]
        assertEquals(0.60f * 0.62f, clearStop.fraction, 1e-4f)
        assertEquals(0f, clearStop.color.alpha, 1e-4f)
        assertEquals(0.60f * 1.02f, solidStop.fraction, 1e-4f)
        assertEquals(1f, solidStop.color.alpha, 1e-4f)
        assertFalse(albumSpec.isLightBackdrop)
        assertEquals(Color.White, albumSpec.primaryInk)

        // Gentle top scrim on pure-white cover
        assertTrue(playerSpec.topScrimStops.isNotEmpty())
        assertTrue(playerSpec.topScrimStops.first().color.alpha in 0.15f..0.22f)
        assertEquals(0f, playerSpec.topScrimStops.last().color.alpha, 1e-4f)

        val whiteEdgeTone = HctColorMath.argbToHct(whiteSample.bottomEdgeColor.toArgb()).tone
        val albumBottomTone = HctColorMath.argbToHct(albumSpec.stableBackdropColor.toArgb()).tone
        val playerBottomTone = HctColorMath.argbToHct(playerSpec.bottomAnchorColor.toArgb()).tone
        val playerSeamTone = HctColorMath.argbToHct(playerSpec.midBridgeColor.toArgb()).tone

        assertTrue("Achromatic white anchor tone ($albumBottomTone) must cap near 30.0", albumBottomTone in 29.0..31.0)
        assertTrue("Achromatic white player tone ($playerBottomTone) must cap near 30.0", playerBottomTone in 29.0..31.0)
        assertEquals(30.0, AnimatedArtworkEdgeSampler.resolveAdaptiveAnchorTone(HctColor(0.0, 0.0, 100.0), isAchromatic = true), 1e-6)
        assertTrue(abs(albumBottomTone - playerBottomTone) <= 2.0)
        assertTrue("Seam tone ($playerSeamTone) must stay <= bottom edge ($whiteEdgeTone)", playerSeamTone <= whiteEdgeTone + 0.5)
        assertTrue(HctColorMath.contrastRatio(Color.White, albumSpec.stableBackdropColor) >= 4.5)
        assertTrue(HctColorMath.contrastRatio(Color.White, playerSpec.bottomAnchorColor) >= 4.5)
        assertTrue(HctColorMath.contrastRatio(Color.White, playerSpec.midBridgeColor) >= 4.5)

        // High-key chromatic pastel (sky blue) transitions smoothly into 38..42
        val pastelSample = AnimatedArtworkEdgeSampler.sampleEdges(solidPixels(64, 64, 0xFF70B5E8.toInt()), 64, 64)
        val pastelAlbum = AnimatedArtworkEdgeSampler.buildAlbumDetailMeltSpec(pastelSample)
        val pastelPlayer = AnimatedArtworkEdgeSampler.buildNowPlayingMeltSpec(pastelSample)
        val pastelAlbumTone = HctColorMath.argbToHct(pastelAlbum.stableBackdropColor.toArgb()).tone
        val pastelPlayerTone = HctColorMath.argbToHct(pastelPlayer.bottomAnchorColor.toArgb()).tone
        assertTrue("High-key chromatic tone ($pastelAlbumTone) expected in 37.5..42.5", pastelAlbumTone in 37.5..42.5)
        assertTrue(abs(pastelAlbumTone - pastelPlayerTone) <= 2.0)
        assertTrue(HctColorMath.contrastRatio(Color.White, pastelAlbum.stableBackdropColor) >= 4.5)
        assertTrue(HctColorMath.contrastRatio(Color.White, pastelPlayer.bottomAnchorColor) >= 4.5)
    }

    @Test
    fun `Lover-style high-key pastel pink preserves boosted chroma when darkened while honoring WCAG contrast`() {
        val loverPastelPink = 0xFFF4B6D2.toInt()
        val sample = AnimatedArtworkEdgeSampler.sampleEdges(solidPixels(64, 64, loverPastelPink), 64, 64)
        val edgeHct = HctColorMath.argbToHct(sample.bottomEdgeColor.toArgb())

        assertFalse("Lover pastel pink must remain chromatic", sample.isAchromatic)
        assertTrue("Lover pastel pink raw tone (${edgeHct.tone}) must exceed 54.0", edgeHct.tone > 54.0)

        val albumSpec = AnimatedArtworkEdgeSampler.buildAlbumDetailMeltSpec(sample)
        val playerSpec = AnimatedArtworkEdgeSampler.buildNowPlayingMeltSpec(sample)
        val albumHct = HctColorMath.argbToHct(albumSpec.stableBackdropColor.toArgb())
        val playerHct = HctColorMath.argbToHct(playerSpec.bottomAnchorColor.toArgb())

        assertTrue(
            "Album pastel chroma (${albumHct.chroma}) must be boosted above raw source (${edgeHct.chroma})",
            albumHct.chroma > edgeHct.chroma + 3.0,
        )
        assertTrue(
            "NowPlaying pastel chroma (${playerHct.chroma}) must be boosted above raw source (${edgeHct.chroma})",
            playerHct.chroma > edgeHct.chroma + 3.0,
        )
        assertTrue("Boosted chroma must stay within MAX_ADAPTIVE_CHROMA cap", playerHct.chroma <= 48.5)
        assertTrue(
            "Pastel hue (${playerHct.hue}) must stay aligned with source (${edgeHct.hue})",
            HctColorMath.hueDistance(edgeHct.hue, playerHct.hue) <= 5.0,
        )
        assertTrue(HctColorMath.contrastRatio(Color.White, albumSpec.stableBackdropColor) >= 4.5)
        assertTrue(HctColorMath.contrastRatio(Color.White, playerSpec.bottomAnchorColor) >= 4.5)
        assertTrue(HctColorMath.contrastRatio(Color.White, playerSpec.midBridgeColor) >= 4.5)

        // Mid-tone muted cover (rawTone <= 54.0) should not receive the high-key pastel boost
        val midMuted = 0xFF5D6D7E.toInt()
        val midSample = AnimatedArtworkEdgeSampler.sampleEdges(solidPixels(64, 64, midMuted), 64, 64)
        val midEdgeHct = HctColorMath.argbToHct(midSample.bottomEdgeColor.toArgb())
        assertTrue("Mid muted raw tone (${midEdgeHct.tone}) expected <= 54.0", midEdgeHct.tone <= 54.0)
        val midAlbumHct = HctColorMath.argbToHct(
            AnimatedArtworkEdgeSampler.buildAlbumDetailMeltSpec(midSample).stableBackdropColor.toArgb(),
        )
        assertTrue(
            "Mid-tone cover chroma (${midAlbumHct.chroma}) should not exceed raw source (${midEdgeHct.chroma}) significantly",
            midAlbumHct.chroma <= midEdgeHct.chroma + 1.0,
        )
    }

    @Test
    fun `high-contrast white background with dark center subject avoids muddy gray seam halo`() {
        val w = 64
        val h = 64
        val pixels = IntArray(w * h) { idx ->
            val x = idx % w
            val y = idx / w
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
                y < 8 || y >= 56 -> 0xFF000000.toInt()
                x < 6 || x >= 58 -> 0x00000000
                else -> 0xFF2B6CB0.toInt()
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

        assertEquals(darkBlue, smoother.update(darkBlue))
        assertEquals(darkBlue, smoother.update(brightFlash))
        assertEquals(darkBlue, smoother.update(darkBlue))
        assertEquals(darkBlue, smoother.update(warmRed))
        assertEquals(darkBlue, smoother.update(warmRed))
        val shifted = smoother.update(warmRed)
        assertTrue("Sustained shift must move red channel toward warmRed", shifted.red > darkBlue.red + 0.1f)
    }

    @Test
    fun `top status bar scrim and stage fraction frame NowPlaying taller while preserving AlbumDetail`() {
        assertEquals(0f, AnimatedArtworkEdgeSampler.computeTopStatusBarScrimPeakAlpha(0.10f), 1e-4f)
        assertEquals(0f, AnimatedArtworkEdgeSampler.computeTopStatusBarScrimPeakAlpha(0.60f), 1e-4f)
        assertEquals(0f, AnimatedArtworkEdgeSampler.computeTopStatusBarScrimPeakAlpha(0.78f), 1e-4f)
        assertTrue(AnimatedArtworkEdgeSampler.computeTopStatusBarScrimPeakAlpha(0.89f) in 0.05f..0.15f)
        assertTrue(AnimatedArtworkEdgeSampler.computeTopStatusBarScrimPeakAlpha(1.00f) in 0.16f..0.22f)

        val darkSample = AnimatedArtworkEdgeSampler.sampleEdges(solidPixels(32, 32, 0xFF284C72.toInt()), 32, 32)
        assertTrue(AnimatedArtworkEdgeSampler.buildNowPlayingMeltSpec(darkSample).topScrimStops.isEmpty())

        // Album Detail preserves 0.60f 3:4 full-bleed stage framing
        assertEquals(0.60f, AnimatedArtworkEdgeSampler.computeVideoStageHeightFraction(1.0f, 0.45f, isNowPlaying = false), 1e-3f)
        assertEquals(0.60f, AnimatedArtworkEdgeSampler.computeVideoStageHeightFraction(0.75f, 0.45f, isNowPlaying = false), 1e-3f)
        assertEquals(0.56f, AnimatedArtworkEdgeSampler.computeVideoStageHeightFraction(1.0f, 0.42f, isNowPlaying = false), 1e-3f)

        // Now Playing uses taller [min(max(viewportRatio / 0.75f, 0.64f), 0.68f), 0.72f] stage
        assertEquals(0.64f, AnimatedArtworkEdgeSampler.computeVideoStageHeightFraction(1.0f, 0.45f, isNowPlaying = true), 1e-3f)
        assertEquals(0.64f, AnimatedArtworkEdgeSampler.computeVideoStageHeightFraction(0.75f, 0.45f, isNowPlaying = true), 1e-3f)
        assertEquals(0.6667f, AnimatedArtworkEdgeSampler.computeVideoStageHeightFraction(1.0f, 0.50f, isNowPlaying = true), 1e-3f)
        assertEquals(0.72f, AnimatedArtworkEdgeSampler.computeVideoStageHeightFraction(0.5625f, 0.45f, isNowPlaying = true), 1e-3f)
    }

    @Test
    fun `buildAlbumStops and buildNowPlayingStops anchor dynamically to stageFraction`() {
        val skyBlue = Color(0xFF70B5E8)
        val stops50 = AnimatedArtworkEdgeSampler.buildAlbumStops(skyBlue, stageFraction = 0.50f)
        val stops60 = AnimatedArtworkEdgeSampler.buildAlbumStops(skyBlue, stageFraction = 0.60f)

        assertEquals(0.50f * 0.62f, stops50[1].fraction, 1e-4f)
        assertEquals(0.50f * 1.02f, stops50[stops50.lastIndex - 1].fraction, 1e-4f)
        assertEquals(0.60f * 0.62f, stops60[1].fraction, 1e-4f)
        assertEquals(0.60f * 1.02f, stops60[stops60.lastIndex - 1].fraction, 1e-4f)
        for (i in 1 until stops50.size) {
            assertTrue(stops50[i].fraction >= stops50[i - 1].fraction)
            assertTrue(stops50[i].color.alpha >= stops50[i - 1].color.alpha)
        }

        val sample = AnimatedArtworkEdgeSampler.sampleEdges(solidPixels(32, 32, 0xFF1F7AE0.toInt()), 32, 32)
        val spec64 = AnimatedArtworkEdgeSampler.buildNowPlayingMeltSpec(sample, stageFraction = 0.64f)
        val spec70 = AnimatedArtworkEdgeSampler.buildNowPlayingMeltSpec(sample, stageFraction = 0.70f)

        assertEquals(0.64f * 0.78f, spec64.centerStops[1].fraction, 1e-4f)
        assertEquals(0f, spec64.centerStops[1].color.alpha, 1e-4f)
        assertEquals(0.64f * 0.86f, spec64.centerStops[2].fraction, 1e-4f)
        assertEquals(0.64f * 1.04f, spec64.centerStops[5].fraction, 1e-4f)
        assertEquals(1f, spec64.centerStops.last().fraction, 1e-4f)
        assertEquals(spec64.bottomAnchorColor, spec64.centerStops.last().color)

        assertEquals(0.70f * 0.78f, spec70.centerStops[1].fraction, 1e-4f)
        assertEquals(0f, spec70.centerStops[1].color.alpha, 1e-4f)
        for (i in 1 until spec70.centerStops.size) {
            assertTrue("NowPlaying stop fractions must increase", spec70.centerStops[i].fraction >= spec70.centerStops[i - 1].fraction)
            assertTrue("NowPlaying stop alphas must be non-decreasing", spec70.centerStops[i].color.alpha >= spec70.centerStops[i - 1].color.alpha)
        }
    }
}
