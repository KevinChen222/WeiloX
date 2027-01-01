package com.amplayer.navidrome.ui.artwork

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageBitmapConfig
import androidx.compose.ui.graphics.colorspace.ColorSpaces
import androidx.compose.ui.graphics.toArgb
import com.amplayer.navidrome.core.designsystem.components.TallCardMorphDirection
import com.amplayer.navidrome.core.designsystem.theme.AnimatedArtworkEdgeSample
import com.amplayer.navidrome.core.designsystem.theme.ArtworkContentBounds
import com.amplayer.navidrome.core.designsystem.theme.VideoEdgeMargins
import com.amplayer.navidrome.core.miniplayer.MiniPlayerDynamicMorphIntent
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.playback.artwork.AnimatedArtworkDecoderState
import com.amplayer.navidrome.core.playback.artwork.AnimatedArtworkDiagnosticsBridge
import com.amplayer.navidrome.core.playback.artwork.AnimatedArtworkOwner
import com.amplayer.navidrome.core.playback.artwork.AnimatedArtworkVideoPoolPolicy
import com.amplayer.navidrome.core.source.PluginAnimatedArtworkSpec
import com.amplayer.navidrome.data.AnimatedArtworkPrefsSnapshot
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

    private fun sampleSongAndAlbum(serverId: ServerId = ServerId("plugin:demo@1"), albumId: String = "alb_lover"): Pair<Song, Album> {
        val song = Song(
            id = "song_1", serverId = serverId, title = "Lover", albumId = albumId,
            albumTitle = "Lover", artistId = "art_1", displayArtist = "Taylor Swift", coverArtId = "cov_1",
        )
        val album = Album(
            id = albumId, serverId = serverId, title = "Lover",
            displayArtist = "Taylor Swift", artistId = "art_1", coverArtId = "cov_1",
        )
        return song to album
    }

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

    @Test
    fun `EXPAND_FROM_MINI prefers WarmCache firstFramePoster over mid-playback AlbumDetail and skips GPU captures`() {
        val (song, album) = sampleSongAndAlbum()
        val albumKey = buildAnimatedArtworkAlbumKey(song)
        val prefs = AnimatedArtworkPrefsSnapshot(enabled = true)
        val mediaUrl = "https://cdn.example.com/lover-3x4.mp4"
        val firstFramePoster = fakeImageBitmap()
        val albumMidPlaybackFrame = fakeImageBitmap()
        val stalePlayerPausedFrame = fakeImageBitmap()

        val albumSlot = AnimatedArtworkLiveHandoffSlot()
        val playerSlot = NowPlayingAnimatedArtworkHandoffSlot()
        var albumCaptureCalls = 0
        var playerCaptureCalls = 0
        var pauseCalls = 0

        albumSlot.register(
            token = Any(), albumKey = albumKey, mediaUrl = mediaUrl,
            frameProvider = { albumCaptureCalls++; albumMidPlaybackFrame },
            edgeSample = sampleEdge(Color(0xFF205020)), edgeMargins = VideoEdgeMargins(trimTopFraction = 0.02f),
            videoAspectRatio = 0.74f,
        )
        // Even when AlbumDetail has a hot TTL frame cached, EXPAND_FROM_MINI must still pick frame 0
        albumSlot.cacheCapturedFrame(albumKey, albumMidPlaybackFrame)
        playerSlot.register(
            token = Any(), albumKey = albumKey, frameBitmap = stalePlayerPausedFrame,
            edgeSample = sampleEdge(Color(0xFF0A2444)), edgeMargins = VideoEdgeMargins(trimTopFraction = 0.03f),
            videoAspectRatio = 0.748f, mediaUrl = mediaUrl,
            frameProvider = { playerCaptureCalls++; stalePlayerPausedFrame },
        )

        val warmCacheKey = AnimatedArtworkWarmCache.buildCacheKey(album, listOf(song), prefs)
        val warmHit = WarmCachedArtwork(
            cacheKey = warmCacheKey, spec = PluginAnimatedArtworkSpec(tallVideoUrl = mediaUrl, aspectRatio = 0.75f),
            edgeSample = sampleEdge(Color(0xFF502020)), edgeMargins = VideoEdgeMargins(trimTopFraction = 0.04f),
            posterBitmap = firstFramePoster, videoAspectRatio = 0.752f, posterCapturedAtFrameZero = true,
        )
        val warmIncludePosterCalls = mutableListOf<Boolean>()

        val snap = peekActiveDynamicSnapshotFromSlots(
            song = song, prefs = prefs, playerHandoff = playerSlot, liveHandoff = albumSlot,
            decoderState = AnimatedArtworkDecoderState(owner = AnimatedArtworkOwner.ALBUM, requestKey = "$albumKey:album", videoAspectRatio = 0.75f),
            warmLookup = { includePoster -> warmIncludePosterCalls += includePoster; if (includePoster) warmHit else warmHit.copy(posterBitmap = null) },
            intent = MiniPlayerDynamicMorphIntent.EXPAND_FROM_MINI,
            onCollapseOrDragPausePlayer = { pauseCalls++ },
        )
        assertNotNull(snap)
        assertSame("EXPAND_FROM_MINI must strictly choose WarmCache frame-0 poster", firstFramePoster, snap!!.posterBitmap)
        assertEquals(0.752f, snap.videoAspectRatio!!, 1e-5f)
        assertEquals(VideoEdgeMargins(trimTopFraction = 0.04f), snap.edgeMargins)
        assertEquals(listOf(true), warmIncludePosterCalls)
        assertEquals("AlbumDetail frameProvider must not be invoked when WarmCache has frame 0", 0, albumCaptureCalls)
        assertEquals("playerHandoff frameProvider must not be invoked on EXPAND_FROM_MINI", 0, playerCaptureCalls)
        assertEquals("EXPAND_FROM_MINI must never trigger collapse pause callback", 0, pauseCalls)
        assertNull("EXPAND_FROM_MINI must never publish frozen handoff frame", playerSlot.publishedFrozenFrame)

        // Cold first visit (WarmCache has no posterBitmap yet): falls back cleanly to AlbumDetail liveHandoff
        val coldAlbumSlot = AnimatedArtworkLiveHandoffSlot()
        var coldAlbumCaptures = 0
        coldAlbumSlot.register(
            token = Any(), albumKey = albumKey, mediaUrl = mediaUrl,
            frameProvider = { coldAlbumCaptures++; albumMidPlaybackFrame },
            edgeSample = sampleEdge(Color(0xFF205020)), videoAspectRatio = 0.75f,
        )
        val coldSnap = peekActiveDynamicSnapshotFromSlots(
            song = song, prefs = prefs, playerHandoff = playerSlot, liveHandoff = coldAlbumSlot,
            decoderState = AnimatedArtworkDecoderState(),
            warmLookup = { warmHit.copy(posterBitmap = null) },
            intent = MiniPlayerDynamicMorphIntent.EXPAND_FROM_MINI,
            onCollapseOrDragPausePlayer = { pauseCalls++ },
        )
        assertNotNull(coldSnap)
        assertSame("Cold EXPAND_FROM_MINI without WarmCache poster falls back to liveHandoff", albumMidPlaybackFrame, coldSnap!!.posterBitmap)
        assertEquals(1, coldAlbumCaptures)
        assertEquals(0, playerCaptureCalls)
        assertEquals(0, pauseCalls)
    }

    @Test
    fun `COLLAPSE_OR_DRAG_FROM_EXPANDED pauses synchronously before playerHandoff capture and prefers pausedCurrentFrame`() {
        val (song, album) = sampleSongAndAlbum()
        val albumKey = buildAnimatedArtworkAlbumKey(song)
        val prefs = AnimatedArtworkPrefsSnapshot(enabled = true)
        val mediaUrl = "https://cdn.example.com/lover-3x4.mp4"
        val firstFramePoster = fakeImageBitmap()
        val albumMidPlaybackFrame = fakeImageBitmap()
        val pausedCurrentFrame = fakeImageBitmap()

        val events = mutableListOf<String>()
        var albumCaptureCalls = 0
        val warmIncludePosterCalls = mutableListOf<Boolean>()

        val albumSlot = AnimatedArtworkLiveHandoffSlot()
        albumSlot.register(
            token = Any(), albumKey = albumKey, mediaUrl = mediaUrl,
            frameProvider = { albumCaptureCalls++; albumMidPlaybackFrame },
            edgeSample = sampleEdge(Color(0xFF205020)), videoAspectRatio = 0.74f,
        )
        val playerSlot = NowPlayingAnimatedArtworkHandoffSlot()
        playerSlot.register(
            token = Any(), albumKey = albumKey, frameBitmap = firstFramePoster,
            edgeSample = sampleEdge(Color(0xFF0A2444)), edgeMargins = VideoEdgeMargins(trimTopFraction = 0.045f),
            videoAspectRatio = 0.748f, mediaUrl = mediaUrl,
            frameProvider = {
                events += "capture_paused_384"
                pausedCurrentFrame
            },
        )
        val warmHit = WarmCachedArtwork(
            cacheKey = AnimatedArtworkWarmCache.buildCacheKey(album, listOf(song), prefs),
            spec = PluginAnimatedArtworkSpec(tallVideoUrl = mediaUrl, aspectRatio = 0.75f),
            edgeSample = sampleEdge(Color(0xFF502020)), posterBitmap = firstFramePoster,
            videoAspectRatio = 0.752f, posterCapturedAtFrameZero = true,
        )

        AnimatedArtworkDiagnosticsBridge.resetForTesting()
        val snap = peekActiveDynamicSnapshotFromSlots(
            song = song, prefs = prefs, playerHandoff = playerSlot, liveHandoff = albumSlot,
            decoderState = AnimatedArtworkDecoderState(owner = AnimatedArtworkOwner.PLAYER, requestKey = "$albumKey:player", videoAspectRatio = 0.75f),
            warmLookup = { includePoster -> warmIncludePosterCalls += includePoster; if (includePoster) warmHit else warmHit.copy(posterBitmap = null) },
            intent = MiniPlayerDynamicMorphIntent.COLLAPSE_OR_DRAG_FROM_EXPANDED,
            onCollapseOrDragPausePlayer = { events += "pause_player" },
        )
        assertNotNull(snap)
        assertEquals("PLAYER must pause synchronously BEFORE TextureView capture", listOf("pause_player", "capture_paused_384"), events)
        assertSame("COLLAPSE_OR_DRAG_FROM_EXPANDED must prefer playerHandoff pausedCurrentFrame", pausedCurrentFrame, snap!!.posterBitmap)
        assertEquals(0.748f, snap.videoAspectRatio!!, 1e-5f)
        assertEquals(0, albumCaptureCalls)
        assertEquals(listOf(false), warmIncludePosterCalls)
        val published = playerSlot.publishedFrozenFrame
        assertNotNull("Collapse capture must publish RAM-only frozen frame for AlbumDetail", published)
        assertEquals(albumKey, published!!.albumKey)
        assertEquals(mediaUrl, published.mediaUrl)
        assertSame(pausedCurrentFrame, published.frameBitmap)
        assertTrue(
            AnimatedArtworkDiagnosticsBridge.snapshot().recentEvents.any {
                it.event == AnimatedArtworkDiagnosticsBridge.EVENT_PLAYER_FREEZE_HANDOFF
            },
        )
        AnimatedArtworkDiagnosticsBridge.resetForTesting()
    }

    @Test
    fun `NowPlayingAnimatedFrameHolder isolates dual frame slots, tracks freshness, and routes SubView morph by direction`() {
        val holder = NowPlayingAnimatedFrameHolder()
        val key = "plugin:demo@1:alb_lover:player"
        val firstFrame = fakeImageBitmap()
        val pausedFrame = fakeImageBitmap()
        val coldSeed = fakeImageBitmap()
        val heroRect = Rect(10f, 20f, 410f, 420f)
        holder.heroArtworkRect = heroRect

        // Commit frame 0 into firstFramePoster slot -> never leaks into pausedCurrentFrame freshness
        holder.commitFirstFramePoster(key, firstFrame)
        assertSame(firstFrame, holder.firstFramePosterFor(key))
        assertNull(holder.pausedCurrentFrameFor(key))
        assertFalse(holder.hasFreshPausedFrameFor(key))
        assertSame(firstFrame, holder.resolveDisplayFrame(key, AnimatedArtworkDisplayFrameRole.FIRST_FRAME, firstFrame, coldSeed))
        assertSame(firstFrame, holder.resolveDisplayFrame(key, AnimatedArtworkDisplayFrameRole.PAUSED_CURRENT_FRAME, firstFrame, coldSeed))

        // Stage exact paused frame on freeze -> immediately visible & marked fresh for 0ms reuse
        holder.stagePausedCurrentFrame(key, pausedFrame)
        assertTrue(holder.hasFreshPausedFrameFor(key))
        assertSame(pausedFrame, holder.pausedCurrentFrameFor(key))
        assertSame(firstFrame, holder.resolveDisplayFrame(key, AnimatedArtworkDisplayFrameRole.FIRST_FRAME, firstFrame, coldSeed))
        assertSame(pausedFrame, holder.resolveDisplayFrame(key, AnimatedArtworkDisplayFrameRole.PAUSED_CURRENT_FRAME, firstFrame, coldSeed))

        // Direction-based SubViewMorph frame routing
        assertSame(pausedFrame, resolveSubViewMorphFrameBitmap(TallCardMorphDirection.COLLAPSE_TO_SQUARE, pausedFrame, firstFrame))
        assertSame(firstFrame, resolveSubViewMorphFrameBitmap(TallCardMorphDirection.EXPAND_TO_FULL_BLEED, pausedFrame, firstFrame))
        assertSame(firstFrame, resolveSubViewMorphFrameBitmap(TallCardMorphDirection.COLLAPSE_TO_SQUARE, null, firstFrame))
        assertSame(pausedFrame, resolveSubViewMorphFrameBitmap(TallCardMorphDirection.EXPAND_TO_FULL_BLEED, pausedFrame, null))

        // Live decoding advances -> paused frame is no longer fresh (next freeze will re-capture)
        holder.promoteStagedPausedFrame(key)
        holder.markLiveDecoderAdvanced()
        assertFalse(holder.hasFreshPausedFrameFor(key))
        assertSame(pausedFrame, holder.pausedCurrentFrameFor(key))

        // clearFrame clears both frame slots while preserving heroArtworkRect across track switches
        holder.clearFrame()
        assertNull(holder.pausedCurrentFrameFor(key))
        assertNull(holder.firstFramePosterFor(key))
        assertFalse(holder.hasFreshPausedFrameFor(key))
        assertEquals(heroRect, holder.heroArtworkRect)

        // Freeze pause-reason routing & legacy frame-0 self-healing check
        assertEquals(
            AnimatedArtworkVideoPoolPolicy.REASON_LYRICS_OR_QUEUE_ACTIVE,
            resolveNowPlayingFreezePauseReason(enteringSubView = true, isSheetDragging = false, enteringDragOrExit = false),
        )
        assertEquals(
            AnimatedArtworkPlaybackGate.REASON_TRANSITION_DRAGGING,
            resolveNowPlayingFreezePauseReason(enteringSubView = false, isSheetDragging = true, enteringDragOrExit = true),
        )
        assertEquals(
            AnimatedArtworkPlaybackGate.REASON_TRANSITION_SCALING,
            resolveNowPlayingFreezePauseReason(enteringSubView = false, isSheetDragging = false, enteringDragOrExit = true),
        )
        assertEquals(
            AnimatedArtworkVideoPoolPolicy.REASON_AUDIO_PAUSED,
            resolveNowPlayingFreezePauseReason(enteringSubView = false, isSheetDragging = false, enteringDragOrExit = false),
        )
        assertTrue(
            shouldRecordNowPlayingWarmArtwork(
                warmRecordedForKey = false, isCachedHit = true, hasCachedPoster = true, hasEdgeSample = true,
                warmVideoAspectRatio = 0.75f, liveVideoAspectRatio = 0.75f,
                posterCapturedAtFrameZero = false, isTrueFirstFrameEligible = true,
            ),
        )
        assertFalse(
            shouldRecordNowPlayingWarmArtwork(
                warmRecordedForKey = false, isCachedHit = true, hasCachedPoster = true, hasEdgeSample = true,
                warmVideoAspectRatio = 0.75f, liveVideoAspectRatio = 0.75f,
                posterCapturedAtFrameZero = false, isTrueFirstFrameEligible = false,
            ),
        )
    }

    @Test
    fun `EXPAND_FROM_MINI invokes synchronous onExpandPauseAlbum callback while COLLAPSE_OR_DRAG only invokes player pause`() {
        val (song, album) = sampleSongAndAlbum()
        val albumKey = buildAnimatedArtworkAlbumKey(song)
        val prefs = AnimatedArtworkPrefsSnapshot(enabled = true)
        val mediaUrl = "https://cdn.example.com/lover-3x4.mp4"
        val firstFramePoster = fakeImageBitmap()
        val albumSlot = AnimatedArtworkLiveHandoffSlot()
        val playerSlot = NowPlayingAnimatedArtworkHandoffSlot()
        val warmHit = WarmCachedArtwork(
            cacheKey = AnimatedArtworkWarmCache.buildCacheKey(album, listOf(song), prefs),
            spec = PluginAnimatedArtworkSpec(tallVideoUrl = mediaUrl, aspectRatio = 0.75f),
            edgeSample = sampleEdge(Color(0xFF502020)), posterBitmap = firstFramePoster,
            videoAspectRatio = 0.75f, posterCapturedAtFrameZero = true,
        )

        var expandPauseAlbumCalls = 0
        var collapsePausePlayerCalls = 0
        val expandSnap = peekActiveDynamicSnapshotFromSlots(
            song = song, prefs = prefs, playerHandoff = playerSlot, liveHandoff = albumSlot,
            decoderState = AnimatedArtworkDecoderState(owner = AnimatedArtworkOwner.ALBUM, requestKey = "$albumKey:album"),
            warmLookup = { warmHit },
            intent = MiniPlayerDynamicMorphIntent.EXPAND_FROM_MINI,
            onCollapseOrDragPausePlayer = { collapsePausePlayerCalls++ },
            onExpandPauseAlbum = { expandPauseAlbumCalls++ },
        )
        assertNotNull(expandSnap)
        assertEquals("EXPAND_FROM_MINI must synchronously pause underlying ALBUM decoder", 1, expandPauseAlbumCalls)
        assertEquals(0, collapsePausePlayerCalls)

        val collapseSnap = peekActiveDynamicSnapshotFromSlots(
            song = song, prefs = prefs, playerHandoff = playerSlot, liveHandoff = albumSlot,
            decoderState = AnimatedArtworkDecoderState(owner = AnimatedArtworkOwner.PLAYER, requestKey = "$albumKey:player"),
            warmLookup = { warmHit },
            intent = MiniPlayerDynamicMorphIntent.COLLAPSE_OR_DRAG_FROM_EXPANDED,
            onCollapseOrDragPausePlayer = { collapsePausePlayerCalls++ },
            onExpandPauseAlbum = { expandPauseAlbumCalls++ },
        )
        assertNotNull(collapseSnap)
        assertEquals("COLLAPSE_OR_DRAG must not invoke onExpandPauseAlbum", 1, expandPauseAlbumCalls)
        assertEquals(1, collapsePausePlayerCalls)

        // Capture max-dim & live TextureView stage deferral invariants for NowPlaying
        assertEquals(256, NOW_PLAYING_COLLAPSE_MORPH_FRAME_MAX_DIM_PX)
        assertEquals(
            NOW_PLAYING_COLLAPSE_MORPH_FRAME_MAX_DIM_PX,
            resolveNowPlayingFreezeCaptureMaxDimPx(enteringCollapseOrDrag = true, isSheetCollapsing = false),
        )
        assertEquals(
            NOW_PLAYING_COLLAPSE_MORPH_FRAME_MAX_DIM_PX,
            resolveNowPlayingFreezeCaptureMaxDimPx(enteringCollapseOrDrag = false, isSheetCollapsing = true),
        )
        assertEquals(
            MORPH_FROZEN_FRAME_MAX_DIM_PX,
            resolveNowPlayingFreezeCaptureMaxDimPx(enteringCollapseOrDrag = false, isSheetCollapsing = false),
        )
        assertFalse(shouldMountNowPlayingLiveTextureStage(hasMountedLiveTexture = false, isMorphSettled = false))
        assertTrue(shouldMountNowPlayingLiveTextureStage(hasMountedLiveTexture = false, isMorphSettled = true))
        assertTrue(shouldMountNowPlayingLiveTextureStage(hasMountedLiveTexture = true, isMorphSettled = false))
    }
}
