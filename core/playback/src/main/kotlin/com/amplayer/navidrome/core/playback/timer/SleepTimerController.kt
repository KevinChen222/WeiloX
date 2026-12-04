package com.amplayer.navidrome.core.playback.timer

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.log10

/**
 * Operating mode for the sleep timer (M6.6).
 */
enum class SleepTimerMode {
    OFF,
    FIXED_DURATION,
    END_OF_CURRENT_TRACK,
}

/**
 * Immutable countdown state exposed to UI surfaces for badges and pickers.
 */
data class SleepTimerState(
    val mode: SleepTimerMode = SleepTimerMode.OFF,
    val remainingMs: Long = 0L,
    val totalDurationMs: Long = 0L,
    val isFadingOut: Boolean = false,
) {
    val isActive: Boolean
        get() = mode != SleepTimerMode.OFF

    val remainingMinutesRoundedUp: Int
        get() = if (remainingMs <= 0L) 0 else ((remainingMs + 59_999L) / 60_000L).toInt()
}

/**
 * Sleep timer controller supporting 15/30/45/60 minute presets, custom durations,
 * and "stop after current track" (M6.6).
 *
 * During the final [FADE_OUT_DURATION_MS] (10s) of a fixed timer, applies a logarithmic
 * fade-out curve strictly to ExoPlayer's internal volume (`1.0f -> 0.0f`), pauses playback
 * at zero, and immediately restores ExoPlayer internal volume back to `1.0f` without ever
 * mutating the system media stream volume.
 */
class SleepTimerController(
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
    private val clockMs: () -> Long = android.os.SystemClock::elapsedRealtime,
    private val tickIntervalMs: Long = DEFAULT_TICK_INTERVAL_MS,
) {
    private val _state = MutableStateFlow(SleepTimerState())
    val state: StateFlow<SleepTimerState> = _state.asStateFlow()

    private var timerJob: Job? = null
    private var endEpochMs: Long = 0L

    @Volatile
    private var volumeSetter: ((Float) -> Unit)? = null

    @Volatile
    private var pauseAction: (() -> Unit)? = null

    fun bindPlayerCallbacks(
        setPlayerVolume: (Float) -> Unit,
        pausePlayback: () -> Unit,
    ) {
        volumeSetter = setPlayerVolume
        pauseAction = pausePlayback
    }

    fun unbindPlayerCallbacks() {
        cancelInternal(restoreVolume = _state.value.isFadingOut)
        _state.value = SleepTimerState()
        volumeSetter = null
        pauseAction = null
    }

    /**
     * Starts a fixed-duration sleep timer in minutes (clamped to `1..MAX_CUSTOM_MINUTES`).
     */
    fun startMinutes(minutes: Int) {
        val safeMinutes = minutes.coerceIn(MIN_CUSTOM_MINUTES, MAX_CUSTOM_MINUTES)
        startDurationMs(safeMinutes.toLong() * 60_000L)
    }

    /**
     * Starts a fixed-duration sleep timer in milliseconds.
     */
    fun startDurationMs(durationMs: Long) {
        val safeDurationMs = durationMs.coerceAtLeast(1_000L)
        cancelInternal(restoreVolume = true)

        val now = clockMs()
        endEpochMs = now + safeDurationMs
        _state.value = SleepTimerState(
            mode = SleepTimerMode.FIXED_DURATION,
            remainingMs = safeDurationMs,
            totalDurationMs = safeDurationMs,
            isFadingOut = safeDurationMs <= FADE_OUT_DURATION_MS,
        )

        timerJob = scope.launch {
            while (isActive) {
                val remaining = (endEpochMs - clockMs()).coerceAtLeast(0L)
                if (remaining <= 0L) {
                    volumeSetter?.invoke(0f)
                    pauseAction?.invoke()
                    volumeSetter?.invoke(FULL_VOLUME)
                    _state.value = SleepTimerState()
                    timerJob = null
                    break
                }

                val isFading = remaining <= FADE_OUT_DURATION_MS
                if (isFading) {
                    val volume = computeLogarithmicFadeVolume(
                        remainingMs = remaining,
                        fadeDurationMs = FADE_OUT_DURATION_MS.coerceAtMost(safeDurationMs),
                    )
                    volumeSetter?.invoke(volume)
                }

                _state.value = SleepTimerState(
                    mode = SleepTimerMode.FIXED_DURATION,
                    remainingMs = remaining,
                    totalDurationMs = safeDurationMs,
                    isFadingOut = isFading,
                )
                // Before the fade the visible countdown changes only on minute boundaries.
                val nextUpdateMs = if (isFading) tickIntervalMs.coerceIn(1L, remaining) else {
                    val untilMinuteChange = (remaining - 1) % 60_000L + 1
                    minOf(untilMinuteChange, remaining - FADE_OUT_DURATION_MS)
                }
                delay(nextUpdateMs)
            }
        }
    }

    /**
     * Configures playback to stop cleanly as soon as the currently playing track finishes.
     */
    fun startEndOfCurrentTrack() {
        cancelInternal(restoreVolume = true)
        _state.value = SleepTimerState(
            mode = SleepTimerMode.END_OF_CURRENT_TRACK,
            remainingMs = 0L,
            totalDurationMs = 0L,
            isFadingOut = false,
        )
    }

    /**
     * Called by playback engine when the current track reaches natural completion or auto-transitions.
     * Returns `true` if the sleep timer intercepted completion and paused playback.
     */
    fun onCurrentTrackEnded(): Boolean {
        if (_state.value.mode != SleepTimerMode.END_OF_CURRENT_TRACK) return false
        pauseAction?.invoke()
        volumeSetter?.invoke(FULL_VOLUME)
        _state.value = SleepTimerState()
        return true
    }

    /**
     * Cancels any active sleep timer and restores ExoPlayer internal volume to `1.0f`.
     */
    fun cancel() {
        cancelInternal(restoreVolume = true)
        _state.value = SleepTimerState()
    }

    private fun cancelInternal(restoreVolume: Boolean) {
        timerJob?.cancel()
        timerJob = null
        endEpochMs = 0L
        if (restoreVolume) {
            volumeSetter?.invoke(FULL_VOLUME)
        }
    }

    companion object {
        val PRESET_MINUTES: List<Int> = listOf(15, 30, 45, 60)
        const val MIN_CUSTOM_MINUTES: Int = 1
        const val MAX_CUSTOM_MINUTES: Int = 480
        const val FADE_OUT_DURATION_MS: Long = 10_000L
        const val FULL_VOLUME: Float = 1.0f
        const val DEFAULT_TICK_INTERVAL_MS: Long = 200L

        /**
         * Computes logarithmic fade-out gain in `[0.0f, 1.0f]` as [remainingMs] approaches 0.
         *
         * Uses `1 - log10(1 + 9 * elapsedFraction)` so volume decays smoothly along a true
         * logarithmic curve (`1.0f` at fade start -> `0.0f` at completion).
         */
        fun computeLogarithmicFadeVolume(
            remainingMs: Long,
            fadeDurationMs: Long = FADE_OUT_DURATION_MS,
        ): Float {
            if (fadeDurationMs <= 0L) return 0f
            val clampedRemaining = remainingMs.coerceIn(0L, fadeDurationMs)
            val elapsedFraction = 1.0 - (clampedRemaining.toDouble() / fadeDurationMs.toDouble())
            val gain = 1.0 - log10(1.0 + 9.0 * elapsedFraction)
            return gain.toFloat().coerceIn(0f, FULL_VOLUME)
        }
    }
}
