package com.amplayer.navidrome.core.miniplayer

import androidx.compose.animation.core.Animatable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.util.lerp
import com.amplayer.navidrome.core.designsystem.motion.AmJellyPhysics
import com.amplayer.navidrome.core.designsystem.motion.AmJellySpringProfile
import com.amplayer.navidrome.core.designsystem.theme.AmMotionConfig
import com.amplayer.navidrome.core.designsystem.theme.LocalAmMotionConfig
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/**
 * Dedicated single-channel 120Hz physics state controller for `:core:miniplayer`.
 *
 * Driving X, Y, Size, Corner, and Container from ONE single [Animatable] guarantees zero
 * cross-channel desynchronization (making rightward or upward handoff jumps physically impossible).
 */
@Stable
class MiniPlayerSheetState(
    private val scope: CoroutineScope,
    internal var motionConfig: AmMotionConfig = AmMotionConfig.Default,
    internal var onDebugLog: ((String) -> Unit)? = null,
) {
    private val animatable = Animatable(0f)
    private var dragStartedExpanded: Boolean = false
    private var lastTravelDistancePx: Float = 1200f
    private var transitionEpoch: Long = 0L
    private var activeTransitionJob: Job? = null

    val progress: Float
        get() = animatable.value

    /** Always strictly synchronized with [progress] (single-channel architecture). */
    val horizontalProgress: Float
        get() = animatable.value

    var morphDirection: MiniPlayerMorphDirection by mutableStateOf(MiniPlayerMorphDirection.EXPANDING)
        private set

    var isDragging: Boolean by mutableStateOf(false)
        internal set

    var isMorphMounted: Boolean by mutableStateOf(false)
        private set

    /**
     * Latches `true` once an Expand animation crosses [MiniPlayerMorphEngine.SETTLED_HANDOFF_PROGRESS]
     * so HeroArtwork owns the frame permanently until the next Collapse or interactive Drag.
     */
    var expandedHandoffLatched: Boolean by mutableStateOf(false)
        private set

    /**
     * True when the most recent return to fullscreen expanded originated from canceling a collapse
     * or predictive-back drag started while expanded (keeps `pausedCurrentFrame` and resumes in
     * place instead of seeking back to frame 0). False on fresh expands from the MiniPlayer bar.
     */
    var lastExpandOriginWasDragCancel: Boolean by mutableStateOf(false)
        private set

    /**
     * Curve/geometry direction for morph rendering: stays [MiniPlayerMorphDirection.COLLAPSING]
     * while springing back from a canceled pull-down or predictive-back drag so asymmetric
     * expand/collapse geometry curves stay C0-continuous across release.
     */
    val geometryDirection: MiniPlayerMorphDirection
        get() = if (morphDirection == MiniPlayerMorphDirection.COLLAPSING || lastExpandOriginWasDragCancel) {
            MiniPlayerMorphDirection.COLLAPSING
        } else {
            MiniPlayerMorphDirection.EXPANDING
        }

    /**
     * True while the unified morph container owns the MiniPlayer visual; switches back to `false`
     * atomically alongside [isMorphMounted] so two translucent glass pills never stack on the same
     * VSync frame.
     */
    var hideRestingMiniPlayer: Boolean by mutableStateOf(false)
        private set

    /**
     * Monotonically incremented on morph transitions and collapse handoff so resting
     * [MiniPlayerBar] resets long marquee titles cleanly to flush-left origin.
     */
    var marqueeResetEpoch: Int by mutableIntStateOf(0)
        private set

    val isExpanded: Boolean by derivedStateOf {
        animatable.targetValue > 0.5f || animatable.value > 0.5f
    }

    /**
     * True only once the expand morph has fully settled at rest (no active spring or drag),
     * allowing background shaders (e.g. AGSL fluid drift) to pause during 120Hz expand/collapse.
     */
    val isSettledExpanded: Boolean by derivedStateOf {
        expandedHandoffLatched && !isDragging && animatable.value >= MiniPlayerMorphEngine.SETTLED_HANDOFF_PROGRESS
    }

    val isVisible: Boolean by derivedStateOf {
        isMorphMounted ||
            animatable.value > 0.0005f ||
            animatable.targetValue > 0.0005f ||
            isDragging
    }

    /**
     * True while the morph overlay should intercept vertical-drag gestures. Releases immediately
     * during the final collapse settle (`p <= 0.14f`) so the resting MiniPlayer is NEVER locked out.
     */
    val shouldInterceptTouches: Boolean by derivedStateOf {
        when {
            isDragging -> true
            expandedHandoffLatched -> true
            morphDirection == MiniPlayerMorphDirection.EXPANDING ->
                isMorphMounted && (animatable.value > 0.02f || animatable.targetValue > 0.5f)
            else ->
                animatable.value > MiniPlayerMorphEngine.COLLAPSE_TOUCH_PASSTHROUGH_PROGRESS
        }
    }

    fun expand() {
        onDebugLog?.invoke("Expand requested")
        val myEpoch = ++transitionEpoch
        activeTransitionJob?.cancel()
        val wasVisible = isVisible
        isDragging = false
        expandedHandoffLatched = false
        lastExpandOriginWasDragCancel = false
        morphDirection = MiniPlayerMorphDirection.EXPANDING
        isMorphMounted = true
        hideRestingMiniPlayer = true
        activeTransitionJob = scope.launch {
            if (!wasVisible) {
                // Allow 1 frame for cold-mounted NowPlayingFullScreen composition & measurement
                // before starting the 120Hz expand spring so Frame 0 never jumps or drops.
                withFrameNanos { }
            }
            val liveVel = AmJellyPhysics.clampVelocity(animatable.velocity)
            runExpandSpringAndLatch(
                myEpoch = myEpoch,
                initialVelocity = liveVel,
                isProgrammatic = true,
            )
        }
    }

    fun collapse() {
        onDebugLog?.invoke("Collapse requested")
        val myEpoch = ++transitionEpoch
        activeTransitionJob?.cancel()
        isDragging = false
        expandedHandoffLatched = false
        lastExpandOriginWasDragCancel = false
        morphDirection = MiniPlayerMorphDirection.COLLAPSING
        marqueeResetEpoch += 1
        isMorphMounted = true
        hideRestingMiniPlayer = true
        activeTransitionJob = scope.launch {
            val startP = animatable.value
            val liveVel = AmJellyPhysics.clampVelocity(animatable.velocity)
            runCollapseSpringAndHandOffCleanly(
                myEpoch = myEpoch,
                startProgress = startP,
                initialVelocity = liveVel,
                isProgrammatic = true,
            )
        }
    }

    /**
     * Cancels an active collapse or predictive-back gesture started from fullscreen expanded and
     * springs back to `1f` with [lastExpandOriginWasDragCancel] = `true` so dynamic artwork keeps
     * `pausedCurrentFrame` and resumes from its paused timestamp instead of seeking to `0ms`.
     */
    fun cancelCollapseToExpanded() {
        onDebugLog?.invoke("Collapse canceled -> returning to expanded")
        val myEpoch = ++transitionEpoch
        activeTransitionJob?.cancel()
        isDragging = false
        expandedHandoffLatched = false
        lastExpandOriginWasDragCancel = true
        morphDirection = MiniPlayerMorphDirection.EXPANDING
        isMorphMounted = true
        hideRestingMiniPlayer = true
        activeTransitionJob = scope.launch {
            val liveVel = AmJellyPhysics.clampVelocity(animatable.velocity)
            runExpandSpringAndLatch(
                myEpoch = myEpoch,
                initialVelocity = liveVel,
                isProgrammatic = false,
            )
        }
    }

    fun beginInteractiveDrag(fromExpanded: Boolean) {
        transitionEpoch += 1
        activeTransitionJob?.cancel()
        activeTransitionJob = null
        dragStartedExpanded = fromExpanded
        expandedHandoffLatched = false
        lastExpandOriginWasDragCancel = false
        morphDirection = if (fromExpanded) {
            MiniPlayerMorphDirection.COLLAPSING
        } else {
            MiniPlayerMorphDirection.EXPANDING
        }
        isDragging = true
        isMorphMounted = true
        hideRestingMiniPlayer = true
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            animatable.stop()
        }
    }

    fun dragBy(deltaYPx: Float, travelDistancePx: Float) {
        val travel = travelDistancePx.coerceAtLeast(1f)
        lastTravelDistancePx = travel
        val deltaProgress = -deltaYPx / travel
        val next = AmJellyPhysics.applyNormalizedDragRubberBand(animatable.value + deltaProgress)
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            animatable.snapTo(next)
        }
    }

    fun settleInteractiveDrag(velocityYPxPerSec: Float, velocityThresholdPxPerSec: Float) {
        val myEpoch = ++transitionEpoch
        activeTransitionJob?.cancel()
        isDragging = false
        expandedHandoffLatched = false
        val p = animatable.value.coerceIn(0f, 1f)
        val shouldExpand = MiniPlayerMorphEngine.shouldExpandAfterDrag(
            progress = p,
            dragStartedExpanded = dragStartedExpanded,
            velocityYPxPerSec = velocityYPxPerSec,
            velocityThresholdPxPerSec = velocityThresholdPxPerSec,
        )
        val rawNormalizedVelocity = -velocityYPxPerSec / lastTravelDistancePx.coerceAtLeast(1f)
        val normalizedVelocity = if (rawNormalizedVelocity.isFinite()) {
            rawNormalizedVelocity.coerceIn(-6.5f, 6.5f)
        } else {
            0f
        }
        lastExpandOriginWasDragCancel = shouldExpand && dragStartedExpanded
        morphDirection = if (shouldExpand) {
            MiniPlayerMorphDirection.EXPANDING
        } else {
            MiniPlayerMorphDirection.COLLAPSING
        }
        isMorphMounted = true
        hideRestingMiniPlayer = true
        onDebugLog?.invoke(
            "Settle: origin=${if (dragStartedExpanded) "EXP" else "MINI"} p=${"%.2f".format(p)} vy=${velocityYPxPerSec.toInt()} -> ${if (shouldExpand) "EXPAND" else "COLLAPSE"}",
        )
        activeTransitionJob = scope.launch {
            if (shouldExpand) {
                runExpandSpringAndLatch(
                    myEpoch = myEpoch,
                    initialVelocity = normalizedVelocity,
                    isProgrammatic = false,
                )
            } else {
                runCollapseSpringAndHandOffCleanly(
                    myEpoch = myEpoch,
                    startProgress = p,
                    initialVelocity = normalizedVelocity,
                    isProgrammatic = false,
                )
            }
        }
    }

    private suspend fun runExpandSpringAndLatch(
        myEpoch: Long,
        initialVelocity: Float,
        isProgrammatic: Boolean,
    ) {
        val adaptiveProfile = if (isProgrammatic) {
            resolveProgrammaticSheetExpandProfile(initialVelocity)
        } else {
            resolveAdaptiveSheetExpandProfile(initialVelocity)
        }
        animatable.animateTo(
            targetValue = 1f,
            animationSpec = adaptiveProfile.toSpringSpec(motionConfig),
            initialVelocity = initialVelocity,
        ) {
            if (
                myEpoch == transitionEpoch &&
                !isDragging &&
                value >= MiniPlayerMorphEngine.SETTLED_HANDOFF_PROGRESS
            ) {
                expandedHandoffLatched = true
            }
        }
        if (myEpoch == transitionEpoch && !isDragging) {
            expandedHandoffLatched = true
            animatable.snapTo(1f)
        }
    }

    private suspend fun runCollapseSpringAndHandOffCleanly(
        myEpoch: Long,
        startProgress: Float,
        initialVelocity: Float,
        isProgrammatic: Boolean,
    ) {
        val profiles = MiniPlayerMorphEngine.selectCollapseProfiles(
            startProgress = startProgress,
            initialVerticalVelocity = initialVelocity,
        )
        if (
            !profiles.usesCushionRebound &&
            MiniPlayerMorphEngine.isCollapseReadyForEarlyHandoff(
                rawProgress = animatable.value,
                verticalVelocity = initialVelocity,
                usesCushionRebound = false,
            )
        ) {
            finalizeCollapseHandoff(myEpoch)
            return
        }

        val adaptiveVerticalProfile = if (isProgrammatic) {
            resolveProgrammaticSheetCollapseProfile(
                initialVelocity = initialVelocity,
                baseProfile = profiles.vertical,
                usesCushionRebound = profiles.usesCushionRebound,
            )
        } else if (profiles.usesCushionRebound) {
            resolveAdaptiveSheetCollapseProfile(
                initialVelocity = initialVelocity,
                baseProfile = profiles.vertical,
            )
        } else {
            profiles.vertical
        }
        coroutineScope {
            val springJob = launch {
                animatable.animateTo(
                    targetValue = 0f,
                    animationSpec = adaptiveVerticalProfile.toSpringSpec(motionConfig),
                    initialVelocity = initialVelocity,
                )
            }
            var crossedZeroOnce = !profiles.usesCushionRebound || startProgress <= 0.02f
            while (springJob.isActive) {
                withFrameNanos { }
                if (myEpoch != transitionEpoch || isDragging) return@coroutineScope
                val vVal = animatable.value
                if (vVal <= 0f) crossedZeroOnce = true
                if (
                    crossedZeroOnce &&
                    MiniPlayerMorphEngine.isCollapseReadyForEarlyHandoff(
                        rawProgress = vVal,
                        verticalVelocity = animatable.velocity,
                        usesCushionRebound = profiles.usesCushionRebound,
                    )
                ) {
                    springJob.cancel()
                    break
                }
            }
        }
        finalizeCollapseHandoff(myEpoch)
    }

    private suspend fun finalizeCollapseHandoff(myEpoch: Long) {
        if (myEpoch == transitionEpoch && !isDragging) {
            animatable.snapTo(0f)
            marqueeResetEpoch += 1
            lastExpandOriginWasDragCancel = false
            // Atomic single-commit handoff: reveal resting MiniPlayerBar and unmount morph overlay
            // in the same Snapshot state commit so two translucent glass pills never stack on the
            // same VSync frame (zero double-glass darkening flash, zero blank gap).
            hideRestingMiniPlayer = false
            isMorphMounted = false
        }
    }

    suspend fun snapProgress(value: Float) {
        animatable.snapTo(value.coerceIn(0f, 1f))
    }
}

