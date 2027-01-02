package com.amplayer.navidrome.core.database.migration

import androidx.sqlite.db.SupportSQLiteDatabase
import com.amplayer.navidrome.core.database.dao.SourceMigrationLedgerDao
import com.amplayer.navidrome.core.database.entity.SourceMigrationLedgerEntity
import com.amplayer.navidrome.core.model.ServerId
import java.io.File
import java.lang.reflect.Proxy
import java.sql.Connection
import java.sql.DriverManager
import java.sql.Types
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * JVM SQLite-JDBC verification for:
 * - Room v15 -> v16 (`source_migration_ledger` + unique index on `newServerId`),
 * - full v1 -> v16 migration chain parity against exported `16.json`,
 * - [SourceServerIdRemapper] atomic topological SQL across all 32 non-FTS tables, all 3 FTS4
 *   virtual tables, offline download path prefix rewrite, idempotency, and crash recovery.
 */
class Migration15To16AndRemapperTest {

    @Test
    fun `migration 15 to 16 preserves v15 data and creates source_migration_ledger matching 16 json`() {
        DriverManager.getConnection("jdbc:sqlite::memory:").use { connection ->
            val v15 = loadSchemaJson(15)
            val v16 = loadSchemaJson(16)
            connection.execute("PRAGMA foreign_keys = ON")
            connection.installSchema(v15)

            connection.execute(
                """
                INSERT INTO artists (serverId, id, name, albumCount, isStarred, roles, sourcePayloadJson)
                VALUES ('srv-v15', 'art-1', 'Kraftwerk', 2, 1, '["artist"]', '{}')
                """.trimIndent(),
            )
            connection.execute(
                """
                INSERT INTO albums (
                    serverId, id, title, displayArtist, artistId, genres, songCount, durationSec,
                    playCount, isStarred, isCompilation, discTitles, releaseTypes
                ) VALUES (
                    'srv-v15', 'alb-1', 'Autobahn', 'Kraftwerk', 'art-1', '["Electronic"]',
                    5, 2500, 10, 1, 0, '{}', '["album"]'
                )
                """.trimIndent(),
            )

            DatabaseMigrations.MIGRATION_15_16.migrate(connection.asSupportSqliteDatabase())

            val expectedLedger = tableEntity(v16, "source_migration_ledger")
            assertEquals(expectedColumnsFor(expectedLedger), connection.tableColumns("source_migration_ledger"))
            assertEquals(expectedIndexNamesFor(expectedLedger), connection.tableIndexNames("source_migration_ledger"))

            // Unique index on newServerId must reject duplicate target server IDs.
            connection.execute(
                """
                INSERT INTO source_migration_ledger
                    (oldServerId, newServerId, status, startedAtEpochMs, completedAtEpochMs, offlineFilesRelocated, errorMessage)
                VALUES ('old-1', 'plugin:weilox.navidrome@home', 'COMPLETED', 1000, 2000, 1, NULL)
                """.trimIndent(),
            )
            try {
                connection.execute(
                    """
                    INSERT INTO source_migration_ledger
                        (oldServerId, newServerId, status, startedAtEpochMs, completedAtEpochMs, offlineFilesRelocated, errorMessage)
                    VALUES ('old-2', 'plugin:weilox.navidrome@home', 'PENDING', 3000, NULL, 0, NULL)
                    """.trimIndent(),
                )
                fail("Expected UNIQUE constraint failure on source_migration_ledger.newServerId")
            } catch (_: Exception) {
                // Expected unique index enforcement.
            }

            assertEquals(1, connection.countQuery("SELECT COUNT(*) FROM albums WHERE serverId = 'srv-v15'"))
            assertTrue(connection.metadata("PRAGMA foreign_key_check").isEmpty())
        }
    }

    @Test
    fun `full migration chain v1 through v17 matches every non-FTS table in exported 17 json`() {
        DriverManager.getConnection("jdbc:sqlite::memory:").use { connection ->
            val v1 = loadSchemaJson(1)
            val v17 = loadSchemaJson(17)
            connection.execute("PRAGMA foreign_keys = ON")
            connection.installSchema(v1)
            connection.execute(
                """
                INSERT INTO albums (
                    serverId, id, title, displayArtist, genres, songCount, durationSec,
                    playCount, isStarred, isCompilation, discTitles
                ) VALUES (
                    'srv-chain', 'alb-v1', 'Trans-Europe Express', 'Kraftwerk', '["Electronic"]',
                    8, 2600, 3, 0, 0, '{}'
                )
                """.trimIndent(),
            )

            val dbProxy = connection.asSupportSqliteDatabase()
            DatabaseMigrations.ALL.filter { it.endVersion <= 17 }.forEach { migration -> migration.migrate(dbProxy) }

            val v17Entities = v17.getValue("database").jsonObject.getValue("entities").jsonArray
            for (elem in v17Entities) {
                val entityObj = elem.jsonObject
                if (entityObj.containsKey("ftsVersion")) continue
                val tableName = entityObj.getValue("tableName").jsonPrimitive.content
                assertEquals(
                    "Column mismatch on $tableName after v1->v17",
                    expectedColumnsFor(entityObj),
                    connection.tableColumns(tableName),
                )
                assertEquals(
                    "Indices mismatch on $tableName after v1->v17",
                    expectedIndexNamesFor(entityObj),
                    connection.tableIndexNames(tableName),
                )
            }
            assertEquals(1, connection.countQuery("SELECT COUNT(*) FROM albums WHERE id = 'alb-v1'"))
            assertTrue(connection.metadata("PRAGMA foreign_key_check").isEmpty())
        }
    }

