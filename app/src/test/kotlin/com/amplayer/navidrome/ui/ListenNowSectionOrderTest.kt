package com.amplayer.navidrome.ui

import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.ServerId
import kotlinx.collections.immutable.persistentListOf
import org.junit.Assert.assertEquals
import org.junit.Test

class ListenNowSectionOrderTest {

    @Test
    fun `recently played items appear directly before recently added`() {
        val sections = resolveListenNowSectionOrder(
            hasRecentItems = true,
            hasNewestAlbums = true,
            hasFrequentAlbums = true,
            hasStarredAlbums = true,
            hasRandomAlbums = true,
        )

        assertEquals(
            listOf(
                ListenNowSection.RECENT_ALBUMS,
                ListenNowSection.NEWEST,
                ListenNowSection.FREQUENT,
                ListenNowSection.STARRED,
                ListenNowSection.RANDOM,
            ),
            sections,
        )
    }

    @Test
    fun `recently added stays first when no recent playback exists`() {
        val sections = resolveListenNowSectionOrder(
            hasRecentItems = false,
            hasNewestAlbums = true,
            hasFrequentAlbums = true,
            hasStarredAlbums = false,
            hasRandomAlbums = true,
        )

        assertEquals(
            listOf(
                ListenNowSection.NEWEST,
                ListenNowSection.FREQUENT,
                ListenNowSection.RANDOM,
            ),
            sections,
        )
    }

    @Test
    fun `hero card aspect ratio matches resting portrait dimensions`() {
        assertEquals(261f / 348f, HERO_CARD_ASPECT_RATIO, 1e-4f)
    }

    @Test
    fun `recently played shelf renders strictly album and playlist cards alongside custom playlist sections`() {
        val recentPlaylist = HomeShelfItem.Playlist(
            Playlist(
                id = "pl-recent",
                serverId = ServerId("plugin:demo"),
                name = "Commute Mix",
                songCount = 18,
                coverArtId = "https://example.invalid/cover-recent.jpg",
            ),
            eyebrow = "",
        )
        val playlistShelf = HomeSectionSpec(
            id = "plugin_daily_playlists",
            title = "精选歌单",
            items = persistentListOf(
                HomeShelfItem.Playlist(
                    Playlist(
                        id = "pl-9",
                        serverId = ServerId("plugin:demo"),
                        name = "Late Night Jazz",
                        songCount = 12,
                    ),
                ),
            ),
        )
        val sections = resolveListenNowDisplaySections(
            listenNow = ListenNowSectionsState(customSections = persistentListOf(playlistShelf)),
            effectiveNewest = persistentListOf(),
            favoritesTitle = "收藏",
            recentShelfItemsOverride = persistentListOf(recentPlaylist),
        )

        assertEquals(
            listOf("section_recent", "section_plugin_daily_playlists"),
            sections.map { it.key },
        )
        val recentShelf = (sections.first() as ListenNowDisplaySection.Shelf).spec
        assertEquals("Recently Played", recentShelf.title)
        assertEquals(listOf("playlist:pl-recent"), recentShelf.items.map { it.stableKey })
        assertEquals(ListenNowDisplaySection.Shelf(playlistShelf), sections[1])
    }
}
