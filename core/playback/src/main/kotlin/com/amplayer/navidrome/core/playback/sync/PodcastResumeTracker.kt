package com.amplayer.navidrome.core.playback.sync

import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.isPodcastEpisode
import com.amplayer.navidrome.core.model.podcastEpisodeMeta
import com.amplayer.navidrome.core.source.EpisodeResumeProgress
import com.amplayer.navidrome.core.source.PluginSnapshotStorageController
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch

/**
 * Emitted whenever [PodcastResumeTracker] commits an episode resume checkpoint.
 */
data class PodcastResumeUpdate(
    val serverId: ServerId,
    val progress: EpisodeResumeProgress,
)

/**
 * Lightweight `positionMs`-tick-free checkpoint event emitted whenever [PodcastResumeTracker]
 * persists a podcast episode resume checkpoint (on 30s active-podcast interval, pause, seek,
 * track transition, or completion).
 */
data class PodcastResumeCheckpoint(
    val serverId: ServerId,
    val episodeId: String,
    val podcastId: String = "",
    val positionMs: Long,
    val durationMs: Long,
    val completed: Boolean,
    val updatedAtEpochMs: Long,
) {
    fun toEpisodeResumeProgress(): EpisodeResumeProgress = EpisodeResumeProgress(
        episodeId = episodeId,
        podcastId = podcastId,
        positionMs = positionMs,
        durationMs = durationMs,
        updatedAtMs = updatedAtEpochMs,
        completed = completed,
    )
}

/**
 * Background-safe podcast episode resume tracker invoked directly by `PlaybackEngine`.
 *
 * Design guarantees:
 * - **Zero wakeups during normal music playback**: runs no standalone polling loop or timer;
 *   returns in O(1) whenever the active track is not a plugin podcast episode.
 * - **Works when UI is destroyed**: persists via [PluginSnapshotStorageController] from the
 *   playback engine lifecycle on pause, stop/end, track transition, seek, and a coarse 30-second
 *   checkpoint while a podcast episode is actively playing.
 */
