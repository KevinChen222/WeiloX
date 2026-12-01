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
import com.amplayer.navidrome.core.subsonic.SubsonicApiException
import com.amplayer.navidrome.core.subsonic.model.AlbumListType
import com.amplayer.navidrome.core.subsonic.model.AlbumWithSongs
import com.amplayer.navidrome.core.subsonic.model.ArtistWithAlbums
import com.amplayer.navidrome.core.subsonic.model.PlaylistWithSongs
import com.amplayer.navidrome.core.subsonic.model.StarredItems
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
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class StarSyncManagerTest {

    private val serverId = ServerId("srv-1")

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
            subsonicApiClient = api,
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

        // Scrobbles replayed in chronological order in one batch
        assertEquals(1, api.scrobbleBatches.size)
        assertEquals(listOf("song-a", "song-b"), api.scrobbleBatches[0].first)
        assertEquals(listOf(10_000L, 20_000L), api.scrobbleBatches[0].second)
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
            subsonicApiClient = api,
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
            subsonicApiClient = api,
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

    @Test
    fun replayFairlyDrainsMultiplePagesAndKeepsFailedServerRows() = runTest {
        val repo = InMemorySyncMutationRepository()
        val unavailable = ServerId("unavailable")
        val otherServer = ServerId("other")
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

        assertEquals(OfflineSyncDelivery.Outcome.MORE, delivery.drain(servers))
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
        assertEquals(1, repo.getPendingScrobbles(serverId).size)

        assertEquals(OfflineSyncDelivery.Outcome.COMPLETE, delivery(repo, api).drain(listOf(serverId)))
        assertEquals(listOf(serverId), api.scrobbleServers)
        assertTrue(repo.getPendingScrobbles(serverId).isEmpty())
    }

    @Test
    fun onlineDeliveryReleasesRoomWriteLockAndDoesNotWaitForOtherServers() = runTest {
        val repo = InMemorySyncMutationRepository()
        val other = ServerId("other")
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
        val other = ServerId("private-server")
        repeat(51) { repo.enqueueScrobble(serverId, "private-song-$it", it.toLong()) }
        repo.enqueueScrobble(other, "other-private-song", 1L)
        val api = RecordingStarAndScrobbleApi(online = true)
        api.beforeScrobble = { server, _ ->
            if (server == other) throw SubsonicApiException(40, "https://secret.example?password=secret", 401)
        }
        val logs = mutableListOf<String>()
        val delivery = delivery(repo, api, ScrobbleDiagnostics { logs += it })
        assertEquals(OfflineSyncDelivery.Outcome.RETRY, delivery.drain(listOf(serverId, other)))
        delivery.drain(listOf(serverId))
        assertEquals(
            listOf(
                "outbox_retained batches=1 items=1 category=subsonic_authentication subsonic_code=40 http_status=401",
                "outbox_delivered batches=2 items=51",
            ),
            logs,
        )
    }

    private fun delivery(
        repo: InMemorySyncMutationRepository,
        api: RecordingStarAndScrobbleApi,
        diagnostics: ScrobbleDiagnostics = ScrobbleDiagnostics(),
    ) = OfflineSyncDelivery(repo, api, StarSyncManager(FakePersistenceRepo(), repo, FakeLibraryRepo(), api, {}), diagnostics)

    private class RecordingStarAndScrobbleApi(
        var online: Boolean,
        var failRemote: Boolean = false,
    ) : BaseStubSubsonicApiClient() {
        val starEvents = mutableListOf<String>()
        val scrobbleBatches = mutableListOf<Pair<List<String>, List<Long>>>()
        val scrobbleServers = mutableListOf<ServerId>()
        var beforeScrobble: suspend (ServerId, List<String>) -> Unit = { _, _ -> }

        override suspend fun star(serverId: ServerId, songId: String?, albumId: String?, artistId: String?) {
            if (!online || failRemote) throw IOException("offline")
            val label = when {
                songId != null -> "star:song:$songId"
                albumId != null -> "star:album:$albumId"
                else -> "star:artist:$artistId"
            }
            starEvents.add(label)
        }

        override suspend fun unstar(serverId: ServerId, songId: String?, albumId: String?, artistId: String?) {
            if (!online || failRemote) throw IOException("offline")
            val label = when {
                songId != null -> "unstar:song:$songId"
                albumId != null -> "unstar:album:$albumId"
                else -> "unstar:artist:$artistId"
            }
            starEvents.add(label)
        }

        override suspend fun scrobble(
            serverId: ServerId,
            songIds: List<String>,
            timesEpochMs: List<Long>,
            submission: Boolean,
        ) {
            assertTrue(submission)
            scrobbleServers.add(serverId)
            beforeScrobble(serverId, songIds)
            if (!online || failRemote) throw IOException("offline")
            scrobbleBatches.add(songIds to timesEpochMs)
        }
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
