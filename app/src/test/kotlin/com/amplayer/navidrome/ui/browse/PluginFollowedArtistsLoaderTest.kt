package com.amplayer.navidrome.ui.browse

import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.CacheResourceKind
import com.amplayer.navidrome.core.model.CacheRuntimePolicy
import com.amplayer.navidrome.core.source.PluginCatalogPage
import com.amplayer.navidrome.core.source.PluginErrorCode
import com.amplayer.navidrome.core.source.PluginSourceException
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.album
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.artist
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.fullCapabilities
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.installedPlugin
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.serverA
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.serverAId
import com.amplayer.navidrome.ui.plugin.PluginErrorRemediation
import com.amplayer.navidrome.ui.plugin.PluginLibraryState
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.collections.immutable.persistentListOf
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
class PluginFollowedArtistsLoaderTest {

    private fun namedArtist(id: String, name: String): Artist = Artist(
        id = id,
        serverId = serverAId,
        name = name,
    )

    @Test
    fun `account switch between state update and snapshot write must not leak account 1 followed artists into account 2 scope`() =
        runTest(StandardTestDispatcher()) {
            val acc1ArtistsStarted = CompletableDeferred<Unit>()
            val acc1ArtistsGate = CompletableDeferred<Result<PluginCatalogPage<Artist>>>()
            val pmHolder = FakePluginManagerHolder(
                initialPlugins = listOf(installedPlugin(serverAId, loggedIn = true, accountId = "acc-1")),
                initialAuthRevision = 1L,
            )
            val storage = AccountScopedFakeSnapshotStorage(
                resolveAccountScope = { sid -> pmHolder.accountScopeFor(sid) },
            )
            val source = object : FakePluginMusicSource(serverAId, fullCapabilities) {
                override suspend fun getUserFollowedArtists(page: Int): Result<PluginCatalogPage<Artist>> {
                    acc1ArtistsStarted.complete(Unit)
                    return acc1ArtistsGate.await()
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
                h.coordinator.ensurePluginFollowedArtistsLoaded(force = true)
                runCurrent()
                acc1ArtistsStarted.await()

                triggerAccountSwitchOnClock = true
                acc1ArtistsGate.complete(
                    Result.success(
                        PluginCatalogPage(
                            items = persistentListOf(artist("acc1-private-ar", serverAId)),
                            page = 1,
                            isEnd = true,
                        ),
                    ),
                )
                advanceUntilIdle()

                assertTrue(
                    "Account 2 in-memory state must not contain Account 1 followed artists",
                    h.coordinator.pluginLibraryState.value.followedArtists.isEmpty(),
                )
                assertNull(
                    "Stale Account 1 followed artist must not be written into Account 2 snapshot scope",
                    storage.followedArtistsFor(serverAId, "acc-2"),
                )
                assertEquals(0, storage.followedArtistsSaveCalls.get())
            } finally {
                h.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }

    @Test
    fun `authRevision bump before observer cancellation still blocks stale followed artists state and snapshot write`() =
        runTest(StandardTestDispatcher()) {
            val started = CompletableDeferred<Unit>()
            val gate = CompletableDeferred<Result<PluginCatalogPage<Artist>>>()
            val pmHolder = FakePluginManagerHolder(
                initialPlugins = listOf(installedPlugin(serverAId, loggedIn = true, accountId = "acc-1")),
                initialAuthRevision = 1L,
            )
            val storage = AccountScopedFakeSnapshotStorage(
                resolveAccountScope = { sid -> pmHolder.accountScopeFor(sid) },
            )
            val source = object : FakePluginMusicSource(serverAId, fullCapabilities) {
                override suspend fun getUserFollowedArtists(page: Int): Result<PluginCatalogPage<Artist>> {
                    started.complete(Unit)
                    return gate.await()
                }
            }
            val h = createPluginCoordinatorHarness(
                sources = listOf(source),
                initialServer = serverA,
                pluginManagerHolder = pmHolder,
                snapshotStorage = storage,
                startObservers = false,
            )
            try {
                h.coordinator.ensurePluginFollowedArtistsLoaded(force = true)
                runCurrent()
                started.await()

                pmHolder.updateAccount(serverAId, loggedIn = true, accountId = "acc-2", bumpRevision = true)
                gate.complete(
                    Result.success(
                        PluginCatalogPage(
                            items = persistentListOf(artist("acc1-stale-ar", serverAId)),
                            page = 1,
                            isEnd = true,
                        ),
                    ),
                )
                advanceUntilIdle()

                assertTrue(h.coordinator.pluginLibraryState.value.followedArtists.isEmpty())
                assertFalse(h.coordinator.pluginLibraryState.value.isLoadingArtists)
                assertNull(storage.followedArtistsFor(serverAId, "acc-2"))
                assertEquals(0, storage.followedArtistsSaveCalls.get())
            } finally {
                h.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }

    @Test
    fun `hydrated page 1 background refresh preserves visible artists without flashing loading and updates sorted letter index`() =
        runTest(StandardTestDispatcher()) {
            val nowMs = AtomicLong(10_000L)
            val refreshStarted = CompletableDeferred<Unit>()
            val refreshGate = CompletableDeferred<Result<PluginCatalogPage<Artist>>>()
            val source = object : FakePluginMusicSource(serverAId, fullCapabilities) {
                override suspend fun getUserFollowedArtists(page: Int): Result<PluginCatalogPage<Artist>> {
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
                    it.mergeFollowedArtistsPage(
                        pageResult = PluginCatalogPage(
                            items = persistentListOf(namedArtist("ar-z", "Zeta")),
                            page = 1,
                            isEnd = true,
                        ),
                        savedAtEpochMs = 1L,
                    )
                }
                val favTtlMs = CacheRuntimePolicy.ttlMs(CacheResourceKind.FAVORITES_AND_PLAYLISTS)
                nowMs.set(favTtlMs + 10_000L)

                h.coordinator.ensurePluginFollowedArtistsLoaded(force = false)
                assertFalse(
                    "Hydrated page 1 refresh must not flash isLoadingArtists",
                    h.coordinator.pluginLibraryState.value.isLoadingArtists,
                )
                assertEquals(listOf("ar-z"), h.coordinator.pluginLibraryState.value.followedArtists.map { it.id })

                runCurrent()
                refreshStarted.await()
                assertFalse(h.coordinator.pluginLibraryState.value.isLoadingArtists)
                assertEquals(listOf("ar-z"), h.coordinator.pluginLibraryState.value.followedArtists.map { it.id })

                refreshGate.complete(
                    Result.success(
                        PluginCatalogPage(
                            items = persistentListOf(
                                namedArtist("ar-b", "Beta"),
                                namedArtist("ar-a", "Alpha"),
                            ),
                            page = 1,
                            isEnd = true,
                        ),
                    ),
                )
                advanceUntilIdle()

                with(h.coordinator.pluginLibraryState.value) {
                    assertFalse(isLoadingArtists)
                    assertEquals(listOf("ar-b", "ar-a"), followedArtists.map { it.id })
                    assertEquals(listOf("Alpha", "Beta"), sortedFollowedArtists.map { it.name })
                    assertEquals(0, followedArtistLetterMap['A'])
                    assertEquals(1, followedArtistLetterMap['B'])
                    assertTrue(followedArtists.all { it.isStarred })
                    assertEquals(nowMs.get(), followedArtistsSavedAtMs)
                }
                assertEquals(1, h.snapshotStorage.followedArtistsSaveCalls.get())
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
                override suspend fun getUserFollowedArtists(page: Int): Result<PluginCatalogPage<Artist>> {
                    totalCalls.incrementAndGet()
                    return when (page) {
                        1 -> Result.success(
                            PluginCatalogPage(
                                items = persistentListOf(namedArtist("ar-1", "Charlie"), namedArtist("ar-2", "Alpha")),
                                page = 1,
                                isEnd = false,
                            ),
                        )
                        2 -> if (page2Attempts.incrementAndGet() == 1) {
                            Result.failure(PluginSourceException(PluginErrorCode.AUTH_EXPIRED, "session expired"))
                        } else {
                            Result.success(
                                PluginCatalogPage(
                                    items = persistentListOf(namedArtist("ar-2", "Alpha"), namedArtist("ar-3", "Bravo")),
                                    page = 2,
                                    isEnd = false,
                                ),
                            )
                        }
                        3 -> Result.success(
                            PluginCatalogPage(
                                items = persistentListOf(namedArtist("ar-1", "Charlie"), namedArtist("ar-3", "Bravo")),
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
                h.coordinator.ensurePluginFollowedArtistsLoaded(force = false)
                advanceUntilIdle()
                assertEquals(listOf("ar-1", "ar-2"), h.coordinator.pluginLibraryState.value.followedArtists.map { it.id })
                assertEquals(1, h.coordinator.pluginLibraryState.value.artistsPage)
                assertFalse(h.coordinator.pluginLibraryState.value.artistsEnd)
                assertEquals(1, h.snapshotStorage.followedArtistsSaveCalls.get())

                h.coordinator.loadMorePluginFollowedArtists()
                advanceUntilIdle()
                with(h.coordinator.pluginLibraryState.value) {
                    assertEquals(listOf("ar-1", "ar-2"), followedArtists.map { it.id })
                    assertEquals(1, artistsPage)
                    assertFalse(artistsEnd)
                    assertFalse(isLoadingArtists)
                    assertNotNull(followedArtistsError)
                    assertEquals(PluginErrorRemediation.SIGN_IN, followedArtistsRemediation)
                }

                h.coordinator.loadMorePluginFollowedArtists()
                advanceUntilIdle()
                with(h.coordinator.pluginLibraryState.value) {
                    assertEquals(listOf("ar-1", "ar-2", "ar-3"), followedArtists.map { it.id })
                    assertEquals(listOf("Alpha", "Bravo", "Charlie"), sortedFollowedArtists.map { it.name })
                    assertEquals(2, artistsPage)
                    assertFalse(artistsEnd)
                    assertNull(followedArtistsError)
                    assertNull(followedArtistsRemediation)
                }
                assertEquals(1, h.snapshotStorage.followedArtistsSaveCalls.get())
                assertEquals(
                    listOf("ar-1", "ar-2"),
                    h.snapshotStorage.followedArtistsFor(serverAId, "acc-1")?.data?.items?.map { it.id },
                )

                h.coordinator.loadMorePluginFollowedArtists()
                advanceUntilIdle()
                with(h.coordinator.pluginLibraryState.value) {
                    assertEquals(listOf("ar-1", "ar-2", "ar-3"), followedArtists.map { it.id })
                    assertEquals(3, artistsPage)
                    assertTrue(artistsEnd)
                }
                val callsAtEnd = totalCalls.get()
                h.coordinator.loadMorePluginFollowedArtists()
                advanceUntilIdle()
                assertEquals("loadMore after artistsEnd must be a no-op", callsAtEnd, totalCalls.get())
            } finally {
                h.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }

    @Test
    fun `non-force ensureLoaded respects TTL freshness and in-flight dedup and refreshes when TTL expires even after page 2`() =
        runTest(StandardTestDispatcher()) {
            val nowMs = AtomicLong(1_000L)
            val calls = AtomicInteger(0)
            val page1Started = CompletableDeferred<Unit>()
            val page1Gate = CompletableDeferred<Result<PluginCatalogPage<Artist>>>()
            val source = object : FakePluginMusicSource(serverAId, fullCapabilities) {
                override suspend fun getUserFollowedArtists(page: Int): Result<PluginCatalogPage<Artist>> {
                    calls.incrementAndGet()
                    return when (page) {
                        1 -> {
                            if (!page1Started.isCompleted) {
                                page1Started.complete(Unit)
                                page1Gate.await()
                            } else {
                                Result.success(
                                    PluginCatalogPage(
                                        items = persistentListOf(namedArtist("ar-refreshed", "Refreshed")),
                                        page = 1,
                                        isEnd = true,
                                    ),
                                )
                            }
                        }
                        2 -> Result.success(
                            PluginCatalogPage(
                                items = persistentListOf(namedArtist("ar-p2", "Page2")),
                                page = 2,
                                isEnd = true,
                            ),
                        )
                        else -> error("Unexpected page $page")
                    }
                }
            }
            val h = createPluginCoordinatorHarness(
                sources = listOf(source),
                clockMs = { nowMs.get() },
            )
            try {
                // 1. In-flight dedup blocks duplicate non-force call while loading.
                h.coordinator.ensurePluginFollowedArtistsLoaded(force = false)
                runCurrent()
                page1Started.await()
                assertTrue(h.coordinator.pluginLibraryState.value.isLoadingArtists)
                h.coordinator.ensurePluginFollowedArtistsLoaded(force = false)
                runCurrent()
                assertEquals(1, calls.get())

                page1Gate.complete(
                    Result.success(
                        PluginCatalogPage(items = persistentListOf(namedArtist("ar-p1", "Page1")), page = 1, isEnd = false),
                    ),
                )
                advanceUntilIdle()
                assertEquals(1, calls.get())

                // 2. Fresh within TTL skips network.
                nowMs.set(2_000L)
                h.coordinator.ensurePluginFollowedArtistsLoaded(force = false)
                advanceUntilIdle()
                assertEquals(1, calls.get())

                // 3. Load page 2 -> artistsPage == 2; once TTL expires, followed artists refreshes page 1 (exact artists contract).
                h.coordinator.loadMorePluginFollowedArtists()
                advanceUntilIdle()
                assertEquals(2, calls.get())
                assertEquals(2, h.coordinator.pluginLibraryState.value.artistsPage)
                assertEquals(listOf("ar-p1", "ar-p2"), h.coordinator.pluginLibraryState.value.followedArtists.map { it.id })

                val favTtlMs = CacheRuntimePolicy.ttlMs(CacheResourceKind.FAVORITES_AND_PLAYLISTS)
                nowMs.set(favTtlMs + 50_000L)
                h.coordinator.ensurePluginFollowedArtistsLoaded(force = false)
                advanceUntilIdle()
                assertEquals(3, calls.get())
                assertEquals(1, h.coordinator.pluginLibraryState.value.artistsPage)
                assertEquals(listOf("ar-refreshed"), h.coordinator.pluginLibraryState.value.followedArtists.map { it.id })
            } finally {
                h.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }

    @Test
    fun `pre-body invokeOnCompletion overlapping force refresh and cancelPluginLibraryJobs isolate artists without touching saved albums`() =
        runTest(StandardTestDispatcher()) {
            val calls = AtomicInteger(0)
            val req1Started = CompletableDeferred<Unit>()
            val req1Gate = CompletableDeferred<Result<PluginCatalogPage<Artist>>>()
            val req2Started = CompletableDeferred<Unit>()
            val req2Gate = CompletableDeferred<Result<PluginCatalogPage<Artist>>>()
            val req3Started = CompletableDeferred<Unit>()
            val req3Gate = CompletableDeferred<Result<PluginCatalogPage<Artist>>>()

            val source = object : FakePluginMusicSource(serverAId, fullCapabilities) {
                override suspend fun getUserFollowedArtists(page: Int): Result<PluginCatalogPage<Artist>> =
                    when (calls.incrementAndGet()) {
                        1 -> {
                            req1Started.complete(Unit)
                            withContext(NonCancellable) { req1Gate.await() }
                        }
                        2 -> {
                            req2Started.complete(Unit)
                            req2Gate.await()
                        }
                        else -> {
                            req3Started.complete(Unit)
                            withContext(NonCancellable) { req3Gate.await() }
                        }
                    }
            }
            val h = createPluginCoordinatorHarness(listOf(source))
            try {
                // Seed savedAlbums to ensure artists loader operations never disturb saved albums state.
                h.coordinator.updateState {
                    it.mergeSavedAlbumsPage(
                        PluginCatalogPage(items = persistentListOf(album("existing-al-1")), page = 1, isEnd = true),
                        savedAtEpochMs = 5_000L,
                    )
                }

                // 1. Pre-body cancellation before runCurrent() clears isLoadingArtists via invokeOnCompletion (0 source calls).
                h.coordinator.ensurePluginFollowedArtistsLoaded(force = false)
                assertTrue(h.coordinator.pluginLibraryState.value.isLoadingArtists)
                h.coordinatorScope.coroutineContext[Job]!!.cancelChildren()
                advanceUntilIdle()
                assertEquals(0, calls.get())
                assertFalse(h.coordinator.pluginLibraryState.value.isLoadingArtists)
                assertEquals(listOf("existing-al-1"), h.coordinator.pluginLibraryState.value.savedAlbums.map { it.id })

                // 2. Overlapping force refresh: req2 cancels req1 -> req1 late failure + finally must not clear req2 loading.
                h.coordinator.ensurePluginFollowedArtistsLoaded(force = false)
                runCurrent()
                req1Started.await()
                assertTrue(h.coordinator.pluginLibraryState.value.isLoadingArtists)

                h.coordinator.ensurePluginFollowedArtistsLoaded(force = true)
                runCurrent()
                req2Started.await()
                assertTrue(h.coordinator.pluginLibraryState.value.isLoadingArtists)

                req1Gate.complete(Result.failure(IOException("stale-req1-error")))
                runCurrent()
                assertTrue(h.coordinator.pluginLibraryState.value.isLoadingArtists)
                assertNull(h.coordinator.pluginLibraryState.value.followedArtistsError)

                req2Gate.complete(
                    Result.success(PluginCatalogPage(items = persistentListOf(artist("ar-req2")), page = 1, isEnd = true)),
                )
                advanceUntilIdle()
                assertFalse(h.coordinator.pluginLibraryState.value.isLoadingArtists)
                assertEquals(listOf("ar-req2"), h.coordinator.pluginLibraryState.value.followedArtists.map { it.id })

                // 3. cancelPluginLibraryJobs invalidates token so late req3 cannot write state or snapshot, leaving savedAlbums intact.
                h.coordinator.updateState {
                    it.copy(followedArtists = persistentListOf(), artistsPage = 0, followedArtistsSavedAtMs = 0L)
                }
                h.coordinator.ensurePluginFollowedArtistsLoaded(force = true)
                runCurrent()
                req3Started.await()
                assertTrue(h.coordinator.pluginLibraryState.value.isLoadingArtists)

                h.coordinator.cancelPluginLibraryJobs()
                assertFalse(h.coordinator.pluginLibraryState.value.isLoadingArtists)

                val savesBeforeLate = h.snapshotStorage.followedArtistsSaveCalls.get()
                req3Gate.complete(
                    Result.success(PluginCatalogPage(items = persistentListOf(artist("ar-stale-req3")), page = 1, isEnd = true)),
                )
                advanceUntilIdle()
                assertTrue(h.coordinator.pluginLibraryState.value.followedArtists.isEmpty())
                assertEquals(savesBeforeLate, h.snapshotStorage.followedArtistsSaveCalls.get())
                assertEquals(listOf("existing-al-1"), h.coordinator.pluginLibraryState.value.savedAlbums.map { it.id })
            } finally {
                h.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }
}
