package com.amplayer.navidrome.ui.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NowPlayingUiControllerTest {

    @Test
    fun subViewAndWidePanelTransitionsPreserveLastDetailAndCloseLyricsCleanly() {
        val controller = NowPlayingUiController()

        assertEquals(NowPlayingSubView.CONTROLS, controller.subView)
        assertEquals(NowPlayingSubView.QUEUE, controller.wideRightPanel)
        assertFalse(controller.isLyricsMode(isWideLayout = false))
        assertFalse(controller.isLyricsMode(isWideLayout = true))

        controller.openSubView(NowPlayingSubView.LYRICS)
        assertEquals(NowPlayingSubView.LYRICS, controller.subView)
        assertEquals(NowPlayingSubView.LYRICS, controller.lastDetailSubView)
        assertEquals(NowPlayingSubView.LYRICS, controller.wideRightPanel)
        assertTrue(controller.isLyricsMode(isWideLayout = false))
        assertTrue(controller.isLyricsMode(isWideLayout = true))

        controller.openLyricsControlsSheet()
        assertTrue(controller.showLyricsControlsSheet)

        controller.closeLyrics()
        assertEquals(NowPlayingSubView.CONTROLS, controller.subView)
        assertEquals(NowPlayingSubView.QUEUE, controller.wideRightPanel)
        assertEquals(NowPlayingSubView.LYRICS, controller.lastDetailSubView)
        assertFalse(controller.showLyricsControlsSheet)

        controller.openQueue()
        assertEquals(NowPlayingSubView.QUEUE, controller.subView)
        assertEquals(NowPlayingSubView.QUEUE, controller.lastDetailSubView)
        assertEquals(NowPlayingSubView.QUEUE, controller.wideRightPanel)
    }

    @Test
    fun dismissSubOverlaysClearsAllModalFlagsAndSyncSongKeyDismissesTrackModals() {
        val controller = NowPlayingUiController()
        controller.openExtrasSheet()
        controller.openQualityDialog()
        controller.openLyricsShareSheet(initialLineIndex = 3)
        controller.openHifiDspSheet()
        controller.openGoToSheet(fromCompactHeader = true)
        controller.openArtworkViewer()
        controller.openRatingPopover()
        controller.openLyricsControlsSheet()

        assertTrue(controller.hasAnyModalOverlayOpen)
        assertEquals(3, controller.shareSheetInitialLine)

        controller.dismissSubOverlays()
        assertFalse(controller.hasAnyModalOverlayOpen)
        assertFalse(controller.showExtrasSheet)
        assertFalse(controller.showQualityDialog)
        assertFalse(controller.showLyricsShareSheet)
        assertFalse(controller.showHifiDspSheet)
        assertFalse(controller.showGoToSheet)
        assertFalse(controller.showArtworkViewer)
        assertFalse(controller.showRatingPopover)
        assertFalse(controller.showLyricsControlsSheet)

        controller.openQualityDialog()
        controller.openArtworkViewer()
        controller.openRatingPopover()
        controller.syncSongKey("srv:song-1")
        assertTrue(controller.showQualityDialog)
        assertTrue(controller.showArtworkViewer)
        assertTrue(controller.showRatingPopover)

        controller.syncSongKey("srv:song-2")
        assertFalse(controller.showQualityDialog)
        assertFalse(controller.showArtworkViewer)
        assertFalse(controller.showRatingPopover)
    }

    @Test
    fun wakeLyricsControlsAndVisibilityFlagBridgeFocusModeCleanly() {
        val controller = NowPlayingUiController(initialSubView = NowPlayingSubView.LYRICS)
        assertTrue(controller.isLyricsControlsShown)

        // Safe no-op when detached
        controller.wakeLyricsControls()

        var wakeCount = 0
        controller.isLyricsControlsShown = false
        controller.lyricsControlsWakeHandler = {
            wakeCount += 1
            controller.isLyricsControlsShown = true
        }
        assertFalse(controller.isLyricsControlsShown)

        controller.wakeLyricsControls()
        assertEquals(1, wakeCount)
        assertTrue(controller.isLyricsControlsShown)
    }

    @Test
    fun isSubViewTransitioningDetectsFrame0TargetDeltaAndSpringSettleInPortraitAndWideLayouts() {
        val controller = NowPlayingUiController()

        // Detached controller without active FullScreen probe never blocks settle
        assertFalse(controller.isSubViewTransitioning)
        controller.openSubView(NowPlayingSubView.LYRICS)
        assertFalse(controller.isSubViewTransitioning)
        controller.openControls()

        var snap = NowPlayingSubViewTransitionSnapshot(
            isWideLayout = false,
            detailProgress = 0f,
            isDetailRunning = false,
            detailPanelProgress = 1f,
            isDetailPanelRunning = false,
            widePanelProgress = 1f,
            isWidePanelRunning = false,
        )
        controller.subViewTransitionProbe = { snap }

        // Resting on portrait Controls
        assertFalse(controller.isSubViewTransitioning)

        // Frame 0 of Controls -> Lyrics (before LaunchedEffect starts animateTo!)
        controller.openSubView(NowPlayingSubView.LYRICS)
        assertTrue(
            "Frame 0 must immediately report transitioning before spring starts",
            controller.isSubViewTransitioning,
        )

        // Mid-flight spring
        snap = snap.copy(detailProgress = 0.65f, isDetailRunning = true, detailPanelProgress = 0f)
        assertTrue(controller.isSubViewTransitioning)

        // Within tolerance (0.004) but spring still running -> still transitioning
        snap = snap.copy(detailProgress = 0.996f, isDetailRunning = true)
        assertTrue(controller.isSubViewTransitioning)

        // Settled on Lyrics (detailProgress == 1f, detailPanelProgress == 0f)
        snap = snap.copy(detailProgress = 0.996f, isDetailRunning = false, detailPanelProgress = 0.002f)
        assertFalse(controller.isSubViewTransitioning)

        // Frame 0 of Lyrics -> Queue (detailProgress is 1f, detailPanelProgress is still 0f!)
        controller.openSubView(NowPlayingSubView.QUEUE)
        assertTrue(
            "Frame 0 of Lyrics -> Queue must immediately report transitioning",
            controller.isSubViewTransitioning,
        )

        // Settled on Queue (detailProgress == 1f, detailPanelProgress == 1f)
        snap = snap.copy(detailProgress = 1f, detailPanelProgress = 0.998f, isDetailPanelRunning = false)
        assertFalse(controller.isSubViewTransitioning)

        // Frame 0 of Queue -> Controls
        controller.openControls()
        assertTrue(controller.isSubViewTransitioning)

        // Settled back on Controls
        snap = snap.copy(detailProgress = 0.004f, isDetailRunning = false)
        assertFalse(controller.isSubViewTransitioning)

        // Wide layout panel switch Frame 0 & settle
        snap = snap.copy(isWideLayout = true, widePanelProgress = 1f, isWidePanelRunning = false)
        controller.selectWideRightPanel(NowPlayingSubView.QUEUE)
        assertFalse(controller.isSubViewTransitioning)

        controller.selectWideRightPanel(NowPlayingSubView.LYRICS)
        assertTrue(
            "Frame 0 of wide Queue -> Lyrics must immediately report transitioning",
            controller.isSubViewTransitioning,
        )
        snap = snap.copy(widePanelProgress = 0.003f, isWidePanelRunning = false)
        assertFalse(controller.isSubViewTransitioning)
    }

    @Test
    fun playerAutomationContributorExposesCanonicalSubViewHeaderTargetsAndLegacyAliases() {
        val ids = PlayerAutomationContributor().targets().map { it.id }.toSet()
        assertTrue(PLAYER_SUBVIEW_HEADER_CURRENT_TARGET_ID in ids)
        assertTrue(PLAYER_SUBVIEW_HEADER_MORE_TARGET_ID in ids)
        assertTrue(LEGACY_PLAYER_QUEUE_CURRENT_TARGET_ID in ids)
        assertTrue(LEGACY_PLAYER_LYRICS_MORE_TARGET_ID in ids)
    }
}
