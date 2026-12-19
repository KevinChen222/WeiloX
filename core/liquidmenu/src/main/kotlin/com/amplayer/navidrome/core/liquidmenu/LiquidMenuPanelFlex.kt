package com.amplayer.navidrome.core.liquidmenu

import androidx.compose.runtime.Immutable
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import com.amplayer.navidrome.core.jelly.JellyTimeScale
import kotlin.math.abs
import kotlin.math.sign
import kotlin.math.tanh

/**
 * Per-frame rubberband stretch, volume-preserving squash/stretch, and stretched-edge refraction
 * intensity parameters for the Liquid Menu container.
 */
@Immutable
data class LiquidMenuFlexFrame(
    val scaleX: Float = 1f,
    val scaleY: Float = 1f,
    val translationXPx: Float = 0f,
    val translationYPx: Float = 0f,
    val pivotX: Float = 0.5f,
    val pivotY: Float = 0f,
    val edgeGlowIntensity: Float = 0f,
    val edgeGlowSide: LiquidMenuPullEdge = LiquidMenuPullEdge.NONE,
    val touchXFraction: Float = 0.5f,
    val isSettled: Boolean = true,
) {
    companion object {
        val Rest: LiquidMenuFlexFrame = LiquidMenuFlexFrame()
    }
}

/**
 * Pure stateless target computation for [LiquidMenuPanelFlexEngine].
 *
 * Separates gentle internal drag responsiveness from elastic rubberband overscroll pull
 * beyond the panel's top or bottom bounds, keeping scale softly clamped via `tanh` and driving
 * subtle edge refraction intensity along the stretched edge. Always anchors horizontal pivot at
 * `0.5f` so stretching & narrowing stays strictly centered with zero right-skew.
 */
@Immutable
object LiquidMenuPanelFlexMath {

    private const val SCALE_SOFT_MIN: Float = 0.945f
    private const val SCALE_SOFT_MAX: Float = 1.050f
    private const val SCALE_SHOULDER: Float = 0.020f
    private const val INTERNAL_STRETCH_Y: Float = 0.010f
    private const val INTERNAL_STRETCH_X: Float = 0.006f
    private const val INTERNAL_TRANSLATE_Y_DP: Float = 3.2f
    private const val INTERNAL_TRANSLATE_X_DP: Float = 2.0f
    private const val MAX_OVERSCROLL_STRETCH_Y: Float = 0.036f
    private const val MAX_OVERSCROLL_STRETCH_X: Float = 0.020f
    private const val MAX_OVERSCROLL_TRANSLATE_Y_DP: Float = 13f
    private const val MAX_OVERSCROLL_TRANSLATE_X_DP: Float = 6.5f
    private const val OVERSCROLL_DECAY_Y_DP: Float = 120f
    private const val OVERSCROLL_DECAY_X_DP: Float = 128f
    private const val EDGE_GLOW_DECAY_DP: Float = 64f

    /**
     * Smooth `tanh` shoulder clamp preventing unrealistic distortion under extreme pull distances.
     */
    fun softClampScale(rawScale: Float): Float {
        if (!rawScale.isFinite()) return 1f
        val edge = rawScale.coerceIn(SCALE_SOFT_MIN, SCALE_SOFT_MAX)
        val excess = rawScale - edge
        if (abs(excess) <= 1e-6f) return edge
        return edge + SCALE_SHOULDER * tanh((excess * 0.65f / SCALE_SHOULDER).toDouble()).toFloat()
    }

