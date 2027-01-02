package com.amplayer.navidrome.core.database.migration

import androidx.sqlite.db.SupportSQLiteDatabase
import java.io.File
import java.lang.reflect.Proxy
import java.sql.Connection
import java.sql.DriverManager
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM SQLite-JDBC verification for Room v18 -> v19 (`albums.description`, `albums.isExplicit`,
 * `local_root_snapshots.configHash`/`revisionHash`, and the 3 `local_scan_*_cache` tables) and
 * full v1 -> v19 schema parity against exported `19.json`.
 */
class Migration18To19Test {

    @Test
    fun `migration 18 to 19 preserves existing albums and snapshots, adds v19 columns and scan cache tables matching 19 json`() {
        DriverManager.getConnection("jdbc:sqlite::memory:").use { connection ->
            val v18 = loadSchemaJson(18)
            val v19 = loadSchemaJson(19)
            connection.execute("PRAGMA foreign_keys = ON")
            connection.installSchema(v18)

            connection.execute(
                """
                INSERT INTO albums (
                    serverId, id, title, displayArtist, genres, songCount, durationSec,
                    playCount, isStarred, isCompilation, discTitles, releaseTypes
                ) VALUES (
                    'srv-v18', 'alb-1', 'Discovery', 'Daft Punk', '["Electronic"]',
                    14, 3660, 12, 1, 0, '{}', '["album"]'
                )
                """.trimIndent(),
            )
            connection.execute(
                """
                INSERT INTO local_root_snapshots (
                    serverId, rootId, uri, pendingReconnect, lastScannedAtEpochMs
                ) VALUES (
                    'local:main', 'root-1', 'file:///music', 0, 1735000000000
                )
                """.trimIndent(),
            )

            DatabaseMigrations.MIGRATION_18_19.migrate(connection.asSupportSqliteDatabase())

            for (tableName in listOf(
                "albums",
                "local_root_snapshots",
                "local_scan_audio_cache",
                "local_scan_sidecar_cache",
                "local_scan_lyrics_cache",
            )) {
                val expected = tableEntity(v19, tableName)
                assertEquals(
                    "Column mismatch on $tableName after v18->v19",
                    expectedColumnsFor(expected),
                    connection.tableColumns(tableName),
                )
                assertEquals(
                    "Index mismatch on $tableName after v18->v19",
                    expectedIndexNamesFor(expected),
                    connection.tableIndexNames(tableName),
                )
            }

            // Existing album preserved with null description & null tri-state isExplicit.
            connection.createStatement().use { stmt ->
                stmt.executeQuery(
                    "SELECT title, playCount, description, isExplicit FROM albums WHERE serverId = 'srv-v18' AND id = 'alb-1'",
                ).use { rs ->
                    assertTrue(rs.next())
                    assertEquals("Discovery", rs.getString(1))
                    assertEquals(12L, rs.getLong(2))
                    assertNull(rs.getObject(3))
                    assertNull(rs.getObject(4))
                }
            }

            // Existing snapshot preserved with empty-string configHash & revisionHash defaults.
            connection.createStatement().use { stmt ->
                stmt.executeQuery(
                    "SELECT uri, pendingReconnect, lastScannedAtEpochMs, configHash, revisionHash FROM local_root_snapshots WHERE serverId = 'local:main' AND rootId = 'root-1'",
                ).use { rs ->
                    assertTrue(rs.next())
                    assertEquals("file:///music", rs.getString(1))
                    assertEquals(0, rs.getInt(2))
                    assertEquals(1735000000000L, rs.getLong(3))
                    assertEquals("", rs.getString(4))
                    assertEquals("", rs.getString(5))
                }
            }

            // Tri-state isExplicit (1, 0, NULL) and description round-trip cleanly.
            connection.execute("UPDATE albums SET description = 'Liner notes', isExplicit = 1 WHERE id = 'alb-1'")
            connection.execute(
                """
                INSERT INTO albums (
                    serverId, id, title, displayArtist, genres, songCount, durationSec,
                    playCount, isStarred, isCompilation, discTitles, releaseTypes, description, isExplicit
                ) VALUES (
                    'srv-v18', 'alb-2', 'Clean Album', 'Artist', '[]', 10, 2000, 0, 0, 0, '{}', '[]', NULL, 0
                )
                """.trimIndent(),
            )
            connection.createStatement().use { stmt ->
                stmt.executeQuery("SELECT id, description, isExplicit FROM albums ORDER BY id").use { rs ->
                    assertTrue(rs.next())
                    assertEquals("alb-1", rs.getString(1))
                    assertEquals("Liner notes", rs.getString(2))
                    assertEquals(1, rs.getInt(3))
                    assertTrue(rs.next())
                    assertEquals("alb-2", rs.getString(1))
                    assertNull(rs.getObject(2))
                    assertEquals(0, rs.getInt(3))
                }
            }

            // All 3 new scan index tables accept inserts with (serverId, rootId, ...) composite PKs.
            connection.execute(
                """
                INSERT INTO local_scan_audio_cache
                    (serverId, rootId, uriString, sizeBytes, lastModifiedMs, encodingMarker, parserVersion, metadataJson, updatedAtMs)
                VALUES ('local:main', 'root-1', 'file:///music/01.flac', 1048576, 1735000000000, 'utf8', 2, '{"title":"One"}', 1735000001000)
                """.trimIndent(),
            )
            connection.execute(
                """
                INSERT INTO local_scan_sidecar_cache
                    (serverId, rootId, uriString, sizeBytes, lastModifiedMs, kind, parserVersion, payloadJson, updatedAtMs)
                VALUES ('local:main', 'root-1', 'file:///music/image.iso', 5000000, 1735000000000, 'iso', 1, '{"isSacd":false}', 1735000001000)
                """.trimIndent(),
            )
            connection.execute(
                """
                INSERT INTO local_scan_lyrics_cache
                    (serverId, rootId, songId, sourceKind, stampKey, sidecarUri, updatedAtMs)
                VALUES ('local:main', 'root-1', 'song-1', 'SIDECAR', '123:456', 'file:///music/01.lrc', 1735000001000)
                """.trimIndent(),
            )

            assertEquals(1, connection.countQuery("SELECT COUNT(*) FROM local_scan_audio_cache"))
            assertEquals(1, connection.countQuery("SELECT COUNT(*) FROM local_scan_sidecar_cache"))
            assertEquals(1, connection.countQuery("SELECT COUNT(*) FROM local_scan_lyrics_cache"))
            assertTrue(connection.metadata("PRAGMA foreign_key_check").isEmpty())
        }
    }

