package com.amplayer.navidrome.core.database.migration

import androidx.sqlite.db.SupportSQLiteDatabase
import com.amplayer.navidrome.core.database.converter.DatabaseConverters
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
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM SQLite-JDBC verification for Room v14 -> v15 (`albums.releaseTypes TEXT NOT NULL DEFAULT '[]'`),
 * full v1 -> v15 schema chain parity against exported `15.json`, and `DatabaseConverters` alignment.
 */
class Migration14To15Test {

    @Test
    fun `migration 14 to 15 preserves v14 data and adds non-null releaseTypes matching 15 json and DatabaseConverters`() {
        DriverManager.getConnection("jdbc:sqlite::memory:").use { connection ->
            val v14 = loadSchemaJson(14)
            val v15 = loadSchemaJson(15)
            connection.execute("PRAGMA foreign_keys = ON")
            connection.installSchema(v14)

            connection.execute(
                """
                INSERT INTO artists (serverId, id, name, albumCount, isStarred, roles, sourcePayloadJson)
                VALUES ('server-a', 'art-14', 'Daft Punk', 4, 1, '["artist"]', '{"k":"v"}')
                """.trimIndent(),
            )
            connection.execute(
                """
                INSERT INTO albums (
                    serverId, id, title, displayArtist, artistId, genres, songCount, durationSec,
                    playCount, isStarred, isCompilation, discTitles, copyright, sourcePayloadJson
                ) VALUES (
                    'server-a', 'alb-14', 'Alive 2007', 'Daft Punk', 'art-14', '["Electronic"]',
                    13, 5040, 21, 1, 0, '{}', '℗ 2007 Daft Life Ltd.', '{"opaque":1}'
                )
                """.trimIndent(),
            )
            connection.execute(
                """
                INSERT INTO album_artist_cross_ref (serverId, albumId, artistId, artistName, role, position)
                VALUES ('server-a', 'alb-14', 'art-14', 'Daft Punk', 'ALBUM_ARTIST', 0)
                """.trimIndent(),
            )
            connection.execute(
                """
                INSERT INTO songs (
                    serverId, id, title, albumId, albumTitle, displayArtist, artistId, discNumber,
                    durationMs, sizeBytes, playCount, isStarred, isExplicit, composers,
                    relativeDirectoryPath, fileName, isHiRes, bpm, playedAtEpochMs, sourcePayloadJson
                ) VALUES (
                    'server-a', 'song-14', 'Robot Rock / Oh Yeah', 'alb-14', 'Alive 2007', 'Daft Punk',
                    'art-14', 1, 387000, 12345, 9, 1, 0, '[]', '', '01.flac', 0, 118, 1733550000000, '{"s":1}'
                )
                """.trimIndent(),
            )

            DatabaseMigrations.MIGRATION_14_15.migrate(connection.asSupportSqliteDatabase())

            val expectedAlbums = tableEntity(v15, "albums")
            val actualCols = connection.tableColumns("albums")
            assertEquals("Column mismatch on albums", expectedColumnsFor(expectedAlbums), actualCols)
            assertEquals(Triple("TEXT", true, "'[]'"), actualCols["releaseTypes"])
            assertEquals(
                "Indices mismatch on albums",
                expectedIndexNamesFor(expectedAlbums),
                connection.tableIndexNames("albums"),
            )

            val converters = DatabaseConverters()
            connection.queryRow(
                "SELECT title, playCount, isStarred, copyright, sourcePayloadJson, releaseTypes FROM albums WHERE id = 'alb-14'",
            ) { rs ->
                assertEquals("Alive 2007", rs.getString(1))
                assertEquals(21L, rs.getLong(2))
                assertEquals(1, rs.getInt(3))
                assertEquals("℗ 2007 Daft Life Ltd.", rs.getString(4))
                assertEquals("""{"opaque":1}""", rs.getString(5))
                val rawReleaseTypes = rs.getString(6)
                assertEquals(converters.fromStringList(emptyList()), rawReleaseTypes)
                assertEquals(emptyList<String>(), converters.toStringList(rawReleaseTypes))
            }

            // Round-trip multi-value releaseTypes via DatabaseConverters format
            val encodedLive = converters.fromStringList(listOf("album", "live"))
            connection.prepareStatement("UPDATE albums SET releaseTypes = ? WHERE id = 'alb-14'").use { ps ->
                ps.setString(1, encodedLive)
                ps.executeUpdate()
            }
            connection.queryRow("SELECT releaseTypes FROM albums WHERE id = 'alb-14'") { rs ->
                assertEquals(listOf("album", "live"), converters.toStringList(rs.getString(1)))
            }

            // Related tables remain intact and pass foreign key checks
            connection.queryRow("SELECT title, artistId FROM songs WHERE id = 'song-14'") { rs ->
                assertEquals("Robot Rock / Oh Yeah", rs.getString(1))
                assertEquals("art-14", rs.getString(2))
            }
            assertTrue(connection.metadata("PRAGMA foreign_key_check").isEmpty())
        }
    }

