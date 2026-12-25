package com.amplayer.navidrome.ui.artist

import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.source.PluginArtistHeroImage
import com.amplayer.navidrome.core.source.PluginArtistSectionKind
import com.amplayer.navidrome.core.source.PluginItemType
import com.amplayer.navidrome.core.source.PluginNormalizedPoint
import com.amplayer.navidrome.core.source.PluginNormalizedRect
import com.amplayer.navidrome.core.source.PluginShelfItem
import com.amplayer.navidrome.ui.artist.ios27.Ios27ContentRailItem
import com.amplayer.navidrome.ui.artist.ios27.Ios27OverscrollState
import com.amplayer.navidrome.ui.artist.ios27.computeIos27BackdropDarkenedColor
import com.amplayer.navidrome.ui.artist.ios27.computeIos27BackdropDepthDarkening
import com.amplayer.navidrome.ui.artist.ios27.computeIos27BottomMeltAlpha
import com.amplayer.navidrome.ui.artist.ios27.computeIos27CornerLightWeight
import com.amplayer.navidrome.ui.artist.ios27.computeIos27HeroBlurProgress
import com.amplayer.navidrome.ui.artist.ios27.computeIos27HeroOverscrollScale
import com.amplayer.navidrome.ui.artist.ios27.computeIos27HeroParallaxTranslationPx
import com.amplayer.navidrome.ui.artist.ios27.computeIos27HeroScrimProgress
import com.amplayer.navidrome.ui.artist.ios27.computeIos27OverscrollPull
import com.amplayer.navidrome.ui.artist.ios27.computeIos27ScrollOffsetPx
import com.amplayer.navidrome.ui.artist.ios27.mergeIos27DiscographyAndPluginRails
import com.amplayer.navidrome.ui.artist.ios27.resolveArtistIos27LayoutMetrics
import com.amplayer.navidrome.ui.artist.ios27.resolveIos27HeroAlignment
import com.amplayer.navidrome.ui.artist.ios27.resolveIos27SpotlightRelease
import kotlinx.collections.immutable.persistentListOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ArtistIos27MathTest {

    private val serverId = ServerId("srv")

    private fun album(
        id: String,
        year: Int? = null,
        originalReleaseDate: String? = null,
    ): Album = Album(
        id = id,
        serverId = serverId,
        title = id,
        displayArtist = "Artist",
        year = year,
        originalReleaseDate = originalReleaseDate,
    )

    @Test
    fun `layout metrics match 402dp reference geometry and 3rd item alignment`() {
        val metrics = resolveArtistIos27LayoutMetrics(402f)
        assertEquals(20.dp, metrics.horizontalPadding)
        assertEquals(12.dp, metrics.cardSpacing)
        assertEquals(354.966f, metrics.thirdItemStart.value, 0.1f)
        assertEquals(155.48f, metrics.squareCardSize.value, 0.2f)
        assertEquals(99.65f, metrics.similarAvatarSize.value, 0.5f)

        val thirdSquareX = metrics.horizontalPadding.value + 2f * (metrics.squareCardSize.value + metrics.cardSpacing.value)
        assertEquals(metrics.thirdItemStart.value, thirdSquareX, 0.05f)

        val fourthAvatarX = metrics.horizontalPadding.value + 3f * (metrics.similarAvatarSize.value + metrics.cardSpacing.value)
        assertEquals(metrics.thirdItemStart.value, fourthAvatarX, 0.05f)

        val exposedThirdSquare = metrics.screenWidth.value - thirdSquareX
        assertTrue(exposedThirdSquare / metrics.squareCardSize.value in 0.25f..0.35f)

        assertEquals(96.dp, metrics.latestCardCoverSize)
        assertEquals(24.dp, metrics.latestCardCornerRadius)
        assertEquals(9.dp, metrics.latestCardCoverRadius)
        assertEquals(46.dp, metrics.songCoverSize)
        assertEquals(5.dp, metrics.songCoverRadius)
        assertEquals(54.dp, metrics.songRowMinHeight)
        assertEquals(6.dp, metrics.cardCornerRadius)
        assertEquals(36.dp, metrics.sectionInterGroupGap)
        assertEquals(15.dp, metrics.sectionHeaderToContentGap)

        // F0 vertical anchors on 402x874 canvas: title center ~378, play center ~445.5, latest top ~505.5
        val titleCenterY = metrics.heroTitleTopOffset.value + 34f * 0.5f
        val playCenterY = metrics.heroTitleTopOffset.value + 34f + 15f + 72f * 0.5f
        val latestTopY = metrics.heroTitleTopOffset.value + 34f + 15f + 72f + 24f
        assertEquals(378f, titleCenterY, 1.0f)
        assertEquals(445.5f, playCenterY, 1.0f)
        assertEquals(505.5f, latestTopY, 1.0f)
    }

    @Test
    fun `layout metrics clamp cleanly on narrow and wide screens`() {
        val narrow = resolveArtistIos27LayoutMetrics(360f)
        assertTrue(narrow.horizontalPadding.value in 16f..28f)
        assertTrue(narrow.cardSpacing.value in 10f..16f)
        assertTrue(narrow.squareCardSize.value in 136f..210f)
        assertTrue(narrow.similarAvatarSize.value in 84f..124f)

        val wide = resolveArtistIos27LayoutMetrics(840f)
        assertEquals(28.dp, wide.horizontalPadding)
        assertEquals(16.dp, wide.cardSpacing)
        assertEquals(210.dp, wide.squareCardSize)
        assertEquals(124.dp, wide.similarAvatarSize)

        val invalid = resolveArtistIos27LayoutMetrics(Float.NaN)
        assertEquals(20.dp, invalid.horizontalPadding)
    }

    @Test
    fun `hero parallax tracks 0_40x vertical speed and clamps negative scroll`() {
        assertEquals(0f, computeIos27HeroParallaxTranslationPx(0f), 0.0001f)
        assertEquals(0f, computeIos27HeroParallaxTranslationPx(-50f), 0.0001f)
        assertEquals(0f, computeIos27HeroParallaxTranslationPx(Float.NaN), 0.0001f)
        // Reference F100 (s = 121 -> ~48.4) and F110 (s = 179.7 -> ~71.9)
        assertEquals(-48.4f, computeIos27HeroParallaxTranslationPx(121f), 0.05f)
        assertEquals(-71.88f, computeIos27HeroParallaxTranslationPx(179.7f), 0.05f)
    }

    @Test
    fun `hero blur progress ramps smoothly and reversibly across 0_45W to 0_53W`() {
        val widthPx = 402f
        assertEquals(0f, computeIos27HeroBlurProgress(0f, widthPx), 0.0001f)
        assertEquals(0f, computeIos27HeroBlurProgress(widthPx * 0.45f, widthPx), 0.0001f)
        assertEquals(1f, computeIos27HeroBlurProgress(widthPx * 0.53f, widthPx), 0.0001f)
        assertEquals(1f, computeIos27HeroBlurProgress(widthPx * 1.2f, widthPx), 0.0001f)

        val samples = listOf(0.45f, 0.47f, 0.49f, 0.51f, 0.53f)
            .map { computeIos27HeroBlurProgress(widthPx * it, widthPx) }
        for (i in 0 until samples.lastIndex) {
            assertTrue("Expected strictly monotonic blur ramp", samples[i] < samples[i + 1])
        }
        assertEquals(0.5f, samples[2], 0.001f)
        // Pure function guarantees exact reversibility on pull-back
        assertEquals(samples[1], computeIos27HeroBlurProgress(widthPx * 0.47f, widthPx), 0.0001f)
        assertEquals(0f, computeIos27HeroBlurProgress(100f, 0f), 0.0001f)
    }

    @Test
    fun `hero scrim and backdrop depth darkening progress smoothly with scroll`() {
        val widthPx = 402f
        assertEquals(0f, computeIos27HeroScrimProgress(widthPx * 0.45f, widthPx), 0.0001f)
        assertEquals(0.5f, computeIos27HeroScrimProgress(widthPx * 0.65f, widthPx), 0.001f)
        assertEquals(1f, computeIos27HeroScrimProgress(widthPx * 0.85f, widthPx), 0.0001f)

        val d0 = computeIos27BackdropDepthDarkening(0f, widthPx)
        val d276 = computeIos27BackdropDepthDarkening(655f, widthPx)
        val d405 = computeIos27BackdropDepthDarkening(937f, widthPx)
        val d585 = computeIos27BackdropDepthDarkening(1158f, widthPx)
        assertEquals(0f, d0, 0.0001f)
        assertTrue(d0 < d276 && d276 < d405 && d405 < d585)
        assertEquals(1f, computeIos27BackdropDepthDarkening(widthPx * 3.5f, widthPx), 0.0001f)
    }

    @Test
    fun `overscroll pull matches calibrated zoom ratios and rubber-band damping`() {
        assertEquals(Ios27OverscrollState.Rest, computeIos27OverscrollPull(0f, 3f))
        assertEquals(Ios27OverscrollState.Rest, computeIos27OverscrollPull(-20f, 3f))
        assertEquals(Ios27OverscrollState.Rest, computeIos27OverscrollPull(100f, 0f))

        // Calibrated to F910 (13dp -> ~1.025), F914 (30dp -> ~1.061), F918 (52dp -> ~1.105)
        assertEquals(1.026f, computeIos27HeroOverscrollScale(13f), 0.003f)
        assertEquals(1.061f, computeIos27HeroOverscrollScale(30f), 0.003f)
        assertEquals(1.105f, computeIos27HeroOverscrollScale(52f), 0.003f)
        assertEquals(1f, computeIos27HeroOverscrollScale(0f), 0.0001f)

        val density = 3f
        val pulls = listOf(30f, 120f, 300f, 900f, 3000f)
            .map { computeIos27OverscrollPull(it, density) }
        for (i in 0 until pulls.lastIndex) {
            assertTrue(pulls[i].foregroundShiftPx < pulls[i + 1].foregroundShiftPx)
            assertTrue(pulls[i].heroScale < pulls[i + 1].heroScale)
        }
        // Shift stays smoothly bounded below 72dp cap even on huge pulls
        assertTrue(pulls.last().foregroundShiftPx / density < 72f)
        assertTrue(pulls.last().foregroundShiftPx / density > 60f)
    }

    @Test
    fun `scroll offset estimation is exact on hero and monotonic past hero`() {
        assertEquals(0f, computeIos27ScrollOffsetPx(0, 0, 460f, 260f), 0.001f)
        assertEquals(121f, computeIos27ScrollOffsetPx(0, 121, 460f, 260f), 0.001f)
        val pastHero = computeIos27ScrollOffsetPx(1, 20, 460f, 260f)
        val deep = computeIos27ScrollOffsetPx(3, 50, 460f, 260f)
        assertEquals(480f, pastHero, 0.001f)
        assertEquals(1030f, deep, 0.001f)
    }

    @Test
    fun `hero alignment uses focalPoint first then safeBox center then center`() {
        assertEquals(Alignment.Center, resolveIos27HeroAlignment(null))
        val focal = PluginArtistHeroImage(
            url = "https://img/a",
            focalPoint = PluginNormalizedPoint(0.25f, 0.25f),
            safeBox = PluginNormalizedRect(0.6f, 0.6f, 0.9f, 0.9f),
        )
        val focalAlign = resolveIos27HeroAlignment(focal) as BiasAlignment
        assertEquals(-0.5f, focalAlign.horizontalBias, 0.001f)
        assertEquals(-0.5f, focalAlign.verticalBias, 0.001f)

        val safeBoxOnly = PluginArtistHeroImage(
            url = "https://img/b",
            safeBox = PluginNormalizedRect(0.5f, 0.2f, 0.9f, 0.4f),
        )
        val boxAlign = resolveIos27HeroAlignment(safeBoxOnly) as BiasAlignment
        assertEquals(0.4f, boxAlign.horizontalBias, 0.001f)
        assertEquals(-0.4f, boxAlign.verticalBias, 0.001f)

        val wideGroupShot = PluginArtistHeroImage(
            url = "https://img/group",
            safeBox = PluginNormalizedRect(0.05f, 0.15f, 0.95f, 0.65f),
        )
        val groupAlign = resolveIos27HeroAlignment(wideGroupShot) as BiasAlignment
        assertEquals(0f, groupAlign.horizontalBias, 0.001f)
        assertEquals(-0.2f, groupAlign.verticalBias, 0.001f)

        val noFramingMetadata = PluginArtistHeroImage(url = "https://img/default")
        assertEquals(Alignment.Center, resolveIos27HeroAlignment(noFramingMetadata))
    }

    @Test
    fun `spotlight release prefers explicit latest or featured and omits ambiguous ties`() {
        val a2024 = album("a1", year = 2024, originalReleaseDate = "2024-05-10")
        val b2024 = album("a2", year = 2024, originalReleaseDate = "2024-09-01")
        val featured = album("feat", year = 2021)

        val autoLatest = resolveIos27SpotlightRelease(
            explicitLatest = null,
            explicitFeatured = null,
            primaryAlbums = listOf(a2024, b2024),
            hasMoreAlbums = false,
        )
        assertNotNull(autoLatest)
        assertEquals("a2", autoLatest?.album?.id)
        assertFalse(autoLatest!!.isFeatured)

        val withFeatured = resolveIos27SpotlightRelease(
            explicitLatest = null,
            explicitFeatured = featured,
            primaryAlbums = listOf(a2024, b2024),
            hasMoreAlbums = false,
        )
        assertEquals("feat", withFeatured?.album?.id)
        assertTrue(withFeatured!!.isFeatured)

        val explicitWins = resolveIos27SpotlightRelease(
            explicitLatest = a2024,
            explicitFeatured = featured,
            primaryAlbums = listOf(a2024, b2024),
            hasMoreAlbums = true,
        )
        assertEquals("a1", explicitWins?.album?.id)
        assertFalse(explicitWins!!.isFeatured)

        val ambiguousYearTie = resolveIos27SpotlightRelease(
            explicitLatest = null,
            explicitFeatured = null,
            primaryAlbums = listOf(album("y1", year = 2024), album("y2", year = 2024)),
            hasMoreAlbums = false,
        )
        assertNull(ambiguousYearTie)

        val incompletePagination = resolveIos27SpotlightRelease(
            explicitLatest = null,
            explicitFeatured = null,
            primaryAlbums = listOf(b2024),
            hasMoreAlbums = true,
        )
        assertNull(incompletePagination)
    }

    @Test
    fun `merged rails follow iOS 27 canonical order and append custom plugin rails`() {
        val discography = listOf(
            ArtistUiDiscographySection(ArtistUiSectionKind.LIVE, persistentListOf(album("live1")), false),
            ArtistUiDiscographySection(ArtistUiSectionKind.COMPILATIONS, persistentListOf(album("comp1")), false),
            ArtistUiDiscographySection(ArtistUiSectionKind.SINGLES_AND_EPS, persistentListOf(album("ep1")), false),
            ArtistUiDiscographySection(ArtistUiSectionKind.ALBUMS, persistentListOf(album("alb1")), false),
        )
        val pluginAlbums = ArtistResolvedPluginSection(
            id = "plugin_albums",
            kind = PluginArtistSectionKind.ALBUMS,
            title = "Albums",
            itemType = PluginItemType.ALBUM,
            items = persistentListOf(PluginShelfItem.AlbumItem(album("p_alb1"))),
        )
        val editorial = ArtistResolvedPluginSection(
            id = "picks",
            kind = PluginArtistSectionKind.EDITORIAL,
            title = "Picks",
            itemType = PluginItemType.ALBUM,
            items = persistentListOf(PluginShelfItem.AlbumItem(album("p_ed1"))),
        )
        val emptyEditorial = ArtistResolvedPluginSection(
            id = "empty",
            kind = PluginArtistSectionKind.CUSTOM,
            title = "Empty",
            itemType = PluginItemType.ALBUM,
            items = persistentListOf(),
        )
        val merged = mergeIos27DiscographyAndPluginRails(
            discographySections = discography,
            pluginSections = listOf(editorial, pluginAlbums, emptyEditorial),
        )
        assertEquals(
            listOf(
                "ios27_plugin_plugin_albums",
                "ios27_discography_SINGLES_AND_EPS",
                "ios27_discography_COMPILATIONS",
                "ios27_discography_LIVE",
                "ios27_plugin_picks",
            ),
            merged.map { it.stableKey },
        )
        assertTrue(merged.first() is Ios27ContentRailItem.Plugin)
    }

    @Test
    fun `iOS 27 continuous corner light weight has zero cliffs across 0 to 1_2W in dark and light modes`() {
        val widthPx = 402f
        val heroHeightPx = widthPx * 1.16f
        val topBarTop = 44f
        val topBarBottom = 88f
        val brightGrid = ArtistHeroLuminanceGrid(4, 4, FloatArray(16) { 0.90f })
        val darkGrid = ArtistHeroLuminanceGrid(4, 4, FloatArray(16) { 0.12f })

        // Bottom melt matches hero multi-stop ramp
        assertEquals(0f, computeIos27BottomMeltAlpha(0.50f), 1e-4f)
        assertEquals(0.24f, computeIos27BottomMeltAlpha(0.74f), 1e-4f)
        assertEquals(0.62f, computeIos27BottomMeltAlpha(0.84f), 1e-4f)
        assertEquals(1f, computeIos27BottomMeltAlpha(1.00f), 1e-4f)

        // Bright hero in Dark mode transitions smoothly from 1f -> 0f with zero cliff at 0.55 scrim or 1.0W
        val darkModeWeights = (0..120).map { step ->
            val scrollPx = widthPx * (step * 0.01f)
            computeIos27CornerLightWeight(
                grid = brightGrid, hasHeroImage = true, heroGridReadyFraction = 1f,
                isDarkSurface = true, backdropLuminance = 0.08f,
                scrollOffsetPx = scrollPx, heroHeightPx = heroHeightPx, screenWidthPx = widthPx,
                topBarTopPx = topBarTop, topBarBottomPx = topBarBottom,
                leftFraction = 0.04f, rightFraction = 0.18f,
            )
        }
        assertEquals(1f, darkModeWeights.first(), 1e-4f)
        assertEquals(0f, darkModeWeights.last(), 1e-4f)
        for (i in 0 until darkModeWeights.lastIndex) {
            val delta = kotlin.math.abs(darkModeWeights[i + 1] - darkModeWeights[i])
            assertTrue("Dark mode cliff of $delta at step $i", delta < 0.12f)
            assertTrue("Expected monotonic decrease in dark mode", darkModeWeights[i + 1] <= darkModeWeights[i] + 1e-4f)
        }

        // Dark hero in Light mode transitions smoothly from 0f -> 1f with zero cliff
        val lightModeWeights = (0..120).map { step ->
            val scrollPx = widthPx * (step * 0.01f)
            computeIos27CornerLightWeight(
                grid = darkGrid, hasHeroImage = true, heroGridReadyFraction = 1f,
                isDarkSurface = false, backdropLuminance = 0.92f,
                scrollOffsetPx = scrollPx, heroHeightPx = heroHeightPx, screenWidthPx = widthPx,
                topBarTopPx = topBarTop, topBarBottomPx = topBarBottom,
                leftFraction = 0.04f, rightFraction = 0.18f,
            )
        }
        assertEquals(0f, lightModeWeights.first(), 1e-4f)
        assertEquals(1f, lightModeWeights.last(), 1e-4f)
        for (i in 0 until lightModeWeights.lastIndex) {
            val delta = kotlin.math.abs(lightModeWeights[i + 1] - lightModeWeights[i])
            assertTrue("Light mode cliff of $delta at step $i", delta < 0.12f)
            assertTrue("Expected monotonic increase in light mode", lightModeWeights[i + 1] >= lightModeWeights[i] - 1e-4f)
        }

        // Depth-darkened backdrop color darkens perceptually to lerp(base, Black, 0.30f) on dark surfaces
        val base = Color(0.4f, 0.4f, 0.4f, 1f)
        val atTop = computeIos27BackdropDarkenedColor(base, isDarkSurface = true, scrollOffsetPx = 0f, screenWidthPx = widthPx)
        val deep = computeIos27BackdropDarkenedColor(base, isDarkSurface = true, scrollOffsetPx = widthPx * 4f, screenWidthPx = widthPx)
        assertEquals(base, atTop)
        assertEquals(androidx.compose.ui.graphics.lerp(base, Color.Black, 0.30f), deep)
        assertTrue(deep.red < atTop.red)
    }
}
