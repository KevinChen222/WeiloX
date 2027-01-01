package com.amplayer.navidrome.core.miniplayer

import androidx.compose.runtime.Immutable
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.util.lerp
import com.amplayer.navidrome.core.designsystem.components.resolveDockGlassTint
import com.amplayer.navidrome.core.designsystem.cover.CoverArtTier
import com.amplayer.navidrome.core.designsystem.cover.SubsonicCoverRequest
import com.amplayer.navidrome.core.designsystem.motion.AmJellyDeformation
import com.amplayer.navidrome.core.designsystem.motion.AmJellyPhysics
import com.amplayer.navidrome.core.designsystem.motion.AmJellySpringProfile
import com.amplayer.navidrome.core.liquidglass.components.resolveLiquidGlassSurfaceAppearance
import com.amplayer.navidrome.core.liquidglass.components.resolveStaticFallbackGlassMaxAlpha
import com.amplayer.navidrome.core.liquidglass.tokens.LiquidGlassPalette
import com.amplayer.navidrome.core.liquidglass.tokens.LiquidGlassTier
import com.amplayer.navidrome.core.liquidglass.tokens.ResolvedGlassEngine
import kotlin.math.abs

/**
 * Spring profile selected for a given Collapse gesture.
 */
@Immutable
data class MiniPlayerCollapseProfiles(
    val vertical: AmJellySpringProfile,
    val horizontal: AmJellySpringProfile,
    val usesCushionRebound: Boolean,
)

/**
 * Standalone, pure-Kotlin 120Hz **Unified Single-Channel MiniPlayer Morph Engine**.
 *
 * Design guarantees:
 * 1. **Zero rightward/upward handoff jerk on Expand**: Driven by ONE unified spring progress `p`
 *    (zero desynchronized 2nd horizontal spring!) with zero-slope `c2 = 1.0f` landing curves for
 *    `coverXT`, `coverYT`, and `sizeT`. At `p = HERO_ARTWORK_REVEAL_PROGRESS (0.990f)`, the morph
 *    cover matches `HeroArtwork` within **< 1.0 px** horizontally, vertically, and in size, and
 *    [expandedHandoffLatched] locks permanently so the cover never shakes after arrival.
 * 2. **Direct, clean Collapse (no J-hook sideways detour)**: Cover glides directly back into the
 *    resting MiniPlayer thumbnail slot without any sideways detour or lingering over center title
 *    text, while the unified capsule + cover lands together with a refined, cohesive Q-elastic
 *    cushion on full-height tap/fast swipe (`~380ms`) or instant crisp settle (`~100–160ms`) on
 *    slow drag / partial abort.
 * 3. **Strict geometric containment invariant**: For every progress value (including peak cushion),
 *    `artworkRect` stays strictly INSIDE `containerRect` and NEVER protrudes above `containerRect.top`.
 */
@Immutable
object MiniPlayerMorphEngine {

    /** Soft iOS 26 G2 corner radius (`6.5dp`) for the `32dp` cover artwork inside the resting pill. */
    const val MINI_ARTWORK_CORNER_DP: Float = 6.5f

    /** Progress at which settled Hero artwork becomes visible underneath the morph cover. */
    const val HERO_ARTWORK_REVEAL_PROGRESS: Float = 0.990f

    /** Progress at which the morph cover hands off ownership cleanly to settled Hero artwork. */
    const val SETTLED_HANDOFF_PROGRESS: Float = 0.996f

    /** Low-end progress below which shared morph cover hides once resting MiniPlayer is painted. */
    const val SHARED_ARTWORK_HIDE_LOW_PROGRESS: Float = 0.001f

    /** Progress point at or below which resting MiniPlayer artwork is already rendered underneath. */
    const val MINI_ARTWORK_REVEAL_PROGRESS: Float = 0.003f

    /** Progress point by which MiniPlayer / bottom dock chrome has completely faded out. */
    const val MINI_CHROME_FADE_END_PROGRESS: Float = 0.28f

    /** Progress at or below which full-screen Now Playing background has fully yielded to Liquid Glass (`0f`). */
    const val FULL_BACKGROUND_FADE_START_PROGRESS: Float = 0.14f
    /** Progress at or above which full-screen Now Playing background is 100% opaque (`1f`). */
    const val FULL_BACKGROUND_FADE_END_PROGRESS: Float = 0.74f
    /** Early background fade window `[0.04f, 0.36f]` when re-expanding directly from lyrics/queue. */
    const val COMPACT_ANCHOR_BACKGROUND_FADE_START_PROGRESS: Float = 0.04f
    const val COMPACT_ANCHOR_BACKGROUND_FADE_END_PROGRESS: Float = 0.36f

    /**
     * Progress below which the underlying Liquid Glass vessel pre-engages live backdrop sampling,
     * blur, and vibrancy while still strictly occluded behind `fullBackgroundAlpha == 1f`.
     */
    const val VESSEL_BACKDROP_ENGAGE_PROGRESS: Float = 0.80f

    /** Progress below which edge lens refraction smoothly ramps in from `0f` to resting `1f`. */
    const val VESSEL_LENS_ENGAGE_PROGRESS: Float = 0.50f

    /** Progress below which specular rim highlight smoothly ramps in from `0f` to resting `1f`. */
    const val VESSEL_HIGHLIGHT_ENGAGE_PROGRESS: Float = 0.70f

    /** Progress below which the morph vessel's analytical exterior shadow begins blooming in (`0f -> 1f`). */
    const val VESSEL_SHADOW_ENGAGE_PROGRESS: Float = 0.48f

