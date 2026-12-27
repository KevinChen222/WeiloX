package com.amplayer.navidrome.core.automation.plugintest

import com.amplayer.navidrome.core.automation.agent.AgentMutationLedgerStore
import com.amplayer.navidrome.core.automation.mcp.McpJsonRpcHandler
import com.amplayer.navidrome.core.automation.navigation.UiAutomationEngine
import com.amplayer.navidrome.core.automation.protocol.AutomationErrorCodes
import com.amplayer.navidrome.core.automation.protocol.AutomationJson
import com.amplayer.navidrome.core.automation.protocol.AutomationRequestRegistry
import com.amplayer.navidrome.core.automation.registry.ToolRegistry
import com.amplayer.navidrome.core.automation.session.AdbAutomationScope
import com.amplayer.navidrome.core.automation.session.AdbAutomationSessionManager
import com.amplayer.navidrome.core.automation.session.AdbPreAuthSessionController
import com.amplayer.navidrome.core.automation.session.AdbPreAuthStore
import com.amplayer.navidrome.core.automation.session.AutomationLifecycleGuard
import com.amplayer.navidrome.core.automation.session.MonotonicClock
import com.amplayer.navidrome.core.automation.transport.DebugToolInvokeHandler
import com.amplayer.navidrome.core.source.PluginDiagnosticLogEntry
import com.amplayer.navidrome.core.source.PluginKind
import com.amplayer.navidrome.core.source.PluginLogCategory
import com.amplayer.navidrome.core.source.PluginLogLevel
import com.amplayer.navidrome.core.source.plugin.testing.PluginHookAvailability
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestEntityKind
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestRunStatus
import java.io.File
import java.nio.charset.StandardCharsets
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PluginTestToolsAndMcpTest {

    @get:Rule
    val tempFolder: TemporaryFolder = TemporaryFolder()

    private class FakeClock(var nowMs: Long = 20_000L) : MonotonicClock {
        override fun elapsedRealtimeMillis(): Long = nowMs
    }

    private class Harness(rootDir: File) {
        val clock = FakeClock()
        val sessionManager = AdbAutomationSessionManager(clock)
        val lifecycleGuard = AutomationLifecycleGuard(sessionManager, clock).apply {
            onForegroundChanged(true)
            onWindowFocusChanged(true)
            onKeyguardLockedChanged(false)
            onInteractiveChanged(true)
        }
        val preAuthStore = AdbPreAuthStore(File(rootDir, AdbPreAuthStore.FILE_NAME), wallClockMs = { 50_000L })
        val preAuthController = AdbPreAuthSessionController.createForTesting(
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
        var lastHookRequest: PluginTestHookExecutionRequest? = null
        var logEntries: List<PluginDiagnosticLogEntry> = listOf(
            PluginDiagnosticLogEntry(
                timestampEpochMs = 49_000L,
                level = PluginLogLevel.INFO,
                category = PluginLogCategory.HTTP,
                pluginId = "mf_demo",
                event = "http_ok",
                message = "Fetched with Cookie: sid=raw_secret_cookie_xyz",
                detail = "Authorization: Bearer raw_bearer_secret_999",
                seq = 10L,
                requestId = "req-a",
            ),
            PluginDiagnosticLogEntry(
                timestampEpochMs = 49_500L,
                level = PluginLogLevel.WARN,
                category = PluginLogCategory.SANDBOX,
                pluginId = "mf_other",
                event = "other_event",
                message = "Other plugin log",
                seq = 11L,
                requestId = "req-b",
            ),
        )
        val runtimeSpi = object : PluginTestRuntimeSpi {
            override suspend fun listInstalledPlugins(): List<PluginTestPluginSummary> = listOf(
                PluginTestPluginSummary(pluginId = "mf_demo", serverId = "plugin:mf_demo", name = "Demo", version = "1.0.0"),
                PluginTestPluginSummary(pluginId = "mf_other", serverId = "plugin:mf_other", name = "Other", version = "1.0.0"),
            )

            override suspend fun inspectPlugin(pluginId: String): PluginTestInspectionSnapshot? =
                if (pluginId == "mf_demo" || pluginId == "mf_other") {
                    PluginTestInspectionSnapshot(
                        pluginId = pluginId,
                        serverId = "plugin:$pluginId",
                        name = "Plugin $pluginId",
                        version = "1.0.0",
                        kind = PluginKind.PRIMARY,
                        enabled = true,
                        contentSha256 = "sha256_$pluginId",
                        hostVersion = "2.0.51",
                        exportedHooks = setOf("search", "getMediaSource", "getAuthStatus", "scrobble"),
                        authLoggedIn = true,
                        accountRef = "acct_1",
                        userVariablePresence = mapOf("apiKey" to true),
                    )
                } else {
                    null
                }

            override suspend fun executeHook(request: PluginTestHookExecutionRequest): PluginTestHookExecutionOutcome {
                lastHookRequest = request
                return PluginTestHookExecutionOutcome(
                    ok = true,
                    actual = "hook ${request.hookName} ok",
                    entityCount = 2,
                    emittedEntities = listOf(
                        PluginTestProducedEntity(
                            kind = PluginTestEntityKind.SONG,
                            entityId = "song_101",
                            title = "Blue Train https://cdn.example.com/a.mp3?token=leak_url_tok",
                            subtitle = "Cookie: sid=leak_sub_cookie",
                            sourcePayloadJson = """{"opaque":"never_leak_meta_payload"}""",
                        ),
                    ),
                )
            }

            override suspend fun queryRedactedLogs(
                pluginId: String?,
                startEpochMs: Long?,
                endEpochMs: Long?,
                limit: Int,
            ): List<PluginDiagnosticLogEntry> = logEntries.filter { pluginId == null || it.pluginId == pluginId }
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
        val dispatcher = PluginTestToolDispatcher.createForTesting(
            sessionManager = sessionManager,
            preAuthController = preAuthController,
            caseRegistry = caseRegistry,
            runner = runner,
            runtimeSpi = runtimeSpi,
        )
        val toolRegistry = ToolRegistry.createForTesting(PluginTestToolContributors.createAll(dispatcher))
        val requestRegistry = AutomationRequestRegistry.createForTesting(clock, sessionManager)
        val ledgerStore = AgentMutationLedgerStore(File(rootDir, AgentMutationLedgerStore.FILE_NAME))
        val invokeHandler = DebugToolInvokeHandler(toolRegistry, requestRegistry, lifecycleGuard, ledgerStore)
        val mcpHandler = McpJsonRpcHandler.createForTesting(
            sessionManager = sessionManager,
            lifecycleGuard = lifecycleGuard,
            requestRegistry = requestRegistry,
            toolRegistry = toolRegistry,
            toolInvokeHandler = invokeHandler,
            uiAutomationEngine = UiAutomationEngine.createForTesting(
                sessionManager = sessionManager,
                lifecycleGuard = lifecycleGuard,
                requestRegistry = requestRegistry,
                hostBridge = null,
                clock = clock,
            ),
        )
    }

    @Test
    fun `all 13 plugin tools register via AutomationToolContributor and mount into ADB invoke and MCP`() = runTest {
        val h = Harness(tempFolder.root)
        assertEquals(13, h.toolRegistry.listTools().size)
        assertEquals(PluginTestToolNames.ALL, h.toolRegistry.listTools().map { it.id }.toSet())
        for (descriptor in h.toolRegistry.listTools()) {
            assertTrue("Tool ${descriptor.id} must require plugin_test_read", AdbAutomationScope.PLUGIN_TEST_READ.wireName in descriptor.requiredScopes)
            assertTrue(descriptor.returnSchema.isNotBlank())
            assertTrue(descriptor.sideEffectLevel.isNotBlank())
        }

        // Start session with PLUGIN_TEST_READ + MCP_LOOPBACK -> MCP tools/list exposes all 12 tools.
        h.sessionManager.startSession(
            scopes = setOf(AdbAutomationScope.PLUGIN_TEST_READ, AdbAutomationScope.MCP_LOOPBACK),
            ttlMs = 120_000L,
            enableMcpBridge = true,
        )
        val listReq = """{"jsonrpc":"2.0","id":1,"method":"tools/list"}""".toByteArray(StandardCharsets.UTF_8)
        val listResp = h.mcpHandler.handleRequest(listReq)
        val listRoot = AutomationJson.parseToJsonElement(String(listResp.body, StandardCharsets.UTF_8)).jsonObject
        val mcpToolNames = listRoot["result"]!!.jsonObject["tools"]!!.jsonArray
            .map { it.jsonObject["name"]!!.jsonPrimitive.content }
            .toSet()
        assertEquals(PluginTestToolNames.ALL, mcpToolNames)

        // Invoke plugin.test.schema over MCP tools/call.
        val schemaCall = """{"jsonrpc":"2.0","id":2,"method":"tools/call","params":{"name":"plugin.test.schema","arguments":{"requestId":"mcp-schema-1"}}}"""
            .toByteArray(StandardCharsets.UTF_8)
        val schemaResp = h.mcpHandler.handleRequest(schemaCall)
        val schemaText = AutomationJson.parseToJsonElement(String(schemaResp.body, StandardCharsets.UTF_8))
            .jsonObject["result"]!!.jsonObject["content"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content
        val schemaDto = AutomationJson.decodeFromString<PluginTestSchemaToolResponse>(schemaText)
        assertEquals(3, schemaDto.layers.size)
        assertEquals(9, schemaDto.suites.size)
        assertEquals(5, schemaDto.availabilityCategories.size)
        assertEquals(12, schemaDto.rootCauseCategories.size)
    }

    @Test
    fun `all 12 plugin tools execute end to end through ADB DebugToolInvokeHandler with redaction`() = runTest {
        val h = Harness(tempFolder.root)
        h.sessionManager.startSession(setOf(AdbAutomationScope.PLUGIN_TEST_READ), ttlMs = 120_000L)
        val session = h.sessionManager.currentSnapshot()

        // 1. plugin.list
        val listRes = h.invokeHandler.handleInvoke(session, PluginTestToolNames.PLUGIN_LIST, mapOf("requestId" to "t-list"))
        assertTrue(listRes.ok)
        assertEquals(2, AutomationJson.decodeFromString<PluginListToolResponse>(listRes.json).totalCount)

        // 2. plugin.inspect
        val inspectRes = h.invokeHandler.handleInvoke(session, PluginTestToolNames.PLUGIN_INSPECT, mapOf("requestId" to "t-inspect", "pluginId" to "mf_demo"))
        assertTrue(inspectRes.ok)
        val inspected = AutomationJson.decodeFromString<PluginInspectToolResponse>(inspectRes.json).plugin
        assertEquals("mf_demo", inspected.pluginId)
        assertEquals(mapOf("apiKey" to true), inspected.userVariablePresence)

        // 3. plugin.capabilities
        val capRes = h.invokeHandler.handleInvoke(session, PluginTestToolNames.PLUGIN_CAPABILITIES, mapOf("requestId" to "t-cap", "pluginId" to "mf_demo"))
        assertTrue(capRes.ok)
        val caps = AutomationJson.decodeFromString<PluginCapabilitiesToolResponse>(capRes.json)
        assertEquals(64, caps.capabilities.size)
        assertEquals(PluginHookAvailability.AUTO_SUPPORTED, caps.capabilities.first { it.hookName == "search" }.availability)
        assertEquals(PluginHookAvailability.UNSUPPORTED_WITH_REASON, caps.capabilities.first { it.hookName == "getLyric" }.availability)

        // 4. plugin.test.catalog
        val catRes = h.invokeHandler.handleInvoke(session, PluginTestToolNames.PLUGIN_TEST_CATALOG, mapOf("requestId" to "t-cat", "suite" to "smoke"))
        assertTrue(catRes.ok)
        assertTrue(AutomationJson.decodeFromString<PluginTestCatalogToolResponse>(catRes.json).catalog.totalCases > 0)

        // 5. plugin.test.run (single case)
        val runRes = h.invokeHandler.handleInvoke(
            session,
            PluginTestToolNames.PLUGIN_TEST_RUN,
            mapOf("requestId" to "t-run", "pluginId" to "mf_demo", "caseId" to "contract.manifest"),
        )
        assertTrue(runRes.ok)
        val runDto = AutomationJson.decodeFromString<PluginTestRunToolResponse>(runRes.json)
        assertEquals(PluginTestRunStatus.SUCCEEDED, runDto.report.status)
        val runId = runDto.report.runId

        // 6. plugin.test.suite
        val suiteRes = h.invokeHandler.handleInvoke(
            session,
            PluginTestToolNames.PLUGIN_TEST_SUITE,
            mapOf("requestId" to "t-suite", "pluginId" to "mf_demo", "suite" to "smoke", "layer" to "contract"),
        )
        assertTrue(suiteRes.ok)

        // 7. plugin.test.status
        val statusRes = h.invokeHandler.handleInvoke(session, PluginTestToolNames.PLUGIN_TEST_STATUS, mapOf("requestId" to "t-status", "runId" to runId))
        assertTrue(statusRes.ok)
        assertEquals(PluginTestRunStatus.SUCCEEDED, AutomationJson.decodeFromString<PluginTestStatusToolResponse>(statusRes.json).status)

        // 8. plugin.test.result
        val resultRes = h.invokeHandler.handleInvoke(session, PluginTestToolNames.PLUGIN_TEST_RESULT, mapOf("requestId" to "t-result", "runId" to runId))
        assertTrue(resultRes.ok)

        // 9. plugin.test.cancel (already terminal returns cancelled=false)
        val cancelRes = h.invokeHandler.handleInvoke(session, PluginTestToolNames.PLUGIN_TEST_CANCEL, mapOf("requestId" to "t-cancel", "runId" to runId))
        assertTrue(cancelRes.ok)
        assertFalse(AutomationJson.decodeFromString<PluginTestCancelToolResponse>(cancelRes.json).cancelled)

        // 10. plugin.test.report (both json and markdown)
        val reportRes = h.invokeHandler.handleInvoke(
            session,
            PluginTestToolNames.PLUGIN_TEST_REPORT,
            mapOf("requestId" to "t-report", "runId" to runId, "format" to "both"),
        )
        assertTrue(reportRes.ok)
        val reportDto = AutomationJson.decodeFromString<PluginTestReportToolResponse>(reportRes.json)
        assertNotNull(reportDto.markdownSummary)
        assertNotNull(reportDto.report)

        // 11. plugin.logs (verify secret redaction)
        val logsRes = h.invokeHandler.handleInvoke(session, PluginTestToolNames.PLUGIN_LOGS, mapOf("requestId" to "t-logs", "pluginId" to "mf_demo"))
        assertTrue(logsRes.ok)
        assertFalse(logsRes.json.contains("raw_secret_cookie_xyz"))
        assertFalse(logsRes.json.contains("raw_bearer_secret_999"))
    }

    @Test
    fun `preauth plugin test ceiling filters plugin list and logs and denies unauthorized inspect`() = runTest {
        val h = Harness(tempFolder.root)
        h.preAuthStore.setAllowedScopes(setOf(AdbAutomationScope.PLUGIN_TEST_READ))
        h.preAuthController.addPreAuthorizedPluginTestId("mf_demo")
        h.preAuthStore.setEnabled(true)
        h.preAuthController.startSessionViaAdb(requestedScopes = setOf(AdbAutomationScope.PLUGIN_TEST_READ))
        val session = h.sessionManager.currentSnapshot()

        val listRes = h.invokeHandler.handleInvoke(session, PluginTestToolNames.PLUGIN_LIST, mapOf("requestId" to "pa-list"))
        assertTrue(listRes.ok)
        val listDto = AutomationJson.decodeFromString<PluginListToolResponse>(listRes.json)
        assertTrue(listDto.preAuthCeilingActive)
        assertEquals(listOf("mf_demo"), listDto.plugins.map { it.pluginId })

        val deniedInspect = h.invokeHandler.handleInvoke(session, PluginTestToolNames.PLUGIN_INSPECT, mapOf("requestId" to "pa-inspect", "pluginId" to "mf_other"))
        assertFalse(deniedInspect.ok)
        assertEquals(AutomationErrorCodes.SCOPE_DENIED, deniedInspect.errorCode)

        val logsRes = h.invokeHandler.handleInvoke(session, PluginTestToolNames.PLUGIN_LOGS, mapOf("requestId" to "pa-logs"))
        assertTrue(logsRes.ok)
        val logsDto = AutomationJson.decodeFromString<PluginLogsToolResponse>(logsRes.json)
        assertEquals(1, logsDto.totalCount)
        assertEquals("mf_demo", logsDto.entries.single().pluginId)

        // Pre-auth ceiling also blocks plugin.test.entity_meta for unauthorized plugins.
        val otherRef = h.refCache.putAll(
            pluginId = "mf_other",
            serverId = "plugin:mf_other",
            accountRef = "acct_1",
            entities = listOf(PluginTestProducedEntity(PluginTestEntityKind.SONG, "s_blocked", "Blocked")),
        ).single().refId
        val deniedMeta = h.invokeHandler.handleInvoke(
            session,
            PluginTestToolNames.PLUGIN_TEST_ENTITY_META,
            mapOf("requestId" to "pa-meta", "entityRef" to otherRef),
        )
        assertFalse(deniedMeta.ok)
        assertEquals(AutomationErrorCodes.SCOPE_DENIED, deniedMeta.errorCode)
    }

    @Test
    fun `plugin logs supports reverse order tail filtering cursor and truncation`() = runTest {
        val h = Harness(tempFolder.root)
        h.logEntries = listOf(
            PluginDiagnosticLogEntry(10_000L, PluginLogLevel.DEBUG, PluginLogCategory.PLAYBACK, "mf_demo", "scrobble_now_playing_ok", "np ok", seq = 101L, requestId = "r-1"),
            PluginDiagnosticLogEntry(10_100L, PluginLogLevel.INFO, PluginLogCategory.PLAYBACK, "mf_demo", "scrobble_enqueued", "enqueued", seq = 102L, requestId = "r-1"),
            PluginDiagnosticLogEntry(10_200L, PluginLogLevel.WARN, PluginLogCategory.PLAYBACK, "mf_demo", "scrobble_returned_false", "returned false", seq = 103L, requestId = "r-2"),
            PluginDiagnosticLogEntry(10_300L, PluginLogLevel.ERROR, PluginLogCategory.PLAYBACK, "mf_demo", "scrobble_quarantined", "quarantined", seq = 104L, requestId = "r-2"),
            PluginDiagnosticLogEntry(10_400L, PluginLogLevel.INFO, PluginLogCategory.HTTP, "mf_demo", "http_ok", "http ok", seq = 105L, requestId = "r-2"),
        )
        h.sessionManager.startSession(setOf(AdbAutomationScope.PLUGIN_TEST_READ), ttlMs = 120_000L)
        val session = h.sessionManager.currentSnapshot()

        // Default newest-first with tail=true & limit=2 -> [105, 104], nextSeq=105, truncated=true
        val descTail = h.invokeHandler.handleInvoke(
            session,
            PluginTestToolNames.PLUGIN_LOGS,
            mapOf("requestId" to "log-1", "pluginId" to "mf_demo", "limit" to "2"),
        )
        assertTrue(descTail.ok)
        val descDto = AutomationJson.decodeFromString<PluginLogsToolResponse>(descTail.json)
        assertEquals("desc", descDto.order)
        assertTrue(descDto.truncated)
        assertEquals(105L, descDto.nextSeq)
        assertEquals(listOf(105L, 104L), descDto.entries.map { it.seq })

        // order=asc, tail=false, sinceSeq=101, categories=PLAYBACK, minLevel=INFO, limit=2 -> [102, 103], nextSeq=103, truncated=true
        val paged = h.invokeHandler.handleInvoke(
            session,
            PluginTestToolNames.PLUGIN_LOGS,
            mapOf(
                "requestId" to "log-2",
                "pluginId" to "mf_demo",
                "order" to "asc",
                "tail" to "false",
                "sinceSeq" to "101",
                "categories" to "PLAYBACK",
                "minLevel" to "INFO",
                "limit" to "2",
            ),
        )
        assertTrue(paged.ok)
        val pagedDto = AutomationJson.decodeFromString<PluginLogsToolResponse>(paged.json)
        assertEquals("asc", pagedDto.order)
        assertTrue(pagedDto.truncated)
        assertEquals(103L, pagedDto.nextSeq)
        assertEquals(listOf(102L, 103L), pagedDto.entries.map { it.seq })

        // Filter by event + targetRequestId
        val byEventAndReq = h.invokeHandler.handleInvoke(
            session,
            PluginTestToolNames.PLUGIN_LOGS,
            mapOf(
                "requestId" to "log-3",
                "pluginId" to "mf_demo",
                "event" to "scrobble_quarantined",
                "targetRequestId" to "r-2",
            ),
        )
        assertTrue(byEventAndReq.ok)
        val evDto = AutomationJson.decodeFromString<PluginLogsToolResponse>(byEventAndReq.json)
        assertEquals(1, evDto.totalCount)
        assertFalse(evDto.truncated)
        assertEquals(104L, evDto.nextSeq)
        assertEquals("scrobble_quarantined", evDto.entries.single().event)

        // Invalid order returns BAD_REQUEST
        val badOrder = h.invokeHandler.handleInvoke(
            session,
            PluginTestToolNames.PLUGIN_LOGS,
            mapOf("requestId" to "log-bad", "order" to "random"),
        )
        assertFalse(badOrder.ok)
        assertEquals(AutomationErrorCodes.BAD_REQUEST, badOrder.errorCode)
    }

    @Test
    fun `plugin test run supports flat param prefix and entity_meta returns redacted metadata`() = runTest {
        val h = Harness(tempFolder.root)
        h.sessionManager.startSession(
            setOf(AdbAutomationScope.PLUGIN_TEST_READ, AdbAutomationScope.PLUGIN_TEST_PLAYBACK),
            ttlMs = 120_000L,
        )
        val session = h.sessionManager.currentSnapshot()

        // Flat param.<key> arguments work without playlist_write for runtime.hook.scrobble
        val flatRun = h.invokeHandler.handleInvoke(
            session,
            PluginTestToolNames.PLUGIN_TEST_RUN,
            mapOf(
                "requestId" to "flat-1",
                "pluginId" to "mf_demo",
                "caseId" to "runtime.hook.scrobble",
                "param.songId" to "song_101",
                "param.submission" to "true",
                "param.eventType" to "ended",
                "param.playedDurationMs" to "120000",
            ),
        )
        assertTrue("Expected flat scrobble run ok: ${flatRun.json}", flatRun.ok)
        assertEquals("song_101", h.lastHookRequest?.params?.get("songId"))
        assertEquals("ended", h.lastHookRequest?.params?.get("eventType"))
        assertEquals("120000", h.lastHookRequest?.params?.get("playedDurationMs"))

        // Step output includes redacted emittedEntityPreview and plugin.test.entity_meta redacts URLs/cookies/payload
        val runDto = AutomationJson.decodeFromString<PluginTestRunToolResponse>(flatRun.json)
        val preview = runDto.report.steps.single().emittedEntityPreview.single()
        assertEquals("song", preview.type)
        assertEquals("song_101", preview.entityId)

        val metaRes = h.invokeHandler.handleInvoke(
            session,
            PluginTestToolNames.PLUGIN_TEST_ENTITY_META,
            mapOf("requestId" to "meta-1", "entityRef" to preview.ref),
        )
        assertTrue(metaRes.ok)
        assertFalse(metaRes.json.contains("never_leak_meta_payload"))
        assertFalse(metaRes.json.contains("https://cdn.example.com"))
        assertFalse(metaRes.json.contains("leak_url_tok"))
        assertFalse(metaRes.json.contains("leak_sub_cookie"))
        val metaDto = AutomationJson.decodeFromString<PluginTestEntityMetaToolResponse>(metaRes.json)
        assertEquals(preview.ref, metaDto.ref)
        assertEquals("song", metaDto.type)
        assertEquals("song_101", metaDto.entityId)
        assertTrue(metaDto.hasSourcePayload)

        // Unknown entityRef returns NOT_FOUND
        val unknownMeta = h.invokeHandler.handleInvoke(
            session,
            PluginTestToolNames.PLUGIN_TEST_ENTITY_META,
            mapOf("requestId" to "meta-missing", "entityRef" to "ref_9999"),
        )
        assertFalse(unknownMeta.ok)
        assertEquals(AutomationErrorCodes.NOT_FOUND, unknownMeta.errorCode)
    }
}