/**
 * Speed multiplier for programmatic tap-to-open (`expand()`). Harmonic oscillator scaling
 * (`k' = k * 1.25^2 = 1.5625 * k`, giving `k' = 181.25f` at `v = 0` with `dampingRatio = 0.88f`)
 * brings 95% expand settle to ~292ms and 99.6% latch to ~400ms with delicate ~0.2% breathing room.
 */
internal const val PROGRAMMATIC_EXPAND_SPEED_MULTIPLIER: Float = 1.25f
internal const val PROGRAMMATIC_EXPAND_STIFFNESS_MULTIPLIER: Float =
    PROGRAMMATIC_EXPAND_SPEED_MULTIPLIER * PROGRAMMATIC_EXPAND_SPEED_MULTIPLIER

/**
 * Speed multiplier for programmatic back/button close (`collapse()`). Harmonic oscillator scaling
 * (`k' = k * 1.15^2 = 1.3225 * k`) with identical `dampingRatio` keeps collapse crisp without
 * altering cushion character or interactive drag-release physics.
 */
internal const val PROGRAMMATIC_COLLAPSE_SPEED_MULTIPLIER: Float = 1.15f
internal const val PROGRAMMATIC_COLLAPSE_STIFFNESS_MULTIPLIER: Float =
    PROGRAMMATIC_COLLAPSE_SPEED_MULTIPLIER * PROGRAMMATIC_COLLAPSE_SPEED_MULTIPLIER

