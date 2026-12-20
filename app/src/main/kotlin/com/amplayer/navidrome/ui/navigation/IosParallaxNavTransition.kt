package com.amplayer.navidrome.ui.navigation

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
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
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.CompositingStrategy
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.ScaleFactor
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.amplayer.navidrome.core.designsystem.components.AmGaussianShadowPainter
import com.amplayer.navidrome.core.designsystem.components.LocalAmDockBackdropScrollSignal
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.LocalAmMotionConfig
import com.amplayer.navidrome.core.designsystem.theme.tabularNumbers
import com.amplayer.navidrome.core.jelly.LocalJellyTimeScale
import com.amplayer.navidrome.core.liquidglass.physics.rememberReducedMotion
import com.amplayer.navidrome.ui.home.HomeHeroAlbumCardBottomBlurBackdrop
import com.amplayer.navidrome.ui.home.HomeHeroAlbumCardEditorialOverlay
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.distinctUntilChanged
import ui.feice.mochi.anim.mochiReduceMotion
import ui.feice.mochi.basic.MochiBadge
import ui.feice.mochi.basic.Text
import ui.feice.mochi.effect.content.mochiBlur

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
    ANCHOR_EXPAND,
    ANCHOR_COLLAPSE,
    LIBRARY_TITLE_EXPAND,
    LIBRARY_TITLE_COLLAPSE,
}

private data class NavRenderLayer<T>(
    val state: T,
    val key: Any,
    val isActive: Boolean,
)

private class ClosingAnchorRecordState {
    var hasRecorded: Boolean by mutableStateOf(false)
    var recordedSize: IntSize = IntSize.Zero
}

