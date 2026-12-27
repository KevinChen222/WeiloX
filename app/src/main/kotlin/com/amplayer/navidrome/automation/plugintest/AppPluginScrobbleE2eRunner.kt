package com.amplayer.navidrome.automation.plugintest

import com.amplayer.navidrome.core.automation.plugintest.PluginPlaybackTestSpi
import com.amplayer.navidrome.core.automation.plugintest.ScrobbleAutomationRedactor
import com.amplayer.navidrome.core.automation.plugintest.ScrobbleE2eFinishMode
import com.amplayer.navidrome.core.automation.plugintest.ScrobbleE2eOutcome
import com.amplayer.navidrome.core.automation.plugintest.ScrobbleE2eRequest
import com.amplayer.navidrome.core.automation.session.MonotonicClock
import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.database.SyncMutationRepository
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.playback.PlaybackController
import com.amplayer.navidrome.core.playback.PlaybackSettings
import com.amplayer.navidrome.core.playback.sync.ScrobbleDiagnostics
import com.amplayer.navidrome.core.playback.sync.ScrobbleOutboxFlusher
import com.amplayer.navidrome.core.playback.sync.ScrobbleTracker
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestContractCheck
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestRootCauseCategory
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Drives the real host playback-to-scrobble chain with optional fast-seek near track end,
 * natural/skip/stop track completion, immediate outbox flush, and `NonCancellable` restore of
 * `STREAM_MUSIC` volume and prior playback context.
 */
