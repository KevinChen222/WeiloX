package com.amplayer.navidrome.core.playback.sync

import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.isPodcastEpisode
import com.amplayer.navidrome.core.source.PluginScrobblePolicy
import com.amplayer.navidrome.core.source.ScrobbleEndReason
import com.amplayer.navidrome.core.source.ScrobbleEventType
import com.amplayer.navidrome.core.source.ScrobbleSourceContext
import com.amplayer.navidrome.core.source.ScrobbleSubmissionTiming
import com.amplayer.navidrome.core.source.SourceRegistry
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch

/**
 * Tracks one playback round (music or podcast episode) honoring plugin [PluginScrobblePolicy],
 * global and per-server privacy toggles, crash-safe `track_end` drafts, and effective listen time
 * excluding pauses, buffering, and seek jumps. Player callbacks must run on the player's looper.
 */
class ScrobbleTracker(
    private val sourceRegistry: SourceRegistry?,
    private val submissionSink: ScrobbleSubmissionSink,
    private val canSendNowPlaying: Flow<Boolean> = flowOf(true),
    private val epochClockMs: () -> Long = System::currentTimeMillis,
    private val elapsedClockMs: () -> Long = { TimeUnit.NANOSECONDS.toMillis(System.nanoTime()) },
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val reportNowPlaying: (Exception?) -> Unit = {},
    private val reportNowPlayingForServer: (ServerId, Exception?) -> Unit = { _, err -> reportNowPlaying(err) },
    private val isHistorySyncEnabled: (ServerId) -> Boolean = { true },
    private val isAuthenticated: (ServerId) -> Boolean = { true },
    private val isOfflinePlaybackProvider: () -> Boolean = { false },
    private val activeDraftsRegistry: ScrobbleActiveDraftsRegistry = ScrobbleActiveDraftsRegistry(),
) {
    @Volatile
    private var activeSession: TrackScrobbleSession? = null
    private var nowPlayingJob: Job? = null
    private val nowPlayingBudget = SyncRequestBudget(maxRequests = 30, clockMs = elapsedClockMs)
    private val pendingSinkOpsLock = Any()
    private val pendingSinkOps = ArrayDeque<suspend () -> Unit>()
    private var sinkDrainJob: Job? = null

    val currentAccumulatedListenMs: Long
        get() = activeSession?.accumulatedListenMs?.toLong() ?: 0L

    val hasSubmittedCurrentTrack: Boolean
        get() = activeSession?.submissionTriggered == true

    fun hasActiveSessionFor(song: Song): Boolean {
        val session = activeSession ?: return false
        return session.song.serverId == song.serverId && session.song.id == song.id
    }

    fun activeSessionSnapshot(): ActiveScrobbleSessionSnapshot {
        val session = activeSession ?: return ActiveScrobbleSessionSnapshot()
        val thresholdMs = computeSubmissionThresholdMs(session.durationMs, session.policy)
        return ActiveScrobbleSessionSnapshot(
            hasActiveSession = true,
            serverId = session.song.serverId,
            accumulatedListenMs = session.accumulatedListenMs.toLong().coerceAtLeast(0L),
            thresholdMs = thresholdMs,
            submissionTriggered = session.submissionTriggered,
            submissionTiming = session.policy.submissionTiming.wireKey,
        )
    }

    fun activeDraftSessionKeys(): Set<String> = activeDraftsRegistry.snapshot()

    fun supportsScrobble(serverId: ServerId): Boolean =
        sourceRegistry?.capabilitiesFor(serverId)?.supportsScrobble == true

    fun scrobblePolicyFor(serverId: ServerId): PluginScrobblePolicy =
        sourceRegistry?.scrobblePolicyFor(serverId) ?: PluginScrobblePolicy.DEFAULT

    fun shouldTrackSong(song: Song): Boolean {
        if (!supportsScrobble(song.serverId)) return false
        val policy = scrobblePolicyFor(song.serverId)
        return !song.isPodcastEpisode || policy.supportsPodcastProgress
    }

    fun onTrackSelected(song: Song) {
        onTrackSelected(
            song = song,
            sourceContext = null,
            initialPositionMs = null,
            isOfflinePlayback = null,
        )
    }

    fun onTrackSelected(
        song: Song,
        sourceContext: ScrobbleSourceContext? = null,
        initialPositionMs: Long? = null,
        isOfflinePlayback: Boolean? = null,
    ) {
        if (activeSession != null) {
            onTrackEnded(endReason = ScrobbleEndReason.REPLACED)
        }
        if (!shouldTrackSong(song)) return
        val policy = scrobblePolicyFor(song.serverId)
        if (!isHistorySyncEnabled(song.serverId)) return
        activeSession = TrackScrobbleSession(
            song = song,
            policy = policy,
            sourceContext = sourceContext,
            initialPositionMs = initialPositionMs?.coerceAtLeast(0L),
            isOfflinePlayback = isOfflinePlayback ?: isOfflinePlaybackProvider(),
        )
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
        val serverId = session.song.serverId
        if (!isHistorySyncEnabled(serverId)) {
            abortSessionForPrivacyOptOut(session)
            return
        }
        if (durationMs > 0L) session.durationMs = durationMs
        if (speed.isFinite() && speed > 0f) session.lastSpeed = speed
        val safePos = positionMs.coerceAtLeast(0L)
        val elapsedMs = elapsedClockMs()
        if (!rebasePosition) creditListenTime(session, safePos, elapsedMs)
        evaluateProgressAndThreshold(session, safePos, elapsedMs)
        session.lastObservedPositionMs = safePos
        session.lastDiscontinuityOldPositionMs = null
        session.sample = if (isPlaying) TrackScrobbleSample(safePos, elapsedMs, session.lastSpeed) else null
        session.isPlaying.value = isPlaying

        if (!wantsPlayback) {
            cancelNowPlaying()
            if (!isPlaying) {
                onPausedSession(session, safePos, elapsedMs)
            }
            return
        }
        if (!isPlaying) return
        if (session.startedAtEpochMs == null) {
            session.startedAtEpochMs = epochClockMs()
            if (session.startPositionMs == null) session.startPositionMs = safePos
            session.lastPodcastReportElapsedMs = elapsedMs
            session.lastReportedPodcastPositionMs = safePos
        }
        if (session.policy.supportsNowPlaying &&
            isAuthSatisfied(session) &&
            nowPlayingJob == null
        ) {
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
        val previous = session.sample
        val elapsedMs = elapsedClockMs()
        val safeOld = oldPositionMs.coerceAtLeast(0L)
        val safeNew = newPositionMs.coerceAtLeast(0L)
        if (previous != null) {
            creditPlayback(session, safeOld, elapsedMs)
            session.sample = previous.copy(positionMs = safeNew, elapsedMs = elapsedMs)
        }
        session.lastDiscontinuityOldPositionMs = safeOld
        session.lastObservedPositionMs = safeNew
    }

    fun onTrackEnded(
        finalPositionMs: Long? = null,
        endReason: ScrobbleEndReason? = null,
    ) {
        val session = activeSession
        activeSession = null
        cancelNowPlaying()
        if (session == null) return

        val elapsedMs = elapsedClockMs()
        if (finalPositionMs != null) {
            val safeFinal = finalPositionMs.coerceAtLeast(0L)
            creditListenTime(session, safeFinal, elapsedMs)
            evaluateProgressAndThreshold(session, safeFinal, elapsedMs)
            session.lastObservedPositionMs = safeFinal
        } else {
            evaluateProgressAndThreshold(session, session.lastObservedPositionMs, elapsedMs)
        }
        settleSessionOnEnd(session, finalPositionMs, endReason)
    }

    /** Computes next poll delay for threshold, draft refresh, or podcast progress cadence. */
    internal fun nextPollDelayMs(
        song: Song,
        resolvedDurationMs: Long,
        minPollIntervalMs: Long,
    ): Long? {
        val session = activeSession ?: return null
        if (session.song.serverId != song.serverId || session.song.id != song.id) return null
        if (!isHistorySyncEnabled(song.serverId) || !isAuthSatisfied(session)) return null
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
        val thresholdMs = computeSubmissionThresholdMs(effectiveDurationMs, policy)
        val remainingToThreshold = thresholdMs - session.accumulatedListenMs.toLong()
        return when {
            remainingToThreshold > 0L -> remainingToThreshold.coerceAtLeast(minPollIntervalMs)
            policy.submissionTiming == ScrobbleSubmissionTiming.TRACK_END -> {
                val sinceDraft = if (session.lastDraftUpdateElapsedMs == Long.MIN_VALUE) {
                    0L
                } else {
                    (elapsedClockMs() - session.lastDraftUpdateElapsedMs).coerceAtLeast(0L)
                }
                (DRAFT_REFRESH_INTERVAL_MS - sinceDraft).coerceAtLeast(minPollIntervalMs)
            }
            else -> minPollIntervalMs
        }
    }

    private fun abortSessionForPrivacyOptOut(session: TrackScrobbleSession) {
        if (activeSession === session) {
            activeSession = null
        }
        cancelNowPlaying()
        session.sample = null
        session.isPlaying.value = false
        session.draftSessionKey?.let { key ->
            val hadDraft = session.draftPersisted
            session.draftPersisted = false
            session.draftSessionKey = null
            if (hadDraft) {
                enqueueSinkOp {
                    try {
                        submissionSink.deleteDraft(session.song.serverId, key)
                    } finally {
                        activeDraftsRegistry.remove(key)
                    }
                }
            } else {
                activeDraftsRegistry.remove(key)
            }
        }
    }

    private fun onPausedSession(session: TrackScrobbleSession, positionMs: Long, elapsedMs: Long) {
        val startedAt = session.startedAtEpochMs ?: return
        if (!isHistorySyncEnabled(session.song.serverId) || !isAuthSatisfied(session)) return
        if (session.song.isPodcastEpisode && session.policy.supportsPodcastProgress) {
            val posChanged = positionMs != session.lastReportedPodcastPositionMs
            val listenedMore = session.accumulatedListenMs - session.lastReportedPodcastListenMs >= MIN_PODCAST_DELTA_MS
            if (posChanged || listenedMore) {
                emitPodcastProgress(session, startedAt, positionMs, elapsedMs, endReason = null)
            }
        } else if (session.policy.submissionTiming == ScrobbleSubmissionTiming.TRACK_END &&
            session.draftPersisted &&
            session.lastDraftUpdateElapsedMs != elapsedMs
        ) {
            persistTrackEndDraft(session, startedAt, positionMs, elapsedMs)
        }
    }

    private fun settleSessionOnEnd(
        session: TrackScrobbleSession,
        finalPositionMs: Long?,
        endReason: ScrobbleEndReason?,
    ) {
        val draftKey = session.draftSessionKey
        val serverId = session.song.serverId
        if (!isHistorySyncEnabled(serverId)) {
            if (draftKey != null && session.draftPersisted) {
                enqueueSinkOp {
                    try {
                        submissionSink.deleteDraft(serverId, draftKey)
                    } finally {
                        activeDraftsRegistry.remove(draftKey)
                    }
                }
            } else if (draftKey != null) {
                activeDraftsRegistry.remove(draftKey)
            }
            return
        }
        val startedAt = session.startedAtEpochMs
        if (startedAt == null || !isAuthSatisfied(session)) {
            if (draftKey != null) activeDraftsRegistry.remove(draftKey)
            return
        }

        val effectiveEndPos = resolveScrobbleEndPositionMs(session, finalPositionMs, endReason)
        val resolvedReason = endReason ?: inferScrobbleEndReason(effectiveEndPos, session.durationMs)
        val endedAt = epochClockMs()

        if (session.song.isPodcastEpisode && session.policy.supportsPodcastProgress) {
            if (draftKey != null) activeDraftsRegistry.remove(draftKey)
            val completed = resolvedReason == ScrobbleEndReason.COMPLETED ||
                PodcastResumeTracker.shouldMarkEpisodeCompleted(effectiveEndPos, session.durationMs)
            val eventType = if (completed) ScrobbleEventType.ENDED else ScrobbleEventType.PROGRESS
            val finalReason = if (completed) ScrobbleEndReason.COMPLETED else resolvedReason
            val key = if (completed) {
                "podcast_ended:${session.song.id}:$startedAt"
            } else {
                "podcast_progress:${session.song.id}:$startedAt"
            }
            val shouldReport = completed ||
                effectiveEndPos != session.lastReportedPodcastPositionMs ||
                session.accumulatedListenMs - session.lastReportedPodcastListenMs >= MIN_PODCAST_DELTA_MS
            if (shouldReport) {
                session.submissionTriggered = completed
                val event = buildEvent(
                    session = session,
                    startedAt = startedAt,
                    endedAt = endedAt,
                    endPositionMs = effectiveEndPos,
                    eventType = eventType,
                    endReason = finalReason,
                    sessionKey = key,
                    isDraft = false,
                )
                enqueueSinkOp { submissionSink.submitEvent(event) }
            }
            return
        }

        if (session.policy.submissionTiming != ScrobbleSubmissionTiming.TRACK_END || session.submissionTriggered) {
            if (draftKey != null) activeDraftsRegistry.remove(draftKey)
            return
        }
        val thresholdMs = computeSubmissionThresholdMs(session.durationMs, session.policy)
        if (session.accumulatedListenMs < thresholdMs && !session.draftPersisted) {
            if (draftKey != null) activeDraftsRegistry.remove(draftKey)
            return
        }
        session.submissionTriggered = true
        val event = buildEvent(
            session = session,
            startedAt = startedAt,
            endedAt = endedAt,
            endPositionMs = effectiveEndPos,
            eventType = ScrobbleEventType.ENDED,
            endReason = resolvedReason,
            sessionKey = session.sessionKeyFor(startedAt),
            isDraft = false,
        )
        enqueueSinkOp {
            try {
                submissionSink.submitEvent(event)
            } finally {
                if (draftKey != null) activeDraftsRegistry.remove(draftKey)
            }
        }
    }

    private fun cancelNowPlaying() {
        nowPlayingJob?.cancel()
        nowPlayingJob = null
    }

    private fun creditPlayback(session: TrackScrobbleSession, positionMs: Long, elapsedMs: Long) {
        creditListenTime(session, positionMs, elapsedMs)
        evaluateProgressAndThreshold(session, positionMs, elapsedMs)
    }

    private fun creditListenTime(session: TrackScrobbleSession, positionMs: Long, elapsedMs: Long) {
        val previous = session.sample ?: return
        val positionDeltaMs = positionMs - previous.positionMs
        val elapsedDeltaMs = elapsedMs - previous.elapsedMs
        if (positionDeltaMs > 0L && elapsedDeltaMs > 0L) {
            // Count real listening time at any speed, bounded by observed media progress.
            session.accumulatedListenMs += minOf(positionDeltaMs / previous.speed.toDouble(), elapsedDeltaMs.toDouble())
        }
    }

    private fun evaluateProgressAndThreshold(session: TrackScrobbleSession, positionMs: Long, elapsedMs: Long) {
        val startedAt = session.startedAtEpochMs ?: return
        if (!isHistorySyncEnabled(session.song.serverId) || !isAuthSatisfied(session)) return

        if (session.song.isPodcastEpisode && session.policy.supportsPodcastProgress) {
            val intervalMs = session.policy.effectivePodcastProgressIntervalSec * 1_000L
            if (session.lastPodcastReportElapsedMs != Long.MIN_VALUE &&
                (elapsedMs - session.lastPodcastReportElapsedMs) >= intervalMs &&
                session.accumulatedListenMs - session.lastReportedPodcastListenMs >= MIN_PODCAST_DELTA_MS
            ) {
                emitPodcastProgress(session, startedAt, positionMs, elapsedMs, endReason = null)
            }
            return
        }

        val thresholdMs = computeSubmissionThresholdMs(session.durationMs, session.policy)
        if (session.accumulatedListenMs < thresholdMs) return

        when (session.policy.submissionTiming) {
            ScrobbleSubmissionTiming.THRESHOLD -> {
                if (session.submissionTriggered) return
                session.submissionTriggered = true
                val event = buildEvent(
                    session = session,
                    startedAt = startedAt,
                    endedAt = null,
                    endPositionMs = positionMs.coerceAtLeast(0L),
                    eventType = ScrobbleEventType.THRESHOLD,
                    endReason = null,
                    sessionKey = session.sessionKeyFor(startedAt),
                    isDraft = false,
                )
                enqueueSinkOp { submissionSink.submitEvent(event) }
            }
            ScrobbleSubmissionTiming.TRACK_END -> {
                if (session.submissionTriggered) return
                val shouldRefresh = !session.draftPersisted ||
                    (elapsedMs - session.lastDraftUpdateElapsedMs) >= DRAFT_REFRESH_INTERVAL_MS
                if (shouldRefresh) {
                    persistTrackEndDraft(session, startedAt, positionMs, elapsedMs)
                }
            }
        }
    }

    private fun persistTrackEndDraft(
        session: TrackScrobbleSession,
        startedAt: Long,
        positionMs: Long,
        elapsedMs: Long,
    ) {
        val key = session.sessionKeyFor(startedAt)
        session.draftPersisted = true
        session.draftSessionKey = key
        session.lastDraftUpdateElapsedMs = elapsedMs
        activeDraftsRegistry.add(key)
        val draft = session.toSubmissionEvent(
            startedAt = startedAt,
            endedAt = epochClockMs(),
            endPositionMs = positionMs.coerceAtLeast(0L),
            eventType = ScrobbleEventType.ENDED,
            endReason = ScrobbleEndReason.STOPPED,
            sessionKey = key,
            isDraft = true,
        )
        enqueueSinkOp { submissionSink.upsertDraft(draft) }
    }

    private fun emitPodcastProgress(
        session: TrackScrobbleSession,
        startedAt: Long,
        positionMs: Long,
        elapsedMs: Long,
        endReason: ScrobbleEndReason?,
    ) {
        session.lastPodcastReportElapsedMs = elapsedMs
        session.lastReportedPodcastPositionMs = positionMs.coerceAtLeast(0L)
        session.lastReportedPodcastListenMs = session.accumulatedListenMs
        val event = session.toSubmissionEvent(
            startedAt = startedAt,
            endedAt = epochClockMs(),
            endPositionMs = positionMs.coerceAtLeast(0L),
            eventType = ScrobbleEventType.PROGRESS,
            endReason = endReason,
            sessionKey = "podcast_progress:${session.song.id}:$startedAt",
            isDraft = false,
        )
        enqueueSinkOp { submissionSink.submitEvent(event) }
    }

    private fun enqueueSinkOp(op: suspend () -> Unit) {
        val jobToStart: Job? = synchronized(pendingSinkOpsLock) {
            pendingSinkOps.addLast(op)
            val existing = sinkDrainJob
            if (existing == null || existing.isCompleted) {
                scope.launch(start = CoroutineStart.LAZY) { drainSinkOps() }.also {
                    sinkDrainJob = it
                }
            } else {
                null
            }
        }
        jobToStart?.start()
    }

    private suspend fun drainSinkOps() {
        val selfJob = currentCoroutineContext()[Job]
        try {
            while (true) {
                val next = synchronized(pendingSinkOpsLock) {
                    if (pendingSinkOps.isEmpty()) {
                        if (sinkDrainJob === selfJob) {
                            sinkDrainJob = null
                        }
                        return
                    }
                    pendingSinkOps.removeFirst()
                }
                try {
                    next()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Submission sink owns persistence retries; keep draining queued follow-up ops.
                }
            }
        } finally {
            synchronized(pendingSinkOpsLock) {
                if (sinkDrainJob === selfJob) {
                    sinkDrainJob = null
                }
            }
        }
    }

    private fun buildEvent(
        session: TrackScrobbleSession,
        startedAt: Long,
        endedAt: Long?,
        endPositionMs: Long,
        eventType: ScrobbleEventType,
        endReason: ScrobbleEndReason?,
        sessionKey: String,
        isDraft: Boolean,
    ): ScrobbleSubmissionEvent = session.toSubmissionEvent(
        startedAt = startedAt,
        endedAt = endedAt,
        endPositionMs = endPositionMs,
        eventType = eventType,
        endReason = endReason,
        sessionKey = sessionKey,
        isDraft = isDraft,
    )

    private fun isAuthSatisfied(session: TrackScrobbleSession): Boolean =
        !session.policy.requiresAuth || isAuthenticated(session.song.serverId)

    private suspend fun publishNowPlaying(session: TrackScrobbleSession) {
        publishTrackNowPlaying(
            session = session,
            sourceRegistry = sourceRegistry,
            nowPlayingBudget = nowPlayingBudget,
            epochClockMs = epochClockMs,
            isHistorySyncEnabled = isHistorySyncEnabled,
            isAuthSatisfied = ::isAuthSatisfied,
            reportNowPlayingForServer = reportNowPlayingForServer,
            maxFailures = MAX_NOW_PLAYING_FAILURES,
        )
    }

    companion object {
        const val MAX_SUBMISSION_THRESHOLD_MS: Long = 240_000L
        const val DRAFT_REFRESH_INTERVAL_MS: Long = 15_000L
        private const val MAX_NOW_PLAYING_FAILURES = 3
        private const val MIN_PODCAST_DELTA_MS = 1_000.0

        fun computeSubmissionThresholdMs(
            durationMs: Long,
            policy: PluginScrobblePolicy = PluginScrobblePolicy.DEFAULT,
        ): Long = computeScrobbleSubmissionThresholdMs(
            durationMs = durationMs,
            policy = policy,
            maxThresholdMs = MAX_SUBMISSION_THRESHOLD_MS,
        )
    }
}
