package com.amplayer.navidrome.core.pluginruntime.adapter

import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.pluginruntime.http.PluginHttpProxy
import com.amplayer.navidrome.core.pluginruntime.http.PluginHttpRequest
import com.amplayer.navidrome.core.pluginruntime.http.PluginHttpResponse
import com.amplayer.navidrome.core.pluginruntime.sandbox.InProcessQuickJsEngine
import com.amplayer.navidrome.core.model.ServerId
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class PluginAlbumInfoPaginationAndMetadataTest {

    private val offlineProxy = object : PluginHttpProxy {
        override suspend fun execute(request: PluginHttpRequest): PluginHttpResponse =
            PluginHttpResponse(status = 0, url = request.url, error = "Offline test proxy")

        override fun cancelRequest(requestId: String) = Unit
        override fun cancelPlugin(pluginId: String) = Unit
        override fun cancelAll() = Unit
    }

    private lateinit var engine: InProcessQuickJsEngine
    private lateinit var adapter: MusicFreePluginAdapter

    @Before
    fun setUp() {
        engine = InProcessQuickJsEngine(offlineProxy)
        adapter = MusicFreePluginAdapter(jsEngine = engine)
    }

    @After
    fun tearDown() {
        engine.close()
    }

    @Test
    fun `getAlbumInfo accepts album alias payload and preserves rich page-1 metadata across pagination`() = runBlocking {
        val script = """
            module.exports = {
              platform: "Album Alias Source",
              version: "1.0.0",
              async getAlbumInfo(albumItem, page) {
                if (page === 1) {
                  return {
                    isEnd: false,
                    total: 3,
                    album: {
                      id: albumItem.id,
                      title: "Midnight Refraction",
                      artist: "Aurora Synth",
                      explicitStatus: "explicit",
                      editorialNotes: {
                        standard: "First paragraph.\n\nSecond paragraph."
                      },
                      pLine: "℗ 2026 Aurora Records",
                      cLine: "© 2026 Aurora Publishing",
                      recordLabels: ["Aurora Records", "Midnight Lab"],
                      edition: "Deluxe Edition",
                      genres: ["Electronic", "Ambient"],
                      releaseTypes: ["album"],
                      discTitles: { "1": "Disc One" }
                    },
                    musicList: [
                      { id: "t1", title: "Track 1", artist: "Aurora Synth", duration: 200, explicitStatus: "explicit" },
                      { id: "t2", title: "Track 2", artist: "Aurora Synth", duration: 210, explicitStatus: "clean" }
                    ]
                  };
                }
                return {
                  isEnd: true,
                  album: { id: albumItem.id, title: "Midnight Refraction" },
                  musicList: [
                    { id: "t3", title: "Track 3", artist: "Aurora Synth", duration: 185, trackNumber: 3 }
                  ]
                };
              }
            };
        """.trimIndent()

        val serverId = ServerId("plugin:album_alias")
        val seed = Album(id = "al_1", serverId = serverId, title = "al_1", displayArtist = "")

        val page1 = adapter.getAlbumInfo(
            pluginId = "album_alias",
            serverId = serverId,
            scriptCode = script,
            userVariables = emptyMap(),
            album = seed,
            page = 1,
        )
        assertFalse(page1.songsIsEnd)
        assertEquals(2, page1.songsNextPage)
        assertEquals("Midnight Refraction", page1.album.title)
        assertEquals(true, page1.album.isExplicit)
        assertEquals("First paragraph.\n\nSecond paragraph.", page1.album.description)
        assertEquals("℗ 2026 Aurora Records\n© 2026 Aurora Publishing", page1.album.copyright)
        assertEquals("Aurora Records, Midnight Lab", page1.album.recordLabel)
        assertEquals("Deluxe Edition", page1.album.releaseVersion)
        assertEquals(listOf("Electronic", "Ambient"), page1.album.genres)
        assertEquals(listOf("album"), page1.album.releaseTypes)
        assertEquals(mapOf(1 to "Disc One"), page1.album.discTitles)
        assertTrue(page1.songs[0].isExplicit)
        assertFalse(page1.songs[1].isExplicit)

        val page2 = adapter.getAlbumInfo(
            pluginId = "album_alias",
            serverId = serverId,
            scriptCode = script,
            userVariables = emptyMap(),
            album = page1.album,
            page = 2,
        )
        assertTrue(page2.songsIsEnd)
        assertEquals(1, page2.songs.size)
        // Page-2 partial `album` payload must NEVER wipe page-1 rich metadata!
        assertEquals(true, page2.album.isExplicit)
        assertEquals("First paragraph.\n\nSecond paragraph.", page2.album.description)
        assertEquals("℗ 2026 Aurora Records\n© 2026 Aurora Publishing", page2.album.copyright)
        assertEquals("Aurora Records, Midnight Lab", page2.album.recordLabel)
        assertEquals("Deluxe Edition", page2.album.releaseVersion)
        assertEquals(listOf("Electronic", "Ambient"), page2.album.genres)
        assertEquals(mapOf(1 to "Disc One"), page2.album.discTitles)
    }
}
