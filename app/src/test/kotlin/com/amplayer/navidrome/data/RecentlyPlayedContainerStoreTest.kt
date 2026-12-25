package com.amplayer.navidrome.data

import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.ArtistRef
import com.amplayer.navidrome.core.model.Genre
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.Podcast
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.ui.HomeShelfItem
import com.amplayer.navidrome.ui.ListenNowLoader
import java.io.File
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RecentlyPlayedContainerStoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `persists podcast album and playlist in exact reverse chronological order across restart`() = runBlocking {
        val dir = tempFolder.newFolder("rp-roundtrip")
        val localServer = ServerId("${ServerId.LOCAL_PREFIX}default")

        val playlistA = HomeShelfItem.Playlist(
            playlist = Playlist(
                id = "pl-a",
                serverId = localServer,
                name = "Morning Commute",
                owner = "Listener",
                songCount = 15,
                coverArtId = "cov-pl-a",
            ),
            eyebrow = "",
        )
        val albumB = HomeShelfItem.Album(
            album = Album(
                id = "al-b",
                serverId = localServer,
                title = "Discovery",
                displayArtist = "Daft Punk",
                artistId = "ar-dp",
                artists = persistentListOf(ArtistRef("ar-dp", "Daft Punk")),
                coverArtId = "cov-al-b",
                year = 2001,
                genres = persistentListOf("Electronic"),
                songCount = 14,
            ),
        )
        val podcastC = HomeShelfItem.Podcast(
            podcast = Podcast(
                id = "pod-c",
                title = "Deep Dive Tech",
                host = "Host C",
                coverArt = "cov-pod-c",
                episodeCount = 42,
                subscribed = true,
                serverId = localServer,
            ),
            serverId = localServer,
            eyebrow = "",
        )

        val writer = RecentlyPlayedContainerStore(rootDir = dir, ioDispatcher = Dispatchers.Unconfined)
        writer.save(localServer, listOf(podcastC, albumB, playlistA))

        // Re-instantiate store on the same directory to simulate process restart.
        val reader = RecentlyPlayedContainerStore(rootDir = dir, ioDispatcher = Dispatchers.Unconfined)
        val loaded = reader.load(localServer)

        assertEquals(listOf("podcast:pod-c", "album:al-b", "playlist:pl-a"), loaded.map { it.stableKey })
        val loadedPodcast = loaded[0] as HomeShelfItem.Podcast
        assertEquals("Deep Dive Tech", loadedPodcast.podcast.title)
        assertEquals("Host C", loadedPodcast.podcast.host)
        assertEquals(localServer, loadedPodcast.serverId)

        val loadedAlbum = loaded[1] as HomeShelfItem.Album
        assertEquals("Discovery", loadedAlbum.album.title)
        assertEquals(2001, loadedAlbum.album.year)
        assertEquals(listOf("Electronic"), loadedAlbum.album.genres)

        val loadedPlaylist = loaded[2] as HomeShelfItem.Playlist
        assertEquals("Morning Commute", loadedPlaylist.playlist.name)
        assertEquals(15, loadedPlaylist.playlist.songCount)
    }

    @Test
    fun `isolates records strictly by serverId across local subsonic and multi instance plugin ids`() = runBlocking {
        val dir = tempFolder.newFolder("rp-isolation")
        val store = RecentlyPlayedContainerStore(rootDir = dir, ioDispatcher = Dispatchers.Unconfined)

        val localA = ServerId("${ServerId.LOCAL_PREFIX}a")
        val localB = ServerId("${ServerId.LOCAL_PREFIX}b")
        val navHome = ServerId.forPluginInstance("navidrome", "home")
        val navWork = ServerId.forPluginInstance("navidrome", "work")

        store.save(
            localA,
            listOf(HomeShelfItem.Playlist(Playlist(id = "pl-1", serverId = localA, name = "Local A Mix"))),
        )
        store.save(
            localB,
            listOf(HomeShelfItem.Album(Album(id = "al-2", serverId = localB, title = "Local B LP", displayArtist = "B"))),
        )
        store.save(
            navHome,
            listOf(HomeShelfItem.Album(Album(id = "al-3", serverId = navHome, title = "Nav Home LP", displayArtist = "H"))),
        )
        store.save(
            navWork,
            listOf(HomeShelfItem.Podcast(Podcast(id = "pod-4", title = "Work Cast", serverId = navWork), serverId = navWork)),
        )

        assertEquals(listOf("playlist:pl-1"), store.load(localA).map { it.stableKey })
        assertEquals(listOf("album:al-2"), store.load(localB).map { it.stableKey })
        assertEquals(listOf("album:al-3"), store.load(navHome).map { it.stableKey })
        assertEquals(listOf("podcast:pod-4"), store.load(navWork).map { it.stableKey })

        store.clear(localA)
        assertTrue(store.load(localA).isEmpty())
        assertEquals(listOf("album:al-2"), store.load(localB).map { it.stableKey })
    }

    @Test
    fun `filters out non container items deduplicates caps size and recovers from corrupt json`() = runBlocking {
        val dir = tempFolder.newFolder("rp-filters")
        val serverId = ServerId("${ServerId.LOCAL_PREFIX}filter")
        val store = RecentlyPlayedContainerStore(rootDir = dir, ioDispatcher = Dispatchers.Unconfined)

        val songItem = HomeShelfItem.SongItem(Song(id = "s-1", serverId = serverId, title = "Single", displayArtist = "A"))
        val artistItem = HomeShelfItem.ArtistItem(Artist(id = "ar-1", serverId = serverId, name = "Artist"))
        val genreItem = HomeShelfItem.GenreItem(Genre(name = "Jazz", serverId = serverId), serverId = serverId)
        val radioItem = HomeShelfItem.ArtistRadioItem(Artist(id = "ar-2", serverId = serverId, name = "Radio Artist"))
        val albums = (1..15).map { idx ->
            HomeShelfItem.Album(Album(id = "al-$idx", serverId = serverId, title = "Album $idx", displayArtist = "Artist"))
        }

        store.save(serverId, listOf(songItem, artistItem, genreItem, radioItem, albums[0]) + albums)
        val loaded = store.load(serverId)

        assertEquals(ListenNowLoader.HOME_SECTION_PAGE_SIZE, loaded.size)
        assertEquals((1..ListenNowLoader.HOME_SECTION_PAGE_SIZE).map { "album:al-$it" }, loaded.map { it.stableKey })

        // Corrupt every JSON file on disk -> load must return empty gracefully without throwing.
        dir.listFiles()?.forEach { file ->
            if (file.extension == "json") file.writeText("{corrupt json", Charsets.UTF_8)
        }
        assertTrue(store.load(serverId).isEmpty())
        assertTrue(File(dir.path).isDirectory)
    }
}
