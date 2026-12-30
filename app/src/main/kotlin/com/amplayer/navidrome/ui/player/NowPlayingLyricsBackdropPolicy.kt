package com.amplayer.navidrome.ui.player

import androidx.compose.runtime.Immutable
import androidx.lifecycle.Lifecycle
import com.amplayer.navidrome.core.designsystem.fluid.AmStableBitmap
import com.amplayer.navidrome.core.designsystem.theme.ArtworkPalette

internal const val LYRICS_BACKDROP_WARMUP_NANOS: Long = 1_400_000_000L
internal const val LYRICS_BACKDROP_THROTTLE_PERIOD_NANOS: Long = 400_000_000L
internal const val LYRICS_BACKDROP_CAPTURE_WINDOW_NANOS: Long = 34_000_000L
internal const val LYRICS_BACKDROP_TRANSITION_WARMUP_NANOS: Long = 17_000_000L

/**
 * Tracks lifecycle background/lock transitions so returning to the foreground bumps [resumeEpoch]
 * exactly once per wake (`ON_START`, or `ON_RESUME` when resuming from a pause without an
 * intervening `ON_STOP`) without double-bumping on normal `ON_START -> ON_RESUME` transitions.
 */
@Immutable
internal data class LyricsBackdropWakeState(
    val resumeEpoch: Int = 0,
    val pendingResumeAfterPause: Boolean = false,
)

internal fun reduceLyricsBackdropWakeState(
    state: LyricsBackdropWakeState,
    event: Lifecycle.Event,
): LyricsBackdropWakeState = when (event) {
    Lifecycle.Event.ON_PAUSE -> state.copy(pendingResumeAfterPause = true)
    Lifecycle.Event.ON_STOP -> state.copy(pendingResumeAfterPause = false)
    Lifecycle.Event.ON_START -> LyricsBackdropWakeState(
        resumeEpoch = state.resumeEpoch + 1,
        pendingResumeAfterPause = false,
    )
    Lifecycle.Event.ON_RESUME -> if (state.pendingResumeAfterPause) {
        LyricsBackdropWakeState(
            resumeEpoch = state.resumeEpoch + 1,
            pendingResumeAfterPause = false,
        )
    } else {
        state
    }
    else -> state
}

/**
 * Captures every visual and lifecycle input that requires `activeNowPlayingBackdrop` to unfreeze,
 * re-record its live fluid Layer 0, and re-bake compact header circular glass pills.
 */
@Immutable
internal data class LyricsBackdropRefreshKey(
    val songKey: String?,
    val coverArtId: String?,
    val palette: ArtworkPalette,
    val bitmap: AmStableBitmap?,
    val isDark: Boolean,
    val isOled: Boolean,
    val subView: NowPlayingSubView,
    val allowThrottleStatic: Boolean,
    val lyricsControlsShown: Boolean,
    val isHostStarted: Boolean,
    val lifecycleResumeEpoch: Int,
)

/**
 * Synchronously tracks the monotonic invalidation epoch and warmup start timestamp for the Lyrics
 * backdrop whenever [LyricsBackdropRefreshKey] changes, avoiding a 1-frame `LaunchedEffect` lag
 * on wake or track transitions.
 */
internal class LyricsBackdropEpochTracker(
    private val nanoTimeProvider: () -> Long = System::nanoTime,
) {
    private var lastKey: LyricsBackdropRefreshKey? = null

    var epochNanos: Long = nanoTimeProvider()
        private set

    var invalidationEpoch: Int = 0
        private set

    fun sync(key: LyricsBackdropRefreshKey): Int {
        if (lastKey != key) {
            lastKey = key
            epochNanos = nanoTimeProvider()
            invalidationEpoch += 1
        }
        return invalidationEpoch
    }
}

/**
 * Gates offscreen `activeNowPlayingBackdrop` recording on the Lyrics / Queue screens:
 * - During active sub-view transitions (`isDetailProgressRunning`), freezes full-screen recording
 *   once [hasRecordedBackdrop] is true and the initial transition warmup frame
 *   ([LYRICS_BACKDROP_TRANSITION_WARMUP_NANOS]) has elapsed, avoiding per-frame full-screen FBO
 *   recording and glass pill re-blurring during 120Hz T2 springs; immediately refreshes on settle.
 * - Always allows the full [LYRICS_BACKDROP_WARMUP_NANOS] window (`1.4s`, covering the 900ms fluid
 *   ink crossfade plus post-wake scheduling margin) after any song change, ambient artwork update,
 *   theme change, or lifecycle wake — even in Portrait Lyrics Focus Mode, because the compact
 *   header circular glass pills remain visible at the top-right.
 * - After warmup completes, freezes completely in Portrait Lyrics Focus Mode (`!lyricsControlsShown`)
 *   and throttles to `2.5Hz` (`34ms` capture window every `400ms`) while controls are visible.
 */
internal fun shouldFreezeLyricsBackdropRecording(
    isPortraitLyricsFocusFrozen: Boolean,
    allowLyricsBackdropThrottleStatic: Boolean,
    isDetailProgressRunning: Boolean,
    detailProgressValue: Float,
    elapsedNanos: Long,
    hasRecordedBackdrop: Boolean = false,
): Boolean {
    val safeElapsed = elapsedNanos.coerceAtLeast(0L)
    if (isDetailProgressRunning) {
        return hasRecordedBackdrop && safeElapsed >= LYRICS_BACKDROP_TRANSITION_WARMUP_NANOS
    }
    if (detailProgressValue < 0.995f) return false
    if (!allowLyricsBackdropThrottleStatic) return false
    if (safeElapsed < LYRICS_BACKDROP_WARMUP_NANOS) return false
    if (isPortraitLyricsFocusFrozen) return true
    return ((safeElapsed - LYRICS_BACKDROP_WARMUP_NANOS) % LYRICS_BACKDROP_THROTTLE_PERIOD_NANOS) >=
        LYRICS_BACKDROP_CAPTURE_WINDOW_NANOS
}
