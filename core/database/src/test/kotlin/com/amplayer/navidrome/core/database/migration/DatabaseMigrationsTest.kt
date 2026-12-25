package com.amplayer.navidrome.core.database.migration

import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.lang.reflect.Proxy
import java.sql.Connection
import java.sql.DriverManager

class DatabaseMigrationsTest {

    @Test
    fun `migration 6 to 7 preserves existing albums and adds nullable copyright column matching schema v7`() {
        DriverManager.getConnection("jdbc:sqlite::memory:").use { connection ->
            val v6Schema = loadSchemaJson(6)
            val v7Schema = loadSchemaJson(7)
            val v6Albums = tableEntity(v6Schema, "albums")
            val v7Albums = tableEntity(v7Schema, "albums")

            // Create v6 albums table and seed an existing album row
            connection.execute(v6Albums.getValue("createSql").jsonPrimitive.content.replace("\${TABLE_NAME}", "albums"))
            connection.execute(
                """
                INSERT INTO albums (
                    serverId, id, title, displayArtist, genres, songCount, durationSec,
                    playCount, isStarred, isCompilation, discTitles
                ) VALUES (
                    'server-a', 'alb-1', 'Random Access Memories', 'Daft Punk', '["Electronic"]',
                    13, 4464, 42, 1, 0, '{}'
                )
                """.trimIndent(),
            )

            // Execute the actual DatabaseMigrations.MIGRATION_6_7 against SQLite
            DatabaseMigrations.MIGRATION_6_7.migrate(connection.asSupportSqliteDatabase())

            // Verify existing row preserved and copyright defaults to NULL
            connection.createStatement().use { stmt ->
                stmt.executeQuery(
                    "SELECT title, displayArtist, playCount, isStarred, copyright FROM albums WHERE serverId = 'server-a' AND id = 'alb-1'",
                ).use { rs ->
                    assertTrue(rs.next())
                    assertEquals("Random Access Memories", rs.getString(1))
                    assertEquals("Daft Punk", rs.getString(2))
                    assertEquals(42L, rs.getLong(3))
                    assertEquals(1, rs.getInt(4))
                    assertNull(rs.getString(5))
                }
            }

            // Verify copyright column accepts text updates and matches schema v7 column metadata
            connection.execute(
                "UPDATE albums SET copyright = '℗ 2013 Daft Life Ltd.' WHERE serverId = 'server-a' AND id = 'alb-1'",
            )
            connection.createStatement().use { stmt ->
                stmt.executeQuery("SELECT copyright FROM albums WHERE id = 'alb-1'").use { rs ->
                    assertTrue(rs.next())
                    assertEquals("℗ 2013 Daft Life Ltd.", rs.getString(1))
                }
            }

            val actualColumns = connection.tableColumns("albums")
            val expectedColumns = expectedColumnsFor(v7Albums)
            assertEquals(expectedColumns, actualColumns)
            assertEquals("TEXT" to false, actualColumns["copyright"])
        }
    }

    @Test
    fun `DatabaseMigrations ALL includes contiguous chain from v1 through v17`() {
        val pairs = DatabaseMigrations.ALL.map { it.startVersion to it.endVersion }
        assertEquals((1..16).map { it to it + 1 }, pairs)
    }