    /**
     * Computes instantaneous target flex values from live drag coordinates in root space.
     */
    fun computeTarget(
        dragOriginInRoot: Offset,
        dragPositionInRoot: Offset,
        panelBoundsInRoot: Rect,
        opensAbove: Boolean,
        density: Float,
        verticalVelocityPxPerSec: Float = 0f,
    ): LiquidMenuFlexFrame {
        val safeDensity = if (density.isFinite() && density > 0f) density else 1f
        val width = panelBoundsInRoot.width.coerceAtLeast(1f)
        val height = panelBoundsInRoot.height.coerceAtLeast(1f)
        val pivotY = if (opensAbove) 1f else 0f
        val pivotDir = 1f - 2f * pivotY

        if (panelBoundsInRoot.isEmpty ||
            !dragOriginInRoot.x.isFinite() ||
            !dragOriginInRoot.y.isFinite() ||
            !dragPositionInRoot.x.isFinite() ||
            !dragPositionInRoot.y.isFinite()
        ) {
            return LiquidMenuFlexFrame(pivotX = 0.5f, pivotY = pivotY)
        }

        val clampedOrigin = Offset(
            x = dragOriginInRoot.x.coerceIn(panelBoundsInRoot.left, panelBoundsInRoot.right),
            y = dragOriginInRoot.y.coerceIn(panelBoundsInRoot.top, panelBoundsInRoot.bottom),
        )
        val clampedPos = Offset(
            x = dragPositionInRoot.x.coerceIn(panelBoundsInRoot.left, panelBoundsInRoot.right),
            y = dragPositionInRoot.y.coerceIn(panelBoundsInRoot.top, panelBoundsInRoot.bottom),
        )

        val internalX = clampedPos.x - clampedOrigin.x
        val internalY = clampedPos.y - clampedOrigin.y

        val overscrollBottomPx = (dragPositionInRoot.y - panelBoundsInRoot.bottom).coerceAtLeast(0f)
        val overscrollTopPx = (panelBoundsInRoot.top - dragPositionInRoot.y).coerceAtLeast(0f)
        val overscrollRightPx = (dragPositionInRoot.x - panelBoundsInRoot.right).coerceAtLeast(0f)
        val overscrollLeftPx = (panelBoundsInRoot.left - dragPositionInRoot.x).coerceAtLeast(0f)

        val signedOverY = overscrollBottomPx - overscrollTopPx
        val signedOverX = overscrollRightPx - overscrollLeftPx
        val absOverY = abs(signedOverY)
        val absOverX = abs(signedOverX)

        val overYNorm = tanh((absOverY / (OVERSCROLL_DECAY_Y_DP * safeDensity)).toDouble()).toFloat()
        val overXNorm = tanh((absOverX / (OVERSCROLL_DECAY_X_DP * safeDensity)).toDouble()).toFloat()

        // Expressive internal jelly flex when scrubbing inside bounds + generous rubberband pull past edge
        val internalStretchY = (abs(internalY) / height).coerceIn(0f, 1f) * INTERNAL_STRETCH_Y
        val internalStretchX = (abs(internalX) / width).coerceIn(0f, 1f) * INTERNAL_STRETCH_X

        val dyStretch = internalStretchY + MAX_OVERSCROLL_STRETCH_Y * overYNorm
        val dxStretch = internalStretchX + MAX_OVERSCROLL_STRETCH_X * overXNorm

        // Gentle vertical velocity inertia anchored at the opening edge
        val safeVelY = if (verticalVelocityPxPerSec.isFinite()) {
            verticalVelocityPxPerSec.coerceIn(-4800f * safeDensity, 4800f * safeDensity)
        } else {
            0f
        }
        val pulse = (safeVelY * pivotDir) / (6800f * safeDensity)
        val verticalPulsePx = pulse * 14f * safeDensity

        // Subtle volume-preserving squash-and-stretch following overall finger drag trend
        val rawScaleY = (1f + dyStretch - dxStretch * 0.40f) * (1f + verticalPulsePx / height)
        val rawScaleX = (1f + dxStretch - dyStretch * 0.65f) * (1f - pulse * 18f * safeDensity / width)

        val scaleX = softClampScale(rawScaleX)
        val scaleY = softClampScale(rawScaleY)

        val internalTranslateY = (internalY / height).coerceIn(-1f, 1f) * INTERNAL_TRANSLATE_Y_DP * safeDensity
        val internalTranslateX = (internalX / width).coerceIn(-1f, 1f) * INTERNAL_TRANSLATE_X_DP * safeDensity
        val overTranslateY = sign(signedOverY) * MAX_OVERSCROLL_TRANSLATE_Y_DP * safeDensity * overYNorm
        val overTranslateX = sign(signedOverX) * MAX_OVERSCROLL_TRANSLATE_X_DP * safeDensity * overXNorm

        val translationYPx = internalTranslateY + overTranslateY + verticalPulsePx * pivotDir * 0.45f
        val translationXPx = internalTranslateX + overTranslateX

        val edgeGlowSide: LiquidMenuPullEdge
        val edgeGlowIntensity: Float
        when {
            overscrollBottomPx > 1f -> {
                edgeGlowSide = LiquidMenuPullEdge.BOTTOM
                edgeGlowIntensity = tanh((overscrollBottomPx / (EDGE_GLOW_DECAY_DP * safeDensity)).toDouble())
                    .toFloat()
                    .coerceIn(0f, 1f)
            }

            overscrollTopPx > 1f -> {
                edgeGlowSide = LiquidMenuPullEdge.TOP
                edgeGlowIntensity = tanh((overscrollTopPx / (EDGE_GLOW_DECAY_DP * safeDensity)).toDouble())
                    .toFloat()
                    .coerceIn(0f, 1f)
            }

            else -> {
                edgeGlowSide = LiquidMenuPullEdge.NONE
                edgeGlowIntensity = 0f
            }
        }

        val touchXFraction = ((dragPositionInRoot.x - panelBoundsInRoot.left) / width).coerceIn(0f, 1f)

        return LiquidMenuFlexFrame(
            scaleX = scaleX,
            scaleY = scaleY,
            translationXPx = translationXPx,
            translationYPx = translationYPx,
            pivotX = 0.5f,
            pivotY = pivotY,
            edgeGlowIntensity = edgeGlowIntensity,
            edgeGlowSide = edgeGlowSide,
            touchXFraction = touchXFraction,
            isSettled = false,
        )
    }
}

