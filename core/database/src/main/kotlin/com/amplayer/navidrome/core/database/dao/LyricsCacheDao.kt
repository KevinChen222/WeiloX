package com.amplayer.navidrome.core.database.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import com.amplayer.navidrome.core.database.CachedLyricsRecord
import com.amplayer.navidrome.core.database.entity.SongLyricsCacheEntity
import com.amplayer.navidrome.core.model.LyricsSource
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
        SELECT songId, userOffsetMs FROM song_lyrics_cache
        WHERE serverId = :serverId AND userOffsetMs != 0
        """,
    )
    fun observeNonZeroUserOffsets(serverId: String): Flow<List<SongLyricsOffsetProjection>>

    @Query(
        """
        UPDATE song_lyrics_cache
        SET userOffsetMs = :userOffsetMs
        WHERE serverId = :serverId AND songId = :songId
        """,
    )
    suspend fun updateUserOffsetMs(serverId: String, songId: String, userOffsetMs: Long): Int

    @Transaction
    suspend fun setUserOffsetMs(
        serverId: String,
        songId: String,
        userOffsetMs: Long,
        nowEpochMs: Long,
    ): Long {
        val clamped = CachedLyricsRecord.clampUserOffsetMs(userOffsetMs)
        val updatedRows = updateUserOffsetMs(
            serverId = serverId,
            songId = songId,
            userOffsetMs = clamped,
        )
        if (updatedRows == 0 && clamped != 0L) {
            upsert(
                SongLyricsCacheEntity(
                    serverId = serverId,
                    songId = songId,
                    source = LyricsSource.LOCAL_CACHE.name,
                    rawPayload = "",
                    cachedAtEpochMs = nowEpochMs,
                    userOffsetMs = clamped,
                    formatVersion = 0,
                ),
            )
        }
        return clamped
    }

    @Transaction
    suspend fun adjustUserOffsetMs(
        serverId: String,
        songId: String,
        deltaMs: Long,
        nowEpochMs: Long,
    ): Long {
        val existing = getBySongId(serverId = serverId, songId = songId)
        val current = CachedLyricsRecord.clampUserOffsetMs(existing?.userOffsetMs ?: 0L)
        val boundedDelta = deltaMs.coerceIn(
            CachedLyricsRecord.MIN_USER_OFFSET_MS * 2L,
            CachedLyricsRecord.MAX_USER_OFFSET_MS * 2L,
        )
        val clamped = CachedLyricsRecord.clampUserOffsetMs(current + boundedDelta)
        if (existing != null) {
            updateUserOffsetMs(
                serverId = serverId,
                songId = songId,
                userOffsetMs = clamped,
            )
        } else if (clamped != 0L) {
            upsert(
                SongLyricsCacheEntity(
                    serverId = serverId,
                    songId = songId,
                    source = LyricsSource.LOCAL_CACHE.name,
                    rawPayload = "",
                    cachedAtEpochMs = nowEpochMs,
                    userOffsetMs = clamped,
                    formatVersion = 0,
                ),
            )
        }
        return clamped
    }

    @Transaction
    suspend fun restoreUserOffsets(
        serverId: String,
        offsetsBySongId: Map<String, Long>,
        nowEpochMs: Long,
    ) {
        offsetsBySongId.forEach { (songId, offsetMs) ->
            if (songId.isBlank()) return@forEach
            val updatedRows = updateUserOffsetMs(
                serverId = serverId,
                songId = songId,
                userOffsetMs = offsetMs,
            )
            if (updatedRows == 0 && offsetMs != 0L) {
                upsert(
                    SongLyricsCacheEntity(
                        serverId = serverId,
                        songId = songId,
                        source = LyricsSource.LOCAL_CACHE.name,
                        rawPayload = "",
                        cachedAtEpochMs = nowEpochMs,
                        userOffsetMs = offsetMs,
                        formatVersion = 0,
                    ),
                )
            }
        }
    }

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
