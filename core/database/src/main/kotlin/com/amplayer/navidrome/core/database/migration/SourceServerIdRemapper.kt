package com.amplayer.navidrome.core.database.migration

import androidx.room.withTransaction
import com.amplayer.navidrome.core.database.AmPlayerDatabase
import com.amplayer.navidrome.core.database.dao.SourceMigrationLedgerDao
import com.amplayer.navidrome.core.database.entity.SourceMigrationLedgerEntity
import com.amplayer.navidrome.core.model.ServerId
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Outcome of remapping one legacy source ID's Room rows to its target plugin [ServerId].
 */
enum class RemapDatabaseOutcome {
    DB_REMAPPED,
    ALREADY_DB_REMAPPED,
    ALREADY_COMPLETED,
}

/**
 * Atomically remaps all remote/shared Room rows from a legacy [ServerId] to a target [ServerId]
 * in FK-safe topological order, keeping `source_migration_ledger` crash-recoverable across offline
 * file relocation.
 */
@Singleton
class SourceServerIdRemapper internal constructor(
    private val ledgerDao: SourceMigrationLedgerDao,
    private val runInTransaction: suspend (suspend () -> Unit) -> Unit,
    private val execSql: (sql: String, bindArgs: Array<Any?>) -> Unit,
) {
    @Inject
    constructor(database: AmPlayerDatabase) : this(
        ledgerDao = database.sourceMigrationLedgerDao(),
        runInTransaction = { block -> database.withTransaction { block() } },
        execSql = { sql, bindArgs -> database.openHelper.writableDatabase.execSQL(sql, bindArgs) },
    )

    suspend fun remapServerIdInDatabase(
        oldServerId: ServerId,
        newServerId: ServerId,
        oldOfflineDirPrefix: String = "",
        newOfflineDirPrefix: String = "",
        startedAtEpochMs: Long = System.currentTimeMillis(),
    ): RemapDatabaseOutcome {
        require(oldServerId != newServerId) {
            "oldServerId and newServerId must differ: ${oldServerId.value}"
        }
        val oldId = oldServerId.value
        val newId = newServerId.value
        val (oldPrefix, newPrefix) = normalizeOfflinePrefixPair(oldOfflineDirPrefix, newOfflineDirPrefix)

        var outcome = RemapDatabaseOutcome.DB_REMAPPED
        runInTransaction {
            val existingByOld = ledgerDao.getByOldServerId(oldId)
            if (existingByOld != null) {
                check(existingByOld.newServerId == newId) {
                    "Legacy server $oldId is already recorded against ${existingByOld.newServerId}, not $newId"
                }
                when (existingByOld.status) {
                    SourceMigrationLedgerEntity.STATUS_COMPLETED -> {
                        outcome = RemapDatabaseOutcome.ALREADY_COMPLETED
                        return@runInTransaction
                    }
                    SourceMigrationLedgerEntity.STATUS_DB_REMAPPED -> {
                        outcome = RemapDatabaseOutcome.ALREADY_DB_REMAPPED
                        return@runInTransaction
                    }
                }
            }

            val existingByNew = ledgerDao.getByNewServerId(newId)
            if (existingByNew != null && existingByNew.oldServerId != oldId) {
                throw IllegalStateException(
                    "Target server $newId is already recorded as migrated from ${existingByNew.oldServerId}",
                )
            }

            ledgerDao.upsert(
                SourceMigrationLedgerEntity(
                    oldServerId = oldId,
                    newServerId = newId,
                    status = SourceMigrationLedgerEntity.STATUS_PENDING,
                    startedAtEpochMs = startedAtEpochMs,
                    completedAtEpochMs = null,
                    offlineFilesRelocated = false,
                    errorMessage = null,
                ),
            )

            SourceServerIdRemapSql.executeRemap(
                oldId = oldId,
                newId = newId,
                oldOfflinePrefix = oldPrefix,
                newOfflinePrefix = newPrefix,
                execSql = execSql,
            )

            ledgerDao.markDbRemapped(oldId)
            outcome = RemapDatabaseOutcome.DB_REMAPPED
        }
        return outcome
    }

    suspend fun markOfflineFilesRelocated(
        oldServerId: ServerId,
        completedAtEpochMs: Long = System.currentTimeMillis(),
    ) {
        ledgerDao.markCompleted(oldServerId.value, completedAtEpochMs)
    }

    suspend fun markMigrationFailed(
        oldServerId: ServerId,
        errorMessage: String,
    ) {
        ledgerDao.markFailed(oldServerId.value, errorMessage)
    }

    suspend fun listPendingOfflineRelocations(): List<SourceMigrationLedgerEntity> =
        ledgerDao.listByStatus(SourceMigrationLedgerEntity.STATUS_DB_REMAPPED)
            .filter { !it.offlineFilesRelocated }

    private fun normalizeOfflinePrefixPair(
        rawOld: String,
        rawNew: String,
    ): Pair<String, String> {
        val oldTrimmed = rawOld.trim()
        val newTrimmed = rawNew.trim()
        if (oldTrimmed.isEmpty() || newTrimmed.isEmpty()) return "" to ""
        val oldWithSlash = if (oldTrimmed.endsWith('/')) oldTrimmed else "$oldTrimmed/"
        val newWithSlash = if (newTrimmed.endsWith('/')) newTrimmed else "$newTrimmed/"
        return oldWithSlash to newWithSlash
    }
}

