package com.amplayer.navidrome.core.automation.navigation

import java.util.Locale
import kotlin.math.abs

/**
 * Target collapse state for a sticky collapsing header such as `library.header.title`.
 */
enum class UiStickyTitleState(val wireName: String) {
    BEFORE("before"),
    AFTER("after"),
    ;

    companion object {
        fun fromWireName(raw: String?): UiStickyTitleState? =
            when (raw?.trim()?.lowercase(Locale.ROOT)) {
                "before" -> BEFORE
                "after" -> AFTER
                else -> null
            }
    }
}

/**
 * Pure viewport alignment math deducting top chrome, bottom chrome plus MiniPlayer, and IME
 * insets so scrollable targets land cleanly in the unobscured viewport band.
 */
object UiViewportAligner {

    /**
     * Computes the desired top coordinate (in pixels from viewport top) for an item of height
     * [itemHeightPx] inside a viewport of height [viewportHeightPx] after deducting [topInsetPx],
     * [bottomInsetPx], and [imeInsetPx].
     */
    fun computeDesiredItemTopPx(
        viewportHeightPx: Float,
        topInsetPx: Float,
        bottomInsetPx: Float,
        imeInsetPx: Float,
        itemHeightPx: Float,
        align: UiAlignMode,
        offsetPx: Float = 0f,
        currentItemTopPx: Float? = null,
    ): Float {
        val safeViewport = sanitizeNonNegative(viewportHeightPx)
        val safeTop = sanitizeNonNegative(topInsetPx).coerceAtMost(safeViewport)
        val safeBottomDeduction = sanitizeNonNegative(bottomInsetPx) + sanitizeNonNegative(imeInsetPx)
        val safeBottom = (safeViewport - safeBottomDeduction).coerceAtLeast(safeTop)
        val usableHeight = (safeBottom - safeTop).coerceAtLeast(0f)
        val safeItemHeight = sanitizeNonNegative(itemHeightPx)
        val safeOffset = if (offsetPx.isFinite()) offsetPx else 0f

        val rawDesired = when (align) {
            UiAlignMode.START -> safeTop + safeOffset
            UiAlignMode.CENTER -> safeTop + (usableHeight - safeItemHeight) * 0.5f + safeOffset
            UiAlignMode.END -> safeBottom - safeItemHeight + safeOffset
            UiAlignMode.NEAREST -> {
                val current = currentItemTopPx?.takeIf { it.isFinite() }
                when {
                    current == null -> safeTop + safeOffset
                    current < safeTop -> safeTop + safeOffset
                    current + safeItemHeight > safeBottom -> safeBottom - safeItemHeight + safeOffset
                    else -> current + safeOffset
                }
            }
        }
        val maxTop = maxOf(safeTop, safeBottom - safeItemHeight)
        return rawDesired.coerceIn(safeTop, maxTop)
    }

    /**
     * Computes the non-negative alignment error in dp between [desiredTopPx] and [actualTopPx].
     */
    fun computeClampedAlignErrorDp(
        desiredTopPx: Float,
        actualTopPx: Float,
        density: Float,
    ): Float {
        if (!desiredTopPx.isFinite() || !actualTopPx.isFinite()) return 0f
        val safeDensity = if (density.isFinite() && density > 0f) density else 1f
        return (abs(actualTopPx - desiredTopPx) / safeDensity).coerceAtLeast(0f)
    }

    /**
     * Computes a deterministic scroll target (in pixels) that places a collapsing header safely
     * before [pinThresholdPx] (`before`) or safely past [pinThresholdPx] / at [collapseEndPx] (`after`).
     *
     * When [topInsetPx] is positive (e.g. system status bar height), `before` clamps the scroll
     * offset so the header never scrolls into the top system inset:
     * - If [unscrolledHeaderTopPx] is provided, available safe headroom before crossing
     *   [topInsetPx] is `(unscrolledHeaderTopPx - topInsetPx).coerceAtLeast(0f)`.
     * - Otherwise, [topInsetPx] is deducted from the raw pre-pin offset.
     */
    fun computeStickyTitleTargetScrollPx(
        collapseStartPx: Float,
        pinThresholdPx: Float,
        collapseEndPx: Float,
        stickyState: UiStickyTitleState,
        topInsetPx: Float = 0f,
        unscrolledHeaderTopPx: Float? = null,
    ): Float {
        val start = sanitizeNonNegative(collapseStartPx)
        val pin = maxOf(start, sanitizeNonNegative(pinThresholdPx))
        val end = maxOf(pin, sanitizeNonNegative(collapseEndPx))
        val safeTopInset = sanitizeNonNegative(topInsetPx)
        return when (stickyState) {
            UiStickyTitleState.BEFORE -> {
                val rawBefore = if (pin > start) {
                    start + (pin - start) * 0.5f
                } else {
                    (start - 1f).coerceAtLeast(0f)
                }
                when {
                    safeTopInset <= 0f -> rawBefore
                    unscrolledHeaderTopPx != null -> {
                        val safeUnscrolledTop = sanitizeNonNegative(unscrolledHeaderTopPx)
                        val headroom = (safeUnscrolledTop - safeTopInset).coerceAtLeast(0f)
                        minOf(rawBefore, headroom)
                    }
                    else -> (rawBefore - safeTopInset).coerceAtLeast(0f)
                }
            }
            UiStickyTitleState.AFTER -> {
                if (end > pin) end else pin + 1f
            }
        }
    }

    fun computeStickyTitleTargetScrollPx(
        collapseStartPx: Float,
        pinThresholdPx: Float,
        collapseEndPx: Float,
        stickyState: String,
        topInsetPx: Float = 0f,
        unscrolledHeaderTopPx: Float? = null,
    ): Float {
        val parsed = UiStickyTitleState.fromWireName(stickyState)
            ?: throw IllegalArgumentException("Unsupported stickyState '$stickyState'; expected 'before' or 'after'")
        return computeStickyTitleTargetScrollPx(
            collapseStartPx = collapseStartPx,
            pinThresholdPx = pinThresholdPx,
            collapseEndPx = collapseEndPx,
            stickyState = parsed,
            topInsetPx = topInsetPx,
            unscrolledHeaderTopPx = unscrolledHeaderTopPx,
        )
    }

    private fun sanitizeNonNegative(value: Float): Float =
        if (value.isFinite() && value > 0f) value else 0f
}
