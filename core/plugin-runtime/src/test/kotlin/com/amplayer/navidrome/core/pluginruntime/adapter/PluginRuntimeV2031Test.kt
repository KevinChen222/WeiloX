package com.amplayer.navidrome.core.pluginruntime.adapter

import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.pluginruntime.auth.PluginAuthCoordinator
import com.amplayer.navidrome.core.pluginruntime.cache.PluginSnapshotCacheStore
import com.amplayer.navidrome.core.pluginruntime.http.OkHttpPluginHttpProxy
import com.amplayer.navidrome.core.pluginruntime.manager.DefaultPluginManager
import com.amplayer.navidrome.core.pluginruntime.sandbox.InProcessQuickJsEngine
import com.amplayer.navidrome.core.pluginruntime.security.AesGcmJvmPluginSecretCipher
import com.amplayer.navidrome.core.pluginruntime.security.PluginCookieJarRegistry
import com.amplayer.navidrome.core.pluginruntime.security.PluginEncryptedFileStore
import com.amplayer.navidrome.core.pluginruntime.security.PluginUserVariablesStore
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.source.PluginBackupEntry
import com.amplayer.navidrome.core.source.PluginKind
import com.amplayer.navidrome.core.source.PluginShelfItem
import com.amplayer.navidrome.core.source.PluginUninstallCleanupListener
import com.amplayer.navidrome.core.source.StreamCachePolicy
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.builtins.ListSerializer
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
 * Clean-room tests for v2.0.31 `:core:plugin-runtime` upgrades:
 * - Decoupled URL `cacheControl` vs `audioByteCachePolicy` across MusicFree & LX scripts
 * - Registry v2 -> v3 silent migration unlocking `supportsStreamCache` while preserving auth
 * - End-to-end `PluginSnapshotStorageController` SWR disk snapshots, account isolation, recent
 *   collections, per-source accounting/clear, logout purge, and uninstall cleanup hooks
 * - Home Hero 1..N eyebrow hygiene (zero "每日推荐" prefix on Hero 1..N)
 * - Backup manifest optional `includeLocalScripts` export/restore roundtrip with 0 secrets
 */
class PluginRuntimeV2031Test {

    private lateinit var server: MockWebServer
    private lateinit var filesRootDir: File
    private lateinit var cacheRootDir: File
    private lateinit var cipher: AesGcmJvmPluginSecretCipher
    private lateinit var fileStore: PluginEncryptedFileStore
    private lateinit var cookieRegistry: PluginCookieJarRegistry
    private lateinit var varsStore: PluginUserVariablesStore
    private lateinit var httpProxy: OkHttpPluginHttpProxy
    private lateinit var engine: InProcessQuickJsEngine
    private lateinit var mfAdapter: MusicFreePluginAdapter
    private lateinit var lxAdapter: LxEnhancerAdapter
    private lateinit var authCoordinator: PluginAuthCoordinator
    private lateinit var snapshotStore: PluginSnapshotCacheStore
    private lateinit var manager: DefaultPluginManager
    private val nowMs = AtomicLong(1_765_100_000_000L)

