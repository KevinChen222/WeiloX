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
import java.security.MessageDigest
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    @Test
    fun `enforces exact 11 12 and 13 item cap boundaries with truncation counterexample`() = runBlocking {
        assertEquals(12, RecentlyPlayedContainerStore.MAX_RECENT_CONTAINERS)
        assertEquals(RecentlyPlayedContainerStore.MAX_RECENT_CONTAINERS, ListenNowLoader.HOME_SECTION_PAGE_SIZE)

        val dir = tempFolder.newFolder("rp-cap-boundaries")
        val serverId = ServerId("plugin:test.cap")
        val store = RecentlyPlayedContainerStore(rootDir = dir, ioDispatcher = Dispatchers.Unconfined)

        fun albumItems(count: Int): List<HomeShelfItem> = (1..count).map { idx ->
            HomeShelfItem.Album(
                Album(id = "al-$idx", serverId = serverId, title = "Album $idx", displayArtist = "Artist $idx"),
            )
        }

        // 11 items -> all 11 retained without truncation
        store.save(serverId, albumItems(11))
        val loaded11 = store.load(serverId)
        assertEquals(11, loaded11.size)
        assertEquals((1..11).map { "album:al-$it" }, loaded11.map { it.stableKey })

        // 12 items -> exact cap boundary retained
        store.save(serverId, albumItems(12))
        val loaded12 = store.load(serverId)
        assertEquals(12, loaded12.size)
        assertEquals((1..12).map { "album:al-$it" }, loaded12.map { it.stableKey })

        // 13 items -> counterexample verifying 13th entry is deterministically truncated on save
        store.save(serverId, albumItems(13))
        val loaded13 = store.load(serverId)
        assertEquals(12, loaded13.size)
        assertEquals((1..12).map { "album:al-$it" }, loaded13.map { it.stableKey })
        assertFalse("13th item must be truncated past MAX_RECENT_CONTAINERS", loaded13.any { it.stableKey == "album:al-13" })

        // Load-side truncation counterexample: raw JSON v1 file with 13 items must still cap at 12 on read
        val rawEntries = (1..13).joinToString(",") { idx ->
            """{"kind":"album","id":"raw-$idx","title":"Raw $idx"}"""
        }
        val rawFile = File(dir, expectedFileName(serverId))
        rawFile.writeText("""{"version":1,"serverId":"${serverId.value}","items":[$rawEntries]}""", Charsets.UTF_8)
        val loadedRaw13 = store.load(serverId)
        assertEquals(12, loadedRaw13.size)
        assertEquals((1..12).map { "album:raw-$it" }, loadedRaw13.map { it.stableKey })
        assertFalse("13th raw JSON item must be truncated on load", loadedRaw13.any { it.stableKey == "album:raw-13" })
    }

    @Test
    fun `dual source serverId isolation with identical entity IDs and mismatched envelope guard`() = runBlocking {
        val dir = tempFolder.newFolder("rp-dual-source")
        val store = RecentlyPlayedContainerStore(rootDir = dir, ioDispatcher = Dispatchers.Unconfined)
        val sourceA = ServerId("plugin:test.a")
        val sourceB = ServerId("plugin:test.b")

        store.save(
            sourceA,
            listOf(
                HomeShelfItem.Album(Album(id = "shared-1", serverId = sourceA, title = "Alpha Album", displayArtist = "Alpha")),
                HomeShelfItem.Playlist(Playlist(id = "shared-pl", serverId = sourceA, name = "Alpha Mix")),
                HomeShelfItem.Podcast(Podcast(id = "shared-pod", title = "Alpha Cast", serverId = sourceA), serverId = sourceA),
            ),
        )
        store.save(
            sourceB,
            listOf(
                HomeShelfItem.Album(Album(id = "shared-1", serverId = sourceB, title = "Beta Album", displayArtist = "Beta")),
                HomeShelfItem.Playlist(Playlist(id = "shared-pl", serverId = sourceB, name = "Beta Mix")),
                HomeShelfItem.Podcast(Podcast(id = "shared-pod", title = "Beta Cast", serverId = sourceB), serverId = sourceB),
            ),
        )

        val loadedA = store.load(sourceA)
        val loadedB = store.load(sourceB)
        assertEquals(listOf("album:shared-1", "playlist:shared-pl", "podcast:shared-pod"), loadedA.map { it.stableKey })
        assertEquals(listOf("album:shared-1", "playlist:shared-pl", "podcast:shared-pod"), loadedB.map { it.stableKey })
        assertEquals("Alpha Album", (loadedA[0] as HomeShelfItem.Album).album.title)
        assertEquals(sourceA, (loadedA[0] as HomeShelfItem.Album).album.serverId)
        assertEquals("Beta Album", (loadedB[0] as HomeShelfItem.Album).album.title)
        assertEquals(sourceB, (loadedB[0] as HomeShelfItem.Album).album.serverId)

        // Clearing sourceA leaves sourceB completely intact.
        store.clear(sourceA)
        assertTrue(store.load(sourceA).isEmpty())
        assertEquals("Beta Album", (store.load(sourceB)[0] as HomeShelfItem.Album).album.title)

        // Envelope serverId mismatch must be rejected on load.
        val fileA = File(dir, expectedFileName(sourceA))
        fileA.writeText(
            """{"version":1,"serverId":"${sourceB.value}","items":[{"kind":"album","id":"spoof","title":"Spoof"}]}""",
            Charsets.UTF_8,
        )
        assertTrue("Mismatched envelope serverId must be ignored", store.load(sourceA).isEmpty())
    }

    @Test
    fun `preserves JSON v1 on-disk schema compatibility for legacy reads and persisted writes`() = runBlocking {
        val dir = tempFolder.newFolder("rp-json-v1")
        val serverId = ServerId("plugin:test.v1")
        val store = RecentlyPlayedContainerStore(rootDir = dir, ioDispatcher = Dispatchers.Unconfined)

        // 1. Hand-crafted canonical JSON v1 envelope (including an unknown key for forward compatibility).
        val legacyPayload = """
            {
              "version": 1,
              "serverId": "${serverId.value}",
              "items": [
                {
                  "kind": "album",
                  "id": "al-v1",
                  "title": "Legacy Album",
                  "displayArtist": "Legacy Artist",
                  "artists": [{"id": "ar-1", "name": "Legacy Artist"}],
                  "year": 2024,
                  "genres": ["Ambient"],
                  "songCount": 9,
                  "isStarred": true,
                  "futureField": "ignored"
                },
                {
                  "kind": "playlist",
                  "id": "pl-v1",
                  "title": "Legacy Mix",
                  "owner": "curator",
                  "isPublic": true,
                  "songCount": 24,
                  "subtitleOverride": "Curated"
                },
                {
                  "kind": "podcast",
                  "id": "pod-v1",
                  "title": "Legacy Show",
                  "host": "Host V1",
                  "episodeCount": 18,
                  "subscribed": true
                }
              ]
            }
        """.trimIndent()
        val targetFile = File(dir, expectedFileName(serverId))
        targetFile.writeText(legacyPayload, Charsets.UTF_8)

        val decoded = store.load(serverId)
        assertEquals(listOf("album:al-v1", "playlist:pl-v1", "podcast:pod-v1"), decoded.map { it.stableKey })
        val decodedAlbum = decoded[0] as HomeShelfItem.Album
        assertEquals("Legacy Album", decodedAlbum.album.title)
        assertEquals(2024, decodedAlbum.album.year)
        assertTrue(decodedAlbum.album.isStarred)
        val decodedPlaylist = decoded[1] as HomeShelfItem.Playlist
        assertEquals("Legacy Mix", decodedPlaylist.playlist.name)
        assertEquals("Curated", decodedPlaylist.subtitleOverride)
        val decodedPodcast = decoded[2] as HomeShelfItem.Podcast
        assertEquals("Legacy Show", decodedPodcast.podcast.title)
        assertEquals("Host V1", decodedPodcast.podcast.host)
        assertTrue(decodedPodcast.podcast.subscribed)

        // 2. Round-trip save must keep exact v1 JSON structure on disk.
        store.save(serverId, decoded)
        val persistedJson = Json.parseToJsonElement(targetFile.readText(Charsets.UTF_8)).jsonObject
        assertEquals(serverId.value, persistedJson.getValue("serverId").jsonPrimitive.content)
        val persistedItems = persistedJson.getValue("items").jsonArray
        assertEquals(3, persistedItems.size)
        assertEquals(
            listOf("album", "playlist", "podcast"),
            persistedItems.map { it.jsonObject.getValue("kind").jsonPrimitive.content },
        )
        assertEquals(
            listOf("al-v1", "pl-v1", "pod-v1"),
            persistedItems.map { it.jsonObject.getValue("id").jsonPrimitive.content },
        )
        // Reload after re-save matches decoded list identically.
        assertEquals(decoded, store.load(serverId))
    }

    private fun expectedFileName(serverId: ServerId): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(serverId.value.toByteArray(Charsets.UTF_8))
        val hex = digest.take(16).joinToString("") { "%02x".format(it) }
        return "rp_$hex.json"
    }
}
