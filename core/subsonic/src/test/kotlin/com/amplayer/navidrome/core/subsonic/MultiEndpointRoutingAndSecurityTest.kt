package com.amplayer.navidrome.core.subsonic

import com.amplayer.navidrome.core.network.AesGcmJvmCredentialCipher
import com.amplayer.navidrome.core.network.CertificatePinMismatchException
import com.amplayer.navidrome.core.network.ConflictingCertificatePinException
import com.amplayer.navidrome.core.network.CoverArtUrlProvider
import com.amplayer.navidrome.core.network.CoverArtworkCache
import com.amplayer.navidrome.core.network.CoverArtworkKey
import com.amplayer.navidrome.core.network.ServerDraft
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.amplayer.navidrome.core.model.AuthMode
import com.amplayer.navidrome.core.model.EndpointHealthSnapshot
import com.amplayer.navidrome.core.model.EndpointNetworkScope
import com.amplayer.navidrome.core.model.EndpointProbeStatus
import com.amplayer.navidrome.core.model.EndpointRouteMode
import com.amplayer.navidrome.core.model.EndpointTlsMode
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerEndpoint
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.subsonic.network.DefaultCoverArtUrlProvider
import com.amplayer.navidrome.core.subsonic.network.DefaultSubsonicApiClient
import com.amplayer.navidrome.core.subsonic.network.ServerEndpointResolver
import com.amplayer.navidrome.core.subsonic.network.SubsonicHttpExecutor
import com.amplayer.navidrome.core.network.storage.DataStoreServerRepository
import com.amplayer.navidrome.core.network.tls.CertificateFingerprint
import com.amplayer.navidrome.core.network.tls.SharedOkHttpClientFactory
import com.amplayer.navidrome.core.network.tls.TofuCertificateRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class MultiEndpointRoutingAndSecurityTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
        explicitNulls = false
    }

    @Test
    fun `coexists LAN self-signed TOFU pin and WAN public CA certificate on one server`() = runTest {
        val rootCa = HeldCertificate.Builder()
            .certificateAuthority(0)
            .commonName("Test Public Root CA")
            .build()
        val wanCert1 = HeldCertificate.Builder()
            .signedBy(rootCa)
            .commonName("wan.example.test")
            .addLoopbackSans()
            .build()
        val wanCert2 = HeldCertificate.Builder()
            .signedBy(rootCa)
            .commonName("wan-rotated.example.test")
            .addLoopbackSans()
            .build()
        val lanSelfSigned = HeldCertificate.Builder()
            .commonName("nas-lan.local")
            .addLoopbackSans()
            .build()
        val lanRotated = HeldCertificate.Builder()
            .commonName("nas-lan-rogue.local")
            .addLoopbackSans()
            .build()

        val lanFingerprint = CertificateFingerprint.sha256ColonHex(lanSelfSigned.certificate)
        val systemTrustManager = HandshakeCertificates.Builder()
            .addTrustedCertificate(rootCa.certificate)
            .build()
            .trustManager

        val lanServer = MockWebServer()
        val wanServer = MockWebServer()
        lanServer.useHttps(HandshakeCertificates.Builder().heldCertificate(lanSelfSigned).build().sslSocketFactory(), false)
        wanServer.useHttps(HandshakeCertificates.Builder().heldCertificate(wanCert1).build().sslSocketFactory(), false)
        lanServer.start()
        wanServer.start()

        try {
            val registry = TofuCertificateRegistry()
            val client = SharedOkHttpClientFactory.create(
                registry = registry,
                appVersionName = TEST_APP_VERSION_NAME,
                systemTrustManager = systemTrustManager,
                connectTimeoutSeconds = 3L,
                readTimeoutSeconds = 3L,
            )
            val resolver = ServerEndpointResolver()
            val executor = SubsonicHttpExecutor(client, json, registry, resolver)
            val dataStore = PreferenceDataStoreFactory.create(
                scope = backgroundScope,
                produceFile = { tempFolder.newFile("coexist_tls.preferences_pb") },
            )
            val repository = DataStoreServerRepository(
                dataStore = dataStore,
                credentialCipher = AesGcmJvmCredentialCipher(),
                json = json,
                certificateRegistry = registry,
                endpointResolver = resolver,
                httpExecutor = executor,
                sharedOkHttpClient = client,
            )
            val api = DefaultSubsonicApiClient(repository, executor)

            val lanUrl = lanServer.url("/navidrome").toString().trimEnd('/')
            val wanUrl = wanServer.url("/navidrome").toString().trimEnd('/')

            lanServer.enqueue(okExtensionsResponse())
            lanServer.enqueue(okPingResponse())
            lanServer.enqueue(okGenresResponse("LAN-Pinned"))
            wanServer.enqueue(okGenresResponse("WAN-SystemCA-1"))
            wanServer.enqueue(okGenresResponse("WAN-SystemCA-Rotated"))

            val saved = repository.testAndSaveServer(
                ServerDraft(
                    name = "Hybrid TLS NAS",
                    username = "admin",
                    secret = "secret",
                    endpoints = listOf(
                        ServerEndpoint(
                            id = "ep-lan",
                            label = "局域网直连",
                            url = lanUrl,
                            tlsMode = EndpointTlsMode.PINNED_SHA256,
                            pinnedCertSha256 = lanFingerprint,
                            networkScope = EndpointNetworkScope.WIFI_OR_LAN,
                        ),
                        ServerEndpoint(
                            id = "ep-wan",
                            label = "公网反代",
                            url = wanUrl,
                            tlsMode = EndpointTlsMode.SYSTEM_DEFAULT,
                            pinnedCertSha256 = null,
                            networkScope = EndpointNetworkScope.ANY,
                        ),
                    ),
                    routeMode = EndpointRouteMode.AUTO,
                ),
            ).getOrThrow()

            // 1. LAN endpoint succeeds with its TOFU pin
            assertEquals(listOf("LAN-Pinned"), api.getGenres(saved.id).map { it.name })

            // 2. Switch to WAN endpoint -> succeeds via system CA without any pin
            repository.updateServerRouteSelection(saved.id, EndpointRouteMode.LOCK_PINNED, "ep-wan").getOrThrow()
            assertEquals(listOf("WAN-SystemCA-1"), api.getGenres(saved.id).map { it.name })

            // 3. Rotate WAN cert to another cert signed by the same CA -> still succeeds!
            client.connectionPool.evictAll()
            wanServer.useHttps(HandshakeCertificates.Builder().heldCertificate(wanCert2).build().sslSocketFactory(), false)
            assertEquals(listOf("WAN-SystemCA-Rotated"), api.getGenres(saved.id).map { it.name })

            // 4. Switch back to LAN and rotate LAN self-signed cert -> MUST fail with CertificatePinMismatchException!
            repository.updateServerRouteSelection(saved.id, EndpointRouteMode.LOCK_PINNED, "ep-lan").getOrThrow()
            client.connectionPool.evictAll()
            lanServer.useHttps(HandshakeCertificates.Builder().heldCertificate(lanRotated).build().sslSocketFactory(), false)
            lanServer.enqueue(okGenresResponse("ShouldNotReach"))
            val mismatch = runCatching { api.getGenres(saved.id) }.exceptionOrNull()
            assertTrue("Expected CertificatePinMismatchException, got $mismatch", mismatch is CertificatePinMismatchException)
        } finally {
            lanServer.shutdown()
            wanServer.shutdown()
        }
    }

    @Test
    fun `rejects intra-server and cross-server conflicting TLS pins on same host port`() = runTest {
        val registry = TofuCertificateRegistry()
        val client = SharedOkHttpClientFactory.create(registry, TEST_APP_VERSION_NAME)
        val resolver = ServerEndpointResolver()
        val executor = SubsonicHttpExecutor(client, json, registry, resolver)
        val repository = DataStoreServerRepository(
            dataStore = PreferenceDataStoreFactory.create(
                scope = backgroundScope,
                produceFile = { tempFolder.newFile("pin_conflict.preferences_pb") },
            ),
            credentialCipher = AesGcmJvmCredentialCipher(),
            json = json,
            certificateRegistry = registry,
            endpointResolver = resolver,
            httpExecutor = executor,
            sharedOkHttpClient = client,
        )

        val pinA = List(32) { "AA" }.joinToString(":")
        val pinB = List(32) { "BB" }.joinToString(":")

        // Intra-server conflicting pins on same host:port
        val intraConflict = repository.saveServer(
            ServerDraft(
                name = "Intra Conflict",
                username = "u",
                secret = "s",
                endpoints = listOf(
                    ServerEndpoint(
                        id = "ep-1",
                        url = "https://nas.local:4533/a",
                        tlsMode = EndpointTlsMode.PINNED_SHA256,
                        pinnedCertSha256 = pinA,
                    ),
                    ServerEndpoint(
                        id = "ep-2",
                        url = "https://nas.local:4533/b",
                        tlsMode = EndpointTlsMode.PINNED_SHA256,
                        pinnedCertSha256 = pinB,
                    ),
                ),
            ),
        )
        assertTrue(intraConflict.exceptionOrNull() is ConflictingCertificatePinException)

        // Intra-server pinned vs SYSTEM_DEFAULT on same host:port
        val intraMixed = repository.saveServer(
            ServerDraft(
                name = "Intra Mixed",
                username = "u",
                secret = "s",
                endpoints = listOf(
                    ServerEndpoint(
                        id = "ep-1",
                        url = "https://nas.local:4533/a",
                        tlsMode = EndpointTlsMode.PINNED_SHA256,
                        pinnedCertSha256 = pinA,
                    ),
                    ServerEndpoint(
                        id = "ep-2",
                        url = "https://nas.local:4533/b",
                        tlsMode = EndpointTlsMode.SYSTEM_DEFAULT,
                    ),
                ),
            ),
        )
        assertTrue(intraMixed.exceptionOrNull() is ConflictingCertificatePinException)

        // Save Server 1 with pinA cleanly (0 network calls via saveServer)
        val server1 = repository.saveServer(
            ServerDraft(
                name = "Server 1",
                username = "u1",
                secret = "s1",
                endpoints = listOf(
                    ServerEndpoint(
                        id = "ep-1",
                        url = "https://shared-nas.local:4533/a",
                        tlsMode = EndpointTlsMode.PINNED_SHA256,
                        pinnedCertSha256 = pinA,
                    ),
                ),
            ),
        ).getOrThrow()
        assertEquals(server1.id, repository.activeServer.first()?.id)

        // Cross-server conflict: Server 2 on same host:port with pinB MUST be rejected
        val crossConflict = repository.saveServer(
            ServerDraft(
                name = "Server 2",
                username = "u2",
                secret = "s2",
                endpoints = listOf(
                    ServerEndpoint(
                        id = "ep-2",
                        url = "https://shared-nas.local:4533/b",
                        tlsMode = EndpointTlsMode.PINNED_SHA256,
                        pinnedCertSha256 = pinB,
                    ),
                ),
            ),
            activateImmediately = false,
        )
        assertTrue(crossConflict.exceptionOrNull() is ConflictingCertificatePinException)

        // Same pin on same host:port across Server 2 succeeds and respects activateImmediately = false
        val server2 = repository.saveServer(
            ServerDraft(
                name = "Server 2 Compatible",
                username = "u2",
                secret = "s2",
                endpoints = listOf(
                    ServerEndpoint(
                        id = "ep-2",
                        url = "https://shared-nas.local:4533/b",
                        tlsMode = EndpointTlsMode.PINNED_SHA256,
                        pinnedCertSha256 = pinA,
                    ),
                ),
            ),
            activateImmediately = false,
        ).getOrThrow()
        assertFalse(server2.isActive)
        assertEquals(server1.id, repository.activeServer.first()?.id)
    }

    @Test
    fun `AUTO routing filters by network scope with safe fallback, ranks stably by health and latency, and revalidates passively on network change`() {
        var now = 10_000L
        val resolver = ServerEndpointResolver(
            fallbackTtlMs = 60_000L,
            clockMs = { now },
            recoveryCooldownMs = 60_000L,
            recoverySuccessThreshold = 2,
        )
        val server = ServerConfig(
            id = ServerId("auto-srv"),
            name = "Auto NAS",
            primaryUrl = "https://lan.local",
            fallbackUrls = listOf("https://vpn.ts.net", "https://wan.example.com"),
            username = "u",
            endpoints = listOf(
                ServerEndpoint("ep-lan", "局域网", "https://lan.local", networkScope = EndpointNetworkScope.WIFI_OR_LAN),
                ServerEndpoint("ep-vpn", "Tailscale", "https://vpn.ts.net", networkScope = EndpointNetworkScope.VPN),
                ServerEndpoint("ep-wan", "公网反代", "https://wan.example.com", networkScope = EndpointNetworkScope.ANY),
            ),
            routeMode = EndpointRouteMode.AUTO,
        )
        resolver.syncServerConfig(server)

        // Wi-Fi scope includes WIFI_OR_LAN + ANY, excludes VPN
        resolver.onNetworkChanged("Wi-Fi")
        assertEquals(listOf("ep-lan", "ep-wan"), resolver.orderedCandidateEndpoints(server).map { it.endpointId })

        // Cellular scope includes ANY, excludes WIFI_OR_LAN & VPN
        resolver.onNetworkChanged("移动网络")
        assertEquals(listOf("ep-wan"), resolver.orderedCandidateEndpoints(server).map { it.endpointId })

        // VPN scope includes VPN + ANY
        resolver.onNetworkChanged("Tailscale VPN")
        assertEquals(listOf("ep-vpn", "ep-wan"), resolver.orderedCandidateEndpoints(server).map { it.endpointId })

        // Safe fallback when scope filter would otherwise be empty
        val lanOnlyServer = server.copy(
            id = ServerId("lan-only"),
            endpoints = listOf(
                ServerEndpoint("ep-lan", "局域网", "https://lan.local", networkScope = EndpointNetworkScope.WIFI_OR_LAN),
            ),
        )
        resolver.onNetworkChanged("5G 移动网络")
        assertEquals(listOf("ep-lan"), resolver.orderedCandidateEndpoints(lanOnlyServer).map { it.endpointId })

        // Latency stability hysteresis: 20ms vs 15ms preserves user priority ep-lan first
        resolver.onNetworkChanged("Wi-Fi")
        resolver.recordEndpointHealth(server.id, EndpointHealthSnapshot("ep-lan", EndpointProbeStatus.REACHABLE, latencyMs = 20L, checkedAtEpochMs = now))
        resolver.recordEndpointHealth(server.id, EndpointHealthSnapshot("ep-wan", EndpointProbeStatus.REACHABLE, latencyMs = 15L, checkedAtEpochMs = now))
        assertEquals(listOf("ep-lan", "ep-wan"), resolver.orderedCandidateEndpoints(server).map { it.endpointId })

        // Dramatically faster lower-priority route (15ms vs 250ms) wins
        resolver.recordEndpointHealth(server.id, EndpointHealthSnapshot("ep-lan", EndpointProbeStatus.REACHABLE, latencyMs = 250L, checkedAtEpochMs = now))
        assertEquals(listOf("ep-wan", "ep-lan"), resolver.orderedCandidateEndpoints(server).map { it.endpointId })

        // Network change marks prior measurements stale passively without losing history
        resolver.onNetworkChanged("以太网 LAN")
        assertEquals(listOf("ep-lan", "ep-wan"), resolver.orderedCandidateEndpoints(server).map { it.endpointId })
    }

    @Test
    fun `anti-flap recovery enforces cooldown and consecutive success threshold before switching back to primary`() {
        var now = 1_000L
        val resolver = ServerEndpointResolver(
            fallbackTtlMs = 60_000L,
            clockMs = { now },
            recoveryCooldownMs = 60_000L,
            recoverySuccessThreshold = 2,
        )
        val server = ServerConfig(
            id = ServerId("flap-srv"),
            name = "Flap Guard",
            primaryUrl = "https://lan.local",
            fallbackUrls = listOf("https://wan.example.com"),
            username = "u",
            endpoints = listOf(
                ServerEndpoint("ep-lan", "局域网", "https://lan.local"),
                ServerEndpoint("ep-wan", "公网", "https://wan.example.com"),
            ),
            routeMode = EndpointRouteMode.AUTO,
        )
        resolver.syncServerConfig(server)

        // Primary fails -> failover to WAN
        resolver.markEndpointFailure(server, "ep-lan", EndpointProbeStatus.UNREACHABLE, "timeout")
        resolver.markEndpointSuccess(server, "ep-wan", latencyMs = 30L)
        assertEquals("ep-wan", resolver.routeRuntimeStates.value[server.id]?.activeEndpointId)
        assertEquals("ep-wan", resolver.orderedCandidateEndpoints(server).first().endpointId)

        // Inside cooldown (t + 20s): even explicit probe success on LAN must NOT prematurely switch active route
        now += 20_000L
        resolver.recordEndpointHealth(server.id, EndpointHealthSnapshot("ep-lan", EndpointProbeStatus.REACHABLE, latencyMs = 5L, checkedAtEpochMs = now))
        assertEquals("ep-wan", resolver.routeRuntimeStates.value[server.id]?.activeEndpointId)
        assertEquals("ep-wan", resolver.orderedCandidateEndpoints(server).first().endpointId)

        // After cooldown elapses (t + 65s): LAN becomes recovery probe candidate, but 1st success does NOT yet settle activeEndpointId
        now += 45_000L
        assertEquals("ep-lan", resolver.orderedCandidateEndpoints(server).first().endpointId)
        resolver.markEndpointSuccess(server, "ep-lan", latencyMs = 6L)
        assertEquals("ep-wan", resolver.routeRuntimeStates.value[server.id]?.activeEndpointId)

        // Failure during probation re-arms cooldown and immediately returns to WAN
        resolver.markEndpointFailure(server, "ep-lan", EndpointProbeStatus.UNREACHABLE, "flap")
        assertEquals("ep-wan", resolver.orderedCandidateEndpoints(server).first().endpointId)
        assertEquals("ep-wan", resolver.routeRuntimeStates.value[server.id]?.activeEndpointId)

        // After second cooldown elapses, 2 consecutive successes cleanly promote LAN back to active
        now += 61_000L
        assertEquals("ep-lan", resolver.orderedCandidateEndpoints(server).first().endpointId)
        resolver.markEndpointSuccess(server, "ep-lan", latencyMs = 6L)
        assertEquals("ep-wan", resolver.routeRuntimeStates.value[server.id]?.activeEndpointId)
        resolver.markEndpointSuccess(server, "ep-lan", latencyMs = 7L)
        assertEquals("ep-lan", resolver.routeRuntimeStates.value[server.id]?.activeEndpointId)
        assertEquals("ep-lan", resolver.orderedCandidateEndpoints(server).first().endpointId)
    }

    @Test
    fun `PREFER_PINNED fails over cleanly while LOCK_PINNED strictly forbids switching across REST, Scrobble, and CoverArt`() = runTest {
        val ep1Server = MockWebServer()
        val ep2Server = MockWebServer()
        ep1Server.start()
        ep2Server.start()

        try {
            val registry = TofuCertificateRegistry()
            val client = SharedOkHttpClientFactory.create(registry, TEST_APP_VERSION_NAME)
            val resolver = ServerEndpointResolver()
            val executor = SubsonicHttpExecutor(client, json, registry, resolver)
            val repository = DataStoreServerRepository(
                dataStore = PreferenceDataStoreFactory.create(
                    scope = backgroundScope,
                    produceFile = { tempFolder.newFile("lock_mode.preferences_pb") },
                ),
                credentialCipher = AesGcmJvmCredentialCipher(),
                json = json,
                certificateRegistry = registry,
                endpointResolver = resolver,
                httpExecutor = executor,
                sharedOkHttpClient = client,
            )
            val api = DefaultSubsonicApiClient(repository, executor)
            val urlProvider = DefaultCoverArtUrlProvider(repository, resolver, registry, client)

            val saved = repository.saveServer(
                ServerDraft(
                    name = "Dual Mode NAS",
                    username = "admin",
                    secret = "secret",
                    endpoints = listOf(
                        ServerEndpoint("ep-1", "线路 1", ep1Server.url("/m1").toString(), allowInsecureHttp = true),
                        ServerEndpoint("ep-2", "线路 2", ep2Server.url("/m2").toString(), allowInsecureHttp = true),
                    ),
                    routeMode = EndpointRouteMode.PREFER_PINNED,
                    preferredEndpointId = "ep-2",
                ),
            ).getOrThrow()

            // PREFER_PINNED: tries ep-2 first; on 502 fails over to ep-1
            ep2Server.enqueue(MockResponse().setResponseCode(502))
            ep1Server.enqueue(okGenresResponse("Recovered-EP1"))
            assertEquals(listOf("Recovered-EP1"), api.getGenres(saved.id).map { it.name })
            assertEquals(1, ep2Server.requestCount)
            assertEquals(1, ep1Server.requestCount)

            // Switch to LOCK_PINNED on ep-2: ep-1 MUST receive ZERO further requests across REST, Scrobble, and CoverArt
            repository.updateServerRouteSelection(saved.id, EndpointRouteMode.LOCK_PINNED, "ep-2").getOrThrow()
            ep2Server.enqueue(MockResponse().setResponseCode(502))
            ep1Server.enqueue(okGenresResponse("ForbiddenFallback"))
            assertTrue(runCatching { api.getGenres(saved.id) }.isFailure)
            assertEquals(2, ep2Server.requestCount)
            assertEquals("LOCK_PINNED must never touch alternate on REST", 1, ep1Server.requestCount)

            // Scrobble in LOCK_PINNED must NEVER rotate to ep-1 on subsequent calls
            ep2Server.enqueue(MockResponse().setResponseCode(503))
            ep2Server.enqueue(MockResponse().setResponseCode(503))
            assertTrue(runCatching { api.scrobble(saved.id, listOf("s1"), listOf(1000L), true) }.isFailure)
            assertTrue(runCatching { api.scrobble(saved.id, listOf("s1"), listOf(1000L), true) }.isFailure)
            assertEquals(4, ep2Server.requestCount)
            assertEquals("LOCK_PINNED must never rotate Scrobble to alternate", 1, ep1Server.requestCount)

            // CoverArtUrlProvider & CoverArtworkCache in LOCK_PINNED must ONLY return ep-2 and never failover
            val coverCandidates = urlProvider.buildCoverArtCandidates(saved.id, "cov-1", 400)
            assertEquals(listOf("ep-2"), coverCandidates.map { it.endpointId })
            assertEquals(EndpointRouteMode.LOCK_PINNED, coverCandidates.single().routeMode)
            ep2Server.enqueue(MockResponse().setResponseCode(502))
            val coverCache = CoverArtworkCache.inMemory()
            assertNull(coverCache.load(CoverArtworkKey(saved.id, "cov-1", 400), client, urlProvider))
            assertEquals(5, ep2Server.requestCount)
            assertEquals("LOCK_PINNED must never failover CoverArt to alternate", 1, ep1Server.requestCount)
        } finally {
            ep1Server.shutdown()
            ep2Server.shutdown()
        }
    }

    @Test
    fun `per-endpoint probing classifies all failure modes accurately without failover, enforces probe concurrency limit, and preserves playback endpoint`() = runTest {
        val okServer = MockWebServer()
        val authServer = MockWebServer()
        val rateServer = MockWebServer()
        val badCertServer = MockWebServer()
        val slowOkServer1 = MockWebServer()
        val slowOkServer2 = MockWebServer()
        val slowOkServer3 = MockWebServer()

        val untrustedCert = HeldCertificate.Builder()
            .commonName("bad-self-signed.local")
            .addLoopbackSans()
            .build()
        val expectedBadFingerprint = CertificateFingerprint.sha256ColonHex(untrustedCert.certificate)
        badCertServer.useHttps(HandshakeCertificates.Builder().heldCertificate(untrustedCert).build().sslSocketFactory(), false)

        val closedPort = ServerSocket(0).use { it.localPort }

        val inFlightProbes = AtomicInteger(0)
        val maxConcurrentProbes = AtomicInteger(0)
        val slowDispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val active = inFlightProbes.incrementAndGet()
                maxConcurrentProbes.accumulateAndGet(active, ::maxOf)
                try {
                    Thread.sleep(120L)
                    return okPingResponse()
                } finally {
                    inFlightProbes.decrementAndGet()
                }
            }
        }
        slowOkServer1.dispatcher = slowDispatcher
        slowOkServer2.dispatcher = slowDispatcher
        slowOkServer3.dispatcher = slowDispatcher

        okServer.start()
        authServer.start()
        rateServer.start()
        badCertServer.start()
        slowOkServer1.start()
        slowOkServer2.start()
        slowOkServer3.start()

        try {
            val registry = TofuCertificateRegistry()
            val evictionCount = AtomicInteger(0)
            val client = SharedOkHttpClientFactory.create(
                registry = registry,
                appVersionName = TEST_APP_VERSION_NAME,
                connectTimeoutSeconds = 2L,
                readTimeoutSeconds = 3L,
            )
            val resolver = ServerEndpointResolver()
            val executor = SubsonicHttpExecutor(client, json, registry, resolver)
            val repository = DataStoreServerRepository(
                dataStore = PreferenceDataStoreFactory.create(
                    scope = backgroundScope,
                    produceFile = { tempFolder.newFile("probe_classify.preferences_pb") },
                ),
                credentialCipher = AesGcmJvmCredentialCipher(),
                json = json,
                certificateRegistry = registry,
                endpointResolver = resolver,
                httpExecutor = executor,
                sharedOkHttpClient = client,
            )

            okServer.enqueue(okPingResponse())
            authServer.enqueue(MockResponse().setBody("""{"subsonic-response":{"status":"failed","error":{"code":40,"message":"Wrong username or password"}}}"""))
            rateServer.enqueue(MockResponse().setResponseCode(429).setHeader("Retry-After", "5"))

            val saved = repository.saveServer(
                ServerDraft(
                    name = "Probe Matrix NAS",
                    username = "admin",
                    secret = "secret",
                    endpoints = listOf(
                        ServerEndpoint("ep-ok", "正常线路", okServer.url("/ok").toString(), allowInsecureHttp = true),
                        ServerEndpoint("ep-auth", "认证失败", authServer.url("/auth").toString(), allowInsecureHttp = true),
                        ServerEndpoint("ep-cert", "坏证书", badCertServer.url("/cert").toString(), allowInsecureHttp = false),
                        ServerEndpoint("ep-rate", "限流", rateServer.url("/rate").toString(), allowInsecureHttp = true),
                        ServerEndpoint("ep-down", "不可达", "http://127.0.0.1:$closedPort/down", allowInsecureHttp = true),
                    ),
                ),
            ).getOrThrow()

            // Simulate active playback on ep-ok and watch for any illegal shared pool eviction during probing
            resolver.recordPlaybackEndpoint(saved.id, "ep-ok")
            registry.attachConnectionEvictor(
                evictor = { evictionCount.incrementAndGet() },
                syncEvictor = { evictionCount.incrementAndGet() },
            )

            val snapshots = repository.probeServerEndpoints(saved.id)
            assertEquals(5, snapshots.size)

            assertEquals(EndpointProbeStatus.REACHABLE, snapshots["ep-ok"]?.status)
            assertNotNull(snapshots["ep-ok"]?.latencyMs)

            assertEquals(EndpointProbeStatus.AUTH_FAILED, snapshots["ep-auth"]?.status)

            // Single bad cert MUST report CERT_UNTRUSTED with metadata and NEVER falsely turn green!
            val certSnap = requireNotNull(snapshots["ep-cert"])
            assertEquals(EndpointProbeStatus.CERT_UNTRUSTED, certSnap.status)
            assertEquals(expectedBadFingerprint, certSnap.untrustedCertFingerprint)
            assertTrue(certSnap.untrustedCertSubject.orEmpty().contains("bad-self-signed.local"))
            assertTrue(certSnap.untrustedCertIssuer.orEmpty().contains("bad-self-signed.local"))

            assertEquals(EndpointProbeStatus.RATE_LIMITED, snapshots["ep-rate"]?.status)
            assertEquals(EndpointProbeStatus.UNREACHABLE, snapshots["ep-down"]?.status)

            // Probing MUST NOT evict shared connection pool or alter playbackEndpointId
            assertEquals(0, evictionCount.get())
            assertEquals("ep-ok", repository.routeRuntimeStates.value[saved.id]?.playbackEndpointId)

            // Single-endpoint pin update after user trusts ep-cert -> re-probe ep-cert turns REACHABLE
            badCertServer.enqueue(okPingResponse())
            val pinnedConfig = repository.updateEndpointPin(saved.id, "ep-cert", expectedBadFingerprint).getOrThrow()
            assertEquals(
                EndpointTlsMode.PINNED_SHA256,
                pinnedConfig.endpoints.first { it.id == "ep-cert" }.tlsMode,
            )
            val reProbed = repository.probeServerEndpoints(saved.id, targetEndpointId = "ep-cert")
            assertEquals(1, reProbed.size)
            assertEquals(EndpointProbeStatus.REACHABLE, reProbed["ep-cert"]?.status)

            // Verify draft probe concurrency cap <= 2 across 3 slow endpoints
            val draftSnapshots = repository.probeDraftEndpoints(
                ServerDraft(
                    name = "Concurrency Check",
                    username = "admin",
                    secret = "secret",
                    endpoints = listOf(
                        ServerEndpoint("s1", "S1", slowOkServer1.url("/1").toString(), allowInsecureHttp = true),
                        ServerEndpoint("s2", "S2", slowOkServer2.url("/2").toString(), allowInsecureHttp = true),
                        ServerEndpoint("s3", "S3", slowOkServer3.url("/3").toString(), allowInsecureHttp = true),
                    ),
                ),
            )
            assertEquals(3, draftSnapshots.size)
            assertTrue(draftSnapshots.values.all { it.status == EndpointProbeStatus.REACHABLE })
            assertTrue(
                "Endpoint probe concurrency must stay <= 2, observed ${maxConcurrentProbes.get()}",
                maxConcurrentProbes.get() <= 2,
            )
        } finally {
            okServer.shutdown()
            authServer.shutdown()
            rateServer.shutdown()
            badCertServer.shutdown()
            slowOkServer1.shutdown()
            slowOkServer2.shutdown()
            slowOkServer3.shutdown()
        }
    }

    @Test
    fun `persists multi-endpoint metadata across restart, migrates legacy DataStore records, and preserves fixed playlist write route`() = runTest {
        val ep1 = MockWebServer()
        val ep2 = MockWebServer()
        ep1.start()
        ep2.start()

        try {
            val prefsFile = tempFolder.newFile("persist_multi_ep.preferences_pb")
            val cipher = AesGcmJvmCredentialCipher()
            val dataStore = PreferenceDataStoreFactory.create(
                scope = backgroundScope,
                produceFile = { prefsFile },
            )
            val registry = TofuCertificateRegistry()
            val client = SharedOkHttpClientFactory.create(registry, TEST_APP_VERSION_NAME)
            val resolver = ServerEndpointResolver()
            val executor = SubsonicHttpExecutor(client, json, registry, resolver)
            val repository = DataStoreServerRepository(
                dataStore = dataStore,
                credentialCipher = cipher,
                json = json,
                certificateRegistry = registry,
                endpointResolver = resolver,
                httpExecutor = executor,
                sharedOkHttpClient = client,
            )
            val api = DefaultSubsonicApiClient(repository, executor)

            val saved = repository.saveServer(
                ServerDraft(
                    name = "Persisted Multi",
                    username = "listener",
                    secret = "secret",
                    endpoints = listOf(
                        ServerEndpoint("ep-lan", "局域网", ep1.url("/lan").toString(), allowInsecureHttp = true, networkScope = EndpointNetworkScope.WIFI_OR_LAN),
                        ServerEndpoint("ep-wan", "公网", ep2.url("/wan").toString(), allowInsecureHttp = true, networkScope = EndpointNetworkScope.ANY),
                    ),
                    routeMode = EndpointRouteMode.PREFER_PINNED,
                    preferredEndpointId = "ep-wan",
                ),
            ).getOrThrow()

            val reloaded = repository.servers.first().single()
            assertEquals(EndpointRouteMode.PREFER_PINNED, reloaded.routeMode)
            assertEquals("ep-wan", reloaded.preferredEndpointId)
            assertEquals(2, reloaded.endpoints.size)
            assertEquals("局域网", reloaded.endpoints[0].label)
            assertEquals(EndpointNetworkScope.WIFI_OR_LAN, reloaded.endpoints[0].networkScope)
            assertEquals(reloaded.endpoints[0].url, reloaded.primaryUrl)
            assertEquals(listOf(reloaded.endpoints[1].url), reloaded.fallbackUrls)

            // Non-idempotent playlist write stays pinned to preferred endpoint ep-wan and does NOT failover mid-write
            ep2.enqueue(MockResponse().setBody("""{"subsonic-response":{"status":"ok","version":"1.16.1","playlist":{"id":"pl-1","name":"Mix","owner":"listener","public":false,"entry":[]}}}"""))
            ep2.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
            ep1.enqueue(okPingResponse())
            val writeError = runCatching {
                api.updatePlaylist(saved.id, "pl-1", songIdsToAdd = listOf("song-1"))
            }.exceptionOrNull()
            assertTrue(writeError is IOException)
            assertEquals(2, ep2.requestCount)
            assertEquals("Non-idempotent playlist write must not failover to ep-lan", 0, ep1.requestCount)

            // Legacy JSON without endpoints field decodes seamlessly and resolves stable endpoints
            dataStore.edit { prefs ->
                prefs[stringPreferencesKey("servers_v1")] = """
                    {"servers":[
                        {"id":"legacy-1","name":"Old NAS","username":"alice",
                         "primaryUrl":"http://192.168.1.9:4533/nav","fallbackUrl":"https://wan.example.com/nav",
                         "allowInsecureHttp":true,"isActive":true}
                    ]}
                """.trimIndent()
            }
            val migrated = repository.servers.first().single()
            assertEquals(EndpointRouteMode.AUTO, migrated.routeMode)
            assertEquals(2, migrated.resolvedEndpoints().size)
            assertEquals(ServerConfig.PRIMARY_ENDPOINT_ID, migrated.resolvedEndpoints()[0].id)
            assertEquals("ep-fallback-1", migrated.resolvedEndpoints()[1].id)
        } finally {
            ep1.shutdown()
            ep2.shutdown()
        }
    }

    private fun HeldCertificate.Builder.addLoopbackSans(): HeldCertificate.Builder {
        val sans = listOf(
            "localhost",
            "127.0.0.1",
            InetAddress.getByName("127.0.0.1").canonicalHostName,
            InetAddress.getByName("localhost").canonicalHostName,
        ).distinct()
        sans.forEach { addSubjectAlternativeName(it) }
        return this
    }

    private fun okExtensionsResponse() = MockResponse().setBody(
        """{"subsonic-response":{"status":"ok","version":"1.16.1","openSubsonic":true,"openSubsonicExtensions":[{"name":"formPost","versions":[1]}]}}""",
    )

    private fun okPingResponse() = MockResponse().setBody(
        """{"subsonic-response":{"status":"ok","version":"1.16.1","type":"navidrome","serverVersion":"0.55.0","openSubsonic":true}}""",
    )

    private fun okGenresResponse(name: String) = MockResponse().setBody(
        """{"subsonic-response":{"status":"ok","version":"1.16.1","genres":{"genre":[{"value":"$name","songCount":1,"albumCount":1}]}}}""",
    )
}
