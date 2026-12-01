package com.amplayer.navidrome.core.designsystem.motion

import androidx.compose.animation.core.SpringSpec
import androidx.compose.runtime.Immutable
import androidx.compose.ui.geometry.Offset
import com.amplayer.navidrome.core.designsystem.theme.AmMotionConfig
import com.amplayer.navidrome.core.jelly.JellyDeformation
import com.amplayer.navidrome.core.jelly.JellyOvershoot
import com.amplayer.navidrome.core.jelly.JellyPhysics
import com.amplayer.navidrome.core.jelly.JellySpringProfile

/**
 * Compatibility typealias preserving `:core:designsystem-am` callers over `:core:jelly`'s
 * standalone [JellyOvershoot].
 */
typealias AmJellyOvershoot = JellyOvershoot

/**
 * Compatibility typealias preserving `:core:designsystem-am` callers over `:core:jelly`'s
 * standalone [JellyDeformation].
 */
typealias AmJellyDeformation = JellyDeformation

/**
 * Reusable boundary-breach spring preset profile bridging `:core:jelly`'s [JellySpringProfile]
 * with [AmMotionConfig].
 */
@Immutable
data class AmJellySpringProfile(
    val dampingRatio: Float,
    val stiffness: Float,
    val visibilityThreshold: Float = 0.0005f,
) {
    fun toCoreProfile(): JellySpringProfile = JellySpringProfile(
        dampingRatio = dampingRatio,
        stiffness = stiffness,
        visibilityThreshold = visibilityThreshold,
    )

    fun toSpringSpec(motionConfig: AmMotionConfig = AmMotionConfig.Default): SpringSpec<Float> =
        toCoreProfile().toSpringSpec(timeScale = motionConfig.slowMotionFactor)

    companion object {
        fun fromCore(profile: JellySpringProfile): AmJellySpringProfile = AmJellySpringProfile(
            dampingRatio = profile.dampingRatio,
            stiffness = profile.stiffness,
            visibilityThreshold = profile.visibilityThreshold,
        )
    }
}

/**
 * Design-system facade over the standalone `:core:jelly` physics engine ([JellyPhysics]).
 *
 * All core nonlinear math, rubber-band resistance, overshoot decomposition, and 120Hz spring
 * simulation now live in `:core:jelly` so `:core:liquidglass` and any new elastic transition
 * modules can depend on Jelly + LiquidGlass directly without pulling in `:core:designsystem-am`.
 */
@Immutable
object AmJellyPhysics {

    /** Energetic container expansion with subtle, clean boundary jelly settle at full screen. */
    val ContainerExpandProfile: AmJellySpringProfile =
        AmJellySpringProfile.fromCore(JellyPhysics.ContainerExpandProfile)

    /** Calm, single-bounce Q-elastic collapse spring (zero secondary micro-wiggle/jitter). */
    val ContainerCollapseProfile: AmJellySpringProfile =
        AmJellySpringProfile.fromCore(JellyPhysics.ContainerCollapseProfile)

    /** Smooth zero-overshoot horizontal lead spring used during MiniPlayer -> Full expansion. */
    val ExpandHorizontalLeadProfile = AmJellySpringProfile(
        dampingRatio = 0.96f,
        stiffness = 118f,
        visibilityThreshold = 0.0004f,
    )

    /**
     * Strictly monotonic horizontal trail spring used during Full -> MiniPlayer collapse so X
     * lags gracefully behind Y to carve a silky lower-left-center J-hook with zero horizontal jitter.
     */
    val CollapseHorizontalTrailProfile = AmJellySpringProfile(
        dampingRatio = 0.94f,
        stiffness = 46f,
        visibilityThreshold = 0.0004f,
    )

    /** Whole-page top-edge pull-stretch release rebound with micro-compression settle. */
    val PageOverscrollProfile: AmJellySpringProfile =
        AmJellySpringProfile.fromCore(JellyPhysics.PageOverscrollProfile)

    /** Reusable Q-elastic pop profile for cards, sheets, and floating pills. */
    val CardPopProfile: AmJellySpringProfile =
        AmJellySpringProfile.fromCore(JellyPhysics.CardPopProfile)

