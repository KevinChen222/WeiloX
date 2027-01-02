package com.amplayer.navidrome.core.database.repository

import androidx.room.withTransaction
import com.amplayer.navidrome.core.database.AmPlayerDatabase
import com.amplayer.navidrome.core.database.LocalRootScanIndexSnapshot
import com.amplayer.navidrome.core.database.LocalScanAudioCacheRecord
import com.amplayer.navidrome.core.database.LocalScanIndexDelta
import com.amplayer.navidrome.core.database.LocalScanIndexStore
import com.amplayer.navidrome.core.database.LocalScanLyricsCacheRecord
import com.amplayer.navidrome.core.database.LocalScanRootSnapshotState
import com.amplayer.navidrome.core.database.LocalScanSidecarCacheRecord
import com.amplayer.navidrome.core.database.dao.LocalRootDao
import com.amplayer.navidrome.core.database.dao.LocalScanIndexDao
import com.amplayer.navidrome.core.database.entity.LocalRootSnapshotEntity
import com.amplayer.navidrome.core.database.entity.LocalScanAudioCacheEntity
import com.amplayer.navidrome.core.database.entity.LocalScanLyricsCacheEntity
import com.amplayer.navidrome.core.database.entity.LocalScanSidecarCacheEntity
import com.amplayer.navidrome.core.model.ServerId
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class RoomLocalScanIndexStore internal constructor(
    private val scanIndexDao: LocalScanIndexDao,
    private val localRootDao: LocalRootDao,
    private val runInTransaction: suspend (suspend () -> Unit) -> Unit,
) : LocalScanIndexStore {

    @Inject
    constructor(database: AmPlayerDatabase) : this(
        scanIndexDao = database.localScanIndexDao(),
        localRootDao = database.localRootDao(),
        runInTransaction = { block -> database.withTransaction { block() } },
    )

    override suspend fun loadRootIndex(
        serverId: ServerId,
        rootId: String,
    ): LocalRootScanIndexSnapshot {
        val srv = serverId.value
        var snapshot: LocalRootScanIndexSnapshot? = null
        runInTransaction {
            val rootSnapshot = localRootDao.getSnapshot(srv, rootId)?.toState()
            val audioEntries = scanIndexDao.getAudioCacheByRoot(srv, rootId)
                .associate { it.uriString to it.toRecord() }
            val sidecarEntries = scanIndexDao.getSidecarCacheByRoot(srv, rootId)
                .associate { it.uriString to it.toRecord() }
            val lyricsEntries = scanIndexDao.getLyricsCacheByRoot(srv, rootId)
                .associate { it.songId to it.toRecord() }
            snapshot = LocalRootScanIndexSnapshot(
                rootSnapshot = rootSnapshot,
                audioEntries = audioEntries,
                sidecarEntries = sidecarEntries,
                lyricsEntries = lyricsEntries,
            )
        }
        return requireNotNull(snapshot)
    }

    override suspend fun applyRootIndexDelta(
        serverId: ServerId,
        rootId: String,
        delta: LocalScanIndexDelta,
    ) {
        if (delta.isEmpty) return
        val srv = serverId.value
        runInTransaction {
            val audioDeleteUris = delta.deleteAudioUris.filter { it.isNotBlank() }.distinct()
            if (audioDeleteUris.isNotEmpty()) {
                audioDeleteUris.chunked(SQLITE_BIND_CHUNK_SIZE).forEach { chunk ->
                    scanIndexDao.deleteAudioCacheByUris(srv, rootId, chunk)
                }
            }
            if (delta.upsertAudio.isNotEmpty()) {
                delta.upsertAudio
                    .map { it.toEntity(srv, rootId) }
                    .chunked(SQLITE_BIND_CHUNK_SIZE)
                    .forEach { chunk -> scanIndexDao.upsertAudioCache(chunk) }
            }

            val sidecarDeleteUris = delta.deleteSidecarUris.filter { it.isNotBlank() }.distinct()
            if (sidecarDeleteUris.isNotEmpty()) {
                sidecarDeleteUris.chunked(SQLITE_BIND_CHUNK_SIZE).forEach { chunk ->
                    scanIndexDao.deleteSidecarCacheByUris(srv, rootId, chunk)
                }
            }
            if (delta.upsertSidecars.isNotEmpty()) {
                delta.upsertSidecars
                    .map { it.toEntity(srv, rootId) }
                    .chunked(SQLITE_BIND_CHUNK_SIZE)
                    .forEach { chunk -> scanIndexDao.upsertSidecarCache(chunk) }
            }

            val lyricsDeleteSongIds = delta.deleteLyricsSongIds.filter { it.isNotBlank() }.distinct()
            if (lyricsDeleteSongIds.isNotEmpty()) {
                lyricsDeleteSongIds.chunked(SQLITE_BIND_CHUNK_SIZE).forEach { chunk ->
                    scanIndexDao.deleteLyricsCacheBySongIds(srv, rootId, chunk)
                }
            }
            if (delta.upsertLyrics.isNotEmpty()) {
                delta.upsertLyrics
                    .map { it.toEntity(srv, rootId) }
                    .chunked(SQLITE_BIND_CHUNK_SIZE)
                    .forEach { chunk -> scanIndexDao.upsertLyricsCache(chunk) }
            }

            val pruneSongIds = delta.pruneCachedLyricsSongIds.filter { it.isNotBlank() }.distinct()
            if (pruneSongIds.isNotEmpty()) {
                pruneSongIds.chunked(SQLITE_BIND_CHUNK_SIZE).forEach { chunk ->
                    scanIndexDao.deleteCachedLyricsBySongIds(srv, chunk)
                }
            }
        }
    }

    override suspend fun updateRootSnapshotHashes(
        serverId: ServerId,
        rootId: String,
        uri: String,
        configHash: String,
        revisionHash: String,
        pendingReconnect: Boolean,
        lastScannedAtEpochMs: Long?,
    ) {
        val srv = serverId.value
        runInTransaction {
            val existing = localRootDao.getSnapshot(srv, rootId)
            val resolvedLastScanned = lastScannedAtEpochMs ?: existing?.lastScannedAtEpochMs
            val updated = LocalRootSnapshotEntity(
                serverId = srv,
                rootId = rootId,
                uri = uri,
                pendingReconnect = pendingReconnect,
                lastScannedAtEpochMs = resolvedLastScanned,
                configHash = configHash,
                revisionHash = revisionHash,
            )
            if (existing != updated) {
                localRootDao.upsertSnapshot(updated)
            }
        }
    }

    override suspend fun pruneCachedLyrics(
        serverId: ServerId,
        songIds: List<String>,
    ) {
        val uniqueIds = songIds.filter { it.isNotBlank() }.distinct()
        if (uniqueIds.isEmpty()) return
        val srv = serverId.value
        runInTransaction {
            uniqueIds.chunked(SQLITE_BIND_CHUNK_SIZE).forEach { chunk ->
                scanIndexDao.deleteCachedLyricsBySongIds(srv, chunk)
            }
        }
    }

    override suspend fun clearRootIndex(
        serverId: ServerId,
        rootId: String,
    ) {
        val srv = serverId.value
        runInTransaction {
            scanIndexDao.deleteAllForRoot(srv, rootId)
        }
    }

    override suspend fun clearServerIndex(serverId: ServerId) {
        val srv = serverId.value
        runInTransaction {
            scanIndexDao.deleteAllByServer(srv)
        }
    }

    private companion object {
        const val SQLITE_BIND_CHUNK_SIZE = 500
    }
}

