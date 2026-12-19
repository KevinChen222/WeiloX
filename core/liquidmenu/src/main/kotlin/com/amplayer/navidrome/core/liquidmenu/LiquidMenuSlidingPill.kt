package com.amplayer.navidrome.core.liquidmenu

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import com.amplayer.navidrome.core.jelly.JellyTimeScale
import com.amplayer.navidrome.core.jelly.LocalJellyTimeScale
import com.amplayer.navidrome.core.liquidglass.optics.LiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.LiquidSlidingLensFrame
import com.amplayer.navidrome.core.liquidglass.optics.LiquidSlidingLensStyle
import com.amplayer.navidrome.core.liquidglass.optics.LocalLiquidBackdrop
import com.amplayer.navidrome.core.liquidglass.optics.liquidSlidingLens
import com.amplayer.navidrome.core.liquidglass.tokens.LocalLiquidGlassEnvironment
import com.amplayer.navidrome.core.liquidglass.tokens.LocalLiquidGlassTier
import com.kyant.capsule.ContinuousRoundedRectangle
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sign
import kotlin.math.tanh
import kotlinx.coroutines.flow.first

/**
 * Per-frame Dock-style press magnification & velocity-stretch deformation for the floating Liquid
 * Glass sliding selection lens inside a Liquid Menu.
 */
@Immutable
data class LiquidMenuSlidingLensDeformation(
    val scaleX: Float,
    val scaleY: Float,
    val liquidIntensity: Float,
    val highlightBoost: Float,
    val chromaticBoost: Float,
    val highlightAngleDeg: Float,
)

/**
 * Dual-mode calibrated glass body, specular bevel, and fallback surface tokens for the Liquid Menu
 * sliding selection lens across both Light and Dark surfaces.
 */
@Immutable
data class LiquidMenuSlidingLensTokens(
    /** Subtle frosted backing applied over live refracted backdrop to protect text readability. */
    val backdropVeilColor: Color,
    /** Primary translucent glass tint at the top of the pill on API 33+ live backdrop. */
    val bodyTopColor: Color,
    /** Primary translucent glass tint at the bottom of the pill on API 33+ live backdrop. */
    val bodyBottomColor: Color,
    /** High-contrast frosted fill top color on API 29-32 / no-backdrop fallback. */
    val fallbackTopColor: Color,
    /** High-contrast frosted fill bottom color on API 29-32 / no-backdrop fallback. */
    val fallbackBottomColor: Color,
    /** Upper convex glass reflection sheen band. */
    val upperHighlightColor: Color,
    /** Top caustic white bevel rim. */
    val specularRimTopColor: Color,
    /** Bottom soft white bevel rim. */
    val specularRimBottomColor: Color,
    /** Crisp outer dark contact contour separating the floating glass pill from light/bright panels. */
    val outerContactRimColor: Color,
)

/**
 * Untransformed panel-local bounds and corner radius for the floating Liquid Glass sliding pill.
 */
@Immutable
data class LiquidMenuPillBounds(
    val left: Float,
    val top: Float,
    val width: Float,
    val height: Float,
    val cornerRadiusPx: Float,
) {
    val right: Float get() = left + width
    val bottom: Float get() = top + height
    val centerX: Float get() = left + width * 0.5f
    val centerY: Float get() = top + height * 0.5f
}

/**
 * Pure Kotlin continuous Dock-style band-tracking, optical deformation, and contrast calibration
 * math for the Liquid Menu sliding glass lens. Shared by both live rendering and JVM unit tests.
 */
@Immutable
object LiquidMenuSlidingLensMath {
    const val PRESS_SCALE_X: Float = 1.024f
    const val PRESS_SCALE_Y: Float = 1.050f
    const val MAX_VELOCITY_STRETCH: Float = 0.068f
    private const val VELOCITY_DECAY_DP_PER_SEC: Float = 720f
    private const val CROSS_AXIS_THINNING: Float = 0.36f
    private const val BAND_CLUSTER_TOLERANCE_DP: Float = 4f
    private const val WIDE_ROW_HORIZONTAL_LEAD_DP: Float = 3f
    private const val EDGE_OVERSCROLL_FRACTION: Float = 0.16f

    internal data class HorizontalBand(
        val targets: List<LiquidMenuTarget>,
        val centerY: Float,
    )

    private data class BandHorizontalEval(
        val centerX: Float,
        val width: Float,
        val height: Float,
        val cornerRadiusPx: Float,
    )

    internal fun buildHorizontalBands(
        targets: Collection<LiquidMenuTarget>,
        safeDensity: Float,
    ): List<HorizontalBand> {
        val enabled = targets.filter { target ->
            val r = target.boundsInContainer
            target.isEnabled &&
                !r.isEmpty &&
                r.left.isFinite() &&
                r.top.isFinite() &&
                r.right.isFinite() &&
                r.bottom.isFinite()
        }
        if (enabled.isEmpty()) return emptyList()

        val sortedByY = enabled.sortedBy { it.boundsInContainer.center.y }
        val bandTolerancePx = BAND_CLUSTER_TOLERANCE_DP * safeDensity
        val bands = ArrayList<HorizontalBand>(sortedByY.size)
        val currentGroup = ArrayList<LiquidMenuTarget>(3)
        var currentSumY = 0f

        for (target in sortedByY) {
            val cy = target.boundsInContainer.center.y
            if (currentGroup.isEmpty()) {
                currentGroup.add(target)
                currentSumY = cy
            } else {
                val avgY = currentSumY / currentGroup.size
                if (abs(cy - avgY) <= bandTolerancePx) {
                    currentGroup.add(target)
                    currentSumY += cy
                } else {
                    bands.add(
                        HorizontalBand(
                            targets = currentGroup.sortedBy { it.boundsInContainer.center.x },
                            centerY = avgY,
                        ),
                    )
                    currentGroup.clear()
                    currentGroup.add(target)
                    currentSumY = cy
                }
            }
        }
        if (currentGroup.isNotEmpty()) {
            bands.add(
                HorizontalBand(
                    targets = currentGroup.sortedBy { it.boundsInContainer.center.x },
                    centerY = currentSumY / currentGroup.size,
                ),
            )
        }
        return bands
    }

    /**
     * Computes Dock-style continuous 2D sliding pill bounds directly under [fingerLocal] across
     * horizontal bands of enabled [targets]:
     * - Vertically across bands, `centerY` tracks `fingerLocal.y` 1:1 with zero detent barrier
     *   across rows and section dividers, applying soft exponential overscroll past outer bands.
     * - Horizontally inside multi-column bands (such as a 3-column quick-action strip), `centerX`
     *   tracks `fingerLocal.x` 1:1 between outer tile centers with soft exponential overscroll.
     * - Between bands of different widths (e.g., quick strip <-> full-width row), `(centerX, width)`
     *   morph via `smoothstep` while `(height, cornerRadiusPx)` interpolate linearly.
     */
    fun computeContinuousDragBounds(
        fingerLocal: Offset,
        targets: Collection<LiquidMenuTarget>,
        density: Float = LiquidMenuTargetRegistry.DEFAULT_DENSITY_PX,
    ): LiquidMenuPillBounds? {
        if (!fingerLocal.x.isFinite() || !fingerLocal.y.isFinite()) return null
        val safeDensity = if (density.isFinite() && density > 0f) density else LiquidMenuTargetRegistry.DEFAULT_DENSITY_PX
        val bands = buildHorizontalBands(targets, safeDensity)
        return computeContinuousDragBoundsFromBands(fingerLocal, bands, safeDensity)
    }

