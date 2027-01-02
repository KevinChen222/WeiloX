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
    SELECT * FROM albums
    WHERE serverId = :serverId
      AND id IN (
          SELECT id FROM albums
          WHERE serverId = :serverId AND artistId = :artistId
          UNION
          SELECT albumId FROM album_artist_cross_ref
          WHERE serverId = :serverId AND artistId = :artistId
      )
    ORDER BY
      CASE WHEN year IS NULL OR year <= 0 THEN 1 ELSE 0 END ASC,
      CASE WHEN year IS NULL OR year <= 0 THEN 0 ELSE year END DESC,
      COALESCE(NULLIF(sortName, ''), title) COLLATE NOCASE ASC,
      title COLLATE NOCASE ASC,
      id ASC
"""

internal const val SELECT_APPEARS_ON_ALBUMS_BY_ARTIST_SQL = """
    SELECT albums.* FROM albums
    WHERE albums.serverId = :serverId
      AND albums.id IN (
          SELECT DISTINCT s.albumId
          FROM songs AS s
          WHERE s.serverId = :serverId
            AND s.artistId = :artistId
            AND s.albumId IS NOT NULL
            AND s.albumId != ''
          UNION
          SELECT DISTINCT s.albumId
          FROM song_artist_cross_ref AS ref
          INNER JOIN songs AS s
              ON s.serverId = ref.serverId AND s.id = ref.songId
          WHERE ref.serverId = :serverId
            AND ref.artistId = :artistId
            AND s.albumId IS NOT NULL
            AND s.albumId != ''
      )
      AND albums.id NOT IN (
          SELECT id FROM albums
          WHERE serverId = :serverId AND artistId = :artistId
          UNION
          SELECT albumId FROM album_artist_cross_ref
          WHERE serverId = :serverId AND artistId = :artistId
      )
    ORDER BY
      CASE WHEN year IS NULL OR year <= 0 THEN 1 ELSE 0 END ASC,
      CASE WHEN year IS NULL OR year <= 0 THEN 0 ELSE year END DESC,
      COALESCE(NULLIF(sortName, ''), title) COLLATE NOCASE ASC,
      title COLLATE NOCASE ASC,
      id ASC
