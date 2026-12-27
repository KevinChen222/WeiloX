package com.amplayer.navidrome.core.automation

import com.amplayer.navidrome.core.automation.agent.AgentMutationLedgerStore
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsSnapshotReader
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsSnapshotResponse
import com.amplayer.navidrome.core.automation.mcp.McpJsonRpcHandler
import com.amplayer.navidrome.core.automation.navigation.UiAssertResponse
import com.amplayer.navidrome.core.automation.navigation.UiAutomationEngine
import com.amplayer.navidrome.core.automation.navigation.UiChildrenResponse
import com.amplayer.navidrome.core.automation.navigation.UiNavigationResult
import com.amplayer.navidrome.core.automation.navigation.UiPlanResponse
import com.amplayer.navidrome.core.automation.navigation.UiTargetDetailResponse
import com.amplayer.navidrome.core.automation.navigation.UiTargetsResponse
import com.amplayer.navidrome.core.automation.navigation.UiVisibleResponse
import com.amplayer.navidrome.core.automation.navigation.UiWaitResponse
import com.amplayer.navidrome.core.automation.protocol.AutomationErrorCodes
import com.amplayer.navidrome.core.automation.protocol.AutomationErrorResponse
import com.amplayer.navidrome.core.automation.protocol.AutomationJson
import com.amplayer.navidrome.core.automation.protocol.AutomationRequestRegistry
import com.amplayer.navidrome.core.automation.protocol.CancelRequestResponse
import com.amplayer.navidrome.core.automation.protocol.CapabilitiesResponse
import com.amplayer.navidrome.core.automation.protocol.DiagnosticsSourcesResponse
import com.amplayer.navidrome.core.automation.protocol.MutationStatus
import com.amplayer.navidrome.core.automation.protocol.RequestsListResponse
import com.amplayer.navidrome.core.automation.protocol.StateResponse
import com.amplayer.navidrome.core.automation.registry.ToolRegistry
import com.amplayer.navidrome.core.automation.session.AdbAutomationScope
import com.amplayer.navidrome.core.automation.session.AdbAutomationSessionManager
import com.amplayer.navidrome.core.automation.session.AdbPreAuthSessionController
import com.amplayer.navidrome.core.automation.session.AdbPreAuthStore
import com.amplayer.navidrome.core.automation.session.AdbSessionStatusSnapshot
import com.amplayer.navidrome.core.automation.session.AutomationLifecycleGuard
import com.amplayer.navidrome.core.automation.session.MonotonicClock
import com.amplayer.navidrome.core.automation.spi.AutomationCommandExtension
import com.amplayer.navidrome.core.automation.spi.AutomationCommandRequest
import com.amplayer.navidrome.core.automation.spi.AutomationCommandResult
import com.amplayer.navidrome.core.automation.spi.AutomationDiagnosticsCatalog
import com.amplayer.navidrome.core.automation.spi.AutomationHostStateProvider
import com.amplayer.navidrome.core.automation.spi.AutomationHostStateSnapshot
import com.amplayer.navidrome.core.automation.spi.UiActionExecutionOutcome
import com.amplayer.navidrome.core.automation.spi.UiAutomationHostBridge
import com.amplayer.navidrome.core.automation.spi.UiChildrenPage
import com.amplayer.navidrome.core.automation.spi.UiHostSnapshot
import com.amplayer.navidrome.core.automation.spi.UiStepExecutionOutcome
import com.amplayer.navidrome.core.automation.spi.UiTargetInspection
import com.amplayer.navidrome.core.automation.transport.DebugNavigationRouteHandler
import com.amplayer.navidrome.core.automation.transport.DebugProviderDispatcher
import com.amplayer.navidrome.core.automation.transport.DebugSessionCallHandler
import com.amplayer.navidrome.core.automation.transport.DebugToolInvokeHandler
import com.amplayer.navidrome.core.common.diagnostics.DiagnosticsGate
import com.amplayer.navidrome.core.common.diagnostics.DiagnosticsSource
import com.amplayer.navidrome.core.common.diagnostics.DiagnosticsSourceDescriptor
import com.amplayer.navidrome.core.common.diagnostics.diagnosticsCorrelation
import java.io.File
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DebugProviderDispatcherTest {

    @get:Rule
    val tempFolder: TemporaryFolder = TemporaryFolder()

    private class FakeClock(var nowMs: Long = 10_000L) : MonotonicClock {
        override fun elapsedRealtimeMillis(): Long = nowMs
    }

    @Before
    fun setUp() {
        DiagnosticsGate.reset()
    }

    @After
    fun tearDown() {
        DiagnosticsGate.reset()
    }

    @Test
    fun `inactive session returns capabilities inactive and session_inactive on protected routes`() = runTest {
        val clock = FakeClock()
        val sessionManager = AdbAutomationSessionManager(clock)
        val guard = AutomationLifecycleGuard(sessionManager, clock)
        val registry = AutomationRequestRegistry.createForTesting(clock, sessionManager)
        val dispatcher = DebugProviderDispatcher.createForTesting(sessionManager, guard, registry)

        val capsResult = dispatcher.dispatchReadUri("/v1/capabilities")
        assertTrue(capsResult.ok)
        val caps = AutomationJson.decodeFromString<CapabilitiesResponse>(capsResult.json)
        assertFalse(caps.sessionActive)
        assertTrue(caps.grantedScopes.isEmpty())
        assertTrue("session_status" in caps.supportedMethods)
        assertTrue("start_session" in caps.supportedMethods)
        assertTrue("renew_session" in caps.supportedMethods)
        assertTrue("stop_session" in caps.supportedMethods)

        for (path in listOf("/v1/state", "/v1/requests", "/v1/result/req-1", "/v1/diagnostics/sources")) {
            val res = dispatcher.dispatchReadUri(path)
            assertFalse("Expected $path to fail when inactive", res.ok)
            assertEquals(AutomationErrorCodes.SESSION_INACTIVE, res.errorCode)
        }

        val callRes = dispatcher.dispatchCall("act", "navigation.back")
        assertFalse(callRes.ok)
        assertEquals(AutomationErrorCodes.SESSION_INACTIVE, callRes.errorCode)
    }

    @Test
    fun `enforces independent scopes across state diagnostics requests result and act`() = runTest {
        val clock = FakeClock()
        val sessionManager = AdbAutomationSessionManager(clock)
        // Diagnostics-only session: can query /v1/diagnostics/sources, /v1/requests, /v1/result/<id>,
        // but NOT /v1/state (needs UI_READ_NAV) or act (needs UI_ACT).
        sessionManager.startSession(setOf(AdbAutomationScope.DIAGNOSTICS))
        val guard = AutomationLifecycleGuard(sessionManager, clock)
        guard.onForegroundChanged(true)
        guard.onWindowFocusChanged(true)
        val registry = AutomationRequestRegistry.createForTesting(clock, sessionManager)
        registry.register("diag-req-1", "diagnostics:snapshot")
        registry.completeSuccess("diag-req-1", """{"ok":true,"source":"playback.core"}""")

        val source = object : DiagnosticsSource {
            override val descriptor = DiagnosticsSourceDescriptor(
                id = "playback.core",
                domain = "playback",
                gateBit = DiagnosticsGate.BIT_PLAYBACK,
                summary = "Playback state diagnostics",
            )

            override suspend fun collectSnapshotJson(correlationId: String?, maxBytes: Int): String = "{}"
        }
        val dispatcher = DebugProviderDispatcher.createForTesting(
            sessionManager = sessionManager,
            lifecycleGuard = guard,
            requestRegistry = registry,
            diagnosticsCatalog = object : AutomationDiagnosticsCatalog {
                override fun listSources(): List<DiagnosticsSource> = listOf(source)
            },
            hostStateProvider = object : AutomationHostStateProvider {
                override fun currentHostState() = AutomationHostStateSnapshot(
                    currentRoute = "library.albums",
                    activeServerId = "srv-1",
                    playbackState = "PLAYING",
                )
            },
        )

        // /v1/requests and /v1/result/<id> succeed under diagnostics-only session.
        val reqList = dispatcher.dispatchReadUri("/v1/requests")
        assertTrue(reqList.ok)
        assertEquals(1, AutomationJson.decodeFromString<RequestsListResponse>(reqList.json).totalCount)
        val reqResult = dispatcher.dispatchReadUri("/v1/result/diag-req-1")
        assertTrue(reqResult.ok)

        // /v1/state requires UI_READ_NAV.
        val stateDenied = dispatcher.dispatchReadUri("/v1/state")
        assertFalse(stateDenied.ok)
        assertEquals(AutomationErrorCodes.SCOPE_DENIED, stateDenied.errorCode)

        // Grant UI_READ_NAV -> /v1/state works (including read-only settings.adb_test_session).
        sessionManager.setScopeEnabled(AdbAutomationScope.UI_READ_NAV, true)
        val stateRes = dispatcher.dispatchReadUri(
            "/v1/state",
            mapOf("target" to "settings.adb_test_session"),
        )
        assertTrue(stateRes.ok)
        val state = AutomationJson.decodeFromString<StateResponse>(stateRes.json)
        assertEquals("library.albums", state.currentRoute)
        assertEquals("srv-1", state.activeServerId)
        assertTrue(state.isForeground)

        // Reading raw MCP token via /v1/state?target=... is forbidden.
        val tokenRead = dispatcher.dispatchReadUri(
            "/v1/state",
            mapOf("target" to "settings.adb_test_session.mcp_token"),
        )
        assertFalse(tokenRead.ok)
        assertEquals(AutomationErrorCodes.SELF_ELEVATION_FORBIDDEN, tokenRead.errorCode)

        // Diagnostics sources reflect gate state.
        DiagnosticsGate.enable(DiagnosticsGate.BIT_PLAYBACK)
        val diagOk = dispatcher.dispatchReadUri("/v1/diagnostics/sources")
        assertTrue(diagOk.ok)
        val diagDto = AutomationJson.decodeFromString<DiagnosticsSourcesResponse>(diagOk.json)
        assertEquals(DiagnosticsGate.BIT_PLAYBACK, diagDto.activeGateMask)
        assertEquals(1, diagDto.sources.size)
        assertTrue(diagDto.sources.single().active)

        // UI_ACT missing -> act returns scope_denied even when UI_READ_NAV is granted; once granted -> not_implemented.
        val actDenied = dispatcher.dispatchCall("act", "navigation.back")
        assertFalse(actDenied.ok)
        assertEquals(AutomationErrorCodes.SCOPE_DENIED, actDenied.errorCode)

        sessionManager.setScopeEnabled(AdbAutomationScope.UI_ACT, true)
        val actNotImpl = dispatcher.dispatchCall("act", "navigation.back")
        assertFalse(actNotImpl.ok)
        assertEquals(AutomationErrorCodes.NOT_IMPLEMENTED, actNotImpl.errorCode)

        // Active session with zero scopes rejects /v1/requests and /v1/result/<id>.
        sessionManager.setScopes(emptySet())
        val noScopeRequests = dispatcher.dispatchReadUri("/v1/requests")
        assertFalse(noScopeRequests.ok)
        assertEquals(AutomationErrorCodes.SCOPE_DENIED, noScopeRequests.errorCode)
    }

    @Test
    fun `act uses arg as targetId defaults action to click enforces SelfElevationGuard and delegates to extensions`() = runTest {
        val clock = FakeClock()
        val sessionManager = AdbAutomationSessionManager(clock)
        sessionManager.startSession(setOf(AdbAutomationScope.UI_READ_NAV, AdbAutomationScope.UI_ACT))
        val guard = AutomationLifecycleGuard(sessionManager, clock)
        val registry = AutomationRequestRegistry.createForTesting(clock, sessionManager)

        var seenCorrelationId: String? = null
        var seenRequest: AutomationCommandRequest? = null
        val uiActExtension = object : AutomationCommandExtension {
            override val extensionId: String = "ui.act"
            override val supportedActions: Set<String> = setOf("click", "set_slider")
            override val requiredScopes: Set<AdbAutomationScope> = setOf(AdbAutomationScope.UI_ACT)

            override suspend fun execute(request: AutomationCommandRequest): AutomationCommandResult {
                seenCorrelationId = currentCoroutineContext().diagnosticsCorrelation()?.correlationId
                seenRequest = request
                return AutomationCommandResult(
                    ok = true,
                    payloadJson = """{"ok":true,"action":"${request.action}","target":"${request.target}"}""",
                    mutationCommitted = true,
                    committedTargetKind = "ui_control",
                    committedSanitizedSummary = "clicked ${request.target}",
                )
            }
        }
        val dispatcher = DebugProviderDispatcher.createForTesting(
            sessionManager = sessionManager,
            lifecycleGuard = guard,
            requestRegistry = registry,
            commandExtensions = setOf(uiActExtension),
        )

        // Both wire forms targeting settings.adb_test_session must fail with self_elevation_forbidden.
        val elevationArgTarget = dispatcher.dispatchCall(
            method = "act",
            arg = "settings.adb_test_session",
        )
        assertFalse(elevationArgTarget.ok)
        assertEquals(AutomationErrorCodes.SELF_ELEVATION_FORBIDDEN, elevationArgTarget.errorCode)
        assertEquals(
            AutomationErrorCodes.SELF_ELEVATION_FORBIDDEN,
            AutomationJson.decodeFromString<AutomationErrorResponse>(elevationArgTarget.json).errorCode,
        )

        val elevationExtraTarget = dispatcher.dispatchCall(
            method = "act",
            arg = "click",
            extras = mapOf("target" to "settings.adb_test_session"),
        )
        assertFalse(elevationExtraTarget.ok)
        assertEquals(AutomationErrorCodes.SELF_ELEVATION_FORBIDDEN, elevationExtraTarget.errorCode)

        // Wire contract: arg = targetId, omitted action defaults to "click".
        val defaultClickRes = dispatcher.dispatchCall(
            method = "act",
            arg = "now_playing.play_pause",
            extras = mapOf("requestId" to "req-play-1"),
        )
        assertTrue(defaultClickRes.ok)
        assertEquals("req-play-1", seenCorrelationId)
        assertEquals("click", seenRequest?.action)
        assertEquals("now_playing.play_pause", seenRequest?.target)
        assertEquals(MutationStatus.COMMITTED, registry.getSummary("req-play-1")?.mutationStatus)

        // Explicit action in extras overrides default "click".
        val sliderRes = dispatcher.dispatchCall(
            method = "act",
            arg = "now_playing.seek_slider",
            extras = mapOf("action" to "set_slider", "value" to "0.5", "requestId" to "req-slider-1"),
        )
        assertTrue(sliderRes.ok)
        assertEquals("set_slider", seenRequest?.action)
        assertEquals("now_playing.seek_slider", seenRequest?.target)

        // Fallback: --extra targetId without --arg or --extra action defaults to click, and empty act hints --arg <targetId>.
        val targetIdFallback = dispatcher.dispatchCall(
            method = "act",
            arg = null,
            extras = mapOf("targetId" to "now_playing.play_pause", "requestId" to "req-tid-fallback"),
        )
        assertTrue(targetIdFallback.ok)
        assertEquals("click", seenRequest?.action)
        assertEquals("now_playing.play_pause", seenRequest?.target)

        val missingTargetAct = dispatcher.dispatchCall(method = "act", arg = null, extras = emptyMap())
        assertFalse(missingTargetAct.ok)
        assertEquals(AutomationErrorCodes.BAD_REQUEST, missingTargetAct.errorCode)
        assertTrue(missingTargetAct.json.contains("--arg <targetId>"))

        // /v1/result/req-play-1 returns the recorded payload.
        val readResult = dispatcher.dispatchReadUri("/v1/result/req-play-1")
        assertTrue(readResult.ok)
        assertEquals("""{"ok":true,"action":"click","target":"now_playing.play_pause"}""", readResult.json)

        // Cancel on committed request preserves it (cancelled = false).
        val cancelCommitted = dispatcher.dispatchCall("cancel", "req-play-1")
        assertTrue(cancelCommitted.ok)
        assertFalse(AutomationJson.decodeFromString<CancelRequestResponse>(cancelCommitted.json).cancelled)

        // Cancel on running request cancels cleanly.
        registry.register("req-run-2", "act:click")
        registry.markRunning("req-run-2")
        val cancelRunning = dispatcher.dispatchCall("cancel", "req-run-2")
        assertTrue(cancelRunning.ok)
        assertTrue(AutomationJson.decodeFromString<CancelRequestResponse>(cancelRunning.json).cancelled)

        // Invalid requestId on /v1/result/<id> returns invalid_request_id.
        val badId = dispatcher.dispatchReadUri("/v1/result/bad id!")
        assertFalse(badId.ok)
        assertEquals(AutomationErrorCodes.INVALID_REQUEST_ID, badId.errorCode)

        // Unknown call method returns not_implemented.
        val unknownMethod = dispatcher.dispatchCall("unknown_op")
        assertFalse(unknownMethod.ok)
        assertEquals(AutomationErrorCodes.NOT_IMPLEMENTED, unknownMethod.errorCode)
    }

    @Test
    fun `session call methods support status start renew and stop through dispatcher`() = runTest {
        val clock = FakeClock()
        val wallMs = 5_000_000L
        val sessionManager = AdbAutomationSessionManager(clock)
        val guard = AutomationLifecycleGuard(sessionManager, clock)
        guard.onForegroundChanged(true)
        guard.onWindowFocusChanged(true)
        val registry = AutomationRequestRegistry.createForTesting(clock, sessionManager)
        val preAuthStore = AdbPreAuthStore(
            storageFile = File(tempFolder.root, AdbPreAuthStore.FILE_NAME),
            wallClockMs = { wallMs },
        )
        preAuthStore.setSessionDurationMinutes(30)
        preAuthStore.setAllowedScopes(
            setOf(
                AdbAutomationScope.UI_READ_NAV,
                AdbAutomationScope.DIAGNOSTICS,
                AdbAutomationScope.PLUGIN_INSTALL,
            ),
        )
        preAuthStore.setEnabled(true)

        val controller = AdbPreAuthSessionController.createForTesting(
            preAuthStore = preAuthStore,
            sessionManager = sessionManager,
            lifecycleGuard = guard,
            wallClockMs = { wallMs },
        )
        val dispatcher = DebugProviderDispatcher.createForTesting(
            sessionManager = sessionManager,
            lifecycleGuard = guard,
            requestRegistry = registry,
            sessionCallHandler = DebugSessionCallHandler(controller),
        )

        // session_status works even while inactive.
        val statusRes = dispatcher.dispatchCall("session_status")
        assertTrue(statusRes.ok)
        val inactiveStatus = AutomationJson.decodeFromString<AdbSessionStatusSnapshot>(statusRes.json)
        assertFalse(inactiveStatus.sessionActive)
        assertTrue(inactiveStatus.preAuthEffective)

        // Invalid durationMin / unknown scope return bad_request.
        assertEquals(
            AutomationErrorCodes.BAD_REQUEST,
            dispatcher.dispatchCall("start_session", extras = mapOf("durationMin" to "abc")).errorCode,
        )
        assertEquals(
            AutomationErrorCodes.BAD_REQUEST,
            dispatcher.dispatchCall("start_session", extras = mapOf("scopes" to "nonexistent_scope")).errorCode,
        )

        // Forbidden scope returns self_elevation_forbidden.
        assertEquals(
            AutomationErrorCodes.SELF_ELEVATION_FORBIDDEN,
            dispatcher.dispatchCall("start_session", extras = mapOf("scopes" to "mcp_loopback")).errorCode,
        )

        // Start session with optional durationMin and comma-separated scopes.
        val startRes = dispatcher.dispatchCall(
            method = "start_session",
            extras = mapOf("durationMin" to "15", "scopes" to "ui_read_nav,diagnostics"),
        )
        assertTrue(startRes.ok)
        val startedStatus = AutomationJson.decodeFromString<AdbSessionStatusSnapshot>(startRes.json)
        assertTrue(startedStatus.sessionActive)
        assertEquals(15L * 60_000L, startedStatus.remainingDurationMs)
        assertEquals(listOf("diagnostics", "ui_read_nav"), startedStatus.grantedScopes)

        // renew_session denied while allowAutoRenew == false, then succeeds once enabled.
        assertEquals(
            AutomationErrorCodes.AUTO_RENEW_DISABLED,
            dispatcher.dispatchCall("renew_session").errorCode,
        )
        preAuthStore.setAllowAutoRenew(true)
        val renewRes = dispatcher.dispatchCall("renew_session", extras = mapOf("durationMin" to "10"))
        assertTrue(renewRes.ok)
        val renewedStatus = AutomationJson.decodeFromString<AdbSessionStatusSnapshot>(renewRes.json)
        assertEquals(25L * 60_000L, renewedStatus.remainingDurationMs)

        // stop_session stops live session while preserving pre-auth.
        val stopRes = dispatcher.dispatchCall("stop_session", extras = mapOf("reason" to "done_testing"))
        assertTrue(stopRes.ok)
        val stoppedStatus = AutomationJson.decodeFromString<AdbSessionStatusSnapshot>(stopRes.json)
        assertFalse(stoppedStatus.sessionActive)
        assertTrue(stoppedStatus.preAuthEffective)
    }

    @Test
    fun `navigation read routes and call methods enforce scopes and delegate to UiAutomationEngine`() = runTest {
        val clock = FakeClock()
        val sessionManager = AdbAutomationSessionManager(clock)
        sessionManager.startSession(setOf(AdbAutomationScope.UI_READ_NAV))
        val guard = AutomationLifecycleGuard(sessionManager, clock)
        guard.onForegroundChanged(true)
        guard.onWindowFocusChanged(true)
        val registry = AutomationRequestRegistry.createForTesting(clock, sessionManager)

        var snap = UiHostSnapshot(revision = 4L, currentPage = "home", currentTab = "home")
        val bridge = object : UiAutomationHostBridge {
            override fun currentSnapshot(): UiHostSnapshot = snap
            override fun listVisibleElements() = emptyList<com.amplayer.navidrome.core.automation.navigation.UiVisibleElement>()
            override suspend fun listChildren(parentId: String, params: Map<String, String>) = UiChildrenPage()
            override suspend fun executeStep(step: com.amplayer.navidrome.core.automation.navigation.UiNavStepSpec): UiStepExecutionOutcome {
                snap = snap.copy(revision = snap.revision + 1L, currentPage = step.to, currentTab = if (step.to.startsWith("library")) "library" else snap.currentTab)
                return UiStepExecutionOutcome(ok = true, newPage = step.to)
            }
            override suspend fun waitForSettled(timeoutMs: Long): Boolean = true
            override suspend fun inspectTarget(targetId: String, params: Map<String, String>) =
                UiTargetInspection(found = true, visible = true, enabled = true, settled = true)
            override suspend fun executeAction(targetId: String, action: String, params: Map<String, String>) =
                UiActionExecutionOutcome(ok = true, actionExecuted = true)
        }
        val engine = UiAutomationEngine.createForTesting(sessionManager, guard, registry, bridge, clock)
        val navHandler = DebugNavigationRouteHandler(sessionManager, engine)
        val dispatcher = DebugProviderDispatcher.createForTesting(
            sessionManager = sessionManager,
            lifecycleGuard = guard,
            requestRegistry = registry,
            navigationRouteHandler = navHandler,
        )

        val caps = AutomationJson.decodeFromString<CapabilitiesResponse>(dispatcher.dispatchReadUri("/v1/capabilities").json)
        assertTrue("/v1/targets" in caps.supportedEndpoints)
        assertTrue("/v1/visible" in caps.supportedEndpoints)
        assertTrue("goto" in caps.supportedMethods)
        assertTrue("plan" in caps.supportedMethods)

        val targetsRes = dispatcher.dispatchReadUri("/v1/targets", mapOf("q" to "player"))
        assertTrue(targetsRes.ok)
        assertTrue(AutomationJson.decodeFromString<UiTargetsResponse>(targetsRes.json).totalCount >= 5)

        val detailRes = dispatcher.dispatchReadUri("/v1/targets/settings.adb_test_session")
        assertTrue(detailRes.ok)
        assertTrue(AutomationJson.decodeFromString<UiTargetDetailResponse>(detailRes.json).target.protectedFromMutation)

        val visibleRes = dispatcher.dispatchReadUri("/v1/visible")
        assertTrue(visibleRes.ok)
        assertEquals("home", AutomationJson.decodeFromString<UiVisibleResponse>(visibleRes.json).page)

        val childrenRes = dispatcher.dispatchReadUri("/v1/children/library.playlists")
        assertTrue(childrenRes.ok)
        assertEquals("library.playlists", AutomationJson.decodeFromString<UiChildrenResponse>(childrenRes.json).parentId)

        val planRes = dispatcher.dispatchCall("plan", "library.albums")
        assertTrue(planRes.ok)
        assertTrue(AutomationJson.decodeFromString<UiPlanResponse>(planRes.json).reachable)

        val gotoRes = dispatcher.dispatchCall("goto", "library.albums")
        assertTrue(gotoRes.ok)
        val gotoDto = AutomationJson.decodeFromString<UiNavigationResult>(gotoRes.json)
        assertFalse(gotoDto.actionExecuted)
        assertEquals("library.albums", gotoDto.page)

        val waitRes = dispatcher.dispatchCall("wait", "library.albums", mapOf("condition" to "page"))
        assertTrue(waitRes.ok)
        assertTrue(AutomationJson.decodeFromString<UiWaitResponse>(waitRes.json).met)

        val assertRes = dispatcher.dispatchCall("assert", "library.albums", mapOf("visible" to "true"))
        assertTrue(assertRes.ok)
        assertTrue(AutomationJson.decodeFromString<UiAssertResponse>(assertRes.json).okAssertion)

        // act requires UI_ACT scope; once granted, protected target still fails with self_elevation_forbidden.
        assertEquals(AutomationErrorCodes.SCOPE_DENIED, dispatcher.dispatchCall("act", "library.albums").errorCode)
        sessionManager.setScopeEnabled(AdbAutomationScope.UI_ACT, true)
        assertEquals(
            AutomationErrorCodes.SELF_ELEVATION_FORBIDDEN,
            dispatcher.dispatchCall("act", "settings.adb_test_session").errorCode,
        )
        val actOk = dispatcher.dispatchCall("act", "library.albums", mapOf("action" to "click"))
        assertTrue(actOk.ok)
        assertTrue(AutomationJson.decodeFromString<UiNavigationResult>(actOk.json).actionExecuted)
    }

    @Test
    fun `direct diagnostics snapshot route and tool transiently enable gate restore cleanly and enforce parity across ADB and MCP`() = runTest {
        val clock = FakeClock()
        val sessionManager = AdbAutomationSessionManager(clock)
        sessionManager.startSession(setOf(AdbAutomationScope.UI_READ_NAV))
        val guard = AutomationLifecycleGuard(sessionManager, clock)
        val registry = AutomationRequestRegistry.createForTesting(clock, sessionManager)

        var seenCorrelationId: String? = null
        var shouldFail = false
        val scrobbleSource = object : DiagnosticsSource {
            override val descriptor = DiagnosticsSourceDescriptor(
                id = "playback.scrobble",
                domain = "playback",
                gateBit = DiagnosticsGate.BIT_PLAYBACK,
                summary = "Redacted scrobble diagnostics",
            )

            override suspend fun collectSnapshotJson(correlationId: String?, maxBytes: Int): String {
                seenCorrelationId = correlationId
                if (shouldFail) throw IllegalStateException("simulated_collect_failure")
                val active = DiagnosticsGate.isEnabled(DiagnosticsGate.BIT_PLAYBACK)
                return """{"sourceId":"playback.scrobble","active":$active,"deliveredItemsCount":4}"""
            }
        }
        val catalog = object : AutomationDiagnosticsCatalog {
            override fun listSources(): List<DiagnosticsSource> = listOf(scrobbleSource)
        }
        val snapshotReader = DiagnosticsSnapshotReader(catalog)
        val toolRegistry = ToolRegistry.createForTesting(setOf(snapshotReader.asToolContributor()))
        val ledgerStore = AgentMutationLedgerStore.createForTesting(File(tempFolder.root, "ledger.json"))
        val invokeHandler = DebugToolInvokeHandler(toolRegistry, registry, guard, ledgerStore)
        val uiEngine = UiAutomationEngine.createForTesting(sessionManager, guard, registry, null, clock)
        val mcpHandler = McpJsonRpcHandler.createForTesting(
            sessionManager = sessionManager,
            lifecycleGuard = guard,
            requestRegistry = registry,
            toolRegistry = toolRegistry,
            toolInvokeHandler = invokeHandler,
            uiAutomationEngine = uiEngine,
        )
        val dispatcher = DebugProviderDispatcher.createForTesting(
            sessionManager = sessionManager,
            lifecycleGuard = guard,
            requestRegistry = registry,
            diagnosticsCatalog = catalog,
            toolInvokeHandler = invokeHandler,
        )

        // Capabilities advertises direct snapshot route.
        val caps = AutomationJson.decodeFromString<CapabilitiesResponse>(dispatcher.dispatchReadUri("/v1/capabilities").json)
        assertTrue("/v1/diagnostics/snapshot/<sourceId>" in caps.supportedEndpoints)

        // Missing DIAGNOSTICS scope -> 403 scope_denied on route and ADB invoke.
        val deniedRoute = dispatcher.dispatchReadUri("/v1/diagnostics/snapshot/playback.scrobble")
        assertFalse(deniedRoute.ok)
        assertEquals(AutomationErrorCodes.SCOPE_DENIED, deniedRoute.errorCode)
        assertEquals(DiagnosticsGate.BIT_NONE, DiagnosticsGate.activeMask)

        val deniedTool = dispatcher.dispatchCall(
            "invoke",
            DiagnosticsSnapshotReader.TOOL_ID,
            mapOf("sourceId" to "playback.scrobble"),
        )
        assertFalse(deniedTool.ok)
        assertEquals(AutomationErrorCodes.SCOPE_DENIED, deniedTool.errorCode)

        // Grant DIAGNOSTICS -> route transiently enables BIT_PLAYBACK, returns parsed snapshot, and restores gate to BIT_NONE.
        sessionManager.setScopeEnabled(AdbAutomationScope.DIAGNOSTICS, true)
        val okRoute = dispatcher.dispatchReadUri(
            "/v1/diagnostics/snapshot/playback.scrobble",
            mapOf("correlationId" to "corr-direct-1"),
        )
        assertTrue(okRoute.ok)
        assertEquals(DiagnosticsGate.BIT_NONE, DiagnosticsGate.activeMask)
        assertEquals("corr-direct-1", seenCorrelationId)
        val routeDto = AutomationJson.decodeFromString<DiagnosticsSnapshotResponse>(okRoute.json)
        assertTrue(routeDto.gateTransientlyEnabled)
        assertEquals("playback.scrobble", routeDto.sourceId)
        val routeSnapshot = routeDto.snapshot!!.jsonObject
        assertTrue(routeSnapshot["active"]!!.jsonPrimitive.boolean)
        assertEquals(4L, routeSnapshot["deliveredItemsCount"]!!.jsonPrimitive.long)

        // Pre-existing gate bit is preserved (gateTransientlyEnabled = false, bit stays ON).
        DiagnosticsGate.enable(DiagnosticsGate.BIT_PLAYBACK)
        val preserved = dispatcher.dispatchReadUri("/v1/diagnostics/snapshot/playback.scrobble")
        assertTrue(preserved.ok)
        assertFalse(AutomationJson.decodeFromString<DiagnosticsSnapshotResponse>(preserved.json).gateTransientlyEnabled)
        assertTrue(DiagnosticsGate.isEnabled(DiagnosticsGate.BIT_PLAYBACK))
        DiagnosticsGate.reset()

        // Failure inside collectSnapshotJson still restores gate cleanly.
        shouldFail = true
        val failed = dispatcher.dispatchReadUri("/v1/diagnostics/snapshot/playback.scrobble")
        assertFalse(failed.ok)
        assertEquals(AutomationErrorCodes.EXECUTION_FAILED, failed.errorCode)
        assertEquals(DiagnosticsGate.BIT_NONE, DiagnosticsGate.activeMask)
        shouldFail = false

        // Unknown source -> 404 not_found.
        val missing = dispatcher.dispatchReadUri("/v1/diagnostics/snapshot/does.not.exist")
        assertFalse(missing.ok)
        assertEquals(AutomationErrorCodes.NOT_FOUND, missing.errorCode)

        // ADB invoke tool parity.
        val invokeOk = dispatcher.dispatchCall(
            "invoke",
            DiagnosticsSnapshotReader.TOOL_ID,
            mapOf("sourceId" to "playback.scrobble", "requestId" to "req-snap-tool-1"),
        )
        assertTrue(invokeOk.ok)
        assertEquals(DiagnosticsGate.BIT_NONE, DiagnosticsGate.activeMask)
        assertEquals("req-snap-tool-1", seenCorrelationId)
        val invokeDto = AutomationJson.decodeFromString<DiagnosticsSnapshotResponse>(invokeOk.json)
        assertEquals(4L, invokeDto.snapshot!!.jsonObject["deliveredItemsCount"]!!.jsonPrimitive.long)

        // Loopback MCP tools/list & tools/call parity.
        sessionManager.setScopeEnabled(AdbAutomationScope.MCP_LOOPBACK, true)
        val listReq = """{"jsonrpc":"2.0","id":1,"method":"tools/list"}""".toByteArray()
        val listResp = AutomationJson.parseToJsonElement(String(mcpHandler.handleRequest(listReq).body)).jsonObject
        val toolNames = listResp["result"]!!.jsonObject["tools"]!!.jsonArray
            .map { it.jsonObject["name"]!!.jsonPrimitive.content }
        assertTrue(DiagnosticsSnapshotReader.TOOL_ID in toolNames)

        val callReq = """{"jsonrpc":"2.0","id":2,"method":"tools/call","params":{"name":"diagnostics.snapshot","arguments":{"sourceId":"playback.scrobble"}}}""".toByteArray()
        val callResp = AutomationJson.parseToJsonElement(String(mcpHandler.handleRequest(callReq).body)).jsonObject
        val mcpResult = callResp["result"]!!.jsonObject
        assertFalse(mcpResult["isError"]!!.jsonPrimitive.boolean)
        val mcpPayloadText = mcpResult["content"]!!.jsonArray.first().jsonObject["text"]!!.jsonPrimitive.content
        val mcpDto = AutomationJson.decodeFromString<DiagnosticsSnapshotResponse>(mcpPayloadText)
        assertEquals("playback.scrobble", mcpDto.sourceId)
        assertEquals(4L, mcpDto.snapshot!!.jsonObject["deliveredItemsCount"]!!.jsonPrimitive.long)
        assertEquals(DiagnosticsGate.BIT_NONE, DiagnosticsGate.activeMask)
    }
}
