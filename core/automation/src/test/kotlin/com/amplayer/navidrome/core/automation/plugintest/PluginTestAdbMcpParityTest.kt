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
import com.amplayer.navidrome.core.source.PluginLogCategory
import com.amplayer.navidrome.core.source.PluginLogLevel
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestEntityKind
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
 * Permanent ADB <-> Loopback MCP parity guard verifying all 12 `plugin.*` tools behave identically
 * across ADB `DebugProviderDispatcher` (`/v1/tools` + `--method invoke`) and live TCP
 * `LoopbackMcpServer` (`tools/list` + `tools/call` with Bearer token auth).
 */
class PluginTestAdbMcpParityTest {

    @get:Rule
    val tempFolder: TemporaryFolder = TemporaryFolder()

    private lateinit var serverScope: CoroutineScope
    private lateinit var sessionManager: AdbAutomationSessionManager
    private lateinit var lifecycleGuard: AutomationLifecycleGuard
    private lateinit var preAuthStore: AdbPreAuthStore
    private lateinit var preAuthController: AdbPreAuthSessionController
    private lateinit var adbDispatcher: DebugProviderDispatcher
    private lateinit var mcpServer: LoopbackMcpServer
    private var monoNowMs: Long = 10_000L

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
        val caseRegistry = PluginTestCaseRegistry.createForTesting(
            setOf(
                BuiltInPluginContractTestContributor(),
                BuiltInPluginRuntimeTestContributor(),
                BuiltInPluginIntegrationTestContributor(),
            ),
        )
        val refCache = PluginTestEntityRefCache.createForTesting(clock, sessionManager)
        val runtimeSpi = object : PluginTestRuntimeSpi {
            override suspend fun listInstalledPlugins(): List<PluginTestPluginSummary> = listOf(
                PluginTestPluginSummary("mf_allowed", "plugin:mf_allowed", "Allowed Demo", "1.0.0"),
                PluginTestPluginSummary("mf_blocked", "plugin:mf_blocked", "Blocked Demo", "1.0.0"),
            )

            override suspend fun inspectPlugin(pluginId: String): PluginTestInspectionSnapshot? =
                if (pluginId == "mf_allowed" || pluginId == "mf_blocked") {
                    PluginTestInspectionSnapshot(
                        pluginId = pluginId,
                        serverId = "plugin:$pluginId",
                        name = "Plugin $pluginId",
                        version = "1.0.0",
                        kind = PluginKind.PRIMARY,
                        enabled = true,
                        contentSha256 = "sha_$pluginId",
                        hostVersion = "2.0.51",
                        exportedHooks = setOf("search", "getMediaSource", "getAuthStatus"),
                        userVariablePresence = mapOf("token" to true),
                    )
                } else {
                    null
                }

            override suspend fun executeHook(request: PluginTestHookExecutionRequest): PluginTestHookExecutionOutcome =
                PluginTestHookExecutionOutcome(
                    ok = true,
                    actual = "ok Cookie: sid=secret_parity_cookie",
                    entityCount = 1,
                    emittedEntities = listOf(
                        PluginTestProducedEntity(
                            kind = PluginTestEntityKind.SONG,
                            entityId = "song_parity_1",
                            title = "Parity Song https://cdn.example.com/p.mp3?token=parity_url_tok",
                            sourcePayloadJson = """{"opaque":"secret_parity_payload"}""",
                        ),
                    ),
                )

            override suspend fun queryRedactedLogs(
                pluginId: String?,
                startEpochMs: Long?,
                endEpochMs: Long?,
                limit: Int,
            ): List<PluginDiagnosticLogEntry> = listOf(
                PluginDiagnosticLogEntry(
                    timestampEpochMs = 49_000L,
                    level = PluginLogLevel.INFO,
                    category = PluginLogCategory.HTTP,
                    pluginId = "mf_allowed",
                    event = "http_ok",
                    message = "Authorization: Bearer secret_parity_bearer",
                ),
                PluginDiagnosticLogEntry(
                    timestampEpochMs = 49_100L,
                    level = PluginLogLevel.INFO,
                    category = PluginLogCategory.HTTP,
                    pluginId = "mf_blocked",
                    event = "http_ok",
                    message = "Blocked plugin log",
                ),
            ).filter { pluginId == null || it.pluginId == pluginId }
        }
        val runner = PluginTestRunner.createForTesting(
            sessionManager = sessionManager,
            preAuthController = preAuthController,
            caseRegistry = caseRegistry,
            entityRefCache = refCache,
            clock = clock,
            wallClockMs = { 50_000L },
            runtimeSpi = runtimeSpi,
        )
        val pluginDispatcher = PluginTestToolDispatcher.createForTesting(
            sessionManager = sessionManager,
            preAuthController = preAuthController,
            caseRegistry = caseRegistry,
            runner = runner,
            runtimeSpi = runtimeSpi,
        )
        val toolRegistry = ToolRegistry.createForTesting(PluginTestToolContributors.createAll(pluginDispatcher))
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
    fun `adb and loopback mcp expose identical 12 plugin tools schemas redaction and outputs`() = runBlocking {
        // Without PLUGIN_TEST_READ: neither ADB invoke nor MCP tools/list exposes plugin.* tools.
        val (noReadPort, noReadToken) = startMcpSession(setOf(AdbAutomationScope.UI_READ_NAV))
        val hiddenMcpTools = mcpListTools(noReadPort, noReadToken)
        assertTrue(hiddenMcpTools.intersect(PluginTestToolNames.ALL).isEmpty())
        val adbDenied = adbDispatcher.dispatchCall("invoke", PluginTestToolNames.PLUGIN_LIST, mapOf("requestId" to "adb-deny-1"))
        assertFalse(adbDenied.ok)
        assertEquals(AutomationErrorCodes.SCOPE_DENIED, adbDenied.errorCode)
        val mcpDenied = mcpCallTool(noReadPort, noReadToken, PluginTestToolNames.PLUGIN_LIST, mapOf("requestId" to "mcp-deny-1"))
        assertTrue(mcpDenied.isError)
        assertEquals(AutomationErrorCodes.SCOPE_DENIED, mcpDenied.errorCode)

        // Grant PLUGIN_TEST_READ + MCP_LOOPBACK: both expose exact 12 plugin.* tools with matching schemas.
        val (port, token) = startMcpSession(setOf(AdbAutomationScope.UI_READ_NAV, AdbAutomationScope.PLUGIN_TEST_READ))
        val adbToolsResp = adbDispatcher.dispatchReadUri("/v1/tools")
        assertTrue(adbToolsResp.ok)
        val adbTools = AutomationJson.decodeFromString<ToolsCatalogResponse>(adbToolsResp.json)
        val adbToolIds = adbTools.tools.map { it.id }.toSet()
        val mcpToolsWithSchemas = mcpListToolsWithParamNames(port, token)
        val mcpPluginToolIds = mcpToolsWithSchemas.keys.filter { it.startsWith("plugin.") }.toSet()
        assertEquals(PluginTestToolNames.ALL, adbToolIds)
        assertEquals(adbToolIds, mcpPluginToolIds)
        for (tool in adbTools.tools) {
            val adbParams = tool.parametersSchema.map { it.name }.toSet()
            val mcpParams = mcpToolsWithSchemas[tool.id].orEmpty()
            assertEquals("Parameter schema mismatch for tool '${tool.id}'", adbParams, mcpParams)
        }

        // Without PLUGIN_TEST_PLAYBACK, both ADB and MCP reject runtime.playback.e2e with scope_denied.
        val adbPbDenied = adbDispatcher.dispatchCall(
            "invoke", PluginTestToolNames.PLUGIN_TEST_RUN,
            mapOf("requestId" to "adb-pb-no", "pluginId" to "mf_allowed", "caseId" to BuiltInPluginRuntimeTestContributor.CASE_RUNTIME_PLAYBACK_E2E),
        )
        val mcpPbDenied = mcpCallTool(
            port, token, PluginTestToolNames.PLUGIN_TEST_RUN,
            mapOf("requestId" to "mcp-pb-no", "pluginId" to "mf_allowed", "caseId" to BuiltInPluginRuntimeTestContributor.CASE_RUNTIME_PLAYBACK_E2E),
        )
        assertFalse(adbPbDenied.ok)
        assertEquals(AutomationErrorCodes.SCOPE_DENIED, adbPbDenied.errorCode)
        assertTrue(mcpPbDenied.isError)
        assertEquals(AutomationErrorCodes.SCOPE_DENIED, mcpPbDenied.errorCode)

        // Verify SelfElevationGuard rejects identical forbidden args across both ADB & MCP.
        val adbElev = adbDispatcher.dispatchCall(
            "invoke",
            PluginTestToolNames.PLUGIN_TEST_SUITE,
            mapOf("requestId" to "adb-elev", "pluginId" to "mf_allowed", "allowed_plugin_test" to "mf_blocked"),
        )
        val mcpElev = mcpCallTool(
            port, token, PluginTestToolNames.PLUGIN_TEST_SUITE,
            mapOf("requestId" to "mcp-elev", "pluginId" to "mf_allowed", "allowed_plugin_test" to "mf_blocked"),
        )
        assertFalse(adbElev.ok)
        assertEquals(AutomationErrorCodes.SELF_ELEVATION_FORBIDDEN, adbElev.errorCode)
        assertTrue(mcpElev.isError)
        assertEquals(AutomationErrorCodes.SELF_ELEVATION_FORBIDDEN, mcpElev.errorCode)

        // Verify all 12 tools produce identical semantic outputs and redaction across ADB & MCP.
        val adbList = AutomationJson.decodeFromString<PluginListToolResponse>(
            adbDispatcher.dispatchCall("invoke", PluginTestToolNames.PLUGIN_LIST, mapOf("requestId" to "a-list")).json,
        )
        val mcpList = AutomationJson.decodeFromString<PluginListToolResponse>(
            mcpCallTool(port, token, PluginTestToolNames.PLUGIN_LIST, mapOf("requestId" to "m-list")).text,
        )
        assertEquals(adbList.plugins, mcpList.plugins)

        val adbInspect = AutomationJson.decodeFromString<PluginInspectToolResponse>(
            adbDispatcher.dispatchCall("invoke", PluginTestToolNames.PLUGIN_INSPECT, mapOf("requestId" to "a-insp", "pluginId" to "mf_allowed")).json,
        )
        val mcpInspect = AutomationJson.decodeFromString<PluginInspectToolResponse>(
            mcpCallTool(port, token, PluginTestToolNames.PLUGIN_INSPECT, mapOf("requestId" to "m-insp", "pluginId" to "mf_allowed")).text,
        )
        assertEquals(adbInspect.plugin, mcpInspect.plugin)

        val adbCaps = AutomationJson.decodeFromString<PluginCapabilitiesToolResponse>(
            adbDispatcher.dispatchCall("invoke", PluginTestToolNames.PLUGIN_CAPABILITIES, mapOf("requestId" to "a-caps", "pluginId" to "mf_allowed")).json,
        )
        val mcpCaps = AutomationJson.decodeFromString<PluginCapabilitiesToolResponse>(
            mcpCallTool(port, token, PluginTestToolNames.PLUGIN_CAPABILITIES, mapOf("requestId" to "m-caps", "pluginId" to "mf_allowed")).text,
        )
        assertEquals(adbCaps.capabilities, mcpCaps.capabilities)

        val adbCat = AutomationJson.decodeFromString<PluginTestCatalogToolResponse>(
            adbDispatcher.dispatchCall("invoke", PluginTestToolNames.PLUGIN_TEST_CATALOG, mapOf("requestId" to "a-cat", "suite" to "smoke")).json,
        )
        val mcpCat = AutomationJson.decodeFromString<PluginTestCatalogToolResponse>(
            mcpCallTool(port, token, PluginTestToolNames.PLUGIN_TEST_CATALOG, mapOf("requestId" to "m-cat", "suite" to "smoke")).text,
        )
        assertEquals(adbCat.catalog.totalCases, mcpCat.catalog.totalCases)

        val adbSchema = AutomationJson.decodeFromString<PluginTestSchemaToolResponse>(
            adbDispatcher.dispatchCall("invoke", PluginTestToolNames.PLUGIN_TEST_SCHEMA, mapOf("requestId" to "a-schema")).json,
        )
        val mcpSchema = AutomationJson.decodeFromString<PluginTestSchemaToolResponse>(
            mcpCallTool(port, token, PluginTestToolNames.PLUGIN_TEST_SCHEMA, mapOf("requestId" to "m-schema")).text,
        )
        assertEquals(adbSchema.declarativePlanSchemaJson, mcpSchema.declarativePlanSchemaJson)

        val adbRunRes = adbDispatcher.dispatchCall(
            "invoke", PluginTestToolNames.PLUGIN_TEST_RUN,
            mapOf("requestId" to "a-run", "pluginId" to "mf_allowed", "caseId" to "runtime.hook.search"),
        )
        val mcpRunRes = mcpCallTool(
            port, token, PluginTestToolNames.PLUGIN_TEST_RUN,
            mapOf("requestId" to "m-run", "pluginId" to "mf_allowed", "caseId" to "runtime.hook.search"),
        )
        assertTrue(adbRunRes.ok)
        assertFalse(mcpRunRes.isError)
        assertFalse(adbRunRes.json.contains("secret_parity_cookie"))
        assertFalse(mcpRunRes.text.contains("secret_parity_cookie"))
        val adbRunId = AutomationJson.decodeFromString<PluginTestRunToolResponse>(adbRunRes.json).report.runId
        val mcpRunId = AutomationJson.decodeFromString<PluginTestRunToolResponse>(mcpRunRes.text).report.runId
        val adbRef = AutomationJson.decodeFromString<PluginTestRunToolResponse>(adbRunRes.json).report.steps.single().emittedEntityPreview.single().ref
        val mcpRef = AutomationJson.decodeFromString<PluginTestRunToolResponse>(mcpRunRes.text).report.steps.single().emittedEntityPreview.single().ref

        // plugin.test.entity_meta parity + redaction across ADB & MCP
        val adbMeta = adbDispatcher.dispatchCall("invoke", PluginTestToolNames.PLUGIN_TEST_ENTITY_META, mapOf("requestId" to "a-meta", "entityRef" to adbRef))
        val mcpMeta = mcpCallTool(port, token, PluginTestToolNames.PLUGIN_TEST_ENTITY_META, mapOf("requestId" to "m-meta", "entityRef" to mcpRef))
        assertTrue(adbMeta.ok)
        assertFalse(mcpMeta.isError)
        assertFalse(adbMeta.json.contains("secret_parity_payload"))
        assertFalse(mcpMeta.text.contains("secret_parity_payload"))
        assertFalse(adbMeta.json.contains("https://cdn.example.com"))
        assertFalse(mcpMeta.text.contains("https://cdn.example.com"))
        val adbMetaDto = AutomationJson.decodeFromString<PluginTestEntityMetaToolResponse>(adbMeta.json)
        val mcpMetaDto = AutomationJson.decodeFromString<PluginTestEntityMetaToolResponse>(mcpMeta.text)
        assertEquals(adbMetaDto.entityId, mcpMetaDto.entityId)
        assertEquals(adbMetaDto.type, mcpMetaDto.type)
        assertTrue(adbMetaDto.hasSourcePayload)
        assertTrue(mcpMetaDto.hasSourcePayload)

        val adbSuite = adbDispatcher.dispatchCall(
            "invoke", PluginTestToolNames.PLUGIN_TEST_SUITE,
            mapOf("requestId" to "a-suite", "pluginId" to "mf_allowed", "suite" to "smoke", "layer" to "contract"),
        )
        val mcpSuite = mcpCallTool(
            port, token, PluginTestToolNames.PLUGIN_TEST_SUITE,
            mapOf("requestId" to "m-suite", "pluginId" to "mf_allowed", "suite" to "smoke", "layer" to "contract"),
        )
        assertEquals(
            AutomationJson.decodeFromString<PluginTestRunToolResponse>(adbSuite.json).report.status,
            AutomationJson.decodeFromString<PluginTestRunToolResponse>(mcpSuite.text).report.status,
        )

        // Status, result, cancel, report, logs parity.
        val adbStatus = AutomationJson.decodeFromString<PluginTestStatusToolResponse>(
            adbDispatcher.dispatchCall("invoke", PluginTestToolNames.PLUGIN_TEST_STATUS, mapOf("requestId" to "a-st", "runId" to adbRunId)).json,
        )
        val mcpStatus = AutomationJson.decodeFromString<PluginTestStatusToolResponse>(
            mcpCallTool(port, token, PluginTestToolNames.PLUGIN_TEST_STATUS, mapOf("requestId" to "m-st", "runId" to mcpRunId)).text,
        )
        assertEquals(adbStatus.status, mcpStatus.status)

        assertTrue(adbDispatcher.dispatchCall("invoke", PluginTestToolNames.PLUGIN_TEST_RESULT, mapOf("requestId" to "a-res", "runId" to adbRunId)).ok)
        assertFalse(mcpCallTool(port, token, PluginTestToolNames.PLUGIN_TEST_RESULT, mapOf("requestId" to "m-res", "runId" to mcpRunId)).isError)

        val adbCancel = AutomationJson.decodeFromString<PluginTestCancelToolResponse>(
            adbDispatcher.dispatchCall("invoke", PluginTestToolNames.PLUGIN_TEST_CANCEL, mapOf("requestId" to "a-can", "runId" to adbRunId)).json,
        )
        val mcpCancel = AutomationJson.decodeFromString<PluginTestCancelToolResponse>(
            mcpCallTool(port, token, PluginTestToolNames.PLUGIN_TEST_CANCEL, mapOf("requestId" to "m-can", "runId" to mcpRunId)).text,
        )
        assertEquals(adbCancel.cancelled, mcpCancel.cancelled)

        val adbReport = AutomationJson.decodeFromString<PluginTestReportToolResponse>(
            adbDispatcher.dispatchCall("invoke", PluginTestToolNames.PLUGIN_TEST_REPORT, mapOf("requestId" to "a-rep", "runId" to adbRunId, "format" to "markdown")).json,
        )
        val mcpReport = AutomationJson.decodeFromString<PluginTestReportToolResponse>(
            mcpCallTool(port, token, PluginTestToolNames.PLUGIN_TEST_REPORT, mapOf("requestId" to "m-rep", "runId" to mcpRunId, "format" to "markdown")).text,
        )
        assertNotNull(adbReport.markdownSummary)
        assertNotNull(mcpReport.markdownSummary)

        val adbLogs = adbDispatcher.dispatchCall("invoke", PluginTestToolNames.PLUGIN_LOGS, mapOf("requestId" to "a-logs", "pluginId" to "mf_allowed"))
        val mcpLogs = mcpCallTool(port, token, PluginTestToolNames.PLUGIN_LOGS, mapOf("requestId" to "m-logs", "pluginId" to "mf_allowed"))
        assertFalse(adbLogs.json.contains("secret_parity_bearer"))
        assertFalse(mcpLogs.text.contains("secret_parity_bearer"))
        assertEquals(
            AutomationJson.decodeFromString<PluginLogsToolResponse>(adbLogs.json).totalCount,
            AutomationJson.decodeFromString<PluginLogsToolResponse>(mcpLogs.text).totalCount,
        )
    }

