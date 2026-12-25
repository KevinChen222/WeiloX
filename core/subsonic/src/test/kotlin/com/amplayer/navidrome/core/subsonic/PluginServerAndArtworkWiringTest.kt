package com.amplayer.navidrome.core.subsonic

import com.amplayer.navidrome.core.network.AesGcmJvmCredentialCipher
import com.amplayer.navidrome.core.network.CoverArtUrlProvider
import com.amplayer.navidrome.core.network.CoverArtworkAlbum
import com.amplayer.navidrome.core.network.CoverArtworkCache
import com.amplayer.navidrome.core.network.CoverArtworkKey
import com.amplayer.navidrome.core.network.PluginCoverKeyNormalizer
import com.amplayer.navidrome.core.network.PluginOkHttpClient
import com.amplayer.navidrome.core.network.PluginOkHttpClientFactory
import com.amplayer.navidrome.core.network.ServerBackupEntry
import com.amplayer.navidrome.core.network.normalizeAndValidateServerBackup
import com.amplayer.navidrome.core.network.validateServerBackup
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.ServerKind
import com.amplayer.navidrome.core.source.ArtworkUrlResolver
import com.amplayer.navidrome.core.source.ResolvedArtworkMedia
import com.amplayer.navidrome.core.subsonic.network.DefaultCoverArtUrlProvider
import com.amplayer.navidrome.core.subsonic.network.ServerEndpointResolver
import com.amplayer.navidrome.core.subsonic.network.SubsonicHttpExecutor
import com.amplayer.navidrome.core.network.storage.DataStoreServerRepository
import com.amplayer.navidrome.core.network.tls.SharedOkHttpClientFactory
import com.amplayer.navidrome.core.network.tls.TofuCertificateRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.Base64
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class PluginServerAndArtworkWiringTest {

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
    fun `savePluginServer persists ServerKind PLUGIN without Subsonic URL or credentials and round-trips backup`() = runTest {
        val prefsFile = tempFolder.newFile("plugin_servers.preferences_pb")
        val registry = TofuCertificateRegistry()
        val client = SharedOkHttpClientFactory.create(registry, TEST_APP_VERSION_NAME)
        val resolver = ServerEndpointResolver()
        val executor = SubsonicHttpExecutor(client, json, registry, resolver)
        val dataStore = PreferenceDataStoreFactory.create(
            scope = backgroundScope,
            produceFile = { prefsFile },
        )
        val repository = DataStoreServerRepository(
            dataStore = dataStore,
            credentialCipher = AesGcmJvmCredentialCipher(),
            json = json,
            certificateRegistry = registry,
            endpointResolver = resolver,
            httpExecutor = executor,
            sharedOkHttpClient = client,
            pluginOkHttpClient = PluginOkHttpClientFactory.create(TEST_APP_VERSION_NAME),
        )

        val pluginId = ServerId.forPlugin("sample-source")
        val saved = repository.savePluginServer(
            serverId = pluginId,
            name = "Sample Plugin Source",
            activateImmediately = true,
        ).getOrThrow()

        assertEquals(pluginId, saved.id)
        assertEquals(ServerKind.PLUGIN, saved.kind)
        assertTrue(saved.isPlugin)
        assertFalse(saved.isSubsonic)
        assertEquals("", saved.primaryUrl)
        assertEquals("", saved.username)
        assertFalse(saved.backgroundCatalogSyncEnabled)
        assertTrue(saved.isActive)
        assertNull(repository.getDecryptedSecret(pluginId))

        // Export & validate backup accepts ServerKind.PLUGIN with null credential and blank URL/username.
        val exported = repository.exportBackupServers()
        assertEquals(1, exported.size)
        assertEquals(pluginId, exported.single().config.id)
        assertNull(exported.single().credential)

        val validated = normalizeAndValidateServerBackup(exported)
        assertEquals(1, validated.size)
        assertEquals(ServerKind.PLUGIN, validated.single().config.kind)

        // Restore into a fresh repository succeeds with zero network access.
        val targetFile = tempFolder.newFile("plugin_servers_restore.preferences_pb")
        val targetRepo = DataStoreServerRepository(
            dataStore = PreferenceDataStoreFactory.create(scope = backgroundScope, produceFile = { targetFile }),
            credentialCipher = AesGcmJvmCredentialCipher(),
            json = json,
            certificateRegistry = TofuCertificateRegistry(),
            endpointResolver = ServerEndpointResolver(),
            httpExecutor = executor,
        )
        targetRepo.restoreBackupServers(exported)
        val restored = targetRepo.servers.first().single()
        assertEquals(pluginId, restored.id)
        assertEquals(ServerKind.PLUGIN, restored.kind)
        assertEquals("Sample Plugin Source", restored.name)
        assertNull(targetRepo.getDecryptedSecret(pluginId))

        // Validation rejects mismatched kind/id or credential attached to plugin.
        assertTrue(
            runCatching {
                validateServerBackup(listOf(exported.single().copy(credential = "forbidden-secret")))
            }.isFailure,
        )
        assertTrue(
            runCatching {
                validateServerBackup(
                    listOf(
                        ServerBackupEntry(
                            config = ServerConfig(
                                id = pluginId,
                                name = "Bad Kind",
                                primaryUrl = "https://music.example.com",
                                username = "alice",
                                kind = ServerKind.SUBSONIC,
                                isActive = true,
                            ),
                            credential = "secret",
                        ),
                    ),
                )
            }.isFailure,
        )
    }

    @Test
    fun `plugin artwork uses ArtworkUrlResolver with custom headers via dedicated pluginClient bypassing Subsonic client`() = runTest {
        MockWebServer().use { artworkServer ->
            artworkServer.start()
            artworkServer.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Type", "image/png")
                    .setBody(Buffer().write(samplePng)),
            )

            val pluginServerId = ServerId.forPlugin("media-plugin")
            val artworkUrl = artworkServer.url("/cdn/cover-99.png").toString()
            val subsonicClientCalls = AtomicInteger(0)
            val pluginClientCalls = AtomicInteger(0)

            val subsonicClient = OkHttpClient.Builder()
                .addInterceptor { chain ->
                    subsonicClientCalls.incrementAndGet()
                    error("Plugin artwork must NEVER touch Subsonic OkHttpClient: ${chain.request().url}")
                }
                .build()
            val pluginClient = PluginOkHttpClientFactory.create(TEST_APP_VERSION_NAME)
                .newBuilder()
                .addInterceptor { chain ->
                    pluginClientCalls.incrementAndGet()
                    chain.proceed(chain.request())
                }
                .build()

            val resolver = object : ArtworkUrlResolver {
                override suspend fun resolveArtwork(
                    serverId: ServerId,
                    coverArtId: String,
                    sizePx: Int?,
                ): ResolvedArtworkMedia = ResolvedArtworkMedia(
                    url = artworkUrl,
                    headers = mapOf(
                        "Referer" to "https://cdn.example.test/",
                        "User-Agent" to "PluginCustomAgent/2.0",
                        "X-Artwork-Token" to "tok-123",
                    ),
                )
            }

            val prefsFile = tempFolder.newFile("art_servers.preferences_pb")
            val registry = TofuCertificateRegistry()
            val endpointResolver = ServerEndpointResolver()
            val repo = DataStoreServerRepository(
                dataStore = PreferenceDataStoreFactory.create(scope = backgroundScope, produceFile = { prefsFile }),
                credentialCipher = AesGcmJvmCredentialCipher(),
                json = json,
                certificateRegistry = registry,
                endpointResolver = endpointResolver,
                httpExecutor = SubsonicHttpExecutor(subsonicClient, json, registry, endpointResolver),
            )
            val urlProvider = DefaultCoverArtUrlProvider(
                serverRepository = repo,
                endpointResolver = endpointResolver,
                certificateRegistry = registry,
                sharedOkHttpClient = subsonicClient,
                artworkUrlResolver = resolver,
            )

            val diskDir = tempFolder.newFolder("plugin_cover_disk")
            val cache = CoverArtworkCache.forDirectory(
                directory = diskDir,
                maxBytes = { 2L * 1024L * 1024L },
                defaultPluginClient = pluginClient,
            )

            val key = CoverArtworkKey(pluginServerId, "opaque-art-id", CoverArtworkCache.DETAIL_SIZE_PX)
            val loaded = cache.load(key = key, client = subsonicClient, urlProvider = urlProvider)
            assertNotNull(loaded)
            assertArrayEquals(samplePng, loaded!!.bytes)
            assertEquals(0, subsonicClientCalls.get())
            assertEquals(1, pluginClientCalls.get())

            val recorded = requireNotNull(artworkServer.takeRequest(2, TimeUnit.SECONDS))
            assertEquals("https://cdn.example.test/", recorded.getHeader("Referer"))
            assertEquals("PluginCustomAgent/2.0", recorded.getHeader("User-Agent"))
            assertEquals("tok-123", recorded.getHeader("X-Artwork-Token"))

            // Subsequent load hits cache without extra HTTP calls.
            val cached = cache.load(key = key, client = subsonicClient, urlProvider = urlProvider, allowNetwork = false)
            assertNotNull(cached)
            assertTrue(cached!!.fromMemory)
            assertEquals(1, artworkServer.requestCount)
            cache.close()
        }
    }

    @Test
    fun `PluginOkHttpClientFactory preserves plugin User-Agent and supplies fallback when omitted`() {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse().setResponseCode(200).setBody("ok"))
            server.enqueue(MockResponse().setResponseCode(200).setBody("ok"))

            val client = PluginOkHttpClientFactory.create("2.0.29")

            client.newCall(
                Request.Builder()
                    .url(server.url("/custom"))
                    .header("User-Agent", "CustomPluginUA/1.0")
                    .header("Referer", "https://ref.example.test")
                    .build(),
            ).execute().close()

            client.newCall(
                Request.Builder()
                    .url(server.url("/default"))
                    .build(),
            ).execute().close()

            val customReq = requireNotNull(server.takeRequest(2, TimeUnit.SECONDS))
            assertEquals("CustomPluginUA/1.0", customReq.getHeader("User-Agent"))
            assertEquals("https://ref.example.test", customReq.getHeader("Referer"))
            assertNull(customReq.getHeader("X-Client"))

            val defaultReq = requireNotNull(server.takeRequest(2, TimeUnit.SECONDS))
            assertEquals("WeiloX/2.0.29 (Android)", defaultReq.getHeader("User-Agent"))
        }
    }

    @Test
    fun `plugin cover URL normalization collapses harmless CDN variations while preserving signed URLs and Subsonic keys`() {
        val pluginId = ServerId.forPlugin("cdn-plugin")
        val subsonicId = ServerId("srv-home")

        val kHttpParam = CoverArtworkKey(pluginId, "http://img.example.invalid/album/42.jpg?param=200y200", 400)
        val kHttpsImageView = CoverArtworkKey(pluginId, "https://img.example.invalid/album/42.jpg?imageView&thumbnail=400y400", 400)
        val kWidthHeight = CoverArtworkKey(pluginId, "http://img.example.invalid:80/album/42.jpg?w=600&h=600&size=large#frag", 400)
        val kBare = CoverArtworkKey(pluginId, "https://img.example.invalid/album/42.jpg", 400)

        assertEquals(kBare.stableCacheKey, kHttpParam.stableCacheKey)
        assertEquals(kBare.stableCacheKey, kHttpsImageView.stableCacheKey)
        assertEquals(kBare.stableCacheKey, kWidthHeight.stableCacheKey)
        assertEquals("cover:plugin:cdn-plugin:https://img.example.invalid/album/42.jpg:400", kBare.stableCacheKey)

        // Non-resize query params are preserved & canonically ordered while resize params are stripped.
        val kWithVersionA = CoverArtworkKey(pluginId, "http://img.example.invalid/a.jpg?b=2&param=300y300&a=1", 400)
        val kWithVersionB = CoverArtworkKey(pluginId, "https://img.example.invalid/a.jpg?a=1&w=500&b=2", 400)
        assertEquals(kWithVersionA.stableCacheKey, kWithVersionB.stableCacheKey)
        assertEquals("cover:plugin:cdn-plugin:https://img.example.invalid/a.jpg?a=1&b=2:400", kWithVersionA.stableCacheKey)

        // Signed / authenticated URLs MUST remain verbatim so signatures & scoped assets never collide.
        for (signedParam in listOf("token=abc", "sig=s1", "sign=s2", "expires=9999", "auth=k1", "key=k2", "policy=p1")) {
            val signedA = CoverArtworkKey(pluginId, "http://img.example.invalid/a.jpg?param=200y200&$signedParam", 400)
            val signedB = CoverArtworkKey(pluginId, "https://img.example.invalid/a.jpg?param=400y400&$signedParam", 400)
            assertNotEquals("Signed URL ($signedParam) must not collapse", signedA.stableCacheKey, signedB.stableCacheKey)
            assertTrue(signedA.stableCacheKey.contains(signedParam))
            assertTrue(signedA.stableCacheKey.contains("param=200y200"))
        }

        // Subsonic keys are completely untouched.
        val subsonicKey = CoverArtworkKey(subsonicId, "http://img.example.invalid/a.jpg?param=200y200", 400)
        assertEquals("cover:srv-home:http://img.example.invalid/a.jpg?param=200y200:400", subsonicKey.stableCacheKey)
    }

    @Test
    fun `normalized plugin cover URLs hit single disk entry across screens and source switches with zero extra HTTP`() = runTest {
        MockWebServer().use { cdnServer ->
            cdnServer.start()
            cdnServer.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Type", "image/png")
                    .setBody(Buffer().write(samplePng)),
            )

            val pluginId = ServerId.forPlugin("media-norm")
            val baseHttp = cdnServer.url("/art/cover-77.png").toString()
            val searchVariant = "$baseHttp?param=200y200"
            val homeVariant = "$baseHttp?imageView&thumbnail=400y400"
            val playlistVariant = "$baseHttp?w=500&h=500&size=500"
            val detailVariant = baseHttp

            val pluginClient = PluginOkHttpClientFactory.create(TEST_APP_VERSION_NAME)
            val urlProvider = object : CoverArtUrlProvider {
                override suspend fun buildCoverArtUrl(serverId: ServerId, coverArtId: String, sizePx: Int?): String =
                    coverArtId

                override suspend fun buildStreamUrl(
                    serverId: ServerId,
                    songId: String,
                    transcodeProfile: com.amplayer.navidrome.core.model.TranscodeProfile,
                    timeOffsetSec: Int?,
                    estimateContentLength: Boolean,
                ): String? = null
            }

            val diskDir = tempFolder.newFolder("norm_cover_disk")
            val cache = CoverArtworkCache.forDirectory(
                directory = diskDir,
                maxBytes = { 2L * 1024L * 1024L },
                defaultPluginClient = pluginClient,
            )

            // 1. Initial load from search variant performs 1 HTTP request and writes 1 disk artwork entry.
            val first = cache.load(
                key = CoverArtworkKey(pluginId, searchVariant, 400),
                client = pluginClient,
                urlProvider = urlProvider,
            )
            assertNotNull(first)
            assertArrayEquals(samplePng, first!!.bytes)
            assertEquals(1, cdnServer.requestCount)

            // 2. Home / playlist / detail variants hit memory with 0 network.
            for (variant in listOf(homeVariant, playlistVariant, detailVariant)) {
                val hit = cache.load(
                    key = CoverArtworkKey(pluginId, variant, 400),
                    client = pluginClient,
                    urlProvider = urlProvider,
                    allowNetwork = false,
                )
                assertNotNull("Expected memory hit for $variant", hit)
                assertTrue(hit!!.fromMemory)
                assertArrayEquals(samplePng, hit.bytes)
            }

            // 3. Cold CoverArtworkCache instance (simulating restart / source switch) hits the EXACT SAME disk entry!
            val restarted = CoverArtworkCache.forDirectory(
                directory = diskDir,
                maxBytes = { 2L * 1024L * 1024L },
                defaultPluginClient = pluginClient,
            )
            val diskHit = restarted.load(
                key = CoverArtworkKey(pluginId, playlistVariant, 400),
                client = pluginClient,
                urlProvider = urlProvider,
                allowNetwork = false,
            )
            assertNotNull(diskHit)
            assertTrue(diskHit!!.fromDisk)
            assertArrayEquals(samplePng, diskHit.bytes)
            assertEquals(1, cdnServer.requestCount)

            cache.close()
            restarted.close()
        }
    }

    @Test
    fun `cover cache tracks usage by server and clearForServer removes only the target server`() = runTest {
        MockWebServer().use { server ->
            server.start()
            val subsonicBytes = samplePng + byteArrayOf(1, 2, 3, 4)
            val pluginABytes = samplePng + ByteArray(64) { 7 }
            val pluginBBytes = samplePng + ByteArray(32) { 9 }
            server.enqueue(MockResponse().setResponseCode(200).setHeader("Content-Type", "image/png").setBody(Buffer().write(subsonicBytes)))
            server.enqueue(MockResponse().setResponseCode(200).setHeader("Content-Type", "image/png").setBody(Buffer().write(pluginABytes)))
            server.enqueue(MockResponse().setResponseCode(200).setHeader("Content-Type", "image/png").setBody(Buffer().write(pluginBBytes)))

            val subsonicId = ServerId("srv-nas")
            val pluginA = ServerId.forPlugin("alpha")
            val pluginB = ServerId.forPlugin("beta")
            val client = PluginOkHttpClientFactory.create(TEST_APP_VERSION_NAME)
            val urlProvider = object : CoverArtUrlProvider {
                override suspend fun buildCoverArtUrl(serverId: ServerId, coverArtId: String, sizePx: Int?): String =
                    server.url("/cover/$coverArtId").toString()

                override suspend fun buildStreamUrl(
                    serverId: ServerId,
                    songId: String,
                    transcodeProfile: com.amplayer.navidrome.core.model.TranscodeProfile,
                    timeOffsetSec: Int?,
                    estimateContentLength: Boolean,
                ): String? = null
            }

            val diskDir = tempFolder.newFolder("per_server_cover_disk")
            val cache = CoverArtworkCache.forDirectory(
                directory = diskDir,
                maxBytes = { 4L * 1024L * 1024L },
                defaultPluginClient = client,
            )

            val subsonicKey = CoverArtworkKey(subsonicId, "sub-1", 400)
            val pluginAKey = CoverArtworkKey(pluginA, "https://cdn.example.invalid/a.png?param=400y400", 400)
            val pluginBKey = CoverArtworkKey(pluginB, "https://cdn.example.invalid/b.png", 400)
            val pluginAAlbum = CoverArtworkAlbum(albumId = "alb-a", albumTitle = "Alpha Album", albumArtist = "Alpha Artist")

            assertArrayEquals(subsonicBytes, cache.load(subsonicKey, client, urlProvider)?.bytes)
            assertArrayEquals(pluginABytes, cache.load(pluginAKey, client, urlProvider, album = pluginAAlbum)?.bytes)
            assertArrayEquals(pluginBBytes, cache.load(pluginBKey, client, urlProvider)?.bytes)

            val usageBefore = cache.getUsageByServer()
            assertEquals(setOf(subsonicId, pluginA, pluginB), usageBefore.keys)
            assertTrue(usageBefore.getValue(subsonicId) > subsonicBytes.size.toLong())
            assertTrue(usageBefore.getValue(pluginA) > pluginABytes.size.toLong())
            assertTrue(usageBefore.getValue(pluginB) > pluginBBytes.size.toLong())

            // Clear ONLY plugin:alpha
            val expectedFreed = usageBefore.getValue(pluginA)
            val freed = cache.clearForServer(pluginA)
            assertTrue("Expected at least artwork + meta + album index freed", freed >= expectedFreed)

            val usageAfter = cache.getUsageByServer()
            assertFalse(usageAfter.containsKey(pluginA))
            assertEquals(usageBefore.getValue(subsonicId), usageAfter[subsonicId])
            assertEquals(usageBefore.getValue(pluginB), usageAfter[pluginB])

            // plugin:alpha is evicted from both memory and disk, while srv-nas & plugin:beta still hit with 0 network!
            assertNull(cache.load(pluginAKey, client, urlProvider, allowNetwork = false))
            assertArrayEquals(subsonicBytes, cache.load(subsonicKey, client, urlProvider, allowNetwork = false)?.bytes)
            assertArrayEquals(pluginBBytes, cache.load(pluginBKey, client, urlProvider, allowNetwork = false)?.bytes)
            assertEquals(3, server.requestCount)
            cache.close()
        }
    }

    @Test
    fun `PluginOkHttpClient strips Cookie Authorization and Proxy-Authorization on cross-host redirects while preserving same-origin`() {
        MockWebServer().use { originServer ->
            MockWebServer().use { otherServer ->
                originServer.start()
                otherServer.start()

                val client = PluginOkHttpClientFactory.create(TEST_APP_VERSION_NAME)

                // 1. Cross-origin redirects across all 301/302/303/307/308 status codes strip sensitive headers.
                for (redirectCode in listOf(301, 302, 303, 307, 308)) {
                    val targetUrl = otherServer.url("/cdn/asset-$redirectCode").toString()
                    originServer.enqueue(
                        MockResponse()
                            .setResponseCode(redirectCode)
                            .setHeader("Location", targetUrl),
                    )
                    otherServer.enqueue(MockResponse().setResponseCode(200).setBody("ok-$redirectCode"))

                    client.newCall(
                        Request.Builder()
                            .url(originServer.url("/start-$redirectCode"))
                            .header("Cookie", "SESSION=secret-cookie")
                            .header("Authorization", "Bearer secret-token")
                            .header("Proxy-Authorization", "Basic cHJveHk6c2VjcmV0")
                            .header("Referer", "https://ref.example.test/")
                            .header("User-Agent", "PluginAgent/1.0")
                            .build(),
                    ).execute().use { resp ->
                        assertEquals(200, resp.code)
                        assertEquals("ok-$redirectCode", resp.body.string())
                    }

                    val hop1 = requireNotNull(originServer.takeRequest(2, TimeUnit.SECONDS))
                    assertEquals("SESSION=secret-cookie", hop1.getHeader("Cookie"))
                    assertEquals("Bearer secret-token", hop1.getHeader("Authorization"))
                    assertEquals("Basic cHJveHk6c2VjcmV0", hop1.getHeader("Proxy-Authorization"))

                    val hop2 = requireNotNull(otherServer.takeRequest(2, TimeUnit.SECONDS))
                    assertNull("Cookie must be stripped on HTTP $redirectCode cross-origin redirect", hop2.getHeader("Cookie"))
                    assertNull("Authorization must be stripped on HTTP $redirectCode cross-origin redirect", hop2.getHeader("Authorization"))
                    assertNull("Proxy-Authorization must be stripped on HTTP $redirectCode cross-origin redirect", hop2.getHeader("Proxy-Authorization"))
                    assertEquals("https://ref.example.test/", hop2.getHeader("Referer"))
                    assertEquals("PluginAgent/1.0", hop2.getHeader("User-Agent"))
                }

                // 2. Same-origin redirect preserves Cookie / Authorization / Proxy-Authorization.
                originServer.enqueue(
                    MockResponse()
                        .setResponseCode(302)
                        .setHeader("Location", originServer.url("/same-origin-final").toString()),
                )
                originServer.enqueue(MockResponse().setResponseCode(200).setBody("same-ok"))

                client.newCall(
                    Request.Builder()
                        .url(originServer.url("/same-origin-start"))
                        .header("Cookie", "SESSION=keep-me")
                        .header("Authorization", "Bearer keep-token")
                        .header("Proxy-Authorization", "Basic a2VlcDp0b2tlbg==")
                        .build(),
                ).execute().use { resp ->
                    assertEquals(200, resp.code)
                    assertEquals("same-ok", resp.body.string())
                }
                val sameHop1 = requireNotNull(originServer.takeRequest(2, TimeUnit.SECONDS))
                val sameHop2 = requireNotNull(originServer.takeRequest(2, TimeUnit.SECONDS))
                assertEquals("SESSION=keep-me", sameHop1.getHeader("Cookie"))
                assertEquals("SESSION=keep-me", sameHop2.getHeader("Cookie"))
                assertEquals("Bearer keep-token", sameHop2.getHeader("Authorization"))
                assertEquals("Basic a2VlcDp0b2tlbg==", sameHop2.getHeader("Proxy-Authorization"))

                // 3. Bounce redirect (origin -> other -> origin) must keep credentials stripped once boundary crossed.
                originServer.enqueue(
                    MockResponse()
                        .setResponseCode(302)
                        .setHeader("Location", otherServer.url("/bounce-mid").toString()),
                )
                otherServer.enqueue(
                    MockResponse()
                        .setResponseCode(302)
                        .setHeader("Location", originServer.url("/bounce-end").toString()),
                )
                originServer.enqueue(MockResponse().setResponseCode(200).setBody("bounce-ok"))

                client.newCall(
                    Request.Builder()
                        .url(originServer.url("/bounce-start"))
                        .header("Cookie", "SESSION=no-bounce")
                        .header("Authorization", "Bearer no-bounce")
                        .build(),
                ).execute().use { resp ->
                    assertEquals(200, resp.code)
                    assertEquals("bounce-ok", resp.body.string())
                }
                requireNotNull(originServer.takeRequest(2, TimeUnit.SECONDS))
                val bounceMid = requireNotNull(otherServer.takeRequest(2, TimeUnit.SECONDS))
                val bounceEnd = requireNotNull(originServer.takeRequest(2, TimeUnit.SECONDS))
                assertNull(bounceMid.getHeader("Cookie"))
                assertNull(bounceMid.getHeader("Authorization"))
                assertNull(bounceEnd.getHeader("Cookie"))
                assertNull(bounceEnd.getHeader("Authorization"))
            }
        }
    }

    @Test
    fun `size-templated plugin cover URLs preserve original art separately while enabling thumbnail reuse`() = runTest {
        val pluginId = ServerId.forPlugin("size-tpl-plugin")

        // Normalization collapses query `{size}` / `%7Bsize%7D` / concrete resize variants and path casing.
        val tplQuery = CoverArtworkKey(pluginId, "https://img.example.invalid/album/88.jpg?param={size}y{size}", 640)
        val encodedTplQuery = CoverArtworkKey(pluginId, "http://img.example.invalid/album/88.jpg?param=%7Bsize%7Dy%7Bsize%7D", 640)
        val concreteQuery = CoverArtworkKey(pluginId, "https://img.example.invalid/album/88.jpg?param=400y400", 640)
        val customSizeParam = CoverArtworkKey(pluginId, "https://img.example.invalid/album/88.jpg?dim={size}", 640)
        val bareKey = CoverArtworkKey(pluginId, "https://img.example.invalid/album/88.jpg", 640)
        assertEquals(bareKey.stableCacheKey, tplQuery.stableCacheKey)
        assertEquals(bareKey.stableCacheKey, encodedTplQuery.stableCacheKey)
        assertEquals(bareKey.stableCacheKey, concreteQuery.stableCacheKey)
        assertEquals(bareKey.stableCacheKey, customSizeParam.stableCacheKey)

        val pathRaw = CoverArtworkKey(pluginId, "https://img.example.invalid/art/{size}/88.jpg", 640)
        val pathLower = CoverArtworkKey(pluginId, "http://img.example.invalid/art/%7bsize%7d/88.jpg", 640)
        val pathUpper = CoverArtworkKey(pluginId, "https://img.example.invalid/art/%7Bsize%7D/88.jpg", 640)
        assertEquals(pathUpper.stableCacheKey, pathRaw.stableCacheKey)
        assertEquals(pathUpper.stableCacheKey, pathLower.stableCacheKey)

        // Distinct requested sizes & original remain partitioned cleanly.
        val key240 = CoverArtworkKey(pluginId, "https://img.example.invalid/album/88.jpg?param={size}y{size}", 240)
        val key640 = CoverArtworkKey(pluginId, "https://img.example.invalid/album/88.jpg?param={size}y{size}", 640)
        val keyOriginal = CoverArtworkKey.original(pluginId, "https://img.example.invalid/album/88.jpg?param={size}y{size}")
        assertNotEquals(key240.stableCacheKey, key640.stableCacheKey)
        assertNotEquals(key640.stableCacheKey, keyOriginal.stableCacheKey)
        assertTrue(keyOriginal.stableCacheKey.endsWith(":original"))

        MockWebServer().use { cdnServer ->
            cdnServer.start()
            val bytes640 = samplePng + byteArrayOf(6, 4, 0)
            val bytesOrig = samplePng + byteArrayOf(9, 9, 9, 9, 9)
            cdnServer.enqueue(
                MockResponse().setResponseCode(200).setHeader("Content-Type", "image/png").setBody(Buffer().write(bytes640)),
            )
            cdnServer.enqueue(
                MockResponse().setResponseCode(200).setHeader("Content-Type", "image/png").setBody(Buffer().write(bytesOrig)),
            )

            val templateUrl = "${cdnServer.url("/art/cover-88.png")}?param={size}y{size}"
            val pluginClient = PluginOkHttpClientFactory.create(TEST_APP_VERSION_NAME)
            val resolver = object : ArtworkUrlResolver {
                override suspend fun resolveArtwork(
                    serverId: ServerId,
                    coverArtId: String,
                    sizePx: Int?,
                ): ResolvedArtworkMedia {
                    val url = if (sizePx == null) {
                        coverArtId.substringBefore("?") + "?full=1"
                    } else {
                        PluginCoverKeyNormalizer.substituteSizeTemplate(coverArtId, sizePx)
                    }
                    return ResolvedArtworkMedia(url = url)
                }
            }

            val prefsFile = tempFolder.newFile("size_tpl_servers.preferences_pb")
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
                artworkUrlResolver = resolver,
            )

            val diskDir = tempFolder.newFolder("size_tpl_disk")
            val cache = CoverArtworkCache.forDirectory(
                directory = diskDir,
                maxBytes = { 4L * 1024L * 1024L },
                defaultPluginClient = pluginClient,
            )
            val album = CoverArtworkAlbum(albumId = "alb-88", albumTitle = "Template Album", albumArtist = "Artist")

            // 1. Load 640px detail cover (substitutes `{size}` -> `640`).
            val loaded640 = cache.load(
                key = CoverArtworkKey(pluginId, templateUrl, 640),
                client = pluginClient,
                urlProvider = urlProvider,
                album = album,
            )
            assertArrayEquals(bytes640, loaded640?.bytes)
            assertEquals("640y640", cdnServer.takeRequest(2, TimeUnit.SECONDS)?.requestUrl?.queryParameter("param"))

            // 2. Smaller thumbnail (240px) reuses cached 640px artwork with ZERO extra HTTP.
            val reused240 = cache.load(
                key = CoverArtworkKey(pluginId, templateUrl, 240),
                client = pluginClient,
                urlProvider = urlProvider,
                cachedSizes = listOf(400, 640),
                allowNetwork = false,
                album = album,
            )
            assertArrayEquals(bytes640, reused240?.bytes)
            assertEquals(1, cdnServer.requestCount)

            // 3. Original request (sizePx == null) fetches full art separately and is NOT satisfied by 640px thumbnail.
            val loadedOrig = cache.load(
                key = CoverArtworkKey.original(pluginId, templateUrl),
                client = pluginClient,
                urlProvider = urlProvider,
                cachedSizes = listOf(240, 400, 640),
                album = album,
            )
            assertArrayEquals(bytesOrig, loadedOrig?.bytes)
            assertEquals("1", cdnServer.takeRequest(2, TimeUnit.SECONDS)?.requestUrl?.queryParameter("full"))
            assertEquals(2, cdnServer.requestCount)

            // 4. Re-fetching thumbnail or concrete variant NEVER overwrites original artwork.
            val concreteHit = cache.load(
                key = CoverArtworkKey(pluginId, "${cdnServer.url("/art/cover-88.png")}?param=400y400", 640),
                client = pluginClient,
                urlProvider = urlProvider,
                allowNetwork = false,
            )
            assertArrayEquals(bytes640, concreteHit?.bytes)
            val origStillIntact = cache.load(
                key = CoverArtworkKey.original(pluginId, templateUrl),
                client = pluginClient,
                urlProvider = urlProvider,
                allowNetwork = false,
            )
            assertArrayEquals(bytesOrig, origStillIntact?.bytes)

            // 5. Fallback direct URL provider (no ArtworkUrlResolver) also substitutes `{size}` / `%7Bsize%7D`.
            val directProvider = DefaultCoverArtUrlProvider(
                serverRepository = repo,
                endpointResolver = endpointResolver,
                certificateRegistry = registry,
                sharedOkHttpClient = pluginClient,
                artworkUrlResolver = null,
            )
            assertEquals(
                "https://img.example.invalid/art/320/88.jpg",
                directProvider.buildCoverArtUrl(pluginId, "https://img.example.invalid/art/{size}/88.jpg", 320),
            )
            assertEquals(
                "https://img.example.invalid/art/640/88.jpg",
                directProvider.buildCoverArtUrl(pluginId, "https://img.example.invalid/art/%7Bsize%7D/88.jpg", null),
            )
            cache.close()
        }
    }
}
