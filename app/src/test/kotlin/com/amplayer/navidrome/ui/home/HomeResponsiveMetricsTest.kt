package com.amplayer.navidrome.ui.home

import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.source.PluginHomeSectionDisplayStyle
import com.amplayer.navidrome.core.source.PluginHomeShelfFeed
import com.amplayer.navidrome.core.source.PluginHomeShelfSection
import com.amplayer.navidrome.core.source.PluginItemType
import com.amplayer.navidrome.core.source.PluginSectionAttribution
import com.amplayer.navidrome.core.source.PluginShelfItem
import com.amplayer.navidrome.ui.HomeSectionSpec
import com.amplayer.navidrome.ui.HomeShelfItem
import com.amplayer.navidrome.ui.plugin.toListenNowSectionsState
import kotlinx.collections.immutable.persistentListOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeResponsiveMetricsTest {

    private val serverId = ServerId.forPlugin("demo")

    @Test
    fun `reference 420W canvas reproduces exact 1 to 1 Apple Music proportions`() {
        val m = HomeResponsiveMetrics.compute(availableWidthDp = 420f, density = 3f)

        assertFalse(m.isWideViewport)
        assertEquals(20f, m.horizontalMargin.value, 0.01f)
        assertEquals(12f, m.cardGap.value, 0.01f)
        assertEquals(261f, m.portraitWidth.value, 0.01f)
        assertEquals(348f, m.portraitHeight.value, 0.01f)
        assertEquals(127f, m.portraitPeek.value, 0.01f)
        assertEquals(170f, m.squareSize.value, 0.01f)
        assertEquals(36f, m.squarePeek.value, 0.01f)
        assertEquals(3f / 4f, m.portraitAspectRatio, 1e-4f)
        assertEquals(14f, m.portraitCornerRadiusDp, 1e-4f)
        assertEquals(7f, m.squareCornerRadiusDp, 1e-4f)
        assertEquals(44f, m.headerRowMinHeight.value, 1e-4f)
        assertEquals(30f, m.avatarSize.value, 1e-4f)
        assertEquals(36f, m.headerTopOffset.value + m.headerRowMinHeight.value / 2f, 1e-4f)
        assertEquals(24f, m.avatarEndPadding.value, 1e-4f)
        assertEquals(
            420f,
            m.horizontalMargin.value + m.portraitWidth.value + m.cardGap.value + m.portraitPeek.value,
            0.5f,
        )
        assertEquals(
            420f,
            m.horizontalMargin.value + 2f * m.squareSize.value + 2f * m.cardGap.value + m.squarePeek.value,
            0.5f,
        )
    }

    @Test
    fun `360W and 390W phone widths match Issue 38 proportional table within 1 unit`() {
        val m360 = HomeResponsiveMetrics.compute(availableWidthDp = 360f, density = 3f)
        assertEquals(17.1f, m360.horizontalMargin.value, 1.0f)
        assertEquals(10.3f, m360.cardGap.value, 1.0f)
        assertEquals(223.7f, m360.portraitWidth.value, 1.0f)
        assertEquals(298.3f, m360.portraitHeight.value, 1.0f)
        assertEquals(145.7f, m360.squareSize.value, 1.0f)
        assertEquals(108.9f, m360.portraitPeek.value, 1.0f)
        assertEquals(30.9f, m360.squarePeek.value, 1.0f)
        assertEquals(3f / 4f, m360.portraitAspectRatio, 0.01f)

        val m390 = HomeResponsiveMetrics.compute(availableWidthDp = 390f, density = 3f)
        assertEquals(18.6f, m390.horizontalMargin.value, 1.0f)
        assertEquals(11.1f, m390.cardGap.value, 1.0f)
        assertEquals(242.4f, m390.portraitWidth.value, 1.0f)
        assertEquals(323.1f, m390.portraitHeight.value, 1.0f)
        assertEquals(157.9f, m390.squareSize.value, 1.0f)
        assertEquals(117.9f, m390.portraitPeek.value, 1.0f)
        assertEquals(33.4f, m390.squarePeek.value, 1.0f)
        assertEquals(3f / 4f, m390.portraitAspectRatio, 0.01f)
    }

    @Test
    fun `tablet 840W viewport clamps card dimensions and preserves 3 to 4 portrait aspect`() {
        val tablet = HomeResponsiveMetrics.compute(availableWidthDp = 840f, density = 2f)

        assertTrue(tablet.isWideViewport)
        assertTrue(tablet.portraitWidth.value <= 300f)
        assertTrue(tablet.squareSize.value <= 200f)
        assertEquals(3f / 4f, tablet.portraitAspectRatio, 0.01f)
    }

    @Test
    fun `mid-page editorial portrait style activates strictly from real eligible data and avoids hero duplication`() {
        val pl1 = HomeShelfItem.Playlist(
            Playlist(id = "pl1", serverId = serverId, name = "Chill Mix", coverArtId = "art_pl1"),
        )
        val pl2 = HomeShelfItem.Playlist(
            Playlist(id = "pl2", serverId = serverId, name = "Focus Mix", coverArtId = "art_pl2"),
        )
        val noArtPl = HomeShelfItem.Playlist(
            Playlist(id = "pl3", serverId = serverId, name = "Blank Art", coverArtId = null),
        )
        val songItem = HomeShelfItem.SongItem(
            Song(id = "s1", serverId = serverId, title = "Track", displayArtist = "Artist", albumTitle = "Alb", albumId = "a1"),
        )

        val explicitEditorial = HomeSectionSpec(
            id = "plugin_editorial",
            title = "Featured",
            items = persistentListOf(pl1, pl2),
            displayStyle = PluginHomeSectionDisplayStyle.PORTRAIT_EDITORIAL,
        )
        assertEquals(
            HomeSectionRenderStyle.PORTRAIT_EDITORIAL,
            resolveHomeSectionRenderStyle(explicitEditorial, heroItemKeys = emptySet()),
        )

        // Duplicating items already shown in Top Picks Hero falls back to square rail.
        assertEquals(
            HomeSectionRenderStyle.SQUARE_RAIL,
            resolveHomeSectionRenderStyle(explicitEditorial, heroItemKeys = setOf(pl1.stableKey, pl2.stableKey)),
        )

        // Daily playlists without an explicit PORTRAIT_EDITORIAL hint stay on the square rail.
        val defaultDailyPlaylists = HomeSectionSpec(
            id = "plugin_daily_playlists",
            title = "Daily Playlists",
            items = persistentListOf(pl1, pl2),
            displayStyle = PluginHomeSectionDisplayStyle.AUTO,
        )
        assertEquals(
            HomeSectionRenderStyle.SQUARE_RAIL,
            resolveHomeSectionRenderStyle(defaultDailyPlaylists, heroItemKeys = emptySet()),
        )

        val forcedSquare = defaultDailyPlaylists.copy(
            displayStyle = PluginHomeSectionDisplayStyle.SQUARE_RAIL,
        )
        assertEquals(
            HomeSectionRenderStyle.SQUARE_RAIL,
            resolveHomeSectionRenderStyle(forcedSquare, heroItemKeys = emptySet()),
        )

        // Explicit PORTRAIT_EDITORIAL on plugin_daily_playlists still activates when eligible.
        val explicitDailyEditorial = defaultDailyPlaylists.copy(
            displayStyle = PluginHomeSectionDisplayStyle.PORTRAIT_EDITORIAL,
        )
        assertEquals(
            HomeSectionRenderStyle.PORTRAIT_EDITORIAL,
            resolveHomeSectionRenderStyle(explicitDailyEditorial, heroItemKeys = emptySet()),
        )

        // Eligible album shelf with explicit PORTRAIT_EDITORIAL also activates, and respects guards.
        val album1 = HomeShelfItem.Album(
            Album(id = "a1", serverId = serverId, title = "Midnight", displayArtist = "Artist A", coverArtId = "art_a1"),
        )
        val album2 = HomeShelfItem.Album(
            Album(id = "a2", serverId = serverId, title = "Daybreak", displayArtist = "Artist B", coverArtId = "art_a2"),
        )
        val explicitAlbumEditorial = HomeSectionSpec(
            id = "plugin_featured_albums",
            title = "Featured Albums",
            items = persistentListOf(album1, album2),
            displayStyle = PluginHomeSectionDisplayStyle.PORTRAIT_EDITORIAL,
        )
        assertEquals(
            HomeSectionRenderStyle.PORTRAIT_EDITORIAL,
            resolveHomeSectionRenderStyle(explicitAlbumEditorial, heroItemKeys = emptySet()),
        )
        assertEquals(
            HomeSectionRenderStyle.SQUARE_RAIL,
            resolveHomeSectionRenderStyle(explicitAlbumEditorial, heroItemKeys = setOf(album1.stableKey)),
        )
        assertEquals(
            HomeSectionRenderStyle.SQUARE_RAIL,
            resolveHomeSectionRenderStyle(
                explicitAlbumEditorial.copy(items = persistentListOf()),
                heroItemKeys = emptySet(),
            ),
        )

        // Missing artwork or mixed unsupported item types never render as portrait editorial.
        assertEquals(
            HomeSectionRenderStyle.SQUARE_RAIL,
            resolveHomeSectionRenderStyle(
                explicitEditorial.copy(items = persistentListOf(pl1, noArtPl)),
                heroItemKeys = emptySet(),
            ),
        )
        assertEquals(
            HomeSectionRenderStyle.SQUARE_RAIL,
            resolveHomeSectionRenderStyle(
                explicitEditorial.copy(items = persistentListOf(pl1, songItem)),
                heroItemKeys = emptySet(),
            ),
        )
    }

    @Test
    fun `top chrome scroll fade exits avatar ahead of large title without snapping`() {
        val rest = computeHomeHeaderScrollFade(scrollYPx = 0f, density = 3f)
        assertEquals(1f, rest.titleAlpha, 1e-4f)
        assertEquals(1f, rest.avatarAlpha, 1e-4f)

        val mid = computeHomeHeaderScrollFade(scrollYPx = 24f * 3f, density = 3f)
        assertEquals(0f, mid.avatarAlpha, 1e-4f)
        assertTrue(mid.titleAlpha in 0.4f..0.6f)

        val scrolled = computeHomeHeaderScrollFade(scrollYPx = 45f * 3f, density = 3f)
        assertEquals(0f, scrolled.avatarAlpha, 1e-4f)
        assertEquals(0f, scrolled.titleAlpha, 1e-4f)
    }

    @Test
    fun `plugin home feed mapper preserves displayStyle attribution hasMore and explicit flags`() {
        val attr = PluginSectionAttribution(
            label = "More Like",
            title = "Voicenotes",
            coverArtId = "art_vn",
            targetType = PluginItemType.ALBUM,
            targetId = "alb_vn",
        )
        val album = Album(id = "a1", serverId = serverId, title = "Attention", displayArtist = "Charlie Puth", coverArtId = "art_1")
        val feed = PluginHomeShelfFeed(
            sections = persistentListOf(
                PluginHomeShelfSection(
                    id = "similar_vn",
                    title = "More Like Voicenotes",
                    items = persistentListOf(PluginShelfItem.AlbumItem(album = album, isExplicit = true)),
                    displayStyle = PluginHomeSectionDisplayStyle.SQUARE_RAIL,
                    attribution = attr,
                    hasMore = true,
                    seeAllTargetId = "sec_similar_vn",
                ),
            ),
        )

        val state = feed.toListenNowSectionsState(fallbackServerId = serverId)
        assertEquals(1, state.customSections.size)
        val section = state.customSections.first()
        assertEquals(PluginHomeSectionDisplayStyle.SQUARE_RAIL, section.displayStyle)
        assertEquals(attr, section.attribution)
        assertTrue(section.hasMore)
        assertEquals("sec_similar_vn", section.seeAllTargetId)
        assertTrue(section.items.first().isExplicit)
    }
}
