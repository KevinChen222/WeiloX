package com.amplayer.navidrome.core.playback.dsp

import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import com.amplayer.navidrome.core.common.diagnostics.DiagnosticsGate
import com.amplayer.navidrome.core.model.DsdDeliveryMode
import com.amplayer.navidrome.core.model.MixerNegotiationStatus
import com.amplayer.navidrome.core.model.UsbExclusiveConnectionState
import com.amplayer.navidrome.core.playback.PlaybackSessionForwardingPlayer
import com.amplayer.navidrome.core.playback.PlaybackSettings
import com.amplayer.navidrome.core.playback.diagnostics.PlaybackDiagnosticsBridge
import com.amplayer.navidrome.core.playback.usb.UsbExclusiveOutputBridge
import com.amplayer.navidrome.core.playback.usb.UsbExclusiveStreamTelemetry
import com.amplayer.navidrome.core.playback.usb.UsbNegotiatedRouteKind
import com.amplayer.navidrome.core.source.SourceCapabilities
import java.lang.reflect.Proxy
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
@UnstableApi
class PlayPauseFadeControllerTest {

    @After
    fun tearDown() {
        DiagnosticsGate.reset()
        PlaybackDiagnosticsBridge.reset()
        UsbExclusiveOutputBridge.clearActiveStream()
    }

    @Test
    fun symmetricQuadraticCurveHasZeroInitialSlopeAndC1ContinuousReversalScaling() {
        assertEquals(12L, PlayPauseFadeMath.FRAME_STEP_MS)

        // Endpoints and symmetric concave-up u^2 midpoints
        assertEquals(0f, PlayPauseFadeMath.fadeInGain(0f, 0f), 1e-6f)
        assertEquals(0.25f, PlayPauseFadeMath.fadeInGain(0f, 0.5f), 1e-6f)
        assertEquals(1f, PlayPauseFadeMath.fadeInGain(0f, 1f), 1e-6f)

        assertEquals(1f, PlayPauseFadeMath.fadeOutGain(1f, 0f), 1e-6f)
        assertEquals(0.25f, PlayPauseFadeMath.fadeOutGain(1f, 0.5f), 1e-6f)
        assertEquals(0f, PlayPauseFadeMath.fadeOutGain(1f, 1f), 1e-6f)

        // Zero initial slope at fade-in start eliminates step/pop at t = 0
        val initialSlope = (PlayPauseFadeMath.fadeInGain(0f, 0.01f) - PlayPauseFadeMath.fadeInGain(0f, 0f)) / 0.01f
        assertTrue("Expected near-zero initial fade-in slope, got $initialSlope", initialSlope < 0.02f)

        // C1 reversal duration scaling via u0 = sqrt(startGain)
        assertEquals(250, PlayPauseFadeMath.fadeInDurationMs(500, 0.25f))
        assertEquals(250, PlayPauseFadeMath.fadeOutDurationMs(500, 0.25f))
        assertEquals(400, PlayPauseFadeMath.fadeInDurationMs(500, 0.04f))
        assertEquals(100, PlayPauseFadeMath.fadeOutDurationMs(500, 0.04f))

        // Mid-point continuity when starting from live gain 0.25 (u0 = 0.5)
        assertEquals(0.25f, PlayPauseFadeMath.fadeInGain(0.25f, 0f), 1e-6f)
        assertEquals(0.5625f, PlayPauseFadeMath.fadeInGain(0.25f, 0.5f), 1e-6f) // (0.5 + 0.25)^2
        assertEquals(0.25f, PlayPauseFadeMath.fadeOutGain(0.25f, 0f), 1e-6f)
        assertEquals(0.0625f, PlayPauseFadeMath.fadeOutGain(0.25f, 0.5f), 1e-6f) // (0.5 * 0.5)^2
    }

    @Test
    fun playAndPauseFadeAcrossMinDefaultAndMaxDurationsWithPausedSilent() = runTest {
        for (durationMs in listOf(50, 500, 1_000)) {
            val player = FakeFadePlayer(initialState = Player.STATE_READY, initialPlaying = false)
            val settings = PlaybackSettings(playPauseFadeEnabled = true, playPauseFadeDurationMs = durationMs)
            val compositor = PlayerGainCompositor()
            val controller = PlayPauseFadeController(
                scope = backgroundScope,
                elapsedRealtimeMsProvider = { testScheduler.currentTime },
                settingsProvider = { settings },
                applyPlayPauseGain = { p, g -> compositor.setPlayPauseFadeGain(p, g) },
            )

            // Play fade-in: enters AWAITING_AUDIO_START holding 0f until audio starts advancing
            controller.requestPlay(player.proxy) { player.play() }
            assertEquals(PlayPauseFadePhase.AWAITING_AUDIO_START, controller.currentPhase)
            assertEquals(0f, player.volume, 1e-5f)

            controller.onAudioPositionAdvancing()
            testScheduler.runCurrent()
            assertEquals(PlayPauseFadePhase.FADING_IN, controller.currentPhase)
            assertEquals(0f, player.volume, 1e-5f)

            val halfMs = (durationMs / 2L).coerceAtLeast(12L)
            testScheduler.advanceTimeBy(halfMs)
            testScheduler.runCurrent()
            if (halfMs < durationMs) {
                assertTrue(
                    "Expected mid-fade-in u^2 gain in (0.05, 0.6) for ${durationMs}ms, got ${player.volume}",
                    player.volume in 0.05f..0.6f,
                )
            }

            testScheduler.advanceTimeBy(durationMs.toLong())
            testScheduler.runCurrent()
            assertEquals(PlayPauseFadePhase.IDLE, controller.currentPhase)
            assertEquals(1f, player.volume, 1e-5f)
            assertTrue(player.isPlaying)

            // Pause fade-out: UI intent flips immediately, ramps 1f -> 0f, pauses, and holds PAUSED_SILENT at 0f
            val pausesBefore = player.pauseCalls
            controller.requestPause(player.proxy)
            assertEquals(PlayPauseFadePhase.FADING_OUT, controller.currentPhase)
            assertEquals(false, controller.effectiveIsPlayingIntent)
            assertFalse("UI must immediately report paused intent on tap", controller.isEffectivelyPlaying(player.proxy))
            assertEquals("ExoPlayer stays active during fade-out", pausesBefore, player.pauseCalls)

            testScheduler.advanceTimeBy(halfMs)
            testScheduler.runCurrent()
            if (halfMs < durationMs) {
                assertTrue("Expected mid-fade-out gain in (0.01, 0.9) for ${durationMs}ms, got ${player.volume}", player.volume in 0.01f..0.9f)
                assertEquals(pausesBefore, player.pauseCalls)
            }

            testScheduler.advanceTimeBy(durationMs.toLong())
            testScheduler.runCurrent()
            assertEquals(PlayPauseFadePhase.PAUSED_SILENT, controller.currentPhase)
            assertEquals(pausesBefore + 1, player.pauseCalls)
            assertFalse(player.isPlaying)
            assertEquals("PAUSED_SILENT must hold 0f after pause to avoid AudioFlinger race", 0f, player.volume, 1e-5f)
            assertEquals("Volume must hit 0f before pause", 0f, player.volumeAtLastPause, 1e-5f)

            // Resume from PAUSED_SILENT seamlessly starts at 0f with zero 1.0 -> 0.0 pop
            player.volumeHistory.clear()
            controller.requestPlay(player.proxy) { player.play() }
            assertEquals(PlayPauseFadePhase.AWAITING_AUDIO_START, controller.currentPhase)
            assertTrue("Resuming from PAUSED_SILENT must never spike volume to 1f", player.volumeHistory.all { it <= 1e-5f })
            controller.onAudioPositionAdvancing()
            testScheduler.advanceTimeBy(durationMs.toLong() + 20L)
            testScheduler.runCurrent()
            assertEquals(PlayPauseFadePhase.IDLE, controller.currentPhase)
            assertEquals(1f, player.volume, 1e-5f)
        }
    }

