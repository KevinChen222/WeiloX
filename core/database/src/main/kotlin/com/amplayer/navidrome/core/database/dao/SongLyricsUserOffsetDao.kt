package com.amplayer.navidrome.core.database.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import com.amplayer.navidrome.core.database.CachedLyricsRecord
import com.amplayer.navidrome.core.database.entity.SongLyricsUserOffsetEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface SongLyricsUserOffsetDao {

    @Upsert
    suspend fun upsert(entry: SongLyricsUserOffsetEntity)

    @Query(
        """
        SELECT * FROM song_lyrics_user_offsets
        WHERE serverId = :serverId AND songId = :songId
        LIMIT 1
        """,
    )
    suspend fun getBySongId(serverId: String, songId: String): SongLyricsUserOffsetEntity?

    @Query(
        """
        SELECT * FROM song_lyrics_user_offsets
        WHERE serverId = :serverId AND songId = :songId
        LIMIT 1
        """,
    )
    fun observeBySongId(serverId: String, songId: String): Flow<SongLyricsUserOffsetEntity?>

    @Query(
        """
        SELECT songId, userOffsetMs FROM song_lyrics_user_offsets
        WHERE serverId = :serverId AND userOffsetMs != 0
        """,
    )
    fun observeNonZeroUserOffsets(serverId: String): Flow<List<SongLyricsOffsetProjection>>

    @Query(
        """
        DELETE FROM song_lyrics_user_offsets
        WHERE serverId = :serverId AND songId = :songId
        """,
    )
    suspend fun deleteBySongId(serverId: String, songId: String)

    @Query("DELETE FROM song_lyrics_user_offsets WHERE serverId = :serverId")
    suspend fun deleteByServer(serverId: String)

    @Transaction
    suspend fun setUserOffsetMs(
        serverId: String,
        songId: String,
        userOffsetMs: Long,
        nowEpochMs: Long,
    ): Long {
        val clamped = CachedLyricsRecord.clampUserOffsetMs(userOffsetMs)
        if (clamped == 0L) {
            deleteBySongId(serverId = serverId, songId = songId)
        } else {
            upsert(
                SongLyricsUserOffsetEntity(
                    serverId = serverId,
                    songId = songId,
                    userOffsetMs = clamped,
                    updatedAtEpochMs = nowEpochMs,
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
        if (clamped == 0L) {
            if (existing != null) {
                deleteBySongId(serverId = serverId, songId = songId)
            }
        } else {
            upsert(
                SongLyricsUserOffsetEntity(
                    serverId = serverId,
                    songId = songId,
                    userOffsetMs = clamped,
                    updatedAtEpochMs = nowEpochMs,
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
            val clamped = CachedLyricsRecord.clampUserOffsetMs(offsetMs)
            if (clamped == 0L) {
                deleteBySongId(serverId = serverId, songId = songId)
            } else {
                upsert(
                    SongLyricsUserOffsetEntity(
                        serverId = serverId,
                        songId = songId,
                        userOffsetMs = clamped,
                        updatedAtEpochMs = nowEpochMs,
                    ),
                )
            }
        }
    }
}
