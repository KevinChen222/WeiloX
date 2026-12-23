package com.amplayer.navidrome.core.pluginruntime.adapter

import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.pluginruntime.http.PluginHttpProxy
import com.amplayer.navidrome.core.pluginruntime.http.PluginHttpRequest
import com.amplayer.navidrome.core.pluginruntime.http.PluginHttpResponse
import com.amplayer.navidrome.core.pluginruntime.media.buildDeviceAudioCapabilities
import com.amplayer.navidrome.core.pluginruntime.pkg.PluginPackageManifest
import com.amplayer.navidrome.core.pluginruntime.pkg.PluginZipExtractor
import com.amplayer.navidrome.core.pluginruntime.sandbox.InProcessQuickJsEngine
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.source.DeviceAudioCapabilities
import com.amplayer.navidrome.core.source.PluginRequestPolicy
import com.amplayer.navidrome.core.source.SabrResolutionHints
import com.amplayer.navidrome.core.source.StreamCachePolicy
import com.amplayer.navidrome.core.source.StreamResolutionHints
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

/**
 * Contract tests verifying SDK-to-host parity across inspection and stream resolution:
 * - `requestPolicy.maxPlaylistBatchSize` parsing and clamping across JS scripts and `plugin.json`
 * - `options.deviceAudioCapabilities` SABR capability serialization in `getMediaSource`
 * - `cacheControl` -> `defaultUrlCachePolicy` mapping across single-file JS and modular packages
 */
class PluginSdkHostParityContractTest {

    private val offlineHttpProxy = object : PluginHttpProxy {
        override suspend fun execute(request: PluginHttpRequest): PluginHttpResponse {
            error("Unexpected outbound HTTP call in hermetic test: ${request.url}")
        }

        override fun cancelRequest(requestId: String) = Unit

        override fun cancelPlugin(pluginId: String) = Unit

        override fun cancelAll() = Unit
    }

    private lateinit var engine: InProcessQuickJsEngine

    @Before
    fun setUp() {
        engine = InProcessQuickJsEngine(offlineHttpProxy)
    }

    @After
    fun tearDown() {
        engine.close()
    }

    private fun createAdapter(
        deviceCaps: DeviceAudioCapabilities = DeviceAudioCapabilities(),
    ): MusicFreePluginAdapter = MusicFreePluginAdapter(
        jsEngine = engine,
        deviceAudioCapabilitiesProvider = { deviceCaps },
    )

