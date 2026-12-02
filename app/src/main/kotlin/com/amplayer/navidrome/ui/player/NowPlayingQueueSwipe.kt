package com.amplayer.navidrome.ui.player

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.core.designsystem.theme.LocalAmMotionConfig
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Calibrated proportions for the three icon-only queue mode capsules (Shuffle / Repeat / Autoplay)
 * so each icon sits optically centered with Apple Music-balanced negative space and touch targets.
 */
internal object QueueModePillMetrics {
    const val PILL_HEIGHT_DP: Float = 42f
    const val PILL_SPACING_DP: Float = 12f
    const val ICON_SIZE_DP: Float = 22f
    /** Slight optical upsize for the wide horizontal infinity glyph to match Shuffle/Repeat mass. */
    const val INFINITY_ICON_SIZE_DP: Float = 23f
}

/**
 * Pure geometry, gesture lock, rubber-band drag, and snap-threshold math for Apple-style
 * swipe-left queue item removal.
 */
internal object QueueSwipeRevealMath {
    const val REVEAL_WIDTH_DP: Float = 64f
    const val MAX_OVERSWIPE_DP: Float = 28f
    const val TRASH_ICON_SIZE_DP: Float = 22f
    const val OPEN_THRESHOLD_FRACTION: Float = 0.42f
    const val FLING_VELOCITY_THRESHOLD_DP_PER_SEC: Float = 280f
    const val MAX_INITIAL_SPRING_VELOCITY_DP_PER_SEC: Float = 2200f
    const val HORIZONTAL_LOCK_RATIO: Float = 1.25f
    const val INTERACTIVE_REVEAL_FRACTION: Float = 0.45f
    const val SWIPE_SPRING_DAMPING: Float = 0.86f
    const val SWIPE_SPRING_STIFFNESS: Float = 460f

    enum class GestureLockDecision {
        UNDECIDED,
        LOCK_HORIZONTAL,
        YIELD_VERTICAL,
    }

    @Immutable
    data class ActionVisuals(
        val revealFraction: Float,
        val iconAlpha: Float,
        val iconScale: Float,
        val iconTranslationXPx: Float,
        val isInteractive: Boolean,
    )

    /**
     * Resolves whether pointer travel since touch-down should lock horizontal swipe, yield to
     * vertical `LazyColumn` scrolling, or wait for more travel.
     *
     * Swiping right on an already-closed row yields immediately so parent/system back gestures
     * and vertical scrolling are never obstructed.
     */
    fun evaluateGestureLock(
        totalDxPx: Float,
        totalDyPx: Float,
        touchSlopPx: Float,
        isCurrentlyOpen: Boolean,
    ): GestureLockDecision {
        val absX = abs(totalDxPx)
        val absY = abs(totalDyPx)
        val slop = touchSlopPx.coerceAtLeast(1f)

        if (absX < slop && absY < slop) {
            return GestureLockDecision.UNDECIDED
        }
        if (absY >= slop && absY * HORIZONTAL_LOCK_RATIO >= absX) {
            return GestureLockDecision.YIELD_VERTICAL
        }
        if (absX >= slop && absX > absY * HORIZONTAL_LOCK_RATIO) {
            if (!isCurrentlyOpen && totalDxPx > 0f) {
                return GestureLockDecision.YIELD_VERTICAL
            }
            return GestureLockDecision.LOCK_HORIZONTAL
        }
        return GestureLockDecision.UNDECIDED
    }

    /**
     * Subtracts [touchSlopPx] along the swipe direction on the frame horizontal lock engages so
     * the row begins gliding smoothly from its resting offset instead of snapping by a full slop.
     */
    fun initialDragDeltaAfterLock(
        totalDxPx: Float,
        touchSlopPx: Float,
    ): Float {
        if (!totalDxPx.isFinite()) return 0f
        val slop = touchSlopPx.coerceAtLeast(0f)
        return when {
            totalDxPx < 0f -> (totalDxPx + slop).coerceAtMost(0f)
            totalDxPx > 0f -> (totalDxPx - slop).coerceAtLeast(0f)
            else -> 0f
        }
    }

