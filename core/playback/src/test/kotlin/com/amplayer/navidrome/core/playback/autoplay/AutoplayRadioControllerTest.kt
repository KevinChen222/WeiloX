package com.amplayer.navidrome.core.playback.autoplay

import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.Genre
import com.amplayer.navidrome.core.model.MusicFolder
import com.amplayer.navidrome.core.model.OpenSubsonicCapabilities
import com.amplayer.navidrome.core.model.PlaybackQueueItem
import com.amplayer.navidrome.core.model.PlaybackQueueSnapshot
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.QueueSection
import com.amplayer.navidrome.core.model.RepeatMode
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.subsonic.SubsonicApiClient
import com.amplayer.navidrome.core.subsonic.model.AlbumListType
import com.amplayer.navidrome.core.subsonic.model.AlbumWithSongs
import com.amplayer.navidrome.core.subsonic.model.ArtistWithAlbums
import com.amplayer.navidrome.core.subsonic.model.IndexesResult
import com.amplayer.navidrome.core.subsonic.model.PingResult
import com.amplayer.navidrome.core.subsonic.model.PlaylistWithSongs
import com.amplayer.navidrome.core.subsonic.model.SearchResults
import com.amplayer.navidrome.core.subsonic.model.StarredItems
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoplayRadioControllerTest {

    private val serverId = ServerId("srv-1")

    private fun song(id: String, genre: String? = "Electronic"): Song = Song(
        id = id,
        serverId = serverId,
        title = "Track $id",
        displayArtist = "Artist",
        genres = if (genre != null) persistentListOf(genre) else persistentListOf(),
        durationMs = 200_000L,
    )

    private fun snapshotWith(
        songs: List<Song>,
        currentIndex: Int,
        isAutoplayEnabled: Boolean = true,
        repeatMode: RepeatMode = RepeatMode.OFF,
    ): PlaybackQueueSnapshot = PlaybackQueueSnapshot(
        items = songs.mapIndexed { idx, s ->
            PlaybackQueueItem(
                queueItemId = "q-$idx",
                song = s,
                section = when {
                    idx < currentIndex -> QueueSection.HISTORY
                    idx == currentIndex -> QueueSection.CURRENT
                    else -> QueueSection.CONTINUATION
                },
                originalIndex = idx,
            )
        }.toImmutableList(),
        currentIndex = currentIndex,
        repeatMode = repeatMode,
        isAutoplayEnabled = isAutoplayEnabled,
    )

    @Test
    fun shouldFetchMore_respectsAutoplayFlagRepeatAllAndRemainingThreshold() {
        val controller = AutoplayRadioController(FakeSubsonicApiClient())
        val fiveSongs = (1..5).map { song("s$it") }

        // Remaining = 4 -> should NOT fetch
        assertFalse(controller.shouldFetchMore(snapshotWith(fiveSongs, currentIndex = 0)))
        // Remaining = 2 -> SHOULD fetch
        assertTrue(controller.shouldFetchMore(snapshotWith(fiveSongs, currentIndex = 2)))
        // RepeatMode.ALL -> should NOT fetch
        assertFalse(
            controller.shouldFetchMore(
                snapshotWith(fiveSongs, currentIndex = 4, repeatMode = RepeatMode.ALL),
            ),
        )
        // Autoplay OFF -> should NOT fetch
        assertFalse(
            controller.shouldFetchMore(
                snapshotWith(fiveSongs, currentIndex = 4, isAutoplayEnabled = false),
            ),
        )
    }

    @Test
    fun fetchNextAutoplayTracks_deduplicatesQueueAndRecentHistory() = runTest {
        val fakeClient = FakeSubsonicApiClient(
            similarHandler = { _, _, _ ->
                persistentListOf(
                    song("s1"), // already in history
                    song("s2"), // currently playing
                    song("recent-1"), // played earlier in session
                    song("sim-A"),
                    song("sim-A"), // duplicate within response
                    song("sim-B"),
                )
            },
        )
        val controller = AutoplayRadioController(fakeClient)
        controller.recordPlayedSong("recent-1")

        val snap = snapshotWith(listOf(song("s1"), song("s2")), currentIndex = 1)
        val fetched = controller.fetchNextAutoplayTracks(snap, count = 20)

        assertEquals(listOf("sim-A", "sim-B"), fetched.map { it.id })
        assertEquals(1, fakeClient.similarCalls)
        assertEquals(0, fakeClient.randomCalls)
    }

    @Test
    fun emptySimilarSongs_degradesGracefullyToGetRandomSongsByGenreThenGlobal() = runTest {
        val requestedGenres = mutableListOf<String?>()
        val fakeClient = FakeSubsonicApiClient(
            similarHandler = { _, _, _ -> persistentListOf() },
            randomHandler = { _, _, genre, _ ->
                requestedGenres += genre
                if (genre == "Ambient") {
                    persistentListOf(song("s1"), song("rand-ambient-1"), song("rand-ambient-2"))
                } else {
                    persistentListOf(song("rand-global"))
                }
            },
        )
        val controller = AutoplayRadioController(fakeClient)
        val snap = snapshotWith(listOf(song("s1", genre = "Ambient")), currentIndex = 0)

        val fetched = controller.fetchNextAutoplayTracks(snap, count = 20)
        assertEquals(listOf("rand-ambient-1", "rand-ambient-2"), fetched.map { it.id })
        assertEquals(listOf("Ambient"), requestedGenres)
    }

    @Test
    fun failingSimilarSongsAndEmptyGenreRandom_degradesToGlobalRandomSongs() = runTest {
        val requestedGenres = mutableListOf<String?>()
        val fakeClient = FakeSubsonicApiClient(
            similarHandler = { _, _, _ -> error("Simulated server error") },
            randomHandler = { _, _, genre, _ ->
                requestedGenres += genre
                if (genre != null) persistentListOf() else persistentListOf(song("global-1"))
            },
        )
        val controller = AutoplayRadioController(fakeClient)
        val snap = snapshotWith(listOf(song("s1", genre = "RareGenre")), currentIndex = 0)

        val fetched = controller.fetchNextAutoplayTracks(snap, count = 20)
        assertEquals(listOf("global-1"), fetched.map { it.id })
        assertEquals(listOf("RareGenre", null), requestedGenres)
    }

    @Test
    fun emptySeedCoolsDownWhileDifferentSeedCanFetch() = runTest {
        val client = FakeSubsonicApiClient()
        val radio = AutoplayRadioController(client)
        val seed = snapshotWith(listOf(song("first")), 0)
        repeat(3) { assertTrue(radio.fetchNextAutoplayTracks(seed).isEmpty()) }
        assertEquals(1, client.similarCalls)
        assertEquals(2, client.randomCalls)
        radio.fetchNextAutoplayTracks(snapshotWith(listOf(song("second")), 0))
        assertEquals(2, client.similarCalls)
    }

    private class FakeSubsonicApiClient(
        private val similarHandler: (ServerId, String, Int) -> ImmutableList<Song> = { _, _, _ ->
            persistentListOf()
        },
        private val randomHandler: (ServerId, Int, String?, String?) -> ImmutableList<Song> = { _, _, _, _ ->
            persistentListOf()
        },
    ) : SubsonicApiClient {
        var similarCalls: Int = 0
        var randomCalls: Int = 0

        override suspend fun getSimilarSongs2(
            serverId: ServerId,
            songId: String,
            count: Int,
        ): ImmutableList<Song> {
            similarCalls++
            return similarHandler(serverId, songId, count)
        }

        override suspend fun getRandomSongs(
            serverId: ServerId,
            size: Int,
            genre: String?,
            musicFolderId: String?,
        ): ImmutableList<Song> {
            randomCalls++
            return randomHandler(serverId, size, genre, musicFolderId)
        }

        override suspend fun star(serverId: ServerId, songId: String?, albumId: String?, artistId: String?) = Unit
        override suspend fun unstar(serverId: ServerId, songId: String?, albumId: String?, artistId: String?) = Unit

        override suspend fun getOpenSubsonicExtensions(
            baseUrl: String,
            fallbackUrl: String?,
            allowInsecureHttp: Boolean,
            pinnedCertSha256: String?,
        ): OpenSubsonicCapabilities = OpenSubsonicCapabilities()

        override suspend fun ping(server: ServerConfig, secret: String): PingResult = error("unused")
        override suspend fun ping(serverId: ServerId): PingResult = error("unused")
        override suspend fun getAlbumList2(
            serverId: ServerId,
            type: AlbumListType,
            size: Int,
            offset: Int,
            genre: String?,
            musicFolderId: String?,
            fromYear: Int?,
            toYear: Int?,
        ): ImmutableList<Album> = persistentListOf()

        override suspend fun getAlbum(serverId: ServerId, albumId: String): AlbumWithSongs = error("unused")
        override suspend fun getArtists(serverId: ServerId, musicFolderId: String?): ImmutableList<Artist> = persistentListOf()
        override suspend fun getArtist(serverId: ServerId, artistId: String): ArtistWithAlbums = error("unused")
        override suspend fun getPlaylists(serverId: ServerId, username: String?): ImmutableList<Playlist> = persistentListOf()
        override suspend fun getPlaylist(serverId: ServerId, playlistId: String): PlaylistWithSongs = error("unused")
        override suspend fun getGenres(serverId: ServerId): ImmutableList<Genre> = persistentListOf()
        override suspend fun getStarred2(serverId: ServerId, musicFolderId: String?): StarredItems = error("unused")
        override suspend fun getMusicFolders(serverId: ServerId): ImmutableList<MusicFolder> = persistentListOf()
        override suspend fun getIndexes(
            serverId: ServerId,
            musicFolderId: String?,
            ifModifiedSince: Long?,
        ): IndexesResult = error("unused")

        override suspend fun search3(
            serverId: ServerId,
            query: String,
            artistCount: Int,
            artistOffset: Int,
            albumCount: Int,
            albumOffset: Int,
            songCount: Int,
            songOffset: Int,
            musicFolderId: String?,
        ): SearchResults = error("unused")
    }
}
