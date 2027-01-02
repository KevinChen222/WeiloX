package com.amplayer.navidrome.core.pluginruntime.manager

import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.pluginruntime.adapter.LxEnhancerAdapter
import com.amplayer.navidrome.core.pluginruntime.adapter.MusicFreePluginAdapter
import com.amplayer.navidrome.core.pluginruntime.auth.PluginAuthCoordinator
import com.amplayer.navidrome.core.pluginruntime.cache.PluginSnapshotCacheStore
import com.amplayer.navidrome.core.pluginruntime.http.OkHttpPluginHttpProxy
import com.amplayer.navidrome.core.pluginruntime.sandbox.InProcessQuickJsEngine
import com.amplayer.navidrome.core.pluginruntime.security.AesGcmJvmPluginSecretCipher
import com.amplayer.navidrome.core.pluginruntime.security.PluginCookieJarRegistry
import com.amplayer.navidrome.core.pluginruntime.security.PluginEncryptedFileStore
import com.amplayer.navidrome.core.pluginruntime.security.PluginEncryptedStorage
import com.amplayer.navidrome.core.pluginruntime.security.PluginUserVariablesStore
import com.amplayer.navidrome.core.source.EpisodeResumeProgress
import com.amplayer.navidrome.core.source.PluginHomeShelfFeed
import com.amplayer.navidrome.core.source.PluginQrStatus
import com.amplayer.navidrome.core.source.PluginShelfItem
import com.amplayer.navidrome.core.source.PluginWebAuthSessionMetadata
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicLong
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class PluginPersistentStateLifecycleTest {

    private lateinit var tempDir: File
    private lateinit var filesRootDir: File
    private lateinit var cacheDir: File
    private lateinit var persistentStateDir: File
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
    private val nowMs = AtomicLong(1_785_000_000_000L)

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("plugin_persistent_lifecycle_").toFile()
        filesRootDir = File(tempDir, "encrypted_files")
        cacheDir = File(tempDir, "cache/${PluginSnapshotCacheStore.SNAPSHOT_DIR_NAME}")
        persistentStateDir = File(tempDir, "files/${PluginSnapshotCacheStore.PERSISTENT_STATE_DIR_NAME}")

        fileStore = PluginEncryptedFileStore(rootDir = filesRootDir, cipher = AesGcmJvmPluginSecretCipher())
        cookieRegistry = PluginCookieJarRegistry(fileStore)
        varsStore = PluginUserVariablesStore(fileStore)
        encryptedStorage = PluginEncryptedStorage(fileStore)
        httpProxy = OkHttpPluginHttpProxy(cookieRegistry, allowLoopbackForTests = true)
        engine = InProcessQuickJsEngine(httpProxy = httpProxy)
        mfAdapter = MusicFreePluginAdapter(jsEngine = engine, encryptedStorage = encryptedStorage, hostVersionProvider = { "2.0.96" })
        lxAdapter = LxEnhancerAdapter(jsEngine = engine, encryptedStorage = encryptedStorage)
        authCoordinator = PluginAuthCoordinator(
            adapter = mfAdapter,
            fileStore = fileStore,
            cookieJarRegistry = cookieRegistry,
            userVariablesStore = varsStore,
            clockMs = nowMs::get,
        )
        snapshotStore = PluginSnapshotCacheStore(
            rootDir = cacheDir,
            persistentRootDir = persistentStateDir,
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
        tempDir.deleteRecursively()
    }

    @Test
    fun `upgrade saveUserVariables webAuth logout and clearSnapshotCache preserve persistent user state while uninstall purges it`() =
        runBlocking {
            val v1Script = buildAuthLifecycleScript(version = "1.0.0")
            val installed = manager.confirmInstallPlugin(
                manager.previewPluginFromSource(v1Script).getOrThrow(),
            ).getOrThrow().plugin
            val pluginId = installed.pluginId
            val serverId = installed.serverId

            // 1. Login as Account A via saveUserVariables
            manager.saveUserVariables(pluginId, mapOf("SESSION_ID" to "acct_a")).getOrThrow()
            val homeFeed = PluginHomeShelfFeed(
                dailyRecommendPlaylists = persistentListOf(Playlist(id = "pl_home", serverId = serverId, name = "Home")),
            )
            manager.saveHomeFeedSnapshot(serverId, homeFeed)
            manager.recordRecentlyPlayedItem(
                serverId,
                PluginShelfItem.AlbumItem(Album(id = "alb_a", serverId = serverId, title = "Album A", displayArtist = "Artist")),
            )
            manager.saveEpisodeResumeProgress(
                serverId,
                EpisodeResumeProgress(episodeId = "ep_a", podcastId = "pod_a", positionMs = 42_000L, durationMs = 120_000L, updatedAtMs = 100L),
            )

            // 2. Settings clearSnapshotCache clears volatile home feed but preserves persistent state
            manager.clearSnapshotCache(serverId)
            assertNull(manager.loadHomeFeedSnapshot(serverId))
            assertEquals(1, manager.loadRecentlyPlayedItems(serverId)!!.data.size)
            assertEquals(42_000L, manager.loadEpisodeResumeMap(serverId)["ep_a"]?.positionMs)

            // 3. Plugin upgrade (replacedExisting = true) clears volatile cache but preserves persistent state
            manager.saveHomeFeedSnapshot(serverId, homeFeed)
            val upgraded = manager.confirmInstallPlugin(
                manager.previewPluginFromSource(buildAuthLifecycleScript(version = "1.1.0")).getOrThrow(),
            ).getOrThrow()
            assertTrue(upgraded.replacedExisting)
            assertNull("Upgrade must clear volatile home feed", manager.loadHomeFeedSnapshot(serverId))
            assertEquals(
                listOf("alb_a"),
                manager.loadRecentlyPlayedItems(serverId)!!.data.filterIsInstance<PluginShelfItem.AlbumItem>().map { it.album.id },
            )
            assertEquals(42_000L, manager.loadEpisodeResumeMap(serverId)["ep_a"]?.positionMs)

            // 4. saveUserVariables & submitWebAuthCookies clear volatile cache but preserve persistent state
            manager.saveHomeFeedSnapshot(serverId, homeFeed)
            manager.saveUserVariables(pluginId, mapOf("SESSION_ID" to "acct_a", "EXTRA" to "1")).getOrThrow()
            assertNull(manager.loadHomeFeedSnapshot(serverId))
            assertEquals(1, manager.loadRecentlyPlayedItems(serverId)!!.data.size)

            manager.saveHomeFeedSnapshot(serverId, homeFeed)
            manager.submitWebAuthCookies(
                pluginId = pluginId,
                cookiesByDomain = mapOf("music.example" to mapOf("SESSION_ID" to "acct_a")),
                rawCookieHeader = "SESSION_ID=acct_a",
                sessionMetadata = PluginWebAuthSessionMetadata(userAgent = "CustomUA/1.0"),
            ).getOrThrow()
            assertNull(manager.loadHomeFeedSnapshot(serverId))
            assertEquals(1, manager.loadRecentlyPlayedItems(serverId)!!.data.size)

            // 5. Logout clears volatile cache + blocks guest bleed into Account B, while preserving Account A's disk history for re-login!
            manager.saveHomeFeedSnapshot(serverId, homeFeed)
            manager.logoutPlugin(pluginId).getOrThrow()
            assertNull(manager.loadHomeFeedSnapshot(serverId))
            assertFalse("Cache usage must be 0 after logout", manager.getSnapshotCacheUsageByServer().containsKey(serverId))

            // Play something as guest after explicit logout
            manager.recordRecentlyPlayedItem(
                serverId,
                PluginShelfItem.AlbumItem(Album(id = "alb_guest_after_logout", serverId = serverId, title = "Guest", displayArtist = "G")),
            )

            // Login as Account B -> must NOT see Account A OR post-logout guest item!
            manager.saveUserVariables(pluginId, mapOf("SESSION_ID" to "acct_b")).getOrThrow()
            assertNull("Account B must not inherit post-logout guest item", manager.loadRecentlyPlayedItems(serverId))
            assertTrue("Account B must not see Account A episode resume", manager.loadEpisodeResumeMap(serverId).isEmpty())

            // Re-login as Account A -> restores Account A's persisted history cleanly without guest bleed!
            manager.saveUserVariables(pluginId, mapOf("SESSION_ID" to "acct_a")).getOrThrow()
            assertEquals(
                listOf("alb_a"),
                manager.loadRecentlyPlayedItems(serverId)!!.data.filterIsInstance<PluginShelfItem.AlbumItem>().map { it.album.id },
            )
            assertEquals(42_000L, manager.loadEpisodeResumeMap(serverId)["ep_a"]?.positionMs)

            // 6. Full uninstall purges BOTH volatile caches AND persistent user state!
            manager.uninstallPlugin(pluginId).getOrThrow()
            assertFalse("Uninstall must delete persistent user state directory", File(persistentStateDir, pluginId).exists())
            assertFalse("Uninstall must delete volatile cache directory", File(cacheDir, pluginId).exists())
        }

    @Test
    fun `pollQrLogin immediately resolves stable account id via getAuthStatus and migrates legacy nickname bucket safely`() =
        runBlocking {
            val installed = manager.confirmInstallPlugin(
                manager.previewPluginFromSource(buildQrAndTransientAuthScript()).getOrThrow(),
            ).getOrThrow().plugin
            val pluginId = installed.pluginId
            val serverId = installed.serverId

            // Pre-seed legacy nickname-only bucket (simulating history recorded before account.id existed).
            val nicknameScope = PluginSnapshotCacheStore.accountScopeKey(loggedIn = true, accountId = "Alice")
            snapshotStore.recordRecentAlbum(
                pluginId,
                nicknameScope,
                Album(id = "alb_from_nick", serverId = serverId, title = "From Nickname Bucket", displayArtist = "A"),
            )
            snapshotStore.saveEpisodeResumeProgress(
                pluginId,
                nicknameScope,
                EpisodeResumeProgress(episodeId = "ep_from_nick", podcastId = "pod_1", positionMs = 77_000L, durationMs = 200_000L, updatedAtMs = 500L),
            )

            // pollQrLogin returns AUTHORIZED with top-level nickname only (no id); coordinator must follow up with getAuthStatus() to resolve id="uid_42"!
            val pollResult = manager.pollQrLogin(pluginId, "qr_key_ok").getOrThrow()
            assertEquals(PluginQrStatus.AUTHORIZED, pollResult.status)
            assertEquals("uid_42", pollResult.account?.id)
            assertEquals("Alice", pollResult.account?.nickname)
            assertEquals("uid_42", authCoordinator.loadPersistedAuthState(pluginId).account?.id)

            // Reading recent items & episode resume on the uid_42 scope migrates the nickname bucket seamlessly!
            val recents = manager.loadRecentlyPlayedItems(serverId)
            assertNotNull(recents)
            assertEquals(
                listOf("alb_from_nick"),
                recents!!.data.filterIsInstance<PluginShelfItem.AlbumItem>().map { it.album.id },
            )
            assertEquals(77_000L, manager.loadEpisodeResumeMap(serverId)["ep_from_nick"]?.positionMs)
            assertTrue("Legacy nickname bucket must be consumed after migration", snapshotStore.loadRecentCollections(pluginId, nicknameScope).isEmpty())

            // Concrete Account A (uid_42, Alice) -> Concrete Account B (uid_99, Alice with SAME nickname!) MUST stay strictly isolated!
            val pollB = manager.pollQrLogin(pluginId, "qr_key_acct_b").getOrThrow()
            assertEquals("uid_99", pollB.account?.id)
            assertEquals("Alice", pollB.account?.nickname)
            assertNull("Account B with same nickname must NOT inherit Account A recent items", manager.loadRecentlyPlayedItems(serverId))
            assertTrue("Account B with same nickname must NOT inherit Account A episode resume", manager.loadEpisodeResumeMap(serverId).isEmpty())
        }

    @Test
    fun `pollQrLogin falls back gracefully to poll account when getAuthStatus fails transiently`() = runBlocking {
        val installed = manager.confirmInstallPlugin(
            manager.previewPluginFromSource(buildQrAndTransientAuthScript()).getOrThrow(),
        ).getOrThrow().plugin
        val pluginId = installed.pluginId

        // qr_key_status_fail sets token="status_fail" so getAuthStatus() returns loggedIn=false right after QR scan.
        val pollResult = manager.pollQrLogin(pluginId, "qr_key_status_fail").getOrThrow()
        assertEquals(PluginQrStatus.AUTHORIZED, pollResult.status)
        assertNull(pollResult.account?.id)
        assertEquals("FallbackNick", pollResult.account?.nickname)
        val persisted = authCoordinator.loadPersistedAuthState(pluginId)
        assertTrue("User must remain logged in using poll account fallback", persisted.loggedIn)
        assertEquals("FallbackNick", persisted.account?.nickname)
    }

    @Test
    fun `transient getAuthStatus loggedIn=false does not permanently poison provisional adoption or erase Account A history on recovery`() =
        runBlocking {
            val installed = manager.confirmInstallPlugin(
                manager.previewPluginFromSource(buildQrAndTransientAuthScript()).getOrThrow(),
            ).getOrThrow().plugin
            val pluginId = installed.pluginId
            val serverId = installed.serverId

            // Login as uid_42 and record persistent history
            manager.pollQrLogin(pluginId, "qr_key_ok").getOrThrow()
            nowMs.set(1_000L)
            manager.recordRecentlyPlayedItem(
                serverId,
                PluginShelfItem.AlbumItem(Album(id = "alb_u42", serverId = serverId, title = "U42", displayArtist = "A")),
            )

            // Simulate transient getAuthStatus() -> { loggedIn: false } (NOT explicit logoutPlugin!)
            varsStore.mergeVariables(pluginId, mapOf("TOKEN" to "transient_drop"))
            val dropped = manager.refreshAuthStatus(pluginId).getOrThrow()
            assertFalse(dropped.loggedIn)

            // Play something during the brief transient guest drop
            nowMs.set(2_000L)
            manager.recordRecentlyPlayedItem(
                serverId,
                PluginShelfItem.AlbumItem(Album(id = "alb_during_drop", serverId = serverId, title = "During Drop", displayArtist = "A")),
            )

            // Auth recovers back to uid_42 -> history re-hydrates from filesDir AND provisional adoption was NOT poisoned!
            varsStore.mergeVariables(pluginId, mapOf("TOKEN" to "uid_42"))
            val recovered = manager.refreshAuthStatus(pluginId).getOrThrow()
            assertTrue(recovered.loggedIn)
            assertEquals("uid_42", recovered.account?.id)

            val loaded = manager.loadRecentlyPlayedItems(serverId)
            assertNotNull(loaded)
            assertEquals(
                listOf("alb_during_drop", "alb_u42"),
                loaded!!.data.filterIsInstance<PluginShelfItem.AlbumItem>().map { it.album.id },
            )
        }

    private fun buildAuthLifecycleScript(version: String): String = """
        module.exports = {
          platform: "PersistLifecycleSource",
          version: "$version",
          userVariables: [
            { key: "SESSION_ID", name: "Session ID" },
            { key: "EXTRA", name: "Extra" }
          ],
          auth: {
            webAuth: {
              loginUrl: "https://music.example/login",
              cookieDomains: ["music.example"],
              requiredCookies: ["SESSION_ID"],
              captureCookies: ["SESSION_ID"]
            }
          },
          async getAuthStatus() {
            const vars = (env && env.getUserVariables && env.getUserVariables()) || {};
            const sid = vars.SESSION_ID || "";
            if (sid === "acct_a") return { loggedIn: true, account: { id: "u_a", nickname: "Alice" } };
            if (sid === "acct_b") return { loggedIn: true, account: { id: "u_b", nickname: "Bob" } };
            return { loggedIn: false };
          },
          async logout() { return true; },
          async search() { return { isEnd: true, data: [] }; }
        };
    """.trimIndent()

    private fun buildQrAndTransientAuthScript(): String = """
        module.exports = {
          platform: "QrConvergenceSource",
          version: "1.0.0",
          userVariables: [
            { key: "TOKEN", name: "Token" }
          ],
          qrAuth: {
            async createQr() { return { key: "qr_key_ok", qrUrl: "https://music.example/qr/1", expiresInSec: 120 }; },
            async pollQr(key) {
              if (key === "qr_key_ok") {
                return { status: "AUTHORIZED", nickname: "Alice", userVariables: { TOKEN: "uid_42" } };
              }
              if (key === "qr_key_acct_b") {
                return { status: "AUTHORIZED", account: { id: "uid_99", nickname: "Alice" }, userVariables: { TOKEN: "uid_99" } };
              }
              if (key === "qr_key_status_fail") {
                return { status: "AUTHORIZED", nickname: "FallbackNick", userVariables: { TOKEN: "status_fail" } };
              }
              return { status: "WAITING" };
            }
          },
          async getAuthStatus() {
            const vars = (env && env.getUserVariables && env.getUserVariables()) || {};
            if (vars.TOKEN === "uid_42") return { loggedIn: true, account: { id: "uid_42", nickname: "Alice" } };
            if (vars.TOKEN === "uid_99") return { loggedIn: true, account: { id: "uid_99", nickname: "Alice" } };
            return { loggedIn: false };
          },
          async search() { return { isEnd: true, data: [] }; }
        };
    """.trimIndent()
}