    @Test
    fun awaitingAudioStartHoldsZeroUntilBarrierAndAdvancingSignalAndIgnoresSyncReentry() = runTest {
        val barrier = CompletableDeferred<Unit>()
        val player = FakeFadePlayer(initialState = Player.STATE_READY, initialPlaying = false)
        val compositor = PlayerGainCompositor()
        lateinit var controller: PlayPauseFadeController
        controller = PlayPauseFadeController(
            scope = backgroundScope,
            elapsedRealtimeMsProvider = { testScheduler.currentTime },
            settingsProvider = { PlaybackSettings(playPauseFadeEnabled = true, playPauseFadeDurationMs = 500) },
            applyPlayPauseGain = { p, g -> compositor.setPlayPauseFadeGain(p, g) },
            playbackLooperBarrier = { barrier.await() },
        )

        var reentryFired = false
        controller.requestPlay(player.proxy) {
            player.play()
            // Simulate ExoPlayer synchronously firing callbacks before play() returns
            reentryFired = true
            controller.onPlayWhenReadyChanged(player.proxy, true, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            controller.onIsPlayingChanged(player.proxy, true)
        }
        assertTrue(reentryFired)
        assertEquals(PlayPauseFadePhase.AWAITING_AUDIO_START, controller.currentPhase)
        assertEquals(0f, player.volume, 1e-5f)

        // Hold 50ms while barrier is still pending -> gain MUST remain 0f
        testScheduler.advanceTimeBy(50L)
        testScheduler.runCurrent()
        assertEquals(PlayPauseFadePhase.AWAITING_AUDIO_START, controller.currentPhase)
        assertEquals(0f, player.volume, 1e-5f)

        // Barrier completes, but AudioTrack has not yet signaled onAudioPositionAdvancing -> still 0f
        barrier.complete(Unit)
        testScheduler.advanceTimeBy(30L)
        testScheduler.runCurrent()
        assertEquals(PlayPauseFadePhase.AWAITING_AUDIO_START, controller.currentPhase)
        assertEquals(0f, player.volume, 1e-5f)

        // AudioTrack now advances at t = 80ms -> FADING_IN starts at elapsedMs = 0 with full 500ms duration
        controller.onAudioPositionAdvancing()
        testScheduler.runCurrent()
        assertEquals(PlayPauseFadePhase.FADING_IN, controller.currentPhase)
        assertEquals(0f, player.volume, 1e-5f)

        // Halfway through the 500ms ramp (250ms AFTER audio advancing) -> u^2 = 0.25f
        testScheduler.advanceTimeBy(250L)
        testScheduler.runCurrent()
        assertEquals(PlayPauseFadePhase.FADING_IN, controller.currentPhase)
        assertEquals(0.25f, player.volume, 0.05f)

        // Complete the remaining 250ms
        testScheduler.advanceTimeBy(260L)
        testScheduler.runCurrent()
        assertEquals(PlayPauseFadePhase.IDLE, controller.currentPhase)
        assertEquals(1f, player.volume, 1e-5f)
    }

    @Test
    fun awaitingAudioStartLatchesEarlyAdvancingSignalBeforeBarrierCompletes() = runTest {
        val barrier = CompletableDeferred<Unit>()
        val player = FakeFadePlayer(initialState = Player.STATE_READY, initialPlaying = false)
        val compositor = PlayerGainCompositor()
        val controller = PlayPauseFadeController(
            scope = backgroundScope,
            elapsedRealtimeMsProvider = { testScheduler.currentTime },
            settingsProvider = { PlaybackSettings(playPauseFadeEnabled = true, playPauseFadeDurationMs = 200) },
            applyPlayPauseGain = { p, g -> compositor.setPlayPauseFadeGain(p, g) },
            playbackLooperBarrier = { barrier.await() },
        )

        controller.requestPlay(player.proxy) { player.play() }
        assertEquals(PlayPauseFadePhase.AWAITING_AUDIO_START, controller.currentPhase)

        // Advancing signal arrives before barrier completes -> stays AWAITING_AUDIO_START until barrier resolves
        controller.onAudioPositionAdvancing()
        testScheduler.advanceTimeBy(20L)
        testScheduler.runCurrent()
        assertEquals(PlayPauseFadePhase.AWAITING_AUDIO_START, controller.currentPhase)
        assertEquals(0f, player.volume, 1e-5f)

        // Completing barrier immediately unlocks FADING_IN without waiting for timeout
        barrier.complete(Unit)
        testScheduler.runCurrent()
        assertEquals(PlayPauseFadePhase.FADING_IN, controller.currentPhase)
        testScheduler.advanceTimeBy(220L)
        testScheduler.runCurrent()
        assertEquals(PlayPauseFadePhase.IDLE, controller.currentPhase)
        assertEquals(1f, player.volume, 1e-5f)
    }

    @Test
    fun awaitingAudioStartFallsBackAfterBoundedTimeoutWhenAdvancingCallbackIsOmitted() = runTest {
        DiagnosticsGate.enable(DiagnosticsGate.BIT_PLAYBACK)
        val player = FakeFadePlayer(initialState = Player.STATE_READY, initialPlaying = false)
        val compositor = PlayerGainCompositor()
        val controller = PlayPauseFadeController(
            scope = backgroundScope,
            elapsedRealtimeMsProvider = { testScheduler.currentTime },
            settingsProvider = { PlaybackSettings(playPauseFadeEnabled = true, playPauseFadeDurationMs = 500) },
            applyPlayPauseGain = { p, g -> compositor.setPlayPauseFadeGain(p, g) },
        )

        controller.requestPlay(player.proxy) { player.play() }
        assertEquals(PlayPauseFadePhase.AWAITING_AUDIO_START, controller.currentPhase)
        assertEquals("barrier_wait", PlaybackDiagnosticsBridge.snapshot().lastPlayPauseFadeEvent)

        // Just before 120ms timeout -> still holding 0f
        testScheduler.advanceTimeBy(PlayPauseFadeController.DEFAULT_AUDIO_START_TIMEOUT_MS - 10L)
        testScheduler.runCurrent()
        assertEquals(PlayPauseFadePhase.AWAITING_AUDIO_START, controller.currentPhase)
        assertEquals(0f, player.volume, 1e-5f)

        // Timeout fires at 120ms -> starts full 500ms fade-in from elapsedMs = 0
        testScheduler.advanceTimeBy(10L)
        testScheduler.runCurrent()
        assertEquals(PlayPauseFadePhase.FADING_IN, controller.currentPhase)
        assertEquals("fade_in_start", PlaybackDiagnosticsBridge.snapshot().lastPlayPauseFadeEvent)

        testScheduler.advanceTimeBy(250L)
        testScheduler.runCurrent()
        assertEquals(0.25f, player.volume, 0.05f)

        testScheduler.advanceTimeBy(260L)
        testScheduler.runCurrent()
        assertEquals(PlayPauseFadePhase.IDLE, controller.currentPhase)
        assertEquals(1f, player.volume, 1e-5f)
    }

    @Test
    fun pausedSilentRestoresUnityGainOnEveryExitPath() = runTest {
        suspend fun enterPausedSilent(
            player: FakeFadePlayer,
            controller: PlayPauseFadeController,
        ) {
            player.playWhenReady = true
            player.isPlaying = true
            player.playbackState = Player.STATE_READY
            player.volume = 1f
            controller.requestPause(player.proxy)
            testScheduler.advanceTimeBy(600L)
            testScheduler.runCurrent()
            assertEquals(PlayPauseFadePhase.PAUSED_SILENT, controller.currentPhase)
            assertEquals(0f, player.volume, 1e-5f)
        }

        // 1. onSettingsUpdated disables fade -> restores 1f
        run {
            val player = FakeFadePlayer(initialState = Player.STATE_READY, initialPlaying = true)
            var settings = PlaybackSettings(playPauseFadeEnabled = true, playPauseFadeDurationMs = 500)
            val compositor = PlayerGainCompositor()
            val controller = PlayPauseFadeController(
                scope = backgroundScope,
                elapsedRealtimeMsProvider = { testScheduler.currentTime },
                settingsProvider = { settings },
                applyPlayPauseGain = { p, g -> compositor.setPlayPauseFadeGain(p, g) },
            )
            enterPausedSilent(player, controller)
            settings = settings.copy(playPauseFadeEnabled = false)
            controller.onSettingsUpdated(settings, player.proxy)
            assertEquals(PlayPauseFadePhase.IDLE, controller.currentPhase)
            assertEquals(1f, player.volume, 1e-5f)
            assertEquals(1f, compositor.playPauseFadeGain, 1e-5f)
        }

        // 2. onSettingsUpdated activates USB exclusive / external bypass -> restores 1f
        run {
            val player = FakeFadePlayer(initialState = Player.STATE_READY, initialPlaying = true)
            var externalBypass = false
            val settings = PlaybackSettings(playPauseFadeEnabled = true, playPauseFadeDurationMs = 500)
            val compositor = PlayerGainCompositor()
            val controller = PlayPauseFadeController(
                scope = backgroundScope,
                elapsedRealtimeMsProvider = { testScheduler.currentTime },
                settingsProvider = { settings },
                shouldBypassExternal = { externalBypass },
                applyPlayPauseGain = { p, g -> compositor.setPlayPauseFadeGain(p, g) },
            )
            enterPausedSilent(player, controller)
            externalBypass = true
            controller.onSettingsUpdated(settings, player.proxy)
            assertEquals(PlayPauseFadePhase.IDLE, controller.currentPhase)
            assertEquals(1f, player.volume, 1e-5f)
        }

        // 3. requestPlay while fade disabled/bypassed -> restores 1f BEFORE startPlayback
        run {
            val player = FakeFadePlayer(initialState = Player.STATE_READY, initialPlaying = true)
            var settings = PlaybackSettings(playPauseFadeEnabled = true, playPauseFadeDurationMs = 500)
            val compositor = PlayerGainCompositor()
            val controller = PlayPauseFadeController(
                scope = backgroundScope,
                elapsedRealtimeMsProvider = { testScheduler.currentTime },
                settingsProvider = { settings },
                applyPlayPauseGain = { p, g -> compositor.setPlayPauseFadeGain(p, g) },
            )
            enterPausedSilent(player, controller)
            settings = settings.copy(directBypass = true)
            var volumeAtStart = -1f
            controller.requestPlay(player.proxy) {
                volumeAtStart = player.volume
                player.play()
            }
            assertEquals(1f, volumeAtStart, 1e-5f)
            assertEquals(PlayPauseFadePhase.IDLE, controller.currentPhase)
            assertEquals(1f, player.volume, 1e-5f)
        }

        // 4. External onIsPlayingChanged(true) bypassing requestPlay -> restores 1f
        run {
            val player = FakeFadePlayer(initialState = Player.STATE_READY, initialPlaying = true)
            val compositor = PlayerGainCompositor()
            val controller = PlayPauseFadeController(
                scope = backgroundScope,
                elapsedRealtimeMsProvider = { testScheduler.currentTime },
                settingsProvider = { PlaybackSettings(playPauseFadeEnabled = true, playPauseFadeDurationMs = 500) },
                applyPlayPauseGain = { p, g -> compositor.setPlayPauseFadeGain(p, g) },
            )
            enterPausedSilent(player, controller)
            player.play()
            controller.onIsPlayingChanged(player.proxy, true)
            assertEquals(PlayPauseFadePhase.IDLE, controller.currentPhase)
            assertEquals(1f, player.volume, 1e-5f)
        }

        // 5. STATE_IDLE and STATE_ENDED -> restore 1f
        for (terminalState in listOf(Player.STATE_IDLE, Player.STATE_ENDED)) {
            val player = FakeFadePlayer(initialState = Player.STATE_READY, initialPlaying = true)
            val compositor = PlayerGainCompositor()
            val controller = PlayPauseFadeController(
                scope = backgroundScope,
                elapsedRealtimeMsProvider = { testScheduler.currentTime },
                settingsProvider = { PlaybackSettings(playPauseFadeEnabled = true, playPauseFadeDurationMs = 500) },
                applyPlayPauseGain = { p, g -> compositor.setPlayPauseFadeGain(p, g) },
            )
            enterPausedSilent(player, controller)
            player.playbackState = terminalState
            controller.onPlaybackStateChanged(player.proxy, terminalState)
            assertEquals(PlayPauseFadePhase.IDLE, controller.currentPhase)
            assertEquals(1f, player.volume, 1e-5f)
        }

        // 6. onPrimaryPlayerPromoted -> restores 1f on promoted player and compositor
        run {
            val player = FakeFadePlayer(initialState = Player.STATE_READY, initialPlaying = true)
            val promoted = FakeFadePlayer(initialState = Player.STATE_READY, initialPlaying = true)
            val compositor = PlayerGainCompositor()
            val controller = PlayPauseFadeController(
                scope = backgroundScope,
                elapsedRealtimeMsProvider = { testScheduler.currentTime },
                settingsProvider = { PlaybackSettings(playPauseFadeEnabled = true, playPauseFadeDurationMs = 500) },
                applyPlayPauseGain = { p, g -> compositor.setPlayPauseFadeGain(p, g) },
            )
            enterPausedSilent(player, controller)
            controller.onPrimaryPlayerPromoted(promoted.proxy)
            assertEquals(PlayPauseFadePhase.IDLE, controller.currentPhase)
            assertEquals(1f, promoted.volume, 1e-5f)
            assertEquals(1f, compositor.playPauseFadeGain, 1e-5f)
        }

        // 7. detach() -> restores 1f on detached player and compositor
        run {
            val player = FakeFadePlayer(initialState = Player.STATE_READY, initialPlaying = true)
            val compositor = PlayerGainCompositor()
            val controller = PlayPauseFadeController(
                scope = backgroundScope,
                elapsedRealtimeMsProvider = { testScheduler.currentTime },
                settingsProvider = { PlaybackSettings(playPauseFadeEnabled = true, playPauseFadeDurationMs = 500) },
                applyPlayPauseGain = { p, g -> compositor.setPlayPauseFadeGain(p, g) },
            )
            enterPausedSilent(player, controller)
            controller.detach()
            assertEquals(PlayPauseFadePhase.IDLE, controller.currentPhase)
            assertEquals(1f, player.volume, 1e-5f)
            assertEquals(1f, compositor.playPauseFadeGain, 1e-5f)
        }

        // 8. abortImmediate() -> restores 1f
        run {
            val player = FakeFadePlayer(initialState = Player.STATE_READY, initialPlaying = true)
            val compositor = PlayerGainCompositor()
            val controller = PlayPauseFadeController(
                scope = backgroundScope,
                elapsedRealtimeMsProvider = { testScheduler.currentTime },
                settingsProvider = { PlaybackSettings(playPauseFadeEnabled = true, playPauseFadeDurationMs = 500) },
                applyPlayPauseGain = { p, g -> compositor.setPlayPauseFadeGain(p, g) },
            )
            enterPausedSilent(player, controller)
            controller.abortImmediate(player.proxy, "test_abort")
            assertEquals(PlayPauseFadePhase.IDLE, controller.currentPhase)
            assertEquals(1f, player.volume, 1e-5f)
        }

        // 9. Track skip (MEDIA_ITEM_TRANSITION_REASON_SEEK) cancels FADING_OUT without pausing and exits PAUSED_SILENT
        run {
            val player = FakeFadePlayer(initialState = Player.STATE_READY, initialPlaying = true)
            val compositor = PlayerGainCompositor()
            val controller = PlayPauseFadeController(
                scope = backgroundScope,
                elapsedRealtimeMsProvider = { testScheduler.currentTime },
                settingsProvider = { PlaybackSettings(playPauseFadeEnabled = true, playPauseFadeDurationMs = 500) },
                applyPlayPauseGain = { p, g -> compositor.setPlayPauseFadeGain(p, g) },
            )
            controller.requestPause(player.proxy)
            testScheduler.advanceTimeBy(100L)
            testScheduler.runCurrent()
            assertEquals(PlayPauseFadePhase.FADING_OUT, controller.currentPhase)

            controller.onMediaItemTransition(player.proxy, Player.MEDIA_ITEM_TRANSITION_REASON_SEEK)
            assertEquals(PlayPauseFadePhase.IDLE, controller.currentPhase)
            assertEquals(1f, player.volume, 1e-5f)

            testScheduler.advanceTimeBy(600L)
            testScheduler.runCurrent()
            assertEquals("Cancelled fade-out must never pause skipped track later", 0, player.pauseCalls)
            assertTrue(player.isPlaying)
        }
    }

    @Test
    fun disabledFadeExecutesImmediateZeroDelayPlayAndPauseWithoutTouchingVolume() = runTest {
        val player = FakeFadePlayer(initialState = Player.STATE_READY, initialPlaying = false)
        val compositor = PlayerGainCompositor()
        val controller = PlayPauseFadeController(
            scope = backgroundScope,
            elapsedRealtimeMsProvider = { testScheduler.currentTime },
            settingsProvider = { PlaybackSettings(playPauseFadeEnabled = false, playPauseFadeDurationMs = 500) },
            applyPlayPauseGain = { p, g -> compositor.setPlayPauseFadeGain(p, g) },
        )

        controller.requestPlay(player.proxy) { player.play() }
        assertEquals(PlayPauseFadePhase.IDLE, controller.currentPhase)
        assertTrue(player.isPlaying)
        assertEquals(0, player.volumeWriteCount)

        controller.requestPause(player.proxy)
        assertEquals(PlayPauseFadePhase.IDLE, controller.currentPhase)
        assertFalse(player.isPlaying)
        assertEquals(1, player.pauseCalls)
        assertEquals(0, player.volumeWriteCount)
    }

    @Test
    fun bufferingThenReadyStartsFadeClockOnlyWhenAudioActuallyStartsOutputting() = runTest {
        val player = FakeFadePlayer(
            initialState = Player.STATE_BUFFERING,
            initialPlaying = false,
            autoBecomeReadyOnPlay = false,
        )
        val compositor = PlayerGainCompositor()
        val controller = PlayPauseFadeController(
            scope = backgroundScope,
            elapsedRealtimeMsProvider = { testScheduler.currentTime },
            settingsProvider = { PlaybackSettings(playPauseFadeEnabled = true, playPauseFadeDurationMs = 500) },
            applyPlayPauseGain = { p, g -> compositor.setPlayPauseFadeGain(p, g) },
        )

        controller.requestPlay(player.proxy) { player.play() }
        assertEquals(PlayPauseFadePhase.PENDING_FADE_IN, controller.currentPhase)
        assertEquals(0f, player.volume, 1e-5f)

        // 3 seconds of network buffering must NOT eat any fade duration
        testScheduler.advanceTimeBy(3_000L)
        testScheduler.runCurrent()
        assertEquals(PlayPauseFadePhase.PENDING_FADE_IN, controller.currentPhase)
        assertEquals(0f, player.volume, 1e-5f)

        // Audio becomes STATE_READY + playing -> enters AWAITING_AUDIO_START holding 0f
        player.becomeReadyAndPlaying()
        controller.onPlaybackStateChanged(player.proxy, Player.STATE_READY)
        controller.onIsPlayingChanged(player.proxy, true)
        assertEquals(PlayPauseFadePhase.AWAITING_AUDIO_START, controller.currentPhase)
        assertEquals(0f, player.volume, 1e-5f)

        // AudioTrack begins advancing -> full 500ms fade-in begins now
        controller.onAudioPositionAdvancing()
        testScheduler.runCurrent()
        assertEquals(PlayPauseFadePhase.FADING_IN, controller.currentPhase)

        testScheduler.advanceTimeBy(250L)
        testScheduler.runCurrent()
        assertEquals(0.25f, player.volume, 0.05f)

        testScheduler.advanceTimeBy(260L)
        testScheduler.runCurrent()
        assertEquals(PlayPauseFadePhase.IDLE, controller.currentPhase)
        assertEquals(1f, player.volume, 1e-5f)
    }

    @Test
    fun pauseDuringBufferingCancelsPendingPlaybackAndPreventsAudioBurstOnReady() = runTest {
        val player = FakeFadePlayer(
            initialState = Player.STATE_BUFFERING,
            initialPlaying = false,
            autoBecomeReadyOnPlay = false,
        )
        val compositor = PlayerGainCompositor()
        val controller = PlayPauseFadeController(
            scope = backgroundScope,
            elapsedRealtimeMsProvider = { testScheduler.currentTime },
            settingsProvider = { PlaybackSettings(playPauseFadeEnabled = true, playPauseFadeDurationMs = 500) },
            applyPlayPauseGain = { p, g -> compositor.setPlayPauseFadeGain(p, g) },
        )

        controller.requestPlay(player.proxy) { player.play() }
        assertEquals(PlayPauseFadePhase.PENDING_FADE_IN, controller.currentPhase)
        assertTrue(player.playWhenReady)
        assertTrue(controller.shouldToggleToPause(player.proxy))

        // User pauses while still buffering
        controller.requestPause(player.proxy)
        assertEquals(PlayPauseFadePhase.IDLE, controller.currentPhase)
        assertFalse(player.playWhenReady)
        assertFalse(player.isPlaying)
        assertEquals(1f, player.volume, 1e-5f)

        // Buffering subsequently finishes -> must stay paused, never burst out
        player.playbackState = Player.STATE_READY
        controller.onPlaybackStateChanged(player.proxy, Player.STATE_READY)
        testScheduler.advanceTimeBy(500L)
        testScheduler.runCurrent()
        assertEquals(PlayPauseFadePhase.IDLE, controller.currentPhase)
        assertFalse(player.playWhenReady)
        assertFalse(player.isPlaying)
        assertEquals(1f, player.volume, 1e-5f)
    }

    @Test
    fun midFadeInPauseAndMidFadeOutPlayReverseSmoothlyFromLiveGain() = runTest {
        val player = FakeFadePlayer(initialState = Player.STATE_READY, initialPlaying = false)
        val compositor = PlayerGainCompositor()
        val controller = PlayPauseFadeController(
            scope = backgroundScope,
            elapsedRealtimeMsProvider = { testScheduler.currentTime },
            settingsProvider = { PlaybackSettings(playPauseFadeEnabled = true, playPauseFadeDurationMs = 400) },
            applyPlayPauseGain = { p, g -> compositor.setPlayPauseFadeGain(p, g) },
        )

        // Start play -> audio advances -> advance halfway (200ms) -> u^2 = 0.25f
        controller.requestPlay(player.proxy) { player.play() }
        controller.onAudioPositionAdvancing()
        testScheduler.advanceTimeBy(200L)
        testScheduler.runCurrent()
        val gainAtMidFadeIn = player.volume
        assertTrue("Mid-fade-in u^2 gain should be ~0.25f: $gainAtMidFadeIn", gainAtMidFadeIn in 0.15f..0.40f)

        // Pause mid-fade-in -> must start fading out from exact current gain (no jump up to 1f!)
        player.volumeHistory.clear()
        controller.requestPause(player.proxy)
        assertEquals(PlayPauseFadePhase.FADING_OUT, controller.currentPhase)
        assertTrue(
            "Reversing fade-in to fade-out must never spike above live gain $gainAtMidFadeIn",
            player.volumeHistory.all { it <= gainAtMidFadeIn + 1e-4f },
        )

        // Advance partway through fade-out, then reverse back to Play!
        testScheduler.advanceTimeBy(60L)
        testScheduler.runCurrent()
        val gainAtMidFadeOut = player.volume
        assertTrue("Mid-fade-out gain should drop below $gainAtMidFadeIn: $gainAtMidFadeOut", gainAtMidFadeOut < gainAtMidFadeIn)
        assertEquals(0, player.pauseCalls)

        player.volumeHistory.clear()
        controller.requestPlay(player.proxy) { player.play() }
        assertEquals(PlayPauseFadePhase.FADING_IN, controller.currentPhase)
        assertTrue(controller.isEffectivelyPlaying(player.proxy))
        assertTrue(
            "Reversing fade-out to fade-in must never drop to 0f below live gain $gainAtMidFadeOut",
            player.volumeHistory.all { it >= gainAtMidFadeOut - 1e-4f },
        )

        testScheduler.advanceTimeBy(500L)
        testScheduler.runCurrent()
        assertEquals(PlayPauseFadePhase.IDLE, controller.currentPhase)
        assertEquals(1f, player.volume, 1e-5f)
        assertTrue(player.isPlaying)
        assertEquals(0, player.pauseCalls)
    }

    @Test
    fun rapidTenToggleStressTestConvergesCleanlyToFinalIntentWithZeroStuckMute() = runTest {
        for (totalClicks in listOf(10, 11)) {
            val player = FakeFadePlayer(initialState = Player.STATE_READY, initialPlaying = false)
            val compositor = PlayerGainCompositor()
            val controller = PlayPauseFadeController(
                scope = backgroundScope,
                elapsedRealtimeMsProvider = { testScheduler.currentTime },
                settingsProvider = { PlaybackSettings(playPauseFadeEnabled = true, playPauseFadeDurationMs = 200) },
                applyPlayPauseGain = { p, g -> compositor.setPlayPauseFadeGain(p, g) },
            )

            repeat(totalClicks) { idx ->
                if (controller.shouldToggleToPause(player.proxy)) {
                    controller.requestPause(player.proxy)
                } else {
                    controller.requestPlay(player.proxy) { player.play() }
                    controller.onAudioPositionAdvancing()
                }
                testScheduler.advanceTimeBy(25L + (idx % 3) * 15L)
                testScheduler.runCurrent()
            }

            testScheduler.advanceTimeBy(1_000L)
            testScheduler.runCurrent()

            val expectPlaying = (totalClicks % 2) == 1
            assertEquals("Final playing state after $totalClicks rapid toggles", expectPlaying, player.isPlaying)
            if (expectPlaying) {
                assertEquals(PlayPauseFadePhase.IDLE, controller.currentPhase)
                assertEquals("Playing state must converge to unity gain", 1f, player.volume, 1e-5f)
            } else {
                assertEquals(PlayPauseFadePhase.PAUSED_SILENT, controller.currentPhase)
                assertEquals("Paused state must hold PAUSED_SILENT at 0f", 0f, player.volume, 1e-5f)
                // Resuming from PAUSED_SILENT must cleanly converge back to 1f
                controller.requestPlay(player.proxy) { player.play() }
                controller.onAudioPositionAdvancing()
                testScheduler.advanceTimeBy(500L)
                testScheduler.runCurrent()
                assertEquals(PlayPauseFadePhase.IDLE, controller.currentPhase)
                assertEquals(1f, player.volume, 1e-5f)
            }
        }
    }

    @Test
    fun becomingNoisyAndPermanentFocusLossAbortImmediatelyWithZeroDelayAndRestoreGain() = runTest {
        for (reason in listOf(
            Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY,
            Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS,
        )) {
            val player = FakeFadePlayer(initialState = Player.STATE_READY, initialPlaying = true)
            val compositor = PlayerGainCompositor()
            val controller = PlayPauseFadeController(
                scope = backgroundScope,
                elapsedRealtimeMsProvider = { testScheduler.currentTime },
                settingsProvider = { PlaybackSettings(playPauseFadeEnabled = true, playPauseFadeDurationMs = 500) },
                applyPlayPauseGain = { p, g -> compositor.setPlayPauseFadeGain(p, g) },
            )

            controller.requestPause(player.proxy)
            testScheduler.advanceTimeBy(100L)
            testScheduler.runCurrent()
            assertTrue(player.volume < 0.9f)

            player.playWhenReady = false
            player.isPlaying = false
            controller.onPlayWhenReadyChanged(player.proxy, false, reason)

            assertEquals(PlayPauseFadePhase.IDLE, controller.currentPhase)
            assertEquals("Emergency pause must immediately restore gain to 1f", 1f, player.volume, 1e-5f)
            assertFalse(player.isPlaying)

            val writesAfterAbort = player.volumeWriteCount
            val pausesAfterAbort = player.pauseCalls
            testScheduler.advanceTimeBy(1_000L)
            testScheduler.runCurrent()
            assertEquals(writesAfterAbort, player.volumeWriteCount)
            assertEquals(pausesAfterAbort, player.pauseCalls)
        }
    }

    @Test
    fun transientSuppressionDuringFadeOutFinalizesPendingPauseImmediately() = runTest {
        val player = FakeFadePlayer(initialState = Player.STATE_READY, initialPlaying = true)
        val compositor = PlayerGainCompositor()
        val controller = PlayPauseFadeController(
            scope = backgroundScope,
            elapsedRealtimeMsProvider = { testScheduler.currentTime },
            settingsProvider = { PlaybackSettings(playPauseFadeEnabled = true, playPauseFadeDurationMs = 400) },
            applyPlayPauseGain = { p, g -> compositor.setPlayPauseFadeGain(p, g) },
        )

        controller.requestPause(player.proxy)
        testScheduler.advanceTimeBy(100L)
        testScheduler.runCurrent()
        assertEquals(PlayPauseFadePhase.FADING_OUT, controller.currentPhase)
        assertTrue(player.playWhenReady)

        player.isPlaying = false
        controller.onIsPlayingChanged(player.proxy, false)

        assertEquals(PlayPauseFadePhase.IDLE, controller.currentPhase)
        assertFalse("Pending pause must finalize so focus recovery never resumes", player.playWhenReady)
        assertEquals(1f, player.volume, 1e-5f)
    }

    @Test
    fun naturalAutoAdvanceAndCrossfadePromotionNeverTriggerPlayPauseFade() = runTest {
        val player = FakeFadePlayer(initialState = Player.STATE_READY, initialPlaying = true)
        val promoted = FakeFadePlayer(initialState = Player.STATE_READY, initialPlaying = true)
        val compositor = PlayerGainCompositor()
        val controller = PlayPauseFadeController(
            scope = backgroundScope,
            elapsedRealtimeMsProvider = { testScheduler.currentTime },
            settingsProvider = { PlaybackSettings(playPauseFadeEnabled = true, playPauseFadeDurationMs = 300) },
            applyPlayPauseGain = { p, g -> compositor.setPlayPauseFadeGain(p, g) },
        )

        controller.onMediaItemTransition(player.proxy, Player.MEDIA_ITEM_TRANSITION_REASON_AUTO)
        assertEquals(PlayPauseFadePhase.IDLE, controller.currentPhase)
        assertEquals(0, player.volumeWriteCount)
        assertEquals(1f, player.volume, 1e-5f)

        controller.onPrimaryPlayerPromoted(promoted.proxy)
        assertEquals(PlayPauseFadePhase.IDLE, controller.currentPhase)
        assertEquals(0, promoted.volumeWriteCount)
        assertEquals(1f, promoted.volume, 1e-5f)
    }

    @Test
    fun directBypassAndExternalHardwareOrNonDspSourceBypassFadeWithoutTouchingVolume() = runTest {
        var externalBypass = false
        var settings = PlaybackSettings(playPauseFadeEnabled = true, playPauseFadeDurationMs = 500, directBypass = true)
        val player = FakeFadePlayer(initialState = Player.STATE_READY, initialPlaying = false)
        val compositor = PlayerGainCompositor()
        val controller = PlayPauseFadeController(
            scope = backgroundScope,
            elapsedRealtimeMsProvider = { testScheduler.currentTime },
            settingsProvider = { settings },
            shouldBypassExternal = { externalBypass },
            applyPlayPauseGain = { p, g -> compositor.setPlayPauseFadeGain(p, g) },
        )

        controller.requestPlay(player.proxy) { player.play() }
        assertEquals(PlayPauseFadePhase.IDLE, controller.currentPhase)
        assertTrue(player.isPlaying)
        assertEquals(0, player.volumeWriteCount)

        controller.requestPause(player.proxy)
        assertEquals(PlayPauseFadePhase.IDLE, controller.currentPhase)
        assertFalse(player.isPlaying)
        assertEquals(0, player.volumeWriteCount)

        settings = settings.copy(directBypass = false)
        externalBypass = true
        controller.requestPlay(player.proxy) { player.play() }
        assertEquals(PlayPauseFadePhase.IDLE, controller.currentPhase)
        assertEquals(0, player.volumeWriteCount)

        controller.requestPause(player.proxy)
        assertEquals(PlayPauseFadePhase.IDLE, controller.currentPhase)
        assertEquals(0, player.volumeWriteCount)
    }

    @Test
    fun gainCompositorMultipliesSleepTimerCrossfadeAndPlayPauseFadeGainsCleanly() {
        val player = FakeFadePlayer(initialState = Player.STATE_READY, initialPlaying = true)
        val appliedCache = mutableListOf<Float>()
        val compositor = PlayerGainCompositor(onVolumeApplied = { appliedCache += it })

        compositor.setSleepTimerGain(player.proxy, 0.5f)
        assertEquals(0.5f, player.volume, 1e-5f)

        compositor.setCrossfadeGain(player.proxy, 0.8f)
        assertEquals(0.4f, player.volume, 1e-5f)

        compositor.setPlayPauseFadeGain(player.proxy, 0.5f)
        assertEquals(0.2f, player.volume, 1e-5f)
        assertEquals(0.2f, appliedCache.last(), 1e-5f)

        compositor.resetCrossfadeGain(player.proxy, applyToPlayer = true)
        assertEquals(0.25f, player.volume, 1e-5f)

        compositor.resetAll(player.proxy, applyToPlayer = true)
        assertEquals(1f, player.volume, 1e-5f)
        assertEquals(1f, appliedCache.last(), 1e-5f)
    }

    @Test
    fun sessionForwardingPlayerRoutesMediaSessionCommandsAndReflectsImmediatePauseIntent() {
        val backing = FakeFadePlayer(initialState = Player.STATE_READY, initialPlaying = true)
        var playRequests = 0
        var pauseRequests = 0
        var intentOverride: Boolean? = null
        val forwarding = PlaybackSessionForwardingPlayer(
            player = backing.proxy,
            onPlayRequested = { playRequests++ },
            onPauseRequested = { pauseRequests++ },
            effectivePlayingOverride = { intentOverride },
        )

        val listenerEvents = mutableListOf<Pair<Boolean, Boolean>>()
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                listenerEvents += forwarding.playWhenReady to isPlaying
            }
        }
        forwarding.addListener(listener)

