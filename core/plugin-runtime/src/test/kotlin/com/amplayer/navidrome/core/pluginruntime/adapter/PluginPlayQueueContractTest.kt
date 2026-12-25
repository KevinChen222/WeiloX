package com.amplayer.navidrome.core.pluginruntime.adapter

import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.pluginruntime.auth.PluginAuthCoordinator
import com.amplayer.navidrome.core.pluginruntime.http.OkHttpPluginHttpProxy
import com.amplayer.navidrome.core.pluginruntime.manager.DefaultPluginManager
import com.amplayer.navidrome.core.pluginruntime.sandbox.InProcessQuickJsEngine
import com.amplayer.navidrome.core.pluginruntime.sandbox.PluginScriptException
import com.amplayer.navidrome.core.pluginruntime.security.AesGcmJvmPluginSecretCipher
import com.amplayer.navidrome.core.pluginruntime.security.PluginCookieJarRegistry
import com.amplayer.navidrome.core.pluginruntime.security.PluginEncryptedFileStore
import com.amplayer.navidrome.core.pluginruntime.security.PluginUserVariablesStore
import com.amplayer.navidrome.core.pluginruntime.verifier.PluginScriptVerifier
import com.amplayer.navidrome.core.source.PluginSavePlayQueueRequest
import java.io.File
import java.nio.file.Files
import java.time.Instant
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class PluginPlayQueueContractTest {

    private lateinit var tempDir: File
    private lateinit var engine: InProcessQuickJsEngine
    private lateinit var mfAdapter: MusicFreePluginAdapter
    private lateinit var manager: DefaultPluginManager

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("plugin_playqueue_test").toFile()
        val cipher = AesGcmJvmPluginSecretCipher()
        val fileStore = PluginEncryptedFileStore(tempDir, cipher)
        val cookieRegistry = PluginCookieJarRegistry(fileStore)
        val varsStore = PluginUserVariablesStore(fileStore)
        val httpProxy = OkHttpPluginHttpProxy(cookieRegistry, allowLoopbackForTests = true)
        engine = InProcessQuickJsEngine(httpProxy)
        mfAdapter = MusicFreePluginAdapter(engine)
        val lxAdapter = LxEnhancerAdapter(engine)
        val authCoordinator = PluginAuthCoordinator(
            adapter = mfAdapter,
            fileStore = fileStore,
            cookieJarRegistry = cookieRegistry,
            userVariablesStore = varsStore,
        )
        manager = DefaultPluginManager(
            fileStore = fileStore,
            jsEngine = engine,
            httpProxy = httpProxy,
            musicFreeAdapter = mfAdapter,
            lxEnhancerAdapter = lxAdapter,
            authCoordinator = authCoordinator,
        )
    }

    @After
    fun tearDown() {
        engine.close()
        tempDir.deleteRecursively()
    }

    @Test
    fun `getPlayQueue and savePlayQueue hooks round-trip songs, index, position, and metadata in QuickJS`() = runBlocking {
        val script = """
            module.exports = {
              platform: "CloudQueueDemo",
              version: "1.0.0",
              async getPlayQueue() {
                return {
                  entries: [
                    { id: "t1", title: "Alpha", artist: "Band A", duration: 200, customToken: "tok_1" },
                    { id: "t2", title: "Beta", artist: "Band B", duration: 185, customToken: "tok_2" }
                  ],
                  currentIndex: 1,
                  positionMs: 31500,
                  changed: "2026-04-12T10:00:00Z",
                  changedBy: "DesktopApp"
                };
              },
              async savePlayQueue(payload) {
                if (!payload || !Array.isArray(payload.songs) || payload.songs.length === 0) {
                  return { ok: false, message: "Empty queue rejected" };
                }
                if (payload.currentSongId === "reject_bool") {
                  return false;
                }
                const first = payload.songs[0];
                if (first.customToken !== "tok_1" || payload.positionMs !== 45000 || payload.currentIndex !== 1) {
                  return { ok: false, message: "Payload mismatch: " + JSON.stringify(payload) };
                }
                return { ok: true };
              }
            };
        """.trimIndent()

        val report = PluginScriptVerifier.verifySource(script)
        assertTrue("Expected verifier pass, errors=${report.errors}", report.passed)
        assertTrue("Expected remotePlayQueue capability", "remotePlayQueue" in report.enabledCapabilities)

        val preview = manager.previewPluginFromSource(script).getOrThrow()
        assertTrue(preview.capabilities.supportsRemotePlayQueue)
        assertEquals(60, PluginHookRegistry.ALL_HOOKS.size)

        val installed = manager.confirmInstallPlugin(preview).getOrThrow().plugin

        val remote = manager.getPlayQueue(installed.serverId).getOrThrow()
        assertNotNull(remote)
        remote!!
        assertEquals(listOf("t1", "t2"), remote.entries.map { it.id })
        assertEquals(1, remote.currentIndex)
        assertEquals("t2", remote.currentSongId)
        assertEquals(31_500L, remote.positionMs)
        assertEquals("DesktopApp", remote.changedBy)
        assertEquals(Instant.parse("2026-04-12T10:00:00Z").toEpochMilli(), remote.changedEpochMs)

        val savedOk = manager.savePlayQueue(
            installed.serverId,
            PluginSavePlayQueueRequest(
                songs = remote.entries,
                currentIndex = 1,
                currentSongId = "t2",
                positionMs = 45_000L,
            ),
        ).getOrThrow()
        assertTrue(savedOk)

        val boolFalse = manager.savePlayQueue(
            installed.serverId,
            PluginSavePlayQueueRequest(
                songs = remote.entries,
                currentIndex = 0,
                currentSongId = "reject_bool",
                positionMs = 0L,
            ),
        ).getOrThrow()
        assertFalse(boolFalse)

        val objErr = manager.savePlayQueue(
            installed.serverId,
            PluginSavePlayQueueRequest(songs = emptyList()),
        ).exceptionOrNull()
        assertTrue(objErr is PluginScriptException)
        assertTrue(objErr!!.message.orEmpty().contains("Empty queue rejected"))
    }

    @Test
    fun `getPlayQueue handles null response and unsupported plugin fails with UnsupportedOperationException`() = runBlocking {
        val nullScript = """
            module.exports = {
              platform: "NullQueueDemo",
              version: "1.0.0",
              async getPlayQueue() { return null; }
            };
        """.trimIndent()
        val nullPlugin = manager.confirmInstallPlugin(
            manager.previewPluginFromSource(nullScript).getOrThrow(),
        ).getOrThrow().plugin
        assertNull(manager.getPlayQueue(nullPlugin.serverId).getOrThrow())

        val unsupportedScript = """module.exports = { platform: "NoQueueDemo", version: "1.0.0" };"""
        val unsupportedPreview = manager.previewPluginFromSource(unsupportedScript).getOrThrow()
        assertFalse(unsupportedPreview.capabilities.supportsRemotePlayQueue)
        val unsupportedPlugin = manager.confirmInstallPlugin(unsupportedPreview).getOrThrow().plugin

        assertTrue(manager.getPlayQueue(unsupportedPlugin.serverId).exceptionOrNull() is UnsupportedOperationException)
        assertTrue(
            manager.savePlayQueue(
                unsupportedPlugin.serverId,
                PluginSavePlayQueueRequest(
                    songs = listOf(Song(id = "s1", serverId = unsupportedPlugin.serverId, title = "T", displayArtist = "A")),
                ),
            ).exceptionOrNull() is UnsupportedOperationException,
        )
    }
}