    @Test
    fun `SourceServerIdRemapper atomically remaps all 22 remote tables and 3 FTS4 tables, rewrites offline prefix, preserves local and sibling servers, and supports DB_REMAPPED crash recovery`() = runTest {
        DriverManager.getConnection("jdbc:sqlite::memory:").use { connection ->
            val v19 = loadSchemaJson(19)
            connection.execute("PRAGMA foreign_keys = ON")
            connection.installSchema(v19)

            val oldId = ServerId("legacy-uuid-home")
            val newId = ServerId("plugin:weilox.navidrome@home")
            val siblingId = ServerId("legacy-uuid-other")
            val localId = ServerId("local:music")

            val oldOfflineDir = "/data/user/0/com.amplayer/files/offline_downloads/.by-id/oldhash"
            val newOfflineDir = "/data/user/0/com.amplayer/files/offline_downloads/.by-id/newhash"

            // Seed ALL 29 remote/shared tables for oldId + siblingId, plus 3 local-only tables for localId.
            connection.seedAllRemoteTables(oldId.value, oldOfflineDir)
            connection.seedAllRemoteTables(siblingId.value, "/data/user/0/com.amplayer/files/offline_downloads/.by-id/otherhash")
            connection.seedLocalOnlyTables(localId.value)

            // Also seed a second offline download under oldId whose path does NOT match oldOfflineDir
            // (and contains `_` characters to prove no SQLite LIKE wildcard confusion).
            connection.execute(
                """
                INSERT INTO offline_downloads (
                    serverId, songId, localFilePath, format, maxBitRateKbps, status, bytesDownloaded,
                    totalBytes, albumId, playlistId, createdAtEpochMs, completedAtEpochMs, errorMessage
                ) VALUES (
                    '${oldId.value}', 'song-unmatched', '/data/user/0/com.amplayer/files/offline_downloads/.by-id/oldhash_extra/track.flac',
                    'raw', 0, 'COMPLETED', 100, 100, 'alb-1', NULL, 100, 200, NULL
                )
                """.trimIndent(),
            )

            // Confirm pre-remap FTS4 queries find oldId rows.
            assertEquals(1, connection.countQuery("SELECT COUNT(*) FROM albums_fts JOIN albums ON albums.rowid = albums_fts.rowid WHERE albums.serverId = '${oldId.value}' AND albums_fts MATCH 'Neon'"))
            assertEquals(1, connection.countQuery("SELECT COUNT(*) FROM songs_fts JOIN songs ON songs.rowid = songs_fts.rowid WHERE songs.serverId = '${oldId.value}' AND songs_fts MATCH 'Starlight'"))
            assertEquals(1, connection.countQuery("SELECT COUNT(*) FROM artists_fts JOIN artists ON artists.rowid = artists_fts.rowid WHERE artists.serverId = '${oldId.value}' AND artists_fts MATCH 'Synthwave'"))

            val ledgerDao = JdbcSourceMigrationLedgerDao(connection)
            val remapper = SourceServerIdRemapper(
                ledgerDao = ledgerDao,
                runInTransaction = { block ->
                    connection.autoCommit = false
                    try {
                        block()
                        connection.commit()
                    } catch (t: Throwable) {
                        connection.rollback()
                        throw t
                    } finally {
                        connection.autoCommit = true
                    }
                },
                execSql = { sql, args -> connection.execParameterized(sql, args) },
            )

            val firstOutcome = remapper.remapServerIdInDatabase(
                oldServerId = oldId,
                newServerId = newId,
                oldOfflineDirPrefix = oldOfflineDir,
                newOfflineDirPrefix = newOfflineDir,
                startedAtEpochMs = 10_000L,
            )
            assertEquals(RemapDatabaseOutcome.DB_REMAPPED, firstOutcome)

            // Foreign keys must be 100% clean.
            assertTrue(
                "Unexpected foreign_key_check violations: ${connection.metadata("PRAGMA foreign_key_check")}",
                connection.metadata("PRAGMA foreign_key_check").isEmpty(),
            )

            // Every single one of the 29 remote/shared tables must have 0 rows for oldId and >= 1 row for newId & siblingId.
            for (table in REMOTE_AND_SHARED_TABLES) {
                assertEquals("Expected 0 rows left for oldId in $table", 0, connection.countQuery("SELECT COUNT(*) FROM $table WHERE serverId = '${oldId.value}'"))
                val expectedNewCount = if (table == "offline_downloads") 2 else 1
                assertEquals("Expected $expectedNewCount row(s) for newId in $table", expectedNewCount, connection.countQuery("SELECT COUNT(*) FROM $table WHERE serverId = '${newId.value}'"))
                assertEquals("Expected sibling row intact in $table", 1, connection.countQuery("SELECT COUNT(*) FROM $table WHERE serverId = '${siblingId.value}'"))
            }

            // Local-only tables must remain completely untouched.
            assertEquals(1, connection.countQuery("SELECT COUNT(*) FROM local_root_snapshots WHERE serverId = '${localId.value}'"))
            assertEquals(1, connection.countQuery("SELECT COUNT(*) FROM local_root_entries WHERE serverId = '${localId.value}'"))
            assertEquals(1, connection.countQuery("SELECT COUNT(*) FROM local_folder_nodes WHERE serverId = '${localId.value}'"))
            assertEquals(1, connection.countQuery("SELECT COUNT(*) FROM local_scan_audio_cache WHERE serverId = '${localId.value}'"))
            assertEquals(1, connection.countQuery("SELECT COUNT(*) FROM local_scan_sidecar_cache WHERE serverId = '${localId.value}'"))
            assertEquals(1, connection.countQuery("SELECT COUNT(*) FROM local_scan_lyrics_cache WHERE serverId = '${localId.value}'"))

            // Verify v19 albums.description and albums.isExplicit survived server ID remapping.
            assertEquals(
                "Expanded liner notes",
                connection.singleString("SELECT description FROM albums WHERE serverId = '${newId.value}' AND id = 'alb-1'"),
            )
            assertEquals(
                1,
                connection.countQuery("SELECT COUNT(*) FROM albums WHERE serverId = '${newId.value}' AND id = 'alb-1' AND isExplicit = 1"),
            )

            // Verify offline_downloads prefix rewrite: exact directory match rewritten; sibling `_extra` untouched!
            val rewrittenPath = connection.singleString(
                "SELECT localFilePath FROM offline_downloads WHERE serverId = '${newId.value}' AND songId = 'song-1'",
            )
            assertEquals("$newOfflineDir/song-1.flac", rewrittenPath)
            val unmatchedPath = connection.singleString(
                "SELECT localFilePath FROM offline_downloads WHERE serverId = '${newId.value}' AND songId = 'song-unmatched'",
            )
            assertEquals("/data/user/0/com.amplayer/files/offline_downloads/.by-id/oldhash_extra/track.flac", unmatchedPath)

            // Verify all 3 FTS4 virtual tables are synced to newId and return 0 stale matches for oldId!
            assertEquals(1, connection.countQuery("SELECT COUNT(*) FROM albums_fts JOIN albums ON albums.rowid = albums_fts.rowid WHERE albums.serverId = '${newId.value}' AND albums_fts MATCH 'Neon'"))
            assertEquals(0, connection.countQuery("SELECT COUNT(*) FROM albums_fts JOIN albums ON albums.rowid = albums_fts.rowid WHERE albums.serverId = '${oldId.value}' AND albums_fts MATCH 'Neon'"))
            assertEquals(1, connection.countQuery("SELECT COUNT(*) FROM songs_fts JOIN songs ON songs.rowid = songs_fts.rowid WHERE songs.serverId = '${newId.value}' AND songs_fts MATCH 'Starlight'"))
            assertEquals(0, connection.countQuery("SELECT COUNT(*) FROM songs_fts JOIN songs ON songs.rowid = songs_fts.rowid WHERE songs.serverId = '${oldId.value}' AND songs_fts MATCH 'Starlight'"))
            assertEquals(1, connection.countQuery("SELECT COUNT(*) FROM artists_fts JOIN artists ON artists.rowid = artists_fts.rowid WHERE artists.serverId = '${newId.value}' AND artists_fts MATCH 'Synthwave'"))
            assertEquals(0, connection.countQuery("SELECT COUNT(*) FROM artists_fts JOIN artists ON artists.rowid = artists_fts.rowid WHERE artists.serverId = '${oldId.value}' AND artists_fts MATCH 'Synthwave'"))

            // Verify DB_REMAPPED crash-recovery ledger state & idempotency.
            val pending = remapper.listPendingOfflineRelocations()
            assertEquals(1, pending.size)
            assertEquals(oldId.value, pending.single().oldServerId)
            assertEquals(newId.value, pending.single().newServerId)
            assertEquals(SourceMigrationLedgerEntity.STATUS_DB_REMAPPED, pending.single().status)
            assertFalse(pending.single().offlineFilesRelocated)
            assertNull(pending.single().completedAtEpochMs)

            // Second call before offline files finish relocating returns ALREADY_DB_REMAPPED cleanly.
            assertEquals(
                RemapDatabaseOutcome.ALREADY_DB_REMAPPED,
                remapper.remapServerIdInDatabase(oldId, newId, oldOfflineDir, newOfflineDir),
            )

            // Complete offline relocation -> COMPLETED; listPendingOfflineRelocations becomes empty.
            remapper.markOfflineFilesRelocated(oldId, completedAtEpochMs = 20_000L)
            assertTrue(remapper.listPendingOfflineRelocations().isEmpty())
            val completedRow = requireNotNull(ledgerDao.getByOldServerId(oldId.value))
            assertEquals(SourceMigrationLedgerEntity.STATUS_COMPLETED, completedRow.status)
            assertTrue(completedRow.offlineFilesRelocated)
            assertEquals(20_000L, completedRow.completedAtEpochMs)

            // Idempotent rerun after COMPLETED returns ALREADY_COMPLETED.
            assertEquals(
                RemapDatabaseOutcome.ALREADY_COMPLETED,
                remapper.remapServerIdInDatabase(oldId, newId, oldOfflineDir, newOfflineDir),
            )

            // Conflicting mappings must fail fast.
            try {
                remapper.remapServerIdInDatabase(oldId, ServerId("plugin:weilox.navidrome@other"))
                fail("Expected conflict when oldId remapped to different newId")
            } catch (_: IllegalStateException) {
                // Expected.
            }
            try {
                remapper.remapServerIdInDatabase(ServerId("legacy-uuid-brand-new"), newId)
                fail("Expected conflict when different oldId targets already-migrated newId")
            } catch (_: IllegalStateException) {
                // Expected.
            }

            // Failed migration can be recorded and retried cleanly.
            val retryOld = ServerId("legacy-retry")
            val retryNew = ServerId("plugin:weilox.navidrome@retry")
            ledgerDao.upsert(
                SourceMigrationLedgerEntity(
                    oldServerId = retryOld.value,
                    newServerId = retryNew.value,
                    status = SourceMigrationLedgerEntity.STATUS_PENDING,
                    startedAtEpochMs = 30_000L,
                ),
            )
            remapper.markMigrationFailed(retryOld, "transient IO error")
            assertEquals(SourceMigrationLedgerEntity.STATUS_FAILED, ledgerDao.getByOldServerId(retryOld.value)?.status)
            assertEquals("transient IO error", ledgerDao.getByOldServerId(retryOld.value)?.errorMessage)
            assertEquals(
                RemapDatabaseOutcome.DB_REMAPPED,
                remapper.remapServerIdInDatabase(retryOld, retryNew, startedAtEpochMs = 31_000L),
            )
            assertEquals(SourceMigrationLedgerEntity.STATUS_DB_REMAPPED, ledgerDao.getByOldServerId(retryOld.value)?.status)
            assertNull(ledgerDao.getByOldServerId(retryOld.value)?.errorMessage)
        }
    }

