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
    val songSnapshotJson: String? = null,
    val startedAtEpochMs: Long? = null,
    val endedAtEpochMs: Long? = null,
    val playedDurationMs: Long? = null,
    val durationMs: Long? = null,
    val startPositionMs: Long? = null,
    val endPositionMs: Long? = null,
    val playbackSpeed: Float? = null,
    val endReason: String? = null,
    val eventType: String? = null,
    val mediaType: String? = null,
    val sourceContextJson: String? = null,
    val isOfflinePlayback: Boolean? = null,
    val sessionKey: String? = null,
    val isDraft: Boolean = false,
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

    /** Atomically inserts or updates a rich scrobble submission or crash-safe track-end draft. */
    suspend fun enqueueScrobble(record: PendingScrobbleRecord): Long =
        enqueueScrobble(record.serverId, record.songId, record.playedAtEpochMs)

    /** Deletes an in-progress draft when a session is cancelled or privacy sync is disabled. */
    suspend fun deleteScrobbleDraft(serverId: ServerId, sessionKey: String) {}

    /** Promotes orphaned draft rows left by a previous killed process into deliverable rows. */
    suspend fun promoteOrphanScrobbleDrafts(activeSessionKeys: Set<String> = emptySet()): Int = 0

    /** Enforces per-server pending scrobble queue cap and TTL pruning. */
    suspend fun pruneScrobbles(
        serverId: ServerId,
        maxEntries: Int = DEFAULT_MAX_PENDING_SCROBBLES_PER_SERVER,
        minTimestampEpochMs: Long = 0L,
    ): Int = 0

    /** Returns the count of pending (non-quarantined, finalized) scrobble rows for [serverId]. */
    suspend fun countPendingScrobbles(serverId: ServerId): Int = countPendingSyncMutations(serverId)

    /** Returns the count of quarantined (`retryCount < 0`) scrobble rows for [serverId]. */
    suspend fun countQuarantinedScrobbles(serverId: ServerId): Int = 0

    /** Lists distinct server IDs currently holding any scrobble outbox rows (pending, draft, or quarantined). */
    suspend fun listScrobbleOutboxServerIds(): List<ServerId> = emptyList()

    /** Deletes all non-quarantined pending/draft scrobble rows for [serverId], returning rows removed. */
    suspend fun clearPendingScrobbles(serverId: ServerId): Int = 0

    /** Deletes all quarantined (`retryCount < 0`) scrobble rows for [serverId], returning rows removed. */
    suspend fun clearQuarantinedScrobbles(serverId: ServerId): Int = 0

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
     * for backup export.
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

    companion object {
        const val DEFAULT_MAX_PENDING_SCROBBLES_PER_SERVER: Int = 1_000
        const val DEFAULT_PENDING_SCROBBLE_TTL_MS: Long = 30L * 24L * 60L * 60L * 1_000L
    }
}
