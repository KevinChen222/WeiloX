package com.amplayer.navidrome.core.subsonic

import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.source.HostAccessDecision
import com.amplayer.navidrome.core.source.INTERNAL_PLUGIN_SERVER_ID_HEADER
import com.amplayer.navidrome.core.source.PluginLocalHelperUnavailableException
import com.amplayer.navidrome.core.source.PluginNetworkPolicy
import com.amplayer.navidrome.core.source.PluginOutboundUrlGuard
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.ServerSocket
import java.net.SocketAddress
import java.net.URI
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import okhttp3.Call
import okhttp3.Dns
import okhttp3.EventListener
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class Stage4PluginLoopbackAndErrorTest {

    @Test
    fun loopbackBypassProxySelectorForcesNoProxyForLoopbackAndDelegatesPublicHosts() {
        val externalProxy = Proxy(Proxy.Type.HTTP, InetSocketAddress.createUnresolved("proxy.corp.local", 8080))
        val fakeSystemSelector = object : ProxySelector() {
            override fun select(uri: URI?): List<Proxy> = listOf(externalProxy)
            override fun connectFailed(uri: URI?, sa: SocketAddress?, ioe: IOException?) = Unit
        }
        val selector = LoopbackBypassProxySelector(delegateProvider = { fakeSystemSelector })

        assertEquals(listOf(Proxy.NO_PROXY), selector.select(URI("http://127.0.0.1:17861/audio/secret-ticket.m4a")))
        assertEquals(listOf(Proxy.NO_PROXY), selector.select(URI("http://localhost:17861/rpc")))
        assertEquals(listOf(Proxy.NO_PROXY), selector.select(URI("http://[::1]:17861/rpc")))
        assertEquals(listOf(externalProxy), selector.select(URI("https://cdn.example.com/track.m4a")))
    }

    @Test
    fun pluginOkHttpClientAllowsAuthorizedLoopbackAndBlocksUnauthorizedLoopback() {
        val server = MockWebServer()
        server.enqueue(MockResponse().setResponseCode(200).setBody("ok-audio"))
        server.start()
        try {
            val allowedPlugin = ServerId.forPlugin("helper_allowed")
            val blockedPlugin = ServerId.forPlugin("helper_blocked")
            val guard = object : PluginOutboundUrlGuard {
                override fun networkPolicyFor(serverId: ServerId?): PluginNetworkPolicy = when (serverId) {
                    allowedPlugin -> PluginNetworkPolicy(
                        allowedHosts = listOf("127.0.0.1"),
                        allowPrivateNetwork = true,
                    )
                    blockedPlugin -> PluginNetworkPolicy(
                        allowedHosts = listOf("127.0.0.1"),
                        allowPrivateNetwork = false,
                    )
                    else -> PluginNetworkPolicy.UNRESTRICTED
                }
            }
            val client = PluginOkHttpClientFactory.create(
                appVersionName = "2.0.38",
                outboundUrlGuard = guard,
            )

            val ticketUrl = "http://127.0.0.1:${server.port}/audio/opaque_ticket_123456.m4a"
            client.newCall(
                Request.Builder()
                    .url(ticketUrl)
                    .header(INTERNAL_PLUGIN_SERVER_ID_HEADER, allowedPlugin.value)
                    .build(),
            ).execute().use { response ->
                assertEquals(200, response.code)
                assertEquals("ok-audio", response.body.string())
            }

            try {
                client.newCall(
                    Request.Builder()
                        .url(ticketUrl)
                        .header(INTERNAL_PLUGIN_SERVER_ID_HEADER, blockedPlugin.value)
                        .build(),
                ).execute().close()
                fail("Expected PluginOutboundBlockedException when allowPrivateNetwork=false")
            } catch (blocked: PluginOutboundBlockedException) {
                assertEquals(HostAccessDecision.BLOCKED_PRIVATE_NETWORK, blocked.decision)
                assertFalse(
                    "Blocked exception must never leak ticket path",
                    blocked.message.orEmpty().contains("opaque_ticket_123456"),
                )
            }
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun pluginOkHttpClientMapsLoopbackConnectionRefusedWithoutLeakingTicketPath() {
        val unusedPort = ServerSocket(0).use { it.localPort }
        val allowedPlugin = ServerId.forPlugin("helper_refused")
        val guard = object : PluginOutboundUrlGuard {
            override fun networkPolicyFor(serverId: ServerId?): PluginNetworkPolicy =
                PluginNetworkPolicy(allowedHosts = listOf("127.0.0.1"), allowPrivateNetwork = true)
        }
        val client = PluginOkHttpClientFactory.create(
            appVersionName = "2.0.38",
            connectTimeoutSeconds = 3L,
            outboundUrlGuard = guard,
        )

        val secretTicketPath = "/audio/deadbeef1234567890secret.m4a"
        try {
            client.newCall(
                Request.Builder()
                    .url("http://127.0.0.1:$unusedPort$secretTicketPath")
                    .header(INTERNAL_PLUGIN_SERVER_ID_HEADER, allowedPlugin.value)
                    .build(),
            ).execute().close()
            fail("Expected PluginLocalHelperUnavailableException")
        } catch (ex: PluginLocalHelperUnavailableException) {
            assertEquals("127.0.0.1", ex.host)
            assertEquals(unusedPort, ex.port)
            assertFalse(
                "Error message must not leak ticket path",
                ex.message.orEmpty().contains("deadbeef1234567890secret"),
            )
            assertTrue(
                ex.message == PluginLocalHelperUnavailableException.MESSAGE_ZH ||
                    ex.message == PluginLocalHelperUnavailableException.MESSAGE_EN,
            )
        }
    }

    @Test
    fun systemHttpProxyOnLoopbackAllowsPublicTargetsWhileBlockingPrivateLiterals() {
        val mockProxy = MockWebServer()
        mockProxy.enqueue(MockResponse().setResponseCode(200).setBody("provision-ok"))
        mockProxy.enqueue(MockResponse().setResponseCode(200).setBody("media-ok"))
        mockProxy.start()
        try {
            val loopbackProxy = Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", mockProxy.port))
            val fakeOsSelector = object : ProxySelector() {
                override fun select(uri: URI?): List<Proxy> = listOf(loopbackProxy)
                override fun connectFailed(uri: URI?, sa: SocketAddress?, ioe: IOException?) = Unit
            }
            val strictPublicPlugin = ServerId.forPlugin("strict_public")
            val guard = object : PluginOutboundUrlGuard {
                override fun networkPolicyFor(serverId: ServerId?): PluginNetworkPolicy = when (serverId) {
                    strictPublicPlugin -> PluginNetworkPolicy(
                        allowedHosts = listOf("cdn.example.com"),
                        allowPrivateNetwork = false,
                    )
                    else -> PluginNetworkPolicy.UNRESTRICTED
                }
            }
            val client = PluginOkHttpClientFactory.create(
                appVersionName = "2.0.39",
                outboundUrlGuard = guard,
                delegateProxySelectorProvider = { fakeOsSelector },
            )

            // 1. Provisioning-style call (serverId == null -> UNRESTRICTED, allowPrivateNetwork == false)
            //    succeeds through an OS HTTP proxy hosted on 127.0.0.1.
            client.newCall(
                Request.Builder().url("http://provisioning.example.com/devicecertificates").build(),
            ).execute().use { resp ->
                assertEquals(200, resp.code)
                assertEquals("provision-ok", resp.body.string())
            }

            // 2. Public plugin call with allowPrivateNetwork == false succeeds through the OS HTTP proxy.
            client.newCall(
                Request.Builder()
                    .url("http://cdn.example.com/stream.m3u8")
                    .header(INTERNAL_PLUGIN_SERVER_ID_HEADER, strictPublicPlugin.value)
                    .build(),
            ).execute().use { resp ->
                assertEquals(200, resp.code)
                assertEquals("media-ok", resp.body.string())
            }
            val req2 = mockProxy.takeRequest(2, TimeUnit.SECONDS)
            val req3 = mockProxy.takeRequest(2, TimeUnit.SECONDS)
            assertEquals("provisioning.example.com", req2?.getHeader("Host"))
            assertNull(req3?.getHeader(INTERNAL_PLUGIN_SERVER_ID_HEADER))

            // 3. Private literal targets remain strictly blocked even when an OS proxy is active.
            for (privateUrl in listOf("http://127.0.0.1:${mockProxy.port}/secret", "http://192.168.1.10/admin")) {
                try {
                    client.newCall(
                        Request.Builder()
                            .url(privateUrl)
                            .header(INTERNAL_PLUGIN_SERVER_ID_HEADER, strictPublicPlugin.value)
                            .build(),
                    ).execute().close()
                    fail("Expected PluginOutboundBlockedException for private literal $privateUrl")
                } catch (blocked: PluginOutboundBlockedException) {
                    assertEquals(HostAccessDecision.BLOCKED_PRIVATE_NETWORK, blocked.decision)
                }
            }
            assertEquals(2, mockProxy.requestCount)
        } finally {
            mockProxy.shutdown()
        }
    }

    @Test
    fun systemHttpProxyConfiguredByHostnameWorksWhileTargetDnsRebindingRemainsBlocked() {
        val mockProxy = MockWebServer()
        mockProxy.enqueue(MockResponse().setResponseCode(200).setBody("hostname-proxy-ok"))
        mockProxy.start()
        try {
            val hostnameProxy = Proxy(
                Proxy.Type.HTTP,
                InetSocketAddress.createUnresolved("proxy.corp.local", mockProxy.port),
            )
            var useProxy = true
            val fakeOsSelector = object : ProxySelector() {
                override fun select(uri: URI?): List<Proxy> =
                    if (useProxy) listOf(hostnameProxy) else listOf(Proxy.NO_PROXY)

                override fun connectFailed(uri: URI?, sa: SocketAddress?, ioe: IOException?) = Unit
            }
            val fakeDns = Dns { hostname ->
                when (hostname.lowercase()) {
                    "proxy.corp.local", "rebind.allowed.example" ->
                        listOf(InetAddress.getByAddress(hostname, byteArrayOf(127, 0, 0, 1)))
                    else -> Dns.SYSTEM.lookup(hostname)
                }
            }
            val strictPlugin = ServerId.forPlugin("strict_dns_plugin")
            val guard = object : PluginOutboundUrlGuard {
                override fun networkPolicyFor(serverId: ServerId?): PluginNetworkPolicy = when (serverId) {
                    strictPlugin -> PluginNetworkPolicy(
                        allowedHosts = listOf("cdn.example.com", "rebind.allowed.example"),
                        allowPrivateNetwork = false,
                    )
                    else -> PluginNetworkPolicy.UNRESTRICTED
                }
            }
            val client = PluginOkHttpClientFactory.create(
                appVersionName = "2.0.39",
                outboundUrlGuard = guard,
                dns = fakeDns,
                delegateProxySelectorProvider = { fakeOsSelector },
            )

            // OS proxy hostname resolves to 127.0.0.1 and succeeds for a public allowed target.
            client.newCall(
                Request.Builder()
                    .url("http://cdn.example.com/audio/seg1.m4s")
                    .header(INTERNAL_PLUGIN_SERVER_ID_HEADER, strictPlugin.value)
                    .build(),
            ).execute().use { resp ->
                assertEquals(200, resp.code)
                assertEquals("hostname-proxy-ok", resp.body.string())
            }

            // Direct connection to a target host that DNS-rebinds to 127.0.0.1 must STILL be blocked!
            useProxy = false
            val countBeforeRebind = mockProxy.requestCount
            try {
                client.newCall(
                    Request.Builder()
                        .url("http://rebind.allowed.example:${mockProxy.port}/rebind")
                        .header(INTERNAL_PLUGIN_SERVER_ID_HEADER, strictPlugin.value)
                        .build(),
                ).execute().close()
                fail("Expected DNS rebinding to be blocked")
            } catch (ex: IOException) {
                val blocked = ex as? PluginOutboundBlockedException ?: ex.cause as? PluginOutboundBlockedException
                assertEquals(HostAccessDecision.BLOCKED_PRIVATE_NETWORK, blocked?.decision)
            }
            assertEquals(countBeforeRebind, mockProxy.requestCount)
        } finally {
            mockProxy.shutdown()
        }
    }

    @Test
    fun createDrmClientPreservesOutboundGuardsAndEnforcesCallTimeout() {
        val slowServer = MockWebServer()
        slowServer.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeadersDelay(1_500L, TimeUnit.MILLISECONDS)
                .setBody("too-late"),
        )
        slowServer.start()
        try {
            val restrictedPlugin = ServerId.forPlugin("drm_restricted")
            val guard = object : PluginOutboundUrlGuard {
                override fun networkPolicyFor(serverId: ServerId?): PluginNetworkPolicy = when (serverId) {
                    restrictedPlugin -> PluginNetworkPolicy(
                        allowedHosts = listOf("allowed.example.com"),
                        allowPrivateNetwork = false,
                    )
                    else -> PluginNetworkPolicy(
                        allowedHosts = listOf("127.0.0.1"),
                        allowPrivateNetwork = true,
                    )
                }
            }
            val baseClient = PluginOkHttpClientFactory.create(
                appVersionName = "2.0.39",
                outboundUrlGuard = guard,
            )
            val callStartEvents = AtomicInteger(0)
            val drmClient = PluginOkHttpClientFactory.createDrmClient(
                baseClient = baseClient,
                connectTimeoutMs = 1_000L,
                readTimeoutMs = 2_000L,
                writeTimeoutMs = 2_000L,
                callTimeoutMs = 300L,
                retryOnConnectionFailure = false,
                eventListenerFactory = EventListener.Factory { _: Call ->
                    object : EventListener() {
                        override fun callStart(call: Call) {
                            callStartEvents.incrementAndGet()
                        }
                    }
                },
            )

            // 1. Outbound allowlist guard is preserved on the derived DRM client.
            try {
                drmClient.newCall(
                    Request.Builder()
                        .url("https://forbidden.example.com/license")
                        .header(INTERNAL_PLUGIN_SERVER_ID_HEADER, restrictedPlugin.value)
                        .build(),
                ).execute().close()
                fail("Expected PluginOutboundBlockedException on derived DRM client")
            } catch (blocked: PluginOutboundBlockedException) {
                assertEquals(HostAccessDecision.BLOCKED_NOT_IN_ALLOWLIST, blocked.decision)
            }

            // 2. Bounded callTimeout aborts stalled response well before readTimeout (2000ms).
            val startNanos = System.nanoTime()
            try {
                drmClient.newCall(
                    Request.Builder().url(slowServer.url("/provision")).build(),
                ).execute().close()
                fail("Expected IOException when callTimeoutMs expires")
            } catch (_: IOException) {
                val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos)
                assertTrue("Expected callTimeout abort < 1200ms, was ${elapsedMs}ms", elapsedMs < 1_200L)
            }
            assertTrue("EventListenerFactory must be invoked", callStartEvents.get() >= 2)
        } finally {
            slowServer.shutdown()
        }
    }
}
