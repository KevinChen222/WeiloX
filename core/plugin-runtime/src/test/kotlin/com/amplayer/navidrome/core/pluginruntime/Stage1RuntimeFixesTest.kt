package com.amplayer.navidrome.core.pluginruntime

import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.pluginruntime.adapter.LxEnhancerAdapter
import com.amplayer.navidrome.core.pluginruntime.adapter.MusicFreePluginAdapter
import com.amplayer.navidrome.core.pluginruntime.http.OkHttpPluginHttpProxy
import com.amplayer.navidrome.core.pluginruntime.http.PluginHttpRequest
import com.amplayer.navidrome.core.pluginruntime.pkg.PluginZipExtractor
import com.amplayer.navidrome.core.pluginruntime.sandbox.InProcessQuickJsEngine
import com.amplayer.navidrome.core.pluginruntime.security.AesGcmJvmPluginSecretCipher
import com.amplayer.navidrome.core.pluginruntime.security.PluginCookieJarRegistry
import com.amplayer.navidrome.core.pluginruntime.security.PluginEncryptedFileStore
import com.amplayer.navidrome.core.pluginruntime.verifier.PluginScriptVerifier
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.source.PluginKind
import com.amplayer.navidrome.core.source.PluginLxEnhancerInfo
import com.amplayer.navidrome.core.source.PluginVariableType
import java.io.File
import java.nio.file.Files
import java.util.Collections
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.persistentSetOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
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

class Stage1RuntimeFixesTest {

