package com.amplayer.navidrome.ui.navigation

import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.ui.geometry.Rect
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.ui.LibrarySubPage
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class AnchorPredictiveBackStateTest {

    private class ManualFrameClock : MonotonicFrameClock {
        private var frameTimeNanos: Long = 1_000_000_000L
        private val waiters = ArrayDeque<Pair<CancellableContinuation<Any?>, (Long) -> Any?>>()

        override suspend fun <R> withFrameNanos(onFrame: (frameTimeNanos: Long) -> R): R =
            suspendCancellableCoroutine { cont ->
                @Suppress("UNCHECKED_CAST")
                val entry = (cont as CancellableContinuation<Any?>) to (onFrame as (Long) -> Any?)
                waiters.addLast(entry)
                cont.invokeOnCancellation { waiters.remove(entry) }
            }

        fun advanceFrame(deltaMs: Long = 8L) {
            frameTimeNanos += deltaMs * 1_000_000L
            val batch = ArrayList<Pair<CancellableContinuation<Any?>, (Long) -> Any?>>(waiters.size)
            while (waiters.isNotEmpty()) {
                batch.add(waiters.removeFirst())
            }
            for ((cont, cb) in batch) {
                if (cont.isActive) {
                    cont.resume(cb(frameTimeNanos))
                }
            }
        }

        fun advanceFrames(count: Int, deltaMs: Long = 8L) {
            repeat(count) { advanceFrame(deltaMs) }
        }
    }

    private val playlistA = AnchorCardKey.Playlist(ServerId("srv-1"), "pl-a")
    private val dailyRecs = AnchorCardKey.Playlist(ServerId("srv-1"), "pl-hero")
    private val albumsCategory = AnchorCardKey.LibraryCategory(LibrarySubPage.ALL_ALBUMS)

    private fun sampleCommitStart(key: AnchorCardKey): AnchorPredictiveBackState.PredictiveCommitStart =
        AnchorPredictiveBackState.PredictiveCommitStart(
            key = key,
            startRect = Rect(48f, 180f, 960f, 1920f),
            startCornerDp = 28f,
            startUnderlayExpand = 0.68f,
        )

    @Test
    fun fullLifecycleCoversClampedDragCancelSpringRecoveryAndCommitLatch() {
        val clock = ManualFrameClock()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined + clock)
        try {
            val state = AnchorPredictiveBackState<String>()
            assertFalse(state.isActive)
            assertFalse(state.isDragging)
            assertNull(state.previewUnderlayState)
            assertNull(state.activeAnchorKey)
            assertEquals(0f, state.liveDragProgress, 1e-5f)
            assertEquals(0f, state.progressAnim.value, 1e-5f)
            assertEquals(0f, state.dragOffsetYPx, 1e-5f)
            assertEquals(0f, state.currentProgress, 1e-5f)

            val epoch1 = state.beginGesture(underlayState = "home", anchorKey = playlistA)
            assertTrue(state.isActive)
            assertTrue(state.isDragging)
            assertEquals("home", state.previewUnderlayState)
            assertEquals(playlistA, state.activeAnchorKey)
            assertEquals(0f, state.currentProgress, 1e-5f)

            // Drag progress clamps strictly to [0f, 1f].
            state.updateGesture(progress = -0.35f, swipeEdge = 0, dragOffsetYPx = 12f)
            assertEquals(0f, state.liveDragProgress, 1e-5f)
            assertEquals(0f, state.currentProgress, 1e-5f)

            state.updateGesture(progress = 1.75f, swipeEdge = 1, dragOffsetYPx = -16f)
            assertEquals(1f, state.liveDragProgress, 1e-5f)
            assertEquals(1f, state.currentProgress, 1e-5f)

            state.updateGesture(progress = 0.48f, swipeEdge = 1, dragOffsetYPx = -24f)
            assertEquals(1, state.swipeEdge)
            assertEquals(-24f, state.dragOffsetYPx, 1e-5f)
            assertEquals(0.48f, state.liveDragProgress, 1e-5f)
            assertEquals(0.48f, state.currentProgress, 1e-5f)
            assertEquals(0f, state.progressAnim.value, 1e-5f)

            // Cancel via spring: Frame 0 snaps progressAnim before clearing isDragging.
            state.scheduleCancelWithSpring(scope = scope, epoch = epoch1, slowMotionFactor = 1f)
            assertFalse(state.isDragging)
            assertTrue(state.isActive)
            assertEquals(0.48f, state.progressAnim.value, 1e-5f)
            assertEquals(0.48f, state.currentProgress, 1e-5f)

            clock.advanceFrames(3)
            assertTrue(state.isActive)
            assertEquals(state.progressAnim.value, state.currentProgress, 1e-5f)
            assertTrue(state.currentProgress < 0.48f)

            clock.advanceFrames(140)
            assertFalse(state.isActive)
            assertFalse(state.isDragging)
            assertNull(state.previewUnderlayState)
            assertNull(state.activeAnchorKey)
            assertEquals(0f, state.liveDragProgress, 1e-5f)
            assertEquals(0f, state.progressAnim.value, 1e-5f)
            assertEquals(0f, state.dragOffsetYPx, 1e-5f)

            // Commit path preserves latched commit start until consumed by incoming collapse.
            val epoch2 = state.beginGesture(underlayState = "library", anchorKey = albumsCategory)
            state.updateGesture(progress = 0.62f, swipeEdge = 0, dragOffsetYPx = 10f)
            val commitStart = sampleCommitStart(albumsCategory)
            state.latchCommitStart(commitStart)
            state.finishCommit(epoch2)
            assertFalse(state.isActive)
            assertFalse(state.isDragging)
            assertNull(state.previewUnderlayState)
            assertNull(state.activeAnchorKey)
            assertEquals(0f, state.liveDragProgress, 1e-5f)
            assertEquals(0f, state.dragOffsetYPx, 1e-5f)
            assertEquals(commitStart, state.consumeCommitStart(albumsCategory))
            assertNull(state.consumeCommitStart(albumsCategory))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun oldEpochCancelSpringCompletionNeverMutatesNextActiveGesture() {
        val clock = ManualFrameClock()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined + clock)
        try {
            // Case A: scheduleCancelWithSpring interrupted mid-flight by beginGesture.
            val scheduledState = AnchorPredictiveBackState<String>()
            val epoch1 = scheduledState.beginGesture(underlayState = "underlay_1", anchorKey = playlistA)
            scheduledState.updateGesture(progress = 0.55f, swipeEdge = 0, dragOffsetYPx = 30f)
            scheduledState.scheduleCancelWithSpring(scope = scope, epoch = epoch1, slowMotionFactor = 1f)
            val anim1 = scheduledState.progressAnim
            clock.advanceFrames(2)
            assertTrue(scheduledState.currentProgress > 0.05f)

            val epoch2 = scheduledState.beginGesture(underlayState = "underlay_2", anchorKey = dailyRecs)
            assertTrue(epoch2 > epoch1)
            assertNotSame(anim1, scheduledState.progressAnim)
            val anim2 = scheduledState.progressAnim
            scheduledState.updateGesture(progress = 0.62f, swipeEdge = 1, dragOffsetYPx = -45f)

            // Stale epoch calls must be complete no-ops.
            scheduledState.scheduleCancelWithSpring(scope = scope, epoch = epoch1, slowMotionFactor = 1f)
            clock.advanceFrames(140)

            assertTrue(scheduledState.isActive)
            assertTrue(scheduledState.isDragging)
            assertEquals("underlay_2", scheduledState.previewUnderlayState)
            assertEquals(dailyRecs, scheduledState.activeAnchorKey)
            assertEquals(0.62f, scheduledState.liveDragProgress, 1e-5f)
            assertEquals(-45f, scheduledState.dragOffsetYPx, 1e-5f)
            assertSame(anim2, scheduledState.progressAnim)
            assertEquals(0f, scheduledState.progressAnim.value, 1e-5f)

            // Case B: direct concurrent cancelWithSpring(epoch1) running to completion after epoch2 starts.
            val concurrentState = AnchorPredictiveBackState<String>()
            val directEpoch1 = concurrentState.beginGesture(underlayState = "underlay_a", anchorKey = playlistA)
            concurrentState.updateGesture(progress = 0.58f, swipeEdge = 0, dragOffsetYPx = 22f)
            val directAnim1 = concurrentState.progressAnim
            val oldSpringJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
                concurrentState.cancelWithSpring(epoch = directEpoch1, slowMotionFactor = 1f)
            }
            clock.advanceFrames(2)
            assertTrue(oldSpringJob.isActive)

            val directEpoch2 = concurrentState.beginGesture(underlayState = "underlay_b", anchorKey = albumsCategory)
            assertNotSame(directAnim1, concurrentState.progressAnim)
            val directAnim2 = concurrentState.progressAnim
            concurrentState.updateGesture(progress = 0.73f, swipeEdge = 1, dragOffsetYPx = 18f)

            // Let oldSpringJob finish its animateTo(0f) on directAnim1 after directEpoch2 is active.
            clock.advanceFrames(160)
            assertTrue(oldSpringJob.isCompleted)
            assertFalse(oldSpringJob.isCancelled)

            assertTrue(concurrentState.isActive)
            assertTrue(concurrentState.isDragging)
            assertEquals("underlay_b", concurrentState.previewUnderlayState)
            assertEquals(albumsCategory, concurrentState.activeAnchorKey)
            assertEquals(0.73f, concurrentState.liveDragProgress, 1e-5f)
            assertEquals(18f, concurrentState.dragOffsetYPx, 1e-5f)
            assertSame(directAnim2, concurrentState.progressAnim)
            assertEquals(0f, concurrentState.progressAnim.value, 1e-5f)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun cancelRestartCommitAndImmediateReEnterIsolateAnimatableAndEpochs() {
        val clock = ManualFrameClock()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined + clock)
        try {
            val state = AnchorPredictiveBackState<String>()
            val epoch1 = state.beginGesture(underlayState = "home", anchorKey = playlistA)
            state.updateGesture(progress = 0.50f, swipeEdge = 0, dragOffsetYPx = -12f)
            state.scheduleCancelWithSpring(scope = scope, epoch = epoch1, slowMotionFactor = 1f)
            val cancellingAnim = state.progressAnim
            clock.advanceFrames(3)
            assertTrue(state.isActive)
            assertTrue(state.currentProgress > 0.05f)

            // Restart a new gesture mid-cancel: isolates Animatable and resets progress to 0f.
            val epoch2 = state.beginGesture(underlayState = "home", anchorKey = playlistA)
            assertTrue(epoch2 > epoch1)
            assertNotSame(cancellingAnim, state.progressAnim)
            val restartedAnim = state.progressAnim
            assertTrue(state.isActive)
            assertTrue(state.isDragging)
            assertEquals(0f, state.currentProgress, 1e-5f)

            state.updateGesture(progress = 0.68f, swipeEdge = 0, dragOffsetYPx = 14f)
            val commitStart = sampleCommitStart(playlistA)
            state.latchCommitStart(commitStart)
            state.finishCommit(epoch2)

            assertFalse(state.isActive)
            assertFalse(state.isDragging)
            assertEquals(0f, state.currentProgress, 1e-5f)
            assertEquals(0f, state.progressAnim.value, 1e-5f)
            assertEquals(commitStart, state.consumeCommitStart(playlistA))

            // Immediate re-enter reuses the settled zero Animatable under a fresh epoch.
            val epoch3 = state.beginGesture(underlayState = "home", anchorKey = dailyRecs)
            assertTrue(epoch3 > epoch2)
            assertSame(restartedAnim, state.progressAnim)
            assertTrue(state.isActive)
            assertTrue(state.isDragging)
            assertEquals(dailyRecs, state.activeAnchorKey)
            assertEquals(0f, state.currentProgress, 1e-5f)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun commitStartKeyOwnershipClearPendingAndClearImmediatelyEnforceBoundaries() {
        val state = AnchorPredictiveBackState<String>()
        val playlistStart = sampleCommitStart(playlistA)

        // Mismatched key returns null AND discards the stale latch.
        state.latchCommitStart(playlistStart)
        assertNull(state.consumeCommitStart(dailyRecs))
        assertNull(state.consumeCommitStart(playlistA))

        // Matching key after finishCommit returns exact latch once and null on second read.
        val epoch1 = state.beginGesture(underlayState = "home", anchorKey = playlistA)
        state.updateGesture(progress = 0.44f, swipeEdge = 0, dragOffsetYPx = 8f)
        state.latchCommitStart(playlistStart)
        state.finishCommit(epoch1)
        assertEquals(playlistStart, state.consumeCommitStart(playlistA))
        assertNull(state.consumeCommitStart(playlistA))

        // clearPendingCommitStart drops only pendingCommitStart without touching active gesture.
        val epoch2 = state.beginGesture(underlayState = "library", anchorKey = albumsCategory)
        state.updateGesture(progress = 0.37f, swipeEdge = 1, dragOffsetYPx = -19f)
        state.latchCommitStart(sampleCommitStart(albumsCategory))
        state.clearPendingCommitStart()
        assertNull(state.consumeCommitStart(albumsCategory))
        assertTrue(state.isActive)
        assertTrue(state.isDragging)
        assertEquals("library", state.previewUnderlayState)
        assertEquals(albumsCategory, state.activeAnchorKey)
        assertEquals(0.37f, state.liveDragProgress, 1e-5f)
        assertEquals(-19f, state.dragOffsetYPx, 1e-5f)

        // clearImmediately drops both gesture and pendingCommitStart and invalidates older epoch.
        state.latchCommitStart(sampleCommitStart(albumsCategory))
        state.clearImmediately()
        assertFalse(state.isActive)
        assertFalse(state.isDragging)
        assertNull(state.previewUnderlayState)
        assertNull(state.activeAnchorKey)
        assertEquals(0f, state.liveDragProgress, 1e-5f)
        assertEquals(0f, state.dragOffsetYPx, 1e-5f)
        assertNull(state.consumeCommitStart(albumsCategory))

        val epoch3 = state.beginGesture(underlayState = "home", anchorKey = dailyRecs)
        assertTrue(epoch3 > epoch2)
        state.finishCommit(epoch2)
        assertTrue("Older epoch invalidated by clearImmediately must not finish new gesture", state.isActive)
    }
}
