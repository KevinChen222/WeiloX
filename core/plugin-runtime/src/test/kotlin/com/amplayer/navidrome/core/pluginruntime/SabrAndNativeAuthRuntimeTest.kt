package com.amplayer.navidrome.core.pluginruntime

import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.pluginruntime.adapter.LxEnhancerAdapter
import com.amplayer.navidrome.core.pluginruntime.adapter.MusicFreePluginAdapter
import com.amplayer.navidrome.core.pluginruntime.auth.PluginAuthCoordinator
import com.amplayer.navidrome.core.pluginruntime.diagnostics.PluginDiagnosticLogStore
import com.amplayer.navidrome.core.pluginruntime.http.OkHttpPluginHttpProxy
import com.amplayer.navidrome.core.pluginruntime.http.PluginHttpRequest
import com.amplayer.navidrome.core.pluginruntime.manager.DefaultPluginManager
import com.amplayer.navidrome.core.pluginruntime.media.buildDeviceAudioCapabilities
import com.amplayer.navidrome.core.pluginruntime.sandbox.InProcessQuickJsEngine
import com.amplayer.navidrome.core.pluginruntime.sandbox.PluginWatchdogLimits
import com.amplayer.navidrome.core.pluginruntime.security.PluginCookieJarRegistry
import com.amplayer.navidrome.core.pluginruntime.security.PluginEncryptedFileStore
import com.amplayer.navidrome.core.pluginruntime.security.PluginEncryptedStorage
import com.amplayer.navidrome.core.pluginruntime.security.PluginSecretCipher
import com.amplayer.navidrome.core.pluginruntime.security.PluginUserVariablesStore
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.source.DeviceAudioCapabilities
import com.amplayer.navidrome.core.source.PluginDiagnosticLogger
import com.amplayer.navidrome.core.source.PluginErrorCode
import com.amplayer.navidrome.core.source.PluginNetworkPolicy
import com.amplayer.navidrome.core.source.PluginRequestHeaderKind
import com.amplayer.navidrome.core.source.PluginSabrConfig
import com.amplayer.navidrome.core.source.PluginSourceException
import com.amplayer.navidrome.core.source.PluginWebAuthSessionMetadata
import com.amplayer.navidrome.core.source.SabrResolutionHints
import com.amplayer.navidrome.core.source.StreamMediaFormat
import com.amplayer.navidrome.core.source.StreamResolutionHints
import java.io.File
import java.net.InetAddress
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SabrAndNativeAuthRuntimeTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val passthroughCipher = object : PluginSecretCipher {
        override fun encrypt(plaintext: String): String = plaintext
        override fun decrypt(ciphertext: String): String = ciphertext
    }

    private data class TestHarness(
        val manager: DefaultPluginManager,
        val httpProxy: OkHttpPluginHttpProxy,
        val cookieRegistry: PluginCookieJarRegistry,
        val fileStore: PluginEncryptedFileStore,
        val encryptedStorage: PluginEncryptedStorage,
        val logStore: PluginDiagnosticLogStore,
    )

    private fun createHarness(
        rootDir: File = File(tempFolder.root, "plugins_${System.nanoTime()}"),
        allowLoopbackForTests: Boolean = true,
        dns: Dns? = null,
        clockMs: () -> Long = System::currentTimeMillis,
        defaultUserAgentProvider: () -> String = { OkHttpPluginHttpProxy.DEFAULT_USER_AGENT },
        defaultAcceptLanguageProvider: () -> String = { OkHttpPluginHttpProxy.DEFAULT_ACCEPT_LANGUAGE },
        deviceCaps: DeviceAudioCapabilities = buildDeviceAudioCapabilities(
            decoderMimeTypes = setOf("audio/mp4a-latm", "audio/opus"),
            supportedDrmSchemes = emptySet(),
        ),
    ): TestHarness {
        val fileStore = PluginEncryptedFileStore(rootDir, passthroughCipher)
        val cookieRegistry = PluginCookieJarRegistry(fileStore)
        val logStore = PluginDiagnosticLogStore(File(rootDir, "diagnostics/logs.jsonl"))
        val baseClient = OkHttpPluginHttpProxy.createDefaultPluginOkHttpClient()
        val httpProxy = OkHttpPluginHttpProxy(
            cookieJarRegistry = cookieRegistry,
            baseClient = baseClient,
            allowLoopbackForTests = allowLoopbackForTests,
            dns = dns ?: baseClient.dns,
            diagnosticLogger = logStore,
            defaultUserAgentProvider = defaultUserAgentProvider,
            defaultAcceptLanguageProvider = defaultAcceptLanguageProvider,
        )
        val jsEngine = InProcessQuickJsEngine(httpProxy = httpProxy)
        val storage = PluginEncryptedStorage(fileStore)
        val userVarsStore = PluginUserVariablesStore(fileStore)
        val mfAdapter = MusicFreePluginAdapter(
            jsEngine = jsEngine,
            limits = PluginWatchdogLimits(),
            encryptedStorage = storage,
            clockMs = clockMs,
            deviceAudioCapabilitiesProvider = { deviceCaps },
            diagnosticLogger = logStore,
        )
        val lxAdapter = LxEnhancerAdapter(jsEngine = jsEngine, encryptedStorage = storage)
        val authCoordinator = PluginAuthCoordinator(
            adapter = mfAdapter,
            fileStore = fileStore,
            cookieJarRegistry = cookieRegistry,
            userVariablesStore = userVarsStore,
            clockMs = clockMs,
            diagnosticLogger = logStore,
        )
        val manager = DefaultPluginManager(
            fileStore = fileStore,
            jsEngine = jsEngine,
            httpProxy = httpProxy,
            musicFreeAdapter = mfAdapter,
            lxEnhancerAdapter = lxAdapter,
            authCoordinator = authCoordinator,
            encryptedStorage = storage,
            clockMs = clockMs,
            deviceAudioCapabilitiesProvider = { deviceCaps },
            diagnosticLogger = logStore,
        )
        return TestHarness(manager, httpProxy, cookieRegistry, fileStore, storage, logStore)
    }

    @Test
    fun `SABR options gating, strict launch config parsing, forced no-store policy, and log redaction`() = runBlocking {
        val nowMs = AtomicLong(1_700_000_000_000L)
        val harness = createHarness(clockMs = nowMs::get)
        val ustreamerB64 = Base64.getEncoder().encodeToString("ustreamer-proto-payload".toByteArray())
        val poTokenB64 = Base64.getEncoder().encodeToString("po-token-secret-bytes".toByteArray())
        val cookieB64 = Base64.getEncoder().encodeToString("playback-cookie-secret".toByteArray())
        val ctxValB64 = Base64.getEncoder().encodeToString("sabr-ctx-secret-val".toByteArray())

        val script = """
            let calls = 0;
            module.exports = {
              platform: "SABR Strict Source",
              version: "1.0.0",
              networkPolicy: { allowedHosts: ["*.media.example"] },
              requestHeaders: [
                {
                  hosts: ["*.media.example"],
                  kinds: ["audio"],
                  headers: {
                    "Origin": "https://app.media.example",
                    "X-Plugin-Var": "{var:apiKey}",
                    "X-Stored-Tag": "{storage:tag}"
                  }
                }
              ],
              async getMediaSource(song, quality, options) {
                calls++;
                env.storage.set("tag", "stored_val_42");
                if (song.id === "check-gating") {
                  if (options && options.sabr) {
                    return {
                      url: "https://edge1.media.example/videoplayback?secret_sig=SUPER_SECRET_SIG&id=vid_secret_99",
                      streamFormat: "sabr",
                      expiresInSec: 999999,
                      headers: { "X-Session-Auth": "secret-header-value", "Accept-Language": "en-US" },
                      sabr: {
                        version: 1,
                        videoId: "vid_secret_99",
                        durationMs: 245000,
                        videoPlaybackUstreamerConfigBase64: "$ustreamerB64",
                        poTokenBase64: "$poTokenB64",
                        initialPlaybackCookieBase64: "$cookieB64",
                        initialSabrContexts: [{ type: 5, valueBase64: "$ctxValB64", sendByDefault: true }],
                        clientInfo: { clientName: 67, clientVersion: "1.20260101", hl: "en", osName: "Android" },
                        audioFormats: [
                          {
                            itag: 251,
                            lastModified: "18446744073709551615",
                            xtags: "",
                            mimeType: 'audio/webm; codecs="opus"',
                            bitrateBps: 160000,
                            sampleRateHz: 48000,
                            channels: 2,
                            isDefault: true,
                            isDrc: false
                          },
                          {
                            itag: 140,
                            lastModified: "0",
                            xtags: "drc=1",
                            mimeType: "audio/mp4",
                            codecs: "mp4a.40.2",
                            bitrateBps: 128000,
                            isDrc: true
                          },
                          {
                            itag: 139,
                            mimeType: "audio/mp4",
                            codecs: "mp4a.40.5",
                            bitrateBps: 48000
                          }
                        ]
                      },
                      cacheControl: "allow",
                      audioByteCachePolicy: "allow",
                      allowDownload: true,
                      allowPreload: true,
                      preferChunkedRange: true
                    };
                  }
                  return {
                    url: "https://edge1.media.example/fallback.m4a",
                    headers: { "X-Call": String(calls), "X-Had-Corr": String(Boolean(options && options.sabr && options.sabr.sessionCorrelationId)) }
                  };
                }
                return null;
              }
            };
        """.trimIndent()

        val plugin = harness.manager.confirmInstallPlugin(
            harness.manager.previewPluginFromSource(script).getOrThrow(),
        ).getOrThrow().plugin
        harness.manager.saveUserVariables(plugin.pluginId, mapOf("apiKey" to "var_secret_k")).getOrThrow()

        val song = Song(id = "check-gating", serverId = plugin.serverId, title = "Track", displayArtist = "Artist")

        // 0. DeviceAudioCapabilities advertises SABR v1 and supported audio containers cleanly.
        val caps = harness.manager.deviceAudioCapabilities()
        assertEquals(1, caps.supportedSabrVersion)
        assertEquals(listOf("audio/mp4", "audio/webm"), caps.sabrAudioContainers)

        // 1. Download/preload path (hints.sabr == null): options.sabr MUST NOT be advertised.
        val nonSabr = harness.manager.resolveStream(song, AudioQualityTier.HIGH, StreamResolutionHints())
        assertNotNull(nonSabr)
        assertFalse(nonSabr!!.isSabr)
        assertEquals(StreamMediaFormat.PROGRESSIVE, nonSabr.effectiveStreamFormat)

        // 2. Live playback path (hints.sabr != null): receives full validated SABR config with forced no-store invariants.
        val sabrHints = SabrResolutionHints(
            version = 1,
            audioContainers = listOf("audio/webm", "audio/mp4"),
            positionMs = 12_000L,
            sessionCorrelationId = "corr-alpha-1",
        )
        val sabrMedia = harness.manager.resolveStream(
            song,
            AudioQualityTier.HIGH,
            StreamResolutionHints(sabr = sabrHints),
        )
        assertNotNull(sabrMedia)
        assertTrue(sabrMedia!!.isSabr)
        assertEquals(StreamMediaFormat.SABR, sabrMedia.effectiveStreamFormat)
        assertFalse("SABR must never cache URL", sabrMedia.allowUrlCache)
        assertFalse("SABR must never cache audio bytes", sabrMedia.allowAudioByteCache)
        assertFalse("SABR must disable download", sabrMedia.effectiveAllowDownload)
        assertFalse("SABR must disable preload", sabrMedia.effectiveAllowPreload)
        assertFalse("SABR must disable chunked range", sabrMedia.effectivePreferChunkedRange)
        assertEquals(nowMs.get() + PluginSabrConfig.MAX_TTL_SECONDS * 1_000L, sabrMedia.expiresAtMs)

        val cfg = requireNotNull(sabrMedia.sabr)
        assertEquals(1, cfg.version)
        assertEquals("vid_secret_99", cfg.videoId)
        assertEquals(245_000L, cfg.durationMs)
        assertEquals(3, cfg.audioFormats.size)
        // Strict uint64 decimal distinction: UINT64_MAX vs "0" vs null!
        assertEquals("18446744073709551615", cfg.audioFormats[0].lastModified)
        assertEquals(ULong.MAX_VALUE.toLong(), cfg.audioFormats[0].lastModifiedUint64OrNull())
        assertEquals("audio/webm", cfg.audioFormats[0].mimeType)
        assertEquals("opus", cfg.audioFormats[0].codecs)
        assertEquals("0", cfg.audioFormats[1].lastModified)
        assertEquals(0L, cfg.audioFormats[1].lastModifiedUint64OrNull())
        assertNull(cfg.audioFormats[2].lastModified)
        assertNull(cfg.audioFormats[2].lastModifiedUint64OrNull())
        assertEquals(poTokenB64, cfg.poTokenBase64)
        assertEquals(cookieB64, cfg.initialPlaybackCookieBase64)
        assertEquals(1, cfg.initialSabrContexts.size)

        // 3. resolveDeclarativeHeaders regenerates host-scoped headers for allowed redirect targets only.
        val regenAllowed = harness.manager.resolveDeclarativeHeaders(
            serverId = plugin.serverId,
            targetUrl = "https://edge2.media.example/videoplayback",
            kind = PluginRequestHeaderKind.AUDIO,
        )
        assertEquals("https://app.media.example", regenAllowed["Origin"])
        assertEquals("var_secret_k", regenAllowed["X-Plugin-Var"])
        assertEquals("stored_val_42", regenAllowed["X-Stored-Tag"])
        val regenOther = harness.manager.resolveDeclarativeHeaders(
            serverId = plugin.serverId,
            targetUrl = "https://other.untrusted.example/videoplayback",
            kind = PluginRequestHeaderKind.AUDIO,
        )
        assertTrue(regenOther.isEmpty())

        // 4. Diagnostic log MUST NOT leak secret query/videoId/config/tokens/headers!
        val logDump = harness.logStore.snapshot().joinToString("\n") { "${it.event}|${it.message}|${it.detail}" }
        assertTrue("Expected stream_resolved host entry", logDump.contains("host=edge1.media.example"))
        assertTrue("Expected correlationId in diagnostic log", logDump.contains("correlationId=corr-alpha-1"))
        assertFalse("Must not leak query secret", logDump.contains("SUPER_SECRET_SIG"))
        assertFalse("Must not leak videoId", logDump.contains("vid_secret_99"))
        assertFalse("Must not leak ustreamerConfig", logDump.contains(ustreamerB64))
        assertFalse("Must not leak poToken", logDump.contains(poTokenB64))
        assertFalse("Must not leak playbackCookie", logDump.contains(cookieB64))
        assertFalse("Must not leak sabrContext", logDump.contains(ctxValB64))
        assertFalse("Must not leak header values", logDump.contains("secret-header-value"))
    }

    @Test
    fun `SABR validator strictly rejects malformed configs and NEVER falls back to PROGRESSIVE`() = runBlocking {
        val harness = createHarness()
        val okB64 = Base64.getEncoder().encodeToString("ok-ustreamer".toByteArray())
        val oversizedB64 = Base64.getEncoder().encodeToString(ByteArray(PluginSabrConfig.MAX_USTREAMER_CONFIG_DECODED_BYTES + 1) { 7 })

        val script = """
            function baseSabr() {
              return {
                version: 1,
                videoId: "v123",
                videoPlaybackUstreamerConfigBase64: "$okB64",
                clientInfo: { clientName: 67, clientVersion: "1.0" },
                audioFormats: [{ itag: 251, mimeType: "audio/webm", codecs: "opus", bitrateBps: 128000, lastModified: "100" }]
              };
            }
            module.exports = {
              platform: "SABR Rejection Matrix",
              version: "1.0.0",
              networkPolicy: { allowedHosts: ["cdn.allowed.example"] },
              async getMediaSource(song) {
                switch (song.id) {
                  case "missing-sabr":
                    return { url: "https://cdn.allowed.example/sabr", streamFormat: "sabr", expiresInSec: 60 };
                  case "unknown-format":
                    return { url: "https://cdn.allowed.example/x", streamFormat: "custom_mystery", expiresInSec: 60 };
                  case "sabr-without-format":
                    return { url: "https://cdn.allowed.example/sabr", expiresInSec: 60, sabr: baseSabr() };
                  case "cleartext-http":
                    return { url: "http://cdn.allowed.example/sabr", streamFormat: "sabr", expiresInSec: 60, sabr: baseSabr() };
                  case "userinfo-url":
                    return { url: "https://user:pass@cdn.allowed.example/sabr", streamFormat: "sabr", expiresInSec: 60, sabr: baseSabr() };
                  case "blocked-host":
                    return { url: "https://evil.other.example/sabr", streamFormat: "sabr", expiresInSec: 60, sabr: baseSabr() };
                  case "short-ttl":
                    return { url: "https://cdn.allowed.example/sabr", streamFormat: "sabr", expiresInSec: 5, sabr: baseSabr() };
                  case "bad-version":
                    return { url: "https://cdn.allowed.example/sabr", streamFormat: "sabr", expiresInSec: 60, sabr: Object.assign(baseSabr(), { version: 2 }) };
                  case "live-sabr":
                    return { url: "https://cdn.allowed.example/sabr", streamFormat: "sabr", expiresInSec: 60, sabr: Object.assign(baseSabr(), { isLive: true }) };
                  case "drm-sabr":
                    return { url: "https://cdn.allowed.example/sabr", streamFormat: "sabr", expiresInSec: 60, drm: { scheme: "widevine", licenseUrl: "https://cdn.allowed.example/lic" }, sabr: baseSabr() };
                  case "oversized-cfg":
                    return { url: "https://cdn.allowed.example/sabr", streamFormat: "sabr", expiresInSec: 60, sabr: Object.assign(baseSabr(), { videoPlaybackUstreamerConfigBase64: "$oversizedB64" }) };
                  case "forbidden-key":
                    return { url: "https://cdn.allowed.example/sabr", streamFormat: "sabr", expiresInSec: 60, sabr: Object.assign(baseSabr(), { playerResponse: { raw: true } }) };
                  case "empty-formats":
                    return { url: "https://cdn.allowed.example/sabr", streamFormat: "sabr", expiresInSec: 60, sabr: Object.assign(baseSabr(), { audioFormats: [] }) };
                  case "overflow-last-mod": {
                    const s = baseSabr();
                    s.audioFormats[0].lastModified = "18446744073709551616";
                    return { url: "https://cdn.allowed.example/sabr", streamFormat: "sabr", expiresInSec: 60, sabr: s };
                  }
                  case "negative-last-mod": {
                    const s = baseSabr();
                    s.audioFormats[0].lastModified = "-1";
                    return { url: "https://cdn.allowed.example/sabr", streamFormat: "sabr", expiresInSec: 60, sabr: s };
                  }
                  default:
                    return null;
                }
              }
            };
        """.trimIndent()

        val plugin = harness.manager.confirmInstallPlugin(
            harness.manager.previewPluginFromSource(script).getOrThrow(),
        ).getOrThrow().plugin

        val cases = listOf(
            "missing-sabr" to PluginErrorCode.INVALID_RESPONSE,
            "unknown-format" to PluginErrorCode.UNSUPPORTED,
            "sabr-without-format" to PluginErrorCode.INVALID_RESPONSE,
            "cleartext-http" to PluginErrorCode.INVALID_RESPONSE,
            "userinfo-url" to PluginErrorCode.INVALID_RESPONSE,
            "blocked-host" to PluginErrorCode.UNSUPPORTED,
            "short-ttl" to PluginErrorCode.INVALID_RESPONSE,
            "bad-version" to PluginErrorCode.UNSUPPORTED,
            "live-sabr" to PluginErrorCode.UNSUPPORTED,
            "drm-sabr" to PluginErrorCode.UNSUPPORTED,
            "oversized-cfg" to PluginErrorCode.INVALID_RESPONSE,
            "forbidden-key" to PluginErrorCode.INVALID_RESPONSE,
            "empty-formats" to PluginErrorCode.INVALID_RESPONSE,
            "overflow-last-mod" to PluginErrorCode.INVALID_RESPONSE,
            "negative-last-mod" to PluginErrorCode.INVALID_RESPONSE,
        )
        val sabrHints = StreamResolutionHints(sabr = SabrResolutionHints(version = 1, audioContainers = listOf("audio/webm")))
        for ((songId, expectedCode) in cases) {
            try {
                harness.manager.resolveStream(
                    Song(id = songId, serverId = plugin.serverId, title = songId, displayArtist = "A"),
                    AudioQualityTier.HIGH,
                    sabrHints,
                )
                fail("Case '$songId' must throw PluginSourceException($expectedCode)")
            } catch (ex: PluginSourceException) {
                assertEquals("Unexpected code for case '$songId': ${ex.message}", expectedCode, ex.code)
            }
        }
    }

    @Test
    fun `SABR singleflight isolates correlationIds and reload contexts, and reload bypasses LX enhancer`() = runBlocking {
        MockWebServer().use { server ->
            val requestCount = AtomicInteger(0)
            val bothInFlight = CountDownLatch(2)
            val releaseGate = CountDownLatch(1)
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val idx = requestCount.incrementAndGet()
                    if (request.path == "/sabr-slow") {
                        bothInFlight.countDown()
                        releaseGate.await(3, TimeUnit.SECONDS)
                    }
                    return MockResponse()
                        .setResponseCode(200)
                        .setHeader("Content-Type", "application/json")
                        .setBody("""{"call":$idx}""")
                }
            }
            server.start()
            val baseUrl = server.url("").toString().trimEnd('/')
            val okB64 = Base64.getEncoder().encodeToString("ustreamer-bytes".toByteArray())
            val harness = createHarness(allowLoopbackForTests = true)

            val primaryScript = """
                const axios = require("axios");
                module.exports = {
                  platform: "SABR Isolation Primary",
                  version: "1.0.0",
                  async getMediaSource(song, quality, options) {
                    const r = await axios.get("$baseUrl/sabr-slow");
                    const isReload = Boolean(options && options.sabr && options.sabr.reloadContextBase64);
                    return {
                      url: "https://cdn.sabr.example/videoplayback?call=" + r.data.call + "&reload=" + isReload,
                      streamFormat: "sabr",
                      expiresInSec: 120,
                      sabr: {
                        version: 1,
                        videoId: "vid_" + r.data.call,
                        videoPlaybackUstreamerConfigBase64: "$okB64",
                        clientInfo: { clientName: 67, clientVersion: "1.0" },
                        audioFormats: [{ itag: 251, mimeType: "audio/webm", codecs: "opus", bitrateBps: 128000 }]
                      }
                    };
                  }
                };
            """.trimIndent()
            val lxScript = """
                /*!
                 * @name Dummy Enhancer
                 * @version 1.0.0
                 */
                const { EVENT_NAMES, on, send } = globalThis.lx;
                on(EVENT_NAMES.request, async () => "https://lx.cdn.example/enhanced.mp3");
                send(EVENT_NAMES.inited, {
                  sources: { wy: { type: "music", actions: ["musicUrl"], qualitys: ["320k"] } }
                });
            """.trimIndent()

            val primary = harness.manager.confirmInstallPlugin(
                harness.manager.previewPluginFromSource(primaryScript).getOrThrow(),
            ).getOrThrow().plugin
            val enhancer = harness.manager.confirmInstallPlugin(
                harness.manager.previewPluginFromSource(lxScript).getOrThrow(),
            ).getOrThrow().plugin
            harness.manager.attachEnhancer(primary.pluginId, enhancer.pluginId).getOrThrow()

            val song = Song(
                id = "track_iso",
                serverId = primary.serverId,
                title = "Iso",
                displayArtist = "Artist",
                sourcePayloadJson = """{"id":"track_iso","lxSource":"wy"}""",
            )

            // Reload requests MUST bypass attached LX enhancer and distinct reload contexts MUST NOT coalesce.
            val d1 = async(Dispatchers.IO) {
                harness.manager.resolveStream(
                    song,
                    AudioQualityTier.HIGH,
                    StreamResolutionHints(
                        sabr = SabrResolutionHints(
                            version = 1,
                            audioContainers = listOf("audio/webm"),
                            reloadContextBase64 = Base64.getEncoder().encodeToString("reload-A".toByteArray()),
                            sessionCorrelationId = "sess-1",
                        ),
                    ),
                )
            }
            val d2 = async(Dispatchers.IO) {
                harness.manager.resolveStream(
                    song,
                    AudioQualityTier.HIGH,
                    StreamResolutionHints(
                        sabr = SabrResolutionHints(
                            version = 1,
                            audioContainers = listOf("audio/webm"),
                            reloadContextBase64 = Base64.getEncoder().encodeToString("reload-B".toByteArray()),
                            sessionCorrelationId = "sess-2",
                        ),
                    ),
                )
            }
            assertTrue("Two distinct SABR sessions must execute concurrently without coalescing", bothInFlight.await(3, TimeUnit.SECONDS))
            releaseGate.countDown()

            val r1 = requireNotNull(d1.await())
            val r2 = requireNotNull(d2.await())
            assertTrue(r1.isSabr)
            assertTrue(r2.isSabr)
            assertTrue("Reload must bypass LX enhancer", r1.uri.contains("reload=true"))
            assertTrue("Reload must bypass LX enhancer", r2.uri.contains("reload=true"))
            assertEquals(2, requestCount.get())
        }
    }

    @Test
    fun `native auth experience - cookie jar isolation, env cookies and identity parity, binary axios, and error taxonomy`() = runBlocking {
        MockWebServer().use { server ->
            val authExpiredFlag = AtomicBoolean(false)
            val binaryPayload = byteArrayOf(0x08, 0x7F, 0x12, 0x04, 0xDE.toByte(), 0xAD.toByte(), 0xBE.toByte(), 0xEF.toByte())
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                    "/api/rotate" -> MockResponse()
                        .setResponseCode(200)
                        .addHeader("Set-Cookie", "ROTATED=fresh_tok_2; Path=/; HttpOnly; SameSite=Lax")
                        .addHeader("Content-Type", "application/json")
                        .setBody(
                            """{
                              "ua": "${request.getHeader("User-Agent")}",
                              "lang": "${request.getHeader("Accept-Language")}",
                              "enc": "${request.getHeader("Accept-Encoding")}",
                              "multi": "${request.getHeader("X-Multi")}",
                              "cookie": "${request.getHeader("Cookie")}"
                            }""",
                        )
                    "/api/binary" -> MockResponse()
                        .setResponseCode(200)
                        .addHeader("Content-Type", "application/octet-stream")
                        .setBody(Buffer().write(binaryPayload))
                    "/api/auth" -> if (authExpiredFlag.get()) {
                        MockResponse().setResponseCode(401).setBody("""{"error":"expired"}""")
                    } else {
                        MockResponse()
                            .setResponseCode(200)
                            .setHeader("Content-Type", "application/json")
                            .setBody("""{"loggedIn":true,"account":{"id":"u_alice","nickname":"Alice"}}""")
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
            server.start()
            val port = server.port
            val fakeDns = Dns { hostname ->
                when (hostname) {
                    "api.native.example", "sub.native.example", "other.blocked.example" ->
                        listOf(InetAddress.getByAddress(hostname, byteArrayOf(127, 0, 0, 1)))
                    else -> Dns.SYSTEM.lookup(hostname)
                }
            }
            val storageDir = File(tempFolder.root, "persist_native_auth")
            val harness = createHarness(
                rootDir = storageDir,
                allowLoopbackForTests = true,
                dns = fakeDns,
            )

            val script = """
                const axios = require("axios");
                module.exports = {
                  platform: "Native Parity Plugin",
                  version: "1.0.0",
                  networkPolicy: { allowedHosts: ["*.native.example"], allowPrivateNetwork: true },
                  webAuth: {
                    loginUrl: "https://api.native.example/login",
                    cookieDomains: ["api.native.example", "sub.native.example"],
                    requiredCookies: ["SID"],
                    successUrlPatterns: ["https://api.native.example/home*"],
                    autoCapture: false
                  },
                  async getAuthStatus() {
                    try {
                      const resp = await axios.get("http://api.native.example:$port/api/auth");
                      return resp.data;
                    } catch (e) {
                      if (e && e.response && e.response.status === 401) {
                        const err = new Error("Session expired upstream");
                        err.code = "AUTH_EXPIRED";
                        throw err;
                      }
                      throw e;
                    }
                  },
                  async getMediaSource(song) {
                    if (song.id === "probe-native") {
                      const r = await axios.get("http://api.native.example:$port/api/rotate", {
                        headers: {
                          "Accept-Encoding": "identity",
                          "X-Multi": ["alpha", "beta"]
                        }
                      });
                      const bin = await axios.get("http://api.native.example:$port/api/binary", {
                        responseType: "uint8array"
                      });
                      const cookiesObj = env.cookies.get("http://api.native.example:$port/api/rotate");
                      const cookieHeader = env.cookies.getHeader("http://api.native.example:$port/api/rotate");
                      const blockedCookies = env.cookies.get("https://other.blocked.example/");
                      const bytesHex = Array.from(bin.data).map(b => b.toString(16).padStart(2, "0")).join("");
                      return {
                        url: "https://api.native.example/ok.mp3",
                        headers: {
                          "X-Env-Ua": env.userAgent,
                          "X-Wire-Ua": r.data.ua,
                          "X-Env-Lang": env.acceptLanguage,
                          "X-Wire-Lang": r.data.lang,
                          "X-Wire-Enc": r.data.enc,
                          "X-Wire-Multi": r.data.multi,
                          "X-Wire-Cookie": r.data.cookie,
                          "X-Rotated": cookiesObj.ROTATED || "",
                          "X-Cookie-Header": cookieHeader,
                          "X-Blocked-Count": String(Object.keys(blockedCookies).length),
                          "X-Bin-Hex": bytesHex,
                          "X-Bin-Is-U8": String(bin.data instanceof Uint8Array)
                        }
                      };
                    }
                    if (song.id.startsWith("err:")) {
                      const err = new Error("Triggered " + song.id);
                      err.code = song.id.slice(4);
                      throw err;
                    }
                    if (song.id === "unstructured-throw") {
                      throw new Error("boom without code");
                    }
                    return null;
                  }
                };
            """.trimIndent()

            val preview = harness.manager.previewPluginFromSource(script).getOrThrow()
            assertEquals(listOf("https://api.native.example/home*"), preview.authSpec.webAuth?.successUrlPatterns)
            assertFalse(preview.authSpec.webAuth!!.autoCapture)

            val plugin = harness.manager.confirmInstallPlugin(preview).getOrThrow().plugin

            // 1. Seed old account cookies, then sign in via submitWebAuthCookies with session metadata.
            harness.cookieRegistry.cookieJarFor(plugin.pluginId).importCookies(
                cookiesByDomain = mapOf("api.native.example" to mapOf("OLD_ACCT" to "stale_val")),
                defaultDomains = listOf("api.native.example"),
            )
            val webViewUa = "Mozilla/5.0 (Linux; Android 15; Pixel 9) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/136.0.7103.60 Mobile Safari/537.36"
            val webViewLang = "ja-JP,ja;q=0.9,en-US;q=0.8"
            val authState = harness.manager.submitWebAuthCookies(
                pluginId = plugin.pluginId,
                cookiesByDomain = mapOf(
                    "api.native.example" to mapOf("SID" to "api_sid_1", "__Host-TOKEN" to "host_secret"),
                    "sub.native.example" to mapOf("SUB_ONLY" to "sub_val"),
                ),
                rawCookieHeader = "SID=clobber_attempt; EXTRA=raw_only",
                sessionMetadata = PluginWebAuthSessionMetadata(userAgent = webViewUa, acceptLanguage = webViewLang),
            ).getOrThrow()
            assertTrue(authState.loggedIn)
            assertEquals("u_alice", authState.account?.id)

            // Verify cookie jar security: OLD_ACCT cleared, SID NOT clobbered by rawCookieHeader, __Host- enforced Secure & hostOnly!
            val jar = harness.cookieRegistry.cookieJarFor(plugin.pluginId)
            val apiCookies = jar.loadForRequest("https://api.native.example/".toHttpUrl()).associate { it.name to it }
            assertNull("Previous account cookie must be cleared on submitWebAuthCookies", apiCookies["OLD_ACCT"])
            assertEquals("api_sid_1", apiCookies["SID"]?.value)
            assertEquals("raw_only", apiCookies["EXTRA"]?.value)
            assertTrue("__Host- cookie must enforce secure=true", apiCookies["__Host-TOKEN"]?.secure == true)
            assertTrue("__Host- cookie must enforce hostOnly=true", apiCookies["__Host-TOKEN"]?.hostOnly == true)
            assertNull("Domain-scoped sub.native.example cookie must not leak to api.native.example", apiCookies["SUB_ONLY"])

            // Verify __Host- cookie SameSite attribution on non-root path matches normalized "/" storage key!
            val subUrl = "https://api.native.example/api/nested/login".toHttpUrl()
            val hostSetCookie = "__Host-STRICT=v1; Path=/api/nested; Secure; HttpOnly; SameSite=Strict"
            val parsedHostCookie = requireNotNull(okhttp3.Cookie.parse(subUrl, hostSetCookie))
            jar.saveFromResponse(subUrl, listOf(parsedHostCookie))
            jar.recordSameSiteAttributes(subUrl, listOf(hostSetCookie))
            val persistedHostRecord = jar.snapshotRecordsForTesting().firstOrNull { it.name == "__Host-STRICT" }
            assertEquals("/", persistedHostRecord?.path)
            assertEquals("Strict", persistedHostRecord?.sameSite)

            // 2. Verify live env.userAgent / env.acceptLanguage / env.cookies / Set-Cookie rotation / Accept-Encoding / binary axios!
            val probe = requireNotNull(
                harness.manager.resolveStream(
                    Song(id = "probe-native", serverId = plugin.serverId, title = "P", displayArtist = "A"),
                    AudioQualityTier.HIGH,
                    forceRefresh = true,
                ),
            )
            assertEquals(webViewUa, probe.headers["X-Env-Ua"])
            assertEquals(webViewUa, probe.headers["X-Wire-Ua"])
            assertEquals(webViewLang, probe.headers["X-Env-Lang"])
            assertEquals(webViewLang, probe.headers["X-Wire-Lang"])
            assertEquals("identity", probe.headers["X-Wire-Enc"])
            assertEquals("alpha, beta", probe.headers["X-Wire-Multi"])
            assertEquals("fresh_tok_2", probe.headers["X-Rotated"])
            assertTrue(probe.headers["X-Cookie-Header"]!!.contains("ROTATED=fresh_tok_2"))
            assertEquals("0", probe.headers["X-Blocked-Count"])
            assertEquals("087f1204deadbeef", probe.headers["X-Bin-Hex"])
            assertEquals("true", probe.headers["X-Bin-Is-U8"])

            // Verify persisted sessionMetadata survives restart of DefaultPluginManager!
            val restarted = createHarness(rootDir = storageDir, allowLoopbackForTests = true, dns = fakeDns)
            assertEquals(webViewUa, restarted.httpProxy.resolveClientUserAgent(plugin.pluginId))
            assertEquals(webViewLang, restarted.httpProxy.resolveClientAcceptLanguage(plugin.pluginId))
            assertEquals(
                listOf("https://api.native.example/home*"),
                restarted.manager.installedPlugins.value.first().authSpec.webAuth?.successUrlPatterns,
            )

            // 3. Error taxonomy survives resolveStream intact (including unstructured JS throws -> SCRIPT_ERROR).
            val errorCases = listOf(
                "err:LOGIN_REQUIRED" to PluginErrorCode.AUTH_REQUIRED,
                "err:VERIFICATION_REQUIRED" to PluginErrorCode.VERIFICATION_REQUIRED,
                "err:SUBSCRIPTION_REQUIRED" to PluginErrorCode.SUBSCRIPTION_REQUIRED,
                "err:GEO_RESTRICTED" to PluginErrorCode.GEO_RESTRICTED,
                "err:STREAM_PROTECTION_REQUIRED" to PluginErrorCode.STREAM_PROTECTION_REQUIRED,
                "unstructured-throw" to PluginErrorCode.SCRIPT_ERROR,
            )
            for ((songId, expectedCode) in errorCases) {
                try {
                    harness.manager.resolveStream(
                        Song(id = songId, serverId = plugin.serverId, title = songId, displayArtist = "A"),
                        AudioQualityTier.HIGH,
                        forceRefresh = true,
                    )
                    fail("Expected PluginSourceException($expectedCode) for $songId")
                } catch (ex: PluginSourceException) {
                    assertEquals("Wrong code for $songId", expectedCode, ex.code)
                }
            }

            // 4. Explicit AUTH_EXPIRED in getAuthStatus transitions to loggedIn=false (NOT stale logged-in account!).
            authExpiredFlag.set(true)
            val expiredState = harness.manager.refreshAuthStatus(plugin.pluginId).getOrThrow()
            assertFalse("Explicit AUTH_EXPIRED must clear loggedIn", expiredState.loggedIn)
            assertNull("Explicit AUTH_EXPIRED must clear account", expiredState.account)

            // 5. Logout clears persisted session identity back to host default.
            harness.manager.logoutPlugin(plugin.pluginId).getOrThrow()
            assertEquals(OkHttpPluginHttpProxy.DEFAULT_USER_AGENT, harness.httpProxy.resolveClientUserAgent(plugin.pluginId))
            assertEquals(OkHttpPluginHttpProxy.DEFAULT_ACCEPT_LANGUAGE, harness.httpProxy.resolveClientAcceptLanguage(plugin.pluginId))
        }
    }

    @Test
    fun `UA WebView marker sanitizer and proxy cross-origin custom sensitive header stripping`() = runBlocking {
        assertEquals(
            "Mozilla/5.0 (Linux; Android 15; Pixel 9) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/136.0.0.0 Mobile Safari/537.36",
            OkHttpPluginHttpProxy.stripWebViewMarkerFromUserAgent(
                "Mozilla/5.0 (Linux; Android 15; Pixel 9; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/136.0.0.0 Mobile Safari/537.36",
            ),
        )

        MockWebServer().use { originServer ->
            MockWebServer().use { crossServer ->
                originServer.start()
                crossServer.start()
                val fakeDns = Dns { hostname ->
                    when (hostname) {
                        "origin.proxy.example", "cross.proxy.example" ->
                            listOf(InetAddress.getByAddress(hostname, byteArrayOf(127, 0, 0, 1)))
                        else -> Dns.SYSTEM.lookup(hostname)
                    }
                }
                val harness = createHarness(allowLoopbackForTests = true, dns = fakeDns)
                harness.httpProxy.updatePluginNetworkPolicy(
                    "proxy_test",
                    PluginNetworkPolicy(
                        allowedHosts = listOf("origin.proxy.example", "cross.proxy.example"),
                        allowPrivateNetwork = true,
                    ),
                )

                originServer.enqueue(
                    MockResponse()
                        .setResponseCode(302)
                        .setHeader("Location", "http://cross.proxy.example:${crossServer.port}/dest"),
                )
                crossServer.enqueue(MockResponse().setResponseCode(200).setBody("ok"))

                val resp = harness.httpProxy.execute(
                    PluginHttpRequest(
                        pluginId = "proxy_test",
                        url = "http://origin.proxy.example:${originServer.port}/start",
                        headers = mapOf(
                            "Authorization" to "Bearer secret",
                            "X-Auth-Token" to "tok_secret",
                            "X-Custom-Visitor-Id" to "vis_secret",
                            "Media-User-Token" to "mut_secret",
                            "X-Safe" to "safe_val",
                        ),
                    ),
                )
                assertEquals(200, resp.status)
                val destReq = requireNotNull(crossServer.takeRequest(2, TimeUnit.SECONDS))
                assertNull(destReq.getHeader("Authorization"))
                assertNull(destReq.getHeader("X-Auth-Token"))
                assertNull(destReq.getHeader("X-Custom-Visitor-Id"))
                assertNull(destReq.getHeader("Media-User-Token"))
                assertEquals("safe_val", destReq.getHeader("X-Safe"))
            }
        }
    }
}
