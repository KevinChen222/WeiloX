package com.amplayer.navidrome.core.automation.plugintest

import com.amplayer.navidrome.core.automation.agent.AgentMutationLedgerStore
import com.amplayer.navidrome.core.automation.mcp.LoopbackMcpServer
import com.amplayer.navidrome.core.automation.mcp.McpJsonRpcHandler
import com.amplayer.navidrome.core.automation.navigation.UiAutomationEngine
import com.amplayer.navidrome.core.automation.protocol.AutomationErrorCodes
import com.amplayer.navidrome.core.automation.protocol.AutomationJson
import com.amplayer.navidrome.core.automation.protocol.AutomationRequestRegistry
import com.amplayer.navidrome.core.automation.registry.ActionRegistry
import com.amplayer.navidrome.core.automation.registry.ToolRegistry
import com.amplayer.navidrome.core.automation.registry.ToolsCatalogResponse
import com.amplayer.navidrome.core.automation.session.AdbAutomationScope
import com.amplayer.navidrome.core.automation.session.AdbAutomationSessionManager
import com.amplayer.navidrome.core.automation.session.AdbPreAuthSessionController
import com.amplayer.navidrome.core.automation.session.AdbPreAuthStore
import com.amplayer.navidrome.core.automation.session.AdbSessionControlResult
import com.amplayer.navidrome.core.automation.session.AutomationLifecycleGuard
import com.amplayer.navidrome.core.automation.session.MonotonicClock
import com.amplayer.navidrome.core.automation.transport.DebugNavigationRouteHandler
import com.amplayer.navidrome.core.automation.transport.DebugProviderDispatcher
import com.amplayer.navidrome.core.automation.transport.DebugToolInvokeHandler
import com.amplayer.navidrome.core.source.PluginDiagnosticLogEntry
import com.amplayer.navidrome.core.source.PluginKind
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestEntityKind
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestRunStatus
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetAddress
import java.net.Socket
import java.nio.charset.StandardCharsets
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Verifies ADB `invoke` <-> live TCP `LoopbackMcpServer` parity, scope gating, pre-auth bounds,
 * privacy redaction, and `muteDuringTest` forwarding for `scrobble.*`, `runtime.playback.scrobble_e2e`,
 * `runtime.playback.e2e`, and `playback.control`.
 */
class ScrobbleAndPlaybackControlToolsTest {

    @get:Rule
    val tempFolder: TemporaryFolder = TemporaryFolder()

    private lateinit var serverScope: CoroutineScope
    private lateinit var sessionManager: AdbAutomationSessionManager
    private lateinit var lifecycleGuard: AutomationLifecycleGuard
    private lateinit var preAuthStore: AdbPreAuthStore
    private lateinit var preAuthController: AdbPreAuthSessionController
    private lateinit var refCache: PluginTestEntityRefCache
    private lateinit var adbDispatcher: DebugProviderDispatcher
    private lateinit var mcpServer: LoopbackMcpServer

    private var lastPlaybackTestRequest: PluginPlaybackTestRequest? = null
    private var lastScrobbleE2eRequest: ScrobbleE2eRequest? = null
    private val recordedControlRequests = ArrayList<PlaybackControlRequest>()
    private var monoNowMs: Long = 10_000L

    private val expectedNewToolIds: Set<String> =
        ScrobbleAutomationToolNames.ALL + PlaybackControlToolNames.PLAYBACK_CONTROL