        forwarding.pause()
        forwarding.setPlayWhenReady(false)
        assertEquals(2, pauseRequests)
        assertEquals("Forwarding must intercept pause rather than calling raw player directly", 0, backing.pauseCalls)

        forwarding.play()
        forwarding.setPlayWhenReady(true)
        assertEquals(2, playRequests)

        intentOverride = false
        assertFalse(forwarding.isPlaying)
        assertFalse(forwarding.playWhenReady)
        forwarding.notifyEffectivePlaybackIntentChanged()
        assertEquals(listOf(false to false), listenerEvents)

        intentOverride = null
        assertTrue(forwarding.isPlaying)
        assertTrue(forwarding.playWhenReady)
    }

    @Test
    fun diagnosticsTelemetryIsStrictlyGatedByDiagnosticsGate() = runTest {
        val player = FakeFadePlayer(initialState = Player.STATE_READY, initialPlaying = false)
        val compositor = PlayerGainCompositor()
        val controller = PlayPauseFadeController(
            scope = backgroundScope,
            elapsedRealtimeMsProvider = { testScheduler.currentTime },
            settingsProvider = { PlaybackSettings(playPauseFadeEnabled = true, playPauseFadeDurationMs = 100) },
            applyPlayPauseGain = { p, g -> compositor.setPlayPauseFadeGain(p, g) },
        )

        // Gate OFF -> zero diagnostics recorded
        DiagnosticsGate.reset()
        PlaybackDiagnosticsBridge.reset()
        controller.requestPlay(player.proxy) { player.play() }
        controller.onAudioPositionAdvancing()
        testScheduler.advanceTimeBy(150L)
        testScheduler.runCurrent()
        assertNull(PlaybackDiagnosticsBridge.snapshot().lastPlayPauseFadeEvent)

        // Gate ON -> records fade events cleanly
        DiagnosticsGate.enable(DiagnosticsGate.BIT_PLAYBACK)
        controller.requestPause(player.proxy)
        assertEquals("fade_out_start", PlaybackDiagnosticsBridge.snapshot().lastPlayPauseFadeEvent)
        assertEquals(100, PlaybackDiagnosticsBridge.snapshot().lastPlayPauseFadeDurationMs)

        testScheduler.advanceTimeBy(150L)
        testScheduler.runCurrent()
        assertEquals("fade_out_complete", PlaybackDiagnosticsBridge.snapshot().lastPlayPauseFadeEvent)
        assertEquals(PlayPauseFadePhase.PAUSED_SILENT.name, PlaybackDiagnosticsBridge.snapshot().playPauseFadePhase)

        controller.requestPlay(player.proxy) { player.play() }
        assertEquals("barrier_wait", PlaybackDiagnosticsBridge.snapshot().lastPlayPauseFadeEvent)
        assertEquals(PlayPauseFadePhase.AWAITING_AUDIO_START.name, PlaybackDiagnosticsBridge.snapshot().playPauseFadePhase)
        controller.onAudioPositionAdvancing()
        testScheduler.runCurrent()
        assertEquals("fade_in_start", PlaybackDiagnosticsBridge.snapshot().lastPlayPauseFadeEvent)
    }

    @Test
    fun pauseMidCrossfadeInheritsLiveOutgoingGainWithoutSpikingToUnity() = runTest {
        val player = FakeFadePlayer(initialState = Player.STATE_READY, initialPlaying = true)
        val compositor = PlayerGainCompositor()
        compositor.setCrossfadeGain(player.proxy, 0.45f)
        player.volumeHistory.clear()

        val controller = PlayPauseFadeController(
            scope = backgroundScope,
            elapsedRealtimeMsProvider = { testScheduler.currentTime },
            settingsProvider = { PlaybackSettings(playPauseFadeEnabled = true, playPauseFadeDurationMs = 200) },
            applyPlayPauseGain = { p, g -> compositor.setPlayPauseFadeGain(p, g) },
            onCancelCrossfadeForPause = {
                val live = compositor.effectiveGain
                compositor.resetCrossfadeGain(applyToPlayer = false)
                live
            },
        )

        controller.requestPause(player.proxy)
        assertEquals(PlayPauseFadePhase.FADING_OUT, controller.currentPhase)
        assertTrue(
            "Pausing mid-crossfade must never spike above outgoing 0.45f, saw ${player.volumeHistory}",
            player.volumeHistory.all { it <= 0.45f + 1e-4f },
        )

        testScheduler.advanceTimeBy(250L)
        testScheduler.runCurrent()
        assertEquals(PlayPauseFadePhase.PAUSED_SILENT, controller.currentPhase)
        assertFalse(player.isPlaying)
        assertEquals(0f, player.volumeAtLastPause, 1e-5f)
        assertEquals(0f, player.volume, 1e-5f)
    }

    @Test
    fun bypassPolicyGatesDirectBypassDopBitPerfectUsbExclusiveAndDelegatedDrmOrNonDspSources() {
        val normal = PlaybackSettings(playPauseFadeEnabled = true, directBypass = false)
        assertFalse(
            PlayPauseFadeBypassPolicy.shouldBypass(
                settings = normal,
                sourceCapabilities = SourceCapabilities.PLUGIN_DEFAULT,
                activeDsdDeliveryMode = DsdDeliveryMode.NONE,
                isDopAllowedNow = false,
                activeMixerStatus = MixerNegotiationStatus.DEFAULT_MIXER,
                isUsbExclusiveStreamActive = false,
            ),
        )
        assertTrue(
            PlayPauseFadeBypassPolicy.shouldBypass(
                settings = normal.copy(directBypass = true),
                sourceCapabilities = SourceCapabilities.PLUGIN_DEFAULT,
                activeDsdDeliveryMode = DsdDeliveryMode.NONE,
                isDopAllowedNow = false,
                activeMixerStatus = MixerNegotiationStatus.DEFAULT_MIXER,
                isUsbExclusiveStreamActive = false,
            ),
        )
        assertTrue(
            PlayPauseFadeBypassPolicy.shouldBypass(
                settings = normal,
                sourceCapabilities = SourceCapabilities.PLUGIN_DEFAULT,
                activeDsdDeliveryMode = DsdDeliveryMode.DOP,
                isDopAllowedNow = false,
                activeMixerStatus = MixerNegotiationStatus.DEFAULT_MIXER,
                isUsbExclusiveStreamActive = false,
            ),
        )
        assertTrue(
            PlayPauseFadeBypassPolicy.shouldBypass(
                settings = normal,
                sourceCapabilities = SourceCapabilities.PLUGIN_DEFAULT,
                activeDsdDeliveryMode = DsdDeliveryMode.NONE,
                isDopAllowedNow = false,
                activeMixerStatus = MixerNegotiationStatus.BIT_PERFECT_ACTIVE,
                isUsbExclusiveStreamActive = false,
            ),
        )
        assertTrue(
            PlayPauseFadeBypassPolicy.shouldBypass(
                settings = normal,
                sourceCapabilities = SourceCapabilities.DELEGATED_DRM_DEFAULT,
                activeDsdDeliveryMode = DsdDeliveryMode.NONE,
                isDopAllowedNow = false,
                activeMixerStatus = MixerNegotiationStatus.DEFAULT_MIXER,
                isUsbExclusiveStreamActive = false,
            ),
        )
        assertTrue(
            PlayPauseFadeBypassPolicy.shouldBypass(
                settings = normal,
                sourceCapabilities = SourceCapabilities.PLUGIN_DEFAULT.copy(supportsDsp = false),
                activeDsdDeliveryMode = DsdDeliveryMode.NONE,
                isDopAllowedNow = false,
                activeMixerStatus = MixerNegotiationStatus.DEFAULT_MIXER,
                isUsbExclusiveStreamActive = false,
            ),
        )

        // Active USB exclusive PCM stream must also bypass play/pause fade via UsbExclusiveOutputBridge.activeStream
        UsbExclusiveOutputBridge.onUsbStreamTelemetry(
            UsbExclusiveStreamTelemetry(
                deviceKey = "usb:test",
                deviceName = "Test DAC",
                connectionState = UsbExclusiveConnectionState.PLAYING,
                routeKind = UsbNegotiatedRouteKind.USB_PCM,
                dsdDeliveryMode = DsdDeliveryMode.NONE,
                wireSampleRateHz = 96_000,
                wireBitDepth = 24,
                wireChannels = 2,
                isBitPerfect = true,
                dacLockStatusKnown = true,
            ),
        )
        try {
            assertTrue(
                PlayPauseFadeBypassPolicy.shouldBypass(
                    settings = normal,
                    sourceCapabilities = SourceCapabilities.PLUGIN_DEFAULT,
                    activeDsdDeliveryMode = DsdDeliveryMode.NONE,
                    isDopAllowedNow = false,
                    activeMixerStatus = MixerNegotiationStatus.DEFAULT_MIXER,
                ),
            )
        } finally {
            UsbExclusiveOutputBridge.clearActiveStream()
        }
    }

    private class FakeFadePlayer(
        initialState: Int = Player.STATE_READY,
        initialPlaying: Boolean = false,
        private val autoBecomeReadyOnPlay: Boolean = true,
    ) {
        var playbackState: Int = initialState
        var playWhenReady: Boolean = initialPlaying
        var isPlaying: Boolean = initialPlaying
        var volume: Float = 1f
            set(value) {
                field = value
                volumeWriteCount++
                volumeHistory += value
            }
        var volumeWriteCount: Int = 0
        val volumeHistory = mutableListOf<Float>()
        var pauseCalls: Int = 0
        var volumeAtLastPause: Float = 1f

        fun play() {
            playWhenReady = true
            if (autoBecomeReadyOnPlay) {
                playbackState = Player.STATE_READY
                isPlaying = true
            }
        }

        fun becomeReadyAndPlaying() {
            playbackState = Player.STATE_READY
            isPlaying = playWhenReady
        }

        fun pause() {
            pauseCalls++
            volumeAtLastPause = volume
            playWhenReady = false
            isPlaying = false
        }

        val proxy: Player = Proxy.newProxyInstance(
            Player::class.java.classLoader,
            arrayOf(Player::class.java),
        ) { _, method, args ->
            when (method.name) {
                "isPlaying" -> isPlaying
                "getPlayWhenReady" -> playWhenReady
                "setPlayWhenReady" -> {
                    val value = args[0] as Boolean
                    playWhenReady = value
                    if (!value) isPlaying = false
                    null
                }
                "getPlaybackState" -> playbackState
                "getVolume" -> volume
                "setVolume" -> {
                    volume = args[0] as Float
                    null
                }
                "play" -> {
                    play()
                    null
                }
                "pause" -> {
                    pause()
                    null
                }
                "addListener", "removeListener" -> null
                "equals" -> args?.firstOrNull() === this
                "hashCode" -> System.identityHashCode(this)
                "toString" -> "FakeFadePlayer"
                else -> when (method.returnType) {
                    java.lang.Boolean.TYPE -> false
                    java.lang.Integer.TYPE -> 0
                    java.lang.Long.TYPE -> 0L
                    java.lang.Float.TYPE -> 0f
                    java.lang.Double.TYPE -> 0.0
                    else -> null
                }
            }
        } as Player
    }
}
