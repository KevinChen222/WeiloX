package com.amplayer.navidrome.core.database.entity

import androidx.room.Entity
import androidx.room.Fts4
import androidx.room.FtsOptions
import androidx.room.Index

/**
 * Offline-first SSOT table for Artists, strictly isolated by `(serverId, id)`.
 */
@Entity(
    tableName = "artists",
    primaryKeys = ["serverId", "id"],
    indices = [
        Index(value = ["serverId"]),
        Index(value = ["serverId", "isStarred"]),
        Index(value = ["serverId", "name"]),
    ],
)
data class ArtistEntity(
    val serverId: String,
    val id: String,
    val name: String,
    val sortName: String? = null,
    val albumCount: Int = 0,
    val coverArtId: String? = null,
    val artistImageUrl: String? = null,
    val isStarred: Boolean = false,
    val starredAtEpochMs: Long? = null,
    val roles: List<String> = emptyList(),
    val sourcePayloadJson: String? = null,
)

/**
 * Content-backed FTS4 virtual table kept automatically in sync with [ArtistEntity].
 */
@Fts4(
    contentEntity = ArtistEntity::class,
    tokenizer = FtsOptions.TOKENIZER_UNICODE61,
)
@Entity(tableName = "artists_fts")
data class ArtistFtsEntity(
    val name: String,
    val sortName: String?,
)
