package com.amplayer.navidrome.ui.plugin

import android.content.Intent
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
import com.amplayer.navidrome.core.model.PlaybackQueueSnapshot
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.QueueSourceContext
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.ServerKind
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.playback.OfflineDownloadQuality
import com.amplayer.navidrome.core.playback.PlaybackController
import com.amplayer.navidrome.core.playback.PlaybackUiState
import com.amplayer.navidrome.core.playback.dsp.EqPreset
import com.amplayer.navidrome.core.playback.dsp.EqualizerState
import com.amplayer.navidrome.core.playback.timer.SleepTimerState
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.source.InstalledPlugin
import com.amplayer.navidrome.core.source.MusicSource
import com.amplayer.navidrome.core.source.PluginAlbumDetail
import com.amplayer.navidrome.core.source.PluginAuthState
import com.amplayer.navidrome.core.source.PluginCatalogPage
import com.amplayer.navidrome.core.source.PluginManager
import com.amplayer.navidrome.core.source.PluginPlaylistDetail
import com.amplayer.navidrome.core.source.PluginUserPlaylistsPage
import com.amplayer.navidrome.core.source.ResolvedStreamMedia
import com.amplayer.navidrome.core.source.SourceCapabilities
import com.amplayer.navidrome.core.source.SourceRegistry
import com.amplayer.navidrome.ui.HomeShelfItem
import com.amplayer.navidrome.core.subsonic.ServerDraft
import com.amplayer.navidrome.core.subsonic.ServerRepository
import com.amplayer.navidrome.core.subsonic.SubsonicApiClient
import com.amplayer.navidrome.core.subsonic.model.AlbumListType
import com.amplayer.navidrome.core.subsonic.model.AlbumWithSongs
import com.amplayer.navidrome.core.subsonic.model.ArtistWithAlbums
import com.amplayer.navidrome.core.subsonic.model.PlaylistWithSongs
import com.amplayer.navidrome.core.subsonic.model.StarredItems
import androidx.paging.PagingData
import com.amplayer.navidrome.local.LocalFolderScanSummary
import com.amplayer.navidrome.local.LocalFolderStats
import com.amplayer.navidrome.ui.AlbumQuickPlayMode
import com.amplayer.navidrome.ui.LibraryBrowseViewModel
import com.amplayer.navidrome.ui.LocalFolderSessionBridge
import com.amplayer.navidrome.ui.PlaylistQuickPlayMode
import com.amplayer.navidrome.ui.ServerSessionCoordinator
import java.io.IOException
import java.lang.reflect.Proxy
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PluginMultiPagePlaylistPaginationTest {

    private val testDispatcher = StandardTestDispatcher()
    private val pluginServerId = ServerId.forPlugin("demo-paged")
    private val pluginServer = ServerConfig(
        id = pluginServerId,
        name = "Demo Paged Plugin",
        primaryUrl = "plugin://demo-paged",
        username = "",
        authMode = AuthMode.SUBSONIC_TOKEN_SALT,
        kind = ServerKind.PLUGIN,
        isActive = true,
    )

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun makeSongs(range: IntRange, prefix: String = "s"): ImmutableList<Song> =
        range.map { idx ->
            Song(
                id = "$prefix-$idx",
                serverId = pluginServerId,
                title = "Track #$idx",
                displayArtist = "Demo Artist",
                durationMs = 180_000L,
            )
        }.toImmutableList()

    // -------------------------------------------------------------------------
    // 1. Pure Pagination State & Duplicate-Safe Key / Merge Semantics
    // -------------------------------------------------------------------------

    @Test
    fun trackListPaginationMerges266TracksAcross3PagesAndStopsAtEnd() {
        val playlist = Playlist(
            id = "pl-266",
            serverId = pluginServerId,
            name = "Large Mix",
            songCount = 266,
            isReadOnly = true,
        )
        val initialDetail = PluginPlaylistDetail(
            playlist = playlist,
            page = PluginCatalogPage(items = makeSongs(1..100), page = 1, isEnd = false),
            songsIsEnd = false,
            songsNextPage = 2,
        )

        val state1 = PluginTrackListPaginationState.fromInitialPlaylistDetail(initialDetail)
        assertTrue(state1.hasMoreSongs)
        assertEquals(2, state1.nextSongsPageToLoad)
        assertEquals(1, state1.songsPage)

        // Page 2 includes boundary overlap (s-100) + s-101..200
        val (afterPage2, state2) = state1.mergeSongsPageResult(
            existingSongs = initialDetail.songs,
            pageResult = PluginCatalogPage(items = makeSongs(100..200), page = 2, isEnd = false),
        )
        assertEquals(200, afterPage2.size)
        assertEquals("s-1", afterPage2.first().id)
        assertEquals("s-200", afterPage2.last().id)
        assertTrue(state2.hasMoreSongs)
        assertEquals(3, state2.nextSongsPageToLoad)

        // Page 3 finishes with 201..266 and isEnd = true
        val (afterPage3, state3) = state2.mergeSongsPageResult(
            existingSongs = afterPage2,
            pageResult = PluginCatalogPage(items = makeSongs(201..266), page = 3, isEnd = true),
        )
        assertEquals(266, afterPage3.size)
        assertEquals("s-266", afterPage3.last().id)
        assertFalse(state3.hasMoreSongs)
        assertTrue(state3.songsIsEnd)
        assertNull(state3.nextSongsPageToLoad)
        assertEquals(3, state3.songsPage)
    }

    @Test
    fun duplicateIdsKeepCrashProofKeysPreserveIntentionalPage1DupsAndHaltRepeatLoop() {
        val s1 = Song(id = "dup-1", serverId = pluginServerId, title = "One", displayArtist = "A")
        val s2 = Song(id = "dup-2", serverId = pluginServerId, title = "Two", displayArtist = "A")
        val s3 = Song(id = "dup-3", serverId = pluginServerId, title = "Three", displayArtist = "A")

        // Intentional duplicate song ID within page 1 is preserved, while keys stay unique
        val page1Songs = persistentListOf(s1, s2, s1)
        val keys = resolveDuplicateSafeTrackKeys(page1Songs)
        assertEquals(listOf("dup-1", "dup-2", "dup-1_2"), keys)
        assertEquals(3, keys.toSet().size)

        val state1 = PluginTrackListPaginationState(songsPage = 1, songsIsEnd = false, songsNextPage = 2)
        val (afterPage2, state2) = state1.mergeSongsPageResult(
            existingSongs = page1Songs,
            pageResult = PluginCatalogPage(items = persistentListOf(s2, s3), page = 2, isEnd = false),
        )
        assertEquals(listOf("dup-1", "dup-2", "dup-1", "dup-3"), afterPage2.map { it.id })
        assertTrue(state2.hasMoreSongs)

        // Broken plugin repeats existing items with isEnd = false -> must halt immediately
        val (afterBrokenPage3, state3) = state2.mergeSongsPageResult(
            existingSongs = afterPage2,
            pageResult = PluginCatalogPage(items = persistentListOf(s1, s2, s3), page = 3, isEnd = false),
        )
        assertEquals(afterPage2, afterBrokenPage3)
        assertTrue(state3.songsIsEnd)
        assertFalse(state3.hasMoreSongs)
        assertNull(state3.nextSongsPageToLoad)
    }

    @Test
    fun collectBoundedPluginSongsRespects10Page1000TrackCapAndHandlesPartialFailure() = runTest(testDispatcher) {
        val page1 = makeSongs(1..100)
        val initialState = PluginTrackListPaginationState(songsPage = 1, songsIsEnd = false, songsNextPage = 2)

        val fetchedPages = mutableListOf<Int>()
        val bounded = collectBoundedPluginSongs(
            initialSongs = page1,
            initialPagination = initialState,
            fetchPage = { page ->
                fetchedPages += page
                val start = (page - 1) * 100 + 1
                val end = page * 100
                Result.success(PluginCatalogPage(items = makeSongs(start..end), page = page, isEnd = page >= 12))
            },
        )
        assertEquals((2..10).toList(), fetchedPages)
        assertEquals(1_000, bounded.songs.size)
        assertTrue(bounded.pagination.hasMoreSongs)
        assertEquals(11, bounded.pagination.nextSongsPageToLoad)

        // Transient error on page 3 keeps pages 1..2 intact
        val partial = collectBoundedPluginSongs(
            initialSongs = page1,
            initialPagination = initialState,
            fetchPage = { page ->
                if (page == 2) {
                    Result.success(PluginCatalogPage(items = makeSongs(101..200), page = 2, isEnd = false))
                } else {
                    Result.failure(IOException("rate limit"))
                }
            },
        )
        assertEquals(200, partial.songs.size)
        assertEquals(3, partial.pagination.nextSongsPageToLoad)
        assertTrue(partial.pagination.hasMoreSongs)
    }

    @Test
    fun pluginLibraryStateHaltsPaginationWhenDuplicatePageReturnedWithIsEndFalse() {
        val s1 = Song(id = "ls-1", serverId = pluginServerId, title = "Liked 1", displayArtist = "A")
        val al1 = Album(id = "al-1", serverId = pluginServerId, title = "Album 1", displayArtist = "A")
        val ar1 = Artist(id = "ar-1", serverId = pluginServerId, name = "Artist 1")
        val pl1 = Playlist(id = "pl-1", serverId = pluginServerId, name = "Playlist 1")

        val state = PluginLibraryState(serverId = pluginServerId, isLoggedIn = true)
            .mergeLikedSongsPage(PluginCatalogPage(items = persistentListOf(s1), page = 1, isEnd = false))
            .mergeSavedAlbumsPage(PluginCatalogPage(items = persistentListOf(al1), page = 1, isEnd = false))
            .mergeFollowedArtistsPage(PluginCatalogPage(items = persistentListOf(ar1), page = 1, isEnd = false))
            .mergePlaylistsPage(PluginUserPlaylistsPage(created = persistentListOf(pl1), page = 1, isEnd = false))

        assertFalse(state.likedSongsEnd)
        assertFalse(state.albumsEnd)
        assertFalse(state.artistsEnd)
        assertFalse(state.playlistsEnd)

        val afterDuplicatePage2 = state
            .mergeLikedSongsPage(PluginCatalogPage(items = persistentListOf(s1), page = 2, isEnd = false))
            .mergeSavedAlbumsPage(PluginCatalogPage(items = persistentListOf(al1), page = 2, isEnd = false))
            .mergeFollowedArtistsPage(PluginCatalogPage(items = persistentListOf(ar1), page = 2, isEnd = false))
            .mergePlaylistsPage(PluginUserPlaylistsPage(created = persistentListOf(pl1), page = 2, isEnd = false))

        assertTrue(afterDuplicatePage2.likedSongsEnd)
        assertTrue(afterDuplicatePage2.albumsEnd)
        assertTrue(afterDuplicatePage2.artistsEnd)
        assertTrue(afterDuplicatePage2.playlistsEnd)
    }

    // -------------------------------------------------------------------------
    // 2. End-to-End LibraryBrowseViewModel Multi-Page Playlist, Album & Playback
    // -------------------------------------------------------------------------

    @Test
    fun viewModelPaginates266TrackPlaylistPreservesBackNavAndKeepsAccurateMutationCount() = runTest(testDispatcher) {
        val playlist = Playlist(
            id = "pl-like-266",
            serverId = pluginServerId,
            name = "Liked 266",
            songCount = 266,
            isReadOnly = false,
            sourcePayloadJson = """{"cursor":"init"}""",
        )
        var detailCalls = 0
        val songPageCalls = mutableListOf<Int>()
        val source = PagedFakeMusicSource(
            serverId = pluginServerId,
            onPlaylistDetail = { pl, page ->
                detailCalls++
                assertEquals(1, page)
                Result.success(
                    PluginPlaylistDetail(
                        playlist = pl.copy(songCount = 266),
                        page = PluginCatalogPage(items = makeSongs(1..100), page = 1, isEnd = false),
                        songsIsEnd = false,
                        songsNextPage = 2,
                    ),
                )
            },
            onPlaylistSongs = { _, page ->
                songPageCalls += page
                when (page) {
                    2 -> Result.success(PluginCatalogPage(items = makeSongs(101..200), page = 2, isEnd = false))
                    3 -> Result.success(PluginCatalogPage(items = makeSongs(201..266), page = 3, isEnd = true))
                    else -> Result.success(PluginCatalogPage(items = persistentListOf(), page = page, isEnd = true))
                }
            },
        )
        val errors = CopyOnWriteArrayList<Throwable>()
        val vmScope = CoroutineScope(
            SupervisorJob() + testDispatcher + CoroutineExceptionHandler { _, e -> errors += e },
        )
        try {
        val playback = RecordingPlaybackController()
        val sessionCoordinator = newSessionCoordinator(pluginServerId)
        val vm = createViewModel(
            source = source,
            playback = playback,
            scope = vmScope,
            sessionCoordinator = sessionCoordinator,
        )
        advanceUntilIdle()

        val routeState = vm.observePlaylistRouteState(pluginServerId, playlist.id)
        val paginationState = vm.observePluginPlaylistPaginationState(pluginServerId, playlist.id)
        vmScope.launch { routeState.collect {} }
        vmScope.launch { paginationState.collect {} }
        advanceUntilIdle()

        vm.openPlaylist(playlist)
        advanceUntilIdle()

        assertEquals(100, routeState.value.detail?.songs?.size)
        assertTrue(paginationState.value.hasMoreSongs)
        assertEquals(2, paginationState.value.nextSongsPageToLoad)

        // Page 2 -> 200 tracks
        vm.loadMorePluginPlaylistSongs(playlist)
        advanceUntilIdle()
        assertEquals(200, routeState.value.detail?.songs?.size)
        assertTrue(paginationState.value.hasMoreSongs)
        assertEquals(3, paginationState.value.nextSongsPageToLoad)

        // Back navigation calls ensurePlaylistPrepared -> must NOT clobber 200 tracks back to page 1!
        vm.ensurePlaylistPrepared(pluginServerId, playlist.id)
        advanceUntilIdle()
        assertEquals(1, detailCalls)
        assertEquals(200, routeState.value.detail?.songs?.size)

        // Page 3 -> 266 tracks, reaches end
        vm.loadMorePluginPlaylistSongs(playlist)
        advanceUntilIdle()
        assertEquals(266, routeState.value.detail?.songs?.size)
        assertEquals(266, routeState.value.detail?.playlist?.songCount)
        assertFalse(paginationState.value.hasMoreSongs)
        assertTrue(paginationState.value.songsIsEnd)
        assertEquals(listOf(2, 3), songPageCalls)
        } finally {
            vmScope.cancel()
        }
    }

    @Test
    fun removingTrackFromPartiallyPaginatedPlaylistDecrementsReportedCountInsteadOfTruncatingToLoadedSize() =
        runTest(testDispatcher) {
            val playlist = Playlist(
                id = "pl-partial-mutate",
                serverId = pluginServerId,
                name = "Editable 266",
                songCount = 266,
                isReadOnly = false,
            )
            val blockRefresh = CompletableDeferred<Unit>()
            var detailCalls = 0
            val source = PagedFakeMusicSource(
                serverId = pluginServerId,
                onPlaylistDetail = { pl, _ ->
                    detailCalls++
                    if (detailCalls > 1) blockRefresh.await()
                    Result.success(
                        PluginPlaylistDetail(
                            playlist = pl.copy(songCount = 266),
                            page = PluginCatalogPage(items = makeSongs(1..100), page = 1, isEnd = false),
                            songsIsEnd = false,
                            songsNextPage = 2,
                        ),
                    )
                },
            )
            val vmScope = CoroutineScope(SupervisorJob() + testDispatcher)
            try {
                val playback = RecordingPlaybackController()
                val vm = createViewModel(source = source, playback = playback, scope = vmScope)
                advanceUntilIdle()

                val routeState = vm.observePlaylistRouteState(pluginServerId, playlist.id)
                vmScope.launch { routeState.collect {} }
                advanceUntilIdle()
                vm.openPlaylist(playlist)
                advanceUntilIdle()
                assertEquals(100, routeState.value.detail?.songs?.size)
                assertEquals(266, routeState.value.detail?.playlist?.songCount)

                // Optimistic removal while only page 1 (100 of 266) is loaded must show 265, not 99
                vm.onPluginPlaylistTracksMutated(pluginServerId, playlist.id, removedSongId = "s-1")
                advanceUntilIdle()
                assertEquals(99, routeState.value.detail?.songs?.size)
                assertEquals(265, routeState.value.detail?.playlist?.songCount)
                blockRefresh.complete(Unit)
                advanceUntilIdle()
            } finally {
                vmScope.cancel()
            }
        }

    @Test
    fun viewModelPlayAndShufflePlaylistExpandsAll266TracksIntoPlaybackQueue() = runTest(testDispatcher) {
        val playlist = Playlist(
            id = "pl-shuffle-266",
            serverId = pluginServerId,
            name = "Full Shuffle 266",
            songCount = 266,
            isReadOnly = true,
        )
        val source = PagedFakeMusicSource(
            serverId = pluginServerId,
            onPlaylistDetail = { pl, _ ->
                Result.success(
                    PluginPlaylistDetail(
                        playlist = pl.copy(songCount = 266),
                        page = PluginCatalogPage(items = makeSongs(1..100), page = 1, isEnd = false),
                        songsIsEnd = false,
                        songsNextPage = 2,
                    ),
                )
            },
            onPlaylistSongs = { _, page ->
                when (page) {
                    2 -> Result.success(PluginCatalogPage(items = makeSongs(101..200), page = 2, isEnd = false))
                    3 -> Result.success(PluginCatalogPage(items = makeSongs(201..266), page = 3, isEnd = true))
                    else -> Result.success(PluginCatalogPage(items = persistentListOf(), page = page, isEnd = true))
                }
            },
        )
        val vmScope = CoroutineScope(SupervisorJob() + testDispatcher)
        try {
            val playback = RecordingPlaybackController()
            val vm = createViewModel(source = source, playback = playback, scope = vmScope)
            advanceUntilIdle()

            val routeState = vm.observePlaylistRouteState(pluginServerId, playlist.id)
            val paginationState = vm.observePluginPlaylistPaginationState(pluginServerId, playlist.id)
            vmScope.launch { routeState.collect {} }
            vmScope.launch { paginationState.collect {} }
            advanceUntilIdle()

            // 1. Open playlist (page 1 loaded: 100 tracks), then tap Shuffle -> must enqueue ALL 266 tracks!
            vm.openPlaylist(playlist)
            advanceUntilIdle()
            val page1Songs = routeState.value.detail!!.songs
            assertEquals(100, page1Songs.size)

            vm.playPlaylist(playlist, page1Songs, startIndex = 0, shuffle = true)
            advanceUntilIdle()

            assertEquals(1, playback.playSongsCalls.size)
            assertEquals(266, playback.playSongsCalls.single().songs.size)
            assertTrue(playback.playSongsCalls.single().shuffle)
            assertEquals(266, routeState.value.detail?.songs?.size)
            assertTrue(paginationState.value.songsIsEnd)

            // 2. Hero/context-menu quick play on a fresh uncached 266-track playlist (PLAY_NOW & PLAY_LATER)
            val heroPlaylist = playlist.copy(id = "pl-hero-266", name = "Hero 266")
            vm.playPlaylistByFetch(heroPlaylist, PlaylistQuickPlayMode.PLAY_NOW)
            advanceUntilIdle()
            assertEquals(2, playback.playSongsCalls.size)
            assertEquals(266, playback.playSongsCalls.last().songs.size)
            assertFalse(playback.playSongsCalls.last().shuffle)

            vm.playPlaylistLaterByFetch(heroPlaylist)
            advanceUntilIdle()
            assertEquals(1, playback.playLaterCalls.size)
            assertEquals(266, playback.playLaterCalls.single().size)
        } finally {
            vmScope.cancel()
        }
    }

    @Test
    fun viewModelPaginatesMultiPageAlbumAndExpandsFullAlbumOnQuickPlay() = runTest(testDispatcher) {
        val album = Album(
            id = "al-boxset-135",
            serverId = pluginServerId,
            title = "Complete Box Set",
            displayArtist = "Demo Orchestra",
            songCount = 135,
        )
        val source = PagedFakeMusicSource(
            serverId = pluginServerId,
            onAlbumDetail = { al, _ ->
                Result.success(
                    PluginAlbumDetail(
                        album = al.copy(songCount = 135),
                        page = PluginCatalogPage(items = makeSongs(1..100, prefix = "al"), page = 1, isEnd = false),
                        songsIsEnd = false,
                        songsNextPage = 2,
                    ),
                )
            },
            onAlbumSongs = { _, page ->
                if (page == 2) {
                    Result.success(PluginCatalogPage(items = makeSongs(101..135, prefix = "al"), page = 2, isEnd = true))
                } else {
                    Result.success(PluginCatalogPage(items = persistentListOf(), page = page, isEnd = true))
                }
            },
        )
        val vmScope = CoroutineScope(SupervisorJob() + testDispatcher)
        try {
            val playback = RecordingPlaybackController()
            val vm = createViewModel(source = source, playback = playback, scope = vmScope)
            advanceUntilIdle()

            val albumRoute = vm.observeAlbumRouteState(pluginServerId, album.id)
            val albumPagination = vm.observePluginAlbumPaginationState(pluginServerId, album.id)
            vmScope.launch { albumRoute.collect {} }
            vmScope.launch { albumPagination.collect {} }
            advanceUntilIdle()

            vm.openAlbum(album)
            advanceUntilIdle()
            assertEquals(100, albumRoute.value.detail?.songs?.size)
            assertTrue(albumPagination.value.hasMoreSongs)

            vm.loadMorePluginAlbumSongs(album)
            advanceUntilIdle()
            assertEquals(135, albumRoute.value.detail?.songs?.size)
            assertFalse(albumPagination.value.hasMoreSongs)

            // Fresh album quick play via playAlbumByFetch expands all 135 tracks
            val secondBox = album.copy(id = "al-boxset-2", title = "Box Set 2")
            vm.playAlbumByFetch(secondBox, AlbumQuickPlayMode.SHUFFLE)
            advanceUntilIdle()
            assertEquals(1, playback.playAlbumCalls.size)
            assertEquals(135, playback.playAlbumCalls.single().songs.size)
            assertTrue(playback.playAlbumCalls.single().shuffle)
        } finally {
            vmScope.cancel()
        }
    }

    @Test
    fun viewModelShuffleFavoriteSongsExpandsAllPagesForPlugin() = runTest(testDispatcher) {
        val source = PagedFakeMusicSource(
            serverId = pluginServerId,
            onLikedSongs = { page ->
                when (page) {
                    1 -> Result.success(PluginCatalogPage(items = makeSongs(1..100, prefix = "lk"), page = 1, isEnd = false))
                    2 -> Result.success(PluginCatalogPage(items = makeSongs(101..200, prefix = "lk"), page = 2, isEnd = false))
                    3 -> Result.success(PluginCatalogPage(items = makeSongs(201..266, prefix = "lk"), page = 3, isEnd = true))
                    else -> Result.success(PluginCatalogPage(items = persistentListOf(), page = page, isEnd = true))
                }
            },
        )
        val vmScope = CoroutineScope(SupervisorJob() + testDispatcher)
        try {
            val playback = RecordingPlaybackController()
            val vm = createViewModel(source = source, playback = playback, scope = vmScope)
            advanceUntilIdle()

            val started = vm.shuffleFavoriteSongs(pluginServerId)
            assertTrue(started)
            assertEquals(1, playback.playSongsCalls.size)
            assertEquals(266, playback.playSongsCalls.single().songs.size)
            assertTrue(playback.playSongsCalls.single().shuffle)
        } finally {
            vmScope.cancel()
        }
    }

    @Test
    fun sourceSwitchCancelsInFlightPlaylistPaginationWithoutCommittingStaleQueue() = runTest(testDispatcher) {
        val playlist = Playlist(
            id = "pl-cancel-266",
            serverId = pluginServerId,
            name = "Switch Cancel",
            songCount = 266,
        )
        val enteredPage2 = CompletableDeferred<Unit>()
        val releasePage2 = CompletableDeferred<Unit>()
        val source = PagedFakeMusicSource(
            serverId = pluginServerId,
            onPlaylistDetail = { pl, _ ->
                Result.success(
                    PluginPlaylistDetail(
                        playlist = pl,
                        page = PluginCatalogPage(items = makeSongs(1..100), page = 1, isEnd = false),
                        songsIsEnd = false,
                        songsNextPage = 2,
                    ),
                )
            },
            onPlaylistSongs = { _, page ->
                if (page == 2) {
                    enteredPage2.complete(Unit)
                    releasePage2.await()
                }
                Result.success(PluginCatalogPage(items = makeSongs(101..200), page = page, isEnd = true))
            },
        )
        val vmScope = CoroutineScope(SupervisorJob() + testDispatcher)
        try {
            val playback = RecordingPlaybackController()
            val activeServerFlow = MutableStateFlow<ServerConfig?>(pluginServer)
            val sessionCoordinator = newSessionCoordinator(pluginServerId)
            val vm = createViewModel(
                source = source,
                playback = playback,
                scope = vmScope,
                activeServerFlow = activeServerFlow,
                sessionCoordinator = sessionCoordinator,
            )
            advanceUntilIdle()

            vm.playPlaylistByFetch(playlist, PlaylistQuickPlayMode.PLAY_NOW)
            advanceUntilIdle()
            withTimeout(5_000L) { enteredPage2.await() }

            // Switch to another server while page 2 is still in flight
            val otherServer = ServerConfig(
                id = ServerId("srv-other"),
                name = "Other",
                primaryUrl = "https://other.example.com",
                username = "u",
                isActive = true,
            )
            sessionCoordinator.prepareSwitch(otherServer.id)
            activeServerFlow.value = otherServer
            releasePage2.complete(Unit)
            advanceUntilIdle()

            assertTrue(playback.playSongsCalls.isEmpty())
        } finally {
            vmScope.cancel()
        }
    }

    // -------------------------------------------------------------------------
    // 3. Issue #14: Plugin Playlist SongCount Sync & Shuffle Completeness
    // -------------------------------------------------------------------------

    @Test
    fun syncPlaylistSongCountIsStrictlyScopedPreservesFieldsAndNeverShrinksPartialTotals() {
        val otherServerId = ServerId.forPlugin("other-plugin")
        val created = Playlist(
            id = "pl-123",
            serverId = pluginServerId,
            name = "Night Drive",
            comment = "Curated mix",
            owner = "alice",
            isPublic = true,
            songCount = 100,
            durationSec = 18_000,
            coverArtId = "cover-123",
            isReadOnly = false,
            sourcePayloadJson = """{"cursor":"abc"}""",
        )
        val otherPlaylist = Playlist(
            id = "pl-other",
            serverId = pluginServerId,
            name = "Other",
            songCount = 50,
        )
        val initial = PluginLibraryState(
            serverId = pluginServerId,
            authRevision = 7L,
            isLoggedIn = true,
            createdPlaylists = persistentListOf(created, otherPlaylist),
            recentlyPlayedItems = persistentListOf(HomeShelfItem.Playlist(created)),
        )

        // Wrong serverId must not mutate state
        val wrongServer = initial.withPlaylistSongCountSynced(
            targetServerId = otherServerId,
            playlistId = "pl-123",
            resolvedSongCount = 123,
            isComplete = true,
        )
        assertEquals(100, wrongServer.createdPlaylists.first().songCount)

        // Wrong authRevision (account switched) must not mutate state
        val wrongAccount = initial.withPlaylistSongCountSynced(
            targetServerId = pluginServerId,
            playlistId = "pl-123",
            resolvedSongCount = 123,
            isComplete = true,
            expectedAuthRevision = 6L,
        )
        assertEquals(100, wrongAccount.createdPlaylists.first().songCount)

        // Partial pagination with fewer loaded tracks than known total must NEVER shrink count
        val withHigherKnown = initial.withPlaylistSongCountSynced(
            targetServerId = pluginServerId,
            playlistId = "pl-123",
            resolvedSongCount = 123,
            isComplete = false,
            expectedAuthRevision = 7L,
        )
        assertEquals(123, withHigherKnown.createdPlaylists.first().songCount)
        val partialAttempt = withHigherKnown.withPlaylistSongCountSynced(
            targetServerId = pluginServerId,
            playlistId = "pl-123",
            resolvedSongCount = 100,
            isComplete = false,
            expectedAuthRevision = 7L,
        )
        assertEquals(123, partialAttempt.createdPlaylists.first().songCount)

        // Complete pagination syncs exact count and preserves all other fields
        val synced = initial.withPlaylistSongCountSynced(
            targetServerId = pluginServerId,
            playlistId = "pl-123",
            resolvedSongCount = 123,
            isComplete = true,
            expectedAuthRevision = 7L,
        )
        val updatedCreated = synced.createdPlaylists.first { it.id == "pl-123" }
        assertEquals(created.copy(songCount = 123), updatedCreated)
        assertEquals(50, synced.createdPlaylists.first { it.id == "pl-other" }.songCount)
        assertEquals(123, (synced.recentlyPlayedItems.single() as HomeShelfItem.Playlist).playlist.songCount)
    }

    @Test
    fun playlistDetailPagination100Plus23SyncsTotal123IntoPluginLibraryStateAndShufflesAll123() =
        runTest(testDispatcher) {
            val librarySummaryPlaylist = Playlist(
                id = "pl-123",
                serverId = pluginServerId,
                name = "Cloud Mix",
                owner = "tester",
                coverArtId = "cov-123",
                songCount = 100,
                isReadOnly = false,
                sourcePayloadJson = """{"tag":"cloud"}""",
            )
            val source = PagedFakeMusicSource(
                serverId = pluginServerId,
                onUserPlaylists = { page ->
                    Result.success(
                        PluginUserPlaylistsPage(
                            created = if (page == 1) persistentListOf(librarySummaryPlaylist) else persistentListOf(),
                            page = page,
                            isEnd = true,
                        ),
                    )
                },
                onPlaylistDetail = { pl, _ ->
                    // Detail page 1 returns first 100 tracks with songsIsEnd = false and stale count 100
                    Result.success(
                        PluginPlaylistDetail(
                            playlist = pl.copy(songCount = 100),
                            page = PluginCatalogPage(items = makeSongs(1..100), page = 1, isEnd = false),
                            songsIsEnd = false,
                            songsNextPage = 2,
                        ),
                    )
                },
                onPlaylistSongs = { _, page ->
                    if (page == 2) {
                        Result.success(PluginCatalogPage(items = makeSongs(101..123), page = 2, isEnd = true))
                    } else {
                        Result.success(PluginCatalogPage(items = persistentListOf(), page = page, isEnd = true))
                    }
                },
            )
            val vmScope = CoroutineScope(SupervisorJob() + testDispatcher)
            try {
                val playback = RecordingPlaybackController()
                val vm = createViewModel(
                    source = source,
                    playback = playback,
                    scope = vmScope,
                    pluginManager = loggedInPluginManager(pluginServerId),
                )
                advanceUntilIdle()
                vm.ensurePluginPlaylistsLoaded(force = true)
                advanceUntilIdle()
                assertEquals(100, vm.pluginLibraryState.value.createdPlaylists.single().songCount)

                val routeState = vm.observePlaylistRouteState(pluginServerId, librarySummaryPlaylist.id)
                vmScope.launch { routeState.collect {} }
                advanceUntilIdle()

                // Open detail -> page 1 (100 tracks, hasMore = true)
                vm.openPlaylist(librarySummaryPlaylist)
                advanceUntilIdle()
                assertEquals(100, routeState.value.detail?.songs?.size)
                assertEquals(100, vm.pluginLibraryState.value.createdPlaylists.single().songCount)

                // Load page 2 (+23 tracks -> 123 total, isEnd = true) -> Library state immediately syncs to 123
                vm.loadMorePluginPlaylistSongs(librarySummaryPlaylist)
                advanceUntilIdle()
                assertEquals(123, routeState.value.detail?.songs?.size)
                assertEquals(123, routeState.value.detail?.playlist?.songCount)
                val syncedLibraryPlaylist = vm.pluginLibraryState.value.createdPlaylists.single()
                assertEquals(123, syncedLibraryPlaylist.songCount)
                assertEquals("Cloud Mix", syncedLibraryPlaylist.name)
                assertEquals("cov-123", syncedLibraryPlaylist.coverArtId)
                assertEquals("""{"tag":"cloud"}""", syncedLibraryPlaylist.sourcePayloadJson)

                // Shuffle from detail page includes all 123 tracks
                vm.playPlaylist(
                    playlist = routeState.value.detail!!.playlist,
                    songs = routeState.value.detail!!.songs,
                    startIndex = 0,
                    shuffle = true,
                )
                advanceUntilIdle()
                assertEquals(1, playback.playSongsCalls.size)
                assertEquals(123, playback.playSongsCalls.single().songs.size)
                assertTrue(playback.playSongsCalls.single().shuffle)
            } finally {
                vmScope.cancel()
            }
        }

    @Test
    fun quickPlayShuffleFromLibraryMenuSyncs123CountAndEnqueuesAll123Tracks() = runTest(testDispatcher) {
        val librarySummaryPlaylist = Playlist(
            id = "pl-quick-123",
            serverId = pluginServerId,
            name = "Quick Shuffle Mix",
            songCount = 100,
        )
        val source = PagedFakeMusicSource(
            serverId = pluginServerId,
            onUserPlaylists = { page ->
                Result.success(
                    PluginUserPlaylistsPage(
                        subscribed = if (page == 1) persistentListOf(librarySummaryPlaylist) else persistentListOf(),
                        page = page,
                        isEnd = true,
                    ),
                )
            },
            onPlaylistDetail = { pl, _ ->
                Result.success(
                    PluginPlaylistDetail(
                        playlist = pl.copy(songCount = 100),
                        page = PluginCatalogPage(items = makeSongs(1..100), page = 1, isEnd = false),
                        songsIsEnd = false,
                        songsNextPage = 2,
                    ),
                )
            },
            onPlaylistSongs = { _, page ->
                if (page == 2) {
                    Result.success(PluginCatalogPage(items = makeSongs(101..123), page = 2, isEnd = true))
                } else {
                    Result.success(PluginCatalogPage(items = persistentListOf(), page = page, isEnd = true))
                }
            },
        )
        val vmScope = CoroutineScope(SupervisorJob() + testDispatcher)
        try {
            val playback = RecordingPlaybackController()
            val vm = createViewModel(
                source = source,
                playback = playback,
                scope = vmScope,
                pluginManager = loggedInPluginManager(pluginServerId),
            )
            advanceUntilIdle()
            vm.ensurePluginPlaylistsLoaded(force = true)
            advanceUntilIdle()
            assertEquals(100, vm.pluginLibraryState.value.subscribedPlaylists.single().songCount)

            // Shuffle directly from Library playlist context menu (without opening detail first)
            vm.playPlaylistByFetch(librarySummaryPlaylist, PlaylistQuickPlayMode.SHUFFLE)
            advanceUntilIdle()

            assertEquals(1, playback.playSongsCalls.size)
            assertEquals(123, playback.playSongsCalls.single().songs.size)
            assertTrue(playback.playSongsCalls.single().shuffle)
            assertEquals(123, vm.pluginLibraryState.value.subscribedPlaylists.single().songCount)
        } finally {
            vmScope.cancel()
        }
    }

    @Test
    fun failedSubsequentPagePreservesKnownTotalInBothDetailAndPluginLibraryState() = runTest(testDispatcher) {
        val librarySummaryPlaylist = Playlist(
            id = "pl-fail-p2",
            serverId = pluginServerId,
            name = "Flaky Mix",
            songCount = 123,
        )
        val source = PagedFakeMusicSource(
            serverId = pluginServerId,
            onUserPlaylists = { page ->
                Result.success(
                    PluginUserPlaylistsPage(
                        created = if (page == 1) persistentListOf(librarySummaryPlaylist) else persistentListOf(),
                        page = page,
                        isEnd = true,
                    ),
                )
            },
            onPlaylistDetail = { pl, _ ->
                // Detail page 1 reports 100 (partial page size) while songsIsEnd = false
                Result.success(
                    PluginPlaylistDetail(
                        playlist = pl.copy(songCount = 100),
                        page = PluginCatalogPage(items = makeSongs(1..100), page = 1, isEnd = false),
                        songsIsEnd = false,
                        songsNextPage = 2,
                    ),
                )
            },
            onPlaylistSongs = { _, _ ->
                Result.failure(IOException("network down"))
            },
        )
        val vmScope = CoroutineScope(SupervisorJob() + testDispatcher)
        try {
            val playback = RecordingPlaybackController()
            val vm = createViewModel(
                source = source,
                playback = playback,
                scope = vmScope,
                pluginManager = loggedInPluginManager(pluginServerId),
            )
            advanceUntilIdle()
            vm.ensurePluginPlaylistsLoaded(force = true)
            advanceUntilIdle()
            assertEquals(123, vm.pluginLibraryState.value.createdPlaylists.single().songCount)

            val routeState = vm.observePlaylistRouteState(pluginServerId, librarySummaryPlaylist.id)
            vmScope.launch { routeState.collect {} }
            advanceUntilIdle()

            vm.openPlaylist(librarySummaryPlaylist)
            advanceUntilIdle()
            assertEquals(100, routeState.value.detail?.songs?.size)
            assertEquals(123, routeState.value.detail?.playlist?.songCount)
            assertEquals(123, vm.pluginLibraryState.value.createdPlaylists.single().songCount)

            // Page 2 fails -> must keep 123 everywhere (never overwrite with 100)
            vm.loadMorePluginPlaylistSongs(librarySummaryPlaylist)
            advanceUntilIdle()
            assertEquals(100, routeState.value.detail?.songs?.size)
            assertEquals(123, routeState.value.detail?.playlist?.songCount)
            assertEquals(123, vm.pluginLibraryState.value.createdPlaylists.single().songCount)
        } finally {
            vmScope.cancel()
        }
    }

    // -------------------------------------------------------------------------
    // Test Harness Helpers
    // -------------------------------------------------------------------------

    private fun loggedInPluginManager(
        serverId: ServerId,
        authRevisionFlow: MutableStateFlow<Long> = MutableStateFlow(1L),
    ): PluginManager {
        val installedFlow = MutableStateFlow(
            persistentListOf(
                InstalledPlugin(
                    pluginId = serverId.value.removePrefix("plugin:"),
                    serverId = serverId,
                    name = "Demo Paged Plugin",
                    version = "1.0.0",
                    enabled = true,
                    capabilities = SourceCapabilities.PLUGIN_DEFAULT.copy(
                        supportsUserLikedSongs = true,
                        supportsUserPlaylists = true,
                    ),
                    authState = PluginAuthState(loggedIn = true),
                ),
            ),
        )
        return Proxy.newProxyInstance(
            PluginManager::class.java.classLoader,
            arrayOf(PluginManager::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "getInstalledPlugins" -> installedFlow
                "getAuthRevision" -> authRevisionFlow
                else -> throw AssertionError("Unexpected PluginManager.${method.name}")
            }
        } as PluginManager
    }

    private fun newSessionCoordinator(initialServerId: ServerId): ServerSessionCoordinator =
        ServerSessionCoordinator(
            disconnectAllConnections = {},
            stopLocalWatching = {},
            currentPlaybackServerId = { null },
            stopAndClearPlaybackQueue = {},
        ).apply {
            prepareSwitch(initialServerId)
        }

    private fun createViewModel(
        source: MusicSource,
        playback: RecordingPlaybackController,
        scope: CoroutineScope,
        activeServerFlow: MutableStateFlow<ServerConfig?> = MutableStateFlow(pluginServer),
        sessionCoordinator: ServerSessionCoordinator = newSessionCoordinator(pluginServerId),
        pluginManager: PluginManager? = null,
    ): LibraryBrowseViewModel {
        val serverRepo = object : ServerRepository {
            override val servers: Flow<ImmutableList<ServerConfig>> =
                MutableStateFlow(persistentListOf(pluginServer))
            override val activeServer: Flow<ServerConfig?> = activeServerFlow
            override suspend fun testAndSaveServer(draft: ServerDraft): Result<ServerConfig> =
                Result.failure(UnsupportedOperationException())
            override suspend fun saveLocalFolderServer(
                name: String,
                folderUri: String,
                existingId: ServerId?,
            ): Result<ServerConfig> = Result.failure(UnsupportedOperationException())
            override suspend fun setActiveServer(serverId: ServerId) = Unit
            override suspend fun deleteServer(serverId: ServerId) = Unit
            override suspend fun updateMusicFolder(serverId: ServerId, folderId: String?) = Unit
            override suspend fun getDecryptedSecret(serverId: ServerId): String? = null
        }

        val subsonicClient = Proxy.newProxyInstance(
            SubsonicApiClient::class.java.classLoader,
            arrayOf(SubsonicApiClient::class.java),
        ) { _, method, _ ->
            throw AssertionError("Unexpected SubsonicApiClient.${method.name}")
        } as SubsonicApiClient

        val libraryRepo = object : LibraryRepository {
            override fun pagedAlbums(
                serverId: ServerId,
                type: AlbumListType,
                genre: String?,
                musicFolderId: String?,
            ): Flow<PagingData<Album>> = flowOf(PagingData.empty())
            override fun pagedAlbumsByReleaseYear(
                serverId: ServerId,
                descending: Boolean,
                musicFolderId: String?,
            ): Flow<PagingData<Album>> = flowOf(PagingData.empty())
            override fun observeAlbumDetail(serverId: ServerId, albumId: String): Flow<AlbumWithSongs?> = flowOf(null)
            override suspend fun refreshAlbumDetail(serverId: ServerId, albumId: String): Result<AlbumWithSongs> =
                Result.failure(UnsupportedOperationException())
            override fun observeArtists(serverId: ServerId): Flow<ImmutableList<Artist>> = flowOf(persistentListOf())
            override suspend fun refreshArtists(serverId: ServerId, musicFolderId: String?): Result<Unit> =
                Result.success(Unit)
            override fun observeArtistDetail(serverId: ServerId, artistId: String): Flow<ArtistWithAlbums?> =
                flowOf(null)
            override suspend fun refreshArtistDetail(serverId: ServerId, artistId: String): Result<ArtistWithAlbums> =
                Result.failure(UnsupportedOperationException())
            override fun observePlaylists(serverId: ServerId): Flow<ImmutableList<Playlist>> =
                flowOf(persistentListOf())
            override suspend fun refreshPlaylists(serverId: ServerId): Result<Unit> = Result.success(Unit)
            override fun observePlaylistDetail(serverId: ServerId, playlistId: String): Flow<PlaylistWithSongs?> =
                flowOf(null)
            override suspend fun refreshPlaylistDetail(serverId: ServerId, playlistId: String): Result<PlaylistWithSongs> =
                Result.failure(UnsupportedOperationException())
            override fun observeGenres(serverId: ServerId): Flow<ImmutableList<Genre>> = flowOf(persistentListOf())
            override suspend fun refreshGenres(serverId: ServerId): Result<Unit> =
                Result.success(Unit)
            override fun observeStarred(serverId: ServerId): Flow<StarredItems> = flowOf(StarredItems())
            override suspend fun refreshStarred(serverId: ServerId, musicFolderId: String?): Result<Unit> =
                Result.success(Unit)
            override fun observeMusicFolders(serverId: ServerId): Flow<ImmutableList<MusicFolder>> =
                flowOf(persistentListOf())
            override suspend fun refreshMusicFolders(serverId: ServerId): Result<Unit> = Result.success(Unit)
            override fun search(
                serverId: ServerId,
                queryFlow: Flow<String>,
                offlineOnly: Boolean,
                musicFolderId: String?,
            ): Flow<SearchUiResult> = flowOf(SearchUiResult(query = "", source = SearchSource.OFFLINE_FTS))
            override suspend fun clearServerData(serverId: ServerId) = Unit
            override suspend fun replaceLocalFolderLibrary(
                serverId: ServerId,
                songs: List<Song>,
                albums: List<Album>,
                artists: List<Artist>,
                genres: List<Genre>,
                playlists: List<PlaylistWithSongs>,
            ) = Unit
            override suspend fun loadLocalAlbums(
                serverId: ServerId,
                listType: AlbumListType,
                limit: Int,
            ): ImmutableList<Album> = persistentListOf()
        }

        val playbackPersistence = object : PlaybackPersistenceRepository {
            override suspend fun saveQueueSnapshot(serverId: ServerId, snapshot: PlaybackQueueSnapshot) = Unit
            override suspend fun updatePlaybackPosition(serverId: ServerId, currentIndex: Int, positionMs: Long) = Unit
            override suspend fun loadQueueSnapshot(serverId: ServerId): PlaybackQueueSnapshot? = null
            override suspend fun recordPlayHistory(song: Song, playedAtEpochMs: Long, durationPlayedMs: Long) = Unit
            override fun observeRecentHistory(serverId: ServerId, limit: Int): Flow<ImmutableList<Song>> =
                flowOf(persistentListOf())
            override suspend fun setSongStarredLocal(
                serverId: ServerId,
                songId: String,
                isStarred: Boolean,
                starredAtEpochMs: Long?,
            ) = Unit
        }

        val localBridge = object : LocalFolderSessionBridge {
            override fun observeFolderStats(serverId: ServerId): Flow<List<LocalFolderStats>> =
                flowOf(emptyList())

            override suspend fun scanFolder(server: ServerConfig, force: Boolean): Result<LocalFolderScanSummary> =
                Result.success(LocalFolderScanSummary(0, 0, 0, false))

            override fun startWatching(server: ServerConfig, onLibraryUpdated: suspend (LocalFolderScanSummary) -> Unit) = Unit
            override fun stopWatching() = Unit
            override fun clearServerCache(serverId: ServerId) = Unit
            override fun releasePersistableReadPermission(folderUriOrManifest: String) = Unit
            override fun releaseSingleFolderPermission(folderUri: String) = Unit
        }

        val registry = object : SourceRegistry {
            override val sources: StateFlow<ImmutableList<MusicSource>> =
                MutableStateFlow(persistentListOf(source))

            override fun getSource(serverId: ServerId): MusicSource? =
                if (serverId == source.serverId) source else null

            override fun onActiveSourceSwitched(nextServerId: ServerId?) = Unit
        }

        return LibraryBrowseViewModel(
            serverRepository = serverRepo,
            subsonicApiClient = subsonicClient,
            libraryRepository = libraryRepo,
            playbackPersistenceRepository = playbackPersistence,
            playbackController = playback,
            localFolderLibraryManager = localBridge,
            sessionCoordinator = sessionCoordinator,
            scopeOverride = scope,
            sourceRegistry = registry,
            pluginManager = pluginManager,
            fullCatalogSyncStartupDelayMs = 0L,
        )
    }

    private class PagedFakeMusicSource(
        override val serverId: ServerId,
        private val onUserPlaylists: suspend (Int) -> Result<PluginUserPlaylistsPage> = { page ->
            Result.success(PluginUserPlaylistsPage(page = page, isEnd = true))
        },
        private val onPlaylistDetail: suspend (Playlist, Int) -> Result<PluginPlaylistDetail> = { pl, page ->
            Result.success(PluginPlaylistDetail(playlist = pl, page = PluginCatalogPage(page = page, isEnd = true)))
        },
        private val onPlaylistSongs: suspend (Playlist, Int) -> Result<PluginCatalogPage<Song>> = { _, page ->
            Result.success(PluginCatalogPage(page = page, isEnd = true))
        },
        private val onAlbumDetail: suspend (Album, Int) -> Result<PluginAlbumDetail> = { al, page ->
            Result.success(PluginAlbumDetail(album = al, page = PluginCatalogPage(page = page, isEnd = true)))
        },
        private val onAlbumSongs: suspend (Album, Int) -> Result<PluginCatalogPage<Song>> = { _, page ->
            Result.success(PluginCatalogPage(page = page, isEnd = true))
        },
        private val onLikedSongs: suspend (Int) -> Result<PluginCatalogPage<Song>> = { page ->
            Result.success(PluginCatalogPage(page = page, isEnd = true))
        },
    ) : MusicSource {
        override val displayName: String = "Demo Paged Plugin"
        override val capabilities: SourceCapabilities = SourceCapabilities.PLUGIN_DEFAULT.copy(
            supportsUserLikedSongs = true,
            supportsUserPlaylists = true,
        )

        override suspend fun getUserPlaylists(page: Int): Result<PluginUserPlaylistsPage> =
            onUserPlaylists(page)

        override suspend fun getPlaylistDetail(playlist: Playlist, page: Int): Result<PluginPlaylistDetail> =
            onPlaylistDetail(playlist, page)

        override suspend fun getPlaylistSongs(playlist: Playlist, page: Int): Result<PluginCatalogPage<Song>> =
            onPlaylistSongs(playlist, page)

        override suspend fun getAlbumDetail(album: Album, page: Int): Result<PluginAlbumDetail> =
            onAlbumDetail(album, page)

        override suspend fun getAlbumSongs(album: Album, page: Int): Result<PluginCatalogPage<Song>> =
            onAlbumSongs(album, page)

        override suspend fun getUserLikedSongs(page: Int): Result<PluginCatalogPage<Song>> =
            onLikedSongs(page)

        override suspend fun resolveStream(
            song: Song,
            qualityTier: AudioQualityTier,
            forceRefresh: Boolean,
        ): ResolvedStreamMedia? = null
    }

    private data class PlaySongsCall(
        val songs: List<Song>,
        val startIndex: Int,
        val sourceContext: QueueSourceContext?,
        val shuffle: Boolean,
    )

    private data class PlayAlbumCall(
        val album: Album,
        val songs: List<Song>,
        val startIndex: Int,
        val shuffle: Boolean,
    )

    private class RecordingPlaybackController : PlaybackController {
        val playSongsCalls = CopyOnWriteArrayList<PlaySongsCall>()
        val playAlbumCalls = CopyOnWriteArrayList<PlayAlbumCall>()
        val playNextCalls = CopyOnWriteArrayList<List<Song>>()
        val playLaterCalls = CopyOnWriteArrayList<List<Song>>()

        override val playbackState: StateFlow<PlaybackUiState> = MutableStateFlow(PlaybackUiState())
        override val sleepTimerState: StateFlow<SleepTimerState> = MutableStateFlow(SleepTimerState())
        override val eqState: StateFlow<EqualizerState> = MutableStateFlow(EqualizerState())

        override fun connect() = Unit
        override fun disconnect() = Unit
        override fun playSongs(songs: List<Song>, startIndex: Int, sourceContext: QueueSourceContext?, shuffle: Boolean) {
            playSongsCalls += PlaySongsCall(songs, startIndex, sourceContext, shuffle)
        }
        override fun playAlbum(album: Album, songs: List<Song>, startIndex: Int, shuffle: Boolean) {
            playAlbumCalls += PlayAlbumCall(album, songs, startIndex, shuffle)
        }
        override fun playNext(song: Song) { playNextCalls += listOf(song) }
        override fun playNext(songs: List<Song>) { playNextCalls += songs }
        override fun playLater(song: Song) { playLaterCalls += listOf(song) }
        override fun playLater(songs: List<Song>) { playLaterCalls += songs }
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
        override fun setOfflineMode(enabled: Boolean) = Unit
        override fun observeDownloads(serverId: ServerId): Flow<ImmutableList<OfflineDownloadRecord>> =
            flowOf(persistentListOf())
        override fun observeDownloadedSongIds(serverId: ServerId): Flow<Set<String>> = flowOf(emptySet())
        override fun downloadSong(song: Song, quality: OfflineDownloadQuality?) = Unit
        override fun downloadAlbum(album: Album, songs: List<Song>, quality: OfflineDownloadQuality?) = Unit
        override fun downloadPlaylist(playlist: Playlist, songs: List<Song>, quality: OfflineDownloadQuality?) = Unit
        override fun pauseDownload(serverId: ServerId, songId: String) = Unit
        override fun resumeDownload(serverId: ServerId, songId: String) = Unit
        override fun retryDownload(serverId: ServerId, songId: String) = Unit
        override fun deleteDownload(serverId: ServerId, songId: String) = Unit
        override fun deleteAllDownloads(serverId: ServerId) = Unit
        override fun getOfflineDownloadsUsedBytes(): Long = 0L
        override fun triggerOfflineSync() = Unit
        override fun getStreamCacheUsedBytes(): Long = 0L
        override fun clearStreamCache() = Unit
        override fun updateStreamCacheQuotaMb(limitMb: Int) = Unit
        override fun setEqEnabled(enabled: Boolean) = Unit
        override fun selectEqPreset(preset: EqPreset) = Unit
        override fun setEqBandLevel(bandIndex: Int, levelMb: Int) = Unit
        override fun createSystemEqualizerIntent(): Intent = Intent()
        override fun setStatusBarLyricsEnabled(enabled: Boolean) = Unit
        override fun updateLiveLyricLine(text: String?) = Unit
    }
}
