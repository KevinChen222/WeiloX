package com.amplayer.navidrome.core.database.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Persisted playback session metadata for a server, restored on cold start (M2.8).
 */
@Entity(tableName = "playback_queue_state")
data class PlaybackQueueStateEntity(
    @PrimaryKey
    val serverId: String,
    val currentIndex: Int,
    val positionMs: Long,
    val repeatMode: String,
    val isShuffleEnabled: Boolean,
    val isAutoplayEnabled: Boolean,
    val sourceTitle: String? = null,
    val sourceType: String? = null,
    val sourceId: String? = null,
    val updatedAtEpochMs: Long,
)

/**
 * Ordered queue entries persisted per `(serverId, orderIndex)` so duplicate songs with distinct
 * `queueItemId`s and dual-tier `section` partitions survive process restarts.
 */
@Entity(
    tableName = "playback_queue_items",
    primaryKeys = ["serverId", "orderIndex"],
    indices = [
        Index(value = ["serverId", "orderIndex"]),
        Index(value = ["serverId", "songId"]),
    ],
)
data class PlaybackQueueItemEntity(
    val serverId: String,
    val orderIndex: Int,
    val queueItemId: String,
    val originalIndex: Int,
    val section: String,
    val songId: String,
    val addedAtEpochMs: Long,
)

/**
 * Append-only local listening history log per server, ordered by `(serverId, playedAtEpochMs)`.
 */
@Entity(
    tableName = "listening_history",
    indices = [
        Index(value = ["serverId", "playedAtEpochMs"]),
        Index(value = ["serverId", "songId"]),
    ],
)
data class ListeningHistoryEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val serverId: String,
    val songId: String,
    val playedAtEpochMs: Long,
    val durationPlayedMs: Long = 0L,
)
