package com.amplayer.navidrome.core.pluginruntime.cache

import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.ArtistRef
import com.amplayer.navidrome.core.model.CacheRefreshPreset
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.pluginruntime.manager.PluginSnapshotControllerDelegate
import com.amplayer.navidrome.core.source.PluginAccountInfo
import com.amplayer.navidrome.core.source.PluginAuthState
import com.amplayer.navidrome.core.source.PluginCatalogPage
import com.amplayer.navidrome.core.source.PluginDailyRecommendSongs
import com.amplayer.navidrome.core.source.PluginHomeShelfFeed
import com.amplayer.navidrome.core.source.PluginHomeShelfSection
import com.amplayer.navidrome.core.source.PluginShelfItem
import com.amplayer.navidrome.core.source.PluginSnapshotEntry
import com.amplayer.navidrome.core.source.PluginUserPlaylistsPage
import java.io.File
import java.nio.file.Files
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.concurrent.atomic.AtomicLong
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class PluginSnapshotCacheStoreTest {

    private lateinit var tempDir: File
    private val nowMs = AtomicLong(1_765_000_000_000L)
    private val fixedZone = ZoneId.of("UTC")

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("plugin_snapshot_cache_test").toFile()
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    private fun newStore(): PluginSnapshotCacheStore = PluginSnapshotCacheStore(
        rootDir = File(tempDir, PluginSnapshotCacheStore.SNAPSHOT_DIR_NAME),
        clockMs = nowMs::get,
        zoneIdProvider = { fixedZone },
    )

    @Test
    fun `persists and reloads all lightweight plugin snapshots across store restarts`() {
        val pluginId = "mf_alpha"
        val serverId = ServerId.forPlugin(pluginId)
        val auth = PluginAuthState(
            loggedIn = true,
            account = PluginAccountInfo(id = "user_42", nickname = "Listener"),
        )
        val store = newStore()

        val album = Album(
            id = "alb_1",
            serverId = serverId,
            title = "Midnight Waves",
            displayArtist = "Synth Trio",
            artistId = "art_1",
            artists = persistentListOf(ArtistRef("art_1", "Synth Trio")),
            coverArtId = "https://cdn.example.invalid/alb_1.jpg",
            year = 2025,
            songCount = 10,
            isStarred = true,
            sourcePayloadJson = """{"id":"alb_1","customShard":"s99","token":"secret_must_strip","streamUrl":"https://secret.invalid/a.flac"}""",
        )
        val playlist = Playlist(
            id = "pl_1",
            serverId = serverId,
            name = "Focus Coding",
            comment = "Instrumental electronics",
            owner = "Curator",
            isPublic = true,
            songCount = 18,
            coverArtId = "https://cdn.example.invalid/pl_1.jpg",
            isReadOnly = false,
            sourcePayloadJson = """{"id":"pl_1","opaqueRef":"ref_77","cookie":"SID=strip_me"}""",
        )
        val artist = Artist(
            id = "art_1",
            serverId = serverId,
            name = "Synth Trio",
            albumCount = 5,
            coverArtId = "https://cdn.example.invalid/art_1.jpg",
            artistImageUrl = "https://cdn.example.invalid/art_1.jpg",
            isStarred = true,
        )
        val song = Song(
            id = "song_1",
            serverId = serverId,
            title = "Neon Skyline",
            albumId = "alb_1",
            albumTitle = "Midnight Waves",
            displayArtist = "Synth Trio",
            artistId = "art_1",
            artists = persistentListOf(ArtistRef("art_1", "Synth Trio")),
            coverArtId = "https://cdn.example.invalid/song_1.jpg",
            trackNumber = 1,
            durationMs = 215_000L,
            isStarred = true,
            sourcePayloadJson = """{"id":"song_1","lxSource":"syn","qualities":["standard","hires"],"url":"https://ephemeral.invalid/raw.flac","password":"nope"}""",
        )

        val homeFeed = PluginHomeShelfFeed(
            heroItems = persistentListOf(PluginShelfItem.PlaylistItem(playlist = playlist, eyebrow = null, subtitleOverride = "Curator")),
            sections = persistentListOf(
                PluginHomeShelfSection(
                    id = "plugin_recommend_sheets",
                    title = "推荐歌单",
                    items = persistentListOf(PluginShelfItem.AlbumItem(album = album)),
                ),
            ),
            dailyRecommendPlaylists = persistentListOf(playlist),
        )
        val dailySongs = PluginDailyRecommendSongs(
            songs = persistentListOf(song),
            title = "每日推荐",
            subtitle = "根据口味更新",
            dateLabel = "2026-12-11",
            reasonBySongId = persistentMapOf("song_1" to "常听风格"),
        )
        val userPlaylists = PluginUserPlaylistsPage(
            likedPlaylist = playlist.copy(id = "pl_liked", name = "Liked", isReadOnly = true),
            created = persistentListOf(playlist),
            subscribed = persistentListOf(playlist.copy(id = "pl_sub", name = "Subbed", isReadOnly = true)),
            page = 1,
            isEnd = true,
        )

        store.saveHomeFeed(serverId, auth, homeFeed)
        store.saveDailyRecommendSongs(serverId, auth, dailySongs)
        store.saveUserPlaylists(serverId, auth, userPlaylists)
        store.saveSavedAlbums(serverId, auth, PluginCatalogPage(items = persistentListOf(album), page = 1, isEnd = true))
        store.saveFollowedArtists(serverId, auth, PluginCatalogPage(items = persistentListOf(artist), page = 1, isEnd = true))
        store.saveLikedSongs(serverId, auth, PluginCatalogPage(items = persistentListOf(song), page = 1, isEnd = false))
        store.saveLikedSongIds(serverId, auth, setOf("song_1", "song_2"))

        // Cold restart: fresh store instance reads strictly from disk.
        val coldStore = newStore()
        val loadedHome = coldStore.loadHomeFeed(serverId, auth)
        assertNotNull(loadedHome)
        assertTrue(loadedHome!!.isFresh)
        assertEquals("pl_1", (loadedHome.value.heroItems.single() as PluginShelfItem.PlaylistItem).playlist.id)
        assertNull(loadedHome.value.heroItems.single().eyebrow)
        assertEquals("alb_1", (loadedHome.value.sections.single().items.single() as PluginShelfItem.AlbumItem).album.id)

        val loadedDaily = coldStore.loadDailyRecommendSongs(serverId, auth)
        assertNotNull(loadedDaily)
        assertTrue(loadedDaily!!.isFresh)
        assertEquals("song_1", loadedDaily.value.songs.single().id)
        assertEquals("常听风格", loadedDaily.value.reasonBySongId["song_1"])

        val loadedPlaylists = coldStore.loadUserPlaylists(serverId, auth)
        assertNotNull(loadedPlaylists)
        assertEquals("pl_liked", loadedPlaylists!!.value.likedPlaylist?.id)
        assertEquals("pl_1", loadedPlaylists.value.created.single().id)
        assertFalse(loadedPlaylists.value.created.single().isReadOnly)
        assertEquals("pl_sub", loadedPlaylists.value.subscribed.single().id)

        val loadedAlbums = coldStore.loadSavedAlbums(serverId, auth)
        assertNotNull(loadedAlbums)
        assertEquals("alb_1", loadedAlbums!!.value.items.single().id)

        val loadedArtists = coldStore.loadFollowedArtists(serverId, auth)
        assertNotNull(loadedArtists)
        assertEquals("art_1", loadedArtists!!.value.items.single().id)

        val loadedLiked = coldStore.loadLikedSongs(serverId, auth)
        assertNotNull(loadedLiked)
        assertFalse(loadedLiked!!.value.isEnd)
        val reloadedSongPayload = loadedLiked.value.items.single().sourcePayloadJson.orEmpty()
        assertTrue("Non-secret catalog metadata must survive", reloadedSongPayload.contains("lxSource"))
        assertTrue("Quality hints must survive", reloadedSongPayload.contains("hires"))

        val loadedLikedIds = coldStore.loadLikedSongIds(serverId, auth)
        assertEquals(setOf("song_1", "song_2"), loadedLikedIds?.value)

        // Verify raw disk snapshot files NEVER persist secrets or raw stream URLs.
        val allDiskText = File(tempDir, PluginSnapshotCacheStore.SNAPSHOT_DIR_NAME)
            .walkTopDown()
            .filter { it.isFile }
            .joinToString("\n") { it.readText(Charsets.UTF_8) }
        assertFalse(allDiskText.contains("secret_must_strip"))
        assertFalse(allDiskText.contains("SID=strip_me"))
        assertFalse(allDiskText.contains("ephemeral.invalid"))
        assertFalse(allDiskText.contains("secret.invalid"))
        assertFalse(allDiskText.contains("nope"))
    }

    @Test
    fun `isolates snapshots strictly by loggedIn and accountId scope`() {
        val serverId = ServerId.forPlugin("mf_alpha")
        val guest = PluginAuthState(loggedIn = false, account = null)
        val accountA = PluginAuthState(loggedIn = true, account = PluginAccountInfo(id = "u_100"))
        val accountB = PluginAuthState(loggedIn = true, account = PluginAccountInfo(id = "u_200"))

        assertNotEquals(
            PluginSnapshotCacheStore.accountScopeKey(guest),
            PluginSnapshotCacheStore.accountScopeKey(accountA),
        )
        assertNotEquals(
            PluginSnapshotCacheStore.accountScopeKey(accountA),
            PluginSnapshotCacheStore.accountScopeKey(accountB),
        )

        val store = newStore()
        val plA = Playlist(id = "pl_a", serverId = serverId, name = "Account A List")
        val plB = Playlist(id = "pl_b", serverId = serverId, name = "Account B List")

        store.saveUserPlaylists(serverId, accountA, PluginUserPlaylistsPage(created = persistentListOf(plA)))
        store.saveUserPlaylists(serverId, accountB, PluginUserPlaylistsPage(created = persistentListOf(plB)))
        store.recordRecentPlaylist(serverId, accountA, plA)

        // Guest sees neither Account A nor Account B.
        assertNull(store.loadUserPlaylists(serverId, guest))
        assertTrue(store.loadRecentCollections(serverId, guest).isEmpty())

        // Account A and B remain strictly separated.
        assertEquals("pl_a", store.loadUserPlaylists(serverId, accountA)?.value?.created?.single()?.id)
        assertEquals("pl_b", store.loadUserPlaylists(serverId, accountB)?.value?.created?.single()?.id)
        assertEquals(1, store.loadRecentCollections(serverId, accountA).size)
        assertTrue(store.loadRecentCollections(serverId, accountB).isEmpty())
    }

    @Test
    fun `respects CacheRefreshPreset TTLs, clock rollback, and daily 04_00 rollover`() {
        val serverId = ServerId.forPlugin("mf_ttl")
        val auth = PluginAuthState(loggedIn = true, account = PluginAccountInfo(id = "u_ttl"))
        val baseTime = ZonedDateTime.of(2026, 12, 11, 3, 50, 0, 0, fixedZone).toInstant().toEpochMilli()
        nowMs.set(baseTime)

        val store = newStore()
        store.saveHomeFeed(serverId, auth, PluginHomeShelfFeed())
        store.saveDailyRecommendSongs(serverId, auth, PluginDailyRecommendSongs(title = "每日推荐"))

        // +10 minutes (04:00 is at +10m, check at +9m first = 03:59)
        nowMs.set(baseTime + 9 * 60_000L)
        assertTrue(store.loadHomeFeed(serverId, auth, CacheRefreshPreset.FAST)!!.isFresh)
        assertTrue(store.loadDailyRecommendSongs(serverId, auth, CacheRefreshPreset.FAST)!!.isFresh)

        // +15 minutes (04:05 -> crossed 04:00 local rollover!)
        nowMs.set(baseTime + 15 * 60_000L)
        assertFalse("Home feed expires at 15m under FAST", store.loadHomeFeed(serverId, auth, CacheRefreshPreset.FAST)!!.isFresh)
        assertTrue("Home feed still fresh at 15m under STANDARD (30m)", store.loadHomeFeed(serverId, auth, CacheRefreshPreset.STANDARD)!!.isFresh)
        assertFalse(
            "Daily reco must mark stale after crossing 04:00 rollover even within STANDARD TTL",
            store.loadDailyRecommendSongs(serverId, auth, CacheRefreshPreset.STANDARD)!!.isFresh,
        )

        // +45 minutes -> stale under STANDARD (30m), still fresh under DATA_SAVER (2h)
        nowMs.set(baseTime + 45 * 60_000L)
        val staleStandard = store.loadHomeFeed(serverId, auth, CacheRefreshPreset.STANDARD)
        assertNotNull("SWR still returns cached payload when stale", staleStandard)
        assertFalse(staleStandard!!.isFresh)
        assertTrue(store.loadHomeFeed(serverId, auth, CacheRefreshPreset.DATA_SAVER)!!.isFresh)

        // Clock rollback -> stale
        nowMs.set(baseTime - 60_000L)
        assertFalse(store.loadHomeFeed(serverId, auth, CacheRefreshPreset.DATA_SAVER)!!.isFresh)
    }

    @Test
    fun `recent collections deduplicate, promote to front, cap at 24, and survive restart`() {
        val serverId = ServerId.forPlugin("mf_recent")
        val auth = PluginAuthState(loggedIn = true, account = PluginAccountInfo(id = "u_rec"))
        val store = newStore()

        for (i in 1..28) {
            if (i % 2 == 0) {
                store.recordRecentPlaylist(
                    serverId,
                    auth,
                    Playlist(id = "pl_$i", serverId = serverId, name = "Playlist $i"),
                )
            } else {
                store.recordRecentAlbum(
                    serverId,
                    auth,
                    Album(id = "alb_$i", serverId = serverId, title = "Album $i", displayArtist = "Artist $i"),
                )
            }
        }

        // Re-record an older playlist -> promoted to index 0 with zero duplication
        val promoted = store.recordRecentPlaylist(
            serverId,
            auth,
            Playlist(id = "pl_10", serverId = serverId, name = "Playlist 10 Updated"),
        )
        assertEquals(PluginSnapshotCacheStore.MAX_RECENT_COLLECTIONS, promoted.size)
        val first = promoted.first() as PluginShelfItem.PlaylistItem
        assertEquals("pl_10", first.playlist.id)
        assertEquals("Playlist 10 Updated", first.playlist.name)
        assertNull(first.eyebrow)
        assertEquals(1, promoted.count { it is PluginShelfItem.PlaylistItem && it.playlist.id == "pl_10" })

        // Cold restart preserves exact order and cap
        val coldList = newStore().loadRecentCollections(serverId, auth)
        assertEquals(PluginSnapshotCacheStore.MAX_RECENT_COLLECTIONS, coldList.size)
        assertEquals("pl_10", (coldList.first() as PluginShelfItem.PlaylistItem).playlist.id)

        // Removing a deleted playlist updates disk cleanly
        val afterRemove = store.removeRecentCollection(
            pluginId = "mf_recent",
            accountScopeKey = PluginSnapshotCacheStore.accountScopeKey(auth),
            isPlaylist = true,
            id = "pl_10",
        )
        assertEquals(PluginSnapshotCacheStore.MAX_RECENT_COLLECTIONS - 1, afterRemove.size)
        assertFalse(afterRemove.any { it is PluginShelfItem.PlaylistItem && it.playlist.id == "pl_10" })
    }

    @Test
    fun `reports per-server snapshot byte usage and clears single server without affecting others`() {
        val alphaServer = ServerId.forPlugin("mf_alpha")
        val betaServer = ServerId.forPlugin("mf_beta")
        val auth = PluginAuthState(loggedIn = true, account = PluginAccountInfo(id = "u_1"))
        val store = newStore()

        store.saveHomeFeed(
            alphaServer,
            auth,
            PluginHomeShelfFeed(
                dailyRecommendPlaylists = persistentListOf(
                    Playlist(id = "a1", serverId = alphaServer, name = "Alpha Mix"),
                ),
            ),
        )
        store.saveHomeFeed(
            betaServer,
            auth,
            PluginHomeShelfFeed(
                dailyRecommendPlaylists = persistentListOf(
                    Playlist(id = "b1", serverId = betaServer, name = "Beta Mix"),
                ),
            ),
        )

        val usageBefore = store.getSnapshotCacheUsageByServer()
        assertEquals(setOf(alphaServer, betaServer), usageBefore.keys)
        assertTrue(usageBefore.getValue(alphaServer) > 0L)
        assertTrue(usageBefore.getValue(betaServer) > 0L)

        // Clear only alpha
        val freedAlpha = store.clearSnapshotCache(alphaServer)
        assertEquals(usageBefore.getValue(alphaServer), freedAlpha)
        assertNull(store.loadHomeFeed(alphaServer, auth))
        assertNotNull("Beta snapshot must remain intact", store.loadHomeFeed(betaServer, auth))

        val usageAfterAlpha = store.getSnapshotCacheUsageByServer()
        assertEquals(setOf(betaServer), usageAfterAlpha.keys)

        // Clear all
        val freedRest = store.clearSnapshotCache(null)
        assertEquals(usageBefore.getValue(betaServer), freedRest)
        assertTrue(store.getSnapshotCacheUsageByServer().isEmpty())
        assertNull(store.loadHomeFeed(betaServer, auth))
    }

    @Test
    fun `adoptProvisionalRecentCollections migrates anon guest and authenticated-fallback buckets into user scope without cross-account leakage`() {
        val pluginId = "mf_bucket"
        val serverId = ServerId.forPlugin(pluginId)
        val authA = PluginAuthState(loggedIn = true, account = PluginAccountInfo(id = "u_alpha"))
        val authB = PluginAuthState(loggedIn = true, account = PluginAccountInfo(id = "u_beta"))
        val scopeA = PluginSnapshotCacheStore.accountScopeKey(authA)
        val scopeB = PluginSnapshotCacheStore.accountScopeKey(authB)

        val store = newStore()
        // Account A already had an older item persisted at t=1_000.
        nowMs.set(1_000L)
        store.recordRecentAlbum(
            pluginId,
            scopeA,
            Album(id = "alb_old_a", serverId = serverId, title = "Old A", displayArtist = "Artist"),
        )
        // Before cold-start auth settled, records landed in guest and explicit "anon" buckets at t=2_000 / t=3_000.
        nowMs.set(2_000L)
        store.recordRecentAlbum(
            pluginId,
            PluginSnapshotCacheStore.GUEST_ACCOUNT_SCOPE_KEY,
            Album(id = "alb_guest_cold", serverId = serverId, title = "Guest Cold", displayArtist = "Artist"),
        )
        nowMs.set(3_000L)
        store.recordRecentPlaylist(
            pluginId,
            PluginSnapshotEntry.ANONYMOUS_ACCOUNT_SCOPE,
            Playlist(id = "pl_anon_cold", serverId = serverId, name = "Anon Cold"),
        )
        nowMs.set(4_000L)
        store.recordRecentAlbum(
            pluginId,
            PluginSnapshotCacheStore.AUTHENTICATED_FALLBACK_SCOPE_KEY,
            Album(id = "alb_auth_fallback", serverId = serverId, title = "Auth Fallback", displayArtist = "Artist"),
        )

        val adopted = store.adoptProvisionalRecentCollections(pluginId, scopeA)
        assertNotNull(adopted)
        val ids = adopted!!.value.map { item ->
            when (item) {
                is PluginShelfItem.AlbumItem -> "album:${item.album.id}"
                is PluginShelfItem.PlaylistItem -> "playlist:${item.playlist.id}"
                else -> "other"
            }
        }
        assertEquals(
            listOf("album:alb_auth_fallback", "playlist:pl_anon_cold", "album:alb_guest_cold", "album:alb_old_a"),
            ids,
        )

        // Consumed provisional slots must be deleted so another account cannot adopt them later.
        assertTrue(store.loadRecentCollections(pluginId, PluginSnapshotCacheStore.GUEST_ACCOUNT_SCOPE_KEY).isEmpty())
        assertTrue(store.loadRecentCollections(pluginId, PluginSnapshotEntry.ANONYMOUS_ACCOUNT_SCOPE).isEmpty())
        assertTrue(store.loadRecentCollections(pluginId, PluginSnapshotCacheStore.AUTHENTICATED_FALLBACK_SCOPE_KEY).isEmpty())

        // Account B stays completely isolated from Account A.
        val adoptedB = store.adoptProvisionalRecentCollections(pluginId, scopeB)
        assertNull(adoptedB)
        assertTrue(store.loadRecentCollections(pluginId, scopeB).isEmpty())
    }

    @Test
    fun `PluginSnapshotControllerDelegate adopts cold-start guest recent records on auth convergence and isolates account switches and logout`() =
        runBlocking {
            val pluginId = "mf_delegate"
            val serverId = ServerId.forPlugin(pluginId)
            val store = newStore()
            val delegate = PluginSnapshotControllerDelegate(store)

            val guestScope = PluginSnapshotCacheStore.GUEST_ACCOUNT_SCOPE_KEY
            val scopeA = PluginSnapshotCacheStore.accountScopeKey(loggedIn = true, accountId = "user_a")
            val scopeB = PluginSnapshotCacheStore.accountScopeKey(loggedIn = true, accountId = "user_b")

            // Seed older history in user_a from yesterday.
            nowMs.set(1_000L)
            store.recordRecentAlbum(
                pluginId,
                scopeA,
                Album(id = "alb_prev_a", serverId = serverId, title = "Prev A", displayArtist = "Artist"),
            )

            // Cold-start starts in guest scope; user plays an album before auth settles.
            var activeScope = guestScope
            delegate.scopeResolver = { sid -> if (sid == serverId) pluginId to activeScope else null }
            nowMs.set(5_000L)
            delegate.recordRecentlyPlayedItem(
                serverId,
                PluginShelfItem.AlbumItem(Album(id = "alb_cold_start", serverId = serverId, title = "Cold Start", displayArtist = "Artist")),
            )

            // Cold-start auth settles to user_a -> loadRecentlyPlayedItems adopts cold-start record at front.
            activeScope = scopeA
            val loadedA = delegate.loadRecentlyPlayedItems(serverId)
            assertNotNull(loadedA)
            assertEquals(
                listOf("alb_cold_start", "alb_prev_a"),
                loadedA!!.data.filterIsInstance<PluginShelfItem.AlbumItem>().map { it.album.id },
            )

            // Simulate switching to user_b (with a guest play after user_a was seen) ->
            // user_b must stay isolated on the 1st, 2nd, and subsequent calls (load, record, reload).
            activeScope = guestScope
            nowMs.set(6_000L)
            delegate.recordRecentlyPlayedItem(
                serverId,
                PluginShelfItem.AlbumItem(Album(id = "alb_between_accounts", serverId = serverId, title = "Between", displayArtist = "Artist")),
            )
            activeScope = scopeB
            assertNull(
                "1st call for user_b after user_a -> guest play must not adopt guest records",
                delegate.loadRecentlyPlayedItems(serverId),
            )
            assertNull(
                "2nd load call for user_b must STILL not adopt guest records",
                delegate.loadRecentlyPlayedItems(serverId),
            )
            nowMs.set(7_000L)
            delegate.recordRecentlyPlayedItem(
                serverId,
                PluginShelfItem.AlbumItem(Album(id = "alb_b_own", serverId = serverId, title = "B Own", displayArtist = "Artist")),
            )
            val loadedBAfterOwnPlay = delegate.loadRecentlyPlayedItems(serverId)
            assertNotNull(loadedBAfterOwnPlay)
            assertEquals(
                "Recording and reloading on user_b must contain ONLY user_b's own item (no guest bleed)",
                listOf("alb_b_own"),
                loadedBAfterOwnPlay!!.data.filterIsInstance<PluginShelfItem.AlbumItem>().map { it.album.id },
            )

            // Volatile clearSnapshotCache clears page caches while PRESERVING persistent recent history.
            store.saveHomeFeed(
                pluginId,
                scopeA,
                PluginHomeShelfFeed(
                    dailyRecommendPlaylists = persistentListOf(
                        Playlist(id = "home_a", serverId = serverId, name = "Home A"),
                    ),
                ),
            )
            delegate.clearSnapshotCache(serverId)
            assertNull("Volatile home feed must be cleared", store.loadHomeFeed(pluginId, scopeA))
            assertFalse("Persistent recent history for user_a must survive volatile cache clear", store.loadRecentCollections(pluginId, scopeA).isEmpty())
            assertFalse("Persistent recent history for user_b must survive volatile cache clear", store.loadRecentCollections(pluginId, scopeB).isEmpty())

            // Full plugin uninstall data deletion wipes BOTH volatile & persistent scopes and resets adoption state.
            store.deletePluginData(pluginId)
            delegate.onPluginDataDeleted(pluginId)
            assertTrue(store.loadRecentCollections(pluginId, scopeA).isEmpty())
            assertTrue(store.loadRecentCollections(pluginId, scopeB).isEmpty())
            assertTrue(store.loadRecentCollections(pluginId, guestScope).isEmpty())

            // Direct concrete account switch (user_a -> user_b without passing through guest on delegate)
            // must also permanently disable provisional adoption across repeated calls for user_b.
            activeScope = scopeA
            assertNull(delegate.loadRecentlyPlayedItems(serverId))
            nowMs.set(8_000L)
            store.recordRecentAlbum(
                pluginId,
                guestScope,
                Album(id = "alb_stray_guest", serverId = serverId, title = "Stray", displayArtist = "Artist"),
            )
            activeScope = scopeB
            assertNull(delegate.loadRecentlyPlayedItems(serverId))
            assertNull("Repeated call after direct account switch must still not adopt guest records", delegate.loadRecentlyPlayedItems(serverId))
            assertTrue(store.loadRecentCollections(pluginId, scopeB).isEmpty())
        }
}