    @Test
    fun `SourceServerIdRemapper also remaps local_root_snapshots with hashes and all 3 local_scan cache tables`() = runTest {
        DriverManager.getConnection("jdbc:sqlite::memory:").use { connection ->
            val v19 = loadSchemaJson(19)
            connection.execute("PRAGMA foreign_keys = ON")
            connection.installSchema(v19)

            val oldLocal = ServerId("local:legacy")
            val newLocal = ServerId("local:migrated")
            connection.seedLocalOnlyTables(oldLocal.value)

            val ledgerDao = JdbcSourceMigrationLedgerDao(connection)
            val remapper = SourceServerIdRemapper(
                ledgerDao = ledgerDao,
                runInTransaction = { block ->
                    connection.autoCommit = false
                    try {
                        block()
                        connection.commit()
                    } catch (t: Throwable) {
                        connection.rollback()
                        throw t
                    } finally {
                        connection.autoCommit = true
                    }
                },
                execSql = { sql, args -> connection.execParameterized(sql, args) },
            )

            assertEquals(
                RemapDatabaseOutcome.DB_REMAPPED,
                remapper.remapServerIdInDatabase(oldLocal, newLocal, startedAtEpochMs = 50_000L),
            )
            for (table in listOf(
                "local_root_snapshots",
                "local_root_entries",
                "local_folder_nodes",
                "local_scan_audio_cache",
                "local_scan_sidecar_cache",
                "local_scan_lyrics_cache",
            )) {
                assertEquals("Old rows should be removed from $table", 0, connection.countQuery("SELECT COUNT(*) FROM $table WHERE serverId = '${oldLocal.value}'"))
                assertEquals("New rows should exist in $table", 1, connection.countQuery("SELECT COUNT(*) FROM $table WHERE serverId = '${newLocal.value}'"))
            }
            assertEquals("cfg-hash", connection.singleString("SELECT configHash FROM local_root_snapshots WHERE serverId = '${newLocal.value}'"))
            assertEquals("rev-hash", connection.singleString("SELECT revisionHash FROM local_root_snapshots WHERE serverId = '${newLocal.value}'"))
            assertTrue(connection.metadata("PRAGMA foreign_key_check").isEmpty())
        }
    }

