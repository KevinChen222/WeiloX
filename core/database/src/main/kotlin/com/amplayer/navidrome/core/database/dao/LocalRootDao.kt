package com.amplayer.navidrome.core.database.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import com.amplayer.navidrome.core.database.entity.LocalRootEntryEntity
import com.amplayer.navidrome.core.database.entity.LocalRootSnapshotEntity
import com.amplayer.navidrome.core.database.entity.SongWithRelations

@Dao
interface LocalRootDao {
    @Query("SELECT * FROM local_root_snapshots WHERE serverId = :serverId")
    suspend fun snapshots(serverId: String): List<LocalRootSnapshotEntity>

    @Query("SELECT * FROM local_root_snapshots WHERE serverId = :serverId AND rootId = :rootId LIMIT 1")
    suspend fun getSnapshot(serverId: String, rootId: String): LocalRootSnapshotEntity?

    @Upsert
    suspend fun upsertSnapshot(snapshot: LocalRootSnapshotEntity)

    @Query("DELETE FROM local_root_snapshots WHERE serverId = :serverId AND rootId = :rootId")
    suspend fun deleteSnapshot(serverId: String, rootId: String)

    @Query("DELETE FROM local_root_snapshots WHERE serverId = :serverId")
    suspend fun deleteSnapshots(serverId: String)

    @Query("SELECT * FROM local_root_entries WHERE serverId = :serverId")
    suspend fun entries(serverId: String): List<LocalRootEntryEntity>

    @Upsert
    suspend fun upsertEntries(entries: List<LocalRootEntryEntity>)

    @Query("DELETE FROM local_root_entries WHERE serverId = :serverId AND rootId = :rootId")
    suspend fun deleteEntries(serverId: String, rootId: String)

    @Query(
        """
        DELETE FROM local_root_entries
        WHERE serverId = :serverId AND rootId = :rootId AND kind = :kind AND scanId IN (:scanIds)
        """,
    )
    suspend fun deleteEntriesByScanIds(
        serverId: String,
        rootId: String,
        kind: String,
        scanIds: List<String>,
    )

    @Query("DELETE FROM local_root_entries WHERE serverId = :serverId")
    suspend fun deleteEntries(serverId: String)

    @Transaction
    @Query("SELECT * FROM songs WHERE serverId = :serverId")
    suspend fun catalogSongs(serverId: String): List<SongWithRelations>

    @Query("DELETE FROM songs WHERE serverId = :serverId AND id IN (:ids)")
    suspend fun deleteSongs(serverId: String, ids: List<String>)

    @Query("DELETE FROM albums WHERE serverId = :serverId AND id IN (:ids)")
    suspend fun deleteAlbums(serverId: String, ids: List<String>)

    @Query("DELETE FROM artists WHERE serverId = :serverId AND id IN (:ids)")
    suspend fun deleteArtists(serverId: String, ids: List<String>)

    @Query("DELETE FROM genres WHERE serverId = :serverId AND name IN (:names)")
    suspend fun deleteGenres(serverId: String, names: List<String>)

    @Query("SELECT COUNT(*) FROM artists WHERE serverId = :serverId")
    suspend fun countArtists(serverId: String): Int

    @Query("SELECT EXISTS(SELECT 1 FROM album_list_entries WHERE serverId = :serverId LIMIT 1)")
    suspend fun hasAlbumListEntries(serverId: String): Boolean

    @Query("SELECT songId FROM playlist_song_cross_ref WHERE serverId = :serverId AND playlistId = :playlistId ORDER BY position")
    suspend fun getOrderedSongIds(serverId: String, playlistId: String): List<String>

    @Query("SELECT DISTINCT playlistId FROM playlist_song_cross_ref WHERE serverId = :serverId AND songId IN (:ids)")
    suspend fun playlistsReferencing(serverId: String, ids: List<String>): List<String>

    @Query(
        """
        UPDATE playlists SET
            songCount = (SELECT COUNT(*) FROM playlist_song_cross_ref AS r
                         WHERE r.serverId = :serverId AND r.playlistId = playlists.id),
            durationSec = (SELECT MIN(2147483647, COALESCE(SUM(s.durationMs / 1000), 0))
                           FROM playlist_song_cross_ref AS r JOIN songs AS s
                               ON s.serverId = r.serverId AND s.id = r.songId
                           WHERE r.serverId = :serverId AND r.playlistId = playlists.id),
            coverArtId = (SELECT s.coverArtId FROM playlist_song_cross_ref AS r JOIN songs AS s
                              ON s.serverId = r.serverId AND s.id = r.songId
                          WHERE r.serverId = :serverId AND r.playlistId = playlists.id
                              AND s.coverArtId IS NOT NULL ORDER BY r.position LIMIT 1)
        WHERE serverId = :serverId AND id IN (:ids)
        """,
    )
    suspend fun updatePlaylistSummaries(serverId: String, ids: List<String>)
}
