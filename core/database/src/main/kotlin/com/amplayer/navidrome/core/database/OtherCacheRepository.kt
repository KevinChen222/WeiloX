package com.amplayer.navidrome.core.database

import com.amplayer.navidrome.core.model.CacheCompleteness
import com.amplayer.navidrome.core.model.CacheResourceKind
import com.amplayer.navidrome.core.model.OtherCacheQuotaAllocation
import com.amplayer.navidrome.core.model.ServerId
import kotlinx.coroutines.flow.StateFlow

/**
 * Storage accounting for clearable remote Room-backed "Other Cache" buckets.
 * Excludes local libraries (`local:%`), offline downloads, device playlists, queues, history,
 * pending sync mutations, and user lyrics offsets.
 */
data class DatabaseOtherCacheBytes(
    val metadataBytes: Long = 0L,
    val lyricsBytes: Long = 0L,
    val probeBytes: Long = 0L,
) {
    val totalBytes: Long
        get() = metadataBytes + lyricsBytes + probeBytes
}

/**
 * Persistent freshness ledger, clear-generation guard, size accounting, protected clearing,
 * and LRU quota eviction for Room-backed remote server caches.
 */
interface OtherCacheRepository {

    val clearGeneration: StateFlow<Long>

    fun currentGeneration(): Long

    suspend fun isFresh(
        serverId: ServerId,
        kind: CacheResourceKind,
        resourceId: String = "",
        folderScope: String = "",
        variant: String = "",
    ): Boolean

    suspend fun markValidated(
        serverId: ServerId,
        kind: CacheResourceKind,
        resourceId: String = "",
        folderScope: String = "",
        variant: String = "",
        completeness: CacheCompleteness = CacheCompleteness.FULL,
        etag: String? = null,
        approxBytes: Long = 0L,
        expectedGeneration: Long? = null,
    )

    suspend fun markAttemptFailed(
        serverId: ServerId,
        kind: CacheResourceKind,
        resourceId: String = "",
        folderScope: String = "",
        variant: String = "",
        retryAfterMs: Long = 0L,
    )

    suspend fun touchAccessed(
        serverId: ServerId,
        kind: CacheResourceKind,
        resourceId: String = "",
        folderScope: String = "",
        variant: String = "",
    )

    suspend fun invalidate(
        serverId: ServerId,
        kind: CacheResourceKind? = null,
        resourceId: String? = null,
    )

    suspend fun estimateDatabaseOtherCacheBytes(
        serverId: ServerId? = null,
    ): DatabaseOtherCacheBytes

    /**
     * Estimates clearable remote Room-backed "Other Cache" bytes (metadata freshness ledger +
     * remote lyrics cache + track probe cache) grouped by `serverId`. Local libraries (`local:*`)
     * and sources with zero cached bytes are omitted.
     */
    suspend fun estimateDatabaseOtherCacheBytesByServer(): Map<String, Long> = emptyMap()

    /**
     * Fast `COUNT(*)`-based estimate of persistent synced remote catalog index bytes
     * (`songs`, `albums`, `artists`, `genres`, `remote_keys`). Excluded from "Other Cache"
     * quota eviction and routine clearing.
     */
    suspend fun estimateLibraryIndexBytes(
        serverId: ServerId? = null,
    ): Long = 0L

    suspend fun clearRemoteOtherCache(
        serverId: ServerId? = null,
    ): Long

    suspend fun evictToQuota(
        allocation: OtherCacheQuotaAllocation,
    ): Long
}