    /** Progress at or below which the morph vessel's exterior shadow reaches full `1f` parity before landing. */
    const val VESSEL_SHADOW_FULL_PROGRESS: Float = 0.04f

    /** Expanded sheet stays open on slow release when dragged down less than ~27% screen height (`p > 0.65f`). */
    const val EXPANDED_KEEP_THRESHOLD: Float = 0.65f

    /** Collapsed MiniPlayer expands on release once dragged upward past ~14% (`p > 0.14f`). */
    const val COLLAPSED_EXPAND_THRESHOLD: Float = 0.14f

    /** Crisp vertical fling threshold (`260.dp/s`) for effortless collapse and responsive expand. */
    const val SETTLE_VELOCITY_THRESHOLD_DP: Float = 260f

    /**
     * Normalized collapse progress below which pointer events pass straight through the morph
     * overlay to the resting [MiniPlayerBar] underneath (0ms dead touch lockout).
     */
    const val COLLAPSE_TOUCH_PASSTHROUGH_PROGRESS: Float = 0.14f

    /** Maximum downward cushion dip (dp) below resting MiniPlayer bottom, strictly inside the 7dp dock gap. */
    const val MAX_COLLAPSE_CUSHION_BOTTOM_DIP_DP: Float = 5.5f

    /**
     * Graceful nonlinear jelly Expand spring (`~310–340ms` main expansion, subtle upper boundary
     * jelly breath with zero secondary dip below [SETTLED_HANDOFF_PROGRESS]).
     */
    val ExpandVerticalProfile: AmJellySpringProfile = AmJellyPhysics.MiniPlayerExpandProfile

    /**
     * Graceful nonlinear jelly Collapse spring for full-height tap / fast downward swipe.
     * Descends smoothly in `~310–330ms` and lands with a soft Q-elastic bottom cushion.
     */
    val CollapseVerticalProfile: AmJellySpringProfile = AmJellyPhysics.MiniPlayerCollapseProfile

    /**
     * Crisp low-overshoot settle spring for slow drags released near the bottom (`p < 0.45f`)
     * or partial expand aborts.
     */
    val CollapseQuickSettleProfile: AmJellySpringProfile = AmJellyPhysics.MiniPlayerQuickSettleProfile

    /**
     * Selects physically unified Collapse spring profile based on release height & downward swipe
     * momentum:
     * - Full-height tap collapse (`startProgress >= 0.45f`) or brisk downward fling
     *   (`initialVerticalVelocity <= -0.85f`) -> force-calibrated landing cushion:
     *   - Gentle tap / low speed (`|v| <= 0.85`): higher damping (`0.77f`, `k = 124f`) yields a
     *     barely-there, silky ~2dp cushion flowing directly out of descent with zero delayed pop.
     *   - Fast downward flick (`|v| > 0.85..4.5+`): progressively lowers damping (`0.77f -> 0.60f`)
     *     and raises stiffness (`124f -> 152f`) so faster swipes produce proportionally deeper
     *     rebound and stronger dock/search compression.
     * - Slow controlled drag to bottom or partial expand abort -> crisp [CollapseQuickSettleProfile].
     */
    fun selectCollapseProfiles(
        startProgress: Float,
        initialVerticalVelocity: Float,
    ): MiniPlayerCollapseProfiles {
        val p = if (startProgress.isFinite()) startProgress.coerceIn(0f, 1f) else 0f
        val v = if (initialVerticalVelocity.isFinite()) initialVerticalVelocity else 0f
        val hasMomentumForCushion = p >= 0.45f || v <= -0.85f
        return if (hasMomentumForCushion) {
            val downwardSpeed = (-v).coerceAtLeast(0f)
            val swipeForce = ((downwardSpeed - 0.85f) / 3.65f).coerceIn(0f, 1f)
            val profile = AmJellySpringProfile(
                dampingRatio = lerp(0.77f, 0.64f, swipeForce),
                stiffness = lerp(124f, 148f, swipeForce),
                visibilityThreshold = CollapseVerticalProfile.visibilityThreshold,
            )
            MiniPlayerCollapseProfiles(
                vertical = profile,
                horizontal = profile,
                usesCushionRebound = true,
            )
        } else {
            MiniPlayerCollapseProfiles(
                vertical = CollapseQuickSettleProfile,
                horizontal = CollapseQuickSettleProfile,
                usesCushionRebound = false,
            )
        }
    }

    /**
     * Returns `true` when the unified collapse spring has finished its downward cushion and
     * rebounded into the sub-pixel rest band, ready to snap cleanly to `0f` and hand off atomically
     * with zero prolonged bottom jitter tail.
     */
    fun isCollapseReadyForEarlyHandoff(
        rawProgress: Float,
        verticalVelocity: Float,
        usesCushionRebound: Boolean = true,
    ): Boolean {
        if (!rawProgress.isFinite()) return true
        return if (usesCushionRebound) {
            // Require sub-quarter-pixel rebound (`|p| <= 0.0012f` -> <= 0.096dp cover dip and
            // <= 0.06dp dock sympathy) so gentle programmatic tap collapses (`peak = -0.00297`)
            // finish rebounding smoothly instead of snapping back from peak cushion bottom.
            abs(rawProgress) <= 0.0012f &&
                verticalVelocity >= 0f &&
                abs(verticalVelocity) <= 0.36f
        } else {
            abs(rawProgress) <= 0.014f &&
                abs(verticalVelocity) <= 0.85f
        }
    }

