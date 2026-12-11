package com.amplayer.navidrome.core.database.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import com.amplayer.navidrome.core.database.entity.RemoteTrackProbeEntity
import com.amplayer.navidrome.core.model.LOCAL_SERVER_ID_PREFIX

@Dao
interface RemoteTrackProbeDao {

    @Upsert
    suspend fun upsert(entry: RemoteTrackProbeEntity)

    @Query(
        """
        SELECT * FROM remote_track_probe_cache
        WHERE serverId = :serverId AND songId = :songId
        LIMIT 1
        """,
    )
    suspend fun getBySongId(serverId: String, songId: String): RemoteTrackProbeEntity?

    @Query(
        """
        UPDATE remote_track_probe_cache
        SET lastAccessedAtEpochMs = :accessedAtEpochMs
        WHERE serverId = :serverId AND songId = :songId
        """,
    )
    suspend fun touchAccessed(serverId: String, songId: String, accessedAtEpochMs: Long)

    @Query(
        """
        DELETE FROM remote_track_probe_cache
        WHERE serverId = :serverId AND songId = :songId
        """,
    )
    suspend fun deleteBySongId(serverId: String, songId: String)

    @Query("DELETE FROM remote_track_probe_cache WHERE serverId = :serverId")
    suspend fun deleteByServer(serverId: String)

    @Query(
        """
        DELETE FROM remote_track_probe_cache
        WHERE serverId NOT GLOB '$LOCAL_SERVER_ID_PREFIX*'
          AND (:serverId IS NULL OR serverId = :serverId)
        """,
    )
    suspend fun deleteRemote(serverId: String? = null)

    @Query(
        """
        SELECT * FROM remote_track_probe_cache
        WHERE serverId NOT GLOB '$LOCAL_SERVER_ID_PREFIX*'
        ORDER BY lastAccessedAtEpochMs ASC, validatedAtEpochMs ASC
        LIMIT :limit
        """,
    )
    suspend fun getOldestRemoteProbes(limit: Int): List<RemoteTrackProbeEntity>

    @Query(
        """
        SELECT COALESCE(
            SUM(
                CASE WHEN approxBytes > 0 THEN approxBytes
                ELSE LENGTH(CAST(payloadJson AS BLOB)) + LENGTH(CAST(sourceFingerprint AS BLOB)) + 128
                END
            ),
            0
        )
        FROM remote_track_probe_cache
        WHERE serverId NOT GLOB '$LOCAL_SERVER_ID_PREFIX*'
          AND (:serverId IS NULL OR serverId = :serverId)
        """,
    )
    suspend fun estimateRemoteBytes(serverId: String? = null): Long

    @Query(
        """
        SELECT
            serverId,
            COALESCE(
                SUM(
                    CASE WHEN approxBytes > 0 THEN approxBytes
                    ELSE LENGTH(CAST(payloadJson AS BLOB)) + LENGTH(CAST(sourceFingerprint AS BLOB)) + 128
                    END
                ),
                0
            ) AS totalBytes
        FROM remote_track_probe_cache
        WHERE serverId NOT GLOB '$LOCAL_SERVER_ID_PREFIX*'
        GROUP BY serverId
        """,
    )
    suspend fun estimateRemoteBytesByServer(): List<ServerCacheBytesRow>
}
