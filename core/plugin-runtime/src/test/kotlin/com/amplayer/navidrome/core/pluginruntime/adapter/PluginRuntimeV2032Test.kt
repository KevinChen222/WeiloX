package com.amplayer.navidrome.core.pluginruntime.adapter

import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.pluginruntime.auth.PluginAuthCoordinator
import com.amplayer.navidrome.core.pluginruntime.cache.PluginSnapshotCacheStore
import com.amplayer.navidrome.core.pluginruntime.http.OkHttpPluginHttpProxy
import com.amplayer.navidrome.core.pluginruntime.manager.DefaultPluginManager
import com.amplayer.navidrome.core.pluginruntime.sandbox.InProcessQuickJsEngine
import com.amplayer.navidrome.core.pluginruntime.sandbox.PluginEvalMode
import com.amplayer.navidrome.core.pluginruntime.sandbox.PluginJsEvalRequest
import com.amplayer.navidrome.core.pluginruntime.security.AesGcmJvmPluginSecretCipher
import com.amplayer.navidrome.core.pluginruntime.security.PluginCookieJarRegistry
import com.amplayer.navidrome.core.pluginruntime.security.PluginEncryptedFileStore
import com.amplayer.navidrome.core.pluginruntime.security.PluginEncryptedStorage
import com.amplayer.navidrome.core.pluginruntime.security.PluginUserVariablesStore
import com.amplayer.navidrome.core.pluginruntime.verifier.PluginScriptVerifier
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.source.PluginErrorCode
import com.amplayer.navidrome.core.source.PluginSourceException
import com.amplayer.navidrome.core.source.PluginUpdateResult
import com.amplayer.navidrome.core.source.PluginVariableType
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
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

/**
 * Clean-room end-to-end verification of all WeiloX v2.0.32 `:core:plugin-runtime` upgrades:
 * - Artist discography multi-page pagination (`getArtistDetail`, `getArtistAlbums`, `getArtistSongs`, `albumNum`)
 * - P0-1 Update permission-diff (`checkPluginUpdateFromUrl`, `confirmPluginUpdate`)
 * - P0-2 Declarative `requestHeaders` + `{size}` cover templating + stream header override merge
 * - P0-3 Typed `userVariables` (`text`/`password`/`boolean`/`select`, HTTPS-only `helpUrl`) & `SETUP_REQUIRED`
 * - P1-1 Encrypted `env.storage` KV (hard limits, IPC piggyback, Backup exclusion, uninstall wipe) + QuickJS bytecode LRU cache
 * - P1-2 Web API shims (`fetch`, `Headers`, `Response`, `AbortController`) + structured word-timed lyrics JSON
 * - P1-3 `minHostVersion` semver gating (MusicFree & LX) + `PluginScriptVerifier`
 * - P2-1 & P2-2 `registry.json` v4 silent migration, 24h throttled conditional `checkPluginUpdates`, inline `i18n`,
 *   `getSearchSuggestions`, `renamePlaylist`, and `reorderPlaylistTracks`.
 */
class PluginRuntimeV2032Test {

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

    private val nowMs = AtomicLong(1_770_000_000_000L)
    private val hostVersion = AtomicReference("2.0.32")
    private val hostLanguage = AtomicReference("zh-CN")
    private val remoteScriptBody = AtomicReference("")
    private val remoteEtag = AtomicReference("\"v1\"")
    private val remoteGetHits = AtomicInteger(0)
    private val remoteHeadHits = AtomicInteger(0)