    @Before
    fun setUp() {
        serverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val clock = MonotonicClock { monoNowMs }
        sessionManager = AdbAutomationSessionManager(clock)
        lifecycleGuard = AutomationLifecycleGuard(sessionManager, clock).apply {
            onForegroundChanged(true)
            onWindowFocusChanged(true)
            onKeyguardLockedChanged(false)
            onInteractiveChanged(true)
        }
        preAuthStore = AdbPreAuthStore(File(tempFolder.root, AdbPreAuthStore.FILE_NAME), wallClockMs = { 50_000L })
        preAuthController = AdbPreAuthSessionController.createForTesting(
            preAuthStore = preAuthStore,
            sessionManager = sessionManager,
            lifecycleGuard = lifecycleGuard,
            wallClockMs = { 50_000L },
        )
        refCache = PluginTestEntityRefCache.createForTesting(clock, sessionManager)

        val scrobbleSpi = object : ScrobbleAutomationSpi {
            override suspend fun getStatus(serverIdFilter: String?): ScrobbleStatusToolResponse =
                ScrobbleStatusToolResponse(
                    requestId = "",
                    globalSyncEnabled = true,
                    totalPendingCount = 2,
                    totalQuarantinedCount = 1,
                    activeSession = ScrobbleActiveSessionSummaryDto(
                        hasActiveSession = true,
                        serverId = "plugin:mf_allowed",
                        accumulatedListenMs = 12_000L,
                        thresholdMs = 30_000L,
                        submissionTiming = "track_end",
                    ),
                    servers = listOf(
                        ScrobbleServerStatusDto(
                            serverId = "plugin:mf_allowed",
                            supportsScrobble = true,
                            pendingQueueCount = 2,
                            quarantinedCount = 1,
                            deliveredCount = 5L,
                            lastOutcome = "NETWORK",
                            lastError = "Failed https://secret.example.com/scrobble?token=abc Authorization: Bearer raw_token_123",
                        ),
                        ScrobbleServerStatusDto(
                            serverId = "plugin:mf_blocked",
                            supportsScrobble = true,
                            pendingQueueCount = 1,
                            quarantinedCount = 0,
                            deliveredCount = 1L,
                            lastOutcome = "ok",
                        ),
                    ).filter { serverIdFilter == null || it.serverId == serverIdFilter },
                )

            override suspend fun flush(serverIdFilter: String?, timeoutMs: Long): ScrobbleFlushToolResponse =
                ScrobbleFlushToolResponse(
                    ok = true,
                    requestId = "",
                    outcome = "complete",
                    durationMs = 45L,
                    pendingBefore = 2,
                    pendingAfter = 0,
                    deliveredDelta = 2L,
                    quarantinedDelta = 0,
                    servers = listOf(
                        ScrobbleServerStatusDto(
                            serverId = serverIdFilter ?: "plugin:mf_allowed",
                            supportsScrobble = true,
                            pendingQueueCount = 0,
                            deliveredCount = 7L,
                            lastOutcome = "ok",
                            lastError = "Cookie: sid=flush_secret_cookie",
                        ),
                    ),
                )

            override suspend fun clearOutbox(
                serverIdFilter: String?,
                includePending: Boolean,
                includeQuarantined: Boolean,
            ): ScrobbleOutboxClearToolResponse = ScrobbleOutboxClearToolResponse(
                ok = true,
                requestId = "",
                clearedServers = listOf(serverIdFilter ?: "plugin:mf_allowed"),
                clearedPendingCount = if (includePending) 2 else 0,
                clearedQuarantinedCount = if (includeQuarantined) 1 else 0,
                totalClearedCount = (if (includePending) 2 else 0) + (if (includeQuarantined) 1 else 0),
                remainingPendingCount = if (includePending) 0 else 2,
                remainingQuarantinedCount = if (includeQuarantined) 0 else 1,
            )

            override suspend fun runScrobbleE2e(request: ScrobbleE2eRequest): ScrobbleE2eOutcome {
                lastScrobbleE2eRequest = request
                return ScrobbleE2eOutcome(
                    ok = true,
                    serverId = request.serverId ?: "plugin:mf_allowed",
                    finishMode = request.finishMode.wireName,
                    playingObserved = true,
                    fastSeekPerformed = request.fastSeekBeforeEndMs > 0L,
                    trackEndedObserved = true,
                    accumulatedListenMs = 10_000L,
                    thresholdMs = 10_000L,
                    thresholdReached = true,
                    submissionTriggered = true,
                    deliveredBefore = 5L,
                    deliveredAfter = 6L,
                    deliveredDelta = 1L,
                    flushAttempted = request.flushAfterEnd,
                    flushOutcome = "complete",
                    lastOutcome = "ok",
                    lastError = "https://leak.example.com/path?token=xyz",
                    muteApplied = request.muteDuringTest,
                    volumeRestored = request.muteDuringTest,
                    playbackContextRestored = request.restorePlaybackContext,
                )
            }
        }

        val playbackControlSpi = object : PlaybackControlSpi {
            override suspend fun executeControl(request: PlaybackControlRequest): PlaybackControlToolResponse {
                recordedControlRequests += request
                return PlaybackControlToolResponse(
                    ok = true,
                    requestId = request.requestId,
                    action = request.action.wireName,
                    transitionObserved = true,
                    isPlaying = request.action == PlaybackControlAction.PLAY_TRACK || request.action == PlaybackControlAction.RESUME,
                    hasQueue = request.action != PlaybackControlAction.STOP,
                    queueSize = if (request.action == PlaybackControlAction.STOP) 0 else 2,
                    currentServerId = request.serverId ?: "plugin:mf_allowed",
                    currentSongId = request.songId ?: "song_1",
                    positionMs = request.positionMs ?: 0L,
                    durationMs = 180_000L,
                    muteApplied = request.muteDuringTest,
                    volumeRestored = request.muteDuringTest,
                    message = "ok Cookie: sid=control_secret_cookie",
                )
            }
        }

        val runtimeSpi = object : PluginTestRuntimeSpi {
            override suspend fun listInstalledPlugins(): List<PluginTestPluginSummary> = listOf(
                PluginTestPluginSummary("mf_allowed", "plugin:mf_allowed", "Allowed", "1.0.0"),
            )

            override suspend fun inspectPlugin(pluginId: String): PluginTestInspectionSnapshot? =
                if (pluginId == "mf_allowed") {
                    PluginTestInspectionSnapshot(
                        pluginId = pluginId,
                        serverId = "plugin:$pluginId",
                        name = "Allowed",
                        version = "1.0.0",
                        kind = PluginKind.PRIMARY,
                        enabled = true,
                        exportedHooks = setOf("search", "getMediaSource", "scrobble"),
                        supportsScrobble = true,
                    )
                } else {
                    null
                }

            override suspend fun executeHook(request: PluginTestHookExecutionRequest): PluginTestHookExecutionOutcome =
                PluginTestHookExecutionOutcome(ok = true)

            override suspend fun queryRedactedLogs(
                pluginId: String?,
                startEpochMs: Long?,
                endEpochMs: Long?,
                limit: Int,
            ): List<PluginDiagnosticLogEntry> = emptyList()
        }

        val playbackTestSpi = object : PluginPlaybackTestSpi {
            override suspend fun capturePlaybackContext(): PluginPlaybackContextSnapshot =
                PluginPlaybackContextSnapshot("snap-1", false, 0)

            override suspend fun restorePlaybackContext(snapshot: PluginPlaybackContextSnapshot): Boolean = true

            override suspend fun testTrackPlayback(request: PluginPlaybackTestRequest): PluginPlaybackTestOutcome {
                lastPlaybackTestRequest = request
                return PluginPlaybackTestOutcome(ok = true, playingObserved = true, positionProgressedMs = 1_000L)
            }

            override suspend fun inspectLyricsParse(request: PluginLyricsParseTestRequest): PluginLyricsParseTestOutcome =
                PluginLyricsParseTestOutcome(ok = true, parsedLineCount = 1)
        }

        val caseRegistry = PluginTestCaseRegistry.createForTesting(
            setOf(
                BuiltInPluginContractTestContributor(),
                BuiltInPluginRuntimeTestContributor(),
                BuiltInPluginIntegrationTestContributor(),
                ScrobblePlaybackE2eTestContributor.createForTesting(scrobbleSpi),
            ),
        )
        val runner = PluginTestRunner.createForTesting(
            sessionManager = sessionManager,
            preAuthController = preAuthController,
            caseRegistry = caseRegistry,
            entityRefCache = refCache,
            clock = clock,
            runtimeSpi = runtimeSpi,
            playbackSpi = playbackTestSpi,
        )
        val pluginDispatcher = PluginTestToolDispatcher.createForTesting(
            sessionManager = sessionManager,
            preAuthController = preAuthController,
            caseRegistry = caseRegistry,
            runner = runner,
            runtimeSpi = runtimeSpi,
        )
        val scrobbleDispatcher = ScrobbleAutomationToolDispatcher.createForTesting(
            sessionManager = sessionManager,
            preAuthController = preAuthController,
            entityRefCache = refCache,
            runtimeSpi = runtimeSpi,
            scrobbleSpi = scrobbleSpi,
        )
        val playbackControlDispatcher = PlaybackControlToolDispatcher.createForTesting(
            sessionManager = sessionManager,
            entityRefCache = refCache,
            runtimeSpi = runtimeSpi,
            playbackControlSpi = playbackControlSpi,
        )
        val toolRegistry = ToolRegistry.createForTesting(
            PluginTestToolContributors.createAll(pluginDispatcher) +
                ScrobbleAutomationToolContributors.createAll(scrobbleDispatcher) +
                setOf(PlaybackControlToolContributors.playbackControl(playbackControlDispatcher)),
        )
        val requestRegistry = AutomationRequestRegistry.createForTesting(clock, sessionManager)
        val ledgerStore = AgentMutationLedgerStore(File(tempFolder.root, AgentMutationLedgerStore.FILE_NAME))
        val invokeHandler = DebugToolInvokeHandler(toolRegistry, requestRegistry, lifecycleGuard, ledgerStore)
        val uiEngine = UiAutomationEngine.createForTesting(
            sessionManager = sessionManager,
            lifecycleGuard = lifecycleGuard,
            requestRegistry = requestRegistry,
            hostBridge = null,
            clock = clock,
        )
        val navHandler = DebugNavigationRouteHandler(sessionManager, uiEngine, ActionRegistry.Empty, toolRegistry)
        adbDispatcher = DebugProviderDispatcher.createForTesting(
            sessionManager = sessionManager,
            lifecycleGuard = lifecycleGuard,
            requestRegistry = requestRegistry,
            navigationRouteHandler = navHandler,
            toolInvokeHandler = invokeHandler,
        )
        val rpcHandler = McpJsonRpcHandler.createForTesting(
            sessionManager = sessionManager,
            lifecycleGuard = lifecycleGuard,
            requestRegistry = requestRegistry,
            toolRegistry = toolRegistry,
            toolInvokeHandler = invokeHandler,
            uiAutomationEngine = uiEngine,
        )
        mcpServer = LoopbackMcpServer.createForTesting(
            sessionManager = sessionManager,
            rpcHandler = rpcHandler,
            coroutineScope = serverScope,
        )
        mcpServer.startObservingSession()
    }

