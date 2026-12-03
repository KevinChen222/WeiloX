package com.amplayer.navidrome.ui

import android.content.Intent
import androidx.paging.PagingData
import com.amplayer.navidrome.core.database.LibraryRepository
import com.amplayer.navidrome.core.database.OfflineDownloadRecord
import com.amplayer.navidrome.core.database.PlaybackPersistenceRepository
import com.amplayer.navidrome.core.database.SearchSource
import com.amplayer.navidrome.core.database.SearchUiResult
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.AuthMode
import com.amplayer.navidrome.core.model.Genre
import com.amplayer.navidrome.core.model.MusicFolder
import com.amplayer.navidrome.core.model.OpenSubsonicCapabilities
import com.amplayer.navidrome.core.model.PlaybackQueueSnapshot
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.QueueSourceContext
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.playback.OfflineDownloadQuality
import com.amplayer.navidrome.core.playback.PlaybackController
import com.amplayer.navidrome.core.playback.PlaybackUiState
import com.amplayer.navidrome.core.playback.dsp.EqPreset
import com.amplayer.navidrome.core.playback.dsp.EqualizerState
import com.amplayer.navidrome.core.playback.timer.SleepTimerState
import com.amplayer.navidrome.core.subsonic.ServerDraft
import com.amplayer.navidrome.core.subsonic.ServerRepository
import com.amplayer.navidrome.core.subsonic.SubsonicApiClient
import com.amplayer.navidrome.core.subsonic.model.AlbumListType
import com.amplayer.navidrome.core.subsonic.model.AlbumWithSongs
import com.amplayer.navidrome.core.subsonic.model.ArtistWithAlbums
import com.amplayer.navidrome.core.subsonic.model.IndexesResult
import com.amplayer.navidrome.core.subsonic.model.PingResult
import com.amplayer.navidrome.core.subsonic.model.PlaylistWithSongs
import com.amplayer.navidrome.core.subsonic.model.SearchResults
import com.amplayer.navidrome.core.subsonic.model.StarredItems
import com.amplayer.navidrome.local.LocalFolderScanSummary
import com.amplayer.navidrome.local.LocalFolderStats
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Deterministic, zero-delay pure-JVM concurrency tests for [LibraryBrowseViewModel]:
 * - Same-server rapid play-now last-click-wins (album->album, direct detail vs async,
 *   album<->playlist interleave, shuffleFavoriteSongs, and non-cancellable late returns)
 * - Additive `PLAY_NEXT` / `PLAY_LATER` click-order preservation without cancelling `PLAY_NOW`
 * - Cross-server non-cancellable late fetch rejected by `isSessionCurrent`
 * - Optimistic album/artist star toggle surviving stale detail refreshes & pre-write Room emissions
 */
class LibraryBrowseConcurrencyTest {

    private val srvA = ServerConfig(
        id = ServerId("srv-a"),
        name = "Server A",
        primaryUrl = "https://a.example.com",
        username = "alice",
        authMode = AuthMode.SUBSONIC_TOKEN_SALT,
        isActive = true,
    )

    private val srvB = ServerConfig(
        id = ServerId("srv-b"),
        name = "Server B",
        primaryUrl = "https://b.example.com",
        username = "bob",
        authMode = AuthMode.SUBSONIC_TOKEN_SALT,
        isActive = false,
    )

    private fun album(id: String, serverId: ServerId = srvA.id, isStarred: Boolean = false) = Album(
        id = id,
        serverId = serverId,
        title = "Album $id",
        displayArtist = "Artist $id",
        isStarred = isStarred,
    )

    private fun artist(id: String, serverId: ServerId = srvA.id, isStarred: Boolean = false) = Artist(
        id = id,
        serverId = serverId,
        name = "Artist $id",
        isStarred = isStarred,
    )

    private fun playlist(id: String, serverId: ServerId = srvA.id) = Playlist(
        id = id,
        serverId = serverId,
        name = "Playlist $id",
    )

    private fun song(id: String, albumId: String, serverId: ServerId = srvA.id) = Song(
        id = id,
        serverId = serverId,
        title = "Song $id",
        displayArtist = "Artist",
        albumId = albumId,
        albumTitle = "Album $albumId",
    )