    private fun Connection.seedAllRemoteTables(srv: String, offlineDir: String) {
        // Level 0 parents (5)
        execute(
            """
            INSERT INTO artists (serverId, id, name, sortName, albumCount, coverArtId, artistImageUrl, isStarred, starredAtEpochMs, roles, sourcePayloadJson)
            VALUES ('$srv', 'art-1', 'Synthwave Hero', 'Hero, Synthwave', 1, 'cov-ar', NULL, 1, 100, '["artist"]', '{}')
            """.trimIndent(),
        )
        execute(
            """
            INSERT INTO albums (
                serverId, id, title, sortName, displayArtist, artistId, coverArtId, year, genres, songCount,
                durationSec, playCount, isStarred, starredAtEpochMs, createdAtEpochMs, isCompilation, discTitles,
                musicFolderId, copyright, recordLabel, catalogNumber, releaseVersion, originalReleaseDate,
                musicBrainzId, sourcePayloadJson, releaseTypes, description, isExplicit
            ) VALUES (
                '$srv', 'alb-1', 'Neon Horizon', 'Horizon, Neon', 'Synthwave Hero', 'art-1', 'cov-al', 2024,
                '["Synthwave"]', 1, 240, 7, 1, 100, 50, 0, '{}', 'mf-1', '(C) 2024', 'Label', 'CAT-1',
                'Deluxe', '2024-01-01', 'mb-al', '{}', '["album"]', 'Expanded liner notes', 1
            )
            """.trimIndent(),
        )
        execute(
            """
            INSERT INTO songs (
                serverId, id, title, albumId, albumTitle, displayArtist, artistId, displayAlbumArtist, coverArtId,
                trackNumber, discNumber, year, durationMs, sizeBytes, suffix, contentType, bitRateKbps, bitDepth,
                samplingRateHz, channelCount, playCount, isStarred, starredAtEpochMs, userRating, path, musicFolderId,
                isExplicit, createdAtEpochMs, composers, relativeDirectoryPath, fileName, isHiRes, recordLabel,
                catalogNumber, releaseVersion, originalReleaseDate, musicBrainzId, dynamicRangeDr, dynamicRangeSource,
                cueFrameRate75Start, cueFrameRate75End, cuePregapFrames75, bpm, playedAtEpochMs, sourcePayloadJson,
                rg_trackGainDb, rg_albumGainDb, rg_trackPeak, rg_albumPeak, rg_baseGainDb, rg_fallbackGainDb
            ) VALUES (
                '$srv', 'song-1', 'Starlight Drive', 'alb-1', 'Neon Horizon', 'Synthwave Hero', 'art-1',
                'Synthwave Hero', 'cov-s', 1, 1, 2024, 240000, 10000000, 'flac', 'audio/flac', 900, 24,
                96000, 2, 12, 1, 100, 5, 'music/01.flac', 'mf-1', 0, 50, '[]', 'music', '01.flac', 1,
                'Label', 'CAT-1', 'Deluxe', '2024-01-01', 'mb-s', 10.5, 'TAG', NULL, NULL, NULL, 120, 999,
                '{}', -5.0, -5.2, 0.9, 0.95, -4.0, -3.0
            )
            """.trimIndent(),
        )
        execute(
            """
            INSERT INTO playlists (
                serverId, id, name, comment, owner, isPublic, songCount, durationSec, coverArtId,
                createdAtEpochMs, changedAtEpochMs, isSmart, isReadOnly, sourcePayloadJson
            ) VALUES (
                '$srv', 'pl-1', 'Night Drive', 'comment', 'alice', 0, 1, 240, 'cov-pl', 100, 200, 0, 0, '{}'
            )
            """.trimIndent(),
        )

        // Level 1 FK children (5)
        execute("INSERT INTO album_artist_cross_ref VALUES ('$srv', 'alb-1', 'art-1', 'Synthwave Hero', 'ALBUM_ARTIST', 0)")
        execute("INSERT INTO album_list_entries VALUES ('$srv', 'NEWEST', '', 'alb-1', 0)")
        execute("INSERT INTO song_artist_cross_ref VALUES ('$srv', 'song-1', 'art-1', 'Synthwave Hero', 'ARTIST', 0)")
        execute("INSERT INTO song_genre_cross_ref VALUES ('$srv', 'song-1', 'Synthwave', 0)")
        execute("INSERT INTO playlist_song_cross_ref VALUES ('$srv', 'pl-1', 'song-1', 0)")

        // Standalone autoinc (3)
        execute("INSERT INTO listening_history (serverId, songId, playedAtEpochMs, durationPlayedMs) VALUES ('$srv', 'song-1', 1000, 240000)")
        execute("INSERT INTO pending_scrobbles (serverId, songId, playedAtEpochMs, retryCount) VALUES ('$srv', 'song-1', 1000, 0)")
        execute("INSERT INTO pending_star_mutations (serverId, targetType, targetId, isStarred, createdAtEpochMs) VALUES ('$srv', 'SONG', 'song-1', 1, 1000)")

        // Standalone composite (10)
        execute("INSERT INTO genres VALUES ('$srv', 'Synthwave', 1, 1)")
        execute("INSERT INTO music_folders VALUES ('$srv', 'mf-1', 'Main')")
        execute("INSERT INTO remote_keys VALUES ('$srv', 'NEWEST', '', 20, 1000, 0)")
        execute("INSERT INTO song_lyrics_cache VALUES ('$srv', 'song-1', 'EMBEDDED', 'en', 'Starlight Drive', 'Synthwave Hero', 0, 1, '[00:00.00]Hi', 1000, 0, 1)")
        execute("INSERT INTO song_lyrics_user_offsets VALUES ('$srv', 'song-1', 150, 1000)")
        execute("INSERT INTO playback_queue_state VALUES ('$srv', 0, 5000, 'OFF', 0, 0, 'Album', 'ALBUM', 'alb-1', 1000)")
        execute("INSERT INTO playback_queue_items VALUES ('$srv', 0, 'qi-1', 0, 'MAIN', 'song-1', 1000)")
        execute("INSERT INTO offline_downloads VALUES ('$srv', 'song-1', '$offlineDir/song-1.flac', 'raw', 0, 'COMPLETED', 1000, 1000, 'alb-1', NULL, 100, 200, NULL)")
        execute("INSERT INTO cache_freshness_ledger VALUES ('$srv', '', 'ALBUM_DETAIL', 'alb-1', '', 1000, 1000, 1000, 0, 'FULL', NULL, 512, 1)")
        execute("INSERT INTO remote_track_probe_cache VALUES ('$srv', 'song-1', 'fp-1', '{}', 1, 1000, 1000, 128)")
    }