    @After
    fun tearDown() {
        mcpServer.stopObservingAndShutdown()
        serverScope.cancel()
    }

    @Test
    fun `adb and loopback mcp expose identical scrobble and playback control tools with scope gating and redaction`() =
        runBlocking {
            // With only PLUGIN_TEST_READ, scrobble.status is visible, while playback-mutating tools are denied.
            val (readPort, readToken) = startMcpSession(setOf(AdbAutomationScope.PLUGIN_TEST_READ))
            val readOnlyMcp = mcpListToolsWithParamNames(readPort, readToken)
            assertTrue(ScrobbleAutomationToolNames.SCROBBLE_STATUS in readOnlyMcp)
            assertFalse(ScrobbleAutomationToolNames.SCROBBLE_FLUSH in readOnlyMcp)
            assertFalse(ScrobbleAutomationToolNames.SCROBBLE_OUTBOX_CLEAR in readOnlyMcp)
            assertFalse(ScrobbleAutomationToolNames.RUNTIME_PLAYBACK_SCROBBLE_E2E in readOnlyMcp)
            assertFalse(PlaybackControlToolNames.PLAYBACK_CONTROL in readOnlyMcp)

            val adbFlushDenied = adbDispatcher.dispatchCall("invoke", ScrobbleAutomationToolNames.SCROBBLE_FLUSH, mapOf("requestId" to "deny-fl"))
            val mcpFlushDenied = mcpCallTool(readPort, readToken, ScrobbleAutomationToolNames.SCROBBLE_FLUSH, mapOf("requestId" to "deny-fl-m"))
            assertFalse(adbFlushDenied.ok)
            assertEquals(AutomationErrorCodes.SCOPE_DENIED, adbFlushDenied.errorCode)
            assertTrue(mcpFlushDenied.isError)
            assertEquals(AutomationErrorCodes.SCOPE_DENIED, mcpFlushDenied.errorCode)

            // Grant PLUGIN_TEST_READ + PLUGIN_TEST_PLAYBACK: all 5 new tools match schema parity across ADB & MCP.
            val (port, token) = startMcpSession(
                setOf(AdbAutomationScope.PLUGIN_TEST_READ, AdbAutomationScope.PLUGIN_TEST_PLAYBACK),
            )
            val adbTools = AutomationJson.decodeFromString<ToolsCatalogResponse>(
                adbDispatcher.dispatchReadUri("/v1/tools").json,
            )
            val adbById = adbTools.tools.associateBy { it.id }
            val mcpSchemas = mcpListToolsWithParamNames(port, token)
            for (toolId in expectedNewToolIds) {
                val adbDesc = adbById[toolId]
                assertNotNull("ADB /v1/tools missing $toolId", adbDesc)
                assertTrue("MCP tools/list missing $toolId", toolId in mcpSchemas)
                assertEquals(
                    "Schema mismatch between ADB and MCP for $toolId",
                    adbDesc!!.parametersSchema.map { it.name }.toSet(),
                    mcpSchemas[toolId],
                )
            }

            // scrobble.status parity + strict redaction (zero URLs or tokens).
            val adbStatusRes = adbDispatcher.dispatchCall("invoke", ScrobbleAutomationToolNames.SCROBBLE_STATUS, mapOf("requestId" to "st-a", "pluginId" to "mf_allowed"))
            val mcpStatusRes = mcpCallTool(port, token, ScrobbleAutomationToolNames.SCROBBLE_STATUS, mapOf("requestId" to "st-m", "pluginId" to "mf_allowed"))
            assertTrue(adbStatusRes.ok)
            assertFalse(mcpStatusRes.isError)
            assertFalse(adbStatusRes.json.contains("secret.example.com"))
            assertFalse(adbStatusRes.json.contains("raw_token_123"))
            assertFalse(mcpStatusRes.text.contains("secret.example.com"))
            assertFalse(mcpStatusRes.text.contains("raw_token_123"))
            val adbStatus = AutomationJson.decodeFromString<ScrobbleStatusToolResponse>(adbStatusRes.json)
            val mcpStatus = AutomationJson.decodeFromString<ScrobbleStatusToolResponse>(mcpStatusRes.text)
            assertEquals(adbStatus.servers, mcpStatus.servers)

            // scrobble.flush parity + redaction.
            val adbFlushRes = adbDispatcher.dispatchCall("invoke", ScrobbleAutomationToolNames.SCROBBLE_FLUSH, mapOf("requestId" to "fl-a", "pluginId" to "mf_allowed"))
            val mcpFlushRes = mcpCallTool(port, token, ScrobbleAutomationToolNames.SCROBBLE_FLUSH, mapOf("requestId" to "fl-m", "pluginId" to "mf_allowed"))
            assertTrue(adbFlushRes.ok)
            assertFalse(mcpFlushRes.isError)
            assertFalse(adbFlushRes.json.contains("flush_secret_cookie"))
            assertFalse(mcpFlushRes.text.contains("flush_secret_cookie"))
            assertEquals(
                AutomationJson.decodeFromString<ScrobbleFlushToolResponse>(adbFlushRes.json).deliveredDelta,
                AutomationJson.decodeFromString<ScrobbleFlushToolResponse>(mcpFlushRes.text).deliveredDelta,
            )

            // scrobble.outbox.clear parity.
            val adbClearRes = adbDispatcher.dispatchCall(
                "invoke",
                ScrobbleAutomationToolNames.SCROBBLE_OUTBOX_CLEAR,
                mapOf("requestId" to "cl-a", "pluginId" to "mf_allowed", "includePending" to "true", "includeQuarantined" to "true"),
            )
            val mcpClearRes = mcpCallTool(
                port,
                token,
                ScrobbleAutomationToolNames.SCROBBLE_OUTBOX_CLEAR,
                mapOf("requestId" to "cl-m", "pluginId" to "mf_allowed", "includePending" to "true", "includeQuarantined" to "true"),
            )
            assertTrue(adbClearRes.ok)
            assertFalse(mcpClearRes.isError)
            assertEquals(3, AutomationJson.decodeFromString<ScrobbleOutboxClearToolResponse>(adbClearRes.json).totalClearedCount)
            assertEquals(3, AutomationJson.decodeFromString<ScrobbleOutboxClearToolResponse>(mcpClearRes.text).totalClearedCount)

            // runtime.playback.scrobble_e2e parity + muteDuringTest + redaction.
            val adbE2eRes = adbDispatcher.dispatchCall(
                "invoke",
                ScrobbleAutomationToolNames.RUNTIME_PLAYBACK_SCROBBLE_E2E,
                mapOf(
                    "requestId" to "e2e-a",
                    "pluginId" to "mf_allowed",
                    "songId" to "song_1",
                    "fastSeekBeforeEndMs" to "2000",
                    "finishMode" to "natural",
                    "muteDuringTest" to "true",
                ),
            )
            val mcpE2eRes = mcpCallTool(
                port,
                token,
                ScrobbleAutomationToolNames.RUNTIME_PLAYBACK_SCROBBLE_E2E,
                mapOf(
                    "requestId" to "e2e-m",
                    "pluginId" to "mf_allowed",
                    "songId" to "song_1",
                    "fastSeekBeforeEndMs" to "2000",
                    "finishMode" to "natural",
                    "muteDuringTest" to "true",
                ),
            )
            assertTrue(adbE2eRes.ok)
            assertFalse(mcpE2eRes.isError)
            assertFalse(adbE2eRes.json.contains("leak.example.com"))
            assertFalse(mcpE2eRes.text.contains("leak.example.com"))
            assertTrue(AutomationJson.decodeFromString<ScrobbleE2eToolResponse>(adbE2eRes.json).outcome.muteApplied)
            assertTrue(AutomationJson.decodeFromString<ScrobbleE2eToolResponse>(mcpE2eRes.text).outcome.volumeRestored)

            // playback.control all 7 actions + muteDuringTest parity + redaction.
            val controlActions = listOf(
                mapOf("action" to "play_track", "pluginId" to "mf_allowed", "songId" to "song_1", "muteDuringTest" to "true"),
                mapOf("action" to "pause", "muteDuringTest" to "true"),
                mapOf("action" to "resume", "muteDuringTest" to "true"),
                mapOf("action" to "seek_ms", "positionMs" to "45000", "muteDuringTest" to "true"),
                mapOf("action" to "next"),
                mapOf("action" to "previous"),
                mapOf("action" to "stop"),
            )
            controlActions.forEachIndexed { idx, args ->
                val adbCtrl = adbDispatcher.dispatchCall("invoke", PlaybackControlToolNames.PLAYBACK_CONTROL, args + ("requestId" to "ctrl-a-$idx"))
                val mcpCtrl = mcpCallTool(port, token, PlaybackControlToolNames.PLAYBACK_CONTROL, args + ("requestId" to "ctrl-m-$idx"))
                assertTrue("ADB playback.control failed for ${args["action"]}: ${adbCtrl.json}", adbCtrl.ok)
                assertFalse("MCP playback.control failed for ${args["action"]}: ${mcpCtrl.text}", mcpCtrl.isError)
                assertFalse(adbCtrl.json.contains("control_secret_cookie"))
                assertFalse(mcpCtrl.text.contains("control_secret_cookie"))
            }
            assertEquals(14, recordedControlRequests.size)
        }

