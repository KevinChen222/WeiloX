package com.amplayer.navidrome.core.pluginruntime.adapter

import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.pluginruntime.auth.PluginAuthCoordinator
import com.amplayer.navidrome.core.pluginruntime.cache.PluginSnapshotCacheStore
import com.amplayer.navidrome.core.pluginruntime.http.OkHttpPluginHttpProxy
import com.amplayer.navidrome.core.pluginruntime.manager.DefaultPluginManager
import com.amplayer.navidrome.core.pluginruntime.sandbox.InProcessQuickJsEngine
import com.amplayer.navidrome.core.pluginruntime.security.AesGcmJvmPluginSecretCipher
import com.amplayer.navidrome.core.pluginruntime.security.PluginCookieJarRegistry
import com.amplayer.navidrome.core.pluginruntime.security.PluginEncryptedFileStore
import com.amplayer.navidrome.core.pluginruntime.security.PluginEncryptedStorage
import com.amplayer.navidrome.core.pluginruntime.security.PluginUserVariablesStore
import com.amplayer.navidrome.core.source.PluginSearchType
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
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

/**
 * Clean-room end-to-end verification of WeiloX v2.0.33 multi-page playlist, topList, album,
 * and account library pagination across `:core:plugin-runtime` and QuickJS + MockWebServer.
 */
class PluginRuntimeV2033Test {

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

    private val nowMs = AtomicLong(1_771_000_000_000L)