/**
 * Topologically ordered SQL statements for remapping a server ID across all FK-constrained and
 * standalone remote/shared tables without triggering `ON DELETE CASCADE` on uncopied children.
 *
 * SQLite ignores `PRAGMA foreign_keys = OFF` inside transactions, and all 11 FKs use
 * `ON DELETE CASCADE ON UPDATE NO ACTION`, so parents are copy-inserted first, children follow
 * by dependency depth, standalone rows are moved, and old parents are deleted last (cascading
 * stale child rows and syncing all 3 FTS4 content triggers).
 */
internal object SourceServerIdRemapSql {

    fun executeRemap(
        oldId: String,
        newId: String,
        oldOfflinePrefix: String,
        newOfflinePrefix: String,
        execSql: (sql: String, bindArgs: Array<Any?>) -> Unit,
    ) {
        val copyArgs = arrayOf<Any?>(newId, oldId)
        val deleteArgs = arrayOf<Any?>(oldId)

        // Level 0 parents (triggers FTS4 AFTER INSERT on albums, songs, artists).
        LEVEL_0_PARENTS_INSERT.forEach { sql -> execSql(sql, copyArgs) }

        // Level 1 FK children in strict parent-before-child order.
        LEVEL_1_CHILDREN_INSERT.forEach { sql -> execSql(sql, copyArgs) }

        // Standalone tables: auto-increment PKs updated in place; composite PKs copied then deleted.
        STANDALONE_AUTO_INC_UPDATE.forEach { sql -> execSql(sql, copyArgs) }
        STANDALONE_COMPOSITE_STEPS.forEach { (insertSql, deleteSql) ->
            execSql(insertSql, copyArgs)
            execSql(deleteSql, deleteArgs)
        }

        // Exact prefix rewrite avoids SQLite LIKE wildcard interpretation on paths containing `_`/`%`.
        execSql(
            OFFLINE_DOWNLOADS_INSERT,
            arrayOf(newId, oldOfflinePrefix, oldOfflinePrefix, oldOfflinePrefix, newOfflinePrefix, oldOfflinePrefix, oldId),
        )
        execSql(OFFLINE_DOWNLOADS_DELETE, deleteArgs)

        // Delete old Level 0 parents last (cascades old children & fires FTS4 BEFORE DELETE triggers).
        LEVEL_0_PARENTS_DELETE.forEach { sql -> execSql(sql, deleteArgs) }
    }

