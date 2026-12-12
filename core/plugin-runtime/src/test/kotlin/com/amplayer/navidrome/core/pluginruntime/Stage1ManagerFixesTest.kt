package com.amplayer.navidrome.core.pluginruntime

import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Podcast
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.pluginruntime.adapter.LxEnhancerAdapter
import com.amplayer.navidrome.core.pluginruntime.adapter.MusicFreePluginAdapter
import com.amplayer.navidrome.core.pluginruntime.auth.PluginAuthCoordinator
import com.amplayer.navidrome.core.pluginruntime.cache.PluginSnapshotCacheStore
import com.amplayer.navidrome.core.pluginruntime.http.OkHttpPluginHttpProxy
import com.amplayer.navidrome.core.pluginruntime.manager.DefaultPluginManager
import com.amplayer.navidrome.core.pluginruntime.sandbox.InProcessQuickJsEngine
import com.amplayer.navidrome.core.pluginruntime.security.AesGcmJvmPluginSecretCipher
import com.amplayer.navidrome.core.pluginruntime.security.PluginCookieJarRegistry
import com.amplayer.navidrome.core.pluginruntime.security.PluginEncryptedFileStore
import com.amplayer.navidrome.core.pluginruntime.security.PluginEncryptedStorage
import com.amplayer.navidrome.core.pluginruntime.security.PluginUserVariablesStore
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.source.HostAccessDecision
import com.amplayer.navidrome.core.source.PluginHomeShelfFeed
import com.amplayer.navidrome.core.source.PluginHomeShelfSection
import com.amplayer.navidrome.core.source.PluginShelfItem
import com.amplayer.navidrome.core.source.PluginUninstallCleanupListener
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class Stage1ManagerFixesTest {

    private lateinit var server: MockWebServer
    private lateinit var filesRootDir: File
    private lateinit var cacheRootDir: File
    private lateinit var cipher: AesGcmJvmPluginSecretCipher
    private lateinit var fileStore: PluginEncryptedFileStore
    private lateinit var cookieRegistry: PluginCookieJarRegistry
    private lateinit var varsStore: PluginUserVariablesStore
    private lateinit var encryptedStorage: PluginEncryptedStorage
    private lateinit var httpProxy: OkHttpPluginHttpProxy
    private lateinit var engine: InProcessQuickJsEngine
    private lateinit var mfAdapter: MusicFreePluginAdapter
    private lateinit var lxAdapter: LxEnhancerAdapter
    private lateinit var authCoordinator: PluginAuthCoordinator
    private lateinit var snapshotStore: PluginSnapshotCacheStore
    private lateinit var manager: DefaultPluginManager

    private val nowMs = AtomicLong(1_775_000_000_000L)
    private val streamHttpHits = AtomicInteger(0)
    private val lyricsHttpHits = AtomicInteger(0)
    private val authEndpointOnline = AtomicBoolean(true)
    private val lastInstallerCookieHeader = AtomicInteger(0)
    private var oversizedJsPayload: String = ""
    private var validRemoteJsPayload: String = ""

    @Before
    fun setUp() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.requestUrl?.encodedPath.orEmpty()
                return when {
                    path == "/api/stream" -> {
                        val hit = streamHttpHits.incrementAndGet()
                        Thread.sleep(120L)
                        val preview = request.requestUrl?.queryParameter("preview") == "1"
                        MockResponse()
                            .setResponseCode(200)
                            .setHeader("Content-Type", "application/json")
                            .setBody(
                                """{"url":"https://cdn.music.example/track-$hit.flac","isPreview":$preview,"expiresInSec":300}""",
                            )
                    }
                    path == "/api/lyric" -> {
                        val hit = lyricsHttpHits.incrementAndGet()
                        Thread.sleep(120L)
                        MockResponse()
                            .setResponseCode(200)
                            .setHeader("Content-Type", "application/json")
                            .setBody("""{"rawLrc":"[00:00.00]Line $hit"}""")
                    }
                    path == "/api/auth" -> {
                        if (authEndpointOnline.get()) {
                            MockResponse()
                                .setResponseCode(200)
                                .setHeader("Content-Type", "application/json")
                                .setBody("""{"loggedIn":true,"account":{"id":"uid_777","nickname":"Alice"}}""")
                        } else {
                            MockResponse().setResponseCode(503).setBody("offline")
                        }
                    }
                    path == "/plugins/valid.js" -> {
                        if (!request.getHeader("Cookie").isNullOrBlank()) {
                            lastInstallerCookieHeader.incrementAndGet()
                        }
                        MockResponse()
                            .setResponseCode(200)
                            .addHeader("Set-Cookie", "INSTALLER_TRACKING=must_not_persist; Path=/")
                            .setBody(validRemoteJsPayload)
                    }
                    path == "/plugins/huge.js" -> {
                        MockResponse()
                            .setResponseCode(200)
                            .setBody(oversizedJsPayload)
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()

        filesRootDir = Files.createTempDirectory("stage1_mgr_files").toFile()
        cacheRootDir = Files.createTempDirectory("stage1_mgr_cache").toFile()
        cipher = AesGcmJvmPluginSecretCipher()
        fileStore = PluginEncryptedFileStore(filesRootDir, cipher)
        cookieRegistry = PluginCookieJarRegistry(fileStore, clockMs = nowMs::get)
        varsStore = PluginUserVariablesStore(fileStore)
        encryptedStorage = PluginEncryptedStorage(fileStore)
        httpProxy = OkHttpPluginHttpProxy(cookieRegistry, allowLoopbackForTests = true)
        engine = InProcessQuickJsEngine(httpProxy)
        mfAdapter = MusicFreePluginAdapter(
            jsEngine = engine,
            clockMs = nowMs::get,
            encryptedStorage = encryptedStorage,
            hostVersionProvider = { "2.0.35" },
        )
        lxAdapter = LxEnhancerAdapter(
            jsEngine = engine,
            clockMs = nowMs::get,
            encryptedStorage = encryptedStorage,
        )
        authCoordinator = PluginAuthCoordinator(
            adapter = mfAdapter,
            fileStore = fileStore,
            cookieJarRegistry = cookieRegistry,
            userVariablesStore = varsStore,
            clockMs = nowMs::get,
        )
        snapshotStore = PluginSnapshotCacheStore(
            rootDir = File(cacheRootDir, PluginSnapshotCacheStore.SNAPSHOT_DIR_NAME),
            clockMs = nowMs::get,
        )
        manager = DefaultPluginManager(
            fileStore = fileStore,
            jsEngine = engine,
            httpProxy = httpProxy,
            musicFreeAdapter = mfAdapter,
            lxEnhancerAdapter = lxAdapter,
            authCoordinator = authCoordinator,
            snapshotCacheStore = snapshotStore,
            encryptedStorage = encryptedStorage,
            clockMs = nowMs::get,
        )
    }

    @After
    fun tearDown() {
        engine.close()
        server.shutdown()
        filesRootDir.deleteRecursively()
        cacheRootDir.deleteRecursively()
    }

    @Test
    fun `single-flight deduplicates concurrent resolveStream and fetchRawLyrics and gates streamCache on allowUrlCache`() = runBlocking {
        val baseUrl = server.url("").toString().trimEnd('/')

        // 1. Default `no-store` plugin: concurrent callers share 1 flight, but result is NOT cached across sequential calls.
        val noStoreScript = """
            const axios = require("axios");
            module.exports = {
              platform: "NoStore SingleFlight",
              version: "1.0.0",
              async getMediaSource(item, quality) {
                const isPrev = item.id === "preview_song" ? "1" : "0";
                const resp = await axios.get("$baseUrl/api/stream?preview=" + isPrev);
                return resp.data;
              },
              async getLyric(item) {
                const resp = await axios.get("$baseUrl/api/lyric");
                return resp.data;
              }
            };
        """.trimIndent()
        val noStorePlugin = manager.confirmInstallPlugin(
            manager.previewPluginFromSource(noStoreScript).getOrThrow(),
        ).getOrThrow().plugin
        val song = Song(
            id = "song_sf_1",
            serverId = noStorePlugin.serverId,
            title = "Concurrent Track",
            displayArtist = "Artist",
        )

        val concurrentStreams = coroutineScope {
            (1..10).map {
                async(Dispatchers.Default) {
                    manager.resolveStream(song, AudioQualityTier.LOSSLESS, forceRefresh = false)
                }
            }.awaitAll()
        }
        assertEquals("10 concurrent resolveStream callers must coalesce into 1 flight", 1, streamHttpHits.get())
        assertTrue(concurrentStreams.all { it?.uri == "https://cdn.music.example/track-1.flac" })

        val concurrentLyrics = coroutineScope {
            (1..10).map {
                async(Dispatchers.Default) {
                    manager.fetchRawLyrics(song)
                }
            }.awaitAll()
        }
        assertEquals("10 concurrent fetchRawLyrics callers must coalesce into 1 flight", 1, lyricsHttpHits.get())
        assertTrue(concurrentLyrics.all { it?.rawLrc == "[00:00.00]Line 1" })

        // Sequential call on NO_STORE plugin must NOT serve stale URL from streamCache!
        val secondNoStore = manager.resolveStream(song, AudioQualityTier.LOSSLESS, forceRefresh = false)
        assertEquals(2, streamHttpHits.get())
        assertEquals("https://cdn.music.example/track-2.flac", secondNoStore?.uri)

        // 2. Top-level `cacheControl: "cache"` plugin: caches non-preview URLs, refuses to cache `isPreview == true`.
        val cacheableScript = """
            const axios = require("axios");
            module.exports = {
              platform: "Cacheable Stream Plugin",
              version: "1.0.0",
              cacheControl: "cache",
              async getMediaSource(item) {
                const isPrev = item.id === "preview_song" ? "1" : "0";
                const resp = await axios.get("$baseUrl/api/stream?preview=" + isPrev);
                return resp.data;
              }
            };
        """.trimIndent()
        val cachePlugin = manager.confirmInstallPlugin(
            manager.previewPluginFromSource(cacheableScript).getOrThrow(),
        ).getOrThrow().plugin

        streamHttpHits.set(0)
        val cacheableSong = Song(
            id = "full_song",
            serverId = cachePlugin.serverId,
            title = "Full Song",
            displayArtist = "Artist",
        )
        val firstCached = manager.resolveStream(cacheableSong, AudioQualityTier.STANDARD, forceRefresh = false)
        val secondCached = manager.resolveStream(cacheableSong, AudioQualityTier.STANDARD, forceRefresh = false)
        assertEquals("cacheControl: 'cache' non-preview URL must hit streamCache", 1, streamHttpHits.get())
        assertEquals(firstCached?.uri, secondCached?.uri)

        val previewSong = cacheableSong.copy(id = "preview_song")
        manager.resolveStream(previewSong, AudioQualityTier.STANDARD, forceRefresh = false)
        manager.resolveStream(previewSong, AudioQualityTier.STANDARD, forceRefresh = false)
        assertEquals("Preview streams must never enter streamCache even with cacheControl: 'cache'", 3, streamHttpHits.get())
    }

    @Test
    fun `installer disables cookies and enforces 2 MiB limit on remote single-file JS`() = runBlocking {
        // Seed `_installer` cookie jar to prove `_installer` neither sends nor saves cookies.
        cookieRegistry.cookieJarFor("_installer").importCookies(
            cookiesByDomain = mapOf(server.hostName to mapOf("PREEXISTING" to "leak")),
            rawCookieHeader = null,
            defaultDomains = listOf(server.hostName),
        )
        validRemoteJsPayload = """
            module.exports = {
              platform: "Remote Clean Plugin",
              version: "1.0.0",
              networkPolicy: {
                allowedHosts: ["api.remote-clean.example"]
              },
              async search() { return { isEnd: true, data: [] }; }
            };
        """.trimIndent()

        val preview = manager.previewPluginFromUrl(server.url("/plugins/valid.js").toString()).getOrThrow()
        assertEquals("Remote Clean Plugin", preview.name)
        assertEquals("Installer request must not send cookies", 0, lastInstallerCookieHeader.get())
        assertFalse(
            "Installer response Set-Cookie must not be persisted",
            cookieRegistry.cookieJarFor("_installer").snapshotCookieMap().containsKey("INSTALLER_TRACKING"),
        )

        // Verify PluginOutboundUrlGuard implementation on DefaultPluginManager reflects installed networkPolicy lock-free.
        val installed = manager.confirmInstallPlugin(preview).getOrThrow().plugin
        assertEquals(
            HostAccessDecision.ALLOWED,
            manager.checkUrlAccess(installed.serverId, "https", "api.remote-clean.example", 443),
        )
        assertEquals(
            HostAccessDecision.BLOCKED_NOT_IN_ALLOWLIST,
            manager.checkUrlAccess(installed.serverId, "https", "other.example", 443),
        )

        // > 2 MiB single-file .js download must fail before inspectScript.
        val padding = "x".repeat(2 * 1024 * 1024 + 128)
        oversizedJsPayload = """module.exports = { platform: "TooBig", pad: "$padding" };"""
        val hugeResult = manager.previewPluginFromUrl(server.url("/plugins/huge.js").toString())
        assertTrue("Remote single-file JS > 2 MiB must be rejected", hugeResult.isFailure)
        assertTrue(hugeResult.exceptionOrNull()?.message.orEmpty().contains("2 MiB"))
    }

    @Test
    fun `scopes enhancer requestHeaders templates to enhancer credentials and merges enhancer qualities`() = runBlocking {
        val primaryScript = """
            module.exports = {
              platform: "Primary Source",
              version: "1.0.0",
              userVariables: [{ key: "apiKey", name: "Primary API Key" }],
              networkPolicy: { allowedHosts: ["cdn.music.example"] },
              requestHeaders: [
                {
                  hosts: ["cdn.music.example"],
                  kinds: ["audio"],
                  headers: { "X-Primary-Var": "{var:apiKey}" }
                }
              ],
              async getMediaSource(item) {
                return { url: "https://cdn.music.example/primary.mp3" };
              },
              async getAvailableQualities(item) {
                return ["standard", "high"];
              }
            };
        """.trimIndent()

        // LX enhancer declaring supported qualities (`flac`, `flac24bit`) for source `wy` and its own requestHeaders!
        val lxEnhancerScript = """
            /*!
             * @name Demo LX Enhancer
             * @description High quality resolver
             * @version 1.0.0
             */
            const { EVENT_NAMES, on, send } = globalThis.lx;
            on(EVENT_NAMES.request, ({ source, action, info }) => {
              if (action === "musicUrl") {
                return Promise.resolve("https://cdn.music.example/enhanced.flac");
              }
              return Promise.reject(new Error("unsupported"));
            });
            send(EVENT_NAMES.inited, {
              openDevTools: false,
              sources: {
                wy: {
                  name: "WY",
                  type: "music",
                  actions: ["musicUrl"],
                  qualitys: ["128k", "320k", "flac", "flac24bit"]
                }
              }
            });
        """.trimIndent()

        val primaryPreview = manager.previewPluginFromSource(primaryScript).getOrThrow()
        val primary = manager.confirmInstallPlugin(primaryPreview).getOrThrow().plugin

        val lxPreview = manager.previewPluginFromSource(lxEnhancerScript).getOrThrow().copy(
            requestHeaders = listOf(
                com.amplayer.navidrome.core.source.PluginRequestHeaderRule(
                    hosts = listOf("cdn.music.example"),
                    kinds = setOf(com.amplayer.navidrome.core.source.PluginRequestHeaderKind.AUDIO),
                    headers = mapOf(
                        "X-Enhancer-Var" to "Bearer {var:apiKey}",
                        "X-Enhancer-Storage" to "Tok-{storage:dynToken}",
                    ),
                ),
            ),
        )
        val enhancer = manager.confirmInstallPlugin(lxPreview).getOrThrow().plugin

        // Distinct secrets for primary vs enhancer!
        manager.saveUserVariables(primary.pluginId, mapOf("apiKey" to "PRIMARY_SECRET")).getOrThrow()
        varsStore.saveVariables(enhancer.pluginId, mapOf("apiKey" to "ENHANCER_OWN_SECRET"))
        encryptedStorage.applyPatchJson(primary.pluginId, """{"set":{"dynToken":"WRONG_PRIMARY_STORAGE"}}""")
        encryptedStorage.applyPatchJson(enhancer.pluginId, """{"set":{"dynToken":"ENHANCER_OWN_STORAGE"}}""")

        manager.attachEnhancer(primary.pluginId, enhancer.pluginId).getOrThrow()

        val musicSong = Song(
            id = "trk_lx_1",
            serverId = primary.serverId,
            title = "Enhanced Song",
            displayArtist = "Artist",
            sourcePayloadJson = """{"id":"trk_lx_1","lxSource":"wy"}""",
        )
        val resolved = manager.resolveStream(musicSong, AudioQualityTier.HI_RES, forceRefresh = true)
        assertNotNull(resolved)
        assertEquals("https://cdn.music.example/enhanced.flac", resolved!!.uri)
        assertEquals("PRIMARY_SECRET", resolved.headers["X-Primary-Var"])
        assertEquals("Bearer ENHANCER_OWN_SECRET", resolved.headers["X-Enhancer-Var"])
        assertEquals("Tok-ENHANCER_OWN_STORAGE", resolved.headers["X-Enhancer-Storage"])

        // getAvailableQualities merges primary (`STANDARD`, `HIGH`) + enhancer (`LOW`..`HI_RES`) in CEILING_ORDER!
        val source = requireNotNull(manager.getSource(primary.serverId))
        val qualities = source.getAvailableQualities(musicSong).getOrThrow()
        assertTrue(AudioQualityTier.LOSSLESS in qualities)
        assertTrue(AudioQualityTier.HI_RES in qualities)

        // Podcast episodes bypass enhancer qualities!
        val podcastEp = musicSong.copy(
            id = "ep_1",
            sourcePayloadJson = """{"__weiloxMediaType":"podcast_episode","podcastId":"p1","lxSource":"wy"}""",
        )
        val podcastQualities = source.getAvailableQualities(podcastEp).getOrThrow()
        assertEquals(listOf(AudioQualityTier.HIGH, AudioQualityTier.STANDARD), podcastQualities)
    }

    @Test
    fun `preserves offline account scope on refreshAuthStatus, purges snapshots on credential overwrite, and removes podcast recents`() = runBlocking {
        val baseUrl = server.url("").toString().trimEnd('/')
        val authScript = """
            const axios = require("axios");
            module.exports = {
              platform: "Auth Scope Guard",
              version: "1.0.0",
              userVariables: [{ key: "sessionToken", name: "Session Token", secret: true }],
              async getAuthStatus() {
                const resp = await axios.get("$baseUrl/api/auth");
                return resp.data;
              }
            };
        """.trimIndent()
        val authPlugin = manager.confirmInstallPlugin(
            manager.previewPluginFromSource(authScript).getOrThrow(),
        ).getOrThrow().plugin

        // 1. Online login persists account `uid_777`.
        authEndpointOnline.set(true)
        val onlineState = manager.saveUserVariables(
            authPlugin.pluginId,
            mapOf("sessionToken" to "tok_alice"),
        ).getOrThrow()
        assertTrue(onlineState.loggedIn)
        assertEquals("uid_777", onlineState.account?.id)
        val onlineScope = PluginSnapshotCacheStore.accountScopeKey(onlineState)

        // Save Home snapshot under `uid_777` scope.
        val album = Album(id = "a1", serverId = authPlugin.serverId, title = "A1", displayArtist = "Artist")
        val feed = PluginHomeShelfFeed(
            sections = persistentListOf(
                PluginHomeShelfSection(id = "s1", title = "Sec", items = persistentListOf(PluginShelfItem.AlbumItem(album))),
            ),
        )
        manager.saveHomeFeedSnapshot(authPlugin.serverId, feed)
        assertNotNull(manager.loadHomeFeedSnapshot(authPlugin.serverId))

        // 2. Go offline (`getAuthStatus` returns HTTP 503 -> `raw == null`): `account` & `accountScopeKey` MUST stay intact!
        authEndpointOnline.set(false)
        val offlineState = manager.refreshAuthStatus(authPlugin.pluginId).getOrThrow()
        assertTrue(offlineState.loggedIn)
        assertEquals("uid_777", offlineState.account?.id)
        assertEquals(onlineScope, PluginSnapshotCacheStore.accountScopeKey(offlineState))
        assertNotNull("Offline refreshAuthStatus must not orphan user's cached Home snapshot", manager.loadHomeFeedSnapshot(authPlugin.serverId))

        // 3. Plugin without getAuthStatus (`account == null`, fallback `"_authenticated"` scope):
        //    Overwriting credentials MUST purge stale `"_authenticated"` snapshots!
        val noStatusScript = """
            module.exports = {
              platform: "Manual Cookie Plugin",
              version: "1.0.0",
              userVariables: [{ key: "cookie", name: "Cookie", secret: true }],
              webAuth: {
                loginUrl: "https://login.music.example/",
                cookieDomains: ["music.example"],
                requiredCookies: ["SID"]
              }
            };
        """.trimIndent()
        val manualPlugin = manager.confirmInstallPlugin(
            manager.previewPluginFromSource(noStatusScript).getOrThrow(),
        ).getOrThrow().plugin
        manager.saveUserVariables(manualPlugin.pluginId, mapOf("cookie" to "SID=user_one", "SID" to "user_one")).getOrThrow()
        manager.saveHomeFeedSnapshot(
            manualPlugin.serverId,
            PluginHomeShelfFeed(
                sections = persistentListOf(
                    PluginHomeShelfSection(
                        id = "s1",
                        title = "User One Feed",
                        items = persistentListOf(PluginShelfItem.AlbumItem(album.copy(serverId = manualPlugin.serverId))),
                    ),
                ),
            ),
        )
        assertNotNull(manager.loadHomeFeedSnapshot(manualPlugin.serverId))

        // Overwrite with User Two's credentials -> stale `"_authenticated"` snapshot must be gone!
        manager.saveUserVariables(manualPlugin.pluginId, mapOf("cookie" to "SID=user_two", "SID" to "user_two")).getOrThrow()
        assertNull(
            "Overwriting userVariables must clear stale _authenticated snapshot",
            manager.loadHomeFeedSnapshot(manualPlugin.serverId),
        )

        // Save again, then overwrite via submitWebAuthCookies -> stale snapshot must also be cleared!
        manager.saveHomeFeedSnapshot(
            manualPlugin.serverId,
            PluginHomeShelfFeed(
                sections = persistentListOf(
                    PluginHomeShelfSection(
                        id = "s2",
                        title = "User Two Feed",
                        items = persistentListOf(PluginShelfItem.AlbumItem(album.copy(serverId = manualPlugin.serverId))),
                    ),
                ),
            ),
        )
        assertNotNull(manager.loadHomeFeedSnapshot(manualPlugin.serverId))
        manager.submitWebAuthCookies(
            pluginId = manualPlugin.pluginId,
            cookiesByDomain = mapOf("music.example" to mapOf("SID" to "user_three")),
            rawCookieHeader = "SID=user_three",
        ).getOrThrow()
        assertNull(
            "Overwriting webAuth cookies must clear stale _authenticated snapshot",
            manager.loadHomeFeedSnapshot(manualPlugin.serverId),
        )

        // 4. removeRecentCollection / removeRecentPodcast removes `podcast:*` entries cleanly!
        val scope = PluginSnapshotCacheStore.accountScopeKey(onlineState)
        val pod = Podcast(id = "pod_55", title = "Tech Weekly", serverId = authPlugin.serverId)
        snapshotStore.recordRecentCollection(authPlugin.pluginId, scope, PluginShelfItem.AlbumItem(album))
        snapshotStore.recordRecentPodcast(authPlugin.pluginId, scope, pod)
        assertEquals(2, snapshotStore.loadRecentCollections(authPlugin.pluginId, scope).size)

        val afterRemovePod = snapshotStore.removeRecentPodcast(authPlugin.pluginId, scope, "pod_55")
        assertEquals(1, afterRemovePod.size)
        assertTrue(afterRemovePod.single() is PluginShelfItem.AlbumItem)

        // Initial uninstall cleanup listener passed via constructor (Hilt multibinding path) fires on uninstall.
        val constructorListenerFired = AtomicBoolean(false)
        val mgrWithInitialListener = DefaultPluginManager(
            fileStore = fileStore,
            jsEngine = engine,
            httpProxy = httpProxy,
            musicFreeAdapter = mfAdapter,
            lxEnhancerAdapter = lxAdapter,
            authCoordinator = authCoordinator,
            snapshotCacheStore = snapshotStore,
            encryptedStorage = encryptedStorage,
            initialUninstallCleanupListeners = setOf(
                PluginUninstallCleanupListener { id, sid ->
                    if (id == manualPlugin.pluginId && sid == manualPlugin.serverId) {
                        constructorListenerFired.set(true)
                    }
                },
            ),
            clockMs = nowMs::get,
        )
        mgrWithInitialListener.uninstallPlugin(manualPlugin.pluginId).getOrThrow()
        assertTrue(constructorListenerFired.get())
    }
}