private fun LocalRootSnapshotEntity.toState(): LocalScanRootSnapshotState = LocalScanRootSnapshotState(
    rootId = rootId,
    uri = uri,
    pendingReconnect = pendingReconnect,
    lastScannedAtEpochMs = lastScannedAtEpochMs,
    configHash = configHash,
    revisionHash = revisionHash,
)

private fun LocalScanAudioCacheEntity.toRecord(): LocalScanAudioCacheRecord = LocalScanAudioCacheRecord(
    uriString = uriString,
    sizeBytes = sizeBytes,
    lastModifiedMs = lastModifiedMs,
    encodingMarker = encodingMarker,
    parserVersion = parserVersion,
    metadataJson = metadataJson,
    updatedAtMs = updatedAtMs,
)

private fun LocalScanAudioCacheRecord.toEntity(
    serverId: String,
    rootId: String,
): LocalScanAudioCacheEntity = LocalScanAudioCacheEntity(
    serverId = serverId,
    rootId = rootId,
    uriString = uriString,
    sizeBytes = sizeBytes,
    lastModifiedMs = lastModifiedMs,
    encodingMarker = encodingMarker,
    parserVersion = parserVersion,
    metadataJson = metadataJson,
    updatedAtMs = updatedAtMs,
)

private fun LocalScanSidecarCacheEntity.toRecord(): LocalScanSidecarCacheRecord = LocalScanSidecarCacheRecord(
    uriString = uriString,
    sizeBytes = sizeBytes,
    lastModifiedMs = lastModifiedMs,
    kind = kind,
    parserVersion = parserVersion,
    payloadJson = payloadJson,
    updatedAtMs = updatedAtMs,
)

private fun LocalScanSidecarCacheRecord.toEntity(
    serverId: String,
    rootId: String,
): LocalScanSidecarCacheEntity = LocalScanSidecarCacheEntity(
    serverId = serverId,
    rootId = rootId,
    uriString = uriString,
    sizeBytes = sizeBytes,
    lastModifiedMs = lastModifiedMs,
    kind = kind,
    parserVersion = parserVersion,
    payloadJson = payloadJson,
    updatedAtMs = updatedAtMs,
)

private fun LocalScanLyricsCacheEntity.toRecord(): LocalScanLyricsCacheRecord = LocalScanLyricsCacheRecord(
    songId = songId,
    sourceKind = sourceKind,
    stampKey = stampKey,
    sidecarUri = sidecarUri,
    updatedAtMs = updatedAtMs,
)

private fun LocalScanLyricsCacheRecord.toEntity(
    serverId: String,
    rootId: String,
): LocalScanLyricsCacheEntity = LocalScanLyricsCacheEntity(
    serverId = serverId,
    rootId = rootId,
    songId = songId,
    sourceKind = sourceKind,
    stampKey = stampKey,
    sidecarUri = sidecarUri,
    updatedAtMs = updatedAtMs,
)
