package com.amplayer.navidrome.core.database.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Queued scrobble submission awaiting network connectivity for chronological batch replay.
 */
@Entity(
    tableName = "pending_scrobbles",
    indices = [
        Index(value = ["serverId", "playedAtEpochMs"]),
    ],
)
data class PendingScrobbleEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val serverId: String,
    val songId: String,
    val playedAtEpochMs: Long,
    val retryCount: Int = 0,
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