internal class AppPluginScrobbleE2eRunner(
    private val playbackController: PlaybackController,
    private val settingsProvider: suspend () -> PlaybackSettings,
    private val scrobbleDiagnostics: ScrobbleDiagnostics,
    private val scrobbleTracker: ScrobbleTracker,
    private val syncMutationRepository: SyncMutationRepository,
    private val scrobbleOutboxFlusher: ScrobbleOutboxFlusher,
    private val playbackTestSpi: PluginPlaybackTestSpi,
    private val streamMusicMuteGuard: TestStreamMusicMuteGuard,
    private val clock: MonotonicClock,
    private val pollIntervalMs: Long = DEFAULT_POLL_INTERVAL_MS,
    private val postEndSettleMs: Long = DEFAULT_POST_END_SETTLE_MS,
) {

    suspend fun run(request: ScrobbleE2eRequest): ScrobbleE2eOutcome {
        val startMono = clock.elapsedRealtimeMillis()
        val guarded = streamMusicMuteGuard.withMutedIfRequested(request.muteDuringTest) {
            runInsideMute(request, startMono)
        }
        return guarded.value.copy(
            muteApplied = guarded.muteApplied,
            volumeRestored = guarded.volumeRestored,
            durationMs = (clock.elapsedRealtimeMillis() - startMono).coerceAtLeast(0L),
        ).redacted()
    }

    private suspend fun runInsideMute(
        request: ScrobbleE2eRequest,
        startMono: Long,
    ): ScrobbleE2eOutcome {
        val song = resolveE2eSong(request) ?: return ScrobbleE2eOutcome(
            ok = false,
            serverId = request.serverId,
            finishMode = request.finishMode.wireName,
            failedStage = "track_resolution",
            rootCauseCategory = PluginTestRootCauseCategory.CONTRACT_MISMATCH,
            actual = "No track provided; pass entityRef, songId + serverId/pluginId, or have an active current song",
        )
        val serverId = song.serverId
        val settings = settingsProvider()
        if (!scrobbleTracker.supportsScrobble(serverId)) {
            return ScrobbleE2eOutcome(
                ok = false,
                serverId = serverId.value,
                finishMode = request.finishMode.wireName,
                failedStage = "scrobble_capability",
                rootCauseCategory = PluginTestRootCauseCategory.CONTRACT_MISMATCH,
                actual = "Server '${serverId.value}' does not advertise supportsScrobble=true",
            )
        }
        if (!settings.isScrobbleSyncEnabledFor(serverId)) {
            return ScrobbleE2eOutcome(
                ok = false,
                serverId = serverId.value,
                finishMode = request.finishMode.wireName,
                failedStage = "scrobble_disabled",
                rootCauseCategory = PluginTestRootCauseCategory.CONTRACT_MISMATCH,
                actual = "Scrobble history sync is disabled globally or for '${serverId.value}'",
            )
        }

        val snapshot = if (request.restorePlaybackContext) {
            runSuspendCatching { playbackTestSpi.capturePlaybackContext() }.getOrNull()
        } else {
            null
        }
        var contextRestored = false
        val outcome = try {
            executeBody(request, song, startMono)
        } finally {
            if (snapshot != null) {
                withContext(NonCancellable) {
                    contextRestored = runSuspendCatching { playbackTestSpi.restorePlaybackContext(snapshot) }.getOrDefault(false)
                }
            }
        }
        return outcome.copy(playbackContextRestored = contextRestored)
    }

    private suspend fun executeBody(
        request: ScrobbleE2eRequest,
        song: Song,
        startMono: Long,
    ): ScrobbleE2eOutcome {
        val serverId = song.serverId
        val totalBudgetMs = request.timeoutMs.coerceIn(500L, ScrobbleE2eRequest.MAX_TIMEOUT_MS)
        val pendingBefore = runSuspendCatching { syncMutationRepository.countPendingScrobbles(serverId) }.getOrDefault(0)
        val quarantinedBefore = runSuspendCatching { syncMutationRepository.countQuarantinedScrobbles(serverId) }.getOrDefault(0)
        val diagBefore = scrobbleDiagnostics.snapshotFor(serverId)
        val deliveredBefore = diagBefore.deliveredItemsCount
        val queuedBefore = diagBefore.queuedItemsCount

        val dispatchResult = runSuspendCatching {
            playbackController.connect()
            playbackController.clearError()
            playbackController.playSongs(songs = listOf(song), startIndex = 0, shuffle = false)
        }
        if (dispatchResult.isFailure) {
            return failureOutcome(
                request, serverId, pendingBefore, deliveredBefore,
                stage = "playback_dispatch",
                actual = "Failed to start playback: ${dispatchResult.exceptionOrNull()?.javaClass?.simpleName}",
            )
        }

        val startWaitMs = totalBudgetMs.coerceAtMost(PLAYBACK_START_TIMEOUT_MS)
        val startedState = withTimeoutOrNull(startWaitMs) {
            playbackController.playbackState.firstOrNull { state ->
                state.errorMessage != null ||
                    state.errorPluginCode != null ||
                    (state.currentSong?.id == song.id && state.isPlaying)
            }
        } ?: playbackController.playbackState.value

        if (startedState.errorMessage != null || startedState.errorPluginCode != null) {
            return failureOutcome(
                request, serverId, pendingBefore, deliveredBefore,
                stage = "playback_start",
                actual = startedState.errorPluginCode?.name ?: startedState.errorMessage,
            )
        }
        val playingObserved = startedState.currentSong?.id == song.id && startedState.isPlaying
        if (!playingObserved) {
            return failureOutcome(
                request, serverId, pendingBefore, deliveredBefore,
                stage = "playback_start_timeout",
                actual = "Track did not enter playing state within ${startWaitMs}ms",
            )
        }

        val listenStats = observeListenWindow(request, serverId, startMono, totalBudgetMs)
        val finishStats = driveTrackFinish(request, song, serverId, startMono, totalBudgetMs, listenStats)

        val settleDeadline = clock.elapsedRealtimeMillis() + postEndSettleMs
        while (clock.elapsedRealtimeMillis() < settleDeadline) {
            val diagNow = scrobbleDiagnostics.snapshotFor(serverId)
            val pendingNow = runSuspendCatching { syncMutationRepository.countPendingScrobbles(serverId) }.getOrDefault(0)
            if (diagNow.deliveredItemsCount > deliveredBefore || diagNow.queuedItemsCount > queuedBefore || pendingNow > pendingBefore) {
                break
            }
            delay(pollIntervalMs.coerceAtMost(25L))
        }

        val flushOutcome = if (request.flushAfterEnd) {
            scrobbleOutboxFlusher.flush(listOf(serverId)).wireName
        } else {
            null
        }

        val pendingAfter = runSuspendCatching { syncMutationRepository.countPendingScrobbles(serverId) }.getOrDefault(0)
        val quarantinedAfter = runSuspendCatching { syncMutationRepository.countQuarantinedScrobbles(serverId) }.getOrDefault(0)
        val diagAfter = scrobbleDiagnostics.snapshotFor(serverId)
        val deliveredAfter = diagAfter.deliveredItemsCount
        val queuedDelta = (diagAfter.queuedItemsCount - queuedBefore).coerceAtLeast(0L)
        val deliveredDelta = (deliveredAfter - deliveredBefore).coerceAtLeast(0L)
        val quarantinedDelta = (quarantinedAfter - quarantinedBefore).coerceAtLeast(0)
        val thresholdReached = finishStats.submissionTriggered ||
            (finishStats.thresholdMs > 0L && finishStats.accumulatedListenMs >= finishStats.thresholdMs) ||
            queuedDelta > 0L ||
            deliveredDelta > 0L
        val scrobbleRecorded = finishStats.submissionTriggered || queuedDelta > 0L || deliveredDelta > 0L || pendingAfter > pendingBefore
        val deliverySatisfied = if (request.requireDelivery) deliveredDelta > 0L else scrobbleRecorded

        val checks = buildList {
            add(PluginTestContractCheck("scrobble_e2e_playing", true, "playingObserved=true", "playingObserved=true"))
            add(PluginTestContractCheck("scrobble_e2e_recorded", scrobbleRecorded, "scrobble queued or delivered", "queuedDelta=$queuedDelta, deliveredDelta=$deliveredDelta, pendingAfter=$pendingAfter"))
            if (request.requireDelivery) {
                add(PluginTestContractCheck("scrobble_e2e_delivered", deliveredDelta > 0L, "deliveredDelta >= 1", "deliveredDelta=$deliveredDelta, lastOutcome=${diagAfter.lastOutcome}"))
            }
        }
        val hints = buildList {
            if (!thresholdReached && finishStats.thresholdMs > 0L) {
                add("Accumulated listen time (${finishStats.accumulatedListenMs}ms) did not reach threshold (${finishStats.thresholdMs}ms); increase listenMs/timeoutMs or use a shorter track")
            }
            if (request.requireDelivery && deliveredDelta == 0L && diagAfter.lastFailureCode != null) {
                add("Scrobble delivery failed with code '${diagAfter.lastFailureCode}'; inspect plugin.logs for details")
            }
        }
        val ok = deliverySatisfied && checks.all { it.passed }
        val failedStage = when {
            ok -> null
            !scrobbleRecorded -> "scrobble_not_recorded"
            request.requireDelivery && deliveredDelta == 0L -> "scrobble_delivery"
            else -> "scrobble_e2e"
        }

        return ScrobbleE2eOutcome(
            ok = ok,
            serverId = serverId.value,
            finishMode = request.finishMode.wireName,
            playingObserved = true,
            fastSeekPerformed = finishStats.fastSeekPerformed,
            trackEndedObserved = finishStats.trackEndedObserved,
            accumulatedListenMs = finishStats.accumulatedListenMs,
            thresholdMs = finishStats.thresholdMs,
            thresholdReached = thresholdReached,
            submissionTriggered = finishStats.submissionTriggered || deliveredDelta > 0L || queuedDelta > 0L,
            pendingBefore = pendingBefore,
            pendingAfter = pendingAfter,
            queuedDelta = queuedDelta,
            deliveredBefore = deliveredBefore,
            deliveredAfter = deliveredAfter,
            deliveredDelta = deliveredDelta,
            quarantinedDelta = quarantinedDelta,
            flushAttempted = request.flushAfterEnd,
            flushOutcome = flushOutcome,
            lastOutcome = diagAfter.lastOutcome,
            lastError = diagAfter.lastFailureCode ?: ScrobbleAutomationRedactor.redactOptional(diagAfter.lastFailureMessage),
            failedStage = failedStage,
            rootCauseCategory = if (ok) null else PluginTestRootCauseCategory.PLAYBACK_ENGINE_ERROR,
            actual = "playing=true, fastSeek=${finishStats.fastSeekPerformed}, ended=${finishStats.trackEndedObserved}, deliveredDelta=$deliveredDelta, pendingAfter=$pendingAfter, outcome=${diagAfter.lastOutcome}",
            contractChecks = checks,
            verifiableFixHints = hints,
        )
    }

    private data class ListenProgress(
        val accumulatedListenMs: Long,
        val thresholdMs: Long,
        val submissionTriggered: Boolean,
        val fastSeekPerformed: Boolean = false,
        val trackEndedObserved: Boolean = false,
    )

    private suspend fun observeListenWindow(
        request: ScrobbleE2eRequest,
        serverId: ServerId,
        startMono: Long,
        totalBudgetMs: Long,
    ): ListenProgress {
        var maxListenMs = 0L
        var thresholdMs = 0L
        var submitted = false
        val listenStartMono = clock.elapsedRealtimeMillis()
        val finishReserveMs = when (request.finishMode) {
            ScrobbleE2eFinishMode.NATURAL -> (request.fastSeekBeforeEndMs + 3_000L).coerceAtMost(totalBudgetMs / 2L)
            ScrobbleE2eFinishMode.SKIP, ScrobbleE2eFinishMode.STOP -> 2_000L.coerceAtMost(totalBudgetMs / 3L)
            ScrobbleE2eFinishMode.NONE -> 1_000L.coerceAtMost(totalBudgetMs / 4L)
        }
        val deadline = startMono + (totalBudgetMs - finishReserveMs).coerceAtLeast(200L)

        while (clock.elapsedRealtimeMillis() < deadline) {
            val state = playbackController.playbackState.value
            if (state.errorMessage != null || state.errorPluginCode != null) break
            val snap = scrobbleTracker.activeSessionSnapshot()
            if (snap.hasActiveSession && snap.serverId == serverId) {
                maxListenMs = maxOf(maxListenMs, snap.accumulatedListenMs)
                if (snap.thresholdMs > 0L) thresholdMs = snap.thresholdMs
                if (snap.submissionTriggered) submitted = true
            }
            val elapsed = (clock.elapsedRealtimeMillis() - listenStartMono).coerceAtLeast(0L)
            val explicitListenMs = request.listenMs
            val done = submitted ||
                (explicitListenMs != null && elapsed >= explicitListenMs) ||
                (explicitListenMs == null && thresholdMs > 0L && maxListenMs >= thresholdMs)
            if (done) break
            delay(pollIntervalMs)
        }
        return ListenProgress(maxListenMs, thresholdMs, submitted)
    }

    private suspend fun driveTrackFinish(
        request: ScrobbleE2eRequest,
        song: Song,
        serverId: ServerId,
        startMono: Long,
        totalBudgetMs: Long,
        prior: ListenProgress,
    ): ListenProgress {
        var maxListenMs = prior.accumulatedListenMs
        var thresholdMs = prior.thresholdMs
        var submitted = prior.submissionTriggered
        var fastSeekPerformed = false
        var trackEndedObserved = false
        val remainingMs = (startMono + totalBudgetMs - clock.elapsedRealtimeMillis()).coerceAtLeast(300L)

        when (request.finishMode) {
            ScrobbleE2eFinishMode.NATURAL -> {
                val cur = playbackController.playbackState.value
                if (request.fastSeekBeforeEndMs > 0L && cur.durationMs > request.fastSeekBeforeEndMs + 500L) {
                    val targetPos = (cur.durationMs - request.fastSeekBeforeEndMs).coerceAtLeast(cur.positionMs)
                    playbackController.seekTo(targetPos)
                    fastSeekPerformed = true
                }
                val endDeadline = clock.elapsedRealtimeMillis() + remainingMs
                while (clock.elapsedRealtimeMillis() < endDeadline) {
                    val s = playbackController.playbackState.value
                    val snap = scrobbleTracker.activeSessionSnapshot()
                    if (snap.hasActiveSession && snap.serverId == serverId) {
                        maxListenMs = maxOf(maxListenMs, snap.accumulatedListenMs)
                        if (snap.thresholdMs > 0L) thresholdMs = snap.thresholdMs
                        if (snap.submissionTriggered) submitted = true
                    }
                    val ended = !scrobbleTracker.hasActiveSessionFor(song) ||
                        (!s.isPlaying && (s.currentSong?.id != song.id || (s.durationMs > 0L && s.positionMs >= s.durationMs - 1_500L)))
                    if (ended) {
                        trackEndedObserved = true
                        break
                    }
                    delay(pollIntervalMs)
                }
            }
            ScrobbleE2eFinishMode.SKIP -> {
                playbackController.skipToNext()
                val skipped = withTimeoutOrNull(remainingMs.coerceAtMost(1_500L)) {
                    playbackController.playbackState.firstOrNull { s ->
                        s.currentSong?.id != song.id || !s.isPlaying
                    }
                } != null
                if (!skipped && scrobbleTracker.hasActiveSessionFor(song)) {
                    playbackController.stopAndClearQueue()
                }
                trackEndedObserved = true
            }
            ScrobbleE2eFinishMode.STOP -> {
                playbackController.stopAndClearQueue()
                withTimeoutOrNull(remainingMs.coerceAtMost(1_500L)) {
                    playbackController.playbackState.firstOrNull { !it.isPlaying }
                }
                trackEndedObserved = true
            }
            ScrobbleE2eFinishMode.NONE -> Unit
        }
        return ListenProgress(maxListenMs, thresholdMs, submitted, fastSeekPerformed, trackEndedObserved)
    }

    private fun resolveE2eSong(request: ScrobbleE2eRequest): Song? {
        request.resolvedTrack?.let { track ->
            return Song(
                id = track.entityId,
                serverId = ServerId(track.serverId),
                title = track.title.ifBlank { track.entityId },
                displayArtist = track.subtitle.orEmpty(),
                sourcePayloadJson = track.sourcePayloadJson,
            )
        }
        val songId = request.songId?.trim()?.takeIf { it.isNotEmpty() }
        val serverId = request.serverId?.trim()?.takeIf { it.isNotEmpty() }
            ?: request.pluginId?.trim()?.takeIf { it.isNotEmpty() }?.let { if (it.startsWith("plugin:")) it else "plugin:$it" }
        if (songId != null && serverId != null) {
            val fromQueue = playbackController.playbackState.value.queueSnapshot.items
                .map { it.song }
                .firstOrNull { it.id == songId && it.serverId.value == serverId }
            return fromQueue ?: Song(id = songId, serverId = ServerId(serverId), title = songId, displayArtist = "")
        }
        val activeSong = playbackController.playbackState.value.currentSong ?: return null
        if (serverId != null && activeSong.serverId.value != serverId) return null
        return activeSong
    }

    private fun failureOutcome(
        request: ScrobbleE2eRequest,
        serverId: ServerId,
        pendingBefore: Int,
        deliveredBefore: Long,
        stage: String,
        actual: String?,
    ): ScrobbleE2eOutcome = ScrobbleE2eOutcome(
        ok = false,
        serverId = serverId.value,
        finishMode = request.finishMode.wireName,
        pendingBefore = pendingBefore,
        deliveredBefore = deliveredBefore,
        failedStage = stage,
        rootCauseCategory = PluginTestRootCauseCategory.PLAYBACK_ENGINE_ERROR,
        actual = actual,
    )

    companion object {
        private const val PLAYBACK_START_TIMEOUT_MS: Long = 15_000L
        const val DEFAULT_POLL_INTERVAL_MS: Long = 100L
        const val DEFAULT_POST_END_SETTLE_MS: Long = 500L
    }
}
