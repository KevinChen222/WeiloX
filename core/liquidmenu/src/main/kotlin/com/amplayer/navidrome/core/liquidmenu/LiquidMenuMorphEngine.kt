package com.amplayer.navidrome.core.liquidmenu

import androidx.compose.runtime.Immutable
import androidx.compose.ui.geometry.Rect
import com.amplayer.navidrome.core.jelly.JellyTimeScale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Physical spring parameters defined by damping ratio ([dampingRatio]) and perceptual period
 * ([responseSeconds], where natural angular frequency `omega0 = 2*pi / responseSeconds` and
 * unit-mass stiffness `k = omega0^2`).
 */
@Immutable
data class LiquidMenuSpringSpec(
    val dampingRatio: Float,
    val responseSeconds: Float,
) {
    val stiffness: Float
        get() {
            val safeR = responseSeconds.coerceAtLeast(MIN_RESPONSE_SECONDS)
            val omega = (2.0 * PI / safeR.toDouble()).toFloat()
            return omega * omega
        }

    companion object {
        private const val MIN_RESPONSE_SECONDS: Float = 0.02f

        /** Opening droplet expansion spring aligned with Mochi `Ios27Menu` (`zeta = 0.80, response = 0.30s, k = 438.65`). */
        val EjectSpring: LiquidMenuSpringSpec = LiquidMenuSpringSpec(
            dampingRatio = 0.80f,
            responseSeconds = 0.30f,
        )

        /** Critically damped zero-overshoot liquid absorption spring (`zeta = 1.0, response = 0.21s`). */
        val AbsorbSpring: LiquidMenuSpringSpec = LiquidMenuSpringSpec(
            dampingRatio = 1.0f,
            responseSeconds = 0.21f,
        )

        /** Critically damped zero-overshoot liquid collapse spring (`zeta = 1.0, response = 0.21s`). */
        val CollapseSpring: LiquidMenuSpringSpec = LiquidMenuSpringSpec(
            dampingRatio = 1.0f,
            responseSeconds = 0.21f,
        )

        /** Fast critically damped 100ms content exit spring (`zeta = 1.0, response = 0.10s`) so text/icons fade before glass shrinks past ~60%. */
        val ContentCloseSpring: LiquidMenuSpringSpec = LiquidMenuSpringSpec(
            dampingRatio = 1.0f,
            responseSeconds = 0.10f,
        )

        /** Rapid directional launch impulse spring (`zeta = 1.0, response = 0.11s`). */
        val KickSpring: LiquidMenuSpringSpec = LiquidMenuSpringSpec(
            dampingRatio = 1.0f,
            responseSeconds = 0.11f,
        )

        /** Smooth settling spring for peak launch edge refraction (`zeta = 1.0, response = 0.31s`). */
        val EjectLensOffSpring: LiquidMenuSpringSpec = LiquidMenuSpringSpec(
            dampingRatio = 1.0f,
            responseSeconds = 0.31f,
        )

        /** Closing optical lens decay spring (`zeta = 1.0, response = 0.22s`). */
        val AbsorbLensOffSpring: LiquidMenuSpringSpec = LiquidMenuSpringSpec(
            dampingRatio = 1.0f,
            responseSeconds = 0.22f,
        )

        /** Optical portal zoom attack spring (`zeta = 1.0, response = 0.16s`). */
        val BlurInSpring: LiquidMenuSpringSpec = LiquidMenuSpringSpec(
            dampingRatio = 1.0f,
            responseSeconds = 0.16f,
        )

        /** Optical portal zoom release spring (`zeta = 1.0, response = 0.21s`). */
        val BlurOutSpring: LiquidMenuSpringSpec = LiquidMenuSpringSpec(
            dampingRatio = 1.0f,
            responseSeconds = 0.21f,
        )
    }
}

/**
 * Closed-form analytical damped harmonic oscillator channel supporting underdamped (`zeta < 1`),
 * critically damped (`zeta == 1`), and overdamped (`zeta > 1`) regimes with exact velocity-preserving
 * [retarget], optional impulse injection ([retargetWithImpulse]), and [JellyTimeScale] scaling.
 */
