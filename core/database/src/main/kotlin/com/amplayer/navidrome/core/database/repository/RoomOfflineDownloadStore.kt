package com.amplayer.navidrome.core.database.repository

import com.amplayer.navidrome.core.database.DownloadStatus
import com.amplayer.navidrome.core.database.OfflineDownloadRecord
import com.amplayer.navidrome.core.database.OfflineDownloadStore
import com.amplayer.navidrome.core.database.dao.OfflineDownloadDao
import com.amplayer.navidrome.core.database.entity.OfflineDownloadEntity
import com.amplayer.navidrome.core.model.ServerId
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class RoomOfflineDownloadStore @Inject constructor(
    private val offlineDownloadDao: OfflineDownloadDao,
) : OfflineDownloadStore {

    override fun observeAll(serverId: ServerId): Flow<ImmutableList<OfflineDownloadRecord>> =
        offlineDownloadDao.observeAll(serverId.value).map { entities ->
            entities.map { it.toDomain() }.toImmutableList()
        }

    override fun observeCompletedSongIds(serverId: ServerId): Flow<Set<String>> =
        offlineDownloadDao
            .observeSongIdsByStatus(
                serverId = serverId.value,
                completedStatus = DownloadStatus.COMPLETED.name,
            )
            .map { it.toSet() }

    override suspend fun getDownload(
        serverId: ServerId,
        songId: String,
    ): OfflineDownloadRecord? = offlineDownloadDao
        .getDownload(serverId = serverId.value, songId = songId)
        ?.toDomain()

    override suspend fun upsert(record: OfflineDownloadRecord) {
        offlineDownloadDao.upsert(record.toEntity())
    }

    override suspend fun updateProgress(
        serverId: ServerId,
        songId: String,
        bytesDownloaded: Long,
        totalBytes: Long,
        status: DownloadStatus,
    ) {
        offlineDownloadDao.updateProgress(
            serverId = serverId.value,
            songId = songId,
            bytesDownloaded = bytesDownloaded.coerceAtLeast(0L),
            totalBytes = totalBytes.coerceAtLeast(0L),
            status = status.name,
        )
    }

    override suspend fun markCompleted(
        serverId: ServerId,
        songId: String,
        localFilePath: String,
        totalBytes: Long,
        completedAtEpochMs: Long,
    ) {
        offlineDownloadDao.markCompleted(
            serverId = serverId.value,
            songId = songId,
            localFilePath = localFilePath,
            totalBytes = totalBytes.coerceAtLeast(0L),
            completedStatus = DownloadStatus.COMPLETED.name,
            completedAtEpochMs = completedAtEpochMs,
        )
    }

    override suspend fun markStatus(
        serverId: ServerId,
        songId: String,
        status: DownloadStatus,
        errorMessage: String?,
    ) {
        offlineDownloadDao.markStatus(
            serverId = serverId.value,
            songId = songId,
            status = status.name,
            errorMessage = errorMessage,
        )
    }

    override suspend fun delete(serverId: ServerId, songId: String) {
        offlineDownloadDao.delete(serverId = serverId.value, songId = songId)
    }

    override suspend fun deleteAll(serverId: ServerId) {
        offlineDownloadDao.deleteAllByServer(serverId.value)
    }
}

internal fun OfflineDownloadEntity.toDomain(): OfflineDownloadRecord = OfflineDownloadRecord(
    serverId = ServerId(serverId),
    songId = songId,
    localFilePath = localFilePath,
    format = format,
    maxBitRateKbps = maxBitRateKbps,
    status = DownloadStatus.entries.firstOrNull { it.name == status } ?: DownloadStatus.FAILED,
    bytesDownloaded = bytesDownloaded,
    totalBytes = totalBytes,
    albumId = albumId,
    playlistId = playlistId,
    createdAtEpochMs = createdAtEpochMs,
    completedAtEpochMs = completedAtEpochMs,
    errorMessage = errorMessage,
)

internal fun OfflineDownloadRecord.toEntity(): OfflineDownloadEntity = OfflineDownloadEntity(
    serverId = serverId.value,
    songId = songId,
    localFilePath = localFilePath,
    format = format,
    maxBitRateKbps = maxBitRateKbps.coerceAtLeast(0),
    status = status.name,
    bytesDownloaded = bytesDownloaded.coerceAtLeast(0L),
    totalBytes = totalBytes.coerceAtLeast(0L),
    albumId = albumId,
    playlistId = playlistId,
    createdAtEpochMs = createdAtEpochMs,
    completedAtEpochMs = completedAtEpochMs,
    errorMessage = errorMessage,
)