    private val LEVEL_0_PARENTS_INSERT: List<String> = listOf(
        "INSERT OR IGNORE INTO albums (serverId, id, title, sortName, displayArtist, artistId, coverArtId, year, " +
            "genres, songCount, durationSec, playCount, isStarred, starredAtEpochMs, createdAtEpochMs, isCompilation, " +
            "discTitles, musicFolderId, copyright, recordLabel, catalogNumber, releaseVersion, originalReleaseDate, " +
            "musicBrainzId, sourcePayloadJson, releaseTypes, description, isExplicit) " +
            "SELECT ?, id, title, sortName, displayArtist, artistId, coverArtId, year, " +
            "genres, songCount, durationSec, playCount, isStarred, starredAtEpochMs, createdAtEpochMs, isCompilation, " +
            "discTitles, musicFolderId, copyright, recordLabel, catalogNumber, releaseVersion, originalReleaseDate, " +
            "musicBrainzId, sourcePayloadJson, releaseTypes, description, isExplicit FROM albums WHERE serverId = ?",
        "INSERT OR IGNORE INTO songs (serverId, id, title, albumId, albumTitle, displayArtist, artistId, " +
            "displayAlbumArtist, coverArtId, trackNumber, discNumber, year, durationMs, sizeBytes, suffix, contentType, " +
            "bitRateKbps, bitDepth, samplingRateHz, channelCount, playCount, isStarred, starredAtEpochMs, userRating, " +
            "path, musicFolderId, isExplicit, createdAtEpochMs, composers, relativeDirectoryPath, fileName, isHiRes, " +
            "recordLabel, catalogNumber, releaseVersion, originalReleaseDate, musicBrainzId, dynamicRangeDr, " +
            "dynamicRangeSource, cueFrameRate75Start, cueFrameRate75End, cuePregapFrames75, bpm, playedAtEpochMs, " +
            "sourcePayloadJson, rg_trackGainDb, rg_albumGainDb, rg_trackPeak, rg_albumPeak, rg_baseGainDb, rg_fallbackGainDb) " +
            "SELECT ?, id, title, albumId, albumTitle, displayArtist, artistId, " +
            "displayAlbumArtist, coverArtId, trackNumber, discNumber, year, durationMs, sizeBytes, suffix, contentType, " +
            "bitRateKbps, bitDepth, samplingRateHz, channelCount, playCount, isStarred, starredAtEpochMs, userRating, " +
            "path, musicFolderId, isExplicit, createdAtEpochMs, composers, relativeDirectoryPath, fileName, isHiRes, " +
            "recordLabel, catalogNumber, releaseVersion, originalReleaseDate, musicBrainzId, dynamicRangeDr, " +
            "dynamicRangeSource, cueFrameRate75Start, cueFrameRate75End, cuePregapFrames75, bpm, playedAtEpochMs, " +
            "sourcePayloadJson, rg_trackGainDb, rg_albumGainDb, rg_trackPeak, rg_albumPeak, rg_baseGainDb, rg_fallbackGainDb " +
            "FROM songs WHERE serverId = ?",
        "INSERT OR IGNORE INTO artists (serverId, id, name, sortName, albumCount, coverArtId, artistImageUrl, " +
            "isStarred, starredAtEpochMs, roles, sourcePayloadJson) " +
            "SELECT ?, id, name, sortName, albumCount, coverArtId, artistImageUrl, " +
            "isStarred, starredAtEpochMs, roles, sourcePayloadJson FROM artists WHERE serverId = ?",
        "INSERT OR IGNORE INTO playlists (serverId, id, name, comment, owner, isPublic, songCount, durationSec, " +
            "coverArtId, createdAtEpochMs, changedAtEpochMs, isSmart, isReadOnly, sourcePayloadJson) " +
            "SELECT ?, id, name, comment, owner, isPublic, songCount, durationSec, " +
            "coverArtId, createdAtEpochMs, changedAtEpochMs, isSmart, isReadOnly, sourcePayloadJson " +
            "FROM playlists WHERE serverId = ?",
    )

    private val LEVEL_1_CHILDREN_INSERT: List<String> = listOf(
        "INSERT OR IGNORE INTO album_artist_cross_ref (serverId, albumId, artistId, artistName, role, position) " +
            "SELECT ?, albumId, artistId, artistName, role, position FROM album_artist_cross_ref WHERE serverId = ?",
        "INSERT OR IGNORE INTO album_list_entries (serverId, listType, filterKey, albumId, sortOrder) " +
            "SELECT ?, listType, filterKey, albumId, sortOrder FROM album_list_entries WHERE serverId = ?",
        "INSERT OR IGNORE INTO song_artist_cross_ref (serverId, songId, artistId, artistName, role, position) " +
            "SELECT ?, songId, artistId, artistName, role, position FROM song_artist_cross_ref WHERE serverId = ?",
        "INSERT OR IGNORE INTO song_genre_cross_ref (serverId, songId, genreName, position) " +
            "SELECT ?, songId, genreName, position FROM song_genre_cross_ref WHERE serverId = ?",
        "INSERT OR IGNORE INTO playlist_song_cross_ref (serverId, playlistId, songId, position) " +
            "SELECT ?, playlistId, songId, position FROM playlist_song_cross_ref WHERE serverId = ?",
    )

