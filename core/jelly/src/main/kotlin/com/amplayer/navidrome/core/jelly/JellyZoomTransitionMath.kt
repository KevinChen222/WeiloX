package com.amplayer.navidrome.core.jelly

import androidx.compose.runtime.Immutable
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.util.lerp
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Active phase of a shared-element card/album zoom transition.
 */
enum class JellyZoomPhase {
    OPENING,
    DRAGGING,
    CANCELING,
    CLOSING,
    SETTLED,
}

/**
 * Per-frame pure geometry and opacity snapshot emitted by [JellyZoomTransitionMath.computeFrame].
 *
 * Designed to be read exclusively inside Compose `graphicsLayer` / `drawWithContent` phases for
 * 120Hz zero-recomposition, zero-Path-allocation rendering.
 */
@Immutable
data class JellyZoomFrame(
    val containerRect: Rect,
    val containerCornerRadiusPx: Float,
    val contentScale: Float,
    val artworkRect: Rect,
    val artworkCornerDp: Float,
    val detailContentAlpha: Float,
    val topChromeAlpha: Float,
    val cardBackgroundAlpha: Float,
    val backdropScrimAlpha: Float,
    val isSharedArtworkVisible: Boolean,
    val isHeroArtworkVisible: Boolean,
    val clipContainer: Boolean,
    val contentZoom: Float = 1f,
    val viewportClipRect: Rect? = null,
    val sharedArtworkAlpha: Float = if (isSharedArtworkVisible) 1f else 0f,
    val sourceOverlayAlpha: Float = 0f,
)

/**
 * Interactive 2D cover-drag state derived from finger displacement on the album cover region.
 */
@Immutable
data class JellyZoomDragState(
    val progress: Float,
    val offsetPx: Offset,
)

/**
 * Layer-0 pure Kotlin 120Hz physics & geometry kernel for source-tile <-> full-screen album
 * zoom transitions with interactive 2D cover drag, fling-overshoot curved spring return, and
 * seamless shared square artwork handoff.
 */
@Immutable
object JellyZoomTransitionMath {

    /**
     * Locked overdamped bloom open spring (`damping = 1.20, stiffness = 759`, equivalent to
     * `k = 247 @ 1.75x`): crisp, zero-overshoot acceleration into full-screen album detail.
     */
    val OpenProfile = JellySpringProfile(
        dampingRatio = 1.20f,
        stiffness = 759f,
        visibilityThreshold = 0.0008f,
    )

    /**
     * Locked overdamped liquid collapse spring (`damping = 1.20, stiffness = 327`, equivalent to
     * `k = 200 @ 1.28x`): contracts smoothly into the source album tile with zero overshoot and
     * sub-pixel tail convergence (`visibilityThreshold = 0.0004f`).
     */
    val CloseProfile = JellySpringProfile(
        dampingRatio = 1.20f,
        stiffness = 327f,
        visibilityThreshold = 0.0004f,
    )

    /**
     * Critically damped 2D fling-return spring for `(offsetX, offsetY)` when dismissing via
     * cover drag/fling: preserves curved horizontal momentum while curbing downward tail dip.
     */
    val FlingReturnOffsetProfile = JellySpringProfile(
        dampingRatio = 1.0f,
        stiffness = 215f,
        visibilityThreshold = 0.5f,
    )

    /** Crisp zero-jitter cancel-return spring when a cover drag is released below threshold. */
    val CancelReturnProfile = JellySpringProfile(
        dampingRatio = 0.92f,
        stiffness = 240f,
        visibilityThreshold = 0.0015f,
    )

    const val HERO_HANDOFF_REVEAL_PROGRESS: Float = 0.993f
    const val SETTLED_HANDOFF_PROGRESS: Float = 0.997f
    const val CLOSE_SETTLE_PROGRESS: Float = 0.00075f
    const val CLOSE_SETTLE_OFFSET_PX: Float = 0.75f
    const val CLOSE_TOUCH_UNBLOCK_PROGRESS: Float = 0.045f
    const val CLOSE_TOUCH_UNBLOCK_OFFSET_PX: Float = 6.0f
    const val CLIP_EDGE_EPSILON_PX: Float = 1.5f
    const val VIEWPORT_CLIP_RELEASE_PROGRESS: Float = 0.38f
    const val MID_FLIGHT_CORNER_DP: Float = 32f
    const val OPEN_CONTENT_PORTAL_ZOOM_EXTRA: Float = 0.020f

    /**
     * Default album detail hero artwork corner radius (dp).
     * Must remain synchronized with `AmArtworkRadii.DetailHeroDp` (`12f`) in `:core:designsystem-am`
     * so shared-artwork handoffs settle with zero corner discontinuity.
     */
    const val DEFAULT_HERO_CORNER_DP: Float = 12f
    const val MAX_SCRIM_ALPHA: Float = 0.34f
    const val DRAG_DISMISS_DISTANCE_DP: Float = 82f
    const val DRAG_DISMISS_VELOCITY_DP_PER_SEC: Float = 460f
    const val MAX_FLING_VELOCITY_DP_PER_SEC: Float = 3600f
    const val DOWNWARD_CLOSING_VELOCITY_DAMPING: Float = 0.45f
    const val MAX_DOWNWARD_CLOSING_VELOCITY_DP_PER_SEC: Float = 900f