    /**
     * Computes exact pixel geometry and cross-fade alphas for a single frame of the unified
     * single-channel MiniPlayer <-> Now Playing morph.
     */
    fun computeFrame(
        rawProgress: Float,
        horizontalProgress: Float = rawProgress,
        direction: MiniPlayerMorphDirection,
        miniContainerRect: Rect,
        miniArtworkRect: Rect,
        fullContainerRect: Rect,
        targetArtworkRect: Rect,
        miniCornerRadiusPx: Float,
        screenCornerRadiusPx: Float,
        targetArtworkScale: Float,
        targetArtworkCornerDp: Float,
        densityPxPerDp: Float,
        isDragging: Boolean,
        useCompactArtworkAnchor: Boolean = false,
        expandedHandoffLatched: Boolean = false,
        maxArtworkCornerRatio: Float = 0.5f,
        useFullBleedStageCurve: Boolean = false,
    ): MiniPlayerMorphFrame {
        @Suppress("UNUSED_VARIABLE")
        val keepCompatParam = horizontalProgress
        val dp = densityPxPerDp.coerceAtLeast(1f)
        val overshoot = AmJellyPhysics.decomposeOvershoot(rawProgress)
        val p = overshoot.clamped
        val upperBreach = overshoot.upperBreach
        val lowerBreach = overshoot.lowerBreach

        val safeTargetScale = targetArtworkScale.coerceIn(0.4f, 1.2f)
        val effTargetW = targetArtworkRect.width * safeTargetScale
        val effTargetH = targetArtworkRect.height * safeTargetScale
        val effTargetRect = Rect(
            left = targetArtworkRect.center.x - effTargetW * 0.5f,
            top = targetArtworkRect.center.y - effTargetH * 0.5f,
            right = targetArtworkRect.center.x + effTargetW * 0.5f,
            bottom = targetArtworkRect.center.y + effTargetH * 0.5f,
        )

        val containerRect: Rect
        val rawArtworkRect: Rect
        val containerCornerPx: Float
        val containerJelly: AmJellyDeformation
        val sizeT: Float
        val miniChromeAlpha: Float
        val fullBackgroundAlpha: Float
        val fullContentAlpha: Float
        val morphSurfaceAlpha: Float

        if (direction == MiniPlayerMorphDirection.EXPANDING) {
            // --- EXPAND (Single unified channel, zero-slope endpoint landing) ---
            val topT = AmJellyPhysics.cubicBezier1D(p, 0.24f, 0.96f)
            val bottomT = AmJellyPhysics.smootherstep(((p - 0.12f) / 0.64f).coerceIn(0f, 1f))
            val sideT = AmJellyPhysics.smootherstep((p / 0.90f).coerceIn(0f, 1f))

            val cLeft = lerp(miniContainerRect.left, fullContainerRect.left, sideT)
            val cRight = lerp(miniContainerRect.right, fullContainerRect.right, sideT)
            val cTop = lerp(miniContainerRect.top, fullContainerRect.top, topT)
            val cBottom = lerp(miniContainerRect.bottom, fullContainerRect.bottom, bottomT)
            containerRect = Rect(
                cLeft,
                cTop,
                cRight.coerceAtLeast(cLeft + 1f),
                cBottom.coerceAtLeast(cTop + 1f),
            )

            // Outer boundary cue only (host NEVER scales HeroArtwork/NowPlaying!)
            containerJelly = if (expandedHandoffLatched) {
                AmJellyDeformation()
            } else {
                AmJellyPhysics.computeExpandBoundaryJelly(upperBreach)
            }

            val midCorner = maxOf(miniCornerRadiusPx, screenCornerRadiusPx)
            val rawCorner = if (p < 0.5f) {
                lerp(miniCornerRadiusPx, midCorner, AmJellyPhysics.smoothstep(p * 2f))
            } else {
                lerp(midCorner, screenCornerRadiusPx, AmJellyPhysics.smoothstep((p - 0.5f) * 2f))
            }
            val maxLegalCorner = (containerRect.height * 0.5f).coerceAtLeast(0f)
            containerCornerPx = if (expandedHandoffLatched || (p >= SETTLED_HANDOFF_PROGRESS && upperBreach <= 0.0005f)) {
                0f
            } else {
                rawCorner.coerceIn(0f, maxLegalCorner)
            }

            // Cover glides horizontally-first (`c1 = 0.72`) while lifting smoothly ahead of the
            // revealing Now Playing title/star row (`c1 = 0.56`), and ALL 3 channels (`X`, `Y`,
            // `Size`) share `c2 = 1.0f` zero-slope landing so at `p = 0.990f` handoff, the cover
            // sits within < 1px of HeroArtwork (ZERO rightward jerk and ZERO title overlap!).
            val coverXT = AmJellyPhysics.cubicBezier1D(p, 0.72f, 1.0f)
            val coverYT = AmJellyPhysics.cubicBezier1D(p, 0.56f, 1.0f)
            sizeT = AmJellyPhysics.cubicBezier1D(p, 0.22f, 1.0f)

            val cx = lerp(miniArtworkRect.center.x, effTargetRect.center.x, coverXT)
            val cy = lerp(miniArtworkRect.center.y, effTargetRect.center.y, coverYT)
            val w = lerp(miniArtworkRect.width, effTargetRect.width, sizeT)
            val h = lerp(miniArtworkRect.height, effTargetRect.height, sizeT)
            rawArtworkRect = Rect(cx - w * 0.5f, cy - h * 0.5f, cx + w * 0.5f, cy + h * 0.5f)

            // Fade resting MiniPlayer chrome swiftly over [0.00, 0.10] so the expanding thumbnail
            // never overlaps the first character of the title text.
            miniChromeAlpha = (1f - AmJellyPhysics.smoothstep((p / 0.10f).coerceIn(0f, 1f))).coerceIn(0f, 1f)
            fullBackgroundAlpha = computeFullBackgroundAlpha(p, expandedHandoffLatched, isDragging, useCompactArtworkAnchor)
            fullContentAlpha = if (expandedHandoffLatched && !isDragging) 1f else unifiedContentRevealAlpha(p, MiniPlayerMorphDirection.EXPANDING)
            morphSurfaceAlpha = 1f
        } else {
            val u = (1f - p).coerceIn(0f, 1f)
            val rawBottomDipPx = lowerBreach * 84f * dp
            val maxBottomDipPx = MAX_COLLAPSE_CUSHION_BOTTOM_DIP_DP * dp
            val cushionScale = if (rawBottomDipPx > maxBottomDipPx && rawBottomDipPx > 0f) maxBottomDipPx / rawBottomDipPx else 1f
            val coverDipYPx = lowerBreach * 80f * dp * cushionScale
            val dynamicCollapse = if (useFullBleedStageCurve) {
                MiniPlayerDynamicMorphMath.computeDynamicCollapseGeometry(u, effTargetRect, miniArtworkRect, coverDipYPx)
            } else null
            val topCollapseT = dynamicCollapse?.containerTopT ?: AmJellyPhysics.cubicBezier1D(u, 0.24f, 0.86f)
            val sideCollapseT = dynamicCollapse?.containerSideT ?: AmJellyPhysics.smootherstep((u / 0.90f).coerceIn(0f, 1f))
            // Clear the bottom dock zone before the dock emerges into its resting position.
            val bottomCollapseT = AmJellyPhysics.smootherstep((u / 0.65f).coerceIn(0f, 1f))
            val topDipPx = lowerBreach * 76f * dp * cushionScale
            val bottomJellyCradlePx = rawBottomDipPx * cushionScale
            val sideJellySpreadPx = lowerBreach * 5.0f * dp * cushionScale

            val baseLeft = lerp(fullContainerRect.left, miniContainerRect.left, sideCollapseT)
            val baseRight = lerp(fullContainerRect.right, miniContainerRect.right, sideCollapseT)
            val baseTop = lerp(fullContainerRect.top, miniContainerRect.top, topCollapseT)
            val baseBottom = lerp(fullContainerRect.bottom, miniContainerRect.bottom, bottomCollapseT)

            val cLeft = (baseLeft - sideJellySpreadPx).coerceAtLeast(fullContainerRect.left)
            val cRight = (baseRight + sideJellySpreadPx).coerceAtMost(fullContainerRect.right)
            val cTop = baseTop + topDipPx
            val cBottom = (baseBottom + bottomJellyCradlePx).coerceAtMost(fullContainerRect.bottom)
            containerRect = Rect(cLeft, cTop, cRight.coerceAtLeast(cLeft + 1f), cBottom.coerceAtLeast(cTop + 1f))
            containerJelly = AmJellyPhysics.computeCollapseBoundaryJelly(lowerBreach)

            val midCorner = maxOf(miniCornerRadiusPx, screenCornerRadiusPx)
            val rawCorner = if (u < 0.5f) {
                lerp(screenCornerRadiusPx, midCorner, AmJellyPhysics.smoothstep(u * 2f))
            } else {
                lerp(midCorner, miniCornerRadiusPx, AmJellyPhysics.smoothstep((u - 0.5f) * 2f))
            }
            val maxLegalCorner = (containerRect.height * 0.5f).coerceAtLeast(0f)
            // Canceled collapse drags stay on COLLAPSING geometry back to p -> 1f; clear corner at settle.
            containerCornerPx = if (expandedHandoffLatched || (p >= SETTLED_HANDOFF_PROGRESS && !isDragging && upperBreach <= 0.0005f)) {
                0f
            } else {
                rawCorner.coerceIn(0f, maxLegalCorner)
            }

            if (dynamicCollapse != null) {
                sizeT = dynamicCollapse.sizeT
                rawArtworkRect = dynamicCollapse.artworkRect
            } else {
                val coverXCollapseT = AmJellyPhysics.smootherstep(u)
                val coverYCollapseT = AmJellyPhysics.cubicBezier1D(u, 0.10f, 0.84f)
                sizeT = AmJellyPhysics.smootherstep(p)
                val cx = lerp(effTargetRect.center.x, miniArtworkRect.center.x, coverXCollapseT)
                val cy = lerp(effTargetRect.center.y, miniArtworkRect.center.y, coverYCollapseT) + coverDipYPx
                val w = lerp(miniArtworkRect.width, effTargetRect.width, sizeT)
                val h = lerp(miniArtworkRect.height, effTargetRect.height, sizeT)
                rawArtworkRect = Rect(cx - w * 0.5f, cy - h * 0.5f, cx + w * 0.5f, cy + h * 0.5f)
            }

            // Staggered after outer vessel returns ([0.54, 0.18]): MiniPlayer chrome starts
            // revealing at p = 0.38 and reaches full 1.0f at p = 0.12 before resting handoff.
            miniChromeAlpha = (1f - AmJellyPhysics.smootherstep(((p - 0.12f) / 0.26f).coerceIn(0f, 1f))).coerceIn(0f, 1f)
            fullBackgroundAlpha = computeFullBackgroundAlpha(p, expandedHandoffLatched, isDragging, useCompactArtworkAnchor)
            fullContentAlpha = if (expandedHandoffLatched && !isDragging) 1f else unifiedContentRevealAlpha(p, MiniPlayerMorphDirection.COLLAPSING)
            morphSurfaceAlpha = 1f
        }

        // --- HARD GEOMETRIC CONTAINMENT INVARIANT ---
        val miniTopInset = (miniArtworkRect.top - miniContainerRect.top).coerceIn(2f * dp, 12f * dp)
        val miniBottomInset = (miniContainerRect.bottom - miniArtworkRect.bottom).coerceIn(2f * dp, 12f * dp)
        val miniSideInset = minOf(
            miniArtworkRect.left - miniContainerRect.left,
            miniContainerRect.right - miniArtworkRect.right,
        ).coerceIn(2f * dp, 14f * dp)
        val insetT = AmJellyPhysics.smoothstep(p)
        val safeTopInset = lerp(miniTopInset, minOf(miniTopInset, (effTargetRect.top - fullContainerRect.top).coerceAtLeast(0f)), insetT)
        val safeBottomInset = lerp(miniBottomInset, minOf(miniBottomInset, (fullContainerRect.bottom - effTargetRect.bottom).coerceAtLeast(0f)), insetT)
        val safeLeftInset = lerp(miniSideInset, minOf(miniSideInset, (effTargetRect.left - fullContainerRect.left).coerceAtLeast(0f)), insetT)
        val safeRightInset = lerp(miniSideInset, minOf(miniSideInset, (fullContainerRect.right - effTargetRect.right).coerceAtLeast(0f)), insetT)

        val availW = (containerRect.width - safeLeftInset - safeRightInset).coerceAtLeast(1f)
        val availH = (containerRect.height - safeTopInset - safeBottomInset).coerceAtLeast(1f)
        val rawW = rawArtworkRect.width.coerceAtLeast(1f)
        val rawH = rawArtworkRect.height.coerceAtLeast(1f)
        val containmentScale = minOf(1f, availW / rawW, availH / rawH).coerceAtLeast(0f)
        val fittedW = (rawW * containmentScale).coerceAtLeast(1f)
        val fittedH = (rawH * containmentScale).coerceAtLeast(1f)

        val minLeft = containerRect.left + safeLeftInset
        val maxLeft = (containerRect.right - safeRightInset - fittedW).coerceAtLeast(minLeft)
        val clampedLeft = (rawArtworkRect.center.x - fittedW * 0.5f).coerceIn(minLeft, maxLeft)
        val minTop = containerRect.top + safeTopInset
        val maxTop = (containerRect.bottom - safeBottomInset - fittedH).coerceAtLeast(minTop)
        val clampedTop = (rawArtworkRect.center.y - fittedH * 0.5f).coerceIn(minTop, maxTop)
        val finalArtworkRect = Rect(clampedLeft, clampedTop, clampedLeft + fittedW, clampedTop + fittedH)

        val scrimAlpha = (AmJellyPhysics.smoothstep(p) * 0.54f).coerceIn(0f, 0.54f)
        val isMorphArtworkVisible = if (expandedHandoffLatched && !isDragging) false else (p < SETTLED_HANDOFF_PROGRESS || isDragging)
        val isHeroArtworkVisible = when {
            expandedHandoffLatched && !isDragging -> true
            direction == MiniPlayerMorphDirection.COLLAPSING || isDragging -> !isMorphArtworkVisible
            else -> p >= HERO_ARTWORK_REVEAL_PROGRESS
        }
        val clipContainer = if (expandedHandoffLatched && !isDragging) {
            false
        } else {
            p < SETTLED_HANDOFF_PROGRESS || upperBreach > 0.0005f || lowerBreach > 0.0005f
        }

        val rawArtworkCornerDp = lerp(MINI_ARTWORK_CORNER_DP, targetArtworkCornerDp, sizeT)
        val safeMaxCornerRatio = if (maxArtworkCornerRatio.isFinite()) maxArtworkCornerRatio.coerceIn(0.05f, 0.5f) else 0.5f
        val minArtworkDimDp = minOf(finalArtworkRect.width, finalArtworkRect.height) / dp
        val maxArtworkCornerDp = maxOf(MINI_ARTWORK_CORNER_DP, minArtworkDimDp * safeMaxCornerRatio)
        val artworkCornerDp = rawArtworkCornerDp.coerceIn(0f, minOf(maxArtworkCornerDp, minArtworkDimDp * 0.5f))
        val peakShadowDp = if (useCompactArtworkAnchor) 4f else 12f
        val handoffShadowFade = if (p >= HERO_ARTWORK_REVEAL_PROGRESS) {
            1f - ((p - HERO_ARTWORK_REVEAL_PROGRESS) / (SETTLED_HANDOFF_PROGRESS - HERO_ARTWORK_REVEAL_PROGRESS))
                .coerceIn(0f, 1f)
        } else {
            1f
        }
        val artworkShadowDp = (peakShadowDp * AmJellyPhysics.smoothstep(p) * handoffShadowFade).coerceAtLeast(0f)

        return MiniPlayerMorphFrame(
            containerRect = containerRect,
            containerCornerRadiusPx = containerCornerPx,
            containerJelly = containerJelly,
            artworkRect = finalArtworkRect,
            artworkCornerDp = artworkCornerDp,
            artworkShadowDp = artworkShadowDp,
            scrimAlpha = scrimAlpha,
            morphSurfaceAlpha = morphSurfaceAlpha,
            miniChromeAlpha = miniChromeAlpha,
            fullBackgroundAlpha = fullBackgroundAlpha,
            fullContentAlpha = fullContentAlpha,
            isMorphArtworkVisible = isMorphArtworkVisible,
            isHeroArtworkVisible = isHeroArtworkVisible,
            clipContainer = clipContainer,
        )
    }