    /**
     * Maps raw accumulated horizontal offset (from resting `0f`) into a finger-locked display
     * translation with a hard right clamp at `0f` and smooth asymptotic rubber-band damping
     * beyond `-revealWidthPx`.
     */
    fun mapRawOffsetToVisualPx(
        rawOffsetPx: Float,
        revealWidthPx: Float,
        maxOverswipePx: Float,
    ): Float {
        if (!rawOffsetPx.isFinite() || revealWidthPx <= 0f) return 0f
        if (rawOffsetPx >= 0f) return 0f
        if (rawOffsetPx >= -revealWidthPx) return rawOffsetPx

        val safeMaxOverswipe = maxOverswipePx.coerceAtLeast(0f)
        if (safeMaxOverswipe <= 0f) return -revealWidthPx

        val excess = (-rawOffsetPx) - revealWidthPx
        val damped = safeMaxOverswipe * (excess / (excess + safeMaxOverswipe * 2.5f))
        return -(revealWidthPx + damped)
    }

    /**
     * Decides whether releasing a swipe at [currentOffsetPx] with horizontal release velocity
     * [velocityPxPerSec] (negative = swiping left) should snap open (`true`) or closed (`false`).
     */
    fun shouldSnapOpen(
        currentOffsetPx: Float,
        velocityPxPerSec: Float,
        revealWidthPx: Float,
        flingThresholdPxPerSec: Float,
        openThresholdFraction: Float = OPEN_THRESHOLD_FRACTION,
    ): Boolean {
        if (!currentOffsetPx.isFinite() || revealWidthPx <= 0f) return false
        val safeFling = flingThresholdPxPerSec.coerceAtLeast(1f)
        val safeVel = if (velocityPxPerSec.isFinite()) velocityPxPerSec else 0f

        if (safeVel <= -safeFling) return true
        if (safeVel >= safeFling) return false
        return (-currentOffsetPx) >= revealWidthPx * openThresholdFraction.coerceIn(0.05f, 0.95f)
    }

    /**
     * Computes draw-phase visual parameters for the minimalist outline trash button from the
     * foreground row's current horizontal translation.
     */
    fun computeActionVisuals(
        offsetPx: Float,
        revealWidthPx: Float,
        maxOverswipePx: Float,
    ): ActionVisuals {
        if (!offsetPx.isFinite() || revealWidthPx <= 0f || offsetPx >= 0f) {
            return ActionVisuals(
                revealFraction = 0f,
                iconAlpha = 0f,
                iconScale = 0.76f,
                iconTranslationXPx = revealWidthPx.coerceAtLeast(0f) * 0.22f,
                isInteractive = false,
            )
        }
        val revealedPx = -offsetPx
        val rawFraction = revealedPx / revealWidthPx
        val clamped = rawFraction.coerceIn(0f, 1f)
        val overswipeFraction = if (maxOverswipePx > 0f && revealedPx > revealWidthPx) {
            ((revealedPx - revealWidthPx) / maxOverswipePx).coerceIn(0f, 1f)
        } else {
            0f
        }

        val alpha = ((clamped - 0.14f) / 0.62f).coerceIn(0f, 1f)
        val scale = 0.76f + 0.24f * clamped + 0.06f * overswipeFraction
        val shiftX = (1f - clamped) * (revealWidthPx * 0.22f)
        return ActionVisuals(
            revealFraction = rawFraction,
            iconAlpha = alpha,
            iconScale = scale,
            iconTranslationXPx = shiftX,
            isInteractive = rawFraction >= INTERACTIVE_REVEAL_FRACTION,
        )
    }

    /**
     * Decides whether an external open/close state change (e.g. `LaunchedEffect(isSwipeOpen)`)
     * should launch a new spring to [desiredTargetPx], preserving any in-flight fling velocity
     * already settling toward the same target while honoring immediate interruptions like `closeAll()`.
     */
    fun shouldStartExternalSettle(
        isUserDragging: Boolean,
        currentOffsetPx: Float,
        activeSettleTargetPx: Float?,
        desiredTargetPx: Float,
    ): Boolean {
        if (isUserDragging) return false
        if (activeSettleTargetPx != null && abs(activeSettleTargetPx - desiredTargetPx) <= 0.5f) {
            return false
        }
        if (activeSettleTargetPx == null && abs(currentOffsetPx - desiredTargetPx) <= 0.5f) {
            return false
        }
        return true
    }
}

