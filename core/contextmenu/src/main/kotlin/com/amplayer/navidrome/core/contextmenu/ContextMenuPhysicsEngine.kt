package com.amplayer.navidrome.core.contextmenu

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.runtime.Immutable
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.util.lerp
import com.amplayer.navidrome.core.designsystem.motion.AmJellyPhysics
import com.amplayer.navidrome.core.designsystem.theme.AmMotionConfig
import com.amplayer.navidrome.core.jelly.JellyTimeScale
import com.amplayer.navidrome.core.liquidglass.optics.quantizeBlurRadiusPx
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sign
import kotlin.math.tanh

/**
 * Pure Kotlin math for [AmContextMenuHost]'s single-pass GPU blur quantization, anchored viewport
 * placement, and staged variable-speed open/close curves. Zero Android/Compose layout coupling so
 * every transition invariant is verified deterministically on the JVM.
 */
@Immutable
object AmContextMenuMotionMath {
    const val OPEN_DURATION_MS: Int = 400
    const val CLOSE_DURATION_MS: Int = 250
    const val BLUR_QUANTIZATION_STEP_PX: Float = 2f

    const val PREVIEW_STAGE_START: Float = 0.00f
    const val PREVIEW_STAGE_END: Float = 0.85f
    const val QUICK_ROW_STAGE_START: Float = 0.08f
    const val QUICK_ROW_STAGE_END: Float = 0.94f
    const val ACTION_LIST_STAGE_START: Float = 0.14f
    const val ACTION_LIST_STAGE_END: Float = 1.00f

    val OpenEasing: CubicBezierEasing = CubicBezierEasing(0.16f, 1.0f, 0.30f, 1.0f)
    val CloseEasing: CubicBezierEasing = CubicBezierEasing(0.32f, 0.0f, 0.24f, 1.0f)

    fun openDurationMs(slowMotionFactor: Float): Int = JellyTimeScale.scaleDurationMs(
        baseDurationMs = OPEN_DURATION_MS,
        timeScale = JellyTimeScale.clampTimeScale(
            timeScale = slowMotionFactor,
            minScale = AmMotionConfig.MIN_SLOW_MOTION_FACTOR,
            maxScale = AmMotionConfig.MAX_SLOW_MOTION_FACTOR,
        ),
        minMs = 140,
        maxMs = 2200,
    )

    fun closeDurationMs(slowMotionFactor: Float): Int = JellyTimeScale.scaleDurationMs(
        baseDurationMs = CLOSE_DURATION_MS,
        timeScale = JellyTimeScale.clampTimeScale(
            timeScale = slowMotionFactor,
            minScale = AmMotionConfig.MIN_SLOW_MOTION_FACTOR,
            maxScale = AmMotionConfig.MAX_SLOW_MOTION_FACTOR,
        ),
        minMs = 90,
        maxMs = 1400,
    )

    /**
     * Quantizes hardware blur radius into discrete pixel steps so [AmContextMenuHost] reuses a tiny
     * cached set of `RenderEffect` objects instead of allocating per frame, and clears immediately
     * when `progress <= 0.005f`.
     */
    fun quantizeBlurPx(
        progress: Float,
        maxBlurPx: Float,
        stepPx: Float = BLUR_QUANTIZATION_STEP_PX,
    ): Float = quantizeBlurRadiusPx(
        fraction = progress,
        maxBlurPx = maxBlurPx,
        stepPx = if (stepPx.isFinite()) stepPx.coerceAtLeast(1f) else BLUR_QUANTIZATION_STEP_PX,
        clearThreshold = AM_CONTEXT_MENU_BLUR_CLEAR_THRESHOLD,
    )

    /** Maps master progress `p` into a clamped `[0f, 1f]` staggered window `[start, end]`. */
    fun stageProgress(progress: Float, start: Float, end: Float): Float {
        if (!progress.isFinite()) return 0f
        val span = (end - start)
        if (span <= 1e-5f) return if (progress >= start) 1f else 0f
        return ((progress - start) / span).coerceIn(0f, 1f)
    }

