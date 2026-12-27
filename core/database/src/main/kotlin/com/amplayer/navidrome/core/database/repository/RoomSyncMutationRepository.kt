package com.amplayer.navidrome.core.database.repository

import com.amplayer.navidrome.core.database.CachedLyricsRecord
import com.amplayer.navidrome.core.database.PendingScrobbleRecord
import com.amplayer.navidrome.core.database.PendingStarMutation
import com.amplayer.navidrome.core.database.StarTargetType
import com.amplayer.navidrome.core.database.SyncMutationRepository
import com.amplayer.navidrome.core.database.dao.AlbumDao
import com.amplayer.navidrome.core.database.dao.ArtistDao
import com.amplayer.navidrome.core.database.dao.SongDao
import com.amplayer.navidrome.core.database.dao.SongLyricsUserOffsetDao
import com.amplayer.navidrome.core.database.dao.SyncMutationDao
import com.amplayer.navidrome.core.database.entity.PendingScrobbleEntity
import com.amplayer.navidrome.core.database.entity.PendingStarMutationEntity
import com.amplayer.navidrome.core.model.ServerId
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class RoomSyncMutationRepository @Inject constructor(
    private val syncMutationDao: SyncMutationDao,
    private val albumDao: AlbumDao,
    private val artistDao: ArtistDao,
    private val userOffsetDao: SongLyricsUserOffsetDao,
    private val songDao: SongDao,
) : SyncMutationRepository {

    override suspend fun enqueueScrobble(
        serverId: ServerId,
        songId: String,
        playedAtEpochMs: Long,
    ): Long = enqueueScrobble(
        PendingScrobbleRecord(
            serverId = serverId,
            songId = songId,
            playedAtEpochMs = playedAtEpochMs,
            retryCount = 0,
        ),
    )

    override suspend fun enqueueScrobble(record: PendingScrobbleRecord): Long {
        require(record.songId.isNotBlank()) { "songId must not be blank" }
        return syncMutationDao.enqueueScrobble(record.toEntity())
    }

    override suspend fun deleteScrobbleDraft(serverId: ServerId, sessionKey: String) {
        if (sessionKey.isBlank()) return
        syncMutationDao.deleteScrobbleDraft(serverId.value, sessionKey)
    }

    override suspend fun promoteOrphanScrobbleDrafts(activeSessionKeys: Set<String>): Int {
        val cleanKeys = activeSessionKeys.filter { it.isNotBlank() }
        return if (cleanKeys.isEmpty()) {
            syncMutationDao.promoteAllOrphanScrobbleDrafts()
        } else {
            syncMutationDao.promoteOrphanScrobbleDraftsExcluding(cleanKeys.take(SQLITE_BIND_CHUNK_SIZE))
        }
    }

    override suspend fun pruneScrobbles(
        serverId: ServerId,
        maxEntries: Int,
        minTimestampEpochMs: Long,
    ): Int {
        var removed = 0
        if (minTimestampEpochMs > 0L) {
            removed += syncMutationDao.deleteExpiredScrobbles(serverId.value, minTimestampEpochMs)
        }
        val safeCap = maxEntries.coerceAtLeast(1)
        removed += syncMutationDao.deleteExcessOldestScrobbles(serverId.value, safeCap)
        return removed
    }

    override suspend fun countPendingScrobbles(serverId: ServerId): Int =
        syncMutationDao.countPendingScrobbles(serverId.value)

    override suspend fun countQuarantinedScrobbles(serverId: ServerId): Int =
        syncMutationDao.countQuarantinedScrobbles(serverId.value)

    override suspend fun listScrobbleOutboxServerIds(): List<ServerId> =
        syncMutationDao.listScrobbleServerIds()
            .asSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .map(::ServerId)
            .toList()

    override suspend fun clearPendingScrobbles(serverId: ServerId): Int =
        syncMutationDao.deletePendingScrobblesByServer(serverId.value)

    override suspend fun clearQuarantinedScrobbles(serverId: ServerId): Int =
        syncMutationDao.deleteQuarantinedScrobblesByServer(serverId.value)

    override suspend fun getPendingScrobbles(
        serverId: ServerId,
        limit: Int,
    ): ImmutableList<PendingScrobbleRecord> = syncMutationDao
        .getPendingScrobbles(
            serverId = serverId.value,
            limit = limit.coerceAtLeast(1),
        )
        .map { it.toDomain() }
        .toImmutableList()

    override suspend fun deleteScrobbles(ids: List<Long>) {
        if (ids.isEmpty()) return
        ids.chunked(SQLITE_BIND_CHUNK_SIZE).forEach { chunk ->
            syncMutationDao.deleteScrobbles(chunk)
        }
    }

    override suspend fun incrementScrobbleRetry(ids: List<Long>) {
        if (ids.isEmpty()) return
        ids.chunked(SQLITE_BIND_CHUNK_SIZE).forEach { chunk ->
            syncMutationDao.incrementScrobbleRetry(chunk)
        }
    }

    override suspend fun quarantineScrobble(id: Long) = syncMutationDao.quarantineScrobble(id)

    override suspend fun enqueueStarMutation(
        serverId: ServerId,
        targetType: StarTargetType,
        targetId: String,
        isStarred: Boolean,
        createdAtEpochMs: Long,
    ): Long = enqueueStarMutation(serverId, targetType, targetId, isStarred, createdAtEpochMs, inFlightId = null)

    override suspend fun enqueueStarMutation(
        serverId: ServerId,
        targetType: StarTargetType,
        targetId: String,
        isStarred: Boolean,
        createdAtEpochMs: Long,
        inFlightId: Long?,
    ): Long {
        require(targetId.isNotBlank()) { "targetId must not be blank" }
        return syncMutationDao.enqueueStarMutation(
            PendingStarMutationEntity(
                serverId = serverId.value,
                targetType = targetType.name,
                targetId = targetId,
                isStarred = isStarred,
                createdAtEpochMs = createdAtEpochMs,
            ),
            inFlightId,
        )
    }

    override suspend fun compactStarMutations(serverId: ServerId) = syncMutationDao.compactStarMutations(serverId.value)

    override suspend fun getPendingStarMutations(
        serverId: ServerId,
        limit: Int,
    ): ImmutableList<PendingStarMutation> = syncMutationDao
        .getPendingStarMutations(
            serverId = serverId.value,
            limit = limit.coerceAtLeast(1),
        )
        .mapNotNull { it.toDomainOrNull() }
        .toImmutableList()

    override suspend fun deleteStarMutations(ids: List<Long>) {
        if (ids.isEmpty()) return
        ids.chunked(SQLITE_BIND_CHUNK_SIZE).forEach { chunk ->
            syncMutationDao.deleteStarMutations(chunk)
        }
    }

    override suspend fun quarantineStarMutation(id: Long) = syncMutationDao.quarantineStarMutation(id)

    override suspend fun countPendingSyncMutations(serverId: ServerId): Int =
        syncMutationDao.countPendingScrobbles(serverId.value) +
            syncMutationDao.countPendingStarMutations(serverId.value)

    override suspend fun setAlbumStarredLocal(
        serverId: ServerId,
        albumId: String,
        isStarred: Boolean,
        starredAtEpochMs: Long?,
    ) {
        albumDao.setAlbumStarred(
            serverId = serverId.value,
            albumId = albumId,
            isStarred = isStarred,
            starredAtEpochMs = if (isStarred) starredAtEpochMs else null,
        )
    }

    override suspend fun setArtistStarredLocal(
        serverId: ServerId,
        artistId: String,
        isStarred: Boolean,
        starredAtEpochMs: Long?,
    ) {
        artistDao.setArtistStarred(
            serverId = serverId.value,
            artistId = artistId,
            isStarred = isStarred,
            starredAtEpochMs = if (isStarred) starredAtEpochMs else null,
        )
    }

    override suspend fun recordScrobblePlayLocal(
        serverId: ServerId,
        songId: String,
        playedAtEpochMs: Long,
    ) {
        if (songId.isBlank() || playedAtEpochMs < 0L) return
        songDao.recordScrobblePlay(
            serverId = serverId.value,
            songId = songId,
            playedAtEpochMs = playedAtEpochMs,
        )
    }

    override fun observeAllLyricsOffsets(serverId: ServerId): Flow<Map<String, Long>> =
        userOffsetDao.observeNonZeroUserOffsets(serverId.value).map { rows ->
            LinkedHashMap<String, Long>(rows.size).apply {
                rows.forEach { row ->
                    put(row.songId, CachedLyricsRecord.clampUserOffsetMs(row.userOffsetMs))
                }
            }
        }

    override suspend fun restoreLyricsOffsets(
        serverId: ServerId,
        offsetsBySongId: Map<String, Long>,
    ) {
        if (offsetsBySongId.isEmpty()) return
        val normalized = LinkedHashMap<String, Long>(offsetsBySongId.size)
        offsetsBySongId.forEach { (songId, offsetMs) ->
            if (songId.isNotBlank()) {
                normalized[songId] = CachedLyricsRecord.clampUserOffsetMs(offsetMs)
            }
        }
        if (normalized.isEmpty()) return
        userOffsetDao.restoreUserOffsets(
            serverId = serverId.value,
            offsetsBySongId = normalized,
            nowEpochMs = System.currentTimeMillis(),
        )
    }

    private companion object {
        const val SQLITE_BIND_CHUNK_SIZE = 500
    }
}

