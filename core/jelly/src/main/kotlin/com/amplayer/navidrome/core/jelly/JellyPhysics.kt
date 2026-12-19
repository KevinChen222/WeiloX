package com.amplayer.navidrome.core.jelly

import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.spring
import androidx.compose.runtime.Immutable
import androidx.compose.ui.geometry.Offset
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Reusable spring preset profile for the standalone `:core:jelly` physics engine.
 */
@Immutable
data class JellySpringProfile(
    val dampingRatio: Float,
    val stiffness: Float,
    val visibilityThreshold: Float = 0.0005f,
) {
    private val defaultSpringSpec: SpringSpec<Float> = createSpringSpec(JellyTimeScale.DEFAULT_TIME_SCALE)

    fun toSpringSpec(timeScale: Float = JellyTimeScale.DEFAULT_TIME_SCALE): SpringSpec<Float> =
        if (timeScale == JellyTimeScale.DEFAULT_TIME_SCALE) {
            defaultSpringSpec
        } else {
            createSpringSpec(timeScale)
        }

    private fun createSpringSpec(timeScale: Float): SpringSpec<Float> = spring(
        dampingRatio = JellyTimeScale.clampDampingRatio(dampingRatio),
        stiffness = JellyTimeScale.effectiveSpringStiffness(
            baseStiffness = stiffness,
            timeScale = timeScale,
        ),
        visibilityThreshold = if (visibilityThreshold.isFinite() && visibilityThreshold > 0f) {
            visibilityThreshold
        } else {
            0.0005f
        },
    )
}

/**
 * Safe decomposition of a live spring progress value into clamped `[0f, 1f]` range plus bounded
 * upper (`> 1f`) and lower (`< 0f`) jelly boundary breaches.
 */
@Immutable
data class JellyOvershoot(
    val clamped: Float,
    val upperBreach: Float,
    val lowerBreach: Float,
) {
    companion object {
        val Zero: JellyOvershoot = JellyOvershoot(0f, 0f, 0f)
        val One: JellyOvershoot = JellyOvershoot(1f, 0f, 0f)
    }
}

/**
 * Volume-preserving 2D elastic jelly deformation emitted when a UI surface breaches a boundary
 * or blooms elastically from an anchor.
 */
@Immutable
data class JellyDeformation(
    val translationXDp: Float = 0f,
    val translationYDp: Float = 0f,
    val scaleX: Float = 1f,
    val scaleY: Float = 1f,
) {
    companion object {
        val Rest: JellyDeformation = JellyDeformation()
    }
}

/**
 * Universal, domain-agnostic **Jelly Physics Engine** (`:core:jelly`) providing nonlinear curves,
 * 2D parametric Bezier arcs, hyperbolic rubber-band boundary resistance, volume-preserving
 * overshoot jelly deformation, and a deterministic 120Hz pure-JVM damped harmonic simulator.
 *
 * Zero dependency on `:core:designsystem-am`, `:core:model`, `:core:subsonic`, Hilt, Coil, or
 * Material 3 — designed as a Layer-0 foundation that `:core:liquidglass`, `:core:miniplayer`,
 * `:core:contextmenu`, and future elastic transition/popover modules compose cleanly.
 */
@Immutable
object JellyPhysics {

    /** Energetic container expansion with subtle, clean boundary jelly settle. */
    val ContainerExpandProfile = JellySpringProfile(
        dampingRatio = 0.74f,
        stiffness = 92f,
        visibilityThreshold = 0.0004f,
    )

    /** Calm, single-bounce Q-elastic collapse spring (zero secondary micro-wiggle/jitter). */
    val ContainerCollapseProfile = JellySpringProfile(
        dampingRatio = 0.66f,
        stiffness = 82f,
        visibilityThreshold = 0.0004f,
    )

    /** Whole-page top-edge pull-stretch release rebound with micro-compression settle. */
    val PageOverscrollProfile = JellySpringProfile(
        dampingRatio = 0.56f,
        stiffness = 155f,
        visibilityThreshold = 0.25f,
    )

    /** Reusable Q-elastic pop profile for cards, sheets, and floating pills. */
    val CardPopProfile = JellySpringProfile(
        dampingRatio = 0.68f,
        stiffness = 180f,
        visibilityThreshold = 0.0005f,
    )

    /**
     * Anchor-origin elastic jelly bloom open profile for menus, popovers, and floating action cards.
     * Deliberately underdamped (`zeta = 0.68`) so the glass panel blooms out with a single tactile
     * Q-elastic settle and zero lingering micro-jitter.
     */
    val ElasticBloomOpenProfile = JellySpringProfile(
        dampingRatio = 0.68f,
        stiffness = 260f,
        visibilityThreshold = 0.0008f,
    )

