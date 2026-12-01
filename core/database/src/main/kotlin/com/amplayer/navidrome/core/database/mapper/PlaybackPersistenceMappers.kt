package com.amplayer.navidrome.core.database.mapper

import com.amplayer.navidrome.core.database.entity.PlaybackQueueItemEntity
import com.amplayer.navidrome.core.database.entity.PlaybackQueueStateEntity
import com.amplayer.navidrome.core.model.PlaybackQueueItem
import com.amplayer.navidrome.core.model.PlaybackQueueSnapshot
import com.amplayer.navidrome.core.model.QueueSection
import com.amplayer.navidrome.core.model.QueueSourceContext
import com.amplayer.navidrome.core.model.QueueSourceType
import com.amplayer.navidrome.core.model.RepeatMode
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import kotlinx.collections.immutable.toImmutableList

fun PlaybackQueueSnapshot.toStateEntity(
    serverId: ServerId,
    updatedAtEpochMs: Long,
): PlaybackQueueStateEntity = PlaybackQueueStateEntity(
    serverId = serverId.value,
    currentIndex = currentIndex,
    positionMs = positionMs,
    repeatMode = repeatMode.name,
    isShuffleEnabled = isShuffleEnabled,
    isAutoplayEnabled = isAutoplayEnabled,
    sourceTitle = sourceContext?.title,
    sourceType = sourceContext?.type?.name,
    sourceId = sourceContext?.sourceId,
    updatedAtEpochMs = updatedAtEpochMs,
)

fun PlaybackQueueSnapshot.toItemEntities(
    serverId: ServerId,
): List<PlaybackQueueItemEntity> = items.mapIndexed { orderIndex, item ->
    PlaybackQueueItemEntity(
        serverId = serverId.value,
        orderIndex = orderIndex,
        queueItemId = item.queueItemId,
        originalIndex = item.originalIndex,
        section = item.section.name,
        songId = item.song.id,
        addedAtEpochMs = item.addedAtEpochMs,
    )
}

fun assemblePlaybackQueueSnapshot(
    state: PlaybackQueueStateEntity,
    itemEntities: List<PlaybackQueueItemEntity>,
    songsById: Map<String, Song>,
): PlaybackQueueSnapshot {
    val restoredItems = itemEntities
        .sortedBy { it.orderIndex }
        .mapNotNull { entity ->
            val song = songsById[entity.songId] ?: return@mapNotNull null
            val section = runCatching { QueueSection.valueOf(entity.section) }
                .getOrDefault(QueueSection.CONTINUATION)
            PlaybackQueueItem(
                queueItemId = entity.queueItemId,
                song = song,
                section = section,
                originalIndex = entity.originalIndex.coerceAtLeast(0),
                addedAtEpochMs = entity.addedAtEpochMs,
            )
        }
        .toImmutableList()

    val safeCurrentIndex = if (restoredItems.isEmpty()) {
        -1
    } else {
        state.currentIndex.coerceIn(-1, restoredItems.lastIndex)
    }

    val repeatMode = runCatching { RepeatMode.valueOf(state.repeatMode) }
        .getOrDefault(RepeatMode.OFF)

    val sourceContext = if (!state.sourceTitle.isNullOrBlank() && state.sourceType != null) {
        runCatching { QueueSourceType.valueOf(state.sourceType) }
            .getOrNull()
            ?.let { type ->
                QueueSourceContext(
                    title = state.sourceTitle,
                    type = type,
                    sourceId = state.sourceId,
                )
            }
    } else {
        null
    }

    return PlaybackQueueSnapshot(
        items = restoredItems,
        currentIndex = safeCurrentIndex,
        positionMs = state.positionMs.coerceAtLeast(0L),
        repeatMode = repeatMode,
        isShuffleEnabled = state.isShuffleEnabled,
        isAutoplayEnabled = state.isAutoplayEnabled,
        sourceContext = sourceContext,
    )
}
