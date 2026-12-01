package com.amplayer.navidrome.core.liquidmenu

import androidx.compose.runtime.Immutable
import androidx.compose.ui.geometry.Offset

/**
 * Pure viewport placement math for anchored Liquid Menus.
 *
 * Computes above/below flip, left/right anchor edge alignment, safe-inset clamping, and exact
 * transform-origin fractions relative to the placed panel.
 */
@Immutable
object LiquidMenuPlacementMath {

    const val FALLBACK_FLIP_ABOVE_Y_FRACTION: Float = 0.55f
    private const val MIN_ORIGIN_X_FRACTION: Float = 0.05f
    private const val MAX_ORIGIN_X_FRACTION: Float = 0.95f
    private const val DEFAULT_FALLBACK_ORIGIN_X_FRACTION: Float = 0.88f

    /**
     * Converts root-space [anchor] bounds and window top inset into a non-root host's local
     * coordinate space before delegating to [computePlacement], eliminating double-offset drift
     * when the overlay host is inset from the window origin.
     */
    fun computePlacementInHost(
        hostWidthPx: Float,
        hostHeightPx: Float,
        hostOriginInRoot: Offset,
        panelHeightPx: Float,
        anchor: LiquidMenuAnchor,
        density: Float,
        windowTopInsetPx: Float = 0f,
        windowBottomInsetPx: Float = 0f,
        panelWidthPxOverride: Float? = null,
    ): LiquidMenuPlacement {
        val safeOriginX = if (hostOriginInRoot.x.isFinite()) hostOriginInRoot.x else 0f
        val safeOriginY = if (hostOriginInRoot.y.isFinite()) hostOriginInRoot.y else 0f

        val localAnchor = anchor.anchorBoundsInRoot?.let { rootBounds ->
            anchor.copy(
                anchorBoundsInRoot = rootBounds.translate(-safeOriginX, -safeOriginY),
            )
        } ?: anchor

        val adjustedTopInset = (windowTopInsetPx - safeOriginY).coerceAtLeast(0f)

        return computePlacement(
            viewportWidthPx = hostWidthPx,
            viewportHeightPx = hostHeightPx,
            panelHeightPx = panelHeightPx,
            anchor = localAnchor,
            density = density,
            topInsetPx = adjustedTopInset,
            bottomInsetPx = windowBottomInsetPx.coerceAtLeast(0f),
            panelWidthPxOverride = panelWidthPxOverride,
        )
    }

    /**
     * Pre-computes a best-effort initial [LiquidMenuPlacement] direction (above/below & origin X)
     * from [anchor] before the first `Layout` measure pass completes so frame-0 launch momentum
     * never inherits a stale direction from a previously opened menu.
     */
    fun estimateInitialPlacement(
        anchor: LiquidMenuAnchor,
        hostWidthPx: Float,
        hostHeightPx: Float,
        hostOriginInRoot: Offset,
        density: Float,
        windowTopInsetPx: Float = 0f,
        windowBottomInsetPx: Float = 0f,
        estimatedPanelHeightDp: Float = 320f,
    ): LiquidMenuPlacement {
        val safeDensity = if (density.isFinite() && density > 0f) density else 1f
        return computePlacementInHost(
            hostWidthPx = hostWidthPx,
            hostHeightPx = hostHeightPx,
            hostOriginInRoot = hostOriginInRoot,
            panelHeightPx = estimatedPanelHeightDp * safeDensity,
            anchor = anchor,
            density = safeDensity,
            windowTopInsetPx = windowTopInsetPx,
            windowBottomInsetPx = windowBottomInsetPx,
        )
    }

