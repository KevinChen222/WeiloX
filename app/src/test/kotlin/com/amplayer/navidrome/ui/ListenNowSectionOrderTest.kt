package com.amplayer.navidrome.ui

import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.ServerId
import kotlinx.collections.immutable.persistentListOf
import org.junit.Assert.assertEquals
import org.junit.Test

class ListenNowSectionOrderTest {

    @Test
    fun `recently played albums appear directly before recently added`() {
        val sections = resolveListenNowSectionOrder(
            hasRecentAlbums = true,
            hasRecentHistory = true,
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
    fun `recent song history fallback also appears before recently added`() {
        val sections = resolveListenNowSectionOrder(
            hasRecentAlbums = false,
            hasRecentHistory = true,
            hasNewestAlbums = true,
            hasFrequentAlbums = false,
            hasStarredAlbums = true,
            hasRandomAlbums = false,
        )

        assertEquals(
            listOf(
                ListenNowSection.RECENT_HISTORY,
                ListenNowSection.NEWEST,
                ListenNowSection.STARRED,
            ),
            sections,
        )
    }

    @Test
    fun `recently added stays first when no recent playback exists`() {
        val sections = resolveListenNowSectionOrder(
            hasRecentAlbums = false,
            hasRecentHistory = false,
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
        assertEquals(272f / 320f, HERO_CARD_ASPECT_RATIO, 1e-4f)
    }

    @Test
    fun `recent song history fallback coexists with custom playlist sections when album shelves are empty`() {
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
            hasRecentHistory = true,
            favoritesTitle = "收藏",
        )

        assertEquals(
            listOf(
                ListenNowDisplaySection.RecentSongs,
                ListenNowDisplaySection.Shelf(playlistShelf),
            ),
            sections,
        )
    }
}