    @Test
    fun `migration 16 to 17 drops all 7 daily_reco tables cleanly while preserving catalog, listening history, offline downloads, and migration ledger`() {
        DriverManager.getConnection("jdbc:sqlite::memory:").use { connection ->
            val v16 = loadSchemaJson(16)
            val v17 = loadSchemaJson(17)
            connection.execute("PRAGMA foreign_keys = ON")
            connection.installSchema(v16)

            connection.execute(
                """
                INSERT INTO artists (serverId, id, name, albumCount, isStarred, roles)
                VALUES ('srv-v16', 'art-1', 'Daft Punk', 1, 1, '["artist"]')
                """.trimIndent(),
            )
            connection.execute(
                """
                INSERT INTO albums (
                    serverId, id, title, displayArtist, artistId, genres, songCount, durationSec,
                    playCount, isStarred, isCompilation, discTitles, releaseTypes
                ) VALUES (
                    'srv-v16', 'alb-1', 'Discovery', 'Daft Punk', 'art-1', '["Electronic"]',
                    14, 3660, 25, 1, 0, '{}', '["album"]'
                )
                """.trimIndent(),
            )
            connection.execute(
                """
                INSERT INTO songs (serverId, id, title, albumId, displayArtist, artistId, discNumber, durationMs,
                    sizeBytes, playCount, isStarred, userRating, isExplicit, composers, relativeDirectoryPath, fileName, isHiRes, playedAtEpochMs)
                VALUES ('srv-v16', 'song-1', 'One More Time', 'alb-1', 'Daft Punk', 'art-1', 1, 320000,
                    8192, 12, 1, 5, 0, '[]', '', '01.flac', 0, 1735000000000)
                """.trimIndent(),
            )
            connection.execute(
                """
                INSERT INTO listening_history (serverId, songId, playedAtEpochMs, durationPlayedMs)
                VALUES ('srv-v16', 'song-1', 1735000000000, 180000)
                """.trimIndent(),
            )
            connection.execute(
                """
                INSERT INTO source_migration_ledger
                    (oldServerId, newServerId, status, startedAtEpochMs, completedAtEpochMs, offlineFilesRelocated, errorMessage)
                VALUES ('legacy-1', 'plugin:weilox.navidrome@home', 'COMPLETED', 1000, 2000, 1, NULL)
                """.trimIndent(),
            )

            // Seed all 7 deprecated daily_reco tables with FK relationships active.
            connection.execute("INSERT INTO daily_reco_sources VALUES ('srv-v16', 'REMOTE', 'tok', 'ACTIVE', NULL)")
            connection.execute("INSERT INTO daily_reco_scope_state VALUES ('srv-v16', 'all', NULL, NULL, 1000, 3, 1, 1)")
            connection.execute("INSERT INTO daily_reco_snapshots VALUES ('srv-v16', 'all', 20000, 1, 'READY', 3, 1000, 'UTC', 0, 1, 0, 0, 1)")
            connection.execute("INSERT INTO daily_reco_folder_membership VALUES ('srv-v16', 'song-1', 'f1')")
            connection.execute("INSERT INTO daily_reco_items VALUES ('srv-v16', 'all', 20000, 0, 'song-1', 'CORE', NULL)")
            connection.execute("INSERT INTO daily_reco_listen_events VALUES ('srv-v16', 'ev-1', 'song-1', 1000, 'COMPLETED', 180000)")
            connection.execute("INSERT INTO daily_reco_affinity VALUES ('srv-v16', 'all', 'ARTIST', 'artist:daft punk', 0.9, 1000, 3)")

            DatabaseMigrations.MIGRATION_16_17.migrate(connection.asSupportSqliteDatabase())

            val droppedTables = listOf(
                "daily_reco_sources",
                "daily_reco_scope_state",
                "daily_reco_snapshots",
                "daily_reco_folder_membership",
                "daily_reco_items",
                "daily_reco_listen_events",
                "daily_reco_affinity",
            )
            for (table in droppedTables) {
                assertEquals(
                    "Deprecated table $table must be dropped in v17",
                    0,
                    connection.countQuery("SELECT COUNT(*) FROM sqlite_master WHERE type = 'table' AND name = '$table'"),
                )
            }

            // All user catalog, rating, starred, listening_history, and migration ledger rows must remain intact.
            assertEquals(1, connection.countQuery("SELECT COUNT(*) FROM albums WHERE id = 'alb-1' AND playCount = 25 AND isStarred = 1"))
            assertEquals(1, connection.countQuery("SELECT COUNT(*) FROM songs WHERE id = 'song-1' AND playCount = 12 AND userRating = 5 AND isStarred = 1 AND playedAtEpochMs = 1735000000000"))
            assertEquals(1, connection.countQuery("SELECT COUNT(*) FROM listening_history WHERE songId = 'song-1' AND durationPlayedMs = 180000"))
            assertEquals(1, connection.countQuery("SELECT COUNT(*) FROM source_migration_ledger WHERE oldServerId = 'legacy-1'"))

            // Every remaining non-FTS table must match exported 17.json exactly.
            val v17Entities = v17.getValue("database").jsonObject.getValue("entities").jsonArray
            for (elem in v17Entities) {
                val entityObj = elem.jsonObject
                if (entityObj.containsKey("ftsVersion")) continue
                val tableName = entityObj.getValue("tableName").jsonPrimitive.content
                assertEquals("Column mismatch on $tableName after v16->v17", expectedColumnsFor(entityObj), connection.tableColumns(tableName))
                assertEquals("Index mismatch on $tableName after v16->v17", expectedIndexNamesFor(entityObj), connection.tableIndexNames(tableName))
            }
            assertTrue(connection.metadata("PRAGMA foreign_key_check").isEmpty())
        }
    }

