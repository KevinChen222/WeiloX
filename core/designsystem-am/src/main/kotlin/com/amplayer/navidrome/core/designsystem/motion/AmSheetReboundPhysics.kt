package com.amplayer.navidrome.core.designsystem.motion

import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.spring
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.core.designsystem.theme.AmMotionConfig
import kotlin.math.abs

/**
 * Safely decomposed raw sheet progress separating `[0f, 1f]` visibility/handoff progress from
 * physical spring overshoot above `1f` (expand rebound) and below `0f` (collapse landing cushion).
 */
@Immutable
data class SheetOvershootDecomposition(
    val clampedProgress: Float,
    val expandOvershoot: Float,
    val collapseBounce: Float,
) {
    companion object {
        val Zero = SheetOvershootDecomposition(0f, 0f, 0f)
        val One = SheetOvershootDecomposition(1f, 0f, 0f)
    }
}

/**
 * Elastic transform applied to the expanded Now Playing sheet during top-end spring overshoot.
 */
@Immutable
data class SheetExpandOvershootTransform(
    val translationYDp: Float = 0f,
    val scaleX: Float = 1f,
    val scaleY: Float = 1f,
) {
    companion object {
        val Rest = SheetExpandOvershootTransform()
    }
}

/**
 * Volume-preserving landing cushion applied to the MiniPlayer capsule as Now Playing collapses
 * into it and rebounds cleanly back to rest.
 */
@Immutable
data class MiniPlayerLandingRebound(
    val translationYDp: Float = 0f,
    val scaleX: Float = 1f,
    val scaleY: Float = 1f,
) {
    companion object {
        val Rest = MiniPlayerLandingRebound()
    }
}

/**
 * Whole-page top-edge rubber-band stretch transform (cover, headers, buttons, and track rows
 * stretching harmoniously together under finger pull).
 */
@Immutable
data class ElasticPullStretchTransform(
    val translationY: Float = 0f,
    val scaleX: Float = 1f,
    val scaleY: Float = 1f,
) {
    companion object {
        val Rest = ElasticPullStretchTransform()
    }
}

/**
 * Dedicated, pure-Kotlin nonlinear interruptible spring & rubber-band physics module for the
 * MiniPlayer <-> Now Playing sheet and whole-page elastic overscroll.
 *
 * Keeps all physics constants and curve math isolated from Composable layouts so animation feel
 * stays deterministic, unit-testable, and free of scattered inline magic numbers.
 */
@Immutable
object AmSheetReboundPhysics {

    const val EXPAND_SPRING_DAMPING: Float = 0.74f
    const val EXPAND_SPRING_STIFFNESS: Float = 92f

    const val COLLAPSE_SPRING_DAMPING: Float = 0.66f
    const val COLLAPSE_SPRING_STIFFNESS: Float = 82f

    const val OVERSCROLL_REBOUND_DAMPING: Float = 0.56f
    const val OVERSCROLL_REBOUND_STIFFNESS: Float = 155f

    const val MAX_DRAG_OVERSHOOT_TOP: Float = AmJellyPhysics.MAX_DRAG_BREACH
    const val MAX_DRAG_OVERSHOOT_BOTTOM: Float = AmJellyPhysics.MAX_DRAG_BREACH
    const val MAX_SPRING_OVERSHOOT: Float = AmJellyPhysics.MAX_SPRING_BREACH
    const val MAX_INTERRUPTION_VELOCITY: Float = AmJellyPhysics.MAX_INTERRUPTION_VELOCITY

    /**
     * Underdamped interruptible spring for MiniPlayer -> Now Playing expansion: energetic glide
     * with subtle boundary jelly settle powered by [AmJellyPhysics].
     */
    fun expandSpring(motionConfig: AmMotionConfig): SpringSpec<Float> =
        AmJellyPhysics.ContainerExpandProfile.toSpringSpec(motionConfig)

    /**
     * Underdamped interruptible spring for Now Playing -> MiniPlayer collapse: calm nonlinear
     * descent with cohesive bottom-edge jelly breach and rebound powered by [AmJellyPhysics].
     */
    fun collapseSpring(motionConfig: AmMotionConfig): SpringSpec<Float> =
        AmJellyPhysics.ContainerCollapseProfile.toSpringSpec(motionConfig)

    /**
     * Q-elastic bouncy spring for whole-page top-edge pull-stretch release rebound, settling back
     * through a subtle negative compression micro-bounce.
     */
    fun overscrollReboundSpring(): SpringSpec<Float> =
        AmJellyPhysics.PageOverscrollProfile.toSpringSpec()

    /**
     * Clamps live in-flight spring velocity so mid-flight expand <-> collapse interruptions
     * preserve natural physical momentum without wild overshoot.
     */
    fun clampInterruptionVelocity(velocity: Float): Float =
        AmJellyPhysics.clampVelocity(velocity)

    /**
     * Applies smooth hyperbolic rubber-band resistance when dragging past `[0f, 1f]`, while
     * staying 1:1 linear inside `[0f, 1f]`.
     */
    fun applyDragRubberBand(unclampedProgress: Float): Float =
        AmJellyPhysics.applyNormalizedDragRubberBand(
            unclampedProgress = unclampedProgress,
            maxTopBreach = MAX_DRAG_OVERSHOOT_TOP,
            maxBottomBreach = MAX_DRAG_OVERSHOOT_BOTTOM,
        )

