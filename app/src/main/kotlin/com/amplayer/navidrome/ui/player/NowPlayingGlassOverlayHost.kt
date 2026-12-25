package com.amplayer.navidrome.ui.player

import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.animateTo
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.sign
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import com.amplayer.navidrome.R
import com.amplayer.navidrome.automation.ui.automationTarget
import com.amplayer.navidrome.core.automation.registry.AutomationTargetType
import com.amplayer.navidrome.core.designsystem.components.AmGaussianShadowPainter
import com.amplayer.navidrome.core.designsystem.mochi.WeiloMochiButton
import com.amplayer.navidrome.core.designsystem.theme.AmShapes
import com.amplayer.navidrome.core.designsystem.theme.AmTheme
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.Text
import com.amplayer.navidrome.core.jelly.JellyBloomConfig
import com.amplayer.navidrome.core.jelly.JellyBloomOverlayTransition
import com.amplayer.navidrome.core.jelly.JellyOverlayTransition
import com.amplayer.navidrome.core.jelly.JellyOverlayTransitionContext
import com.amplayer.navidrome.core.jelly.JellyOverlayTransitionFrame
import com.amplayer.navidrome.core.jelly.JellySpringProfile
import com.amplayer.navidrome.core.jelly.JellyTransitionPhase
import com.amplayer.navidrome.core.jelly.LocalJellyTimeScale
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdropEffects
import com.amplayer.navidrome.core.liquidglass.optics.LocalLiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.liquidBackdropSurface
import com.amplayer.navidrome.core.liquidglass.physics.LiquidGlassOutlineCache
import com.amplayer.navidrome.core.liquidglass.tokens.LocalLiquidGlassTier
import com.amplayer.navidrome.core.liquidglass.tuning.LocalLiquidGlassTuning
import com.kyant.capsule.ContinuousRoundedRectangle

private val NowPlayingOverlayCardCornerRadius = 28.dp
private val NowPlayingOverlayCardShape = ContinuousRoundedRectangle(NowPlayingOverlayCardCornerRadius)
private val NowPlayingOverlayLiveFill = Color(0xFF16161C).copy(alpha = 0.68f)
private val NowPlayingOverlayFallbackFill = Color(0xFF16161C).copy(alpha = 0.92f)
private val NowPlayingOverlayFallbackBorderTop = Color.White.copy(alpha = 0.24f)
private val NowPlayingOverlayFallbackBorderBottom = Color.White.copy(alpha = 0.08f)

@Immutable
internal data class NowPlayingOverlayAnchorPivot(
    val pivotX: Float,
    val pivotY: Float,
    val flipUpward: Boolean,
)

/**
 * Pure geometry and transition configuration for in-window Now Playing overlays (Toolbox, Audio
 * Quality / Signal Path, Hi-Fi DSP, and Lyrics Share Card).
 *
 * Couples `:core:jelly`'s [JellyOverlayTransition] directly to root-space trigger anchors so every
 * overlay blooms out of its triggering button/badge and retracts back along the exact reverse path
 * with zero cross-Window flicker or per-frame recompositions.
 */
@Immutable
internal object NowPlayingGlassOverlayMath {
    const val OVERLAY_UNMOUNT_EPSILON: Float = 0.002f
    const val MAX_SCRIM_ALPHA: Float = 0.44f
    const val SHARE_SCRIM_ALPHA: Float = 0.56f
    const val PULL_DISMISS_THRESHOLD_DP: Float = 104f
    const val PULL_DISMISS_VELOCITY_DP_PER_SEC: Float = 1200f
    const val PULL_DISMISS_MIN_FLING_DRAG_DP: Float = 36f
    const val PULL_DISMISS_SCRIM_FADE_DISTANCE_DP: Float = 280f

    val CardOpenProfile: JellySpringProfile = JellySpringProfile(
        dampingRatio = 0.84f,
        stiffness = 290f,
        visibilityThreshold = 0.0008f,
    )

    val CardCloseProfile: JellySpringProfile = JellySpringProfile(
        dampingRatio = 1.0f,
        stiffness = 420f,
        visibilityThreshold = 0.001f,
    )

    val ShareOpenProfile: JellySpringProfile = JellySpringProfile(
        dampingRatio = 0.90f,
        stiffness = 280f,
        visibilityThreshold = 0.0008f,
    )

    val ShareCloseProfile: JellySpringProfile = JellySpringProfile(
        dampingRatio = 1.0f,
        stiffness = 380f,
        visibilityThreshold = 0.001f,
    )

    val DefaultCardTransition: JellyOverlayTransition = JellyBloomOverlayTransition(
        config = JellyBloomConfig(
            openProfile = CardOpenProfile,
            closeProfile = CardCloseProfile,
            initialScaleX = 0.72f,
            initialScaleY = 0.64f,
            overshootStretchX = 0.14f,
            overshootStretchY = 0.18f,
            anchorPullDp = 28f,
            contentRevealStart = 0.10f,
            contentRevealEnd = 0.60f,
            glassOpticsRampEnd = 0.46f,
            reducedMotionScale = 0.22f,
        ),
    )

    val FullScreenShareTransition: JellyOverlayTransition = JellyBloomOverlayTransition(
        config = JellyBloomConfig(
            openProfile = ShareOpenProfile,
            closeProfile = ShareCloseProfile,
            initialScaleX = 0.94f,
            initialScaleY = 0.92f,
            overshootStretchX = 0.0f,
            overshootStretchY = 0.0f,
            anchorPullDp = 36f,
            contentRevealStart = 0.0f,
            contentRevealEnd = 0.40f,
            glassOpticsRampEnd = 0.45f,
            reducedMotionScale = 0.20f,
        ),
    )

