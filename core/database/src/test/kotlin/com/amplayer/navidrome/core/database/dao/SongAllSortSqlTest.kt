package com.amplayer.navidrome.core.database.dao

import com.amplayer.navidrome.core.database.repository.resolveSongInitialOffset
import com.amplayer.navidrome.core.model.LibrarySongSortOrder
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.SongSortComparators
import java.sql.Connection
import java.sql.DriverManager
import java.sql.Types
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SongAllSortSqlTest {

    @Test
    fun `all five LibrarySongSortOrder SQL queries match Kotlin comparators and isolate servers`() {
        DriverManager.getConnection("jdbc:sqlite::memory:").use { connection ->
            connection.createSongSchema()

            val serverA = ServerId("server-a")
            val songsA = listOf(
                Song(
                    id = "s-1",
                    serverId = serverA,
                    title = "Zebra",
                    albumTitle = "Album B",
                    displayArtist = "Alpha Artist",
                    discNumber = 1,
                    trackNumber = 2,
                    year = 2020,
                    durationMs = 180_000L,
                    createdAtEpochMs = 1_000L,
                ),
                Song(
                    id = "s-2",
                    serverId = serverA,
                    title = "alpha",
                    albumTitle = "Album A",
                    displayArtist = "Beta Artist",
                    discNumber = 1,
                    trackNumber = 1,
                    year = null,
                    durationMs = 310_000L,
                    createdAtEpochMs = null,
                ),
                Song(
                    id = "s-3",
                    serverId = serverA,
                    title = "Middle",
                    albumTitle = "Album B",
                    displayArtist = "Alpha Artist",
                    discNumber = 1,
                    trackNumber = 1,
                    year = 2024,
                    durationMs = 240_000L,
                    createdAtEpochMs = 5_000L,
                ),
                Song(
                    id = "s-4",
                    serverId = serverA,
                    title = "Zero Year",
                    albumTitle = null,
                    displayArtist = "Charlie",
                    discNumber = 2,
                    trackNumber = null,
                    year = 0,
                    durationMs = 240_000L,
                    createdAtEpochMs = 0L,
                ),
                Song(
                    id = "s-5",
                    serverId = serverA,
                    title = "Encore",
                    albumTitle = "Album B",
                    displayArtist = "Alpha Artist",
                    discNumber = 2,
                    trackNumber = 1,
                    year = 2024,
                    durationMs = 95_000L,
                    createdAtEpochMs = 3_000L,
                ),
            )
            val otherServerSong = Song(
                id = "s-other",
                serverId = ServerId("server-b"),
                title = "AAA Other Server",
                displayArtist = "AAA Artist",
                year = 2030,
                durationMs = 999_000L,
                createdAtEpochMs = 99_999L,
            )

            connection.insertSongs(songsA + otherServerSong)

            val queries = mapOf(
                LibrarySongSortOrder.TITLE_ASC to """
                    SELECT id FROM songs
                    WHERE serverId = ?
                    ORDER BY title COLLATE NOCASE ASC, displayArtist COLLATE NOCASE ASC, id ASC
                """.trimIndent(),
                LibrarySongSortOrder.ARTIST_ASC to """
                    SELECT id FROM songs
                    WHERE serverId = ?
                    ORDER BY displayArtist COLLATE NOCASE ASC,
                             COALESCE(albumTitle, '') COLLATE NOCASE ASC,
                             discNumber ASC,
                             COALESCE(trackNumber, 2147483647) ASC,
                             title COLLATE NOCASE ASC,
                             id ASC
                """.trimIndent(),
                LibrarySongSortOrder.RECENTLY_ADDED to """
                    SELECT id FROM songs
                    WHERE serverId = ?
                    ORDER BY CASE WHEN createdAtEpochMs IS NOT NULL AND createdAtEpochMs > 0 THEN 0 ELSE 1 END ASC,
                             COALESCE(createdAtEpochMs, 0) DESC,
                             title COLLATE NOCASE ASC,
                             id ASC
                """.trimIndent(),
                LibrarySongSortOrder.RELEASE_YEAR_DESC to """
                    SELECT id FROM songs
                    WHERE serverId = ?
                    ORDER BY CASE WHEN year IS NOT NULL AND year > 0 THEN 0 ELSE 1 END ASC,
                             COALESCE(year, 0) DESC,
                             title COLLATE NOCASE ASC,
                             id ASC
                """.trimIndent(),
                LibrarySongSortOrder.DURATION_DESC to """
                    SELECT id FROM songs
                    WHERE serverId = ?
                    ORDER BY durationMs DESC, title COLLATE NOCASE ASC, id ASC
                """.trimIndent(),
            )

            queries.forEach { (sortOrder, sql) ->
                val sqlIds = connection.querySongIds(sql, serverA.value)
                val expectedIds = SongSortComparators.sortSongs(songsA, sortOrder).map { it.id }
                assertEquals("Mismatch for $sortOrder", expectedIds, sqlIds)
            }
        }
    }

    @Test
    fun `initial letter SQLite offset queries match TITLE_ASC and ARTIST_ASC paging order without full-table load`() = runBlocking {
        DriverManager.getConnection("jdbc:sqlite::memory:").use { connection ->
            connection.createSongSchema()

            val serverA = ServerId("server-a")
            val songsA = listOf(
                Song(id = "s-num", serverId = serverA, title = "1989", displayArtist = "007 Band"),
                Song(id = "s-a1", serverId = serverA, title = "Alpha", displayArtist = "Charlie"),
                Song(id = "s-a2", serverId = serverA, title = "apple", displayArtist = "alpha artist"),
                Song(id = "s-b", serverId = serverA, title = "Bravo", displayArtist = "Beta"),
                Song(id = "s-d", serverId = serverA, title = "Delta", displayArtist = "Delta Artist"),
                Song(id = "s-cjk", serverId = serverA, title = "晴天", displayArtist = "周杰伦"),
            )
            val otherServerSong = Song(
                id = "s-other",
                serverId = ServerId("server-b"),
                title = "AAA Other",
                displayArtist = "AAA Other Artist",
            )
            connection.insertSongs(songsA + otherServerSong)

            val orderedByTitle = connection.querySongIds(
                """
                SELECT id FROM songs
                WHERE serverId = ?
                ORDER BY title COLLATE NOCASE ASC, displayArtist COLLATE NOCASE ASC, id ASC
                """.trimIndent(),
                serverA.value,
            )
            val orderedByArtist = connection.querySongIds(
                """
                SELECT id FROM songs
                WHERE serverId = ?
                ORDER BY displayArtist COLLATE NOCASE ASC,
                         COALESCE(albumTitle, '') COLLATE NOCASE ASC,
                         discNumber ASC,
                         COALESCE(trackNumber, 2147483647) ASC,
                         title COLLATE NOCASE ASC,
                         id ASC
                """.trimIndent(),
                serverA.value,
            )

            suspend fun titleOffset(initial: String): Int? = resolveSongInitialOffset(
                sortOrder = LibrarySongSortOrder.TITLE_ASC,
                initial = initial,
                totalCount = { connection.countSongs(serverA.value) },
                countBeforePrefix = { prefix -> connection.countSongsBeforePrefix("title", serverA.value, prefix) },
            )

            suspend fun artistOffset(initial: String): Int? = resolveSongInitialOffset(
                sortOrder = LibrarySongSortOrder.ARTIST_ASC,
                initial = initial,
                totalCount = { connection.countSongs(serverA.value) },
                countBeforePrefix = { prefix -> connection.countSongsBeforePrefix("displayArtist", serverA.value, prefix) },
            )

            // TITLE_ASC: ["1989", "Alpha", "apple", "Bravo", "Delta", "晴天"]
            assertEquals("s-a1", orderedByTitle[titleOffset("A")!!])
            assertEquals("s-b", orderedByTitle[titleOffset("B")!!])
            // Missing letter 'C' advances cleanly to next alphabetical track ('Delta')
            assertEquals("s-d", orderedByTitle[titleOffset("C")!!])
            assertEquals("s-d", orderedByTitle[titleOffset("d")!!])
            // '#' lands on non-ASCII section after 'Z' when present
            assertEquals("s-cjk", orderedByTitle[titleOffset("#")!!])
            assertEquals("s-cjk", orderedByTitle[titleOffset("Z")!!])

            // ARTIST_ASC: ["007 Band", "alpha artist", "Beta", "Charlie", "Delta Artist", "周杰伦"]
            assertEquals("s-a2", orderedByArtist[artistOffset("A")!!])
            assertEquals("s-b", orderedByArtist[artistOffset("B")!!])
            assertEquals("s-a1", orderedByArtist[artistOffset("C")!!])
            assertEquals("s-d", orderedByArtist[artistOffset("D")!!])
            assertEquals("s-cjk", orderedByArtist[artistOffset("#")!!])

            // Non-alphabetical sort orders return null
            assertNull(
                resolveSongInitialOffset(
                    sortOrder = LibrarySongSortOrder.DURATION_DESC,
                    initial = "A",
                    totalCount = { 6 },
                    countBeforePrefix = { 0 },
                ),
            )
            assertNull(
                resolveSongInitialOffset(
                    sortOrder = LibrarySongSortOrder.RECENTLY_ADDED,
                    initial = "A",
                    totalCount = { 6 },
                    countBeforePrefix = { 0 },
                ),
            )
        }
    }

    @Test
    fun `hash initial falls back to leading digits when no post-Z tracks exist and clamps when only Latin exists`() = runBlocking {
        // Digits before 'A', no CJK after 'Z' -> '#' jumps to 0
        val digitsOnlyHash = resolveSongInitialOffset(
            sortOrder = LibrarySongSortOrder.TITLE_ASC,
            initial = "#",
            totalCount = { 3 },
            countBeforePrefix = { prefix -> if (prefix == "{") 3 else 1 },
        )
        assertEquals(0, digitsOnlyHash)

        // Only Latin A..Z tracks -> '#' clamps to last item
        val latinOnlyHash = resolveSongInitialOffset(
            sortOrder = LibrarySongSortOrder.TITLE_ASC,
            initial = "#",
            totalCount = { 4 },
            countBeforePrefix = { prefix -> if (prefix == "{") 4 else 0 },
        )
        assertEquals(3, latinOnlyHash)

        // Empty server returns null
        assertNull(
            resolveSongInitialOffset(
                sortOrder = LibrarySongSortOrder.TITLE_ASC,
                initial = "A",
                totalCount = { 0 },
                countBeforePrefix = { 0 },
            ),
        )
    }

    private fun Connection.createSongSchema() {
        createStatement().use { stmt ->
            stmt.execute(
                """
                CREATE TABLE songs (
                    serverId TEXT NOT NULL,
                    id TEXT NOT NULL,
                    title TEXT NOT NULL,
                    albumTitle TEXT,
                    displayArtist TEXT NOT NULL,
                    discNumber INTEGER NOT NULL,
                    trackNumber INTEGER,
                    year INTEGER,
                    durationMs INTEGER NOT NULL,
                    createdAtEpochMs INTEGER,
                    PRIMARY KEY (serverId, id)
                )
                """.trimIndent(),
            )
        }
    }

    private fun Connection.insertSongs(songs: List<Song>) {
        prepareStatement(
            """
            INSERT INTO songs(serverId, id, title, albumTitle, displayArtist, discNumber, trackNumber, year, durationMs, createdAtEpochMs)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """.trimIndent(),
        ).use { stmt ->
            for (song in songs) {
                stmt.setString(1, song.serverId.value)
                stmt.setString(2, song.id)
                stmt.setString(3, song.title)
                if (song.albumTitle != null) stmt.setString(4, song.albumTitle) else stmt.setNull(4, Types.VARCHAR)
                stmt.setString(5, song.displayArtist)
                stmt.setInt(6, song.discNumber)
                if (song.trackNumber != null) stmt.setInt(7, song.trackNumber!!) else stmt.setNull(7, Types.INTEGER)
                if (song.year != null) stmt.setInt(8, song.year!!) else stmt.setNull(8, Types.INTEGER)
                stmt.setLong(9, song.durationMs)
                if (song.createdAtEpochMs != null) {
                    stmt.setLong(10, song.createdAtEpochMs!!)
                } else {
                    stmt.setNull(10, Types.BIGINT)
                }
                stmt.executeUpdate()
            }
        }
    }

    private fun Connection.querySongIds(sql: String, serverId: String): List<String> = buildList {
        prepareStatement(sql).use { stmt ->
            stmt.setString(1, serverId)
            stmt.executeQuery().use { rs ->
                while (rs.next()) {
                    add(rs.getString("id"))
                }
            }
        }
    }

    private fun Connection.countSongs(serverId: String): Int {
        prepareStatement("SELECT COUNT(*) FROM songs WHERE serverId = ?").use { stmt ->
            stmt.setString(1, serverId)
            stmt.executeQuery().use { rs ->
                return if (rs.next()) rs.getInt(1) else 0
            }
        }
    }

    private fun Connection.countSongsBeforePrefix(column: String, serverId: String, prefix: String): Int {
        val sql = "SELECT COUNT(*) FROM songs WHERE serverId = ? AND $column COLLATE NOCASE < ?"
        prepareStatement(sql).use { stmt ->
            stmt.setString(1, serverId)
            stmt.setString(2, prefix)
            stmt.executeQuery().use { rs ->
                return if (rs.next()) rs.getInt(1) else 0
            }
        }
    }
}
