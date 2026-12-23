package com.amplayer.navidrome.core.pluginruntime.testing

import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.pluginruntime.adapter.LxEnhancerAdapter
import com.amplayer.navidrome.core.pluginruntime.adapter.MusicFreePluginAdapter
import com.amplayer.navidrome.core.pluginruntime.auth.PluginAuthCoordinator
import com.amplayer.navidrome.core.pluginruntime.cache.PluginSnapshotCacheStore
import com.amplayer.navidrome.core.pluginruntime.http.OkHttpPluginHttpProxy
import com.amplayer.navidrome.core.pluginruntime.manager.DefaultPluginManager
import com.amplayer.navidrome.core.pluginruntime.sandbox.InProcessQuickJsEngine
import com.amplayer.navidrome.core.pluginruntime.security.PluginCookieJarRegistry
import com.amplayer.navidrome.core.pluginruntime.security.PluginEncryptedFileStore
import com.amplayer.navidrome.core.pluginruntime.security.PluginEncryptedStorage
import com.amplayer.navidrome.core.pluginruntime.security.PluginSecretCipher
import com.amplayer.navidrome.core.pluginruntime.security.PluginUserVariablesStore
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.source.PluginHomeShelfFeed
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PluginRuntimeTestBridgeTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val passthroughCipher = object : PluginSecretCipher {
        override fun encrypt(plaintext: String): String = plaintext
        override fun decrypt(ciphertext: String): String = ciphertext
    }

    @Test
    fun `inspects actual exported primary hooks, qrAuth hooks, cache count, and secret-free userVariable presence`() =
        runBlocking {
            val rootDir = File(tempFolder.root, "plugins_primary")
            val cacheDir = File(tempFolder.root, "cache_primary")
            val fileStore = PluginEncryptedFileStore(rootDir, passthroughCipher)
            val cookieRegistry = PluginCookieJarRegistry(fileStore)
            val userVarsStore = PluginUserVariablesStore(fileStore)
            val storage = PluginEncryptedStorage(fileStore)
            val snapshotStore = PluginSnapshotCacheStore(cacheDir)
            val httpProxy = OkHttpPluginHttpProxy(cookieRegistry, allowLoopbackForTests = true)
            val jsEngine = InProcessQuickJsEngine(httpProxy)
            try {
                val mfAdapter = MusicFreePluginAdapter(jsEngine = jsEngine, encryptedStorage = storage)
                val lxAdapter = LxEnhancerAdapter(jsEngine = jsEngine, encryptedStorage = storage)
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
                    encryptedStorage = storage,
                )
                val script = """
                    module.exports = {
                      platform: "ExportInspectSource",
                      version: "1.2.3",
                      userVariables: [
                        { key: "apiToken", name: "API Token", secret: true },
                        { key: "region", name: "Region" }
                      ],
                      qrAuth: {
                        async createQr() { return { key: "k", qrUrl: "https://example.com/qr" }; },
                        async pollQr() { return { status: "WAITING" }; }
                      },
                      async search() { return { isEnd: true, data: [] }; },
                      async getUserLikedSongIds() { return []; },
                      async addSongsToPlaylist() { return true; }
                    };
                """.trimIndent()
                val installed = manager.confirmInstallPlugin(
                    manager.previewPluginFromSource(script).getOrThrow(),
                ).getOrThrow().plugin

                userVarsStore.saveVariables(installed.pluginId, mapOf("apiToken" to "super-secret-value"))
                snapshotStore.saveHomeFeed(installed.pluginId, "guest", PluginHomeShelfFeed())

                val bridge = DefaultPluginRuntimeTestBridge(
                    fileStore = fileStore,
                    jsEngine = jsEngine,
                    lxEnhancerAdapter = lxAdapter,
                    userVariablesStore = userVarsStore,
                    snapshotCacheStore = snapshotStore,
                    hostVersionProvider = { "2.0.51" },
                )

                val exports = bridge.inspectInstalledExports(installed)
                assertEquals("2.0.51", exports.hostVersion)
                assertTrue("search" in exports.exportedHooks)
                assertTrue("getUserLikedSongIds" in exports.exportedHooks)
                assertFalse("getUserLikedSongs" in exports.exportedHooks)
                assertTrue("addSongsToPlaylist" in exports.exportedHooks)
                assertFalse("removeSongsFromPlaylist" in exports.exportedHooks)
                assertTrue(DefaultPluginRuntimeTestBridge.HOOK_QR_CREATE in exports.exportedHooks)
                assertTrue(DefaultPluginRuntimeTestBridge.HOOK_QR_POLL in exports.exportedHooks)
                assertTrue(exports.lxEnhancerActions.isEmpty())
                assertEquals(1, exports.cacheEntryCount)

                val presence = bridge.userVariablePresence(installed)
                assertEquals(mapOf("apiToken" to true, "region" to false), presence)
            } finally {
                jsEngine.close()
            }
        }

    @Test
    fun `inspects and executes LX enhancer musicUrl and lyric actions`() = runBlocking {
        val rootDir = File(tempFolder.root, "plugins_lx")
        val fileStore = PluginEncryptedFileStore(rootDir, passthroughCipher)
        val cookieRegistry = PluginCookieJarRegistry(fileStore)
        val userVarsStore = PluginUserVariablesStore(fileStore)
        val storage = PluginEncryptedStorage(fileStore)
        val httpProxy = OkHttpPluginHttpProxy(cookieRegistry, allowLoopbackForTests = true)
        val jsEngine = InProcessQuickJsEngine(httpProxy)
        try {
            val mfAdapter = MusicFreePluginAdapter(jsEngine = jsEngine, encryptedStorage = storage)
            val lxAdapter = LxEnhancerAdapter(jsEngine = jsEngine, encryptedStorage = storage)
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
                encryptedStorage = storage,
            )
            val lxScript = """
                /**
                 * @name Bridge LX Enhancer
                 * @version 2.0.0
                 */
                lx.on(lx.EVENT_NAMES.request, async ({ source, action, info }) => {
                  if (action === "musicUrl") {
                    return "https://cdn.example.com/" + source + "/" + info.musicInfo.id + ".flac";
                  }
                  if (action === "lyric") {
                    return { lyric: "[00:01.00]LX Line One\n[00:04.00]LX Line Two" };
                  }
                  return null;
                });
                lx.send(lx.EVENT_NAMES.inited, {
                  sources: {
                    kw: { actions: ["musicUrl", "lyric"], qualitys: ["128k", "320k", "flac"] }
                  }
                });
            """.trimIndent()
            val installed = manager.confirmInstallPlugin(
                manager.previewPluginFromSource(lxScript).getOrThrow(),
            ).getOrThrow().plugin

            val bridge = DefaultPluginRuntimeTestBridge(
                fileStore = fileStore,
                jsEngine = jsEngine,
                lxEnhancerAdapter = lxAdapter,
                userVariablesStore = userVarsStore,
            )

            val exports = bridge.inspectInstalledExports(installed)
            assertEquals(
                setOf(DefaultPluginRuntimeTestBridge.LX_ACTION_MUSIC_URL, DefaultPluginRuntimeTestBridge.LX_ACTION_LYRIC),
                exports.lxEnhancerActions,
            )

            val song = Song(
                id = "track-7",
                serverId = ServerId("plugin:demo"),
                title = "LX Song",
                displayArtist = "LX Artist",
            )
            val streamResult = bridge.executeLxAction(
                enhancer = installed,
                action = "lx.musicUrl",
                song = song,
                qualityTier = AudioQualityTier.LOSSLESS,
                sourceKeyOverride = "kw",
            )
            assertTrue(streamResult.ok)
            assertEquals("https://cdn.example.com/kw/track-7.flac", streamResult.resolvedStream?.uri)

            val lyricResult = bridge.executeLxAction(
                enhancer = installed,
                action = "lx.lyric",
                song = song,
                sourceKeyOverride = "kw",
            )
            assertTrue(lyricResult.ok)
            assertNotNull(lyricResult.rawLyrics?.rawLrc)
            assertTrue(lyricResult.rawLyrics!!.rawLrc!!.contains("LX Line One"))
        } finally {
            jsEngine.close()
        }
    }
}
