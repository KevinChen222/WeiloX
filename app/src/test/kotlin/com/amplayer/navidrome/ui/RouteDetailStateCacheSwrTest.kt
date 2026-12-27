package com.amplayer.navidrome.ui

import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.AlbumWithSongs
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RouteDetailStateCacheSwrTest {

    private val serverA = ServerId("plugin:music-a")
    private val serverB = ServerId("plugin:music-b")

    private fun album(serverId: ServerId, id: String, title: String = "Album $id") = Album(
        id = id,
        serverId = serverId,
        title = title,
        displayArtist = "Artist",
        songCount = 1,
    )

    private fun albumDetail(serverId: ServerId, id: String, title: String = "Album $id", songId: String = "song-$id") =
        AlbumWithSongs(
            album = album(serverId, id, title),
            songs = persistentListOf(
                Song(
                    id = songId,
                    serverId = serverId,
                    title = "Track $songId",
                    displayArtist = "Artist",
                    albumId = id,
                    albumTitle = title,
                ),
            ),
        )

    private fun newSessionCoordinator(activeServerId: ServerId): ServerSessionCoordinator {
        val coordinator = ServerSessionCoordinator(
            disconnectAllConnections = {},
            stopLocalWatching = {},
            currentPlaybackServerId = { null },
            stopAndClearPlaybackQueue = {},
        )
        coordinator.activateServerSession(
            nextServerId = activeServerId,
            isLocalFolder = activeServerId.isLocalFolderId,
            onSameServerRefreshReset = {},
        )
        return coordinator
    }

    @Test
    fun `default 48-entry LRU capacity retains 48 newest entries and evicts eldest`() {
        val nowMs = AtomicLong(1_000L)
        val cache = RouteDetailStateCache<Album, AlbumWithSongs>(clockMs = { nowMs.get() })
        assertEquals(48, RouteDetailStateCache.DEFAULT_MAX_ENTRIES)

        for (i in 1..56) {
            nowMs.addAndGet(10L)
            val key = DetailRouteKey(serverA, "alb-$i")
            cache.putDetail(key, albumDetail(serverA, "alb-$i"), AlbumWithSongs::album)
        }

        assertEquals(48, cache.detailCount())
        for (i in 1..8) {
            assertFalse("Entry $i should have been evicted", cache.hasDetail(DetailRouteKey(serverA, "alb-$i")))
        }
        for (i in 9..56) {
            assertTrue("Entry $i should remain cached", cache.hasDetail(DetailRouteKey(serverA, "alb-$i")))
        }
    }

    @Test
    fun `SWR freshness transitions across fresh, stale-usable, expired, and optimistic update preserves timestamp`() {
        val nowMs = AtomicLong(10_000L)
        val cache = RouteDetailStateCache<Album, AlbumWithSongs>(clockMs = { nowMs.get() })
        val key = DetailRouteKey(serverA, "alb-swr")

        assertEquals(RouteDetailFreshness.MISS, cache.evaluateFreshness(key))
        assertNull(cache.cachedAtElapsedMs(key))

        cache.putDetail(key, albumDetail(serverA, "alb-swr"), AlbumWithSongs::album)
        assertEquals(10_000L, cache.cachedAtElapsedMs(key))
        assertEquals(RouteDetailFreshness.FRESH, cache.evaluateFreshness(key))
        assertTrue(cache.isDetailFresh(key))
        assertFalse(cache.isDetailStaleUsable(key))

        // Optimistic favorite update must preserve original timestamp (not extend TTL)
        nowMs.addAndGet(RouteDetailStateCache.FRESH_TTL_MS - 1_000L)
        cache.updateDetailIfPresent(key) { it.copy(album = it.album.copy(isStarred = true)) }
        assertEquals(10_000L, cache.cachedAtElapsedMs(key))
        assertTrue(cache.isDetailFresh(key))

        // Past FRESH_TTL_MS (2 min), inside STALE_REVALIDATE_TTL_MS (15 min) -> STALE_REVALIDATE
        nowMs.addAndGet(1_000L)
        assertEquals(RouteDetailFreshness.STALE_REVALIDATE, cache.evaluateFreshness(key))
        assertFalse(cache.isDetailFresh(key))
        assertTrue(cache.isDetailStaleUsable(key))

        // Past STALE_REVALIDATE_TTL_MS -> EXPIRED
        nowMs.set(10_000L + RouteDetailStateCache.STALE_REVALIDATE_TTL_MS)
        assertEquals(RouteDetailFreshness.EXPIRED, cache.evaluateFreshness(key))
        assertFalse(cache.isDetailStaleUsable(key))

        // Unverified hydration (`recordFresh = false`) starts as STALE_REVALIDATE until markDetailFresh
        val roomKey = DetailRouteKey(serverA, "alb-room")
        cache.putDetailWithFreshness(roomKey, albumDetail(serverA, "alb-room"), AlbumWithSongs::album, recordFresh = false)
        assertNull(cache.cachedAtElapsedMs(roomKey))
        assertEquals(RouteDetailFreshness.STALE_REVALIDATE, cache.evaluateFreshness(roomKey))
        cache.markDetailFresh(roomKey)
        assertEquals(RouteDetailFreshness.FRESH, cache.evaluateFreshness(roomKey))
    }

    @Test
    fun `targeted invalidation helpers isolate key, prefix, freshness, and server cleanly`() {
        val nowMs = AtomicLong(5_000L)
        val cache = RouteDetailStateCache<Album, AlbumWithSongs>(clockMs = { nowMs.get() })

        val aCat1 = DetailRouteKey(serverA, "cat:pop-1")
        val aCat2 = DetailRouteKey(serverA, "cat:pop-2")
        val aOther = DetailRouteKey(serverA, "alb-keep")
        val bCat1 = DetailRouteKey(serverB, "cat:pop-1")

        listOf(aCat1, aCat2, aOther, bCat1).forEach { k ->
            cache.putDetail(k, albumDetail(k.serverId, k.entityId), AlbumWithSongs::album)
        }

        // invalidateFreshness keeps content visible while forcing revalidation
        cache.invalidateFreshness(aOther)
        assertTrue(cache.hasDetail(aOther))
        assertEquals(RouteDetailFreshness.STALE_REVALIDATE, cache.evaluateFreshness(aOther))

        // invalidatePrefix scoped to serverA removes only serverA's "cat:" keys
        cache.invalidatePrefix("cat:", serverId = serverA)
        assertFalse(cache.hasDetail(aCat1))
        assertFalse(cache.hasDetail(aCat2))
        assertTrue(cache.hasDetail(aOther))
        assertTrue(cache.hasDetail(bCat1))

        // invalidateKey removes only the exact key
        cache.invalidateKey(aOther)
        assertFalse(cache.hasDetail(aOther))
        assertTrue(cache.hasDetail(bCat1))

        // invalidateByServer removes all entries for serverB without affecting serverA
        cache.putDetail(aOther, albumDetail(serverA, "alb-keep"), AlbumWithSongs::album)
        cache.invalidateByServer(serverB)
        assertFalse(cache.hasDetail(bCat1))
        assertTrue(cache.hasDetail(aOther))
    }

    @Test
    fun `DetailRefreshEngine fresh hit skips reload, stale hit silently revalidates without skeleton, and force bypasses`() = runTest {
        val nowMs = AtomicLong(1_000L)
        val cache = RouteDetailStateCache<Album, AlbumWithSongs>(clockMs = { nowMs.get() })
        val engine = DetailRefreshEngine(
            scope = backgroundScope,
            sessionCoordinator = newSessionCoordinator(serverA),
            isOfflineMode = { false },
            formatError = { it.message.orEmpty() },
            cacheLimit = RouteDetailStateCache.DEFAULT_MAX_ENTRIES,
            clockMs = { nowMs.get() },
        )
        val key = DetailRouteKey(serverA, "alb-1")
        val fetchCount = AtomicInteger(0)
        var gate: CompletableDeferred<Unit>? = null

        fun launchAlbum(force: Boolean = false) {
            engine.launch(
                type = DetailRefreshEngine.DetailType.ALBUM,
                key = key,
                force = force,
                cache = cache,
                readCached = { _, _ -> null },
                refresh = { srv, id ->
                    val call = fetchCount.incrementAndGet()
                    gate?.await()
                    Result.success(albumDetail(srv, id, title = "Version $call", songId = "s-$call"))
                },
                isFreshInLedger = { _, _ -> false },
                isDetailComplete = { it.songs.isNotEmpty() },
                hasDisplayableContent = { it.songs.isNotEmpty() },
                summary = AlbumWithSongs::album,
                matchesRoute = { it.id == key.entityId && it.serverId == key.serverId },
                inMemoryFreshTtlMs = { RouteDetailStateCache.FRESH_TTL_MS },
            )
        }

        // 1. Pre-populated directly in cache (e.g. from QuickPlay expander) -> fresh reopen does 0 network calls!
        cache.putDetail(key, albumDetail(serverA, "alb-1", title = "Expanded V0", songId = "s-0"), AlbumWithSongs::album)
        launchAlbum(force = false)
        engine.awaitPending()
        assertEquals(0, fetchCount.get())
        assertEquals("Expanded V0", cache.snapshot(key, AlbumWithSongs::album).detail?.album?.title)

        // 2. Advance into stale-while-revalidate window -> renders cached content with ZERO skeleton while refreshing
        nowMs.addAndGet(RouteDetailStateCache.FRESH_TTL_MS + 5_000L)
        val swrGate = CompletableDeferred<Unit>()
        gate = swrGate
        launchAlbum(force = false)
        testScheduler.runCurrent()

        val duringSwr = cache.snapshot(key, AlbumWithSongs::album)
        assertNotNull(duringSwr.detail)
        assertEquals("Expanded V0", duringSwr.detail?.album?.title)
        assertFalse("Stale SWR revalidation must NOT flash loading skeleton", duringSwr.isLoading)

        swrGate.complete(Unit)
        engine.awaitPending()
        assertEquals(1, fetchCount.get())
        assertEquals("Version 1", cache.snapshot(key, AlbumWithSongs::album).detail?.album?.title)

        // 3. Reopen inside fresh window -> 0 network calls
        gate = null
        nowMs.addAndGet(30_000L)
        launchAlbum(force = false)
        engine.awaitPending()
        assertEquals(1, fetchCount.get())

        // 4. Explicit pull-to-refresh (force = true) bypasses fresh window
        launchAlbum(force = true)
        engine.awaitPending()
        assertEquals(2, fetchCount.get())
        assertEquals("Version 2", cache.snapshot(key, AlbumWithSongs::album).detail?.album?.title)

        // 5. Mutation invalidation keeps content visible while forcing next open to revalidate
        engine.invalidate(DetailRefreshEngine.DetailType.ALBUM, key)
        assertTrue(cache.hasDetail(key))
        assertEquals(RouteDetailFreshness.STALE_REVALIDATE, cache.evaluateFreshness(key))
        launchAlbum(force = false)
        engine.awaitPending()
        assertEquals(3, fetchCount.get())
        assertEquals("Version 3", cache.snapshot(key, AlbumWithSongs::album).detail?.album?.title)

        // 6. Server logout/account switch invalidation clears engine freshness
        engine.invalidateByServer(serverA)
        cache.invalidateByServer(serverA)
        assertFalse(cache.hasDetail(key))
        launchAlbum(force = false)
        engine.awaitPending()
        assertEquals(4, fetchCount.get())
    }
}