    @Before
    fun setUp() {
        server = MockWebServer()
        server.dispatcher = createDispatcher()
        server.start()

        filesRootDir = Files.createTempDirectory("plugin_v2031_nobackup").toFile()
        cacheRootDir = Files.createTempDirectory("plugin_v2031_cache").toFile()
        cipher = AesGcmJvmPluginSecretCipher()
        fileStore = PluginEncryptedFileStore(filesRootDir, cipher)
        cookieRegistry = PluginCookieJarRegistry(fileStore, clockMs = nowMs::get)
        varsStore = PluginUserVariablesStore(fileStore)
        httpProxy = OkHttpPluginHttpProxy(cookieRegistry, allowLoopbackForTests = true)
        engine = InProcessQuickJsEngine(httpProxy)
        mfAdapter = MusicFreePluginAdapter(engine, clockMs = nowMs::get)
        lxAdapter = LxEnhancerAdapter(engine, clockMs = nowMs::get)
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
    fun `decouples ephemeral URL cacheControl from audioByteCachePolicy across MusicFree and LX enhancers`() =
        runBlocking {
            val baseUrl = server.url("").toString().trimEnd('/')

            // 1. Primary plugin with cacheControl: "no-store" and default audioByteCachePolicy ("allow")
            val primaryScript = """
                module.exports = {
                  platform: "Decoupled Policy Source",
                  version: "1.0.0",
                  cacheControl: "no-store",
                  async getMediaSource(item, quality) {
                    if (item.id === "preview_track") {
                      return { url: "$baseUrl/audio/preview.mp3", isPreview: true, audioByteCachePolicy: "allow" };
                    }
                    if (item.id === "nostore_track") {
                      return { url: "$baseUrl/audio/nostore.mp3", audioByteCachePolicy: "no-store" };
                    }
                    return { url: "$baseUrl/audio/full.flac", quality: "lossless" };
                  }
                };
            """.trimIndent()
            val primaryPreview = manager.previewPluginFromSource(primaryScript).getOrThrow()
            assertEquals(StreamCachePolicy.ALLOW, primaryPreview.defaultAudioByteCachePolicy)
            assertTrue(primaryPreview.capabilities.supportsStreamCache)
            val primary = manager.confirmInstallPlugin(primaryPreview).getOrThrow().plugin

            val fullStream = manager.resolveStream(
                Song(id = "full_track", serverId = primary.serverId, title = "Full", displayArtist = "A"),
                AudioQualityTier.LOSSLESS,
                forceRefresh = true,
            )!!
            assertEquals(StreamCachePolicy.NO_STORE, fullStream.cachePolicy)
            assertEquals(StreamCachePolicy.ALLOW, fullStream.audioByteCachePolicy)
            assertTrue(fullStream.allowAudioByteCache)
            assertTrue(fullStream.allowDiskCache)
            assertFalse(fullStream.allowUrlCache)

            // Preview clip ALWAYS forces NO_STORE on audioByteCachePolicy even if script returned "allow"
            val previewStream = manager.resolveStream(
                Song(id = "preview_track", serverId = primary.serverId, title = "Preview", displayArtist = "A"),
                AudioQualityTier.HIGH,
                forceRefresh = true,
            )!!
            assertTrue(previewStream.isPreview)
            assertEquals(StreamCachePolicy.NO_STORE, previewStream.audioByteCachePolicy)
            assertFalse(previewStream.allowDiskCache)

            // Per-track audioByteCachePolicy: "no-store" overrides module default
            val noStoreTrack = manager.resolveStream(
                Song(id = "nostore_track", serverId = primary.serverId, title = "NoStore", displayArtist = "A"),
                AudioQualityTier.HIGH,
                forceRefresh = true,
            )!!
            assertFalse(noStoreTrack.isPreview)
            assertEquals(StreamCachePolicy.NO_STORE, noStoreTrack.audioByteCachePolicy)
            assertFalse(noStoreTrack.allowDiskCache)

            // 2. Primary plugin explicitly opting out via module.exports.audioByteCachePolicy = "no-store"
            val optOutScript = """
                module.exports = {
                  platform: "Strict NoByteCache Source",
                  version: "1.0.0",
                  cacheControl: "no-store",
                  audioByteCachePolicy: "no-store",
                  async getMediaSource(item) {
                    return { url: "$baseUrl/audio/strict.mp3" };
                  }
                };
            """.trimIndent()
            val optOutPreview = manager.previewPluginFromSource(optOutScript).getOrThrow()
            assertEquals(StreamCachePolicy.NO_STORE, optOutPreview.defaultAudioByteCachePolicy)
            assertFalse(optOutPreview.capabilities.supportsStreamCache)
            val optOutPlugin = manager.confirmInstallPlugin(optOutPreview).getOrThrow().plugin
            val optOutStream = manager.resolveStream(
                Song(id = "strict_1", serverId = optOutPlugin.serverId, title = "Strict", displayArtist = "A"),
                AudioQualityTier.HIGH,
                forceRefresh = true,
            )!!
            assertEquals(StreamCachePolicy.NO_STORE, optOutStream.audioByteCachePolicy)
            assertFalse(optOutStream.allowDiskCache)

            // 3. LX enhancer returns plain URL -> audioByteCachePolicy = ALLOW, object with no-store -> NO_STORE
            val lxScript = """
                /*!
                 * @name Policy LX Enhancer
                 * @version 1.0.0
                 */
                const { EVENT_NAMES, on, send } = globalThis.lx;
                on(EVENT_NAMES.request, ({ info }) => {
                  const id = info.musicInfo.id;
                  if (id === "lx_plain") return Promise.resolve("$baseUrl/lx/plain.flac");
                  if (id === "lx_nostore") return Promise.resolve({ url: "$baseUrl/lx/ns.flac", audioByteCachePolicy: "no-store" });
                  if (id === "lx_preview") return Promise.resolve({ url: "$baseUrl/lx/prev.mp3", isPreview: true, audioByteCachePolicy: "allow" });
                  return Promise.reject(new Error("decline"));
                });
                send(EVENT_NAMES.inited, {
                  status: true,
                  sources: { syn: { name: "Syn", type: "music", actions: ["musicUrl"], qualitys: ["320k", "flac"] } }
                });
            """.trimIndent()
            val lxPlugin = manager.confirmInstallPlugin(manager.previewPluginFromSource(lxScript).getOrThrow()).getOrThrow().plugin
            assertEquals(StreamCachePolicy.ALLOW, lxPlugin.defaultAudioByteCachePolicy)
            manager.attachEnhancer(primary.pluginId, lxPlugin.pluginId).getOrThrow()

            val lxPlain = manager.resolveStream(
                Song(id = "lx_plain", serverId = primary.serverId, title = "LX Plain", displayArtist = "A", sourcePayloadJson = """{"lxSource":"syn"}"""),
                AudioQualityTier.LOSSLESS,
                forceRefresh = true,
            )!!
            assertEquals(StreamCachePolicy.NO_STORE, lxPlain.cachePolicy)
            assertEquals(StreamCachePolicy.ALLOW, lxPlain.audioByteCachePolicy)
            assertTrue(lxPlain.allowDiskCache)

            val lxNoStore = manager.resolveStream(
                Song(id = "lx_nostore", serverId = primary.serverId, title = "LX NS", displayArtist = "A", sourcePayloadJson = """{"lxSource":"syn"}"""),
                AudioQualityTier.LOSSLESS,
                forceRefresh = true,
            )!!
            assertEquals(StreamCachePolicy.NO_STORE, lxNoStore.audioByteCachePolicy)
            assertFalse(lxNoStore.allowDiskCache)

            val lxPreview = manager.resolveStream(
                Song(id = "lx_preview", serverId = primary.serverId, title = "LX Prev", displayArtist = "A", sourcePayloadJson = """{"lxSource":"syn"}"""),
                AudioQualityTier.HIGH,
                forceRefresh = true,
            )!!
            assertTrue(lxPreview.isPreview)
            assertEquals(StreamCachePolicy.NO_STORE, lxPreview.audioByteCachePolicy)
            assertFalse(lxPreview.allowDiskCache)
        }

    @Test
    fun `registry v2 to v3 silent migration unlocks supportsStreamCache for cacheControl no-store plugins while keeping auth`() =
        runBlocking {
            val baseUrl = server.url("").toString().trimEnd('/')
            val script = buildLocalRichPluginScript(baseUrl, platform = "Migrated Source")
            val installed = manager.confirmInstallPlugin(
                manager.previewPluginFromSource(script).getOrThrow(),
            ).getOrThrow().plugin

            manager.saveUserVariables(installed.pluginId, mapOf("SESSION_ID" to "acct_one")).getOrThrow()
            assertTrue(manager.installedPlugins.value.single().authState.loggedIn)

            // Simulate v2.0.30 registry.json (version 2) where cacheControl:"no-store" wrote supportsStreamCache:false.
            val legacyV2Registry = """
                {
                  "version": 2,
                  "plugins": [
                    {
                      "pluginId": ${Json.encodeToString(installed.pluginId)},
                      "name": "Migrated Source",
                      "version": "1.0.0",
                      "kind": "PRIMARY",
                      "enabled": true,
                      "capabilities": {
                        "playbackBackendMode": "MEDIA3_URL",
                        "supportsDownload": true,
                        "supportsStreamCache": false,
                        "supportsPreload": true,
                        "supportsHomeFeed": true,
                        "supportsUserAuth": true
                      },
                      "installedAtEpochMs": 1000,
                      "updatedAtEpochMs": 1000
                    }
                  ]
                }
            """.trimIndent()
            fileStore.writePlainText("registry.json", legacyV2Registry)

            val freshManager = DefaultPluginManager(
                fileStore = fileStore,
                jsEngine = engine,
                httpProxy = httpProxy,
                musicFreeAdapter = mfAdapter,
                lxEnhancerAdapter = lxAdapter,
                authCoordinator = authCoordinator,
                snapshotCacheStore = snapshotStore,
                clockMs = nowMs::get,
            )
            freshManager.awaitRegistryMigration()

            val migrated = freshManager.installedPlugins.value.single()
            assertTrue("Expected supportsStreamCache unlocked on v2 -> v3 migration", migrated.capabilities.supportsStreamCache)
            assertEquals(StreamCachePolicy.ALLOW, migrated.defaultAudioByteCachePolicy)
            assertTrue("Auth state must stay logged in", migrated.authState.loggedIn)
            assertEquals("acct_one", varsStore.getVariables(installed.pluginId)["SESSION_ID"])
            assertTrue(fileStore.readPlainText("registry.json").orEmpty().contains("\"version\":5"))
        }

    @Test
    fun `home feed Hero 1 to N has zero daily-reco eyebrow, snapshots isolate by account, and logout or uninstall purges snapshots`() =
        runBlocking {
            val baseUrl = server.url("").toString().trimEnd('/')
            val pluginA = manager.confirmInstallPlugin(
                manager.previewPluginFromSource(buildLocalRichPluginScript(baseUrl, platform = "Alpha Source")).getOrThrow(),
            ).getOrThrow().plugin
            val pluginB = manager.confirmInstallPlugin(
                manager.previewPluginFromSource(buildLocalRichPluginScript(baseUrl, platform = "Beta Source")).getOrThrow(),
            ).getOrThrow().plugin

            // Log in as User One on Alpha
            manager.saveUserVariables(pluginA.pluginId, mapOf("SESSION_ID" to "acct_one")).getOrThrow()
            manager.saveUserVariables(pluginB.pluginId, mapOf("SESSION_ID" to "acct_one")).getOrThrow()

            // Load Home feed -> verifies ZERO "每日推荐" eyebrow on Hero 1..N + auto-saves snapshot
            val feedA = manager.loadHomeFeed(pluginA.serverId).getOrThrow()
            assertTrue(feedA.heroItems.isNotEmpty())
            assertNull("Hero card from dailyRecommendPlaylists must not carry '每日推荐' eyebrow", feedA.heroItems[0].eyebrow)
            assertTrue(feedA.heroItems.none { it.eyebrow?.contains("每日推荐") == true })

            // Load Daily Reco + User Library -> auto-saves snapshots
            manager.getDailyRecommendSongs(pluginA.serverId).getOrThrow()
            manager.getUserPlaylists(pluginA.serverId, page = 1).getOrThrow()
            manager.getUserSavedAlbums(pluginA.serverId, page = 1).getOrThrow()
            manager.getUserFollowedArtists(pluginA.serverId, page = 1).getOrThrow()
            manager.getUserLikedSongs(pluginA.serverId, page = 1).getOrThrow()
            manager.loadHomeFeed(pluginB.serverId).getOrThrow()

            // Record recently played album & playlist on Alpha
            val recentAlbum = Album(id = "rec_alb_1", serverId = pluginA.serverId, title = "Recent LP", displayArtist = "Synth")
            val recentPlaylist = Playlist(id = "rec_pl_1", serverId = pluginA.serverId, name = "Recent Mix")
            manager.recordRecentlyPlayedItem(pluginA.serverId, PluginShelfItem.AlbumItem(recentAlbum))
            manager.recordRecentlyPlayedItem(pluginA.serverId, PluginShelfItem.PlaylistItem(recentPlaylist))

            // Verify snapshots hydrate via PluginSnapshotStorageController
            assertNotNull(manager.loadHomeFeedSnapshot(pluginA.serverId))
            assertNotNull(manager.loadDailyRecommendSongsSnapshot(pluginA.serverId))
            assertNotNull(manager.loadUserPlaylistsSnapshot(pluginA.serverId))
            assertNotNull(manager.loadUserSavedAlbumsSnapshot(pluginA.serverId))
            assertNotNull(manager.loadUserFollowedArtistsSnapshot(pluginA.serverId))
            assertNotNull(manager.loadUserLikedSongsSnapshot(pluginA.serverId))
            val recents = manager.loadRecentlyPlayedItems(pluginA.serverId)
            assertNotNull(recents)
            assertEquals(2, recents!!.data.size)
            assertEquals("rec_pl_1", (recents.data[0] as PluginShelfItem.PlaylistItem).playlist.id)
            assertEquals("rec_alb_1", (recents.data[1] as PluginShelfItem.AlbumItem).album.id)

            // Per-source usage reports both plugins cleanly
            val usage = manager.getSnapshotCacheUsageByServer()
            assertTrue((usage[pluginA.serverId] ?: 0L) > 0L)
            assertTrue((usage[pluginB.serverId] ?: 0L) > 0L)

            // Account switch on Alpha (User One -> User Two) immediately isolates snapshots!
            manager.saveUserVariables(pluginA.pluginId, mapOf("SESSION_ID" to "acct_two")).getOrThrow()
            assertNull("Switching accounts must not leak previous account Home snapshot", manager.loadHomeFeedSnapshot(pluginA.serverId))
            assertNull("Switching accounts must not leak previous account recent items", manager.loadRecentlyPlayedItems(pluginA.serverId))

            // Save snapshot for User Two, then logout -> auto-purges ALL Alpha snapshots
            manager.loadHomeFeed(pluginA.serverId).getOrThrow()
            assertNotNull(manager.loadHomeFeedSnapshot(pluginA.serverId))
            manager.logoutPlugin(pluginA.pluginId).getOrThrow()
            assertNull(manager.loadHomeFeedSnapshot(pluginA.serverId))
            assertFalse("Logout must purge Alpha snapshot disk footprint", manager.getSnapshotCacheUsageByServer().containsKey(pluginA.serverId))
            assertTrue("Beta snapshots must remain untouched by Alpha logout", manager.getSnapshotCacheUsageByServer().containsKey(pluginB.serverId))

            // Uninstall Beta -> auto-purges Beta snapshots AND notifies PluginUninstallCleanupListener
            val notifiedUninstalled = CopyOnWriteArrayList<Pair<String, ServerId>>()
            val listener = PluginUninstallCleanupListener { pluginId, serverId ->
                notifiedUninstalled.add(pluginId to serverId)
            }
            manager.registerPluginUninstallCleanupListener(listener)
            manager.uninstallPlugin(pluginB.pluginId).getOrThrow()

            assertFalse(manager.getSnapshotCacheUsageByServer().containsKey(pluginB.serverId))
            assertEquals(listOf(pluginB.pluginId to pluginB.serverId), notifiedUninstalled)
        }

    @Test
    fun `backup manifest includeLocalScripts roundtrips local primary and LX scripts cleanly with zero secrets`() =
        runBlocking {
            val baseUrl = server.url("").toString().trimEnd('/')

            // 1. Install a remote URL plugin
            val remotePlugin = manager.confirmInstallPlugin(
                manager.previewPluginFromUrl("$baseUrl/plugins/remote-source.js").getOrThrow(),
            ).getOrThrow().plugin

            // 2. Install a local-only primary plugin (srcUrl = null) and disable it to verify enabled state roundtrip
            val localPrimaryScript = buildLocalRichPluginScript(baseUrl, platform = "Local Custom Source")
            val localPrimary = manager.confirmInstallPlugin(
                manager.previewPluginFromSource(localPrimaryScript, srcUrl = null).getOrThrow(),
            ).getOrThrow().plugin

            // 3. Install a local-only LX enhancer and attach it to localPrimary
            val localLxScript = """
                /*!
                 * @name Local HQ Enhancer
                 * @version 2.1.0
                 */
                const { EVENT_NAMES, on, send } = globalThis.lx;
                on(EVENT_NAMES.request, () => Promise.resolve("$baseUrl/lx/local.flac"));
                send(EVENT_NAMES.inited, {
                  status: true,
                  sources: { syn: { name: "Syn", type: "music", actions: ["musicUrl"], qualitys: ["flac"] } }
                });
            """.trimIndent()
            val localLx = manager.confirmInstallPlugin(
                manager.previewPluginFromSource(localLxScript, srcUrl = null).getOrThrow(),
            ).getOrThrow().plugin
            manager.attachEnhancer(localPrimary.pluginId, localLx.pluginId).getOrThrow()

            // Store real secrets (cookies + userVariables) on localPrimary -> MUST NEVER appear in backup!
            manager.submitWebAuthCookies(
                pluginId = localPrimary.pluginId,
                cookiesByDomain = mapOf(server.hostName to mapOf("SESSION_ID" to "acct_one", "TOP_SECRET_COOKIE" to "cookie_secret_val")),
                rawCookieHeader = "SESSION_ID=acct_one; TOP_SECRET_COOKIE=cookie_secret_val",
            ).getOrThrow()
            manager.saveUserVariables(localPrimary.pluginId, mapOf("SESSION_ID" to "acct_one", "API_SECRET" to "var_secret_val")).getOrThrow()
            manager.setPluginEnabled(localPrimary.pluginId, enabled = false).getOrThrow()

            // Default export (includeLocalScripts = false) omits ALL localScriptSource fields
            val defaultManifest = manager.exportBackupManifest(includeLocalScripts = false)
            assertEquals(3, defaultManifest.size)
            assertTrue(defaultManifest.all { it.localScriptSource == null })

            // Opt-in export (includeLocalScripts = true) includes ONLY scripts without srcUrl, still ZERO secrets!
            val withScriptsManifest = manager.exportBackupManifest(includeLocalScripts = true)
            assertEquals(3, withScriptsManifest.size)
            val remoteEntry = withScriptsManifest.single { it.pluginId == remotePlugin.pluginId }
            val localPrimaryEntry = withScriptsManifest.single { it.pluginId == localPrimary.pluginId }
            val localLxEntry = withScriptsManifest.single { it.pluginId == localLx.pluginId }
            assertNull("URL plugin must not embed localScriptSource", remoteEntry.localScriptSource)
            assertNotNull("Local primary must embed localScriptSource", localPrimaryEntry.localScriptSource)
            assertNotNull("Local LX enhancer must embed localScriptSource", localLxEntry.localScriptSource)

            val encodedBackup = Json.encodeToString(ListSerializer(PluginBackupEntry.serializer()), withScriptsManifest)
            assertFalse("Backup must never export cookies", encodedBackup.contains("cookie_secret_val"))
            assertFalse("Backup must never export userVariables", encodedBackup.contains("var_secret_val"))
            assertFalse("Backup must never export session token", encodedBackup.contains("acct_one"))

            // Restore onto a completely fresh storage directory (simulating new device!)
            val restoreFilesDir = Files.createTempDirectory("plugin_v2031_restore_files").toFile()
            val restoreCacheDir = Files.createTempDirectory("plugin_v2031_restore_cache").toFile()
            try {
                val restoreFileStore = PluginEncryptedFileStore(restoreFilesDir, cipher)
                val restoreCookies = PluginCookieJarRegistry(restoreFileStore)
                val restoreVars = PluginUserVariablesStore(restoreFileStore)
                val restoreHttp = OkHttpPluginHttpProxy(restoreCookies, allowLoopbackForTests = true)
                val restoreEngine = InProcessQuickJsEngine(restoreHttp)
                try {
                    val restoreMf = MusicFreePluginAdapter(restoreEngine)
                    val restoreLx = LxEnhancerAdapter(restoreEngine)
                    val restoreAuth = PluginAuthCoordinator(restoreMf, restoreFileStore, restoreCookies, restoreVars)
                    val restoreManager = DefaultPluginManager(
                        fileStore = restoreFileStore,
                        jsEngine = restoreEngine,
                        httpProxy = restoreHttp,
                        musicFreeAdapter = restoreMf,
                        lxEnhancerAdapter = restoreLx,
                        authCoordinator = restoreAuth,
                        snapshotCacheStore = PluginSnapshotCacheStore(File(restoreCacheDir, "plugin_snapshots")),
                    )

                    val decodedEntries = Json.decodeFromString(
                        ListSerializer(PluginBackupEntry.serializer()),
                        encodedBackup,
                    )
                    val restoredCount = restoreManager.restoreBackupManifest(decodedEntries).getOrThrow()
                    assertEquals(3, restoredCount)

                    val restoredPlugins = restoreManager.installedPlugins.value.associateBy { it.pluginId }
                    assertEquals(setOf(remotePlugin.pluginId, localPrimary.pluginId, localLx.pluginId), restoredPlugins.keys)

                    val restoredLocalPrimary = restoredPlugins.getValue(localPrimary.pluginId)
                    assertEquals(PluginKind.PRIMARY, restoredLocalPrimary.kind)
                    assertFalse("Disabled flag must roundtrip cleanly", restoredLocalPrimary.enabled)
                    assertEquals(localLx.pluginId, restoredLocalPrimary.attachedEnhancerId)
                    assertFalse("Restored plugin must start logged out with zero imported secrets", restoredLocalPrimary.authState.loggedIn)
                    assertTrue(restoreManager.getUserVariables(localPrimary.pluginId).isEmpty())
                } finally {
                    restoreEngine.close()
                }
            } finally {
                restoreFilesDir.deleteRecursively()
                restoreCacheDir.deleteRecursively()
            }
        }

    private fun createDispatcher(): Dispatcher = object : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse {
            val baseUrl = server.url("").toString().trimEnd('/')
            val path = request.path.orEmpty()
            return when {
                path == "/plugins/remote-source.js" -> MockResponse().setBody(
                    buildLocalRichPluginScript(baseUrl, platform = "Remote URL Source"),
                )
                path == "/api/auth/status" -> {
                    val cookie = request.getHeader("Cookie").orEmpty()
                    when {
                        cookie.contains("SESSION_ID=acct_one") -> MockResponse().setBody(
                            """{"loggedIn":true,"account":{"id":"u_one","nickname":"AccountOne"}}""",
                        )
                        cookie.contains("SESSION_ID=acct_two") -> MockResponse().setBody(
                            """{"loggedIn":true,"account":{"id":"u_two","nickname":"AccountTwo"}}""",
                        )
                        else -> MockResponse().setBody("""{"loggedIn":false,"account":null}""")
                    }
                }
                else -> MockResponse().setResponseCode(404)
            }
        }
    }

