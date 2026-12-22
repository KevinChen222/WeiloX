package com.amplayer.navidrome.ui.browse

import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.CacheResourceKind
import com.amplayer.navidrome.core.model.CacheRuntimePolicy
import com.amplayer.navidrome.core.source.PluginCatalogPage
import com.amplayer.navidrome.core.source.PluginErrorCode
import com.amplayer.navidrome.core.source.PluginSourceException
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.album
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
class PluginSavedAlbumsLoaderTest {

    @Test
    fun `account switch between state update and snapshot write must not leak account 1 saved albums into account 2 scope`() =
        runTest(StandardTestDispatcher()) {
            val acc1AlbumsStarted = CompletableDeferred<Unit>()
            val acc1AlbumsGate = CompletableDeferred<Result<PluginCatalogPage<Album>>>()
            val pmHolder = FakePluginManagerHolder(
                initialPlugins = listOf(installedPlugin(serverAId, loggedIn = true, accountId = "acc-1")),
                initialAuthRevision = 1L,
            )
            val storage = AccountScopedFakeSnapshotStorage(
                resolveAccountScope = { sid -> pmHolder.accountScopeFor(sid) },
            )
            val source = object : FakePluginMusicSource(serverAId, fullCapabilities) {
                override suspend fun getUserSavedAlbums(page: Int): Result<PluginCatalogPage<Album>> {
                    acc1AlbumsStarted.complete(Unit)
                    return acc1AlbumsGate.await()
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
                h.coordinator.ensurePluginSavedAlbumsLoaded(force = true)
                runCurrent()
                acc1AlbumsStarted.await()

                triggerAccountSwitchOnClock = true
                acc1AlbumsGate.complete(
                    Result.success(
                        PluginCatalogPage(
                            items = persistentListOf(album("acc1-private-al", serverAId)),
                            page = 1,
                            isEnd = true,
                        ),
                    ),
                )
                advanceUntilIdle()

                assertTrue(
                    "Account 2 in-memory state must not contain Account 1 saved albums",
                    h.coordinator.pluginLibraryState.value.savedAlbums.isEmpty(),
                )
                assertNull(
                    "Stale Account 1 saved album must not be written into Account 2 snapshot scope",
                    storage.savedAlbumsFor(serverAId, "acc-2"),
                )
                assertEquals(0, storage.savedAlbumsSaveCalls.get())
            } finally {
                h.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }

    @Test
    fun `authRevision bump before observer cancellation still blocks stale saved albums state and snapshot write`() =
        runTest(StandardTestDispatcher()) {
            val started = CompletableDeferred<Unit>()
            val gate = CompletableDeferred<Result<PluginCatalogPage<Album>>>()
            val pmHolder = FakePluginManagerHolder(
                initialPlugins = listOf(installedPlugin(serverAId, loggedIn = true, accountId = "acc-1")),
                initialAuthRevision = 1L,
            )
            val storage = AccountScopedFakeSnapshotStorage(
                resolveAccountScope = { sid -> pmHolder.accountScopeFor(sid) },
            )
            val source = object : FakePluginMusicSource(serverAId, fullCapabilities) {
                override suspend fun getUserSavedAlbums(page: Int): Result<PluginCatalogPage<Album>> {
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
                h.coordinator.ensurePluginSavedAlbumsLoaded(force = true)
                runCurrent()
                started.await()

                // Simulate PluginManager switching account & bumping authRevision before observers cancel jobs.
                pmHolder.updateAccount(serverAId, loggedIn = true, accountId = "acc-2", bumpRevision = true)
                gate.complete(
                    Result.success(
                        PluginCatalogPage(
                            items = persistentListOf(album("acc1-stale-al", serverAId)),
                            page = 1,
                            isEnd = true,
                        ),
                    ),
                )
                advanceUntilIdle()

                assertTrue(h.coordinator.pluginLibraryState.value.savedAlbums.isEmpty())
                assertFalse(h.coordinator.pluginLibraryState.value.isLoadingAlbums)
                assertNull(storage.savedAlbumsFor(serverAId, "acc-2"))
                assertEquals(0, storage.savedAlbumsSaveCalls.get())
            } finally {
                h.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }

    @Test
    fun `hydrated page 1 background refresh preserves visible saved albums without flashing loading`() =
        runTest(StandardTestDispatcher()) {
            val nowMs = AtomicLong(10_000L)
            val refreshStarted = CompletableDeferred<Unit>()
            val refreshGate = CompletableDeferred<Result<PluginCatalogPage<Album>>>()
            val source = object : FakePluginMusicSource(serverAId, fullCapabilities) {
                override suspend fun getUserSavedAlbums(page: Int): Result<PluginCatalogPage<Album>> {
                    refreshStarted.complete(Unit)
                    return refreshGate.await()
                }
            }
            val h = createPluginCoordinatorHarness(
                sources = listOf(source),
                clockMs = { nowMs.get() },
            )
            try {
                // Seed hydrated page 1 from stale timestamp.
                h.coordinator.updateState {
                    it.mergeSavedAlbumsPage(
                        pageResult = PluginCatalogPage(
                            items = persistentListOf(album("hydrated-al-1")),
                            page = 1,
                            isEnd = true,
                        ),
                        savedAtEpochMs = 1L,
                    )
                }
                val favTtlMs = CacheRuntimePolicy.ttlMs(CacheResourceKind.FAVORITES_AND_PLAYLISTS)
                nowMs.set(favTtlMs + 10_000L)

                h.coordinator.ensurePluginSavedAlbumsLoaded(force = false)
                assertFalse(
                    "Hydrated page 1 refresh must not flash isLoadingAlbums",
                    h.coordinator.pluginLibraryState.value.isLoadingAlbums,
                )
                assertEquals(listOf("hydrated-al-1"), h.coordinator.pluginLibraryState.value.savedAlbums.map { it.id })

                runCurrent()
                refreshStarted.await()
                assertFalse(h.coordinator.pluginLibraryState.value.isLoadingAlbums)
                assertEquals(listOf("hydrated-al-1"), h.coordinator.pluginLibraryState.value.savedAlbums.map { it.id })

                refreshGate.complete(
                    Result.success(
                        PluginCatalogPage(
                            items = persistentListOf(album("fresh-al-1"), album("fresh-al-2")),
                            page = 1,
                            isEnd = true,
                        ),
                    ),
                )
                advanceUntilIdle()

                with(h.coordinator.pluginLibraryState.value) {
                    assertFalse(isLoadingAlbums)
                    assertEquals(listOf("fresh-al-1", "fresh-al-2"), savedAlbums.map { it.id })
                    assertTrue(savedAlbums.all { it.isStarred })
                    assertEquals(nowMs.get(), savedAlbumsSavedAtMs)
                }
                assertEquals(1, h.snapshotStorage.savedAlbumsSaveCalls.get())
            } finally {
                h.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }

    @Test
    fun `page 2 failure preserves page 1 retry appends without overwriting page 1 snapshot and duplicate page 2 halts`() =
        runTest(StandardTestDispatcher()) {
            val page2Attempts = AtomicInteger(0)
            val totalCalls = AtomicInteger(0)
            val source = object : FakePluginMusicSource(serverAId, fullCapabilities) {
                override suspend fun getUserSavedAlbums(page: Int): Result<PluginCatalogPage<Album>> {
                    totalCalls.incrementAndGet()
                    return when (page) {
                        1 -> Result.success(
                            PluginCatalogPage(
                                items = persistentListOf(album("al-1"), album("al-2")),
                                page = 1,
                                isEnd = false,
                            ),
                        )
                        2 -> if (page2Attempts.incrementAndGet() == 1) {
                            Result.failure(PluginSourceException(PluginErrorCode.AUTH_EXPIRED, "session expired"))
                        } else {
                            Result.success(
                                PluginCatalogPage(
                                    items = persistentListOf(album("al-2"), album("al-3")),
                                    page = 2,
                                    isEnd = false,
                                ),
                            )
                        }
                        3 -> Result.success(
                            PluginCatalogPage(
                                items = persistentListOf(album("al-1"), album("al-3")),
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
                // Page 1 succeeds and writes page-1 snapshot.
                h.coordinator.ensurePluginSavedAlbumsLoaded(force = false)
                advanceUntilIdle()
                assertEquals(listOf("al-1", "al-2"), h.coordinator.pluginLibraryState.value.savedAlbums.map { it.id })
                assertEquals(1, h.coordinator.pluginLibraryState.value.albumsPage)
                assertFalse(h.coordinator.pluginLibraryState.value.albumsEnd)
                assertEquals(1, h.snapshotStorage.savedAlbumsSaveCalls.get())

                // Page 2 fails -> preserves page 1 items and sets error + remediation.
                h.coordinator.loadMorePluginSavedAlbums()
                advanceUntilIdle()
                with(h.coordinator.pluginLibraryState.value) {
                    assertEquals(listOf("al-1", "al-2"), savedAlbums.map { it.id })
                    assertEquals(1, albumsPage)
                    assertFalse(albumsEnd)
                    assertFalse(isLoadingAlbums)
                    assertNotNull(savedAlbumsError)
                    assertEquals(PluginErrorRemediation.SIGN_IN, savedAlbumsRemediation)
                }

                // Retry page 2 succeeds -> appends al-3, clears error, does NOT overwrite page-1 snapshot.
                h.coordinator.loadMorePluginSavedAlbums()
                advanceUntilIdle()
                with(h.coordinator.pluginLibraryState.value) {
                    assertEquals(listOf("al-1", "al-2", "al-3"), savedAlbums.map { it.id })
                    assertEquals(2, albumsPage)
                    assertFalse(albumsEnd)
                    assertNull(savedAlbumsError)
                    assertNull(savedAlbumsRemediation)
                }
                assertEquals(1, h.snapshotStorage.savedAlbumsSaveCalls.get())
                assertEquals(
                    listOf("al-1", "al-2"),
                    h.snapshotStorage.savedAlbumsFor(serverAId, "acc-1")?.data?.items?.map { it.id },
                )

                // Page 3 returns duplicate items with isEnd=false -> halts pagination (albumsEnd = true).
                h.coordinator.loadMorePluginSavedAlbums()
                advanceUntilIdle()
                with(h.coordinator.pluginLibraryState.value) {
                    assertEquals(listOf("al-1", "al-2", "al-3"), savedAlbums.map { it.id })
                    assertEquals(3, albumsPage)
                    assertTrue(albumsEnd)
                }
                val callsAtEnd = totalCalls.get()
                h.coordinator.loadMorePluginSavedAlbums()
                advanceUntilIdle()
                assertEquals("loadMore after albumsEnd must be a no-op", callsAtEnd, totalCalls.get())
            } finally {
                h.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }

    @Test
    fun `non-force ensureLoaded respects TTL freshness in-flight loading and multi-page guard`() =
        runTest(StandardTestDispatcher()) {
            val nowMs = AtomicLong(1_000L)
            val calls = AtomicInteger(0)
            val page1Started = CompletableDeferred<Unit>()
            val page1Gate = CompletableDeferred<Result<PluginCatalogPage<Album>>>()
            val source = object : FakePluginMusicSource(serverAId, fullCapabilities) {
                override suspend fun getUserSavedAlbums(page: Int): Result<PluginCatalogPage<Album>> {
                    calls.incrementAndGet()
                    return when (page) {
                        1 -> {
                            if (!page1Started.isCompleted) {
                                page1Started.complete(Unit)
                                page1Gate.await()
                            } else {
                                Result.success(
                                    PluginCatalogPage(items = persistentListOf(album("al-forced")), page = 1, isEnd = true),
                                )
                            }
                        }
                        2 -> Result.success(
                            PluginCatalogPage(items = persistentListOf(album("al-p2")), page = 2, isEnd = true),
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
                // 1. In-flight dedup: second non-force call while loading does not launch a second request.
                h.coordinator.ensurePluginSavedAlbumsLoaded(force = false)
                runCurrent()
                page1Started.await()
                assertTrue(h.coordinator.pluginLibraryState.value.isLoadingAlbums)
                h.coordinator.ensurePluginSavedAlbumsLoaded(force = false)
                runCurrent()
                assertEquals(1, calls.get())

                page1Gate.complete(
                    Result.success(
                        PluginCatalogPage(items = persistentListOf(album("al-p1")), page = 1, isEnd = false),
                    ),
                )
                advanceUntilIdle()
                assertEquals(1, calls.get())

                // 2. Fresh within TTL: non-force call skips network.
                nowMs.set(2_000L)
                h.coordinator.ensurePluginSavedAlbumsLoaded(force = false)
                advanceUntilIdle()
                assertEquals(1, calls.get())

                // 3. Load page 2 -> albumsPage == 2. Even after TTL expires, non-force ensureLoaded must not clobber back to page 1.
                h.coordinator.loadMorePluginSavedAlbums()
                advanceUntilIdle()
                assertEquals(2, calls.get())
                assertEquals(2, h.coordinator.pluginLibraryState.value.albumsPage)
                assertEquals(listOf("al-p1", "al-p2"), h.coordinator.pluginLibraryState.value.savedAlbums.map { it.id })

                val favTtlMs = CacheRuntimePolicy.ttlMs(CacheResourceKind.FAVORITES_AND_PLAYLISTS)
                nowMs.set(favTtlMs + 50_000L)
                h.coordinator.ensurePluginSavedAlbumsLoaded(force = false)
                advanceUntilIdle()
                assertEquals(2, calls.get())
                assertEquals(listOf("al-p1", "al-p2"), h.coordinator.pluginLibraryState.value.savedAlbums.map { it.id })

                // 4. Explicit force=true bypasses TTL and multi-page guard.
                h.coordinator.ensurePluginSavedAlbumsLoaded(force = true)
                advanceUntilIdle()
                assertEquals(3, calls.get())
                assertEquals(1, h.coordinator.pluginLibraryState.value.albumsPage)
                assertEquals(listOf("al-forced"), h.coordinator.pluginLibraryState.value.savedAlbums.map { it.id })
            } finally {
                h.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }

    @Test
    fun `pre-body invokeOnCompletion overlapping force refresh and cancelPluginLibraryJobs isolate token cleanly`() =
        runTest(StandardTestDispatcher()) {
            val calls = AtomicInteger(0)
            val req1Started = CompletableDeferred<Unit>()
            val req1Gate = CompletableDeferred<Result<PluginCatalogPage<Album>>>()
            val req2Started = CompletableDeferred<Unit>()
            val req2Gate = CompletableDeferred<Result<PluginCatalogPage<Album>>>()
            val req3Started = CompletableDeferred<Unit>()
            val req3Gate = CompletableDeferred<Result<PluginCatalogPage<Album>>>()

            val source = object : FakePluginMusicSource(serverAId, fullCapabilities) {
                override suspend fun getUserSavedAlbums(page: Int): Result<PluginCatalogPage<Album>> =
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
                // 1. Pre-body cancellation before runCurrent() clears isLoadingAlbums via invokeOnCompletion with 0 source calls.
                h.coordinator.ensurePluginSavedAlbumsLoaded(force = false)
                assertTrue(h.coordinator.pluginLibraryState.value.isLoadingAlbums)
                h.coordinatorScope.coroutineContext[Job]!!.cancelChildren()
                advanceUntilIdle()
                assertEquals(0, calls.get())
                assertFalse(h.coordinator.pluginLibraryState.value.isLoadingAlbums)

                // 2. Overlapping force refresh: req2 cancels req1 -> req1's late failure + finally must not clear req2 loading.
                h.coordinator.ensurePluginSavedAlbumsLoaded(force = false)
                runCurrent()
                req1Started.await()
                assertTrue(h.coordinator.pluginLibraryState.value.isLoadingAlbums)

                h.coordinator.ensurePluginSavedAlbumsLoaded(force = true)
                runCurrent()
                req2Started.await()
                assertTrue(h.coordinator.pluginLibraryState.value.isLoadingAlbums)

                req1Gate.complete(Result.failure(IOException("stale-req1-error")))
                runCurrent()
                assertTrue(h.coordinator.pluginLibraryState.value.isLoadingAlbums)
                assertNull(h.coordinator.pluginLibraryState.value.savedAlbumsError)

                req2Gate.complete(
                    Result.success(PluginCatalogPage(items = persistentListOf(album("al-req2")), page = 1, isEnd = true)),
                )
                advanceUntilIdle()
                assertFalse(h.coordinator.pluginLibraryState.value.isLoadingAlbums)
                assertEquals(listOf("al-req2"), h.coordinator.pluginLibraryState.value.savedAlbums.map { it.id })

                // 3. cancelPluginLibraryJobs invalidates token so late req3 cannot write state or snapshot.
                h.coordinator.updateState {
                    it.copy(savedAlbums = persistentListOf(), albumsPage = 0, savedAlbumsSavedAtMs = 0L)
                }
                h.coordinator.ensurePluginSavedAlbumsLoaded(force = true)
                runCurrent()
                req3Started.await()
                assertTrue(h.coordinator.pluginLibraryState.value.isLoadingAlbums)

                h.coordinator.cancelPluginLibraryJobs()
                assertFalse(h.coordinator.pluginLibraryState.value.isLoadingAlbums)

                val savesBeforeLate = h.snapshotStorage.savedAlbumsSaveCalls.get()
                req3Gate.complete(
                    Result.success(PluginCatalogPage(items = persistentListOf(album("al-stale-req3")), page = 1, isEnd = true)),
                )
                advanceUntilIdle()
                assertTrue(h.coordinator.pluginLibraryState.value.savedAlbums.isEmpty())
                assertEquals(savesBeforeLate, h.snapshotStorage.savedAlbumsSaveCalls.get())
            } finally {
                h.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }
}
