package com.amplayer.navidrome.core.database.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import com.amplayer.navidrome.core.database.entity.OfflineDownloadEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface OfflineDownloadDao {

    @Query(
        """
        SELECT * FROM offline_downloads
        WHERE serverId = :serverId
        ORDER BY createdAtEpochMs DESC, songId ASC
        """,
    )
    fun observeAll(serverId: String): Flow<List<OfflineDownloadEntity>>

    @Query(
        """
        SELECT songId FROM offline_downloads
        WHERE serverId = :serverId AND status = :completedStatus
        """,
    )
    fun observeSongIdsByStatus(serverId: String, completedStatus: String): Flow<List<String>>

    @Query(
        """
        SELECT * FROM offline_downloads
        WHERE serverId = :serverId AND songId = :songId
        LIMIT 1
        """,
    )
    suspend fun getDownload(serverId: String, songId: String): OfflineDownloadEntity?

    @Upsert
    suspend fun upsert(entity: OfflineDownloadEntity)

    @Query(
        """
        UPDATE offline_downloads
        SET bytesDownloaded = :bytesDownloaded,
            totalBytes = :totalBytes,
            status = :status,
            errorMessage = NULL
        WHERE serverId = :serverId AND songId = :songId
        """,
    )
    suspend fun updateProgress(
        serverId: String,
        songId: String,
        bytesDownloaded: Long,
        totalBytes: Long,
        status: String,
    )

    @Query(
        """
        UPDATE offline_downloads
        SET localFilePath = :localFilePath,
            bytesDownloaded = :totalBytes,
            totalBytes = :totalBytes,
            status = :completedStatus,
            completedAtEpochMs = :completedAtEpochMs,
            errorMessage = NULL
        WHERE serverId = :serverId AND songId = :songId
        """,
    )
    suspend fun markCompleted(
        serverId: String,
        songId: String,
        localFilePath: String,
        totalBytes: Long,
        completedStatus: String,
        completedAtEpochMs: Long,
    )

    @Query(
        """
        UPDATE offline_downloads
        SET status = :status,
            errorMessage = :errorMessage
        WHERE serverId = :serverId AND songId = :songId
        """,
    )
    suspend fun markStatus(
        serverId: String,
        songId: String,
        status: String,
        errorMessage: String?,
    )

    @Query(
        """
        DELETE FROM offline_downloads
        WHERE serverId = :serverId AND songId = :songId
        """,
    )
    suspend fun delete(serverId: String, songId: String)

    @Query("DELETE FROM offline_downloads WHERE serverId = :serverId")
    suspend fun deleteAllByServer(serverId: String)
}
