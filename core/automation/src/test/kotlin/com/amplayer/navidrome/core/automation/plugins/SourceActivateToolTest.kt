package com.amplayer.navidrome.core.automation.plugins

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
import com.amplayer.navidrome.core.automation.session.AutomationLifecycleGuard
import com.amplayer.navidrome.core.automation.session.MonotonicClock
import com.amplayer.navidrome.core.automation.transport.DebugNavigationRouteHandler
import com.amplayer.navidrome.core.automation.transport.DebugProviderDispatcher
import com.amplayer.navidrome.core.automation.transport.DebugToolInvokeHandler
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
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SourceActivateToolTest {

    @get:Rule
    val tempFolder: TemporaryFolder = TemporaryFolder()

    private class FakeSourceActivationSpi : SourceActivationSpi {
        var activeServerId: String = "local_folder:default"
        var epoch: Long = 1L
        val knownSources: MutableSet<String> = linkedSetOf(
            "local_folder:default",
            "plugin:demo.alpha",
            "plugin:demo.beta",
        )
        var lastSilent: Boolean? = null

        override suspend fun activateSource(serverId: String, silent: Boolean): SourceActivationOutcome {
            lastSilent = silent
            if (serverId !in knownSources) {
                return SourceActivationOutcome(
                    ok = false,
                    silent = silent,
                    errorCode = AutomationErrorCodes.NOT_FOUND,
                    message = "Unknown source '$serverId'",
                )
            }
            if (activeServerId == serverId) {
                return SourceActivationOutcome(
                    ok = true,
                    activeServerId = serverId,
                    previousServerId = activeServerId,
                    serverKind = if (serverId.startsWith("plugin:")) "plugin" else "local_folder",
                    switched = false,
                    alreadyActive = true,
                    silent = silent,
                    settled = true,
                    sessionEpoch = epoch,
                )
            }
            val prev = activeServerId
            activeServerId = serverId
            epoch += 1L
            return SourceActivationOutcome(
                ok = true,
                activeServerId = serverId,
                previousServerId = prev,
                serverKind = if (serverId.startsWith("plugin:")) "plugin" else "local_folder",
                switched = true,
                alreadyActive = false,
                silent = silent,
                settled = true,
                sessionEpoch = epoch,
            )
        }
    }

    @Test
    fun `validates arguments handles unavailable SPI and enforces UI_ACT scope`() = runTest {
        val clock = MonotonicClock { 10_000L }
        val sessionManager = AdbAutomationSessionManager(clock)
        val guard = AutomationLifecycleGuard(sessionManager, clock)
        val registry = AutomationRequestRegistry.createForTesting(clock, sessionManager)
        val ledger = AgentMutationLedgerStore(File(tempFolder.root, AgentMutationLedgerStore.FILE_NAME))

        // Unavailable SPI returns NOT_IMPLEMENTED.
        val missingSpiRegistry = ToolRegistry.createForTesting(setOf(SourceActivateToolContributor.createForTesting(null)))
        val invokeNoSpi = DebugToolInvokeHandler(missingSpiRegistry, registry, guard, ledger)
        sessionManager.startSession(setOf(AdbAutomationScope.UI_ACT))
        val noSpiRes = invokeNoSpi.handleInvoke(
            session = sessionManager.currentSnapshot(),
            arg = SourceActivateToolNames.SOURCE_ACTIVATE,
            extras = mapOf("serverId" to "plugin:demo.alpha", "requestId" to "sa-nospi"),
        )
        assertFalse(noSpiRes.ok)
        assertEquals(AutomationErrorCodes.NOT_IMPLEMENTED, noSpiRes.errorCode)

        // Bound SPI with scope, argument validation, and SelfElevationGuard checks.
        val spi = FakeSourceActivationSpi()
        val toolRegistry = ToolRegistry.createForTesting(setOf(SourceActivateToolContributor.createForTesting(spi)))
        val invokeHandler = DebugToolInvokeHandler(toolRegistry, registry, guard, ledger)

        // Without UI_ACT -> SCOPE_DENIED.
        sessionManager.setScopes(setOf(AdbAutomationScope.UI_READ_NAV))
        val denied = invokeHandler.handleInvoke(
            session = sessionManager.currentSnapshot(),
            arg = SourceActivateToolNames.SOURCE_ACTIVATE,
            extras = mapOf("serverId" to "plugin:demo.alpha", "requestId" to "sa-deny"),
        )
        assertFalse(denied.ok)
        assertEquals(AutomationErrorCodes.SCOPE_DENIED, denied.errorCode)

        // Grant UI_ACT.
        sessionManager.setScopes(setOf(AdbAutomationScope.UI_ACT))

        // Missing serverId -> BAD_REQUEST.
        val missingArg = invokeHandler.handleInvoke(
            session = sessionManager.currentSnapshot(),
            arg = SourceActivateToolNames.SOURCE_ACTIVATE,
            extras = mapOf("requestId" to "sa-missing"),
        )
        assertFalse(missingArg.ok)
        assertEquals(AutomationErrorCodes.BAD_REQUEST, missingArg.errorCode)

        // Invalid boolean silent -> BAD_REQUEST.
        val badSilent = invokeHandler.handleInvoke(
            session = sessionManager.currentSnapshot(),
            arg = SourceActivateToolNames.SOURCE_ACTIVATE,
            extras = mapOf("serverId" to "plugin:demo.alpha", "silent" to "maybe", "requestId" to "sa-badsilent"),
        )
        assertFalse(badSilent.ok)
        assertEquals(AutomationErrorCodes.BAD_REQUEST, badSilent.errorCode)

        // Protected argument triggers SelfElevationGuard.
        val selfElev = invokeHandler.handleInvoke(
            session = sessionManager.currentSnapshot(),
            arg = SourceActivateToolNames.SOURCE_ACTIVATE,
            extras = mapOf("serverId" to "settings.adb_test_session", "requestId" to "sa-elev"),
        )
        assertFalse(selfElev.ok)
        assertEquals(AutomationErrorCodes.SELF_ELEVATION_FORBIDDEN, selfElev.errorCode)

        // Switch to plugin:demo.alpha with silent=true.
        val switched = invokeHandler.handleInvoke(
            session = sessionManager.currentSnapshot(),
            arg = SourceActivateToolNames.SOURCE_ACTIVATE,
            extras = mapOf("serverId" to "plugin:demo.alpha", "silent" to "true", "requestId" to "sa-ok-1"),
        )
        assertTrue(switched.ok)
        assertEquals(true, spi.lastSilent)
        val dto1 = AutomationJson.decodeFromString<SourceActivateToolResponse>(switched.json)
        assertTrue(dto1.ok)
        assertTrue(dto1.switched)
        assertFalse(dto1.alreadyActive)
        assertTrue(dto1.silent)
        assertEquals("local_folder:default", dto1.previousServerId)
        assertEquals("plugin:demo.alpha", dto1.activeServerId)
        assertEquals("plugin", dto1.serverKind)

        // Repeat call on same source is idempotent (alreadyActive=true, switched=false).
        val repeat = invokeHandler.handleInvoke(
            session = sessionManager.currentSnapshot(),
            arg = SourceActivateToolNames.SOURCE_ACTIVATE,
            extras = mapOf("serverId" to "plugin:demo.alpha", "requestId" to "sa-ok-2"),
        )
        assertTrue(repeat.ok)
        assertEquals(false, spi.lastSilent)
        val dto2 = AutomationJson.decodeFromString<SourceActivateToolResponse>(repeat.json)
        assertTrue(dto2.ok)
        assertFalse(dto2.switched)
        assertTrue(dto2.alreadyActive)
    }

    @Test
    fun `source activate is exposed and behaves identically across ADB invoke and loopback MCP`() = runBlocking {
        val serverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val clock = MonotonicClock { 20_000L }
        val sessionManager = AdbAutomationSessionManager(clock)
        val guard = AutomationLifecycleGuard(sessionManager, clock).apply {
            onForegroundChanged(true)
            onWindowFocusChanged(true)
        }
        val spi = FakeSourceActivationSpi()
        val toolRegistry = ToolRegistry.createForTesting(setOf(SourceActivateToolContributor.createForTesting(spi)))
        val requestRegistry = AutomationRequestRegistry.createForTesting(clock, sessionManager)
        val ledger = AgentMutationLedgerStore(File(tempFolder.root, "mcp_${AgentMutationLedgerStore.FILE_NAME}"))
        val invokeHandler = DebugToolInvokeHandler(toolRegistry, requestRegistry, guard, ledger)
        val uiEngine = UiAutomationEngine.createForTesting(sessionManager, guard, requestRegistry, null, clock)
        val navHandler = DebugNavigationRouteHandler(sessionManager, uiEngine, ActionRegistry.Empty, toolRegistry)
        val adbDispatcher = DebugProviderDispatcher.createForTesting(
            sessionManager = sessionManager,
            lifecycleGuard = guard,
            requestRegistry = requestRegistry,
            navigationRouteHandler = navHandler,
            toolInvokeHandler = invokeHandler,
        )
        val rpcHandler = McpJsonRpcHandler.createForTesting(
            sessionManager = sessionManager,
            lifecycleGuard = guard,
            requestRegistry = requestRegistry,
            toolRegistry = toolRegistry,
            toolInvokeHandler = invokeHandler,
            uiAutomationEngine = uiEngine,
        )
        val mcpServer = LoopbackMcpServer.createForTesting(sessionManager, rpcHandler, serverScope)
        mcpServer.startObservingSession()
        try {
            // Without UI_ACT, MCP tools/list hides source.activate.
            sessionManager.startSession(
                scopes = setOf(AdbAutomationScope.UI_READ_NAV, AdbAutomationScope.MCP_LOOPBACK),
                ttlMs = 120_000L,
                enableMcpBridge = true,
            )
            val port = withTimeout(3_000L) { mcpServer.serverState.first { it.isRunning && it.port != null }.port!! }
            val token = sessionManager.readMcpBearerTokenForLocalUi()!!
            assertFalse(SourceActivateToolNames.SOURCE_ACTIVATE in mcpListTools(port, token))

            // Grant UI_ACT: both /v1/tools and MCP tools/list expose source.activate with serverId & silent.
            sessionManager.setScopeEnabled(AdbAutomationScope.UI_ACT, true)
            val adbCatalog = AutomationJson.decodeFromString<ToolsCatalogResponse>(
                adbDispatcher.dispatchReadUri("/v1/tools").json,
            )
            val adbTool = adbCatalog.tools.firstOrNull { it.id == SourceActivateToolNames.SOURCE_ACTIVATE }
            assertNotNull(adbTool)
            assertEquals(setOf("serverId", "silent"), adbTool!!.parametersSchema.map { it.name }.toSet())
            assertTrue(SourceActivateToolNames.SOURCE_ACTIVATE in mcpListTools(port, token))

            // Switch via ADB invoke -> plugin:demo.alpha.
            val adbRes = adbDispatcher.dispatchCall(
                method = "invoke",
                arg = SourceActivateToolNames.SOURCE_ACTIVATE,
                extras = mapOf("serverId" to "plugin:demo.alpha", "silent" to "true", "requestId" to "adb-sw-1"),
            )
            assertTrue(adbRes.ok)
            val adbDto = AutomationJson.decodeFromString<SourceActivateToolResponse>(adbRes.json)
            assertEquals("plugin:demo.alpha", adbDto.activeServerId)
            assertTrue(adbDto.switched)

            // Switch via loopback MCP tools/call -> plugin:demo.beta.
            val mcpRes = mcpCallSourceActivate(port, token, "plugin:demo.beta", silent = true, requestId = "mcp-sw-1")
            assertFalse(mcpRes.first)
            val mcpDto = AutomationJson.decodeFromString<SourceActivateToolResponse>(mcpRes.second)
            assertTrue(mcpDto.ok)
            assertEquals("plugin:demo.alpha", mcpDto.previousServerId)
            assertEquals("plugin:demo.beta", mcpDto.activeServerId)
            assertTrue(mcpDto.switched)
            assertTrue(mcpDto.silent)
        } finally {
            mcpServer.stopObservingAndShutdown()
            serverScope.cancel()
        }
    }

    private fun mcpListTools(port: Int, token: String): Set<String> {
        val resp = sendMcpJson(port, token, """{"jsonrpc":"2.0","id":1,"method":"tools/list"}""")
        return resp["result"]!!.jsonObject["tools"]!!.jsonArray
            .map { it.jsonObject["name"]!!.jsonPrimitive.content }
            .toSet()
    }

    private fun mcpCallSourceActivate(
        port: Int,
        token: String,
        serverId: String,
        silent: Boolean,
        requestId: String,
    ): Pair<Boolean, String> {
        val body = buildJsonObject {
            put("jsonrpc", "2.0")
            put("id", 2)
            put("method", "tools/call")
            put("params", buildJsonObject {
                put("name", SourceActivateToolNames.SOURCE_ACTIVATE)
                put("arguments", buildJsonObject {
                    put("serverId", JsonPrimitive(serverId))
                    put("silent", JsonPrimitive(silent))
                    put("requestId", JsonPrimitive(requestId))
                })
            })
        }.toString()
        val resp = sendMcpJson(port, token, body)
        val resultObj = resp["result"]!!.jsonObject
        val isError = resultObj["isError"]?.jsonPrimitive?.booleanOrNull == true
        val text = resultObj["content"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content
        return isError to text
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
            return AutomationJson.parseToJsonElement(raw.substring(split + 4)).jsonObject
        }
    }
}
