package com.amplayer.navidrome.core.subsonic

import com.amplayer.navidrome.core.network.AesGcmJvmCredentialCipher
import com.amplayer.navidrome.core.network.CertificatePinMismatchException
import com.amplayer.navidrome.core.network.SelfSignedCertException
import com.amplayer.navidrome.core.network.ServerDraft
import com.amplayer.navidrome.core.network.SharedOkHttpClient
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.subsonic.network.DefaultSubsonicApiClient
import com.amplayer.navidrome.core.subsonic.network.ServerEndpointResolver
import com.amplayer.navidrome.core.subsonic.network.SubsonicHttpExecutor
import com.amplayer.navidrome.core.subsonic.network.SubsonicHttpStatusException
import com.amplayer.navidrome.core.network.storage.DataStoreServerRepository
import com.amplayer.navidrome.core.network.tls.CertificateFingerprint
import com.amplayer.navidrome.core.network.tls.SharedOkHttpClientFactory
import com.amplayer.navidrome.core.network.tls.TofuCertificateRegistry
import com.amplayer.navidrome.core.network.tls.TofuExceptionUnwrappingInterceptor
import com.amplayer.navidrome.core.network.tls.TofuPinMismatchCertificateException
import com.amplayer.navidrome.core.network.tls.TofuUntrustedCertificateException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import okhttp3.Dns
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.net.ConnectException
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLHandshakeException

class SubsonicFailoverAndTofuTlsTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
        explicitNulls = false
    }

    @Test
    fun `automatically fails over from unreachable primaryUrl to fallbackUrl with TTL cache`() = runTest {
        val fallbackServer = MockWebServer()
        fallbackServer.start()
        // Reserve and immediately close a local port so primaryUrl refuses connections deterministically
        val unusedPort = ServerSocket(0).use { it.localPort }

        try {
            var fakeNowMs = 1_000L
            val registry = TofuCertificateRegistry()
            val okHttpClient = SharedOkHttpClientFactory.create(
                registry = registry,
                appVersionName = TEST_APP_VERSION_NAME,
                connectTimeoutSeconds = 2L,
                readTimeoutSeconds = 5L,
            )
            val resolver = ServerEndpointResolver(
                fallbackTtlMs = 30_000L,
                clockMs = { fakeNowMs },
            )
            val executor = SubsonicHttpExecutor(okHttpClient, json, registry, resolver)
            val dataStore = PreferenceDataStoreFactory.create(
                scope = backgroundScope,
                produceFile = { tempFolder.newFile("failover.preferences_pb") },
            )
            val repository = DataStoreServerRepository(
                dataStore = dataStore,
                credentialCipher = AesGcmJvmCredentialCipher(),
                json = json,
                certificateRegistry = registry,
                endpointResolver = resolver,
                httpExecutor = executor,
            )
            val apiClient = DefaultSubsonicApiClient(repository, executor)

            val primaryUrl = "http://127.0.0.1:$unusedPort/navidrome"
            val fallbackUrl = fallbackServer.url("/navidrome").toString().trimEnd('/')

            // Responses for: getOpenSubsonicExtensions, ping, getGenres #1, getGenres #2
            fallbackServer.enqueue(okExtensionsResponse())
            fallbackServer.enqueue(okPingResponse())
            fallbackServer.enqueue(okGenresResponse("Electronic"))
            fallbackServer.enqueue(okGenresResponse("Jazz"))

            val saved = repository.testAndSaveServer(
                ServerDraft(
                    name = "Dual Path NAS",
                    primaryUrl = primaryUrl,
                    fallbackUrl = fallbackUrl,
                    username = "admin",
                    secret = "secret123",
                    allowInsecureHttp = true,
                ),
            ).getOrThrow()

            // First call: primary fails -> fails over to fallback and caches fallback state
            val genres1 = apiClient.getGenres(saved.id)
            assertEquals(listOf("Electronic"), genres1.map { it.name })
            assertEquals(fallbackUrl, resolver.resolvePreferredBaseUrl(saved))

            // Second call within TTL: goes directly to fallback without waiting on primary
            fakeNowMs += 10_000L
            assertEquals(fallbackUrl, resolver.resolvePreferredBaseUrl(saved))
            val genres2 = apiClient.getGenres(saved.id)
            assertEquals(listOf("Jazz"), genres2.map { it.name })

            // After TTL expires, preferred URL reverts to primaryUrl to re-probe LAN reachability
            fakeNowMs += 31_000L
            assertEquals(primaryUrl, resolver.resolvePreferredBaseUrl(saved))
        } finally {
            fallbackServer.shutdown()
        }
    }

    @Test
    fun `tries every alternate in order then prefers the successful one until expiry`() = runTest {
        MockWebServer().use { server ->
            var now = 0L
            val registry = TofuCertificateRegistry()
            val client = SharedOkHttpClientFactory.create(registry, TEST_APP_VERSION_NAME)
            val resolver = ServerEndpointResolver(fallbackTtlMs = 100L, clockMs = { now })
            val executor = SubsonicHttpExecutor(client, json, registry, resolver)
            val config = ServerConfig(
                id = ServerId("ordered"),
                name = "Ordered",
                primaryUrl = server.url("/main").toString(),
                username = "listener",
                allowInsecureHttp = true,
                fallbackUrls = listOf(server.url("/first").toString(), server.url("/second").toString()),
            )
            repeat(2) { server.enqueue(MockResponse().setResponseCode(502)) }
            server.enqueue(okPingResponse())
            executor.ping(config, "secret")
            server.enqueue(okPingResponse())
            executor.ping(config, "secret")
            now = 100L
            server.enqueue(okPingResponse())
            executor.ping(config, "secret")
            assertEquals(
                listOf("main", "first", "second", "second", "main"),
                List(5) { server.takeRequest(1, TimeUnit.SECONDS)?.requestUrl?.pathSegments?.first() },
            )
        }
    }

    @Test
    fun `does not continue through alternates after authentication or server backoff`() = runTest {
        MockWebServer().use { server ->
            val registry = TofuCertificateRegistry()
            val client = SharedOkHttpClientFactory.create(registry, TEST_APP_VERSION_NAME)
            val resolver = ServerEndpointResolver()
            val executor = SubsonicHttpExecutor(client, json, registry, resolver)
            val config = ServerConfig(
                id = ServerId("terminal-errors"),
                name = "Terminal errors",
                primaryUrl = server.url("/main").toString(),
                username = "listener",
                allowInsecureHttp = true,
                fallbackUrls = listOf(server.url("/first").toString(), server.url("/second").toString()),
            )
            server.enqueue(MockResponse().setResponseCode(502))
            server.enqueue(MockResponse().setBody("""{"subsonic-response":{"status":"failed","error":{"code":40}}}"""))
            server.enqueue(okPingResponse())
            val authError = runCatching { executor.ping(config, "secret") }.exceptionOrNull()
            assertTrue(authError is SubsonicApiException && authError.isAuthenticationError)
            assertEquals(2, server.requestCount)
            // Drain the spare response before testing Retry-After.
            executor.ping(config, "secret")
            server.enqueue(MockResponse().setResponseCode(503).setHeader("Retry-After", "10"))
            server.enqueue(okPingResponse())
            val backoff = runCatching { executor.ping(config, "secret") }.exceptionOrNull()
            assertTrue(backoff is SubsonicHttpStatusException && backoff.retryAfterMs == 10_000L)
            assertEquals(4, server.requestCount)
        }
    }

    @Test
    fun `scrobble rotates through every alternate on later attempts`() {
        val resolver = ServerEndpointResolver()
        val config = ServerConfig(
            id = ServerId("scrobble"),
            name = "Scrobble",
            primaryUrl = "https://music.example.com",
            username = "listener",
            fallbackUrls = listOf("https://first.example.com", "https://second.example.com"),
        )
        val urls = listOf(config.primaryUrl) + config.fallbackUrls
        for (expected in urls + config.primaryUrl) {
            val route = requireNotNull(resolver.resolveScrobbleRoute(config))
            assertEquals(expected, route.baseUrl)
            resolver.recordScrobbleResult(config.id, route, succeeded = false)
        }
    }

    @Test
    fun `enforces TOFU self-signed HTTPS certificate trust prompt, pin match, and pin mismatch rejection`() = runTest {
        val certA = HeldCertificate.Builder()
            .commonName("nas-a.local")
            .addSubjectAlternativeName(InetAddress.getByName("127.0.0.1").canonicalHostName)
            .addSubjectAlternativeName("localhost")
            .build()
        val certB = HeldCertificate.Builder()
            .commonName("nas-b-rotated.local")
            .addSubjectAlternativeName(InetAddress.getByName("127.0.0.1").canonicalHostName)
            .addSubjectAlternativeName("localhost")
            .build()

        val expectedFingerprintA = CertificateFingerprint.sha256ColonHex(certA.certificate)
        val expectedFingerprintB = CertificateFingerprint.sha256ColonHex(certB.certificate)

        val httpsServerA = MockWebServer()
        httpsServerA.useHttps(
            HandshakeCertificates.Builder().heldCertificate(certA).build().sslSocketFactory(),
            false,
        )
        httpsServerA.start()

        val registry = TofuCertificateRegistry()
        val sharedClient = SharedOkHttpClientFactory.create(registry, TEST_APP_VERSION_NAME)
        val resolver = ServerEndpointResolver()
        val executor = SubsonicHttpExecutor(sharedClient, json, registry, resolver)
        val dataStore = PreferenceDataStoreFactory.create(
            scope = backgroundScope,
            produceFile = { tempFolder.newFile("tofu.preferences_pb") },
        )
        val repository = DataStoreServerRepository(
            dataStore = dataStore,
            credentialCipher = AesGcmJvmCredentialCipher(),
            json = json,
            certificateRegistry = registry,
            endpointResolver = resolver,
            httpExecutor = executor,
        )
        val apiClient = DefaultSubsonicApiClient(repository, executor)

        val baseUrl = httpsServerA.url("/navidrome").toString()

        try {
            // 1. Unpinned self-signed cert MUST fail with SelfSignedCertException carrying SHA-256 fingerprint
            val unpinnedResult = repository.testAndSaveServer(
                ServerDraft(
                    name = "Self-Signed NAS",
                    primaryUrl = baseUrl,
                    username = "admin",
                    secret = "pass123",
                    allowInsecureHttp = false,
                    pinnedCertSha256 = null,
                ),
            )
            assertTrue("Expected failure on unpinned self-signed cert", unpinnedResult.isFailure)
            val certEx = unpinnedResult.exceptionOrNull() as? SelfSignedCertException
            assertNotNull("Expected SelfSignedCertException, got ${unpinnedResult.exceptionOrNull()}", certEx)
            assertEquals(expectedFingerprintA, certEx!!.sha256Fingerprint)
            assertTrue(certEx.subject.contains("nas-a.local"))
            assertTrue(certEx.issuer.contains("nas-a.local"))

            // 2. Retrying with user-confirmed SHA-256 fingerprint MUST succeed
            httpsServerA.enqueue(okExtensionsResponse())
            httpsServerA.enqueue(okPingResponse())
            httpsServerA.enqueue(okGenresResponse("Ambient"))
            httpsServerA.enqueue(MockResponse().setBody("cover-bytes"))

            val saved = repository.testAndSaveServer(
                ServerDraft(
                    name = "Self-Signed NAS",
                    primaryUrl = baseUrl,
                    username = "admin",
                    secret = "pass123",
                    allowInsecureHttp = false,
                    pinnedCertSha256 = certEx.sha256Fingerprint,
                ),
            ).getOrThrow()

            assertEquals(expectedFingerprintA, saved.pinnedCertSha256)

            // Subsequent Subsonic API call succeeds with pinned cert
            val genres = apiClient.getGenres(saved.id)
            assertEquals(listOf("Ambient"), genres.map { it.name })

            // Direct @SharedOkHttpClient call (as used by Coil 3) also succeeds seamlessly
            val directRes = sharedClient.newCall(
                Request.Builder().url(httpsServerA.url("/navidrome/rest/getCoverArt")).build(),
            ).execute()
            directRes.use {
                assertTrue(it.isSuccessful)
                assertEquals("cover-bytes", it.body.string())
            }

            // Rotate the certificate at the same endpoint and force a fresh TLS handshake.
            sharedClient.connectionPool.evictAll()
            httpsServerA.useHttps(
                HandshakeCertificates.Builder().heldCertificate(certB).build().sslSocketFactory(),
                false,
            )
            httpsServerA.enqueue(okGenresResponse("ShouldNotBeReached"))

            val savedId = repository.servers.first().first().id
            val rotatedCallResult = runCatching { apiClient.getGenres(savedId) }
            assertTrue("Changed certificate fingerprint must be rejected", rotatedCallResult.isFailure)
            val mismatchEx = rotatedCallResult.exceptionOrNull() as? CertificatePinMismatchException
            assertNotNull(
                "Expected CertificatePinMismatchException, got ${rotatedCallResult.exceptionOrNull()}",
                mismatchEx,
            )
            assertEquals(expectedFingerprintA, mismatchEx!!.expectedSha256Fingerprint)
            assertEquals(expectedFingerprintB, mismatchEx.actualSha256Fingerprint)
        } finally {
            httpsServerA.shutdown()
        }
    }

    @Test
    fun `shared client replaces caller identity on the wire and evicts pool off caller thread`() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(MockResponse().setBody("ok"))
            val registry = TofuCertificateRegistry()
            val client = SharedOkHttpClientFactory.create(registry, TEST_APP_VERSION_NAME)

            val res = client.newCall(
                Request.Builder().url(server.url("/rest/ping"))
                    .addHeader("User-Agent", "library-default")
                    .addHeader("User-Agent", "legacy-client")
                    .addHeader("X-Client", "legacy-client")
                    .build(),
            ).execute()
            res.use { assertTrue(it.isSuccessful) }

            val recorded = server.takeRequest()
            assertEquals(listOf(EXPECTED_TEST_USER_AGENT), recorded.headers.values("User-Agent"))
            assertEquals(listOf("WeiloX"), recorded.headers.values("X-Client"))

            // Invoking syncServers/updateServer on the caller thread must never close sockets synchronously on caller thread
            val callerThreadName = Thread.currentThread().name
            val evictionThreadNames = java.util.concurrent.CopyOnWriteArrayList<String>()
            registry.attachConnectionEvictor(
                evictor = {
                    client.dispatcher.executorService.execute {
                        evictionThreadNames.add(Thread.currentThread().name)
                        client.connectionPool.evictAll()
                    }
                },
                syncEvictor = { client.connectionPool.evictAll() },
            )
            registry.syncServers(emptyList())
            registry.updateServer(
                com.amplayer.navidrome.core.model.ServerConfig(
                    id = com.amplayer.navidrome.core.model.ServerId("srv-evict-test"),
                    name = "Test",
                    primaryUrl = "https://evict-test.local:4533",
                    username = "u",
                    pinnedCertSha256 = "AA:BB",
                ),
            )
            val deadline = System.currentTimeMillis() + 2_000L
            while (evictionThreadNames.isEmpty() && System.currentTimeMillis() < deadline) {
                Thread.sleep(10L)
            }
            assertTrue("Async eviction must run on background dispatcher thread", evictionThreadNames.isNotEmpty())
            assertTrue(evictionThreadNames.all { it != callerThreadName })
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `unwraps TOFU certificate exceptions buried inside suppressed dual-stack fallback failures`() {
        val selfSigned = SelfSignedCertException(
            sha256Fingerprint = "AA:BB",
            subject = "CN=nas.local",
            issuer = "CN=nas.local",
            cause = IllegalStateException("untrusted"),
        )
        val suppressedUntrusted = SSLHandshakeException("untrusted").apply {
            initCause(TofuUntrustedCertificateException(selfSigned))
        }
        val connectFailure = ConnectException("Connection refused to ::1").apply {
            addSuppressed(suppressedUntrusted)
        }
        assertSame(selfSigned, TofuExceptionUnwrappingInterceptor.unwrapTofuException(connectFailure))

        val pinMismatch = CertificatePinMismatchException(
            expectedSha256Fingerprint = "AA:BB",
            actualSha256Fingerprint = "CC:DD",
            subject = "CN=nas-rotated.local",
        )
        val suppressedMismatch = SSLHandshakeException("pin mismatch").apply {
            initCause(TofuPinMismatchCertificateException(pinMismatch))
        }
        val connectFailure2 = ConnectException("Connection refused to ::1").apply {
            addSuppressed(suppressedMismatch)
        }
        assertSame(pinMismatch, TofuExceptionUnwrappingInterceptor.unwrapTofuException(connectFailure2))

        val cert = HeldCertificate.Builder()
            .commonName("dual-stack-nas.local")
            .addSubjectAlternativeName("dual-stack-nas.local")
            .addSubjectAlternativeName("127.0.0.1")
            .build()
        val expectedFingerprint = CertificateFingerprint.sha256ColonHex(cert.certificate)
        val server = MockWebServer()
        server.useHttps(
            HandshakeCertificates.Builder().heldCertificate(cert).build().sslSocketFactory(),
            false,
        )
        server.start(InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)), 0)
        try {
            val registry = TofuCertificateRegistry()
            val dualStackClient = SharedOkHttpClientFactory.create(registry, TEST_APP_VERSION_NAME)
                .newBuilder()
                .dns(
                    Dns {
                        listOf(
                            InetAddress.getByAddress(byteArrayOf(127, 0, 0, 2)),
                            InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)),
                        )
                    },
                )
                .build()
            val result = runCatching {
                dualStackClient.newCall(
                    Request.Builder()
                        .url("https://dual-stack-nas.local:${server.port}/rest/ping")
                        .build(),
                ).execute().close()
            }
            val certEx = result.exceptionOrNull() as? SelfSignedCertException
            assertNotNull(
                "Expected SelfSignedCertException across multi-address fallback, got ${result.exceptionOrNull()}",
                certEx,
            )
            assertEquals(expectedFingerprint, certEx!!.sha256Fingerprint)
        } finally {
            server.shutdown()
        }
    }

    private fun okExtensionsResponse() = MockResponse().setBody(
        """
        {
          "subsonic-response": {
            "status": "ok",
            "version": "1.16.1",
            "openSubsonic": true,
            "openSubsonicExtensions": [
              {"name": "formPost", "versions": [1]}
            ]
          }
        }
        """.trimIndent(),
    )

    private fun okPingResponse() = MockResponse().setBody(
        """
        {
          "subsonic-response": {
            "status": "ok",
            "version": "1.16.1",
            "type": "navidrome",
            "serverVersion": "0.55.0",
            "openSubsonic": true
          }
        }
        """.trimIndent(),
    )

    private fun okGenresResponse(name: String) = MockResponse().setBody(
        """
        {
          "subsonic-response": {
            "status": "ok",
            "version": "1.16.1",
            "genres": {
              "genre": [
                {"value": "$name", "songCount": 12, "albumCount": 2}
              ]
            }
          }
        }
        """.trimIndent(),
    )
}
