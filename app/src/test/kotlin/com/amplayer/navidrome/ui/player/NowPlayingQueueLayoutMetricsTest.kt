package com.amplayer.navidrome.ui.player

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NowPlayingQueueLayoutMetricsTest {

    @Test
    fun `portrait horizontal padding keeps 8dp highlight bleed and 0dp stationary cover drift`() {
        val metrics = computeQueueHorizontalMetrics(NOW_PLAYING_HORIZONTAL_PADDING)

        assertEquals(28f, metrics.horizontalPaddingDp, 1e-4f)
        assertEquals(8f, metrics.rowBleedDp, 1e-4f)
        assertEquals(20f, metrics.listHorizontalPaddingDp, 1e-4f)
        assertEquals(
            "Stationary cover left edge must match 28dp compact header & mode bar alignment",
            28f,
            metrics.listHorizontalPaddingDp + metrics.rowBleedDp,
            1e-4f,
        )
        assertEquals(66f, metrics.trackDividerStartIndentDp, 1e-4f)
        assertEquals(8f, metrics.trackDividerEndIndentDp, 1e-4f)
        assertEquals(64f, metrics.historyDividerStartIndentDp, 1e-4f)
        assertEquals(8f, metrics.historyDividerEndIndentDp, 1e-4f)
    }

    @Test
    fun `landscape padding preserves at least 10dp list contentPadding and exact alignment`() {
        val splitLandscape = computeQueueHorizontalMetrics(NOW_PLAYING_LANDSCAPE_QUEUE_HORIZONTAL_PADDING)
        assertEquals(18f, splitLandscape.horizontalPaddingDp, 1e-4f)
        assertEquals(8f, splitLandscape.rowBleedDp, 1e-4f)
        assertEquals(10f, splitLandscape.listHorizontalPaddingDp, 1e-4f)
        assertEquals(
            "Outer 10dp spacing + 10dp list inset + 8dp row bleed aligns at 28dp",
            NOW_PLAYING_HORIZONTAL_PADDING.value,
            NOW_PLAYING_LANDSCAPE_OUTER_END_PADDING.value +
                splitLandscape.listHorizontalPaddingDp +
                splitLandscape.rowBleedDp,
            1e-4f,
        )

        val compactLandscape = computeQueueHorizontalMetrics(12.dp)
        assertEquals(12f, compactLandscape.horizontalPaddingDp, 1e-4f)
        assertEquals(10f, compactLandscape.listHorizontalPaddingDp, 1e-4f)
        assertEquals(2f, compactLandscape.rowBleedDp, 1e-4f)
        assertEquals(
            12f,
            compactLandscape.listHorizontalPaddingDp + compactLandscape.rowBleedDp,
            1e-4f,
        )
    }

    @Test
    fun `narrow zero and negative horizontal padding clamp safely with at least 10dp clip clearance`() {
        for (input in listOf(-12f, -1f, 0f, 4f, 9.9f, 10f)) {
            val metrics = computeQueueHorizontalMetrics(input)
            assertTrue(
                "listHorizontalPaddingDp must be >= 10dp for input=$input",
                metrics.listHorizontalPaddingDp >= NOW_PLAYING_QUEUE_MIN_LIST_HORIZONTAL_PADDING_DP,
            )
            assertEquals(10f, metrics.listHorizontalPaddingDp, 1e-4f)
            assertEquals(0f, metrics.rowBleedDp, 1e-4f)
            assertEquals(
                NOW_PLAYING_QUEUE_TRACK_COVER_SIZE_DP + NOW_PLAYING_QUEUE_TRACK_CONTENT_GAP_DP,
                metrics.trackDividerStartIndentDp,
                1e-4f,
            )
            assertEquals(
                NOW_PLAYING_QUEUE_HISTORY_COVER_SIZE_DP + NOW_PLAYING_QUEUE_HISTORY_CONTENT_GAP_DP,
                metrics.historyDividerStartIndentDp,
                1e-4f,
            )
        }
    }

    @Test
    fun `stationary alignment holds across all horizontal paddings at or above 10dp`() {
        val samplePaddings = listOf(10f, 11f, 12f, 15f, 18f, 20f, 24f, 28f, 36f, 48f)
        for (pad in samplePaddings) {
            val metrics = computeQueueHorizontalMetrics(pad)
            assertTrue(metrics.listHorizontalPaddingDp >= NOW_PLAYING_QUEUE_MIN_LIST_HORIZONTAL_PADDING_DP)
            assertTrue(metrics.rowBleedDp in 0f..NOW_PLAYING_QUEUE_DEFAULT_ROW_BLEED_DP)
            assertEquals(
                "listHorizontalPadding + rowBleed must equal horizontalPadding=$pad",
                pad,
                metrics.listHorizontalPaddingDp + metrics.rowBleedDp,
                1e-4f,
            )
        }
    }

    @Test
    fun `listHorizontalPadding strictly exceeds 1_025x drag lift side overflow across phone and tablet widths`() {
        // Portrait phones and foldables (28dp horizontal padding -> 20dp listHorizontalPadding)
        val portraitMetrics = computeQueueHorizontalMetrics(NOW_PLAYING_HORIZONTAL_PADDING)
        val portraitScreenWidthsDp = listOf(320f, 360f, 390f, 412f, 430f, 480f, 600f, 720f)
        for (screenWidth in portraitScreenWidthsDp) {
            val rowWidth = screenWidth - 2f * portraitMetrics.listHorizontalPaddingDp
            val sideOverflow = computeQueueDragScaleSideOverflowDp(rowWidth)
            assertEquals(0.0125f * rowWidth, sideOverflow, 1e-4f)
            assertTrue(
                "Portrait screen=$screenWidth: listHorizontalPadding=${portraitMetrics.listHorizontalPaddingDp} " +
                    "must exceed drag side overflow=$sideOverflow",
                portraitMetrics.listHorizontalPaddingDp > sideOverflow,
            )
        }

        // Landscape split-pane right queue column across phones, foldables, and tablets
        val landscapeMetrics = computeQueueHorizontalMetrics(NOW_PLAYING_LANDSCAPE_QUEUE_HORIZONTAL_PADDING)
        val compactLandscapeMetrics = computeQueueHorizontalMetrics(12f)
        val landscapeQueuePaneWidthsDp = listOf(320f, 380f, 440f, 520f, 600f, 680f, 760f)
        for (paneWidth in landscapeQueuePaneWidthsDp) {
            for (metrics in listOf(landscapeMetrics, compactLandscapeMetrics)) {
                val rowWidth = paneWidth - 2f * metrics.listHorizontalPaddingDp
                val sideOverflow = computeQueueDragScaleSideOverflowDp(rowWidth)
                assertEquals(0.0125f * rowWidth, sideOverflow, 1e-4f)
                assertTrue(
                    "Landscape pane=$paneWidth (pad=${metrics.horizontalPaddingDp}): " +
                        "listHorizontalPadding=${metrics.listHorizontalPaddingDp} must exceed drag side overflow=$sideOverflow",
                    metrics.listHorizontalPaddingDp > sideOverflow,
                )
            }
        }
    }
}
