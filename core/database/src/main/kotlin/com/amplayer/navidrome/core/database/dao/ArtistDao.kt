package com.amplayer.navidrome.core.database.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import com.amplayer.navidrome.core.database.entity.ArtistEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface ArtistDao {

    @Upsert
    suspend fun upsertArtists(artists: List<ArtistEntity>)

    @Upsert
    suspend fun upsertArtist(artist: ArtistEntity)

    @Query(
        """
        SELECT * FROM artists
        WHERE serverId = :serverId
        ORDER BY COALESCE(sortName, name) COLLATE NOCASE ASC
        """,
    )
    fun observeArtists(serverId: String): Flow<List<ArtistEntity>>

    @Query(
        """
        SELECT * FROM artists
        WHERE serverId = :serverId AND id = :artistId
        LIMIT 1
        """,
    )
    fun observeArtist(serverId: String, artistId: String): Flow<ArtistEntity?>

    @Query(
        """
        SELECT * FROM artists
        WHERE serverId = :serverId AND id = :artistId
        LIMIT 1
        """,
    )
    suspend fun getArtist(serverId: String, artistId: String): ArtistEntity?

    @Query("SELECT * FROM artists WHERE serverId = :serverId")
    suspend fun getAllByServer(serverId: String): List<ArtistEntity>

    @Query("SELECT * FROM artists WHERE serverId = :serverId AND id IN (:artistIds)")
    suspend fun getArtistsByIds(serverId: String, artistIds: List<String>): List<ArtistEntity>

    @Query(
        """
        SELECT * FROM artists
        WHERE serverId = :serverId
        ORDER BY RANDOM()
        LIMIT :limit
        """,
    )
    suspend fun getRandomArtists(serverId: String, limit: Int): List<ArtistEntity>

    @Query("SELECT id FROM artists WHERE serverId = :serverId")
    suspend fun getAllIdsByServer(serverId: String): List<String>

    @Query("DELETE FROM artists WHERE serverId = :serverId AND id IN (:artistIds)")
    suspend fun deleteByIds(serverId: String, artistIds: List<String>)

    @Query("SELECT COUNT(*) FROM artists WHERE serverId = :serverId")
    fun observeCountByServer(serverId: String): Flow<Int>

    @Query("SELECT COUNT(*) FROM artists WHERE serverId = :serverId AND isStarred = 1")
    fun observeStarredCountByServer(serverId: String): Flow<Int>

    @Query(
        """
        SELECT * FROM artists
        WHERE serverId = :serverId AND isStarred = 1
        ORDER BY COALESCE(starredAtEpochMs, 0) DESC, name COLLATE NOCASE ASC
        """,
    )
    fun observeStarredArtists(serverId: String): Flow<List<ArtistEntity>>

    @Query(
        """
        UPDATE artists
        SET isStarred = :isStarred,
            starredAtEpochMs = :starredAtEpochMs
        WHERE serverId = :serverId AND id = :artistId
        """,
    )
    suspend fun setArtistStarred(
        serverId: String,
        artistId: String,
        isStarred: Boolean,
        starredAtEpochMs: Long?,
    )

    @Query(
        """
        UPDATE artists
        SET isStarred = 0, starredAtEpochMs = NULL
        WHERE serverId = :serverId AND isStarred = 1
        """,
    )
    suspend fun clearStarredFlags(serverId: String)

    @Query("DELETE FROM artists WHERE serverId = :serverId")
    suspend fun deleteByServer(serverId: String)
}
