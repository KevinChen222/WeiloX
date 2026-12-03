package com.amplayer.navidrome.core.playback

import androidx.paging.PagingData
import com.amplayer.navidrome.core.database.LibraryRepository
import com.amplayer.navidrome.core.database.PlaybackPersistenceRepository
import com.amplayer.navidrome.core.database.SearchUiResult
import com.amplayer.navidrome.core.database.StarTargetType
import com.amplayer.navidrome.core.database.SyncMutationRepository
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.Genre
import com.amplayer.navidrome.core.model.MusicFolder
import com.amplayer.navidrome.core.model.PlaybackQueueSnapshot
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.ReplayGainMode
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.TranscodeProfile
import com.amplayer.navidrome.core.playback.sync.BaseStubSubsonicApiClient
import com.amplayer.navidrome.core.playback.sync.InMemorySyncMutationRepository
import com.amplayer.navidrome.core.playback.sync.StarSyncManager
import com.amplayer.navidrome.core.subsonic.model.AlbumListType
import com.amplayer.navidrome.core.subsonic.model.AlbumWithSongs
import com.amplayer.navidrome.core.subsonic.model.ArtistWithAlbums
import com.amplayer.navidrome.core.subsonic.model.PlaylistWithSongs
import com.amplayer.navidrome.core.subsonic.model.StarredItems
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class PlaybackSecondaryConcurrencyTest {

    private val remoteServer = ServerId("srv-1")
    private val localServer = ServerId("${ServerId.LOCAL_PREFIX}folder-1")

    @Test
    fun rapidStarThenUnstar_withFirstCallSuspended_executesStrictlyInFifoOrder() = runTest {
        val firstGate = CompletableDeferred<Unit>()
        val firstEntered = CompletableDeferred<Unit>()
        val starEvents = mutableListOf<String>()
        val finalState = mutableMapOf<String, Boolean>()
        var inFlight = 0
        var maxInFlight = 0

        val coordinator = PlaybackIoCoordinator(
            scope = backgroundScope,
            setStarred = { _, targetType, targetId, isStarred ->
                inFlight++
                maxInFlight = maxOf(maxInFlight, inFlight)
                try {
                    val label = "${targetType.name}:$targetId=$isStarred"
                    starEvents += label
                    if (starEvents.size == 1) {
                        firstEntered.complete(Unit)
                        firstGate.await()
                    }
                    finalState["${targetType.name}:$targetId"] = isStarred
                } finally {
                    inFlight--
                }
            },
            settingsRepository = FakePlaybackSettingsRepository(),
            updateStreamCacheQuota = {},
            clearStreamCacheAction = {},
            recordPlayHistoryAction = { _, _, _ -> },
            onError = { op, err -> throw AssertionError("Unexpected error in $op", err) },
        )

        coordinator.enqueueStarMutation(remoteServer, StarTargetType.SONG, "s1", isStarred = true)
        runCurrent()
        assertTrue(firstEntered.isCompleted)
        assertEquals(listOf("SONG:s1=true"), starEvents)

        coordinator.enqueueStarMutation(remoteServer, StarTargetType.SONG, "s1", isStarred = false)
        coordinator.enqueueStarMutation(remoteServer, StarTargetType.ALBUM, "a1", isStarred = true)
        coordinator.enqueueStarMutation(remoteServer, StarTargetType.ARTIST, "ar1", isStarred = false)
        runCurrent()
        assertEquals(listOf("SONG:s1=true"), starEvents)

        firstGate.complete(Unit)
        coordinator.awaitIdle()

        assertEquals(1, maxInFlight)
        assertEquals(
            listOf("SONG:s1=true", "SONG:s1=false", "ALBUM:a1=true", "ARTIST:ar1=false"),
            starEvents,
        )
        assertEquals(false, finalState["SONG:s1"])
        assertEquals(true, finalState["ALBUM:a1"])
        assertEquals(false, finalState["ARTIST:ar1"])
    }

    @Test
    fun starSyncManager_localFolderConcurrentMutations_serializeUnderServerMutex() = runTest {
        val firstGate = CompletableDeferred<Unit>()
        val firstEntered = CompletableDeferred<Unit>()
        val started = mutableListOf<String>()
        val completed = mutableListOf<String>()
        var inFlight = 0
        var maxInFlight = 0

        val persistence = FakePersistenceRepository(
            onSetSongStarred = { songId, isStarred ->
                inFlight++
                maxInFlight = maxOf(maxInFlight, inFlight)
                try {
                    started += "SONG:$songId=$isStarred"
                    if (started.size == 1) {
                        firstEntered.complete(Unit)
                        firstGate.await()
                    }
                    completed += "SONG:$songId=$isStarred"
                } finally {
                    inFlight--
                }
            },
        )
        val syncRepoDelegate = InMemorySyncMutationRepository()
        val syncRepo = object : SyncMutationRepository by syncRepoDelegate {
            override suspend fun setAlbumStarredLocal(
                serverId: ServerId,
                albumId: String,
                isStarred: Boolean,
                starredAtEpochMs: Long?,
            ) {
                inFlight++
                maxInFlight = maxOf(maxInFlight, inFlight)
                try {
                    started += "ALBUM:$albumId=$isStarred"
                    syncRepoDelegate.setAlbumStarredLocal(serverId, albumId, isStarred, starredAtEpochMs)
                    completed += "ALBUM:$albumId=$isStarred"
                } finally {
                    inFlight--
                }
            }

            override suspend fun setArtistStarredLocal(
                serverId: ServerId,
                artistId: String,
                isStarred: Boolean,
                starredAtEpochMs: Long?,
            ) {
                inFlight++
                maxInFlight = maxOf(maxInFlight, inFlight)
                try {
                    started += "ARTIST:$artistId=$isStarred"
                    syncRepoDelegate.setArtistStarredLocal(serverId, artistId, isStarred, starredAtEpochMs)
                    completed += "ARTIST:$artistId=$isStarred"
                } finally {
                    inFlight--
                }
            }
        }
        val manager = StarSyncManager(
            persistenceRepository = persistence,
            syncMutationRepository = syncRepo,
            libraryRepository = NoOpLibraryRepository(),
            subsonicApiClient = object : BaseStubSubsonicApiClient() {},
            syncScheduler = { throw AssertionError("Local folder star must not schedule remote sync") },
        )

        val job1 = launch { manager.setStarred(localServer, StarTargetType.SONG, "local-1", isStarred = true) }
        runCurrent()
        assertTrue(firstEntered.isCompleted)

        val job2 = launch { manager.setStarred(localServer, StarTargetType.SONG, "local-1", isStarred = false) }
        val job3 = launch { manager.setStarred(localServer, StarTargetType.ALBUM, "alb-1", isStarred = true) }
        val job4 = launch { manager.setStarred(localServer, StarTargetType.ARTIST, "art-1", isStarred = true) }
        runCurrent()

        assertEquals(listOf("SONG:local-1=true"), started)
        assertEquals(1, maxInFlight)

        firstGate.complete(Unit)
        job1.join()
        job2.join()
        job3.join()
        job4.join()

        assertEquals(1, maxInFlight)
        assertEquals(
            listOf(
                "SONG:local-1=true",
                "SONG:local-1=false",
                "ALBUM:alb-1=true",
                "ARTIST:art-1=true",
            ),
            completed,
        )
        assertEquals(false, persistence.songStarred["local-1"])
        assertEquals(true, syncRepoDelegate.albumStarredLocal["alb-1"])
        assertEquals(true, syncRepoDelegate.artistStarredLocal["art-1"])
        assertTrue(syncRepoDelegate.starMutations.isEmpty())
    }

    @Test
    fun rapidPlaybackSpeedWrites_withFirstWriteSuspended_persistsFinalSpeedInFifoOrder() = runTest {
        val firstSpeedGate = CompletableDeferred<Unit>()
        val firstSpeedEntered = CompletableDeferred<Unit>()
        val settingsRepo = FakePlaybackSettingsRepository(
            onUpdatePlaybackSpeed = { callIndex, _ ->
                if (callIndex == 1) {
                    firstSpeedEntered.complete(Unit)
                    firstSpeedGate.await()
                }
            },
        )
        val coordinator = PlaybackIoCoordinator(
            scope = backgroundScope,
            setStarred = { _, _, _, _ -> },
            settingsRepository = settingsRepo,
            updateStreamCacheQuota = {},
            clearStreamCacheAction = {},
            recordPlayHistoryAction = { _, _, _ -> },
            onError = { op, err -> throw AssertionError("Unexpected error in $op", err) },
        )

        coordinator.setPlaybackSpeed(1.0f)
        runCurrent()
        assertTrue(firstSpeedEntered.isCompleted)
        assertEquals(1, settingsRepo.speedUpdateCalls)

        coordinator.setPlaybackSpeed(1.25f)
        coordinator.setPlaybackSpeed(1.5f)
        coordinator.setLockPitch(false)
        coordinator.setOfflineMode(true)
        coordinator.setStatusBarLyricsEnabled(true)
        runCurrent()
        assertEquals(1, settingsRepo.speedUpdateCalls)

        firstSpeedGate.complete(Unit)
        coordinator.awaitIdle()

        assertEquals(
            listOf(
                "speed:1.0",
                "speed:1.25",
                "speed:1.5",
                "lockPitch:false",
                "offlineMode:true",
                "statusBarLyrics:true",
            ),
            settingsRepo.events,
        )
        assertEquals(1.5f, settingsRepo.current.playbackSpeed, 1e-4f)
        assertEquals(false, settingsRepo.current.lockPitch)
        assertEquals(true, settingsRepo.current.offlineMode)
        assertEquals(true, settingsRepo.current.statusBarLyricsEnabled)
    }

    @Test
    fun updateStreamCacheQuotaAndClearCache_serializeFifoWithoutDuplicateObserverQuotaUpdate() = runTest {
        val firstQuotaGate = CompletableDeferred<Unit>()
        val firstQuotaEntered = CompletableDeferred<Unit>()
        val cacheEvents = mutableListOf<String>()
        var inFlight = 0
        var maxInFlight = 0

        val settingsRepo = FakePlaybackSettingsRepository()
        val coordinator = PlaybackIoCoordinator(
            scope = backgroundScope,
            setStarred = { _, _, _, _ -> },
            settingsRepository = settingsRepo,
            updateStreamCacheQuota = { limitMb ->
                inFlight++
                maxInFlight = maxOf(maxInFlight, inFlight)
                try {
                    cacheEvents += "quota:$limitMb"
                    if (cacheEvents.size == 1) {
                        firstQuotaEntered.complete(Unit)
                        firstQuotaGate.await()
                    }
                } finally {
                    inFlight--
                }
            },
            clearStreamCacheAction = {
                inFlight++
                maxInFlight = maxOf(maxInFlight, inFlight)
                try {
                    cacheEvents += "clear"
                } finally {
                    inFlight--
                }
            },
            recordPlayHistoryAction = { _, _, _ -> },
            onError = { op, err -> throw AssertionError("Unexpected error in $op", err) },
        )

        // Mirror PlaybackEngine's settings observer pushing cache quota updates back into the coordinator.
        backgroundScope.launch {
            settingsRepo.settings.collectLatest { updated ->
                coordinator.syncStreamCacheQuotaFromSettings(updated.cacheSizeLimitMb)
            }
        }
        runCurrent()
        assertTrue("Initial default quota should not invoke redundant updateQuotaMb", cacheEvents.isEmpty())

        coordinator.updateStreamCacheQuotaMb(2048)
        runCurrent()
        assertTrue(firstQuotaEntered.isCompleted)
        assertEquals(2048, settingsRepo.current.cacheSizeLimitMb)
        assertEquals(listOf("quota:2048"), cacheEvents)

        coordinator.clearStreamCache()
        // Simulate a late observer echo for the same quota arriving after clearStreamCache().
        coordinator.syncStreamCacheQuotaFromSettings(2048)
        runCurrent()
        assertEquals(listOf("quota:2048"), cacheEvents)

        firstQuotaGate.complete(Unit)
        coordinator.awaitIdle()

        assertEquals(1, maxInFlight)
        assertEquals(listOf("quota:2048", "clear"), cacheEvents)

        // External settings change to a new quota must still apply.
        settingsRepo.updateCacheSizeLimitMb(5120)
        runCurrent()
        coordinator.awaitIdle()
        assertEquals(listOf("quota:2048", "clear", "quota:5120"), cacheEvents)
    }

    @Test
    fun recordPlayHistory_freezesTimestampSynchronouslyAtCallTimeAndPreservesOrder() = runTest {
        var virtualClockMs = 1_000L
        val firstHistoryGate = CompletableDeferred<Unit>()
        val firstHistoryEntered = CompletableDeferred<Unit>()
        val recorded = mutableListOf<Pair<String, Long>>()

        val coordinator = PlaybackIoCoordinator(
            scope = backgroundScope,
            setStarred = { _, _, _, _ -> },
            settingsRepository = FakePlaybackSettingsRepository(),
            updateStreamCacheQuota = {},
            clearStreamCacheAction = {},
            recordPlayHistoryAction = { song, playedAtEpochMs, _ ->
                if (recorded.isEmpty()) {
                    firstHistoryEntered.complete(Unit)
                    firstHistoryGate.await()
                }
                recorded += song.id to playedAtEpochMs
            },
            clockMs = { virtualClockMs },
            onError = { op, err -> throw AssertionError("Unexpected error in $op", err) },
        )

        coordinator.recordPlayHistory(song("song-a"))
        runCurrent()
        assertTrue(firstHistoryEntered.isCompleted)

        virtualClockMs = 2_500L
        coordinator.recordPlayHistory(song("song-b"))

        // Advance clock dramatically before IO executes; frozen call-time timestamps must win.
        virtualClockMs = 9_999L
        firstHistoryGate.complete(Unit)
        coordinator.awaitIdle()

        assertEquals(
            listOf(
                "song-a" to 1_000L,
                "song-b" to 2_500L,
            ),
            recorded,
        )
    }

    @Test
    fun singleOperationIoException_reportsErrorAndContinuesSubsequentCommands() = runTest {
        val errors = mutableListOf<Pair<String, Throwable>>()
        val starCompleted = mutableListOf<String>()
        val cacheCompleted = mutableListOf<String>()
        val historyCompleted = mutableListOf<String>()
        var failStarOnce = true
        var failCacheOnce = true
        var failHistoryOnce = true

        val settingsRepo = FakePlaybackSettingsRepository(
            onUpdatePlaybackSpeed = { callIndex, _ ->
                if (callIndex == 1) throw IOException("DataStore write failed")
            },
        )

        val coordinator = PlaybackIoCoordinator(
            scope = backgroundScope,
            setStarred = { _, _, targetId, isStarred ->
                if (failStarOnce) {
                    failStarOnce = false
                    throw IOException("Star DB error")
                }
                starCompleted += "$targetId=$isStarred"
            },
            settingsRepository = settingsRepo,
            updateStreamCacheQuota = { limitMb ->
                if (failCacheOnce) {
                    failCacheOnce = false
                    throw IOException("Cache quota I/O error")
                }
                cacheCompleted += "quota:$limitMb"
            },
            clearStreamCacheAction = {
                cacheCompleted += "clear"
            },
            recordPlayHistoryAction = { song, playedAtEpochMs, _ ->
                if (failHistoryOnce) {
                    failHistoryOnce = false
                    throw IOException("History DB error")
                }
                historyCompleted += "${song.id}@$playedAtEpochMs"
            },
            clockMs = { 5_000L },
            onError = { op, error -> errors += op to error },
        )

        coordinator.enqueueStarMutation(remoteServer, StarTargetType.SONG, "bad-star", isStarred = true)
        coordinator.enqueueStarMutation(remoteServer, StarTargetType.SONG, "ok-star", isStarred = false)

        coordinator.setPlaybackSpeed(1.25f)
        coordinator.setPlaybackSpeed(1.75f)

        coordinator.updateStreamCacheQuotaMb(2048)
        coordinator.clearStreamCache()
        // Because the first quota update failed, retrying 2048 must NOT be skipped.
        coordinator.updateStreamCacheQuotaMb(2048)

        coordinator.recordPlayHistory(song("bad-history"))
        coordinator.recordPlayHistory(song("ok-history"))

        coordinator.awaitIdle()

        assertEquals(4, errors.size)
        assertTrue(errors.all { it.second is IOException })
        assertTrue(errors.any { it.first == "setStarred(srv-1/SONG:bad-star=true)" })
        assertTrue(errors.any { it.first == "updatePlaybackSpeed(1.25)" })
        assertTrue(errors.any { it.first == "updateStreamCacheQuotaMb(2048)" })
        assertTrue(errors.any { it.first == "recordPlayHistory(srv-1:bad-history)" })

        assertEquals(listOf("ok-star=false"), starCompleted)
        assertEquals(1.75f, settingsRepo.current.playbackSpeed, 1e-4f)
        assertEquals(listOf("clear", "quota:2048"), cacheCompleted)
        assertEquals(listOf("ok-history@5000"), historyCompleted)
    }

    @Test
    fun cancellingCoordinatorScope_terminatesConsumersCleanlyWithoutSwallowingCancellation() = runTest {
        val gate = CompletableDeferred<Unit>()
        val entered = CompletableDeferred<Unit>()
        val coordinatorScope = CoroutineScope(coroutineContext + SupervisorJob())
        val coordinator = PlaybackIoCoordinator(
            scope = coordinatorScope,
            setStarred = { _, _, _, _ ->
                entered.complete(Unit)
                gate.await()
            },
            settingsRepository = FakePlaybackSettingsRepository(),
            updateStreamCacheQuota = {},
            clearStreamCacheAction = {},
            recordPlayHistoryAction = { _, _, _ -> },
            onError = { op, err ->
                throw AssertionError("Cancellation must not be reported as error for $op", err)
            },
        )

        coordinator.enqueueStarMutation(remoteServer, StarTargetType.SONG, "s1", isStarred = true)
        runCurrent()
        assertTrue(entered.isCompleted)

        val pendingIdle = async { runCatching { coordinator.awaitIdle() } }
        runCurrent()
        assertFalse(pendingIdle.isCompleted)

        coordinatorScope.cancel()
        runCurrent()

        assertTrue(pendingIdle.await().exceptionOrNull() is CancellationException)
        assertTrue(runCatching { coordinator.awaitIdle() }.exceptionOrNull() is CancellationException)
    }

    private fun song(id: String): Song = Song(
        id = id,
        serverId = remoteServer,
        title = "Song $id",
        albumId = "alb-$id",
        albumTitle = "Album",
        displayArtist = "Artist",
        durationMs = 180_000L,
    )

    private class FakePlaybackSettingsRepository(
        private val onUpdatePlaybackSpeed: suspend (callIndex: Int, speed: Float) -> Unit = { _, _ -> },
    ) : PlaybackSettingsRepository {
        private val _settings = MutableStateFlow(PlaybackSettings())
        override val settings: Flow<PlaybackSettings> = _settings.asStateFlow()
        val current: PlaybackSettings get() = _settings.value
        val events = mutableListOf<String>()
        var speedUpdateCalls: Int = 0
            private set

        override suspend fun updateWifiProfile(profile: TranscodeProfile) {
            _settings.update { it.copy(wifiProfile = profile) }
        }

        override suspend fun updateCellularProfile(profile: TranscodeProfile) {
            _settings.update { it.copy(cellularProfile = profile) }
        }

        override suspend fun updateReplayGainMode(mode: ReplayGainMode) {
            _settings.update { it.copy(replayGainMode = mode) }
        }

        override suspend fun updateReplayGainPreAmpDb(preAmpDb: Double) {
            _settings.update { it.copy(replayGainPreAmpDb = preAmpDb) }
        }

        override suspend fun updateCrossfadeDurationSec(seconds: Int) {
            _settings.update { it.copy(crossfadeDurationSec = seconds) }
        }

        override suspend fun updateCacheSizeLimitMb(limitMb: Int) {
            events += "cacheLimitMb:$limitMb"
            _settings.update { it.copy(cacheSizeLimitMb = limitMb) }
        }

        override suspend fun updateOfflineMode(enabled: Boolean) {
            events += "offlineMode:$enabled"
            _settings.update { it.copy(offlineMode = enabled) }
        }

        override suspend fun updateWifiOnlyDownloads(wifiOnly: Boolean) {
            _settings.update { it.copy(wifiOnlyDownloads = wifiOnly) }
        }

        override suspend fun updateOfflineDownloadQuality(quality: OfflineDownloadQuality) {
            _settings.update { it.copy(offlineDownloadQuality = quality) }
        }

        override suspend fun updatePlaybackSpeed(speed: Float) {
            val callIndex = ++speedUpdateCalls
            events += "speed:$speed"
            onUpdatePlaybackSpeed(callIndex, speed)
            _settings.update { it.copy(playbackSpeed = speed) }
        }

        override suspend fun updateLockPitch(lockPitch: Boolean) {
            events += "lockPitch:$lockPitch"
            _settings.update { it.copy(lockPitch = lockPitch) }
        }

        override suspend fun updateStatusBarLyricsEnabled(enabled: Boolean) {
            events += "statusBarLyrics:$enabled"
            _settings.update { it.copy(statusBarLyricsEnabled = enabled) }
        }

        override suspend fun updateSettings(transform: (PlaybackSettings) -> PlaybackSettings) {
            _settings.update(transform)
        }
    }

    private class FakePersistenceRepository(
        private val onSetSongStarred: suspend (songId: String, isStarred: Boolean) -> Unit = { _, _ -> },
    ) : PlaybackPersistenceRepository {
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
            onSetSongStarred(songId, isStarred)
            songStarred[songId] = isStarred
        }
    }

    private class NoOpLibraryRepository : LibraryRepository {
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
        override suspend fun refreshStarred(serverId: ServerId, musicFolderId: String?): Result<Unit> =
            Result.success(Unit)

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