class LiquidMenuSpringChannel(
    initialValue: Float = 0f,
    initialTarget: Float = initialValue,
    initialSpec: LiquidMenuSpringSpec = LiquidMenuSpringSpec.EjectSpring,
    private val valueEpsilon: Float = DEFAULT_VALUE_EPSILON,
    private val velocityEpsilon: Float = DEFAULT_VELOCITY_EPSILON,
) {
    var value: Float = initialValue
        private set

    var velocity: Float = 0f
        private set

    var target: Float = initialTarget
        private set

    var spec: LiquidMenuSpringSpec = initialSpec
        private set

    val isSettled: Boolean
        get() = abs(value - target) <= valueEpsilon && abs(velocity) <= velocityEpsilon

    fun snapTo(newValue: Float) {
        val safe = if (newValue.isFinite()) newValue else 0f
        value = safe
        target = safe
        velocity = 0f
    }

    /**
     * Retargets this channel to [newTarget] using [newSpec] while preserving live [value] and
     * [velocity] for C0/C1 continuity across mid-flight reversals.
     */
    fun retarget(
        newTarget: Float,
        newSpec: LiquidMenuSpringSpec = spec,
        impulseVelocity: Float = 0f,
    ) {
        if (newTarget.isFinite()) {
            target = newTarget
        }
        spec = newSpec
        if (impulseVelocity.isFinite() && impulseVelocity != 0f) {
            velocity += impulseVelocity
        }
    }

    /**
     * Retargets to [newTarget] while injecting an instantaneous velocity impulse proportional to
     * `stiffness * (newTarget - previousTarget) * retargetImpulseSeconds`, matching AnimationKit
     * continuous drag retargeting.
     */
    fun retargetWithImpulse(
        newTarget: Float,
        newSpec: LiquidMenuSpringSpec = spec,
        retargetImpulseSeconds: Float = 0f,
    ) {
        if (!newTarget.isFinite()) return
        val delta = newTarget - target
        if (retargetImpulseSeconds.isFinite() && retargetImpulseSeconds != 0f && delta != 0f) {
            val impulse = delta * newSpec.stiffness * retargetImpulseSeconds
            if (impulse.isFinite()) {
                velocity += impulse
            }
        }
        target = newTarget
        spec = newSpec
    }

    /**
     * Advances the oscillator analytically by [dtSeconds] under [timeScale].
     * Returns the updated [value].
     */
    fun step(
        dtSeconds: Float,
        timeScale: Float = JellyTimeScale.DEFAULT_TIME_SCALE,
    ): Float {
        if (!dtSeconds.isFinite() || dtSeconds <= 0f) return value
        if (isSettled) {
            value = target
            velocity = 0f
            return value
        }

        val safeTimeScale = JellyTimeScale.clampTimeScale(timeScale).toDouble()
        val safeResponse = spec.responseSeconds.coerceAtLeast(0.02f).toDouble()
        val zeta = spec.dampingRatio.coerceIn(0.15f, 3.0f).toDouble()
        val omega0 = (2.0 * PI / safeResponse) * safeTimeScale
        val t = dtSeconds.toDouble()

        val x0 = (value - target).toDouble()
        val v0 = velocity.toDouble()

        val nextX: Double
        val nextV: Double

        when {
            zeta < 1.0 - CRITICAL_EPSILON -> {
                val omegaD = omega0 * sqrt(1.0 - zeta * zeta)
                val decay = exp(-zeta * omega0 * t)
                val cosTerm = cos(omegaD * t)
                val sinTerm = sin(omegaD * t)
                val a = x0
                val b = (v0 + zeta * omega0 * x0) / omegaD
                nextX = decay * (a * cosTerm + b * sinTerm)
                nextV = decay * (
                    (b * omegaD - a * zeta * omega0) * cosTerm -
                        (a * omegaD + b * zeta * omega0) * sinTerm
                    )
            }

            zeta > 1.0 + CRITICAL_EPSILON -> {
                val q = omega0 * sqrt(zeta * zeta - 1.0)
                val r1 = -zeta * omega0 + q
                val r2 = -zeta * omega0 - q
                val c1 = (v0 - r2 * x0) / (r1 - r2)
                val c2 = x0 - c1
                val e1 = exp(r1 * t)
                val e2 = exp(r2 * t)
                nextX = c1 * e1 + c2 * e2
                nextV = c1 * r1 * e1 + c2 * r2 * e2
            }

            else -> {
                val decay = exp(-omega0 * t)
                val a = x0
                val b = v0 + omega0 * x0
                nextX = decay * (a + b * t)
                nextV = decay * (b - omega0 * (a + b * t))
            }
        }

        val candidateValue = (target.toDouble() + nextX).toFloat()
        val candidateVelocity = nextV.toFloat()

        if (!candidateValue.isFinite() || !candidateVelocity.isFinite()) {
            value = target
            velocity = 0f
        } else {
            value = candidateValue
            velocity = candidateVelocity
            if (isSettled) {
                value = target
                velocity = 0f
            }
        }
        return value
    }

    companion object {
        private const val CRITICAL_EPSILON: Double = 1e-4
        const val DEFAULT_VALUE_EPSILON: Float = 0.0008f
        const val DEFAULT_VELOCITY_EPSILON: Float = 0.008f
    }
}

/**
 * Per-frame physical-bounds morph geometry and optical output evaluated by [LiquidMenuMorphEngine].
 *
 * Unlike fixed-box `graphicsLayer` scaling, [leftPx], [topPx], [widthPx], and [heightPx] represent
 * the live physical glass shell rectangle in host pixel coordinates so the glass backdrop shader
 * evaluates its `ContinuousRoundedRectangle` curvature and perimeter lens refraction at native
 * resolution on every frame.
 */
