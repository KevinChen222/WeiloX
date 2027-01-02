package com.amplayer.navidrome.core.database

import com.amplayer.navidrome.core.model.ServerId

/**
 * Cached audio file metadata stamp and serialized payload for incremental local scanning.
 */
data class LocalScanAudioCacheRecord(
    val uriString: String,
    val sizeBytes: Long,
    val lastModifiedMs: Long,
    val encodingMarker: String,
    val parserVersion: Int,
    val metadataJson: String,
    val updatedAtMs: Long,
)

/**
 * Cached sidecar parse result (`.cue`, `.m3u`, `.m3u8`, `.iso`, including negative non-SACD
 * ISO markers) for incremental local scanning.
 */
data class LocalScanSidecarCacheRecord(
    val uriString: String,
    val sizeBytes: Long,
    val lastModifiedMs: Long,
    val kind: String,
    val parserVersion: Int,
    val payloadJson: String,
    val updatedAtMs: Long,
) {
    companion object {
        const val KIND_CUE: String = "cue"
        const val KIND_M3U: String = "m3u"
        const val KIND_M3U8: String = "m3u8"
        const val KIND_ISO: String = "iso"
    }
}

/**
 * Cached local lyrics source stamp for incremental `.lrc` / embedded lyrics ingestion.
 */
data class LocalScanLyricsCacheRecord(
    val songId: String,
    val sourceKind: String,
    val stampKey: String,
    val sidecarUri: String? = null,
    val updatedAtMs: Long,
) {
    companion object {
        const val SOURCE_SIDECAR: String = "SIDECAR"
        const val SOURCE_EMBEDDED: String = "EMBEDDED"
        const val SOURCE_NONE: String = "NONE"
    }
}

/**
 * Persisted root snapshot state including scan config/revision fingerprints.
 */
data class LocalScanRootSnapshotState(
    val rootId: String,
    val uri: String,
    val pendingReconnect: Boolean,
    val lastScannedAtEpochMs: Long?,
    val configHash: String = "",
    val revisionHash: String = "",
)

/**
 * Complete persisted incremental scan index snapshot for a single `(serverId, rootId)`.
 */
data class LocalRootScanIndexSnapshot(
    val rootSnapshot: LocalScanRootSnapshotState?,
    val audioEntries: Map<String, LocalScanAudioCacheRecord> = emptyMap(),
    val sidecarEntries: Map<String, LocalScanSidecarCacheRecord> = emptyMap(),
    val lyricsEntries: Map<String, LocalScanLyricsCacheRecord> = emptyMap(),
)

/**
 * Incremental batch mutation to apply atomically to a root's persistent scan index.
 */
data class LocalScanIndexDelta(
    val upsertAudio: List<LocalScanAudioCacheRecord> = emptyList(),
    val deleteAudioUris: List<String> = emptyList(),
    val upsertSidecars: List<LocalScanSidecarCacheRecord> = emptyList(),
    val deleteSidecarUris: List<String> = emptyList(),
    val upsertLyrics: List<LocalScanLyricsCacheRecord> = emptyList(),
    val deleteLyricsSongIds: List<String> = emptyList(),
    val pruneCachedLyricsSongIds: List<String> = emptyList(),
) {
    val isEmpty: Boolean
        get() = upsertAudio.isEmpty() &&
            deleteAudioUris.isEmpty() &&
            upsertSidecars.isEmpty() &&
            deleteSidecarUris.isEmpty() &&
            upsertLyrics.isEmpty() &&
            deleteLyricsSongIds.isEmpty() &&
            pruneCachedLyricsSongIds.isEmpty()
}

/**
 * Persistent Room-backed index store for `:core:local-scanner` incremental scans, strictly
 * isolated by `(serverId, rootId)`.
 */
interface LocalScanIndexStore {

    /**
     * Loads the persisted root snapshot metadata (`configHash`, `revisionHash`, reconnect status)
     * together with all cached audio, sidecar, and lyrics index records for `(serverId, rootId)`.
     */
    suspend fun loadRootIndex(
        serverId: ServerId,
        rootId: String,
    ): LocalRootScanIndexSnapshot

    /**
     * Atomically applies incremental audio/sidecar/lyrics index upserts and removals for
     * `(serverId, rootId)`. Any song IDs listed in [LocalScanIndexDelta.pruneCachedLyricsSongIds]
     * are also pruned from `song_lyrics_cache` without touching `song_lyrics_user_offsets`.
     */
    suspend fun applyRootIndexDelta(
        serverId: ServerId,
        rootId: String,
        delta: LocalScanIndexDelta,
    )

    /**
     * Updates the persisted `(configHash, revisionHash)` and reconnect/timestamp metadata on
     * `local_root_snapshots` for `(serverId, rootId)`.
     */
    suspend fun updateRootSnapshotHashes(
        serverId: ServerId,
        rootId: String,
        uri: String,
        configHash: String,
        revisionHash: String,
        pendingReconnect: Boolean = false,
        lastScannedAtEpochMs: Long? = null,
    )

    /**
     * Batch-prunes volatile cached lyrics payloads from `song_lyrics_cache` for deleted/removed
     * `.lrc` or embedded local lyrics while strictly preserving `song_lyrics_user_offsets`.
     */
    suspend fun pruneCachedLyrics(
        serverId: ServerId,
        songIds: List<String>,
    )

    /**
     * Clears all persisted scan index entries (`audio`, `sidecar`, `lyrics`) for `(serverId, rootId)`.
     */
    suspend fun clearRootIndex(
        serverId: ServerId,
        rootId: String,
    )

    /**
     * Clears all persisted scan index entries across every root of [serverId].
     */
    suspend fun clearServerIndex(serverId: ServerId)
}