/**
 * Stateful 120Hz analytical spring controller for restrained container rubberband stretch,
 * calm rebound release, vertical drag-trend pulse ([PulseSpring]), and stretched-edge optical
 * refraction boost — following overall finger pull trend without per-option wobble.
 *
 * Uses [TrackingSpring] (`zeta = 0.74, r = 0.22s`) with [RETARGET_IMPULSE] (`0.008f`) while
 * dragging, [PulseSpring] (`zeta = 0.78, r = 0.32s`) to filter vertical scrub velocity without
 * spiking on `null -> non-null` drag-ready handoffs, and [ReleaseSpring] (`zeta = 0.76, r = 0.34s`)
 * on finger lift for a composed, softly damped rebound.
 */
class LiquidMenuPanelFlexEngine {

    private val scaleXChannel = LiquidMenuSpringChannel(
        initialValue = 1f,
        initialSpec = ReleaseSpring,
        valueEpsilon = 0.0006f,
        velocityEpsilon = 0.006f,
    )
    private val scaleYChannel = LiquidMenuSpringChannel(
        initialValue = 1f,
        initialSpec = ReleaseSpring,
        valueEpsilon = 0.0006f,
        velocityEpsilon = 0.006f,
    )
    private val translationXChannel = LiquidMenuSpringChannel(
        initialValue = 0f,
        initialSpec = ReleaseSpring,
        valueEpsilon = 0.15f,
        velocityEpsilon = 1.5f,
    )
    private val translationYChannel = LiquidMenuSpringChannel(
        initialValue = 0f,
        initialSpec = ReleaseSpring,
        valueEpsilon = 0.15f,
        velocityEpsilon = 1.5f,
    )
    private val verticalTrackingChannel = LiquidMenuSpringChannel(
        initialValue = 0f,
        initialSpec = PulseSpring,
        valueEpsilon = 0.25f,
        velocityEpsilon = 2.5f,
    )
    private val edgeGlowChannel = LiquidMenuSpringChannel(
        initialValue = 0f,
        initialSpec = EdgeGlowReleaseSpring,
        valueEpsilon = 0.004f,
        velocityEpsilon = 0.02f,
    )
    private val touchXChannel = LiquidMenuSpringChannel(
        initialValue = 0.5f,
        initialSpec = EdgeGlowTrackingSpring,
        valueEpsilon = 0.004f,
        velocityEpsilon = 0.02f,
    )

    private var activePullEdge: LiquidMenuPullEdge = LiquidMenuPullEdge.NONE
    private var pivotY: Float = 0f
    private var activeDragOrigin: Offset? = null
    private var lastDragPosition: Offset? = null
    private var lastPanelBounds: Rect = Rect.Zero
    private var lastOpensAbove: Boolean = false
    private var lastDensity: Float = 1f

    var isDragging: Boolean = false
        private set

    val isSettled: Boolean
        get() = currentFrame().isSettled

    /**
     * Returns `true` when all 7 flex spring channels have converged to their current targets
     * (including during a stationary finger hold where [isDragging] remains `true`), allowing
     * [LiquidMenuOverlayHost] to park its 120Hz `withFrameNanos` loop until pointer movement.
     */
    internal val areAllChannelsSettled: Boolean
        get() = scaleXChannel.isSettled &&
            scaleYChannel.isSettled &&
            translationXChannel.isSettled &&
            translationYChannel.isSettled &&
            verticalTrackingChannel.isSettled &&
            edgeGlowChannel.isSettled &&
            touchXChannel.isSettled

