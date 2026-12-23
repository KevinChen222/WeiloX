package com.amplayer.navidrome.ui.playlists

import com.amplayer.navidrome.core.database.LibraryRepository
import com.amplayer.navidrome.core.database.PlaybackPersistenceRepository
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.ServerKind
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.playback.PlaybackController
import com.amplayer.navidrome.core.playback.PlaybackUiState
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.source.InstalledPlugin
import com.amplayer.navidrome.core.source.MusicSource
import com.amplayer.navidrome.core.source.PluginAccountInfo
import com.amplayer.navidrome.core.source.PluginAuthState
import com.amplayer.navidrome.core.source.PluginCatalogPage
import com.amplayer.navidrome.core.source.PluginErrorCode
import com.amplayer.navidrome.core.source.PluginManager
import com.amplayer.navidrome.core.source.PluginPlaylistCreateRequest
import com.amplayer.navidrome.core.source.PluginPlaylistDetail
import com.amplayer.navidrome.core.source.PluginRateLimitInspector
import com.amplayer.navidrome.core.source.PluginRateLimitSnapshot
import com.amplayer.navidrome.core.source.PluginRequestPolicy
import com.amplayer.navidrome.core.source.PluginSourceException
import com.amplayer.navidrome.core.source.PluginUserPlaylistsPage
import com.amplayer.navidrome.core.source.ResolvedStreamMedia
import com.amplayer.navidrome.core.source.SourceCapabilities
import com.amplayer.navidrome.core.source.SourceRegistry
import com.amplayer.navidrome.core.subsonic.ServerRepository
import com.amplayer.navidrome.core.subsonic.SubsonicApiClient
import com.amplayer.navidrome.local.LocalFolderScanSummary
import com.amplayer.navidrome.local.LocalFolderStats
import com.amplayer.navidrome.ui.LibraryBrowseViewModel
import com.amplayer.navidrome.ui.LocalFolderSessionBridge
import com.amplayer.navidrome.ui.ServerSessionCoordinator
import java.lang.reflect.Proxy
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PluginPlaylistMutationServiceTest {

    private val pluginServerId = ServerId.forPlugin("testsrc")
    private val backgroundPluginServerId = ServerId.forPlugin("bgsrc")

    private fun song(id: String, serverId: ServerId = pluginServerId): Song =
        Song(id = id, serverId = serverId, title = "Track $id", displayArtist = "Artist")

    private fun playlist(id: String, serverId: ServerId = pluginServerId, name: String = "Mix"): Playlist =
        Playlist(id = id, serverId = serverId, name = name, songCount = 0)

    private fun fakePluginManager(
        vararg plugins: InstalledPlugin,
    ): PluginManager {
        val state = MutableStateFlow(plugins.toList().toImmutableList())
        return Proxy.newProxyInstance(
            PluginManager::class.java.classLoader,
            arrayOf(PluginManager::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "getInstalledPlugins" -> state
                "getAuthRevision" -> MutableStateFlow(1L)
                "onActiveSourceSwitched" -> Unit
                "toString" -> "FakePluginManager"
                else -> throw UnsupportedOperationException("Unexpected PluginManager.${method.name}")
            }
        } as PluginManager
    }

    private fun fakeRegistry(vararg sources: MusicSource): SourceRegistry {
        val byId = sources.associateBy { it.serverId }
        val flow = MutableStateFlow(sources.toList().toImmutableList())
        return object : SourceRegistry {
            override val sources: StateFlow<ImmutableList<MusicSource>> = flow
            override fun getSource(serverId: ServerId): MusicSource? = byId[serverId]
            override fun onActiveSourceSwitched(nextServerId: ServerId?) = Unit
        }
    }

    @Test
    fun createPlaylistSplitsBatchesByRequestPolicyAndDeduplicatesTracks() = runTest {
        val recordedBatches = mutableListOf<List<String>>()
        val source = FakePluginSource(
            serverId = pluginServerId,
            onCreate = { req -> Result.success(playlist("pl-new", name = req.title)) },
            onAdd = { _, batch ->
                recordedBatches += batch.map(Song::id)
                Result.success(Unit)
            },
        )
        val installed = InstalledPlugin(
            pluginId = "testsrc",
            serverId = pluginServerId,
            name = "Test Plugin",
            capabilities = SourceCapabilities.PLUGIN_DEFAULT.copy(
                supportsPlaylistCreate = true,
                supportsPlaylistEditTracks = true,
            ),
            requestPolicy = PluginRequestPolicy(maxPlaylistBatchSize = 2),
        )
        val service = PluginPlaylistMutationService(fakeRegistry(source), fakePluginManager(installed))

        val outcome = service.createPlaylistWithSongs(
            serverId = pluginServerId,
            title = "Roadtrip",
            songs = listOf(song("s1"), song("s2"), song("s1"), song("s3"), song("s4"), song("s5")),
        )

        assertTrue(outcome.isFullSuccess)
        assertEquals("pl-new", outcome.createdPlaylistId)
        assertEquals(listOf(listOf("s1", "s2"), listOf("s3", "s4"), listOf("s5")), recordedBatches)
        assertEquals(listOf("s1", "s2", "s3", "s4", "s5"), outcome.addedSongIds)
        assertEquals(listOf("s1"), outcome.skippedSongIds)
        assertTrue(outcome.failedSongIds.isEmpty())
        assertTrue(outcome.unverifiedSongIds.isEmpty())
    }

    @Test
    fun createPlaylistUsesDefaultBatchSizeOf25WhenPolicyNotCustomized() = runTest {
        val recordedBatchSizes = mutableListOf<Int>()
        val source = FakePluginSource(
            serverId = backgroundPluginServerId,
            onCreate = { req -> Result.success(playlist("pl-bg", backgroundPluginServerId, req.title)) },
            onAdd = { _, batch ->
                recordedBatchSizes += batch.size
                Result.success(Unit)
            },
        )
        val service = PluginPlaylistMutationService(fakeRegistry(source), pluginManager = null)
        val tracks = (1..30).map { song("s-$it", backgroundPluginServerId) }

        val outcome = service.createPlaylistWithSongs(
            serverId = backgroundPluginServerId,
            title = "Background 30",
            songs = tracks,
        )

        assertTrue(outcome.isFullSuccess)
        assertEquals("pl-bg", outcome.createdPlaylistId)
        assertEquals(listOf(25, 5), recordedBatchSizes)
        assertEquals(30, outcome.addedSongIds.size)
    }

    @Test
    fun partialRateLimitFailurePreservesCreatedPlaylistIdAndExactSongBuckets() = runTest {
        var batchAttempt = 0
        val createdNotified = mutableListOf<String>()
        val source = FakePluginSource(
            serverId = pluginServerId,
            onCreate = { req -> Result.success(playlist("pl-keep", name = req.title)) },
            onAdd = { _, _ ->
                batchAttempt++
                if (batchAttempt == 2) {
                    Result.failure(
                        PluginSourceException(
                            code = PluginErrorCode.RATE_LIMITED,
                            message = "Too many requests",
                            httpStatus = 429,
                            retryAfterMs = 15_000L,
                        ),
                    )
                } else {
                    Result.success(Unit)
                }
            },
        )
        val installed = InstalledPlugin(
            pluginId = "testsrc",
            serverId = pluginServerId,
            name = "Test Plugin",
            requestPolicy = PluginRequestPolicy(maxPlaylistBatchSize = 2),
        )
        val service = PluginPlaylistMutationService(fakeRegistry(source), fakePluginManager(installed))

        val outcome = service.createPlaylistWithSongs(
            serverId = pluginServerId,
            title = "Partial Mix",
            songs = listOf(song("s1"), song("s2"), song("s3"), song("s4"), song("s5")),
            onPlaylistCreated = { createdNotified += it.id },
        )

        assertEquals("pl-keep", outcome.createdPlaylistId)
        assertEquals(listOf("pl-keep"), createdNotified)
        assertEquals(listOf("s1", "s2"), outcome.addedSongIds)
        assertEquals(listOf("s3", "s4", "s5"), outcome.failedSongIds)
        assertTrue(outcome.unverifiedSongIds.isEmpty())
        val err = outcome.failure as? PluginSourceException
        assertNotNull(err)
        assertEquals(PluginErrorCode.RATE_LIMITED, err?.code)
        assertEquals(15_000L, err?.retryAfterMs)
    }

    @Test
    fun timeoutDuringBatchMarksInFlightBatchUnverifiedAndUnsentBatchesFailed() = runTest {
        var batchAttempt = 0
        val source = FakePluginSource(
            serverId = pluginServerId,
            onCreate = { req -> Result.success(playlist("pl-timeout", name = req.title)) },
            onAdd = { _, _ ->
                batchAttempt++
                if (batchAttempt == 2) {
                    Result.failure(PluginSourceException(code = PluginErrorCode.TIMEOUT, message = "Read timed out"))
                } else {
                    Result.success(Unit)
                }
            },
        )
        val installed = InstalledPlugin(
            pluginId = "testsrc",
            serverId = pluginServerId,
            name = "Test Plugin",
            requestPolicy = PluginRequestPolicy(maxPlaylistBatchSize = 2),
        )
        val service = PluginPlaylistMutationService(fakeRegistry(source), fakePluginManager(installed))

        val outcome = service.createPlaylistWithSongs(
            serverId = pluginServerId,
            title = "Timeout Mix",
            songs = listOf(song("s1"), song("s2"), song("s3"), song("s4"), song("s5")),
        )

        assertEquals("pl-timeout", outcome.createdPlaylistId)
        assertEquals(listOf("s1", "s2"), outcome.addedSongIds)
        assertEquals(listOf("s3", "s4"), outcome.unverifiedSongIds)
        assertEquals(listOf("s5"), outcome.failedSongIds)
    }

    @Test
    fun addSongsSkipsExistingMembersAndUpdatesCacheAcrossCalls() = runTest {
        val addedBatches = mutableListOf<List<String>>()
        val target = playlist("pl-existing")
        val source = FakePluginSource(
            serverId = pluginServerId,
            onPlaylistDetail = { pl, _ ->
                Result.success(
                    PluginPlaylistDetail(
                        playlist = pl.copy(songCount = 2),
                        page = PluginCatalogPage(items = persistentListOf(song("s1"), song("s2")), page = 1, isEnd = true),
                        songsIsEnd = true,
                    ),
                )
            },
            onAdd = { _, batch ->
                addedBatches += batch.map(Song::id)
                Result.success(Unit)
            },
        )
        val service = PluginPlaylistMutationService(fakeRegistry(source))

        val first = service.addSongsToPlaylist(
            serverId = pluginServerId,
            playlist = target,
            songs = listOf(song("s1"), song("s3"), song("s3"), song("s4")),
        )
        assertTrue(first.isFullSuccess)
        assertEquals(listOf("s3", "s4"), first.addedSongIds)
        assertEquals(listOf("s3", "s1"), first.skippedSongIds)
        assertEquals(listOf(listOf("s3", "s4")), addedBatches)

        // Second call hits member cache and skips s3/s4 without another remote add
        val second = service.addSongsToPlaylist(
            serverId = pluginServerId,
            playlist = target,
            songs = listOf(song("s3"), song("s4")),
        )
        assertTrue(second.isFullSuccess)
        assertTrue(second.addedSongIds.isEmpty())
        assertEquals(listOf("s3", "s4"), second.skippedSongIds)
        assertEquals(1, addedBatches.size)
    }

    @Test
    fun catalogMutationCoordinatorSkipsRemoteRefreshWhilePluginIsCoolingDown() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val detailCalls = AtomicInteger(0)
        val userPlaylistCalls = AtomicInteger(0)
        var coolingDown = false
        val inspector = object : PluginRateLimitInspector {
            override fun isCoolingDown(pluginId: String, endpointKey: String?): Boolean =
                coolingDown && pluginId == "testsrc"

            override fun rateLimitSnapshot(pluginId: String, endpointKey: String?): PluginRateLimitSnapshot =
                PluginRateLimitSnapshot(
                    pluginId = pluginId,
                    isCoolingDown = coolingDown && pluginId == "testsrc",
                    remainingCooldownMs = if (coolingDown) 30_000L else 0L,
                    unknownRecovery = false,
                )
        }
        val target = playlist("pl-cool", name = "Cooldown Mix").copy(songCount = 2)
        val source = FakePluginSource(
            serverId = pluginServerId,
            onPlaylistDetail = { pl, _ ->
                detailCalls.incrementAndGet()
                Result.success(
                    PluginPlaylistDetail(
                        playlist = pl.copy(songCount = 2),
                        page = PluginCatalogPage(items = persistentListOf(song("s1"), song("s2")), page = 1, isEnd = true),
                        songsIsEnd = true,
                    ),
                )
            },
            onUserPlaylists = {
                userPlaylistCalls.incrementAndGet()
                Result.success(PluginUserPlaylistsPage(created = persistentListOf(target), page = 1, isEnd = true))
            },
        )
        val pluginConfig = ServerConfig(
            id = pluginServerId,
            name = "Test Plugin",
            kind = ServerKind.PLUGIN,
        )
        val installed = InstalledPlugin(
            pluginId = "testsrc",
            serverId = pluginServerId,
            name = "Test Plugin",
            capabilities = source.capabilities,
            authState = PluginAuthState(loggedIn = true, account = PluginAccountInfo(id = "u1")),
        )
        val vmScope = CoroutineScope(SupervisorJob() + dispatcher)
        try {
            val vm = createBrowseViewModel(
                server = pluginConfig,
                source = source,
                pluginManager = fakePluginManager(installed),
                rateLimitInspector = inspector,
                scope = vmScope,
            )
            advanceUntilIdle()

            val routeState = vm.observePlaylistRouteState(pluginServerId, target.id)
            vmScope.launch { routeState.collect {} }
            advanceUntilIdle()
            vm.openPlaylist(target)
            advanceUntilIdle()
            assertEquals(2, routeState.value.detail?.songs?.size)
            val detailCallsBefore = detailCalls.get()
            val playlistCallsBefore = userPlaylistCalls.get()

            // Enter cooldown: local optimistic removal MUST apply, remote forced refreshes MUST be skipped
            coolingDown = true
            vm.onPluginPlaylistTracksMutated(pluginServerId, target.id, removedSongId = "s1")
            advanceUntilIdle()
            assertEquals(1, routeState.value.detail?.songs?.size)
            assertEquals(detailCallsBefore, detailCalls.get())
            assertEquals(playlistCallsBefore, userPlaylistCalls.get())

            // Exit cooldown: normal forced refresh executes
            coolingDown = false
            vm.onPluginPlaylistTracksMutated(pluginServerId, target.id, removedSongId = "s2")
            advanceUntilIdle()
            assertTrue(detailCalls.get() > detailCallsBefore)
        } finally {
            vmScope.cancel()
        }
    }

    private fun createBrowseViewModel(
        server: ServerConfig,
        source: MusicSource,
        pluginManager: PluginManager,
        rateLimitInspector: PluginRateLimitInspector,
        scope: CoroutineScope,
    ): LibraryBrowseViewModel {
        val serverRepo = object : ServerRepository {
            override val servers: Flow<ImmutableList<ServerConfig>> = MutableStateFlow(persistentListOf(server))
            override val activeServer: Flow<ServerConfig?> = MutableStateFlow(server)
            override suspend fun saveLocalFolderServer(name: String, folderUri: String, existingId: ServerId?) =
                Result.failure<ServerConfig>(UnsupportedOperationException())
            override suspend fun setActiveServer(serverId: ServerId) = Unit
            override suspend fun deleteServer(serverId: ServerId) = Unit
            override suspend fun updateMusicFolder(serverId: ServerId, folderId: String?) = Unit
            override suspend fun getDecryptedSecret(serverId: ServerId): String? = null
        }
        val subsonicClient = noopProxy<SubsonicApiClient>()
        val libraryRepo = noopProxy<LibraryRepository>()
        val persistenceRepo = noopProxy<PlaybackPersistenceRepository>()
        val playbackFlow = MutableStateFlow(PlaybackUiState())
        val playbackController = Proxy.newProxyInstance(
            PlaybackController::class.java.classLoader,
            arrayOf(PlaybackController::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "getPlaybackState" -> playbackFlow
                "getPodcastResumeCheckpoints" -> emptyFlow<Any>()
                else -> null
            }
        } as PlaybackController
        val localBridge = object : LocalFolderSessionBridge {
            override fun observeFolderStats(serverId: ServerId): Flow<List<LocalFolderStats>> = flowOf(emptyList())
            override suspend fun scanFolder(server: ServerConfig, force: Boolean) =
                Result.failure<LocalFolderScanSummary>(UnsupportedOperationException())
            override fun startWatching(server: ServerConfig, onLibraryUpdated: suspend (LocalFolderScanSummary) -> Unit) = Unit
            override fun stopWatching() = Unit
            override fun clearServerCache(serverId: ServerId) = Unit
            override fun releasePersistableReadPermission(folderUriOrManifest: String) = Unit
            override fun releaseSingleFolderPermission(folderUri: String) = Unit
        }
        val sessionCoordinator = ServerSessionCoordinator(
            disconnectAllConnections = {},
            stopLocalWatching = {},
            currentPlaybackServerId = { null },
            stopAndClearPlaybackQueue = {},
        )
        return LibraryBrowseViewModel(
            serverRepository = serverRepo,
            subsonicApiClient = subsonicClient,
            libraryRepository = libraryRepo,
            playbackPersistenceRepository = persistenceRepo,
            playbackController = playbackController,
            localFolderLibraryManager = localBridge,
            sessionCoordinator = sessionCoordinator,
            scopeOverride = scope,
            sourceRegistry = fakeRegistry(source),
            pluginManager = pluginManager,
            rateLimitInspector = rateLimitInspector,
        )
    }

    private inline fun <reified T : Any> noopProxy(): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, _ ->
            when (method.returnType) {
                Flow::class.java -> emptyFlow<Any>()
                Boolean::class.javaPrimitiveType, Boolean::class.java -> false
                Int::class.javaPrimitiveType, Int::class.java -> 0
                Long::class.javaPrimitiveType, Long::class.java -> 0L
                else -> null
            }
        } as T

    private class FakePluginSource(
        override val serverId: ServerId,
        private val onCreate: suspend (PluginPlaylistCreateRequest) -> Result<Playlist> = {
            Result.failure(UnsupportedOperationException())
        },
        private val onAdd: suspend (Playlist, List<Song>) -> Result<Unit> = { _, _ -> Result.success(Unit) },
        private val onRemove: suspend (Playlist, List<Song>) -> Result<Unit> = { _, _ -> Result.success(Unit) },
        private val onPlaylistDetail: suspend (Playlist, Int) -> Result<PluginPlaylistDetail> = { pl, _ ->
            Result.success(PluginPlaylistDetail(playlist = pl, page = PluginCatalogPage(isEnd = true), songsIsEnd = true))
        },
        private val onUserPlaylists: suspend (Int) -> Result<PluginUserPlaylistsPage> = {
            Result.success(PluginUserPlaylistsPage(page = it, isEnd = true))
        },
    ) : MusicSource {
        override val displayName: String = "Fake Plugin"
        override val capabilities: SourceCapabilities = SourceCapabilities.PLUGIN_DEFAULT.copy(
            supportsUserAuth = true,
            supportsUserPlaylists = true,
            supportsPlaylistCreate = true,
            supportsPlaylistEditTracks = true,
        )

        override suspend fun resolveStream(song: Song, qualityTier: AudioQualityTier, forceRefresh: Boolean): ResolvedStreamMedia? = null
        override suspend fun createPlaylist(request: PluginPlaylistCreateRequest): Result<Playlist> = onCreate(request)
        override suspend fun addSongsToPlaylist(playlist: Playlist, songs: List<Song>): Result<Unit> = onAdd(playlist, songs)
        override suspend fun removeSongsFromPlaylist(playlist: Playlist, songs: List<Song>): Result<Unit> = onRemove(playlist, songs)
        override suspend fun getPlaylistDetail(playlist: Playlist, page: Int): Result<PluginPlaylistDetail> = onPlaylistDetail(playlist, page)
        override suspend fun getUserPlaylists(page: Int): Result<PluginUserPlaylistsPage> = onUserPlaylists(page)
    }
}