    fun shouldStayMounted(visible: Boolean, progress: Float): Boolean {
        val safeProgress = if (progress.isFinite()) progress else 0f
        return visible || safeProgress > OVERLAY_UNMOUNT_EPSILON
    }

    fun shouldDeferOpeningFrame(visible: Boolean, currentProgress: Float): Boolean =
        visible && currentProgress.isFinite() && currentProgress <= OVERLAY_UNMOUNT_EPSILON

    fun shouldSampleGlassBackdrop(glassOpticsWeight: Float): Boolean =
        glassOpticsWeight.isFinite() && glassOpticsWeight > 0.01f

    /**
     * Inline analytical specular rim renders continuously across both active motion and settled
     * rest whenever [glassOpticsWeight] exceeds the visibility threshold, avoiding any post-settle
     * offscreen `HighlightNode` flash.
     */
    fun shouldDrawGlassRim(glassOpticsWeight: Float): Boolean =
        shouldSampleGlassBackdrop(glassOpticsWeight)

    fun shouldIncludeSignalPathDetails(
        isExpanded: Boolean,
        showQualityDialog: Boolean,
        isQualityOverlayMounted: Boolean,
        isHostStarted: Boolean,
    ): Boolean = isExpanded && (showQualityDialog || isQualityOverlayMounted) && isHostStarted

    fun shouldKeepMenuBackdropActive(
        isContextMenuActive: Boolean,
        showGoToSheet: Boolean,
        showQualityDialog: Boolean,
        isQualityOverlayMounted: Boolean,
        showExtrasSheet: Boolean,
        isExtrasOverlayMounted: Boolean,
        showHifiDspSheet: Boolean,
        isHifiDspOverlayMounted: Boolean,
        showRatingPopover: Boolean = false,
        isRatingOverlayMounted: Boolean = false,
        showLyricsControlsSheet: Boolean = false,
        isLyricsControlsOverlayMounted: Boolean = false,
    ): Boolean = isContextMenuActive || showGoToSheet || showQualityDialog || isQualityOverlayMounted ||
        showExtrasSheet || isExtrasOverlayMounted || showHifiDspSheet || isHifiDspOverlayMounted ||
        showRatingPopover || isRatingOverlayMounted || showLyricsControlsSheet || isLyricsControlsOverlayMounted

    fun shouldFreezeAnchoredOverlayBackdrop(
        isContextMenuActive: Boolean,
        showGoToSheet: Boolean,
        isAnchoredOverlayMounted: Boolean,
        showLyricsControlsSheet: Boolean = false,
        isLyricsControlsOverlayMounted: Boolean = false,
    ): Boolean = isAnchoredOverlayMounted &&
        !isContextMenuActive && !showGoToSheet && !showLyricsControlsSheet && !isLyricsControlsOverlayMounted

    fun shouldDismissOnScrimRelease(
        isVisible: Boolean,
        exceededTouchSlop: Boolean,
        childConsumedGesture: Boolean,
    ): Boolean = isVisible && !exceededTouchSlop && !childConsumedGesture

    /**
     * Barrier/header drag claim predicate: never consumes sub-slop pointer moves in Main pass
     * (which would cancel child `verticalScroll` / `MochiWheelPicker` / `MochiSlider` touch-slop
     * detectors on their Final-pass verification), and only claims once vertical movement reaches
     * [touchSlop] without any child having already claimed the pointer.
     */
    fun shouldBarrierClaimVerticalDrag(
        cumulativeDeltaY: Float,
        touchSlop: Float,
        childConsumed: Boolean,
    ): Boolean {
        if (childConsumed || !cumulativeDeltaY.isFinite() || !touchSlop.isFinite()) return false
        return abs(cumulativeDeltaY) >= touchSlop.coerceAtLeast(0f)
    }

    fun computePostSlopDelta(
        cumulativeDelta: Float,
        touchSlop: Float,
    ): Float {
        if (!cumulativeDelta.isFinite() || !touchSlop.isFinite()) return 0f
        val safeSlop = touchSlop.coerceAtLeast(0f)
        val excess = abs(cumulativeDelta) - safeSlop
        return if (excess > 0f) excess * cumulativeDelta.sign else 0f
    }

    fun shouldDismissOnPullRelease(
        dragOffsetYPx: Float,
        velocityYPxPerSec: Float,
        dismissDistanceThresholdPx: Float,
        dismissVelocityThresholdPx: Float,
        minFlingDragPx: Float,
    ): Boolean {
        if (!dragOffsetYPx.isFinite() || dragOffsetYPx <= 0f) return false
        val safeVelocity = if (velocityYPxPerSec.isFinite()) velocityYPxPerSec else 0f
        val safeDistanceThreshold = if (dismissDistanceThresholdPx.isFinite()) {
            dismissDistanceThresholdPx.coerceAtLeast(1f)
        } else {
            Float.MAX_VALUE
        }
        val safeVelocityThreshold = if (dismissVelocityThresholdPx.isFinite()) {
            dismissVelocityThresholdPx.coerceAtLeast(1f)
        } else {
            Float.MAX_VALUE
        }
        val safeMinFlingDrag = if (minFlingDragPx.isFinite()) minFlingDragPx.coerceAtLeast(0f) else 0f
        if (safeVelocity <= -safeVelocityThreshold) return false
        if (dragOffsetYPx >= safeDistanceThreshold) return true
        return dragOffsetYPx >= safeMinFlingDrag && safeVelocity >= safeVelocityThreshold
    }

