package com.amplayer.navidrome.ui.artwork

import com.amplayer.navidrome.core.playback.artwork.AnimatedArtworkOwner
import com.amplayer.navidrome.core.playback.artwork.AnimatedArtworkVideoPoolPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AnimatedArtworkPlaybackGateTest {

    private fun albumOrigin(
        prev: AnimatedArtworkEntryOrigin = AnimatedArtworkEntryOrigin.FRESH_ENTRY,
        opening: Boolean = false,
        dragging: Boolean = false,
        closing: Boolean = false,
        occluded: Boolean = false,
        settled: Boolean = false,
    ): AnimatedArtworkEntryOrigin = AnimatedArtworkPlaybackGate.reduceAlbumDetailEntryOrigin(
        previous = prev, isOpening = opening, isDraggingOrCanceling = dragging,
        isClosing = closing, isOccludedByNowPlaying = occluded, isSettled = settled,
    )

    private fun playerOrigin(
        prev: AnimatedArtworkEntryOrigin = AnimatedArtworkEntryOrigin.FRESH_ENTRY,
        expanded: Boolean = true,
        settled: Boolean = true,
        draggingFromExpanded: Boolean = false,
        exiting: Boolean = false,
        dragCancel: Boolean = false,
        subViewBlocking: Boolean = false,
        wasSubViewBlocking: Boolean = false,
        subViewMorphingToControls: Boolean = false,
        audioPlaying: Boolean = true,
        wasAudioPlaying: Boolean = true,
    ): AnimatedArtworkEntryOrigin = AnimatedArtworkPlaybackGate.reduceNowPlayingEntryOrigin(
        previous = prev, isExpanded = expanded, isMorphSettled = settled,
        isDraggingFromExpanded = draggingFromExpanded, isExiting = exiting,
        lastExpandOriginWasDragCancel = dragCancel, isSubViewBlocking = subViewBlocking,
        wasSubViewBlocking = wasSubViewBlocking, isSubViewMorphingToControls = subViewMorphingToControls,
        isAudioPlaying = audioPlaying, wasAudioPlaying = wasAudioPlaying,
    )

    @Test
    fun `scenario 1 - opening cached AlbumDetail stays zero-decoder with FIRST_FRAME then restarts from zero on settle`() {
        val originOpen = albumOrigin(opening = true)
        assertEquals(AnimatedArtworkEntryOrigin.FRESH_ENTRY, originOpen)

        val duringOpen = evaluatePlaybackGate(
            AnimatedArtworkPlaybackGateInput(owner = AnimatedArtworkOwner.ALBUM, pageTransitionSettled = false, entryOrigin = originOpen),
        )
        assertFalse(duringOpen.shouldDecodeNow)
        assertEquals(AnimatedArtworkPlaybackGate.REASON_TRANSITION_SCALING, duringOpen.pauseReason)
        assertEquals(AnimatedArtworkDisplayFrameRole.FIRST_FRAME, duringOpen.displayFrameRole)
        assertEquals(AnimatedArtworkPlayStartMode.RESTART_FROM_ZERO, duringOpen.playStartMode)
        assertTrue(duringOpen.restartFromBeginning)

        val originSettled = albumOrigin(prev = originOpen, settled = true)
        val settled = evaluatePlaybackGate(
            AnimatedArtworkPlaybackGateInput(owner = AnimatedArtworkOwner.ALBUM, pageTransitionSettled = true, entryOrigin = originSettled),
        )
        assertTrue(settled.shouldDecodeNow)
        assertNull(settled.pauseReason)
        assertEquals(AnimatedArtworkDisplayFrameRole.FIRST_FRAME, settled.displayFrameRole)
        assertEquals(AnimatedArtworkPlayStartMode.RESTART_FROM_ZERO, settled.playStartMode)
        assertEquals(100, AnimatedArtworkPlaybackGate.dissolveDurationMs(settled.playStartMode))
    }

    @Test
    fun `scenario 2 - expanding MiniPlayer (click or drag up, not drag cancel) uses FIRST_FRAME and restarts from zero on settle`() {
        val originExpand = playerOrigin(settled = false, dragCancel = false)
        assertEquals(AnimatedArtworkEntryOrigin.FRESH_ENTRY, originExpand)

        val scaling = evaluatePlaybackGate(
            AnimatedArtworkPlaybackGateInput(owner = AnimatedArtworkOwner.PLAYER, pageTransitionSettled = false, isAudioPlaying = true, entryOrigin = originExpand),
        )
        assertFalse(scaling.shouldDecodeNow)
        assertEquals(AnimatedArtworkPlaybackGate.REASON_TRANSITION_SCALING, scaling.pauseReason)
        assertEquals(AnimatedArtworkDisplayFrameRole.FIRST_FRAME, scaling.displayFrameRole)
        assertEquals(AnimatedArtworkPlayStartMode.RESTART_FROM_ZERO, scaling.playStartMode)

        // Dragging UP from MiniPlayer still shows FIRST_FRAME with zero decoders
        val draggingUp = evaluatePlaybackGate(
            AnimatedArtworkPlaybackGateInput(owner = AnimatedArtworkOwner.PLAYER, pageTransitionSettled = false, isDragging = true, isAudioPlaying = true, entryOrigin = AnimatedArtworkEntryOrigin.FRESH_ENTRY),
        )
        assertFalse(draggingUp.shouldDecodeNow)
        assertEquals(AnimatedArtworkPlaybackGate.REASON_TRANSITION_DRAGGING, draggingUp.pauseReason)
        assertEquals(AnimatedArtworkDisplayFrameRole.FIRST_FRAME, draggingUp.displayFrameRole)
        assertEquals(AnimatedArtworkPlayStartMode.RESTART_FROM_ZERO, draggingUp.playStartMode)

        val settledPlaying = evaluatePlaybackGate(
            AnimatedArtworkPlaybackGateInput(owner = AnimatedArtworkOwner.PLAYER, pageTransitionSettled = true, isAudioPlaying = true, entryOrigin = originExpand),
        )
        assertTrue(settledPlaying.shouldDecodeNow)
        assertNull(settledPlaying.pauseReason)
        assertEquals(AnimatedArtworkPlayStartMode.RESTART_FROM_ZERO, settledPlaying.playStartMode)
        assertEquals(AnimatedArtworkDisplayFrameRole.FIRST_FRAME, settledPlaying.displayFrameRole)

        val settledPaused = evaluatePlaybackGate(
            AnimatedArtworkPlaybackGateInput(owner = AnimatedArtworkOwner.PLAYER, pageTransitionSettled = true, isAudioPlaying = false, entryOrigin = originExpand),
        )
        assertFalse(settledPaused.shouldDecodeNow)
        assertEquals(AnimatedArtworkVideoPoolPolicy.REASON_AUDIO_PAUSED, settledPaused.pauseReason)
        assertEquals(AnimatedArtworkDisplayFrameRole.FIRST_FRAME, settledPaused.displayFrameRole)
    }

    @Test
    fun `scenarios 3 and 4 - Controls to Lyrics or Queue freezes PAUSED_CURRENT_FRAME, return uses FIRST_FRAME and restarts from zero`() {
        val originSubView = playerOrigin(subViewBlocking = true)
        val enteringSubView = evaluatePlaybackGate(
            AnimatedArtworkPlaybackGateInput(owner = AnimatedArtworkOwner.PLAYER, pageTransitionSettled = false, isSubViewBlocking = true, isAudioPlaying = true, entryOrigin = originSubView),
        )
        assertFalse(enteringSubView.shouldDecodeNow)
        assertEquals(AnimatedArtworkVideoPoolPolicy.REASON_LYRICS_OR_QUEUE_ACTIVE, enteringSubView.pauseReason)
        assertEquals(AnimatedArtworkDisplayFrameRole.PAUSED_CURRENT_FRAME, enteringSubView.displayFrameRole)
        assertEquals(AnimatedArtworkPlayStartMode.RESUME_IN_PLACE, enteringSubView.playStartMode)

        val originReturn = playerOrigin(prev = originSubView, wasSubViewBlocking = true, subViewMorphingToControls = true)
        assertEquals(AnimatedArtworkEntryOrigin.SUBVIEW_RETURN, originReturn)

        val returning = evaluatePlaybackGate(
            AnimatedArtworkPlaybackGateInput(owner = AnimatedArtworkOwner.PLAYER, pageTransitionSettled = false, isSubViewBlocking = false, isAudioPlaying = true, entryOrigin = originReturn),
        )
        assertFalse(returning.shouldDecodeNow)
        assertEquals(AnimatedArtworkPlaybackGate.REASON_TRANSITION_SCALING, returning.pauseReason)
        assertEquals(AnimatedArtworkDisplayFrameRole.FIRST_FRAME, returning.displayFrameRole)
        assertEquals(AnimatedArtworkPlayStartMode.RESTART_FROM_ZERO, returning.playStartMode)

        val settledControls = evaluatePlaybackGate(
            AnimatedArtworkPlaybackGateInput(owner = AnimatedArtworkOwner.PLAYER, pageTransitionSettled = true, isSubViewBlocking = false, isAudioPlaying = true, entryOrigin = originReturn),
        )
        assertTrue(settledControls.shouldDecodeNow)
        assertNull(settledControls.pauseReason)
        assertEquals(AnimatedArtworkPlayStartMode.RESTART_FROM_ZERO, settledControls.playStartMode)
        assertEquals(AnimatedArtworkDisplayFrameRole.FIRST_FRAME, settledControls.displayFrameRole)
    }

    @Test
    fun `scenarios 5 and 6 - NowPlaying collapse, drag-cancel rebound, and audio pause-resume hold PAUSED_CURRENT_FRAME and resume in place`() {
        val originDrag = playerOrigin(settled = false, draggingFromExpanded = true)
        assertEquals(AnimatedArtworkEntryOrigin.DRAG_CANCEL, originDrag)

        val draggingDown = evaluatePlaybackGate(
            AnimatedArtworkPlaybackGateInput(owner = AnimatedArtworkOwner.PLAYER, pageTransitionSettled = false, isDragging = true, isAudioPlaying = true, entryOrigin = originDrag),
        )
        assertFalse(draggingDown.shouldDecodeNow)
        assertEquals(AnimatedArtworkPlaybackGate.REASON_TRANSITION_DRAGGING, draggingDown.pauseReason)
        assertEquals(AnimatedArtworkDisplayFrameRole.PAUSED_CURRENT_FRAME, draggingDown.displayFrameRole)
        assertEquals(AnimatedArtworkPlayStartMode.RESUME_IN_PLACE, draggingDown.playStartMode)

        // Scenario 6a: Drag canceled -> rebounds with zero decoders, then resumes in place
        val originRebound = playerOrigin(prev = originDrag, settled = false, dragCancel = true)
        assertEquals(AnimatedArtworkEntryOrigin.DRAG_CANCEL, originRebound)
        val rebounding = evaluatePlaybackGate(
            AnimatedArtworkPlaybackGateInput(owner = AnimatedArtworkOwner.PLAYER, pageTransitionSettled = false, isAudioPlaying = true, entryOrigin = originRebound),
        )
        assertFalse(rebounding.shouldDecodeNow)
        assertEquals(AnimatedArtworkPlaybackGate.REASON_TRANSITION_SCALING, rebounding.pauseReason)
        assertEquals(AnimatedArtworkDisplayFrameRole.PAUSED_CURRENT_FRAME, rebounding.displayFrameRole)
        assertEquals(AnimatedArtworkPlayStartMode.RESUME_IN_PLACE, rebounding.playStartMode)

        val settledAfterCancel = evaluatePlaybackGate(
            AnimatedArtworkPlaybackGateInput(owner = AnimatedArtworkOwner.PLAYER, pageTransitionSettled = true, isAudioPlaying = true, entryOrigin = originRebound),
        )
        assertTrue(settledAfterCancel.shouldDecodeNow)
        assertFalse(settledAfterCancel.restartFromBeginning)
        assertEquals(AnimatedArtworkPlayStartMode.RESUME_IN_PLACE, settledAfterCancel.playStartMode)
        assertEquals(AnimatedArtworkDisplayFrameRole.PAUSED_CURRENT_FRAME, settledAfterCancel.displayFrameRole)
        assertEquals(90, AnimatedArtworkPlaybackGate.dissolveDurationMs(settledAfterCancel.playStartMode))

        // Scenario 6b: Audio pause -> resume in place
        val originPause = playerOrigin(audioPlaying = false, wasAudioPlaying = true)
        assertEquals(AnimatedArtworkEntryOrigin.AUDIO_PAUSE_RESUME, originPause)
        val audioPaused = evaluatePlaybackGate(
            AnimatedArtworkPlaybackGateInput(owner = AnimatedArtworkOwner.PLAYER, pageTransitionSettled = true, isAudioPlaying = false, entryOrigin = originPause),
        )
        assertFalse(audioPaused.shouldDecodeNow)
        assertEquals(AnimatedArtworkVideoPoolPolicy.REASON_AUDIO_PAUSED, audioPaused.pauseReason)
        assertEquals(AnimatedArtworkDisplayFrameRole.PAUSED_CURRENT_FRAME, audioPaused.displayFrameRole)

        val audioResumed = evaluatePlaybackGate(
            AnimatedArtworkPlaybackGateInput(owner = AnimatedArtworkOwner.PLAYER, pageTransitionSettled = true, isAudioPlaying = true, entryOrigin = originPause),
        )
        assertTrue(audioResumed.shouldDecodeNow)
        assertEquals(AnimatedArtworkPlayStartMode.RESUME_IN_PLACE, audioResumed.playStartMode)
        assertEquals(AnimatedArtworkDisplayFrameRole.PAUSED_CURRENT_FRAME, audioResumed.displayFrameRole)

        // Scenario 5: Confirmed collapse exits with PAUSED_CURRENT_FRAME, then releases with no_visible_owner
        val exiting = evaluatePlaybackGate(
            AnimatedArtworkPlaybackGateInput(owner = AnimatedArtworkOwner.PLAYER, pageTransitionSettled = false, isExiting = true, isAudioPlaying = true),
        )
        assertFalse(exiting.shouldDecodeNow)
        assertEquals(AnimatedArtworkPlaybackGate.REASON_TRANSITION_SCALING, exiting.pauseReason)
        assertEquals(AnimatedArtworkDisplayFrameRole.PAUSED_CURRENT_FRAME, exiting.displayFrameRole)

        val collapsed = evaluatePlaybackGate(
            AnimatedArtworkPlaybackGateInput(owner = AnimatedArtworkOwner.PLAYER, isVisible = false, pageTransitionSettled = false, isAudioPlaying = true),
        )
        assertFalse(collapsed.shouldDecodeNow)
        assertEquals(AnimatedArtworkVideoPoolPolicy.REASON_NO_VISIBLE_OWNER, collapsed.pauseReason)
        assertEquals(AnimatedArtworkEntryOrigin.FRESH_ENTRY, playerOrigin(prev = originRebound, expanded = false, settled = false))
    }

    @Test
    fun `scenarios 7 and 8 - AlbumDetail close, drag-cancel rebound, and NowPlaying occlusion recovery behave per contract`() {
        // Scenario 7: AlbumDetail direct close
        val closing = evaluatePlaybackGate(
            AnimatedArtworkPlaybackGateInput(owner = AnimatedArtworkOwner.ALBUM, pageTransitionSettled = false, isExiting = true, entryOrigin = albumOrigin(closing = true)),
        )
        assertFalse(closing.shouldDecodeNow)
        assertEquals(AnimatedArtworkPlaybackGate.REASON_TRANSITION_SCALING, closing.pauseReason)
        assertEquals(AnimatedArtworkDisplayFrameRole.PAUSED_CURRENT_FRAME, closing.displayFrameRole)
        assertEquals(AnimatedArtworkPlayStartMode.RESUME_IN_PLACE, closing.playStartMode)

        // Scenario 8a: AlbumDetail drag + cancel rebound -> resumes in place
        val dragOrigin = albumOrigin(dragging = true)
        assertEquals(AnimatedArtworkEntryOrigin.DRAG_CANCEL, dragOrigin)
        val dragging = evaluatePlaybackGate(
            AnimatedArtworkPlaybackGateInput(owner = AnimatedArtworkOwner.ALBUM, pageTransitionSettled = false, isDragging = true, entryOrigin = dragOrigin),
        )
        assertFalse(dragging.shouldDecodeNow)
        assertEquals(AnimatedArtworkPlaybackGate.REASON_TRANSITION_DRAGGING, dragging.pauseReason)
        assertEquals(AnimatedArtworkDisplayFrameRole.PAUSED_CURRENT_FRAME, dragging.displayFrameRole)

        val settledAfterDragCancel = evaluatePlaybackGate(
            AnimatedArtworkPlaybackGateInput(owner = AnimatedArtworkOwner.ALBUM, pageTransitionSettled = true, entryOrigin = albumOrigin(prev = dragOrigin, settled = true)),
        )
        assertTrue(settledAfterDragCancel.shouldDecodeNow)
        assertEquals(AnimatedArtworkPlayStartMode.RESUME_IN_PLACE, settledAfterDragCancel.playStartMode)
        assertEquals(AnimatedArtworkDisplayFrameRole.PAUSED_CURRENT_FRAME, settledAfterDragCancel.displayFrameRole)

        // Scenario 8b (Recommended default #2): AlbumDetail uncovered after NowPlaying collapses -> resumes in place
        val occludedOrigin = albumOrigin(occluded = true, settled = true)
        assertEquals(AnimatedArtworkEntryOrigin.OCCLUSION_RECOVERY, occludedOrigin)
        val occluded = evaluatePlaybackGate(
            AnimatedArtworkPlaybackGateInput(owner = AnimatedArtworkOwner.ALBUM, pageTransitionSettled = true, isOccludedByNowPlaying = true, entryOrigin = occludedOrigin),
        )
        assertFalse(occluded.shouldDecodeNow)
        assertEquals(AnimatedArtworkVideoPoolPolicy.REASON_OCCLUDED_BY_NOW_PLAYING, occluded.pauseReason)
        assertEquals(AnimatedArtworkDisplayFrameRole.PAUSED_CURRENT_FRAME, occluded.displayFrameRole)
        assertEquals(AnimatedArtworkPlayStartMode.RESUME_IN_PLACE, occluded.playStartMode)

        val uncovered = evaluatePlaybackGate(
            AnimatedArtworkPlaybackGateInput(owner = AnimatedArtworkOwner.ALBUM, pageTransitionSettled = true, isOccludedByNowPlaying = false, entryOrigin = albumOrigin(prev = occludedOrigin, settled = true)),
        )
        assertTrue(uncovered.shouldDecodeNow)
        assertNull(uncovered.pauseReason)
        assertEquals(AnimatedArtworkPlayStartMode.RESUME_IN_PLACE, uncovered.playStartMode)
        assertEquals(AnimatedArtworkDisplayFrameRole.PAUSED_CURRENT_FRAME, uncovered.displayFrameRole)
    }

    @Test
    fun `global accessibility, lifecycle, asset, and network gates block decoding with exact priority`() {
        assertEquals(
            AnimatedArtworkVideoPoolPolicy.REASON_SETTING_DISABLED,
            evaluatePlaybackGate(AnimatedArtworkPlaybackGateInput(owner = AnimatedArtworkOwner.ALBUM, featureEnabled = false, pageTransitionSettled = true)).pauseReason,
        )
        assertEquals(
            AnimatedArtworkVideoPoolPolicy.REASON_REDUCE_MOTION,
            evaluatePlaybackGate(AnimatedArtworkPlaybackGateInput(owner = AnimatedArtworkOwner.PLAYER, reduceMotionEnabled = true, pageTransitionSettled = true)).pauseReason,
        )
        assertEquals(
            AnimatedArtworkVideoPoolPolicy.REASON_BACKGROUND_OR_SCREEN_OFF,
            evaluatePlaybackGate(AnimatedArtworkPlaybackGateInput(owner = AnimatedArtworkOwner.PLAYER, isAppForeground = false, pageTransitionSettled = true)).pauseReason,
        )
        assertEquals(
            AnimatedArtworkVideoPoolPolicy.REASON_NO_ASSET,
            evaluatePlaybackGate(AnimatedArtworkPlaybackGateInput(owner = AnimatedArtworkOwner.ALBUM, hasPlayableAsset = false, pageTransitionSettled = false)).pauseReason,
        )
        assertEquals(
            AnimatedArtworkVideoPoolPolicy.REASON_WIFI_ONLY_BLOCKED,
            evaluatePlaybackGate(AnimatedArtworkPlaybackGateInput(owner = AnimatedArtworkOwner.ALBUM, isWifiOnlyBlocked = true, pageTransitionSettled = true)).pauseReason,
        )
        assertEquals(
            AnimatedArtworkVideoPoolPolicy.REASON_NO_VISIBLE_OWNER,
            evaluatePlaybackGate(AnimatedArtworkPlaybackGateInput(owner = AnimatedArtworkOwner.NONE, pageTransitionSettled = true)).pauseReason,
        )
    }

    @Test
    fun `shared helpers computeFrozenToLiveOverlayAlpha, shouldCaptureCurrentFrameOnFreeze, trueFirstFrameEligibility, and 384px morph capture size`() {
        assertEquals(1f, AnimatedArtworkPlaybackGate.computeFrozenToLiveOverlayAlpha(true, 0f, 1f, false), 1e-5f)
        assertEquals(0.75f, AnimatedArtworkPlaybackGate.computeFrozenToLiveOverlayAlpha(true, 0.2f, 0.75f, false), 1e-5f)
        assertEquals(0.5f, AnimatedArtworkPlaybackGate.computeFrozenToLiveOverlayAlpha(false, 0.5f, 1f, false), 1e-5f)
        assertEquals(0f, AnimatedArtworkPlaybackGate.computeFrozenToLiveOverlayAlpha(false, 0f, 1f, false), 1e-5f)
        assertEquals(0f, AnimatedArtworkPlaybackGate.computeFrozenToLiveOverlayAlpha(true, 1f, 1f, true), 1e-5f)
        assertEquals(0f, AnimatedArtworkPlaybackGate.computeFrozenToLiveOverlayAlpha(false, Float.NaN, 1f, false), 1e-5f)
        assertEquals(0f, AnimatedArtworkPlaybackGate.computeFrozenToLiveOverlayAlpha(true, 1f, Float.NaN, false), 1e-5f)

        assertTrue(shouldCaptureCurrentFrameOnFreeze(shouldRenderDynamicLayer = true, isDecoderLiveOrJustPaused = true, enteringFreezeTransition = true))
        assertFalse(shouldCaptureCurrentFrameOnFreeze(shouldRenderDynamicLayer = true, isDecoderLiveOrJustPaused = true, enteringFreezeTransition = true, hasFreshPausedFrame = true))
        assertFalse(shouldCaptureCurrentFrameOnFreeze(shouldRenderDynamicLayer = true, isDecoderLiveOrJustPaused = false, enteringFreezeTransition = true))
        assertFalse(shouldCaptureCurrentFrameOnFreeze(shouldRenderDynamicLayer = true, isLayerHiddenOrOffScreen = true, isDecoderLiveOrJustPaused = true, enteringFreezeTransition = true))
        assertTrue(shouldCaptureCurrentFrameOnFreeze(shouldRenderDynamicLayer = true, isDecoderLiveOrJustPaused = true, enteringFreezeTransition = false, justLostLiveDecoder = true))

        assertTrue(AnimatedArtworkPlaybackGate.isTrueFirstFrameCaptureEligible(AnimatedArtworkPlayStartMode.RESTART_FROM_ZERO, 120L, true))
        assertFalse(AnimatedArtworkPlaybackGate.isTrueFirstFrameCaptureEligible(AnimatedArtworkPlayStartMode.RESTART_FROM_ZERO, 2_400L, true))
        assertFalse(AnimatedArtworkPlaybackGate.isTrueFirstFrameCaptureEligible(AnimatedArtworkPlayStartMode.RESUME_IN_PLACE, 0L, true))

        assertEquals(384, MORPH_FROZEN_FRAME_MAX_DIM_PX)
        assertEquals(288 to 384, computeFrozenFrameCaptureSize(1080, 1440, 0.75f, MORPH_FROZEN_FRAME_MAX_DIM_PX))
        assertEquals(384 to 384, computeFrozenFrameCaptureSize(1080, 1440, 1.0f, MORPH_FROZEN_FRAME_MAX_DIM_PX))
    }

    @Test
    fun `BUG-05 enteringDragging triggers Frame-0 sync capture once and BUG-07 single-stage overlay stays normalized`() {
        // Entering drag while live video plays (no fresh paused frame yet) -> must capture synchronously on Frame 0.
        assertTrue(
            shouldCaptureCurrentFrameOnFreeze(
                shouldRenderDynamicLayer = true,
                isLayerHiddenOrOffScreen = false,
                isDecoderLiveOrJustPaused = true,
                enteringFreezeTransition = true,
                hasFreshPausedFrame = false,
            ),
        )
        // Once Frame-0 capture landed (hasFreshPausedFrame == true), entering CLOSING or continuing drag skips redundant readback.
        assertFalse(
            shouldCaptureCurrentFrameOnFreeze(
                shouldRenderDynamicLayer = true,
                isLayerHiddenOrOffScreen = false,
                isDecoderLiveOrJustPaused = true,
                enteringFreezeTransition = true,
                hasFreshPausedFrame = true,
            ),
        )
        // Single-stage internal frozen overlay uses dynamicArtworkAlpha = 1f so outer graphicsLayer scales whole stage once.
        assertEquals(1f, AnimatedArtworkPlaybackGate.computeFrozenToLiveOverlayAlpha(true, 0f, 1f, false), 1e-5f)
        assertEquals(0.4f, AnimatedArtworkPlaybackGate.computeFrozenToLiveOverlayAlpha(false, 0.4f, 1f, false), 1e-5f)
        assertEquals(0f, AnimatedArtworkPlaybackGate.computeFrozenToLiveOverlayAlpha(true, 1f, 1f, true), 1e-5f)
    }
}