    @Test
    fun `full migration chain v1 through v19 matches every non-FTS table in exported 19 json`() {
        DriverManager.getConnection("jdbc:sqlite::memory:").use { connection ->
            val v1 = loadSchemaJson(1)
            val v19 = loadSchemaJson(19)
            connection.execute("PRAGMA foreign_keys = ON")
            connection.installSchema(v1)
            connection.execute(
                """
                INSERT INTO albums (
                    serverId, id, title, displayArtist, genres, songCount, durationSec,
                    playCount, isStarred, isCompilation, discTitles
                ) VALUES (
                    'srv-v1', 'alb-v1', 'Homework', 'Daft Punk', '["House"]', 16, 4440, 12, 1, 0, '{}'
                )
                """.trimIndent(),
            )

            val supportDb = connection.asSupportSqliteDatabase()
            for (migration in DatabaseMigrations.ALL) {
                migration.migrate(supportDb)
            }

            val v19Entities = v19.getValue("database").jsonObject.getValue("entities").jsonArray
            for (el in v19Entities) {
                val entity = el.jsonObject
                if (entity["ftsVersion"] != null) continue
                val tableName = entity.getValue("tableName").jsonPrimitive.content
                assertEquals(
                    "Column mismatch on $tableName after v1..v19 chain",
                    expectedColumnsFor(entity),
                    connection.tableColumns(tableName),
                )
                assertEquals(
                    "Index mismatch on $tableName after v1..v19 chain",
                    expectedIndexNamesFor(entity),
                    connection.tableIndexNames(tableName),
                )
            }
            assertEquals(1, connection.countQuery("SELECT COUNT(*) FROM albums WHERE id = 'alb-v1' AND description IS NULL AND isExplicit IS NULL"))
            assertTrue(connection.metadata("PRAGMA foreign_key_check").isEmpty())
        }
    }

    private fun loadSchemaJson(version: Int): JsonObject {
        val relative = "schemas/com.amplayer.navidrome.core.database.AmPlayerDatabase/$version.json"
        val file = listOf(File(relative), File("core/database/$relative")).firstOrNull { it.isFile }
            ?: error("Unable to locate Room schema $version.json from ${File(".").absolutePath}")
        return Json.parseToJsonElement(file.readText()).jsonObject
    }

