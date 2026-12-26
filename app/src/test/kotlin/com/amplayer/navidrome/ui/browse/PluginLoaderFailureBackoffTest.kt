package com.amplayer.navidrome.ui.browse

import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.source.PluginCatalogPage
import com.amplayer.navidrome.core.source.PluginCollectionType
import com.amplayer.navidrome.core.source.SourceCapabilities
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.album
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.artist
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.fullCapabilities
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.installedPlugin
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.serverA
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.serverAId
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.serverB
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.serverBId
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.song
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.collections.immutable.ImmutableSet
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentSetOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PluginLoaderFailureBackoffTest {

    @Test
    fun `PluginLoaderFailureBackoff escalates exponentially, caps at max, and resets on clear or scope change`() {
        val backoff = PluginLoaderFailureBackoff(baseDelayMs = 15_000L, maxDelayMs = 60_000L)
        val srv1 = ServerId("plugin:srv-1")
        val srv2 = ServerId("plugin:srv-2")

        assertFalse(backoff.isCoolingDown(srv1, authRevision = 1L, nowMs = 1_000L))

        // Failure 1 -> 15s cooldown
        backoff.recordFailure(srv1, authRevision = 1L, nowMs = 1_000L)
        assertTrue(backoff.isCoolingDown(srv1, authRevision = 1L, nowMs = 1_000L))
        assertTrue(backoff.isCoolingDown(srv1, authRevision = 1L, nowMs = 15_999L))
        assertFalse(backoff.isCoolingDown(srv1, authRevision = 1L, nowMs = 16_000L))

        // Failure 2 -> 30s cooldown
        backoff.recordFailure(srv1, authRevision = 1L, nowMs = 16_000L)
        assertTrue(backoff.isCoolingDown(srv1, authRevision = 1L, nowMs = 45_999L))
        assertFalse(backoff.isCoolingDown(srv1, authRevision = 1L, nowMs = 46_000L))

        // Failure 3 -> 60s cooldown, Failure 4 -> capped at 60s
        backoff.recordFailure(srv1, authRevision = 1L, nowMs = 46_000L)
        assertTrue(backoff.isCoolingDown(srv1, authRevision = 1L, nowMs = 105_999L))
        assertFalse(backoff.isCoolingDown(srv1, authRevision = 1L, nowMs = 106_000L))

        backoff.recordFailure(srv1, authRevision = 1L, nowMs = 106_000L)
        assertTrue(backoff.isCoolingDown(srv1, authRevision = 1L, nowMs = 165_999L))
        assertFalse(backoff.isCoolingDown(srv1, authRevision = 1L, nowMs = 166_000L))

        // authRevision change clears backoff immediately
        backoff.recordFailure(srv1, authRevision = 1L, nowMs = 200_000L)
        assertFalse(backoff.isCoolingDown(srv1, authRevision = 2L, nowMs = 200_500L))

        // serverId change clears backoff immediately
        backoff.recordFailure(srv1, authRevision = 2L, nowMs = 201_000L)
        assertFalse(backoff.isCoolingDown(srv2, authRevision = 2L, nowMs = 201_500L))

        // Explicit clear resets immediately
        backoff.recordFailure(srv2, authRevision = 2L, nowMs = 202_000L)
        backoff.clear()
        assertFalse(backoff.isCoolingDown(srv2, authRevision = 2L, nowMs = 202_100L))
    }

    @Test
    fun `saved albums and followed artists loaders back off on failure, bypass on force, and reset on success or auth change`() =
        runTest(StandardTestDispatcher()) {
            val nowMs = AtomicLong(10_000L)
            val albumCalls = AtomicInteger(0)
            val artistCalls = AtomicInteger(0)
            var failAlbums = true
            var failArtists = true

            val pmHolder = FakePluginManagerHolder(
                initialPlugins = listOf(installedPlugin(serverAId, loggedIn = true, accountId = "acc-1")),
                initialAuthRevision = 1L,
            )
            val source = object : FakePluginMusicSource(serverAId, fullCapabilities) {
                override suspend fun getUserSavedAlbums(page: Int): Result<PluginCatalogPage<Album>> {
                    albumCalls.incrementAndGet()
                    return if (failAlbums) {
                        Result.failure(IOException("Invalid JSON"))
                    } else {
                        Result.success(PluginCatalogPage(persistentListOf(album("al-1", serverAId)), page = 1, isEnd = true))
                    }
                }

                override suspend fun getUserFollowedArtists(page: Int): Result<PluginCatalogPage<Artist>> {
                    artistCalls.incrementAndGet()
                    return if (failArtists) {
                        Result.failure(IOException("Invalid JSON"))
                    } else {
                        Result.success(PluginCatalogPage(persistentListOf(artist("ar-1")), page = 1, isEnd = true))
                    }
                }
            }
            val h = createPluginCoordinatorHarness(
                sources = listOf(source),
                initialServer = serverA,
                pluginManagerHolder = pmHolder,
                clockMs = { nowMs.get() },
                startObservers = false,
            )
            try {
                // Initial failures at t = 10_000 -> 15s cooldown
                h.coordinator.ensurePluginSavedAlbumsLoaded(force = false)
                h.coordinator.ensurePluginFollowedArtistsLoaded(force = false)
                advanceUntilIdle()
                assertEquals(1, albumCalls.get())
                assertEquals(1, artistCalls.get())

                // Rapid navigation re-triggers 2s later are suppressed by failure cooldown
                nowMs.set(12_000L)
                h.coordinator.ensurePluginSavedAlbumsLoaded(force = false)
                h.coordinator.ensurePluginFollowedArtistsLoaded(force = false)
                advanceUntilIdle()
                assertEquals(1, albumCalls.get())
                assertEquals(1, artistCalls.get())

                // After 15s cooldown expires, non-force retries once -> fails again -> 30s backoff
                nowMs.set(25_000L)
                h.coordinator.ensurePluginSavedAlbumsLoaded(force = false)
                h.coordinator.ensurePluginFollowedArtistsLoaded(force = false)
                advanceUntilIdle()
                assertEquals(2, albumCalls.get())
                assertEquals(2, artistCalls.get())

                // Still cooling down at +20s (within 30s window)
                nowMs.set(45_000L)
                h.coordinator.ensurePluginSavedAlbumsLoaded(force = false)
                h.coordinator.ensurePluginFollowedArtistsLoaded(force = false)
                advanceUntilIdle()
                assertEquals(2, albumCalls.get())
                assertEquals(2, artistCalls.get())

                // Explicit force = true bypasses cooldown immediately; success clears backoff
                failAlbums = false
                failArtists = false
                h.coordinator.ensurePluginSavedAlbumsLoaded(force = true)
                h.coordinator.ensurePluginFollowedArtistsLoaded(force = true)
                advanceUntilIdle()
                assertEquals(3, albumCalls.get())
                assertEquals(3, artistCalls.get())
                assertEquals(listOf("al-1"), h.coordinator.pluginLibraryState.value.savedAlbums.map { it.id })
                assertEquals(listOf("ar-1"), h.coordinator.pluginLibraryState.value.followedArtists.map { it.id })

                // Subsequent failure after success restarts from base 15s window, and authRevision change clears it immediately
                failAlbums = true
                failArtists = true
                h.coordinator.updateState {
                    it.copy(
                        savedAlbums = persistentListOf(),
                        albumsPage = 0,
                        savedAlbumsSavedAtMs = 0L,
                        followedArtists = persistentListOf(),
                        artistsPage = 0,
                        followedArtistsSavedAtMs = 0L,
                    )
                }
                nowMs.set(50_000L)
                h.coordinator.ensurePluginSavedAlbumsLoaded(force = false)
                h.coordinator.ensurePluginFollowedArtistsLoaded(force = false)
                advanceUntilIdle()
                assertEquals(4, albumCalls.get())
                assertEquals(4, artistCalls.get())

                // authRevision bump bypasses previous account's cooldown
                pmHolder.updateAccount(serverAId, loggedIn = true, accountId = "acc-2", bumpRevision = true)
                h.coordinator.updateState { it.copy(authRevision = 2L) }
                nowMs.set(51_000L)
                h.coordinator.ensurePluginSavedAlbumsLoaded(force = false)
                h.coordinator.ensurePluginFollowedArtistsLoaded(force = false)
                advanceUntilIdle()
                assertEquals(5, albumCalls.get())
                assertEquals(5, artistCalls.get())
            } finally {
                h.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }

    @Test
    fun `liked songs and likedSongIds share dedup and failure cooldown across root and home account sync`() =
        runTest(StandardTestDispatcher()) {
            val nowMs = AtomicLong(5_000L)
            val likedSongsCalls = AtomicInteger(0)
            val likedIdsCalls = AtomicInteger(0)
            var failSongs = true
            var failIds = true
            val inFlightIdsGate = CompletableDeferred<Result<ImmutableSet<String>>>()
            var gateFirstIdsCall = true

            val caps = SourceCapabilities.PLUGIN_DEFAULT.copy(
                supportsUserAuth = true,
                supportsUserLikedSongs = true,
            )
            val sourceA = object : FakePluginMusicSource(serverAId, caps) {
                override suspend fun getUserLikedSongs(page: Int): Result<PluginCatalogPage<Song>> {
                    likedSongsCalls.incrementAndGet()
                    return if (failSongs) {
                        Result.failure(IOException("Invalid JSON"))
                    } else {
                        Result.success(PluginCatalogPage(persistentListOf(song("s-1")), page = 1, isEnd = true))
                    }
                }

                override suspend fun getUserLikedSongIds(): Result<ImmutableSet<String>> {
                    likedIdsCalls.incrementAndGet()
                    if (gateFirstIdsCall) {
                        gateFirstIdsCall = false
                        return inFlightIdsGate.await()
                    }
                    return if (failIds) {
                        Result.failure(IOException("Invalid JSON"))
                    } else {
                        Result.success(persistentSetOf("s-1", "s-2"))
                    }
                }
            }
            val sourceB = object : FakePluginMusicSource(serverBId, caps) {
                override suspend fun getUserLikedSongIds(): Result<ImmutableSet<String>> {
                    likedIdsCalls.incrementAndGet()
                    return Result.success(persistentSetOf("b-1"))
                }
            }
            val pmHolder = FakePluginManagerHolder(
                initialPlugins = listOf(
                    installedPlugin(serverAId, loggedIn = true, accountId = "acc-1"),
                    installedPlugin(serverBId, loggedIn = true, accountId = "acc-b"),
                ),
                initialAuthRevision = 1L,
            )
            val h = createPluginCoordinatorHarness(
                sources = listOf(sourceA, sourceB),
                initialServer = serverA,
                pluginManagerHolder = pmHolder,
                clockMs = { nowMs.get() },
                startObservers = false,
            )
            try {
                // 1. Concurrent launchPluginHomeAccountData + ensurePluginLibraryRootLoaded coalesce into 1 getUserLikedSongIds call
                h.coordinator.launchPluginHomeAccountData(serverAId, h.initialEpoch, force = false)
                runCurrent()
                h.coordinator.ensurePluginLibraryRootLoaded(force = false)
                runCurrent()
                assertEquals(1, likedIdsCalls.get())

                // First call fails -> activates 15s failure cooldown for BOTH root and home entry points
                inFlightIdsGate.complete(Result.failure(IOException("Invalid JSON")))
                advanceUntilIdle()

                nowMs.set(7_000L)
                h.coordinator.ensurePluginLibraryRootLoaded(force = false)
                h.coordinator.launchPluginHomeAccountData(serverAId, h.initialEpoch, force = false)
                advanceUntilIdle()
                assertEquals(1, likedIdsCalls.get())

                // 2. Liked songs page 1 also backs off on failure and bypasses on force = true
                h.coordinator.ensurePluginLikedSongsLoaded(force = false)
                advanceUntilIdle()
                assertEquals(1, likedSongsCalls.get())

                nowMs.set(9_000L)
                h.coordinator.ensurePluginLikedSongsLoaded(force = false)
                advanceUntilIdle()
                assertEquals(1, likedSongsCalls.get())

                failSongs = false
                h.coordinator.ensurePluginLikedSongsLoaded(force = true)
                advanceUntilIdle()
                assertEquals(2, likedSongsCalls.get())
                assertEquals(listOf("s-1"), h.coordinator.pluginLibraryState.value.likedSongs.map { it.id })

                // 3. Explicit force = true bypasses likedSongIds cooldown and clears backoff on success
                failIds = false
                h.coordinator.launchPluginHomeAccountData(serverAId, h.initialEpoch, force = true)
                advanceUntilIdle()
                assertEquals(2, likedIdsCalls.get())
                assertTrue(h.coordinator.pluginLibraryState.value.hasLoadedLikedSongIds)
                assertTrue("s-2" in h.coordinator.pluginLibraryState.value.likedSongIds)

                // 4. Switching serverId clears failure cooldown immediately
                failIds = true
                h.coordinator.updateState { it.copy(hasLoadedLikedSongIds = false) }
                nowMs.set(10_000L)
                h.coordinator.ensurePluginLibraryRootLoaded(force = false)
                advanceUntilIdle()
                assertEquals(3, likedIdsCalls.get())

                h.activeServer.value = serverB
                h.sessionCoordinator.activateServerSession(serverBId, isLocalFolder = false) {}
                h.coordinator.updateState {
                    it.copy(serverId = serverBId, authRevision = 1L, isLoggedIn = true, hasLoadedLikedSongIds = false)
                }
                nowMs.set(11_000L)
                h.coordinator.ensurePluginLibraryRootLoaded(force = false)
                advanceUntilIdle()
                assertEquals(4, likedIdsCalls.get())
                assertTrue("b-1" in h.coordinator.pluginLibraryState.value.likedSongIds)
            } finally {
                h.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }

    @Test
    fun `PluginCollectionSavedCheckCache applies short failure cooldown, ignores cancellation, and clears on invalidate`() =
        runTest {
            val nowMs = AtomicLong(10_000L)
            val cache = PluginCollectionSavedCheckCache(
                clockMs = { nowMs.get() },
                failureCooldownMs = 20_000L,
            )
            val calls = AtomicInteger(0)
            val key = SavedCheckKey(serverAId, authRevision = 1L, PluginCollectionType.ALBUM, "al-1")

            // 1. Null result (plugin error swallowed by getOrNull) enters 20s failure cooldown
            assertNull(cache.checkOrJoin(key, ttlMs = 60_000L) { calls.incrementAndGet(); null })
            assertEquals(1, calls.get())
            assertNull(cache.getFresh(key, ttlMs = 60_000L))

            nowMs.set(25_000L)
            assertNull(cache.checkOrJoin(key, ttlMs = 60_000L) { calls.incrementAndGet(); true })
            assertEquals(1, calls.get())

            // 2. Mutation invalidate clears failure cooldown immediately
            cache.invalidate(serverAId, PluginCollectionType.ALBUM, "al-1")
            assertEquals(true, cache.checkOrJoin(key, ttlMs = 60_000L) { calls.incrementAndGet(); true })
            assertEquals(2, calls.get())

            // 3. Failure cooldown expires naturally after 20s
            cache.invalidate(serverAId, PluginCollectionType.ALBUM, "al-1")
            assertNull(cache.checkOrJoin(key, ttlMs = 60_000L) { calls.incrementAndGet(); null })
            assertEquals(3, calls.get())

            nowMs.set(45_000L)
            assertEquals(false, cache.checkOrJoin(key, ttlMs = 60_000L) { calls.incrementAndGet(); false })
            assertEquals(4, calls.get())

            // 4. Cancellation does NOT record failure cooldown
            val cancelKey = SavedCheckKey(serverAId, authRevision = 1L, PluginCollectionType.ARTIST, "ar-1")
            val started = CompletableDeferred<Unit>()
            val job = async {
                cache.checkOrJoin(cancelKey, ttlMs = 60_000L) {
                    calls.incrementAndGet()
                    started.complete(Unit)
                    CompletableDeferred<Boolean?>().await()
                }
            }
            started.await()
            job.cancel(CancellationException("route left"))
            try {
                job.await()
            } catch (_: CancellationException) {
                // Expected cancellation
            }
            assertEquals(true, cache.checkOrJoin(cancelKey, ttlMs = 60_000L) { calls.incrementAndGet(); true })
            assertEquals(6, calls.get())
        }
}
