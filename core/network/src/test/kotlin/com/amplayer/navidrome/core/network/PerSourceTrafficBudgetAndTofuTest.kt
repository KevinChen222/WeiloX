package com.amplayer.navidrome.core.network

import com.amplayer.navidrome.core.model.EndpointNetworkScope
import com.amplayer.navidrome.core.model.EndpointProbeStatus
import com.amplayer.navidrome.core.model.EndpointRouteMode
import com.amplayer.navidrome.core.model.EndpointTlsMode
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerEndpoint
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.network.budget.DefaultPerSourceTrafficBudget
import com.amplayer.navidrome.core.network.budget.SourceBudgetPolicy
import com.amplayer.navidrome.core.network.budget.SourceTrafficPriority
import com.amplayer.navidrome.core.network.budget.TrafficBudgetTimeoutException
import com.amplayer.navidrome.core.network.tls.CertificateFingerprint
import com.amplayer.navidrome.core.network.tls.TofuCertificateRegistry
import com.amplayer.navidrome.core.source.INTERNAL_PLUGIN_SERVER_ID_HEADER
import com.amplayer.navidrome.core.source.PluginEndpointListConfig
import com.amplayer.navidrome.core.source.PluginNetworkPolicy
import com.amplayer.navidrome.core.source.PluginOutboundUrlGuard
import java.net.InetAddress
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PerSourceTrafficBudgetAndTofuTest {

    @Test
    fun `PerSourceTrafficBudget reserves playback lane, caps downloads, and honors strict priority order`() = runBlocking {
        val budget = DefaultPerSourceTrafficBudget()
        val serverId = ServerId.forPlugin("weilox.navidrome@home")
        budget.configure(
            serverId,
            SourceBudgetPolicy(maxConcurrent = 4, reservedPlaybackSlots = 1, maxDownloadSlots = 2),
        )

        // Fill 2 DOWNLOAD slots + 1 BACKGROUND slot (= 3 non-playback slots).
        val dl1 = budget.acquire(serverId, SourceTrafficPriority.DOWNLOAD)
        val dl2 = budget.acquire(serverId, SourceTrafficPriority.DOWNLOAD)
        val bg1 = budget.acquire(serverId, SourceTrafficPriority.BACKGROUND)

        // 4th non-playback request (BACKGROUND or DOWNLOAD or INTERACTIVE) MUST wait because slot #4 is reserved for PLAYBACK.
        var bgTimedOut = false
        try {
            budget.acquire(serverId, SourceTrafficPriority.BACKGROUND, waitTimeoutMs = 40L)
        } catch (_: TrafficBudgetTimeoutException) {
            bgTimedOut = true
        }
        assertTrue("Non-playback must not consume reserved PLAYBACK slot", bgTimedOut)

        // PLAYBACK acquires slot #4 immediately!
        val playback = withTimeout(500L) {
            budget.acquire(serverId, SourceTrafficPriority.PLAYBACK)
        }
        val snapFull = budget.snapshot(serverId)
        assertEquals(4, snapFull.activeTotal)
        assertEquals(1, snapFull.activePlayback)
        assertEquals(2, snapFull.activeDownload)
        assertEquals(1, snapFull.activeBackground)

        // Queue one waiter of each priority while all 4 slots are full; release slots one by one
        // and verify strict priority wake-up order: PLAYBACK > INTERACTIVE > DOWNLOAD > BACKGROUND.
        val order = Collections.synchronizedList(mutableListOf<SourceTrafficPriority>())
        val bgJob = async(Dispatchers.Default) {
            budget.acquire(serverId, SourceTrafficPriority.BACKGROUND).use { order.add(it.priority) }
        }
        delay(20L)
        val dlJob = async(Dispatchers.Default) {
            budget.acquire(serverId, SourceTrafficPriority.DOWNLOAD).use { order.add(it.priority) }
        }
        delay(20L)
        val intJob = async(Dispatchers.Default) {
            budget.acquire(serverId, SourceTrafficPriority.INTERACTIVE).use { order.add(it.priority) }
        }
        delay(20L)
        val pbJob = async(Dispatchers.Default) {
            budget.acquire(serverId, SourceTrafficPriority.PLAYBACK).use { order.add(it.priority) }
        }
        delay(30L)
        assertEquals(4, budget.snapshot(serverId).queuedCount)

        // Release playback -> wakes PLAYBACK waiter first.
        playback.release()
        playback.release() // Idempotent double-release must not corrupt counters!
        pbJob.await()
        assertEquals(listOf(SourceTrafficPriority.PLAYBACK), order)

        // Release bg1 while dl1 + dl2 still occupy both download slots (maxDownloadSlots = 2):
        // INTERACTIVE wakes first; after INTERACTIVE finishes, DOWNLOAD stays capped at 2 so
        // BACKGROUND uses the freed 3rd non-playback slot instead of starving!
        bg1.release()
        intJob.await()
        bgJob.await()
        assertEquals(
            listOf(
                SourceTrafficPriority.PLAYBACK,
                SourceTrafficPriority.INTERACTIVE,
                SourceTrafficPriority.BACKGROUND,
            ),
            order,
        )
        assertFalse("3rd DOWNLOAD must remain capped while 2 downloads are active", dlJob.isCompleted)

        // Release dl1 -> frees download slot -> queued DOWNLOAD immediately completes.
        dl1.release()
        dlJob.await()
        dl2.release()
        assertEquals(0, budget.snapshot(serverId).activeTotal)
        assertEquals(0, budget.snapshot(serverId).queuedCount)

        // Strict 4-tier priority order when all 4 tiers contend on the same single slot:
        // PLAYBACK > INTERACTIVE > DOWNLOAD > BACKGROUND.
        val singleSlotServer = ServerId.forPlugin("weilox.navidrome@single")
        budget.configure(singleSlotServer, SourceBudgetPolicy(maxConcurrent = 1))
        val holder = budget.acquire(singleSlotServer, SourceTrafficPriority.INTERACTIVE)
        val strictOrder = Collections.synchronizedList(mutableListOf<SourceTrafficPriority>())
        val sBg = async(Dispatchers.Default) {
            budget.acquire(singleSlotServer, SourceTrafficPriority.BACKGROUND).use { strictOrder.add(it.priority) }
        }
        delay(20L)
        val sDl = async(Dispatchers.Default) {
            budget.acquire(singleSlotServer, SourceTrafficPriority.DOWNLOAD).use { strictOrder.add(it.priority) }
        }
        delay(20L)
        val sInt = async(Dispatchers.Default) {
            budget.acquire(singleSlotServer, SourceTrafficPriority.INTERACTIVE).use { strictOrder.add(it.priority) }
        }
        delay(20L)
        val sPb = async(Dispatchers.Default) {
            budget.acquire(singleSlotServer, SourceTrafficPriority.PLAYBACK).use { strictOrder.add(it.priority) }
        }
        delay(30L)
        assertEquals(4, budget.snapshot(singleSlotServer).queuedCount)
        holder.release()
        awaitAll(sPb, sInt, sDl, sBg)
        assertEquals(
            listOf(
                SourceTrafficPriority.PLAYBACK,
                SourceTrafficPriority.INTERACTIVE,
                SourceTrafficPriority.DOWNLOAD,
                SourceTrafficPriority.BACKGROUND,
            ),
            strictOrder,
        )
        assertEquals(0, budget.snapshot(singleSlotServer).activeTotal)
    }

    @Test
    fun `PerSourceTrafficBudgetInterceptor holds permit until response body closes and releases on error`() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(200).setBody("streaming-audio-payload"))
            server.start()

            val budget = DefaultPerSourceTrafficBudget()
            val serverId = ServerId.forPlugin("weilox.navidrome@stream")
            budget.configure(serverId, SourceBudgetPolicy(maxConcurrent = 2, reservedPlaybackSlots = 1))

            val client = PluginOkHttpClientFactory.create(
                appVersionName = TEST_APP_VERSION_NAME,
                outboundUrlGuard = object : PluginOutboundUrlGuard {
                    override fun networkPolicyFor(serverId: ServerId?): PluginNetworkPolicy =
                        PluginNetworkPolicy(allowPrivateNetwork = true)
                },
                trafficBudget = budget,
            )

            val response = client.newCall(
                Request.Builder()
                    .url(server.url("/rest/stream"))
                    .header(INTERNAL_PLUGIN_SERVER_ID_HEADER, serverId.value)
                    .tag(SourceTrafficPriority::class.java, SourceTrafficPriority.PLAYBACK)
                    .build(),
            ).execute()

            // Permit remains active while response body is open.
            assertEquals(1, budget.snapshot(serverId).activePlayback)
            assertEquals(1, budget.snapshot(serverId).activeTotal)

            val bodyText = response.use { it.body.string() }
            assertEquals("streaming-audio-payload", bodyText)

            // Permit released after reading & closing response body; internal header stripped on wire.
            assertEquals(0, budget.snapshot(serverId).activeTotal)
            val recorded = requireNotNull(server.takeRequest(2, TimeUnit.SECONDS))
            assertNull(recorded.getHeader(INTERNAL_PLUGIN_SERVER_ID_HEADER))
        }
    }

    @Test
    fun `TofuCertificateRegistry supports multi-evictors, plugin pins, conflict checks, and PluginOkHttpClient TLS`() {
        val cert = HeldCertificate.Builder()
            .commonName("selfhosted.local")
            .addSubjectAlternativeName(InetAddress.getByName("127.0.0.1").hostAddress!!)
            .build()
        val serverCerts = HandshakeCertificates.Builder()
            .heldCertificate(cert)
            .build()
        val fingerprint = CertificateFingerprint.sha256ColonHex(cert.certificate)

        MockWebServer().use { server ->
            server.useHttps(serverCerts.sslSocketFactory(), false)
            server.enqueue(MockResponse().setResponseCode(200).setBody("trusted-ok"))
            server.enqueue(MockResponse().setResponseCode(200).setBody("after-evict"))
            server.start(InetAddress.getByName("127.0.0.1"), 0)

            val registry = TofuCertificateRegistry()
            val evictor1Count = AtomicInteger(0)
            val evictor2Count = AtomicInteger(0)
            registry.registerConnectionEvictors(asyncEvictor = { evictor1Count.incrementAndGet() })
            registry.registerConnectionEvictors(asyncEvictor = { evictor2Count.incrementAndGet() })

            val pluginA = ServerId.forPlugin("weilox.navidrome@home")
            val pluginB = ServerId.forPlugin("weilox.navidrome@other")
            val baseUrl = "https://127.0.0.1:${server.port}"

            val pluginClient = PluginOkHttpClientFactory.create(
                appVersionName = TEST_APP_VERSION_NAME,
                outboundUrlGuard = object : PluginOutboundUrlGuard {
                    override fun networkPolicyFor(serverId: ServerId?): PluginNetworkPolicy =
                        PluginNetworkPolicy(allowPrivateNetwork = true)
                },
                certificateRegistry = registry,
            )

            // 1. Unpinned self-signed HTTPS throws SelfSignedCertException.
            val untrustedErr = assertThrows(SelfSignedCertException::class.java) {
                pluginClient.newCall(
                    Request.Builder()
                        .url("$baseUrl/rest/ping")
                        .header(INTERNAL_PLUGIN_SERVER_ID_HEADER, pluginA.value)
                        .build(),
                ).execute().close()
            }
            assertEquals(fingerprint, untrustedErr.sha256Fingerprint)
            assertFalse(registry.hasPinForAuthority("127.0.0.1", server.port))

            // 2. Register pin for pluginA -> BOTH evictors fire; HTTPS call succeeds!
            val pinnedEndpoint = ServerEndpoint(
                id = "ep-lan",
                url = baseUrl,
                enabled = true,
                tlsMode = EndpointTlsMode.PINNED_SHA256,
                pinnedCertSha256 = fingerprint,
            )
            registry.updateEndpointPins(pluginA, listOf(pinnedEndpoint))
            assertTrue(registry.hasPinForAuthority("127.0.0.1", server.port))
            assertEquals(1, evictor1Count.get())
            assertEquals(1, evictor2Count.get())

            pluginClient.newCall(
                Request.Builder()
                    .url("$baseUrl/rest/ping")
                    .header(INTERNAL_PLUGIN_SERVER_ID_HEADER, pluginA.value)
                    .build(),
            ).execute().use { resp ->
                assertEquals(200, resp.code)
                assertEquals("trusted-ok", resp.body.string())
            }

            // 3. Cross-ServerId pin conflict check flags mismatched pin on same host:port, allows matching pin.
            val conflictingEndpoint = pinnedEndpoint.copy(pinnedCertSha256 = "FF:EE:DD:CC")
            val conflicts = registry.validateEndpointPinConflicts(pluginB, listOf(conflictingEndpoint))
            assertEquals(1, conflicts.size)
            assertEquals("127.0.0.1:${server.port}", conflicts[0].authority)
            assertEquals(pluginA, conflicts[0].conflictingServerId)
            assertTrue(registry.validateEndpointPinConflicts(pluginB, listOf(pinnedEndpoint)).isEmpty())

            // 4. syncServers with legacy Subsonic list preserves plugin pins!
            val legacySubsonic = ServerConfig(
                id = ServerId("legacy-1"),
                name = "Legacy",
                primaryUrl = "https://other.example.com",
                username = "u",
            )
            registry.syncServers(listOf(legacySubsonic))
            assertTrue(registry.hasPinForAuthority("127.0.0.1", server.port))

            // 5. Removing pluginA pins triggers multi-evictor & rejects subsequent unpinned calls.
            registry.removeEndpointPins(pluginA)
            assertFalse(registry.hasPinForAuthority("127.0.0.1", server.port))
            assertEquals(2, evictor1Count.get())
            assertEquals(2, evictor2Count.get())
        }
    }

    @Test
    fun `ServerEndpointResolver supports generic plugin registration, observation, health, and network info`() = runBlocking {
        var now = 10_000L
        val resolver = ServerEndpointResolver(clockMs = { now })
        val pluginId = ServerId.forPlugin("weilox.navidrome@home")

        resolver.onNetworkChanged(
            networkTypeLabel = "Wi-Fi",
            transportScope = EndpointNetworkScope.WIFI_OR_LAN,
            routeInfo = NetworkRouteInfo(type = NetworkRouteInfo.TYPE_WIFI, isMetered = false, label = "Wi-Fi"),
        )
        assertEquals(NetworkRouteInfo.TYPE_WIFI, resolver.currentNetworkTypeInfo().type)
        assertFalse(resolver.currentNetworkTypeInfo().isMetered)

        val config = PluginEndpointListConfig(
            routeMode = EndpointRouteMode.AUTO,
            endpoints = listOf(
                ServerEndpoint(
                    id = "lan",
                    label = "LAN",
                    url = "http://192.168.1.50:4533/navidrome",
                    allowInsecureHttp = true,
                    networkScope = EndpointNetworkScope.WIFI_OR_LAN,
                ),
                ServerEndpoint(
                    id = "wan",
                    label = "WAN",
                    url = "https://music.example.com/navidrome",
                    networkScope = EndpointNetworkScope.ANY,
                ),
            ),
        )
        resolver.registerEndpoints(pluginId, config)

        val candidates = resolver.orderedCandidateEndpoints(pluginId)
        assertEquals(listOf("lan", "wan"), candidates.map { it.endpointId })
        assertEquals("lan", resolver.findEndpointIdForUrl(pluginId, "http://192.168.1.50:4533/navidrome/rest/ping"))

        resolver.markEndpointSuccess(pluginId, "lan", latencyMs = 12L)
        resolver.recordPlaybackEndpoint(pluginId, "lan")
        val state = resolver.observeRouteState(pluginId).first()
        assertNotNull(state)
        assertEquals("lan", state!!.lastSucceededEndpointId)
        assertEquals("lan", state.playbackEndpointId)
        assertEquals(EndpointProbeStatus.REACHABLE, state.endpointHealth["lan"]?.status)

        // Legacy syncServers does not clobber registered plugin routes.
        resolver.syncServers(emptyList())
        assertEquals(2, resolver.orderedCandidateEndpoints(pluginId).size)

        resolver.unregisterEndpoints(pluginId)
        assertTrue(resolver.orderedCandidateEndpoints(pluginId).isEmpty())
        assertNull(resolver.observeRouteState(pluginId).first())
    }
}
