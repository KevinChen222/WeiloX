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
}
