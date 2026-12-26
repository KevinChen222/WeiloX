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

    @Test
    fun `session tracker and telemetry reconciliation prevent modal resume freeze and state desync`() {
        // 1. Open AlbumDetail -> attach surface -> first frame -> activeDecoderCount == 1
        var session = AnimatedArtworkPoolSessionState()
        session = session.onAcquire(AnimatedArtworkOwner.ALBUM, "local:1:album", "content://tree/doc", 1L)
        session = session.onSurfaceAttached(AnimatedArtworkOwner.ALBUM, valid = true)
        session = session.onFirstFrameRendered()
        assertEquals(1, session.activeDecoderCount)
        assertTrue(session.firstFrameReady)

        // 2. Open Settings overlay over AlbumDetail -> pauses cleanly (1 -> 0), preserves media readiness
        session = session.onPause(AnimatedArtworkOwner.ALBUM)
        assertEquals(0, session.activeDecoderCount)
        assertEquals(AnimatedArtworkOwner.NONE, session.desiredPlayingOwner)
        assertTrue(session.hasRenderedFrameForMedia)

        // 3. Theme switch transiently detaches & re-attaches surface while Settings is still open
        session = session.onSurfaceDetached(AnimatedArtworkOwner.ALBUM)
        assertEquals(0, session.activeDecoderCount)
        session = session.onSurfaceAttached(AnimatedArtworkOwner.ALBUM, valid = true)
        assertFalse("Must NOT resume while modal still pauses owner", session.shouldResumeOnSurfaceAttach(AnimatedArtworkOwner.ALBUM))
        assertEquals(0, session.activeDecoderCount)

        // 4. Dismiss Settings overlay -> re-acquires same prepared media -> resumes cleanly (0 -> 1)
        session = session.onAcquire(AnimatedArtworkOwner.ALBUM, "local:1:album", "content://tree/doc", 1L)
        assertTrue(session.shouldResumeOnSurfaceAttach(AnimatedArtworkOwner.ALBUM))
        session = session.onIsPlayingChanged(true)
        assertEquals(1, session.activeDecoderCount)
        assertTrue(session.firstFrameReady)

        // 5. Unexpected surface detach while playing -> drops immediately to 0 and resumes on re-attach
        session = session.onSurfaceDetached(AnimatedArtworkOwner.ALBUM)
        assertEquals(0, session.activeDecoderCount)
        session = session.onSurfaceAttached(AnimatedArtworkOwner.ALBUM, valid = true)
        assertTrue(session.shouldResumeOnSurfaceAttach(AnimatedArtworkOwner.ALBUM))
        session = session.onIsPlayingChanged(true)
        assertEquals(1, session.activeDecoderCount)

        // 6. Published telemetry can NEVER report PLAYING with activeDecoders == 0
        val desynced = AnimatedArtworkVideoPoolPolicy.reconcilePublishedState(
            owner = AnimatedArtworkOwner.ALBUM,
            requestedPhase = AnimatedArtworkPlaybackPhase.PLAYING,
            isOwnerEligible = true,
            isDecoding = false,
            hasAttachedSurface = false,
            hasFirstFrame = true,
            hasError = false,
            hasAsset = true,
            pauseReason = null,
        )
        assertEquals(0, desynced.activeDecoders)
        assertEquals(AnimatedArtworkPlaybackPhase.LOADING, desynced.phase)
        assertEquals(AnimatedArtworkVideoPoolPolicy.REASON_SURFACE_DETACHED, desynced.pauseReason)

        val live = AnimatedArtworkVideoPoolPolicy.reconcilePublishedState(
            owner = AnimatedArtworkOwner.ALBUM,
            requestedPhase = AnimatedArtworkPlaybackPhase.PLAYING,
            isOwnerEligible = true,
            isDecoding = true,
            hasAttachedSurface = true,
            hasFirstFrame = true,
            hasError = false,
            hasAsset = true,
            pauseReason = null,
        )
        assertEquals(1, live.activeDecoders)
        assertEquals(AnimatedArtworkPlaybackPhase.PLAYING, live.phase)
        assertEquals(null, live.pauseReason)
    }

    @Test
    fun `content saf local sidecar uri is treated as local and bypasses wifi-only and http disk cache`() {
        val safUri = "content://com.android.externalstorage.documents/tree/primary%3AMusic%2FWeiloXAnimTest/document/primary%3AMusic%2FWeiloXAnimTest%2FAlbumColor%2Fanimated_cover.mp4"
        assertFalse(AnimatedArtworkCachePolicy.isRemoteUrl(safUri))
        val safSpec = PluginAnimatedArtworkSpec(
            squareVideoUrl = safUri,
            mimeType = "video/mp4",
            cacheControl = "no-store",
            sourceKind = AnimatedArtworkSourceKind.LOCAL_SIDECAR,
        )
        assertFalse(AnimatedArtworkCachePolicy.shouldWriteToDiskCache(safSpec, safUri))
        assertTrue(
            AnimatedArtworkCachePolicy.isFetchAllowed(
                url = safUri,
                wifiOnlyEnabled = true,
                isWifiConnected = false,
                isDiskCached = false,
            ),
        )
    }

    @Test
    fun `player preemption preserves album surface and queues album acquire for deterministic handback`() {
        var session = AnimatedArtworkPoolSessionState()
        // 1. Album Detail acquires and renders first frame
        session = session.onAcquire(AnimatedArtworkOwner.ALBUM, "srv:alb:album", "https://cdn/alb.mp4", 1L)
        session = session.onSurfaceAttached(AnimatedArtworkOwner.ALBUM, valid = true)
        session = session.onFirstFrameRendered()
        assertEquals(1, session.activeDecoderCount)
        assertTrue(session.hasValidSurfaceFor(AnimatedArtworkOwner.ALBUM))

        // 2. Now Playing expands, preempts Album Detail, and attaches its own surface
        session = session.onPause(AnimatedArtworkOwner.ALBUM)
        session = session.onAcquire(AnimatedArtworkOwner.PLAYER, "srv:trk:player", "https://cdn/trk.mp4", 2L)
        session = session.onSurfaceAttached(AnimatedArtworkOwner.PLAYER, valid = true)
        session = session.onFirstFrameRendered()
        assertEquals(AnimatedArtworkOwner.PLAYER, session.activeOwner)
        assertEquals(1, session.activeDecoderCount)
        assertTrue("Album surface must remain remembered while PLAYER owns decoder", session.hasValidSurfaceFor(AnimatedArtworkOwner.ALBUM))

        // 3. Race: Album Detail re-acquires right before PLAYER disposes -> PLAYER stays exclusive, ALBUM is queued (not dropped!)
        session = session.onAcquire(AnimatedArtworkOwner.ALBUM, "srv:alb:album", "https://cdn/alb.mp4", 1L)
        assertEquals(AnimatedArtworkOwner.PLAYER, session.activeOwner)
        assertEquals(1, session.activeDecoderCount)
        val pending = session.pendingAlbumAcquire
        assertEquals(AnimatedArtworkOwner.ALBUM, pending?.owner)
        assertEquals("srv:alb:album", pending?.requestKey)

        // 4. PLAYER detaches and releases -> pending ALBUM handback survives release with ALBUM surface intact
        session = session.onSurfaceDetached(AnimatedArtworkOwner.PLAYER)
        session = session.onRelease(AnimatedArtworkOwner.PLAYER, clearStoredSurface = true)
        assertEquals(AnimatedArtworkOwner.NONE, session.activeOwner)
        assertEquals(pending, session.pendingAlbumAcquire)
        assertTrue(session.hasValidSurfaceFor(AnimatedArtworkOwner.ALBUM))

        // 5. Pool replays pending ALBUM acquire -> immediately binds preserved ALBUM surface without needing re-attach
        session = session.onAcquire(pending!!.owner, pending.requestKey, pending.mediaUrl, pending.generation)
        assertEquals(AnimatedArtworkOwner.ALBUM, session.activeOwner)
        assertEquals(AnimatedArtworkOwner.ALBUM, session.boundSurfaceOwner)
        assertTrue(session.hasValidSurface)
        assertEquals(null, session.pendingAlbumAcquire)
        session = session.onFirstFrameRendered()
        assertEquals(1, session.activeDecoderCount)
        assertTrue(session.firstFrameReady)

        // 6. If ALBUM pauses or releases while queued under PLAYER, pending handback is cleared cleanly
        session = session.onAcquire(AnimatedArtworkOwner.PLAYER, "srv:trk2:player", "https://cdn/trk2.mp4", 3L)
        session = session.onAcquire(AnimatedArtworkOwner.ALBUM, "srv:alb:album", "https://cdn/alb.mp4", 1L)
        assertTrue(session.pendingAlbumAcquire != null)
        session = session.onPause(AnimatedArtworkOwner.ALBUM)
        assertEquals(null, session.pendingAlbumAcquire)
    }

    @Test
    fun `reconcilePublishedState strictly publishes PAUSED_FALLBACK with zero active decoders during PLAYER visual hold`() {
        val reasons = listOf(
            AnimatedArtworkVideoPoolPolicy.REASON_AUDIO_PAUSED,
            AnimatedArtworkVideoPoolPolicy.REASON_LYRICS_OR_QUEUE_ACTIVE,
            AnimatedArtworkVideoPoolPolicy.REASON_BACKGROUND_OR_SCREEN_OFF,
        )
        for (reason in reasons) {
            // Even when UI holds visual phase PLAYING on a frozen frame, telemetry MUST report PAUSED_FALLBACK & 0 decoders
            val reconciled = AnimatedArtworkVideoPoolPolicy.reconcilePublishedState(
                owner = AnimatedArtworkOwner.PLAYER,
                requestedPhase = AnimatedArtworkPlaybackPhase.PLAYING,
                isOwnerEligible = false,
                isDecoding = false,
                hasAttachedSurface = true,
                hasFirstFrame = true,
                hasError = false,
                hasAsset = true,
                pauseReason = reason,
            )
            assertEquals(AnimatedArtworkOwner.PLAYER, reconciled.owner)
            assertEquals(AnimatedArtworkPlaybackPhase.PAUSED_FALLBACK, reconciled.phase)
            assertEquals(0, reconciled.activeDecoders)
            assertFalse(reconciled.firstFrameRendered)
            assertEquals(reason, reconciled.pauseReason)

            // Even if decoder flag is transiently still true during pause tear-down, !isOwnerEligible forces 0 decoders
            val transientDecode = AnimatedArtworkVideoPoolPolicy.reconcilePublishedState(
                owner = AnimatedArtworkOwner.PLAYER,
                requestedPhase = AnimatedArtworkPlaybackPhase.PLAYING,
                isOwnerEligible = false,
                isDecoding = true,
                hasAttachedSurface = true,
                hasFirstFrame = true,
                hasError = false,
                hasAsset = true,
                pauseReason = reason,
            )
            assertEquals(AnimatedArtworkPlaybackPhase.PAUSED_FALLBACK, transientDecode.phase)
            assertEquals(0, transientDecode.activeDecoders)
            assertFalse(transientDecode.firstFrameRendered)
            assertEquals(reason, transientDecode.pauseReason)
        }
    }

    @Test
    fun `diagnostics bridge tracks cacheHit and visualDynamicActive across live paused hold and idle reset`() {
        // 1. Live cached playback
        AnimatedArtworkDiagnosticsBridge.updateState(
            owner = AnimatedArtworkOwner.PLAYER,
            phase = AnimatedArtworkPlaybackPhase.PLAYING,
            activeDecoders = 1,
            firstFrameRendered = true,
            cacheHit = true,
            visualDynamicActive = true,
        )
        var snap = AnimatedArtworkDiagnosticsBridge.snapshot()
        assertTrue(snap.cacheHit)
        assertTrue(snap.visualDynamicActive)
        assertEquals(1, snap.activeDecoders)
        assertEquals(null, snap.lastPauseReason)

        // 2. Paused visual hold: activeDecoders = 0, PAUSED_FALLBACK + audio_paused, visualDynamicActive stays true
        AnimatedArtworkDiagnosticsBridge.updateState(
            owner = AnimatedArtworkOwner.PLAYER,
            phase = AnimatedArtworkPlaybackPhase.PAUSED_FALLBACK,
            activeDecoders = 0,
            firstFrameRendered = false,
            pauseReason = AnimatedArtworkVideoPoolPolicy.REASON_AUDIO_PAUSED,
            cacheHit = true,
            visualDynamicActive = true,
        )
        snap = AnimatedArtworkDiagnosticsBridge.snapshot()
        assertEquals(AnimatedArtworkPlaybackPhase.PAUSED_FALLBACK, snap.phase)
        assertEquals(0, snap.activeDecoders)
        assertEquals(AnimatedArtworkVideoPoolPolicy.REASON_AUDIO_PAUSED, snap.lastPauseReason)
        assertTrue(snap.cacheHit)
        assertTrue(snap.visualDynamicActive)

        // 3. Pool pause callback (omitting UI flags) preserves cacheHit & visualDynamicActive on PAUSED_FALLBACK
        AnimatedArtworkDiagnosticsBridge.updateState(
            owner = AnimatedArtworkOwner.PLAYER,
            phase = AnimatedArtworkPlaybackPhase.PAUSED_FALLBACK,
            activeDecoders = 0,
            firstFrameRendered = false,
            pauseReason = AnimatedArtworkVideoPoolPolicy.REASON_LYRICS_OR_QUEUE_ACTIVE,
            eventName = "owner_paused",
        )
        snap = AnimatedArtworkDiagnosticsBridge.snapshot()
        assertEquals(AnimatedArtworkVideoPoolPolicy.REASON_LYRICS_OR_QUEUE_ACTIVE, snap.lastPauseReason)
        assertTrue(snap.cacheHit)
        assertTrue(snap.visualDynamicActive)

        // 4. Transition to IDLE clears both cacheHit and visualDynamicActive
        AnimatedArtworkDiagnosticsBridge.updateState(
            owner = AnimatedArtworkOwner.NONE,
            phase = AnimatedArtworkPlaybackPhase.IDLE,
            activeDecoders = 0,
            firstFrameRendered = false,
        )
        snap = AnimatedArtworkDiagnosticsBridge.snapshot()
        assertFalse(snap.cacheHit)
        assertFalse(snap.visualDynamicActive)
    }
}