    /** Anchor-origin elastic jelly bloom open profile for menus and popovers. */
    val ElasticBloomOpenProfile: AmJellySpringProfile =
        AmJellySpringProfile.fromCore(JellyPhysics.ElasticBloomOpenProfile)

    /** Crisp elastic jelly close profile for menus and popovers. */
    val ElasticBloomCloseProfile: AmJellySpringProfile =
        AmJellySpringProfile.fromCore(JellyPhysics.ElasticBloomCloseProfile)

    /** Graceful nonlinear jelly Expand spring (~310–340ms main expansion, subtle boundary cushion). */
    val MiniPlayerExpandProfile = AmJellySpringProfile(
        dampingRatio = 0.80f,
        stiffness = 114f,
        visibilityThreshold = 0.001f,
    )

    /** Graceful nonlinear jelly Collapse spring (~310–330ms main descent + soft Q-elastic settle). */
    val MiniPlayerCollapseProfile = AmJellySpringProfile(
        dampingRatio = 0.745f,
        stiffness = 118f,
        visibilityThreshold = 0.001f,
    )

    /** Crisp low-overshoot settle spring for slow bottom drags or partial expand aborts. */
    val MiniPlayerQuickSettleProfile = AmJellySpringProfile(
        dampingRatio = 0.88f,
        stiffness = 280f,
        visibilityThreshold = 0.004f,
    )

    const val MAX_DRAG_BREACH: Float = JellyPhysics.MAX_DRAG_BREACH
    const val MAX_SPRING_BREACH: Float = JellyPhysics.MAX_SPRING_BREACH
    const val MAX_INTERRUPTION_VELOCITY: Float = JellyPhysics.MAX_INTERRUPTION_VELOCITY

    fun smoothstep(value: Float): Float = JellyPhysics.smoothstep(value)

    fun smootherstep(value: Float): Float = JellyPhysics.smootherstep(value)

    fun easeOutQuad(value: Float): Float = JellyPhysics.easeOutQuad(value)

    fun easeOutCubic(value: Float): Float = JellyPhysics.easeOutCubic(value)

    fun cubicBezier1D(t: Float, c1: Float, c2: Float): Float = JellyPhysics.cubicBezier1D(t, c1, c2)

    fun quadraticBezier2D(p0: Offset, control: Offset, p2: Offset, t: Float): Offset =
        JellyPhysics.quadraticBezier2D(p0, control, p2, t)

    fun clampVelocity(velocity: Float): Float = JellyPhysics.clampVelocity(velocity)

    fun rubberBand(excess: Float, maxBreach: Float, resistance: Float = 2.2f): Float =
        JellyPhysics.rubberBand(excess, maxBreach, resistance)

    fun applyNormalizedDragRubberBand(
        unclampedProgress: Float,
        maxTopBreach: Float = MAX_DRAG_BREACH,
        maxBottomBreach: Float = MAX_DRAG_BREACH,
    ): Float = JellyPhysics.applyNormalizedDragRubberBand(
        unclampedProgress = unclampedProgress,
        maxTopBreach = maxTopBreach,
        maxBottomBreach = maxBottomBreach,
    )

    fun decomposeOvershoot(
        rawProgress: Float,
        maxBreach: Float = MAX_SPRING_BREACH,
    ): AmJellyOvershoot = JellyPhysics.decomposeOvershoot(rawProgress, maxBreach)

    fun computeExpandBoundaryJelly(upperBreach: Float): AmJellyDeformation =
        JellyPhysics.computeExpandBoundaryJelly(upperBreach)

    fun computeCollapseBoundaryJelly(lowerBreach: Float): AmJellyDeformation =
        JellyPhysics.computeCollapseBoundaryJelly(lowerBreach)

    fun computeSympathyJelly(lowerBreach: Float, intensity: Float = 1f): AmJellyDeformation =
        JellyPhysics.computeSympathyJelly(lowerBreach, intensity)

    fun simulateSpringTrajectory(
        start: Float,
        target: Float,
        profile: AmJellySpringProfile,
        initialVelocity: Float = 0f,
        durationSeconds: Float = 0.85f,
        fps: Int = 120,
    ): List<Float> = JellyPhysics.simulateSpringTrajectory(
        start = start,
        target = target,
        profile = profile.toCoreProfile(),
        initialVelocity = initialVelocity,
        durationSeconds = durationSeconds,
        fps = fps,
    )
}
