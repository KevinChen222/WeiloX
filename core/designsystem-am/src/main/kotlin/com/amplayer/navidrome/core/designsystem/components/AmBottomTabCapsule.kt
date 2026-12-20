package com.amplayer.navidrome.core.designsystem.components

import android.os.Build
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorProducer
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import com.amplayer.navidrome.core.designsystem.mochi.PreviewChromeOccluderZone
import com.amplayer.navidrome.core.designsystem.mochi.previewChromeCapsuleOccluder
import com.amplayer.navidrome.core.designsystem.theme.AmShapes
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.LocalAmMotionConfig
import com.amplayer.navidrome.core.jelly.LocalJellyTimeScale
import com.amplayer.navidrome.core.liquidglass.components.liquidGlassSurface
import com.amplayer.navidrome.core.liquidglass.components.resolveLiquidGlassElevationShadow
import com.amplayer.navidrome.core.liquidglass.components.resolveLiquidGlassOuterContactStrokeColor
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.LiquidSlidingLensFrame
import com.amplayer.navidrome.core.liquidglass.optics.LiquidSlidingLensStyle
import com.amplayer.navidrome.core.liquidglass.optics.computeSlidingLensActiveWeight
import com.amplayer.navidrome.core.liquidglass.optics.computeSlidingLensRestingMaskAlpha
import com.amplayer.navidrome.core.liquidglass.optics.liquidSlidingLens
import com.amplayer.navidrome.core.liquidglass.tokens.LiquidGlassTier
import com.amplayer.navidrome.core.liquidglass.tokens.LocalLiquidGlassPalette
import com.amplayer.navidrome.core.liquidglass.tokens.ResolvedGlassEngine
import com.amplayer.navidrome.core.liquidglass.tokens.resolveGlassEngine
import com.amplayer.navidrome.core.liquidglass.tuning.BottomBarBlurDefaults
import com.amplayer.navidrome.core.liquidglass.tuning.LocalLiquidGlassTuning
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import ui.feice.mochi.anim.mochiReduceMotion
import ui.feice.mochi.effect.content.mochiBounce

