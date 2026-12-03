package com.amplayer.navidrome.core.database.migration

import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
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

            val actualColumns = LinkedHashMap<String, Pair<String, Boolean>>()
            connection.createStatement().use { stmt ->
                stmt.executeQuery("PRAGMA table_info('albums')").use { rs ->
                    while (rs.next()) {
                        val name = rs.getString("name")
                        val type = rs.getString("type")
                        val notNull = rs.getInt("notnull") == 1
                        actualColumns[name] = type to notNull
                    }
                }
            }
            val expectedColumns = v7Albums.getValue("fields").jsonArray.associate { elem ->
                val obj = elem.jsonObject
                val colName = obj.getValue("columnName").jsonPrimitive.content
                val affinity = obj.getValue("affinity").jsonPrimitive.content
                val notNull = obj["notNull"]?.jsonPrimitive?.content?.toBoolean() ?: false
                colName to (affinity to notNull)
            }
            assertEquals(expectedColumns, actualColumns)
            assertEquals("TEXT" to false, actualColumns["copyright"])
        }
    }

    @Test
    fun `DatabaseMigrations ALL includes contiguous chain from v1 through v7`() {
        val pairs = DatabaseMigrations.ALL.map { it.startVersion to it.endVersion }
        assertEquals(
            listOf(1 to 2, 2 to 3, 3 to 4, 4 to 5, 5 to 6, 6 to 7),
            pairs,
        )
    }

    @Test
    fun `full schema v1 to v7 migration chain preserves v1 songs and matches every v7 table schema`() {
        DriverManager.getConnection("jdbc:sqlite::memory:").use { connection ->
            val v1Schema = loadSchemaJson(1)
            val v7Schema = loadSchemaJson(7)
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
            for (migration in DatabaseMigrations.ALL) {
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

            // Every non-FTS table in v7.json must exist with exact column names, types, and nullability.
            val v7Entities = v7Schema.getValue("database").jsonObject.getValue("entities").jsonArray
            for (entityElem in v7Entities) {
                val obj = entityElem.jsonObject
                if (obj.containsKey("ftsVersion")) continue
                val tableName = obj.getValue("tableName").jsonPrimitive.content
                val actualColumns = connection.tableColumns(tableName)
                val expectedColumns = obj.getValue("fields").jsonArray.associate { elem ->
                    val field = elem.jsonObject
                    val colName = field.getValue("columnName").jsonPrimitive.content
                    val affinity = field.getValue("affinity").jsonPrimitive.content
                    val notNull = field["notNull"]?.jsonPrimitive?.content?.toBoolean() ?: false
                    colName to (affinity to notNull)
                }
                assertEquals("Schema mismatch on table $tableName after v1->v7 migration", expectedColumns, actualColumns)
            }
        }
    }

    @Test
    fun `full schema v6 to v7 migration preserves ordered device playlist and album metadata`() {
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

            DatabaseMigrations.MIGRATION_6_7.migrate(connection.asSupportSqliteDatabase())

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

    private fun Connection.installSchema(schema: kotlinx.serialization.json.JsonObject) {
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

    private fun loadSchemaJson(version: Int) = Json.parseToJsonElement(
        checkNotNull(
            DatabaseMigrationsTest::class.java.getResource(
                "/com.amplayer.navidrome.core.database.AmPlayerDatabase/$version.json",
            ),
        ).readText(),
    ).jsonObject

    private fun tableEntity(schema: kotlinx.serialization.json.JsonObject, tableName: String) =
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
