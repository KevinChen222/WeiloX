package com.amplayer.navidrome.core.subsonic

import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.source.HostAccessDecision
import com.amplayer.navidrome.core.source.INTERNAL_PLUGIN_SERVER_ID_HEADER
import com.amplayer.navidrome.core.source.PluginNetworkPolicy
import com.amplayer.navidrome.core.source.PluginOutboundUrlGuard
import java.io.IOException
import java.net.InetAddress
import java.util.concurrent.TimeUnit
import okhttp3.Dns
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class SabrAndRedirectSecurityTest {

    @Test
    fun `createSabrClient disables auto-redirects, shares pool and dispatcher, and enforces outbound guard`() {
        MockWebServer().use { server ->
            server.start()
            val port = server.port
            val allowedPlugin = ServerId.forPlugin("sabr_allowed")
            val blockedLanPlugin = ServerId.forPlugin("sabr_no_lan")
            val guard = object : PluginOutboundUrlGuard {
                override fun networkPolicyFor(serverId: ServerId?): PluginNetworkPolicy = when (serverId) {
                    allowedPlugin -> PluginNetworkPolicy(
                        allowedHosts = listOf("media.allowed.example"),
                        allowPrivateNetwork = true,
                    )
                    blockedLanPlugin -> PluginNetworkPolicy(
                        allowedHosts = listOf("rebind.allowed.example"),
                        allowPrivateNetwork = false,
                    )
                    else -> PluginNetworkPolicy.UNRESTRICTED
                }
            }
            val fakeDns = Dns { hostname ->
                when (hostname) {
                    "media.allowed.example",
                    "other.denied.example",
                    "rebind.allowed.example",
                    -> listOf(InetAddress.getByAddress(hostname, byteArrayOf(127, 0, 0, 1)))
                    else -> Dns.SYSTEM.lookup(hostname)
                }
            }
            val baseClient = PluginOkHttpClientFactory.create(
                appVersionName = TEST_APP_VERSION_NAME,
                outboundUrlGuard = guard,
                dns = fakeDns,
            )
            val sabrClient = PluginOkHttpClientFactory.createSabrClient(baseClient)

            assertFalse(sabrClient.followRedirects)
            assertFalse(sabrClient.followSslRedirects)
            assertSame(baseClient.connectionPool, sabrClient.connectionPool)
            assertSame(baseClient.dispatcher, sabrClient.dispatcher)

            // 1. 307 redirect is returned raw (not followed) and internal server ID header is stripped.
            server.enqueue(
                MockResponse()
                    .setResponseCode(307)
                    .setHeader("Location", "http://media.allowed.example:$port/next-hop"),
            )
            val redirectReq = Request.Builder()
                .url("http://media.allowed.example:$port/sabr")
                .post(byteArrayOf(1, 2, 3).toRequestBody("application/x-protobuf".toMediaType()))
                .header(INTERNAL_PLUGIN_SERVER_ID_HEADER, allowedPlugin.value)
                .header("X-Client-Token", "secret-tok")
                .build()
            sabrClient.newCall(redirectReq).execute().use { resp ->
                assertEquals(307, resp.code)
                assertEquals("http://media.allowed.example:$port/next-hop", resp.header("Location"))
            }
            val recorded = requireNotNull(server.takeRequest(2, TimeUnit.SECONDS))
            assertNull(recorded.getHeader(INTERNAL_PLUGIN_SERVER_ID_HEADER))
            assertEquals("secret-tok", recorded.getHeader("X-Client-Token"))

            // 2. Disallowed host is blocked by PluginOutboundUrlGuard.
            val deniedReq = Request.Builder()
                .url("http://other.denied.example:$port/sabr")
                .post(byteArrayOf(1).toRequestBody("application/x-protobuf".toMediaType()))
                .header(INTERNAL_PLUGIN_SERVER_ID_HEADER, allowedPlugin.value)
                .build()
            try {
                sabrClient.newCall(deniedReq).execute().close()
                fail("Expected disallowed host to be blocked")
            } catch (blocked: PluginOutboundBlockedException) {
                assertEquals(HostAccessDecision.BLOCKED_NOT_IN_ALLOWLIST, blocked.decision)
            }

            // 3. Private/loopback DNS rebinding is blocked when allowPrivateNetwork=false.
            val rebindReq = Request.Builder()
                .url("http://rebind.allowed.example:$port/sabr")
                .post(byteArrayOf(1).toRequestBody("application/x-protobuf".toMediaType()))
                .header(INTERNAL_PLUGIN_SERVER_ID_HEADER, blockedLanPlugin.value)
                .build()
            try {
                sabrClient.newCall(rebindReq).execute().close()
                fail("Expected loopback DNS resolution to be blocked")
            } catch (e: IOException) {
                val blocked = generateSequence<Throwable>(e) { it.cause }
                    .filterIsInstance<PluginOutboundBlockedException>()
                    .firstOrNull()
                assertNotNull("Expected PluginOutboundBlockedException cause, got $e", blocked)
            }
        }
    }

    @Test
    fun `CrossHostRedirectHeaderStripInterceptor strips custom sensitive headers cross-origin but keeps them same-origin`() {
        MockWebServer().use { originServer ->
            MockWebServer().use { targetServer ->
                originServer.start()
                targetServer.start()

                val fakeDns = Dns { hostname ->
                    when (hostname) {
                        "origin.media.example", "cdn.other.example" ->
                            listOf(InetAddress.getByAddress(hostname, byteArrayOf(127, 0, 0, 1)))
                        else -> Dns.SYSTEM.lookup(hostname)
                    }
                }
                val client = PluginOkHttpClientFactory.create(
                    appVersionName = TEST_APP_VERSION_NAME,
                    outboundUrlGuard = null,
                    dns = fakeDns,
                )

                // Same-origin redirect keeps all headers.
                originServer.enqueue(
                    MockResponse()
                        .setResponseCode(302)
                        .setHeader("Location", "http://origin.media.example:${originServer.port}/same-target"),
                )
                originServer.enqueue(MockResponse().setResponseCode(200).setBody("same-ok"))
                val sameOriginReq = Request.Builder()
                    .url("http://origin.media.example:${originServer.port}/start-same")
                    .header("Authorization", "Bearer top-secret")
                    .header("Cookie", "SID=abc")
                    .header("X-Auth-Token", "auth-secret")
                    .header("X-Custom-Visitor-Id", "visitor-123")
                    .header("Media-User-Token", "mut-456")
                    .header("X-Benign-Header", "keep-me")
                    .build()
                client.newCall(sameOriginReq).execute().use { resp ->
                    assertEquals(200, resp.code)
                }
                originServer.takeRequest(2, TimeUnit.SECONDS)
                val sameTarget = requireNotNull(originServer.takeRequest(2, TimeUnit.SECONDS))
                assertEquals("Bearer top-secret", sameTarget.getHeader("Authorization"))
                assertEquals("SID=abc", sameTarget.getHeader("Cookie"))
                assertEquals("auth-secret", sameTarget.getHeader("X-Auth-Token"))
                assertEquals("visitor-123", sameTarget.getHeader("X-Custom-Visitor-Id"))
                assertEquals("mut-456", sameTarget.getHeader("Media-User-Token"))
                assertEquals("keep-me", sameTarget.getHeader("X-Benign-Header"))

                // Cross-origin redirect strips ALL sensitive headers while preserving benign headers.
                originServer.enqueue(
                    MockResponse()
                        .setResponseCode(302)
                        .setHeader("Location", "http://cdn.other.example:${targetServer.port}/cross-target"),
                )
                targetServer.enqueue(MockResponse().setResponseCode(200).setBody("cross-ok"))
                val crossOriginReq = Request.Builder()
                    .url("http://origin.media.example:${originServer.port}/start-cross")
                    .header("Authorization", "Bearer top-secret")
                    .header("Proxy-Authorization", "Basic cHJveHk=")
                    .header("Cookie", "SID=abc")
                    .header("X-Auth-Token", "auth-secret")
                    .header("X-Session-Id", "sess-secret")
                    .header("X-Custom-Visitor-Id", "visitor-123")
                    .header("Media-User-Token", "mut-456")
                    .header("X-CSRF-Token", "csrf-789")
                    .header("X-Api-Key", "api-key-000")
                    .header("X-Benign-Header", "keep-me")
                    .build()
                client.newCall(crossOriginReq).execute().use { resp ->
                    assertEquals(200, resp.code)
                }
                val crossTarget = requireNotNull(targetServer.takeRequest(2, TimeUnit.SECONDS))
                assertNull(crossTarget.getHeader("Authorization"))
                assertNull(crossTarget.getHeader("Proxy-Authorization"))
                assertNull(crossTarget.getHeader("Cookie"))
                assertNull(crossTarget.getHeader("X-Auth-Token"))
                assertNull(crossTarget.getHeader("X-Session-Id"))
                assertNull(crossTarget.getHeader("X-Custom-Visitor-Id"))
                assertNull(crossTarget.getHeader("Media-User-Token"))
                assertNull(crossTarget.getHeader("X-CSRF-Token"))
                assertNull(crossTarget.getHeader("X-Api-Key"))
                assertEquals("keep-me", crossTarget.getHeader("X-Benign-Header"))
                assertTrue(crossTarget.getHeader("User-Agent")?.isNotBlank() == true)
            }
        }
    }
}
