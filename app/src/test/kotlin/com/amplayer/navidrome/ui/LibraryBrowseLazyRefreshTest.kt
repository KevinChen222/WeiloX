package com.amplayer.navidrome.ui

import android.content.Intent
import androidx.paging.PagingData
import com.amplayer.navidrome.core.database.DatabaseOtherCacheBytes
import com.amplayer.navidrome.core.database.LibraryDirectorySection
import com.amplayer.navidrome.core.database.LibraryRepository
import com.amplayer.navidrome.core.database.OfflineDownloadRecord
import com.amplayer.navidrome.core.database.OtherCacheRepository
import com.amplayer.navidrome.core.database.PlaybackPersistenceRepository
import com.amplayer.navidrome.core.database.SearchSource
import com.amplayer.navidrome.core.database.SearchUiResult
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.AuthMode
import com.amplayer.navidrome.core.model.CacheCompleteness
import com.amplayer.navidrome.core.model.CacheResourceKind
import com.amplayer.navidrome.core.model.Genre
import com.amplayer.navidrome.core.model.MusicFolder
import com.amplayer.navidrome.core.model.OpenSubsonicCapabilities
import com.amplayer.navidrome.core.model.OtherCacheQuotaAllocation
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
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/**
 * Pure JVM tests verifying persistent lazy-TTL refresh behavior and clear-generation invalidation
 * in [LibraryBrowseViewModel] across Album/Artist/Playlist details and Listen Now home sections.
 */
class LibraryBrowseLazyRefreshTest {

    private val srv = ServerConfig(
        id = ServerId("srv-lazy"),
        name = "Lazy Server",
        primaryUrl = "https://lazy.example.com",
        username = "listener",
        authMode = AuthMode.SUBSONIC_TOKEN_SALT,
        isActive = true,
    )

    private fun album(id: String, songCount: Int = 2) = Album(
        id = id,
        serverId = srv.id,
        title = "Album $id",
        displayArtist = "Artist",
        songCount = songCount,
    )

    private fun artist(id: String, albumCount: Int = 1) = Artist(
        id = id,
        serverId = srv.id,
        name = "Artist $id",
        albumCount = albumCount,
    )

    private fun playlist(id: String, songCount: Int = 1) = Playlist(
        id = id,
        serverId = srv.id,
        name = "Playlist $id",
        songCount = songCount,
    )

    private fun song(id: String, albumId: String) = Song(
        id = id,
        serverId = srv.id,
        title = "Song $id",
        displayArtist = "Artist",
        albumId = albumId,
        albumTitle = "Album $albumId",
    )