    /**
     * Resolves whether an anchored context menu should flip upward above the anchor item.
     */
    fun shouldFlipUpward(
        anchorCenterY: Float,
        viewportHeight: Float,
    ): Boolean {
        if (!anchorCenterY.isFinite() || !viewportHeight.isFinite() || viewportHeight <= 0f) {
            return false
        }
        return (anchorCenterY / viewportHeight) > 0.56f
    }

    /**
     * Computes clamped `(offsetX, offsetY)` and matching `TransformOrigin` fractions so an
     * anchored glass context menu sits as close as possible to [anchorRect] within the safe
     * viewport `[0..viewportWidth, 0..viewportHeight]` and expands directly out of the anchor.
     */
    fun computeAnchoredPlacement(
        anchorRect: Rect,
        menuWidth: Int,
        menuHeight: Int,
        viewportWidth: Int,
        viewportHeight: Int,
        flipUpward: Boolean,
    ): AmAnchoredMenuPlacement {
        val safeW = viewportWidth.coerceAtLeast(0)
        val safeH = viewportHeight.coerceAtLeast(0)
        val safeMenuW = menuWidth.coerceAtLeast(0)
        val safeMenuH = menuHeight.coerceAtLeast(0)

        val maxOffsetX = (safeW - safeMenuW).coerceAtLeast(0)
        val maxOffsetY = (safeH - safeMenuH).coerceAtLeast(0)

        val rawAnchorCenterX = if (anchorRect.left.isFinite() && anchorRect.right.isFinite()) {
            (anchorRect.left + anchorRect.right) * 0.5f
        } else {
            safeW * 0.5f
        }
        val rawAnchorCenterY = if (anchorRect.top.isFinite() && anchorRect.bottom.isFinite()) {
            (anchorRect.top + anchorRect.bottom) * 0.5f
        } else {
            safeH * 0.5f
        }

        val targetX = rawAnchorCenterX - safeMenuW * 0.5f
        val clampedX = targetX.roundToInt().coerceIn(0, maxOffsetX)

        val targetY = if (flipUpward) {
            val anchorBottom = if (anchorRect.bottom.isFinite()) anchorRect.bottom else rawAnchorCenterY
            anchorBottom - safeMenuH
        } else {
            val anchorTop = if (anchorRect.top.isFinite()) anchorRect.top else rawAnchorCenterY
            anchorTop
        }
        val clampedY = targetY.roundToInt().coerceIn(0, maxOffsetY)

        val pivotX = if (safeMenuW > 0) {
            ((rawAnchorCenterX - clampedX) / safeMenuW.toFloat()).coerceIn(0.08f, 0.92f)
        } else {
            0.5f
        }
        val pivotY = if (safeMenuH > 0) {
            ((rawAnchorCenterY - clampedY) / safeMenuH.toFloat()).coerceIn(0.05f, 0.95f)
        } else {
            if (flipUpward) 1f else 0f
        }

        return AmAnchoredMenuPlacement(
            offsetX = clampedX,
            offsetY = clampedY,
            flipUpward = flipUpward,
            transformOriginX = pivotX,
            transformOriginY = pivotY,
        )
    }
}

/**
 * Pure Kotlin 120Hz physics & layout engine for the unified Liquid Glass context menu:
 * - Uniform & variable-height grouped row layout metrics and forgiving hit-testing.
 * - Continuous vertical glass lens tracking with smooth height morphing and rubber-band overscroll.
 * - Exaggerated Dock-style refractive lens deformation & chromatic highlight boost.
 * - Coupled whole-card + per-row underlying UI jelly physics following the sliding glass block.
 */
