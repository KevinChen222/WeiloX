package com.amplayer.navidrome.ui.artwork

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageBitmapConfig
import androidx.compose.ui.graphics.colorspace.ColorSpaces
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.playback.artwork.AnimatedArtworkDiagnosticsBridge
import com.amplayer.navidrome.core.source.PluginAnimatedArtworkSpec
import com.amplayer.navidrome.data.AnimatedArtworkPrefsSnapshot
import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class PlayerFrozenFrameHandoffTest {

    @Before
    fun setUp() {
        AnimatedArtworkDiagnosticsBridge.resetForTesting()
    }

    @After
    fun tearDown() {
        AnimatedArtworkDiagnosticsBridge.resetForTesting()
    }

    private fun fakeImageBitmap(w: Int = 384, h: Int = 384): ImageBitmap = object : ImageBitmap {
        override val width: Int = w
        override val height: Int = h
        override val config = ImageBitmapConfig.Argb8888
        override val colorSpace = ColorSpaces.Srgb
        override val hasAlpha: Boolean = true
        override fun readPixels(
            buffer: IntArray, startX: Int, startY: Int, width: Int, height: Int, bufferOffset: Int, stride: Int,
        ) = Unit
        override fun prepareToDraw() = Unit
    }

    @Test
    fun `PublishedPlayerFrozenFrame matches strictly by canonical serverId albumId plus mediaUrl and valid bitmap`() {
        val bmp = fakeImageBitmap(288, 384)
        val zeroBmp = fakeImageBitmap(0, 384)
        val keyInst1 = buildAnimatedArtworkAlbumKey(ServerId("plugin:navidrome@inst1"), "alb_lover")
        val keyInst2 = buildAnimatedArtworkAlbumKey(ServerId("plugin:navidrome@inst2"), "alb_lover")
        val url = "https://cdn.example.com/lover-3x4.mp4"

        val frame = PublishedPlayerFrozenFrame(keyInst1, url, bmp, generation = 1L)
        assertTrue(frame.matchesAlbumAndMedia(keyInst1, url))
        // Multi-instance Plugin-First isolation: same albumId on another serverId must NEVER match.
        assertFalse(frame.matchesAlbumAndMedia(keyInst2, url))
        // Different album or different mediaUrl must NEVER match.
        assertFalse(frame.matchesAlbumAndMedia("plugin:navidrome@inst1:alb_other", url))
        assertFalse(frame.matchesAlbumAndMedia(keyInst1, "https://cdn.example.com/lover-1x1.mp4"))
        assertFalse(frame.matchesAlbumAndMedia(null, url))
        assertFalse(frame.matchesAlbumAndMedia(keyInst1, null))
        assertFalse(frame.matchesAlbumAndMedia("", url))
        assertFalse(frame.matchesAlbumAndMedia(keyInst1, "  "))
        // Recycled / invalid bitmap or non-positive generation must be rejected.
        assertFalse(frame.matchesAlbumAndMedia(keyInst1, url, isBitmapValid = { false }))
        assertFalse(PublishedPlayerFrozenFrame(keyInst1, url, zeroBmp, generation = 1L).matchesAlbumAndMedia(keyInst1, url))
        assertFalse(PublishedPlayerFrozenFrame(keyInst1, url, bmp, generation = 0L).matchesAlbumAndMedia(keyInst1, url))
        assertTrue(isValidHandoffImageBitmap(bmp))
        assertFalse(isValidHandoffImageBitmap(zeroBmp))
        assertFalse(isValidHandoffImageBitmap(null))
    }

    @Test
    fun `NowPlayingAnimatedArtworkHandoffSlot publishes deduplicated generations and keeps unregister safe without cross-album leaks`() {
        val recycled = mutableSetOf<ImageBitmap>()
        val slot = NowPlayingAnimatedArtworkHandoffSlot(isBitmapValid = { it !in recycled && it.width > 0 && it.height > 0 })
        val token = Any()
        val albumA = "plugin:navidrome@1:alb_lover"
        val albumB = "plugin:navidrome@1:alb_1989"
        val urlA = "https://cdn.example.com/lover.mp4"
        val urlB = "https://cdn.example.com/1989.mp4"
        val butterfly1 = fakeImageBitmap()
        val butterfly2 = fakeImageBitmap()
        val posterA = fakeImageBitmap()

        slot.register(token = token, albumKey = albumA, frameBitmap = posterA, mediaUrl = urlA, frameProvider = { butterfly1 })

        // 1. captureForCollapseHandoff publishes gen=1 and logs player_freeze_handoff once.
        val payload = slot.captureForCollapseHandoff(albumA)
        assertNotNull(payload)
        assertSame(butterfly1, payload!!.frameBitmap)
        val pub1 = slot.publishedFrozenFrame
        assertNotNull(pub1)
        assertEquals(1L, pub1!!.generation)
        assertSame(butterfly1, pub1.frameBitmap)
        assertEquals(1, AnimatedArtworkDiagnosticsBridge.snapshot().recentEvents.count {
            it.event == AnimatedArtworkDiagnosticsBridge.EVENT_PLAYER_FREEZE_HANDOFF
        })

        // 2. Duplicate publish of identical (albumKey, mediaUrl, bitmap) deduplicates without bumping generation or duplicate log.
        val dup = slot.publishFrozenFrame(albumA, urlA, butterfly1, "collapse_handoff")
        assertSame(pub1, dup)
        assertEquals(1L, slot.publishedFrozenFrame!!.generation)
        assertEquals(1, AnimatedArtworkDiagnosticsBridge.snapshot().recentEvents.count {
            it.event == AnimatedArtworkDiagnosticsBridge.EVENT_PLAYER_FREEZE_HANDOFF
        })

        // 3. unregister(token) after collapse MUST preserve valid just-published frame until AlbumDetail resumes decoding!
        slot.unregister(token)
        assertNull(slot.peekFor(albumA, captureFrame = false))
        assertSame(pub1, slot.publishedFrozenFrame)

        // 4. Registering a different album immediately clears stale Album A published frame (zero cross-album leak).
        slot.register(token = token, albumKey = albumB, frameBitmap = posterA, mediaUrl = urlB, frameProvider = { null })
        assertNull(slot.publishedFrozenFrame)

        // 5. Audio-paused collapse where frameProvider returns null still returns entry.frameBitmap fallback without publishing poster!
        val pausedCollapse = slot.captureForCollapseHandoff(albumB)
        assertSame(posterA, pausedCollapse!!.frameBitmap)
        assertNull("Poster fallback must not falsely publish into publishedFrozenFrame", slot.publishedFrozenFrame)

        // 6. Publishing a newer frame increments generation monotonically even after clearPublishedFrozenFrame().
        val pub2 = slot.publishFrozenFrame(albumB, urlB, butterfly2, "freeze_transition")
        assertEquals(2L, pub2!!.generation)
        slot.clearPublishedFrozenFrame()
        assertNull(slot.publishedFrozenFrame)
        val pub3 = slot.publishFrozenFrame(albumB, urlB, butterfly2, "collapse_handoff")
        assertEquals(3L, pub3!!.generation)

        // 7. unregister(token) prunes a recycled published bitmap; clear() always wipes published frame.
        recycled += butterfly2
        slot.unregister(token)
        assertNull(slot.publishedFrozenFrame)

        slot.register(token = token, albumKey = albumA, frameBitmap = posterA, mediaUrl = urlA, frameProvider = { butterfly1 })
        slot.publishFrozenFrame(albumA, urlA, butterfly1, "collapse_handoff")
        assertNotNull(slot.publishedFrozenFrame)
        slot.clear()
        assertNull(slot.publishedFrozenFrame)
        assertNull(slot.peekFor(albumA, captureFrame = false))
    }

    @Test
    fun `resolvePendingPlayerFrozenFrame prevents stale re-adoption on fresh open or post-resume drag while adopting new collapses`() {
        val albumKey = "plugin:navidrome@1:alb_lover"
        val url = "https://cdn.example.com/lover.mp4"
        val butterfly1 = fakeImageBitmap()
        val butterfly2 = fakeImageBitmap()
        val pub1 = PublishedPlayerFrozenFrame(albumKey, url, butterfly1, generation = 1L)
        val pub2 = PublishedPlayerFrozenFrame(albumKey, url, butterfly2, generation = 2L)

        // Fresh album open while NowPlaying is not expanded seeds consumed gen to existing published gen (ignores old session).
        val freshConsumed = initialConsumedPlayerHandoffGeneration(pub1, nowPlayingExpanded = false)
        assertEquals(1L, freshConsumed)
        assertNull(
            resolvePendingPlayerFrozenFrame(
                published = pub1, albumKey = albumKey, mediaUrl = url, lastConsumedGeneration = freshConsumed,
                isOpening = true, isDragging = false, isClosing = false,
                displayFrameRole = AnimatedArtworkDisplayFrameRole.FIRST_FRAME, nowPlayingExpanded = false,
            ),
        )

        // Existing AlbumDetail (consumed=0) occluded by NowPlaying adopts pub1 on Frame 0.
        val adopted1 = resolvePendingPlayerFrozenFrame(
            published = pub1, albumKey = albumKey, mediaUrl = url, lastConsumedGeneration = 0L,
            isOpening = false, isDragging = false, isClosing = false,
            displayFrameRole = AnimatedArtworkDisplayFrameRole.PAUSED_CURRENT_FRAME, nowPlayingExpanded = true,
        )
        assertSame(pub1, adopted1)

        // Once consumed (lastConsumed=1), stale pub1 is NEVER re-adopted during subsequent OCCLUSION_RECOVERY or pause.
        assertNull(
            resolvePendingPlayerFrozenFrame(
                published = pub1, albumKey = albumKey, mediaUrl = url, lastConsumedGeneration = 1L,
                isOpening = false, isDragging = false, isClosing = false,
                displayFrameRole = AnimatedArtworkDisplayFrameRole.PAUSED_CURRENT_FRAME, nowPlayingExpanded = false,
            ),
        )

        // Second NowPlaying collapse bumps gen=2 -> immediately adopted during OCCLUSION_RECOVERY.
        val adopted2 = resolvePendingPlayerFrozenFrame(
            published = pub2, albumKey = albumKey, mediaUrl = url, lastConsumedGeneration = 1L,
            isOpening = false, isDragging = false, isClosing = false,
            displayFrameRole = AnimatedArtworkDisplayFrameRole.PAUSED_CURRENT_FRAME, nowPlayingExpanded = false,
        )
        assertSame(pub2, adopted2)

        // Never adopts during DRAGGING, CLOSING, or non-occluded FIRST_FRAME.
        assertNull(
            resolvePendingPlayerFrozenFrame(
                published = pub2, albumKey = albumKey, mediaUrl = url, lastConsumedGeneration = 0L,
                isOpening = false, isDragging = true, isClosing = false,
                displayFrameRole = AnimatedArtworkDisplayFrameRole.PAUSED_CURRENT_FRAME, nowPlayingExpanded = false,
            ),
        )
        assertNull(
            resolvePendingPlayerFrozenFrame(
                published = pub2, albumKey = albumKey, mediaUrl = url, lastConsumedGeneration = 0L,
                isOpening = false, isDragging = false, isClosing = true,
                displayFrameRole = AnimatedArtworkDisplayFrameRole.PAUSED_CURRENT_FRAME, nowPlayingExpanded = false,
            ),
        )
        assertNull(
            resolvePendingPlayerFrozenFrame(
                published = pub2, albumKey = albumKey, mediaUrl = url, lastConsumedGeneration = 0L,
                isOpening = false, isDragging = false, isClosing = false,
                displayFrameRole = AnimatedArtworkDisplayFrameRole.FIRST_FRAME, nowPlayingExpanded = false,
            ),
        )
    }

    @Test
    fun `WS1 publishFrozenFrame stays RAM-only and never mutates WarmCache firstFramePoster`() {
        val tempDir: File = Files.createTempDirectory("player_handoff_warm_test").toFile()
        try {
            val serverId = ServerId("plugin:navidrome@1")
            val album = Album(id = "alb_lover", serverId = serverId, title = "Lover", displayArtist = "Taylor Swift", artistId = "a1", coverArtId = "c1")
            val song = Song(id = "s1", serverId = serverId, title = "Lover", albumId = "alb_lover", albumTitle = "Lover", artistId = "a1", displayArtist = "Taylor Swift", coverArtId = "c1")
            val prefs = AnimatedArtworkPrefsSnapshot(enabled = true)
            val url = "https://cdn.example.com/lover.mp4"
            val spec = PluginAnimatedArtworkSpec(tallVideoUrl = url, aspectRatio = 0.75f)
            val warmFrame0Poster = fakeImageBitmap(404, 540)
            val playerButterfly = fakeImageBitmap(288, 384)

            val warmCache = AnimatedArtworkWarmCache(
                cacheRootDir = tempDir,
                isVideoDiskCached = { true },
                bitmapDecoder = { warmFrame0Poster },
                posterEncoder = { _, file -> file.writeBytes(byteArrayOf(1)); true },
                persistAsync = false,
            )
            warmCache.recordWarmArtwork(album, listOf(song), prefs, spec, capturedBitmap = null, edgeSample = null, isTrueFirstFrame = true)
            val beforeWarm = warmCache.lookupCachedSync(album, listOf(song), prefs, includePoster = false)
            assertNotNull(beforeWarm)

            val slot = NowPlayingAnimatedArtworkHandoffSlot()
            val albumKey = buildAnimatedArtworkAlbumKey(album)
            slot.register(Any(), albumKey, frameBitmap = warmFrame0Poster, mediaUrl = url, frameProvider = { playerButterfly })
            slot.captureForCollapseHandoff(albumKey)

            assertSame(playerButterfly, slot.publishedFrozenFrame?.frameBitmap)
            val afterWarm = warmCache.lookupCachedSync(album, listOf(song), prefs, includePoster = true, loadPosterFromRamOnly = true)
            assertNull("RAM-only handoff must never write player frozen frame into WarmCache.firstFramePoster", afterWarm?.posterBitmap)
            assertEquals(beforeWarm!!.cacheKey, afterWarm!!.cacheKey)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `WS4-B 192px close capture reduces pixel area by 4_0x while keeping 384px for drag and rebound`() {
        assertEquals(192, CLOSE_MORPH_FROZEN_FRAME_MAX_DIM_PX)
        assertEquals(384, MORPH_FROZEN_FRAME_MAX_DIM_PX)
        assertEquals(MORPH_FROZEN_FRAME_MAX_DIM_PX, resolveAlbumDetailTransitionCaptureMaxDimPx(forDragging = true))
        assertEquals(CLOSE_MORPH_FROZEN_FRAME_MAX_DIM_PX, resolveAlbumDetailTransitionCaptureMaxDimPx(forDragging = false))
        assertEquals(CLOSE_MORPH_FROZEN_FRAME_MAX_DIM_PX, resolveAlbumDetailSyncFreezeCaptureMaxDimPx(enteringClosing = true, isDragging = false))
        assertEquals(MORPH_FROZEN_FRAME_MAX_DIM_PX, resolveAlbumDetailSyncFreezeCaptureMaxDimPx(enteringClosing = false, isDragging = true))
        assertEquals(MORPH_FROZEN_FRAME_MAX_DIM_PX, resolveAlbumDetailSyncFreezeCaptureMaxDimPx(enteringClosing = true, isDragging = true))

        val drag3x4 = computeFrozenFrameCaptureSize(1080, 1498, 0.75f, resolveAlbumDetailTransitionCaptureMaxDimPx(forDragging = true))
        val close3x4 = computeFrozenFrameCaptureSize(1080, 1498, 0.75f, resolveAlbumDetailTransitionCaptureMaxDimPx(forDragging = false))
        assertEquals(288 to 384, drag3x4)
        assertEquals(144 to 192, close3x4)
        val ratio3x4 = (drag3x4.first * drag3x4.second).toFloat() / (close3x4.first * close3x4.second).toFloat()
        assertEquals(4.0f, ratio3x4, 1e-4f)

        val drag1x1 = computeFrozenFrameCaptureSize(1080, 1080, 1f, resolveAlbumDetailTransitionCaptureMaxDimPx(forDragging = true))
        val close1x1 = computeFrozenFrameCaptureSize(1080, 1080, 1f, resolveAlbumDetailTransitionCaptureMaxDimPx(forDragging = false))
        assertEquals(384 to 384, drag1x1)
        assertEquals(192 to 192, close1x1)
        val ratio1x1 = (drag1x1.first * drag1x1.second).toFloat() / (close1x1.first * close1x1.second).toFloat()
        assertEquals(4.0f, ratio1x1, 1e-4f)
    }

    @Test
    fun `captureForCollapseHandoff reuses fresh paused frame in 0ms and deduplicates repeat collapse captures back to frameHolder`() {
        val recycled = mutableSetOf<ImageBitmap>()
        val slot = NowPlayingAnimatedArtworkHandoffSlot(isBitmapValid = { it !in recycled && it.width > 0 && it.height > 0 })
        val frameHolder = NowPlayingAnimatedFrameHolder()
        val token = Any()
        val albumKey = "plugin:navidrome@1:alb_lover"
        val requestKey = "$albumKey:player"
        val mediaUrl = "https://cdn.example.com/lover.mp4"
        val freshPausedFrame = fakeImageBitmap(288, 384)
        val liveCapturedFrame = fakeImageBitmap(192, 256)

        // 1. Audio already paused with fresh paused frame -> 0ms reuse with 0 frameProvider calls
        var providerCalls = 0
        slot.register(
            token = token, albumKey = albumKey, frameBitmap = freshPausedFrame, mediaUrl = mediaUrl,
            frameProvider = { providerCalls++; liveCapturedFrame },
            hasFreshPausedFrame = true,
            onCapturedFrame = { frameHolder.stagePausedCurrentFrame(requestKey, it) },
        )
        val reused = slot.captureForCollapseHandoff(albumKey)
        assertSame(freshPausedFrame, reused!!.frameBitmap)
        assertEquals("Fresh paused frame must reuse in 0ms without TextureView.getBitmap()", 0, providerCalls)
        assertSame(freshPausedFrame, slot.publishedFrozenFrame?.frameBitmap)

        // 2. Live playback collapse -> captures ONCE, syncs frameHolder fresh, and deduplicates second call to 0ms
        slot.clearPublishedFrozenFrame()
        frameHolder.clearFrame()
        slot.register(
            token = token, albumKey = albumKey, frameBitmap = freshPausedFrame, mediaUrl = mediaUrl,
            frameProvider = { providerCalls++; liveCapturedFrame },
            hasFreshPausedFrame = false,
            onCapturedFrame = { frameHolder.stagePausedCurrentFrame(requestKey, it) },
        )
        val firstCapture = slot.captureForCollapseHandoff(albumKey)
        assertSame(liveCapturedFrame, firstCapture!!.frameBitmap)
        assertEquals(1, providerCalls)
        assertTrue(
            "Capture must sync back into NowPlayingAnimatedFrameHolder so needsImmediateCapture skips duplicate readback",
            frameHolder.hasFreshPausedFrameFor(requestKey),
        )
        assertSame(liveCapturedFrame, frameHolder.pausedCurrentFrameFor(requestKey))

        val secondCapture = slot.captureForCollapseHandoff(albumKey)
        assertSame(liveCapturedFrame, secondCapture!!.frameBitmap)
        assertEquals("Repeat collapse capture must deduplicate without invoking frameProvider twice", 1, providerCalls)

        // 3. Recycled fresh frame safely falls back to frameProvider instead of returning invalid bitmap
        recycled += liveCapturedFrame
        val fallbackFrame = fakeImageBitmap(192, 256)
        slot.register(
            token = token, albumKey = albumKey, frameBitmap = liveCapturedFrame, mediaUrl = mediaUrl,
            frameProvider = { providerCalls++; fallbackFrame },
            hasFreshPausedFrame = true,
            onCapturedFrame = { frameHolder.stagePausedCurrentFrame(requestKey, it) },
        )
        val recovered = slot.captureForCollapseHandoff(albumKey)
        assertSame(fallbackFrame, recovered!!.frameBitmap)
        assertEquals(2, providerCalls)
    }
}