    fun reset(opensAbove: Boolean = false) {
        scaleXChannel.snapTo(1f)
        scaleYChannel.snapTo(1f)
        translationXChannel.snapTo(0f)
        translationYChannel.snapTo(0f)
        verticalTrackingChannel.snapTo(0f)
        edgeGlowChannel.snapTo(0f)
        touchXChannel.snapTo(0.5f)
        activePullEdge = LiquidMenuPullEdge.NONE
        pivotY = if (opensAbove) 1f else 0f
        activeDragOrigin = null
        lastDragPosition = null
        lastPanelBounds = Rect.Zero
        lastOpensAbove = opensAbove
        isDragging = false
    }

    /**
     * Feeds a live root-space drag sample into the tracking and velocity-pulse springs.
     *
     * Resets [verticalTrackingChannel] cleanly on every `null -> non-null` drag-ready handoff or
     * origin change so crossing `contentProgress == 0.45f` produces zero impulse spike.
     */
    fun updateDrag(
        dragOriginInRoot: Offset,
        dragPositionInRoot: Offset,
        panelBoundsInRoot: Rect,
        opensAbove: Boolean,
        density: Float,
        dtSeconds: Float = 1f / 120f,
    ) {
        val wasDragging = isDragging
        val previousOrigin = activeDragOrigin
        val currentTranslationY = dragPositionInRoot.y - dragOriginInRoot.y

        isDragging = true
        pivotY = if (opensAbove) 1f else 0f
        activeDragOrigin = dragOriginInRoot
        lastDragPosition = dragPositionInRoot
        lastPanelBounds = panelBoundsInRoot
        lastOpensAbove = opensAbove
        if (density.isFinite() && density > 0f) {
            lastDensity = density
        }

        if (!wasDragging || previousOrigin != dragOriginInRoot) {
            // Zero-spike handoff when entering drag or crossing SCRUB_READY_PROGRESS (0.45f).
            verticalTrackingChannel.snapTo(currentTranslationY)
        } else {
            verticalTrackingChannel.retarget(currentTranslationY, PulseSpring)
        }

        retargetFromCurrentDrag(applyImpulse = wasDragging)
    }

    /**
     * Intentionally a no-op: menu panel flex follows only the overall finger drag trend and edge
     * pull rather than wobbling on discrete option-to-option transitions.
     */
    @Suppress("UNUSED_PARAMETER")
    fun pulseItemSwitch(
        deltaX: Float,
        deltaY: Float,
        density: Float = lastDensity,
        timeScale: Float = JellyTimeScale.DEFAULT_TIME_SCALE,
    ) = Unit

    /**
     * Releases the container into the elastic [ReleaseSpring] rebound back to rest.
     */
    fun release() {
        if (!isDragging) return
        isDragging = false
        activeDragOrigin = null
        lastDragPosition = null
        verticalTrackingChannel.snapTo(0f)

        scaleXChannel.retargetWithImpulse(1f, ReleaseSpring, RETARGET_IMPULSE)
        scaleYChannel.retargetWithImpulse(1f, ReleaseSpring, RETARGET_IMPULSE)
        translationXChannel.retargetWithImpulse(0f, ReleaseSpring, RETARGET_IMPULSE)
        translationYChannel.retargetWithImpulse(0f, ReleaseSpring, RETARGET_IMPULSE)
        edgeGlowChannel.retarget(0f, EdgeGlowReleaseSpring)
    }

    /**
     * Advances all flex springs by [dtSeconds] under [timeScale] and returns the current frame.
     */
    fun step(
        dtSeconds: Float,
        timeScale: Float = JellyTimeScale.DEFAULT_TIME_SCALE,
    ): LiquidMenuFlexFrame {
        if (dtSeconds.isFinite() && dtSeconds > 0f) {
            val safeScale = JellyTimeScale.clampTimeScale(timeScale)
            verticalTrackingChannel.step(dtSeconds, safeScale)
            if (isDragging) {
                retargetFromCurrentDrag(applyImpulse = true)
            }
            scaleXChannel.step(dtSeconds, safeScale)
            scaleYChannel.step(dtSeconds, safeScale)
            translationXChannel.step(dtSeconds, safeScale)
            translationYChannel.step(dtSeconds, safeScale)
            edgeGlowChannel.step(dtSeconds, safeScale)
            touchXChannel.step(dtSeconds, safeScale)
        }
        return currentFrame()
    }

