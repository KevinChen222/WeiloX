package com.amplayer.navidrome.core.database.entity

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import com.amplayer.navidrome.core.database.entity.SongEntity

@Entity(tableName = "daily_reco_sources")
data class DailyRecommendationSourceEntity(
    @PrimaryKey
    val serverId: String,
    val kind: String,
    val lifecycleToken: String,
    val state: String,
    val remoteNotBeforeMs: Long? = null,
) {
    companion object {
        const val ACTIVE = "ACTIVE"
        const val REVOKED = "REVOKED"
        const val REMOTE = "REMOTE"
        const val LOCAL = "LOCAL"
    }
}

@Entity(
    tableName = "daily_reco_scope_state",
    primaryKeys = ["serverId", "folderKey"],
    foreignKeys = [
        ForeignKey(
            entity = DailyRecommendationSourceEntity::class,
            parentColumns = ["serverId"],
            childColumns = ["serverId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class DailyRecommendationScopeStateEntity(
    val serverId: String,
    val folderKey: String,
    val samplingCursor: String? = null,
    val lastManualAtMs: Long? = null,
    val lastAccessAtMs: Long,
    val algorithmVersion: Int,
    val requestSeq: Long,
    val catalogEpoch: Long,
)

@Entity(
    tableName = "daily_reco_snapshots",
    primaryKeys = ["serverId", "folderKey", "day"],
    foreignKeys = [
        ForeignKey(
            entity = DailyRecommendationScopeStateEntity::class,
            parentColumns = ["serverId", "folderKey"],
            childColumns = ["serverId", "folderKey"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class DailyRecommendationSnapshotEntity(
    val serverId: String,
    val folderKey: String,
    val day: Long,
    val revision: Long,
    val state: String,
    val algorithmVersion: Int,
    val generatedAtMs: Long,
    val zoneId: String,
    val manualOrdinal: Int,
    val itemCount: Int,
    val coldUpgradeUsed: Boolean,
    val repairUsed: Boolean,
    val catalogEpoch: Long,
) {
    companion object {
        const val READY = "READY"
        const val PROVISIONAL = "PROVISIONAL"
    }
}

@Entity(
    tableName = "daily_reco_folder_membership",
    primaryKeys = ["serverId", "songId"],
    foreignKeys = [
        ForeignKey(
            entity = SongEntity::class,
            parentColumns = ["serverId", "id"],
            childColumns = ["serverId", "songId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["serverId", "folderId", "songId"])],
)
data class DailyRecommendationFolderMembershipEntity(
    val serverId: String,
    val songId: String,
    val folderId: String,
)

@Entity(
    tableName = "daily_reco_items",
    primaryKeys = ["serverId", "folderKey", "day", "position"],
    foreignKeys = [
        ForeignKey(
            entity = DailyRecommendationSnapshotEntity::class,
            parentColumns = ["serverId", "folderKey", "day"],
            childColumns = ["serverId", "folderKey", "day"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["serverId", "folderKey", "day", "songId"], unique = true)],
)
data class DailyRecommendationItemEntity(
    val serverId: String,
    val folderKey: String,
    val day: Long,
    val position: Int,
    val songId: String,
    val lane: String,
    val reasonCode: String? = null,
)

@Entity(
    tableName = "daily_reco_listen_events",
    primaryKeys = ["serverId", "eventId"],
    foreignKeys = [
        ForeignKey(
            entity = DailyRecommendationSourceEntity::class,
            parentColumns = ["serverId"],
            childColumns = ["serverId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["serverId", "occurredAtMs", "eventId"]),
        Index(value = ["serverId", "songId", "occurredAtMs"]),
    ],
)
data class DailyRecommendationListenEventEntity(
    val serverId: String,
    val eventId: String,
    val songId: String,
    val occurredAtMs: Long,
    val outcome: String,
    val heardMs: Long,
) {
    companion object {
        const val QUALIFIED = "QUALIFIED"
        const val COMPLETED = "COMPLETED"
        const val REPLAY = "REPLAY"
        const val PLAY_NEXT = "PLAY_NEXT"
        const val ADD_TO_PLAYLIST = "ADD_TO_PLAYLIST"
        const val MID_ABANDON = "MID_ABANDON"
        const val EARLY_SKIP = "EARLY_SKIP"
        const val DISLIKE = "DISLIKE"
    }
}

@Entity(
    tableName = "daily_reco_affinity",
    primaryKeys = ["serverId", "folderKey", "dimension", "affinityKey"],
    foreignKeys = [
        ForeignKey(
            entity = DailyRecommendationScopeStateEntity::class,
            parentColumns = ["serverId", "folderKey"],
            childColumns = ["serverId", "folderKey"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class DailyRecommendationAffinityEntity(
    val serverId: String,
    val folderKey: String,
    val dimension: String,
    val affinityKey: String,
    val weight: Double,
    val computedAtMs: Long,
    val algorithmVersion: Int,
)
