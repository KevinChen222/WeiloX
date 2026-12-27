package com.amplayer.navidrome.core.pluginruntime.adapter

import com.amplayer.navidrome.core.model.AlbumListType
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.pluginruntime.auth.PluginAuthCoordinator
import com.amplayer.navidrome.core.pluginruntime.http.OkHttpPluginHttpProxy
import com.amplayer.navidrome.core.pluginruntime.http.PluginHttpRequest
import com.amplayer.navidrome.core.pluginruntime.http.PluginHttpResponse
import com.amplayer.navidrome.core.pluginruntime.manager.DefaultPluginManager
import com.amplayer.navidrome.core.pluginruntime.manager.PluginCoverArtCache
import com.amplayer.navidrome.core.pluginruntime.sandbox.InProcessQuickJsEngine
import com.amplayer.navidrome.core.pluginruntime.sandbox.PluginEvalMode
import com.amplayer.navidrome.core.pluginruntime.sandbox.PluginJsEvalRequest
import com.amplayer.navidrome.core.pluginruntime.sandbox.PluginWatchdogLimits
import com.amplayer.navidrome.core.pluginruntime.sandbox.QuickJsScriptExecutor
import com.amplayer.navidrome.core.pluginruntime.sandbox.SandboxEndpointInfo
import com.amplayer.navidrome.core.pluginruntime.sandbox.SandboxHttpBridge
import com.amplayer.navidrome.core.pluginruntime.sandbox.SandboxNetworkInfo
import com.amplayer.navidrome.core.pluginruntime.security.AesGcmJvmPluginSecretCipher
import com.amplayer.navidrome.core.pluginruntime.security.PluginCookieJarRegistry
import com.amplayer.navidrome.core.pluginruntime.security.PluginEncryptedFileStore
import com.amplayer.navidrome.core.pluginruntime.security.PluginUserVariablesStore
import com.amplayer.navidrome.core.pluginruntime.verifier.PluginScriptVerifier
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.source.CatalogSyncPageRequest
import com.amplayer.navidrome.core.source.CatalogSyncScope
import com.amplayer.navidrome.core.source.PluginPlaybackContinuationContext
import com.amplayer.navidrome.core.source.PluginPlaylistCreateRequest
import com.amplayer.navidrome.core.source.PluginPlaylistMetadataPatch
import com.amplayer.navidrome.core.source.PluginPlaylistReplaceRequest
import com.amplayer.navidrome.core.source.PluginRandomSongsRequest
import com.amplayer.navidrome.core.source.PluginScrobbleItem
import com.amplayer.navidrome.core.source.PluginScrobbleRequest
import com.amplayer.navidrome.core.source.PluginShareCreateOptions
import com.amplayer.navidrome.core.source.PluginShareTargetType
import com.amplayer.navidrome.core.source.ResolvedArtworkMedia
import com.amplayer.navidrome.core.source.StreamCachePolicy
import com.amplayer.navidrome.core.source.StreamNetworkType
import com.amplayer.navidrome.core.source.StreamPurpose
import com.amplayer.navidrome.core.source.StreamResolutionHints
import com.amplayer.navidrome.core.source.StreamTranscodeHint
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class PluginParityHooksAndSandboxEnvTest {

    private lateinit var tempDir: File
    private lateinit var engine: InProcessQuickJsEngine
    private lateinit var mfAdapter: MusicFreePluginAdapter
    private lateinit var manager: DefaultPluginManager
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("plugin_parity_hooks_test").toFile()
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
    fun `all 11 parity hooks and extended stream, playlist, share, and rich lyric contracts round-trip in QuickJS`() = runBlocking {
        val script = """
            module.exports = {
              platform: "ParityServerDemo",
              version: "2.0.0",
              async getCoverArt(coverArtId, size) {
                return {
                  url: "https://lan.example.com/rest/getCoverArt?id=" + coverArtId + "&size=" + (size || 0),
                  endpointId: "ep_lan",
                  headers: { "X-Art": "1" },
                  fallbackCandidates: [
                    { url: "https://wan.example.com/rest/getCoverArt?id=" + coverArtId, endpointId: "ep_wan" }
                  ]
                };
              },
              async getMediaSource(musicItem, quality, options) {
                return {
                  url: "https://lan.example.com/rest/stream?id=" + musicItem.id
                    + "&purpose=" + options.purpose
                    + "&net=" + options.networkType
                    + "&fmt=" + (options.transcodeProfile ? options.transcodeProfile.format : "none")
                    + "&br=" + (options.transcodeProfile ? options.transcodeProfile.maxBitRateKbps : 0)
                    + "&off=" + (options.timeOffsetSec || 0)
                    + "&est=" + (options.estimateContentLength ? 1 : 0),
                  endpointId: "ep_lan",
                  supportsTranscodeOffsetSeek: true,
                  fallbackCandidates: [
                    { url: "https://wan.example.com/rest/stream?id=" + musicItem.id, endpointId: "ep_wan", headers: { "X-Hop": "2" } }
                  ]
                };
              },
              async getLyric(musicItem) {
                return {
                  lang: "ja",
                  offsetMs: 250,
                  romanization: "[00:01.00]Konnichiwa",
                  structuredTracks: [
                    {
                      lang: "ja",
                      synced: true,
                      kind: "main",
                      offsetMs: 100,
                      displayTitle: musicItem.title,
                      lines: [
                        {
                          startMs: 1000,
                          endMs: 3000,
                          text: "こんにちは",
                          voiceAgent: "v2",
                          romanization: "Konnichiwa",
                          backgroundLines: [{ startMs: 1500, endMs: 2600, text: "(echo)" }]
                        }
                      ]
                    }
                  ]
                };
              },
              async scrobble(payload) {
                if (!payload || !Array.isArray(payload.items) || payload.items.length !== 1) {
                  return { ok: false, message: "bad items" };
                }
                if (payload.submission !== true || payload.items[0].playedAtEpochMs !== 1710000000000) {
                  return { ok: false, message: "bad scrobble meta" };
                }
                return { ok: true };
              },
              async getSimilarSongs(song, count) {
                return [
                  { id: "sim-1", title: "Similar to " + song.id, artist: "Band", coverArtId: "al-sim-1", duration: 210 }
                ].slice(0, count);
              },
              async getRandomSongs(opts) {
                return [
                  { id: "rnd-1", title: "Random " + opts.genre + ":" + opts.musicFolderId, artist: "DJ", coverArtId: "al-rnd-1", duration: 180 }
                ];
              },
              async createPlaylist(payload) {
                const count = Array.isArray(payload.initialSongs) ? payload.initialSongs.length : 0;
                return { id: "pl-new", title: payload.title + "(" + count + ")", trackCount: count, coverArtId: "pl-cover-1" };
              },
              async updatePlaylistMetadata(playlist, patch) {
                if (playlist.id !== "pl-new" || patch.title !== "Renamed" || patch.isPrivate !== true) {
                  return { ok: false, message: "patch mismatch" };
                }
                return { ok: true };
              },
              async replacePlaylistTracks(playlist, songs, options) {
                if (playlist.id !== "pl-new" || songs.length !== 2 || options.name !== "SyncMix" || options.enforcePrivateLock !== true) {
                  return { ok: false, message: "replace mismatch" };
                }
                return { ok: true };
              },
              async removeSongsFromPlaylist(playlist, songs, options) {
                if (!options || !Array.isArray(options.songIndexes) || options.songIndexes[0] !== 1) {
                  return { ok: false, message: "indexes missing" };
                }
                return { ok: true };
              },
              async getShareLink(targetType, target, options) {
                return {
                  url: "https://share.example.com/s/" + target.id + "?type=" + targetType + "&desc=" + encodeURIComponent(options.description || "") + "&n=" + (options.ids ? options.ids.length : 0),
                  shareId: "sh-created"
                };
              },
              async listShares() {
                return {
                  data: [
                    {
                      id: "sh-1",
                      url: "https://share.example.com/s/sh-1",
                      description: "Weekend Mix",
                      username: "alice",
                      created: "2026-04-12T10:00:00Z",
                      expires: "2026-05-12T10:00:00Z",
                      visitCount: 7,
                      entries: [{ id: "t-1", title: "Shared Track", artist: "Artist", coverArtId: "tr-1", duration: 195 }]
                    }
                  ]
                };
              },
              async deleteShare(shareId) {
                return { ok: shareId === "sh-1" };
              },
              async getMusicFolders() {
                return [{ id: "1", name: "Main Library" }, { id: "2", name: "Hi-Res" }];
              },
              async getGenres() {
                return [{ name: "Jazz", songCount: 42, albumCount: 5 }];
              },
              async syncCatalogPage(request) {
                return {
                  songs: [
                    {
                      id: "sync-s1",
                      title: "Sync Song (" + request.scope + ":" + request.albumListType + ")",
                      artist: "Sync Artist",
                      coverArtId: "mf-99",
                      duration: 245,
                      bitDepth: 24,
                      samplingRateHz: 96000,
                      channelCount: 2,
                      replayGain: { trackGainDb: -6.5, albumGainDb: -7.1 },
                      genres: ["Jazz", "Fusion"],
                      isExplicit: true
                    }
                  ],
                  nextCursor: "offset:250",
                  isEnd: false,
                  totalCount: 500,
                  serverModifiedEpochMs: 1712000000000
                };
              }
            };
        """.trimIndent()

        val report = PluginScriptVerifier.verifySource(script)
        assertTrue("Expected verifier pass, errors=${report.errors}", report.passed)
        assertTrue("coverArtResolution" in report.enabledCapabilities)
        assertTrue("scrobble" in report.enabledCapabilities)
        assertTrue("similarSongs" in report.enabledCapabilities)
        assertTrue("randomSongs" in report.enabledCapabilities)
        assertTrue("playlistMetadataUpdate" in report.enabledCapabilities)
        assertTrue("playlistTrackReplacement" in report.enabledCapabilities)
        assertTrue("shareManagement" in report.enabledCapabilities)
        assertTrue("musicFolders" in report.enabledCapabilities)
        assertTrue("genres" in report.enabledCapabilities)
        assertTrue("fullCatalogSync" in report.enabledCapabilities)

        val preview = manager.previewPluginFromSource(script).getOrThrow()
        assertTrue(preview.capabilities.supportsCoverArtResolution)
        assertTrue(preview.capabilities.supportsFullCatalogSync)
        assertTrue(preview.capabilities.supportsScrobble)
        assertTrue(preview.capabilities.supportsSimilarSongs)
        assertTrue(preview.capabilities.supportsRandomSongs)
        assertTrue(preview.capabilities.supportsPlaylistMetadataUpdate)
        assertTrue(preview.capabilities.supportsPlaylistTrackReplacement)
        assertTrue(preview.capabilities.supportsShareManagement)
        assertTrue(preview.capabilities.supportsMusicFolders)
        assertTrue(preview.capabilities.supportsGenres)

        val installed = manager.confirmInstallPlugin(preview).getOrThrow().plugin
        val source = manager.sources.value.first { it.serverId == installed.serverId }
        val sampleSong = Song(
            id = "s-1",
            serverId = installed.serverId,
            title = "Sample",
            displayArtist = "Artist",
            durationMs = 200_000L,
            coverArtId = "al-1",
        )

        val artCandidates = source.resolveCoverArtCandidates("al-1", 600).getOrThrow()
        assertEquals(2, artCandidates.size)
        assertEquals("https://lan.example.com/rest/getCoverArt?id=al-1&size=600", artCandidates[0].url)
        assertEquals("ep_lan", artCandidates[0].endpointId)
        assertEquals("https://wan.example.com/rest/getCoverArt?id=al-1", artCandidates[1].url)
        assertEquals("ep_wan", artCandidates[1].endpointId)
        val primaryArt = manager.resolveArtwork(installed.serverId, "al-1", 600)
        assertEquals("https://lan.example.com/rest/getCoverArt?id=al-1&size=600", primaryArt?.url)
        assertEquals("ep_lan", primaryArt?.endpointId)

        val stream = manager.resolveStream(
            song = sampleSong,
            qualityTier = AudioQualityTier.HIGH,
            hints = StreamResolutionHints(
                purpose = StreamPurpose.DOWNLOAD,
                networkType = StreamNetworkType.CELLULAR,
                transcodeProfile = StreamTranscodeHint(format = "opus", maxBitRateKbps = 192),
                timeOffsetSec = 42,
                estimateContentLength = true,
            ),
        )
        assertNotNull(stream)
        assertTrue(stream!!.uri.contains("purpose=download"))
        assertTrue(stream.uri.contains("net=cellular"))
        assertTrue(stream.uri.contains("fmt=opus"))
        assertTrue(stream.uri.contains("br=192"))
        assertTrue(stream.uri.contains("off=42"))
        assertTrue(stream.uri.contains("est=1"))
        assertEquals("ep_lan", stream.endpointId)
        assertTrue(stream.supportsTranscodeOffsetSeek)
        assertEquals(1, stream.fallbackCandidates.size)
        assertEquals("ep_wan", stream.fallbackCandidates[0].endpointId)

        val lyrics = manager.fetchRawLyrics(sampleSong)
        assertNotNull(lyrics)
        assertEquals(250L, lyrics!!.offsetMs)
        assertEquals("ja", lyrics.lang)
        assertEquals(1, lyrics.structuredTracks.size)
        assertEquals("v2", lyrics.structuredTracks[0].lines[0].voiceAgent)
        assertEquals(1, lyrics.structuredTracks[0].lines[0].backgroundLines.size)

        assertTrue(
            source.scrobble(
                PluginScrobbleRequest(
                    items = listOf(PluginScrobbleItem(sampleSong, playedAtEpochMs = 1710000000000L)),
                    submission = true,
                ),
            ).isSuccess,
        )

        val similar = source.getSimilarSongs(sampleSong, count = 10).getOrThrow()
        assertEquals(1, similar.size)
        assertEquals("al-sim-1", similar[0].coverArtId)

        val random = source.getRandomSongs(PluginRandomSongsRequest(size = 5, genre = "Jazz", musicFolderId = "1")).getOrThrow()
        assertEquals(1, random.size)
        assertEquals("Random Jazz:1", random[0].title)
        assertEquals("al-rnd-1", random[0].coverArtId)

        val createdPlaylist = source.createPlaylist(
            PluginPlaylistCreateRequest(title = "Mix", initialSongs = listOf(sampleSong)),
        ).getOrThrow()
        assertEquals("pl-new", createdPlaylist.id)
        assertEquals("Mix(1)", createdPlaylist.name)
        assertEquals("pl-cover-1", createdPlaylist.coverArtId)

        assertTrue(
            source.updatePlaylistMetadata(
                createdPlaylist,
                PluginPlaylistMetadataPatch(title = "Renamed", isPrivate = true),
            ).isSuccess,
        )
        assertTrue(
            source.replacePlaylistTracks(
                createdPlaylist,
                listOf(sampleSong, sampleSong.copy(id = "s-2")),
                PluginPlaylistReplaceRequest(name = "SyncMix", isPrivate = true, enforcePrivateLock = true),
            ).isSuccess,
        )
        assertTrue(
            source.removeSongsFromPlaylist(
                createdPlaylist,
                listOf(sampleSong),
                songIndexes = listOf(1),
            ).isSuccess,
        )

        val shareLink = source.getShareLink(
            targetType = PluginShareTargetType.SONG,
            targetId = sampleSong.id,
            options = PluginShareCreateOptions(ids = listOf("s-1", "s-2"), description = "HiFi"),
        ).getOrThrow()
        assertNotNull(shareLink)
        assertEquals("https://share.example.com/s/s-1?type=song&desc=HiFi&n=2", shareLink!!.url)

        val shares = source.listShares().getOrThrow()
        assertEquals(1, shares.size)
        assertEquals("sh-1", shares[0].id)
        assertEquals(7, shares[0].visitCount)
        assertEquals("tr-1", shares[0].entries[0].coverArtId)
        assertTrue(source.deleteShare("sh-1").isSuccess)

        val folders = source.getMusicFolders().getOrThrow()
        assertEquals(listOf("1", "2"), folders.map { it.id })

        val genres = source.getGenres().getOrThrow()
        assertEquals(1, genres.size)
        assertEquals("Jazz", genres[0].name)
        assertEquals(42, genres[0].songCount)

        val page = source.syncCatalogPage(
            CatalogSyncPageRequest(
                scope = CatalogSyncScope.SONGS,
                limit = 250,
                albumListType = AlbumListType.NEWEST,
            ),
        ).getOrThrow()
        assertEquals("offset:250", page.nextCursor)
        assertFalse(page.isEnd)
        assertEquals(500, page.totalCount)
        assertEquals(1712000000000L, page.serverModifiedEpochMs)
        val syncedSong = page.songs.single()
        assertEquals("mf-99", syncedSong.coverArtId)
        assertEquals(24, syncedSong.bitDepth)
        assertEquals(96_000, syncedSong.samplingRateHz)
        assertEquals(-6.5, syncedSong.replayGain?.trackGainDb)
        assertEquals(-7.1, syncedSong.replayGain?.albumGainDb)
        assertEquals(listOf("Jazz", "Fusion"), syncedSong.genres)
        assertTrue(syncedSong.isExplicit)
    }

    @Test
    fun `PluginEntityMapper enforces opaque coverArtId gate and maps rich Album, Artist, and Playlist metadata`() {
        val mapper = PluginEntityMapper(PluginPayloadCodec(json))
        val serverId = ServerId("plugin:opaque_test")
        val rawSong = json.parseToJsonElement(
            """{"id":"s1","title":"Song","artist":"Art","coverArtId":"al-opaque-1","bitDepth":24,"samplingRate":192000,"replayGain":{"trackGainDb":-4.2}}""",
        ).jsonObject
        val rawAlbum = json.parseToJsonElement(
            """{"id":"a1","title":"Album","artist":"Art","coverArtId":"al-opaque-2","genres":["Rock"],"discTitles":{"1":"Side A"},"isCompilation":true,"starredAt":"2026-04-12T00:00:00Z"}""",
        ).jsonObject
        val rawPlaylist = json.parseToJsonElement(
            """{"id":"p1","title":"List","coverArtId":"pl-opaque-3","owner":"bob","isPublic":true,"duration":600}""",
        ).jsonObject

        // Default (supportsCoverArtResolution == false): opaque IDs rejected, HTTP URLs required.
        assertNull(mapper.mapSong(serverId, rawSong)!!.coverArtId)
        assertNull(mapper.mapAlbum(serverId, rawAlbum)!!.coverArtId)
        assertNull(mapper.mapPlaylist(serverId, rawPlaylist)!!.coverArtId)

        // Enabled: opaque IDs preserved across Song, Album, and Playlist.
        mapper.setOpaqueCoverArtEnabled(serverId, true)
        val song = mapper.mapSong(serverId, rawSong)!!
        assertEquals("al-opaque-1", song.coverArtId)
        assertEquals(24, song.bitDepth)
        assertEquals(192_000, song.samplingRateHz)
        assertEquals(-4.2, song.replayGain?.trackGainDb)

        val album = mapper.mapAlbum(serverId, rawAlbum)!!
        assertEquals("al-opaque-2", album.coverArtId)
        assertEquals(listOf("Rock"), album.genres)
        assertEquals(mapOf(1 to "Side A"), album.discTitles)
        assertTrue(album.isCompilation)
        assertNotNull(album.starredAtEpochMs)

        val playlist = mapper.mapPlaylist(serverId, rawPlaylist)!!
        assertEquals("pl-opaque-3", playlist.coverArtId)
        assertEquals("bob", playlist.owner)
        assertTrue(playlist.isPublic)
        assertEquals(600, playlist.durationSec)
    }

    @Test
    fun `PluginCoverArtCache enforces 512-entry LRU eviction, TTL expiration, NO_STORE bypass, and server invalidation`() {
        var nowMs = 10_000L
        val cache = PluginCoverArtCache(maxEntries = 3, clockMs = { nowMs })
        val s1 = ServerId("plugin:one")
        val s2 = ServerId("plugin:two")

        val allow = listOf(ResolvedArtworkMedia(url = "https://cdn.example.com/1.jpg", expiresAtMs = 15_000L))
        val noStore = listOf(ResolvedArtworkMedia(url = "https://cdn.example.com/ns.jpg", cachePolicy = StreamCachePolicy.NO_STORE))

        cache.put(s1, "ns", 300, noStore)
        assertNull(cache.get(s1, "ns", 300))

        cache.put(s1, "k1", 300, allow)
        cache.put(s1, "k2", 300, allow)
        cache.put(s2, "k3", 300, allow)
        assertEquals(3, cache.size())
        // Touch k1 so k2 becomes least-recently-used.
        assertNotNull(cache.get(s1, "k1", 300))
        cache.put(s2, "k4", 300, allow)
        assertEquals(3, cache.size())
        assertNull(cache.get(s1, "k2", 300))
        assertNotNull(cache.get(s1, "k1", 300))

        cache.invalidateForServer(s1)
        assertNull(cache.get(s1, "k1", 300))
        assertNotNull(cache.get(s2, "k3", 300))

        // Advance clock past TTL.
        nowMs = 16_000L
        assertNull(cache.get(s2, "k3", 300))
        assertEquals(512, PluginCoverArtCache.MAX_ENTRIES)
    }

    @Test
    fun `QuickJS env exposes frozen endpoints, network, packageId, instanceId and strips CERT_UNTRUSTED in reportEndpointOutcome`() = runBlocking {
        val executor = QuickJsScriptExecutor()
        val outcomes = CopyOnWriteArrayList<Triple<String, Boolean, String?>>()
        val bridge = object : SandboxHttpBridge {
            override suspend fun executeHttp(request: PluginHttpRequest): PluginHttpResponse =
                PluginHttpResponse(status = 200, bodyText = "{}")

            override fun cancelHttp(requestId: String) = Unit

            override fun reportEndpointOutcome(
                pluginId: String,
                endpointId: String,
                ok: Boolean,
                latencyMs: Long,
                statusCode: Int,
                errorCode: String?,
            ) {
                outcomes.add(Triple(endpointId, ok, errorCode))
            }
        }
        try {
            val endpointsJson = json.encodeToString(
                ListSerializer(SandboxEndpointInfo.serializer()),
                listOf(
                    SandboxEndpointInfo(
                        id = "ep_lan",
                        label = "LAN",
                        url = "https://lan.example.com",
                        networkScope = "WIFI_LAN",
                        isActive = true,
                        status = "HEALTHY",
                        latencyMs = 12L,
                    ),
                ),
            )
            val networkJson = json.encodeToString(
                SandboxNetworkInfo(type = "wifi", isMetered = false, label = "Wi-Fi"),
            )
            val script = """
                module.exports = {
                  platform: "EnvProbe",
                  version: "1.0.0",
                  async probe() {
                    let endpointsFrozen = Object.isFrozen(env.endpoints) && Object.isFrozen(env.endpoints[0]);
                    let networkFrozen = Object.isFrozen(env.network);
                    try { env.endpoints[0].url = "https://evil.example.com"; } catch (_) {}
                    env.reportEndpointOutcome("ep_lan", { ok: true, latencyMs: 18, statusCode: 200, errorCode: null });
                    env.reportEndpointOutcome("ep_lan", { ok: false, latencyMs: 50, statusCode: 0, errorCode: "CERT_UNTRUSTED" });
                    env.reportEndpointOutcome("ep_lan", { ok: false, latencyMs: 80, statusCode: 503, errorCode: "HTTP_503" });
                    return {
                      packageId: env.packageId,
                      instanceId: env.instanceId,
                      endpointsFrozen: endpointsFrozen,
                      networkFrozen: networkFrozen,
                      endpointUrl: env.endpoints[0].url,
                      networkType: env.network.type
                    };
                  }
                };
            """.trimIndent()

            val eval = executor.execute(
                request = PluginJsEvalRequest(
                    pluginId = "com.example.navidrome@home1",
                    mode = PluginEvalMode.CALL_MUSICFREE_METHOD,
                    scriptCode = script,
                    methodPath = "probe",
                    endpointsJson = endpointsJson,
                    networkStateJson = networkJson,
                ),
                httpBridge = bridge,
            )
            assertTrue("Expected eval ok, err=${eval.errorMessage}", eval.ok)
            val obj: JsonObject = json.parseToJsonElement(eval.resultJson!!).jsonObject
            assertEquals("com.example.navidrome", obj.str("packageId"))
            assertEquals("home1", obj.str("instanceId"))
            assertEquals(true, obj.bool("endpointsFrozen"))
            assertEquals(true, obj.bool("networkFrozen"))
            assertEquals("https://lan.example.com", obj.str("endpointUrl"))
            assertEquals("wifi", obj.str("networkType"))

            assertEquals(3, outcomes.size)
            assertEquals(Triple("ep_lan", true, null), outcomes[0])
            // JS must never be able to forge CERT_UNTRUSTED!
            assertEquals(Triple("ep_lan", false, null), outcomes[1])
            assertEquals(Triple("ep_lan", false, "HTTP_503"), outcomes[2])
        } finally {
            executor.shutdown()
        }
    }

    @Test
    fun `PluginMethodInvoker expands watchdog limits specifically for syncCatalogPage`() {
        val invoker = PluginMethodInvoker(
            jsEngine = engine,
            limits = PluginWatchdogLimits(singleCallTimeoutMs = 3_000L, totalTimeoutMs = 12_000L),
            encryptedStorage = null,
            languageProvider = { "en" },
            json = json,
        )
        val syncLimits = invoker.resolveWatchdogLimits(PluginHookRegistry.SYNC_CATALOG_PAGE)
        assertEquals(15_000L, syncLimits.singleCallTimeoutMs)
        assertEquals(20_000L, syncLimits.totalTimeoutMs)

        val normalLimits = invoker.resolveWatchdogLimits(PluginHookRegistry.GET_GENRES)
        assertEquals(3_000L, normalLimits.singleCallTimeoutMs)
        assertEquals(12_000L, normalLimits.totalTimeoutMs)
    }

    @Test
    fun `getPlaybackContinuation hook and expandAlbumOnSinglePlay flag round-trip cleanly in QuickJS`() = runBlocking {
        val script = """
            module.exports = {
              platform: "ContinuationDemo",
              version: "1.0.0",
              async search(query) {
                return {
                  isEnd: true,
                  data: [
                    { id: "bv_p1", title: "Part 1", artist: "Creator", album: "Series", albumId: "bv_series", expandAlbumOnSinglePlay: true, cid: "cid_1" }
                  ]
                };
              },
              async getPlaybackContinuation(item, ctx) {
                if (item.cid !== "cid_1") throw new Error("Missing sourcePayloadJson cid");
                if (ctx.entryPoint === "array_mode") {
                  return [
                    { id: "bv_p1", title: "Seed Dup", artist: "Creator" },
                    { id: "bv_p2", title: "Part 2", artist: "Creator", cid: "cid_2" }
                  ];
                }
                return {
                  songs: [
                    { id: "bv_p1", title: "Seed Dup", artist: "Creator" },
                    { id: "bv_p2", title: "Part 2 (" + ctx.entryPoint + ")", artist: "Creator", cid: "cid_2" },
                    { id: "bv_p3", title: "Part 3", artist: "Creator", cid: "cid_3" }
                  ],
                  sourceContext: { title: "Series Title", type: "album", sourceId: "bv_series" }
                };
              }
            };
        """.trimIndent()

        assertTrue(PluginHookRegistry.GET_PLAYBACK_CONTINUATION in PluginHookRegistry.ALL_HOOKS)
        val preview = manager.previewPluginFromSource(script).getOrThrow()
        assertTrue(preview.capabilities.supportsPlaybackContinuation)
        val installed = manager.confirmInstallPlugin(preview).getOrThrow().plugin

        val searchSongs = manager.search(installed.serverId, "Series", com.amplayer.navidrome.core.source.PluginSearchType.SONG, 1)
            .getOrThrow().songs
        assertEquals(1, searchSongs.size)
        assertTrue(searchSongs[0].expandAlbumOnSinglePlay)

        val objRes = manager.getPlaybackContinuation(
            installed.serverId,
            searchSongs[0],
            PluginPlaybackContinuationContext(entryPoint = "search", maxItems = 50),
        ).getOrThrow()
        assertEquals(listOf("bv_p2", "bv_p3"), objRes.songs.map { it.id })
        assertEquals("Part 2 (search)", objRes.songs[0].title)
        assertEquals("Series Title", objRes.sourceContext?.title)
        assertEquals(com.amplayer.navidrome.core.model.QueueSourceType.ALBUM, objRes.sourceContext?.type)
        assertEquals("bv_series", objRes.sourceContext?.sourceId)

        val arrRes = manager.getPlaybackContinuation(
            installed.serverId,
            searchSongs[0],
            PluginPlaybackContinuationContext(entryPoint = "array_mode", maxItems = 50),
        ).getOrThrow()
        assertEquals(listOf("bv_p2"), arrRes.songs.map { it.id })
        assertNull(arrRes.sourceContext)
    }
}
