package com.amplayer.navidrome.core.playback.dsp

import android.os.SystemClock
import androidx.annotation.MainThread
import androidx.media3.common.Player
import com.amplayer.navidrome.core.common.diagnostics.DiagnosticsGate
import com.amplayer.navidrome.core.playback.PlaybackSettings
import com.amplayer.navidrome.core.playback.diagnostics.PlaybackDiagnosticsBridge
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Main-thread state machine coordinating smooth play/pause gain ramps on ExoPlayer's internal
 * output volume without altering system media volume, gapless/crossfade transitions, bit-perfect/DoP,
 * USB DAC exclusive streams, or instant emergency pauses.
 */
internal class PlayPauseFadeController(
    private val scope: CoroutineScope,
    private val elapsedRealtimeMsProvider: () -> Long = SystemClock::elapsedRealtime,
    private val settingsProvider: () -> PlaybackSettings,
    private val shouldBypassExternal: () -> Boolean = { false },
    private val applyPlayPauseGain: (Player?, Float) -> Unit,
    private val onCancelCrossfadeForPause: () -> Float? = { null },
    private val onIntentChanged: () -> Unit = {},
    private val onFadingStateChanged: (Boolean) -> Unit = {},
    private val playbackLooperBarrier: PlayPausePlaybackLooperBarrier = ExoPlayerPlaybackLooperBarrier,
    private val audioStartTimeoutMs: Long = DEFAULT_AUDIO_START_TIMEOUT_MS,
) {
    private var phase: PlayPauseFadePhase = PlayPauseFadePhase.IDLE
    private var currentGain: Float = 1f
    private var fadeGeneration: Long = 0L
    private var fadeJob: Job? = null
    private var trackedPlayer: Player? = null
    private var isExecutingInternalPause: Boolean = false
    private var isDispatchingStartPlayback: Boolean = false
    private var pendingAudioAdvancing: CompletableDeferred<Unit>? = null
    private var pendingFadeInDurationMs: Int = PlaybackSettings.DEFAULT_PLAY_PAUSE_FADE_MS
    private var pendingFadeInStartGain: Float = 0f

    val currentPhase: PlayPauseFadePhase get() = phase
    val currentFadeGain: Float get() = currentGain
    val isFading: Boolean
        get() = phase == PlayPauseFadePhase.AWAITING_AUDIO_START ||
            phase == PlayPauseFadePhase.FADING_IN || phase == PlayPauseFadePhase.FADING_OUT
    val isFadingOut: Boolean get() = phase == PlayPauseFadePhase.FADING_OUT

    val effectiveIsPlayingIntent: Boolean?
        get() = when (phase) {
            PlayPauseFadePhase.FADING_OUT -> false
            PlayPauseFadePhase.AWAITING_AUDIO_START, PlayPauseFadePhase.FADING_IN -> true
            PlayPauseFadePhase.PENDING_FADE_IN, PlayPauseFadePhase.PAUSED_SILENT, PlayPauseFadePhase.IDLE -> null
        }

    fun isEffectivelyPlaying(player: Player?): Boolean = when (phase) {
        PlayPauseFadePhase.FADING_OUT, PlayPauseFadePhase.PAUSED_SILENT -> false
        PlayPauseFadePhase.AWAITING_AUDIO_START, PlayPauseFadePhase.FADING_IN -> player?.isPlaying != false
        PlayPauseFadePhase.PENDING_FADE_IN, PlayPauseFadePhase.IDLE -> player?.isPlaying == true
    }

    fun shouldToggleToPause(player: Player?): Boolean = when (phase) {
        PlayPauseFadePhase.FADING_OUT, PlayPauseFadePhase.PAUSED_SILENT -> false
        PlayPauseFadePhase.PENDING_FADE_IN, PlayPauseFadePhase.AWAITING_AUDIO_START, PlayPauseFadePhase.FADING_IN -> true
        PlayPauseFadePhase.IDLE -> player != null &&
            (player.isPlaying || (player.playWhenReady && player.playbackState == Player.STATE_BUFFERING))
    }

    @MainThread
    fun requestPlay(player: Player, startPlayback: () -> Unit) {
        val prev = phase
        val gen = cancelActiveJobLocked()
        trackedPlayer = player
        val settings = settingsProvider()
        if (shouldBypass(settings)) {
            if (prev != PlayPauseFadePhase.IDLE || currentGain < 1f) { phase = PlayPauseFadePhase.IDLE; setGain(player, 1f) }
            recordTelemetry("bypass", 0, resolveBypassReason(settings))
            runStartPlayback { startPlayback() }
            if (prev == PlayPauseFadePhase.FADING_OUT) onIntentChanged() else onFadingStateChanged(false)
            return
        }
        if (prev == PlayPauseFadePhase.FADING_OUT && player.isPlaying) {
            val startGain = currentGain.coerceIn(0f, 1f)
            if (!player.playWhenReady) runStartPlayback { startPlayback() }
            if (startGain >= PlayPauseFadeMath.UNITY_THRESHOLD) {
                phase = PlayPauseFadePhase.IDLE; setGain(player, 1f)
                recordTelemetry("fade_in_complete", 0, "reverse_fade_out")
                onIntentChanged()
            } else {
                val reversedMs = PlayPauseFadeMath.fadeInDurationMs(settings.playPauseFadeDurationMs, startGain)
                startFadeInRamp(player, gen, startGain, reversedMs, "reverse_fade_out", notifyIntent = true)
            }
            return
        }
        if (prev == PlayPauseFadePhase.IDLE && player.isPlaying && currentGain >= PlayPauseFadeMath.UNITY_THRESHOLD) {
            runStartPlayback { startPlayback() }; return
        }
        val startGain = if (prev == PlayPauseFadePhase.IDLE || prev == PlayPauseFadePhase.PAUSED_SILENT) 0f else currentGain.coerceIn(0f, 1f)
        val durationMs = if (startGain <= PlayPauseFadeMath.SILENCE_THRESHOLD) settings.playPauseFadeDurationMs
        else PlayPauseFadeMath.fadeInDurationMs(settings.playPauseFadeDurationMs, startGain)
        phase = PlayPauseFadePhase.PENDING_FADE_IN
        pendingFadeInStartGain = startGain; pendingFadeInDurationMs = durationMs
        setGain(player, startGain)
        recordTelemetry("play_fade_in_pending", durationMs, "user")
        runStartPlayback { startPlayback() }
        if (fadeGeneration != gen || phase != PlayPauseFadePhase.PENDING_FADE_IN) return
        when {
            !player.playWhenReady && !player.isPlaying -> {
                phase = PlayPauseFadePhase.IDLE; setGain(player, 1f)
                recordTelemetry("abort_immediate", 0, "playback_not_started")
                onFadingStateChanged(false)
            }
            player.playbackState == Player.STATE_READY && player.isPlaying ->
                beginAwaitingAudioStart(player, gen, startGain, durationMs, "user", notifyIntent = prev == PlayPauseFadePhase.FADING_OUT)
        }
    }

    @MainThread
    fun prepareFadeInForStart(player: Player, reason: String = "play_start") {
        val prev = phase
        cancelActiveJobLocked()
        trackedPlayer = player
        val settings = settingsProvider()
        if (shouldBypass(settings)) {
            if (prev != PlayPauseFadePhase.IDLE || currentGain < 1f) { phase = PlayPauseFadePhase.IDLE; setGain(player, 1f) }
            recordTelemetry("bypass", 0, resolveBypassReason(settings))
            if (prev == PlayPauseFadePhase.FADING_OUT) onIntentChanged() else onFadingStateChanged(false)
            return
        }
        phase = PlayPauseFadePhase.PENDING_FADE_IN
        pendingFadeInStartGain = 0f; pendingFadeInDurationMs = settings.playPauseFadeDurationMs
        setGain(player, 0f)
        recordTelemetry("play_fade_in_pending", pendingFadeInDurationMs, reason)
        if (prev == PlayPauseFadePhase.FADING_OUT) onIntentChanged()
    }

    @MainThread
    fun requestPause(player: Player, executePause: () -> Unit = { player.pause() }) {
        val prev = phase
        val gen = cancelActiveJobLocked()
        trackedPlayer = player
        val settings = settingsProvider()
        if (prev == PlayPauseFadePhase.PAUSED_SILENT) {
            handlePauseWhilePausedSilent(player, settings, executePause); return
        }
        val isBufferingPending = prev == PlayPauseFadePhase.PENDING_FADE_IN ||
            (!player.isPlaying && (player.playWhenReady || player.playbackState == Player.STATE_BUFFERING))
        if (isBufferingPending) {
            phase = PlayPauseFadePhase.IDLE
            runInternalPause { player.playWhenReady = false; executePause() }
            setGain(player, 1f)
            recordTelemetry("cancel_buffering", 0, "pause_during_buffering")
            onIntentChanged(); return
        }
        if (prev == PlayPauseFadePhase.AWAITING_AUDIO_START && handlePauseDuringAwait(player, settings, executePause)) return
        if (!player.isPlaying && prev != PlayPauseFadePhase.FADING_OUT) {
            phase = PlayPauseFadePhase.IDLE
            runInternalPause { if (player.playWhenReady) player.playWhenReady = false; executePause() }
            if (currentGain < 1f) setGain(player, 1f)
            onFadingStateChanged(false); return
        }
        if (shouldBypass(settings)) {
            phase = PlayPauseFadePhase.IDLE
            runInternalPause { executePause() }
            if (currentGain < 1f) setGain(player, 1f)
            recordTelemetry("bypass", 0, resolveBypassReason(settings))
            onIntentChanged(); return
        }
        val crossfadeOutgoing = onCancelCrossfadeForPause()
        val startGain = if (prev == PlayPauseFadePhase.IDLE && crossfadeOutgoing != null) crossfadeOutgoing.coerceIn(0f, 1f)
        else currentGain.coerceIn(0f, 1f)
        val durationMs = if (prev == PlayPauseFadePhase.IDLE && startGain >= PlayPauseFadeMath.UNITY_THRESHOLD) settings.playPauseFadeDurationMs
        else PlayPauseFadeMath.fadeOutDurationMs(settings.playPauseFadeDurationMs, startGain)
        if (startGain <= PlayPauseFadeMath.SILENCE_THRESHOLD || durationMs <= 0) {
            setGain(player, 0f); phase = PlayPauseFadePhase.PAUSED_SILENT
            runInternalPause { executePause() }
            recordTelemetry("fade_out_complete", 0, "already_silent")
            onIntentChanged(); return
        }
        phase = PlayPauseFadePhase.FADING_OUT
        recordTelemetry("fade_out_start", durationMs, if (prev == PlayPauseFadePhase.FADING_IN) "reverse_fade_in" else "user")
        onIntentChanged()
        fadeJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            runFadeOutToPausedSilent(player, gen, durationMs, startGain, executePause)
        }
    }

    @MainThread
    fun onAudioPositionAdvancing() {
        if (phase == PlayPauseFadePhase.AWAITING_AUDIO_START) pendingAudioAdvancing?.complete(Unit)
    }

    @MainThread
    fun onPlayWhenReadyChanged(player: Player, playWhenReady: Boolean, reason: Int) {
        if (isExecutingInternalPause) return
        if (!playWhenReady) {
            val label = when (reason) {
                Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY -> "becoming_noisy"
                Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS -> "audio_focus_loss"
                Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM -> "end_of_media_item"
                else -> "external_pause"
            }
            abortImmediate(player, label); return
        }
        if (isDispatchingStartPlayback) return
        when (phase) {
            PlayPauseFadePhase.PENDING_FADE_IN -> if (player.playbackState == Player.STATE_READY && player.isPlaying) {
                beginAwaitingAudioStart(player, fadeGeneration, pendingFadeInStartGain, pendingFadeInDurationMs, "ready_after_buffer", false)
            }
            PlayPauseFadePhase.PAUSED_SILENT -> abortImmediate(player, "external_play_from_paused_silent")
            else -> Unit
        }
    }

    @MainThread
    fun onPlaybackStateChanged(player: Player, playbackState: Int) {
        when (playbackState) {
            Player.STATE_IDLE, Player.STATE_ENDED -> abortImmediate(player, "state_stopped_or_ended")
            Player.STATE_READY -> if (!isDispatchingStartPlayback && phase == PlayPauseFadePhase.PENDING_FADE_IN && player.isPlaying) {
                beginAwaitingAudioStart(player, fadeGeneration, pendingFadeInStartGain, pendingFadeInDurationMs, "ready_after_buffer", false)
            }
            Player.STATE_BUFFERING -> when (phase) {
                PlayPauseFadePhase.FADING_OUT -> finalizePendingPauseImmediate(player, "buffering_during_fade_out")
                PlayPauseFadePhase.AWAITING_AUDIO_START -> revertFadeInToPending("rebuffering_during_await")
                else -> Unit
            }
        }
    }

    @MainThread
    fun onIsPlayingChanged(player: Player, isPlaying: Boolean) {
        if (isExecutingInternalPause) return
        if (isPlaying) {
            if (isDispatchingStartPlayback) return
            when (phase) {
                PlayPauseFadePhase.PENDING_FADE_IN -> if (player.playbackState == Player.STATE_READY) {
                    beginAwaitingAudioStart(player, fadeGeneration, pendingFadeInStartGain, pendingFadeInDurationMs, "ready_after_buffer", false)
                }
                PlayPauseFadePhase.PAUSED_SILENT -> abortImmediate(player, "external_play_from_paused_silent")
                else -> Unit
            }
            return
        }
        when (phase) {
            PlayPauseFadePhase.AWAITING_AUDIO_START, PlayPauseFadePhase.FADING_IN ->
                if (player.playbackState == Player.STATE_BUFFERING && player.playWhenReady) revertFadeInToPending("rebuffering")
                else abortImmediate(player, "interrupted_during_fade_in")
            PlayPauseFadePhase.FADING_OUT ->
                if (player.playWhenReady) finalizePendingPauseImmediate(player, "stopped_during_fade_out")
                else abortImmediate(player, "stopped_during_fade_out")
            PlayPauseFadePhase.PENDING_FADE_IN -> if (!player.playWhenReady) abortImmediate(player, "cancelled_while_pending")
            PlayPauseFadePhase.PAUSED_SILENT, PlayPauseFadePhase.IDLE -> Unit
        }
    }

    @MainThread
    fun onPrimaryPlayerPromoted(promotedPlayer: Player) {
        trackedPlayer = promotedPlayer
        val wasActive = phase != PlayPauseFadePhase.IDLE || currentGain < 1f
        val wasFadingOut = phase == PlayPauseFadePhase.FADING_OUT
        if (wasActive) {
            cancelActiveJobLocked()
            phase = PlayPauseFadePhase.IDLE
            setGain(promotedPlayer, 1f)
            recordTelemetry("abort_immediate", 0, "primary_player_promoted")
            if (wasFadingOut) onIntentChanged() else onFadingStateChanged(false)
        } else {
            currentGain = 1f
        }
    }

    @MainThread
    fun onMediaItemTransition(player: Player?, reason: Int) {
        val isAuto = reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO || reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT
        if (isAuto && phase == PlayPauseFadePhase.FADING_OUT && player != null) {
            finalizePendingPauseImmediate(player, "auto_transition_during_fade_out")
        } else if (!isAuto && player != null &&
            (phase == PlayPauseFadePhase.FADING_OUT || phase == PlayPauseFadePhase.PAUSED_SILENT ||
                phase == PlayPauseFadePhase.AWAITING_AUDIO_START || phase == PlayPauseFadePhase.FADING_IN)
        ) {
            abortImmediate(player, "media_item_transition")
        }
    }

    @MainThread
    fun finalizePendingPauseImmediate(player: Player?, reason: String) {
        if (phase != PlayPauseFadePhase.FADING_OUT) return
        cancelActiveJobLocked()
        phase = PlayPauseFadePhase.IDLE
        if (player != null) { runInternalPause { player.playWhenReady = false; player.pause() }; setGain(player, 1f) }
        else currentGain = 1f
        recordTelemetry("abort_immediate", 0, reason)
        onIntentChanged()
    }

    @MainThread
    fun abortImmediate(player: Player?, reason: String) {
        val wasActive = phase != PlayPauseFadePhase.IDLE || currentGain < 1f
        val wasFadingOut = phase == PlayPauseFadePhase.FADING_OUT
        cancelActiveJobLocked()
        phase = PlayPauseFadePhase.IDLE
        if (wasActive) {
            setGain(player ?: trackedPlayer, 1f)
            recordTelemetry("abort_immediate", 0, reason)
            if (wasFadingOut) onIntentChanged() else onFadingStateChanged(false)
        }
    }

    @MainThread
    fun onSettingsUpdated(updated: PlaybackSettings, player: Player?) {
        val activePlayer = player ?: trackedPlayer
        if (updated.directBypass || shouldBypassExternal()) {
            if (phase == PlayPauseFadePhase.FADING_OUT) finalizePendingPauseImmediate(activePlayer, "direct_bypass_enabled")
            else abortImmediate(activePlayer, "direct_bypass_enabled")
        } else if (!updated.playPauseFadeEnabled) {
            if (phase == PlayPauseFadePhase.FADING_OUT) finalizePendingPauseImmediate(activePlayer, "fade_disabled")
            else if (phase != PlayPauseFadePhase.IDLE || currentGain < 1f) abortImmediate(activePlayer, "fade_disabled")
        }
    }

    @MainThread
    fun detach() {
        val playerToRestore = trackedPlayer
        val needsRestore = phase != PlayPauseFadePhase.IDLE || currentGain < 1f
        cancelActiveJobLocked()
        phase = PlayPauseFadePhase.IDLE
        trackedPlayer = null
        if (needsRestore) { setGain(playerToRestore, 1f); onFadingStateChanged(false) } else currentGain = 1f
    }

    private fun handlePauseWhilePausedSilent(player: Player, settings: PlaybackSettings, executePause: () -> Unit) {
        if (player.playWhenReady || player.isPlaying) runInternalPause { player.playWhenReady = false; executePause() }
        if (shouldBypass(settings)) { phase = PlayPauseFadePhase.IDLE; setGain(player, 1f) }
        else if (currentGain > 0f) setGain(player, 0f)
        onFadingStateChanged(false)
    }

    private fun handlePauseDuringAwait(player: Player, settings: PlaybackSettings, executePause: () -> Unit): Boolean {
        if (shouldBypass(settings)) {
            phase = PlayPauseFadePhase.IDLE
            runInternalPause { player.playWhenReady = false; executePause() }
            setGain(player, 1f)
            recordTelemetry("bypass", 0, resolveBypassReason(settings))
            onIntentChanged(); return true
        }
        if (currentGain <= PlayPauseFadeMath.SILENCE_THRESHOLD) {
            setGain(player, 0f); phase = PlayPauseFadePhase.PAUSED_SILENT
            runInternalPause { player.playWhenReady = false; executePause() }
            recordTelemetry("fade_out_complete", 0, "pause_during_audio_start")
            onIntentChanged(); return true
        }
        return false
    }

    private fun revertFadeInToPending(reason: String) {
        cancelActiveJobLocked()
        phase = PlayPauseFadePhase.PENDING_FADE_IN
        pendingFadeInStartGain = currentGain.coerceIn(0f, 1f)
        val fullMs = settingsProvider().playPauseFadeDurationMs
        pendingFadeInDurationMs = if (pendingFadeInStartGain <= PlayPauseFadeMath.SILENCE_THRESHOLD) fullMs
        else PlayPauseFadeMath.fadeInDurationMs(fullMs, pendingFadeInStartGain)
        recordTelemetry("play_fade_in_pending", pendingFadeInDurationMs, reason)
        onFadingStateChanged(false)
    }

    private fun beginAwaitingAudioStart(
        player: Player, gen: Long, startGain: Float, durationMs: Int, reason: String, notifyIntent: Boolean,
    ) {
        val clampedStart = startGain.coerceIn(0f, 1f)
        val safeDuration = durationMs.coerceAtLeast(1)
        val advancingSignal = CompletableDeferred<Unit>()
        pendingAudioAdvancing = advancingSignal
        phase = PlayPauseFadePhase.AWAITING_AUDIO_START
        setGain(player, clampedStart)
        recordTelemetry("barrier_wait", safeDuration, reason)
        if (notifyIntent) onIntentChanged() else onFadingStateChanged(true)
        fadeJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            runAwaitingAudioStartThenFadeIn(player, gen, advancingSignal, clampedStart, safeDuration, reason)
        }
    }

    private fun startFadeInRamp(
        player: Player, gen: Long, startGain: Float, durationMs: Int, reason: String, notifyIntent: Boolean,
    ) {
        val clampedStart = startGain.coerceIn(0f, 1f)
        val safeDuration = durationMs.coerceAtLeast(1)
        phase = PlayPauseFadePhase.FADING_IN
        recordTelemetry("fade_in_start", safeDuration, reason)
        if (notifyIntent) onIntentChanged() else onFadingStateChanged(true)
        fadeJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            runFadeInCompletion(player, gen, clampedStart, safeDuration, reason)
        }
    }

    private suspend fun runAwaitingAudioStartThenFadeIn(
        player: Player, gen: Long, advancingSignal: CompletableDeferred<Unit>, startGain: Float, durationMs: Int, reason: String,
    ) {
        val signaled = awaitPlayPauseAudioStartReady(player, playbackLooperBarrier, advancingSignal, audioStartTimeoutMs)
        if (pendingAudioAdvancing === advancingSignal) pendingAudioAdvancing = null
        if (fadeGeneration != gen || phase != PlayPauseFadePhase.AWAITING_AUDIO_START) return
        recordTelemetry("audio_advancing", durationMs, if (signaled) "audio_position_advancing" else "timeout_fallback")
        phase = PlayPauseFadePhase.FADING_IN
        recordTelemetry("fade_in_start", durationMs, reason)
        runFadeInCompletion(player, gen, startGain, durationMs, reason)
    }

    private suspend fun runFadeInCompletion(
        player: Player, gen: Long, startGain: Float, durationMs: Int, reason: String,
    ) {
        runRampLoop(player, gen, PlayPauseFadePhase.FADING_IN, durationMs, startGain, PlayPauseFadeMath::fadeInGain)
        if (fadeGeneration != gen || phase != PlayPauseFadePhase.FADING_IN) return
        setGain(player, 1f); phase = PlayPauseFadePhase.IDLE; fadeJob = null
        recordTelemetry("fade_in_complete", durationMs, reason)
        onFadingStateChanged(false)
    }

    private suspend fun runFadeOutToPausedSilent(
        player: Player, gen: Long, durationMs: Int, startGain: Float, executePause: () -> Unit,
    ) {
        runRampLoop(player, gen, PlayPauseFadePhase.FADING_OUT, durationMs, startGain, PlayPauseFadeMath::fadeOutGain)
        if (fadeGeneration != gen || phase != PlayPauseFadePhase.FADING_OUT) return
        setGain(player, 0f); phase = PlayPauseFadePhase.PAUSED_SILENT; fadeJob = null
        runInternalPause { executePause() }
        recordTelemetry("fade_out_complete", durationMs, "user")
        onFadingStateChanged(false)
    }

    private suspend fun runRampLoop(
        player: Player, gen: Long, expected: PlayPauseFadePhase, durationMs: Int, startGain: Float, curve: (Float, Float) -> Float,
    ) {
        val startElapsedMs = elapsedRealtimeMsProvider()
        setGain(player, startGain)
        while (fadeGeneration == gen && phase == expected) {
            val elapsedMs = (elapsedRealtimeMsProvider() - startElapsedMs).coerceAtLeast(0L)
            if (elapsedMs >= durationMs) break
            setGain(player, curve(startGain, (elapsedMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)))
            delay(minOf(PlayPauseFadeMath.FRAME_STEP_MS, (durationMs - elapsedMs).coerceAtLeast(1L)))
        }
    }

    private fun cancelActiveJobLocked(): Long { pendingAudioAdvancing = null; fadeJob?.cancel(); fadeJob = null; return ++fadeGeneration }

    private fun setGain(player: Player?, gain: Float) {
        val clamped = if (gain.isFinite()) gain.coerceIn(0f, 1f) else 1f
        currentGain = clamped
        applyPlayPauseGain(player, clamped)
    }

    private inline fun runInternalPause(block: () -> Unit) { isExecutingInternalPause = true; try { block() } finally { isExecutingInternalPause = false } }

    private inline fun runStartPlayback(block: () -> Unit) { isDispatchingStartPlayback = true; try { block() } finally { isDispatchingStartPlayback = false } }

    private fun shouldBypass(settings: PlaybackSettings): Boolean =
        !settings.playPauseFadeEnabled || settings.directBypass || shouldBypassExternal()

    private fun resolveBypassReason(settings: PlaybackSettings): String = when {
        !settings.playPauseFadeEnabled -> "disabled"
        settings.directBypass -> "direct_bypass"
        else -> "hardware_or_source_bypass"
    }

    private fun recordTelemetry(event: String, durationMs: Int, reason: String) {
        if (!DiagnosticsGate.isEnabled(DiagnosticsGate.BIT_PLAYBACK)) return
        PlaybackDiagnosticsBridge.recordPlayPauseFade(phase.name, event, durationMs, reason)
    }

    companion object {
        const val DEFAULT_AUDIO_START_TIMEOUT_MS: Long = 120L
    }
}