/**
 * Computes the `1.25x` faster programmatic expand spring profile (`k' = 1.5625 * k`, same damping)
 * for a crisp ~290ms 95% Apple Music expand cadence across static and dynamic tracks.
 */
internal fun resolveProgrammaticSheetExpandProfile(initialVelocity: Float): AmJellySpringProfile {
    val base = resolveAdaptiveSheetExpandProfile(initialVelocity)
    return base.copy(stiffness = base.stiffness * PROGRAMMATIC_EXPAND_STIFFNESS_MULTIPLIER)
}

/**
 * Computes the `1.15x` faster programmatic collapse spring profile (`k' = 1.3225 * k`, same damping).
 */
internal fun resolveProgrammaticSheetCollapseProfile(
    initialVelocity: Float,
    baseProfile: AmJellySpringProfile = MiniPlayerMorphEngine.CollapseVerticalProfile,
    usesCushionRebound: Boolean = true,
): AmJellySpringProfile {
    val base = if (usesCushionRebound) {
        resolveAdaptiveSheetCollapseProfile(
            initialVelocity = initialVelocity,
            baseProfile = baseProfile,
        )
    } else {
        baseProfile
    }
    return base.copy(stiffness = base.stiffness * PROGRAMMATIC_COLLAPSE_STIFFNESS_MULTIPLIER)
}