/**
 * Pure immutable single-open-row state machine for the queue swipe-to-delete controller.
 */
@Immutable
internal data class QueueSwipeState(
    val openItemId: String? = null,
    val swipingItemId: String? = null,
) {
    val hasOpenRow: Boolean get() = openItemId != null

    fun isItemOpen(itemId: String): Boolean = openItemId == itemId

    fun onSwipeStart(itemId: String): QueueSwipeState = copy(
        openItemId = if (openItemId == itemId) openItemId else null,
        swipingItemId = itemId,
    )

    fun onSwipeSettled(itemId: String, snappedOpen: Boolean): QueueSwipeState {
        val nextSwiping = if (swipingItemId == itemId) null else swipingItemId
        val nextOpen = when {
            snappedOpen -> itemId
            openItemId == itemId -> null
            else -> openItemId
        }
        return copy(openItemId = nextOpen, swipingItemId = nextSwiping)
    }

    fun onItemDeleted(itemId: String): QueueSwipeState = copy(
        openItemId = if (openItemId == itemId) null else openItemId,
        swipingItemId = if (swipingItemId == itemId) null else swipingItemId,
    )

    fun closeAll(): QueueSwipeState = QueueSwipeState(openItemId = null, swipingItemId = null)

    fun pruneMissing(validItemIds: Collection<String>): QueueSwipeState {
        val nextOpen = openItemId?.takeIf { it in validItemIds }
        val nextSwiping = swipingItemId?.takeIf { it in validItemIds }
        return if (nextOpen == openItemId && nextSwiping == swipingItemId) {
            this
        } else {
            QueueSwipeState(openItemId = nextOpen, swipingItemId = nextSwiping)
        }
    }
}

/**
 * Compose state holder coordinating single-open-row swipe state across all rows in
 * [NowPlayingQueueView].
 */
@Stable
internal class QueueSwipeCoordinator {
    var state by mutableStateOf(QueueSwipeState())
        private set

    val openItemId: String? get() = state.openItemId
    val hasOpenRow: Boolean get() = state.hasOpenRow

    fun isItemOpen(itemId: String): Boolean = state.isItemOpen(itemId)

    fun onSwipeStart(itemId: String) {
        state = state.onSwipeStart(itemId)
    }

    fun onSwipeSettled(itemId: String, snappedOpen: Boolean) {
        state = state.onSwipeSettled(itemId, snappedOpen)
    }

    fun onItemDeleted(itemId: String) {
        state = state.onItemDeleted(itemId)
    }

    fun closeAll() {
        if (state.openItemId != null || state.swipingItemId != null) {
            state = state.closeAll()
        }
    }

    fun pruneMissing(validItemIds: Collection<String>) {
        val next = state.pruneMissing(validItemIds)
        if (next != state) {
            state = next
        }
    }
}

@Composable
internal fun rememberQueueSwipeCoordinator(): QueueSwipeCoordinator =
    remember { QueueSwipeCoordinator() }

/**
 * Per-row 120Hz swipe translation holder keyed strictly by `queueItemId`.
 * During active finger dragging, writes go synchronously to [liveDragOffsetPx] (zero coroutine
 * allocation, zero recomposition); on release, hands off seamlessly to [animOffset] spring settle
 * while preserving fling velocity against concurrent `LaunchedEffect` state synchronization.
 */
