package com.amplayer.navidrome.core.model

import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList

/**
 * Loop mode for the playback queue.
 */
enum class RepeatMode {
    OFF,
    ALL,
    ONE;

    fun next(): RepeatMode = when (this) {
        OFF -> ALL
        ALL -> ONE
        ONE -> OFF
    }
}

/**
 * 3-state track transition mode persisted in playback settings and Backup v5.
 *
 * - [OFF]: Native gapless playback (0s overlap).
 * - [FIXED]: Fixed-seconds logarithmic overlap (`1s–12s`).
 * - [AUTOMIX]: Content-aware seamless transition (silence trim, adaptive overlap & gain curve,
 *   optional beat-phase alignment at original speed, and transient low-end bass swap).
 */
enum class CrossfadeMode(val wireKey: String) {
    OFF("off"),
    FIXED("fixed"),
    AUTOMIX("automix");

    companion object {
        fun fromWireKey(raw: String?): CrossfadeMode? {
            val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            return entries.firstOrNull {
                it.wireKey.equals(trimmed, ignoreCase = true) ||
                    it.name.equals(trimmed, ignoreCase = true)
            }
        }

        fun fromLegacyDurationSec(crossfadeDurationSec: Int): CrossfadeMode =
            if (crossfadeDurationSec > 0) FIXED else OFF
    }
}

/**
 * Logical partition of an item inside the Apple Music dual-tier playback queue.
 */
enum class QueueSection {
    /** Items already played in the current session. */
    HISTORY,

    /** The actively loaded / playing queue entry. */
    CURRENT,

    /** User-inserted "Play Next" / "Play Later" priority queue (preserved across shuffle toggles). */
    UP_NEXT_PRIORITY,

    /** Remaining items from the originating album, playlist, or library context. */
    CONTINUATION,

    /** Infinite radio (`∞`) tracks automatically appended via `getSimilarSongs2`. */
    AUTOPLAY,
}

/**
 * Originating container type for the current playback queue.
 */
enum class QueueSourceType {
    ALBUM,
    PLAYLIST,
    ARTIST,
    GENRE,
    LIKED_SONGS,
    LIBRARY_SONGS,
    SEARCH,
    RADIO,
    OFFLINE_DOWNLOADS,
    DAILY_RECOMMENDATIONS,
    PODCAST,
}

/**
 * Describes where the current continuation queue originated (displayed as "Playing From ...").
 */
data class QueueSourceContext(
    val title: String,
    val type: QueueSourceType,
    val sourceId: String? = null,
) {
    init {
        require(title.isNotBlank()) { "QueueSourceContext title must not be blank" }
    }
}

/**
 * Single queue entry wrapping a [Song] with a unique [queueItemId] so duplicate songs in
 * the same queue keep stable LazyColumn keys and reorder handles.
 */
data class PlaybackQueueItem(
    val queueItemId: String,
    val song: Song,
    val section: QueueSection,
    val originalIndex: Int,
    val addedAtEpochMs: Long = 0L,
    val originSection: QueueSection = section,
) {
    init {
        require(queueItemId.isNotBlank()) { "PlaybackQueueItem queueItemId must not be blank" }
        require(originalIndex >= 0) { "PlaybackQueueItem originalIndex must be >= 0" }
    }
}

/**
 * Immutable snapshot of the complete playback queue state persisted across process restarts.
 */
data class PlaybackQueueSnapshot(
    val items: ImmutableList<PlaybackQueueItem> = persistentListOf(),
    val currentIndex: Int = -1,
    val positionMs: Long = 0L,
    val repeatMode: RepeatMode = RepeatMode.OFF,
    val isShuffleEnabled: Boolean = false,
    val isAutoplayEnabled: Boolean = false,
    val sourceContext: QueueSourceContext? = null,
) {
    init {
        require(currentIndex >= -1) { "currentIndex must be >= -1" }
        require(currentIndex < items.size) {
            "currentIndex ($currentIndex) must be < items.size (${items.size})"
        }
        require(positionMs >= 0L) { "positionMs must be >= 0" }
    }

    val currentItem: PlaybackQueueItem?
        get() = items.getOrNull(currentIndex)

    val historyItems: ImmutableList<PlaybackQueueItem>
        get() = items.filter { it.section == QueueSection.HISTORY }.toImmutableList()

    val priorityUpNextItems: ImmutableList<PlaybackQueueItem>
        get() = items.filter { it.section == QueueSection.UP_NEXT_PRIORITY }.toImmutableList()

    val continuationItems: ImmutableList<PlaybackQueueItem>
        get() = items.filter { it.section == QueueSection.CONTINUATION }.toImmutableList()

    val autoplayItems: ImmutableList<PlaybackQueueItem>
        get() = items.filter { it.section == QueueSection.AUTOPLAY }.toImmutableList()

    /**
     * Album ReplayGain is preferred only when playing an album sequentially (shuffle off).
     */
    val preferAlbumReplayGain: Boolean
        get() = sourceContext?.type == QueueSourceType.ALBUM && !isShuffleEnabled
}