    @Test
    fun `plugin test run executes runtime playback e2e and scrobble_e2e forwarding muteDuringTest`() =
        runBlocking {
            sessionManager.startSession(
                scopes = setOf(AdbAutomationScope.PLUGIN_TEST_READ, AdbAutomationScope.PLUGIN_TEST_PLAYBACK),
                ttlMs = 120_000L,
            )
            val summaries = refCache.putAll(
                pluginId = "mf_allowed",
                serverId = "plugin:mf_allowed",
                accountRef = null,
                entities = listOf(
                    PluginTestProducedEntity(
                        kind = PluginTestEntityKind.SONG,
                        entityId = "song_99",
                        title = "Track 99",
                        sourcePayloadJson = """{"id":"song_99"}""",
                    ),
                ),
            )
            val refId = summaries.single().refId

            val e2eRes = adbDispatcher.dispatchCall(
                "invoke",
                PluginTestToolNames.PLUGIN_TEST_RUN,
                mapOf(
                    "requestId" to "pb-mute-1",
                    "pluginId" to "mf_allowed",
                    "caseId" to BuiltInPluginRuntimeTestContributor.CASE_RUNTIME_PLAYBACK_E2E,
                    "entityRef" to refId,
                    "paramsJson" to """{"muteDuringTest":"true","seekTargetMs":"12000"}""",
                ),
            )
            assertTrue(e2eRes.ok)
            assertEquals(PluginTestRunStatus.SUCCEEDED, AutomationJson.decodeFromString<PluginTestRunToolResponse>(e2eRes.json).report.status)
            assertTrue(lastPlaybackTestRequest?.muteDuringTest == true)
            assertEquals(12_000L, lastPlaybackTestRequest?.seekTargetMs)

            val scrobbleCaseRes = adbDispatcher.dispatchCall(
                "invoke",
                PluginTestToolNames.PLUGIN_TEST_RUN,
                mapOf(
                    "requestId" to "sc-case-1",
                    "pluginId" to "mf_allowed",
                    "caseId" to ScrobbleAutomationToolNames.RUNTIME_PLAYBACK_SCROBBLE_E2E,
                    "entityRef" to refId,
                    "paramsJson" to """{"muteDuringTest":"true","fastSeekBeforeEndMs":"1500","finishMode":"skip"}""",
                ),
            )
            assertTrue(scrobbleCaseRes.ok)
            assertEquals(PluginTestRunStatus.SUCCEEDED, AutomationJson.decodeFromString<PluginTestRunToolResponse>(scrobbleCaseRes.json).report.status)
            assertTrue(lastScrobbleE2eRequest?.muteDuringTest == true)
            assertEquals(1_500L, lastScrobbleE2eRequest?.fastSeekBeforeEndMs)
            assertEquals(ScrobbleE2eFinishMode.SKIP, lastScrobbleE2eRequest?.finishMode)
        }