internal fun PendingScrobbleEntity.toDomain(): PendingScrobbleRecord = PendingScrobbleRecord(
    id = id,
    serverId = ServerId(serverId),
    songId = songId,
    playedAtEpochMs = playedAtEpochMs,
    retryCount = retryCount,
    songSnapshotJson = songSnapshotJson,
    startedAtEpochMs = startedAtEpochMs,
    endedAtEpochMs = endedAtEpochMs,
    playedDurationMs = playedDurationMs,
    durationMs = durationMs,
    startPositionMs = startPositionMs,
    endPositionMs = endPositionMs,
    playbackSpeed = playbackSpeed,
    endReason = endReason,
    eventType = eventType,
    mediaType = mediaType,
    sourceContextJson = sourceContextJson,
    isOfflinePlayback = isOfflinePlayback,
    sessionKey = sessionKey,
    isDraft = isDraft,
)

internal fun PendingScrobbleRecord.toEntity(): PendingScrobbleEntity = PendingScrobbleEntity(
    id = id,
    serverId = serverId.value,
    songId = songId,
    playedAtEpochMs = playedAtEpochMs,
    retryCount = retryCount,
    songSnapshotJson = songSnapshotJson,
    startedAtEpochMs = startedAtEpochMs,
    endedAtEpochMs = endedAtEpochMs,
    playedDurationMs = playedDurationMs,
    durationMs = durationMs,
    startPositionMs = startPositionMs,
    endPositionMs = endPositionMs,
    playbackSpeed = playbackSpeed,
    endReason = endReason,
    eventType = eventType,
    mediaType = mediaType,
    sourceContextJson = sourceContextJson,
    isOfflinePlayback = isOfflinePlayback,
    sessionKey = sessionKey,
    isDraft = isDraft,
)

internal fun PendingStarMutationEntity.toDomainOrNull(): PendingStarMutation? {
    val parsedType = StarTargetType.entries.firstOrNull { it.name == targetType } ?: return null
    return PendingStarMutation(
        id = id,
        serverId = ServerId(serverId),
        targetType = parsedType,
        targetId = targetId,
        isStarred = isStarred,
        createdAtEpochMs = createdAtEpochMs,
    )
}