    /**
     * Direction-independent C2-smooth crossfade alpha (`0f..1f`) for the full-screen Now Playing
     * background over the resting Liquid Glass vessel. Keeping Expand and Collapse on one shared
     * curve guarantees zero single-frame color jumps when a drag reverses direction mid-flight.
     */
    fun computeFullBackgroundAlpha(
        progress: Float,
        expandedHandoffLatched: Boolean = false,
        isDragging: Boolean = false,
        useCompactArtworkAnchor: Boolean = false,
    ): Float {
        if (expandedHandoffLatched && !isDragging) return 1f
        val p = if (progress.isFinite()) progress.coerceIn(0f, 1f) else 0f
        val start = if (useCompactArtworkAnchor) COMPACT_ANCHOR_BACKGROUND_FADE_START_PROGRESS else FULL_BACKGROUND_FADE_START_PROGRESS
        val end = if (useCompactArtworkAnchor) COMPACT_ANCHOR_BACKGROUND_FADE_END_PROGRESS else FULL_BACKGROUND_FADE_END_PROGRESS
        val span = (end - start).coerceAtLeast(1e-4f)
        return AmJellyPhysics.smootherstep(((p - start) / span).coerceIn(0f, 1f))
    }

    /**
     * Returns `true` when the underlying Liquid Glass vessel is strictly occluded behind the
     * 100%-opaque full-screen Now Playing background during a non-interactive expand flight.
     */
    fun isVesselExpandOccluded(
        progress: Float,
        direction: MiniPlayerMorphDirection,
        isDragging: Boolean,
        useCompactArtworkAnchor: Boolean = false,
    ): Boolean {
        if (isDragging || direction != MiniPlayerMorphDirection.EXPANDING) return false
        val p = if (progress.isFinite()) progress else 0f
        val end = if (useCompactArtworkAnchor) COMPACT_ANCHOR_BACKGROUND_FADE_END_PROGRESS else FULL_BACKGROUND_FADE_END_PROGRESS
        return p >= end
    }