/**
 * Computes a velocity-adaptive expand spring profile for interactive drag releases: crisp base
 * stiffness (`116f`, damping `0.88f`) on slow release so gentle upward swipes never feel sluggish,
 * scaling smoothly up to `172f` (damping `0.78f`) on brisk upward flings.
 */
internal fun resolveAdaptiveSheetExpandProfile(initialVelocity: Float): AmJellySpringProfile {
    val speed = if (initialVelocity.isFinite()) abs(initialVelocity) else 0f
    val t = ((speed - 0.15f) / 3.85f).coerceIn(0f, 1f)
    return AmJellySpringProfile(
        dampingRatio = lerp(0.88f, 0.78f, t),
        stiffness = lerp(116f, 172f, t),
        visibilityThreshold = MiniPlayerMorphEngine.ExpandVerticalProfile.visibilityThreshold,
    )
}

/**
 * Computes a velocity-adaptive collapse spring profile: gentle unhurried settle (`92f`, damping
 * `0.88f`) on tap or slow drag release, scaling smoothly into [baseProfile]'s higher stiffness
 * and deeper cushion (`148f`, damping `0.64f`) on fast downward swipes.
 */
internal fun resolveAdaptiveSheetCollapseProfile(
    initialVelocity: Float,
    baseProfile: AmJellySpringProfile = MiniPlayerMorphEngine.CollapseVerticalProfile,
): AmJellySpringProfile {
    val speed = if (initialVelocity.isFinite()) abs(initialVelocity) else 0f
    val t = ((speed - 0.15f) / 3.85f).coerceIn(0f, 1f)
    return AmJellySpringProfile(
        dampingRatio = lerp(0.88f, baseProfile.dampingRatio.coerceAtMost(0.88f), t),
        stiffness = lerp(92f, baseProfile.stiffness.coerceAtLeast(124f), t),
        visibilityThreshold = baseProfile.visibilityThreshold,
    )
}

@Composable
fun rememberMiniPlayerSheetState(
    onDebugLog: ((String) -> Unit)? = null,
): MiniPlayerSheetState {
    val scope = rememberCoroutineScope()
    val motionConfig = LocalAmMotionConfig.current
    return remember(scope) {
        MiniPlayerSheetState(
            scope = scope,
            motionConfig = motionConfig,
            onDebugLog = onDebugLog,
        )
    }.also {
        it.motionConfig = motionConfig
        it.onDebugLog = onDebugLog
    }
}