@Stable
internal class QueueSwipeRowState(
    private val scope: CoroutineScope,
) {
    private val animOffset = Animatable(0f)
    private val liveDragOffsetPx = mutableFloatStateOf(0f)
    private val useLiveDragOffset = mutableStateOf(false)
    private var isUserDragging: Boolean = false
    private var activeSettleTargetPx: Float? = null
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
        activeSettleTargetPx = null
        isUserDragging = true
        liveDragOffsetPx.floatValue = startOffset
        useLiveDragOffset.value = true
        return startOffset
    }

    fun updateDragOffset(offsetPx: Float) {
        liveDragOffsetPx.floatValue = offsetPx
    }

    fun settleTo(
        targetPx: Float,
        initialVelocityPxPerSec: Float,
        stiffness: Float,
    ) {
        val fromPx = currentOffsetPx()
        val generation = ++settleGeneration
        val previousJob = settleJob
        settleJob = null
        previousJob?.cancel()

        isUserDragging = false
        activeSettleTargetPx = targetPx
        liveDragOffsetPx.floatValue = fromPx
        useLiveDragOffset.value = true

        settleJob = scope.launch {
            try {
                animOffset.snapTo(fromPx)
                if (settleGeneration != generation) return@launch
                useLiveDragOffset.value = false
                if (abs(fromPx - targetPx) > 0.5f || abs(initialVelocityPxPerSec) > 10f) {
                    animOffset.animateTo(
                        targetValue = targetPx,
                        initialVelocity = initialVelocityPxPerSec,
                        animationSpec = spring(
                            dampingRatio = QueueSwipeRevealMath.SWIPE_SPRING_DAMPING,
                            stiffness = stiffness,
                        ),
                    )
                } else {
                    animOffset.snapTo(targetPx)
                }
            } finally {
                if (settleGeneration == generation) {
                    activeSettleTargetPx = null
                }
            }
        }
    }

    fun syncExternalTarget(
        targetPx: Float,
        stiffness: Float,
    ) {
        if (
            QueueSwipeRevealMath.shouldStartExternalSettle(
                isUserDragging = isUserDragging,
                currentOffsetPx = currentOffsetPx(),
                activeSettleTargetPx = activeSettleTargetPx,
                desiredTargetPx = targetPx,
            )
        ) {
            settleTo(
                targetPx = targetPx,
                initialVelocityPxPerSec = 0f,
                stiffness = stiffness,
            )
        }
    }
}

@Composable
internal fun rememberQueueSwipeRowState(
    itemKey: String,
    isSwipeOpen: Boolean,
    revealWidthPx: Float,
): QueueSwipeRowState {
    val scope = rememberCoroutineScope()
    val motionConfig = LocalAmMotionConfig.current
    val rowState = remember(itemKey) { QueueSwipeRowState(scope) }

    LaunchedEffect(itemKey, isSwipeOpen, revealWidthPx) {
        rowState.syncExternalTarget(
            targetPx = if (isSwipeOpen) -revealWidthPx else 0f,
            stiffness = motionConfig.effectiveStiffness(QueueSwipeRevealMath.SWIPE_SPRING_STIFFNESS),
        )
    }
    return rowState
}

/**
 * Minimalist Apple SF `trash` outline icon (pure stroke lines, zero filled backing box/circle).
 */
internal object QueueSwipeIcons {
    val TrashOutline: ImageVector by lazy {
        ImageVector.Builder(
            name = "QueueTrashOutline",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.95f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                // Horizontal lid bar
                moveTo(4.2f, 6.2f)
                horizontalLineTo(19.8f)
                // Centered rounded top handle
                moveTo(9.2f, 6.2f)
                verticalLineTo(4.3f)
                arcTo(1.2f, 1.2f, 0f, false, true, 10.4f, 3.1f)
                horizontalLineTo(13.6f)
                arcTo(1.2f, 1.2f, 0f, false, true, 14.8f, 4.3f)
                verticalLineTo(6.2f)
                // Tapered bin body with softly rounded base
                moveTo(5.9f, 6.2f)
                lineTo(6.75f, 18.75f)
                quadTo(6.88f, 20.65f, 8.75f, 20.65f)
                horizontalLineTo(15.25f)
                quadTo(17.12f, 20.65f, 17.25f, 18.75f)
                lineTo(18.1f, 6.2f)
            }
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.80f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                // Twin subtle interior ribs
                moveTo(9.9f, 9.8f)
                lineTo(10.2f, 16.9f)
                moveTo(14.1f, 9.8f)
                lineTo(13.8f, 16.9f)
            }
        }.build()
    }
}

/**
 * Revealed right-side trash button behind a swiped queue row.
 *
 * Clipped strictly to the exposed right strip `[width + offsetX, width]` so the outline icon never
 * visually collides with the transparent foreground row or its drag handle during swipe motion.
 */