    @Test
    fun `same-server rapid playAlbumByFetch A then B lets B win and drops late A without stale notice`() = runBlocking {
        val vmScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val albumA = album("a")
            val albumB = album("b")
            val songB = song("sb1", "b")

            val enteredA = CompletableDeferred<Unit>()
            val releaseA = CompletableDeferred<Unit>()
            val playback = RecordingPlaybackController()
            val repo = GateLibraryRepository(
                onRefreshAlbum = { _, id ->
                    when (id) {
                        "a" -> {
                            enteredA.complete(Unit)
                            // Even if the underlying fetch ignores cancellation and finishes late with
                            // an error/empty result, A must neither play nor emit a stale LoadFailed toast.
                            withContext(NonCancellable) { releaseA.await() }
                            Result.failure(RuntimeException("late timeout"))
                        }
                        "b" -> Result.success(AlbumWithSongs(albumB, persistentListOf(songB)))
                        else -> Result.failure(IllegalArgumentException(id))
                    }
                },
            )
            val (browseVm, _, _) = createHarness(vmScope, repo, playback)
            val notices = CopyOnWriteArrayList<AlbumPlaybackNotice>()
            val noticeCollector = vmScope.launch { browseVm.albumPlaybackNotices.collect { notices.add(it) } }
            try {
                browseVm.playAlbumByFetch(albumA, AlbumQuickPlayMode.PLAY_NOW)
                withTimeout(3_000L) { enteredA.await() }

                browseVm.playAlbumByFetch(albumB, AlbumQuickPlayMode.PLAY_NOW)
                withTimeout(3_000L) { playback.firstAction { it == "playAlbum:b:sb1:shuffle=false" } }

                releaseA.complete(Unit)
                withTimeout(3_000L) { browseVm.awaitPendingPlayFetches() }

                assertEquals(listOf("playAlbum:b:sb1:shuffle=false"), playback.actions.toList())
                assertTrue("Superseded A must not emit stale failure notice: $notices", notices.isEmpty())
            } finally {
                noticeCollector.cancel()
            }
        } finally {
            vmScope.cancel()
        }
    }

    @Test
    fun `same-server late-returning valid album A cannot clobber already-playing album B`() = runBlocking {
        val vmScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val albumA = album("a")
            val albumB = album("b")
            val songA = song("sa1", "a")
            val songB = song("sb1", "b")

            val enteredA = CompletableDeferred<Unit>()
            val releaseA = CompletableDeferred<Unit>()
            val playback = RecordingPlaybackController()
            val repo = GateLibraryRepository(
                onRefreshAlbum = { _, id ->
                    when (id) {
                        "a" -> {
                            enteredA.complete(Unit)
                            withContext(NonCancellable) { releaseA.await() }
                            Result.success(AlbumWithSongs(albumA, persistentListOf(songA)))
                        }
                        "b" -> Result.success(AlbumWithSongs(albumB, persistentListOf(songB)))
                        else -> Result.failure(IllegalArgumentException(id))
                    }
                },
            )
            val (browseVm, _, _) = createHarness(vmScope, repo, playback)

            browseVm.playAlbumByFetch(albumA, AlbumQuickPlayMode.PLAY_NOW)
            withTimeout(3_000L) { enteredA.await() }

            browseVm.playAlbumByFetch(albumB, AlbumQuickPlayMode.SHUFFLE)
            withTimeout(3_000L) { playback.firstAction { it == "playAlbum:b:sb1:shuffle=true" } }

            releaseA.complete(Unit)
            withTimeout(3_000L) { browseVm.awaitPendingPlayFetches() }

            assertEquals(listOf("playAlbum:b:sb1:shuffle=true"), playback.actions.toList())
        } finally {
            vmScope.cancel()
        }
    }

    @Test
    fun `direct detail playAlbum, playPlaylist, and playSongs supersede in-flight async playAlbumByFetch`() = runBlocking {
        val vmScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val albumA = album("a")
            val albumB = album("b")
            val playlistC = playlist("c")
            val songA = song("sa1", "a")
            val songB = song("sb1", "b")
            val songC = song("sc1", "c")
            val songD = song("sd1", "d")

            var entered = CompletableDeferred<Unit>()
            var release = CompletableDeferred<Unit>()
            val playback = RecordingPlaybackController()
            val repo = GateLibraryRepository(
                onRefreshAlbum = { _, _ ->
                    entered.complete(Unit)
                    withContext(NonCancellable) { release.await() }
                    Result.success(AlbumWithSongs(albumA, persistentListOf(songA)))
                },
            )
            val (browseVm, _, _) = createHarness(vmScope, repo, playback)

            // 1. Direct playAlbum supersedes async A
            browseVm.playAlbumByFetch(albumA, AlbumQuickPlayMode.PLAY_NOW)
            withTimeout(3_000L) { entered.await() }
            browseVm.playAlbum(albumB, listOf(songB))
            release.complete(Unit)
            withTimeout(3_000L) { browseVm.awaitPendingPlayFetches() }

            // 2. Direct playPlaylist supersedes async A
            entered = CompletableDeferred()
            release = CompletableDeferred()
            browseVm.playAlbumByFetch(albumA, AlbumQuickPlayMode.PLAY_NOW)
            withTimeout(3_000L) { entered.await() }
            browseVm.playPlaylist(playlistC, listOf(songC))
            release.complete(Unit)
            withTimeout(3_000L) { browseVm.awaitPendingPlayFetches() }

            // 3. Direct playSongs supersedes async A
            entered = CompletableDeferred()
            release = CompletableDeferred()
            browseVm.playAlbumByFetch(albumA, AlbumQuickPlayMode.PLAY_NOW)
            withTimeout(3_000L) { entered.await() }
            browseVm.playSongs(listOf(songD))
            release.complete(Unit)
            withTimeout(3_000L) { browseVm.awaitPendingPlayFetches() }

            assertEquals(
                listOf(
                    "playAlbum:b:sb1:shuffle=false",
                    "playSongs:sc1:source=c:shuffle=false",
                    "playSongs:sd1:source=null:shuffle=false",
                ),
                playback.actions.toList(),
            )
        } finally {
            vmScope.cancel()
        }
    }

    @Test
    fun `album and playlist async quick-play interleaving honors last click in both directions`() = runBlocking {
        val vmScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val albumA = album("a")
            val playlistB = playlist("pl-b")
            val songA = song("sa1", "a")
            val songB = song("sb1", "b")

            val enteredAlbum = CompletableDeferred<Unit>()
            val releaseAlbum = CompletableDeferred<Unit>()
            val enteredPlaylist = CompletableDeferred<Unit>()
            val releasePlaylist = CompletableDeferred<Unit>()
            var blockAlbum = true
            var blockPlaylist = false

            val playback = RecordingPlaybackController()
            val repo = GateLibraryRepository(
                onRefreshAlbum = { _, _ ->
                    if (blockAlbum) {
                        enteredAlbum.complete(Unit)
                        withContext(NonCancellable) { releaseAlbum.await() }
                    }
                    Result.success(AlbumWithSongs(albumA, persistentListOf(songA)))
                },
                onRefreshPlaylist = { _, _ ->
                    if (blockPlaylist) {
                        enteredPlaylist.complete(Unit)
                        withContext(NonCancellable) { releasePlaylist.await() }
                    }
                    Result.success(PlaylistWithSongs(playlistB, persistentListOf(songB)))
                },
            )
            val (browseVm, _, _) = createHarness(vmScope, repo, playback)

            // Album A (slow) -> Playlist B (fast) -> release A: only Playlist B plays
            browseVm.playAlbumByFetch(albumA, AlbumQuickPlayMode.PLAY_NOW)
            withTimeout(3_000L) { enteredAlbum.await() }
            browseVm.playPlaylistByFetch(playlistB, shuffle = true)
            withTimeout(3_000L) { playback.firstAction { it == "playSongs:sb1:source=pl-b:shuffle=true" } }
            releaseAlbum.complete(Unit)
            withTimeout(3_000L) { browseVm.awaitPendingPlayFetches() }

            // Reverse: Playlist B (slow) -> Album A (fast) -> release B: only Album A plays
            blockAlbum = false
            blockPlaylist = true
            browseVm.playPlaylistByFetch(playlistB, shuffle = false)
            withTimeout(3_000L) { enteredPlaylist.await() }
            browseVm.playAlbumByFetch(albumA, AlbumQuickPlayMode.PLAY_NOW)
            withTimeout(3_000L) { playback.firstAction { it == "playAlbum:a:sa1:shuffle=false" } }
            releasePlaylist.complete(Unit)
            withTimeout(3_000L) { browseVm.awaitPendingPlayFetches() }

            assertEquals(
                listOf(
                    "playSongs:sb1:source=pl-b:shuffle=true",
                    "playAlbum:a:sa1:shuffle=false",
                ),
                playback.actions.toList(),
            )
        } finally {
            vmScope.cancel()
        }
    }

    @Test
    fun `shuffleFavoriteSongs participates in last-click-wins against playAlbumByFetch`() = runBlocking {
        val vmScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val albumA = album("a")
            val songA = song("sa1", "a")
            val favSong = song("fav1", "fav-alb")

            val enteredStarred = CompletableDeferred<Unit>()
            val releaseStarred = CompletableDeferred<Unit>()
            val playback = RecordingPlaybackController()
            val repo = GateLibraryRepository(
                onRefreshAlbum = { _, _ -> Result.success(AlbumWithSongs(albumA, persistentListOf(songA))) },
                onObserveStarred = {
                    flow {
                        enteredStarred.complete(Unit)
                        releaseStarred.await()
                        emit(StarredItems(songs = persistentListOf(favSong)))
                    }
                },
            )
            val (browseVm, _, _) = createHarness(vmScope, repo, playback)

            // Start shuffleFavoriteSongs (paused in observeStarred)
            val shuffleDeferred = async { browseVm.shuffleFavoriteSongs(srvA.id) }
            withTimeout(3_000L) { enteredStarred.await() }

            // User clicks playAlbumByFetch(A) before starred query returns
            browseVm.playAlbumByFetch(albumA, AlbumQuickPlayMode.PLAY_NOW)
            withTimeout(3_000L) { playback.firstAction { it == "playAlbum:a:sa1:shuffle=false" } }

            // Release starred query -> must return false and NOT replace Album A
            releaseStarred.complete(Unit)
            val shuffleCommitted = withTimeout(3_000L) { shuffleDeferred.await() }
            withTimeout(3_000L) { browseVm.awaitPendingPlayFetches() }

            assertFalse(shuffleCommitted)
            assertEquals(listOf("playAlbum:a:sa1:shuffle=false"), playback.actions.toList())
        } finally {
            vmScope.cancel()
        }
    }

    @Test
    fun `additive PLAY_NEXT and PLAY_LATER preserve click order, survive failure, and do not cancel PLAY_NOW`() = runBlocking {
        val vmScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val albumNow = album("now")
            val albumNextA = album("next-a")
            val albumNextFail = album("next-fail")
            val albumNextB = album("next-b")
            val albumLaterA = album("later-a")
            val albumLaterB = album("later-b")

            val enteredNow = CompletableDeferred<Unit>()
            val releaseNow = CompletableDeferred<Unit>()
            val enteredNextA = CompletableDeferred<Unit>()
            val releaseNextA = CompletableDeferred<Unit>()
            val enteredLaterA = CompletableDeferred<Unit>()
            val releaseLaterA = CompletableDeferred<Unit>()
            val fetchedNextB = CompletableDeferred<Unit>()
            val fetchedLaterB = CompletableDeferred<Unit>()

            val playback = RecordingPlaybackController()
            val repo = GateLibraryRepository(
                onRefreshAlbum = { _, id ->
                    when (id) {
                        "now" -> {
                            enteredNow.complete(Unit)
                            releaseNow.await()
                            Result.success(AlbumWithSongs(albumNow, persistentListOf(song("s-now", "now"))))
                        }
                        "next-a" -> {
                            enteredNextA.complete(Unit)
                            releaseNextA.await()
                            Result.success(AlbumWithSongs(albumNextA, persistentListOf(song("s-na", "next-a"))))
                        }
                        "next-fail" -> Result.failure(RuntimeException("offline"))
                        "next-b" -> {
                            fetchedNextB.complete(Unit)
                            Result.success(AlbumWithSongs(albumNextB, persistentListOf(song("s-nb", "next-b"))))
                        }
                        "later-a" -> {
                            enteredLaterA.complete(Unit)
                            releaseLaterA.await()
                            Result.success(AlbumWithSongs(albumLaterA, persistentListOf(song("s-la", "later-a"))))
                        }
                        "later-b" -> {
                            fetchedLaterB.complete(Unit)
                            Result.success(AlbumWithSongs(albumLaterB, persistentListOf(song("s-lb", "later-b"))))
                        }
                        else -> Result.failure(IllegalArgumentException(id))
                    }
                },
            )
            val (browseVm, _, _) = createHarness(vmScope, repo, playback)

            // Start PLAY_NOW (held), then fire additive PLAY_NEXT & PLAY_LATER calls where A is slow and B is fast
            browseVm.playAlbumByFetch(albumNow, AlbumQuickPlayMode.PLAY_NOW)
            withTimeout(3_000L) { enteredNow.await() }

            browseVm.playAlbumByFetch(albumNextA, AlbumQuickPlayMode.PLAY_NEXT)
            withTimeout(3_000L) { enteredNextA.await() }
            browseVm.playAlbumByFetch(albumNextFail, AlbumQuickPlayMode.PLAY_NEXT)
            browseVm.playAlbumByFetch(albumNextB, AlbumQuickPlayMode.PLAY_NEXT)
            withTimeout(3_000L) { fetchedNextB.await() }

            browseVm.playAlbumByFetch(albumLaterA, AlbumQuickPlayMode.PLAY_LATER)
            withTimeout(3_000L) { enteredLaterA.await() }
            browseVm.playAlbumByFetch(albumLaterB, AlbumQuickPlayMode.PLAY_LATER)
            withTimeout(3_000L) { fetchedLaterB.await() }

            // B's fetches finished first, yet neither PLAY_NEXT B nor PLAY_LATER B may jump ahead of A
            assertTrue("Fast additive B must wait for earlier additive A before committing", playback.actions.isEmpty())

            // Release PLAY_NOW first -> proves additive intents did NOT cancel PLAY_NOW
            releaseNow.complete(Unit)
            withTimeout(3_000L) { playback.firstAction { it == "playAlbum:now:s-now:shuffle=false" } }

            // Release additive gates -> commits strictly in click order A -> (fail skipped) -> B -> laterA -> laterB
            releaseNextA.complete(Unit)
            releaseLaterA.complete(Unit)
            withTimeout(3_000L) { browseVm.awaitPendingPlayFetches() }

            assertEquals(
                listOf(
                    "playAlbum:now:s-now:shuffle=false",
                    "playNext:s-na",
                    "playNext:s-nb",
                    "playLater:s-la",
                    "playLater:s-lb",
                ),
                playback.actions.toList(),
            )
        } finally {
            vmScope.cancel()
        }
    }

    @Test
    fun `cross-server switch drops non-cancellable late playAlbumByFetch via session guard`() = runBlocking {
        val vmScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val albumA = album("a", srvA.id)
            val songA = song("sa1", "a", srvA.id)
            val enteredA = CompletableDeferred<Unit>()
            val releaseA = CompletableDeferred<Unit>()
            val playback = RecordingPlaybackController()
            val repo = GateLibraryRepository(
                onRefreshAlbum = { serverId, _ ->
                    if (serverId == srvA.id) {
                        enteredA.complete(Unit)
                        withContext(NonCancellable) { releaseA.await() }
                        Result.success(AlbumWithSongs(albumA, persistentListOf(songA)))
                    } else {
                        Result.failure(RuntimeException("unused"))
                    }
                },
            )
            val (browseVm, sessionVm, _) = createHarness(vmScope, repo, playback, initialServers = listOf(srvA, srvB))

            browseVm.playAlbumByFetch(albumA, AlbumQuickPlayMode.PLAY_NOW)
            withTimeout(3_000L) { enteredA.await() }

            sessionVm.selectServer(srvB.id)
            withTimeout(3_000L) {
                sessionVm.activeServerId.first { it == srvB.id }
                browseVm.listenNowSections.first { sections -> sections.newestAlbums.any { it.serverId == srvB.id } }
            }

            releaseA.complete(Unit)
            withTimeout(3_000L) { browseVm.awaitPendingPlayFetches() }

            assertTrue("Stale Server A fetch must not play after switching to Server B", playback.actions.isEmpty())
        } finally {
            vmScope.cancel()
        }
    }

    @Test
    fun `album detail star toggle survives stale in-flight refresh and stale Room emission while applying refreshed tracks`() = runBlocking {
        val vmScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val initialAlbum = album("alb-1", isStarred = false)
            val oldSong = song("s-old", "alb-1")
            val freshSong1 = song("s-fresh-1", "alb-1")
            val freshSong2 = song("s-fresh-2", "alb-1")

            val roomFlow = MutableStateFlow<AlbumWithSongs?>(AlbumWithSongs(initialAlbum, persistentListOf(oldSong)))
            val refreshEntered = CompletableDeferred<Unit>()
            val releaseRefresh = CompletableDeferred<Unit>()
            val playback = RecordingPlaybackController()
            val repo = GateLibraryRepository(
                onObserveAlbum = { _, _ -> roomFlow },
                onRefreshAlbum = { _, _ ->
                    refreshEntered.complete(Unit)
                    releaseRefresh.await()
                    val staleServerDetail = AlbumWithSongs(
                        album = initialAlbum.copy(title = "Refreshed Title", isStarred = false),
                        songs = persistentListOf(freshSong1, freshSong2),
                    )
                    // Simulate Room persistence of the stale refresh response before returning
                    roomFlow.value = staleServerDetail
                    Result.success(staleServerDetail)
                },
            )
            val (browseVm, _, _) = createHarness(vmScope, repo, playback)
            val routeState = browseVm.observeAlbumRouteState(srvA.id, initialAlbum.id)
            val collector = vmScope.launch { routeState.collect {} }
            try {
                browseVm.openAlbum(initialAlbum)
                withTimeout(3_000L) { refreshEntered.await() }

                // User toggles favorite while refresh is still in flight
                browseVm.toggleFavoriteAlbum(initialAlbum)
                withTimeout(3_000L) {
                    routeState.first { it.summary?.isStarred == true && it.detail?.album?.isStarred == true }
                }

                // Release stale refresh (returns isStarred=false + new tracks)
                releaseRefresh.complete(Unit)
                withTimeout(3_000L) {
                    browseVm.awaitPendingDetailRefreshes()
                    routeState.first { it.detail?.songs?.map(Song::id) == listOf("s-fresh-1", "s-fresh-2") }
                }

                // Starred flag MUST remain true while refreshed title & tracks apply cleanly
                assertEquals("Refreshed Title", routeState.value.detail?.album?.title)
                assertEquals(listOf("s-fresh-1", "s-fresh-2"), routeState.value.detail?.songs?.map(Song::id))
                assertTrue(routeState.value.detail?.album?.isStarred == true)
                assertTrue(routeState.value.summary?.isStarred == true)

                // Even a trailing stale Room emission before StarSyncManager commits cannot roll it back
                roomFlow.value = AlbumWithSongs(
                    album = initialAlbum.copy(title = "Refreshed Title v2", isStarred = false),
                    songs = persistentListOf(freshSong1, freshSong2),
                )
                withTimeout(3_000L) {
                    routeState.first { it.detail?.album?.title == "Refreshed Title v2" }
                }
                assertTrue(routeState.value.detail?.album?.isStarred == true)

                // Once Room confirms isStarred=true, a subsequent authoritative unstar IS respected
                roomFlow.value = AlbumWithSongs(
                    album = initialAlbum.copy(title = "Confirmed Starred", isStarred = true),
                    songs = persistentListOf(freshSong1, freshSong2),
                )
                withTimeout(3_000L) {
                    routeState.first { it.detail?.album?.title == "Confirmed Starred" }
                }
                roomFlow.value = AlbumWithSongs(
                    album = initialAlbum.copy(title = "Synced Unstarred", isStarred = false),
                    songs = persistentListOf(freshSong1, freshSong2),
                )
                withTimeout(3_000L) {
                    routeState.first { it.detail?.album?.title == "Synced Unstarred" }
                }
                assertFalse(routeState.value.detail?.album?.isStarred == true)
            } finally {
                collector.cancel()
            }
        } finally {
            vmScope.cancel()
        }
    }

    @Test
    fun `artist detail star toggle and double-toggle survive stale in-flight refresh while applying refreshed albums`() = runBlocking {
        val vmScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val initialArtist = artist("ar-1", isStarred = false)
            val refreshedAlbums = persistentListOf(album("alb-1"), album("alb-2"))
            val roomFlow = MutableStateFlow<ArtistWithAlbums?>(ArtistWithAlbums(initialArtist, persistentListOf()))
            val refreshEntered = CompletableDeferred<Unit>()
            val releaseRefresh = CompletableDeferred<Unit>()
            val playback = RecordingPlaybackController()
            val repo = GateLibraryRepository(
                onObserveArtist = { _, _ -> roomFlow },
                onRefreshArtist = { _, _ ->
                    refreshEntered.complete(Unit)
                    releaseRefresh.await()
                    // Stale refresh returns isStarred=true, opposite of final double-toggle false
                    Result.success(
                        ArtistWithAlbums(
                            artist = initialArtist.copy(name = "Refreshed Artist", isStarred = true),
                            albums = refreshedAlbums,
                        ),
                    )
                },
            )
            val (browseVm, _, _) = createHarness(vmScope, repo, playback)
            val routeState = browseVm.observeArtistRouteState(srvA.id, initialArtist.id)
            val collector = vmScope.launch { routeState.collect {} }
            try {
                browseVm.openArtist(initialArtist)
                withTimeout(3_000L) { refreshEntered.await() }

                // Toggle false -> true, then true -> false while refresh is in flight
                browseVm.toggleFavoriteArtist(initialArtist)
                withTimeout(3_000L) { routeState.first { it.summary?.isStarred == true } }
                browseVm.toggleFavoriteArtist(initialArtist.copy(isStarred = true))
                withTimeout(3_000L) { routeState.first { it.summary?.isStarred == false } }

                releaseRefresh.complete(Unit)
                withTimeout(3_000L) {
                    browseVm.awaitPendingDetailRefreshes()
                    routeState.first { it.detail?.albums?.size == 2 }
                }

                assertEquals("Refreshed Artist", routeState.value.detail?.artist?.name)
                assertEquals(listOf("alb-1", "alb-2"), routeState.value.detail?.albums?.map(Album::id))
                assertFalse(routeState.value.detail?.artist?.isStarred == true)
                assertFalse(routeState.value.summary?.isStarred == true)
            } finally {
                collector.cancel()
            }
        } finally {
            vmScope.cancel()
        }
    }

    private suspend fun createHarness(
        vmScope: CoroutineScope,
        libraryRepo: LibraryRepository,
        playback: RecordingPlaybackController,
        initialServers: List<ServerConfig> = listOf(srvA),
    ): Triple<LibraryBrowseViewModel, ServerSessionViewModel, ServerSessionCoordinator> {
        val serverRepo = MinimalServerRepository(initialServers)
        val localBridge = NoOpLocalFolderBridge()
        val coordinator = ServerSessionCoordinator(
            disconnectAllConnections = serverRepo::disconnectAllConnections,
            stopLocalWatching = localBridge::stopWatching,
            currentPlaybackServerId = { playback.playbackState.value.currentSong?.serverId },
            stopAndClearPlaybackQueue = playback::stopAndClearQueue,
        )
        val sessionVm = ServerSessionViewModel(
            serverRepository = serverRepo,
            libraryRepository = libraryRepo,
            localFolderLibraryManager = localBridge,
            sessionCoordinator = coordinator,
            scopeOverride = vmScope,
        )
        val browseVm = LibraryBrowseViewModel(
            serverRepository = serverRepo,
            subsonicApiClient = MinimalSubsonicApiClient(),
            libraryRepository = libraryRepo,
            playbackPersistenceRepository = NoOpPlaybackPersistenceRepository(),
            playbackController = playback,
            localFolderLibraryManager = localBridge,
            sessionCoordinator = coordinator,
            scopeOverride = vmScope,
        )
        withTimeout(3_000L) {
            browseVm.listenNowSections.first { sections ->
                sections.newestAlbums.any { it.serverId == initialServers.first().id }
            }
        }
        return Triple(browseVm, sessionVm, coordinator)
    }

    private class RecordingPlaybackController : PlaybackController {
        override val playbackState: StateFlow<PlaybackUiState> = MutableStateFlow(PlaybackUiState())
        override val sleepTimerState: StateFlow<SleepTimerState> = MutableStateFlow(SleepTimerState())
        override val eqState: StateFlow<EqualizerState> = MutableStateFlow(EqualizerState())

        val actions = CopyOnWriteArrayList<String>()
        private val actionsFlow = MutableStateFlow<List<String>>(emptyList())

        private fun record(entry: String) {
            actions.add(entry)
            actionsFlow.value = actions.toList()
        }

        suspend fun firstAction(predicate: (String) -> Boolean) {
            actionsFlow.first { list -> list.any(predicate) }
        }

        override fun playAlbum(album: Album, songs: List<Song>, startIndex: Int, shuffle: Boolean) {
            record("playAlbum:${album.id}:${songs.joinToString(",") { it.id }}:shuffle=$shuffle")
        }

        override fun playSongs(songs: List<Song>, startIndex: Int, sourceContext: QueueSourceContext?, shuffle: Boolean) {
            record("playSongs:${songs.joinToString(",") { it.id }}:source=${sourceContext?.sourceId}:shuffle=$shuffle")
        }

        override fun playNext(songs: List<Song>) {
            record("playNext:${songs.joinToString(",") { it.id }}")
        }

        override fun playLater(songs: List<Song>) {
            record("playLater:${songs.joinToString(",") { it.id }}")
        }

        override fun connect() = Unit
        override fun disconnect() = Unit
        override fun playNext(song: Song) = Unit
        override fun playLater(song: Song) = Unit
        override fun removeQueueItem(queueItemId: String) = Unit
        override fun moveQueueItem(fromIndex: Int, toIndex: Int) = Unit
        override fun skipToQueueIndex(index: Int) = Unit
        override fun togglePlayPause() = Unit
        override fun play() = Unit
        override fun pause() = Unit
        override fun stopAndClearQueue() = Unit
        override fun seekTo(positionMs: Long) = Unit
        override fun skipToNext() = Unit
        override fun skipToPrevious() = Unit
        override fun toggleShuffle() = Unit
        override fun cycleRepeatMode() = Unit
        override fun toggleAutoplay() = Unit
        override fun toggleFavoriteCurrent() = Unit
        override fun toggleFavorite(song: Song) = Unit
        override fun toggleFavoriteAlbum(album: Album) = Unit
        override fun toggleFavoriteArtist(artist: Artist) = Unit
        override fun clearError() = Unit
        override fun startSleepTimer(minutes: Int) = Unit
        override fun startSleepTimerEndOfTrack() = Unit
        override fun cancelSleepTimer() = Unit
        override fun setPlaybackSpeed(speed: Float) = Unit
        override fun setLockPitch(lockPitch: Boolean) = Unit
        override fun setEqEnabled(enabled: Boolean) = Unit
        override fun selectEqPreset(preset: EqPreset) = Unit
        override fun setEqBandLevel(bandIndex: Int, levelMb: Int) = Unit
        override fun createSystemEqualizerIntent(): Intent = Intent()
        override fun setOfflineMode(enabled: Boolean) = Unit
        override fun observeDownloads(serverId: ServerId): Flow<ImmutableList<OfflineDownloadRecord>> = flowOf(persistentListOf())
        override fun observeDownloadedSongIds(serverId: ServerId): Flow<Set<String>> = flowOf(emptySet())
        override fun downloadSong(song: Song, quality: OfflineDownloadQuality?) = Unit
        override fun downloadAlbum(album: Album, songs: List<Song>, quality: OfflineDownloadQuality?) = Unit
        override fun downloadPlaylist(playlist: Playlist, songs: List<Song>, quality: OfflineDownloadQuality?) = Unit
        override fun pauseDownload(serverId: ServerId, songId: String) = Unit
        override fun resumeDownload(serverId: ServerId, songId: String) = Unit
        override fun retryDownload(serverId: ServerId, songId: String) = Unit
        override fun deleteDownload(serverId: ServerId, songId: String) = Unit
        override fun deleteAllDownloads(serverId: ServerId) = Unit
        override fun getStreamCacheUsedBytes(): Long = 0L
        override fun getOfflineDownloadsUsedBytes(): Long = 0L
        override fun clearStreamCache() = Unit
        override fun updateStreamCacheQuotaMb(limitMb: Int) = Unit
        override fun triggerOfflineSync() = Unit
        override fun setStatusBarLyricsEnabled(enabled: Boolean) = Unit
        override fun updateLiveLyricLine(text: String?) = Unit
    }

    private class GateLibraryRepository(
        private val onObserveAlbum: (ServerId, String) -> Flow<AlbumWithSongs?> = { _, _ -> flowOf(null) },
        private val onRefreshAlbum: suspend (ServerId, String) -> Result<AlbumWithSongs> = { _, _ ->
            Result.failure(UnsupportedOperationException())
        },
        private val onObserveArtist: (ServerId, String) -> Flow<ArtistWithAlbums?> = { _, _ -> flowOf(null) },
        private val onRefreshArtist: suspend (ServerId, String) -> Result<ArtistWithAlbums> = { _, _ ->
            Result.failure(UnsupportedOperationException())
        },
        private val onRefreshPlaylist: suspend (ServerId, String) -> Result<PlaylistWithSongs> = { _, _ ->
            Result.failure(UnsupportedOperationException())
        },
        private val onObserveStarred: (ServerId) -> Flow<StarredItems> = { flowOf(StarredItems()) },
    ) : LibraryRepository {
        override fun pagedAlbums(serverId: ServerId, type: AlbumListType, genre: String?, musicFolderId: String?): Flow<PagingData<Album>> =
            flowOf(PagingData.empty())
        override fun pagedAlbumsByReleaseYear(serverId: ServerId, descending: Boolean, musicFolderId: String?): Flow<PagingData<Album>> =
            flowOf(PagingData.empty())
        override fun observeAlbumDetail(serverId: ServerId, albumId: String): Flow<AlbumWithSongs?> =
            onObserveAlbum(serverId, albumId)
        override suspend fun refreshAlbumDetail(serverId: ServerId, albumId: String): Result<AlbumWithSongs> =
            onRefreshAlbum(serverId, albumId)
        override fun observeArtists(serverId: ServerId): Flow<ImmutableList<Artist>> = flowOf(persistentListOf())
        override suspend fun refreshArtists(serverId: ServerId, musicFolderId: String?): Result<Unit> = Result.success(Unit)
        override fun observeArtistDetail(serverId: ServerId, artistId: String): Flow<ArtistWithAlbums?> =
            onObserveArtist(serverId, artistId)
        override suspend fun refreshArtistDetail(serverId: ServerId, artistId: String): Result<ArtistWithAlbums> =
            onRefreshArtist(serverId, artistId)
        override fun observePlaylists(serverId: ServerId): Flow<ImmutableList<Playlist>> = flowOf(persistentListOf())
        override suspend fun refreshPlaylists(serverId: ServerId): Result<Unit> = Result.success(Unit)
        override fun observePlaylistDetail(serverId: ServerId, playlistId: String): Flow<PlaylistWithSongs?> = flowOf(null)
        override suspend fun refreshPlaylistDetail(serverId: ServerId, playlistId: String): Result<PlaylistWithSongs> =
            onRefreshPlaylist(serverId, playlistId)
        override fun observeGenres(serverId: ServerId): Flow<ImmutableList<Genre>> = flowOf(persistentListOf())
        override suspend fun refreshGenres(serverId: ServerId): Result<Unit> = Result.success(Unit)
        override fun observeStarred(serverId: ServerId): Flow<StarredItems> = onObserveStarred(serverId)
        override suspend fun refreshStarred(serverId: ServerId, musicFolderId: String?): Result<Unit> = Result.success(Unit)
        override fun observeMusicFolders(serverId: ServerId): Flow<ImmutableList<MusicFolder>> = flowOf(persistentListOf())
        override suspend fun refreshMusicFolders(serverId: ServerId): Result<Unit> = Result.success(Unit)
        override fun search(serverId: ServerId, queryFlow: Flow<String>, offlineOnly: Boolean, musicFolderId: String?): Flow<SearchUiResult> =
            flowOf(SearchUiResult(query = "", source = SearchSource.OFFLINE_FTS))
        override suspend fun clearServerData(serverId: ServerId) = Unit
        override suspend fun replaceLocalFolderLibrary(
            serverId: ServerId,
            songs: List<Song>,
            albums: List<Album>,
            artists: List<Artist>,
            genres: List<Genre>,
            playlists: List<PlaylistWithSongs>,
        ) = Unit
        override suspend fun loadLocalAlbums(serverId: ServerId, listType: AlbumListType, limit: Int): ImmutableList<Album> =
            persistentListOf()
    }

    private class MinimalServerRepository(initialServers: List<ServerConfig>) : ServerRepository {
        private val serversFlow = MutableStateFlow(initialServers.toImmutableList())
        private val activeFlow = MutableStateFlow(initialServers.firstOrNull { it.isActive })
        override val servers: Flow<ImmutableList<ServerConfig>> = serversFlow
        override val activeServer: Flow<ServerConfig?> = activeFlow
        override suspend fun testAndSaveServer(draft: ServerDraft): Result<ServerConfig> = Result.failure(UnsupportedOperationException())
        override suspend fun saveLocalFolderServer(name: String, folderUri: String, existingId: ServerId?): Result<ServerConfig> =
            Result.failure(UnsupportedOperationException())
        override suspend fun setActiveServer(serverId: ServerId) {
            serversFlow.value = serversFlow.value.map { it.copy(isActive = it.id == serverId) }.toImmutableList()
            activeFlow.value = serversFlow.value.firstOrNull { it.id == serverId }
        }
        override suspend fun deleteServer(serverId: ServerId) = Unit
        override suspend fun updateMusicFolder(serverId: ServerId, folderId: String?) = Unit
        override suspend fun getDecryptedSecret(serverId: ServerId): String? = null
    }

    private class MinimalSubsonicApiClient : SubsonicApiClient {
        override suspend fun getAlbumList2(
            serverId: ServerId,
            type: AlbumListType,
            size: Int,
            offset: Int,
            genre: String?,
            musicFolderId: String?,
            fromYear: Int?,
            toYear: Int?,
        ): ImmutableList<Album> = persistentListOf(
            Album(
                id = "${serverId.value}-${type.name}-1",
                serverId = serverId,
                title = "${type.name} Album",
                displayArtist = "Artist",
            ),
        )
        override suspend fun getOpenSubsonicExtensions(baseUrl: String, fallbackUrl: String?, allowInsecureHttp: Boolean, pinnedCertSha256: String?): OpenSubsonicCapabilities = OpenSubsonicCapabilities()
        override suspend fun ping(server: ServerConfig, secret: String): PingResult = PingResult(true, "1.16.1")
        override suspend fun ping(serverId: ServerId): PingResult = PingResult(true, "1.16.1")
        override suspend fun getAlbum(serverId: ServerId, albumId: String): AlbumWithSongs = error("unused")
        override suspend fun getArtists(serverId: ServerId, musicFolderId: String?): ImmutableList<Artist> = persistentListOf()
        override suspend fun getArtist(serverId: ServerId, artistId: String): ArtistWithAlbums = error("unused")
        override suspend fun getPlaylists(serverId: ServerId, username: String?): ImmutableList<Playlist> = persistentListOf()
        override suspend fun getPlaylist(serverId: ServerId, playlistId: String): PlaylistWithSongs = error("unused")
        override suspend fun getGenres(serverId: ServerId): ImmutableList<Genre> = persistentListOf()
        override suspend fun getStarred2(serverId: ServerId, musicFolderId: String?): StarredItems = StarredItems()
        override suspend fun getMusicFolders(serverId: ServerId): ImmutableList<MusicFolder> = persistentListOf()
        override suspend fun getIndexes(serverId: ServerId, musicFolderId: String?, ifModifiedSince: Long?): IndexesResult = IndexesResult(0L)
        override suspend fun search3(serverId: ServerId, query: String, artistCount: Int, artistOffset: Int, albumCount: Int, albumOffset: Int, songCount: Int, songOffset: Int, musicFolderId: String?): SearchResults = SearchResults()
        override suspend fun getSimilarSongs2(serverId: ServerId, songId: String, count: Int): ImmutableList<Song> = persistentListOf()
        override suspend fun getRandomSongs(serverId: ServerId, size: Int, genre: String?, musicFolderId: String?): ImmutableList<Song> = persistentListOf()
        override suspend fun star(serverId: ServerId, songId: String?, albumId: String?, artistId: String?) = Unit
        override suspend fun unstar(serverId: ServerId, songId: String?, albumId: String?, artistId: String?) = Unit
    }

    private class NoOpPlaybackPersistenceRepository : PlaybackPersistenceRepository {
        override suspend fun saveQueueSnapshot(serverId: ServerId, snapshot: PlaybackQueueSnapshot) = Unit
        override suspend fun updatePlaybackPosition(serverId: ServerId, currentIndex: Int, positionMs: Long) = Unit
        override suspend fun loadQueueSnapshot(serverId: ServerId): PlaybackQueueSnapshot? = null
        override suspend fun recordPlayHistory(song: Song, playedAtEpochMs: Long, durationPlayedMs: Long) = Unit
        override fun observeRecentHistory(serverId: ServerId, limit: Int): Flow<ImmutableList<Song>> = flowOf(persistentListOf())
        override suspend fun setSongStarredLocal(serverId: ServerId, songId: String, isStarred: Boolean, starredAtEpochMs: Long?) = Unit
    }

    private class NoOpLocalFolderBridge : LocalFolderSessionBridge {
        override fun observeFolderStats(serverId: ServerId): Flow<List<LocalFolderStats>> = flowOf(emptyList())
        override suspend fun scanFolder(server: ServerConfig, force: Boolean): Result<LocalFolderScanSummary> =
            Result.success(LocalFolderScanSummary(0, 0, 0, changed = false))
        override fun startWatching(server: ServerConfig, onLibraryUpdated: suspend (LocalFolderScanSummary) -> Unit) = Unit
        override fun stopWatching() = Unit
        override fun clearServerCache(serverId: ServerId) = Unit
        override fun releasePersistableReadPermission(folderUriOrManifest: String) = Unit
        override fun releaseSingleFolderPermission(folderUri: String) = Unit
    }
}
