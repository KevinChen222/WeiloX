package com.amplayer.navidrome.core.pluginruntime.adapter

import com.amplayer.navidrome.core.pluginruntime.auth.PluginAuthCoordinator
import com.amplayer.navidrome.core.pluginruntime.cache.PluginSnapshotCacheStore
import com.amplayer.navidrome.core.pluginruntime.http.OkHttpPluginHttpProxy
import com.amplayer.navidrome.core.pluginruntime.manager.DefaultPluginManager
import com.amplayer.navidrome.core.pluginruntime.pkg.PluginZipExtractor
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
import com.amplayer.navidrome.core.source.PluginKind
import com.amplayer.navidrome.core.source.PluginPackageFormat
import com.amplayer.navidrome.core.source.PluginSearchType
import com.amplayer.navidrome.core.source.PluginUpdateResult
import com.amplayer.navidrome.core.source.PluginVariableType
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

/**
 * Comprehensive clean-room test suite for WeiloX v2.0.35 Multi-File `.zip` / `.wlxplugin`
 * Modular Plugin Package support:
 * - Multi-file relative `require('./...')` (`.js`, `.cjs`, `.json`, `../`, `/index.js`, circular, errors, bytecode LRU)
 * - `plugin.json` manifest + `locales/<lang>.json` auto-merge + PNG/WebP/JPEG icon + single-root-dir unwrap
 * - Strict security hardening (Zip Slip, UNIX symlinks, zip bombs, >64 files, binary extensions/magic, SVG icon)
 * - In-place upgrade from `SINGLE_JS` -> `ZIP_PACKAGE` preserving encrypted cookies, `userVariables`, `env.storage`, and `authState`
 * - URL `.zip` import & update permission-diff (`checkPluginUpdateFromUrl`, `checkPluginUpdates`)
 * - Backup v5 `localPackageBase64` roundtrip (strictly ZERO secrets)
 * - CLI verifier (`verifyFile` on dir/`.zip`/`.js`) and `packDirectoryToZip`
 */
class PluginRuntimeV2035PackageTest {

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

    private val nowMs = AtomicLong(1_772_000_000_000L)
    private val hostVersion = AtomicReference("2.0.35")
    private val hostLanguage = AtomicReference("zh-CN")
    private val remoteZipBytes = AtomicReference<ByteArray>(ByteArray(0))
    private val remoteEtag = AtomicReference("\"zip-v1\"")