@Immutable
data class LiquidMenuMorphFrame(
    val leftPx: Float,
    val topPx: Float,
    val widthPx: Float,
    val heightPx: Float,
    val cornerRadiusDp: Float,
    val panelAlpha: Float,
    val contentAlpha: Float,
    val contentBlurDp: Float,
    val contentZoom: Float,
    val edgeLensBoost: Float,
    val opticsWeight: Float,
    val contentProgress: Float,
    val openProgress: Float,
    val isTriggerHidden: Boolean,
    val isSettled: Boolean,
    val isVisuallyCollapsed: Boolean,
    val scaleX: Float = 1f,
    val scaleY: Float = 1f,
    val translationXDp: Float = 0f,
    val translationYDp: Float = 0f,
) {
    val rightPx: Float get() = leftPx + widthPx
    val bottomPx: Float get() = topPx + heightPx

    fun translationXPx(density: Float): Float = translationXDp * density
    fun translationYPx(density: Float): Float = translationYDp * density

    companion object {
        val ExpandedRest: LiquidMenuMorphFrame = LiquidMenuMorphFrame(
            leftPx = 0f,
            topPx = 0f,
            widthPx = LiquidMenuAnchor.DEFAULT_PREFERRED_WIDTH_DP,
            heightPx = LiquidMenuMorphEngine.DEFAULT_PANEL_HEIGHT_DP,
            cornerRadiusDp = LiquidMenuAnchor.DEFAULT_CORNER_RADIUS_DP,
            panelAlpha = 1f,
            contentAlpha = 1f,
            contentBlurDp = 0f,
            contentZoom = 1f,
            edgeLensBoost = 1f,
            opticsWeight = 1f,
            contentProgress = 1f,
            openProgress = 1f,
            isTriggerHidden = true,
            isSettled = true,
            isVisuallyCollapsed = false,
            scaleX = 1f,
            scaleY = 1f,
            translationXDp = 0f,
            translationYDp = 0f,
        )
    }
}

/**
 * Multi-channel analytical physical-bounds spring engine driving the Liquid Menu droplet morph:
 * - Animates actual physical glass rectangle channels (`centerX`, `centerY`, `width`, `height`)
 *   from the anchor trigger's droplet rect (`max(anchorW, 40dp) × max(anchorH, 40dp)`) to the
 *   resting menu placement rect (`targetRect`).
 * - Opening launches at full glass opacity (`panelAlpha = 1f`, `opticsWeight = 1f`) with peak
 *   launch perimeter lens refraction (`edgeLensBoost ~ 1.65x -> 1.0x` on `EjectLensOffSpring`),
 *   keeping corners fully overrounded (`min(liveW, liveH) / 2`) for the first `0.07s` to form a
 *   plump optical egg before tightening smoothly to `targetCornerRadiusDp`.
 * - Closing contracts BOTH `width` AND `height` symmetrically together on `AbsorbSpring` back into
 *   the exact trigger bounds while corners re-round into a plump glass droplet, fading `panelAlpha`
 *   only during the final 15% as it merges into the trigger button.
 * - Reversing mid-flight preserves live channel positions and velocities with exact C0/C1 continuity.
 */