    private fun buildLocalRichPluginScript(baseUrl: String, platform: String): String = """
        const axios = require('axios');
        const BASE = ${Json.encodeToString(baseUrl)};

        module.exports = {
          platform: ${Json.encodeToString(platform)},
          author: "TestSuite",
          version: "1.0.0",
          cacheControl: "no-store",
          supportedSearchType: ["music", "album", "sheet"],
          userVariables: [
            { key: "SESSION_ID", name: "Session ID", secret: true },
            { key: "API_SECRET", name: "API Secret", secret: true }
          ],
          webAuth: {
            loginUrl: BASE + "/login",
            cookieDomains: [${Json.encodeToString(server.hostName)}],
            requiredCookies: ["SESSION_ID"],
            captureCookies: ["SESSION_ID"]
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
          async getMediaSource(item) {
            return { url: BASE + "/stream/" + item.id + ".flac", quality: "lossless" };
          },
          async getDailyRecommendPlaylists() {
            return [
              { id: "dp_1", title: "Clean Playlist One", copywriter: "Curator A", coverImg: BASE + "/art/dp1.jpg" },
              { id: "dp_2", title: "Clean Playlist Two", artist: "Curator B", coverImg: BASE + "/art/dp2.jpg" }
            ];
          },
          async getRecommendSheetsByTag() {
            return {
              isEnd: true,
              data: [
                { id: "pub_1", title: "Public Sheet", artist: "Editor", coverImg: BASE + "/art/pub1.jpg" }
              ]
            };
          },
          async getDailyRecommendSongs() {
            return {
              title: "每日推荐",
              dateLabel: "2026-12-11",
              data: [
                { id: "ds_1", title: "Daily Track", artist: "Artist A", duration: 200, recommendReason: "常听电子" }
              ]
            };
          },
          async getUserPlaylists(page) {
            return {
              isEnd: true,
              likedPlaylist: { id: "pl_like", title: "我喜欢的音乐", worksNum: 5 },
              created: [{ id: "pl_c1", title: "My Mix", worksNum: 8 }],
              subscribed: [{ id: "pl_s1", title: "Subbed Mix", worksNum: 12 }]
            };
          },
          async getUserSavedAlbums(page) {
            return { isEnd: true, data: [{ id: "alb_1", title: "Saved Album", artist: "Artist A", worksNum: 9 }] };
          },
          async getUserFollowedArtists(page) {
            return { isEnd: true, data: [{ id: "art_1", name: "Followed Artist", worksNum: 4 }] };
          },
          async getUserLikedSongs(page) {
            return { isEnd: true, data: [{ id: "ls_1", title: "Liked Song", artist: "Artist A", duration: 210 }] };
          }
        };
    """.trimIndent()
}