    internal fun computeContinuousDragBoundsFromBands(
        fingerLocal: Offset,
        bands: List<HorizontalBand>,
        safeDensity: Float,
    ): LiquidMenuPillBounds? {
        if (!fingerLocal.x.isFinite() || !fingerLocal.y.isFinite() || bands.isEmpty()) return null

        if (bands.size == 1) {
            val band = bands[0]
            val xEval = evalBandHorizontally(band, fingerLocal.x, safeDensity)
            val dy = fingerLocal.y - band.centerY
            val maxOverY = xEval.height * EDGE_OVERSCROLL_FRACTION
            val refY = (xEval.height * 0.5f).coerceAtLeast(1f)
            val dampedDy = sign(dy) * maxOverY * (1.0 - exp((-abs(dy) / refY).toDouble())).toFloat()
            val centerY = band.centerY + dampedDy
            return LiquidMenuPillBounds(
                left = xEval.centerX - xEval.width * 0.5f,
                top = centerY - xEval.height * 0.5f,
                width = xEval.width,
                height = xEval.height,
                cornerRadiusPx = xEval.cornerRadiusPx.coerceIn(0f, minOf(xEval.width, xEval.height) * 0.5f),
            )
        }

        val firstBand = bands.first()
        val lastBand = bands.last()
        if (fingerLocal.y <= firstBand.centerY) {
            val xEval = evalBandHorizontally(firstBand, fingerLocal.x, safeDensity)
            val over = firstBand.centerY - fingerLocal.y
            val maxOverY = xEval.height * EDGE_OVERSCROLL_FRACTION
            val refY = (xEval.height * 0.5f).coerceAtLeast(1f)
            val damped = maxOverY * (1.0 - exp((-over / refY).toDouble())).toFloat()
            val centerY = firstBand.centerY - damped
            return LiquidMenuPillBounds(
                left = xEval.centerX - xEval.width * 0.5f,
                top = centerY - xEval.height * 0.5f,
                width = xEval.width,
                height = xEval.height,
                cornerRadiusPx = xEval.cornerRadiusPx.coerceIn(0f, minOf(xEval.width, xEval.height) * 0.5f),
            )
        }
        if (fingerLocal.y >= lastBand.centerY) {
            val xEval = evalBandHorizontally(lastBand, fingerLocal.x, safeDensity)
            val over = fingerLocal.y - lastBand.centerY
            val maxOverY = xEval.height * EDGE_OVERSCROLL_FRACTION
            val refY = (xEval.height * 0.5f).coerceAtLeast(1f)
            val damped = maxOverY * (1.0 - exp((-over / refY).toDouble())).toFloat()
            val centerY = lastBand.centerY + damped
            return LiquidMenuPillBounds(
                left = xEval.centerX - xEval.width * 0.5f,
                top = centerY - xEval.height * 0.5f,
                width = xEval.width,
                height = xEval.height,
                cornerRadiusPx = xEval.cornerRadiusPx.coerceIn(0f, minOf(xEval.width, xEval.height) * 0.5f),
            )
        }

        var upper = firstBand
        var lower = lastBand
        for (i in 0 until bands.lastIndex) {
            val b0 = bands[i]
            val b1 = bands[i + 1]
            if (fingerLocal.y <= b1.centerY) {
                upper = b0
                lower = b1
                break
            }
        }
        val spanY = (lower.centerY - upper.centerY).coerceAtLeast(1f)
        val rawT = ((fingerLocal.y - upper.centerY) / spanY).coerceIn(0f, 1f)
        val smoothT = rawT * rawT * (3f - 2f * rawT)
        val uEval = evalBandHorizontally(upper, fingerLocal.x, safeDensity)
        val lEval = evalBandHorizontally(lower, fingerLocal.x, safeDensity)

        val centerX = lerp(uEval.centerX, lEval.centerX, smoothT)
        val centerY = fingerLocal.y
        val width = lerp(uEval.width, lEval.width, smoothT).coerceAtLeast(1f)
        val height = lerp(uEval.height, lEval.height, rawT).coerceAtLeast(1f)
        val cornerRadius = lerp(uEval.cornerRadiusPx, lEval.cornerRadiusPx, rawT)
            .coerceIn(0f, minOf(width, height) * 0.5f)
        return LiquidMenuPillBounds(
            left = centerX - width * 0.5f,
            top = centerY - height * 0.5f,
            width = width,
            height = height,
            cornerRadiusPx = cornerRadius,
        )
    }

    private fun evalBandHorizontally(
        band: HorizontalBand,
        fingerX: Float,
        density: Float,
    ): BandHorizontalEval {
        if (band.targets.size == 1) {
            val t = band.targets[0]
            val r = t.boundsInContainer
            val maxLeadX = minOf(WIDE_ROW_HORIZONTAL_LEAD_DP * density, r.width * 0.04f)
            val normX = ((fingerX - r.center.x) / (r.width * 0.5f).coerceAtLeast(1f)).toDouble()
            val centerX = r.center.x + (maxLeadX * tanh(normX)).toFloat()
            return BandHorizontalEval(
                centerX = centerX,
                width = r.width,
                height = r.height,
                cornerRadiusPx = t.cornerRadiusPx,
            )
        }

        val first = band.targets.first()
        val last = band.targets.last()
        val firstR = first.boundsInContainer
        val lastR = last.boundsInContainer

        if (fingerX <= firstR.center.x) {
            val over = firstR.center.x - fingerX
            val maxOverX = firstR.width * EDGE_OVERSCROLL_FRACTION
            val refX = (firstR.width * 0.5f).coerceAtLeast(1f)
            val damped = maxOverX * (1.0 - exp((-over / refX).toDouble())).toFloat()
            return BandHorizontalEval(
                centerX = firstR.center.x - damped,
                width = firstR.width,
                height = firstR.height,
                cornerRadiusPx = first.cornerRadiusPx,
            )
        }
        if (fingerX >= lastR.center.x) {
            val over = fingerX - lastR.center.x
            val maxOverX = lastR.width * EDGE_OVERSCROLL_FRACTION
            val refX = (lastR.width * 0.5f).coerceAtLeast(1f)
            val damped = maxOverX * (1.0 - exp((-over / refX).toDouble())).toFloat()
            return BandHorizontalEval(
                centerX = lastR.center.x + damped,
                width = lastR.width,
                height = lastR.height,
                cornerRadiusPx = last.cornerRadiusPx,
            )
        }

        var leftT = first
        var rightT = last
        for (i in 0 until band.targets.lastIndex) {
            val t0 = band.targets[i]
            val t1 = band.targets[i + 1]
            if (fingerX <= t1.boundsInContainer.center.x) {
                leftT = t0
                rightT = t1
                break
            }
        }
        val lr = leftT.boundsInContainer
        val rr = rightT.boundsInContainer
        val spanX = (rr.center.x - lr.center.x).coerceAtLeast(1f)
        val frac = ((fingerX - lr.center.x) / spanX).coerceIn(0f, 1f)
        return BandHorizontalEval(
            centerX = fingerX,
            width = lerp(lr.width, rr.width, frac).coerceAtLeast(1f),
            height = lerp(lr.height, rr.height, frac).coerceAtLeast(1f),
            cornerRadiusPx = lerp(leftT.cornerRadiusPx, rightT.cornerRadiusPx, frac),
        )
    }

