package com.amplayer.navidrome.core.pluginruntime.http

import com.amplayer.navidrome.core.pluginruntime.adapter.LxEnhancerAdapter
import com.amplayer.navidrome.core.pluginruntime.adapter.MusicFreePluginAdapter
import com.amplayer.navidrome.core.pluginruntime.auth.PluginAuthCoordinator
import com.amplayer.navidrome.core.pluginruntime.cache.PluginSnapshotCacheStore
import com.amplayer.navidrome.core.pluginruntime.manager.DefaultPluginManager
import com.amplayer.navidrome.core.pluginruntime.sandbox.InProcessQuickJsEngine
import com.amplayer.navidrome.core.pluginruntime.security.AesGcmJvmPluginSecretCipher
import com.amplayer.navidrome.core.pluginruntime.security.PluginCookieJarRegistry
import com.amplayer.navidrome.core.pluginruntime.security.PluginEncryptedFileStore
import com.amplayer.navidrome.core.pluginruntime.security.PluginEncryptedStorage
import com.amplayer.navidrome.core.pluginruntime.security.PluginUserVariablesStore
import java.io.File
import java.nio.file.Files
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class PluginReadOnlyHttpCacheTest {

    private lateinit var tempDir: File
    private lateinit var cacheRootDir: File
    private lateinit var server: MockWebServer
    private lateinit var cacheManager: PluginReadOnlyHttpCacheManager

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("plugin_http_cache_test").toFile()
        cacheRootDir = File(tempDir, "cache_root").apply { mkdirs() }
        cacheManager = PluginReadOnlyHttpCacheManager(cacheRootDir = cacheRootDir)
        server = MockWebServer()
    }

    @After
    fun tearDown() {
        runCatching { cacheManager.close() }
        runCatching { server.shutdown() }
        tempDir.deleteRecursively()
    }

    private fun newProxy(
        manager: PluginReadOnlyHttpCacheManager = cacheManager,
    ): OkHttpPluginHttpProxy {
        val store = PluginEncryptedFileStore(File(tempDir, "enc_store"), AesGcmJvmPluginSecretCipher())
        return OkHttpPluginHttpProxy(
            cookieJarRegistry = PluginCookieJarRegistry(store),
            allowLoopbackForTests = true,
            httpCacheManager = manager,
        )
    }

    @Test
    fun `GET with max-age serves second request from disk cache without hitting server`() = runBlocking {
        val hits = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val n = hits.incrementAndGet()
                return MockResponse()
                    .setResponseCode(200)
                    .addHeader("Content-Type", "application/json")
                    .addHeader("Cache-Control", "public, max-age=60")
                    .setBody("""{"album":"A","hit":$n}""")
            }
        }
        server.start()

        val proxy = newProxy()
        val url = server.url("/api/catalog/albums/42?pageToken=next_1").toString()

        val first = proxy.execute(
            PluginHttpRequest(pluginId = "p_alpha", accountScopeKey = "acct_1", url = url),
        )
        val second = proxy.execute(
            PluginHttpRequest(pluginId = "p_alpha", accountScopeKey = "acct_1", url = url),
        )

        assertEquals(200, first.status)
        assertEquals(200, second.status)
        assertEquals("""{"album":"A","hit":1}""", first.bodyText)
        assertEquals("""{"album":"A","hit":1}""", second.bodyText)
        assertEquals("2nd request must be served from disk cache", 1, hits.get())

        val expectedDir = File(
            File(File(cacheRootDir, PluginReadOnlyHttpCacheManager.CACHE_ROOT_DIR_NAME), PluginReadOnlyHttpCacheManager.sha256Hex("p_alpha")),
            PluginReadOnlyHttpCacheManager.sha256Hex("acct_1"),
        )
        assertTrue("Isolated SHA-256 scope directory must exist", expectedDir.isDirectory)

        val stats = cacheManager.stats()
        assertEquals(1, stats.hitCount)
        assertEquals(1, stats.networkCount)
        assertEquals(2, stats.requestCount)
        assertTrue("Disk cache bytesUsed should be > 0", stats.bytesUsed > 0L)
        assertTrue("totalBytes should match positive usage", cacheManager.totalBytes() > 0L)
    }

    @Test
    fun `GET with ETag sends If-None-Match and reuses 304 Not Modified`() = runBlocking {
        val observedIfNoneMatch = Collections.synchronizedList(mutableListOf<String?>())
        val hits = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                hits.incrementAndGet()
                val inm = request.getHeader("If-None-Match")
                observedIfNoneMatch.add(inm)
                return if (inm == "\"etag-v1\"") {
                    MockResponse().setResponseCode(304)
                } else {
                    MockResponse()
                        .setResponseCode(200)
                        .addHeader("Content-Type", "application/json")
                        .addHeader("ETag", "\"etag-v1\"")
                        .addHeader("Cache-Control", "no-cache")
                        .setBody("""{"playlist":"Favorites","version":1}""")
                }
            }
        }
        server.start()

        val proxy = newProxy()
        val url = server.url("/api/catalog/playlists/100").toString()

        val first = proxy.execute(PluginHttpRequest(pluginId = "p_etag", accountScopeKey = "acct_1", url = url))
        val second = proxy.execute(PluginHttpRequest(pluginId = "p_etag", accountScopeKey = "acct_1", url = url))

        assertEquals(200, first.status)
        assertEquals(200, second.status)
        assertEquals("""{"playlist":"Favorites","version":1}""", first.bodyText)
        assertEquals("""{"playlist":"Favorites","version":1}""", second.bodyText)
        assertEquals(2, hits.get())
        assertNull(observedIfNoneMatch[0])
        assertEquals("\"etag-v1\"", observedIfNoneMatch[1])
    }

    @Test
    fun `POST auth license scrobble mutation no-store opt-out and media streams strictly bypass cache`() = runBlocking {
        val hitsByKey = Collections.synchronizedMap(LinkedHashMap<String, AtomicInteger>())
        val observedInternalHeaders = Collections.synchronizedList(mutableListOf<String?>())
        val oversizedPayload = "x".repeat((PluginReadOnlyHttpCacheManager.MAX_CACHEABLE_RESPONSE_BYTES + 1024L).toInt())

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                val key = "${request.method} $path"
                val count = hitsByKey.computeIfAbsent(key) { AtomicInteger(0) }.incrementAndGet()
                observedInternalHeaders.add(request.getHeader("X-WeiloX-No-Cache"))
                observedInternalHeaders.add(request.getHeader("X-WeiloX-Cache"))
                return when {
                    path == "/api/resp-no-store" -> MockResponse()
                        .setResponseCode(200)
                        .addHeader("Cache-Control", "no-store")
                        .setBody("resp-$count")
                    path == "/api/audio-bytes" -> MockResponse()
                        .setResponseCode(200)
                        .addHeader("Content-Type", "audio/mpeg")
                        .addHeader("Cache-Control", "max-age=3600")
                        .setBody("audio-$count")
                    path == "/api/hls-manifest" -> MockResponse()
                        .setResponseCode(200)
                        .addHeader("Content-Type", "application/vnd.apple.mpegurl")
                        .addHeader("Cache-Control", "max-age=3600")
                        .setBody("#EXTM3U\n#$count")
                    path == "/api/octet-stream" -> MockResponse()
                        .setResponseCode(200)
                        .addHeader("Content-Type", "application/octet-stream")
                        .addHeader("Cache-Control", "max-age=3600")
                        .setBody("bin-$count")
                    path == "/api/set-cookie-catalog" -> MockResponse()
                        .setResponseCode(200)
                        .addHeader("Set-Cookie", "sid=abc$count; Path=/")
                        .addHeader("Cache-Control", "max-age=3600")
                        .setBody("cookie-$count")
                    path == "/api/oversized-fixed" -> MockResponse()
                        .setResponseCode(200)
                        .addHeader("Content-Type", "application/json")
                        .addHeader("Cache-Control", "max-age=3600")
                        .setBody("$count:$oversizedPayload")
                    path == "/api/oversized-chunked" -> MockResponse()
                        .setResponseCode(200)
                        .addHeader("Content-Type", "application/json")
                        .addHeader("Cache-Control", "max-age=3600")
                        .setChunkedBody("$count:$oversizedPayload", 64 * 1024)
                    else -> MockResponse()
                        .setResponseCode(200)
                        .addHeader("Content-Type", "application/json")
                        .addHeader("Cache-Control", "max-age=3600")
                        .setBody("hit-$count")
                }
            }
        }
        server.start()

        val proxy = newProxy()
        suspend fun assertBypassed(
            label: String,
            method: String = "GET",
            path: String,
            headers: Map<String, String> = emptyMap(),
            endpointTag: String? = null,
        ) {
            val url = server.url(path).toString()
            val req = PluginHttpRequest(
                pluginId = "p_bypass",
                accountScopeKey = "acct_1",
                method = method,
                url = url,
                headers = headers,
                bodyText = if (method in setOf("POST", "PUT", "PATCH")) "{}" else null,
                endpointTag = endpointTag,
            )
            val r1 = proxy.execute(req)
            val r2 = proxy.execute(req)
            assertEquals("$label status1", 200, r1.status)
            assertEquals("$label status2", 200, r2.status)
            assertEquals("$label must hit server twice (bypass cache)", 2, hitsByKey["$method $path"]?.get())
        }

        // Write HTTP methods
        assertBypassed("POST", method = "POST", path = "/api/catalog/item")
        assertBypassed("PUT", method = "PUT", path = "/api/catalog/item")
        assertBypassed("DELETE", method = "DELETE", path = "/api/catalog/item")
        assertBypassed("PATCH", method = "PATCH", path = "/api/catalog/item")

        // Auth / DRM / Scrobble / Mutation endpoints
        assertBypassed("auth", path = "/api/auth/status")
        assertBypassed("login", path = "/api/v1/login")
        assertBypassed("oauth token", path = "/oauth/token")
        assertBypassed("session", path = "/api/session/check")
        assertBypassed("cookie", path = "/api/cookie/refresh")
        assertBypassed("widevine license", path = "/drm/widevine/license")
        assertBypassed("fairplay", path = "/api/fairplay/ckc")
        assertBypassed("scrobble", path = "/rest/scrobble.view?id=1")
        assertBypassed("playhistory", path = "/api/play_history/recent")
        assertBypassed("report", path = "/api/report/playback")
        assertBypassed("mutation action", path = "/api/item?action=delete&id=1")
        assertBypassed("endpointTag drm", path = "/api/v1/generic", endpointTag = "acquireDrmLicense")

        // Media extensions
        assertBypassed("m3u8 path", path = "/cdn/master.m3u8")
        assertBypassed("m4s path", path = "/cdn/seg01.m4s")
        assertBypassed("flac path", path = "/cdn/track.flac")
        assertBypassed("mp3 path", path = "/cdn/track.mp3")

        // Cache-Control no-store and explicit opt-out headers
        assertBypassed("req no-store", path = "/api/catalog/nostore-req", headers = mapOf("Cache-Control" to "no-store"))
        assertBypassed("resp no-store", path = "/api/resp-no-store")
        assertBypassed("X-WeiloX-No-Cache", path = "/api/catalog/optout1", headers = mapOf("X-WeiloX-No-Cache" to "true"))
        assertBypassed("X-WeiloX-Cache bypass", path = "/api/catalog/optout2", headers = mapOf("X-WeiloX-Cache" to "bypass"))
        assertTrue("Internal cache opt-out headers must never leak to wire", observedInternalHeaders.all { it == null })

        // Response-side Content-Type, Set-Cookie, and > 2 MiB guards
        assertBypassed("audio/mpeg response", path = "/api/audio-bytes")
        assertBypassed("hls mime response", path = "/api/hls-manifest")
        assertBypassed("octet-stream response", path = "/api/octet-stream")
        assertBypassed("Set-Cookie response", path = "/api/set-cookie-catalog")
        assertBypassed("oversized fixed >2MiB", path = "/api/oversized-fixed")
        assertBypassed("oversized chunked >2MiB", path = "/api/oversized-chunked")
    }

    @Test
    fun `isolates cache completely across plugins, accounts, and anonymous requests`() = runBlocking {
        val hits = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val n = hits.incrementAndGet()
                val marker = request.getHeader("X-Caller") ?: "none"
                return MockResponse()
                    .setResponseCode(200)
                    .addHeader("Content-Type", "application/json")
                    .addHeader("Cache-Control", "private, max-age=120")
                    .setBody("""{"marker":"$marker","hit":$n}""")
            }
        }
        server.start()

        val proxy = newProxy()
        val url = server.url("/api/catalog/personalized").toString()

        val a1 = proxy.execute(PluginHttpRequest(pluginId = "plugin_a", accountScopeKey = "acct_1", url = url, headers = mapOf("X-Caller" to "A1")))
        val a2 = proxy.execute(PluginHttpRequest(pluginId = "plugin_a", accountScopeKey = "acct_2", url = url, headers = mapOf("X-Caller" to "A2")))
        val b1 = proxy.execute(PluginHttpRequest(pluginId = "plugin_b", accountScopeKey = "acct_1", url = url, headers = mapOf("X-Caller" to "B1")))
        val a1Anon = proxy.execute(PluginHttpRequest(pluginId = "plugin_a", accountScopeKey = "acct_1", url = url, sendCookies = false, headers = mapOf("X-Caller" to "ANON")))

        assertEquals(4, hits.get())
        assertEquals("""{"marker":"A1","hit":1}""", a1.bodyText)
        assertEquals("""{"marker":"A2","hit":2}""", a2.bodyText)
        assertEquals("""{"marker":"B1","hit":3}""", b1.bodyText)
        assertEquals("""{"marker":"ANON","hit":4}""", a1Anon.bodyText)

        // Repeating each hits its own isolated cache without leaking across boundaries.
        assertEquals(a1.bodyText, proxy.execute(PluginHttpRequest(pluginId = "plugin_a", accountScopeKey = "acct_1", url = url, headers = mapOf("X-Caller" to "A1"))).bodyText)
        assertEquals(a2.bodyText, proxy.execute(PluginHttpRequest(pluginId = "plugin_a", accountScopeKey = "acct_2", url = url, headers = mapOf("X-Caller" to "A2"))).bodyText)
        assertEquals(b1.bodyText, proxy.execute(PluginHttpRequest(pluginId = "plugin_b", accountScopeKey = "acct_1", url = url, headers = mapOf("X-Caller" to "B1"))).bodyText)
        assertEquals(a1Anon.bodyText, proxy.execute(PluginHttpRequest(pluginId = "plugin_a", accountScopeKey = "acct_1", url = url, sendCookies = false, headers = mapOf("X-Caller" to "ANON"))).bodyText)
        assertEquals("All four isolated buckets must hit cache on repeat", 4, hits.get())
    }

    @Test
    fun `clearScope clearPlugin clearAll wipe disk files and force fresh fetch`() = runBlocking {
        val hits = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val n = hits.incrementAndGet()
                return MockResponse()
                    .setResponseCode(200)
                    .addHeader("Cache-Control", "max-age=120")
                    .setBody("v$n")
            }
        }
        server.start()

        val proxy = newProxy()
        val url = server.url("/api/catalog/home").toString()

        // Seed 3 scopes: (A, 1), (A, 2), (B, 1)
        assertEquals("v1", proxy.execute(PluginHttpRequest(pluginId = "pA", accountScopeKey = "u1", url = url)).bodyText)
        assertEquals("v2", proxy.execute(PluginHttpRequest(pluginId = "pA", accountScopeKey = "u2", url = url)).bodyText)
        assertEquals("v3", proxy.execute(PluginHttpRequest(pluginId = "pB", accountScopeKey = "u1", url = url)).bodyText)
        assertEquals(3, hits.get())

        // clearScope(pA, u1) wipes only (pA, u1)
        val freedScope = cacheManager.clearScope("pA", "u1")
        assertTrue(freedScope > 0L)
        assertFalse(cacheManager.scopeDirectoryFor("pA", "u1").exists())
        assertTrue(cacheManager.scopeDirectoryFor("pA", "u2").exists())
        assertTrue(cacheManager.scopeDirectoryFor("pB", "u1").exists())

        assertEquals("v4", proxy.execute(PluginHttpRequest(pluginId = "pA", accountScopeKey = "u1", url = url)).bodyText)
        assertEquals("v2", proxy.execute(PluginHttpRequest(pluginId = "pA", accountScopeKey = "u2", url = url)).bodyText)
        assertEquals("v3", proxy.execute(PluginHttpRequest(pluginId = "pB", accountScopeKey = "u1", url = url)).bodyText)
        assertEquals(4, hits.get())

        // clearPlugin(pA) wipes all scopes of pA while leaving pB intact
        val freedPlugin = cacheManager.clearPlugin("pA")
        assertTrue(freedPlugin > 0L)
        assertFalse(cacheManager.pluginDirectoryFor("pA").exists())
        assertTrue(cacheManager.pluginDirectoryFor("pB").exists())

        assertEquals("v5", proxy.execute(PluginHttpRequest(pluginId = "pA", accountScopeKey = "u2", url = url)).bodyText)
        assertEquals("v3", proxy.execute(PluginHttpRequest(pluginId = "pB", accountScopeKey = "u1", url = url)).bodyText)
        assertEquals(5, hits.get())

        // clearAll() wipes everything and resets stats
        val freedAll = cacheManager.clearAll()
        assertTrue(freedAll > 0L)
        assertEquals(0L, cacheManager.totalBytes())
        assertEquals(0, cacheManager.stats().openScopeCount)
        assertEquals("v6", proxy.execute(PluginHttpRequest(pluginId = "pB", accountScopeKey = "u1", url = url)).bodyText)
        assertEquals(6, hits.get())
    }

    @Test
    fun `enforces maxOpenCaches LRU bound and global maxTotalBytes disk cap`() = runBlocking {
        val payload = "A".repeat(12 * 1024) // 12 KiB per entry
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse()
                    .setResponseCode(200)
                    .addHeader("Cache-Control", "max-age=300")
                    .setBody(payload)
        }
        server.start()

        val boundedManager = PluginReadOnlyHttpCacheManager(
            cacheRootDir = File(tempDir, "bounded_root"),
            maxBytesPerScope = 64 * 1024L,
            maxTotalBytes = 40 * 1024L,
            maxOpenCaches = 2,
        )
        try {
            val proxy = newProxy(manager = boundedManager)
            val url = server.url("/api/catalog/list").toString()

            for (idx in 1..5) {
                val resp = proxy.execute(PluginHttpRequest(pluginId = "p_$idx", accountScopeKey = "u1", url = url))
                assertEquals(200, resp.status)
                Thread.sleep(15L) // Ensure distinct directory mtimes for LRU disk eviction
            }

            val stats = boundedManager.stats()
            assertTrue("Open cache handles must stay <= maxOpenCaches (2), observed ${stats.openScopeCount}", stats.openScopeCount <= 2)
            assertTrue("Global disk bytes (${stats.bytesUsed}) must stay bounded near cap", stats.bytesUsed <= 40 * 1024L + 16 * 1024L)
        } finally {
            boundedManager.close()
        }
    }

    @Test
    fun `DefaultPluginManager lifecycle hooks clear HTTP cache on logout clearSnapshotCache and uninstall`() = runBlocking {
        val hits = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val n = hits.incrementAndGet()
                return MockResponse()
                    .setResponseCode(200)
                    .addHeader("Content-Type", "application/json")
                    .addHeader("Cache-Control", "max-age=300")
                    .setBody("""{"v":$n}""")
            }
        }
        server.start()

        val fileStore = PluginEncryptedFileStore(File(tempDir, "mgr_store"), AesGcmJvmPluginSecretCipher())
        val cookieRegistry = PluginCookieJarRegistry(fileStore)
        val userVarsStore = PluginUserVariablesStore(fileStore)
        val encryptedStorage = PluginEncryptedStorage(fileStore)
        val snapshotStore = PluginSnapshotCacheStore(File(tempDir, "mgr_snapshots"))
        val httpProxy = OkHttpPluginHttpProxy(
            cookieJarRegistry = cookieRegistry,
            allowLoopbackForTests = true,
            httpCacheManager = cacheManager,
        )
        val jsEngine = InProcessQuickJsEngine(httpProxy = httpProxy)
        val mfAdapter = MusicFreePluginAdapter(jsEngine = jsEngine, encryptedStorage = encryptedStorage, httpProxy = httpProxy)
        val lxAdapter = LxEnhancerAdapter(jsEngine = jsEngine, encryptedStorage = encryptedStorage)
        val authCoordinator = PluginAuthCoordinator(
            adapter = mfAdapter,
            fileStore = fileStore,
            cookieJarRegistry = cookieRegistry,
            userVariablesStore = userVarsStore,
        )
        val manager = DefaultPluginManager(
            fileStore = fileStore,
            jsEngine = jsEngine,
            httpProxy = httpProxy,
            musicFreeAdapter = mfAdapter,
            lxEnhancerAdapter = lxAdapter,
            authCoordinator = authCoordinator,
            snapshotCacheStore = snapshotStore,
            encryptedStorage = encryptedStorage,
            httpCacheManager = cacheManager,
        )

        val script = """
            module.exports = {
              platform: "CacheLifecycleDemo",
              version: "1.0.0",
              auth: {
                webAuth: {
                  loginUrl: "https://example.test/login",
                  cookieDomains: ["example.test"],
                  requiredCookies: ["sid"]
                }
              },
              async search() { return { isEnd: true, data: [] }; }
            };
        """.trimIndent()
        val preview = manager.previewPluginFromSource(script).getOrThrow()
        val installed = manager.confirmInstallPlugin(preview).getOrThrow().plugin
        val url = server.url("/api/catalog/discover").toString()

        // 1. Seed HTTP cache via proxy (without explicit accountScopeKey -> resolves active scope from DefaultPluginManager!)
        assertEquals("""{"v":1}""", httpProxy.execute(PluginHttpRequest(pluginId = installed.pluginId, url = url)).bodyText)
        assertEquals("""{"v":1}""", httpProxy.execute(PluginHttpRequest(pluginId = installed.pluginId, url = url)).bodyText)
        assertEquals(1, hits.get())
        assertTrue(cacheManager.pluginDirectoryFor(installed.pluginId).exists())

        // 2. Logout wipes HTTP cache for the plugin
        manager.logoutPlugin(installed.pluginId).getOrThrow()
        assertFalse("Logout must clear plugin HTTP cache dir", cacheManager.pluginDirectoryFor(installed.pluginId).exists())
        assertEquals("""{"v":2}""", httpProxy.execute(PluginHttpRequest(pluginId = installed.pluginId, url = url)).bodyText)
        assertEquals(2, hits.get())

        // 3. clearSnapshotCache(serverId) also clears plugin HTTP cache
        val freed = manager.clearSnapshotCache(installed.serverId)
        assertTrue("clearSnapshotCache must include freed HTTP cache bytes", freed > 0L)
        assertFalse(cacheManager.pluginDirectoryFor(installed.pluginId).exists())
        assertEquals("""{"v":3}""", httpProxy.execute(PluginHttpRequest(pluginId = installed.pluginId, url = url)).bodyText)
        assertEquals(3, hits.get())

        // 4. Uninstall wipes plugin HTTP cache
        manager.uninstallPlugin(installed.pluginId).getOrThrow()
        assertFalse("Uninstall must clear plugin HTTP cache dir", cacheManager.pluginDirectoryFor(installed.pluginId).exists())
    }
}