    @Before
    fun setUp() {
        server = MockWebServer()
        server.dispatcher = createDispatcher()
        server.start()

        filesRootDir = Files.createTempDirectory("plugin_v2033_nobackup").toFile()
        cacheRootDir = Files.createTempDirectory("plugin_v2033_cache").toFile()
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
        )
        lxAdapter = LxEnhancerAdapter(
            jsEngine = engine,
            clockMs = nowMs::get,
            encryptedStorage = encryptedStorage,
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
    fun `266-track playlist paginates cleanly across 3 pages via HTTP while preserving sourcePayloadJson`() =
        runBlocking {
            val baseUrl = server.url("").toString().trimEnd('/')
            val script = """
                const axios = require("axios");
                module.exports = {
                  platform: "Paged Playlist Source",
                  version: "1.0.0",
                  async getUserPlaylists(page) {
                    return {
                      isEnd: true,
                      created: [
                        {
                          id: "sheet_266",
                          title: "Marathon Mix",
                          worksNum: 266,
                          opaqueCursor: "cur_seed_alpha",
                          nestedMeta: { region: "studio", tier: 3 }
                        }
                      ]
                    };
                  },
                  async getMusicSheetInfo(sheetItem, page) {
                    if (sheetItem.opaqueCursor !== "cur_seed_alpha") {
                      throw new Error("Missing preserved opaqueCursor: " + JSON.stringify(sheetItem));
                    }
                    if (!sheetItem.nestedMeta || sheetItem.nestedMeta.region !== "studio") {
                      throw new Error("Missing preserved nestedMeta: " + JSON.stringify(sheetItem));
                    }
                    if (page > 1 && sheetItem.page1Token !== "tok_from_page1") {
                      throw new Error("Missing page1Token on page " + page);
                    }
                    const resp = await axios.get("$baseUrl/playlist/sheet_266", {
                      params: { page, cursor: sheetItem.opaqueCursor }
                    });
                    const body = resp.data;
                    return {
                      isEnd: body.isEnd,
                      sheetItem: {
                        id: sheetItem.id,
                        title: "Marathon Mix (Full)",
                        description: "All 266 tracks",
                        worksNum: body.total,
                        page1Token: "tok_from_page1"
                      },
                      musicList: body.tracks
                    };
                  }
                };
            """.trimIndent()

            val installed = manager.confirmInstallPlugin(
                manager.previewPluginFromSource(script).getOrThrow(),
            ).getOrThrow().plugin

            val seedPlaylist = manager.getUserPlaylists(installed.serverId, page = 1)
                .getOrThrow().created.single()
            assertEquals("sheet_266", seedPlaylist.id)
            assertEquals(266, seedPlaylist.songCount)

            // Page 1 via getPlaylistDetail (100 tracks, songsIsEnd=false, songsNextPage=2)
            val detail = manager.getPlaylistDetail(installed.serverId, seedPlaylist, page = 1).getOrThrow()
            assertEquals(100, detail.songs.size)
            assertEquals(1, detail.page.page)
            assertFalse(detail.songsIsEnd)
            assertFalse(detail.isEnd)
            assertEquals(2, detail.songsNextPage)
            assertEquals(266, detail.playlist.songCount)
            assertEquals("Marathon Mix (Full)", detail.playlist.name)
            assertEquals(1, detail.songs.first().trackNumber)
            assertEquals(100, detail.songs.last().trackNumber)

            // Verify fallback sourcePayloadJson keys AND newly added sheetItem keys are both preserved.
            val mergedPayload = Json.parseToJsonElement(detail.playlist.sourcePayloadJson!!).jsonObject
            assertEquals("cur_seed_alpha", mergedPayload["opaqueCursor"]?.jsonPrimitive?.content)
            assertEquals("studio", mergedPayload["nestedMeta"]?.jsonObject?.get("region")?.jsonPrimitive?.content)
            assertEquals("tok_from_page1", mergedPayload["page1Token"]?.jsonPrimitive?.content)

            // Paginate remaining pages via getPlaylistSongs using detail.playlist (100 -> 200 -> 266)
            val allSongs = ArrayList<Song>(detail.songs)
            var nextPage = detail.songsNextPage
            val pageSizes = mutableListOf(detail.songs.size)
            while (nextPage != null) {
                val pageResult = manager.getPlaylistSongs(
                    serverId = installed.serverId,
                    playlist = detail.playlist,
                    page = nextPage,
                ).getOrThrow()
                assertEquals(nextPage, pageResult.page)
                // Page > 1 must NOT assign fallback trackNumber=1..100 when omitted; explicit trackNumber is preserved.
                if (nextPage == 2) {
                    assertNull(pageResult.items.first().trackNumber)
                    assertEquals(150, pageResult.items[49].trackNumber)
                }
                allSongs.addAll(pageResult.items)
                pageSizes.add(pageResult.items.size)
                nextPage = if (pageResult.isEnd) null else pageResult.page + 1
            }

            assertEquals(listOf(100, 100, 66), pageSizes)
            assertEquals(266, allSongs.size)
            assertEquals(266, allSongs.map { it.id }.distinct().size)
            assertEquals("pl_trk_1", allSongs.first().id)
            assertEquals("pl_trk_266", allSongs.last().id)

            // Coercing invalid page <= 0 safely maps to page 1 without throwing.
            val coerced = manager.getPlaylistSongs(installed.serverId, detail.playlist, page = 0).getOrThrow()
            assertEquals(1, coerced.page)
            assertEquals(100, coerced.items.size)
            assertFalse(coerced.isEnd)
        }

    @Test
    fun `topList supports multi-page 200-track charts, single-shot over-100 charts, and sheet fallback`() =
        runBlocking {
            val multiPageTopListScript = """
                module.exports = {
                  platform: "Paged Charts Source",
                  version: "1.0.0",
                  async getTopLists() {
                    return [
                      {
                        title: "Featured Charts",
                        data: [
                          { id: "chart_200", title: "Hot 200", worksNum: 200, chartSecret: "sec_200" },
                          { id: "chart_oneshot_150", title: "OneShot 150", worksNum: 150, chartSecret: "sec_150" }
                        ]
                      }
                    ];
                  },
                  async getTopListDetail(topListItem, page) {
                    if (!topListItem.chartSecret) {
                      throw new Error("chartSecret missing on page " + page);
                    }
                    if (topListItem.id === "chart_oneshot_150") {
                      const tracks = [];
                      for (let i = 1; i <= 150; i++) {
                        tracks.push({ id: "os_" + i, title: "OneShot #" + i, artist: "Chart Artist", duration: 180 });
                      }
                      // Omit isEnd intentionally (legacy single-shot plugin convention).
                      return {
                        topListItem: { id: topListItem.id, title: topListItem.title, worksNum: 150 },
                        musicList: tracks
                      };
                    }
                    const total = 200;
                    const pageSize = 100;
                    const start = (page - 1) * pageSize;
                    const end = Math.min(total, start + pageSize);
                    const tracks = [];
                    for (let i = start; i < end; i++) {
                      tracks.push({ id: "hot_" + (i + 1), title: "Hot #" + (i + 1), artist: "Chart Artist", duration: 200 });
                    }
                    return {
                      isEnd: end >= total,
                      topListItem: { id: topListItem.id, title: topListItem.title, worksNum: total },
                      musicList: tracks
                    };
                  }
                };
            """.trimIndent()

            val installed = manager.confirmInstallPlugin(
                manager.previewPluginFromSource(multiPageTopListScript).getOrThrow(),
            ).getOrThrow().plugin
            val charts = manager.getSource(installed.serverId)!!.getTopLists().getOrThrow().single().items
            assertEquals(2, charts.size)
            assertTrue(charts[0].isSmart)

            // 1. Multi-page 200-track topList
            val hotDetail = manager.getPlaylistDetail(installed.serverId, charts[0], page = 1).getOrThrow()
            assertEquals(100, hotDetail.songs.size)
            assertFalse(hotDetail.songsIsEnd)
            assertEquals(2, hotDetail.songsNextPage)
            assertTrue(hotDetail.playlist.isSmart)
            assertEquals(200, hotDetail.playlist.songCount)

            val hotPage2 = manager.getPlaylistSongs(installed.serverId, hotDetail.playlist, page = 2).getOrThrow()
            assertEquals(100, hotPage2.items.size)
            assertEquals(2, hotPage2.page)
            assertTrue(hotPage2.isEnd)
            assertNull(hotPage2.items.first().trackNumber)
            val combinedHot = hotDetail.songs + hotPage2.items
            assertEquals(200, combinedHot.map { it.id }.distinct().size)
            assertEquals("hot_1", combinedHot.first().id)
            assertEquals("hot_200", combinedHot.last().id)

            // 2. Single-shot 150-track topList omitting isEnd -> preserves all 150 tracks & marks songsIsEnd=true
            val oneShotDetail = manager.getPlaylistDetail(installed.serverId, charts[1], page = 1).getOrThrow()
            assertEquals(150, oneShotDetail.songs.size)
            assertTrue(oneShotDetail.songsIsEnd)
            assertNull(oneShotDetail.songsNextPage)
            assertEquals(150, oneShotDetail.playlist.songCount)

            // 3. TopList without getTopListDetail falls back cleanly to getMusicSheetInfo on both page 1 and page 2
            val fallbackScript = """
                module.exports = {
                  platform: "Fallback Chart Source",
                  version: "1.0.0",
                  async getTopLists() {
                    return [{ title: "Charts", data: [{ id: "fb_chart", title: "Fallback 140", worksNum: 140 }] }];
                  },
                  async getMusicSheetInfo(sheet, page) {
                    const total = 140;
                    const start = (page - 1) * 100;
                    const end = Math.min(total, start + 100);
                    const musicList = [];
                    for (let i = start; i < end; i++) {
                      musicList.push({ id: "fb_" + (i + 1), title: "FB #" + (i + 1), artist: "Artist", duration: 190 });
                    }
                    return { isEnd: end >= total, musicList };
                  }
                };
            """.trimIndent()
            val fallbackInstalled = manager.confirmInstallPlugin(
                manager.previewPluginFromSource(fallbackScript).getOrThrow(),
            ).getOrThrow().plugin
            val fbChart = manager.getSource(fallbackInstalled.serverId)!!.getTopLists().getOrThrow().single().items.single()
            val fbPage1 = manager.getPlaylistDetail(fallbackInstalled.serverId, fbChart, page = 1).getOrThrow()
            assertEquals(100, fbPage1.songs.size)
            assertFalse(fbPage1.songsIsEnd)
            assertEquals(2, fbPage1.songsNextPage)

            val fbPage2 = manager.getPlaylistSongs(fallbackInstalled.serverId, fbPage1.playlist, page = 2).getOrThrow()
            assertEquals(40, fbPage2.items.size)
            assertTrue(fbPage2.isEnd)
            assertEquals("fb_140", fbPage2.items.last().id)
        }

    @Test
    fun `multi-page album propagates songsIsEnd, preserves sourcePayloadJson, and avoids trackNumber reset`() =
        runBlocking {
            val script = """
                module.exports = {
                  platform: "Paged Album Source",
                  version: "1.0.0",
                  supportedSearchType: ["album"],
                  async search(query, page, type) {
                    return {
                      isEnd: true,
                      data: [
                        {
                          id: "alb_135",
                          title: "Complete Box Set",
                          artist: "Orchestra",
                          worksNum: 135,
                          albumToken: "alb_tok_99"
                        }
                      ]
                    };
                  },
                  async getAlbumInfo(albumItem, page) {
                    if (albumItem.albumToken !== "alb_tok_99") {
                      throw new Error("albumToken lost on page " + page);
                    }
                    const total = 135;
                    const start = (page - 1) * 100;
                    const end = Math.min(total, start + 100);
                    const musicList = [];
                    for (let i = start; i < end; i++) {
                      const entry = {
                        id: "alb_s_" + (i + 1),
                        title: "Movement #" + (i + 1),
                        artist: albumItem.artist,
                        duration: 210
                      };
                      // Explicitly attach trackNumber on track #105 only to test explicit vs omitted handling.
                      if (i + 1 === 105) {
                        entry.trackNumber = 105;
                      }
                      musicList.push(entry);
                    }
                    return {
                      isEnd: end >= total,
                      albumItem: {
                        id: albumItem.id,
                        title: "Complete Box Set (Remastered)",
                        worksNum: total
                      },
                      musicList
                    };
                  }
                };
            """.trimIndent()

            val installed = manager.confirmInstallPlugin(
                manager.previewPluginFromSource(script).getOrThrow(),
            ).getOrThrow().plugin

            val seedAlbum = manager.search(installed.serverId, "box", PluginSearchType.ALBUM, 1)
                .getOrThrow().albums.single()
            val detail = manager.getAlbumDetail(installed.serverId, seedAlbum, page = 1).getOrThrow()
            assertEquals(100, detail.songs.size)
            assertFalse(detail.songsIsEnd)
            assertFalse(detail.isEnd)
            assertEquals(2, detail.songsNextPage)
            assertEquals(135, detail.album.songCount)
            assertEquals("Complete Box Set (Remastered)", detail.album.title)
            assertEquals(1, detail.songs.first().trackNumber)
            assertEquals(100, detail.songs.last().trackNumber)

            // Fallback sourcePayloadJson key survived albumItem merge.
            val payloadObj = Json.parseToJsonElement(detail.album.sourcePayloadJson!!).jsonObject
            assertEquals("alb_tok_99", payloadObj["albumToken"]?.jsonPrimitive?.content)

            val page2 = manager.getAlbumSongs(installed.serverId, detail.album, page = 2).getOrThrow()
            assertEquals(35, page2.items.size)
            assertEquals(2, page2.page)
            assertTrue(page2.isEnd)
            // Omitted trackNumber on page > 1 stays null instead of resetting to 1..35; explicit 105 is kept.
            assertNull(page2.items[0].trackNumber)
            assertEquals(105, page2.items[4].trackNumber)
            assertNull(page2.items.last().trackNumber)
            assertEquals(135, (detail.songs + page2.items).map { it.id }.distinct().size)
        }

    @Test
    fun `empty-page isEnd guard prevents infinite loops across all paginated library and catalog endpoints`() =
        runBlocking {
            val script = """
                module.exports = {
                  platform: "Buggy Empty Page Source",
                  version: "1.0.0",
                  supportedSearchType: ["music", "album", "artist", "sheet"],
                  async search(query, page, type) {
                    if (query === "empty") return { isEnd: false, data: [] };
                    return { isEnd: page >= 2, data: [{ id: "q_" + page, title: "Q " + page, name: "Q " + page, artist: "A", duration: 100 }] };
                  },
                  async getMusicSheetInfo(sheet, page) {
                    if (sheet.id === "empty_sheet") return { isEnd: false, musicList: [] };
                    return { isEnd: false, musicList: [] };
                  },
                  async getTopLists() {
                    return [{ title: "Charts", data: [{ id: "empty_chart", title: "Empty Chart" }] }];
                  },
                  async getTopListDetail(item, page) {
                    return { isEnd: false, musicList: [] };
                  },
                  async getAlbumInfo(album, page) {
                    return { isEnd: false, musicList: [] };
                  },
                  async getRecommendSheetsByTag(tag, page) {
                    return { isEnd: false, data: [] };
                  },
                  async getUserPlaylists(page) {
                    if (page === 1) {
                      return { isEnd: false, created: [{ id: "up_1", title: "Created 1" }] };
                    }
                    if (page === 2) {
                      // Grouped empty page claiming isEnd=false
                      return { isEnd: false, created: [], subscribed: [] };
                    }
                    // Flat empty page claiming isEnd=false
                    return { isEnd: false, data: [] };
                  },
                  async getUserLikedSongs(page) {
                    if (page === 1) {
                      return {
                        isEnd: false,
                        data: [
                          { id: "lk_1", title: "Liked 1", artist: "A", duration: 180 },
                          { id: "lk_2", title: "Liked 2", artist: "A", duration: 180 }
                        ]
                      };
                    }
                    if (page === 2) {
                      return {
                        isEnd: false,
                        data: [{ id: "lk_3", title: "Liked 3", artist: "A", duration: 180 }]
                      };
                    }
                    return { isEnd: false, data: [] };
                  },
                  async getUserSavedAlbums(page) {
                    if (page === 1) {
                      return { isEnd: false, data: [{ id: "sa_1", title: "Saved 1", artist: "A" }] };
                    }
                    return { isEnd: false, data: [] };
                  },
                  async getUserFollowedArtists(page) {
                    if (page === 1) {
                      return { isEnd: false, data: [{ id: "fa_1", name: "Followed 1" }] };
                    }
                    return { isEnd: false, data: [] };
                  }
                };
            """.trimIndent()

            val installed = manager.confirmInstallPlugin(
                manager.previewPluginFromSource(script).getOrThrow(),
            ).getOrThrow().plugin
            val sid = installed.serverId
            val source = manager.getSource(sid)!!

            // 1. Empty playlist / topList / album force songsIsEnd=true & songsNextPage=null
            val emptySheet = Playlist(id = "empty_sheet", serverId = sid, name = "Empty Sheet")
            val plDetail = manager.getPlaylistDetail(sid, emptySheet, page = 1).getOrThrow()
            assertTrue(plDetail.songsIsEnd)
            assertNull(plDetail.songsNextPage)
            assertTrue(manager.getPlaylistSongs(sid, emptySheet, page = 2).getOrThrow().isEnd)

            val emptyChart = Playlist(id = "empty_chart", serverId = sid, name = "Empty Chart", isSmart = true)
            val chartDetail = manager.getPlaylistDetail(sid, emptyChart, page = 1).getOrThrow()
            assertTrue(chartDetail.songsIsEnd)
            assertNull(chartDetail.songsNextPage)

            val emptyAlbum = Album(id = "empty_album", serverId = sid, title = "Empty Album", displayArtist = "A")
            val albDetail = manager.getAlbumDetail(sid, emptyAlbum, page = 1).getOrThrow()
            assertTrue(albDetail.songsIsEnd)
            assertNull(albDetail.songsNextPage)
            assertTrue(manager.getAlbumSongs(sid, emptyAlbum, page = 2).getOrThrow().isEnd)

            // 2. Empty recommend sheets & empty search force isEnd=true
            assertTrue(source.getRecommendSheetsByTag(null, page = 1).getOrThrow().isEnd)
            for (searchType in PluginSearchType.entries) {
                assertTrue(
                    "Empty search page for $searchType must force isEnd=true",
                    manager.search(sid, "empty", searchType, page = 1).getOrThrow().isEnd,
                )
            }

            // 3. getUserPlaylists: non-empty page 1 stays isEnd=false, grouped & flat empty pages force isEnd=true
            val up1 = manager.getUserPlaylists(sid, page = 1).getOrThrow()
            assertFalse(up1.isEnd)
            assertEquals(1, up1.created.size)
            assertTrue(manager.getUserPlaylists(sid, page = 2).getOrThrow().isEnd)
            assertTrue(manager.getUserPlaylists(sid, page = 3).getOrThrow().isEnd)

            // 4. getUserLikedSongs: page 1 (trackNumber 1,2), page 2 (trackNumber null, isEnd=false), empty page 3 -> isEnd=true
            val lk1 = manager.getUserLikedSongs(sid, page = 1).getOrThrow()
            assertFalse(lk1.isEnd)
            assertEquals(listOf(1, 2), lk1.items.map { it.trackNumber })
            val lk2 = manager.getUserLikedSongs(sid, page = 2).getOrThrow()
            assertFalse(lk2.isEnd)
            assertNull(lk2.items.single().trackNumber)
            val lk3 = manager.getUserLikedSongs(sid, page = 3).getOrThrow()
            assertTrue(lk3.items.isEmpty())
            assertTrue(lk3.isEnd)

            // 5. getUserSavedAlbums & getUserFollowedArtists empty pages force isEnd=true
            assertFalse(manager.getUserSavedAlbums(sid, page = 1).getOrThrow().isEnd)
            assertTrue(manager.getUserSavedAlbums(sid, page = 2).getOrThrow().isEnd)
            assertFalse(manager.getUserFollowedArtists(sid, page = 1).getOrThrow().isEnd)
            assertTrue(manager.getUserFollowedArtists(sid, page = 2).getOrThrow().isEnd)

            // 6. Default host version constant stays aligned with current host version
            assertNotNull(MusicFreePluginAdapter.DEFAULT_HOST_VERSION)
            assertEquals(
                com.amplayer.navidrome.core.pluginruntime.GeneratedPluginHostBuildInfo.HOST_VERSION_NAME,
                MusicFreePluginAdapter.DEFAULT_HOST_VERSION,
            )
        }

    private fun createDispatcher(): Dispatcher = object : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse {
            val url = request.requestUrl ?: return MockResponse().setResponseCode(404)
            if (url.encodedPath == "/playlist/sheet_266") {
                val page = url.queryParameter("page")?.toIntOrNull()?.coerceAtLeast(1) ?: 1
                val cursor = url.queryParameter("cursor")
                if (cursor != "cur_seed_alpha") {
                    return MockResponse().setResponseCode(400).setBody("""{"error":"missing cursor"}""")
                }
                val total = 266
                val pageSize = 100
                val start = (page - 1) * pageSize
                val end = minOf(total, start + pageSize)
                val tracksJson = (start until end).joinToString(",") { idx ->
                    val num = idx + 1
                    val explicitTrack = if (num == 150) ""","trackNumber":150""" else ""
                    """{"id":"pl_trk_$num","title":"Playlist Track #$num","artist":"Studio Artist","duration":205$explicitTrack}"""
                }
                val isEnd = end >= total
                return MockResponse()
                    .setResponseCode(200)
                    .addHeader("Content-Type", "application/json")
                    .setBody("""{"total":$total,"isEnd":$isEnd,"tracks":[$tracksJson]}""")
            }
            return MockResponse().setResponseCode(404)
        }
    }
}
