package com.amplayer.navidrome.core.database.dao

import androidx.paging.PagingSource
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import com.amplayer.navidrome.core.database.entity.SongArtistCrossRef
import com.amplayer.navidrome.core.database.entity.SongEntity
import com.amplayer.navidrome.core.database.entity.SongGenreCrossRef
import com.amplayer.navidrome.core.database.entity.SongWithRelations
import kotlinx.coroutines.flow.Flow

data class SongGenreCoverRow(
    val genreName: String,
    val coverArtId: String,
)

internal const val SELECT_TOP_SONGS_BY_ARTIST_SQL = """
    SELECT * FROM songs
    WHERE serverId = :serverId
      AND id IN (
          SELECT id FROM songs
          WHERE serverId = :serverId AND artistId = :artistId
          UNION
          SELECT songId FROM song_artist_cross_ref
          WHERE serverId = :serverId AND artistId = :artistId
      )
    ORDER BY
      playCount DESC,
      isStarred DESC,
      COALESCE(userRating, 0) DESC,
      COALESCE(year, 0) DESC,
      title COLLATE NOCASE ASC,
      id ASC
    LIMIT :limit
"""

@Dao
interface SongDao {

    @Upsert
    suspend fun upsertSongs(songs: List<SongEntity>)

    @Upsert
    suspend fun upsertSong(song: SongEntity)

    @Query(
        """
        DELETE FROM song_artist_cross_ref
        WHERE serverId = :serverId AND songId IN (:songIds)
        """,
    )
    suspend fun deleteArtistCrossRefsForSongs(serverId: String, songIds: List<String>)

    @Upsert
    suspend fun upsertArtistCrossRefs(refs: List<SongArtistCrossRef>)

    @Query(
        """
        DELETE FROM song_genre_cross_ref
        WHERE serverId = :serverId AND songId IN (:songIds)
        """,
    )
    suspend fun deleteGenreCrossRefsForSongs(serverId: String, songIds: List<String>)

    @Upsert
    suspend fun upsertGenreCrossRefs(refs: List<SongGenreCrossRef>)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertSongsIgnore(songs: List<SongEntity>): List<Long>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertArtistCrossRefsIgnore(refs: List<SongArtistCrossRef>)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertGenreCrossRefsIgnore(refs: List<SongGenreCrossRef>)

    @Query(
        """
        SELECT * FROM songs
        WHERE serverId = :serverId AND id IN (:songIds)
        """,
    )
    suspend fun getSongEntitiesByIds(serverId: String, songIds: List<String>): List<SongEntity>

    @Transaction
    suspend fun upsertSongsWithRefs(
        serverId: String,
        songs: List<SongEntity>,
        artistRefs: List<SongArtistCrossRef>,
        genreRefs: List<SongGenreCrossRef>,
        preserveExistingMetadata: Boolean = false,
    ) {
        if (songs.isEmpty()) return
        val effectiveSongs = if (preserveExistingMetadata) {
            val existingById = HashMap<String, SongEntity>(songs.size)
            songs.map { it.id }.chunked(SQLITE_BIND_CHUNK_SIZE).forEach { chunk ->
                getSongEntitiesByIds(serverId = serverId, songIds = chunk).forEach { row ->
                    existingById[row.id] = row
                }
            }
            if (existingById.isEmpty()) {
                songs
            } else {
                songs.map { entity ->
                    val existing = existingById[entity.id] ?: return@map entity
                    val mergedStarred = entity.isStarred || existing.isStarred
                    entity.copy(
                        replayGain = entity.replayGain ?: existing.replayGain,
                        composers = entity.composers.ifEmpty { existing.composers },
                        recordLabel = entity.recordLabel?.takeIf { it.isNotBlank() } ?: existing.recordLabel,
                        catalogNumber = entity.catalogNumber?.takeIf { it.isNotBlank() } ?: existing.catalogNumber,
                        releaseVersion = entity.releaseVersion?.takeIf { it.isNotBlank() } ?: existing.releaseVersion,
                        originalReleaseDate = entity.originalReleaseDate?.takeIf { it.isNotBlank() }
                            ?: existing.originalReleaseDate,
                        musicBrainzId = entity.musicBrainzId?.takeIf { it.isNotBlank() } ?: existing.musicBrainzId,
                        dynamicRangeDr = entity.dynamicRangeDr ?: existing.dynamicRangeDr,
                        dynamicRangeSource = entity.dynamicRangeSource?.takeIf { it.isNotBlank() }
                            ?: existing.dynamicRangeSource,
                        bpm = entity.bpm ?: existing.bpm,
                        musicFolderId = entity.musicFolderId ?: existing.musicFolderId,
                        isStarred = mergedStarred,
                        starredAtEpochMs = entity.starredAtEpochMs ?: if (mergedStarred) existing.starredAtEpochMs else null,
                        userRating = entity.userRating ?: existing.userRating,
                        playedAtEpochMs = listOfNotNull(existing.playedAtEpochMs, entity.playedAtEpochMs).maxOrNull(),
                        sourcePayloadJson = entity.sourcePayloadJson?.takeIf { it.isNotBlank() } ?: existing.sourcePayloadJson,
                    )
                }
            }
        } else {
            songs
        }
        upsertSongs(effectiveSongs)
        effectiveSongs.map { it.id }.chunked(SQLITE_BIND_CHUNK_SIZE).forEach { chunk ->
            deleteArtistCrossRefsForSongs(serverId = serverId, songIds = chunk)
            deleteGenreCrossRefsForSongs(serverId = serverId, songIds = chunk)
        }
        if (artistRefs.isNotEmpty()) {
            upsertArtistCrossRefs(artistRefs)
        }
        if (genreRefs.isNotEmpty()) {
            upsertGenreCrossRefs(genreRefs)
        }
    }

