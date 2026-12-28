package com.amplayer.navidrome.core.playback.queue

import com.amplayer.navidrome.core.model.PlaybackQueueItem
import com.amplayer.navidrome.core.model.PlaybackQueueSnapshot
import com.amplayer.navidrome.core.model.QueueSection
import com.amplayer.navidrome.core.model.QueueSourceContext
import com.amplayer.navidrome.core.model.RepeatMode
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID
import kotlin.random.Random

/**
 * Pure Kotlin Apple Music-style dual-tier queue state machine.
 *
 * Strictly maintains the section order:
 * `HISTORY -> CURRENT -> UP_NEXT_PRIORITY -> CONTINUATION -> AUTOPLAY`.
 *
 * Key guarantees:
 * - [playNext] inserts at the HEAD of [QueueSection.UP_NEXT_PRIORITY].
 * - [playLater] appends to the TAIL of [QueueSection.UP_NEXT_PRIORITY] (ahead of [QueueSection.CONTINUATION]).
 * - [toggleShuffle] shuffles or restores ONLY [QueueSection.CONTINUATION], never mutating [QueueSection.UP_NEXT_PRIORITY].
 * - Disabling autoplay (`∞`) immediately strips ONLY [QueueSection.AUTOPLAY] items.
 */
class DualTierQueueManager(
    private val idGenerator: () -> String = { UUID.randomUUID().toString() },
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    private val _snapshot = MutableStateFlow(PlaybackQueueSnapshot())
    val snapshot: StateFlow<PlaybackQueueSnapshot> = _snapshot.asStateFlow()

    val currentSnapshot: PlaybackQueueSnapshot
        get() = _snapshot.value

    val remainingTracksCount: Int
        get() {
            val s = _snapshot.value
            if (s.currentIndex < 0 || s.items.isEmpty()) return 0
            return (s.items.size - 1 - s.currentIndex).coerceAtLeast(0)
        }

    fun setQueue(
        songs: List<Song>,
        startIndex: Int = 0,
        sourceContext: QueueSourceContext? = null,
        shuffle: Boolean = false,
        random: Random = Random.Default,
        initialPositionMs: Long = 0L,
    ): PlaybackQueueSnapshot {
        val current = _snapshot.value
        if (songs.isEmpty()) {
            return publish(
                PlaybackQueueSnapshot(
                    items = persistentListOf(),
                    currentIndex = -1,
                    positionMs = 0L,
                    repeatMode = current.repeatMode,
                    isShuffleEnabled = shuffle,
                    isAutoplayEnabled = current.isAutoplayEnabled,
                    sourceContext = sourceContext,
                ),
            )
        }

        val now = clockMs()
        val allItems = songs.mapIndexed { idx, song ->
            PlaybackQueueItem(
                queueItemId = idGenerator(),
                song = song,
                section = QueueSection.CONTINUATION,
                originalIndex = idx,
                addedAtEpochMs = now,
            )
        }

        val ordered: List<PlaybackQueueItem>
        val newCurrentIndex: Int
        if (shuffle) {
            if (startIndex > 0) {
                val safeStart = startIndex.coerceIn(0, songs.lastIndex)
                val currentItem = allItems[safeStart].copy(section = QueueSection.CURRENT)
                val remaining = allItems.filterIndexed { index, _ -> index != safeStart }
                    .shuffled(random)
                    .map { it.copy(section = QueueSection.CONTINUATION) }
                ordered = buildList(allItems.size) { add(currentItem); addAll(remaining) }
            } else {
                ordered = allItems.shuffled(random).mapIndexed { idx, item ->
                    item.copy(section = if (idx == 0) QueueSection.CURRENT else QueueSection.CONTINUATION)
                }
            }
            newCurrentIndex = 0
        } else {
            val safeStart = startIndex.coerceIn(0, songs.lastIndex)
            ordered = allItems.mapIndexed { idx, item ->
                val section = when {
                    idx < safeStart -> QueueSection.HISTORY
                    idx == safeStart -> QueueSection.CURRENT
                    else -> QueueSection.CONTINUATION
                }
                item.copy(section = section)
            }
            newCurrentIndex = safeStart
        }

        return publish(
            PlaybackQueueSnapshot(
                items = ordered.toImmutableList(),
                currentIndex = newCurrentIndex,
                positionMs = initialPositionMs.coerceAtLeast(0L),
                repeatMode = current.repeatMode,
                isShuffleEnabled = shuffle,
                isAutoplayEnabled = current.isAutoplayEnabled,
                sourceContext = sourceContext,
            ),
        )
    }

    /** Inserts [songs] at the HEAD of [QueueSection.UP_NEXT_PRIORITY]. */
    fun playNext(songs: List<Song>): PlaybackQueueSnapshot {
        if (songs.isEmpty()) return _snapshot.value
        val current = _snapshot.value
        if (current.items.isEmpty() || current.currentIndex < 0) {
            return setQueue(songs = songs, startIndex = 0)
        }

        val now = clockMs()
        val nextOriginalBase = nextOriginalIndex(current)
        val newPriority = songs.mapIndexed { idx, song ->
            PlaybackQueueItem(
                queueItemId = idGenerator(),
                song = song,
                section = QueueSection.UP_NEXT_PRIORITY,
                originalIndex = nextOriginalBase + idx,
                addedAtEpochMs = now,
            )
        }

        val history = current.items.subList(0, current.currentIndex)
        val active = current.items[current.currentIndex]
        val upcoming = partitionUpcoming(current.items, current.currentIndex)

        val updated = buildList(current.items.size + newPriority.size) {
            addAll(history); add(active); addAll(newPriority); addAll(upcoming.priority)
            addAll(upcoming.continuation); addAll(upcoming.autoplay)
        }
        return publish(current.copy(items = updated.toImmutableList()))
    }

    /** Appends [songs] at the TAIL of [QueueSection.UP_NEXT_PRIORITY], ahead of [QueueSection.CONTINUATION]. */
    fun playLater(songs: List<Song>): PlaybackQueueSnapshot {
        if (songs.isEmpty()) return _snapshot.value
        val current = _snapshot.value
        if (current.items.isEmpty() || current.currentIndex < 0) return setQueue(songs = songs, startIndex = 0)
        val now = clockMs()
        val nextOriginalBase = nextOriginalIndex(current)
        val newPriority = songs.mapIndexed { idx, song ->
            PlaybackQueueItem(idGenerator(), song, QueueSection.UP_NEXT_PRIORITY, nextOriginalBase + idx, now)
        }
        val history = current.items.subList(0, current.currentIndex)
        val active = current.items[current.currentIndex]
        val upcoming = partitionUpcoming(current.items, current.currentIndex)
        val updated = buildList(current.items.size + newPriority.size) {
            addAll(history); add(active); addAll(upcoming.priority); addAll(newPriority)
            addAll(upcoming.continuation); addAll(upcoming.autoplay)
        }
        return publish(current.copy(items = updated.toImmutableList()))
    }

    /**
     * Appends [songs] into [QueueSection.CONTINUATION] before [QueueSection.AUTOPLAY] when active
     * matches [expectedCurrentQueueItemId], promoting matches out of [QueueSection.AUTOPLAY]
     * while deduplicating against history/current/priority/continuation by `(serverId, id)`.
     */
    fun appendContinuationSongs(
        expectedCurrentQueueItemId: String,
        songs: List<Song>,
        sourceContextUpdate: QueueSourceContext? = null,
        random: Random = Random.Default,
    ): PlaybackQueueSnapshot {
        if (songs.isEmpty()) return _snapshot.value
        val current = _snapshot.value
        if (current.items.isEmpty() || current.currentIndex < 0) return current
        if (current.currentItem?.queueItemId != expectedCurrentQueueItemId) return current
        val history = current.items.subList(0, current.currentIndex)
        val active = current.items[current.currentIndex]
        val upcoming = partitionUpcoming(current.items, current.currentIndex)
        val protectedKeys = HashSet<Pair<ServerId, String>>(current.items.size + songs.size).apply {
            add(active.song.serverId to active.song.id)
            history.forEach { add(it.song.serverId to it.song.id) }
            upcoming.priority.forEach { add(it.song.serverId to it.song.id) }
            upcoming.continuation.forEach { add(it.song.serverId to it.song.id) }
        }
        val uniqueSongs = buildList(songs.size) {
            for (song in songs) if (protectedKeys.add(song.serverId to song.id)) add(song)
        }
        if (uniqueSongs.isEmpty()) return current
        val promotedKeys = uniqueSongs.mapTo(HashSet(uniqueSongs.size)) { it.serverId to it.id }
        val remainingAutoplay = upcoming.autoplay.filterNot { (it.song.serverId to it.song.id) in promotedKeys }
        val now = clockMs()
        val nextOriginalBase = nextOriginalIndex(current)
        val created = uniqueSongs.mapIndexed { idx, song ->
            PlaybackQueueItem(idGenerator(), song, QueueSection.CONTINUATION, nextOriginalBase + idx, now)
        }
        val toAppend = if (current.isShuffleEnabled) created.shuffled(random) else created
        val updated = buildList(current.items.size + toAppend.size) {
            addAll(history); add(active); addAll(upcoming.priority)
            addAll(upcoming.continuation); addAll(toAppend); addAll(remainingAutoplay)
        }
        val nextContext = current.sourceContext ?: sourceContextUpdate
        return publish(current.copy(items = updated.toImmutableList(), sourceContext = nextContext))
    }

    /**
     * Toggles shuffle mode. Only [QueueSection.CONTINUATION] is shuffled or restored to
     * `originalIndex` order; [QueueSection.UP_NEXT_PRIORITY] is strictly preserved in place.
     */
    fun toggleShuffle(random: Random = Random.Default): PlaybackQueueSnapshot =
        setShuffleEnabled(enabled = !_snapshot.value.isShuffleEnabled, random = random)

    fun setShuffleEnabled(
        enabled: Boolean,
        random: Random = Random.Default,
    ): PlaybackQueueSnapshot {
        val current = _snapshot.value
        if (current.isShuffleEnabled == enabled) return current
        if (current.items.isEmpty() || current.currentIndex < 0) {
            return publish(current.copy(isShuffleEnabled = enabled))
        }

        val history = current.items.subList(0, current.currentIndex)
        val active = current.items[current.currentIndex]
        val upcoming = partitionUpcoming(current.items, current.currentIndex)

        val reorderedContinuation = if (enabled) {
            upcoming.continuation.shuffled(random)
        } else {
            upcoming.continuation.sortedBy { it.originalIndex }
        }

        val updated = buildList(current.items.size) {
            addAll(history); add(active); addAll(upcoming.priority)
            addAll(reorderedContinuation); addAll(upcoming.autoplay)
        }
        return publish(current.copy(items = updated.toImmutableList(), isShuffleEnabled = enabled))
    }

    fun cycleRepeatMode(): PlaybackQueueSnapshot {
        val current = _snapshot.value
        return publish(current.copy(repeatMode = current.repeatMode.next()))
    }

    private data class PartitionedUpcoming(
        val priority: List<PlaybackQueueItem>,
        val continuation: List<PlaybackQueueItem>,
        val autoplay: List<PlaybackQueueItem>,
    )

    private fun partitionUpcoming(
        items: List<PlaybackQueueItem>,
        afterIndex: Int,
    ): PartitionedUpcoming {
        val start = afterIndex + 1
        val totalUpcoming = items.size - start
        if (totalUpcoming <= 0) {
            return PartitionedUpcoming(emptyList(), emptyList(), emptyList())
        }
        var priority: ArrayList<PlaybackQueueItem>? = null
        var continuation: ArrayList<PlaybackQueueItem>? = null
        var autoplay: ArrayList<PlaybackQueueItem>? = null
        for (i in start until items.size) {
            val item = items[i]
            when (item.section) {
                QueueSection.UP_NEXT_PRIORITY -> {
                    val list = priority ?: ArrayList<PlaybackQueueItem>().also { priority = it }
                    list.add(item)
                }
                QueueSection.CONTINUATION -> {
                    val list = continuation
                        ?: ArrayList<PlaybackQueueItem>(totalUpcoming).also { continuation = it }
                    list.add(item)
                }
                QueueSection.AUTOPLAY -> {
                    val list = autoplay ?: ArrayList<PlaybackQueueItem>().also { autoplay = it }
                    list.add(item)
                }
                QueueSection.HISTORY,
                QueueSection.CURRENT,
                -> Unit
            }
        }
        return PartitionedUpcoming(
            priority = priority ?: emptyList(),
            continuation = continuation ?: emptyList(),
            autoplay = autoplay ?: emptyList(),
        )
    }

    fun setRepeatMode(mode: RepeatMode): PlaybackQueueSnapshot {
        val current = _snapshot.value
        if (current.repeatMode == mode) return current
        return publish(current.copy(repeatMode = mode))
    }

    fun toggleAutoplay(): PlaybackQueueSnapshot =
        setAutoplayEnabled(!_snapshot.value.isAutoplayEnabled)

    /**
     * Enables or disables infinite radio (`∞`). Disabling immediately clears ONLY
     * [QueueSection.AUTOPLAY] items, keeping history, current, priority, and continuation intact.
     */
    fun setAutoplayEnabled(enabled: Boolean): PlaybackQueueSnapshot {
        val current = _snapshot.value
        if (!enabled) {
            val filtered = current.items.filter { it.section != QueueSection.AUTOPLAY }
            val newIndex = if (filtered.isEmpty()) {
                -1
            } else {
                val activeId = current.currentItem?.queueItemId
                filtered.indexOfFirst { it.queueItemId == activeId }
                    .takeIf { it >= 0 }
                    ?: current.currentIndex.coerceIn(0, filtered.lastIndex)
            }
            return publish(
                current.copy(
                    items = filtered.toImmutableList(),
                    currentIndex = newIndex,
                    isAutoplayEnabled = false,
                ),
            )
        }
        return publish(current.copy(isAutoplayEnabled = true))
    }

    /** Appends recommended infinite-radio songs into [QueueSection.AUTOPLAY]. */
    fun appendAutoplaySongs(songs: List<Song>): PlaybackQueueSnapshot {
        val current = _snapshot.value
        if (!current.isAutoplayEnabled || songs.isEmpty() || current.items.isEmpty()) {
            return current
        }

        val now = clockMs()
        val nextOriginalBase = nextOriginalIndex(current)
        val appended = songs.mapIndexed { idx, song ->
            PlaybackQueueItem(idGenerator(), song, QueueSection.AUTOPLAY, nextOriginalBase + idx, now)
        }
        return publish(current.copy(items = (current.items + appended).toImmutableList()))
    }

    fun skipToIndex(targetIndex: Int): PlaybackQueueSnapshot {
        val current = _snapshot.value
        if (current.items.isEmpty() || targetIndex !in current.items.indices) {
            return current
        }
        if (targetIndex == current.currentIndex) {
            return publish(current.copy(positionMs = 0L))
        }

        val updatedItems = if (targetIndex > current.currentIndex) {
            // Moving forward: items before target become HISTORY, target becomes CURRENT,
            // remaining upcoming items preserve their exact section and order.
            current.items.mapIndexed { idx, item ->
                when {
                    idx < targetIndex -> item.copy(section = QueueSection.HISTORY)
                    idx == targetIndex -> item.copy(section = QueueSection.CURRENT)
                    else -> item
                }
            }
        } else {
            // Moving backward: keep section invariant
            // HISTORY -> CURRENT -> UP_NEXT_PRIORITY -> CONTINUATION -> AUTOPLAY.
            val history = current.items.subList(0, targetIndex)
                .map { it.copy(section = QueueSection.HISTORY) }
            val active = current.items[targetIndex].copy(section = QueueSection.CURRENT)
            val tail = current.items.subList(targetIndex + 1, current.items.size)
            val priority = tail.filter { it.section == QueueSection.UP_NEXT_PRIORITY }
            val returnedToContinuation = tail
                .filter { it.section == QueueSection.HISTORY || it.section == QueueSection.CURRENT }
                .map { it.copy(section = QueueSection.CONTINUATION) }
            val existingContinuation = tail.filter { it.section == QueueSection.CONTINUATION }
            val autoplay = tail.filter { it.section == QueueSection.AUTOPLAY }

            buildList(current.items.size) {
                addAll(history); add(active); addAll(priority)
                addAll(returnedToContinuation); addAll(existingContinuation); addAll(autoplay)
            }
        }
        return publish(current.copy(items = updatedItems.toImmutableList(), currentIndex = targetIndex, positionMs = 0L))
    }

    fun advanceToNext(explicitUserAction: Boolean = false): PlaybackQueueSnapshot {
        val current = _snapshot.value
        if (current.items.isEmpty() || current.currentIndex < 0) return current

        if (!explicitUserAction && current.repeatMode == RepeatMode.ONE) {
            return publish(current.copy(positionMs = 0L))
        }

        val nextIdx = current.currentIndex + 1
        return when {
            nextIdx in current.items.indices -> skipToIndex(nextIdx)
            current.repeatMode == RepeatMode.ALL -> skipToIndex(0)
            else -> current
        }
    }

    fun skipToPrevious(): PlaybackQueueSnapshot {
        val current = _snapshot.value
        if (current.items.isEmpty() || current.currentIndex < 0) return current
        val prevIdx = current.currentIndex - 1
        return when {
            prevIdx >= 0 -> skipToIndex(prevIdx)
            current.repeatMode == RepeatMode.ALL -> skipToIndex(current.items.lastIndex)
            else -> publish(current.copy(positionMs = 0L))
        }
    }

    fun removeItem(queueItemId: String): PlaybackQueueSnapshot {
        val current = _snapshot.value
        val removeIdx = current.items.indexOfFirst { it.queueItemId == queueItemId }
        if (removeIdx < 0) return current

        val remaining = current.items.toMutableList().apply { removeAt(removeIdx) }
        if (remaining.isEmpty()) {
            return publish(
                current.copy(
                    items = persistentListOf(),
                    currentIndex = -1,
                    positionMs = 0L,
                ),
            )
        }

        val newIndex = when {
            removeIdx < current.currentIndex -> current.currentIndex - 1
            removeIdx == current.currentIndex -> removeIdx.coerceAtMost(remaining.lastIndex)
            else -> current.currentIndex
        }

        val normalized = remaining.mapIndexed { idx, item ->
            when {
                idx < newIndex -> item.copy(section = QueueSection.HISTORY)
                idx == newIndex -> item.copy(section = QueueSection.CURRENT)
                item.section == QueueSection.HISTORY || item.section == QueueSection.CURRENT ->
                    item.copy(section = QueueSection.CONTINUATION)
                else -> item
            }
        }

        return publish(
            current.copy(
                items = normalized.toImmutableList(),
                currentIndex = newIndex,
                positionMs = if (removeIdx == current.currentIndex) 0L else current.positionMs,
            ),
        )
    }

    /**
     * Reorders an upcoming item from [fromIndex] to [toIndex]. Moving an item into the
     * priority range adopts [QueueSection.UP_NEXT_PRIORITY]; moving it into continuation or
     * autoplay adopts the destination neighbor's section.
     */
    fun moveItem(fromIndex: Int, toIndex: Int): PlaybackQueueSnapshot {
        val current = _snapshot.value
        if (current.items.isEmpty() || current.currentIndex < 0) return current
        if (fromIndex == toIndex) return current
        if (fromIndex !in current.items.indices || toIndex !in current.items.indices) return current
        // Keep history and active track pinned; only reorder upcoming queue items.
        if (fromIndex <= current.currentIndex || toIndex <= current.currentIndex) return current

        val mutable = current.items.toMutableList()
        val targetNeighborSection = mutable[toIndex].section
        val moved = mutable.removeAt(fromIndex).copy(section = targetNeighborSection)
        mutable.add(toIndex, moved)

        return publish(current.copy(items = mutable.toImmutableList()))
    }

    fun updatePositionMs(positionMs: Long): PlaybackQueueSnapshot {
        val safePosition = positionMs.coerceAtLeast(0L)
        val current = _snapshot.value
        if (current.positionMs == safePosition) return current
        return publish(current.copy(positionMs = safePosition))
    }

    fun updateSongStarred(
        songId: String,
        isStarred: Boolean,
        starredAtEpochMs: Long? = null,
    ): PlaybackQueueSnapshot {
        val current = _snapshot.value
        if (current.items.none { it.song.id == songId }) return current
        val updated = current.items.map { item ->
            if (item.song.id == songId) {
                item.copy(
                    song = item.song.copy(
                        isStarred = isStarred,
                        starredAtEpochMs = if (isStarred) starredAtEpochMs else null,
                    ),
                )
            } else {
                item
            }
        }
        return publish(current.copy(items = updated.toImmutableList()))
    }

    fun updateSongRating(
        serverId: ServerId,
        songId: String,
        rating: Int?,
    ): PlaybackQueueSnapshot {
        val normalizedRating = rating?.takeIf { it in 1..5 }
        val current = _snapshot.value
        if (current.items.none { it.song.serverId == serverId && it.song.id == songId }) {
            return current
        }
        val updated = current.items.map { item ->
            if (item.song.serverId == serverId && item.song.id == songId) {
                item.copy(song = item.song.copy(userRating = normalizedRating))
            } else {
                item
            }
        }
        return publish(current.copy(items = updated.toImmutableList()))
    }

    fun restoreSnapshot(restored: PlaybackQueueSnapshot): PlaybackQueueSnapshot =
        publish(restored)

    fun clear(): PlaybackQueueSnapshot {
        val current = _snapshot.value
        return publish(
            PlaybackQueueSnapshot(
                items = persistentListOf(),
                currentIndex = -1,
                positionMs = 0L,
                repeatMode = current.repeatMode,
                isShuffleEnabled = false,
                isAutoplayEnabled = current.isAutoplayEnabled,
                sourceContext = null,
            ),
        )
    }

    private fun nextOriginalIndex(snapshot: PlaybackQueueSnapshot): Int =
        (snapshot.items.maxOfOrNull { it.originalIndex } ?: -1) + 1

    private fun publish(next: PlaybackQueueSnapshot): PlaybackQueueSnapshot {
        _snapshot.value = next
        return next
    }
}