    fun computePullDismissScrimMultiplier(
        dragOffsetYPx: Float,
        maxScrimFadePx: Float,
    ): Float {
        if (!dragOffsetYPx.isFinite() || dragOffsetYPx <= 0f) return 1f
        if (!maxScrimFadePx.isFinite() || maxScrimFadePx <= 1f) return 1f
        val progress = (dragOffsetYPx / maxScrimFadePx).coerceIn(0f, 1f)
        return (1f - progress * 0.55f).coerceIn(0.45f, 1f)
    }

    fun computeScrimAlpha(
        backdropBlurFraction: Float,
        maxScrimAlpha: Float = MAX_SCRIM_ALPHA,
    ): Float {
        val safeFraction = if (backdropBlurFraction.isFinite()) backdropBlurFraction.coerceIn(0f, 1f) else 0f
        val safeMax = if (maxScrimAlpha.isFinite()) maxScrimAlpha.coerceIn(0f, 1f) else MAX_SCRIM_ALPHA
        return (safeFraction * safeMax).coerceIn(0f, 1f)
    }

    fun computeAnchorPivot(
        anchorBoundsInRoot: Rect?,
        cardBoundsInRoot: Rect?,
        fallbackPivotX: Float = 0.5f,
        fallbackPivotY: Float = 1.0f,
    ): NowPlayingOverlayAnchorPivot {
        val safeFallbackX = if (fallbackPivotX.isFinite()) fallbackPivotX.coerceIn(0f, 1f) else 0.5f
        val safeFallbackY = if (fallbackPivotY.isFinite()) fallbackPivotY.coerceIn(0f, 1f) else 1.0f
        if (anchorBoundsInRoot == null ||
            anchorBoundsInRoot.isEmpty ||
            cardBoundsInRoot == null ||
            cardBoundsInRoot.width <= 1f ||
            cardBoundsInRoot.height <= 1f
        ) {
            return NowPlayingOverlayAnchorPivot(
                pivotX = safeFallbackX,
                pivotY = safeFallbackY,
                flipUpward = safeFallbackY >= 0.5f,
            )
        }
        val rawX = (anchorBoundsInRoot.center.x - cardBoundsInRoot.left) / cardBoundsInRoot.width
        val rawY = (anchorBoundsInRoot.center.y - cardBoundsInRoot.top) / cardBoundsInRoot.height
        val clampedX = if (rawX.isFinite()) rawX.coerceIn(0.12f, 0.88f) else safeFallbackX
        val clampedY = if (rawY.isFinite()) rawY.coerceIn(0.08f, 1.0f) else safeFallbackY
        return NowPlayingOverlayAnchorPivot(
            pivotX = clampedX,
            pivotY = clampedY,
            flipUpward = anchorBoundsInRoot.center.y >= cardBoundsInRoot.center.y,
        )
    }
}

/**
 * Arbitrates sheet pull-down-to-dismiss against inner vertical scrolling so:
 * - Upward scroll and mid-list downward scroll ALWAYS go to the child scroll container first.
 * - Only user-driven downward overscroll past the top edge (or direct header/grabber drags) moves
 *   the overlay sheet downward; fling momentum hitting the top edge never triggers pull-dismiss.
 * - Reversing upward while pulled down unwinds the sheet offset first before handing remaining
 *   upward delta seamlessly back to child scrolling.
 */
internal class NowPlayingSheetPullToDismissConnection(
    private val getOffsetPx: () -> Float,
    private val setOffsetPx: (Float) -> Unit,
    private val canPullToDismiss: () -> Boolean,
    private val dismissDistanceThresholdPx: Float,
    private val dismissVelocityThresholdPx: Float,
    private val minFlingDragPx: Float,
    private val onDismiss: () -> Unit,
    private val onSnapBack: (velocityYPxPerSec: Float) -> Unit,
) : NestedScrollConnection {

    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
        if (source != NestedScrollSource.UserInput) return Offset.Zero
        val current = getOffsetPx()
        if (current <= 0f || available.y == 0f) return Offset.Zero
        val next = (current + available.y).coerceAtLeast(0f)
        val consumedY = next - current
        setOffsetPx(next)
        return Offset(0f, consumedY)
    }

    override fun onPostScroll(
        consumed: Offset,
        available: Offset,
        source: NestedScrollSource,
    ): Offset {
        if (source != NestedScrollSource.UserInput) return Offset.Zero
        if (!canPullToDismiss()) return Offset.Zero
        if (available.y <= 0f) return Offset.Zero
        val next = (getOffsetPx().coerceAtLeast(0f) + available.y).coerceAtLeast(0f)
        setOffsetPx(next)
        return Offset(0f, available.y)
    }

    override suspend fun onPreFling(available: Velocity): Velocity {
        val current = getOffsetPx()
        if (current <= 0f) return Velocity.Zero
        settle(available.y)
        return available
    }

    override suspend fun onPostFling(
        consumed: Velocity,
        available: Velocity,
    ): Velocity = Velocity.Zero

    fun onDirectDragDelta(deltaYPx: Float) {
        if (!deltaYPx.isFinite() || deltaYPx == 0f) return
        if (!canPullToDismiss() && getOffsetPx() <= 0f) return
        val next = (getOffsetPx().coerceAtLeast(0f) + deltaYPx).coerceAtLeast(0f)
        setOffsetPx(next)
    }

    fun onDirectDragEnd(velocityYPxPerSec: Float) {
        if (getOffsetPx() <= 0f) return
        settle(velocityYPxPerSec)
    }

    fun onDirectDragCancel() {
        if (getOffsetPx() <= 0f) return
        onSnapBack(0f)
    }

    private fun settle(velocityYPxPerSec: Float) {
        val current = getOffsetPx()
        if (canPullToDismiss() && NowPlayingGlassOverlayMath.shouldDismissOnPullRelease(
                dragOffsetYPx = current,
                velocityYPxPerSec = velocityYPxPerSec,
                dismissDistanceThresholdPx = dismissDistanceThresholdPx,
                dismissVelocityThresholdPx = dismissVelocityThresholdPx,
                minFlingDragPx = minFlingDragPx,
            )
        ) {
            onDismiss()
        } else {
            onSnapBack(velocityYPxPerSec)
        }
    }
}

