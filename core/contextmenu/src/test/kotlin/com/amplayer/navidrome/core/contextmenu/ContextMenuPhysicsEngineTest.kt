package com.amplayer.navidrome.core.contextmenu

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import com.amplayer.navidrome.core.designsystem.theme.ArtworkPalette
import com.amplayer.navidrome.core.liquidmenu.LiquidMenuVerticalPreference
import kotlinx.collections.immutable.persistentListOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class ContextMenuPhysicsEngineTest {

    @Test
    fun `visual surface tokens, video-faithful geometry constants, and headerless state requests`() {
        assertEquals(244f, AM_CONTEXT_MENU_WIDTH_DP, 1e-4f)
        assertEquals(32f, AM_CONTEXT_MENU_CORNER_RADIUS_DP, 1e-4f)
        assertEquals(10f, AM_CONTEXT_MENU_INNER_INSET_DP, 1e-4f)
        assertEquals(68f, AM_CONTEXT_MENU_QUICK_TILE_HEIGHT_DP, 1e-4f)
        assertEquals(22f, AM_CONTEXT_MENU_QUICK_TILE_CORNER_RADIUS_DP, 1e-4f)
        assertEquals(22f, AM_CONTEXT_MENU_ROW_HIGHLIGHT_CORNER_RADIUS_DP, 1e-4f)
        assertEquals(46f, AM_CONTEXT_MENU_SINGLE_ROW_HEIGHT_DP, 1e-4f)
        assertEquals(58f, AM_CONTEXT_MENU_TWO_LINE_ROW_HEIGHT_DP, 1e-4f)
        assertEquals(244f, AmContextMenuSliderMath.MENU_WIDTH_DP, 1e-4f)
        assertEquals(32f, AmContextMenuSliderMath.CARD_CORNER_RADIUS_DP, 1e-4f)
        assertEquals(22f, AmContextMenuSliderMath.LENS_CORNER_RADIUS_DP, 1e-4f)
        assertEquals(46f, AmContextMenuSliderMath.OPTION_HEIGHT_DP, 1e-4f)
        assertEquals(58f, AmContextMenuSliderMath.SUBTITLE_OPTION_HEIGHT_DP, 1e-4f)

        val purplePalette = ArtworkPalette(
            coverArtId = "album-purple",
            fluidAnchors = persistentListOf(Color(0xFF6B3FA0), Color(0xFF47276E)),
            artworkShadowColor = Color(0xFF3E1F63),
            detailAccentColorLight = Color(0xFF7D43BF),
            detailAccentColorDark = Color(0xFFC292FF),
            isAchromatic = false,
            isOledMode = false,
        )

        val darkTokens = resolveAmContextMenuSurfaceTokens(isDarkSurface = true)
        val purpleTokens = resolveAmContextMenuSurfaceTokens(isDarkSurface = true, ambientPalette = purplePalette)
        val lightTokens = resolveAmContextMenuSurfaceTokens(isDarkSurface = false)

        assertTrue("Dark card top fill must stay translucent in calibrated 0.72..0.76 band", darkTokens.cardTopFill.alpha in 0.71f..0.77f)
        assertTrue("Dark card bottom fill must stay translucent in calibrated 0.76..0.80 band", darkTokens.cardBottomFill.alpha in 0.75f..0.81f)
        assertTrue("Immersive purple card top fill must stay translucent in calibrated 0.72..0.76 band", purpleTokens.cardTopFill.alpha in 0.71f..0.77f)
        assertTrue("Immersive purple card bottom fill must stay translucent in calibrated 0.76..0.80 band", purpleTokens.cardBottomFill.alpha in 0.75f..0.81f)
        assertTrue("Light card top fill must stay legible frosted glass ~0.76", lightTokens.cardTopFill.alpha in 0.74f..0.78f)
        assertEquals(0.72f, darkTokens.labelSecondary.alpha, 5e-3f)
        assertEquals(0.68f, lightTokens.labelSecondary.alpha, 5e-3f)
        assertEquals(0.14f, darkTokens.dividerColor.alpha, 5e-3f)
        assertEquals(0.16f, lightTokens.dividerColor.alpha, 5e-3f)

        val menuState = AmContextMenuState()
        assertFalse(menuState.isVisible)
        val anchorRect = Rect(left = 900f, top = 120f, right = 1020f, bottom = 220f)
        menuState.show(
            header = null,
            quickActions = persistentListOf(
                AmContextMenuAction(id = "add", label = "添加"),
                AmContextMenuAction(id = "star", label = "喜爱", isActive = true),
                AmContextMenuAction(id = "share", label = "共享"),
            ),
            actions = persistentListOf(
                AmContextMenuAction(id = "playlist", label = "添加到播放列表", groupId = 0),
                AmContextMenuAction(id = "album", label = "前往专辑", subtitle = "说到爱", groupId = 1),
            ),
            anchorYFraction = 0.2f,
            anchorBoundsInRoot = anchorRect,
            anchorId = "album_detail_more",
            isDarkSurface = true,
            ambientPalette = purplePalette,
            onAction = {},
        )
        assertTrue(menuState.isVisible)
        val req = menuState.currentRequest!!
        assertNull(req.header)
        assertEquals("album_detail_more", req.anchorId)
        assertEquals(true, req.isDarkSurface)
        assertEquals(purplePalette, req.ambientPalette)
        assertEquals("star", req.findActionById("star")?.id)
        assertEquals("album", req.findActionById("album")?.id)
        assertNull(req.findActionById("missing"))

        val liquidAnchor = req.toLiquidMenuAnchor()
        assertEquals(anchorRect, liquidAnchor.anchorBoundsInRoot)
        assertEquals(0.2f, liquidAnchor.anchorYFraction, 1e-4f)
        assertEquals(244f, liquidAnchor.preferredWidthDp, 1e-4f)
        assertEquals(32f, liquidAnchor.cornerRadiusDp, 1e-4f)
        assertEquals(0f, liquidAnchor.anchorGapDp, 1e-4f)
        assertEquals("album_detail_more", liquidAnchor.anchorId)

        menuState.dismiss()
        assertFalse(menuState.isVisible)
        assertNull(menuState.currentRequest)

        // Custom GoTo-style inline popover request forwards width, corner, gap, vertical preference,
        // hideTriggerSource, panelTestTag, and per-action testTag cleanly to LiquidMenuAnchor
        val titlePillRect = Rect(left = 72f, top = 1500f, right = 810f, bottom = 1640f)
        menuState.show(
            header = null,
            actions = persistentListOf(
                AmContextMenuAction(id = "goto_album", label = "前往专辑", subtitle = "说到爱", testTag = "goto_album_item"),
                AmContextMenuAction(id = "goto_artist_0", label = "前往艺人", subtitle = "蔡健雅", testTag = "goto_artist_item"),
            ),
            anchorBoundsInRoot = titlePillRect,
            anchorId = "now_playing_controls_goto",
            isDarkSurface = true,
            preferredWidthDp = 224f,
            cornerRadiusDp = 28f,
            anchorGapDp = 8f,
            verticalPreference = LiquidMenuVerticalPreference.PREFER_ABOVE,
            hideTriggerSource = false,
            panelTestTag = "now_playing_goto_sheet",
            onAction = {},
        )
        val goToReq = menuState.currentRequest!!
        assertEquals("now_playing_goto_sheet", goToReq.panelTestTag)
        assertEquals("goto_album_item", goToReq.actions[0].testTag)
        val goToAnchor = goToReq.toLiquidMenuAnchor()
        assertEquals(224f, goToAnchor.preferredWidthDp, 1e-4f)
        assertEquals(28f, goToAnchor.cornerRadiusDp, 1e-4f)
        assertEquals(8f, goToAnchor.anchorGapDp, 1e-4f)
        assertEquals(LiquidMenuVerticalPreference.PREFER_ABOVE, goToAnchor.verticalPreference)
        assertFalse(goToAnchor.hideTriggerSource)
    }

    @Test
    fun `action icon tint honors destructive, active custom tint, active default accent, and default primary`() {
        val tokens = resolveAmContextMenuSurfaceTokens(isDarkSurface = true)
        val defaultAccent = Color(0xFFFB5C74)
        val customGold = Color(0xFFFFD60A)

        val normal = AmContextMenuAction(id = "a", label = "Normal")
        assertEquals(tokens.labelPrimary, resolveActionIconTint(normal, tokens, defaultAccent))

        val activeDefault = AmContextMenuAction(id = "b", label = "Fav", isActive = true)
        assertEquals(defaultAccent, resolveActionIconTint(activeDefault, tokens, defaultAccent))

        val activeCustom = AmContextMenuAction(id = "c", label = "FavGold", isActive = true, activeTint = customGold)
        assertEquals(customGold, resolveActionIconTint(activeCustom, tokens, defaultAccent))

        val destructiveActive = AmContextMenuAction(
            id = "d",
            label = "Delete",
            isDestructive = true,
            isActive = true,
            activeTint = customGold,
        )
        assertEquals(tokens.destructive, resolveActionIconTint(destructiveActive, tokens, defaultAccent))
    }

    @Test
    fun `AmContextMenuMotionMath exposes calibrated durations, GPU blur quantization, and staged curves`() {
        assertEquals(400, AmContextMenuMotionMath.OPEN_DURATION_MS)
        assertEquals(250, AmContextMenuMotionMath.CLOSE_DURATION_MS)
        assertEquals(400, AmContextMenuMotionMath.openDurationMs(1.0f))
        assertEquals(250, AmContextMenuMotionMath.closeDurationMs(1.0f))
        assertEquals(800, AmContextMenuMotionMath.openDurationMs(0.5f))
        assertEquals(500, AmContextMenuMotionMath.closeDurationMs(0.5f))

        assertEquals(0f, AmContextMenuMotionMath.quantizeBlurPx(0f, maxBlurPx = 42f), 1e-5f)
        assertEquals(0f, AmContextMenuMotionMath.quantizeBlurPx(0.005f, maxBlurPx = 42f), 1e-5f)
        assertEquals(0f, AmContextMenuMotionMath.quantizeBlurPx(Float.NaN, maxBlurPx = 42f), 1e-5f)
        assertEquals(22f, AmContextMenuMotionMath.quantizeBlurPx(0.5f, maxBlurPx = 42f, stepPx = 2f), 1e-3f)
        assertEquals(42f, AmContextMenuMotionMath.quantizeBlurPx(1.0f, maxBlurPx = 42f, stepPx = 2f), 1e-3f)
    }

    @Test
    fun `AmContextMenuMotionMath computeAnchoredPlacement clamps within safe viewport and targets anchor TransformOrigin`() {
        val viewportW = 1000
        val viewportH = 2000
        val menuW = 900
        val menuH = 800

        // Upper row: expands downward aligned to anchor top, origin near top center
        val upperAnchor = Rect(left = 0f, top = 160f, right = 1000f, bottom = 320f)
        val upperFlip = AmContextMenuMotionMath.shouldFlipUpward(upperAnchor.center.y, viewportH.toFloat())
        assertFalse(upperFlip)
        val upper = AmContextMenuMotionMath.computeAnchoredPlacement(
            anchorRect = upperAnchor,
            menuWidth = menuW,
            menuHeight = menuH,
            viewportWidth = viewportW,
            viewportHeight = viewportH,
            flipUpward = upperFlip,
        )
        assertEquals(50, upper.offsetX)
        assertEquals(160, upper.offsetY)
        assertEquals(0.5f, upper.transformOriginX, 1e-3f)
        assertTrue("Upper anchor origin Y sits near top preview card", upper.transformOriginY in 0.05f..0.20f)

        // Lower-right button: flips upward aligned to anchor bottom, origin near bottom-right
        val lowerRightAnchor = Rect(left = 880f, top = 1680f, right = 980f, bottom = 1780f)
        val lowerFlip = AmContextMenuMotionMath.shouldFlipUpward(lowerRightAnchor.center.y, viewportH.toFloat())
        assertTrue(lowerFlip)
        val lower = AmContextMenuMotionMath.computeAnchoredPlacement(
            anchorRect = lowerRightAnchor,
            menuWidth = menuW,
            menuHeight = menuH,
            viewportWidth = viewportW,
            viewportHeight = viewportH,
            flipUpward = lowerFlip,
        )
        assertEquals(100, lower.offsetX)
        assertEquals(980, lower.offsetY)
        assertTrue("Lower-right origin X tracks trailing edge", lower.transformOriginX >= 0.85f)
        assertTrue("Lower-right origin Y tracks bottom edge", lower.transformOriginY >= 0.85f)

        // Off-screen bottom & top anchors never overflow safe viewport
        val offBottom = AmContextMenuMotionMath.computeAnchoredPlacement(
            anchorRect = Rect(left = 0f, top = 1980f, right = 1000f, bottom = 2140f),
            menuWidth = menuW,
            menuHeight = menuH,
            viewportWidth = viewportW,
            viewportHeight = viewportH,
            flipUpward = true,
        )
        assertEquals(1200, offBottom.offsetY)
        assertTrue(offBottom.offsetY + menuH <= viewportH)

        val offTop = AmContextMenuMotionMath.computeAnchoredPlacement(
            anchorRect = Rect(left = -100f, top = -60f, right = 100f, bottom = 80f),
            menuWidth = menuW,
            menuHeight = menuH,
            viewportWidth = viewportW,
            viewportHeight = viewportH,
            flipUpward = false,
        )
        assertEquals(0, offTop.offsetX)
        assertEquals(0, offTop.offsetY)

        // AmContextMenuState preserves anchorBoundsInRoot while defaulting to null for centered callers
        val menuState = AmContextMenuState()
        menuState.show(
            header = AmContextMenuHeader(title = "Song"),
            actions = persistentListOf(AmContextMenuAction(id = "next", label = "Next")),
            anchorBoundsInRoot = upperAnchor,
            onAction = {},
        )
        assertEquals(upperAnchor, menuState.currentRequest?.anchorBoundsInRoot)
        assertNull(menuState.currentRequest?.backdrop)
    }

    @Test
    fun `AmContextMenuSliderMath uniform grid hit-testing, cancel margins, rubber-band, and deformation`() {
        val widthPx = 804f
        val padPx = 18f
        val itemH = 150f
        val gapPx = 18f
        val stepPx = itemH + gapPx
        val marginX = 144f
        val marginY = 108f
        val count = 3

        assertEquals(0, AmContextMenuSliderMath.resolveHoveredIndex(400f, padPx + 75f, widthPx, padPx, itemH, gapPx, count, marginX, marginY))
        assertEquals(1, AmContextMenuSliderMath.resolveHoveredIndex(400f, padPx + stepPx + 75f, widthPx, padPx, itemH, gapPx, count, marginX, marginY))
        assertEquals(2, AmContextMenuSliderMath.resolveHoveredIndex(400f, padPx + 2f * stepPx + 75f, widthPx, padPx, itemH, gapPx, count, marginX, marginY))

        assertEquals(1, AmContextMenuSliderMath.resolveHoveredIndex(-100f, padPx + stepPx + 75f, widthPx, padPx, itemH, gapPx, count, marginX, marginY))
        assertEquals(0, AmContextMenuSliderMath.resolveHoveredIndex(400f, -50f, widthPx, padPx, itemH, gapPx, count, marginX, marginY))

        assertEquals(-1, AmContextMenuSliderMath.resolveHoveredIndex(-marginX - 5f, padPx + 75f, widthPx, padPx, itemH, gapPx, count, marginX, marginY))
        assertEquals(-1, AmContextMenuSliderMath.resolveHoveredIndex(widthPx + marginX + 5f, padPx + 75f, widthPx, padPx, itemH, gapPx, count, marginX, marginY))
        assertEquals(-1, AmContextMenuSliderMath.resolveHoveredIndex(400f, -marginY - 5f, widthPx, padPx, itemH, gapPx, count, marginX, marginY))
        assertEquals(-1, AmContextMenuSliderMath.resolveHoveredIndex(400f, 522f + marginY + 5f, widthPx, padPx, itemH, gapPx, count, marginX, marginY))
        assertEquals(-1, AmContextMenuSliderMath.resolveHoveredIndex(Float.NaN, 100f, widthPx, padPx, itemH, gapPx, count, marginX, marginY))

        assertEquals(0f, AmContextMenuSliderMath.computeSliderY(padPx + itemH * 0.5f, padPx, itemH, gapPx, count), 1e-3f)
        assertEquals(stepPx, AmContextMenuSliderMath.computeSliderY(padPx + stepPx + itemH * 0.5f, padPx, itemH, gapPx, count), 1e-3f)
        assertEquals(2f * stepPx, AmContextMenuSliderMath.computeSliderY(padPx + 2f * stepPx + itemH * 0.5f, padPx, itemH, gapPx, count), 1e-3f)

        val maxOverscroll = itemH * 0.22f
        val aboveTop = AmContextMenuSliderMath.computeSliderY(-200f, padPx, itemH, gapPx, count)
        assertTrue(aboveTop < 0f && aboveTop >= -maxOverscroll - 1e-3f)
        val belowBottom = AmContextMenuSliderMath.computeSliderY(1200f, padPx, itemH, gapPx, count)
        assertTrue(belowBottom > 2f * stepPx && belowBottom <= 2f * stepPx + maxOverscroll + 1e-3f)

        val restDef = AmContextMenuSliderMath.computeVerticalDeformation(0f, 0f)
        assertEquals(1f, restDef.scaleX, 1e-4f)
        assertEquals(1f, restDef.scaleY, 1e-4f)
        val pressedDef = AmContextMenuSliderMath.computeVerticalDeformation(0f, 1f)
        assertTrue(pressedDef.scaleX > 1f && pressedDef.scaleY > 1f)
        val fastDragDef = AmContextMenuSliderMath.computeVerticalDeformation(2400f, 1f)
        assertTrue(fastDragDef.scaleY > pressedDef.scaleY && fastDragDef.scaleX < pressedDef.scaleX)
    }

    @Test
    fun `computeRowLayoutMetrics computes exact variable row heights and group divider slots`() {
        val hasSubtitle = listOf(false, true, true, true, true, false)
        val groupIds = listOf(0, 0, 0, 1, 1, 1)
        val pad = 24f
        val singleH = 156f
        val twoH = 186f
        val divH = 39f

        val metrics = AmContextMenuSliderMath.computeRowLayoutMetrics(
            hasSubtitle = hasSubtitle,
            groupIds = groupIds,
            singleLineHeightPx = singleH,
            twoLineHeightPx = twoH,
            dividerBandHeightPx = divH,
            topBottomPaddingPx = pad,
        )

        assertEquals(6, metrics.rowCount)
        assertEquals(pad, metrics.rowTopsPx[0], 1e-3f)
        assertEquals(singleH, metrics.rowHeightsPx[0], 1e-3f)
        assertEquals(pad + singleH, metrics.rowTopsPx[1], 1e-3f)
        assertEquals(twoH, metrics.rowHeightsPx[1], 1e-3f)
        assertFalse(metrics.dividerBeforeIndex[0])
        assertFalse(metrics.dividerBeforeIndex[1])
        assertFalse(metrics.dividerBeforeIndex[2])

        assertTrue(metrics.dividerBeforeIndex[3])
        assertEquals(1, metrics.dividerCenterYsPx.size)
        val expectedGroup1Top = pad + singleH + twoH * 2f + divH
        assertEquals(expectedGroup1Top, metrics.rowTopsPx[3], 1e-3f)
        assertEquals(expectedGroup1Top - divH * 0.5f, metrics.dividerCenterYsPx[0], 1e-3f)

        val expectedTotal = pad * 2f + singleH * 2f + twoH * 4f + divH
        assertEquals(expectedTotal, metrics.totalHeightPx, 1e-3f)
    }

    @Test
    fun `resolveHoveredIndexForLayout hit-tests variable-height rows and enforces cancel margins`() {
        val metrics = AmContextMenuSliderMath.computeRowLayoutMetrics(
            hasSubtitle = listOf(false, true, true, false),
            groupIds = listOf(0, 0, 1, 1),
            singleLineHeightPx = 156f,
            twoLineHeightPx = 186f,
            dividerBandHeightPx = 39f,
            topBottomPaddingPx = 24f,
        )
        val widthPx = 888f
        val marginX = 168f
        val marginY = 132f

        for (i in 0 until metrics.rowCount) {
            assertEquals(
                i,
                AmContextMenuSliderMath.resolveHoveredIndexForLayout(
                    localX = 440f,
                    localY = metrics.rowCenterY(i),
                    containerWidthPx = widthPx,
                    layout = metrics,
                    horizontalCancelMarginPx = marginX,
                    verticalCancelMarginPx = marginY,
                ),
            )
        }

        assertEquals(
            1,
            AmContextMenuSliderMath.resolveHoveredIndexForLayout(
                localX = -100f,
                localY = metrics.rowCenterY(1),
                containerWidthPx = widthPx,
                layout = metrics,
                horizontalCancelMarginPx = marginX,
                verticalCancelMarginPx = marginY,
            ),
        )
        assertEquals(
            -1,
            AmContextMenuSliderMath.resolveHoveredIndexForLayout(
                localX = -marginX - 4f,
                localY = metrics.rowCenterY(0),
                containerWidthPx = widthPx,
                layout = metrics,
                horizontalCancelMarginPx = marginX,
                verticalCancelMarginPx = marginY,
            ),
        )
        assertEquals(
            -1,
            AmContextMenuSliderMath.resolveHoveredIndexForLayout(
                localX = 440f,
                localY = metrics.totalHeightPx + marginY + 4f,
                containerWidthPx = widthPx,
                layout = metrics,
                horizontalCancelMarginPx = marginX,
                verticalCancelMarginPx = marginY,
            ),
        )
        assertEquals(
            -1,
            AmContextMenuSliderMath.resolveHoveredIndexForLayout(
                localX = Float.NaN,
                localY = 200f,
                containerWidthPx = widthPx,
                layout = metrics,
                horizontalCancelMarginPx = marginX,
                verticalCancelMarginPx = marginY,
            ),
        )
    }

    @Test
    fun `computeSliderGeometryForLayout smoothly interpolates lens height and rubber-bands overscroll`() {
        val singleH = 156f
        val twoH = 186f
        val metrics = AmContextMenuSliderMath.computeRowLayoutMetrics(
            hasSubtitle = listOf(false, true, false),
            groupIds = listOf(0, 0, 1),
            singleLineHeightPx = singleH,
            twoLineHeightPx = twoH,
            dividerBandHeightPx = 39f,
            topBottomPaddingPx = 24f,
        )

        val c0 = metrics.rowCenterY(0)
        val c1 = metrics.rowCenterY(1)
        val midY = (c0 + c1) * 0.5f

        val atRow0 = AmContextMenuSliderMath.computeSliderGeometryForLayout(c0, metrics)
        assertEquals(singleH, atRow0.heightPx, 1e-2f)
        assertEquals(0f, atRow0.overscrollPx, 1e-3f)

        val atMid = AmContextMenuSliderMath.computeSliderGeometryForLayout(midY, metrics)
        assertEquals((singleH + twoH) * 0.5f, atMid.heightPx, 1e-2f)
        assertEquals(0f, atMid.overscrollPx, 1e-3f)

        val maxOver = singleH * 0.32f
        val above = AmContextMenuSliderMath.computeSliderGeometryForLayout(-400f, metrics)
        assertTrue(above.overscrollPx < 0f && above.overscrollPx >= -maxOver - 1e-2f)
        val below = AmContextMenuSliderMath.computeSliderGeometryForLayout(metrics.totalHeightPx + 500f, metrics)
        assertTrue(below.overscrollPx > 0f && below.overscrollPx <= maxOver + 1e-2f)
    }

    @Test
    fun `computeDockStyleLensDeformation delivers exaggerated press swell and velocity-lag stretch`() {
        val rest = AmContextMenuSliderMath.computeDockStyleLensDeformation(0f, 0f, 0f)
        assertEquals(1f, rest.scaleX, 1e-4f)
        assertEquals(1f, rest.scaleY, 1e-4f)
        assertEquals(0f, rest.liquidIntensity, 1e-4f)

        val pressed = AmContextMenuSliderMath.computeDockStyleLensDeformation(0f, 0f, 1f)
        assertTrue(pressed.scaleX >= 1.05f)
        assertTrue(pressed.scaleY >= 1.15f)
        assertTrue(pressed.highlightBoost >= 0.75f && pressed.chromaticBoost >= 0.60f)

        val sliding = AmContextMenuSliderMath.computeDockStyleLensDeformation(2200f, 42f, 1f)
        assertTrue(sliding.scaleY > pressed.scaleY + 0.08f)
        assertTrue(sliding.scaleX < pressed.scaleX)
        assertTrue(sliding.chromaticBoost > pressed.chromaticBoost)

        val reduced = AmContextMenuSliderMath.computeDockStyleLensDeformation(2200f, 42f, 1f, reducedMotion = true)
        assertTrue(abs(reduced.scaleY - 1f) < abs(sliding.scaleY - 1f) * 0.45f)
    }

    @Test
    fun `computeCardJellyCoupling pulls, stretches, pivots, and tilts whole menu card cohesively`() {
        val rest = AmContextMenuSliderMath.computeCardJellyCoupling(
            sliderCenterYPx = 500f,
            containerHeightPx = 1000f,
            dragDeltaXPx = 0f,
            dragDeltaYPx = 0f,
            lagDeltaYPx = 0f,
            velocityYPxPerSec = 0f,
            overscrollPx = 0f,
            pressFraction = 0f,
            maxTranslationXPx = 18f,
            maxTranslationYPx = 36f,
        )
        assertEquals(0f, rest.translationYPx, 1e-4f)
        assertEquals(1f, rest.scaleX, 1e-4f)
        assertEquals(1f, rest.scaleY, 1e-4f)
        assertEquals(0f, rest.rotationXDeg, 1e-4f)

        val pullingDown = AmContextMenuSliderMath.computeCardJellyCoupling(
            sliderCenterYPx = 850f,
            containerHeightPx = 1000f,
            dragDeltaXPx = 24f,
            dragDeltaYPx = 260f,
            lagDeltaYPx = 45f,
            velocityYPxPerSec = 1600f,
            overscrollPx = 30f,
            pressFraction = 1f,
            maxTranslationXPx = 18f,
            maxTranslationYPx = 36f,
        )
        assertTrue(pullingDown.translationYPx > 8f && pullingDown.translationYPx <= 36f)
        assertTrue(pullingDown.scaleY > 1.03f)
        assertTrue(pullingDown.pivotY < 0.42f)
        assertTrue(pullingDown.rotationXDeg < -0.8f)

        val pullingUp = AmContextMenuSliderMath.computeCardJellyCoupling(
            sliderCenterYPx = 150f,
            containerHeightPx = 1000f,
            dragDeltaXPx = -24f,
            dragDeltaYPx = -260f,
            lagDeltaYPx = -45f,
            velocityYPxPerSec = -1600f,
            overscrollPx = -30f,
            pressFraction = 1f,
            maxTranslationXPx = 18f,
            maxTranslationYPx = 36f,
        )
        assertTrue(pullingUp.translationYPx < -8f)
        assertTrue(pullingUp.pivotY > 0.58f)
        assertTrue(pullingUp.rotationXDeg > 0.8f)
    }

    @Test
    fun `computeRowJellyFollow magnifies hovered row, shears neighbors along slide, and parts adjacent rows`() {
        val rowH = 156f
        val sliderY = 300f

        val underLens = AmContextMenuSliderMath.computeRowJellyFollow(
            rowCenterYPx = sliderY,
            rowHeightPx = rowH,
            sliderCenterYPx = sliderY,
            lagDeltaYPx = 36f,
            velocityYPxPerSec = 1400f,
            pressFraction = 1f,
            maxDragFollowPx = 16f,
            maxRepelPx = 12f,
        )
        assertTrue(underLens.scaleX > 1.02f && underLens.scaleY > 1.03f)
        assertTrue(underLens.translationYPx > 6f)

        val rowAbove = AmContextMenuSliderMath.computeRowJellyFollow(
            rowCenterYPx = sliderY - rowH,
            rowHeightPx = rowH,
            sliderCenterYPx = sliderY,
            lagDeltaYPx = 0f,
            velocityYPxPerSec = 0f,
            pressFraction = 1f,
            maxDragFollowPx = 16f,
            maxRepelPx = 12f,
        )
        val rowBelow = AmContextMenuSliderMath.computeRowJellyFollow(
            rowCenterYPx = sliderY + rowH,
            rowHeightPx = rowH,
            sliderCenterYPx = sliderY,
            lagDeltaYPx = 0f,
            velocityYPxPerSec = 0f,
            pressFraction = 1f,
            maxDragFollowPx = 16f,
            maxRepelPx = 12f,
        )
        assertTrue(rowAbove.translationYPx < -1f)
        assertTrue(rowBelow.translationYPx > 1f)
        assertEquals(-rowAbove.translationYPx, rowBelow.translationYPx, 1e-3f)

        val farRow = AmContextMenuSliderMath.computeRowJellyFollow(
            rowCenterYPx = sliderY + rowH * 4f,
            rowHeightPx = rowH,
            sliderCenterYPx = sliderY,
            lagDeltaYPx = 36f,
            velocityYPxPerSec = 1400f,
            pressFraction = 1f,
            maxDragFollowPx = 16f,
            maxRepelPx = 12f,
        )
        assertTrue(abs(farRow.translationYPx) < 0.5f && abs(farRow.scaleY - 1f) < 0.005f)
    }
}
