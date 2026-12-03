package com.amplayer.navidrome.core.database.entity

import androidx.room.Entity
import androidx.room.Index

/**
 * Persistent remote ISO BMFF / audio track probe cache keyed by `(serverId, songId)` with a
 * source fingerprint to automatically invalidate when server file metadata changes.
 */
@Entity(
    tableName = "remote_track_probe_cache",
    primaryKeys = ["serverId", "songId"],
    indices = [
        Index(value = ["serverId", "lastAccessedAtEpochMs"]),
    ],
)
data class RemoteTrackProbeEntity(
    val serverId: String,
    val songId: String,
    val sourceFingerprint: String,
    val payloadJson: String,
    val isSupported: Boolean,
    val validatedAtEpochMs: Long,
    val lastAccessedAtEpochMs: Long,
    val approxBytes: Long,
)