    private fun tableEntity(schema: JsonObject, tableName: String): JsonObject =
        schema.getValue("database").jsonObject.getValue("entities").jsonArray
            .map { it.jsonObject }
            .first { it.getValue("tableName").jsonPrimitive.content == tableName }

    private fun expectedColumnsFor(entity: JsonObject): Map<String, Triple<String, Boolean, String?>> =
        entity.getValue("fields").jsonArray.associate { element ->
            val field = element.jsonObject
            val name = field.getValue("columnName").jsonPrimitive.content
            val affinity = field.getValue("affinity").jsonPrimitive.content
            val notNull = field["notNull"]?.jsonPrimitive?.content?.toBooleanStrict() ?: false
            val defaultValue = field["defaultValue"]?.jsonPrimitive?.content
            name to Triple(affinity, notNull, defaultValue)
        }

    private fun expectedIndexNamesFor(entity: JsonObject): Set<String> =
        entity["indices"]?.jsonArray
            ?.map { it.jsonObject.getValue("name").jsonPrimitive.content }
            ?.toSet()
            .orEmpty()

    private fun Connection.installSchema(schema: JsonObject) {
        val entities = schema.getValue("database").jsonObject.getValue("entities").jsonArray
        for (el in entities) {
            val entity = el.jsonObject
            if (entity["ftsVersion"] != null) continue
            val tableName = entity.getValue("tableName").jsonPrimitive.content
            execute(entity.getValue("createSql").jsonPrimitive.content.replace("\${TABLE_NAME}", tableName))
            entity["indices"]?.jsonArray?.forEach { idxEl ->
                val idx = idxEl.jsonObject
                execute(idx.getValue("createSql").jsonPrimitive.content.replace("\${TABLE_NAME}", tableName))
            }
        }
    }

    private fun Connection.tableColumns(tableName: String): Map<String, Triple<String, Boolean, String?>> {
        val columns = LinkedHashMap<String, Triple<String, Boolean, String?>>()
        createStatement().use { stmt ->
            stmt.executeQuery("PRAGMA table_info(`$tableName`)").use { rs ->
                while (rs.next()) {
                    columns[rs.getString("name")] = Triple(
                        rs.getString("type"),
                        rs.getInt("notnull") == 1,
                        rs.getString("dflt_value"),
                    )
                }
            }
        }
        return columns
    }

    private fun Connection.tableIndexNames(tableName: String): Set<String> {
        val names = LinkedHashSet<String>()
        createStatement().use { stmt ->
            stmt.executeQuery("PRAGMA index_list(`$tableName`)").use { rs ->
                while (rs.next()) {
                    val name = rs.getString("name")
                    if (!name.startsWith("sqlite_autoindex_")) names += name
                }
            }
        }
        return names
    }

    private fun Connection.countQuery(sql: String): Int =
        createStatement().use { stmt ->
            stmt.executeQuery(sql).use { rs ->
                rs.next()
                rs.getInt(1)
            }
        }

    private fun Connection.metadata(sql: String): List<String> {
        val rows = mutableListOf<String>()
        createStatement().use { stmt ->
            stmt.executeQuery(sql).use { rs ->
                while (rs.next()) rows += rs.getString(1)
            }
        }
        return rows
    }

    private fun Connection.execute(sql: String) {
        createStatement().use { it.execute(sql) }
    }

    private fun Connection.asSupportSqliteDatabase(): SupportSQLiteDatabase =
        Proxy.newProxyInstance(
            SupportSQLiteDatabase::class.java.classLoader,
            arrayOf(SupportSQLiteDatabase::class.java),
        ) { _, method, args ->
            when (method.name) {
                "execSQL" -> {
                    val sql = args[0] as String
                    if (args.size == 1) {
                        execute(sql)
                    } else {
                        prepareStatement(sql).use { ps ->
                            @Suppress("UNCHECKED_CAST")
                            (args[1] as Array<Any?>).forEachIndexed { idx, value -> ps.setObject(idx + 1, value) }
                            ps.executeUpdate()
                        }
                    }
                    null
                }
                "beginTransaction", "beginTransactionNonExclusive", "setTransactionSuccessful", "endTransaction" -> null
                "inTransaction" -> false
                "isOpen" -> !isClosed
                else -> throw UnsupportedOperationException("Unsupported SupportSQLiteDatabase method: ${method.name}")
            }
        } as SupportSQLiteDatabase
}