@Composable
internal fun AmLiquidGlassPrimaryTabCapsule(
    selectedTab: AmTabDestination,
    onSelectTab: (AmTabDestination) -> Unit,
    blurEnabled: Boolean,
    glassTier: LiquidGlassTier,
    backdrop: LiquidBackdrop?,
    modifier: Modifier = Modifier,
    primaryTabs: ImmutableList<AmTabDestination> = AmTabDestination.DefaultPrimaryTabs,
    isMinimized: Boolean = false,
    expandedMaxWidthPx: Float = 0f,
    expandFraction: Float = if (isMinimized) 0f else 1f,
    onExpandFromMinimized: (() -> Unit)? = null,
    backdropDarkness: Float? = null,
    collapsedTabOverride: AmTabDestination? = null,
    isSearchCollapsedMode: Boolean = false,
    canSampleBackdrop: (() -> Boolean)? = null,
    expandFractionProvider: (() -> Float)? = null,
    backdropDarknessProvider: (() -> Float)? = null,
    useFastRoundRectProvider: (() -> Boolean)? = null,
) {
    val colors = AmTheme.colors
    val haptics = rememberAmHaptics()
    val motion = LocalAmMotionConfig.current
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val dynamicPalette = LocalLiquidGlassPalette.current
    val glassTuning = LocalLiquidGlassTuning.current
    val opticsTuning = glassTuning.optics
    val pressHighlightTuning = glassTuning.pressHighlight

    val resolvedPrimaryTabs = remember(primaryTabs) {
        if (primaryTabs.size >= 2) primaryTabs else AmTabDestination.DefaultPrimaryTabs
    }
    val itemMetrics = remember(resolvedPrimaryTabs.size) {
        resolveDockTabItemMetrics(resolvedPrimaryTabs.size)
    }
    val selectedPrimaryIndex = resolvedPrimaryTabs.indexOf(selectedTab)
    val collapsedTab = when {
        collapsedTabOverride != null &&
            collapsedTabOverride.isPrimaryTab &&
            collapsedTabOverride in resolvedPrimaryTabs -> collapsedTabOverride
        selectedTab.isPrimaryTab && selectedTab in resolvedPrimaryTabs -> selectedTab
        else -> resolvedPrimaryTabs.firstOrNull() ?: AmTabDestination.LISTEN_NOW
    }
    val collapsedSelected = selectedTab == collapsedTab
    val initialProgress = if (selectedPrimaryIndex >= 0) selectedPrimaryIndex.toFloat() else 0f

    val jellyTimeScale = LocalJellyTimeScale.current
    val reduceMotion = mochiReduceMotion()
    val dualSpring = remember { AmTabDualSpringState(initialProgress) }
    val dualSpringWake = remember { Channel<Unit>(Channel.CONFLATED) }
    var dualSpringTarget by remember { mutableFloatStateOf(initialProgress) }
    var liveHeadPos by remember { mutableFloatStateOf(initialProgress) }
    var liveTailPos by remember { mutableFloatStateOf(initialProgress) }
    var liveLensVelocity by remember { mutableFloatStateOf(0f) }

    val lensAlpha = remember { Animatable(if (selectedPrimaryIndex >= 0) 1f else 0f) }
    val pressProgress = remember { Animatable(0f) }
    // Drives active liquid-glass lens engagement across press-down, short-tap bloom, and drag
    // scrubbing on the expanded dock while staying 0f at rest and on collapsed-circle taps.
    val lensEngageProgress = remember { Animatable(0f) }
    val dragVelocityAnim = remember { Animatable(0f) }
    val containerDragOffsetPx = remember { Animatable(0f) }
    val containerDragOffsetYPx = remember { Animatable(0f) }

    var isPointerActive by remember { mutableStateOf(false) }
    var isLensSessionActive by remember { mutableStateOf(false) }
    var isActivelyDragging by remember { mutableStateOf(false) }
    var activeDragProgress by remember { mutableFloatStateOf(initialProgress) }
    var activeContainerDragDxPx by remember { mutableFloatStateOf(0f) }
    var activeContainerDragDyPx by remember { mutableFloatStateOf(0f) }
    var dragPreviewIndex by remember { mutableIntStateOf(-1) }
    var dragVelocityTabsPerSec by remember { mutableFloatStateOf(0f) }
    var fingerPointerX by remember { mutableFloatStateOf(0f) }
    var fingerPointerY by remember { mutableFloatStateOf(0f) }

    val currentOnSelectTab by rememberUpdatedState(onSelectTab)
    val currentSelectedTab by rememberUpdatedState(selectedTab)
    val currentSelectedPrimaryIndex by rememberUpdatedState(selectedPrimaryIndex)
    val currentMotion by rememberUpdatedState(motion)
    val currentJellyTimeScale by rememberUpdatedState(jellyTimeScale)
    val currentReduceMotion by rememberUpdatedState(reduceMotion)
    val currentIsMinimized by rememberUpdatedState(isMinimized)
    val currentExpandedWidthPx by rememberUpdatedState(expandedMaxWidthPx)
    val currentOnExpandFromMinimized by rememberUpdatedState(onExpandFromMinimized)
    val currentCollapsedTab by rememberUpdatedState(collapsedTab)
    val currentIsSearchCollapsedMode by rememberUpdatedState(isSearchCollapsedMode)

    // Dual-spring leading/trailing indicator loop (Mochi TabBarState):
    // parks on wakeChannel at rest for 0 idle frame callbacks and 0 CPU overhead.
    LaunchedEffect(dualSpring) {
        var lastNanos = 0L
        while (true) {
            val target = dualSpringTarget
            val held = isActivelyDragging
            if (currentReduceMotion) {
                if (liveHeadPos != target || liveTailPos != target || liveLensVelocity != 0f) {
                    dualSpring.snapTo(target)
                    liveHeadPos = target
                    liveTailPos = target
                    liveLensVelocity = 0f
                }
                lastNanos = 0L
                dualSpringWake.receive()
                continue
            }
            if (!held && dualSpring.isAtRest(target)) {
                dualSpring.snapTo(target)
                liveHeadPos = target
                liveTailPos = target
                liveLensVelocity = 0f
                lastNanos = 0L
                dualSpringWake.receive()
                continue
            }
            val now = withFrameNanos { it }
            val dt = if (lastNanos == 0L) 1f / 120f else ((now - lastNanos) / 1e9f).coerceIn(0f, 0.05f)
            lastNanos = now
            val effectiveTimeScale = (currentMotion.slowMotionFactor * currentJellyTimeScale)
                .coerceIn(0.05f, 2.0f)
            val snap = dualSpring.step(
                target = dualSpringTarget,
                dtSeconds = dt,
                held = isActivelyDragging,
                timeScale = effectiveTimeScale,
                reduceMotion = currentReduceMotion,
            )
            liveHeadPos = snap.pos
            liveTailPos = snap.tail
            liveLensVelocity = snap.velocity
        }
    }

    var syncedPrimaryTabs by remember { mutableStateOf(resolvedPrimaryTabs) }
    var syncedSelectedTab by remember { mutableStateOf(selectedTab) }

    // Synchronize external tab & tab-list changes with Mochi TabBarState dual-spring glide.
    // Normal tab switches (same tab list) never snap on spring overshoot past maxIndex so tapping
    // the last tab and then an earlier tab always glides smoothly across the capsule.
    LaunchedEffect(selectedTab, selectedPrimaryIndex, resolvedPrimaryTabs, isPointerActive, motion, reduceMotion) {
        if (!isPointerActive) {
            val snapTarget = resolveTabBarListChangeSnapTarget(
                previousTabs = syncedPrimaryTabs,
                currentTabs = resolvedPrimaryTabs,
                previousSelectedTab = syncedSelectedTab,
                currentSelectedTab = selectedTab,
                selectedPrimaryIndex = selectedPrimaryIndex,
                liveHeadPos = liveHeadPos,
                liveTailPos = liveTailPos,
            )
            syncedPrimaryTabs = resolvedPrimaryTabs
            syncedSelectedTab = selectedTab
            if (snapTarget != null) {
                dualSpring.snapTo(snapTarget)
                liveHeadPos = snapTarget
                liveTailPos = snapTarget
                liveLensVelocity = 0f
                dualSpringTarget = snapTarget
            }
            if (selectedPrimaryIndex >= 0) {
                dualSpringTarget = selectedPrimaryIndex.toFloat()
                dualSpringWake.trySend(Unit)
                launch {
                    lensAlpha.animateTo(
                        targetValue = 1f,
                        animationSpec = motion.softFadeSpring(),
                    )
                }
            } else {
                launch {
                    lensAlpha.animateTo(
                        targetValue = 0f,
                        animationSpec = motion.softFadeSpring(),
                    )
                }
            }
        }
    }

    val capsuleHorizontalPadding = DOCK_ACTIVE_PILL_HORIZONTAL_INSET_DP.dp
    val capsuleVerticalPadding = DOCK_ACTIVE_PILL_VERTICAL_INSET_DP.dp
    val capsuleHorizontalPaddingPx = with(density) { capsuleHorizontalPadding.toPx() }
    val capsuleVerticalPaddingPx = with(density) { capsuleVerticalPadding.toPx() }
    val dragSlopPx = with(density) { 6.dp.toPx() }
    val slideExpandThresholdPx = with(density) { SLIDE_TO_EXPAND_THRESHOLD_DP.dp.toPx() }
    val holdCancelVerticalPx = with(density) { 18.dp.toPx() }
    val highlightedIndex = if (dragPreviewIndex >= 0) dragPreviewIndex else selectedPrimaryIndex
    val liveLensEngine = resolveGlassEngine(
        tier = glassTier,
        sdkInt = Build.VERSION.SDK_INT,
        blurEnabled = blurEnabled,
        hasBackdrop = backdrop != null,
    )
    val effectiveBackdropDarkness = backdropDarkness?.coerceIn(0f, 1f) ?: if (colors.isDark) 1f else 0f
    val currentExpandFractionProvider by rememberUpdatedState(expandFractionProvider)
    val currentBackdropDarknessProvider by rememberUpdatedState(backdropDarknessProvider)
    val readExpandFraction: () -> Float = remember(expandFraction) {
        { currentExpandFractionProvider?.invoke() ?: expandFraction }
    }
    val readBackdropDarkness: () -> Float? = remember(backdropDarkness) {
        { currentBackdropDarknessProvider?.invoke() ?: backdropDarkness }
    }
    val readEffectiveBackdropDarkness: () -> Float = remember(colors.isDark, effectiveBackdropDarkness) {
        {
            val raw = currentBackdropDarknessProvider?.invoke() ?: backdropDarkness
            raw?.coerceIn(0f, 1f) ?: if (colors.isDark) 1f else 0f
        }
    }
    // Interpolate directly from the single unified animated backdropDarkness so capsule fill,
    // resting mask/border, and bottom edge gradient scrim transition in 100% visual lockstep.
    val dockTint = resolveDockGlassTint(
        colors = colors,
        engine = liveLensEngine,
        isMiniPlayer = false,
        palette = dynamicPalette,
        backdropDarkness = backdropDarkness,
        glassTier = glassTier,
    )
    val dockOptics = opticsTuning.dockCapsule
    val showLensLayer by remember(readExpandFraction) {
        derivedStateOf { computeTabCapsuleMorphAlphas(readExpandFraction()).lensVisibilityAlpha > 0.001f }
    }
    val showCollapsedIconLayer by remember(readExpandFraction) {
        derivedStateOf { computeTabCapsuleMorphAlphas(readExpandFraction()).collapsedIconAlpha > 0.001f }
    }
    val showExpandedTabsLayer by remember(readExpandFraction) {
        derivedStateOf { computeTabCapsuleMorphAlphas(readExpandFraction()).expandedTabsAlpha > 0.001f }
    }
    val isCollapsedSemanticsActive by remember(readExpandFraction) {
        derivedStateOf { readExpandFraction() <= 0.55f }
    }
    val readForeground = rememberDockAdaptiveForeground(readBackdropDarkness)
    var measuredCapsuleWidthPx by remember { mutableFloatStateOf(expandedMaxWidthPx) }

    // Plain Box (eliminating BoxWithConstraints Subcomposition overhead per MochiTabBar) so
    // Mochi-style placedAt layout-phase width morphing runs at 120Hz with zero recomposition
    // and strictly 1:1 undistorted icon/label/capsule rendering.
    Box(
        modifier = modifier
            .previewChromeCapsuleOccluder(
                zone = PreviewChromeOccluderZone.BOTTOM_CAPSULE,
                alphaProvider = { if (canSampleBackdrop?.invoke() == false) 0f else 1f },
            )
            .onSizeChanged { measuredCapsuleWidthPx = it.width.toFloat() }
            .systemGestureExclusion()
            // Keep keys strictly invariant across minimize <-> expand so the same pointer stream
            // stays alive seamlessly from hold/right-slide expansion into live lens scrubbing.
            .pointerInput(
                resolvedPrimaryTabs,
                capsuleHorizontalPaddingPx,
                dragSlopPx,
                slideExpandThresholdPx,
                holdCancelVerticalPx,
            ) {
                var pressAnimJob: Job? = null
                var lensEngageJob: Job? = null
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val startedSearchCollapsed = currentIsSearchCollapsedMode
                    val startedMinimized = currentIsMinimized && !startedSearchCollapsed
                    val engageLensOnDown = shouldEngageDockLensOnPointerDown(
                        startedMinimized = startedMinimized,
                        startedSearchCollapsed = startedSearchCollapsed,
                    )
                    val initialWidthPx = if (startedMinimized && currentExpandedWidthPx > 1f) {
                        currentExpandedWidthPx
                    } else {
                        size.width.toFloat().coerceAtLeast(1f)
                    }
                    val downProgress = AmTabLensMath.computeRubberBandDragProgress(
                        pointerX = down.position.x,
                        containerWidthPx = initialWidthPx,
                        tabCount = resolvedPrimaryTabs.size,
                        horizontalPaddingPx = capsuleHorizontalPaddingPx,
                    )
                    val downIndex = AmTabLensMath.resolveTargetIndex(downProgress, resolvedPrimaryTabs.size)

                    var hasDragged = false
                    var hasPulledContainer = false
                    var expandedDuringThisGesture = false
                    var holdCancelledByVerticalDrag = false
                    var lastPreviewIndex = if (currentSelectedPrimaryIndex >= 0) {
                        currentSelectedPrimaryIndex
                    } else {
                        downIndex
                    }
                    var lastProgress = if (currentSelectedPrimaryIndex >= 0) {
                        liveHeadPos
                    } else {
                        downIndex.toFloat()
                    }
                    var lastReleaseX = down.position.x
                    var lastDragDxPx = 0f
                    var lastDragDyPx = 0f
                    var lastTimeMs = down.uptimeMillis
                    var releasedCleanly = false
                    val gestureStartNanos = System.nanoTime()

                    fun resolveScrubWidthPx(): Float =
                        if (startedMinimized && currentExpandedWidthPx > 1f) {
                            currentExpandedWidthPx
                        } else {
                            size.width.toFloat().coerceAtLeast(1f)
                        }

                    fun triggerExpandIntoLiveScrub(pointerX: Float, eventTimeMs: Long) {
                        if (expandedDuringThisGesture) return
                        expandedDuringThisGesture = true
                        hasDragged = true
                        hasPulledContainer = true
                        isLensSessionActive = true
                        isActivelyDragging = true
                        haptics.tick()
                        currentOnExpandFromMinimized?.invoke()

                        val liveProgress = AmTabLensMath.computeRubberBandDragProgress(
                            pointerX = pointerX,
                            containerWidthPx = resolveScrubWidthPx(),
                            tabCount = resolvedPrimaryTabs.size,
                            horizontalPaddingPx = capsuleHorizontalPaddingPx,
                        )
                        lastProgress = liveProgress
                        activeDragProgress = liveProgress
                        dualSpring.snapTo(liveProgress)
                        liveHeadPos = liveProgress
                        liveTailPos = liveProgress
                        dualSpringTarget = liveProgress
                        dualSpringWake.trySend(Unit)
                        lastTimeMs = eventTimeMs
                        val previewIdx = AmTabLensMath.resolveTargetIndex(liveProgress, resolvedPrimaryTabs.size)
                        dragPreviewIndex = previewIdx
                        lastPreviewIndex = previewIdx
                        scope.launch {
                            lensAlpha.animateTo(1f, currentMotion.softFadeSpring())
                        }
                        lensEngageJob?.cancel()
                        lensEngageJob = scope.launch {
                            lensEngageProgress.animateTo(
                                targetValue = 1f,
                                animationSpec = spring(
                                    dampingRatio = DOCK_LENS_ENGAGE_ATTACK_DAMPING,
                                    stiffness = currentMotion.effectiveStiffness(DOCK_LENS_ENGAGE_ATTACK_STIFFNESS),
                                ),
                            )
                        }
                    }

                    isPointerActive = true
                    isLensSessionActive = engageLensOnDown
                    isActivelyDragging = false
                    activeDragProgress = lastProgress
                    activeContainerDragDxPx = 0f
                    activeContainerDragDyPx = 0f
                    dragVelocityTabsPerSec = 0f
                    fingerPointerX = down.position.x
                    fingerPointerY = down.position.y
                    if (!startedMinimized && !startedSearchCollapsed && currentSelectedPrimaryIndex < 0) {
                        dragPreviewIndex = downIndex
                        dualSpring.snapTo(downIndex.toFloat())
                        liveHeadPos = downIndex.toFloat()
                        liveTailPos = downIndex.toFloat()
                        dualSpringTarget = downIndex.toFloat()
                        scope.launch {
                            lensAlpha.animateTo(1f, currentMotion.softFadeSpring())
                        }
                    }
                    pressAnimJob?.cancel()
                    lensEngageJob?.cancel()
                    scope.launch {
                        if (containerDragOffsetPx.value != 0f) {
                            launch {
                                containerDragOffsetPx.animateTo(
                                    targetValue = 0f,
                                    animationSpec = spring(
                                        dampingRatio = 0.72f,
                                        stiffness = currentMotion.effectiveStiffness(360f),
                                    ),
                                )
                            }
                        }
                        if (containerDragOffsetYPx.value != 0f) {
                            launch {
                                containerDragOffsetYPx.animateTo(
                                    targetValue = 0f,
                                    animationSpec = spring(
                                        dampingRatio = 0.72f,
                                        stiffness = currentMotion.effectiveStiffness(360f),
                                    ),
                                )
                            }
                        }
                    }
                    pressAnimJob = scope.launch {
                        pressProgress.animateTo(
                            targetValue = 1f,
                            animationSpec = spring(
                                dampingRatio = 0.54f,
                                stiffness = currentMotion.effectiveStiffness(320f),
                            ),
                        )
                    }
                    if (engageLensOnDown) {
                        lensEngageJob = scope.launch {
                            lensEngageProgress.animateTo(
                                targetValue = 1f,
                                animationSpec = spring(
                                    dampingRatio = DOCK_LENS_ENGAGE_ATTACK_DAMPING,
                                    stiffness = currentMotion.effectiveStiffness(DOCK_LENS_ENGAGE_ATTACK_STIFFNESS),
                                ),
                            )
                        }
                    }

                    val pointerId = down.id
                    while (true) {
                        val event = if (startedMinimized && !expandedDuringThisGesture && !holdCancelledByVerticalDrag) {
                            val elapsedMs = (System.nanoTime() - gestureStartNanos) / 1_000_000L
                            val remainingMs = HOLD_TO_EXPAND_DELAY_MS - elapsedMs
                            if (remainingMs <= 0L) {
                                triggerExpandIntoLiveScrub(
                                    pointerX = lastReleaseX,
                                    eventTimeMs = lastTimeMs + elapsedMs.coerceAtLeast(1L),
                                )
                                awaitPointerEvent()
                            } else {
                                val timedEvent = withTimeoutOrNull(remainingMs) {
                                    awaitPointerEvent()
                                }
                                if (timedEvent == null) {
                                    triggerExpandIntoLiveScrub(
                                        pointerX = lastReleaseX,
                                        eventTimeMs = lastTimeMs + HOLD_TO_EXPAND_DELAY_MS,
                                    )
                                    continue
                                }
                                timedEvent
                            }
                        } else {
                            awaitPointerEvent()
                        }

                        val change = event.changes.firstOrNull { it.id == pointerId } ?: break
                        lastReleaseX = change.position.x
                        fingerPointerX = change.position.x
                        fingerPointerY = change.position.y
                        if (change.changedToUpIgnoreConsumed() || !change.pressed) {
                            if (hasDragged || hasPulledContainer || expandedDuringThisGesture) {
                                change.consume()
                            }
                            releasedCleanly = true
                            break
                        }

                        val rawDragDx = change.position.x - down.position.x
                        val rawDragDy = change.position.y - down.position.y
                        lastDragDxPx = rawDragDx
                        lastDragDyPx = rawDragDy
                        activeContainerDragDxPx = rawDragDx
                        activeContainerDragDyPx = rawDragDy

                        if (startedSearchCollapsed) {
                            val distFromDown = hypot(rawDragDx.toDouble(), rawDragDy.toDouble()).toFloat()
                            if (!hasPulledContainer && distFromDown >= dragSlopPx) {
                                hasPulledContainer = true
                            }
                            if (hasPulledContainer) {
                                change.consume()
                            }
                            continue
                        } else if (startedMinimized && !expandedDuringThisGesture) {
                            if (shouldTriggerMinimizedSlideExpand(rawDragDx, rawDragDy, slideExpandThresholdPx)) {
                                change.consume()
                                triggerExpandIntoLiveScrub(
                                    pointerX = change.position.x,
                                    eventTimeMs = change.uptimeMillis,
                                )
                            } else if (shouldCancelMinimizedHold(rawDragDx, rawDragDy, holdCancelVerticalPx)) {
                                holdCancelledByVerticalDrag = true
                            }
                            if (!expandedDuringThisGesture) {
                                val distFromDown = hypot(rawDragDx.toDouble(), rawDragDy.toDouble()).toFloat()
                                if (!hasPulledContainer && distFromDown >= dragSlopPx) {
                                    hasPulledContainer = true
                                }
                                if (hasPulledContainer) {
                                    change.consume()
                                }
                                continue
                            }
                        } else {
                            val distFromDown = hypot(rawDragDx.toDouble(), rawDragDy.toDouble()).toFloat()
                            if (!hasPulledContainer && distFromDown >= dragSlopPx) {
                                hasPulledContainer = true
                            }
                            val dxFromDown = abs(rawDragDx)
                            if (!hasDragged && dxFromDown >= dragSlopPx) {
                                hasDragged = true
                                isLensSessionActive = true
                                isActivelyDragging = true
                                if (lensEngageJob?.isActive != true && lensEngageProgress.value < 0.99f) {
                                    lensEngageJob = scope.launch {
                                        lensEngageProgress.animateTo(
                                            targetValue = 1f,
                                            animationSpec = spring(
                                                dampingRatio = DOCK_LENS_ENGAGE_ATTACK_DAMPING,
                                                stiffness = currentMotion.effectiveStiffness(DOCK_LENS_ENGAGE_ATTACK_STIFFNESS),
                                            ),
                                        )
                                    }
                                }
                            }

                            if (hasPulledContainer) {
                                change.consume()
                            }
                        }

                        if (hasDragged) {
                            val nextProgress = AmTabLensMath.computeRubberBandDragProgress(
                                pointerX = change.position.x,
                                containerWidthPx = resolveScrubWidthPx(),
                                tabCount = resolvedPrimaryTabs.size,
                                horizontalPaddingPx = capsuleHorizontalPaddingPx,
                            )
                            val dtSec = ((change.uptimeMillis - lastTimeMs).coerceAtLeast(1L)) / 1000f
                            val instVel = ((nextProgress - lastProgress) / dtSec).coerceIn(-12f, 12f)
                            dragVelocityTabsPerSec = lerp(dragVelocityTabsPerSec, instVel, 0.35f)
                            scope.launch {
                                dragVelocityAnim.snapTo(dragVelocityTabsPerSec)
                                dragVelocityAnim.animateTo(
                                    targetValue = 0f,
                                    animationSpec = spring(
                                        dampingRatio = 0.85f,
                                        stiffness = currentMotion.effectiveStiffness(180f),
                                    ),
                                )
                            }
                            lastProgress = nextProgress
                            activeDragProgress = nextProgress
                            dualSpringTarget = nextProgress
                            dualSpringWake.trySend(Unit)
                            lastTimeMs = change.uptimeMillis

                            val previewIdx = AmTabLensMath.resolveTargetIndex(nextProgress, resolvedPrimaryTabs.size)
                            dragPreviewIndex = previewIdx
                            if (previewIdx != lastPreviewIndex) {
                                lastPreviewIndex = previewIdx
                                haptics.tick()
                            }
                        }
                    }

                    // Resolve synchronously from lastProgress so release never races with async snapTo
                    val releaseProgress = if (hasDragged) {
                        lastProgress
                    } else {
                        AmTabLensMath.computeRubberBandDragProgress(
                            pointerX = lastReleaseX,
                            containerWidthPx = resolveScrubWidthPx(),
                            tabCount = resolvedPrimaryTabs.size,
                            horizontalPaddingPx = capsuleHorizontalPaddingPx,
                        )
                    }
                    val finalIndex = AmTabLensMath.resolveTargetIndex(releaseProgress, resolvedPrimaryTabs.size)

                    isPointerActive = false
                    isLensSessionActive = false
                    isActivelyDragging = false
                    activeContainerDragDxPx = 0f
                    activeContainerDragDyPx = 0f
                    dragPreviewIndex = -1
                    dragVelocityTabsPerSec = 0f

                    val reboundSpring = spring<Float>(
                        dampingRatio = 0.58f,
                        stiffness = currentMotion.effectiveStiffness(260f),
                    )
                    // Critically damped release ensures pressProgress & lensEngageProgress settle
                    // monotonically 1f -> 0f with zero negative undershoot and zero rebound flash.
                    val pressReleaseSpring = spring<Float>(
                        dampingRatio = DOCK_PRESS_RELEASE_DAMPING,
                        stiffness = currentMotion.effectiveStiffness(DOCK_PRESS_RELEASE_STIFFNESS),
                    )
                    val shouldPulseTap = shouldPulseDockTapLens(
                        releasedCleanly = releasedCleanly,
                        hasDragged = hasDragged,
                        startedMinimized = startedMinimized,
                        startedSearchCollapsed = startedSearchCollapsed,
                        currentEngageProgress = lensEngageProgress.value,
                    )
                    val pulseDurationMs = computeDockTapPulseDurationMs(currentMotion.slowMotionFactor)
                    pressAnimJob?.cancel()
                    lensEngageJob?.cancel()
                    pressAnimJob = scope.launch {
                        if (shouldPulseTap && pressProgress.value < DOCK_TAP_LENS_PULSE_THRESHOLD) {
                            pressProgress.animateTo(
                                targetValue = DOCK_TAP_LENS_PULSE_PEAK,
                                animationSpec = tween(durationMillis = pulseDurationMs),
                            )
                        }
                        pressProgress.animateTo(
                            targetValue = 0f,
                            animationSpec = pressReleaseSpring,
                        )
                    }
                    if (shouldPulseTap || lensEngageProgress.value > 0.0001f) {
                        lensEngageJob = scope.launch {
                            if (shouldPulseTap) {
                                lensEngageProgress.animateTo(
                                    targetValue = DOCK_TAP_LENS_PULSE_PEAK,
                                    animationSpec = tween(durationMillis = pulseDurationMs),
                                )
                            }
                            lensEngageProgress.animateTo(
                                targetValue = 0f,
                                animationSpec = pressReleaseSpring,
                            )
                        }
                    }
                    scope.launch {
                        launch {
                            dragVelocityAnim.animateTo(0f, currentMotion.tabLensSpring())
                        }
                        launch {
                            if (abs(lastDragDxPx) > 0.5f) {
                                containerDragOffsetPx.snapTo(lastDragDxPx)
                            }
                            containerDragOffsetPx.animateTo(
                                targetValue = 0f,
                                animationSpec = reboundSpring,
                            )
                        }
                        launch {
                            if (abs(lastDragDyPx) > 0.5f) {
                                containerDragOffsetYPx.snapTo(lastDragDyPx)
                            }
                            containerDragOffsetYPx.animateTo(
                                targetValue = 0f,
                                animationSpec = reboundSpring,
                            )
                        }
                    }

                    if (releasedCleanly) {
                        if (startedSearchCollapsed) {
                            val targetTab = currentCollapsedTab
                            val targetIdx = resolvedPrimaryTabs.indexOf(targetTab).coerceAtLeast(0)
                            haptics.tick()
                            currentOnSelectTab(targetTab)
                            dualSpring.snapTo(targetIdx.toFloat())
                            liveHeadPos = targetIdx.toFloat()
                            liveTailPos = targetIdx.toFloat()
                            dualSpringTarget = targetIdx.toFloat()
                            scope.launch {
                                lensAlpha.animateTo(1f, currentMotion.softFadeSpring())
                            }
                        } else if (startedMinimized && !expandedDuringThisGesture) {
                            if (!holdCancelledByVerticalDrag) {
                                haptics.tick()
                                currentOnExpandFromMinimized?.invoke()
                                val targetTab = currentCollapsedTab
                                val collapsedIdx = resolvedPrimaryTabs.indexOf(targetTab).coerceAtLeast(0)
                                if (
                                    shouldDispatchPrimaryTabSelection(
                                        targetTab = targetTab,
                                        selectedTab = currentSelectedTab,
                                        startedMinimized = true,
                                        startedSearchCollapsed = false,
                                        hasExpandFromMinimizedCallback = currentOnExpandFromMinimized != null,
                                    )
                                ) {
                                    currentOnSelectTab(targetTab)
                                }
                                dualSpringTarget = collapsedIdx.toFloat()
                                dualSpringWake.trySend(Unit)
                                scope.launch {
                                    lensAlpha.animateTo(1f, currentMotion.softFadeSpring())
                                }
                            }
                        } else {
                            if (!hasDragged) {
                                haptics.tick()
                            }
                            val targetTab = resolvedPrimaryTabs[finalIndex]
                            if (
                                shouldDispatchPrimaryTabSelection(
                                    targetTab = targetTab,
                                    selectedTab = currentSelectedTab,
                                    startedMinimized = startedMinimized,
                                    startedSearchCollapsed = false,
                                    hasExpandFromMinimizedCallback = currentOnExpandFromMinimized != null,
                                )
                            ) {
                                currentOnSelectTab(targetTab)
                            }
                            dualSpringTarget = finalIndex.toFloat()
                            dualSpringWake.trySend(Unit)
                            scope.launch {
                                lensAlpha.animateTo(1f, currentMotion.softFadeSpring())
                            }
                        }
                    } else {
                        val restoreIdx = currentSelectedPrimaryIndex
                        if (restoreIdx >= 0) {
                            dualSpringTarget = restoreIdx.toFloat()
                            dualSpringWake.trySend(Unit)
                        } else {
                            scope.launch {
                                lensAlpha.animateTo(0f, currentMotion.softFadeSpring())
                            }
                        }
                    }
                }
            },
    ) {
        val resolvedExpandedWidthPx = if (expandedMaxWidthPx > 1f) {
            expandedMaxWidthPx
        } else {
            measuredCapsuleWidthPx.coerceAtLeast(1f)
        }
        val innerWidthDp = with(density) {
            (resolvedExpandedWidthPx - capsuleHorizontalPaddingPx * 2f).coerceAtLeast(1f).toDp()
        }
        val slotWidthDp = innerWidthDp / resolvedPrimaryTabs.size
        val slotWidthPx = with(density) { slotWidthDp.toPx() }.coerceAtLeast(1f)
        // Subtle Mochi TabBarState track follow capped strictly at <= 4dp x 2dp
        val maxContainerPullXPx = with(density) { AmTabLensMath.TAB_TRACK_MAX_FOLLOW_X_DP.dp.toPx() }
        val maxContainerPullYPx = with(density) { AmTabLensMath.TAB_TRACK_MAX_FOLLOW_Y_DP.dp.toPx() }
        val isTabMotionActive by remember {
            derivedStateOf {
                !reduceMotion && (
                    isPointerActive ||
                        isActivelyDragging ||
                        abs(liveHeadPos - liveTailPos) > 0.002f ||
                        abs(liveLensVelocity) > 0.01f
                    )
            }
        }

        // Separate background glass capsule so the magnified Liquid Glass Lens Indicator can
        // swell and overflow past the top/bottom capsule borders unclipped, while the outer
        // capsule subtly swells (1.045x) and follows the finger within <= 4dp x 2dp.
        Box(
            modifier = Modifier
                .matchParentSize()
                .graphicsLayer {
                    val dragDxPx = if (isPointerActive) activeContainerDragDxPx else containerDragOffsetPx.value
                    val dragDyPx = if (isPointerActive) activeContainerDragDyPx else containerDragOffsetYPx.value
                    val follow = AmTabLensMath.computeSubtleTrackFollow(
                        dragDxPx = dragDxPx,
                        dragDyPx = dragDyPx,
                        containerWidthPx = size.width,
                        containerHeightPx = size.height,
                        maxFollowXPx = maxContainerPullXPx,
                        maxFollowYPx = maxContainerPullYPx,
                    )
                    val coupling = AmTabLensMath.computeContainerCoupling(
                        dragDeltaPx = dragDxPx,
                        containerWidthPx = size.width,
                        pressFraction = if (reduceMotion) 0f else pressProgress.value,
                        maxTranslationXPx = maxContainerPullXPx,
                        pressScale = DOCK_CONTAINER_PRESS_SCALE,
                        dragDyPx = dragDyPx,
                        containerHeightPx = size.height,
                        maxTranslationYPx = maxContainerPullYPx,
                    )
                    translationX = if (reduceMotion) 0f else follow.x
                    translationY = if (reduceMotion) 0f else follow.y
                    scaleX = coupling.scaleX
                    scaleY = coupling.scaleY
                }
                .liquidGlassSurface(
                    shape = AmShapes.Pill,
                    blurRadius = dockOptics.blurRadius,
                    tintColor = dockTint,
                    borderColor = colors.glassBorderHighlight,
                    blurEnabled = blurEnabled,
                    showBorder = true,
                    glassTier = glassTier,
                    backdrop = backdrop,
                    refractionHeight = dockOptics.refractionHeight,
                    refractionAmount = dockOptics.refractionAmount,
                    canSampleBackdrop = canSampleBackdrop,
                    elevationShadow = {
                        resolveLiquidGlassElevationShadow(
                            isDarkSurface = colors.isDark,
                            backdropDarkness = readBackdropDarkness(),
                        )
                    },
                    outerContactStrokeColor = resolveLiquidGlassOuterContactStrokeColor(
                        isDarkSurface = colors.isDark,
                        backdropDarkness = backdropDarkness,
                    ),
                    tintColorProvider = if (backdropDarknessProvider != null) {
                        {
                            resolveDockGlassTint(
                                colors = colors,
                                engine = liveLensEngine,
                                isMiniPlayer = false,
                                palette = dynamicPalette,
                                backdropDarkness = readBackdropDarkness(),
                                glassTier = glassTier,
                            )
                        }
                    } else {
                        null
                    },
                    outerContactStrokeColorProvider = if (backdropDarknessProvider != null) {
                        {
                            resolveLiquidGlassOuterContactStrokeColor(
                                isDarkSurface = colors.isDark,
                                backdropDarkness = readBackdropDarkness(),
                            )
                        }
                    } else {
                        null
                    },
                    useFastRoundRect = useFastRoundRectProvider,
                    faceDarkFraction = effectiveBackdropDarkness,
                    faceDarkFractionProvider = readEffectiveBackdropDarkness,
                )
                .clip(AmShapes.Pill)
                .drawWithContent {
                    drawContent()
                    val pressLift = pressProgress.value.coerceIn(0f, 1f)
                    if (pressLift > 0.002f) {
                        val liftAlpha = (if (colors.isDark) 0.055f else 0.04f) * pressLift
                        drawRect(color = Color.White.copy(alpha = liftAlpha))
                    }
                },
        )

        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    if (!reduceMotion) {
                        val dragDxPx = if (isPointerActive) activeContainerDragDxPx else containerDragOffsetPx.value
                        val dragDyPx = if (isPointerActive) activeContainerDragDyPx else containerDragOffsetYPx.value
                        val follow = AmTabLensMath.computeSubtleTrackFollow(
                            dragDxPx = dragDxPx,
                            dragDyPx = dragDyPx,
                            containerWidthPx = size.width,
                            containerHeightPx = size.height,
                            maxFollowXPx = maxContainerPullXPx,
                            maxFollowYPx = maxContainerPullYPx,
                        )
                        translationX = follow.x * 0.45f
                        translationY = follow.y * 0.45f
                    }
                }
                .padding(horizontal = capsuleHorizontalPadding, vertical = capsuleVerticalPadding),
        ) {
            fun activeLiquidIntensity(
                velocityTabsPerSec: Float,
                currentProgress: Float,
            ): Float {
                val engage = lensEngageProgress.value.coerceIn(0f, 1f)
                val targetIndex = if (dragPreviewIndex >= 0) {
                    dragPreviewIndex
                } else {
                    selectedPrimaryIndex.coerceAtLeast(0)
                }
                return computeDockLensOpticalIntensity(
                    pressProgress = engage,
                    velocityTabsPerSec = velocityTabsPerSec,
                    distanceToTarget = abs(currentProgress - targetIndex.toFloat()),
                    isPointerActive = isLensSessionActive,
                )
            }

            val restingTabFill = remember(colors.isDark, effectiveBackdropDarkness) {
                resolveTabLensSurfaceTokens(
                    isDark = colors.isDark,
                    liquidIntensity = 0f,
                    backdropDarkness = effectiveBackdropDarkness,
                )
            }
            val useExternalRestingMask = opticsTuning.gateDockRestingLens
            val tabLensStyle = remember(opticsTuning.gateDockRestingLens, useExternalRestingMask, restingTabFill) {
                LiquidSlidingLensStyle.TabBarDefault.copy(
                    gateRestingLens = opticsTuning.gateDockRestingLens,
                    externalRestingMask = useExternalRestingMask,
                    restingFillColor = restingTabFill.fillColor.copy(alpha = restingTabFill.liveFillAlpha),
                    restingBorderColor = restingTabFill.restingBorderColor,
                )
            }

            // Single continuous refractive Liquid Glass Lens Indicator (zero per-frame recompositions)
            val lensModifier = Modifier
                .width(slotWidthDp)
                .fillMaxHeight()
                .liquidSlidingLens(
                    shape = AmShapes.Pill,
                    style = tabLensStyle,
                    isDarkSurface = colors.isDark,
                    backdrop = if (blurEnabled) backdrop else null,
                    glassTier = glassTier,
                    frameProvider = {
                        val activeVel = if (isActivelyDragging) dragVelocityAnim.value else liveLensVelocity
                        val currentProgress = liveHeadPos
                        val liquid = activeLiquidIntensity(activeVel, currentProgress)
                        val deformation = AmTabLensMath.computeLiquidDeformation(
                            velocityTabsPerSec = activeVel,
                            pressFraction = max(lensEngageProgress.value.coerceIn(0f, 1.18f), liquid * 0.78f),
                            maxStretch = 0.08f,
                            pressScale = itemMetrics.lensPressScaleX,
                            pressScaleY = 1.24f,
                        )
                        val lensBlurDp = BottomBarBlurDefaults.resolveTabLensBlurDp(
                            activeProgress = liquid,
                        )
                        LiquidSlidingLensFrame(
                            liquidIntensity = liquid,
                            highlightBoost = max(deformation.highlightBoost, liquid),
                            chromaticBoost = liquid,
                            localFingerX = fingerPointerX - capsuleHorizontalPaddingPx - currentProgress * slotWidthPx,
                            localFingerY = fingerPointerY - capsuleVerticalPaddingPx,
                            blurDpOverride = lensBlurDp,
                            canSampleBackdrop = canSampleBackdrop?.invoke() ?: true,
                        )
                    },
                    layerBlock = {
                        val activeVel = if (isActivelyDragging) dragVelocityAnim.value else liveLensVelocity
                        val headProgress = liveHeadPos
                        val tailProgress = liveTailPos
                        val trailGeom = AmTabLensMath.computeTrailIndicatorGeometry(
                            headPos = headProgress,
                            tailPos = tailProgress,
                        )
                        val liquidPress = if (reduceMotion) {
                            0f
                        } else {
                            max(
                                lensEngageProgress.value.coerceIn(0f, 1.18f),
                                activeLiquidIntensity(activeVel, headProgress) * 0.78f,
                            )
                        }
                        val pressScaleX = 1f + (itemMetrics.lensPressScaleX - 1f) * liquidPress
                        val pressScaleY = 1f + (1.24f - 1f) * liquidPress
                        val expand = readExpandFraction()
                        val lensMorphAlpha = computeTabCapsuleMorphAlphas(expand).lensVisibilityAlpha
                        val currentAlpha = (lensAlpha.value.coerceIn(0f, 1f) * lensMorphAlpha).coerceIn(0f, 1f)
                        val presenceScale = lerp(0.92f, 1f, currentAlpha)
                        translationX = trailGeom.centerProgress * slotWidthPx * expand
                        scaleX = pressScaleX * trailGeom.widthMultiplier * presenceScale
                        scaleY = pressScaleY * trailGeom.heightThinningScale * presenceScale
                        alpha = currentAlpha
                    },
                    onDrawSurface = { frame ->
                        val lensTokens = resolveTabLensSurfaceTokens(
                            isDark = colors.isDark,
                            liquidIntensity = frame.liquidIntensity,
                            backdropDarkness = readEffectiveBackdropDarkness(),
                        )
                        drawRect(lensTokens.fillColor.copy(alpha = lensTokens.liveFillAlpha))
                        if (lensTokens.brandTintAlpha > 0.001f) {
                            drawRect(color = colors.brandPrimary.copy(alpha = lensTokens.brandTintAlpha))
                        }
                    },
                    onDrawFallbackSurface = { frame ->
                        val lensTokens = resolveTabLensSurfaceTokens(
                            isDark = colors.isDark,
                            liquidIntensity = frame.highlightBoost,
                            backdropDarkness = readEffectiveBackdropDarkness(),
                        )
                        val corner = CornerRadius(size.height * 0.5f, size.height * 0.5f)
                        drawRoundRect(
                            brush = Brush.verticalGradient(
                                colors = listOf(
                                    lensTokens.fillColor.copy(alpha = lensTokens.fallbackTopAlpha),
                                    lensTokens.fillColor.copy(alpha = lensTokens.fallbackBottomAlpha),
                                ),
                            ),
                            cornerRadius = corner,
                        )
                        if (lensTokens.brandTintAlpha > 0.001f) {
                            drawRoundRect(
                                color = colors.brandPrimary.copy(alpha = lensTokens.brandTintAlpha),
                                cornerRadius = corner,
                            )
                        }
                    },
                )

            if (showLensLayer) {
                if (useExternalRestingMask) {
                    val hasOpaqueBackdrop = liveLensEngine == ResolvedGlassEngine.LIQUID_GLASS_BACKDROP
                    // Quiet resting capsule mask underneath the active refractive glass layer:
                    // stays at alpha = 1f across the release crossfade so HWUI composites the
                    // fading glass layer linearly onto Dock + Mask with zero luminance flash.
                    Box(
                        modifier = Modifier
                            .width(slotWidthDp)
                            .fillMaxHeight()
                            .graphicsLayer {
                                val activeVel = if (isActivelyDragging) dragVelocityAnim.value else liveLensVelocity
                                val headProgress = liveHeadPos
                                val tailProgress = liveTailPos
                                val trailGeom = AmTabLensMath.computeTrailIndicatorGeometry(
                                    headPos = headProgress,
                                    tailPos = tailProgress,
                                )
                                val liquid = activeLiquidIntensity(activeVel, headProgress)
                                val activeWeight = computeSlidingLensActiveWeight(
                                    liquidIntensity = liquid,
                                    restThreshold = tabLensStyle.restThreshold,
                                    gateRestingLens = true,
                                )
                                val maskAlpha = computeSlidingLensRestingMaskAlpha(
                                    activeWeight = activeWeight,
                                    hasOpaqueBackdrop = hasOpaqueBackdrop,
                                )
                                val liquidPress = if (reduceMotion) {
                                    0f
                                } else {
                                    max(lensEngageProgress.value.coerceIn(0f, 1.18f), liquid * 0.78f)
                                }
                                val pressScaleX = 1f + (itemMetrics.lensPressScaleX - 1f) * liquidPress
                                val pressScaleY = 1f + (1.24f - 1f) * liquidPress
                                val expand = readExpandFraction()
                                val lensMorphAlpha = computeTabCapsuleMorphAlphas(expand).lensVisibilityAlpha
                                val currentAlpha = (lensAlpha.value.coerceIn(0f, 1f) * lensMorphAlpha)
                                    .coerceIn(0f, 1f)
                                val presenceScale = lerp(0.92f, 1f, currentAlpha)
                                translationX = trailGeom.centerProgress * slotWidthPx * expand
                                scaleX = pressScaleX * trailGeom.widthMultiplier * presenceScale
                                scaleY = pressScaleY * trailGeom.heightThinningScale * presenceScale
                                alpha = (currentAlpha * maskAlpha).coerceIn(0f, 1f)
                            }
                            .clip(AmShapes.Pill)
                            .drawBehind {
                                val liveRestingFill = resolveTabLensSurfaceTokens(
                                    isDark = colors.isDark,
                                    liquidIntensity = 0f,
                                    backdropDarkness = readEffectiveBackdropDarkness(),
                                )
                                drawRect(liveRestingFill.fillColor.copy(alpha = liveRestingFill.liveFillAlpha))
                                if (liveRestingFill.restingBorderColor.alpha > 0.001f) {
                                    val corner = CornerRadius(size.height * 0.5f, size.height * 0.5f)
                                    drawRoundRect(
                                        color = liveRestingFill.restingBorderColor,
                                        cornerRadius = corner,
                                        style = Stroke(width = 0.5.dp.toPx()),
                                    )
                                }
                            },
                    )
                }
                Box(modifier = lensModifier)
            }

            // Collapsed single-icon circle visual (smoothly crossfades out as capsule expands past 55%)
            if (showCollapsedIconLayer) {
                val showCollapsedBrandAccent = collapsedSelected || (isSearchCollapsedMode && isPointerActive)
                val collapsedSelectionWeightState = animateFloatAsState(
                    targetValue = if (showCollapsedBrandAccent) 1f else 0f,
                    animationSpec = tween(durationMillis = 160),
                    label = "am_collapsed_tab_selection_weight",
                )
                val collapsedTint = ColorProducer {
                    resolveTabItemForegroundColor(
                        unselectedInk = readForeground().primaryInk,
                        selectedInk = colors.brandPrimary,
                        selectionWeight = collapsedSelectionWeightState.value,
                    )
                }
                val collapsedTabLabel = stringResource(collapsedTab.labelRes)
                val collapsedSemanticsModifier = if (isCollapsedSemanticsActive) {
                    Modifier
                        .testTag(collapsedTab.testTag)
                        .semantics(mergeDescendants = true) {
                            this.selected = collapsedSelected
                            this.contentDescription = collapsedTabLabel
                            this.role = Role.Tab
                            onClick(label = collapsedTabLabel) {
                                haptics.tick()
                                val startedMinimized = !isSearchCollapsedMode
                                if (startedMinimized) {
                                    onExpandFromMinimized?.invoke()
                                }
                                if (
                                    shouldDispatchPrimaryTabSelection(
                                        targetTab = collapsedTab,
                                        selectedTab = selectedTab,
                                        startedMinimized = startedMinimized,
                                        startedSearchCollapsed = isSearchCollapsedMode,
                                        hasExpandFromMinimizedCallback = onExpandFromMinimized != null,
                                    )
                                ) {
                                    onSelectTab(collapsedTab)
                                }
                                true
                            }
                        }
                } else {
                    Modifier
                }

                Box(
                    modifier = Modifier
                        .align(Alignment.CenterStart)
                        .fillMaxHeight()
                        .aspectRatio(1f)
                        .graphicsLayer {
                            alpha = computeTabCapsuleMorphAlphas(readExpandFraction()).collapsedIconAlpha
                        }
                        .drawBehind {
                            val p = pressProgress.value.coerceIn(0f, 1f)
                            if (p > 0.01f) {
                                if (isSearchCollapsedMode) {
                                    drawCircle(
                                        color = colors.brandPrimary.copy(alpha = 0.22f * p),
                                        radius = size.minDimension * 0.48f,
                                        center = center,
                                    )
                                }
                                val coreAlpha = pressHighlightTuning.scaledAlpha(
                                    (if (colors.isDark) 0.15f else 0.18f) * p,
                                )
                                val midAlpha = pressHighlightTuning.scaledAlpha(
                                    (if (colors.isDark) 0.06f else 0.07f) * p,
                                )
                                if (coreAlpha > 0.001f) {
                                    val radius = (size.maxDimension * 0.82f).coerceAtLeast(24f)
                                    drawCircle(
                                        brush = Brush.radialGradient(
                                            0.0f to Color.White.copy(alpha = coreAlpha),
                                            0.55f to Color.White.copy(alpha = midAlpha),
                                            1.0f to Color.Transparent,
                                            center = center,
                                            radius = radius,
                                        ),
                                        radius = radius,
                                        center = center,
                                        blendMode = BlendMode.Plus,
                                    )
                                }
                            }
                        }
                        .then(collapsedSemanticsModifier),
                    contentAlignment = Alignment.Center,
                ) {
                    AmTintedIcon(
                        painter = rememberVectorPainter(destinationIcon(collapsedTab)),
                        contentDescription = null,
                        tint = collapsedTint,
                        modifier = Modifier
                            .size(DOCK_COLLAPSED_ACTIVE_ICON_SIZE_DP.dp)
                            .mochiBounce(trigger = collapsedSelected, depth = 0.16f)
                            .graphicsLayer {
                                val s = 1f + 0.08f * pressProgress.value.coerceIn(0f, 1.15f)
                                scaleX = s
                                scaleY = s
                            },
                    )
                }
            }

            // Foreground tab icons + labels: stay at full undistorted expanded width clipped to
            // the live shrinking capsule width (exact MochiTabBar collapse pattern) so labels and
            // icons never stretch or squash horizontally during collapse/expand.
            if (showExpandedTabsLayer) {
                Row(
                    modifier = Modifier
                        .align(Alignment.CenterStart)
                        .wrapContentWidth(Alignment.Start, unbounded = true)
                        .width(innerWidthDp)
                        .fillMaxHeight()
                        .graphicsLayer {
                            alpha = computeTabCapsuleMorphAlphas(readExpandFraction()).expandedTabsAlpha
                        }
                        .drawWithContent {
                            if (readExpandFraction() < 0.999f) {
                                val visibleW = (measuredCapsuleWidthPx - capsuleHorizontalPaddingPx * 2f)
                                    .coerceAtLeast(0f)
                                clipRect(right = visibleW) { this@drawWithContent.drawContent() }
                            } else {
                                drawContent()
                            }
                        },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    resolvedPrimaryTabs.forEachIndexed { index, destination ->
                        val isVisualSelected = index == highlightedIndex
                        AmFloatingTabItem(
                            destination = destination,
                            selected = isVisualSelected,
                            bounceSelected = destination == selectedTab,
                            tabIndex = index,
                            tabCount = resolvedPrimaryTabs.size,
                            isMotionActive = isTabMotionActive,
                            indicatorProgressProvider = { liveHeadPos },
                            unselectedTint = ColorProducer { readForeground().primaryInk },
                            lensProximityProvider = {
                                val proximity = AmTabLensMath.computeTabLabelSelectionWeight(liveHeadPos, index)
                                proximity * pressProgress.value.coerceIn(0f, 1.15f)
                            },
                            onSemanticClick = {
                                haptics.tick()
                                onSelectTab(destination)
                            },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }
    }
}