private fun DrawScope.drawAnchorCardGaussianShadow(
    painter: AmGaussianShadowPainter,
    rect: Rect,
    cornerRadiusPx: Float,
    elevationDp: Float,
    shellAlpha: Float,
) {
    val safeElevation = if (elevationDp.isFinite()) elevationDp.coerceAtLeast(0f) else 0f
    val safeAlpha = if (shellAlpha.isFinite()) shellAlpha.coerceIn(0f, 1f) else 0f
    if (safeElevation <= 0.1f || safeAlpha <= 0.002f) return
    val elevationFraction = (safeElevation / AnchorCardTransitionSpec.CARD_MAX_ELEVATION_DP)
        .coerceIn(0f, 1f)
    painter.draw(
        drawScope = this,
        rect = rect,
        cornerRadiusPx = cornerRadiusPx,
        blurRadiusPx = (safeElevation * 1.25f).dp.toPx(),
        offsetYPx = (safeElevation * 0.45f).dp.toPx(),
        alpha = 0.24f * elevationFraction * safeAlpha,
    )
}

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

    /** Source-card rect captured for the in-flight ANCHOR_EXPAND / ANCHOR_COLLAPSE flight. */
    var activeAnchorRect: AnchorCardHostRect? by mutableStateOf(null)
        private set

    /** Source-row geometry captured for the in-flight LIBRARY_TITLE_EXPAND / COLLAPSE flight. */
    var activeTitleZoomSource: LibraryTitleZoomSourceHostGeometry? by mutableStateOf(null)
        private set

    /** Destination title geometry captured on close for LIBRARY_TITLE_COLLAPSE (or reversal). */
    var activeTitleZoomTarget: LibraryTitleZoomTargetHostGeometry? by mutableStateOf(null)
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
        anchorRect: AnchorCardHostRect? = null,
        titleZoomSource: LibraryTitleZoomSourceHostGeometry? = null,
        titleZoomTarget: LibraryTitleZoomTargetHostGeometry? = null,
    ): Boolean {
        if (nextKey == activeKey) {
            activeState = nextState
            return false
        }

        val useOverride = outgoingOverrideState != null &&
            outgoingOverrideKey != null &&
            outgoingOverrideKey != nextKey &&
            !isRootSwitch

        val isPotentialReversal = !useOverride && outgoingState != null && outgoingKey == nextKey
        val hasTitleZoom = titleZoomSource != null ||
            (isPotentialReversal && activeTitleZoomSource != null)
        // A mid-flight reversal may resolve no fresh rect (the card left the viewport); in that
        // case the conserved rect from the interrupted leg still selects the anchor mode so the
        // page collapses back into the exact same card instead of snapping to a horizontal Pop.
        val hasAnchor = !hasTitleZoom &&
            (anchorRect != null || (isPotentialReversal && activeAnchorRect != null))
        val nextMode = when {
            isRootSwitch -> NavTransitionMode.ROOT_FADE
            suppressOutgoing -> if (isForward) {
                NavTransitionMode.PUSH
            } else {
                NavTransitionMode.POP
            }
            hasTitleZoom -> if (isForward) {
                NavTransitionMode.LIBRARY_TITLE_EXPAND
            } else {
                NavTransitionMode.LIBRARY_TITLE_COLLAPSE
            }
            hasAnchor -> if (isForward) {
                NavTransitionMode.ANCHOR_EXPAND
            } else {
                NavTransitionMode.ANCHOR_COLLAPSE
            }
            isForward -> NavTransitionMode.PUSH
            else -> NavTransitionMode.POP
        }

        val isExactReversal = !useOverride &&
            outgoingState != null &&
            outgoingKey == nextKey &&
            ((mode == NavTransitionMode.PUSH && nextMode == NavTransitionMode.POP) ||
                (mode == NavTransitionMode.POP && nextMode == NavTransitionMode.PUSH) ||
                (mode == NavTransitionMode.ANCHOR_EXPAND && nextMode == NavTransitionMode.ANCHOR_COLLAPSE) ||
                (mode == NavTransitionMode.ANCHOR_COLLAPSE && nextMode == NavTransitionMode.ANCHOR_EXPAND) ||
                (mode == NavTransitionMode.LIBRARY_TITLE_EXPAND && nextMode == NavTransitionMode.LIBRARY_TITLE_COLLAPSE) ||
                (mode == NavTransitionMode.LIBRARY_TITLE_COLLAPSE && nextMode == NavTransitionMode.LIBRARY_TITLE_EXPAND) ||
                (mode == NavTransitionMode.ROOT_FADE && nextMode == NavTransitionMode.ROOT_FADE))

        val prevActiveState = activeState
        val prevActiveKey = activeKey
        val prevAnchorRect = activeAnchorRect
        val prevTitleZoomSource = activeTitleZoomSource
        val prevTitleZoomTarget = activeTitleZoomTarget

        outgoingState = if (useOverride) outgoingOverrideState else prevActiveState
        outgoingKey = if (useOverride) outgoingOverrideKey else prevActiveKey
        activeState = nextState
        activeKey = nextKey
        mode = nextMode
        activeAnchorRect = when {
            isRootSwitch || hasTitleZoom -> null
            // Mid-flight reversal keeps the exact anchor rect captured by the interrupted leg so
            // the card collapses back into the very same source card with zero jump.
            isExactReversal -> anchorRect ?: prevAnchorRect
            else -> anchorRect
        }
        activeTitleZoomSource = when {
            isRootSwitch || !hasTitleZoom -> null
            isExactReversal -> titleZoomSource ?: prevTitleZoomSource
            else -> titleZoomSource
        }
        activeTitleZoomTarget = when {
            isRootSwitch || !hasTitleZoom -> null
            isExactReversal -> titleZoomTarget ?: prevTitleZoomTarget
            else -> titleZoomTarget
        }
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
            activeAnchorRect = null
            activeTitleZoomSource = null
            activeTitleZoomTarget = null
        }
    }

    fun activeLayerZIndex(): Float = when {
        outgoingState == null -> 0f
        mode == NavTransitionMode.ANCHOR_COLLAPSE ||
            mode == NavTransitionMode.LIBRARY_TITLE_COLLAPSE ||
            mode == NavTransitionMode.POP -> 0f
        else -> 1f
    }

    fun outgoingLayerZIndex(): Float = when (mode) {
        NavTransitionMode.POP,
        NavTransitionMode.ANCHOR_COLLAPSE,
        NavTransitionMode.LIBRARY_TITLE_COLLAPSE,
        -> 1f
        NavTransitionMode.PUSH,
        NavTransitionMode.ROOT_FADE,
        NavTransitionMode.ANCHOR_EXPAND,
        NavTransitionMode.LIBRARY_TITLE_EXPAND,
        -> 0f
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
    (
        mode == NavTransitionMode.PUSH ||
            mode == NavTransitionMode.POP ||
            mode == NavTransitionMode.ANCHOR_EXPAND ||
            mode == NavTransitionMode.ANCHOR_COLLAPSE ||
            mode == NavTransitionMode.LIBRARY_TITLE_EXPAND ||
            mode == NavTransitionMode.LIBRARY_TITLE_COLLAPSE
        ) &&
        startProgress.isFinite() &&
        startProgress <= 0.001f

/**
 * Shares Motion Lab's spring-time stretch with the anchor container transform:
 * `k' = k * f^2` preserves damping while stretching flight duration by `1 / f`.
 */
internal fun scaledStiffness(baseStiffness: Float, slowMotionFactor: Float): Float {
    val safeBase = if (baseStiffness.isFinite()) baseStiffness.coerceAtLeast(0.5f) else 0.5f
    val safeFactor = if (slowMotionFactor.isFinite()) slowMotionFactor.coerceIn(0.05f, 4f) else 1f
    return (safeBase * safeFactor * safeFactor).coerceAtLeast(0.5f)
}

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
    resolveTitleZoom: ((outgoing: T, incoming: T, isForward: Boolean) -> Pair<LibraryTitleZoomSourceHostGeometry, LibraryTitleZoomTargetHostGeometry?>?)? = null,
    resolveAnchorRect: ((outgoing: T, incoming: T, isForward: Boolean) -> AnchorCardHostRect?)? = null,
    predictiveBackState: AnchorPredictiveBackState<T>? = null,
    content: @Composable (T) -> Unit,
) {
    val motionConfig = LocalAmMotionConfig.current
    val reduceMotion = mochiReduceMotion() || rememberReducedMotion()
    val slowMotionFactor = motionConfig.slowMotionFactor
    val jellyTimeScale = LocalJellyTimeScale.current
    val density = LocalDensity.current
    val statusBarTopPx = WindowInsets.statusBars.getTop(density).toFloat()
    val anchorRegistry = LocalAnchorCardRegistry.current
    val titleZoomRegistry = LocalLibraryTitleZoomRegistry.current
    val albumZoomController = LocalAlbumZoomController.current
    val amLargeTitleStyle = AmTheme.typography.largeTitle
    val amLabelPrimaryColor = AmTheme.colors.labelPrimary
    val isDarkTheme = AmTheme.colors.isDark
    var hostOriginInRoot by remember { mutableStateOf(Offset.Zero) }
    var hostSizePx by remember { mutableStateOf(Size.Zero) }
    val resolvedKey = contentKey(targetState)
    val currentOnSuppressedTransitionEnded by rememberUpdatedState(onSuppressedTransitionEnded)

    val navState = remember {
        IosNavTransitionState(
            initialState = targetState,
            initialKey = resolvedKey,
        )
    }
    var activeCommitStart by remember {
        mutableStateOf<AnchorPredictiveBackState.PredictiveCommitStart?>(null)
    }
    val progress = remember { Animatable(1f) }
    var animatedVersion by remember { mutableIntStateOf(0) }
    val closingAnchorLayer = rememberGraphicsLayer().apply {
        compositingStrategy = CompositingStrategy.Offscreen
    }
    val closingAnchorRecordState = remember { ClosingAnchorRecordState() }
    val anchorCardShadowPainter = remember { AmGaussianShadowPainter() }
    val collapseDissolveAlpha = remember { Animatable(1f) }
    var collapseDissolveVersion by remember { mutableIntStateOf(0) }
    val readDissolveAlpha: () -> Float = remember(navState, collapseDissolveAlpha) {
        {
            if (collapseDissolveVersion == navState.transitionVersion) {
                collapseDissolveAlpha.value.coerceIn(0f, 1f)
            } else {
                1f
            }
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
    // 0f = source row/card, 1f = fully expanded page (collapsed page during COLLAPSE).
    val readExpandFraction: () -> Float = remember(navState, readProgress) {
        {
            val p = readProgress().coerceIn(0f, 1f)
            if (
                navState.mode == NavTransitionMode.ANCHOR_EXPAND ||
                navState.mode == NavTransitionMode.LIBRARY_TITLE_EXPAND
            ) {
                p
            } else {
                1f - p
            }
        }
    }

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
        val canResolveShared = resolvedKey != navState.activeKey &&
            !isRootSwitch &&
            !suppressOutgoingForOverride
        val titleZoomPair = if (canResolveShared) {
            resolveTitleZoom?.invoke(navState.activeState, targetState, isForward)
        } else {
            null
        }
        val anchorRect = if (canResolveShared && titleZoomPair == null) {
            resolveAnchorRect?.invoke(navState.activeState, targetState, isForward)
        } else {
            null
        }
        val started = navState.onTargetChanged(
            nextState = targetState,
            nextKey = resolvedKey,
            isRootSwitch = isRootSwitch,
            isForward = isForward,
            currentProgress = currentProgress,
            outgoingOverrideState = outgoingOverrideState,
            outgoingOverrideKey = overrideKey,
            suppressOutgoing = suppressOutgoingForOverride,
            anchorRect = anchorRect,
            titleZoomSource = titleZoomPair?.first,
            titleZoomTarget = titleZoomPair?.second,
        )
        if (started) {
            closingAnchorRecordState.hasRecorded = false
            closingAnchorRecordState.recordedSize = IntSize.Zero
            val resolvedTitleSource = navState.activeTitleZoomSource
            val resolvedAnchor = navState.activeAnchorRect
            val flightKey = resolvedAnchor?.anchorKey
            if (
                !reduceMotion &&
                (navState.mode == NavTransitionMode.LIBRARY_TITLE_EXPAND ||
                    navState.mode == NavTransitionMode.LIBRARY_TITLE_COLLAPSE) &&
                resolvedTitleSource != null
            ) {
                activeCommitStart = null
                predictiveBackState?.clearPendingCommitStart()
                anchorRegistry?.clearFlight(clearRetained = isRootSwitch)
                val candidateKey = resolvedTitleSource.payload.topChromeKey
                if (candidateKey != null) {
                    val liveChrome = albumZoomController?.resolveSourceTopChrome(candidateKey)
                    val liveBottom = if (
                        liveChrome != null &&
                        liveChrome.hasRecorded &&
                        liveChrome.recordedSize.height > 0
                    ) {
                        liveChrome.originInRoot.y + liveChrome.recordedSize.height
                    } else {
                        0f
                    }
                    if (liveBottom > 0f) {
                        titleZoomRegistry?.updateTopChromeBottom(candidateKey, liveBottom)
                    }
                }
                titleZoomRegistry?.beginFlight(
                    source = resolvedTitleSource,
                    target = navState.activeTitleZoomTarget,
                    isClosing = navState.mode == NavTransitionMode.LIBRARY_TITLE_COLLAPSE,
                    readExpandFraction = readExpandFraction,
                )
            } else if (!reduceMotion &&
                (navState.mode == NavTransitionMode.ANCHOR_EXPAND ||
                    navState.mode == NavTransitionMode.ANCHOR_COLLAPSE) &&
                flightKey != null
            ) {
                titleZoomRegistry?.clearFlight(clearAllRetained = isRootSwitch)
                val candidateKey = resolvedAnchor.topChromeKey
                if (candidateKey != null) {
                    val liveChrome = albumZoomController?.resolveSourceTopChrome(candidateKey)
                    val liveBottom = if (
                        liveChrome != null &&
                        liveChrome.hasRecorded &&
                        liveChrome.recordedSize.height > 0
                    ) {
                        liveChrome.originInRoot.y + liveChrome.recordedSize.height
                    } else {
                        0f
                    }
                    if (liveBottom > 0f) {
                        anchorRegistry?.updateTopChromeBottom(candidateKey, liveBottom)
                    }
                }
                val commitStart = if (navState.mode == NavTransitionMode.ANCHOR_COLLAPSE) {
                    predictiveBackState?.consumeCommitStart(flightKey)
                } else {
                    predictiveBackState?.clearPendingCommitStart()
                    null
                }
                activeCommitStart = commitStart
                val hasCoverBridgeOnStart = resolvedAnchor.isHeroCard && (
                    (resolvedAnchor.hasEditorialBridge &&
                        anchorRegistry?.resolveHeroBridge(flightKey, resolvedAnchor.sourceId)?.painter != null) ||
                        anchorRegistry?.resolvePainter(flightKey, resolvedAnchor.sourceId) != null
                    )
                val hasListRowBridgeOnStart = !resolvedAnchor.isHeroCard &&
                    anchorRegistry?.resolveListRowBridge(flightKey) != null
                anchorRegistry?.beginFlight(
                    key = flightKey,
                    hasSourceBridge = hasCoverBridgeOnStart || hasListRowBridgeOnStart,
                    isClosing = navState.mode == NavTransitionMode.ANCHOR_COLLAPSE,
                    readExpandFraction = readExpandFraction,
                    topChromeKey = candidateKey,
                    anchorRect = resolvedAnchor,
                    containerColor = containerColor,
                    closingStartRect = commitStart?.startRect,
                    closingStartCornerDp = commitStart?.startCornerDp,
                )
            } else {
                activeCommitStart = null
                predictiveBackState?.clearPendingCommitStart()
                anchorRegistry?.clearFlight(clearRetained = isRootSwitch)
                titleZoomRegistry?.clearFlight(clearAllRetained = isRootSwitch)
            }
        }
    }

    val currentVersion = navState.transitionVersion
    LaunchedEffect(currentVersion) {
        if (currentVersion == 0) return@LaunchedEffect
        val wasSuppressingThisVersion = navState.suppressOutgoingVersion == currentVersion
        val start = navState.pendingStartProgress.coerceIn(0f, 1f)
        progress.snapTo(start)
        animatedVersion = currentVersion
        if (start < 0.999f) {
            if (
                activeCommitStart == null &&
                shouldDeferFirstFrameForPush(mode = navState.mode, startProgress = start)
            ) {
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
                NavTransitionMode.ANCHOR_EXPAND -> if (reduceMotion) {
                    tween<Float>(durationMillis = 160)
                } else {
                    SpringSpec(
                        dampingRatio = AnchorCardTransitionSpec.OPEN_DAMPING_RATIO,
                        stiffness = scaledStiffness(
                            baseStiffness = AnchorCardTransitionSpec.OPEN_STIFFNESS,
                            slowMotionFactor = slowMotionFactor,
                        ),
                        visibilityThreshold = AnchorCardTransitionSpec.VISIBILITY_THRESHOLD,
                    )
                }
                NavTransitionMode.ANCHOR_COLLAPSE -> if (reduceMotion) {
                    tween<Float>(durationMillis = 150)
                } else {
                    SpringSpec(
                        dampingRatio = AnchorCardTransitionSpec.EXIT_DAMPING_RATIO,
                        stiffness = scaledStiffness(
                            baseStiffness = AnchorCardTransitionSpec.EXIT_STIFFNESS,
                            slowMotionFactor = slowMotionFactor,
                        ),
                        visibilityThreshold = AnchorCardTransitionSpec.VISIBILITY_THRESHOLD,
                    )
                }
                NavTransitionMode.LIBRARY_TITLE_EXPAND -> if (reduceMotion) {
                    LibraryTitleZoomMath.reduceMotionTween(isClosing = false, timeScale = jellyTimeScale)
                } else {
                    LibraryTitleZoomMath.openSpringSpec(timeScale = jellyTimeScale)
                }
                NavTransitionMode.LIBRARY_TITLE_COLLAPSE -> if (reduceMotion) {
                    LibraryTitleZoomMath.reduceMotionTween(isClosing = true, timeScale = jellyTimeScale)
                } else {
                    LibraryTitleZoomMath.closeSpringSpec(timeScale = jellyTimeScale)
                }
            }
            progress.animateTo(targetValue = 1f, animationSpec = spec)
        }
        navState.onTransitionFinished(currentVersion)
        if (!navState.isTransitioning) {
            anchorRegistry?.clearFlight()
            titleZoomRegistry?.clearFlight()
            activeCommitStart = null
        }
        if (wasSuppressingThisVersion) {
            currentOnSuppressedTransitionEnded?.invoke()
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
    val isAnchorMode = mode == NavTransitionMode.ANCHOR_EXPAND ||
        mode == NavTransitionMode.ANCHOR_COLLAPSE
    val isTitleZoomMode = mode == NavTransitionMode.LIBRARY_TITLE_EXPAND ||
        mode == NavTransitionMode.LIBRARY_TITLE_COLLAPSE
    val activeAnchor = navState.activeAnchorRect
    val activeTitleSource = navState.activeTitleZoomSource
    val fallbackTitleTarget = remember(
        activeTitleSource,
        navState.activeTitleZoomTarget,
        statusBarTopPx,
        hostSizePx,
        density,
        amLargeTitleStyle,
        amLabelPrimaryColor,
    ) {
        navState.activeTitleZoomTarget ?: activeTitleSource?.let { src ->
            val widthPx = hostSizePx.width.takeIf { it > 1f } ?: with(density) { 412.dp.toPx() }
            LibraryTitleZoomTargetHostGeometry(
                key = src.payload.key,
                label = src.payload.label,
                titleRectInHost = LibraryTitleZoomMath.predictDefaultTargetTitleRect(
                    statusBarTopPx = statusBarTopPx,
                    hostWidthPx = widthPx,
                    densityPxPerDp = density.density,
                    fontScale = density.fontScale,
                ),
                textStyle = amLargeTitleStyle,
                textColor = amLabelPrimaryColor,
                isInlineTopBarTitle = false,
            )
        }
    }
    val effectiveHostHeightPx = hostSizePx.height.takeIf { it > 1f } ?: with(density) { 900.dp.toPx() }
    fun liveTitleSourceFor(src: LibraryTitleZoomSourceHostGeometry): LibraryTitleZoomSourceHostGeometry =
        titleZoomRegistry?.resolveLiveSourceGeometry(src) ?: src
    fun liveTitleTargetFor(fallback: LibraryTitleZoomTargetHostGeometry): LibraryTitleZoomTargetHostGeometry =
        titleZoomRegistry?.resolveLiveTargetGeometry(fallback) ?: fallback
    fun computeActiveTitleFrame(
        src: LibraryTitleZoomSourceHostGeometry,
        fallbackTgt: LibraryTitleZoomTargetHostGeometry,
        isClosing: Boolean,
        dissolve: Float = 1f,
    ): LibraryTitleZoomFrame {
        val currentSource = liveTitleSourceFor(src)
        val currentTarget = liveTitleTargetFor(fallbackTgt)
        return LibraryTitleZoomMath.computeFrame(
            expandFraction = readExpandFraction(),
            isClosing = isClosing,
            dissolveAlpha = dissolve,
            reduceMotion = reduceMotion,
            sourceTitleRect = currentSource.titleRectInHost,
            sourceIconRect = currentSource.iconRectInHost,
            targetTitleRect = currentTarget.titleRectInHost,
            sourceFontSizeSp = currentSource.payload.textStyle.resolvedFontSizeSp(19f),
            targetFontSizeSp = currentTarget.textStyle.resolvedFontSizeSp(
                if (currentTarget.isInlineTopBarTitle) 17f else 34f,
            ),
            hostHeightPx = effectiveHostHeightPx,
            topChromeBottomInHostPx = currentSource.topChromeBottomInHostPx,
            isSameLabel = currentSource.payload.label == currentTarget.label,
            isDarkTheme = isDarkTheme,
        )
    }
    val closingCommitStart = activeCommitStart?.takeIf {
        mode == NavTransitionMode.ANCHOR_COLLAPSE
    }
    val predictiveState = predictiveBackState
    val previewUnderlay = predictiveState?.previewUnderlayState
    val isPredictivePreview = !isTransitioning &&
        !reduceMotion &&
        predictiveState?.isActive == true &&
        previewUnderlay != null &&
        contentKey(previewUnderlay) != activeKey

    fun resolveAnchorRevealRect(
        anchor: AnchorCardHostRect,
        fullWidth: Float,
        fullHeight: Float,
        expandFraction: Float,
    ): Rect = if (closingCommitStart != null) {
        AnchorCardTransitionSpec.anchorRevealRectFromStart(
            source = anchor,
            startRect = closingCommitStart.startRect,
            expandFraction = expandFraction,
        )
    } else {
        AnchorCardTransitionSpec.anchorRevealRect(
            source = anchor,
            fullWidth = fullWidth,
            fullHeight = fullHeight,
            expandFraction = expandFraction,
        )
    }

    fun resolveAnchorRevealCornerDp(
        anchor: AnchorCardHostRect,
        expandFraction: Float,
    ): Float = if (closingCommitStart != null) {
        AnchorCardTransitionSpec.anchorRevealCornerDpFromStart(
            sourceCornerDp = anchor.cornerRadiusDp,
            startCornerDp = closingCommitStart.startCornerDp,
            expandFraction = expandFraction,
        )
    } else {
        AnchorCardTransitionSpec.anchorRevealCornerDp(
            sourceCornerDp = anchor.cornerRadiusDp,
            expandFraction = expandFraction,
        )
    }

    val heroBridge = remember(
        anchorRegistry,
        activeAnchor?.anchorKey,
        activeAnchor?.sourceId,
        activeAnchor?.hasEditorialBridge,
        currentVersion,
    ) {
        if (activeAnchor?.hasEditorialBridge == true) {
            activeAnchor.anchorKey?.let { key ->
                anchorRegistry?.resolveHeroBridge(key, activeAnchor.sourceId)
            }
        } else {
            null
        }
    }
    val bridgePainter = remember(
        anchorRegistry,
        activeAnchor?.anchorKey,
        activeAnchor?.sourceId,
        activeAnchor?.isHeroCard,
        heroBridge,
        currentVersion,
    ) {
        if (activeAnchor?.isHeroCard == true) {
            heroBridge?.painter ?: activeAnchor.anchorKey?.let { key ->
                anchorRegistry?.resolvePainter(key, activeAnchor.sourceId)
            }
        } else {
            null
        }
    }
    val listRowBridge = remember(anchorRegistry, activeAnchor?.anchorKey, currentVersion) {
        activeAnchor?.anchorKey?.let { key -> anchorRegistry?.resolveListRowBridge(key) }
    }
    val hasCoverBridge = bridgePainter != null
    val hasListRowBridge = activeAnchor?.isHeroCard == false && listRowBridge != null
    val hasAnySourceBridge = hasCoverBridge || hasListRowBridge
    val isCoverMatchedBridge = remember(
        anchorRegistry,
        activeAnchor?.anchorKey,
        activeAnchor?.sourceId,
        hasCoverBridge,
        currentVersion,
    ) {
        val key = activeAnchor?.anchorKey
        if (!hasCoverBridge || key == null) {
            false
        } else {
            anchorRegistry?.isCoverMatchedBridge(key, activeAnchor.sourceId) ?: true
        }
    }

    fun readContentAlpha(expand: Float, isClosing: Boolean): Float = when {
        hasListRowBridge -> AnchorCardTransitionSpec.anchorListRowContentAlpha(
            expandFraction = expand,
            isClosing = isClosing,
        )
        hasCoverBridge && !isCoverMatchedBridge ->
            AnchorCardTransitionSpec.anchorMismatchedContentAlpha(
                expandFraction = expand,
                isClosing = isClosing,
            )
        else -> AnchorCardTransitionSpec.anchorCardContentAlpha(
            expandFraction = expand,
            isClosing = isClosing,
        )
    }

    fun readCoverBridgeAlpha(expand: Float, isClosing: Boolean): Float =
        if (isCoverMatchedBridge) {
            AnchorCardTransitionSpec.anchorSourceBridgeAlpha(
                expandFraction = expand,
                isClosing = isClosing,
            )
        } else {
            AnchorCardTransitionSpec.anchorMismatchedBridgeAlpha(
                expandFraction = expand,
                isClosing = isClosing,
            )
        }

    fun readHeroEditorialAlpha(expand: Float, isClosing: Boolean): Float =
        if (isCoverMatchedBridge) {
            AnchorCardTransitionSpec.anchorHeroEditorialAlpha(expand)
        } else {
            AnchorCardTransitionSpec.anchorMismatchedBridgeAlpha(
                expandFraction = expand,
                isClosing = isClosing,
            )
        }

    val isInterruptibleAnchorCollapse = isTransitioning &&
        mode == NavTransitionMode.ANCHOR_COLLAPSE &&
        !reduceMotion &&
        activeAnchor != null
    val isInterruptibleTitleZoomCollapse = isTransitioning &&
        mode == NavTransitionMode.LIBRARY_TITLE_COLLAPSE &&
        !reduceMotion &&
        activeTitleSource != null
    val isInterruptibleCollapse = isInterruptibleAnchorCollapse || isInterruptibleTitleZoomCollapse

    LaunchedEffect(
        currentVersion,
        isInterruptibleAnchorCollapse,
        isInterruptibleTitleZoomCollapse,
        activeAnchor,
        activeTitleSource,
        anchorRegistry,
        titleZoomRegistry,
    ) {
        collapseDissolveAlpha.snapTo(1f)
        collapseDissolveVersion = currentVersion
        if (isInterruptibleTitleZoomCollapse && activeTitleSource != null && titleZoomRegistry != null) {
            withFrameNanos { }
            withFrameNanos { }
            if (!titleZoomRegistry.isActiveSourceAttached && titleZoomRegistry.isActiveFlightClosing) {
                titleZoomRegistry.triggerOffscreenDissolveIfNeeded()
            }
            snapshotFlow {
                Triple(
                    titleZoomRegistry.isOffscreenDissolving ||
                        titleZoomRegistry.isLiveTargetOffscreen(activeTitleSource),
                    titleZoomRegistry.shouldFinishCollapseImmediately,
                    currentVersion,
                )
            }
                .distinctUntilChanged()
                .collect { (offscreen, finishNow, _) ->
                    if (finishNow) {
                        collapseDissolveAlpha.snapTo(0f)
                        navState.onTransitionFinished(currentVersion)
                        if (!navState.isTransitioning) {
                            titleZoomRegistry.clearFlight()
                        }
                        return@collect
                    }
                    if (offscreen) {
                        titleZoomRegistry.triggerOffscreenDissolveIfNeeded()
                        if (collapseDissolveAlpha.value > 0.001f) {
                            val durationMs = LibraryTitleZoomMath.offscreenDissolveDurationMs(jellyTimeScale)
                            collapseDissolveAlpha.animateTo(
                                targetValue = 0f,
                                animationSpec = tween(
                                    durationMillis = durationMs,
                                    easing = FastOutSlowInEasing,
                                ),
                            )
                        }
                        navState.onTransitionFinished(currentVersion)
                        if (!navState.isTransitioning) {
                            titleZoomRegistry.clearFlight()
                        }
                    }
                }
            return@LaunchedEffect
        }
        if (!isInterruptibleAnchorCollapse || activeAnchor == null || anchorRegistry == null) {
            return@LaunchedEffect
        }
        // Let Layer 0 complete initial composition + lazy-list placement before evaluating whether
        // the target row is missing/recycled offscreen (mirroring AlbumZoom's offscreen dissolve).
        withFrameNanos { }
        withFrameNanos { }
        if (!anchorRegistry.isActiveSourceAttached && anchorRegistry.isActiveFlightClosing) {
            anchorRegistry.triggerOffscreenDissolveIfNeeded()
        }
        snapshotFlow {
            Triple(
                anchorRegistry.isOffscreenDissolving || anchorRegistry.isLiveTargetOffscreen(activeAnchor),
                anchorRegistry.shouldFinishCollapseImmediately,
                currentVersion,
            )
        }
            .distinctUntilChanged()
            .collect { (offscreen, finishNow, _) ->
                if (finishNow) {
                    collapseDissolveAlpha.snapTo(0f)
                    navState.onTransitionFinished(currentVersion)
                    if (!navState.isTransitioning) {
                        anchorRegistry.clearFlight()
                        activeCommitStart = null
                    }
                    return@collect
                }
                if (offscreen) {
                    anchorRegistry.triggerOffscreenDissolveIfNeeded()
                    if (collapseDissolveAlpha.value > 0.001f) {
                        val safeScale = if (slowMotionFactor.isFinite()) {
                            slowMotionFactor.coerceIn(0.1f, 4f)
                        } else {
                            1f
                        }
                        val durationMs = (95f / safeScale).roundToInt().coerceIn(60, 420)
                        collapseDissolveAlpha.animateTo(
                            targetValue = 0f,
                            animationSpec = tween(
                                durationMillis = durationMs,
                                easing = FastOutSlowInEasing,
                            ),
                        )
                    }
                    navState.onTransitionFinished(currentVersion)
                    if (!navState.isTransitioning) {
                        anchorRegistry.clearFlight()
                        activeCommitStart = null
                    }
                }
            }
    }

    fun liveAnchorFor(anchor: AnchorCardHostRect): AnchorCardHostRect =
        anchorRegistry?.resolveLiveHostRect(anchor) ?: anchor
    DisposableEffect(anchorRegistry, titleZoomRegistry) {
        onDispose {
            anchorRegistry?.clearFlight()
            titleZoomRegistry?.clearFlight()
        }
    }
    val anchorFallbackMode = when (mode) {
        NavTransitionMode.ANCHOR_COLLAPSE,
        NavTransitionMode.LIBRARY_TITLE_COLLAPSE,
        -> NavTransitionMode.POP
        NavTransitionMode.ANCHOR_EXPAND,
        NavTransitionMode.LIBRARY_TITLE_EXPAND,
        -> NavTransitionMode.PUSH
        else -> mode
    }

    val layers = when {
        outgoing != null && outgoingKey != null && !isSuppressingOutgoing -> listOf(
            NavRenderLayer(state = outgoing, key = outgoingKey, isActive = false),
            NavRenderLayer(state = active, key = activeKey, isActive = true),
        )
        isPredictivePreview && previewUnderlay != null -> listOf(
            NavRenderLayer(
                state = previewUnderlay,
                key = contentKey(previewUnderlay),
                isActive = false,
            ),
            NavRenderLayer(state = active, key = activeKey, isActive = true),
        )
        else -> listOf(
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

    CompositionLocalProvider(
        LocalIsNavTransitioning provides (isTransitioning || isPredictivePreview),
    ) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .then(if (showContainerBackground) Modifier.background(containerColor) else Modifier)
                .clipToBounds()
                .onGloballyPositioned { coords ->
                    if (coords.isAttached) {
                        val pos = coords.positionInRoot()
                        val widthPx = coords.size.width.toFloat()
                        val heightPx = coords.size.height.toFloat()
                        if (pos.x.isFinite() && pos.y.isFinite()) {
                            if (hostOriginInRoot != pos) {
                                hostOriginInRoot = pos
                            }
                            if (widthPx.isFinite() &&
                                heightPx.isFinite() &&
                                widthPx > 0f &&
                                heightPx > 0f
                            ) {
                                hostSizePx = Size(widthPx, heightPx)
                                anchorRegistry?.hostOriginInRoot = pos
                                anchorRegistry?.hostViewportSize = hostSizePx
                                anchorRegistry?.underlayPivotInRoot = Offset(
                                    x = pos.x + widthPx * 0.5f,
                                    y = pos.y + heightPx * 0.5f,
                                )
                                titleZoomRegistry?.hostOriginInRoot = pos
                                titleZoomRegistry?.hostViewportSize = hostSizePx
                                titleZoomRegistry?.underlayPivotInRoot = Offset(
                                    x = pos.x + widthPx * 0.5f,
                                    y = pos.y + heightPx * 0.5f,
                                )
                            }
                        }
                    }
                },
        ) {
            // Unified keyed sibling loop preserves composition slots (e.g. LazyListState) across
            // mid-flight Push <-> Pop reversals and when the exiting layer finishes and disposes.
            layers.forEach { layer ->
                key(layer.key) {
                    val isParkedClosingAnchor = isInterruptibleCollapse && !layer.isActive
                    val layerZ = if (isPredictivePreview) {
                        if (layer.isActive) 1f else 0f
                    } else if (isParkedClosingAnchor) {
                        // Park the closing route behind the returning active screen (0f) so
                        // scrolls and taps on Layer 0 work from t=0ms while its live display list
                        // is replayed on the zero-pointerInput visual overlay at zIndex=1f.
                        -1f
                    } else if (layer.isActive) {
                        navState.activeLayerZIndex()
                    } else {
                        navState.outgoingLayerZIndex()
                    }
                    val isTopMovingSheet = if (isPredictivePreview) {
                        layer.isActive
                    } else {
                        isTransitioning && when (mode) {
                            NavTransitionMode.PUSH,
                            NavTransitionMode.ANCHOR_EXPAND,
                            NavTransitionMode.LIBRARY_TITLE_EXPAND,
                            -> layer.isActive
                            NavTransitionMode.POP,
                            NavTransitionMode.ANCHOR_COLLAPSE,
                            NavTransitionMode.LIBRARY_TITLE_COLLAPSE,
                            -> !layer.isActive
                            NavTransitionMode.ROOT_FADE -> false
                        }
                    }
                    val isUnderlyingSheet = if (isPredictivePreview) {
                        !layer.isActive
                    } else {
                        isTransitioning && when (mode) {
                            NavTransitionMode.PUSH,
                            NavTransitionMode.ANCHOR_EXPAND,
                            NavTransitionMode.LIBRARY_TITLE_EXPAND,
                            -> !layer.isActive
                            NavTransitionMode.POP,
                            NavTransitionMode.ANCHOR_COLLAPSE,
                            NavTransitionMode.LIBRARY_TITLE_COLLAPSE,
                            -> layer.isActive
                            NavTransitionMode.ROOT_FADE -> false
                        }
                    }

                    val interactionBlocker = if (!layer.isActive && !isParkedClosingAnchor) {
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

                    val layerMotionModifier: Modifier = when {
                        isPredictivePreview && layer.isActive && predictiveState != null -> {
                            val state = predictiveState
                            val predictiveShape = remember(state, density) {
                                AnchorRevealClipShape(
                                    readSizeRect = { size ->
                                        AnchorCardTransitionSpec.predictiveFloatingCardRect(
                                            fullWidth = size.width,
                                            fullHeight = size.height,
                                            progress = state.currentProgress,
                                            swipeEdge = state.swipeEdge,
                                            dragOffsetYPx = state.dragOffsetYPx,
                                            densityPxPerDp = density.density,
                                        )
                                    },
                                    readCornerPx = {
                                        with(density) {
                                            AnchorCardTransitionSpec
                                                .predictiveFloatingCardCornerDp(
                                                    state.currentProgress,
                                                )
                                                .dp
                                                .toPx()
                                        }
                                    },
                                )
                            }
                            Modifier
                                .graphicsLayer {
                                    shape = predictiveShape
                                    clip = true
                                    shadowElevation =
                                        AnchorCardTransitionSpec
                                            .predictiveFloatingCardElevationDp(
                                                state.currentProgress,
                                            )
                                            .dp
                                            .toPx()
                                }
                                .drawWithContent {
                                    drawRect(containerColor)
                                    drawContent()
                                }
                        }

                        isPredictivePreview && !layer.isActive && predictiveState != null -> {
                            val state = predictiveState
                            Modifier
                                .background(containerColor)
                                .graphicsLayer {
                                    val expand =
                                        AnchorCardTransitionSpec.predictiveUnderlayExpandFraction(
                                            state.currentProgress,
                                        )
                                    val scale = AnchorCardTransitionSpec.anchorUnderlayScale(
                                        expandFraction = expand,
                                        reduceMotion = reduceMotion,
                                    )
                                    anchorRegistry?.currentUnderlayScale = scale
                                    scaleX = scale
                                    scaleY = scale
                                    translationX = 0f
                                }
                                .mochiBlur(continuous = true, overflow = 16.dp, minDownsample = 4) {
                                    AnchorCardTransitionSpec.anchorUnderlayBlurDp(
                                        expandFraction =
                                            AnchorCardTransitionSpec
                                                .predictiveUnderlayExpandFraction(
                                                    state.currentProgress,
                                                ),
                                        reduceMotion = reduceMotion,
                                    ).dp
                                }
                        }

                        // Reduced motion: no clipping, no scale, no slide — a clean cross-fade.
                        (isAnchorMode || isTitleZoomMode) && reduceMotion -> Modifier.graphicsLayer {
                            translationX = 0f
                            scaleX = 1f
                            scaleY = 1f
                            alpha = if (!isTransitioning) {
                                1f
                            } else if (isTopMovingSheet) {
                                readExpandFraction()
                            } else {
                                1f
                            }
                        }

                        // Parked closing anchor route (zIndex = -1f): records its unscaled display
                        // list once into offscreen closingAnchorLayer and skips direct screen draw;
                        // the zIndex = 1f visual overlay replays the cached texture without
                        // re-traversing the detail tree or blocking touches on Layer 0.
                        isParkedClosingAnchor -> Modifier.drawWithCache {
                            val widthPx = size.width.roundToInt()
                            val heightPx = size.height.roundToInt()
                            val currentSize = IntSize(widthPx, heightPx)
                            onDrawWithContent {
                                if (
                                    widthPx > 0 &&
                                    heightPx > 0 &&
                                    (
                                        !closingAnchorRecordState.hasRecorded ||
                                            closingAnchorRecordState.recordedSize != currentSize
                                        )
                                ) {
                                    closingAnchorLayer.record(size = currentSize) {
                                        this@onDrawWithContent.drawContent()
                                    }
                                    closingAnchorRecordState.hasRecorded = true
                                    closingAnchorRecordState.recordedSize = currentSize
                                }
                            }
                        }

                        // Title-zoom expanding page: subtle AlbumZoom-style depth scrim above the
                        // blurred & scaled parent underlay, with settle-only edge backing once the
                        // blooming rounded destination sheet is already opaque (zero white flash).
                        isTitleZoomMode &&
                            isTopMovingSheet &&
                            activeTitleSource != null &&
                            fallbackTitleTarget != null -> {
                            val src = activeTitleSource
                            val tgt = fallbackTitleTarget
                            Modifier.drawBehind {
                                val frame = computeActiveTitleFrame(
                                    src = src,
                                    fallbackTgt = tgt,
                                    isClosing = mode == NavTransitionMode.LIBRARY_TITLE_COLLAPSE,
                                )
                                if (frame.parentUnderlayScrimAlpha > 0.001f) {
                                    drawRect(Color.Black.copy(alpha = frame.parentUnderlayScrimAlpha))
                                }
                                if (frame.destinationCanvasAlpha > 0.001f) {
                                    drawRect(containerColor.copy(alpha = frame.destinationCanvasAlpha))
                                }
                            }
                        }

                        // Title-zoom parent list underneath: keeps every sibling row and horizontal
                        // hairline divider 100% intact on Frame 0 and recedes/blurs smoothly.
                        isTitleZoomMode &&
                            isUnderlyingSheet &&
                            activeTitleSource != null &&
                            fallbackTitleTarget != null -> Modifier
                                .background(containerColor)
                                .graphicsLayer {
                                    val dissolve = if (isInterruptibleTitleZoomCollapse) {
                                        readDissolveAlpha()
                                    } else {
                                        1f
                                    }
                                    val scale = LibraryTitleZoomMath.parentUnderlayScale(
                                        expandFraction = readExpandFraction(),
                                        dissolveAlpha = dissolve,
                                    )
                                    titleZoomRegistry?.currentUnderlayScale = scale
                                    scaleX = scale
                                    scaleY = scale
                                    translationX = 0f
                                }
                                .mochiBlur(continuous = true, overflow = 16.dp, minDownsample = 4) {
                                    val dissolve = if (isInterruptibleTitleZoomCollapse) {
                                        readDissolveAlpha()
                                    } else {
                                        1f
                                    }
                                    LibraryTitleZoomMath.parentUnderlayBlurDp(
                                        expandFraction = readExpandFraction(),
                                        dissolveAlpha = dissolve,
                                    ).dp
                                }

                        // Expanded page itself: hardware rounded-rect clip growing from the source
                        // card rect, with a colour-blended opaque surface, analytical Gaussian
                        // drop shadow (zero per-frame shadow mesh tessellation), and no border stroke.
                        isAnchorMode && isTopMovingSheet && activeAnchor != null -> {
                            val anchor = activeAnchor
                            val revealShape = remember(
                                anchor,
                                readExpandFraction,
                                density,
                                closingCommitStart,
                                anchorRegistry,
                            ) {
                                AnchorRevealClipShape(
                                    readSizeRect = { size ->
                                        resolveAnchorRevealRect(
                                            anchor = liveAnchorFor(anchor),
                                            fullWidth = size.width,
                                            fullHeight = size.height,
                                            expandFraction = readExpandFraction(),
                                        )
                                    },
                                    readCornerPx = {
                                        with(density) {
                                            resolveAnchorRevealCornerDp(
                                                anchor = liveAnchorFor(anchor),
                                                expandFraction = readExpandFraction(),
                                            ).dp.toPx()
                                        }
                                    },
                                )
                            }
                            Modifier
                                .drawBehind {
                                    val expand = readExpandFraction()
                                    val elevationDp =
                                        AnchorCardTransitionSpec.anchorCardElevationDp(expand)
                                    if (elevationDp <= 0.1f) return@drawBehind
                                    val currentAnchor = liveAnchorFor(anchor)
                                    val shellAlpha = AnchorCardTransitionSpec.anchorCardShellAlpha(
                                        expandFraction = expand,
                                        hasSourceBridge = hasAnySourceBridge,
                                        isClosing =
                                            mode == NavTransitionMode.ANCHOR_COLLAPSE,
                                    )
                                    drawAnchorCardGaussianShadow(
                                        painter = anchorCardShadowPainter,
                                        rect = resolveAnchorRevealRect(
                                            anchor = currentAnchor,
                                            fullWidth = size.width,
                                            fullHeight = size.height,
                                            expandFraction = expand,
                                        ),
                                        cornerRadiusPx = resolveAnchorRevealCornerDp(
                                            anchor = currentAnchor,
                                            expandFraction = expand,
                                        ).dp.toPx(),
                                        elevationDp = elevationDp,
                                        shellAlpha = shellAlpha,
                                    )
                                }
                                .graphicsLayer {
                                    val expand = readExpandFraction()
                                    shape = revealShape
                                    clip = true
                                    alpha = AnchorCardTransitionSpec.anchorCardShellAlpha(
                                        expandFraction = expand,
                                        hasSourceBridge = hasAnySourceBridge,
                                        isClosing =
                                            mode == NavTransitionMode.ANCHOR_COLLAPSE,
                                    )
                                }
                                .drawWithContent {
                                    val expand = readExpandFraction()
                                    val surfaceColor = if (anchor.isHeroCard) {
                                        containerColor
                                    } else {
                                        val startSurfaceColor =
                                            listRowBridge?.containerColor ?: containerColor
                                        lerp(
                                            startSurfaceColor,
                                            containerColor,
                                            AnchorCardTransitionSpec.anchorSurfaceBlendFraction(
                                                expand,
                                            ),
                                        )
                                    }
                                    drawRect(surfaceColor)
                                    drawContent()
                                }
                        }

                        // Source page underneath: gently recedes and blurs behind the reveal. The
                        // full-bleed opaque backing guarantees the scaled page never exposes black.
                        isAnchorMode && isUnderlyingSheet && activeAnchor != null -> Modifier
                            .background(containerColor)
                            .graphicsLayer {
                                val dissolve = if (isInterruptibleAnchorCollapse) {
                                    readDissolveAlpha()
                                } else {
                                    1f
                                }
                                val expand = readExpandFraction() *
                                    (closingCommitStart?.startUnderlayExpand ?: 1f) *
                                    dissolve
                                val scale = AnchorCardTransitionSpec.anchorUnderlayScale(
                                    expandFraction = expand,
                                    reduceMotion = reduceMotion,
                                )
                                anchorRegistry?.currentUnderlayScale = scale
                                scaleX = scale
                                scaleY = scale
                                translationX = 0f
                            }
                            .mochiBlur(continuous = true, overflow = 16.dp, minDownsample = 4) {
                                val dissolve = if (isInterruptibleAnchorCollapse) {
                                    readDissolveAlpha()
                                } else {
                                    1f
                                }
                                val expand = readExpandFraction() *
                                    (closingCommitStart?.startUnderlayExpand ?: 1f) *
                                    dissolve
                                AnchorCardTransitionSpec.anchorUnderlayBlurDp(
                                    expandFraction = expand,
                                    reduceMotion = reduceMotion,
                                ).dp
                            }

                        else -> Modifier.graphicsLayer {
                            if (!isTransitioning) {
                                translationX = 0f
                                scaleX = 1f
                                scaleY = 1f
                                alpha = 1f
                            } else {
                                val p = readProgress()
                                when (anchorFallbackMode) {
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

                                    NavTransitionMode.ANCHOR_EXPAND,
                                    NavTransitionMode.ANCHOR_COLLAPSE,
                                    NavTransitionMode.LIBRARY_TITLE_EXPAND,
                                    NavTransitionMode.LIBRARY_TITLE_COLLAPSE,
                                    -> {
                                        translationX = 0f
                                        scaleX = 1f
                                        scaleY = 1f
                                        alpha = 1f
                                    }
                                }
                            }
                        }
                    }

                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .zIndex(layerZ)
                            .then(layerMotionModifier)
                            .then(interactionBlocker),
                    ) {
                        val isAnchorTopSheet = isAnchorMode &&
                            !reduceMotion &&
                            isTopMovingSheet &&
                            !isParkedClosingAnchor &&
                            activeAnchor != null
                        val isTitleZoomTopSheet = isTitleZoomMode &&
                            !reduceMotion &&
                            isTopMovingSheet &&
                            !isParkedClosingAnchor &&
                            activeTitleSource != null &&
                            fallbackTitleTarget != null
                        val isPredictiveTopSheet = isPredictivePreview &&
                            layer.isActive &&
                            predictiveState != null
                        val layerCoordRootRef = remember(layer.key) {
                            LibraryTitleZoomCoordinateRootRef()
                        }
                        // Single unconditional composition slot so destination screens never
                        // dispose/remount across anchor settle, collapse start, or predictive back.
                        CompositionLocalProvider(
                            LocalLibraryTitleZoomCoordinateRoot provides layerCoordRootRef,
                        ) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .graphicsLayer {
                                    when {
                                        isTitleZoomTopSheet &&
                                            activeTitleSource != null &&
                                            fallbackTitleTarget != null -> {
                                            val frame = computeActiveTitleFrame(
                                                src = activeTitleSource,
                                                fallbackTgt = fallbackTitleTarget,
                                                isClosing =
                                                    mode == NavTransitionMode.LIBRARY_TITLE_COLLAPSE,
                                            )
                                            transformOrigin = TransformOrigin(
                                                0.5f,
                                                frame.destinationPivotYFraction,
                                            )
                                            translationX = 0f
                                            translationY = frame.destinationContentTranslationY
                                            scaleX = frame.destinationContentScale
                                            scaleY = frame.destinationContentScale
                                            alpha = frame.destinationContentAlpha
                                            val cornerPx = frame.destinationCornerDp.dp.toPx()
                                            if (cornerPx > 0.5f && frame.destinationContentAlpha > 0.001f) {
                                                shape = LibraryTitleZoomSheetShape(cornerPx)
                                                clip = true
                                            } else {
                                                clip = false
                                            }
                                        }

                                        isAnchorTopSheet && activeAnchor != null -> {
                                            clip = false
                                            val anchor = liveAnchorFor(activeAnchor)
                                            val expand = readExpandFraction()
                                            val reveal = resolveAnchorRevealRect(
                                                anchor = anchor,
                                                fullWidth = size.width,
                                                fullHeight = size.height,
                                                expandFraction = expand,
                                            )
                                            val contentScale =
                                                if (closingCommitStart != null) {
                                                    AnchorCardTransitionSpec
                                                        .anchorContentScaleFromStart(
                                                            source = anchor,
                                                            fullWidth = size.width,
                                                            startScale = closingCommitStart
                                                                .startRect.width /
                                                                size.width.coerceAtLeast(1f),
                                                            expandFraction = expand,
                                                        )
                                                } else {
                                                    AnchorCardTransitionSpec.anchorContentScale(
                                                        source = anchor,
                                                        fullWidth = size.width,
                                                        expandFraction = expand,
                                                    )
                                                }
                                            transformOrigin = TransformOrigin(0.5f, 0f)
                                            translationX = reveal.center.x - size.width * 0.5f
                                            translationY =
                                                AnchorCardTransitionSpec.anchorContentTranslationY(
                                                    revealTop = reveal.top,
                                                    statusBarTopPx = statusBarTopPx,
                                                    expandFraction = expand,
                                                )
                                            scaleX = contentScale
                                            scaleY = contentScale
                                            alpha = readContentAlpha(
                                                expand = expand,
                                                isClosing =
                                                    mode == NavTransitionMode.ANCHOR_COLLAPSE,
                                            )
                                        }

                                        isPredictiveTopSheet && predictiveState != null -> {
                                            clip = false
                                            val state = predictiveState
                                            val rect =
                                                AnchorCardTransitionSpec.predictiveFloatingCardRect(
                                                    fullWidth = size.width,
                                                    fullHeight = size.height,
                                                    progress = state.currentProgress,
                                                    swipeEdge = state.swipeEdge,
                                                    dragOffsetYPx = state.dragOffsetYPx,
                                                    densityPxPerDp = density.density,
                                                )
                                            val scale = if (size.width > 1f) {
                                                (rect.width / size.width).coerceIn(0.5f, 1f)
                                            } else {
                                                1f
                                            }
                                            transformOrigin = TransformOrigin(0.5f, 0f)
                                            translationX = rect.center.x - size.width * 0.5f
                                            translationY = rect.top
                                            scaleX = scale
                                            scaleY = scale
                                            alpha = 1f
                                        }

                                        else -> {
                                            transformOrigin = TransformOrigin.Center
                                            translationX = 0f
                                            translationY = 0f
                                            scaleX = 1f
                                            scaleY = 1f
                                            alpha = 1f
                                            clip = false
                                        }
                                    }
                                }
                                .libraryTitleZoomCoordinateRoot(layerCoordRootRef),
                        ) {
                            content(layer.state)
                        }
                        }

                        if (isAnchorTopSheet && activeAnchor != null) {
                            val anchor = activeAnchor
                            if (bridgePainter != null) {
                                val painter = bridgePainter
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .drawBehind {
                                            val expand = readExpandFraction()
                                            val bridgeAlpha = readCoverBridgeAlpha(
                                                expand = expand,
                                                isClosing =
                                                    mode == NavTransitionMode.ANCHOR_COLLAPSE,
                                            )
                                            if (bridgeAlpha <= 0.001f) return@drawBehind
                                            val currentAnchor = liveAnchorFor(anchor)
                                            val reveal =
                                                resolveAnchorRevealRect(
                                                    anchor = currentAnchor,
                                                    fullWidth = size.width,
                                                    fullHeight = size.height,
                                                    expandFraction = expand,
                                                )
                                            val bridgeWidth = reveal.width
                                            val bridgeHeight = reveal.height
                                            if (bridgeWidth <= 0f || bridgeHeight <= 0f) {
                                                return@drawBehind
                                            }
                                            val bridgeSize = Size(bridgeWidth, bridgeHeight)
                                            val intrinsic = painter.intrinsicSize
                                            val scaleFactor = if (
                                                intrinsic.isSpecified &&
                                                intrinsic.width > 0f &&
                                                intrinsic.height > 0f
                                            ) {
                                                ContentScale.Crop.computeScaleFactor(
                                                    intrinsic,
                                                    bridgeSize,
                                                )
                                            } else {
                                                ScaleFactor(1f, 1f)
                                            }
                                            val drawWidth = if (
                                                intrinsic.isSpecified &&
                                                intrinsic.width > 0f
                                            ) {
                                                intrinsic.width * scaleFactor.scaleX
                                            } else {
                                                bridgeWidth
                                            }
                                            val drawHeight = if (
                                                intrinsic.isSpecified &&
                                                intrinsic.height > 0f
                                            ) {
                                                intrinsic.height * scaleFactor.scaleY
                                            } else {
                                                bridgeHeight
                                            }
                                            val left =
                                                reveal.left + (bridgeWidth - drawWidth) * 0.5f
                                            val top =
                                                reveal.top + (bridgeHeight - drawHeight) * 0.5f
                                            clipRect(
                                                left = reveal.left,
                                                top = reveal.top,
                                                right = reveal.right,
                                                bottom = reveal.bottom,
                                            ) {
                                                translate(left = left, top = top) {
                                                    with(painter) {
                                                        draw(
                                                            size = Size(drawWidth, drawHeight),
                                                            alpha = bridgeAlpha,
                                                        )
                                                    }
                                                }
                                            }
                                        },
                                )
                            }

                            val heroVisual = heroBridge
                            val heroEditorialOverlay = heroVisual?.editorialOverlay
                            if (
                                heroVisual != null &&
                                heroEditorialOverlay != null &&
                                bridgePainter != null
                            ) {
                                val bridge = bridgePainter
                                Box(
                                    modifier = Modifier
                                        .size(
                                            with(density) { anchor.width.toDp() },
                                            with(density) { anchor.height.toDp() },
                                        )
                                        .graphicsLayer {
                                            val expand = readExpandFraction()
                                            val editorialAlpha = readHeroEditorialAlpha(
                                                expand = expand,
                                                isClosing =
                                                    mode == NavTransitionMode.ANCHOR_COLLAPSE,
                                            )
                                            alpha = editorialAlpha
                                            if (editorialAlpha > 0.001f) {
                                                val currentAnchor = liveAnchorFor(anchor)
                                                val reveal =
                                                    resolveAnchorRevealRect(
                                                        anchor = currentAnchor,
                                                        fullWidth = hostSizePx.width,
                                                        fullHeight = hostSizePx.height,
                                                        expandFraction = expand,
                                                    )
                                                val scale = (
                                                    reveal.width /
                                                        (currentAnchor.right - currentAnchor.left)
                                                            .coerceAtLeast(1f)
                                                    ).coerceIn(0.85f, 1.45f)
                                                transformOrigin = TransformOrigin(0.5f, 1f)
                                                translationX = reveal.center.x - size.width * 0.5f
                                                translationY =
                                                    reveal.bottom - size.height
                                                scaleX = scale
                                                scaleY = scale
                                            }
                                        },
                                ) {
                                    HomeHeroAlbumCardBottomBlurBackdrop(
                                        painter = bridge,
                                        blurEffect = heroVisual.bottomBlurEffect,
                                        modifier = Modifier.fillMaxSize(),
                                    )
                                    HomeHeroAlbumCardEditorialOverlay(
                                        overlay = heroEditorialOverlay,
                                        onPlayClick = null,
                                        hasBlurBackdrop = heroVisual.bottomBlurEffect != null,
                                        showPlayButton = heroVisual.showPlayButton,
                                        modifier = Modifier.align(Alignment.BottomCenter),
                                    )
                                }
                            }

                            val rowBridge = listRowBridge
                            if (!anchor.isHeroCard && rowBridge != null) {
                                AnchorListRowBridgeOverlay(
                                    anchor = anchor,
                                    rowBridge = rowBridge,
                                    isClosing = mode == NavTransitionMode.ANCHOR_COLLAPSE,
                                    readExpandFraction = readExpandFraction,
                                    liveAnchorFor = ::liveAnchorFor,
                                    resolveRevealRect = { current, expand ->
                                        resolveAnchorRevealRect(
                                            anchor = current,
                                            fullWidth = hostSizePx.width,
                                            fullHeight = hostSizePx.height,
                                            expandFraction = expand,
                                        )
                                    },
                                )
                            }
                        }

                        if (isUnderlyingSheet) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .graphicsLayer {
                                        alpha = when {
                                            isPredictivePreview -> {
                                                val state = predictiveState
                                                if (state != null) {
                                                    AnchorCardTransitionSpec
                                                        .anchorUnderlayScrimAlpha(
                                                            AnchorCardTransitionSpec
                                                                .predictiveUnderlayExpandFraction(
                                                                    state.currentProgress,
                                                                ),
                                                        )
                                                } else {
                                                    0f
                                                }
                                            }
                                            isTitleZoomMode -> 0f
                                            isAnchorMode -> {
                                                val dissolve = if (isInterruptibleAnchorCollapse) {
                                                    readDissolveAlpha()
                                                } else {
                                                    1f
                                                }
                                                val expand = readExpandFraction() *
                                                    (closingCommitStart?.startUnderlayExpand ?: 1f) *
                                                    dissolve
                                                AnchorCardTransitionSpec.anchorUnderlayScrimAlpha(
                                                    expand,
                                                )
                                            }
                                            else -> {
                                                val p = readProgress()
                                                val dimFraction = if (
                                                    mode == NavTransitionMode.PUSH
                                                ) {
                                                    p
                                                } else {
                                                    1f - p
                                                }
                                                (dimFraction * 0.16f).coerceIn(0f, 0.16f)
                                            }
                                        }
                                    }
                                    .background(Color.Black),
                            )
                        }

                        if (
                            isTopMovingSheet &&
                            (mode == NavTransitionMode.PUSH || mode == NavTransitionMode.POP)
                        ) {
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

            // Sibling hit-stop barrier at zIndex = -0.5f (mirroring AlbumZoomTransitionHost):
            // sits strictly between Layer 0 (0f) and the parked closing route (-1f) so stray
            // touches never reach the exiting detail screen and unmounting this barrier on
            // collapse settle never cancels active Layer-0 scroll gestures.
            if (isInterruptibleCollapse) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .zIndex(-0.5f)
                        .pointerInput(currentVersion) {
                            awaitPointerEventScope {
                                while (true) {
                                    val event = awaitPointerEvent(PointerEventPass.Initial)
                                    event.changes.forEach { it.consume() }
                                }
                            }
                        },
                )
            }

            // Visual-only collapsing overlay (zIndex = 1f, zero pointerInput): draws AFTER the
            // returning active screen (zIndex = 0f) so live scrolled anchor coordinates are already
            // synced for this exact vsync frame while touches pass straight through to Layer 0.
            if (isInterruptibleAnchorCollapse && activeAnchor != null) {
                val anchor = activeAnchor
                val closingRevealShape = remember(
                    anchor,
                    readExpandFraction,
                    density,
                    closingCommitStart,
                    anchorRegistry,
                ) {
                    AnchorRevealClipShape(
                        readSizeRect = { size ->
                            resolveAnchorRevealRect(
                                anchor = liveAnchorFor(anchor),
                                fullWidth = size.width,
                                fullHeight = size.height,
                                expandFraction = readExpandFraction(),
                            )
                        },
                        readCornerPx = {
                            with(density) {
                                resolveAnchorRevealCornerDp(
                                    anchor = liveAnchorFor(anchor),
                                    expandFraction = readExpandFraction(),
                                ).dp.toPx()
                            }
                        },
                    )
                }
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .zIndex(1f)
                        .drawBehind {
                            val expand = readExpandFraction()
                            val dissolve = readDissolveAlpha()
                            val elevationDp =
                                AnchorCardTransitionSpec.anchorCardElevationDp(expand) * dissolve
                            if (elevationDp <= 0.1f) return@drawBehind
                            val currentAnchor = liveAnchorFor(anchor)
                            val shellAlpha = AnchorCardTransitionSpec.anchorCardShellAlpha(
                                expandFraction = expand,
                                hasSourceBridge = hasAnySourceBridge,
                                isClosing = true,
                            ) * dissolve
                            drawAnchorCardGaussianShadow(
                                painter = anchorCardShadowPainter,
                                rect = resolveAnchorRevealRect(
                                    anchor = currentAnchor,
                                    fullWidth = size.width,
                                    fullHeight = size.height,
                                    expandFraction = expand,
                                ),
                                cornerRadiusPx = resolveAnchorRevealCornerDp(
                                    anchor = currentAnchor,
                                    expandFraction = expand,
                                ).dp.toPx(),
                                elevationDp = elevationDp,
                                shellAlpha = shellAlpha,
                            )
                        }
                        .graphicsLayer {
                            val expand = readExpandFraction()
                            val dissolve = readDissolveAlpha()
                            shape = closingRevealShape
                            clip = true
                            alpha = AnchorCardTransitionSpec.anchorCardShellAlpha(
                                expandFraction = expand,
                                hasSourceBridge = hasAnySourceBridge,
                                isClosing = true,
                            ) * dissolve
                        }
                        .drawWithContent {
                            val expand = readExpandFraction()
                            val surfaceColor = if (anchor.isHeroCard) {
                                containerColor
                            } else {
                                val startSurfaceColor =
                                    listRowBridge?.containerColor ?: containerColor
                                lerp(
                                    startSurfaceColor,
                                    containerColor,
                                    AnchorCardTransitionSpec.anchorSurfaceBlendFraction(expand),
                                )
                            }
                            drawRect(surfaceColor)
                            drawContent()
                        },
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                val expand = readExpandFraction()
                                val contentAlpha = readContentAlpha(
                                    expand = expand,
                                    isClosing = true,
                                )
                                alpha = contentAlpha
                                if (contentAlpha > 0.001f) {
                                    val currentAnchor = liveAnchorFor(anchor)
                                    val reveal = resolveAnchorRevealRect(
                                        anchor = currentAnchor,
                                        fullWidth = size.width,
                                        fullHeight = size.height,
                                        expandFraction = expand,
                                    )
                                    val contentScale = if (closingCommitStart != null) {
                                        AnchorCardTransitionSpec.anchorContentScaleFromStart(
                                            source = currentAnchor,
                                            fullWidth = size.width,
                                            startScale = closingCommitStart.startRect.width /
                                                size.width.coerceAtLeast(1f),
                                            expandFraction = expand,
                                        )
                                    } else {
                                        AnchorCardTransitionSpec.anchorContentScale(
                                            source = currentAnchor,
                                            fullWidth = size.width,
                                            expandFraction = expand,
                                        )
                                    }
                                    transformOrigin = TransformOrigin(0.5f, 0f)
                                    translationX = reveal.center.x - size.width * 0.5f
                                    translationY =
                                        AnchorCardTransitionSpec.anchorContentTranslationY(
                                            revealTop = reveal.top,
                                            statusBarTopPx = statusBarTopPx,
                                            expandFraction = expand,
                                        )
                                    scaleX = contentScale
                                    scaleY = contentScale
                                }
                            }
                            .drawBehind {
                                val contentAlpha = readContentAlpha(
                                    expand = readExpandFraction(),
                                    isClosing = true,
                                )
                                if (closingAnchorRecordState.hasRecorded && contentAlpha > 0.001f) {
                                    drawLayer(closingAnchorLayer)
                                }
                            },
                    )

                    if (bridgePainter != null) {
                        val painter = bridgePainter
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .drawBehind {
                                    val expand = readExpandFraction()
                                    val bridgeAlpha = readCoverBridgeAlpha(
                                        expand = expand,
                                        isClosing = true,
                                    )
                                    if (bridgeAlpha <= 0.001f) return@drawBehind
                                    val currentAnchor = liveAnchorFor(anchor)
                                    val reveal = resolveAnchorRevealRect(
                                        anchor = currentAnchor,
                                        fullWidth = size.width,
                                        fullHeight = size.height,
                                        expandFraction = expand,
                                    )
                                    val bridgeWidth = reveal.width
                                    val bridgeHeight = reveal.height
                                    if (bridgeWidth <= 0f || bridgeHeight <= 0f) {
                                        return@drawBehind
                                    }
                                    val bridgeSize = Size(bridgeWidth, bridgeHeight)
                                    val intrinsic = painter.intrinsicSize
                                    val scaleFactor = if (
                                        intrinsic.isSpecified &&
                                        intrinsic.width > 0f &&
                                        intrinsic.height > 0f
                                    ) {
                                        ContentScale.Crop.computeScaleFactor(
                                            intrinsic,
                                            bridgeSize,
                                        )
                                    } else {
                                        ScaleFactor(1f, 1f)
                                    }
                                    val drawWidth = if (
                                        intrinsic.isSpecified &&
                                        intrinsic.width > 0f
                                    ) {
                                        intrinsic.width * scaleFactor.scaleX
                                    } else {
                                        bridgeWidth
                                    }
                                    val drawHeight = if (
                                        intrinsic.isSpecified &&
                                        intrinsic.height > 0f
                                    ) {
                                        intrinsic.height * scaleFactor.scaleY
                                    } else {
                                        bridgeHeight
                                    }
                                    val left = reveal.left + (bridgeWidth - drawWidth) * 0.5f
                                    val top = reveal.top + (bridgeHeight - drawHeight) * 0.5f
                                    clipRect(
                                        left = reveal.left,
                                        top = reveal.top,
                                        right = reveal.right,
                                        bottom = reveal.bottom,
                                    ) {
                                        translate(left = left, top = top) {
                                            with(painter) {
                                                draw(
                                                    size = Size(drawWidth, drawHeight),
                                                    alpha = bridgeAlpha,
                                                )
                                            }
                                        }
                                    }
                                },
                        )
                    }

                    val heroVisual = heroBridge
                    val heroEditorialOverlay = heroVisual?.editorialOverlay
                    if (
                        heroVisual != null &&
                        heroEditorialOverlay != null &&
                        bridgePainter != null
                    ) {
                        val bridge = bridgePainter
                        Box(
                            modifier = Modifier
                                .size(
                                    with(density) { anchor.width.toDp() },
                                    with(density) { anchor.height.toDp() },
                                )
                                .graphicsLayer {
                                    val expand = readExpandFraction()
                                    val editorialAlpha = readHeroEditorialAlpha(
                                        expand = expand,
                                        isClosing = true,
                                    )
                                    alpha = editorialAlpha
                                    if (editorialAlpha > 0.001f) {
                                        val currentAnchor = liveAnchorFor(anchor)
                                        val reveal = resolveAnchorRevealRect(
                                            anchor = currentAnchor,
                                            fullWidth = hostSizePx.width,
                                            fullHeight = hostSizePx.height,
                                            expandFraction = expand,
                                        )
                                        val scale = (
                                            reveal.width /
                                                (currentAnchor.right - currentAnchor.left)
                                                    .coerceAtLeast(1f)
                                            ).coerceIn(0.85f, 1.45f)
                                        transformOrigin = TransformOrigin(0.5f, 1f)
                                        translationX = reveal.center.x - size.width * 0.5f
                                        translationY = reveal.bottom - size.height
                                        scaleX = scale
                                        scaleY = scale
                                    }
                                },
                        ) {
                            HomeHeroAlbumCardBottomBlurBackdrop(
                                painter = bridge,
                                blurEffect = heroVisual.bottomBlurEffect,
                                modifier = Modifier.fillMaxSize(),
                            )
                            HomeHeroAlbumCardEditorialOverlay(
                                overlay = heroEditorialOverlay,
                                onPlayClick = null,
                                hasBlurBackdrop = heroVisual.bottomBlurEffect != null,
                                showPlayButton = heroVisual.showPlayButton,
                                modifier = Modifier.align(Alignment.BottomCenter),
                            )
                        }
                    }

                    val rowBridge = listRowBridge
                    if (!anchor.isHeroCard && rowBridge != null) {
                        AnchorListRowBridgeOverlay(
                            anchor = anchor,
                            rowBridge = rowBridge,
                            isClosing = true,
                            readExpandFraction = readExpandFraction,
                            liveAnchorFor = ::liveAnchorFor,
                            resolveRevealRect = { current, expand ->
                                resolveAnchorRevealRect(
                                    anchor = current,
                                    fullWidth = hostSizePx.width,
                                    fullHeight = hostSizePx.height,
                                    expandFraction = expand,
                                )
                            },
                        )
                    }
                }
            }

            // Visual-only collapsing overlay for Library title zoom (zIndex = 1f, zero
            // pointerInput): replays the title-excluded outgoing sub-page texture while touches
            // pass directly through to Layer 0 from t = 0ms.
            if (isInterruptibleTitleZoomCollapse && fallbackTitleTarget != null) {
                val src = activeTitleSource
                val tgt = fallbackTitleTarget
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .zIndex(1f)
                        .drawBehind {
                            val frame = computeActiveTitleFrame(
                                src = src,
                                fallbackTgt = tgt,
                                isClosing = true,
                                dissolve = readDissolveAlpha(),
                            )
                            if (frame.parentUnderlayScrimAlpha > 0.001f) {
                                drawRect(Color.Black.copy(alpha = frame.parentUnderlayScrimAlpha))
                            }
                            if (frame.destinationCanvasAlpha > 0.001f) {
                                drawRect(containerColor.copy(alpha = frame.destinationCanvasAlpha))
                            }
                        },
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                val frame = computeActiveTitleFrame(
                                    src = src,
                                    fallbackTgt = tgt,
                                    isClosing = true,
                                    dissolve = readDissolveAlpha(),
                                )
                                alpha = frame.destinationContentAlpha
                                if (frame.destinationContentAlpha > 0.001f) {
                                    transformOrigin = TransformOrigin(
                                        0.5f,
                                        frame.destinationPivotYFraction,
                                    )
                                    translationX = 0f
                                    translationY = frame.destinationContentTranslationY
                                    scaleX = frame.destinationContentScale
                                    scaleY = frame.destinationContentScale
                                    val cornerPx = frame.destinationCornerDp.dp.toPx()
                                    if (cornerPx > 0.5f) {
                                        shape = LibraryTitleZoomSheetShape(cornerPx)
                                        clip = true
                                    } else {
                                        clip = false
                                    }
                                } else {
                                    clip = false
                                }
                            }
                            .drawBehind {
                                val frame = computeActiveTitleFrame(
                                    src = src,
                                    fallbackTgt = tgt,
                                    isClosing = true,
                                    dissolve = readDissolveAlpha(),
                                )
                                if (
                                    closingAnchorRecordState.hasRecorded &&
                                    frame.destinationContentAlpha > 0.001f
                                ) {
                                    drawLayer(closingAnchorLayer)
                                }
                            },
                    )
                }
            }

            // Flying shared-element title + accompanying leading icon overlay (zIndex = 1.5f,
            // zero pointerInput): renders above both layers for both open and close flights.
            if (
                isTitleZoomMode &&
                isTransitioning &&
                !reduceMotion &&
                activeTitleSource != null &&
                fallbackTitleTarget != null
            ) {
                val src = activeTitleSource
                val tgt = fallbackTitleTarget
                LibraryTitleZoomFlyingOverlay(
                    initialSource = src,
                    fallbackTarget = tgt,
                    isClosing = mode == NavTransitionMode.LIBRARY_TITLE_COLLAPSE,
                    reduceMotion = false,
                    hostHeightPx = effectiveHostHeightPx,
                    readExpandFraction = readExpandFraction,
                    readDissolveAlpha = {
                        if (isInterruptibleTitleZoomCollapse) readDissolveAlpha() else 1f
                    },
                    liveSourceProvider = { liveTitleSourceFor(src) },
                    liveTargetProvider = { liveTitleTargetFor(tgt) },
                )
            }

            // Layer D: replay the live source top chrome above the flying card (zIndex = 2f,
            // zero pointerInput). Always mounted so Compose invalidates draw on every animation
            // frame; visibility and offsets are gated entirely inside graphicsLayer/drawBehind.
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .zIndex(2f)
                    .graphicsLayer {
                        val topChromeKey = anchorRegistry?.activeTopChromeKey
                        alpha = if (
                            !isAnchorMode ||
                            !isTransitioning ||
                            reduceMotion ||
                            topChromeKey == null ||
                            anchorRegistry?.shouldProxyTopChrome(topChromeKey) != true ||
                            albumZoomController == null
                        ) {
                            0f
                        } else {
                            AnchorCardTransitionSpec.anchorSourceTopChromeAlpha(
                                readExpandFraction(),
                            )
                        }
                    }
                    .drawBehind {
                        val topChromeKey = anchorRegistry?.activeTopChromeKey ?: return@drawBehind
                        if (!isAnchorMode ||
                            !isTransitioning ||
                            reduceMotion ||
                            anchorRegistry?.shouldProxyTopChrome(topChromeKey) != true ||
                            albumZoomController == null
                        ) {
                            return@drawBehind
                        }
                        if (
                            AnchorCardTransitionSpec.anchorSourceTopChromeAlpha(
                                readExpandFraction(),
                            ) <= 0.001f
                        ) {
                            return@drawBehind
                        }
                        val controller = albumZoomController ?: return@drawBehind
                        val chromeState =
                            controller.resolveSourceTopChrome(topChromeKey) ?: return@drawBehind
                        if (!chromeState.hasRecorded) return@drawBehind
                        translate(
                            left = chromeState.originInRoot.x - hostOriginInRoot.x,
                            top = chromeState.originInRoot.y - hostOriginInRoot.y,
                        ) {
                            drawLayer(chromeState.layer)
                        }
                    },
            )
        }
    }
}

