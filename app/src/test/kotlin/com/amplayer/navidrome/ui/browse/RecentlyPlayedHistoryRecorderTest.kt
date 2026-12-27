package com.amplayer.navidrome.ui.browse

import com.amplayer.navidrome.core.model.Podcast
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.ServerKind
import com.amplayer.navidrome.core.source.PluginShelfItem
import com.amplayer.navidrome.core.source.PluginSnapshotEntry
import com.amplayer.navidrome.ui.ListenNowLoader
import com.amplayer.navidrome.ui.ListenNowSectionsState
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.album
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.fullCapabilities
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.installedPlugin
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.playlist
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.serverA
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.serverAId
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.serverB
import com.amplayer.navidrome.ui.browse.PluginConcurrencyTestFixtures.serverBId
import com.amplayer.navidrome.ui.plugin.PluginLibraryState
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.collections.immutable.persistentListOf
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
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RecentlyPlayedHistoryRecorderTest {

    private val subsonicServerAId = ServerId("srv-nas-a")
    private val subsonicServerBId = ServerId("srv-nas-b")
    private val subsonicServerA = ServerConfig(
        id = subsonicServerAId,
        name = "NAS A",
        primaryUrl = "https://nas-a.example.com",
        username = "listener",
        kind = ServerKind.SUBSONIC,
        isActive = true,
    )
    private val subsonicServerB = ServerConfig(
        id = subsonicServerBId,
        name = "NAS B",
        primaryUrl = "https://nas-b.example.com",
        username = "listener",
        kind = ServerKind.SUBSONIC,
        isActive = true,
    )

    @Test
    fun `non-plugin recording deduplicates moves to head caps at HOME_SECTION_PAGE_SIZE isolates per server and restores on switch back`() =
        runTest(StandardTestDispatcher()) {
            val h = createPluginCoordinatorHarness(
                sources = emptyList(),
                initialServer = subsonicServerA,
                startObservers = false,
            )
            val recorder = RecentlyPlayedHistoryRecorder(
                scope = h.coordinatorScope,
                activeServer = h.activeServer,
                sessionCoordinator = h.sessionCoordinator,
                listenNowSections = h.listenNowSections,
                pluginCoordinator = h.coordinator,
                snapshotStorage = h.snapshotStorage,
            )
            try {
                val cap = ListenNowLoader.HOME_SECTION_PAGE_SIZE
                // Record cap + 3 distinct albums on Server A.
                for (i in 1..(cap + 3)) {
                    recorder.recordAlbum(album("a-$i", subsonicServerAId))
                }
                val afterCap = h.listenNowSections.value.recentItems.map { it.stableKey }
                assertEquals(cap, afterCap.size)
                assertEquals("album:a-${cap + 3}", afterCap.first())
                assertFalseOrNotPresent(afterCap, "album:a-1")

                // Re-recording an existing item moves it to head without duplication.
                recorder.recordAlbum(album("a-5", subsonicServerAId))
                val afterPromote = h.listenNowSections.value.recentItems.map { it.stableKey }
                assertEquals(cap, afterPromote.size)
                assertEquals("album:a-5", afterPromote.first())
                assertEquals(1, afterPromote.count { it == "album:a-5" })

                // Recording an item for inactive Server B does NOT overwrite Server A's active shelf.
                recorder.recordPlaylist(playlist("b-pl-1", subsonicServerBId))
                assertEquals("album:a-5", h.listenNowSections.value.recentItems.first().stableKey)

                // Switch active server to B and clear shelf -> restoreForServer(B) restores only B's item.
                h.activeServer.value = subsonicServerB
                h.listenNowSections.value = ListenNowSectionsState()
                recorder.restoreForServer(subsonicServerBId)
                assertEquals(
                    listOf("playlist:b-pl-1"),
                    h.listenNowSections.value.recentItems.map { it.stableKey },
                )

                // Switch back to A -> restoreForServer(A) restores exact A history.
                h.activeServer.value = subsonicServerA
                h.listenNowSections.value = ListenNowSectionsState()
                recorder.restoreForServer(subsonicServerAId)
                assertEquals(afterPromote, h.listenNowSections.value.recentItems.map { it.stableKey })
            } finally {
                h.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }

    @Test
    fun `plugin album playlist and podcast recording updates state normalizes null podcast serverId and persists consecutive items`() =
        runTest(StandardTestDispatcher()) {
            val pmHolder = FakePluginManagerHolder(
                initialPlugins = listOf(installedPlugin(serverAId, loggedIn = true, accountId = "acc-1")),
                initialAuthRevision = 1L,
            )
            val storage = AccountScopedFakeSnapshotStorage(
                resolveAccountScope = { sid -> pmHolder.accountScopeFor(sid) },
            )
            val h = createPluginCoordinatorHarness(
                sources = listOf(FakePluginMusicSource(serverAId, fullCapabilities)),
                initialServer = serverA,
                pluginManagerHolder = pmHolder,
                snapshotStorage = storage,
                startObservers = false,
            )
            val recorder = RecentlyPlayedHistoryRecorder(
                scope = h.coordinatorScope,
                activeServer = h.activeServer,
                sessionCoordinator = h.sessionCoordinator,
                listenNowSections = h.listenNowSections,
                pluginCoordinator = h.coordinator,
                snapshotStorage = storage,
            )
            try {
                // Record consecutive distinct items back-to-back in the same session: none may cancel the earlier one.
                recorder.recordAlbum(album("al-1", serverAId))
                recorder.recordPlaylist(playlist("pl-1", serverAId))
                recorder.recordPodcast(Podcast(id = "pod-1", serverId = null, title = "Pod 1"))
                advanceUntilIdle()

                assertEquals(
                    listOf("podcast:pod-1", "playlist:pl-1", "album:al-1"),
                    h.coordinator.pluginLibraryState.value.recentlyPlayedItems.map { it.stableKey },
                )
                assertEquals(3, storage.recentlyPlayedRecordCalls.get())
                val persisted = storage.recentlyPlayedFor(serverAId, "acc-1")
                assertEquals(3, persisted.size)
                assertTrue(persisted[0] is PluginShelfItem.AlbumItem)
                assertTrue(persisted[1] is PluginShelfItem.PlaylistItem)
                val persistedPodcast = persisted[2] as PluginShelfItem.PodcastItem
                assertEquals("pod-1", persistedPodcast.podcast.id)
                assertEquals(serverAId, persistedPodcast.podcast.serverId)
            } finally {
                h.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }

    @Test
    fun `account switch source switch and cancelAll before queued plugin persistence write zero stale items`() =
        runTest(StandardTestDispatcher()) {
            val pmHolder = FakePluginManagerHolder(
                initialPlugins = listOf(installedPlugin(serverAId, loggedIn = true, accountId = "acc-1")),
                initialAuthRevision = 1L,
            )
            val storage = AccountScopedFakeSnapshotStorage(
                resolveAccountScope = { sid -> pmHolder.accountScopeFor(sid) },
            )
            val h = createPluginCoordinatorHarness(
                sources = listOf(
                    FakePluginMusicSource(serverAId, fullCapabilities),
                    FakePluginMusicSource(serverBId, fullCapabilities),
                ),
                initialServer = serverA,
                pluginManagerHolder = pmHolder,
                snapshotStorage = storage,
                startObservers = false,
            )
            val recorder = RecentlyPlayedHistoryRecorder(
                scope = h.coordinatorScope,
                activeServer = h.activeServer,
                sessionCoordinator = h.sessionCoordinator,
                listenNowSections = h.listenNowSections,
                pluginCoordinator = h.coordinator,
                snapshotStorage = storage,
            )
            try {
                // 1. Account switch (authRevision 1 -> 2) before queued persistence runs.
                recorder.recordAlbum(album("acc1-al", serverAId))
                pmHolder.updateAccount(serverAId, loggedIn = true, accountId = "acc-2", bumpRevision = true)
                h.coordinator.updateState {
                    PluginLibraryState(
                        serverId = serverAId,
                        authRevision = 2L,
                        isLoggedIn = true,
                        supportsUserAuth = true,
                        capabilities = fullCapabilities,
                    )
                }
                advanceUntilIdle()
                assertEquals(0, storage.recentlyPlayedRecordCalls.get())
                assertTrue(storage.recentlyPlayedFor(serverAId, "acc-2").isEmpty())

                // 2. cancelAll() before queued persistence runs.
                recorder.recordPlaylist(playlist("acc2-cancel-pl", serverAId))
                recorder.cancelAll()
                advanceUntilIdle()
                assertEquals(0, storage.recentlyPlayedRecordCalls.get())
                assertTrue(storage.recentlyPlayedFor(serverAId, "acc-2").isEmpty())

                // 3. Source switch (serverA -> serverB, epoch bump) before queued persistence runs.
                recorder.recordPodcast(Podcast(id = "acc2-switch-pod", serverId = serverAId, title = "Pod"))
                h.sessionCoordinator.prepareSwitch(serverBId)
                h.activeServer.value = serverB
                advanceUntilIdle()
                assertEquals(0, storage.recentlyPlayedRecordCalls.get())
                assertTrue(storage.recentlyPlayedFor(serverAId, "acc-2").isEmpty())
                assertTrue(storage.recentlyPlayedFor(serverBId, "acc-2").isEmpty())
            } finally {
                h.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }

    @Test
    fun `same-account authRevision bump preserves in-memory recentlyPlayedItems and does not drop queued persist while logout and account switch clear`() =
        runTest(StandardTestDispatcher()) {
            val nowMs = AtomicLong(20_000L)
            val pmHolder = FakePluginManagerHolder(
                initialPlugins = listOf(installedPlugin(serverAId, loggedIn = true, accountId = "acc-1")),
                initialAuthRevision = 1L,
            )
            val storage = AccountScopedFakeSnapshotStorage(
                resolveAccountScope = { sid -> pmHolder.accountScopeFor(sid) },
                nowMs = nowMs::get,
            )
            val h = createPluginCoordinatorHarness(
                sources = listOf(FakePluginMusicSource(serverAId, fullCapabilities)),
                initialServer = serverA,
                pluginManagerHolder = pmHolder,
                snapshotStorage = storage,
                clockMs = nowMs::get,
                startObservers = true,
            )
            val recorder = RecentlyPlayedHistoryRecorder(
                scope = h.coordinatorScope,
                activeServer = h.activeServer,
                sessionCoordinator = h.sessionCoordinator,
                listenNowSections = h.listenNowSections,
                pluginCoordinator = h.coordinator,
                snapshotStorage = storage,
            )
            try {
                advanceUntilIdle()

                // Queue a plugin recently-played record and immediately bump authRevision for the SAME account
                // before the persist coroutine executes.
                nowMs.set(25_000L)
                recorder.recordAlbum(album("same-acc-al", serverAId))
                assertEquals(
                    listOf("album:same-acc-al"),
                    h.coordinator.pluginLibraryState.value.recentlyPlayedItems.map { it.stableKey },
                )

                pmHolder.updateAccount(serverAId, loggedIn = true, accountId = "acc-1", bumpRevision = true)
                runCurrent()
                // In-memory recentlyPlayedItems MUST remain preserved immediately (never wiped to empty).
                assertEquals(2L, h.coordinator.pluginLibraryState.value.authRevision)
                assertEquals(
                    listOf("album:same-acc-al"),
                    h.coordinator.pluginLibraryState.value.recentlyPlayedItems.map { it.stableKey },
                )
                advanceUntilIdle()

                assertEquals(
                    "Same-account authRevision bump must not drop queued disk persist",
                    1,
                    storage.recentlyPlayedRecordCalls.get(),
                )
                assertEquals(
                    listOf("same-acc-al"),
                    storage.recentlyPlayedFor(serverAId, "acc-1")
                        .filterIsInstance<PluginShelfItem.AlbumItem>()
                        .map { it.album.id },
                )

                // Logout MUST wipe in-memory recentlyPlayedItems and reject any queued pre-logout persist.
                nowMs.set(26_000L)
                recorder.recordPlaylist(playlist("pre-logout-pl", serverAId))
                pmHolder.updateAccount(serverAId, loggedIn = false, accountId = null, bumpRevision = true)
                advanceUntilIdle()
                assertFalse(h.coordinator.pluginLibraryState.value.isLoggedIn)
                assertTrue(
                    "Logout must clear in-memory recentlyPlayedItems",
                    h.coordinator.pluginLibraryState.value.recentlyPlayedItems.isEmpty(),
                )
                assertEquals(1, storage.recentlyPlayedRecordCalls.get())

                // Switching directly from acc-1 to acc-2 MUST clear acc-1's recentlyPlayedItems.
                pmHolder.updateAccount(serverAId, loggedIn = true, accountId = "acc-1", bumpRevision = true)
                advanceUntilIdle()
                nowMs.set(27_000L)
                recorder.recordAlbum(album("acc1-only", serverAId))
                advanceUntilIdle()
                assertTrue(h.coordinator.pluginLibraryState.value.recentlyPlayedItems.any { it.stableKey == "album:acc1-only" })

                pmHolder.updateAccount(serverAId, loggedIn = true, accountId = "acc-2", bumpRevision = true)
                advanceUntilIdle()
                assertTrue(
                    "Direct account switch acc-1 -> acc-2 must isolate recentlyPlayedItems",
                    h.coordinator.pluginLibraryState.value.recentlyPlayedItems.isEmpty(),
                )
            } finally {
                h.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }

    @Test
    fun `cold-start anon to authenticated carries over newly recorded items ahead of older disk history and isolates post-logout cross-account login`() =
        runTest(StandardTestDispatcher()) {
            val nowMs = AtomicLong(10_000L)
            val pmHolder = FakePluginManagerHolder(
                initialPlugins = listOf(installedPlugin(serverAId, loggedIn = false, accountId = null)),
                initialAuthRevision = 1L,
            )
            val storage = AccountScopedFakeSnapshotStorage(
                resolveAccountScope = { sid -> pmHolder.accountScopeFor(sid) },
                nowMs = nowMs::get,
            )
            // Older persisted history already exists for acc-1 from a previous session.
            storage.seedRecentlyPlayed(
                serverId = serverAId,
                accountScope = "acc-1",
                items = listOf(PluginShelfItem.AlbumItem(album("acc1-older", serverAId))),
                savedAtMs = 5_000L,
            )
            val h = createPluginCoordinatorHarness(
                sources = listOf(FakePluginMusicSource(serverAId, fullCapabilities)),
                initialServer = serverA,
                pluginManagerHolder = pmHolder,
                snapshotStorage = storage,
                clockMs = nowMs::get,
                startObservers = true,
            )
            val recorder = RecentlyPlayedHistoryRecorder(
                scope = h.coordinatorScope,
                activeServer = h.activeServer,
                sessionCoordinator = h.sessionCoordinator,
                listenNowSections = h.listenNowSections,
                pluginCoordinator = h.coordinator,
                snapshotStorage = storage,
            )
            try {
                advanceUntilIdle()
                assertFalse(h.coordinator.pluginLibraryState.value.isLoggedIn)

                // User plays an album while cold-start auth is still anonymous.
                nowMs.set(15_000L)
                recorder.recordAlbum(album("cold-start-al", serverAId))
                assertEquals(
                    listOf("album:cold-start-al"),
                    h.coordinator.pluginLibraryState.value.recentlyPlayedItems.map { it.stableKey },
                )

                // Pause disk hydration for acc-1 so we can prove in-memory cold-start items are never wiped
                // even before async hydration returns.
                val acc1LoadEntered = CompletableDeferred<Unit>()
                val acc1LoadRelease = CompletableDeferred<Unit>()
                storage.onLoadRecentlyPlayedItems = { sid ->
                    acc1LoadEntered.complete(Unit)
                    acc1LoadRelease.await()
                    PluginSnapshotEntry(
                        data = persistentListOf(PluginShelfItem.AlbumItem(album("acc1-older", sid))),
                        savedAtEpochMs = 5_000L,
                        accountScopeKey = "acc-1",
                    )
                }

                // Cold-start auth converges anon -> acc-1 before or after persist executes.
                pmHolder.updateAccount(serverAId, loggedIn = true, accountId = "acc-1", bumpRevision = true)
                runCurrent()
                acc1LoadEntered.await()
                assertEquals(
                    "Cold-start anon -> authenticated must preserve newly recorded item before hydration completes",
                    listOf("album:cold-start-al"),
                    h.coordinator.pluginLibraryState.value.recentlyPlayedItems.map { it.stableKey },
                )
                storage.onLoadRecentlyPlayedItems = null
                acc1LoadRelease.complete(Unit)
                advanceUntilIdle()

                assertEquals(
                    "Fresher cold-start item must merge ahead of older persisted account history",
                    listOf("album:cold-start-al", "album:acc1-older"),
                    h.coordinator.pluginLibraryState.value.recentlyPlayedItems.map { it.stableKey },
                )
                val persistedAcc1Keys = storage.recentlyPlayedFor(serverAId, "acc-1").map { item ->
                    when (item) {
                        is PluginShelfItem.AlbumItem -> "album:${item.album.id}"
                        is PluginShelfItem.PlaylistItem -> "playlist:${item.playlist.id}"
                        is PluginShelfItem.PodcastItem -> "podcast:${item.podcast.id}"
                        is PluginShelfItem.SongItem -> "song:${item.song.id}"
                        is PluginShelfItem.ArtistItem -> "artist:${item.artist.id}"
                    }
                }
                assertTrue("Cold-start item must be persisted in acc-1 scope", "album:cold-start-al" in persistedAcc1Keys)

                // Logout from acc-1, record as guest, then login as acc-2 -> acc-2 must NOT inherit pre-login item.
                pmHolder.updateAccount(serverAId, loggedIn = false, accountId = null, bumpRevision = true)
                advanceUntilIdle()
                nowMs.set(16_000L)
                recorder.recordAlbum(album("guest-after-logout", serverAId))
                pmHolder.updateAccount(serverAId, loggedIn = true, accountId = "acc-2", bumpRevision = true)
                advanceUntilIdle()
                assertTrue(
                    "Post-logout cross-account login (acc-1 -> logout -> acc-2) must stay isolated",
                    h.coordinator.pluginLibraryState.value.recentlyPlayedItems.isEmpty(),
                )
            } finally {
                h.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }

    @Test
    fun `concurrent record and slow hydration serialize per server and merge by playedAtEpochMs without clobbering newer items`() =
        runTest(StandardTestDispatcher()) {
            val nowMs = AtomicLong(10_000L)
            val hydrationEntered = CompletableDeferred<Unit>()
            val hydrationRelease = CompletableDeferred<Unit>()
            val inCriticalSection = AtomicInteger(0)
            var overlapDetected = false

            val pmHolder = FakePluginManagerHolder(
                initialPlugins = listOf(installedPlugin(serverAId, loggedIn = true, accountId = "acc-1")),
                initialAuthRevision = 1L,
            )
            val storage = AccountScopedFakeSnapshotStorage(
                resolveAccountScope = { sid -> pmHolder.accountScopeFor(sid) },
                nowMs = nowMs::get,
            )
            val staleDiskItems = persistentListOf<PluginShelfItem>(
                PluginShelfItem.AlbumItem(album("disk-old-1", serverAId)),
                PluginShelfItem.AlbumItem(album("disk-old-2", serverAId)),
            )
            var pausedFirstLoad = false
            storage.onLoadRecentlyPlayedItems = {
                if (inCriticalSection.incrementAndGet() > 1) overlapDetected = true
                try {
                    if (!pausedFirstLoad) {
                        pausedFirstLoad = true
                        hydrationEntered.complete(Unit)
                        hydrationRelease.await()
                    }
                    PluginSnapshotEntry(
                        data = staleDiskItems,
                        savedAtEpochMs = 5_000L,
                        accountScopeKey = "acc-1",
                    )
                } finally {
                    inCriticalSection.decrementAndGet()
                }
            }
            storage.onBeforeRecordRecentlyPlayedItem = { _, _ ->
                if (inCriticalSection.incrementAndGet() > 1) overlapDetected = true
                inCriticalSection.decrementAndGet()
            }

            val h = createPluginCoordinatorHarness(
                sources = listOf(FakePluginMusicSource(serverAId, fullCapabilities)),
                initialServer = serverA,
                pluginManagerHolder = pmHolder,
                snapshotStorage = storage,
                clockMs = nowMs::get,
                startObservers = true,
            )
            val recorder = RecentlyPlayedHistoryRecorder(
                scope = h.coordinatorScope,
                activeServer = h.activeServer,
                sessionCoordinator = h.sessionCoordinator,
                listenNowSections = h.listenNowSections,
                pluginCoordinator = h.coordinator,
                snapshotStorage = storage,
            )
            try {
                // Initial hydration starts and suspends while reading stale disk snapshot (t=5_000).
                runCurrent()
                hydrationEntered.await()

                // While hydration is in flight, user rapidly plays disk-old-2 (re-play) and live-new-1 at t=12_000..13_000.
                nowMs.set(12_000L)
                recorder.recordAlbum(album("disk-old-2", serverAId))
                nowMs.set(13_000L)
                recorder.recordPlaylist(playlist("live-new-1", serverAId))
                runCurrent()

                // Disk writes wait for the per-server mutex held by hydration; zero overlap.
                assertEquals(0, storage.recentlyPlayedRecordCalls.get())

                // Release slow stale disk hydration -> fresher in-memory items MUST remain ahead of stale disk items.
                hydrationRelease.complete(Unit)
                advanceUntilIdle()

                assertFalse("Hydration and persist must never overlap on the same serverId", overlapDetected)
                assertEquals(
                    listOf("playlist:live-new-1", "album:disk-old-2", "album:disk-old-1"),
                    h.coordinator.pluginLibraryState.value.recentlyPlayedItems.map { it.stableKey },
                )
                assertEquals(2, storage.recentlyPlayedRecordCalls.get())
                val persistedOrder = storage.recentlyPlayedFor(serverAId, "acc-1").map { item ->
                    when (item) {
                        is PluginShelfItem.AlbumItem -> "album:${item.album.id}"
                        is PluginShelfItem.PlaylistItem -> "playlist:${item.playlist.id}"
                        else -> "other"
                    }
                }
                assertEquals(listOf("album:disk-old-2", "playlist:live-new-1"), persistedOrder)

                // Now simulate a fresher disk snapshot (t=50_000) arriving on same-account refresh ->
                // strictly newer disk items sort ahead of older in-memory items without losing older entries.
                storage.onLoadRecentlyPlayedItems = {
                    PluginSnapshotEntry(
                        data = persistentListOf(
                            PluginShelfItem.AlbumItem(album("disk-fresher-1", serverAId)),
                        ),
                        savedAtEpochMs = 50_000L,
                        accountScopeKey = "acc-1",
                    )
                }
                pmHolder.updateAccount(serverAId, loggedIn = true, accountId = "acc-1", bumpRevision = true)
                advanceUntilIdle()

                assertEquals(
                    listOf("album:disk-fresher-1", "playlist:live-new-1", "album:disk-old-2", "album:disk-old-1"),
                    h.coordinator.pluginLibraryState.value.recentlyPlayedItems.map { it.stableKey },
                )
            } finally {
                h.coordinatorScope.coroutineContext[Job]?.cancelChildren()
            }
        }

    private fun assertFalseOrNotPresent(list: List<String>, key: String) {
        assertTrue("Expected $key to be evicted by HOME_SECTION_PAGE_SIZE cap", key !in list)
    }
}
