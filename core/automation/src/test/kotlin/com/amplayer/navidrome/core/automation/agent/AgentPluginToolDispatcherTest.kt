package com.amplayer.navidrome.core.automation.agent

import com.amplayer.navidrome.core.automation.navigation.UiAutomationEngine
import com.amplayer.navidrome.core.automation.protocol.AutomationErrorCodes
import com.amplayer.navidrome.core.automation.protocol.AutomationJson
import com.amplayer.navidrome.core.automation.protocol.AutomationRequestRegistry
import com.amplayer.navidrome.core.automation.protocol.CapabilitiesResponse
import com.amplayer.navidrome.core.automation.registry.ToolRegistry
import com.amplayer.navidrome.core.automation.registry.ToolSideEffectLevel
import com.amplayer.navidrome.core.automation.registry.ToolsCatalogResponse
import com.amplayer.navidrome.core.automation.session.AdbAutomationScope
import com.amplayer.navidrome.core.automation.session.AdbAutomationSessionManager
import com.amplayer.navidrome.core.automation.session.AutomationLifecycleGuard
import com.amplayer.navidrome.core.automation.session.MonotonicClock
import com.amplayer.navidrome.core.automation.session.PlaylistScopeGrantKey
import com.amplayer.navidrome.core.automation.session.PlaylistScopePermissions
import com.amplayer.navidrome.core.automation.spi.UiActionExecutionOutcome
import com.amplayer.navidrome.core.automation.spi.UiAutomationHostBridge
import com.amplayer.navidrome.core.automation.spi.UiChildrenPage
import com.amplayer.navidrome.core.automation.spi.UiHostSnapshot
import com.amplayer.navidrome.core.automation.spi.UiStepExecutionOutcome
import com.amplayer.navidrome.core.automation.spi.UiTargetInspection
import com.amplayer.navidrome.core.automation.transport.DebugNavigationRouteHandler
import com.amplayer.navidrome.core.automation.transport.DebugProviderDispatcher
import com.amplayer.navidrome.core.automation.transport.DebugToolInvokeHandler
import java.io.File
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AgentPluginToolDispatcherTest {

    @get:Rule
    val tempFolder: TemporaryFolder = TemporaryFolder()

    private class FakeClock(var nowMs: Long = 10_000L) : MonotonicClock {
        override fun elapsedRealtimeMillis(): Long = nowMs
    }

    private class FakeHostBridge(var snapshot: UiHostSnapshot = UiHostSnapshot()) : UiAutomationHostBridge {
        override fun currentSnapshot(): UiHostSnapshot = snapshot
        override fun listVisibleElements() = emptyList<com.amplayer.navidrome.core.automation.navigation.UiVisibleElement>()
        override suspend fun listChildren(parentId: String, params: Map<String, String>) = UiChildrenPage()
        override suspend fun executeStep(step: com.amplayer.navidrome.core.automation.navigation.UiNavStepSpec) = UiStepExecutionOutcome(ok = true)
        override suspend fun waitForSettled(timeoutMs: Long): Boolean = true
        override suspend fun inspectTarget(targetId: String, params: Map<String, String>) = UiTargetInspection()
        override suspend fun executeAction(targetId: String, action: String, params: Map<String, String>) = UiActionExecutionOutcome(ok = true)
    }

    private class FakeAgentPlaylistBackend : AgentPlaylistBackend {
        val sources = mutableListOf(
            AgentSourceSummary(
                serverId = "plugin:music",
                name = "Community Music",
                sourceKind = "plugin",
                pluginId = "community.music",
                accountRef = "acct-1",
                isLoggedIn = true,
                isActive = true,
                canSearch = true,
                canListPlaylists = true,
                canGetPlaylistTracks = true,
                canCreatePlaylist = true,
                canModifyPlaylistTracks = true,
            ),
            AgentSourceSummary(
                serverId = "plugin:readonly",
                name = "Read Only Plugin",
                sourceKind = "plugin",
                pluginId = "community.ro",
                accountRef = "acct-ro",
                isLoggedIn = true,
                isActive = false,
                canSearch = true,
                canListPlaylists = true,
                canGetPlaylistTracks = true,
                canCreatePlaylist = false,
                canModifyPlaylistTracks = false,
            ),
        )
        val activeAccounts = mutableMapOf("plugin:music" to "acct-1", "plugin:readonly" to "acct-ro")
        val rateLimits = mutableMapOf<String, AgentRateLimitState>()
        val searchTracks = mutableListOf(
            AgentResolvedTrack(
                songId = "song-1",
                serverId = "plugin:music",
                accountRef = "acct-1",
                title = "Midnight City",
                artist = "Synthwave",
                album = "Neon",
                durationSec = 240,
                opaquePayloadJson = """{"cookie":"SECRET_COOKIE_XYZ","sourcePayloadJson":"OPAQUE_BLOB_1","token":"BEARER_TOP_SECRET"}""",
            ),
            AgentResolvedTrack(
                songId = "song-2",
                serverId = "plugin:music",
                accountRef = "acct-1",
                title = "Starlight",
                artist = "Dreamer",
                album = "Sky",
                durationSec = 210,
                opaquePayloadJson = """{"sourcePayloadJson":"OPAQUE_BLOB_2"}""",
            ),
        )
        val userPlaylists = mutableListOf(
            AgentPlaylistSummary("pl-1", "plugin:music", "acct-1", "Favorites", trackCount = 2, isEditable = true),
            AgentPlaylistSummary("pl-dup-a", "plugin:music", "acct-1", "Duplicate Name", trackCount = 1, isEditable = true),
            AgentPlaylistSummary("pl-dup-b", "plugin:music", "acct-1", "Duplicate Name", trackCount = 3, isEditable = true),
        )

        var createCalls: Int = 0
        var modifyCalls: Int = 0
        var searchCalls: Int = 0
        var listPlaylistsCalls: Int = 0
        var navCalls: Int = 0
        var lastReceivedInitialTracks: List<AgentResolvedTrack> = emptyList()
        var lastNavAllowServerSwitch: Boolean? = null

        var searchHandler: (suspend (String, String, String, Int, Int, AgentTaskBudget) -> AgentSearchPage)? = null
        var createHandler: (suspend (String, String, String, List<AgentResolvedTrack>, AgentTaskBudget) -> AgentCreatePlaylistOutcome)? = null
        var modifyHandler: (suspend (String, String, String, List<AgentResolvedTrack>, List<String>, AgentTaskBudget) -> AgentModifyTracksOutcome)? = null
        var navHandler: (suspend (String, String, Boolean) -> AgentPostWriteNavOutcome)? = null

        override suspend fun listSources(): List<AgentSourceSummary> = sources.toList()

        override suspend fun currentAccountRef(serverId: String): String? = activeAccounts[serverId]

        override suspend fun isRateLimited(serverId: String): AgentRateLimitState =
            rateLimits[serverId] ?: AgentRateLimitState()

        override suspend fun searchCatalog(
            serverId: String,
            accountRef: String,
            query: String,
            page: Int,
            limit: Int,
            budget: AgentTaskBudget,
        ): AgentSearchPage {
            searchCalls++
            budget.tryConsumeHttpRequest()
            searchHandler?.let { return it(serverId, accountRef, query, page, limit, budget) }
            val matching = searchTracks.filter { it.serverId == serverId && it.accountRef == accountRef }
            return AgentSearchPage(tracks = matching, page = page, limit = limit, hasMore = false)
        }

        override suspend fun listUserPlaylists(
            serverId: String,
            accountRef: String,
            page: Int,
            limit: Int,
            budget: AgentTaskBudget,
        ): AgentPlaylistsPage {
            listPlaylistsCalls++
            budget.tryConsumeHttpRequest()
            val matching = userPlaylists.filter { it.serverId == serverId && it.accountRef == accountRef }
            return AgentPlaylistsPage(playlists = matching, page = page, limit = limit, hasMore = false)
        }

        override suspend fun getPlaylistTracks(
            serverId: String,
            accountRef: String,
            playlistId: String,
            page: Int,
            limit: Int,
            budget: AgentTaskBudget,
        ): AgentPlaylistTracksPage {
            budget.tryConsumeHttpRequest()
            val matching = searchTracks.filter { it.serverId == serverId && it.accountRef == accountRef }
            return AgentPlaylistTracksPage(playlistId = playlistId, playlistName = "Favorites", tracks = matching, page = page, limit = limit, hasMore = false)
        }

        override suspend fun createPlaylist(
            serverId: String,
            accountRef: String,
            name: String,
            initialTracks: List<AgentResolvedTrack>,
            budget: AgentTaskBudget,
        ): AgentCreatePlaylistOutcome {
            createCalls++
            lastReceivedInitialTracks = initialTracks
            budget.tryConsumeHttpRequest()
            createHandler?.let { return it(serverId, accountRef, name, initialTracks, budget) }
            return AgentCreatePlaylistOutcome(
                status = AgentPlaylistMutationStatus.CREATED,
                playlistId = "pl-new-$createCalls",
                name = name,
                addedSongIds = initialTracks.map { it.songId },
            )
        }

        override suspend fun modifyPlaylistTracks(
            serverId: String,
            accountRef: String,
            playlistId: String,
            addTracks: List<AgentResolvedTrack>,
            removeSongIds: List<String>,
            budget: AgentTaskBudget,
        ): AgentModifyTracksOutcome {
            modifyCalls++
            budget.tryConsumeHttpRequest()
            modifyHandler?.let { return it(serverId, accountRef, playlistId, addTracks, removeSongIds, budget) }
            return AgentModifyTracksOutcome(
                status = AgentPlaylistMutationStatus.COMPLETED,
                playlistId = playlistId,
                addedSongIds = addTracks.map { it.songId },
                removedSongIds = removeSongIds,
            )
        }

        override suspend fun navigateToPlaylistAfterWrite(
            serverId: String,
            playlistId: String,
            allowServerSwitch: Boolean,
        ): AgentPostWriteNavOutcome {
            navCalls++
            lastNavAllowServerSwitch = allowServerSwitch
            navHandler?.let { return it(serverId, playlistId, allowServerSwitch) }
            return AgentPostWriteNavOutcome(AgentPostWriteNavigationStatus.NAVIGATED)
        }
    }

    private data class Harness(
        val clock: FakeClock,
        val sessionManager: AdbAutomationSessionManager,
        val lifecycleGuard: AutomationLifecycleGuard,
        val payloadCache: SourcePayloadSessionCache,
        val ledgerFile: File,
        val ledgerStore: AgentMutationLedgerStore,
        val backend: FakeAgentPlaylistBackend,
        val hostBridge: FakeHostBridge,
        val toolDispatcher: AgentPluginToolDispatcher,
        val toolRegistry: ToolRegistry,
        val requestRegistry: AutomationRequestRegistry,
        val providerDispatcher: DebugProviderDispatcher,
    )

    private fun createHarness(
        wallClockMs: () -> Long = { 100_000L },
        grantAll: Boolean = true,
    ): Harness {
        val clock = FakeClock()
        val sessionManager = AdbAutomationSessionManager(clock)
        val lifecycleGuard = AutomationLifecycleGuard(sessionManager, clock)
        lifecycleGuard.onForegroundChanged(true)
        lifecycleGuard.onWindowFocusChanged(true)
        lifecycleGuard.onKeyguardLockedChanged(false)
        lifecycleGuard.onInteractiveChanged(true)
        val payloadCache = SourcePayloadSessionCache.createForTesting(sessionManager)
        val ledgerFile = File(tempFolder.root, AgentMutationLedgerStore.FILE_NAME)
        val ledgerStore = AgentMutationLedgerStore.createForTesting(ledgerFile, wallClockMs = wallClockMs)
        val backend = FakeAgentPlaylistBackend()
        val hostBridge = FakeHostBridge()
        val toolDispatcher = AgentPluginToolDispatcher.createForTesting(
            sessionManager, lifecycleGuard, payloadCache, ledgerStore, backend, hostBridge,
        )
        val toolRegistry = ToolRegistry.createForTesting(AgentPlaylistToolContributors.createAll(toolDispatcher))
        val requestRegistry = AutomationRequestRegistry.createForTesting(clock, sessionManager)
        val invokeHandler = DebugToolInvokeHandler(toolRegistry, requestRegistry, lifecycleGuard, ledgerStore)
        val engine = UiAutomationEngine.createForTesting(sessionManager, lifecycleGuard, requestRegistry, hostBridge, clock)
        val navHandler = DebugNavigationRouteHandler(sessionManager, engine, com.amplayer.navidrome.core.automation.registry.ActionRegistry.Empty, toolRegistry)
        val providerDispatcher = DebugProviderDispatcher.createForTesting(
            sessionManager = sessionManager,
            lifecycleGuard = lifecycleGuard,
            requestRegistry = requestRegistry,
            navigationRouteHandler = navHandler,
            toolInvokeHandler = invokeHandler,
        )
        if (grantAll) {
            sessionManager.startSession(
                setOf(
                    AdbAutomationScope.PLAYLIST_READ,
                    AdbAutomationScope.PLAYLIST_WRITE,
                    AdbAutomationScope.PLAYLIST_NAV,
                ),
            )
            sessionManager.grantPlaylistScope(
                PlaylistScopeGrantKey("plugin:music", "acct-1"),
                PlaylistScopePermissions(canRead = true, canWrite = true, canNavigateAfterWrite = true),
            )
            sessionManager.grantPlaylistScope(
                PlaylistScopeGrantKey("plugin:readonly", "acct-ro"),
                PlaylistScopePermissions(canRead = true, canWrite = true, canNavigateAfterWrite = true),
            )
        }
        return Harness(
            clock, sessionManager, lifecycleGuard, payloadCache, ledgerFile, ledgerStore,
            backend, hostBridge, toolDispatcher, toolRegistry, requestRegistry, providerDispatcher,
        )
    }

    @Test
    fun `all six tools execute end-to-end with opaque payloads kept strictly in host memory`() = runTest {
        val h = createHarness()

        // 1. list_sources
        val sourcesRes = h.providerDispatcher.dispatchCall("invoke", "list_sources", mapOf("requestId" to "req-1"))
        assertTrue(sourcesRes.ok)
        val sourcesDto = AutomationJson.decodeFromString<AgentToolResultDto>(sourcesRes.json)
        assertEquals(AgentToolResultDto.SCHEMA_VERSION, sourcesDto.schemaVersion)
        val sources = AutomationJson.decodeFromString<List<AgentSourceSummaryDto>>(sourcesDto.itemsJson!!)
        assertEquals(2, sources.size)
        assertTrue(sources.first { it.serverId == "plugin:music" }.grantedPermissions.canWrite)
        assertTrue(sources.first { it.serverId == "plugin:readonly" }.capabilities.isReadOnly)

        // 2. search_catalog via payloadJson
        val searchRes = h.providerDispatcher.dispatchCall(
            method = "invoke",
            arg = "search_catalog",
            extras = mapOf(
                "payloadJson" to """{"serverId":"plugin:music","accountRef":"acct-1","query":"Midnight","requestId":"req-2"}""",
            ),
        )
        assertTrue(searchRes.ok)
        assertFalse("Secret cookie leaked in search response", searchRes.json.contains("SECRET_COOKIE_XYZ"))
        assertFalse("Opaque payload leaked in search response", searchRes.json.contains("OPAQUE_BLOB_1"))
        assertFalse("Bearer token leaked in search response", searchRes.json.contains("BEARER_TOP_SECRET"))

        // 3. list_user_playlists via flat scalar extras
        val listPlRes = h.providerDispatcher.dispatchCall(
            method = "invoke",
            arg = "list_user_playlists",
            extras = mapOf("serverId" to "plugin:music", "accountRef" to "acct-1", "requestId" to "req-3"),
        )
        assertTrue(listPlRes.ok)

        // 4. get_playlist_tracks
        val tracksRes = h.providerDispatcher.dispatchCall(
            method = "invoke",
            arg = "get_playlist_tracks",
            extras = mapOf("serverId" to "plugin:music", "accountRef" to "acct-1", "playlistId" to "pl-1", "requestId" to "req-4"),
        )
        assertTrue(tracksRes.ok)
        assertFalse(tracksRes.json.contains("OPAQUE_BLOB_1"))

        // 5. create_playlist receives full opaquePayloadJson from host cache without exposing it to agent
        val createRes = h.providerDispatcher.dispatchCall(
            method = "invoke",
            arg = "create_playlist",
            extras = mapOf(
                "payloadJson" to """{"serverId":"plugin:music","accountRef":"acct-1","name":"Road Trip","songIds":["song-1","song-2"],"allowServerSwitch":true,"requestId":"req-5"}""",
            ),
        )
        assertTrue(createRes.ok)
        val createDto = AutomationJson.decodeFromString<AgentToolResultDto>(createRes.json)
        assertEquals(AgentPlaylistMutationStatus.CREATED, createDto.mutationStatus)
        assertEquals(AgentPostWriteNavigationStatus.NAVIGATED, createDto.navigationStatus)
        assertEquals("pl-new-1", createDto.playlistId)
        assertEquals(listOf("song-1", "song-2"), createDto.addedSongIds)
        assertEquals(true, h.backend.lastNavAllowServerSwitch)
        assertTrue(h.backend.lastReceivedInitialTracks.first().opaquePayloadJson!!.contains("OPAQUE_BLOB_1"))
        assertFalse(createRes.json.contains("OPAQUE_BLOB_1"))

        // 6. modify_playlist_tracks on newly created playlist (cached on create!)
        val modifyRes = h.providerDispatcher.dispatchCall(
            method = "invoke",
            arg = "modify_playlist_tracks",
            extras = mapOf(
                "serverId" to "plugin:music",
                "accountRef" to "acct-1",
                "playlistId" to "pl-new-1",
                "removeSongIds" to "song-2",
                "openAfterWrite" to "false",
                "requestId" to "req-6",
            ),
        )
        assertTrue(modifyRes.ok)
        val modifyDto = AutomationJson.decodeFromString<AgentToolResultDto>(modifyRes.json)
        assertEquals(AgentPlaylistMutationStatus.COMPLETED, modifyDto.mutationStatus)
        assertEquals(AgentPostWriteNavigationStatus.NOT_REQUESTED, modifyDto.navigationStatus)
        assertEquals(listOf("song-2"), modifyDto.removedSongIds)
    }

    @Test
    fun `tools discovery and capabilities advertise all six tools and invoke method`() = runTest {
        val h = createHarness()
        val capsRes = h.providerDispatcher.dispatchReadUri("/v1/capabilities")
        assertTrue(capsRes.ok)
        val caps = AutomationJson.decodeFromString<CapabilitiesResponse>(capsRes.json)
        assertTrue("invoke" in caps.supportedMethods)

        val toolsRes = h.providerDispatcher.dispatchReadUri("/v1/tools")
        assertTrue(toolsRes.ok)
        val catalog = AutomationJson.decodeFromString<ToolsCatalogResponse>(toolsRes.json)
        val byId = catalog.tools.associateBy { it.id }
        assertEquals(AgentPlaylistToolNames.ALL, byId.keys)
        assertEquals(ToolSideEffectLevel.READ_ONLY.wireName, byId["search_catalog"]?.sideEffectLevel)
        assertEquals(listOf(AdbAutomationScope.PLAYLIST_READ.wireName), byId["search_catalog"]?.requiredScopes)
        assertEquals(ToolSideEffectLevel.REMOTE_WRITE.wireName, byId["create_playlist"]?.sideEffectLevel)
        assertEquals(listOf(AdbAutomationScope.PLAYLIST_WRITE.wireName), byId["create_playlist"]?.requiredScopes)
        assertTrue(byId["create_playlist"]!!.parametersSchema.any { it.name == "name" && it.required })
    }

    @Test
    fun `enabling test diagnostics and plugin install scopes never grants playlist write or read`() = runTest {
        val h = createHarness(grantAll = false)
        h.sessionManager.startSession(
            setOf(
                AdbAutomationScope.UI_READ_NAV,
                AdbAutomationScope.UI_ACT,
                AdbAutomationScope.DIAGNOSTICS,
                AdbAutomationScope.PLUGIN_INSTALL,
            ),
        )
        val readRes = h.toolDispatcher.invoke("list_sources", "req-unauth-1")
        assertFalse(readRes.ok)
        assertEquals(AutomationErrorCodes.SCOPE_DENIED, readRes.errorCode)

        val writeRes = h.toolDispatcher.invoke(
            "create_playlist",
            "req-unauth-2",
            mapOf("serverId" to "plugin:music", "accountRef" to "acct-1", "name" to "Blocked"),
        )
        assertFalse(writeRes.ok)
        assertEquals(AutomationErrorCodes.SCOPE_DENIED, writeRes.errorCode)
        assertEquals(0, h.backend.createCalls)
    }

    @Test
    fun `read-only plugin rejects playlist write with capability_unsupported and zero writes`() = runTest {
        val h = createHarness()
        val res = h.toolDispatcher.invoke(
            "create_playlist",
            "req-ro-1",
            mapOf("serverId" to "plugin:readonly", "accountRef" to "acct-ro", "name" to "Cannot Write"),
        )
        assertFalse(res.ok)
        assertEquals(AgentToolErrorCodes.CAPABILITY_UNSUPPORTED, res.errorCode)
        assertEquals(0, h.backend.createCalls)
    }

    @Test
    fun `account drift rejects with account_changed clears cache and performs zero writes`() = runTest {
        val h = createHarness()
        h.toolDispatcher.invoke("search_catalog", "req-s", mapOf("serverId" to "plugin:music", "accountRef" to "acct-1", "query" to "a"))
        assertEquals(2, h.payloadCache.cachedTrackCount("plugin:music", "acct-1"))

        // User switched account in host app.
        h.backend.activeAccounts["plugin:music"] = "acct-2"
        val res = h.toolDispatcher.invoke(
            "create_playlist",
            "req-drift",
            mapOf("serverId" to "plugin:music", "accountRef" to "acct-1", "name" to "Drifted", "songIds" to "song-1"),
        )
        assertFalse(res.ok)
        assertEquals(AgentPlaylistMutationStatus.ACCOUNT_CHANGED, res.mutationStatus)
        assertEquals(AgentToolErrorCodes.ACCOUNT_CHANGED, res.errorCode)
        assertEquals(0, h.backend.createCalls)
        assertEquals(0, h.payloadCache.cachedTrackCount("plugin:music", "acct-1"))
    }

    @Test
    fun `unknown and cross-source track or playlist refs are rejected with zero writes`() = runTest {
        val h = createHarness()
        h.backend.searchTracks += AgentResolvedTrack(
            songId = "song-other", serverId = "plugin:readonly", accountRef = "acct-ro", title = "Other",
        )
        h.toolDispatcher.invoke("search_catalog", "req-s1", mapOf("serverId" to "plugin:readonly", "accountRef" to "acct-ro", "query" to "Other"))

        // Unknown track ref
        val unknownRes = h.toolDispatcher.invoke(
            "create_playlist", "req-unk",
            mapOf("serverId" to "plugin:music", "accountRef" to "acct-1", "name" to "Bad", "songIds" to "nonexistent-id"),
        )
        assertFalse(unknownRes.ok)
        assertEquals(AgentToolErrorCodes.UNKNOWN_TRACK_REF, unknownRes.errorCode)

        // Cross-source track ref
        val crossRes = h.toolDispatcher.invoke(
            "create_playlist", "req-cross",
            mapOf("serverId" to "plugin:music", "accountRef" to "acct-1", "name" to "Cross", "songIds" to "song-other"),
        )
        assertFalse(crossRes.ok)
        assertEquals(AgentToolErrorCodes.SOURCE_MISMATCH, crossRes.errorCode)
        assertEquals(0, h.backend.createCalls)

        // Session revocation clears payload cache completely
        h.sessionManager.revokeSession("user_revoked")
        assertEquals(0, h.payloadCache.cachedTrackCount("plugin:readonly", "acct-ro"))
    }

    @Test
    fun `duplicate playlist names require playlistId disambiguation`() = runTest {
        val h = createHarness()
        h.toolDispatcher.invoke("search_catalog", "req-s", mapOf("serverId" to "plugin:music", "accountRef" to "acct-1", "query" to "a"))

        val res = h.toolDispatcher.invoke(
            "modify_playlist_tracks",
            "req-dup",
            mapOf("serverId" to "plugin:music", "accountRef" to "acct-1", "name" to "Duplicate Name", "addSongIds" to "song-1"),
        )
        assertFalse(res.ok)
        assertEquals(AgentToolErrorCodes.AMBIGUOUS_PLAYLIST, res.errorCode)
        assertEquals(0, h.backend.modifyCalls)
        val candidates = AutomationJson.decodeFromString<List<AgentPlaylistSummaryDto>>(res.itemsJson!!)
        assertEquals(setOf("pl-dup-a", "pl-dup-b"), candidates.map { it.playlistId }.toSet())
    }

    @Test
    fun `partial batch failure preserves createdPlaylistId and exact song buckets and prevents duplicate creation on retry`() = runTest {
        val h = createHarness()
        h.toolDispatcher.invoke("search_catalog", "req-s", mapOf("serverId" to "plugin:music", "accountRef" to "acct-1", "query" to "a"))
        h.backend.createHandler = { _, _, name, _, _ ->
            AgentCreatePlaylistOutcome(
                status = AgentPlaylistMutationStatus.PARTIAL,
                playlistId = "pl-partial-99",
                name = name,
                addedSongIds = listOf("song-1"),
                skippedSongIds = emptyList(),
                failedSongIds = listOf("song-2"),
                unverifiedSongIds = emptyList(),
                message = "1 track failed to append",
            )
        }

        val first = h.toolDispatcher.invoke(
            "create_playlist", "req-part-1",
            mapOf("serverId" to "plugin:music", "accountRef" to "acct-1", "name" to "Partial Mix", "songIds" to "song-1,song-2"),
        )
        assertFalse(first.ok)
        assertEquals(AgentPlaylistMutationStatus.PARTIAL, first.mutationStatus)
        assertEquals("pl-partial-99", first.playlistId)
        assertEquals(listOf("song-1"), first.addedSongIds)
        assertEquals(listOf("song-2"), first.failedSongIds)
        assertEquals(AgentPostWriteNavigationStatus.NAVIGATED, first.navigationStatus)
        assertEquals(1, h.backend.createCalls)

        // Retrying same requestId + same args returns preserved partial result with ZERO extra backend write!
        val retry = h.toolDispatcher.invoke(
            "create_playlist", "req-part-1",
            mapOf("serverId" to "plugin:music", "accountRef" to "acct-1", "name" to "Partial Mix", "songIds" to "song-1,song-2"),
        )
        assertEquals(AgentPlaylistMutationStatus.PARTIAL, retry.mutationStatus)
        assertEquals("pl-partial-99", retry.playlistId)
        assertEquals(1, h.backend.createCalls)
    }

    @Test
    fun `rate limit fails fast and local result query works during cooldown with zero network calls`() = runTest {
        val h = createHarness()
        val okRes = h.providerDispatcher.dispatchCall(
            "invoke", "create_playlist",
            mapOf("serverId" to "plugin:music", "accountRef" to "acct-1", "name" to "Before Cooldown", "requestId" to "req-done"),
        )
        assertTrue(okRes.ok)

        // Enter rate-limit cooldown
        h.backend.rateLimits["plugin:music"] = AgentRateLimitState(
            isCoolingDown = true, remainingCooldownMs = 45_000L, unknownRecovery = true, reason = "Upstream 429",
        )
        val blocked = h.providerDispatcher.dispatchCall(
            "invoke", "create_playlist",
            mapOf("serverId" to "plugin:music", "accountRef" to "acct-1", "name" to "During Cooldown", "requestId" to "req-rl"),
        )
        assertFalse(blocked.ok)
        val blockedDto = AutomationJson.decodeFromString<AgentToolResultDto>(blocked.json)
        assertEquals(AgentPlaylistMutationStatus.RATE_LIMITED, blockedDto.mutationStatus)
        assertEquals(45_000L, blockedDto.retryAfterMs)
        assertTrue(blockedDto.unknownRecovery)
        assertEquals(1, h.backend.createCalls)

        // Simulate app restart with fresh empty AutomationRequestRegistry while still in cooldown;
        // /v1/result/req-done reads local ledger ONLY with zero network traffic!
        val freshRequestRegistry = AutomationRequestRegistry.createForTesting(h.clock, h.sessionManager)
        val freshLedger = AgentMutationLedgerStore.createForTesting(h.ledgerFile, wallClockMs = { 105_000L })
        val freshInvokeHandler = DebugToolInvokeHandler(h.toolRegistry, freshRequestRegistry, h.lifecycleGuard, freshLedger)
        val freshProvider = DebugProviderDispatcher.createForTesting(
            h.sessionManager, h.lifecycleGuard, freshRequestRegistry, toolInvokeHandler = freshInvokeHandler,
        )
        val beforeCreates = h.backend.createCalls
        val beforeSearches = h.backend.searchCalls
        val resultRead = freshProvider.dispatchReadUri("/v1/result/req-done")
        assertTrue(resultRead.ok)
        val resultDto = AutomationJson.decodeFromString<AgentToolResultDto>(resultRead.json)
        assertEquals("pl-new-1", resultDto.playlistId)
        assertEquals(AgentPlaylistMutationStatus.CREATED, resultDto.mutationStatus)
        assertEquals(beforeCreates, h.backend.createCalls)
        assertEquals(beforeSearches, h.backend.searchCalls)
    }

    @Test
    fun `requires_verification stops immediately without retrying`() = runTest {
        val h = createHarness()
        h.backend.searchHandler = { _, _, _, page, limit, _ ->
            AgentSearchPage(
                page = page, limit = limit, failureKind = AgentBackendFailureKind.REQUIRES_VERIFICATION,
                message = "Human verification required",
            )
        }
        val res = h.toolDispatcher.invoke(
            "search_catalog", "req-verif",
            mapOf("serverId" to "plugin:music", "accountRef" to "acct-1", "query" to "test"),
        )
        assertFalse(res.ok)
        assertEquals(AgentPlaylistMutationStatus.REQUIRES_VERIFICATION, res.mutationStatus)
        assertEquals(AgentToolErrorCodes.REQUIRES_VERIFICATION, res.errorCode)
        assertEquals(1, h.backend.searchCalls)
    }

    @Test
    fun `mutationStatus stays committed regardless of navigationStatus skip or failure reasons`() = runTest {
        val h = createHarness()

        // 1. Background -> SKIPPED_BACKGROUND, mutation still CREATED + ok = true
        h.lifecycleGuard.onForegroundChanged(false)
        val bgRes = h.toolDispatcher.invoke(
            "create_playlist", "req-nav-bg",
            mapOf("serverId" to "plugin:music", "accountRef" to "acct-1", "name" to "BG"),
        )
        assertTrue(bgRes.ok)
        assertEquals(AgentPlaylistMutationStatus.CREATED, bgRes.mutationStatus)
        assertEquals(AgentPostWriteNavigationStatus.SKIPPED_BACKGROUND, bgRes.navigationStatus)

        // 2. Locked -> SKIPPED_LOCKED
        h.lifecycleGuard.onForegroundChanged(true)
        h.lifecycleGuard.onKeyguardLockedChanged(true)
        val lockRes = h.toolDispatcher.invoke(
            "create_playlist", "req-nav-lock",
            mapOf("serverId" to "plugin:music", "accountRef" to "acct-1", "name" to "Lock"),
        )
        assertTrue(lockRes.ok)
        assertEquals(AgentPlaylistMutationStatus.CREATED, lockRes.mutationStatus)
        assertEquals(AgentPostWriteNavigationStatus.SKIPPED_LOCKED, lockRes.navigationStatus)

        // 3. Blocking dialog -> SKIPPED_BLOCKING_DIALOG
        h.lifecycleGuard.onKeyguardLockedChanged(false)
        h.hostBridge.snapshot = UiHostSnapshot(blockingDialogTag = "plugin_confirm")
        val dlgRes = h.toolDispatcher.invoke(
            "create_playlist", "req-nav-dlg",
            mapOf("serverId" to "plugin:music", "accountRef" to "acct-1", "name" to "Dlg"),
        )
        assertTrue(dlgRes.ok)
        assertEquals(AgentPlaylistMutationStatus.CREATED, dlgRes.mutationStatus)
        assertEquals(AgentPostWriteNavigationStatus.SKIPPED_BLOCKING_DIALOG, dlgRes.navigationStatus)

        // 4. Missing PLAYLIST_NAV scope -> SKIPPED_NO_SCOPE
        h.hostBridge.snapshot = UiHostSnapshot(blockingDialogTag = null)
        h.sessionManager.setScopeEnabled(AdbAutomationScope.PLAYLIST_NAV, false)
        val noScopeRes = h.toolDispatcher.invoke(
            "create_playlist", "req-nav-scope",
            mapOf("serverId" to "plugin:music", "accountRef" to "acct-1", "name" to "NoNav"),
        )
        assertTrue(noScopeRes.ok)
        assertEquals(AgentPlaylistMutationStatus.CREATED, noScopeRes.mutationStatus)
        assertEquals(AgentPostWriteNavigationStatus.SKIPPED_NO_SCOPE, noScopeRes.navigationStatus)

        // 5. Navigation throws -> FAILED navigationStatus, mutation STILL CREATED + ok = true!
        h.sessionManager.setScopeEnabled(AdbAutomationScope.PLAYLIST_NAV, true)
        h.backend.navHandler = { _, _, _ -> error("Nav controller detached") }
        val navFailRes = h.toolDispatcher.invoke(
            "create_playlist", "req-nav-fail",
            mapOf("serverId" to "plugin:music", "accountRef" to "acct-1", "name" to "NavFail"),
        )
        assertTrue(navFailRes.ok)
        assertEquals(AgentPlaylistMutationStatus.CREATED, navFailRes.mutationStatus)
        assertEquals(AgentPostWriteNavigationStatus.FAILED, navFailRes.navigationStatus)
    }

    @Test
    fun `search and playlist page ceilings enforce task budget`() = runTest {
        val h = createHarness()
        val searchOver = h.toolDispatcher.invoke(
            "search_catalog", "req-b1",
            mapOf("serverId" to "plugin:music", "accountRef" to "acct-1", "query" to "jazz", "page" to "4"),
        )
        assertFalse(searchOver.ok)
        assertEquals(AgentToolErrorCodes.BUDGET_EXCEEDED, searchOver.errorCode)
        assertEquals(0, h.backend.searchCalls)

        val listOver = h.toolDispatcher.invoke(
            "list_user_playlists", "req-b2",
            mapOf("serverId" to "plugin:music", "accountRef" to "acct-1", "page" to "6"),
        )
        assertFalse(listOver.ok)
        assertEquals(AgentToolErrorCodes.BUDGET_EXCEEDED, listOver.errorCode)
        assertEquals(0, h.backend.listPlaylistsCalls)
    }

    @Test
    fun `interrupted write marks unverified and never duplicates playlist creation on retry`() = runTest {
        val h = createHarness()
        h.backend.createHandler = { _, _, _, _, _ -> throw java.io.IOException("Socket reset mid-response") }

        val first = h.toolDispatcher.invoke(
            "create_playlist", "req-io-1",
            mapOf("serverId" to "plugin:music", "accountRef" to "acct-1", "name" to "Lost Response"),
        )
        assertFalse(first.ok)
        assertEquals(AgentPlaylistMutationStatus.UNVERIFIED, first.mutationStatus)
        assertEquals(AgentToolErrorCodes.UNVERIFIED_MUTATION, first.errorCode)
        assertEquals(1, h.backend.createCalls)

        // Retrying same requestId returns UNVERIFIED without invoking createPlaylist a second time.
        val retry = h.toolDispatcher.invoke(
            "create_playlist", "req-io-1",
            mapOf("serverId" to "plugin:music", "accountRef" to "acct-1", "name" to "Lost Response"),
        )
        assertFalse(retry.ok)
        assertEquals(AgentPlaylistMutationStatus.UNVERIFIED, retry.mutationStatus)
        assertEquals(1, h.backend.createCalls)
        assertNull(retry.playlistId)
    }
}
