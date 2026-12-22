package com.amplayer.navidrome.ui.browse

import com.amplayer.navidrome.core.model.Podcast
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.ServerKind
import com.amplayer.navidrome.core.source.PluginShelfItem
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
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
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

    private fun assertFalseOrNotPresent(list: List<String>, key: String) {
        assertTrue("Expected $key to be evicted by HOME_SECTION_PAGE_SIZE cap", key !in list)
    }
}
