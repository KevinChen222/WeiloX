package com.amplayer.navidrome.core.contextmenu

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.core.designsystem.components.AmIcons
import com.amplayer.navidrome.core.liquidmenu.LiquidMenuDragSession
import com.amplayer.navidrome.core.liquidmenu.LiquidMenuVerticalPreference
import kotlinx.collections.immutable.persistentListOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ui.feice.mochi.basic.MochiAlign
import ui.feice.mochi.basic.MochiAnchoredMenuController
import ui.feice.mochi.basic.MochiOpenMode

class ContextMenuMochiHostTest {

    @Test
    fun standardButtonMenuUsesCoverModeWithZeroGapAndSourceHiding() {
        val rightButton = Rect(left = 930f, top = 120f, right = 1038f, bottom = 228f)
        val request = AmContextMenuRequest(
            actions = persistentListOf(AmContextMenuAction(id = "next", label = "插播")),
            anchorBoundsInRoot = rightButton,
            anchorGapDp = 0f,
            verticalPreference = LiquidMenuVerticalPreference.PREFER_BELOW,
            hideTriggerSource = true,
            onAction = {},
        )

        val spec = resolveAmMochiMenuPlacementSpec(
            request = request,
            anchorBoundsInWindow = rightButton,
            hostWidthPx = 1080f,
            density = 3f,
        )

        assertEquals(MochiOpenMode.Cover, spec.openMode)
        assertEquals(0f, spec.anchorGapDp, 1e-4f)
        assertFalse(spec.preferAbove)
        assertEquals(MochiAlign.End, spec.align)
        assertTrue(spec.shouldHideTriggerSource)
        assertEquals(Color.Transparent, spec.scrimColor)
    }

    @Test
    fun leftSideCompactButtonAlignsStartInCoverMode() {
        val leftButton = Rect(left = 48f, top = 120f, right = 156f, bottom = 228f)
        val request = AmContextMenuRequest(
            actions = persistentListOf(AmContextMenuAction(id = "sort", label = "排序")),
            anchorBoundsInRoot = leftButton,
            anchorGapDp = 0f,
            onAction = {},
        )

        val spec = resolveAmMochiMenuPlacementSpec(
            request = request,
            anchorBoundsInWindow = leftButton,
            hostWidthPx = 1080f,
            density = 3f,
        )

        assertEquals(MochiOpenMode.Cover, spec.openMode)
        assertEquals(MochiAlign.Start, spec.align)
        assertTrue(spec.shouldHideTriggerSource)
    }

    @Test
    fun wideMiniPlayerBarUsesDetachModeAboveCenterWithoutHidingSource() {
        val miniPlayerBar = Rect(left = 36f, top = 1980f, right = 1044f, bottom = 2160f)
        val request = AmContextMenuRequest(
            actions = persistentListOf(AmContextMenuAction(id = "fav", label = "喜爱")),
            anchorBoundsInRoot = miniPlayerBar,
            anchorGapDp = 10f,
            verticalPreference = LiquidMenuVerticalPreference.PREFER_ABOVE,
            hideTriggerSource = false,
            onAction = {},
        )

        val spec = resolveAmMochiMenuPlacementSpec(
            request = request,
            anchorBoundsInWindow = miniPlayerBar,
            hostWidthPx = 1080f,
            density = 3f,
        )

        assertEquals(MochiOpenMode.Detach, spec.openMode)
        assertEquals(10f, spec.anchorGapDp, 1e-4f)
        assertTrue(spec.preferAbove)
        assertEquals(MochiAlign.Center, spec.align)
        assertFalse(spec.shouldHideTriggerSource)
        assertEquals(Color.Transparent, spec.scrimColor)
    }