    /**
     * Computes real-time Dock-style press swell, directional glide stretch, and optical highlight
     * intensity from live pill bounds velocities and press progress.
     */
    fun computeDeformation(
        velocityXPxPerSec: Float,
        velocityYPxPerSec: Float,
        pressProgress: Float,
        density: Float = 1f,
    ): LiquidMenuSlidingLensDeformation {
        val safeDensity = if (density.isFinite() && density > 0f) density else 1f
        val safePress = if (pressProgress.isFinite()) pressProgress.coerceIn(0f, 1.08f) else 0f
        val clampedPress = safePress.coerceIn(0f, 1f)

        val safeVx = if (velocityXPxPerSec.isFinite()) velocityXPxPerSec / safeDensity else 0f
        val safeVy = if (velocityYPxPerSec.isFinite()) velocityYPxPerSec / safeDensity else 0f

        val normX = (1.0 - exp((-abs(safeVx) / VELOCITY_DECAY_DP_PER_SEC).toDouble()))
            .toFloat()
            .coerceIn(0f, 1f)
        val normY = (1.0 - exp((-abs(safeVy) / VELOCITY_DECAY_DP_PER_SEC).toDouble()))
            .toFloat()
            .coerceIn(0f, 1f)
        val peakGlide = max(normX, normY)

        val stretchX = MAX_VELOCITY_STRETCH * normX
        val stretchY = MAX_VELOCITY_STRETCH * normY

        val baseScaleX = 1f + (PRESS_SCALE_X - 1f) * safePress
        val baseScaleY = 1f + (PRESS_SCALE_Y - 1f) * safePress

        val scaleX = (baseScaleX * (1f + stretchX - stretchY * CROSS_AXIS_THINNING))
            .coerceIn(0.94f, 1.10f)
        val scaleY = (baseScaleY * (1f + stretchY - stretchX * CROSS_AXIS_THINNING))
            .coerceIn(0.94f, 1.13f)

        val liquidIntensity = max(clampedPress, peakGlide * 0.85f).coerceIn(0f, 1f)
        val highlightBoost = (clampedPress * 0.78f + peakGlide * 0.22f).coerceIn(0f, 1f)
        val chromaticBoost = (clampedPress * 0.72f + peakGlide * 0.28f).coerceIn(0f, 1f)
        val highlightAngleDeg = (45f + sign(safeVy) * normY * 12f + sign(safeVx) * normX * 8f)
            .coerceIn(22f, 68f)

        return LiquidMenuSlidingLensDeformation(
            scaleX = scaleX,
            scaleY = scaleY,
            liquidIntensity = liquidIntensity,
            highlightBoost = highlightBoost,
            chromaticBoost = chromaticBoost,
            highlightAngleDeg = highlightAngleDeg,
        )
    }

    /**
     * Dock-aligned sliding lens style for Liquid Menu selection pills:
     * - Zero RGB chromatic aberration (matches iOS / bottom dock neutral optical finish).
     * - Reduced refraction height & amount to avoid text distortion inside narrow menu rows.
     * - Soft frosted fill & neutral white specular rim aligned with [LiquidSlidingLensStyle.TabBarDefault].
     */
    val DockAlignedMenuStyle: LiquidSlidingLensStyle = LiquidSlidingLensStyle.ContextMenuDefault.copy(
        restBlurDp = 3.0f,
        activeBlurDp = 1.6f,
        restRefractionHeightDp = 8f,
        activeRefractionHeightDp = 12f,
        restRefractionAmountDp = 12f,
        activeRefractionAmountDp = 22f,
        highlightWidthRestDp = 0.80f,
        highlightWidthActiveDp = 1.35f,
        highlightAlphaRest = 0.34f,
        highlightAlphaActive = 0.62f,
        shadowRadiusRestDp = 5f,
        shadowRadiusActiveDp = 14f,
        shadowAlphaRest = 0.12f,
        shadowAlphaActive = 0.26f,
        innerShadowRadiusRestDp = 2.5f,
        innerShadowRadiusActiveDp = 8f,
        innerShadowAlphaRest = 0.10f,
        innerShadowAlphaActive = 0.28f,
        upperSheenDarkRest = 0.08f,
        upperSheenDarkActive = 0.16f,
        upperSheenLightRest = 0.10f,
        upperSheenLightActive = 0.22f,
        upperSheenHorizontalInsetFraction = 0.05f,
        fingertipCoreDark = 0.12f,
        fingertipCoreLight = 0.18f,
        fingertipMidDark = 0.06f,
        fingertipMidLight = 0.09f,
        fingertipOuterDark = 0.02f,
        fingertipOuterLight = 0.03f,
        fingertipMidColor = Color.White,
        chromaticPrimaryAlpha = 0f,
        chromaticSecondaryAlpha = 0f,
        chromaticMidAlpha = 0f,
        chromaticColorMid = null,
        rimDarkAlphaDark = 0.18f,
        rimDarkAlphaLightRest = 0.08f,
        rimDarkAlphaLightActive = 0.16f,
        rimWhiteTopDarkRest = 0.34f,
        rimWhiteTopDarkActive = 0.62f,
        rimWhiteTopLightRest = 0.44f,
        rimWhiteTopLightActive = 0.66f,
        rimWhiteBottomDarkRest = 0.14f,
        rimWhiteBottomDarkActive = 0.30f,
        rimWhiteBottomLightRest = 0.16f,
        rimWhiteBottomLightActive = 0.32f,
    )

    /**
     * Resolves calibrated Light/Dark glass body and neutral specular rim tokens aligned with the
     * Bottom Dock frosted capsule so menu selections stay legible and free of color cast on pure
     * white pages, OLED black canvases, and colorful album artwork.
     */
    fun resolveTokens(
        isDarkSurface: Boolean,
        pressIntensity: Float,
    ): LiquidMenuSlidingLensTokens {
        val p = if (pressIntensity.isFinite()) pressIntensity.coerceIn(0f, 1f) else 0f
        return if (isDarkSurface) {
            LiquidMenuSlidingLensTokens(
                backdropVeilColor = Color(0xFF1C1D22).copy(alpha = lerp(0.38f, 0.34f, p)),
                bodyTopColor = Color(0xFFF5F6FA).copy(alpha = lerp(0.16f, 0.20f, p)),
                bodyBottomColor = Color(0xFFE4E7EE).copy(alpha = lerp(0.10f, 0.13f, p)),
                fallbackTopColor = Color(0xFFF5F6FA).copy(alpha = lerp(0.22f, 0.27f, p)),
                fallbackBottomColor = Color(0xFFDCDEE6).copy(alpha = lerp(0.13f, 0.17f, p)),
                upperHighlightColor = Color.White.copy(alpha = lerp(0.08f, 0.13f, p)),
                specularRimTopColor = Color.White.copy(alpha = lerp(0.22f, 0.34f, p)),
                specularRimBottomColor = Color.White.copy(alpha = lerp(0.08f, 0.14f, p)),
                outerContactRimColor = Color.Black.copy(alpha = lerp(0.16f, 0.24f, p)),
            )
        } else {
            LiquidMenuSlidingLensTokens(
                backdropVeilColor = Color(0xFFF2F3F7).copy(alpha = lerp(0.46f, 0.42f, p)),
                bodyTopColor = Color(0xFF1C1D22).copy(alpha = lerp(0.15f, 0.20f, p)),
                bodyBottomColor = Color(0xFF16171C).copy(alpha = lerp(0.20f, 0.26f, p)),
                fallbackTopColor = Color(0xFF1C1D22).copy(alpha = lerp(0.18f, 0.24f, p)),
                fallbackBottomColor = Color(0xFF16171C).copy(alpha = lerp(0.24f, 0.29f, p)),
                upperHighlightColor = Color.White.copy(alpha = lerp(0.16f, 0.24f, p)),
                specularRimTopColor = Color.White.copy(alpha = lerp(0.38f, 0.50f, p)),
                specularRimBottomColor = Color.White.copy(alpha = lerp(0.14f, 0.20f, p)),
                outerContactRimColor = Color.Black.copy(alpha = lerp(0.16f, 0.23f, p)),
            )
        }
    }

