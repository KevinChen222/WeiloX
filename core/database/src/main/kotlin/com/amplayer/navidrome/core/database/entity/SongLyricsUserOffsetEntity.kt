package com.amplayer.navidrome.core.database.entity

import androidx.room.Entity

/**
 * Dedicated user-owned lyrics timeline offset table isolated from volatile `song_lyrics_cache`
 * so clearing remote caches never destroys manual per-song timing adjustments.
 */
@Entity(
    tableName = "song_lyrics_user_offsets",
    primaryKeys = ["serverId", "songId"],
)
data class SongLyricsUserOffsetEntity(
    val serverId: String,
    val songId: String,
    val userOffsetMs: Long,
    val updatedAtEpochMs: Long,
)
