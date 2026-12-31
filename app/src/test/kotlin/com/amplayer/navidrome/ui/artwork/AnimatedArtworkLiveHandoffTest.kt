package com.amplayer.navidrome.ui.artwork

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageBitmapConfig
import androidx.compose.ui.graphics.colorspace.ColorSpaces
import androidx.compose.ui.graphics.toArgb
import com.amplayer.navidrome.core.designsystem.theme.AnimatedArtworkEdgeSample
import com.amplayer.navidrome.core.designsystem.theme.ArtworkContentBounds
import com.amplayer.navidrome.core.designsystem.theme.VideoEdgeMargins
import com.amplayer.navidrome.core.playback.artwork.AnimatedArtworkOwner
import com.amplayer.navidrome.core.playback.artwork.AnimatedArtworkVideoPoolPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class AnimatedArtworkLiveHandoffTest {

    private fun fakeImageBitmap(): ImageBitmap = object : ImageBitmap {
        override val width: Int = 16
        override val height: Int = 16
        override val config = ImageBitmapConfig.Argb8888
        override val colorSpace = ColorSpaces.Srgb
        override val hasAlpha: Boolean = true
        override fun readPixels(
            buffer: IntArray, startX: Int, startY: Int, width: Int, height: Int, bufferOffset: Int, stride: Int,
        ) = Unit
        override fun prepareToDraw() = Unit
    }

    private fun sampleEdge(bottom: Color, mood: Color = Color(0xFF223344)): AnimatedArtworkEdgeSample =
        AnimatedArtworkEdgeSample(
            contentBounds = ArtworkContentBounds(0, 0, 100, 100),
            topEdgeColor = Color(0xFF101010),
            bottomEdgeColor = bottom,
            bottomLeftColor = bottom,
            bottomRightColor = bottom,
            leftEdgeColor = bottom,
            rightEdgeColor = bottom,
            overallMoodColor = mood,
            hasHorizontalHueSplit = false,
            isAchromatic = false,
            bottomLuminance = 0.2f,
            topLuminance = 0.2f,
        )

    @Test
    fun `live handoff slot caches captured frame for 350ms TTL and avoids redundant frameProvider calls`() {
        var nowMs = 1_000L
        val slot = AnimatedArtworkLiveHandoffSlot(clockMs = { nowMs })
        val frame1 = fakeImageBitmap()
        val frame2 = fakeImageBitmap()
        val token = Any()
        var captureCount = 0

        slot.register(
            token = token,
            albumKey = "srv:alb1",
            mediaUrl = "https://cdn.example.com/alb1.mp4",
            frameProvider = {
                captureCount++
                if (captureCount == 1) frame1 else frame2
            },
            edgeSample = null,
            edgeMargins = VideoEdgeMargins(),
            videoAspectRatio = 0.75f,
        )

        // First capture invokes frameProvider once and caches result
        val first = slot.peekFor("srv:alb1", captureFrame = true)
        assertNotNull(first)
        assertSame(frame1, first!!.frameBitmap)
        assertEquals(1, captureCount)

        // Repeated peek within 350ms (both captureFrame=true and captureFrame=false) reuses cached frame
        nowMs = 1_200L
        val second = slot.peekFor("srv:alb1", captureFrame = true)
        val third = slot.peekFor("srv:alb1", captureFrame = false)
        assertSame(frame1, second!!.frameBitmap)
        assertSame(frame1, third!!.frameBitmap)
        assertEquals("frameProvider must not re-run within 350ms TTL", 1, captureCount)

        // Re-registering same albumKey (e.g. Compose SideEffect on same expand frame) preserves fresh TTL cache
        slot.register(
            token = token,
            albumKey = "srv:alb1",
            mediaUrl = "https://cdn.example.com/alb1.mp4",
            frameProvider = {
                captureCount++
                frame2
            },
            edgeSample = null,
        )
        assertSame(frame1, slot.peekFor("srv:alb1", captureFrame = false)!!.frameBitmap)
        assertEquals(1, captureCount)

        // Past 350ms TTL -> captureFrame=false returns null frame, captureFrame=true re-captures
        nowMs = 1_000L + AnimatedArtworkLiveHandoffSlot.FRAME_CACHE_TTL_MS + 1L
        assertNull(slot.peekFor("srv:alb1", captureFrame = false)!!.frameBitmap)
        assertEquals(1, captureCount)
        val refreshed = slot.peekFor("srv:alb1", captureFrame = true)
        assertSame(frame2, refreshed!!.frameBitmap)
        assertEquals(2, captureCount)

        // Switching albumKey invalidates previous album's cached frame
        slot.register(token = token, albumKey = "srv:alb2", mediaUrl = null, frameProvider = { captureCount++; frame1 }, edgeSample = null)
        assertNull(slot.peekFor("srv:alb2", captureFrame = false)!!.frameBitmap)
        assertEquals(2, captureCount)
    }

    @Test
    fun `resolveNowPlayingLiveHandoffSeed avoids GPU readback when cached frame or RAM poster exists`() {
        var nowMs = 5_000L
        val slot = AnimatedArtworkLiveHandoffSlot(clockMs = { nowMs })
        val cachedFrame = fakeImageBitmap()
        val liveFrame = fakeImageBitmap()
        var captureCount = 0
        slot.register(
            token = Any(),
            albumKey = "srv:alb",
            mediaUrl = "https://cdn.example.com/a.mp4",
            frameProvider = { captureCount++; liveFrame },
            edgeSample = sampleEdge(Color(0xFF334455)),
            videoAspectRatio = 0.75f,
        )

        // 1. Existing holder frame -> returns null with 0 captures
        assertNull(resolveNowPlayingLiveHandoffSeed(slot, "srv:alb", null, hasHolderFrame = true, hasCachedPoster = false))
        assertEquals(0, captureCount)

        // 2. RAM poster exists -> returns metadata payload without capturing live texture
        val metadataOnly = resolveNowPlayingLiveHandoffSeed(slot, "srv:alb", null, hasHolderFrame = false, hasCachedPoster = true)
        assertNotNull(metadataOnly)
        assertNull(metadataOnly!!.frameBitmap)
        assertEquals(0.75f, metadataOnly.videoAspectRatio!!, 1e-5f)
        assertEquals(0, captureCount)

        // 3. Pre-cached TTL frame exists (e.g. from AppShellNowPlayingOverlayHost or AlbumDetail preemption) -> 0 captures
        slot.cacheCapturedFrame("srv:alb", cachedFrame)
        val fromCache = resolveNowPlayingLiveHandoffSeed(slot, "srv:alb", null, hasHolderFrame = false, hasCachedPoster = false)
        assertNotNull(fromCache)
        assertSame(cachedFrame, fromCache!!.frameBitmap)
        assertEquals(0, captureCount)

        // 4. After TTL expires and no RAM poster exists -> falls back to single capture
        nowMs += AnimatedArtworkLiveHandoffSlot.FRAME_CACHE_TTL_MS + 10L
        val fallbackCaptured = resolveNowPlayingLiveHandoffSeed(slot, "srv:alb", null, hasHolderFrame = false, hasCachedPoster = false)
        assertNotNull(fallbackCaptured)
        assertSame(liveFrame, fallbackCaptured!!.frameBitmap)
        assertEquals(1, captureCount)
    }

    @Test
    fun `evaluateSurfaceHostEligibility reports occluded_by_now_playing for ALBUM while expanded and preserves higher-priority gates`() {
        val occluded = evaluateSurfaceHostEligibility(
            owner = AnimatedArtworkOwner.ALBUM,
            featureEnabled = true,
            reduceMotionEnabled = false,
            isAppForeground = true,
            isScreenInteractive = true,
            wifiOnlyEnabled = true,
            isWifiConnected = true,
            isVisible = true,
            hasPlayableAsset = true,
            isRemoteAsset = false,
            isDiskCached = false,
            nowPlayingExpanded = true,
            isAudioPlaying = true,
            isSubViewBlocking = false,
        )
        assertFalse(occluded.shouldDecode)
        assertEquals(0, occluded.activeDecoderCount)
        assertEquals(AnimatedArtworkVideoPoolPolicy.REASON_OCCLUDED_BY_NOW_PLAYING, occluded.pauseReason)

        val disabled = evaluateSurfaceHostEligibility(
            owner = AnimatedArtworkOwner.ALBUM,
            featureEnabled = false,
            reduceMotionEnabled = false,
            isAppForeground = true,
            isScreenInteractive = true,
            wifiOnlyEnabled = true,
            isWifiConnected = true,
            isVisible = true,
            hasPlayableAsset = true,
            isRemoteAsset = false,
            isDiskCached = false,
            nowPlayingExpanded = true,
            isAudioPlaying = true,
            isSubViewBlocking = false,
        )
        assertEquals(AnimatedArtworkVideoPoolPolicy.REASON_SETTING_DISABLED, disabled.pauseReason)
    }

    @Test
    fun `resolveSurfaceHostPublishedPauseReason suppresses transient resolving no_asset and protects occluded reason`() {
        // Suppresses no_asset while async resolve is still in flight
        assertNull(
            resolveSurfaceHostPublishedPauseReason(
                owner = AnimatedArtworkOwner.ALBUM,
                hasAsset = false,
                isResolving = true,
                decisionPauseReason = AnimatedArtworkVideoPoolPolicy.REASON_NO_ASSET,
                currentBridgeLastPauseReason = null,
                nowPlayingExpanded = false,
            ),
        )
        // Static PLAYER expanded over occluded ALBUM does not overwrite occluded_by_now_playing
        assertNull(
            resolveSurfaceHostPublishedPauseReason(
                owner = AnimatedArtworkOwner.PLAYER,
                hasAsset = false,
                isResolving = false,
                decisionPauseReason = AnimatedArtworkVideoPoolPolicy.REASON_NO_ASSET,
                currentBridgeLastPauseReason = AnimatedArtworkVideoPoolPolicy.REASON_OCCLUDED_BY_NOW_PLAYING,
                nowPlayingExpanded = true,
            ),
        )
        // Standalone static PLAYER without occluded ALBUM still publishes no_asset
        assertEquals(
            AnimatedArtworkVideoPoolPolicy.REASON_NO_ASSET,
            resolveSurfaceHostPublishedPauseReason(
                owner = AnimatedArtworkOwner.PLAYER,
                hasAsset = false,
                isResolving = false,
                decisionPauseReason = AnimatedArtworkVideoPoolPolicy.REASON_NO_ASSET,
                currentBridgeLastPauseReason = null,
                nowPlayingExpanded = true,
            ),
        )
    }

    @Test
    fun `resolveAnimatedBackdropSeedArgb prioritizes melt anchor over edge sample fallbacks`() {
        val primary = Color(0xFF1A2B3C)
        val bottom = Color(0xFF4D5E6F)
        val mood = Color(0xFF708090)
        assertEquals(primary.toArgb(), resolveAnimatedBackdropSeedArgb(sampleEdge(bottom, mood), primary))
        assertEquals(bottom.toArgb(), resolveAnimatedBackdropSeedArgb(sampleEdge(bottom, mood), null))
        assertEquals(mood.toArgb(), resolveAnimatedBackdropSeedArgb(sampleEdge(Color.Transparent, mood), Color.Transparent))
        assertEquals(0, resolveAnimatedBackdropSeedArgb(null, null))
    }
}