    private lateinit var tempDir: File
    private lateinit var serverA: MockWebServer
    private lateinit var serverB: MockWebServer
    private lateinit var engine: InProcessQuickJsEngine

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("stage1_runtime_fixes").toFile()
        serverA = MockWebServer()
        serverB = MockWebServer()
        val store = PluginEncryptedFileStore(tempDir, AesGcmJvmPluginSecretCipher())
        val proxy = OkHttpPluginHttpProxy(PluginCookieJarRegistry(store), allowLoopbackForTests = true)
        engine = InProcessQuickJsEngine(proxy)
    }

    @After
    fun tearDown() {
        runCatching { engine.close() }
        runCatching { serverA.shutdown() }
        runCatching { serverB.shutdown() }
        tempDir.deleteRecursively()
    }

    @Test
    fun `cross-port redirect on same host strips sensitive headers and disables cookie jar`() = runBlocking {
        val headersAtA = Collections.synchronizedMap(LinkedHashMap<String, String?>())
        val headersAtB = Collections.synchronizedMap(LinkedHashMap<String, String?>())

        serverB.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                headersAtB["Authorization"] = request.getHeader("Authorization")
                headersAtB["Proxy-Authorization"] = request.getHeader("Proxy-Authorization")
                headersAtB["Cookie"] = request.getHeader("Cookie")
                headersAtB["X-Custom"] = request.getHeader("X-Custom")
                return MockResponse()
                    .setResponseCode(200)
                    .addHeader("Set-Cookie", "UNTARGETED_PORT_COOKIE=poisoned; Path=/")
                    .setBody("cross-port-ok")
            }
        }
        serverB.start()

        serverA.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                headersAtA["Authorization"] = request.getHeader("Authorization")
                headersAtA["Proxy-Authorization"] = request.getHeader("Proxy-Authorization")
                headersAtA["Cookie"] = request.getHeader("Cookie")
                val targetUrl = "http://${serverA.hostName}:${serverB.port}/landed"
                return MockResponse()
                    .setResponseCode(302)
                    .addHeader("Location", targetUrl)
            }
        }
        serverA.start()
        assertTrue("Expected distinct ephemeral ports", serverA.port != serverB.port)

        val store = PluginEncryptedFileStore(tempDir, AesGcmJvmPluginSecretCipher())
        val cookieRegistry = PluginCookieJarRegistry(store)
        cookieRegistry.cookieJarFor("p_port").importCookies(
            cookiesByDomain = mapOf(serverA.hostName to mapOf("JAR_SID" to "jar_secret")),
        )
        val proxy = OkHttpPluginHttpProxy(cookieRegistry, allowLoopbackForTests = true)

        val resp = proxy.execute(
            PluginHttpRequest(
                pluginId = "p_port",
                url = serverA.url("/start").toString(),
                headers = mapOf(
                    "Authorization" to "Bearer origin_token",
                    "Proxy-Authorization" to "Basic proxy_token",
                    "Cookie" to "EXPLICIT_KEY=exp_val",
                    "X-Custom" to "keep_custom",
                ),
            ),
        )

        assertEquals(200, resp.status)
        assertEquals("cross-port-ok", resp.bodyText)

        // Origin port received credentials and merged cookies.
        assertEquals("Bearer origin_token", headersAtA["Authorization"])
        assertEquals("Basic proxy_token", headersAtA["Proxy-Authorization"])
        assertTrue(headersAtA["Cookie"]?.contains("JAR_SID=jar_secret") == true)
        assertTrue(headersAtA["Cookie"]?.contains("EXPLICIT_KEY=exp_val") == true)

        // Cross-port target on the same host MUST NOT receive sensitive headers or jar cookies.
        assertNull("Authorization must be stripped across port change", headersAtB["Authorization"])
        assertNull("Proxy-Authorization must be stripped across port change", headersAtB["Proxy-Authorization"])
        assertNull("Cookie must be stripped across port change", headersAtB["Cookie"])
        assertEquals("keep_custom", headersAtB["X-Custom"])

        // Cross-port Set-Cookie must not pollute the plugin's persistent CookieJar.
        val jarSnapshot = cookieRegistry.cookieJarFor("p_port").snapshotCookieMap()
        assertEquals("jar_secret", jarSnapshot["JAR_SID"])
        assertFalse("Cross-port Set-Cookie must not enter CookieJar", jarSnapshot.containsKey("UNTARGETED_PORT_COOKIE"))
    }

    @Test
    fun `same-origin redirect propagates hop-1 Set-Cookie when explicit Cookie header is merged`() = runBlocking {
        val observedCookiesByPath = Collections.synchronizedMap(LinkedHashMap<String, String?>())

        serverA.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                observedCookiesByPath[path] = request.getHeader("Cookie")
                return when (path) {
                    "/login" -> MockResponse()
                        .setResponseCode(302)
                        .addHeader("Location", serverA.url("/dashboard").toString())
                        .addHeader("Set-Cookie", "NEW_SID=fresh_from_hop1; Path=/")
                        .addHeader("Set-Cookie", "ROTATED=server_v2; Path=/")
                        .addHeader("Set-Cookie", "EPHEMERAL=; Max-Age=0; Path=/")
                    "/dashboard" -> MockResponse()
                        .setResponseCode(200)
                        .setBody("authed-dashboard")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        serverA.start()

        val store = PluginEncryptedFileStore(tempDir, AesGcmJvmPluginSecretCipher())
        val cookieRegistry = PluginCookieJarRegistry(store)
        cookieRegistry.cookieJarFor("p_same_cookie").importCookies(
            cookiesByDomain = mapOf(
                serverA.hostName to mapOf(
                    "JAR_BASE" to "base_1",
                    "KEEP_OVERRIDE" to "stale_jar",
                ),
            ),
        )
        val proxy = OkHttpPluginHttpProxy(cookieRegistry, allowLoopbackForTests = true)

        val response = proxy.execute(
            PluginHttpRequest(
                pluginId = "p_same_cookie",
                url = serverA.url("/login").toString(),
                headers = mapOf(
                    "Cookie" to "CLIENT=android; KEEP_OVERRIDE=explicit_win; ROTATED=explicit_v1; EPHEMERAL=temp",
                ),
                sendCookies = true,
            ),
        )

        assertEquals(200, response.status)
        assertEquals("authed-dashboard", response.bodyText)

        val hop2Cookies = PluginCookieJarRegistry(store)
            .let { _ ->
                com.amplayer.navidrome.core.pluginruntime.security.PluginEncryptedCookieJar
                    .parseCookieHeaderPairs(observedCookiesByPath["/dashboard"].orEmpty())
            }
        assertEquals("fresh_from_hop1", hop2Cookies["NEW_SID"])
        assertEquals("server_v2", hop2Cookies["ROTATED"])
        assertEquals("base_1", hop2Cookies["JAR_BASE"])
        assertEquals("android", hop2Cookies["CLIENT"])
        assertEquals("explicit_win", hop2Cookies["KEEP_OVERRIDE"])
        assertFalse("Expired cookie from hop-1 Max-Age=0 must be dropped", hop2Cookies.containsKey("EPHEMERAL"))

        val persisted = cookieRegistry.cookieJarFor("p_same_cookie").snapshotCookieMap()
        assertEquals("fresh_from_hop1", persisted["NEW_SID"])
        assertEquals("server_v2", persisted["ROTATED"])
    }

    @Test
    fun `DEFAULT_HOST_VERSION is single-sourced from app build gradle versionName`() {
        val appGradle = locateRepoFile("app/build.gradle.kts")
        assertNotNull("Expected to locate app/build.gradle.kts from test working directory", appGradle)
        val expectedVersion = Regex("""\bversionName\s*=\s*"([^"]+)"""")
            .find(appGradle!!.readText(Charsets.UTF_8))
            ?.groupValues
            ?.getOrNull(1)
            ?.trim()
        assertNotNull("Expected versionName in app/build.gradle.kts", expectedVersion)

        assertEquals(expectedVersion, GeneratedPluginHostBuildInfo.HOST_VERSION_NAME)
        assertEquals(expectedVersion, MusicFreePluginAdapter.DEFAULT_HOST_VERSION)
        assertEquals(expectedVersion, PluginScriptVerifier.DEFAULT_HOST_VERSION)

        val currentVersionPlugin = """
            module.exports = {
              platform: "Current Host Version Demo",
              version: "1.0.0",
              minHostVersion: "$expectedVersion",
              networkPolicy: { allowedHosts: ["api.example.com"], allowPrivateNetwork: false },
              async search() { return { isEnd: true, data: [] }; },
              async getMediaSource() { return null; }
            };
        """.trimIndent()

        // Default hostVersion parameter must accept plugins targeting the current app versionName.
        val report = PluginScriptVerifier.verifySource(currentVersionPlugin)
        assertTrue("Expected verifier default hostVersion ($expectedVersion) to pass: ${report.errors}", report.passed)
        assertEquals(expectedVersion, report.hostVersion)
    }

    @Test
    fun `encodePayloadSafely preserves valid JSON syntax and all protected routing and podcast keys above 64 KiB`() {
        val adapter = MusicFreePluginAdapter(engine)
        val serverId = ServerId.forPlugin("mf_payload_guard")

        // 1. Podcast episode with 120,000-char Show Notes + protected identity/routing keys.
        val hugeShowNotes = "<p>Chapter note</p>".repeat(6_500)
        val rawEpisode = buildJsonObject {
            put("id", JsonPrimitive("ep_7788"))
            put("episodeId", JsonPrimitive("7788"))
            put("title", JsonPrimitive("Long Show Notes Episode"))
            put("podcastId", JsonPrimitive("pod_42"))
            put("podcastTitle", JsonPrimitive("Deep Tech Audio"))
            put("songmid", JsonPrimitive("mid_7788"))
            put("hash", JsonPrimitive("hash_abcd"))
            put("copyrightId", JsonPrimitive("cp_900"))
            put("mediaKey", JsonPrimitive("mk_ep_7788"))
            put("lxSource", JsonPrimitive("wy"))
            put("source", JsonPrimitive("wy"))
            put("platform", JsonPrimitive("ExamplePodcast"))
            put("duration", JsonPrimitive(1800))
            put("episodeDescription", JsonPrimitive(hugeShowNotes))
        }

        val mappedEpisode = adapter.mapPodcastEpisode(serverId, rawEpisode)
        assertNotNull(mappedEpisode)
        val episodePayloadStr = mappedEpisode!!.sourcePayloadJson
        assertNotNull(episodePayloadStr)
        assertTrue("Payload length (${episodePayloadStr!!.length}) must be <= 65536", episodePayloadStr.length <= 65_536)

        val parsedEpisodeObj = Json.parseToJsonElement(episodePayloadStr).jsonObject
        assertEquals("podcast_episode", parsedEpisodeObj["__weiloxMediaType"]?.jsonPrimitive?.content)
        assertEquals("podcast_episode", parsedEpisodeObj["mediaType"]?.jsonPrimitive?.content)
        assertEquals("ep_7788", parsedEpisodeObj["id"]?.jsonPrimitive?.content)
        assertEquals("7788", parsedEpisodeObj["episodeId"]?.jsonPrimitive?.content)
        assertEquals("pod_42", parsedEpisodeObj["podcastId"]?.jsonPrimitive?.content)
        assertEquals("Deep Tech Audio", parsedEpisodeObj["podcastTitle"]?.jsonPrimitive?.content)
        assertEquals("mk_ep_7788", parsedEpisodeObj["mediaKey"]?.jsonPrimitive?.content)
        assertEquals("wy", parsedEpisodeObj["lxSource"]?.jsonPrimitive?.content)
        assertEquals("cp_900", parsedEpisodeObj["copyrightId"]?.jsonPrimitive?.content)
        assertTrue(
            "Truncated Show Notes prefix should remain intact",
            parsedEpisodeObj["episodeDescription"]?.jsonPrimitive?.content?.startsWith("<p>Chapter note</p>") == true,
        )

        // 2. Many bulky nested objects exceeding 65,536 chars with zero >16 arrays.
        val bulkyNested = buildJsonObject {
            put("__weiloxMediaType", JsonPrimitive("podcast_episode"))
            put("mediaType", JsonPrimitive("podcast_episode"))
            put("episodeId", JsonPrimitive("9911"))
            put("podcastId", JsonPrimitive("pod_99"))
            put("podcastTitle", JsonPrimitive("Podcast Title"))
            put("id", JsonPrimitive("ep_9911"))
            put("songmid", JsonPrimitive("sm_9911"))
            put("hash", JsonPrimitive("h_9911"))
            put("copyrightId", JsonPrimitive("c_9911"))
            put("mediaKey", JsonPrimitive("mk_9911"))
            put("lxSource", JsonPrimitive("tx"))
            put("source", JsonPrimitive("tx"))
            put("platform", JsonPrimitive("ExamplePlatform"))
            repeat(35) { idx ->
                put(
                    "extra_blob_$idx",
                    buildJsonObject {
                        put("nestedText", JsonPrimitive("X".repeat(2_400)))
                    },
                )
            }
        }

        val prunedJson = adapter.encodePayloadSafely(bulkyNested)
        assertTrue("Pruned JSON (${prunedJson.length}) must be <= 65536", prunedJson.length <= 65_536)
        val parsedPruned = Json.parseToJsonElement(prunedJson).jsonObject
        val expectedProtected = mapOf(
            "__weiloxMediaType" to "podcast_episode",
            "mediaType" to "podcast_episode",
            "episodeId" to "9911",
            "podcastId" to "pod_99",
            "podcastTitle" to "Podcast Title",
            "id" to "ep_9911",
            "songmid" to "sm_9911",
            "hash" to "h_9911",
            "copyrightId" to "c_9911",
            "mediaKey" to "mk_9911",
            "lxSource" to "tx",
            "source" to "tx",
            "platform" to "ExamplePlatform",
        )
        for ((k, expectedVal) in expectedProtected) {
            assertEquals("Protected key '$k' must survive payload pruning", expectedVal, parsedPruned[k]?.jsonPrimitive?.content)
        }

        // 3. Pathological oversized protected value still produces valid JSON <= 65,536 chars.
        val pathological = JsonObject(
            mapOf(
                "id" to JsonPrimitive("trk_1"),
                "podcastTitle" to JsonPrimitive("Z".repeat(80_000)),
            ),
        )
        val clampedJson = adapter.encodePayloadSafely(pathological)
        assertTrue(clampedJson.length <= 65_536)
        val parsedPathological = Json.parseToJsonElement(clampedJson).jsonObject
        assertEquals("trk_1", parsedPathological["id"]?.jsonPrimitive?.content)
        assertTrue(parsedPathological["podcastTitle"]?.jsonPrimitive?.content?.isNotEmpty() == true)
    }

    @Test
    fun `inspectPackage preserves manifest userVariables and requestPolicy for LX_ENHANCER packages`() = runBlocking {
        val manifestJson = """
            {
              "schemaVersion": 1,
              "name": "Modular Enhancer Demo",
              "version": "1.2.0",
              "author": "SDK Team",
              "kind": "lx_enhancer",
              "main": "index.js",
              "networkPolicy": {
                "allowedHosts": ["resolver.example.com"],
                "allowPrivateNetwork": false
              },
              "requestPolicy": {
                "maxConcurrentRequests": 2,
                "minRequestIntervalMs": 350,
                "respectRetryAfter": false
              },
              "userVariables": [
                {
                  "key": "resolverKey",
                  "name": "var.resolverKey",
                  "hint": "var.resolverHint",
                  "type": "password",
                  "secret": true
                },
                {
                  "key": "lineNode",
                  "name": "Line Node",
                  "type": "select",
                  "options": ["east", "west"]
                }
              ]
            }
        """.trimIndent()
        val entryJs = """
            const { EVENT_NAMES, on, send } = globalThis.lx;
            on(EVENT_NAMES.request, async ({ info }) => "https://resolver.example.com/audio.flac");
            send(EVENT_NAMES.inited, {
              sources: {
                wy: { name: "WY", type: "music", actions: ["musicUrl"], qualitys: ["128k", "320k", "flac"] }
              }
            });
        """.trimIndent()
        val enLocale = """
            {
              "var.resolverKey": "Resolver API Key",
              "var.resolverHint": "Enter your personal resolver token"
            }
        """.trimIndent()

        val zipBytes = PluginZipExtractor.packToZipBytes(
            mapOf(
                "plugin.json" to manifestJson.toByteArray(Charsets.UTF_8),
                "index.js" to entryJs.toByteArray(Charsets.UTF_8),
                "locales/en.json" to enLocale.toByteArray(Charsets.UTF_8),
            ),
        )
        val extracted = PluginZipExtractor.extractFromZipBytes(zipBytes)
        val adapter = MusicFreePluginAdapter(engine, languageProvider = { "en" })
        val preview = adapter.inspectPackage(extracted)

        assertEquals(PluginKind.LX_ENHANCER, preview.kind)
        assertEquals(2, preview.requestPolicy.maxConcurrentRequests)
        assertEquals(350L, preview.requestPolicy.minRequestIntervalMs)
        assertFalse(preview.requestPolicy.respectRetryAfter)

        assertTrue("LX package declaring userVariables must enable supportsUserAuth", preview.capabilities.supportsUserAuth)
        assertEquals(2, preview.authSpec.userVariables.size)
        val keyVar = preview.authSpec.userVariables[0]
        assertEquals("resolverKey", keyVar.key)
        assertEquals("Resolver API Key", keyVar.name)
        assertEquals("Enter your personal resolver token", keyVar.hint)
        assertTrue(keyVar.secret)
        assertEquals(PluginVariableType.PASSWORD, keyVar.effectiveType)

        val selectVar = preview.authSpec.userVariables[1]
        assertEquals("lineNode", selectVar.key)
        assertEquals(PluginVariableType.SELECT, selectVar.effectiveType)
        assertEquals(listOf("east", "west"), selectVar.options.map { it.value })
    }

    @Test
    fun `LxEnhancerAdapter declines unsupported explicit lxSource and forwards userVariables`() = runBlocking {
        val lxScript = """
            const { EVENT_NAMES, on, send } = globalThis.lx;
            on(EVENT_NAMES.request, async ({ source, action, info }) => {
              const vars = env.getUserVariables();
              const token = vars.apiToken || "missing";
              if (action === "lyric") {
                return { lyric: "[00:01.00]source=" + source + " token=" + token };
              }
              return {
                url: "https://resolver.example.com/" + source + "/" + info.musicInfo.songmid + ".flac",
                headers: { "X-Resolver-Token": token },
                quality: "flac"
              };
            });
            send(EVENT_NAMES.inited, {
              sources: {
                wy: { name: "WY", type: "music", actions: ["musicUrl", "lyric"], qualitys: ["128k", "flac"] },
                kw: { name: "KW", type: "music", actions: ["musicUrl", "lyric"], qualitys: ["128k", "320k"] }
              }
            });
        """.trimIndent()

        val enhancerInfo = PluginLxEnhancerInfo(
            pluginId = "lx_stage1_test",
            name = "Stage1 Enhancer",
            supportedSourceKeys = persistentSetOf("wy", "kw"),
            supportedQualitiesBySource = persistentMapOf(
                "wy" to persistentListOf(AudioQualityTier.STANDARD, AudioQualityTier.LOSSLESS),
                "kw" to persistentListOf(AudioQualityTier.STANDARD, AudioQualityTier.HIGH),
            ),
        )
        val lxAdapter = LxEnhancerAdapter(engine)
        val serverId = ServerId.forPlugin("mf_primary")

        // 1. Explicit unsupported lxSource ("tx") MUST return null immediately (never misrouted to "wy").
        val mismatchedSong = Song(
            id = "tx_1001",
            serverId = serverId,
            title = "Mismatched Platform Song",
            displayArtist = "Artist",
            sourcePayloadJson = """{"id":"tx_1001","songmid":"tx_mid_1001","lxSource":"tx"}""",
        )
        assertNull(
            "Unsupported explicit lxSource must decline stream resolution",
            lxAdapter.resolveStream(
                enhancerInfo = enhancerInfo,
                scriptCode = lxScript,
                song = mismatchedSong,
                qualityTier = AudioQualityTier.LOSSLESS,
                userVariables = mapOf("apiToken" to "secret_123"),
            ),
        )
        assertNull(
            "Unsupported explicit lxSource must decline lyrics resolution",
            lxAdapter.fetchLyrics(
                enhancerInfo = enhancerInfo,
                scriptCode = lxScript,
                song = mismatchedSong,
                userVariables = mapOf("apiToken" to "secret_123"),
            ),
        )

        // 2. Supported explicit lxSource ("wy") resolves and receives userVariables via env.getUserVariables().
        val matchedSong = Song(
            id = "wy_2002",
            serverId = serverId,
            title = "Matched Platform Song",
            displayArtist = "Artist",
            sourcePayloadJson = """{"id":"wy_2002","songmid":"wy_mid_2002","lxSource":"wy"}""",
        )
        val resolvedStream = lxAdapter.resolveStream(
            enhancerInfo = enhancerInfo,
            scriptCode = lxScript,
            song = matchedSong,
            qualityTier = AudioQualityTier.LOSSLESS,
            userVariables = mapOf("apiToken" to "tok_verified_99"),
        )
        assertNotNull(resolvedStream)
        assertEquals("https://resolver.example.com/wy/wy_mid_2002.flac", resolvedStream!!.uri)
        assertEquals("tok_verified_99", resolvedStream.headers["X-Resolver-Token"])

        val resolvedLyrics = lxAdapter.fetchLyrics(
            enhancerInfo = enhancerInfo,
            scriptCode = lxScript,
            song = matchedSong,
            userVariables = mapOf("apiToken" to "tok_verified_99"),
        )
        assertNotNull(resolvedLyrics)
        assertEquals("[00:01.00]source=wy token=tok_verified_99", resolvedLyrics!!.rawLrc)

        // 3. Omitted lxSource/source still falls back to first non-"local" supported source ("wy").
        val untaggedSong = Song(
            id = "legacy_3003",
            serverId = serverId,
            title = "Untagged Song",
            displayArtist = "Artist",
            sourcePayloadJson = """{"id":"legacy_3003","songmid":"legacy_mid_3003"}""",
        )
        val fallbackStream = lxAdapter.resolveStream(
            enhancerInfo = enhancerInfo,
            scriptCode = lxScript,
            song = untaggedSong,
            qualityTier = AudioQualityTier.LOSSLESS,
        )
        assertNotNull(fallbackStream)
        assertEquals("https://resolver.example.com/wy/legacy_mid_3003.flac", fallbackStream!!.uri)
        assertEquals("missing", fallbackStream.headers["X-Resolver-Token"])
    }

    private fun locateRepoFile(relativePath: String): File? {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").canonicalFile
        while (dir != null) {
            val candidate = File(dir, relativePath)
            if (candidate.isFile) return candidate
            dir = dir.parentFile
        }
        return null
    }
}
