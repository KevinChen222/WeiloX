package com.amplayer.navidrome.core.database.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import com.amplayer.navidrome.core.database.entity.SongLyricsCacheEntity
import kotlinx.coroutines.flow.Flow

data class SongLyricsOffsetProjection(
    val songId: String,
    val userOffsetMs: Long,
)

@Dao
interface LyricsCacheDao {

    @Upsert
    suspend fun upsert(entry: SongLyricsCacheEntity)

    @Query(
        """
        SELECT * FROM song_lyrics_cache
        WHERE serverId = :serverId AND songId = :songId
        LIMIT 1
        """,
    )
    suspend fun getBySongId(serverId: String, songId: String): SongLyricsCacheEntity?

    @Query(
        """
        SELECT * FROM song_lyrics_cache
        WHERE serverId = :serverId AND songId = :songId
        LIMIT 1
        """,
    )
    fun observeBySongId(serverId: String, songId: String): Flow<SongLyricsCacheEntity?>

    @Query(
        """
        UPDATE song_lyrics_cache
        SET userOffsetMs = :userOffsetMs
        WHERE serverId = :serverId AND songId = :songId
        """,
    )
    suspend fun updateUserOffsetMs(serverId: String, songId: String, userOffsetMs: Long): Int

    @Query(
        """
        DELETE FROM song_lyrics_cache
        WHERE serverId = :serverId AND songId = :songId
        """,
    )
    suspend fun deleteBySongId(serverId: String, songId: String)

    @Query("DELETE FROM song_lyrics_cache WHERE serverId = :serverId")
    suspend fun deleteByServer(serverId: String)
}
