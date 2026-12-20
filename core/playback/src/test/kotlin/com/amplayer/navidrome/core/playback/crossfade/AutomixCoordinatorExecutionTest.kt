package com.amplayer.navidrome.core.playback.crossfade

import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.amplayer.navidrome.core.model.AudioOutputBackendPreference
import com.amplayer.navidrome.core.model.CrossfadeMode
import com.amplayer.navidrome.core.model.DspSettings
import com.amplayer.navidrome.core.model.MixerNegotiationStatus
import com.amplayer.navidrome.core.model.ParametricEqSettings
import com.amplayer.navidrome.core.model.PeqBand
import com.amplayer.navidrome.core.model.PeqFilterType
import com.amplayer.navidrome.core.model.PlaybackQueueItem
import com.amplayer.navidrome.core.model.PlaybackQueueSnapshot
import com.amplayer.navidrome.core.model.QueueSection
import com.amplayer.navidrome.core.model.RepeatMode
import com.amplayer.navidrome.core.model.ReplayGainInfo
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.TranscodeProfile
import com.amplayer.navidrome.core.playback.PlaybackSettings
import com.amplayer.navidrome.core.playback.PlayerAudioChain
import com.amplayer.navidrome.core.playback.dsp.AudioEffectSessionBroadcaster
import com.amplayer.navidrome.core.playback.dsp.AudioEffectsManager
import com.amplayer.navidrome.core.playback.dsp.AutomixOutroStatsTap
import com.amplayer.navidrome.core.playback.dsp.DspProcessorChain
import com.amplayer.navidrome.core.playback.dsp.PlaybackEffectsCoordinator
import com.amplayer.navidrome.core.playback.timer.SleepTimerMode
import com.amplayer.navidrome.core.playback.timer.SleepTimerState
import com.amplayer.navidrome.core.source.AudioQualityTier
import java.lang.reflect.Proxy
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AutomixCoordinatorExecutionTest {

    private fun createEqManager(): AudioEffectsManager = AudioEffectsManager(
        object : AudioEffectSessionBroadcaster {
            override fun openSession(audioSessionId: Int) = Unit
            override fun closeSession(audioSessionId: Int) = Unit
        },
        hardwareFactory = { null },
    )

    private fun queueItem(
        index: Int,
        albumId: String = "alb-$index",
        trackNum: Int = 1,
        songId: String = "song-$index",
        gainDb: Double = -5.0,
    ) = PlaybackQueueItem(
        queueItemId = "item-$index",
        song = Song(
            id = songId,
            serverId = ServerId("srv-1"),
            title = "Track $index",
            albumId = albumId,
            trackNumber = trackNum,
            displayArtist = "Artist",
            durationMs = 200_000L,
            replayGain = ReplayGainInfo(trackGainDb = gainDb),
        ),
        section = if (index == 0) QueueSection.CURRENT else QueueSection.CONTINUATION,
        originalIndex = index,
    )

    @Test
    fun automix_wakesOnceNearEndPrePositionsSecondaryAppliesBassSwapAndAtomicallyZerosOnPromotion() = runTest {
        val fakeAnalyzer = FakeAutomixAnalyzer(
            state = AutomixTransitionAnalysisState.Ready(
                outgoing = AutomixCueAnalysis(
                    tailDecayStartMs = 190_000L,
                    tailSilenceStartMs = 198_000L,
                    outroProfile = AutomixOutroProfile.FADE_OUT,
                ),
                incoming = AutomixCueAnalysis(
                    headSilenceEndMs = 2_480L,
                    introProfile = AutomixIntroProfile.AMBIENT_GRADUAL,
                ),
            ),
        )
        val effects = PlaybackEffectsCoordinator(
            scope = backgroundScope,
            sessionEffects = createEqManager(),
            elapsedRealtimeMsProvider = { testScheduler.currentTime },
            automixAnalyzer = fakeAnalyzer,
        )
        val primary = AutomixFakePlayer()
        val secondary = AutomixFakePlayer().apply {
            playing = false
            autoStartOnPlay = true
        }
        var secondaryCreations = 0
        val promotedChains = mutableListOf<PlayerAudioChain>()

        val userPeq = ParametricEqSettings(
            enabled = true,
            preampDb = -1.5,
            bands = listOf(PeqBand(PeqFilterType.PEAK, 1_000.0, 1.0, 4.0)),
        )
        val snapshot = PlaybackQueueSnapshot(
            items = persistentListOf(queueItem(0, gainDb = -4.0), queueItem(1, gainDb = -9.0)),
            currentIndex = 0,
        )
        effects.updateSettings(
            PlaybackSettings(
                crossfadeMode = CrossfadeMode.AUTOMIX,
                dspSettings = DspSettings(parametricEq = userPeq),
            ),
            snapshot,
        )
        effects.attach(primary.chain, { secondary.chain.also { secondaryCreations++ } }, snapshot)
        assertTrue("Primary outro stats tap should be enabled in Automix mode", primary.chain.dspChain.outroStatsTap.enabled)

        fun eval(remainingMs: Long): Long? = effects.maybeCrossfade(
            snapshot = snapshot,
            remainingMs = remainingMs,
            trackDurationMs = 200_000L,
            mediaItemForId = { MediaItem.Builder().setMediaId(it).build() },
            isStillCurrent = { true },
            onComplete = { _, promoted ->
                promotedChains += promoted
                true
            },
        )

        // 1. Far from track end (90s remaining) -> single wakeup delay to 22s lead window, ZERO probes & ZERO secondary!
        val earlyDelay = eval(90_000L)
        assertEquals(68_000L, earlyDelay)
        assertEquals(0, fakeAnalyzer.peekCalls)
        assertEquals(0, secondaryCreations)

        // 2. Inside 22s window (18s remaining): plan has 2s trailing silence + 8s overlap = 10s cutOutRemaining,
        // standby prewarm at 12.5s remaining -> sleeps 5.5s until standby prewarm without spawning secondary yet.
        primary.positionMs = 182_000L
        val waitForStandby = eval(18_000L)
        assertEquals(1, fakeAnalyzer.peekCalls)
        assertEquals(5_500L, waitForStandby)
        assertEquals(0, secondaryCreations)

        // 3. Standby prewarm at 12.5s remaining -> secondary prepared silently pre-positioned at 2_400ms (2480 - 80ms preRoll)!
        primary.positionMs = 187_500L
        val waitForCutOut = eval(12_500L)
        assertEquals(2_500L, waitForCutOut)
        assertEquals(1, secondaryCreations)
        assertEquals(1, secondary.prepareCalls)
        assertEquals(0, secondary.playCalls)
        assertFalse(secondary.playWhenReady)
        assertEquals(0f, secondary.volume, 0f)
        assertEquals(2_400L, secondary.setMediaItemStartPositionMs)
        assertEquals(-9.0, secondary.chain.replayGain.currentAppliedGainDb!!, 1e-6)

        // 4. Exact cut-out trigger at 10s remaining -> reuses standby secondary, starts overlap ramp & bass-swap!
        primary.positionMs = 190_000L
        assertNull(eval(10_000L))
        testScheduler.runCurrent()
        assertEquals(1, secondary.prepareCalls)
        assertEquals(1, secondary.playCalls)
        assertTrue(secondary.playing)

        // Initially incoming secondary bass is attenuated (-14 dB) while outgoing primary bass is near 0 dB
        assertTrue(
            "Expected incoming secondary low-end attenuated initially, got ${secondary.chain.dspChain.bassSwapStage.currentGainDb}",
            secondary.chain.dspChain.bassSwapStage.currentGainDb <= -12.0,
        )
        assertEquals(0.0, primary.chain.dspChain.bassSwapStage.currentGainDb, 0.5)

        // Advance past midpoint (6s into 8s overlap = 75% progress): outgoing primary bass is now cut, incoming restored!
        primary.positionMs = 196_000L
        testScheduler.advanceTimeBy(6_000L)
        testScheduler.runCurrent()
        assertTrue(
            "Expected outgoing primary low-end attenuated past midpoint, got ${primary.chain.dspChain.bassSwapStage.currentGainDb}",
            primary.chain.dspChain.bassSwapStage.currentGainDb <= -10.0,
        )
        assertFalse(
            "Expected incoming secondary low-end restored before promotion",
            secondary.chain.dspChain.bassSwapStage.isActive,
        )

        // Complete 8s overlap (at 198_000ms = tailSilenceStartMs, skipping 2s trailing dead air!)
        primary.positionMs = 198_100L
        testScheduler.advanceTimeBy(2_200L)
        testScheduler.runCurrent()

        assertEquals(1, promotedChains.size)
        assertSame(secondary.chain, promotedChains.single())
        assertFalse("Promoted secondary must have transient bass-swap atomically zeroed", secondary.chain.dspChain.bassSwapStage.isActive)
        assertFalse("Promoted secondary transient limiter guard must be released", secondary.chain.dspChain.limiterStage.isActive)
        assertEquals("User 32-band PEQ must remain 100% preserved on promoted primary", userPeq, secondary.chain.dspChain.settings.parametricEq)
        assertFalse("Promoted secondary must stay alive without release or seek", secondary.released)

        effects.promotePrimary(secondary.chain)
        effects.detach()
    }

    @Test
    fun strictBypassMatrix_enforcesZeroProbesAndZeroStandbyWhenPausedBitPerfectDirectPodcastRepeatOneSleepTimerOrSabr() = runTest {
        val fakeAnalyzer = FakeAutomixAnalyzer(
            state = AutomixTransitionAnalysisState.Ready(
                outgoing = AutomixCueAnalysis(tailSilenceStartMs = 195_000L, outroProfile = AutomixOutroProfile.FADE_OUT),
                incoming = AutomixCueAnalysis(headSilenceEndMs = 1_000L, introProfile = AutomixIntroProfile.AMBIENT_GRADUAL),
            ),
        )
        var activeMixer = MixerNegotiationStatus.NOT_APPLICABLE
        val effects = PlaybackEffectsCoordinator(
            scope = backgroundScope,
            sessionEffects = createEqManager(),
            automixAnalyzer = fakeAnalyzer,
            activeMixerStatusProvider = { activeMixer },
        )
        val primary = AutomixFakePlayer().apply { positionMs = 190_000L }
        var secondaryCreations = 0
        val snapshot = PlaybackQueueSnapshot(
            items = persistentListOf(queueItem(0), queueItem(1)),
            currentIndex = 0,
        )
        effects.updateSettings(PlaybackSettings(crossfadeMode = CrossfadeMode.AUTOMIX), snapshot)
        effects.attach(primary.chain, { AutomixFakePlayer().chain.also { secondaryCreations++ } }, snapshot)

        fun eval(snap: PlaybackQueueSnapshot = snapshot, preview: Boolean = false): Long? = effects.maybeCrossfade(
            snapshot = snap,
            remainingMs = 8_000L,
            trackDurationMs = 200_000L,
            mediaItemForId = { MediaItem.Builder().setMediaId(it).build() },
            isStillCurrent = { true },
            onComplete = { _, _ -> true },
            isCurrentItemPreview = preview,
        )

        // 1. Paused -> 0 probes, 0 standby
        primary.playing = false
        assertNull(eval())
        assertEquals(0, fakeAnalyzer.peekCalls)
        assertEquals(0, secondaryCreations)
        primary.playing = true

        // 2. ANDROID14_BIT_PERFECT preference -> strictly bypassed
        effects.updateSettings(
            PlaybackSettings(
                crossfadeMode = CrossfadeMode.AUTOMIX,
                outputBackendPreference = AudioOutputBackendPreference.ANDROID14_BIT_PERFECT,
            ),
            snapshot,
        )
        assertFalse(primary.chain.dspChain.outroStatsTap.enabled)
        assertNull(eval())
        assertEquals(0, fakeAnalyzer.peekCalls)
        assertEquals(0, secondaryCreations)

        // 3. Active BIT_PERFECT_ACTIVE mixer -> strictly bypassed
        effects.updateSettings(PlaybackSettings(crossfadeMode = CrossfadeMode.AUTOMIX), snapshot)
        activeMixer = MixerNegotiationStatus.BIT_PERFECT_ACTIVE
        assertNull(eval())
        assertEquals(0, fakeAnalyzer.peekCalls)
        activeMixer = MixerNegotiationStatus.NOT_APPLICABLE

        // 4. SleepTimerState.END_OF_CURRENT_TRACK -> strictly bypassed
        effects.onSleepTimerChanged(SleepTimerState(mode = SleepTimerMode.END_OF_CURRENT_TRACK))
        assertNull(eval())
        assertEquals(0, fakeAnalyzer.peekCalls)
        effects.onSleepTimerChanged(SleepTimerState())

        // 5. RepeatMode.ONE -> strictly bypassed
        assertNull(eval(snapshot.copy(repeatMode = RepeatMode.ONE)))
        assertEquals(0, fakeAnalyzer.peekCalls)

        // 6. Podcast episode (ep_) -> strictly bypassed
        val podcastSnapshot = PlaybackQueueSnapshot(
            items = persistentListOf(queueItem(0, songId = "ep_101"), queueItem(1, songId = "ep_102")),
            currentIndex = 0,
        )
        assertNull(eval(podcastSnapshot))
        assertEquals(0, fakeAnalyzer.peekCalls)

        // 7. Sequential non-shuffle same-album tracks -> strictly 0s gapless
        val albumSnapshot = PlaybackQueueSnapshot(
            items = persistentListOf(
                queueItem(0, albumId = "alb-same", trackNum = 1),
                queueItem(1, albumId = "alb-same", trackNum = 2),
            ),
            currentIndex = 0,
            isShuffleEnabled = false,
        )
        assertNull(eval(albumSnapshot))
        assertEquals(0, fakeAnalyzer.peekCalls)

        // 8. Preview clip -> strictly bypassed
        assertNull(eval(preview = true))
        assertEquals(0, fakeAnalyzer.peekCalls)

        // 9. SABR stream reported by analyzer -> falls back to 0s gapless with zero secondary
        fakeAnalyzer.state = AutomixTransitionAnalysisState.Bypassed(AutomixStreamFlags(isSabr = true))
        assertNull(eval())
        assertEquals(0, secondaryCreations)

        // 10. DRM stream with configured fallback sec = 4 -> gracefully falls back to fixed crossfade without bass-swap
        effects.updateSettings(
            PlaybackSettings(crossfadeMode = CrossfadeMode.AUTOMIX, crossfadeDurationSec = 4),
            snapshot,
        )
        fakeAnalyzer.state = AutomixTransitionAnalysisState.Bypassed(AutomixStreamFlags(isDrm = true))
        val drmWait = eval() // 8_000ms remaining vs 4s fade + 2.5s prewarm = 6.5s threshold -> 1_500ms wait
        assertEquals(1_500L, drmWait)

        effects.detach()
    }

    private class FakeAutomixAnalyzer(
        var state: AutomixTransitionAnalysisState,
    ) : AutomixTransitionAnalyzer {
        var peekCalls = 0
        var cancelCalls = 0
        var clearCalls = 0

        override fun peekOrStartAnalysis(
            transition: CrossfadeTransition,
            currentSong: Song,
            nextSong: Song,
            transcodeProfile: TranscodeProfile,
            qualityTier: AudioQualityTier?,
            currentDurationMs: Long,
            currentPositionMs: Long,
            isCurrentPreview: Boolean,
            liveOutroTap: AutomixOutroStatsTap?,
            onReady: () -> Unit,
        ): AutomixTransitionAnalysisState {
            peekCalls++
            return state
        }

        override fun cancelPending() {
            cancelCalls++
        }

        override fun clear() {
            clearCalls++
        }
    }

    private class AutomixFakePlayer {
        var parameters = PlaybackParameters.DEFAULT
        var playing = true
        var playWhenReady = true
        var playbackState = Player.STATE_READY
        var autoStartOnPlay = false
        var prepareCalls = 0
        var playCalls = 0
        var positionMs = 0L
        var volume = 1f
        var setMediaItemStartPositionMs: Long = 0L
        var released = false
        private var listener: Player.Listener? = null

        val chain = PlayerAudioChain(
            Proxy.newProxyInstance(ExoPlayer::class.java.classLoader, arrayOf(ExoPlayer::class.java)) { _, method, args ->
                when (method.name) {
                    "getAudioSessionId" -> 99
                    "setAudioSessionId" -> Unit
                    "isPlaying" -> playing
                    "getPlayWhenReady" -> playWhenReady
                    "setPlayWhenReady" -> Unit.also { playWhenReady = args[0] as Boolean }
                    "getPlaybackState" -> playbackState
                    "getCurrentPosition" -> positionMs
                    "getPlayerError" -> null
                    "getPlaybackParameters" -> parameters
                    "setPlaybackParameters" -> Unit.also { parameters = args[0] as PlaybackParameters }
                    "getVolume" -> volume
                    "setVolume" -> Unit.also { volume = args[0] as Float }
                    "prepare" -> Unit.also { prepareCalls++ }
                    "setMediaItem" -> Unit.also {
                        setMediaItemStartPositionMs = if (args != null && args.size >= 2) args[1] as Long else 0L
                    }
                    "play" -> Unit.also {
                        playCalls++
                        playWhenReady = true
                        if (autoStartOnPlay) playing = true
                    }
                    "addListener" -> Unit.also { listener = args[0] as Player.Listener }
                    "removeListener" -> Unit.also { listener = null }
                    "release" -> Unit.also { released = true }
                    else -> error("Unexpected player call: ${method.name}")
                }
            } as ExoPlayer,
            DspProcessorChain(),
        )
    }
}
