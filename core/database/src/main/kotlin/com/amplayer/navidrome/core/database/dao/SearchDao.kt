package com.amplayer.navidrome.core.database.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction
import com.amplayer.navidrome.core.database.entity.AlbumWithRelations
import com.amplayer.navidrome.core.database.entity.ArtistEntity
import com.amplayer.navidrome.core.database.entity.SongWithRelations

@Dao
interface SearchDao {

    @Transaction
    @Query(
        """
        SELECT songs.* FROM songs
        INNER JOIN songs_fts ON songs.rowid = songs_fts.rowid
        WHERE songs.serverId = :serverId
          AND songs_fts MATCH :ftsQuery
          AND (:musicFolderId IS NULL OR songs.musicFolderId = :musicFolderId)
        ORDER BY songs.playCount DESC, songs.title COLLATE NOCASE ASC
        LIMIT :limit
        """,
    )
    suspend fun searchSongsFts(
        serverId: String,
        ftsQuery: String,
        musicFolderId: String?,
        limit: Int,
    ): List<SongWithRelations>

    @Transaction
    @Query(
        """
        SELECT songs.* FROM songs
        WHERE songs.serverId = :serverId
          AND (:musicFolderId IS NULL OR songs.musicFolderId = :musicFolderId)
          AND (
              songs.title LIKE :likePattern ESCAPE '\'
              OR songs.displayArtist LIKE :likePattern ESCAPE '\'
              OR COALESCE(songs.albumTitle, '') LIKE :likePattern ESCAPE '\'
              OR COALESCE(songs.displayAlbumArtist, '') LIKE :likePattern ESCAPE '\'
          )
        ORDER BY songs.playCount DESC, songs.title COLLATE NOCASE ASC
        LIMIT :limit
        """,
    )
    suspend fun searchSongsLike(
        serverId: String,
        likePattern: String,
        musicFolderId: String?,
        limit: Int,
    ): List<SongWithRelations>

    @Transaction
    @Query(
        """
        SELECT albums.* FROM albums
        INNER JOIN albums_fts ON albums.rowid = albums_fts.rowid
        WHERE albums.serverId = :serverId
          AND albums_fts MATCH :ftsQuery
          AND (:musicFolderId IS NULL OR albums.musicFolderId = :musicFolderId)
        ORDER BY albums.playCount DESC, albums.title COLLATE NOCASE ASC
        LIMIT :limit
        """,
    )
    suspend fun searchAlbumsFts(
        serverId: String,
        ftsQuery: String,
        musicFolderId: String?,
        limit: Int,
    ): List<AlbumWithRelations>

    @Transaction
    @Query(
        """
        SELECT albums.* FROM albums
        WHERE albums.serverId = :serverId
          AND (:musicFolderId IS NULL OR albums.musicFolderId = :musicFolderId)
          AND (
              albums.title LIKE :likePattern ESCAPE '\'
              OR COALESCE(albums.sortName, '') LIKE :likePattern ESCAPE '\'
              OR albums.displayArtist LIKE :likePattern ESCAPE '\'
          )
        ORDER BY albums.playCount DESC, albums.title COLLATE NOCASE ASC
        LIMIT :limit
        """,
    )
    suspend fun searchAlbumsLike(
        serverId: String,
        likePattern: String,
        musicFolderId: String?,
        limit: Int,
    ): List<AlbumWithRelations>

    @Query(
        """
        SELECT artists.* FROM artists
        INNER JOIN artists_fts ON artists.rowid = artists_fts.rowid
        WHERE artists.serverId = :serverId
          AND artists_fts MATCH :ftsQuery
        ORDER BY artists.albumCount DESC, artists.name COLLATE NOCASE ASC
        LIMIT :limit
        """,
    )
    suspend fun searchArtistsFts(
        serverId: String,
        ftsQuery: String,
        limit: Int,
    ): List<ArtistEntity>

    @Query(
        """
        SELECT artists.* FROM artists
        WHERE artists.serverId = :serverId
          AND (
              artists.name LIKE :likePattern ESCAPE '\'
              OR COALESCE(artists.sortName, '') LIKE :likePattern ESCAPE '\'
          )
        ORDER BY artists.albumCount DESC, artists.name COLLATE NOCASE ASC
        LIMIT :limit
        """,
    )
    suspend fun searchArtistsLike(
        serverId: String,
        likePattern: String,
        limit: Int,
    ): List<ArtistEntity>
}