    /**
     * Computes the Liquid Glass vessel's backdrop sampling, layer opacity, lens refraction, and
     * specular highlight weights for a single morph frame.
     *
     * Because [VESSEL_BACKDROP_ENGAGE_PROGRESS] (`0.80f`) sits strictly above
     * [FULL_BACKGROUND_FADE_END_PROGRESS] (`0.74f`), live backdrop sampling + blur + vibrancy
     * engage and fade `vesselLayerAlpha` `0f -> 1f` completely behind opaque `fullBackgroundAlpha == 1f`.
     * Once `fullBackgroundAlpha` starts fading (`p < 0.74f`), the vessel stays locked at resting
     * Liquid Glass optics (`sampleBackdrop = true`, `vesselLayerAlpha = 1f`), eliminating mid-collapse
     * blur/vibrancy/scrim brightness pops.
     */
    fun computeVesselOpticalState(
        progress: Float,
        clipContainer: Boolean,
        activeOwner: Boolean,
    ): MiniPlayerVesselOpticalState {
        if (!clipContainer || !activeOwner) {
            return MiniPlayerVesselOpticalState(
                sampleBackdrop = false,
                vesselLayerAlpha = 0f,
                lensWeight = 0f,
                highlightWeight = 0f,
            )
        }
        val p = if (progress.isFinite()) progress.coerceIn(0f, 1f) else 0f
        val sampleBackdrop = p < VESSEL_BACKDROP_ENGAGE_PROGRESS
        val engageSpan = (VESSEL_BACKDROP_ENGAGE_PROGRESS - FULL_BACKGROUND_FADE_END_PROGRESS)
            .coerceAtLeast(1e-4f)
        val vesselLayerAlpha = AmJellyPhysics.smootherstep(
            ((VESSEL_BACKDROP_ENGAGE_PROGRESS - p) / engageSpan).coerceIn(0f, 1f),
        )
        val lensWeight = 1f - AmJellyPhysics.smootherstep(
            (p / VESSEL_LENS_ENGAGE_PROGRESS).coerceIn(0f, 1f),
        )
        val highlightWeight = 1f - AmJellyPhysics.smootherstep(
            (p / VESSEL_HIGHLIGHT_ENGAGE_PROGRESS).coerceIn(0f, 1f),
        )
        return MiniPlayerVesselOpticalState(
            sampleBackdrop = sampleBackdrop,
            vesselLayerAlpha = vesselLayerAlpha,
            lensWeight = lensWeight,
            highlightWeight = highlightWeight,
        )
    }

