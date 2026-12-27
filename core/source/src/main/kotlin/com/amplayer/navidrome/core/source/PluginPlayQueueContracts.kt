package com.amplayer.navidrome.core.source

import com.amplayer.navidrome.core.model.QueueSourceContext
import com.amplayer.navidrome.core.model.Song
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf

/**
 * Remote cloud play queue snapshot returned by a pluggable music source's optional
 * `getPlayQueue()` hook.
 */
data class PluginRemotePlayQueue(
    val entries: ImmutableList<Song> = persistentListOf(),
    val currentIndex: Int? = null,
    val currentSongId: String? = null,
    val positionMs: Long = 0L,
    val changedEpochMs: Long? = null,
    val changedBy: String? = null,
)

/**
 * Outbound cloud play queue save request passed to a pluggable music source's optional
 * `savePlayQueue(payload)` hook.
 */
data class PluginSavePlayQueueRequest(
    val songs: List<Song>,
    val currentIndex: Int? = null,
    val currentSongId: String? = null,
    val positionMs: Long = 0L,
)

/**
 * Context hints passed to a pluggable music source's optional `getPlaybackContinuation` hook.
 */
data class PluginPlaybackContinuationContext(
    val entryPoint: String = "search",
    val maxItems: Int = 100,
) {
    val clampedMaxItems: Int get() = maxItems.coerceIn(1, 500)
}

/**
 * Ordered continuation tracks and optional originating queue context returned by
 * `getPlaybackContinuation(musicItem, context?)`.
 */
data class PluginPlaybackContinuationResult(
    val songs: ImmutableList<Song> = persistentListOf(),
    val sourceContext: QueueSourceContext? = null,
)
