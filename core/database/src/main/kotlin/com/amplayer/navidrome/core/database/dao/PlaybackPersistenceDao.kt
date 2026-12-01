package com.amplayer.navidrome.core.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import com.amplayer.navidrome.core.database.entity.ListeningHistoryEntity
import com.amplayer.navidrome.core.database.entity.PlaybackQueueItemEntity
import com.amplayer.navidrome.core.database.entity.PlaybackQueueStateEntity
import com.amplayer.navidrome.core.database.entity.SongWithRelations
import kotlinx.coroutines.flow.Flow

@Dao
interface PlaybackPersistenceDao {

    @Upsert
    suspend fun upsertQueueState(state: PlaybackQueueStateEntity)

    @Query(
        """
        SELECT * FROM playback_queue_state
        WHERE serverId = :serverId
        LIMIT 1
        """,
    )
    suspend fun getQueueState(serverId: String): PlaybackQueueStateEntity?

    @Query(
        """
        UPDATE playback_queue_state
        SET currentIndex = :currentIndex,
            positionMs = :positionMs,
            updatedAtEpochMs = :updatedAtEpochMs
        WHERE serverId = :serverId
        """,
    )
    suspend fun updatePlaybackPosition(
        serverId: String,
        currentIndex: Int,
        positionMs: Long,
        updatedAtEpochMs: Long,
    )

    @Query("DELETE FROM playback_queue_state WHERE serverId = :serverId")
    suspend fun deleteQueueStateByServer(serverId: String)

    @Upsert
    suspend fun upsertQueueItems(items: List<PlaybackQueueItemEntity>)

    @Query(
        """
        SELECT * FROM playback_queue_items
        WHERE serverId = :serverId
        ORDER BY orderIndex ASC
        """,
    )
    suspend fun getQueueItems(serverId: String): List<PlaybackQueueItemEntity>

    @Query("DELETE FROM playback_queue_items WHERE serverId = :serverId")
    suspend fun deleteQueueItemsByServer(serverId: String)

    @Insert
    suspend fun insertHistoryEntry(entry: ListeningHistoryEntity): Long

    @Transaction
    @Query(
        """
        SELECT songs.* FROM songs
        INNER JOIN listening_history AS h
            ON songs.serverId = h.serverId AND songs.id = h.songId
        WHERE h.serverId = :serverId
        ORDER BY h.playedAtEpochMs DESC, h.id DESC
        LIMIT :limit
        """,
    )
    fun observeRecentHistory(
        serverId: String,
        limit: Int,
    ): Flow<List<SongWithRelations>>

    @Query("DELETE FROM listening_history WHERE serverId = :serverId")
    suspend fun deleteHistoryByServer(serverId: String)
}
