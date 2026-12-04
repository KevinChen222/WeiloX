package com.amplayer.navidrome.core.liquidmenu

import androidx.compose.runtime.Immutable
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect

/**
 * Pure viewport placement math for anchored Liquid Menus.
 *
 * Computes above/below flip, left/right/center anchor alignment, safe-inset clamping, and exact
 * transform-origin fractions relative to the placed panel.
 */
@Immutable
object LiquidMenuPlacementMath {

    const val FALLBACK_FLIP_ABOVE_Y_FRACTION: Float = 0.55f
    const val WIDE_CARD_ANCHOR_MIN_WIDTH_DP: Float = 100f
    const val WIDE_CARD_ANCHOR_MIN_HEIGHT_DP: Float = 88f
    const val WIDE_CARD_DEFAULT_ANCHOR_GAP_DP: Float = 8f
    const val DEFAULT_DETACHED_ANCHOR_GAP_DP: Float = 8f
    private const val CENTER_ANCHOR_MIN_X_FRACTION: Float = 0.42f
    private const val CENTER_ANCHOR_MAX_X_FRACTION: Float = 0.58f
    private const val MIN_ORIGIN_X_FRACTION: Float = 0.05f
    private const val MAX_ORIGIN_X_FRACTION: Float = 0.95f
    private const val DEFAULT_FALLBACK_ORIGIN_X_FRACTION: Float = 0.88f

    /**
     * Identifies large card anchors (e.g. album/playlist grid cards) as distinct from compact
     * circular buttons or single-row toolbar/title pills.
     */
    internal fun isWideCardAnchor(bounds: Rect?, density: Float): Boolean {
        if (bounds == null || bounds.isEmpty || !bounds.left.isFinite() || !bounds.top.isFinite()) {
            return false
        }
        val safeDensity = if (density.isFinite() && density > 0f) density else 1f
        return bounds.width >= WIDE_CARD_ANCHOR_MIN_WIDTH_DP * safeDensity &&
            bounds.height >= WIDE_CARD_ANCHOR_MIN_HEIGHT_DP * safeDensity
    }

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
            val wideCardAnchor = isWideCardAnchor(bounds, safeDensity)
            val isDetachedAnchor = wideCardAnchor || anchorGapPx > 0f
            val effectiveAnchorGapPx = if (anchorGapPx > 0f) {
                anchorGapPx
            } else {
                WIDE_CARD_DEFAULT_ANCHOR_GAP_DP * safeDensity
            }

            // Compact button triggers expand flush from the button's own bounds (0dp gap),
            // covering the trigger rect so the button morphs directly into the menu panel.
            // Wide cards (e.g. album/playlist grid cards) and callers with an explicit positive
            // anchorGapDp detach outside the anchor so the underlying preview stays visible.
            val roomBelow = if (isDetachedAnchor) {
                safeBottom - (bounds.bottom + effectiveAnchorGapPx)
            } else {
                safeBottom - bounds.top
            }
            val roomAbove = if (isDetachedAnchor) {
                (bounds.top - effectiveAnchorGapPx) - safeTop
            } else {
                bounds.bottom - safeTop
            }
            val opensAbove = when (anchor.verticalPreference) {
                LiquidMenuVerticalPreference.PREFER_BELOW -> roomBelow < heightPx && roomAbove > roomBelow
                LiquidMenuVerticalPreference.PREFER_ABOVE -> roomAbove >= heightPx || roomAbove >= roomBelow
            }

            val desiredTop = if (isDetachedAnchor) {
                if (opensAbove) {
                    bounds.top - effectiveAnchorGapPx - heightPx
                } else {
                    bounds.bottom + effectiveAnchorGapPx
                }
            } else {
                if (opensAbove) {
                    bounds.bottom - heightPx
                } else {
                    bounds.top
                }
            }
            val flushSafeTop = if (!isDetachedAnchor && !opensAbove && bounds.top >= safeTopInset && bounds.top < safeTop) {
                bounds.top
            } else {
                safeTop
            }
            val flushSafeBottom = if (
                !isDetachedAnchor &&
                opensAbove &&
                bounds.bottom <= safeViewportH - safeBottomInset &&
                bounds.bottom > safeBottom
            ) {
                bounds.bottom
            } else {
                safeBottom
            }
            val effectiveMaxTop = (flushSafeBottom - heightPx).coerceAtLeast(flushSafeTop)
            val topPx = desiredTop.coerceIn(flushSafeTop, effectiveMaxTop)

            val desiredLeft = if (wideCardAnchor) {
                val centerFraction = bounds.center.x / safeViewportW
                when {
                    centerFraction < CENTER_ANCHOR_MIN_X_FRACTION -> bounds.left
                    centerFraction > CENTER_ANCHOR_MAX_X_FRACTION -> bounds.right - widthPx
                    else -> bounds.center.x - widthPx * 0.5f
                }
            } else {
                val isTriggerOnRight = bounds.center.x >= safeViewportW * 0.5f
                if (isTriggerOnRight) {
                    bounds.right - widthPx
                } else {
                    bounds.left
                }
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