    @Test
    fun `preauth ceiling filters scrobble status and validation rejects invalid playback control arguments`() =
        runBlocking {
            preAuthStore.setAllowedScopes(setOf(AdbAutomationScope.PLUGIN_TEST_READ))
            preAuthController.addPreAuthorizedPluginTestId("mf_allowed")
            preAuthStore.setEnabled(true)
            assertTrue(
                preAuthController.startSessionViaAdb(requestedScopes = setOf(AdbAutomationScope.PLUGIN_TEST_READ)) is AdbSessionControlResult.Success,
            )

            val filteredRes = adbDispatcher.dispatchCall("invoke", ScrobbleAutomationToolNames.SCROBBLE_STATUS, mapOf("requestId" to "pa-st-1"))
            assertTrue(filteredRes.ok)
            val filtered = AutomationJson.decodeFromString<ScrobbleStatusToolResponse>(filteredRes.json)
            assertEquals(listOf("plugin:mf_allowed"), filtered.servers.map { it.serverId })

            val blockedRes = adbDispatcher.dispatchCall(
                "invoke",
                ScrobbleAutomationToolNames.SCROBBLE_STATUS,
                mapOf("requestId" to "pa-st-2", "pluginId" to "mf_blocked"),
            )
            assertFalse(blockedRes.ok)
            assertEquals(AutomationErrorCodes.SCOPE_DENIED, blockedRes.errorCode)

            // Start live session with playback scope and validate bad args on playback.control + outbox.clear.
            sessionManager.startSession(setOf(AdbAutomationScope.PLUGIN_TEST_PLAYBACK), ttlMs = 120_000L)
            val missingPos = adbDispatcher.dispatchCall(
                "invoke",
                PlaybackControlToolNames.PLAYBACK_CONTROL,
                mapOf("requestId" to "bad-seek", "action" to "seek_ms"),
            )
            assertFalse(missingPos.ok)
            assertEquals(AutomationErrorCodes.BAD_REQUEST, missingPos.errorCode)

            val missingTrack = adbDispatcher.dispatchCall(
                "invoke",
                PlaybackControlToolNames.PLAYBACK_CONTROL,
                mapOf("requestId" to "bad-play", "action" to "play_track"),
            )
            assertFalse(missingTrack.ok)
            assertEquals(AutomationErrorCodes.BAD_REQUEST, missingTrack.errorCode)

            val bothFalseClear = adbDispatcher.dispatchCall(
                "invoke",
                ScrobbleAutomationToolNames.SCROBBLE_OUTBOX_CLEAR,
                mapOf("requestId" to "bad-clear", "includePending" to "false", "includeQuarantined" to "false"),
            )
            assertFalse(bothFalseClear.ok)
            assertEquals(AutomationErrorCodes.BAD_REQUEST, bothFalseClear.errorCode)
        }

