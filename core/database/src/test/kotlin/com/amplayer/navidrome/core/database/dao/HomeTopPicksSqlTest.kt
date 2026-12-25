package com.amplayer.navidrome.core.database.dao

import java.io.File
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
 * JVM SQLite-JDBC verification of [HomeTopPicksSql] against exported Room v17 schema:
 * - Enforces serverId & musicFolderId isolation and `<= 200` candidate cap in signal-priority order.
 * - Aggregates per-album song ratings, starred counts, song playCount sums, and `durationPlayedMs >= 30_000`
 *   recent 30d effective plays + 24h plays accurately.
 */
class HomeTopPicksSqlTest {

    @Test
    fun `candidate id query enforces cap, server isolation, folder filter, and deterministic daily seed`() {
        DriverManager.getConnection("jdbc:sqlite::memory:").use { conn ->
            conn.installV17Schema()
            val nowMs = 1_740_000_000_000L
            val since30dMs = nowMs - 30L * 24L * 60L * 60L * 1_000L

            // Seed 260 albums on local:1 plus 10 on local:2 to verify cap <= 200 and server isolation.
            for (i in 1..260) {
                val folder = if (i <= 240) "f1" else "f2"
                val isStarred = if (i == 235) 1 else 0
                val playCount = if (i == 236) 50L else 0L
                val createdAt = nowMs - (300 - i) * 1000L
                conn.execute(
                    """
                    INSERT INTO albums (serverId, id, title, displayArtist, coverArtId, genres, songCount, durationSec,
                        playCount, isStarred, starredAtEpochMs, createdAtEpochMs, isCompilation, discTitles, musicFolderId, releaseTypes)
                    VALUES ('local:1', 'alb-$i', 'Album $i', 'Artist $i', 'cov-$i', '["Jazz"]', 10, 2400,
                        $playCount, $isStarred, ${if (isStarred == 1) nowMs else "NULL"}, $createdAt, 0, '{}', '$folder', '[]')
                    """.trimIndent(),
                )
            }
            for (i in 1..10) {
                conn.execute(
                    """
                    INSERT INTO albums (serverId, id, title, displayArtist, coverArtId, genres, songCount, durationSec,
                        playCount, isStarred, createdAtEpochMs, isCompilation, discTitles, releaseTypes)
                    VALUES ('local:2', 'other-$i', 'Other $i', 'Other Artist', 'cov-o-$i', '[]', 8, 1800, 100, 1, $nowMs, 0, '{}', '[]')
                    """.trimIndent(),
                )
            }
            // High-rated song in alb-237 & recent history in alb-238 must be prioritized into the 200 window.
            conn.execute(
                """
                INSERT INTO songs (serverId, id, title, albumId, displayArtist, discNumber, durationMs, sizeBytes,
                    playCount, isStarred, userRating, musicFolderId, isExplicit, composers, relativeDirectoryPath, fileName, isHiRes)
                VALUES ('local:1', 's-rated', 'Rated Track', 'alb-237', 'Artist 237', 1, 200000, 1024,
                    0, 0, 5, 'f1', 0, '[]', '', 'r.flac', 0)
                """.trimIndent(),
            )
            conn.execute(
                """
                INSERT INTO songs (serverId, id, title, albumId, displayArtist, discNumber, durationMs, sizeBytes,
                    playCount, isStarred, userRating, musicFolderId, isExplicit, composers, relativeDirectoryPath, fileName, isHiRes)
                VALUES ('local:1', 's-hist', 'Hist Track', 'alb-238', 'Artist 238', 1, 200000, 1024,
                    1, 0, NULL, 'f1', 0, '[]', '', 'h.flac', 0)
                """.trimIndent(),
            )
            conn.execute(
                "INSERT INTO listening_history (serverId, songId, playedAtEpochMs, durationPlayedMs) VALUES ('local:1', 's-hist', ${nowMs - 3600_000L}, 120000)",
            )

            val allIds = conn.queryCandidateIds("local:1", null, since30dMs, dailySeed = 20100L, maxCandidates = 200)
            assertEquals(200, allIds.size)
            assertEquals(200, allIds.toSet().size)
            assertTrue(allIds.none { it.startsWith("other-") })
            assertTrue("Starred album must enter candidate cap", "alb-235" in allIds)
            assertTrue("High-play album must enter candidate cap", "alb-236" in allIds)
            assertTrue("High-rated album must enter candidate cap", "alb-237" in allIds)
            assertTrue("Recent-history album must enter candidate cap", "alb-238" in allIds)

            // Same dailySeed returns identical list; musicFolderId="f2" isolates only f2 albums.
            assertEquals(allIds, conn.queryCandidateIds("local:1", null, since30dMs, dailySeed = 20100L, maxCandidates = 200))
            val f2Ids = conn.queryCandidateIds("local:1", "f2", since30dMs, dailySeed = 20100L, maxCandidates = 200)
            assertEquals(20, f2Ids.size)
            assertTrue(f2Ids.all { it.removePrefix("alb-").toInt() in 241..260 })
        }
    }

