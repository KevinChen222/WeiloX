package com.amplayer.navidrome.core.lyrics.ui

import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.spring
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import com.amplayer.navidrome.core.designsystem.theme.AmMotionConfig
import kotlinx.coroutines.delay

/**
 * Pure Kotlin math and decision rules for the Apple Music / MeiloX Lyrics bottom-controls
 * visibility & fade-range state machine.
 *
 * Strictly independent of [LyricManualScrollState]'s 5-second auto-return timer.
 */
object LyricsControlsAutoHideMath {
    const val AUTO_HIDE_DELAY_MS: Long = 5_000L
    const val HIDE_PRE_SCROLL_THRESHOLD_PX: Float = -10f
    const val REVEAL_PRE_SCROLL_THRESHOLD_PX: Float = 10f
    const val CONTROLS_FADE_SHIFT_SHOWN: Float = 0f
    const val CONTROLS_FADE_SHIFT_HIDDEN: Float = 0.6f
    const val CONTROLS_FADE_BAND_FRACTION: Float = 0.15f
    const val CONTROLS_FADE_SPRING_STIFFNESS_SHOW: Float = 405f
    const val CONTROLS_FADE_SPRING_STIFFNESS_HIDE: Float = 105f

    /**
     * Returns whether any modal overlay currently blocks auto-hiding the Lyrics bottom controls.
     */
    fun isAutoHideBlocked(
        showQualityDialog: Boolean,
        showExtrasSheet: Boolean,
        showShareSheet: Boolean,
        isContextMenuVisible: Boolean,
        showLyricsControlsSheet: Boolean = false,
    ): Boolean = showQualityDialog ||
        showExtrasSheet ||
        showShareSheet ||
        isContextMenuVisible ||
        showLyricsControlsSheet

    /**
     * Auto-hide fires after [AUTO_HIDE_DELAY_MS] only when the sheet is expanded, the Lyrics
     * sub-view is active, audio is playing, controls are currently visible, no blocking dialog/menu
     * is open, and system/test animations are enabled.
     */
    fun shouldScheduleAutoHide(
        controlsVisible: Boolean,
        isExpanded: Boolean,
        isLyricsActive: Boolean,
        isPlaying: Boolean,
        isAutoHideBlocked: Boolean,
        animationsDisabled: Boolean = false,
    ): Boolean =
        controlsVisible &&
            isExpanded &&
            isLyricsActive &&
            isPlaying &&
            !isAutoHideBlocked &&
            !animationsDisabled

    /**
     * Resolves bottom-controls visibility from a user-initiated vertical pre-scroll delta:
     * - `availableY < -10f` (scrolling down into upcoming lyrics) -> hide controls
     * - `availableY > 10f` (scrolling back up) -> reveal controls
     * - `-10f..10f` or non-finite -> preserve [currentVisible]
     */
    fun resolvePreScrollControlsVisibility(
        availableY: Float,
        currentVisible: Boolean,
    ): Boolean {
        if (!availableY.isFinite()) return currentVisible
        return when {
            availableY < HIDE_PRE_SCROLL_THRESHOLD_PX -> false
            availableY > REVEAL_PRE_SCROLL_THRESHOLD_PX -> true
            else -> currentVisible
        }
    }

    /**
     * Lower-half single tap toggles bottom-controls visibility cleanly.
     */
    fun toggleLowerHalfControlsVisibility(currentVisible: Boolean): Boolean = !currentVisible

    /**
     * Computes the vertical alpha-dissolve range (`startPx..endPx`) for the Lyrics viewport bottom
     * fade mask while bottom controls slide in/out, keeping the active lyric line anchor stationary.
     *
     * Matches MeiloX's `appleMusicLyricsControlsFadeRange` while guarding against negative or
     * non-finite bounds.
     */
    fun appleMusicLyricsControlsFadeRange(
        viewportHeight: Float,
        shift: Float,
        translationY: Float = 0f,
        controlsTop: Float,
    ): ClosedFloatingPointRange<Float> {
        if (!viewportHeight.isFinite() || viewportHeight <= 0f) return 0f..0f
        val normalizedShift = if (shift.isFinite()) {
            (shift / CONTROLS_FADE_SHIFT_HIDDEN).coerceIn(0f, 1f)
        } else {
            0f
        }
        val safeTranslationY = if (translationY.isFinite()) translationY else 0f
        val safeControlsTop = if (controlsTop.isFinite()) controlsTop else viewportHeight
        val end = safeControlsTop.coerceIn(0f, viewportHeight)
        val start = (end - viewportHeight * CONTROLS_FADE_BAND_FRACTION).coerceAtLeast(0f)
        val travel = (viewportHeight - start) * normalizedShift
        val rangeStart = (start + travel - safeTranslationY).coerceAtLeast(0f)
        val rangeEnd = (end + travel - safeTranslationY).coerceAtLeast(rangeStart)
        return rangeStart..rangeEnd
    }