    @Query(
        """
        SELECT id
        FROM songs
        WHERE serverId = :serverId
          AND id IN (:songIds)
          AND (sourcePayloadJson IS NULL OR sourcePayloadJson = '')
        """,
    )
    suspend fun findSongIdsWithMissingSourcePayload(
        serverId: String,
        songIds: List<String>,
    ): List<String>

    @Query(
        """
        UPDATE songs
        SET sourcePayloadJson = :sourcePayloadJson
        WHERE serverId = :serverId
          AND id = :songId
          AND (sourcePayloadJson IS NULL OR sourcePayloadJson = '')
        """,
    )
    suspend fun backfillSourcePayloadIfMissing(
        serverId: String,
        songId: String,
        sourcePayloadJson: String,
    )

    /**
     * Inserts only songs whose `(serverId, id)` row does not yet exist in `songs`, along with
     * their artist and genre cross-refs. Existing catalog rows and cross-refs remain untouched so
     * non-catalog writers (such as playback queue/history/star/download persistence) cannot
     * overwrite newer metadata or favorite flags. If an existing row has no `sourcePayloadJson`
     * while the incoming stub supplies one, only `sourcePayloadJson` is backfilled losslessly.
     */
    @Transaction
    suspend fun insertMissingSongsWithRefs(
        serverId: String,
        songs: List<SongEntity>,
        artistRefs: List<SongArtistCrossRef>,
        genreRefs: List<SongGenreCrossRef>,
    ) {
        if (songs.isEmpty()) return
        require(songs.all { it.serverId == serverId }) {
            "All songs must belong to serverId=$serverId"
        }
        val uniqueSongs = songs.distinctBy { it.id }
        val rowIds = insertSongsIgnore(uniqueSongs)
        val insertedSongIds = HashSet<String>(uniqueSongs.size)
        var backfillPayloadsBySongId: LinkedHashMap<String, String>? = null
        uniqueSongs.forEachIndexed { index, song ->
            if (rowIds.getOrNull(index)?.let { it != -1L } == true) {
                insertedSongIds.add(song.id)
            } else {
                val payload = song.sourcePayloadJson?.takeIf { it.isNotBlank() }
                if (payload != null) {
                    val candidates = backfillPayloadsBySongId
                        ?: LinkedHashMap<String, String>().also { backfillPayloadsBySongId = it }
                    candidates[song.id] = payload
                }
            }
        }
        val candidates = backfillPayloadsBySongId
        if (!candidates.isNullOrEmpty()) {
            candidates.keys.chunked(SQLITE_BIND_CHUNK_SIZE).forEach { chunk ->
                val missingIds = findSongIdsWithMissingSourcePayload(
                    serverId = serverId,
                    songIds = chunk,
                )
                for (missingId in missingIds) {
                    val payload = candidates[missingId] ?: continue
                    backfillSourcePayloadIfMissing(
                        serverId = serverId,
                        songId = missingId,
                        sourcePayloadJson = payload,
                    )
                }
            }
        }
        if (insertedSongIds.isEmpty()) return
        val missingArtistRefs = artistRefs.filter {
            it.serverId == serverId && it.songId in insertedSongIds
        }
        if (missingArtistRefs.isNotEmpty()) {
            insertArtistCrossRefsIgnore(missingArtistRefs)
        }
        val missingGenreRefs = genreRefs.filter {
            it.serverId == serverId && it.songId in insertedSongIds
        }
        if (missingGenreRefs.isNotEmpty()) {
            insertGenreCrossRefsIgnore(missingGenreRefs)
        }
    }

