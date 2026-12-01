package com.amplayer.navidrome.core.playback.sync

import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.subsonic.SubsonicApiClient
import com.amplayer.navidrome.core.subsonic.SubsonicApiException
import com.amplayer.navidrome.core.subsonic.network.SubsonicHttpStatusException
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
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException

/** Tracks one playback round. Player callbacks and samples must run on the player's looper. */
class ScrobbleTracker(
    private val subsonicApiClient: SubsonicApiClient,
    private val submissionSink: ScrobbleSubmissionSink,
    private val canSendNowPlaying: Flow<Boolean> = flowOf(true),
    private val epochClockMs: () -> Long = System::currentTimeMillis,
    private val elapsedClockMs: () -> Long = { TimeUnit.NANOSECONDS.toMillis(System.nanoTime()) },
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val reportNowPlaying: (Exception?) -> Unit = {},
) {
    private var activeSession: TrackScrobbleSession? = null
    private var nowPlayingJob: Job? = null

    val currentAccumulatedListenMs: Long
        get() = activeSession?.accumulatedListenMs?.toLong() ?: 0L

    val hasSubmittedCurrentTrack: Boolean
        get() = activeSession?.submissionTriggered == true

    fun onTrackSelected(song: Song) {
        onTrackEnded()
        if (!song.serverId.isLocalFolderId) activeSession = TrackScrobbleSession(song)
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
        var retryDelayMs = INITIAL_NOW_PLAYING_BACKOFF_MS
        while (true) {
            // A buffer/seek can interrupt actual playback without ending the announcement session.
            session.isPlaying.first { it }
            currentCoroutineContext().ensureActive()
            try {
                subsonicApiClient.scrobble(
                    serverId = session.song.serverId,
                    songIds = listOf(session.song.id),
                    timesEpochMs = listOf(epochClockMs()),
                    submission = false,
                )
                reportNowPlaying(null)
                return
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                val retryable = failure.isRetryableNowPlayingFailure()
                if (retryDelayMs == INITIAL_NOW_PLAYING_BACKOFF_MS || !retryable) reportNowPlaying(failure)
                if (!retryable) return
                delay(retryDelayMs)
                retryDelayMs = (retryDelayMs * 2).coerceAtMost(MAX_NOW_PLAYING_BACKOFF_MS)
            }
        }
    }

    private fun Exception.isRetryableNowPlayingFailure(): Boolean = when (this) {
        is SSLHandshakeException, is SSLPeerUnverifiedException -> false
        is SubsonicHttpStatusException -> statusCode.isRetryableHttpStatus()
        is IOException -> true
        is SubsonicApiException -> httpStatusCode?.isRetryableHttpStatus() == true
        else -> false
    }

    private fun Int.isRetryableHttpStatus(): Boolean = this == 408 || this == 429 || this in 500..599

    private data class Sample(val positionMs: Long, val elapsedMs: Long, val speed: Float)

    private class TrackScrobbleSession(val song: Song) {
        var durationMs = song.durationMs
        var startedAtEpochMs: Long? = null
        var accumulatedListenMs = 0.0
        var sample: Sample? = null
        val isPlaying = MutableStateFlow(false)
        var submissionTriggered = false
    }

    companion object {
        const val MAX_SUBMISSION_THRESHOLD_MS: Long = 240_000L
        private const val INITIAL_NOW_PLAYING_BACKOFF_MS: Long = 1_000L
        private const val MAX_NOW_PLAYING_BACKOFF_MS: Long = 30_000L

        fun computeSubmissionThresholdMs(durationMs: Long): Long {
            if (durationMs <= 0L) return MAX_SUBMISSION_THRESHOLD_MS
            return minOf(durationMs / 2L, MAX_SUBMISSION_THRESHOLD_MS).coerceAtLeast(1L)
        }
    }
}
