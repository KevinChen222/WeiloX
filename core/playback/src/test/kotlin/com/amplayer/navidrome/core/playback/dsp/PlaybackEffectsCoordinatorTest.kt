package com.amplayer.navidrome.core.playback.dsp

import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.amplayer.navidrome.core.model.PlaybackQueueItem
import com.amplayer.navidrome.core.model.PlaybackQueueSnapshot
import com.amplayer.navidrome.core.model.QueueSection
import com.amplayer.navidrome.core.model.RepeatMode
import com.amplayer.navidrome.core.model.ReplayGainInfo
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.playback.PlaybackSettings
import com.amplayer.navidrome.core.playback.PlayerAudioChain
import com.amplayer.navidrome.core.playback.timer.SleepTimerState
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
class PlaybackEffectsCoordinatorTest {
    @Test
    fun directCancelsOverlapAndRestoresDspSettingsAfterExit() = runTest {
        val sessions = mutableListOf<Pair<String, Int>>()
        val eq = AudioEffectsManager(object : AudioEffectSessionBroadcaster {
            override fun openSession(audioSessionId: Int) { sessions += "open" to audioSessionId }
            override fun closeSession(audioSessionId: Int) { sessions += "close" to audioSessionId }
        }, hardwareFactory = { null })
        val effects = PlaybackEffectsCoordinator(backgroundScope, eq)
        val primary = TestPlayer()
        val secondary = TestPlayer()
        var secondaryCreations = 0
        val snapshot = PlaybackQueueSnapshot(items = persistentListOf(item(0, -6.0), item(1, -12.0)), currentIndex = 0)
        val normal = PlaybackSettings(crossfadeDurationSec = 4, playbackSpeed = 1.5f, lockPitch = false, replayGainPreAmpDb = 1.0)
        effects.updateSettings(normal, snapshot)
        effects.attach(primary.chain, { secondary.chain.also { secondaryCreations++ } }, snapshot)
        fun startFade() {
            effects.maybeCrossfade(snapshot, 3_000, { MediaItem.Builder().setMediaId(it).build() }, { true }) { _, _ ->
                error("Unexpected primary promotion")
            }
            testScheduler.runCurrent()
        }
        startFade()
        assertEquals(1, secondaryCreations)
        assertEquals(PlaybackParameters(1.5f, 1.5f), secondary.parametersAtPrepare)
        assertEquals(-5.0, primary.chain.replayGain.currentAppliedGainDb!!, 1e-6)
        assertEquals(-11.0, secondary.chain.replayGain.currentAppliedGainDb!!, 1e-6)
        val changedSpeed = PlaybackParameters(1.25f, 1f)
        effects.onPlaybackParametersChanged(changedSpeed)
        assertEquals(changedSpeed, secondary.parameters)

        effects.updateSettings(normal.copy(directBypass = true), snapshot)
        assertTrue(secondary.released)
        assertEquals(PlaybackParameters.DEFAULT, primary.parameters)
        assertNull(effects.appliedReplayGainDb)
        assertEquals(1.0, primary.chain.replayGain.currentLinearGain, 0.0)
        assertEquals(C.AUDIO_SESSION_ID_UNSET, primary.sessionChange)
        effects.onAudioSessionIdChanged(45)
        effects.onPlaybackParametersChanged(changedSpeed)
        effects.onFocusRecovered()
        effects.setSleepTimerVolume(0.2f)
        assertEquals(1f, primary.volume, 0f)
        assertEquals(PlaybackParameters.DEFAULT, primary.parameters)
        assertEquals(listOf("open" to 42, "close" to 42), sessions)
        startFade()
        assertEquals(1, secondaryCreations)

        effects.updateSettings(normal, snapshot)
        assertEquals(PlaybackParameters(1.5f, 1.5f), primary.parameters)
        assertEquals(-5.0, effects.appliedReplayGainDb!!, 1e-6)
        assertEquals(listOf("open" to 42, "close" to 42, "open" to 45), sessions)
        effects.onSleepTimerChanged(SleepTimerState(isFadingOut = true))
        startFade()
        assertEquals(1, secondaryCreations)
        effects.detach()
    }