@Composable
internal fun QueueSwipeTrashRevealLayer(
    itemKey: String,
    revealWidthPx: Float,
    maxOverswipePx: Float,
    offsetProvider: () -> Float,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val trashInteraction = remember(itemKey) { MutableInteractionSource() }
    val isPressed by trashInteraction.collectIsPressedAsState()
    val pressProgress = animateFloatAsState(
        targetValue = if (isPressed) 1f else 0f,
        animationSpec = spring(dampingRatio = 0.80f, stiffness = 700f),
        label = "queue_trash_press",
    )
    var deleteDispatched by remember(itemKey) { mutableStateOf(false) }
    val latestOnDelete by rememberUpdatedState(onDelete)

    Box(
        modifier = modifier
            .drawWithContent {
                val revealLeft = (size.width + offsetProvider()).coerceIn(0f, size.width)
                if (revealLeft < size.width - 0.5f) {
                    clipRect(
                        left = revealLeft,
                        top = 0f,
                        right = size.width,
                        bottom = size.height,
                    ) {
                        this@drawWithContent.drawContent()
                    }
                }
            },
        contentAlignment = Alignment.CenterEnd,
    ) {
        Box(
            modifier = Modifier
                .width(QueueSwipeRevealMath.REVEAL_WIDTH_DP.dp)
                .fillMaxHeight()
                .testTag("queue_remove_$itemKey")
                .semantics {
                    role = Role.Button
                    contentDescription = "从待播清单移除"
                }
                .clickable(
                    interactionSource = trashInteraction,
                    indication = null,
                    onClick = {
                        if (deleteDispatched) return@clickable
                        val visuals = QueueSwipeRevealMath.computeActionVisuals(
                            offsetPx = offsetProvider(),
                            revealWidthPx = revealWidthPx,
                            maxOverswipePx = maxOverswipePx,
                        )
                        if (visuals.isInteractive) {
                            deleteDispatched = true
                            latestOnDelete()
                        }
                    },
                ),
            contentAlignment = Alignment.Center,
        ) {
            Image(
                painter = rememberVectorPainter(QueueSwipeIcons.TrashOutline),
                contentDescription = null,
                colorFilter = ColorFilter.tint(Color.White.copy(alpha = 0.92f)),
                modifier = Modifier
                    .size(QueueSwipeRevealMath.TRASH_ICON_SIZE_DP.dp)
                    .graphicsLayer {
                        val visuals = QueueSwipeRevealMath.computeActionVisuals(
                            offsetPx = offsetProvider(),
                            revealWidthPx = revealWidthPx,
                            maxOverswipePx = maxOverswipePx,
                        )
                        val press = pressProgress.value
                        val pressScale = 1f - 0.14f * press
                        val pressAlpha = 1f - 0.35f * press
                        alpha = visuals.iconAlpha * pressAlpha
                        scaleX = visuals.iconScale * pressScale
                        scaleY = visuals.iconScale * pressScale
                        translationX = visuals.iconTranslationXPx
                    },
            )
        }
    }
}

/**
 * Conflict-free horizontal swipe-left detector placed after `.clickable(...)` on the foreground
 * row so:
 * - Child drag-to-reorder handles consume `down` first and are never intercepted.
 * - Vertical drags yield immediately to the parent `LazyColumn`.
 * - Locked horizontal swipes consume moves & `up` before `.clickable(...)`, preventing accidental
 *   track jumps while tracking finger velocity in stationary screen-space pixels.
 */
