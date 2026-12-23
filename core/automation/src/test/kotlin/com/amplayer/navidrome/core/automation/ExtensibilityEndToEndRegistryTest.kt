package com.amplayer.navidrome.core.automation

import com.amplayer.navidrome.core.automation.agent.AgentMutationLedgerStore
import com.amplayer.navidrome.core.automation.capture.ArtifactStreamOutcome
import com.amplayer.navidrome.core.automation.capture.DiagnosticsSessionCoordinator
import com.amplayer.navidrome.core.automation.capture.StreamingDiagnosticsZipPackager
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsClockSource
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsFrameDeltaRecord
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsFrameSampleSink
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsFrameSourceSampler
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsManifest
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsStartResponse
import com.amplayer.navidrome.core.automation.diagnostics.DiagnosticsStreamJson
import com.amplayer.navidrome.core.automation.mcp.McpJsonRpcHandler
import com.amplayer.navidrome.core.automation.navigation.UiAutomationEngine
import com.amplayer.navidrome.core.automation.navigation.UiNavStepSpec
import com.amplayer.navidrome.core.automation.navigation.UiNavigationPlanner
import com.amplayer.navidrome.core.automation.navigation.UiNavigationResult
import com.amplayer.navidrome.core.automation.navigation.UiPlanResponse
import com.amplayer.navidrome.core.automation.navigation.UiRectDp
import com.amplayer.navidrome.core.automation.navigation.UiTargetDescriptor
import com.amplayer.navidrome.core.automation.navigation.UiTargetDetailResponse
import com.amplayer.navidrome.core.automation.navigation.UiTargetParamSpec
import com.amplayer.navidrome.core.automation.navigation.UiTargetsResponse
import com.amplayer.navidrome.core.automation.navigation.UiVisibleElement
import com.amplayer.navidrome.core.automation.protocol.AutomationErrorCodes
import com.amplayer.navidrome.core.automation.protocol.AutomationJson
import com.amplayer.navidrome.core.automation.protocol.AutomationRequestRegistry
import com.amplayer.navidrome.core.automation.protocol.CapabilitiesResponse
import com.amplayer.navidrome.core.automation.protocol.DiagnosticsSourcesResponse
import com.amplayer.navidrome.core.automation.registry.ActionRegistry
import com.amplayer.navidrome.core.automation.registry.ActionsCatalogResponse
import com.amplayer.navidrome.core.automation.registry.AutomationActionAdapter
import com.amplayer.navidrome.core.automation.registry.AutomationActionAdapterDescriptor
import com.amplayer.navidrome.core.automation.registry.AutomationTargetType
import com.amplayer.navidrome.core.automation.registry.AutomationToolContributor
import com.amplayer.navidrome.core.automation.registry.AutomationToolDescriptor
import com.amplayer.navidrome.core.automation.registry.AutomationToolRequest
import com.amplayer.navidrome.core.automation.registry.AutomationToolResult
import com.amplayer.navidrome.core.automation.registry.NavigationNodeContributor
import com.amplayer.navidrome.core.automation.registry.NavigationNodeEdge
import com.amplayer.navidrome.core.automation.registry.NavigationRegistry
import com.amplayer.navidrome.core.automation.registry.NavigationStepHandler
import com.amplayer.navidrome.core.automation.registry.TargetCatalogContributor
import com.amplayer.navidrome.core.automation.registry.TargetRegistry
import com.amplayer.navidrome.core.automation.registry.ToolRegistry
import com.amplayer.navidrome.core.automation.registry.ToolSideEffectLevel
import com.amplayer.navidrome.core.automation.registry.ToolsCatalogResponse
import com.amplayer.navidrome.core.automation.session.AdbAutomationScope
import com.amplayer.navidrome.core.automation.session.AdbAutomationSessionManager
import com.amplayer.navidrome.core.automation.session.AutomationLifecycleGuard
import com.amplayer.navidrome.core.automation.session.MonotonicClock
import com.amplayer.navidrome.core.automation.spi.DefaultAutomationDiagnosticsCatalog
import com.amplayer.navidrome.core.automation.spi.UiActionExecutionOutcome
import com.amplayer.navidrome.core.automation.spi.UiAutomationHostBridge
import com.amplayer.navidrome.core.automation.spi.UiChildrenPage
import com.amplayer.navidrome.core.automation.spi.UiHostSnapshot
import com.amplayer.navidrome.core.automation.spi.UiStepExecutionOutcome
import com.amplayer.navidrome.core.automation.spi.UiTargetInspection
import com.amplayer.navidrome.core.automation.transport.DebugDiagnosticsRouteHandler
import com.amplayer.navidrome.core.automation.transport.DebugNavigationRouteHandler
import com.amplayer.navidrome.core.automation.transport.DebugProviderDispatcher
import com.amplayer.navidrome.core.automation.transport.DebugToolInvokeHandler
import com.amplayer.navidrome.core.common.diagnostics.DiagnosticsGate
import com.amplayer.navidrome.core.common.diagnostics.DiagnosticsSource
import com.amplayer.navidrome.core.common.diagnostics.DiagnosticsSourceDescriptor
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.zip.ZipInputStream
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ExtensibilityEndToEndRegistryTest {

    private companion object {
        const val EQ_PAGE_ID = "settings.playback.equalizer"
        const val EQ_SWITCH_ID = "settings.equalizer.enabled"
        const val EQ_SLIDER_ID = "settings.equalizer.band"
        const val EQ_STEP_ACTION = "open_equalizer"
        const val EQ_CUSTOM_ACTION = "equalizer.reset_curve"
        const val EQ_TOOL_ID = "set_equalizer"
        const val EQ_DIAG_SOURCE_ID = "equalizer.response"
        const val EQ_DIAG_GATE_BIT: Long = 1L shl 20
    }

    private lateinit var tempDir: File

    @Before
    fun setUp() {
        DiagnosticsGate.reset()
        tempDir = Files.createTempDirectory("extensibility-e2e-test").toFile()
    }

    @After
    fun tearDown() {
        DiagnosticsGate.reset()
        tempDir.deleteRecursively()
    }

    @Test
    fun `synthetic equalizer feature works end-to-end across all 5 registries ADB and MCP without core edits`() = runTest {
        var nowMs = 50_000L
        var nowMonoNanos = 10_000_000L
        val clock = MonotonicClock { nowMs }
        val clockSource = object : DiagnosticsClockSource {
            override fun monoNanos(): Long {
                nowMonoNanos += 16_000_000L
                return nowMonoNanos
            }

            override fun bootNanos(): Long = nowMonoNanos
            override fun wallEpochMs(): Long = 1_700_000_000_000L + nowMs
        }

        val sessionManager = AdbAutomationSessionManager(clock)
        sessionManager.startSession(
            scopes = setOf(
                AdbAutomationScope.UI_READ_NAV,
                AdbAutomationScope.UI_ACT,
                AdbAutomationScope.DIAGNOSTICS,
            ),
            enableMcpBridge = true,
        )
        val lifecycleGuard = AutomationLifecycleGuard(sessionManager, clock).apply {
            onForegroundChanged(true)
            onWindowFocusChanged(true)
            onKeyguardLockedChanged(false)
            onInteractiveChanged(true)
        }
        val requestRegistry = AutomationRequestRegistry.createForTesting(clock, sessionManager)

        // Synthetic test-only feature state (zero production hardcoding).
        var eqEnabled = false
        var eqBandGainDb = 0.0f
        var eqResetCalls = 0
        var eqNavHandlerCalls = 0
        var eqToolCalls = 0
        var observedGateMaskDuringSampling = 0L
        var liveSnapshot = UiHostSnapshot(revision = 10L, currentPage = "home", currentTab = "home")

        // 1. TargetCatalogContributor
        val eqTargetContributor = object : TargetCatalogContributor {
            override val contributorId: String = "test.equalizer.targets"
            override fun targets(): List<UiTargetDescriptor> = listOf(
                UiTargetDescriptor(
                    id = EQ_PAGE_ID,
                    category = "settings",
                    description = "Synthetic parametric equalizer settings page",
                    supportedActions = AutomationTargetType.PAGE.defaultActions,
                    supportedVia = listOf("settings"),
                    type = AutomationTargetType.PAGE.wireName,
                ),
                UiTargetDescriptor(
                    id = EQ_SWITCH_ID,
                    category = "settings",
                    description = "Master equalizer enable switch",
                    supportedActions = AutomationTargetType.SWITCH.defaultActions,
                    type = AutomationTargetType.SWITCH.wireName,
                ),
                UiTargetDescriptor(
                    id = EQ_SLIDER_ID,
                    category = "settings",
                    description = "Parametric equalizer band gain slider",
                    params = listOf(
                        UiTargetParamSpec(name = "frequency", type = "int", required = false, description = "Center frequency in Hz"),
                        UiTargetParamSpec(name = "gain", type = "number", required = true, description = "Band gain in dB", min = -12.0, max = 12.0),
                    ),
                    supportedActions = AutomationTargetType.SLIDER.defaultActions + EQ_CUSTOM_ACTION,
                    type = AutomationTargetType.SLIDER.wireName,
                ),
            )
        }

        // 2. NavigationNodeContributor + NavigationStepHandler
        val eqNavContributor = object : NavigationNodeContributor {
            override val contributorId: String = "test.equalizer.nav"
            override fun edges(): List<NavigationNodeEdge> = listOf(
                NavigationNodeEdge(
                    nodeId = EQ_PAGE_ID,
                    parentId = "settings",
                    entryAction = EQ_STEP_ACTION,
                ),
            )
        }
        val eqStepHandler = object : NavigationStepHandler {
            override val handlerId: String = "test.equalizer.step_handler"
            override fun supports(step: UiNavStepSpec): Boolean = step.action == EQ_STEP_ACTION
            override suspend fun execute(step: UiNavStepSpec): UiStepExecutionOutcome {
                eqNavHandlerCalls += 1
                liveSnapshot = liveSnapshot.copy(
                    revision = liveSnapshot.revision + 1L,
                    currentPage = EQ_PAGE_ID,
                    isSettingsOpen = true,
                    settingsSubPage = EQ_PAGE_ID,
                )
                return UiStepExecutionOutcome(ok = true, newPage = EQ_PAGE_ID)
            }
        }

        // 3. AutomationActionAdapter
        val eqResetAdapter = object : AutomationActionAdapter {
            override val adapterId: String = "test.equalizer.reset_curve_adapter"
            override val descriptor = AutomationActionAdapterDescriptor(
                action = EQ_CUSTOM_ACTION,
                description = "Reset all equalizer bands to 0.0 dB flat curve",
                targetTypes = listOf(AutomationTargetType.SLIDER.wireName, AutomationTargetType.PAGE.wireName),
            )

            override suspend fun execute(
                targetId: String,
                action: String,
                params: Map<String, String>,
            ): UiActionExecutionOutcome {
                eqResetCalls += 1
                eqBandGainDb = 0.0f
                return UiActionExecutionOutcome(
                    ok = true,
                    actionExecuted = true,
                    visible = true,
                    enabled = true,
                    value = "0.0",
                    mutationCommitted = true,
                )
            }
        }

        // 4. AutomationToolContributor
        val eqToolContributor = object : AutomationToolContributor {
            override val descriptor = AutomationToolDescriptor(
                id = EQ_TOOL_ID,
                description = "Configure synthetic equalizer enabled flag and band gain",
                parametersSchema = listOf(
                    UiTargetParamSpec(name = "enabled", type = "boolean", required = true, description = "Enable or disable EQ"),
                    UiTargetParamSpec(name = "gain", type = "number", required = true, description = "Band gain in dB", min = -12.0, max = 12.0),
                ),
                returnSchema = "equalizer_state_v1",
                requiredScopes = listOf(AdbAutomationScope.UI_ACT.wireName),
                sideEffectLevel = ToolSideEffectLevel.LOCAL_STATE.wireName,
            )

            override suspend fun invoke(request: AutomationToolRequest): AutomationToolResult {
                eqToolCalls += 1
                eqEnabled = request.arguments["enabled"]?.toBooleanStrictOrNull() ?: eqEnabled
                eqBandGainDb = request.arguments["gain"]?.toFloatOrNull() ?: eqBandGainDb
                return AutomationToolResult(
                    ok = true,
                    payloadJson = """{"ok":true,"requestId":"${request.requestId}","enabled":$eqEnabled,"gain":$eqBandGainDb}""",
                    mutationCommitted = true,
                )
            }
        }

        // 5. DiagnosticsSource + DiagnosticsFrameSourceSampler (dedicated unused bit 1L shl 20)
        val eqDiagnostic = object : DiagnosticsSource, DiagnosticsFrameSourceSampler {
            override val descriptor = DiagnosticsSourceDescriptor(
                id = EQ_DIAG_SOURCE_ID,
                domain = "audio",
                gateBit = EQ_DIAG_GATE_BIT,
                summary = "Synthetic equalizer frequency response telemetry",
            )
            override val samplerId: String = EQ_DIAG_SOURCE_ID
            override val requiredGateBits: Long = EQ_DIAG_GATE_BIT
            private var gainKeyId: Int = -1
            private var enabledKeyId: Int = -1

            override fun start(sink: DiagnosticsFrameSampleSink) {
                gainKeyId = sink.registerMetricKey("$EQ_DIAG_SOURCE_ID.gain_db")
                enabledKeyId = sink.registerMetricKey("$EQ_DIAG_SOURCE_ID.enabled")
            }

            override fun stop() = Unit

            override fun sampleNow(sink: DiagnosticsFrameSampleSink, monoNanos: Long, stepIndex: Int) {
                if (!DiagnosticsGate.isEnabled(EQ_DIAG_GATE_BIT)) return
                observedGateMaskDuringSampling = DiagnosticsGate.activeMask
                if (sink.beginFrame(monoNanos, stepIndex = stepIndex, frameDurationMs = 8.3f)) {
                    if (gainKeyId >= 0) sink.putMetric(gainKeyId, eqBandGainDb)
                    if (enabledKeyId >= 0) sink.putMetric(enabledKeyId, if (eqEnabled) 1f else 0f)
                    sink.commitFrame()
                }
            }

            override suspend fun collectSnapshotJson(correlationId: String?, maxBytes: Int): String =
                """{"sourceId":"$EQ_DIAG_SOURCE_ID","enabled":$eqEnabled,"gainDb":$eqBandGainDb}"""
        }

        // Host bridge handles ONLY built-in shell steps and generic switch/slider controls (ZERO equalizer step logic!).
        val hostBridge = object : UiAutomationHostBridge {
            override fun currentSnapshot(): UiHostSnapshot = liveSnapshot
            override fun listVisibleElements(): List<UiVisibleElement> = emptyList()
            override suspend fun listChildren(parentId: String, params: Map<String, String>) = UiChildrenPage()
            override suspend fun waitForSettled(timeoutMs: Long): Boolean = true
            override suspend fun inspectTarget(targetId: String, params: Map<String, String>) =
                UiTargetInspection(
                    found = true, visible = true, enabled = true,
                    checked = if (targetId == EQ_SWITCH_ID) eqEnabled else null,
                    boundsDp = UiRectDp(0f, 0f, 120f, 48f),
                )

            override suspend fun executeStep(step: UiNavStepSpec): UiStepExecutionOutcome {
                if (step.action == EQ_STEP_ACTION) {
                    throw AssertionError("Pluggable NavigationStepHandler must handle '$EQ_STEP_ACTION' without bridge fallback")
                }
                liveSnapshot = when (step.action) {
                    UiNavigationPlanner.STEP_CLOSE_LYRICS -> liveSnapshot.copy(revision = liveSnapshot.revision + 1L, isLyricsOpen = false, currentPage = "player")
                    UiNavigationPlanner.STEP_COLLAPSE_PLAYER -> liveSnapshot.copy(revision = liveSnapshot.revision + 1L, isPlayerExpanded = false, currentPage = liveSnapshot.currentTab)
                    UiNavigationPlanner.STEP_OPEN_SETTINGS -> liveSnapshot.copy(revision = liveSnapshot.revision + 1L, isSettingsOpen = true, settingsSubPage = null, currentPage = "settings")
                    UiNavigationPlanner.STEP_NAVIGATE_BACK -> liveSnapshot.copy(revision = liveSnapshot.revision + 1L, settingsSubPage = null, currentPage = "settings")
                    else -> liveSnapshot.copy(revision = liveSnapshot.revision + 1L, currentPage = step.to)
                }
                return UiStepExecutionOutcome(ok = true, newPage = liveSnapshot.currentPage)
            }

            override suspend fun executeAction(
                targetId: String,
                action: String,
                params: Map<String, String>,
            ): UiActionExecutionOutcome {
                if (action == EQ_CUSTOM_ACTION) {
                    throw AssertionError("ActionRegistry adapter must handle '$EQ_CUSTOM_ACTION' without bridge fallback")
                }
                return when (targetId) {
                    EQ_SWITCH_ID -> when (action) {
                        "read" -> UiActionExecutionOutcome(
                            ok = true, actionExecuted = true, visible = true, enabled = true,
                            checked = eqEnabled, boundsDp = UiRectDp(10f, 20f, 80f, 52f), mutationCommitted = false,
                        )
                        "enable" -> {
                            val changed = !eqEnabled
                            eqEnabled = true
                            UiActionExecutionOutcome(ok = true, actionExecuted = changed, visible = true, enabled = true, checked = eqEnabled, mutationCommitted = changed)
                        }
                        "disable" -> {
                            val changed = eqEnabled
                            eqEnabled = false
                            UiActionExecutionOutcome(ok = true, actionExecuted = changed, visible = true, enabled = true, checked = eqEnabled, mutationCommitted = changed)
                        }
                        "toggle" -> {
                            eqEnabled = !eqEnabled
                            UiActionExecutionOutcome(ok = true, actionExecuted = true, visible = true, enabled = true, checked = eqEnabled, mutationCommitted = true)
                        }
                        else -> UiActionExecutionOutcome(ok = false, errorCode = "unsupported_action")
                    }
                    EQ_SLIDER_ID -> when (action) {
                        "read" -> UiActionExecutionOutcome(
                            ok = true, actionExecuted = true, visible = true, enabled = true,
                            value = eqBandGainDb.toString(), boundsDp = UiRectDp(10f, 70f, 300f, 110f), mutationCommitted = false,
                        )
                        "set", "set_slider" -> {
                            val gain = (params["gain"] ?: params["value"])?.toFloatOrNull()
                                ?: return UiActionExecutionOutcome(ok = false, errorCode = "invalid_argument")
                            eqBandGainDb = gain
                            UiActionExecutionOutcome(ok = true, actionExecuted = true, visible = true, enabled = true, value = eqBandGainDb.toString(), mutationCommitted = true)
                        }
                        else -> UiActionExecutionOutcome(ok = false, errorCode = "unsupported_action")
                    }
                    else -> UiActionExecutionOutcome(ok = false, errorCode = "target_not_found")
                }
            }
        }

        val targetRegistry = TargetRegistry.createForTesting(setOf(eqTargetContributor))
        val navRegistry = NavigationRegistry.createForTesting(setOf(eqNavContributor), setOf(eqStepHandler))
        val actionRegistry = ActionRegistry.createForTesting(setOf(eqResetAdapter))
        val toolRegistry = ToolRegistry.createForTesting(setOf(eqToolContributor))
        val diagCatalog = DefaultAutomationDiagnosticsCatalog(setOf(eqDiagnostic))
        val ledgerStore = AgentMutationLedgerStore(File(tempDir, AgentMutationLedgerStore.FILE_NAME))
        val zipPackager = StreamingDiagnosticsZipPackager(File(tempDir, "diag-bundles"), clock)

        val engine = UiAutomationEngine.createForTesting(
            sessionManager = sessionManager,
            lifecycleGuard = lifecycleGuard,
            requestRegistry = requestRegistry,
            hostBridge = hostBridge,
            clock = clock,
            targetRegistry = targetRegistry,
            navigationRegistry = navRegistry,
            actionRegistry = actionRegistry,
        )
        val navHandler = DebugNavigationRouteHandler(sessionManager, engine, actionRegistry, toolRegistry)
        val diagCoordinator = DiagnosticsSessionCoordinator.createForTesting(
            sessionManager = sessionManager,
            lifecycleGuard = lifecycleGuard,
            requestRegistry = requestRegistry,
            uiEngine = engine,
            diagnosticsCatalog = diagCatalog,
            frameSamplers = setOf(eqDiagnostic),
            zipPackager = zipPackager,
            clock = clock,
            clockSource = clockSource,
            defaultPreRollMs = 0L,
            defaultPostRollMs = 0L,
        )
        val diagHandler = DebugDiagnosticsRouteHandler(sessionManager, diagCoordinator)
        val toolInvokeHandler = DebugToolInvokeHandler(toolRegistry, requestRegistry, lifecycleGuard, ledgerStore)
        val dispatcher = DebugProviderDispatcher.createForTesting(
            sessionManager = sessionManager,
            lifecycleGuard = lifecycleGuard,
            requestRegistry = requestRegistry,
            diagnosticsCatalog = diagCatalog,
            navigationRouteHandler = navHandler,
            diagnosticsRouteHandler = diagHandler,
            toolInvokeHandler = toolInvokeHandler,
        )
        val mcpHandler = McpJsonRpcHandler.createForTesting(
            sessionManager = sessionManager,
            lifecycleGuard = lifecycleGuard,
            requestRegistry = requestRegistry,
            toolRegistry = toolRegistry,
            toolInvokeHandler = toolInvokeHandler,
            uiAutomationEngine = engine,
        )

        // === A. Discovery across all 5 endpoints ===
        val caps = AutomationJson.decodeFromString<CapabilitiesResponse>(dispatcher.dispatchReadUri("/v1/capabilities").json)
        assertTrue(caps.diagnosticsSources.any { it.id == EQ_DIAG_SOURCE_ID && it.gateBit == EQ_DIAG_GATE_BIT })
        assertTrue("/v1/targets" in caps.supportedEndpoints)
        assertTrue("/v1/actions" in caps.supportedEndpoints)
        assertTrue("/v1/tools" in caps.supportedEndpoints)
        assertTrue("/v1/diagnostics/sources" in caps.supportedEndpoints)

        val targetsDto = AutomationJson.decodeFromString<UiTargetsResponse>(
            dispatcher.dispatchReadUri("/v1/targets", mapOf("q" to "equalizer")).json,
        )
        assertEquals(setOf(EQ_PAGE_ID, EQ_SWITCH_ID, EQ_SLIDER_ID), targetsDto.targets.map { it.id }.toSet())

        val bandDetail = AutomationJson.decodeFromString<UiTargetDetailResponse>(
            dispatcher.dispatchReadUri("/v1/targets/$EQ_SLIDER_ID").json,
        ).target
        assertEquals(AutomationTargetType.SLIDER.wireName, bandDetail.type)
        val gainSpec = bandDetail.params.first { it.name == "gain" }
        assertEquals(-12.0, requireNotNull(gainSpec.min), 1e-6)
        assertEquals(12.0, requireNotNull(gainSpec.max), 1e-6)

        val actionsDto = AutomationJson.decodeFromString<ActionsCatalogResponse>(dispatcher.dispatchReadUri("/v1/actions").json)
        assertEquals(listOf("read", "enable", "disable", "toggle"), actionsDto.targetTypeDefaults["switch"])
        assertEquals(listOf("read", "set"), actionsDto.targetTypeDefaults["slider"])
        assertTrue(actionsDto.customAdapters.any { it.action == EQ_CUSTOM_ACTION })

        val toolsDto = AutomationJson.decodeFromString<ToolsCatalogResponse>(dispatcher.dispatchReadUri("/v1/tools").json)
        assertTrue(toolsDto.tools.any { it.id == EQ_TOOL_ID })

        val diagSourcesDto = AutomationJson.decodeFromString<DiagnosticsSourcesResponse>(
            dispatcher.dispatchReadUri("/v1/diagnostics/sources").json,
        )
        assertTrue(diagSourcesDto.sources.any { it.id == EQ_DIAG_SOURCE_ID && it.gateBit == EQ_DIAG_GATE_BIT })

        // === B. Plan & goto from BOTH home and player.lyrics via NavigationNodeEdge + NavigationStepHandler ===
        val planHome = AutomationJson.decodeFromString<UiPlanResponse>(dispatcher.dispatchCall("plan", EQ_PAGE_ID).json)
        assertTrue(planHome.ok && planHome.reachable)
        assertEquals(listOf(UiNavigationPlanner.STEP_OPEN_SETTINGS, EQ_STEP_ACTION), planHome.steps.map { it.action })

        val gotoFromHome = AutomationJson.decodeFromString<UiNavigationResult>(
            dispatcher.dispatchCall("goto", EQ_PAGE_ID, mapOf("requestId" to "eq-goto-home")).json,
        )
        assertTrue(gotoFromHome.ok)
        assertEquals(EQ_PAGE_ID, gotoFromHome.page)
        assertEquals(1, eqNavHandlerCalls)

        liveSnapshot = UiHostSnapshot(
            revision = 20L, currentPage = "player.lyrics", currentTab = "home",
            isPlayerExpanded = true, isLyricsOpen = true,
        )
        val planLyrics = AutomationJson.decodeFromString<UiPlanResponse>(dispatcher.dispatchCall("plan", EQ_PAGE_ID).json)
        assertTrue(planLyrics.ok && planLyrics.reachable)
        assertEquals(
            listOf(
                UiNavigationPlanner.STEP_CLOSE_LYRICS,
                UiNavigationPlanner.STEP_COLLAPSE_PLAYER,
                UiNavigationPlanner.STEP_OPEN_SETTINGS,
                EQ_STEP_ACTION,
            ),
            planLyrics.steps.map { it.action },
        )
        val gotoFromLyrics = AutomationJson.decodeFromString<UiNavigationResult>(
            dispatcher.dispatchCall("goto", EQ_PAGE_ID, mapOf("requestId" to "eq-goto-lyrics")).json,
        )
        assertTrue(gotoFromLyrics.ok)
        assertEquals(EQ_PAGE_ID, gotoFromLyrics.page)
        assertEquals(2, eqNavHandlerCalls)

        // === C. act: Switch enable/disable/toggle/read, Slider set/read, Custom AutomationActionAdapter + /v1/result ===
        val enableRes = AutomationJson.decodeFromString<UiNavigationResult>(
            dispatcher.dispatchCall("act", EQ_SWITCH_ID, mapOf("action" to "enable", "requestId" to "eq-act-enable")).json,
        )
        assertTrue(enableRes.ok && enableRes.actionExecuted && enableRes.checked == true)
        assertTrue(eqEnabled)
        assertTrue(dispatcher.dispatchReadUri("/v1/result/eq-act-enable").json.contains("\"checked\":true"))

        val readSwitch = AutomationJson.decodeFromString<UiNavigationResult>(
            dispatcher.dispatchCall("act", EQ_SWITCH_ID, mapOf("action" to "read", "requestId" to "eq-act-read-sw")).json,
        )
        assertTrue(readSwitch.ok && readSwitch.checked == true)

        val disableRes = AutomationJson.decodeFromString<UiNavigationResult>(
            dispatcher.dispatchCall("act", EQ_SWITCH_ID, mapOf("action" to "disable", "requestId" to "eq-act-disable")).json,
        )
        assertTrue(disableRes.ok && disableRes.checked == false)
        assertFalse(eqEnabled)

        val toggleRes = AutomationJson.decodeFromString<UiNavigationResult>(
            dispatcher.dispatchCall("act", EQ_SWITCH_ID, mapOf("action" to "toggle", "requestId" to "eq-act-toggle")).json,
        )
        assertTrue(toggleRes.ok && toggleRes.checked == true)
        assertTrue(eqEnabled)

        val setSliderRes = AutomationJson.decodeFromString<UiNavigationResult>(
            dispatcher.dispatchCall("act", EQ_SLIDER_ID, mapOf("action" to "set", "gain" to "6.5", "requestId" to "eq-act-slider")).json,
        )
        assertTrue(setSliderRes.ok && setSliderRes.actionExecuted && setSliderRes.value == "6.5")
        assertEquals(6.5f, eqBandGainDb, 1e-4f)

        val readSliderRes = AutomationJson.decodeFromString<UiNavigationResult>(
            dispatcher.dispatchCall("act", EQ_SLIDER_ID, mapOf("action" to "read", "requestId" to "eq-act-slider-read")).json,
        )
        assertTrue(readSliderRes.ok && readSliderRes.value == "6.5")

        val resetCurveRes = AutomationJson.decodeFromString<UiNavigationResult>(
            dispatcher.dispatchCall("act", EQ_SLIDER_ID, mapOf("action" to EQ_CUSTOM_ACTION, "requestId" to "eq-act-reset")).json,
        )
        assertTrue(resetCurveRes.ok && resetCurveRes.actionExecuted && resetCurveRes.value == "0.0")
        assertEquals(1, eqResetCalls)
        assertEquals(0.0f, eqBandGainDb, 1e-4f)
        val resetReadback = AutomationJson.decodeFromString<UiNavigationResult>(
            dispatcher.dispatchReadUri("/v1/result/eq-act-reset").json,
        )
        assertEquals("eq-act-reset", resetReadback.requestId)
        assertEquals("0.0", resetReadback.value)

        // === D. invoke set_equalizer (ADB) AND tools/list + tools/call set_equalizer (MCP) + /v1/result ===
        val adbInvoke = dispatcher.dispatchCall(
            "invoke",
            EQ_TOOL_ID,
            mapOf("enabled" to "true", "gain" to "-3.5", "requestId" to "eq-tool-adb-1"),
        )
        assertTrue(adbInvoke.ok)
        assertEquals(-3.5f, eqBandGainDb, 1e-4f)
        assertEquals(1, eqToolCalls)
        val adbReadback = dispatcher.dispatchReadUri("/v1/result/eq-tool-adb-1")
        assertTrue(adbReadback.ok && adbReadback.json.contains("-3.5"))

        val mcpListResp = mcpHandler.handleRequest(
            """{"jsonrpc":"2.0","id":1,"method":"tools/list"}""".toByteArray(StandardCharsets.UTF_8),
        )
        val mcpTools = AutomationJson.parseToJsonElement(String(mcpListResp.body, StandardCharsets.UTF_8))
            .jsonObject["result"]!!.jsonObject["tools"]!!.jsonArray
        assertTrue(mcpTools.any { it.jsonObject["name"]!!.jsonPrimitive.content == EQ_TOOL_ID })

        val mcpCallResp = mcpHandler.handleRequest(
            """{"jsonrpc":"2.0","id":2,"method":"tools/call","params":{"name":"$EQ_TOOL_ID","arguments":{"requestId":"eq-tool-mcp-1","enabled":true,"gain":4.25}}}"""
                .toByteArray(StandardCharsets.UTF_8),
        )
        val mcpCallResult = AutomationJson.parseToJsonElement(String(mcpCallResp.body, StandardCharsets.UTF_8))
            .jsonObject["result"]!!.jsonObject
        assertFalse(mcpCallResult["isError"]!!.jsonPrimitive.boolean)
        assertEquals(4.25f, eqBandGainDb, 1e-4f)
        assertEquals(2, eqToolCalls)
        val mcpReadback = dispatcher.dispatchReadUri("/v1/result/eq-tool-mcp-1")
        assertTrue(mcpReadback.ok && mcpReadback.json.contains("4.25"))

        // === E. Diagnostics goto with diagnose=true, capture=trace, sources=equalizer.response ===
        liveSnapshot = UiHostSnapshot(revision = 30L, currentPage = "home", currentTab = "home")
        val diagGotoDispatch = dispatcher.dispatchCall(
            "goto",
            EQ_PAGE_ID,
            mapOf(
                "diagnose" to "true",
                "capture" to "trace",
                "sources" to EQ_DIAG_SOURCE_ID,
                "requestId" to "eq-diag-trace-1",
            ),
        )
        assertTrue(diagGotoDispatch.ok)
        val diagStart = AutomationJson.decodeFromString<DiagnosticsStartResponse>(diagGotoDispatch.json)
        assertTrue(diagStart.ok && diagStart.artifactReady)
        assertEquals(EQ_DIAG_GATE_BIT, observedGateMaskDuringSampling)
        assertEquals(DiagnosticsGate.BIT_NONE, DiagnosticsGate.activeMask)

        val zipBytes = ByteArrayOutputStream()
        val streamOutcome = dispatcher.streamArtifactZip("/v1/artifacts/eq-diag-trace-1", zipBytes)
        assertEquals(ArtifactStreamOutcome.Streamed, streamOutcome)
        val entries = unzipEntries(zipBytes.toByteArray())
        val manifest = AutomationJson.decodeFromString<DiagnosticsManifest>(requireNotNull(entries["manifest.json"]))
        assertEquals(EQ_DIAG_GATE_BIT, manifest.activeGateMaskDuringRun)
        val framesJsonl = requireNotNull(entries["frames.jsonl"])
        val frames = framesJsonl.lineSequence().filter { it.isNotBlank() }
            .map { DiagnosticsStreamJson.decodeFromString<DiagnosticsFrameDeltaRecord>(it) }.toList()
        assertTrue("Expected frames recorded from $EQ_DIAG_SOURCE_ID", frames.isNotEmpty())
        assertTrue(
            "Expected $EQ_DIAG_SOURCE_ID.gain_db metric in frames.jsonl",
            frames.any { "$EQ_DIAG_SOURCE_ID.gain_db" in it.changed },
        )

        // === F. SelfElevationGuard STILL blocks settings.adb_test_session* even with custom adapters/tools ===
        val blockedAct = dispatcher.dispatchCall(
            "act",
            "settings.adb_test_session",
            mapOf("action" to EQ_CUSTOM_ACTION, "requestId" to "eq-elev-act"),
        )
        assertFalse(blockedAct.ok)
        assertEquals(AutomationErrorCodes.SELF_ELEVATION_FORBIDDEN, blockedAct.errorCode)
        assertEquals(1, eqResetCalls)

        val blockedTool = dispatcher.dispatchCall(
            "invoke",
            EQ_TOOL_ID,
            mapOf("target" to "settings.adb_test_session.mcp_toggle", "enabled" to "true", "gain" to "1.0"),
        )
        assertFalse(blockedTool.ok)
        assertEquals(AutomationErrorCodes.SELF_ELEVATION_FORBIDDEN, blockedTool.errorCode)
        assertEquals(2, eqToolCalls)
    }

    private fun unzipEntries(bytes: ByteArray): Map<String, String> {
        val result = LinkedHashMap<String, String>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                result[entry.name] = String(zis.readBytes(), StandardCharsets.UTF_8)
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
        return result
    }
}
