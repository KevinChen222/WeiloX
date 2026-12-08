package com.amplayer.navidrome.core.database

import com.amplayer.navidrome.core.model.ServerId
import kotlinx.collections.immutable.ImmutableList
import kotlinx.coroutines.flow.Flow

/**
 * Durable scrobble submission awaiting delivery. Now Playing is never stored here.
 */
data class PendingScrobbleRecord(
    val id: Long = 0L,
    val serverId: ServerId,
    val songId: String,
    val playedAtEpochMs: Long,
    val retryCount: Int = 0,
) {
    init {
        require(songId.isNotBlank()) { "PendingScrobbleRecord songId must not be blank" }
    }
}

enum class StarTargetType {
    SONG,
    ALBUM,
    ARTIST,
}

/**
 * Pending star/unstar mutation queued for chronological replay on network recovery.
 */
data class PendingStarMutation(
    val id: Long = 0L,
    val serverId: ServerId,
    val targetType: StarTargetType,
    val targetId: String,
    val isStarred: Boolean,
    val createdAtEpochMs: Long,
) {
    init {
        require(targetId.isNotBlank()) { "PendingStarMutation targetId must not be blank" }
    }
}

/**
 * Room-backed repository managing offline sync queues (scrobbles & star mutations),
 * optimistic local album/artist star state, and per-song lyrics offset backup/restore.
 */
interface SyncMutationRepository {

    /** Returns the existing pending ID or atomically inserts a new playback event. */
    suspend fun enqueueScrobble(
        serverId: ServerId,
        songId: String,
        playedAtEpochMs: Long,
    ): Long

    /** Returns least-retried events first, in chronological order within each retry count. */
    suspend fun getPendingScrobbles(
        serverId: ServerId,
        limit: Int = 100,
    ): ImmutableList<PendingScrobbleRecord>

    suspend fun deleteScrobbles(ids: List<Long>)

    suspend fun incrementScrobbleRetry(ids: List<Long>)

    /** Retains a record excluded from delivery after a definitive item rejection. */
    suspend fun quarantineScrobble(id: Long)

    /** Coalesces older unsent intents for the same server, target type and ID. */
    suspend fun enqueueStarMutation(
        serverId: ServerId,
        targetType: StarTargetType,
        targetId: String,
        isStarred: Boolean,
        createdAtEpochMs: Long = System.currentTimeMillis(),
    ): Long

    suspend fun enqueueStarMutation(
        serverId: ServerId,
        targetType: StarTargetType,
        targetId: String,
        isStarred: Boolean,
        createdAtEpochMs: Long,
        inFlightId: Long?,
    ): Long

    /** Removes superseded intents left by previous versions or an interrupted send. */
    suspend fun compactStarMutations(serverId: ServerId)

    suspend fun getPendingStarMutations(
        serverId: ServerId,
        limit: Int = 200,
    ): ImmutableList<PendingStarMutation>

    suspend fun deleteStarMutations(ids: List<Long>)

    suspend fun quarantineStarMutation(id: Long)

    /**
     * Returns the total count of pending (non-quarantined) scrobble and star mutations for
     * [serverId] using lightweight `COUNT(*)` queries without loading mutation rows into memory.
     */
    suspend fun countPendingSyncMutations(serverId: ServerId): Int = 0

    suspend fun setAlbumStarredLocal(
        serverId: ServerId,
        albumId: String,
        isStarred: Boolean,
        starredAtEpochMs: Long? = null,
    )

    suspend fun setArtistStarredLocal(
        serverId: ServerId,
        artistId: String,
        isStarred: Boolean,
        starredAtEpochMs: Long? = null,
    )

    /**
     * Optimistically increments local `playCount` and advances `playedAtEpochMs` after a
     * scrobble submission is acknowledged by the server.
     */
    suspend fun recordScrobblePlayLocal(
        serverId: ServerId,
        songId: String,
        playedAtEpochMs: Long,
    ) {}

    /**
     * Observes all non-zero per-song lyrics timeline offsets (`songId -> userOffsetMs`)
     * for backup export (M6.13).
     */
    fun observeAllLyricsOffsets(serverId: ServerId): Flow<Map<String, Long>>

    /**
     * Restores per-song lyrics timeline offsets from a backup snapshot, clamping each offset
     * to [CachedLyricsRecord.MIN_USER_OFFSET_MS]..[CachedLyricsRecord.MAX_USER_OFFSET_MS].
     * For songs not yet cached locally, writes a version-0 stub row so the next lyrics fetch
     * inherits the restored offset without skipping remote lookup.
     */
    suspend fun restoreLyricsOffsets(
        serverId: ServerId,
        offsetsBySongId: Map<String, Long>,
    )
}