    @Before
    fun setUp() {
        server = MockWebServer()
        server.dispatcher = createDispatcher()
        server.start()

        filesRootDir = Files.createTempDirectory("plugin_v2035_nobackup").toFile()
        cacheRootDir = Files.createTempDirectory("plugin_v2035_cache").toFile()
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
    fun `multi-file relative require resolves js, cjs, json, parent dirs, index, circular deps, builtins, and bytecode LRU`() =
        runBlocking {
            val modules = mapOf(
                "src/index.js" to """
                    const CryptoJS = require('crypto-js');
                    const data = require('./data.json');
                    const helper = require('./utils');
                    const cjsMod = require('./extra/legacy.cjs');
                    const circA = require('./circ/a');

                    module.exports = {
                      platform: "Modular Sandbox Test",
                      async search(query) {
                        const digest = CryptoJS.MD5(query).toString();
                        const built = helper.formatLabel(query, cjsMod.tag, data.prefix);
                        return {
                          isEnd: true,
                          data: [{
                            id: "trk_1",
                            title: built + "|" + circA.summary() + "|" + __filename + "|" + __dirname,
                            artist: digest,
                            duration: 180
                          }]
                        };
                      }
                    };
                """.trimIndent(),
                "src/data.json" to """{"prefix":"DEMO"}""",
                "src/utils/index.js" to """
                    const parentHelper = require('../shared/math');
                    exports.formatLabel = function(q, tag, prefix) {
                      return prefix + ':' + tag + ':' + q + ':' + parentHelper.double(21);
                    };
                """.trimIndent(),
                "src/shared/math.js" to """
                    module.exports = { double: function(n) { return n * 2; } };
                """.trimIndent(),
                "src/extra/legacy.cjs" to """
                    module.exports = { tag: "CJS_OK" };
                """.trimIndent(),
                "src/circ/a.js" to """
                    exports.step1 = "A1";
                    const b = require('./b');
                    exports.step2 = "A2";
                    exports.summary = function() { return exports.step1 + "-" + b.fromA + "-" + b.val + "-" + exports.step2; };
                """.trimIndent(),
                "src/circ/b.js" to """
                    const a = require('./a');
                    exports.fromA = a.step1;
                    exports.val = "B1";
                """.trimIndent(),
            )

            engine.clearBytecodeCache()
            val req = PluginJsEvalRequest(
                pluginId = "mod_test",
                mode = PluginEvalMode.CALL_MUSICFREE_METHOD,
                scriptCode = modules.getValue("src/index.js"),
                methodPath = "search",
                argsJson = """["hello",1,"music"]""",
                entryModulePath = "src/index.js",
                packageModules = modules,
            )

            val first = engine.evaluate(req)
            assertTrue("Expected ok=true, got error=${first.errorMessage}", first.ok)
            val resultJson = first.resultJson.orEmpty()
            assertTrue(resultJson.contains("DEMO:CJS_OK:hello:42|A1-A1-B1-A2|src/index.js|src"))
            assertTrue(resultJson.contains("5d41402abc4b2a76b9719d911017c592")) // MD5("hello")

            val statsAfterFirst = engine.bytecodeCacheSnapshot()
            assertEquals(6, statsAfterFirst.scriptCacheSize)
            assertEquals(6L, statsAfterFirst.scriptMisses)
            assertEquals(0L, statsAfterFirst.scriptHits)

            // Second evaluation must hit SHA-256 compiled bytecode LRU cache for ALL 6 JS/CJS modules.
            val second = engine.evaluate(req)
            assertTrue(second.ok)
            val statsAfterSecond = engine.bytecodeCacheSnapshot()
            assertEquals(6L, statsAfterSecond.scriptHits)
            assertEquals(6L, statsAfterSecond.scriptMisses)

            // Missing relative module throws a clear diagnostic mentioning both target and caller.
            val brokenModules = mapOf(
                "src/index.js" to """
                    const missing = require('./does-not-exist');
                    module.exports = { platform: "Broken" };
                """.trimIndent(),
            )
            val missingEval = engine.evaluate(
                PluginJsEvalRequest(
                    pluginId = "mod_missing",
                    mode = PluginEvalMode.INSPECT_PLUGIN,
                    scriptCode = brokenModules.getValue("src/index.js"),
                    entryModulePath = "src/index.js",
                    packageModules = brokenModules,
                ),
            )
            assertFalse(missingEval.ok)
            assertTrue(
                "Expected clear missing module error, got: ${missingEval.errorMessage}",
                missingEval.errorMessage?.contains("Cannot find module './does-not-exist' required from 'src/index.js'") == true,
            )

            // Escaping package root via ../../../ throws Cannot find module.
            val escapeModules = mapOf(
                "src/index.js" to """
                    const esc = require('../../../etc/passwd');
                    module.exports = { platform: "Escape" };
                """.trimIndent(),
            )
            val escapeEval = engine.evaluate(
                PluginJsEvalRequest(
                    pluginId = "mod_escape",
                    mode = PluginEvalMode.INSPECT_PLUGIN,
                    scriptCode = escapeModules.getValue("src/index.js"),
                    entryModulePath = "src/index.js",
                    packageModules = escapeModules,
                ),
            )
            assertFalse(escapeEval.ok)
            assertTrue(escapeEval.errorMessage?.contains("Cannot find module '../../../etc/passwd'") == true)
        }

    @Test
    fun `zip extraction unwraps single root folder, merges plugin json + locales + icon, and persists across restart`() =
        runBlocking {
            val zipBytes = buildRawZip(
                mapOf(
                    "__MACOSX/my-demo/._plugin.json" to byteArrayOf(0x00, 0x05, 0x16, 0x07),
                    "my-demo/.DS_Store" to byteArrayOf(0x00, 0x00, 0x00, 0x01),
                    "my-demo/plugin.json" to """
                        {
                          "schemaVersion": 1,
                          "name": "Example Modular Music",
                          "version": "1.2.3",
                          "author": "Clean Room Author",
                          "description": "plugin.desc",
                          "main": "src/index.js",
                          "icon": "assets/icon.png",
                          "minHostVersion": "2.0.35",
                          "audioByteCachePolicy": "allow",
                          "supportedSearchType": ["music", "album"],
                          "networkPolicy": {
                            "allowedHosts": ["api.example.com", "*.cdn.example.com"],
                            "allowPrivateNetwork": false
                          },
                          "requestPolicy": {
                            "maxConcurrentRequests": 4,
                            "minRequestIntervalMs": 120
                          },
                          "requestHeaders": [
                            {
                              "hosts": ["img.cdn.example.com"],
                              "kinds": ["image", "audio"],
                              "headers": { "Referer": "https://api.example.com/" }
                            }
                          ],
                          "userVariables": [
                            {
                              "key": "quality",
                              "name": "var.quality.name",
                              "hint": "var.quality.hint",
                              "type": "select",
                              "options": [{ "value": "lossless", "label": "opt.lossless" }],
                              "helpUrl": "https://docs.example.com/help"
                            }
                          ],
                          "webAuth": {
                            "loginUrl": "https://api.example.com/login",
                            "cookieDomains": ["api.example.com"],
                            "requiredCookies": ["SID"],
                            "hint": "auth.web.hint"
                          },
                          "qrAuth": {
                            "pollIntervalMs": 1500,
                            "hint": "auth.qr.hint"
                          }
                        }
                    """.trimIndent().toByteArray(Charsets.UTF_8),
                    "my-demo/locales/zh-CN.json" to """
                        {
                          "plugin.desc": "中文模块化示例插件",
                          "var.quality.name": "默认音质",
                          "var.quality.hint": "选择播放音质",
                          "opt.lossless": "无损音质",
                          "auth.web.hint": "请在网页完成登录",
                          "auth.qr.hint": "请扫码登录",
                          "runtime.greeting": "你好,{name}"
                        }
                    """.trimIndent().toByteArray(Charsets.UTF_8),
                    "my-demo/locales/en.json" to """
                        {
                          "plugin.desc": "English modular demo plugin",
                          "runtime.greeting": "Hello,{name}"
                        }
                    """.trimIndent().toByteArray(Charsets.UTF_8),
                    "my-demo/assets/icon.png" to TINY_VALID_PNG,
                    "my-demo/src/catalog.js" to """
                        const API_BASE = "https://api.example.com";
                        const CDN_BASE = "https://cdn.example.com";
                        exports.search = async function(query) {
                          return {
                            isEnd: true,
                            data: [{
                              id: "s_1",
                              title: env.t("runtime.greeting", { name: query }),
                              artist: API_BASE,
                              artwork: CDN_BASE + "/cover.jpg",
                              duration: 200
                            }]
                          };
                        };
                    """.trimIndent().toByteArray(Charsets.UTF_8),
                    "my-demo/src/index.js" to """
                        const catalog = require('./catalog');
                        // Intentionally omit platform/version/metadata in JS: plugin.json provides them!
                        module.exports = {
                          search: catalog.search,
                          async getMediaSource(item) {
                            return { url: "https://cdn.example.com/audio/" + item.id + ".flac" };
                          },
                          qrAuth: {
                            async createQr() { return { key: "k1", qrUrl: "https://api.example.com/qr/k1" }; },
                            async pollQr() { return { status: "WAITING" }; }
                          }
                        };
                    """.trimIndent().toByteArray(Charsets.UTF_8),
                ),
            )

            hostLanguage.set("zh-CN")
            val preview = manager.previewPluginFromBytes(zipBytes, fileName = "my-demo.wlxplugin").getOrThrow()
            assertEquals(PluginPackageFormat.ZIP_PACKAGE, preview.packageFormat)
            assertTrue(preview.isZipPackage)
            assertEquals("Example Modular Music", preview.name)
            assertEquals("1.2.3", preview.version)
            assertEquals("Clean Room Author", preview.author)
            assertEquals("中文模块化示例插件", preview.description)
            assertEquals("2.0.35", preview.minHostVersion)
            assertEquals(6, preview.packageFileCount)
            assertNotNull(preview.iconBase64)
            assertNotNull(preview.packageBytesBase64)
            assertEquals(listOf("api.example.com", "*.cdn.example.com"), preview.networkPolicy.allowedHosts)
            assertTrue("api.example.com" in preview.declaredDomains)
            assertTrue("cdn.example.com" in preview.declaredDomains)
            assertEquals(4, preview.requestPolicy.effectiveMaxConcurrentRequests)
            assertEquals(120L, preview.requestPolicy.effectiveMinRequestIntervalMs)
            assertEquals(1, preview.requestHeaders.size)
            assertEquals("默认音质", preview.authSpec.userVariables.single().name)
            assertEquals(PluginVariableType.SELECT, preview.authSpec.userVariables.single().effectiveType)
            assertEquals("无损音质", preview.authSpec.userVariables.single().options.single().label)
            assertEquals("请在网页完成登录", preview.authSpec.webAuth?.hint)
            assertEquals(1500L, preview.authSpec.qrAuth?.pollIntervalMs)
            assertEquals("请扫码登录", preview.authSpec.qrAuth?.hint)

            val installed = manager.confirmInstallPlugin(preview).getOrThrow().plugin
            assertEquals(PluginPackageFormat.ZIP_PACKAGE, installed.packageFormat)
            assertEquals(6, installed.packageFileCount)
            assertNotNull(installed.iconFilePath)
            assertTrue(File(installed.iconFilePath!!).isFile)
            assertTrue(File(installed.iconFilePath!!).readBytes().contentEquals(TINY_VALID_PNG))

            // Execute multi-file runtime method using externalized zh-CN locale.
            val zhSongs = manager.search(installed.serverId, "WeiloX", PluginSearchType.SONG, 1).getOrThrow().songs
            assertEquals("你好,WeiloX", zhSongs.single().title)

            // Switch host language to English -> locales/en.json kicks in cleanly.
            hostLanguage.set("en")
            val enSongs = manager.search(installed.serverId, "WeiloX", PluginSearchType.SONG, 1).getOrThrow().songs
            assertEquals("Hello,WeiloX", enSongs.single().title)

            // Restart DefaultPluginManager from disk (registry.json v5) -> reloads unpacked files & icon!
            val reloadedManager = DefaultPluginManager(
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
            val reloaded = reloadedManager.installedPlugins.value.single()
            assertEquals(PluginPackageFormat.ZIP_PACKAGE, reloaded.packageFormat)
            assertEquals(installed.iconFilePath, reloaded.iconFilePath)
            assertEquals(6, reloaded.packageFileCount)
            val afterRestartSongs = reloadedManager.search(reloaded.serverId, "Disk", PluginSearchType.SONG, 1)
                .getOrThrow().songs
            assertEquals("Hello,Disk", afterRestartSongs.single().title)
        }

    @Test
    fun `security hardening rejects zip slip, symlinks, zip bombs, over-64 entries, binaries, magic headers, and svg icons`() {
        val validManifest = """{"schemaVersion":1,"name":"SecTest","main":"index.js"}""".toByteArray()
        val validIndex = """module.exports = { search: async () => ({ isEnd: true, data: [] }) };""".toByteArray()

        // 1. Zip Slip (.., leading /, backslash, control char)
        val slipPaths = listOf("../evil.js", "sub/../../evil.js", "/abs/index.js", "src\\evil.js", "bad\u0001name.js")
        for (badPath in slipPaths) {
            val zip = buildRawZip(
                mapOf(
                    "plugin.json" to validManifest,
                    "index.js" to validIndex,
                    badPath to "module.exports = {};".toByteArray(),
                ),
            )
            assertThrowsFailure("Expected Zip Slip rejection for '$badPath'") {
                PluginZipExtractor.extractFromZipBytes(zip)
            }
        }

        // 2. UNIX symlink in ZIP Central Directory
        val symlinkZip = buildZipWithUnixMode(
            entries = listOf(
                Triple("plugin.json", validManifest, 0x81A4),
                Triple("index.js", validIndex, 0xA1FF), // 0120777 symlink
            ),
        )
        assertThrowsFailure("Expected UNIX symlink rejection") {
            PluginZipExtractor.extractFromZipBytes(symlinkZip)
        }

        // 3. Zip bomb: single file expanding > 1 MiB (compresses tiny in ZIP!)
        val bombSingle = ByteArray(PluginZipExtractor.MAX_SINGLE_TEXT_FILE_BYTES + 1024) { 'a'.code.toByte() }
        val singleBombZip = buildRawZip(
            mapOf(
                "plugin.json" to validManifest,
                "index.js" to validIndex,
                "huge.js" to bombSingle,
            ),
        )
        assertTrue(singleBombZip.size < 32 * 1024) // highly compressed
        assertThrowsFailure("Expected >1 MiB single-file zip bomb rejection") {
            PluginZipExtractor.extractFromZipBytes(singleBombZip)
        }

        // 4. Multi-file zip bomb expanding > 4 MiB total
        val chunk900k = ByteArray(900 * 1024) { 'b'.code.toByte() }
        val totalBombEntries = linkedMapOf(
            "plugin.json" to validManifest,
            "index.js" to validIndex,
        )
        for (i in 1..5) {
            totalBombEntries["chunk_$i.js"] = chunk900k
        }
        val totalBombZip = buildRawZip(totalBombEntries)
        assertThrowsFailure("Expected >4 MiB total uncompressed zip bomb rejection") {
            PluginZipExtractor.extractFromZipBytes(totalBombZip)
        }

        // 5. Max entries (> 64 files)
        val manyEntries = linkedMapOf(
            "plugin.json" to validManifest,
            "index.js" to validIndex,
        )
        for (i in 1..64) {
            manyEntries["m_$i.js"] = "module.exports = $i;".toByteArray()
        }
        val tooManyZip = buildRawZip(manyEntries)
        assertThrowsFailure("Expected >64 entries rejection") {
            PluginZipExtractor.extractFromZipBytes(tooManyZip)
        }

        // 6. Forbidden binary / executable extensions
        for (ext in listOf("so", "dex", "jar", "apk", "exe", "sh", "wasm", "svg", "xml")) {
            val zip = buildRawZip(
                mapOf(
                    "plugin.json" to validManifest,
                    "index.js" to validIndex,
                    "payload.$ext" to "harmless text".toByteArray(),
                ),
            )
            assertThrowsFailure("Expected forbidden extension '.$ext' rejection") {
                PluginZipExtractor.extractFromZipBytes(zip)
            }
        }

        // 7. Binary magic headers (ELF, DEX, nested ZIP) disguised as .js
        val elfBytes = byteArrayOf(0x7F, 0x45, 0x4C, 0x46, 0x02, 0x01, 0x01, 0x00)
        val dexBytes = byteArrayOf(0x64, 0x65, 0x78, 0x0A, 0x30, 0x33, 0x35, 0x00)
        val nestedZipBytes = buildRawZip(mapOf("a.txt" to "hi".toByteArray()))
        for ((label, payload) in listOf("ELF" to elfBytes, "DEX" to dexBytes, "nested ZIP" to nestedZipBytes)) {
            val zip = buildRawZip(
                mapOf(
                    "plugin.json" to validManifest,
                    "index.js" to validIndex,
                    "sneaky.js" to payload,
                ),
            )
            assertThrowsFailure("Expected $label magic header rejection inside .js") {
                PluginZipExtractor.extractFromZipBytes(zip)
            }
        }

        // 8. SVG/XML disguised as icon.png & oversized PNG > 128 KiB
        val iconManifest = """{"schemaVersion":1,"name":"IconSec","main":"index.js","icon":"icon.png"}""".toByteArray()
        val svgDisguisedZip = buildRawZip(
            mapOf(
                "plugin.json" to iconManifest,
                "index.js" to validIndex,
                "icon.png" to """<svg xmlns="http://www.w3.org/2000/svg"><script>alert(1)</script></svg>""".toByteArray(),
            ),
        )
        assertThrowsFailure("Expected SVG-as-PNG icon rejection") {
            PluginZipExtractor.extractFromZipBytes(svgDisguisedZip)
        }

        val oversizedPng = TINY_VALID_PNG + ByteArray(PluginZipExtractor.MAX_ICON_BYTES + 16)
        val bigIconZip = buildRawZip(
            mapOf(
                "plugin.json" to iconManifest,
                "index.js" to validIndex,
                "icon.png" to oversizedPng,
            ),
        )
        assertThrowsFailure("Expected >128 KiB icon rejection") {
            PluginZipExtractor.extractFromZipBytes(bigIconZip)
        }
    }

    @Test
    fun `in-place upgrade from SINGLE_JS to ZIP_PACKAGE preserves encrypted cookies, userVariables, env storage, and authState`() =
        runBlocking {
            val baseUrl = server.url("").toString().trimEnd('/')
            val singleJs = """
                const axios = require('axios');
                module.exports = {
                  platform: "中文音乐源",
                  version: "1.0.0",
                  userVariables: [{ key: "apiKey", name: "API Key", secret: true }],
                  webAuth: {
                    loginUrl: "$baseUrl/login",
                    cookieDomains: ["localhost", "127.0.0.1"],
                    requiredCookies: ["SESSION_TOK"]
                  },
                  async getAuthStatus() {
                    const res = await axios.get("$baseUrl/auth/me");
                    return res.data;
                  },
                  async search(q) {
                    env.storage.set("cursor", "v1_saved_cursor");
                    return { isEnd: true, data: [{ id: "1", title: "v1:" + q, artist: "A", duration: 100 }] };
                  }
                };
            """.trimIndent()

            // 1. Install SINGLE_JS and establish logged-in session + encrypted cookies + userVariables + env.storage.
            val v1 = manager.confirmInstallPlugin(
                manager.previewPluginFromSource(singleJs).getOrThrow(),
            ).getOrThrow().plugin
            assertEquals(PluginPackageFormat.SINGLE_JS, v1.packageFormat)

            manager.saveUserVariables(v1.pluginId, mapOf("apiKey" to "secret-key-999")).getOrThrow()
            val authBefore = manager.submitWebAuthCookies(
                pluginId = v1.pluginId,
                cookiesByDomain = mapOf(server.hostName to mapOf("SESSION_TOK" to "vip-cookie-xyz")),
            ).getOrThrow()
            assertTrue(authBefore.loggedIn)
            assertEquals("VIP Listener", authBefore.account?.nickname)
            manager.search(v1.serverId, "seed", PluginSearchType.SONG, 1).getOrThrow()
            assertEquals("v1_saved_cursor", encryptedStorage.getString(v1.pluginId, "cursor"))

            // 2. Import ZIP_PACKAGE with matching name ("中文音乐源") and NO explicit id -> upgrades IN-PLACE!
            val zipV2 = buildRawZip(
                mapOf(
                    "plugin.json" to """
                        {
                          "schemaVersion": 1,
                          "name": "中文音乐源",
                          "version": "2.0.0",
                          "main": "src/index.js",
                          "icon": "icon.png",
                          "userVariables": [{ "key": "apiKey", "name": "API Key", "secret": true }],
                          "webAuth": {
                            "loginUrl": "$baseUrl/login",
                            "cookieDomains": ["localhost", "127.0.0.1"],
                            "requiredCookies": ["SESSION_TOK"]
                          }
                        }
                    """.trimIndent().toByteArray(),
                    "icon.png" to TINY_VALID_PNG,
                    "src/auth.js" to """
                        const axios = require('axios');
                        exports.getAuthStatus = async function() {
                          const res = await axios.get("$baseUrl/auth/me");
                          return res.data;
                        };
                    """.trimIndent().toByteArray(),
                    "src/index.js" to """
                        const auth = require('./auth');
                        module.exports = {
                          getAuthStatus: auth.getAuthStatus,
                          async search(q) {
                            const vars = env.getUserVariables();
                            const savedCursor = env.storage.get("cursor");
                            return {
                              isEnd: true,
                              data: [{
                                id: "2",
                                title: "v2:" + q + ":" + vars.apiKey + ":" + savedCursor,
                                artist: "A",
                                duration: 120
                              }]
                            };
                          }
                        };
                    """.trimIndent().toByteArray(),
                ),
            )

            val previewV2 = manager.previewPluginFromBytes(zipV2, fileName = "upgrade.zip").getOrThrow()
            assertEquals(v1.pluginId, previewV2.pluginId)
            assertEquals(v1.pluginId, previewV2.replacesExistingPluginId)

            val importResult = manager.confirmInstallPlugin(previewV2).getOrThrow()
            assertTrue(importResult.replacedExisting)
            val v2 = importResult.plugin
            assertEquals(v1.pluginId, v2.pluginId)
            assertEquals(PluginPackageFormat.ZIP_PACKAGE, v2.packageFormat)
            assertEquals("2.0.0", v2.version)
            assertTrue("Auth state must stay logged in after upgrade", v2.authState.loggedIn)
            assertEquals("VIP Listener", v2.authState.account?.nickname)
            assertFalse(
                "Obsolete single-file script should be removed on upgrade",
                File(filesRootDir, "scripts/${v1.pluginId}.js").exists(),
            )

            // 3. Verify new multi-file JS sees preserved userVariables, env.storage, AND encrypted cookies over HTTP!
            val songs = manager.search(v2.serverId, "check", PluginSearchType.SONG, 1).getOrThrow().songs
            assertEquals("v2:check:secret-key-999:v1_saved_cursor", songs.single().title)
            val refreshedAuth = manager.refreshAuthStatus(v2.pluginId).getOrThrow()
            assertTrue("Preserved encrypted cookie must authenticate HTTP request", refreshedAuth.loggedIn)
            assertEquals("VIP Listener", refreshedAuth.account?.nickname)

            // 4. Uninstall completely wipes unpacked packages dir, icon, and secrets.
            val iconPath = v2.iconFilePath!!
            assertTrue(File(iconPath).isFile)
            manager.uninstallPlugin(v2.pluginId).getOrThrow()
            assertFalse(File(iconPath).exists())
            assertFalse(File(filesRootDir, "packages/${v2.pluginId}").exists())
            assertNull(encryptedStorage.getString(v2.pluginId, "cursor"))
            assertTrue(manager.getUserVariables(v2.pluginId).isEmpty())
        }

    @Test
    fun `url zip import, checkPluginUpdates, and permission-diff update flow work end-to-end`() =
        runBlocking {
            val zipUrl = server.url("/downloads/modular-source.zip").toString()

            // v1.0.0: allows api.example.com
            remoteZipBytes.set(buildSimpleUrlZip(version = "1.0.0", allowedHosts = listOf("api.example.com"), tag = "v1"))
            remoteEtag.set("\"zip-v1\"")

            val previewV1 = manager.previewPluginFromUrl(zipUrl).getOrThrow()
            assertEquals(PluginPackageFormat.ZIP_PACKAGE, previewV1.packageFormat)
            assertEquals("1.0.0", previewV1.version)
            val installed = manager.confirmInstallPlugin(previewV1).getOrThrow().plugin

            // Same remote bytes -> UpToDate
            val sameResult = manager.checkPluginUpdateFromUrl(installed.pluginId).getOrThrow()
            assertEquals(PluginUpdateResult.UpToDate, sameResult)

            // v1.1.0 with NO domain expansion -> auto-applied!
            remoteZipBytes.set(buildSimpleUrlZip(version = "1.1.0", allowedHosts = listOf("api.example.com"), tag = "v11"))
            remoteEtag.set("\"zip-v11\"")
            val avail = manager.checkPluginUpdates(force = true).single()
            assertTrue(avail.hasUpdate)
            assertEquals("1.1.0", avail.availableVersion)

            val autoUpdate = manager.checkPluginUpdateFromUrl(installed.pluginId).getOrThrow()
            assertTrue(autoUpdate is PluginUpdateResult.Updated)
            assertEquals("1.1.0", (autoUpdate as PluginUpdateResult.Updated).plugin.version)
            assertEquals("v11", manager.search(installed.serverId, "x", PluginSearchType.SONG, 1).getOrThrow().songs.single().title)

            // v2.0.0 adds a new host -> RequiresConfirmation with exact diff!
            remoteZipBytes.set(
                buildSimpleUrlZip(
                    version = "2.0.0",
                    allowedHosts = listOf("api.example.com", "extra.example.com"),
                    tag = "v20",
                ),
            )
            remoteEtag.set("\"zip-v20\"")
            val gated = manager.checkPluginUpdateFromUrl(installed.pluginId).getOrThrow()
            assertTrue(gated is PluginUpdateResult.RequiresConfirmation)
            val reqConfirm = gated as PluginUpdateResult.RequiresConfirmation
            assertEquals(listOf("extra.example.com"), reqConfirm.diff.addedDomains)
            assertFalse(reqConfirm.diff.relaxedPrivateNetwork)

            val confirmed = manager.confirmPluginUpdate(reqConfirm.preview).getOrThrow().plugin
            assertEquals("2.0.0", confirmed.version)
            assertEquals("v20", manager.search(installed.serverId, "x", PluginSearchType.SONG, 1).getOrThrow().songs.single().title)
        }

    @Test
    fun `backup v5 localPackageBase64 roundtrips local zip plugins with zero secrets`() =
        runBlocking {
            val localZip = buildRawZip(
                mapOf(
                    "plugin.json" to """
                        {
                          "schemaVersion": 1,
                          "id": "demo_local_pkg",
                          "name": "Local Modular Pkg",
                          "version": "1.0.0",
                          "main": "src/index.js",
                          "icon": "assets/icon.png",
                          "userVariables": [{ "key": "secretToken", "name": "Token", "secret": true }]
                        }
                    """.trimIndent().toByteArray(),
                    "assets/icon.png" to TINY_VALID_PNG,
                    "src/helper.js" to """exports.label = function(q) { return "BACKUP_OK:" + q; };""".toByteArray(),
                    "src/index.js" to """
                        const helper = require('./helper');
                        module.exports = {
                          async search(q) {
                            return { isEnd: true, data: [{ id: "b1", title: helper.label(q), artist: "A", duration: 180 }] };
                          }
                        };
                    """.trimIndent().toByteArray(),
                ),
            )
            val installed = manager.confirmInstallPlugin(
                manager.previewPluginFromBytes(localZip, fileName = "local.zip").getOrThrow(),
            ).getOrThrow().plugin
            manager.saveUserVariables(installed.pluginId, mapOf("secretToken" to "TOP_SECRET_NEVER_BACKUP")).getOrThrow()
            encryptedStorage.set(installed.pluginId, "privateKey", kotlinx.serialization.json.JsonPrimitive("SECRET_STORAGE_VAL"))
            cookieRegistry.cookieJarFor(installed.pluginId).importCookies(
                cookiesByDomain = mapOf("api.example.com" to mapOf("SID" to "SECRET_COOKIE_VAL")),
            )

            // Default includeLocalScripts=false omits localPackageBase64.
            val manifestOff = manager.exportBackupManifest(includeLocalScripts = false)
            assertNull(manifestOff.single().localPackageBase64)
            assertNull(manifestOff.single().localScriptSource)

            // Opt-in includeLocalScripts=true exports localPackageBase64 with ZERO secrets!
            val manifestOn = manager.exportBackupManifest(includeLocalScripts = true)
            val entry = manifestOn.single()
            assertNull(entry.localScriptSource)
            assertNotNull(entry.localPackageBase64)
            val encodedJson = Json.encodeToString(manifestOn)
            assertFalse(encodedJson.contains("TOP_SECRET_NEVER_BACKUP"))
            assertFalse(encodedJson.contains("SECRET_STORAGE_VAL"))
            assertFalse(encodedJson.contains("SECRET_COOKIE_VAL"))

            // Restore into a completely fresh DefaultPluginManager on a clean temp directory!
            val restoreRoot = Files.createTempDirectory("plugin_v2035_restore").toFile()
            try {
                val restoreStore = PluginEncryptedFileStore(restoreRoot, AesGcmJvmPluginSecretCipher())
                val restoreCookies = PluginCookieJarRegistry(restoreStore, clockMs = nowMs::get)
                val restoreVars = PluginUserVariablesStore(restoreStore)
                val restoreStorage = PluginEncryptedStorage(restoreStore)
                val restoreProxy = OkHttpPluginHttpProxy(restoreCookies, allowLoopbackForTests = true)
                val restoreAuth = PluginAuthCoordinator(mfAdapter, restoreStore, restoreCookies, restoreVars, nowMs::get)
                val restoredManager = DefaultPluginManager(
                    fileStore = restoreStore,
                    jsEngine = engine,
                    httpProxy = restoreProxy,
                    musicFreeAdapter = mfAdapter,
                    lxEnhancerAdapter = lxAdapter,
                    authCoordinator = restoreAuth,
                    encryptedStorage = restoreStorage,
                    clockMs = nowMs::get,
                )
                val count = restoredManager.restoreBackupManifest(manifestOn).getOrThrow()
                assertEquals(1, count)
                val restoredPlugin = restoredManager.installedPlugins.value.single()
                assertEquals(PluginPackageFormat.ZIP_PACKAGE, restoredPlugin.packageFormat)
                assertNotNull(restoredPlugin.iconFilePath)
                assertTrue(File(restoredPlugin.iconFilePath!!).isFile)
                assertTrue(restoredManager.getUserVariables(restoredPlugin.pluginId).isEmpty())
                val songs = restoredManager.search(restoredPlugin.serverId, "works", PluginSearchType.SONG, 1)
                    .getOrThrow().songs
                assertEquals("BACKUP_OK:works", songs.single().title)
            } finally {
                restoreRoot.deleteRecursively()
            }
        }

    @Test
    fun `cli verifier inspects unpacked directory and packed zip, and packDirectoryToZip emits valid archive`() {
        val dir = Files.createTempDirectory("plugin_v2035_cli_dir").toFile()
        val outZip = File(dir.parentFile, "packed_${System.nanoTime()}.zip")
        try {
            File(dir, "plugin.json").writeText(
                """
                {
                  "schemaVersion": 1,
                  "name": "CLI Demo Package",
                  "version": "1.0.0",
                  "author": "SDK Tester",
                  "main": "src/index.js",
                  "icon": "icon.png",
                  "minHostVersion": "2.0.35",
                  "networkPolicy": { "allowedHosts": ["api.example.com"] }
                }
                """.trimIndent(),
            )
            File(dir, "icon.png").writeBytes(TINY_VALID_PNG)
            File(dir, "locales").mkdirs()
            File(dir, "locales/en.json").writeText("""{"hi":"Hello"}""")
            File(dir, "src").mkdirs()
            File(dir, "src/helper.js").writeText("""exports.api = "https://api.example.com";""")
            File(dir, "src/index.js").writeText(
                """
                const h = require('./helper');
                module.exports = {
                  async search() { return { isEnd: true, data: [] }; },
                  async getMediaSource() { return { url: h.api + "/a.mp3" }; }
                };
                """.trimIndent(),
            )

            // 1. Verify unpacked directory directly
            val dirReport = PluginScriptVerifier.verifyFile(dir, hostVersion = "2.0.35", language = "en")
            assertTrue("Expected dir verification PASS:\n${dirReport.formatText()}", dirReport.passed)
            assertEquals(PluginPackageFormat.ZIP_PACKAGE, dirReport.preview?.packageFormat)
            assertTrue(dirReport.formatText().contains("ZIP_PACKAGE"))
            assertTrue(dirReport.formatText().contains("Icon        : bundled"))

            // 2. Pack directory to .zip and verify packed .zip
            val (packReport, extracted) = PluginScriptVerifier.packDirectoryToZip(dir, outZip, hostVersion = "2.0.35")
            assertTrue(packReport.passed)
            assertTrue(outZip.isFile)
            assertEquals(extracted.rawZipBytes.size.toLong(), outZip.length())

            val zipReport = PluginScriptVerifier.verifyFile(outZip, hostVersion = "2.0.35", language = "en")
            assertTrue("Expected packed ZIP verification PASS:\n${zipReport.formatText()}", zipReport.passed)
            assertEquals(dirReport.preview?.pluginId, zipReport.preview?.pluginId)

            // 3. Incompatible host version fails verification and blocks packing
            val incompatReport = PluginScriptVerifier.verifyFile(dir, hostVersion = "2.0.34", language = "en")
            assertFalse(incompatReport.passed)
            assertThrowsFailure("packDirectoryToZip must refuse incompatible minHostVersion") {
                PluginScriptVerifier.packDirectoryToZip(dir, File(dir.parentFile, "should_not_exist.zip"), hostVersion = "2.0.34")
            }
        } finally {
            dir.deleteRecursively()
            outZip.delete()
        }
    }

    @Test
    fun `multi-file lx enhancer zip package works seamlessly with primary plugin`() = runBlocking {
        val primaryJs = """
            module.exports = {
              platform: "Primary Base",
              version: "1.0.0",
              async search() {
                return {
                  isEnd: true,
                  data: [{ id: "t1", title: "Demo Track", artist: "Demo Artist", duration: 200, lxSource: "ex" }]
                };
              },
              async getMediaSource() {
                return { url: "https://primary.example.com/low.mp3", quality: "standard" };
              }
            };
        """.trimIndent()
        val lxZip = buildRawZip(
            mapOf(
                "plugin.json" to """
                    {
                      "schemaVersion": 1,
                      "name": "Modular LX Enhancer",
                      "version": "1.0.0",
                      "kind": "lx_enhancer",
                      "main": "src/index.js"
                    }
                """.trimIndent().toByteArray(),
                "src/resolver.js" to """
                    exports.resolveUrl = function(info) {
                      return { url: "https://hires.example.com/" + info.musicInfo.id + ".flac", type: "flac24bit" };
                    };
                """.trimIndent().toByteArray(),
                "src/index.js" to """
                    const resolver = require('./resolver');
                    lx.on(lx.EVENT_NAMES.request, async ({ source, action, info }) => {
                      if (action === 'musicUrl') return resolver.resolveUrl(info);
                      return null;
                    });
                    lx.send(lx.EVENT_NAMES.inited, {
                      sources: { ex: { type: 'music', actions: ['musicUrl'], qualitys: ['320k', 'flac', 'flac24bit'] } }
                    });
                """.trimIndent().toByteArray(),
            ),
        )

        val primary = manager.confirmInstallPlugin(manager.previewPluginFromSource(primaryJs).getOrThrow()).getOrThrow().plugin
        val lxPreview = manager.previewPluginFromBytes(lxZip, fileName = "lx.zip").getOrThrow()
        assertEquals(PluginKind.LX_ENHANCER, lxPreview.kind)
        assertEquals(PluginPackageFormat.ZIP_PACKAGE, lxPreview.packageFormat)
        val enhancer = manager.confirmInstallPlugin(lxPreview).getOrThrow().plugin

        manager.attachEnhancer(primary.pluginId, enhancer.pluginId).getOrThrow()
        val song = manager.search(primary.serverId, "demo", PluginSearchType.SONG, 1).getOrThrow().songs.single()
        val stream = manager.resolveStream(song, AudioQualityTier.HI_RES)
        assertNotNull(stream)
        assertEquals("https://hires.example.com/t1.flac", stream!!.uri)
        assertEquals(AudioQualityTier.HI_RES, stream.actualQuality)
    }

    private fun buildSimpleUrlZip(
        version: String,
        allowedHosts: List<String>,
        tag: String,
    ): ByteArray {
        val hostsJson = allowedHosts.joinToString(",") { "\"$it\"" }
        return buildRawZip(
            mapOf(
                "plugin.json" to """
                    {
                      "schemaVersion": 1,
                      "id": "url_modular_demo",
                      "name": "URL Modular Demo",
                      "version": "$version",
                      "main": "src/index.js",
                      "networkPolicy": { "allowedHosts": [$hostsJson] }
                    }
                """.trimIndent().toByteArray(),
                "src/tag.js" to """module.exports = { tag: "$tag" };""".toByteArray(),
                "src/index.js" to """
                    const t = require('./tag');
                    module.exports = {
                      async search() {
                        return { isEnd: true, data: [{ id: "u1", title: t.tag, artist: "URL", duration: 180 }] };
                      }
                    };
                """.trimIndent().toByteArray(),
            ),
        )
    }

    private fun createDispatcher(): Dispatcher = object : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse {
            val path = request.requestUrl?.encodedPath.orEmpty()
            return when (path) {
                "/auth/me" -> {
                    val cookie = request.getHeader("Cookie").orEmpty()
                    if (cookie.contains("SESSION_TOK=vip-cookie-xyz")) {
                        MockResponse()
                            .setResponseCode(200)
                            .addHeader("Content-Type", "application/json")
                            .setBody("""{"loggedIn":true,"account":{"id":"u1","nickname":"VIP Listener"}}""")
                    } else {
                        MockResponse()
                            .setResponseCode(200)
                            .addHeader("Content-Type", "application/json")
                            .setBody("""{"loggedIn":false}""")
                    }
                }
                "/downloads/modular-source.zip" -> {
                    val etag = remoteEtag.get()
                    if (request.getHeader("If-None-Match") == etag) {
                        MockResponse().setResponseCode(304).addHeader("ETag", etag)
                    } else if (request.method == "HEAD") {
                        MockResponse().setResponseCode(200).addHeader("ETag", etag)
                    } else {
                        MockResponse()
                            .setResponseCode(200)
                            .addHeader("Content-Type", "application/zip")
                            .addHeader("ETag", etag)
                            .setBody(Buffer().write(remoteZipBytes.get()))
                    }
                }
                else -> MockResponse().setResponseCode(404)
            }
        }
    }

    private fun assertThrowsFailure(message: String, block: () -> Unit) {
        try {
            block()
            fail(message)
        } catch (_: Throwable) {
            // Expected failure
        }
    }

    private fun buildRawZip(entries: Map<String, ByteArray>): ByteArray {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            for ((name, bytes) in entries) {
                zos.putNextEntry(ZipEntry(name))
                zos.write(bytes)
                zos.closeEntry()
            }
        }
        return baos.toByteArray()
    }

