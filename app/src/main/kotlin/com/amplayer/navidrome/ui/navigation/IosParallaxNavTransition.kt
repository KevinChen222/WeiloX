package com.amplayer.navidrome.ui.navigation

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.CompositingStrategy
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.amplayer.navidrome.core.designsystem.components.AmGaussianShadowPainter
import com.amplayer.navidrome.core.designsystem.components.LocalAmDockBackdropScrollSignal
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.LocalAmMotionConfig
import com.amplayer.navidrome.core.liquidglass.physics.rememberReducedMotion
import com.amplayer.navidrome.ui.home.HomeHeroAlbumCardBottomBlurBackdrop
import com.amplayer.navidrome.ui.home.HomeHeroAlbumCardEditorialOverlay
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.distinctUntilChanged
import ui.feice.mochi.anim.mochiReduceMotion
import ui.feice.mochi.effect.content.mochiBlur
import ui.feice.mochi.navigation.MochiNavDefaults
import ui.feice.mochi.navigation.rememberMochiScreenCorners

/**
 * True while [IosParallaxNavHost] is actively animating between two routes.
 * Child detail screens can use this to bypass heavy nested offscreen backdrop shaders during the
 * short horizontal slide and restore full optical refraction as soon as the transition settles.
 */
val LocalIsNavTransitioning: ProvidableCompositionLocal<Boolean> =
    compositionLocalOf { false }

