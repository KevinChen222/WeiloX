package com.amplayer.navidrome.core.pluginruntime.adapter

import com.amplayer.navidrome.core.pluginruntime.auth.PluginAuthCoordinator
import com.amplayer.navidrome.core.pluginruntime.http.OkHttpPluginHttpProxy
import com.amplayer.navidrome.core.pluginruntime.manager.DefaultPluginManager
import com.amplayer.navidrome.core.pluginruntime.sandbox.InProcessQuickJsEngine
import com.amplayer.navidrome.core.pluginruntime.security.AesGcmJvmPluginSecretCipher
import com.amplayer.navidrome.core.pluginruntime.security.PluginCookieJarRegistry
import com.amplayer.navidrome.core.pluginruntime.security.PluginEncryptedFileStore
import com.amplayer.navidrome.core.pluginruntime.security.PluginUserVariablesStore
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.source.PluginKind
import com.amplayer.navidrome.core.source.PluginQrStatus
import com.amplayer.navidrome.core.source.PluginSearchType
import com.amplayer.navidrome.core.source.StreamCachePolicy
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * End-to-end clean-room runtime verification using local [MockWebServer] and synthetic test
 * scripts (zero real platform URLs, keys, or endpoints).
 */
class MusicFreeAndLxRuntimeTest {

    private lateinit var server: MockWebServer
    private lateinit var tempDir: File
    private lateinit var httpProxy: OkHttpPluginHttpProxy
    private lateinit var engine: InProcessQuickJsEngine
    private lateinit var manager: DefaultPluginManager

    private val streamResolveCalls = AtomicInteger(0)
    private val lyricResolveCalls = AtomicInteger(0)
    private val qrPollCount = AtomicInteger(0)

    @Before
    fun setUp() {
        server = MockWebServer()
        server.dispatcher = createSyntheticDispatcher()
        server.start()

        tempDir = Files.createTempDirectory("plugin_runtime_e2e").toFile()
        val fileStore = PluginEncryptedFileStore(tempDir, AesGcmJvmPluginSecretCipher())
        val cookieRegistry = PluginCookieJarRegistry(fileStore)
        val varsStore = PluginUserVariablesStore(fileStore)
        httpProxy = OkHttpPluginHttpProxy(cookieRegistry, allowLoopbackForTests = true)
        engine = InProcessQuickJsEngine(httpProxy)
        val mfAdapter = MusicFreePluginAdapter(engine)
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
        server.shutdown()
        tempDir.deleteRecursively()
    }

