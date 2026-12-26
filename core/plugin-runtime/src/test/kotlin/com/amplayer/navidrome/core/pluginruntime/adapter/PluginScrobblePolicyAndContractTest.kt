package com.amplayer.navidrome.core.pluginruntime.adapter

import com.amplayer.navidrome.core.model.EndpointTlsMode
import com.amplayer.navidrome.core.model.ServerEndpoint
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.network.ServerEndpointResolver
import com.amplayer.navidrome.core.network.budget.DefaultPerSourceTrafficBudget
import com.amplayer.navidrome.core.network.tls.TofuCertificateRegistry
import com.amplayer.navidrome.core.pluginruntime.auth.PluginAuthCoordinator
import com.amplayer.navidrome.core.pluginruntime.cache.PluginSnapshotCacheStore
import com.amplayer.navidrome.core.pluginruntime.http.OkHttpPluginHttpProxy
import com.amplayer.navidrome.core.pluginruntime.manager.DefaultPluginInstanceNetworkRegistrar
import com.amplayer.navidrome.core.pluginruntime.manager.DefaultPluginManager
import com.amplayer.navidrome.core.pluginruntime.navidrome.MockOpenSubsonicServer
import com.amplayer.navidrome.core.pluginruntime.pkg.PluginZipExtractor
import com.amplayer.navidrome.core.pluginruntime.sandbox.InProcessQuickJsEngine
import com.amplayer.navidrome.core.pluginruntime.sandbox.ServerEndpointSandboxBridge
import com.amplayer.navidrome.core.pluginruntime.security.AesGcmJvmPluginSecretCipher
import com.amplayer.navidrome.core.pluginruntime.security.PluginCookieJarRegistry
import com.amplayer.navidrome.core.pluginruntime.security.PluginEncryptedFileStore
import com.amplayer.navidrome.core.pluginruntime.security.PluginEncryptedStorage
import com.amplayer.navidrome.core.pluginruntime.security.PluginUserVariablesStore
import com.amplayer.navidrome.core.pluginruntime.verifier.PluginScriptVerifier
import com.amplayer.navidrome.core.source.PluginEffectiveNetworkPolicyRegistry
import com.amplayer.navidrome.core.source.PluginEndpointListCodec
import com.amplayer.navidrome.core.source.PluginEndpointListConfig
import com.amplayer.navidrome.core.source.PluginScrobbleItem
import com.amplayer.navidrome.core.source.PluginScrobblePolicy
import com.amplayer.navidrome.core.source.PluginScrobbleRequest
import com.amplayer.navidrome.core.source.ScrobbleEndReason
import com.amplayer.navidrome.core.source.ScrobbleEventType
import com.amplayer.navidrome.core.source.ScrobbleMediaType
import com.amplayer.navidrome.core.source.ScrobbleSourceContext
import com.amplayer.navidrome.core.source.ScrobbleSourceType
import com.amplayer.navidrome.core.source.ScrobbleSubmissionTiming
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class PluginScrobblePolicyAndContractTest {

    private lateinit var tempDir: File
    private lateinit var engine: InProcessQuickJsEngine
    private lateinit var mfAdapter: MusicFreePluginAdapter
    private lateinit var manager: DefaultPluginManager
    private lateinit var encryptedStorage: PluginEncryptedStorage

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("plugin_scrobble_contract_").toFile()
        val cipher = AesGcmJvmPluginSecretCipher()
        val fileStore = PluginEncryptedFileStore(File(tempDir, "plugins"), cipher)
        val cookieRegistry = PluginCookieJarRegistry(fileStore)
        val varsStore = PluginUserVariablesStore(fileStore)
        encryptedStorage = PluginEncryptedStorage(fileStore)
        val tofuRegistry = TofuCertificateRegistry()
        val endpointResolver = ServerEndpointResolver()
        val trafficBudget = DefaultPerSourceTrafficBudget()
        val effectivePolicyRegistry = PluginEffectiveNetworkPolicyRegistry()
        val httpProxy = OkHttpPluginHttpProxy(
            cookieJarRegistry = cookieRegistry,
            allowLoopbackForTests = true,
            certificateRegistry = tofuRegistry,
            endpointResolver = endpointResolver,
            perSourceTrafficBudget = trafficBudget,
        )
        val sandboxBridge = ServerEndpointSandboxBridge(
            endpointResolver = endpointResolver,
            certificateRegistry = tofuRegistry,
        )
        engine = InProcessQuickJsEngine(
            httpProxy = httpProxy,
            endpointContextProvider = sandboxBridge,
            endpointOutcomeReporter = sandboxBridge,
        )
        mfAdapter = MusicFreePluginAdapter(
            jsEngine = engine,
            encryptedStorage = encryptedStorage,
            httpProxy = httpProxy,
        )
        val lxAdapter = LxEnhancerAdapter(
            jsEngine = engine,
            encryptedStorage = encryptedStorage,
        )
        val authCoordinator = PluginAuthCoordinator(
            adapter = mfAdapter,
            fileStore = fileStore,
            cookieJarRegistry = cookieRegistry,
            userVariablesStore = varsStore,
        )
        val registrar = DefaultPluginInstanceNetworkRegistrar(
            certificateRegistry = tofuRegistry,
            endpointResolver = endpointResolver,
            httpProxy = httpProxy,
            effectivePolicyRegistry = effectivePolicyRegistry,
            perSourceTrafficBudget = trafficBudget,
        )
        manager = DefaultPluginManager(
            fileStore = fileStore,
            jsEngine = engine,
            httpProxy = httpProxy,
            musicFreeAdapter = mfAdapter,
            lxEnhancerAdapter = lxAdapter,
            authCoordinator = authCoordinator,
            snapshotCacheStore = PluginSnapshotCacheStore(File(tempDir, "snapshots")),
            encryptedStorage = encryptedStorage,
            networkRegistrar = registrar,
        )
    }

    @After
    fun tearDown() {
        runCatching { engine.close() }
        runCatching { tempDir.deleteRecursively() }
    }

    @Test
    fun `manifest scrobblePolicy parses, persists through DefaultPluginManager, and exposes rich scrobble JS payload`() = runBlocking {
        val manifest = """
            {
              "schemaVersion": 1,
              "id": "scrobble_rich_demo",
              "name": "Scrobble Rich Demo",
              "version": "1.0.0",
              "kind": "primary",
              "main": "index.js",
              "scrobblePolicy": {
                "supportsNowPlaying": false,
                "submissionTiming": "track_end",
                "maxBatchSize": 12,
                "minListenSeconds": 45,
                "minListenRatio": 0.6,
                "supportsPodcastProgress": true,
                "podcastProgressIntervalSec": 30,
                "requiresAuth": false
              }
            }
        """.trimIndent()
        val entryJs = """
            module.exports = {
              platform: "Scrobble Rich Demo",
              version: "1.0.0",
              async search(query, page, type) { return { isEnd: true, data: [] }; },
              async getMediaSource(item, quality) { return { url: "https://cdn.example.com/" + item.id + ".mp3" }; },
              async scrobble(request) {
                const item = request.items[0];
                env.storage.set("captured_scrobble", JSON.stringify({
                  submission: request.submission,
                  songId: item.song.id,
                  songTitle: item.song.title,
                  vendorMid: item.song.vendorMid,
                  playedAtEpochMs: item.playedAtEpochMs,
                  startedAtEpochMs: item.startedAtEpochMs,
                  endedAtEpochMs: item.endedAtEpochMs,
                  playedDurationMs: item.playedDurationMs,
                  durationMs: item.durationMs,
                  startPositionMs: item.startPositionMs,
                  endPositionMs: item.endPositionMs,
                  playbackSpeed: item.playbackSpeed,
                  endReason: item.endReason,
                  eventType: item.eventType,
                  mediaType: item.mediaType,
                  sourceType: item.sourceContext && item.sourceContext.type,
                  sourceId: item.sourceContext && item.sourceContext.sourceId,
                  sourceTitle: item.sourceContext && item.sourceContext.title,
                  isOfflinePlayback: item.isOfflinePlayback
                }));
                return { ok: true };
              }
            };
        """.trimIndent()

        val zipBytes = buildZip(mapOf("plugin.json" to manifest, "index.js" to entryJs))
        val verifierReport = PluginScriptVerifier.verifyPackageBytes(zipBytes)
        assertTrue("Expected valid package: ${verifierReport.errors}", verifierReport.passed)
        val previewPolicy = verifierReport.preview!!.scrobblePolicy
        assertFalse(previewPolicy.supportsNowPlaying)
        assertEquals(ScrobbleSubmissionTiming.TRACK_END, previewPolicy.submissionTiming)
        assertEquals(12, previewPolicy.effectiveMaxBatchSize)
        assertEquals(45, previewPolicy.effectiveMinListenSeconds)
        assertEquals(0.6, previewPolicy.effectiveMinListenRatio, 1e-6)
        assertTrue(previewPolicy.supportsPodcastProgress)
        assertEquals(30, previewPolicy.effectivePodcastProgressIntervalSec)
        assertFalse(previewPolicy.requiresAuth)

        val pkg = manager.installFromZipBytes(zipBytes, srcUrl = null).getOrThrow()
        assertEquals(previewPolicy, pkg.scrobblePolicy)
        val installed = manager.installedPlugins.value.first { it.packageId == pkg.packageId }
        assertEquals(previewPolicy, installed.scrobblePolicy)
        val source = requireNotNull(manager.getSource(installed.serverId))
        assertEquals(previewPolicy, source.scrobblePolicy)

        val richSong = Song(
            id = "track_777",
            serverId = installed.serverId,
            title = "Harder Better Faster Stronger",
            albumId = "alb_disc",
            albumTitle = "Discovery",
            displayArtist = "Daft Punk",
            durationMs = 224_000L,
            sourcePayloadJson = """{"vendorMid":"mid_hb_777"}""",
        )
        val ok = source.scrobble(
            PluginScrobbleRequest(
                items = listOf(
                    PluginScrobbleItem(
                        song = richSong,
                        playedAtEpochMs = 1_750_000_000_000L,
                        startedAtEpochMs = 1_750_000_000_000L,
                        endedAtEpochMs = 1_750_000_200_000L,
                        playedDurationMs = 195_000L,
                        durationMs = 224_000L,
                        startPositionMs = 5_000L,
                        endPositionMs = 200_000L,
                        playbackSpeed = 1.25f,
                        endReason = ScrobbleEndReason.SKIPPED,
                        eventType = ScrobbleEventType.ENDED,
                        mediaType = ScrobbleMediaType.SONG,
                        sourceContext = ScrobbleSourceContext(
                            type = ScrobbleSourceType.PLAYLIST,
                            sourceId = "pl_annual_2026",
                            title = "Annual Top Mix",
                        ),
                        isOfflinePlayback = true,
                    ),
                ),
                submission = true,
            ),
        ).getOrThrow()
        assertTrue(ok)

        val capturedElem = encryptedStorage.getAll(installed.pluginId)["captured_scrobble"]
        assertNotNull(capturedElem)
        val captured = Json.parseToJsonElement(capturedElem!!.jsonPrimitive.content).jsonObject
        assertTrue(captured["submission"]!!.jsonPrimitive.boolean)
        assertEquals("track_777", captured["songId"]!!.jsonPrimitive.content)
        assertEquals("Harder Better Faster Stronger", captured["songTitle"]!!.jsonPrimitive.content)
        assertEquals("mid_hb_777", captured["vendorMid"]!!.jsonPrimitive.content)
        assertEquals(1_750_000_000_000L, captured["playedAtEpochMs"]!!.jsonPrimitive.long)
        assertEquals(1_750_000_000_000L, captured["startedAtEpochMs"]!!.jsonPrimitive.long)
        assertEquals(1_750_000_200_000L, captured["endedAtEpochMs"]!!.jsonPrimitive.long)
        assertEquals(195_000L, captured["playedDurationMs"]!!.jsonPrimitive.long)
        assertEquals(224_000L, captured["durationMs"]!!.jsonPrimitive.long)
        assertEquals(5_000L, captured["startPositionMs"]!!.jsonPrimitive.long)
        assertEquals(200_000L, captured["endPositionMs"]!!.jsonPrimitive.long)
        assertEquals(1.25, captured["playbackSpeed"]!!.jsonPrimitive.content.toDouble(), 1e-3)
        assertEquals("skipped", captured["endReason"]!!.jsonPrimitive.content)
        assertEquals("ended", captured["eventType"]!!.jsonPrimitive.content)
        assertEquals("song", captured["mediaType"]!!.jsonPrimitive.content)
        assertEquals("playlist", captured["sourceType"]!!.jsonPrimitive.content)
        assertEquals("pl_annual_2026", captured["sourceId"]!!.jsonPrimitive.content)
        assertEquals("Annual Top Mix", captured["sourceTitle"]!!.jsonPrimitive.content)
        assertTrue(captured["isOfflinePlayback"]!!.jsonPrimitive.boolean)
    }

    @Test
    fun `verifier rejects out-of-range scrobblePolicy and warns when scrobble hook is absent`() = runBlocking {
        val badManifest = """
            {
              "schemaVersion": 1,
              "id": "scrobble_bad_policy",
              "name": "Bad Scrobble Policy",
              "version": "1.0.0",
              "kind": "primary",
              "main": "index.js",
              "scrobblePolicy": {
                "submissionTiming": "bogus",
                "maxBatchSize": 99,
                "minListenSeconds": 1,
                "minListenRatio": 2.5,
                "podcastProgressIntervalSec": 3
              }
            }
        """.trimIndent()
        val entryJs = """
            module.exports = {
              platform: "Bad Scrobble Policy",
              async search() { return { isEnd: true, data: [] }; },
              async getMediaSource() { return { url: "https://cdn.example.com/a.mp3" }; },
              async scrobble() { return true; }
            };
        """.trimIndent()
        val badReport = PluginScriptVerifier.verifyPackageBytes(
            buildZip(mapOf("plugin.json" to badManifest, "index.js" to entryJs)),
        )
        assertFalse("Out-of-range scrobblePolicy must fail verification", badReport.passed)
        assertTrue(badReport.errors.any { it.contains("scrobblePolicy") })

        // Single-file JS with scrobblePolicy but no scrobble() hook emits warning.
        val noHookScript = """
            module.exports = {
              platform: "NoScrobbleHookPlugin",
              version: "1.0.0",
              scrobblePolicy: {
                submissionTiming: "track_end",
                maxBatchSize: 10
              },
              async search() { return { isEnd: true, data: [] }; },
              async getMediaSource() { return { url: "https://cdn.example.com/a.mp3" }; }
            };
        """.trimIndent()
        val warnReport = PluginScriptVerifier.verifySource(noHookScript)
        assertTrue("Valid policy bounds without scrobble hook should warn, not fail", warnReport.passed)
        assertTrue(warnReport.warnings.any { it.contains("scrobblePolicy") && it.contains("scrobble") })
    }

    @Test
    fun `unmodified plugins navidrome stays 100 percent backward compatible with rich Issue 64 scrobble payload`() = runBlocking {
        MockOpenSubsonicServer(serverLabel = "compat").use { server ->
            val navidromeDir = listOf(
                File("plugins/navidrome"),
                File("../plugins/navidrome"),
                File("../../plugins/navidrome"),
            ).firstOrNull { File(it, "plugin.json").isFile }
                ?: error("Could not locate plugins/navidrome")
            val extracted = PluginZipExtractor.extractFromDirectory(navidromeDir)
            manager.installFromZipBytes(extracted.rawZipBytes, srcUrl = null, autoCreateInstance = false).getOrThrow()
            val inst = manager.createInstance(
                packageId = "weilox.navidrome",
                instanceName = "Navidrome Compat",
                instanceId = "compat",
                initialUserVariables = mapOf(
                    "endpoints" to PluginEndpointListCodec.encode(
                        PluginEndpointListConfig(
                            endpoints = listOf(
                                ServerEndpoint(
                                    id = "lan-compat",
                                    label = "lan-compat",
                                    url = server.baseUrl,
                                    allowInsecureHttp = true,
                                    tlsMode = EndpointTlsMode.SYSTEM_DEFAULT,
                                ),
                            ),
                        ),
                    ),
                    "authMode" to "token_salt",
                    "username" to server.expectedUsername,
                    "password" to server.expectedPassword,
                ),
            ).getOrThrow()

            // Unmodified Navidrome omits scrobblePolicy -> receives legacy default policy.
            assertEquals(PluginScrobblePolicy.DEFAULT, inst.scrobblePolicy)
            val source = requireNotNull(manager.getSource(inst.serverId))
            assertEquals(PluginScrobblePolicy.DEFAULT, source.scrobblePolicy)

            val richSong = Song(
                id = "compat-song-1",
                serverId = inst.serverId,
                title = "Aerodynamic",
                albumId = "compat-alb-1",
                albumTitle = "Discovery",
                displayArtist = "Daft Punk",
                durationMs = 212_000L,
                sourcePayloadJson = """{"subsonicId":"compat-song-1"}""",
            )
            // Now playing + final rich submission must both succeed cleanly without modifying plugins/navidrome!
            val npOk = source.scrobble(
                PluginScrobbleRequest(
                    items = listOf(
                        PluginScrobbleItem(
                            song = richSong,
                            playedAtEpochMs = 1_760_000_000_000L,
                            startedAtEpochMs = 1_760_000_000_000L,
                            eventType = ScrobbleEventType.NOW_PLAYING,
                            mediaType = ScrobbleMediaType.SONG,
                            sourceContext = ScrobbleSourceContext(ScrobbleSourceType.ALBUM, "compat-alb-1", "Discovery"),
                        ),
                    ),
                    submission = false,
                ),
            ).getOrThrow()
            assertTrue(npOk)

            val subOk = source.scrobble(
                PluginScrobbleRequest(
                    items = listOf(
                        PluginScrobbleItem(
                            song = richSong,
                            playedAtEpochMs = 1_760_000_000_000L,
                            startedAtEpochMs = 1_760_000_000_000L,
                            endedAtEpochMs = 1_760_000_180_000L,
                            playedDurationMs = 180_000L,
                            durationMs = 212_000L,
                            startPositionMs = 0L,
                            endPositionMs = 180_000L,
                            playbackSpeed = 1.0f,
                            endReason = ScrobbleEndReason.COMPLETED,
                            eventType = ScrobbleEventType.ENDED,
                            mediaType = ScrobbleMediaType.SONG,
                            sourceContext = ScrobbleSourceContext(ScrobbleSourceType.ALBUM, "compat-alb-1", "Discovery"),
                            isOfflinePlayback = false,
                        ),
                    ),
                    submission = true,
                ),
            ).getOrThrow()
            assertTrue(subOk)

            val scrobbleCalls = server.recordedCalls.filter { it.endpoint == "scrobble" }
            assertEquals(2, scrobbleCalls.size)
            assertEquals("false", scrobbleCalls[0].param("submission"))
            assertEquals("true", scrobbleCalls[1].param("submission"))
            assertEquals("compat-song-1", scrobbleCalls[1].param("id"))
            assertEquals("1760000000000", scrobbleCalls[1].param("time"))
        }
    }

    private fun buildZip(files: Map<String, String>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zos ->
            files.forEach { (name, content) ->
                zos.putNextEntry(ZipEntry(name))
                zos.write(content.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
        }
        return out.toByteArray()
    }
}
