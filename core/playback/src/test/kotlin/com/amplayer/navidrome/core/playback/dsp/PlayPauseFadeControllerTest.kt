package com.amplayer.navidrome.core.playback.dsp

import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import com.amplayer.navidrome.core.common.diagnostics.DiagnosticsGate
import com.amplayer.navidrome.core.model.DsdDeliveryMode
import com.amplayer.navidrome.core.model.MixerNegotiationStatus
import com.amplayer.navidrome.core.playback.PlaybackSessionForwardingPlayer
import com.amplayer.navidrome.core.playback.PlaybackSettings
import com.amplayer.navidrome.core.playback.diagnostics.PlaybackDiagnosticsBridge
import com.amplayer.navidrome.core.source.SourceCapabilities
import java.lang.reflect.Proxy
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestCoroutineScheduler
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
    }

    @Test
    fun playAndPauseFadeAcrossMinDefaultAndMaxDurations() = runTest {
        for (durationMs in listOf(50, 200, 1_000)) {
            val player = FakeFadePlayer(initialState = Player.STATE_READY, initialPlaying = false)
            var settings = PlaybackSettings(playPauseFadeEnabled = true, playPauseFadeDurationMs = durationMs)
            val compositor = PlayerGainCompositor()
            val controller = PlayPauseFadeController(
                scope = backgroundScope,
                elapsedRealtimeMsProvider = { testScheduler.currentTime },
                settingsProvider = { settings },
                applyPlayPauseGain = { p, g -> compositor.setPlayPauseFadeGain(p, g) },
            )

            // Play fade-in: starts from 0f and ramps monotonically to 1f over durationMs
            controller.requestPlay(player.proxy) { player.play() }
            assertEquals(PlayPauseFadePhase.FADING_IN, controller.currentPhase)
            assertEquals(0f, player.volume, 1e-5f)

            val halfMs = (durationMs / 2L).coerceAtLeast(16L)
            testScheduler.advanceTimeBy(halfMs)
            testScheduler.runCurrent()
            if (halfMs < durationMs) {
                assertTrue("Expected mid-fade-in gain in (0, 1) for ${durationMs}ms, got ${player.volume}", player.volume in 0.05f..0.99f)
            }

            testScheduler.advanceTimeBy(durationMs.toLong())
            testScheduler.runCurrent()
            assertEquals(PlayPauseFadePhase.IDLE, controller.currentPhase)
            assertEquals(1f, player.volume, 1e-5f)
            assertTrue(player.isPlaying)

            // Pause fade-out: UI intent flips immediately, gain ramps 1f -> 0f, then pauses & restores 1f
            val pausesBefore = player.pauseCalls
            controller.requestPause(player.proxy)
            assertEquals(PlayPauseFadePhase.FADING_OUT, controller.currentPhase)
            assertEquals(false, controller.effectiveIsPlayingIntent)
            assertFalse("UI must immediately report paused intent on tap", controller.isEffectivelyPlaying(player.proxy))
            assertEquals("ExoPlayer stays active during fade-out", pausesBefore, player.pauseCalls)

            testScheduler.advanceTimeBy(halfMs)
            testScheduler.runCurrent()
            if (halfMs < durationMs) {
                assertTrue("Expected mid-fade-out gain in (0, 1) for ${durationMs}ms, got ${player.volume}", player.volume in 0.01f..0.95f)
                assertEquals(pausesBefore, player.pauseCalls)
            }

            testScheduler.advanceTimeBy(durationMs.toLong())
            testScheduler.runCurrent()
            assertEquals(PlayPauseFadePhase.IDLE, controller.currentPhase)
            assertEquals(pausesBefore + 1, player.pauseCalls)
            assertFalse(player.isPlaying)
            assertEquals("Volume must restore cleanly to unity after pause", 1f, player.volume, 1e-5f)
            assertEquals("Volume must hit 0f before pause", 0f, player.volumeAtLastPause, 1e-5f)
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
            settingsProvider = { PlaybackSettings(playPauseFadeEnabled = true, playPauseFadeDurationMs = 200) },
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

        // Audio now becomes STATE_READY and starts playing -> full 200ms fade-in begins now
        player.becomeReadyAndPlaying()
        controller.onPlaybackStateChanged(player.proxy, Player.STATE_READY)
        controller.onIsPlayingChanged(player.proxy, true)
        assertEquals(PlayPauseFadePhase.FADING_IN, controller.currentPhase)
        assertEquals(0f, player.volume, 1e-5f)

        testScheduler.advanceTimeBy(100L)
        testScheduler.runCurrent()
        assertTrue("Halfway through post-buffer fade-in must be mid-ramp, got ${player.volume}", player.volume in 0.4f..0.9f)

        testScheduler.advanceTimeBy(120L)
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
            settingsProvider = { PlaybackSettings(playPauseFadeEnabled = true, playPauseFadeDurationMs = 200) },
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

        // Start play -> advance halfway (200ms)
        controller.requestPlay(player.proxy) { player.play() }
        testScheduler.advanceTimeBy(200L)
        testScheduler.runCurrent()
        val gainAtMidFadeIn = player.volume
        assertTrue("Mid-fade-in gain should be partial: $gainAtMidFadeIn", gainAtMidFadeIn in 0.4f..0.95f)

        // Pause mid-fade-in -> must start fading out from exact current gain (no jump up to 1f!)
        player.volumeHistory.clear()
        controller.requestPause(player.proxy)
        assertEquals(PlayPauseFadePhase.FADING_OUT, controller.currentPhase)
        assertTrue(
            "Reversing fade-in to fade-out must never spike above live gain $gainAtMidFadeIn",
            player.volumeHistory.all { it <= gainAtMidFadeIn + 1e-4f },
        )

        // Advance partway through fade-out, then reverse back to Play!
        testScheduler.advanceTimeBy(80L)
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
                }
                testScheduler.advanceTimeBy(25L + (idx % 3) * 15L)
                testScheduler.runCurrent()
            }

            testScheduler.advanceTimeBy(1_000L)
            testScheduler.runCurrent()

            val expectPlaying = (totalClicks % 2) == 1
            assertEquals(PlayPauseFadePhase.IDLE, controller.currentPhase)
            assertEquals("Final playing state after $totalClicks rapid toggles", expectPlaying, player.isPlaying)
            assertEquals("Final volume must never remain stuck muted", 1f, player.volume, 1e-5f)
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

            // Begin a 500ms pause fade-out, advance 100ms, then headphones unplug / focus lost!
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

            // Advancing time must never issue stale pause/volume writes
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

        // Simulate transient audio focus loss: ExoPlayer stops playing while playWhenReady stays true.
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
        var settings = PlaybackSettings(playPauseFadeEnabled = true, playPauseFadeDurationMs = 200, directBypass = true)
        val player = FakeFadePlayer(initialState = Player.STATE_READY, initialPlaying = false)
        val compositor = PlayerGainCompositor()
        val controller = PlayPauseFadeController(
            scope = backgroundScope,
            elapsedRealtimeMsProvider = { testScheduler.currentTime },
            settingsProvider = { settings },
            shouldBypassExternal = { externalBypass },
            applyPlayPauseGain = { p, g -> compositor.setPlayPauseFadeGain(p, g) },
        )

        // Direct bypass active
        controller.requestPlay(player.proxy) { player.play() }
        assertEquals(PlayPauseFadePhase.IDLE, controller.currentPhase)
        assertTrue(player.isPlaying)
        assertEquals(0, player.volumeWriteCount)

        controller.requestPause(player.proxy)
        assertEquals(PlayPauseFadePhase.IDLE, controller.currentPhase)
        assertFalse(player.isPlaying)
        assertEquals(0, player.volumeWriteCount)

        // Direct bypass off, but DoP / DELEGATED_DRM / supportsDsp=false external bypass active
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

        // During pause fade-out, forwarding player reports immediate paused intent to MediaSession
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
        assertEquals(PlayPauseFadePhase.IDLE, controller.currentPhase)
        assertFalse(player.isPlaying)
        assertEquals(0f, player.volumeAtLastPause, 1e-5f)
        assertEquals(1f, player.volume, 1e-5f)
    }

    @Test
    fun bypassPolicyGatesDirectBypassDopBitPerfectAndDelegatedDrmOrNonDspSources() {
        val normal = PlaybackSettings(playPauseFadeEnabled = true, directBypass = false)
        assertFalse(
            PlayPauseFadeBypassPolicy.shouldBypass(
                settings = normal,
                sourceCapabilities = SourceCapabilities.PLUGIN_DEFAULT,
                activeDsdDeliveryMode = DsdDeliveryMode.NONE,
                isDopAllowedNow = false,
                activeMixerStatus = MixerNegotiationStatus.DEFAULT_MIXER,
            ),
        )
        assertTrue(
            PlayPauseFadeBypassPolicy.shouldBypass(
                settings = normal.copy(directBypass = true),
                sourceCapabilities = SourceCapabilities.PLUGIN_DEFAULT,
                activeDsdDeliveryMode = DsdDeliveryMode.NONE,
                isDopAllowedNow = false,
                activeMixerStatus = MixerNegotiationStatus.DEFAULT_MIXER,
            ),
        )
        assertTrue(
            PlayPauseFadeBypassPolicy.shouldBypass(
                settings = normal,
                sourceCapabilities = SourceCapabilities.PLUGIN_DEFAULT,
                activeDsdDeliveryMode = DsdDeliveryMode.DOP,
                isDopAllowedNow = false,
                activeMixerStatus = MixerNegotiationStatus.DEFAULT_MIXER,
            ),
        )
        assertTrue(
            PlayPauseFadeBypassPolicy.shouldBypass(
                settings = normal,
                sourceCapabilities = SourceCapabilities.PLUGIN_DEFAULT,
                activeDsdDeliveryMode = DsdDeliveryMode.NONE,
                isDopAllowedNow = false,
                activeMixerStatus = MixerNegotiationStatus.BIT_PERFECT_ACTIVE,
            ),
        )
        assertTrue(
            PlayPauseFadeBypassPolicy.shouldBypass(
                settings = normal,
                sourceCapabilities = SourceCapabilities.DELEGATED_DRM_DEFAULT,
                activeDsdDeliveryMode = DsdDeliveryMode.NONE,
                isDopAllowedNow = false,
                activeMixerStatus = MixerNegotiationStatus.DEFAULT_MIXER,
            ),
        )
        assertTrue(
            PlayPauseFadeBypassPolicy.shouldBypass(
                settings = normal,
                sourceCapabilities = SourceCapabilities.PLUGIN_DEFAULT.copy(supportsDsp = false),
                activeDsdDeliveryMode = DsdDeliveryMode.NONE,
                isDopAllowedNow = false,
                activeMixerStatus = MixerNegotiationStatus.DEFAULT_MIXER,
            ),
        )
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