    @Test
    fun `full musicfree lifecycle covers home search payload roundtrip stream lyrics artwork auth lx and backup`() =
        runBlocking {
            val baseUrl = server.url("").toString().trimEnd('/')

            // 1. Preview & install primary plugin from URL
            val preview = manager.previewPluginFromUrl("$baseUrl/plugins/synthetic-primary.js").getOrThrow()
            assertEquals(PluginKind.PRIMARY, preview.kind)
            assertEquals("Synthetic Audio", preview.name)
            assertTrue(preview.capabilities.supportsHomeFeed)
            assertTrue(preview.capabilities.supportsSearch)
            assertTrue(preview.capabilities.supportsLyrics)
            assertTrue(preview.capabilities.supportsUserAuth)
            assertFalse(preview.capabilities.supportsFullCatalogSync)
            assertTrue(preview.capabilities.supportsStreamCache) // decoupled from URL cacheControl: no-store
            assertEquals(StreamCachePolicy.ALLOW, preview.defaultAudioByteCachePolicy)
            assertTrue(preview.authSpec.hasQrAuth)
            assertTrue(preview.authSpec.hasWebAuth)
            assertTrue(preview.authSpec.hasUserVariables)

            val installed = manager.confirmInstallPlugin(preview).getOrThrow().plugin
            val serverId = installed.serverId
            assertTrue(manager.supports(serverId))
            assertNotNull(manager.capabilitiesFor(serverId))

            // 2. Home feed synthesis (Hero cards + Recommend sheets + TopLists)
            val homeFeed = manager.loadHomeFeed(serverId).getOrThrow()
            assertFalse(homeFeed.isEmpty)
            assertEquals(1, homeFeed.heroItems.size)
            assertTrue(homeFeed.sections.size >= 2)

            // 3. Search across song / album / artist / playlist & verify lossless sourcePayloadJson
            val songSearch = manager.search(serverId, "synth", PluginSearchType.SONG, page = 1).getOrThrow()
            assertEquals(1, songSearch.songs.size)
            val song = songSearch.songs.first()
            assertEquals("track_01", song.id)
            assertEquals(215_000L, song.durationMs)
            assertTrue(song.sourcePayloadJson!!.contains("opaque_shard_99"))

            val albumSearch = manager.search(serverId, "synth", PluginSearchType.ALBUM, page = 1).getOrThrow()
            assertEquals(1, albumSearch.albums.size)
            val albumDetail = manager.getAlbumDetail(serverId, albumSearch.albums.first()).getOrThrow()
            assertEquals(1, albumDetail.songs.size)

            val sheetSearch = manager.search(serverId, "synth", PluginSearchType.PLAYLIST, page = 1).getOrThrow()
            assertEquals(1, sheetSearch.playlists.size)
            val sheetDetail = manager.getPlaylistDetail(serverId, sheetSearch.playlists.first()).getOrThrow()
            assertEquals(1, sheetDetail.songs.size)

            // TopList detail routes to getTopListDetail via isSmart=true
            val topLists = manager.getSource(serverId)!!.getTopLists().getOrThrow()
            val chartDetail = manager.getPlaylistDetail(serverId, topLists.first().items.first()).getOrThrow()
            assertEquals("chart_track_01", chartDetail.songs.first().id)

            // 4. Stream resolution verifies lossless payload roundtrip, NO_STORE policy, TTL cache & forceRefresh
            val stream1 = manager.resolveStream(song, AudioQualityTier.HIGH, forceRefresh = false)
            assertNotNull(stream1)
            assertTrue(stream1!!.uri.contains("shard=opaque_shard_99"))
            assertEquals("SyntheticRef", stream1.headers["Referer"])
            assertEquals(StreamCachePolicy.NO_STORE, stream1.cachePolicy)
            assertEquals(StreamCachePolicy.ALLOW, stream1.audioByteCachePolicy)
            assertTrue(stream1.allowAudioByteCache)
            assertFalse(stream1.allowUrlCache)
            assertEquals(1, streamResolveCalls.get())

            // NO_STORE URL policy (`allowUrlCache == false`) must NOT persist in DefaultPluginManager.streamCache
            val streamSecond = manager.resolveStream(song, AudioQualityTier.HIGH, forceRefresh = false)
            assertNotNull(streamSecond)
            assertNotEquals(stream1.uri, streamSecond!!.uri)
            assertEquals(2, streamResolveCalls.get())

            // forceRefresh (e.g. after HTTP 403/410) also resolves a fresh stream URL
            val streamRefreshed = manager.resolveStream(song, AudioQualityTier.HIGH, forceRefresh = true)
            assertNotNull(streamRefreshed)
            assertEquals(3, streamResolveCalls.get())

            // 5. Artwork & Lyrics resolution
            val artwork = manager.resolveArtwork(serverId, song.coverArtId!!)
            assertEquals("$baseUrl/art/track_01.jpg", artwork!!.url)

            val rawLyrics = manager.fetchRawLyrics(song)
            assertNotNull(rawLyrics)
            assertTrue(rawLyrics!!.rawLrc!!.contains("Synthetic line one"))
            assertTrue(rawLyrics.translation!!.contains("合成歌词第一行"))
            assertTrue(rawLyrics.rawYrc!!.contains("(0,500,0)Syn"))

            // 6. LX Music v2.0+ enhancer attachment, high-quality override, and graceful fallback
            val lxPreview = manager.previewPluginFromSource(buildSyntheticLxEnhancerScript(baseUrl)).getOrThrow()
            assertEquals(PluginKind.LX_ENHANCER, lxPreview.kind)
            assertTrue("syn" in lxPreview.lxEnhancerInfo!!.supportedSourceKeys)
            val lxInstalled = manager.confirmInstallPlugin(lxPreview).getOrThrow().plugin
            manager.attachEnhancer(installed.pluginId, lxInstalled.pluginId).getOrThrow()

            val enhancedStream = manager.resolveStream(song, AudioQualityTier.LOSSLESS, forceRefresh = true)
            assertNotNull(enhancedStream)
            assertTrue("Expected LX FLAC URL, got ${enhancedStream!!.uri}", enhancedStream.uri.contains("/lx/flac/track_01"))
            assertEquals(AudioQualityTier.LOSSLESS, enhancedStream.actualQuality)

            // Track declined by LX enhancer falls back to primary MusicFree plugin cleanly
            val fallbackSong = song.copy(
                id = "track_fallback",
                sourcePayloadJson = """{"id":"track_fallback","title":"Fallback","artist":"Artist","customShard":"opaque_shard_99","lxSource":"syn","lxDecline":true}""",
            )
            val fallbackStream = manager.resolveStream(fallbackSong, AudioQualityTier.HIGH, forceRefresh = true)
            assertNotNull(fallbackStream)
            assertTrue(fallbackStream!!.uri.contains("/stream/track_fallback"))

            // 7. MeiloX 3-State Auth: QR login -> cookies persisted -> getAuthStatus -> WebView -> logout
            val qrSession = manager.startQrLogin(installed.pluginId).getOrThrow()
            assertEquals("qr_key_001", qrSession.key)
            assertEquals(PluginQrStatus.WAITING, manager.pollQrLogin(installed.pluginId, qrSession.key).getOrThrow().status)
            assertEquals(PluginQrStatus.SCANNED, manager.pollQrLogin(installed.pluginId, qrSession.key).getOrThrow().status)
            val authPoll = manager.pollQrLogin(installed.pluginId, qrSession.key).getOrThrow()
            assertEquals(PluginQrStatus.AUTHORIZED, authPoll.status)
            assertEquals("TestListener", authPoll.account?.nickname)
            assertEquals("PRO", authPoll.account?.vipLabel)

            // Verify synced userVariables and persisted auth state
            val varsAfterQr = manager.getUserVariables(installed.pluginId)
            assertEquals("qr_session_xyz", varsAfterQr["AUTH_TOKEN"])

            // WebView cookie ingestion updates token and verifies via getAuthStatus
            val webState = manager.submitWebAuthCookies(
                pluginId = installed.pluginId,
                cookiesByDomain = mapOf(server.hostName to mapOf("AUTH_TOKEN" to "web_session_777")),
                rawCookieHeader = "AUTH_TOKEN=web_session_777; THEME=dark",
            ).getOrThrow()
            assertTrue(webState.loggedIn)
            assertEquals("web_session_777", manager.getUserVariables(installed.pluginId)["AUTH_TOKEN"])

            // 8. Backup v5 manifest excludes all secrets/cookies
            val manifest = manager.exportBackupManifest()
            assertEquals(2, manifest.size)
            val serializedManifest = manifest.toString()
            assertFalse(serializedManifest.contains("web_session_777"))
            assertFalse(serializedManifest.contains("qr_session_xyz"))

            // Logout wipes cookies & userVariables
            val loggedOut = manager.logoutPlugin(installed.pluginId).getOrThrow()
            assertFalse(loggedOut.loggedIn)
            assertTrue(manager.getUserVariables(installed.pluginId).isEmpty())

            // 9. Session isolation cancels slow in-flight task when switching away
            val slowSearchJob = async {
                manager.search(serverId, "__SLOW__", PluginSearchType.SONG, page = 1)
            }
            delay(150L)
            manager.onActiveSourceSwitched(nextServerId = null)
            val slowOutcome = runCatching { slowSearchJob.await() }
            assertTrue(slowOutcome.isFailure || slowOutcome.getOrNull()?.isFailure == true)
        }

