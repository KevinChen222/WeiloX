package com.amplayer.navidrome.core.database.dao

import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.AlbumSortComparators
import com.amplayer.navidrome.core.model.ServerId
import org.junit.Assert.assertEquals
import org.junit.Test
import java.sql.Connection
import java.sql.DriverManager
import java.sql.Types

class AlbumReleaseYearSortSqlTest {

    @Test
    fun `release year desc and asc SQL queries match Kotlin comparators and isolate server and folder`() {
        DriverManager.getConnection("jdbc:sqlite::memory:").use { connection ->
            connection.createAlbumSchema()

            val serverA = ServerId("server-a")
            val albumsA = listOf(
                Album(id = "al-null", serverId = serverA, title = "Alpha Missing", displayArtist = "A", year = null, musicFolderId = "f1"),
                Album(id = "al-zero", serverId = serverA, title = "Beta Zero", displayArtist = "A", year = 0, musicFolderId = "f1"),
                Album(id = "al-neg", serverId = serverA, title = "Gamma Neg", displayArtist = "A", year = -5, musicFolderId = "f2"),
                Album(id = "al-1999", serverId = serverA, title = "Oldest", displayArtist = "A", year = 1999, musicFolderId = "f1"),
                Album(id = "al-2024-z", serverId = serverA, title = "Zeta", displayArtist = "A", year = 2024, musicFolderId = "f1"),
                Album(id = "al-2024-a", serverId = serverA, title = "alpha", displayArtist = "A", year = 2024, musicFolderId = "f1"),
                Album(id = "al-2024-s", serverId = serverA, title = "The Middle", sortName = "Middle", displayArtist = "A", year = 2024, musicFolderId = "f2"),
                Album(id = "al-2024-e", serverId = serverA, title = "Bravo", sortName = "", displayArtist = "A", year = 2024, musicFolderId = "f1"),
            )
            val otherServerAlbum = Album(
                id = "al-other",
                serverId = ServerId("server-b"),
                title = "Other Server 2030",
                displayArtist = "B",
                year = 2030,
                musicFolderId = "f1",
            )

            connection.insertAlbums(albumsA + otherServerAlbum)

            val sqlDescAll = connection.queryIdsByReleaseYear(
                sql = SELECT_ALBUMS_BY_RELEASE_YEAR_DESC_SQL,
                serverId = serverA.value,
                musicFolderId = null,
            )
            assertEquals(
                AlbumSortComparators.sortByReleaseYear(albumsA, descending = true).map { it.id },
                sqlDescAll,
            )

            val sqlAscAll = connection.queryIdsByReleaseYear(
                sql = SELECT_ALBUMS_BY_RELEASE_YEAR_ASC_SQL,
                serverId = serverA.value,
                musicFolderId = null,
            )
            assertEquals(
                AlbumSortComparators.sortByReleaseYear(albumsA, descending = false).map { it.id },
                sqlAscAll,
            )

            val folderF1Albums = albumsA.filter { it.musicFolderId == "f1" }
            val sqlDescF1 = connection.queryIdsByReleaseYear(
                sql = SELECT_ALBUMS_BY_RELEASE_YEAR_DESC_SQL,
                serverId = serverA.value,
                musicFolderId = "f1",
            )
            assertEquals(
                AlbumSortComparators.sortByReleaseYear(folderF1Albums, descending = true).map { it.id },
                sqlDescF1,
            )
        }
    }

