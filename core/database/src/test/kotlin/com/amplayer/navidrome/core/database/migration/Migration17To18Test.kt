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
 * JVM SQLite-JDBC verification for Room v17 -> v18 (`pending_scrobbles` rich playback metrics,
 * song snapshot, source context, and crash-safe draft columns + sessionKey index) and full v1 -> v18 parity.
 */
class Migration17To18Test {

    @Test
    fun `migration 17 to 18 preserves legacy pending_scrobbles rows with null defaults and matches exported 18 json`() {
        DriverManager.getConnection("jdbc:sqlite::memory:").use { connection ->
            val v17 = loadSchemaJson(17)
            val v18 = loadSchemaJson(18)
            connection.execute("PRAGMA foreign_keys = ON")
            connection.installSchema(v17)

            connection.execute(
                """
                INSERT INTO pending_scrobbles (serverId, songId, playedAtEpochMs, retryCount)
                VALUES ('plugin:weilox.navidrome@home', 'legacy-song-1', 1735000000000, 2)
                """.trimIndent(),
            )
            connection.execute(
                """
                INSERT INTO pending_scrobbles (serverId, songId, playedAtEpochMs, retryCount)
                VALUES ('plugin:weilox.navidrome@home', 'legacy-song-2', 1735000100000, 0)
                """.trimIndent(),
            )

            DatabaseMigrations.MIGRATION_17_18.migrate(connection.asSupportSqliteDatabase())

            val expectedTable = tableEntity(v18, "pending_scrobbles")
            assertEquals(
                "pending_scrobbles columns must match 18.json",
                expectedColumnsFor(expectedTable),
                connection.tableColumns("pending_scrobbles"),
            )
            assertEquals(
                "pending_scrobbles indices must match 18.json",
                expectedIndexNamesFor(expectedTable),
                connection.tableIndexNames("pending_scrobbles"),
            )

            // Verify legacy rows survived intact with nullable defaults and isDraft = 0.
            connection.createStatement().use { stmt ->
                stmt.executeQuery(
                    """
                    SELECT serverId, songId, playedAtEpochMs, retryCount,
                           songSnapshotJson, startedAtEpochMs, endedAtEpochMs, playedDurationMs,
                           durationMs, startPositionMs, endPositionMs, playbackSpeed,
                           endReason, eventType, mediaType, sourceContextJson,
                           isOfflinePlayback, sessionKey, isDraft
                    FROM pending_scrobbles
                    WHERE songId = 'legacy-song-1'
                    """.trimIndent(),
                ).use { rs ->
                    assertTrue(rs.next())
                    assertEquals("plugin:weilox.navidrome@home", rs.getString(1))
                    assertEquals("legacy-song-1", rs.getString(2))
                    assertEquals(1735000000000L, rs.getLong(3))
                    assertEquals(2, rs.getInt(4))
                    for (col in 5..18) {
                        assertNull("Expected NULL for new nullable column #$col", rs.getObject(col))
                    }
                    assertEquals(0, rs.getInt(19))
                }
            }

            // Verify inserting a full v18 rich scrobble row succeeds.
            connection.execute(
                """
                INSERT INTO pending_scrobbles (
                    serverId, songId, playedAtEpochMs, retryCount,
                    songSnapshotJson, startedAtEpochMs, endedAtEpochMs, playedDurationMs,
                    durationMs, startPositionMs, endPositionMs, playbackSpeed,
                    endReason, eventType, mediaType, sourceContextJson,
                    isOfflinePlayback, sessionKey, isDraft
                ) VALUES (
                    'plugin:demo@1', 'tr_9', 1735000200000, 0,
                    '{"id":"tr_9","title":"Demo"}', 1735000200000, 1735000380000, 180000,
                    200000, 0, 180000, 1.0,
                    'completed', 'ended', 'song', '{"type":"album","sourceId":"alb_1"}',
                    1, 'tr_9:1735000200000', 0
                )
                """.trimIndent(),
            )
            connection.createStatement().use { stmt ->
                stmt.executeQuery("SELECT COUNT(*) FROM pending_scrobbles").use { rs ->
                    assertTrue(rs.next())
                    assertEquals(3, rs.getInt(1))
                }
            }
            assertTrue(connection.metadata("PRAGMA foreign_key_check").isEmpty())
        }
    }

    @Test
    fun `full migration chain v1 through v18 matches every non-FTS table in exported 18 json`() {
        DriverManager.getConnection("jdbc:sqlite::memory:").use { connection ->
            val v1 = loadSchemaJson(1)
            val v18 = loadSchemaJson(18)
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
            for (migration in DatabaseMigrations.ALL.filter { it.endVersion <= 18 }) {
                migration.migrate(supportDb)
            }

            val v18Entities = v18.getValue("database").jsonObject.getValue("entities").jsonArray
            for (el in v18Entities) {
                val entity = el.jsonObject
                if (entity["ftsVersion"] != null) continue
                val tableName = entity.getValue("tableName").jsonPrimitive.content
                assertEquals(
                    "Column mismatch on $tableName after v1..v18 chain",
                    expectedColumnsFor(entity),
                    connection.tableColumns(tableName),
                )
                assertEquals(
                    "Index mismatch on $tableName after v1..v18 chain",
                    expectedIndexNamesFor(entity),
                    connection.tableIndexNames(tableName),
                )
            }

            connection.execute(
                """
                INSERT INTO pending_scrobbles (serverId, songId, playedAtEpochMs, retryCount)
                VALUES ('srv-v1', 'song-v1', 1700000000000, 1)
                """.trimIndent(),
            )
            connection.createStatement().use { stmt ->
                stmt.executeQuery("SELECT songId, retryCount, isDraft FROM pending_scrobbles WHERE serverId = 'srv-v1'").use { rs ->
                    assertTrue(rs.next())
                    assertEquals("song-v1", rs.getString(1))
                    assertEquals(1, rs.getInt(2))
                    assertEquals(0, rs.getInt(3))
                }
            }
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
