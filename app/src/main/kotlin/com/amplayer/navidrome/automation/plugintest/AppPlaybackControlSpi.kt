package com.amplayer.navidrome.automation.plugintest

import com.amplayer.navidrome.core.automation.plugintest.PlaybackControlAction
import com.amplayer.navidrome.core.automation.plugintest.PlaybackControlRequest
import com.amplayer.navidrome.core.automation.plugintest.PlaybackControlSpi
import com.amplayer.navidrome.core.automation.plugintest.PlaybackControlToolResponse
import com.amplayer.navidrome.core.automation.session.MonotonicClock
import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.playback.PlaybackController
import com.amplayer.navidrome.core.playback.PlaybackUiState
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Host implementation of [PlaybackControlSpi] driving [PlaybackController] for standalone
 * `playback.control` commands (`play_track`, `pause`, `resume`, `seek_ms`, `next`, `previous`,
 * `stop`) with optional `STREAM_MUSIC` mute & `NonCancellable` restore via [TestStreamMusicMuteGuard].
 */
@Singleton
class AppPlaybackControlSpi @Inject constructor(
    private val playbackController: PlaybackController,
    private val streamMusicMuteGuard: TestStreamMusicMuteGuard,
    private val clock: MonotonicClock,
) : PlaybackControlSpi {

    override suspend fun executeControl(request: PlaybackControlRequest): PlaybackControlToolResponse {
        val startMono = clock.elapsedRealtimeMillis()
        val guarded = streamMusicMuteGuard.withMutedIfRequested(request.muteDuringTest) {
            executeControlUnmuted(request)
        }
        val inner = guarded.value
        val state = playbackController.playbackState.value
        return buildResponse(
            request = request,
            ok = inner.ok,
            transitionObserved = inner.transitionObserved,
            state = state,
            muteApplied = guarded.muteApplied,
            volumeRestored = guarded.volumeRestored,
            elapsedMs = (clock.elapsedRealtimeMillis() - startMono).coerceAtLeast(0L),
            message = inner.message,
        )
    }

    private data class ActionExecutionOutcome(
        val ok: Boolean,
        val transitionObserved: Boolean,
        val message: String? = null,
    )

    private suspend fun executeControlUnmuted(request: PlaybackControlRequest): ActionExecutionOutcome {
        val waitMs = request.waitForStateMs.coerceIn(0L, PlaybackControlRequest.MAX_WAIT_MS)
        return when (request.action) {
            PlaybackControlAction.PLAY_TRACK -> handlePlayTrack(request, waitMs)
            PlaybackControlAction.PAUSE -> handlePause(waitMs)
            PlaybackControlAction.RESUME -> handleResume(waitMs)
            PlaybackControlAction.SEEK_MS -> handleSeek(request.positionMs, waitMs)
            PlaybackControlAction.NEXT -> handleQueueStep(next = true, waitMs = waitMs)
            PlaybackControlAction.PREVIOUS -> handleQueueStep(next = false, waitMs = waitMs)
            PlaybackControlAction.STOP -> handleStop(waitMs)
        }
    }

    private suspend fun handlePlayTrack(
        request: PlaybackControlRequest,
        waitMs: Long,
    ): ActionExecutionOutcome {
        val song = resolveTargetSong(request)
            ?: return ActionExecutionOutcome(ok = false, transitionObserved = false, message = "Missing track target for play_track")
        val initialPos = request.positionMs?.coerceAtLeast(0L) ?: 0L
        val dispatchResult = runSuspendCatching {
            playbackController.connect()
            playbackController.clearError()
            if (initialPos > 0L) {
                playbackController.playSongsAtPosition(
                    songs = listOf(song),
                    startIndex = 0,
                    shuffle = false,
                    initialPositionMs = initialPos,
                )
            } else {
                playbackController.playSongs(
                    songs = listOf(song),
                    startIndex = 0,
                    shuffle = false,
                )
            }
        }
        if (dispatchResult.isFailure) {
            val err = dispatchResult.exceptionOrNull()
            return ActionExecutionOutcome(
                ok = false,
                transitionObserved = false,
                message = "play_track dispatch failed: ${err?.javaClass?.simpleName ?: "unknown"}",
            )
        }
        if (waitMs == 0L) {
            val state = playbackController.playbackState.value
            val hasErr = state.errorMessage != null || state.errorPluginCode != null
            return ActionExecutionOutcome(
                ok = !hasErr,
                transitionObserved = state.currentSong?.id == song.id && state.isPlaying,
                message = if (hasErr) state.errorPluginCode?.name ?: state.errorMessage else null,
            )
        }
        val matched = withTimeoutOrNull(waitMs) {
            playbackController.playbackState.firstOrNull { state ->
                state.errorMessage != null ||
                    state.errorPluginCode != null ||
                    (state.currentSong?.id == song.id && state.isPlaying)
            }
        }
        val latest = matched ?: playbackController.playbackState.value
        if (latest.errorMessage != null || latest.errorPluginCode != null) {
            return ActionExecutionOutcome(
                ok = false,
                transitionObserved = false,
                message = latest.errorPluginCode?.name ?: latest.errorMessage,
            )
        }
        val playing = latest.currentSong?.id == song.id && latest.isPlaying
        return ActionExecutionOutcome(
            ok = playing,
            transitionObserved = playing,
            message = if (playing) null else "Track did not enter playing state within ${waitMs}ms",
        )
    }

    private suspend fun handlePause(waitMs: Long): ActionExecutionOutcome {
        playbackController.pause()
        val observed = if (waitMs == 0L) {
            !playbackController.playbackState.value.isPlaying
        } else {
            withTimeoutOrNull(waitMs) {
                playbackController.playbackState.firstOrNull { !it.isPlaying }
            } != null
        }
        return ActionExecutionOutcome(
            ok = observed,
            transitionObserved = observed,
            message = if (observed) null else "Playback did not pause within ${waitMs}ms",
        )
    }

    private suspend fun handleResume(waitMs: Long): ActionExecutionOutcome {
        playbackController.connect()
        playbackController.play()
        val observed = if (waitMs == 0L) {
            playbackController.playbackState.value.isPlaying
        } else {
            withTimeoutOrNull(waitMs) {
                playbackController.playbackState.firstOrNull {
                    it.isPlaying || it.errorMessage != null || it.errorPluginCode != null
                }
            }?.let { it.isPlaying && it.errorMessage == null && it.errorPluginCode == null } == true
        }
        return ActionExecutionOutcome(
            ok = observed,
            transitionObserved = observed,
            message = if (observed) null else "Playback did not resume within ${waitMs}ms",
        )
    }

    private suspend fun handleSeek(positionMs: Long?, waitMs: Long): ActionExecutionOutcome {
        val rawTarget = positionMs?.takeIf { it >= 0L }
            ?: return ActionExecutionOutcome(ok = false, transitionObserved = false, message = "seek_ms requires non-negative positionMs")
        val duration = playbackController.playbackState.value.durationMs
        val target = if (duration > 0L) rawTarget.coerceIn(0L, duration) else rawTarget
        playbackController.seekTo(target)
        val observed = if (waitMs == 0L) {
            abs(playbackController.playbackState.value.positionMs - target) <= SEEK_TOLERANCE_MS
        } else {
            withTimeoutOrNull(waitMs) {
                playbackController.playbackState.firstOrNull {
                    it.errorMessage == null && abs(it.positionMs - target) <= SEEK_TOLERANCE_MS
                }
            } != null
        }
        return ActionExecutionOutcome(
            ok = observed,
            transitionObserved = observed,
            message = if (observed) null else "Seek to ${target}ms was not observed within ${waitMs}ms",
        )
    }

    private suspend fun handleQueueStep(next: Boolean, waitMs: Long): ActionExecutionOutcome {
        val before = playbackController.playbackState.value
        val beforeSongId = before.currentSong?.id
        val beforeIndex = before.queueSnapshot.currentIndex
        val beforePos = before.positionMs
        if (next) playbackController.skipToNext() else playbackController.skipToPrevious()
        val stepWait = waitMs.coerceAtMost(QUEUE_STEP_MAX_WAIT_MS)
        val observed = if (stepWait == 0L) {
            hasStepChanged(playbackController.playbackState.value, beforeSongId, beforeIndex, beforePos, next)
        } else {
            withTimeoutOrNull(stepWait) {
                playbackController.playbackState.firstOrNull { state ->
                    hasStepChanged(state, beforeSongId, beforeIndex, beforePos, next)
                }
            } != null
        }
        return ActionExecutionOutcome(
            ok = true,
            transitionObserved = observed,
            message = if (observed) null else "Dispatched ${if (next) "next" else "previous"}; queue position unchanged",
        )
    }

    private suspend fun handleStop(waitMs: Long): ActionExecutionOutcome {
        playbackController.stopAndClearQueue()
        val observed = if (waitMs == 0L) {
            val s = playbackController.playbackState.value
            !s.isPlaying && s.currentSong == null
        } else {
            withTimeoutOrNull(waitMs) {
                playbackController.playbackState.firstOrNull { !it.isPlaying && it.currentSong == null }
            } != null
        }
        return ActionExecutionOutcome(
            ok = observed,
            transitionObserved = observed,
            message = if (observed) null else "Playback did not stop cleanly within ${waitMs}ms",
        )
    }

    private fun hasStepChanged(
        state: PlaybackUiState,
        beforeSongId: String?,
        beforeIndex: Int,
        beforePos: Long,
        next: Boolean,
    ): Boolean {
        if (state.currentSong?.id != beforeSongId) return true
        if (state.queueSnapshot.currentIndex != beforeIndex) return true
        if (!next && beforePos > 3_000L && state.positionMs < beforePos - 1_500L) return true
        return false
    }

    private fun resolveTargetSong(request: PlaybackControlRequest): Song? {
        request.resolvedTrack?.let { track ->
            return Song(
                id = track.entityId,
                serverId = ServerId(track.serverId),
                title = track.title.ifBlank { track.entityId },
                displayArtist = track.subtitle.orEmpty(),
                sourcePayloadJson = track.sourcePayloadJson,
            )
        }
        val songId = request.songId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val serverId = request.serverId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val inQueue = playbackController.playbackState.value.queueSnapshot.items
            .map { it.song }
            .firstOrNull { it.id == songId && it.serverId.value == serverId }
        if (inQueue != null) return inQueue
        return Song(
            id = songId,
            serverId = ServerId(serverId),
            title = songId,
            displayArtist = "",
        )
    }

    private fun buildResponse(
        request: PlaybackControlRequest,
        ok: Boolean,
        transitionObserved: Boolean,
        state: PlaybackUiState,
        muteApplied: Boolean,
        volumeRestored: Boolean,
        elapsedMs: Long,
        message: String?,
    ): PlaybackControlToolResponse = PlaybackControlToolResponse(
        ok = ok,
        requestId = request.requestId,
        action = request.action.wireName,
        transitionObserved = transitionObserved,
        isPlaying = state.isPlaying,
        isBuffering = state.isBuffering,
        hasQueue = state.hasQueue,
        queueSize = state.queueSnapshot.items.size,
        currentQueueIndex = state.queueSnapshot.currentIndex,
        currentServerId = state.currentSong?.serverId?.value,
        currentSongId = state.currentSong?.id,
        positionMs = state.positionMs.coerceAtLeast(0L),
        durationMs = state.durationMs.coerceAtLeast(0L),
        playbackErrorCode = state.errorPluginCode?.name ?: state.errorMessage?.let { "PLAYBACK_ERROR" },
        muteApplied = muteApplied,
        volumeRestored = volumeRestored,
        durationMsElapsed = elapsedMs,
        message = message,
    ).redacted()

    companion object {
        private const val SEEK_TOLERANCE_MS: Long = 2_500L
        private const val QUEUE_STEP_MAX_WAIT_MS: Long = 2_000L

        internal fun createForTesting(
            playbackController: PlaybackController,
            streamMusicMuteGuard: TestStreamMusicMuteGuard = TestStreamMusicMuteGuard.NoOp,
            clock: MonotonicClock = MonotonicClock { System.nanoTime() / 1_000_000L },
        ): AppPlaybackControlSpi = AppPlaybackControlSpi(
            playbackController = playbackController,
            streamMusicMuteGuard = streamMusicMuteGuard,
            clock = clock,
        )
    }
}
