package com.amplayer.navidrome.core.pluginruntime.adapter

import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.pluginruntime.auth.PluginAuthCoordinator
import com.amplayer.navidrome.core.pluginruntime.http.OkHttpPluginHttpProxy
import com.amplayer.navidrome.core.pluginruntime.manager.DefaultPluginManager
import com.amplayer.navidrome.core.pluginruntime.sandbox.InProcessQuickJsEngine
import com.amplayer.navidrome.core.pluginruntime.security.AesGcmJvmPluginSecretCipher
import com.amplayer.navidrome.core.pluginruntime.security.PluginCookieJarRegistry
import com.amplayer.navidrome.core.pluginruntime.security.PluginEncryptedFileStore
import com.amplayer.navidrome.core.pluginruntime.security.PluginUserVariablesStore
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.source.PluginCollectionType
import com.amplayer.navidrome.core.source.PluginErrorCode
import com.amplayer.navidrome.core.source.PluginPlaylistCreateRequest
import com.amplayer.navidrome.core.source.PluginQrStatus
import com.amplayer.navidrome.core.source.PluginSearchType
import com.amplayer.navidrome.core.source.PluginShelfItem
import com.amplayer.navidrome.core.source.PluginSourceException
import java.io.File
import java.nio.file.Files
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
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
 * Clean-room end-to-end tests for v2.0.30 plugin runtime contracts:
 * - Anonymous HTTP (`withCredentials: false` / explicit empty `Cookie: ""`) from JS axios
 * - QR `SCANNED` account preview, stale-cookie replacement on `AUTHORIZED`, non-false-positive verification
 * - 3rd-arg `{ qualityTier, maxTier }` dispatch unblocking `HI_RES` vs `LOSSLESS` + telemetry
 * - Account library hooks (`getUserPlaylists`, liked songs/IDs, saved albums, followed artists, recent, FM)
 * - Official daily recommendations (`getDailyRecommendSongs` + `loadHomeFeed` daily playlists & guest fallback)
 * - Optional write/mutation hooks, structured `PluginErrorCode`, multi-artist parsing
 * - `authRevision` tracking & `registry.json` v1 -> v2 silent re-inspect preserving encrypted auth
 */
class PluginRuntimeV2030Test {

    private lateinit var server: MockWebServer
    private lateinit var tempDir: File
    private lateinit var cipher: AesGcmJvmPluginSecretCipher
    private lateinit var fileStore: PluginEncryptedFileStore
    private lateinit var cookieRegistry: PluginCookieJarRegistry
    private lateinit var varsStore: PluginUserVariablesStore
    private lateinit var httpProxy: OkHttpPluginHttpProxy
    private lateinit var engine: InProcessQuickJsEngine
    private lateinit var mfAdapter: MusicFreePluginAdapter
    private lateinit var lxAdapter: LxEnhancerAdapter
    private lateinit var authCoordinator: PluginAuthCoordinator
    private lateinit var manager: DefaultPluginManager

    private val observedQrCreateCookies = Collections.synchronizedList(mutableListOf<String?>())
    private val observedQrPollCookies = Collections.synchronizedList(mutableListOf<String?>())
    private val qrStep = AtomicInteger(0)

