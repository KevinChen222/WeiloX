package com.amplayer.navidrome.core.database

import com.amplayer.navidrome.core.model.LyricsSource
import com.amplayer.navidrome.core.model.ServerId
import kotlinx.coroutines.flow.Flow

/**
 * Persisted local lyrics cache record stored in Room (`song_lyrics_cache`).
 *
 * Holds only normalized serialized payload JSON, source metadata, per-song user offset,
 * format version, and cache timestamp; lyrics parsing belongs exclusively to `:core:lyrics`.
 */
data class CachedLyricsRecord(
    val serverId: ServerId,
    val songId: String,
    val source: LyricsSource,
    val language: String? = null,
    val displayTitle: String? = null,
    val displayArtist: String? = null,
    val offsetMs: Long = 0L,
    val userOffsetMs: Long = 0L,
    val isSynced: Boolean = false,
    val formatVersion: Int = CURRENT_FORMAT_VERSION,
    val payloadJson: String,
    val cachedAtEpochMs: Long,
) {
    init {
        require(songId.isNotBlank()) { "CachedLyricsRecord songId must not be blank" }
    }

    companion object {
        const val CURRENT_FORMAT_VERSION: Int = 2
        const val MIN_USER_OFFSET_MS: Long = -2_000L
        const val MAX_USER_OFFSET_MS: Long = 2_000L

        fun clampUserOffsetMs(offsetMs: Long): Long =
            offsetMs.coerceIn(MIN_USER_OFFSET_MS, MAX_USER_OFFSET_MS)
    }
}

/**
 * Room-backed repository for per-song lyrics cache entries and user timeline offset persistence.
 */
interface LyricsCacheRepository {

    fun observeCachedLyrics(
        serverId: ServerId,
        songId: String,
    ): Flow<CachedLyricsRecord?>

    suspend fun getCachedLyrics(
        serverId: ServerId,
        songId: String,
    ): CachedLyricsRecord?

    suspend fun saveCachedLyrics(record: CachedLyricsRecord)

    suspend fun updateUserOffsetMs(
        serverId: ServerId,
        songId: String,
        userOffsetMs: Long,
    )

    suspend fun adjustUserOffsetMs(
        serverId: ServerId,
        songId: String,
        deltaMs: Long,
    ): Long

    suspend fun deleteCachedLyrics(
        serverId: ServerId,
        songId: String,
    )
}
