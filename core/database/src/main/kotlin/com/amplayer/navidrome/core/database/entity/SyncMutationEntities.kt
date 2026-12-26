package com.amplayer.navidrome.core.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Queued scrobble submission or crash-recoverable track-end draft awaiting chronological delivery.
 */
@Entity(
    tableName = "pending_scrobbles",
    indices = [
        Index(value = ["serverId", "playedAtEpochMs"]),
        Index(value = ["serverId", "sessionKey"]),
    ],
)
data class PendingScrobbleEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val serverId: String,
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
    @ColumnInfo(defaultValue = "0")
    val isDraft: Boolean = false,
)

/**
 * Queued optimistic star/unstar mutation awaiting network replay and `getStarred2` reconciliation.
 */
@Entity(
    tableName = "pending_star_mutations",
    indices = [
        Index(value = ["serverId", "createdAtEpochMs"]),
    ],
)
data class PendingStarMutationEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val serverId: String,
    val targetType: String,
    val targetId: String,
    val isStarred: Boolean,
    val createdAtEpochMs: Long,
)
