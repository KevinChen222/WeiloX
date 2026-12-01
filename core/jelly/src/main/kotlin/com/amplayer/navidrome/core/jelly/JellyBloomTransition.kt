package com.amplayer.navidrome.core.jelly

import androidx.compose.animation.core.AnimationSpec
import androidx.compose.runtime.Immutable
import androidx.compose.ui.util.lerp

/**
 * Active direction of an elastic open/close transition.
 */
enum class JellyTransitionPhase {
    OPENING,
    CLOSING,
}

/**
 * Per-frame input snapshot supplied to a domain-agnostic [JellyOverlayTransition].
 *
 * [rawProgress] is intentionally unclamped so underdamped springs (such as a Jelly Elastic Bloom
 * transition) can drive subtle overshoot past `1f` or elastic tuck below `0f`.
 */
@Immutable
data class JellyOverlayTransitionContext(
    val rawProgress: Float,
    val phase: JellyTransitionPhase,
    val isAnchored: Boolean,
    val flipUpward: Boolean,
    val defaultPivotX: Float,
    val defaultPivotY: Float,
    val densityPxPerDp: Float,
    val reducedMotion: Boolean,
)

/**
 * Per-frame geometry & optical modulation emitted by a [JellyOverlayTransition].
 *
 * Read exclusively inside GPU draw/layer phases (`placeWithLayer` / `graphicsLayer` / `drawBackdrop`)
 * for zero-recomposition 120Hz animation and tight coupling between `:core:jelly` geometry and
 * `:core:liquidglass` optics.
 */
@Immutable
data class JellyOverlayTransitionFrame(
    val scaleX: Float = 1f,
    val scaleY: Float = 1f,
    val translationXPx: Float = 0f,
    val translationYPx: Float = 0f,
    val alpha: Float = 1f,
    val contentAlpha: Float = 1f,
    val pivotX: Float = 0.5f,
    val pivotY: Float = 0.5f,
    val backdropBlurFraction: Float = 1f,
    val backdropRecedeScale: Float = 0.96f,
    val glassOpticsWeight: Float = 1f,
)

/**
 * Layer-0 domain-agnostic open/close presentation contract for floating menus, popovers, and
 * anchored glass overlays.
 *
 * Because this interface lives in `:core:jelly` (exported transitively by `:core:liquidglass`),
 * future standalone animation modules depending ONLY on `:core:liquidglass` (or `:core:jelly`)
 * can implement [JellyOverlayTransition] with zero dependency on `:core:contextmenu`,
 * `:core:designsystem-am`, Hilt, Coil, Subsonic, or Material 3, and plug directly into
 * `:core:contextmenu`'s `LocalContextMenuTransition`, `AmContextMenuRequest.transition`, or any
 * future overlay host.
 */
@Immutable
interface JellyOverlayTransition {
    fun openAnimationSpec(timeScale: Float = JellyTimeScale.DEFAULT_TIME_SCALE): AnimationSpec<Float>
    fun closeAnimationSpec(timeScale: Float = JellyTimeScale.DEFAULT_TIME_SCALE): AnimationSpec<Float>
    fun computeFrame(context: JellyOverlayTransitionContext): JellyOverlayTransitionFrame
}

/**
 * Configurable parameters for an anchor-originated **Jelly Elastic Bloom** (果冻弹性散开/收拢)
 * transition shared across menus, popovers, sheets, and floating glass surfaces.
 */
@Immutable
data class JellyBloomConfig(
    val openProfile: JellySpringProfile = JellyPhysics.ElasticBloomOpenProfile,
    val closeProfile: JellySpringProfile = JellyPhysics.ElasticBloomCloseProfile,
    /** Starting horizontal scale at `progress = 0f` when blooming out of an anchor button. */
    val initialScaleX: Float = 0.62f,
    /** Starting vertical scale at `progress = 0f` (slightly tighter than X for organic bloom). */
    val initialScaleY: Float = 0.54f,
    /** Extra horizontal squash-and-stretch factor driven by spring overshoot `> 1f`. */
    val overshootStretchX: Float = 0.24f,
    /** Extra vertical squash-and-stretch factor driven by spring overshoot `> 1f`. */
    val overshootStretchY: Float = 0.32f,
    /** Subtle initial pull offset (dp) toward the anchor edge before blooming into place. */
    val anchorPullDp: Float = 10f,
    /** Normalized progress window where interior content fades in cleanly without squished text. */
    val contentRevealStart: Float = 0.16f,
    val contentRevealEnd: Float = 0.72f,
    /** Progress at which coupled Liquid Glass refraction/blur reaches full optical intensity. */
    val glassOpticsRampEnd: Float = 0.58f,
    /** Scale multiplier applied to overshoot & pull when system Reduced Motion is active. */
    val reducedMotionScale: Float = 0.25f,
) {
    companion object {
        val Default: JellyBloomConfig = JellyBloomConfig()
    }
}

