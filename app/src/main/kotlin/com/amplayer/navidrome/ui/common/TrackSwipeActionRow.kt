package com.amplayer.navidrome.ui.common

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.core.designsystem.components.AmIcons
import com.amplayer.navidrome.core.designsystem.components.rememberAmHaptics
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import com.amplayer.navidrome.core.designsystem.theme.LocalAmMotionConfig
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Pure gesture arbitration, rubber-band mapping, and threshold state machine for bidirectional
 * track row swipe actions:
 * - Swipe right (`offsetX > 0`): Play Next (`AmIcons.PlayNextQueue`)
 * - Swipe left (`offsetX < 0`): Play Later (`AmIcons.PlayLaterQueue`)
 */
internal object TrackSwipeActionMath {
    const val LEFT_EDGE_GUARD_DP: Float = 24f
    const val TRIGGER_THRESHOLD_DP: Float = 72f
    const val ACTION_SLOT_WIDTH_DP: Float = 68f
    const val MAX_OVERSWIPE_DP: Float = 36f
    const val ICON_SIZE_DP: Float = 22f
    const val HORIZONTAL_LOCK_RATIO: Float = 1.25f
    const val SWIPE_SPRING_DAMPING: Float = 0.82f
    const val SWIPE_SPRING_STIFFNESS: Float = 480f

    enum class SwipeDirection {
        NONE,
        PLAY_NEXT,
        PLAY_LATER,
    }

    enum class GestureLockDecision {
        UNDECIDED,
        LOCK_HORIZONTAL,
        YIELD,
    }

    @Immutable
    data class RevealVisuals(
        val iconAlpha: Float,
        val iconScale: Float,
        val iconTranslationXPx: Float,
        val isArmed: Boolean,
    )

    /**
     * Arbitrates between horizontal track swipe, vertical list scrolling, and left-edge system/page
     * back gestures (`downX < leftEdgeGuardPx` always yields right-swipes to navigation).
     */
    fun evaluateGestureLock(
        downX: Float,
        leftEdgeGuardPx: Float,
        totalDxPx: Float,
        totalDyPx: Float,
        touchSlopPx: Float,
        enablePlayNext: Boolean,
        enablePlayLater: Boolean,
    ): GestureLockDecision {
        if (!totalDxPx.isFinite() || !totalDyPx.isFinite()) return GestureLockDecision.YIELD
        val absX = abs(totalDxPx)
        val absY = abs(totalDyPx)
        val slop = touchSlopPx.coerceAtLeast(1f)

        if (absX < slop && absY < slop) {
            return GestureLockDecision.UNDECIDED
        }
        if (absY >= slop && absY * HORIZONTAL_LOCK_RATIO >= absX) {
            return GestureLockDecision.YIELD
        }
        if (absX >= slop && absX > absY * HORIZONTAL_LOCK_RATIO) {
            if (totalDxPx > 0f) {
                val safeGuard = leftEdgeGuardPx.coerceAtLeast(0f)
                if (!enablePlayNext || (downX.isFinite() && downX < safeGuard)) {
                    return GestureLockDecision.YIELD
                }
                return GestureLockDecision.LOCK_HORIZONTAL
            }
            if (totalDxPx < 0f) {
                if (!enablePlayLater) {
                    return GestureLockDecision.YIELD
                }
                return GestureLockDecision.LOCK_HORIZONTAL
            }
        }
        return GestureLockDecision.UNDECIDED
    }

    fun initialDragDeltaAfterLock(
        totalDxPx: Float,
        touchSlopPx: Float,
    ): Float {
        if (!totalDxPx.isFinite()) return 0f
        val slop = touchSlopPx.coerceAtLeast(0f)
        return when {
            totalDxPx > 0f -> (totalDxPx - slop).coerceAtLeast(0f)
            totalDxPx < 0f -> (totalDxPx + slop).coerceAtMost(0f)
            else -> 0f
        }
    }

