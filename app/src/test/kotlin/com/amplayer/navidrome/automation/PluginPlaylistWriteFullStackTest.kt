package com.amplayer.navidrome.automation

import com.amplayer.navidrome.automation.agent.AppAgentPlaylistBackend
import com.amplayer.navidrome.core.automation.agent.AgentMutationLedgerStore
import com.amplayer.navidrome.core.automation.agent.AgentPlaylistMutationStatus
import com.amplayer.navidrome.core.automation.agent.AgentPlaylistToolContributors
import com.amplayer.navidrome.core.automation.agent.AgentPlaylistToolNames
import com.amplayer.navidrome.core.automation.agent.AgentPluginToolDispatcher
import com.amplayer.navidrome.core.automation.agent.AgentToolErrorCodes
import com.amplayer.navidrome.core.automation.agent.AgentToolResultDto
import com.amplayer.navidrome.core.automation.agent.SourcePayloadSessionCache
import com.amplayer.navidrome.core.automation.navigation.UiAutomationEngine
import com.amplayer.navidrome.core.automation.protocol.AutomationJson
import com.amplayer.navidrome.core.automation.protocol.AutomationRequestRegistry
import com.amplayer.navidrome.core.automation.registry.ToolRegistry
import com.amplayer.navidrome.core.automation.session.AdbAutomationScope
import com.amplayer.navidrome.core.automation.session.AdbAutomationSessionManager
import com.amplayer.navidrome.core.automation.session.AutomationLifecycleGuard
import com.amplayer.navidrome.core.automation.session.MonotonicClock
import com.amplayer.navidrome.core.automation.session.PlaylistScopeGrantKey
import com.amplayer.navidrome.core.automation.session.PlaylistScopePermissions
import com.amplayer.navidrome.core.automation.transport.DebugToolInvokeHandler
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.ServerKind
import com.amplayer.navidrome.core.model.Song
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
import com.amplayer.navidrome.core.source.PluginSearchResult
import com.amplayer.navidrome.core.source.PluginSearchType
import com.amplayer.navidrome.core.source.PluginSourceException
import com.amplayer.navidrome.core.source.PluginUserPlaylistsPage
import com.amplayer.navidrome.core.source.ResolvedStreamMedia
import com.amplayer.navidrome.core.source.SourceCapabilities
import com.amplayer.navidrome.core.source.SourceRegistry
import com.amplayer.navidrome.core.subsonic.ServerRepository
import com.amplayer.navidrome.ui.ServerSessionCoordinator
import com.amplayer.navidrome.ui.playlists.PluginPlaylistMutationService
import java.io.File
import java.lang.reflect.Proxy
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class PluginPlaylistWriteFullStackTest {

    private val pluginId = "synth_music"
    private val serverId = ServerId.forPlugin(pluginId)
    private val accountRef = "synth-acct-42"

    private lateinit var tempDir: File
    private lateinit var ledgerFile: File

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("playlist-fullstack-test").toFile()
        ledgerFile = File(tempDir, AgentMutationLedgerStore.FILE_NAME)
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    @Test
    fun `full stack handles create partial rate-limit cooldown and post-restart unverified recovery`() = runTest {
        var coolingDown = false
        val createCalls = AtomicInteger(0)
        val addBatchCalls = AtomicInteger(0)
        var failSecondBatchWith429 = false
        var failCreateWithTimeout = false

        val catalogSongs = (1..5).map { idx ->
            Song(
                id = "s$idx",
                serverId = serverId,
                title = "Synthetic Track $idx",
                displayArtist = "Synth Artist",
                sourcePayloadJson = """{"opaque":"tok-$idx"}""",
            )
        }

        val source = SyntheticPlaylistPluginSource(
            serverId = serverId,
            onSearch = { query, type, page ->
                Result.success(
                    PluginSearchResult(
                        query = query,
                        type = type,
                        songs = catalogSongs.toImmutableList(),
                        page = page,
                        isEnd = true,
                    ),
                )
            },
            onCreate = { req ->
                val count = createCalls.incrementAndGet()
                if (failCreateWithTimeout) {
                    Result.failure(
                        PluginSourceException(
                            code = PluginErrorCode.TIMEOUT,
                            message = "Upstream read timed out after create request sent",
                        ),
                    )
                } else {
                    Result.success(Playlist(id = "pl-$count", serverId = serverId, name = req.title, songCount = 0))
                }
            },
            onAdd = { _, _ ->
                val attempt = addBatchCalls.incrementAndGet()
                if (failSecondBatchWith429 && attempt == 2) {
                    coolingDown = true
                    Result.failure(
                        PluginSourceException(
                            code = PluginErrorCode.RATE_LIMITED,
                            message = "Upstream 429 rate limit",
                            httpStatus = 429,
                            retryAfterMs = 20_000L,
                        ),
                    )
                } else {
                    Result.success(Unit)
                }
            },
        )
        val installed = InstalledPlugin(
            pluginId = pluginId,
            serverId = serverId,
            name = "Synthetic Music",
            capabilities = source.capabilities,
            requestPolicy = PluginRequestPolicy(maxPlaylistBatchSize = 2),
            authState = PluginAuthState(loggedIn = true, account = PluginAccountInfo(id = accountRef)),
        )
        val rateLimitInspector = object : PluginRateLimitInspector {
            override fun isCoolingDown(pluginId: String, endpointKey: String?): Boolean =
                coolingDown && pluginId == this@PluginPlaylistWriteFullStackTest.pluginId

            override fun rateLimitSnapshot(pluginId: String, endpointKey: String?): PluginRateLimitSnapshot =
                PluginRateLimitSnapshot(
                    pluginId = pluginId,
                    isCoolingDown = coolingDown && pluginId == this@PluginPlaylistWriteFullStackTest.pluginId,
                    remainingCooldownMs = if (coolingDown) 20_000L else 0L,
                    unknownRecovery = false,
                    reason = if (coolingDown) "429_cooldown" else null,
                )
        }

        val stack = buildStack(source, installed, rateLimitInspector)

        // 1. Search caches opaque track refs in host memory.
        val searchRes = stack.dispatcher.invoke(
            toolName = AgentPlaylistToolNames.SEARCH_CATALOG,
            requestId = "req-search-1",
            arguments = mapOf("serverId" to serverId.value, "accountRef" to accountRef, "query" to "Synthetic"),
        )
        assertTrue(searchRes.ok)

        // 2. Partial failure on batch 2 (429 rate limit) preserves createdPlaylistId + exact buckets.
        failSecondBatchWith429 = true
        val partialRes = stack.dispatcher.invoke(
            toolName = AgentPlaylistToolNames.CREATE_PLAYLIST,
            requestId = "req-partial-1",
            arguments = mapOf(
                "serverId" to serverId.value,
                "accountRef" to accountRef,
                "name" to "Partial Night Mix",
                "songIds" to """["s1","s2","s3","s4","s5"]""",
                "openAfterWrite" to "false",
            ),
        )
        assertFalse(partialRes.ok)
        assertEquals(AgentPlaylistMutationStatus.PARTIAL, partialRes.mutationStatus)
        assertEquals("pl-1", partialRes.playlistId)
        assertEquals(listOf("s1", "s2"), partialRes.addedSongIds)
        assertEquals(listOf("s3", "s4", "s5"), partialRes.failedSongIds)
        assertEquals(20_000L, partialRes.retryAfterMs)

        // 3. While PluginRateLimitInspector reports cooldown, new writes fail fast with ZERO network calls.
        val createsBeforeCooldown = createCalls.get()
        val cooldownBlocked = stack.dispatcher.invoke(
            toolName = AgentPlaylistToolNames.CREATE_PLAYLIST,
            requestId = "req-cooldown-1",
            arguments = mapOf(
                "serverId" to serverId.value,
                "accountRef" to accountRef,
                "name" to "Blocked During Cooldown",
                "songIds" to """["s1"]""",
                "openAfterWrite" to "false",
            ),
        )
        assertFalse(cooldownBlocked.ok)
        assertEquals(AgentToolErrorCodes.RATE_LIMITED, cooldownBlocked.errorCode)
        assertEquals(createsBeforeCooldown, createCalls.get())

        // 4. Simulate write timeout leaving an unverified transaction in the persisted ledger.
        coolingDown = false
        failSecondBatchWith429 = false
        failCreateWithTimeout = true
        val timedOutRes = stack.dispatcher.invoke(
            toolName = AgentPlaylistToolNames.CREATE_PLAYLIST,
            requestId = "req-crash-1",
            arguments = mapOf(
                "serverId" to serverId.value,
                "accountRef" to accountRef,
                "name" to "Crash Recovery Mix",
                "songIds" to """["s1","s2"]""",
                "openAfterWrite" to "false",
            ),
        )
        assertFalse(timedOutRes.ok)
        assertEquals(AgentPlaylistMutationStatus.UNVERIFIED, timedOutRes.mutationStatus)
        val createsAtCrash = createCalls.get()

        // 5. Cold restart: brand-new ledgerStore + dispatcher reading the same ledgerFile.
        failCreateWithTimeout = false
        val restarted = buildStack(source, installed, rateLimitInspector)
        // Local-only /v1/result/<requestId> readback surfaces UNVERIFIED with zero upstream network calls.
        val localReadback = restarted.toolInvokeHandler.lookupLedgerResult("req-crash-1")
        assertTrue(localReadback != null && localReadback.ok)
        val readbackDto = AutomationJson.decodeFromString<AgentToolResultDto>(localReadback!!.json)
        assertEquals(AgentPlaylistMutationStatus.UNVERIFIED, readbackDto.mutationStatus)
        assertEquals(createsAtCrash, createCalls.get())

        // Retrying the crashed requestId after restart returns UNVERIFIED without duplicating creation.
        val retryAfterRestart = restarted.dispatcher.invoke(
            toolName = AgentPlaylistToolNames.CREATE_PLAYLIST,
            requestId = "req-crash-1",
            arguments = mapOf(
                "serverId" to serverId.value,
                "accountRef" to accountRef,
                "name" to "Crash Recovery Mix",
                "songIds" to """["s1","s2"]""",
                "openAfterWrite" to "false",
            ),
        )
        assertFalse(retryAfterRestart.ok)
        assertEquals(AgentPlaylistMutationStatus.UNVERIFIED, retryAfterRestart.mutationStatus)
        assertEquals(AgentToolErrorCodes.UNVERIFIED_MUTATION, retryAfterRestart.errorCode)
        assertEquals(createsAtCrash, createCalls.get())
    }

    private data class FullStackFixture(
        val dispatcher: AgentPluginToolDispatcher,
        val toolInvokeHandler: DebugToolInvokeHandler,
    )

    private fun buildStack(
        source: MusicSource,
        installed: InstalledPlugin,
        rateLimitInspector: PluginRateLimitInspector,
    ): FullStackFixture {
        val clock = MonotonicClock { 20_000L }
        val sessionManager = AdbAutomationSessionManager(clock)
        sessionManager.startSession(
            setOf(
                AdbAutomationScope.PLAYLIST_READ,
                AdbAutomationScope.PLAYLIST_WRITE,
                AdbAutomationScope.UI_READ_NAV,
            ),
        )
        sessionManager.grantPlaylistScope(
            PlaylistScopeGrantKey(serverId.value, accountRef),
            PlaylistScopePermissions(canRead = true, canWrite = true, canNavigateAfterWrite = false),
        )
        val guard = AutomationLifecycleGuard(sessionManager, clock).apply {
            onForegroundChanged(true)
            onWindowFocusChanged(true)
        }
        val requestRegistry = AutomationRequestRegistry.createForTesting(clock, sessionManager)
        val payloadCache = SourcePayloadSessionCache(sessionManager)
        val ledgerStore = AgentMutationLedgerStore(ledgerFile)
        val sourceRegistry = object : SourceRegistry {
            override val sources: StateFlow<ImmutableList<MusicSource>> = MutableStateFlow(persistentListOf(source))
            override fun getSource(serverId: ServerId): MusicSource? = if (serverId == source.serverId) source else null
            override fun onActiveSourceSwitched(nextServerId: ServerId?) = Unit
        }
        val pluginManager = Proxy.newProxyInstance(
            PluginManager::class.java.classLoader,
            arrayOf(PluginManager::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "getInstalledPlugins" -> MutableStateFlow(persistentListOf(installed))
                "getAuthRevision" -> MutableStateFlow(1L)
                "onActiveSourceSwitched" -> Unit
                else -> throw UnsupportedOperationException("Unexpected PluginManager.${method.name}")
            }
        } as PluginManager
        val mutationService = PluginPlaylistMutationService(sourceRegistry, pluginManager)
        val serverConfig = ServerConfig(id = serverId, name = "Synthetic Music", kind = ServerKind.PLUGIN)
        val serverRepo = object : ServerRepository {
            override val servers: Flow<ImmutableList<ServerConfig>> = MutableStateFlow(persistentListOf(serverConfig))
            override val activeServer: Flow<ServerConfig?> = MutableStateFlow(serverConfig)
            override suspend fun saveLocalFolderServer(name: String, folderUri: String, existingId: ServerId?) =
                Result.failure<ServerConfig>(UnsupportedOperationException())
            override suspend fun setActiveServer(serverId: ServerId) = Unit
            override suspend fun deleteServer(serverId: ServerId) = Unit
            override suspend fun updateMusicFolder(serverId: ServerId, folderId: String?) = Unit
            override suspend fun getDecryptedSecret(serverId: ServerId): String? = null
        }
        val sessionCoordinator = ServerSessionCoordinator(
            disconnectAllConnections = {},
            stopLocalWatching = {},
            currentPlaybackServerId = { null },
            stopAndClearPlaybackQueue = {},
        )
        val uiEngine = UiAutomationEngine.createForTesting(sessionManager, guard, requestRegistry, null, clock)
        val backend = AppAgentPlaylistBackend(
            sourceRegistry = sourceRegistry,
            pluginManager = pluginManager,
            rateLimitInspector = rateLimitInspector,
            mutationService = mutationService,
            serverRepository = serverRepo,
            sessionCoordinator = sessionCoordinator,
            lifecycleGuard = guard,
            hostBridge = null,
            uiAutomationEngine = uiEngine,
        )
        val dispatcher = AgentPluginToolDispatcher.createForTesting(
            sessionManager = sessionManager,
            lifecycleGuard = guard,
            payloadCache = payloadCache,
            ledgerStore = ledgerStore,
            backend = backend,
        )
        val toolRegistry = ToolRegistry.createForTesting(AgentPlaylistToolContributors.createAll(dispatcher))
        val invokeHandler = DebugToolInvokeHandler(toolRegistry, requestRegistry, guard, ledgerStore)
        return FullStackFixture(dispatcher, invokeHandler)
    }

    private class SyntheticPlaylistPluginSource(
        override val serverId: ServerId,
        private val onSearch: suspend (String, PluginSearchType, Int) -> Result<PluginSearchResult>,
        private val onCreate: suspend (PluginPlaylistCreateRequest) -> Result<Playlist>,
        private val onAdd: suspend (Playlist, List<Song>) -> Result<Unit>,
    ) : MusicSource {
        override val displayName: String = "Synthetic Music"
        override val capabilities: SourceCapabilities = SourceCapabilities.PLUGIN_DEFAULT.copy(
            supportsSearch = true,
            supportsUserAuth = true,
            supportsUserPlaylists = true,
            supportsPlaylistCreate = true,
            supportsPlaylistEditTracks = true,
        )

        override suspend fun resolveStream(song: Song, qualityTier: AudioQualityTier, forceRefresh: Boolean): ResolvedStreamMedia? = null
        override suspend fun search(query: String, type: PluginSearchType, page: Int): Result<PluginSearchResult> = onSearch(query, type, page)
        override suspend fun createPlaylist(request: PluginPlaylistCreateRequest): Result<Playlist> = onCreate(request)
        override suspend fun addSongsToPlaylist(playlist: Playlist, songs: List<Song>): Result<Unit> = onAdd(playlist, songs)
        override suspend fun getPlaylistDetail(playlist: Playlist, page: Int): Result<PluginPlaylistDetail> =
            Result.success(PluginPlaylistDetail(playlist, PluginCatalogPage(isEnd = true), songsIsEnd = true))
        override suspend fun getUserPlaylists(page: Int): Result<PluginUserPlaylistsPage> =
            Result.success(PluginUserPlaylistsPage(page = page, isEnd = true))
    }
}
