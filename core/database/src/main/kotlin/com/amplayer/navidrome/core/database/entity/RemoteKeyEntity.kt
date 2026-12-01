package com.amplayer.navidrome.core.database.entity

import androidx.room.Entity
import androidx.room.Index

/**
 * Pagination cursor state for Paging 3 `RemoteMediator`, scoped by
 * `(serverId, listType, filterKey)`.
 */
@Entity(
    tableName = "remote_keys",
    primaryKeys = ["serverId", "listType", "filterKey"],
    indices = [
        Index(value = ["serverId"]),
    ],
)
data class RemoteKeyEntity(
    val serverId: String,
    val listType: String,
    val filterKey: String,
    val nextOffset: Int?,
    val lastUpdatedEpochMs: Long,
    val endOfPaginationReached: Boolean = false,
)
