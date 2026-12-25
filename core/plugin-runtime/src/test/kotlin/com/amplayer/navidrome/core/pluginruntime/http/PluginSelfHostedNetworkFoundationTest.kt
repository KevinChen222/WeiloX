package com.amplayer.navidrome.core.pluginruntime.http

import com.amplayer.navidrome.core.model.EndpointProbeStatus
import com.amplayer.navidrome.core.model.EndpointRouteMode
import com.amplayer.navidrome.core.model.EndpointTlsMode
import com.amplayer.navidrome.core.model.ServerEndpoint
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.network.PluginOkHttpClientFactory
import com.amplayer.navidrome.core.network.SelfSignedCertException
import com.amplayer.navidrome.core.network.ServerEndpointResolver
import com.amplayer.navidrome.core.network.budget.DefaultPerSourceTrafficBudget
import com.amplayer.navidrome.core.network.budget.SourceBudgetPolicy
import com.amplayer.navidrome.core.network.budget.SourceTrafficPriority
import com.amplayer.navidrome.core.network.tls.CertificateFingerprint
import com.amplayer.navidrome.core.network.tls.TofuCertificateRegistry
import com.amplayer.navidrome.core.pluginruntime.security.AesGcmJvmPluginSecretCipher
import com.amplayer.navidrome.core.pluginruntime.security.PluginCookieJarRegistry
import com.amplayer.navidrome.core.pluginruntime.security.PluginEncryptedFileStore
import com.amplayer.navidrome.core.source.INTERNAL_PLUGIN_SERVER_ID_HEADER
import com.amplayer.navidrome.core.source.PluginEndpointListConfig
import com.amplayer.navidrome.core.source.PluginNetworkPolicy
import com.amplayer.navidrome.core.source.PluginOutboundUrlGuard
import com.amplayer.navidrome.core.source.PluginRequestPolicy
import java.io.File
import java.net.InetAddress
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Dns
import okhttp3.Request
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class PluginSelfHostedNetworkFoundationTest {

    private lateinit var tempDir: File

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("plugin_selfhosted_net_test").toFile()
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    @Test
    fun `fail-closed dynamic allowlist blocks empty endpoints and blocks redirect to unconfigured private IP`(): Unit = runBlocking {
        MockWebServer().use { server ->
            server.start(InetAddress.getByName("127.0.0.1"), 0)
            val port = server.port

            val fakeDns = Dns { hostname ->
                when (hostname) {
                    "nas.allowed.example",
                    "other.internal.example",
                    -> listOf(InetAddress.getByAddress(hostname, byteArrayOf(127, 0, 0, 1)))
                    else -> Dns.SYSTEM.lookup(hostname)
                }
            }

            val store = PluginEncryptedFileStore(tempDir, AesGcmJvmPluginSecretCipher())
            val proxy = OkHttpPluginHttpProxy(
                cookieJarRegistry = PluginCookieJarRegistry(store),
                allowLoopbackForTests = false,
                dns = fakeDns,
            )

            val scopeKey = "weilox.navidrome@home"
            val manifestPolicy = PluginNetworkPolicy(
                allowedHosts = emptyList(),
                allowPrivateNetwork = false,
                deriveHostsFromEndpointVariables = true,
            )

            // 1. Fail-closed with 0 endpoints configured.
            proxy.updatePluginNetworkPolicy(scopeKey, manifestPolicy)
            val blockedEmpty = proxy.execute(
                PluginHttpRequest(
                    pluginId = scopeKey,
                    url = "http://nas.allowed.example:$port/rest/ping",
                ),
            )
            assertEquals(0, blockedEmpty.status)
            assertEquals(0, server.requestCount)

            // 2. Configure effective policy with exact user endpoint host `nas.allowed.example`.
            proxy.updatePluginEffectiveNetworkPolicy(
                scopeKey,
                manifestPolicy.resolveEffectiveForInstance(listOf("nas.allowed.example")),
            )
            server.enqueue(MockResponse().setResponseCode(200).setBody("ok-direct"))
            val directResp = proxy.execute(
                PluginHttpRequest(
                    pluginId = scopeKey,
                    url = "http://nas.allowed.example:$port/rest/ping",
                ),
            )
            assertEquals(200, directResp.status)
            assertEquals("ok-direct", directResp.bodyText)

            // 3. Redirect hop to an unconfigured private IP (`10.0.0.1`) or unconfigured host is strictly blocked!
            server.enqueue(
                MockResponse()
                    .setResponseCode(302)
                    .setHeader("Location", "http://10.0.0.1:$port/secret-admin"),
            )
            val countBeforeRedirect = server.requestCount
            val redirectBlocked = proxy.execute(
                PluginHttpRequest(
                    pluginId = scopeKey,
                    url = "http://nas.allowed.example:$port/redirect-lan",
                    followRedirects = true,
                ),
            )
            assertEquals(0, redirectBlocked.status)
            assertTrue(redirectBlocked.error.orEmpty().contains("Blocked", ignoreCase = true))
            assertEquals(countBeforeRedirect + 1, server.requestCount)
        }
    }

    @Test
    fun `shared TofuCertificateRegistry works across OkHttpPluginHttpProxy and PluginOkHttpClient and records CERT_UNTRUSTED`(): Unit =
        runBlocking {
            val cert = HeldCertificate.Builder()
                .commonName("navidrome.lan")
                .addSubjectAlternativeName("127.0.0.1")
                .build()
            val serverCerts = HandshakeCertificates.Builder()
                .heldCertificate(cert)
                .build()
            val fingerprint = CertificateFingerprint.sha256ColonHex(cert.certificate)

            MockWebServer().use { server ->
                server.useHttps(serverCerts.sslSocketFactory(), false)
                server.dispatcher = object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse =
                        MockResponse().setResponseCode(200).setBody("tls-ok:${request.path}")
                }
                server.start(InetAddress.getByName("127.0.0.1"), 0)

                val scopeKey = "weilox.navidrome@nas"
                val serverId = ServerId.forPlugin(scopeKey)
                val baseUrl = "https://127.0.0.1:${server.port}"
                val endpoint = ServerEndpoint(
                    id = "ep-https",
                    label = "NAS HTTPS",
                    url = baseUrl,
                    enabled = true,
                    tlsMode = EndpointTlsMode.PINNED_SHA256,
                    pinnedCertSha256 = fingerprint,
                )

                val registry = TofuCertificateRegistry()
                val resolver = ServerEndpointResolver()
                resolver.registerEndpoints(
                    serverId,
                    PluginEndpointListConfig(
                        routeMode = EndpointRouteMode.AUTO,
                        endpoints = listOf(endpoint.copy(tlsMode = EndpointTlsMode.SYSTEM_DEFAULT, pinnedCertSha256 = null)),
                    ),
                )

                val store = PluginEncryptedFileStore(tempDir, AesGcmJvmPluginSecretCipher())
                val proxy = OkHttpPluginHttpProxy(
                    cookieJarRegistry = PluginCookieJarRegistry(store),
                    allowLoopbackForTests = true,
                    certificateRegistry = registry,
                    endpointResolver = resolver,
                )
                val pluginClient = PluginOkHttpClientFactory.create(
                    appVersionName = "2.0.73",
                    outboundUrlGuard = object : PluginOutboundUrlGuard {
                        override fun networkPolicyFor(serverId: ServerId?): PluginNetworkPolicy =
                            PluginNetworkPolicy(allowPrivateNetwork = true)
                    },
                    certificateRegistry = registry,
                )

                // 1. Unpinned HTTPS request via proxy returns CERT_UNTRUSTED + cert metadata AND records telemetry on resolver!
                val untrusted = proxy.execute(
                    PluginHttpRequest(pluginId = scopeKey, url = "$baseUrl/rest/ping"),
                )
                assertEquals(0, untrusted.status)
                assertEquals(PluginHttpProxySupport.ERROR_CODE_CERT_UNTRUSTED, untrusted.errorCode)
                assertEquals(fingerprint, untrusted.certFingerprint)
                assertNotNull(untrusted.certSubject)
                assertNotNull(untrusted.certIssuer)

                val routeState = resolver.observeRouteState(serverId).first()
                assertNotNull(routeState)
                val health = routeState!!.endpointHealth["ep-https"]
                assertNotNull(health)
                assertEquals(EndpointProbeStatus.CERT_UNTRUSTED, health!!.status)
                assertEquals(fingerprint, health.untrustedCertFingerprint)

                // 2. Pin certificate once in shared registry -> BOTH OkHttpPluginHttpProxy AND @PluginOkHttpClient succeed!
                registry.updateEndpointPins(serverId, listOf(endpoint))
                val proxyOk = proxy.execute(
                    PluginHttpRequest(pluginId = scopeKey, url = "$baseUrl/rest/ping"),
                )
                assertEquals(200, proxyOk.status)
                assertEquals("tls-ok:/rest/ping", proxyOk.bodyText)

                pluginClient.newCall(
                    Request.Builder()
                        .url("$baseUrl/rest/stream")
                        .header(INTERNAL_PLUGIN_SERVER_ID_HEADER, serverId.value)
                        .build(),
                ).execute().use { mediaResp ->
                    assertEquals(200, mediaResp.code)
                    assertEquals("tls-ok:/rest/stream", mediaResp.body.string())
                }

                // 3. Remove pin -> BOTH clients' connection pools are evicted and subsequent calls are rejected!
                registry.removeEndpointPins(serverId)
                // Give async pool eviction executor a brief moment to evict idle sockets.
                delay(50L)
                val rejectedProxy = proxy.execute(
                    PluginHttpRequest(pluginId = scopeKey, url = "$baseUrl/rest/ping"),
                )
                assertEquals(0, rejectedProxy.status)
                assertEquals(PluginHttpProxySupport.ERROR_CODE_CERT_UNTRUSTED, rejectedProxy.errorCode)

                assertThrows(SelfSignedCertException::class.java) {
                    pluginClient.newCall(
                        Request.Builder()
                            .url("$baseUrl/rest/stream")
                            .header(INTERNAL_PLUGIN_SERVER_ID_HEADER, serverId.value)
                            .build(),
                    ).execute().close()
                }
            }
        }

    @Test
    fun `cross-channel PerSourceTrafficBudget coordinates OkHttpPluginHttpProxy and PluginOkHttpClient with reserved playback lane`(): Unit =
        runBlocking {
            val streamOpened = CountDownLatch(1)
            MockWebServer().use { server ->
                server.dispatcher = object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        if (request.path == "/cover") {
                            streamOpened.countDown()
                        }
                        return MockResponse().setResponseCode(200).setBody("ok:${request.path}")
                    }
                }
                server.start(InetAddress.getByName("127.0.0.1"), 0)

                val scopeKey = "weilox.navidrome@budget"
                val serverId = ServerId.forPlugin(scopeKey)
                val sharedBudget = DefaultPerSourceTrafficBudget()
                sharedBudget.configure(serverId, SourceBudgetPolicy(maxConcurrent = 2, reservedPlaybackSlots = 1))

                val store = PluginEncryptedFileStore(tempDir, AesGcmJvmPluginSecretCipher())
                val proxy = OkHttpPluginHttpProxy(
                    cookieJarRegistry = PluginCookieJarRegistry(store),
                    allowLoopbackForTests = true,
                    perSourceTrafficBudget = sharedBudget,
                )
                proxy.updatePluginPolicy(scopeKey, PluginRequestPolicy(maxConcurrentRequests = 2))

                val pluginClient = PluginOkHttpClientFactory.create(
                    appVersionName = "2.0.73",
                    outboundUrlGuard = object : PluginOutboundUrlGuard {
                        override fun networkPolicyFor(serverId: ServerId?): PluginNetworkPolicy =
                            PluginNetworkPolicy(allowPrivateNetwork = true)
                    },
                    trafficBudget = sharedBudget,
                )

                // Channel 1 (@PluginOkHttpClient): hold 1 INTERACTIVE response body open -> fills non-playback cap (1 of 2).
                val heldCoverResponse = pluginClient.newCall(
                    Request.Builder()
                        .url(server.url("/cover"))
                        .header(INTERNAL_PLUGIN_SERVER_ID_HEADER, serverId.value)
                        .tag(SourceTrafficPriority::class.java, SourceTrafficPriority.INTERACTIVE)
                        .build(),
                ).execute()
                assertTrue(streamOpened.await(2, TimeUnit.SECONDS))
                assertEquals(1, sharedBudget.snapshot(serverId).activeInteractive)

                // Channel 2 (OkHttpPluginHttpProxy NORMAL): waits because non-playback slot is occupied.
                val waitingNormal = async(Dispatchers.IO) {
                    proxy.execute(
                        PluginHttpRequest(
                            pluginId = scopeKey,
                            url = server.url("/rest/search3").toString(),
                            priority = PluginTrafficPriority.NORMAL,
                        ),
                    )
                }
                delay(60L)
                assertFalse("NORMAL JS call must wait while non-playback cap is full", waitingNormal.isCompleted)

                // Channel 2 (OkHttpPluginHttpProxy HIGH getMediaSource): immediately enters reserved PLAYBACK slot #2!
                val playbackRes = withTimeout(1_500L) {
                    proxy.execute(
                        PluginHttpRequest(
                            pluginId = scopeKey,
                            url = server.url("/rest/getMediaSource").toString(),
                            priority = PluginTrafficPriority.HIGH,
                            endpointTag = "getMediaSource",
                        ),
                    )
                }
                assertEquals(200, playbackRes.status)
                assertEquals("ok:/rest/getMediaSource", playbackRes.bodyText)

                // Closing held @PluginOkHttpClient response releases slot -> waiting NORMAL JS call completes!
                heldCoverResponse.close()
                val normalRes = withTimeout(1_500L) { waitingNormal.await() }
                assertEquals(200, normalRes.status)
                assertEquals("ok:/rest/search3", normalRes.bodyText)
                assertEquals(0, sharedBudget.snapshot(serverId).activeTotal)
            }
        }
}
