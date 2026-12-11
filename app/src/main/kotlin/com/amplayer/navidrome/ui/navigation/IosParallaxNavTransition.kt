package com.amplayer.navidrome.ui.navigation

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.amplayer.navidrome.core.designsystem.components.LocalAmDockBackdropScrollSignal
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.LocalAmMotionConfig
import kotlin.math.roundToInt

/**
 * True while [IosParallaxNavHost] is actively animating between two routes.
 * Child detail screens can use this to bypass heavy nested offscreen backdrop shaders during the
 * short horizontal slide and restore full optical refraction as soon as the transition settles.
 */
val LocalIsNavTransitioning: ProvidableCompositionLocal<Boolean> =
    compositionLocalOf { false }

internal enum class NavTransitionMode {
    ROOT_FADE,
    PUSH,
    POP,
}

private data class NavRenderLayer<T>(
    val state: T,
    val key: Any,
    val isActive: Boolean,
)

/**
 * Deterministic 2-layer state machine driving [IosParallaxNavHost].
 *
 * Unlike Compose `AnimatedContent` (whose cached `contentMap` can capture stale direction flags,
 * invert static `targetContentZIndex` values across multi-depth pops, or abruptly yank/leave layers
 * mid-reversal when `Push` is immediately interrupted by `Pop`), this controller enforces:
 * - At most 2 rendered layers (`activeState` + optional `outgoingState`) at any instant.
 * - Strictly monotonic layer z-ordering: top moving sheet is always `1f`, underlying sheet `0f`.
 * - Pixel-exact mid-flight Push <-> Pop reversal (`pendingStartProgress = 1f - currentProgress`)
 *   preserving both composition slots with zero visual jump and zero stuck layers.
 * - Monotonic [transitionVersion] guarding cleanup so a cancelled transition can never clear a
 *   newer transition's outgoing layer.
 */
@Stable
internal class IosNavTransitionState<T>(
    initialState: T,
    initialKey: Any,
) {
    var activeState: T by mutableStateOf(initialState)
        private set

    var activeKey: Any by mutableStateOf(initialKey)
        private set

    var outgoingState: T? by mutableStateOf(null)
        private set

    var outgoingKey: Any? by mutableStateOf(null)
        private set

    var mode: NavTransitionMode by mutableStateOf(NavTransitionMode.ROOT_FADE)
        private set

    var transitionVersion: Int by mutableIntStateOf(0)
        private set

    var suppressOutgoingVersion: Int by mutableIntStateOf(-1)
        private set

    var pendingStartProgress: Float = 1f
        private set

    val isTransitioning: Boolean
        get() = outgoingState != null

    /**
     * True while an external overlay (such as a live settled `AlbumZoomTransitionHost`) owns
     * rendering the outgoing sheet for the current PUSH transition, so [IosParallaxNavHost]
     * renders only the incoming sheet on top without flashing or remounting the outgoing page.
     */
    val isSuppressingOutgoing: Boolean
        get() = outgoingState != null && suppressOutgoingVersion == transitionVersion

    /**
     * Applies a new target route synchronously. Returns `true` if a new transition started.
     */
    fun onTargetChanged(
        nextState: T,
        nextKey: Any,
        isRootSwitch: Boolean,
        isForward: Boolean,
        currentProgress: Float,
        outgoingOverrideState: T? = null,
        outgoingOverrideKey: Any? = null,
        suppressOutgoing: Boolean = false,
    ): Boolean {
        if (nextKey == activeKey) {
            activeState = nextState
            return false
        }

        val nextMode = when {
            isRootSwitch -> NavTransitionMode.ROOT_FADE
            isForward -> NavTransitionMode.PUSH
            else -> NavTransitionMode.POP
        }

        val useOverride = outgoingOverrideState != null &&
            outgoingOverrideKey != null &&
            outgoingOverrideKey != nextKey &&
            !isRootSwitch

        val isExactReversal = !useOverride &&
            outgoingState != null &&
            outgoingKey == nextKey &&
            ((mode == NavTransitionMode.PUSH && nextMode == NavTransitionMode.POP) ||
                (mode == NavTransitionMode.POP && nextMode == NavTransitionMode.PUSH) ||
                (mode == NavTransitionMode.ROOT_FADE && nextMode == NavTransitionMode.ROOT_FADE))

        val prevActiveState = activeState
        val prevActiveKey = activeKey

        outgoingState = if (useOverride) outgoingOverrideState else prevActiveState
        outgoingKey = if (useOverride) outgoingOverrideKey else prevActiveKey
        activeState = nextState
        activeKey = nextKey
        mode = nextMode
        pendingStartProgress = if (isExactReversal) {
            (1f - currentProgress).coerceIn(0f, 1f)
        } else {
            0f
        }
        transitionVersion += 1
        suppressOutgoingVersion = if (useOverride && suppressOutgoing && nextMode == NavTransitionMode.PUSH) {
            transitionVersion
        } else {
            -1
        }
        return true
    }

    /**
     * Completes a transition if [completedVersion] is still the latest transition.
     */
    fun onTransitionFinished(completedVersion: Int) {
        if (transitionVersion == completedVersion) {
            outgoingState = null
            outgoingKey = null
            suppressOutgoingVersion = -1
        }
    }

    fun activeLayerZIndex(): Float = when {
        outgoingState == null -> 0f
        mode == NavTransitionMode.POP -> 0f
        else -> 1f
    }

    fun outgoingLayerZIndex(): Float = when (mode) {
        NavTransitionMode.POP -> 1f
        NavTransitionMode.PUSH, NavTransitionMode.ROOT_FADE -> 0f
    }
}