    /**
     * Converts a live root-space finger coordinate into pill-local coordinates clamped cleanly
     * inside the pill bounds so the fingertip radial light bloom tracks thumb movement smoothly.
     */
    fun resolveLocalFingerOffset(
        dragPositionInRoot: Offset?,
        panelOriginInRoot: Offset,
        pillLeftPx: Float,
        pillTopPx: Float,
        pillWidthPx: Float,
        pillHeightPx: Float,
    ): Offset {
        val safeW = if (pillWidthPx.isFinite()) pillWidthPx.coerceAtLeast(0f) else 0f
        val safeH = if (pillHeightPx.isFinite()) pillHeightPx.coerceAtLeast(0f) else 0f
        if (dragPositionInRoot == null ||
            !dragPositionInRoot.x.isFinite() ||
            !dragPositionInRoot.y.isFinite() ||
            !panelOriginInRoot.x.isFinite() ||
            !panelOriginInRoot.y.isFinite() ||
            !pillLeftPx.isFinite() ||
            !pillTopPx.isFinite()
        ) {
            return Offset(safeW * 0.5f, safeH * 0.5f)
        }
        val localX = (dragPositionInRoot.x - panelOriginInRoot.x - pillLeftPx).coerceIn(0f, safeW)
        val localY = (dragPositionInRoot.y - panelOriginInRoot.y - pillTopPx).coerceIn(0f, safeH)
        return Offset(localX, localY)
    }
}

/**
 * Holds animated geometry and tactile press state for the single unified Dock-style refractive
 * sliding glass lens shared across every row and top quick-action tile in a Liquid Menu.
 *
 * Driven by a single 120Hz analytical [LiquidMenuSpringChannel] loop (zero per-event coroutine
 * cancellation churn, zero recompositions):
 * - Active drag tracks [LiquidMenuSlidingLensMath.computeContinuousDragBounds] with critically
 *   damped [DRAG_TRACK_SPRING] (`zeta = 1.0, response = 0.080s`) so the pill glides 1:1 across
 *   rows, dividers, and quick-action tiles with zero detent resistance.
 * - Tap preview / drag release settles cleanly onto `hoveredTarget.boundsInContainer` via
 *   [SETTLE_SPRING] (`zeta = 0.92, response = 0.16s`).
 * - Initial appearance from outside snaps immediately to target geometry so the lens never flies
 *   in from `(0, 0)`.
 */
@Stable
class LiquidMenuSlidingPillState {
    private val leftChannel = LiquidMenuSpringChannel(
        initialValue = 0f,
        initialSpec = DRAG_TRACK_SPRING,
        valueEpsilon = 0.15f,
        velocityEpsilon = 1f,
    )
    private val topChannel = LiquidMenuSpringChannel(
        initialValue = 0f,
        initialSpec = DRAG_TRACK_SPRING,
        valueEpsilon = 0.15f,
        velocityEpsilon = 1f,
    )
    private val widthChannel = LiquidMenuSpringChannel(
        initialValue = 0f,
        initialSpec = DRAG_TRACK_SPRING,
        valueEpsilon = 0.15f,
        velocityEpsilon = 1f,
    )
    private val heightChannel = LiquidMenuSpringChannel(
        initialValue = 0f,
        initialSpec = DRAG_TRACK_SPRING,
        valueEpsilon = 0.15f,
        velocityEpsilon = 1f,
    )
    private val cornerRadiusChannel = LiquidMenuSpringChannel(
        initialValue = 0f,
        initialSpec = DRAG_TRACK_SPRING,
        valueEpsilon = 0.15f,
        velocityEpsilon = 1f,
    )
    private val alphaChannel = LiquidMenuSpringChannel(
        initialValue = 0f,
        initialSpec = ALPHA_APPEAR_SPRING,
        valueEpsilon = 0.002f,
        velocityEpsilon = 0.01f,
    )
    private val pressChannel = LiquidMenuSpringChannel(
        initialValue = 0f,
        initialSpec = PRESS_IN_SPRING,
        valueEpsilon = 0.002f,
        velocityEpsilon = 0.01f,
    )

    private var _leftPx by mutableFloatStateOf(0f)
    private var _topPx by mutableFloatStateOf(0f)
    private var _widthPx by mutableFloatStateOf(0f)
    private var _heightPx by mutableFloatStateOf(0f)
    private var _cornerRadiusPx by mutableFloatStateOf(0f)
    private var _alpha by mutableFloatStateOf(0f)
    private var _pressProgress by mutableFloatStateOf(0f)
    private var _velocityXPxPerSec by mutableFloatStateOf(0f)
    private var _velocityYPxPerSec by mutableFloatStateOf(0f)

    internal var hasSnappedInitialGeometry: Boolean = false
    internal var wasHoveringLastFrame: Boolean = false
    internal var lastReportedTargetId: String? = null

    val leftPx: Float get() = _leftPx
    val topPx: Float get() = _topPx
    val widthPx: Float get() = _widthPx
    val heightPx: Float get() = _heightPx
    val cornerRadiusPx: Float get() = _cornerRadiusPx
    val alpha: Float get() = _alpha.coerceIn(0f, 1f)
    val pressProgress: Float get() = _pressProgress.coerceIn(0f, 1.15f)
    val velocityXPxPerSec: Float get() = _velocityXPxPerSec
    val velocityYPxPerSec: Float get() = _velocityYPxPerSec

    internal fun isAllSettled(): Boolean =
        leftChannel.isSettled &&
            topChannel.isSettled &&
            widthChannel.isSettled &&
            heightChannel.isSettled &&
            cornerRadiusChannel.isSettled &&
            alphaChannel.isSettled &&
            pressChannel.isSettled

    internal fun updateAndStep(
        hoveredTarget: LiquidMenuTarget?,
        isDragging: Boolean,
        dragPositionInRoot: Offset?,
        registry: LiquidMenuTargetRegistry,
        density: Float,
        dtSeconds: Float,
        timeScale: Float = JellyTimeScale.DEFAULT_TIME_SCALE,
    ) {
        if (hoveredTarget == null) {
            wasHoveringLastFrame = false
            alphaChannel.retarget(0f, ALPHA_FADE_SPRING)
            pressChannel.retarget(0f, PRESS_OUT_SPRING)
        } else {
            val desiredBounds = if (isDragging && dragPositionInRoot != null) {
                val fingerLocal = dragPositionInRoot - registry.panelOriginInRoot
                val safeDensity = if (density.isFinite() && density > 0f) {
                    density
                } else {
                    LiquidMenuTargetRegistry.DEFAULT_DENSITY_PX
                }
                LiquidMenuSlidingLensMath.computeContinuousDragBoundsFromBands(
                    fingerLocal = fingerLocal,
                    bands = registry.obtainHorizontalBands(safeDensity),
                    safeDensity = safeDensity,
                ) ?: hoveredTarget.toPillBounds()
            } else {
                hoveredTarget.toPillBounds()
            }

            val shouldSnap = !hasSnappedInitialGeometry ||
                (!wasHoveringLastFrame && alphaChannel.value <= 0.02f)
            hasSnappedInitialGeometry = true
            wasHoveringLastFrame = true

            if (shouldSnap) {
                leftChannel.snapTo(desiredBounds.left)
                topChannel.snapTo(desiredBounds.top)
                widthChannel.snapTo(desiredBounds.width)
                heightChannel.snapTo(desiredBounds.height)
                cornerRadiusChannel.snapTo(desiredBounds.cornerRadiusPx)
            } else {
                val geomSpec = if (isDragging) DRAG_TRACK_SPRING else SETTLE_SPRING
                leftChannel.retarget(desiredBounds.left, geomSpec)
                topChannel.retarget(desiredBounds.top, geomSpec)
                widthChannel.retarget(desiredBounds.width, geomSpec)
                heightChannel.retarget(desiredBounds.height, geomSpec)
                cornerRadiusChannel.retarget(desiredBounds.cornerRadiusPx, geomSpec)
            }
            alphaChannel.retarget(1f, ALPHA_APPEAR_SPRING)
            pressChannel.retarget(1f, PRESS_IN_SPRING)
        }

        _leftPx = leftChannel.step(dtSeconds, timeScale)
        _topPx = topChannel.step(dtSeconds, timeScale)
        _widthPx = widthChannel.step(dtSeconds, timeScale).coerceAtLeast(0f)
        _heightPx = heightChannel.step(dtSeconds, timeScale).coerceAtLeast(0f)
        _cornerRadiusPx = cornerRadiusChannel.step(dtSeconds, timeScale).coerceAtLeast(0f)
        _alpha = alphaChannel.step(dtSeconds, timeScale).coerceIn(0f, 1f)
        _pressProgress = pressChannel.step(dtSeconds, timeScale).coerceIn(0f, 1.15f)
        _velocityXPxPerSec = leftChannel.velocity + widthChannel.velocity * 0.5f
        _velocityYPxPerSec = topChannel.velocity + heightChannel.velocity * 0.5f
    }