    /**
     * Computes viewport-clamped [LiquidMenuPlacement] in pixels.
     *
     * @param viewportWidthPx Full overlay host width in pixels.
     * @param viewportHeightPx Full overlay host height in pixels.
     * @param panelHeightPx Measured (or estimated) logical panel height in pixels.
     * @param anchor Anchor bounds and spacing preferences.
     * @param density Screen density (`dp * density = px`).
     * @param topInsetPx Status bar / top safe-area inset in pixels.
     * @param bottomInsetPx Navigation bar / bottom safe-area inset in pixels.
     * @param panelWidthPxOverride Optional measured width override; defaults to [LiquidMenuAnchor.preferredWidthDp].
     */
    fun computePlacement(
        viewportWidthPx: Float,
        viewportHeightPx: Float,
        panelHeightPx: Float,
        anchor: LiquidMenuAnchor,
        density: Float,
        topInsetPx: Float = 0f,
        bottomInsetPx: Float = 0f,
        panelWidthPxOverride: Float? = null,
    ): LiquidMenuPlacement {
        val safeDensity = if (density.isFinite() && density > 0f) density else 1f
        val safeViewportW = if (viewportWidthPx.isFinite()) viewportWidthPx.coerceAtLeast(1f) else 1f
        val safeViewportH = if (viewportHeightPx.isFinite()) viewportHeightPx.coerceAtLeast(1f) else 1f
        val safeTopInset = if (topInsetPx.isFinite()) topInsetPx.coerceAtLeast(0f) else 0f
        val safeBottomInset = if (bottomInsetPx.isFinite()) bottomInsetPx.coerceAtLeast(0f) else 0f

        val horizontalMarginPx = (anchor.horizontalMarginDp * safeDensity).coerceAtLeast(0f)
        val verticalEdgeInsetPx = (anchor.verticalEdgeInsetDp * safeDensity).coerceAtLeast(0f)
        val anchorGapPx = (anchor.anchorGapDp * safeDensity).coerceAtLeast(0f)

        val maxPanelWidth = (safeViewportW - 2f * horizontalMarginPx).coerceAtLeast(1f)
        val rawPanelWidth = panelWidthPxOverride?.takeIf { it.isFinite() && it > 0f }
            ?: (anchor.preferredWidthDp * safeDensity)
        val widthPx = rawPanelWidth.coerceIn(1f, maxPanelWidth)

        val safeTop = safeTopInset + verticalEdgeInsetPx
        val safeBottom = (safeViewportH - safeBottomInset - verticalEdgeInsetPx).coerceAtLeast(safeTop + 1f)
        val availableHeight = (safeBottom - safeTop).coerceAtLeast(1f)
        val rawPanelHeight = if (panelHeightPx.isFinite() && panelHeightPx > 0f) panelHeightPx else 1f
        val heightPx = rawPanelHeight.coerceIn(1f, availableHeight)

        val maxLeft = (safeViewportW - horizontalMarginPx - widthPx).coerceAtLeast(horizontalMarginPx)
        val maxTop = (safeBottom - heightPx).coerceAtLeast(safeTop)

        val bounds = anchor.anchorBoundsInRoot
        if (bounds != null && !bounds.isEmpty && bounds.left.isFinite() && bounds.top.isFinite()) {
            val isFlushOverlap = anchorGapPx <= 0f
            val roomBelow = if (isFlushOverlap) {
                safeBottom - bounds.top
            } else {
                safeBottom - (bounds.bottom + anchorGapPx)
            }
            val roomAbove = if (isFlushOverlap) {
                bounds.bottom - safeTop
            } else {
                (bounds.top - anchorGapPx) - safeTop
            }
            val opensAbove = when (anchor.verticalPreference) {
                LiquidMenuVerticalPreference.PREFER_BELOW -> roomBelow < heightPx && roomAbove > roomBelow
                LiquidMenuVerticalPreference.PREFER_ABOVE -> roomAbove >= heightPx || roomAbove >= roomBelow
            }

            val desiredTop = when {
                isFlushOverlap && opensAbove -> bounds.bottom - heightPx
                isFlushOverlap -> bounds.top
                opensAbove -> bounds.top - anchorGapPx - heightPx
                else -> bounds.bottom + anchorGapPx
            }
            // When opening downward flush over a top-bar trigger (e.g. Album Detail [Share | ...]),
            // allow the menu top to align flush with the trigger's top edge while staying below the
            // status bar inset.
            val effectiveMinTop = if (isFlushOverlap && !opensAbove) {
                minOf(safeTop, bounds.top.coerceAtLeast(safeTopInset))
            } else {
                safeTop
            }
            val effectiveMaxTop = (safeBottom - heightPx).coerceAtLeast(effectiveMinTop)
            val topPx = desiredTop.coerceIn(effectiveMinTop, effectiveMaxTop)

            val isTriggerOnRight = bounds.center.x >= safeViewportW * 0.5f
            val desiredLeft = if (isTriggerOnRight) {
                bounds.right - widthPx
            } else {
                bounds.left
            }
            val leftPx = desiredLeft.coerceIn(horizontalMarginPx, maxLeft)

            val originX = ((bounds.center.x - leftPx) / widthPx)
                .coerceIn(MIN_ORIGIN_X_FRACTION, MAX_ORIGIN_X_FRACTION)
            val originY = if (opensAbove) 1f else 0f

            return LiquidMenuPlacement(
                leftPx = leftPx,
                topPx = topPx,
                widthPx = widthPx,
                heightPx = heightPx,
                opensAbove = opensAbove,
                anchorOriginXFraction = originX,
                anchorOriginYFraction = originY,
            )
        }

        val clampedYFraction = if (anchor.anchorYFraction.isFinite()) {
            anchor.anchorYFraction.coerceIn(0f, 1f)
        } else {
            0.5f
        }
        val opensAbove = when (anchor.verticalPreference) {
            LiquidMenuVerticalPreference.PREFER_BELOW -> clampedYFraction > FALLBACK_FLIP_ABOVE_Y_FRACTION
            LiquidMenuVerticalPreference.PREFER_ABOVE -> clampedYFraction >= 0.25f
        }
        val anchorY = safeTop + availableHeight * clampedYFraction
        val desiredTop = if (opensAbove) {
            anchorY - anchorGapPx - heightPx
        } else {
            anchorY + anchorGapPx
        }
        val topPx = desiredTop.coerceIn(safeTop, maxTop)
        val leftPx = maxLeft

        return LiquidMenuPlacement(
            leftPx = leftPx,
            topPx = topPx,
            widthPx = widthPx,
            heightPx = heightPx,
            opensAbove = opensAbove,
            anchorOriginXFraction = DEFAULT_FALLBACK_ORIGIN_X_FRACTION,
            anchorOriginYFraction = if (opensAbove) 1f else 0f,
        )
    }
}