@Immutable
object AmContextMenuSliderMath {
    const val MENU_WIDTH_DP: Float = AM_CONTEXT_MENU_WIDTH_DP
    const val CARD_CORNER_RADIUS_DP: Float = AM_CONTEXT_MENU_CORNER_RADIUS_DP
    const val LENS_CORNER_RADIUS_DP: Float = AM_CONTEXT_MENU_QUICK_TILE_CORNER_RADIUS_DP
    const val CONTAINER_PADDING_DP: Float = 8f
    const val OPTION_HEIGHT_DP: Float = AM_CONTEXT_MENU_SINGLE_ROW_HEIGHT_DP
    const val SUBTITLE_OPTION_HEIGHT_DP: Float = AM_CONTEXT_MENU_TWO_LINE_ROW_HEIGHT_DP
    const val DIVIDER_BAND_HEIGHT_DP: Float = 11f
    const val OPTION_SPACING_DP: Float = 0f
    const val HORIZONTAL_CANCEL_MARGIN_DP: Float = 56f
    const val VERTICAL_CANCEL_MARGIN_DP: Float = 44f

    const val LENS_PRESS_SCALE_X: Float = 1.055f
    const val LENS_PRESS_SCALE_Y: Float = 1.16f
    const val LENS_MAX_STRETCH_Y: Float = 0.16f
    const val LENS_CROSS_AXIS_THINNING: Float = 0.36f

    const val CARD_PRESS_SWELL: Float = 0.026f
    const val CARD_MAX_STRETCH_Y: Float = 0.048f
    const val CARD_MAX_ROTATION_X_DEG: Float = 3.2f
    const val CARD_MAX_ROTATION_Y_DEG: Float = 2.2f

    /**
     * Computes exact vertical positions and heights for variable-height rows separated by
     * inset section dividers whenever consecutive items have different `groupId` values.
     */
    fun computeRowLayoutMetrics(
        hasSubtitle: List<Boolean>,
        groupIds: List<Int>,
        singleLineHeightPx: Float,
        twoLineHeightPx: Float,
        dividerBandHeightPx: Float,
        topBottomPaddingPx: Float,
    ): AmContextMenuRowMetrics {
        val count = hasSubtitle.size
        if (count == 0) {
            return AmContextMenuRowMetrics(
                rowTopsPx = FloatArray(0),
                rowHeightsPx = FloatArray(0),
                dividerBeforeIndex = BooleanArray(0),
                dividerCenterYsPx = FloatArray(0),
                totalHeightPx = (topBottomPaddingPx.coerceAtLeast(0f) * 2f),
                topBottomPaddingPx = topBottomPaddingPx.coerceAtLeast(0f),
            )
        }
        val safePad = if (topBottomPaddingPx.isFinite()) topBottomPaddingPx.coerceAtLeast(0f) else 0f
        val safeSingle = if (singleLineHeightPx.isFinite()) singleLineHeightPx.coerceAtLeast(1f) else 1f
        val safeTwo = if (twoLineHeightPx.isFinite()) twoLineHeightPx.coerceAtLeast(safeSingle) else safeSingle
        val safeDivider = if (dividerBandHeightPx.isFinite()) dividerBandHeightPx.coerceAtLeast(0f) else 0f

        val tops = FloatArray(count)
        val heights = FloatArray(count)
        val divFlags = BooleanArray(count)
        val divCenters = ArrayList<Float>(count)

        var cursorY = safePad
        for (i in 0 until count) {
            val prevGroup = if (i > 0 && i - 1 < groupIds.size) groupIds[i - 1] else 0
            val currGroup = if (i < groupIds.size) groupIds[i] else prevGroup
            if (i > 0 && currGroup != prevGroup) {
                divFlags[i] = true
                divCenters.add(cursorY + safeDivider * 0.5f)
                cursorY += safeDivider
            }
            val rowH = if (hasSubtitle[i]) safeTwo else safeSingle
            tops[i] = cursorY
            heights[i] = rowH
            cursorY += rowH
        }
        val totalHeight = cursorY + safePad
        return AmContextMenuRowMetrics(
            rowTopsPx = tops,
            rowHeightsPx = heights,
            dividerBeforeIndex = divFlags,
            dividerCenterYsPx = divCenters.toFloatArray(),
            totalHeightPx = totalHeight,
            topBottomPaddingPx = safePad,
        )
    }

