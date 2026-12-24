package com.amplayer.navidrome.ui.artist

import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.ArtistAlbumSortOrder
import com.amplayer.navidrome.core.model.ArtistDiscographySection
import com.amplayer.navidrome.core.model.ArtistReleaseCategory
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.source.PluginArtistActionCapabilities
import com.amplayer.navidrome.core.source.PluginArtistFollowCapability
import com.amplayer.navidrome.core.source.PluginArtistHeroImage
import com.amplayer.navidrome.ui.resolveArtistIsFavorite
import com.amplayer.navidrome.ui.resolveDetailCornerGlassSpec
import com.amplayer.navidrome.core.source.PluginArtistSectionKind
import com.amplayer.navidrome.core.source.PluginArtistSectionSpec
import com.amplayer.navidrome.core.source.PluginArtistSectionsResult
import com.amplayer.navidrome.core.source.PluginItemType
import com.amplayer.navidrome.core.source.PluginNormalizedPoint
import com.amplayer.navidrome.core.source.PluginShelfItem
import com.amplayer.navidrome.ui.browse.PluginArtistSectionPaginationState
import com.amplayer.navidrome.ui.browse.PluginArtistSectionsLoadState
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ArtistDetailRedesignMathTest {

    private val serverId = ServerId("srv")
    private val pluginServerId = ServerId("plugin:demo")

    private fun album(id: String, title: String = id, year: Int? = null): Album =
        Album(id = id, serverId = serverId, title = title, displayArtist = "Artist", year = year)

    private fun song(id: String, albumTitle: String? = null, year: Int? = null): Song =
        Song(id = id, serverId = serverId, title = id, displayArtist = "Artist", albumTitle = albumTitle, year = year)

    private fun artist(id: String, name: String = id): Artist =
        Artist(id = id, serverId = pluginServerId, name = name)

    private fun playlist(id: String, name: String = id): Playlist =
        Playlist(id = id, serverId = pluginServerId, name = name)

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
        assertEquals(10.dp, metrics.cardCornerRadius)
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
    fun `luminance bottom edge samples last row instead of flashing zero`() {
        val brightGrid = ArtistHeroLuminanceGrid(4, 4, FloatArray(16) { 0.85f })
        val bottomEdgeLum = sampleRegionLuminance(brightGrid, 0f, 1f, topFraction = 1f, bottomFraction = 1f)
        assertEquals(0.85f, bottomEdgeLum, 0.001f)
        assertTrue(
            resolveCornerIsLightSurface(
                isOverHero = true,
                isDarkTheme = true,
                grid = brightGrid,
                scrollDistancePx = 200f,
                heroHeightPx = 100f,
                topBarTopPx = 10f,
                topBarBottomPx = 30f,
                leftFraction = 0f,
                rightFraction = 0.5f,
                previousIsLight = true,
            ),
        )
    }

    @Test
    fun `luminance resolves hysteresis band and non-overlay theme fallback`() {
        val midTone = ArtistHeroLuminanceGrid(4, 4, FloatArray(16) { 0.56f })
        assertTrue(
            resolveCornerIsLightSurface(
                isOverHero = true, isDarkTheme = true, grid = midTone,
                scrollDistancePx = 0f, heroHeightPx = 100f, topBarTopPx = 0f, topBarBottomPx = 20f,
                leftFraction = 0f, rightFraction = 1f, previousIsLight = true,
            ),
        )
        assertFalse(
            resolveCornerIsLightSurface(
                isOverHero = true, isDarkTheme = true, grid = midTone,
                scrollDistancePx = 0f, heroHeightPx = 100f, topBarTopPx = 0f, topBarBottomPx = 20f,
                leftFraction = 0f, rightFraction = 1f, previousIsLight = false,
            ),
        )
        val bright = ArtistHeroLuminanceGrid(4, 4, FloatArray(16) { 0.62f })
        assertTrue(
            resolveCornerIsLightSurface(
                isOverHero = true, isDarkTheme = true, grid = bright,
                scrollDistancePx = 0f, heroHeightPx = 100f, topBarTopPx = 0f, topBarBottomPx = 20f,
                leftFraction = 0f, rightFraction = 1f, previousIsLight = false,
            ),
        )
        val dark = ArtistHeroLuminanceGrid(4, 4, FloatArray(16) { 0.50f })
        assertFalse(
            resolveCornerIsLightSurface(
                isOverHero = true, isDarkTheme = false, grid = dark,
                scrollDistancePx = 0f, heroHeightPx = 100f, topBarTopPx = 0f, topBarBottomPx = 20f,
                leftFraction = 0f, rightFraction = 1f, previousIsLight = true,
            ),
        )
        assertFalse(
            resolveCornerIsLightSurface(
                isOverHero = false, isDarkTheme = true, grid = bright,
                scrollDistancePx = 0f, heroHeightPx = 100f, topBarTopPx = 0f, topBarBottomPx = 20f,
                leftFraction = 0f, rightFraction = 1f, previousIsLight = true,
            ),
        )
        assertTrue(
            resolveCornerIsLightSurface(
                isOverHero = false, isDarkTheme = false, grid = dark,
                scrollDistancePx = 0f, heroHeightPx = 100f, topBarTopPx = 0f, topBarBottomPx = 20f,
                leftFraction = 0f, rightFraction = 1f, previousIsLight = false,
            ),
        )
        assertFalse(
            resolveCornerIsLightSurface(
                isOverHero = true, isDarkTheme = false, grid = null,
                scrollDistancePx = 0f, heroHeightPx = 100f, topBarTopPx = 0f, topBarBottomPx = 20f,
                leftFraction = 0f, rightFraction = 1f, previousIsLight = true,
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

    @Test
    fun `hero image selection prefers target aspect ratio and maps focal point alignment`() {
        val wide = PluginArtistHeroImage(url = "https://img/wide", width = 1920, height = 1080)
        val smallSquare = PluginArtistHeroImage(url = "https://img/sq_small", width = 600, height = 600)
        val largeSquare = PluginArtistHeroImage(
            url = "https://img/sq_large",
            width = 1200,
            height = 1200,
            focalPoint = PluginNormalizedPoint(0.5f, 0.25f),
        )
        val picked = selectBestArtistHeroImage(listOf(wide, smallSquare, largeSquare), targetAspectRatio = 1f)
        assertEquals("https://img/sq_large", picked?.url)
        assertEquals(Alignment.Center, resolveHeroImageAlignment(null))
        val alignment = resolveHeroImageAlignment(picked?.focalPoint) as BiasAlignment
        assertEquals(0f, alignment.horizontalBias, 0.001f)
        assertEquals(-0.5f, alignment.verticalBias, 0.001f)
    }

    @Test
    fun `plugin artist sections override matching rails collapse empties and preserve ranking flag`() {
        val defaultAlbums = persistentListOf(
            ArtistUiDiscographySection(ArtistUiSectionKind.ALBUMS, persistentListOf(album("default_a1")), false),
            ArtistUiDiscographySection(ArtistUiSectionKind.LIVE, persistentListOf(album("default_live1")), false),
        )
        val plainFallback = resolveArtistPageSections(
            pluginSectionsState = PluginArtistSectionsLoadState.Undeclared,
            defaultTopSongs = persistentListOf(song("plain1")),
            pluginInfoTopSongs = persistentListOf(),
            defaultDiscographySections = defaultAlbums,
            defaultSimilarArtists = persistentListOf(artist("sim_default")),
            infoHeroImages = persistentListOf(),
            infoLatestRelease = null,
            infoFeaturedRelease = null,
            isPluginSource = true,
        )
        assertFalse(plainFallback.isRankedTopSongs)
        assertEquals(listOf("plain1"), plainFallback.topSongs.map { it.id })
        assertEquals(2, plainFallback.discographySections.size)

        val topSongsSpec = PluginArtistSectionSpec(
            id = "top",
            kind = PluginArtistSectionKind.TOP_SONGS,
            title = "Top Songs",
            itemType = PluginItemType.SONG,
            items = persistentListOf(PluginShelfItem.SongItem(song("ranked1"))),
        )
        val albumsOverrideSpec = PluginArtistSectionSpec(
            id = "albums",
            kind = PluginArtistSectionKind.ALBUMS,
            title = "Albums",
            itemType = PluginItemType.ALBUM,
            items = persistentListOf(PluginShelfItem.AlbumItem(album("plugin_a1"))),
        )
        val emptyCustomSpec = PluginArtistSectionSpec(
            id = "empty_custom",
            kind = PluginArtistSectionKind.EDITORIAL,
            title = "Empty Editorial",
            itemType = PluginItemType.PLAYLIST,
            items = persistentListOf(),
            isEnd = true,
        )
        val playlistSpec = PluginArtistSectionSpec(
            id = "playlists",
            kind = PluginArtistSectionKind.PLAYLISTS,
            title = "Artist Playlists",
            itemType = PluginItemType.PLAYLIST,
            items = persistentListOf(PluginShelfItem.PlaylistItem(playlist("pl1"))),
        )
        val loadedState = PluginArtistSectionsLoadState.Loaded(
            result = PluginArtistSectionsResult(
                sections = persistentListOf(topSongsSpec, albumsOverrideSpec, emptyCustomSpec, playlistSpec),
            ),
            sectionStates = persistentMapOf(
                "top" to PluginArtistSectionPaginationState("top", PluginItemType.SONG, topSongsSpec.items),
                "albums" to PluginArtistSectionPaginationState("albums", PluginItemType.ALBUM, albumsOverrideSpec.items),
                "empty_custom" to PluginArtistSectionPaginationState("empty_custom", PluginItemType.PLAYLIST, persistentListOf()),
                "playlists" to PluginArtistSectionPaginationState("playlists", PluginItemType.PLAYLIST, playlistSpec.items),
            ),
        )
        val merged = resolveArtistPageSections(
            pluginSectionsState = loadedState,
            defaultTopSongs = persistentListOf(song("plain1")),
            pluginInfoTopSongs = persistentListOf(),
            defaultDiscographySections = defaultAlbums,
            defaultSimilarArtists = persistentListOf(artist("sim_default")),
            infoHeroImages = persistentListOf(),
            infoLatestRelease = null,
            infoFeaturedRelease = null,
            isPluginSource = true,
        )
        assertTrue(merged.isRankedTopSongs)
        assertEquals(listOf("ranked1"), merged.topSongs.map { it.id })
        assertEquals(listOf("albums", "playlists"), merged.pluginSections.map { it.id })
        assertEquals(listOf(ArtistUiSectionKind.LIVE), merged.discographySections.map { it.kind })
    }

    @Test
    fun `withHardwareBitmapCopy copies hardware bitmaps recycles only temp copy and leaves caller intact`() {
        class FakeBitmap(val hardware: Boolean, var recycled: Boolean = false)

        val hwSource = FakeBitmap(hardware = true)
        val tempSoft = FakeBitmap(hardware = false)
        var copyCount = 0
        var blockBitmap: FakeBitmap? = null
        val result = withHardwareBitmapCopy(
            bitmap = hwSource,
            isHardware = { it.hardware },
            copyToSoftware = {
                copyCount += 1
                tempSoft
            },
            recycle = { it.recycled = true },
            block = { readable ->
                blockBitmap = readable
                "sampled"
            },
        )
        assertEquals("sampled", result)
        assertEquals(1, copyCount)
        assertTrue(blockBitmap === tempSoft)
        assertTrue(tempSoft.recycled)
        assertFalse(hwSource.recycled)

        val swSource = FakeBitmap(hardware = false)
        var swCopyCount = 0
        var swBlockBitmap: FakeBitmap? = null
        val swResult = withHardwareBitmapCopy(
            bitmap = swSource,
            isHardware = { it.hardware },
            copyToSoftware = {
                swCopyCount += 1
                FakeBitmap(hardware = false)
            },
            recycle = { it.recycled = true },
            block = { readable ->
                swBlockBitmap = readable
                42
            },
        )
        assertEquals(42, swResult)
        assertEquals(0, swCopyCount)
        assertTrue(swBlockBitmap === swSource)
        assertFalse(swSource.recycled)

        val failingTemp = FakeBitmap(hardware = false)
        val threw = runCatching {
            withHardwareBitmapCopy(
                bitmap = hwSource,
                isHardware = { it.hardware },
                copyToSoftware = { failingTemp },
                recycle = { it.recycled = true },
                block = { error("decode failure") },
            )
        }.isFailure
        assertTrue(threw)
        assertTrue(failingTemp.recycled)
        assertFalse(hwSource.recycled)

        var nullBlockCalled = false
        val nullCopyRes = withHardwareBitmapCopy(
            bitmap = hwSource,
            isHardware = { it.hardware },
            copyToSoftware = { null },
            recycle = { it.recycled = true },
            block = {
                nullBlockCalled = true
                "unreachable"
            },
        )
        assertNull(nullCopyRes)
        assertFalse(nullBlockCalled)
        assertFalse(hwSource.recycled)
    }

    @Test
    fun `resolveArtistIsFavorite honors actionCapabilities isFollowed for both READ_WRITE and READ_ONLY`() {
        assertTrue(
            resolveArtistIsFavorite(
                artistIsStarred = false,
                actionCapabilities = PluginArtistActionCapabilities(
                    followCapability = PluginArtistFollowCapability.READ_WRITE,
                    isFollowed = true,
                ),
            ),
        )
        assertTrue(
            resolveArtistIsFavorite(
                artistIsStarred = false,
                actionCapabilities = PluginArtistActionCapabilities(
                    followCapability = PluginArtistFollowCapability.READ_ONLY,
                    isFollowed = true,
                ),
            ),
        )
        assertFalse(
            resolveArtistIsFavorite(
                artistIsStarred = false,
                actionCapabilities = PluginArtistActionCapabilities(
                    followCapability = PluginArtistFollowCapability.NONE,
                    isFollowed = true,
                ),
            ),
        )
        assertFalse(
            resolveArtistIsFavorite(
                artistIsStarred = false,
                actionCapabilities = PluginArtistActionCapabilities(
                    followCapability = PluginArtistFollowCapability.READ_WRITE,
                    isFollowed = false,
                ),
            ),
        )
        assertTrue(resolveArtistIsFavorite(artistIsStarred = true, actionCapabilities = null))
    }

    @Test
    fun `continuous iOS 26 corner light weight composites bottom scrim and exits hero smoothly`() {
        val brightGrid = ArtistHeroLuminanceGrid(4, 4, FloatArray(16) { 0.90f })
        val darkGrid = ArtistHeroLuminanceGrid(4, 4, FloatArray(16) { 0.15f })
        val heroH = 1080f
        val scrimH = 260f
        val topBarTop = 100f
        val topBarBottom = 210f

        // Bottom black gradient reduces bright hero luminance over the bottom 34%
        assertEquals(0f, computeArtistIos26BottomScrimAlpha(0.50f), 1e-4f)
        assertEquals(0.28f, computeArtistIos26BottomScrimAlpha(0.83f), 0.01f)
        assertEquals(0.56f, computeArtistIos26BottomScrimAlpha(1.00f), 1e-4f)

        val brightTopWeight = computeArtistCornerLightWeight(
            grid = brightGrid, hasHeroImage = true, heroGridReadyFraction = 1f, isDarkTheme = true,
            scrollDistancePx = 0f, heroHeightPx = heroH, scrimHeightPx = scrimH,
            topBarTopPx = topBarTop, topBarBottomPx = topBarBottom, leftFraction = 0.04f, rightFraction = 0.18f,
        )
        val brightBottomWeight = computeArtistCornerLightWeight(
            grid = brightGrid, hasHeroImage = true, heroGridReadyFraction = 1f, isDarkTheme = true,
            scrollDistancePx = 860f, heroHeightPx = heroH, scrimHeightPx = scrimH,
            topBarTopPx = topBarTop, topBarBottomPx = topBarBottom, leftFraction = 0.04f, rightFraction = 0.18f,
        )
        assertEquals(1f, brightTopWeight, 1e-4f)
        assertTrue("Bottom black gradient must darken bright hero weight ($brightBottomWeight)", brightBottomWeight < 0.5f)

        // Hero exit progress ramps monotonically and reversibly over [heroH - scrimH, heroH - topBarTop]
        val exitSamples = (800..1020 step 20).map { s ->
            computeArtistIos26HeroExitProgress(s.toFloat(), heroH, scrimH, topBarTop)
        }
        assertEquals(0f, exitSamples.first(), 1e-4f)
        assertEquals(1f, exitSamples.last(), 1e-4f)
        for (i in 0 until exitSamples.lastIndex) {
            assertTrue(exitSamples[i] <= exitSamples[i + 1] + 1e-5f)
        }
        assertEquals(
            exitSamples[4],
            computeArtistIos26HeroExitProgress(880f, heroH, scrimH, topBarTop),
            1e-5f,
        )

        // Dark hero on Light theme transitions smoothly without any single-step jump
        val lightThemeSteps = (0..1100 step 20).map { s ->
            computeArtistCornerLightWeight(
                grid = darkGrid, hasHeroImage = true, heroGridReadyFraction = 1f, isDarkTheme = false,
                scrollDistancePx = s.toFloat(), heroHeightPx = heroH, scrimHeightPx = scrimH,
                topBarTopPx = topBarTop, topBarBottomPx = topBarBottom, leftFraction = 0.04f, rightFraction = 0.18f,
            )
        }
        assertEquals(0f, lightThemeSteps.first(), 1e-4f)
        assertEquals(1f, lightThemeSteps.last(), 1e-4f)
        for (i in 0 until lightThemeSteps.lastIndex) {
            val delta = kotlin.math.abs(lightThemeSteps[i + 1] - lightThemeSteps[i])
            assertTrue("Unexpected cliff of $delta between steps $i and ${i + 1}", delta < 0.25f)
        }

        // Cold load with image still decoding stays dark (0f) instead of flashing Light canvas (1f)
        val coldLoading = computeArtistCornerLightWeight(
            grid = null, hasHeroImage = true, heroGridReadyFraction = 0f, isDarkTheme = false,
            scrollDistancePx = 0f, heroHeightPx = heroH, scrimHeightPx = scrimH,
            topBarTopPx = topBarTop, topBarBottomPx = topBarBottom, leftFraction = 0.04f, rightFraction = 0.18f,
        )
        assertEquals(0f, coldLoading, 1e-4f)
    }

    @Test
    fun `bilinear luminance sampling interpolates smoothly across grid cell boundaries`() {
        val values = FloatArray(16) { idx -> if (idx / 4 < 2) 0.1f else 0.9f }
        val grid = ArtistHeroLuminanceGrid(4, 4, values)
        val s1 = sampleRegionLuminanceBilinear(grid, 0f, 1f, 0.30f, 0.40f)
        val s2 = sampleRegionLuminanceBilinear(grid, 0f, 1f, 0.45f, 0.55f)
        val s3 = sampleRegionLuminanceBilinear(grid, 0f, 1f, 0.60f, 0.70f)
        assertTrue(s1 < s2 && s2 < s3)
        assertEquals(0.5f, s2, 0.05f)
    }

    @Test
    fun `parseArtistFullListDestination round-trips all destination route keys and rejects unknown routes`() {
        val pluginSection = ArtistResolvedPluginSection(
            id = "featured_mv",
            kind = PluginArtistSectionKind.CUSTOM,
            title = "Featured Videos",
            itemType = PluginItemType.ALBUM,
            items = persistentListOf(),
        )
        val topSongsPlugin = ArtistResolvedPluginSection(
            id = "top_tracks",
            kind = PluginArtistSectionKind.TOP_SONGS,
            title = "Popular Tracks",
            itemType = PluginItemType.SONG,
            items = persistentListOf(),
        )
        val page = ArtistResolvedPageData(
            topSongsPluginSection = topSongsPlugin,
            pluginSections = persistentListOf(pluginSection),
        )

        assertEquals(
            ArtistFullListDestination.Songs,
            parseArtistFullListDestination(ArtistFullListDestination.Songs.routeKey, page),
        )
        assertEquals(
            ArtistFullListDestination.SimilarArtists,
            parseArtistFullListDestination(ArtistFullListDestination.SimilarArtists.routeKey, page),
        )
        for (kind in ArtistUiSectionKind.entries) {
            val dest = ArtistFullListDestination.Discography(kind)
            assertEquals(dest, parseArtistFullListDestination(dest.routeKey, page))
        }
        val pluginDest = ArtistFullListDestination.PluginSection("featured_mv", "Featured Videos")
        assertEquals(pluginDest, parseArtistFullListDestination(pluginDest.routeKey, page))
        assertEquals(
            ArtistFullListDestination.PluginSection("top_tracks", "Popular Tracks"),
            parseArtistFullListDestination("section_all:plugin:top_tracks", page),
        )
        assertNull(parseArtistFullListDestination("section_all:disc:UNKNOWN_KIND", page))
        assertNull(parseArtistFullListDestination("section_all:plugin:missing_id", page))
        assertNull(parseArtistFullListDestination("artist:root", page))
    }

    @Test
    fun `artist shared top chrome snaps faceRecipe weight and scrim base color during slide while interpolating fills`() {
        val darkHero = resolveDetailCornerGlassSpec(isLightSurface = false, palette = null, isOverHeroArtwork = true)
        val lightCanvas = resolveDetailCornerGlassSpec(isLightSurface = true, palette = null, isOverHeroArtwork = false)

        // During PUSH (isSectionAllOpen = true, isSectionTransitioning = true):
        // lightSurfaceWeight stays locked to target (1f) across every frame for 100% RenderEffect cache hit,
        // while primaryFill and iconTint interpolate smoothly between endpoints.
        val pushEarly = resolveArtistLeftCornerSpec(darkHero, lightCanvas, 0.2f, isSectionAllOpen = true, isSectionTransitioning = true)
        val pushMid = resolveArtistLeftCornerSpec(darkHero, lightCanvas, 0.5f, isSectionAllOpen = true, isSectionTransitioning = true)
        val pushLate = resolveArtistLeftCornerSpec(darkHero, lightCanvas, 0.8f, isSectionAllOpen = true, isSectionTransitioning = true)
        assertEquals(lightCanvas.lightSurfaceWeight, pushEarly.lightSurfaceWeight, 1e-4f)
        assertEquals(lightCanvas.lightSurfaceWeight, pushMid.lightSurfaceWeight, 1e-4f)
        assertEquals(lightCanvas.lightSurfaceWeight, pushLate.lightSurfaceWeight, 1e-4f)
        assertTrue(pushEarly.iconTint != pushMid.iconTint && pushMid.iconTint != pushLate.iconTint)
        assertTrue(pushEarly.primaryFill != pushMid.primaryFill && pushMid.primaryFill != pushLate.primaryFill)

        // During POP (isSectionAllOpen = false, isSectionTransitioning = true):
        // lightSurfaceWeight locks to root target (0f) across all frames.
        val popMid = resolveArtistLeftCornerSpec(darkHero, lightCanvas, 0.5f, isSectionAllOpen = false, isSectionTransitioning = true)
        assertEquals(darkHero.lightSurfaceWeight, popMid.lightSurfaceWeight, 1e-4f)

        // Scrim base color stays constant throughout PUSH and POP -> 0 TopProgressiveScrimBrushCache misses.
        val ios27Tint = Color(0xFF1E2233)
        val canvas = Color(0xFF000000)
        for (p in listOf(0.05f, 0.35f, 0.50f, 0.85f)) {
            assertEquals(canvas, resolveArtistScrimBaseColor(ios27Tint, canvas, p, isSectionAllOpen = true, isSectionTransitioning = true))
            assertEquals(ios27Tint, resolveArtistScrimBaseColor(ios27Tint, canvas, p, isSectionAllOpen = false, isSectionTransitioning = true))
        }

        // Trailing backdrop sampling is gated during either outer nav or section slide.
        assertFalse(canArtistTrailingSampleBackdrop(isNavTransitioning = true, isSectionTransitioning = false, buttonsCanSampleBackdrop = true, slideCover = 0f))
        assertFalse(canArtistTrailingSampleBackdrop(isNavTransitioning = false, isSectionTransitioning = true, buttonsCanSampleBackdrop = true, slideCover = 0.2f))
        assertFalse(canArtistTrailingSampleBackdrop(isNavTransitioning = false, isSectionTransitioning = false, buttonsCanSampleBackdrop = false, slideCover = 0f))
        assertFalse(canArtistTrailingSampleBackdrop(isNavTransitioning = false, isSectionTransitioning = false, buttonsCanSampleBackdrop = true, slideCover = 0.995f))
        assertTrue(canArtistTrailingSampleBackdrop(isNavTransitioning = false, isSectionTransitioning = false, buttonsCanSampleBackdrop = true, slideCover = 0f))
    }
}
