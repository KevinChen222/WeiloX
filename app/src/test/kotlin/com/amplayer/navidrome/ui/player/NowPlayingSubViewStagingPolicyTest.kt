package com.amplayer.navidrome.ui.player

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NowPlayingSubViewStagingPolicyTest {

    @Test
    fun `shouldMountStaticMorphLayers skips static cover and shadow layers whenever dynamic artwork is active`() {
        assertFalse(
            NowPlayingSubViewStagingPolicy.shouldMountStaticMorphLayers(
                canMorphArtwork = true,
                hasDynamicArtwork = true,
                detailProgress = 0.5f,
                isTargetControls = false,
                isAnimating = true,
            ),
        )
        assertFalse(
            NowPlayingSubViewStagingPolicy.shouldMountStaticMorphLayers(
                canMorphArtwork = true,
                hasDynamicArtwork = true,
                detailProgress = 0f,
                isTargetControls = false,
                isAnimating = false,
            ),
        )
        assertTrue(
            NowPlayingSubViewStagingPolicy.shouldMountStaticMorphLayers(
                canMorphArtwork = true,
                hasDynamicArtwork = false,
                detailProgress = 0.5f,
                isTargetControls = false,
                isAnimating = true,
            ),
        )
        assertFalse(
            NowPlayingSubViewStagingPolicy.shouldMountStaticMorphLayers(
                canMorphArtwork = false,
                hasDynamicArtwork = false,
                detailProgress = 0.5f,
                isTargetControls = false,
                isAnimating = true,
            ),
        )
    }

    @Test
    fun `shouldDeferDetailPanelMount defers dynamic open for 2 frames while detailProgress below 0_20 and mounts immediately otherwise`() {
        // Dynamic portrait entry on Frame 0 & Frame 1 while detailProgress < 0.20 -> deferred
        assertTrue(
            NowPlayingSubViewStagingPolicy.shouldDeferDetailPanelMount(
                showDetailLayer = true,
                isTargetControls = false,
                hasDynamicArtwork = true,
                detailProgress = 0f,
                stagedFramesElapsed = 0,
            ),
        )
        assertTrue(
            NowPlayingSubViewStagingPolicy.shouldDeferDetailPanelMount(
                showDetailLayer = true,
                isTargetControls = false,
                hasDynamicArtwork = true,
                detailProgress = 0.12f,
                stagedFramesElapsed = 1,
            ),
        )

        // Frame 2 elapsed -> ready to mount even if progress is still < 0.20
        assertFalse(
            NowPlayingSubViewStagingPolicy.shouldDeferDetailPanelMount(
                showDetailLayer = true,
                isTargetControls = false,
                hasDynamicArtwork = true,
                detailProgress = 0.12f,
                stagedFramesElapsed = 2,
            ),
        )

        // Progress already >= 0.20 (e.g. settled LYRICS <-> QUEUE switch or reduceMotion jump) -> immediate mount
        assertFalse(
            NowPlayingSubViewStagingPolicy.shouldDeferDetailPanelMount(
                showDetailLayer = true,
                isTargetControls = false,
                hasDynamicArtwork = true,
                detailProgress = 0.20f,
                stagedFramesElapsed = 0,
            ),
        )
        assertFalse(
            NowPlayingSubViewStagingPolicy.shouldDeferDetailPanelMount(
                showDetailLayer = true,
                isTargetControls = false,
                hasDynamicArtwork = true,
                detailProgress = 1.0f,
                stagedFramesElapsed = 0,
            ),
        )

        // Static artwork, closing to controls, or hidden detail layer -> never deferred
        assertFalse(
            NowPlayingSubViewStagingPolicy.shouldDeferDetailPanelMount(
                showDetailLayer = true,
                isTargetControls = false,
                hasDynamicArtwork = false,
                detailProgress = 0f,
                stagedFramesElapsed = 0,
            ),
        )
        assertFalse(
            NowPlayingSubViewStagingPolicy.shouldDeferDetailPanelMount(
                showDetailLayer = true,
                isTargetControls = true,
                hasDynamicArtwork = true,
                detailProgress = 0.05f,
                stagedFramesElapsed = 0,
            ),
        )
        assertFalse(
            NowPlayingSubViewStagingPolicy.shouldDeferDetailPanelMount(
                showDetailLayer = false,
                isTargetControls = false,
                hasDynamicArtwork = true,
                detailProgress = 0f,
                stagedFramesElapsed = 0,
            ),
        )
    }

    @Test
    fun `shouldEnableInternalBackdrop defers portrait dynamic sub-view FBO until detailProgress reaches 0_30`() {
        assertFalse(
            NowPlayingSubViewStagingPolicy.shouldEnableInternalBackdrop(
                isMorphSettled = true,
                isWideLayout = false,
                hasErrorMessage = false,
                isSubViewControls = false,
                hasDynamicArtwork = true,
                detailProgress = 0f,
            ),
        )
        assertFalse(
            NowPlayingSubViewStagingPolicy.shouldEnableInternalBackdrop(
                isMorphSettled = true,
                isWideLayout = false,
                hasErrorMessage = false,
                isSubViewControls = false,
                hasDynamicArtwork = true,
                detailProgress = 0.29f,
            ),
        )
        assertTrue(
            NowPlayingSubViewStagingPolicy.shouldEnableInternalBackdrop(
                isMorphSettled = true,
                isWideLayout = false,
                hasErrorMessage = false,
                isSubViewControls = false,
                hasDynamicArtwork = true,
                detailProgress = 0.30f,
            ),
        )

        // Static artwork, wide layout, or error banner enable immediately when settled
        assertTrue(
            NowPlayingSubViewStagingPolicy.shouldEnableInternalBackdrop(
                isMorphSettled = true,
                isWideLayout = false,
                hasErrorMessage = false,
                isSubViewControls = false,
                hasDynamicArtwork = false,
                detailProgress = 0f,
            ),
        )
        assertTrue(
            NowPlayingSubViewStagingPolicy.shouldEnableInternalBackdrop(
                isMorphSettled = true,
                isWideLayout = true,
                hasErrorMessage = false,
                isSubViewControls = true,
                hasDynamicArtwork = true,
                detailProgress = 0f,
            ),
        )
        assertTrue(
            NowPlayingSubViewStagingPolicy.shouldEnableInternalBackdrop(
                isMorphSettled = true,
                isWideLayout = false,
                hasErrorMessage = true,
                isSubViewControls = true,
                hasDynamicArtwork = true,
                detailProgress = 0f,
            ),
        )

        // Unsettled expand morph or portrait Controls stay false
        assertFalse(
            NowPlayingSubViewStagingPolicy.shouldEnableInternalBackdrop(
                isMorphSettled = false,
                isWideLayout = true,
                hasErrorMessage = false,
                isSubViewControls = false,
                hasDynamicArtwork = false,
                detailProgress = 1f,
            ),
        )
        assertFalse(
            NowPlayingSubViewStagingPolicy.shouldEnableInternalBackdrop(
                isMorphSettled = true,
                isWideLayout = false,
                hasErrorMessage = false,
                isSubViewControls = true,
                hasDynamicArtwork = true,
                detailProgress = 0.5f,
            ),
        )
    }

    @Test
    fun `shouldPauseDynamicArtworkForSubView immediately pauses on Frame 0 when entering Lyrics or Queue and unblocks on return to Controls`() {
        // Frame 0 on dynamic sub-view entry: pauses immediately so the current frame freezes synchronously
        assertTrue(
            NowPlayingSubViewStagingPolicy.shouldPauseDynamicArtworkForSubView(
                isPortraitSubViewActive = true,
                detailProgress = 0f,
                hasPassedDeferFrame = false,
            ),
        )
        assertTrue(
            NowPlayingSubViewStagingPolicy.shouldPauseDynamicArtworkForSubView(
                isPortraitSubViewActive = true,
                detailProgress = 0.04f,
                hasPassedDeferFrame = false,
            ),
        )
        assertTrue(
            NowPlayingSubViewStagingPolicy.shouldPauseDynamicArtworkForSubView(
                isPortraitSubViewActive = true,
                detailProgress = 0.05f,
                hasPassedDeferFrame = false,
            ),
        )
        assertTrue(
            NowPlayingSubViewStagingPolicy.shouldPauseDynamicArtworkForSubView(
                isPortraitSubViewActive = true,
                detailProgress = 0.01f,
                hasPassedDeferFrame = true,
            ),
        )

        // Settled sub-view always guarantees activeDecoders == 0
        assertTrue(
            NowPlayingSubViewStagingPolicy.shouldPauseDynamicArtworkForSubView(
                isPortraitSubViewActive = true,
                detailProgress = 1f,
                hasPassedDeferFrame = false,
            ),
        )

        // Returning to Controls immediately unblocks sub-view flag (PlaybackGate holds scaling zero-decoder until settled)
        assertFalse(
            NowPlayingSubViewStagingPolicy.shouldPauseDynamicArtworkForSubView(
                isPortraitSubViewActive = false,
                detailProgress = 1f,
                hasPassedDeferFrame = true,
            ),
        )
        assertFalse(
            NowPlayingSubViewStagingPolicy.shouldPauseDynamicArtworkForSubView(
                isPortraitSubViewActive = false,
                detailProgress = 0f,
                hasPassedDeferFrame = false,
            ),
        )
    }

    @Test
    fun `shouldMountStaticFluidBackdrop defers cold AGSL init during dynamic expand and mounts immediately on fallback or sub-view`() {
        // Dynamic portrait Controls during expand & first post-settle frames: skip cold AGSL init
        assertFalse(
            NowPlayingSubViewStagingPolicy.shouldMountStaticFluidBackdrop(
                hasMountedFluidBackdrop = false, isDynamicArtworkVisualActive = true, isWideLayout = false,
                hasErrorMessage = false, isSubViewControls = true, detailProgress = 0f, postSettleWarmReady = false,
            ),
        )
        // Once post-settle quiet frames pass, warm-mount silently behind opaque dynamic melt
        assertTrue(
            NowPlayingSubViewStagingPolicy.shouldMountStaticFluidBackdrop(
                hasMountedFluidBackdrop = false, isDynamicArtworkVisualActive = true, isWideLayout = false,
                hasErrorMessage = false, isSubViewControls = true, detailProgress = 0f, postSettleWarmReady = true,
            ),
        )
        // Once mounted, stays mounted across drag/collapse/track transitions
        assertTrue(
            NowPlayingSubViewStagingPolicy.shouldMountStaticFluidBackdrop(
                hasMountedFluidBackdrop = true, isDynamicArtworkVisualActive = true, isWideLayout = false,
                hasErrorMessage = false, isSubViewControls = true, detailProgress = 0f, postSettleWarmReady = false,
            ),
        )
        // Static track, landscape, error banner, or Lyrics/Queue entry mount immediately on Frame 0
        assertTrue(
            NowPlayingSubViewStagingPolicy.shouldMountStaticFluidBackdrop(
                hasMountedFluidBackdrop = false, isDynamicArtworkVisualActive = false, isWideLayout = false,
                hasErrorMessage = false, isSubViewControls = true, detailProgress = 0f, postSettleWarmReady = false,
            ),
        )
        assertTrue(
            NowPlayingSubViewStagingPolicy.shouldMountStaticFluidBackdrop(
                hasMountedFluidBackdrop = false, isDynamicArtworkVisualActive = true, isWideLayout = true,
                hasErrorMessage = false, isSubViewControls = true, detailProgress = 0f, postSettleWarmReady = false,
            ),
        )
        assertTrue(
            NowPlayingSubViewStagingPolicy.shouldMountStaticFluidBackdrop(
                hasMountedFluidBackdrop = false, isDynamicArtworkVisualActive = true, isWideLayout = false,
                hasErrorMessage = true, isSubViewControls = true, detailProgress = 0f, postSettleWarmReady = false,
            ),
        )
        assertTrue(
            NowPlayingSubViewStagingPolicy.shouldMountStaticFluidBackdrop(
                hasMountedFluidBackdrop = false, isDynamicArtworkVisualActive = true, isWideLayout = false,
                hasErrorMessage = false, isSubViewControls = false, detailProgress = 0f, postSettleWarmReady = false,
            ),
        )
        assertTrue(
            NowPlayingSubViewStagingPolicy.shouldMountStaticFluidBackdrop(
                hasMountedFluidBackdrop = false, isDynamicArtworkVisualActive = true, isWideLayout = false,
                hasErrorMessage = false, isSubViewControls = true, detailProgress = 0.05f, postSettleWarmReady = false,
            ),
        )
    }
}