    private val STANDALONE_AUTO_INC_UPDATE: List<String> = listOf(
        "UPDATE listening_history SET serverId = ? WHERE serverId = ?",
        "UPDATE pending_scrobbles SET serverId = ? WHERE serverId = ?",
        "UPDATE pending_star_mutations SET serverId = ? WHERE serverId = ?",
    )

    private val STANDALONE_COMPOSITE_STEPS: List<Pair<String, String>> = listOf(
        ("INSERT OR IGNORE INTO genres (serverId, name, songCount, albumCount) " +
            "SELECT ?, name, songCount, albumCount FROM genres WHERE serverId = ?") to
            "DELETE FROM genres WHERE serverId = ?",
        ("INSERT OR IGNORE INTO music_folders (serverId, id, name) " +
            "SELECT ?, id, name FROM music_folders WHERE serverId = ?") to
            "DELETE FROM music_folders WHERE serverId = ?",
        ("INSERT OR IGNORE INTO remote_keys (serverId, listType, filterKey, nextOffset, lastUpdatedEpochMs, endOfPaginationReached) " +
            "SELECT ?, listType, filterKey, nextOffset, lastUpdatedEpochMs, endOfPaginationReached FROM remote_keys WHERE serverId = ?") to
            "DELETE FROM remote_keys WHERE serverId = ?",
        ("INSERT OR IGNORE INTO song_lyrics_cache " +
            "(serverId, songId, source, language, displayTitle, displayArtist, offsetMs, " +
            "isSynced, rawPayload, cachedAtEpochMs, userOffsetMs, formatVersion) " +
            "SELECT ?, songId, source, language, displayTitle, displayArtist, offsetMs, " +
            "isSynced, rawPayload, cachedAtEpochMs, userOffsetMs, formatVersion FROM song_lyrics_cache WHERE serverId = ?") to
            "DELETE FROM song_lyrics_cache WHERE serverId = ?",
        ("INSERT OR IGNORE INTO song_lyrics_user_offsets (serverId, songId, userOffsetMs, updatedAtEpochMs) " +
            "SELECT ?, songId, userOffsetMs, updatedAtEpochMs FROM song_lyrics_user_offsets WHERE serverId = ?") to
            "DELETE FROM song_lyrics_user_offsets WHERE serverId = ?",
        ("INSERT OR IGNORE INTO playback_queue_state " +
            "(serverId, currentIndex, positionMs, repeatMode, isShuffleEnabled, " +
            "isAutoplayEnabled, sourceTitle, sourceType, sourceId, updatedAtEpochMs) " +
            "SELECT ?, currentIndex, positionMs, repeatMode, isShuffleEnabled, " +
            "isAutoplayEnabled, sourceTitle, sourceType, sourceId, updatedAtEpochMs FROM playback_queue_state WHERE serverId = ?") to
            "DELETE FROM playback_queue_state WHERE serverId = ?",
        ("INSERT OR IGNORE INTO playback_queue_items " +
            "(serverId, orderIndex, queueItemId, originalIndex, section, songId, addedAtEpochMs) " +
            "SELECT ?, orderIndex, queueItemId, originalIndex, section, songId, addedAtEpochMs FROM playback_queue_items WHERE serverId = ?") to
            "DELETE FROM playback_queue_items WHERE serverId = ?",
        ("INSERT OR IGNORE INTO cache_freshness_ledger " +
            "(serverId, folderScope, resourceKind, resourceId, variant, lastValidatedAtEpochMs, " +
            "lastAccessedAtEpochMs, lastAttemptAtEpochMs, retryNotBeforeEpochMs, completeness, " +
            "etag, approxBytes, generation) " +
            "SELECT ?, folderScope, resourceKind, resourceId, variant, lastValidatedAtEpochMs, " +
            "lastAccessedAtEpochMs, lastAttemptAtEpochMs, retryNotBeforeEpochMs, completeness, " +
            "etag, approxBytes, generation FROM cache_freshness_ledger WHERE serverId = ?") to
            "DELETE FROM cache_freshness_ledger WHERE serverId = ?",
        ("INSERT OR IGNORE INTO remote_track_probe_cache " +
            "(serverId, songId, sourceFingerprint, payloadJson, isSupported, " +
            "validatedAtEpochMs, lastAccessedAtEpochMs, approxBytes) " +
            "SELECT ?, songId, sourceFingerprint, payloadJson, isSupported, " +
            "validatedAtEpochMs, lastAccessedAtEpochMs, approxBytes FROM remote_track_probe_cache WHERE serverId = ?") to
            "DELETE FROM remote_track_probe_cache WHERE serverId = ?",
        ("INSERT OR IGNORE INTO local_root_snapshots " +
            "(serverId, rootId, uri, pendingReconnect, lastScannedAtEpochMs, configHash, revisionHash) " +
            "SELECT ?, rootId, uri, pendingReconnect, lastScannedAtEpochMs, configHash, revisionHash " +
            "FROM local_root_snapshots WHERE serverId = ?") to
            "DELETE FROM local_root_snapshots WHERE serverId = ?",
        ("INSERT OR IGNORE INTO local_root_entries " +
            "(serverId, rootId, kind, scanId, itemId, copyright) " +
            "SELECT ?, rootId, kind, scanId, itemId, copyright FROM local_root_entries WHERE serverId = ?") to
            "DELETE FROM local_root_entries WHERE serverId = ?",
        ("INSERT OR IGNORE INTO local_folder_nodes " +
            "(serverId, rootId, relativePath, parentPath, name, songCount, subfolderCount, coverSongId, updatedAtEpochMs) " +
            "SELECT ?, rootId, relativePath, parentPath, name, songCount, subfolderCount, coverSongId, updatedAtEpochMs " +
            "FROM local_folder_nodes WHERE serverId = ?") to
            "DELETE FROM local_folder_nodes WHERE serverId = ?",
        ("INSERT OR IGNORE INTO local_scan_audio_cache " +
            "(serverId, rootId, uriString, sizeBytes, lastModifiedMs, encodingMarker, parserVersion, metadataJson, updatedAtMs) " +
            "SELECT ?, rootId, uriString, sizeBytes, lastModifiedMs, encodingMarker, parserVersion, metadataJson, updatedAtMs " +
            "FROM local_scan_audio_cache WHERE serverId = ?") to
            "DELETE FROM local_scan_audio_cache WHERE serverId = ?",
        ("INSERT OR IGNORE INTO local_scan_sidecar_cache " +
            "(serverId, rootId, uriString, sizeBytes, lastModifiedMs, kind, parserVersion, payloadJson, updatedAtMs) " +
            "SELECT ?, rootId, uriString, sizeBytes, lastModifiedMs, kind, parserVersion, payloadJson, updatedAtMs " +
            "FROM local_scan_sidecar_cache WHERE serverId = ?") to
            "DELETE FROM local_scan_sidecar_cache WHERE serverId = ?",
        ("INSERT OR IGNORE INTO local_scan_lyrics_cache " +
            "(serverId, rootId, songId, sourceKind, stampKey, sidecarUri, updatedAtMs) " +
            "SELECT ?, rootId, songId, sourceKind, stampKey, sidecarUri, updatedAtMs " +
            "FROM local_scan_lyrics_cache WHERE serverId = ?") to
            "DELETE FROM local_scan_lyrics_cache WHERE serverId = ?",
    )

    private val OFFLINE_DOWNLOADS_INSERT: String =
        """
        INSERT OR IGNORE INTO offline_downloads (
            serverId, songId, localFilePath, format, maxBitRateKbps, status, bytesDownloaded,
            totalBytes, albumId, playlistId, createdAtEpochMs, completedAtEpochMs, errorMessage
        )
        SELECT
            ?, songId,
            CASE
                WHEN ? != '' AND substr(localFilePath, 1, length(?)) = ?
                THEN ? || substr(localFilePath, length(?) + 1)
                ELSE localFilePath
            END,
            format, maxBitRateKbps, status, bytesDownloaded,
            totalBytes, albumId, playlistId, createdAtEpochMs, completedAtEpochMs, errorMessage
        FROM offline_downloads WHERE serverId = ?
        """.trimIndent()

    private const val OFFLINE_DOWNLOADS_DELETE: String =
        "DELETE FROM offline_downloads WHERE serverId = ?"

    private val LEVEL_0_PARENTS_DELETE: List<String> = listOf(
        "DELETE FROM playlists WHERE serverId = ?",
        "DELETE FROM songs WHERE serverId = ?",
        "DELETE FROM albums WHERE serverId = ?",
        "DELETE FROM artists WHERE serverId = ?",
    )
}
