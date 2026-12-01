package com.amplayer.navidrome.core.database.entity

import androidx.room.Entity
import androidx.room.Index

/**
 * Offline-first SSOT table for Genres returned by `getGenres`, isolated by `(serverId, name)`.
 */
@Entity(
    tableName = "genres",
    primaryKeys = ["serverId", "name"],
    indices = [
        Index(value = ["serverId"]),
    ],
)
data class GenreEntity(
    val serverId: String,
    val name: String,
    val songCount: Int = 0,
    val albumCount: Int = 0,
)
