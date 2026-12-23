package com.amplayer.navidrome.core.automation.mcp

import com.amplayer.navidrome.core.automation.agent.AgentCreatePlaylistOutcome
import com.amplayer.navidrome.core.automation.agent.AgentModifyTracksOutcome
import com.amplayer.navidrome.core.automation.agent.AgentMutationLedgerStore
import com.amplayer.navidrome.core.automation.agent.AgentPlaylistBackend
import com.amplayer.navidrome.core.automation.agent.AgentPlaylistMutationStatus
import com.amplayer.navidrome.core.automation.agent.AgentPlaylistToolContributors
import com.amplayer.navidrome.core.automation.agent.AgentPlaylistTracksPage
import com.amplayer.navidrome.core.automation.agent.AgentPlaylistsPage
import com.amplayer.navidrome.core.automation.agent.AgentPluginToolDispatcher
import com.amplayer.navidrome.core.automation.agent.AgentPostWriteNavOutcome
import com.amplayer.navidrome.core.automation.agent.AgentPostWriteNavigationStatus
import com.amplayer.navidrome.core.automation.agent.AgentRateLimitState
import com.amplayer.navidrome.core.automation.agent.AgentResolvedTrack
import com.amplayer.navidrome.core.automation.agent.AgentSearchPage
import com.amplayer.navidrome.core.automation.agent.AgentSourceSummary
import com.amplayer.navidrome.core.automation.agent.AgentTaskBudget
import com.amplayer.navidrome.core.automation.agent.SourcePayloadSessionCache
import com.amplayer.navidrome.core.automation.navigation.UiAutomationEngine
import com.amplayer.navidrome.core.automation.protocol.AutomationErrorCodes
import com.amplayer.navidrome.core.automation.protocol.AutomationJson
import com.amplayer.navidrome.core.automation.protocol.AutomationRequestRegistry
import com.amplayer.navidrome.core.automation.registry.ToolRegistry
import com.amplayer.navidrome.core.automation.session.AdbAutomationScope
import com.amplayer.navidrome.core.automation.session.AdbAutomationSessionManager
import com.amplayer.navidrome.core.automation.session.AutomationLifecycleGuard
import com.amplayer.navidrome.core.automation.session.MonotonicClock
import com.amplayer.navidrome.core.automation.transport.DebugToolInvokeHandler
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.InetAddress
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.Locale
import java.util.Optional
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class LoopbackMcpServerTest {

    private var nowMs: Long = 10_000L
    private lateinit var tempDir: java.io.File
    private lateinit var serverScope: CoroutineScope
    private lateinit var sessionManager: AdbAutomationSessionManager
    private lateinit var lifecycleGuard: AutomationLifecycleGuard
    private lateinit var requestRegistry: AutomationRequestRegistry
    private lateinit var ledgerStore: AgentMutationLedgerStore
    private lateinit var dispatcher: AgentPluginToolDispatcher
    private lateinit var toolRegistry: ToolRegistry
    private lateinit var server: LoopbackMcpServer
    private lateinit var fakeBackend: FakeAgentPlaylistBackend

    @Before
    fun setUp() {
        nowMs = 10_000L
        tempDir = Files.createTempDirectory("loopback-mcp-test").toFile()
        serverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val clock = MonotonicClock { nowMs }
        sessionManager = AdbAutomationSessionManager(clock)
        lifecycleGuard = AutomationLifecycleGuard(sessionManager, clock)
        requestRegistry = AutomationRequestRegistry(clock, sessionManager, Optional.empty())
        val payloadCache = SourcePayloadSessionCache(sessionManager)
        ledgerStore = AgentMutationLedgerStore(java.io.File(tempDir, AgentMutationLedgerStore.FILE_NAME))
        fakeBackend = FakeAgentPlaylistBackend()
        dispatcher = AgentPluginToolDispatcher.createForTesting(
            sessionManager = sessionManager,
            lifecycleGuard = lifecycleGuard,
            payloadCache = payloadCache,
            ledgerStore = ledgerStore,
            backend = fakeBackend,
        )
        toolRegistry = ToolRegistry.createForTesting(AgentPlaylistToolContributors.createAll(dispatcher))
        val toolInvokeHandler = DebugToolInvokeHandler(
            toolRegistry = toolRegistry,
            requestRegistry = requestRegistry,
            lifecycleGuard = lifecycleGuard,
            ledgerStore = ledgerStore,
        )
        val uiEngine = UiAutomationEngine.createForTesting(
            sessionManager = sessionManager,
            lifecycleGuard = lifecycleGuard,
            requestRegistry = requestRegistry,
            hostBridge = null,
            clock = clock,
        )
        val rpcHandler = McpJsonRpcHandler.createForTesting(
            sessionManager = sessionManager,
            lifecycleGuard = lifecycleGuard,
            requestRegistry = requestRegistry,
            toolRegistry = toolRegistry,
            toolInvokeHandler = toolInvokeHandler,
            uiAutomationEngine = uiEngine,
        )
        server = LoopbackMcpServer.createForTesting(
            sessionManager = sessionManager,
            rpcHandler = rpcHandler,
            coroutineScope = serverScope,
        )
        server.startObservingSession()
    }

    @After
    fun tearDown() {
        server.stopObservingAndShutdown()
        serverScope.cancel()
        tempDir.deleteRecursively()
    }

    @Test
    fun missingOrWrongBearerTokenReturns401() = runBlocking {
        val (port, _) = startMcpSession(setOf(AdbAutomationScope.UI_READ_NAV))
        val body = """{"jsonrpc":"2.0","id":1,"method":"initialize","params":{}}"""

        val missingAuth = sendRawPost(port = port, body = body, authHeader = null)
        assertEquals(401, missingAuth.statusCode)
        assertEquals("Bearer", missingAuth.headers["www-authenticate"])

        val wrongAuth = sendRawPost(port = port, body = body, authHeader = "Bearer deadbeef")
        assertEquals(401, wrongAuth.statusCode)
        assertEquals("Bearer", wrongAuth.headers["www-authenticate"])
    }

    @Test
    fun maliciousHostHeaderReturns403() = runBlocking {
        val (port, token) = startMcpSession(setOf(AdbAutomationScope.UI_READ_NAV))
        val body = """{"jsonrpc":"2.0","id":1,"method":"initialize","params":{}}"""

        val response = sendRawPost(
            port = port,
            body = body,
            hostHeader = "evil.com",
            authHeader = "Bearer $token",
        )
        assertEquals(403, response.statusCode)
        assertTrue(response.bodyText.contains("forbidden_host"))
    }

    @Test
    fun nonEmptyOriginHeaderReturns403() = runBlocking {
        val (port, token) = startMcpSession(setOf(AdbAutomationScope.UI_READ_NAV))
        val body = """{"jsonrpc":"2.0","id":1,"method":"initialize","params":{}}"""

        val response = sendRawPost(
            port = port,
            body = body,
            authHeader = "Bearer $token",
            extraHeaders = mapOf("Origin" to "https://evil.example"),
        )
        assertEquals(403, response.statusCode)
        assertTrue(response.bodyText.contains("forbidden_origin"))
    }

    @Test
    fun oversizedBodyExceeding256KiBReturns413() = runBlocking {
        val (port, token) = startMcpSession(setOf(AdbAutomationScope.UI_READ_NAV))
        val oversizedLength = LoopbackMcpHttpParser.MAX_BODY_BYTES + 1
        val rawRequest = buildString {
            append("POST /mcp HTTP/1.1\r\n")
            append("Host: localhost:$port\r\n")
            append("Authorization: Bearer $token\r\n")
            append("Content-Type: application/json\r\n")
            append("Content-Length: $oversizedLength\r\n")
            append("\r\n")
        }

        val response = sendRawHttp(port, rawRequest.toByteArray(StandardCharsets.ISO_8859_1))
        assertEquals(413, response.statusCode)
        assertTrue(response.bodyText.contains("payload_too_large"))
    }

    @Test
    fun oversizedHeadersWrongPathAndNonPostRejectedWithExactStatusCodes() = runBlocking {
        val (port, token) = startMcpSession(setOf(AdbAutomationScope.UI_READ_NAV))

        val wrongPath = sendRawPost(port = port, path = "/wrong", body = "{}", authHeader = "Bearer $token")
        assertEquals(404, wrongPath.statusCode)

        val getMethod = sendRawHttp(
            port,
            ("GET /mcp HTTP/1.1\r\nHost: localhost:$port\r\nAuthorization: Bearer $token\r\n\r\n")
                .toByteArray(StandardCharsets.ISO_8859_1),
        )
        assertEquals(405, getMethod.statusCode)
        assertEquals("POST", getMethod.headers["allow"])

        val hugeHeaderValue = "x".repeat(LoopbackMcpHttpParser.MAX_HEADER_BYTES + 64)
        val hugeHeaders = sendRawHttp(
            port,
            ("POST /mcp HTTP/1.1\r\nHost: localhost:$port\r\nX-Pad: $hugeHeaderValue\r\n\r\n")
                .toByteArray(StandardCharsets.ISO_8859_1),
        )
        assertEquals(431, hugeHeaders.statusCode)
    }

    @Test
    fun malformedJsonUnknownMethodAndInvalidParamsReturnJsonRpcErrors() = runBlocking {
        val (port, token) = startMcpSession(setOf(AdbAutomationScope.UI_READ_NAV))

        val malformed = sendRawPost(port = port, body = "{not-json", authHeader = "Bearer $token")
        assertEquals(200, malformed.statusCode)
        val malformedJson = AutomationJson.parseToJsonElement(malformed.bodyText).jsonObject
        assertEquals(McpJsonRpcHandler.JSON_RPC_PARSE_ERROR, malformedJson["error"]!!.jsonObject["code"]!!.jsonPrimitive.int)

        val unknownMethod = sendRawPost(
            port = port,
            body = """{"jsonrpc":"2.0","id":7,"method":"unknown/op"}""",
            authHeader = "Bearer $token",
        )
        assertEquals(200, unknownMethod.statusCode)
        val unknownJson = AutomationJson.parseToJsonElement(unknownMethod.bodyText).jsonObject
        assertEquals(McpJsonRpcHandler.JSON_RPC_METHOD_NOT_FOUND, unknownJson["error"]!!.jsonObject["code"]!!.jsonPrimitive.int)

        val invalidParams = sendRawPost(
            port = port,
            body = """{"jsonrpc":"2.0","id":8,"method":"tools/call","params":{}}""",
            authHeader = "Bearer $token",
        )
        assertEquals(200, invalidParams.statusCode)
        val invalidParamsJson = AutomationJson.parseToJsonElement(invalidParams.bodyText).jsonObject
        assertEquals(McpJsonRpcHandler.JSON_RPC_INVALID_PARAMS, invalidParamsJson["error"]!!.jsonObject["code"]!!.jsonPrimitive.int)
    }

    @Test
    fun initializeNotificationsScopeFilteredToolsListToolsCallAndSelfElevationGuardWorkEndToEnd() = runBlocking {
        val (port, token) = startMcpSession(setOf(AdbAutomationScope.UI_READ_NAV))

        // 1. initialize
        val initResp = sendRawPost(
            port = port,
            body = """{"jsonrpc":"2.0","id":1,"method":"initialize","params":{}}""",
            authHeader = "Bearer $token",
        )
        assertEquals(200, initResp.statusCode)
        val initResult = AutomationJson.parseToJsonElement(initResp.bodyText).jsonObject["result"]!!.jsonObject
        assertEquals("2025-03-26", initResult["protocolVersion"]!!.jsonPrimitive.content)
        assertNotNull(initResult["capabilities"]!!.jsonObject["tools"])
        assertEquals("WeiloX", initResult["serverInfo"]!!.jsonObject["name"]!!.jsonPrimitive.content)
        assertEquals("1", initResult["serverInfo"]!!.jsonObject["version"]!!.jsonPrimitive.content)

        // 2. notifications/initialized -> 202 empty body
        val notifyResp = sendRawPost(
            port = port,
            body = """{"jsonrpc":"2.0","method":"notifications/initialized"}""",
            authHeader = "Bearer $token",
        )
        assertEquals(202, notifyResp.statusCode)
        assertEquals(0, notifyResp.bodyBytes.size)

        // 3. tools/list filtered strictly by grantedScopes (only UI_READ_NAV -> no playlist tools)
        val navOnlyTools = fetchToolNames(port, token)
        assertTrue(navOnlyTools.containsAll(listOf("get_state", "list_targets", "plan_navigation", "goto_target")))
        assertFalse("list_sources" in navOnlyTools)
        assertFalse("create_playlist" in navOnlyTools)

        // 4. Grant PLAYLIST_READ -> read playlist tools appear, write playlist tools stay hidden
        sessionManager.setScopeEnabled(AdbAutomationScope.PLAYLIST_READ, true)
        val readTools = fetchToolNames(port, token)
        assertTrue("list_sources" in readTools)
        assertTrue("search_catalog" in readTools)
        assertTrue("list_user_playlists" in readTools)
        assertTrue("get_playlist_tracks" in readTools)
        assertFalse("create_playlist" in readTools)
        assertFalse("modify_playlist_tracks" in readTools)

        // 5. tools/call list_sources -> invokes shared AgentPluginToolDispatcher
        val callResp = sendRawPost(
            port = port,
            body = """{"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"list_sources","arguments":{"requestId":"mcp-list-001"}}}""",
            authHeader = "Bearer $token",
        )
        assertEquals(200, callResp.statusCode)
        val callResult = AutomationJson.parseToJsonElement(callResp.bodyText).jsonObject["result"]!!.jsonObject
        assertFalse(callResult["isError"]!!.jsonPrimitive.boolean)
        val contentText = callResult["content"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content
        assertTrue(contentText.contains("plugin:demo"))
        assertEquals(1, fakeBackend.listSourcesCallCount)

        // 6. SelfElevationGuard rejection inside tools/call
        val elevationResp = sendRawPost(
            port = port,
            body = """{"jsonrpc":"2.0","id":4,"method":"tools/call","params":{"name":"rotate_mcp_token","arguments":{"target":"settings.adb_test_session"}}}""",
            authHeader = "Bearer $token",
        )
        assertEquals(200, elevationResp.statusCode)
        val elevationResult = AutomationJson.parseToJsonElement(elevationResp.bodyText).jsonObject["result"]!!.jsonObject
        assertTrue(elevationResult["isError"]!!.jsonPrimitive.boolean)
        val elevationPayload = elevationResult["content"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content
        assertTrue(elevationPayload.contains(AutomationErrorCodes.SELF_ELEVATION_FORBIDDEN))
    }

    @Test
    fun sessionRevokeImmediatelyShutsDownServerSocketAndRefusesConnections() = runBlocking {
        val (port, token) = startMcpSession(setOf(AdbAutomationScope.UI_READ_NAV))
        val okResp = sendRawPost(
            port = port,
            body = """{"jsonrpc":"2.0","id":1,"method":"initialize","params":{}}""",
            authHeader = "Bearer $token",
        )
        assertEquals(200, okResp.statusCode)

        sessionManager.revokeSession("test_revoke")

        assertFalse(server.serverState.value.isRunning)
        assertNull(server.serverState.value.port)
        assertConnectionRefused(port)
    }

    @Test
    fun disablingMcpLoopbackScopeShutsDownServerSocketAndRefusesConnections() = runBlocking {
        val (port, token) = startMcpSession(setOf(AdbAutomationScope.UI_READ_NAV))
        val okResp = sendRawPost(
            port = port,
            body = """{"jsonrpc":"2.0","id":1,"method":"initialize","params":{}}""",
            authHeader = "Bearer $token",
        )
        assertEquals(200, okResp.statusCode)

        sessionManager.setMcpBridgeEnabled(false)
        withTimeout(3_000L) {
            server.serverState.first { !it.isRunning && it.port == null }
        }

        assertConnectionRefused(port)
    }

    @Test
    fun replacingActiveSessionRebindsCleanlyAndRotatesToken() = runBlocking {
        val (firstPort, firstToken) = startMcpSession(setOf(AdbAutomationScope.UI_READ_NAV))
        val (secondPort, secondToken) = startMcpSession(setOf(AdbAutomationScope.UI_READ_NAV, AdbAutomationScope.PLAYLIST_READ))
        assertTrue(firstToken != secondToken)
        if (firstPort != secondPort) {
            assertConnectionRefused(firstPort)
        }
        val okResp = sendRawPost(
            port = secondPort,
            body = """{"jsonrpc":"2.0","id":1,"method":"initialize","params":{}}""",
            authHeader = "Bearer $secondToken",
        )
        assertEquals(200, okResp.statusCode)
    }

    private suspend fun startMcpSession(scopes: Set<AdbAutomationScope>): Pair<Int, String> {
        sessionManager.startSession(scopes = scopes, enableMcpBridge = true)
        val runningState = withTimeout(3_000L) {
            server.serverState.first { it.isRunning && it.port != null }
        }
        val token = sessionManager.readMcpBearerTokenForLocalUi()
        assertNotNull(token)
        return runningState.port!! to token!!
    }

    private fun fetchToolNames(port: Int, token: String): Set<String> {
        val response = sendRawPost(
            port = port,
            body = """{"jsonrpc":"2.0","id":2,"method":"tools/list"}""",
            authHeader = "Bearer $token",
        )
        assertEquals(200, response.statusCode)
        val tools: JsonArray = AutomationJson.parseToJsonElement(response.bodyText)
            .jsonObject["result"]!!.jsonObject["tools"]!!.jsonArray
        return tools.mapTo(LinkedHashSet()) { it.jsonObject["name"]!!.jsonPrimitive.content }
    }

    private fun assertConnectionRefused(port: Int) {
        val loopback = InetAddress.getByAddress("localhost", byteArrayOf(127, 0, 0, 1))
        val deadlineNanos = System.nanoTime() + 1_000_000_000L
        while (true) {
            try {
                Socket(loopback, port).use {
                    if (System.nanoTime() >= deadlineNanos) {
                        fail("Expected connection refusal after loopback MCP shutdown on port $port")
                    }
                }
            } catch (_: IOException) {
                // Expected once ServerSocket is closed and its accept thread releases the kernel fd.
                return
            }
            Thread.sleep(10L)
        }
    }

    private fun sendRawPost(
        port: Int,
        body: String,
        path: String = "/mcp",
        hostHeader: String = "localhost:$port",
        authHeader: String?,
        extraHeaders: Map<String, String> = emptyMap(),
    ): RawHttpResponse {
        val bodyBytes = body.toByteArray(StandardCharsets.UTF_8)
        val headerBuilder = StringBuilder()
        headerBuilder.append("POST ").append(path).append(" HTTP/1.1\r\n")
        headerBuilder.append("Host: ").append(hostHeader).append("\r\n")
        if (authHeader != null) {
            headerBuilder.append("Authorization: ").append(authHeader).append("\r\n")
        }
        headerBuilder.append("Content-Type: application/json\r\n")
        headerBuilder.append("Content-Length: ").append(bodyBytes.size).append("\r\n")
        for ((k, v) in extraHeaders) {
            headerBuilder.append(k).append(": ").append(v).append("\r\n")
        }
        headerBuilder.append("\r\n")
        val reqBytes = ByteArrayOutputStream().apply {
            write(headerBuilder.toString().toByteArray(StandardCharsets.ISO_8859_1))
            write(bodyBytes)
        }.toByteArray()
        return sendRawHttp(port, reqBytes)
    }

    private fun sendRawHttp(port: Int, requestBytes: ByteArray): RawHttpResponse {
        val loopback = InetAddress.getByAddress("localhost", byteArrayOf(127, 0, 0, 1))
        Socket(loopback, port).use { socket ->
            socket.soTimeout = 5_000
            socket.getOutputStream().use { out ->
                out.write(requestBytes)
                out.flush()
                socket.shutdownOutput()
                val rawResponse = socket.getInputStream().readBytes()
                return parseRawHttpResponse(rawResponse)
            }
        }
    }

    private fun parseRawHttpResponse(raw: ByteArray): RawHttpResponse {
        val separator = byteArrayOf('\r'.code.toByte(), '\n'.code.toByte(), '\r'.code.toByte(), '\n'.code.toByte())
        var splitIdx = -1
        for (i in 0..raw.size - separator.size) {
            if (raw[i] == separator[0] && raw[i + 1] == separator[1] &&
                raw[i + 2] == separator[2] && raw[i + 3] == separator[3]
            ) {
                splitIdx = i
                break
            }
        }
        assertTrue("Expected HTTP header separator in response", splitIdx >= 0)
        val headerLines = String(raw, 0, splitIdx, StandardCharsets.ISO_8859_1).split("\r\n")
        val statusCode = headerLines.first().split(' ')[1].toInt()
        val headers = LinkedHashMap<String, String>()
        for (line in headerLines.drop(1)) {
            val idx = line.indexOf(':')
            if (idx > 0) {
                headers[line.substring(0, idx).trim().lowercase(Locale.ROOT)] = line.substring(idx + 1).trim()
            }
        }
        val bodyBytes = raw.copyOfRange(splitIdx + 4, raw.size)
        return RawHttpResponse(statusCode = statusCode, headers = headers, bodyBytes = bodyBytes)
    }

    private data class RawHttpResponse(
        val statusCode: Int,
        val headers: Map<String, String>,
        val bodyBytes: ByteArray,
    ) {
        val bodyText: String get() = String(bodyBytes, StandardCharsets.UTF_8)
    }

    private class FakeAgentPlaylistBackend : AgentPlaylistBackend {
        var listSourcesCallCount: Int = 0

        override suspend fun listSources(): List<AgentSourceSummary> {
            listSourcesCallCount += 1
            return listOf(
                AgentSourceSummary(
                    serverId = "plugin:demo",
                    name = "Demo Plugin",
                    sourceKind = "plugin",
                    pluginId = "demo",
                    accountRef = "acct-1",
                    isLoggedIn = true,
                    isActive = true,
                    canSearch = true,
                    canListPlaylists = true,
                    canGetPlaylistTracks = true,
                ),
            )
        }

        override suspend fun currentAccountRef(serverId: String): String = "acct-1"

        override suspend fun isRateLimited(serverId: String): AgentRateLimitState = AgentRateLimitState()

        override suspend fun searchCatalog(
            serverId: String,
            accountRef: String,
            query: String,
            page: Int,
            limit: Int,
            budget: AgentTaskBudget,
        ): AgentSearchPage = AgentSearchPage()

        override suspend fun listUserPlaylists(
            serverId: String,
            accountRef: String,
            page: Int,
            limit: Int,
            budget: AgentTaskBudget,
        ): AgentPlaylistsPage = AgentPlaylistsPage()

        override suspend fun getPlaylistTracks(
            serverId: String,
            accountRef: String,
            playlistId: String,
            page: Int,
            limit: Int,
            budget: AgentTaskBudget,
        ): AgentPlaylistTracksPage = AgentPlaylistTracksPage(playlistId = playlistId)

        override suspend fun createPlaylist(
            serverId: String,
            accountRef: String,
            name: String,
            initialTracks: List<AgentResolvedTrack>,
            budget: AgentTaskBudget,
        ): AgentCreatePlaylistOutcome = AgentCreatePlaylistOutcome(status = AgentPlaylistMutationStatus.CREATED)

        override suspend fun modifyPlaylistTracks(
            serverId: String,
            accountRef: String,
            playlistId: String,
            addTracks: List<AgentResolvedTrack>,
            removeSongIds: List<String>,
            budget: AgentTaskBudget,
        ): AgentModifyTracksOutcome = AgentModifyTracksOutcome(
            status = AgentPlaylistMutationStatus.COMPLETED,
            playlistId = playlistId,
        )

        override suspend fun navigateToPlaylistAfterWrite(
            serverId: String,
            playlistId: String,
            allowServerSwitch: Boolean,
        ): AgentPostWriteNavOutcome = AgentPostWriteNavOutcome(AgentPostWriteNavigationStatus.NOT_REQUESTED)
    }
}