@Stable
private class NowPlayingSheetPullToDismissState(
    private val scope: CoroutineScope,
) {
    var offsetPx by mutableFloatStateOf(0f)
        private set

    private var settleJob: Job? = null

    fun setImmediate(valuePx: Float) {
        settleJob?.cancel()
        settleJob = null
        offsetPx = if (valuePx.isFinite()) valuePx.coerceAtLeast(0f) else 0f
    }

    fun resetImmediate() {
        settleJob?.cancel()
        settleJob = null
        offsetPx = 0f
    }

    fun animateBackToRest(initialVelocityPxPerSec: Float = 0f) {
        settleJob?.cancel()
        val start = offsetPx
        if (start <= 0.5f) {
            offsetPx = 0f
            settleJob = null
            return
        }
        val safeVelocity = if (initialVelocityPxPerSec.isFinite()) initialVelocityPxPerSec else 0f
        settleJob = scope.launch {
            AnimationState(initialValue = start, initialVelocity = safeVelocity).animateTo(
                targetValue = 0f,
                animationSpec = spring(
                    dampingRatio = 0.88f,
                    stiffness = 420f,
                    visibilityThreshold = 0.5f,
                ),
            ) {
                offsetPx = value.coerceAtLeast(0f)
            }
            offsetPx = 0f
        }
    }
}

/**
 * In-window anchored/bottom-sheet Liquid Glass overlay host driven by `:core:jelly`'s
 * [JellyOverlayTransition] and `:core:liquidglass`'s live [Modifier.liquidBackdropSurface].
 *
 * All per-frame progress reads stay strictly inside draw/graphicsLayer phases (`drawBehind`,
 * `layerBlock`, `effects`, `highlight`, `shadow`, `graphicsLayer`) so 120Hz open/close springs
 * incur zero per-frame recompositions and zero `VkImage` layout resizes.
 */
