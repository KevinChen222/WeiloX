package com.amplayer.navidrome.core.lyrics.ui

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LyricManualScrollStateTest {

    @Test
    fun initialPlaybackDoesNotBrowseOrRequestRepositioning() = runTest {
        val state = followState()
        advanceBy(10_000L)

        assertFalse(state.isBrowsing)
        assertFalse(state.isDragging)
        assertFalse(state.returnToPlaybackPending)
    }

    @Test
    fun dragReleaseWaitsFullFiveSecondsBeforeResumingAutoFollow() = runTest {
        val state = followState()
        state.onDragStarted()
        state.onDragStopped()

        advanceBy(4_999L)
        assertTrue(state.isBrowsing)
        assertFalse(state.isDragging)

        advanceBy(1L)
        assertFalse(state.isBrowsing)
        assertTrue(state.returnToPlaybackPending)
    }

    @Test
    fun flingOutlastingFiveSecondGraceResumesImmediatelyWhenFlingStops() = runTest {
        val isScrolling = MutableStateFlow(true)
        val state = followState(isScrolling)
        state.onDragStarted()
        state.onDragStopped()

        advanceBy(8_000L)
        assertTrue(state.isBrowsing)

        isScrolling.value = false
        runCurrent()
        assertFalse(state.isBrowsing)
        assertTrue(state.returnToPlaybackPending)
    }

    @Test
    fun shortFlingDoesNotRestartFiveSecondGraceTimer() = runTest {
        val isScrolling = MutableStateFlow(true)
        val state = followState(isScrolling)
        state.onDragStarted()
        state.onDragStopped()

        advanceBy(2_000L)
        isScrolling.value = false
        runCurrent()

        advanceBy(2_999L)
        assertTrue(state.isBrowsing)
        advanceBy(1L)
        assertFalse(state.isBrowsing)
    }

    @Test
    fun newDragCancelsPendingReturnTimerAndFlingWait() = runTest {
        val isScrolling = MutableStateFlow(true)
        val state = followState(isScrolling)
        state.onDragStarted()
        state.onDragStopped()
        advanceBy(5_000L)
        assertTrue(state.isBrowsing)

        // New drag begins while waiting for previous fling to settle
        state.onDragStarted()
        isScrolling.value = false
        runCurrent()
        assertTrue(state.isDragging)
        assertTrue(state.isBrowsing)

        // Holding drag never times out
        advanceBy(60_000L)
        assertTrue(state.isDragging)
        assertTrue(state.isBrowsing)

        state.onDragStopped()
        advanceBy(4_999L)
        assertTrue(state.isBrowsing)
        advanceBy(1L)
        assertFalse(state.isBrowsing)
    }

    @Test
    fun tappingLineImmediatelyResumesAutoFollowAndCancelsTimer() = runTest {
        val state = followState()
        state.onDragStarted()
        state.onDragStopped()
        advanceBy(1_500L)
        assertTrue(state.isBrowsing)

        state.onLineSelected()
        assertFalse(state.isBrowsing)
        assertTrue(state.returnToPlaybackPending)

        state.onPlaybackPositioned()
        assertFalse(state.returnToPlaybackPending)

        // Old 5s timer must not re-fire or alter state
        advanceBy(5_000L)
        assertFalse(state.isBrowsing)
        assertFalse(state.returnToPlaybackPending)
    }

    @Test
    fun tappingLineDuringManualScrollFlingImmediatelyExitsBrowsingAndEnablesAutoScroll() = runTest {
        val isScrolling = MutableStateFlow(true)
        val state = followState(isScrolling)
        state.onDragStarted()
        state.onDragStopped()
        advanceBy(500L)

        assertTrue(state.isBrowsing)
        assertFalse(
            shouldRunLyricsAutoScroll(
                isVisiblyActive = true,
                isSynced = true,
                targetIndex = 8,
                isBrowsing = state.isBrowsing,
            ),
        )

        state.onLineSelected()
        assertFalse(state.isBrowsing)
        assertTrue(state.returnToPlaybackPending)
        assertTrue(
            shouldRunLyricsAutoScroll(
                isVisiblyActive = true,
                isSynced = true,
                targetIndex = 8,
                isBrowsing = state.isBrowsing,
            ),
        )

        isScrolling.value = false
        advanceBy(6_000L)
        assertFalse(state.isBrowsing)
    }

    @Test
    fun stalePositioningCompletionDoesNotClearNewerDragReturnRequest() = runTest {
        val state = followState()
        state.onDragStarted()
        state.onDragStopped()
        advanceBy(5_000L)
        assertFalse(state.isBrowsing)

        state.onDragStarted()
        state.onPlaybackPositioned()
        assertTrue(state.isBrowsing)
        assertTrue(state.returnToPlaybackPending)

        state.onDragStopped()
        advanceBy(5_000L)
        assertFalse(state.isBrowsing)
        assertTrue(state.returnToPlaybackPending)

        state.onPlaybackPositioned()
        assertFalse(state.returnToPlaybackPending)
    }

    @Test
    fun hidingCancelsFollowAndClearsDragState() = runTest {
        val state = followState()
        state.onDragStarted()
        state.onDragStopped()
        advanceBy(4_999L)

        state.onHidden()
        advanceBy(1L)

        assertFalse(state.isDragging)
        assertFalse(state.isBrowsing)
        assertTrue(state.returnToPlaybackPending)
        state.onPlaybackPositioned()
        assertFalse(state.returnToPlaybackPending)
    }

    @Test
    fun hiddenAutoScrollGateSuppressesScrollOnHideAndResumesWhenVisiblyActive() = runTest {
        val state = followState()
        state.onDragStarted()
        state.onDragStopped()
        assertTrue(state.isBrowsing)

        // Switching away from lyrics or backgrounding calls onHidden() while isVisiblyActive == false.
        state.onHidden()
        assertFalse(state.isBrowsing)
        assertTrue(state.returnToPlaybackPending)

        // Auto-scroll MUST stay gated off while hidden/outgoing/stopped so returnToPlaybackPending
        // is preserved for re-entry instead of scrolling an invisible or exiting LazyColumn.
        assertFalse(
            shouldRunLyricsAutoScroll(
                isVisiblyActive = false,
                isSynced = true,
                targetIndex = 5,
                isBrowsing = state.isBrowsing,
            ),
        )
        assertTrue(state.returnToPlaybackPending)

        // Unsynced tracks, negative targets, and active browsing also stay gated off.
        assertFalse(shouldRunLyricsAutoScroll(isVisiblyActive = true, isSynced = false, targetIndex = 5, isBrowsing = false))
        assertFalse(shouldRunLyricsAutoScroll(isVisiblyActive = true, isSynced = true, targetIndex = -1, isBrowsing = false))
        assertFalse(shouldRunLyricsAutoScroll(isVisiblyActive = true, isSynced = true, targetIndex = 5, isBrowsing = true))

        // Once lyrics becomes visibly active again, auto-scroll unlocks and consumes the pending return.
        assertTrue(
            shouldRunLyricsAutoScroll(
                isVisiblyActive = true,
                isSynced = true,
                targetIndex = 5,
                isBrowsing = state.isBrowsing,
            ),
        )
        state.onPlaybackPositioned()
        assertFalse(state.returnToPlaybackPending)
    }

    private fun TestScope.followState(
        isScrolling: StateFlow<Boolean> = MutableStateFlow(false),
    ): LyricManualScrollState {
        val state = LyricManualScrollState()
        backgroundScope.launch {
            state.followAfterManualScroll { isScrolling.first { !it } }
        }
        runCurrent()
        return state
    }

    private fun TestScope.advanceBy(milliseconds: Long) {
        advanceTimeBy(milliseconds)
        runCurrent()
    }
}