    @Test
    fun `migration 12 to 13 preserves v12 catalog and recommendation data and adds nullable playedAtEpochMs column`() {
        DriverManager.getConnection("jdbc:sqlite::memory:").use { connection ->
            val v12 = loadSchemaJson(12)
            val v13 = loadSchemaJson(13)
            connection.execute("PRAGMA foreign_keys = ON")
            connection.installSchema(v12)
            connection.execute(
                """
                INSERT INTO songs (serverId, id, title, displayArtist, discNumber, durationMs,
                    sizeBytes, playCount, isStarred, isExplicit, composers, relativeDirectoryPath, fileName, isHiRes, bpm)
                VALUES ('server-a', 's-v12', 'V12 Track', 'Artist', 1, 210000, 4096, 5, 1, 0, '[]', '', 'track.flac', 0, 128)
                """.trimIndent(),
            )
            connection.execute(
                """
                INSERT INTO daily_reco_sources (serverId, kind, lifecycleToken, state)
                VALUES ('server-a', 'REMOTE', 'tok-12', 'ACTIVE')
                """.trimIndent(),
            )
            connection.execute(
                """
                INSERT INTO daily_reco_listen_events (serverId, eventId, songId, occurredAtMs, outcome, heardMs)
                VALUES ('server-a', 'ev-12', 's-v12', 1000, 'QUALIFIED', 35000)
                """.trimIndent(),
            )

            DatabaseMigrations.MIGRATION_12_13.migrate(connection.asSupportSqliteDatabase())

            connection.createStatement().use { stmt ->
                stmt.executeQuery(
                    "SELECT title, playCount, isStarred, bpm, playedAtEpochMs FROM songs WHERE serverId = 'server-a' AND id = 's-v12'",
                ).use { rs ->
                    assertTrue(rs.next())
                    assertEquals("V12 Track", rs.getString(1))
                    assertEquals(5L, rs.getLong(2))
                    assertEquals(1, rs.getInt(3))
                    assertEquals(128, rs.getInt(4))
                    assertNull(rs.getObject(5))
                }
            }
            connection.execute("UPDATE songs SET playedAtEpochMs = 1733550000000 WHERE serverId = 'server-a' AND id = 's-v12'")
            assertEquals(1, connection.countQuery("SELECT COUNT(*) FROM songs WHERE id = 's-v12' AND playedAtEpochMs = 1733550000000"))
            assertEquals(1, connection.countQuery("SELECT COUNT(*) FROM daily_reco_listen_events WHERE eventId = 'ev-12'"))

            val songsEntity = tableEntity(v13, "songs")
            assertEquals(expectedColumnsFor(songsEntity), connection.tableColumns("songs"))
            assertEquals("INTEGER" to false, connection.tableColumns("songs")["playedAtEpochMs"])
            assertEquals(expectedIndexNamesFor(songsEntity), connection.tableIndexNames("songs"))
            assertTrue(connection.metadata("PRAGMA foreign_key_check").isEmpty())
        }
    }

    @Test
    fun `migration 10 to 11 to 12 to 13 chain preserves v10 data and matches every v13 table schema`() {
        DriverManager.getConnection("jdbc:sqlite::memory:").use { connection ->
            val v10 = loadSchemaJson(10)
            val v13 = loadSchemaJson(13)
            connection.execute("PRAGMA foreign_keys = ON")
            connection.installSchema(v10)
            connection.execute(
                """
                INSERT INTO songs (serverId, id, title, displayArtist, discNumber, durationMs,
                    sizeBytes, playCount, isStarred, isExplicit, musicFolderId)
                VALUES ('server-a', 's-v10', 'V10 Track', 'Artist', 1, 180000, 2048, 9, 1, 0, 'f1')
                """.trimIndent(),
            )

            val supportDb = connection.asSupportSqliteDatabase()
            DatabaseMigrations.MIGRATION_10_11.migrate(supportDb)
            DatabaseMigrations.MIGRATION_11_12.migrate(supportDb)
            DatabaseMigrations.MIGRATION_12_13.migrate(supportDb)

            connection.createStatement().use { stmt ->
                stmt.executeQuery("SELECT title, playCount, bpm, playedAtEpochMs FROM songs WHERE serverId = 'server-a' AND id = 's-v10'").use { rs ->
                    assertTrue(rs.next())
                    assertEquals("V10 Track", rs.getString(1))
                    assertEquals(9L, rs.getLong(2))
                    assertNull(rs.getObject(3))
                    assertNull(rs.getObject(4))
                }
            }

            val v13Entities = v13.getValue("database").jsonObject.getValue("entities").jsonArray
            for (entityElem in v13Entities) {
                val obj = entityElem.jsonObject
                if (obj.containsKey("ftsVersion")) continue
                val tableName = obj.getValue("tableName").jsonPrimitive.content
                assertEquals(
                    "Schema mismatch on table $tableName after v10->v11->v12->v13 migration",
                    expectedColumnsFor(obj),
                    connection.tableColumns(tableName),
                )
                assertEquals(
                    "Index mismatch on table $tableName after v10->v11->v12->v13 migration",
                    expectedIndexNamesFor(obj),
                    connection.tableIndexNames(tableName),
                )
            }
            assertTrue(connection.metadata("PRAGMA foreign_key_check").isEmpty())
        }
    }

