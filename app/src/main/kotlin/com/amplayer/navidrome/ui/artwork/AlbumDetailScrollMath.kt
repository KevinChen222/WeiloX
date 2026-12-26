package com.amplayer.navidrome.ui.artwork

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import com.amplayer.navidrome.core.designsystem.components.AnimatedArtworkTransitionMath

/** Measured main-axis metric of a visible item in Album Detail's `LazyColumn`. */
internal data class AlbumDetailObservedItemMetric(
    val index: Int,
    val sizePx: Int,
)

/**
 * Pixel-continuous cumulative vertical scroll tracker for Album Detail's `LazyColumn`.
 *
 * Caching each observed item's measured pixel height guarantees strictly C0-continuous scroll
 * offsets across `firstVisibleItemIndex` transitions (`0 <-> 1 <-> 2 ...`) with zero step jumps
 * when item 0 (`album_hero`) exits or re-enters the viewport. Designed to be evaluated in draw /
 * `graphicsLayer` phase for 120Hz scrolling with zero recompositions.
 */
internal class AlbumDetailCumulativeScrollTracker {
    // Primitive backing storage (0 = unmeasured) avoids Int boxing on 120Hz draw-phase scroll frames.
    private var measuredItemHeightsPx = IntArray(INITIAL_CAPACITY)
    private var lastNonHeroItemHeightPx: Int = 0

    fun reset() {
        measuredItemHeightsPx.fill(0)
        lastNonHeroItemHeightPx = 0
    }

    fun observeItemHeight(index: Int, sizePx: Int) {
        if (index < 0 || sizePx <= 0) return
        if (index >= measuredItemHeightsPx.size) {
            var nextSize = measuredItemHeightsPx.size
            while (nextSize <= index) {
                nextSize *= 2
            }
            measuredItemHeightsPx = measuredItemHeightsPx.copyOf(nextSize)
        }
        if (measuredItemHeightsPx[index] != sizePx) {
            measuredItemHeightsPx[index] = sizePx
        }
        if (index > 0) {
            lastNonHeroItemHeightPx = sizePx
        }
    }

    private fun measuredHeightOrZero(index: Int): Int =
        if (index in 0 until measuredItemHeightsPx.size) measuredItemHeightsPx[index] else 0

    fun computeCumulativeScrollOffsetPx(
        firstVisibleItemIndex: Int,
        firstVisibleItemScrollOffsetPx: Int,
        visibleItems: List<AlbumDetailObservedItemMetric>,
        itemSpacingPx: Int = 0,
        fallbackFirstItemHeightPx: Float = 0f,
        fallbackOtherItemHeightPx: Float = 0f,
    ): Float {
        for (i in visibleItems.indices) {
            val item = visibleItems[i]
            observeItemHeight(item.index, item.sizePx)
        }
        val safeOffset = firstVisibleItemScrollOffsetPx.coerceAtLeast(0).toFloat()
        if (firstVisibleItemIndex <= 0) {
            return safeOffset
        }
        val safeSpacing = itemSpacingPx.coerceAtLeast(0).toFloat()
        val safeFallbackFirst = if (fallbackFirstItemHeightPx.isFinite()) {
            fallbackFirstItemHeightPx.coerceAtLeast(0f)
        } else {
            0f
        }
        val safeFallbackOther = if (fallbackOtherItemHeightPx.isFinite()) {
            fallbackOtherItemHeightPx.coerceAtLeast(0f)
        } else {
            0f
        }
        var cumulative = 0f
        for (idx in 0 until firstVisibleItemIndex) {
            val cached = measuredHeightOrZero(idx)
            val itemHeight = when {
                cached > 0 -> cached.toFloat()
                idx == 0 -> safeFallbackFirst
                lastNonHeroItemHeightPx > 0 -> lastNonHeroItemHeightPx.toFloat()
                else -> safeFallbackOther
            }
            cumulative += itemHeight + safeSpacing
        }
        return (cumulative + safeOffset).coerceAtLeast(0f)
    }