    fun reset() {
        hasSnappedInitialGeometry = false
        wasHoveringLastFrame = false
        lastReportedTargetId = null
    }

    /**
     * Immediately clears geometry flags and snaps pill opacity and press swell to `0f` on menu
     * collapse unmount so reopening after a rapid commit never flashes stale pill state.
     */
    suspend fun snapReset() {
        hasSnappedInitialGeometry = false
        wasHoveringLastFrame = false
        lastReportedTargetId = null
        leftChannel.snapTo(0f)
        topChannel.snapTo(0f)
        widthChannel.snapTo(0f)
        heightChannel.snapTo(0f)
        cornerRadiusChannel.snapTo(0f)
        alphaChannel.snapTo(0f)
        pressChannel.snapTo(0f)
        _leftPx = 0f
        _topPx = 0f
        _widthPx = 0f
        _heightPx = 0f
        _cornerRadiusPx = 0f
        _alpha = 0f
        _pressProgress = 0f
        _velocityXPxPerSec = 0f
        _velocityYPxPerSec = 0f
    }

    companion object {
        /** Critically damped creamy 120Hz Dock-style drag-tracking spring (`zeta = 1.0, response = 80ms`). */
        val DRAG_TRACK_SPRING: LiquidMenuSpringSpec = LiquidMenuSpringSpec(
            dampingRatio = 1.0f,
            responseSeconds = 0.080f,
        )

        /** Clean settle spring when releasing drag or previewing a tap target (`zeta = 0.92, response = 160ms`). */
        val SETTLE_SPRING: LiquidMenuSpringSpec = LiquidMenuSpringSpec(
            dampingRatio = 0.92f,
            responseSeconds = 0.16f,
        )

        /** Crisp appear alpha spring so the pressed glass lens locks onto the finger immediately. */
        val ALPHA_APPEAR_SPRING: LiquidMenuSpringSpec = LiquidMenuSpringSpec(
            dampingRatio = 1.0f,
            responseSeconds = 0.095f,
        )

        /** Smooth critically damped fade-out alpha spring when dragging outside targets. */
        val ALPHA_FADE_SPRING: LiquidMenuSpringSpec = LiquidMenuSpringSpec(
            dampingRatio = 1.0f,
            responseSeconds = 0.24f,
        )

        /** Calm convex press swell spring (`zeta = 0.88, response = 200ms`). */
        val PRESS_IN_SPRING: LiquidMenuSpringSpec = LiquidMenuSpringSpec(
            dampingRatio = 0.88f,
            responseSeconds = 0.20f,
        )

        /** Smooth press release spring (`zeta = 0.92, response = 240ms`). */
        val PRESS_OUT_SPRING: LiquidMenuSpringSpec = LiquidMenuSpringSpec(
            dampingRatio = 0.92f,
            responseSeconds = 0.24f,
        )

        /** High-contrast dark-surface pill fill alpha for compatibility / lightweight path. */
        const val DARK_PILL_ALPHA: Float = 0.28f

        /** High-contrast light-surface pill fill alpha for compatibility / lightweight path. */
        const val LIGHT_PILL_ALPHA: Float = 0.22f
    }
}

private fun LiquidMenuTarget.toPillBounds(): LiquidMenuPillBounds {
    val rect = boundsInContainer
    return LiquidMenuPillBounds(
        left = rect.left,
        top = rect.top,
        width = rect.width,
        height = rect.height,
        cornerRadiusPx = cornerRadiusPx.coerceIn(0f, rect.minDimension * 0.5f),
    )
}

private data class SlidingPillWakeSignature(
    val hoveredTargetId: String?,
    val isDragging: Boolean,
    val dragPositionInRoot: Offset?,
    val targetCount: Int,
)

@Composable
fun rememberLiquidMenuSlidingPillState(): LiquidMenuSlidingPillState =
    remember { LiquidMenuSlidingPillState() }

@Composable
private fun AnimateLiquidMenuSlidingPillState(
    state: LiquidMenuSlidingPillState,
    hoveredTargetId: String?,
    registry: LiquidMenuTargetRegistry,
    isDragging: Boolean = false,
    dragPositionInRootProvider: () -> Offset? = { null },
    onHoveredTargetChanged: (String?) -> Unit,
) {
    val currentTimeScale by rememberUpdatedState(LocalJellyTimeScale.current)
    val currentDensity by rememberUpdatedState(LocalDensity.current.density)
    val currentHoveredTargetId by rememberUpdatedState(hoveredTargetId)
    val currentIsDragging by rememberUpdatedState(isDragging)
    val currentOnHoveredChanged by rememberUpdatedState(onHoveredTargetChanged)
    val currentDragPosProvider by rememberUpdatedState(dragPositionInRootProvider)

    LaunchedEffect(hoveredTargetId) {
        if (state.lastReportedTargetId != hoveredTargetId) {
            state.lastReportedTargetId = hoveredTargetId
            currentOnHoveredChanged(hoveredTargetId)
        }
    }

    // Single 120Hz critically-damped tracking loop; parks via snapshotFlow with zero frame
    // callbacks when settled and wakes immediately on pointer move, hover change, or target layout.
    LaunchedEffect(state, registry) {
        var hasLastSig = false
        var lastTargetId: String? = null
        var lastDragging = false
        var lastDragPosPacked: Long = Offset.Unspecified.packedValue
        var lastTargetCount = -1
        while (true) {
            snapshotFlow {
                val dragging = currentIsDragging
                val targetId = currentHoveredTargetId
                val dragPos = if (dragging) currentDragPosProvider() else null
                val dragPacked = dragPos?.packedValue ?: Offset.Unspecified.packedValue
                val targetCount = registry.targets.size
                val sigChanged = !hasLastSig ||
                    targetId != lastTargetId ||
                    dragging != lastDragging ||
                    dragPacked != lastDragPosPacked ||
                    targetCount != lastTargetCount
                !state.isAllSettled() || sigChanged
            }.first { it }

            var lastFrameNanos = 0L
            while (true) {
                val frameNanos = withFrameNanos { it }
                val dtSeconds = if (lastFrameNanos == 0L) {
                    1f / 120f
                } else {
                    ((frameNanos - lastFrameNanos) / 1_000_000_000f).coerceIn(1f / 240f, 0.05f)
                }
                lastFrameNanos = frameNanos

                val dragging = currentIsDragging
                val targetId = currentHoveredTargetId
                val dragPos = if (dragging) currentDragPosProvider() else null
                val stepDragPacked = dragPos?.packedValue ?: Offset.Unspecified.packedValue
                val stepTargetCount = registry.targets.size
                val hoveredTarget = targetId?.let { registry.get(it) }?.takeIf { it.isEnabled }
                hasLastSig = true
                lastTargetId = targetId
                lastDragging = dragging
                lastDragPosPacked = stepDragPacked
                lastTargetCount = stepTargetCount

                state.updateAndStep(
                    hoveredTarget = hoveredTarget,
                    isDragging = dragging,
                    dragPositionInRoot = dragPos,
                    registry = registry,
                    density = currentDensity,
                    dtSeconds = dtSeconds,
                    timeScale = currentTimeScale,
                )

                if (state.isAllSettled()) {
                    val postDragging = currentIsDragging
                    val postTargetId = currentHoveredTargetId
                    val postDragPacked = (if (postDragging) currentDragPosProvider() else null)?.packedValue
                        ?: Offset.Unspecified.packedValue
                    val postTargetCount = registry.targets.size
                    if (
                        postTargetId == targetId &&
                        postDragging == dragging &&
                        postDragPacked == stepDragPacked &&
                        postTargetCount == stepTargetCount
                    ) {
                        break
                    }
                }
            }
        }
    }
}