    @Test
    fun explicitGapPopoverUsesDetachModeRespectingVerticalPreference() {
        val titleAnchor = Rect(left = 72f, top = 1500f, right = 420f, bottom = 1600f)
        val request = AmContextMenuRequest(
            actions = persistentListOf(AmContextMenuAction(id = "goto_album", label = "前往专辑")),
            anchorBoundsInRoot = titleAnchor,
            anchorGapDp = 8f,
            verticalPreference = LiquidMenuVerticalPreference.PREFER_ABOVE,
            hideTriggerSource = false,
            onAction = {},
        )

        val spec = resolveAmMochiMenuPlacementSpec(
            request = request,
            anchorBoundsInWindow = titleAnchor,
            hostWidthPx = 1080f,
            density = 3f,
        )

        assertEquals(MochiOpenMode.Detach, spec.openMode)
        assertEquals(8f, spec.anchorGapDp, 1e-4f)
        assertTrue(spec.preferAbove)
        assertEquals(MochiAlign.Start, spec.align)
        assertFalse(spec.shouldHideTriggerSource)
    }

    @Test
    fun buildMochiAnchoredMenuItemsPreservesMetadataGroupsTintsAndTestTags() {
        val brandAccent = Color(0xFFFA233B)
        val customGold = Color(0xFFFFD60A)
        val selected = mutableListOf<String>()
        val actions = listOf(
            AmContextMenuAction(
                id = "play_next",
                label = "插播",
                icon = AmIcons.MusicNote,
                groupId = 0,
            ),
            AmContextMenuAction(
                id = "favorite",
                label = "喜爱",
                icon = AmIcons.StarFilled,
                isActive = true,
                activeTint = customGold,
                groupId = 0,
                testTag = "custom_fav_tag",
            ),
            AmContextMenuAction(
                id = "speed",
                label = "播放速度",
                subtitle = "1.0x",
                showChevron = true,
                isActive = true,
                groupId = 1,
            ),
            AmContextMenuAction(
                id = "delete",
                label = "删除",
                isDestructive = true,
                isActive = true,
                activeTint = customGold,
                groupId = 2,
            ),
        )

        val items = buildMochiAnchoredMenuItems(
            actions = actions,
            brandAccent = brandAccent,
            onSelect = { selected.add(it.id) },
        )

        assertEquals(4, items.size)

        assertEquals("play_next", items[0].id)
        assertEquals("插播", items[0].label)
        assertEquals(AmIcons.MusicNote, items[0].icon)
        assertEquals(0, items[0].groupIndex)
        assertNull(items[0].activeTint)
        assertEquals("context_menu_action_play_next", items[0].testTag)

        assertEquals("custom_fav_tag", items[1].testTag)
        assertEquals(customGold, items[1].activeTint)
        assertFalse(items[1].destructive)

        assertEquals("1.0x", items[2].subtitle)
        assertTrue(items[2].showChevron)
        assertEquals(brandAccent, items[2].activeTint)
        assertEquals(1, items[2].groupIndex)

        assertTrue(items[3].destructive)
        assertNull("Destructive item must not be overridden by activeTint", items[3].activeTint)
        assertEquals(2, items[3].groupIndex)

        items[2].onClick()
        assertEquals(listOf("speed"), selected)
    }

    @Test
    fun dispatchActionArmsMochiReopenSuppressionOnNormalDismissOnly() {
        val state = AmContextMenuState()
        val dragSession = LiquidMenuDragSession()
        val mochiController = MochiAnchoredMenuController()
        val anchorWindow = Rect(left = 910f, top = 110f, right = 1020f, bottom = 220f)
        val action = AmContextMenuAction(id = "share", label = "共享")

        state.show(
            actions = persistentListOf(action),
            anchorId = "more_btn",
            anchorBoundsInRoot = anchorWindow,
            onAction = {},
        )
        val req = requireNotNull(state.currentRequest)

        assertTrue(
            dispatchAmContextMenuAction(
                state = state,
                dragSession = dragSession,
                expectedRequest = req,
                action = action,
                mochiController = mochiController,
                anchorBoundsInWindow = anchorWindow,
            ),
        )

        assertNull(state.currentRequest)
        assertTrue(
            "Normal dismissal must arm Mochi 280ms reopen suppression for anchor",
            mochiController.isReopenSuppressed(anchorWindow),
        )
    }

