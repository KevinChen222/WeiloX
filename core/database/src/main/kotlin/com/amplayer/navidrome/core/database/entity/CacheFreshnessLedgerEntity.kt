package com.amplayer.navidrome.core.database.entity

import androidx.room.Entity
import androidx.room.Index
import com.amplayer.navidrome.core.model.CacheCompleteness

/**
 * Persistent freshness & LRU accounting ledger for remote server caches, keyed by
 * `(serverId, folderScope, resourceKind, resourceId, variant)`.
 *
 * Validation time (`lastValidatedAtEpochMs`) is tracked independently from LRU access time
 * (`lastAccessedAtEpochMs`) so frequent reads never indefinitely postpone TTL revalidation.
 */
@Entity(
    tableName = "cache_freshness_ledger",
    primaryKeys = ["serverId", "folderScope", "resourceKind", "resourceId", "variant"],
    indices = [
        Index(value = ["serverId", "resourceKind"]),
        Index(value = ["serverId", "lastAccessedAtEpochMs"]),
    ],
)
data class CacheFreshnessLedgerEntity(
    val serverId: String,
    val folderScope: String = "",
    val resourceKind: String,
    val resourceId: String = "",
    val variant: String = "",
    val lastValidatedAtEpochMs: Long = 0L,
    val lastAccessedAtEpochMs: Long = 0L,
    val lastAttemptAtEpochMs: Long = 0L,
    val retryNotBeforeEpochMs: Long = 0L,
    val completeness: String = CacheCompleteness.UNKNOWN.name,
    val etag: String? = null,
    val approxBytes: Long = 0L,
    val generation: Long = 0L,
)
