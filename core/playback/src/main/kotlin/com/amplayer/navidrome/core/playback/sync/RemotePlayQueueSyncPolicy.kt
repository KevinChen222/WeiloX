package com.amplayer.navidrome.core.playback.sync

import com.amplayer.navidrome.core.model.OpenSubsonicCapabilities
import com.amplayer.navidrome.core.model.PlaybackQueueSnapshot
import com.amplayer.navidrome.core.model.QueueSourceType
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.isPodcastEpisode
import com.amplayer.navidrome.core.source.SourceCapabilities
import kotlinx.collections.immutable.ImmutableList

/**
 * Non-intrusive prompt emitted when a newer cloud play queue from another client is available
 * while the local player is not playing (and `autoResumeOnPause` is disabled), or when the user
 * triggers a manual cloud queue pull.
 *
 * Registered in `compose_stability_config.conf` to keep `:core:playback` free of Compose dependencies.
 */
data class RemotePlayQueuePrompt(
    val serverId: ServerId,
    val entries: ImmutableList<Song>,
    val currentIndex: Int,
    val currentSongId: String?,
    val positionMs: Long,
    val changedBy: String?,
    val changedEpochMs: Long?,
    val signature: String,
    val isManualPull: Boolean = false,
) {
    val trackCount: Int
        get() = entries.size

    val currentSong: Song?
        get() = entries.getOrNull(currentIndex)
}

/**
 * Source-agnostic normalized view of a remote play queue fetched from either OpenSubsonic
 * (`getPlayQueue` / `getPlayQueueByIndex`) or a capable plugin (`getPlayQueue()`).
 */
data class NormalizedRemotePlayQueue(
    val serverId: ServerId,
    val entries: ImmutableList<Song>,
    val currentIndex: Int?,
    val currentSongId: String?,
    val positionMs: Long,
    val changedEpochMs: Long?,
    val changedBy: String?,
)

/**
 * Bounded queue window safe to transmit over Subsonic REST (prevents HTTP 414 on huge queues).
 */
data class BoundedSyncQueueWindow(
    val songs: List<Song>,
    val currentIndex: Int,
    val currentSongId: String?,
)

enum class RemoteQueueIgnoreReason {
    NO_REMOTE_QUEUE,
    LOCAL_PLAYING,
    SELF_ECHO,
    NOT_NEWER,
    ALREADY_HANDLED,
}

sealed interface RemoteQueueDecision {
    data class Ignore(val reason: RemoteQueueIgnoreReason) : RemoteQueueDecision
    data class ShowPrompt(val prompt: RemotePlayQueuePrompt) : RemoteQueueDecision
    data class AutoAdopt(val prompt: RemotePlayQueuePrompt) : RemoteQueueDecision
}

/**
 * Pure JVM policy & conflict-resolution engine for cross-player cloud play queue synchronization.
 */
object RemotePlayQueueSyncPolicy {

    const val WEILOX_CLIENT_NAME: String = "WeiloX"
    const val EXT_INDEX_BASED_QUEUE: String = "indexBasedQueue"
    const val MAX_SYNC_QUEUE_ITEMS: Int = 200
    const val MAX_HISTORY_ANCHOR_ITEMS: Int = 40
    const val SAVE_DEBOUNCE_MS: Long = 2_500L
    const val MIN_SAVE_INTERVAL_MS: Long = 5_000L
    const val PLAYING_HEARTBEAT_INTERVAL_MS: Long = 45_000L
    const val FOREGROUND_CHECK_THROTTLE_MS: Long = 15_000L

    fun supportsIndexBasedQueue(capabilities: OpenSubsonicCapabilities?): Boolean =
        capabilities?.supportsExtension(EXT_INDEX_BASED_QUEUE, minVersion = 1) == true

    fun supportsPlayQueueByIndex(capabilities: OpenSubsonicCapabilities?): Boolean =
        supportsIndexBasedQueue(capabilities)

    fun isWeiloXClient(changedBy: String?): Boolean =
        changedBy?.trim().equals(WEILOX_CLIENT_NAME, ignoreCase = true)

    fun isPodcastSong(song: Song): Boolean =
        song.isPodcastEpisode || song.id.startsWith("ep_", ignoreCase = false)