private data class NavRenderLayer<T>(
    val state: T,
    val key: Any,
    val isActive: Boolean,
    val isRetainedHidden: Boolean = false,
    val isInteractiveUnderlay: Boolean = false,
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
    mochiCardExpandConfig: MochiCardExpandHostConfig<T>? = null,
    resolveAnchorRect: ((outgoing: T, incoming: T, isForward: Boolean) -> AnchorCardHostRect?)? = null,
    predictiveBackState: AnchorPredictiveBackState<T>? = null,
    slideConfig: IosParallaxSlideConfig<T>? = null,
    content: @Composable (T) -> Unit,
) {
    val parentNavTransitioning = LocalIsNavTransitioning.current
    val motionConfig = LocalAmMotionConfig.current
    val reduceMotion = mochiReduceMotion() || rememberReducedMotion()
    val slowMotionFactor = motionConfig.slowMotionFactor
    val density = LocalDensity.current
    val slideBackScope = rememberCoroutineScope()
    val statusBarTopPx = WindowInsets.statusBars.getTop(density).toFloat()
    val anchorRegistry = LocalAnchorCardRegistry.current
    val mochiCardRegistry = LocalMochiCardExpandRegistry.current
    val albumZoomController = LocalAlbumZoomController.current
    val isDarkTheme = AmTheme.colors.isDark
    val mochiScreenCorners = rememberMochiScreenCorners()
    val framePeriodNanos = rememberMochiCardFramePeriodNanos()
    val mochiNavSpec = MochiNavDefaults.spec(
        sourceScrim = Color.Black.copy(alpha = MochiCardExpandMath.sourceScrimMaxAlpha(isDarkTheme)),
    )
    val predictiveFallbackCornerPx = with(density) {
        MochiCardExpandMath.PREDICTIVE_FALLBACK_CORNER_DP.dp.toPx()
    }
    var hostOriginInRoot by remember { mutableStateOf(Offset.Zero) }
    var hostSizePx by remember { mutableStateOf(Size.Zero) }
    val resolvedKey = contentKey(targetState)
    val currentOnSuppressedTransitionEnded by rememberUpdatedState(onSuppressedTransitionEnded)
    val retainKey = slideConfig?.retainKey
    var cachedRetainedState by remember(retainKey) { mutableStateOf(slideConfig?.retainState) }
    if (retainKey != null) {
        if (resolvedKey == retainKey) {
            cachedRetainedState = targetState
        } else if (cachedRetainedState == null && slideConfig.retainState != null) {
            cachedRetainedState = slideConfig.retainState
        }
    }
    val slideBackState = remember { IosInteractiveSlideBackState() }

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
    val internalMochiFlightMemory = remember { MochiCardExpandFlightMemory() }
    val mochiFlightMemory = mochiCardExpandConfig?.flightMemory ?: internalMochiFlightMemory
    val mochiDriver = remember(mochiFlightMemory) { MochiCardExpandDriverState(mochiFlightMemory) }
    val mochiOpenScratch = remember { MochiCardExpandDrawScratch() }
    var activeMochiFlightVersion by remember { mutableIntStateOf(0) }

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

    val readProgress: () -> Float = remember(navState, progress, mochiDriver, reduceMotion) {
        {
            if (
                !reduceMotion &&
                (navState.mode == NavTransitionMode.MOCHI_CARD_EXPAND ||
                    navState.mode == NavTransitionMode.MOCHI_CARD_COLLAPSE)
            ) {
                val mp = mochiDriver.readProgress(navState.transitionVersion).coerceIn(0f, 1f)
                if (navState.mode == NavTransitionMode.MOCHI_CARD_EXPAND) mp else (1f - mp)
            } else if (animatedVersion == navState.transitionVersion) {
                progress.value.coerceIn(0f, 1f)
            } else {
                navState.pendingStartProgress.coerceIn(0f, 1f)
            }
        }
    }
    // 0f = source row/card, 1f = fully expanded page (collapsed page during COLLAPSE).
    val readExpandFraction: () -> Float = remember(navState, readProgress, mochiDriver, reduceMotion) {
        {
            if (
                !reduceMotion &&
                (navState.mode == NavTransitionMode.MOCHI_CARD_EXPAND ||
                    navState.mode == NavTransitionMode.MOCHI_CARD_COLLAPSE)
            ) {
                mochiDriver.readProgress(navState.transitionVersion).coerceIn(0f, 1f)
            } else {
                val p = readProgress().coerceIn(0f, 1f)
                if (
                    navState.mode == NavTransitionMode.ANCHOR_EXPAND ||
                    navState.mode == NavTransitionMode.MOCHI_CARD_EXPAND
                ) {
                    p
                } else {
                    1f - p
                }
            }
        }
    }

    // Read progress.value ONLY when target route changes and outside Snapshot observation so the
    // 120Hz spring animation NEVER triggers per-frame recomposition of IosParallaxNavHost.
    if (resolvedKey != navState.activeKey || navState.activeState != targetState) {
        val prevMode = navState.mode
        val prevVersion = navState.transitionVersion
        val prevWasMochi = navState.isTransitioning &&
            !reduceMotion &&
            (prevMode == NavTransitionMode.MOCHI_CARD_EXPAND ||
                prevMode == NavTransitionMode.MOCHI_CARD_COLLAPSE)
        val prevMochiSource = navState.activeMochiCardSource
        val curMochiP = Snapshot.withoutReadObservation { mochiDriver.readProgress(prevVersion) }
        val curMochiM = Snapshot.withoutReadObservation { mochiDriver.readMove(prevVersion) }
        val curMochiF = Snapshot.withoutReadObservation { mochiDriver.readFade(prevVersion) }
        val curMochiB = Snapshot.withoutReadObservation { mochiDriver.readBack(prevVersion) }
        val currentProgress = Snapshot.withoutReadObservation {
            if (prevWasMochi) {
                val clamped = curMochiP.coerceIn(0f, 1f)
                if (prevMode == NavTransitionMode.MOCHI_CARD_EXPAND) clamped else (1f - clamped)
            } else if (animatedVersion == prevVersion) {
                progress.value.coerceIn(0f, 1f)
            } else {
                navState.pendingStartProgress
            }
        }
        val overrideKey = outgoingOverrideState?.let(contentKey)
        val canResolveShared = resolvedKey != navState.activeKey &&
            !isRootSwitch &&
            !suppressOutgoingForOverride
        val mochiSource = if (canResolveShared) {
            mochiCardExpandConfig?.resolveSource?.invoke(navState.activeState, targetState, isForward)
        } else {
            null
        }
        val anchorRect = if (canResolveShared && mochiSource == null) {
            resolveAnchorRect?.invoke(navState.activeState, targetState, isForward)
        } else {
            null
        }
        val commitSeed = if (!isForward && !isRootSwitch && !suppressOutgoingForOverride) {
            slideBackState.consumeCommitSeed()
        } else {
            slideBackState.clearPendingCommitSeed()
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
            mochiCardSource = mochiSource,
            forcedStartProgress = commitSeed?.startProgress,
            forcedInitialVelocity = commitSeed?.initialVelocity ?: 0f,
        )
        if (started) {
            slideBackState.clearImmediately()
            closingAnchorRecordState.hasRecorded = false
            closingAnchorRecordState.recordedSize = IntSize.Zero
            val resolvedMochiSource = navState.activeMochiCardSource
            val resolvedAnchor = navState.activeAnchorRect
            val flightKey = resolvedAnchor?.anchorKey
            if (
                !reduceMotion &&
                (navState.mode == NavTransitionMode.MOCHI_CARD_EXPAND ||
                    navState.mode == NavTransitionMode.MOCHI_CARD_COLLAPSE) &&
                resolvedMochiSource != null
            ) {
                activeCommitStart = null
                predictiveBackState?.clearPendingCommitStart()
                anchorRegistry?.clearFlight(clearRetained = isRootSwitch)
                val isClosing = navState.mode == NavTransitionMode.MOCHI_CARD_COLLAPSE
                val isMochiReversal = navState.lastTransitionWasExactReversal && prevWasMochi
                val reversalFrame = if (isMochiReversal) {
                    val sampleSize = hostSizePx.takeIf { it.width > 1f && it.height > 1f }
                        ?: Size(with(density) { 412.dp.toPx() }, with(density) { 900.dp.toPx() })
                    val sampleSource = prevMochiSource ?: resolvedMochiSource
                    val liveSampleSource = mochiCardRegistry?.resolveLiveSourceGeometry(sampleSource)
                        ?: sampleSource
                    mochiDriver.computeFrame(
                        version = prevVersion,
                        hostSize = sampleSize,
                        source = liveSampleSource,
                        sourceCornerPx = with(density) { liveSampleSource.cornerRadiusDp.dp.toPx() },
                        sourceColor = liveSampleSource.containerColor,
                        destinationBgColor = containerColor,
                        screenCorners = mochiScreenCorners,
                        predictiveFallbackCornerPx = predictiveFallbackCornerPx,
                        isDarkTheme = isDarkTheme,
                        spec = mochiNavSpec, hasActiveSharedFlight = mochiCardRegistry?.hasActiveSharedFlight == true,
                    )
                } else {
                    null
                }
                mochiDriver.prepareStart(
                    isClosing = isClosing,
                    isReversal = isMochiReversal,
                    curP = curMochiP,
                    curM = curMochiM,
                    curF = curMochiF,
                    curB = curMochiB,
                    reversalSampleFrame = reversalFrame,
                    sourceKey = resolvedMochiSource.key,
                )
                val candidateKey = resolvedMochiSource.topChromeKey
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
                        mochiCardRegistry?.updateTopChromeBottom(candidateKey, liveBottom)
                    }
                }
                mochiCardRegistry?.beginFlight(
                    source = resolvedMochiSource,
                    isClosing = isClosing,
                    readExpandFraction = readExpandFraction,
                    statusBarTopPx = statusBarTopPx,
                )
                activeMochiFlightVersion = mochiCardRegistry?.activeFlightVersion ?: 0
            } else if (!reduceMotion &&
                (navState.mode == NavTransitionMode.ANCHOR_EXPAND ||
                    navState.mode == NavTransitionMode.ANCHOR_COLLAPSE) &&
                flightKey != null
            ) {
                mochiFlightMemory.clearCommitSeed()
                mochiCardRegistry?.clearFlight(clearAllRetained = isRootSwitch, expectedFlightVersion = activeMochiFlightVersion)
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
                anchorRegistry?.beginFlight(
                    key = flightKey,
                    hasSourceBridge = hasCoverBridgeOnStart,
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
                mochiFlightMemory.clearCommitSeed()
                anchorRegistry?.clearFlight(clearRetained = isRootSwitch)
                mochiCardRegistry?.clearFlight(clearAllRetained = isRootSwitch, expectedFlightVersion = activeMochiFlightVersion)
            }
        }
    }

    val currentVersion = navState.transitionVersion
    LaunchedEffect(currentVersion) {
        if (currentVersion == 0) return@LaunchedEffect
        val wasSuppressingThisVersion = navState.suppressOutgoingVersion == currentVersion
        if (
            !reduceMotion &&
            (navState.mode == NavTransitionMode.MOCHI_CARD_EXPAND ||
                navState.mode == NavTransitionMode.MOCHI_CARD_COLLAPSE)
        ) {
            val launchedFlightVersion = activeMochiFlightVersion
            mochiDriver.runFlight(
                version = currentVersion,
                isClosing = navState.mode == NavTransitionMode.MOCHI_CARD_COLLAPSE,
                wasExactReversal = navState.lastTransitionWasExactReversal,
                slowMotionFactor = slowMotionFactor,
                framePeriodNanos = framePeriodNanos,
            )
            if (navState.transitionVersion == currentVersion) {
                navState.onTransitionFinished(currentVersion)
                if (!navState.isTransitioning) {
                    mochiCardRegistry?.clearFlight(expectedFlightVersion = launchedFlightVersion)
                }
            }
            if (wasSuppressingThisVersion) {
                currentOnSuppressedTransitionEnded?.invoke()
            }
            return@LaunchedEffect
        }
        val start = navState.pendingStartProgress.coerceIn(0f, 1f)
        val startVelocity = navState.pendingInitialVelocity
        progress.snapTo(start)
        animatedVersion = currentVersion
        if (start < 0.999f) {
            if (
                activeCommitStart == null &&
                shouldDeferFirstFrameForRetainedPop(
                    mode = navState.mode,
                    startProgress = start,
                    retainKey = retainKey,
                    activeKey = navState.activeKey,
                )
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
                NavTransitionMode.MOCHI_CARD_EXPAND -> tween<Float>(
                    durationMillis = MochiCardExpandMath.REDUCE_MOTION_OPEN_MS,
                )
                NavTransitionMode.MOCHI_CARD_COLLAPSE -> tween<Float>(
                    durationMillis = MochiCardExpandMath.REDUCE_MOTION_CLOSE_MS,
                )
            }
            progress.animateTo(
                targetValue = 1f,
                animationSpec = spec,
                initialVelocity = startVelocity,
            )
        }
        navState.onTransitionFinished(currentVersion)
        if (!navState.isTransitioning) {
            anchorRegistry?.clearFlight()
            mochiCardRegistry?.clearFlight(expectedFlightVersion = activeMochiFlightVersion)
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

    val outgoing = navState.outgoingState
    val outgoingKey = navState.outgoingKey
    val active = navState.activeState
    val activeKey = navState.activeKey
    val mode = navState.mode
    val canInteractiveSlideBack = slideConfig?.enableInteractiveSlideBack == true &&
        slideConfig.onInteractiveSlideBackPop != null &&
        retainKey != null &&
        activeKey != retainKey &&
        cachedRetainedState != null
    val isInteractiveSlideBackActive = !isTransitioning &&
        canInteractiveSlideBack &&
        slideBackState.isActive
    val effectiveTransitioning = isTransitioning || isInteractiveSlideBackActive
    val currentOnTransitioningChanged by rememberUpdatedState(slideConfig?.onTransitioningChanged)
    val onSlideCoverProviderReady = slideConfig?.onSlideCoverProviderReady
    val readSlideCover: () -> Float = remember(navState, slideBackState, readProgress, retainKey) {
        {
            computeIosParallaxSlideCover(
                retainKey = retainKey,
                activeKey = navState.activeKey,
                outgoingKey = navState.outgoingKey,
                mode = navState.mode,
                isTransitioning = navState.isTransitioning,
                transitionProgress = readProgress(),
                isInteractiveSlideBackActive = !navState.isTransitioning && slideBackState.isActive,
                interactiveDragFraction = slideBackState.currentDragFraction,
            )
        }
    }
    DisposableEffect(onSlideCoverProviderReady, readSlideCover) {
        onSlideCoverProviderReady?.invoke(readSlideCover)
        onDispose {
            onSlideCoverProviderReady?.invoke(null)
        }
    }
    val cancelSlideBackSpring: () -> SpringSpec<Float> = {
        val base = motionConfig.pagePushSpring()
        SpringSpec(
            dampingRatio = base.dampingRatio,
            stiffness = base.stiffness,
            visibilityThreshold = 0.002f,
        )
    }
    val canPredictiveSlideBack = canInteractiveSlideBack && slideConfig?.enablePredictiveBack == true
    val currentSlideBackPop by rememberUpdatedState(slideConfig?.onInteractiveSlideBackPop)
    if (slideConfig?.enableInteractiveSlideBack == true) {
        IosParallaxPredictiveSlideBackHandler(
            enabled = canPredictiveSlideBack,
            reduceMotion = reduceMotion,
            slideBackState = slideBackState,
            cancelSpringSpec = cancelSlideBackSpring,
            onCommitPop = { currentSlideBackPop?.invoke() },
        )
    }
    val dockScrollSignal = LocalAmDockBackdropScrollSignal.current
    val navTransitionSignalKey = remember { Any() }
    // Pause behind-dock GPU luminance readbacks (`probeLayer.toImageBitmap()`) while horizontal
    // push/pop transitions are animating so no 220ms mid-slide GPU pipeline stall drops frames.
    DisposableEffect(dockScrollSignal, navTransitionSignalKey, effectiveTransitioning) {
        dockScrollSignal?.setSourceScrolling(navTransitionSignalKey, effectiveTransitioning)
        onDispose {
            dockScrollSignal?.clearSource(navTransitionSignalKey)
        }
    }
    DisposableEffect(effectiveTransitioning) {
        currentOnTransitioningChanged?.invoke(effectiveTransitioning)
        onDispose { }
    }
    DisposableEffect(Unit) {
        onDispose { currentOnTransitioningChanged?.invoke(false) }
    }
    val isAnchorMode = mode == NavTransitionMode.ANCHOR_EXPAND ||
        mode == NavTransitionMode.ANCHOR_COLLAPSE
    val isMochiCardMode = mode == NavTransitionMode.MOCHI_CARD_EXPAND ||
        mode == NavTransitionMode.MOCHI_CARD_COLLAPSE
    val activeAnchor = navState.activeAnchorRect
    val activeMochiSource = navState.activeMochiCardSource
    fun liveMochiSourceFor(src: MochiCardExpandSourceHostGeometry): MochiCardExpandSourceHostGeometry =
        mochiCardRegistry?.resolveLiveSourceGeometry(src) ?: src
    fun computeActiveMochiFrame(
        size: Size,
        src: MochiCardExpandSourceHostGeometry,
        dissolve: Float = 1f,
    ): MochiCardExpandFrame {
        val currentSource = liveMochiSourceFor(src)
        return mochiDriver.computeFrame(
            version = navState.transitionVersion,
            hostSize = size,
            source = currentSource,
            sourceCornerPx = with(density) { currentSource.cornerRadiusDp.dp.toPx() },
            sourceColor = currentSource.containerColor,
            destinationBgColor = containerColor,
            screenCorners = mochiScreenCorners,
            predictiveFallbackCornerPx = predictiveFallbackCornerPx,
            isDarkTheme = isDarkTheme,
            spec = mochiNavSpec,
            dissolveAlpha = dissolve, hasActiveSharedFlight = mochiCardRegistry?.hasActiveSharedFlight == true,
        )
    }
    val closingCommitStart = activeCommitStart?.takeIf {
        mode == NavTransitionMode.ANCHOR_COLLAPSE
    }
    val predictiveState = predictiveBackState
    val previewUnderlay = predictiveState?.previewUnderlayState
    val isAnchorPredictivePreview = !isTransitioning &&
        !reduceMotion &&
        predictiveState?.isActive == true &&
        previewUnderlay != null &&
        contentKey(previewUnderlay) != activeKey
    val mochiPredictiveState = mochiCardExpandConfig?.predictiveBackState
    val mochiPreviewUnderlay = mochiPredictiveState?.previewUnderlayState
    val isMochiPredictivePreview = !isTransitioning &&
        !reduceMotion &&
        !isAnchorPredictivePreview &&
        mochiPredictiveState?.isActive == true &&
        mochiPreviewUnderlay != null &&
        contentKey(mochiPreviewUnderlay) != activeKey
    val isPredictivePreview = isAnchorPredictivePreview || isMochiPredictivePreview
    DisposableEffect(mochiCardRegistry, isMochiPredictivePreview) {
        if (isMochiPredictivePreview) mochiCardRegistry?.setPredictiveBackActive(true)
        onDispose { if (isMochiPredictivePreview) mochiCardRegistry?.setPredictiveBackActive(false) }
    }
    fun computeActiveMochiPredictiveFrame(
        size: Size,
        state: MochiCardPredictiveBackState<T>,
    ): MochiCardExpandFrame = computeMochiPredictiveCardFrame(
        backProgress = state.currentBackProgress,
        swipeEdge = state.swipeEdge,
        dragOffsetYPx = state.dragOffsetYPx,
        hostSize = size,
        screenCorners = mochiScreenCorners,
        predictiveFallbackCornerPx = predictiveFallbackCornerPx,
        isDarkTheme = isDarkTheme,
        spec = mochiNavSpec,
    )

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
    val hasCoverBridge = bridgePainter != null
    val hasAnySourceBridge = hasCoverBridge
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
    val isInterruptibleMochiCollapse = isTransitioning &&
        mode == NavTransitionMode.MOCHI_CARD_COLLAPSE &&
        !reduceMotion &&
        activeMochiSource != null
    val isInterruptibleCollapse = isInterruptibleAnchorCollapse || isInterruptibleMochiCollapse

    LaunchedEffect(
        currentVersion,
        isInterruptibleAnchorCollapse,
        isInterruptibleMochiCollapse,
        activeAnchor,
        activeMochiSource,
        anchorRegistry,
        mochiCardRegistry,
    ) {
        collapseDissolveAlpha.snapTo(1f)
        collapseDissolveVersion = currentVersion
        if (isInterruptibleMochiCollapse && activeMochiSource != null && mochiCardRegistry != null) {
            val dissolveFlightVersion = activeMochiFlightVersion
            withFrameNanos { }
            withFrameNanos { }
            if (!mochiCardRegistry.isActiveSourceAttached && mochiCardRegistry.isActiveFlightClosing) {
                mochiCardRegistry.triggerOffscreenDissolveIfNeeded()
            }
            snapshotFlow {
                Triple(
                    mochiCardRegistry.isOffscreenDissolving ||
                        mochiCardRegistry.isLiveTargetOffscreen(activeMochiSource),
                    mochiCardRegistry.shouldFinishCollapseImmediately,
                    currentVersion,
                )
            }
                .distinctUntilChanged()
                .collect { (offscreen, finishNow, _) ->
                    if (finishNow) {
                        collapseDissolveAlpha.snapTo(0f)
                        navState.onTransitionFinished(currentVersion)
                        if (!navState.isTransitioning) {
                            mochiCardRegistry.clearFlight(expectedFlightVersion = dissolveFlightVersion)
                        }
                        return@collect
                    }
                    if (offscreen) {
                        mochiCardRegistry.triggerOffscreenDissolveIfNeeded()
                        if (collapseDissolveAlpha.value > 0.001f) {
                            val safeScale = if (slowMotionFactor.isFinite()) {
                                slowMotionFactor.coerceIn(0.1f, 4f)
                            } else {
                                1f
                            }
                            val durationMs = (MochiCardExpandMath.OFFSCREEN_DISSOLVE_MS / safeScale)
                                .roundToInt()
                                .coerceIn(60, 420)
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
                            mochiCardRegistry.clearFlight(expectedFlightVersion = dissolveFlightVersion)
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
    DisposableEffect(anchorRegistry, mochiCardRegistry) {
        onDispose {
            anchorRegistry?.clearFlight()
            mochiCardRegistry?.clearFlight(expectedFlightVersion = activeMochiFlightVersion)
        }
    }
    val anchorFallbackMode = when (mode) {
        NavTransitionMode.ANCHOR_COLLAPSE,
        NavTransitionMode.MOCHI_CARD_COLLAPSE,
        -> NavTransitionMode.POP
        NavTransitionMode.ANCHOR_EXPAND,
        NavTransitionMode.MOCHI_CARD_EXPAND,
        -> NavTransitionMode.PUSH
        else -> mode
    }

    val retainedUnderlay = cachedRetainedState
    val baseLayers = when {
        outgoing != null && outgoingKey != null && !isSuppressingOutgoing -> listOf(
            NavRenderLayer(state = outgoing, key = outgoingKey, isActive = false),
            NavRenderLayer(state = active, key = activeKey, isActive = true),
        )
        isAnchorPredictivePreview && previewUnderlay != null -> listOf(
            NavRenderLayer(
                state = previewUnderlay,
                key = contentKey(previewUnderlay),
                isActive = false,
            ),
            NavRenderLayer(state = active, key = activeKey, isActive = true),
        )
        isMochiPredictivePreview && mochiPreviewUnderlay != null -> listOf(
            NavRenderLayer(
                state = mochiPreviewUnderlay,
                key = contentKey(mochiPreviewUnderlay),
                isActive = false,
            ),
            NavRenderLayer(state = active, key = activeKey, isActive = true),
        )
        retainKey != null && retainedUnderlay != null && activeKey != retainKey -> listOf(
            NavRenderLayer(
                state = retainedUnderlay,
                key = retainKey,
                isActive = false,
                isRetainedHidden = !isInteractiveSlideBackActive,
                isInteractiveUnderlay = isInteractiveSlideBackActive,
            ),
            NavRenderLayer(state = active, key = activeKey, isActive = true),
        )
        else -> listOf(
            NavRenderLayer(state = active, key = activeKey, isActive = true),
        )
    }
    val layers = if (
        retainKey != null &&
        retainedUnderlay != null &&
        baseLayers.none { it.key == retainKey }
    ) {
        listOf(
            NavRenderLayer(
                state = retainedUnderlay,
                key = retainKey,
                isActive = false,
                isRetainedHidden = true,
            ),
        ) + baseLayers
    } else {
        baseLayers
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
    val fullSwipeModifier = rememberIosParallaxFullSwipeModifier(
        enabled = slideConfig?.enableInteractiveSlideBack == true,
        canStart = canInteractiveSlideBack && !reduceMotion && !isTransitioning && !parentNavTransitioning && !isPredictivePreview && !slideBackState.isPredictiveBack,
        slideBackState = slideBackState,
        scope = slideBackScope,
        cancelSpringSpec = cancelSlideBackSpring,
        onCommitPop = { currentSlideBackPop?.invoke() },
    )

    CompositionLocalProvider(
        LocalIsNavTransitioning provides (parentNavTransitioning || effectiveTransitioning || isPredictivePreview),
    ) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .then(if (showContainerBackground) Modifier.background(containerColor) else Modifier)
                .clipToBounds()
                .then(fullSwipeModifier)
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
                                anchorRegistry?.underlayPivotInRoot = Offset(pos.x + widthPx * 0.5f, pos.y + heightPx * 0.5f)
                                if (mochiCardExpandConfig != null && mochiCardRegistry != null) {
                                    mochiCardRegistry.hostOriginInRoot = pos
                                    mochiCardRegistry.hostViewportSize = hostSizePx
                                }
                            }
                        }
                    }
                },
        ) {
            // Unified keyed sibling loop preserves composition slots (e.g. LazyListState) across
            // mid-flight Push <-> Pop reversals and when the exiting layer finishes and disposes.
            layers.forEach { layer ->
                key(layer.key) {
                    val isParkedClosingAnchor = isInterruptibleCollapse && !layer.isActive && !layer.isRetainedHidden
                    val isInteractiveTopSheet = isInteractiveSlideBackActive && layer.isActive
                    val layerZ = when {
                        layer.isRetainedHidden -> -2f
                        isInteractiveSlideBackActive -> if (layer.isActive) 1f else 0f
                        isPredictivePreview -> if (layer.isActive) 1f else 0f
                        isParkedClosingAnchor -> -1f
                        layer.isActive -> navState.activeLayerZIndex()
                        else -> navState.outgoingLayerZIndex()
                    }
                    val isTopMovingSheet = when {
                        layer.isRetainedHidden -> false
                        isInteractiveTopSheet -> true
                        isPredictivePreview -> layer.isActive
                        else -> isTransitioning && when (mode) {
                            NavTransitionMode.PUSH,
                            NavTransitionMode.ANCHOR_EXPAND,
                            NavTransitionMode.MOCHI_CARD_EXPAND,
                            -> layer.isActive
                            NavTransitionMode.POP,
                            NavTransitionMode.ANCHOR_COLLAPSE,
                            NavTransitionMode.MOCHI_CARD_COLLAPSE,
                            -> !layer.isActive
                            NavTransitionMode.ROOT_FADE -> false
                        }
                    }
                    val isUnderlyingSheet = when {
                        layer.isRetainedHidden -> false
                        layer.isInteractiveUnderlay -> true
                        isPredictivePreview -> !layer.isActive
                        else -> isTransitioning && when (mode) {
                            NavTransitionMode.PUSH,
                            NavTransitionMode.ANCHOR_EXPAND,
                            NavTransitionMode.MOCHI_CARD_EXPAND,
                            -> !layer.isActive
                            NavTransitionMode.POP,
                            NavTransitionMode.ANCHOR_COLLAPSE,
                            NavTransitionMode.MOCHI_CARD_COLLAPSE,
                            -> layer.isActive
                            NavTransitionMode.ROOT_FADE -> false
                        }
                    }
                    val retainedSemanticsModifier = if (layer.isRetainedHidden || layer.isInteractiveUnderlay) {
                        Modifier.clearAndSetSemantics {}
                    } else {
                        Modifier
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
                        layer.isRetainedHidden -> Modifier.drawWithContent {
                            // Draw-skipped while fully covered by an active pushed route so the
                            // retained composition slot stays alive at zero GPU/draw cost.
                        }

                        isInteractiveTopSheet -> Modifier.graphicsLayer {
                            translationX = computeInteractiveSlideTopTranslationX(
                                widthPx = size.width,
                                dragFraction = slideBackState.currentDragFraction,
                            )
                            scaleX = 1f
                            scaleY = 1f
                            alpha = 1f
                        }

                        layer.isInteractiveUnderlay -> Modifier.graphicsLayer {
                            translationX = computeInteractiveSlideUnderlayTranslationX(
                                widthPx = size.width,
                                dragFraction = slideBackState.currentDragFraction,
                            )
                            scaleX = 1f
                            scaleY = 1f
                            alpha = 1f
                        }

                        isAnchorPredictivePreview && layer.isActive && predictiveState != null -> {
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

                        isAnchorPredictivePreview && !layer.isActive && predictiveState != null -> {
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

                        isMochiPredictivePreview && layer.isActive && mochiPredictiveState != null -> {
                            val state = mochiPredictiveState
                            Modifier
                                .graphicsLayer {
                                    val frame = computeActiveMochiPredictiveFrame(size, state)
                                    shape = MochiCardExpandOutlineShape(frame.outline)
                                    clip = true
                                    alpha = 1f
                                }
                                .drawWithContent {
                                    drawRect(containerColor)
                                    drawContent()
                                }
                        }

                        // Stationary source page behind Mochi predictive back preview (zero blur).
                        isMochiPredictivePreview && !layer.isActive -> Modifier.background(containerColor)

                        // Reduced motion: no clipping, no scale, no slide — a clean cross-fade.
                        (isAnchorMode || isMochiCardMode) && reduceMotion -> Modifier.graphicsLayer {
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

                        // Parked closing route (zIndex = -1f): records its unscaled display list
                        // once into offscreen closingAnchorLayer and skips direct screen draw;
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

                        // Mochi wide-card expanding container: hardware RoundRect clip driven by
                        // dual springs (size smooth 300ms + move snappy 300ms).
                        isMochiCardMode && isTopMovingSheet && activeMochiSource != null -> {
                            val src = activeMochiSource
                            Modifier.graphicsLayer {
                                val frame = computeActiveMochiFrame(size, src)
                                shape = MochiCardExpandOutlineShape(frame.outline)
                                clip = true
                                alpha = frame.containerAlpha
                            }
                        }

                        // Mochi wide-card parent list underneath: stays stationary (scale = 1f,
                        // zero blur) with flat scrim darkening in the sibling scrim Box below.
                        isMochiCardMode && isUnderlyingSheet && activeMochiSource != null ->
                            Modifier.background(containerColor)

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
                                    drawRect(containerColor)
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
                                    NavTransitionMode.MOCHI_CARD_EXPAND,
                                    NavTransitionMode.MOCHI_CARD_COLLAPSE,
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
                            .then(retainedSemanticsModifier)
                            .then(layerMotionModifier)
                            .then(interactionBlocker),
                    ) {
                        val isAnchorTopSheet = isAnchorMode &&
                            !reduceMotion &&
                            isTopMovingSheet &&
                            !isParkedClosingAnchor &&
                            activeAnchor != null
                        val isMochiTopSheet = isMochiCardMode &&
                            !reduceMotion &&
                            isTopMovingSheet &&
                            !isParkedClosingAnchor &&
                            activeMochiSource != null
                        val isAnchorPredictiveTopSheet = isAnchorPredictivePreview &&
                            layer.isActive &&
                            predictiveState != null
                        val isMochiPredictiveTopSheet = isMochiPredictivePreview &&
                            layer.isActive &&
                            mochiPredictiveState != null
                        val layerCoordRootRef = remember(layer.key) {
                            MochiCardExpandCoordinateRootRef()
                        }
                        // Single unconditional composition slot so destination screens never
                        // dispose/remount across expand settle, collapse start, or predictive back.
                        CompositionLocalProvider(
                            LocalMochiCardExpandCoordinateRoot provides layerCoordRootRef,
                        ) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .graphicsLayer {
                                    when {
                                        isMochiTopSheet && activeMochiSource != null -> {
                                            val frame = computeActiveMochiFrame(size, activeMochiSource)
                                            transformOrigin = TransformOrigin(0f, 0f)
                                            translationX = frame.rect.left
                                            translationY = frame.rect.top
                                            scaleX = frame.pageScale
                                            scaleY = frame.pageScale
                                            alpha = 1f
                                            clip = false
                                        }

                                        isMochiPredictiveTopSheet && mochiPredictiveState != null -> {
                                            val frame = computeActiveMochiPredictiveFrame(
                                                size = size,
                                                state = mochiPredictiveState,
                                            )
                                            transformOrigin = TransformOrigin(0f, 0f)
                                            translationX = frame.rect.left
                                            translationY = frame.rect.top
                                            scaleX = frame.pageScale
                                            scaleY = frame.pageScale
                                            alpha = 1f
                                            clip = false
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

                                        isAnchorPredictiveTopSheet && predictiveState != null -> {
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
                                .mochiCardExpandCoordinateRoot(layerCoordRootRef)
                                .then(
                                    if (isMochiTopSheet && activeMochiSource != null) {
                                        val src = activeMochiSource
                                        Modifier.drawWithContent {
                                            val frame = computeActiveMochiFrame(size, src)
                                            drawContent()
                                            drawMochiCardExpandOver(
                                                frame = frame,
                                                source = liveMochiSourceFor(src),
                                                registry = mochiCardRegistry,
                                                scratch = mochiOpenScratch,
                                            )
                                        }
                                    } else {
                                        Modifier
                                    },
                                ),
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
                                            val reveal = resolveAnchorRevealRect(
                                                anchor = liveAnchorFor(anchor),
                                                fullWidth = size.width,
                                                fullHeight = size.height,
                                                expandFraction = expand,
                                            )
                                            drawAnchorCoverBridge(painter, reveal, bridgeAlpha)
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
                        }

                        if (isUnderlyingSheet) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .graphicsLayer {
                                        alpha = when {
                                            layer.isInteractiveUnderlay ->
                                                computeInteractiveSlideUnderlayScrimAlpha(
                                                    slideBackState.currentDragFraction,
                                                )
                                            isAnchorPredictivePreview -> {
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
                                            isMochiPredictivePreview && mochiPredictiveState != null -> {
                                                computeActiveMochiPredictiveFrame(
                                                    size = size,
                                                    state = mochiPredictiveState,
                                                ).underScrimAlpha
                                            }
                                            isMochiCardMode && !reduceMotion && activeMochiSource != null -> {
                                                val dissolve = if (isInterruptibleMochiCollapse) {
                                                    readDissolveAlpha()
                                                } else {
                                                    1f
                                                }
                                                computeActiveMochiFrame(
                                                    size = size,
                                                    src = activeMochiSource,
                                                    dissolve = dissolve,
                                                ).underScrimAlpha
                                            }
                                            isMochiCardMode -> 0f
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
                            isInteractiveTopSheet ||
                            (isTopMovingSheet && (mode == NavTransitionMode.PUSH || mode == NavTransitionMode.POP))
                        ) {
                            Box(
                                modifier = Modifier
                                    .align(Alignment.CenterStart)
                                    .fillMaxHeight()
                                    .width(14.dp)
                                    .graphicsLayer {
                                        alpha = if (isInteractiveTopSheet) {
                                            computeInteractiveSlideEdgeShadowAlpha(
                                                slideBackState.currentDragFraction,
                                            )
                                        } else {
                                            (1f - readProgress()).coerceIn(0f, 1f)
                                        }
                                    }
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
                            drawRect(containerColor)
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
                                    val reveal = resolveAnchorRevealRect(
                                        anchor = liveAnchorFor(anchor),
                                        fullWidth = size.width,
                                        fullHeight = size.height,
                                        expandFraction = expand,
                                    )
                                    drawAnchorCoverBridge(painter, reveal, bridgeAlpha)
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
                }
            }

            // Visual-only collapsing overlay for Mochi wide-card expand (zIndex = 1f, zero
            // pointerInput): replays the single-record outgoing page texture while touches pass
            // straight through to Layer 0 from t = 0ms.
            if (isInterruptibleMochiCollapse && activeMochiSource != null) {
                val src = activeMochiSource
                MochiCardExpandClosingOverlay(
                    registry = mochiCardRegistry, closingLayer = closingAnchorLayer,
                    hasRecordedClosingLayer = { closingAnchorRecordState.hasRecorded },
                    readFrame = { size -> computeActiveMochiFrame(size, src, dissolve = readDissolveAlpha()) },
                    liveSourceProvider = { liveMochiSourceFor(src) },
                )
            }

            // Shared-element flight overlay (zIndex = 1.5f, zero pointerInput): flies playlist
            // 48dp -> 220dp cover and library row -> large/inline titles inside the hardware clip.
            if (isMochiCardMode && isTransitioning && !reduceMotion && activeMochiSource != null) {
                val src = activeMochiSource
                MochiCardExpandSharedFlightOverlay(
                    registry = mochiCardRegistry,
                    statusBarTopPx = statusBarTopPx,
                    readFrame = { size ->
                        computeActiveMochiFrame(size, src, dissolve = if (isInterruptibleMochiCollapse) readDissolveAlpha() else 1f)
                    },
                    liveSourceProvider = { liveMochiSourceFor(src) },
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
                        if (!isTransitioning || reduceMotion || albumZoomController == null) {
                            alpha = 0f
                            return@graphicsLayer
                        }
                        alpha = when {
                            isMochiCardMode -> {
                                val key = mochiCardRegistry?.activeTopChromeKey
                                if (key != null && mochiCardRegistry.shouldProxyTopChrome(key)) {
                                    mochiCardRegistry.currentTopChromeAlpha()
                                } else {
                                    0f
                                }
                            }
                            isAnchorMode -> {
                                val key = anchorRegistry?.activeTopChromeKey
                                if (key != null && anchorRegistry.shouldProxyTopChrome(key)) {
                                    AnchorCardTransitionSpec.anchorSourceTopChromeAlpha(
                                        readExpandFraction(),
                                    )
                                } else {
                                    0f
                                }
                            }
                            else -> 0f
                        }
                    }
                    .drawBehind {
                        if (!isTransitioning || reduceMotion || albumZoomController == null) {
                            return@drawBehind
                        }
                        val topChromeKey = when {
                            isMochiCardMode -> {
                                val key = mochiCardRegistry?.activeTopChromeKey
                                if (
                                    key != null &&
                                    mochiCardRegistry.shouldProxyTopChrome(key) &&
                                    mochiCardRegistry.currentTopChromeAlpha() > 0.001f
                                ) {
                                    key
                                } else {
                                    null
                                }
                            }
                            isAnchorMode -> {
                                val key = anchorRegistry?.activeTopChromeKey
                                if (
                                    key != null &&
                                    anchorRegistry.shouldProxyTopChrome(key) &&
                                    AnchorCardTransitionSpec.anchorSourceTopChromeAlpha(
                                        readExpandFraction(),
                                    ) > 0.001f
                                ) {
                                    key
                                } else {
                                    null
                                }
                            }
                            else -> null
                        } ?: return@drawBehind
                        val chromeState =
                            albumZoomController.resolveSourceTopChrome(topChromeKey)
                                ?: return@drawBehind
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
