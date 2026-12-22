package com.amplayer.navidrome.ui.browse

import com.amplayer.navidrome.core.source.PluginCatalogPage
import com.amplayer.navidrome.core.source.PluginHomeShelfFeed
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.fullCapabilities
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.homeFeed
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.installedPlugin
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.serverA
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.serverAId
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.song
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertNull
import org.junit.Ignore
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PluginLibraryCoordinatorKnownHazardsTest {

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
}
