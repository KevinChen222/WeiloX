package com.amplayer.navidrome.core.database.repository

import com.amplayer.navidrome.core.database.dao.DELETE_REMOTE_PLAYLISTS_SQL
import com.amplayer.navidrome.core.database.dao.PlaylistCachedSongCountRow
import com.amplayer.navidrome.core.database.dao.PlaylistDao
import com.amplayer.navidrome.core.database.dao.PlaylistSongMembershipRow
import com.amplayer.navidrome.core.database.dao.SELECT_REMOTE_PLAYLIST_IDS_SQL
import com.amplayer.navidrome.core.database.entity.PlaylistEntity
import com.amplayer.navidrome.core.database.entity.PlaylistSongCrossRef
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.ServerId
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.sql.Connection
import java.sql.DriverManager

class PlaylistRefreshSqlTest {
    @Test
    fun `large and empty refreshes prune only this server's remote rows and preserve device tracks`() = runTest {
        DriverManager.getConnection("jdbc:sqlite::memory:").use { connection ->
            connection.createPlaylistTables()
            val dao = JdbcPlaylistDao(connection)
            val server = ServerId("server-a")
            val deviceId = "device-playlist:test"
            val keptId = "retained"
            val oldIds = (1..1_002).map { "deleted-$it" }
            dao.upsertPlaylists(oldIds.map { PlaylistEntity(server.value, it, it) } + listOf(
                PlaylistEntity(server.value, deviceId, "Device"),
                PlaylistEntity(server.value, keptId, "Before"),
                PlaylistEntity("server-b", oldIds.first(), "Other server"),
            ))
            connection.execute("""
                INSERT INTO songs(serverId, id, title, displayArtist, discNumber, durationMs, sizeBytes, playCount,
                    isStarred, isExplicit) VALUES ('server-a', 'track', 'Track', 'Artist', 1, 0, 0, 0, 0, 0)
            """.trimIndent())
            connection.execute("""
                INSERT INTO playlist_song_cross_ref(serverId, playlistId, songId, position) VALUES
                ('server-a', '$deviceId', 'track', 0), ('server-a', '$deviceId', 'track', 1),
                ('server-a', '${oldIds.first()}', 'track', 0)
            """.trimIndent())

            val newList = (1..510).map { Playlist("new-$it", server, "New $it") } +
                Playlist(keptId, server, "After", isSmart = true, isReadOnly = true)
            connection.autoCommit = false
            dao.replaceRemotePlaylistList(server, newList)
            connection.commit()
            assertEquals(listOf(500, 500, 2), dao.deletedBatchSizes)
            assertEquals(newList.map { it.id }.toSet(), dao.getRemoteIds(server.value).toSet())
            assertEquals(listOf(oldIds.first()), dao.getRemoteIds("server-b"))
            assertEquals(listOf("After:1:1"), connection.strings(
                "SELECT name || ':' || isSmart || ':' || isReadOnly FROM playlists WHERE id = '$keptId'",
            ))

            // Exercise the SQL protection even if a caller explicitly passes the device ID to the delete query.
            dao.deleteRemoteByIds(server.value, listOf(deviceId))
            dao.replaceRemotePlaylistList(server, emptyList())
            connection.commit()
            assertTrue(dao.getRemoteIds(server.value).isEmpty())
            assertEquals(listOf("server-a:$deviceId", "server-b:${oldIds.first()}"), connection.strings(
                "SELECT serverId || ':' || id FROM playlists ORDER BY serverId",
            ))
            assertEquals(listOf("$deviceId:0", "$deviceId:1"), connection.strings(
                "SELECT playlistId || ':' || position FROM playlist_song_cross_ref ORDER BY position",
            ))
            assertFalse(dao.deletedBatchSizes.any { it > 500 })
        }
    }

    private class JdbcPlaylistDao(private val connection: Connection) : PlaylistDao {
        val deletedBatchSizes = mutableListOf<Int>()

