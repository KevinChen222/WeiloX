package com.amplayer.navidrome.ui.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DolbyAtmosWordmarkGeometryTest {

    @Test
    fun dolbyAtmosWordmarkMatchesAppleMusicHorizontalSvgViewportAndProportions() {
        val wordmark = NowPlayingIcons.DolbyAtmosWordmark
        assertEquals(NowPlayingIcons.DOLBY_ATMOS_VIEWPORT_WIDTH, wordmark.viewportWidth, 0.01f)
        assertEquals(NowPlayingIcons.DOLBY_ATMOS_VIEWPORT_HEIGHT, wordmark.viewportHeight, 0.01f)
        assertEquals(7.2417f, NowPlayingIcons.DOLBY_ATMOS_ASPECT_RATIO, 0.002f)
        assertEquals(0.7535f, NowPlayingIcons.DOLBY_ATMOS_CAP_HEIGHT_FRACTION, 0.002f)
        assertEquals(0.1232f, NowPlayingIcons.DOLBY_ATMOS_OPTICAL_CENTER_OFFSET_FRACTION, 0.001f)
    }

    @Test
    fun wordmarkMetricsScaleWithSystemFontScaleAndPreserveAspectAndOpticalCenter() {
        val npDefault = NowPlayingIcons.computeDolbyAtmosWordmarkMetrics(
            referenceFontSizeSp = 11.5f,
            fontScale = 1.0f,
            heightToFontRatio = 1.09f,
            extraBaselineBiasFraction = -0.024f,
        )
        val npLargeFont = NowPlayingIcons.computeDolbyAtmosWordmarkMetrics(
            referenceFontSizeSp = 11.5f,
            fontScale = 1.3f,
            heightToFontRatio = 1.09f,
            extraBaselineBiasFraction = -0.024f,
        )
        val npClamped = NowPlayingIcons.computeDolbyAtmosWordmarkMetrics(
            referenceFontSizeSp = 11.5f,
            fontScale = 2.0f,
            heightToFontRatio = 1.09f,
            extraBaselineBiasFraction = -0.024f,
        )

        assertEquals(NowPlayingIcons.DOLBY_ATMOS_ASPECT_RATIO, npDefault.widthDp / npDefault.heightDp, 0.002f)
        assertEquals(NowPlayingIcons.DOLBY_ATMOS_ASPECT_RATIO, npLargeFont.widthDp / npLargeFont.heightDp, 0.002f)
        assertEquals(1.3f, npLargeFont.heightDp / npDefault.heightDp, 0.005f)
        assertEquals(1.4f, npClamped.heightDp / npDefault.heightDp, 0.005f)
        assertTrue("Downward optical offset must compensate 'y' descender", npDefault.verticalOffsetDp > 1.0f)
        assertTrue("Downward optical offset scales proportionally", npLargeFont.verticalOffsetDp > npDefault.verticalOffsetDp)

        val albumLargeFont = NowPlayingIcons.computeDolbyAtmosWordmarkMetrics(
            referenceFontSizeSp = 12.5f,
            fontScale = 1.3f,
            heightToFontRatio = 1.07f,
            extraBaselineBiasFraction = 0.035f,
        )
        val albumCapHeightDp = albumLargeFont.heightDp * NowPlayingIcons.DOLBY_ATMOS_CAP_HEIGHT_FRACTION
        // At 12.5sp * 1.3x (~12.8dp numeral cap-height), DD cap-height stays within +/-5% of the year digits.
        assertTrue(
            "Expected album DD cap-height ~12.5..13.5dp at 1.3x, got $albumCapHeightDp",
            albumCapHeightDp in 12.5f..13.5f,
        )
    }
}
