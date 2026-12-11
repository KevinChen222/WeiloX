package com.amplayer.navidrome.core.database

import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import kotlinx.collections.immutable.ImmutableList
import kotlinx.coroutines.flow.Flow

enum class DownloadStatus {
    QUEUED,
    DOWNLOADING,
    PUBLISHING,
    PAUSED,
    COMPLETED,
    DELETING,
    FAILED,
}

/**
 * Domain model for a persisted offline download entry in Room (`offline_downloads`).
 */
data class OfflineDownloadRecord(
    val serverId: ServerId,
    val songId: String,
    val localFilePath: String,
    val format: String = "raw",
    val maxBitRateKbps: Int = 0,
    val status: DownloadStatus = DownloadStatus.QUEUED,
    val bytesDownloaded: Long = 0L,
    val totalBytes: Long = 0L,
    val albumId: String? = null,
    val playlistId: String? = null,
    val createdAtEpochMs: Long = 0L,
    val completedAtEpochMs: Long? = null,
    val errorMessage: String? = null,
) {
    init {
        require(songId.isNotBlank()) { "OfflineDownloadRecord songId must not be blank" }
    }
}

/**
 * Room-backed store for permanent offline audio downloads, strictly isolated by [ServerId].
 */
interface OfflineDownloadStore {

    fun observeAll(serverId: ServerId): Flow<ImmutableList<OfflineDownloadRecord>>

    fun observeCompletedSongIds(serverId: ServerId): Flow<Set<String>>

    suspend fun getDownload(serverId: ServerId, songId: String): OfflineDownloadRecord?

    suspend fun upsert(record: OfflineDownloadRecord)

    suspend fun updateProgress(
        serverId: ServerId,
        songId: String,
        bytesDownloaded: Long,
        totalBytes: Long,
        status: DownloadStatus = DownloadStatus.DOWNLOADING,
    )

    suspend fun markCompleted(
        serverId: ServerId,
        songId: String,
        localFilePath: String,
        totalBytes: Long,
        completedAtEpochMs: Long = System.currentTimeMillis(),
    )

    suspend fun markStatus(
        serverId: ServerId,
        songId: String,
        status: DownloadStatus,
        errorMessage: String? = null,
    )

    suspend fun delete(serverId: ServerId, songId: String)

    suspend fun deleteAll(serverId: ServerId)

    /**
     * Inserts a missing song stub (with artist/genre refs and `sourcePayloadJson`) without
     * overwriting existing catalog rows so on-demand cloud/plugin tracks survive download enqueue
     * and process restarts without losing source payload metadata.
     */
    suspend fun ensureSongStub(song: Song) {}

    /**
     * Reads a persisted [Song] (including `sourcePayloadJson`) by `(serverId, songId)` for
     * restart-safe downloads and lazy stream URL resolution.
     */
    suspend fun getSong(serverId: ServerId, songId: String): Song? = null

    /**
     * Ensures [song] exists in Room before persisting the offline download [record].
     */
    suspend fun upsertWithSongStub(song: Song, record: OfflineDownloadRecord) {
        ensureSongStub(song)
        upsert(record)
    }
}