    /**
     * Checks whether [serverId] supports remote cloud play queue operations under the current
     * online/offline state and source capabilities.
     */
    fun isSourceCapableAndOnline(
        serverId: ServerId?,
        capabilities: SourceCapabilities?,
        isOfflineMode: Boolean,
        hasNetwork: Boolean,
    ): Boolean {
        if (serverId == null || isOfflineMode || !hasNetwork) return false
        if (serverId.isLocalFolderId) return false
        if (serverId.isPluginId) return capabilities?.supportsRemotePlayQueue == true
        return capabilities?.supportsRemotePlayQueue ?: true
    }

    /**
     * Builds a bounded outbound queue payload from [snapshot], or returns `null` when the queue
     * is ineligible (disabled, offline, local folder, unsupported plugin, podcast queue, or empty).
     */
    fun prepareOutboundWindow(
        serverId: ServerId?,
        snapshot: PlaybackQueueSnapshot,
        capabilities: SourceCapabilities?,
        syncEnabled: Boolean,
        isOfflineMode: Boolean,
        hasNetwork: Boolean,
        maxItems: Int = MAX_SYNC_QUEUE_ITEMS,
    ): BoundedSyncQueueWindow? {
        if (!syncEnabled) return null
        if (!isSourceCapableAndOnline(serverId, capabilities, isOfflineMode, hasNetwork)) return null
        val targetServerId = serverId ?: return null
        if (snapshot.items.isEmpty()) return null
        if (snapshot.sourceContext?.type == QueueSourceType.PODCAST) return null
        val currentSong = snapshot.currentItem?.song
        if (currentSong != null && isPodcastSong(currentSong)) return null

        val eligibleSongs = ArrayList<Song>(snapshot.items.size)
        var mappedCurrentIndex = -1
        snapshot.items.forEachIndexed { idx, item ->
            val song = item.song
            if (song.serverId == targetServerId && !isPodcastSong(song) && song.id.isNotBlank()) {
                if (idx == snapshot.currentIndex) {
                    mappedCurrentIndex = eligibleSongs.size
                }
                eligibleSongs.add(song)
            }
        }
        if (eligibleSongs.isEmpty()) return null
        val safeCurrentIndex = mappedCurrentIndex.takeIf { it in eligibleSongs.indices } ?: 0
        return sliceBoundedSyncWindow(
            songs = eligibleSongs,
            currentIndex = safeCurrentIndex,
            maxItems = maxItems,
        )
    }

    /**
     * Truncates a large queue to at most [maxItems] songs anchored around [currentIndex],
     * remapping [currentIndex] cleanly so the active track is always preserved at the right slot.
     */
    fun sliceBoundedSyncWindow(
        songs: List<Song>,
        currentIndex: Int,
        maxItems: Int = MAX_SYNC_QUEUE_ITEMS,
    ): BoundedSyncQueueWindow {
        require(maxItems > 0) { "maxItems must be > 0" }
        if (songs.isEmpty()) {
            return BoundedSyncQueueWindow(songs = emptyList(), currentIndex = -1, currentSongId = null)
        }
        val clampedCurrent = currentIndex.coerceIn(0, songs.lastIndex)
        if (songs.size <= maxItems) {
            return BoundedSyncQueueWindow(
                songs = songs,
                currentIndex = clampedCurrent,
                currentSongId = songs[clampedCurrent].id,
            )
        }
        val historyBudget = MAX_HISTORY_ANCHOR_ITEMS.coerceAtMost(maxItems / 4)
        val rawStart = (clampedCurrent - historyBudget).coerceAtLeast(0)
        val maxStart = (songs.size - maxItems).coerceAtLeast(0)
        val start = rawStart.coerceAtMost(maxStart)
        val endExclusive = (start + maxItems).coerceAtMost(songs.size)
        val sliced = songs.subList(start, endExclusive).toList()
        val remappedIndex = (clampedCurrent - start).coerceIn(0, sliced.lastIndex)
        return BoundedSyncQueueWindow(
            songs = sliced,
            currentIndex = remappedIndex,
            currentSongId = sliced[remappedIndex].id,
        )
    }