    /**
     * Hit-tests pointer `(localX, localY)` against variable-height grouped [layout], honoring
     * generous horizontal and vertical cancel margins. Returns `-1` when outside cancel margins.
     */
    fun resolveHoveredIndexForLayout(
        localX: Float,
        localY: Float,
        containerWidthPx: Float,
        layout: AmContextMenuRowMetrics,
        horizontalCancelMarginPx: Float,
        verticalCancelMarginPx: Float,
    ): Int {
        if (layout.rowCount <= 0 || !localX.isFinite() || !localY.isFinite()) return -1
        if (!containerWidthPx.isFinite() || containerWidthPx <= 0f) return -1

        val safeMarginX = if (horizontalCancelMarginPx.isFinite()) horizontalCancelMarginPx.coerceAtLeast(0f) else 0f
        val safeMarginY = if (verticalCancelMarginPx.isFinite()) verticalCancelMarginPx.coerceAtLeast(0f) else 0f

        if (localX < -safeMarginX || localX > containerWidthPx + safeMarginX) return -1
        if (localY < -safeMarginY || localY > layout.totalHeightPx + safeMarginY) return -1

        var bestIndex = 0
        var bestDist = Float.MAX_VALUE
        for (i in 0 until layout.rowCount) {
            val top = layout.rowTopsPx[i]
            val bottom = top + layout.rowHeightsPx[i]
            if (localY in top..bottom) return i
            val center = top + layout.rowHeightsPx[i] * 0.5f
            val dist = abs(localY - center)
            if (dist < bestDist) {
                bestDist = dist
                bestIndex = i
            }
        }
        return bestIndex
    }

    /**
     * Computes continuous vertical center, top, height (smoothly morphed across mixed single/two-line
     * rows), and bounded rubber-band overscroll for the floating glass lens block.
     */
    fun computeSliderGeometryForLayout(
        localY: Float,
        layout: AmContextMenuRowMetrics,
    ): AmContextMenuSliderGeometry {
        if (layout.rowCount <= 0 || !localY.isFinite()) {
            return AmContextMenuSliderGeometry(0f, 0f, 0f, 0f)
        }
        if (layout.rowCount == 1) {
            val top = layout.rowTopsPx[0]
            val h = layout.rowHeightsPx[0]
            val center0 = top + h * 0.5f
            val maxOver = h * 0.30f
            val rawDiff = localY - center0
            val over = if (abs(rawDiff) <= 0.5f) {
                0f
            } else {
                sign(rawDiff) * AmJellyPhysics.rubberBand(abs(rawDiff), maxOver, resistance = 2.0f)
            }
            val c = center0 + over
            return AmContextMenuSliderGeometry(
                topYPx = c - h * 0.5f,
                heightPx = h,
                centerYPx = c,
                overscrollPx = over,
            )
        }

        val firstCenter = layout.rowCenterY(0)
        val lastIndex = layout.rowCount - 1
        val lastCenter = layout.rowCenterY(lastIndex)
        val firstH = layout.rowHeightsPx[0]
        val lastH = layout.rowHeightsPx[lastIndex]

        if (localY < firstCenter) {
            val excess = firstCenter - localY
            val maxOver = firstH * 0.32f
            val damped = AmJellyPhysics.rubberBand(excess, maxOver, resistance = 1.9f)
            val center = firstCenter - damped
            return AmContextMenuSliderGeometry(
                topYPx = center - firstH * 0.5f,
                heightPx = firstH,
                centerYPx = center,
                overscrollPx = -damped,
            )
        }
        if (localY > lastCenter) {
            val excess = localY - lastCenter
            val maxOver = lastH * 0.32f
            val damped = AmJellyPhysics.rubberBand(excess, maxOver, resistance = 1.9f)
            val center = lastCenter + damped
            return AmContextMenuSliderGeometry(
                topYPx = center - lastH * 0.5f,
                heightPx = lastH,
                centerYPx = center,
                overscrollPx = damped,
            )
        }

        // Interpolate height smoothly between adjacent row centers
        var interpH = firstH
        for (i in 0 until lastIndex) {
            val c0 = layout.rowCenterY(i)
            val c1 = layout.rowCenterY(i + 1)
            if (localY in c0..c1) {
                val span = (c1 - c0).coerceAtLeast(1f)
                val t = ((localY - c0) / span).coerceIn(0f, 1f)
                interpH = lerp(layout.rowHeightsPx[i], layout.rowHeightsPx[i + 1], t)
                break
            }
        }
        return AmContextMenuSliderGeometry(
            topYPx = localY - interpH * 0.5f,
            heightPx = interpH,
            centerYPx = localY,
            overscrollPx = 0f,
        )
    }