    @Test
    fun `migration 11 to 12 preserves v11 catalog and recommendation data and adds nullable bpm column`() {
        DriverManager.getConnection("jdbc:sqlite::memory:").use { connection ->
            val v11 = loadSchemaJson(11)
            val v12 = loadSchemaJson(12)
            connection.execute("PRAGMA foreign_keys = ON")
            connection.installSchema(v11)
            connection.execute(
                """
                INSERT INTO songs (serverId, id, title, displayArtist, discNumber, durationMs,
                    sizeBytes, playCount, isStarred, isExplicit, composers, relativeDirectoryPath, fileName, isHiRes)
                VALUES ('server-a', 's-v11', 'V11 Track', 'Artist', 1, 210000, 4096, 5, 1, 0, '[]', '', 'track.flac', 0)
                """.trimIndent(),
            )
            connection.execute(
                """
                INSERT INTO daily_reco_sources (serverId, kind, lifecycleToken, state)
                VALUES ('server-a', 'REMOTE', 'tok-11', 'ACTIVE')
                """.trimIndent(),
            )
            connection.execute(
                """
                INSERT INTO daily_reco_listen_events (serverId, eventId, songId, occurredAtMs, outcome, heardMs)
                VALUES ('server-a', 'ev-11', 's-v11', 1000, 'QUALIFIED', 35000)
                """.trimIndent(),
            )

            DatabaseMigrations.MIGRATION_11_12.migrate(connection.asSupportSqliteDatabase())

            connection.createStatement().use { stmt ->
                stmt.executeQuery(
                    "SELECT title, playCount, isStarred, bpm FROM songs WHERE serverId = 'server-a' AND id = 's-v11'",
                ).use { rs ->
                    assertTrue(rs.next())
                    assertEquals("V11 Track", rs.getString(1))
                    assertEquals(5L, rs.getLong(2))
                    assertEquals(1, rs.getInt(3))
                    assertNull(rs.getObject(4))
                }
            }
            connection.execute("UPDATE songs SET bpm = 128 WHERE serverId = 'server-a' AND id = 's-v11'")
            assertEquals(1, connection.countQuery("SELECT COUNT(*) FROM songs WHERE id = 's-v11' AND bpm = 128"))
            assertEquals(1, connection.countQuery("SELECT COUNT(*) FROM daily_reco_listen_events WHERE eventId = 'ev-11'"))

            val songsEntity = tableEntity(v12, "songs")
            assertEquals(expectedColumnsFor(songsEntity), connection.tableColumns("songs"))
            assertEquals("INTEGER" to false, connection.tableColumns("songs")["bpm"])
            assertEquals(expectedIndexNamesFor(songsEntity), connection.tableIndexNames("songs"))
            assertTrue(connection.metadata("PRAGMA foreign_key_check").isEmpty())
        }
    }

    @Test
    fun `migration 10 to 11 to 12 chain preserves v10 data and matches every v12 table schema`() {
        DriverManager.getConnection("jdbc:sqlite::memory:").use { connection ->
            val v10 = loadSchemaJson(10)
            val v12 = loadSchemaJson(12)
            connection.execute("PRAGMA foreign_keys = ON")
            connection.installSchema(v10)
            connection.execute(
                """
                INSERT INTO songs (serverId, id, title, displayArtist, discNumber, durationMs,
                    sizeBytes, playCount, isStarred, isExplicit, musicFolderId)
                VALUES ('server-a', 's-v10', 'V10 Track', 'Artist', 1, 180000, 2048, 9, 1, 0, 'f1')
                """.trimIndent(),
            )

            val supportDb = connection.asSupportSqliteDatabase()
            DatabaseMigrations.MIGRATION_10_11.migrate(supportDb)
            DatabaseMigrations.MIGRATION_11_12.migrate(supportDb)

            connection.createStatement().use { stmt ->
                stmt.executeQuery("SELECT title, playCount, bpm FROM songs WHERE serverId = 'server-a' AND id = 's-v10'").use { rs ->
                    assertTrue(rs.next())
                    assertEquals("V10 Track", rs.getString(1))
                    assertEquals(9L, rs.getLong(2))
                    assertNull(rs.getObject(3))
                }
            }

            val v12Entities = v12.getValue("database").jsonObject.getValue("entities").jsonArray
            for (entityElem in v12Entities) {
                val obj = entityElem.jsonObject
                if (obj.containsKey("ftsVersion")) continue
                val tableName = obj.getValue("tableName").jsonPrimitive.content
                assertEquals(
                    "Schema mismatch on table $tableName after v10->v11->v12 migration",
                    expectedColumnsFor(obj),
                    connection.tableColumns(tableName),
                )
                assertEquals(
                    "Index mismatch on table $tableName after v10->v11->v12 migration",
                    expectedIndexNamesFor(obj),
                    connection.tableIndexNames(tableName),
                )
            }
            assertTrue(connection.metadata("PRAGMA foreign_key_check").isEmpty())
        }
    }

