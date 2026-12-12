package com.amplayer.navidrome.core.liquidmenu

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import com.amplayer.navidrome.core.liquidglass.optics.LiquidSlidingLensStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LiquidMenuSlidingLensTest {

    @Test
    fun slidingLensDeformationIsIdentityAtRestSwellsOnPressAndStretchesAlongVelocity() {
        val rest = LiquidMenuSlidingLensMath.computeDeformation(
            velocityXPxPerSec = 0f,
            velocityYPxPerSec = 0f,
            pressProgress = 0f,
            density = 3f,
        )
        assertEquals(1f, rest.scaleX, 1e-4f)
        assertEquals(1f, rest.scaleY, 1e-4f)
        assertEquals(0f, rest.liquidIntensity, 1e-4f)
        assertEquals(0f, rest.highlightBoost, 1e-4f)
        assertEquals(0f, rest.chromaticBoost, 1e-4f)
        assertEquals(45f, rest.highlightAngleDeg, 1e-3f)

        val pressed = LiquidMenuSlidingLensMath.computeDeformation(
            velocityXPxPerSec = 0f,
            velocityYPxPerSec = 0f,
            pressProgress = 1f,
            density = 3f,
        )
        assertTrue("Pressed lens should swell subtly horizontally (1.01..1.03), got ${pressed.scaleX}", pressed.scaleX in 1.01f..1.03f)
        assertTrue("Pressed lens should swell subtly vertically (1.02..1.05), got ${pressed.scaleY}", pressed.scaleY in 1.02f..1.05f)
        assertEquals(1f, pressed.liquidIntensity, 1e-4f)
        assertTrue(pressed.highlightBoost >= 0.75f)
        assertTrue(pressed.chromaticBoost >= 0.70f)

        val verticalSlide = LiquidMenuSlidingLensMath.computeDeformation(
            velocityXPxPerSec = 0f,
            velocityYPxPerSec = 2400f,
            pressProgress = 1f,
            density = 3f,
        )
        assertTrue("Vertical slide should elongate scaleY smoothly beyond static press", verticalSlide.scaleY > pressed.scaleY + 0.02f)
        assertTrue("Vertical slide should preserve volume by gently narrowing scaleX", verticalSlide.scaleX < pressed.scaleX)
        assertTrue("Downward slide should tilt specular angle > 45 deg", verticalSlide.highlightAngleDeg > 45f)

        val horizontalSlide = LiquidMenuSlidingLensMath.computeDeformation(
            velocityXPxPerSec = -2100f,
            velocityYPxPerSec = 0f,
            pressProgress = 1f,
            density = 3f,
        )
        assertTrue("Horizontal quick-tile slide should elongate scaleX smoothly", horizontalSlide.scaleX > pressed.scaleX + 0.02f)
        assertTrue("Horizontal slide should preserve volume by gently thinning scaleY", horizontalSlide.scaleY < pressed.scaleY)
        assertTrue("Leftward slide should tilt specular angle < 45 deg", horizontalSlide.highlightAngleDeg < 45f)

        val nonFinite = LiquidMenuSlidingLensMath.computeDeformation(
            velocityXPxPerSec = Float.NaN,
            velocityYPxPerSec = Float.POSITIVE_INFINITY,
            pressProgress = Float.NaN,
            density = 0f,
        )
        assertTrue(nonFinite.scaleX.isFinite() && nonFinite.scaleY.isFinite())
        assertTrue(nonFinite.liquidIntensity.isFinite() && nonFinite.highlightAngleDeg.isFinite())
    }

    @Test
    fun lightAndDarkSlidingLensTokensGuaranteeHighContrastAndRestrainedHighlight() {
        val darkRest = LiquidMenuSlidingLensMath.resolveTokens(isDarkSurface = true, pressIntensity = 0f)
        val darkPressed = LiquidMenuSlidingLensMath.resolveTokens(isDarkSurface = true, pressIntensity = 1f)

        assertTrue(
            "Dark pressed top glass body stays legible without glaring (0.18..0.24), got ${darkPressed.bodyTopColor.alpha}",
            darkPressed.bodyTopColor.alpha in 0.18f..0.24f,
        )
        assertTrue(
            "Dark pressed fallback stays clearly legible (0.24..0.30), got ${darkPressed.fallbackTopColor.alpha}",
            darkPressed.fallbackTopColor.alpha in 0.24f..0.30f,
        )
        assertTrue(
            "Dark backdrop veil protects white text legibility over bright imagery",
            darkPressed.backdropVeilColor.alpha in 0.30f..0.44f,
        )
        assertTrue(
            "Dark pressed upper highlight stays restrained (0.10..0.18), got ${darkPressed.upperHighlightColor.alpha}",
            darkPressed.upperHighlightColor.alpha in 0.10f..0.18f,
        )
        assertTrue(
            "Dark pressed specular top rim stays crisp without glare (0.28..0.42), got ${darkPressed.specularRimTopColor.alpha}",
            darkPressed.specularRimTopColor.alpha in 0.28f..0.42f,
        )
        assertTrue("Dark specular rim top must be brighter than bottom", darkPressed.specularRimTopColor.alpha > darkPressed.specularRimBottomColor.alpha)
        assertTrue("Pressed dark specular rim strengthens over rest", darkPressed.specularRimTopColor.alpha > darkRest.specularRimTopColor.alpha)
        assertTrue("Pressed dark upper highlight strengthens over rest", darkPressed.upperHighlightColor.alpha > darkRest.upperHighlightColor.alpha)

        val lightRest = LiquidMenuSlidingLensMath.resolveTokens(isDarkSurface = false, pressIntensity = 0f)
        val lightPressed = LiquidMenuSlidingLensMath.resolveTokens(isDarkSurface = false, pressIntensity = 1f)

        assertTrue(
            "Light pressed contrast tint stays legible (>= 0.25), got ${lightPressed.bodyBottomColor.alpha}",
            lightPressed.bodyBottomColor.alpha >= 0.25f,
        )
        assertTrue(
            "Light pressed fallback stays legible (>= 0.28), got ${lightPressed.fallbackBottomColor.alpha}",
            lightPressed.fallbackBottomColor.alpha >= 0.28f,
        )
        assertTrue(
            "Light frosted veil protects black text legibility over dark artwork",
            lightPressed.backdropVeilColor.alpha in 0.38f..0.52f,
        )
        assertTrue(
            "Light outer dark contact rim must clearly outline floating glass on white pages",
            lightPressed.outerContactRimColor.alpha >= 0.22f,
        )
        assertTrue(
            "Light pressed upper highlight stays restrained without washing out text (0.20..0.30), got ${lightPressed.upperHighlightColor.alpha}",
            lightPressed.upperHighlightColor.alpha in 0.20f..0.30f,
        )
        assertTrue(
            "Light caustic top specular rim stays crisp without glare (0.45..0.60), got ${lightPressed.specularRimTopColor.alpha}",
            lightPressed.specularRimTopColor.alpha in 0.45f..0.60f,
        )
        assertTrue("Light specular rim top must be brighter than bottom", lightPressed.specularRimTopColor.alpha > lightPressed.specularRimBottomColor.alpha)
        assertTrue("Pressed light specular rim strengthens over rest", lightPressed.specularRimTopColor.alpha > lightRest.specularRimTopColor.alpha)
        assertTrue("Pressed light contrast tint strengthens over rest", lightPressed.bodyBottomColor.alpha > lightRest.bodyBottomColor.alpha)
    }

    @Test
    fun localFingerOffsetMapsIntoClampedPillCoordinatesWithSafeCenterFallback() {
        val inside = LiquidMenuSlidingLensMath.resolveLocalFingerOffset(
            dragPositionInRoot = Offset(380f, 520f),
            panelOriginInRoot = Offset(300f, 400f),
            pillLeftPx = 24f,
            pillTopPx = 80f,
            pillWidthPx = 200f,
            pillHeightPx = 120f,
        )
        assertEquals(56f, inside.x, 1e-3f)
        assertEquals(40f, inside.y, 1e-3f)

        val clamped = LiquidMenuSlidingLensMath.resolveLocalFingerOffset(
            dragPositionInRoot = Offset(900f, 100f),
            panelOriginInRoot = Offset(300f, 400f),
            pillLeftPx = 24f,
            pillTopPx = 80f,
            pillWidthPx = 200f,
            pillHeightPx = 120f,
        )
        assertEquals(200f, clamped.x, 1e-3f)
        assertEquals(0f, clamped.y, 1e-3f)

        val fallback = LiquidMenuSlidingLensMath.resolveLocalFingerOffset(
            dragPositionInRoot = null,
            panelOriginInRoot = Offset(300f, 400f),
            pillLeftPx = 24f,
            pillTopPx = 80f,
            pillWidthPx = 200f,
            pillHeightPx = 120f,
        )
        assertEquals(100f, fallback.x, 1e-3f)
        assertEquals(60f, fallback.y, 1e-3f)
    }

    @Test
    fun contextMenuSlidingLensPresetMaintainsVividOpticalRefractionWithoutAlteringTabBarDefault() {
        val menuStyle = LiquidSlidingLensStyle.ContextMenuDefault
        val dockStyle = LiquidSlidingLensStyle.TabBarDefault

        assertTrue("Active menu lens blur should clear sharply below rest blur", menuStyle.activeBlurDp < menuStyle.restBlurDp)
        assertTrue("Active menu refraction height should match Dock lens depth (>= 20dp)", menuStyle.activeRefractionHeightDp >= 20f)
        assertTrue("Active menu refraction amount should deliver vivid edge bending (>= 44dp)", menuStyle.activeRefractionAmountDp >= 44f)
        assertTrue("Active menu shadow should lift glass pill crisply (>= 0.36)", menuStyle.shadowAlphaActive >= 0.36f)
        assertTrue("Light-mode dark contact rim should define pill silhouette (>= 0.24)", menuStyle.rimDarkAlphaLightActive >= 0.24f)
        assertTrue(
            "Active menu backdrop highlight stays restrained without glare (0.55..0.80), got ${menuStyle.highlightAlphaActive}",
            menuStyle.highlightAlphaActive in 0.55f..0.80f,
        )
        assertTrue(
            "Active menu upper sheen stays restrained on dark (0.20..0.40) and light (0.22..0.44)",
            menuStyle.upperSheenDarkActive in 0.20f..0.40f && menuStyle.upperSheenLightActive in 0.22f..0.44f,
        )
        assertTrue(
            "Additive fingertip bloom stays restrained on dark (0.16..0.34) and light (0.18..0.38)",
            menuStyle.fingertipCoreDark in 0.16f..0.34f && menuStyle.fingertipCoreLight in 0.18f..0.38f,
        )
        assertTrue(
            "Dark-mode white top rim stays crisp without glare (0.65..0.80), got ${menuStyle.rimWhiteTopDarkActive}",
            menuStyle.rimWhiteTopDarkActive in 0.65f..0.80f,
        )
        assertTrue(
            "Light-mode white top rim stays crisp without glare (0.65..0.82), got ${menuStyle.rimWhiteTopLightActive}",
            menuStyle.rimWhiteTopLightActive in 0.65f..0.82f,
        )

        // Regression guard: exact Dock TabBarDefault optics. The lens samples the already-frosted
        // dock capture, so its own blur is near-zero by design (exact values, not ranges — a silent
        // drift here would smear or re-frost the icons the lens is meant to magnify).
        assertEquals(0.80f, dockStyle.restBlurDp, 1e-4f)
        assertEquals(0.15f, dockStyle.activeBlurDp, 1e-4f)
        assertEquals(7f, dockStyle.restRefractionHeightDp, 1e-4f)
        assertEquals(13f, dockStyle.activeRefractionHeightDp, 1e-4f)
        assertEquals(26f, dockStyle.restRefractionAmountDp, 1e-4f)
        assertEquals(52f, dockStyle.activeRefractionAmountDp, 1e-4f)
        // Dispersion is a per-style switch so the dock fringe can never leak into the menu pill.
        assertTrue("dock lens style carries RGB dispersion", dockStyle.chromaticAberration)
        assertFalse("menu lens style stays dispersion-free", menuStyle.chromaticAberration)
        assertEquals(0.78f, dockStyle.highlightAlphaActive, 1e-4f)
        assertEquals(0.16f, dockStyle.upperSheenDarkActive, 1e-4f)
        assertEquals(0.12f, dockStyle.fingertipCoreDark, 1e-4f)
        assertEquals(1f, dockStyle.rimWhiteTopDarkActive, 1e-4f)
        assertTrue(
            "menu rim stays strictly dimmer than the dock rim",
            menuStyle.rimWhiteTopDarkActive < dockStyle.rimWhiteTopDarkActive,
        )
        // Menu pill uses Dock-style gliding lens WITHOUT Dock resting mask
        assertEquals(false, menuStyle.gateRestingLens)
        assertEquals(false, menuStyle.externalRestingMask)
    }

    @Test
    fun dockAlignedMenuStyleRemovesChromaticAberrationAndReducesRefractionDistortion() {
        val dockAligned = LiquidMenuSlidingLensMath.DockAlignedMenuStyle
        val legacyMenu = LiquidSlidingLensStyle.ContextMenuDefault

        assertEquals(0f, dockAligned.chromaticPrimaryAlpha, 1e-4f)
        assertEquals(0f, dockAligned.chromaticSecondaryAlpha, 1e-4f)
        assertEquals(0f, dockAligned.chromaticMidAlpha, 1e-4f)
        assertTrue(
            "Dock-aligned menu style must reduce refraction amount vs legacy ContextMenuDefault",
            dockAligned.activeRefractionAmountDp < legacyMenu.activeRefractionAmountDp,
        )
        assertTrue(
            "Dock-aligned menu style must reduce refraction height vs legacy ContextMenuDefault",
            dockAligned.activeRefractionHeightDp < legacyMenu.activeRefractionHeightDp,
        )
        assertEquals(androidx.compose.ui.graphics.Color.White, dockAligned.fingertipMidColor)
    }

    @Test
    fun continuousDragBoundsGlides1To1AcrossRowsDividersAndQuickStripWithSmoothMorphAndOverscroll() {
        val quickAdd = LiquidMenuTarget("quick_add", Rect(24f, 24f, 236f, 198f), cornerRadiusPx = 72f)
        val quickFav = LiquidMenuTarget("quick_fav", Rect(248f, 24f, 460f, 198f), cornerRadiusPx = 72f)
        val quickShare = LiquidMenuTarget("quick_share", Rect(472f, 24f, 684f, 198f), cornerRadiusPx = 72f)
        val row1 = LiquidMenuTarget("row_1", Rect(24f, 222f, 684f, 354f), cornerRadiusPx = 66f)
        val row2 = LiquidMenuTarget("row_2", Rect(24f, 386f, 684f, 518f), cornerRadiusPx = 66f) // 32px divider gap
        val row3 = LiquidMenuTarget("row_3", Rect(24f, 518f, 684f, 686f), cornerRadiusPx = 84f)
        val targets = listOf(quickAdd, quickFav, quickShare, row1, row2, row3)

        // 1. Vertical drag across rows & section divider tracks finger.y 1:1 with zero detent barrier
        val startY = row1.boundsInContainer.center.y // 288
        val endY = row3.boundsInContainer.center.y // 602
        var prevCenterY = Float.NEGATIVE_INFINITY
        for (step in 0..40) {
            val y = startY + (endY - startY) * (step / 40f)
            val bounds = LiquidMenuSlidingLensMath.computeContinuousDragBounds(
                fingerLocal = Offset(354f, y),
                targets = targets,
                density = 3f,
            )
            assertNotNull(bounds)
            assertEquals("Vertical centerY must track finger 1:1 across rows and dividers at y=$y", y, bounds!!.centerY, 0.01f)
            assertTrue("Vertical centerY must be strictly monotonic", bounds.centerY > prevCenterY)
            prevCenterY = bounds.centerY
        }

        // 2. Horizontal drag across 3-column quick-action strip tracks finger.x 1:1 with zero barrier
        val quickY = quickAdd.boundsInContainer.center.y // 111
        val startX = quickAdd.boundsInContainer.center.x // 130
        val endX = quickShare.boundsInContainer.center.x // 578
        var prevCenterX = Float.NEGATIVE_INFINITY
        for (step in 0..30) {
            val x = startX + (endX - startX) * (step / 30f)
            val bounds = LiquidMenuSlidingLensMath.computeContinuousDragBounds(
                fingerLocal = Offset(x, quickY),
                targets = targets,
                density = 3f,
            )
            assertNotNull(bounds)
            assertEquals("Horizontal centerX must track finger 1:1 across quick tiles at x=$x", x, bounds!!.centerX, 0.01f)
            assertTrue("Horizontal centerX must be strictly monotonic", bounds.centerX > prevCenterX)
            assertEquals(quickAdd.boundsInContainer.width, bounds.width, 0.5f)
            prevCenterX = bounds.centerX
        }

        // 3. Gliding vertically from left quick tile -> full-width row1 morphs width, centerX, height, and radius smoothly
        val midY = (quickAdd.boundsInContainer.center.y + row1.boundsInContainer.center.y) * 0.5f
        val midTransition = LiquidMenuSlidingLensMath.computeContinuousDragBounds(
            fingerLocal = Offset(quickAdd.boundsInContainer.center.x, midY),
            targets = targets,
            density = 3f,
        )!!
        assertEquals(midY, midTransition.centerY, 0.01f)
        assertTrue(
            "Width morphs smoothly between quick tile (${quickAdd.boundsInContainer.width}) and row (${row1.boundsInContainer.width})",
            midTransition.width in 350f..520f,
        )
        assertTrue(
            "CenterX morphs smoothly from left quick tile (${quickAdd.boundsInContainer.center.x}) toward row center (${row1.boundsInContainer.center.x})",
            midTransition.centerX in 200f..290f,
        )
        assertTrue(
            "Height morphs smoothly between quick tile (174) and row (132)",
            midTransition.height in 148f..158f,
        )

        // 4. Soft exponential overscroll past outer top/bottom bands & outer left/right quick tiles stays bounded
        val topOver = LiquidMenuSlidingLensMath.computeContinuousDragBounds(
            fingerLocal = Offset(354f, quickY - 200f),
            targets = targets,
            density = 3f,
        )!!
        assertTrue("Top overscroll moves gently above first band center", topOver.centerY < quickY)
        assertTrue("Top overscroll stays bounded below 16% of band height", quickY - topOver.centerY <= quickAdd.boundsInContainer.height * 0.16f + 0.1f)

        val bottomOver = LiquidMenuSlidingLensMath.computeContinuousDragBounds(
            fingerLocal = Offset(354f, endY + 240f),
            targets = targets,
            density = 3f,
        )!!
        assertTrue("Bottom overscroll moves gently below last band center", bottomOver.centerY > endY)
        assertTrue("Bottom overscroll stays bounded below 16% of band height", bottomOver.centerY - endY <= row3.boundsInContainer.height * 0.16f + 0.1f)

        val leftOver = LiquidMenuSlidingLensMath.computeContinuousDragBounds(
            fingerLocal = Offset(startX - 180f, quickY),
            targets = targets,
            density = 3f,
        )!!
        assertTrue("Left overscroll moves gently past first quick tile center", leftOver.centerX < startX)
        assertTrue("Left overscroll stays bounded", startX - leftOver.centerX <= quickAdd.boundsInContainer.width * 0.16f + 0.1f)
    }

    @Test
    fun slidingPillStateSnapsOnInitialEntryGlidesCriticallyDampedAndDissolvesOutside() {
        val registry = LiquidMenuTargetRegistry()
        registry.updatePanelFrame(originInRoot = Offset(100f, 200f), widthPx = 708f, heightPx = 720f, density = 3f)
        val row1 = LiquidMenuTarget("row_1", Rect(24f, 24f, 684f, 156f), cornerRadiusPx = 66f)
        val row2 = LiquidMenuTarget("row_2", Rect(24f, 188f, 684f, 320f), cornerRadiusPx = 66f)
        registry.register(row1)
        registry.register(row2)

        val state = LiquidMenuSlidingPillState()
        assertEquals(1.0f, LiquidMenuSlidingPillState.DRAG_TRACK_SPRING.dampingRatio, 1e-4f)
        assertEquals(0.080f, LiquidMenuSlidingPillState.DRAG_TRACK_SPRING.responseSeconds, 1e-4f)

        // Initial entry at row1 mid-lower edge snaps immediately (never flies in from 0,0)
        val entryFingerRoot = Offset(100f + 354f, 200f + 120f)
        state.updateAndStep(
            hoveredTarget = row1,
            isDragging = true,
            dragPositionInRoot = entryFingerRoot,
            registry = registry,
            density = 3f,
            dtSeconds = 1f / 120f,
        )
        assertEquals("Initial snap places pill directly at finger Y (zero fly-in from 0)", 120f, state.topPx + state.heightPx * 0.5f, 1.0f)
        assertTrue("Initial entry starts fading alpha in immediately", state.alpha > 0f)

        // Continuous drag downward across divider produces smooth downward center movement & positive Y velocity
        var prevCenterY = state.topPx + state.heightPx * 0.5f
        for (i in 1..20) {
            val fingerRoot = Offset(100f + 354f, 200f + 120f + i * 6f)
            val hit = registry.hitTestForDragInRoot(fingerRoot)
            assertNotNull("Gap-bridged drag never drops hover across divider", hit)
            state.updateAndStep(
                hoveredTarget = hit,
                isDragging = true,
                dragPositionInRoot = fingerRoot,
                registry = registry,
                density = 3f,
                dtSeconds = 1f / 120f,
            )
            val centerY = state.topPx + state.heightPx * 0.5f
            assertTrue("Pill centerY tracks downward monotonically at step=$i", centerY >= prevCenterY - 0.1f)
            prevCenterY = centerY
        }
        assertTrue("Active drag feeds continuous positive Y velocity into liquid deformation", state.velocityYPxPerSec > 100f)

        // Release drag on row2 -> settles cleanly onto row2's exact resting bounds
        repeat(60) {
            state.updateAndStep(
                hoveredTarget = row2,
                isDragging = false,
                dragPositionInRoot = null,
                registry = registry,
                density = 3f,
                dtSeconds = 1f / 120f,
            )
        }
        assertEquals(row2.boundsInContainer.top, state.topPx, 0.5f)
        assertEquals(row2.boundsInContainer.left, state.leftPx, 0.5f)

        // Drag outside -> holds position while dissolving alpha & press to 0
        val heldTop = state.topPx
        repeat(80) {
            state.updateAndStep(
                hoveredTarget = null,
                isDragging = true,
                dragPositionInRoot = Offset(100f + 354f, 200f + 900f),
                registry = registry,
                density = 3f,
                dtSeconds = 1f / 120f,
            )
        }
        assertEquals("Outside drag holds last position without snapping to 0", heldTop, state.topPx, 0.5f)
        assertTrue("Alpha dissolves cleanly to 0 outside", state.alpha <= 0.01f)
        assertTrue("Press dissolves cleanly to 0 outside", state.pressProgress <= 0.01f)
    }
}