    /**
     * Computes the C2-continuous exterior drop shadow opacity (`0f..1f`) for the morph vessel so
     * the analytical `erfc()` halo blooms smoothly from [VESSEL_SHADOW_ENGAGE_PROGRESS] (`0.48f`)
     * to full `1f` at [VESSEL_SHADOW_FULL_PROGRESS] (`0.04f`) before landing and handoff, matching
     * [MiniPlayerBar] pixel-for-pixel with zero delayed pop-in.
     */
    fun computeVesselExteriorShadowAlpha(
        progress: Float,
        vesselLayerAlpha: Float,
        morphSurfaceAlpha: Float,
    ): Float {
        if (!vesselLayerAlpha.isFinite() || !morphSurfaceAlpha.isFinite()) return 0f
        val p = if (progress.isFinite()) progress.coerceIn(0f, 1f) else 0f
        val span = (VESSEL_SHADOW_ENGAGE_PROGRESS - VESSEL_SHADOW_FULL_PROGRESS).coerceAtLeast(1e-4f)
        val ramp = 1f - AmJellyPhysics.smootherstep(
            ((p - VESSEL_SHADOW_FULL_PROGRESS) / span).coerceIn(0f, 1f),
        )
        return (vesselLayerAlpha.coerceIn(0f, 1f) * morphSurfaceAlpha.coerceIn(0f, 1f) * ramp)
            .coerceIn(0f, 1f)
    }