    /**
     * Maps raw horizontal drag displacement into finger-locked visual translation with 1:1 tracking
     * inside `[-triggerThresholdPx, +triggerThresholdPx]` and smooth asymptotic damping beyond it.
     */
    fun mapRawOffsetToVisualPx(
        rawOffsetPx: Float,
        triggerThresholdPx: Float,
        maxOverswipePx: Float,
        enablePlayNext: Boolean,
        enablePlayLater: Boolean,
    ): Float {
        if (!rawOffsetPx.isFinite() || !triggerThresholdPx.isFinite() || triggerThresholdPx <= 0f) {
            return 0f
        }
        if (rawOffsetPx > 0f && !enablePlayNext) return 0f
        if (rawOffsetPx < 0f && !enablePlayLater) return 0f

        val absRaw = abs(rawOffsetPx)
        if (absRaw <= triggerThresholdPx) return rawOffsetPx

        val safeOverswipe = if (maxOverswipePx.isFinite()) maxOverswipePx.coerceAtLeast(0f) else 0f
        val dampedMagnitude = if (safeOverswipe <= 0f) {
            triggerThresholdPx
        } else {
            val excess = absRaw - triggerThresholdPx
            triggerThresholdPx + safeOverswipe * (excess / (excess + safeOverswipe * 1.8f))
        }
        return if (rawOffsetPx > 0f) dampedMagnitude else -dampedMagnitude
    }

    /**
     * Evaluates which swipe action is currently armed (or would fire on release).
     * Sliding past threshold and retreating back inside threshold cleanly disarms (`NONE`).
     */
    fun evaluateArmedDirection(
        offsetPx: Float,
        triggerThresholdPx: Float,
    ): SwipeDirection {
        if (!offsetPx.isFinite() || !triggerThresholdPx.isFinite() || triggerThresholdPx <= 0f) {
            return SwipeDirection.NONE
        }
        return when {
            offsetPx >= triggerThresholdPx -> SwipeDirection.PLAY_NEXT
            offsetPx <= -triggerThresholdPx -> SwipeDirection.PLAY_LATER
            else -> SwipeDirection.NONE
        }
    }

    fun computeRevealVisuals(
        offsetPx: Float,
        triggerThresholdPx: Float,
        direction: SwipeDirection,
    ): RevealVisuals {
        if (!offsetPx.isFinite() || !triggerThresholdPx.isFinite() || triggerThresholdPx <= 0f) {
            return RevealVisuals(
                iconAlpha = 0f,
                iconScale = 0.76f,
                iconTranslationXPx = 0f,
                isArmed = false,
            )
        }
        val activeTravel = when (direction) {
            SwipeDirection.PLAY_NEXT -> offsetPx.coerceAtLeast(0f)
            SwipeDirection.PLAY_LATER -> (-offsetPx).coerceAtLeast(0f)
            SwipeDirection.NONE -> 0f
        }
        if (activeTravel <= 0f) {
            return RevealVisuals(
                iconAlpha = 0f,
                iconScale = 0.76f,
                iconTranslationXPx = 0f,
                isArmed = false,
            )
        }
        val progress = (activeTravel / triggerThresholdPx).coerceIn(0f, 1f)
        val alpha = ((progress - 0.14f) / 0.62f).coerceIn(0f, 1f)
        val scale = 0.78f + 0.22f * progress
        val shiftMag = (1f - progress) * (triggerThresholdPx * 0.18f)
        val shiftX = when (direction) {
            SwipeDirection.PLAY_NEXT -> -shiftMag
            SwipeDirection.PLAY_LATER -> shiftMag
            SwipeDirection.NONE -> 0f
        }
        return RevealVisuals(
            iconAlpha = alpha,
            iconScale = scale,
            iconTranslationXPx = shiftX,
            isArmed = activeTravel >= triggerThresholdPx,
        )
    }
}

@Stable
private class TrackSwipeRowState(
    private val scope: CoroutineScope,
) {
    private val animOffset = Animatable(0f)
    private val liveDragOffsetPx = mutableFloatStateOf(0f)
    private val useLiveDragOffset = mutableStateOf(false)
    private var settleGeneration: Long = 0L
    private var settleJob: Job? = null

    fun currentOffsetPx(): Float =
        if (useLiveDragOffset.value) liveDragOffsetPx.floatValue else animOffset.value

    fun beginDrag(): Float {
        val startOffset = currentOffsetPx()
        settleGeneration += 1L
        val previousJob = settleJob
        settleJob = null
        previousJob?.cancel()
        liveDragOffsetPx.floatValue = startOffset
        useLiveDragOffset.value = true
        return startOffset
    }

    fun updateDragOffset(offsetPx: Float) {
        liveDragOffsetPx.floatValue = offsetPx
    }

    fun settleToRest(stiffness: Float) {
        val fromPx = currentOffsetPx()
        val generation = ++settleGeneration
        val previousJob = settleJob
        settleJob = null
        previousJob?.cancel()

        liveDragOffsetPx.floatValue = fromPx
        useLiveDragOffset.value = true

        settleJob = scope.launch {
            animOffset.snapTo(fromPx)
            if (settleGeneration != generation) return@launch
            useLiveDragOffset.value = false
            if (abs(fromPx) > 0.5f) {
                animOffset.animateTo(
                    targetValue = 0f,
                    animationSpec = spring(
                        dampingRatio = TrackSwipeActionMath.SWIPE_SPRING_DAMPING,
                        stiffness = stiffness,
                    ),
                )
            } else {
                animOffset.snapTo(0f)
            }
        }
    }
}

