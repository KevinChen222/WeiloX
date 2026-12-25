package com.amplayer.navidrome.core.playback.sync

import androidx.paging.PagingData
import com.amplayer.navidrome.core.database.LibraryRepository
import com.amplayer.navidrome.core.database.PlaybackPersistenceRepository
import com.amplayer.navidrome.core.database.SearchUiResult
import com.amplayer.navidrome.core.database.StarTargetType
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.Genre
import com.amplayer.navidrome.core.model.MusicFolder
import com.amplayer.navidrome.core.model.PlaybackQueueSnapshot
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.AlbumListType
import com.amplayer.navidrome.core.model.AlbumWithSongs
import com.amplayer.navidrome.core.model.ArtistWithAlbums
import com.amplayer.navidrome.core.model.PlaylistWithSongs
import com.amplayer.navidrome.core.model.StarredItems
import com.amplayer.navidrome.core.source.PluginCollectionType
import com.amplayer.navidrome.core.source.PluginErrorCode
import com.amplayer.navidrome.core.source.PluginScrobbleRequest
import com.amplayer.navidrome.core.source.PluginSourceException
import com.amplayer.navidrome.core.source.SourceCapabilities
import com.amplayer.navidrome.core.source.SourceRegistry
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class StarSyncManagerTest {

    private val serverId = ServerId.forPlugin("weilox.navidrome@home")

    @Test
    fun offlineMutationsWriteLocalRoomImmediatelyAndReplayChronologicallyWithStarredAlignment() = runTest {
        val persistence = FakePersistenceRepo()
        val syncRepo = InMemorySyncMutationRepository()
        val libraryRepo = FakeLibraryRepo()
        val api = RecordingStarAndScrobbleApi(online = false)
        var scheduledCount = 0
        var clock = 1_000L

        val manager = StarSyncManager(
            persistenceRepository = persistence,
            syncMutationRepository = syncRepo,
            libraryRepository = libraryRepo,
            sourceRegistry = api,
            syncScheduler = { scheduledCount++ },
            isOfflineMode = { !api.online },
            clockMs = { clock.also { clock += 1_000L } },
        )

        // 1. Offline mutations for Song, Album, Artist
        manager.setStarred(serverId, StarTargetType.SONG, "song-1", isStarred = true)
        manager.setStarred(serverId, StarTargetType.ALBUM, "alb-1", isStarred = true)
        manager.setStarred(serverId, StarTargetType.ARTIST, "art-1", isStarred = false)

        // Local Room state updated optimistically right away
        assertEquals(true, persistence.songStarred["song-1"])
        assertEquals(true, syncRepo.albumStarredLocal["alb-1"])
        assertEquals(false, syncRepo.artistStarredLocal["art-1"])
        assertEquals(3, syncRepo.starMutations.size)
        assertEquals(3, scheduledCount)
        assertTrue(api.starEvents.isEmpty())

        // Also queue 2 offline scrobbles out of insertion order by timestamp
        syncRepo.enqueueScrobble(serverId, "song-b", playedAtEpochMs = 20_000L)
        syncRepo.enqueueScrobble(serverId, "song-a", playedAtEpochMs = 10_000L)

        // 2. Network comes back -> OfflineSyncWorker invokes the shared delivery coordinator.
        api.online = true
        val outcome = OfflineSyncDelivery(syncRepo, api, manager).drain(listOf(serverId))
        assertEquals(OfflineSyncDelivery.Outcome.COMPLETE, outcome)

        // Scrobbles replayed in chronological order in one batch + optimistic local play updates recorded
        assertEquals(1, api.scrobbleBatches.size)
        assertEquals(listOf("song-a", "song-b"), api.scrobbleBatches[0].first)
        assertEquals(listOf(10_000L, 20_000L), api.scrobbleBatches[0].second)
        assertEquals(
            listOf(
                Triple(serverId, "song-a", 10_000L),
                Triple(serverId, "song-b", 20_000L),
            ),
            syncRepo.scrobblePlayLocalUpdates,
        )
        assertTrue(syncRepo.scrobbles.isEmpty())

        // Star mutations replayed in exact chronological order + getStarred2 aligned
        assertEquals(
            listOf(
                "star:song:song-1",
                "star:album:alb-1",
                "unstar:artist:art-1",
            ),
            api.starEvents,
        )
        assertTrue(syncRepo.starMutations.isEmpty())
        assertEquals(1, libraryRepo.refreshStarredCount)
    }

    @Test
    fun transientOnlineFailureFallsBackToPendingQueueAndSchedulesSync() = runTest {
        val persistence = FakePersistenceRepo()
        val syncRepo = InMemorySyncMutationRepository()
        val libraryRepo = FakeLibraryRepo()
        val api = RecordingStarAndScrobbleApi(online = true, failRemote = true)
        var scheduled = 0

        val manager = StarSyncManager(
            persistenceRepository = persistence,
            syncMutationRepository = syncRepo,
            libraryRepository = libraryRepo,
            sourceRegistry = api,
            syncScheduler = { scheduled++ },
            isOfflineMode = { false },
        )

        manager.setStarred(serverId, StarTargetType.SONG, "song-9", isStarred = true)
        assertEquals(true, persistence.songStarred["song-9"])
        assertEquals(1, syncRepo.starMutations.size)
        assertEquals(1, scheduled)
    }

    @Test
    fun localFolderStar_updatesLocalRoomOnlyWithZeroRemoteSyncOrQueue() = runTest {
        val localServerId = ServerId("${ServerId.LOCAL_PREFIX}folder-1")
        val persistence = FakePersistenceRepo()
        val syncRepo = InMemorySyncMutationRepository()
        val libraryRepo = FakeLibraryRepo()
        val api = RecordingStarAndScrobbleApi(online = true, failRemote = true)
        var scheduled = 0

        val manager = StarSyncManager(
            persistenceRepository = persistence,
            syncMutationRepository = syncRepo,
            libraryRepository = libraryRepo,
            sourceRegistry = api,
            syncScheduler = { scheduled++ },
            isOfflineMode = { false },
        )

        manager.setStarred(localServerId, StarTargetType.SONG, "local-s1", isStarred = true)
        manager.setStarred(localServerId, StarTargetType.ALBUM, "local-a1", isStarred = true)
        manager.setStarred(localServerId, StarTargetType.ARTIST, "local-ar1", isStarred = true)

        assertEquals(true, persistence.songStarred["local-s1"])
        assertEquals(true, syncRepo.albumStarredLocal["local-a1"])
        assertEquals(true, syncRepo.artistStarredLocal["local-ar1"])
        assertTrue(api.starEvents.isEmpty())
        assertTrue(syncRepo.starMutations.isEmpty())
        assertEquals(0, scheduled)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun replayFairlyDrainsMultiplePagesAndKeepsFailedServerRows() = runTest {
        val repo = InMemorySyncMutationRepository()
        val unavailable = ServerId.forPlugin("weilox.navidrome@unavailable")
        val otherServer = ServerId.forPlugin("weilox.navidrome@other")
        val local = ServerId("${ServerId.LOCAL_PREFIX}local")
        repeat(215) { repo.enqueueScrobble(serverId, "song-$it", it.toLong()) }
        repeat(205) { repo.enqueueStarMutation(serverId, StarTargetType.SONG, "star-$it", true, it.toLong()) }
        repo.enqueueScrobble(unavailable, "blocked", 0L)
        repo.enqueueScrobble(otherServer, "other", 0L)
        repo.enqueueScrobble(local, "local", 0L)
        val api = RecordingStarAndScrobbleApi(online = true)
        api.beforeScrobble = { server, _ -> if (server == unavailable) throw IOException("unreachable") }
        val delivery = delivery(repo, api)
        val servers = listOf(unavailable, serverId, otherServer, local)

        assertEquals(OfflineSyncDelivery.Outcome.MORE, delivery.drain(servers))
        assertEquals(listOf(unavailable, serverId, otherServer), api.scrobbleServers.take(3))
        assertTrue(repo.getPendingScrobbles(serverId).isEmpty())
        assertTrue(repo.getPendingScrobbles(otherServer).isEmpty())
        assertEquals(1, repo.getPendingScrobbles(unavailable).single().retryCount)
        assertEquals(1, repo.getPendingScrobbles(local).size)

        // The first wake used 85 of this server's 90 request slots. An immediate wake
        // uses the last five and leaves both the backlog and the unavailable server for retry.
        assertEquals(OfflineSyncDelivery.Outcome.RETRY, delivery.drain(servers))
        assertEquals(85, api.starEvents.size)
        assertEquals(1, repo.getPendingScrobbles(unavailable).single().retryCount)
        advanceTimeBy(30_000L)
        assertEquals(OfflineSyncDelivery.Outcome.MORE, delivery.drain(servers))
        advanceTimeBy(30_000L)
        assertEquals(OfflineSyncDelivery.Outcome.RETRY, delivery.drain(servers))
        assertEquals((0..204).map { "star:song:star-$it" }, api.starEvents)
        assertTrue(repo.starMutations.isEmpty())
        assertEquals((0..214).map { "song-$it" }, api.scrobbleBatches.flatMap { it.first }.filter { it != "other" })
        assertEquals(3, repo.getPendingScrobbles(unavailable).single().retryCount)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun concurrentWorkerAndOnlineSendOnlyOnceAndCancellationRetainsRows() = runTest {
        val repo = InMemorySyncMutationRepository()
        repo.enqueueScrobble(serverId, "qualified", 42L)
        val api = RecordingStarAndScrobbleApi(online = true)
        val entered = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        api.beforeScrobble = { _, songs ->
            assertEquals(songs, repo.getPendingScrobbles(serverId).map { it.songId })
            entered.complete(Unit)
            resume.await()
        }
        val delivery = delivery(repo, api)
        val interrupted = launch { delivery.drain(listOf(serverId)) }
        entered.await()
        interrupted.cancelAndJoin()
        assertEquals(0, repo.getPendingScrobbles(serverId).single().retryCount)
        assertTrue(api.scrobbleBatches.isEmpty())

        val restartedDelivery = delivery(repo, api)
        val first = async { restartedDelivery.drain(listOf(serverId)) }
        val second = async { restartedDelivery.sendOnlinePage(serverId) { true } }
        runCurrent()
        assertEquals(2, api.scrobbleServers.size)
        resume.complete(Unit)
        assertEquals(OfflineSyncDelivery.Outcome.COMPLETE, first.await())
        second.await()
        assertEquals(2, api.scrobbleServers.size)
        assertEquals(listOf(listOf("qualified") to listOf(42L)), api.scrobbleBatches)
        assertTrue(repo.getPendingScrobbles(serverId).isEmpty())
    }

    @Test
    fun offlineModeLeavesPersistedRowsUntouchedForLaterRecovery() = runTest {
        val repo = InMemorySyncMutationRepository()
        repo.enqueueScrobble(serverId, "qualified", 42L)
        val api = RecordingStarAndScrobbleApi(online = true)
        assertEquals(OfflineSyncDelivery.Outcome.COMPLETE, delivery(repo, api).drain(listOf(serverId)) { false })
        assertTrue(api.scrobbleServers.isEmpty())
        assertTrue(repo.scrobblePlayLocalUpdates.isEmpty())
        assertEquals(1, repo.getPendingScrobbles(serverId).size)

        assertEquals(OfflineSyncDelivery.Outcome.COMPLETE, delivery(repo, api).drain(listOf(serverId)))
        assertEquals(listOf(serverId), api.scrobbleServers)
        assertEquals(listOf(Triple(serverId, "qualified", 42L)), repo.scrobblePlayLocalUpdates)
        assertTrue(repo.getPendingScrobbles(serverId).isEmpty())
    }

    @Test
    fun failedScrobbleDoesNotApplyOptimisticLocalPlayUpdate() = runTest {
        val repo = InMemorySyncMutationRepository()
        repo.enqueueScrobble(serverId, "s-retry", 9_000L)
        val api = RecordingStarAndScrobbleApi(online = true, failRemote = true)

        assertEquals(OfflineSyncDelivery.Outcome.RETRY, delivery(repo, api).drain(listOf(serverId)))
        assertTrue(repo.scrobblePlayLocalUpdates.isEmpty())
        assertEquals(1, repo.getPendingScrobbles(serverId).size)
    }

    @Test
    fun unsupportedPluginSkipsRemoteSyncRoomCatalogWritesAndScrobbles() = runTest {
        val pluginServerId = ServerId.forPlugin("netease")
        val persistence = FakePersistenceRepo()
        val syncRepo = InMemorySyncMutationRepository()
        val libraryRepo = FakeLibraryRepo()
        val api = RecordingStarAndScrobbleApi(
            online = true,
            capabilitiesOverride = mapOf(
                pluginServerId to SourceCapabilities.PLUGIN_DEFAULT.copy(
                    supportsSongLikeMutation = false,
                    supportsCollectionSaveMutation = false,
                    supportsScrobble = false,
                    supportsFullCatalogSync = false,
                ),
            ),
        )
        var scheduledCount = 0

        val manager = StarSyncManager(
            persistenceRepository = persistence,
            syncMutationRepository = syncRepo,
            libraryRepository = libraryRepo,
            sourceRegistry = api,
            syncScheduler = { scheduledCount++ },
            isOfflineMode = { false },
            clockMs = { 5_000L },
        )

        manager.setStarred(pluginServerId, StarTargetType.SONG, "p-song-1", isStarred = true)
        manager.setStarred(pluginServerId, StarTargetType.ALBUM, "p-alb-1", isStarred = true)
        manager.setStarred(pluginServerId, StarTargetType.ARTIST, "p-art-1", isStarred = true)

        assertTrue(persistence.songStarred.isEmpty())
        assertTrue(syncRepo.albumStarredLocal.isEmpty())
        assertTrue(syncRepo.artistStarredLocal.isEmpty())
        assertTrue(syncRepo.starMutations.isEmpty())
        assertEquals(0, scheduledCount)
        assertTrue(api.starEvents.isEmpty())

        val delivery = OfflineSyncDelivery(syncRepo, api, manager)
        val reporter = ScrobbleReporter(
            repository = syncRepo,
            scheduler = { scheduledCount++ },
            supportsScrobble = { id -> api.capabilitiesFor(id)?.supportsScrobble == true },
        ) { server ->
            delivery.sendOnlinePage(server) { true }
        }
        reporter.submit(pluginServerId, "p-song-1", 10_000L)
        assertEquals(OfflineSyncDelivery.Outcome.COMPLETE, delivery.drain(listOf(pluginServerId)))
        assertTrue(syncRepo.scrobbles.isEmpty())
        assertTrue(api.scrobbleBatches.isEmpty())
        assertEquals(0, scheduledCount)
    }

    @Test
    fun onlineDeliveryReleasesRoomWriteLockAndDoesNotWaitForOtherServers() = runTest {
        val repo = InMemorySyncMutationRepository()
        val other = ServerId.forPlugin("weilox.navidrome@other")
        val api = RecordingStarAndScrobbleApi(online = true)
        val entered = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        api.beforeScrobble = { server, _ ->
            if (server == serverId) {
                entered.complete(Unit)
                resume.await()
            }
        }
        val delivery = delivery(repo, api)
        var wakes = 0
        val reporter = ScrobbleReporter(repo, { wakes++ }) { server ->
            delivery.sendOnlinePage(server) { true }
        }
        val first = launch { reporter.submit(serverId, "slow", 42L) }
        entered.await()
        assertEquals(1, wakes)
        assertEquals("slow", repo.getPendingScrobbles(serverId).single().songId)
        reporter.submit(other, "ready", 43L)
        assertEquals(2, wakes)
        assertTrue(repo.getPendingScrobbles(other).isEmpty())
        assertEquals(listOf(listOf("ready") to listOf(43L)), api.scrobbleBatches)
        resume.complete(Unit)
        first.join()
        assertTrue(repo.scrobbles.isEmpty())
    }

    @Test
    fun diagnosticsReportBatchesAndSafeErrorCodesWithoutIdentifiersOrMessages() = runTest {
        val repo = InMemorySyncMutationRepository()
        val other = ServerId.forPlugin("weilox.navidrome@private-server")
        repeat(51) { repo.enqueueScrobble(serverId, "private-song-$it", it.toLong()) }
        repo.enqueueScrobble(other, "other-private-song", 1L)
        val api = RecordingStarAndScrobbleApi(online = true)
        api.beforeScrobble = { server, _ ->
            if (server == other) {
                throw PluginSourceException(
                    code = PluginErrorCode.AUTH_EXPIRED,
                    message = "https://secret.example?password=secret",
                    httpStatus = 401,
                )
            }
        }
        val logs = mutableListOf<String>()
        val delivery = delivery(repo, api, ScrobbleDiagnostics { logs += it })
        assertEquals(OfflineSyncDelivery.Outcome.RETRY, delivery.drain(listOf(serverId, other)))
        delivery.drain(listOf(serverId))
        assertEquals(
            listOf(
                "outbox_retained batches=1 items=1 category=source_authentication source_code=AUTH_EXPIRED http_status=401",
                "outbox_delivered batches=2 items=51",
            ),
            logs,
        )
    }

    @Test
    fun offlineTogglesSendOnlyTheFinalValuePerTarget() = runTest {
        val repo = InMemorySyncMutationRepository()
        val api = RecordingStarAndScrobbleApi(online = false)
        val library = FakeLibraryRepo()
        val persistence = FakePersistenceRepo()
        var timestamp = 100L
        val manager = StarSyncManager(persistence, repo, library, api, {}, { !api.online }) { timestamp-- }
        manager.setStarred(serverId, StarTargetType.SONG, "shared", true)
        manager.setStarred(serverId, StarTargetType.SONG, "shared", false)
        manager.setStarred(serverId, StarTargetType.ALBUM, "shared", true)
        assertEquals(false, persistence.songStarred["shared"])
        assertEquals(2, repo.starMutations.size)
        api.online = true
        assertEquals(OfflineSyncDelivery.Outcome.COMPLETE, OfflineSyncDelivery(repo, api, manager).drain(listOf(serverId)))
        assertEquals(listOf("star:album:shared", "unstar:song:shared"), api.starEvents)
        assertTrue(repo.starMutations.isEmpty())
        assertEquals(1, library.refreshStarredCount)
    }

    @Test
    fun aNewIntentCanPersistWhileItsPredecessorIsInFlightAndOnlyItIsReplayedNext() = runTest {
        val repo = InMemorySyncMutationRepository()
        val api = RecordingStarAndScrobbleApi(online = true)
        val entered = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        api.beforeStar = { label -> if (label == "star:song:track") { entered.complete(Unit); finish.await() } }
        val persistence = FakePersistenceRepo()
        val manager = StarSyncManager(persistence, repo, FakeLibraryRepo(), api, {})
        val first = launch { manager.setStarred(serverId, StarTargetType.SONG, "track", true) }
        entered.await()
        manager.setStarred(serverId, StarTargetType.SONG, "track", false)
        assertEquals(false, persistence.songStarred["track"])
        assertEquals(listOf(true, false), repo.starMutations.map { it.isStarred })
        assertTrue(api.starEvents.isEmpty())
        finish.complete(Unit)
        first.join()
        assertEquals(listOf(false), repo.starMutations.map { it.isStarred })
        assertEquals(OfflineSyncDelivery.Outcome.COMPLETE, OfflineSyncDelivery(repo, api, manager).drain(listOf(serverId)))
        assertEquals(listOf("star:song:track", "unstar:song:track"), api.starEvents)
        assertTrue(repo.starMutations.isEmpty())
    }

    @Test
    fun itemRejectionsAreQuarantinedAndHealthyRowsStillGetTheirOwnAck() = runTest {
        val repo = InMemorySyncMutationRepository()
        val api = RecordingStarAndScrobbleApi(online = true)
        listOf("missing", "good").forEachIndexed { index, id ->
            repo.enqueueStarMutation(serverId, StarTargetType.SONG, id, true, index.toLong())
            repo.enqueueScrobble(serverId, id, index.toLong())
        }
        val notFound = PluginSourceException(PluginErrorCode.UNAVAILABLE, "missing", httpStatus = 404)
        api.beforeStar = { if (it.endsWith(":missing")) throw notFound }
        val attempts = mutableListOf<List<String>>()
        api.beforeScrobble = { _, ids -> attempts.add(ids); if ("missing" in ids) throw notFound }
        val delivery = delivery(repo, api)
        assertEquals(OfflineSyncDelivery.Outcome.COMPLETE, delivery.drain(listOf(serverId)))
        assertEquals(listOf(listOf("missing", "good"), listOf("missing"), listOf("good")), attempts)
        assertEquals(listOf("star:song:good"), api.starEvents)
        assertEquals(listOf(listOf("good") to listOf(1L)), api.scrobbleBatches)
        assertEquals(listOf("missing"), repo.quarantinedStars.map { it.targetId })
        assertEquals(listOf("missing"), repo.quarantinedScrobbles.map { it.songId })
        assertTrue(repo.scrobbles.isEmpty())
        assertTrue(repo.starMutations.isEmpty())
        delivery.drain(listOf(serverId))
        assertEquals(3, attempts.size)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun accountFailuresRetainBothQueuesAcrossWakeupsThenSendAfterRepair() = runTest {
        for ((code, status) in listOf(PluginErrorCode.AUTH_EXPIRED to 401, PluginErrorCode.AUTH_REQUIRED to 403)) {
            val repo = InMemorySyncMutationRepository()
            val api = RecordingStarAndScrobbleApi(online = true)
            repo.enqueueStarMutation(serverId, StarTargetType.SONG, "starred", true, 0L)
            repo.enqueueScrobble(serverId, "played", 0L)
            var failure: Exception? = PluginSourceException(code, "account", httpStatus = status)
            api.beforeScrobble = { _, _ -> failure?.let { throw it } }
            val delivery = delivery(repo, api)
            repeat(20) { assertEquals(OfflineSyncDelivery.Outcome.RETRY, delivery.drain(listOf(serverId))) }
            assertEquals(1, api.scrobbleServers.size)
            assertTrue(api.starEvents.isEmpty())
            assertEquals(1, repo.scrobbles.size)
            assertEquals(1, repo.starMutations.size)
            assertTrue(repo.quarantinedScrobbles.isEmpty())
            assertTrue(repo.quarantinedStars.isEmpty())
            failure = null
            advanceTimeBy(60_000L)
            assertEquals(OfflineSyncDelivery.Outcome.COMPLETE, delivery.drain(listOf(serverId)))
            assertTrue(repo.scrobbles.isEmpty())
            assertTrue(repo.starMutations.isEmpty())
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun star429DefersOnlineAndWorkerSubmissionsUntilRetryAfter() = runTest {
        val repo = InMemorySyncMutationRepository()
        val api = RecordingStarAndScrobbleApi(online = true)
        var attempts = 0
        api.beforeStar = { if (attempts++ == 0) throw PluginSourceException(PluginErrorCode.RATE_LIMITED, "rate limited", httpStatus = 429, retryAfterMs = 75_000L) }
        val manager = StarSyncManager(FakePersistenceRepo(), repo, FakeLibraryRepo(), api, {}).also {
            it.deliveryBudget = SyncRequestBudget(clockMs = { testScheduler.currentTime })
        }
        val delivery = OfflineSyncDelivery(repo, api, manager)
        manager.setStarred(serverId, StarTargetType.SONG, "starred", true)
        repo.enqueueScrobble(serverId, "played", 10L)
        advanceTimeBy(74_999L)
        delivery.sendOnlinePage(serverId) { true }
        assertEquals(OfflineSyncDelivery.Outcome.RETRY, delivery.drain(listOf(serverId)))
        assertEquals(1, attempts)
        assertTrue(api.scrobbleServers.isEmpty())
        advanceTimeBy(1L)
        assertEquals(OfflineSyncDelivery.Outcome.COMPLETE, delivery.drain(listOf(serverId)))
        assertEquals(2, attempts)
        assertEquals(listOf(serverId), api.scrobbleServers)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun healthyBacklogSharesSlidingWindowAcrossWorkerAndOnlineWakeups() = runTest {
        val repo = InMemorySyncMutationRepository()
        val api = RecordingStarAndScrobbleApi(online = true)
        repeat(420) { repo.enqueueScrobble(serverId, "played-$it", it.toLong()) }
        val manager = StarSyncManager(FakePersistenceRepo(), repo, FakeLibraryRepo(), api, {}).also {
            it.deliveryBudget = SyncRequestBudget(maxRequests = 2, clockMs = { testScheduler.currentTime })
        }
        val delivery = OfflineSyncDelivery(repo, api, manager)
        delivery.sendOnlinePage(serverId) { true }
        repeat(5) { assertEquals(OfflineSyncDelivery.Outcome.RETRY, delivery.drain(listOf(serverId))) }
        assertEquals(2, api.scrobbleBatches.size)
        assertEquals(320, repo.scrobbles.size)
        advanceTimeBy(30_000L)
        assertEquals(OfflineSyncDelivery.Outcome.RETRY, delivery.drain(listOf(serverId)))
        assertEquals(4, api.scrobbleBatches.size)
        advanceTimeBy(30_000L)
        assertEquals(OfflineSyncDelivery.Outcome.RETRY, delivery.drain(listOf(serverId)))
        advanceTimeBy(30_000L)
        assertEquals(OfflineSyncDelivery.Outcome.RETRY, delivery.drain(listOf(serverId)))
        advanceTimeBy(30_000L)
        assertEquals(OfflineSyncDelivery.Outcome.COMPLETE, delivery.drain(listOf(serverId)))
        assertEquals((0..419).map { "played-$it" }, api.scrobbleBatches.flatMap { it.first })
        assertTrue(repo.scrobbles.isEmpty())
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun TestScope.delivery(
        repo: InMemorySyncMutationRepository,
        api: RecordingStarAndScrobbleApi,
        diagnostics: ScrobbleDiagnostics = ScrobbleDiagnostics(),
    ): OfflineSyncDelivery {
        val manager = StarSyncManager(FakePersistenceRepo(), repo, FakeLibraryRepo(), api, {}).also {
            it.deliveryBudget = SyncRequestBudget(clockMs = { testScheduler.currentTime })
        }
        return OfflineSyncDelivery(repo, api, manager, diagnostics)
    }

    private class RecordingStarAndScrobbleApi(
        var online: Boolean,
        var failRemote: Boolean = false,
        private val capabilitiesOverride: Map<ServerId, SourceCapabilities> = emptyMap(),
    ) : SourceRegistry {
        val starEvents = mutableListOf<String>()
        val scrobbleBatches = mutableListOf<Pair<List<String>, List<Long>>>()
        val scrobbleServers = mutableListOf<ServerId>()
        var beforeScrobble: suspend (ServerId, List<String>) -> Unit = { _, _ -> }
        var beforeStar: suspend (String) -> Unit = {}

        private val delegate = MapSourceRegistry(
            dynamicFactory = { sid ->
                if (sid.isLocalFolderId) null else object : StubMusicSource(
                    serverId = sid,
                    capabilities = capabilitiesOverride[sid] ?: StubMusicSource.NAVIDROME_LIKE_CAPABILITIES,
                ) {
                    override suspend fun setSongLiked(song: Song, liked: Boolean): Result<Boolean> =
                        recordStar(if (liked) "star:song:${song.id}" else "unstar:song:${song.id}")

                    override suspend fun setCollectionSaved(
                        type: PluginCollectionType,
                        targetId: String,
                        saved: Boolean,
                    ): Result<Boolean> {
                        val kind = if (type == PluginCollectionType.ALBUM) "album" else "artist"
                        return recordStar(if (saved) "star:$kind:$targetId" else "unstar:$kind:$targetId")
                    }

                    override suspend fun scrobble(request: PluginScrobbleRequest): Result<Boolean> {
                        assertTrue(request.submission)
                        val songIds = request.items.map { it.song.id }
                        val times = request.items.map { it.playedAtEpochMs ?: 0L }
                        scrobbleServers.add(sid)
                        return try {
                            beforeScrobble(sid, songIds)
                            if (!online || failRemote) throw IOException("offline")
                            scrobbleBatches.add(songIds to times)
                            Result.success(true)
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Result.failure(e)
                        }
                    }

                    private suspend fun recordStar(label: String): Result<Boolean> = try {
                        if (!online || failRemote) throw IOException("offline")
                        beforeStar(label)
                        starEvents.add(label)
                        Result.success(true)
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Result.failure(e)
                    }
                }
            },
        )

        override val sources = delegate.sources
        override fun getSource(serverId: ServerId) = delegate.getSource(serverId)
        override fun capabilitiesFor(serverId: ServerId) = delegate.capabilitiesFor(serverId)
        override fun onActiveSourceSwitched(nextServerId: ServerId?) = Unit
    }

    private class FakePersistenceRepo : PlaybackPersistenceRepository {
        val songStarred = mutableMapOf<String, Boolean>()
        override suspend fun saveQueueSnapshot(serverId: ServerId, snapshot: PlaybackQueueSnapshot) = Unit
        override suspend fun updatePlaybackPosition(serverId: ServerId, currentIndex: Int, positionMs: Long) = Unit
        override suspend fun loadQueueSnapshot(serverId: ServerId): PlaybackQueueSnapshot? = null
        override suspend fun recordPlayHistory(song: Song, playedAtEpochMs: Long, durationPlayedMs: Long) = Unit
        override fun observeRecentHistory(serverId: ServerId, limit: Int): Flow<ImmutableList<Song>> =
            flowOf(persistentListOf())

        override suspend fun setSongStarredLocal(
            serverId: ServerId,
            songId: String,
            isStarred: Boolean,
            starredAtEpochMs: Long?,
        ) {
            songStarred[songId] = isStarred
        }
    }

    private class FakeLibraryRepo : LibraryRepository {
        var refreshStarredCount = 0
        override fun pagedAlbums(
            serverId: ServerId,
            type: AlbumListType,
            genre: String?,
            musicFolderId: String?,
        ): Flow<PagingData<Album>> = emptyFlow()

        override fun pagedAlbumsByReleaseYear(
            serverId: ServerId,
            descending: Boolean,
            musicFolderId: String?,
        ): Flow<PagingData<Album>> = emptyFlow()

        override fun observeAlbumDetail(serverId: ServerId, albumId: String): Flow<AlbumWithSongs?> = flowOf(null)
        override suspend fun refreshAlbumDetail(serverId: ServerId, albumId: String): Result<AlbumWithSongs> =
            Result.failure(UnsupportedOperationException())

        override fun observeArtists(serverId: ServerId): Flow<ImmutableList<Artist>> = flowOf(persistentListOf())
        override suspend fun refreshArtists(serverId: ServerId, musicFolderId: String?): Result<Unit> =
            Result.success(Unit)

        override fun observeArtistDetail(serverId: ServerId, artistId: String): Flow<ArtistWithAlbums?> = flowOf(null)
        override suspend fun refreshArtistDetail(serverId: ServerId, artistId: String): Result<ArtistWithAlbums> =
            Result.failure(UnsupportedOperationException())

        override fun observePlaylists(serverId: ServerId): Flow<ImmutableList<Playlist>> = flowOf(persistentListOf())
        override suspend fun refreshPlaylists(serverId: ServerId): Result<Unit> = Result.success(Unit)
        override fun observePlaylistDetail(serverId: ServerId, playlistId: String): Flow<PlaylistWithSongs?> =
            flowOf(null)

        override suspend fun refreshPlaylistDetail(serverId: ServerId, playlistId: String): Result<PlaylistWithSongs> =
            Result.failure(UnsupportedOperationException())

        override fun observeGenres(serverId: ServerId): Flow<ImmutableList<Genre>> = flowOf(persistentListOf())
        override suspend fun refreshGenres(serverId: ServerId): Result<Unit> = Result.success(Unit)
        override fun observeStarred(serverId: ServerId): Flow<StarredItems> = flowOf(StarredItems())
        override suspend fun reconcileStarred(serverId: ServerId, musicFolderId: String?, afterQueueDrain: Boolean): Result<Unit> {
            assertTrue(afterQueueDrain)
            return refreshStarred(serverId, musicFolderId)
        }

        override suspend fun refreshStarred(serverId: ServerId, musicFolderId: String?): Result<Unit> {
            refreshStarredCount++
            return Result.success(Unit)
        }

        override fun observeMusicFolders(serverId: ServerId): Flow<ImmutableList<MusicFolder>> =
            flowOf(persistentListOf())

        override suspend fun refreshMusicFolders(serverId: ServerId): Result<Unit> = Result.success(Unit)
        override fun search(
            serverId: ServerId,
            queryFlow: Flow<String>,
            offlineOnly: Boolean,
            musicFolderId: String?,
        ): Flow<SearchUiResult> = emptyFlow()

        override suspend fun clearServerData(serverId: ServerId) = Unit

        override suspend fun replaceLocalFolderLibrary(
            serverId: ServerId,
            songs: List<Song>,
            albums: List<Album>,
            artists: List<Artist>,
            genres: List<Genre>,
            playlists: List<PlaylistWithSongs>,
        ) = Unit

        override suspend fun loadLocalAlbums(
            serverId: ServerId,
            listType: AlbumListType,
            limit: Int,
        ): ImmutableList<Album> = persistentListOf()
    }
}