/**
 * Renders the Dock-style optical refractive Liquid Glass sliding selection lens behind all menu
 * rows and quick-action tiles inside [LiquidMenuOverlayHost].
 *
 * Layered cleanly as a sibling behind menu content sampling the outer [backdrop] (avoiding
 * recursive RenderNode self-sampling and double-text ghosting):
 * - On API 33+ with live [LiquidBackdrop], delegates optical refraction, directional specular
 *   highlight, elevation shadow, inner glass shadow, fingertip radial bloom, chromatic liquid
 *   meniscus, and dual-contrast rim to `:core:liquidglass`'s [Modifier.liquidSlidingLens] using
 *   [LiquidSlidingLensStyle.ContextMenuDefault].
 * - On API 29-32 or when [backdrop] is unavailable, renders a high-contrast frosted glass gradient
 *   with upper convex reflection and dual-contrast rim for crisp Light and Dark mode legibility.
 * - Reads animated geometry strictly inside layout/draw/graphicsLayer scopes (zero per-frame
 *   Compose recompositions).
 */
@Composable
internal fun LiquidMenuSlidingLensOverlay(
    hoveredTargetId: String?,
    registry: LiquidMenuTargetRegistry,
    isDarkSurface: Boolean,
    backdrop: LiquidBackdrop? = LocalLiquidBackdrop.current,
    pillState: LiquidMenuSlidingPillState = rememberLiquidMenuSlidingPillState(),
    isDragging: Boolean = false,
    dragPositionInRootProvider: () -> Offset? = { null },
    canSampleBackdropProvider: () -> Boolean = { true },
    onHoveredTargetChanged: (String?) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    AnimateLiquidMenuSlidingPillState(
        state = pillState,
        hoveredTargetId = hoveredTargetId,
        registry = registry,
        isDragging = isDragging,
        dragPositionInRootProvider = dragPositionInRootProvider,
        onHoveredTargetChanged = onHoveredTargetChanged,
    )

    val densityPx = LocalDensity.current.density
    val glassTier = LocalLiquidGlassTier.current
    val outlineCache = remember { CachedPillSquircleOutlineHolder() }
    val lensShape = remember(pillState, outlineCache) {
        object : Shape {
            override fun createOutline(
                size: Size,
                layoutDirection: LayoutDirection,
                density: Density,
            ): Outline {
                val maxRadius = size.minDimension * 0.5f
                val r = pillState.cornerRadiusPx
                val safeR = if (r.isFinite()) r.coerceIn(0f, maxRadius) else maxRadius
                return outlineCache.getOrCreate(
                    size = size,
                    cornerRadiusPx = safeR,
                    layoutDirection = layoutDirection,
                    density = density,
                )
            }
        }
    }

    val lensModifier = Modifier.liquidSlidingLens(
        shape = lensShape,
        style = LiquidMenuSlidingLensMath.DockAlignedMenuStyle,
        isDarkSurface = isDarkSurface,
        backdrop = backdrop,
        glassTier = glassTier,
        cornerRadiusPxProvider = {
            val maxRadius = size.minDimension * 0.5f
            val r = pillState.cornerRadiusPx
            if (r.isFinite()) r.coerceIn(0f, maxRadius) else maxRadius
        },
        frameProvider = {
            // Always read Compose state properties first so every Snapshot observer (effects,
            // highlight, shadow, innerShadow, onDrawFront) subscribes cleanly, then hit the 1-slot
            // pure-math memo on repeated evaluations within the same frame.
            val pillAlpha = pillState.alpha
            val vx = pillState.velocityXPxPerSec
            val vy = pillState.velocityYPxPerSec
            val press = pillState.pressProgress
            val left = pillState.leftPx
            val top = pillState.topPx
            val width = pillState.widthPx
            val height = pillState.heightPx
            val dragPos = dragPositionInRootProvider()
            val panelOrigin = registry.panelOriginInRoot
            val canSample = pillAlpha > 0.004f && canSampleBackdropProvider()
            outlineCache.resolveFrameMemo(
                pillAlpha = pillAlpha,
                vx = vx,
                vy = vy,
                press = press,
                densityPx = densityPx,
                left = left,
                top = top,
                width = width,
                height = height,
                dragPos = dragPos,
                panelOrigin = panelOrigin,
                canSample = canSample,
            )
        },
        layerBlock = {
            val pillAlpha = pillState.alpha
            val deformation = outlineCache.resolveDeformationMemo(
                vx = pillState.velocityXPxPerSec,
                vy = pillState.velocityYPxPerSec,
                press = pillState.pressProgress,
                densityPx = densityPx,
            )
            val presenceScale = lerp(0.96f, 1f, pillAlpha)
            val safeLeft = if (pillState.leftPx.isFinite()) pillState.leftPx else 0f
            val safeTop = if (pillState.topPx.isFinite()) pillState.topPx else 0f
            translationX = safeLeft
            translationY = safeTop
            scaleX = deformation.scaleX * presenceScale
            scaleY = deformation.scaleY * presenceScale
            alpha = pillAlpha
            clip = false
        },
        onDrawSurface = { frame ->
            val tokens = LiquidMenuSlidingLensMath.resolveTokens(
                isDarkSurface = isDarkSurface,
                pressIntensity = frame.liquidIntensity,
            )
            val cornerPx = pillState.cornerRadiusPx.let {
                if (it.isFinite()) it.coerceIn(0f, size.minDimension * 0.5f) else size.minDimension * 0.5f
            }
            val outline = outlineCache.getOrCreate(
                size = size,
                cornerRadiusPx = cornerPx,
                layoutDirection = layoutDirection,
                density = this,
            )
            drawCalibratedGlassPillBody(
                outline = outline,
                tokens = tokens,
                isLiveBackdrop = true,
                cache = outlineCache,
            )
        },
        onDrawFallbackSurface = { frame ->
            val tokens = LiquidMenuSlidingLensMath.resolveTokens(
                isDarkSurface = isDarkSurface,
                pressIntensity = frame.liquidIntensity,
            )
            val cornerPx = pillState.cornerRadiusPx.let {
                if (it.isFinite()) it.coerceIn(0f, size.minDimension * 0.5f) else size.minDimension * 0.5f
            }
            val outline = outlineCache.getOrCreate(
                size = size,
                cornerRadiusPx = cornerPx,
                layoutDirection = layoutDirection,
                density = this,
            )
            drawCalibratedGlassPillBody(
                outline = outline,
                tokens = tokens,
                isLiveBackdrop = false,
                cache = outlineCache,
            )
        },
    )

    // Dock-style pure GPU translation: left/top are never read in layout/measure so sliding across
    // uniform menu rows runs at 120Hz with zero re-measure and zero re-layout passes.
    Layout(
        modifier = modifier,
        content = {
            Box(modifier = lensModifier)
        },
    ) { measurables, constraints ->
        val rawW = pillState.widthPx
        val rawH = pillState.heightPx
        val w = if (rawW.isFinite()) rawW.roundToInt().coerceAtLeast(0) else 0
        val h = if (rawH.isFinite()) rawH.roundToInt().coerceAtLeast(0) else 0
        val shouldRender = w >= 4 && h >= 4
        val placeable = measurables[0].measure(
            if (shouldRender) Constraints.fixed(w, h) else Constraints.fixed(0, 0),
        )
        val layoutW = if (constraints.hasBoundedWidth) constraints.maxWidth else 0
        val layoutH = if (constraints.hasBoundedHeight) constraints.maxHeight else 0
        layout(layoutW, layoutH) {
            if (shouldRender) {
                placeable.placeRelative(0, 0)
            }
        }
    }
}

