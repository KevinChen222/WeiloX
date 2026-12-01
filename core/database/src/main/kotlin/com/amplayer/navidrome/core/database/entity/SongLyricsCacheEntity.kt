package com.amplayer.navidrome.core.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index

/**
 * Dedicated lazy-loaded lyrics cache table, decoupled from [SongEntity] so large TTML/ELRC/LRC
 * payloads are never scanned or materialized during track list queries.
 */
@Entity(
    tableName = "song_lyrics_cache",
    primaryKeys = ["serverId", "songId"],
    indices = [
        Index(value = ["serverId"]),
        Index(value = ["cachedAtEpochMs"]),
    ],
)
data class SongLyricsCacheEntity(
    val serverId: String,
    val songId: String,
    val source: String,
    val language: String? = null,
    val displayTitle: String? = null,
    val displayArtist: String? = null,
    val offsetMs: Long = 0L,
    val isSynced: Boolean = false,
    val rawPayload: String,
    val cachedAtEpochMs: Long,
    @ColumnInfo(defaultValue = "0")
    val userOffsetMs: Long = 0L,
    @ColumnInfo(defaultValue = "1")
    val formatVersion: Int = 1,
)
