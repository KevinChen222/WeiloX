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
