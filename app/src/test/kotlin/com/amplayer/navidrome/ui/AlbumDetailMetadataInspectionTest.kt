package com.amplayer.navidrome.ui

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import com.amplayer.navidrome.automation.ui.AppUiAutomationDetailAndServerSupport
import com.amplayer.navidrome.automation.ui.RegisteredScrollContainer
import com.amplayer.navidrome.automation.ui.RegisteredUiTarget
import com.amplayer.navidrome.automation.ui.UiAutomationRegistry
import com.amplayer.navidrome.core.designsystem.theme.AlbumBackdropPalette
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.ui.album.ALBUM_HERO_METADATA_DOT_GAP
import com.amplayer.navidrome.ui.album.AlbumExplicitBadgeColors
import com.amplayer.navidrome.ui.album.computeAlbumHeroMetadataLines
import com.amplayer.navidrome.ui.artwork.resolveAlbumDetailInkPaletteForBlend
import com.amplayer.navidrome.ui.library.LibraryAutomationContributor
import kotlinx.collections.immutable.persistentListOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class AlbumDetailMetadataInspectionTest {

    private val serverId = ServerId("plugin:demo@1")

    @Test
    fun `computeAlbumHeroMetadataLines keeps single line when fitting and wraps cleanly without dangling dots`() {
        assertEquals(emptyList<List<Int>>(), computeAlbumHeroMetadataLines(intArrayOf(), dotWidth = 8, dotGapPx = 16, maxWidth = 400))

        // [genre=80, year=70, atmos=160, lossless=90] with dotSpan = 16*2 + 8 = 40 -> total = 80+40+70+40+160+40+90 = 520
        val widths = intArrayOf(80, 70, 160, 90)
        assertEquals(
            listOf(listOf(0, 1, 2, 3)),
            computeAlbumHeroMetadataLines(widths, dotWidth = 8, dotGapPx = 16, maxWidth = 540),
        )

        // Narrow screen (360px): line 1 = 80 + 40 + 70 = 190 (adding +40+160=390 > 360 -> wrap),
        // line 2 = 160 + 40 + 90 = 290 <= 360
        assertEquals(
            listOf(listOf(0, 1), listOf(2, 3)),
            computeAlbumHeroMetadataLines(widths, dotWidth = 8, dotGapPx = 16, maxWidth = 360),
        )

        // Very narrow screen with oversized unit still terminates and isolates oversized unit on its own line
        assertEquals(
            listOf(listOf(0), listOf(1), listOf(2), listOf(3)),
            computeAlbumHeroMetadataLines(widths, dotWidth = 8, dotGapPx = 16, maxWidth = 100),
        )

        assertTrue(ALBUM_HERO_METADATA_DOT_GAP.value in 5.0f..6.0f)
    }

    @Test
    fun `explicit badge colors interpolate continuously from AlbumDetailInkPalette with zero snap`() {
        val lightBackdrop = AlbumBackdropPalette(
            coverArtId = "cov-light",
            backgroundColor = Color(0xFFF5F5F7),
            isLightBackdrop = true,
            isAchromatic = true,
            tone = 96f,
        )
        val p0 = resolveAlbumDetailInkPaletteForBlend(lightBackdrop, meltIsLightBackdrop = false, blend = 0f)
        val p49 = resolveAlbumDetailInkPaletteForBlend(lightBackdrop, meltIsLightBackdrop = false, blend = 0.49f)
        val p51 = resolveAlbumDetailInkPaletteForBlend(lightBackdrop, meltIsLightBackdrop = false, blend = 0.51f)
        val p1 = resolveAlbumDetailInkPaletteForBlend(lightBackdrop, meltIsLightBackdrop = false, blend = 1f)

        val c0 = AlbumExplicitBadgeColors.fromInkPalette(p0)
        val c49 = AlbumExplicitBadgeColors.fromInkPalette(p49)
        val c51 = AlbumExplicitBadgeColors.fromInkPalette(p51)
        val c1 = AlbumExplicitBadgeColors.fromInkPalette(p1)

        assertTrue(c0.contentColor.red < 0.1f)
        assertTrue(c1.contentColor.red > 0.95f)
        assertTrue(
            "Explicit badge container snapped across 0.49 -> 0.51",
            abs(c51.containerColor.red - c49.containerColor.red) < 0.03f,
        )
        assertTrue(
            "Explicit badge text snapped across 0.49 -> 0.51",
            abs(c51.contentColor.red - c49.contentColor.red) < 0.03f,
        )
    }

    @Test
    fun `library automation contributor registers all six album detail metadata targets and navigation edges`() {
        val contributor = LibraryAutomationContributor()
        val targets = contributor.targets().associateBy { it.id }
        val edges = contributor.edges().associateBy { it.nodeId }
        val required = listOf(
            "library.album.detail.metadata",
            "library.album.detail.description",
            "library.album.detail.description.toggle",
            "library.album.detail.footer",
            "library.album.detail.copyright",
            "library.album.detail.release_info",
        )
        for (id in required) {
            val descriptor = targets[id]
            assertNotNull("Missing target descriptor '$id'", descriptor)
            assertTrue(
                "Target '$id' must declare supportedVia library.album.detail",
                "library.album.detail" in descriptor!!.supportedVia,
            )
            val edge = edges[id]
            assertNotNull("Missing navigation edge for '$id'", edge)
            assertEquals("library.album.detail", edge!!.parentId)
            assertEquals(
                com.amplayer.navidrome.core.automation.navigation.UiNavigationPlanner.STEP_SCROLL_TO_TARGET,
                edge.entryAction,
            )
        }
    }

    @Test
    fun `buildAlbumDetailInspection exposes full metadata, explicit, copyright, release details, and paging state`() {
        val container = RegisteredScrollContainer(
            containerId = "library.album.detail",
            listState = LazyListState(firstVisibleItemIndex = 0, firstVisibleItemScrollOffset = 0),
            collapseStartDp = 240f,
            pinThresholdDp = 285f,
            collapseEndDp = 315f,
        )
        val registry = UiAutomationRegistry()
        registry.registerTarget(
            registeredTarget(1L, "library.album.detail.description", label = "Rich album notes", selected = true),
        )
        registry.registerTarget(
            registeredTarget(2L, "library.album.detail.metadata", label = "Pop · 2023 · Lossless"),
        )
        registry.registerTarget(
            registeredTarget(3L, "library.album.detail.copyright", label = "℗ 2023 Example Records", selected = false),
        )
        registry.registerTarget(
            registeredTarget(4L, "library.album.detail.release_info", label = "Release Details", selected = true),
        )

        val album = Album(
            id = "alb-83",
            serverId = serverId,
            title = "Midnight Deluxe",
            displayArtist = "Artist",
            year = 2023,
            originalReleaseDate = "2023-10-27",
            genres = persistentListOf("Pop", "Synthpop"),
            songCount = 24,
            description = "<p>Rich &amp; detailed album notes.</p>",
            isExplicit = null,
            copyright = "℗ 2023 Example Records\n© 2023 Example Records",
            recordLabel = "Independent Press",
            releaseVersion = "Deluxe Edition",
        )
        val songs = listOf(
            Song(id = "s1", serverId = serverId, title = "Track 1", displayArtist = "Artist", suffix = "flac", isExplicit = true),
            Song(id = "s2", serverId = serverId, title = "Track 2", displayArtist = "Artist", suffix = "flac", isExplicit = false),
        )

        val inspection = AppUiAutomationDetailAndServerSupport.buildAlbumDetailInspection(
            container = container,
            density = 3f,
            settled = true,
            entityId = album.id,
            album = album,
            songs = songs,
            hasMoreSongs = true,
            isLoadingMoreSongs = false,
            registry = registry,
        )

        assertTrue(inspection.found)
        assertEquals("true", inspection.properties["hasDescription"])
        assertEquals("true", inspection.properties["descriptionExpanded"])
        assertEquals("null", inspection.properties["albumExplicitRaw"])
        assertEquals("true", inspection.properties["albumExplicitEffective"])
        assertEquals("1", inspection.properties["explicitTrackCount"])
        assertEquals("true", inspection.properties["hasExplicitTracks"])
        assertEquals("Pop / Synthpop", inspection.properties["metadataGenre"])
        assertEquals("2023", inspection.properties["metadataYear"])
        assertEquals("2023-10-27", inspection.properties["metadataReleaseDate"])
        assertEquals("Lossless", inspection.properties["metadataQualityBadges"])
        assertEquals("Pop · 2023 · Lossless", inspection.properties["metadataText"])
        assertEquals("true", inspection.properties["hasCopyright"])
        assertEquals("false", inspection.properties["copyrightExpanded"])
        assertEquals("true", inspection.properties["hasRecordLabel"])
        assertEquals("Independent Press", inspection.properties["recordLabel"])
        assertEquals("true", inspection.properties["hasReleaseDetails"])
        assertEquals("true", inspection.properties["releaseDetailsExpanded"])
        assertEquals("2", inspection.properties["loadedTrackCount"])
        assertEquals("24", inspection.properties["totalTrackCount"])
        assertEquals("true", inspection.properties["hasKnownTotalTrackCount"])
        assertEquals("true", inspection.properties["hasMoreSongs"])
        assertEquals("false", inspection.properties["isLoadingMoreSongs"])

        // Unknown total while paged reports totalTrackCount=unknown and clean explicit override stays false
        val unknownTotalCleanAlbum = album.copy(songCount = 0, isExplicit = false, recordLabel = "Example Records")
        val partialInspection = AppUiAutomationDetailAndServerSupport.buildAlbumDetailInspection(
            container = container,
            density = 3f,
            settled = true,
            entityId = album.id,
            album = unknownTotalCleanAlbum,
            songs = songs,
            hasMoreSongs = true,
            isLoadingMoreSongs = true,
            registry = null,
        )
        assertEquals("false", partialInspection.properties["albumExplicitRaw"])
        assertEquals("false", partialInspection.properties["albumExplicitEffective"])
        assertEquals("unknown", partialInspection.properties["totalTrackCount"])
        assertEquals("false", partialInspection.properties["hasKnownTotalTrackCount"])
        assertEquals("true", partialInspection.properties["isLoadingMoreSongs"])
        assertEquals("false", partialInspection.properties["hasRecordLabel"])
        assertEquals("", partialInspection.properties["recordLabel"])
    }

    private fun registeredTarget(
        token: Long,
        id: String,
        label: String,
        selected: Boolean? = null,
    ): RegisteredUiTarget = RegisteredUiTarget(
        token = token,
        targetId = id,
        role = "section",
        label = label,
        dataId = null,
        entryId = null,
        occurrence = null,
        enabled = true,
        checked = null,
        selected = selected,
        value = null,
        interactive = true,
        onClick = null,
        onLongClick = null,
        onSetSlider = null,
        onInputText = null,
        initialBoundsPx = Rect(0f, 0f, 300f, 80f),
    )
}
