package com.amplayer.navidrome.ui.player

import androidx.compose.ui.geometry.Rect
import com.amplayer.navidrome.core.contextmenu.AmContextMenuAction
import com.amplayer.navidrome.core.contextmenu.AmContextMenuState
import kotlinx.collections.immutable.persistentListOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NowPlayingLyricsSheetHandoffTest {

    private val topRightAnchor = Rect(1120f, 140f, 1236f, 256f)

    @Test
    fun handoffSynchronouslyDismissesActiveContextMenuBeforeOpeningLyricsControlsSheet() {
        val contextMenu = AmContextMenuState()
        val uiController = NowPlayingUiController(initialSubView = NowPlayingSubView.LYRICS)
        var interactionEpoch = 0
        val events = mutableListOf<String>()

        contextMenu.show(
            actions = persistentListOf(AmContextMenuAction(id = "lyrics_controls", label = "Lyrics Controls")),
            anchorId = "lyrics_more",
            anchorBoundsInRoot = topRightAnchor,
            onAction = { action ->
                if (action.id == "lyrics_controls") {
                    handoffContextMenuToLyricsControlsSheet(
                        contextMenu = contextMenu,
                        onLyricsControlsInteraction = {
                            assertFalse("Context menu must already be torn down before interaction bump", contextMenu.isOverlayActive)
                            interactionEpoch += 1
                            events += "interaction"
                        },
                        onOpenLyricsControlsSheet = {
                            assertFalse("Context menu must already be torn down before sheet opens", contextMenu.isOverlayActive)
                            uiController.openLyricsControlsSheet()
                            events += "open_sheet"
                        },
                    )
                }
            },
        )

        assertTrue(contextMenu.isVisible)
        assertTrue(contextMenu.isOverlayActive)
        assertEquals(0L, contextMenu.immediateDismissEpoch)

        assertTrue(contextMenu.invokeActionById("lyrics_controls"))

        assertNull(contextMenu.currentRequest)
        assertFalse(contextMenu.isVisible)
        assertFalse(contextMenu.isOverlayMounted)
        assertFalse(contextMenu.isOverlayActive)
        assertEquals(1L, contextMenu.immediateDismissEpoch)
        assertTrue(uiController.showLyricsControlsSheet)
        assertEquals(1, interactionEpoch)
        assertEquals(listOf("interaction", "open_sheet"), events)
    }

    @Test
    fun handoffAlsoTearsDownAlreadyClosingMenuOverlayWithoutOccludingFrames() {
        val contextMenu = AmContextMenuState()
        val uiController = NowPlayingUiController(initialSubView = NowPlayingSubView.LYRICS)

        contextMenu.show(
            actions = persistentListOf(AmContextMenuAction(id = "share", label = "Share")),
            anchorId = "lyrics_more",
            anchorBoundsInRoot = topRightAnchor,
            onAction = {},
        )
        // Normal dismiss leaves isOverlayMounted = true while the close morph runs.
        contextMenu.dismiss()
        assertFalse(contextMenu.isVisible)
        assertTrue(contextMenu.isOverlayMounted)
        assertTrue(contextMenu.isOverlayActive)
        assertTrue(shouldDismissContextMenuForLyricsControlsSheet(showLyricsControlsSheet = true, isContextMenuOverlayActive = contextMenu.isOverlayActive))

        handoffContextMenuToLyricsControlsSheet(
            contextMenu = contextMenu,
            onLyricsControlsInteraction = {},
            onOpenLyricsControlsSheet = uiController::openLyricsControlsSheet,
        )

        assertFalse(contextMenu.isOverlayActive)
        assertFalse(contextMenu.isOverlayMounted)
        assertEquals(1L, contextMenu.immediateDismissEpoch)
        assertTrue(uiController.showLyricsControlsSheet)
        assertFalse(shouldDismissContextMenuForLyricsControlsSheet(showLyricsControlsSheet = true, isContextMenuOverlayActive = contextMenu.isOverlayActive))
        assertFalse(shouldDismissContextMenuForLyricsControlsSheet(showLyricsControlsSheet = false, isContextMenuOverlayActive = true))
    }

    @Test
    fun menuBackdropStaysContinuouslyActiveAndUnfrozenAcrossLyricsControlsSheetLifecycle() {
        val uiController = NowPlayingUiController(initialSubView = NowPlayingSubView.LYRICS)

        // Idle lyrics screen: menu backdrop stays off.
        assertFalse(
            NowPlayingGlassOverlayMath.shouldKeepMenuBackdropActive(
                isContextMenuActive = false,
                showGoToSheet = false,
                showQualityDialog = false,
                isQualityOverlayMounted = false,
                showExtrasSheet = false,
                isExtrasOverlayMounted = false,
                showHifiDspSheet = false,
                isHifiDspOverlayMounted = false,
                showLyricsControlsSheet = uiController.showLyricsControlsSheet,
                isLyricsControlsOverlayMounted = uiController.isLyricsControlsOverlayMounted,
            ),
        )

        // Opening sheet immediately keeps menu backdrop active on Frame 0 even after context menu tears down.
        uiController.openLyricsControlsSheet()
        assertTrue(
            NowPlayingGlassOverlayMath.shouldKeepMenuBackdropActive(
                isContextMenuActive = false,
                showGoToSheet = false,
                showQualityDialog = false,
                isQualityOverlayMounted = false,
                showExtrasSheet = false,
                isExtrasOverlayMounted = false,
                showHifiDspSheet = false,
                isHifiDspOverlayMounted = false,
                showLyricsControlsSheet = uiController.showLyricsControlsSheet,
                isLyricsControlsOverlayMounted = uiController.isLyricsControlsOverlayMounted,
            ),
        )

        // Closing transition: showLyricsControlsSheet = false while overlay remains mounted until alpha settles to 0.
        uiController.isLyricsControlsOverlayMounted = true
        uiController.dismissLyricsControlsSheet()
        assertTrue(
            NowPlayingGlassOverlayMath.shouldKeepMenuBackdropActive(
                isContextMenuActive = false,
                showGoToSheet = false,
                showQualityDialog = false,
                isQualityOverlayMounted = false,
                showExtrasSheet = false,
                isExtrasOverlayMounted = false,
                showHifiDspSheet = false,
                isHifiDspOverlayMounted = false,
                showLyricsControlsSheet = uiController.showLyricsControlsSheet,
                isLyricsControlsOverlayMounted = uiController.isLyricsControlsOverlayMounted,
            ),
        )
        // Live lyrics must keep updating behind the translucent sheet (never frozen).
        assertFalse(
            NowPlayingGlassOverlayMath.shouldFreezeAnchoredOverlayBackdrop(
                isContextMenuActive = false,
                showGoToSheet = false,
                isAnchoredOverlayMounted = true,
                showLyricsControlsSheet = false,
                isLyricsControlsOverlayMounted = true,
            ),
        )

        // Fully unmounted: menu backdrop turns off cleanly for zero idle overhead.
        uiController.isLyricsControlsOverlayMounted = false
        assertFalse(
            NowPlayingGlassOverlayMath.shouldKeepMenuBackdropActive(
                isContextMenuActive = false,
                showGoToSheet = false,
                showQualityDialog = false,
                isQualityOverlayMounted = false,
                showExtrasSheet = false,
                isExtrasOverlayMounted = false,
                showHifiDspSheet = false,
                isHifiDspOverlayMounted = false,
                showLyricsControlsSheet = uiController.showLyricsControlsSheet,
                isLyricsControlsOverlayMounted = uiController.isLyricsControlsOverlayMounted,
            ),
        )
    }
}