    private fun Connection.seedLocalOnlyTables(localSrv: String) {
        execute("INSERT INTO local_root_snapshots (serverId, rootId, uri, pendingReconnect, lastScannedAtEpochMs, configHash, revisionHash) VALUES ('$localSrv', 'root-1', 'tree://music', 0, 1000, 'cfg-hash', 'rev-hash')")
        execute("INSERT INTO local_root_entries (serverId, rootId, kind, scanId, itemId, copyright) VALUES ('$localSrv', 'root-1', 'SONG', 'scan-1', 'song-local-1', NULL)")
        execute("INSERT INTO local_folder_nodes (serverId, rootId, relativePath, parentPath, name, songCount, subfolderCount, coverSongId, updatedAtEpochMs) VALUES ('$localSrv', 'root-1', 'sub', '', 'sub', 1, 0, 'song-local-1', 1000)")
        execute("INSERT INTO local_scan_audio_cache (serverId, rootId, uriString, sizeBytes, lastModifiedMs, encodingMarker, parserVersion, metadataJson, updatedAtMs) VALUES ('$localSrv', 'root-1', 'file:///music/01.flac', 4096, 1000, 'utf8', 1, '{}', 1000)")
        execute("INSERT INTO local_scan_sidecar_cache (serverId, rootId, uriString, sizeBytes, lastModifiedMs, kind, parserVersion, payloadJson, updatedAtMs) VALUES ('$localSrv', 'root-1', 'file:///music/disc.cue', 512, 1000, 'cue', 1, '{}', 1000)")
        execute("INSERT INTO local_scan_lyrics_cache (serverId, rootId, songId, sourceKind, stampKey, sidecarUri, updatedAtMs) VALUES ('$localSrv', 'root-1', 'song-local-1', 'SIDECAR', 'st-1', 'file:///music/01.lrc', 1000)")
    }