    @Test
    fun `artist albums SQL defaults to newest to oldest with null and zero years last`() {
        DriverManager.getConnection("jdbc:sqlite::memory:").use { connection ->
            connection.createAlbumSchema()

            val serverA = ServerId("server-a")
            val artistId = "artist-1"
            val albums = listOf(
                Album(id = "ar-null", serverId = serverA, title = "A Untitled", displayArtist = "Ar", artistId = artistId, year = null),
                Album(id = "ar-zero", serverId = serverA, title = "B Zero", displayArtist = "Ar", artistId = artistId, year = 0),
                Album(id = "ar-2018", serverId = serverA, title = "Early", displayArtist = "Ar", artistId = artistId, year = 2018),
                Album(id = "ar-2025", serverId = serverA, title = "Latest", displayArtist = "Ar", artistId = artistId, year = 2025),
                Album(id = "ar-cross", serverId = serverA, title = "Collab", displayArtist = "Other", artistId = "other", year = 2022),
            )
            connection.insertAlbums(albums)
            connection.prepareStatement(
                """
                INSERT INTO album_artist_cross_ref(serverId, albumId, artistId, artistName, role, position)
                VALUES (?, ?, ?, ?, 'ALBUM_ARTIST', 0)
                """.trimIndent(),
            ).use { stmt ->
                stmt.setString(1, serverA.value)
                stmt.setString(2, "ar-cross")
                stmt.setString(3, artistId)
                stmt.setString(4, "Ar")
                stmt.executeUpdate()
            }

            val sql = SELECT_ALBUMS_BY_ARTIST_SQL
                .replace(":serverId", "?")
                .replace(":artistId", "?")
            val actualIds = buildList {
                connection.prepareStatement(sql).use { stmt ->
                    stmt.setString(1, serverA.value)
                    stmt.setString(2, artistId)
                    stmt.setString(3, artistId)
                    stmt.executeQuery().use { rs ->
                        while (rs.next()) {
                            add(rs.getString("id"))
                        }
                    }
                }
            }

            assertEquals(
                listOf("ar-2025", "ar-cross", "ar-2018", "ar-null", "ar-zero"),
                actualIds,
            )
        }
    }

    private fun Connection.createAlbumSchema() {
        createStatement().use { stmt ->
            stmt.execute(
                """
                CREATE TABLE albums (
                    serverId TEXT NOT NULL,
                    id TEXT NOT NULL,
                    title TEXT NOT NULL,
                    sortName TEXT,
                    displayArtist TEXT NOT NULL,
                    artistId TEXT,
                    coverArtId TEXT,
                    year INTEGER,
                    genres TEXT NOT NULL DEFAULT '[]',
                    songCount INTEGER NOT NULL DEFAULT 0,
                    durationSec INTEGER NOT NULL DEFAULT 0,
                    playCount INTEGER NOT NULL DEFAULT 0,
                    isStarred INTEGER NOT NULL DEFAULT 0,
                    starredAtEpochMs INTEGER,
                    createdAtEpochMs INTEGER,
                    isCompilation INTEGER NOT NULL DEFAULT 0,
                    discTitles TEXT NOT NULL DEFAULT '{}',
                    musicFolderId TEXT,
                    PRIMARY KEY(serverId, id)
                )
                """.trimIndent(),
            )
            stmt.execute(
                """
                CREATE TABLE album_artist_cross_ref (
                    serverId TEXT NOT NULL,
                    albumId TEXT NOT NULL,
                    artistId TEXT NOT NULL,
                    artistName TEXT NOT NULL,
                    role TEXT NOT NULL,
                    position INTEGER NOT NULL,
                    PRIMARY KEY(serverId, albumId, artistId, role)
                )
                """.trimIndent(),
            )
        }
    }

    private fun Connection.insertAlbums(albums: List<Album>) {
        prepareStatement(
            """
            INSERT INTO albums(serverId, id, title, sortName, displayArtist, artistId, year, musicFolderId)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?)
            """.trimIndent(),
        ).use { stmt ->
            for (album in albums) {
                stmt.setString(1, album.serverId.value)
                stmt.setString(2, album.id)
                stmt.setString(3, album.title)
                if (album.sortName != null) stmt.setString(4, album.sortName) else stmt.setNull(4, Types.VARCHAR)
                stmt.setString(5, album.displayArtist)
                if (album.artistId != null) stmt.setString(6, album.artistId) else stmt.setNull(6, Types.VARCHAR)
                if (album.year != null) stmt.setInt(7, album.year!!) else stmt.setNull(7, Types.INTEGER)
                if (album.musicFolderId != null) stmt.setString(8, album.musicFolderId) else stmt.setNull(8, Types.VARCHAR)
                stmt.addBatch()
            }
            stmt.executeBatch()
        }
    }

    private fun Connection.queryIdsByReleaseYear(
        sql: String,
        serverId: String,
        musicFolderId: String?,
    ): List<String> {
        val jdbcSql = sql
            .replace(":serverId", "?")
            .replace(":musicFolderId", "?")
        return buildList {
            prepareStatement(jdbcSql).use { stmt ->
                stmt.setString(1, serverId)
                if (musicFolderId != null) {
                    stmt.setString(2, musicFolderId)
                    stmt.setString(3, musicFolderId)
                } else {
                    stmt.setNull(2, Types.VARCHAR)
                    stmt.setNull(3, Types.VARCHAR)
                }
                stmt.executeQuery().use { rs ->
                    while (rs.next()) {
                        add(rs.getString("id"))
                    }
                }
            }
        }
    }
}