    private data class McpCallOutcome(val isError: Boolean, val text: String, val errorCode: String?)

    private suspend fun startMcpSession(scopes: Set<AdbAutomationScope>): Pair<Int, String> {
        sessionManager.startSession(scopes = scopes + AdbAutomationScope.MCP_LOOPBACK, ttlMs = 120_000L, enableMcpBridge = true)
        val runningState = withTimeout(3_000L) {
            mcpServer.serverState.first { it.isRunning && it.port != null }
        }
        val token = sessionManager.readMcpBearerTokenForLocalUi()!!
        return runningState.port!! to token
    }

    private fun mcpListToolsWithParamNames(port: Int, token: String): Map<String, Set<String>> {
        val resp = sendMcpJson(port, token, """{"jsonrpc":"2.0","id":1,"method":"tools/list"}""")
        return resp["result"]!!.jsonObject["tools"]!!.jsonArray.associate { elem ->
            val obj = elem.jsonObject
            val name = obj["name"]!!.jsonPrimitive.content
            val props = obj["inputSchema"]?.jsonObject?.get("properties")?.jsonObject?.keys.orEmpty() - "requestId"
            name to props
        }
    }

    private fun mcpCallTool(port: Int, token: String, toolName: String, args: Map<String, String>): McpCallOutcome {
        val payload = buildJsonObject {
            put("jsonrpc", "2.0")
            put("id", 2)
            put("method", "tools/call")
            put("params", buildJsonObject {
                put("name", toolName)
                put("arguments", buildJsonObject { args.forEach { (k, v) -> put(k, JsonPrimitive(v)) } })
            })
        }.toString()
        val resp = sendMcpJson(port, token, payload)
        val resultObj = resp["result"]!!.jsonObject
        val isError = resultObj["isError"]?.jsonPrimitive?.booleanOrNull == true
        val text = resultObj["content"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content
        val errorCode = runCatching {
            AutomationJson.parseToJsonElement(text).jsonObject["errorCode"]?.jsonPrimitive?.content
        }.getOrNull()
        return McpCallOutcome(isError = isError, text = text, errorCode = errorCode)
    }

    private fun sendMcpJson(port: Int, token: String, jsonBody: String): JsonObject {
        val bodyBytes = jsonBody.toByteArray(StandardCharsets.UTF_8)
        val request = buildString {
            append("POST /mcp HTTP/1.1\r\n")
            append("Host: localhost:$port\r\n")
            append("Authorization: Bearer $token\r\n")
            append("Content-Type: application/json\r\n")
            append("Content-Length: ${bodyBytes.size}\r\n")
            append("Connection: close\r\n\r\n")
        }.toByteArray(StandardCharsets.ISO_8859_1) + bodyBytes

        Socket(InetAddress.getLoopbackAddress(), port).use { socket ->
            socket.soTimeout = 5_000
            socket.getOutputStream().write(request)
            socket.getOutputStream().flush()
            val out = ByteArrayOutputStream()
            val buf = ByteArray(4096)
            val input = socket.getInputStream()
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                out.write(buf, 0, n)
            }
            val raw = out.toString(StandardCharsets.UTF_8.name())
            val split = raw.indexOf("\r\n\r\n")
            assertTrue("Malformed HTTP response from MCP server", split >= 0)
            return AutomationJson.parseToJsonElement(raw.substring(split + 4)).jsonObject
        }
    }
}
