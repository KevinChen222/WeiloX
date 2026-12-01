package com.amplayer.navidrome.core.contextmenu

import com.amplayer.navidrome.core.designsystem.theme.AmMotionConfig
import com.amplayer.navidrome.core.jelly.JellyBloomConfig
import com.amplayer.navidrome.core.jelly.JellyBloomOverlayTransition
import com.amplayer.navidrome.core.jelly.JellyOverlayTransition
import com.amplayer.navidrome.core.jelly.JellyTransitionPhase
import kotlinx.collections.immutable.persistentListOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ContextMenuTransitionTest {

    @Test
    fun defaultTransition_preservesAnchoredAndUnanchoredGeometry() {
        val anchoredStart = DefaultContextMenuTransition.computeFrame(
            ContextMenuTransitionContext(
                rawProgress = 0f,
                phase = JellyTransitionPhase.OPENING,
                isAnchored = true,
                flipUpward = false,
                defaultPivotX = 0.85f,
                defaultPivotY = 0.1f,
                densityPxPerDp = 3f,
                reducedMotion = false,
            ),
        )
        assertEquals(0.84f, anchoredStart.scaleX, 0.001f)
        assertEquals(0.84f, anchoredStart.scaleY, 0.001f)
        assertEquals(0f, anchoredStart.translationYPx, 0.001f)
        assertEquals(1f, anchoredStart.backdropRecedeScale, 0.001f)
        assertEquals(0f, anchoredStart.backdropBlurFraction, 0.001f)

        val unanchoredStart = DefaultContextMenuTransition.computeFrame(
            ContextMenuTransitionContext(
                rawProgress = 0f,
                phase = JellyTransitionPhase.OPENING,
                isAnchored = false,
                flipUpward = true,
                defaultPivotX = 0.5f,
                defaultPivotY = 1f,
                densityPxPerDp = 3f,
                reducedMotion = false,
            ),
        )
        assertEquals(0.86f, unanchoredStart.scaleX, 0.001f)
        assertEquals(36f, unanchoredStart.translationYPx, 0.001f)

        val settled = DefaultContextMenuTransition.computeFrame(
            ContextMenuTransitionContext(
                rawProgress = 1f,
                phase = JellyTransitionPhase.OPENING,
                isAnchored = true,
                flipUpward = false,
                defaultPivotX = 0.85f,
                defaultPivotY = 0.1f,
                densityPxPerDp = 3f,
                reducedMotion = false,
            ),
        )
        assertEquals(1f, settled.scaleX, 0.001f)
        assertEquals(1f, settled.alpha, 0.001f)
        assertEquals(0f, settled.backdropBlurFraction, 0.001f)
        assertEquals(1f, settled.backdropRecedeScale, 0.001f)
        assertEquals(1f, settled.glassOpticsWeight, 0.001f)
    }

    @Test
    fun jellyBloomTransition_couplesElasticOvershootWithGlassOpticsAndContentReveal() {
        val transition = JellyBloomContextMenuTransition(JellyBloomConfig.Default)

        val openStart = transition.computeFrame(
            ContextMenuTransitionContext(
                rawProgress = 0f,
                phase = JellyTransitionPhase.OPENING,
                isAnchored = true,
                flipUpward = false,
                defaultPivotX = 0.9f,
                defaultPivotY = 0.05f,
                densityPxPerDp = 3f,
                reducedMotion = false,
            ),
        )
        assertEquals(0f, openStart.glassOpticsWeight, 0.001f)
        assertEquals(0f, openStart.contentAlpha, 0.001f)
        assertTrue(openStart.scaleX < 0.7f && openStart.scaleY < openStart.scaleX)

        val openOvershoot = transition.computeFrame(
            ContextMenuTransitionContext(
                rawProgress = 1.07f,
                phase = JellyTransitionPhase.OPENING,
                isAnchored = true,
                flipUpward = false,
                defaultPivotX = 0.9f,
                defaultPivotY = 0.05f,
                densityPxPerDp = 3f,
                reducedMotion = false,
            ),
        )
        assertTrue("Elastic bloom overshoot should bulge slightly past 1f", openOvershoot.scaleX > 1f)
        assertTrue("Elastic bloom overshoot should bulge slightly past 1f", openOvershoot.scaleY > 1f)
        assertEquals(1f, openOvershoot.glassOpticsWeight, 0.001f)
        assertEquals(1f, openOvershoot.contentAlpha, 0.001f)
        assertEquals(0.96f, openOvershoot.backdropRecedeScale, 0.001f)

        val openSpec = transition.openAnimationSpec(timeScale = 0.5f, motionConfig = AmMotionConfig.Default)
        val closeSpec = transition.closeAnimationSpec(timeScale = 0.5f, motionConfig = AmMotionConfig.Default)
        assertTrue(openSpec is androidx.compose.animation.core.SpringSpec<*>)
        assertTrue(closeSpec is androidx.compose.animation.core.SpringSpec<*>)
    }

    @Test
    fun contextMenuState_acceptsLayer0JellyOverlayTransitionWithoutContextMenuCoupling() {
        val state = AmContextMenuState()
        val pureLayer0: JellyOverlayTransition = JellyBloomOverlayTransition()

        state.show(
            header = AmContextMenuHeader(title = "GUTS"),
            actions = persistentListOf(),
            transition = pureLayer0,
            onAction = {},
        )
        assertSame(pureLayer0, state.currentRequest?.transition)

        val custom = JellyBloomContextMenuTransition()
        state.show(
            header = AmContextMenuHeader(title = "Bloom"),
            actions = persistentListOf(),
            transition = custom,
            onAction = {},
        )
        assertSame(custom, state.currentRequest?.transition)

        state.show(
            header = AmContextMenuHeader(title = "Default"),
            actions = persistentListOf(),
            onAction = {},
        )
        assertNull(state.currentRequest?.transition)
    }

    @Test
    fun contextMenuState_separatesNormalAnimatedDismissFromImmediateTeardown() {
        val state = AmContextMenuState()
        assertFalse(state.isVisible)
        assertFalse(state.isOverlayMounted)
        assertFalse(state.isOverlayActive)
        assertEquals(0L, state.immediateDismissEpoch)

        // Calling dismissImmediately while completely idle is a clean no-op
        state.dismissImmediately()
        assertEquals(0L, state.immediateDismissEpoch)

        // Normal dismiss keeps isOverlayActive = true until LiquidMenuOverlayHost reports collapse finished
        state.show(
            actions = persistentListOf(AmContextMenuAction(id = "fav", label = "喜爱")),
            onAction = {},
        )
        assertTrue(state.isVisible)
        assertTrue(state.isOverlayMounted)
        assertTrue(state.isOverlayActive)

        state.dismiss()
        assertFalse(state.isVisible)
        assertTrue("Backdrop/overlay stays active during absorb-back animation", state.isOverlayMounted)
        assertTrue(state.isOverlayActive)
        assertEquals(0L, state.immediateDismissEpoch)

        // Mid-collapse immediate teardown (e.g. player sheet starts collapsing while menu is closing)
        state.dismissImmediately()
        assertFalse(state.isVisible)
        assertFalse(state.isOverlayMounted)
        assertFalse(state.isOverlayActive)
        assertEquals(1L, state.immediateDismissEpoch)

        // Open again -> immediate teardown directly from open state (e.g. Go-To Album)
        state.show(
            actions = persistentListOf(AmContextMenuAction(id = "goto_album", label = "前往专辑")),
            onAction = {},
        )
        assertTrue(state.isVisible)
        assertTrue(state.isOverlayActive)
        state.dismissImmediately()
        assertFalse(state.isVisible)
        assertFalse(state.isOverlayMounted)
        assertFalse(state.isOverlayActive)
        assertEquals(2L, state.immediateDismissEpoch)

        // Normal collapse completion callback clears overlay active state without bumping immediate epoch
        state.show(
            actions = persistentListOf(AmContextMenuAction(id = "share", label = "共享")),
            onAction = {},
        )
        state.dismiss()
        state.updateOverlayMounted(false)
        assertFalse(state.isVisible)
        assertFalse(state.isOverlayMounted)
        assertFalse(state.isOverlayActive)
        assertEquals(2L, state.immediateDismissEpoch)
    }
}