    @Test
    fun albumPreviewDefaultsToHomeProminentSquareAndLegacyFramedSquareRetainsTenDpGap() {
        val gridCardBounds = Rect(left = 60f, top = 420f, right = 540f, bottom = 900f)
        val defaultPreview = AmContextMenuAlbumPreview(
            title = "In Rainbows",
            subtitle = "Radiohead",
            coverRequest = null,
            sourceArtworkBoundsInRoot = gridCardBounds,
        )
        assertEquals(AmContextMenuAlbumPreviewStyle.HOME_PROMINENT_SQUARE, defaultPreview.style)
        val defaultRequest = AmContextMenuRequest(
            actions = persistentListOf(AmContextMenuAction(id = "play", label = "播放")),
            anchorBoundsInRoot = gridCardBounds,
            anchorGapDp = 0f,
            verticalPreference = LiquidMenuVerticalPreference.PREFER_ABOVE,
            hideTriggerSource = true,
            albumPreview = defaultPreview,
            onAction = {},
        )

        val defaultDarkSpec = resolveAmMochiMenuPlacementSpec(
            request = defaultRequest,
            anchorBoundsInWindow = gridCardBounds,
            hostWidthPx = 1080f,
            density = 3f,
            isDarkSurface = true,
        )
        assertEquals(MochiOpenMode.Detach, defaultDarkSpec.openMode)
        assertEquals(HOME_PREVIEW_MENU_GAP_DP, defaultDarkSpec.anchorGapDp, 1e-4f)
        assertFalse(defaultDarkSpec.preferAbove)
        assertTrue(defaultDarkSpec.shouldHideTriggerSource)
        assertEquals(Color.Black.copy(alpha = HOME_PREVIEW_DARK_SCRIM_ALPHA), defaultDarkSpec.scrimColor)

        val defaultLightSpec = resolveAmMochiMenuPlacementSpec(
            request = defaultRequest,
            anchorBoundsInWindow = gridCardBounds,
            hostWidthPx = 1080f,
            density = 3f,
            isDarkSurface = false,
        )
        assertEquals(MochiOpenMode.Detach, defaultLightSpec.openMode)
        assertEquals(HOME_PREVIEW_MENU_GAP_DP, defaultLightSpec.anchorGapDp, 1e-4f)
        assertTrue(defaultLightSpec.shouldHideTriggerSource)
        assertEquals(Color.Black.copy(alpha = HOME_PREVIEW_LIGHT_SCRIM_ALPHA), defaultLightSpec.scrimColor)

        val framedRequest = defaultRequest.copy(
            albumPreview = defaultPreview.copy(style = AmContextMenuAlbumPreviewStyle.FRAMED_SQUARE),
        )
        val framedDarkSpec = resolveAmMochiMenuPlacementSpec(
            request = framedRequest,
            anchorBoundsInWindow = gridCardBounds,
            hostWidthPx = 1080f,
            density = 3f,
            isDarkSurface = true,
        )
        assertEquals(10f, framedDarkSpec.anchorGapDp, 1e-4f)
        assertEquals(Color.Black.copy(alpha = 0.46f), framedDarkSpec.scrimColor)

        val framedLightSpec = resolveAmMochiMenuPlacementSpec(
            request = framedRequest,
            anchorBoundsInWindow = gridCardBounds,
            hostWidthPx = 1080f,
            density = 3f,
            isDarkSurface = false,
        )
        assertEquals(10f, framedLightSpec.anchorGapDp, 1e-4f)
        assertEquals(Color.Black.copy(alpha = 0.36f), framedLightSpec.scrimColor)
    }

