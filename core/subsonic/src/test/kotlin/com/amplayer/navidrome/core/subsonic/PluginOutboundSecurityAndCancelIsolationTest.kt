package com.amplayer.navidrome.core.subsonic

import com.amplayer.navidrome.core.network.AesGcmJvmCredentialCipher
import com.amplayer.navidrome.core.network.CoverArtworkCache
import com.amplayer.navidrome.core.network.CoverArtworkKey
import com.amplayer.navidrome.core.network.PluginOkHttpClient
import com.amplayer.navidrome.core.network.PluginOkHttpClientFactory
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.source.ArtworkUrlResolver
import com.amplayer.navidrome.core.source.INTERNAL_PLUGIN_SERVER_ID_HEADER
import com.amplayer.navidrome.core.source.PluginNetworkPolicy
import com.amplayer.navidrome.core.source.PluginOutboundUrlGuard
import com.amplayer.navidrome.core.source.ResolvedArtworkMedia
import com.amplayer.navidrome.core.subsonic.network.DefaultCoverArtUrlProvider
import com.amplayer.navidrome.core.subsonic.network.ServerEndpointResolver
import com.amplayer.navidrome.core.subsonic.network.SubsonicHttpExecutor
import com.amplayer.navidrome.core.network.storage.DataStoreServerRepository
import com.amplayer.navidrome.core.network.tls.SharedOkHttpClientFactory
import com.amplayer.navidrome.core.network.tls.TofuCertificateRegistry
import java.io.IOException
import java.net.InetAddress
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import okhttp3.Dns
import okhttp3.Request
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PluginOutboundSecurityAndCancelIsolationTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
        explicitNulls = false
    }

    private val samplePng = Base64.getDecoder().decode(
        "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+X2RgAAAAASUVORK5CYII=",
    )

    @Test
    fun `PluginOkHttpClient enforces allowlist, blocks DNS rebinding and redirect escapes, and strips internal header`() = runTest {
        MockWebServer().use { server ->
            server.start()
            val port = server.port

            val strictPlugin = ServerId.forPlugin("strict_plugin")
            val strictNoLanPlugin = ServerId.forPlugin("strict_no_lan")
            val warmPoolPlugin = ServerId.forPlugin("warm_pool")

            val policies = mapOf(
                // Allows cdn.allowed.example on loopback test socket, forbids evil.other.example.
                strictPlugin to PluginNetworkPolicy(
                    allowedHosts = listOf("cdn.allowed.example"),
                    allowPrivateNetwork = true,
                ),
                // Allows rebind.allowed.example, but forbids private/loopback DNS resolution!
                strictNoLanPlugin to PluginNetworkPolicy(
                    allowedHosts = listOf("rebind.allowed.example"),
                    allowPrivateNetwork = false,
                ),
                // Used only to pre-warm a keep-alive socket to evil.other.example in the shared ConnectionPool.
                warmPoolPlugin to PluginNetworkPolicy(
                    allowedHosts = listOf("evil.other.example"),
                    allowPrivateNetwork = true,
                ),
            )
            val guard = object : PluginOutboundUrlGuard {
                override fun networkPolicyFor(serverId: ServerId?): PluginNetworkPolicy =
                    policies[serverId] ?: PluginNetworkPolicy.UNRESTRICTED
            }
            val fakeDns = Dns { hostname ->
                when (hostname) {
                    "cdn.allowed.example",
                    "evil.other.example",
                    "rebind.allowed.example",
                    -> listOf(InetAddress.getByAddress(hostname, byteArrayOf(127, 0, 0, 1)))
                    else -> Dns.SYSTEM.lookup(hostname)
                }
            }

            val pluginClient = PluginOkHttpClientFactory.create(
                appVersionName = TEST_APP_VERSION_NAME,
                outboundUrlGuard = guard,
                dns = fakeDns,
            )

            // 1. CoverArtworkCache + DefaultCoverArtUrlProvider propagates ServerId internally and strips header before wire!
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Type", "image/png")
                    .setBody(Buffer().write(samplePng)),
            )
            val prefsFile = tempFolder.newFile("guard_servers.preferences_pb")
            val registry = TofuCertificateRegistry()
            val endpointResolver = ServerEndpointResolver()
            val repo = DataStoreServerRepository(
                dataStore = PreferenceDataStoreFactory.create(scope = backgroundScope, produceFile = { prefsFile }),
                credentialCipher = AesGcmJvmCredentialCipher(),
                json = json,
                certificateRegistry = registry,
                endpointResolver = endpointResolver,
                httpExecutor = SubsonicHttpExecutor(pluginClient, json, registry, endpointResolver),
            )
            val urlProvider = DefaultCoverArtUrlProvider(
                serverRepository = repo,
                endpointResolver = endpointResolver,
                certificateRegistry = registry,
                sharedOkHttpClient = pluginClient,
                artworkUrlResolver = object : ArtworkUrlResolver {
                    override suspend fun resolveArtwork(
                        serverId: ServerId,
                        coverArtId: String,
                        sizePx: Int?,
                    ): ResolvedArtworkMedia = ResolvedArtworkMedia(
                        url = "http://cdn.allowed.example:$port/art/1.png",
                        headers = mapOf(
                            "Referer" to "https://cdn.allowed.example/",
                            // Attempted spoofing by plugin JS must be overwritten and stripped!
                            "x-weilox-internal-server-id" to warmPoolPlugin.value,
                        ),
                    )
                },
            )
            val cache = CoverArtworkCache.forDirectory(
                directory = tempFolder.newFolder("guard_cover_disk"),
                maxBytes = { 2L * 1024L * 1024L },
                defaultPluginClient = pluginClient,
            )

            val loaded = cache.load(
                key = CoverArtworkKey(strictPlugin, "art-1", 400),
                client = pluginClient,
                urlProvider = urlProvider,
            )
            assertNotNull(loaded)
            assertArrayEquals(samplePng, loaded!!.bytes)
            val coverWireReq = requireNotNull(server.takeRequest(2, TimeUnit.SECONDS))
            assertNull(
                "Internal ServerId header must NEVER be transmitted on the wire",
                coverWireReq.getHeader(INTERNAL_PLUGIN_SERVER_ID_HEADER),
            )
            assertEquals("https://cdn.allowed.example/", coverWireReq.getHeader("Referer"))

            // 2. Direct call to disallowed host is blocked before any wire traffic.
            val countBeforeBlockedHost = server.requestCount
            assertThrows(IOException::class.java) {
                pluginClient.newCall(
                    Request.Builder()
                        .url("http://evil.other.example:$port/forbidden.mp3")
                        .header(INTERNAL_PLUGIN_SERVER_ID_HEADER, strictPlugin.value)
                        .build(),
                ).execute().close()
            }
            assertEquals(countBeforeBlockedHost, server.requestCount)

            // 3. DNS rebinding (`rebind.allowed.example` -> 127.0.0.1 when allowPrivateNetwork = false) is blocked pre-connect!
            assertThrows(IOException::class.java) {
                pluginClient.newCall(
                    Request.Builder()
                        .url("http://rebind.allowed.example:$port/rebind.mp3")
                        .header(INTERNAL_PLUGIN_SERVER_ID_HEADER, strictNoLanPlugin.value)
                        .build(),
                ).execute().close()
            }
            assertEquals(countBeforeBlockedHost, server.requestCount)

            // 4. Warm a pooled keep-alive connection to evil.other.example via warmPoolPlugin,
            //    then verify strictPlugin STILL cannot follow a 302 redirect onto that pooled connection!
            server.enqueue(MockResponse().setResponseCode(200).setBody("warmed"))
            pluginClient.newCall(
                Request.Builder()
                    .url("http://evil.other.example:$port/warm")
                    .header(INTERNAL_PLUGIN_SERVER_ID_HEADER, warmPoolPlugin.value)
                    .build(),
            ).execute().use { resp ->
                assertEquals(200, resp.code)
                assertEquals("warmed", resp.body.string())
            }
            requireNotNull(server.takeRequest(2, TimeUnit.SECONDS))

            server.enqueue(
                MockResponse()
                    .setResponseCode(302)
                    .setHeader("Location", "http://evil.other.example:$port/hijack-via-pool"),
            )
            val countBeforeRedirect = server.requestCount
            assertThrows(IOException::class.java) {
                pluginClient.newCall(
                    Request.Builder()
                        .url("http://cdn.allowed.example:$port/start-redirect")
                        .header(INTERNAL_PLUGIN_SERVER_ID_HEADER, strictPlugin.value)
                        .build(),
                ).execute().close()
            }
            val redirectHop1 = requireNotNull(server.takeRequest(2, TimeUnit.SECONDS))
            assertNull(redirectHop1.getHeader(INTERNAL_PLUGIN_SERVER_ID_HEADER))
            // Only hop 1 reached the server; hop 2 to evil.other.example was blocked!
            assertEquals(countBeforeRedirect + 1, server.requestCount)

            cache.close()
            repo.close()
        }
    }

    @Test
    fun `disconnectAllConnections cancels Subsonic clients without aborting active plugin streams`() = runTest {
        val pluginStreamEntered = CountDownLatch(1)
        val subsonicEntered = CountDownLatch(1)
        val releasePluginStream = CountDownLatch(1)

        MockWebServer().use { server ->
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                    "/plugin-stream.flac" -> {
                        pluginStreamEntered.countDown()
                        releasePluginStream.await(5, TimeUnit.SECONDS)
                        MockResponse().setResponseCode(200).setBody("plugin-audio-payload")
                    }
                    "/subsonic-ping" -> {
                        subsonicEntered.countDown()
                        Thread.sleep(4_000L)
                        MockResponse().setResponseCode(200).setBody("subsonic-ok")
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
            server.start()

            val registry = TofuCertificateRegistry()
            val sharedSubsonicClient = SharedOkHttpClientFactory.create(registry, TEST_APP_VERSION_NAME)
            val streamingSubsonicClient = SharedOkHttpClientFactory.createStreamingClient(sharedSubsonicClient)
            val pluginClient = PluginOkHttpClientFactory.create(TEST_APP_VERSION_NAME)
            val endpointResolver = ServerEndpointResolver()
            val prefsFile = tempFolder.newFile("cancel_isolation.preferences_pb")

            val repository = DataStoreServerRepository(
                dataStore = PreferenceDataStoreFactory.create(scope = backgroundScope, produceFile = { prefsFile }),
                credentialCipher = AesGcmJvmCredentialCipher(),
                json = json,
                certificateRegistry = registry,
                endpointResolver = endpointResolver,
                httpExecutor = SubsonicHttpExecutor(sharedSubsonicClient, json, registry, endpointResolver),
                sharedOkHttpClient = sharedSubsonicClient,
                streamingOkHttpClient = streamingSubsonicClient,
                pluginOkHttpClient = pluginClient,
            )

            val pool = Executors.newFixedThreadPool(2)
            try {
                val pluginFuture = pool.submit<String> {
                    pluginClient.newCall(
                        Request.Builder().url(server.url("/plugin-stream.flac")).build(),
                    ).execute().use { it.body.string() }
                }
                val subsonicFuture = pool.submit<Result<String>> {
                    runCatching {
                        streamingSubsonicClient.newCall(
                            Request.Builder().url(server.url("/subsonic-ping")).build(),
                        ).execute().use { it.body.string() }
                    }
                }

                assertTrue(pluginStreamEntered.await(3, TimeUnit.SECONDS))
                assertTrue(subsonicEntered.await(3, TimeUnit.SECONDS))

                // Trigger Subsonic disconnectAllConnections() while both calls are in flight!
                repository.disconnectAllConnections()

                val subsonicOutcome = subsonicFuture.get(3, TimeUnit.SECONDS)
                assertTrue("Subsonic streaming call must be cancelled", subsonicOutcome.isFailure)

                releasePluginStream.countDown()
                val pluginBody = pluginFuture.get(3, TimeUnit.SECONDS)
                assertEquals("plugin-audio-payload", pluginBody)
            } finally {
                releasePluginStream.countDown()
                pool.shutdownNow()
                repository.close()
            }
        }
    }
}
