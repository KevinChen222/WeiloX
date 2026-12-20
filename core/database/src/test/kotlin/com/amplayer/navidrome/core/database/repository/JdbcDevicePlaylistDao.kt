package com.amplayer.navidrome.core.database.repository

import com.amplayer.navidrome.core.database.dao.PlaylistCachedSongCountRow
import com.amplayer.navidrome.core.database.dao.PlaylistDao
import com.amplayer.navidrome.core.database.dao.PlaylistSongMembershipRow
import com.amplayer.navidrome.core.database.entity.PlaylistEntity
import com.amplayer.navidrome.core.database.entity.PlaylistSongCrossRef
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import java.io.File
import java.sql.Connection
import java.sql.DriverManager
import java.sql.ResultSet
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** JDBC adapter for the DAO operations used by device playlists. Uses the exported Room tables. */
internal class JdbcDevicePlaylistDao(private val connection: Connection) : PlaylistDao {
    val details = PlaylistDetailsStore(this, ::loadPlaylistSongs, ::loadSongsByIds, ::insertSongs)

    override suspend fun getPlaylist(serverId: String, playlistId: String): PlaylistEntity? = connection.rows(
        "SELECT * FROM playlists WHERE serverId = ? AND id = ?", listOf(serverId, playlistId),
    ) { rows ->
        PlaylistEntity(
            rows.getString("serverId"), rows.getString("id"), rows.getString("name"),
            comment = rows.getString("comment"), owner = rows.getString("owner"),
            isPublic = rows.getBoolean("isPublic"), songCount = rows.getInt("songCount"),
            durationSec = rows.getInt("durationSec"), coverArtId = rows.getString("coverArtId"),
            createdAtEpochMs = rows.getLong("createdAtEpochMs").takeUnless { rows.wasNull() },
            changedAtEpochMs = rows.getLong("changedAtEpochMs").takeUnless { rows.wasNull() },
            isSmart = rows.getBoolean("isSmart"), isReadOnly = rows.getBoolean("isReadOnly"),
        )
    }.singleOrNull()

    override suspend fun upsertPlaylist(playlist: PlaylistEntity) {
        connection.execute(
            """
            INSERT INTO playlists (serverId, id, name, comment, owner, isPublic, songCount, durationSec,
                coverArtId, createdAtEpochMs, changedAtEpochMs, isSmart, isReadOnly)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT(serverId, id) DO UPDATE SET name = excluded.name, comment = excluded.comment,
                owner = excluded.owner, isPublic = excluded.isPublic, songCount = excluded.songCount,
                durationSec = excluded.durationSec, coverArtId = excluded.coverArtId,
                createdAtEpochMs = excluded.createdAtEpochMs, changedAtEpochMs = excluded.changedAtEpochMs,
                isSmart = excluded.isSmart, isReadOnly = excluded.isReadOnly
            """.trimIndent(),
            playlist.serverId, playlist.id, playlist.name, playlist.comment, playlist.owner, playlist.isPublic,
            playlist.songCount, playlist.durationSec, playlist.coverArtId, playlist.createdAtEpochMs,
            playlist.changedAtEpochMs, playlist.isSmart, playlist.isReadOnly,
        )
    }

    override suspend fun clearPlaylistSongs(serverId: String, playlistId: String) {
        connection.execute(
            "DELETE FROM playlist_song_cross_ref WHERE serverId = ? AND playlistId = ?", serverId, playlistId,
        )
    }

    override suspend fun upsertPlaylistSongs(refs: List<PlaylistSongCrossRef>) {
        for (ref in refs) connection.execute(
            """
            INSERT INTO playlist_song_cross_ref (serverId, playlistId, songId, position) VALUES (?, ?, ?, ?)
            ON CONFLICT(serverId, playlistId, position) DO UPDATE SET songId = excluded.songId
            """.trimIndent(), ref.serverId, ref.playlistId, ref.songId, ref.position,
        )
    }

    fun insertSongs(serverId: ServerId, songs: List<Song>) {
        for (song in songs) {
            check(song.serverId == serverId)
            connection.execute(
                """
                INSERT INTO songs (serverId, id, title, displayArtist, coverArtId, discNumber, durationMs,
                    sizeBytes, playCount, isStarred, isExplicit) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """.trimIndent(), serverId.value, song.id, song.title, song.displayArtist, song.coverArtId,
                song.discNumber, song.durationMs, song.sizeBytes, song.playCount, song.isStarred, song.isExplicit,
            )
        }
    }

    fun deleteCatalogSongs(serverId: ServerId) {
        connection.execute("DELETE FROM songs WHERE serverId = ?", serverId.value)
    }

    fun snapshot(serverId: ServerId): Map<String, List<String>> =
        readLocalDevicePlaylistSnapshot(serverId.value) { sql, args, record ->
            connection.rows(sql, args) { rows -> record(rows.getString(1), rows.getString(2)) }
        }

    fun entries(serverId: ServerId, playlistId: String): List<Pair<String, Int>> = connection.rows(
        "SELECT songId, position FROM playlist_song_cross_ref WHERE serverId = ? AND playlistId = ? ORDER BY position",
        listOf(serverId.value, playlistId),
    ) { it.getString(1) to it.getInt(2) }