    /**
     * Derives the interior ancestor clip viewport (in host coordinates) when [sourceVisibleRect] is
     * clipped by an inner scrollable container (such as a `LazyVerticalGrid` below a pinned top bar).
     * Returns `null` when the source card is unclipped or only clipped by [fullViewportRect] edges.
     */
    fun resolveSourceViewportClipRect(
        sourceArtworkRect: Rect,
        sourceVisibleRect: Rect?,
        fullViewportRect: Rect,
    ): Rect? {
        if (sourceVisibleRect == null || sourceVisibleRect.isEmpty || sourceArtworkRect.isEmpty) {
            return null
        }
        if (
            !sourceVisibleRect.left.isFinite() || !sourceVisibleRect.top.isFinite() ||
            !sourceVisibleRect.right.isFinite() || !sourceVisibleRect.bottom.isFinite() ||
            !sourceArtworkRect.left.isFinite() || !sourceArtworkRect.top.isFinite() ||
            !sourceArtworkRect.right.isFinite() || !sourceArtworkRect.bottom.isFinite()
        ) {
            return null
        }

        val clipLeft = if (sourceVisibleRect.left > sourceArtworkRect.left + CLIP_EDGE_EPSILON_PX) {
            sourceVisibleRect.left.coerceIn(fullViewportRect.left, fullViewportRect.right)
        } else {
            fullViewportRect.left
        }
        val clipTop = if (sourceVisibleRect.top > sourceArtworkRect.top + CLIP_EDGE_EPSILON_PX) {
            sourceVisibleRect.top.coerceIn(fullViewportRect.top, fullViewportRect.bottom)
        } else {
            fullViewportRect.top
        }
        val clipRight = if (sourceVisibleRect.right < sourceArtworkRect.right - CLIP_EDGE_EPSILON_PX) {
            sourceVisibleRect.right.coerceIn(clipLeft, fullViewportRect.right)
        } else {
            fullViewportRect.right
        }
        val clipBottom = if (sourceVisibleRect.bottom < sourceArtworkRect.bottom - CLIP_EDGE_EPSILON_PX) {
            sourceVisibleRect.bottom.coerceIn(clipTop, fullViewportRect.bottom)
        } else {
            fullViewportRect.bottom
        }

        val hasInteriorClip =
            clipLeft > fullViewportRect.left + CLIP_EDGE_EPSILON_PX ||
                clipTop > fullViewportRect.top + CLIP_EDGE_EPSILON_PX ||
                clipRight < fullViewportRect.right - CLIP_EDGE_EPSILON_PX ||
                clipBottom < fullViewportRect.bottom - CLIP_EDGE_EPSILON_PX
        if (!hasInteriorClip) return null
        if (clipRight - clipLeft <= 1f || clipBottom - clipTop <= 1f) return null

        return Rect(
            left = clipLeft,
            top = clipTop,
            right = clipRight,
            bottom = clipBottom,
        )
    }

    /**
     * Returns true once a closing transition has visually landed within sub-pixel tolerance of the
     * source album tile (`progress <= 0.075%` and `offset <= 0.75px`), avoiding both visible
     * snap-cuts on overdamped tails and lingering overlays during scrolling.
     */
    fun isCloseVisuallySettled(
        rawProgress: Float,
        offsetPx: Offset,
    ): Boolean {
        val p = if (rawProgress.isFinite()) rawProgress else 0f
        val dx = if (offsetPx.x.isFinite()) offsetPx.x else 0f
        val dy = if (offsetPx.y.isFinite()) offsetPx.y else 0f
        return p <= CLOSE_SETTLE_PROGRESS && hypot(dx, dy) <= CLOSE_SETTLE_OFFSET_PX
    }

    /**
     * Returns true while a closing flight is still visibly mid-air and should absorb stray taps.
     */
    fun shouldBlockUnderlyingTouches(
        phase: JellyZoomPhase,
        rawProgress: Float,
        offsetPx: Offset,
    ): Boolean {
        if (phase != JellyZoomPhase.CLOSING) return false
        val p = if (rawProgress.isFinite()) rawProgress else 0f
        val dx = if (offsetPx.x.isFinite()) offsetPx.x else 0f
        val dy = if (offsetPx.y.isFinite()) offsetPx.y else 0f
        return p > CLOSE_TOUCH_UNBLOCK_PROGRESS || hypot(dx, dy) > CLOSE_TOUCH_UNBLOCK_OFFSET_PX
    }

