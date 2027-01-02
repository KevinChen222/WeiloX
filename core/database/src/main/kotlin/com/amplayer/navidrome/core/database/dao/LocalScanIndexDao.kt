package com.amplayer.navidrome.core.database.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import com.amplayer.navidrome.core.database.entity.LocalScanAudioCacheEntity
import com.amplayer.navidrome.core.database.entity.LocalScanLyricsCacheEntity
import com.amplayer.navidrome.core.database.entity.LocalScanSidecarCacheEntity

@Dao
interface LocalScanIndexDao {

    @Query("SELECT * FROM local_scan_audio_cache WHERE serverId = :serverId AND rootId = :rootId")
    suspend fun getAudioCacheByRoot(serverId: String, rootId: String): List<LocalScanAudioCacheEntity>

    @Upsert
    suspend fun upsertAudioCache(entries: List<LocalScanAudioCacheEntity>)

    @Query(
        """
        DELETE FROM local_scan_audio_cache
        WHERE serverId = :serverId AND rootId = :rootId AND uriString IN (:uriStrings)
        """,
    )
    suspend fun deleteAudioCacheByUris(serverId: String, rootId: String, uriStrings: List<String>)

    @Query("DELETE FROM local_scan_audio_cache WHERE serverId = :serverId AND rootId = :rootId")
    suspend fun deleteAudioCacheByRoot(serverId: String, rootId: String)

    @Query("DELETE FROM local_scan_audio_cache WHERE serverId = :serverId")
    suspend fun deleteAudioCacheByServer(serverId: String)

    @Query("SELECT * FROM local_scan_sidecar_cache WHERE serverId = :serverId AND rootId = :rootId")
    suspend fun getSidecarCacheByRoot(serverId: String, rootId: String): List<LocalScanSidecarCacheEntity>

    @Upsert
    suspend fun upsertSidecarCache(entries: List<LocalScanSidecarCacheEntity>)

    @Query(
        """
        DELETE FROM local_scan_sidecar_cache
        WHERE serverId = :serverId AND rootId = :rootId AND uriString IN (:uriStrings)
        """,
    )
    suspend fun deleteSidecarCacheByUris(serverId: String, rootId: String, uriStrings: List<String>)

    @Query("DELETE FROM local_scan_sidecar_cache WHERE serverId = :serverId AND rootId = :rootId")
    suspend fun deleteSidecarCacheByRoot(serverId: String, rootId: String)

    @Query("DELETE FROM local_scan_sidecar_cache WHERE serverId = :serverId")
    suspend fun deleteSidecarCacheByServer(serverId: String)

    @Query("SELECT * FROM local_scan_lyrics_cache WHERE serverId = :serverId AND rootId = :rootId")
    suspend fun getLyricsCacheByRoot(serverId: String, rootId: String): List<LocalScanLyricsCacheEntity>

    @Upsert
    suspend fun upsertLyricsCache(entries: List<LocalScanLyricsCacheEntity>)

    @Query(
        """
        DELETE FROM local_scan_lyrics_cache
        WHERE serverId = :serverId AND rootId = :rootId AND songId IN (:songIds)
        """,
    )
    suspend fun deleteLyricsCacheBySongIds(serverId: String, rootId: String, songIds: List<String>)

    @Query("DELETE FROM local_scan_lyrics_cache WHERE serverId = :serverId AND rootId = :rootId")
    suspend fun deleteLyricsCacheByRoot(serverId: String, rootId: String)

    @Query("DELETE FROM local_scan_lyrics_cache WHERE serverId = :serverId")
    suspend fun deleteLyricsCacheByServer(serverId: String)

    /**
     * Batch-deletes volatile cached lyrics payloads from `song_lyrics_cache` without ever touching
     * user-owned offsets in `song_lyrics_user_offsets`.
     */
    @Query("DELETE FROM song_lyrics_cache WHERE serverId = :serverId AND songId IN (:songIds)")
    suspend fun deleteCachedLyricsBySongIds(serverId: String, songIds: List<String>)

    @Transaction
    suspend fun deleteAllForRoot(serverId: String, rootId: String) {
        deleteAudioCacheByRoot(serverId, rootId)
        deleteSidecarCacheByRoot(serverId, rootId)
        deleteLyricsCacheByRoot(serverId, rootId)
    }

    @Transaction
    suspend fun deleteAllByServer(serverId: String) {
        deleteAudioCacheByServer(serverId)
        deleteSidecarCacheByServer(serverId)
        deleteLyricsCacheByServer(serverId)
    }
}