    @Before
    fun setUp() {
        server = MockWebServer()
        server.dispatcher = createDispatcher()
        server.start()

        filesRootDir = Files.createTempDirectory("plugin_v2032_nobackup").toFile()
        cacheRootDir = Files.createTempDirectory("plugin_v2032_cache").toFile()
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
            hostVersionProvider = hostVersion::get,
            languageProvider = hostLanguage::get,
        )
        lxAdapter = LxEnhancerAdapter(
            jsEngine = engine,
            clockMs = nowMs::get,
            encryptedStorage = encryptedStorage,
            languageProvider = hostLanguage::get,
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
    fun `artist discography pagination loads all pages of albums and songs without truncation`() = runBlocking {
        val script = """
            module.exports = {
              platform: "Discography Test",
              version: "1.0.0",
              supportedSearchType: ["artist", "album", "music"],
              async search(query, page, type) {
                return {
                  isEnd: true,
                  data: [{ id: "art_72", name: "Prolific Singer", worksNum: 1200, albumNum: 75 }]
                };
              },
              async getArtistWorks(artist, page, type) {
                if (type === "album") {
                  const total = 75;
                  const pageSize = 30;
                  const start = (page - 1) * pageSize;
                  const end = Math.min(total, start + pageSize);
                  const data = [];
                  for (let i = start; i < end; i++) {
                    data.push({ id: "alb_" + (i + 1), title: "Album #" + (i + 1), artist: artist.name, year: 2025 - Math.floor(i / 5) });
                  }
                  return { isEnd: end >= total, data };
                }
                const totalSongs = 45;
                const sSize = 30;
                const sStart = (page - 1) * sSize;
                const sEnd = Math.min(totalSongs, sStart + sSize);
                const songs = [];
                for (let i = sStart; i < sEnd; i++) {
                  songs.push({ id: "trk_" + (i + 1), title: "Track #" + (i + 1), artist: artist.name, duration: 200 });
                }
                return { isEnd: sEnd >= totalSongs, data: songs };
              }
            };
        """.trimIndent()
        val installed = manager.confirmInstallPlugin(manager.previewPluginFromSource(script).getOrThrow()).getOrThrow().plugin

        // mapArtist prioritizes albumNum (75) over worksNum (1200).
        val searchedArtist = manager.search(installed.serverId, "prolific", com.amplayer.navidrome.core.source.PluginSearchType.ARTIST, 1)
            .getOrThrow().artists.single()
        assertEquals(75, searchedArtist.albumCount)

        // Page 1 via getArtistDetail reports exact pagination flags & nextPage.
        val detail = manager.getArtistDetail(installed.serverId, searchedArtist, page = 1).getOrThrow()
        assertEquals(30, detail.albums.items.size)
        assertFalse(detail.albumsIsEnd)
        assertEquals(2, detail.albumsNextPage)
        assertEquals(30, detail.songs.items.size)
        assertFalse(detail.songsIsEnd)
        assertEquals(2, detail.songsNextPage)

        // Paginate albums through page 2 and page 3 until albumsIsEnd == true -> all 75 albums retrieved!
        val allAlbums = detail.albums.items.toMutableList()
        var nextAlbumPage = detail.albumsNextPage
        while (nextAlbumPage != null) {
            val pageRes = manager.getArtistAlbums(installed.serverId, searchedArtist, nextAlbumPage).getOrThrow()
            allAlbums.addAll(pageRes.items)
            nextAlbumPage = if (pageRes.isEnd) null else pageRes.page + 1
        }
        assertEquals(75, allAlbums.size)
        assertEquals("alb_1", allAlbums.first().id)
        assertEquals("alb_75", allAlbums.last().id)

        // Paginate songs page 2 -> 45 total.
        val songsPage2 = manager.getArtistSongs(installed.serverId, searchedArtist, 2).getOrThrow()
        assertEquals(15, songsPage2.items.size)
        assertTrue(songsPage2.isEnd)
    }

    @Test
    fun `checkPluginUpdateFromUrl auto-applies safe updates and gates permission expansions with confirmPluginUpdate`() =
        runBlocking {
            val baseUrl = server.url("").toString().trimEnd('/')
            val pluginUrl = "$baseUrl/remote/plugin.js"

            // v1.0.0 installed from URL
            remoteScriptBody.set(
                """
                module.exports = {
                  platform: "PermDiff Source",
                  version: "1.0.0",
                  networkPolicy: { allowedHosts: ["api.example.com"], allowPrivateNetwork: false },
                  async search() { return { isEnd: true, data: [] }; }
                };
                """.trimIndent(),
            )
            remoteEtag.set("\"v1\"")
            val v1 = manager.confirmInstallPlugin(manager.previewPluginFromUrl(pluginUrl).getOrThrow()).getOrThrow().plugin

            // Identical remote script -> UpToDate
            assertEquals(PluginUpdateResult.UpToDate, manager.checkPluginUpdateFromUrl(v1.pluginId).getOrThrow())

            // v1.1.0 keeps same allowedHosts -> auto-updated immediately!
            remoteScriptBody.set(
                """
                module.exports = {
                  platform: "PermDiff Source",
                  version: "1.1.0",
                  networkPolicy: { allowedHosts: ["api.example.com"], allowPrivateNetwork: false },
                  async search() { return { isEnd: true, data: [] }; }
                };
                """.trimIndent(),
            )
            remoteEtag.set("\"v11\"")
            val safeUpdate = manager.checkPluginUpdateFromUrl(v1.pluginId).getOrThrow()
            assertTrue("Expected auto Updated, got $safeUpdate", safeUpdate is PluginUpdateResult.Updated)
            assertEquals("1.1.0", (safeUpdate as PluginUpdateResult.Updated).plugin.version)

            // v2.0.0 adds a new domain AND relaxes allowPrivateNetwork -> RequiresConfirmation!
            remoteScriptBody.set(
                """
                module.exports = {
                  platform: "PermDiff Source",
                  version: "2.0.0",
                  networkPolicy: { allowedHosts: ["api.example.com", "extra.example.org"], allowPrivateNetwork: true },
                  async search() { return { isEnd: true, data: [] }; }
                };
                """.trimIndent(),
            )
            remoteEtag.set("\"v20\"")
            val gated = manager.checkPluginUpdateFromUrl(v1.pluginId).getOrThrow()
            assertTrue("Expected RequiresConfirmation, got $gated", gated is PluginUpdateResult.RequiresConfirmation)
            val reqConfirm = gated as PluginUpdateResult.RequiresConfirmation
            assertTrue(reqConfirm.diff.requiresConfirmation)
            assertTrue(reqConfirm.diff.addedDomains.contains("extra.example.org"))
            assertTrue(reqConfirm.diff.relaxedPrivateNetwork)
            // Installed version is STILL 1.1.0 until user confirms!
            assertEquals("1.1.0", manager.installedPlugins.value.single { it.pluginId == v1.pluginId }.version)

            // User confirms update -> now 2.0.0 is installed!
            val confirmed = manager.confirmPluginUpdate(reqConfirm.preview).getOrThrow()
            assertEquals("2.0.0", confirmed.plugin.version)
            assertTrue(confirmed.plugin.networkPolicy.allowPrivateNetwork)
            assertNull(confirmed.plugin.availableUpdateVersion)
        }

    @Test
    fun `declarative requestHeaders and size cover templating integrate with userVariables and env storage`() =
        runBlocking {
            val script = """
                module.exports = {
                  platform: "Media Headers Source",
                  version: "1.0.0",
                  networkPolicy: { allowedHosts: ["img.example.com", "audio.example.com"], allowPrivateNetwork: false },
                  userVariables: [
                    { key: "apiToken", name: "API Token", type: "password" }
                  ],
                  requestHeaders: [
                    {
                      hosts: ["img.example.com"],
                      kinds: ["image"],
                      headers: {
                        "Referer": "https://example.com/",
                        "X-Token": "{var:apiToken}",
                        "X-Device": "{storage:deviceId}"
                      }
                    },
                    {
                      hosts: ["audio.example.com"],
                      kinds: ["audio"],
                      headers: {
                        "Referer": "https://default-audio.example.com/",
                        "Authorization": "Bearer {var:apiToken}",
                        "X-Session": "{storage:sessionKey}"
                      }
                    }
                  ],
                  async search() {
                    env.storage.set("deviceId", "dev_999");
                    env.storage.set("sessionKey", "sess_abc");
                    return { isEnd: true, data: [] };
                  },
                  async getMediaSource(song) {
                    return {
                      url: "https://audio.example.com/stream/" + song.id + ".flac",
                      headers: { "Referer": "https://override-stream.example.com/" }
                    };
                  }
                };
            """.trimIndent()
            val installed = manager.confirmInstallPlugin(manager.previewPluginFromSource(script).getOrThrow()).getOrThrow().plugin

            // Before vars/storage populated: blank placeholders omitted, {size} defaults to 640.
            val anonArt = manager.resolveArtwork(
                installed.serverId,
                "https://img.example.com/cover.jpg?w={size}&h=%7Bsize%7D",
                sizePx = null,
            )!!
            assertEquals("https://img.example.com/cover.jpg?w=640&h=640", anonArt.url)
            assertEquals(mapOf("Referer" to "https://example.com/"), anonArt.headers)

            // Populate userVariables & trigger search() to persist env.storage keys.
            manager.saveUserVariables(installed.pluginId, mapOf("apiToken" to "secret_tok_1")).getOrThrow()
            manager.search(installed.serverId, "init", com.amplayer.navidrome.core.source.PluginSearchType.SONG, 1).getOrThrow()

            val authedArt = manager.resolveArtwork(
                installed.serverId,
                "https://img.example.com/cover.jpg?param={size}y{size}",
                sizePx = 400,
            )!!
            assertEquals("https://img.example.com/cover.jpg?param=400y400", authedArt.url)
            assertEquals(
                mapOf(
                    "Referer" to "https://example.com/",
                    "X-Token" to "secret_tok_1",
                    "X-Device" to "dev_999",
                ),
                authedArt.headers,
            )

            // Stream merges declarative AUDIO headers while plugin-returned Referer overrides declarative default.
            val stream = manager.resolveStream(
                Song(id = "s1", serverId = installed.serverId, title = "T", displayArtist = "A"),
                AudioQualityTier.LOSSLESS,
                forceRefresh = true,
            )!!
            assertEquals("https://override-stream.example.com/", stream.headers["Referer"])
            assertEquals("Bearer secret_tok_1", stream.headers["Authorization"])
            assertEquals("sess_abc", stream.headers["X-Session"])
        }

    @Test
    fun `parses typed userVariables with HTTPS-only helpUrl, inline i18n, and propagates SETUP_REQUIRED`() =
        runBlocking {
            val script = """
                module.exports = {
                  platform: "Typed Setup Source",
                  version: "1.0.0",
                  i18n: {
                    "zh-CN": {
                      "API Key": "接口密钥",
                      "Enter your key": "请输入接口密钥",
                      "Lossless Only": "仅无损音质",
                      "Route": "线路选择",
                      "Primary": "主线路",
                      "Backup": "备用线路",
                      "Scan to sign in": "扫码登录账号",
                      "Missing setup": "请先配置插件参数"
                    },
                    "en": {
                      "API Key": "API Key (EN)",
                      "Enter your key": "Enter your API key",
                      "Missing setup": "Please configure plugin settings"
                    }
                  },
                  userVariables: [
                    { key: "apiKey", name: "API Key", hint: "Enter your key", type: "password", helpUrl: "https://docs.example.com/key" },
                    { key: "losslessOnly", name: "Lossless Only", type: "boolean", helpUrl: "http://insecure.example.com/bad" },
                    {
                      key: "route",
                      name: "Route",
                      type: "select",
                      options: [
                        { value: "primary", label: "Primary" },
                        { value: "backup", label: "Backup" }
                      ],
                      helpUrl: "javascript:alert(1)"
                    }
                  ],
                  qrAuth: {
                    pollIntervalMs: 1500,
                    hint: "Scan to sign in",
                    async createQr() { return { key: "k", qrUrl: "https://example.com/qr" }; },
                    async pollQr() { return { status: "WAITING" }; }
                  },
                  async search(query) {
                    const vars = env.getUserVariables();
                    if (!vars.apiKey) {
                      const err = new Error(env.t("Missing setup"));
                      err.code = "SETUP_REQUIRED";
                      throw err;
                    }
                    return { isEnd: true, data: [{ id: "1", title: env.language + ":" + env.t("Primary"), artist: "A", duration: 100 }] };
                  }
                };
            """.trimIndent()

            // Inspect under zh-CN -> labels, hints, options, qrAuth.hint translated!
            hostLanguage.set("zh-CN")
            val zhPreview = manager.previewPluginFromSource(script).getOrThrow()
            val vars = zhPreview.authSpec.userVariables
            assertEquals(3, vars.size)
            assertEquals("接口密钥", vars[0].name)
            assertEquals("请输入接口密钥", vars[0].hint)
            assertEquals(PluginVariableType.PASSWORD, vars[0].effectiveType)
            assertTrue(vars[0].isSecret)
            assertEquals("https://docs.example.com/key", vars[0].safeHelpUrl)

            assertEquals("仅无损音质", vars[1].name)
            assertEquals(PluginVariableType.BOOLEAN, vars[1].effectiveType)
            assertNull("Non-HTTPS helpUrl must be stripped", vars[1].helpUrl)

            assertEquals("线路选择", vars[2].name)
            assertEquals(PluginVariableType.SELECT, vars[2].effectiveType)
            assertEquals(listOf("主线路", "备用线路"), vars[2].options.map { it.label })
            assertNull("javascript: helpUrl must be stripped", vars[2].helpUrl)
            assertEquals("扫码登录账号", zhPreview.authSpec.qrAuth?.hint)

            val installed = manager.confirmInstallPlugin(zhPreview).getOrThrow().plugin

            // Calling search without apiKey throws PluginSourceException(SETUP_REQUIRED) with translated message!
            val setupFail = manager.search(installed.serverId, "q", com.amplayer.navidrome.core.source.PluginSearchType.SONG, 1)
            assertTrue(setupFail.isFailure)
            val ex = setupFail.exceptionOrNull() as PluginSourceException
            assertEquals(PluginErrorCode.SETUP_REQUIRED, ex.code)
            assertEquals("请先配置插件参数", ex.message)

            // Switch host language to en at runtime -> env.language & env.t() reflect en immediately!
            hostLanguage.set("en")
            val setupFailEn = manager.search(installed.serverId, "q", com.amplayer.navidrome.core.source.PluginSearchType.SONG, 1)
            assertEquals("Please configure plugin settings", (setupFailEn.exceptionOrNull() as PluginSourceException).message)

            val enPreview = manager.previewPluginFromSource(script).getOrThrow()
            assertEquals("API Key (EN)", enPreview.authSpec.userVariables[0].name)
        }

    @Test
    fun `encrypted env storage enforces quotas, piggybacks IPC, excludes backup, and clears on uninstall`() =
        runBlocking {
            // 1. Direct quota enforcement on PluginEncryptedStorage
            val bigVal = "x".repeat(PluginEncryptedStorage.MAX_VALUE_BYTES + 10)
            assertTrue(runCatching { encryptedStorage.set("p_quota", "k1", JsonPrimitive(bigVal)) }.isFailure)

            for (i in 1..PluginEncryptedStorage.MAX_KEYS) {
                encryptedStorage.set("p_quota", "k_$i", JsonPrimitive("v$i"))
            }
            assertTrue(
                "129th key must be rejected",
                runCatching { encryptedStorage.set("p_quota", "k_overflow", JsonPrimitive("x")) }.isFailure,
            )

            // Total 256 KiB cap enforcement (5 * 60 KiB = 300 KiB > 256 KiB)
            val chunk60k = "a".repeat(60 * 1024)
            encryptedStorage.set("p_total", "c1", JsonPrimitive(chunk60k))
            encryptedStorage.set("p_total", "c2", JsonPrimitive(chunk60k))
            encryptedStorage.set("p_total", "c3", JsonPrimitive(chunk60k))
            encryptedStorage.set("p_total", "c4", JsonPrimitive(chunk60k))
            assertTrue(
                "Exceeding 256 KiB total must be rejected",
                runCatching { encryptedStorage.set("p_total", "c5", JsonPrimitive(chunk60k)) }.isFailure,
            )

            // 2. End-to-end piggyback through QuickJS sandbox (0 extra IPC calls)
            val script = """
                module.exports = {
                  platform: "KV Storage Source",
                  version: "1.0.0",
                  async search(query) {
                    if (query.startsWith("write:")) {
                      const runtimeSecret = query.slice("write:".length);
                      env.storage.set("cursor", { page: 2, token: runtimeSecret });
                      env.storage.set("ephemeral", "to_remove");
                      return { isEnd: true, data: [] };
                    }
                    if (query === "mutate") {
                      const prev = env.storage.get("cursor");
                      env.storage.remove("ephemeral");
                      return {
                        isEnd: true,
                        data: [{ id: "1", title: prev.token + ":" + env.storage.keys().join(","), artist: "A", duration: 100 }]
                      };
                    }
                    return { isEnd: true, data: [] };
                  }
                };
            """.trimIndent()
            val installed = manager.confirmInstallPlugin(manager.previewPluginFromSource(script).getOrThrow()).getOrThrow().plugin
            manager.search(installed.serverId, "write:runtime_kv_secret_99", com.amplayer.navidrome.core.source.PluginSearchType.SONG, 1).getOrThrow()
            encryptedStorage.flushAll()

            // Verify raw disk file is encrypted and contains no plaintext secret.
            val rawKvFile = File(filesRootDir, "secrets/${installed.pluginId}/kv_storage.enc")
            assertTrue(rawKvFile.isFile)
            assertFalse(rawKvFile.readText().contains("runtime_kv_secret_99"))

            // Next invocation reads persisted value & removes key.
            val readRes = manager.search(installed.serverId, "mutate", com.amplayer.navidrome.core.source.PluginSearchType.SONG, 1).getOrThrow()
            assertEquals("runtime_kv_secret_99:cursor", readRes.songs.single().title)
            assertNull(encryptedStorage.getString(installed.pluginId, "ephemeral"))

            // Backup manifest excludes all runtime storage data even when includeLocalScripts = true.
            val backupStr = manager.exportBackupManifest(includeLocalScripts = true).toString()
            assertFalse(backupStr.contains("runtime_kv_secret_99"))

            // Uninstall wipes kv_storage.enc cleanly.
            manager.uninstallPlugin(installed.pluginId).getOrThrow()
            assertFalse(rawKvFile.exists())
            assertTrue(encryptedStorage.getAll(installed.pluginId).isEmpty())
        }

    @Test
    fun `QuickJS bytecode LRU cache hits on repeat runs, caps at 8 entries, and isolates global state`() =
        runBlocking {
            engine.clearBytecodeCache()
            val leakyScript = """
                const prev = globalThis.__crossCallLeak || 0;
                globalThis.__crossCallLeak = prev + 1;
                return { count: globalThis.__crossCallLeak };
            """.trimIndent()

            // First call compiles bootstrap + script (cache miss).
            val r1 = engine.evaluate(PluginJsEvalRequest("p_iso", PluginEvalMode.EVAL_RAW, leakyScript))
            assertTrue(r1.ok)
            assertEquals(1, Json.parseToJsonElement(r1.resultJson!!).jsonObject["count"]!!.jsonPrimitive.int)
            val statsAfter1 = engine.bytecodeCacheSnapshot()
            assertTrue(statsAfter1.bootstrapCompiled)
            assertEquals(1L, statsAfter1.bootstrapMisses)
            assertEquals(1L, statsAfter1.scriptMisses)

            // Second call hits BOTH bootstrap and script bytecode cache AND starts with fresh globalThis (count === 1!).
            val r2 = engine.evaluate(PluginJsEvalRequest("p_iso", PluginEvalMode.EVAL_RAW, leakyScript))
            assertTrue(r2.ok)
            assertEquals(1, Json.parseToJsonElement(r2.resultJson!!).jsonObject["count"]!!.jsonPrimitive.int)
            val statsAfter2 = engine.bytecodeCacheSnapshot()
            assertEquals(1L, statsAfter2.bootstrapHits)
            assertEquals(1L, statsAfter2.scriptHits)

            // Running 10 distinct scripts caps LRU cache size at 8.
            for (i in 1..10) {
                val res = engine.evaluate(PluginJsEvalRequest("p_$i", PluginEvalMode.EVAL_RAW, "return $i;"))
                assertTrue(res.ok)
                assertEquals("$i", res.resultJson)
            }
            val statsAfter10 = engine.bytecodeCacheSnapshot()
            assertEquals(8, statsAfter10.scriptCacheSize)
            assertTrue(statsAfter10.bootstrapHits >= 11L)
        }

    @Test
    fun `Web API shims support fetch, Headers, Response text json arrayBuffer, credentials, and AbortController`() =
        runBlocking {
            val baseUrl = server.url("").toString().trimEnd('/')
            cookieRegistry.cookieJarFor("p_fetch").importCookies(
                cookiesByDomain = mapOf(server.hostName to mapOf("SID" to "cookie_from_jar")),
            )

            val script = """
                return (async () => {
                  const h = new Headers({ 'X-One': '1' });
                  h.append('x-one', '2');
                  h.set('X-Two', 'two');

                  // 1. JSON GET with credentials: 'include'
                  const rInc = await fetch("$baseUrl/fetch/echo", { method: "GET", headers: h, credentials: "include" });
                  const jInc = await rInc.json();

                  // 2. GET with credentials: 'omit' -> zero Cookie header
                  const rOmit = await fetch("$baseUrl/fetch/echo", { credentials: "omit" });
                  const jOmit = await rOmit.json();

                  // 3. Binary arrayBuffer response
                  const rBin = await fetch("$baseUrl/fetch/bin");
                  const ab = await rBin.arrayBuffer();
                  const binHex = Buffer.from(ab).toString("hex");

                  // 4. 404 resolves with ok === false (Fetch spec)
                  const r404 = await fetch("$baseUrl/fetch/missing");

                  // 5. Pre-aborted AbortController rejects immediately
                  const preCtrl = new AbortController();
                  preCtrl.abort();
                  let preAbortedName = "";
                  try {
                    await fetch("$baseUrl/fetch/echo", { signal: preCtrl.signal });
                  } catch (e) {
                    preAbortedName = e.name;
                  }

                  // 6. In-flight AbortController cancels slow request via __hostHttpCancel
                  const inflightCtrl = new AbortController();
                  setTimeout(() => inflightCtrl.abort(), 80);
                  let inflightAbortedName = "";
                  try {
                    await fetch("$baseUrl/fetch/slow", { signal: inflightCtrl.signal });
                  } catch (e) {
                    inflightAbortedName = e.name;
                  }

                  return {
                    incOk: rInc.ok,
                    incStatus: rInc.status,
                    incCookie: jInc.cookie || "",
                    incXOne: jInc.xOne || "",
                    omitCookie: jOmit.cookie || "",
                    binHex,
                    r404Ok: r404.ok,
                    r404Status: r404.status,
                    preAbortedName,
                    inflightAbortedName
                  };
                })();
            """.trimIndent()

            val res = engine.evaluate(PluginJsEvalRequest("p_fetch", PluginEvalMode.EVAL_RAW, script))
            assertTrue("Expected ok, got ${res.errorMessage}", res.ok)
            val obj = Json.parseToJsonElement(res.resultJson!!).jsonObject
            assertTrue(obj["incOk"]!!.jsonPrimitive.boolean)
            assertEquals(200, obj["incStatus"]!!.jsonPrimitive.int)
            assertTrue(obj["incCookie"]!!.jsonPrimitive.content.contains("SID=cookie_from_jar"))
            assertEquals("1, 2", obj["incXOne"]!!.jsonPrimitive.content)
            assertEquals("", obj["omitCookie"]!!.jsonPrimitive.content)
            assertEquals("deadbeef0102", obj["binHex"]!!.jsonPrimitive.content)
            assertFalse(obj["r404Ok"]!!.jsonPrimitive.boolean)
            assertEquals(404, obj["r404Status"]!!.jsonPrimitive.int)
            assertEquals("AbortError", obj["preAbortedName"]!!.jsonPrimitive.content)
            assertEquals("AbortError", obj["inflightAbortedName"]!!.jsonPrimitive.content)
        }

    @Test
    fun `parses structured word-timed lyrics JSON and gates incompatible minHostVersion`() = runBlocking {
        val script = """
            module.exports = {
              platform: "Structured Lyrics Source",
              version: "1.0.0",
              minHostVersion: "2.0.32",
              async getLyric(song) {
                return {
                  lines: [
                    {
                      start: 1000,
                      end: 3000,
                      translation: "你好世界",
                      words: [
                        { start: 1000, end: 1800, text: "Hello " },
                        { start: 1800, end: 3000, text: "World" }
                      ]
                    }
                  ]
                };
              }
            };
        """.trimIndent()

        // Compatible host 2.0.32 -> succeeds
        hostVersion.set("2.0.32")
        val installed = manager.confirmInstallPlugin(manager.previewPluginFromSource(script).getOrThrow()).getOrThrow().plugin
        val lyrics = manager.fetchRawLyrics(Song("s1", installed.serverId, "T", displayArtist = "A"))!!
        assertEquals(1, lyrics.lines.size)
        assertEquals("Hello World", lyrics.lines[0].text)
        assertEquals("你好世界", lyrics.lines[0].translation)
        assertEquals(2, lyrics.lines[0].words.size)
        assertEquals(1000L, lyrics.lines[0].words[0].startMs)
        assertEquals(3000L, lyrics.lines[0].words[1].endMs)

        // Older host 2.0.31 -> rejected with clear localized upgrade message!
        hostVersion.set("2.0.31")
        hostLanguage.set("zh-CN")
        val incompatibleMf = manager.previewPluginFromSource(script)
        assertTrue(incompatibleMf.isFailure)
        val mfErr = incompatibleMf.exceptionOrNull() as PluginSourceException
        assertEquals(PluginErrorCode.UNSUPPORTED, mfErr.code)
        assertTrue(mfErr.message!!.contains("2.0.32"))

        // LX enhancer @minHostVersion gating
        val lxFuture = """
            /*!
             * @name Future LX
             * @version 1.0.0
             * @minHostVersion 3.0.0
             */
            const { EVENT_NAMES, on, send } = globalThis.lx;
            on(EVENT_NAMES.request, () => Promise.resolve("https://cdn.example.com/a.flac"));
            send(EVENT_NAMES.inited, { status: true, sources: { syn: { qualitys: ["flac"] } } });
        """.trimIndent()
        hostVersion.set("2.0.32")
        val incompatibleLx = manager.previewPluginFromSource(lxFuture)
        assertTrue(incompatibleLx.isFailure)
        assertEquals(PluginErrorCode.UNSUPPORTED, (incompatibleLx.exceptionOrNull() as PluginSourceException).code)

        // PluginScriptVerifier audits both compatible and incompatible scripts
        val okReport = PluginScriptVerifier.verifySource(script, hostVersion = "2.0.32")
        assertTrue(okReport.passed)
        assertTrue(okReport.enabledCapabilities.contains("lyrics"))
        val badReport = PluginScriptVerifier.verifySource(lxFuture, hostVersion = "2.0.32")
        assertFalse(badReport.passed)
        assertFalse(badReport.hostVersionCompatible)
    }

    @Test
    fun `supports 24h throttled conditional checkPluginUpdates, search suggestions, playlist rename reorder, and registry v4 migration`() =
        runBlocking {
            val baseUrl = server.url("").toString().trimEnd('/')
            val pluginUrl = "$baseUrl/remote/plugin.js"

            remoteScriptBody.set(
                """
                module.exports = {
                  platform: "Catalog Extras Source",
                  version: "1.0.0",
                  networkPolicy: { allowedHosts: ["api.example.com"], allowPrivateNetwork: false },
                  async getSearchSuggestions(query) {
                    return [query + " acoustic", { keyword: query + " live" }, query + " acoustic"];
                  },
                  async renamePlaylist(sheet, newTitle) {
                    return { ok: true, playlist: { id: sheet.id, title: newTitle } };
                  },
                  async reorderPlaylistTracks(sheet, fromIndex, toIndex) {
                    if (fromIndex < 0 || toIndex < 0) return { ok: false, message: "bad index" };
                    return { ok: true };
                  }
                };
                """.trimIndent(),
            )
            remoteEtag.set("\"etag-100\"")
            val installed = manager.confirmInstallPlugin(manager.previewPluginFromUrl(pluginUrl).getOrThrow()).getOrThrow().plugin
            assertTrue(installed.capabilities.supportsSearchSuggestions)
            assertTrue(installed.capabilities.supportsPlaylistRename)
            assertTrue(installed.capabilities.supportsPlaylistReorder)

            // Search suggestions, renamePlaylist, reorderPlaylistTracks
            val suggestions = manager.getSearchSuggestions(installed.serverId, "synth").getOrThrow()
            assertEquals(listOf("synth acoustic", "synth live"), suggestions)

            val pl = Playlist(id = "pl_1", serverId = installed.serverId, name = "Old Name", isReadOnly = false)
            val renamed = manager.renamePlaylist(installed.serverId, pl, "Renamed Mix").getOrThrow()
            assertEquals("Renamed Mix", renamed.name)
            assertTrue(manager.reorderPlaylistTracks(installed.serverId, renamed, 0, 2).isSuccess)

            // 24h throttled conditional checkPluginUpdates
            remoteHeadHits.set(0)
            remoteGetHits.set(0)
            // 1. Force check with unchanged ETag -> HEAD 304 (0 GET body download!)
            val check1 = manager.checkPluginUpdates(force = true)
            assertEquals(1, check1.size)
            assertFalse(check1.single().hasUpdate)
            assertEquals(1, remoteHeadHits.get())
            assertEquals(0, remoteGetHits.get())

            // 2. Non-forced check 1 hour later -> throttled (0 HTTP requests!)
            nowMs.addAndGet(60L * 60L * 1_000L)
            val check2 = manager.checkPluginUpdates(force = false)
            assertFalse(check2.single().hasUpdate)
            assertEquals(1, remoteHeadHits.get())
            assertEquals(0, remoteGetHits.get())

            // 3. Advance 25 hours & publish v1.2.0 with new ETag -> HEAD detects mismatch -> GET finds 1.2.0!
            nowMs.addAndGet(25L * 60L * 60L * 1_000L)
            remoteEtag.set("\"etag-120\"")
            remoteScriptBody.set(remoteScriptBody.get().replace("1.0.0", "1.2.0"))
            val check3 = manager.checkPluginUpdates(force = false)
            assertTrue(check3.single().hasUpdate)
            assertEquals("1.2.0", check3.single().availableVersion)
            assertEquals("1.2.0", manager.installedPlugins.value.single { it.pluginId == installed.pluginId }.availableUpdateVersion)

            // 4. Registry v3 -> v4 silent migration preserves encrypted cookies, vars, and kv_storage.enc
            encryptedStorage.set(installed.pluginId, "keepKey", JsonPrimitive("keepVal"))
            varsStore.saveVariables(installed.pluginId, mapOf("TOKEN" to "secret_v3"))
            val v3Registry = """
                {
                  "version": 3,
                  "plugins": [
                    {
                      "pluginId": "${installed.pluginId}",
                      "name": "Catalog Extras Source",
                      "version": "1.0.0",
                      "srcUrl": "$pluginUrl",
                      "kind": "PRIMARY",
                      "enabled": true,
                      "capabilities": { "supportsSearch": true }
                    }
                  ]
                }
            """.trimIndent()
            fileStore.writePlainText("registry.json", v3Registry)

            val freshManager = DefaultPluginManager(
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
            freshManager.awaitRegistryMigration()
            val migrated = freshManager.installedPlugins.value.single { it.pluginId == installed.pluginId }
            assertEquals(listOf("api.example.com"), migrated.networkPolicy.allowedHosts)
            assertTrue(migrated.capabilities.supportsSearchSuggestions)
            assertTrue(migrated.capabilities.supportsPlaylistRename)
            assertTrue(migrated.capabilities.supportsPlaylistReorder)
            assertEquals("keepVal", encryptedStorage.getString(installed.pluginId, "keepKey"))
            assertEquals("secret_v3", varsStore.getVariables(installed.pluginId)["TOKEN"])
            assertTrue(fileStore.readPlainText("registry.json").orEmpty().contains("\"version\":5"))
        }

    private fun createDispatcher(): Dispatcher = object : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse {
            val path = request.path.orEmpty()
            return when {
                path == "/remote/plugin.js" -> {
                    val etag = remoteEtag.get()
                    val ifNoneMatch = request.getHeader("If-None-Match")
                    if (request.method == "HEAD") {
                        remoteHeadHits.incrementAndGet()
                        if (ifNoneMatch == etag) {
                            MockResponse().setResponseCode(304).addHeader("ETag", etag)
                        } else {
                            MockResponse().setResponseCode(200).addHeader("ETag", etag)
                        }
                    } else {
                        remoteGetHits.incrementAndGet()
                        if (ifNoneMatch == etag) {
                            MockResponse().setResponseCode(304).addHeader("ETag", etag)
                        } else {
                            MockResponse().setResponseCode(200).addHeader("ETag", etag).setBody(remoteScriptBody.get())
                        }
                    }
                }

                path == "/fetch/echo" -> {
                    val cookie = request.getHeader("Cookie").orEmpty()
                    val xOne = request.getHeader("X-One") ?: request.getHeader("x-one").orEmpty()
                    MockResponse()
                        .setResponseCode(200)
                        .addHeader("Content-Type", "application/json")
                        .setBody("""{"cookie":"$cookie","xOne":"$xOne"}""")
                }

                path == "/fetch/bin" -> {
                    val buf = okio.Buffer().write(byteArrayOf(0xDE.toByte(), 0xAD.toByte(), 0xBE.toByte(), 0xEF.toByte(), 0x01, 0x02))
                    MockResponse()
                        .setResponseCode(200)
                        .addHeader("Content-Type", "application/octet-stream")
                        .setBody(buf)
                }

                path == "/fetch/missing" -> MockResponse().setResponseCode(404).setBody("not found")

                path == "/fetch/slow" -> MockResponse()
                    .setResponseCode(200)
                    .setBodyDelay(5, TimeUnit.SECONDS)
                    .setBody("slow-done")

                else -> MockResponse().setResponseCode(404)
            }
        }
    }
}
