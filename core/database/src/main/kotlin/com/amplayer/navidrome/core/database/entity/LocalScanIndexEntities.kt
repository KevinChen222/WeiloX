package com.amplayer.navidrome.core.database.entity

import androidx.room.Entity

/**
 * Persistent audio-file metadata cache for incremental local scanning, strictly isolated by
 * `(serverId, rootId, uriString)`.
 */
@Entity(
    tableName = "local_scan_audio_cache",
    primaryKeys = ["serverId", "rootId", "uriString"],
)
data class LocalScanAudioCacheEntity(
    val serverId: String,
    val rootId: String,
    val uriString: String,
    val sizeBytes: Long,
    val lastModifiedMs: Long,
    val encodingMarker: String,
    val parserVersion: Int,
    val metadataJson: String,
    val updatedAtMs: Long,
)

/**
 * Persistent sidecar cache (`.cue`, `.m3u`, `.m3u8`, `.iso` including negative non-SACD results)
 * for incremental local scanning, strictly isolated by `(serverId, rootId, uriString)`.
 */
@Entity(
    tableName = "local_scan_sidecar_cache",
    primaryKeys = ["serverId", "rootId", "uriString"],
)
data class LocalScanSidecarCacheEntity(
    val serverId: String,
    val rootId: String,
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
 * Persistent local lyrics source fingerprint cache for incremental `.lrc` / embedded lyrics
 * ingestion, strictly isolated by `(serverId, rootId, songId)`.
 */
@Entity(
    tableName = "local_scan_lyrics_cache",
    primaryKeys = ["serverId", "rootId", "songId"],
)
data class LocalScanLyricsCacheEntity(
    val serverId: String,
    val rootId: String,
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
