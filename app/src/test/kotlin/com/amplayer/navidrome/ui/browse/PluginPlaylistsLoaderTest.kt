package com.amplayer.navidrome.ui.browse

import com.amplayer.navidrome.core.model.CacheResourceKind
import com.amplayer.navidrome.core.model.CacheRuntimePolicy
import com.amplayer.navidrome.core.source.PluginCatalogPage
import com.amplayer.navidrome.core.source.PluginErrorCode
import com.amplayer.navidrome.core.source.PluginSourceException
import com.amplayer.navidrome.core.source.PluginUserPlaylistsPage
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.album
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.artist
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.fullCapabilities
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.installedPlugin
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.playlist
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
class PluginPlaylistsLoaderTest {

    @Test
    fun `account switch between state update and snapshot write must not leak account 1 playlists into account 2 scope`() =
        runTest(StandardTestDispatcher()) {
            val acc1PlaylistsStarted = CompletableDeferred<Unit>()
            val acc1PlaylistsGate = CompletableDeferred<Result<PluginUserPlaylistsPage>>()
            val pmHolder = FakePluginManagerHolder(
                initialPlugins = listOf(installedPlugin(serverAId, loggedIn = true, accountId = "acc-1")),
                initialAuthRevision = 1L,
            )
            val storage = AccountScopedFakeSnapshotStorage(
                resolveAccountScope = { sid -> pmHolder.accountScopeFor(sid) },
            )
            val source = object : FakePluginMusicSource(serverAId, fullCapabilities) {
                override suspend fun getUserPlaylists(page: Int): Result<PluginUserPlaylistsPage> {
                    acc1PlaylistsStarted.complete(Unit)
                    return acc1PlaylistsGate.await()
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
                h.coordinator.ensurePluginPlaylistsLoaded(force = true)
                runCurrent()
                acc1PlaylistsStarted.await()

                triggerAccountSwitchOnClock = true
                acc1PlaylistsGate.complete(
                    Result.success(
                        PluginUserPlaylistsPage(
                            created = persistentListOf(playlist("acc1-private-pl", serverAId)),
                            page = 1,
                            isEnd = true,
                        ),
                    ),
                )
                advanceUntilIdle()

                assertTrue(
                    "Account 2 in-memory state must not contain Account 1 playlists",
                    h.coordinator.pluginLibraryState.value.createdPlaylists.isEmpty(),
                )
                assertNull(
                    "Stale Account 1 playlist must not be written into Account 2 snapshot scope",
                    storage.playlistsFor(serverAId, "acc-2"),
                )
                assertEquals(0, storage.playlistSaveCalls.get())
            } finally {
                h.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }

    @Test
    fun `authRevision bump before observer cancellation still blocks stale playlists state and snapshot write`() =
        runTest(StandardTestDispatcher()) {
            val started = CompletableDeferred<Unit>()
            val gate = CompletableDeferred<Result<PluginUserPlaylistsPage>>()
            val pmHolder = FakePluginManagerHolder(
                initialPlugins = listOf(installedPlugin(serverAId, loggedIn = true, accountId = "acc-1")),
                initialAuthRevision = 1L,
            )
            val storage = AccountScopedFakeSnapshotStorage(
                resolveAccountScope = { sid -> pmHolder.accountScopeFor(sid) },
            )
            val source = object : FakePluginMusicSource(serverAId, fullCapabilities) {
                override suspend fun getUserPlaylists(page: Int): Result<PluginUserPlaylistsPage> {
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
                h.coordinator.ensurePluginPlaylistsLoaded(force = true)
                runCurrent()
                started.await()

                pmHolder.updateAccount(serverAId, loggedIn = true, accountId = "acc-2", bumpRevision = true)
                gate.complete(
                    Result.success(
                        PluginUserPlaylistsPage(
                            likedPlaylist = playlist("acc1-liked", serverAId, songCount = 50),
                            created = persistentListOf(playlist("acc1-stale-pl", serverAId)),
                            page = 1,
                            isEnd = true,
                        ),
                    ),
                )
                advanceUntilIdle()

                assertNull(h.coordinator.pluginLibraryState.value.likedPlaylist)
                assertTrue(h.coordinator.pluginLibraryState.value.createdPlaylists.isEmpty())
                assertFalse(h.coordinator.pluginLibraryState.value.isLoadingPlaylists)
                assertNull(storage.playlistsFor(serverAId, "acc-2"))
                assertEquals(0, storage.playlistSaveCalls.get())
            } finally {
                h.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }

    @Test
    fun `hydrated page 1 background refresh preserves liked created and subscribed playlists without flashing loading`() =
        runTest(StandardTestDispatcher()) {
            val nowMs = AtomicLong(10_000L)
            val refreshStarted = CompletableDeferred<Unit>()
            val refreshGate = CompletableDeferred<Result<PluginUserPlaylistsPage>>()
            val source = object : FakePluginMusicSource(serverAId, fullCapabilities) {
                override suspend fun getUserPlaylists(page: Int): Result<PluginUserPlaylistsPage> {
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
                        pageResult = PluginUserPlaylistsPage(
                            likedPlaylist = playlist("pl-liked-hydrated", songCount = 12),
                            created = persistentListOf(playlist("pl-created-hydrated")),
                            subscribed = persistentListOf(playlist("pl-sub-hydrated")),
                            page = 1,
                            isEnd = true,
                        ),
                        savedAtEpochMs = 1L,
                    )
                }
                val favTtlMs = CacheRuntimePolicy.ttlMs(CacheResourceKind.FAVORITES_AND_PLAYLISTS)
                nowMs.set(favTtlMs + 10_000L)

                h.coordinator.ensurePluginPlaylistsLoaded(force = false)
                assertFalse(
                    "Hydrated page 1 refresh must not flash isLoadingPlaylists",
                    h.coordinator.pluginLibraryState.value.isLoadingPlaylists,
                )
                assertEquals("pl-liked-hydrated", h.coordinator.pluginLibraryState.value.likedPlaylist?.id)

                runCurrent()
                refreshStarted.await()
                assertFalse(h.coordinator.pluginLibraryState.value.isLoadingPlaylists)
                assertEquals(listOf("pl-created-hydrated"), h.coordinator.pluginLibraryState.value.createdPlaylists.map { it.id })
                assertEquals(listOf("pl-sub-hydrated"), h.coordinator.pluginLibraryState.value.subscribedPlaylists.map { it.id })

                refreshGate.complete(
                    Result.success(
                        PluginUserPlaylistsPage(
                            likedPlaylist = playlist("pl-liked-fresh", songCount = 24),
                            created = persistentListOf(playlist("pl-created-fresh")),
                            subscribed = persistentListOf(playlist("pl-sub-fresh")),
                            page = 1,
                            isEnd = true,
                        ),
                    ),
                )
                advanceUntilIdle()

                with(h.coordinator.pluginLibraryState.value) {
                    assertFalse(isLoadingPlaylists)
                    assertEquals("pl-liked-fresh", likedPlaylist?.id)
                    assertEquals(listOf("pl-created-fresh"), createdPlaylists.map { it.id })
                    assertEquals(listOf("pl-sub-fresh"), subscribedPlaylists.map { it.id })
                    assertEquals(nowMs.get(), playlistsSavedAtMs)
                }
                assertEquals(1, h.snapshotStorage.playlistSaveCalls.get())
            } finally {
                h.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }

    @Test
    fun `page 2 failure preserves page 1 retry appends created and subscribed without overwriting page 1 snapshot and duplicate page halts`() =
        runTest(StandardTestDispatcher()) {
            val page2Attempts = AtomicInteger(0)
            val totalCalls = AtomicInteger(0)
            val source = object : FakePluginMusicSource(serverAId, fullCapabilities) {
                override suspend fun getUserPlaylists(page: Int): Result<PluginUserPlaylistsPage> {
                    totalCalls.incrementAndGet()
                    return when (page) {
                        1 -> Result.success(
                            PluginUserPlaylistsPage(
                                likedPlaylist = playlist("pl-liked", songCount = 42),
                                created = persistentListOf(playlist("pl-c1")),
                                subscribed = persistentListOf(playlist("pl-s1")),
                                page = 1,
                                isEnd = false,
                            ),
                        )
                        2 -> if (page2Attempts.incrementAndGet() == 1) {
                            Result.failure(PluginSourceException(PluginErrorCode.AUTH_EXPIRED, "session expired"))
                        } else {
                            Result.success(
                                PluginUserPlaylistsPage(
                                    likedPlaylist = null,
                                    created = persistentListOf(playlist("pl-c1"), playlist("pl-c2")),
                                    subscribed = persistentListOf(playlist("pl-s1"), playlist("pl-s2")),
                                    page = 2,
                                    isEnd = false,
                                ),
                            )
                        }
                        3 -> Result.success(
                            PluginUserPlaylistsPage(
                                likedPlaylist = null,
                                created = persistentListOf(playlist("pl-c1"), playlist("pl-c2")),
                                subscribed = persistentListOf(playlist("pl-s1"), playlist("pl-s2")),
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
                h.coordinator.ensurePluginPlaylistsLoaded(force = false)
                advanceUntilIdle()
                with(h.coordinator.pluginLibraryState.value) {
                    assertEquals("pl-liked", likedPlaylist?.id)
                    assertEquals(listOf("pl-c1"), createdPlaylists.map { it.id })
                    assertEquals(listOf("pl-s1"), subscribedPlaylists.map { it.id })
                    assertEquals(1, playlistsPage)
                    assertFalse(playlistsEnd)
                }
                assertEquals(1, h.snapshotStorage.playlistSaveCalls.get())

                h.coordinator.loadMorePluginPlaylists()
                advanceUntilIdle()
                with(h.coordinator.pluginLibraryState.value) {
                    assertEquals("pl-liked", likedPlaylist?.id)
                    assertEquals(listOf("pl-c1"), createdPlaylists.map { it.id })
                    assertEquals(listOf("pl-s1"), subscribedPlaylists.map { it.id })
                    assertEquals(1, playlistsPage)
                    assertFalse(playlistsEnd)
                    assertFalse(isLoadingPlaylists)
                    assertNotNull(playlistsError)
                    assertEquals(PluginErrorRemediation.SIGN_IN, playlistsRemediation)
                }

                h.coordinator.loadMorePluginPlaylists()
                advanceUntilIdle()
                with(h.coordinator.pluginLibraryState.value) {
                    assertEquals("pl-liked", likedPlaylist?.id)
                    assertEquals(listOf("pl-c1", "pl-c2"), createdPlaylists.map { it.id })
                    assertEquals(listOf("pl-s1", "pl-s2"), subscribedPlaylists.map { it.id })
                    assertEquals(2, playlistsPage)
                    assertFalse(playlistsEnd)
                    assertNull(playlistsError)
                    assertNull(playlistsRemediation)
                }
                assertEquals(1, h.snapshotStorage.playlistSaveCalls.get())
                assertEquals(
                    listOf("pl-c1"),
                    h.snapshotStorage.playlistsFor(serverAId, "acc-1")?.data?.created?.map { it.id },
                )

                h.coordinator.loadMorePluginPlaylists()
                advanceUntilIdle()
                with(h.coordinator.pluginLibraryState.value) {
                    assertEquals(listOf("pl-c1", "pl-c2"), createdPlaylists.map { it.id })
                    assertEquals(listOf("pl-s1", "pl-s2"), subscribedPlaylists.map { it.id })
                    assertEquals(3, playlistsPage)
                    assertTrue(playlistsEnd)
                }
                val callsAtEnd = totalCalls.get()
                h.coordinator.loadMorePluginPlaylists()
                advanceUntilIdle()
                assertEquals("loadMore after playlistsEnd must be a no-op", callsAtEnd, totalCalls.get())
            } finally {
                h.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }

    @Test
    fun `syncPlaylistSongCount preserves partial-page total updates on complete and rejects stale expectedAuthRevision`() =
        runTest(StandardTestDispatcher()) {
            val source = object : FakePluginMusicSource(serverAId, fullCapabilities) {
                override suspend fun getUserPlaylists(page: Int): Result<PluginUserPlaylistsPage> =
                    Result.success(
                        PluginUserPlaylistsPage(
                            created = persistentListOf(playlist("pl-big", serverAId, songCount = 266)),
                            page = 1,
                            isEnd = true,
                        ),
                    )
            }
            val h = createPluginCoordinatorHarness(listOf(source))
            try {
                h.coordinator.ensurePluginPlaylistsLoaded(force = false)
                advanceUntilIdle()
                assertEquals(266, h.coordinator.pluginLibraryState.value.createdPlaylists.single().songCount)
                assertEquals(1L, h.coordinator.pluginLibraryState.value.authRevision)

                // Partial page count (100 < 266) must never shrink known total.
                h.coordinator.syncPlaylistSongCount(
                    serverId = serverAId,
                    playlistId = "pl-big",
                    songCount = 100,
                    isComplete = false,
                    expectedAuthRevision = 1L,
                )
                advanceUntilIdle()
                assertEquals(266, h.coordinator.pluginLibraryState.value.createdPlaylists.single().songCount)

                // Stale expectedAuthRevision must be rejected.
                h.coordinator.syncPlaylistSongCount(
                    serverId = serverAId,
                    playlistId = "pl-big",
                    songCount = 300,
                    isComplete = true,
                    expectedAuthRevision = 99L,
                )
                advanceUntilIdle()
                assertEquals(266, h.coordinator.pluginLibraryState.value.createdPlaylists.single().songCount)

                // Complete pagination with matching authRevision updates both memory and snapshot.
                h.coordinator.syncPlaylistSongCount(
                    serverId = serverAId,
                    playlistId = "pl-big",
                    songCount = 270,
                    isComplete = true,
                    expectedAuthRevision = 1L,
                )
                advanceUntilIdle()
                assertEquals(270, h.coordinator.pluginLibraryState.value.createdPlaylists.single().songCount)
                assertEquals(
                    270,
                    h.snapshotStorage.playlistsFor(serverAId, "acc-1")?.data?.created?.single()?.songCount,
                )
            } finally {
                h.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }

    @Test
    fun `pre-body invokeOnCompletion overlapping force refresh and cancelPluginLibraryJobs isolate playlists without touching albums or artists`() =
        runTest(StandardTestDispatcher()) {
            val calls = AtomicInteger(0)
            val req1Started = CompletableDeferred<Unit>()
            val req1Gate = CompletableDeferred<Result<PluginUserPlaylistsPage>>()
            val req2Started = CompletableDeferred<Unit>()
            val req2Gate = CompletableDeferred<Result<PluginUserPlaylistsPage>>()
            val req3Started = CompletableDeferred<Unit>()
            val req3Gate = CompletableDeferred<Result<PluginUserPlaylistsPage>>()

            val source = object : FakePluginMusicSource(serverAId, fullCapabilities) {
                override suspend fun getUserPlaylists(page: Int): Result<PluginUserPlaylistsPage> =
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
                h.coordinator.updateState {
                    it.mergeSavedAlbumsPage(
                        PluginCatalogPage(items = persistentListOf(album("keep-al-1")), page = 1, isEnd = true),
                        savedAtEpochMs = 5_000L,
                    ).mergeFollowedArtistsPage(
                        PluginCatalogPage(items = persistentListOf(artist("keep-ar-1")), page = 1, isEnd = true),
                        savedAtEpochMs = 5_000L,
                    )
                }

                // 1. Pre-body cancellation before runCurrent() clears isLoadingPlaylists via invokeOnCompletion (0 source calls).
                h.coordinator.ensurePluginPlaylistsLoaded(force = false)
                assertTrue(h.coordinator.pluginLibraryState.value.isLoadingPlaylists)
                h.coordinatorScope.coroutineContext[Job]!!.cancelChildren()
                advanceUntilIdle()
                assertEquals(0, calls.get())
                assertFalse(h.coordinator.pluginLibraryState.value.isLoadingPlaylists)
                assertEquals(listOf("keep-al-1"), h.coordinator.pluginLibraryState.value.savedAlbums.map { it.id })
                assertEquals(listOf("keep-ar-1"), h.coordinator.pluginLibraryState.value.followedArtists.map { it.id })

                // 2. Overlapping force refresh: req2 cancels req1 -> req1 late failure + finally must not clear req2 loading.
                h.coordinator.ensurePluginPlaylistsLoaded(force = false)
                runCurrent()
                req1Started.await()
                assertTrue(h.coordinator.pluginLibraryState.value.isLoadingPlaylists)

                h.coordinator.ensurePluginPlaylistsLoaded(force = true)
                runCurrent()
                req2Started.await()
                assertTrue(h.coordinator.pluginLibraryState.value.isLoadingPlaylists)

                req1Gate.complete(Result.failure(IOException("stale-req1-error")))
                runCurrent()
                assertTrue(h.coordinator.pluginLibraryState.value.isLoadingPlaylists)
                assertNull(h.coordinator.pluginLibraryState.value.playlistsError)

                req2Gate.complete(
                    Result.success(
                        PluginUserPlaylistsPage(
                            created = persistentListOf(playlist("pl-req2")),
                            page = 1,
                            isEnd = true,
                        ),
                    ),
                )
                advanceUntilIdle()
                assertFalse(h.coordinator.pluginLibraryState.value.isLoadingPlaylists)
                assertEquals(listOf("pl-req2"), h.coordinator.pluginLibraryState.value.createdPlaylists.map { it.id })

                // 3. cancelPluginLibraryJobs invalidates token so late req3 cannot write state or snapshot.
                h.coordinator.updateState {
                    it.copy(
                        likedPlaylist = null,
                        createdPlaylists = persistentListOf(),
                        subscribedPlaylists = persistentListOf(),
                        playlistsPage = 0,
                        playlistsSavedAtMs = 0L,
                    )
                }
                h.coordinator.ensurePluginPlaylistsLoaded(force = true)
                runCurrent()
                req3Started.await()
                assertTrue(h.coordinator.pluginLibraryState.value.isLoadingPlaylists)

                h.coordinator.cancelPluginLibraryJobs()
                assertFalse(h.coordinator.pluginLibraryState.value.isLoadingPlaylists)

                val savesBeforeLate = h.snapshotStorage.playlistSaveCalls.get()
                req3Gate.complete(
                    Result.success(
                        PluginUserPlaylistsPage(
                            created = persistentListOf(playlist("pl-stale-req3")),
                            page = 1,
                            isEnd = true,
                        ),
                    ),
                )
                advanceUntilIdle()
                assertTrue(h.coordinator.pluginLibraryState.value.createdPlaylists.isEmpty())
                assertEquals(savesBeforeLate, h.snapshotStorage.playlistSaveCalls.get())
                assertEquals(listOf("keep-al-1"), h.coordinator.pluginLibraryState.value.savedAlbums.map { it.id })
                assertEquals(listOf("keep-ar-1"), h.coordinator.pluginLibraryState.value.followedArtists.map { it.id })
            } finally {
                h.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }
}