    @Test
    fun `migration 10 to 11 adds empty recommendation tables without touching v10 catalog or history`() {
        DriverManager.getConnection("jdbc:sqlite::memory:").use { connection ->
            val v10 = loadSchemaJson(10)
            val v11 = loadSchemaJson(11)
            connection.execute("PRAGMA foreign_keys = ON")
            connection.installSchema(v10)
            connection.execute("""
                INSERT INTO songs (serverId, id, title, displayArtist, discNumber, durationMs,
                    sizeBytes, playCount, isStarred, isExplicit, musicFolderId)
                VALUES ('server-a', 'same', 'Existing track', 'Artist', 1, 60000, 2048, 7, 1, 0, 'unverified')
            """.trimIndent())
            connection.execute("""
                INSERT INTO listening_history (serverId, songId, playedAtEpochMs, durationPlayedMs)
                VALUES ('server-a', 'same', 42, 0)
            """.trimIndent())
            connection.execute("""
                INSERT INTO playback_queue_state (serverId, currentIndex, positionMs, repeatMode,
                    isShuffleEnabled, isAutoplayEnabled, updatedAtEpochMs)
                VALUES ('server-a', 0, 1234, 'ALL', 0, 0, 42)
            """.trimIndent())
            val baseline = connection.schemaDefinitions()

            DatabaseMigrations.MIGRATION_10_11.migrate(connection.asSupportSqliteDatabase())

            assertEquals(baseline, connection.schemaDefinitions().filterKeys { it in baseline })
            val added = connection.schemaDefinitions().keys - baseline.keys
            val tables = listOf("sources", "scope_state", "snapshots", "items", "folder_membership", "listen_events", "affinity")
                .map { "daily_reco_$it" }
            val indexes = tables.flatMap { expectedIndexNamesFor(tableEntity(v11, it)) }
            assertEquals((tables + indexes).toSet(), added)
            DriverManager.getConnection("jdbc:sqlite::memory:").use { exported ->
                exported.installSchema(v11)
                tables.forEach { table ->
                    assertEquals(0, connection.countQuery("SELECT COUNT(*) FROM $table"))
                    assertEquals(expectedColumnsFor(tableEntity(v11, table)), connection.tableColumns(table))
                    assertEquals(expectedIndexNamesFor(tableEntity(v11, table)), connection.tableIndexNames(table))
                    assertEquals(exported.metadata("PRAGMA foreign_key_list($table)"), connection.metadata("PRAGMA foreign_key_list($table)"))
                    assertEquals(exported.metadata("PRAGMA index_list($table)"), connection.metadata("PRAGMA index_list($table)"))
                }
                indexes.forEach { index ->
                    assertEquals(exported.metadata("PRAGMA index_info($index)"), connection.metadata("PRAGMA index_info($index)"))
                }
            }
            assertEquals(1, connection.countQuery("SELECT COUNT(*) FROM songs WHERE title = 'Existing track' AND isStarred = 1 AND playCount = 7 AND musicFolderId = 'unverified'"))
            assertEquals(1, connection.countQuery("SELECT COUNT(*) FROM listening_history WHERE songId = 'same' AND durationPlayedMs = 0"))
            assertEquals(1, connection.countQuery("SELECT COUNT(*) FROM playback_queue_state WHERE serverId = 'server-a' AND positionMs = 1234"))
            assertTrue(connection.metadata("PRAGMA foreign_key_check").isEmpty())
        }
    }

    @Test
    fun `migration 9 to 10 preserves v9 data and adds audiophile columns, tech indices, and local_folder_nodes`() {
        DriverManager.getConnection("jdbc:sqlite::memory:").use { connection ->
            val v9Schema = loadSchemaJson(9)
            val v10Schema = loadSchemaJson(10)
            connection.installSchema(v9Schema)

            connection.execute(
                """
                INSERT INTO albums (
                    serverId, id, title, displayArtist, genres, songCount, durationSec,
                    playCount, isStarred, isCompilation, discTitles, copyright
                ) VALUES (
                    'local:main', 'alb-v9', 'Kind of Blue', 'Miles Davis', '["Jazz"]',
                    5, 2700, 3, 1, 0, '{}', '℗ 1959 Columbia'
                )
                """.trimIndent(),
            )
            connection.execute(
                """
                INSERT INTO songs (
                    serverId, id, title, albumId, albumTitle, displayArtist, discNumber,
                    durationMs, sizeBytes, suffix, samplingRateHz, bitDepth, channelCount,
                    rg_trackGainDb, rg_trackPeak, playCount, isStarred, path, isExplicit, composers
                ) VALUES (
                    'local:main', 'sg-v9', 'So What', 'alb-v9', 'Kind of Blue', 'Miles Davis', 1,
                    562000, 50000000, 'flac', 96000, 24, 2,
                    -6.5, 0.92, 8, 1, 'file:///music/Jazz/01.flac', 0, '[]'
                )
                """.trimIndent(),
            )
            connection.execute(
                """
                INSERT INTO local_root_snapshots (serverId, rootId, uri, pendingReconnect, lastScannedAtEpochMs)
                VALUES ('local:main', 'dir-1', 'file:///music', 0, 1700000000000)
                """.trimIndent(),
            )
            connection.execute(
                """
                INSERT INTO offline_downloads (
                    serverId, songId, localFilePath, format, maxBitRateKbps, status,
                    bytesDownloaded, totalBytes, createdAtEpochMs
                ) VALUES ('srv-a', 'dl-1', '/offline/1.flac', 'raw', 0, 'COMPLETED', 1000, 1000, 100)
                """.trimIndent(),
            )
            connection.execute(
                """
                INSERT INTO song_lyrics_user_offsets (serverId, songId, userOffsetMs, updatedAtEpochMs)
                VALUES ('local:main', 'sg-v9', 250, 1000)
                """.trimIndent(),
            )

            DatabaseMigrations.MIGRATION_9_10.migrate(connection.asSupportSqliteDatabase())

            connection.createStatement().use { stmt ->
                stmt.executeQuery(
                    """
                    SELECT title, relativeDirectoryPath, fileName, isHiRes, rg_trackGainDb,
                           recordLabel, cueFrameRate75Start
                    FROM songs WHERE serverId = 'local:main' AND id = 'sg-v9'
                    """.trimIndent(),
                ).use { rs ->
                    assertTrue(rs.next())
                    assertEquals("So What", rs.getString(1))
                    assertEquals("", rs.getString(2))
                    assertEquals("", rs.getString(3))
                    assertEquals(0, rs.getInt(4))
                    assertEquals(-6.5, rs.getDouble(5), 1e-6)
                    assertNull(rs.getString(6))
                    assertNull(rs.getObject(7))
                }
            }
            connection.createStatement().use { stmt ->
                stmt.executeQuery("SELECT status FROM offline_downloads WHERE songId = 'dl-1'").use { rs ->
                    assertTrue(rs.next())
                    assertEquals("COMPLETED", rs.getString(1))
                }
                stmt.executeQuery("SELECT userOffsetMs FROM song_lyrics_user_offsets WHERE songId = 'sg-v9'").use { rs ->
                    assertTrue(rs.next())
                    assertEquals(250L, rs.getLong(1))
                }
                stmt.executeQuery("SELECT uri FROM local_root_snapshots WHERE rootId = 'dir-1'").use { rs ->
                    assertTrue(rs.next())
                    assertEquals("file:///music", rs.getString(1))
                }
            }

            for (tableName in listOf("songs", "albums", "local_folder_nodes")) {
                val expectedEntity = tableEntity(v10Schema, tableName)
                assertEquals(
                    "Column mismatch on $tableName after v9->v10 migration",
                    expectedColumnsFor(expectedEntity),
                    connection.tableColumns(tableName),
                )
                assertEquals(
                    "Index mismatch on $tableName after v9->v10 migration",
                    expectedIndexNamesFor(expectedEntity),
                    connection.tableIndexNames(tableName),
                )
            }
        }
    }