    @Test
    fun resolvePreferredPreviewWidthDpHandlesDefaultHomeProminentAndFramedSquareBounds() {
        val density = 3f
        val framedStyle = AmContextMenuAlbumPreviewStyle.FRAMED_SQUARE

        // Default style resolves to HOME_PROMINENT_SQUARE (356dp on 420W reference viewport)
        val carouselCard = Rect(left = 0f, top = 0f, right = 150f * density, bottom = 190f * density)
        assertEquals(356.dp, resolvePreferredPreviewWidthDp(carouselCard, density, hostWidthDp = 420f))
        assertEquals(356.dp, resolvePreferredPreviewWidthDp(null, density, hostWidthDp = 420f))

        // Explicit FRAMED_SQUARE retains legacy compact sizing
        assertEquals(216.dp, resolvePreferredPreviewWidthDp(carouselCard, density, style = framedStyle))

        // Mid grid card (200dp x 240dp): 200 * 1.15 = 230dp
        val midGridCard = Rect(left = 0f, top = 0f, right = 200f * density, bottom = 240f * density)
        assertEquals(230.dp, resolvePreferredPreviewWidthDp(midGridCard, density, style = framedStyle))

        // Large grid card (236dp x 260dp): 236 * 1.15 = 271.4 -> clamped to 256dp
        val largeGridCard = Rect(left = 0f, top = 0f, right = 236f * density, bottom = 260f * density)
        assertEquals(256.dp, resolvePreferredPreviewWidthDp(largeGridCard, density, style = framedStyle))

        // Hero cards (> 240dp): min(sourceW, 272dp)
        val mediumHeroCard = Rect(left = 0f, top = 0f, right = 255f * density, bottom = 300f * density)
        assertEquals(255.dp, resolvePreferredPreviewWidthDp(mediumHeroCard, density, style = framedStyle))

        val wideHeroCard = Rect(left = 0f, top = 0f, right = 310f * density, bottom = 360f * density)
        assertEquals(272.dp, resolvePreferredPreviewWidthDp(wideHeroCard, density, style = framedStyle))

        // Wide list row (360dp x 68dp, height < width * 0.6): fixed 224dp even though width > 240dp
        val wideListRow = Rect(left = 0f, top = 0f, right = 360f * density, bottom = 68f * density)
        assertEquals(224.dp, resolvePreferredPreviewWidthDp(wideListRow, density, style = framedStyle))

        // Narrower list row (220dp x 60dp, height < width * 0.6): fixed 224dp
        val compactListRow = Rect(left = 0f, top = 0f, right = 220f * density, bottom = 60f * density)
        assertEquals(224.dp, resolvePreferredPreviewWidthDp(compactListRow, density, style = framedStyle))

        // Null and empty bounds fall back cleanly to 224dp for explicit FRAMED_SQUARE
        assertEquals(224.dp, resolvePreferredPreviewWidthDp(null, density, style = framedStyle))
        assertEquals(224.dp, resolvePreferredPreviewWidthDp(Rect.Zero, density, style = framedStyle))
    }

    @Test
    fun contextMenuStateShowForwardsOptionalAlbumPreview() {
        val state = AmContextMenuState()
        val action = AmContextMenuAction(id = "play", label = "播放")

        state.show(
            actions = persistentListOf(action),
            onAction = {},
        )
        assertNull(state.currentRequest?.albumPreview)

        val preview = AmContextMenuAlbumPreview(
            title = "Kid A",
            subtitle = "Radiohead",
            coverRequest = null,
            sourceCornerRadiusDp = 12f,
        )
        state.show(
            actions = persistentListOf(action),
            albumPreview = preview,
            onAction = {},
        )
        assertEquals(preview, state.currentRequest?.albumPreview)
        // Compact fallback footer offset (64dp = 76dp 2-line footer - 12dp top artwork inset)
        // pairs with wrapContentHeight() intrinsic measurement so 1-line & 2-line cards have symmetric 12dp margins.
        assertEquals(12f, AM_CONTEXT_MENU_PREVIEW_ARTWORK_INSET_DP, 1e-4f)
        assertEquals(64f, AM_CONTEXT_MENU_PREVIEW_FOOTER_HEIGHT_DP, 1e-4f)
    }