"""

data class AlbumCopyrightRow(
    val id: String,
    val copyright: String?,
)

data class AlbumGenreCoverRow(
    val coverArtId: String,
    val genres: List<String>,
)

data class ByGenreListCoverRow(
    val filterKey: String,
    val coverArtId: String,
    val minSortOrder: Int,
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
        SELECT * FROM albums
        WHERE serverId = :serverId AND id IN (:albumIds)
        """,
    )
    suspend fun getAlbumEntitiesByIds(serverId: String, albumIds: List<String>): List<AlbumEntity>

    @Query(
        """
        SELECT albumId FROM album_list_entries
        WHERE serverId = :serverId
          AND listType = :listType
          AND filterKey = :filterKey
          AND albumId IN (:albumIds)
        """,
    )
    suspend fun getExistingListEntryAlbumIds(
        serverId: String,
        listType: String,
        filterKey: String,
        albumIds: List<String>,
    ): List<String>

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
        val effectiveAlbums = if (preserveMissingCopyright) {
            val existingById = HashMap<String, AlbumEntity>(albums.size)
            albums.map { it.id }.chunked(SQLITE_BIND_CHUNK_SIZE).forEach { chunk ->
                getAlbumEntitiesByIds(serverId = serverId, albumIds = chunk).forEach { row ->
                    existingById[row.id] = row
                }
            }
            if (existingById.isEmpty()) {
                albums
            } else {
                albums.map { entity ->
                    val existing = existingById[entity.id] ?: return@map entity
                    val mergedStarred = entity.isStarred || existing.isStarred
                    entity.copy(
                        copyright = entity.copyright?.takeIf { it.isNotBlank() } ?: existing.copyright,
                        discTitles = entity.discTitles.ifEmpty { existing.discTitles },
                        recordLabel = entity.recordLabel?.takeIf { it.isNotBlank() } ?: existing.recordLabel,
                        catalogNumber = entity.catalogNumber?.takeIf { it.isNotBlank() } ?: existing.catalogNumber,
                        releaseVersion = entity.releaseVersion?.takeIf { it.isNotBlank() } ?: existing.releaseVersion,
                        originalReleaseDate = entity.originalReleaseDate?.takeIf { it.isNotBlank() }
                            ?: existing.originalReleaseDate,
                        musicBrainzId = entity.musicBrainzId?.takeIf { it.isNotBlank() } ?: existing.musicBrainzId,
                        releaseTypes = entity.releaseTypes.ifEmpty { existing.releaseTypes },
                        musicFolderId = entity.musicFolderId ?: existing.musicFolderId,
                        isStarred = mergedStarred,
                        starredAtEpochMs = entity.starredAtEpochMs
                            ?: if (mergedStarred) existing.starredAtEpochMs else null,
                        sourcePayloadJson = entity.sourcePayloadJson?.takeIf { it.isNotBlank() }
                            ?: existing.sourcePayloadJson,
                        description = entity.description?.takeIf { it.isNotBlank() } ?: existing.description,
                        isExplicit = entity.isExplicit ?: existing.isExplicit,
                    )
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

    @Transaction
    @Query(SELECT_APPEARS_ON_ALBUMS_BY_ARTIST_SQL)
    fun observeAppearsOnAlbumsByArtist(serverId: String, artistId: String): Flow<List<AlbumWithRelations>>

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
        UPDATE albums
        SET isStarred = 0, starredAtEpochMs = NULL
        WHERE serverId = :serverId AND isStarred = 1 AND musicFolderId = :musicFolderId
        """,
    )
    suspend fun clearStarredFlagsForFolder(serverId: String, musicFolderId: String)

    @Query("SELECT COUNT(*) FROM albums WHERE serverId = :serverId AND isStarred = 1")
    fun observeStarredCountByServer(serverId: String): Flow<Int>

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

    @Query(
        """
        SELECT coverArtId, genres FROM albums
        WHERE serverId = :serverId
          AND (:musicFolderId IS NULL OR musicFolderId = :musicFolderId)
          AND coverArtId IS NOT NULL
          AND coverArtId != ''
          AND genres != '[]'
        ORDER BY playCount DESC, COALESCE(createdAtEpochMs, 0) DESC, id ASC
        LIMIT :limit
        """,
    )
    suspend fun getAlbumGenreCoverSamples(
        serverId: String,
        musicFolderId: String?,
        limit: Int = 2000,
    ): List<AlbumGenreCoverRow>

    @Query(
        """
        SELECT e.filterKey AS filterKey, a.coverArtId AS coverArtId, MIN(e.sortOrder) AS minSortOrder
        FROM album_list_entries AS e
        INNER JOIN albums AS a
            ON a.serverId = e.serverId AND a.id = e.albumId
        WHERE e.serverId = :serverId
          AND e.listType = :listType
          AND a.coverArtId IS NOT NULL
          AND a.coverArtId != ''
        GROUP BY e.filterKey
        """,
    )
    suspend fun getByGenreListCoverSamples(
        serverId: String,
        listType: String,
    ): List<ByGenreListCoverRow>

    @Query("DELETE FROM albums WHERE serverId = :serverId")
    suspend fun deleteByServer(serverId: String)

    @Query(HomeTopPicksSql.SELECT_CANDIDATE_ALBUM_IDS_SQL)
    suspend fun getTopPickCandidateAlbumIds(
        serverId: String,
        musicFolderId: String?,
        since30dMs: Long,
        dailySeed: Long,
        maxCandidates: Int = 200,
    ): List<String>

    @Transaction
    @Query(
        """
        SELECT * FROM albums
        WHERE serverId = :serverId AND id IN (:albumIds)
        """,
    )
    suspend fun getAlbumsWithRelationsByIds(
        serverId: String,
        albumIds: List<String>,
    ): List<AlbumWithRelations>

    @Query(HomeTopPicksSql.SELECT_SONG_AGGREGATES_BY_ALBUM_IDS_SQL)
    suspend fun getTopPickSongAggregatesByAlbumIds(
        serverId: String,
        albumIds: List<String>,
    ): List<TopPickAlbumSongAggregateRow>

    @Query(HomeTopPicksSql.SELECT_HISTORY_AGGREGATES_BY_ALBUM_IDS_SQL)
    suspend fun getTopPickHistoryAggregatesByAlbumIds(
        serverId: String,
        albumIds: List<String>,
        since30dMs: Long,
        since24hMs: Long,
    ): List<TopPickAlbumHistoryAggregateRow>

    private companion object {
        const val SQLITE_BIND_CHUNK_SIZE = 500
    }
}
