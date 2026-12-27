package com.amplayer.navidrome.core.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import com.amplayer.navidrome.core.database.entity.PendingScrobbleEntity
import com.amplayer.navidrome.core.database.entity.PendingStarMutationEntity

@Dao
interface SyncMutationDao {

    @Insert
    suspend fun insertScrobble(entity: PendingScrobbleEntity): Long

    @Update
    suspend fun updateScrobble(entity: PendingScrobbleEntity)

    @Transaction
    suspend fun enqueueScrobble(entity: PendingScrobbleEntity): Long {
        val key = entity.sessionKey?.takeIf { it.isNotBlank() }
        if (key != null) {
            val existing = findPendingScrobbleBySessionKey(entity.serverId, key)
            if (existing != null) {
                if (!existing.isDraft && entity.isDraft) return existing.id
                if (!existing.isDraft && !entity.isDraft && entity.eventType != "progress") return existing.id
                updateScrobble(
                    entity.copy(
                        id = existing.id,
                        retryCount = existing.retryCount.coerceAtLeast(0),
                    ),
                )
                return existing.id
            }
            return insertScrobble(entity)
        }
        return findPendingScrobbleId(entity.serverId, entity.songId, entity.playedAtEpochMs)
            ?: insertScrobble(entity)
    }

    @Query(
        """
        SELECT * FROM pending_scrobbles
        WHERE serverId = :serverId AND sessionKey = :sessionKey
        ORDER BY id ASC
        LIMIT 1
        """,
    )
    suspend fun findPendingScrobbleBySessionKey(serverId: String, sessionKey: String): PendingScrobbleEntity?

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
        WHERE serverId = :serverId AND retryCount >= 0 AND isDraft = 0
        ORDER BY retryCount ASC, playedAtEpochMs ASC, id ASC
        LIMIT :limit
        """,
    )
    suspend fun getPendingScrobbles(serverId: String, limit: Int): List<PendingScrobbleEntity>

    @Query(
        """
        SELECT COUNT(*) FROM pending_scrobbles
        WHERE serverId = :serverId AND retryCount >= 0 AND isDraft = 0
        """,
    )
    suspend fun countPendingScrobbles(serverId: String): Int

    @Query(
        """
        SELECT COUNT(*) FROM pending_scrobbles
        WHERE serverId = :serverId AND retryCount < 0
        """,
    )
    suspend fun countQuarantinedScrobbles(serverId: String): Int

    @Query("SELECT DISTINCT serverId FROM pending_scrobbles")
    suspend fun listScrobbleServerIds(): List<String>

    @Query(
        """
        DELETE FROM pending_scrobbles
        WHERE serverId = :serverId AND retryCount >= 0
        """,
    )
    suspend fun deletePendingScrobblesByServer(serverId: String): Int

    @Query(
        """
        DELETE FROM pending_scrobbles
        WHERE serverId = :serverId AND retryCount < 0
        """,
    )
    suspend fun deleteQuarantinedScrobblesByServer(serverId: String): Int

    @Query(
        """
        DELETE FROM pending_scrobbles
        WHERE serverId = :serverId AND sessionKey = :sessionKey AND isDraft = 1
        """,
    )
    suspend fun deleteScrobbleDraft(serverId: String, sessionKey: String)

    @Query("UPDATE pending_scrobbles SET isDraft = 0 WHERE isDraft = 1")
    suspend fun promoteAllOrphanScrobbleDrafts(): Int

    @Query(
        """
        UPDATE pending_scrobbles
        SET isDraft = 0
        WHERE isDraft = 1 AND (sessionKey IS NULL OR sessionKey NOT IN (:activeSessionKeys))
        """,
    )
    suspend fun promoteOrphanScrobbleDraftsExcluding(activeSessionKeys: List<String>): Int

    @Query(
        """
        DELETE FROM pending_scrobbles
        WHERE serverId = :serverId AND isDraft = 0 AND playedAtEpochMs < :minTimestampEpochMs
        """,
    )
    suspend fun deleteExpiredScrobbles(serverId: String, minTimestampEpochMs: Long): Int

    @Query(
        """
        DELETE FROM pending_scrobbles
        WHERE serverId = :serverId AND isDraft = 0 AND id NOT IN (
            SELECT id FROM pending_scrobbles
            WHERE serverId = :serverId AND isDraft = 0
            ORDER BY playedAtEpochMs DESC, id DESC
            LIMIT :keepCount
        )
        """,
    )
    suspend fun deleteExcessOldestScrobbles(serverId: String, keepCount: Int): Int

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