    @Test
    fun `preauth per-pluginId ceiling and playback scope denial apply cleanly and block self-elevation`() = runBlocking {
        preAuthStore.setAllowedScopes(setOf(AdbAutomationScope.PLUGIN_TEST_READ))
        preAuthController.addPreAuthorizedPluginTestId("mf_allowed")
        preAuthStore.setEnabled(true)

        // Pre-auth must reject attempts to self-elevate to PLUGIN_TEST_PLAYBACK or MCP_LOOPBACK.
        val pbElev = preAuthController.startSessionViaAdb(requestedScopes = setOf(AdbAutomationScope.PLUGIN_TEST_PLAYBACK))
        assertTrue(pbElev is AdbSessionControlResult.Denied)
        assertEquals(
            AutomationErrorCodes.SELF_ELEVATION_FORBIDDEN,
            (pbElev as AdbSessionControlResult.Denied).errorCode,
        )
        val mcpElev = preAuthController.startSessionViaAdb(requestedScopes = setOf(AdbAutomationScope.MCP_LOOPBACK))
        assertTrue(mcpElev is AdbSessionControlResult.Denied)
        assertEquals(
            AutomationErrorCodes.SELF_ELEVATION_FORBIDDEN,
            (mcpElev as AdbSessionControlResult.Denied).errorCode,
        )

        val started = preAuthController.startSessionViaAdb(requestedScopes = setOf(AdbAutomationScope.PLUGIN_TEST_READ))
        assertTrue(started is AdbSessionControlResult.Success)

        // plugin.list must honor per-pluginId ceiling and hide mf_blocked.
        val listResp = adbDispatcher.dispatchCall("invoke", PluginTestToolNames.PLUGIN_LIST, mapOf("requestId" to "pa-list"))
        assertTrue(listResp.ok)
        val listDto = AutomationJson.decodeFromString<PluginListToolResponse>(listResp.json)
        assertTrue(listDto.preAuthCeilingActive)
        assertEquals(listOf("mf_allowed"), listDto.plugins.map { it.pluginId })

        // plugin.inspect / plugin.test.suite / plugin.test.run enforce per-pluginId ceiling.
        val allowedInspect = adbDispatcher.dispatchCall("invoke", PluginTestToolNames.PLUGIN_INSPECT, mapOf("requestId" to "pa-ok", "pluginId" to "mf_allowed"))
        val blockedInspect = adbDispatcher.dispatchCall("invoke", PluginTestToolNames.PLUGIN_INSPECT, mapOf("requestId" to "pa-no", "pluginId" to "mf_blocked"))
        assertTrue(allowedInspect.ok)
        assertFalse(blockedInspect.ok)
        assertEquals(AutomationErrorCodes.SCOPE_DENIED, blockedInspect.errorCode)

        val blockedSuite = adbDispatcher.dispatchCall(
            "invoke",
            PluginTestToolNames.PLUGIN_TEST_SUITE,
            mapOf("requestId" to "pa-suite-no", "pluginId" to "mf_blocked", "suite" to "smoke", "layer" to "contract"),
        )
        assertFalse(blockedSuite.ok)
        assertEquals(AutomationErrorCodes.SCOPE_DENIED, blockedSuite.errorCode)

        // plugin.logs without explicit pluginId filters to allowed plugins and redacts secrets.
        val logsResp = adbDispatcher.dispatchCall("invoke", PluginTestToolNames.PLUGIN_LOGS, mapOf("requestId" to "pa-logs"))
        assertTrue(logsResp.ok)
        assertFalse(logsResp.json.contains("secret_parity_bearer"))
        val logsDto = AutomationJson.decodeFromString<PluginLogsToolResponse>(logsResp.json)
        assertEquals(listOf("mf_allowed"), logsDto.entries.map { it.pluginId })

        val playbackDenied = adbDispatcher.dispatchCall(
            "invoke", PluginTestToolNames.PLUGIN_TEST_RUN,
            mapOf("requestId" to "pa-pb", "pluginId" to "mf_allowed", "caseId" to BuiltInPluginRuntimeTestContributor.CASE_RUNTIME_PLAYBACK_E2E),
        )
        assertFalse(playbackDenied.ok)
        assertEquals(AutomationErrorCodes.SCOPE_DENIED, playbackDenied.errorCode)
    }