    private inner class JdbcSourceMigrationLedgerDao(
        private val connection: Connection,
    ) : SourceMigrationLedgerDao {
        override suspend fun getByOldServerId(oldServerId: String): SourceMigrationLedgerEntity? =
            queryList("SELECT * FROM source_migration_ledger WHERE oldServerId = ?", listOf(oldServerId)).singleOrNull()

        override suspend fun getByNewServerId(newServerId: String): SourceMigrationLedgerEntity? =
            queryList("SELECT * FROM source_migration_ledger WHERE newServerId = ?", listOf(newServerId)).singleOrNull()

        override suspend fun listAll(): List<SourceMigrationLedgerEntity> =
            queryList("SELECT * FROM source_migration_ledger ORDER BY startedAtEpochMs ASC", emptyList())

        override suspend fun listByStatus(status: String): List<SourceMigrationLedgerEntity> =
            queryList("SELECT * FROM source_migration_ledger WHERE status = ? ORDER BY startedAtEpochMs ASC", listOf(status))

        override suspend fun upsert(entry: SourceMigrationLedgerEntity) {
            connection.execParameterized(
                """
                INSERT OR REPLACE INTO source_migration_ledger
                    (oldServerId, newServerId, status, startedAtEpochMs, completedAtEpochMs, offlineFilesRelocated, errorMessage)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """.trimIndent(),
                arrayOf(
                    entry.oldServerId,
                    entry.newServerId,
                    entry.status,
                    entry.startedAtEpochMs,
                    entry.completedAtEpochMs,
                    if (entry.offlineFilesRelocated) 1 else 0,
                    entry.errorMessage,
                ),
            )
        }

        override suspend fun markDbRemapped(oldServerId: String) {
            connection.execParameterized(
                "UPDATE source_migration_ledger SET status = 'DB_REMAPPED', errorMessage = NULL WHERE oldServerId = ?",
                arrayOf(oldServerId),
            )
        }

        override suspend fun markCompleted(oldServerId: String, completedAtEpochMs: Long) {
            connection.execParameterized(
                "UPDATE source_migration_ledger SET status = 'COMPLETED', completedAtEpochMs = ?, offlineFilesRelocated = 1, errorMessage = NULL WHERE oldServerId = ?",
                arrayOf(completedAtEpochMs, oldServerId),
            )
        }

        override suspend fun markFailed(oldServerId: String, errorMessage: String) {
            connection.execParameterized(
                "UPDATE source_migration_ledger SET status = 'FAILED', errorMessage = ? WHERE oldServerId = ?",
                arrayOf(errorMessage, oldServerId),
            )
        }

        private fun queryList(sql: String, args: List<Any?>): List<SourceMigrationLedgerEntity> =
            connection.prepareStatement(sql).use { ps ->
                args.forEachIndexed { i, arg -> ps.setObject(i + 1, arg) }
                ps.executeQuery().use { rs ->
                    buildList {
                        while (rs.next()) {
                            val completed = rs.getObject("completedAtEpochMs")?.let { (it as Number).toLong() }
                            add(
                                SourceMigrationLedgerEntity(
                                    oldServerId = rs.getString("oldServerId"),
                                    newServerId = rs.getString("newServerId"),
                                    status = rs.getString("status"),
                                    startedAtEpochMs = rs.getLong("startedAtEpochMs"),
                                    completedAtEpochMs = completed,
                                    offlineFilesRelocated = rs.getInt("offlineFilesRelocated") != 0,
                                    errorMessage = rs.getString("errorMessage"),
                                ),
                            )
                        }
                    }
                }
            }
    }

