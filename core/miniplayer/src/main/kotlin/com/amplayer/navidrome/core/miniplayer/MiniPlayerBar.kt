package com.amplayer.navidrome.core.miniplayer

import android.os.Build
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorProducer
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.amplayer.navidrome.core.designsystem.cover.LocalNowPlayingLiveCoverPainterHolder
import com.amplayer.navidrome.core.designsystem.cover.NowPlayingLiveCoverPainterHolder
import com.amplayer.navidrome.core.designsystem.cover.rememberLiveNowPlayingCoverPainter
import com.amplayer.navidrome.core.designsystem.cover.resolveMemoryCacheHit
import com.amplayer.navidrome.core.designsystem.automation.AutomationTargetHookSpec
import com.amplayer.navidrome.core.designsystem.automation.automationTargetHook
import com.amplayer.navidrome.core.designsystem.components.AmFadingMarqueeText
import com.amplayer.navidrome.core.designsystem.components.AmIcons
import com.amplayer.navidrome.core.designsystem.components.AmMiniPlayerChromeMath
import com.amplayer.navidrome.core.designsystem.components.AmPlayPauseMorphIcon
import com.amplayer.navidrome.core.designsystem.components.AmSkipRibbonIcon
import com.amplayer.navidrome.core.designsystem.components.LocalDockBackdropDarkness
import com.amplayer.navidrome.core.designsystem.components.LocalDockBackdropDarknessProvider
import com.amplayer.navidrome.core.designsystem.components.LocalDockCollapseProgressProvider
import com.amplayer.navidrome.core.designsystem.components.LocalDockMorphSettledProvider
import com.amplayer.navidrome.core.designsystem.components.rememberAmHaptics
import com.amplayer.navidrome.core.designsystem.components.rememberDockAdaptiveForeground
import com.amplayer.navidrome.core.designsystem.cover.SubsonicCoverRequest
import com.amplayer.navidrome.core.designsystem.cover.toCoilImageRequest
import com.amplayer.navidrome.core.designsystem.mochi.PreviewChromeOccluderZone
import com.amplayer.navidrome.core.designsystem.mochi.previewChromeCapsuleOccluder
import com.amplayer.navidrome.core.designsystem.theme.AmShapes
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.LocalAmMotionConfig
import com.amplayer.navidrome.core.liquidglass.components.liquidGlassSurface
import com.amplayer.navidrome.core.liquidglass.components.liquidInteractiveGlass
import com.amplayer.navidrome.core.liquidglass.components.resolveLiquidGlassElevationShadow
import com.amplayer.navidrome.core.liquidglass.components.resolveLiquidGlassOuterContactStrokeColor
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.LocalLiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.LocalSharedBlurredBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.rememberQuantizedBlurEffectPool
import com.amplayer.navidrome.core.liquidglass.tokens.LiquidGlassTier
import com.amplayer.navidrome.core.liquidglass.tokens.LocalLiquidGlassEnvironment
import com.amplayer.navidrome.core.liquidglass.tokens.LocalLiquidGlassPalette
import com.amplayer.navidrome.core.liquidglass.tokens.LocalLiquidGlassTier
import com.amplayer.navidrome.core.liquidglass.tokens.ResolvedGlassEngine
import com.amplayer.navidrome.core.liquidglass.tokens.resolveGlassEngine
import com.amplayer.navidrome.core.liquidglass.tuning.LocalLiquidGlassTuning
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import ui.feice.mochi.anim.LocalMochiReduceMotion
import ui.feice.mochi.anim.mochiReduceMotion
import ui.feice.mochi.effect.content.MochiBlurCrossfade
import ui.feice.mochi.effect.content.MochiBlurTransitions
import ui.feice.mochi.shape.MochiRoundedRectangle

/**
 * Standalone floating Liquid Glass MiniPlayer capsule (`44dp` regular & inline compact).
 *
 * Geometry stability guarantee:
 * - Never scales the capsule rect down on press (eliminating the press-to-drag `boundsInRoot()`
 *   shrink jump that caused initial cover jitter when starting a vertical expand drag).
 * - Reports container & artwork bounds strictly when resting (`!hideMiniPlayerForUnifiedMorph()`)
 *   so [UnifiedMiniPlayerHost] always launches from and lands on rock-solid pixel coordinates.
 */