    @Test
    fun `full schema v1 to v10 migration chain preserves v1 songs and matches every v10 table schema`() {
        DriverManager.getConnection("jdbc:sqlite::memory:").use { connection ->
            val v1Schema = loadSchemaJson(1)
            val v10Schema = loadSchemaJson(10)
            connection.installSchema(v1Schema)

            connection.execute(
                """
                INSERT INTO songs (
                    serverId, id, title, displayArtist, discNumber, durationMs, sizeBytes,
                    playCount, isStarred, isExplicit
                ) VALUES (
                    'server-a', 'v1-song-1', 'Time', 'Pink Floyd', 1, 413000, 99999,
                    12, 1, 0
                )
                """.trimIndent(),
            )
            connection.execute(
                """
                INSERT INTO song_artist_cross_ref (serverId, songId, artistId, artistName, role, position)
                VALUES ('server-a', 'v1-song-1', 'art-pf', 'Pink Floyd', 'ARTIST', 0)
                """.trimIndent(),
            )

            val supportDb = connection.asSupportSqliteDatabase()
            for (migration in DatabaseMigrations.ALL.filter { it.endVersion <= 10 }) {
                migration.migrate(supportDb)
            }

            connection.createStatement().use { stmt ->
                stmt.executeQuery(
                    "SELECT title, displayArtist, playCount, isStarred, composers, relativeDirectoryPath, isHiRes " +
                        "FROM songs WHERE serverId = 'server-a' AND id = 'v1-song-1'",
                ).use { rs ->
                    assertTrue(rs.next())
                    assertEquals("Time", rs.getString(1))
                    assertEquals("Pink Floyd", rs.getString(2))
                    assertEquals(12L, rs.getLong(3))
                    assertEquals(1, rs.getInt(4))
                    assertEquals("[]", rs.getString(5))
                    assertEquals("", rs.getString(6))
                    assertEquals(0, rs.getInt(7))
                }
            }

            val v10Entities = v10Schema.getValue("database").jsonObject.getValue("entities").jsonArray
            for (entityElem in v10Entities) {
                val obj = entityElem.jsonObject
                if (obj.containsKey("ftsVersion")) continue
                val tableName = obj.getValue("tableName").jsonPrimitive.content
                assertEquals(
                    "Schema mismatch on table $tableName after v1->v10 migration",
                    expectedColumnsFor(obj),
                    connection.tableColumns(tableName),
                )
                assertEquals(
                    "Index mismatch on table $tableName after v1->v10 migration",
                    expectedIndexNamesFor(obj),
                    connection.tableIndexNames(tableName),
                )
            }
        }
    }