/**
 * Reusable 120Hz bidirectional swipe-to-enqueue track row:
 * - Swipe left (`offsetX < 0`): reveals [AmIcons.PlayLaterQueue] on the trailing edge and invokes
 *   [onPlayLater] upon release past threshold, then smoothly springs back.
 * - Swipe right (`offsetX > 0`): reveals [AmIcons.PlayNextQueue] on the leading edge and invokes
 *   [onPlayNext] upon release past threshold, then smoothly springs back.
 * - Guards the leading `24dp` edge so system/parallax back gestures are never obstructed.
 */
@Composable
internal fun TrackSwipeActionRow(
    itemKey: String,
    onPlayNext: (() -> Unit)?,
    onPlayLater: (() -> Unit)?,
    modifier: Modifier = Modifier,
    idleIconTint: Color = AmTheme.colors.labelPrimary.copy(alpha = 0.72f),
    armedIconTint: Color = AmTheme.colors.brandPrimary,
    armedBadgeColor: Color = armedIconTint.copy(alpha = 0.16f),
    content: @Composable () -> Unit,
) {
    val density = LocalDensity.current
    val viewConfig = LocalViewConfiguration.current
    val motionConfig = LocalAmMotionConfig.current
    val haptics = rememberAmHaptics()
    val scope = rememberCoroutineScope()

    val leftEdgeGuardPx = with(density) { TrackSwipeActionMath.LEFT_EDGE_GUARD_DP.dp.toPx() }
    val triggerThresholdPx = with(density) { TrackSwipeActionMath.TRIGGER_THRESHOLD_DP.dp.toPx() }
    val maxOverswipePx = with(density) { TrackSwipeActionMath.MAX_OVERSWIPE_DP.dp.toPx() }
    val stiffness = motionConfig.effectiveStiffness(TrackSwipeActionMath.SWIPE_SPRING_STIFFNESS)

    val rowState = remember(itemKey) { TrackSwipeRowState(scope) }

    val latestOnPlayNext by rememberUpdatedState(onPlayNext)
    val latestOnPlayLater by rememberUpdatedState(onPlayLater)
    val latestStiffness by rememberUpdatedState(stiffness)
    val enablePlayNext = onPlayNext != null
    val enablePlayLater = onPlayLater != null
    val latestEnablePlayNext by rememberUpdatedState(enablePlayNext)
    val latestEnablePlayLater by rememberUpdatedState(enablePlayLater)

    val armedDirection by remember(itemKey, triggerThresholdPx) {
        derivedStateOf {
            TrackSwipeActionMath.evaluateArmedDirection(
                offsetPx = rowState.currentOffsetPx(),
                triggerThresholdPx = triggerThresholdPx,
            )
        }
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .clipToBounds()
            .pointerInput(itemKey) {
                val touchSlopPx = viewConfig.touchSlop
                awaitEachGesture {
                    val down = awaitFirstDown(
                        requireUnconsumed = false,
                        pass = PointerEventPass.Initial,
                    )
                    if (!latestEnablePlayNext && !latestEnablePlayLater) return@awaitEachGesture

                    val pointerId = down.id
                    val downX = down.position.x
                    var totalDx = 0f
                    var totalDy = 0f
                    var horizontalLocked = false
                    var rawOffsetPx = 0f
                    var lastArmed = TrackSwipeActionMath.SwipeDirection.NONE
                    var settled = false

                    try {
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            val change = event.changes.firstOrNull { it.id == pointerId } ?: break

                            if (!change.pressed) {
                                if (horizontalLocked) {
                                    change.consume()
                                    val releaseAction = TrackSwipeActionMath.evaluateArmedDirection(
                                        offsetPx = rowState.currentOffsetPx(),
                                        triggerThresholdPx = triggerThresholdPx,
                                    )
                                    when (releaseAction) {
                                        TrackSwipeActionMath.SwipeDirection.PLAY_NEXT -> {
                                            haptics.confirm()
                                            latestOnPlayNext?.invoke()
                                        }
                                        TrackSwipeActionMath.SwipeDirection.PLAY_LATER -> {
                                            haptics.confirm()
                                            latestOnPlayLater?.invoke()
                                        }
                                        TrackSwipeActionMath.SwipeDirection.NONE -> Unit
                                    }
                                    rowState.settleToRest(latestStiffness)
                                    settled = true
                                }
                                break
                            }

                            if (!horizontalLocked && change.isConsumed) {
                                break
                            }

                            val delta = change.positionChange()
                            if (!horizontalLocked) {
                                totalDx += delta.x
                                totalDy += delta.y
                                when (
                                    TrackSwipeActionMath.evaluateGestureLock(
                                        downX = downX,
                                        leftEdgeGuardPx = leftEdgeGuardPx,
                                        totalDxPx = totalDx,
                                        totalDyPx = totalDy,
                                        touchSlopPx = touchSlopPx,
                                        enablePlayNext = latestEnablePlayNext,
                                        enablePlayLater = latestEnablePlayLater,
                                    )
                                ) {
                                    TrackSwipeActionMath.GestureLockDecision.UNDECIDED -> Unit
                                    TrackSwipeActionMath.GestureLockDecision.YIELD -> break
                                    TrackSwipeActionMath.GestureLockDecision.LOCK_HORIZONTAL -> {
                                        horizontalLocked = true
                                        val startOffset = rowState.beginDrag()
                                        rawOffsetPx = startOffset + TrackSwipeActionMath.initialDragDeltaAfterLock(
                                            totalDxPx = totalDx,
                                            touchSlopPx = touchSlopPx,
                                        )
                                        change.consume()
                                        val visualOffset = TrackSwipeActionMath.mapRawOffsetToVisualPx(
                                            rawOffsetPx = rawOffsetPx,
                                            triggerThresholdPx = triggerThresholdPx,
                                            maxOverswipePx = maxOverswipePx,
                                            enablePlayNext = latestEnablePlayNext,
                                            enablePlayLater = latestEnablePlayLater,
                                        )
                                        rowState.updateDragOffset(visualOffset)
                                        val armedNow = TrackSwipeActionMath.evaluateArmedDirection(
                                            offsetPx = visualOffset,
                                            triggerThresholdPx = triggerThresholdPx,
                                        )
                                        if (armedNow != lastArmed) {
                                            if (armedNow != TrackSwipeActionMath.SwipeDirection.NONE) {
                                                haptics.segmentTick()
                                            }
                                            lastArmed = armedNow
                                        }
                                    }
                                }
                            } else {
                                change.consume()
                                if (delta.x != 0f) {
                                    rawOffsetPx += delta.x
                                    val visualOffset = TrackSwipeActionMath.mapRawOffsetToVisualPx(
                                        rawOffsetPx = rawOffsetPx,
                                        triggerThresholdPx = triggerThresholdPx,
                                        maxOverswipePx = maxOverswipePx,
                                        enablePlayNext = latestEnablePlayNext,
                                        enablePlayLater = latestEnablePlayLater,
                                    )
                                    rowState.updateDragOffset(visualOffset)
                                    val armedNow = TrackSwipeActionMath.evaluateArmedDirection(
                                        offsetPx = visualOffset,
                                        triggerThresholdPx = triggerThresholdPx,
                                    )
                                    if (armedNow != lastArmed) {
                                        if (armedNow != TrackSwipeActionMath.SwipeDirection.NONE) {
                                            haptics.segmentTick()
                                        }
                                        lastArmed = armedNow
                                    }
                                }
                            }
                        }
                    } finally {
                        if (horizontalLocked && !settled) {
                            rowState.settleToRest(latestStiffness)
                        }
                    }
                }
            },
    ) {
        if (enablePlayNext) {
            TrackSwipeIconRevealLayer(
                icon = AmIcons.PlayNextQueue,
                direction = TrackSwipeActionMath.SwipeDirection.PLAY_NEXT,
                isArmed = armedDirection == TrackSwipeActionMath.SwipeDirection.PLAY_NEXT,
                triggerThresholdPx = triggerThresholdPx,
                idleTint = idleIconTint,
                armedTint = armedIconTint,
                armedBadgeColor = armedBadgeColor,
                offsetProvider = { rowState.currentOffsetPx() },
                modifier = Modifier.matchParentSize(),
            )
        }
        if (enablePlayLater) {
            TrackSwipeIconRevealLayer(
                icon = AmIcons.PlayLaterQueue,
                direction = TrackSwipeActionMath.SwipeDirection.PLAY_LATER,
                isArmed = armedDirection == TrackSwipeActionMath.SwipeDirection.PLAY_LATER,
                triggerThresholdPx = triggerThresholdPx,
                idleTint = idleIconTint,
                armedTint = armedIconTint,
                armedBadgeColor = armedBadgeColor,
                offsetProvider = { rowState.currentOffsetPx() },
                modifier = Modifier.matchParentSize(),
            )
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .graphicsLayer {
                    translationX = rowState.currentOffsetPx()
                },
        ) {
            content()
        }
    }
}

