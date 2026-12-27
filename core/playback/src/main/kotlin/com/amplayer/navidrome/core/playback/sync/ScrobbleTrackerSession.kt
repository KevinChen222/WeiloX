package com.amplayer.navidrome.core.playback.sync

import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.isPodcastEpisode
import com.amplayer.navidrome.core.source.PluginScrobbleItem
import com.amplayer.navidrome.core.source.PluginScrobblePolicy
import com.amplayer.navidrome.core.source.PluginScrobbleRequest
import com.amplayer.navidrome.core.source.ScrobbleEndReason
import com.amplayer.navidrome.core.source.ScrobbleEventType
import com.amplayer.navidrome.core.source.ScrobbleMediaType
import com.amplayer.navidrome.core.source.ScrobbleSourceContext
import com.amplayer.navidrome.core.source.ScrobbleSubmissionTiming
import com.amplayer.navidrome.core.source.SourceRegistry
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first

internal data class TrackScrobbleSample(
    val positionMs: Long,
    val elapsedMs: Long,
    val speed: Float,
)

internal class TrackScrobbleSession(
    val song: Song,
    val policy: PluginScrobblePolicy,
    val sourceContext: ScrobbleSourceContext?,
    initialPositionMs: Long?,
    val isOfflinePlayback: Boolean,
) {
    val mediaType: ScrobbleMediaType =
        if (song.isPodcastEpisode) ScrobbleMediaType.PODCAST_EPISODE else ScrobbleMediaType.SONG
    @Volatile
    var durationMs: Long = song.durationMs
    var startedAtEpochMs: Long? = null
    var startPositionMs: Long? = initialPositionMs
    var lastObservedPositionMs: Long = initialPositionMs ?: 0L
    var lastDiscontinuityOldPositionMs: Long? = null
    var lastSpeed: Float = 1f
    @Volatile
    var accumulatedListenMs: Double = 0.0
    var sample: TrackScrobbleSample? = null
    val isPlaying = MutableStateFlow(false)
    val nowPlayingFailures = AtomicInteger()
    @Volatile
    var submissionTriggered: Boolean = false
    var draftPersisted: Boolean = false
    var draftSessionKey: String? = null
    var lastDraftUpdateElapsedMs: Long = Long.MIN_VALUE
    var lastPodcastReportElapsedMs: Long = Long.MIN_VALUE
    var lastReportedPodcastPositionMs: Long = -1L
    var lastReportedPodcastListenMs: Double = 0.0

    fun sessionKeyFor(startedAt: Long): String = "${song.id}:$startedAt"

    fun songWithResolvedDuration(): Song =
        if (song.durationMs <= 0L && durationMs > 0L) song.copy(durationMs = durationMs) else song

    fun toSubmissionEvent(
        startedAt: Long,
        endedAt: Long?,
        endPositionMs: Long,
        eventType: ScrobbleEventType,
        endReason: ScrobbleEndReason?,
        sessionKey: String,
        isDraft: Boolean,
    ): ScrobbleSubmissionEvent = ScrobbleSubmissionEvent(
        song = songWithResolvedDuration(),
        playedAtEpochMs = startedAt,
        startedAtEpochMs = startedAt,
        endedAtEpochMs = endedAt,
        playedDurationMs = accumulatedListenMs.toLong().coerceAtLeast(0L),
        durationMs = durationMs.takeIf { it > 0L },
        startPositionMs = startPositionMs,
        endPositionMs = endPositionMs.coerceAtLeast(0L),
        playbackSpeed = lastSpeed,
        endReason = endReason,
        eventType = eventType,
        mediaType = mediaType,
        sourceContext = sourceContext,
        isOfflinePlayback = isOfflinePlayback,
        sessionKey = sessionKey,
        isDraft = isDraft,
    )
}

