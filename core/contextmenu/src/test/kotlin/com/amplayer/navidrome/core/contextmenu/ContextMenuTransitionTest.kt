package com.amplayer.navidrome.core.contextmenu

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import com.amplayer.navidrome.core.designsystem.theme.AmMotionConfig
import com.amplayer.navidrome.core.jelly.JellyBloomConfig
import com.amplayer.navidrome.core.jelly.JellyBloomOverlayTransition
import com.amplayer.navidrome.core.jelly.JellyOverlayTransition
import com.amplayer.navidrome.core.jelly.JellyTransitionPhase
import kotlinx.collections.immutable.persistentListOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotSame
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

    @Test
    fun previewArtworkMorphMemoAndClipShapePingPong_preserveBitParityAndOutlineInvalidation() {
        val memo = PreviewArtworkMorphMemo()
        val squareStart = memo.resolve(
            localArtSizePx = 480f,
            sourceWidthPx = 300f,
            sourceHeightPx = 300f,
            flightProgress = 0f,
        )
        val squareMid = memo.resolve(
            localArtSizePx = 480f,
            sourceWidthPx = 300f,
            sourceHeightPx = 300f,
            flightProgress = 0.55f,
        )
        assertSame("Square source morph state is progress-invariant and reused across frames", squareStart, squareMid)
        assertEquals(
            computePreviewArtworkMorphState(480f, 300f, 300f, 0.55f),
            squareMid,
        )

        val portraitMemo = PreviewArtworkMorphMemo()
        val p0SlotA = portraitMemo.resolve(480f, 300f, 450f, 0.25f)
        val p0SlotB = portraitMemo.resolve(480.5f, 300f, 450f, 0.25f)
        assertSame(p0SlotA, portraitMemo.resolve(480f, 300f, 450f, 0.25f))
        assertSame(p0SlotB, portraitMemo.resolve(480.5f, 300f, 450f, 0.25f))
        assertEquals(computePreviewArtworkMorphState(480f, 300f, 450f, 0.25f), p0SlotA)
        assertEquals(computePreviewArtworkMorphState(480.5f, 300f, 450f, 0.25f), p0SlotB)

        val p1SlotA = portraitMemo.resolve(480f, 300f, 450f, 0.60f)
        assertEquals(computePreviewArtworkMorphState(480f, 300f, 450f, 0.60f), p1SlotA)

        val pingPong = PreviewRoundedRectShapePingPong()
        val density = Density(3f)
        val s0 = pingPong.obtain(left = 20f, top = 0f, right = 460f, bottom = 480f, cornerRadiusPx = 24f)
        val s0Repeat = pingPong.obtain(left = 20f, top = 0f, right = 460f, bottom = 480f, cornerRadiusPx = 24f)
        assertSame("Unchanged geometry reuses active slot so OutlineResolver skips rebuild", s0, s0Repeat)

        val s1 = pingPong.obtain(left = 10f, top = 0f, right = 470f, bottom = 480f, cornerRadiusPx = 28f)
        assertNotSame("Changed geometry flips ping-pong slot", s0, s1)
        assertNotEquals("Distinct identity forces Compose OutlineResolver to rebuild clip", s0, s1)

        val outline1 = s1.createOutline(Size(480f, 480f), LayoutDirection.Ltr, density)
        assertTrue(outline1 is Outline.Rounded)
        val rr = (outline1 as Outline.Rounded).roundRect
        assertEquals(10f, rr.left, 0f)
        assertEquals(0f, rr.top, 0f)
        assertEquals(470f, rr.right, 0f)
        assertEquals(480f, rr.bottom, 0f)
        assertEquals(28f, rr.topLeftCornerRadius.x, 0f)

        val s2Sharp = pingPong.obtain(left = 0f, top = 0f, right = 480f, bottom = 480f, cornerRadiusPx = 0.25f)
        assertNotEquals(s1, s2Sharp)
        val outline2 = s2Sharp.createOutline(Size(480f, 480f), LayoutDirection.Ltr, density)
        assertEquals(Outline.Rectangle(Rect(0f, 0f, 480f, 480f)), outline2)
    }
}