    /**
     * Resolves whether an inbound remote queue should be ignored, surfaced as a non-intrusive
     * [RemotePlayQueuePrompt], or auto-adopted paused (when `autoResumeOnPause` is enabled).
     *
     * Automatic checks NEVER interrupt actively playing audio.
     */
    fun evaluateRemoteQueueCandidate(
        remote: NormalizedRemotePlayQueue?,
        localUpdatedAtEpochMs: Long,
        isLocalPlaying: Boolean,
        autoResumeOnPause: Boolean,
        isManualPull: Boolean,
        lastDismissedSignature: String? = null,
        lastAdoptedSignature: String? = null,
    ): RemoteQueueDecision {
        if (remote == null || remote.entries.isEmpty()) {
            return RemoteQueueDecision.Ignore(RemoteQueueIgnoreReason.NO_REMOTE_QUEUE)
        }
        val safeIndex = remote.currentIndex?.takeIf { it in remote.entries.indices }
            ?: remote.currentSongId?.let { id ->
                remote.entries.indexOfFirst { it.id == id }.takeIf { it >= 0 }
            }
            ?: 0
        val resolvedSongId = remote.entries[safeIndex].id
        val safePositionMs = remote.positionMs.coerceAtLeast(0L)
        val signature = buildSignature(
            serverId = remote.serverId,
            changedEpochMs = remote.changedEpochMs,
            changedBy = remote.changedBy,
            trackCount = remote.entries.size,
            currentIndex = safeIndex,
            currentSongId = resolvedSongId,
            positionMs = safePositionMs,
        )
        val prompt = RemotePlayQueuePrompt(
            serverId = remote.serverId,
            entries = remote.entries,
            currentIndex = safeIndex,
            currentSongId = resolvedSongId,
            positionMs = safePositionMs,
            changedBy = remote.changedBy,
            changedEpochMs = remote.changedEpochMs,
            signature = signature,
            isManualPull = isManualPull,
        )

        if (isManualPull) {
            return RemoteQueueDecision.ShowPrompt(prompt)
        }

        if (isLocalPlaying) {
            return RemoteQueueDecision.Ignore(RemoteQueueIgnoreReason.LOCAL_PLAYING)
        }
        if (isWeiloXClient(remote.changedBy)) {
            return RemoteQueueDecision.Ignore(RemoteQueueIgnoreReason.SELF_ECHO)
        }
        val remoteChangedMs = remote.changedEpochMs
        if (remoteChangedMs == null || remoteChangedMs <= localUpdatedAtEpochMs) {
            return RemoteQueueDecision.Ignore(RemoteQueueIgnoreReason.NOT_NEWER)
        }
        if (signature == lastDismissedSignature || signature == lastAdoptedSignature) {
            return RemoteQueueDecision.Ignore(RemoteQueueIgnoreReason.ALREADY_HANDLED)
        }
        return if (autoResumeOnPause) {
            RemoteQueueDecision.AutoAdopt(prompt)
        } else {
            RemoteQueueDecision.ShowPrompt(prompt)
        }
    }

    fun buildSignature(
        serverId: ServerId,
        changedEpochMs: Long?,
        changedBy: String?,
        trackCount: Int,
        currentIndex: Int,
        currentSongId: String?,
        positionMs: Long,
    ): String = buildString {
        append(serverId.value)
        append('|')
        append(changedEpochMs ?: -1L)
        append('|')
        append(changedBy?.trim().orEmpty())
        append('|')
        append(trackCount)
        append('|')
        append(currentIndex)
        append('|')
        append(currentSongId.orEmpty())
        append('|')
        append(positionMs / 1_000L)
    }

    fun buildOutboundFingerprint(
        window: BoundedSyncQueueWindow,
        positionMs: Long,
        quantizePositionSec: Long = 3L,
    ): String = buildString {
        append(window.currentIndex)
        append('|')
        append(window.currentSongId.orEmpty())
        append('|')
        val safePosSec = (positionMs.coerceAtLeast(0L) / 1_000L)
        val bucket = if (quantizePositionSec > 1L) safePosSec / quantizePositionSec else safePosSec
        append(bucket)
        append('|')
        window.songs.forEach { song ->
            append(song.id)
            append(',')
        }
    }
}
