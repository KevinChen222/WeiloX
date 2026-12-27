package com.amplayer.navidrome.core.contextmenu

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.dp
import kotlinx.collections.immutable.persistentListOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import ui.feice.mochi.basic.MochiOpenMode

class HomePreviewPlacementCalibrationTest {

    @Test
    fun `420W calibration matches 85 percent width frame 324dp cover 20dp gap and 70 percent menu width`() {
        val light = computeHomeProminentPreviewSpec(availableWidthDp = 420f, isDarkSurface = false)
        assertEquals(356.dp, light.previewWidthDp)
        assertEquals(324.dp, light.coverSizeDp)
        assertEquals(16.dp, light.artworkInsetDp)
        assertEquals(73.dp, light.footerHeightDp)
        assertEquals(20.dp, light.menuGapDp)
        assertEquals(250.dp, light.menuWidthDp)
        assertEquals(0.23f, light.scrimAlpha, 1e-4f)

        val dark = computeHomeProminentPreviewSpec(availableWidthDp = 420f, isDarkSurface = true)
        assertEquals(0.46f, dark.scrimAlpha, 1e-4f)
    }

    @Test
    fun `tablet and short landscape viewports clamp preview dimensions cleanly`() {
        val tablet = computeHomeProminentPreviewSpec(availableWidthDp = 840f, availableHeightDp = 1024f)
        assertTrue(tablet.previewWidthDp.value <= HOME_PREVIEW_MAX_WIDTH_DP)
        assertTrue(tablet.menuWidthDp.value <= HOME_PREVIEW_MENU_MAX_WIDTH_DP)

        val shortLandscape = computeHomeProminentPreviewSpec(availableWidthDp = 720f, availableHeightDp = 420f)
        assertTrue(shortLandscape.previewWidthDp.value < 240f)
        assertTrue(shortLandscape.coverSizeDp.value < shortLandscape.previewWidthDp.value)
    }

    @Test
    fun `home prominent style calibrates width and menu gap without altering standard framed square`() {
        val cardBounds = Rect(left = 60f, top = 1779f, right = 570f, bottom = 2289f)
        val homeWidth = resolvePreferredPreviewWidthDp(
            sourceBoundsInWindow = cardBounds,
            density = 3f,
            style = AmContextMenuAlbumPreviewStyle.HOME_PROMINENT_SQUARE,
            hostWidthDp = 420f,
        )
        val standardWidth = resolvePreferredPreviewWidthDp(
            sourceBoundsInWindow = cardBounds,
            density = 3f,
            style = AmContextMenuAlbumPreviewStyle.FRAMED_SQUARE,
            hostWidthDp = 420f,
        )
        assertEquals(356.dp, homeWidth)
        assertTrue("Standard FRAMED_SQUARE width must stay compact ($standardWidth)", standardWidth.value <= 256f)

        val homeRequest = AmContextMenuRequest(
            actions = persistentListOf(AmContextMenuAction(id = "play", label = "Play")),
            anchorBoundsInRoot = cardBounds,
            albumPreview = AmContextMenuAlbumPreview(
                title = "Album",
                subtitle = "Artist",
                coverRequest = null,
                sourceArtworkBoundsInRoot = cardBounds,
                style = AmContextMenuAlbumPreviewStyle.HOME_PROMINENT_SQUARE,
            ),
            onAction = {},
        )
        val placement = resolveAmMochiMenuPlacementSpec(
            request = homeRequest,
            anchorBoundsInWindow = cardBounds,
            hostWidthPx = 1260f,
            density = 3f,
            isDarkSurface = false,
        )
        assertEquals(MochiOpenMode.Detach, placement.openMode)
        assertEquals(HOME_PREVIEW_MENU_GAP_DP, placement.anchorGapDp, 1e-4f)
        assertEquals(HOME_PREVIEW_LIGHT_SCRIM_ALPHA, placement.scrimColor.alpha, 0.01f)
    }

    @Test
    fun `launch motion starts from lifted scale overshoots slightly once and closes to resting identity`() {
        val resting = Rect(20f, 593f, 190f, 763f)
        val lifted = Rect(15f, 588f, 195f, 768f)
        val openScale = resolveHomePreviewOpenStartScale(resting, lifted, explicitOpenStartScale = 1f)
        assertEquals(180f / 170f, openScale, 1e-3f)

        val frame0 = computeHomePreviewLaunchMotionDelta(
            flightProgress = 0f,
            isOpening = true,
            openStartScale = openScale,
            enableProminentOvershoot = true,
        )
        assertEquals(openScale, frame0.scaleMultiplier, 1e-3f)
        assertEquals(0f, frame0.extraTranslationYDp, 1e-4f)

        val peak = computeHomePreviewLaunchMotionDelta(
            flightProgress = 0.675f,
            isOpening = true,
            openStartScale = openScale,
            enableProminentOvershoot = true,
        )
        assertEquals(-6f, peak.extraTranslationYDp, 0.2f)
        assertEquals(1.006f, peak.scaleMultiplier, 0.001f)

        val settled = computeHomePreviewLaunchMotionDelta(
            flightProgress = 1f,
            isOpening = true,
            openStartScale = openScale,
            enableProminentOvershoot = true,
        )
        assertEquals(1f, settled.scaleMultiplier, 1e-4f)
        assertEquals(0f, settled.extraTranslationYDp, 1e-4f)

        // Closing always returns identity so dismiss lands cleanly on resting bounds.
        val closingMid = computeHomePreviewLaunchMotionDelta(
            flightProgress = 0.65f,
            isOpening = false,
            openStartScale = openScale,
            enableProminentOvershoot = true,
        )
        assertEquals(1f, closingMid.scaleMultiplier, 1e-4f)
        assertEquals(0f, closingMid.extraTranslationYDp, 1e-4f)
    }

    @Test
    fun `small list thumbnails compute accurate startScale down to 0_10 without clipping at 0_20`() {
        val density = 3f
        val coverSizePx = 324f * density

        // 46dp search/playlist thumbnail -> 46 / 324 ≈ 0.14198 (previously clipped at 0.20f)
        val startScale46 = computePreviewArtworkStartScale(
            sourceWidthPx = 46f * density,
            localArtSizePx = coverSizePx,
        )
        assertEquals(46f / 324f, startScale46, 1e-4f)
        val compensatedCorner46 = (6f / startScale46).coerceIn(0f, 324f * 0.5f)
        assertEquals(6f, compensatedCorner46 * startScale46, 1e-3f)

        // 60dp album list thumbnail -> 60 / 324 ≈ 0.18519 (previously clipped at 0.20f)
        val startScale60 = computePreviewArtworkStartScale(
            sourceWidthPx = 60f * density,
            localArtSizePx = coverSizePx,
        )
        assertEquals(60f / 324f, startScale60, 1e-4f)

        // Ultra-small bounds still clamp safely at AM_CONTEXT_MENU_PREVIEW_MIN_START_SCALE (0.10f)
        assertEquals(
            AM_CONTEXT_MENU_PREVIEW_MIN_START_SCALE,
            computePreviewArtworkStartScale(sourceWidthPx = 12f * density, localArtSizePx = coverSizePx),
            1e-4f,
        )
        assertEquals(1f, computePreviewArtworkStartScale(sourceWidthPx = 0f, localArtSizePx = coverSizePx), 1e-4f)
    }
}