    private fun buildZipPackage(entries: Map<String, String>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zos ->
            for ((path, content) in entries) {
                zos.putNextEntry(ZipEntry(path))
                zos.write(content.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
        }
        return out.toByteArray()
    }

    @Test
    fun `single-file JS requestPolicy maxPlaylistBatchSize parses valid, clamped, and default values`() = runBlocking {
        val adapter = createAdapter()

        fun scriptWithBatchSize(rawExpr: String?): String {
            val batchLine = rawExpr?.let { "maxPlaylistBatchSize: $it," }.orEmpty()
            return """
                module.exports = {
                  platform: "BatchSizeSource",
                  version: "1.0.0",
                  requestPolicy: {
                    maxConcurrentRequests: 2,
                    $batchLine
                  },
                  async search() { return { isEnd: true, data: [] }; }
                };
            """.trimIndent()
        }

        val normal = adapter.inspectScript(scriptWithBatchSize("15"))
        assertEquals(15, normal.requestPolicy.maxPlaylistBatchSize)
        assertEquals(15, normal.requestPolicy.effectiveMaxPlaylistBatchSize)

        val clampedLow = adapter.inspectScript(scriptWithBatchSize("0"))
        assertEquals(PluginRequestPolicy.MIN_PLAYLIST_BATCH_SIZE, clampedLow.requestPolicy.maxPlaylistBatchSize)
        assertEquals(1, clampedLow.requestPolicy.effectiveMaxPlaylistBatchSize)

        val clampedNegative = adapter.inspectScript(scriptWithBatchSize("-12"))
        assertEquals(PluginRequestPolicy.MIN_PLAYLIST_BATCH_SIZE, clampedNegative.requestPolicy.maxPlaylistBatchSize)
        assertEquals(1, clampedNegative.requestPolicy.effectiveMaxPlaylistBatchSize)

        val clampedHigh = adapter.inspectScript(scriptWithBatchSize("250"))
        assertEquals(PluginRequestPolicy.MAX_PLAYLIST_BATCH_SIZE, clampedHigh.requestPolicy.maxPlaylistBatchSize)
        assertEquals(100, clampedHigh.requestPolicy.effectiveMaxPlaylistBatchSize)

        val omitted = adapter.inspectScript(scriptWithBatchSize(null))
        assertNull(omitted.requestPolicy.maxPlaylistBatchSize)
        assertEquals(PluginRequestPolicy.DEFAULT_MAX_PLAYLIST_BATCH_SIZE, omitted.requestPolicy.effectiveMaxPlaylistBatchSize)
    }

    @Test
    fun `modular plugin manifest requestPolicy maxPlaylistBatchSize parses, clamps, and falls back to JS`() = runBlocking {
        val adapter = createAdapter()

        val manifestExplicit = PluginPackageManifest.parseAndValidate(
            """
            {
              "schemaVersion": 1,
              "name": "Manifest Batch",
              "main": "index.js",
              "requestPolicy": {
                "maxConcurrentRequests": 4,
                "maxPlaylistBatchSize": 40
              }
            }
            """.trimIndent(),
        )
        assertEquals(40, manifestExplicit.requestPolicy?.maxPlaylistBatchSize)
        assertEquals(40, manifestExplicit.requestPolicy?.toDomain()?.maxPlaylistBatchSize)
        assertEquals(40, manifestExplicit.requestPolicy?.toDomain()?.effectiveMaxPlaylistBatchSize)

        val pkgExplicit = PluginZipExtractor.extractFromZipBytes(
            buildZipPackage(
                mapOf(
                    "plugin.json" to """
                        {
                          "schemaVersion": 1,
                          "id": "batch.explicit",
                          "name": "Batch Explicit",
                          "main": "index.js",
                          "requestPolicy": { "maxPlaylistBatchSize": 35 }
                        }
                    """.trimIndent(),
                    "index.js" to """
                        module.exports = {
                          requestPolicy: { maxPlaylistBatchSize: 10 },
                          async search() { return { isEnd: true, data: [] }; }
                        };
                    """.trimIndent(),
                ),
            ),
        )
        val previewExplicit = adapter.inspectPackage(pkgExplicit)
        assertEquals(35, previewExplicit.requestPolicy.maxPlaylistBatchSize)
        assertEquals(35, previewExplicit.requestPolicy.effectiveMaxPlaylistBatchSize)

        val pkgClamped = PluginZipExtractor.extractFromZipBytes(
            buildZipPackage(
                mapOf(
                    "plugin.json" to """
                        {
                          "schemaVersion": 1,
                          "id": "batch.clamped",
                          "name": "Batch Clamped",
                          "main": "index.js",
                          "requestPolicy": { "maxPlaylistBatchSize": 500 }
                        }
                    """.trimIndent(),
                    "index.js" to "module.exports = { async search() { return { isEnd: true, data: [] }; } };",
                ),
            ),
        )
        val previewClamped = adapter.inspectPackage(pkgClamped)
        assertEquals(100, previewClamped.requestPolicy.maxPlaylistBatchSize)
        assertEquals(100, previewClamped.requestPolicy.effectiveMaxPlaylistBatchSize)

        val pkgClampedLow = PluginZipExtractor.extractFromZipBytes(
            buildZipPackage(
                mapOf(
                    "plugin.json" to """
                        {
                          "schemaVersion": 1,
                          "id": "batch.low",
                          "name": "Batch Low",
                          "main": "index.js",
                          "requestPolicy": { "maxPlaylistBatchSize": 0 }
                        }
                    """.trimIndent(),
                    "index.js" to "module.exports = { async search() { return { isEnd: true, data: [] }; } };",
                ),
            ),
        )
        val previewClampedLow = adapter.inspectPackage(pkgClampedLow)
        assertEquals(1, previewClampedLow.requestPolicy.maxPlaylistBatchSize)
        assertEquals(1, previewClampedLow.requestPolicy.effectiveMaxPlaylistBatchSize)

        val pkgFallbackJs = PluginZipExtractor.extractFromZipBytes(
            buildZipPackage(
                mapOf(
                    "plugin.json" to """
                        {
                          "schemaVersion": 1,
                          "id": "batch.jsfallback",
                          "name": "Batch JS Fallback",
                          "main": "index.js"
                        }
                    """.trimIndent(),
                    "index.js" to """
                        module.exports = {
                          requestPolicy: { maxPlaylistBatchSize: 12 },
                          async search() { return { isEnd: true, data: [] }; }
                        };
                    """.trimIndent(),
                ),
            ),
        )
        val previewFallbackJs = adapter.inspectPackage(pkgFallbackJs)
        assertEquals(12, previewFallbackJs.requestPolicy.maxPlaylistBatchSize)
        assertEquals(12, previewFallbackJs.requestPolicy.effectiveMaxPlaylistBatchSize)

        val pkgDefaultNull = PluginZipExtractor.extractFromZipBytes(
            buildZipPackage(
                mapOf(
                    "plugin.json" to """
                        {
                          "schemaVersion": 1,
                          "id": "batch.default",
                          "name": "Batch Default",
                          "main": "index.js",
                          "requestPolicy": { "maxConcurrentRequests": 2 }
                        }
                    """.trimIndent(),
                    "index.js" to "module.exports = { async search() { return { isEnd: true, data: [] }; } };",
                ),
            ),
        )
        val previewDefaultNull = adapter.inspectPackage(pkgDefaultNull)
        assertNull(previewDefaultNull.requestPolicy.maxPlaylistBatchSize)
        assertEquals(25, previewDefaultNull.requestPolicy.effectiveMaxPlaylistBatchSize)
    }

    @Test
    fun `getMediaSource serializes supportedSabrVersion and sabrAudioContainers in deviceAudioCapabilities`() =
        runBlocking {
            val probedCaps = buildDeviceAudioCapabilities(
                decoderMimeTypes = listOf("audio/mp4a-latm", "audio/opus", "audio/eac3-joc"),
                supportedDrmSchemes = listOf("widevine"),
            )
            val adapter = createAdapter(deviceCaps = probedCaps)
            val script = """
                module.exports = {
                  platform: "SabrCapsEcho",
                  version: "1.0.0",
                  async getMediaSource(item, quality, options) {
                    const caps = options && options.deviceAudioCapabilities ? options.deviceAudioCapabilities : {};
                    const hasVersionKey = Object.prototype.hasOwnProperty.call(caps, "supportedSabrVersion");
                    return {
                      url: "https://cdn.example.com/track.m4a",
                      headers: {
                        "X-Has-Sabr-Ver": String(hasVersionKey),
                        "X-Sabr-Ver-Type": typeof caps.supportedSabrVersion,
                        "X-Sabr-Ver": String(caps.supportedSabrVersion),
                        "X-Sabr-Containers-IsArray": String(Array.isArray(caps.sabrAudioContainers)),
                        "X-Sabr-Containers": Array.isArray(caps.sabrAudioContainers) ? caps.sabrAudioContainers.join(",") : "missing",
                        "X-Has-Sabr-Hints": String(Boolean(options && options.sabr))
                      }
                    };
                  }
                };
            """.trimIndent()
            val song = Song(
                id = "song-1",
                serverId = ServerId("plugin:sabr_caps_echo"),
                title = "Echo Track",
                displayArtist = "Echo Artist",
            )

            val defaultResolved = adapter.getMediaSource(
                pluginId = "sabr_caps_echo",
                scriptCode = script,
                userVariables = emptyMap(),
                song = song,
                qualityTier = AudioQualityTier.HIGH,
            )
            assertNotNull(defaultResolved)
            assertEquals("true", defaultResolved!!.headers["X-Has-Sabr-Ver"])
            assertEquals("number", defaultResolved.headers["X-Sabr-Ver-Type"])
            assertEquals("1", defaultResolved.headers["X-Sabr-Ver"])
            assertEquals("true", defaultResolved.headers["X-Sabr-Containers-IsArray"])
            assertEquals("audio/mp4,audio/webm", defaultResolved.headers["X-Sabr-Containers"])
            assertEquals("false", defaultResolved.headers["X-Has-Sabr-Hints"])

            val noSabrCaps = DeviceAudioCapabilities(
                supportedMimeTypes = listOf("audio/mpeg"),
                supportedSabrVersion = null,
                sabrAudioContainers = emptyList(),
            )
            val overriddenNoSabr = adapter.getMediaSource(
                pluginId = "sabr_caps_echo",
                scriptCode = script,
                userVariables = emptyMap(),
                song = song,
                qualityTier = AudioQualityTier.HIGH,
                hints = StreamResolutionHints(deviceAudioCapabilities = noSabrCaps),
            )
            assertNotNull(overriddenNoSabr)
            assertEquals("false", overriddenNoSabr!!.headers["X-Has-Sabr-Ver"])
            assertEquals("undefined", overriddenNoSabr.headers["X-Sabr-Ver-Type"])
            assertEquals("true", overriddenNoSabr.headers["X-Sabr-Containers-IsArray"])
            assertEquals("", overriddenNoSabr.headers["X-Sabr-Containers"])

            val singleContainerCaps = DeviceAudioCapabilities(
                supportedMimeTypes = listOf("audio/mp4a-latm"),
                supportedSabrVersion = SabrResolutionHints.SUPPORTED_VERSION,
                sabrAudioContainers = listOf(SabrResolutionHints.CONTAINER_AUDIO_MP4),
            )
            val withHints = adapter.getMediaSource(
                pluginId = "sabr_caps_echo",
                scriptCode = script,
                userVariables = emptyMap(),
                song = song,
                qualityTier = AudioQualityTier.HIGH,
                hints = StreamResolutionHints(
                    deviceAudioCapabilities = singleContainerCaps,
                    sabr = SabrResolutionHints(audioContainers = listOf(SabrResolutionHints.CONTAINER_AUDIO_MP4)),
                ),
            )
            assertNotNull(withHints)
            assertEquals("1", withHints!!.headers["X-Sabr-Ver"])
            assertEquals("audio/mp4", withHints.headers["X-Sabr-Containers"])
            assertEquals("true", withHints.headers["X-Has-Sabr-Hints"])
        }

    @Test
    fun `single-file JS cacheControl maps cleanly to defaultUrlCachePolicy`() = runBlocking {
        val adapter = createAdapter()

        fun scriptWithCacheControl(rawValue: String?): String {
            val cacheLine = rawValue?.let { "cacheControl: \"$it\"," }.orEmpty()
            return """
                module.exports = {
                  platform: "CacheControlJs",
                  version: "1.0.0",
                  $cacheLine
                  async getMediaSource() { return { url: "https://cdn.example.com/a.mp3" }; }
                };
            """.trimIndent()
        }

        val cases = listOf(
            "allow" to StreamCachePolicy.ALLOW,
            "cache" to StreamCachePolicy.ALLOW,
            "no-cache" to StreamCachePolicy.NO_STORE,
            "no-store" to StreamCachePolicy.NO_STORE,
            "no_store" to StreamCachePolicy.NO_STORE,
            null to StreamCachePolicy.NO_STORE,
        )
        for ((wireValue, expected) in cases) {
            val preview = adapter.inspectScript(scriptWithCacheControl(wireValue))
            assertEquals("JS cacheControl=$wireValue", expected, preview.defaultUrlCachePolicy)
        }

        val dynamicJs = """
            const resolvedPolicy = "allow";
            module.exports = {
              platform: "DynamicCacheControlJs",
              version: "1.0.0",
              cacheControl: resolvedPolicy,
              async getMediaSource() { return { url: "https://cdn.example.com/a.mp3" }; }
            };
        """.trimIndent()
        assertEquals(StreamCachePolicy.ALLOW, adapter.inspectScript(dynamicJs).defaultUrlCachePolicy)
    }

    @Test
    fun `modular plugin manifest cacheControl maps to defaultUrlCachePolicy with JS fallback`() = runBlocking {
        val adapter = createAdapter()

        val manifestCases = listOf(
            "allow" to StreamCachePolicy.ALLOW,
            "cache" to StreamCachePolicy.ALLOW,
            "no-cache" to StreamCachePolicy.NO_STORE,
            "no-store" to StreamCachePolicy.NO_STORE,
            "no_store" to StreamCachePolicy.NO_STORE,
        )
        for ((wireValue, expected) in manifestCases) {
            val pkg = PluginZipExtractor.extractFromZipBytes(
                buildZipPackage(
                    mapOf(
                        "plugin.json" to """
                            {
                              "schemaVersion": 1,
                              "id": "cache.manifest",
                              "name": "Cache Manifest",
                              "main": "index.js",
                              "cacheControl": "$wireValue"
                            }
                        """.trimIndent(),
                        "index.js" to "module.exports = { async getMediaSource() { return { url: 'https://cdn.example.com/a.mp3' }; } };",
                    ),
                ),
            )
            val preview = adapter.inspectPackage(pkg)
            assertEquals("manifest cacheControl=$wireValue", expected, preview.defaultUrlCachePolicy)
        }

        val manifestOverridesJs = PluginZipExtractor.extractFromZipBytes(
            buildZipPackage(
                mapOf(
                    "plugin.json" to """
                        {
                          "schemaVersion": 1,
                          "id": "cache.override",
                          "name": "Cache Override",
                          "main": "index.js",
                          "cacheControl": "no-store"
                        }
                    """.trimIndent(),
                    "index.js" to """
                        module.exports = {
                          cacheControl: "allow",
                          async getMediaSource() { return { url: "https://cdn.example.com/a.mp3" }; }
                        };
                    """.trimIndent(),
                ),
            ),
        )
        assertEquals(StreamCachePolicy.NO_STORE, adapter.inspectPackage(manifestOverridesJs).defaultUrlCachePolicy)

        val fallbackToJs = PluginZipExtractor.extractFromZipBytes(
            buildZipPackage(
                mapOf(
                    "plugin.json" to """
                        {
                          "schemaVersion": 1,
                          "id": "cache.fallback",
                          "name": "Cache Fallback",
                          "main": "index.js"
                        }
                    """.trimIndent(),
                    "index.js" to """
                        module.exports = {
                          cacheControl: "cache",
                          async getMediaSource() { return { url: "https://cdn.example.com/a.mp3" }; }
                        };
                    """.trimIndent(),
                ),
            ),
        )
        assertEquals(StreamCachePolicy.ALLOW, adapter.inspectPackage(fallbackToJs).defaultUrlCachePolicy)

        val omittedBoth = PluginZipExtractor.extractFromZipBytes(
            buildZipPackage(
                mapOf(
                    "plugin.json" to """
                        {
                          "schemaVersion": 1,
                          "id": "cache.omitted",
                          "name": "Cache Omitted",
                          "main": "index.js"
                        }
                    """.trimIndent(),
                    "index.js" to "module.exports = { async getMediaSource() { return { url: 'https://cdn.example.com/a.mp3' }; } };",
                ),
            ),
        )
        assertEquals(StreamCachePolicy.NO_STORE, adapter.inspectPackage(omittedBoth).defaultUrlCachePolicy)
    }

    @Test
    fun `LX enhancer inspection forwards cacheControl and maxPlaylistBatchSize for script and package`() = runBlocking {
        val adapter = createAdapter()
        val lxScript = """
            /**
             * @name Parity LX Enhancer
             * @version 1.0.0
             */
            lx.on(lx.EVENT_NAMES.request, async () => "https://cdn.example.com/hq.flac");
            lx.send(lx.EVENT_NAMES.inited, {
              cacheControl: "allow",
              requestPolicy: { maxPlaylistBatchSize: 18 },
              sources: { kw: { qualitys: ["128k", "flac"] } }
            });
        """.trimIndent()
        val scriptPreview = adapter.inspectScript(lxScript)
        assertEquals(StreamCachePolicy.ALLOW, scriptPreview.defaultUrlCachePolicy)
        assertEquals(18, scriptPreview.requestPolicy.maxPlaylistBatchSize)

        val lxPkg = PluginZipExtractor.extractFromZipBytes(
            buildZipPackage(
                mapOf(
                    "plugin.json" to """
                        {
                          "schemaVersion": 1,
                          "id": "lx.parity",
                          "name": "Parity LX Package",
                          "kind": "lx_enhancer",
                          "main": "index.js",
                          "cacheControl": "cache",
                          "requestPolicy": { "maxPlaylistBatchSize": 8 }
                        }
                    """.trimIndent(),
                    "index.js" to """
                        lx.on(lx.EVENT_NAMES.request, async () => "https://cdn.example.com/hq.flac");
                        lx.send(lx.EVENT_NAMES.inited, {
                          sources: { kw: { qualitys: ["128k", "flac"] } }
                        });
                    """.trimIndent(),
                ),
            ),
        )
        val pkgPreview = adapter.inspectPackage(lxPkg)
        assertEquals(StreamCachePolicy.ALLOW, pkgPreview.defaultUrlCachePolicy)
        assertEquals(8, pkgPreview.requestPolicy.maxPlaylistBatchSize)
    }
}