    @Test
    fun `parses requestPolicy into capabilities and deduplicates concurrent stream and lyrics calls`() =
        runBlocking {
            val baseUrl = server.url("").toString().trimEnd('/')
            val preview = manager.previewPluginFromSource(buildPolicyAndSingleFlightScript(baseUrl)).getOrThrow()
            assertEquals(2, preview.requestPolicy.maxConcurrentRequests)
            assertEquals(120L, preview.requestPolicy.minRequestIntervalMs)
            assertTrue(preview.requestPolicy.respectRetryAfter)
            assertEquals(false, preview.requestPolicy.allowPreload)
            assertEquals(true, preview.requestPolicy.allowDownload)
            assertFalse(preview.capabilities.supportsPreload)
            assertTrue(preview.capabilities.supportsDownload)

            val installed = manager.confirmInstallPlugin(preview).getOrThrow().plugin
            val caps = manager.capabilitiesFor(installed.serverId)!!
            assertFalse(caps.supportsPreload)
            assertTrue(caps.supportsDownload)

            val song = manager.search(installed.serverId, "sf", PluginSearchType.SONG, page = 1)
                .getOrThrow().songs.first()

            // Concurrent identical stream resolutions coalesce into a single JS/HTTP call.
            streamResolveCalls.set(0)
            val streams = (1..3).map {
                async { manager.resolveStream(song, AudioQualityTier.HIGH, forceRefresh = false) }
            }.awaitAll()
            assertTrue(streams.all { it != null && it.uri == streams.first()!!.uri })
            assertEquals(1, streamResolveCalls.get())

            // Concurrent identical lyrics fetches coalesce into a single JS/HTTP call.
            lyricResolveCalls.set(0)
            val lyrics = (1..3).map {
                async { manager.fetchRawLyrics(song) }
            }.awaitAll()
            assertTrue(lyrics.all { it != null && it.rawLrc == lyrics.first()!!.rawLrc })
            assertEquals(1, lyricResolveCalls.get())
        }

