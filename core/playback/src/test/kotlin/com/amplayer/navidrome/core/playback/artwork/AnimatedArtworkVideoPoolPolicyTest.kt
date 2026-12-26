package com.amplayer.navidrome.core.playback.artwork

import com.amplayer.navidrome.core.source.AnimatedArtworkSourceKind
import com.amplayer.navidrome.core.source.PluginAnimatedArtworkSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class AnimatedArtworkVideoPoolPolicyTest {

    @Before
    fun setUp() {
        AnimatedArtworkDiagnosticsBridge.resetForTesting()
    }

    @Test
    fun `now playing exclusively steals foreground ownership from album detail and never exceeds 1 decoder`() {
        val albumOnly = AnimatedArtworkVideoPoolPolicy.evaluate(
            AnimatedArtworkEligibilityInput(
                featureEnabled = true,
                reduceMotionEnabled = false,
                isAppForeground = true,
                albumDetailVisible = true,
                albumDetailHasAsset = true,
                nowPlayingExpanded = false,
            ),
        )
        assertEquals(AnimatedArtworkOwner.ALBUM, albumOnly.activeOwner)
        assertTrue(albumOnly.shouldDecode)
        assertEquals(1, albumOnly.activeDecoderCount)

        // Both AlbumDetail visible underneath and NowPlaying expanded on top -> PLAYER wins exclusively, max 1 decoder!
        val bothVisible = AnimatedArtworkVideoPoolPolicy.evaluate(
            AnimatedArtworkEligibilityInput(
                featureEnabled = true,
                reduceMotionEnabled = false,
                isAppForeground = true,
                albumDetailVisible = true,
                albumDetailHasAsset = true,
                nowPlayingExpanded = true,
                nowPlayingHasAsset = true,
                nowPlayingAudioPlaying = true,
            ),
        )
        assertEquals(AnimatedArtworkOwner.PLAYER, bothVisible.activeOwner)
        assertTrue(bothVisible.shouldDecode)
        assertEquals(1, bothVisible.activeDecoderCount)
        assertTrue(bothVisible.activeDecoderCount <= AnimatedArtworkVideoPoolPolicy.MAX_ACTIVE_DECODERS)

        // Even if NowPlaying has NO animated asset, occluded AlbumDetail underneath MUST NOT decode!
        val playerStaticOverAnimatedAlbum = AnimatedArtworkVideoPoolPolicy.evaluate(
            AnimatedArtworkEligibilityInput(
                featureEnabled = true,
                reduceMotionEnabled = false,
                isAppForeground = true,
                albumDetailVisible = true,
                albumDetailHasAsset = true,
                nowPlayingExpanded = true,
                nowPlayingHasAsset = false,
                nowPlayingAudioPlaying = true,
            ),
        )
        assertEquals(AnimatedArtworkOwner.NONE, playerStaticOverAnimatedAlbum.activeOwner)
        assertFalse(playerStaticOverAnimatedAlbum.shouldDecode)
        assertEquals(0, playerStaticOverAnimatedAlbum.activeDecoderCount)
    }

    @Test
    fun `all power accessibility and subview gates immediately stop decoder with zero active decoders`() {
        val basePlaying = AnimatedArtworkEligibilityInput(
            featureEnabled = true,
            reduceMotionEnabled = false,
            isAppForeground = true,
            isScreenInteractive = true,
            wifiOnlyEnabled = true,
            isWifiConnected = true,
            nowPlayingExpanded = true,
            nowPlayingHasAsset = true,
            nowPlayingIsRemoteAsset = true,
            nowPlayingAudioPlaying = true,
            nowPlayingSubViewBlocking = false,
        )
        assertEquals(1, AnimatedArtworkVideoPoolPolicy.evaluate(basePlaying).activeDecoderCount)

        // 1. Setting disabled
        val disabled = AnimatedArtworkVideoPoolPolicy.evaluate(basePlaying.copy(featureEnabled = false))
        assertFalse(disabled.shouldDecode)
        assertEquals(0, disabled.activeDecoderCount)
        assertEquals(AnimatedArtworkVideoPoolPolicy.REASON_SETTING_DISABLED, disabled.pauseReason)

        // 2. System Reduce Motion enabled
        val reduceMotion = AnimatedArtworkVideoPoolPolicy.evaluate(basePlaying.copy(reduceMotionEnabled = true))
        assertFalse(reduceMotion.shouldDecode)
        assertEquals(0, reduceMotion.activeDecoderCount)
        assertEquals(AnimatedArtworkVideoPoolPolicy.REASON_REDUCE_MOTION, reduceMotion.pauseReason)

        // 3. Audio paused on Now Playing
        val paused = AnimatedArtworkVideoPoolPolicy.evaluate(basePlaying.copy(nowPlayingAudioPlaying = false))
        assertFalse(paused.shouldDecode)
        assertEquals(0, paused.activeDecoderCount)
        assertEquals(AnimatedArtworkVideoPoolPolicy.REASON_AUDIO_PAUSED, paused.pauseReason)

        // 4. Lyrics or Queue view active
        val lyricsOrQueue = AnimatedArtworkVideoPoolPolicy.evaluate(basePlaying.copy(nowPlayingSubViewBlocking = true))
        assertFalse(lyricsOrQueue.shouldDecode)
        assertEquals(0, lyricsOrQueue.activeDecoderCount)
        assertEquals(AnimatedArtworkVideoPoolPolicy.REASON_LYRICS_OR_QUEUE_ACTIVE, lyricsOrQueue.pauseReason)

        // 5. Now Playing collapsed (and no AlbumDetail visible)
        val collapsed = AnimatedArtworkVideoPoolPolicy.evaluate(basePlaying.copy(nowPlayingExpanded = false))
        assertFalse(collapsed.shouldDecode)
        assertEquals(0, collapsed.activeDecoderCount)
        assertEquals(AnimatedArtworkVideoPoolPolicy.REASON_NO_VISIBLE_OWNER, collapsed.pauseReason)

        // 6. App in background / ON_STOP
        val backgrounded = AnimatedArtworkVideoPoolPolicy.evaluate(basePlaying.copy(isAppForeground = false))
        assertFalse(backgrounded.shouldDecode)
        assertEquals(0, backgrounded.activeDecoderCount)
        assertEquals(AnimatedArtworkVideoPoolPolicy.REASON_BACKGROUND_OR_SCREEN_OFF, backgrounded.pauseReason)

        // 7. Screen off
        val screenOff = AnimatedArtworkVideoPoolPolicy.evaluate(basePlaying.copy(isScreenInteractive = false))
        assertFalse(screenOff.shouldDecode)
        assertEquals(0, screenOff.activeDecoderCount)
        assertEquals(AnimatedArtworkVideoPoolPolicy.REASON_BACKGROUND_OR_SCREEN_OFF, screenOff.pauseReason)

        // 8. Cellular blocked by Wi-Fi-only policy when remote asset is not disk-cached
        val cellularBlocked = AnimatedArtworkVideoPoolPolicy.evaluate(basePlaying.copy(isWifiConnected = false, nowPlayingIsDiskCached = false))
        assertFalse(cellularBlocked.shouldDecode)
        assertEquals(0, cellularBlocked.activeDecoderCount)
        assertEquals(AnimatedArtworkVideoPoolPolicy.REASON_WIFI_ONLY_BLOCKED, cellularBlocked.pauseReason)

        // 9. Already disk-cached remote asset STILL decodes offline/on cellular!
        val cellularCached = AnimatedArtworkVideoPoolPolicy.evaluate(basePlaying.copy(isWifiConnected = false, nowPlayingIsDiskCached = true))
        assertTrue(cellularCached.shouldDecode)
        assertEquals(1, cellularCached.activeDecoderCount)

        // 10. Local sidecar STILL decodes offline/on cellular!
        val localOffline = AnimatedArtworkVideoPoolPolicy.evaluate(basePlaying.copy(isWifiConnected = false, nowPlayingIsRemoteAsset = false))
        assertTrue(localOffline.shouldDecode)
        assertEquals(1, localOffline.activeDecoderCount)
    }

    @Test
    fun `disk cache policy isolates directory honors no-store and permits offline local sidecars`() {
        assertEquals("animated_artwork_cache", AnimatedArtworkCachePolicy.CACHE_DIR_NAME)
        assertNotEquals("audio_stream_cache", AnimatedArtworkCachePolicy.CACHE_DIR_NAME)
        assertNotEquals("offline_downloads", AnimatedArtworkCachePolicy.CACHE_DIR_NAME)

        val remoteAllow = PluginAnimatedArtworkSpec(
            squareVideoUrl = "https://cdn.example.com/art/cover.mp4",
            cacheControl = "allow",
            sourceKind = AnimatedArtworkSourceKind.NATIVE_SERVER,
        )
        val remoteNoStore = remoteAllow.copy(cacheControl = "no-store")
        val remoteHls = remoteAllow.copy(squareVideoUrl = "https://cdn.example.com/art/master.m3u8")
        val localSidecar = PluginAnimatedArtworkSpec(
            squareVideoUrl = "file:///storage/emulated/0/Music/Album/animated_cover.mp4",
            sourceKind = AnimatedArtworkSourceKind.LOCAL_SIDECAR,
        )

        assertTrue(AnimatedArtworkCachePolicy.shouldWriteToDiskCache(remoteAllow, remoteAllow.squareVideoUrl))
        assertFalse(AnimatedArtworkCachePolicy.shouldWriteToDiskCache(remoteNoStore, remoteNoStore.squareVideoUrl))
        assertFalse(AnimatedArtworkCachePolicy.shouldWriteToDiskCache(remoteHls, remoteHls.squareVideoUrl))
        assertFalse(AnimatedArtworkCachePolicy.shouldWriteToDiskCache(localSidecar, localSidecar.squareVideoUrl))

        assertTrue(AnimatedArtworkCachePolicy.isFetchAllowed(localSidecar.squareVideoUrl, wifiOnlyEnabled = true, isWifiConnected = false, isDiskCached = false))
        assertFalse(AnimatedArtworkCachePolicy.isFetchAllowed(remoteAllow.squareVideoUrl, wifiOnlyEnabled = true, isWifiConnected = false, isDiskCached = false))
        assertTrue(AnimatedArtworkCachePolicy.isFetchAllowed(remoteAllow.squareVideoUrl, wifiOnlyEnabled = true, isWifiConnected = false, isDiskCached = true))
    }

    @Test
    fun `diagnostics bridge clamps decoder count to 0-1 and redacts raw urls and file paths`() {
        AnimatedArtworkDiagnosticsBridge.updateState(
            owner = AnimatedArtworkOwner.PLAYER,
            phase = AnimatedArtworkPlaybackPhase.ERROR,
            activeDecoders = 5,
            firstFrameRendered = false,
            pauseReason = "Failed fetching https://secret.example.com/cover.mp4?token=abc at /data/user/0/foo",
            eventName = "decode_error",
            nowMs = 12345L,
        )
        val snap = AnimatedArtworkDiagnosticsBridge.snapshot()
        assertEquals(AnimatedArtworkOwner.PLAYER, snap.owner)
        assertEquals(AnimatedArtworkPlaybackPhase.ERROR, snap.phase)
        assertEquals(1, snap.activeDecoders)
        assertFalse(snap.lastPauseReason.orEmpty().contains("secret.example.com"))
        assertFalse(snap.lastPauseReason.orEmpty().contains("/data/user/0"))
        assertEquals(1, snap.totalErrors)
    }
}