    @Test
    fun previewCardChromeAndFooterAlphasFadeOutBeforeLanding() {
        assertEquals(0f, computePreviewCardChromeAlpha(0f), 1e-4f)
        assertEquals(0f, computePreviewCardChromeAlpha(0.06f), 1e-4f)
        assertTrue(computePreviewCardChromeAlpha(0.28f) in 0.40f..0.60f)
        assertEquals(1f, computePreviewCardChromeAlpha(0.50f), 1e-4f)
        assertEquals(1f, computePreviewCardChromeAlpha(1f), 1e-4f)

        assertEquals(0f, computePreviewCardFooterAlpha(0f), 1e-4f)
        assertEquals(0f, computePreviewCardFooterAlpha(0.14f), 1e-4f)
        assertTrue(computePreviewCardFooterAlpha(0.30f) in 0.40f..0.65f)
        assertEquals(1f, computePreviewCardFooterAlpha(0.45f), 1e-4f)
        assertEquals(1f, computePreviewCardFooterAlpha(1f), 1e-4f)
    }

    @Test
    fun dragSessionUpdateMountedAnchorSupportsSmoothSourceVisibilityAlpha() {
        val session = LiquidMenuDragSession()
        val bounds = Rect(40f, 1800f, 520f, 2280f)

        session.updateMountedAnchor(
            anchorId = "album_1",
            anchorBoundsInRoot = bounds,
            hidden = true,
            sourceAlpha = 0f,
        )
        assertTrue(session.isOverlayHidingSource)
        assertEquals(0f, session.sourceVisibilityAlpha, 1e-4f)
        assertEquals(0f, session.triggerVisibilityAlpha("album_1"), 1e-4f)

        session.updateMountedAnchor(
            anchorId = "album_1",
            anchorBoundsInRoot = bounds,
            hidden = true,
            sourceAlpha = 0.55f,
        )
        assertTrue(session.isOverlayHidingSource)
        assertEquals(0.55f, session.sourceVisibilityAlpha, 1e-4f)
        assertEquals(0.55f, session.triggerVisibilityAlpha("album_1"), 1e-4f)

        // Reaching full alpha clears hiding state cleanly back to the zero-layer fast path
        session.updateMountedAnchor(
            anchorId = "album_1",
            anchorBoundsInRoot = bounds,
            hidden = true,
            sourceAlpha = 1f,
        )
        assertFalse(session.isOverlayHidingSource)
        assertEquals(1f, session.sourceVisibilityAlpha, 1e-4f)
        assertEquals(1f, session.triggerVisibilityAlpha("album_1"), 1e-4f)
    }

    @Test
    fun unmountedOverlayNeverHidesSourceEvenIfTriggerHiddenIsTrue() {
        assertTrue(
            resolveShouldHideContextMenuSource(
                isOverlayMounted = true,
                shouldHideTriggerSource = true,
                triggerHidden = true,
            ),
        )
        assertFalse(
            "Post-close unmounted overlay must never keep source hidden",
            resolveShouldHideContextMenuSource(
                isOverlayMounted = false,
                shouldHideTriggerSource = true,
                triggerHidden = true,
            ),
        )
        assertFalse(
            resolveShouldHideContextMenuSource(
                isOverlayMounted = true,
                shouldHideTriggerSource = false,
                triggerHidden = true,
            ),
        )
    }

    @Test
    fun convertWindowRectToRootAndPreviewScrimAlphaSupportZoomHandoff() {
        val inWindow = Rect(left = 120f, top = 460f, right = 720f, bottom = 1060f)
        val offset = Offset(x = 0f, y = 96f)
        val inRoot = convertWindowRectToRoot(rectInWindow = inWindow, rootToWindowOffset = offset)
        assertEquals(Rect(left = 120f, top = 364f, right = 720f, bottom = 964f), inRoot)

        // Non-finite offset degrades safely without producing NaN coordinates
        val fallback = convertWindowRectToRoot(rectInWindow = inWindow, rootToWindowOffset = Offset(Float.NaN, Float.POSITIVE_INFINITY))
        assertEquals(inWindow, fallback)

        // Preview scrim alpha helper matches placement spec exactly for Frame-0 scrim handoff
        assertEquals(0.46f, resolveAmContextMenuPreviewScrimAlpha(isDarkSurface = true), 1e-4f)
        assertEquals(0.36f, resolveAmContextMenuPreviewScrimAlpha(isDarkSurface = false), 1e-4f)

        // Preview click callback receives live artwork rect and reports zoom-handoff boolean
        var capturedBounds: Rect? = null
        val preview = AmContextMenuAlbumPreview(
            title = "OK Computer",
            subtitle = "Radiohead",
            coverRequest = null,
            onPreviewClick = { liveRect ->
                capturedBounds = liveRect
                true
            },
        )
        assertEquals(AM_CONTEXT_MENU_PREVIEW_ARTWORK_CORNER_DP, preview.sourceCornerRadiusDp, 1e-4f)
        assertEquals(true, preview.onPreviewClick?.invoke(inRoot))
        assertEquals(inRoot, capturedBounds)
    }