    /**
     * Maps the Lyrics bottom-controls fade shift (`0f` = controls shown, [CONTROLS_FADE_SHIFT_HIDDEN]
     * = controls hidden) to a `[0f, 1f]` alpha for floating lyrics overlay buttons so they fade
     * in lockstep with [appleMusicLyricsControlsFadeSpring] at 120Hz without extra animation state.
     */
    fun resolveFloatingControlsAlpha(shift: Float): Float {
        if (!shift.isFinite()) return 1f
        val hiddenFraction = (shift / CONTROLS_FADE_SHIFT_HIDDEN).coerceIn(0f, 1f)
        return (1f - hiddenFraction).coerceIn(0f, 1f)
    }
}

/**
 * Critically damped MeiloX spring (`dampingRatio = 1f`, `405f` show / `105f` hide) driving
 * `controlsFadeShift` between `0f` (controls expanded) and `0.6f` (Lyrics focus mode).
 */
fun appleMusicLyricsControlsFadeSpring(
    controlsVisible: Boolean,
    motionConfig: AmMotionConfig,
): SpringSpec<Float> {
    val baseStiffness = if (controlsVisible) {
        LyricsControlsAutoHideMath.CONTROLS_FADE_SPRING_STIFFNESS_SHOW
    } else {
        LyricsControlsAutoHideMath.CONTROLS_FADE_SPRING_STIFFNESS_HIDE
    }
    return spring(
        dampingRatio = 1f,
        stiffness = motionConfig.effectiveStiffness(baseStiffness),
    )
}

/**
 * Stateful controller for Lyrics bottom-controls visibility, lower-half tap toggle, vertical
 * pre-scroll hide/reveal, and the 5-second auto-hide timer.
 */
@Stable
class LyricsControlsAutoHideState(
    initialControlsVisible: Boolean = true,
) {
    var controlsVisible: Boolean by mutableStateOf(initialControlsVisible)
        private set

    fun show() {
        controlsVisible = true
    }

    fun hide() {
        controlsVisible = false
    }

    fun onEnterLyrics() {
        controlsVisible = true
    }

    fun onLowerHalfTap() {
        controlsVisible = LyricsControlsAutoHideMath.toggleLowerHalfControlsVisibility(controlsVisible)
    }

    fun onUserVerticalPreScroll(availableY: Float) {
        val next = LyricsControlsAutoHideMath.resolvePreScrollControlsVisibility(
            availableY = availableY,
            currentVisible = controlsVisible,
        )
        if (next != controlsVisible) {
            controlsVisible = next
        }
    }

    /**
     * Suspends for [delayMs] and hides controls when all auto-hide preconditions hold.
     * Cancelling the calling coroutine (e.g. on pause, leaving Lyrics, collapsing the sheet, or
     * opening a blocking modal) aborts the timer without mutating [controlsVisible].
     */
    suspend fun runAutoHideIfEligible(
        isExpanded: Boolean,
        isLyricsActive: Boolean,
        isPlaying: Boolean,
        isAutoHideBlocked: Boolean,
        animationsDisabled: Boolean = false,
        delayMs: Long = LyricsControlsAutoHideMath.AUTO_HIDE_DELAY_MS,
        delayFn: suspend (Long) -> Unit = ::delay,
    ): Boolean {
        if (!LyricsControlsAutoHideMath.shouldScheduleAutoHide(
                controlsVisible = controlsVisible,
                isExpanded = isExpanded,
                isLyricsActive = isLyricsActive,
                isPlaying = isPlaying,
                isAutoHideBlocked = isAutoHideBlocked,
                animationsDisabled = animationsDisabled,
            )
        ) {
            return false
        }
        delayFn(delayMs)
        controlsVisible = false
        return true
    }
}

@Composable
fun rememberLyricsControlsAutoHideState(
    initialControlsVisible: Boolean = true,
): LyricsControlsAutoHideState = remember {
    LyricsControlsAutoHideState(initialControlsVisible = initialControlsVisible)
}

/**
 * Lifecycle-aware effect scheduling the 5-second auto-hide timer for Lyrics bottom controls.
 * Immediately cancels any pending hide job on pause, leaving Lyrics, collapsing the sheet,
 * opening a blocking sheet/dialog/menu, or when the host Activity stops.
 */
@Composable
fun LyricsControlsAutoHideEffect(
    state: LyricsControlsAutoHideState,
    isExpanded: Boolean,
    isLyricsActive: Boolean,
    isPlaying: Boolean,
    isAutoHideBlocked: Boolean,
    interactionResetKey: Int = 0,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val lifecycleState by lifecycleOwner.lifecycle.currentStateAsState()
    val isStarted = lifecycleState.isAtLeast(Lifecycle.State.STARTED)

    LaunchedEffect(
        state.controlsVisible,
        isExpanded,
        isLyricsActive,
        isPlaying,
        isAutoHideBlocked,
        isStarted,
        interactionResetKey,
    ) {
        if (!isStarted) return@LaunchedEffect
        val animationsDisabled = areAnimationsDisabled(coroutineContext, context)
        state.runAutoHideIfEligible(
            isExpanded = isExpanded,
            isLyricsActive = isLyricsActive,
            isPlaying = isPlaying,
            isAutoHideBlocked = isAutoHideBlocked,
            animationsDisabled = animationsDisabled,
        )
    }
}