    /**
     * Computes exaggerated Dock-bar-grade Liquid Glass lens deformation combining press swell,
     * instantaneous vertical slide speed, and spring-coupled jelly lag displacement.
     */
    fun computeDockStyleLensDeformation(
        velocityPxPerSec: Float,
        lagDeltaPx: Float,
        pressFraction: Float,
        dragDeltaXPx: Float = 0f,
        reducedMotion: Boolean = false,
    ): AmContextMenuLensDeformation {
        val safePress = if (pressFraction.isFinite()) pressFraction.coerceIn(0f, 1.20f) else 0f
        val safeVel = if (velocityPxPerSec.isFinite()) velocityPxPerSec else 0f
        val safeLag = if (lagDeltaPx.isFinite()) lagDeltaPx else 0f
        val safeDx = if (dragDeltaXPx.isFinite()) dragDeltaXPx else 0f
        val motionScale = if (reducedMotion) 0.30f else 1f

        val speedFactor = (1.0 - exp((-abs(safeVel) / 1450.0))).toFloat().coerceIn(0f, 1f)
        val lagFactor = tanh((abs(safeLag) / 56.0)).toFloat().coerceIn(0f, 1f)
        val dynamicEnergy = max(speedFactor, lagFactor * 0.92f)
        val liquidIntensity = max(safePress.coerceIn(0f, 1f), dynamicEnergy * 0.85f).coerceIn(0f, 1f)

        val stretchY = LENS_MAX_STRETCH_Y * motionScale * dynamicEnergy
        val baseScaleX = 1f + (LENS_PRESS_SCALE_X - 1f) * motionScale * safePress
        val baseScaleY = 1f + (LENS_PRESS_SCALE_Y - 1f) * motionScale * safePress

        val scaleX = (baseScaleX * (1f - stretchY * LENS_CROSS_AXIS_THINNING)).coerceIn(0.92f, 1.14f)
        val scaleY = (baseScaleY * (1f + stretchY)).coerceIn(0.94f, 1.34f)
        val highlightBoost = (safePress.coerceIn(0f, 1f) * 0.78f + dynamicEnergy * 0.22f).coerceIn(0f, 1f)
        val chromaticBoost = (safePress.coerceIn(0f, 1f) * 0.65f + dynamicEnergy * 0.35f).coerceIn(0f, 1f)

        val dirY = safeVel / 1800f + safeLag / 64f
        val dirX = safeDx / 90f
        val angleDeg = if (hypot(dirX.toDouble(), dirY.toDouble()) > 0.08) {
            Math.toDegrees(atan2(dirY.toDouble(), dirX.toDouble())).toFloat()
        } else {
            45f
        }

        return AmContextMenuLensDeformation(
            scaleX = scaleX,
            scaleY = scaleY,
            liquidIntensity = liquidIntensity,
            highlightBoost = highlightBoost,
            chromaticBoost = chromaticBoost,
            highlightAngleDeg = angleDeg,
        )
    }