class PodcastResumeTracker(
    private val snapshotStorageController: PluginSnapshotStorageController?,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val checkpointIntervalMs: Long = DEFAULT_CHECKPOINT_INTERVAL_MS,
    private val wallClockMs: () -> Long = System::currentTimeMillis,
) {
    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private val lock = Any()

    private var trackedQueueItemId: String? = null
    private var trackedSong: Song? = null
    private var trackedPositionMs: Long = 0L
    private var trackedDurationMs: Long = 0L
    private var lastSavedElapsedMs: Long = Long.MIN_VALUE
    private var lastSavedPositionMs: Long = -1L
    private var lastSavedCompleted: Boolean = false

    private val _updates = MutableSharedFlow<PodcastResumeUpdate>(
        extraBufferCapacity = 16,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val updates: SharedFlow<PodcastResumeUpdate> = _updates.asSharedFlow()

    private val _checkpointEvents = MutableSharedFlow<PodcastResumeCheckpoint>(
        extraBufferCapacity = 16,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val checkpointEvents: SharedFlow<PodcastResumeCheckpoint> = _checkpointEvents.asSharedFlow()

    /**
     * Invoked on active playback ticks while `ExoPlayer.isPlaying` is `true`.
     * Immediately exits with zero allocations for non-podcast tracks.
     */
    fun onActivePlaybackTick(
        queueItemId: String?,
        song: Song?,
        positionMs: Long,
        durationMs: Long,
        elapsedMs: Long,
    ) {
        if (song == null || !song.serverId.isPluginId || !song.isPodcastEpisode) {
            flushOutgoingIfNeeded(newQueueItemId = queueItemId, newSong = song)
            return
        }
        var toPersist: Pair<ServerId, EpisodeResumeProgress>? = null
        synchronized(lock) {
            if (trackedSong != null && isDifferentTrackLocked(queueItemId, song)) {
                toPersist = buildProgressLocked(
                    song = trackedSong!!,
                    positionMs = trackedPositionMs,
                    durationMs = trackedDurationMs,
                )
                resetTrackingForNewSongLocked(queueItemId, song, positionMs, durationMs)
            } else {
                if (trackedSong == null) {
                    resetTrackingForNewSongLocked(queueItemId, song, positionMs, durationMs)
                } else {
                    trackedQueueItemId = queueItemId
                    trackedSong = song
                    trackedPositionMs = positionMs.coerceAtLeast(0L)
                    trackedDurationMs = maxOf(trackedDurationMs, durationMs, song.durationMs)
                }
                val effectiveDur = trackedDurationMs
                val completedNow = shouldMarkEpisodeCompleted(trackedPositionMs, effectiveDur)
                val completedJustNow = completedNow && !lastSavedCompleted
                val intervalReached = lastSavedElapsedMs == Long.MIN_VALUE ||
                    (elapsedMs - lastSavedElapsedMs) >= checkpointIntervalMs
                if (completedJustNow || intervalReached) {
                    val built = buildEpisodeResumeProgress(
                        song = song,
                        positionMs = trackedPositionMs,
                        durationMs = effectiveDur,
                        nowMs = wallClockMs(),
                    )
                    if (built != null) {
                        lastSavedElapsedMs = elapsedMs
                        lastSavedPositionMs = built.positionMs
                        lastSavedCompleted = built.completed
                        toPersist = song.serverId to built
                    }
                }
            }
        }
        toPersist?.let { (sid, progress) -> dispatchPersist(sid, progress) }
    }

    /**
     * Invoked when the active queue item transitions or is replaced. Flushes any outgoing podcast
     * episode's last known position before switching tracking to [incomingSong].
     */
    fun onTrackTransition(
        incomingQueueItemId: String?,
        incomingSong: Song?,
        incomingPositionMs: Long = 0L,
        incomingDurationMs: Long = incomingSong?.durationMs ?: 0L,
    ) {
        var outgoingPersist: Pair<ServerId, EpisodeResumeProgress>? = null
        synchronized(lock) {
            val prevSong = trackedSong
            if (prevSong != null && isDifferentTrackLocked(incomingQueueItemId, incomingSong)) {
                outgoingPersist = buildProgressLocked(
                    song = prevSong,
                    positionMs = trackedPositionMs,
                    durationMs = trackedDurationMs,
                )
            }
            if (incomingSong != null && incomingSong.serverId.isPluginId && incomingSong.isPodcastEpisode) {
                if (prevSong == null || isDifferentTrackLocked(incomingQueueItemId, incomingSong)) {
                    resetTrackingForNewSongLocked(
                        queueItemId = incomingQueueItemId,
                        song = incomingSong,
                        positionMs = incomingPositionMs,
                        durationMs = incomingDurationMs,
                    )
                }
            } else {
                clearTrackingLocked()
            }
        }
        outgoingPersist?.let { (sid, progress) -> dispatchPersist(sid, progress) }
    }

    /**
     * Invoked on user seek so podcast resume progress immediately reflects explicit seeks even if
     * the app is killed before the next 30-second checkpoint.
     */
    fun onSeek(
        queueItemId: String?,
        song: Song?,
        targetPositionMs: Long,
        durationMs: Long,
        elapsedMs: Long,
    ) {
        if (song == null || !song.serverId.isPluginId || !song.isPodcastEpisode) return
        persistImmediate(
            queueItemId = queueItemId,
            song = song,
            positionMs = targetPositionMs,
            durationMs = durationMs,
            elapsedMs = elapsedMs,
            clearAfterSave = false,
        )
    }

    /**
     * Invoked on pause, playback completion/idle, queue clear, or service player detach.
     */
    fun onPauseOrStop(
        queueItemId: String?,
        song: Song?,
        positionMs: Long,
        durationMs: Long,
        elapsedMs: Long,
        clearTracking: Boolean = false,
    ) {
        val targetSong = song?.takeIf { it.serverId.isPluginId && it.isPodcastEpisode }
        if (targetSong == null) {
            if (clearTracking) {
                flushOutgoingIfNeeded(newQueueItemId = null, newSong = null)
            }
            return
        }
        persistImmediate(
            queueItemId = queueItemId,
            song = targetSong,
            positionMs = positionMs,
            durationMs = durationMs,
            elapsedMs = elapsedMs,
            clearAfterSave = clearTracking,
        )
    }

    private fun persistImmediate(
        queueItemId: String?,
        song: Song,
        positionMs: Long,
        durationMs: Long,
        elapsedMs: Long,
        clearAfterSave: Boolean,
    ) {
        var outgoingPersist: Pair<ServerId, EpisodeResumeProgress>? = null
        var currentPersist: Pair<ServerId, EpisodeResumeProgress>? = null
        synchronized(lock) {
            val prevSong = trackedSong
            if (prevSong != null && isDifferentTrackLocked(queueItemId, song)) {
                outgoingPersist = buildProgressLocked(
                    song = prevSong,
                    positionMs = trackedPositionMs,
                    durationMs = trackedDurationMs,
                )
                resetTrackingForNewSongLocked(queueItemId, song, positionMs, durationMs)
            } else {
                trackedQueueItemId = queueItemId
                trackedSong = song
                trackedPositionMs = positionMs.coerceAtLeast(0L)
                trackedDurationMs = maxOf(trackedDurationMs, durationMs, song.durationMs)
            }

            val built = buildEpisodeResumeProgress(
                song = song,
                positionMs = trackedPositionMs,
                durationMs = trackedDurationMs,
                nowMs = wallClockMs(),
            )
            if (built != null && (built.positionMs != lastSavedPositionMs || built.completed != lastSavedCompleted)) {
                lastSavedElapsedMs = elapsedMs
                lastSavedPositionMs = built.positionMs
                lastSavedCompleted = built.completed
                currentPersist = song.serverId to built
            }
            if (clearAfterSave) {
                clearTrackingLocked()
            }
        }
        outgoingPersist?.let { (sid, progress) -> dispatchPersist(sid, progress) }
        currentPersist?.let { (sid, progress) -> dispatchPersist(sid, progress) }
    }

    private fun flushOutgoingIfNeeded(newQueueItemId: String?, newSong: Song?) {
        var outgoingPersist: Pair<ServerId, EpisodeResumeProgress>? = null
        synchronized(lock) {
            val prevSong = trackedSong ?: return
            if (isDifferentTrackLocked(newQueueItemId, newSong)) {
                outgoingPersist = buildProgressLocked(
                    song = prevSong,
                    positionMs = trackedPositionMs,
                    durationMs = trackedDurationMs,
                )
                clearTrackingLocked()
            }
        }
        outgoingPersist?.let { (sid, progress) -> dispatchPersist(sid, progress) }
    }

    private fun isDifferentTrackLocked(queueItemId: String?, song: Song?): Boolean {
        val prev = trackedSong ?: return song != null
        if (song == null) return true
        if (prev.serverId != song.serverId || prev.id != song.id) return true
        if (trackedQueueItemId != null && queueItemId != null && trackedQueueItemId != queueItemId) return true
        return false
    }

    private fun buildProgressLocked(
        song: Song,
        positionMs: Long,
        durationMs: Long,
    ): Pair<ServerId, EpisodeResumeProgress>? {
        val built = buildEpisodeResumeProgress(
            song = song,
            positionMs = positionMs,
            durationMs = durationMs,
            nowMs = wallClockMs(),
        ) ?: return null
        if (built.positionMs == lastSavedPositionMs && built.completed == lastSavedCompleted) {
            return null
        }
        return song.serverId to built
    }

    private fun resetTrackingForNewSongLocked(
        queueItemId: String?,
        song: Song,
        positionMs: Long,
        durationMs: Long,
    ) {
        trackedQueueItemId = queueItemId
        trackedSong = song
        trackedPositionMs = positionMs.coerceAtLeast(0L)
        trackedDurationMs = maxOf(durationMs, song.durationMs).coerceAtLeast(0L)
        lastSavedElapsedMs = Long.MIN_VALUE
        lastSavedPositionMs = -1L
        lastSavedCompleted = false
    }

    private fun clearTrackingLocked() {
        trackedQueueItemId = null
        trackedSong = null
        trackedPositionMs = 0L
        trackedDurationMs = 0L
        lastSavedElapsedMs = Long.MIN_VALUE
        lastSavedPositionMs = -1L
        lastSavedCompleted = false
    }

    private fun dispatchPersist(serverId: ServerId, progress: EpisodeResumeProgress) {
        val checkpoint = PodcastResumeCheckpoint(
            serverId = serverId,
            episodeId = progress.episodeId,
            podcastId = progress.podcastId,
            positionMs = progress.positionMs,
            durationMs = progress.durationMs,
            completed = progress.completed,
            updatedAtEpochMs = progress.updatedAtMs,
        )
        _updates.tryEmit(PodcastResumeUpdate(serverId = serverId, progress = progress))
        val controller = snapshotStorageController
        if (controller == null) {
            _checkpointEvents.tryEmit(checkpoint)
            _sharedCheckpointEvents.tryEmit(checkpoint)
            return
        }
        scope.launch {
            try {
                controller.saveEpisodeResumeProgress(serverId, progress)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                // Best-effort volatile snapshot persistence.
            } finally {
                _checkpointEvents.tryEmit(checkpoint)
                _sharedCheckpointEvents.tryEmit(checkpoint)
            }
        }
    }

    companion object {
        private val _sharedCheckpointEvents = MutableSharedFlow<PodcastResumeCheckpoint>(
            extraBufferCapacity = 16,
            onBufferOverflow = BufferOverflow.DROP_OLDEST,
        )
        internal val sharedCheckpointEvents: SharedFlow<PodcastResumeCheckpoint> =
            _sharedCheckpointEvents.asSharedFlow()
        const val DEFAULT_CHECKPOINT_INTERVAL_MS: Long = 30_000L
        const val MIN_SAVE_POSITION_MS: Long = 5_000L
        const val COMPLETION_RATIO: Float = 0.95f
        const val COMPLETION_REMAINING_MS: Long = 10_000L

        fun shouldMarkEpisodeCompleted(
            positionMs: Long,
            durationMs: Long,
        ): Boolean {
            if (durationMs <= 0L || positionMs <= 0L) return false
            val clampedPos = positionMs.coerceAtMost(durationMs)
            val remainingMs = (durationMs - clampedPos).coerceAtLeast(0L)
            val ratio = clampedPos.toFloat() / durationMs.toFloat()
            return ratio >= COMPLETION_RATIO ||
                (durationMs > COMPLETION_REMAINING_MS * 2 && remainingMs <= COMPLETION_REMAINING_MS)
        }

        fun buildEpisodeResumeProgress(
            song: Song,
            positionMs: Long,
            durationMs: Long,
            nowMs: Long,
        ): EpisodeResumeProgress? {
            if (!song.serverId.isPluginId) return null
            val meta = song.podcastEpisodeMeta ?: return null
            val effectiveDuration = maxOf(durationMs, song.durationMs).coerceAtLeast(0L)
            val safePos = if (effectiveDuration > 0L) {
                positionMs.coerceIn(0L, effectiveDuration)
            } else {
                positionMs.coerceAtLeast(0L)
            }
            val completed = shouldMarkEpisodeCompleted(safePos, effectiveDuration)
            if (!completed && safePos <= MIN_SAVE_POSITION_MS) return null
            return EpisodeResumeProgress(
                episodeId = song.id,
                podcastId = meta.podcastId,
                positionMs = if (completed && effectiveDuration > 0L) effectiveDuration else safePos,
                durationMs = effectiveDuration,
                updatedAtMs = nowMs,
                completed = completed,
            )
        }
    }
}
