package com.amplayer.navidrome.core.pluginruntime.adapter

import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.pluginruntime.http.PluginHttpProxy
import com.amplayer.navidrome.core.pluginruntime.http.PluginHttpRequest
import com.amplayer.navidrome.core.pluginruntime.http.PluginHttpResponse
import com.amplayer.navidrome.core.pluginruntime.sandbox.InProcessQuickJsEngine
import com.amplayer.navidrome.core.source.AnimatedArtworkSourceKind
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PluginAnimatedArtworkContractTest {

    @Test
    fun `getAnimatedArtwork hook parses valid spec rejects unsafe schemes and degrades cleanly to null`() = runTest {
        val script = """
            module.exports = {
              platform: "AnimatedArtMock",
              version: "1.0.0",
              async getAnimatedArtwork(album) {
                if (album.id === "alb_motion") {
                  return {
                    squareVideoUrl: "https://cdn.example.com/art/sq.mp4",
                    tallVideoUrl: "https://cdn.example.com/art/tall.mp4",
                    aspectRatio: 0.75,
                    mimeType: "video/mp4",
                    headers: { "X-Art-Token": "demo" },
                    previewFrameUrl: "https://img.example.com/art/preview.jpg",
                    cacheControl: "no-store",
                    sourceKind: "plugin_external"
                  };
                }
                if (album.id === "alb_unsafe") {
                  return {
                    squareVideoUrl: "javascript:alert(1)",
                    tallVideoUrl: "file:///etc/passwd"
                  };
                }
                return null;
              }
            };
        """.trimIndent()

        val engine = InProcessQuickJsEngine(object : PluginHttpProxy {
            override suspend fun execute(request: PluginHttpRequest): PluginHttpResponse =
                PluginHttpResponse(status = 200, bodyText = "{}")

            override fun cancelRequest(requestId: String) = Unit
            override fun cancelPlugin(pluginId: String) = Unit
            override fun cancelAll() = Unit
        })
        try {
            val adapter = MusicFreePluginAdapter(jsEngine = engine)
            val inspected = adapter.inspectScript(script)
            assertTrue(inspected.capabilities.supportsAnimatedArtwork)
            assertTrue(PluginHookRegistry.GET_ANIMATED_ARTWORK in PluginHookRegistry.ALL_HOOKS)

            val serverId = ServerId("plugin:animated_mock")
            val motionSpec = adapter.getAnimatedArtwork(
                pluginId = "animated_mock",
                scriptCode = script,
                userVariables = emptyMap(),
                album = Album(id = "alb_motion", serverId = serverId, title = "Motion", displayArtist = "Artist"),
            )
            assertNotNull(motionSpec)
            assertEquals("https://cdn.example.com/art/sq.mp4", motionSpec!!.squareVideoUrl)
            assertEquals("https://cdn.example.com/art/tall.mp4", motionSpec.tallVideoUrl)
            assertEquals(0.75f, motionSpec.aspectRatio!!, 1e-4f)
            assertEquals("video/mp4", motionSpec.mimeType)
            assertEquals("demo", motionSpec.headers["X-Art-Token"])
            assertEquals("https://img.example.com/art/preview.jpg", motionSpec.previewFrameUrl)
            assertFalse(motionSpec.allowsDiskCache)
            assertEquals(AnimatedArtworkSourceKind.PLUGIN_EXTERNAL, motionSpec.sourceKind)

            val unsafeSpec = adapter.getAnimatedArtwork(
                pluginId = "animated_mock",
                scriptCode = script,
                userVariables = emptyMap(),
                album = Album(id = "alb_unsafe", serverId = serverId, title = "Unsafe", displayArtist = "Artist"),
            )
            assertNull("Unsafe non-http(s) URLs must be rejected", unsafeSpec)

            val staticSpec = adapter.getAnimatedArtwork(
                pluginId = "animated_mock",
                scriptCode = script,
                userVariables = emptyMap(),
                album = Album(id = "alb_static", serverId = serverId, title = "Static", displayArtist = "Artist"),
            )
            assertNull("Ordinary static albums must return null", staticSpec)
        } finally {
            engine.close()
        }
    }
}
