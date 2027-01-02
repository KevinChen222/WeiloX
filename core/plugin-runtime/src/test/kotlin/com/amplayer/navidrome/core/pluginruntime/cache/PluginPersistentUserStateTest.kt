package com.amplayer.navidrome.core.pluginruntime.cache

import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.source.EpisodeResumeProgress
import com.amplayer.navidrome.core.source.PluginAccountInfo
import com.amplayer.navidrome.core.source.PluginAuthState
import com.amplayer.navidrome.core.source.PluginHomeShelfFeed
import com.amplayer.navidrome.core.source.PluginShelfItem
import com.amplayer.navidrome.core.source.PluginUserPlaylistsPage
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicLong
import kotlinx.collections.immutable.persistentListOf
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class PluginPersistentUserStateTest {

    private lateinit var tempDir: File
    private lateinit var cacheDir: File
    private lateinit var filesDir: File
    private val nowMs = AtomicLong(1_775_000_000_000L)

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("plugin_persistent_state_test").toFile()
        cacheDir = File(tempDir, "cache/${PluginSnapshotCacheStore.SNAPSHOT_DIR_NAME}")
        filesDir = File(tempDir, "files/${PluginSnapshotCacheStore.PERSISTENT_STATE_DIR_NAME}")
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    private fun newStore(): PluginSnapshotCacheStore = PluginSnapshotCacheStore(
        rootDir = cacheDir,
        persistentRootDir = filesDir,
        clockMs = nowMs::get,
    )

    @Test
    fun `stores persistent user state in filesDir and volatile snapshots in cacheDir while excluding persistent slots from cache usage`() {
        val pluginId = "mf_split"
        val serverId = ServerId.forPlugin(pluginId)
        val auth = PluginAuthState(loggedIn = true, account = PluginAccountInfo(id = "u_split", nickname = "Alice"))
        val scope = PluginSnapshotCacheStore.accountScopeKey(auth)
        val store = newStore()

        val album = Album(id = "alb_1", serverId = serverId, title = "Persistent LP", displayArtist = "Artist")
        val playlist = Playlist(id = "pl_1", serverId = serverId, name = "Volatile Mix")
        store.saveHomeFeed(serverId, auth, PluginHomeShelfFeed(dailyRecommendPlaylists = persistentListOf(playlist)))
        store.saveUserPlaylists(serverId, auth, PluginUserPlaylistsPage(created = persistentListOf(playlist)))
        store.recordRecentAlbum(serverId, auth, album)
        store.saveEpisodeResumeProgress(
            serverId,
            auth,
            EpisodeResumeProgress(episodeId = "ep_1", podcastId = "pod_1", positionMs = 45_000L, durationMs = 120_000L, updatedAtMs = 100L),
        )

        val volatileHomeFile = File(File(File(cacheDir, pluginId), scope), "home_feed.json")
        val persistentRecentFile = File(File(File(filesDir, pluginId), scope), "recent_collections.json")
        val persistentResumeFile = File(File(File(filesDir, pluginId), scope), "episode_resume.json")
        assertTrue("Volatile home feed must be stored in cacheDir", volatileHomeFile.isFile)
        assertTrue("Recent collections must be stored in persistent filesDir", persistentRecentFile.isFile)
        assertTrue("Episode resume must be stored in persistent filesDir", persistentResumeFile.isFile)
        assertFalse("Recent collections must NOT be written into cacheDir", File(File(File(cacheDir, pluginId), scope), "recent_collections.json").exists())
        assertFalse("Episode resume must NOT be written into cacheDir", File(File(File(cacheDir, pluginId), scope), "episode_resume.json").exists())

        // Usage reporting includes ONLY volatile cacheDir bytes (never persistent filesDir).
        val usageBefore = store.getSnapshotCacheUsageByServer()
        assertEquals(setOf(serverId), usageBefore.keys)
        val volatileSize = File(File(cacheDir, pluginId), scope).listFiles()!!.sumOf { it.length() }
        assertEquals(volatileSize, usageBefore.getValue(serverId))

        // clearSnapshotCache clears volatile slots and leaves persistent slots untouched!
        val freed = store.clearSnapshotCache(serverId)
        assertEquals(volatileSize, freed)
        assertNull(store.loadHomeFeed(serverId, auth))
        assertNull(store.loadUserPlaylists(serverId, auth))
        assertTrue("Cache usage must drop to empty after volatile clear", store.getSnapshotCacheUsageByServer().isEmpty())

        // Cold restart still loads persistent user state cleanly from filesDir.
        val coldStore = newStore()
        assertEquals(
            listOf("alb_1"),
            coldStore.loadRecentCollections(serverId, auth).filterIsInstance<PluginShelfItem.AlbumItem>().map { it.album.id },
        )
        assertEquals(45_000L, coldStore.loadEpisodeResumeMap(serverId, auth)["ep_1"]?.positionMs)

        // Full deletePluginData removes persistent user state too.
        val deletedBytes = coldStore.deletePluginData(pluginId)
        assertTrue(deletedBytes > 0L)
        assertFalse(File(filesDir, pluginId).exists())
        assertTrue(newStore().loadRecentCollections(serverId, auth).isEmpty())
        assertTrue(newStore().loadEpisodeResumeMap(serverId, auth).isEmpty())
    }

    @Test
    fun `lazily migrates legacy cacheDir persistent files on read and cleans up stale legacy file on write`() {
        val pluginId = "mf_legacy"
        val serverId = ServerId.forPlugin(pluginId)
        val scope = PluginSnapshotCacheStore.accountScopeKey(loggedIn = true, accountId = "u_legacy")

        // Seed legacy files directly into cacheDir by constructing a legacy store pointing both roots at cacheDir.
        val legacyStore = PluginSnapshotCacheStore(rootDir = cacheDir, persistentRootDir = cacheDir, clockMs = nowMs::get)
        legacyStore.recordRecentAlbum(pluginId, scope, Album(id = "alb_legacy", serverId = serverId, title = "Legacy LP", displayArtist = "A"))
        legacyStore.saveEpisodeResumeProgress(
            pluginId,
            scope,
            EpisodeResumeProgress(episodeId = "ep_legacy", podcastId = "pod_1", positionMs = 12_000L, durationMs = 60_000L, updatedAtMs = 50L),
        )
        val legacyRecent = File(File(File(cacheDir, pluginId), scope), "recent_collections.json")
        val legacyResume = File(File(File(cacheDir, pluginId), scope), "episode_resume.json")
        assertTrue(legacyRecent.isFile)
        assertTrue(legacyResume.isFile)

        // New split store excludes unmigrated legacy persistent files from cache usage reporting!
        val upgradedStore = newStore()
        assertTrue(
            "Unmigrated legacy persistent files in cacheDir must not inflate Settings cache usage",
            upgradedStore.getSnapshotCacheUsageByServer().isEmpty(),
        )

        // Lazy read migration moves recent_collections.json from cacheDir -> filesDir and deletes legacy file.
        val migratedRecents = upgradedStore.loadRecentCollections(pluginId, scope)
        assertEquals(listOf("alb_legacy"), migratedRecents.filterIsInstance<PluginShelfItem.AlbumItem>().map { it.album.id })
        assertFalse("Legacy recent_collections.json must be deleted after migration", legacyRecent.exists())
        assertTrue(File(File(File(filesDir, pluginId), scope), "recent_collections.json").isFile)

        // Direct write to episode_resume.json writes to filesDir and removes stale legacy file in cacheDir.
        upgradedStore.saveEpisodeResumeProgress(
            pluginId,
            scope,
            EpisodeResumeProgress(episodeId = "ep_new", podcastId = "pod_1", positionMs = 30_000L, durationMs = 60_000L, updatedAtMs = 99L),
        )
        assertFalse("Stale legacy episode_resume.json must be cleaned up on write", legacyResume.exists())
        val resumed = newStore().loadEpisodeResumeMap(pluginId, scope)
        assertEquals(12_000L, resumed["ep_legacy"]?.positionMs)
        assertEquals(30_000L, resumed["ep_new"]?.positionMs)
    }

    @Test
    fun `pre-clear rescue migration saves unmigrated legacy cacheDir history before clearAll and clearPluginVolatileCaches`() {
        val pluginA = "mf_rescue_a"
        val pluginB = "mf_rescue_b"
        val serverA = ServerId.forPlugin(pluginA)
        val serverB = ServerId.forPlugin(pluginB)
        val scope = PluginSnapshotCacheStore.accountScopeKey(loggedIn = true, accountId = "u_1")

        // Populate legacy cacheDir with both volatile home feed and legacy persistent history.
        val legacyStore = PluginSnapshotCacheStore(rootDir = cacheDir, persistentRootDir = cacheDir, clockMs = nowMs::get)
        legacyStore.saveHomeFeed(pluginA, scope, PluginHomeShelfFeed(dailyRecommendPlaylists = persistentListOf(Playlist(id = "pA", serverId = serverA, name = "A"))))
        legacyStore.recordRecentAlbum(pluginA, scope, Album(id = "alb_rescue_a", serverId = serverA, title = "Rescue A", displayArtist = "A"))
        legacyStore.saveEpisodeResumeProgress(
            pluginA,
            scope,
            EpisodeResumeProgress(episodeId = "ep_rescue_a", podcastId = "pod_a", positionMs = 15_000L, durationMs = 90_000L, updatedAtMs = 10L),
        )
        legacyStore.saveHomeFeed(pluginB, scope, PluginHomeShelfFeed(dailyRecommendPlaylists = persistentListOf(Playlist(id = "pB", serverId = serverB, name = "B"))))
        legacyStore.recordRecentAlbum(pluginB, scope, Album(id = "alb_rescue_b", serverId = serverB, title = "Rescue B", displayArtist = "B"))

        // Immediately after app upgrade (before opening Home), user clears cache for pluginA, then clears all cache!
        val upgradedStore = newStore()
        upgradedStore.clearSnapshotCache(serverA)
        upgradedStore.clearSnapshotCache(null)

        // Volatile caches are wiped, while BOTH plugins' legacy history was rescued to filesDir!
        val coldStore = newStore()
        assertNull(coldStore.loadHomeFeed(pluginA, scope))
        assertNull(coldStore.loadHomeFeed(pluginB, scope))
        assertEquals(
            listOf("alb_rescue_a"),
            coldStore.loadRecentCollections(pluginA, scope).filterIsInstance<PluginShelfItem.AlbumItem>().map { it.album.id },
        )
        assertEquals(15_000L, coldStore.loadEpisodeResumeMap(pluginA, scope)["ep_rescue_a"]?.positionMs)
        assertEquals(
            listOf("alb_rescue_b"),
            coldStore.loadRecentCollections(pluginB, scope).filterIsInstance<PluginShelfItem.AlbumItem>().map { it.album.id },
        )
    }

    @Test
    fun `volatile scope pruning does not evict persistent user history scopes`() {
        val pluginId = "mf_prune"
        val serverId = ServerId.forPlugin(pluginId)
        val userScope = PluginSnapshotCacheStore.accountScopeKey(loggedIn = true, accountId = "u_primary")
        val store = newStore()

        store.recordRecentAlbum(pluginId, userScope, Album(id = "alb_keep", serverId = serverId, title = "Keep", displayArtist = "A"))

        // Write 6 different volatile scopes to trigger volatile 4-scope LRU pruning.
        for (i in 1..6) {
            nowMs.addAndGet(1_000L)
            val s = PluginSnapshotCacheStore.accountScopeKey(loggedIn = true, accountId = "temp_$i")
            store.saveHomeFeed(pluginId, s, PluginHomeShelfFeed())
        }

        // Persistent history in userScope must remain intact.
        val cold = newStore()
        assertEquals(
            listOf("alb_keep"),
            cold.loadRecentCollections(pluginId, userScope).filterIsInstance<PluginShelfItem.AlbumItem>().map { it.album.id },
        )
    }
}