    @Transaction
    @Query(
        """
        SELECT * FROM songs
        WHERE serverId = :serverId AND id = :songId
        LIMIT 1
        """,
    )
    suspend fun getSong(serverId: String, songId: String): SongWithRelations?

    @Transaction
    @Query(
        """
        SELECT * FROM songs
        WHERE serverId = :serverId AND id IN (:songIds)
        """,
    )
    suspend fun getSongsByIds(serverId: String, songIds: List<String>): List<SongWithRelations>

    @Transaction
    @Query(
        """
        SELECT * FROM songs
        WHERE serverId = :serverId
        ORDER BY RANDOM()
        LIMIT :limit
        """,
    )
    suspend fun getRandomSongs(serverId: String, limit: Int): List<SongWithRelations>

    @Query(
        """
        UPDATE songs
        SET isStarred = :isStarred,
            starredAtEpochMs = :starredAtEpochMs
        WHERE serverId = :serverId AND id = :songId
        """,
    )
    suspend fun setSongStarred(
        serverId: String,
        songId: String,
        isStarred: Boolean,
        starredAtEpochMs: Long?,
    )

    @Query(
        """
        UPDATE songs
        SET userRating = :rating
        WHERE serverId = :serverId AND id = :songId
        """,
    )
    suspend fun setSongRating(
        serverId: String,
        songId: String,
        rating: Int?,
    )

    @Query(
        """
        UPDATE songs
        SET playCount = playCount + 1,
            playedAtEpochMs = CASE
                WHEN playedAtEpochMs IS NULL OR playedAtEpochMs < :playedAtEpochMs THEN :playedAtEpochMs
                ELSE playedAtEpochMs
            END
        WHERE serverId = :serverId AND id = :songId
        """,
    )
    suspend fun recordScrobblePlay(
        serverId: String,
        songId: String,
        playedAtEpochMs: Long,
    )

    @Transaction
    @Query(
        """
        SELECT * FROM songs
        WHERE serverId = :serverId AND albumId = :albumId
        ORDER BY discNumber ASC, COALESCE(trackNumber, 2147483647) ASC, title COLLATE NOCASE ASC
        """,
    )
    fun observeSongsByAlbum(serverId: String, albumId: String): Flow<List<SongWithRelations>>

    @Transaction
    @Query(
        """
        SELECT * FROM songs
        WHERE serverId = :serverId AND albumId = :albumId
        ORDER BY discNumber ASC, COALESCE(trackNumber, 2147483647) ASC, title COLLATE NOCASE ASC
        """,
    )
    suspend fun getSongsByAlbum(serverId: String, albumId: String): List<SongWithRelations>

    @Transaction
    @Query(
        """
        SELECT * FROM songs
        WHERE serverId = :serverId AND albumId IN (:albumIds)
        ORDER BY albumId ASC, discNumber ASC, COALESCE(trackNumber, 2147483647) ASC, title COLLATE NOCASE ASC
        """,
    )
    suspend fun getSongsByAlbumIds(serverId: String, albumIds: List<String>): List<SongWithRelations>

    @Transaction
    @Query(
        """
        SELECT * FROM songs
        WHERE serverId = :serverId
          AND id IN (
              SELECT id FROM songs
              WHERE serverId = :serverId AND artistId = :artistId
              UNION
              SELECT songId FROM song_artist_cross_ref
              WHERE serverId = :serverId AND artistId = :artistId
          )
        ORDER BY albumId ASC, discNumber ASC, COALESCE(trackNumber, 2147483647) ASC, title COLLATE NOCASE ASC
        """,
    )
    suspend fun getSongsByArtist(serverId: String, artistId: String): List<SongWithRelations>

    @Transaction
    @Query(SELECT_TOP_SONGS_BY_ARTIST_SQL)
    suspend fun getTopSongsByArtist(
        serverId: String,
        artistId: String,
        limit: Int,
    ): List<SongWithRelations>

    @Query(
        """
        SELECT ref.genreName AS genreName, s.coverArtId AS coverArtId
        FROM song_genre_cross_ref AS ref
        INNER JOIN songs AS s
            ON s.serverId = ref.serverId AND s.id = ref.songId
        WHERE ref.serverId = :serverId
          AND (:musicFolderId IS NULL OR s.musicFolderId = :musicFolderId)
          AND s.coverArtId IS NOT NULL
          AND s.coverArtId != ''
        GROUP BY ref.genreName COLLATE NOCASE
        """,
    )
    suspend fun getSongGenreCoverSamples(
        serverId: String,
        musicFolderId: String?,
    ): List<SongGenreCoverRow>