    /**
     * Crisp elastic jelly close profile that tucks menus/popovers smoothly back into their anchor.
     */
    val ElasticBloomCloseProfile = JellySpringProfile(
        dampingRatio = 0.88f,
        stiffness = 380f,
        visibilityThreshold = 0.001f,
    )

    const val MAX_DRAG_BREACH: Float = 0.09f
    const val MAX_SPRING_BREACH: Float = 0.20f
    const val MAX_INTERRUPTION_VELOCITY: Float = 6.5f

    /** C1-smooth cubic Hermite S-curve (`3t^2 - 2t^3`). */
    fun smoothstep(value: Float): Float {
        if (!value.isFinite()) return 0f
        val t = value.coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    /** C2-continuous quintic S-curve (`6t^5 - 15t^4 + 10t^3`) for silky zero-jerk transitions. */
    fun smootherstep(value: Float): Float {
        if (!value.isFinite()) return 0f
        val t = value.coerceIn(0f, 1f)
        return t * t * t * (t * (t * 6f - 15f) + 10f)
    }

    /** Quadratic ease-out (`1 - (1 - t)^2`). */
    fun easeOutQuad(value: Float): Float {
        if (!value.isFinite()) return 0f
        val t = value.coerceIn(0f, 1f)
        val inv = 1f - t
        return 1f - inv * inv
    }

    /** Cubic ease-out (`1 - (1 - t)^3`). */
    fun easeOutCubic(value: Float): Float {
        if (!value.isFinite()) return 0f
        val t = value.coerceIn(0f, 1f)
        val inv = 1f - t
        return 1f - inv * inv * inv
    }

    /**
     * Exact 1D Bernstein cubic Bezier curve from `0f` to `1f` with interior control values
     * [c1] and [c2]. Enables clean asymmetric nonlinear curves without iterative root solving.
     */
    fun cubicBezier1D(t: Float, c1: Float, c2: Float): Float {
        if (!t.isFinite() || !c1.isFinite() || !c2.isFinite()) return 0f
        val u = t.coerceIn(0f, 1f)
        val inv = 1f - u
        return 3f * inv * inv * u * c1 +
            3f * inv * u * u * c2 +
            u * u * u
    }

    /** Exact 2D quadratic Bezier point along [p0] -> [control] -> [p2]. */
    fun quadraticBezier2D(p0: Offset, control: Offset, p2: Offset, t: Float): Offset {
        if (!t.isFinite()) return p0
        val u = t.coerceIn(0f, 1f)
        val inv = 1f - u
        val a = inv * inv
        val b = 2f * inv * u
        val c = u * u
        return Offset(
            x = a * p0.x + b * control.x + c * p2.x,
            y = a * p0.y + b * control.y + c * p2.y,
        )
    }

    /** Clamps in-flight spring velocity so mid-flight reversals stay smooth and controlled. */
    fun clampVelocity(velocity: Float): Float {
        if (!velocity.isFinite()) return 0f
        return velocity.coerceIn(-MAX_INTERRUPTION_VELOCITY, MAX_INTERRUPTION_VELOCITY)
    }

    /**
     * Hyperbolic rubber-band resistance for any normalized or pixel excess past a boundary.
     * Linear near 0 and smoothly saturates below [maxBreach].
     */
    fun rubberBand(excess: Float, maxBreach: Float, resistance: Float = 2.2f): Float {
        if (!excess.isFinite() || !maxBreach.isFinite() || excess <= 0f || maxBreach <= 0f) return 0f
        val safeResistance = if (resistance.isFinite()) resistance.coerceAtLeast(0.5f) else 2.2f
        return ((excess * maxBreach) / (excess + maxBreach * safeResistance)).coerceIn(0f, maxBreach)
    }

    /**
     * Applies smooth hyperbolic rubber-band resistance when dragging past `[0f, 1f]` while staying
     * 1:1 linear inside `[0f, 1f]`.
     */
    fun applyNormalizedDragRubberBand(
        unclampedProgress: Float,
        maxTopBreach: Float = MAX_DRAG_BREACH,
        maxBottomBreach: Float = MAX_DRAG_BREACH,
    ): Float {
        if (!unclampedProgress.isFinite()) return 0f
        return when {
            unclampedProgress in 0f..1f -> unclampedProgress
            unclampedProgress > 1f -> 1f + rubberBand(unclampedProgress - 1f, maxTopBreach)
            else -> -rubberBand(-unclampedProgress, maxBottomBreach)
        }
    }

    /** Decomposes live spring progress into clamped `[0f, 1f]` plus bounded upper/lower breaches. */
    fun decomposeOvershoot(
        rawProgress: Float,
        maxBreach: Float = MAX_SPRING_BREACH,
    ): JellyOvershoot {
        if (!rawProgress.isFinite() || rawProgress == 0f) {
            return JellyOvershoot.Zero
        }
        if (rawProgress == 1f) {
            return JellyOvershoot.One
        }
        val safeMax = if (maxBreach.isFinite()) maxBreach.coerceAtLeast(0f) else MAX_SPRING_BREACH
        return JellyOvershoot(
            clamped = rawProgress.coerceIn(0f, 1f),
            upperBreach = (rawProgress - 1f).coerceIn(0f, safeMax),
            lowerBreach = (-rawProgress).coerceIn(0f, safeMax),
        )
    }

    /**
     * Computes subtle, volume-preserving jelly deformation when an expanding container cushions
     * into its upper boundary.
     */
    fun computeExpandBoundaryJelly(upperBreach: Float): JellyDeformation {
        if (!upperBreach.isFinite()) return JellyDeformation.Rest
        val b = upperBreach.coerceIn(0f, MAX_SPRING_BREACH)
        if (b <= 0.0001f) return JellyDeformation.Rest
        return JellyDeformation(
            translationYDp = -b * 26f,
            scaleX = 1f + b * 0.018f,
            scaleY = 1f + b * 0.032f,
        )
    }

    /**
     * Computes cohesive downward belly cushion & horizontal volume-preserving spread when a
     * collapsing container breaches its bottom resting boundary.
     */
    fun computeCollapseBoundaryJelly(lowerBreach: Float): JellyDeformation {
        if (!lowerBreach.isFinite()) return JellyDeformation.Rest
        val b = lowerBreach.coerceIn(0f, MAX_SPRING_BREACH)
        if (b <= 0.0001f) return JellyDeformation.Rest
        return JellyDeformation(
            translationYDp = b * 48f,
            scaleX = 1f + b * 0.28f,
            scaleY = (1f - b * 0.44f).coerceAtLeast(0.84f),
        )
    }

    /**
     * Evaluates a volume-preserving sympathy compression for adjacent chrome (e.g. bottom tab bar
     * and search button) when a sibling surface lands above it with [lowerBreach].
     *
     * Scales proportionally with [lowerBreach] (which reflects collapse momentum) while remaining
     * physically subordinate to [computeCollapseBoundaryJelly]: gentle taps yield a whisper-soft
     * cushion, while fast downward swipes visibly compress the dock downward and slightly outward.
     * Pass `intensity = 0f` when the dock is minimized/collapsed.
     */
    fun computeSympathyJelly(lowerBreach: Float, intensity: Float = 1f): JellyDeformation {
        if (!lowerBreach.isFinite() || !intensity.isFinite()) return JellyDeformation.Rest
        val b = (lowerBreach * intensity.coerceAtLeast(0f)).coerceIn(0f, MAX_SPRING_BREACH)
        if (b <= 0.0001f) return JellyDeformation.Rest
        return JellyDeformation(
            translationYDp = b * 34f,
            scaleX = 1f + b * 0.22f,
            scaleY = (1f - b * 0.36f).coerceAtLeast(0.88f),
        )
    }

    /**
     * Pure damped harmonic oscillator step (`semi-implicit Euler` at fixed sub-step) exposed for
     * deterministic pure-JVM physics verification without requiring Android/Compose frame clocks.
     */
    fun simulateSpringTrajectory(
        start: Float,
        target: Float,
        profile: JellySpringProfile,
        initialVelocity: Float = 0f,
        durationSeconds: Float = 0.85f,
        fps: Int = 120,
    ): List<Float> {
        val safeFps = fps.coerceAtLeast(1)
        val steps = (durationSeconds.coerceAtLeast(0.01f) * safeFps).toInt().coerceAtLeast(1)
        val dt = 1f / safeFps.toFloat()
        val subSteps = 4
        val h = dt / subSteps
        val k = profile.stiffness.coerceAtLeast(JellyTimeScale.MIN_EFFECTIVE_STIFFNESS)
        val zeta = JellyTimeScale.clampDampingRatio(profile.dampingRatio)
        val omega = sqrt(k.toDouble()).toFloat()
        val c = 2f * zeta * omega

        var x = start
        var v = initialVelocity
        val out = ArrayList<Float>(steps + 1)
        out.add(x)
        repeat(steps) {
            repeat(subSteps) {
                val a = -k * (x - target) - c * v
                v += a * h
                x += v * h
            }
            if (abs(x - target) < profile.visibilityThreshold && abs(v) < profile.visibilityThreshold * 4f) {
                x = target
                v = 0f
            }
            out.add(x)
        }
        return out
    }
}