    @Test
    fun staleTransitionRestoresVolumeWithoutHandoffAndFailedPrepareDoesNotRetryEachTick() = runTest {
        val eq = AudioEffectsManager(object : AudioEffectSessionBroadcaster {
            override fun openSession(audioSessionId: Int) = Unit
            override fun closeSession(audioSessionId: Int) = Unit
        }, hardwareFactory = { null })
        val effects = PlaybackEffectsCoordinator(backgroundScope, eq)
        val primary = TestPlayer()
        var secondary = TestPlayer()
        var attempts = 0
        var current = true
        val promotions = mutableListOf<Pair<String, PlayerAudioChain>>()
        val snapshot = PlaybackQueueSnapshot(items = persistentListOf(item(0, -6.0), item(1, -12.0)), currentIndex = 0)
        effects.updateSettings(PlaybackSettings(crossfadeDurationSec = 4), snapshot)
        effects.attach(primary.chain, { secondary.chain.also { attempts++ } }, snapshot)

        fun start() {
            effects.maybeCrossfade(snapshot, 3_000, { MediaItem.Builder().setMediaId(it).build() }, { current }) { transition, promoted ->
                promotions += transition.nextId to promoted
                true
            }
            testScheduler.runCurrent()
        }
        fun frame(positionMs: Long) {
            primary.positionMs = positionMs
            testScheduler.advanceTimeBy(40L)
            testScheduler.runCurrent()
        }

        start()
        frame(1_000L)
        assertTrue(primary.volume < 1f)
        current = false
        frame(3_000L)
        assertTrue(promotions.isEmpty())
        assertTrue(secondary.released)
        assertEquals(1f, primary.volume, 0f)

        current = true
        secondary = TestPlayer().apply { playing = false }
        start()
        assertTrue(secondary.hasListener)
        primary.positionMs = 5_800L
        testScheduler.advanceTimeBy(2_700L)
        testScheduler.runCurrent()
        assertTrue(secondary.released)
        assertTrue(!secondary.hasListener)
        start()
        assertEquals(2, attempts)

        effects.resetCrossfadeAttempt()
        secondary = TestPlayer().apply {
            playing = false
            positionMs = 2_500L
        }
        start()
        secondary.finishPreparing()
        testScheduler.runCurrent()
        frame(8_780L)
        assertEquals(1, promotions.size)
        assertEquals("item-1", promotions.single().first)
        assertSame(secondary.chain, promotions.single().second)
        assertFalse("Promoted secondary must stay alive without release", secondary.released)
        assertFalse("Secondary listener must be removed before promotion", secondary.hasListener)
        assertEquals("Outgoing primary must stay silent at 0f on promotion", 0f, primary.volume, 0f)
        assertEquals("Promoted secondary must reach full volume", 1f, secondary.volume, 0f)
        effects.promotePrimary(promotions.single().second)
        effects.detach()
    }

    @Test
    fun standbyPrewarmPreparesSilentlyReusesSecondaryAtFadeWindowAndSupportsImmediateClaim() = runTest {
        val eq = AudioEffectsManager(object : AudioEffectSessionBroadcaster {
            override fun openSession(audioSessionId: Int) = Unit
            override fun closeSession(audioSessionId: Int) = Unit
        }, hardwareFactory = { null })
        val effects = PlaybackEffectsCoordinator(
            scope = backgroundScope,
            sessionEffects = eq,
            elapsedRealtimeMsProvider = { testScheduler.currentTime },
        )
        val primary = TestPlayer().apply { positionMs = 172_000L }
        val secondary = TestPlayer().apply {
            playing = false
            autoStartOnPlay = true
        }
        var creations = 0
        val rampCompletions = mutableListOf<PlayerAudioChain>()
        val snapshot = PlaybackQueueSnapshot(
            items = persistentListOf(item(0, -4.0), item(1, -8.0)),
            currentIndex = 0,
        )
        effects.updateSettings(PlaybackSettings(crossfadeDurationSec = 3), snapshot)
        effects.attach(primary.chain, { secondary.chain.also { creations++ } }, snapshot)

        fun evaluate(remainingMs: Long): Long? = effects.maybeCrossfade(
            snapshot = snapshot,
            remainingMs = remainingMs,
            trackDurationMs = 180_000L,
            mediaItemForId = { MediaItem.Builder().setMediaId(it).build() },
            isStillCurrent = { true },
            onComplete = { _, promoted ->
                rampCompletions += promoted
                true
            },
        )

        // 8s remaining (3s fade + 2.5s standby prewarm = 5.5s threshold) -> sleep 2.5s, 0 secondaries
        assertEquals(2_500L, evaluate(8_000L))
        assertEquals(0, creations)

        // 5.5s remaining -> standby secondary silently pre-prepared, sleep 2.5s until exact 3s fade window
        primary.positionMs = 174_500L
        assertEquals(2_500L, evaluate(5_500L))
        assertEquals(1, creations)
        assertEquals(1, secondary.prepareCalls)
        assertEquals(0, secondary.playCalls)
        assertFalse(secondary.playWhenReady)
        assertEquals(0f, secondary.volume, 0f)

        // Exact 3.0s fade window -> reuses already-prepared standby without re-preparing
        primary.positionMs = 177_000L
        assertNull(evaluate(3_000L))
        testScheduler.runCurrent()
        assertEquals(1, creations)
        assertEquals("Standby secondary must be reused without second prepare()", 1, secondary.prepareCalls)
        assertEquals(1, secondary.playCalls)
        assertTrue(secondary.playing)

        // Advance 2s into the 3s crossfade (secondary has played 2_000ms of next track's intro)
        primary.positionMs = 179_000L
        secondary.positionMs = 2_000L
        testScheduler.advanceTimeBy(2_000L)
        testScheduler.runCurrent()
        assertTrue(primary.volume in 0.01f..0.99f)
        assertTrue(secondary.volume in 0.01f..0.99f)

        // Simulate early primary EOF claiming immediate promotion at 2_000ms
        val claimed = effects.claimCrossfadeForImmediatePromotion(
            targetNextId = "item-1",
            allowStandbyAtZero = false,
        )
        assertNotNull(claimed)
        assertSame(secondary.chain, claimed!!.promotedChain)
        assertEquals(0f, primary.volume, 0f)
        assertEquals(1f, secondary.volume, 0f)
        assertEquals(2_000L, secondary.positionMs)
        assertFalse(secondary.released)

        // Advancing past the original ramp duration must never double-promote or release secondary
        testScheduler.advanceTimeBy(2_000L)
        testScheduler.runCurrent()
        assertTrue(rampCompletions.isEmpty())
        assertFalse(secondary.released)
        effects.promotePrimary(claimed.promotedChain)
        effects.detach()
    }

