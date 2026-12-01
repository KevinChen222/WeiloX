package com.amplayer.navidrome.core.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Transaction
import com.amplayer.navidrome.core.database.entity.PendingScrobbleEntity
import com.amplayer.navidrome.core.database.entity.PendingStarMutationEntity

@Dao
interface SyncMutationDao {

    @Insert
    suspend fun insertScrobble(entity: PendingScrobbleEntity): Long

    @Transaction
    suspend fun enqueueScrobble(entity: PendingScrobbleEntity): Long =
        findPendingScrobbleId(entity.serverId, entity.songId, entity.playedAtEpochMs)
            ?: insertScrobble(entity)

    @Query(
        """
        SELECT id FROM pending_scrobbles
        WHERE serverId = :serverId AND songId = :songId AND playedAtEpochMs = :playedAtEpochMs
        ORDER BY id ASC
        LIMIT 1
        """,
    )
    suspend fun findPendingScrobbleId(serverId: String, songId: String, playedAtEpochMs: Long): Long?

    @Query(
        """
        SELECT * FROM pending_scrobbles
        WHERE serverId = :serverId
        ORDER BY retryCount ASC, playedAtEpochMs ASC, id ASC
        LIMIT :limit
        """,
    )
    suspend fun getPendingScrobbles(serverId: String, limit: Int): List<PendingScrobbleEntity>

    @Query("DELETE FROM pending_scrobbles WHERE id IN (:ids)")
    suspend fun deleteScrobbles(ids: List<Long>)

    @Query("UPDATE pending_scrobbles SET retryCount = retryCount + 1 WHERE id IN (:ids)")
    suspend fun incrementScrobbleRetry(ids: List<Long>)

    @Query("DELETE FROM pending_scrobbles WHERE serverId = :serverId")
    suspend fun deleteScrobblesByServer(serverId: String)

    @Insert
    suspend fun insertStarMutation(entity: PendingStarMutationEntity): Long

    @Query(
        """
        SELECT * FROM pending_star_mutations
        WHERE serverId = :serverId
        ORDER BY createdAtEpochMs ASC, id ASC
        LIMIT :limit
        """,
    )
    suspend fun getPendingStarMutations(serverId: String, limit: Int): List<PendingStarMutationEntity>

    @Query("DELETE FROM pending_star_mutations WHERE id IN (:ids)")
    suspend fun deleteStarMutations(ids: List<Long>)

    @Query("DELETE FROM pending_star_mutations WHERE serverId = :serverId")
    suspend fun deleteStarMutationsByServer(serverId: String)
}
