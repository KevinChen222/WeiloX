package com.amplayer.navidrome.ui.navigation

import androidx.compose.animation.core.SpringSpec
import androidx.compose.runtime.MonotonicFrameClock
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IosParallaxSlideBackTest {

    private class SteppingFrameClock(
        private val frameStepNanos: Long = 8_333_333L,
    ) : MonotonicFrameClock {
        private var currentNanos: Long = 0L

        override suspend fun <R> withFrameNanos(onFrame: (frameTimeNanos: Long) -> R): R {
            currentNanos += frameStepNanos
            return onFrame(currentNanos)
        }
    }

    @Test
    fun slideCoverIsContinuousAcrossPushPopReversalAndInteractiveDrag() {
        val root = "artist:root"
        val songs = "section_all:songs"

        // Settled root -> 0f
        assertEquals(
            0f,
            computeIosParallaxSlideCover(
                retainKey = root,
                activeKey = root,
                outgoingKey = null,
                mode = NavTransitionMode.ROOT_FADE,
                isTransitioning = false,
                transitionProgress = 1f,
                isInteractiveSlideBackActive = false,
                interactiveDragFraction = 0f,
            ),
            1e-4f,
        )

        // PUSH root -> songs: 0f -> 0.42f -> 1f
        for (p in listOf(0f, 0.42f, 1f)) {
            assertEquals(
                p,
                computeIosParallaxSlideCover(
                    retainKey = root,
                    activeKey = songs,
                    outgoingKey = root,
                    mode = NavTransitionMode.PUSH,
                    isTransitioning = true,
                    transitionProgress = p,
                    isInteractiveSlideBackActive = false,
                    interactiveDragFraction = 0f,
                ),
                1e-4f,
            )
        }

        // Settled songs -> 1f
        assertEquals(
            1f,
            computeIosParallaxSlideCover(
                retainKey = root,
                activeKey = songs,
                outgoingKey = null,
                mode = NavTransitionMode.PUSH,
                isTransitioning = false,
                transitionProgress = 1f,
                isInteractiveSlideBackActive = false,
                interactiveDragFraction = 0f,
            ),
            1e-4f,
        )

        // Interactive right-swipe from settled songs at dragFraction = 0.45f -> cover = 0.55f
        val dragFraction = 0.45f
        val dragCover = computeIosParallaxSlideCover(
            retainKey = root,
            activeKey = songs,
            outgoingKey = null,
            mode = NavTransitionMode.PUSH,
            isTransitioning = false,
            transitionProgress = 1f,
            isInteractiveSlideBackActive = true,
            interactiveDragFraction = dragFraction,
        )
        assertEquals(0.55f, dragCover, 1e-4f)

        // Commit POP seeded with pendingStartProgress = 0.45f -> exact C0 cover match (0.55f)
        val popCover = computeIosParallaxSlideCover(
            retainKey = root,
            activeKey = root,
            outgoingKey = songs,
            mode = NavTransitionMode.POP,
            isTransitioning = true,
            transitionProgress = dragFraction,
            isInteractiveSlideBackActive = false,
            interactiveDragFraction = 0f,
        )
        assertEquals(dragCover, popCover, 1e-4f)

        // POP completes at p = 1f -> 0f
        assertEquals(
            0f,
            computeIosParallaxSlideCover(
                retainKey = root,
                activeKey = root,
                outgoingKey = songs,
                mode = NavTransitionMode.POP,
                isTransitioning = true,
                transitionProgress = 1f,
                isInteractiveSlideBackActive = false,
                interactiveDragFraction = 0f,
            ),
            1e-4f,
        )

        // Null retainKey always returns 0f
        assertEquals(
            0f,
            computeIosParallaxSlideCover(
                retainKey = null,
                activeKey = songs,
                outgoingKey = root,
                mode = NavTransitionMode.PUSH,
                isTransitioning = true,
                transitionProgress = 0.5f,
                isInteractiveSlideBackActive = false,
                interactiveDragFraction = 0f,
            ),
            1e-4f,
        )
    }

    @Test
    fun interactiveSlideBackGeometryMatchesPopLayerEquationsAtCommitBoundary() {
        val width = 1080f
        for (d in listOf(0f, 0.25f, 0.45f, 0.80f, 1f)) {
            assertEquals(width * d, computeInteractiveSlideTopTranslationX(width, d), 1e-3f)
            assertEquals(-(width * 0.24f) * (1f - d), computeInteractiveSlideUnderlayTranslationX(width, d), 1e-3f)
            assertEquals(((1f - d) * 0.16f).coerceIn(0f, 0.16f), computeInteractiveSlideUnderlayScrimAlpha(d), 1e-4f)
            assertEquals((1f - d).coerceIn(0f, 1f), computeInteractiveSlideEdgeShadowAlpha(d), 1e-4f)
        }
        assertEquals(0f, computeInteractiveSlideTopTranslationX(Float.NaN, 0.5f), 1e-4f)
        assertEquals(-(width * 0.24f), computeInteractiveSlideUnderlayTranslationX(width, Float.NaN), 1e-3f)
    }

    @Test
    fun shouldCommitInteractiveSlideBackHonorsDistanceFlickAndCancelVelocity() {
        val commitVel = 800f
        val cancelVel = 800f

        // Short slow drag cancels
        assertFalse(shouldCommitInteractiveSlideBack(0.15f, 120f, commitVel, cancelVel))
        // Past distance threshold commits when not flicking left
        assertTrue(shouldCommitInteractiveSlideBack(0.40f, 0f, commitVel, cancelVel))
        assertTrue(shouldCommitInteractiveSlideBack(0.40f, -200f, commitVel, cancelVel))
        // Fast left flick cancels even past distance threshold
        assertFalse(shouldCommitInteractiveSlideBack(0.55f, -900f, commitVel, cancelVel))
        // Fast right flick commits even on short drag
        assertTrue(shouldCommitInteractiveSlideBack(0.08f, 950f, commitVel, cancelVel))
        // Zero / non-finite drag never commits
        assertFalse(shouldCommitInteractiveSlideBack(0f, 1200f, commitVel, cancelVel))
        assertFalse(shouldCommitInteractiveSlideBack(Float.NaN, 1200f, commitVel, cancelVel))
    }

    @Test
    fun retainedPopSkipsFirstFrameDeferWhilePushStillDefers() {
        val root = "artist:root"
        val songs = "section_all:songs"
        assertFalse(shouldDeferFirstFrameForRetainedPop(NavTransitionMode.POP, 0f, root, root))
        assertTrue(shouldDeferFirstFrameForRetainedPop(NavTransitionMode.PUSH, 0f, root, songs))
        assertFalse(shouldDeferFirstFrameForRetainedPop(NavTransitionMode.PUSH, 0.25f, root, songs))
        assertTrue(shouldDeferFirstFrameForRetainedPop(NavTransitionMode.POP, 0f, null, root))
        assertTrue(shouldDeferFirstFrameForRetainedPop(NavTransitionMode.POP, 0f, root, songs))
    }

    @Test
    fun navStateSeedsPopProgressAndVelocityFromInteractiveSlideBackCommit() {
        val navState = IosNavTransitionState(initialState = "artist:root", initialKey = "artist:root")
        navState.onTargetChanged(
            nextState = "section_all:songs",
            nextKey = "section_all:songs",
            isRootSwitch = false,
            isForward = true,
            currentProgress = 1f,
        )
        navState.onTransitionFinished(navState.transitionVersion)

        val started = navState.onTargetChanged(
            nextState = "artist:root",
            nextKey = "artist:root",
            isRootSwitch = false,
            isForward = false,
            currentProgress = 1f,
            forcedStartProgress = 0.44f,
            forcedInitialVelocity = 1.6f,
        )
        assertTrue(started)
        assertEquals(NavTransitionMode.POP, navState.mode)
        assertEquals(0.44f, navState.pendingStartProgress, 1e-4f)
        assertEquals(1.6f, navState.pendingInitialVelocity, 1e-4f)

        // Subsequent non-seeded PUSH resets pendingInitialVelocity to 0f
        navState.onTransitionFinished(navState.transitionVersion)
        navState.onTargetChanged(
            nextState = "section_all:songs",
            nextKey = "section_all:songs",
            isRootSwitch = false,
            isForward = true,
            currentProgress = 1f,
        )
        assertEquals(0f, navState.pendingStartProgress, 1e-4f)
        assertEquals(0f, navState.pendingInitialVelocity, 1e-4f)
    }

    @Test
    fun interactiveSlideBackStateHandlesCommitSeedAndCancelLifecycle() = runTest {
        val state = IosInteractiveSlideBackState()
        assertFalse(state.isActive)
        assertEquals(0f, state.currentDragFraction, 1e-4f)

        val epoch = state.beginDrag(predictive = false)
        assertTrue(state.isActive)
        assertTrue(state.isDragging)
        state.updateDrag(epoch, 0.48f)
        assertEquals(0.48f, state.currentDragFraction, 1e-4f)

        state.latchCommit(startProgress = 0.48f, initialVelocity = 1.25f)
        state.finishCommit(epoch)
        assertFalse(state.isActive)
        assertEquals(0f, state.currentDragFraction, 1e-4f)

        val seed = state.consumeCommitSeed()
        assertNotNull(seed)
        assertEquals(0.48f, seed!!.startProgress, 1e-4f)
        assertEquals(1.25f, seed.initialVelocity, 1e-4f)
        assertNull(state.consumeCommitSeed())

        val epoch2 = state.beginDrag(predictive = true)
        state.updateDrag(epoch2, 0.20f)
        withContext(SteppingFrameClock()) {
            state.cancelWithSpring(
                epoch = epoch2,
                initialVelocity = 0f,
                springSpec = SpringSpec(dampingRatio = 1f, stiffness = 1_000f),
            )
        }
        assertFalse(state.isActive)
        assertFalse(state.isDragging)
        assertEquals(0f, state.currentDragFraction, 1e-4f)
    }
}
