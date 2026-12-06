package com.amplayer.navidrome.core.database.dao

import androidx.paging.PagingSource
import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import com.amplayer.navidrome.core.database.entity.AlbumArtistCrossRef
import com.amplayer.navidrome.core.database.entity.AlbumEntity
import com.amplayer.navidrome.core.database.entity.AlbumListEntryEntity
import com.amplayer.navidrome.core.database.entity.AlbumWithRelations
import kotlinx.coroutines.flow.Flow

internal const val SELECT_ALBUMS_BY_RELEASE_YEAR_DESC_SQL = """
    SELECT * FROM albums
    WHERE serverId = :serverId
      AND (:musicFolderId IS NULL OR musicFolderId = :musicFolderId)
    ORDER BY
      CASE WHEN year IS NULL OR year <= 0 THEN 1 ELSE 0 END ASC,
      CASE WHEN year IS NULL OR year <= 0 THEN 0 ELSE year END DESC,
      COALESCE(NULLIF(sortName, ''), title) COLLATE NOCASE ASC,
      title COLLATE NOCASE ASC,
      id ASC
"""

internal const val SELECT_ALBUMS_BY_RELEASE_YEAR_ASC_SQL = """
    SELECT * FROM albums
    WHERE serverId = :serverId
      AND (:musicFolderId IS NULL OR musicFolderId = :musicFolderId)
    ORDER BY
      CASE WHEN year IS NULL OR year <= 0 THEN 1 ELSE 0 END ASC,
      CASE WHEN year IS NULL OR year <= 0 THEN 0 ELSE year END ASC,
      COALESCE(NULLIF(sortName, ''), title) COLLATE NOCASE ASC,
      title COLLATE NOCASE ASC,
      id ASC
"""

internal const val SELECT_ALBUMS_BY_ARTIST_SQL = """
    SELECT DISTINCT albums.* FROM albums
    LEFT JOIN album_artist_cross_ref AS ref
        ON albums.serverId = ref.serverId AND albums.id = ref.albumId
    WHERE albums.serverId = :serverId
      AND (albums.artistId = :artistId OR ref.artistId = :artistId)
    ORDER BY
      CASE WHEN albums.year IS NULL OR albums.year <= 0 THEN 1 ELSE 0 END ASC,
      CASE WHEN albums.year IS NULL OR albums.year <= 0 THEN 0 ELSE albums.year END DESC,
      COALESCE(NULLIF(albums.sortName, ''), albums.title) COLLATE NOCASE ASC,
      albums.title COLLATE NOCASE ASC,
      albums.id ASC
"""

data class AlbumCopyrightRow(
    val id: String,
    val copyright: String?,
)

@Dao
interface AlbumDao {

    @Upsert
    suspend fun upsertAlbums(albums: List<AlbumEntity>)

    @Upsert
    suspend fun upsertAlbum(album: AlbumEntity)

    @Query(
        """
        SELECT id, copyright FROM albums
        WHERE serverId = :serverId AND id IN (:albumIds) AND copyright IS NOT NULL
        """,
    )
    suspend fun getCopyrightByIds(serverId: String, albumIds: List<String>): List<AlbumCopyrightRow>

    @Query(
        """
        DELETE FROM album_artist_cross_ref
        WHERE serverId = :serverId AND albumId IN (:albumIds)
        """,
    )
    suspend fun deleteArtistCrossRefsForAlbums(serverId: String, albumIds: List<String>)

    @Upsert
    suspend fun upsertArtistCrossRefs(refs: List<AlbumArtistCrossRef>)

    @Transaction
    suspend fun upsertAlbumsWithRefs(
        serverId: String,
        albums: List<AlbumEntity>,
        artistRefs: List<AlbumArtistCrossRef>,
        preserveMissingCopyright: Boolean = false,
    ) {
        if (albums.isEmpty()) return
        val effectiveAlbums = if (preserveMissingCopyright && albums.any { it.copyright == null }) {
            val missingIds = albums.filter { it.copyright == null }.map { it.id }
            val preserved = HashMap<String, String>()
            missingIds.chunked(SQLITE_BIND_CHUNK_SIZE).forEach { chunk ->
                getCopyrightByIds(serverId = serverId, albumIds = chunk).forEach { row ->
                    row.copyright?.takeIf { it.isNotBlank() }?.let { preserved[row.id] = it }
                }
            }
            if (preserved.isEmpty()) {
                albums
            } else {
                albums.map { entity ->
                    if (entity.copyright == null) {
                        preserved[entity.id]?.let { entity.copy(copyright = it) } ?: entity
                    } else {
                        entity
                    }
                }
            }
        } else {
            albums
        }
        upsertAlbums(effectiveAlbums)
        effectiveAlbums.map { it.id }.chunked(SQLITE_BIND_CHUNK_SIZE).forEach { chunk ->
            deleteArtistCrossRefsForAlbums(serverId = serverId, albumIds = chunk)
        }
        if (artistRefs.isNotEmpty()) {
            upsertArtistCrossRefs(artistRefs)
        }
    }