    private fun createSyntheticDispatcher(): Dispatcher = object : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse {
            val baseUrl = server.url("").toString().trimEnd('/')
            val path = request.path.orEmpty()
            return when {
                path == "/plugins/synthetic-primary.js" -> MockResponse()
                    .setResponseCode(200)
                    .setBody(buildSyntheticMusicFreeScript(baseUrl))

                path.startsWith("/api/search") -> {
                    if (path.contains("__SLOW__")) {
                        MockResponse()
                            .setBodyDelay(5, TimeUnit.SECONDS)
                            .setBody("""{"items":[]}""")
                    } else {
                        MockResponse().setBody(
                            """
                            {
                              "tracks": [
                                {
                                  "id": "track_01",
                                  "title": "Synthetic Horizon",
                                  "artist": "Test Artist",
                                  "album": "Test Album",
                                  "artwork": "$baseUrl/art/track_01.jpg",
                                  "duration": 215,
                                  "customShard": "opaque_shard_99",
                                  "lxSource": "syn"
                                }
                              ],
                              "albums": [
                                { "id": "alb_01", "title": "Test Album", "artist": "Test Artist", "artwork": "$baseUrl/art/alb_01.jpg", "worksNum": 1 }
                              ],
                              "sheets": [
                                { "id": "sheet_01", "title": "Daily Chill Mix", "artist": "Curator", "coverImg": "$baseUrl/art/sheet_01.jpg", "worksNum": 1 }
                              ]
                            }
                            """.trimIndent(),
                        )
                    }
                }

                path.startsWith("/api/stream") -> {
                    val count = streamResolveCalls.incrementAndGet()
                    val shard = request.requestUrl?.queryParameter("shard").orEmpty()
                    val id = request.requestUrl?.queryParameter("id").orEmpty()
                    val delayMs = request.requestUrl?.queryParameter("delayMs")?.toLongOrNull() ?: 0L
                    MockResponse()
                        .apply { if (delayMs > 0L) setBodyDelay(delayMs, TimeUnit.MILLISECONDS) }
                        .setBody(
                            """{"url":"$baseUrl/stream/$id?shard=$shard&n=$count","mimeType":"audio/mpeg","expiresInSec":300}""",
                        )
                }

                path.startsWith("/api/lyric") -> {
                    val count = lyricResolveCalls.incrementAndGet()
                    MockResponse()
                        .setBodyDelay(200, TimeUnit.MILLISECONDS)
                        .setBody("""{"rawLrc":"[00:00.00]Single flight line #$count"}""")
                }

                path.startsWith("/api/lx-url") -> {
                    val id = request.requestUrl?.queryParameter("id").orEmpty()
                    val quality = request.requestUrl?.queryParameter("q").orEmpty()
                    MockResponse().setBody("""{"url":"$baseUrl/lx/$quality/$id.flac"}""")
                }

                path == "/api/qr/create" -> MockResponse()
                    .setBody("""{"key":"qr_key_001","qrUrl":"$baseUrl/login/qr/qr_key_001","expiresInSec":180}""")

                path.startsWith("/api/qr/poll") -> {
                    when (qrPollCount.incrementAndGet()) {
                        1 -> MockResponse().setBody("""{"code":801,"message":"Waiting"}""")
                        2 -> MockResponse().setBody("""{"code":802,"message":"Scanned"}""")
                        else -> MockResponse()
                            .addHeader("Set-Cookie", "AUTH_TOKEN=qr_session_xyz; Path=/")
                            .setBody("""{"code":803,"message":"Authorized","account":{"id":"u_1","nickname":"TestListener","vipLabel":"PRO"}}""")
                    }
                }

                path == "/api/auth/status" -> {
                    val cookie = request.getHeader("Cookie").orEmpty()
                    val loggedIn = cookie.contains("AUTH_TOKEN=")
                    MockResponse().setBody(
                        if (loggedIn) {
                            """{"loggedIn":true,"account":{"id":"u_1","nickname":"TestListener","vipLabel":"PRO"}}"""
                        } else {
                            """{"loggedIn":false,"account":null}"""
                        },
                    )
                }

                else -> MockResponse().setResponseCode(404)
            }
        }
    }

    private fun buildSyntheticMusicFreeScript(baseUrl: String): String = """
        const axios = require('axios');
        const CryptoJS = require('crypto-js');
        const BASE = ${kotlinx.serialization.json.Json.encodeToString(kotlinx.serialization.serializer<String>(), baseUrl)};

        module.exports = {
          platform: "Synthetic Audio",
          author: "TestSuite",
          version: "1.0.0",
          cacheControl: "no-store",
          supportedSearchType: ["music", "album", "artist", "sheet"],
          userVariables: [
            { key: "AUTH_TOKEN", name: "Session Token", secret: true },
            { key: "cookie", name: "Raw Cookie", secret: true }
          ],
          webAuth: {
            loginUrl: BASE + "/login",
            cookieDomains: ["${server.hostName}"],
            requiredCookies: ["AUTH_TOKEN"],
            captureCookies: ["AUTH_TOKEN"],
            targetCookieVariable: "cookie"
          },
          qrAuth: {
            pollIntervalMs: 1000,
            async createQr() {
              const res = await axios.get(BASE + "/api/qr/create");
              return res.data;
            },
            async pollQr(key) {
              const res = await axios.get(BASE + "/api/qr/poll", { params: { key } });
              const d = res.data;
              if (d.code === 801) return { status: "WAITING", message: d.message };
              if (d.code === 802) return { status: "SCANNED", message: d.message };
              if (d.code === 803) {
                const sc = res.headers['set-cookie'] || [];
                const m = String(sc[0] || '').match(/AUTH_TOKEN=([^;]+)/);
                const tok = m ? m[1] : '';
                return {
                  status: "AUTHORIZED",
                  message: d.message,
                  cookies: { AUTH_TOKEN: tok },
                  cookieDomains: ["${server.hostName}"],
                  userVariables: { AUTH_TOKEN: tok },
                  account: d.account
                };
              }
              return { status: "ERROR", message: "unknown" };
            }
          },
          async getAuthStatus() {
            const vars = env.getUserVariables();
            const headers = vars.AUTH_TOKEN ? { Cookie: "AUTH_TOKEN=" + vars.AUTH_TOKEN } : {};
            const res = await axios.get(BASE + "/api/auth/status", { headers });
            return res.data;
          },
          async logout() {
            return;
          },
          async search(query, page, type) {
            const res = await axios.get(BASE + "/api/search", { params: { q: query, page, type } });
            if (type === "album") return { isEnd: true, data: res.data.albums || [] };
            if (type === "sheet") return { isEnd: true, data: res.data.sheets || [] };
            return { isEnd: true, data: res.data.tracks || [] };
          },
          async getRecommendSheetsByTag(tag, page) {
            return {
              isEnd: true,
              data: [{ id: "sheet_01", title: "Daily Chill Mix", artist: "Curator", coverImg: BASE + "/art/sheet_01.jpg", worksNum: 1 }]
            };
          },
          async getTopLists() {
            return [{
              title: "Featured Charts",
              data: [{ id: "chart_01", title: "Rising Chart", coverImg: BASE + "/art/chart_01.jpg", description: "Updated daily" }]
            }];
          },
          async getTopListDetail(item) {
            return {
              isEnd: true,
              musicList: [{ id: "chart_track_01", title: "Chart Hit", artist: "Chart Artist", duration: 180, customShard: "chart_shard" }]
            };
          },
          async getAlbumInfo(albumItem, page) {
            return {
              isEnd: true,
              musicList: [{ id: "track_01", title: "Synthetic Horizon", artist: albumItem.artist, album: albumItem.title, duration: 215, customShard: "opaque_shard_99" }]
            };
          },
          async getMusicSheetInfo(sheetItem, page) {
            return {
              isEnd: true,
              musicList: [{ id: "track_01", title: "Synthetic Horizon", artist: "Test Artist", duration: 215, customShard: "opaque_shard_99" }]
            };
          },
          async getMediaSource(musicItem, quality) {
            const sig = CryptoJS.MD5(musicItem.id + ":" + (musicItem.customShard || "")).toString();
            const res = await axios.get(BASE + "/api/stream", {
              params: { id: musicItem.id, q: quality, shard: musicItem.customShard || "", sig }
            });
            return {
              url: res.data.url,
              headers: { Referer: "SyntheticRef" },
              quality,
              mimeType: res.data.mimeType,
              expiresInSec: res.data.expiresInSec
            };
          },
          async getLyric(musicItem) {
            return {
              rawLrc: "[00:00.00]Synthetic line one\n[00:05.00]Synthetic line two",
              translation: "[00:00.00]合成歌词第一行\n[00:05.00]合成歌词第二行",
              rawYrc: "[0,2000](0,500,0)Syn(500,1500,0)thetic"
            };
          }
        };
    """.trimIndent()

    private fun buildSyntheticLxEnhancerScript(baseUrl: String): String = """
        /*!
         * @name Synthetic HQ Enhancer
         * @description Test LX v2.0+ enhancer
         * @version 2.0.1
         * @author TestSuite
         */
        const { EVENT_NAMES, on, send, request, utils } = globalThis.lx;
        const BASE = ${kotlinx.serialization.json.Json.encodeToString(kotlinx.serialization.serializer<String>(), baseUrl)};

        on(EVENT_NAMES.request, ({ source, action, info }) => {
          if (action !== 'musicUrl') return Promise.reject(new Error('unsupported'));
          if (info.musicInfo && info.musicInfo.meta && info.musicInfo.meta.rawPayload && info.musicInfo.meta.rawPayload.lxDecline) {
            return Promise.reject(new Error('declined'));
          }
          const checksum = utils.crypto.md5(info.musicInfo.songmid + ':' + info.type);
          return new Promise((resolve, reject) => {
            request(BASE + '/api/lx-url?id=' + encodeURIComponent(info.musicInfo.songmid) + '&q=' + encodeURIComponent(info.type) + '&c=' + checksum, { method: 'GET' }, (err, resp, body) => {
              if (err) return reject(err);
              if (body && body.url) return resolve(body.url);
              reject(new Error('no url'));
            });
          });
        });

        send(EVENT_NAMES.inited, {
          status: true,
          sources: {
            syn: { name: 'Synthetic', type: 'music', actions: ['musicUrl'], qualitys: ['128k', '320k', 'flac'] }
          }
        });
    """.trimIndent()

    private fun buildPolicyAndSingleFlightScript(baseUrl: String): String = """
        const axios = require('axios');
        const BASE = ${kotlinx.serialization.json.Json.encodeToString(kotlinx.serialization.serializer<String>(), baseUrl)};

        module.exports = {
          platform: "Synthetic Policy Source",
          version: "1.0.0",
          cacheControl: "no-store",
          supportedSearchType: ["music"],
          requestPolicy: {
            maxConcurrentRequests: 2,
            minRequestIntervalMs: 120,
            respectRetryAfter: true,
            allowPreload: false,
            allowDownload: true
          },
          async search(query, page, type) {
            return {
              isEnd: true,
              data: [{ id: "sf_track", title: "Single Flight Track", artist: "Synth", duration: 200 }]
            };
          },
          async getMediaSource(musicItem, quality) {
            const res = await axios.get(BASE + "/api/stream", {
              params: { id: musicItem.id, q: quality, delayMs: 200 }
            });
            return { url: res.data.url, quality, expiresInSec: 300 };
          },
          async getLyric(musicItem) {
            const res = await axios.get(BASE + "/api/lyric", { params: { id: musicItem.id } });
            return { rawLrc: res.data.rawLrc };
          }
        };
    """.trimIndent()
}
