package com.amplayer.navidrome.automation

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.amplayer.navidrome.core.automation.protocol.AutomationJson
import com.amplayer.navidrome.core.automation.session.AdbAutomationScope
import dagger.hilt.android.EntryPointAccessors
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.Socket
import java.net.URL
import java.nio.charset.StandardCharsets
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LoopbackMcpAuthenticatedAndroidTest {

    @Test
    fun loopbackMcpServerEnforcesSecurityHeadersServesAuthenticatedRpcAndClosesOnRevoke() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val entryPoint = EntryPointAccessors.fromApplication(context, AdbAutomationEntryPoint::class.java)
        val sessionManager = entryPoint.adbAutomationSessionManager()
        val mcpServer = entryPoint.loopbackMcpServer()
        mcpServer.startObservingSession()

        var boundPort = -1
        try {
            sessionManager.startSession(
                scopes = setOf(AdbAutomationScope.UI_READ_NAV, AdbAutomationScope.PLAYLIST_READ),
                enableMcpBridge = true,
            )
            val running = withTimeout(5_000L) {
                mcpServer.serverState.first { it.isRunning && it.port != null }
            }
            boundPort = requireNotNull(running.port)
            val token = requireNotNull(sessionManager.readMcpBearerTokenForLocalUi())
            assertTrue(token.length >= 64)

            // 1. 401 without Authorization header
            val noAuth = httpRequest(
                port = boundPort,
                method = "POST",
                body = """{"jsonrpc":"2.0","id":1,"method":"initialize","params":{}}""",
                authHeader = null,
            )
            assertEquals(401, noAuth.statusCode)

            // 2. 403 bad Host header (sent over raw loopback socket to prevent client Host normalization)
            val badHostStatus = sendRawBadHostRequest(boundPort, token)
            assertEquals(403, badHostStatus)

            // 3. 403 non-empty Origin header
            val badOrigin = httpRequest(
                port = boundPort,
                method = "POST",
                body = """{"jsonrpc":"2.0","id":2,"method":"initialize","params":{}}""",
                authHeader = "Bearer $token",
                extraHeaders = mapOf("Origin" to "https://evil.example"),
            )
            assertEquals(403, badOrigin.statusCode)

            // 4. 405 GET
            val getMethod = httpRequest(
                port = boundPort,
                method = "GET",
                body = null,
                authHeader = "Bearer $token",
            )
            assertEquals(405, getMethod.statusCode)

            // 5. Positive authenticated initialize (200)
            val initResp = httpRequest(
                port = boundPort,
                method = "POST",
                body = """{"jsonrpc":"2.0","id":10,"method":"initialize","params":{}}""",
                authHeader = "Bearer $token",
            )
            assertEquals(200, initResp.statusCode)
            val initResult = AutomationJson.parseToJsonElement(initResp.body).jsonObject["result"]!!.jsonObject
            assertEquals("2025-03-26", initResult["protocolVersion"]!!.jsonPrimitive.content)
            assertEquals("WeiloX", initResult["serverInfo"]!!.jsonObject["name"]!!.jsonPrimitive.content)

            // 6. Positive notifications/initialized (202)
            val notifyResp = httpRequest(
                port = boundPort,
                method = "POST",
                body = """{"jsonrpc":"2.0","method":"notifications/initialized"}""",
                authHeader = "Bearer $token",
            )
            assertEquals(202, notifyResp.statusCode)

            // 7. Scope-filtered tools/list (200 — includes get_state & list_sources, excludes create_playlist)
            val listResp = httpRequest(
                port = boundPort,
                method = "POST",
                body = """{"jsonrpc":"2.0","id":11,"method":"tools/list"}""",
                authHeader = "Bearer $token",
            )
            assertEquals(200, listResp.statusCode)
            val toolNames = AutomationJson.parseToJsonElement(listResp.body)
                .jsonObject["result"]!!.jsonObject["tools"]!!.jsonArray
                .mapTo(LinkedHashSet()) { it.jsonObject["name"]!!.jsonPrimitive.content }
            assertTrue("get_state" in toolNames)
            assertTrue("list_sources" in toolNames)
            assertFalse("create_playlist" in toolNames)

            // 8. Authenticated tools/call get_state (200, isError=false)
            val callResp = httpRequest(
                port = boundPort,
                method = "POST",
                body = """{"jsonrpc":"2.0","id":12,"method":"tools/call","params":{"name":"get_state","arguments":{}}}""",
                authHeader = "Bearer $token",
            )
            assertEquals(200, callResp.statusCode)
            val callResult = AutomationJson.parseToJsonElement(callResp.body).jsonObject["result"]!!.jsonObject
            assertFalse(callResult["isError"]!!.jsonPrimitive.boolean)
            val textPayload = callResult["content"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content
            assertNotNull(textPayload)
            assertTrue(textPayload.contains("\"sessionActive\":true"))
        } finally {
            sessionManager.revokeSession("android_test_cleanup")
        }

        // 9. Confirm port closes immediately upon revokeSession
        withTimeout(3_000L) {
            mcpServer.serverState.first { !it.isRunning && it.port == null }
        }
        assertFalse(mcpServer.serverState.value.isRunning)
        assertNull(mcpServer.serverState.value.port)
        if (boundPort > 0) {
            try {
                Socket("localhost", boundPort).use {
                    fail("Expected connection refusal on revoked loopback MCP port $boundPort")
                }
            } catch (_: IOException) {
                // Expected once listening socket is closed.
            }
        }
    }

    private data class HttpCallResult(val statusCode: Int, val body: String)

    private fun httpRequest(
        port: Int,
        method: String,
        body: String?,
        authHeader: String?,
        extraHeaders: Map<String, String> = emptyMap(),
    ): HttpCallResult {
        val conn = (URL("http://localhost:$port/mcp").openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 5_000
            readTimeout = 5_000
            useCaches = false
            setRequestProperty("Connection", "close")
            if (authHeader != null) setRequestProperty("Authorization", authHeader)
            for ((k, v) in extraHeaders) setRequestProperty(k, v)
            if (body != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
            }
        }
        return try {
            if (body != null) {
                conn.outputStream.use { out ->
                    out.write(body.toByteArray(StandardCharsets.UTF_8))
                }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.use { String(it.readBytes(), StandardCharsets.UTF_8) }.orEmpty()
            HttpCallResult(code, text)
        } finally {
            conn.disconnect()
        }
    }

    private fun sendRawBadHostRequest(port: Int, token: String): Int {
        val raw = buildString {
            append("POST /mcp HTTP/1.1\r\n")
            append("Host: evil.example\r\n")
            append("Authorization: Bearer ").append(token).append("\r\n")
            append("Content-Type: application/json\r\n")
            append("Content-Length: 0\r\n")
            append("Connection: close\r\n\r\n")
        }
        Socket("localhost", port).use { socket ->
            socket.soTimeout = 5_000
            socket.getOutputStream().write(raw.toByteArray(StandardCharsets.ISO_8859_1))
            socket.getOutputStream().flush()
            val statusLine = BufferedReader(InputStreamReader(socket.getInputStream(), StandardCharsets.ISO_8859_1))
                .readLine()
                .orEmpty()
            return statusLine.split(' ').getOrNull(1)?.toIntOrNull() ?: -1
        }
    }
}