    @Before
    fun setUp() {
        server = MockWebServer()
        server.dispatcher = createDispatcher()
        server.start()

        tempDir = Files.createTempDirectory("plugin_runtime_v2030").toFile()
        cipher = AesGcmJvmPluginSecretCipher()
        fileStore = PluginEncryptedFileStore(tempDir, cipher)
        cookieRegistry = PluginCookieJarRegistry(fileStore)
        varsStore = PluginUserVariablesStore(fileStore)
        httpProxy = OkHttpPluginHttpProxy(cookieRegistry, allowLoopbackForTests = true)
        engine = InProcessQuickJsEngine(httpProxy)
        mfAdapter = MusicFreePluginAdapter(engine)
        lxAdapter = LxEnhancerAdapter(engine)
        authCoordinator = PluginAuthCoordinator(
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
    fun `anonymous axios QR calls never send stale jar cookies, SCANNED exposes account, and AUTHORIZED replaces stale cookies`() =
        runBlocking {
            val baseUrl = server.url("").toString().trimEnd('/')
            val preview = manager.previewPluginFromSource(buildFullFeaturePluginScript(baseUrl)).getOrThrow()
            val installed = manager.confirmInstallPlugin(preview).getOrThrow().plugin

            // Pre-populate stale cookies in the plugin's jar before starting QR login.
            val jar = cookieRegistry.cookieJarFor(installed.pluginId)
            jar.importCookies(
                cookiesByDomain = mapOf(
                    server.hostName to mapOf("SESSION_ID" to "stale_old_cookie", "STALE_EXTRA" to "old_val"),
                ),
            )

            // 1. createQr uses withCredentials: false -> ZERO Cookie header on wire, existing jar untouched.
            val qrSession = manager.startQrLogin(installed.pluginId).getOrThrow()
            assertEquals("qr_key_anon", qrSession.key)
            assertEquals(listOf<String?>(null), observedQrCreateCookies)
            assertEquals("stale_old_cookie", jar.snapshotCookieMap()["SESSION_ID"])

            // 2. pollQr #1 (SCANNED) uses explicit Cookie: "" -> ZERO Cookie header, exposes scanned account!
            val scanned = manager.pollQrLogin(installed.pluginId, qrSession.key).getOrThrow()
            assertEquals(PluginQrStatus.SCANNED, scanned.status)
            assertEquals("PendingScanner", scanned.account?.nickname)
            assertEquals("$baseUrl/avatars/pending.jpg", scanned.account?.avatarUrl)
            assertEquals(null, observedQrPollCookies[0])

            // 3. pollQr #2 (AUTHORIZED) -> replaces stale cookies atomically & bumps authRevision.
            val revBefore = manager.authRevision.value
            val authorized = manager.pollQrLogin(installed.pluginId, qrSession.key).getOrThrow()
            assertEquals(PluginQrStatus.AUTHORIZED, authorized.status)
            assertEquals("VerifiedUser", authorized.account?.nickname)
            assertEquals(null, observedQrPollCookies[1])
            assertEquals(revBefore + 1L, manager.authRevision.value)

            val freshCookies = jar.snapshotCookieMap()
            assertEquals("fresh_qr_session_888", freshCookies["SESSION_ID"])
            assertFalse("Stale cookie should be cleared before importing fresh QR cookies", freshCookies.containsKey("STALE_EXTRA"))
        }

    @Test
    fun `pollQr AUTHORIZED does not force false-positive loggedIn when verification fails and required cookies are absent`() =
        runBlocking {
            val baseUrl = server.url("").toString().trimEnd('/')
            val script = """
                module.exports = {
                  platform: "Strict Auth Source",
                  version: "1.0.0",
                  webAuth: {
                    loginUrl: ${Json.encodeToString("$baseUrl/login")},
                    cookieDomains: [${Json.encodeToString(server.hostName)}],
                    requiredCookies: ["SESSION_ID"]
                  },
                  qrAuth: {
                    pollIntervalMs: 1000,
                    async createQr() {
                      return { key: "k_bad", qrUrl: ${Json.encodeToString("$baseUrl/qr/k_bad")} };
                    },
                    async pollQr(key) {
                      // Returns AUTHORIZED with no account and empty cookies!
                      return { status: "AUTHORIZED", message: "Authorized", cookies: {} };
                    }
                  },
                  async getAuthStatus() {
                    return { loggedIn: false, account: null };
                  }
                };
            """.trimIndent()

            val preview = manager.previewPluginFromSource(script).getOrThrow()
            val installed = manager.confirmInstallPlugin(preview).getOrThrow().plugin

            // Even if stale cookies existed beforehand, empty AUTHORIZED must not fake login!
            cookieRegistry.cookieJarFor(installed.pluginId).importCookies(
                cookiesByDomain = mapOf(server.hostName to mapOf("SESSION_ID" to "stale_expired")),
            )

            val poll = manager.pollQrLogin(installed.pluginId, "k_bad").getOrThrow()
            assertEquals(PluginQrStatus.ERROR, poll.status)
            assertTrue(
                poll.message == "未获取到有效登录凭据，请重试" ||
                    poll.message == "No valid login credentials received. Please try again.",
            )
            val currentPlugin = manager.installedPlugins.value.single { it.pluginId == installed.pluginId }
            assertFalse(currentPlugin.authState.loggedIn)
        }

    @Test
    fun `hi-res vs lossless 3rd-arg dispatch, stream telemetry, quality catalog, and multi-artist mapping`() =
        runBlocking {
            val baseUrl = server.url("").toString().trimEnd('/')
            val preview = manager.previewPluginFromSource(buildFullFeaturePluginScript(baseUrl)).getOrThrow()
            val installed = manager.confirmInstallPlugin(preview).getOrThrow().plugin
            val serverId = installed.serverId

            val songSearch = manager.search(serverId, "multi", PluginSearchType.SONG, page = 1).getOrThrow()
            val song = songSearch.songs.single()
            assertEquals(2, song.artists.size)
            assertEquals("art_1", song.artists[0].id)
            assertEquals("Artist Alpha", song.artists[0].name)
            assertEquals("art_2", song.artists[1].id)
            assertEquals("Artist Beta", song.artists[1].name)

            val albumSearch = manager.search(serverId, "multi", PluginSearchType.ALBUM, page = 1).getOrThrow()
            val album = albumSearch.albums.single()
            assertEquals(2, album.artists.size)
            assertEquals("art_1", album.artists[0].id)

            // HI_RES passes arg2="super" and arg3={qualityTier:"hires", maxTier:"hires"}
            val hiRes = manager.resolveStream(song, AudioQualityTier.HI_RES, forceRefresh = true)
            assertNotNull(hiRes)
            assertEquals(AudioQualityTier.HI_RES, hiRes!!.actualQuality)
            assertTrue(hiRes.uri.contains("arg2=super"))
            assertTrue(hiRes.uri.contains("tier=hires"))
            assertEquals(2_822_400, hiRes.bitrateBps)
            assertEquals(96_000, hiRes.sampleRateHz)
            assertEquals(24, hiRes.bitDepth)

            // LOSSLESS passes arg2="super" and arg3={qualityTier:"lossless", maxTier:"lossless"}
            val lossless = manager.resolveStream(song, AudioQualityTier.LOSSLESS, forceRefresh = true)
            assertNotNull(lossless)
            assertEquals(AudioQualityTier.LOSSLESS, lossless!!.actualQuality)
            assertTrue(lossless.uri.contains("arg2=super"))
            assertTrue(lossless.uri.contains("tier=lossless"))
            assertEquals(999_000, lossless.bitrateBps)
            assertEquals(44_100, lossless.sampleRateHz)
            assertEquals(16, lossless.bitDepth)

            // getAvailableQualities via JS hook
            val qualities = manager.getAvailableQualities(serverId, song).getOrThrow()
            assertEquals(
                listOf(AudioQualityTier.HI_RES, AudioQualityTier.LOSSLESS, AudioQualityTier.HIGH, AudioQualityTier.STANDARD),
                qualities,
            )

            // Payload fallback when plugin does not export getAvailableQualities
            val minimalScript = """
                module.exports = {
                  platform: "Payload Quality Source",
                  version: "1.0.0",
                  async getMediaSource() { return null; }
                };
            """.trimIndent()
            val minimalPlugin = manager.confirmInstallPlugin(
                manager.previewPluginFromSource(minimalScript).getOrThrow(),
            ).getOrThrow().plugin
            assertFalse(minimalPlugin.capabilities.supportsQualityCatalog)
            val songWithPayloadQualities = Song(
                id = "pq_1",
                serverId = minimalPlugin.serverId,
                title = "PQ Track",
                displayArtist = "Artist",
                sourcePayloadJson = """{"id":"pq_1","qualities":["standard","lossless","hires"]}""",
            )
            val payloadQualities = manager.getAvailableQualities(minimalPlugin.serverId, songWithPayloadQualities).getOrThrow()
            assertEquals(
                listOf(AudioQualityTier.HI_RES, AudioQualityTier.LOSSLESS, AudioQualityTier.STANDARD),
                payloadQualities,
            )
        }

    @Test
    fun `account library, official daily reco, home feed daily playlists with logged-out fallback, mutations, and authRevision`() =
        runBlocking {
            val baseUrl = server.url("").toString().trimEnd('/')
            val preview = manager.previewPluginFromSource(buildFullFeaturePluginScript(baseUrl)).getOrThrow()
            val caps = preview.capabilities
            assertTrue(caps.supportsUserPlaylists)
            assertTrue(caps.supportsUserLikedSongs)
            assertTrue(caps.supportsUserSavedAlbums)
            assertTrue(caps.supportsUserFollowedArtists)
            assertTrue(caps.supportsUserRecentSongs)
            assertTrue(caps.supportsDailyRecommendSongs)
            assertTrue(caps.supportsDailyRecommendPlaylists)
            assertTrue(caps.supportsPersonalFm)
            assertTrue(caps.supportsSongLikeMutation)
            assertTrue(caps.supportsCollectionSaveMutation)
            assertTrue(caps.supportsPlaylistCreate)
            assertTrue(caps.supportsPlaylistEditTracks)
            assertTrue(caps.supportsPlaylistDelete)
            assertTrue(caps.supportsQualityCatalog)
            assertTrue(caps.supportsAnyUserLibrary)
            assertTrue(caps.supportsAnyDailyRecommend)

            val installed = manager.confirmInstallPlugin(preview).getOrThrow().plugin
            val serverId = installed.serverId

            // 1. Logged-out home feed cleanly falls back to public recommend sheets + top lists (no daily playlists).
            val guestFeed = manager.loadHomeFeed(serverId).getOrThrow()
            assertTrue(guestFeed.dailyRecommendPlaylists.isEmpty())
            assertTrue(guestFeed.sections.none { it.id == "plugin_daily_playlists" })
            assertTrue(guestFeed.heroItems.first().eyebrow == "精选推荐" || guestFeed.heroItems.first().eyebrow == "Featured")

            // Logged-out daily recommend songs throws structured PluginSourceException(AUTH_REQUIRED).
            val dailyGuestResult = manager.getDailyRecommendSongs(serverId)
            assertTrue(dailyGuestResult.isFailure)
            val authEx = dailyGuestResult.exceptionOrNull() as? PluginSourceException
            assertNotNull("Expected PluginSourceException, got ${dailyGuestResult.exceptionOrNull()}", authEx)
            assertEquals(PluginErrorCode.AUTH_REQUIRED, authEx!!.code)

            // 2. Sign in via userVariables -> bumps authRevision.
            val rev0 = manager.authRevision.value
            val varsState = manager.saveUserVariables(installed.pluginId, mapOf("SESSION_ID" to "valid_var_session")).getOrThrow()
            assertTrue(varsState.loggedIn)
            assertEquals(rev0 + 1L, manager.authRevision.value)

            // Routine refreshAuthStatus with no change does NOT bump authRevision.
            manager.refreshAuthStatus(installed.pluginId).getOrThrow()
            assertEquals(rev0 + 1L, manager.authRevision.value)

            // Submit webAuth cookies bumps authRevision.
            manager.submitWebAuthCookies(
                pluginId = installed.pluginId,
                cookiesByDomain = mapOf(server.hostName to mapOf("SESSION_ID" to "valid_web_session")),
                rawCookieHeader = "SESSION_ID=valid_web_session",
            ).getOrThrow()
            assertEquals(rev0 + 2L, manager.authRevision.value)

            // 3. Logged-in home feed prepends daily recommend playlists (up to 6) WITHOUT "每日推荐" eyebrow on Hero 1..N.
            val loggedInFeed = manager.loadHomeFeed(serverId).getOrThrow()
            assertEquals(2, loggedInFeed.dailyRecommendPlaylists.size)
            assertNull(loggedInFeed.heroItems[0].eyebrow)
            assertEquals("daily_pl_1", (loggedInFeed.heroItems[0] as PluginShelfItem.PlaylistItem).playlist.id)
            assertNull(loggedInFeed.heroItems[1].eyebrow)
            assertTrue(loggedInFeed.heroItems[2].eyebrow == "精选推荐" || loggedInFeed.heroItems[2].eyebrow == "Featured")
            assertTrue(loggedInFeed.heroItems.none { it.eyebrow?.contains("每日推荐") == true })
            assertEquals("plugin_daily_playlists", loggedInFeed.sections[0].id)
            assertTrue(
                loggedInFeed.sections[0].title == "每日推荐歌单" ||
                    loggedInFeed.sections[0].title == "Daily Recommended Playlists",
            )
            val publicSection = loggedInFeed.sections.first { it.id == "plugin_recommend_sheets" }
            assertFalse(
                "Duplicate playlist from daily should be deduped from public shelf",
                publicSection.items.any { (it as PluginShelfItem.PlaylistItem).playlist.id == "daily_pl_1" },
            )

            // 4. Official daily recommend songs + per-track recommend reasons + Personal FM.
            val dailySongs = manager.getDailyRecommendSongs(serverId).getOrThrow()
            assertEquals("每日推荐", dailySongs.title)
            assertEquals("2026-12-11", dailySongs.dateLabel)
            assertEquals(2, dailySongs.songs.size)
            assertEquals("根据你常听的电子乐推荐", dailySongs.reasonBySongId["daily_s1"])

            val fmSongs = manager.getPersonalFm(serverId).getOrThrow()
            assertEquals(1, fmSongs.size)
            assertEquals("fm_s1", fmSongs.first().id)

            // 5. Account library: user playlists (liked / created / subscribed), liked songs & IDs, albums, artists, recent.
            val userPlaylists = manager.getUserPlaylists(serverId, page = 1).getOrThrow()
            assertNotNull(userPlaylists.likedPlaylist)
            assertEquals("pl_liked", userPlaylists.likedPlaylist!!.id)
            assertTrue(userPlaylists.likedPlaylist!!.isReadOnly)
            assertEquals(1, userPlaylists.created.size)
            assertEquals("pl_created_1", userPlaylists.created.single().id)
            assertFalse("Created playlist must be editable when supportsPlaylistEditTracks=true", userPlaylists.created.single().isReadOnly)
            assertEquals(1, userPlaylists.subscribed.size)
            assertEquals("pl_sub_1", userPlaylists.subscribed.single().id)
            assertTrue("Subscribed playlist must remain read-only", userPlaylists.subscribed.single().isReadOnly)

            // Opening created playlist detail preserves editable isReadOnly = false!
            val createdDetail = manager.getPlaylistDetail(serverId, userPlaylists.created.single()).getOrThrow()
            assertFalse(createdDetail.playlist.isReadOnly)

            val likedSongs = manager.getUserLikedSongs(serverId, page = 1).getOrThrow()
            assertEquals(1, likedSongs.items.size)
            assertTrue(likedSongs.items.single().isStarred)

            val likedIds = manager.getUserLikedSongIds(serverId).getOrThrow()
            assertEquals(setOf("liked_1", "liked_2"), likedIds)

            val savedAlbums = manager.getUserSavedAlbums(serverId, page = 1).getOrThrow()
            assertEquals(1, savedAlbums.items.size)
            assertTrue(savedAlbums.items.single().isStarred)

            val followedArtists = manager.getUserFollowedArtists(serverId, page = 1).getOrThrow()
            assertEquals(1, followedArtists.items.size)
            assertTrue(followedArtists.items.single().isStarred)

            val recentSongs = manager.getUserRecentSongs(serverId, limit = 10).getOrThrow()
            assertEquals(1, recentSongs.size)
            assertEquals("recent_1", recentSongs.single().id)

            // 6. Optional mutations
            val song = dailySongs.songs.first()
            assertTrue(manager.setSongLiked(serverId, song, liked = true).getOrThrow())
            assertFalse(manager.setSongLiked(serverId, song, liked = false).getOrThrow())

            assertTrue(manager.checkCollectionSaved(serverId, PluginCollectionType.ALBUM, "saved_alb_1").getOrThrow())
            assertFalse(manager.setCollectionSaved(serverId, PluginCollectionType.ALBUM, "saved_alb_1", saved = false).getOrThrow())
            assertTrue(manager.setCollectionSaved(serverId, PluginCollectionType.ARTIST, "art_follow_1", saved = true).getOrThrow())

            val createdPl = manager.createPlaylist(
                serverId,
                PluginPlaylistCreateRequest(title = "Late Night Coding", description = "Focus", isPrivate = true),
            ).getOrThrow()
            assertEquals("Late Night Coding", createdPl.name)
            assertFalse(createdPl.isPublic)
            assertFalse(createdPl.isReadOnly)

            manager.addSongsToPlaylist(serverId, createdPl, listOf(song)).getOrThrow()
            manager.removeSongsFromPlaylist(serverId, createdPl, listOf(song)).getOrThrow()
            manager.deletePlaylist(serverId, createdPl).getOrThrow()

            // 7. Logout bumps authRevision.
            val revBeforeLogout = manager.authRevision.value
            val loggedOut = manager.logoutPlugin(installed.pluginId).getOrThrow()
            assertFalse(loggedOut.loggedIn)
            assertEquals(revBeforeLogout + 1L, manager.authRevision.value)
        }

    @Test
    fun `getUserPlaylists supports flat data shape with liked, created, and subscribed hints`() =
        runBlocking {
            val flatScript = """
                module.exports = {
                  platform: "Flat Library Source",
                  version: "1.0.0",
                  async getUserPlaylists(page) {
                    return {
                      isEnd: true,
                      data: [
                        { id: "p_like", title: "Liked", isLiked: true },
                        { id: "p_own", title: "Owned", isCreated: true },
                        { id: "p_sub", title: "Subbed", subscribed: true }
                      ]
                    };
                  }
                };
            """.trimIndent()
            val installed = manager.confirmInstallPlugin(
                manager.previewPluginFromSource(flatScript).getOrThrow(),
            ).getOrThrow().plugin

            val page = manager.getUserPlaylists(installed.serverId, page = 1).getOrThrow()
            assertEquals("p_like", page.likedPlaylist?.id)
            assertEquals(listOf("p_own"), page.created.map { it.id })
            assertTrue("Created playlist is read-only when supportsPlaylistEditTracks=false", page.created.single().isReadOnly)
            assertEquals(listOf("p_sub"), page.subscribed.map { it.id })
            assertTrue(page.subscribed.single().isReadOnly)
        }

    @Test
    fun `registry v1 to v2 silent startup re-inspect discovers new capabilities while preserving encrypted auth and cookies`() =
        runBlocking {
            val baseUrl = server.url("").toString().trimEnd('/')
            val scriptCode = buildFullFeaturePluginScript(baseUrl)
            val preview = manager.previewPluginFromSource(scriptCode).getOrThrow()
            val installed = manager.confirmInstallPlugin(preview).getOrThrow().plugin

            // Establish a real logged-in session (cookies + userVariables + auth_state.enc).
            manager.submitWebAuthCookies(
                pluginId = installed.pluginId,
                cookiesByDomain = mapOf(server.hostName to mapOf("SESSION_ID" to "persisted_secret_999")),
                rawCookieHeader = "SESSION_ID=persisted_secret_999",
            ).getOrThrow()
            assertTrue(manager.installedPlugins.value.single().authState.loggedIn)
            assertEquals("VerifiedUser", manager.installedPlugins.value.single().authState.account?.nickname)

            // Overwrite registry.json with a legacy v1 payload that lacks all v2.0.30 capability flags.
            val legacyV1Registry = """
                {
                  "version": 1,
                  "plugins": [
                    {
                      "pluginId": ${Json.encodeToString(installed.pluginId)},
                      "name": "Synthetic Cloud",
                      "version": "1.0.0",
                      "kind": "PRIMARY",
                      "enabled": true,
                      "capabilities": {
                        "playbackBackendMode": "MEDIA3_URL",
                        "supportsDownload": true,
                        "supportsStreamCache": false,
                        "supportsPreload": true,
                        "supportsSearch": true,
                        "supportsHomeFeed": true,
                        "supportsRecommendSheets": true,
                        "supportsUserAuth": true
                      },
                      "supportedSearchTypes": ["SONG"],
                      "installedAtEpochMs": 1000,
                      "updatedAtEpochMs": 1000
                    }
                  ]
                }
            """.trimIndent()
            fileStore.writePlainText("registry.json", legacyV1Registry)

            // Create a fresh DefaultPluginManager over the same directory (simulating v2.0.29 -> v2.0.30 app upgrade).
            val freshCookieRegistry = PluginCookieJarRegistry(fileStore)
            val freshVarsStore = PluginUserVariablesStore(fileStore)
            val freshHttpProxy = OkHttpPluginHttpProxy(freshCookieRegistry, allowLoopbackForTests = true)
            val freshEngine = InProcessQuickJsEngine(freshHttpProxy)
            try {
                val freshAdapter = MusicFreePluginAdapter(freshEngine)
                val freshAuth = PluginAuthCoordinator(freshAdapter, fileStore, freshCookieRegistry, freshVarsStore)
                val upgradedManager = DefaultPluginManager(
                    fileStore = fileStore,
                    jsEngine = freshEngine,
                    httpProxy = freshHttpProxy,
                    musicFreeAdapter = freshAdapter,
                    lxEnhancerAdapter = LxEnhancerAdapter(freshEngine),
                    authCoordinator = freshAuth,
                )

                // Immediately on startup, auth state is already intact before async migration completes.
                assertTrue(upgradedManager.installedPlugins.value.single().authState.loggedIn)

                // Wait for silent v1 -> v2 re-inspection to complete.
                upgradedManager.awaitRegistryMigration()

                val migrated = upgradedManager.installedPlugins.value.single()
                assertTrue("Expected supportsUserPlaylists discovered", migrated.capabilities.supportsUserPlaylists)
                assertTrue("Expected supportsDailyRecommendSongs discovered", migrated.capabilities.supportsDailyRecommendSongs)
                assertTrue("Expected supportsDailyRecommendPlaylists discovered", migrated.capabilities.supportsDailyRecommendPlaylists)
                assertTrue("Expected supportsSongLikeMutation discovered", migrated.capabilities.supportsSongLikeMutation)
                assertTrue("Expected supportsQualityCatalog discovered", migrated.capabilities.supportsQualityCatalog)

                // Auth state, account info, encrypted cookies, and userVariables are 100% preserved!
                assertTrue(migrated.authState.loggedIn)
                assertEquals("VerifiedUser", migrated.authState.account?.nickname)
                assertEquals("persisted_secret_999", freshCookieRegistry.cookieJarFor(installed.pluginId).snapshotCookieMap()["SESSION_ID"])
                assertEquals("persisted_secret_999", freshVarsStore.getVariables(installed.pluginId)["SESSION_ID"])

                // Persisted registry.json is now upgraded to version 6.
                val persistedJson = fileStore.readPlainText("registry.json").orEmpty()
                assertTrue("Expected registry.json bumped to version 6, got $persistedJson", persistedJson.contains("\"version\":6"))
            } finally {
                freshEngine.close()
            }
        }

    private fun createDispatcher(): Dispatcher = object : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse {
            val baseUrl = server.url("").toString().trimEnd('/')
            val path = request.path.orEmpty()
            return when {
                path == "/api/qr/create" -> {
                    observedQrCreateCookies.add(request.getHeader("Cookie"))
                    MockResponse()
                        .addHeader("Set-Cookie", "ANON_TRACK=should_not_persist; Path=/")
                        .setBody("""{"key":"qr_key_anon","qrUrl":"$baseUrl/qr/qr_key_anon","expiresInSec":180}""")
                }

                path.startsWith("/api/qr/poll") -> {
                    observedQrPollCookies.add(request.getHeader("Cookie"))
                    when (qrStep.incrementAndGet()) {
                        1 -> MockResponse().setBody(
                            """{"code":802,"message":"Scanned","nickname":"PendingScanner","avatarUrl":"$baseUrl/avatars/pending.jpg"}""",
                        )
                        else -> MockResponse()
                            .addHeader("Set-Cookie", "SESSION_ID=fresh_qr_session_888; Path=/")
                            .setBody(
                                """{"code":803,"message":"Authorized","account":{"id":"u_888","nickname":"VerifiedUser","avatarUrl":"$baseUrl/avatars/verified.jpg","vipLabel":"VIP"}}""",
                            )
                    }
                }

                path == "/api/auth/status" -> {
                    val cookie = request.getHeader("Cookie").orEmpty()
                    val ok = cookie.contains("SESSION_ID=valid_") || cookie.contains("SESSION_ID=fresh_qr_") || cookie.contains("SESSION_ID=persisted_")
                    MockResponse().setBody(
                        if (ok) {
                            """{"loggedIn":true,"account":{"id":"u_888","nickname":"VerifiedUser","vipLabel":"VIP"}}"""
                        } else {
                            """{"loggedIn":false,"account":null}"""
                        },
                    )
                }

                else -> MockResponse().setResponseCode(404)
            }
        }
    }

    private fun buildFullFeaturePluginScript(baseUrl: String): String = """
        const axios = require('axios');
        const BASE = ${Json.encodeToString(baseUrl)};

        module.exports = {
          platform: "Synthetic Cloud",
          author: "TestSuite",
          version: "2.0.0",
          supportedSearchType: ["music", "album", "artist", "sheet"],
          userVariables: [
            { key: "SESSION_ID", name: "Session ID", secret: true }
          ],
          webAuth: {
            loginUrl: BASE + "/login",
            cookieDomains: [${Json.encodeToString(server.hostName)}],
            requiredCookies: ["SESSION_ID"],
            captureCookies: ["SESSION_ID"]
          },
          qrAuth: {
            pollIntervalMs: 1000,
            async createQr() {
              const res = await axios.get(BASE + "/api/qr/create", { withCredentials: false });
              return res.data;
            },
            async pollQr(key) {
              const res = await axios.get(BASE + "/api/qr/poll", {
                params: { key },
                headers: { Cookie: "" }
              });
              const d = res.data;
              if (d.code === 802) {
                return { status: "SCANNED", message: d.message, nickname: d.nickname, avatarUrl: d.avatarUrl };
              }
              if (d.code === 803) {
                const sc = res.headers['set-cookie'] || [];
                const m = String(sc[0] || '').match(/SESSION_ID=([^;]+)/);
                return {
                  status: "AUTHORIZED",
                  message: d.message,
                  cookies: { SESSION_ID: m ? m[1] : "" },
                  cookieDomains: [${Json.encodeToString(server.hostName)}],
                  account: d.account
                };
              }
              return { status: "WAITING", message: "waiting" };
            }
          },
          async getAuthStatus() {
            const vars = env.getUserVariables();
            const headers = vars.SESSION_ID ? { Cookie: "SESSION_ID=" + vars.SESSION_ID } : {};
            const res = await axios.get(BASE + "/api/auth/status", { headers });
            return res.data;
          },
          async logout() {
            return { ok: true };
          },
          async search(query, page, type) {
            if (type === "album") {
              return {
                isEnd: true,
                data: [{
                  id: "alb_multi",
                  title: "Collab Album",
                  artist: "Artist Alpha / Artist Beta",
                  artists: [{ id: "art_1", name: "Artist Alpha" }, { id: "art_2", name: "Artist Beta" }]
                }]
              };
            }
            return {
              isEnd: true,
              data: [{
                id: "track_multi",
                title: "Collab Track",
                artist: "Artist Alpha / Artist Beta",
                artists: [{ id: "art_1", name: "Artist Alpha" }, { id: "art_2", name: "Artist Beta" }],
                duration: 210
              }]
            };
          },
          async getMediaSource(musicItem, quality, options) {
            const tier = (options && options.qualityTier) || quality;
            if (tier === "hires") {
              return {
                url: BASE + "/stream/" + musicItem.id + "?arg2=" + quality + "&tier=" + tier,
                quality: "hires",
                mimeType: "audio/flac",
                bitrateBps: 2822400,
                sampleRateHz: 96000,
                bitDepth: 24
              };
            }
            return {
              url: BASE + "/stream/" + musicItem.id + "?arg2=" + quality + "&tier=" + tier,
              quality: "lossless",
              mimeType: "audio/flac",
              bitrateBps: 999000,
              sampleRateHz: 44100,
              bitDepth: 16
            };
          },
          async getAvailableQualities(musicItem) {
            return ["standard", "high", "lossless", "hires"];
          },
          async getRecommendSheetsByTag(tag, page) {
            return {
              isEnd: true,
              data: [
                { id: "daily_pl_1", title: "Daily Mix One", artist: "Curator", coverImg: BASE + "/art/d1.jpg" },
                { id: "pub_pl_1", title: "Public Mix", artist: "Editor", coverImg: BASE + "/art/p1.jpg" }
              ]
            };
          },
          async getTopLists() {
            return [{
              title: "Charts",
              data: [{ id: "chart_1", title: "Top Hits", coverImg: BASE + "/art/c1.jpg" }]
            }];
          },
          async getMusicSheetInfo(sheet, page) {
            return {
              isEnd: true,
              sheetItem: { id: sheet.id, title: sheet.title, worksNum: 1 },
              musicList: [{ id: "pl_track_1", title: "Playlist Song", artist: "Artist", duration: 180 }]
            };
          },
          async getDailyRecommendSongs() {
            const vars = env.getUserVariables();
            if (!vars.SESSION_ID) {
              throw { code: "AUTH_REQUIRED", message: "Login required for daily reco" };
            }
            return {
              title: "每日推荐",
              subtitle: "根据你的听歌口味更新",
              dateLabel: "2026-12-11",
              data: [
                { id: "daily_s1", title: "Daily One", artist: "Synth A", duration: 200, recommendReason: "根据你常听的电子乐推荐" },
                { id: "daily_s2", title: "Daily Two", artist: "Synth B", duration: 190 }
              ]
            };
          },
          async getDailyRecommendPlaylists() {
            return [
              { id: "daily_pl_1", title: "Daily Mix One", copywriter: "猜你喜欢", coverImg: BASE + "/art/d1.jpg" },
              { id: "daily_pl_2", title: "Daily Mix Two", copywriter: "今日精选", coverImg: BASE + "/art/d2.jpg" }
            ];
          },
          async getPersonalFm() {
            return [{ id: "fm_s1", title: "FM Track", artist: "Radio Artist", duration: 215 }];
          },
          async getUserPlaylists(page) {
            return {
              isEnd: true,
              likedPlaylist: { id: "pl_liked", title: "我喜欢的音乐", worksNum: 42 },
              created: [{ id: "pl_created_1", title: "My Roadtrip", worksNum: 12 }],
              subscribed: [{ id: "pl_sub_1", title: "Chill Collection", artist: "OtherUser", worksNum: 30 }]
            };
          },
          async getUserLikedSongs(page) {
            return {
              isEnd: true,
              data: [{ id: "liked_1", title: "Favorite Track", artist: "Fav Artist", duration: 222 }]
            };
          },
          async getUserLikedSongIds() {
            return { ids: ["liked_1", "liked_2"] };
          },
          async getUserSavedAlbums(page) {
            return {
              isEnd: true,
              data: [{ id: "saved_alb_1", title: "Saved Album", artist: "Alb Artist", worksNum: 10 }]
            };
          },
          async getUserFollowedArtists(page) {
            return {
              isEnd: true,
              data: [{ id: "art_follow_1", name: "Followed Artist", worksNum: 5 }]
            };
          },
          async getUserRecentSongs(limit) {
            return {
              data: [{ id: "recent_1", title: "Recent Track", artist: "Recent Artist", duration: 185 }]
            };
          },
          async setSongLiked(item, liked) {
            return { ok: true, liked: !!liked };
          },
          async checkCollectionSaved(type, item) {
            return { saved: type === "album" && item.id === "saved_alb_1" };
          },
          async setCollectionSaved(type, item, saved) {
            return { ok: true, saved: !!saved };
          },
          async createPlaylist(opts) {
            return { id: "pl_new_1", title: opts.title, description: opts.description, isPrivate: !!opts.isPrivate, worksNum: 0 };
          },
          async deletePlaylist(sheet) {
            return { ok: true };
          },
          async addSongsToPlaylist(sheet, items) {
            return { ok: Array.isArray(items) && items.length > 0 };
          },
          async removeSongsFromPlaylist(sheet, items) {
            return { ok: Array.isArray(items) && items.length > 0 };
          }
        };
    """.trimIndent()
}