    /**
     * Returns true while the closing album's hosted detail content (`detailContentAlpha > 0f`)
     * is still visibly fading out; once false, the detail screen can unmount cleanly with zero
     * visual pop while the shared artwork finishes flying back to its slot.
     */
    fun isClosingDetailContentVisible(
        rawProgress: Float,
        hasClosingOriginRect: Boolean,
        closingFromScrolledHero: Boolean,
        closingFromMidOpen: Boolean,
    ): Boolean {
        val p = if (rawProgress.isFinite()) rawProgress.coerceIn(0f, 1f) else 0f
        val threshold = when {
            hasClosingOriginRect -> 0.14f
            closingFromScrolledHero || closingFromMidOpen -> 0.12f
            else -> 0.24f
        }
        return p > threshold
    }

    /**
     * Maps live 2D finger displacement [dragDeltaPx] on the cover area into normalized scale
     * [JellyZoomDragState.progress] (`1.0f` down to `0.56f`) and damped follow [offsetPx].
     */
    fun computeInteractiveDrag(
        dragDeltaPx: Offset,
        viewportWidthPx: Float,
        viewportHeightPx: Float,
    ): JellyZoomDragState {
        val dx = if (dragDeltaPx.x.isFinite()) dragDeltaPx.x else 0f
        val dy = if (dragDeltaPx.y.isFinite()) dragDeltaPx.y else 0f
        val w = viewportWidthPx.coerceAtLeast(1f)
        val h = viewportHeightPx.coerceAtLeast(1f)

        val dist = hypot(dx, dy)
        val travelRef = minOf(w, h) * 0.88f
        val normalizedDist = (dist / travelRef).coerceAtLeast(0f)
        // Smooth rubber-band shrink matching reference video (detaches rapidly to ~0.50 scale)
        val shrinkAmount = JellyPhysics.rubberBand(
            excess = normalizedDist * 0.72f,
            maxBreach = 0.52f,
            resistance = 1.55f,
        )
        val progress = (1f - shrinkAmount).coerceIn(0.48f, 1f)

        // Direct 1:1 follow within natural reach with gentle edge damping
        val followX = dx * 0.88f
        val followY = if (dy >= 0f) {
            dy * 0.88f
        } else {
            // Upward drag after detaching is softly resisted so card stays controllable
            -JellyPhysics.rubberBand(-dy * 0.65f, h * 0.24f, resistance = 1.8f)
        }
        return JellyZoomDragState(
            progress = progress,
            offsetPx = Offset(followX, followY),
        )
    }

    /**
     * Decides whether releasing an interactive cover drag should commit zoom-dismiss (returning to
     * source cover) or cancel back to full screen.
     */
    fun shouldCommitDismiss(
        dragDeltaPx: Offset,
        velocityPxPerSec: Offset,
        densityPxPerDp: Float,
    ): Boolean {
        val dp = densityPxPerDp.coerceAtLeast(1f)
        val dx = if (dragDeltaPx.x.isFinite()) dragDeltaPx.x else 0f
        val dy = if (dragDeltaPx.y.isFinite()) dragDeltaPx.y else 0f
        val vx = if (velocityPxPerSec.x.isFinite()) velocityPxPerSec.x else 0f
        val vy = if (velocityPxPerSec.y.isFinite()) velocityPxPerSec.y else 0f

        val speed = hypot(vx, vy)
        val distance = hypot(dx, dy)
        val velocityThreshold = DRAG_DISMISS_VELOCITY_DP_PER_SEC * dp
        val distanceThreshold = DRAG_DISMISS_DISTANCE_DP * dp

        // Reject pure upward fling with minimal downward/horizontal displacement (user meant to cancel/scroll)
        val isStronglyUpwardFling = vy < -velocityThreshold && abs(vy) > abs(vx) * 1.6f && dy < distanceThreshold * 0.5f
        if (isStronglyUpwardFling) return false

        return distance >= distanceThreshold || speed >= velocityThreshold
    }

    /**
     * Clamps raw 2D fling velocity so fast flicks produce dramatic, controlled overshoot and
     * snappy curved acceleration back into the source tile without flying off into infinity.
     */
    fun clampFlingVelocity(
        velocityPxPerSec: Offset,
        densityPxPerDp: Float,
    ): Offset {
        val dp = densityPxPerDp.coerceAtLeast(1f)
        val maxV = MAX_FLING_VELOCITY_DP_PER_SEC * dp
        val vx = if (velocityPxPerSec.x.isFinite()) velocityPxPerSec.x else 0f
        val vy = if (velocityPxPerSec.y.isFinite()) velocityPxPerSec.y else 0f
        val mag = hypot(vx, vy)
        return if (mag > maxV && mag > 1f) {
            val scale = maxV / mag
            Offset(vx * scale, vy * scale)
        } else {
            Offset(vx, vy)
        }
    }