    private data class McpCallOutcome(val isError: Boolean, val text: String, val errorCode: String?)

    private suspend fun startMcpSession(scopes: Set<AdbAutomationScope>): Pair<Int, String> {
        sessionManager.startSession(scopes = scopes + AdbAutomationScope.MCP_LOOPBACK, ttlMs = 120_000L, enableMcpBridge = true)
        val runningState = withTimeout(3_000L) {
            mcpServer.serverState.first { it.isRunning && it.port != null }
        }
        val token = sessionManager.readMcpBearerTokenForLocalUi()
        assertNotNull(token)
        return runningState.port!! to token!!
    }

    private fun mcpListTools(port: Int, token: String): Set<String> {
        val resp = sendMcpJson(port, token, """{"jsonrpc":"2.0","id":1,"method":"tools/list"}""")
        return resp["result"]!!.jsonObject["tools"]!!.jsonArray
            .map { it.jsonObject["name"]!!.jsonPrimitive.content }
            .toSet()
    }

    private fun mcpListToolsWithParamNames(port: Int, token: String): Map<String, Set<String>> {
        val resp = sendMcpJson(port, token, """{"jsonrpc":"2.0","id":1,"method":"tools/list"}""")
        return resp["result"]!!.jsonObject["tools"]!!.jsonArray.associate { elem ->
            val obj = elem.jsonObject
            val name = obj["name"]!!.jsonPrimitive.content
            val inputSchema = obj["inputSchema"]?.jsonObject
            assertNotNull("MCP tool '$name' must declare non-null inputSchema", inputSchema)
            assertEquals("object", inputSchema!!["type"]?.jsonPrimitive?.content)
            val props = inputSchema["properties"]?.jsonObject?.keys.orEmpty() - "requestId"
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
            assertTrue("Malformed HTTP response from MCP server: $raw", split >= 0)
            val body = raw.substring(split + 4)
            return AutomationJson.parseToJsonElement(body).jsonObject
        }
    }
}