/**
 * Per-frame pure geometry & optical modulation output of [JellyBloomMath.computeFrame].
 *
 * Bridges `:core:jelly` directly into `:core:liquidglass` via [glassOpticsWeight] and
 * [backdropBlurFraction] so elastic geometry and optical glass refraction stay phase-locked at
 * 120Hz with zero recompositions.
 */
@Immutable
data class JellyBloomFrame(
    val scaleX: Float,
    val scaleY: Float,
    val translationXDp: Float,
    val translationYDp: Float,
    val containerAlpha: Float,
    val contentRevealAlpha: Float,
    val glassOpticsWeight: Float,
    val backdropBlurFraction: Float,
    val pivotX: Float,
    val pivotY: Float,
)

/**
 * Pure Kotlin 120Hz math kernel for anchor-originated **Jelly Elastic Bloom** open/close
 * animations. Deterministic, NaN-safe, C0-continuous across mid-flight reversals, and fully
 * unit-testable on the JVM.
 */
@Immutable
object JellyBloomMath {

    /**
     * Evaluates a single frame of an anchor-originated elastic bloom transition from unclamped
     * spring progress [rawProgress].
     *
     * Uses a single C0-continuous `rawProgress`-parameterized surface across both
     * [JellyTransitionPhase.OPENING] and [JellyTransitionPhase.CLOSING]:
     * - As `rawProgress` rises `0 -> 1` under [JellyBloomConfig.openProfile], X leads slightly
     *   ahead of Y while spring overshoot (`rawProgress > 1f`) adds subtle jelly bloom before
     *   settling cleanly at `(1f, 1f)`.
     * - As `rawProgress` retracts `1 -> 0` under [JellyBloomConfig.closeProfile], Y retracts
     *   ahead of X (`scaleY < scaleX` for `0 < p < 1`) and interior content clears early before
     *   the container tucks back into the anchor.
     * - Reversing direction mid-flight (including mid-overshoot `rawProgress > 1f`) has strictly
     *   zero 1-frame discontinuity in geometry, alpha, content reveal, or optical glass weight.
     */
    fun computeFrame(
        rawProgress: Float,
        phase: JellyTransitionPhase,
        pivotX: Float,
        pivotY: Float,
        flipUpward: Boolean,
        config: JellyBloomConfig = JellyBloomConfig.Default,
        reducedMotion: Boolean = false,
    ): JellyBloomFrame {
        @Suppress("UNUSED_VARIABLE")
        val unusedPhase = phase
        val overshoot = JellyPhysics.decomposeOvershoot(rawProgress)
        val p = overshoot.clamped
        val upperBreach = overshoot.upperBreach
        val safePivotX = if (pivotX.isFinite()) pivotX.coerceIn(0f, 1f) else 0.5f
        val safePivotY = if (pivotY.isFinite()) pivotY.coerceIn(0f, 1f) else if (flipUpward) 1f else 0f

        val motionScalar = if (reducedMotion) {
            config.reducedMotionScale.coerceIn(0f, 1f)
        } else {
            1f
        }

        val startScaleX = lerp(0.92f, config.initialScaleX.coerceIn(0.25f, 1f), motionScalar)
        val startScaleY = lerp(0.92f, config.initialScaleY.coerceIn(0.25f, 1f), motionScalar)

        // Asymmetric X-leads-Y curve: on open X blooms ahead of Y; on close Y retracts ahead of X;
        // on mid-flight reversal both phases share the exact same value for any rawProgress.
        val scaleXT = JellyPhysics.cubicBezier1D(p, c1 = 0.56f, c2 = 1.0f)
        val scaleYT = JellyPhysics.cubicBezier1D(p, c1 = 0.42f, c2 = 1.0f)
        val pullT = 1f - JellyPhysics.easeOutCubic(p)
        val containerAlpha = JellyPhysics.smoothstep((p / 0.34f).coerceIn(0f, 1f))
        val revealSpan = (config.contentRevealEnd - config.contentRevealStart).coerceAtLeast(0.05f)
        val contentRevealAlpha = JellyPhysics.smootherstep(
            ((p - config.contentRevealStart) / revealSpan).coerceIn(0f, 1f),
        )
        val opticsEnd = config.glassOpticsRampEnd.coerceIn(0.10f, 1f)
        val glassOpticsWeight = JellyPhysics.smoothstep((p / opticsEnd).coerceIn(0f, 1f))

        // Normal close from settled 1.0f never produces upperBreach > 0; preserving upperBreach
        // smoothly ensures interrupting an underdamped open mid-overshoot never snaps in 1 frame.
        val elasticScaleX = upperBreach * config.overshootStretchX * motionScalar
        val elasticScaleY = upperBreach * config.overshootStretchY * motionScalar

        val finalScaleX = (lerp(startScaleX, 1f, scaleXT) + elasticScaleX).coerceIn(0.25f, 1.25f)
        val finalScaleY = (lerp(startScaleY, 1f, scaleYT) + elasticScaleY).coerceIn(0.25f, 1.25f)

        val pullMagDp = config.anchorPullDp.coerceAtLeast(0f) * motionScalar * pullT
        val pullYDp = if (flipUpward) pullMagDp else -pullMagDp
        // Subtle horizontal bias toward anchor corner when pivot is off-center
        val pullXDp = (safePivotX - 0.5f) * pullMagDp * 0.6f

        val backdropBlurFraction = JellyPhysics.smoothstep(p)

        return JellyBloomFrame(
            scaleX = finalScaleX,
            scaleY = finalScaleY,
            translationXDp = pullXDp,
            translationYDp = pullYDp,
            containerAlpha = containerAlpha.coerceIn(0f, 1f),
            contentRevealAlpha = contentRevealAlpha.coerceIn(0f, 1f),
            glassOpticsWeight = glassOpticsWeight.coerceIn(0f, 1f),
            backdropBlurFraction = backdropBlurFraction.coerceIn(0f, 1f),
            pivotX = safePivotX,
            pivotY = safePivotY,
        )
    }
}