    /**
     * Applies directional damping to downward release velocity when the card is already below
     * its source anchor (`startOffsetY > 0 && vy > 0`), preventing fast pull-down releases from
     * overshooting into bottom navigation chrome while preserving horizontal/return arcs.
     */
    fun dampenClosingReleaseVelocity(
        vx: Float,
        vy: Float,
        startOffsetY: Float,
        densityPxPerDp: Float = 1f,
    ): Offset {
        val safeVx = if (vx.isFinite()) vx else 0f; val safeVy = if (vy.isFinite()) vy else 0f
        val safeStartY = if (startOffsetY.isFinite()) startOffsetY else 0f
        if (safeStartY <= 0f || safeVy <= 0f) return Offset(safeVx, safeVy)
        val maxDown = MAX_DOWNWARD_CLOSING_VELOCITY_DP_PER_SEC * densityPxPerDp.coerceAtLeast(1f)
        return Offset(safeVx, (safeVy * DOWNWARD_CLOSING_VELOCITY_DAMPING).coerceAtMost(maxDown))
    }

    /**
     * Computes exact single-frame geometry and alphas for the zooming Album card and its shared
     * square artwork.
     */
    fun computeFrame(
        rawProgress: Float,
        offsetPx: Offset,
        phase: JellyZoomPhase,
        sourceArtworkRect: Rect,
        fullViewportRect: Rect,
        targetHeroArtworkRect: Rect,
        sourceCornerDp: Float,
        targetHeroCornerDp: Float = DEFAULT_HERO_CORNER_DP,
        screenCornerRadiusPx: Float,
        densityPxPerDp: Float,
        settledHandoffLatched: Boolean = false,
        closingOriginRect: Rect? = null,
        closingOriginCornerPx: Float? = null,
        sourceVisibleRect: Rect? = null,
        closingFromScrolledHero: Boolean = false,
        closingFromMidOpen: Boolean = false,
        reversingFromTightClose: Boolean = false,
        isDynamicFullBleed: Boolean = false,
    ): JellyZoomFrame {
        val dp = densityPxPerDp.coerceAtLeast(1f)
        val overshoot = JellyPhysics.decomposeOvershoot(rawProgress)
        val p = overshoot.clamped
        val dx = if (offsetPx.x.isFinite()) offsetPx.x else 0f
        val dy = if (offsetPx.y.isFinite()) offsetPx.y else 0f

        val fullW = fullViewportRect.width.coerceAtLeast(1f)
        val fullH = fullViewportRect.height.coerceAtLeast(1f)
        val fullCX = fullViewportRect.center.x
        val fullCY = fullViewportRect.center.y

        val srcW = sourceArtworkRect.width.coerceAtLeast(1f)
        val srcH = sourceArtworkRect.height.coerceAtLeast(1f)
        val srcCX = sourceArtworkRect.center.x
        val srcCY = sourceArtworkRect.center.y

        val isDragging = phase == JellyZoomPhase.DRAGGING
        val isCanceling = phase == JellyZoomPhase.CANCELING
        val isDragGeometry = isDragging || isCanceling
        val isClosing = phase == JellyZoomPhase.CLOSING
        val dragDismissOrigin = if (isClosing && closingOriginRect != null && !closingOriginRect.isEmpty) {
            closingOriginRect
        } else {
            null
        }
        val isDragDismissClosing = dragDismissOrigin != null
        val isScrolledHeroClosing = isClosing && !isDragDismissClosing && closingFromScrolledHero
        val isNormalSettledClosing = isClosing && !isDragDismissClosing && !isScrolledHeroClosing && !closingFromMidOpen
        val isTightCloseReversalOpen = phase == JellyZoomPhase.OPENING && reversingFromTightClose
        val isDynamicTightClose = isDynamicFullBleed && (isNormalSettledClosing || isTightCloseReversalOpen)
        val useTightContainerShell = !isDynamicTightClose && (isNormalSettledClosing || isTightCloseReversalOpen)
        val isSettled = settledHandoffLatched && !isDragGeometry && !isClosing && abs(dx) < 0.5f && abs(dy) < 0.5f

        val normalHeightT = p * (0.58f + 0.42f * p)
        val isSquareSource = abs(srcW - srcH) <= 1.5f
        val isTallPortraitSource = !isSquareSource && srcH > srcW

        val normalArtworkRect: Rect?
        val containerRect: Rect
        if (isDragGeometry) {
            normalArtworkRect = null
            val cardW = (fullW * p).coerceAtLeast(srcW)
            val cardH = (fullH * p).coerceAtLeast(srcH)
            val cardCX = fullCX + dx; val cardCY = fullCY + dy
            containerRect = Rect(cardCX - cardW * 0.5f, cardCY - cardH * 0.5f, cardCX + cardW * 0.5f, cardCY + cardH * 0.5f)
        } else if (dragDismissOrigin != null) {
            normalArtworkRect = null
            val widthT = p; val heightT = p * p
            val cardW = lerp(srcW, dragDismissOrigin.width.coerceAtLeast(1f), widthT).coerceAtLeast(1f)
            val cardH = lerp(srcH, dragDismissOrigin.height.coerceAtLeast(1f), heightT).coerceAtLeast(1f)
            // offsetPx starts at (origin.center - srcCenter) with live finger velocity so both
            // position (C0) and velocity (C1) are 100% continuous across finger lift.
            val cardCX = srcCX + dx; val cardCY = srcCY + dy
            containerRect = Rect(cardCX - cardW * 0.5f, cardCY - cardH * 0.5f, cardCX + cardW * 0.5f, cardCY + cardH * 0.5f)
        } else if (isDynamicTightClose) {
            normalArtworkRect = null
            val srcAspect = (srcH / srcW).coerceIn(0.5f, 1.6f)
            val cardW = lerp(srcW, fullW, p).coerceAtLeast(1f)
            val cardH = maxOf(lerp(srcH, fullH, p * p), minOf(fullH, lerp(srcH, fullW * srcAspect, p))).coerceAtLeast(1f)
            val effHeightT = if (fullH > srcH + 0.5f) ((cardH - srcH) / (fullH - srcH)).coerceIn(0f, 1f) else p * p
            val cardCX = lerp(srcCX, fullCX, p) + dx; val cardCY = lerp(srcCY, fullCY, effHeightT) + dy
            containerRect = Rect(cardCX - cardW * 0.5f, cardCY - cardH * 0.5f, cardCX + cardW * 0.5f, cardCY + cardH * 0.5f)
        } else if (useTightContainerShell) {
            // Normal settled close (and mid-close reversal back to OPENING): collapse/expand the
            // card shell tightly around the moving cover via marginT = smoothstep(p) * p so outer
            // backing tucks cleanly behind the artwork and reversing mid-close has 0px jump.
            val artL = lerp(sourceArtworkRect.left, targetHeroArtworkRect.left, normalHeightT) + dx
            val artTop = lerp(sourceArtworkRect.top, targetHeroArtworkRect.top, normalHeightT) + dy
            val artR = lerp(sourceArtworkRect.right, targetHeroArtworkRect.right, normalHeightT) + dx
            val artB = lerp(sourceArtworkRect.bottom, targetHeroArtworkRect.bottom, normalHeightT) + dy
            val artRect = Rect(artL, artTop, maxOf(artR, artL + 1f), maxOf(artB, artTop + 1f))
            normalArtworkRect = artRect

            val marginT = JellyPhysics.smoothstep(p) * p
            val marginL = (targetHeroArtworkRect.left - fullViewportRect.left).coerceAtLeast(0f)
            val marginTop = (targetHeroArtworkRect.top - fullViewportRect.top).coerceAtLeast(0f)
            val marginR = (fullViewportRect.right - targetHeroArtworkRect.right).coerceAtLeast(0f)
            val marginB = (fullViewportRect.bottom - targetHeroArtworkRect.bottom).coerceAtLeast(0f)
            containerRect = Rect(
                artRect.left - marginL * marginT, artRect.top - marginTop * marginT,
                artRect.right + marginR * marginT, artRect.bottom + marginB * marginT,
            )
        } else {
            normalArtworkRect = null
            // Direct spring-driven width with gently deferred height expansion; driving cardCX
            // by widthT and cardCY by normalHeightT guarantees all four edges (left, top, right, bottom)
            // move strictly monotonically from source to full viewport with zero vertical dip on
            // upper-screen cards and exact C0/C∞ continuity on mid-flight reversals.
            val widthT = p
            val cardW = lerp(srcW, fullW, widthT).coerceAtLeast(1f)
            val cardH = lerp(srcH, fullH, normalHeightT).coerceAtLeast(1f)
            val cardCX = lerp(srcCX, fullCX, widthT) + dx; val cardCY = lerp(srcCY, fullCY, normalHeightT) + dy
            containerRect = Rect(cardCX - cardW * 0.5f, cardCY - cardH * 0.5f, cardCX + cardW * 0.5f, cardCY + cardH * 0.5f)
        }

        val cardW = containerRect.width.coerceAtLeast(1f)
        val cardH = containerRect.height.coerceAtLeast(1f)
        val contentScale = (cardW / fullW).coerceIn(0.12f, 1f)

        val sourceCornerPx = (sourceCornerDp.coerceAtLeast(0f) * dp)
        val midCornerPx = maxOf(MID_FLIGHT_CORNER_DP * dp, screenCornerRadiusPx)
        val artworkRect: Rect
        val artworkCornerDp: Float
        if (isDragGeometry || isDragDismissClosing) {
            // Scaled position of AlbumDetailScreen's hero artwork inside the zooming card (top-center anchored)
            val scaledHeroW = (targetHeroArtworkRect.width * contentScale).coerceAtLeast(1f)
            val scaledHeroH = (targetHeroArtworkRect.height * contentScale).coerceAtLeast(1f)
            val scaledHeroCX = containerRect.center.x + (targetHeroArtworkRect.center.x - fullCX) * contentScale
            val scaledHeroTop = containerRect.top + (targetHeroArtworkRect.top - fullViewportRect.top) * contentScale
            val scaledHeroRect = Rect(
                left = scaledHeroCX - scaledHeroW * 0.5f,
                top = scaledHeroTop,
                right = scaledHeroCX + scaledHeroW * 0.5f,
                bottom = scaledHeroTop + scaledHeroH,
            )

            // Blend shared artwork cleanly between filling the top of containerRect near p=0
            // and resting at scaledHeroRect during interactive cover drag and fling-return.
            val artBlend = if (isDragGeometry) {
                1f
            } else {
                JellyPhysics.smootherstep(((p - 0.08f) / 0.68f).coerceIn(0f, 1f))
            }
            val srcAspectHOverW = (srcH / srcW).coerceIn(0.5f, 1.5f)
            val tileArtW = containerRect.width.coerceAtLeast(1f)
            val tileArtH = minOf(containerRect.height, tileArtW * srcAspectHOverW).coerceAtLeast(1f)
            val tileArtRect = Rect(
                left = containerRect.center.x - tileArtW * 0.5f,
                top = containerRect.top,
                right = containerRect.center.x + tileArtW * 0.5f,
                bottom = containerRect.top + tileArtH,
            )

            val artW: Float
            val artH: Float
            if (isSquareSource) {
                val rawSide = minOf(
                    lerp(tileArtRect.width, scaledHeroRect.width, artBlend),
                    lerp(tileArtRect.height, scaledHeroRect.height, artBlend),
                )
                val squareSide = minOf(rawSide, containerRect.width, containerRect.height).coerceAtLeast(1f)
                artW = squareSide
                artH = squareSide
            } else {
                artW = lerp(tileArtRect.width, scaledHeroRect.width, artBlend)
                    .coerceIn(1f, containerRect.width.coerceAtLeast(1f))
                artH = lerp(tileArtRect.height, scaledHeroRect.height, artBlend)
                    .coerceIn(1f, containerRect.height.coerceAtLeast(1f))
            }

            val minCX = containerRect.left + artW * 0.5f
            val maxCX = (containerRect.right - artW * 0.5f).coerceAtLeast(minCX)
            val artCX = lerp(tileArtRect.center.x, scaledHeroRect.center.x, artBlend)
                .coerceIn(minCX, maxCX)
            val minCY = containerRect.top + artH * 0.5f
            val maxCY = (containerRect.bottom - artH * 0.5f).coerceAtLeast(minCY)
            val artCY = lerp(tileArtRect.center.y, scaledHeroRect.center.y, artBlend)
                .coerceIn(minCY, maxCY)
            artworkRect = Rect(
                left = artCX - artW * 0.5f,
                top = artCY - artH * 0.5f,
                right = artCX + artW * 0.5f,
                bottom = artCY + artH * 0.5f,
            )
            artworkCornerDp = lerp(
                sourceCornerDp.coerceAtLeast(0f),
                targetHeroCornerDp.coerceAtLeast(0f) * contentScale,
                artBlend,
            )
        } else if (isScrolledHeroClosing) {
            // Closing from a scrolled AlbumDetailScreen where the real hero cover is occluded or
            // off-screen: cross-fade directly into a clean source-aspect tile hugging containerRect.
            val srcAspectHOverW = (srcH / srcW).coerceIn(0.5f, 1.5f)
            val tileArtW = containerRect.width.coerceAtLeast(1f)
            val tileArtH = minOf(containerRect.height, tileArtW * srcAspectHOverW).coerceAtLeast(1f)
            artworkRect = Rect(
                left = containerRect.center.x - tileArtW * 0.5f,
                top = containerRect.top,
                right = containerRect.center.x + tileArtW * 0.5f,
                bottom = containerRect.top + tileArtH,
            )
            val scrolledCornerPx = when {
                p < 0.38f -> lerp(sourceCornerPx, midCornerPx, JellyPhysics.smoothstep(p / 0.38f))
                else -> lerp(midCornerPx, screenCornerRadiusPx, JellyPhysics.smoothstep((p - 0.38f) / 0.62f))
            }.coerceIn(0f, minOf(cardW, cardH) * 0.5f)
            artworkCornerDp = (scrolledCornerPx / dp).coerceAtLeast(0f)
        } else {
            // Normal OPENING / CLOSING / SETTLED: direct monotonic interpolation driven by
            // normalHeightT guarantees zero directional reversal on upper-half cards, exact 1:1
            // square preservation, strict containment inside containerRect for on-screen cards,
            // and exact C0/C∞ continuity on mid-flight open <-> close reversals.
            artworkRect = normalArtworkRect ?: run {
                val artL = lerp(sourceArtworkRect.left, targetHeroArtworkRect.left, normalHeightT) + dx
                val artTop = lerp(sourceArtworkRect.top, targetHeroArtworkRect.top, normalHeightT) + dy
                val artR = lerp(sourceArtworkRect.right, targetHeroArtworkRect.right, normalHeightT) + dx
                val artB = lerp(sourceArtworkRect.bottom, targetHeroArtworkRect.bottom, normalHeightT) + dy
                Rect(artL, artTop, maxOf(artR, artL + 1f), maxOf(artB, artTop + 1f))
            }
            artworkCornerDp = lerp(
                sourceCornerDp.coerceAtLeast(0f),
                targetHeroCornerDp.coerceAtLeast(0f),
                normalHeightT,
            )
        }

        val containerCornerRadiusPx = when {
            isSettled -> 0f
            isDragGeometry -> lerp(
                midCornerPx,
                screenCornerRadiusPx.coerceAtLeast(24f * dp),
                ((p - 0.85f) / 0.15f).coerceIn(0f, 1f),
            )
            isDragDismissClosing -> {
                val startCornerPx = (closingOriginCornerPx ?: midCornerPx).coerceAtLeast(0f)
                lerp(sourceCornerPx, startCornerPx, JellyPhysics.smoothstep(p))
            }
            isDynamicTightClose -> lerp(sourceCornerPx, screenCornerRadiusPx, JellyPhysics.smoothstep(p))
            useTightContainerShell -> {
                // Concentric corner tightening: outer shell converges smoothly onto the artwork's
                // corner radius and never clips the inner cover corners as the margin collapses.
                val artCornerPx = artworkCornerDp.coerceAtLeast(0f) * dp
                val targetOuterCornerPx = lerp(artCornerPx, screenCornerRadiusPx, JellyPhysics.smoothstep(p))
                val minMarginPx = minOf(
                    (artworkRect.left - containerRect.left).coerceAtLeast(0f),
                    (artworkRect.top - containerRect.top).coerceAtLeast(0f),
                    (containerRect.right - artworkRect.right).coerceAtLeast(0f),
                    (containerRect.bottom - artworkRect.bottom).coerceAtLeast(0f),
                )
                targetOuterCornerPx.coerceAtMost(artCornerPx + minMarginPx * 2.4f)
            }
            // Liquid-menu-inspired delayed corner tightening on open / mid-open reversal.
            p < 0.38f -> lerp(sourceCornerPx, midCornerPx, JellyPhysics.smoothstep(p / 0.38f))
            else -> lerp(midCornerPx, screenCornerRadiusPx, JellyPhysics.smoothstep((p - 0.38f) / 0.62f))
        }.coerceIn(0f, minOf(cardW, cardH) * 0.5f)

        // Synchronize detail content fade with container collapse so text disappears cleanly
        // before the shell tucks into the cover and never overlaps editorial source overlays.
        val detailContentAlpha = when {
            isSettled -> 1f
            isDragGeometry -> 1f
            isDragDismissClosing -> JellyPhysics.smootherstep(((p - 0.14f) / 0.44f).coerceIn(0f, 1f))
            useTightContainerShell || isDynamicTightClose -> JellyPhysics.smootherstep(((p - 0.24f) / 0.36f).coerceIn(0f, 1f))
            isClosing -> JellyPhysics.smootherstep(((p - 0.12f) / 0.38f).coerceIn(0f, 1f))
            isTallPortraitSource -> JellyPhysics.smootherstep(((p - 0.20f) / 0.36f).coerceIn(0f, 1f))
            else -> JellyPhysics.smootherstep(((p - 0.05f) / 0.36f).coerceIn(0f, 1f))
        }

        // Subtle liquid-menu-inspired portal zoom settle on opening launch (1.020 -> 1.000)
        val contentZoom = when {
            isSettled || isDragGeometry || isClosing || isTightCloseReversalOpen -> 1f
            else -> {
                val launchPortal = (1f - JellyPhysics.easeOutCubic(p)) * OPEN_CONTENT_PORTAL_ZOOM_EXTRA
                val bloomOvershoot = overshoot.upperBreach * 0.25f
                (1f + launchPortal + bloomOvershoot).coerceIn(1f, 1.04f)
            }
        }

        // Top navigation bar (< and [Share | •••]) stays hidden while card flies/drags, fading in near rest
        val topChromeAlpha = when {
            isSettled -> 1f
            isDragGeometry -> JellyPhysics.smoothstep(((p - 0.92f) / 0.08f).coerceIn(0f, 1f))
            isDragDismissClosing -> {
                val releaseP = (dragDismissOrigin.width / fullW).coerceIn(0f, 1f)
                val startChrome = JellyPhysics.smoothstep(((releaseP - 0.92f) / 0.08f).coerceIn(0f, 1f))
                startChrome * JellyPhysics.smoothstep(((p - 0.80f) / 0.20f).coerceIn(0f, 1f))
            }
            isClosing || isTightCloseReversalOpen -> JellyPhysics.smoothstep(((p - 0.80f) / 0.18f).coerceIn(0f, 1f))
            else -> JellyPhysics.smoothstep(((p - 0.64f) / 0.30f).coerceIn(0f, 1f))
        }

        // Keep card backing solid while the shell wraps the cover; on normal settled close,
        // dissolve only the final sub-6px seam (p = 0.12 -> 0.04) so no translucent ghost halo forms.
        val cardBackgroundAlpha = when {
            isSettled || isDragGeometry -> 1f
            isDragDismissClosing -> JellyPhysics.smoothstep(((p - 0.14f) / 0.16f).coerceIn(0f, 1f))
            isDynamicTightClose -> JellyPhysics.smoothstep(((p - 0.14f) / 0.18f).coerceIn(0f, 1f))
            useTightContainerShell -> JellyPhysics.smoothstep(((p - 0.04f) / 0.08f).coerceIn(0f, 1f))
            isClosing -> JellyPhysics.smoothstep(((p - 0.12f) / 0.14f).coerceIn(0f, 1f))
            else -> JellyPhysics.smoothstep(((p - 0.02f) / 0.14f).coerceIn(0f, 1f))
        }

        val backdropScrimAlpha = when {
            isSettled -> 0f
            isDragGeometry -> (MAX_SCRIM_ALPHA * ((p - 0.56f) / 0.44f).coerceIn(0f, 1f))
            isDragDismissClosing -> {
                val releaseP = (dragDismissOrigin.width / fullW).coerceIn(0f, 1f)
                val startScrim = MAX_SCRIM_ALPHA * ((releaseP - 0.56f) / 0.44f).coerceIn(0f, 1f)
                startScrim * JellyPhysics.smoothstep(p)
            }
            else -> MAX_SCRIM_ALPHA * JellyPhysics.smoothstep(p)
        }

        val hasOffset = abs(dx) >= 0.5f || abs(dy) >= 0.5f
        val isHeroArtworkVisible = isSettled ||
            isScrolledHeroClosing ||
            (p >= HERO_HANDOFF_REVEAL_PROGRESS && !hasOffset && !isDragGeometry && !isClosing)
        val isSharedArtworkVisible = !isSettled && (p < SETTLED_HANDOFF_PROGRESS || hasOffset || isDragGeometry || isClosing)
        val sharedArtworkAlpha = when {
            !isSharedArtworkVisible -> 0f
            isScrolledHeroClosing -> JellyPhysics.smootherstep(((0.50f - p) / 0.34f).coerceIn(0f, 1f))
            else -> 1f
        }
        val sourceOverlayAlpha = when {
            isSettled || isDragGeometry -> 0f
            useTightContainerShell || isDynamicTightClose ->
                (1f - JellyPhysics.smoothstep(((p - 0.02f) / 0.18f).coerceIn(0f, 1f))) * sharedArtworkAlpha
            else -> (1f - JellyPhysics.smoothstep((p / 0.22f).coerceIn(0f, 1f))) * sharedArtworkAlpha
        }
        val clipContainer = !isSettled && (p < SETTLED_HANDOFF_PROGRESS || hasOffset || isDragGeometry || isClosing)

        val sourceViewportClip = if (isSettled || isDragGeometry) {
            null
        } else {
            resolveSourceViewportClipRect(
                sourceArtworkRect = sourceArtworkRect,
                sourceVisibleRect = sourceVisibleRect,
                fullViewportRect = fullViewportRect,
            )
        }
        val viewportClipRect = if (sourceViewportClip == null) {
            null
        } else {
            val clipReleaseT = JellyPhysics.smoothstep(
                (p / VIEWPORT_CLIP_RELEASE_PROGRESS).coerceIn(0f, 1f),
            )
            if (clipReleaseT >= 0.999f) {
                null
            } else {
                Rect(
                    left = lerp(sourceViewportClip.left, fullViewportRect.left, clipReleaseT),
                    top = lerp(sourceViewportClip.top, fullViewportRect.top, clipReleaseT),
                    right = lerp(sourceViewportClip.right, fullViewportRect.right, clipReleaseT),
                    bottom = lerp(sourceViewportClip.bottom, fullViewportRect.bottom, clipReleaseT),
                )
            }
        }

        return JellyZoomFrame(
            containerRect = containerRect,
            containerCornerRadiusPx = containerCornerRadiusPx,
            contentScale = contentScale,
            artworkRect = artworkRect,
            artworkCornerDp = artworkCornerDp,
            detailContentAlpha = detailContentAlpha,
            topChromeAlpha = topChromeAlpha,
            cardBackgroundAlpha = cardBackgroundAlpha,
            backdropScrimAlpha = backdropScrimAlpha,
            isSharedArtworkVisible = isSharedArtworkVisible,
            isHeroArtworkVisible = isHeroArtworkVisible,
            clipContainer = clipContainer,
            contentZoom = contentZoom,
            viewportClipRect = viewportClipRect,
            sharedArtworkAlpha = sharedArtworkAlpha,
            sourceOverlayAlpha = sourceOverlayAlpha,
        )
    }
}