    /**
     * Splits live spring [rawProgress] into safe clamped `[0f, 1f]` progress plus bounded top/bottom
     * rebound magnitudes so alpha, clipping, and zero-flash cover handoff remain strictly invariant.
     */
    fun decomposeOvershoot(rawProgress: Float): SheetOvershootDecomposition {
        if (!rawProgress.isFinite() || rawProgress == 0f) return SheetOvershootDecomposition.Zero
        if (rawProgress == 1f) return SheetOvershootDecomposition.One
        val jelly = AmJellyPhysics.decomposeOvershoot(rawProgress, MAX_SPRING_OVERSHOOT)
        return SheetOvershootDecomposition(
            clampedProgress = jelly.clamped,
            expandOvershoot = jelly.upperBreach,
            collapseBounce = jelly.lowerBreach,
        )
    }

    /**
     * Computes upward elastic bloom & area-preserving vertical stretch for Now Playing expand
     * overshoot via [AmJellyPhysics].
     */
    fun computeSheetOvershootTransform(expandOvershoot: Float): SheetExpandOvershootTransform {
        if (!expandOvershoot.isFinite() || expandOvershoot <= 0.0001f) {
            return SheetExpandOvershootTransform.Rest
        }
        val j = AmJellyPhysics.computeExpandBoundaryJelly(expandOvershoot)
        return SheetExpandOvershootTransform(
            translationYDp = j.translationYDp,
            scaleX = j.scaleX,
            scaleY = j.scaleY,
        )
    }

    /**
     * Computes tactile Q-elastic landing cushion for the MiniPlayer capsule as Now Playing docks
     * into it and rebounds cleanly back to rest via [AmJellyPhysics].
     */
    fun computeMiniPlayerLandingRebound(rawProgress: Float): MiniPlayerLandingRebound {
        if (!(rawProgress < 0f)) return MiniPlayerLandingRebound.Rest
        val bounce = decomposeOvershoot(rawProgress).collapseBounce
        if (bounce <= 0.0001f) return MiniPlayerLandingRebound.Rest
        val j = AmJellyPhysics.computeCollapseBoundaryJelly(bounce)
        return MiniPlayerLandingRebound(
            translationYDp = j.translationYDp,
            scaleX = j.scaleX,
            scaleY = j.scaleY,
        )
    }

    /**
     * Computes a gentle secondary sympathy cushion for the bottom dock container so the whole dock
     * absorbs Now Playing's landing alongside the MiniPlayer capsule via [AmJellyPhysics].
     */
    fun computeDockSympathyRebound(rawProgress: Float): MiniPlayerLandingRebound {
        if (!(rawProgress < 0f)) return MiniPlayerLandingRebound.Rest
        val bounce = decomposeOvershoot(rawProgress).collapseBounce
        if (bounce <= 0.0001f) return MiniPlayerLandingRebound.Rest
        val j = AmJellyPhysics.computeSympathyJelly(bounce)
        return MiniPlayerLandingRebound(
            translationYDp = j.translationYDp,
            scaleX = j.scaleX,
            scaleY = j.scaleY,
        )
    }

    /**
     * Computes Q-elastic whole-page rubber-band stretch for both positive downward finger pull
     * (`pullOverscrollPx > 0`) and negative spring-release compression micro-bounce
     * (`pullOverscrollPx < 0`).
     */
    fun computeElasticPullStretch(pullOverscrollPx: Float): ElasticPullStretchTransform {
        if (!pullOverscrollPx.isFinite() || abs(pullOverscrollPx) <= 0.1f) {
            return ElasticPullStretchTransform.Rest
        }
        return if (pullOverscrollPx > 0f) {
            val dampedPull = (pullOverscrollPx * 440f) / (pullOverscrollPx + 440f)
            val stretch = (dampedPull / 1150f).coerceIn(0f, 0.22f)
            ElasticPullStretchTransform(
                translationY = dampedPull * 0.52f,
                scaleY = 1f + stretch,
                scaleX = 1f - stretch * 0.24f,
            )
        } else {
            val clampedPull = pullOverscrollPx.coerceAtLeast(-160f)
            val negStretch = (clampedPull / 1600f).coerceIn(-0.035f, 0f)
            ElasticPullStretchTransform(
                translationY = clampedPull * 0.14f,
                scaleY = 1f + negStretch,
                scaleX = 1f - negStretch * 0.22f,
            )
        }
    }
}

/**
 * Applies whole-page top-anchored elastic pull-stretch (`TransformOrigin(0.5f, 0f)`) driven in the
 * GPU draw phase (`Modifier.graphicsLayer`) with zero recompositions during pull/rebound.
 */
fun Modifier.amElasticPullStretch(
    pullOverscrollPx: () -> Float,
): Modifier = this.graphicsLayer {
    val transform = AmSheetReboundPhysics.computeElasticPullStretch(pullOverscrollPx())
    if (abs(transform.translationY) > 0.05f || abs(transform.scaleY - 1f) > 0.0005f) {
        transformOrigin = TransformOrigin(0.5f, 0f)
        translationY = transform.translationY
        scaleX = transform.scaleX
        scaleY = transform.scaleY
    } else {
        translationY = 0f
        scaleX = 1f
        scaleY = 1f
    }
}