    @Test
    fun `migration 7 to 8 creates v8 tables, migrates non-zero lyrics offsets, and removes empty placeholder rows`() {
        DriverManager.getConnection("jdbc:sqlite::memory:").use { connection ->
            val v7Schema = loadSchemaJson(7)
            val v8Schema = loadSchemaJson(8)
            connection.installSchema(v7Schema)

            // Seed song_lyrics_cache with:
            // 1. Real remote lyrics with non-zero user offset (+450ms)
            // 2. Legacy placeholder row (formatVersion=0, rawPayload='', userOffsetMs=-300ms)
            // 3. Real remote lyrics with zero user offset (0ms)
            // 4. Local library lyrics with non-zero user offset (+150ms)
            connection.execute(
                """
                INSERT INTO song_lyrics_cache (
                    serverId, songId, source, offsetMs, isSynced, rawPayload, cachedAtEpochMs, userOffsetMs, formatVersion
                ) VALUES
                    ('srv-a', 'song-real-offset', 'OPEN_SUBSONIC_STRUCTURED', 0, 1, '{"lines":[{"text":"Hi"}]}', 1000, 450, 2),
                    ('srv-a', 'song-placeholder', 'LOCAL_CACHE', 0, 0, '', 2000, -300, 0),
                    ('srv-a', 'song-zero-offset', 'LRCLIB', 0, 1, '{"lines":[{"text":"Zero"}]}', 3000, 0, 2),
                    ('local:music', 'song-local', 'EMBEDDED_TAG', 0, 1, '{"lines":[{"text":"Local"}]}', 4000, 150, 2)
                """.trimIndent(),
            )

            DatabaseMigrations.MIGRATION_7_8.migrate(connection.asSupportSqliteDatabase())

            // Verify all non-zero offsets were migrated into song_lyrics_user_offsets.
            val migratedOffsets = LinkedHashMap<Pair<String, String>, Pair<Long, Long>>()
            connection.createStatement().use { stmt ->
                stmt.executeQuery(
                    "SELECT serverId, songId, userOffsetMs, updatedAtEpochMs FROM song_lyrics_user_offsets ORDER BY serverId, songId",
                ).use { rs ->
                    while (rs.next()) {
                        migratedOffsets[rs.getString(1) to rs.getString(2)] = rs.getLong(3) to rs.getLong(4)
                    }
                }
            }
            assertEquals(
                mapOf(
                    ("local:music" to "song-local") to (150L to 4000L),
                    ("srv-a" to "song-placeholder") to (-300L to 2000L),
                    ("srv-a" to "song-real-offset") to (450L to 1000L),
                ),
                migratedOffsets,
            )

            // Verify legacy placeholder row was deleted from song_lyrics_cache while real lyrics remain intact.
            val remainingLyricsKeys = mutableSetOf<Pair<String, String>>()
            connection.createStatement().use { stmt ->
                stmt.executeQuery("SELECT serverId, songId FROM song_lyrics_cache").use { rs ->
                    while (rs.next()) {
                        remainingLyricsKeys += rs.getString(1) to rs.getString(2)
                    }
                }
            }
            assertEquals(
                setOf(
                    "srv-a" to "song-real-offset",
                    "srv-a" to "song-zero-offset",
                    "local:music" to "song-local",
                ),
                remainingLyricsKeys,
            )
            assertFalse(("srv-a" to "song-placeholder") in remainingLyricsKeys)

            // Verify new v8 tables and their indices match exported 8.json schema exactly.
            for (tableName in listOf("cache_freshness_ledger", "song_lyrics_user_offsets", "remote_track_probe_cache")) {
                val expectedEntity = tableEntity(v8Schema, tableName)
                assertEquals(
                    "Column mismatch on $tableName after v7->v8 migration",
                    expectedColumnsFor(expectedEntity),
                    connection.tableColumns(tableName),
                )
                assertEquals(
                    "Index mismatch on $tableName after v7->v8 migration",
                    expectedIndexNamesFor(expectedEntity),
                    connection.tableIndexNames(tableName),
                )
            }
        }
    }

    @Test
    fun `full schema v1 to v8 migration chain preserves v1 songs and matches every v8 table schema`() {
        DriverManager.getConnection("jdbc:sqlite::memory:").use { connection ->
            val v1Schema = loadSchemaJson(1)
            val v8Schema = loadSchemaJson(8)
            connection.installSchema(v1Schema)

            connection.execute(
                """
                INSERT INTO songs (
                    serverId, id, title, displayArtist, discNumber, durationMs, sizeBytes,
                    playCount, isStarred, isExplicit
                ) VALUES (
                    'server-a', 'v1-song-1', 'Time', 'Pink Floyd', 1, 413000, 99999,
                    12, 1, 0
                )
                """.trimIndent(),
            )
            connection.execute(
                """
                INSERT INTO song_artist_cross_ref (serverId, songId, artistId, artistName, role, position)
                VALUES ('server-a', 'v1-song-1', 'art-pf', 'Pink Floyd', 'ARTIST', 0)
                """.trimIndent(),
            )

            val supportDb = connection.asSupportSqliteDatabase()
            for (migration in DatabaseMigrations.ALL.filter { it.endVersion <= 8 }) {
                migration.migrate(supportDb)
            }

            connection.createStatement().use { stmt ->
                stmt.executeQuery(
                    "SELECT title, displayArtist, playCount, isStarred, composers FROM songs WHERE serverId = 'server-a' AND id = 'v1-song-1'",
                ).use { rs ->
                    assertTrue(rs.next())
                    assertEquals("Time", rs.getString(1))
                    assertEquals("Pink Floyd", rs.getString(2))
                    assertEquals(12L, rs.getLong(3))
                    assertEquals(1, rs.getInt(4))
                    assertEquals("[]", rs.getString(5))
                }
            }

            // Every non-FTS table in v8.json must exist with exact column names, types, nullability, and indices.
            val v8Entities = v8Schema.getValue("database").jsonObject.getValue("entities").jsonArray
            for (entityElem in v8Entities) {
                val obj = entityElem.jsonObject
                if (obj.containsKey("ftsVersion")) continue
                val tableName = obj.getValue("tableName").jsonPrimitive.content
                assertEquals(
                    "Schema mismatch on table $tableName after v1->v8 migration",
                    expectedColumnsFor(obj),
                    connection.tableColumns(tableName),
                )
                assertEquals(
                    "Index mismatch on table $tableName after v1->v8 migration",
                    expectedIndexNamesFor(obj),
                    connection.tableIndexNames(tableName),
                )
            }
        }
    }

