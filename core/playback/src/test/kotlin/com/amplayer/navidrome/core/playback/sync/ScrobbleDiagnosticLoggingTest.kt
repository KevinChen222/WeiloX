package com.amplayer.navidrome.core.playback.sync

import androidx.paging.PagingData
import com.amplayer.navidrome.core.database.LibraryRepository
import com.amplayer.navidrome.core.database.PendingScrobbleRecord
import com.amplayer.navidrome.core.database.PendingStarMutation
import com.amplayer.navidrome.core.database.PlaybackPersistenceRepository
import com.amplayer.navidrome.core.database.SearchUiResult
import com.amplayer.navidrome.core.database.StarTargetType
import com.amplayer.navidrome.core.database.SyncMutationRepository
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.AlbumListType
import com.amplayer.navidrome.core.model.AlbumWithSongs
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.ArtistWithAlbums
import com.amplayer.navidrome.core.model.Genre
import com.amplayer.navidrome.core.model.MusicFolder
import com.amplayer.navidrome.core.model.PlaybackQueueSnapshot
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.PlaylistWithSongs
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.StarredItems
import com.amplayer.navidrome.core.source.MusicSource
import com.amplayer.navidrome.core.source.PluginDiagnosticLogEntry
import com.amplayer.navidrome.core.source.PluginDiagnosticLogger
import com.amplayer.navidrome.core.source.PluginErrorCode
import com.amplayer.navidrome.core.source.PluginLogCategory
import com.amplayer.navidrome.core.source.PluginLogLevel
import com.amplayer.navidrome.core.source.PluginScrobblePolicy
import com.amplayer.navidrome.core.source.PluginScrobbleRequest
import com.amplayer.navidrome.core.source.PluginSourceException
import com.amplayer.navidrome.core.source.ScrobbleEndReason
import com.amplayer.navidrome.core.source.ScrobbleSubmissionTiming
import com.amplayer.navidrome.core.source.SourceCapabilities
import com.amplayer.navidrome.core.source.SourceRegistry
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ScrobbleDiagnosticLoggingTest {

    private val serverId = ServerId.forPlugin("demo.scrobble@acct1")
    private val secretTitle = "TopSecretTrackTitle_XYZ"
    private val secretArtist = "SecretArtist_ABC"
    private val secretSongId = "song_secret_id_999"
    private val secretUrl = "https://private.example.com/scrobble?token=secret_query_tok"
    private val secretCookie = "Cookie: sid=super_secret_cookie_val"

    private class RecordingDiagnosticLogger : PluginDiagnosticLogger {
        val entries = CopyOnWriteArrayList<PluginDiagnosticLogEntry>()

        override fun log(
            level: PluginLogLevel,
            category: PluginLogCategory,
            pluginId: String?,
            event: String,
            message: String,
            detail: String?,
        ) {
            entries += PluginDiagnosticLogEntry(
                timestampEpochMs = 1_700_000_000_000L + entries.size,
                level = level,
                category = category,
                pluginId = pluginId,
                event = event,
                message = message,
                detail = detail,
                seq = (entries.size + 1).toLong(),
            )
        }

        override fun snapshot(pluginId: String?, limit: Int): List<PluginDiagnosticLogEntry> =
            entries.filter { pluginId == null || it.pluginId == pluginId }.takeLast(limit)

        override fun entryCount(pluginId: String?): Int = entries.size

        override fun clear(pluginId: String?) {
            entries.clear()
        }
    }

    private class InMemoryScrobbleRepo : SyncMutationRepository {
        private var nextId = 1L
        val rows = mutableListOf<PendingScrobbleRecord>()

        override suspend fun enqueueScrobble(serverId: ServerId, songId: String, playedAtEpochMs: Long): Long =
            enqueueScrobble(PendingScrobbleRecord(serverId = serverId, songId = songId, playedAtEpochMs = playedAtEpochMs, retryCount = 0))

        override suspend fun enqueueScrobble(record: PendingScrobbleRecord): Long {
            val key = record.sessionKey
            if (key != null) {
                val existingIdx = rows.indexOfFirst { it.serverId == record.serverId && it.sessionKey == key }
                if (existingIdx >= 0) {
                    val existing = rows[existingIdx]
                    rows[existingIdx] = record.copy(id = existing.id)
                    return existing.id
                }
            }
            val id = nextId++
            rows += record.copy(id = id)
            return id
        }

        override suspend fun getPendingScrobbles(serverId: ServerId, limit: Int): ImmutableList<PendingScrobbleRecord> =
            rows.filter { it.serverId == serverId && !it.isDraft && it.retryCount >= 0 }
                .take(limit)
                .toImmutableList()

        override suspend fun countPendingScrobbles(serverId: ServerId): Int =
            rows.count { it.serverId == serverId && !it.isDraft && it.retryCount >= 0 }

        override suspend fun deleteScrobbles(ids: List<Long>) {
            rows.removeAll { it.id in ids }
        }

        override suspend fun incrementScrobbleRetry(ids: List<Long>) {
            for (i in rows.indices) {
                if (rows[i].id in ids) rows[i] = rows[i].copy(retryCount = rows[i].retryCount + 1)
            }
        }

        override suspend fun quarantineScrobble(id: Long) {
            rows.replaceAll { if (it.id == id) it.copy(retryCount = -1) else it }
        }

        override suspend fun deleteScrobbleDraft(serverId: ServerId, sessionKey: String) {
            rows.removeAll { it.serverId == serverId && it.sessionKey == sessionKey && it.isDraft }
        }

        override suspend fun promoteOrphanScrobbleDrafts(activeSessionKeys: Set<String>): Int {
            var promoted = 0
            for (i in rows.indices) {
                val r = rows[i]
                if (r.isDraft && (r.sessionKey == null || r.sessionKey !in activeSessionKeys)) {
                    rows[i] = r.copy(isDraft = false)
                    promoted++
                }
            }
            return promoted
        }

        override suspend fun pruneScrobbles(serverId: ServerId, maxEntries: Int, minTimestampEpochMs: Long): Int = 0
        override suspend fun recordScrobblePlayLocal(serverId: ServerId, songId: String, playedAtEpochMs: Long) = Unit
        override suspend fun enqueueStarMutation(serverId: ServerId, targetType: StarTargetType, targetId: String, isStarred: Boolean, createdAtEpochMs: Long): Long = 0L
        override suspend fun enqueueStarMutation(serverId: ServerId, targetType: StarTargetType, targetId: String, isStarred: Boolean, createdAtEpochMs: Long, inFlightId: Long?): Long = 0L
        override suspend fun compactStarMutations(serverId: ServerId) = Unit
        override suspend fun quarantineStarMutation(id: Long) = Unit
        override suspend fun countPendingSyncMutations(serverId: ServerId): Int = countPendingScrobbles(serverId)
        override suspend fun getPendingStarMutations(serverId: ServerId, limit: Int): ImmutableList<PendingStarMutation> = persistentListOf()
        override suspend fun deleteStarMutations(ids: List<Long>) = Unit
        override suspend fun setAlbumStarredLocal(serverId: ServerId, albumId: String, isStarred: Boolean, starredAtEpochMs: Long?) = Unit
        override suspend fun setArtistStarredLocal(serverId: ServerId, artistId: String, isStarred: Boolean, starredAtEpochMs: Long?) = Unit
        override fun observeAllLyricsOffsets(serverId: ServerId): Flow<Map<String, Long>> = flowOf(emptyMap())
        override suspend fun restoreLyricsOffsets(serverId: ServerId, offsetsBySongId: Map<String, Long>) = Unit
    }

    private class NoOpPersistenceRepo : PlaybackPersistenceRepository {
        override suspend fun saveQueueSnapshot(serverId: ServerId, snapshot: PlaybackQueueSnapshot) = Unit
        override suspend fun updatePlaybackPosition(serverId: ServerId, currentIndex: Int, positionMs: Long) = Unit
        override suspend fun loadQueueSnapshot(serverId: ServerId): PlaybackQueueSnapshot? = null
        override suspend fun recordPlayHistory(song: Song, playedAtEpochMs: Long, durationPlayedMs: Long) = Unit
        override fun observeRecentHistory(serverId: ServerId, limit: Int): Flow<ImmutableList<Song>> = flowOf(persistentListOf())
        override suspend fun setSongStarredLocal(serverId: ServerId, songId: String, isStarred: Boolean, starredAtEpochMs: Long?) = Unit
    }

    private class NoOpLibraryRepo : LibraryRepository {
        override fun pagedAlbums(serverId: ServerId, type: AlbumListType, genre: String?, musicFolderId: String?): Flow<PagingData<Album>> = emptyFlow()
        override fun pagedAlbumsByReleaseYear(serverId: ServerId, descending: Boolean, musicFolderId: String?): Flow<PagingData<Album>> = emptyFlow()
        override fun observeAlbumDetail(serverId: ServerId, albumId: String): Flow<AlbumWithSongs?> = flowOf(null)
        override suspend fun refreshAlbumDetail(serverId: ServerId, albumId: String): Result<AlbumWithSongs> = Result.failure(UnsupportedOperationException())
        override fun observeArtists(serverId: ServerId): Flow<ImmutableList<Artist>> = flowOf(persistentListOf())
        override suspend fun refreshArtists(serverId: ServerId, musicFolderId: String?): Result<Unit> = Result.success(Unit)
        override fun observeArtistDetail(serverId: ServerId, artistId: String): Flow<ArtistWithAlbums?> = flowOf(null)
        override suspend fun refreshArtistDetail(serverId: ServerId, artistId: String): Result<ArtistWithAlbums> = Result.failure(UnsupportedOperationException())
        override fun observePlaylists(serverId: ServerId): Flow<ImmutableList<Playlist>> = flowOf(persistentListOf())
        override suspend fun refreshPlaylists(serverId: ServerId): Result<Unit> = Result.success(Unit)
        override fun observePlaylistDetail(serverId: ServerId, playlistId: String): Flow<PlaylistWithSongs?> = flowOf(null)
        override suspend fun refreshPlaylistDetail(serverId: ServerId, playlistId: String): Result<PlaylistWithSongs> = Result.failure(UnsupportedOperationException())
        override fun observeGenres(serverId: ServerId): Flow<ImmutableList<Genre>> = flowOf(persistentListOf())
        override suspend fun refreshGenres(serverId: ServerId): Result<Unit> = Result.success(Unit)
        override fun observeStarred(serverId: ServerId): Flow<StarredItems> = flowOf(StarredItems())
        override suspend fun reconcileStarred(serverId: ServerId, musicFolderId: String?, afterQueueDrain: Boolean): Result<Unit> = Result.success(Unit)
        override suspend fun refreshStarred(serverId: ServerId, musicFolderId: String?): Result<Unit> = Result.success(Unit)
        override fun observeMusicFolders(serverId: ServerId): Flow<ImmutableList<MusicFolder>> = flowOf(persistentListOf())
        override suspend fun refreshMusicFolders(serverId: ServerId): Result<Unit> = Result.success(Unit)
        override fun search(serverId: ServerId, queryFlow: Flow<String>, offlineOnly: Boolean, musicFolderId: String?): Flow<SearchUiResult> = emptyFlow()
        override suspend fun clearServerData(serverId: ServerId) = Unit
        override suspend fun replaceLocalFolderLibrary(
            serverId: ServerId,
            songs: List<Song>,
            albums: List<Album>,
            artists: List<Artist>,
            genres: List<Genre>,
            playlists: List<PlaylistWithSongs>,
        ) = Unit
        override suspend fun loadLocalAlbums(serverId: ServerId, listType: AlbumListType, limit: Int): ImmutableList<Album> = persistentListOf()
    }

    private class FakeSourceRegistry(
        private val srvId: ServerId,
        private val policy: PluginScrobblePolicy,
    ) : SourceRegistry {
        var nextResult: () -> Result<Boolean> = { Result.success(true) }
        override val sources: StateFlow<ImmutableList<MusicSource>> = MutableStateFlow(persistentListOf())
        override fun getSource(serverId: ServerId): MusicSource? = null
        override fun capabilitiesFor(serverId: ServerId): SourceCapabilities =
            SourceCapabilities.PLUGIN_DEFAULT.copy(supportsScrobble = serverId == srvId)
        override fun scrobblePolicyFor(serverId: ServerId): PluginScrobblePolicy = policy
        override suspend fun scrobble(serverId: ServerId, request: PluginScrobbleRequest): Result<Boolean> = nextResult()
        override fun onActiveSourceSwitched(nextServerId: ServerId?) = Unit
    }

    @Test
    fun `emits redacted state-machine events across threshold draft promotion enqueue delivery returned_false backoff and quarantine`() =
        runTest {
            val logger = RecordingDiagnosticLogger()
            val repo = InMemoryScrobbleRepo()
            var epochMs = 1_760_000_000_000L
            var elapsedMs = 10_000L
            val policy = PluginScrobblePolicy(
                supportsNowPlaying = false,
                submissionTiming = ScrobbleSubmissionTiming.TRACK_END,
                minListenSeconds = 30,
                minListenRatio = 0.5,
                requiresAuth = false,
            )
            val registry = FakeSourceRegistry(serverId, policy)
            val activeDrafts = ScrobbleActiveDraftsRegistry()
            val diagnostics = ScrobbleDiagnostics(epochClockMs = { epochMs })
            val starSync = StarSyncManager(
                persistenceRepository = NoOpPersistenceRepo(),
                syncMutationRepository = repo,
                libraryRepository = NoOpLibraryRepo(),
                sourceRegistry = registry,
                syncScheduler = OfflineSyncScheduler {},
            ).apply {
                deliveryBudget = SyncRequestBudget(clockMs = { elapsedMs })
            }
            val delivery = OfflineSyncDelivery(
                repository = repo,
                sourceRegistry = registry,
                starSyncManager = starSync,
                diagnostics = diagnostics,
                activeDraftSessionKeysProvider = activeDrafts::snapshot,
                epochClockMs = { epochMs },
                elapsedClockMs = { elapsedMs },
                diagnosticLogger = logger,
            )
            val reporter = ScrobbleReporter(
                repository = repo,
                scheduler = OfflineSyncScheduler {},
                diagnostics = diagnostics,
                supportsScrobble = { true },
                scrobblePolicyFor = { policy },
                epochClockMs = { epochMs },
                diagnosticLogger = logger,
            )
            val tracker = ScrobbleTracker(
                sourceRegistry = registry,
                submissionSink = reporter,
                canSendNowPlaying = flowOf(false),
                epochClockMs = { epochMs },
                elapsedClockMs = { elapsedMs },
                scope = backgroundScope,
                activeDraftsRegistry = activeDrafts,
                diagnosticLogger = logger,
            )

            val song = Song(
                id = secretSongId,
                serverId = serverId,
                title = secretTitle,
                displayArtist = secretArtist,
                durationMs = 100_000L,
                sourcePayloadJson = """{"url":"$secretUrl","cookie":"$secretCookie"}""",
            )

            // 1. Track crosses threshold -> scrobble_threshold_reached; ends -> scrobble_draft_promoted + scrobble_enqueued; drain -> scrobble_delivered_ok
            tracker.onTrackSelected(song, initialPositionMs = 0L)
            tracker.onPlaybackSample(0L, isPlaying = true, durationMs = 100_000L)
            epochMs += 55_000L
            elapsedMs += 55_000L
            tracker.onPlaybackSample(55_000L, isPlaying = true, durationMs = 100_000L)
            runCurrent()
            tracker.onTrackEnded(finalPositionMs = 60_000L, endReason = ScrobbleEndReason.COMPLETED)
            runCurrent()
            assertEquals(OfflineSyncDelivery.Outcome.COMPLETE, delivery.drain(listOf(serverId)))

            // 2. Orphan draft recovery emits scrobble_draft_promoted
            repo.enqueueScrobble(
                PendingScrobbleRecord(
                    serverId = serverId,
                    songId = secretSongId,
                    playedAtEpochMs = epochMs + 1_000L,
                    retryCount = 0,
                    sessionKey = "orphan_key_1",
                    isDraft = true,
                ),
            )
            // 3. Plugin returns false repeatedly -> scrobble_returned_false + scrobble_backoff -> scrobble_quarantined
            registry.nextResult = { Result.success(false) }
            assertEquals(OfflineSyncDelivery.Outcome.RETRY, delivery.drain(listOf(serverId)))
            elapsedMs += 120_000L
            assertEquals(OfflineSyncDelivery.Outcome.RETRY, delivery.drain(listOf(serverId)))
            elapsedMs += 120_000L
            assertEquals(OfflineSyncDelivery.Outcome.COMPLETE, delivery.drain(listOf(serverId)))

            // 4. Rate limit & network failure with secret-laden message -> scrobble_backoff with zero raw message leakage
            repo.enqueueScrobble(serverId, secretSongId, epochMs + 5_000L)
            registry.nextResult = {
                Result.failure(
                    PluginSourceException(
                        code = PluginErrorCode.RATE_LIMITED,
                        message = "429 at $secretUrl $secretCookie $secretTitle",
                        httpStatus = 429,
                    ),
                )
            }
            assertEquals(OfflineSyncDelivery.Outcome.RETRY, delivery.drain(listOf(serverId)))
            elapsedMs += 900_000L
            registry.nextResult = { Result.failure(IOException("Failed $secretUrl $secretCookie")) }
            assertEquals(OfflineSyncDelivery.Outcome.RETRY, delivery.drain(listOf(serverId)))

            val eventNames = logger.entries.map { it.event }
            assertTrue("Missing scrobble_threshold_reached in $eventNames", ScrobbleDiagnosticLogBridge.EVENT_THRESHOLD_REACHED in eventNames)
            assertTrue("Missing scrobble_draft_promoted in $eventNames", ScrobbleDiagnosticLogBridge.EVENT_DRAFT_PROMOTED in eventNames)
            assertTrue("Missing scrobble_enqueued in $eventNames", ScrobbleDiagnosticLogBridge.EVENT_ENQUEUED in eventNames)
            assertTrue("Missing scrobble_delivered_ok in $eventNames", ScrobbleDiagnosticLogBridge.EVENT_DELIVERED_OK in eventNames)
            assertTrue("Missing scrobble_returned_false in $eventNames", ScrobbleDiagnosticLogBridge.EVENT_RETURNED_FALSE in eventNames)
            assertTrue("Missing scrobble_backoff in $eventNames", ScrobbleDiagnosticLogBridge.EVENT_BACKOFF in eventNames)
            assertTrue("Missing scrobble_quarantined in $eventNames", ScrobbleDiagnosticLogBridge.EVENT_QUARANTINED in eventNames)

            // Verify every event belongs to demo.scrobble@acct1 and PLAYBACK category, with ZERO leaks!
            assertTrue(logger.entries.all { it.category == PluginLogCategory.PLAYBACK })
            assertTrue(logger.entries.all { it.pluginId == "demo.scrobble@acct1" })
            for (entry in logger.entries) {
                val combined = "${entry.event} ${entry.message} ${entry.detail.orEmpty()}"
                assertFalse("Leaked song title in $combined", combined.contains(secretTitle))
                assertFalse("Leaked artist in $combined", combined.contains(secretArtist))
                assertFalse("Leaked songId in $combined", combined.contains(secretSongId))
                assertFalse("Leaked URL in $combined", combined.contains("https://"))
                assertFalse("Leaked token in $combined", combined.contains("secret_query_tok"))
                assertFalse("Leaked cookie in $combined", combined.contains("super_secret_cookie_val"))
            }
        }
}
