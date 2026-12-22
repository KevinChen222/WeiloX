package com.amplayer.navidrome.ui.artist

import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.ArtistAlbumSortOrder
import com.amplayer.navidrome.core.model.ArtistDiscographySection
import com.amplayer.navidrome.core.model.ArtistReleaseCategory
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import kotlinx.collections.immutable.persistentListOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ArtistDetailRedesignMathTest {

    private val serverId = ServerId("srv")

    private fun album(id: String, title: String = id, year: Int? = null): Album =
        Album(id = id, serverId = serverId, title = title, displayArtist = "Artist", year = year)

    private fun song(id: String, albumTitle: String? = null, year: Int? = null): Song =
        Song(id = id, serverId = serverId, title = id, displayArtist = "Artist", albumTitle = albumTitle, year = year)

    private fun gray(value: Int): Int {
        val clamped = value.coerceIn(0, 255)
        return (0xFF shl 24) or (clamped shl 16) or (clamped shl 8) or clamped
    }

    @Test
    fun `layout metrics resolve exact reference values at 420dp`() {
        val metrics = resolveArtistLayoutMetrics(420.dp)
        assertEquals(20.dp, metrics.horizontalPadding)
        assertEquals(12.dp, metrics.cardSpacing)
        assertEquals(36.dp, metrics.nextPeekWidth)
        assertEquals(352.dp, metrics.largeColumnWidth)
        assertEquals(170.dp, metrics.regularCardWidth)
        assertEquals(420.dp, metrics.heroHeight)
        assertEquals(56.dp, metrics.songRowHeight)
        assertEquals(48.dp, metrics.songCoverSize)
        assertEquals(12.dp, metrics.songTextGap)
        assertEquals(15.dp, metrics.sectionHeaderToContentGap)
        assertEquals(38.dp, metrics.sectionInterGroupGap)
        assertEquals(8.dp, metrics.cardCornerRadius)
        assertEquals(6.dp, metrics.songCoverCornerRadius)
        assertEquals(44.dp, metrics.playButtonSize)
    }

    @Test
    fun `layout metrics preserve two column plus spacing invariant across widths`() {
        val expected = mapOf(
            360 to listOf(17, 10, 31, 302),
            390 to listOf(19, 11, 33, 327),
            412 to listOf(20, 12, 35, 345),
            420 to listOf(20, 12, 36, 352),
            480 to listOf(23, 14, 41, 402),
        )
        for ((widthDp, values) in expected) {
            val metrics = resolveArtistLayoutMetrics(widthDp.dp)
            assertEquals(values[0].dp, metrics.horizontalPadding)
            assertEquals(values[1].dp, metrics.cardSpacing)
            assertEquals(values[2].dp, metrics.nextPeekWidth)
            assertEquals(values[3].dp, metrics.largeColumnWidth)
            assertEquals(widthDp.dp, metrics.heroHeight)
            val reconstructed = metrics.regularCardWidth.value * 2f + metrics.cardSpacing.value
            assertEquals(metrics.largeColumnWidth.value, reconstructed, 0.001f)
        }
    }

    @Test
    fun `hero parallax compensation and foreground alpha follow keyframes`() {
        val heroHeight = 1000f
        val frames = listOf(
            0f to 1f,
            0.407f * heroHeight to 1f,
            0.43f * heroHeight to 1f,
            0.546f * heroHeight to (0.114f / 0.23f),
            0.66f * heroHeight to 0f,
        )
        for ((scroll, expectedAlpha) in frames) {
            assertEquals(0.25f * scroll, computeArtistHeroImageParallaxCompensationPx(scroll, heroHeight), 0.001f)
            assertEquals(expectedAlpha, computeArtistHeroForegroundAlpha(scroll, heroHeight), 0.002f)
        }
        assertEquals(1f, computeArtistHeroForegroundAlpha(0f, 0f), 0f)
        assertEquals(0.25f * heroHeight, computeArtistHeroImageParallaxCompensationPx(heroHeight * 2f, heroHeight), 0.001f)
        assertEquals(0f, computeArtistHeroImageParallaxCompensationPx(-40f, heroHeight), 0f)
    }

    @Test
    fun `luminance grid splits dark left and bright right and switches corners independently`() {
        val width = 8
        val height = 8
        val pixels = IntArray(width * height)
        for (y in 0 until height) {
            for (x in 0 until width) {
                pixels[y * width + x] = if (x < width / 2) gray(0) else gray(255)
            }
        }
        val grid = sampleHeroLuminanceGrid(pixels, width, height, gridSize = 4)
        assertEquals(4, grid.width)
        assertEquals(4, grid.height)
        assertEquals(0f, sampleRegionLuminance(grid, 0f, 0.5f, 0f, 1f), 0.001f)
        assertEquals(1f, sampleRegionLuminance(grid, 0.5f, 1f, 0f, 1f), 0.001f)

        val leftLight = resolveCornerIsLightSurface(
            isOverHero = true,
            isDarkTheme = true,
            grid = grid,
            scrollDistancePx = 0f,
            heroHeightPx = 100f,
            topBarTopPx = 0f,
            topBarBottomPx = 20f,
            leftFraction = 0f,
            rightFraction = 0.5f,
            previousIsLight = true,
        )
        val rightLight = resolveCornerIsLightSurface(
            isOverHero = true,
            isDarkTheme = true,
            grid = grid,
            scrollDistancePx = 0f,
            heroHeightPx = 100f,
            topBarTopPx = 0f,
            topBarBottomPx = 20f,
            leftFraction = 0.5f,
            rightFraction = 1f,
            previousIsLight = false,
        )
        assertFalse(leftLight)
        assertTrue(rightLight)
    }

    @Test
    fun `luminance resolves hysteresis band and non-overlay theme fallback`() {
        val midTone = ArtistHeroLuminanceGrid(4, 4, FloatArray(16) { 0.56f })
        assertTrue(
            resolveCornerIsLightSurface(
                isOverHero = true,
                isDarkTheme = true,
                grid = midTone,
                scrollDistancePx = 0f,
                heroHeightPx = 100f,
                topBarTopPx = 0f,
                topBarBottomPx = 20f,
                leftFraction = 0f,
                rightFraction = 1f,
                previousIsLight = true,
            ),
        )
        assertFalse(
            resolveCornerIsLightSurface(
                isOverHero = true,
                isDarkTheme = true,
                grid = midTone,
                scrollDistancePx = 0f,
                heroHeightPx = 100f,
                topBarTopPx = 0f,
                topBarBottomPx = 20f,
                leftFraction = 0f,
                rightFraction = 1f,
                previousIsLight = false,
            ),
        )
        val bright = ArtistHeroLuminanceGrid(4, 4, FloatArray(16) { 0.62f })
        assertTrue(
            resolveCornerIsLightSurface(
                isOverHero = true,
                isDarkTheme = true,
                grid = bright,
                scrollDistancePx = 0f,
                heroHeightPx = 100f,
                topBarTopPx = 0f,
                topBarBottomPx = 20f,
                leftFraction = 0f,
                rightFraction = 1f,
                previousIsLight = false,
            ),
        )
        val dark = ArtistHeroLuminanceGrid(4, 4, FloatArray(16) { 0.50f })
        assertFalse(
            resolveCornerIsLightSurface(
                isOverHero = true,
                isDarkTheme = false,
                grid = dark,
                scrollDistancePx = 0f,
                heroHeightPx = 100f,
                topBarTopPx = 0f,
                topBarBottomPx = 20f,
                leftFraction = 0f,
                rightFraction = 1f,
                previousIsLight = true,
            ),
        )
        assertFalse(
            resolveCornerIsLightSurface(
                isOverHero = false,
                isDarkTheme = true,
                grid = bright,
                scrollDistancePx = 0f,
                heroHeightPx = 100f,
                topBarTopPx = 0f,
                topBarBottomPx = 20f,
                leftFraction = 0f,
                rightFraction = 1f,
                previousIsLight = true,
            ),
        )
        assertTrue(
            resolveCornerIsLightSurface(
                isOverHero = false,
                isDarkTheme = false,
                grid = dark,
                scrollDistancePx = 0f,
                heroHeightPx = 100f,
                topBarTopPx = 0f,
                topBarBottomPx = 20f,
                leftFraction = 0f,
                rightFraction = 1f,
                previousIsLight = false,
            ),
        )
        assertFalse(
            resolveCornerIsLightSurface(
                isOverHero = true,
                isDarkTheme = false,
                grid = null,
                scrollDistancePx = 0f,
                heroHeightPx = 100f,
                topBarTopPx = 0f,
                topBarBottomPx = 20f,
                leftFraction = 0f,
                rightFraction = 1f,
                previousIsLight = true,
            ),
        )
    }

    @Test
    fun `chunk top songs preserves original indices for boundary counts`() {
        assertTrue(chunkTopSongsIntoColumns(emptyList()).isEmpty())
        for (count in listOf(1, 4, 5, 8, 9)) {
            val songs = (0 until count).map { song("song_$it") }
            val columns = chunkTopSongsIntoColumns(songs)
            assertEquals((count + 3) / 4, columns.size)
            val flattened = columns.flatten()
            assertEquals((0 until count).toList(), flattened.map { it.index })
            assertEquals(songs, flattened.map { it.value })
            columns.dropLast(1).forEach { assertEquals(4, it.size) }
            assertEquals(if (count % 4 == 0) 4 else count % 4, columns.last().size)
        }
        val twoPerColumn = chunkTopSongsIntoColumns((0 until 5).map { song("s$it") }, rowsPerColumn = 2)
        assertEquals(listOf(2, 2, 1), twoPerColumn.map { it.size })
        assertEquals(listOf(4), twoPerColumn.last().map { it.index })
    }

    @Test
    fun `discography sections merge eps and singles dedupe omit empties and mark appears on`() {
        val sections = listOf(
            ArtistDiscographySection(ArtistReleaseCategory.OTHER, persistentListOf(album("other1"))),
            ArtistDiscographySection(ArtistReleaseCategory.LIVE, persistentListOf(album("live1"))),
            ArtistDiscographySection(
                ArtistReleaseCategory.SINGLE,
                persistentListOf(album("single1", year = 2018), album("ep1", year = 2010)),
            ),
            ArtistDiscographySection(
                ArtistReleaseCategory.EP,
                persistentListOf(album("ep1", year = 2010), album("ep2", year = 2020)),
            ),
            ArtistDiscographySection(ArtistReleaseCategory.ALBUM, persistentListOf(album("album1"))),
            ArtistDiscographySection(ArtistReleaseCategory.COMPILATION, persistentListOf()),
            ArtistDiscographySection(ArtistReleaseCategory.APPEARS_ON, persistentListOf(album("appears1"))),
        )
        val result = buildArtistUiDiscographySections(sections, ArtistAlbumSortOrder.RELEASE_YEAR_ASC)
        assertEquals(
            listOf(
                ArtistUiSectionKind.ALBUMS,
                ArtistUiSectionKind.SINGLES_AND_EPS,
                ArtistUiSectionKind.LIVE,
                ArtistUiSectionKind.APPEARS_ON,
                ArtistUiSectionKind.OTHER,
            ),
            result.map { it.kind },
        )
        val singles = result.first { it.kind == ArtistUiSectionKind.SINGLES_AND_EPS }
        assertEquals(listOf("ep1", "single1", "ep2"), singles.albums.map { it.id })
        assertFalse(singles.showPrimaryArtistSubtitle)
        for (section in result) {
            assertEquals(section.kind == ArtistUiSectionKind.APPEARS_ON, section.showPrimaryArtistSubtitle)
            assertTrue(section.albums.isNotEmpty())
        }
        val emptyResult = buildArtistUiDiscographySections(emptyList(), ArtistAlbumSortOrder.Default)
        assertTrue(emptyResult.isEmpty())
    }

    @Test
    fun `song subtitle joins album and positive year and omits blanks`() {
        assertEquals("Album · 2023", formatArtistSongSubtitle(song("a", albumTitle = "  Album  ", year = 2023)))
        assertEquals("Album", formatArtistSongSubtitle(song("b", albumTitle = "Album", year = 0)))
        assertEquals("Album", formatArtistSongSubtitle(song("c", albumTitle = "Album", year = null)))
        assertEquals("2001", formatArtistSongSubtitle(song("d", albumTitle = "   ", year = 2001)))
        assertNull(formatArtistSongSubtitle(song("e", albumTitle = null, year = null)))
        assertNull(formatArtistSongSubtitle(song("f", albumTitle = "  ", year = 0)))
    }
}