internal fun computeScrobbleSubmissionThresholdMs(
    durationMs: Long,
    policy: PluginScrobblePolicy = PluginScrobblePolicy.DEFAULT,
    maxThresholdMs: Long = ScrobbleTracker.MAX_SUBMISSION_THRESHOLD_MS,
): Long {
    val minListenMs = policy.effectiveMinListenSeconds * 1_000L
    val ratio = policy.effectiveMinListenRatio
    if (durationMs <= 0L) {
        return if (ratio <= 0.0) {
            minListenMs.coerceAtMost(maxThresholdMs)
        } else {
            maxThresholdMs
        }
    }
    val ratioMs = (durationMs * ratio).toLong()
    val rawThresholdMs = if (durationMs >= minListenMs) {
        maxOf(minListenMs, ratioMs)
    } else {
        if (ratioMs > 0L) ratioMs else durationMs
    }
    return minOf(rawThresholdMs, maxThresholdMs).coerceAtLeast(1L)
}

internal fun resolveScrobbleEndPositionMs(
    session: TrackScrobbleSession,
    finalPositionMs: Long?,
    endReason: ScrobbleEndReason?,
): Long {
    if (finalPositionMs != null) return finalPositionMs.coerceAtLeast(0L)
    val lastObs = session.lastObservedPositionMs
    val lastDiscOld = session.lastDiscontinuityOldPositionMs
    if (lastObs == 0L && lastDiscOld != null && lastDiscOld > 0L &&
        (endReason == null || endReason == ScrobbleEndReason.COMPLETED)
    ) {
        return lastDiscOld
    }
    return lastObs.coerceAtLeast(0L)
}

internal fun inferScrobbleEndReason(
    endPositionMs: Long,
    durationMs: Long,
    completionMarginMs: Long = 2_000L,
): ScrobbleEndReason =
    if (durationMs > 0L && endPositionMs >= (durationMs - completionMarginMs).coerceAtLeast(1L)) {
        ScrobbleEndReason.COMPLETED
    } else {
        ScrobbleEndReason.STOPPED
    }

internal fun computeScrobbleNextPollDelayMs(
    session: TrackScrobbleSession,
    song: Song,
    resolvedDurationMs: Long,
    minPollIntervalMs: Long,
    elapsedClockMs: () -> Long,
    draftRefreshIntervalMs: Long,
): Long? {
    val effectiveDurationMs = if (resolvedDurationMs > 0L) {
        if (session.durationMs != resolvedDurationMs) {
            session.durationMs = resolvedDurationMs
        }
        resolvedDurationMs
    } else {
        session.durationMs
    }
    val policy = session.policy
    if (song.isPodcastEpisode) {
        if (!policy.supportsPodcastProgress) return null
        val intervalMs = policy.effectivePodcastProgressIntervalSec * 1_000L
        val sinceLast = if (session.lastPodcastReportElapsedMs == Long.MIN_VALUE) {
            0L
        } else {
            (elapsedClockMs() - session.lastPodcastReportElapsedMs).coerceAtLeast(0L)
        }
        return (intervalMs - sinceLast).coerceAtLeast(minPollIntervalMs)
    }
    if (session.submissionTriggered) return null
    val thresholdMs = computeScrobbleSubmissionThresholdMs(effectiveDurationMs, policy)
    val remainingToThreshold = thresholdMs - session.accumulatedListenMs.toLong()
    return when {
        remainingToThreshold > 0L -> remainingToThreshold.coerceAtLeast(minPollIntervalMs)
        policy.submissionTiming == ScrobbleSubmissionTiming.TRACK_END -> {
            val sinceDraft = if (session.lastDraftUpdateElapsedMs == Long.MIN_VALUE) {
                0L
            } else {
                (elapsedClockMs() - session.lastDraftUpdateElapsedMs).coerceAtLeast(0L)
            }
            (draftRefreshIntervalMs - sinceDraft).coerceAtLeast(minPollIntervalMs)
        }
        else -> minPollIntervalMs
    }
}