@Composable
private fun TrackSwipeIconRevealLayer(
    icon: ImageVector,
    direction: TrackSwipeActionMath.SwipeDirection,
    isArmed: Boolean,
    triggerThresholdPx: Float,
    idleTint: Color,
    armedTint: Color,
    armedBadgeColor: Color,
    offsetProvider: () -> Float,
    modifier: Modifier = Modifier,
) {
    val iconTint by animateColorAsState(
        targetValue = if (isArmed) armedTint else idleTint,
        animationSpec = spring(dampingRatio = 0.86f, stiffness = 560f),
        label = "track_swipe_icon_tint",
    )
    val badgeBg by animateColorAsState(
        targetValue = if (isArmed) armedBadgeColor else Color.Transparent,
        animationSpec = spring(dampingRatio = 0.86f, stiffness = 560f),
        label = "track_swipe_badge_bg",
    )
    val armedScale = animateFloatAsState(
        targetValue = if (isArmed) 1.15f else 1f,
        animationSpec = spring(dampingRatio = 0.72f, stiffness = 560f),
        label = "track_swipe_armed_scale",
    )

    val alignment = when (direction) {
        TrackSwipeActionMath.SwipeDirection.PLAY_NEXT -> Alignment.CenterStart
        TrackSwipeActionMath.SwipeDirection.PLAY_LATER -> Alignment.CenterEnd
        TrackSwipeActionMath.SwipeDirection.NONE -> Alignment.Center
    }

    Box(
        modifier = modifier.drawWithContent {
            val offsetX = offsetProvider()
            when (direction) {
                TrackSwipeActionMath.SwipeDirection.PLAY_NEXT -> {
                    val revealRight = offsetX.coerceIn(0f, size.width)
                    if (revealRight > 0.5f) {
                        clipRect(left = 0f, top = 0f, right = revealRight, bottom = size.height) {
                            this@drawWithContent.drawContent()
                        }
                    }
                }
                TrackSwipeActionMath.SwipeDirection.PLAY_LATER -> {
                    val revealLeft = (size.width + offsetX).coerceIn(0f, size.width)
                    if (revealLeft < size.width - 0.5f) {
                        clipRect(left = revealLeft, top = 0f, right = size.width, bottom = size.height) {
                            this@drawWithContent.drawContent()
                        }
                    }
                }
                TrackSwipeActionMath.SwipeDirection.NONE -> Unit
            }
        },
        contentAlignment = alignment,
    ) {
        Box(
            modifier = Modifier
                .width(TrackSwipeActionMath.ACTION_SLOT_WIDTH_DP.dp)
                .fillMaxHeight(),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .graphicsLayer {
                        val visuals = TrackSwipeActionMath.computeRevealVisuals(
                            offsetPx = offsetProvider(),
                            triggerThresholdPx = triggerThresholdPx,
                            direction = direction,
                        )
                        val totalScale = visuals.iconScale * armedScale.value
                        alpha = visuals.iconAlpha
                        scaleX = totalScale
                        scaleY = totalScale
                        translationX = visuals.iconTranslationXPx
                    }
                    .background(badgeBg, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Image(
                    painter = rememberVectorPainter(icon),
                    contentDescription = null,
                    colorFilter = ColorFilter.tint(iconTint),
                    modifier = Modifier.size(TrackSwipeActionMath.ICON_SIZE_DP.dp),
                )
            }
        }
    }
}