    /**
     * Computes coupled elastic jelly response for the entire unified Liquid Glass menu card so it
     * swells, translates gently toward the sliding glass block, stretches/squashes with opposite-end
     * anchor pivot, and tilts subtly in 3D perspective.
     */
    fun computeCardJellyCoupling(
        sliderCenterYPx: Float,
        containerHeightPx: Float,
        dragDeltaXPx: Float,
        dragDeltaYPx: Float,
        lagDeltaYPx: Float,
        velocityYPxPerSec: Float,
        overscrollPx: Float,
        pressFraction: Float,
        maxTranslationXPx: Float,
        maxTranslationYPx: Float,
        reducedMotion: Boolean = false,
    ): AmContextMenuCardJelly {
        if (!containerHeightPx.isFinite() || containerHeightPx <= 1f) {
            return AmContextMenuCardJelly()
        }
        val safePress = if (pressFraction.isFinite()) pressFraction.coerceIn(0f, 1.20f) else 0f
        val safeDx = if (dragDeltaXPx.isFinite()) dragDeltaXPx else 0f
        val safeDy = if (dragDeltaYPx.isFinite()) dragDeltaYPx else 0f
        val safeLag = if (lagDeltaYPx.isFinite()) lagDeltaYPx else 0f
        val safeVel = if (velocityYPxPerSec.isFinite()) velocityYPxPerSec else 0f
        val safeOver = if (overscrollPx.isFinite()) overscrollPx else 0f
        val safeMaxTx = if (maxTranslationXPx.isFinite()) maxTranslationXPx.coerceAtLeast(0f) else 0f
        val safeMaxTy = if (maxTranslationYPx.isFinite()) maxTranslationYPx.coerceAtLeast(0f) else 0f
        val motionScale = if (reducedMotion) 0.28f else 1f

        if (safePress <= 0.001f &&
            abs(safeDx) <= 0.1f &&
            abs(safeDy) <= 0.1f &&
            abs(safeLag) <= 0.1f &&
            abs(safeOver) <= 0.1f &&
            abs(safeVel) <= 1f
        ) {
            return AmContextMenuCardJelly()
        }

        val combinedPullY = safeDy * 0.42f + safeLag * 0.95f + safeOver * 1.45f
        val normPullY = tanh((combinedPullY / (containerHeightPx * 0.28f)).toDouble()).toFloat().coerceIn(-1f, 1f)
        val normPullX = tanh((safeDx / (containerHeightPx * 0.24f)).toDouble()).toFloat().coerceIn(-1f, 1f)
        val normVelY = tanh((safeVel / 1800.0)).toFloat().coerceIn(-1f, 1f)

        val translationXPx = safeMaxTx * motionScale * normPullX
        val translationYPx = safeMaxTy * motionScale * normPullY

        val stretchDriver = max(abs(normPullY), abs(normVelY) * 0.72f).coerceIn(0f, 1f)
        val swell = 1f + CARD_PRESS_SWELL * motionScale * safePress
        val stretchY = CARD_MAX_STRETCH_Y * motionScale * stretchDriver
        val stretchX = -stretchY * 0.48f + abs(normPullX) * 0.016f * motionScale

        val scaleX = (swell * (1f + stretchX)).coerceIn(0.95f, 1.07f)
        val scaleY = (swell * (1f + stretchY)).coerceIn(0.95f, 1.09f)

        // Anchor opposite edge when pulling vertically so the dragged end visibly elongates
        val pivotY = (0.5f - normPullY * 0.30f * motionScale).coerceIn(0.18f, 0.82f)
        val pivotX = (0.5f - normPullX * 0.22f * motionScale).coerceIn(0.24f, 0.76f)

        // Normalized vertical lens position in [-1, +1] drives subtle 3D buoyant cushion tilt
        val safeSliderY = if (sliderCenterYPx.isFinite()) sliderCenterYPx else containerHeightPx * 0.5f
        val relY = ((safeSliderY - containerHeightPx * 0.5f) / (containerHeightPx * 0.5f)).coerceIn(-1f, 1f)
        val rotationXDeg = (-(relY * 0.70f + normVelY * 0.30f) * CARD_MAX_ROTATION_X_DEG * safePress.coerceIn(0f, 1f) * motionScale)
            .coerceIn(-CARD_MAX_ROTATION_X_DEG, CARD_MAX_ROTATION_X_DEG)
        val rotationYDeg = (normPullX * CARD_MAX_ROTATION_Y_DEG * motionScale)
            .coerceIn(-CARD_MAX_ROTATION_Y_DEG, CARD_MAX_ROTATION_Y_DEG)

        return AmContextMenuCardJelly(
            translationXPx = translationXPx,
            translationYPx = translationYPx,
            scaleX = scaleX,
            scaleY = scaleY,
            pivotX = pivotX,
            pivotY = pivotY,
            rotationXDeg = rotationXDeg,
            rotationYDeg = rotationYDeg,
        )
    }

