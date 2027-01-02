package com.amplayer.navidrome.ui.player

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.core.playback.sync.RemotePlayQueuePrompt

internal const val NOW_PLAYING_QUEUE_DEFAULT_ROW_BLEED_DP: Float = 8f
internal const val NOW_PLAYING_QUEUE_MIN_LIST_HORIZONTAL_PADDING_DP: Float = 10f
internal const val NOW_PLAYING_QUEUE_DRAG_LIFT_SCALE: Float = 1.025f
internal const val NOW_PLAYING_QUEUE_TRACK_COVER_SIZE_DP: Float = 48f
internal const val NOW_PLAYING_QUEUE_TRACK_CONTENT_GAP_DP: Float = 10f
internal const val NOW_PLAYING_QUEUE_HISTORY_COVER_SIZE_DP: Float = 44f
internal const val NOW_PLAYING_QUEUE_HISTORY_CONTENT_GAP_DP: Float = 12f
internal const val NOW_PLAYING_QUEUE_OUTLINE_STROKE_DP: Float = 0.5f

internal val NOW_PLAYING_LANDSCAPE_OUTER_END_PADDING: Dp = 10.dp
internal val NOW_PLAYING_LANDSCAPE_QUEUE_HORIZONTAL_PADDING: Dp = 18.dp

/**
 * Pure horizontal layout geometry for [NowPlayingQueueView].
 *
 * Keeps the queue `LazyColumn` full-width inside `.mochiScrollFadeMask(...)` with at least
 * [NOW_PLAYING_QUEUE_MIN_LIST_HORIZONTAL_PADDING_DP] horizontal `contentPadding` on each side so
 * `QueueTrackRow`'s `1.025x` drag lift scale never overflows the fade mask's `[0, W]` offscreen
 * buffer and clips the `10dp` G2 rounded corners or `0.5dp` outline, while keeping stationary
 * cover, drag handle, section labels, history rows, and dividers aligned with [horizontalPaddingDp].
 */
@Immutable
internal data class QueueHorizontalMetrics(
    val horizontalPaddingDp: Float,
    val rowBleedDp: Float,
    val listHorizontalPaddingDp: Float,
    val trackDividerStartIndentDp: Float,
    val trackDividerEndIndentDp: Float,
    val historyDividerStartIndentDp: Float,
    val historyDividerEndIndentDp: Float,
) {
    val horizontalPadding: Dp get() = horizontalPaddingDp.dp
    val rowBleed: Dp get() = rowBleedDp.dp
    val listHorizontalPadding: Dp get() = listHorizontalPaddingDp.dp
    val trackDividerStartIndent: Dp get() = trackDividerStartIndentDp.dp
    val trackDividerEndIndent: Dp get() = trackDividerEndIndentDp.dp
    val historyDividerStartIndent: Dp get() = historyDividerStartIndentDp.dp
    val historyDividerEndIndent: Dp get() = historyDividerEndIndentDp.dp
}

/**
 * Computes horizontal padding, highlight-card bleed, and hairline divider indents for
 * [NowPlayingQueueView].
 *
 * Invariants:
 * - `listHorizontalPaddingDp >= 10f` for all inputs so `1.025x` drag lift scaling clears the
 *   scroll fade mask bounds on phones and tablets.
 * - `0f <= rowBleedDp <= min(rowBleedDp, horizontalPaddingDp)`.
 * - Whenever `horizontalPaddingDp >= 10f`, `listHorizontalPaddingDp + rowBleedDp == horizontalPaddingDp`,
 *   yielding `0dp` horizontal drift between the stationary queue rows and the header / mode bar.
 */
internal fun computeQueueHorizontalMetrics(
    horizontalPaddingDp: Float,
    rowBleedDp: Float = NOW_PLAYING_QUEUE_DEFAULT_ROW_BLEED_DP,
): QueueHorizontalMetrics {
    val safeHorizontalPadding = horizontalPaddingDp.coerceAtLeast(0f)
    val requestedBleed = minOf(rowBleedDp.coerceAtLeast(0f), safeHorizontalPadding)
    val listHorizontalPadding = maxOf(
        NOW_PLAYING_QUEUE_MIN_LIST_HORIZONTAL_PADDING_DP,
        safeHorizontalPadding - requestedBleed,
    )
    val effectiveRowBleed = (safeHorizontalPadding - listHorizontalPadding)
        .coerceIn(0f, requestedBleed)
    return QueueHorizontalMetrics(
        horizontalPaddingDp = safeHorizontalPadding,
        rowBleedDp = effectiveRowBleed,
        listHorizontalPaddingDp = listHorizontalPadding,
        trackDividerStartIndentDp = effectiveRowBleed +
            NOW_PLAYING_QUEUE_TRACK_COVER_SIZE_DP +
            NOW_PLAYING_QUEUE_TRACK_CONTENT_GAP_DP,
        trackDividerEndIndentDp = effectiveRowBleed,
        historyDividerStartIndentDp = effectiveRowBleed +
            NOW_PLAYING_QUEUE_HISTORY_COVER_SIZE_DP +
            NOW_PLAYING_QUEUE_HISTORY_CONTENT_GAP_DP,
        historyDividerEndIndentDp = effectiveRowBleed,
    )
}

internal fun computeQueueHorizontalMetrics(
    horizontalPadding: Dp,
    rowBleed: Dp = NOW_PLAYING_QUEUE_DEFAULT_ROW_BLEED_DP.dp,
): QueueHorizontalMetrics = computeQueueHorizontalMetrics(
    horizontalPaddingDp = horizontalPadding.value,
    rowBleedDp = rowBleed.value,
)

/**
 * Per-side horizontal expansion (in dp) produced when scaling a centered queue row of width
 * [rowWidthDp] by [liftScale].
 */
internal fun computeQueueDragScaleSideOverflowDp(
    rowWidthDp: Float,
    liftScale: Float = NOW_PLAYING_QUEUE_DRAG_LIFT_SCALE,
): Float = ((liftScale - 1f).coerceAtLeast(0f) * 0.5f) * rowWidthDp.coerceAtLeast(0f)

/**
 * Groups optional remote play-queue sync state and callbacks for [NowPlayingQueueView].
 */
@Stable
internal data class QueueRemoteSyncConfig(
    val canSync: Boolean = false,
    val isSyncing: Boolean = false,
    val prompt: RemotePlayQueuePrompt? = null,
    val onSyncNow: (() -> Unit)? = null,
    val onAdoptPrompt: ((RemotePlayQueuePrompt) -> Unit)? = null,
    val onDismissPrompt: (() -> Unit)? = null,
)