    private fun Connection.execParameterized(sql: String, args: Array<Any?>) {
        prepareStatement(sql).use { ps ->
            args.forEachIndexed { idx, value ->
                when (value) {
                    null -> ps.setNull(idx + 1, Types.NULL)
                    is String -> ps.setString(idx + 1, value)
                    is Int -> ps.setInt(idx + 1, value)
                    is Long -> ps.setLong(idx + 1, value)
                    is Boolean -> ps.setInt(idx + 1, if (value) 1 else 0)
                    else -> ps.setObject(idx + 1, value)
                }
            }
            ps.executeUpdate()
        }
    }

    private fun Connection.installSchema(schema: JsonObject) {
        val db = schema.getValue("database").jsonObject
        for (item in db.getValue("entities").jsonArray) {
            val entity = item.jsonObject
            val table = entity.getValue("tableName").jsonPrimitive.content
            execute(entity.getValue("createSql").jsonPrimitive.content.replace("\${TABLE_NAME}", table))
            for (index in entity["indices"]?.jsonArray.orEmpty()) {
                execute(index.jsonObject.getValue("createSql").jsonPrimitive.content.replace("\${TABLE_NAME}", table))
            }
            for (trigger in entity["contentSyncTriggers"]?.jsonArray.orEmpty()) {
                execute(trigger.jsonPrimitive.content)
            }
        }
        for (query in db.getValue("setupQueries").jsonArray) {
            execute(query.jsonPrimitive.content)
        }
    }

