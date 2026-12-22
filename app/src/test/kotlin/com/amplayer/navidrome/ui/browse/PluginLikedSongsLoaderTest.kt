package com.amplayer.navidrome.ui.browse

import com.amplayer.navidrome.core.model.CacheResourceKind
import com.amplayer.navidrome.core.model.CacheRuntimePolicy
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.source.PluginCatalogPage
import com.amplayer.navidrome.core.source.PluginErrorCode
import com.amplayer.navidrome.core.source.PluginSourceException
import com.amplayer.navidrome.core.source.PluginUserPlaylistsPage
import com.amplayer.navidrome.core.source.SourceCapabilities
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.album
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.fullCapabilities
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.installedPlugin
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.playlist
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.serverA
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.serverAId
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.song
import com.amplayer.navidrome.ui.plugin.PluginErrorRemediation
import com.amplayer.navidrome.ui.plugin.PluginLibraryState
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.collections.immutable.ImmutableSet
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentSetOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PluginLikedSongsLoaderTest {

    @Test
    fun `ensurePluginLibraryRootLoaded likedSongIds fetch must not leak account 1 ids into account 2 after account switch`() =
        runTest(StandardTestDispatcher()) {
            val acc1IdsStarted = CompletableDeferred<Unit>()
            val acc1IdsGate = CompletableDeferred<Result<ImmutableSet<String>>>()
            val acc1IdsCancelled = CompletableDeferred<Boolean>()
            val pmHolder = FakePluginManagerHolder(
                initialPlugins = listOf(installedPlugin(serverAId, loggedIn = true, accountId = "acc-1")),
                initialAuthRevision = 1L,
            )
            val likedIdsOnlyCaps = SourceCapabilities.PLUGIN_DEFAULT.copy(
                supportsUserAuth = true,
                supportsUserLikedSongs = true,
            )
            val source = object : FakePluginMusicSource(serverAId, likedIdsOnlyCaps) {
                override suspend fun getUserLikedSongIds(): Result<ImmutableSet<String>> =
                    if (pmHolder.accountScopeFor(serverAId) == "acc-1") {
                        acc1IdsStarted.complete(Unit)
                        try {
                            acc1IdsGate.await()
                        } catch (ce: kotlinx.coroutines.CancellationException) {
                            acc1IdsCancelled.complete(true)
                            throw ce
                        }
                    } else {
                        Result.success(persistentSetOf("acc2-fresh-id"))
                    }
            }
            val h = createPluginCoordinatorHarness(
                sources = listOf(source),
                initialServer = serverA,
                pluginManagerHolder = pmHolder,
                startObservers = true,
            )
            try {
                runCurrent()
                h.coordinator.ensurePluginLibraryRootLoaded(force = true)
                runCurrent()
                acc1IdsStarted.await()

                // Same serverId switches from Account 1 to Account 2 -> cancelPluginLibraryJobs cancels tracked likedSongIdsJob.
                pmHolder.updateAccount(serverAId, loggedIn = false, accountId = null, bumpRevision = true)
                runCurrent()
                assertTrue("cancelPluginLibraryJobs must cancel tracked likedSongIds job", acc1IdsCancelled.isCompleted)

                pmHolder.updateAccount(serverAId, loggedIn = true, accountId = "acc-2", bumpRevision = true)
                advanceUntilIdle()
                assertEquals(3L, h.coordinator.pluginLibraryState.value.authRevision)

                acc1IdsGate.complete(Result.success(persistentSetOf("acc1-secret-liked-id")))
                advanceUntilIdle()

                assertFalse(
                    "Account 1 likedSongIds must not leak into Account 2 state",
                    "acc1-secret-liked-id" in h.coordinator.pluginLibraryState.value.likedSongIds,
                )
                assertTrue("acc2-fresh-id" in h.coordinator.pluginLibraryState.value.likedSongIds)
            } finally {
                h.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }

    @Test
    fun `non-cancellable late likedSongIds from account 1 and home account sync are both rejected after authRevision bump`() =
        runTest(StandardTestDispatcher()) {
            val rootIdsStarted = CompletableDeferred<Unit>()
            val rootIdsGate = CompletableDeferred<Result<ImmutableSet<String>>>()
            val pmHolder = FakePluginManagerHolder(
                initialPlugins = listOf(installedPlugin(serverAId, loggedIn = true, accountId = "acc-1")),
                initialAuthRevision = 1L,
            )
            val likedIdsOnlyCaps = SourceCapabilities.PLUGIN_DEFAULT.copy(
                supportsUserAuth = true,
                supportsUserLikedSongs = true,
            )
            val source = object : FakePluginMusicSource(serverAId, likedIdsOnlyCaps) {
                override suspend fun getUserLikedSongIds(): Result<ImmutableSet<String>> {
                    rootIdsStarted.complete(Unit)
                    return withContext(NonCancellable) { rootIdsGate.await() }
                }
            }
            val h = createPluginCoordinatorHarness(
                sources = listOf(source),
                initialServer = serverA,
                pluginManagerHolder = pmHolder,
                startObservers = false,
            )
            try {
                h.coordinator.launchPluginHomeAccountData(serverAId, h.initialEpoch, force = true)
                runCurrent()
                rootIdsStarted.await()

                // Auth revision bumps before observer cancellation.
                pmHolder.updateAccount(serverAId, loggedIn = true, accountId = "acc-2", bumpRevision = true)
                rootIdsGate.complete(Result.success(persistentSetOf("acc1-home-leaked-id")))
                advanceUntilIdle()

                assertFalse("acc1-home-leaked-id" in h.coordinator.pluginLibraryState.value.likedSongIds)
                assertFalse(h.coordinator.pluginLibraryState.value.hasLoadedLikedSongIds)
            } finally {
                h.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }

    @Test
    fun `account switch between state update and snapshot write and authRevision bump before cancel block stale liked songs`() =
        runTest(StandardTestDispatcher()) {
            val calls = AtomicInteger(0)
            val req1Started = CompletableDeferred<Unit>()
            val req1Gate = CompletableDeferred<Result<PluginCatalogPage<Song>>>()
            val req2Started = CompletableDeferred<Unit>()
            val req2Gate = CompletableDeferred<Result<PluginCatalogPage<Song>>>()
            val pmHolder = FakePluginManagerHolder(
                initialPlugins = listOf(installedPlugin(serverAId, loggedIn = true, accountId = "acc-1")),
                initialAuthRevision = 1L,
            )
            val storage = AccountScopedFakeSnapshotStorage(
                resolveAccountScope = { sid -> pmHolder.accountScopeFor(sid) },
            )
            val source = object : FakePluginMusicSource(serverAId, fullCapabilities) {
                override suspend fun getUserLikedSongs(page: Int): Result<PluginCatalogPage<Song>> =
                    if (calls.incrementAndGet() == 1) {
                        req1Started.complete(Unit)
                        req1Gate.await()
                    } else {
                        req2Started.complete(Unit)
                        req2Gate.await()
                    }
            }
            var triggerAccountSwitchOnClock = false
            lateinit var h: PluginCoordinatorTestHarness
            h = createPluginCoordinatorHarness(
                sources = listOf(source),
                initialServer = serverA,
                pluginManagerHolder = pmHolder,
                snapshotStorage = storage,
                clockMs = {
                    if (triggerAccountSwitchOnClock) {
                        triggerAccountSwitchOnClock = false
                        pmHolder.updateAccount(serverAId, loggedIn = true, accountId = "acc-2", bumpRevision = true)
                        h.coordinator.cancelPluginLibraryJobs()
                        h.coordinator.updateState {
                            PluginLibraryState(
                                serverId = serverAId,
                                authRevision = 2L,
                                isLoggedIn = true,
                                supportsUserAuth = true,
                                capabilities = fullCapabilities,
                            )
                        }
                    }
                    20_000L
                },
                startObservers = false,
            )
            try {
                // 1. Account switch at clockMs between state update and snapshot save writes 0 snapshots into Account 2.
                h.coordinator.ensurePluginLikedSongsLoaded(force = true)
                runCurrent()
                req1Started.await()

                triggerAccountSwitchOnClock = true
                req1Gate.complete(
                    Result.success(
                        PluginCatalogPage(
                            items = persistentListOf(song("acc1-private-song", serverAId)),
                            page = 1,
                            isEnd = true,
                        ),
                    ),
                )
                advanceUntilIdle()

                assertTrue(h.coordinator.pluginLibraryState.value.likedSongs.isEmpty())
                assertNull(storage.likedSongsFor(serverAId, "acc-2"))
                assertEquals(0, storage.likedSongsSaveCalls.get())

                // 2. authRevision bump before observer cancellation blocks stale write for Account 2 -> Account 3.
                h.coordinator.ensurePluginLikedSongsLoaded(force = true)
                runCurrent()
                req2Started.await()

                pmHolder.updateAccount(serverAId, loggedIn = true, accountId = "acc-3", bumpRevision = true)
                req2Gate.complete(
                    Result.success(
                        PluginCatalogPage(
                            items = persistentListOf(song("acc2-stale-song", serverAId)),
                            page = 1,
                            isEnd = true,
                        ),
                    ),
                )
                advanceUntilIdle()

                assertTrue(h.coordinator.pluginLibraryState.value.likedSongs.isEmpty())
                assertFalse(h.coordinator.pluginLibraryState.value.isLoadingLikedSongs)
                assertNull(storage.likedSongsFor(serverAId, "acc-3"))
                assertEquals(0, storage.likedSongsSaveCalls.get())
            } finally {
                h.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }

    @Test
    fun `hydrated page 1 background refresh preserves visible liked songs without flashing loading and preserves effectiveLikedSongCount`() =
        runTest(StandardTestDispatcher()) {
            val nowMs = AtomicLong(10_000L)
            val refreshStarted = CompletableDeferred<Unit>()
            val refreshGate = CompletableDeferred<Result<PluginCatalogPage<Song>>>()
            val source = object : FakePluginMusicSource(serverAId, fullCapabilities) {
                override suspend fun getUserLikedSongs(page: Int): Result<PluginCatalogPage<Song>> {
                    refreshStarted.complete(Unit)
                    return refreshGate.await()
                }
            }
            val h = createPluginCoordinatorHarness(
                sources = listOf(source),
                clockMs = { nowMs.get() },
            )
            try {
                h.coordinator.updateState {
                    it.mergePlaylistsPage(
                        PluginUserPlaylistsPage(
                            likedPlaylist = playlist("pl-liked", serverAId, songCount = 452),
                            page = 1,
                            isEnd = true,
                        ),
                        savedAtEpochMs = 1L,
                    ).mergeLikedSongsPage(
                        PluginCatalogPage(
                            items = persistentListOf(song("hydrated-s1")),
                            page = 1,
                            isEnd = false,
                        ),
                        savedAtEpochMs = 1L,
                    )
                }
                val favTtlMs = CacheRuntimePolicy.ttlMs(CacheResourceKind.FAVORITES_AND_PLAYLISTS)
                nowMs.set(favTtlMs + 10_000L)

                h.coordinator.ensurePluginLikedSongsLoaded(force = false)
                assertFalse(
                    "Hydrated page 1 refresh must not flash isLoadingLikedSongs",
                    h.coordinator.pluginLibraryState.value.isLoadingLikedSongs,
                )
                assertEquals(listOf("hydrated-s1"), h.coordinator.pluginLibraryState.value.likedSongs.map { it.id })

                runCurrent()
                refreshStarted.await()
                assertFalse(h.coordinator.pluginLibraryState.value.isLoadingLikedSongs)

                refreshGate.complete(
                    Result.success(
                        PluginCatalogPage(
                            items = persistentListOf(song("fresh-s1"), song("fresh-s2")),
                            page = 1,
                            isEnd = false,
                        ),
                    ),
                )
                advanceUntilIdle()

                with(h.coordinator.pluginLibraryState.value) {
                    assertFalse(isLoadingLikedSongs)
                    assertEquals(listOf("fresh-s1", "fresh-s2"), likedSongs.map { it.id })
                    assertTrue(likedSongs.all { it.isStarred })
                    assertTrue("fresh-s1" in likedSongIds && "fresh-s2" in likedSongIds)
                    assertEquals(452, effectiveLikedSongCount)
                    assertEquals(nowMs.get(), likedSongsSavedAtMs)
                }
                assertEquals(1, h.snapshotStorage.likedSongsSaveCalls.get())
            } finally {
                h.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }

    @Test
    fun `page 2 failure preserves page 1 retry appends without overwriting page 1 snapshot and duplicate page halts`() =
        runTest(StandardTestDispatcher()) {
            val page2Attempts = AtomicInteger(0)
            val totalCalls = AtomicInteger(0)
            val source = object : FakePluginMusicSource(serverAId, fullCapabilities) {
                override suspend fun getUserLikedSongs(page: Int): Result<PluginCatalogPage<Song>> {
                    totalCalls.incrementAndGet()
                    return when (page) {
                        1 -> Result.success(
                            PluginCatalogPage(
                                items = persistentListOf(song("s-1"), song("s-2")),
                                page = 1,
                                isEnd = false,
                            ),
                        )
                        2 -> if (page2Attempts.incrementAndGet() == 1) {
                            Result.failure(PluginSourceException(PluginErrorCode.AUTH_EXPIRED, "session expired"))
                        } else {
                            Result.success(
                                PluginCatalogPage(
                                    items = persistentListOf(song("s-2"), song("s-3")),
                                    page = 2,
                                    isEnd = false,
                                ),
                            )
                        }
                        3 -> Result.success(
                            PluginCatalogPage(
                                items = persistentListOf(song("s-1"), song("s-3")),
                                page = 3,
                                isEnd = false,
                            ),
                        )
                        else -> error("Unexpected page $page")
                    }
                }
            }
            val h = createPluginCoordinatorHarness(listOf(source))
            try {
                h.coordinator.ensurePluginLikedSongsLoaded(force = false)
                advanceUntilIdle()
                assertEquals(listOf("s-1", "s-2"), h.coordinator.pluginLibraryState.value.likedSongs.map { it.id })
                assertEquals(1, h.coordinator.pluginLibraryState.value.likedSongsPage)
                assertFalse(h.coordinator.pluginLibraryState.value.likedSongsEnd)
                assertEquals(1, h.snapshotStorage.likedSongsSaveCalls.get())

                h.coordinator.loadMorePluginLikedSongs()
                advanceUntilIdle()
                with(h.coordinator.pluginLibraryState.value) {
                    assertEquals(listOf("s-1", "s-2"), likedSongs.map { it.id })
                    assertEquals(1, likedSongsPage)
                    assertFalse(likedSongsEnd)
                    assertFalse(isLoadingLikedSongs)
                    assertNotNull(likedSongsError)
                    assertEquals(PluginErrorRemediation.SIGN_IN, likedSongsRemediation)
                }

                h.coordinator.loadMorePluginLikedSongs()
                advanceUntilIdle()
                with(h.coordinator.pluginLibraryState.value) {
                    assertEquals(listOf("s-1", "s-2", "s-3"), likedSongs.map { it.id })
                    assertTrue(setOf("s-1", "s-2", "s-3").all { it in likedSongIds })
                    assertEquals(2, likedSongsPage)
                    assertFalse(likedSongsEnd)
                    assertNull(likedSongsError)
                    assertNull(likedSongsRemediation)
                }
                assertEquals(1, h.snapshotStorage.likedSongsSaveCalls.get())
                assertEquals(
                    listOf("s-1", "s-2"),
                    h.snapshotStorage.likedSongsFor(serverAId, "acc-1")?.data?.items?.map { it.id },
                )

                h.coordinator.loadMorePluginLikedSongs()
                advanceUntilIdle()
                with(h.coordinator.pluginLibraryState.value) {
                    assertEquals(listOf("s-1", "s-2", "s-3"), likedSongs.map { it.id })
                    assertEquals(3, likedSongsPage)
                    assertTrue(likedSongsEnd)
                }
                val callsAtEnd = totalCalls.get()
                h.coordinator.loadMorePluginLikedSongs()
                advanceUntilIdle()
                assertEquals("loadMore after likedSongsEnd must be a no-op", callsAtEnd, totalCalls.get())
            } finally {
                h.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }

    @Test
    fun `cancelLikedSongsJob pre-body invokeOnCompletion and overlapping force refresh isolate liked songs cleanly`() =
        runTest(StandardTestDispatcher()) {
            val calls = AtomicInteger(0)
            val req1Started = CompletableDeferred<Unit>()
            val req1Gate = CompletableDeferred<Result<PluginCatalogPage<Song>>>()
            val req2Started = CompletableDeferred<Unit>()
            val req2Gate = CompletableDeferred<Result<PluginCatalogPage<Song>>>()
            val req3Started = CompletableDeferred<Unit>()
            val req3Gate = CompletableDeferred<Result<PluginCatalogPage<Song>>>()

            val source = object : FakePluginMusicSource(serverAId, fullCapabilities) {
                override suspend fun getUserLikedSongs(page: Int): Result<PluginCatalogPage<Song>> =
                    when (calls.incrementAndGet()) {
                        1 -> {
                            req1Started.complete(Unit)
                            withContext(NonCancellable) { req1Gate.await() }
                        }
                        2 -> {
                            req2Started.complete(Unit)
                            withContext(NonCancellable) { req2Gate.await() }
                        }
                        else -> {
                            req3Started.complete(Unit)
                            req3Gate.await()
                        }
                    }
            }
            val h = createPluginCoordinatorHarness(listOf(source))
            try {
                h.coordinator.updateState {
                    it.copy(likedSongIds = persistentSetOf("existing-id"))
                        .mergeSavedAlbumsPage(
                            PluginCatalogPage(items = persistentListOf(album("keep-al")), page = 1, isEnd = true),
                            savedAtEpochMs = 5_000L,
                        )
                }

                // 1. Pre-body cancellation before runCurrent() clears isLoadingLikedSongs via invokeOnCompletion (0 source calls).
                h.coordinator.ensurePluginLikedSongsLoaded(force = false)
                assertTrue(h.coordinator.pluginLibraryState.value.isLoadingLikedSongs)
                h.coordinatorScope.coroutineContext[Job]!!.cancelChildren()
                advanceUntilIdle()
                assertEquals(0, calls.get())
                assertFalse(h.coordinator.pluginLibraryState.value.isLoadingLikedSongs)

                // 2. cancelLikedSongsJob clears isLoadingLikedSongs immediately and ignores late result without touching likedSongIds or albums.
                h.coordinator.ensurePluginLikedSongsLoaded(force = false)
                runCurrent()
                req1Started.await()
                assertTrue(h.coordinator.pluginLibraryState.value.isLoadingLikedSongs)

                h.coordinator.cancelLikedSongsJob()
                assertFalse(h.coordinator.pluginLibraryState.value.isLoadingLikedSongs)

                req1Gate.complete(
                    Result.success(PluginCatalogPage(items = persistentListOf(song("late-cancelled")), page = 1, isEnd = true)),
                )
                advanceUntilIdle()
                assertTrue(h.coordinator.pluginLibraryState.value.likedSongs.isEmpty())
                assertEquals(persistentSetOf("existing-id"), h.coordinator.pluginLibraryState.value.likedSongIds)
                assertEquals(listOf("keep-al"), h.coordinator.pluginLibraryState.value.savedAlbums.map { it.id })

                // 3. Overlapping force refresh: req3 cancels req2 -> req2 late failure + finally must not clear req3 loading.
                h.coordinator.ensurePluginLikedSongsLoaded(force = false)
                runCurrent()
                req2Started.await()
                assertTrue(h.coordinator.pluginLibraryState.value.isLoadingLikedSongs)

                h.coordinator.ensurePluginLikedSongsLoaded(force = true)
                runCurrent()
                req3Started.await()
                assertTrue(h.coordinator.pluginLibraryState.value.isLoadingLikedSongs)

                req2Gate.complete(Result.failure(IOException("stale-req2-error")))
                runCurrent()
                assertTrue(h.coordinator.pluginLibraryState.value.isLoadingLikedSongs)
                assertNull(h.coordinator.pluginLibraryState.value.likedSongsError)

                req3Gate.complete(
                    Result.success(PluginCatalogPage(items = persistentListOf(song("fresh-req3")), page = 1, isEnd = true)),
                )
                advanceUntilIdle()
                assertFalse(h.coordinator.pluginLibraryState.value.isLoadingLikedSongs)
                assertEquals(listOf("fresh-req3"), h.coordinator.pluginLibraryState.value.likedSongs.map { it.id })
            } finally {
                h.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }
}