    /**
     * Computes per-row underlying UI jelly follow at 120Hz (called inside `graphicsLayer`):
     * - Row directly beneath the liquid glass lens magnifies gently (`scaleX/scaleY > 1f`).
     * - Nearby rows get dragged along the glass block's shear velocity & spring lag wave.
     * - Adjacent rows above/below subtly part away from the swollen lens like a bead in jelly.
     */
    fun computeRowJellyFollow(
        rowCenterYPx: Float,
        rowHeightPx: Float,
        sliderCenterYPx: Float,
        lagDeltaYPx: Float,
        velocityYPxPerSec: Float,
        pressFraction: Float,
        maxDragFollowPx: Float,
        maxRepelPx: Float,
        reducedMotion: Boolean = false,
    ): AmContextMenuRowJelly {
        if (!rowCenterYPx.isFinite() || !rowHeightPx.isFinite() || rowHeightPx <= 1f || !sliderCenterYPx.isFinite()) {
            return AmContextMenuRowJelly()
        }
        val safePress = if (pressFraction.isFinite()) pressFraction.coerceIn(0f, 1.15f) else 0f
        val safeLag = if (lagDeltaYPx.isFinite()) lagDeltaYPx else 0f
        val safeVel = if (velocityYPxPerSec.isFinite()) velocityYPxPerSec else 0f
        if (safePress <= 0.002f && abs(safeLag) <= 0.1f && abs(safeVel) <= 1f) {
            return AmContextMenuRowJelly()
        }

        val motionScale = if (reducedMotion) 0.28f else 1f
        val normDist = (rowCenterYPx - sliderCenterYPx) / rowHeightPx
        val absDist = abs(normDist)
        val proximity = exp(-(absDist * absDist) / 1.40).toFloat().coerceIn(0f, 1f)

        // Elastic shear wave: nearby rows glide subtly along the glass block's motion & spring lag
        val shearDriver = tanh(((safeLag * 1.45f + safeVel * 0.032f) / 48.0)).toFloat().coerceIn(-1f, 1f)
        val shearY = shearDriver * maxDragFollowPx.coerceAtLeast(0f) * motionScale * proximity

        // Bead-in-jelly parting: rows adjacent to the swollen lens shift slightly away from its center
        val repelEnvelope = (absDist * exp(-(absDist * absDist) * 0.85).toFloat()).coerceIn(0f, 0.7f)
        val repelY = sign(normDist) * repelEnvelope * maxRepelPx.coerceAtLeast(0f) * motionScale * safePress.coerceIn(0f, 1f)

        // Optical magnification under the convex liquid glass lens + subtle shear stretch
        val lensMagnify = proximity * safePress.coerceIn(0f, 1f) * motionScale
        val shearSquash = abs(shearDriver) * proximity * motionScale * 0.022f
        val scaleX = (1f + 0.036f * lensMagnify - shearSquash * 0.45f).coerceIn(0.96f, 1.07f)
        val scaleY = (1f + 0.044f * lensMagnify + shearSquash).coerceIn(0.96f, 1.08f)

        return AmContextMenuRowJelly(
            translationYPx = shearY + repelY,
            translationXPx = 0f,
            scaleX = scaleX,
            scaleY = scaleY,
            alphaBoost = (0.14f * proximity * safePress.coerceIn(0f, 1f)).coerceIn(0f, 0.20f),
        )
    }

