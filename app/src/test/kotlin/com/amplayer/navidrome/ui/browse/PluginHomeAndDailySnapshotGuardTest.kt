package com.amplayer.navidrome.ui.browse

import com.amplayer.navidrome.core.database.LibraryRepository
import com.amplayer.navidrome.core.source.PluginCatalogPage
import com.amplayer.navidrome.core.source.PluginDailyRecommendSongs
import com.amplayer.navidrome.core.source.PluginHomeShelfFeed
import com.amplayer.navidrome.core.source.PluginSnapshotEntry
import com.amplayer.navidrome.core.source.PluginUserPlaylistsPage
import com.amplayer.navidrome.core.subsonic.SubsonicApiClient
import com.amplayer.navidrome.ui.ListenNowLoader
import com.amplayer.navidrome.ui.ListenNowSectionsState
import com.amplayer.navidrome.ui.ServerSessionCoordinator
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.album
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.fullCapabilities
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.homeFeed
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.installedPlugin
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.playlist
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.serverA
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.serverAId
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.song
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.unusedProxy
import com.amplayer.navidrome.ui.plugin.PluginLibraryState
import java.io.IOException
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PluginHomeAndDailySnapshotGuardTest {

    @Test
    fun `account switch before updateSections or between updateSections and saveHomeFeedSnapshot never leaks into account 2`() =
        runTest(StandardTestDispatcher()) {
            // 1. Account switch while loadHomeFeed is in flight (before updateSections) via coordinator.launchPluginHomeRefresh.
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
            try {
                h.coordinator.launchPluginHomeRefresh(serverA, h.initialEpoch, force = true)
                runCurrent()
                acc1HomeStarted.await()

                // Account switches before loadHomeFeed completes.
                pmHolder.updateAccount(serverAId, loggedIn = true, accountId = "acc-2", bumpRevision = true)
                acc1HomeGate.complete(Result.success(homeFeed("acc1-private", serverAId)))
                advanceUntilIdle()

                assertTrue(
                    "Stale Account 1 home feed must not overwrite listenNowSections after authRevision bump",
                    h.listenNowSections.value.customSections.isEmpty(),
                )
                assertNull(
                    "Stale Account 1 home feed must not be persisted into Account 2 snapshot scope",
                    storage.homeFeedFor(serverAId, "acc-2"),
                )
                assertEquals(0, storage.homeFeedSaveCalls.get())
            } finally {
                h.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }

            // 2. Account switch right between updateSections and saveHomeFeedSnapshot aborts snapshot persistence.
            val pmBetween = FakePluginManagerHolder(
                initialPlugins = listOf(installedPlugin(serverAId, loggedIn = true, accountId = "acc-1")),
                initialAuthRevision = 1L,
            )
            val storageBetween = AccountScopedFakeSnapshotStorage(
                resolveAccountScope = { sid -> pmBetween.accountScopeFor(sid) },
            )
            val sessionCoordinator = ServerSessionCoordinator(
                disconnectAllConnections = {},
                stopLocalWatching = {},
                currentPlaybackServerId = { null },
                stopAndClearPlaybackQueue = {},
            )
            val epoch = sessionCoordinator.activateServerSession(serverAId, isLocalFolder = false) {}
            val directSource = object : FakePluginMusicSource(serverAId, fullCapabilities) {
                override suspend fun loadHomeFeed(): Result<PluginHomeShelfFeed> =
                    Result.success(homeFeed("acc1-between", serverAId))
            }
            val loader = ListenNowLoader(
                libraryRepository = unusedProxy<LibraryRepository>(),
                subsonicApiClient = unusedProxy<SubsonicApiClient>(),
                sessionCoordinator = sessionCoordinator,
                sourceRegistry = MultiPluginSourceRegistry(listOf(directSource)),
                snapshotStorage = storageBetween,
            )
            val sections = MutableStateFlow(ListenNowSectionsState())
            val refreshingEvents = mutableListOf<Boolean>()
            var switchedDuringCommit = false
            loader.loadPluginSections(
                serverId = serverAId,
                epoch = epoch,
                force = true,
                updateSections = { transform ->
                    sections.update(transform)
                    if (!switchedDuringCommit) {
                        switchedDuringCommit = true
                        pmBetween.updateAccount(serverAId, loggedIn = true, accountId = "acc-2", bumpRevision = true)
                    }
                },
                onRefreshingChanged = { refreshingEvents.add(it) },
                isAuthCurrent = { pmBetween.authRevisionFlow.value == 1L },
            )
            assertEquals(0, storageBetween.homeFeedSaveCalls.get())
            assertNull(storageBetween.homeFeedFor(serverAId, "acc-2"))
            assertNull(storageBetween.homeFeedFor(serverAId, "acc-1"))
            assertEquals(listOf(true), refreshingEvents)

            // 3. Account switch during disk I/O inside saveHomeFeedSnapshot keeps scope bound to Account 1 (never Account 2).
            val pmDisk = FakePluginManagerHolder(
                initialPlugins = listOf(installedPlugin(serverAId, loggedIn = true, accountId = "acc-1")),
                initialAuthRevision = 1L,
            )
            val storageDisk = AccountScopedFakeSnapshotStorage(
                resolveAccountScope = { sid -> pmDisk.accountScopeFor(sid) },
            )
            val saveEntered = CompletableDeferred<Unit>()
            val saveRelease = CompletableDeferred<Unit>()
            storageDisk.onBeforeSaveHomeFeed = { _, _ ->
                saveEntered.complete(Unit)
                saveRelease.await()
            }
            val diskStarted = CompletableDeferred<Unit>()
            val diskGate = CompletableDeferred<Result<PluginHomeShelfFeed>>()
            val diskSource = object : FakePluginMusicSource(serverAId, fullCapabilities) {
                override suspend fun loadHomeFeed(): Result<PluginHomeShelfFeed> {
                    diskStarted.complete(Unit)
                    return diskGate.await()
                }
            }
            val hDisk = createPluginCoordinatorHarness(
                sources = listOf(diskSource),
                initialServer = serverA,
                pluginManagerHolder = pmDisk,
                snapshotStorage = storageDisk,
                startObservers = false,
            )
            try {
                hDisk.coordinator.launchPluginHomeRefresh(serverA, hDisk.initialEpoch, force = true)
                runCurrent()
                diskStarted.await()

                diskGate.complete(Result.success(homeFeed("acc1-disk-bound", serverAId)))
                runCurrent()
                saveEntered.await()

                pmDisk.updateAccount(serverAId, loggedIn = true, accountId = "acc-2", bumpRevision = true)
                hDisk.sessionCoordinator.activateServerSession(serverAId, isLocalFolder = false) {}
                saveRelease.complete(Unit)
                advanceUntilIdle()

                assertNull(
                    "Account 1 in-flight disk save must stay bound to Account 1 scope and never write into Account 2",
                    storageDisk.homeFeedFor(serverAId, "acc-2"),
                )
            } finally {
                hDisk.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }

    @Test
    fun `daily recommend songs blocks stale state and snapshot write on clock-boundary account switch and pre-observer authRevision bump`() =
        runTest(StandardTestDispatcher()) {
            // 1. Account switch triggered at clockMs() right between network return and state/snapshot write.
            val dailyStarted = CompletableDeferred<Unit>()
            val dailyGate = CompletableDeferred<Result<PluginDailyRecommendSongs>>()
            val pmHolder = FakePluginManagerHolder(
                initialPlugins = listOf(installedPlugin(serverAId, loggedIn = true, accountId = "acc-1")),
                initialAuthRevision = 1L,
            )
            val storage = AccountScopedFakeSnapshotStorage(
                resolveAccountScope = { sid -> pmHolder.accountScopeFor(sid) },
            )
            val source = object : FakePluginMusicSource(serverAId, fullCapabilities) {
                override suspend fun getDailyRecommendSongs(): Result<PluginDailyRecommendSongs> {
                    dailyStarted.complete(Unit)
                    return dailyGate.await()
                }
            }
            var triggerSwitchOnClock = false
            lateinit var h: PluginCoordinatorTestHarness
            h = createPluginCoordinatorHarness(
                sources = listOf(source),
                initialServer = serverA,
                pluginManagerHolder = pmHolder,
                snapshotStorage = storage,
                clockMs = {
                    if (triggerSwitchOnClock) {
                        triggerSwitchOnClock = false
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
                    25_000L
                },
                startObservers = false,
            )
            try {
                h.coordinator.refreshPluginDailyRecommendations()
                runCurrent()
                dailyStarted.await()

                triggerSwitchOnClock = true
                dailyGate.complete(
                    Result.success(
                        PluginDailyRecommendSongs(songs = persistentListOf(song("acc1-daily", serverAId))),
                    ),
                )
                advanceUntilIdle()

                assertNull(
                    "Account 2 state must not receive Account 1 daily songs",
                    h.coordinator.pluginLibraryState.value.dailySongs,
                )
                assertNull(
                    "Account 2 snapshot scope must not receive Account 1 daily songs",
                    storage.dailySongsFor(serverAId, "acc-2"),
                )
                assertEquals(0, storage.dailySongsSaveCalls.get())
            } finally {
                h.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }

            // 2. Pre-observer authRevision bump blocks both stale success and stale failure writeback.
            val failStarted = CompletableDeferred<Unit>()
            val failGate = CompletableDeferred<Result<PluginDailyRecommendSongs>>()
            val pmRace = FakePluginManagerHolder(
                initialPlugins = listOf(installedPlugin(serverAId, loggedIn = true, accountId = "acc-1")),
                initialAuthRevision = 1L,
            )
            val storageRace = AccountScopedFakeSnapshotStorage(
                resolveAccountScope = { sid -> pmRace.accountScopeFor(sid) },
            )
            val failSource = object : FakePluginMusicSource(serverAId, fullCapabilities) {
                override suspend fun getDailyRecommendSongs(): Result<PluginDailyRecommendSongs> {
                    failStarted.complete(Unit)
                    return failGate.await()
                }
            }
            val hRace = createPluginCoordinatorHarness(
                sources = listOf(failSource),
                initialServer = serverA,
                pluginManagerHolder = pmRace,
                snapshotStorage = storageRace,
                startObservers = false,
            )
            try {
                hRace.coordinator.refreshPluginDailyRecommendations()
                runCurrent()
                failStarted.await()

                pmRace.updateAccount(serverAId, loggedIn = true, accountId = "acc-2", bumpRevision = true)
                failGate.complete(Result.failure(IOException("acc1-daily-error")))
                advanceUntilIdle()

                assertNull(hRace.coordinator.pluginLibraryState.value.dailySongsError)
                assertFalse(hRace.coordinator.pluginLibraryState.value.isLoadingDailySongs)
                assertEquals(0, storageRace.dailySongsSaveCalls.get())
            } finally {
                hRace.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }

    @Test
    fun `slow disk snapshot hydration started for Account 1 does not pollute Account 2 after same-server account switch`() =
        runTest(StandardTestDispatcher()) {
            val acc1HydrationEntered = CompletableDeferred<Unit>()
            val acc1HydrationRelease = CompletableDeferred<Unit>()
            val pmHolder = FakePluginManagerHolder(
                initialPlugins = listOf(installedPlugin(serverAId, loggedIn = true, accountId = "acc-1")),
                initialAuthRevision = 1L,
            )
            val storage = AccountScopedFakeSnapshotStorage(
                resolveAccountScope = { sid -> pmHolder.accountScopeFor(sid) },
            )
            val acc1Daily = PluginDailyRecommendSongs(songs = persistentListOf(song("acc1-daily-hyd", serverAId)))
            val acc1Playlists = PluginUserPlaylistsPage(
                created = persistentListOf(playlist("acc1-pl-hyd", serverAId)),
                page = 1,
                isEnd = true,
            )
            val acc1Albums = PluginCatalogPage(
                items = persistentListOf(album("acc1-al-hyd", serverAId)),
                page = 1,
                isEnd = true,
            )
            val acc1Liked = PluginCatalogPage(
                items = persistentListOf(song("acc1-liked-hyd", serverAId)),
                page = 1,
                isEnd = true,
            )
            storage.seedDailySongs(serverAId, "acc-1", acc1Daily)
            storage.seedPlaylists(serverAId, "acc-1", acc1Playlists)
            storage.seedSavedAlbums(serverAId, "acc-1", acc1Albums)
            storage.seedLikedSongs(serverAId, "acc-1", acc1Liked)

            var pausedOnce = false
            val acc1HydrationReturned = CompletableDeferred<Unit>()
            storage.onLoadDailySongsSnapshot = {
                if (!pausedOnce) {
                    pausedOnce = true
                    acc1HydrationEntered.complete(Unit)
                    withContext(NonCancellable) { acc1HydrationRelease.await() }
                    acc1HydrationReturned.complete(Unit)
                    PluginSnapshotEntry(acc1Daily, 10_000L, "acc-1")
                } else {
                    storage.dailySongsFor(serverAId, pmHolder.accountScopeFor(serverAId))
                }
            }

            val source = object : FakePluginMusicSource(serverAId, fullCapabilities) {
                override suspend fun getDailyRecommendSongs(): Result<PluginDailyRecommendSongs> =
                    Result.success(PluginDailyRecommendSongs())

                override suspend fun getUserPlaylists(page: Int): Result<PluginUserPlaylistsPage> =
                    Result.success(PluginUserPlaylistsPage(page = 1, isEnd = true))
            }
            val h = createPluginCoordinatorHarness(
                sources = listOf(source),
                initialServer = serverA,
                pluginManagerHolder = pmHolder,
                snapshotStorage = storage,
                startObservers = true,
            )
            try {
                // Account 1 hydration starts and suspends on disk read.
                runCurrent()
                acc1HydrationEntered.await()

                // Switch to Account 2 on the same server before Account 1 disk read returns.
                pmHolder.updateAccount(serverAId, loggedIn = true, accountId = "acc-2", bumpRevision = true)
                runCurrent()
                assertEquals(2L, h.coordinator.pluginLibraryState.value.authRevision)

                // Account 1 slow disk read resolves late -> must not pollute Account 2 state.
                acc1HydrationRelease.complete(Unit)
                advanceUntilIdle()
                assertTrue(acc1HydrationReturned.isCompleted)

                with(h.coordinator.pluginLibraryState.value) {
                    assertEquals(2L, authRevision)
                    assertTrue(
                        "Account 2 playlists must not contain Account 1 hydrated playlists",
                        createdPlaylists.none { it.id == "acc1-pl-hyd" },
                    )
                    assertTrue(
                        "Account 2 saved albums must not contain Account 1 hydrated albums",
                        savedAlbums.none { it.id == "acc1-al-hyd" },
                    )
                    assertTrue(
                        "Account 2 liked songs must not contain Account 1 hydrated liked songs",
                        likedSongs.none { it.id == "acc1-liked-hyd" },
                    )
                    assertTrue(
                        "Account 2 daily songs must not contain Account 1 hydrated daily songs",
                        dailySongs?.songs.orEmpty().none { it.id == "acc1-daily-hyd" },
                    )
                }
            } finally {
                h.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }
}