@Composable
fun MiniPlayerBar(
    state: MiniPlayerUiData,
    onPlayPauseClick: () -> Unit,
    onNextClick: () -> Unit,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onPreviousClick: (() -> Unit)? = null,
    onSwipeUp: (() -> Unit)? = null,
    onDragStart: (() -> Unit)? = null,
    onDragDelta: ((Float) -> Unit)? = null,
    onDragEnd: ((Float) -> Unit)? = null,
    blurEnabled: Boolean = true,
    glassTier: LiquidGlassTier = LocalLiquidGlassTier.current,
    backdrop: LiquidBackdrop? = LocalLiquidBackdrop.current,
    compactMode: Boolean = false,
    collapseProgress: (() -> Float)? = LocalDockCollapseProgressProvider.current,
    sheetExpandProgress: () -> Float = { 0f },
    hideMiniArtworkForSharedTransition: Boolean = false,
    hideMiniPlayerForUnifiedMorph: () -> Boolean = { false },
    marqueeResetKey: Any = Unit,
    onMiniArtworkBoundsChanged: ((androidx.compose.ui.geometry.Rect) -> Unit)? = null,
    onMiniContainerBoundsChanged: ((androidx.compose.ui.geometry.Rect) -> Unit)? = null,
    backdropDarkness: Float? = LocalDockBackdropDarkness.current,
    longPressMenuCallbacks: MiniPlayerLongPressMenuCallbacks? = null,
    isOccludedByModal: Boolean = false,
) {
    val colors = AmTheme.colors
    val haptics = rememberAmHaptics()
    val hapticFeedback = LocalHapticFeedback.current
    val motion = LocalAmMotionConfig.current
    val reduceMotion = mochiReduceMotion()
    val scope = rememberCoroutineScope()
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()

    val currentOnSwipeUp by rememberUpdatedState(onSwipeUp)
    val currentOnDragStart by rememberUpdatedState(onDragStart)
    val currentOnDragDelta by rememberUpdatedState(onDragDelta)
    val currentOnDragEnd by rememberUpdatedState(onDragEnd)
    val currentOnNext by rememberUpdatedState(onNextClick)
    val currentOnPrev by rememberUpdatedState(onPreviousClick)
    val currentHasNext by rememberUpdatedState(state.hasNext)
    val currentSheetExpandProgress by rememberUpdatedState(sheetExpandProgress)
    val currentHideMiniArtwork by rememberUpdatedState(hideMiniArtworkForSharedTransition)
    val currentHideMiniPlayer by rememberUpdatedState(hideMiniPlayerForUnifiedMorph)
    val currentOnMiniArtworkBoundsChanged by rememberUpdatedState(onMiniArtworkBoundsChanged)
    val currentOnMiniContainerBoundsChanged by rememberUpdatedState(onMiniContainerBoundsChanged)
    val currentLongPressCallbacks by rememberUpdatedState(longPressMenuCallbacks)
    val currentCompactMode by rememberUpdatedState(compactMode)
    val currentCollapseProgressProvider by rememberUpdatedState(collapseProgress)
    val readCollapseProgress: () -> Float = remember {
        { currentCollapseProgressProvider?.invoke() ?: if (currentCompactMode) 1f else 0f }
    }
    val hasInteractiveDrag = onDragDelta != null
    val hasLegacySwipe = onSwipeUp != null
    val hasLongPressMenu = longPressMenuCallbacks != null

    val horizontalSwipeOffset = remember { Animatable(0f) }
    var textViewportWidthPx by remember { mutableIntStateOf(0) }
    var nextTriggerCount by remember { mutableIntStateOf(0) }
    val barBoundsRef = remember { MiniPlayerBoundsRef() }
    val artworkBoundsRef = remember { MiniPlayerBoundsRef() }
    val reportedContainerBoundsRef = remember { MiniPlayerBoundsRef() }
    val reportedArtworkBoundsRef = remember { MiniPlayerBoundsRef() }
    val isDockMorphSettledProvider = LocalDockMorphSettledProvider.current
    val currentDockMorphSettled by rememberUpdatedState(isDockMorphSettledProvider)
    val suppressNextClick = remember { BooleanArray(1) }

    fun flushMorphAnchorBounds() {
        if (currentHideMiniPlayer()) return
        barBoundsRef.coords?.takeIf { it.isAttached && it.size.width > 0 && it.size.height > 0 }?.let { coords ->
            val bounds = coords.boundsInRoot()
            barBoundsRef.rect = bounds
            if (boundsDifferSignificantly(reportedContainerBoundsRef.rect, bounds)) {
                reportedContainerBoundsRef.rect = bounds
                currentOnMiniContainerBoundsChanged?.invoke(bounds)
            }
        }
        artworkBoundsRef.coords?.takeIf { it.isAttached && it.size.width > 0 && it.size.height > 0 }?.let { coords ->
            val bounds = coords.boundsInRoot()
            artworkBoundsRef.rect = bounds
            if (boundsDifferSignificantly(reportedArtworkBoundsRef.rect, bounds)) {
                reportedArtworkBoundsRef.rect = bounds
                currentOnMiniArtworkBoundsChanged?.invoke(bounds)
            }
        }
    }

    LaunchedEffect(isDockMorphSettledProvider) {
        snapshotFlow { currentDockMorphSettled() }
            .distinctUntilChanged()
            .collect { settled ->
                if (settled) {
                    flushMorphAnchorBounds()
                }
            }
    }

    val gestureModifier = Modifier.pointerInput(hasInteractiveDrag, hasLegacySwipe, hasLongPressMenu, reduceMotion) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            suppressNextClick[0] = false
            val touchSlopPx = viewConfiguration.touchSlop
            val collapseChrome = MiniPlayerChromeSpec.computeCollapseChrome(readCollapseProgress())
            val trailingControlsWidthPx = (
                MiniPlayerChromeSpec.HORIZONTAL_END_PADDING_DP +
                    MiniPlayerChromeSpec.ACTION_BUTTON_SIZE_DP +
                    MiniPlayerChromeSpec.NEXT_SLOT_FULL_WIDTH_DP * collapseChrome.nextButtonWidthFraction
                ).dp.toPx()
            val inActionControlsArea = down.position.x >= (size.width - trailingControlsWidthPx).coerceAtLeast(0f)
            val velocityTracker = VelocityTracker()
            velocityTracker.addPosition(down.uptimeMillis, down.position)
            var axis = MiniPlayerDragAxis.UNDECIDED
            var accumulatedUp = 0f
            var legacyFired = false
            var thresholdHapticFired = false
            var lastPosition = down.position
            var maxDistFromDown = 0f
            var longPressEnded = false
            var swipeEnded = false
            val downNanos = System.nanoTime()

            fun resolveLiveBarBoundsInRoot(): Rect {
                val live = barBoundsRef.coords?.takeIf { it.isAttached }?.boundsInRoot()
                if (live != null) {
                    barBoundsRef.rect = live
                    return live
                }
                return barBoundsRef.rect
            }

            fun toRootOffset(local: Offset): Offset {
                val bounds = resolveLiveBarBoundsInRoot()
                return Offset(bounds.left + local.x, bounds.top + local.y)
            }

            fun activateLongPressMenu() {
                axis = MiniPlayerDragAxis.LONG_PRESS_MENU
                suppressNextClick[0] = true
                hapticFeedback.performHapticFeedback(HapticFeedbackType.LongPress)
                val bounds = resolveLiveBarBoundsInRoot()
                currentLongPressCallbacks?.onLongPressStart(
                    bounds,
                    Offset(bounds.left + lastPosition.x, bounds.top + lastPosition.y),
                )
            }

            try {
                while (true) {
                    val event = if (
                        axis == MiniPlayerDragAxis.UNDECIDED &&
                        hasLongPressMenu &&
                        !inActionControlsArea &&
                        !down.isConsumed
                    ) {
                        val elapsedMs = (System.nanoTime() - downNanos) / 1_000_000L
                        val remainingMs = MiniPlayerGestureArbitration.HOLD_LONG_PRESS_DELAY_MS - elapsedMs
                        if (remainingMs <= 0L) {
                            if (
                                MiniPlayerGestureArbitration.shouldTriggerHoldLongPress(
                                    currentAxis = axis,
                                    hasLongPressCallbacks = hasLongPressMenu,
                                    isConsumed = false,
                                    inActionControlsArea = inActionControlsArea,
                                    maxDistFromDownPx = maxDistFromDown,
                                    touchSlopPx = touchSlopPx,
                                    elapsedMs = elapsedMs,
                                )
                            ) {
                                activateLongPressMenu()
                            }
                            awaitPointerEvent()
                        } else {
                            val timed = withTimeoutOrNull(remainingMs) { awaitPointerEvent() }
                            if (timed == null) {
                                if (
                                    MiniPlayerGestureArbitration.shouldTriggerHoldLongPress(
                                        currentAxis = axis,
                                        hasLongPressCallbacks = hasLongPressMenu,
                                        isConsumed = false,
                                        inActionControlsArea = inActionControlsArea,
                                        maxDistFromDownPx = maxDistFromDown,
                                        touchSlopPx = touchSlopPx,
                                        elapsedMs = MiniPlayerGestureArbitration.HOLD_LONG_PRESS_DELAY_MS,
                                    )
                                ) {
                                    activateLongPressMenu()
                                }
                                continue
                            }
                            timed
                        }
                    } else {
                        awaitPointerEvent()
                    }
                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                    if (axis == MiniPlayerDragAxis.UNDECIDED && change.isConsumed) {
                        break
                    }
                    velocityTracker.addPosition(change.uptimeMillis, change.position)

                    if (!change.pressed) {
                        if (axis == MiniPlayerDragAxis.LONG_PRESS_MENU) {
                            change.consume()
                            longPressEnded = true
                            currentLongPressCallbacks?.onDragEnd(toRootOffset(change.position))
                        } else if (axis == MiniPlayerDragAxis.HORIZONTAL_TRACK_SWIPE) {
                            change.consume()
                            swipeEnded = true
                            val vx = velocityTracker.calculateVelocity().x
                            val width = textViewportWidthPx.toFloat().coerceAtLeast(160f)
                            val dir = AmMiniPlayerChromeMath.resolveSwipeDirection(
                                offsetPx = horizontalSwipeOffset.value,
                                widthPx = width,
                                velocityXPxPerSec = vx,
                            )
                            val canCommit = (dir > 0 && currentHasNext) || (dir < 0 && currentOnPrev != null)
                            if (canCommit) {
                                haptics.tick()
                                if (dir > 0) {
                                    nextTriggerCount += 1
                                    currentOnNext()
                                } else {
                                    currentOnPrev?.invoke()
                                }
                                scope.launch {
                                    if (reduceMotion) {
                                        horizontalSwipeOffset.snapTo(0f)
                                    } else {
                                        val commitBase = motion.appleSnapInSpring()
                                        horizontalSwipeOffset.animateTo(
                                            targetValue = -dir * width * 0.45f,
                                            animationSpec = spring(
                                                dampingRatio = commitBase.dampingRatio,
                                                stiffness = commitBase.stiffness,
                                                visibilityThreshold = 0.5f,
                                            ),
                                            initialVelocity = vx,
                                        )
                                        horizontalSwipeOffset.snapTo(0f)
                                    }
                                }
                            } else {
                                scope.launch {
                                    if (reduceMotion) {
                                        horizontalSwipeOffset.snapTo(0f)
                                    } else {
                                        horizontalSwipeOffset.animateTo(
                                            targetValue = 0f,
                                            animationSpec = motion.tactilePressSpring(),
                                        )
                                    }
                                }
                            }
                        } else if (axis == MiniPlayerDragAxis.VERTICAL_SHEET_DRAG && hasInteractiveDrag) {
                            change.consume()
                            val vy = velocityTracker.calculateVelocity().y
                            currentOnDragEnd?.invoke(vy)
                        }
                        break
                    }

                    val delta = change.position - lastPosition
                    lastPosition = change.position
                    val total = change.position - down.position
                    val dist = hypot(total.x.toDouble(), total.y.toDouble()).toFloat()
                    if (dist.isFinite() && dist > maxDistFromDown) {
                        maxDistFromDown = dist
                    }

                    if (axis == MiniPlayerDragAxis.UNDECIDED) {
                        val resolved = MiniPlayerGestureArbitration.resolveParentAxis(
                            currentAxis = axis,
                            isConsumed = change.isConsumed,
                            totalDxPx = total.x,
                            totalDyPx = total.y,
                            touchSlopPx = touchSlopPx,
                            canDragVertically = hasInteractiveDrag || hasLegacySwipe,
                        )
                        if (resolved == MiniPlayerDragAxis.CONSUMED_BY_CHILD) {
                            break
                        }
                        axis = resolved
                        if (axis == MiniPlayerDragAxis.VERTICAL_SHEET_DRAG) {
                            flushMorphAnchorBounds()
                            if (hasInteractiveDrag) {
                                currentOnDragStart?.invoke()
                            }
                        }
                    }

                    when (axis) {
                        MiniPlayerDragAxis.LONG_PRESS_MENU -> {
                            change.consume()
                            currentLongPressCallbacks?.onDragMove(toRootOffset(change.position))
                        }

                        MiniPlayerDragAxis.HORIZONTAL_TRACK_SWIPE -> {
                            change.consume()
                            val width = textViewportWidthPx.toFloat().coerceAtLeast(160f)
                            val nextOffset = (horizontalSwipeOffset.value + delta.x)
                                .coerceIn(-width * 0.65f, width * 0.65f)
                            scope.launch { horizontalSwipeOffset.snapTo(nextOffset) }
                            val crossed = abs(nextOffset) >= width * 0.42f
                            if (crossed && !thresholdHapticFired) {
                                haptics.segmentTick()
                            }
                            thresholdHapticFired = crossed
                        }

                        MiniPlayerDragAxis.VERTICAL_SHEET_DRAG -> {
                            change.consume()
                            if (hasInteractiveDrag) {
                                currentOnDragDelta?.invoke(delta.y)
                            } else if (hasLegacySwipe && !legacyFired) {
                                accumulatedUp += -delta.y
                                if (accumulatedUp >= 48f) {
                                    legacyFired = true
                                    currentOnSwipeUp?.invoke()
                                }
                            }
                        }

                        MiniPlayerDragAxis.UNDECIDED,
                        MiniPlayerDragAxis.CONSUMED_BY_CHILD,
                        -> Unit
                    }
                }
            } finally {
                if (axis == MiniPlayerDragAxis.LONG_PRESS_MENU && !longPressEnded) {
                    currentLongPressCallbacks?.onDragCancel()
                }
                if (axis == MiniPlayerDragAxis.HORIZONTAL_TRACK_SWIPE && !swipeEnded && horizontalSwipeOffset.value != 0f) {
                    scope.launch {
                        if (reduceMotion) {
                            horizontalSwipeOffset.snapTo(0f)
                        } else {
                            horizontalSwipeOffset.animateTo(0f, animationSpec = motion.tactilePressSpring())
                        }
                    }
                }
            }
        }
    }

    val dynamicPalette = LocalLiquidGlassPalette.current
    val glassEnv = LocalLiquidGlassEnvironment.current
    val optics = LocalLiquidGlassTuning.current.optics
    val barHeight = if (compactMode) {
        MiniPlayerChromeSpec.COMPACT_BAR_HEIGHT_DP.dp
    } else {
        AmTheme.spacing.miniPlayerHeight
    }
    val miniGlassEngine = resolveGlassEngine(
        tier = glassTier,
        sdkInt = Build.VERSION.SDK_INT,
        blurEnabled = blurEnabled,
        hasBackdrop = backdrop != null,
    )
    val restingGlassTokens = remember(
        dynamicPalette,
        colors.isDark,
        colors.glassTintBar,
        colors.glassBorderHighlight,
        glassEnv.defaultSurfaceTint,
        backdropDarkness,
        glassTier,
    ) {
        MiniPlayerMorphEngine.resolveRestingGlassTokens(
            dynamicPalette = dynamicPalette,
            isDarkSurface = colors.isDark,
            glassTintBar = colors.glassTintBar,
            glassBorderHighlight = colors.glassBorderHighlight,
            defaultSurfaceTint = glassEnv.defaultSurfaceTint,
            backdropDarkness = backdropDarkness,
            glassTier = glassTier,
        )
    }
    val baseMiniTint = if (miniGlassEngine == ResolvedGlassEngine.LIQUID_GLASS_BACKDROP) {
        restingGlassTokens.backdropFill
    } else {
        restingGlassTokens.fallbackBaseTint
    }
    // Subtle luminous specular lift on press while resting fill tracks dock backdropDarkness
    // directly with zero lag, keeping container bounds unscaled and p = 0f handoff pixel-exact.
    val pressAlphaBoostState = animateFloatAsState(
        targetValue = if (pressed) 0.08f else 0f,
        animationSpec = tween(durationMillis = 160),
        label = "mini_player_bar_press_alpha",
    )
    val dockDarknessProvider = LocalDockBackdropDarknessProvider.current
    val currentDockDarknessProvider by rememberUpdatedState(dockDarknessProvider)
    val readLiveBackdropDarkness: () -> Float? = remember(backdropDarkness) {
        { currentDockDarknessProvider?.invoke() ?: backdropDarkness }
    }
    val liveTintCache = remember(
        dynamicPalette,
        colors.isDark,
        colors.glassTintBar,
        colors.glassBorderHighlight,
        glassEnv.defaultSurfaceTint,
        glassTier,
        miniGlassEngine,
    ) {
        object {
            var initialized = false
            var lastDarkness: Float? = null
            var baseTint: Color = baseMiniTint
        }
    }
    val miniOptics = optics.miniPlayerCapsule
    val sharedDockBackdrop = LocalSharedBlurredBackdrop.current

    Row(
        modifier = modifier.testTag("mini_player_bar")
            .automationTargetHook(AutomationTargetHookSpec("mini_player.root", role = "custom", label = state.title, onClick = onClick))
            .fillMaxWidth().height(barHeight)
            .previewChromeCapsuleOccluder(zone = PreviewChromeOccluderZone.BOTTOM_CAPSULE, alphaProvider = { if (currentHideMiniPlayer() || currentSheetExpandProgress() >= 0.58f) 0f else 1f })
            .onGloballyPositioned { coords ->
                barBoundsRef.coords = coords
                if (
                    coords.isAttached &&
                    coords.size.width > 0 &&
                    coords.size.height > 0 &&
                    !currentHideMiniPlayer() &&
                    currentDockMorphSettled()
                ) {
                    val bounds = coords.boundsInRoot()
                    barBoundsRef.rect = bounds
                    if (boundsDifferSignificantly(reportedContainerBoundsRef.rect, bounds)) {
                        reportedContainerBoundsRef.rect = bounds
                        currentOnMiniContainerBoundsChanged?.invoke(bounds)
                    }
                }
            }
            .graphicsLayer {
                alpha = if (currentHideMiniPlayer()) 0f else 1f
            }
            .liquidGlassSurface(
                shape = AmShapes.Pill,
                blurRadius = miniOptics.blurRadius,
                tintColor = baseMiniTint,
                borderColor = colors.glassBorderHighlight,
                blurEnabled = blurEnabled,
                showBorder = true,
                glassTier = glassTier,
                backdrop = backdrop,
                refractionHeight = miniOptics.refractionHeight,
                refractionAmount = miniOptics.refractionAmount,
                // Keep MiniPlayer's slot pre-baked inside the active shared dock strip while hidden
                // during collapse (zero extra layer/blur) so finalizeCollapseHandoff blits warm
                // refracted pixels on Frame 0, while still pausing per-capsule sampling when the
                // shared strip itself is paused (p >= 0.58f) or absent.
                canSampleBackdrop = { !currentHideMiniPlayer() || sharedDockBackdrop?.isStripActive == true },
                elevationShadow = {
                    resolveLiquidGlassElevationShadow(
                        isDarkSurface = colors.isDark,
                        backdropDarkness = readLiveBackdropDarkness(),
                    )
                },
                outerContactStrokeColor = resolveLiquidGlassOuterContactStrokeColor(
                    isDarkSurface = colors.isDark,
                    backdropDarkness = backdropDarkness,
                ),
                tintColorProvider = {
                    val liveBase = if (dockDarknessProvider != null) {
                        val liveDarkness = readLiveBackdropDarkness()
                        if (!liveTintCache.initialized || liveTintCache.lastDarkness != liveDarkness) {
                            val tokens = MiniPlayerMorphEngine.resolveRestingGlassTokens(
                                dynamicPalette = dynamicPalette,
                                isDarkSurface = colors.isDark,
                                glassTintBar = colors.glassTintBar,
                                glassBorderHighlight = colors.glassBorderHighlight,
                                defaultSurfaceTint = glassEnv.defaultSurfaceTint,
                                backdropDarkness = liveDarkness,
                                glassTier = glassTier,
                            )
                            liveTintCache.initialized = true
                            liveTintCache.lastDarkness = liveDarkness
                            liveTintCache.baseTint = if (miniGlassEngine == ResolvedGlassEngine.LIQUID_GLASS_BACKDROP) {
                                tokens.backdropFill
                            } else {
                                tokens.fallbackBaseTint
                            }
                        }
                        liveTintCache.baseTint
                    } else {
                        baseMiniTint
                    }
                    val pressBoost = pressAlphaBoostState.value
                    if (pressBoost > 0.001f) {
                        liveBase.copy(alpha = (liveBase.alpha + pressBoost).coerceAtMost(0.75f))
                    } else {
                        liveBase
                    }
                },
                outerContactStrokeColorProvider = if (dockDarknessProvider != null) {
                    {
                        resolveLiquidGlassOuterContactStrokeColor(
                            isDarkSurface = colors.isDark,
                            backdropDarkness = readLiveBackdropDarkness(),
                        )
                    }
                } else {
                    null
                },
                useFastRoundRect = { !currentDockMorphSettled() },
                faceDarkFraction = backdropDarkness?.takeIf { it.isFinite() }?.coerceIn(0f, 1f)
                    ?: if (colors.isDark) 1f else 0f,
                faceDarkFractionProvider = {
                    readLiveBackdropDarkness()?.takeIf { it.isFinite() }?.coerceIn(0f, 1f)
                        ?: if (colors.isDark) 1f else 0f
                },
            )
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.Button,
                onClick = {
                    if (suppressNextClick[0]) {
                        suppressNextClick[0] = false
                    } else {
                        flushMorphAnchorBounds()
                        onClick()
                    }
                },
            )
            .then(gestureModifier)
            .padding(
                start = MiniPlayerChromeSpec.HORIZONTAL_START_PADDING_DP.dp,
                end = MiniPlayerChromeSpec.HORIZONTAL_END_PADDING_DP.dp,
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val miniArtworkShape = remember {
            MochiRoundedRectangle(MiniPlayerMorphEngine.MINI_ARTWORK_CORNER_DP.dp)
        }
        MiniPlayerZeroCrossfadeArtwork(
            request = state.coverRequest, contentDescription = state.title, shape = miniArtworkShape,
            modifier = Modifier.size(MiniPlayerChromeSpec.ARTWORK_SIZE_DP.dp)
                .automationTargetHook(AutomationTargetHookSpec("mini_player.artwork", role = "custom", label = state.title, onClick = onClick))
                .onGloballyPositioned { coords ->
                    artworkBoundsRef.coords = coords
                    if (
                        coords.isAttached &&
                        coords.size.width > 0 &&
                        coords.size.height > 0 &&
                        !currentHideMiniPlayer() &&
                        currentDockMorphSettled()
                    ) {
                        val bounds = coords.boundsInRoot()
                        artworkBoundsRef.rect = bounds
                        if (boundsDifferSignificantly(reportedArtworkBoundsRef.rect, bounds)) {
                            reportedArtworkBoundsRef.rect = bounds
                            currentOnMiniArtworkBoundsChanged?.invoke(bounds)
                        }
                    }
                }
                .graphicsLayer {
                    val melt = MiniPlayerMorphEngine.computeMiniPlayerExpandMelt(
                        sheetExpandProgress = currentSheetExpandProgress(),
                        hideMiniArtworkForSharedTransition = currentHideMiniArtwork,
                    )
                    alpha = if (melt.hideArtwork) 0f else 1f
                },
            placeholderContent = {
                Image(
                    painter = rememberVectorPainter(AmIcons.MusicNote),
                    contentDescription = null,
                    colorFilter = ColorFilter.tint(colors.labelTertiary),
                    modifier = Modifier.size(16.dp),
                )
            },
        )

        // Continuous layout-phase artwork-to-text gap (9.5dp -> 8.5dp) synchronized to dock collapse
        // with zero Compose recomposition and zero discrete threshold jump.
        Spacer(
            modifier = Modifier.layout { measurable, constraints ->
                val gapDp = MiniPlayerChromeSpec.computeCollapseChrome(readCollapseProgress()).artworkToTextGapDp
                val gapPx = gapDp.dp.roundToPx().coerceAtLeast(0)
                val placeable = measurable.measure(constraints.copy(minWidth = gapPx, maxWidth = gapPx))
                layout(gapPx, placeable.height) { placeable.place(0, 0) }
            },
        )

        val isRestingHidden by remember {
            derivedStateOf { currentHideMiniPlayer() }
        }
        val isSwipingHorizontally by remember {
            derivedStateOf { abs(horizontalSwipeOffset.value) >= 0.5f }
        }
        val isChromeVisible = !isRestingHidden && !isOccludedByModal
        val meltBlurPool = rememberQuantizedBlurEffectPool(
            maxEntries = 24,
            stepPx = 0.5f,
        )
        MiniPlayerChromeContent(
            state = state,
            compactMode = compactMode,
            collapseProgress = readCollapseProgress,
            interactive = true,
            backdropDarknessProvider = readLiveBackdropDarkness,
            marqueeEnabled = isChromeVisible && !isSwipingHorizontally,
            marqueeResetKey = marqueeResetKey,
            titleBlurTransitionEnabled = isChromeVisible,
            renderMarqueeEdgeFade = isChromeVisible,
            animateBufferingSpinner = isChromeVisible,
            horizontalSwipeOffsetPx = { horizontalSwipeOffset.value },
            onTextViewportWidthChanged = { textViewportWidthPx = it },
            nextTriggerCount = nextTriggerCount,
            onPlayPauseClick = {
                haptics.tick()
                onPlayPauseClick()
            },
            onNextClick = {
                haptics.tick()
                nextTriggerCount += 1
                onNextClick()
            },
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .graphicsLayer {
                    val melt = MiniPlayerMorphEngine.computeMiniPlayerExpandMelt(
                        sheetExpandProgress = currentSheetExpandProgress(),
                        hideMiniArtworkForSharedTransition = currentHideMiniArtwork,
                    )
                    alpha = melt.alpha
                    renderEffect = if (melt.alpha > 0.001f && melt.blurDp > 0.25f) {
                        meltBlurPool.getOrNullForRadiusPx(
                            radiusPx = melt.blurDp.dp.toPx(),
                            minRadiusPx = 0.5f,
                        )
                    } else {
                        null
                    }
                },
        )
    }
}