    @Test
    fun `full migration chain v1 through v15 matches every non-FTS table in exported 15 json`() {
        DriverManager.getConnection("jdbc:sqlite::memory:").use { connection ->
            val v1 = loadSchemaJson(1)
            val v15 = loadSchemaJson(15)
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
            for (migration in DatabaseMigrations.ALL.filter { it.endVersion <= 15 }) {
                migration.migrate(supportDb)
            }

            connection.queryRow("SELECT title, releaseTypes FROM albums WHERE id = 'alb-v1'") { rs ->
                assertEquals("Homework", rs.getString(1))
                assertEquals("[]", rs.getString(2))
            }

            val v15Entities = v15.getValue("database").jsonObject.getValue("entities").jsonArray
            for (entityElem in v15Entities) {
                val obj = entityElem.jsonObject
                if (obj.containsKey("ftsVersion")) continue
                val tableName = obj.getValue("tableName").jsonPrimitive.content
                assertEquals(
                    "Schema mismatch on $tableName after v1->v15 migration",
                    expectedColumnsFor(obj),
                    connection.tableColumns(tableName),
                )
                assertEquals(
                    "Index mismatch on $tableName after v1->v15 migration",
                    expectedIndexNamesFor(obj),
                    connection.tableIndexNames(tableName),
                )
            }
            assertTrue(connection.metadata("PRAGMA foreign_key_check").isEmpty())
        }
    }

    private fun loadSchemaJson(version: Int): JsonObject {
        val candidates = listOf(
            File("schemas/com.amplayer.navidrome.core.database.AmPlayerDatabase/$version.json"),
            File("core/database/schemas/com.amplayer.navidrome.core.database.AmPlayerDatabase/$version.json"),
        )
        val file = candidates.firstOrNull { it.isFile }
            ?: error("Unable to locate Room schema $version.json from cwd=${File(".").absolutePath}")
        return Json.parseToJsonElement(file.readText()).jsonObject
    }

    private fun tableEntity(schema: JsonObject, tableName: String): JsonObject =
        schema.getValue("database").jsonObject
            .getValue("entities").jsonArray
            .map { it.jsonObject }
            .first { it.getValue("tableName").jsonPrimitive.content == tableName }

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

    private fun Connection.execute(sql: String) {
        createStatement().use { it.execute(sql) }
    }

    private fun Connection.queryRow(sql: String, verify: (java.sql.ResultSet) -> Unit) {
        createStatement().use { stmt ->
            stmt.executeQuery(sql).use { rs ->
                assertTrue("Expected row for: $sql", rs.next())
                verify(rs)
            }
        }
    }

    private fun Connection.metadata(sql: String): List<List<String>> = createStatement().use { stmt ->
        stmt.executeQuery(sql).use { rs ->
            buildList {
                val cols = rs.metaData.columnCount
                while (rs.next()) add((1..cols).map { rs.getString(it).orEmpty() })
            }
        }
    }

    private fun Connection.tableColumns(tableName: String): Map<String, Triple<String, Boolean, String?>> {
        val columns = LinkedHashMap<String, Triple<String, Boolean, String?>>()
        createStatement().use { stmt ->
            stmt.executeQuery("PRAGMA table_info('$tableName')").use { rs ->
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
            stmt.executeQuery("PRAGMA index_list('$tableName')").use { rs ->
                while (rs.next()) {
                    val name = rs.getString("name")
                    if (!name.startsWith("sqlite_autoindex_")) names += name
                }
            }
        }
        return names
    }

    private fun expectedColumnsFor(entityObj: JsonObject): Map<String, Triple<String, Boolean, String?>> =
        entityObj.getValue("fields").jsonArray.associate { elem ->
            val field = elem.jsonObject
            val colName = field.getValue("columnName").jsonPrimitive.content
            val affinity = field.getValue("affinity").jsonPrimitive.content
            val notNull = field["notNull"]?.jsonPrimitive?.content?.toBoolean() ?: false
            val defaultValue = field["defaultValue"]?.jsonPrimitive?.content
            colName to Triple(affinity, notNull, defaultValue)
        }

    private fun expectedIndexNamesFor(entityObj: JsonObject): Set<String> =
        entityObj["indices"]?.jsonArray.orEmpty()
            .map { it.jsonObject.getValue("name").jsonPrimitive.content }
            .toSet()

    private fun Connection.asSupportSqliteDatabase(): SupportSQLiteDatabase = Proxy.newProxyInstance(
        SupportSQLiteDatabase::class.java.classLoader,
        arrayOf(SupportSQLiteDatabase::class.java),
    ) { _, method, args ->
        when (method.name) {
            "execSQL" -> {
                val sql = args[0] as String
                execute(sql)
                null
            }
            else -> throw UnsupportedOperationException("Unexpected SupportSQLiteDatabase.${method.name}")
        }
    } as SupportSQLiteDatabase
}