    @Test
    fun `song and history aggregate queries filter effective 30d plays at 30s threshold and isolate servers`() {
        DriverManager.getConnection("jdbc:sqlite::memory:").use { conn ->
            conn.installV17Schema()
            val nowMs = 1_740_000_000_000L
            val since30dMs = nowMs - 30L * 24L * 60L * 60L * 1_000L
            val since24hMs = nowMs - 24L * 60L * 60L * 1_000L

            conn.execute(
                """
                INSERT INTO albums (serverId, id, title, displayArtist, genres, songCount, durationSec,
                    playCount, isStarred, isCompilation, discTitles, releaseTypes)
                VALUES ('local:1', 'alb-1', 'Test Album', 'Artist', '[]', 3, 600, 0, 0, 0, '{}', '[]')
                """.trimIndent(),
            )
            conn.execute(
                """
                INSERT INTO songs (serverId, id, title, albumId, displayArtist, discNumber, durationMs, sizeBytes,
                    playCount, isStarred, userRating, isExplicit, composers, relativeDirectoryPath, fileName, isHiRes, playedAtEpochMs)
                VALUES
                    ('local:1', 's1', 'T1', 'alb-1', 'Artist', 1, 200000, 1024, 5, 1, 5, 0, '[]', '', '1.flac', 0, ${nowMs - 10_000L}),
                    ('local:1', 's2', 'T2', 'alb-1', 'Artist', 1, 200000, 1024, 2, 0, 4, 0, '[]', '', '2.flac', 0, NULL),
                    ('local:1', 's3', 'T3', 'alb-1', 'Artist', 1, 200000, 1024, 0, 0, 2, 0, '[]', '', '3.flac', 0, NULL)
                """.trimIndent(),
            )
            // 1 effective play within 24h (45s), 1 effective play 10d ago (30s exact), 1 short skip (10s -> ignored for 30d), 1 old play (40d ago -> ignored for 30d)
            conn.execute(
                """
                INSERT INTO listening_history (serverId, songId, playedAtEpochMs, durationPlayedMs) VALUES
                    ('local:1', 's1', ${nowMs - 60_000L}, 45000),
                    ('local:1', 's2', ${nowMs - 10L * 24L * 60L * 60L * 1_000L}, 30000),
                    ('local:1', 's3', ${nowMs - 2L * 60L * 60L * 1_000L}, 10000),
                    ('local:1', 's1', ${nowMs - 40L * 24L * 60L * 60L * 1_000L}, 180000)
                """.trimIndent(),
            )

            val songSql = HomeTopPicksSql.SELECT_SONG_AGGREGATES_BY_ALBUM_IDS_SQL
                .replace(":serverId", "?")
                .replace("(:albumIds)", "(?)")
            conn.prepareStatement(songSql).use { ps ->
                ps.setString(1, "local:1")
                ps.setString(2, "alb-1")
                ps.executeQuery().use { rs ->
                    assertTrue(rs.next())
                    assertEquals("alb-1", rs.getString("albumId"))
                    assertEquals(3, rs.getInt("trackedSongCount"))
                    assertEquals(3, rs.getInt("ratedSongCount"))
                    assertEquals(11, rs.getInt("ratingSum"))
                    assertEquals(2, rs.getInt("highRatedSongCount"))
                    assertEquals(1, rs.getInt("lowRatedSongCount"))
                    assertEquals(1, rs.getInt("starredSongCount"))
                    assertEquals(7L, rs.getLong("songPlayCountSum"))
                    assertEquals(nowMs - 10_000L, rs.getLong("maxSongPlayedAtEpochMs"))
                }
            }

            val histSql = HomeTopPicksSql.SELECT_HISTORY_AGGREGATES_BY_ALBUM_IDS_SQL
                .replace(":since30dMs", "?")
                .replace(":since24hMs", "?")
                .replace(":serverId", "?")
                .replace("(:albumIds)", "(?)")
            conn.prepareStatement(histSql).use { ps ->
                ps.setLong(1, since30dMs)
                ps.setLong(2, since24hMs)
                ps.setString(3, "local:1")
                ps.setString(4, "alb-1")
                ps.executeQuery().use { rs ->
                    assertTrue(rs.next())
                    assertEquals("alb-1", rs.getString("albumId"))
                    assertEquals(2, rs.getInt("recent30dEffectivePlays"))
                    assertEquals(2, rs.getInt("recent24hPlays"))
                    assertEquals(nowMs - 60_000L, rs.getLong("maxHistoryPlayedAtEpochMs"))
                }
            }
        }
    }

    private fun Connection.queryCandidateIds(
        serverId: String,
        musicFolderId: String?,
        since30dMs: Long,
        dailySeed: Long,
        maxCandidates: Int,
    ): List<String> {
        val raw = HomeTopPicksSql.SELECT_CANDIDATE_ALBUM_IDS_SQL
        val paramOrder = mutableListOf<String>()
        val jdbcSql = Regex(":([A-Za-z0-9_]+)").replace(raw) { m ->
            paramOrder += m.groupValues[1]
            "?"
        }
        return prepareStatement(jdbcSql).use { ps ->
            paramOrder.forEachIndexed { idx, name ->
                when (name) {
                    "serverId" -> ps.setString(idx + 1, serverId)
                    "musicFolderId" -> if (musicFolderId == null) ps.setNull(idx + 1, java.sql.Types.VARCHAR) else ps.setString(idx + 1, musicFolderId)
                    "since30dMs" -> ps.setLong(idx + 1, since30dMs)
                    "dailySeed" -> ps.setLong(idx + 1, dailySeed)
                    "maxCandidates" -> ps.setInt(idx + 1, maxCandidates)
                    else -> error("Unknown SQL param: $name")
                }
            }
            ps.executeQuery().use { rs ->
                buildList {
                    while (rs.next()) add(rs.getString(1))
                }
            }
        }
    }

    private fun Connection.installV17Schema() {
        val candidates = listOf(
            File("schemas/com.amplayer.navidrome.core.database.AmPlayerDatabase/17.json"),
            File("core/database/schemas/com.amplayer.navidrome.core.database.AmPlayerDatabase/17.json"),
        )
        val file = candidates.firstOrNull(File::exists) ?: error("Missing 17.json")
        val schema: JsonObject = Json.parseToJsonElement(file.readText()).jsonObject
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
}