@Composable
internal fun Modifier.queueHorizontalSwipeGesture(
    itemKey: String,
    enabled: Boolean,
    revealWidthPx: Float,
    maxOverswipePx: Float,
    flingThresholdPxPerSec: Float,
    maxInitialVelocityPxPerSec: Float,
    rowState: QueueSwipeRowState,
    onSwipeStart: () -> Unit,
    onSwipeSettled: (snappedOpen: Boolean) -> Unit,
): Modifier {
    val viewConfig = LocalViewConfiguration.current
    val motionConfig = LocalAmMotionConfig.current
    val latestEnabled by rememberUpdatedState(enabled)
    val latestRevealWidthPx by rememberUpdatedState(revealWidthPx)
    val latestMaxOverswipePx by rememberUpdatedState(maxOverswipePx)
    val latestFlingThreshold by rememberUpdatedState(flingThresholdPxPerSec)
    val latestMaxInitVel by rememberUpdatedState(maxInitialVelocityPxPerSec)
    val latestStiffness by rememberUpdatedState(
        motionConfig.effectiveStiffness(QueueSwipeRevealMath.SWIPE_SPRING_STIFFNESS),
    )
    val latestOnSwipeStart by rememberUpdatedState(onSwipeStart)
    val latestOnSwipeSettled by rememberUpdatedState(onSwipeSettled)

    return this.pointerInput(itemKey) {
        val touchSlopPx = viewConfig.touchSlop
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = true)
            if (!latestEnabled) return@awaitEachGesture

            val pointerId = down.id
            val wasOpenAtDown = rowState.currentOffsetPx() < -1f
            var totalDx = 0f
            var totalDy = 0f
            var horizontalLocked = false
            var rawOffsetPx = 0f
            var cumulativeScreenX = 0f
            var settled = false
            val velocityTracker = VelocityTracker()
            velocityTracker.addPosition(down.uptimeMillis, Offset.Zero)

            try {
                while (true) {
                    val event = awaitPointerEvent()
                    val change = event.changes.firstOrNull { it.id == pointerId } ?: break

                    if (!change.pressed) {
                        if (horizontalLocked) {
                            change.consume()
                            val velX = velocityTracker.calculateVelocity().x
                            val currentOffset = rowState.currentOffsetPx()
                            val snapOpen = QueueSwipeRevealMath.shouldSnapOpen(
                                currentOffsetPx = currentOffset,
                                velocityPxPerSec = velX,
                                revealWidthPx = latestRevealWidthPx,
                                flingThresholdPxPerSec = latestFlingThreshold,
                            )
                            val targetPx = if (snapOpen) -latestRevealWidthPx else 0f
                            rowState.settleTo(
                                targetPx = targetPx,
                                initialVelocityPxPerSec = velX.coerceIn(-latestMaxInitVel, latestMaxInitVel),
                                stiffness = latestStiffness,
                            )
                            latestOnSwipeSettled(snapOpen)
                            settled = true
                        }
                        break
                    }

                    if (!horizontalLocked && change.isConsumed) {
                        break
                    }

                    val delta = change.positionChange()
                    cumulativeScreenX += delta.x
                    velocityTracker.addPosition(change.uptimeMillis, Offset(cumulativeScreenX, 0f))

                    if (!horizontalLocked) {
                        totalDx += delta.x
                        totalDy += delta.y
                        when (
                            QueueSwipeRevealMath.evaluateGestureLock(
                                totalDxPx = totalDx,
                                totalDyPx = totalDy,
                                touchSlopPx = touchSlopPx,
                                isCurrentlyOpen = wasOpenAtDown,
                            )
                        ) {
                            QueueSwipeRevealMath.GestureLockDecision.UNDECIDED -> Unit
                            QueueSwipeRevealMath.GestureLockDecision.YIELD_VERTICAL -> break
                            QueueSwipeRevealMath.GestureLockDecision.LOCK_HORIZONTAL -> {
                                horizontalLocked = true
                                val startOffset = rowState.beginDrag()
                                rawOffsetPx = startOffset + QueueSwipeRevealMath.initialDragDeltaAfterLock(
                                    totalDxPx = totalDx,
                                    touchSlopPx = touchSlopPx,
                                )
                                latestOnSwipeStart()
                                change.consume()
                                rowState.updateDragOffset(
                                    QueueSwipeRevealMath.mapRawOffsetToVisualPx(
                                        rawOffsetPx = rawOffsetPx,
                                        revealWidthPx = latestRevealWidthPx,
                                        maxOverswipePx = latestMaxOverswipePx,
                                    ),
                                )
                            }
                        }
                    } else {
                        change.consume()
                        if (delta.x != 0f) {
                            rawOffsetPx += delta.x
                            rowState.updateDragOffset(
                                QueueSwipeRevealMath.mapRawOffsetToVisualPx(
                                    rawOffsetPx = rawOffsetPx,
                                    revealWidthPx = latestRevealWidthPx,
                                    maxOverswipePx = latestMaxOverswipePx,
                                ),
                            )
                        }
                    }
                }
            } finally {
                if (horizontalLocked && !settled) {
                    rowState.settleTo(
                        targetPx = 0f,
                        initialVelocityPxPerSec = 0f,
                        stiffness = latestStiffness,
                    )
                    latestOnSwipeSettled(false)
                }
            }
        }
    }
}