internal const val ROOT_FADE_DURATION_MS: Int = 320
internal const val ROOT_FADE_MIN_REVERSAL_DURATION_MS: Int = 75
internal const val ROOT_FADE_INCOMING_START_SCALE: Float = 0.985f
internal const val POP_STIFFNESS_SCALE: Float = 0.98f

/**
 * Returns true on a fresh [NavTransitionMode.PUSH] or [NavTransitionMode.POP] starting at `0f` so
 * [IosParallaxNavHost] waits one choreographer frame for the incoming/re-mounted route's initial
 * composition and measure pass before starting the spring clock.
 */
internal fun shouldDeferFirstFrameForPush(mode: NavTransitionMode, startProgress: Float): Boolean =
    (mode == NavTransitionMode.PUSH || mode == NavTransitionMode.POP) &&
        startProgress.isFinite() &&
        startProgress <= 0.001f

/**
 * Calibrates [NavTransitionMode.POP] slide-back stiffness (`stiffness * 0.98`) so popping a
 * detail route feels nearly as crisp and responsive as pushing it.
 */
internal fun popTransitionStiffness(pushStiffness: Float): Float {
    val safePush = if (pushStiffness.isFinite()) pushStiffness.coerceAtLeast(1f) else 310f
    return (safePush * POP_STIFFNESS_SCALE).coerceAtLeast(0.5f)
}

/**
 * Keeps the outgoing root tab at full opacity underneath (`zIndex = 0f`) while the incoming opaque
 * tab fades `0f -> 1f` on top (`zIndex = 1f`), eliminating mid-transition transparency dips.
 */
internal fun rootFadeLayerAlpha(isActive: Boolean, progress: Float): Float =
    if (isActive) progress.coerceIn(0f, 1f) else 1f

/**
 * Subtle MeiloX-calibrated entrance scale (`0.985f -> 1f`) for the incoming root tab layer while
 * keeping the outgoing layer stationary underneath.
 */
internal fun rootFadeLayerScale(isActive: Boolean, progress: Float): Float =
    if (isActive) {
        val p = progress.coerceIn(0f, 1f)
        ROOT_FADE_INCOMING_START_SCALE + (1f - ROOT_FADE_INCOMING_START_SCALE) * p
    } else {
        1f
    }

internal fun rootFadeDurationMillis(startProgress: Float): Int {
    val remaining = (1f - startProgress.coerceIn(0f, 1f))
    return (ROOT_FADE_DURATION_MS * remaining)
        .roundToInt()
        .coerceIn(ROOT_FADE_MIN_REVERSAL_DURATION_MS, ROOT_FADE_DURATION_MS)
}

/**
 * Interruption-safe iOS horizontal parallax navigation transition:
 * - **Push**: incoming detail screen glides in from `+100% -> 0%` on top (`zIndex = 1f`) with a
 *   soft left-edge elevation shadow while the outgoing parent shifts `0% -> -24%` behind a light
 *   dim scrim (zero extra offscreen layer allocation).
 * - **Pop**: outgoing top detail screen glides out `0% -> +100%` cleanly on top (`zIndex = 1f`)
 *   while the underlying parent returns smoothly `-24% -> 0%` behind (`zIndex = 0f`).
 * - **Mid-flight reversals (Push <-> Pop and rapid A -> B -> A root tab switches)**: reverse
 *   smoothly from the exact in-flight progress with zero jump and preserved composition slots.
 * - **Root tab switch**: zero-flash opaque-underneath fade (`outgoing alpha = 1f`, `active alpha =
 *   0f -> 1f`) over a solid canvas surface.
 */
