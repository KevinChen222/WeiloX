package com.amplayer.navidrome.core.database.recommendations

import com.amplayer.navidrome.core.database.dao.AlbumSignalRow
import com.amplayer.navidrome.core.database.dao.DailyRecommendationEventRow
import com.amplayer.navidrome.core.database.entity.DailyRecommendationListenEventEntity
import com.amplayer.navidrome.core.database.entity.DailyRecommendationSourceEntity
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song

data class RecommendationClaim(
    val serverId: ServerId,
    val folderKey: String,
    val day: Long,
    val token: String,
    val revision: Long,
    val catalogEpoch: Long,
)

data class PublishedDailyItem(
    val songId: String,
    val lane: String = "",
    val reasonCode: String? = null,
)

data class RecommendationListenEvent(
    val eventId: String,
    val songId: String,
    val occurredAtMs: Long,
    val heardMs: Long,
    val earlySkip: Boolean,
    val outcome: String = if (earlySkip) {
        DailyRecommendationListenEventEntity.EARLY_SKIP
    } else {
        DailyRecommendationListenEventEntity.QUALIFIED
    },
)

data class RecommendationInputs(
    val songs: List<Song>,
    val events: List<RecommendationListenEvent>,
    val exposedIds: Set<String>,
    val nextCursor: String? = null,
    val albumSignals: Map<String, AlbumSignalRow> = emptyMap(),
    val starredArtistIds: Set<String> = emptySet(),
    val userPlaylistSongIds: Set<String> = emptySet(),
    val legacyHistoryTimestamps: Map<String, Long> = emptyMap(),
    val signalSongs: List<Song> = emptyList(),
    val accountScopeKey: String? = null,
    val recentExposureDaysAgo: Map<String, Int> = emptyMap(),
    /** Metadata of recently exposed songs, for cross-day artist rotation. */
    val recentExposedSongs: List<Song> = emptyList(),
    /** Catalog share per ranker genre key, for genre specificity weighting. */
    val genreCatalogShare: Map<String, Double> = emptyMap(),
) {
    companion object {
        val EMPTY = RecommendationInputs(emptyList(), emptyList(), emptySet())
    }
}

/** One targeted-recall seed: read [windowStarts].size windows of [windowSize] songs sharing [key]. */
data class TargetedWindowRequest(
    val kind: Kind,
    val key: String,
    val windowStarts: List<Double>,
    val windowSize: Int,
) {
    enum class Kind { ARTIST, GENRE }
}

data class GenreCatalogCounts(
    val totalSongs: Int,
    val songsByGenreName: Map<String, Int>,
)

data class RecommendationSnapshotSignals(
    val samplingCursor: String?,
    val starredArtistIds: List<String>,
    val userPlaylistSongIds: List<String>,
    val listenEvents: List<RecommendationListenEvent>,
    val legacyHistory: Map<String, Long>,
    val recentExposureDaysAgo: Map<String, Int>,
) {
    companion object {
        val EMPTY = RecommendationSnapshotSignals(
            samplingCursor = null,
            starredArtistIds = emptyList(),
            userPlaylistSongIds = emptyList(),
            listenEvents = emptyList(),
            legacyHistory = emptyMap(),
            recentExposureDaysAgo = emptyMap(),
        )
    }
}

typealias DailyRecommendationSnapshot = RecommendationSnapshot

data class RecommendationSnapshot(
    val serverId: ServerId,
    val folderKey: String,
    val day: Long,
    val revision: Long,
    val generatedAtMs: Long,
    val manualOrdinal: Int,
    val provisional: Boolean,
    val songs: List<Song>,
    val coldUpgradeUsed: Boolean = false,
    val repairUsed: Boolean = false,
    val itemCount: Int = songs.size,
    val albums: List<Album> = emptyList(),
    val itemLanes: Map<String, String> = emptyMap(),
    val itemReasonCodes: Map<String, String> = emptyMap(),
    val algorithmVersion: Int = 1,
)

internal fun DailyRecommendationSourceEntity?.isActiveWith(token: String): Boolean =
    this?.state == DailyRecommendationSourceEntity.ACTIVE && lifecycleToken == token

internal fun isValidFolderKey(folderKey: String): Boolean =
    folderKey in setOf("all", "local") || folderKey.startsWith("folder:") && folderKey.removePrefix("folder:").isNotBlank()

internal fun requireValidFolderKey(folderKey: String) {
    require(isValidFolderKey(folderKey)) {
        "folderKey must be all, local, or folder:<opaque-id>"
    }
}

internal fun ServerId.matchesScope(key: String, folderId: String?) = when {
    isLocalFolderId -> key == "local" && folderId == null
    folderId == null -> key == "all"
    else -> key.matchesFolder(folderId)
}

internal fun String.matchesFolder(folderId: String?): Boolean = folderId != null && this == "folder:$folderId"

internal fun String.folderIdOrNull(): String? = removePrefix("folder:").takeIf { startsWith("folder:") && it.isNotBlank() }

internal fun DailyRecommendationEventRow.toModel(): RecommendationListenEvent = RecommendationListenEvent(
    eventId = eventId,
    songId = songId,
    occurredAtMs = occurredAtMs,
    heardMs = heardMs,
    earlySkip = outcome == DailyRecommendationListenEventEntity.EARLY_SKIP,
    outcome = outcome,
)