    /**
     * Resolves the hovered option index for uniform-height items relative to the padded action-list
     * container, returning `-1` if outside the cancel margin or empty.
     */
    fun resolveHoveredIndex(
        localX: Float,
        localY: Float,
        containerWidthPx: Float,
        paddingPx: Float,
        itemHeightPx: Float,
        itemSpacingPx: Float,
        itemCount: Int,
        horizontalCancelMarginPx: Float,
        verticalCancelMarginPx: Float,
    ): Int {
        if (itemCount <= 0 || !localX.isFinite() || !localY.isFinite()) return -1
        if (!containerWidthPx.isFinite() || containerWidthPx <= 0f) return -1
        if (!itemHeightPx.isFinite() || itemHeightPx <= 0f) return -1

        val safePad = if (paddingPx.isFinite()) paddingPx.coerceAtLeast(0f) else 0f
        val safeGap = if (itemSpacingPx.isFinite()) itemSpacingPx.coerceAtLeast(0f) else 0f
        val safeMarginX = if (horizontalCancelMarginPx.isFinite()) horizontalCancelMarginPx.coerceAtLeast(0f) else 0f
        val safeMarginY = if (verticalCancelMarginPx.isFinite()) verticalCancelMarginPx.coerceAtLeast(0f) else 0f

        if (localX < -safeMarginX || localX > containerWidthPx + safeMarginX) return -1
        val totalHeight = safePad * 2f + itemCount * itemHeightPx + (itemCount - 1).coerceAtLeast(0) * safeGap
        if (localY < -safeMarginY || localY > totalHeight + safeMarginY) return -1

        val step = (itemHeightPx + safeGap).coerceAtLeast(1f)
        val relY = localY - safePad
        return (relY / step).toInt().coerceIn(0, itemCount - 1)
    }

    /**
     * Computes the vertical top offset (in px relative to the inner padded content box) for uniform
     * height items, applying subtle logarithmic rubber-banding past the first/last option.
     */
    fun computeSliderY(
        localY: Float,
        paddingPx: Float,
        itemHeightPx: Float,
        itemSpacingPx: Float,
        itemCount: Int,
    ): Float {
        if (itemCount <= 1 || !localY.isFinite() || !itemHeightPx.isFinite() || itemHeightPx <= 0f) {
            return 0f
        }
        val safePad = if (paddingPx.isFinite()) paddingPx.coerceAtLeast(0f) else 0f
        val safeGap = if (itemSpacingPx.isFinite()) itemSpacingPx.coerceAtLeast(0f) else 0f
        val step = itemHeightPx + safeGap
        val maxY = (itemCount - 1) * step
        val rawY = localY - safePad - itemHeightPx * 0.5f
        val maxOverscroll = itemHeightPx * 0.22f
        return when {
            rawY < 0f -> {
                val excess = -rawY
                -(maxOverscroll * ln(1f + excess / maxOverscroll.coerceAtLeast(1f))).coerceAtMost(maxOverscroll)
            }
            rawY > maxY -> {
                val excess = rawY - maxY
                maxY + (maxOverscroll * ln(1f + excess / maxOverscroll.coerceAtLeast(1f))).coerceAtMost(maxOverscroll)
            }
            else -> rawY
        }
    }

    /**
     * Computes tactile press lift + velocity-driven vertical jelly deformation for the glass
     * slider thumb, matching the Dock glass lens feel.
     */
    fun computeVerticalDeformation(
        velocityPxPerSec: Float,
        pressFraction: Float,
    ): AmContextMenuSliderDeformation {
        val press = if (pressFraction.isFinite()) pressFraction.coerceIn(0f, 1.15f) else 0f
        val speed = if (velocityPxPerSec.isFinite()) abs(velocityPxPerSec) else 0f
        val stretch = (speed / 2400f).coerceIn(0f, 1f) * 0.085f
        val scaleX = (lerp(1f, 1.045f, press) - stretch * 0.36f).coerceIn(0.95f, 1.08f)
        val scaleY = (lerp(1f, 1.10f, press) + stretch).coerceIn(0.96f, 1.22f)
        val boost = max(press * 0.78f, (speed / 1500f).coerceIn(0f, 1f)).coerceIn(0f, 1f)
        return AmContextMenuSliderDeformation(
            scaleX = scaleX,
            scaleY = scaleY,
            highlightBoost = boost,
        )
    }
}