    fun computeFromLazyListState(
        listState: LazyListState,
        fallbackFirstItemHeightPx: Float,
    ): Float {
        val firstIndex = listState.firstVisibleItemIndex
        val firstOffset = listState.firstVisibleItemScrollOffset
        val layoutInfo = listState.layoutInfo
        val visible = layoutInfo.visibleItemsInfo
        for (i in visible.indices) {
            val item = visible[i]
            observeItemHeight(item.index, item.size)
        }
        val safeOffset = firstOffset.coerceAtLeast(0).toFloat()
        if (firstIndex <= 0) {
            return safeOffset
        }
        val safeSpacing = layoutInfo.mainAxisItemSpacing.coerceAtLeast(0).toFloat()
        val safeFallbackFirst = if (fallbackFirstItemHeightPx.isFinite()) {
            fallbackFirstItemHeightPx.coerceAtLeast(0f)
        } else {
            0f
        }
        var cumulative = 0f
        for (idx in 0 until firstIndex) {
            val cached = measuredHeightOrZero(idx)
            val itemHeight = when {
                cached > 0 -> cached.toFloat()
                idx == 0 -> safeFallbackFirst
                else -> lastNonHeroItemHeightPx.toFloat()
            }
            cumulative += itemHeight + safeSpacing
        }
        return (cumulative + safeOffset).coerceAtLeast(0f)
    }

    private companion object {
        const val INITIAL_CAPACITY: Int = 32
    }
}

/**
 * Hero-locked 1:1 upward translation for the Album Detail animated artwork stage, clamped only
 * once the entire stage (`[0, stageHeightPx]`) has exited past the top edge of the viewport.
 */
internal fun computeAlbumDetailStageScrollTranslationPx(
    scrollOffsetPx: Float,
    stageHeightPx: Float,
): Float {
    val safeScroll = if (scrollOffsetPx.isFinite()) scrollOffsetPx.coerceAtLeast(0f) else 0f
    val safeStage = if (stageHeightPx.isFinite()) stageHeightPx.coerceAtLeast(0f) else 0f
    return safeScroll.coerceAtMost(safeStage)
}

/** Returns true once the animated stage has scrolled completely above the viewport top edge. */
internal fun isAlbumDetailStageClearedOffScreen(
    scrollOffsetPx: Float,
    stageHeightPx: Float,
): Boolean {
    if (!scrollOffsetPx.isFinite() || !stageHeightPx.isFinite() || stageHeightPx <= 0f) return false
    return scrollOffsetPx >= stageHeightPx
}

/**
 * Smooth `[1f -> 0f]` fade factor for stage-bound accents (top status-bar protective scrim and
 * split-tone side glows) as the hero artwork clears the top of the viewport, eliminating any
 * lingering glow behind the top bar once scrolled down into the track list.
 */
internal fun computeAlbumDetailStageAccentVisibility(
    scrollOffsetPx: Float,
    stageHeightPx: Float,
): Float {
    if (!scrollOffsetPx.isFinite() || !stageHeightPx.isFinite() || stageHeightPx <= 1f) return 1f
    val safeScroll = scrollOffsetPx.coerceAtLeast(0f)
    val fadeStart = stageHeightPx * 0.55f
    val fadeEnd = stageHeightPx * 0.95f
    if (safeScroll <= fadeStart) return 1f
    if (safeScroll >= fadeEnd) return 0f
    val progress = ((safeScroll - fadeStart) / (fadeEnd - fadeStart)).coerceIn(0f, 1f)
    return (1f - AnimatedArtworkTransitionMath.smoothstep(progress)).coerceIn(0f, 1f)
}

@Composable
internal fun rememberAlbumDetailScrollOffsetProvider(
    listState: LazyListState,
    albumKey: String?,
    fallbackHeroHeightPx: Float,
): () -> Float {
    val tracker = remember(albumKey) { AlbumDetailCumulativeScrollTracker() }
    return remember(listState, tracker, fallbackHeroHeightPx) {
        { tracker.computeFromLazyListState(listState, fallbackHeroHeightPx) }
    }
}