/**
 * Shared MiniPlayer content chrome (title/artist fading marquee, buffering spinner, morphing
 * play/pause icon, and optional ribbon skip-next icon) rendered identically by both resting
 * [MiniPlayerBar] and [UnifiedMiniPlayerHost]'s morph overlay for zero-jump regular & compact
 * handoffs.
 */
@Composable
internal fun MiniPlayerChromeContent(
    state: MiniPlayerUiData,
    compactMode: Boolean,
    modifier: Modifier = Modifier,
    collapseProgress: (() -> Float)? = LocalDockCollapseProgressProvider.current,
    interactive: Boolean = true,
    backdropDarknessProvider: () -> Float?,
    marqueeEnabled: Boolean = true,
    marqueeResetKey: Any = Unit,
    titleBlurTransitionEnabled: Boolean = interactive,
    renderMarqueeEdgeFade: Boolean = true,
    animateBufferingSpinner: Boolean = true,
    horizontalSwipeOffsetPx: () -> Float = { 0f },
    onTextViewportWidthChanged: ((Int) -> Unit)? = null,
    nextTriggerCount: Int = 0,
    onPlayPauseClick: (() -> Unit)? = null,
    onNextClick: (() -> Unit)? = null,
) {
    val currentCompactMode by rememberUpdatedState(compactMode)
    val currentCollapseProgressProvider by rememberUpdatedState(collapseProgress)
    val readCollapseProgress: () -> Float = remember {
        { currentCollapseProgressProvider?.invoke() ?: if (currentCompactMode) 1f else 0f }
    }
    val readCollapseChrome: () -> MiniPlayerCollapseChromeState = remember(readCollapseProgress) {
        var lastBits = 0
        var lastChrome: MiniPlayerCollapseChromeState? = null
        {
            val p = readCollapseProgress()
            val bits = p.toRawBits()
            val cached = lastChrome
            if (cached != null && bits == lastBits) {
                cached
            } else {
                val computed = MiniPlayerChromeSpec.computeCollapseChrome(p)
                lastBits = bits
                lastChrome = computed
                computed
            }
        }
    }
    val readEdgeFadeWidthDp: () -> Float = remember(readCollapseChrome) {
        { readCollapseChrome().edgeFadeWidthDp }
    }
    val showNextSlot by remember(readCollapseChrome) {
        derivedStateOf { readCollapseChrome().isNextButtonMounted }
    }
    val isNextInteractive by remember(readCollapseChrome) {
        derivedStateOf { readCollapseChrome().isNextButtonInteractive }
    }
    val nextDissolveBlurPool = rememberQuantizedBlurEffectPool(
        maxEntries = 12,
        stepPx = 0.75f,
    )
    val readForeground = rememberDockAdaptiveForeground(backdropDarknessProvider)
    val primaryInk = ColorProducer { readForeground().primaryInk }
    val secondaryInk = ColorProducer { readForeground().secondaryInk }
    val typography = AmTheme.typography
    val baseDensity = LocalDensity.current
    val textDensity = remember(baseDensity) {
        val boundedFontScale = MiniPlayerChromeSpec.resolveTextFontScale(baseDensity.fontScale)
        if (baseDensity.fontScale == boundedFontScale) {
            baseDensity
        } else {
            Density(density = baseDensity.density, fontScale = boundedFontScale)
        }
    }
    val titleStyle = remember(typography.subhead) {
        MiniPlayerChromeSpec.resolveTitleTextStyle(typography.subhead)
    }
    val artistStyle = remember(typography.caption1) {
        MiniPlayerChromeSpec.resolveArtistTextStyle(typography.caption1)
    }

    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .let { base ->
                    if (onTextViewportWidthChanged != null) {
                        base.onSizeChanged { onTextViewportWidthChanged(it.width) }
                    } else {
                        base
                    }
                }
                .graphicsLayer {
                    val activeSwipe = abs(horizontalSwipeOffsetPx()) > 0.5f
                    compositingStrategy = if (activeSwipe) CompositingStrategy.Offscreen else CompositingStrategy.Auto
                    clip = true
                }
                .drawWithCache {
                    val edgePx = 10.dp.toPx()
                    val edgeFrac = (edgePx / size.width.coerceAtLeast(1f)).coerceIn(0f, 0.3f)
                    val swipeMask = Brush.horizontalGradient(
                        0f to Color.Transparent,
                        edgeFrac to Color.Black,
                        1f - edgeFrac to Color.Black,
                        1f to Color.Transparent,
                    )
                    onDrawWithContent {
                        drawContent()
                        if (abs(horizontalSwipeOffsetPx()) > 0.5f && edgeFrac > 0f) {
                            drawRect(swipeMask, blendMode = BlendMode.DstIn)
                        }
                    }
                },
            contentAlignment = Alignment.CenterStart,
        ) {
            CompositionLocalProvider(LocalDensity provides textDensity) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .offset { IntOffset(horizontalSwipeOffsetPx().roundToInt(), 0) },
                    verticalArrangement = Arrangement.spacedBy(
                        MiniPlayerChromeSpec.TITLE_ARTIST_GAP_DP.dp,
                        Alignment.CenterVertically,
                    ),
                ) {
                    val baseEdgeFade = MiniPlayerChromeSpec.EXPANDED_EDGE_FADE_DP.dp
                    if (!interactive) {
                        AmFadingMarqueeText(
                            text = state.title,
                            style = titleStyle,
                            colorProducer = primaryInk,
                            edgeFadeWidth = baseEdgeFade,
                            edgeFadeWidthDpProvider = readEdgeFadeWidthDp,
                            enabled = marqueeEnabled,
                            resetKey = marqueeResetKey,
                            renderEdgeFade = renderMarqueeEdgeFade,
                        )
                        if (MiniPlayerChromeSpec.shouldShowArtist(state.artist, compactMode)) {
                            AmFadingMarqueeText(
                                text = state.artist,
                                style = artistStyle,
                                colorProducer = secondaryInk,
                                edgeFadeWidth = baseEdgeFade,
                                edgeFadeWidthDpProvider = readEdgeFadeWidthDp,
                                enabled = marqueeEnabled,
                                resetKey = marqueeResetKey,
                                renderEdgeFade = renderMarqueeEdgeFade,
                            )
                        }
                    } else {
                        val parentReduceMotion = LocalMochiReduceMotion.current
                        val effectiveReduceMotion: Boolean? =
                            if (!titleBlurTransitionEnabled) true else parentReduceMotion
                        CompositionLocalProvider(LocalMochiReduceMotion provides effectiveReduceMotion) {
                            MochiBlurCrossfade(
                                targetState = state.title,
                                transition = MochiBlurTransitions.Subtle,
                                contentAlignment = Alignment.CenterStart,
                                modifier = Modifier.fillMaxWidth(),
                            ) { animatedTitle ->
                                val isCurrentTitle = animatedTitle == state.title
                                AmFadingMarqueeText(
                                    text = animatedTitle,
                                    style = titleStyle,
                                    colorProducer = primaryInk,
                                    edgeFadeWidth = baseEdgeFade,
                                    edgeFadeWidthDpProvider = readEdgeFadeWidthDp,
                                    enabled = marqueeEnabled && isCurrentTitle,
                                    resetKey = marqueeResetKey,
                                    renderEdgeFade = renderMarqueeEdgeFade,
                                )
                            }
                            if (MiniPlayerChromeSpec.shouldShowArtist(state.artist, compactMode)) {
                                MochiBlurCrossfade(
                                    targetState = state.artist,
                                    transition = MochiBlurTransitions.Subtle,
                                    contentAlignment = Alignment.CenterStart,
                                    modifier = Modifier.fillMaxWidth(),
                                ) { animatedArtist ->
                                    val isCurrentArtist = animatedArtist == state.artist
                                    AmFadingMarqueeText(
                                        text = animatedArtist,
                                        style = artistStyle,
                                        colorProducer = secondaryInk,
                                        edgeFadeWidth = baseEdgeFade,
                                        edgeFadeWidthDpProvider = readEdgeFadeWidthDp,
                                        enabled = marqueeEnabled && isCurrentArtist,
                                        resetKey = marqueeResetKey,
                                        renderEdgeFade = renderMarqueeEdgeFade,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.width(MiniPlayerChromeSpec.TEXT_TO_CONTROLS_GAP_DP.dp))

        val actionButtonWidth = MiniPlayerChromeSpec.ACTION_BUTTON_SIZE_DP.dp
        val actionButtonHeight = MiniPlayerChromeSpec.ACTION_BUTTON_HIT_HEIGHT_DP.dp
        val playPauseIconSize = MiniPlayerChromeSpec.PLAY_PAUSE_ICON_SIZE_DP.dp
        val skipNextIconSize = MiniPlayerChromeSpec.SKIP_NEXT_ICON_SIZE_DP.dp

        Row(
            modifier = Modifier
                .fillMaxHeight()
                .then(if (interactive) Modifier.swallowMiniPlayerControlsGapTaps() else Modifier),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (state.isBuffering) {
                MiniPlayerBufferingSpinner(
                    colorProvider = primaryInk,
                    animate = animateBufferingSpinner,
                    modifier = Modifier.size(width = actionButtonWidth, height = actionButtonHeight),
                )
            } else if (interactive && onPlayPauseClick != null) {
                val playPauseDesc = androidx.compose.ui.res.stringResource(if (state.isPlaying) R.string.mini_player_pause else R.string.mini_player_play)
                MiniPlayerActionButton(
                    contentDescription = playPauseDesc, onClick = onPlayPauseClick,
                    modifier = Modifier.testTag("mini_player_play_pause")
                        .automationTargetHook(AutomationTargetHookSpec("mini_player.play_pause", label = playPauseDesc, onClick = onPlayPauseClick)),
                ) {
                    AmPlayPauseMorphIcon(
                        isPlaying = state.isPlaying,
                        size = playPauseIconSize,
                        tintProvider = primaryInk,
                        contentDescription = null,
                    )
                }
            } else {
                Box(
                    modifier = Modifier.size(width = actionButtonWidth, height = actionButtonHeight),
                    contentAlignment = Alignment.Center,
                ) {
                    AmPlayPauseMorphIcon(
                        isPlaying = state.isPlaying,
                        size = playPauseIconSize,
                        tintProvider = primaryInk,
                        contentDescription = null,
                    )
                }
            }

            if (showNextSlot) {
                // Continuous layout-phase collapsible Skip Next slot: measures the 5dp gap + 34dp
                // button at natural 1:1 width while exposing smoothly shrinking layout width in
                // lockstep with the capsule and fading/scaling out via Mochi-style alpha/scale
                // before the slot narrows, eliminating both discrete width snaps and icon squishing.
                Row(
                    modifier = Modifier
                        .fillMaxHeight()
                        .layout { measurable, constraints ->
                            val chrome = readCollapseChrome()
                            val natural = measurable.measure(
                                constraints.copy(minWidth = 0, maxWidth = androidx.compose.ui.unit.Constraints.Infinity),
                            )
                            val slotWidth = (natural.width * chrome.nextButtonWidthFraction)
                                .roundToInt()
                                .coerceIn(0, natural.width)
                            val offsetX = ((slotWidth - natural.width) * 0.5f).roundToInt()
                            layout(slotWidth, natural.height) {
                                if (chrome.nextButtonAlpha >= 0.999f && chrome.nextButtonScale >= 0.999f) {
                                    natural.place(offsetX, 0)
                                } else {
                                    natural.placeWithLayer(offsetX, 0) {
                                        alpha = chrome.nextButtonAlpha
                                        scaleX = chrome.nextButtonScale
                                        scaleY = chrome.nextButtonScale
                                        renderEffect = if (chrome.nextButtonBlurDp > 0.25f) {
                                            nextDissolveBlurPool.getOrNullForRadiusPx(
                                                radiusPx = chrome.nextButtonBlurDp.dp.toPx(),
                                                minRadiusPx = 0.5f,
                                            )
                                        } else {
                                            null
                                        }
                                        transformOrigin = TransformOrigin.Center
                                    }
                                }
                            }
                        },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // In-bounds gap absorber prevents Compose's 48dp minimumTouchTarget expansion on
                    // adjacent 34dp-wide Play/Next buttons from stealing taps aimed at the 5dp gap.
                    Box(
                        modifier = Modifier
                            .width(MiniPlayerChromeSpec.PLAY_TO_NEXT_GAP_DP.dp)
                            .fillMaxHeight()
                            .then(if (interactive) Modifier.swallowMiniPlayerControlsGapTaps() else Modifier),
                    )
                    val nextIconTint = ColorProducer {
                        MiniPlayerChromeSpec.resolveNextIconTint(
                            labelPrimary = primaryInk(),
                            hasNext = state.hasNext,
                        )
                    }
                    if (interactive && onNextClick != null) {
                        val nextDesc = androidx.compose.ui.res.stringResource(R.string.mini_player_next)
                        val nextEnabled = isNextInteractive && MiniPlayerChromeSpec.isNextButtonEnabled(state.hasNext)
                        MiniPlayerActionButton(
                            contentDescription = nextDesc, enabled = nextEnabled, onClick = onNextClick,
                            modifier = Modifier.testTag("mini_player_next")
                                .automationTargetHook(AutomationTargetHookSpec("mini_player.next", label = nextDesc, enabled = nextEnabled, onClick = onNextClick)),
                        ) {
                            AmSkipRibbonIcon(
                                forward = true,
                                triggerCount = nextTriggerCount,
                                size = skipNextIconSize,
                                tintProvider = nextIconTint,
                                contentDescription = null,
                            )
                        }
                    } else {
                        Box(
                            modifier = Modifier.size(width = actionButtonWidth, height = actionButtonHeight),
                            contentAlignment = Alignment.Center,
                        ) {
                            AmSkipRibbonIcon(
                                forward = true,
                                triggerCount = 0,
                                size = skipNextIconSize,
                                tintProvider = nextIconTint,
                                contentDescription = null,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MiniPlayerZeroCrossfadeArtwork(
    request: SubsonicCoverRequest?,
    contentDescription: String?,
    shape: Shape,
    modifier: Modifier = Modifier,
    placeholderContent: (@Composable () -> Unit)? = null,
) {
    val context = LocalContext.current
    val placeholderColor = AmTheme.colors.artworkPlaceholder
    val borderColor = AmTheme.colors.artworkBorder
    val liveCoverHolder = LocalNowPlayingLiveCoverPainterHolder.current
    val thumbRequest = remember(request) { MiniPlayerMorphEngine.resolveMiniPlayerCoverRequest(request) }
    val stableKey = thumbRequest?.stableCacheKey
    val syncCacheHit = remember(context, stableKey) {
        thumbRequest?.let { req -> runCatching { req.resolveMemoryCacheHit(context) }.getOrNull() }
    }
    val syncPainter = rememberLiveNowPlayingCoverPainter(
        context, thumbRequest, syncCacheHit?.image, liveCoverHolder, NowPlayingLiveCoverPainterHolder.PRIORITY_THUMBNAIL,
    )
    val isExactHit = syncCacheHit?.isExactTier == true && syncPainter != null
    var asyncLoaded by remember(context, stableKey) { mutableStateOf(false) }
    val imageRequest = remember(context, stableKey, isExactHit) {
        if (isExactHit || thumbRequest == null) null else thumbRequest.toCoilImageRequest(context = context, crossfadeMillis = 0)
    }

    Box(
        modifier = modifier
            .aspectRatio(1f)
            .clip(shape)
            .background(placeholderColor, shape)
            .drawWithCache {
                val outline = shape.createOutline(size, layoutDirection, this)
                val borderStroke = Stroke(width = 1.dp.toPx())
                onDrawWithContent {
                    drawContent()
                    drawOutline(
                        outline = outline,
                        color = borderColor,
                        style = borderStroke,
                    )
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        if (!isExactHit && syncPainter == null && !asyncLoaded && placeholderContent != null) {
            placeholderContent()
        }
        if (syncPainter != null && !asyncLoaded) {
            Image(
                painter = syncPainter,
                contentDescription = if (imageRequest == null) contentDescription else null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
        if (imageRequest != null) {
            AsyncImage(
                model = imageRequest,
                contentDescription = contentDescription,
                contentScale = ContentScale.Crop,
                onSuccess = { state ->
                    asyncLoaded = true
                    liveCoverHolder?.publish(thumbRequest?.artworkIdentityKey, state.painter, NowPlayingLiveCoverPainterHolder.PRIORITY_THUMBNAIL)
                },
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

@Composable
private fun MiniPlayerActionButton(
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable () -> Unit,
) {
    Box(
        modifier = modifier
            .size(
                width = MiniPlayerChromeSpec.ACTION_BUTTON_SIZE_DP.dp,
                height = MiniPlayerChromeSpec.ACTION_BUTTON_HIT_HEIGHT_DP.dp,
            )
            .clip(AmShapes.Pill)
            .liquidInteractiveGlass(
                onClick = onClick,
                shape = AmShapes.Pill,
                enabled = enabled,
                allowVerticalScrollYield = true,
                role = Role.Button,
                contentDescription = contentDescription,
            ),
        contentAlignment = Alignment.Center,
    ) {
        content()
    }
}

/**
 * Intercepts unconsumed tap releases in the `5dp` gap between Play/Pause and Skip Next so stray
 * taps never fall through to the parent `Row.clickable` and accidentally expand Now Playing, while
 * yielding drags past `touchSlop` to the parent bar for vertical expand and horizontal track skip.
 */
private fun Modifier.swallowMiniPlayerControlsGapTaps(): Modifier = pointerInput(Unit) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        val downPos = down.position
        var maxDist = 0f
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Main)
            val change = event.changes.firstOrNull { it.id == down.id } ?: break
            if (change.isConsumed) break
            val delta = change.position - downPos
            val dist = hypot(delta.x.toDouble(), delta.y.toDouble()).toFloat()
            if (dist > maxDist) maxDist = dist
            if (!change.pressed) {
                if (MiniPlayerGestureArbitration.shouldSwallowControlsGapTapOnUp(
                        isConsumed = change.isConsumed,
                        maxDistFromDownPx = maxDist,
                        touchSlopPx = viewConfiguration.touchSlop,
                    )
                ) {
                    change.consume()
                }
                break
            }
            if (maxDist >= viewConfiguration.touchSlop) {
                break
            }
        }
    }
}

@Composable
private fun MiniPlayerBufferingSpinner(
    colorProvider: ColorProducer,
    modifier: Modifier = Modifier,
    animate: Boolean = true,
) {
    val angleProvider: () -> Float = if (animate) {
        val transition = rememberInfiniteTransition(label = "mini_player_buffering")
        val angleState = transition.animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 850, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "mini_player_buffering_angle",
        )
        ({ angleState.value })
    } else {
        { 0f }
    }

    Box(
        modifier = modifier,
        contentAlignment = Alignment.Center,
    ) {
        Canvas(
            modifier = Modifier
                .size(18.dp)
                .graphicsLayer { rotationZ = angleProvider() },
        ) {
            val color = colorProvider()
            drawArc(
                color = color.copy(alpha = 0.25f),
                startAngle = 0f,
                sweepAngle = 360f,
                useCenter = false,
                style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round),
            )
            drawArc(
                color = color,
                startAngle = -90f,
                sweepAngle = 110f,
                useCenter = false,
                style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round),
            )
        }
    }
}

private class MiniPlayerBoundsRef(
    var rect: Rect = Rect.Zero,
    var coords: LayoutCoordinates? = null,
)

private fun boundsDifferSignificantly(a: Rect, b: Rect, tolerancePx: Float = 1f): Boolean {
    if (a == Rect.Zero) return b != Rect.Zero
    return abs(a.left - b.left) >= tolerancePx ||
        abs(a.top - b.top) >= tolerancePx ||
        abs(a.right - b.right) >= tolerancePx ||
        abs(a.bottom - b.bottom) >= tolerancePx
}
