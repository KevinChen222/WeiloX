package com.amplayer.navidrome.ui

import android.content.Intent
import androidx.paging.PagingData
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.database.DatabaseOtherCacheBytes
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
import com.amplayer.navidrome.core.model.PODCAST_EPISODE_MEDIA_TYPE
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
import com.amplayer.navidrome.core.source.MusicSource
import com.amplayer.navidrome.core.source.ResolvedStreamMedia
import com.amplayer.navidrome.core.source.SourceCapabilities
import com.amplayer.navidrome.core.source.SourceRegistry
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
import java.io.IOException
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SongRatingMutationTest {

    private val subsonicServer = ServerConfig(
        id = ServerId("srv-subsonic"),
        name = "Navidrome",
        primaryUrl = "https://music.example.com",
        username = "tester",
        authMode = AuthMode.SUBSONIC_TOKEN_SALT,
        kind = ServerKind.SUBSONIC,
        backgroundCatalogSyncEnabled = false,
    )

    private val localServer = ServerConfig(
        id = ServerId("local:library-1"),
        name = "Local Music",
        primaryUrl = "content://local",
        username = "local",
        authMode = AuthMode.SUBSONIC_TOKEN_SALT,
        kind = ServerKind.LOCAL_FOLDER,
    )

    private val pluginServer = ServerConfig(
        id = ServerId("plugin:demo"),
        name = "Plugin",
        primaryUrl = "plugin://demo",
        username = "plugin",
        authMode = AuthMode.SUBSONIC_TOKEN_SALT,
        kind = ServerKind.PLUGIN,
    )

    @Test
    fun `subsonic rating applies optimistic update immediately and confirms on server success`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val vmScope = CoroutineScope(SupervisorJob() + dispatcher)
        val repo = RecordingRatingLibraryRepository()
        val gate = CompletableDeferred<Unit>()
        val api = RecordingRatingSubsonicApiClient(
            onSetRating = { _, _, _ -> gate.await() },
        )
        val playback = RecordingRatingPlaybackController()
        val vm = createViewModel(vmScope, subsonicServer, repo, api, playback)
        try {
            advanceUntilIdle()
            val song = sampleSong(subsonicServer.id, "s1", rating = 2)
            assertTrue(vm.canRateSong(song))

            vm.setSongRating(song, 5)
            // Optimistic playback rating applied synchronously before network resolves
            assertEquals(listOf(Triple(subsonicServer.id, "s1", 5)), playback.ratingUpdates)

            testScheduler.runCurrent()
            // Room was optimistically updated while API call is in flight
            assertEquals(listOf(Triple(subsonicServer.id, "s1", 5)), repo.ratingWrites)
            assertEquals(listOf(Triple(subsonicServer.id, "s1", 5)), api.ratingCalls)

            gate.complete(Unit)
            advanceUntilIdle()

            val notice = vm.pluginMutationNotices.first()
            assertFalse(notice.isError)
            assertEquals("saved:5", notice.message)
        } finally {
            vmScope.cancel()
        }
    }

    @Test
    fun `subsonic rating rolls back Room and playback on server failure and emits error notice`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val vmScope = CoroutineScope(SupervisorJob() + dispatcher)
        val repo = RecordingRatingLibraryRepository()
        val api = RecordingRatingSubsonicApiClient(
            onSetRating = { _, _, _ -> throw IOException("network error") },
        )
        val playback = RecordingRatingPlaybackController()
        val vm = createViewModel(vmScope, subsonicServer, repo, api, playback)
        try {
            advanceUntilIdle()
            val song = sampleSong(subsonicServer.id, "s1", rating = 3)
            val notices = mutableListOf<PluginMutationNotice>()
            val collector = launch(dispatcher) {
                vm.pluginMutationNotices.collect { notices += it }
            }

            vm.setSongRating(song, 5)
            advanceUntilIdle()
            collector.cancel()

            assertEquals(
                listOf(
                    Triple(subsonicServer.id, "s1", 5),
                    Triple(subsonicServer.id, "s1", 3),
                ),
                repo.ratingWrites,
            )
            assertEquals(
                listOf(
                    Triple(subsonicServer.id, "s1", 5),
                    Triple(subsonicServer.id, "s1", 3),
                ),
                playback.ratingUpdates,
            )
            assertTrue(notices.any { it.isError && it.message == "failed" })
        } finally {
            vmScope.cancel()
        }
    }

    @Test
    fun `subsonic rating clear via 0 stores null in Room and playback and sends 0 to server`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val vmScope = CoroutineScope(SupervisorJob() + dispatcher)
        val repo = RecordingRatingLibraryRepository()
        val api = RecordingRatingSubsonicApiClient()
        val playback = RecordingRatingPlaybackController()
        val vm = createViewModel(vmScope, subsonicServer, repo, api, playback)
        try {
            advanceUntilIdle()
            val song = sampleSong(subsonicServer.id, "s1", rating = 4)
            vm.setSongRating(song, 0)
            advanceUntilIdle()

            assertEquals(listOf(Triple(subsonicServer.id, "s1", null)), repo.ratingWrites)
            assertEquals(listOf(Triple(subsonicServer.id, "s1", null)), playback.ratingUpdates)
            assertEquals(listOf(Triple(subsonicServer.id, "s1", 0)), api.ratingCalls)

            val notice = vm.pluginMutationNotices.first()
            assertFalse(notice.isError)
            assertEquals("cleared", notice.message)
        } finally {
            vmScope.cancel()
        }
    }

    @Test
    fun `subsonic offline mode blocks rating without faking server sync or mutating Room`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val vmScope = CoroutineScope(SupervisorJob() + dispatcher)
        val repo = RecordingRatingLibraryRepository()
        val api = RecordingRatingSubsonicApiClient()
        val playback = RecordingRatingPlaybackController(offlineMode = true)
        val vm = createViewModel(vmScope, subsonicServer, repo, api, playback)
        try {
            advanceUntilIdle()
            val song = sampleSong(subsonicServer.id, "s1", rating = 2)
            vm.setSongRating(song, 5)
            advanceUntilIdle()

            assertTrue(repo.ratingWrites.isEmpty())
            assertTrue(playback.ratingUpdates.isEmpty())
            assertTrue(api.ratingCalls.isEmpty())

            val notice = vm.pluginMutationNotices.first()
            assertTrue(notice.isError)
            assertEquals("offline", notice.message)
        } finally {
            vmScope.cancel()
        }
    }

    @Test
    fun `local folder rating persists directly in Room even in offline mode without calling Subsonic`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val vmScope = CoroutineScope(SupervisorJob() + dispatcher)
        val repo = RecordingRatingLibraryRepository()
        val api = RecordingRatingSubsonicApiClient()
        val playback = RecordingRatingPlaybackController(offlineMode = true)
        val vm = createViewModel(vmScope, localServer, repo, api, playback)
        try {
            advanceUntilIdle()
            val song = sampleSong(localServer.id, "local-1", rating = null)
            assertTrue(vm.canRateSong(song))

            vm.setSongRating(song, 4)
            advanceUntilIdle()

            assertEquals(listOf(Triple(localServer.id, "local-1", 4)), repo.ratingWrites)
            assertEquals(listOf(Triple(localServer.id, "local-1", 4)), playback.ratingUpdates)
            assertTrue(api.ratingCalls.isEmpty())

            val notice = vm.pluginMutationNotices.first()
            assertFalse(notice.isError)
            assertEquals("saved:4", notice.message)
        } finally {
            vmScope.cancel()
        }
    }

    @Test
    fun `podcast episodes are excluded from rating and plugin source defaults to unsupported until delegate wired`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val vmScope = CoroutineScope(SupervisorJob() + dispatcher)
        val repo = RecordingRatingLibraryRepository()
        val api = RecordingRatingSubsonicApiClient()
        val playback = RecordingRatingPlaybackController()
        val vm = createViewModel(vmScope, subsonicServer, repo, api, playback)
        try {
            advanceUntilIdle()
            val podcastEpisode = sampleSong(subsonicServer.id, "ep_101").copy(
                sourcePayloadJson = """{"__weiloxMediaType":"$PODCAST_EPISODE_MEDIA_TYPE"}""",
            )
            assertFalse(vm.canRateSong(podcastEpisode))
            vm.setSongRating(podcastEpisode, 5)
            advanceUntilIdle()
            assertTrue(repo.ratingWrites.isEmpty())
            assertTrue(api.ratingCalls.isEmpty())
            assertTrue(playback.ratingUpdates.isEmpty())

            val pluginSong = sampleSong(pluginServer.id, "p1")
            assertFalse(vm.canRateSong(pluginSong))
        } finally {
            vmScope.cancel()
        }

        // With plugin rating delegate wired, plugin songs support rating and roll back on failure
        val pluginScope = CoroutineScope(SupervisorJob() + dispatcher)
        val pluginPlayback = RecordingRatingPlaybackController()
        val pluginCalls = mutableListOf<Pair<String, Int>>()
        val pluginVm = createViewModel(
            vmScope = pluginScope,
            server = pluginServer,
            repo = RecordingRatingLibraryRepository(),
            api = RecordingRatingSubsonicApiClient(),
            playback = pluginPlayback,
            pluginRatingCapabilityProvider = { it == pluginServer.id },
            pluginRatingHandler = { song, rating ->
                pluginCalls += song.id to rating
                Result.success(true)
            },
        )
        try {
            advanceUntilIdle()
            val pluginSong = sampleSong(pluginServer.id, "p1")
            assertTrue(pluginVm.canRateSong(pluginSong))
            pluginVm.setSongRating(pluginSong, 5)
            advanceUntilIdle()

            assertEquals(listOf("p1" to 5), pluginCalls)
            assertEquals(listOf(Triple(pluginServer.id, "p1", 5)), pluginPlayback.ratingUpdates)
            val notice = pluginVm.pluginMutationNotices.first()
            assertFalse(notice.isError)
            assertEquals("saved:5", notice.message)
        } finally {
            pluginScope.cancel()
        }
    }

    @Test
    fun `sourceRegistry plugin rating capability gates unsupported plugins and delegates setSongRating when supported`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val unsupportedCalls = mutableListOf<Pair<String, Int>>()
        val unsupportedRegistry = FakeRatingSourceRegistry(
            FakeRatingPluginSource(
                serverId = pluginServer.id,
                capabilities = SourceCapabilities.PLUGIN_DEFAULT.copy(supportsSongRating = false),
                onSetSongRating = { song, rating ->
                    unsupportedCalls += song.id to rating
                    Result.success(true)
                },
            ),
        )
        val unsupportedScope = CoroutineScope(SupervisorJob() + dispatcher)
        val unsupportedPlayback = RecordingRatingPlaybackController()
        val unsupportedVm = createViewModel(
            vmScope = unsupportedScope,
            server = pluginServer,
            repo = RecordingRatingLibraryRepository(),
            api = RecordingRatingSubsonicApiClient(),
            playback = unsupportedPlayback,
            sourceRegistry = unsupportedRegistry,
        )
        try {
            advanceUntilIdle()
            val song = sampleSong(pluginServer.id, "p-unsup")
            assertFalse(unsupportedVm.canRateSong(song))
            unsupportedVm.setSongRating(song, 4)
            advanceUntilIdle()
            assertTrue(unsupportedCalls.isEmpty())
            assertTrue(unsupportedPlayback.ratingUpdates.isEmpty())
            assertEquals("unsupported", unsupportedVm.pluginMutationNotices.first().message)
        } finally {
            unsupportedScope.cancel()
        }

        val supportedCalls = mutableListOf<Pair<String, Int>>()
        var nextResult: Result<Boolean> = Result.success(true)
        val supportedRegistry = FakeRatingSourceRegistry(
            FakeRatingPluginSource(
                serverId = pluginServer.id,
                capabilities = SourceCapabilities.PLUGIN_DEFAULT.copy(supportsSongRating = true),
                onSetSongRating = { song, rating ->
                    supportedCalls += song.id to rating
                    nextResult
                },
            ),
        )
        val supportedScope = CoroutineScope(SupervisorJob() + dispatcher)
        val supportedPlayback = RecordingRatingPlaybackController()
        val supportedVm = createViewModel(
            vmScope = supportedScope,
            server = pluginServer,
            repo = RecordingRatingLibraryRepository(),
            api = RecordingRatingSubsonicApiClient(),
            playback = supportedPlayback,
            sourceRegistry = supportedRegistry,
        )
        try {
            advanceUntilIdle()
            val song = sampleSong(pluginServer.id, "p-sup", rating = 2)
            assertTrue(supportedVm.canRateSong(song))

            supportedVm.setSongRating(song, 5)
            advanceUntilIdle()
            assertEquals(listOf("p-sup" to 5), supportedCalls)
            assertEquals(listOf(Triple(pluginServer.id, "p-sup", 5)), supportedPlayback.ratingUpdates)
            val okNotice = supportedVm.pluginMutationNotices.first()
            assertFalse(okNotice.isError)
            assertEquals("saved:5", okNotice.message)

            // Failure rolls back optimistic rating update
            nextResult = Result.failure(IOException("plugin timeout"))
            supportedVm.setSongRating(song.copy(userRating = 5), 1)
            advanceUntilIdle()
            assertEquals(
                listOf(
                    Triple(pluginServer.id, "p-sup", 5),
                    Triple(pluginServer.id, "p-sup", 1),
                    Triple(pluginServer.id, "p-sup", 5),
                ),
                supportedPlayback.ratingUpdates,
            )
            assertTrue(supportedVm.pluginMutationNotices.first().isError)
        } finally {
            supportedScope.cancel()
        }
    }

    private fun sampleSong(
        serverId: ServerId,
        id: String,
        rating: Int? = null,
    ): Song = Song(
        id = id,
        serverId = serverId,
        title = "Track $id",
        albumId = "alb-1",
        albumTitle = "Album",
        displayArtist = "Artist",
        userRating = rating,
    )

    private fun createViewModel(
        vmScope: CoroutineScope,
        server: ServerConfig,
        repo: LibraryRepository,
        api: SubsonicApiClient,
        playback: PlaybackController,
        sourceRegistry: SourceRegistry? = null,
        pluginRatingCapabilityProvider: ((ServerId) -> Boolean)? = sourceRegistry?.let { registry ->
            { srvId -> registry.getSource(srvId)?.capabilities?.supportsSongRating == true }
        },
        pluginRatingHandler: (suspend (Song, Int) -> Result<Boolean>)? = sourceRegistry?.let { registry ->
            { song, rating -> registry.setSongRating(song.serverId, song, rating) }
        },
    ): LibraryBrowseViewModel {
        val serverRepo = object : ServerRepository {
            override val servers: Flow<ImmutableList<ServerConfig>> = MutableStateFlow(persistentListOf(server))
            override val activeServer: Flow<ServerConfig?> = MutableStateFlow(server)
            override suspend fun testAndSaveServer(draft: ServerDraft): Result<ServerConfig> = Result.failure(UnsupportedOperationException())
            override suspend fun saveLocalFolderServer(name: String, folderUri: String, existingId: ServerId?): Result<ServerConfig> = Result.failure(UnsupportedOperationException())
            override suspend fun setActiveServer(serverId: ServerId) = Unit
            override suspend fun deleteServer(serverId: ServerId) = Unit
            override suspend fun updateMusicFolder(serverId: ServerId, folderId: String?) = Unit
            override suspend fun getDecryptedSecret(serverId: ServerId): String? = null
        }
        val localBridge = object : LocalFolderSessionBridge {
            override fun observeFolderStats(serverId: ServerId): Flow<List<LocalFolderStats>> = flowOf(emptyList())
            override suspend fun scanFolder(server: ServerConfig, force: Boolean): Result<LocalFolderScanSummary> =
                Result.success(LocalFolderScanSummary(0, 0, 0, changed = false))
            override fun startWatching(server: ServerConfig, onLibraryUpdated: suspend (LocalFolderScanSummary) -> Unit) = Unit
            override fun stopWatching() = Unit
            override fun clearServerCache(serverId: ServerId) = Unit
            override fun releasePersistableReadPermission(folderUriOrManifest: String) = Unit
            override fun releaseSingleFolderPermission(folderUri: String) = Unit
        }
        val coordinator = ServerSessionCoordinator(
            disconnectAllConnections = serverRepo::disconnectAllConnections,
            stopLocalWatching = localBridge::stopWatching,
            currentPlaybackServerId = { null },
            stopAndClearPlaybackQueue = playback::stopAndClearQueue,
        )
        return LibraryBrowseViewModel(
            serverRepository = serverRepo,
            subsonicApiClient = api,
            libraryRepository = repo,
            playbackPersistenceRepository = NoOpPlaybackPersistence(),
            playbackController = playback,
            localFolderLibraryManager = localBridge,
            sessionCoordinator = coordinator,
            scopeOverride = vmScope,
            otherCacheRepository = NoOpOtherCacheRepository(),
            getString = { id, args ->
                when (id) {
                    R.string.song_rating_saved_toast -> "saved:${args.firstOrNull()}"
                    R.string.song_rating_cleared_toast -> "cleared"
                    R.string.song_rating_offline_toast -> "offline"
                    R.string.song_rating_failed_toast -> "failed"
                    R.string.song_rating_unsupported_toast -> "unsupported"
                    else -> id.toString()
                }
            },
            sourceRegistry = sourceRegistry,
            pluginRatingCapabilityProvider = pluginRatingCapabilityProvider,
            pluginRatingHandler = pluginRatingHandler,
        )
    }

    private class FakeRatingPluginSource(
        override val serverId: ServerId,
        override val capabilities: SourceCapabilities,
        private val onSetSongRating: suspend (Song, Int) -> Result<Boolean>,
    ) : MusicSource {
        override val displayName: String = "Fake Rating Plugin"
        override suspend fun resolveStream(
            song: Song,
            qualityTier: AudioQualityTier,
            forceRefresh: Boolean,
        ): ResolvedStreamMedia? = null

        override suspend fun setSongRating(song: Song, rating: Int): Result<Boolean> =
            onSetSongRating(song, rating)
    }

    private class FakeRatingSourceRegistry(
        private val source: MusicSource,
    ) : SourceRegistry {
        override val sources = MutableStateFlow(persistentListOf(source))
        override fun getSource(serverId: ServerId): MusicSource? =
            source.takeIf { it.serverId == serverId }
        override fun onActiveSourceSwitched(nextServerId: ServerId?) = Unit
    }

    private class RecordingRatingLibraryRepository : LibraryRepository {
        val ratingWrites = mutableListOf<Triple<ServerId, String, Int?>>()

        override suspend fun setSongRating(serverId: ServerId, songId: String, rating: Int?) {
            ratingWrites += Triple(serverId, songId, rating)
        }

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
        override fun search(serverId: ServerId, queryFlow: Flow<String>, offlineOnly: Boolean, musicFolderId: String?): Flow<SearchUiResult> =
            flowOf(SearchUiResult(query = "", source = SearchSource.OFFLINE_FTS))
        override suspend fun clearServerData(serverId: ServerId) = Unit
        override suspend fun replaceLocalFolderLibrary(serverId: ServerId, songs: List<Song>, albums: List<Album>, artists: List<Artist>, genres: List<Genre>, playlists: List<PlaylistWithSongs>) = Unit
        override suspend fun loadLocalAlbums(serverId: ServerId, listType: AlbumListType, limit: Int): ImmutableList<Album> = persistentListOf()
    }

    private class RecordingRatingSubsonicApiClient(
        private val onSetRating: suspend (ServerId, String, Int) -> Unit = { _, _, _ -> },
    ) : SubsonicApiClient {
        val ratingCalls = mutableListOf<Triple<ServerId, String, Int>>()

        override suspend fun setRating(serverId: ServerId, id: String, rating: Int) {
            ratingCalls += Triple(serverId, id, rating)
            onSetRating(serverId, id, rating)
        }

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
        override suspend fun getRandomSongs(serverId: ServerId, size: Int, genre: String?, musicFolderId: String?): ImmutableList<Song> = persistentListOf()
        override suspend fun getSimilarSongs2(serverId: ServerId, songId: String, count: Int): ImmutableList<Song> = persistentListOf()
        override suspend fun star(serverId: ServerId, songId: String?, albumId: String?, artistId: String?) = Unit
        override suspend fun unstar(serverId: ServerId, songId: String?, albumId: String?, artistId: String?) = Unit
    }

    private class RecordingRatingPlaybackController(
        offlineMode: Boolean = false,
    ) : PlaybackController {
        val ratingUpdates = mutableListOf<Triple<ServerId, String, Int?>>()
        override val playbackState: StateFlow<PlaybackUiState> = MutableStateFlow(PlaybackUiState(offlineMode = offlineMode))
        override val sleepTimerState: StateFlow<SleepTimerState> = MutableStateFlow(SleepTimerState())
        override val eqState: StateFlow<EqualizerState> = MutableStateFlow(EqualizerState())

        override fun updateSongRating(serverId: ServerId, songId: String, rating: Int?) {
            ratingUpdates += Triple(serverId, songId, rating)
        }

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

    private class NoOpPlaybackPersistence : PlaybackPersistenceRepository {
        override suspend fun saveQueueSnapshot(serverId: ServerId, snapshot: PlaybackQueueSnapshot) = Unit
        override suspend fun loadQueueSnapshot(serverId: ServerId): PlaybackQueueSnapshot? = null
        override suspend fun updatePlaybackPosition(serverId: ServerId, currentIndex: Int, positionMs: Long) = Unit
        override suspend fun recordPlayHistory(song: Song, playedAtEpochMs: Long, durationPlayedMs: Long) = Unit
        override fun observeRecentHistory(serverId: ServerId, limit: Int): Flow<ImmutableList<Song>> = flowOf(persistentListOf())
        override suspend fun setSongStarredLocal(serverId: ServerId, songId: String, isStarred: Boolean, starredAtEpochMs: Long?) = Unit
    }

    private class NoOpOtherCacheRepository : OtherCacheRepository {
        private val gen = MutableStateFlow(0L)
        override val clearGeneration: StateFlow<Long> = gen.asStateFlow()
        override fun currentGeneration(): Long = gen.value
        override suspend fun isFresh(
            serverId: ServerId,
            kind: CacheResourceKind,
            resourceId: String,
            folderScope: String,
            variant: String,
        ): Boolean = false
        override suspend fun markValidated(
            serverId: ServerId,
            kind: CacheResourceKind,
            resourceId: String,
            folderScope: String,
            variant: String,
            completeness: CacheCompleteness,
            etag: String?,
            approxBytes: Long,
            expectedGeneration: Long?,
        ) = Unit
        override suspend fun markAttemptFailed(
            serverId: ServerId,
            kind: CacheResourceKind,
            resourceId: String,
            folderScope: String,
            variant: String,
            retryAfterMs: Long,
        ) = Unit
        override suspend fun touchAccessed(
            serverId: ServerId,
            kind: CacheResourceKind,
            resourceId: String,
            folderScope: String,
            variant: String,
        ) = Unit
        override suspend fun invalidate(
            serverId: ServerId,
            kind: CacheResourceKind?,
            resourceId: String?,
        ) = Unit
        override suspend fun estimateDatabaseOtherCacheBytes(serverId: ServerId?): DatabaseOtherCacheBytes =
            DatabaseOtherCacheBytes()
        override suspend fun clearRemoteOtherCache(serverId: ServerId?): Long = 0L
        override suspend fun evictToQuota(allocation: OtherCacheQuotaAllocation): Long = 0L
    }
}
