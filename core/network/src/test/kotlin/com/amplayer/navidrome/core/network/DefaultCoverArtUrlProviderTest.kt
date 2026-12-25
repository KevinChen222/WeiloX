package com.amplayer.navidrome.core.network

import com.amplayer.navidrome.core.model.EndpointProbeStatus
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.ServerKind
import com.amplayer.navidrome.core.source.ArtworkUrlResolver
import com.amplayer.navidrome.core.source.INTERNAL_PLUGIN_SERVER_ID_HEADER
import com.amplayer.navidrome.core.source.PluginNetworkPolicy
import com.amplayer.navidrome.core.source.PluginOutboundUrlGuard
import com.amplayer.navidrome.core.source.ResolvedArtworkMedia
import java.io.IOException
import java.net.InetAddress
import java.util.Base64
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLHandshakeException
import kotlinx.coroutines.test.runTest
import okhttp3.Dns
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DefaultCoverArtUrlProviderTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val samplePng = Base64.getDecoder().decode(
        "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+X2RgAAAAASUVORK5CYII=",
    )

    @Test
    fun `plugin cover art resolves via ArtworkUrlResolver with size substitution and internal server header`() = runTest {
        val pluginId = ServerId.forPlugin("demo.plugin")
        val provider = DefaultCoverArtUrlProvider(
            endpointResolver = ServerEndpointResolver(),
            artworkUrlResolver = object : ArtworkUrlResolver {
                override suspend fun resolveArtwork(
                    serverId: ServerId,
                    coverArtId: String,
                    sizePx: Int?,
                ): ResolvedArtworkMedia = ResolvedArtworkMedia(
                    url = "https://cdn.example.invalid/art/{size}/$coverArtId.jpg",
                    headers = mapOf(
                        "Referer" to "https://cdn.example.invalid/",
                        INTERNAL_PLUGIN_SERVER_ID_HEADER to "plugin:spoofed",
                    ),
                    endpointId = "cdn-primary",
                )
            },
        )

        val candidates = provider.buildCoverArtCandidates(pluginId, "alb-42", 400)
        assertEquals(1, candidates.size)
        assertEquals("https://cdn.example.invalid/art/400/alb-42.jpg", candidates.single().url)
        assertEquals("cdn-primary", candidates.single().endpointId)
        assertEquals("https://cdn.example.invalid/", candidates.single().headers["Referer"])
        assertEquals(pluginId.value, candidates.single().headers[INTERNAL_PLUGIN_SERVER_ID_HEADER])
    }

    @Test
    fun `plugin direct cover URL works without ArtworkUrlResolver and strips internal header on wire`() = runTest {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Type", "image/png")
                    .setBody(Buffer().write(samplePng)),
            )

            val pluginId = ServerId.forPlugin("direct.plugin")
            val guard = object : PluginOutboundUrlGuard {
                override fun networkPolicyFor(serverId: ServerId?): PluginNetworkPolicy =
                    if (serverId == pluginId) {
                        PluginNetworkPolicy(
                            allowedHosts = listOf("art.allowed.example"),
                            allowPrivateNetwork = true,
                        )
                    } else {
                        PluginNetworkPolicy.UNRESTRICTED
                    }
            }
            val fakeDns = Dns { host ->
                if (host == "art.allowed.example") {
                    listOf(InetAddress.getByAddress(host, byteArrayOf(127, 0, 0, 1)))
                } else {
                    Dns.SYSTEM.lookup(host)
                }
            }
            val pluginClient = PluginOkHttpClientFactory.create(
                appVersionName = "2.0.73",
                outboundUrlGuard = guard,
                dns = fakeDns,
            )
            val provider = DefaultCoverArtUrlProvider(
                endpointResolver = ServerEndpointResolver(),
                artworkUrlResolver = null,
            )
            val cache = CoverArtworkCache.forDirectory(
                directory = tempFolder.newFolder("plugin_cover_dir"),
                maxBytes = { 2L * 1024L * 1024L },
                defaultPluginClient = pluginClient,
            )

            try {
                val url = "http://art.allowed.example:${server.port}/covers/{size}/1.png"
                val loaded = cache.load(
                    key = CoverArtworkKey(pluginId, url, 320),
                    client = pluginClient,
                    urlProvider = provider,
                )
                assertNotNull(loaded)
                assertArrayEquals(samplePng, loaded!!.bytes)
                val req = requireNotNull(server.takeRequest(2, TimeUnit.SECONDS))
                assertEquals("/covers/320/1.png", req.path)
                assertNull(req.getHeader(INTERNAL_PLUGIN_SERVER_ID_HEADER))
            } finally {
                cache.close()
            }
        }
    }

    @Test
    fun `local folder resolves sidecar image URIs and rejects embedded audio or legacy Subsonic URLs`() = runTest {
        val localId = ServerId("${ServerId.LOCAL_PREFIX}music-root")
        val legacySubsonicId = ServerId("legacy-srv-1")
        val provider = DefaultCoverArtUrlProvider(endpointResolver = ServerEndpointResolver())

        assertEquals(
            "content://com.android.externalstorage.documents/document/cover.jpg",
            provider.buildCoverArtUrl(
                localId,
                "local-art:img:content://com.android.externalstorage.documents/document/cover.jpg",
                512,
            ),
        )
        assertEquals(
            "file:///music/album/cover.png",
            provider.buildCoverArtUrl(localId, "local-art:img:/music/album/cover.png", 512),
        )
        assertNull(provider.buildCoverArtUrl(localId, "local-art:audio:content://media/audio/1", 512))

        // Pure host constructs zero Subsonic /rest/ URLs for cover, stream, or download.
        assertTrue(provider.buildCoverArtCandidates(legacySubsonicId, "al-123", 400).isEmpty())
        assertNull(provider.buildCoverArtUrl(legacySubsonicId, "al-123", 400))
        assertNull(provider.buildStreamUrl(legacySubsonicId, "song-1"))
        assertTrue(provider.buildStreamCandidates(legacySubsonicId, "song-1").isEmpty())
        assertNull(provider.buildDownloadUrl(legacySubsonicId, "song-1"))
        assertTrue(provider.buildDownloadCandidates(legacySubsonicId, "song-1").isEmpty())
    }

    @Test
    fun `reportEndpointFailure classifies TOFU and IO failures into ServerEndpointResolver`() {
        val resolver = ServerEndpointResolver()
        val pluginId = ServerId.forPluginInstance("weilox.navidrome", "home")
        val provider = DefaultCoverArtUrlProvider(endpointResolver = resolver)

        val certEx = SelfSignedCertException(
            sha256Fingerprint = "AA:BB:CC",
            subject = "CN=nas.local",
            issuer = "CN=nas.local",
            cause = SSLHandshakeException("untrusted"),
        )
        provider.reportEndpointFailure(pluginId, ServerConfig.PRIMARY_ENDPOINT_ID, certEx)
        val health = resolver.routeRuntimeStates.value[pluginId]
            ?.endpointHealth
            ?.get(ServerConfig.PRIMARY_ENDPOINT_ID)
        assertNotNull(health)
        assertEquals(EndpointProbeStatus.CERT_UNTRUSTED, health?.status)
        assertEquals("AA:BB:CC", health?.untrustedCertFingerprint)

        assertTrue(provider.isFailoverEligible(IOException("timeout")))
        assertEquals(false, provider.isFailoverEligible(certEx))
        // Local folder callbacks are strict no-ops.
        val localServerId = ServerId("${ServerId.LOCAL_PREFIX}local")
        provider.reportEndpointFailure(localServerId, "ep", IOException("ignored"))
        assertNull(resolver.routeRuntimeStates.value[localServerId])
    }
}