class LiquidMenuMorphEngine(
    panelWidthDp: Float = LiquidMenuAnchor.DEFAULT_PREFERRED_WIDTH_DP,
    panelHeightDp: Float = DEFAULT_PANEL_HEIGHT_DP,
    targetCornerRadiusDp: Float = LiquidMenuAnchor.DEFAULT_CORNER_RADIUS_DP,
    opensAbove: Boolean = false,
    anchorOriginXFraction: Float = 0.88f,
    density: Float = 1f,
    anchorBoundsInHost: Rect? = null,
    targetBoundsInHost: Rect? = null,
    startExpanded: Boolean = false,
) {
    private var density: Float = if (density.isFinite() && density > 0f) density else 1f
    private var targetCornerRadiusDp: Float =
        if (targetCornerRadiusDp.isFinite() && targetCornerRadiusDp > 0f) {
            targetCornerRadiusDp
        } else {
            LiquidMenuAnchor.DEFAULT_CORNER_RADIUS_DP
        }
    private var opensAbove: Boolean = opensAbove
    private var anchorOriginXFraction: Float =
        if (anchorOriginXFraction.isFinite()) anchorOriginXFraction.coerceIn(0f, 1f) else 0.88f

    private var usesCardScaleCollapse: Boolean = isCardOrDetachedAnchor(anchorBoundsInHost, this.density)

    private var targetRect: Rect = resolveTargetRect(
        explicit = targetBoundsInHost,
        panelWidthDp = panelWidthDp,
        panelHeightDp = panelHeightDp,
        density = this.density,
    )
    private var startRect: Rect = computeStartDropletRect(
        anchorBoundsInHost = anchorBoundsInHost,
        targetRect = targetRect,
        opensAbove = this.opensAbove,
        anchorOriginXFraction = this.anchorOriginXFraction,
        density = this.density,
    )

    private val initialRect: Rect = if (startExpanded) targetRect else startRect

    private val centerXChannel = LiquidMenuSpringChannel(
        initialValue = initialRect.center.x,
        valueEpsilon = 0.25f,
        velocityEpsilon = 2.5f,
    )
    private val centerYChannel = LiquidMenuSpringChannel(
        initialValue = initialRect.center.y,
        valueEpsilon = 0.25f,
        velocityEpsilon = 2.5f,
    )
    private val widthChannel = LiquidMenuSpringChannel(
        initialValue = initialRect.width,
        valueEpsilon = 0.25f,
        velocityEpsilon = 2.5f,
    )
    private val heightChannel = LiquidMenuSpringChannel(
        initialValue = initialRect.height,
        valueEpsilon = 0.25f,
        velocityEpsilon = 2.5f,
    )
    private val overroundChannel = LiquidMenuSpringChannel(
        initialValue = if (startExpanded || usesCardScaleCollapse) 0f else 1f,
        valueEpsilon = 0.002f,
        velocityEpsilon = 0.02f,
    )
    private val kickChannel = LiquidMenuSpringChannel(
        initialValue = 0f,
        valueEpsilon = 0.002f,
        velocityEpsilon = 0.02f,
    )
    private val contentProgressChannel = LiquidMenuSpringChannel(
        initialValue = if (startExpanded) 1f else 0f,
        valueEpsilon = 0.002f,
        velocityEpsilon = 0.02f,
    )
    private val lensBoostChannel = LiquidMenuSpringChannel(
        initialValue = if (startExpanded) 0f else 1f,
        valueEpsilon = 0.002f,
        velocityEpsilon = 0.02f,
    )
    private val portalZoomChannel = LiquidMenuSpringChannel(
        initialValue = 0f,
        valueEpsilon = 0.002f,
        velocityEpsilon = 0.02f,
    )

    var targetExpanded: Boolean = startExpanded
        private set

    private var phaseElapsedScaledSeconds: Float = if (startExpanded) OPTICAL_RELEASE_DELAY_SECONDS else 0f
    private var cornerCorrectionTriggered: Boolean = startExpanded
    private var opticalReleaseTriggered: Boolean = startExpanded

    val isSettled: Boolean
        get() = currentFrame().isSettled

    /**
     * Updates resting target bounds and anchor droplet bounds in host-local pixel coordinates.
     *
     * When already collapsed at rest (`!targetExpanded && isAtCollapsedStart`), snaps the resting
     * start coordinates cleanly so the next open launches from the exact live trigger rect. When
     * mid-flight, retargets active channels without resetting positions or velocities.
     */
    fun updateGeometry(
        targetBoundsInHost: Rect,
        anchorBoundsInHost: Rect?,
        targetCornerRadiusDp: Float,
        opensAbove: Boolean,
        anchorOriginXFraction: Float,
        density: Float,
    ) {
        val wasCollapsedAtRest = isAtCollapsedRest()
        if (density.isFinite() && density > 0f) {
            this.density = density
        }
        if (targetCornerRadiusDp.isFinite() && targetCornerRadiusDp > 0f) {
            this.targetCornerRadiusDp = targetCornerRadiusDp
        }
        this.opensAbove = opensAbove
        if (anchorOriginXFraction.isFinite()) {
            this.anchorOriginXFraction = anchorOriginXFraction.coerceIn(0f, 1f)
        }
        if (!targetBoundsInHost.isEmpty && targetBoundsInHost.left.isFinite() && targetBoundsInHost.top.isFinite()) {
            this.targetRect = targetBoundsInHost
        }
        this.usesCardScaleCollapse = isCardOrDetachedAnchor(anchorBoundsInHost, this.density)
        this.startRect = computeStartDropletRect(
            anchorBoundsInHost = anchorBoundsInHost,
            targetRect = this.targetRect,
            opensAbove = this.opensAbove,
            anchorOriginXFraction = this.anchorOriginXFraction,
            density = this.density,
        )

        if (targetExpanded) {
            centerXChannel.retarget(targetRect.center.x, LiquidMenuSpringSpec.EjectSpring)
            centerYChannel.retarget(targetRect.center.y, LiquidMenuSpringSpec.EjectSpring)
            widthChannel.retarget(targetRect.width, LiquidMenuSpringSpec.EjectSpring)
            heightChannel.retarget(targetRect.height, LiquidMenuSpringSpec.EjectSpring)
        } else if (wasCollapsedAtRest) {
            snapGeometryToStart()
            overroundChannel.snapTo(if (usesCardScaleCollapse) 0f else 1f)
        } else {
            centerXChannel.retarget(startRect.center.x, LiquidMenuSpringSpec.CollapseSpring)
            centerYChannel.retarget(startRect.center.y, LiquidMenuSpringSpec.CollapseSpring)
            widthChannel.retarget(startRect.width, LiquidMenuSpringSpec.CollapseSpring)
            heightChannel.retarget(startRect.height, LiquidMenuSpringSpec.CollapseSpring)
        }
    }

    /**
     * Convenience overload preserving compatibility for simple dp-only callers/tests.
     */
    fun updateGeometry(
        panelWidthDp: Float,
        targetCornerRadiusDp: Float,
        opensAbove: Boolean,
        anchorOriginXFraction: Float,
        panelHeightDp: Float = targetRect.height / density,
    ) {
        val safeW = if (panelWidthDp.isFinite() && panelWidthDp > 0f) panelWidthDp * density else targetRect.width
        val safeH = if (panelHeightDp.isFinite() && panelHeightDp > 0f) panelHeightDp * density else targetRect.height
        val updatedTarget = Rect(
            left = targetRect.left,
            top = targetRect.top,
            right = targetRect.left + safeW,
            bottom = targetRect.top + safeH,
        )
        updateGeometry(
            targetBoundsInHost = updatedTarget,
            anchorBoundsInHost = null,
            targetCornerRadiusDp = targetCornerRadiusDp,
            opensAbove = opensAbove,
            anchorOriginXFraction = anchorOriginXFraction,
            density = density,
        )
    }

    /**
     * Snaps all spring channels cleanly back to the resting collapsed droplet state at [startRect].
     * Call only when unmounted (never during mid-flight reversals, which use [retarget]).
     */
    fun resetCollapsed() {
        targetExpanded = false
        phaseElapsedScaledSeconds = 0f
        cornerCorrectionTriggered = usesCardScaleCollapse
        opticalReleaseTriggered = false
        snapGeometryToStart()
        overroundChannel.snapTo(if (usesCardScaleCollapse) 0f else 1f)
        kickChannel.snapTo(0f)
        contentProgressChannel.snapTo(0f)
        lensBoostChannel.snapTo(if (usesCardScaleCollapse) 0f else 1f)
        portalZoomChannel.snapTo(0f)
    }

    /**
     * Retargets the morph to [expanded] without resetting live channel state, preserving full
     * C0 position and C1 velocity continuity across mid-flight open/close reversals.
     */
    fun retarget(expanded: Boolean) {
        targetExpanded = expanded
        phaseElapsedScaledSeconds = 0f

        if (expanded) {
            opticalReleaseTriggered = false
            cornerCorrectionTriggered = usesCardScaleCollapse
            centerXChannel.retarget(targetRect.center.x, LiquidMenuSpringSpec.EjectSpring)
            centerYChannel.retarget(targetRect.center.y, LiquidMenuSpringSpec.EjectSpring)
            widthChannel.retarget(targetRect.width, LiquidMenuSpringSpec.EjectSpring)
            heightChannel.retarget(targetRect.height, LiquidMenuSpringSpec.EjectSpring)
            if (usesCardScaleCollapse) {
                overroundChannel.retarget(0f, LiquidMenuSpringSpec.EjectSpring)
            } else {
                // Keep droplet overrounded during the initial 0.052s launch phase before tightening.
                overroundChannel.retarget(1f, LiquidMenuSpringSpec.KickSpring)
            }
            kickChannel.retarget(1f, LiquidMenuSpringSpec.KickSpring)
            contentProgressChannel.retarget(1f, LiquidMenuSpringSpec.EjectSpring)
            lensBoostChannel.retarget(1f, LiquidMenuSpringSpec.KickSpring)
            portalZoomChannel.retarget(1f, LiquidMenuSpringSpec.BlurInSpring)
        } else {
            cornerCorrectionTriggered = true
            opticalReleaseTriggered = true
            // Critically damped collapse guarantees monotonic contraction with zero overshoot/rebound.
            centerXChannel.retarget(startRect.center.x, LiquidMenuSpringSpec.CollapseSpring)
            centerYChannel.retarget(startRect.center.y, LiquidMenuSpringSpec.CollapseSpring)
            widthChannel.retarget(startRect.width, LiquidMenuSpringSpec.CollapseSpring)
            heightChannel.retarget(startRect.height, LiquidMenuSpringSpec.CollapseSpring)
            overroundChannel.retarget(if (usesCardScaleCollapse) 0f else 1f, LiquidMenuSpringSpec.CollapseSpring)
            kickChannel.retarget(0f, LiquidMenuSpringSpec.CollapseSpring)
            contentProgressChannel.retarget(0f, LiquidMenuSpringSpec.ContentCloseSpring)
            lensBoostChannel.retarget(0f, LiquidMenuSpringSpec.AbsorbLensOffSpring)
            portalZoomChannel.retarget(0f, LiquidMenuSpringSpec.BlurOutSpring)
        }
    }

    /**
     * Steps all analytical spring channels forward by [dtSeconds] under [timeScale] and returns
     * the resulting [LiquidMenuMorphFrame].
     */
    fun step(
        dtSeconds: Float,
        timeScale: Float = JellyTimeScale.DEFAULT_TIME_SCALE,
    ): LiquidMenuMorphFrame {
        if (dtSeconds.isFinite() && dtSeconds > 0f) {
            val safeScale = JellyTimeScale.clampTimeScale(timeScale)
            val opticalReleaseDelay = if (targetExpanded) {
                OPTICAL_RELEASE_DELAY_SECONDS
            } else {
                CLOSE_OPTICAL_RELEASE_DELAY_SECONDS
            }
            var remainingScaled = dtSeconds * safeScale
            while (remainingScaled > 1e-7f) {
                val targetScaledEnd = phaseElapsedScaledSeconds + remainingScaled
                var nextBoundary = targetScaledEnd

                if (targetExpanded && !cornerCorrectionTriggered &&
                    CORNER_CORRECTION_DELAY_SECONDS > phaseElapsedScaledSeconds &&
                    CORNER_CORRECTION_DELAY_SECONDS < nextBoundary
                ) {
                    nextBoundary = CORNER_CORRECTION_DELAY_SECONDS
                }
                if (!opticalReleaseTriggered &&
                    opticalReleaseDelay > phaseElapsedScaledSeconds &&
                    opticalReleaseDelay < nextBoundary
                ) {
                    nextBoundary = opticalReleaseDelay
                }

                val segmentScaled = (nextBoundary - phaseElapsedScaledSeconds).coerceAtLeast(0f)
                val segmentDt = segmentScaled / safeScale
                if (segmentDt > 0f) {
                    centerXChannel.step(segmentDt, safeScale)
                    centerYChannel.step(segmentDt, safeScale)
                    widthChannel.step(segmentDt, safeScale)
                    heightChannel.step(segmentDt, safeScale)
                    overroundChannel.step(segmentDt, safeScale)
                    kickChannel.step(segmentDt, safeScale)
                    contentProgressChannel.step(segmentDt, safeScale)
                    lensBoostChannel.step(segmentDt, safeScale)
                    portalZoomChannel.step(segmentDt, safeScale)
                }

                phaseElapsedScaledSeconds = nextBoundary
                remainingScaled = (targetScaledEnd - nextBoundary).coerceAtLeast(0f)

                if (targetExpanded && !cornerCorrectionTriggered &&
                    phaseElapsedScaledSeconds >= CORNER_CORRECTION_DELAY_SECONDS - 1e-6f
                ) {
                    cornerCorrectionTriggered = true
                    overroundChannel.retarget(0f, LiquidMenuSpringSpec.EjectSpring)
                    kickChannel.retarget(0f, LiquidMenuSpringSpec.EjectSpring)
                }

                if (!opticalReleaseTriggered &&
                    phaseElapsedScaledSeconds >= opticalReleaseDelay - 1e-6f
                ) {
                    opticalReleaseTriggered = true
                    val lensOffSpec = if (targetExpanded) {
                        LiquidMenuSpringSpec.EjectLensOffSpring
                    } else {
                        LiquidMenuSpringSpec.AbsorbLensOffSpring
                    }
                    lensBoostChannel.retarget(0f, lensOffSpec)
                    portalZoomChannel.retarget(0f, LiquidMenuSpringSpec.BlurOutSpring)
                }
            }
        }
        return currentFrame()
    }

    fun currentFrame(): LiquidMenuMorphFrame {
        val restW = targetRect.width.coerceAtLeast(1f)
        val restH = targetRect.height.coerceAtLeast(1f)
        val minW = (startRect.width * 0.85f).coerceAtLeast(1f)
        val minH = (startRect.height * 0.85f).coerceAtLeast(1f)

        val liveW = widthChannel.value.coerceIn(minW, restW * 1.15f)
        val liveH = heightChannel.value.coerceIn(minH, restH * 1.15f)

        val widthProgress = computeAxisProgress(liveW, startRect.width, restW, targetExpanded)
        val heightProgress = computeAxisProgress(liveH, startRect.height, restH, targetExpanded)
        val openProgress = maxOf(widthProgress, heightProgress).coerceIn(0f, 1f)

        val verticalKickDir = if (opensAbove) -1f else 1f
        val horizontalKickDir = when {
            anchorOriginXFraction > 0.55f -> -1f
            anchorOriginXFraction < 0.45f -> 1f
            else -> 0f
        }
        val kick = kickChannel.value.coerceIn(-0.4f, 1.35f)
        val kickScaleFactor = (liveH / restH).coerceIn(0.15f, 1.1f)
        val translationXDp = horizontalKickDir * HORIZONTAL_KICK_DP * kick * kickScaleFactor
        val translationYDp = verticalKickDir * VERTICAL_KICK_DP * kick * kickScaleFactor

        val liveLeftPx = centerXChannel.value - liveW * 0.5f + translationXDp * density
        val liveTopPx = centerYChannel.value - liveH * 0.5f + translationYDp * density

        val halfMinDimDp = (minOf(liveW, liveH) * 0.5f) / density
        val restingCornerDp = targetCornerRadiusDp.coerceAtMost(halfMinDimDp)
        val overround = overroundChannel.value.coerceIn(0f, 1f)
        val cornerRadiusDp = (restingCornerDp + (halfMinDimDp - restingCornerDp) * overround)
            .coerceIn(1f, halfMinDimDp.coerceAtLeast(1f))

        val contentProgress = contentProgressChannel.value.coerceIn(0f, 1f)
        val contentAlpha = if (targetExpanded) {
            // Progress-coupled reveal threshold aligned with Mochi Ios27Menu (`contentAt ≈ 0.140f`):
            // content begins revealing only after the droplet opens past the 30ms spring threshold.
            val spatialReveal = ((openProgress - CONTENT_REVEAL_PROGRESS_THRESHOLD) /
                (1f - CONTENT_REVEAL_PROGRESS_THRESHOLD)).coerceIn(0f, 1f)
            minOf(contentProgress, spatialReveal).coerceIn(0f, 1f)
        } else {
            contentProgress
        }
        val blurRatio = (1f - contentProgress).coerceIn(0f, 1f)
        val contentBlurDp = if (blurRatio <= 0.02f) 0f else MAX_CONTENT_BLUR_DP * blurRatio
        val contentZoom = 1f + MAX_CONTENT_ZOOM_EXTRA * portalZoomChannel.value.coerceIn(0f, 1f)
        val edgeLensBoost = 1f + MAX_EDGE_LENS_BOOST_EXTRA * lensBoostChannel.value.coerceIn(0f, 1f)

        // Small circular button triggers stay full opacity until the final ~15% droplet merge;
        // large card / detached menus scale proportionally (1.0 -> 0.82) while fading smoothly with openProgress.
        val panelAlpha = when {
            targetExpanded -> 1f
            usesCardScaleCollapse -> openProgress.coerceIn(0f, 1f)
            else -> (openProgress / CLOSE_FADE_START_PROGRESS).coerceIn(0f, 1f)
        }
        val opticsWeight = panelAlpha

        val timelineFinished = (!targetExpanded || cornerCorrectionTriggered) && opticalReleaseTriggered
        val allChannelsSettled = timelineFinished &&
            centerXChannel.isSettled &&
            centerYChannel.isSettled &&
            widthChannel.isSettled &&
            heightChannel.isSettled &&
            overroundChannel.isSettled &&
            kickChannel.isSettled &&
            contentProgressChannel.isSettled &&
            lensBoostChannel.isSettled &&
            portalZoomChannel.isSettled

        val visuallyCollapsed = !targetExpanded && (
            allChannelsSettled ||
                (panelAlpha <= COLLAPSE_UNMOUNT_ALPHA_THRESHOLD && contentProgress <= COLLAPSED_PROGRESS_THRESHOLD)
            )

        val isTriggerHidden = !visuallyCollapsed && (
            openProgress > LiquidMenuDragSession.TRIGGER_HANDOFF_PROGRESS ||
                (targetExpanded && panelAlpha > 0.5f && phaseElapsedScaledSeconds > 0f)
            )

        return LiquidMenuMorphFrame(
            leftPx = liveLeftPx,
            topPx = liveTopPx,
            widthPx = liveW,
            heightPx = liveH,
            cornerRadiusDp = cornerRadiusDp,
            panelAlpha = panelAlpha,
            contentAlpha = contentAlpha,
            contentBlurDp = contentBlurDp,
            contentZoom = contentZoom,
            edgeLensBoost = edgeLensBoost,
            opticsWeight = opticsWeight,
            contentProgress = contentProgress,
            openProgress = openProgress,
            isTriggerHidden = isTriggerHidden,
            isSettled = allChannelsSettled,
            isVisuallyCollapsed = visuallyCollapsed,
            scaleX = (liveW / restW).coerceAtLeast(0.05f),
            scaleY = (liveH / restH).coerceAtLeast(0.05f),
            translationXDp = translationXDp,
            translationYDp = translationYDp,
        )
    }

    private fun isAtCollapsedRest(): Boolean =
        !targetExpanded &&
            contentProgressChannel.value <= 0.005f &&
            abs(widthChannel.value - startRect.width) <= 1f &&
            abs(heightChannel.value - startRect.height) <= 1f &&
            abs(widthChannel.velocity) <= 1f &&
            abs(heightChannel.velocity) <= 1f

    private fun snapGeometryToStart() {
        centerXChannel.snapTo(startRect.center.x)
        centerYChannel.snapTo(startRect.center.y)
        widthChannel.snapTo(startRect.width)
        heightChannel.snapTo(startRect.height)
    }

    /** Exposes current height velocity (px/s) for diagnostics and continuity verification tests. */
    internal fun heightVelocityPxPerSec(): Float = heightChannel.velocity

    /** Normalized scaleY velocity (`heightVelocity / restHeight`) for continuity verification tests. */
    internal fun scaleYVelocity(): Float = heightChannel.velocity / targetRect.height.coerceAtLeast(1f)

    internal fun startDropletRect(): Rect = startRect
    internal fun restingTargetRect(): Rect = targetRect

    companion object {
        const val CORNER_CORRECTION_DELAY_SECONDS: Float = 0.052f
        const val OPTICAL_RELEASE_DELAY_SECONDS: Float = 0.064f
        const val CLOSE_OPTICAL_RELEASE_DELAY_SECONDS: Float = 0.055f
        /**
         * Progress-coupled content reveal threshold matching Mochi `Ios27Menu.contentAt`:
         * exact step progress of `EjectSpring` (`response = 0.30s, dampingRatio = 0.80`) at `t = 0.03s`
         * (`≈ 0.1404f`).
         */
        val CONTENT_REVEAL_PROGRESS_THRESHOLD: Float = computeUnderdampedSpringProgress(
            responseSeconds = 0.30f,
            dampingRatio = 0.80f,
            elapsedSeconds = 0.03f,
        )
        const val MAX_CONTENT_BLUR_DP: Float = 4.5f

        internal fun computeUnderdampedSpringProgress(
            responseSeconds: Float,
            dampingRatio: Float,
            elapsedSeconds: Float,
        ): Float {
            val w = (2.0 * PI / responseSeconds.toDouble())
            val wd = w * sqrt(1.0 - dampingRatio.toDouble() * dampingRatio.toDouble())
            val zw = dampingRatio.toDouble() * w
            val t = elapsedSeconds.toDouble()
            return (1.0 - exp(-zw * t) * (cos(wd * t) + (zw / wd) * sin(wd * t))).toFloat().coerceIn(0f, 1f)
        }
        const val MAX_CONTENT_ZOOM_EXTRA: Float = 0.18f
        const val MAX_EDGE_LENS_BOOST_EXTRA: Float = 0.65f
        const val MIN_DROPLET_SIZE_DP: Float = 40f
        const val DEFAULT_PANEL_HEIGHT_DP: Float = 320f
        const val VERTICAL_KICK_DP: Float = 7.5f
        const val HORIZONTAL_KICK_DP: Float = 2.5f
        const val CLOSE_FADE_START_PROGRESS: Float = 0.15f
        const val CARD_COLLAPSE_SCALE: Float = 0.82f
        const val COLLAPSE_UNMOUNT_ALPHA_THRESHOLD: Float = 0.01f
        private const val COLLAPSED_PROGRESS_THRESHOLD: Float = 0.02f
        private const val WIDE_ANCHOR_WIDTH_RATIO: Float = 0.65f
        private const val WIDE_ANCHOR_DROPLET_WIDTH_RATIO: Float = 0.52f

        internal fun isCardOrDetachedAnchor(
            anchorBoundsInHost: Rect?,
            density: Float,
        ): Boolean {
            if (anchorBoundsInHost == null ||
                anchorBoundsInHost.isEmpty ||
                !anchorBoundsInHost.left.isFinite() ||
                !anchorBoundsInHost.top.isFinite()
            ) {
                return true
            }
            return LiquidMenuPlacementMath.isWideCardAnchor(anchorBoundsInHost, density)
        }

        private fun resolveTargetRect(
            explicit: Rect?,
            panelWidthDp: Float,
            panelHeightDp: Float,
            density: Float,
        ): Rect {
            if (explicit != null && !explicit.isEmpty && explicit.left.isFinite() && explicit.top.isFinite()) {
                return explicit
            }
            val w = (if (panelWidthDp.isFinite() && panelWidthDp > 0f) panelWidthDp else LiquidMenuAnchor.DEFAULT_PREFERRED_WIDTH_DP) * density
            val h = (if (panelHeightDp.isFinite() && panelHeightDp > 0f) panelHeightDp else DEFAULT_PANEL_HEIGHT_DP) * density
            return Rect(0f, 0f, w.coerceAtLeast(1f), h.coerceAtLeast(1f))
        }

        private fun computeStartDropletRect(
            anchorBoundsInHost: Rect?,
            targetRect: Rect,
            opensAbove: Boolean,
            anchorOriginXFraction: Float,
            density: Float,
        ): Rect {
            if (isCardOrDetachedAnchor(anchorBoundsInHost, density)) {
                val scaledW = (targetRect.width * CARD_COLLAPSE_SCALE).coerceAtLeast(1f)
                val scaledH = (targetRect.height * CARD_COLLAPSE_SCALE).coerceAtLeast(1f)
                val safeOriginX = anchorOriginXFraction.coerceIn(0.05f, 0.95f)
                val pivotX = targetRect.left + targetRect.width * safeOriginX
                val left = pivotX - scaledW * safeOriginX
                val top = if (opensAbove) {
                    targetRect.bottom - scaledH
                } else {
                    targetRect.top
                }
                return Rect(
                    left = left,
                    top = top,
                    right = left + scaledW,
                    bottom = top + scaledH,
                )
            }

            val minSizePx = MIN_DROPLET_SIZE_DP * density
            val validAnchor = anchorBoundsInHost!!
            val isWideAnchor = validAnchor.width > targetRect.width * WIDE_ANCHOR_WIDTH_RATIO
            val startW = if (isWideAnchor) {
                maxOf(targetRect.width * WIDE_ANCHOR_DROPLET_WIDTH_RATIO, minSizePx)
                    .coerceAtMost(targetRect.width)
            } else {
                maxOf(validAnchor.width, minSizePx).coerceAtMost(targetRect.width)
            }
            val startH = maxOf(validAnchor.height, minSizePx).coerceAtMost(targetRect.height)
            val cx = if (isWideAnchor) {
                if (anchorOriginXFraction > 0.55f) {
                    targetRect.right - startW * 0.5f
                } else if (anchorOriginXFraction < 0.45f) {
                    targetRect.left + startW * 0.5f
                } else {
                    validAnchor.center.x.coerceIn(
                        targetRect.left + startW * 0.5f,
                        targetRect.right - startW * 0.5f,
                    )
                }
            } else {
                validAnchor.center.x
            }
            val cy = validAnchor.center.y
            return Rect(
                left = cx - startW * 0.5f,
                top = cy - startH * 0.5f,
                right = cx + startW * 0.5f,
                bottom = cy + startH * 0.5f,
            )
        }

        private fun computeAxisProgress(
            live: Float,
            start: Float,
            rest: Float,
            targetExpanded: Boolean,
        ): Float {
            val span = rest - start
            return if (abs(span) > 1f) {
                ((live - start) / span).coerceIn(0f, 1.2f)
            } else {
                if (targetExpanded) 1f else 0f
            }
        }
    }
}