@Composable
fun <T> IosParallaxNavHost(
    targetState: T,
    isRootSwitch: Boolean,
    isForward: Boolean,
    modifier: Modifier = Modifier,
    contentKey: (T) -> Any = { it as Any },
    outgoingOverrideState: T? = null,
    suppressOutgoingForOverride: Boolean = false,
    containerColor: Color = AmTheme.colors.bgCanvas,
    onProgressProviderReady: (((() -> Float)?) -> Unit)? = null,
    onSuppressedTransitionEnded: (() -> Unit)? = null,
    content: @Composable (T) -> Unit,
) {
    val motionConfig = LocalAmMotionConfig.current
    val resolvedKey = contentKey(targetState)
    val currentOnSuppressedTransitionEnded by rememberUpdatedState(onSuppressedTransitionEnded)

    val navState = remember {
        IosNavTransitionState(
            initialState = targetState,
            initialKey = resolvedKey,
        )
    }
    val progress = remember { Animatable(1f) }
    var animatedVersion by remember { mutableIntStateOf(0) }

    // Read progress.value ONLY when target route changes and outside Snapshot observation so the
    // 120Hz spring animation NEVER triggers per-frame recomposition of IosParallaxNavHost.
    if (resolvedKey != navState.activeKey || navState.activeState != targetState) {
        val currentProgress = Snapshot.withoutReadObservation {
            if (animatedVersion == navState.transitionVersion) {
                progress.value.coerceIn(0f, 1f)
            } else {
                navState.pendingStartProgress
            }
        }
        val overrideKey = outgoingOverrideState?.let(contentKey)
        navState.onTargetChanged(
            nextState = targetState,
            nextKey = resolvedKey,
            isRootSwitch = isRootSwitch,
            isForward = isForward,
            currentProgress = currentProgress,
            outgoingOverrideState = outgoingOverrideState,
            outgoingOverrideKey = overrideKey,
            suppressOutgoing = suppressOutgoingForOverride,
        )
    }

    val currentVersion = navState.transitionVersion
    LaunchedEffect(currentVersion) {
        if (currentVersion == 0) return@LaunchedEffect
        val wasSuppressingThisVersion = navState.suppressOutgoingVersion == currentVersion
        val start = navState.pendingStartProgress.coerceIn(0f, 1f)
        progress.snapTo(start)
        animatedVersion = currentVersion
        if (start < 0.999f) {
            if (shouldDeferFirstFrameForPush(mode = navState.mode, startProgress = start)) {
                // Let the incoming route complete its initial composition, lazy-item measure, and
                // Frame-0 GPU display-list commit offscreen before starting the spring clock so
                // heavy list pushes (e.g. Library -> Artists) never drop their opening frames.
                withFrameNanos { }
                if (navState.mode == NavTransitionMode.PUSH) {
                    withFrameNanos { }
                }
            }
            val spec = when (navState.mode) {
                NavTransitionMode.ROOT_FADE -> tween<Float>(
                    durationMillis = rootFadeDurationMillis(start),
                    easing = FastOutSlowInEasing,
                )
                NavTransitionMode.PUSH -> {
                    val base = motionConfig.pagePushSpring()
                    SpringSpec(
                        dampingRatio = base.dampingRatio,
                        stiffness = base.stiffness,
                        visibilityThreshold = 0.002f,
                    )
                }
                NavTransitionMode.POP -> {
                    val base = motionConfig.pagePushSpring()
                    SpringSpec(
                        dampingRatio = base.dampingRatio,
                        stiffness = popTransitionStiffness(base.stiffness),
                        visibilityThreshold = 0.002f,
                    )
                }
            }
            progress.animateTo(targetValue = 1f, animationSpec = spec)
        }
        navState.onTransitionFinished(currentVersion)
        if (wasSuppressingThisVersion) {
            currentOnSuppressedTransitionEnded?.invoke()
        }
    }

    val readProgress: () -> Float = remember(navState, progress) {
        {
            if (animatedVersion == navState.transitionVersion) {
                progress.value.coerceIn(0f, 1f)
            } else {
                navState.pendingStartProgress.coerceIn(0f, 1f)
            }
        }
    }

    DisposableEffect(onProgressProviderReady, readProgress) {
        onProgressProviderReady?.invoke(readProgress)
        onDispose {
            onProgressProviderReady?.invoke(null)
        }
    }

    val isTransitioning = navState.isTransitioning
    val isSuppressingOutgoing = navState.isSuppressingOutgoing
    var wasSuppressingOutgoing by remember { mutableStateOf(false) }
    LaunchedEffect(isSuppressingOutgoing) {
        if (wasSuppressingOutgoing && !isSuppressingOutgoing) {
            currentOnSuppressedTransitionEnded?.invoke()
        }
        wasSuppressingOutgoing = isSuppressingOutgoing
    }

    val dockScrollSignal = LocalAmDockBackdropScrollSignal.current
    val navTransitionSignalKey = remember { Any() }
    // Pause behind-dock GPU luminance readbacks (`probeLayer.toImageBitmap()`) while horizontal
    // push/pop transitions are animating so no 220ms mid-slide GPU pipeline stall drops frames.
    DisposableEffect(dockScrollSignal, navTransitionSignalKey, isTransitioning) {
        dockScrollSignal?.setSourceScrolling(navTransitionSignalKey, isTransitioning)
        onDispose {
            dockScrollSignal?.clearSource(navTransitionSignalKey)
        }
    }
    val outgoing = navState.outgoingState
    val outgoingKey = navState.outgoingKey
    val active = navState.activeState
    val activeKey = navState.activeKey
    val mode = navState.mode

    val layers = if (outgoing != null && outgoingKey != null && !isSuppressingOutgoing) {
        listOf(
            NavRenderLayer(state = outgoing, key = outgoingKey, isActive = false),
            NavRenderLayer(state = active, key = activeKey, isActive = true),
        )
    } else {
        listOf(
            NavRenderLayer(state = active, key = activeKey, isActive = true),
        )
    }

    val edgeShadowBrush = remember {
        Brush.horizontalGradient(
            colors = listOf(
                Color.Black.copy(alpha = 0.18f),
                Color.Transparent,
            ),
        )
    }

    val showContainerBackground = !isSuppressingOutgoing && containerColor.alpha > 0.001f

    CompositionLocalProvider(LocalIsNavTransitioning provides isTransitioning) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .then(if (showContainerBackground) Modifier.background(containerColor) else Modifier)
                .clipToBounds(),
        ) {
            // Unified keyed sibling loop preserves composition slots (e.g. LazyListState) across
            // mid-flight Push <-> Pop reversals and when the exiting layer finishes and disposes.
            layers.forEach { layer ->
                key(layer.key) {
                    val layerZ = if (layer.isActive) {
                        navState.activeLayerZIndex()
                    } else {
                        navState.outgoingLayerZIndex()
                    }
                    val isTopMovingSheet = isTransitioning && when (mode) {
                        NavTransitionMode.PUSH -> layer.isActive
                        NavTransitionMode.POP -> !layer.isActive
                        NavTransitionMode.ROOT_FADE -> false
                    }
                    val isUnderlyingSheet = isTransitioning && when (mode) {
                        NavTransitionMode.PUSH -> !layer.isActive
                        NavTransitionMode.POP -> layer.isActive
                        NavTransitionMode.ROOT_FADE -> false
                    }

                    val interactionBlocker = if (!layer.isActive) {
                        Modifier.pointerInput(layer.key) {
                            awaitPointerEventScope {
                                while (true) {
                                    val event = awaitPointerEvent(PointerEventPass.Initial)
                                    event.changes.forEach { it.consume() }
                                }
                            }
                        }
                    } else {
                        Modifier
                    }

                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .zIndex(layerZ)
                            .graphicsLayer {
                                if (!isTransitioning) {
                                    translationX = 0f
                                    scaleX = 1f
                                    scaleY = 1f
                                    alpha = 1f
                                } else {
                                    val p = readProgress()
                                    when (mode) {
                                        NavTransitionMode.ROOT_FADE -> {
                                            translationX = 0f
                                            val s = rootFadeLayerScale(isActive = layer.isActive, progress = p)
                                            scaleX = s
                                            scaleY = s
                                            alpha = rootFadeLayerAlpha(isActive = layer.isActive, progress = p)
                                        }

                                        NavTransitionMode.PUSH -> {
                                            translationX = if (layer.isActive) {
                                                size.width * (1f - p)
                                            } else {
                                                -(size.width * 0.24f) * p
                                            }
                                            scaleX = 1f
                                            scaleY = 1f
                                            alpha = 1f
                                        }

                                        NavTransitionMode.POP -> {
                                            translationX = if (layer.isActive) {
                                                -(size.width * 0.24f) * (1f - p)
                                            } else {
                                                size.width * p
                                            }
                                            scaleX = 1f
                                            scaleY = 1f
                                            alpha = 1f
                                        }
                                    }
                                }
                            }
                            .then(interactionBlocker),
                    ) {
                        content(layer.state)

                        if (isUnderlyingSheet) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .graphicsLayer {
                                        val p = readProgress()
                                        val dimFraction = if (mode == NavTransitionMode.PUSH) p else (1f - p)
                                        alpha = (dimFraction * 0.16f).coerceIn(0f, 0.16f)
                                    }
                                    .background(Color.Black),
                            )
                        }

                        if (isTopMovingSheet) {
                            Box(
                                modifier = Modifier
                                    .align(Alignment.CenterStart)
                                    .fillMaxHeight()
                                    .width(14.dp)
                                    .graphicsLayer { alpha = (1f - readProgress()).coerceIn(0f, 1f) }
                                    .background(edgeShadowBrush),
                            )
                        }
                    }
                }
            }
        }
    }
}