    private fun loadSongsByIds(serverId: ServerId, ids: List<String>): List<Song> = connection.rows(
        "SELECT * FROM songs WHERE serverId = ? AND id IN (${ids.joinToString(",") { "?" }})",
        listOf(serverId.value) + ids, ResultSet::toSong,
    )

    private fun loadPlaylistSongs(serverId: ServerId, playlistId: String): List<Song> = connection.rows(
        """
        SELECT songs.* FROM songs JOIN playlist_song_cross_ref AS ref
            ON songs.serverId = ref.serverId AND songs.id = ref.songId
        WHERE ref.serverId = ? AND ref.playlistId = ? ORDER BY ref.position
        """.trimIndent(), listOf(serverId.value, playlistId), ResultSet::toSong,
    )

    override suspend fun upsertPlaylists(playlists: List<PlaylistEntity>) = error("Unused")
    override fun observePlaylists(serverId: String) = error("Unused")
    override fun observePlaylist(serverId: String, playlistId: String) = error("Unused")
    override suspend fun getRemoteIds(serverId: String) = error("Unused")
    override suspend fun deleteRemoteByIds(serverId: String, ids: List<String>) = error("Unused")
    override suspend fun deleteScannedPlaylists(serverId: String) = error("Unused")
    override fun observeCountByServer(serverId: String) = error("Unused")
    override suspend fun getPlaylistSongMembership(
        serverId: String,
        songIds: List<String>,
    ): List<PlaylistSongMembershipRow> {
        if (songIds.isEmpty()) return emptyList()
        return connection.rows(
            "SELECT DISTINCT playlistId, songId FROM playlist_song_cross_ref WHERE serverId = ? AND songId IN (${songIds.joinToString(",") { "?" }})",
            listOf(serverId) + songIds,
        ) { rows -> PlaylistSongMembershipRow(rows.getString(1), rows.getString(2)) }
    }
    override suspend fun getCachedSongCountsByPlaylistIds(
        serverId: String,
        playlistIds: List<String>,
    ): List<PlaylistCachedSongCountRow> {
        if (playlistIds.isEmpty()) return emptyList()
        return connection.rows(
            "SELECT playlistId, COUNT(*) FROM playlist_song_cross_ref WHERE serverId = ? AND playlistId IN (${playlistIds.joinToString(",") { "?" }}) GROUP BY playlistId",
            listOf(serverId) + playlistIds,
        ) { rows -> PlaylistCachedSongCountRow(rows.getString(1), rows.getInt(2)) }
    }
    override suspend fun deleteByServer(serverId: String) = error("Unused")
}

internal fun File.openPlaylistDatabase(): Connection = DriverManager.getConnection("jdbc:sqlite:$absolutePath").also {
    it.execute("PRAGMA foreign_keys = ON")
}

internal fun Connection.installPlaylistSchemaV6() {
    val resource = "/com.amplayer.navidrome.core.database.AmPlayerDatabase/6.json"
    val schema = checkNotNull(JdbcDevicePlaylistDao::class.java.getResource(resource)).readText()
    val database = Json.parseToJsonElement(schema).jsonObject.getValue("database").jsonObject
    for (item in database.getValue("entities").jsonArray) {
        val entity = item.jsonObject
        val table = entity.getValue("tableName").jsonPrimitive.content
        execute(entity.getValue("createSql").jsonPrimitive.content.replace("\${TABLE_NAME}", table))
        for (index in entity["indices"]?.jsonArray.orEmpty()) {
            execute(index.jsonObject.getValue("createSql").jsonPrimitive.content.replace("\${TABLE_NAME}", table))
        }
        for (trigger in entity["contentSyncTriggers"]?.jsonArray.orEmpty()) execute(trigger.jsonPrimitive.content)
    }
    for (query in database.getValue("setupQueries").jsonArray) execute(query.jsonPrimitive.content)
}

internal suspend fun <T> Connection.playlistTransaction(block: suspend JdbcDevicePlaylistDao.() -> T): T {
    autoCommit = false
    try {
        val result = JdbcDevicePlaylistDao(this).block()
        commit()
        return result
    } catch (failure: Throwable) {
        rollback()
        throw failure
    } finally {
        autoCommit = true
    }
}

private fun ResultSet.toSong() = Song(
    id = getString("id"), serverId = ServerId(getString("serverId")), title = getString("title"),
    displayArtist = getString("displayArtist"), coverArtId = getString("coverArtId"),
    discNumber = getInt("discNumber"), durationMs = getLong("durationMs"), sizeBytes = getLong("sizeBytes"),
    playCount = getLong("playCount"), isStarred = getBoolean("isStarred"), isExplicit = getBoolean("isExplicit"),
)

private fun Connection.execute(sql: String, vararg args: Any?) = prepareStatement(sql).use { statement ->
    args.forEachIndexed { i, value -> statement.setObject(i + 1, value) }
    statement.executeUpdate()
}

private fun <T> Connection.rows(sql: String, args: List<String>, map: (ResultSet) -> T): List<T> =
    prepareStatement(sql).use { statement ->
        args.forEachIndexed { i, value -> statement.setString(i + 1, value) }
        statement.executeQuery().use { rows -> buildList { while (rows.next()) add(map(rows)) } }
    }