    @Test
    fun `fresh complete album, artist, and playlist details serve Room cache with zero network calls and refetch after clear`() = runBlocking {
        val vmScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val alb = album("alb-1", songCount = 2)
            val cachedAlbum = AlbumWithSongs(alb, persistentListOf(song("s1", "alb-1"), song("s2", "alb-1")))
            val freshAlbum = AlbumWithSongs(
                alb.copy(title = "Album alb-1 Reloaded"),
                persistentListOf(song("s1", "alb-1"), song("s2", "alb-1")),
            )

            val art = artist("art-1", albumCount = 1)
            val cachedArtist = ArtistWithAlbums(art, persistentListOf(alb))
            val freshArtist = ArtistWithAlbums(art.copy(name = "Artist Reloaded"), persistentListOf(alb))

            val pl = playlist("pl-1", songCount = 1)
            val cachedPlaylist = PlaylistWithSongs(pl, persistentListOf(song("s1", "alb-1")))
            val freshPlaylist = PlaylistWithSongs(pl.copy(name = "Playlist Reloaded"), persistentListOf(song("s1", "alb-1")))

            val otherCache = FakeOtherCacheRepository()
            val repo = FakeLazyLibraryRepository(
                albumDetail = cachedAlbum,
                artistDetail = cachedArtist,
                playlistDetail = cachedPlaylist,
                albumFresh = true,
                artistFresh = true,
                playlistFresh = true,
                nextAlbumRefresh = { freshAlbum },
                nextArtistRefresh = { freshArtist },
                nextPlaylistRefresh = { freshPlaylist },
            )
            val (browseVm, coordinator) = createViewModel(vmScope, repo, otherCache)
            awaitSessionActivated(coordinator, browseVm)

            // Cold open (empty in-memory RouteDetailStateCache, warm fresh Room cache): 0 refreshes!
            val albState = browseVm.observeAlbumRouteState(srv.id, alb.id)
            val artState = browseVm.observeArtistRouteState(srv.id, art.id)
            val plState = browseVm.observePlaylistRouteState(srv.id, pl.id)
            val collectors = listOf(
                vmScope.launch(start = CoroutineStart.UNDISPATCHED) { albState.collect {} },
                vmScope.launch(start = CoroutineStart.UNDISPATCHED) { artState.collect {} },
                vmScope.launch(start = CoroutineStart.UNDISPATCHED) { plState.collect {} },
            )
            try {
                browseVm.openAlbum(alb)
                browseVm.openArtist(art)
                browseVm.openPlaylist(pl)
                withTimeout(3_000L) {
                    browseVm.awaitPendingDetailRefreshes()
                    albState.first { it.detail == cachedAlbum }
                    artState.first { it.detail == cachedArtist }
                    plState.first { it.detail == cachedPlaylist }
                }

                assertEquals(0, repo.albumRefreshCalls.get())
                assertEquals(0, repo.artistRefreshCalls.get())
                assertEquals(0, repo.playlistRefreshCalls.get())
                assertEquals(cachedAlbum, albState.value.detail)
                assertEquals(cachedArtist, artState.value.detail)
                assertEquals(cachedPlaylist, plState.value.detail)

                // Clearing "Other Cache" wipes in-memory detail caches and marks ledger stale
                repo.albumDetail = null
                repo.artistDetail = null
                repo.playlistDetail = null
                repo.albumFresh = false
                repo.artistFresh = false
                repo.playlistFresh = false
                otherCache.clearRemoteOtherCache(null)

                withTimeout(3_000L) {
                    albState.first { it.detail == null }
                    artState.first { it.detail == null }
                    plState.first { it.detail == null }
                }

                // Reopening after clear triggers fresh fetches from server
                browseVm.openAlbum(alb)
                browseVm.openArtist(art)
                browseVm.openPlaylist(pl)
                withTimeout(3_000L) {
                    browseVm.awaitPendingDetailRefreshes()
                    albState.first { it.detail?.album?.title == "Album alb-1 Reloaded" }
                    artState.first { it.detail?.artist?.name == "Artist Reloaded" }
                    plState.first { it.detail?.playlist?.name == "Playlist Reloaded" }
                }

                assertEquals(1, repo.albumRefreshCalls.get())
                assertEquals(1, repo.artistRefreshCalls.get())
                assertEquals(1, repo.playlistRefreshCalls.get())
                assertEquals("Album alb-1 Reloaded", albState.value.detail?.album?.title)
                assertEquals("Artist Reloaded", artState.value.detail?.artist?.name)
                assertEquals("Playlist Reloaded", plState.value.detail?.playlist?.name)
            } finally {
                collectors.forEach { it.cancel() }
            }
        } finally {
            vmScope.cancel()
        }
    }

    @Test
    fun `partial cached album always refreshes even if ledger claims fresh, and stale album serves SWR before update`() = runBlocking {
        val vmScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val alb = album("alb-swr", songCount = 3)
            val partialCache = AlbumWithSongs(alb, persistentListOf(song("s1", "alb-swr")))
            val completeStaleCache = AlbumWithSongs(
                alb,
                persistentListOf(song("s1", "alb-swr"), song("s2", "alb-swr"), song("s3", "alb-swr")),
            )
            val refreshedComplete = AlbumWithSongs(
                alb.copy(title = "Fresh Title"),
                persistentListOf(song("s1", "alb-swr"), song("s2", "alb-swr"), song("s3", "alb-swr")),
            )

            val otherCache = FakeOtherCacheRepository()
            val swrStarted = CompletableDeferred<Unit>()
            val releaseSwr = CompletableDeferred<Unit>()
            var holdRefresh = false
            val repo = FakeLazyLibraryRepository(
                albumDetail = partialCache,
                albumFresh = true,
                nextAlbumRefresh = {
                    if (holdRefresh) {
                        swrStarted.complete(Unit)
                        releaseSwr.await()
                    }
                    refreshedComplete
                },
            )
            val (browseVm, coordinator) = createViewModel(vmScope, repo, otherCache)
            awaitSessionActivated(coordinator, browseVm)

            val albState = browseVm.observeAlbumRouteState(srv.id, alb.id)
            val collector = vmScope.launch(start = CoroutineStart.UNDISPATCHED) { albState.collect {} }
            try {
                // 1. Partial cache (1 of 3 tracks) MUST fetch even if albumFresh == true
                browseVm.openAlbum(alb)
                withTimeout(3_000L) {
                    browseVm.awaitPendingDetailRefreshes()
                    albState.first { it.detail?.songs?.size == 3 }
                }
                assertEquals(1, repo.albumRefreshCalls.get())
                assertEquals(3, albState.value.detail?.songs?.size)

                // 2. Simulate TTL expiration on a complete cached album -> SWR keeps displaying old cache while refreshing
                otherCache.clearRemoteOtherCache(null)
                withTimeout(3_000L) { albState.first { it.detail == null } }

                repo.albumDetail = completeStaleCache
                repo.albumFresh = false
                holdRefresh = true

                browseVm.openAlbum(alb)
                withTimeout(3_000L) {
                    swrStarted.await()
                    albState.first { it.detail == completeStaleCache }
                }

                // Old complete data is visible immediately (zero blank screen, zero blocking spinner)
                assertEquals(completeStaleCache, albState.value.detail)
                assertFalse("SWR background refresh must not show blocking spinner", albState.value.isLoading)

                releaseSwr.complete(Unit)
                withTimeout(3_000L) {
                    browseVm.awaitPendingDetailRefreshes()
                    albState.first { it.detail?.album?.title == "Fresh Title" }
                }
                assertEquals(2, repo.albumRefreshCalls.get())
                assertEquals("Fresh Title", albState.value.detail?.album?.title)
            } finally {
                collector.cancel()
            }
        } finally {
            vmScope.cancel()
        }
    }

    @Test
    fun `home uses cached sections lazily on cold start, forces refresh on pull-to-refresh, and clears on cache clear`() = runBlocking {
        val vmScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val cachedNewest = persistentListOf(album("cached-newest"))
            val cachedRecent = persistentListOf(album("cached-recent"))
            val cachedFrequent = persistentListOf(album("cached-frequent"))
            val cachedStarred = persistentListOf(album("cached-starred"))
            val cachedRandom = persistentListOf(album("cached-random"))

            val freshNewest = persistentListOf(album("fresh-newest"))
            val otherCache = FakeOtherCacheRepository()
            val repo = FakeLazyLibraryRepository(
                cachedHomeByType = mutableMapOf(
                    AlbumListType.NEWEST to cachedNewest,
                    AlbumListType.RECENT to cachedRecent,
                    AlbumListType.FREQUENT to cachedFrequent,
                    AlbumListType.STARRED to cachedStarred,
                    AlbumListType.RANDOM to cachedRandom,
                ),
                homeSectionsFresh = true,
                refreshedNewest = freshNewest,
            )
            val apiClient = CountingApiClient()
            val (browseVm, coordinator) = createViewModel(vmScope, repo, otherCache, apiClient = apiClient)

            // Cold start renders Room cache and invokes loadHomeAlbumsIfStale with force = false -> 0 server fetches
            withTimeout(3_000L) {
                while (!coordinator.isActiveServer(srv.id)) delay(10L)
                browseVm.listenNowSections.first { it.newestAlbums == cachedNewest && it.randomAlbums == cachedRandom }
                browseVm.awaitActiveHomeRefresh()
            }
            assertEquals(0, apiClient.getAlbumList2Calls.get())
            assertEquals(0, repo.homeNetworkRefreshCalls.get())
            assertTrue(repo.recordedHomeStaleCalls.all { !it.second })
            assertEquals(
                setOf(
                    LibraryDirectorySection.MUSIC_FOLDERS,
                    LibraryDirectorySection.GENRES,
                    LibraryDirectorySection.PLAYLISTS,
                    LibraryDirectorySection.ARTISTS,
                ),
                repo.staleDirectoryCalls.toSet(),
            )
            assertEquals(0, repo.forcedDirectoryCalls.size)

            // Manual pull-to-refresh passes force = true to home sections and directory refreshes
            browseVm.refreshActiveLibrary()
            withTimeout(3_000L) {
                browseVm.listenNowSections.first { it.newestAlbums == freshNewest }
                browseVm.awaitActiveHomeRefresh()
            }
            assertTrue(repo.recordedHomeStaleCalls.any { it.first == AlbumListType.NEWEST && it.second })
            assertTrue(repo.homeNetworkRefreshCalls.get() >= 5)
            assertTrue(repo.forcedDirectoryCalls.containsAll(listOf("folders", "genres", "playlists", "artists")))

            // Clearing "Other Cache" wipes in-memory Listen Now state; ensureListenNowLoaded reloads lazily
            repo.cachedHomeByType.clear()
            repo.homeSectionsFresh = false
            otherCache.clearRemoteOtherCache(null)
            withTimeout(3_000L) {
                browseVm.listenNowSections.first { it.newestAlbums.isEmpty() && it.heroAlbums.isEmpty() }
            }
            assertNull(browseVm.listenNowSections.value.newestAlbums.firstOrNull())

            val beforeReload = repo.homeNetworkRefreshCalls.get()
            browseVm.ensureListenNowLoaded()
            withTimeout(3_000L) {
                browseVm.listenNowSections.first { it.newestAlbums == freshNewest }
                browseVm.awaitActiveHomeRefresh()
            }
            assertTrue(repo.homeNetworkRefreshCalls.get() > beforeReload)
        } finally {
            vmScope.cancel()
        }
    }

    @Test
    fun `empty cached album always fetches with isLoading true, surfaces errorMessage on failure, and recovers on refreshAlbumRoute retry`() = runBlocking {
        val vmScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val alb = album("alb-empty", songCount = 0)
            // Room already has AlbumEntity header row with 0 tracks (common from Library/Home browse!)
            val emptyShell = AlbumWithSongs(alb, persistentListOf())
            val loadedTracks = AlbumWithSongs(
                alb.copy(songCount = 2),
                persistentListOf(song("t1", "alb-empty"), song("t2", "alb-empty")),
            )

            val firstFetchStarted = CompletableDeferred<Unit>()
            val releaseFirstFetch = CompletableDeferred<Unit>()
            var failNext = true
            val repo = FakeLazyLibraryRepository(
                albumDetail = emptyShell,
                albumFresh = true, // Even if ledger claims fresh, 0-song remote album MUST fetch!
                nextAlbumRefreshResult = {
                    if (failNext) {
                        firstFetchStarted.complete(Unit)
                        releaseFirstFetch.await()
                        Result.failure(IOException("timeout"))
                    } else {
                        Result.success(loadedTracks)
                    }
                },
            )
            val otherCache = FakeOtherCacheRepository()
            val (browseVm, coordinator) = createViewModel(vmScope, repo, otherCache)
            awaitSessionActivated(coordinator, browseVm)

            val albState = browseVm.observeAlbumRouteState(srv.id, alb.id)
            val collector = vmScope.launch(start = CoroutineStart.UNDISPATCHED) { albState.collect {} }
            try {
                // 1. Opening 0-song album MUST fetch and show isLoading == true while in flight!
                browseVm.openAlbum(alb)
                withTimeout(3_000L) {
                    firstFetchStarted.await()
                    albState.first { it.isLoading }
                }
                assertTrue("0-song cached album must set isLoading=true while fetching", albState.value.isLoading)
                assertNull(albState.value.errorMessage)

                // 2. Failure surfaces human-readable errorMessage instead of silently swallowing!
                releaseFirstFetch.complete(Unit)
                withTimeout(3_000L) {
                    browseVm.awaitPendingDetailRefreshes()
                    albState.first { !it.isLoading && it.errorMessage != null }
                }
                assertEquals(1, repo.albumRefreshCalls.get())
                assertNotNull(albState.value.errorMessage)
                assertTrue(albState.value.detail?.songs.isNullOrEmpty())

                // 3. Explicit retry via refreshAlbumRoute clears error, re-fetches, and populates tracks!
                failNext = false
                browseVm.refreshAlbumRoute(srv.id, alb.id)
                withTimeout(3_000L) {
                    browseVm.awaitPendingDetailRefreshes()
                    albState.first { !it.isLoading && it.detail?.songs?.size == 2 && it.errorMessage == null }
                }
                assertEquals(2, repo.albumRefreshCalls.get())
                assertNull(albState.value.errorMessage)
                assertEquals(2, albState.value.detail?.songs?.size)
            } finally {
                collector.cancel()
            }
        } finally {
            vmScope.cancel()
        }
    }

    @Test
    fun `offline mode with 0 cached album songs surfaces offline error without hitting network`() = runBlocking {
        val vmScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val alb = album("alb-offline", songCount = 5)
            val repo = FakeLazyLibraryRepository(
                albumDetail = AlbumWithSongs(alb, persistentListOf()),
                albumFresh = false,
            )
            val otherCache = FakeOtherCacheRepository()
            val (browseVm, coordinator) = createViewModel(vmScope, repo, otherCache, offlineMode = true)
            awaitSessionActivated(coordinator, browseVm)

            val albState = browseVm.observeAlbumRouteState(srv.id, alb.id)
            val collector = vmScope.launch(start = CoroutineStart.UNDISPATCHED) { albState.collect {} }
            try {
                browseVm.openAlbum(alb)
                withTimeout(3_000L) {
                    browseVm.awaitPendingDetailRefreshes()
                    albState.first { !it.isLoading && it.errorMessage != null }
                }
                assertEquals(0, repo.albumRefreshCalls.get())
                assertFalse(albState.value.isLoading)
                assertEquals(
                    com.amplayer.navidrome.R.string.bm_detail_offline_cannot_load.toString(),
                    albState.value.errorMessage,
                )
            } finally {
                collector.cancel()
            }
        } finally {
            vmScope.cancel()
        }
    }

    private suspend fun awaitSessionActivated(
        coordinator: ServerSessionCoordinator,
        browseVm: LibraryBrowseViewModel,
    ) {
        withTimeout(3_000L) {
            while (!coordinator.isActiveServer(srv.id)) {
                delay(10L)
            }
            browseVm.awaitActiveHomeRefresh()
        }
    }

    private fun createViewModel(
        vmScope: CoroutineScope,
        libraryRepo: LibraryRepository,
        otherCache: OtherCacheRepository,
        apiClient: SubsonicApiClient = CountingApiClient(),
        offlineMode: Boolean = false,
    ): Pair<LibraryBrowseViewModel, ServerSessionCoordinator> {
        val serverRepo = StaticServerRepository(srv)
        val localBridge = NoOpLocalBridge()
        val playback = NoOpPlaybackController(offlineMode = offlineMode)
        val coordinator = ServerSessionCoordinator(
            disconnectAllConnections = serverRepo::disconnectAllConnections,
            stopLocalWatching = localBridge::stopWatching,
            currentPlaybackServerId = { null },
            stopAndClearPlaybackQueue = playback::stopAndClearQueue,
        )
        val viewModel = LibraryBrowseViewModel(
            serverRepository = serverRepo,
            subsonicApiClient = apiClient,
            libraryRepository = libraryRepo,
            playbackPersistenceRepository = NoOpPlaybackPersistence(),
            playbackController = playback,
            localFolderLibraryManager = localBridge,
            sessionCoordinator = coordinator,
            scopeOverride = vmScope,
            otherCacheRepository = otherCache,
        )
        return viewModel to coordinator
    }

    private class FakeOtherCacheRepository : OtherCacheRepository {
        private val _clearGeneration = MutableStateFlow(0L)
        override val clearGeneration: StateFlow<Long> = _clearGeneration.asStateFlow()
        override fun currentGeneration(): Long = _clearGeneration.value
        override suspend fun isFresh(serverId: ServerId, kind: CacheResourceKind, resourceId: String, folderScope: String, variant: String) = false
        override suspend fun markValidated(serverId: ServerId, kind: CacheResourceKind, resourceId: String, folderScope: String, variant: String, completeness: CacheCompleteness, etag: String?, approxBytes: Long, expectedGeneration: Long?) = Unit
        override suspend fun markAttemptFailed(serverId: ServerId, kind: CacheResourceKind, resourceId: String, folderScope: String, variant: String, retryAfterMs: Long) = Unit
        override suspend fun touchAccessed(serverId: ServerId, kind: CacheResourceKind, resourceId: String, folderScope: String, variant: String) = Unit
        override suspend fun invalidate(serverId: ServerId, kind: CacheResourceKind?, resourceId: String?) = Unit
        override suspend fun estimateDatabaseOtherCacheBytes(serverId: ServerId?) = DatabaseOtherCacheBytes()
        override suspend fun clearRemoteOtherCache(serverId: ServerId?): Long {
            _clearGeneration.value += 1L
            return 0L
        }
        override suspend fun evictToQuota(allocation: OtherCacheQuotaAllocation): Long = 0L
    }

    private class FakeLazyLibraryRepository(
        albumDetail: AlbumWithSongs? = null,
        artistDetail: ArtistWithAlbums? = null,
        playlistDetail: PlaylistWithSongs? = null,
        @Volatile var albumFresh: Boolean = false,
        @Volatile var artistFresh: Boolean = false,
        @Volatile var playlistFresh: Boolean = false,
        val cachedHomeByType: MutableMap<AlbumListType, ImmutableList<Album>> = mutableMapOf(),
        @Volatile var homeSectionsFresh: Boolean = true,
        private val refreshedNewest: ImmutableList<Album> = persistentListOf(),
        private val nextAlbumRefresh: suspend () -> AlbumWithSongs = { error("unexpected album refresh") },
        private val nextAlbumRefreshResult: (suspend () -> Result<AlbumWithSongs>)? = null,
        private val nextArtistRefresh: suspend () -> ArtistWithAlbums = { error("unexpected artist refresh") },
        private val nextPlaylistRefresh: suspend () -> PlaylistWithSongs = { error("unexpected playlist refresh") },
    ) : LibraryRepository {
        private val albumDetailFlow = MutableStateFlow(albumDetail)
        private val artistDetailFlow = MutableStateFlow(artistDetail)
        private val playlistDetailFlow = MutableStateFlow(playlistDetail)

        var albumDetail: AlbumWithSongs?
            get() = albumDetailFlow.value
            set(value) {
                albumDetailFlow.value = value
            }

        var artistDetail: ArtistWithAlbums?
            get() = artistDetailFlow.value
            set(value) {
                artistDetailFlow.value = value
            }

        var playlistDetail: PlaylistWithSongs?
            get() = playlistDetailFlow.value
            set(value) {
                playlistDetailFlow.value = value
            }

        val albumRefreshCalls = AtomicInteger(0)
        val artistRefreshCalls = AtomicInteger(0)
        val playlistRefreshCalls = AtomicInteger(0)
        val homeNetworkRefreshCalls = AtomicInteger(0)
        val recordedHomeStaleCalls = CopyOnWriteArrayList<Pair<AlbumListType, Boolean>>()
        val staleDirectoryCalls = CopyOnWriteArrayList<LibraryDirectorySection>()
        val forcedDirectoryCalls = CopyOnWriteArrayList<String>()

        override fun observeAlbumDetail(serverId: ServerId, albumId: String): Flow<AlbumWithSongs?> = albumDetailFlow
        override suspend fun isAlbumDetailFresh(serverId: ServerId, albumId: String): Boolean = albumFresh
        override suspend fun refreshAlbumDetail(serverId: ServerId, albumId: String): Result<AlbumWithSongs> {
            albumRefreshCalls.incrementAndGet()
            val result = nextAlbumRefreshResult?.invoke() ?: Result.success(nextAlbumRefresh())
            result.onSuccess { fresh ->
                albumDetailFlow.value = fresh
                albumFresh = true
            }
            return result
        }

        override fun observeArtistDetail(serverId: ServerId, artistId: String): Flow<ArtistWithAlbums?> = artistDetailFlow
        override suspend fun isArtistDetailFresh(serverId: ServerId, artistId: String): Boolean = artistFresh
        override suspend fun refreshArtistDetail(serverId: ServerId, artistId: String): Result<ArtistWithAlbums> {
            artistRefreshCalls.incrementAndGet()
            val fresh = nextArtistRefresh()
            artistDetailFlow.value = fresh
            artistFresh = true
            return Result.success(fresh)
        }

        override fun observePlaylistDetail(serverId: ServerId, playlistId: String): Flow<PlaylistWithSongs?> = playlistDetailFlow
        override suspend fun isPlaylistDetailFresh(serverId: ServerId, playlistId: String): Boolean = playlistFresh
        override suspend fun refreshPlaylistDetail(serverId: ServerId, playlistId: String): Result<PlaylistWithSongs> {
            playlistRefreshCalls.incrementAndGet()
            val fresh = nextPlaylistRefresh()
            playlistDetailFlow.value = fresh
            playlistFresh = true
            return Result.success(fresh)
        }

        override suspend fun loadCachedHomeAlbums(
            serverId: ServerId,
            type: AlbumListType,
            musicFolderId: String?,
            limit: Int,
        ): ImmutableList<Album> = cachedHomeByType[type] ?: persistentListOf()

        override suspend fun loadHomeAlbumsIfStale(
            serverId: ServerId,
            type: AlbumListType,
            musicFolderId: String?,
            limit: Int,
            force: Boolean,
        ): Result<ImmutableList<Album>> {
            recordedHomeStaleCalls += type to force
            val cached = cachedHomeByType[type].orEmpty().toImmutableList()
            if (!force && homeSectionsFresh && cached.isNotEmpty()) {
                return Result.success(cached)
            }
            homeNetworkRefreshCalls.incrementAndGet()
            val refreshed = if (type == AlbumListType.NEWEST && refreshedNewest.isNotEmpty()) {
                refreshedNewest
            } else {
                cached
            }
            cachedHomeByType[type] = refreshed
            return Result.success(refreshed)
        }

        override suspend fun refreshDirectoryIfStale(
            serverId: ServerId,
            section: LibraryDirectorySection,
            musicFolderId: String?,
        ): Result<Unit> {
            staleDirectoryCalls += section
            return Result.success(Unit)
        }

        override suspend fun refreshMusicFolders(serverId: ServerId): Result<Unit> {
            forcedDirectoryCalls += "folders"
            return Result.success(Unit)
        }

        override suspend fun refreshGenres(serverId: ServerId): Result<Unit> {
            forcedDirectoryCalls += "genres"
            return Result.success(Unit)
        }

        override suspend fun refreshPlaylists(serverId: ServerId): Result<Unit> {
            forcedDirectoryCalls += "playlists"
            return Result.success(Unit)
        }

        override suspend fun refreshArtists(serverId: ServerId, musicFolderId: String?): Result<Unit> {
            forcedDirectoryCalls += "artists"
            return Result.success(Unit)
        }

        override fun pagedAlbums(serverId: ServerId, type: AlbumListType, genre: String?, musicFolderId: String?): Flow<PagingData<Album>> =
            flowOf(PagingData.empty())
        override fun pagedAlbumsByReleaseYear(serverId: ServerId, descending: Boolean, musicFolderId: String?): Flow<PagingData<Album>> =
            flowOf(PagingData.empty())
        override fun observeArtists(serverId: ServerId): Flow<ImmutableList<Artist>> = flowOf(persistentListOf())
        override fun observePlaylists(serverId: ServerId): Flow<ImmutableList<Playlist>> = flowOf(persistentListOf())
        override fun observeGenres(serverId: ServerId): Flow<ImmutableList<Genre>> = flowOf(persistentListOf())
        override fun observeStarred(serverId: ServerId): Flow<StarredItems> = flowOf(StarredItems())
        override suspend fun refreshStarred(serverId: ServerId, musicFolderId: String?): Result<Unit> = Result.success(Unit)
        override fun observeMusicFolders(serverId: ServerId): Flow<ImmutableList<MusicFolder>> = flowOf(persistentListOf())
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

    private class CountingApiClient : SubsonicApiClient {
        val getAlbumList2Calls = AtomicInteger(0)
        override suspend fun getAlbumList2(
            serverId: ServerId,
            type: AlbumListType,
            size: Int,
            offset: Int,
            genre: String?,
            musicFolderId: String?,
            fromYear: Int?,
            toYear: Int?,
        ): ImmutableList<Album> {
            getAlbumList2Calls.incrementAndGet()
            return persistentListOf()
        }
        override suspend fun getOpenSubsonicExtensions(baseUrl: String, fallbackUrl: String?, allowInsecureHttp: Boolean, pinnedCertSha256: String?) = OpenSubsonicCapabilities()
        override suspend fun ping(server: ServerConfig, secret: String) = PingResult(true, "1.16.1")
        override suspend fun ping(serverId: ServerId) = PingResult(true, "1.16.1")
        override suspend fun getAlbum(serverId: ServerId, albumId: String): AlbumWithSongs = error("unused")
        override suspend fun getArtists(serverId: ServerId, musicFolderId: String?): ImmutableList<Artist> = persistentListOf()
        override suspend fun getArtist(serverId: ServerId, artistId: String): ArtistWithAlbums = error("unused")
        override suspend fun getPlaylists(serverId: ServerId, username: String?): ImmutableList<Playlist> = persistentListOf()
        override suspend fun getPlaylist(serverId: ServerId, playlistId: String): PlaylistWithSongs = error("unused")
        override suspend fun getGenres(serverId: ServerId): ImmutableList<Genre> = persistentListOf()
        override suspend fun getStarred2(serverId: ServerId, musicFolderId: String?) = StarredItems()
        override suspend fun getMusicFolders(serverId: ServerId): ImmutableList<MusicFolder> = persistentListOf()
        override suspend fun getIndexes(serverId: ServerId, musicFolderId: String?, ifModifiedSince: Long?) = IndexesResult(0L)
        override suspend fun search3(serverId: ServerId, query: String, artistCount: Int, artistOffset: Int, albumCount: Int, albumOffset: Int, songCount: Int, songOffset: Int, musicFolderId: String?) = SearchResults()
        override suspend fun getSimilarSongs2(serverId: ServerId, songId: String, count: Int): ImmutableList<Song> = persistentListOf()
        override suspend fun getRandomSongs(serverId: ServerId, size: Int, genre: String?, musicFolderId: String?): ImmutableList<Song> = persistentListOf()
        override suspend fun star(serverId: ServerId, songId: String?, albumId: String?, artistId: String?) = Unit
        override suspend fun unstar(serverId: ServerId, songId: String?, albumId: String?, artistId: String?) = Unit
    }

    private class StaticServerRepository(server: ServerConfig) : ServerRepository {
        override val servers: Flow<ImmutableList<ServerConfig>> = MutableStateFlow(persistentListOf(server))
        override val activeServer: Flow<ServerConfig?> = MutableStateFlow(server)
        override suspend fun testAndSaveServer(draft: ServerDraft): Result<ServerConfig> = Result.failure(UnsupportedOperationException())
        override suspend fun saveLocalFolderServer(name: String, folderUri: String, existingId: ServerId?): Result<ServerConfig> = Result.failure(UnsupportedOperationException())
        override suspend fun setActiveServer(serverId: ServerId) = Unit
        override suspend fun deleteServer(serverId: ServerId) = Unit
        override suspend fun updateMusicFolder(serverId: ServerId, folderId: String?) = Unit
        override suspend fun getDecryptedSecret(serverId: ServerId): String? = null
    }

    private class NoOpPlaybackPersistence : PlaybackPersistenceRepository {
        override suspend fun saveQueueSnapshot(serverId: ServerId, snapshot: PlaybackQueueSnapshot) = Unit
        override suspend fun updatePlaybackPosition(serverId: ServerId, currentIndex: Int, positionMs: Long) = Unit
        override suspend fun loadQueueSnapshot(serverId: ServerId): PlaybackQueueSnapshot? = null
        override suspend fun recordPlayHistory(song: Song, playedAtEpochMs: Long, durationPlayedMs: Long) = Unit
        override fun observeRecentHistory(serverId: ServerId, limit: Int): Flow<ImmutableList<Song>> = flowOf(persistentListOf())
        override suspend fun setSongStarredLocal(serverId: ServerId, songId: String, isStarred: Boolean, starredAtEpochMs: Long?) = Unit
    }

    private class NoOpLocalBridge : LocalFolderSessionBridge {
        override fun observeFolderStats(serverId: ServerId): Flow<List<LocalFolderStats>> = flowOf(emptyList())
        override suspend fun scanFolder(server: ServerConfig, force: Boolean): Result<LocalFolderScanSummary> =
            Result.success(LocalFolderScanSummary(0, 0, 0, changed = false))
        override fun startWatching(server: ServerConfig, onLibraryUpdated: suspend (LocalFolderScanSummary) -> Unit) = Unit
        override fun stopWatching() = Unit
        override fun clearServerCache(serverId: ServerId) = Unit
        override fun releasePersistableReadPermission(folderUriOrManifest: String) = Unit
        override fun releaseSingleFolderPermission(folderUri: String) = Unit
    }

    private class NoOpPlaybackController(
        offlineMode: Boolean = false,
    ) : PlaybackController {
        override val playbackState: StateFlow<PlaybackUiState> =
            MutableStateFlow(PlaybackUiState(offlineMode = offlineMode))
        override val sleepTimerState: StateFlow<SleepTimerState> = MutableStateFlow(SleepTimerState())
        override val eqState: StateFlow<EqualizerState> = MutableStateFlow(EqualizerState())
        override fun connect() = Unit
        override fun disconnect() = Unit
        override fun playSongs(songs: List<Song>, startIndex: Int, sourceContext: QueueSourceContext?, shuffle: Boolean) = Unit
        override fun playAlbum(album: Album, songs: List<Song>, startIndex: Int, shuffle: Boolean) = Unit
        override fun playNext(song: Song) = Unit
        override fun playNext(songs: List<Song>) = Unit
        override fun playLater(song: Song) = Unit
        override fun playLater(songs: List<Song>) = Unit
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
}
