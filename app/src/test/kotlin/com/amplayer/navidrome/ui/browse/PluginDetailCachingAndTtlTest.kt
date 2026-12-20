package com.amplayer.navidrome.ui.browse

import androidx.paging.PagingData
import com.amplayer.navidrome.core.database.LibraryDirectorySection
import com.amplayer.navidrome.core.database.LibraryRepository
import com.amplayer.navidrome.core.database.SearchUiResult
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.AlbumListType
import com.amplayer.navidrome.core.model.AlbumWithSongs
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.ArtistWithAlbums
import com.amplayer.navidrome.core.model.CacheRefreshPreset
import com.amplayer.navidrome.core.model.CacheResourceKind
import com.amplayer.navidrome.core.model.CacheRuntimePolicy
import com.amplayer.navidrome.core.model.Genre
import com.amplayer.navidrome.core.model.MusicFolder
import com.amplayer.navidrome.core.model.OpenSubsonicCapabilities
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.PlaylistWithSongs
import com.amplayer.navidrome.core.model.Podcast
import com.amplayer.navidrome.core.model.PodcastEpisodeSortOrder
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.StarredItems
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.source.MusicSource
import com.amplayer.navidrome.core.source.PluginAlbumDetail
import com.amplayer.navidrome.core.source.PluginArtistDetail
import com.amplayer.navidrome.core.source.PluginCatalogPage
import com.amplayer.navidrome.core.source.PluginCollectionType
import com.amplayer.navidrome.core.source.PluginPlaylistDetail
import com.amplayer.navidrome.core.source.PluginPodcastDetail
import com.amplayer.navidrome.core.source.ResolvedStreamMedia
import com.amplayer.navidrome.core.source.SourceCapabilities
import com.amplayer.navidrome.core.source.SourceRegistry
import com.amplayer.navidrome.core.subsonic.SubsonicApiClient
import com.amplayer.navidrome.core.subsonic.model.IndexesResult
import com.amplayer.navidrome.core.subsonic.model.PingResult
import com.amplayer.navidrome.core.subsonic.model.SearchResults
import com.amplayer.navidrome.core.subsonic.model.SubsonicArtistInfo2
import com.amplayer.navidrome.ui.DetailRefreshEngine
import com.amplayer.navidrome.ui.DetailRouteKey
import com.amplayer.navidrome.ui.RouteDetailStateCache
import com.amplayer.navidrome.ui.ServerSessionCoordinator
import com.amplayer.navidrome.ui.plugin.PluginLibraryState
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class PluginDetailCachingAndTtlTest {

    private val pluginServerId = ServerId("plugin:netease")
    private lateinit var originalPreset: CacheRefreshPreset

    @Before
    fun setUp() {
        originalPreset = CacheRuntimePolicy.refreshPreset
        CacheRuntimePolicy.refreshPreset = CacheRefreshPreset.STANDARD
    }

    @After
    fun tearDown() {
        CacheRuntimePolicy.refreshPreset = originalPreset
    }

    private fun newSessionCoordinator(serverId: ServerId): ServerSessionCoordinator {
        val coordinator = ServerSessionCoordinator(
            disconnectAllConnections = {},
            stopLocalWatching = {},
            currentPlaybackServerId = { null },
            stopAndClearPlaybackQueue = {},
        )
        coordinator.activateServerSession(
            nextServerId = serverId,
            isLocalFolder = serverId.isLocalFolderId,
            onSameServerRefreshReset = {},
        )
        return coordinator
    }

    private fun song(id: String) = Song(
        id = id,
        serverId = pluginServerId,
        title = "Song $id",
        displayArtist = "Artist",
    )

    private fun podcast(id: String) = Podcast(
        id = id,
        title = "Podcast $id",
        serverId = pluginServerId,
    )

    @Test
    fun `DetailRefreshEngine honors in-memory TTL, force bypass, single-key invalidate, and empty-payload overwrite guard`() = runTest {
        val nowMs = AtomicLong(1_000L)
        val cache = RouteDetailStateCache<Podcast, PluginPodcastDetail>(maxEntries = 16)
        val engine = DetailRefreshEngine(
            scope = backgroundScope,
            sessionCoordinator = newSessionCoordinator(pluginServerId),
            isOfflineMode = { false },
            formatError = { it.message.orEmpty() },
            cacheLimit = 16,
            clockMs = { nowMs.get() },
        )
        val keyA = DetailRouteKey(pluginServerId, "pod-a")
        val keyB = DetailRouteKey(pluginServerId, "pod-b")
        val fetchCounts = mutableMapOf<String, Int>()
        var returnEmptyForA = false

        fun launchPodcast(key: DetailRouteKey, force: Boolean = false) {
            engine.launch(
                type = DetailRefreshEngine.DetailType.PODCAST,
                key = key,
                force = force,
                cache = cache,
                readCached = { _, _ -> null },
                refresh = { _, id ->
                    fetchCounts[id] = (fetchCounts[id] ?: 0) + 1
                    val episodes = if (id == "pod-a" && returnEmptyForA) {
                        persistentListOf()
                    } else {
                        persistentListOf(song("ep-$id-${fetchCounts[id]}"))
                    }
                    Result.success(PluginPodcastDetail(podcast = podcast(id), episodes = episodes))
                },
                isFreshInLedger = { _, _ -> false },
                isDetailComplete = { it.episodes.isNotEmpty() },
                hasDisplayableContent = { it.episodes.isNotEmpty() },
                summary = PluginPodcastDetail::podcast,
                matchesRoute = { it.id == key.entityId },
                inMemoryFreshTtlMs = { 60_000L },
            )
        }

        // 1. Initial load fetches once; repeat opens within TTL hit memory with 0 calls
        launchPodcast(keyA)
        launchPodcast(keyB)
        engine.awaitPending()
        assertEquals(1, fetchCounts["pod-a"])
        assertEquals(1, fetchCounts["pod-b"])

        nowMs.addAndGet(30_000L)
        repeat(5) { launchPodcast(keyA) }
        engine.awaitPending()
        assertEquals(1, fetchCounts["pod-a"])

        // 2. Explicit force = true bypasses TTL
        launchPodcast(keyA, force = true)
        engine.awaitPending()
        assertEquals(2, fetchCounts["pod-a"])

        // 3. Single-key invalidate evicts only keyA, leaving keyB fresh
        engine.invalidate(DetailRefreshEngine.DetailType.PODCAST, keyA)
        launchPodcast(keyA)
        launchPodcast(keyB)
        engine.awaitPending()
        assertEquals(3, fetchCounts["pod-a"])
        assertEquals(1, fetchCounts["pod-b"])

        // 4. After TTL expires, soft rate-limit empty payload does NOT overwrite cached episodes or mark fresh
        nowMs.addAndGet(120_000L)
        returnEmptyForA = true
        launchPodcast(keyA)
        engine.awaitPending()
        assertEquals(4, fetchCounts["pod-a"])
        assertEquals(
            listOf("ep-pod-a-3"),
            cache.snapshot(keyA, PluginPodcastDetail::podcast).detail?.episodes?.map(Song::id),
        )

        // Because the empty payload was NOT marked fresh, the next open retries once upstream recovers
        returnEmptyForA = false
        launchPodcast(keyA)
        engine.awaitPending()
        assertEquals(5, fetchCounts["pod-a"])
        assertEquals(
            listOf("ep-pod-a-5"),
            cache.snapshot(keyA, PluginPodcastDetail::podcast).detail?.episodes?.map(Song::id),
        )
    }

    @Test
    fun `DetailRouteCoordinator caches plugin podcast, album, artist, and paginated playlist details within TTL`() = runTest {
        val nowMs = AtomicLong(5_000L)
        val podcastCalls = AtomicInteger(0)
        val podcastSubCheckCalls = AtomicInteger(0)
        val albumCalls = AtomicInteger(0)
        val artistCalls = AtomicInteger(0)
        val playlistCalls = AtomicInteger(0)

        val pod = podcast("pod-1")
        val alb = Album(id = "al-1", serverId = pluginServerId, title = "Album 1", displayArtist = "Artist", songCount = 20)
        val art = Artist(id = "ar-1", serverId = pluginServerId, name = "Artist 1")
        val pl = Playlist(id = "pl-1", serverId = pluginServerId, name = "Playlist 1", songCount = 200)

        val source = object : MusicSource {
            override val serverId: ServerId = pluginServerId
            override val displayName: String = "NetEase"
            override val capabilities: SourceCapabilities = SourceCapabilities.PLUGIN_DEFAULT.copy(
                supportsCollectionSaveMutation = true,
            )
            override suspend fun resolveStream(song: Song, qualityTier: AudioQualityTier, forceRefresh: Boolean): ResolvedStreamMedia? = null
            override suspend fun getPodcastDetail(podcast: Podcast, page: Int, sortOrder: PodcastEpisodeSortOrder): Result<PluginPodcastDetail> {
                podcastCalls.incrementAndGet()
                return Result.success(PluginPodcastDetail(podcast = podcast, episodes = persistentListOf(song("ep-1")), isEnd = false))
            }
            override suspend fun checkPodcastSubscribed(podcast: Podcast): Result<Boolean> {
                podcastSubCheckCalls.incrementAndGet()
                return Result.success(true)
            }
            override suspend fun getAlbumDetail(album: Album, page: Int): Result<PluginAlbumDetail> {
                albumCalls.incrementAndGet()
                return Result.success(
                    PluginAlbumDetail(
                        album = album,
                        page = PluginCatalogPage(items = persistentListOf(song("s-1")), page = 1, isEnd = false),
                    ),
                )
            }
            override suspend fun getArtistDetail(artist: Artist, page: Int): Result<PluginArtistDetail> {
                artistCalls.incrementAndGet()
                return Result.success(
                    PluginArtistDetail(
                        artist = artist,
                        albums = PluginCatalogPage(items = persistentListOf(alb), page = 1, isEnd = true),
                    ),
                )
            }
            override suspend fun getPlaylistDetail(playlist: Playlist, page: Int): Result<PluginPlaylistDetail> {
                playlistCalls.incrementAndGet()
                return Result.success(
                    PluginPlaylistDetail(
                        playlist = playlist,
                        page = PluginCatalogPage(items = persistentListOf(song("pl-s-1")), page = 1, isEnd = false),
                    ),
                )
            }
            override suspend fun checkCollectionSaved(type: PluginCollectionType, targetId: String, targetPayloadJson: String?): Result<Boolean> =
                Result.success(false)
        }
        val registry = object : SourceRegistry {
            override val sources: StateFlow<ImmutableList<MusicSource>> = MutableStateFlow(persistentListOf(source))
            override fun getSource(serverId: ServerId): MusicSource? = source.takeIf { it.serverId == serverId }
            override fun onActiveSourceSwitched(nextServerId: ServerId?) = Unit
        }
        var libraryState = PluginLibraryState(
            serverId = pluginServerId,
            isLoggedIn = true,
            authRevision = 1L,
            capabilities = source.capabilities,
        )
        val coordinator = DetailRouteCoordinator(
            scope = backgroundScope,
            activeServer = MutableStateFlow(null),
            libraryRepository = NoOpLibraryRepository(),
            subsonicApiClient = NoOpSubsonicApiClient(),
            sessionCoordinator = newSessionCoordinator(pluginServerId),
            sourceRegistry = registry,
            isOfflineMode = { false },
            getString = { _, _ -> "" },
            currentPluginLibraryState = { libraryState },
            updatePluginLibraryState = { transform -> libraryState = transform(libraryState) },
            clockMs = { nowMs.get() },
        )

        // Open each plugin detail 6 times rapidly (simulating animation testing)
        coordinator.openPodcast(pod)
        coordinator.openAlbum(alb)
        coordinator.openArtist(art)
        coordinator.openPlaylist(pl)
        coordinator.awaitPendingDetailRefreshes()
        assertEquals(1, podcastCalls.get())
        assertEquals(1, podcastSubCheckCalls.get())
        assertEquals(1, albumCalls.get())
        assertEquals(1, artistCalls.get())
        assertEquals(1, playlistCalls.get())

        nowMs.addAndGet(5_000L)
        repeat(5) {
            coordinator.openPodcast(pod)
            coordinator.openAlbum(alb)
            coordinator.openArtist(art)
            coordinator.openPlaylist(pl)
            coordinator.awaitPendingDetailRefreshes()
        }
        assertEquals(1, podcastCalls.get())
        assertEquals(1, podcastSubCheckCalls.get())
        assertEquals(1, albumCalls.get())
        assertEquals(1, artistCalls.get())
        assertEquals(1, playlistCalls.get())

        // Playlist invalidation forces next open to re-fetch
        coordinator.invalidateDetailFreshness(DetailRefreshEngine.DetailType.PLAYLIST, DetailRouteKey(pluginServerId, pl.id))
        coordinator.openPlaylist(pl)
        coordinator.awaitPendingDetailRefreshes()
        assertEquals(2, playlistCalls.get())

        // Explicit refreshPodcastRoute bypasses TTL and re-checks subscription
        coordinator.refreshPodcastRoute(pluginServerId, pod.id)
        coordinator.awaitPendingDetailRefreshes()
        assertEquals(2, podcastCalls.get())
        assertEquals(2, podcastSubCheckCalls.get())

        // Advancing past HOME_DYNAMIC_FEED TTL triggers fresh podcast fetch
        nowMs.addAndGet(CacheRuntimePolicy.ttlMs(CacheResourceKind.HOME_DYNAMIC_FEED) + 1_000L)
        coordinator.openPodcast(pod)
        coordinator.awaitPendingDetailRefreshes()
        assertEquals(3, podcastCalls.get())
    }

    @Test
    fun `PluginCollectionSavedCheckCache deduplicates concurrent flights, caches within TTL, and invalidates on toggle or auth change`() = runTest {
        val nowMs = AtomicLong(10_000L)
        val cache = PluginCollectionSavedCheckCache(clockMs = { nowMs.get() })
        val fetchCount = AtomicInteger(0)
        val gate = CompletableDeferred<Unit>()
        val key = SavedCheckKey(pluginServerId, authRevision = 1L, PluginCollectionType.PODCAST, "pod-1")

        // 1. Two concurrent callers coalesce into 1 network call
        val first = async {
            cache.checkOrJoin(key, ttlMs = 60_000L) {
                fetchCount.incrementAndGet()
                gate.await()
                true
            }
        }
        val second = async {
            cache.checkOrJoin(key, ttlMs = 60_000L) {
                fetchCount.incrementAndGet()
                true
            }
        }
        testScheduler.runCurrent()
        gate.complete(Unit)
        val results = awaitAll(first, second)
        assertEquals(listOf(true, true), results)
        assertEquals(1, fetchCount.get())

        // 2. Subsequent check within TTL makes 0 calls
        nowMs.addAndGet(15_000L)
        assertEquals(true, cache.getFresh(key, ttlMs = 60_000L))
        val cached = cache.checkOrJoin(key, ttlMs = 60_000L) {
            fetchCount.incrementAndGet()
            false
        }
        assertEquals(true, cached)
        assertEquals(1, fetchCount.get())

        // 3. Toggle invalidation forces next check to hit network
        cache.invalidate(pluginServerId, PluginCollectionType.PODCAST, "pod-1")
        assertNull(cache.getFresh(key, ttlMs = 60_000L))
        val afterToggle = cache.checkOrJoin(key, ttlMs = 60_000L) {
            fetchCount.incrementAndGet()
            false
        }
        assertEquals(false, afterToggle)
        assertEquals(2, fetchCount.get())

        // 4. Different authRevision misses previous auth's entry
        val nextAuthKey = key.copy(authRevision = 2L)
        assertNull(cache.getFresh(nextAuthKey, ttlMs = 60_000L))
        val afterAuthChange = cache.checkOrJoin(nextAuthKey, ttlMs = 60_000L) {
            fetchCount.incrementAndGet()
            true
        }
        assertTrue(afterAuthChange == true)
        assertEquals(3, fetchCount.get())

        // 5. Session clear evicts everything
        cache.clear()
        assertNull(cache.getFresh(nextAuthKey, ttlMs = 60_000L))
        assertFalse(cache.checkOrJoin(nextAuthKey, ttlMs = 60_000L) { fetchCount.incrementAndGet(); false } == true)
        assertEquals(4, fetchCount.get())
    }

    private class NoOpLibraryRepository : LibraryRepository {
        override suspend fun refreshDirectoryIfStale(serverId: ServerId, section: LibraryDirectorySection, musicFolderId: String?): Result<Unit> = Result.success(Unit)
        override suspend fun reconcileStarred(serverId: ServerId, musicFolderId: String?, afterQueueDrain: Boolean): Result<Unit> = Result.success(Unit)
        override fun pagedAlbums(serverId: ServerId, type: AlbumListType, genre: String?, musicFolderId: String?): Flow<PagingData<Album>> = flowOf(PagingData.empty())
        override fun pagedAlbumsByReleaseYear(serverId: ServerId, descending: Boolean, musicFolderId: String?): Flow<PagingData<Album>> = flowOf(PagingData.empty())
        override fun observeAlbumDetail(serverId: ServerId, albumId: String): Flow<AlbumWithSongs?> = flowOf(null)
        override suspend fun refreshAlbumDetail(serverId: ServerId, albumId: String): Result<AlbumWithSongs> = Result.failure(UnsupportedOperationException())
        override fun observeArtists(serverId: ServerId): Flow<ImmutableList<Artist>> = flowOf(persistentListOf())
        override suspend fun refreshArtists(serverId: ServerId, musicFolderId: String?): Result<Unit> = Result.success(Unit)
        override fun observeArtistDetail(serverId: ServerId, artistId: String): Flow<ArtistWithAlbums?> = flowOf(null)
        override suspend fun refreshArtistDetail(serverId: ServerId, artistId: String): Result<ArtistWithAlbums> = Result.failure(UnsupportedOperationException())
        override fun observePlaylists(serverId: ServerId): Flow<ImmutableList<Playlist>> = flowOf(persistentListOf())
        override suspend fun refreshPlaylists(serverId: ServerId): Result<Unit> = Result.success(Unit)
        override fun observePlaylistDetail(serverId: ServerId, playlistId: String): Flow<PlaylistWithSongs?> = flowOf(null)
        override suspend fun refreshPlaylistDetail(serverId: ServerId, playlistId: String): Result<PlaylistWithSongs> = Result.failure(UnsupportedOperationException())
        override fun observeGenres(serverId: ServerId): Flow<ImmutableList<Genre>> = flowOf(persistentListOf())
        override suspend fun refreshGenres(serverId: ServerId): Result<Unit> = Result.success(Unit)
        override fun observeStarred(serverId: ServerId): Flow<StarredItems> = flowOf(StarredItems())
        override suspend fun refreshStarred(serverId: ServerId, musicFolderId: String?): Result<Unit> = Result.success(Unit)
        override fun observeMusicFolders(serverId: ServerId): Flow<ImmutableList<MusicFolder>> = flowOf(persistentListOf())
        override suspend fun refreshMusicFolders(serverId: ServerId): Result<Unit> = Result.success(Unit)
        override fun search(serverId: ServerId, queryFlow: Flow<String>, offlineOnly: Boolean, musicFolderId: String?): Flow<SearchUiResult> = flowOf(SearchUiResult(query = ""))
        override suspend fun clearServerData(serverId: ServerId) = Unit
        override suspend fun replaceLocalFolderLibrary(serverId: ServerId, songs: List<Song>, albums: List<Album>, artists: List<Artist>, genres: List<Genre>, playlists: List<PlaylistWithSongs>) = Unit
        override suspend fun loadLocalAlbums(serverId: ServerId, listType: AlbumListType, limit: Int): ImmutableList<Album> = persistentListOf()
    }

    private class NoOpSubsonicApiClient : SubsonicApiClient {
        override suspend fun getOpenSubsonicExtensions(baseUrl: String, fallbackUrl: String?, allowInsecureHttp: Boolean, pinnedCertSha256: String?) = OpenSubsonicCapabilities()
        override suspend fun ping(server: ServerConfig, secret: String) = PingResult()
        override suspend fun ping(serverId: ServerId) = PingResult()
        override suspend fun getAlbumList2(serverId: ServerId, type: AlbumListType, size: Int, offset: Int, genre: String?, musicFolderId: String?, fromYear: Int?, toYear: Int?): ImmutableList<Album> = persistentListOf()
        override suspend fun getAlbum(serverId: ServerId, albumId: String): AlbumWithSongs = error("unused")
        override suspend fun getArtists(serverId: ServerId, musicFolderId: String?): ImmutableList<Artist> = persistentListOf()
        override suspend fun getArtist(serverId: ServerId, artistId: String): ArtistWithAlbums = error("unused")
        override suspend fun getPlaylists(serverId: ServerId, username: String?): ImmutableList<Playlist> = persistentListOf()
        override suspend fun getPlaylist(serverId: ServerId, playlistId: String): PlaylistWithSongs = error("unused")
        override suspend fun getGenres(serverId: ServerId): ImmutableList<Genre> = persistentListOf()
        override suspend fun getStarred2(serverId: ServerId, musicFolderId: String?): StarredItems = StarredItems()
        override suspend fun getMusicFolders(serverId: ServerId): ImmutableList<MusicFolder> = persistentListOf()
        override suspend fun getIndexes(serverId: ServerId, musicFolderId: String?, ifModifiedSince: Long?) = IndexesResult()
        override suspend fun search3(serverId: ServerId, query: String, artistCount: Int, artistOffset: Int, albumCount: Int, albumOffset: Int, songCount: Int, songOffset: Int, musicFolderId: String?) = SearchResults()
        override suspend fun getTopSongs(serverId: ServerId, artistName: String, count: Int): ImmutableList<Song> = persistentListOf()
        override suspend fun getArtistInfo2(serverId: ServerId, artistId: String, count: Int): SubsonicArtistInfo2 = SubsonicArtistInfo2()
        override suspend fun getSimilarSongs2(serverId: ServerId, songId: String, count: Int): ImmutableList<Song> = persistentListOf()
        override suspend fun getRandomSongs(serverId: ServerId, size: Int, genre: String?, musicFolderId: String?): ImmutableList<Song> = persistentListOf()
        override suspend fun star(serverId: ServerId, songId: String?, albumId: String?, artistId: String?) = Unit
        override suspend fun unstar(serverId: ServerId, songId: String?, albumId: String?, artistId: String?) = Unit
    }
}
