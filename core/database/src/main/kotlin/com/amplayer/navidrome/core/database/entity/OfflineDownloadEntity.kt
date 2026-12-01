package com.amplayer.navidrome.core.database.entity

import androidx.room.Entity
import androidx.room.Index

/**
 * Persistent record of a user-initiated offline download per `(serverId, songId)`.
 *
 * Stored separately from ExoPlayer's volatile LRU stream cache (`cacheDir/audio_stream_cache/`)
 * so permanent downloads under `filesDir/offline_downloads/` survive cache eviction.
 */
@Entity(
    tableName = "offline_downloads",
    primaryKeys = ["serverId", "songId"],
    indices = [
        Index(value = ["serverId", "status"]),
        Index(value = ["serverId", "createdAtEpochMs"]),
    ],
)
data class OfflineDownloadEntity(
    val serverId: String,
    val songId: String,
    val localFilePath: String,
    val format: String,
    val maxBitRateKbps: Int,
    val status: String,
    val bytesDownloaded: Long,
    val totalBytes: Long,
    val albumId: String? = null,
    val playlistId: String? = null,
    val createdAtEpochMs: Long,
    val completedAtEpochMs: Long? = null,
    val errorMessage: String? = null,
)
