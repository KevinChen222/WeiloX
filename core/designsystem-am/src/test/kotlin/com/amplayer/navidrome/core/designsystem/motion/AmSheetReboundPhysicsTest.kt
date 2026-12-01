package com.amplayer.navidrome.core.designsystem.motion

import com.amplayer.navidrome.core.designsystem.components.computeTabBarSympathyCushion
import com.amplayer.navidrome.core.designsystem.theme.AmMotionConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AmSheetReboundPhysicsTest {

    @Test
    fun `expand, collapse, and overscroll springs use slower Q-elastic underdamped parameters`() {
        val expand = AmSheetReboundPhysics.expandSpring(AmMotionConfig.Default)
        val collapse = AmSheetReboundPhysics.collapseSpring(AmMotionConfig.Default)
        val overscroll = AmSheetReboundPhysics.overscrollReboundSpring()

        assertEquals(AmJellyPhysics.ContainerExpandProfile.dampingRatio, expand.dampingRatio, 0.001f)
        assertEquals(AmJellyPhysics.ContainerExpandProfile.stiffness, expand.stiffness, 0.01f)
        assertEquals(AmJellyPhysics.ContainerCollapseProfile.dampingRatio, collapse.dampingRatio, 0.001f)
        assertEquals(AmJellyPhysics.ContainerCollapseProfile.stiffness, collapse.stiffness, 0.01f)
        assertEquals(AmJellyPhysics.PageOverscrollProfile.dampingRatio, overscroll.dampingRatio, 0.001f)
        assertEquals(AmJellyPhysics.PageOverscrollProfile.stiffness, overscroll.stiffness, 0.01f)
        assertEquals(AmJellyPhysics.MAX_SPRING_BREACH, AmSheetReboundPhysics.MAX_SPRING_OVERSHOOT, 0.001f)
    }

    @Test
    fun `drag rubber band stays linear inside 0 to 1 and damps smoothly outside bounds`() {
        assertEquals(0.42f, AmSheetReboundPhysics.applyDragRubberBand(0.42f), 0.0001f)
        val topStretched = AmSheetReboundPhysics.applyDragRubberBand(1.40f)
        assertTrue(topStretched > 1.0f && topStretched <= 1f + AmSheetReboundPhysics.MAX_DRAG_OVERSHOOT_TOP)
        val bottomStretched = AmSheetReboundPhysics.applyDragRubberBand(-0.40f)
        assertTrue(bottomStretched < 0.0f && bottomStretched >= -AmSheetReboundPhysics.MAX_DRAG_OVERSHOOT_BOTTOM)
    }

    @Test
    fun `overshoot decomposition protects clamped handoff while exposing tangible top, mini, and dock rebound`() {
        val top = AmSheetReboundPhysics.decomposeOvershoot(1.06f)
        assertEquals(1f, top.clampedProgress, 0.0001f)
        assertEquals(0.06f, top.expandOvershoot, 0.0001f)
        assertEquals(0f, top.collapseBounce, 0.0001f)

        val expandTransform = AmSheetReboundPhysics.computeSheetOvershootTransform(top.expandOvershoot)
        assertTrue(expandTransform.translationYDp < 0f)
        assertTrue(expandTransform.scaleY > 1f)
        assertTrue(expandTransform.scaleX > 1f)

        val bottom = AmSheetReboundPhysics.decomposeOvershoot(-0.06f)
        assertEquals(0f, bottom.clampedProgress, 0.0001f)
        assertEquals(0f, bottom.expandOvershoot, 0.0001f)
        assertEquals(0.06f, bottom.collapseBounce, 0.0001f)

        val landing = AmSheetReboundPhysics.computeMiniPlayerLandingRebound(-0.06f)
        assertTrue(landing.translationYDp > 0f)
        assertTrue(landing.scaleX > 1f)
        assertTrue(landing.scaleY < 1f)

        val dockSympathy = AmSheetReboundPhysics.computeDockSympathyRebound(-0.06f)
        assertTrue(dockSympathy.translationYDp > 0f)
        assertTrue(dockSympathy.scaleX > 1f)
        assertTrue(dockSympathy.scaleY < 1f)

        val dockAtRest = AmSheetReboundPhysics.computeDockSympathyRebound(0.25f)
        assertEquals(0f, dockAtRest.translationYDp, 0.0001f)
        assertEquals(1f, dockAtRest.scaleX, 0.0001f)
        assertEquals(1f, dockAtRest.scaleY, 0.0001f)
    }

    @Test
    fun `elastic pull stretch handles both positive Q-jelly pull and negative compression micro-bounce`() {
        val rest = AmSheetReboundPhysics.computeElasticPullStretch(0f)
        assertEquals(0f, rest.translationY, 0.001f)
        assertEquals(1f, rest.scaleY, 0.001f)
        assertEquals(1f, rest.scaleX, 0.001f)

        val pulled = AmSheetReboundPhysics.computeElasticPullStretch(260f)
        assertTrue(pulled.translationY > 60f)
        assertTrue(pulled.scaleY > 1.10f && pulled.scaleY <= 1.22f)
        assertTrue(pulled.scaleX < 1.0f && pulled.scaleX >= 0.94f)

        val maxPulled = AmSheetReboundPhysics.computeElasticPullStretch(5000f)
        assertTrue(maxPulled.scaleY <= 1.2201f)
        assertTrue(maxPulled.scaleX >= 1f - 0.22f * 0.24f - 0.0001f)

        val negRebound = AmSheetReboundPhysics.computeElasticPullStretch(-40f)
        assertEquals(-40f * 0.14f, negRebound.translationY, 0.01f)
        assertTrue(negRebound.scaleY < 1f && negRebound.scaleY >= 0.965f)
        assertTrue(negRebound.scaleX > 1f)

        val extremeNeg = AmSheetReboundPhysics.computeElasticPullStretch(-500f)
        assertEquals(0.965f, extremeNeg.scaleY, 0.0001f)
        assertEquals(1f + 0.035f * 0.22f, extremeNeg.scaleX, 0.0001f)
    }

    @Test
    fun `dock sympathy squeeze scales with collapse force when expanded and stays zero when dock is minimized`() {
        val gentleSqueeze = computeTabBarSympathyCushion(
            rawSheetProgress = -0.02f,
            isDockMinimized = false,
        )
        val hardSqueeze = computeTabBarSympathyCushion(
            rawSheetProgress = -0.14f,
            isDockMinimized = false,
        )
        assertTrue("Hard swipe must push dock downward more than gentle tap", hardSqueeze.translationYDp > gentleSqueeze.translationYDp * 4f)
        assertTrue("Hard swipe must compress dock vertically more than gentle tap", hardSqueeze.scaleY < gentleSqueeze.scaleY)
        assertTrue("Hard swipe must widen dock horizontally more than gentle tap", hardSqueeze.scaleX > gentleSqueeze.scaleX)

        // When dock is minimized/collapsed, rebound must NOT squeeze the dock or search button!
        val minimizedSqueeze = computeTabBarSympathyCushion(
            rawSheetProgress = -0.14f,
            isDockMinimized = true,
        )
        assertEquals(0f, minimizedSqueeze.translationYDp, 1e-5f)
        assertEquals(1f, minimizedSqueeze.scaleX, 1e-5f)
        assertEquals(1f, minimizedSqueeze.scaleY, 1e-5f)

        val compactBlendSqueeze = computeTabBarSympathyCushion(
            rawSheetProgress = -0.14f,
            compactBlend = 1f,
        )
        assertEquals(0f, compactBlendSqueeze.translationYDp, 1e-5f)
        assertEquals(1f, compactBlendSqueeze.scaleX, 1e-5f)
        assertEquals(1f, compactBlendSqueeze.scaleY, 1e-5f)

        // Even while compactBlend is mid-transition, isDockMinimized=true must force zero squeeze
        val minimizedMidBlendSqueeze = computeTabBarSympathyCushion(
            rawSheetProgress = -0.14f,
            isDockMinimized = true,
            compactBlend = 0.25f,
        )
        assertEquals(0f, minimizedMidBlendSqueeze.translationYDp, 1e-5f)
        assertEquals(1f, minimizedMidBlendSqueeze.scaleX, 1e-5f)
        assertEquals(1f, minimizedMidBlendSqueeze.scaleY, 1e-5f)
    }
}