    @Query("SELECT * FROM songs WHERE serverId = :serverId")
    suspend fun getAllByServer(serverId: String): List<SongEntity>

    @Transaction
    @Query(
        """
        SELECT * FROM songs
        WHERE serverId = :serverId
          AND id IN (
              SELECT id FROM songs
              WHERE serverId = :serverId AND artistId = :artistId
              UNION
              SELECT songId FROM song_artist_cross_ref
              WHERE serverId = :serverId AND artistId = :artistId
          )
        ORDER BY playCount DESC, title COLLATE NOCASE ASC
        """,
    )
    fun observeSongsByArtist(serverId: String, artistId: String): Flow<List<SongWithRelations>>

    @Transaction
    @Query(
        """
        SELECT songs.* FROM songs
        INNER JOIN song_genre_cross_ref AS ref
            ON songs.serverId = ref.serverId AND songs.id = ref.songId
        WHERE ref.serverId = :serverId AND ref.genreName = :genreName
        ORDER BY songs.playCount DESC, songs.title COLLATE NOCASE ASC
        """,
    )
    fun observeSongsByGenre(serverId: String, genreName: String): Flow<List<SongWithRelations>>

    @Transaction
    @Query(
        """
        SELECT songs.* FROM songs
        INNER JOIN playlist_song_cross_ref AS ref
            ON songs.serverId = ref.serverId AND songs.id = ref.songId
        WHERE ref.serverId = :serverId AND ref.playlistId = :playlistId
        ORDER BY ref.position ASC
        """,
    )
    fun observeSongsByPlaylist(serverId: String, playlistId: String): Flow<List<SongWithRelations>>

    @Transaction
    @Query(
        """
        SELECT songs.* FROM songs
        INNER JOIN playlist_song_cross_ref AS ref
            ON songs.serverId = ref.serverId AND songs.id = ref.songId
        WHERE ref.serverId = :serverId AND ref.playlistId = :playlistId
        ORDER BY ref.position ASC
        """,
    )
    suspend fun getSongsByPlaylist(serverId: String, playlistId: String): List<SongWithRelations>

    @Transaction
    @Query(
        """
        SELECT * FROM songs
        WHERE serverId = :serverId AND isStarred = 1
        ORDER BY COALESCE(starredAtEpochMs, 0) DESC, title COLLATE NOCASE ASC
        """,
    )
    fun observeStarredSongs(serverId: String): Flow<List<SongWithRelations>>

    @Query(
        """
        UPDATE songs
        SET isStarred = 0, starredAtEpochMs = NULL
        WHERE serverId = :serverId AND isStarred = 1
        """,
    )
    suspend fun clearStarredFlags(serverId: String)

    @Query(
        """
        UPDATE songs
        SET isStarred = 0, starredAtEpochMs = NULL
        WHERE serverId = :serverId AND isStarred = 1 AND musicFolderId = :musicFolderId
        """,
    )
    suspend fun clearStarredFlagsForFolder(serverId: String, musicFolderId: String)

    @Query("SELECT COUNT(*) FROM songs WHERE serverId = :serverId AND isStarred = 1")
    fun observeStarredCountByServer(serverId: String): Flow<Int>

    @Query("SELECT COUNT(*) FROM songs WHERE serverId = :serverId")
    suspend fun countByServer(serverId: String): Int

    @Query("SELECT COUNT(*) FROM songs WHERE serverId = :serverId")
    fun observeSongCountByServer(serverId: String): Flow<Int>

    /**
     * Lightweight SQLite `COUNT(*)` returning the 0-based row offset in [pagingSourceAllSongsByTitle]
     * of the first song whose `title COLLATE NOCASE >= :prefix` without loading rows into RAM.
     */
    @Query(
        """
        SELECT COUNT(*) FROM songs
        WHERE serverId = :serverId
          AND title COLLATE NOCASE < :prefix
        """,
    )
    suspend fun countSongsBeforeTitlePrefix(serverId: String, prefix: String): Int

    /**
     * Lightweight SQLite `COUNT(*)` returning the 0-based row offset in [pagingSourceAllSongsByArtist]
     * of the first song whose `displayArtist COLLATE NOCASE >= :prefix` without loading rows into RAM.
     */
    @Query(
        """
        SELECT COUNT(*) FROM songs
        WHERE serverId = :serverId
          AND displayArtist COLLATE NOCASE < :prefix
        """,
    )
    suspend fun countSongsBeforeArtistPrefix(serverId: String, prefix: String): Int

