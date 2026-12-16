package com.amplayer.navidrome.core.designsystem.components

import androidx.compose.ui.graphics.Color
import com.amplayer.navidrome.core.designsystem.cover.CoverArtTier
import com.amplayer.navidrome.core.designsystem.cover.SubsonicCoverRequest
import com.amplayer.navidrome.core.designsystem.motion.AmSheetReboundPhysics
import com.amplayer.navidrome.core.designsystem.theme.AmDarkColors
import com.amplayer.navidrome.core.designsystem.theme.AmLightColors
import com.amplayer.navidrome.core.designsystem.theme.AmMotion
import com.amplayer.navidrome.core.designsystem.theme.AmMotionConfig
import com.amplayer.navidrome.core.designsystem.theme.ArtworkPalette
import com.amplayer.navidrome.core.designsystem.theme.toLiquidGlassPalette
import com.amplayer.navidrome.core.liquidglass.tokens.LiquidGlassTier
import com.amplayer.navidrome.core.liquidglass.tokens.ResolvedGlassEngine
import com.amplayer.navidrome.core.model.ServerId
import kotlinx.collections.immutable.persistentListOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MotionAndLiquidGlassPolishTest {

    @Test
    fun `AmTabLensMath maps drag X to continuous progress, midpoint threshold, and bounded overscroll`() {
        val width = 420f
        val pad = 10f // usable width = 400f -> 2 slots of 200f; centers at 110f and 310f

        assertEquals(0f, AmTabLensMath.computeDragProgress(110f, width, tabCount = 2, horizontalPaddingPx = pad), 1e-4f)
        assertEquals(0.5f, AmTabLensMath.computeDragProgress(210f, width, tabCount = 2, horizontalPaddingPx = pad), 1e-4f)
        assertEquals(1f, AmTabLensMath.computeDragProgress(310f, width, tabCount = 2, horizontalPaddingPx = pad), 1e-4f)

        // Midpoint crossing target resolution
        assertEquals(0, AmTabLensMath.resolveTargetIndex(0.0f, 2))
        assertEquals(0, AmTabLensMath.resolveTargetIndex(0.49f, 2))
        assertEquals(1, AmTabLensMath.resolveTargetIndex(0.51f, 2))
        assertEquals(1, AmTabLensMath.resolveTargetIndex(1.0f, 2))
        assertEquals(0, AmTabLensMath.resolveTargetIndex(-0.5f, 2))
        assertEquals(1, AmTabLensMath.resolveTargetIndex(2.5f, 2))
        assertEquals(0, AmTabLensMath.resolveTargetIndex(Float.NaN, 2))

        // Edge overscroll is monotonic and strictly bounded by DEFAULT_MAX_OVERSCROLL
        val leftOver = AmTabLensMath.computeDragProgress(-100f, width, tabCount = 2, horizontalPaddingPx = pad)
        val rightOver = AmTabLensMath.computeDragProgress(600f, width, tabCount = 2, horizontalPaddingPx = pad)
        assertTrue(leftOver < 0f && leftOver >= -AmTabLensMath.DEFAULT_MAX_OVERSCROLL - 1e-4f)
        assertTrue(rightOver > 1f && rightOver <= 1f + AmTabLensMath.DEFAULT_MAX_OVERSCROLL + 1e-4f)

        // Zero / non-finite container guard
        assertEquals(0f, AmTabLensMath.computeDragProgress(100f, 0f, tabCount = 2), 1e-4f)
        assertEquals(0f, AmTabLensMath.computeDragProgress(Float.NaN, width, tabCount = 2), 1e-4f)
    }

    @Test
    fun `AmTabLensMath computes press swell and velocity-driven liquid stretch cleanly`() {
        val rest = AmTabLensMath.computeLiquidDeformation(velocityTabsPerSec = 0f, pressFraction = 0f)
        assertEquals(1f, rest.scaleX, 1e-4f)
        assertEquals(1f, rest.scaleY, 1e-4f)
        assertEquals(0f, rest.highlightBoost, 1e-4f)

        val pressed = AmTabLensMath.computeLiquidDeformation(velocityTabsPerSec = 0f, pressFraction = 1f)
        assertEquals(AmTabLensMath.DEFAULT_PRESS_SCALE, pressed.scaleX, 1e-4f)
        assertEquals(AmTabLensMath.DEFAULT_PRESS_SCALE, pressed.scaleY, 1e-4f)
        assertTrue(pressed.highlightBoost > 0.6f)

        val gliding = AmTabLensMath.computeLiquidDeformation(velocityTabsPerSec = 6f, pressFraction = 0f)
        assertTrue("Gliding must stretch horizontally", gliding.scaleX > 1.03f)
        assertTrue("Gliding must thin slightly vertically", gliding.scaleY < 1f)
        assertTrue("Stretch remains subtle", gliding.scaleX <= 1f + AmTabLensMath.DEFAULT_MAX_STRETCH + 1e-4f)
    }

    @Test
    fun `AmMotion exposes calibrated iOS 26 spring physics tokens`() {
        assertEquals(0.88f, AmMotion.SheetExpandSpring.dampingRatio, 1e-4f)
        assertEquals(225f, AmMotion.SheetExpandSpring.stiffness, 1e-4f)

        assertEquals(0.92f, AmMotion.SheetCollapseSpring.dampingRatio, 1e-4f)
        assertEquals(250f, AmMotion.SheetCollapseSpring.stiffness, 1e-4f)

        assertEquals(0.88f, AmMotion.MeiloXSheetExpandSpring.dampingRatio, 1e-4f)
        assertEquals(92f, AmMotion.MeiloXSheetExpandSpring.stiffness, 1e-4f)

        assertEquals(0.88f, AmMotion.MeiloXSheetCollapseSpring.dampingRatio, 1e-4f)
        assertEquals(92f, AmMotion.MeiloXSheetCollapseSpring.stiffness, 1e-4f)

        assertEquals(0.98f, AmMotion.PagePushSpring.dampingRatio, 1e-4f)
        assertEquals(310f, AmMotion.PagePushSpring.stiffness, 1e-4f)

        assertEquals(0.72f, AmMotion.TabLensSpring.dampingRatio, 1e-4f)
        assertEquals(223.80f, AmMotion.TabLensSpring.stiffness, 1e-2f)

        assertEquals(1.08f, AmMotion.ContextMenuSpring.dampingRatio, 1e-4f)
        assertEquals(220f, AmMotion.ContextMenuSpring.stiffness, 1e-4f)

        assertEquals(0.92f, AmMotion.ContextMenuDismissSpring.dampingRatio, 1e-4f)
        assertEquals(200f, AmMotion.ContextMenuDismissSpring.stiffness, 1e-4f)

        assertEquals(0.72f, AmMotion.ArtworkBreathPlaySpring.dampingRatio, 1e-4f)
        assertEquals(130f, AmMotion.ArtworkBreathPlaySpring.stiffness, 1e-4f)

        assertEquals(0.88f, AmMotion.ArtworkBreathPauseSpring.dampingRatio, 1e-4f)
        assertEquals(155f, AmMotion.ArtworkBreathPauseSpring.stiffness, 1e-4f)

        assertEquals(0.62f, AmMotion.TactilePressSpring.dampingRatio, 1e-4f)
        assertEquals(815.67f, AmMotion.TactilePressSpring.stiffness, 1e-2f)

        assertEquals(0.62f, AmMotion.TactilePressReleaseSpring.dampingRatio, 1e-4f)
        assertEquals(273.40f, AmMotion.TactilePressReleaseSpring.stiffness, 1e-2f)

        assertEquals(0.86f, AmMotion.LayoutDpSpring.dampingRatio, 1e-4f)
        assertEquals(341.51f, AmMotion.LayoutDpSpring.stiffness, 1e-2f)

        assertEquals(1.00f, AmMotion.SoftFadeSpring.dampingRatio, 1e-4f)
        assertEquals(503.55f, AmMotion.SoftFadeSpring.stiffness, 1e-2f)
    }

    @Test
    fun `AmMotionConfig Default matches AmMotion constants and slowMotionFactor scales stiffness quadratically`() {
        val defaultCfg = AmMotionConfig.Default
        assertEquals(AmMotion.SheetExpandSpring.stiffness, defaultCfg.sheetExpandSpring().stiffness, 1e-4f)
        assertEquals(AmMotion.SheetExpandSpring.dampingRatio, defaultCfg.sheetExpandSpring().dampingRatio, 1e-4f)
        assertEquals(AmMotion.SheetCollapseSpring.stiffness, defaultCfg.sheetCollapseSpring().stiffness, 1e-4f)
        assertEquals(AmMotion.PagePushSpring.stiffness, defaultCfg.pagePushSpring().stiffness, 1e-4f)
        assertEquals(AmMotion.PagePushOffsetSpring.stiffness, defaultCfg.pagePushOffsetSpring().stiffness, 1e-4f)
        assertEquals(AmMotion.TabLensSpring.stiffness, defaultCfg.tabLensSpring().stiffness, 1e-4f)
        assertEquals(AmMotion.ContextMenuSpring.stiffness, defaultCfg.contextMenuSpring().stiffness, 1e-4f)
        assertEquals(AmMotion.ContextMenuDismissSpring.stiffness, defaultCfg.contextMenuDismissSpring().stiffness, 1e-4f)
        assertEquals(AmMotion.ArtworkBreathPlaySpring.stiffness, defaultCfg.artworkBreathPlaySpring().stiffness, 1e-4f)
        assertEquals(AmMotion.ArtworkBreathPauseSpring.stiffness, defaultCfg.artworkBreathPauseSpring().stiffness, 1e-4f)
        assertEquals(AmMotion.TactilePressSpring.stiffness, defaultCfg.tactilePressSpring().stiffness, 1e-4f)
        assertEquals(AmMotion.LayoutDpSpring.stiffness, defaultCfg.layoutDpSpring().stiffness, 1e-4f)
        assertEquals(AmMotion.SoftFadeSpring.stiffness, defaultCfg.softFadeSpring().stiffness, 1e-4f)

        // 0.5x speed (2x slow-mo) => stiffness * 0.25, damping ratio unchanged
        val halfSpeed = defaultCfg.copy(slowMotionFactor = 0.5f)
        assertEquals(225f * 0.25f, halfSpeed.sheetExpandSpring().stiffness, 1e-3f)
        assertEquals(0.88f, halfSpeed.sheetExpandSpring().dampingRatio, 1e-4f)
        assertEquals(310f * 0.25f, halfSpeed.pagePushOffsetSpring().stiffness, 1e-3f)
        assertEquals(0.98f, halfSpeed.pagePushOffsetSpring().dampingRatio, 1e-4f)
        assertEquals(223.80f * 0.25f, halfSpeed.tabLensSpring().stiffness, 1e-2f)
        assertEquals(0.72f, halfSpeed.tabLensSpring().dampingRatio, 1e-4f)

        // 0.25x speed (4x slow-mo) => stiffness * 0.0625, damping ratio unchanged
        val quarterSpeed = defaultCfg.copy(
            slowMotionFactor = 0.25f,
            contextMenuStiffness = 320f,
            contextMenuDamping = 0.76f,
            artworkBreathPlayStiffness = 200f,
            artworkBreathPlayDamping = 0.68f,
        )
        assertEquals(320f * 0.0625f, quarterSpeed.contextMenuSpring().stiffness, 1e-3f)
        assertEquals(0.76f, quarterSpeed.contextMenuSpring().dampingRatio, 1e-4f)
        assertEquals(200f * 0.0625f, quarterSpeed.artworkBreathPlaySpring().stiffness, 1e-3f)
        assertEquals(0.68f, quarterSpeed.artworkBreathPlaySpring().dampingRatio, 1e-4f)

        // Degenerate inputs remain strictly positive & safe for Compose spring()
        val extreme = AmMotionConfig(
            slowMotionFactor = 0f,
            sheetExpandStiffness = -10f,
            sheetExpandDamping = Float.NaN,
        )
        assertTrue(extreme.sheetExpandSpring().stiffness >= 0.5f)
        assertTrue(extreme.sheetExpandSpring().dampingRatio in 0.2f..2.0f)
    }

    @Test
    fun `AmTabLensMath computeContainerCoupling swells on press and elastically follows horizontal drag`() {
        val widthPx = 420f
        val maxPullPx = 21f // 7dp @ 3x density

        val rest = AmTabLensMath.computeContainerCoupling(
            dragDeltaPx = 0f,
            containerWidthPx = widthPx,
            pressFraction = 0f,
            maxTranslationXPx = maxPullPx,
        )
        assertEquals(0f, rest.translationXPx, 1e-4f)
        assertEquals(1f, rest.scaleX, 1e-4f)
        assertEquals(1f, rest.scaleY, 1e-4f)

        val pressOnly = AmTabLensMath.computeContainerCoupling(
            dragDeltaPx = 0f,
            containerWidthPx = widthPx,
            pressFraction = 1f,
            maxTranslationXPx = maxPullPx,
        )
        assertEquals(0f, pressOnly.translationXPx, 1e-4f)
        assertEquals(AmTabLensMath.DEFAULT_CONTAINER_PRESS_SCALE, pressOnly.scaleX, 1e-4f)
        assertEquals(AmTabLensMath.DEFAULT_CONTAINER_PRESS_SCALE, pressOnly.scaleY, 1e-4f)

        val dragRight = AmTabLensMath.computeContainerCoupling(
            dragDeltaPx = 220f,
            containerWidthPx = widthPx,
            pressFraction = 1f,
            maxTranslationXPx = maxPullPx,
        )
        val dragLeft = AmTabLensMath.computeContainerCoupling(
            dragDeltaPx = -220f,
            containerWidthPx = widthPx,
            pressFraction = 1f,
            maxTranslationXPx = maxPullPx,
        )
        assertTrue("Right drag translates capsule right", dragRight.translationXPx > 0f)
        assertTrue("Right drag stays strictly bounded by maxPullPx", dragRight.translationXPx < maxPullPx)
        assertEquals(-dragRight.translationXPx, dragLeft.translationXPx, 1e-4f)
        assertTrue("Horizontal drag adds subtle scaleX stretch", dragRight.scaleX > pressOnly.scaleX)
        assertTrue("Horizontal drag gently thins cross-axis scaleY", dragRight.scaleY < pressOnly.scaleY)
        assertEquals(dragRight.scaleX, dragLeft.scaleX, 1e-4f)

        val farRight = AmTabLensMath.computeContainerCoupling(
            dragDeltaPx = 5_000f,
            containerWidthPx = widthPx,
            pressFraction = 1f,
            maxTranslationXPx = maxPullPx,
        )
        assertTrue("Far drag saturates cleanly below maxPullPx", farRight.translationXPx <= maxPullPx + 1e-4f)
        assertTrue(
            "Far drag stretch stays bounded around ~1.025x above press scale",
            farRight.scaleX <= AmTabLensMath.DEFAULT_CONTAINER_PRESS_SCALE *
                (1f + AmTabLensMath.DEFAULT_CONTAINER_MAX_DRAG_STRETCH) + 1e-4f,
        )

        val invalid = AmTabLensMath.computeContainerCoupling(
            dragDeltaPx = Float.NaN,
            containerWidthPx = 0f,
            pressFraction = Float.POSITIVE_INFINITY,
            maxTranslationXPx = Float.NaN,
        )
        assertTrue(invalid.translationXPx.isFinite())
        assertTrue(invalid.translationYPx.isFinite())
        assertTrue(invalid.scaleX.isFinite())
        assertTrue(invalid.scaleY.isFinite())
    }

    @Test
    fun `AmTabLensMath computeContainerCoupling supports omnidirectional vertical and diagonal stretch`() {
        val widthPx = 840f
        val heightPx = 150f
        val maxPullXPx = 30f // 10dp @ 3x
        val maxPullYPx = 18f // 6dp @ 3x

        val pressOnly = AmTabLensMath.computeContainerCoupling(
            dragDeltaPx = 0f,
            containerWidthPx = widthPx,
            pressFraction = 1f,
            maxTranslationXPx = maxPullXPx,
            dragDyPx = 0f,
            containerHeightPx = heightPx,
            maxTranslationYPx = maxPullYPx,
        )
        assertTrue("Stationary press expands generously in all directions", pressOnly.scaleX in 1.075f..1.095f)
        assertEquals(pressOnly.scaleX, pressOnly.scaleY, 1e-4f)
        assertEquals(0f, pressOnly.translationYPx, 1e-4f)

        val dragUp = AmTabLensMath.computeContainerCoupling(
            dragDeltaPx = 0f,
            containerWidthPx = widthPx,
            pressFraction = 1f,
            maxTranslationXPx = maxPullXPx,
            dragDyPx = -140f,
            containerHeightPx = heightPx,
            maxTranslationYPx = maxPullYPx,
        )
        val dragDown = AmTabLensMath.computeContainerCoupling(
            dragDeltaPx = 0f,
            containerWidthPx = widthPx,
            pressFraction = 1f,
            maxTranslationXPx = maxPullXPx,
            dragDyPx = 140f,
            containerHeightPx = heightPx,
            maxTranslationYPx = maxPullYPx,
        )
        assertTrue("Upward drag translates capsule upward", dragUp.translationYPx < 0f)
        assertTrue("Downward drag translates capsule downward", dragDown.translationYPx > 0f)
        assertEquals(-dragUp.translationYPx, dragDown.translationYPx, 1e-4f)
        assertTrue("Vertical translation remains strictly bounded", dragDown.translationYPx < maxPullYPx)
        assertTrue("Vertical drag stretches scaleY beyond press swell", dragUp.scaleY > pressOnly.scaleY)
        assertEquals(dragUp.scaleY, dragDown.scaleY, 1e-4f)

        val diagonal = AmTabLensMath.computeContainerCoupling(
            dragDeltaPx = 280f,
            containerWidthPx = widthPx,
            pressFraction = 1f,
            maxTranslationXPx = maxPullXPx,
            dragDyPx = -160f,
            containerHeightPx = heightPx,
            maxTranslationYPx = maxPullYPx,
        )
        assertTrue("Diagonal drag translates X toward finger", diagonal.translationXPx > 0f)
        assertTrue("Diagonal drag translates Y toward finger", diagonal.translationYPx < 0f)
        assertTrue("Diagonal drag expands scaleX beyond press swell", diagonal.scaleX > pressOnly.scaleX)
        assertTrue("Diagonal drag expands scaleY beyond press swell", diagonal.scaleY > pressOnly.scaleY)

        val farDiagonal = AmTabLensMath.computeContainerCoupling(
            dragDeltaPx = 5_000f,
            containerWidthPx = widthPx,
            pressFraction = 1f,
            maxTranslationXPx = maxPullXPx,
            dragDyPx = -5_000f,
            containerHeightPx = heightPx,
            maxTranslationYPx = maxPullYPx,
        )
        assertTrue(farDiagonal.translationXPx <= maxPullXPx + 1e-4f)
        assertTrue(farDiagonal.translationYPx >= -maxPullYPx - 1e-4f)
        assertTrue(
            farDiagonal.scaleY <= AmTabLensMath.DEFAULT_CONTAINER_PRESS_SCALE *
                (1f + AmTabLensMath.DEFAULT_CONTAINER_MAX_DRAG_STRETCH) + 1e-4f,
        )
    }

    @Test
    fun `resolveTabLensSurfaceTokens calibrates neutral resting mask and crystal-clear active lens`() {
        val lightRest = resolveTabLensSurfaceTokens(isDark = false, liquidIntensity = 0f)
        val lightActive = resolveTabLensSurfaceTokens(isDark = false, liquidIntensity = 1f)
        assertEquals(Color(0xFF1C1C22), lightRest.fillColor)
        assertTrue("Light rest fill alpha must be in 0.10..0.14", lightRest.liveFillAlpha in 0.10f..0.14f)
        assertTrue("Light active clears for crystal refraction", lightActive.liveFillAlpha < lightRest.liveFillAlpha)
        assertEquals("Light rest stays cool-neutral with zero pink wash", 0f, lightRest.brandTintAlpha, 1e-5f)
        assertEquals("Light active stays neutral with zero snap tint", 0f, lightActive.brandTintAlpha, 1e-5f)

        val darkRest = resolveTabLensSurfaceTokens(isDark = true, liquidIntensity = 0f)
        val darkActive = resolveTabLensSurfaceTokens(isDark = true, liquidIntensity = 1f)
        assertTrue("Dark rest lift is distinct yet never glared white", darkRest.liveFillAlpha in 0.12f..0.20f)
        assertTrue("Dark active clears to near-transparent crystal glass", darkActive.liveFillAlpha <= 0.06f)
        assertEquals("Dark rest stays pure neutral gray (matches reference RGB)", 0f, darkRest.brandTintAlpha, 1e-5f)
        assertEquals("Dark active stays neutral with zero red wash snap", 0f, darkActive.brandTintAlpha, 1e-5f)
    }

    @Test
    fun `computeMiniPlayerExpandMelt uses overlap handoff band to eliminate collapse flash and blurs plus fades text`() {
        assertEquals(0.003f, MINI_ARTWORK_HIDE_PROGRESS_THRESHOLD, 1e-6f)

        val rest = computeMiniPlayerExpandMelt(sheetExpandProgress = 0f, hideMiniArtworkForSharedTransition = false)
        assertEquals(1f, rest.alpha, 1e-4f)
        assertEquals(0f, rest.blurDp, 1e-4f)
        assertFalse(rest.hideArtwork)

        // Even if composition-level visibility flag lags 1 frame behind at collapse completion,
        // live progress <= 0.003f keeps MiniPlayer artwork painted so there is ZERO 16ms blank flash.
        val laggedFlagAtRest = computeMiniPlayerExpandMelt(
            sheetExpandProgress = 0f,
            hideMiniArtworkForSharedTransition = true,
        )
        assertFalse(
            "Lagged composition visibility flag must not hide artwork once p <= 0.003f",
            laggedFlagAtRest.hideArtwork,
        )
        assertEquals(1f, laggedFlagAtRest.alpha, 1e-4f)

        // Overlap handoff band (0.001f..0.003f): MiniPlayer cover stays painted underneath the
        // pixel-identical shared cover while text & controls begin melting immediately.
        val overlapLow = computeMiniPlayerExpandMelt(
            sheetExpandProgress = 0.001f,
            hideMiniArtworkForSharedTransition = true,
        )
        assertFalse("MiniPlayer artwork stays painted inside overlap handoff band", overlapLow.hideArtwork)
        assertTrue("Text/controls start fading immediately", overlapLow.alpha < 1f)
        assertTrue("Text/controls start blurring immediately", overlapLow.blurDp > 0f)

        val overlapEdge = computeMiniPlayerExpandMelt(
            sheetExpandProgress = 0.003f,
            hideMiniArtworkForSharedTransition = true,
        )
        assertFalse("MiniPlayer artwork stays painted up to threshold 0.003f", overlapEdge.hideArtwork)

        // Above 0.003f: MiniPlayer artwork hides cleanly so there is zero double-cover ghost.
        val justPastThreshold = computeMiniPlayerExpandMelt(sheetExpandProgress = 0.0035f)
        assertTrue("Above 0.003f MiniPlayer artwork hides for shared cover flight", justPastThreshold.hideArtwork)

        val earlyDrag = computeMiniPlayerExpandMelt(sheetExpandProgress = 0.08f)
        assertTrue(earlyDrag.hideArtwork)
        assertTrue("At p=0.08 alpha is roughly half melted", earlyDrag.alpha in 0.45f..0.65f)
        assertTrue("At p=0.08 blur is visibly engaged", earlyDrag.blurDp in 3.5f..6.0f)

        val melted = computeMiniPlayerExpandMelt(sheetExpandProgress = 0.18f)
        assertEquals(0f, melted.alpha, 1e-4f)
        assertEquals(10f, melted.blurDp, 1e-4f)
        assertTrue(melted.hideArtwork)

        val invalid = computeMiniPlayerExpandMelt(
            sheetExpandProgress = Float.NaN,
            hideMiniArtworkForSharedTransition = true,
        )
        assertEquals(1f, invalid.alpha, 1e-4f)
        assertEquals(0f, invalid.blurDp, 1e-4f)
        assertFalse(invalid.hideArtwork)
    }

    @Test
    fun `resolveMiniPlayerCoverRequest normalizes tier to THUMBNAIL_240 for shared cache hit`() {
        assertEquals(null, resolveMiniPlayerCoverRequest(null))

        val detailReq = SubsonicCoverRequest(
            serverId = ServerId("srv-1"),
            coverArtId = "al-99",
            tier = CoverArtTier.DETAIL_640,
        )
        val normalized = resolveMiniPlayerCoverRequest(detailReq)
        assertEquals(CoverArtTier.THUMBNAIL_240, normalized?.tier)
        assertEquals("cover:srv-1:al-99:240", normalized?.stableCacheKey)

        val thumbReq = SubsonicCoverRequest(
            serverId = ServerId("srv-1"),
            coverArtId = "al-99",
            tier = CoverArtTier.THUMBNAIL_240,
        )
        assertEquals(thumbReq, resolveMiniPlayerCoverRequest(thumbReq))
    }

    @Test
    fun `AmIcons LyricsBubble renders Apple Music quote bubble geometry`() {
        val icon = AmIcons.LyricsBubble
        assertEquals("AmLyricsBubble", icon.name)
        assertEquals(24f, icon.viewportWidth, 1e-4f)
        assertEquals(24f, icon.viewportHeight, 1e-4f)
        assertEquals("Expected speech bubble outline + twin quote marks paths", 2, icon.root.size)
    }

    @Test
    fun `minimized dock hold-and-slide expand thresholds, morph crossfade, dynamic tint, and sympathy cushion`() {
        assertEquals(160L, HOLD_TO_EXPAND_DELAY_MS)
        assertEquals(10f, SLIDE_TO_EXPAND_THRESHOLD_DP, 1e-4f)
        assertEquals(0.84f, DOCK_CAPSULE_EXPAND_DAMPING, 1e-4f)
        assertEquals(145f, DOCK_CAPSULE_EXPAND_STIFFNESS, 1e-4f)

        // Rightward slide past 10dp (30px @ 3x) triggers immediate expand; vertical or leftward does not
        val slidePx = 30f
        assertFalse(shouldTriggerMinimizedSlideExpand(totalDxPx = 28f, totalDyPx = 0f, slideThresholdPx = slidePx))
        assertTrue(shouldTriggerMinimizedSlideExpand(totalDxPx = 32f, totalDyPx = 6f, slideThresholdPx = slidePx))
        assertFalse(shouldTriggerMinimizedSlideExpand(totalDxPx = 32f, totalDyPx = -60f, slideThresholdPx = slidePx))
        assertFalse(shouldTriggerMinimizedSlideExpand(totalDxPx = -40f, totalDyPx = 0f, slideThresholdPx = slidePx))
        assertFalse(shouldTriggerMinimizedSlideExpand(totalDxPx = Float.NaN, totalDyPx = 0f, slideThresholdPx = slidePx))

        // Vertical drag past cancel threshold cancels hold timer; small wobble or rightward slide does not
        val cancelPx = 54f
        assertFalse(shouldCancelMinimizedHold(totalDxPx = 6f, totalDyPx = 12f, cancelThresholdPx = cancelPx))
        assertFalse(shouldCancelMinimizedHold(totalDxPx = 70f, totalDyPx = 60f, cancelThresholdPx = cancelPx))
        assertTrue(shouldCancelMinimizedHold(totalDxPx = 8f, totalDyPx = -65f, cancelThresholdPx = cancelPx))

        // Morph crossfade separates collapsed single-icon circle and expanded tabs cleanly around 55%
        val collapsed = computeTabCapsuleMorphAlphas(0f)
        assertEquals(1f, collapsed.collapsedIconAlpha, 1e-4f)
        assertEquals(0f, collapsed.expandedTabsAlpha, 1e-4f)
        assertEquals(0f, collapsed.lensVisibilityAlpha, 1e-4f)

        val midpoint = computeTabCapsuleMorphAlphas(0.55f)
        assertEquals(0f, midpoint.collapsedIconAlpha, 1e-4f)
        assertEquals(0f, midpoint.expandedTabsAlpha, 1e-4f)
        assertTrue(midpoint.lensVisibilityAlpha > 0.4f)

        val expanding = computeTabCapsuleMorphAlphas(0.75f)
        assertEquals(0f, expanding.collapsedIconAlpha, 1e-4f)
        assertTrue(expanding.expandedTabsAlpha in 0.4f..0.7f)
        assertEquals(1f, expanding.lensVisibilityAlpha, 1e-4f)

        val expanded = computeTabCapsuleMorphAlphas(1f)
        assertEquals(0f, expanded.collapsedIconAlpha, 1e-4f)
        assertEquals(1f, expanded.expandedTabsAlpha, 1e-4f)
        assertEquals(1f, expanded.lensVisibilityAlpha, 1e-4f)

        // Dynamic dock tint harmonizes with ambient ArtworkPalette on both dock and MiniPlayer roles
        val warmPalette = ArtworkPalette(
            coverArtId = "album-crimson",
            fluidAnchors = persistentListOf(Color(0xFF8B2E4E), Color(0xFF421226)),
            artworkShadowColor = Color(0xFF421226),
            detailAccentColorLight = Color(0xFF9C2246),
            detailAccentColorDark = Color(0xFFFF5C8A),
            isAchromatic = false,
            isOledMode = false,
        )
        val neutralDarkDock = resolveDockGlassTint(
            colors = AmDarkColors,
            engine = ResolvedGlassEngine.LIQUID_GLASS_BACKDROP,
            isMiniPlayer = false,
            palette = null,
        )
        val warmDarkDock = resolveDockGlassTint(
            colors = AmDarkColors,
            engine = ResolvedGlassEngine.LIQUID_GLASS_BACKDROP,
            isMiniPlayer = false,
            palette = warmPalette.toLiquidGlassPalette(),
        )
        val neutralLightMini = resolveDockGlassTint(
            colors = AmLightColors,
            engine = ResolvedGlassEngine.LIQUID_GLASS_BACKDROP,
            isMiniPlayer = true,
            palette = null,
        )
        assertTrue("Immersive palette must infuse warm hue into dock glass tint", warmDarkDock.red > neutralDarkDock.red + 0.05f)
        assertTrue("Neutral light MiniPlayer live veil stays de-fogged in [0.06, 0.10]", neutralLightMini.alpha in 0.06f..0.10f)
        val staticLightMini = resolveDockGlassTint(
            colors = AmLightColors,
            engine = ResolvedGlassEngine.FEATHER_STATIC,
            isMiniPlayer = true,
            palette = null,
        )
        val staticDarkMini = resolveDockGlassTint(
            colors = AmDarkColors,
            engine = ResolvedGlassEngine.FEATHER_STATIC,
            isMiniPlayer = true,
            palette = null,
        )
        assertEquals(0.64f, staticLightMini.alpha, 0.005f)
        assertEquals(0.54f, staticDarkMini.alpha, 0.005f)

        // Bottom tab bar sympathy cushion is silent at >= 0f and cushions gently at < 0f
        val restCushion = computeTabBarSympathyCushion(0f)
        assertEquals(0f, restCushion.translationYDp, 1e-4f)
        assertEquals(1f, restCushion.scaleX, 1e-4f)
        assertEquals(1f, restCushion.scaleY, 1e-4f)

        val expandCushion = computeTabBarSympathyCushion(0.45f)
        assertEquals(0f, expandCushion.translationYDp, 1e-4f)

        val landingCushion = computeTabBarSympathyCushion(-0.04f)
        val expectedDockSympathy = AmSheetReboundPhysics.computeDockSympathyRebound(-0.04f)
        val miniLanding = AmSheetReboundPhysics.computeMiniPlayerLandingRebound(-0.04f)
        assertTrue("Landing sympathy cushion nudges downward gently", landingCushion.translationYDp > 0f)
        assertEquals(expectedDockSympathy, landingCushion)
        assertTrue(landingCushion.translationYDp < miniLanding.translationYDp)
        assertTrue(landingCushion.scaleX > 1f && landingCushion.scaleX < miniLanding.scaleX)
        assertTrue(landingCushion.scaleY < 1f && landingCushion.scaleY > miniLanding.scaleY)
    }

    @Test
    fun `dark dock glass dims harder over bright backdrops and Tinted out-dims Clear`() {
        val darkOverBright = resolveDockGlassTint(
            colors = AmDarkColors,
            engine = ResolvedGlassEngine.LIQUID_GLASS_BACKDROP,
            isMiniPlayer = false,
            palette = null,
            backdropDarkness = 0f,
        )
        val darkOverDark = resolveDockGlassTint(
            colors = AmDarkColors,
            engine = ResolvedGlassEngine.LIQUID_GLASS_BACKDROP,
            isMiniPlayer = false,
            palette = null,
            backdropDarkness = 1f,
        )
        assertTrue(
            "Dark glass must dim more strongly over bright backdrops (${darkOverBright.alpha} > ${darkOverDark.alpha})",
            darkOverBright.alpha > darkOverDark.alpha,
        )

        val tinted = resolveDockGlassTint(
            colors = AmDarkColors,
            engine = ResolvedGlassEngine.LIQUID_GLASS_BACKDROP,
            isMiniPlayer = false,
            palette = null,
            backdropDarkness = 0f,
            glassTier = LiquidGlassTier.BALANCED_HAZE,
        )
        val clear = resolveDockGlassTint(
            colors = AmDarkColors,
            engine = ResolvedGlassEngine.LIQUID_GLASS_BACKDROP,
            isMiniPlayer = false,
            palette = null,
            backdropDarkness = 0f,
            glassTier = LiquidGlassTier.ULTRA_LIQUID_GLASS,
        )
        assertTrue(
            "Tinted glass must dim more strongly than Clear (${tinted.alpha} > ${clear.alpha})",
            tinted.alpha > clear.alpha,
        )
    }

    @Test
    fun `bottom dock edge scrim tokens adapt cleanly to light and dark modes and fade with sheet expand`() {
        val darkScrim = resolveBottomDockEdgeScrimTokens(isDark = true)
        assertEquals(0f, darkScrim.stop0Color.alpha, 1e-4f)
        assertEquals(0.20f, darkScrim.stop1Color.alpha, 0.005f)
        assertEquals(0.52f, darkScrim.stop2Color.alpha, 0.005f)
        assertEquals(0.72f, darkScrim.stop3Color.alpha, 0.005f)
        assertTrue(darkScrim.stop1Color.alpha < darkScrim.stop2Color.alpha)
        assertTrue(darkScrim.stop2Color.alpha < darkScrim.stop3Color.alpha)

        val lightScrim = resolveBottomDockEdgeScrimTokens(isDark = false, canvasColor = Color.White)
        assertEquals(0f, lightScrim.stop0Color.alpha, 1e-4f)
        assertTrue(lightScrim.stop1Color.alpha in 0.08f..0.18f)
        assertTrue(lightScrim.stop2Color.alpha in 0.28f..0.44f)
        assertTrue(lightScrim.stop3Color.alpha in 0.50f..0.64f)
        assertTrue("Light scrim stays clean cool-neutral off-white (no muddy gray)", lightScrim.stop3Color.red > 0.82f)

        // Sheet expand progress fades scrim smoothly from 1f at rest to 0f by p = 0.35f
        assertEquals(1f, computeBottomDockEdgeScrimAlpha(0f), 1e-4f)
        assertEquals(1f, computeBottomDockEdgeScrimAlpha(Float.NaN), 1e-4f)
        assertTrue(computeBottomDockEdgeScrimAlpha(0.175f) in 0.40f..0.60f)
        assertEquals(0f, computeBottomDockEdgeScrimAlpha(0.35f), 1e-4f)
        assertEquals(0f, computeBottomDockEdgeScrimAlpha(1.0f), 1e-4f)
    }
}