        override suspend fun getRemoteIds(serverId: String): List<String> = connection.strings(
            SELECT_REMOTE_PLAYLIST_IDS_SQL.replace(":serverId", "?"), serverId,
        )

        override suspend fun deleteRemoteByIds(serverId: String, ids: List<String>) {
            deletedBatchSizes += ids.size
            val sql = DELETE_REMOTE_PLAYLISTS_SQL.replace(":serverId", "?")
                .replace(":ids", ids.joinToString(",") { "?" })
            connection.prepareStatement(sql).use { statement ->
                statement.setString(1, serverId)
                ids.forEachIndexed { index, id -> statement.setString(index + 2, id) }
                statement.executeUpdate()
            }
        }

        override suspend fun upsertPlaylists(playlists: List<PlaylistEntity>) {
            connection.prepareStatement("""
                INSERT INTO playlists (serverId, id, name, isPublic, songCount, durationSec, isSmart, isReadOnly)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?) ON CONFLICT(serverId, id) DO UPDATE SET
                name = excluded.name, isSmart = excluded.isSmart, isReadOnly = excluded.isReadOnly
            """.trimIndent()).use { statement ->
                for (playlist in playlists) {
                    statement.setString(1, playlist.serverId)
                    statement.setString(2, playlist.id)
                    statement.setString(3, playlist.name)
                    statement.setBoolean(4, playlist.isPublic)
                    statement.setInt(5, playlist.songCount)
                    statement.setInt(6, playlist.durationSec)
                    statement.setBoolean(7, playlist.isSmart)
                    statement.setBoolean(8, playlist.isReadOnly)
                    statement.addBatch()
                }
                statement.executeBatch()
            }
        }

        override suspend fun upsertPlaylist(playlist: PlaylistEntity) = error("Unused")
        override fun observePlaylists(serverId: String) = error("Unused")
        override fun observePlaylist(serverId: String, playlistId: String) = error("Unused")
        override suspend fun getPlaylist(serverId: String, playlistId: String) = error("Unused")
        override suspend fun clearPlaylistSongs(serverId: String, playlistId: String) = error("Unused")
        override suspend fun upsertPlaylistSongs(refs: List<PlaylistSongCrossRef>) = error("Unused")
        override suspend fun deleteScannedPlaylists(serverId: String) = error("Unused")
        override fun observeCountByServer(serverId: String) = error("Unused")
        override suspend fun getPlaylistSongMembership(
            serverId: String,
            songIds: List<String>,
        ): List<PlaylistSongMembershipRow> = error("Unused")
        override suspend fun getCachedSongCountsByPlaylistIds(
            serverId: String,
            playlistIds: List<String>,
        ): List<PlaylistCachedSongCountRow> = error("Unused")
        override suspend fun deleteByServer(serverId: String) = error("Unused")
    }
}

private fun Connection.createPlaylistTables() {
    val resource = "/com.amplayer.navidrome.core.database.AmPlayerDatabase/6.json"
    val schema = checkNotNull(PlaylistRefreshSqlTest::class.java.getResource(resource)).readText()
    val entities = Json.parseToJsonElement(schema).jsonObject.getValue("database").jsonObject.getValue("entities").jsonArray
    for (table in listOf("songs", "playlists", "playlist_song_cross_ref")) {
        val entity = entities.first { it.jsonObject.getValue("tableName").jsonPrimitive.content == table }
        execute(entity.jsonObject.getValue("createSql").jsonPrimitive.content.replace("\${TABLE_NAME}", table))
    }
    execute("PRAGMA foreign_keys = ON")
}

private fun Connection.execute(sql: String) = createStatement().use { it.execute(sql) }

private fun Connection.strings(sql: String, vararg args: String): List<String> = prepareStatement(sql).use { statement ->
    args.forEachIndexed { i, value -> statement.setString(i + 1, value) }
    statement.executeQuery().use { rows -> buildList { while (rows.next()) add(rows.getString(1)) } }
}