/**
 * Ready-to-use Layer-0 **Jelly Elastic Bloom** [JellyOverlayTransition] implementation built on
 * [JellyBloomMath]. Can be plugged directly into `:core:contextmenu` or any future popover/sheet
 * host, and serves as the reference template for standalone Jelly + LiquidGlass animation modules.
 */
@Immutable
data class JellyBloomOverlayTransition(
    val config: JellyBloomConfig = JellyBloomConfig.Default,
) : JellyOverlayTransition {

    override fun openAnimationSpec(timeScale: Float): AnimationSpec<Float> =
        config.openProfile.toSpringSpec(timeScale = timeScale)

    override fun closeAnimationSpec(timeScale: Float): AnimationSpec<Float> =
        config.closeProfile.toSpringSpec(timeScale = timeScale)

    override fun computeFrame(context: JellyOverlayTransitionContext): JellyOverlayTransitionFrame {
        val density = if (context.densityPxPerDp.isFinite()) context.densityPxPerDp.coerceAtLeast(1f) else 1f
        val bloom = JellyBloomMath.computeFrame(
            rawProgress = context.rawProgress,
            phase = context.phase,
            pivotX = context.defaultPivotX,
            pivotY = context.defaultPivotY,
            flipUpward = context.flipUpward,
            config = config,
            reducedMotion = context.reducedMotion,
        )
        return JellyOverlayTransitionFrame(
            scaleX = bloom.scaleX,
            scaleY = bloom.scaleY,
            translationXPx = bloom.translationXDp * density,
            translationYPx = bloom.translationYDp * density,
            alpha = bloom.containerAlpha,
            contentAlpha = bloom.contentRevealAlpha,
            pivotX = bloom.pivotX,
            pivotY = bloom.pivotY,
            backdropBlurFraction = bloom.backdropBlurFraction,
            backdropRecedeScale = lerp(1f, 0.96f, bloom.backdropBlurFraction),
            glassOpticsWeight = bloom.glassOpticsWeight,
        )
    }
}
