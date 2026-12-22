package com.amplayer.navidrome.ui.browse

import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.source.EpisodeResumeProgress
import com.amplayer.navidrome.core.source.PluginCatalogPage
import com.amplayer.navidrome.core.source.PluginHomeShelfFeed
import com.amplayer.navidrome.core.source.PluginUserPlaylistsPage
import com.amplayer.navidrome.core.source.SourceCapabilities
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.album
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.fullCapabilities
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.homeFeed
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.installedPlugin
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.playlist
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.serverA
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.serverAId
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.song
import com.amplayer.navidrome.ui.plugin.PluginLibraryState
import kotlinx.collections.immutable.ImmutableSet
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentSetOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Ignore
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PluginLibraryCoordinatorKnownHazardsTest {

    @Ignore("Missing post-update token/session/authRevision guard before saveUserPlaylistsSnapshot allows cross-account snapshot write")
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
            } finally {
                h.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }

    @Ignore("Missing post-update token/session/authRevision guard before saveUserSavedAlbumsSnapshot allows cross-account snapshot write")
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
            } finally {
                h.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }

    @Ignore("Missing session/authRevision re-check and account scope binding before saveHomeFeedSnapshot allows cross-account snapshot write")
    @Test
    fun `account switch during home refresh between state update and snapshot save must not leak account 1 home feed into account 2 scope`() =
        runTest(StandardTestDispatcher()) {
            val acc1HomeStarted = CompletableDeferred<Unit>()
            val acc1HomeGate = CompletableDeferred<Result<PluginHomeShelfFeed>>()
            val pmHolder = FakePluginManagerHolder(
                initialPlugins = listOf(installedPlugin(serverAId, loggedIn = true, accountId = "acc-1")),
                initialAuthRevision = 1L,
            )
            val storage = AccountScopedFakeSnapshotStorage(
                resolveAccountScope = { sid -> pmHolder.accountScopeFor(sid) },
            )
            val source = object : FakePluginMusicSource(serverAId, fullCapabilities) {
                override suspend fun loadHomeFeed(): Result<PluginHomeShelfFeed> {
                    acc1HomeStarted.complete(Unit)
                    return acc1HomeGate.await()
                }
            }
            val h = createPluginCoordinatorHarness(
                sources = listOf(source),
                initialServer = serverA,
                pluginManagerHolder = pmHolder,
                snapshotStorage = storage,
                startObservers = false,
            )
            val saveEntered = CompletableDeferred<Unit>()
            val saveRelease = CompletableDeferred<Unit>()
            storage.onBeforeSaveHomeFeed = { _, _ ->
                saveEntered.complete(Unit)
                saveRelease.await()
            }
            try {
                h.coordinator.launchPluginHomeRefresh(serverA, h.initialEpoch, force = true)
                runCurrent()
                acc1HomeStarted.await()

                acc1HomeGate.complete(Result.success(homeFeed("acc1-private", serverAId)))
                runCurrent()
                saveEntered.await()

                pmHolder.updateAccount(serverAId, loggedIn = true, accountId = "acc-2", bumpRevision = true)
                h.sessionCoordinator.activateServerSession(serverAId, isLocalFolder = false) {}
                saveRelease.complete(Unit)
                advanceUntilIdle()

                assertNull(
                    "Stale Account 1 home feed must not be persisted into Account 2 snapshot scope",
                    storage.homeFeedFor(serverAId, "acc-2"),
                )
            } finally {
                h.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }

    @Ignore("Untracked persistLikedSongsMutation coroutine lacks cancellation and authRevision/session guard before saving snapshot")
    @Test
    fun `write-through persistLikedSongsMutation queued before account switch must not pollute account 2 snapshot`() =
        runTest(StandardTestDispatcher()) {
            val pmHolder = FakePluginManagerHolder(
                initialPlugins = listOf(installedPlugin(serverAId, loggedIn = true, accountId = "acc-1")),
                initialAuthRevision = 1L,
            )
            val storage = AccountScopedFakeSnapshotStorage(
                resolveAccountScope = { sid -> pmHolder.accountScopeFor(sid) },
            )
            val source = FakePluginMusicSource(serverAId, fullCapabilities)
            val h = createPluginCoordinatorHarness(
                sources = listOf(source),
                initialServer = serverA,
                pluginManagerHolder = pmHolder,
                snapshotStorage = storage,
                startObservers = true,
            )
            try {
                runCurrent()
                h.coordinator.updateState {
                    it.mergeLikedSongsPage(
                        PluginCatalogPage(
                            items = persistentListOf(song("acc1-existing", serverAId)),
                            page = 1,
                            isEnd = true,
                        ),
                        savedAtEpochMs = 10_000L,
                    ).withSongLikedOptimistic(song("acc1-new-like", serverAId), liked = true)
                }

                h.coordinator.persistLikedSongsMutation(serverAId, song("acc1-new-like", serverAId), liked = true)

                pmHolder.updateAccount(serverAId, loggedIn = false, accountId = null, bumpRevision = true)
                pmHolder.updateAccount(serverAId, loggedIn = true, accountId = "acc-2", bumpRevision = true)
                advanceUntilIdle()

                assertNull(
                    "Account 1 queued persistLikedSongsMutation must not write into Account 2 snapshot scope",
                    storage.likedSongsFor(serverAId, "acc-2"),
                )
            } finally {
                h.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }

    @Ignore("Untracked getUserLikedSongIds coroutine in ensurePluginLibraryRootLoaded lacks cancellation and authRevision guard on same-server account switch")
    @Test
    fun `ensurePluginLibraryRootLoaded likedSongIds fetch must not leak account 1 ids into account 2 after account switch`() =
        runTest(StandardTestDispatcher()) {
            val acc1IdsStarted = CompletableDeferred<Unit>()
            val acc1IdsGate = CompletableDeferred<Result<ImmutableSet<String>>>()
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
                        acc1IdsGate.await()
                    } else {
                        Result.success(persistentSetOf())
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

                pmHolder.updateAccount(serverAId, loggedIn = false, accountId = null, bumpRevision = true)
                runCurrent()
                pmHolder.updateAccount(serverAId, loggedIn = true, accountId = "acc-2", bumpRevision = true)
                runCurrent()
                assertEquals(3L, h.coordinator.pluginLibraryState.value.authRevision)
                assertTrue(h.coordinator.pluginLibraryState.value.likedSongIds.isEmpty())

                acc1IdsGate.complete(Result.success(persistentSetOf("acc1-secret-liked-id")))
                advanceUntilIdle()

                assertFalse(
                    "Account 1 likedSongIds must not leak into Account 2 state",
                    "acc1-secret-liked-id" in h.coordinator.pluginLibraryState.value.likedSongIds,
                )
            } finally {
                h.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }

    @Ignore("Untracked refreshEpisodeResumeMapFromStorage coroutine lacks cancellation and epoch/authRevision guard on account switch")
    @Test
    fun `refreshEpisodeResumeMapFromStorage in-flight during account switch must not leak account 1 checkpoints into account 2`() =
        runTest(StandardTestDispatcher()) {
            val acc1ResumeStarted = CompletableDeferred<Unit>()
            val acc1ResumeGate = CompletableDeferred<Map<String, EpisodeResumeProgress>>()
            val pmHolder = FakePluginManagerHolder(
                initialPlugins = listOf(installedPlugin(serverAId, loggedIn = true, accountId = "acc-1")),
                initialAuthRevision = 1L,
            )
            val storage = AccountScopedFakeSnapshotStorage(
                resolveAccountScope = { sid -> pmHolder.accountScopeFor(sid) },
            ).apply {
                onLoadEpisodeResumeMap = {
                    if (!acc1ResumeStarted.isCompleted) {
                        acc1ResumeStarted.complete(Unit)
                        acc1ResumeGate.await()
                    } else {
                        emptyMap()
                    }
                }
            }
            val h = createPluginCoordinatorHarness(
                sources = listOf(FakePluginMusicSource(serverAId, fullCapabilities)),
                initialServer = serverA,
                pluginManagerHolder = pmHolder,
                snapshotStorage = storage,
                startObservers = false,
            )
            try {
                h.coordinator.refreshEpisodeResumeMapFromStorage(serverAId)
                runCurrent()
                acc1ResumeStarted.await()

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

                acc1ResumeGate.complete(
                    mapOf(
                        "ep-acc1-private" to EpisodeResumeProgress(
                            episodeId = "ep-acc1-private",
                            podcastId = "pod-1",
                            positionMs = 42_000L,
                            durationMs = 120_000L,
                            updatedAtMs = 9_999L,
                        ),
                    ),
                )
                advanceUntilIdle()

                assertNull(
                    "Account 1 episode resume checkpoint must not leak into Account 2 state",
                    h.coordinator.pluginLibraryState.value.episodeResumeMap["ep-acc1-private"],
                )
            } finally {
                h.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }
}