    private fun Connection.countQuery(sql: String): Int = metadata(sql).single().single().toInt()

    private fun Connection.singleString(sql: String): String = metadata(sql).single().single()

    private fun Connection.metadata(sql: String): List<List<String>> = createStatement().use { stmt ->
        stmt.executeQuery(sql).use { rs ->
            buildList {
                val columns = rs.metaData.columnCount
                while (rs.next()) add((1..columns).map { rs.getString(it).orEmpty() })
            }
        }
    }

    private fun Connection.tableColumns(tableName: String): Map<String, Pair<String, Boolean>> {
        val columns = LinkedHashMap<String, Pair<String, Boolean>>()
        createStatement().use { stmt ->
            stmt.executeQuery("PRAGMA table_info('$tableName')").use { rs ->
                while (rs.next()) {
                    columns[rs.getString("name")] = rs.getString("type") to (rs.getInt("notnull") == 1)
                }
            }
        }
        return columns
    }

    private fun Connection.tableIndexNames(tableName: String): Set<String> {
        val names = LinkedHashSet<String>()
        createStatement().use { stmt ->
            stmt.executeQuery("PRAGMA index_list('$tableName')").use { rs ->
                while (rs.next()) {
                    val name = rs.getString("name")
                    if (!name.startsWith("sqlite_autoindex_")) names += name
                }
            }
        }
        return names
    }

    private fun expectedColumnsFor(entityObj: JsonObject): Map<String, Pair<String, Boolean>> =
        entityObj.getValue("fields").jsonArray.associate { elem ->
            val field = elem.jsonObject
            val colName = field.getValue("columnName").jsonPrimitive.content
            val affinity = field.getValue("affinity").jsonPrimitive.content
            val notNull = field["notNull"]?.jsonPrimitive?.content?.toBoolean() ?: false
            colName to (affinity to notNull)
        }

    private fun expectedIndexNamesFor(entityObj: JsonObject): Set<String> =
        entityObj["indices"]?.jsonArray.orEmpty()
            .map { it.jsonObject.getValue("name").jsonPrimitive.content }
            .toSet()

    private fun Connection.execute(sql: String) {
        createStatement().use { it.execute(sql) }
    }

    private fun Connection.asSupportSqliteDatabase(): SupportSQLiteDatabase = Proxy.newProxyInstance(
        SupportSQLiteDatabase::class.java.classLoader,
        arrayOf(SupportSQLiteDatabase::class.java),
    ) { _, method, args ->
        when (method.name) {
            "execSQL" -> {
                if (args?.size == 2) {
                    @Suppress("UNCHECKED_CAST")
                    execParameterized(args[0] as String, args[1] as Array<Any?>)
                } else {
                    execute(args!![0] as String)
                }
                Unit
            }
            "beginTransaction" -> { autoCommit = false; Unit }
            "setTransactionSuccessful" -> { commit(); Unit }
            "endTransaction" -> { if (!autoCommit) autoCommit = true; Unit }
            else -> throw UnsupportedOperationException("Unexpected SupportSQLiteDatabase.${method.name}")
        }
    } as SupportSQLiteDatabase

    private fun loadSchemaJson(version: Int): JsonObject {
        val candidates = listOf(
            File("schemas/com.amplayer.navidrome.core.database.AmPlayerDatabase/$version.json"),
            File("core/database/schemas/com.amplayer.navidrome.core.database.AmPlayerDatabase/$version.json"),
        )
        val file = candidates.firstOrNull(File::exists)
            ?: error("Missing Room schema $version.json in ${candidates.map(File::getAbsolutePath)}")
        return Json.parseToJsonElement(file.readText()).jsonObject
    }

    private fun tableEntity(schema: JsonObject, tableName: String): JsonObject =
        schema.getValue("database").jsonObject.getValue("entities").jsonArray
            .map { it.jsonObject }
            .first { it.getValue("tableName").jsonPrimitive.content == tableName }

    private companion object {
        val REMOTE_AND_SHARED_TABLES: List<String> = listOf(
            // Level 0 (4)
            "albums", "songs", "artists", "playlists",
            // Level 1 (5)
            "album_artist_cross_ref", "album_list_entries", "song_artist_cross_ref",
            "song_genre_cross_ref", "playlist_song_cross_ref",
            // Standalone autoinc (3)
            "listening_history", "pending_scrobbles", "pending_star_mutations",
            // Standalone composite (10)
            "genres", "music_folders", "remote_keys", "song_lyrics_cache",
            "song_lyrics_user_offsets", "playback_queue_state", "playback_queue_items",
            "offline_downloads", "cache_freshness_ledger", "remote_track_probe_cache",
        )
    }
}