@Composable
internal fun NowPlayingAnchoredGlassOverlay(
    visible: Boolean,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    anchorBoundsInRoot: Rect? = null,
    backdrop: LiquidBackdrop? = LocalLiquidBackdrop.current,
    alignment: Alignment = Alignment.BottomCenter,
    cardMaxWidth: Dp = 440.dp,
    transition: JellyOverlayTransition = NowPlayingGlassOverlayMath.DefaultCardTransition,
    interceptBack: Boolean = true,
    dismissOnCardTap: Boolean = false,
    onMountedChanged: ((Boolean) -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val timeScale = LocalJellyTimeScale.current
    val glassTier = LocalLiquidGlassTier.current
    val tuning = LocalLiquidGlassTuning.current
    val surfaceOptics = tuning.optics.surfaceDefault

    val progress = remember { Animatable(0f) }
    var phase by remember { mutableStateOf(JellyTransitionPhase.OPENING) }
    var cardBoundsInRoot by remember { mutableStateOf<Rect?>(null) }
    val pullScope = rememberCoroutineScope()
    val pullState = remember(pullScope) { NowPlayingSheetPullToDismissState(pullScope) }

    val latestVisible = rememberUpdatedState(visible)
    val latestOnDismiss = rememberUpdatedState(onDismiss)
    val latestOnMountedChanged = rememberUpdatedState(onMountedChanged)
    val latestAnchorBounds = rememberUpdatedState(anchorBoundsInRoot)
    val latestCardBounds = rememberUpdatedState(cardBoundsInRoot)
    val latestDismissOnCardTap = rememberUpdatedState(dismissOnCardTap)

    val reducedMotion = remember(context) {
        runCatching {
            Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f,
            ) <= 0f
        }.getOrDefault(false)
    }

    LaunchedEffect(visible, timeScale, transition) {
        phase = if (visible) JellyTransitionPhase.OPENING else JellyTransitionPhase.CLOSING
        val target = if (visible) 1f else 0f
        val spec = if (visible) {
            transition.openAnimationSpec(timeScale = timeScale)
        } else {
            transition.closeAnimationSpec(timeScale = timeScale)
        }
        if (visible) {
            if (progress.value <= NowPlayingGlassOverlayMath.OVERLAY_UNMOUNT_EPSILON) {
                pullState.resetImmediate()
            } else if (pullState.offsetPx > 0f) {
                pullState.animateBackToRest()
            }
        }
        if (NowPlayingGlassOverlayMath.shouldDeferOpeningFrame(visible, progress.value)) {
            // Allow Frame-0 composition, layout, and cold nowPlayingMenuBackdrop capture to
            // commit cleanly before starting the 120Hz opening spring clock.
            withFrameNanos { }
        }
        progress.animateTo(targetValue = target, animationSpec = spec)
    }

    val isMounted by remember {
        derivedStateOf {
            NowPlayingGlassOverlayMath.shouldStayMounted(
                visible = latestVisible.value,
                progress = progress.value,
            )
        }
    }

    LaunchedEffect(isMounted) {
        if (!isMounted) {
            pullState.resetImmediate()
        }
        latestOnMountedChanged.value?.invoke(isMounted)
    }

    DisposableEffect(Unit) {
        onDispose {
            pullState.resetImmediate()
            latestOnMountedChanged.value?.invoke(false)
        }
    }

    BackHandler(enabled = interceptBack && visible) {
        latestOnDismiss.value()
    }

    if (!isMounted) return

    val rimOutlineCache = remember { LiquidGlassOutlineCache() }
    val shadowPainter = remember { AmGaussianShadowPainter() }
    val fallbackBorderBrush = remember {
        Brush.verticalGradient(
            colors = listOf(
                NowPlayingOverlayFallbackBorderTop,
                NowPlayingOverlayFallbackBorderBottom,
            ),
        )
    }
    val dismissDistanceThresholdPx = with(density) {
        NowPlayingGlassOverlayMath.PULL_DISMISS_THRESHOLD_DP.dp.toPx()
    }
    val dismissVelocityThresholdPx = with(density) {
        NowPlayingGlassOverlayMath.PULL_DISMISS_VELOCITY_DP_PER_SEC.dp.toPx()
    }
    val minFlingDragPx = with(density) {
        NowPlayingGlassOverlayMath.PULL_DISMISS_MIN_FLING_DRAG_DP.dp.toPx()
    }
    val maxPullScrimFadePx = with(density) {
        NowPlayingGlassOverlayMath.PULL_DISMISS_SCRIM_FADE_DISTANCE_DP.dp.toPx()
    }
    val pullToDismissConnection = remember(
        pullState,
        dismissDistanceThresholdPx,
        dismissVelocityThresholdPx,
        minFlingDragPx,
    ) {
        NowPlayingSheetPullToDismissConnection(
            getOffsetPx = { pullState.offsetPx },
            setOffsetPx = { pullState.setImmediate(it) },
            canPullToDismiss = { latestVisible.value },
            dismissDistanceThresholdPx = dismissDistanceThresholdPx,
            dismissVelocityThresholdPx = dismissVelocityThresholdPx,
            minFlingDragPx = minFlingDragPx,
            onDismiss = { latestOnDismiss.value() },
            onSnapBack = { velocityY -> pullState.animateBackToRest(velocityY) },
        )
    }
    val latestPullToDismiss = rememberUpdatedState(pullToDismissConnection)

    val evaluateFrame: () -> JellyOverlayTransitionFrame = {
        val anchor = latestAnchorBounds.value
        val pivot = NowPlayingGlassOverlayMath.computeAnchorPivot(
            anchorBoundsInRoot = anchor,
            cardBoundsInRoot = latestCardBounds.value,
        )
        transition.computeFrame(
            JellyOverlayTransitionContext(
                rawProgress = progress.value,
                phase = phase,
                isAnchored = anchor != null && !anchor.isEmpty,
                flipUpward = pivot.flipUpward,
                defaultPivotX = pivot.pivotX,
                defaultPivotY = pivot.pivotY,
                densityPxPerDp = density.density,
                reducedMotion = reducedMotion,
            ),
        )
    }

    val cardLayerBlock: GraphicsLayerScope.() -> Unit = {
        val frame = evaluateFrame()
        scaleX = frame.scaleX
        scaleY = frame.scaleY
        translationX = frame.translationXPx
        translationY = frame.translationYPx + pullState.offsetPx
        alpha = frame.alpha
        transformOrigin = TransformOrigin(frame.pivotX, frame.pivotY)
    }

    val closeLabel = stringResource(R.string.signal_overlay_close)

    Box(
        modifier = modifier
            .fillMaxSize()
            .drawBehind {
                val frame = evaluateFrame()
                val baseScrimAlpha = NowPlayingGlassOverlayMath.computeScrimAlpha(frame.backdropBlurFraction)
                val scrimAlpha = baseScrimAlpha * NowPlayingGlassOverlayMath.computePullDismissScrimMultiplier(
                    dragOffsetYPx = pullState.offsetPx,
                    maxScrimFadePx = maxPullScrimFadePx,
                )
                if (scrimAlpha > 0.001f) {
                    drawRect(Color.Black.copy(alpha = scrimAlpha))
                }
            }
            .semantics {
                if (visible) {
                    onClick(label = closeLabel) {
                        if (latestVisible.value) {
                            latestOnDismiss.value()
                            true
                        } else {
                            false
                        }
                    }
                }
            }
            .pointerInput(Unit) {
                // Scrim tap dismiss + post-slop vertical drag barrier:
                // Never consumes sub-slop moves in Main pass so child verticalScroll,
                // MochiWheelPicker, and sliders complete their Final-pass slop checks intact.
                // Once an unconsumed vertical drag crosses touchSlop (e.g. swiping on the scrim),
                // consume it in Main pass before UnifiedMiniPlayerHost's collapse detector sees it.
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    if (!latestVisible.value) return@awaitEachGesture
                    val slop = viewConfiguration.touchSlop
                    var activePointerId = down.id
                    var downPos = down.position
                    var cumulativeDeltaY = 0f
                    var exceededSlop = false
                    var childConsumed = down.isConsumed
                    var barrierClaimedDrag = false
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Main)
                        val active = event.changes.firstOrNull { it.id == activePointerId }
                            ?: event.changes.firstOrNull { it.pressed }?.also { handoff ->
                                activePointerId = handoff.id
                                downPos = handoff.position
                            }
                        if (active != null) {
                            if (active.isConsumed) {
                                childConsumed = true
                            }
                            if ((active.position - downPos).getDistance() > slop) {
                                exceededSlop = true
                            }
                            if (!childConsumed && !barrierClaimedDrag && active.pressed) {
                                cumulativeDeltaY += active.position.y - active.previousPosition.y
                                if (NowPlayingGlassOverlayMath.shouldBarrierClaimVerticalDrag(
                                        cumulativeDeltaY = cumulativeDeltaY,
                                        touchSlop = slop,
                                        childConsumed = false,
                                    )
                                ) {
                                    barrierClaimedDrag = true
                                    exceededSlop = true
                                    active.consume()
                                }
                            } else if (barrierClaimedDrag && active.pressed && !active.isConsumed) {
                                active.consume()
                            }
                        }
                        val allReleased = event.changes.none { it.pressed }
                        if (active == null || !active.pressed) {
                            if (allReleased) {
                                if (barrierClaimedDrag) {
                                    if (active != null && !active.isConsumed) {
                                        active.consume()
                                    }
                                } else if (NowPlayingGlassOverlayMath.shouldDismissOnScrimRelease(
                                        isVisible = latestVisible.value,
                                        exceededTouchSlop = exceededSlop,
                                        childConsumedGesture = childConsumed,
                                    )
                                ) {
                                    if (active != null && !active.isConsumed) {
                                        active.consume()
                                    }
                                    latestOnDismiss.value()
                                }
                                break
                            } else {
                                val nextPointer = event.changes.firstOrNull { it.pressed }
                                if (nextPointer != null) {
                                    activePointerId = nextPointer.id
                                    downPos = nextPointer.position
                                }
                            }
                        }
                    }
                }
            },
    ) {
        // Untransformed layout wrapper records steady-state root bounds for accurate anchor pivots
        // without feedback from the card's animated scale/translation graphicsLayer, hosts
        // pull-to-dismiss nestedScroll + direct header/non-scrollable drag tracking in stationary
        // coordinates, and renders the single-pass analytical AGSL Gaussian drop shadow.
        Box(
            modifier = Modifier
                .align(alignment)
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 14.dp)
                .widthIn(max = cardMaxWidth)
                .fillMaxWidth()
                .onGloballyPositioned { coords ->
                    if (coords.isAttached && coords.size.width > 0 && coords.size.height > 0) {
                        cardBoundsInRoot = coords.boundsInRoot()
                    }
                }
                .drawBehind {
                    val frame = evaluateFrame()
                    if (frame.alpha <= 0.002f) return@drawBehind
                    val pivotPxX = size.width * frame.pivotX
                    val pivotPxY = size.height * frame.pivotY
                    val scaledW = size.width * frame.scaleX
                    val scaledH = size.height * frame.scaleY
                    val left = pivotPxX - pivotPxX * frame.scaleX + frame.translationXPx
                    val top = pivotPxY - pivotPxY * frame.scaleY + frame.translationYPx + pullState.offsetPx
                    val cornerPx = NowPlayingOverlayCardCornerRadius.toPx() * minOf(frame.scaleX, frame.scaleY)
                    shadowPainter.draw(
                        drawScope = this,
                        rect = Rect(left, top, left + scaledW, top + scaledH),
                        cornerRadiusPx = cornerPx,
                        blurRadiusPx = 24.dp.toPx(),
                        offsetYPx = 8.dp.toPx(),
                        alpha = 0.42f * frame.alpha,
                    )
                }
                .nestedScroll(pullToDismissConnection)
                .pointerInput(Unit) {
                    // Handles direct vertical pull-to-dismiss on non-scrollable card areas (e.g.
                    // top grabber/header) once vertical touchSlop is crossed without any child
                    // consuming, and absorbs clean taps on empty card regions when !dismissOnCardTap.
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        if (!latestVisible.value) return@awaitEachGesture
                        val slop = viewConfiguration.touchSlop
                        var activePointerId = down.id
                        var cumulativeDeltaY = 0f
                        var childConsumed = down.isConsumed
                        var cardClaimedDrag = false
                        var settledDrag = false
                        var velocityTracker: VelocityTracker? = null
                        try {
                            while (true) {
                                val event = awaitPointerEvent(PointerEventPass.Main)
                                val active = event.changes.firstOrNull { it.id == activePointerId }
                                    ?: event.changes.firstOrNull { it.pressed }?.also { handoff ->
                                        activePointerId = handoff.id
                                    }
                                if (active != null) {
                                    if (active.isConsumed) {
                                        childConsumed = true
                                    }
                                    if (!childConsumed && !cardClaimedDrag && active.pressed) {
                                        cumulativeDeltaY += active.position.y - active.previousPosition.y
                                        if (NowPlayingGlassOverlayMath.shouldBarrierClaimVerticalDrag(
                                                cumulativeDeltaY = cumulativeDeltaY,
                                                touchSlop = slop,
                                                childConsumed = false,
                                            )
                                        ) {
                                            cardClaimedDrag = true
                                            velocityTracker = VelocityTracker().apply {
                                                addPosition(active.uptimeMillis, active.position)
                                            }
                                            active.consume()
                                            val postSlopDeltaY = NowPlayingGlassOverlayMath.computePostSlopDelta(
                                                cumulativeDelta = cumulativeDeltaY,
                                                touchSlop = slop,
                                            )
                                            if (postSlopDeltaY > 0f) {
                                                latestPullToDismiss.value.onDirectDragDelta(postSlopDeltaY)
                                            }
                                        }
                                    } else if (cardClaimedDrag && active.pressed) {
                                        val dy = active.position.y - active.previousPosition.y
                                        velocityTracker?.addPosition(active.uptimeMillis, active.position)
                                        if (!active.isConsumed) {
                                            active.consume()
                                        }
                                        latestPullToDismiss.value.onDirectDragDelta(dy)
                                    }
                                }
                                val allReleased = event.changes.none { it.pressed }
                                if (active == null || !active.pressed) {
                                    if (allReleased) {
                                        if (cardClaimedDrag) {
                                            if (active != null && !active.isConsumed) {
                                                active.consume()
                                            }
                                            settledDrag = true
                                            val velocityY = velocityTracker?.calculateVelocity()?.y ?: 0f
                                            latestPullToDismiss.value.onDirectDragEnd(velocityY)
                                        } else if (
                                            !latestDismissOnCardTap.value &&
                                            !childConsumed &&
                                            active != null &&
                                            !active.isConsumed
                                        ) {
                                            active.consume()
                                        }
                                        break
                                    } else {
                                        val nextPointer = event.changes.firstOrNull { it.pressed }
                                        if (nextPointer != null) {
                                            activePointerId = nextPointer.id
                                        }
                                    }
                                }
                            }
                        } finally {
                            if (cardClaimedDrag && !settledDrag) {
                                latestPullToDismiss.value.onDirectDragCancel()
                            }
                        }
                    }
                },
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .blockPointersWhenOutgoing(isOutgoing = !visible)
                    .liquidBackdropSurface(
                        backdrop = backdrop,
                        shape = { NowPlayingOverlayCardShape },
                        glassTier = glassTier,
                        effects = { _ ->
                            val opticsWeight = evaluateFrame().glassOpticsWeight
                            if (!NowPlayingGlassOverlayMath.shouldSampleGlassBackdrop(opticsWeight)) {
                                LiquidBackdropEffects.Disabled
                            } else {
                                LiquidBackdropEffects(
                                    blurRadiusPx = surfaceOptics.blurRadius.toPx(),
                                    refractionHeightPx = surfaceOptics.refractionHeight.toPx() * opticsWeight,
                                    refractionAmountPx = surfaceOptics.refractionAmount.toPx() * opticsWeight,
                                    depthEffect = surfaceOptics.depthEffect,
                                    chromaticAberration = surfaceOptics.chromaticAberration,
                                    applyVibrancy = surfaceOptics.vibrancy,
                                )
                            }
                        },
                        canSampleBackdrop = {
                            NowPlayingGlassOverlayMath.shouldSampleGlassBackdrop(
                                evaluateFrame().glassOpticsWeight,
                            )
                        },
                        highlight = null,
                        // Single-pass analytical AGSL shadow on the wrapper replaces the offscreen
                        // 90px Shadow RenderNode (~14 MB VRAM & ~13ms GPU/frame on QHD+ Vulkan).
                        shadow = null,
                        layerBlock = cardLayerBlock,
                        onDrawSurface = {
                            drawRect(color = NowPlayingOverlayLiveFill)
                        },
                        onDrawFront = {
                            val opticsWeight = evaluateFrame().glassOpticsWeight
                            if (NowPlayingGlassOverlayMath.shouldDrawGlassRim(opticsWeight)) {
                                val alpha = opticsWeight.coerceIn(0f, 1f)
                                val outline = rimOutlineCache.getOuterOutline(
                                    shape = NowPlayingOverlayCardShape,
                                    size = size,
                                    layoutDirection = layoutDirection,
                                    density = this,
                                )
                                val rimBrush = rimOutlineCache.getOuterFresnelBrush(
                                    widthPx = size.width,
                                    heightPx = size.height,
                                    outerPeak = 0.24f * alpha,
                                    outerMid = 0.065f * alpha,
                                    outerReflected = 0.15f * alpha,
                                )
                                drawOutline(
                                    outline = outline,
                                    brush = rimBrush,
                                    style = Stroke(width = 0.75.dp.toPx()),
                                )
                            }
                        },
                        fallback = {
                            this
                                .graphicsLayer(block = cardLayerBlock)
                                .clip(NowPlayingOverlayCardShape)
                                .background(color = NowPlayingOverlayFallbackFill, shape = NowPlayingOverlayCardShape)
                                .border(
                                    width = 0.6.dp,
                                    brush = fallbackBorderBrush,
                                    shape = NowPlayingOverlayCardShape,
                                )
                        },
                    )
                    .padding(horizontal = 20.dp, vertical = 16.dp),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .graphicsLayer {
                            alpha = evaluateFrame().contentAlpha
                        },
                    content = content,
                )
            }
        }
    }
}

