// Copyright 2026, mochi-compose contributors
// SPDX-License-Identifier: Apache-2.0

package ui.feice.mochi.basic.menu

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import kotlin.math.max

/**
 * Pure, unit-testable Cover-mode anti-misclick guard shared by `MochiOverlay` (`DropdownOverlay`)
 * and `MochiAnchoredMenuOverlay`.
 *
 * When a menu opens in `MochiOpenMode.Cover` over a compact anchor button
 * (`anchor.width < panelWidth * 0.85f`), the original trigger rect is reserved:
 * - Touching down inside it does NOT immediately highlight or press the overlapping menu item.
 * - Lifting inside it without dragging out dismisses the menu (`DISMISS_AT_ANCHOR`) and records
 *   reopen suppression (`REOPEN_SUPPRESSION_MS = 280ms`) so the tap cannot pass through and
 *   immediately reopen the trigger.
 * - Dragging past `max(dragHysteresisPx, touchSlopPx)` AND leaving the reserved anchor rect
 *   transitions seamlessly into Mochi's slide-to-select.
 *
 * Wide anchors (`anchor.width >= panelWidth * 0.85f`, such as full-width list rows) do not reserve
 * a dismiss zone so top menu items remain directly tappable.
 */
public object MochiCoverDismissPolicy {
    public const val MAX_RESERVED_ANCHOR_PANEL_WIDTH_FRACTION: Float = 0.85f
    public const val DEFAULT_DRAG_HYSTERESIS_DP: Float = 6f
    public const val REOPEN_SUPPRESSION_MS: Long = 280L

    /**
     * Returns [anchorRect] when [cover] is enabled and [anchorRect] is compact relative to
     * [panelWidthPx] (`anchorRect.width < panelWidthPx * 0.85f`); returns `null` otherwise.
     */
    public fun resolveReservedAnchorRect(
        cover: Boolean,
        anchorRect: Rect?,
        panelWidthPx: Float,
    ): Rect? {
        if (!cover || anchorRect == null || anchorRect.isEmpty) return null
        if (panelWidthPx.isFinite() &&
            panelWidthPx > 0f &&
            anchorRect.width >= panelWidthPx * MAX_RESERVED_ANCHOR_PANEL_WIDTH_FRACTION
        ) {
            return null
        }
        return anchorRect
    }

    /** Returns `true` when [point] is finite and lies inside [rect] expanded by [slopPx]. */
    public fun isPointInsideRect(
        point: Offset,
        rect: Rect?,
        slopPx: Float = 0f,
    ): Boolean {
        if (rect == null || rect.isEmpty) return false
        if (!point.x.isFinite() || !point.y.isFinite()) return false
        val safeSlop = if (slopPx.isFinite()) slopPx.coerceAtLeast(0f) else 0f
        return point.x >= rect.left - safeSlop &&
            point.x <= rect.right + safeSlop &&
            point.y >= rect.top - safeSlop &&
            point.y <= rect.bottom + safeSlop
    }

    /**
     * Returns `true` when a press that began inside [reservedAnchorRect] has crossed
     * `max(dragHysteresisPx, touchSlopPx)` AND exited [reservedAnchorRect], transitioning into
     * continuous slide-to-select.
     */
    public fun shouldClaimDragFromReservedAnchor(
        movedPx: Float,
        dragHysteresisPx: Float,
        touchSlopPx: Float,
        currentPos: Offset,
        reservedAnchorRect: Rect?,
    ): Boolean {
        if (!movedPx.isFinite()) return false
        val safeHysteresis = if (dragHysteresisPx.isFinite()) dragHysteresisPx.coerceAtLeast(0f) else 0f
        val safeSlop = if (touchSlopPx.isFinite()) touchSlopPx.coerceAtLeast(0f) else 0f
        val threshold = max(safeHysteresis, safeSlop)
        return movedPx >= threshold && !isPointInsideRect(currentPos, reservedAnchorRect)
    }

    /**
     * Returns `true` when a quick tap (without dragging out of the reserved anchor) both started
     * and ended inside [reservedAnchorRect] (within [slopPx]), indicating it should dismiss the
     * open menu instead of triggering any overlapping item.
     */
    public fun shouldDismissTapAtReservedAnchor(
        downPos: Offset,
        upPos: Offset,
        reservedAnchorRect: Rect?,
        slopPx: Float = 0f,
    ): Boolean {
        val safeSlop = if (slopPx.isFinite()) slopPx.coerceAtLeast(0f) else 0f
        val downInAnchor = isPointInsideRect(downPos, reservedAnchorRect)
        if (!downInAnchor) return false
        val upInAnchor = isPointInsideRect(upPos, reservedAnchorRect, slopPx = safeSlop)
        val withinSlop = safeSlop > 0f &&
            downPos.x.isFinite() && downPos.y.isFinite() &&
            upPos.x.isFinite() && upPos.y.isFinite() &&
            (upPos - downPos).getDistance() <= safeSlop
        return upInAnchor || withinSlop
    }
}

/**
 * Time-bounded reopen suppression state preventing a tap that dismisses a Cover-mode menu at its
 * anchor position from passing through and immediately reopening the same trigger button.
 */
public class MochiReopenSuppressionGuard(
    private val uptimeMsProvider: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    private var suppressedAnchorRect: Rect? = null
    private var suppressedUntilMs: Long = Long.MIN_VALUE

    public fun recordDismiss(
        anchorRect: Rect?,
        suppressionMs: Long = MochiCoverDismissPolicy.REOPEN_SUPPRESSION_MS,
    ) {
        val validRect = anchorRect?.takeIf { !it.isEmpty } ?: return
        suppressedAnchorRect = validRect
        suppressedUntilMs = uptimeMsProvider() + suppressionMs.coerceAtLeast(0L)
    }

    public fun isSuppressed(anchorRect: Rect?): Boolean {
        val target = suppressedAnchorRect ?: return false
        if (uptimeMsProvider() > suppressedUntilMs) {
            suppressedAnchorRect = null
            suppressedUntilMs = Long.MIN_VALUE
            return false
        }
        val candidate = anchorRect?.takeIf { !it.isEmpty } ?: return false
        if (target.overlaps(candidate)) return true
        val dist = (target.center - candidate.center).getDistance()
        val matchRadius = max(target.maxDimension, candidate.maxDimension) * 0.6f
        return dist <= matchRadius.coerceAtLeast(24f)
    }

    public fun clear() {
        suppressedAnchorRect = null
        suppressedUntilMs = Long.MIN_VALUE
    }
}

/**
 * Shared reopen-suppression guard coordinating Mochi overlays (`MochiOverlay`,
 * `MochiAnchoredMenuOverlay`) and Mochi button triggers (`mochiButtonGesture`).
 */
public object MochiReopenSuppression {
    private val guard: MochiReopenSuppressionGuard = MochiReopenSuppressionGuard()

    public fun recordDismiss(
        anchorRect: Rect?,
        suppressionMs: Long = MochiCoverDismissPolicy.REOPEN_SUPPRESSION_MS,
    ) {
        guard.recordDismiss(anchorRect, suppressionMs)
    }

    public fun isSuppressed(anchorRect: Rect?): Boolean = guard.isSuppressed(anchorRect)

    public fun clear() {
        guard.clear()
    }
}
