package com.amplayer.navidrome.core.database.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import com.amplayer.navidrome.core.database.DEVICE_PLAYLIST_PREFIX
import com.amplayer.navidrome.core.database.SCANNED_PLAYLIST_PREFIX
import com.amplayer.navidrome.core.database.entity.PlaylistEntity
import com.amplayer.navidrome.core.database.entity.PlaylistSongCrossRef
import kotlinx.coroutines.flow.Flow

internal const val SELECT_REMOTE_PLAYLIST_IDS_SQL =
    "SELECT id FROM playlists WHERE serverId = :serverId AND id NOT GLOB '$DEVICE_PLAYLIST_PREFIX*'"
internal const val DELETE_REMOTE_PLAYLISTS_SQL =
    "DELETE FROM playlists WHERE serverId = :serverId AND id NOT GLOB '$DEVICE_PLAYLIST_PREFIX*' AND id IN (:ids)"

data class PlaylistSongMembershipRow(
    val playlistId: String,
    val songId: String,
)

data class PlaylistCachedSongCountRow(
    val playlistId: String,
    val cachedCount: Int,
)

@Dao
interface PlaylistDao {

    @Upsert
    suspend fun upsertPlaylists(playlists: List<PlaylistEntity>)

    @Upsert
    suspend fun upsertPlaylist(playlist: PlaylistEntity)

    @Query(
        """
        SELECT * FROM playlists
        WHERE serverId = :serverId
        ORDER BY COALESCE(changedAtEpochMs, createdAtEpochMs, 0) DESC, name COLLATE NOCASE ASC
        """,
    )
    fun observePlaylists(serverId: String): Flow<List<PlaylistEntity>>

    @Query(
        """
        SELECT * FROM playlists
        WHERE serverId = :serverId AND id = :playlistId
        LIMIT 1
        """,
    )
    fun observePlaylist(serverId: String, playlistId: String): Flow<PlaylistEntity?>

    @Query("SELECT * FROM playlists WHERE serverId = :serverId AND id = :playlistId LIMIT 1")
    suspend fun getPlaylist(serverId: String, playlistId: String): PlaylistEntity?

    @Query(
        """
        DELETE FROM playlist_song_cross_ref
        WHERE serverId = :serverId AND playlistId = :playlistId
        """,
    )
    suspend fun clearPlaylistSongs(serverId: String, playlistId: String)

    @Upsert
    suspend fun upsertPlaylistSongs(refs: List<PlaylistSongCrossRef>)

    @Query(SELECT_REMOTE_PLAYLIST_IDS_SQL)
    suspend fun getRemoteIds(serverId: String): List<String>

    @Query(DELETE_REMOTE_PLAYLISTS_SQL)
    suspend fun deleteRemoteByIds(serverId: String, ids: List<String>)

    @Query("DELETE FROM playlists WHERE serverId = :serverId AND id GLOB '$SCANNED_PLAYLIST_PREFIX*'")
    suspend fun deleteScannedPlaylists(serverId: String)

    @Query("SELECT COUNT(*) FROM playlists WHERE serverId = :serverId")
    fun observeCountByServer(serverId: String): Flow<Int>

    @Query(
        """
        SELECT DISTINCT playlistId, songId FROM playlist_song_cross_ref
        WHERE serverId = :serverId AND songId IN (:songIds)
        """,
    )
    suspend fun getPlaylistSongMembership(
        serverId: String,
        songIds: List<String>,
    ): List<PlaylistSongMembershipRow>

    @Query(
        """
        SELECT playlistId, COUNT(*) AS cachedCount FROM playlist_song_cross_ref
        WHERE serverId = :serverId AND playlistId IN (:playlistIds)
        GROUP BY playlistId
        """,
    )
    suspend fun getCachedSongCountsByPlaylistIds(
        serverId: String,
        playlistIds: List<String>,
    ): List<PlaylistCachedSongCountRow>

    @Query("DELETE FROM playlists WHERE serverId = :serverId")
    suspend fun deleteByServer(serverId: String)
}