    /**
     * Resolves the exact resting Liquid Glass fill and fallback tokens shared between
     * [MiniPlayerBar] and [UnifiedMiniPlayerHost] using the same adaptive [resolveDockGlassTint]
     * luminance formula as the split bottom dock, guaranteeing zero tint or border delta at
     * `p = 0f` handoff on both API 33+ hardware backdrop and API 29–32 / no-backdrop pipelines.
     */
    fun resolveRestingGlassTokens(
        dynamicPalette: LiquidGlassPalette?,
        isDarkSurface: Boolean,
        glassTintBar: Color,
        glassBorderHighlight: Color,
        defaultSurfaceTint: Color,
        backdropDarkness: Float? = null,
        glassTier: LiquidGlassTier = LiquidGlassTier.Default,
    ): MiniPlayerRestingGlassTokens {
        val backdropFill = resolveDockGlassTint(
            isDarkSurface = isDarkSurface,
            glassTintBar = glassTintBar,
            engine = ResolvedGlassEngine.LIQUID_GLASS_BACKDROP,
            isMiniPlayer = true,
            palette = dynamicPalette,
            backdropDarkness = backdropDarkness,
            glassTier = glassTier,
        )
        val fallbackBaseTint = resolveDockGlassTint(
            isDarkSurface = isDarkSurface,
            glassTintBar = glassTintBar,
            engine = ResolvedGlassEngine.FEATHER_STATIC,
            isMiniPlayer = true,
            palette = dynamicPalette,
            backdropDarkness = backdropDarkness,
            glassTier = glassTier,
        )
        val fallbackAppearance = resolveLiquidGlassSurfaceAppearance(
            tintColor = fallbackBaseTint,
            defaultTintBarColor = defaultSurfaceTint,
            borderColor = glassBorderHighlight,
            palette = dynamicPalette,
            isDarkSurface = isDarkSurface,
            dynamicRole = null,
        )
        val fallbackFill = fallbackAppearance.tintColor.copy(
            alpha = fallbackAppearance.tintColor.alpha.coerceAtMost(
                resolveStaticFallbackGlassMaxAlpha(isDark = isDarkSurface),
            ),
        )
        return MiniPlayerRestingGlassTokens(
            backdropFill = backdropFill,
            fallbackBaseTint = fallbackBaseTint,
            fallbackFill = fallbackFill,
            fallbackBorderTop = fallbackAppearance.borderTop,
            fallbackBorderBottom = fallbackAppearance.borderBottom,
        )
    }

    fun isSharedArtworkVisible(progress: Float, isDragging: Boolean): Boolean {
        val p = progress.coerceIn(0f, 1f)
        return (p > SHARED_ARTWORK_HIDE_LOW_PROGRESS || (isDragging && p >= 0f)) &&
            p < SETTLED_HANDOFF_PROGRESS
    }

    fun isHeroArtworkVisible(progress: Float, hideForSubViewMorph: Boolean): Boolean {
        val p = progress.coerceIn(0f, 1f)
        return p >= HERO_ARTWORK_REVEAL_PROGRESS && !hideForSubViewMorph
    }

    fun shouldExpandAfterDrag(
        progress: Float,
        dragStartedExpanded: Boolean,
        velocityYPxPerSec: Float,
        velocityThresholdPxPerSec: Float,
    ): Boolean {
        val p = progress.coerceIn(0f, 1f)
        val threshold = velocityThresholdPxPerSec.coerceAtLeast(1f)
        return when {
            velocityYPxPerSec <= -threshold -> true
            velocityYPxPerSec >= threshold -> false
            dragStartedExpanded -> p > EXPANDED_KEEP_THRESHOLD
            else -> p > COLLAPSED_EXPAND_THRESHOLD
        }
    }

    fun bottomDockUnderMorphAlpha(progress: Float): Float {
        val p = progress.coerceIn(0f, 1f)
        return 1f - AmJellyPhysics.smoothstep(((p - 0.18f) / 0.40f).coerceIn(0f, 1f))
    }

    fun unifiedContentRevealAlpha(progress: Float): Float =
        unifiedContentRevealAlpha(progress, MiniPlayerMorphDirection.EXPANDING)

    fun unifiedContentRevealAlpha(
        progress: Float,
        direction: MiniPlayerMorphDirection,
    ): Float {
        val p = progress.coerceIn(0f, 1f)
        return if (direction == MiniPlayerMorphDirection.EXPANDING) {
            // Mid-expand progressive reveal: p in [0.34f, 0.84f] -> 0f..1f
            AmJellyPhysics.smootherstep(((p - 0.34f) / 0.50f).coerceIn(0f, 1f))
        } else {
            // Swift early exit on collapse (p in [0.96f, 0.72f] -> 1f..0f) so the descending cover
            // never brushes across the Now Playing title row.
            AmJellyPhysics.smootherstep(((p - 0.72f) / 0.24f).coerceIn(0f, 1f))
        }
    }

