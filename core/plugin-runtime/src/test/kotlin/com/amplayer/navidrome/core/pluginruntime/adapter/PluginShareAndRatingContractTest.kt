package com.amplayer.navidrome.core.pluginruntime.adapter

import com.amplayer.navidrome.core.model.ServerId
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
import com.amplayer.navidrome.core.source.PluginSearchType
import com.amplayer.navidrome.core.source.PluginShareTargetType
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class PluginShareAndRatingContractTest {

    private lateinit var tempDir: File
    private lateinit var engine: InProcessQuickJsEngine
    private lateinit var mfAdapter: MusicFreePluginAdapter
    private lateinit var manager: DefaultPluginManager

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("plugin_share_rating_test").toFile()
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
    fun `PluginShareUrlExtractor validates http and https schemes and rejects unsafe schemes`() {
        assertEquals(
            "https://music.example.com/song/1",
            PluginShareUrlExtractor.extractShareUrl("""{"shareUrl":"https://music.example.com/song/1","webUrl":"https://fallback.example.com"}"""),
        )
        assertEquals(
            "https://music.example.com/web/2",
            PluginShareUrlExtractor.extractShareUrl("""{"webUrl":"https://music.example.com/web/2"}"""),
        )
        assertEquals(
            "http://music.example.com/ext/3",
            PluginShareUrlExtractor.extractShareUrl("""{"externalUrl":"http://music.example.com/ext/3"}"""),
        )
        assertEquals(
            "https://music.example.com/link/4",
            PluginShareUrlExtractor.extractShareUrl("""{"shareLink":"https://music.example.com/link/4"}"""),
        )
        // Unsafe shareUrl skipped in favor of valid webUrl
        assertEquals(
            "https://music.example.com/safe",
            PluginShareUrlExtractor.extractShareUrl("""{"shareUrl":"javascript:alert(1)","webUrl":"https://music.example.com/safe"}"""),
        )

        assertNull(PluginShareUrlExtractor.extractShareUrl("""{"shareUrl":"javascript:alert(1)"}"""))
        assertNull(PluginShareUrlExtractor.extractShareUrl("""{"shareUrl":"file:///etc/passwd"}"""))
        assertNull(PluginShareUrlExtractor.extractShareUrl("""{"shareUrl":"data:text/html,<h1>x</h1>"}"""))
        assertNull(PluginShareUrlExtractor.extractShareUrl("""{"shareUrl":"intent://scan/#Intent;end"}"""))
        assertNull(PluginShareUrlExtractor.extractShareUrl("""{"shareUrl":"https:///no-host"}"""))
        assertNull(PluginShareUrlExtractor.extractShareUrl("""{"shareUrl":"https://example.com/has space"}"""))
        assertNull(PluginShareUrlExtractor.extractShareUrl("not-json"))
        assertNull(PluginShareUrlExtractor.extractShareUrl(null))
    }

    @Test
    fun `getShareLink hook supports string and object results and rejects invalid schemes`() = runBlocking {
        val script = """
            module.exports = {
              platform: "ShareHookDemo",
              version: "1.0.0",
              async search(query, page, type) {
                return {
                  isEnd: true,
                  data: [
                    { id: "s_str", title: "String Share", artist: "Artist", userRating: 5 },
                    { id: "s_obj", title: "Object Share", artist: "Artist", userRating: 0 },
                    { id: "s_bad", title: "Bad Scheme", artist: "Artist", userRating: 9, webUrl: "https://fallback.example.com/s_bad" },
                    { id: "s_neg", title: "Negative Rating", artist: "Artist", userRating: -2 }
                  ]
                };
              },
              async getShareLink(itemType, item) {
                if (item.id === "s_str") {
                  return "https://music.example.com/" + itemType + "/" + item.id;
                }
                if (item.id === "s_obj") {
                  return {
                    url: "https://music.example.com/custom/" + item.id,
                    title: "Custom Title",
                    text: "Listen on Example"
                  };
                }
                if (item.id === "s_bad") {
                  return { url: "javascript:alert(1)", title: "Evil" };
                }
                return null;
              }
            };
        """.trimIndent()

        val preview = manager.previewPluginFromSource(script).getOrThrow()
        assertTrue(preview.capabilities.supportsShareLink)
        assertFalse(preview.capabilities.supportsSongRating)

        val installed = manager.confirmInstallPlugin(preview).getOrThrow().plugin
        val searchResult = manager.search(installed.serverId, "test", PluginSearchType.SONG, 1).getOrThrow()
        assertEquals(4, searchResult.songs.size)
        assertEquals(5, searchResult.songs[0].userRating)
        assertNull(searchResult.songs[1].userRating) // 0 maps to null
        assertNull(searchResult.songs[2].userRating) // 9 out of range maps to null
        assertNull(searchResult.songs[3].userRating) // -2 out of range maps to null

        val strShare = manager.getShareLink(
            serverId = installed.serverId,
            targetType = PluginShareTargetType.SONG,
            targetId = "s_str",
            targetPayloadJson = searchResult.songs[0].sourcePayloadJson,
        ).getOrThrow()
        assertEquals("https://music.example.com/song/s_str", strShare?.url)
        assertNull(strShare?.title)
        assertNull(strShare?.text)

        val objShare = manager.getShareLink(
            serverId = installed.serverId,
            targetType = PluginShareTargetType.ALBUM,
            targetId = "s_obj",
            targetPayloadJson = searchResult.songs[1].sourcePayloadJson,
        ).getOrThrow()
        assertEquals("https://music.example.com/custom/s_obj", objShare?.url)
        assertEquals("Custom Title", objShare?.title)
        assertEquals("Listen on Example", objShare?.text)

        // Hook returned javascript: -> rejected by adapter, falls back to entity's valid webUrl in ManagedPluginMusicSource
        val fallbackShare = manager.getShareLink(
            serverId = installed.serverId,
            targetType = PluginShareTargetType.SONG,
            targetId = "s_bad",
            targetPayloadJson = searchResult.songs[2].sourcePayloadJson,
        ).getOrThrow()
        assertEquals("https://fallback.example.com/s_bad", fallbackShare?.url)

        // Direct adapter check confirms invalid scheme returns null from hook itself
        val directAdapterResult = mfAdapter.getShareLink(
            pluginId = installed.pluginId,
            scriptCode = script,
            userVariables = emptyMap(),
            targetType = PluginShareTargetType.SONG,
            targetId = "s_bad",
            targetPayloadJson = null,
        )
        assertNull(directAdapterResult)
    }

    @Test
    fun `getShareUrl alias and entity shareUrl fallback without hook both work`() = runBlocking {
        val aliasScript = """
            module.exports = {
              platform: "ShareAliasDemo",
              version: "1.0.0",
              async getShareUrl(itemType, item) {
                return "https://alias.example.com/" + itemType + "/" + item.id;
              }
            };
        """.trimIndent()

        val aliasPreview = manager.previewPluginFromSource(aliasScript).getOrThrow()
        assertTrue(aliasPreview.capabilities.supportsShareLink)
        val aliasPlugin = manager.confirmInstallPlugin(aliasPreview).getOrThrow().plugin

        val aliasResult = manager.getShareLink(
            serverId = aliasPlugin.serverId,
            targetType = PluginShareTargetType.PLAYLIST,
            targetId = "pl_9",
            targetPayloadJson = """{"id":"pl_9","customKey":"abc"}""",
        ).getOrThrow()
        assertEquals("https://alias.example.com/playlist/pl_9", aliasResult?.url)

        val noHookScript = """
            module.exports = {
              platform: "EntityShareOnlyDemo",
              version: "1.0.0",
              async search() { return { isEnd: true, data: [] }; }
            };
        """.trimIndent()
        val noHookPreview = manager.previewPluginFromSource(noHookScript).getOrThrow()
        assertFalse(noHookPreview.capabilities.supportsShareLink)
        val noHookPlugin = manager.confirmInstallPlugin(noHookPreview).getOrThrow().plugin

        val entityFallback = manager.getShareLink(
            serverId = noHookPlugin.serverId,
            targetType = PluginShareTargetType.SONG,
            targetId = "s_1",
            targetPayloadJson = """{"id":"s_1","shareUrl":"https://entity.example.com/track/1"}""",
        ).getOrThrow()
        assertEquals("https://entity.example.com/track/1", entityFallback?.url)
    }

    @Test
    fun `setSongRating hook handles 0 to 5 ratings, boolean and object responses, and failure cases`() = runBlocking {
        val script = """
            module.exports = {
              platform: "RatingHookDemo",
              version: "1.0.0",
              async setSongRating(item, rating) {
                if (item.id === "fail_obj") {
                  return { ok: false, message: "Rating rejected by upstream" };
                }
                if (item.id === "fail_bool") {
                  return false;
                }
                if (item.id === "ok_obj") {
                  return { ok: true, rating: rating };
                }
                return rating >= 0 && rating <= 5;
              }
            };
        """.trimIndent()

        val report = PluginScriptVerifier.verifySource(script)
        assertTrue("Expected verifier pass, errors=${report.errors}", report.passed)
        assertTrue("Expected songRating capability", "songRating" in report.enabledCapabilities)

        val preview = manager.previewPluginFromSource(script).getOrThrow()
        assertTrue(preview.capabilities.supportsSongRating)
        val installed = manager.confirmInstallPlugin(preview).getOrThrow().plugin

        fun song(id: String) = Song(
            id = id,
            serverId = installed.serverId,
            title = "Song $id",
            displayArtist = "Artist",
            durationMs = 180_000L,
        )

        assertTrue(manager.setSongRating(installed.serverId, song("s1"), 5).getOrThrow())
        assertTrue(manager.setSongRating(installed.serverId, song("s1"), 0).getOrThrow())
        assertTrue(manager.setSongRating(installed.serverId, song("ok_obj"), 3).getOrThrow())
        assertFalse(manager.setSongRating(installed.serverId, song("fail_bool"), 4).getOrThrow())

        val objFailure = manager.setSongRating(installed.serverId, song("fail_obj"), 2).exceptionOrNull()
        assertNotNull(objFailure)
        assertTrue(objFailure is PluginScriptException)
        assertTrue(objFailure!!.message.orEmpty().contains("Rating rejected by upstream"))

        val outOfRangeFailure = manager.setSongRating(installed.serverId, song("s1"), 6).exceptionOrNull()
        assertTrue(outOfRangeFailure is IllegalArgumentException)

        // Verify unsupported plugin returns failure
        val unsupportedScript = """module.exports = { platform: "NoRatingDemo", version: "1.0.0" };"""
        val unsupportedPlugin = manager.confirmInstallPlugin(
            manager.previewPluginFromSource(unsupportedScript).getOrThrow(),
        ).getOrThrow().plugin
        val unsupportedErr = manager.setSongRating(
            unsupportedPlugin.serverId,
            Song(id = "s1", serverId = unsupportedPlugin.serverId, title = "T", displayArtist = "A"),
            4,
        ).exceptionOrNull()
        assertTrue(unsupportedErr is UnsupportedOperationException)
    }
}