    @Test
    fun resolveNextCrossfadeQueueIndex_supportsLinearAndRepeatAllWrapAround() {
        val threeItems = persistentListOf(item(0, 0.0), item(1, 0.0), item(2, 0.0))
        assertEquals(
            1,
            PlaybackEffectsCoordinator.resolveNextCrossfadeQueueIndex(
                PlaybackQueueSnapshot(items = threeItems, currentIndex = 0, repeatMode = RepeatMode.OFF),
            ),
        )
        assertNull(
            PlaybackEffectsCoordinator.resolveNextCrossfadeQueueIndex(
                PlaybackQueueSnapshot(items = threeItems, currentIndex = 2, repeatMode = RepeatMode.OFF),
            ),
        )
        assertEquals(
            0,
            PlaybackEffectsCoordinator.resolveNextCrossfadeQueueIndex(
                PlaybackQueueSnapshot(items = threeItems, currentIndex = 2, repeatMode = RepeatMode.ALL),
            ),
        )
        assertNull(
            PlaybackEffectsCoordinator.resolveNextCrossfadeQueueIndex(
                PlaybackQueueSnapshot(items = threeItems, currentIndex = 0, repeatMode = RepeatMode.ONE),
            ),
        )
        assertNull(
            PlaybackEffectsCoordinator.resolveNextCrossfadeQueueIndex(
                PlaybackQueueSnapshot(items = persistentListOf(item(0, 0.0)), currentIndex = 0, repeatMode = RepeatMode.ALL),
            ),
        )
    }

    private fun item(index: Int, gainDb: Double) = PlaybackQueueItem(
        queueItemId = "item-$index",
        song = Song(
            id = "song-$index",
            serverId = ServerId("server"),
            title = "Song $index",
            displayArtist = "Artist",
            replayGain = ReplayGainInfo(trackGainDb = gainDb),
        ),
        section = if (index == 0) QueueSection.CURRENT else QueueSection.CONTINUATION,
        originalIndex = index,
    )

    private class TestPlayer {
        var parameters = PlaybackParameters.DEFAULT
        var parametersAtPrepare: PlaybackParameters? = null
        var playing = true
        var playWhenReady = true
        var playbackState = Player.STATE_READY
        var autoStartOnPlay = false
        var prepareCalls = 0
        var playCalls = 0
        var positionMs = 0L
        var volume = 1f
        var sessionChange: Int? = null
        var released = false
        private var listener: Player.Listener? = null
        val hasListener: Boolean get() = listener != null

        fun finishPreparing() {
            playing = true
            listener?.onIsPlayingChanged(true)
        }

        val chain = PlayerAudioChain(
            Proxy.newProxyInstance(ExoPlayer::class.java.classLoader, arrayOf(ExoPlayer::class.java)) { _, method, args ->
                when (method.name) {
                    "getAudioSessionId" -> 42
                    "setAudioSessionId" -> Unit.also { sessionChange = args[0] as Int }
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
                    "prepare" -> Unit.also {
                        prepareCalls++
                        parametersAtPrepare = parameters
                    }
                    "setMediaItem" -> Unit
                    "play" -> Unit.also {
                        playCalls++
                        playWhenReady = true
                        if (autoStartOnPlay) playing = true
                    }
                    "addListener" -> Unit.also { listener = args[0] as Player.Listener }
                    "removeListener" -> Unit.also {
                        check(!released && listener === args[0])
                        listener = null
                    }
                    "release" -> Unit.also {
                        check(listener == null)
                        released = true
                    }
                    else -> error("Unexpected player call: ${method.name}")
                }
            } as ExoPlayer,
            ReplayGainAudioProcessor(),
        )
    }
}