/**
 * Shared floating glass sheet header with a subtle top grabber pill, bold title, optional badge row,
 * and a compact translucent "Done" pill button.
 */
@Composable
internal fun NowPlayingGlassOverlayHeader(
    title: String,
    doneLabel: String,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    titleTestTag: String? = null,
    doneTestTag: String? = null,
    subtitleContent: (@Composable () -> Unit)? = null,
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            modifier = Modifier.fillMaxWidth(),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .width(36.dp)
                    .height(4.dp)
                    .clip(AmShapes.Pill)
                    .background(Color.White.copy(alpha = 0.26f)),
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.Top,
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = title,
                    style = AmTheme.typography.headline.copy(fontWeight = FontWeight.Bold),
                    color = Color.White,
                    modifier = if (titleTestTag != null) Modifier.testTag(titleTestTag) else Modifier,
                )
                subtitleContent?.invoke()
            }

            val doneAutoMod = when { doneTestTag == "player_extras_close" -> "player.toolbox.done"; titleTestTag == "audio_quality_dialog" -> "player.signal_path.done"; doneTestTag?.startsWith("player.") == true -> doneTestTag; else -> null }?.let { Modifier.automationTarget(it, AutomationTargetType.BUTTON, label = doneLabel, onClick = onDismiss) } ?: Modifier
            WeiloMochiButton(
                onClick = onDismiss, style = MochiButtonStyle.Tonal, onDarkGlass = true, minHeight = 32.dp,
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                modifier = (if (doneTestTag != null) Modifier.testTag(doneTestTag) else Modifier).then(doneAutoMod),
            ) {
                Text(
                    text = doneLabel,
                    style = AmTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                    color = AmTheme.colors.brandPrimary,
                    maxLines = 1,
                )
            }
        }

        Spacer(modifier = Modifier.height(2.dp))
    }
}

