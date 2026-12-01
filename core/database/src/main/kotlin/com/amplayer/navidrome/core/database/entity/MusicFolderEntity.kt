package com.amplayer.navidrome.core.database.entity

import androidx.room.Entity
import androidx.room.Index

/**
 * Offline-first SSOT table for top-level Music Folders returned by `getMusicFolders`,
 * isolated by `(serverId, id)`.
 */
@Entity(
    tableName = "music_folders",
    primaryKeys = ["serverId", "id"],
    indices = [
        Index(value = ["serverId"]),
    ],
)
data class MusicFolderEntity(
    val serverId: String,
    val id: String,
    val name: String,
)
