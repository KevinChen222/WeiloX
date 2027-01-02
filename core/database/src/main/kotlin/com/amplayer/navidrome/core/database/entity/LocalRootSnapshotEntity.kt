package com.amplayer.navidrome.core.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index

@Entity(tableName = "local_root_snapshots", primaryKeys = ["serverId", "rootId"])
data class LocalRootSnapshotEntity(
    val serverId: String,
    val rootId: String,
    val uri: String,
    val pendingReconnect: Boolean,
    val lastScannedAtEpochMs: Long?,
    @ColumnInfo(defaultValue = "''")
    val configHash: String = "",
    @ColumnInfo(defaultValue = "''")
    val revisionHash: String = "",
)

// Kept separate from songs/playlists so queue/history writes cannot overwrite scan ownership.
@Entity(
    tableName = "local_root_entries",
    primaryKeys = ["serverId", "rootId", "kind", "scanId"],
    indices = [Index(value = ["serverId", "kind", "itemId"])],
)
data class LocalRootEntryEntity(
    val serverId: String,
    val rootId: String,
    val kind: String,
    val scanId: String,
    val itemId: String,
    val copyright: String? = null,
) {
    companion object {
        const val SONG = "song"
        const val PLAYLIST = "playlist"
    }
}