private class CachedPillSquircleOutlineHolder {
    private var lastWidthKey: Int = Int.MIN_VALUE
    private var lastHeightKey: Int = Int.MIN_VALUE
    private var lastRadiusKey: Int = Int.MIN_VALUE
    private var lastLayoutDirection: LayoutDirection? = null
    private var lastDensity: Float = Float.NaN
    private var cachedOutline: Outline? = null

    fun getOrCreate(
        size: Size,
        cornerRadiusPx: Float,
        layoutDirection: LayoutDirection,
        density: Density,
    ): Outline {
        val safeW = if (size.width.isFinite()) size.width.coerceAtLeast(1f) else 1f
        val safeH = if (size.height.isFinite()) size.height.coerceAtLeast(1f) else 1f
        val maxR = minOf(safeW, safeH) * 0.5f
        val safeR = if (cornerRadiusPx.isFinite()) cornerRadiusPx.coerceIn(0f, maxR) else maxR
        val wKey = safeW.roundToInt()
        val hKey = safeH.roundToInt()
        val rKey = (safeR * 2f).roundToInt()
        val currentDensity = density.density
        val existing = cachedOutline
        if (existing != null &&
            wKey == lastWidthKey &&
            hKey == lastHeightKey &&
            rKey == lastRadiusKey &&
            layoutDirection == lastLayoutDirection &&
            currentDensity == lastDensity
        ) {
            return existing
        }
        val snappedRadius = rKey * 0.5f
        val created = ContinuousRoundedRectangle(snappedRadius)
            .createOutline(Size(safeW, safeH), layoutDirection, density)
        lastWidthKey = wKey
        lastHeightKey = hKey
        lastRadiusKey = rKey
        lastLayoutDirection = layoutDirection
        lastDensity = currentDensity
        cachedOutline = created
        return created
    }

    private var deformValid: Boolean = false
    private var lastVxBits: Int = 0
    private var lastVyBits: Int = 0
    private var lastPressBits: Int = 0
    private var lastDeformDensityBits: Int = 0
    private var cachedDeformation: LiquidMenuSlidingLensDeformation? = null

    fun resolveDeformationMemo(
        vx: Float,
        vy: Float,
        press: Float,
        densityPx: Float,
    ): LiquidMenuSlidingLensDeformation {
        val vxBits = vx.toRawBits()
        val vyBits = vy.toRawBits()
        val pBits = press.toRawBits()
        val dBits = densityPx.toRawBits()
        val prev = cachedDeformation
        if (
            deformValid &&
            prev != null &&
            vxBits == lastVxBits &&
            vyBits == lastVyBits &&
            pBits == lastPressBits &&
            dBits == lastDeformDensityBits
        ) {
            return prev
        }
        return LiquidMenuSlidingLensMath.computeDeformation(
            velocityXPxPerSec = vx,
            velocityYPxPerSec = vy,
            pressProgress = press,
            density = densityPx,
        ).also {
            deformValid = true
            lastVxBits = vxBits
            lastVyBits = vyBits
            lastPressBits = pBits
            lastDeformDensityBits = dBits
            cachedDeformation = it
        }
    }

    private var frameValid: Boolean = false
    private var lastFrameAlphaBits: Int = 0
    private var lastFrameVxBits: Int = 0
    private var lastFrameVyBits: Int = 0
    private var lastFramePressBits: Int = 0
    private var lastFrameDensityBits: Int = 0
    private var lastFrameLeftBits: Int = 0
    private var lastFrameTopBits: Int = 0
    private var lastFrameWidthBits: Int = 0
    private var lastFrameHeightBits: Int = 0
    private var lastFrameDragPacked: Long = Offset.Unspecified.packedValue
    private var lastFrameOriginPacked: Long = 0L
    private var lastFrameCanSample: Boolean = false
    private var cachedFrame: LiquidSlidingLensFrame? = null

    fun resolveFrameMemo(
        pillAlpha: Float,
        vx: Float,
        vy: Float,
        press: Float,
        densityPx: Float,
        left: Float,
        top: Float,
        width: Float,
        height: Float,
        dragPos: Offset?,
        panelOrigin: Offset,
        canSample: Boolean,
    ): LiquidSlidingLensFrame {
        val aBits = pillAlpha.toRawBits()
        val vxBits = vx.toRawBits()
        val vyBits = vy.toRawBits()
        val pBits = press.toRawBits()
        val dBits = densityPx.toRawBits()
        val lBits = left.toRawBits()
        val tBits = top.toRawBits()
        val wBits = width.toRawBits()
        val hBits = height.toRawBits()
        val dragPacked = dragPos?.packedValue ?: Offset.Unspecified.packedValue
        val originPacked = panelOrigin.packedValue
        val prev = cachedFrame
        if (
            frameValid &&
            prev != null &&
            aBits == lastFrameAlphaBits &&
            vxBits == lastFrameVxBits &&
            vyBits == lastFrameVyBits &&
            pBits == lastFramePressBits &&
            dBits == lastFrameDensityBits &&
            lBits == lastFrameLeftBits &&
            tBits == lastFrameTopBits &&
            wBits == lastFrameWidthBits &&
            hBits == lastFrameHeightBits &&
            dragPacked == lastFrameDragPacked &&
            originPacked == lastFrameOriginPacked &&
            canSample == lastFrameCanSample
        ) {
            return prev
        }
        val deformation = resolveDeformationMemo(vx, vy, press, densityPx)
        val finger = LiquidMenuSlidingLensMath.resolveLocalFingerOffset(
            dragPositionInRoot = dragPos,
            panelOriginInRoot = panelOrigin,
            pillLeftPx = left,
            pillTopPx = top,
            pillWidthPx = width,
            pillHeightPx = height,
        )
        return LiquidSlidingLensFrame(
            liquidIntensity = (deformation.liquidIntensity * pillAlpha).coerceIn(0f, 1f),
            highlightBoost = (deformation.highlightBoost * pillAlpha).coerceIn(0f, 1f),
            chromaticBoost = 0f,
            highlightAngleDeg = deformation.highlightAngleDeg,
            localFingerX = finger.x,
            localFingerY = finger.y,
            canSampleBackdrop = canSample,
        ).also {
            frameValid = true
            lastFrameAlphaBits = aBits
            lastFrameVxBits = vxBits
            lastFrameVyBits = vyBits
            lastFramePressBits = pBits
            lastFrameDensityBits = dBits
            lastFrameLeftBits = lBits
            lastFrameTopBits = tBits
            lastFrameWidthBits = wBits
            lastFrameHeightBits = hBits
            lastFrameDragPacked = dragPacked
            lastFrameOriginPacked = originPacked
            lastFrameCanSample = canSample
            cachedFrame = it
        }
    }