    @Transaction
    @Query(
        """
        SELECT * FROM songs
        WHERE serverId = :serverId
        ORDER BY title COLLATE NOCASE ASC, displayArtist COLLATE NOCASE ASC, id ASC
        """,
    )
    fun observeAllSongsByTitle(serverId: String): Flow<List<SongWithRelations>>

    @Transaction
    @Query(
        """
        SELECT * FROM songs
        WHERE serverId = :serverId
        ORDER BY displayArtist COLLATE NOCASE ASC,
                 COALESCE(albumTitle, '') COLLATE NOCASE ASC,
                 discNumber ASC,
                 COALESCE(trackNumber, 2147483647) ASC,
                 title COLLATE NOCASE ASC,
                 id ASC
        """,
    )
    fun observeAllSongsByArtist(serverId: String): Flow<List<SongWithRelations>>

    @Transaction
    @Query(
        """
        SELECT * FROM songs
        WHERE serverId = :serverId
        ORDER BY CASE WHEN createdAtEpochMs IS NOT NULL AND createdAtEpochMs > 0 THEN 0 ELSE 1 END ASC,
                 COALESCE(createdAtEpochMs, 0) DESC,
                 title COLLATE NOCASE ASC,
                 id ASC
        """,
    )
    fun observeAllSongsByRecentlyAdded(serverId: String): Flow<List<SongWithRelations>>

    @Transaction
    @Query(
        """
        SELECT * FROM songs
        WHERE serverId = :serverId
        ORDER BY CASE WHEN year IS NOT NULL AND year > 0 THEN 0 ELSE 1 END ASC,
                 COALESCE(year, 0) DESC,
                 title COLLATE NOCASE ASC,
                 id ASC
        """,
    )
    fun observeAllSongsByReleaseYear(serverId: String): Flow<List<SongWithRelations>>

    @Transaction
    @Query(
        """
        SELECT * FROM songs
        WHERE serverId = :serverId
        ORDER BY durationMs DESC, title COLLATE NOCASE ASC, id ASC
        """,
    )
    fun observeAllSongsByDuration(serverId: String): Flow<List<SongWithRelations>>

    @Transaction
    @Query(
        """
        SELECT * FROM songs
        WHERE serverId = :serverId
        ORDER BY title COLLATE NOCASE ASC, displayArtist COLLATE NOCASE ASC, id ASC
        """,
    )
    fun pagingSourceAllSongsByTitle(serverId: String): PagingSource<Int, SongWithRelations>

    @Transaction
    @Query(
        """
        SELECT * FROM songs
        WHERE serverId = :serverId
        ORDER BY displayArtist COLLATE NOCASE ASC,
                 COALESCE(albumTitle, '') COLLATE NOCASE ASC,
                 discNumber ASC,
                 COALESCE(trackNumber, 2147483647) ASC,
                 title COLLATE NOCASE ASC,
                 id ASC
        """,
    )
    fun pagingSourceAllSongsByArtist(serverId: String): PagingSource<Int, SongWithRelations>

    @Transaction
    @Query(
        """
        SELECT * FROM songs
        WHERE serverId = :serverId
        ORDER BY CASE WHEN createdAtEpochMs IS NOT NULL AND createdAtEpochMs > 0 THEN 0 ELSE 1 END ASC,
                 COALESCE(createdAtEpochMs, 0) DESC,
                 title COLLATE NOCASE ASC,
                 id ASC
        """,
    )
    fun pagingSourceAllSongsByRecentlyAdded(serverId: String): PagingSource<Int, SongWithRelations>

    @Transaction
    @Query(
        """
        SELECT * FROM songs
        WHERE serverId = :serverId
        ORDER BY CASE WHEN year IS NOT NULL AND year > 0 THEN 0 ELSE 1 END ASC,
                 COALESCE(year, 0) DESC,
                 title COLLATE NOCASE ASC,
                 id ASC
        """,
    )
    fun pagingSourceAllSongsByReleaseYear(serverId: String): PagingSource<Int, SongWithRelations>

    @Transaction
    @Query(
        """
        SELECT * FROM songs
        WHERE serverId = :serverId
        ORDER BY durationMs DESC, title COLLATE NOCASE ASC, id ASC
        """,
    )
    fun pagingSourceAllSongsByDuration(serverId: String): PagingSource<Int, SongWithRelations>

    @Query("DELETE FROM songs WHERE serverId = :serverId")
    suspend fun deleteByServer(serverId: String)

    private companion object {
        const val SQLITE_BIND_CHUNK_SIZE = 500
    }
}
