package com.amplayer.navidrome.ui.artwork

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AlbumDetailAnimatedArtworkPolicyTest {

    @Test
    fun `WS1 Finding 01 playerHandoffFrame overrides stale pre-expand pausedCurrentFrame and firstFramePoster on exposure`() {
        // 1. NowPlaying collapses over occluded AlbumDetail: AlbumDetail previously froze red handwriting
        //    with hasFreshPausedFrame=true; matching playerHandoffFrame (golden butterfly) MUST win on Frame 0!
        val exposedUnderCollapse = resolveAlbumDetailFrozenFrameState(
            displayFrameRole = AnimatedArtworkDisplayFrameRole.PAUSED_CURRENT_FRAME,
            isClosing = false,
            isDragging = false,
            shouldRenderDynamicLayer = true,
            isDecoderFirstFrameLive = false,
            shouldDecodeNow = false,
            hasFreshPausedFrame = true,
            immediateCaptured = null,
            closingControllerFrame = "red_handwriting@1s",
            cachedHandoffFrame = "red_handwriting@1s",
            pausedCurrentFrame = "red_handwriting@1s",
            firstFramePoster = "red_handwriting@0s",
            hasCommittedLiveFrame = true,
            playerHandoffFrame = "golden_butterfly@6s",
        )
        assertEquals("golden_butterfly@6s", exposedUnderCollapse.activeFrozenFrame)
        assertTrue(exposedUnderCollapse.shouldShowFrozenFrame)

        // 2. OCCLUSION_RECOVERY after NowPlaying unregisters playerHandoff: AlbumDetail adopted golden butterfly
        //    into pausedCurrentFrame (hasFreshPausedFrame=true), so it persists seamlessly until ALBUM decodes frame 1.
        val waitingForAlbumFirstFrame = resolveAlbumDetailFrozenFrameState(
            displayFrameRole = AnimatedArtworkDisplayFrameRole.PAUSED_CURRENT_FRAME,
            isClosing = false,
            isDragging = false,
            shouldRenderDynamicLayer = true,
            isDecoderFirstFrameLive = false,
            shouldDecodeNow = true,
            hasFreshPausedFrame = true,
            immediateCaptured = null,
            closingControllerFrame = null,
            cachedHandoffFrame = null,
            pausedCurrentFrame = "golden_butterfly@6s",
            firstFramePoster = "red_handwriting@0s",
            hasCommittedLiveFrame = true,
            playerHandoffFrame = null,
        )
        assertEquals("golden_butterfly@6s", waitingForAlbumFirstFrame.activeFrozenFrame)
        assertTrue(waitingForAlbumFirstFrame.shouldShowFrozenFrame)

        // 3. ALBUM commits its first live golden-butterfly frame -> shouldShowFrozenFrame flips false for smooth dissolve.
        val albumLiveResumed = resolveAlbumDetailFrozenFrameState(
            displayFrameRole = AnimatedArtworkDisplayFrameRole.PAUSED_CURRENT_FRAME,
            isClosing = false,
            isDragging = false,
            shouldRenderDynamicLayer = true,
            isDecoderFirstFrameLive = true,
            shouldDecodeNow = true,
            hasFreshPausedFrame = true,
            immediateCaptured = null,
            closingControllerFrame = null,
            cachedHandoffFrame = null,
            pausedCurrentFrame = "golden_butterfly@6s",
            firstFramePoster = "red_handwriting@0s",
            hasCommittedLiveFrame = true,
            playerHandoffFrame = null,
        )
        assertEquals("golden_butterfly@6s", albumLiveResumed.activeFrozenFrame)
        assertFalse(albumLiveResumed.shouldShowFrozenFrame)
    }

    @Test
    fun `WS1 resolveAlbumDetailFrozenFrameState preserves FIRST_FRAME opening, DRAGGING, and CLOSING priorities`() {
        // Fresh OPENING (FIRST_FRAME) must ALWAYS show firstFramePoster even if a stale playerHandoffFrame is passed.
        val freshOpening = resolveAlbumDetailFrozenFrameState(
            displayFrameRole = AnimatedArtworkDisplayFrameRole.FIRST_FRAME,
            isClosing = false,
            isDragging = false,
            shouldRenderDynamicLayer = true,
            isDecoderFirstFrameLive = false,
            shouldDecodeNow = false,
            hasFreshPausedFrame = false,
            immediateCaptured = null,
            closingControllerFrame = null,
            cachedHandoffFrame = null,
            pausedCurrentFrame = "stale_paused",
            firstFramePoster = "frame0_poster",
            playerHandoffFrame = "stale_player_butterfly",
        )
        assertEquals("frame0_poster", freshOpening.activeFrozenFrame)
        assertTrue(freshOpening.shouldShowFrozenFrame)

        // DRAGGING preserves live drag capture priority over playerHandoffFrame.
        val dragging = resolveAlbumDetailFrozenFrameState(
            displayFrameRole = AnimatedArtworkDisplayFrameRole.PAUSED_CURRENT_FRAME,
            isClosing = false,
            isDragging = true,
            shouldRenderDynamicLayer = true,
            isDecoderFirstFrameLive = true,
            shouldDecodeNow = false,
            hasFreshPausedFrame = false,
            immediateCaptured = "drag_capture@9s",
            closingControllerFrame = null,
            cachedHandoffFrame = null,
            pausedCurrentFrame = "old_paused",
            firstFramePoster = "frame0_poster",
            playerHandoffFrame = "stale_player_butterfly",
        )
        assertEquals("drag_capture@9s", dragging.activeFrozenFrame)
        assertTrue(dragging.shouldShowFrozenFrame)

        // CLOSING preserves freshPaused / closingControllerFrame priority over playerHandoffFrame.
        val closing = resolveAlbumDetailFrozenFrameState(
            displayFrameRole = AnimatedArtworkDisplayFrameRole.PAUSED_CURRENT_FRAME,
            isClosing = true,
            isDragging = false,
            shouldRenderDynamicLayer = true,
            isDecoderFirstFrameLive = false,
            shouldDecodeNow = false,
            hasFreshPausedFrame = true,
            immediateCaptured = null,
            closingControllerFrame = "close_256px@9s",
            cachedHandoffFrame = null,
            pausedCurrentFrame = "close_256px@9s",
            firstFramePoster = "frame0_poster",
            playerHandoffFrame = "stale_player_butterfly",
        )
        assertEquals("close_256px@9s", closing.activeFrozenFrame)
        assertTrue(closing.shouldShowFrozenFrame)
    }
}
