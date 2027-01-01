package com.amplayer.navidrome.core.playback.artwork

import com.amplayer.navidrome.core.source.AnimatedArtworkSourceKind
import com.amplayer.navidrome.core.source.PluginAnimatedArtworkSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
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

    @Test
    fun `album to player same mediaUrl hot-swap preserves prepared media and awaits new surface first frame`() {
        val sharedUrl = "https://cdn.example.com/albums/sos/motion.mp4"
        var session = AnimatedArtworkPoolSessionState()

        // 1. Album Detail cold-acquires, binds surface, and renders first frame
        assertEquals(
            AnimatedArtworkAcquireMode.COLD_PREPARE,
            session.decideAcquireMode(AnimatedArtworkOwner.ALBUM, "srv:sos:album", sharedUrl, 1L, cacheOnly = false, playerNotIdle = false),
        )
        session = session.onAcquire(AnimatedArtworkOwner.ALBUM, "srv:sos:album", sharedUrl, 1L, cacheOnly = false)
        session = session.onSurfaceAttached(AnimatedArtworkOwner.ALBUM, valid = true)
        session = session.onFirstFrameRendered()
        assertEquals(1, session.activeDecoderCount)
        assertEquals(sharedUrl, session.preparedMediaUrl)
        assertTrue(session.canHotSwapPreparedMedia(sharedUrl, cacheOnly = false))

        // 2. Now Playing opens -> ALBUM pauses while prepared media remains warm; PLAYER surface attaches ahead of acquire
        session = session.onPause(AnimatedArtworkOwner.ALBUM)
        assertEquals(0, session.activeDecoderCount)
        assertEquals(sharedUrl, session.preparedMediaUrl)
        session = session.onSurfaceAttached(AnimatedArtworkOwner.PLAYER, valid = true)
        assertEquals(AnimatedArtworkOwner.ALBUM, session.boundSurfaceOwner)
        assertTrue(session.hasValidSurfaceFor(AnimatedArtworkOwner.ALBUM))
        assertTrue(session.hasValidSurfaceFor(AnimatedArtworkOwner.PLAYER))

        // 3. PLAYER acquires exact same mediaUrl -> chooses HOT_SWAP_PREPARED_MEDIA (no decoder rebuild)
        assertEquals(
            AnimatedArtworkAcquireMode.HOT_SWAP_PREPARED_MEDIA,
            session.decideAcquireMode(AnimatedArtworkOwner.PLAYER, "srv:sos:player", sharedUrl, 2L, cacheOnly = false, playerNotIdle = true),
        )
        session = session.onHotSwapOwner(AnimatedArtworkOwner.PLAYER, "srv:sos:player", sharedUrl, 2L)
        assertEquals(AnimatedArtworkOwner.PLAYER, session.activeOwner)
        assertEquals(AnimatedArtworkOwner.PLAYER, session.desiredPlayingOwner)
        assertEquals("srv:sos:player", session.requestKey)
        assertEquals(2L, session.generation)
        assertEquals(sharedUrl, session.preparedMediaUrl)
        assertEquals(AnimatedArtworkOwner.PLAYER, session.boundSurfaceOwner)
        assertTrue(session.hasValidSurface)
        assertFalse("Hot-swap must reset first-frame latch until destination surface renders", session.hasRenderedFrameForMedia)
        assertFalse(session.firstFrameReady)
        assertTrue(session.hasValidSurfaceFor(AnimatedArtworkOwner.ALBUM))

        // 4. ~1 VSync later destination surface emits onRenderedFirstFrame -> live with 1 decoder
        session = session.onFirstFrameRendered()
        assertTrue(session.firstFrameReady)
        assertEquals(1, session.activeDecoderCount)

        // 5. Hot-swap when destination surface is NOT yet attached clears bound surface and resumes once attached
        var deferredSurface = AnimatedArtworkPoolSessionState()
            .onAcquire(AnimatedArtworkOwner.ALBUM, "srv:sos:album", sharedUrl, 1L)
            .onSurfaceAttached(AnimatedArtworkOwner.ALBUM, valid = true)
            .onFirstFrameRendered()
            .onHotSwapOwner(AnimatedArtworkOwner.PLAYER, "srv:sos:player", sharedUrl, 2L)
        assertEquals(AnimatedArtworkOwner.NONE, deferredSurface.boundSurfaceOwner)
        assertFalse(deferredSurface.hasValidSurface)
        assertEquals(0, deferredSurface.activeDecoderCount)
        deferredSurface = deferredSurface.onSurfaceAttached(AnimatedArtworkOwner.PLAYER, valid = true)
        assertTrue(deferredSurface.shouldResumeOnSurfaceAttach(AnimatedArtworkOwner.PLAYER))
        deferredSurface = deferredSurface.onFirstFrameRendered()
        assertEquals(1, deferredSurface.activeDecoderCount)
        assertTrue(deferredSurface.firstFrameReady)
    }

    @Test
    fun `player warm release drops activeDecoderCount to zero immediately and enables one-frame-later album hot-swap`() {
        val sharedUrl = "https://cdn.example.com/albums/sos/motion.mp4"
        var session = AnimatedArtworkPoolSessionState()
            .onAcquire(AnimatedArtworkOwner.ALBUM, "srv:sos:album", sharedUrl, 1L)
            .onSurfaceAttached(AnimatedArtworkOwner.ALBUM, valid = true)
            .onFirstFrameRendered()
            .onHotSwapOwner(AnimatedArtworkOwner.PLAYER, "srv:sos:player", sharedUrl, 2L)
            .onSurfaceAttached(AnimatedArtworkOwner.PLAYER, valid = true)
            .onFirstFrameRendered()
        assertEquals(1, session.activeDecoderCount)

        // 1. PLAYER releases while ALBUM surface is still valid underneath -> WARM_PAUSE (no stop/clearMediaItems)
        assertEquals(
            AnimatedArtworkReleaseMode.WARM_PAUSE,
            session.decideReleaseMode(
                owner = AnimatedArtworkOwner.PLAYER,
                playerNotIdle = true,
                hasPendingAlbumHandback = false,
                pendingMediaUrl = null,
                pendingCacheOnly = false,
                albumSurfaceValidNow = true,
            ),
        )
        session = session.onRelease(AnimatedArtworkOwner.PLAYER, clearStoredSurface = true, keepPreparedWarm = true)
        assertEquals(AnimatedArtworkOwner.NONE, session.activeOwner)
        assertEquals(AnimatedArtworkOwner.NONE, session.desiredPlayingOwner)
        assertFalse(session.isDecoding)
        assertFalse(session.hasValidSurface)
        assertEquals(0, session.activeDecoderCount)
        assertFalse(session.firstFrameReady)
        assertEquals(sharedUrl, session.preparedMediaUrl)
        assertTrue(session.hasValidSurfaceFor(AnimatedArtworkOwner.ALBUM))
        assertFalse(session.hasValidSurfaceFor(AnimatedArtworkOwner.PLAYER))
        assertTrue(session.canHotSwapPreparedMedia(sharedUrl, cacheOnly = false))

        // 2. Duplicate PLAYER release from DisposableEffect.onDispose is ignored and preserves warm state
        assertEquals(
            AnimatedArtworkReleaseMode.IGNORE_INACTIVE,
            session.decideReleaseMode(
                owner = AnimatedArtworkOwner.PLAYER,
                playerNotIdle = true,
                hasPendingAlbumHandback = false,
                pendingMediaUrl = null,
                pendingCacheOnly = false,
                albumSurfaceValidNow = true,
            ),
        )
        session = session.onRelease(AnimatedArtworkOwner.PLAYER, clearStoredSurface = true, keepPreparedWarm = false)
        assertEquals(sharedUrl, session.preparedMediaUrl)

        // 3. One frame later ALBUM re-acquires same mediaUrl -> HOT_SWAP_PREPARED_MEDIA binds preserved ALBUM surface
        assertEquals(
            AnimatedArtworkAcquireMode.HOT_SWAP_PREPARED_MEDIA,
            session.decideAcquireMode(AnimatedArtworkOwner.ALBUM, "srv:sos:album", sharedUrl, 3L, cacheOnly = false, playerNotIdle = true),
        )
        session = session.onHotSwapOwner(AnimatedArtworkOwner.ALBUM, "srv:sos:album", sharedUrl, 3L)
        assertEquals(AnimatedArtworkOwner.ALBUM, session.activeOwner)
        assertEquals(AnimatedArtworkOwner.ALBUM, session.boundSurfaceOwner)
        assertTrue(session.hasValidSurface)
        assertFalse(session.hasRenderedFrameForMedia)
        assertEquals(sharedUrl, session.preparedMediaUrl)
        session = session.onFirstFrameRendered()
        assertEquals(1, session.activeDecoderCount)
        assertTrue(session.firstFrameReady)
    }

    @Test
    fun `warm release 800ms cleanup clears prepared state when unclaimed and is a no-op once re-acquired`() {
        assertEquals(800L, AnimatedArtworkVideoPool.WARM_RELEASE_TIMEOUT_MS)
        assertEquals(5_000L, AnimatedArtworkVideoPoolPolicy.IDLE_DECODER_RELEASE_TIMEOUT_MS)
        val sharedUrl = "https://cdn.example.com/albums/sos/motion.mp4"
        var session = AnimatedArtworkPoolSessionState()
            .onAcquire(AnimatedArtworkOwner.ALBUM, "srv:sos:album", sharedUrl, 1L, cacheOnly = true)
            .onSurfaceAttached(AnimatedArtworkOwner.ALBUM, valid = true)
            .onHotSwapOwner(AnimatedArtworkOwner.PLAYER, "srv:sos:player", sharedUrl, 2L)
            .onSurfaceAttached(AnimatedArtworkOwner.PLAYER, valid = true)
            .onFirstFrameRendered()
            .onRelease(AnimatedArtworkOwner.PLAYER, clearStoredSurface = true, keepPreparedWarm = true)

        assertEquals(0, session.activeDecoderCount)
        assertTrue(session.canHotSwapPreparedMedia(sharedUrl, cacheOnly = true))

        // 800ms cleanup fires while unclaimed -> prepared media & cacheOnly are cleared
        val expired = session.onWarmReleaseExpired()
        assertEquals(null, expired.preparedMediaUrl)
        assertFalse(expired.preparedCacheOnly)
        assertFalse(expired.canHotSwapPreparedMedia(sharedUrl, cacheOnly = true))
        assertTrue(expired.hasValidSurfaceFor(AnimatedArtworkOwner.ALBUM))
        assertEquals(
            AnimatedArtworkAcquireMode.COLD_PREPARE,
            expired.decideAcquireMode(AnimatedArtworkOwner.ALBUM, "srv:sos:album", sharedUrl, 3L, cacheOnly = true, playerNotIdle = true),
        )

        // If ALBUM already re-acquired before the 800ms runnable executes, expiration is a no-op
        val reacquired = session.onHotSwapOwner(AnimatedArtworkOwner.ALBUM, "srv:sos:album", sharedUrl, 3L)
        assertEquals(sharedUrl, reacquired.onWarmReleaseExpired().preparedMediaUrl)

        // Non-warm release (e.g. no valid ALBUM surface underneath) immediately clears prepared state
        val fullReleased = AnimatedArtworkPoolSessionState()
            .onAcquire(AnimatedArtworkOwner.PLAYER, "srv:sos:player", sharedUrl, 1L, cacheOnly = true)
            .onSurfaceAttached(AnimatedArtworkOwner.PLAYER, valid = true)
            .onFirstFrameRendered()
            .onRelease(AnimatedArtworkOwner.PLAYER, clearStoredSurface = true, keepPreparedWarm = false)
        assertEquals(null, fullReleased.preparedMediaUrl)
        assertFalse(fullReleased.preparedCacheOnly)
        assertEquals(0, fullReleased.activeDecoderCount)
    }

    @Test
    fun `hot-swap forces cold rebuild when mediaUrl differs, hasError is true, or cacheOnly tightens`() {
        val urlA = "https://cdn.example.com/albums/a/motion.mp4"
        val urlB = "https://cdn.example.com/albums/b/motion.mp4"
        val preparedOnline = AnimatedArtworkPoolSessionState()
            .onAcquire(AnimatedArtworkOwner.ALBUM, "srv:a:album", urlA, 1L, cacheOnly = false)
            .onSurfaceAttached(AnimatedArtworkOwner.ALBUM, valid = true)
            .onFirstFrameRendered()

        // 1. Different mediaUrl -> rejected, forces COLD_PREPARE
        assertFalse(preparedOnline.canHotSwapPreparedMedia(urlB, cacheOnly = false))
        assertEquals(
            AnimatedArtworkAcquireMode.COLD_PREPARE,
            preparedOnline.decideAcquireMode(AnimatedArtworkOwner.PLAYER, "srv:b:player", urlB, 2L, cacheOnly = false, playerNotIdle = true),
        )

        // 2. Tightening cacheOnly (online -> cacheOnly) -> rejected so offline Wi-Fi-only policy never streams
        assertFalse(preparedOnline.canHotSwapPreparedMedia(urlA, cacheOnly = true))
        assertEquals(
            AnimatedArtworkAcquireMode.COLD_PREPARE,
            preparedOnline.decideAcquireMode(AnimatedArtworkOwner.PLAYER, "srv:a:player", urlA, 2L, cacheOnly = true, playerNotIdle = true),
        )

        // 3. Relaxing cacheOnly (cacheOnly -> online) -> permitted
        val preparedCached = AnimatedArtworkPoolSessionState()
            .onAcquire(AnimatedArtworkOwner.ALBUM, "srv:a:album", urlA, 1L, cacheOnly = true)
            .onSurfaceAttached(AnimatedArtworkOwner.ALBUM, valid = true)
            .onFirstFrameRendered()
        assertTrue(preparedCached.canHotSwapPreparedMedia(urlA, cacheOnly = true))
        assertTrue(preparedCached.canHotSwapPreparedMedia(urlA, cacheOnly = false))

        // 4. Error state clears preparedMediaUrl and blocks hot-swap & warm-release
        val errored = preparedOnline.onError()
        assertTrue(errored.hasError)
        assertEquals(null, errored.preparedMediaUrl)
        assertEquals(0, errored.activeDecoderCount)
        assertFalse(errored.canHotSwapPreparedMedia(urlA, cacheOnly = false))
        assertEquals(
            AnimatedArtworkAcquireMode.COLD_PREPARE,
            errored.decideAcquireMode(AnimatedArtworkOwner.PLAYER, "srv:a:player", urlA, 2L, cacheOnly = false, playerNotIdle = true),
        )

        // Even with defensive non-null preparedMediaUrl while hasError == true, hot-swap and warm-release stay blocked
        val erroredPlayerWithUrl = preparedOnline.copy(activeOwner = AnimatedArtworkOwner.PLAYER, hasError = true)
        assertFalse(erroredPlayerWithUrl.canHotSwapPreparedMedia(urlA, cacheOnly = false))
        assertEquals(
            AnimatedArtworkReleaseMode.FULL_STOP,
            erroredPlayerWithUrl.decideReleaseMode(
                owner = AnimatedArtworkOwner.PLAYER,
                playerNotIdle = true,
                hasPendingAlbumHandback = false,
                pendingMediaUrl = null,
                pendingCacheOnly = false,
                albumSurfaceValidNow = true,
            ),
        )
        val releasedAfterError = erroredPlayerWithUrl.onRelease(AnimatedArtworkOwner.PLAYER, keepPreparedWarm = true)
        assertEquals(null, releasedAfterError.preparedMediaUrl)
        assertFalse(releasedAfterError.preparedCacheOnly)
        val recovered = errored.onAcquire(AnimatedArtworkOwner.ALBUM, "srv:b:album", urlB, 3L, cacheOnly = false)
        assertFalse(recovered.hasError)
        assertEquals(urlB, recovered.preparedMediaUrl)
    }

    @Test
    fun `player release with pending album acquire uses warm handback for same url and full stop for different url`() {
        val urlA = "https://cdn.example.com/albums/a/motion.mp4"
        val urlB = "https://cdn.example.com/albums/b/motion.mp4"
        var session = AnimatedArtworkPoolSessionState()
            .onAcquire(AnimatedArtworkOwner.ALBUM, "srv:a:album", urlA, 1L)
            .onSurfaceAttached(AnimatedArtworkOwner.ALBUM, valid = true)
            .onHotSwapOwner(AnimatedArtworkOwner.PLAYER, "srv:a:player", urlA, 2L)
            .onSurfaceAttached(AnimatedArtworkOwner.PLAYER, valid = true)
            .onFirstFrameRendered()

        // Same mediaUrl queued on ALBUM -> WARM_HANDBACK preserves prepared media and hot-swaps directly
        session = session.onAcquire(AnimatedArtworkOwner.ALBUM, "srv:a:album", urlA, 3L)
        val pendingSame = session.pendingAlbumAcquire!!
        assertEquals(
            AnimatedArtworkReleaseMode.WARM_HANDBACK,
            session.decideReleaseMode(
                owner = AnimatedArtworkOwner.PLAYER,
                playerNotIdle = true,
                hasPendingAlbumHandback = true,
                pendingMediaUrl = pendingSame.mediaUrl,
                pendingCacheOnly = pendingSame.cacheOnly,
                albumSurfaceValidNow = true,
            ),
        )
        session = session.onRelease(AnimatedArtworkOwner.PLAYER, clearStoredSurface = true, keepPreparedWarm = true)
        assertEquals(0, session.activeDecoderCount)
        assertEquals(urlA, session.preparedMediaUrl)
        session = session.onHotSwapOwner(pendingSame.owner, pendingSame.requestKey, pendingSame.mediaUrl, pendingSame.generation)
        assertEquals(AnimatedArtworkOwner.ALBUM, session.activeOwner)
        assertEquals(AnimatedArtworkOwner.ALBUM, session.boundSurfaceOwner)
        assertEquals(null, session.pendingAlbumAcquire)
        session = session.onFirstFrameRendered()
        assertEquals(1, session.activeDecoderCount)

        // Different mediaUrl queued on ALBUM -> FULL_STOP clears prepared state for cold rebuild
        val diffSession = AnimatedArtworkPoolSessionState()
            .onAcquire(AnimatedArtworkOwner.PLAYER, "srv:b:player", urlB, 4L)
            .onSurfaceAttached(AnimatedArtworkOwner.PLAYER, valid = true)
            .onFirstFrameRendered()
            .onAcquire(AnimatedArtworkOwner.ALBUM, "srv:a:album", urlA, 5L)
        val pendingDiff = diffSession.pendingAlbumAcquire!!
        assertEquals(
            AnimatedArtworkReleaseMode.FULL_STOP,
            diffSession.decideReleaseMode(
                owner = AnimatedArtworkOwner.PLAYER,
                playerNotIdle = true,
                hasPendingAlbumHandback = true,
                pendingMediaUrl = pendingDiff.mediaUrl,
                pendingCacheOnly = pendingDiff.cacheOnly,
                albumSurfaceValidNow = true,
            ),
        )
    }

    @Test
    fun `shouldAllowDiagnosticsUpdate and bridge block occluded album pause from clobbering player or expanded static telemetry`() {
        // 1. Pure policy matrix
        assertFalse(
            "Occluded ALBUM pause must not overwrite PLAYER snapshot",
            AnimatedArtworkVideoPoolPolicy.shouldAllowDiagnosticsUpdate(
                currentOwner = AnimatedArtworkOwner.PLAYER,
                incomingOwner = AnimatedArtworkOwner.ALBUM,
                incomingPhase = AnimatedArtworkPlaybackPhase.PAUSED_FALLBACK,
                incomingActiveDecoders = 0,
                incomingPauseReason = AnimatedArtworkVideoPoolPolicy.REASON_NO_ASSET,
                nowPlayingExpanded = true,
            ),
        )
        assertFalse(
            "Occluded ALBUM pause must not overwrite cleared NONE snapshot while Now Playing is expanded",
            AnimatedArtworkVideoPoolPolicy.shouldAllowDiagnosticsUpdate(
                currentOwner = AnimatedArtworkOwner.NONE,
                incomingOwner = AnimatedArtworkOwner.ALBUM,
                incomingPhase = AnimatedArtworkPlaybackPhase.PAUSED_FALLBACK,
                incomingActiveDecoders = 0,
                incomingPauseReason = AnimatedArtworkVideoPoolPolicy.REASON_OCCLUDED_BY_NOW_PLAYING,
                nowPlayingExpanded = true,
            ),
        )
        assertTrue(
            "ALBUM already owning bridge MUST still be allowed to drop activeDecoders 1 -> 0 on preemption",
            AnimatedArtworkVideoPoolPolicy.shouldAllowDiagnosticsUpdate(
                currentOwner = AnimatedArtworkOwner.ALBUM,
                incomingOwner = AnimatedArtworkOwner.ALBUM,
                incomingPhase = AnimatedArtworkPlaybackPhase.PAUSED_FALLBACK,
                incomingActiveDecoders = 0,
                incomingPauseReason = AnimatedArtworkVideoPoolPolicy.REASON_OCCLUDED_BY_NOW_PLAYING,
                nowPlayingExpanded = true,
            ),
        )
        assertTrue(
            "ALBUM resuming live decode after collapse MUST be allowed",
            AnimatedArtworkVideoPoolPolicy.shouldAllowDiagnosticsUpdate(
                currentOwner = AnimatedArtworkOwner.NONE,
                incomingOwner = AnimatedArtworkOwner.ALBUM,
                incomingPhase = AnimatedArtworkPlaybackPhase.PLAYING,
                incomingActiveDecoders = 1,
                incomingPauseReason = null,
                nowPlayingExpanded = false,
            ),
        )

        // 2. End-to-end bridge scenario: paused PLAYER re-expand over animated Album Detail (D3.9 / S6)
        AnimatedArtworkDiagnosticsBridge.updateState(
            owner = AnimatedArtworkOwner.ALBUM,
            phase = AnimatedArtworkPlaybackPhase.PLAYING,
            activeDecoders = 1,
            firstFrameRendered = true,
            cacheHit = true,
            visualDynamicActive = true,
        )
        AnimatedArtworkDiagnosticsBridge.setNowPlayingExpanded(true)
        // setNowPlayingExpanded(true) pauses active ALBUM decoder (1 -> 0) cleanly
        AnimatedArtworkDiagnosticsBridge.updateState(
            owner = AnimatedArtworkOwner.ALBUM,
            phase = AnimatedArtworkPlaybackPhase.PAUSED_FALLBACK,
            activeDecoders = 0,
            firstFrameRendered = false,
            pauseReason = AnimatedArtworkVideoPoolPolicy.REASON_OCCLUDED_BY_NOW_PLAYING,
            eventName = "owner_paused",
        )
        assertEquals(0, AnimatedArtworkDiagnosticsBridge.snapshot().activeDecoders)

        // PLAYER immediately publishes paused visual hold
        AnimatedArtworkDiagnosticsBridge.updateState(
            owner = AnimatedArtworkOwner.PLAYER,
            phase = AnimatedArtworkPlaybackPhase.PAUSED_FALLBACK,
            activeDecoders = 0,
            firstFrameRendered = false,
            pauseReason = AnimatedArtworkVideoPoolPolicy.REASON_AUDIO_PAUSED,
            cacheHit = true,
            visualDynamicActive = true,
        )
        // Late/occluded ALBUM pauseOwner(ALBUM, no_asset) MUST NOT clobber PLAYER snapshot
        AnimatedArtworkDiagnosticsBridge.updateState(
            owner = AnimatedArtworkOwner.ALBUM,
            phase = AnimatedArtworkPlaybackPhase.PAUSED_FALLBACK,
            activeDecoders = 0,
            firstFrameRendered = false,
            pauseReason = AnimatedArtworkVideoPoolPolicy.REASON_NO_ASSET,
            eventName = "owner_paused",
        )
        val pausedSnap = AnimatedArtworkDiagnosticsBridge.snapshot()
        assertEquals(AnimatedArtworkOwner.PLAYER, pausedSnap.owner)
        assertEquals(AnimatedArtworkPlaybackPhase.PAUSED_FALLBACK, pausedSnap.phase)
        assertEquals(0, pausedSnap.activeDecoders)
        assertEquals(AnimatedArtworkVideoPoolPolicy.REASON_AUDIO_PAUSED, pausedSnap.lastPauseReason)
        assertTrue(pausedSnap.cacheHit)
        assertTrue(pausedSnap.visualDynamicActive)

        // 3. Static Now Playing expanded over animated Album Detail: NONE/IDLE cannot be overwritten by ALBUM
        AnimatedArtworkDiagnosticsBridge.updateState(
            owner = AnimatedArtworkOwner.NONE,
            phase = AnimatedArtworkPlaybackPhase.IDLE,
            activeDecoders = 0,
            firstFrameRendered = false,
            pauseReason = AnimatedArtworkVideoPoolPolicy.REASON_NO_ASSET,
            cacheHit = false,
            visualDynamicActive = false,
        )
        AnimatedArtworkDiagnosticsBridge.updateState(
            owner = AnimatedArtworkOwner.ALBUM,
            phase = AnimatedArtworkPlaybackPhase.PAUSED_FALLBACK,
            activeDecoders = 0,
            firstFrameRendered = false,
            pauseReason = AnimatedArtworkVideoPoolPolicy.REASON_OCCLUDED_BY_NOW_PLAYING,
            eventName = "owner_paused",
        )
        val staticSnap = AnimatedArtworkDiagnosticsBridge.snapshot()
        assertEquals(AnimatedArtworkOwner.NONE, staticSnap.owner)
        assertEquals(AnimatedArtworkPlaybackPhase.IDLE, staticSnap.phase)
        assertEquals(0, staticSnap.activeDecoders)
        assertFalse(staticSnap.visualDynamicActive)

        // 4. Collapse Now Playing -> ALBUM resumes decoding cleanly
        AnimatedArtworkDiagnosticsBridge.setNowPlayingExpanded(false)
        AnimatedArtworkDiagnosticsBridge.updateState(
            owner = AnimatedArtworkOwner.ALBUM,
            phase = AnimatedArtworkPlaybackPhase.PLAYING,
            activeDecoders = 1,
            firstFrameRendered = true,
            cacheHit = true,
            visualDynamicActive = true,
        )
        val resumedAlbumSnap = AnimatedArtworkDiagnosticsBridge.snapshot()
        assertEquals(AnimatedArtworkOwner.ALBUM, resumedAlbumSnap.owner)
        assertEquals(AnimatedArtworkPlaybackPhase.PLAYING, resumedAlbumSnap.phase)
        assertEquals(1, resumedAlbumSnap.activeDecoders)
    }

    @Test
    fun `background pause and idle no-owner timeout policies release decoder promptly`() {
        assertEquals(5_000L, AnimatedArtworkVideoPoolPolicy.IDLE_DECODER_RELEASE_TIMEOUT_MS)

        // Backgrounding / screen-off must immediately release MediaCodec rather than merely pausing
        assertTrue(
            AnimatedArtworkVideoPoolPolicy.shouldReleaseDecoderOnPause(
                AnimatedArtworkVideoPoolPolicy.REASON_BACKGROUND_OR_SCREEN_OFF,
            ),
        )
        assertFalse(
            AnimatedArtworkVideoPoolPolicy.shouldReleaseDecoderOnPause(
                AnimatedArtworkVideoPoolPolicy.REASON_AUDIO_PAUSED,
            ),
        )
        assertFalse(
            AnimatedArtworkVideoPoolPolicy.shouldReleaseDecoderOnPause(
                AnimatedArtworkVideoPoolPolicy.REASON_LYRICS_OR_QUEUE_ACTIVE,
            ),
        )
        assertFalse(
            AnimatedArtworkVideoPoolPolicy.shouldReleaseDecoderOnPause(
                AnimatedArtworkVideoPoolPolicy.REASON_OCCLUDED_BY_NOW_PLAYING,
            ),
        )
        assertFalse(AnimatedArtworkVideoPoolPolicy.shouldReleaseDecoderOnPause(null))

        // Idle timeout releases ExoPlayer strictly when no owner is active and no Album handback is queued
        assertTrue(
            AnimatedArtworkVideoPoolPolicy.shouldReleaseDecoderWhenIdle(
                activeOwner = AnimatedArtworkOwner.NONE,
                hasPendingAlbumHandback = false,
            ),
        )
        assertFalse(
            AnimatedArtworkVideoPoolPolicy.shouldReleaseDecoderWhenIdle(
                activeOwner = AnimatedArtworkOwner.NONE,
                hasPendingAlbumHandback = true,
            ),
        )
        assertFalse(
            AnimatedArtworkVideoPoolPolicy.shouldReleaseDecoderWhenIdle(
                activeOwner = AnimatedArtworkOwner.PLAYER,
                hasPendingAlbumHandback = false,
            ),
        )
        assertFalse(
            AnimatedArtworkVideoPoolPolicy.shouldReleaseDecoderWhenIdle(
                activeOwner = AnimatedArtworkOwner.ALBUM,
                hasPendingAlbumHandback = false,
            ),
        )
    }

    @Test
    fun `diagnostics bridge increments totalHandoffs on cold handoff, live_handoff, and cross-owner takeover without double counting`() {
        // 1. Cold HANDOFF edge increments totalHandoffs once
        AnimatedArtworkDiagnosticsBridge.updateState(
            owner = AnimatedArtworkOwner.ALBUM,
            phase = AnimatedArtworkPlaybackPhase.HANDOFF,
            activeDecoders = 1,
            firstFrameRendered = false,
        )
        assertEquals(1, AnimatedArtworkDiagnosticsBridge.snapshot().totalHandoffs)
        AnimatedArtworkDiagnosticsBridge.updateState(
            owner = AnimatedArtworkOwner.ALBUM,
            phase = AnimatedArtworkPlaybackPhase.PLAYING,
            activeDecoders = 1,
            firstFrameRendered = true,
            eventName = "first_frame_rendered",
        )
        assertEquals(1, AnimatedArtworkDiagnosticsBridge.snapshot().totalHandoffs)

        // 2. Live handoff (hot-swap ALBUM -> PLAYER) increments once even when followed by first_frame_rendered & UI PLAYING
        AnimatedArtworkDiagnosticsBridge.setNowPlayingExpanded(true)
        AnimatedArtworkDiagnosticsBridge.updateState(
            owner = AnimatedArtworkOwner.ALBUM,
            phase = AnimatedArtworkPlaybackPhase.PAUSED_FALLBACK,
            activeDecoders = 0,
            firstFrameRendered = false,
            pauseReason = AnimatedArtworkVideoPoolPolicy.REASON_OCCLUDED_BY_NOW_PLAYING,
            eventName = "owner_paused",
        )
        AnimatedArtworkDiagnosticsBridge.updateState(
            owner = AnimatedArtworkOwner.PLAYER,
            phase = AnimatedArtworkPlaybackPhase.HANDOFF,
            activeDecoders = 1,
            firstFrameRendered = false,
            eventName = "live_handoff",
        )
        assertEquals(2, AnimatedArtworkDiagnosticsBridge.snapshot().totalHandoffs)
        AnimatedArtworkDiagnosticsBridge.updateState(
            owner = AnimatedArtworkOwner.PLAYER,
            phase = AnimatedArtworkPlaybackPhase.PLAYING,
            activeDecoders = 1,
            firstFrameRendered = true,
            eventName = "first_frame_rendered",
        )
        AnimatedArtworkDiagnosticsBridge.updateState(
            owner = AnimatedArtworkOwner.PLAYER,
            phase = AnimatedArtworkPlaybackPhase.PLAYING,
            activeDecoders = 1,
            firstFrameRendered = true,
        )
        assertEquals(2, AnimatedArtworkDiagnosticsBridge.snapshot().totalHandoffs)

        // 3. Direct cross-owner takeover (PLAYER -> ALBUM straight to PLAYING) increments once
        AnimatedArtworkDiagnosticsBridge.setNowPlayingExpanded(false)
        AnimatedArtworkDiagnosticsBridge.updateState(
            owner = AnimatedArtworkOwner.ALBUM,
            phase = AnimatedArtworkPlaybackPhase.PLAYING,
            activeDecoders = 1,
            firstFrameRendered = true,
        )
        assertEquals(3, AnimatedArtworkDiagnosticsBridge.snapshot().totalHandoffs)

        // 4. Two-step cold cross-owner takeover (ALBUM PAUSED -> PLAYER LOADING owner_acquired -> PLAYER PLAYING) increments once
        AnimatedArtworkDiagnosticsBridge.setNowPlayingExpanded(true)
        AnimatedArtworkDiagnosticsBridge.updateState(
            owner = AnimatedArtworkOwner.ALBUM,
            phase = AnimatedArtworkPlaybackPhase.PAUSED_FALLBACK,
            activeDecoders = 0,
            firstFrameRendered = false,
            pauseReason = AnimatedArtworkVideoPoolPolicy.REASON_OCCLUDED_BY_NOW_PLAYING,
        )
        AnimatedArtworkDiagnosticsBridge.updateState(
            owner = AnimatedArtworkOwner.PLAYER,
            phase = AnimatedArtworkPlaybackPhase.LOADING,
            activeDecoders = 0,
            firstFrameRendered = false,
            eventName = "owner_acquired",
        )
        assertEquals(3, AnimatedArtworkDiagnosticsBridge.snapshot().totalHandoffs)
        AnimatedArtworkDiagnosticsBridge.updateState(
            owner = AnimatedArtworkOwner.PLAYER,
            phase = AnimatedArtworkPlaybackPhase.PLAYING,
            activeDecoders = 1,
            firstFrameRendered = true,
            eventName = "first_frame_rendered",
        )
        assertEquals(4, AnimatedArtworkDiagnosticsBridge.snapshot().totalHandoffs)

        // 5. Failed cross-owner takeover (LOADING -> ERROR) must NOT increment totalHandoffs
        AnimatedArtworkDiagnosticsBridge.setNowPlayingExpanded(false)
        AnimatedArtworkDiagnosticsBridge.updateState(
            owner = AnimatedArtworkOwner.ALBUM,
            phase = AnimatedArtworkPlaybackPhase.LOADING,
            activeDecoders = 0,
            firstFrameRendered = false,
            eventName = "owner_acquired",
        )
        AnimatedArtworkDiagnosticsBridge.updateState(
            owner = AnimatedArtworkOwner.ALBUM,
            phase = AnimatedArtworkPlaybackPhase.ERROR,
            activeDecoders = 0,
            firstFrameRendered = false,
            pauseReason = "ERROR_CODE_IO",
            eventName = "decode_error",
        )
        assertEquals(4, AnimatedArtworkDiagnosticsBridge.snapshot().totalHandoffs)
        val eventNames = AnimatedArtworkDiagnosticsBridge.snapshot().recentEvents.map { it.event }
        assertTrue(eventNames.contains("live_handoff"))
        assertTrue(eventNames.contains("owner_acquired"))
        assertTrue(eventNames.contains("first_frame_rendered"))
    }

    @Test
    fun `static player idle no_asset preserves album occluded_by_now_playing pause reason while expanded`() {
        AnimatedArtworkDiagnosticsBridge.updateState(
            owner = AnimatedArtworkOwner.ALBUM,
            phase = AnimatedArtworkPlaybackPhase.PLAYING,
            activeDecoders = 1,
            firstFrameRendered = true,
        )
        AnimatedArtworkDiagnosticsBridge.setNowPlayingExpanded(true)
        AnimatedArtworkDiagnosticsBridge.updateState(
            owner = AnimatedArtworkOwner.ALBUM,
            phase = AnimatedArtworkPlaybackPhase.PAUSED_FALLBACK,
            activeDecoders = 0,
            firstFrameRendered = false,
            pauseReason = AnimatedArtworkVideoPoolPolicy.REASON_OCCLUDED_BY_NOW_PLAYING,
            eventName = "owner_paused",
        )
        // Expanded static PLAYER publishes NONE/IDLE with no_asset -> must keep occluded_by_now_playing
        AnimatedArtworkDiagnosticsBridge.updateState(
            owner = AnimatedArtworkOwner.NONE,
            phase = AnimatedArtworkPlaybackPhase.IDLE,
            activeDecoders = 0,
            firstFrameRendered = false,
            pauseReason = AnimatedArtworkVideoPoolPolicy.REASON_NO_ASSET,
        )
        val occludedSnap = AnimatedArtworkDiagnosticsBridge.snapshot()
        assertEquals(AnimatedArtworkOwner.NONE, occludedSnap.owner)
        assertEquals(AnimatedArtworkPlaybackPhase.IDLE, occludedSnap.phase)
        assertEquals(AnimatedArtworkVideoPoolPolicy.REASON_OCCLUDED_BY_NOW_PLAYING, occludedSnap.lastPauseReason)

        // Without prior occluded_by_now_playing, no_asset is still recorded normally
        AnimatedArtworkDiagnosticsBridge.resetForTesting()
        AnimatedArtworkDiagnosticsBridge.setNowPlayingExpanded(true)
        AnimatedArtworkDiagnosticsBridge.updateState(
            owner = AnimatedArtworkOwner.NONE,
            phase = AnimatedArtworkPlaybackPhase.IDLE,
            activeDecoders = 0,
            firstFrameRendered = false,
            pauseReason = AnimatedArtworkVideoPoolPolicy.REASON_NO_ASSET,
        )
        assertEquals(AnimatedArtworkVideoPoolPolicy.REASON_NO_ASSET, AnimatedArtworkDiagnosticsBridge.snapshot().lastPauseReason)
    }

    @Test
    fun `restartFromBeginning arms awaitingPostSeekFrame on same surface and commits only when frame 0 renders`() {
        val url = "https://cdn.example.com/albums/lover/motion.mp4"
        // Default request keeps backward-compatible restartFromBeginning = false
        val defaultReq = AnimatedArtworkAcquireRequest(
            owner = AnimatedArtworkOwner.PLAYER,
            requestKey = "srv:lover:player",
            generation = 1L,
            mediaUrl = url,
            headers = emptyMap(),
            allowDiskCacheWrite = true,
            cacheOnly = false,
            mimeType = "video/mp4",
        )
        assertFalse(defaultReq.restartFromBeginning)
        assertTrue(defaultReq.copy(restartFromBeginning = true).restartFromBeginning)
        assertEquals(500L, AnimatedArtworkVideoPool.POST_SEEK_FRAME_POSITION_TOLERANCE_MS)

        // 1. Live playback on PLAYER surface, then paused for Lyrics/Queue
        var session = AnimatedArtworkPoolSessionState()
            .onAcquire(AnimatedArtworkOwner.PLAYER, "srv:lover:player", url, 1L)
            .onSurfaceAttached(AnimatedArtworkOwner.PLAYER, valid = true)
            .onVideoFrameCommitted()
        assertTrue(session.firstFrameReady)
        assertFalse(session.awaitingPostSeekFrame)
        assertEquals(1, session.activeDecoderCount)
        // Steady-state fast path: surface texture updates do nothing once committed
        assertFalse(
            session.shouldCommitSurfaceTextureFrame(
                owner = AnimatedArtworkOwner.PLAYER,
                isPlaying = true,
                currentPositionMs = 16L,
            ),
        )

        session = session.onPause(AnimatedArtworkOwner.PLAYER)
        assertEquals(0, session.activeDecoderCount)
        assertTrue(session.hasRenderedFrameForMedia)
        assertFalse(session.awaitingPostSeekFrame)

        // 2. Return from Lyrics/Queue -> Controls: re-acquire same prepared media with restartFromBeginning = true
        assertEquals(
            AnimatedArtworkAcquireMode.RESUME_SAME_OWNER_MEDIA,
            session.decideAcquireMode(AnimatedArtworkOwner.PLAYER, "srv:lover:player", url, 1L, cacheOnly = false, playerNotIdle = true),
        )
        session = session.onAcquire(
            owner = AnimatedArtworkOwner.PLAYER,
            requestKey = "srv:lover:player",
            mediaUrl = url,
            generation = 1L,
            cacheOnly = false,
            restartFromBeginning = true,
        )
        assertFalse("seekTo(0L) must clear hasRenderedFrameForMedia", session.hasRenderedFrameForMedia)
        assertTrue("seekTo(0L) must arm awaitingPostSeekFrame", session.awaitingPostSeekFrame)
        assertFalse("UI must hold firstFramePoster until post-seek frame 0 renders", session.firstFrameReady)

        // Even once ExoPlayer reports isPlaying = true, firstFrameReady MUST stay false while awaiting frame 0
        session = session.onIsPlayingChanged(true)
        assertEquals(1, session.activeDecoderCount)
        assertFalse(session.firstFrameReady)

        // 3. Stale pre-seek frames (>= 500ms) or non-playing / wrong-owner callbacks are rejected
        assertFalse(
            session.shouldCommitSurfaceTextureFrame(AnimatedArtworkOwner.PLAYER, isPlaying = true, currentPositionMs = 4500L),
        )
        assertFalse(
            session.shouldCommitSurfaceTextureFrame(AnimatedArtworkOwner.PLAYER, isPlaying = true, currentPositionMs = 500L),
        )
        assertFalse(
            session.shouldCommitSurfaceTextureFrame(AnimatedArtworkOwner.PLAYER, isPlaying = false, currentPositionMs = 0L),
        )
        assertFalse(
            session.shouldCommitSurfaceTextureFrame(AnimatedArtworkOwner.ALBUM, isPlaying = true, currentPositionMs = 0L),
        )

        // 4. Genuine frame 0 update (< 500ms while playing) commits and releases awaitingPostSeekFrame
        assertTrue(
            session.shouldCommitSurfaceTextureFrame(AnimatedArtworkOwner.PLAYER, isPlaying = true, currentPositionMs = 0L),
        )
        assertTrue(
            session.shouldCommitSurfaceTextureFrame(AnimatedArtworkOwner.PLAYER, isPlaying = true, currentPositionMs = 499L),
        )
        session = session.onVideoFrameCommitted()
        assertTrue(session.hasRenderedFrameForMedia)
        assertFalse(session.awaitingPostSeekFrame)
        assertTrue(session.firstFrameReady)
        assertEquals(1, session.activeDecoderCount)
        // Subsequent steady-state frames immediately short-circuit
        assertFalse(
            session.shouldCommitSurfaceTextureFrame(AnimatedArtworkOwner.PLAYER, isPlaying = true, currentPositionMs = 33L),
        )

        // 5. Explicit onRestartSeekRequested() also works directly on active playback and clears cleanly on pause/error/release
        val restarted = session.onRestartSeekRequested()
        assertTrue(restarted.awaitingPostSeekFrame)
        assertFalse(restarted.hasRenderedFrameForMedia)
        assertFalse(restarted.firstFrameReady)

        assertFalse(restarted.onPause(AnimatedArtworkOwner.PLAYER).awaitingPostSeekFrame)
        assertFalse(restarted.onError().awaitingPostSeekFrame)
        assertFalse(restarted.onRelease(AnimatedArtworkOwner.PLAYER).awaitingPostSeekFrame)

        // Safe no-ops on idle / errored state
        val idle = AnimatedArtworkPoolSessionState()
        assertEquals(idle, idle.onRestartSeekRequested())
        assertEquals(idle, idle.onVideoFrameCommitted())
        val errored = session.onError()
        assertEquals(errored, errored.onRestartSeekRequested())
        assertEquals(errored, errored.onVideoFrameCommitted())
    }

    @Test
    fun `resumeInPlace preserves paused frame on same surface and awaits live frame after surface unbind or hot-swap`() {
        val url = "https://cdn.example.com/albums/lover/motion.mp4"
        // 1. Drag-cancel / audio-resume on same bound surface (restartFromBeginning = false)
        var session = AnimatedArtworkPoolSessionState()
            .onAcquire(AnimatedArtworkOwner.PLAYER, "srv:lover:player", url, 1L)
            .onSurfaceAttached(AnimatedArtworkOwner.PLAYER, valid = true)
            .onVideoFrameCommitted()
            .onPause(AnimatedArtworkOwner.PLAYER)
        assertTrue(session.hasRenderedFrameForMedia)
        assertFalse(session.awaitingPostSeekFrame)

        session = session.onAcquire(
            owner = AnimatedArtworkOwner.PLAYER,
            requestKey = "srv:lover:player",
            mediaUrl = url,
            generation = 1L,
            cacheOnly = false,
            restartFromBeginning = false,
        )
        assertTrue("Same-surface resumeInPlace retains rendered frame", session.hasRenderedFrameForMedia)
        assertFalse(session.awaitingPostSeekFrame)
        session = session.onIsPlayingChanged(true)
        assertTrue(session.firstFrameReady)
        assertEquals(1, session.activeDecoderCount)

        // 2. Unbound / re-created surface on resumeInPlace waits for frame commit at any mid-video position
        val rebinding = session.onSurfaceFrameInvalidated()
        assertFalse(rebinding.hasRenderedFrameForMedia)
        assertFalse(rebinding.awaitingPostSeekFrame)
        assertFalse(rebinding.firstFrameReady)
        assertTrue(
            "In-place resume on a newly bound surface must accept mid-video timestamps >= 500ms",
            rebinding.shouldCommitSurfaceTextureFrame(
                owner = AnimatedArtworkOwner.PLAYER,
                isPlaying = true,
                currentPositionMs = 4500L,
            ),
        )
        val reboundLive = rebinding.onVideoFrameCommitted()
        assertTrue(reboundLive.firstFrameReady)
        assertEquals(1, reboundLive.activeDecoderCount)

        // 3. Cross-owner warm handback PLAYER -> ALBUM with restartFromBeginning = false (Scenario #8 occlusion lift)
        var warmHandback = session
            .onSurfaceAttached(AnimatedArtworkOwner.ALBUM, valid = true)
            .onAcquire(AnimatedArtworkOwner.ALBUM, "srv:lover:album", url, 2L, restartFromBeginning = false)
        assertEquals(false, warmHandback.pendingAlbumAcquire?.restartFromBeginning)
        warmHandback = warmHandback
            .onRelease(AnimatedArtworkOwner.PLAYER, clearStoredSurface = true, keepPreparedWarm = true)
            .onHotSwapOwner(AnimatedArtworkOwner.ALBUM, "srv:lover:album", url, 2L, restartFromBeginning = false)
        assertFalse(warmHandback.awaitingPostSeekFrame)
        assertFalse(warmHandback.hasRenderedFrameForMedia)
        assertFalse(warmHandback.firstFrameReady)
        assertTrue(
            warmHandback.shouldCommitSurfaceTextureFrame(
                owner = AnimatedArtworkOwner.ALBUM,
                isPlaying = true,
                currentPositionMs = 4500L,
            ),
        )
        warmHandback = warmHandback.onVideoFrameCommitted()
        assertTrue(warmHandback.firstFrameReady)
        assertEquals(1, warmHandback.activeDecoderCount)
    }

    @Test
    fun `transition scaling and dragging pause reasons keep warm decoder, enforce zero active decoders, and preserve bridge invariants`() {
        assertEquals("transition_scaling", AnimatedArtworkVideoPoolPolicy.REASON_TRANSITION_SCALING)
        assertEquals("transition_dragging", AnimatedArtworkVideoPoolPolicy.REASON_TRANSITION_DRAGGING)

        val transitionReasons = listOf(
            AnimatedArtworkVideoPoolPolicy.REASON_TRANSITION_SCALING,
            AnimatedArtworkVideoPoolPolicy.REASON_TRANSITION_DRAGGING,
        )
        for (reason in transitionReasons) {
            assertFalse(
                "Transition pause ($reason) must pause warm decoder rather than releasing MediaCodec",
                AnimatedArtworkVideoPoolPolicy.shouldReleaseDecoderOnPause(reason),
            )
            val reconciled = AnimatedArtworkVideoPoolPolicy.reconcilePublishedState(
                owner = AnimatedArtworkOwner.ALBUM,
                requestedPhase = AnimatedArtworkPlaybackPhase.PLAYING,
                isOwnerEligible = false,
                isDecoding = false,
                hasAttachedSurface = true,
                hasFirstFrame = true,
                hasError = false,
                hasAsset = true,
                pauseReason = reason,
            )
            assertEquals(AnimatedArtworkPlaybackPhase.PAUSED_FALLBACK, reconciled.phase)
            assertEquals(0, reconciled.activeDecoders)
            assertFalse(reconciled.firstFrameRendered)
            assertEquals(reason, reconciled.pauseReason)

            // Occluded ALBUM transition pause must never overwrite active PLAYER bridge snapshot
            assertFalse(
                AnimatedArtworkVideoPoolPolicy.shouldAllowDiagnosticsUpdate(
                    currentOwner = AnimatedArtworkOwner.PLAYER,
                    incomingOwner = AnimatedArtworkOwner.ALBUM,
                    incomingPhase = AnimatedArtworkPlaybackPhase.PAUSED_FALLBACK,
                    incomingActiveDecoders = 0,
                    incomingPauseReason = reason,
                    nowPlayingExpanded = true,
                ),
            )
        }
    }

    @Test
    fun `decoder state tracks currentPositionMs and C5 hot-swap restartFromBeginning preserves live_handoff and totalHandoffs invariants`() {
        // Default decoder state starts at 0ms for frame-0 WarmCache verification
        val initialDecoderState = AnimatedArtworkDecoderState()
        assertEquals(0L, initialDecoderState.currentPositionMs)
        val frameZeroCommitState = initialDecoderState.copy(
            owner = AnimatedArtworkOwner.PLAYER,
            requestKey = "srv:lover:player",
            requestGeneration = 2L,
            firstFrameRendered = true,
            isDecoding = true,
            hasAttachedSurface = true,
            currentPositionMs = 16L,
        )
        assertEquals(1, frameZeroCommitState.activeDecoderCount)
        assertEquals(16L, frameZeroCommitState.currentPositionMs)
        assertTrue(frameZeroCommitState.currentPositionMs < AnimatedArtworkVideoPool.POST_SEEK_FRAME_POSITION_TOLERANCE_MS)
        val midResumeState = frameZeroCommitState.copy(currentPositionMs = 4200L)
        assertEquals(4200L, midResumeState.currentPositionMs)

        // C5: ALBUM playing -> scaling pause -> PLAYER hot-swap with restartFromBeginning = true
        val sharedUrl = "https://cdn.example.com/albums/lover/motion.mp4"
        var session = AnimatedArtworkPoolSessionState()
            .onAcquire(AnimatedArtworkOwner.ALBUM, "srv:lover:album", sharedUrl, 1L)
            .onSurfaceAttached(AnimatedArtworkOwner.ALBUM, valid = true)
            .onVideoFrameCommitted()
            .onPause(AnimatedArtworkOwner.ALBUM)
            .onSurfaceAttached(AnimatedArtworkOwner.PLAYER, valid = true)

        AnimatedArtworkDiagnosticsBridge.updateState(
            owner = AnimatedArtworkOwner.ALBUM,
            phase = AnimatedArtworkPlaybackPhase.PAUSED_FALLBACK,
            activeDecoders = 0,
            firstFrameRendered = false,
            pauseReason = AnimatedArtworkVideoPoolPolicy.REASON_TRANSITION_SCALING,
            eventName = "owner_paused",
        )
        AnimatedArtworkDiagnosticsBridge.setNowPlayingExpanded(true)

        // PLAYER settles full-screen and hot-swaps prepared decoder with restartFromBeginning = true
        assertEquals(
            AnimatedArtworkAcquireMode.HOT_SWAP_PREPARED_MEDIA,
            session.decideAcquireMode(AnimatedArtworkOwner.PLAYER, "srv:lover:player", sharedUrl, 2L, cacheOnly = false, playerNotIdle = true),
        )
        session = session.onHotSwapOwner(
            owner = AnimatedArtworkOwner.PLAYER,
            requestKey = "srv:lover:player",
            mediaUrl = sharedUrl,
            generation = 2L,
            restartFromBeginning = true,
        )
        assertTrue(session.awaitingPostSeekFrame)
        assertFalse(session.firstFrameReady)
        assertEquals(AnimatedArtworkOwner.PLAYER, session.activeOwner)

        AnimatedArtworkDiagnosticsBridge.updateState(
            owner = AnimatedArtworkOwner.PLAYER,
            phase = AnimatedArtworkPlaybackPhase.HANDOFF,
            activeDecoders = 1,
            firstFrameRendered = false,
            eventName = "live_handoff",
        )
        assertEquals(1, AnimatedArtworkDiagnosticsBridge.snapshot().totalHandoffs)

        // Frame 0 commits -> PLAYING + first_frame_rendered without double-counting totalHandoffs
        assertTrue(
            session.shouldCommitSurfaceTextureFrame(AnimatedArtworkOwner.PLAYER, isPlaying = true, currentPositionMs = 16L),
        )
        session = session.onVideoFrameCommitted()
        assertTrue(session.firstFrameReady)
        assertFalse(session.awaitingPostSeekFrame)
        assertEquals(1, session.activeDecoderCount)

        AnimatedArtworkDiagnosticsBridge.updateState(
            owner = AnimatedArtworkOwner.PLAYER,
            phase = AnimatedArtworkPlaybackPhase.PLAYING,
            activeDecoders = 1,
            firstFrameRendered = true,
            eventName = "first_frame_rendered",
        )
        val snap = AnimatedArtworkDiagnosticsBridge.snapshot()
        assertEquals(AnimatedArtworkOwner.PLAYER, snap.owner)
        assertEquals(AnimatedArtworkPlaybackPhase.PLAYING, snap.phase)
        assertEquals(1, snap.activeDecoders)
        assertTrue(snap.firstFrameRendered)
        assertEquals(1, snap.totalHandoffs)
        val events = snap.recentEvents.map { it.event }
        assertTrue(events.contains("live_handoff"))
        assertTrue(events.contains("first_frame_rendered"))
    }

    @Test
    fun `Issue 3 shouldSkipRedundantSurfaceAttach stops 120Hz steady-state recomposition churn without blocking real attaches`() {
        var session = AnimatedArtworkPoolSessionState()
        session = session.onSurfaceAttached(AnimatedArtworkOwner.ALBUM, valid = true)
        session = session.onAcquire(AnimatedArtworkOwner.ALBUM, "k1", "https://cdn.example.com/a.mp4", 1L)
        session = session.onVideoFrameCommitted()
        session = session.onIsPlayingChanged(true)

        // Identical valid surface while already bound and playing -> skip completely (0 exo.play, 0 _state churn).
        assertTrue(
            shouldSkipRedundantSurfaceAttach(
                session = session, owner = AnimatedArtworkOwner.ALBUM,
                hasSameValidStoredSurface = true, hasSameBoundExoSurface = true, isPlayerCurrentlyPlaying = true,
            ),
        )
        // If ExoPlayer is not yet playing while owner desires playback -> MUST NOT skip so attach resumes playback.
        assertFalse(
            shouldSkipRedundantSurfaceAttach(
                session = session, owner = AnimatedArtworkOwner.ALBUM,
                hasSameValidStoredSurface = true, hasSameBoundExoSurface = true, isPlayerCurrentlyPlaying = false,
            ),
        )
        // New/different Surface or unbound Exo surface -> MUST NOT skip.
        assertFalse(
            shouldSkipRedundantSurfaceAttach(
                session = session, owner = AnimatedArtworkOwner.ALBUM,
                hasSameValidStoredSurface = false, hasSameBoundExoSurface = true, isPlayerCurrentlyPlaying = true,
            ),
        )
        assertFalse(
            shouldSkipRedundantSurfaceAttach(
                session = session, owner = AnimatedArtworkOwner.ALBUM,
                hasSameValidStoredSurface = true, hasSameBoundExoSurface = false, isPlayerCurrentlyPlaying = true,
            ),
        )
        // Inactive owner re-sending the exact same already-stored valid surface -> skip cleanly.
        session = session.onSurfaceAttached(AnimatedArtworkOwner.PLAYER, valid = true)
        assertTrue(
            shouldSkipRedundantSurfaceAttach(
                session = session, owner = AnimatedArtworkOwner.PLAYER,
                hasSameValidStoredSurface = true, hasSameBoundExoSurface = false, isPlayerCurrentlyPlaying = false,
            ),
        )
        // Paused active owner re-sending same bound surface (does not desire playback) -> skip cleanly.
        val paused = session.onPause(AnimatedArtworkOwner.ALBUM)
        assertTrue(
            shouldSkipRedundantSurfaceAttach(
                session = paused, owner = AnimatedArtworkOwner.ALBUM,
                hasSameValidStoredSurface = true, hasSameBoundExoSurface = true, isPlayerCurrentlyPlaying = false,
            ),
        )
    }

    @Test
    fun `Issue 3 decidePauseOwnerAction deduplicates identical pauses while preserving reason changes and background release`() {
        var session = AnimatedArtworkPoolSessionState()
        session = session.onSurfaceAttached(AnimatedArtworkOwner.ALBUM, valid = true)
        session = session.onAcquire(AnimatedArtworkOwner.ALBUM, "k1", "https://cdn.example.com/a.mp4", 1L)
        session = session.onVideoFrameCommitted()
        session = session.onIsPlayingChanged(true)

        // Actively decoding -> must pause and publish.
        assertEquals(
            PauseOwnerAction.PAUSE_AND_PUBLISH,
            decidePauseOwnerAction(session, AnimatedArtworkOwner.ALBUM, AnimatedArtworkVideoPoolPolicy.REASON_TRANSITION_DRAGGING, null),
        )

        val paused = session.onPause(AnimatedArtworkOwner.ALBUM)
        // Repeat pause with identical reason -> skip completely.
        assertEquals(
            PauseOwnerAction.SKIP_IDEMPOTENT,
            decidePauseOwnerAction(
                paused, AnimatedArtworkOwner.ALBUM,
                AnimatedArtworkVideoPoolPolicy.REASON_TRANSITION_DRAGGING,
                AnimatedArtworkVideoPoolPolicy.REASON_TRANSITION_DRAGGING,
            ),
        )
        // Pause reason transitions (e.g. dragging -> scaling / occluded) -> update diagnostics reason without redundant exo.pause().
        assertEquals(
            PauseOwnerAction.UPDATE_REASON_ONLY,
            decidePauseOwnerAction(
                paused, AnimatedArtworkOwner.ALBUM,
                AnimatedArtworkVideoPoolPolicy.REASON_TRANSITION_SCALING,
                AnimatedArtworkVideoPoolPolicy.REASON_TRANSITION_DRAGGING,
            ),
        )
        // Background/screen-off must NEVER be skipped so MediaCodec tears down immediately.
        assertEquals(
            PauseOwnerAction.PAUSE_AND_PUBLISH,
            decidePauseOwnerAction(
                paused, AnimatedArtworkOwner.ALBUM,
                AnimatedArtworkVideoPoolPolicy.REASON_BACKGROUND_OR_SCREEN_OFF,
                AnimatedArtworkVideoPoolPolicy.REASON_BACKGROUND_OR_SCREEN_OFF,
            ),
        )
    }

    @Test
    fun `WS5 recordHandoffEvent logs player_freeze_handoff and album_handoff_adopted without mutating decoder state`() {
        AnimatedArtworkDiagnosticsBridge.resetForTesting()
        AnimatedArtworkDiagnosticsBridge.setNowPlayingExpanded(true)
        AnimatedArtworkDiagnosticsBridge.updateState(
            owner = AnimatedArtworkOwner.PLAYER,
            phase = AnimatedArtworkPlaybackPhase.PLAYING,
            activeDecoders = 1,
            firstFrameRendered = true,
            eventName = "live_handoff",
            nowMs = 900L,
        )
        val before = AnimatedArtworkDiagnosticsBridge.snapshot()
        assertEquals(1, before.totalHandoffs)

        AnimatedArtworkDiagnosticsBridge.recordHandoffEvent(
            event = AnimatedArtworkDiagnosticsBridge.EVENT_PLAYER_FREEZE_HANDOFF,
            owner = AnimatedArtworkOwner.PLAYER,
            reason = "collapse_handoff",
            nowMs = 1_000L,
        )
        AnimatedArtworkDiagnosticsBridge.recordHandoffEvent(
            event = AnimatedArtworkDiagnosticsBridge.EVENT_ALBUM_HANDOFF_ADOPTED,
            owner = AnimatedArtworkOwner.ALBUM,
            reason = "https://private.example.com/secret/lover.mp4",
            nowMs = 1_005L,
        )
        AnimatedArtworkDiagnosticsBridge.recordHandoffEvent(
            event = "   ",
            owner = AnimatedArtworkOwner.ALBUM,
            reason = "ignored_blank",
            nowMs = 1_010L,
        )

        val after = AnimatedArtworkDiagnosticsBridge.snapshot()
        assertEquals(before.owner, after.owner)
        assertEquals(before.phase, after.phase)
        assertEquals(before.activeDecoders, after.activeDecoders)
        assertEquals(before.firstFrameRendered, after.firstFrameRendered)
        assertEquals(before.totalHandoffs, after.totalHandoffs)
        assertEquals(before.lastPauseReason, after.lastPauseReason)

        val freezeEv = after.recentEvents.firstOrNull { it.event == AnimatedArtworkDiagnosticsBridge.EVENT_PLAYER_FREEZE_HANDOFF }
        assertNotNull(freezeEv)
        assertEquals(AnimatedArtworkOwner.PLAYER.wireKey, freezeEv!!.owner)
        assertEquals("collapse_handoff", freezeEv.reason)
        assertEquals(1_000L, freezeEv.timestampMs)

        val adoptedEv = after.recentEvents.firstOrNull { it.event == AnimatedArtworkDiagnosticsBridge.EVENT_ALBUM_HANDOFF_ADOPTED }
        assertNotNull(adoptedEv)
        assertEquals(AnimatedArtworkOwner.ALBUM.wireKey, adoptedEv!!.owner)
        assertEquals("<redacted>", adoptedEv.reason)
        assertEquals(1_005L, adoptedEv.timestampMs)

        // Bounded ring buffer never exceeds 32 entries.
        for (i in 0 until 40) {
            AnimatedArtworkDiagnosticsBridge.recordHandoffEvent(
                event = AnimatedArtworkDiagnosticsBridge.EVENT_PLAYER_FREEZE_HANDOFF,
                owner = AnimatedArtworkOwner.PLAYER,
                reason = "burst_$i",
                nowMs = 2_000L + i,
            )
        }
        assertEquals(32, AnimatedArtworkDiagnosticsBridge.snapshot().recentEvents.size)
        AnimatedArtworkDiagnosticsBridge.resetForTesting()
    }
}