/**
 * In-window animated overlay wrapper for full-screen sheets such as `LyricsShareCardSheet`,
 * replacing hard conditional mounting with a smooth `:core:jelly` [JellyOverlayTransition] bloom
 * and reverse retraction plus priority [BackHandler].
 */
@Composable
internal fun NowPlayingFullScreenAnimatedOverlay(
    visible: Boolean,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    transition: JellyOverlayTransition = NowPlayingGlassOverlayMath.FullScreenShareTransition,
    interceptBack: Boolean = true,
    onMountedChanged: ((Boolean) -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val timeScale = LocalJellyTimeScale.current

    val progress = remember { Animatable(0f) }
    var phase by remember { mutableStateOf(JellyTransitionPhase.OPENING) }

    val latestVisible = rememberUpdatedState(visible)
    val latestOnDismiss = rememberUpdatedState(onDismiss)
    val latestOnMountedChanged = rememberUpdatedState(onMountedChanged)

    val reducedMotion = remember(context) {
        runCatching {
            Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) <= 0f
        }.getOrDefault(false)
    }

    LaunchedEffect(visible, timeScale, transition) {
        phase = if (visible) JellyTransitionPhase.OPENING else JellyTransitionPhase.CLOSING
        val target = if (visible) 1f else 0f
        val spec = if (visible) {
            transition.openAnimationSpec(timeScale = timeScale)
        } else {
            transition.closeAnimationSpec(timeScale = timeScale)
        }
        progress.animateTo(targetValue = target, animationSpec = spec)
    }

    val isMounted by remember {
        derivedStateOf {
            NowPlayingGlassOverlayMath.shouldStayMounted(
                visible = latestVisible.value,
                progress = progress.value,
            )
        }
    }

    LaunchedEffect(isMounted) {
        latestOnMountedChanged.value?.invoke(isMounted)
    }

    DisposableEffect(Unit) {
        onDispose {
            latestOnMountedChanged.value?.invoke(false)
        }
    }

    BackHandler(enabled = interceptBack && visible) {
        latestOnDismiss.value()
    }

    if (!isMounted) return

    val evaluateFrame: () -> JellyOverlayTransitionFrame = {
        transition.computeFrame(
            JellyOverlayTransitionContext(
                rawProgress = progress.value,
                phase = phase,
                isAnchored = false,
                flipUpward = true,
                defaultPivotX = 0.5f,
                defaultPivotY = 1.0f,
                densityPxPerDp = density.density,
                reducedMotion = reducedMotion,
            ),
        )
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .drawBehind {
                val frame = evaluateFrame()
                val scrimAlpha = NowPlayingGlassOverlayMath.computeScrimAlpha(
                    backdropBlurFraction = frame.backdropBlurFraction,
                    maxScrimAlpha = NowPlayingGlassOverlayMath.SHARE_SCRIM_ALPHA,
                )
                if (scrimAlpha > 0.001f) {
                    drawRect(Color.Black.copy(alpha = scrimAlpha))
                }
            },
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .blockPointersWhenOutgoing(isOutgoing = !visible)
                .then(if (!visible) Modifier.clearAndSetSemantics {} else Modifier)
                .graphicsLayer {
                    val frame = evaluateFrame()
                    scaleX = frame.scaleX
                    scaleY = frame.scaleY
                    translationY = frame.translationYPx
                    alpha = frame.alpha
                    transformOrigin = TransformOrigin(frame.pivotX, frame.pivotY)
                },
        ) {
            content()
        }
    }
}