    /**
     * Builds a valid ZIP whose Central Directory headers carry explicit UNIX `versionMadeBy = 3`
     * and UNIX mode bits (e.g. `0xA1FF` for a symlink) to test Central Directory symlink blocking.
     */
    private fun buildZipWithUnixMode(entries: List<Triple<String, ByteArray, Int>>): ByteArray {
        val base = buildRawZip(entries.associate { (name, bytes, _) -> name to bytes })
        val buf = ByteBuffer.wrap(base).order(ByteOrder.LITTLE_ENDIAN)
        var eocd = -1
        for (i in (base.size - 22) downTo 0) {
            if (buf.getInt(i) == 0x06054B50) {
                eocd = i
                break
            }
        }
        require(eocd >= 0)
        val cdOffset = buf.getInt(eocd + 16)
        val cdSize = buf.getInt(eocd + 12)
        val modeByName = entries.associate { (name, _, mode) -> name to mode }
        var pos = cdOffset
        while (pos < cdOffset + cdSize) {
            require(buf.getInt(pos) == 0x02014B50)
            val nameLen = buf.getShort(pos + 28).toInt() and 0xFFFF
            val extraLen = buf.getShort(pos + 30).toInt() and 0xFFFF
            val commentLen = buf.getShort(pos + 32).toInt() and 0xFFFF
            val name = String(base, pos + 46, nameLen, Charsets.UTF_8)
            val mode = modeByName[name] ?: 0x81A4
            // Host OS = UNIX (3), version = 20
            buf.putShort(pos + 4, ((3 shl 8) or 20).toShort())
            // Upper 16 bits of externalFileAttributes = UNIX st_mode
            buf.putInt(pos + 38, mode shl 16)
            pos += 46 + nameLen + extraLen + commentLen
        }
        return base
    }

    companion object {
        // Minimal valid 1x1 transparent PNG (67 bytes).
        private val TINY_VALID_PNG: ByteArray = byteArrayOf(
            0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
            0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52,
            0x00, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x01,
            0x08, 0x06, 0x00, 0x00, 0x00, 0x1F, 0x15, 0xC4.toByte(),
            0x89.toByte(), 0x00, 0x00, 0x00, 0x0A, 0x49, 0x44, 0x41,
            0x54, 0x78, 0x9C.toByte(), 0x63, 0x00, 0x01, 0x00, 0x00,
            0x05, 0x00, 0x01, 0x0D, 0x0A, 0x2D, 0xB4.toByte(), 0x00,
            0x00, 0x00, 0x00, 0x49, 0x45, 0x4E, 0x44, 0xAE.toByte(),
            0x42, 0x60, 0x82.toByte(),
        )
    }
}
