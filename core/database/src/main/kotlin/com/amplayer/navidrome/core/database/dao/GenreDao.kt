package com.amplayer.navidrome.core.database.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import com.amplayer.navidrome.core.database.entity.GenreEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface GenreDao {

    @Upsert
    suspend fun upsertGenres(genres: List<GenreEntity>)

    @Query(
        """
        SELECT * FROM genres
        WHERE serverId = :serverId
        ORDER BY songCount DESC, albumCount DESC, name COLLATE NOCASE ASC
        """,
    )
    fun observeGenres(serverId: String): Flow<List<GenreEntity>>

    @Query("SELECT * FROM genres WHERE serverId = :serverId")
    suspend fun getAllByServer(serverId: String): List<GenreEntity>

    @Query("SELECT COUNT(*) FROM genres WHERE serverId = :serverId")
    fun observeCountByServer(serverId: String): Flow<Int>

    @Query("DELETE FROM genres WHERE serverId = :serverId")
    suspend fun deleteByServer(serverId: String)
}