    fun currentFrame(): LiquidMenuFlexFrame {
        val glow = edgeGlowChannel.value.coerceIn(0f, 1f)
        val side = if (glow <= 0.005f) {
            if (!isDragging) activePullEdge = LiquidMenuPullEdge.NONE
            LiquidMenuPullEdge.NONE
        } else {
            activePullEdge
        }

        val settled = !isDragging &&
            scaleXChannel.isSettled &&
            scaleYChannel.isSettled &&
            translationXChannel.isSettled &&
            translationYChannel.isSettled &&
            verticalTrackingChannel.isSettled &&
            edgeGlowChannel.isSettled

        return LiquidMenuFlexFrame(
            scaleX = scaleXChannel.value.coerceIn(0.84f, 1.16f),
            scaleY = scaleYChannel.value.coerceIn(0.84f, 1.16f),
            translationXPx = translationXChannel.value,
            translationYPx = translationYChannel.value,
            pivotX = 0.5f,
            pivotY = pivotY,
            edgeGlowIntensity = glow,
            edgeGlowSide = side,
            touchXFraction = touchXChannel.value.coerceIn(0f, 1f),
            isSettled = settled,
        )
    }

    /** Exposes vertical velocity pulse channel velocity (px/s) for verification tests. */
    internal fun verticalPulseVelocityPxPerSec(): Float = verticalTrackingChannel.velocity

    private fun retargetFromCurrentDrag(applyImpulse: Boolean) {
        val origin = activeDragOrigin ?: return
        val pos = lastDragPosition ?: return

        val target = LiquidMenuPanelFlexMath.computeTarget(
            dragOriginInRoot = origin,
            dragPositionInRoot = pos,
            panelBoundsInRoot = lastPanelBounds,
            opensAbove = lastOpensAbove,
            density = lastDensity,
            verticalVelocityPxPerSec = verticalTrackingChannel.velocity,
        )

        val impulse = if (applyImpulse) RETARGET_IMPULSE else 0f
        scaleXChannel.retargetWithImpulse(target.scaleX, TrackingSpring, impulse)
        scaleYChannel.retargetWithImpulse(target.scaleY, TrackingSpring, impulse)
        translationXChannel.retargetWithImpulse(target.translationXPx, TrackingSpring, impulse)
        translationYChannel.retargetWithImpulse(target.translationYPx, TrackingSpring, impulse)
        edgeGlowChannel.retarget(target.edgeGlowIntensity, EdgeGlowTrackingSpring)
        touchXChannel.retarget(target.touchXFraction, EdgeGlowTrackingSpring)

        if (target.edgeGlowSide != LiquidMenuPullEdge.NONE) {
            activePullEdge = target.edgeGlowSide
        }
    }

    companion object {
        /** Subtle continuous drag retargeting impulse factor (`8ms`). */
        const val RETARGET_IMPULSE: Float = 0.008f

        /** Smooth, well-damped tracking spring following overall finger trend (`zeta = 0.74, r = 0.22s`). */
        val TrackingSpring: LiquidMenuSpringSpec = LiquidMenuSpringSpec(
            dampingRatio = 0.74f,
            responseSeconds = 0.22f,
        )

        /** Refined elastic rebound spring on finger lift (`zeta = 0.76, r = 0.34s`, gentle ~2.5% settle). */
        val ReleaseSpring: LiquidMenuSpringSpec = LiquidMenuSpringSpec(
            dampingRatio = 0.76f,
            responseSeconds = 0.34f,
        )

        /** Smooth vertical velocity trend filter spring (`zeta = 0.78, r = 0.32s`). */
        val PulseSpring: LiquidMenuSpringSpec = LiquidMenuSpringSpec(
            dampingRatio = 0.78f,
            responseSeconds = 0.32f,
        )

        val EdgeGlowTrackingSpring: LiquidMenuSpringSpec = LiquidMenuSpringSpec(
            dampingRatio = 0.84f,
            responseSeconds = 0.15f,
        )

        val EdgeGlowReleaseSpring: LiquidMenuSpringSpec = LiquidMenuSpringSpec(
            dampingRatio = 0.90f,
            responseSeconds = 0.36f,
        )
    }
}