/**
 * Pixel-matched source-row bridge rendered inside the clipped expanding/collapsing card shell for
 * Library category & custom-section rows. Carries the exact row surface fill + icon + label +
 * optional subtitle + count/badge + chevron so rows lift smoothly out of their origin slot and
 * land back at the live scrolled slot with zero blank-card slab.
 */
@Composable
private fun AnchorListRowBridgeOverlay(
    anchor: AnchorCardHostRect,
    rowBridge: AnchorListRowBridgeVisual,
    isClosing: Boolean,
    readExpandFraction: () -> Float,
    liveAnchorFor: (AnchorCardHostRect) -> AnchorCardHostRect,
    resolveRevealRect: (AnchorCardHostRect, Float) -> Rect,
) {
    val density = LocalDensity.current
    val colors = AmTheme.colors
    Box(
        modifier = Modifier
            .fillMaxSize()
            .graphicsLayer {
                alpha = AnchorCardTransitionSpec.anchorListRowBridgeAlpha(
                    expandFraction = readExpandFraction(),
                    isClosing = isClosing,
                )
            }
            .background(rowBridge.containerColor),
    ) {
        Box(
            modifier = Modifier
                .size(
                    with(density) { anchor.width.toDp() },
                    with(density) { anchor.height.toDp() },
                )
                .graphicsLayer {
                    val expand = readExpandFraction()
                    val rowAlpha = AnchorCardTransitionSpec.anchorListRowBridgeAlpha(
                        expandFraction = expand,
                        isClosing = isClosing,
                    )
                    if (rowAlpha <= 0.001f) return@graphicsLayer
                    val currentAnchor = liveAnchorFor(anchor)
                    val reveal = resolveRevealRect(currentAnchor, expand)
                    val scale = (
                        reveal.width /
                            (currentAnchor.right - currentAnchor.left).coerceAtLeast(1f)
                        ).coerceIn(0.95f, 1.08f)
                    val extraHeight = (reveal.height - size.height).coerceAtLeast(0f)
                    transformOrigin = TransformOrigin(0.5f, 0.5f)
                    translationX = reveal.center.x - size.width * 0.5f
                    translationY = reveal.top + extraHeight * 0.16f * expand
                    scaleX = scale
                    scaleY = scale
                },
        ) {
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier.size(28.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Image(
                        painter = rememberVectorPainter(rowBridge.icon),
                        contentDescription = null,
                        colorFilter = ColorFilter.tint(colors.brandPrimary),
                        modifier = Modifier.size(22.dp),
                    )
                }
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = rowBridge.label,
                        style = AmTheme.typography.title3.copy(
                            fontSize = 19.sp,
                            fontWeight = FontWeight.Normal,
                        ),
                        color = colors.labelPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (rowBridge.subtitle.isNotBlank()) {
                        Text(
                            text = rowBridge.subtitle,
                            style = AmTheme.typography.caption1,
                            color = colors.labelSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (rowBridge.showCountAsBadge) {
                    val badgeText = rowBridge.countLabel.takeIf { it.isNotEmpty() && it != "0" }
                    if (badgeText != null) {
                        MochiBadge(
                            text = badgeText,
                            color = colors.brandPrimary,
                            contentColor = colors.onBrandPrimary,
                            modifier = Modifier.padding(end = 6.dp),
                        )
                    }
                } else if (rowBridge.countLabel.isNotEmpty() && rowBridge.countLabel != "0") {
                    Text(
                        text = rowBridge.countLabel,
                        style = AmTheme.typography.subhead.tabularNumbers,
                        color = colors.labelSecondary,
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                }
                Image(
                    painter = rememberVectorPainter(rowBridge.chevronIcon),
                    contentDescription = null,
                    colorFilter = ColorFilter.tint(colors.labelTertiary),
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}
