package com.amplayer.navidrome.core.playback.sync

import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.isPodcastEpisode
import com.amplayer.navidrome.core.source.PluginScrobbleItem
import com.amplayer.navidrome.core.source.PluginScrobbleRequest
import com.amplayer.navidrome.core.source.SourceRegistry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** Tracks one playback round. Player callbacks and samples must run on the player's looper. */
class ScrobbleTracker(
    private val sourceRegistry: SourceRegistry?,
    private val submissionSink: ScrobbleSubmissionSink,
    private val canSendNowPlaying: Flow<Boolean> = flowOf(true),
    private val epochClockMs: () -> Long = System::currentTimeMillis,
    private val elapsedClockMs: () -> Long = { TimeUnit.NANOSECONDS.toMillis(System.nanoTime()) },
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val reportNowPlaying: (Exception?) -> Unit = {},
) {
    private var activeSession: TrackScrobbleSession? = null
    private var nowPlayingJob: Job? = null
    private val nowPlayingBudget = SyncRequestBudget(maxRequests = 30, clockMs = elapsedClockMs)

    val currentAccumulatedListenMs: Long
        get() = activeSession?.accumulatedListenMs?.toLong() ?: 0L

    val hasSubmittedCurrentTrack: Boolean
        get() = activeSession?.submissionTriggered == true

    fun supportsScrobble(serverId: ServerId): Boolean =
        sourceRegistry?.capabilitiesFor(serverId)?.supportsScrobble == true

    fun onTrackSelected(song: Song) {
        onTrackEnded()
        if (supportsScrobble(song.serverId) && !song.isPodcastEpisode) {
            activeSession = TrackScrobbleSession(song)
        }
    }

    /** [wantsPlayback] stays true through rebuffering and seeks, but not through user/focus pause. */
    fun onPlaybackSample(
        positionMs: Long,
        isPlaying: Boolean,
        wantsPlayback: Boolean = isPlaying,
        durationMs: Long = 0L,
        speed: Float = 1f,
        rebasePosition: Boolean = false,
    ) {
        val session = activeSession ?: return
        if (durationMs > 0L) session.durationMs = durationMs
        val elapsedMs = elapsedClockMs()
        if (!rebasePosition) creditPlayback(session, positionMs, elapsedMs)
        session.sample = if (isPlaying) Sample(positionMs, elapsedMs, speed) else null

        session.isPlaying.value = isPlaying
        if (!wantsPlayback) {
            cancelNowPlaying()
            return
        }
        if (!isPlaying) return
        if (session.startedAtEpochMs == null) session.startedAtEpochMs = epochClockMs()
        if (nowPlayingJob == null) {
            nowPlayingJob = scope.launch {
                canSendNowPlaying.distinctUntilChanged().collectLatest { canSend ->
                    if (canSend) publishNowPlaying(session)
                }
            }
        }
    }

    /** Credit the old position and immediately rebase to the new one without counting the jump. */
    fun onPositionDiscontinuity(oldPositionMs: Long, newPositionMs: Long) {
        val session = activeSession ?: return
        val previous = session.sample ?: return
        val elapsedMs = elapsedClockMs()
        creditPlayback(session, oldPositionMs, elapsedMs)
        session.sample = previous.copy(positionMs = newPositionMs, elapsedMs = elapsedMs)
    }

    fun onTrackEnded(finalPositionMs: Long? = null) {
        val session = activeSession
        if (session != null && finalPositionMs != null) {
            creditPlayback(session, finalPositionMs, elapsedClockMs())
        }
        activeSession = null
        cancelNowPlaying()
    }

    private fun cancelNowPlaying() {
        nowPlayingJob?.cancel()
        nowPlayingJob = null
    }

    private fun creditPlayback(session: TrackScrobbleSession, positionMs: Long, elapsedMs: Long) {
        val previous = session.sample ?: return
        val positionDeltaMs = positionMs - previous.positionMs
        val elapsedDeltaMs = elapsedMs - previous.elapsedMs
        if (positionDeltaMs > 0L && elapsedDeltaMs > 0L) {
            // Count real listening time at any speed, bounded by observed media progress.
            session.accumulatedListenMs += minOf(positionDeltaMs / previous.speed.toDouble(), elapsedDeltaMs.toDouble())
        }
        val startedAt = session.startedAtEpochMs ?: return
        if (session.submissionTriggered || session.accumulatedListenMs < computeSubmissionThresholdMs(session.durationMs)) return
        session.submissionTriggered = true
        val song = session.song
        scope.launch { submissionSink.submit(song.serverId, song.id, startedAt) }
    }

    private suspend fun publishNowPlaying(session: TrackScrobbleSession) {
        val serverId = session.song.serverId
        while (session.nowPlayingFailures.get() < MAX_NOW_PLAYING_FAILURES) {
            // A buffer/seek can interrupt actual playback without ending the announcement session.
            session.isPlaying.first { it }
            currentCoroutineContext().ensureActive()
            if (!nowPlayingBudget.tryAcquire(serverId)) {
                delay(nowPlayingBudget.delayMs(serverId).coerceAtLeast(1L))
                continue
            }
            try {
                val registry = sourceRegistry ?: return
                registry.scrobble(
                    serverId = serverId,
                    request = PluginScrobbleRequest(
                        items = listOf(PluginScrobbleItem(song = session.song, playedAtEpochMs = epochClockMs())),
                        submission = false,
                    ),
                ).getOrThrow()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                nowPlayingBudget.failed(serverId, failure)
                val retryable = failure.isTransientSyncFailure()
                val failures = if (retryable) session.nowPlayingFailures.incrementAndGet() else {
                    session.nowPlayingFailures.set(MAX_NOW_PLAYING_FAILURES)
                    MAX_NOW_PLAYING_FAILURES
                }
                if (failures == 1 || failures == MAX_NOW_PLAYING_FAILURES) reportNowPlaying(failure)
                continue
            }
            nowPlayingBudget.succeeded(serverId)
            session.nowPlayingFailures.set(0)
            reportNowPlaying(null)
            return
        }
    }

    private data class Sample(val positionMs: Long, val elapsedMs: Long, val speed: Float)

    private class TrackScrobbleSession(val song: Song) {
        var durationMs = song.durationMs
        var startedAtEpochMs: Long? = null
        var accumulatedListenMs = 0.0
        var sample: Sample? = null
        val isPlaying = MutableStateFlow(false)
        val nowPlayingFailures = AtomicInteger()
        var submissionTriggered = false
    }

    companion object {
        const val MAX_SUBMISSION_THRESHOLD_MS: Long = 240_000L
        private const val MAX_NOW_PLAYING_FAILURES = 3

        fun computeSubmissionThresholdMs(durationMs: Long): Long {
            if (durationMs <= 0L) return MAX_SUBMISSION_THRESHOLD_MS
            return minOf(durationMs / 2L, MAX_SUBMISSION_THRESHOLD_MS).coerceAtLeast(1L)
        }
    }
}
