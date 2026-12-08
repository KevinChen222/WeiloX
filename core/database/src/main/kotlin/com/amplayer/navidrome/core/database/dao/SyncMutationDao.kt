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
        WHERE serverId = :serverId AND retryCount >= 0
        ORDER BY retryCount ASC, playedAtEpochMs ASC, id ASC
        LIMIT :limit
        """,
    )
    suspend fun getPendingScrobbles(serverId: String, limit: Int): List<PendingScrobbleEntity>

    @Query(
        """
        SELECT COUNT(*) FROM pending_scrobbles
        WHERE serverId = :serverId AND retryCount >= 0
        """,
    )
    suspend fun countPendingScrobbles(serverId: String): Int

    @Query("DELETE FROM pending_scrobbles WHERE id IN (:ids)")
    suspend fun deleteScrobbles(ids: List<Long>)

    @Query("UPDATE pending_scrobbles SET retryCount = retryCount + 1 WHERE id IN (:ids)")
    suspend fun incrementScrobbleRetry(ids: List<Long>)

    @Query("UPDATE pending_scrobbles SET retryCount = -1 WHERE id = :id")
    suspend fun quarantineScrobble(id: Long)

    @Query("DELETE FROM pending_scrobbles WHERE serverId = :serverId")
    suspend fun deleteScrobblesByServer(serverId: String)

    @Insert
    suspend fun insertStarMutation(entity: PendingStarMutationEntity): Long

    @Transaction
    suspend fun enqueueStarMutation(entity: PendingStarMutationEntity, inFlightId: Long?): Long {
        deleteSupersededStarTarget(entity.serverId, entity.targetType, entity.targetId, inFlightId)
        return insertStarMutation(entity)
    }

    @Query(
        """
        DELETE FROM pending_star_mutations
        WHERE serverId = :serverId AND targetType = :targetType AND targetId = :targetId
            AND (:inFlightId IS NULL OR id != :inFlightId)
        """,
    )
    suspend fun deleteSupersededStarTarget(serverId: String, targetType: String, targetId: String, inFlightId: Long?)

    @Query(
        """
        DELETE FROM pending_star_mutations
        WHERE serverId = :serverId AND targetType IN ('SONG', 'ALBUM', 'ARTIST') AND EXISTS (
            SELECT 1 FROM pending_star_mutations AS newer
            WHERE newer.serverId = pending_star_mutations.serverId
                AND newer.targetType = pending_star_mutations.targetType
                AND newer.targetId = pending_star_mutations.targetId AND newer.id > pending_star_mutations.id
        )
        """,
    )
    suspend fun compactStarMutations(serverId: String)

    @Query(
        """
        SELECT * FROM pending_star_mutations
        WHERE serverId = :serverId AND targetType IN ('SONG', 'ALBUM', 'ARTIST')
        ORDER BY createdAtEpochMs ASC, id ASC
        LIMIT :limit
        """,
    )
    suspend fun getPendingStarMutations(serverId: String, limit: Int): List<PendingStarMutationEntity>

    @Query(
        """
        SELECT COUNT(*) FROM pending_star_mutations
        WHERE serverId = :serverId AND targetType IN ('SONG', 'ALBUM', 'ARTIST')
        """,
    )
    suspend fun countPendingStarMutations(serverId: String): Int

    @Query("DELETE FROM pending_star_mutations WHERE id IN (:ids)")
    suspend fun deleteStarMutations(ids: List<Long>)

    // A prefixed target type keeps the original record for diagnostics without a schema change.
    @Query("UPDATE pending_star_mutations SET targetType = 'REJECTED:' || targetType WHERE id = :id AND targetType IN ('SONG', 'ALBUM', 'ARTIST')")
    suspend fun quarantineStarMutation(id: Long)

    @Query("DELETE FROM pending_star_mutations WHERE serverId = :serverId")
    suspend fun deleteStarMutationsByServer(serverId: String)
}