    @Upsert
    suspend fun upsertListEntries(entries: List<AlbumListEntryEntity>)

    @Query(
        """
        DELETE FROM album_list_entries
        WHERE serverId = :serverId AND listType = :listType AND filterKey = :filterKey
        """,
    )
    suspend fun clearListEntries(serverId: String, listType: String, filterKey: String)

    @Query("DELETE FROM album_list_entries WHERE serverId = :serverId")
    suspend fun deleteAllListEntriesByServer(serverId: String)

    @Transaction
    @Query(
        """
        SELECT albums.* FROM albums
        INNER JOIN album_list_entries AS e
            ON albums.serverId = e.serverId AND albums.id = e.albumId
        WHERE e.serverId = :serverId
          AND e.listType = :listType
          AND e.filterKey = :filterKey
        ORDER BY e.sortOrder ASC
        """,
    )
    fun pagingSourceForList(
        serverId: String,
        listType: String,
        filterKey: String,
    ): PagingSource<Int, AlbumWithRelations>

    @Transaction
    @Query(SELECT_ALBUMS_BY_RELEASE_YEAR_DESC_SQL)
    fun pagingSourceByReleaseYearDesc(
        serverId: String,
        musicFolderId: String?,
    ): PagingSource<Int, AlbumWithRelations>

    @Transaction
    @Query(SELECT_ALBUMS_BY_RELEASE_YEAR_ASC_SQL)
    fun pagingSourceByReleaseYearAsc(
        serverId: String,
        musicFolderId: String?,
    ): PagingSource<Int, AlbumWithRelations>

    @Transaction
    @Query(
        """
        SELECT albums.* FROM albums
        INNER JOIN album_list_entries AS e
            ON albums.serverId = e.serverId AND albums.id = e.albumId
        WHERE e.serverId = :serverId
          AND e.listType = :listType
          AND e.filterKey = :filterKey
        ORDER BY e.sortOrder ASC
        LIMIT :limit
        """,
    )
    suspend fun getAlbumsForList(
        serverId: String,
        listType: String,
        filterKey: String,
        limit: Int,
    ): List<AlbumWithRelations>

    @Transaction
    @Query(
        """
        SELECT * FROM albums
        WHERE serverId = :serverId AND id = :albumId
        LIMIT 1
        """,
    )
    fun observeAlbum(serverId: String, albumId: String): Flow<AlbumWithRelations?>

    @Transaction
    @Query(
        """
        SELECT * FROM albums
        WHERE serverId = :serverId AND id = :albumId
        LIMIT 1
        """,
    )
    suspend fun getAlbum(serverId: String, albumId: String): AlbumWithRelations?

    @Transaction
    @Query(SELECT_ALBUMS_BY_ARTIST_SQL)
    fun observeAlbumsByArtist(serverId: String, artistId: String): Flow<List<AlbumWithRelations>>

    @Transaction
    @Query(SELECT_ALBUMS_BY_ARTIST_SQL)
    suspend fun getAlbumsByArtist(serverId: String, artistId: String): List<AlbumWithRelations>

    @Query("SELECT * FROM albums WHERE serverId = :serverId")
    suspend fun getAllByServer(serverId: String): List<AlbumEntity>

    @Transaction
    @Query(
        """
        SELECT * FROM albums
        WHERE serverId = :serverId AND isStarred = 1
        ORDER BY COALESCE(starredAtEpochMs, 0) DESC, title COLLATE NOCASE ASC
        """,
    )
    fun observeStarredAlbums(serverId: String): Flow<List<AlbumWithRelations>>

    @Query(
        """
        UPDATE albums
        SET isStarred = :isStarred,
            starredAtEpochMs = :starredAtEpochMs
        WHERE serverId = :serverId AND id = :albumId
        """,
    )
    suspend fun setAlbumStarred(
        serverId: String,
        albumId: String,
        isStarred: Boolean,
        starredAtEpochMs: Long?,
    )

    @Query(
        """
        UPDATE albums
        SET isStarred = 0, starredAtEpochMs = NULL
        WHERE serverId = :serverId AND isStarred = 1
        """,
    )
    suspend fun clearStarredFlags(serverId: String)

    @Query(
        """
        SELECT COUNT(*) FROM albums
        WHERE serverId = :serverId
          AND (:musicFolderId IS NULL OR musicFolderId = :musicFolderId)
        """,
    )
    fun observeCountByServer(serverId: String, musicFolderId: String?): Flow<Int>

    @Query("SELECT COUNT(*) FROM albums WHERE serverId = :serverId")
    suspend fun countByServer(serverId: String): Int


    @Query("DELETE FROM albums WHERE serverId = :serverId")
    suspend fun deleteByServer(serverId: String)

    private companion object {
        const val SQLITE_BIND_CHUNK_SIZE = 500
    }
}
