package com.amplayer.navidrome.ui.plugin

import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.source.PluginHomeShelfFeed
import com.amplayer.navidrome.core.source.PluginHomeShelfSection
import com.amplayer.navidrome.core.source.PluginSearchResult
import com.amplayer.navidrome.core.source.PluginSearchType
import com.amplayer.navidrome.core.source.PluginShelfItem
import com.amplayer.navidrome.ui.HomeShelfItem
import kotlinx.collections.immutable.persistentListOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PluginSearchStateTest {

    private val pluginServerId = ServerId.forPlugin("demo")

    @Test
    fun mergePagePaginatesAndDeduplicatesAcrossTabs() {
        val song1 = Song(id = "s1", serverId = pluginServerId, title = "Track 1", displayArtist = "Artist A")
        val song2 = Song(id = "s2", serverId = pluginServerId, title = "Track 2", displayArtist = "Artist B")
        val song3 = Song(id = "s3", serverId = pluginServerId, title = "Track 3", displayArtist = "Artist C")
        val playlist1 = Playlist(id = "p1", serverId = pluginServerId, name = "Focus Mix", songCount = 24)

        val page1 = PluginSearchUiState(query = "ambient", isLoadingInitial = true).mergePage(
            PluginSearchResult(
                query = "ambient",
                type = PluginSearchType.SONG,
                page = 1,
                isEnd = false,
                songs = persistentListOf(song1, song2),
            ),
        )
        assertEquals(listOf("s1", "s2"), page1.songs.map { it.id })
        assertEquals(1, page1.songsPage)
        assertFalse(page1.songsEnd)
        assertFalse(page1.isLoadingInitial)

        val page2 = page1.copy(isLoadingMore = true).mergePage(
            PluginSearchResult(
                query = "ambient",
                type = PluginSearchType.SONG,
                page = 2,
                isEnd = true,
                songs = persistentListOf(song2, song3),
            ),
        )
        assertEquals(listOf("s1", "s2", "s3"), page2.songs.map { it.id })
        assertEquals(2, page2.songsPage)
        assertTrue(page2.songsEnd)
        assertFalse(page2.isLoadingMore)

        val withPlaylists = page2.copy(activeType = PluginSearchType.PLAYLIST).mergePage(
            PluginSearchResult(
                query = "ambient",
                type = PluginSearchType.PLAYLIST,
                page = 1,
                isEnd = true,
                playlists = persistentListOf(playlist1),
            ),
        )
        assertEquals(listOf("p1"), withPlaylists.playlists.map { it.id })
        assertEquals(listOf("s1", "s2", "s3"), withPlaylists.songs.map { it.id })
        assertTrue(withPlaylists.isEndFor(PluginSearchType.PLAYLIST))
    }

    @Test
    fun homeFeedMapsExplicitHeroAndFallbackHeroFromSections() {
        val album = Album(
            id = "a1",
            serverId = pluginServerId,
            title = "Nocturne",
            displayArtist = "Composer",
            genres = persistentListOf("Ambient"),
        )
        val playlist = Playlist(id = "pl1", serverId = pluginServerId, name = "Top Chart", songCount = 50)

        val explicitFeed = PluginHomeShelfFeed(
            heroItems = persistentListOf(
                PluginShelfItem.PlaylistItem(playlist = playlist, eyebrow = "CHART", subtitleOverride = "Updated daily"),
            ),
            sections = persistentListOf(
                PluginHomeShelfSection(
                    id = "featured",
                    title = "Featured",
                    items = persistentListOf(PluginShelfItem.AlbumItem(album = album)),
                ),
                PluginHomeShelfSection(
                    id = "empty_section",
                    title = "Empty",
                    items = persistentListOf(),
                ),
            ),
        )
        val mapped = explicitFeed.toListenNowSectionsState()
        assertEquals(1, mapped.heroItems.size)
        val hero = mapped.heroItems.single() as HomeShelfItem.Playlist
        assertEquals("CHART", hero.eyebrow)
        assertEquals("Updated daily", hero.subtitle)
        assertEquals(1, mapped.customSections.size)
        assertEquals("plugin_featured", mapped.customSections.single().id)

        // Fallback when heroItems is omitted promotes unique items from non-empty sections
        val fallbackFeed = PluginHomeShelfFeed(
            heroItems = persistentListOf(),
            sections = persistentListOf(
                PluginHomeShelfSection(
                    id = "discover",
                    title = "Discover",
                    items = persistentListOf(
                        PluginShelfItem.PlaylistItem(playlist = playlist),
                        PluginShelfItem.AlbumItem(album = album),
                    ),
                ),
            ),
        )
        val fallbackMapped = fallbackFeed.toListenNowSectionsState()
        assertEquals(2, fallbackMapped.heroItems.size)
        assertTrue(fallbackMapped.heroItems[0] is HomeShelfItem.Playlist)
        assertTrue(fallbackMapped.heroItems[1] is HomeShelfItem.Album)
    }
}