internal fun resolvePodcastEndSubmissionEvent(
    session: TrackScrobbleSession,
    startedAt: Long,
    endedAt: Long,
    effectiveEndPos: Long,
    resolvedReason: ScrobbleEndReason,
    minPodcastDeltaMs: Double,
): ScrobbleSubmissionEvent? {
    val completed = resolvedReason == ScrobbleEndReason.COMPLETED ||
        PodcastResumeTracker.shouldMarkEpisodeCompleted(effectiveEndPos, session.durationMs)
    val shouldReport = completed ||
        effectiveEndPos != session.lastReportedPodcastPositionMs ||
        session.accumulatedListenMs - session.lastReportedPodcastListenMs >= minPodcastDeltaMs
    if (!shouldReport) return null
    session.submissionTriggered = completed
    val eventType = if (completed) ScrobbleEventType.ENDED else ScrobbleEventType.PROGRESS
    val finalReason = if (completed) ScrobbleEndReason.COMPLETED else resolvedReason
    val key = if (completed) {
        "podcast_ended:${session.song.id}:$startedAt"
    } else {
        "podcast_progress:${session.song.id}:$startedAt"
    }
    return session.toSubmissionEvent(
        startedAt = startedAt,
        endedAt = endedAt,
        endPositionMs = effectiveEndPos,
        eventType = eventType,
        endReason = finalReason,
        sessionKey = key,
        isDraft = false,
    )
}

internal suspend fun publishTrackNowPlaying(
    session: TrackScrobbleSession,
    sourceRegistry: SourceRegistry?,
    nowPlayingBudget: SyncRequestBudget,
    epochClockMs: () -> Long,
    isHistorySyncEnabled: (ServerId) -> Boolean,
    isAuthSatisfied: (TrackScrobbleSession) -> Boolean,
    reportNowPlayingForServer: (ServerId, Exception?) -> Unit,
    maxFailures: Int = 3,
) {
    val serverId = session.song.serverId
    if (!session.policy.supportsNowPlaying) return
    while (session.nowPlayingFailures.get() < maxFailures) {
        session.isPlaying.first { it }
        currentCoroutineContext().ensureActive()
        if (!isHistorySyncEnabled(serverId) || !isAuthSatisfied(session)) return
        if (!nowPlayingBudget.tryAcquire(serverId)) {
            delay(nowPlayingBudget.delayMs(serverId).coerceAtLeast(1L))
            continue
        }
        try {
            val registry = sourceRegistry ?: return
            val accepted = registry.scrobble(
                serverId = serverId,
                request = PluginScrobbleRequest(
                    items = listOf(
                        PluginScrobbleItem(
                            song = session.songWithResolvedDuration(),
                            playedAtEpochMs = epochClockMs(),
                            startedAtEpochMs = session.startedAtEpochMs,
                            durationMs = session.durationMs.takeIf { it > 0L },
                            startPositionMs = session.startPositionMs,
                            endPositionMs = session.lastObservedPositionMs,
                            playbackSpeed = session.lastSpeed,
                            eventType = ScrobbleEventType.NOW_PLAYING,
                            mediaType = session.mediaType,
                            sourceContext = session.sourceContext,
                            isOfflinePlayback = session.isOfflinePlayback,
                        ),
                    ),
                    submission = false,
                ),
            ).getOrThrow()
            if (!accepted) {
                throw ScrobbleRejectedFalseException("Now-playing hook returned false")
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            nowPlayingBudget.failed(serverId, failure)
            val retryable = failure.isTransientSyncFailure()
            val failures = if (retryable) session.nowPlayingFailures.incrementAndGet() else {
                session.nowPlayingFailures.set(maxFailures)
                maxFailures
            }
            if (failures == 1 || failures == maxFailures) {
                reportNowPlayingForServer(serverId, failure)
            }
            continue
        }
        nowPlayingBudget.succeeded(serverId)
        session.nowPlayingFailures.set(0)
        reportNowPlayingForServer(serverId, null)
        return
    }
}
