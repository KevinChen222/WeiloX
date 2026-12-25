package com.amplayer.navidrome.ui

import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.ServerId
import kotlinx.collections.immutable.persistentListOf
import org.junit.Assert.assertEquals
import org.junit.Test

class HomeSectionDeduplicationTest {

    private val serverId = ServerId.forPluginInstance("weilox.navidrome", "home")

    private fun album(id: String, title: String = "Album $id") = Album(
        id = id,
        serverId = serverId,
        title = title,
        displayArtist = "Artist $id",
    )

    private fun playlist(id: String, name: String = "Playlist $id") = Playlist(
        id = id,
        serverId = serverId,
        name = name,
        songCount = 10,
    )

    @Test
    fun `merges host recently played shelf with navidrome recent custom section without rendering duplicates`() {
        val hostPlaylist = HomeShelfItem.Playlist(playlist("pl-host", "Host Mix"))
        val sharedAlbum = HomeShelfItem.Album(album("al-shared", "Shared Album"))
        val remoteOnlyAlbum = HomeShelfItem.Album(album("al-remote", "Remote Album"))
        val newestAlbum = HomeShelfItem.Album(album("al-newest", "Newest Album"))

        val state = ListenNowSectionsState(
            recentItems = persistentListOf(hostPlaylist, sharedAlbum),
            customSections = persistentListOf(
                HomeSectionSpec(
                    id = "navidrome_recent",
                    title = "Recently Played",
                    items = persistentListOf(sharedAlbum, remoteOnlyAlbum),
                ),
                HomeSectionSpec(
                    id = "navidrome_newest",
                    title = "Recently Added",
                    items = persistentListOf(newestAlbum),
                ),
            ),
        )

        val sections = resolveListenNowDisplaySections(
            listenNow = state,
            effectiveNewest = persistentListOf(),
            favoritesTitle = "Favorites",
            recentTitle = "Recently Played",
        )

        val shelves = sections.filterIsInstance<ListenNowDisplaySection.Shelf>().map { it.spec }
        assertEquals(listOf(ListenNowSectionIds.RECENT, "navidrome_newest"), shelves.map { it.id })
        assertEquals(listOf("Recently Played", "Recently Added"), shelves.map { it.title })
        assertEquals(
            listOf("playlist:pl-host", "album:al-shared", "album:al-remote"),
            shelves.first().items.map { it.stableKey },
        )
    }

    @Test
    fun `empty host recent preserves navidrome recent shelf once without duplication`() {
        val remoteAlbum = HomeShelfItem.Album(album("al-1", "Remote Recent"))
        val frequentAlbum = HomeShelfItem.Album(album("al-2", "Heavy Rotation"))

        val state = ListenNowSectionsState(
            customSections = persistentListOf(
                HomeSectionSpec(
                    id = "navidrome_recent",
                    title = "Recently Played",
                    items = persistentListOf(remoteAlbum),
                ),
                HomeSectionSpec(
                    id = "navidrome_frequent",
                    title = "Most Played",
                    items = persistentListOf(frequentAlbum),
                ),
            ),
        )

        val sections = resolveListenNowDisplaySections(
            listenNow = state,
            effectiveNewest = persistentListOf(),
            favoritesTitle = "Favorites",
            recentTitle = "Recently Played",
            applySectionCustomization = false,
        )

        val shelves = sections.filterIsInstance<ListenNowDisplaySection.Shelf>().map { it.spec }
        assertEquals(listOf("navidrome_recent", "navidrome_frequent"), shelves.map { it.id })
        assertEquals(1, shelves.count { it.title == "Recently Played" })
        assertEquals(listOf("album:al-1"), shelves.first().items.map { it.stableKey })
    }

    @Test
    fun `explicit plugin section order referencing navidrome_recent preserves position after deduplication`() {
        val hostAlbum = HomeShelfItem.Album(album("al-host"))
        val newestAlbum = HomeShelfItem.Album(album("al-new"))
        val remoteAlbum = HomeShelfItem.Album(album("al-remote"))

        val state = ListenNowSectionsState(
            recentItems = persistentListOf(hostAlbum),
            customSections = persistentListOf(
                HomeSectionSpec(
                    id = "navidrome_newest",
                    title = "Recently Added",
                    items = persistentListOf(newestAlbum),
                ),
                HomeSectionSpec(
                    id = "navidrome_recent",
                    title = "Recently Played",
                    items = persistentListOf(remoteAlbum),
                ),
            ),
        )

        val sections = resolveListenNowDisplaySections(
            listenNow = state,
            effectiveNewest = persistentListOf(),
            favoritesTitle = "Favorites",
            recentTitle = "Recently Played",
            applySectionCustomization = false,
            pluginSectionOrder = listOf("navidrome_newest", "navidrome_recent"),
        )

        val shelves = sections.filterIsInstance<ListenNowDisplaySection.Shelf>().map { it.spec }
        assertEquals(listOf("navidrome_newest", ListenNowSectionIds.RECENT), shelves.map { it.id })
        assertEquals(
            listOf("album:al-host", "album:al-remote"),
            shelves.last().items.map { it.stableKey },
        )
    }

    @Test
    fun `unrelated custom sections remain untouched`() {
        val customSection = HomeSectionSpec(
            id = "featured_playlists",
            title = "Featured Playlists",
            items = persistentListOf(HomeShelfItem.Playlist(playlist("pl-1"))),
        )
        val result = deduplicateRecentCustomSections(
            hostRecentItems = persistentListOf(HomeShelfItem.Album(album("al-1"))),
            customSections = listOf(customSection),
            recentTitle = "Recently Played",
        )
        assertEquals(listOf("album:al-1"), result.mergedRecentItems.map { it.stableKey })
        assertEquals(listOf("featured_playlists"), result.remainingCustomSections.map { it.id })
    }
}
