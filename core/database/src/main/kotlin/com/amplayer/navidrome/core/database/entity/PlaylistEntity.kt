package com.amplayer.navidrome.core.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index

/**
 * Offline-first SSOT table for Playlists, strictly isolated by `(serverId, id)`.
 */
@Entity(
    tableName = "playlists",
    primaryKeys = ["serverId", "id"],
    indices = [
        Index(value = ["serverId"]),
        Index(value = ["serverId", "changedAtEpochMs"]),
    ],
)
data class PlaylistEntity(
    val serverId: String,
    val id: String,
    val name: String,
    val comment: String? = null,
    val owner: String? = null,
    val isPublic: Boolean = false,
    val songCount: Int = 0,
    val durationSec: Int = 0,
    val coverArtId: String? = null,
    val createdAtEpochMs: Long? = null,
    val changedAtEpochMs: Long? = null,
    @ColumnInfo(defaultValue = "0") val isSmart: Boolean = false,
    @ColumnInfo(defaultValue = "1") val isReadOnly: Boolean = false,
    val sourcePayloadJson: String? = null,
)

/**
 * Ordered playlist track entries. Uses `(serverId, playlistId, position)` as the primary key
 * so the same song can legally appear multiple times at different positions within one playlist.
 */
@Entity(
    tableName = "playlist_song_cross_ref",
    primaryKeys = ["serverId", "playlistId", "position"],
    foreignKeys = [
        ForeignKey(
            entity = PlaylistEntity::class,
            parentColumns = ["serverId", "id"],
            childColumns = ["serverId", "playlistId"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = SongEntity::class,
            parentColumns = ["serverId", "id"],
            childColumns = ["serverId", "songId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["serverId", "playlistId", "position"]),
        Index(value = ["serverId", "songId"]),
    ],
)
data class PlaylistSongCrossRef(
    val serverId: String,
    val playlistId: String,
    val songId: String,
    val position: Int,
)