    fun resolveSharedArtworkTarget(
        useCompactArtworkAnchor: Boolean,
        compactArtworkBounds: Rect?,
        resolvedHeroRect: Rect,
        isPlaying: Boolean,
    ): MiniPlayerSharedTarget? {
        if (useCompactArtworkAnchor) {
            val compact = compactArtworkBounds ?: return null
            return MiniPlayerSharedTarget(
                rect = compact,
                settledScale = 1.0f,
                settledVisualCornerDp = 8f,
            )
        }
        val heroScale = if (isPlaying) 1.0f else 0.78f
        return MiniPlayerSharedTarget(
            rect = resolvedHeroRect,
            settledScale = heroScale,
            settledVisualCornerDp = 12f * heroScale,
        )
    }

    fun resolveMiniPlayerCoverRequest(request: SubsonicCoverRequest?): SubsonicCoverRequest? =
        request?.copy(tier = CoverArtTier.THUMBNAIL_240)

    /**
     * Computes center-aligned translation and strictly uniform scale (`scaleX == scaleY`) so a
     * natural-aspect artwork surface ([baseWidthPx] x [baseHeightPx]) always covers [artworkRect]
     * edge-to-edge inside its hardware clip without horizontal or vertical distortion.
     */
    fun computeMorphArtworkTransform(
        artworkRect: Rect,
        baseWidthPx: Float,
        baseHeightPx: Float,
    ): MiniPlayerArtworkTransform {
        val safeBaseW = if (baseWidthPx.isFinite()) baseWidthPx.coerceAtLeast(1f) else 1f
        val safeBaseH = if (baseHeightPx.isFinite()) baseHeightPx.coerceAtLeast(1f) else 1f
        val targetW = if (artworkRect.width.isFinite()) artworkRect.width.coerceAtLeast(1f) else 1f
        val targetH = if (artworkRect.height.isFinite()) artworkRect.height.coerceAtLeast(1f) else 1f
        val scale = maxOf(targetW / safeBaseW, targetH / safeBaseH).coerceIn(0.02f, 4f)
        return MiniPlayerArtworkTransform(
            translationX = artworkRect.center.x - safeBaseW * 0.5f,
            translationY = artworkRect.center.y - safeBaseH * 0.5f,
            scale = scale,
        )
    }

    /**
     * Fits a rectangle with [aspectRatio] (`width / height`, clamped to `[0.25, 4.0]`) centered
     * inside [bounds] while preserving its original proportion.
     */
    fun fitRectToAspectRatio(
        bounds: Rect,
        aspectRatio: Float,
    ): Rect {
        val maxW = if (bounds.width.isFinite()) bounds.width.coerceAtLeast(1f) else 1f
        val maxH = if (bounds.height.isFinite()) bounds.height.coerceAtLeast(1f) else 1f
        val safeAspect = if (aspectRatio.isFinite() && aspectRatio > 0f) {
            aspectRatio.coerceIn(0.25f, 4.0f)
        } else {
            1f
        }
        val boxAspect = maxW / maxH
        val fittedW: Float
        val fittedH: Float
        if (safeAspect >= boxAspect) {
            fittedW = maxW
            fittedH = (maxW / safeAspect).coerceAtLeast(1f)
        } else {
            fittedW = (maxH * safeAspect).coerceAtLeast(1f)
            fittedH = maxH
        }
        val cx = bounds.center.x
        val cy = bounds.center.y
        return Rect(
            left = cx - fittedW * 0.5f,
            top = cy - fittedH * 0.5f,
            right = cx + fittedW * 0.5f,
            bottom = cy + fittedH * 0.5f,
        )
    }

    private val RESTING_EXPAND_MELT = MiniPlayerExpandMelt(
        alpha = 1f,
        blurDp = 0f,
        hideArtwork = false,
    )
    private val FULLY_MELTED_VISIBLE_ARTWORK = MiniPlayerExpandMelt(
        alpha = 0f,
        blurDp = 14f,
        hideArtwork = false,
    )
    private val FULLY_MELTED_HIDDEN_ARTWORK = MiniPlayerExpandMelt(
        alpha = 0f,
        blurDp = 14f,
        hideArtwork = true,
    )

    fun computeMiniPlayerExpandMelt(
        sheetExpandProgress: Float,
        hideMiniArtworkForSharedTransition: Boolean,
    ): MiniPlayerExpandMelt {
        val p = if (sheetExpandProgress.isFinite()) sheetExpandProgress.coerceIn(0f, 1f) else 0f
        if (p <= 0f) return RESTING_EXPAND_MELT
        if (p >= 0.28f) {
            return if (hideMiniArtworkForSharedTransition) {
                FULLY_MELTED_HIDDEN_ARTWORK
            } else {
                FULLY_MELTED_VISIBLE_ARTWORK
            }
        }
        val hideArtwork = hideMiniArtworkForSharedTransition && p > MINI_ARTWORK_REVEAL_PROGRESS
        val t = (p / 0.28f).coerceIn(0f, 1f)
        val eased = t * t * (3f - 2f * t)
        return MiniPlayerExpandMelt(
            alpha = (1f - eased).coerceIn(0f, 1f),
            blurDp = (eased * 14f).coerceIn(0f, 14f),
            hideArtwork = hideArtwork,
        )
    }
}