    private var lastBodyTop: Color = Color.Unspecified
    private var lastBodyBottom: Color = Color.Unspecified
    private var cachedBodyBrush: Brush? = null

    private var lastUpperColor: Color = Color.Unspecified
    private var lastUpperEndYBits: Int = 0
    private var cachedUpperBrush: Brush? = null

    private var lastRimTop: Color = Color.Unspecified
    private var lastRimBottom: Color = Color.Unspecified
    private var cachedRimBrush: Brush? = null

    fun bodyBrushFor(topColor: Color, bottomColor: Color): Brush {
        val prev = cachedBodyBrush
        if (prev != null && topColor == lastBodyTop && bottomColor == lastBodyBottom) {
            return prev
        }
        return Brush.verticalGradient(colors = listOf(topColor, bottomColor)).also {
            lastBodyTop = topColor
            lastBodyBottom = bottomColor
            cachedBodyBrush = it
        }
    }

    fun upperBrushFor(upperColor: Color, endY: Float): Brush {
        val yBits = endY.toRawBits()
        val prev = cachedUpperBrush
        if (prev != null && upperColor == lastUpperColor && yBits == lastUpperEndYBits) {
            return prev
        }
        return Brush.verticalGradient(
            colors = listOf(upperColor, Color.Transparent),
            startY = 0f,
            endY = endY,
        ).also {
            lastUpperColor = upperColor
            lastUpperEndYBits = yBits
            cachedUpperBrush = it
        }
    }

    fun rimBrushFor(topColor: Color, bottomColor: Color): Brush {
        val prev = cachedRimBrush
        if (prev != null && topColor == lastRimTop && bottomColor == lastRimBottom) {
            return prev
        }
        return Brush.verticalGradient(colors = listOf(topColor, bottomColor)).also {
            lastRimTop = topColor
            lastRimBottom = bottomColor
            cachedRimBrush = it
        }
    }
}

private fun DrawScope.drawCalibratedGlassPillBody(
    outline: Outline,
    tokens: LiquidMenuSlidingLensTokens,
    isLiveBackdrop: Boolean,
    cache: CachedPillSquircleOutlineHolder? = null,
) {
    if (size.width <= 1f || size.height <= 1f) return

    if (isLiveBackdrop) {
        drawOutline(
            outline = outline,
            color = tokens.backdropVeilColor,
        )
        drawOutline(
            outline = outline,
            brush = cache?.bodyBrushFor(tokens.bodyTopColor, tokens.bodyBottomColor)
                ?: Brush.verticalGradient(colors = listOf(tokens.bodyTopColor, tokens.bodyBottomColor)),
        )
    } else {
        drawOutline(
            outline = outline,
            brush = cache?.bodyBrushFor(tokens.fallbackTopColor, tokens.fallbackBottomColor)
                ?: Brush.verticalGradient(colors = listOf(tokens.fallbackTopColor, tokens.fallbackBottomColor)),
        )
    }

    // Upper convex glass specular reflection band
    val upperEndY = size.height * 0.48f
    drawOutline(
        outline = outline,
        brush = cache?.upperBrushFor(tokens.upperHighlightColor, upperEndY)
            ?: Brush.verticalGradient(
                colors = listOf(tokens.upperHighlightColor, Color.Transparent),
                startY = 0f,
                endY = upperEndY,
            ),
    )

    // Crisp dual-contrast optical rim (outer contact hairline + neutral top-lit glass bevel)
    drawOutline(
        outline = outline,
        color = tokens.outerContactRimColor,
        style = Stroke(width = 0.85.dp.toPx()),
    )
    drawOutline(
        outline = outline,
        brush = cache?.rimBrushFor(tokens.specularRimTopColor, tokens.specularRimBottomColor)
            ?: Brush.verticalGradient(
                colors = listOf(tokens.specularRimTopColor, tokens.specularRimBottomColor),
            ),
        style = Stroke(width = 1.0.dp.toPx()),
    )
}

/**
 * Compatibility modifier drawing a high-contrast translucent sliding highlight pill with specular
 * bevel behind menu items. Prefer [LiquidMenuOverlayHost] (which mounts the full optical
 * refractive [LiquidMenuSlidingLensOverlay] backed by `:core:liquidglass`).
 */
fun Modifier.liquidMenuSlidingPill(
    hoveredTargetId: String?,
    registry: LiquidMenuTargetRegistry,
    isDarkSurface: Boolean? = null,
    pillState: LiquidMenuSlidingPillState? = null,
    onHoveredTargetChanged: (String?) -> Unit = {},
): Modifier = composed {
    val state = pillState ?: rememberLiquidMenuSlidingPillState()
    val resolvedDark = isDarkSurface ?: LocalLiquidGlassEnvironment.current.isDark
    val outlineCache = remember { CachedPillSquircleOutlineHolder() }

    AnimateLiquidMenuSlidingPillState(
        state = state,
        hoveredTargetId = hoveredTargetId,
        registry = registry,
        onHoveredTargetChanged = onHoveredTargetChanged,
    )

    this.drawWithCache {
        onDrawBehind {
            val alpha = state.alpha
            val w = state.widthPx
            val h = state.heightPx
            if (alpha <= 0.004f || w <= 1f || h <= 1f) return@onDrawBehind

            val pillSize = Size(w, h)
            val radius = state.cornerRadiusPx.coerceIn(0f, minOf(w, h) * 0.5f)
            val outline = outlineCache.getOrCreate(
                size = pillSize,
                cornerRadiusPx = radius,
                layoutDirection = layoutDirection,
                density = this,
            )
            val tokens = LiquidMenuSlidingLensMath.resolveTokens(
                isDarkSurface = resolvedDark,
                pressIntensity = state.pressProgress.coerceIn(0f, 1f),
            )

            translate(left = state.leftPx, top = state.topPx) {
                drawOutline(
                    outline = outline,
                    brush = Brush.verticalGradient(
                        colors = listOf(
                            tokens.fallbackTopColor.copy(alpha = tokens.fallbackTopColor.alpha * alpha),
                            tokens.fallbackBottomColor.copy(alpha = tokens.fallbackBottomColor.alpha * alpha),
                        ),
                        startY = 0f,
                        endY = h,
                    ),
                )
                drawOutline(
                    outline = outline,
                    brush = Brush.verticalGradient(
                        colors = listOf(
                            tokens.specularRimTopColor.copy(alpha = tokens.specularRimTopColor.alpha * alpha),
                            tokens.specularRimBottomColor.copy(alpha = tokens.specularRimBottomColor.alpha * alpha),
                        ),
                        startY = 0f,
                        endY = h,
                    ),
                    style = Stroke(width = 1.dp.toPx()),
                )
            }
        }
    }
}
