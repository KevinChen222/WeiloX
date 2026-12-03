package com.amplayer.navidrome.core.database.entity

import androidx.room.Entity
import androidx.room.Index

/**
 * Precomputed directory hierarchy node for zero-SAF Room local folder browsing.
 */
@Entity(
    tableName = "local_folder_nodes",
    primaryKeys = ["serverId", "rootId", "relativePath"],
    indices = [
        Index(value = ["serverId", "rootId", "parentPath"]),
        Index(value = ["serverId", "parentPath"]),
    ],
)
data class LocalFolderNodeEntity(
    val serverId: String,
    val rootId: String,
    val relativePath: String,
    val parentPath: String,
    val name: String,
    val songCount: Int,
    val subfolderCount: Int,
    val coverSongId: String? = null,
    val updatedAtEpochMs: Long,
) {
    companion object {
        const val ROOT_PARENT_PATH: String = "__ROOT__"
    }
}