    @Test
    fun fullBleedHeroPreviewResolvesOutwardLiftWidthAndPortraitAspectWithoutRegressingSquareCards() {
        val density = 3f
        val heroBounds = Rect(left = 20f * density, top = 210f * density, right = 292f * density, bottom = 530f * density)

        val heroWidth = resolvePreferredPreviewWidthDp(
            sourceBoundsInWindow = heroBounds,
            density = density,
            style = AmContextMenuAlbumPreviewStyle.FULL_BLEED_HERO,
        )
        assertTrue(
            "Full-bleed hero must lift slightly wider than 272dp so open never shrinks inward",
            heroWidth.value > 272f && heroWidth.value <= 282f,
        )
        assertEquals(272f * 1.03f, heroWidth.value, 0.01f)

        val heroPreview = AmContextMenuAlbumPreview(
            title = "Pink Friday",
            subtitle = "Nicki Minaj · 2010",
            coverRequest = null,
            sourceArtworkBoundsInRoot = heroBounds,
            sourceCornerRadiusDp = 16f,
            style = AmContextMenuAlbumPreviewStyle.FULL_BLEED_HERO,
            artworkAspectRatio = 272f / 320f,
            openStartPressScale = 0.96f,
        )
        assertEquals(272f / 320f, resolvePreviewArtworkAspectRatio(heroPreview, heroBounds), 1e-4f)

        // Explicit 1f aspect on FULL_BLEED_HERO derives portrait aspect cleanly from source bounds
        val derivedHeroPreview = heroPreview.copy(artworkAspectRatio = 1f)
        assertEquals(272f / 320f, resolvePreviewArtworkAspectRatio(derivedHeroPreview, heroBounds), 1e-4f)

        // Standard square album cards default to HOME_PROMINENT_SQUARE and stay 1:1 square
        val squarePreview = AmContextMenuAlbumPreview(
            title = "In Rainbows",
            subtitle = "Radiohead",
            coverRequest = null,
            sourceArtworkBoundsInRoot = heroBounds,
        )
        assertEquals(AmContextMenuAlbumPreviewStyle.HOME_PROMINENT_SQUARE, squarePreview.style)
        assertEquals(1f, resolvePreviewArtworkAspectRatio(squarePreview, heroBounds), 1e-4f)
        assertEquals(20f, AM_CONTEXT_MENU_PREVIEW_CARD_CORNER_DP, 1e-4f)
    }