    @Test
    fun `full schema v6 to v8 migration preserves ordered device playlist and album metadata`() {
        DriverManager.getConnection("jdbc:sqlite::memory:").use { connection ->
            val v6Schema = loadSchemaJson(6)
            connection.installSchema(v6Schema)

            connection.execute(
                """
                INSERT INTO albums (
                    serverId, id, title, displayArtist, genres, songCount, durationSec,
                    playCount, isStarred, isCompilation, discTitles
                ) VALUES (
                    'server-a', 'alb-v6', 'Discovery', 'Daft Punk', '["Electronic"]',
                    14, 3654, 9, 1, 0, '{}'
                )
                """.trimIndent(),
            )
            listOf("song-c" to "Third", "song-a" to "First", "song-b" to "Second").forEach { (id, title) ->
                connection.execute(
                    """
                    INSERT INTO songs (
                        serverId, id, title, displayArtist, discNumber, durationMs, sizeBytes,
                        playCount, isStarred, isExplicit, composers
                    ) VALUES ('server-a', '$id', '$title', 'Artist', 1, 180000, 1024, 0, 0, 0, '[]')
                    """.trimIndent(),
                )
            }
            connection.execute(
                """
                INSERT INTO playlists (
                    serverId, id, name, owner, isPublic, songCount, durationSec, isSmart, isReadOnly
                ) VALUES (
                    'server-a', 'device-playlist:keep-order', 'Road Trip', NULL, 0, 3, 540, 0, 0
                )
                """.trimIndent(),
            )
            connection.execute(
                "INSERT INTO playlist_song_cross_ref (serverId, playlistId, songId, position) VALUES ('server-a', 'device-playlist:keep-order', 'song-c', 0)",
            )
            connection.execute(
                "INSERT INTO playlist_song_cross_ref (serverId, playlistId, songId, position) VALUES ('server-a', 'device-playlist:keep-order', 'song-a', 1)",
            )
            connection.execute(
                "INSERT INTO playlist_song_cross_ref (serverId, playlistId, songId, position) VALUES ('server-a', 'device-playlist:keep-order', 'song-b', 2)",
            )

            val supportDb = connection.asSupportSqliteDatabase()
            DatabaseMigrations.MIGRATION_6_7.migrate(supportDb)
            DatabaseMigrations.MIGRATION_7_8.migrate(supportDb)

            connection.createStatement().use { stmt ->
                stmt.executeQuery(
                    "SELECT title, copyright FROM albums WHERE serverId = 'server-a' AND id = 'alb-v6'",
                ).use { rs ->
                    assertTrue(rs.next())
                    assertEquals("Discovery", rs.getString(1))
                    assertNull(rs.getString(2))
                }
            }
            val orderedTrackIds = buildList {
                connection.createStatement().use { stmt ->
                    stmt.executeQuery(
                        """
                        SELECT songId FROM playlist_song_cross_ref
                        WHERE serverId = 'server-a' AND playlistId = 'device-playlist:keep-order'
                        ORDER BY position ASC
                        """.trimIndent(),
                    ).use { rs ->
                        while (rs.next()) add(rs.getString(1))
                    }
                }
            }
            assertEquals(listOf("song-c", "song-a", "song-b"), orderedTrackIds)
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

    private fun Connection.schemaDefinitions(): Map<String, String> =
        metadata("SELECT name, sql FROM sqlite_master WHERE sql IS NOT NULL").associate { it[0] to it[1] }

    private fun Connection.countQuery(sql: String): Int = metadata(sql).single().single().toInt()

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
                    val name = rs.getString("name")
                    val type = rs.getString("type")
                    val notNull = rs.getInt("notnull") == 1
                    columns[name] = type to notNull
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
                    if (!name.startsWith("sqlite_autoindex_")) {
                        names += name
                    }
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

    private fun loadSchemaJson(version: Int): JsonObject {
        val relativePath = "com.amplayer.navidrome.core.database.AmPlayerDatabase/$version.json"
        val fromResource = DatabaseMigrationsTest::class.java.getResource("/$relativePath")?.readText()
        val raw = fromResource ?: listOf(
            File("schemas/$relativePath"),
            File("core/database/schemas/$relativePath"),
        ).firstOrNull { it.isFile }?.readText()
            ?: error("Room schema $relativePath not found on classpath or under schemas/")
        return Json.parseToJsonElement(raw).jsonObject
    }

    private fun tableEntity(schema: JsonObject, tableName: String) =
        schema.getValue("database").jsonObject
            .getValue("entities").jsonArray
            .first { it.jsonObject.getValue("tableName").jsonPrimitive.content == tableName }
            .jsonObject

    private fun Connection.execute(sql: String) = createStatement().use { it.execute(sql) }

    private fun Connection.asSupportSqliteDatabase(): SupportSQLiteDatabase =
        Proxy.newProxyInstance(
            SupportSQLiteDatabase::class.java.classLoader,
            arrayOf(SupportSQLiteDatabase::class.java),
        ) { _, method, args ->
            when (method.name) {
                "execSQL" -> {
                    execute(args[0] as String)
                    Unit
                }
                else -> error("Unexpected SupportSQLiteDatabase call during migration: ${method.name}")
            }
        } as SupportSQLiteDatabase
}