    @Test
    fun framedHeroPreviewMorphAndCrossfadeAreDisjointAndZeroPxAtLanding() {
        val density = 3f
        val sourceW = 272f * density
        val sourceH = 320f * density
        val targetW = 272f * density
        val insetPx = AM_CONTEXT_MENU_PREVIEW_ARTWORK_INSET_DP * density
        val localArtSizePx = targetW - 2f * insetPx
        val startScale = sourceW / localArtSizePx

        // Portrait morph at p = 0 maps to exact resting 272x320 screen bounds (0.00px delta)
        val landingMorph = computePreviewArtworkMorphState(
            localArtSizePx = localArtSizePx,
            sourceWidthPx = sourceW,
            sourceHeightPx = sourceH,
            flightProgress = 0f,
        )
        assertTrue(landingMorph.isPortraitMorphing)
        assertEquals(sourceH, landingMorph.liveLocalHeightPx * startScale, 1e-2f)
        assertEquals(sourceH / sourceW, landingMorph.cropScale, 1e-4f)
        assertEquals(localArtSizePx, landingMorph.clipWidthPx * landingMorph.cropScale, 1e-2f)

        // Hero overlay scale cancels Layer-3 startScale identically (1.000x resting text/blur scale)
        val overlayScale = localArtSizePx / sourceW
        assertEquals(1f, overlayScale * startScale, 1e-5f)

        // Portrait morph completes cleanly into 1:1 square by p = 0.52 (before footer ramps in)
        val settledMorph = computePreviewArtworkMorphState(
            localArtSizePx = localArtSizePx,
            sourceWidthPx = sourceW,
            sourceHeightPx = sourceH,
            flightProgress = 0.52f,
        )
        assertFalse(settledMorph.isPortraitMorphing)
        assertEquals(localArtSizePx, settledMorph.liveLocalHeightPx, 1e-3f)
        assertEquals(1f, settledMorph.cropScale, 1e-4f)
        assertEquals(0f, settledMorph.clipLeftPx, 1e-4f)
        assertEquals(localArtSizePx, settledMorph.clipWidthPx, 1e-3f)

        // Even under landscape shrink (narrower targetWidthDp), landing still matches 272x320 exactly
        val shrunkLocalArtPx = (210f - 2f * AM_CONTEXT_MENU_PREVIEW_ARTWORK_INSET_DP) * density
        val shrunkStartScale = sourceW / shrunkLocalArtPx
        val shrunkLanding = computePreviewArtworkMorphState(
            localArtSizePx = shrunkLocalArtPx,
            sourceWidthPx = sourceW,
            sourceHeightPx = sourceH,
            flightProgress = 0f,
        )
        assertEquals(sourceH, shrunkLanding.liveLocalHeightPx * shrunkStartScale, 1e-2f)

        // Square source cards take the invariant 1:1 fast path across all flight progress
        val squareMorph = computePreviewArtworkMorphState(
            localArtSizePx = localArtSizePx,
            sourceWidthPx = 156f * density,
            sourceHeightPx = 156f * density,
            flightProgress = 0f,
        )
        assertFalse(squareMorph.isPortraitMorphing)
        assertEquals(1f, squareMorph.cropScale, 1e-4f)
        assertEquals(localArtSizePx, squareMorph.liveLocalHeightPx, 1e-3f)

        // Hero editorial overlay (0.00..0.40) and framed footer (0.50..0.84) are strictly disjoint
        assertEquals(1f, computePreviewCardHeroOverlayAlpha(0f), 1e-4f)
        assertEquals(0.5f, computePreviewCardHeroOverlayAlpha(0.20f), 1e-2f)
        assertEquals(0f, computePreviewCardHeroOverlayAlpha(0.40f), 1e-4f)
        assertEquals(0f, computePreviewCardHeroOverlayAlpha(1f), 1e-4f)
        assertEquals(1f, computePreviewCardHeroOverlayAlpha(Float.NaN), 1e-4f)

        assertEquals(0f, computePreviewCardFooterAlpha(0f, hasHeroOverlay = true), 1e-4f)
        assertEquals(0f, computePreviewCardFooterAlpha(0.40f, hasHeroOverlay = true), 1e-4f)
        assertEquals(0f, computePreviewCardFooterAlpha(0.50f, hasHeroOverlay = true), 1e-4f)
        assertEquals(0.5f, computePreviewCardFooterAlpha(0.67f, hasHeroOverlay = true), 1e-2f)
        assertEquals(1f, computePreviewCardFooterAlpha(0.84f, hasHeroOverlay = true), 1e-4f)
        assertEquals(1f, computePreviewCardFooterAlpha(1f, hasHeroOverlay = true), 1e-4f)

        // Standard square album cards keep the original 0.14..0.45 footer ramp unchanged
        assertEquals(0f, computePreviewCardFooterAlpha(0.14f, hasHeroOverlay = false), 1e-4f)
        assertTrue(computePreviewCardFooterAlpha(0.30f, hasHeroOverlay = false) in 0.45f..0.58f)
        assertEquals(1f, computePreviewCardFooterAlpha(0.45f, hasHeroOverlay = false), 1e-4f)
    }
}
