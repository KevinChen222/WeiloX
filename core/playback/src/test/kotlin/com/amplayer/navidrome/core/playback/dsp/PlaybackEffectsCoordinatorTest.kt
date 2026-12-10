package com.amplayer.navidrome.core.playback.dsp

import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.amplayer.navidrome.core.model.PlaybackQueueItem
import com.amplayer.navidrome.core.model.PlaybackQueueSnapshot
import com.amplayer.navidrome.core.model.QueueSection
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
                    "getCurrentPosition" -> positionMs
                    "getPlayerError" -> null
                    "getPlaybackParameters" -> parameters
                    "setPlaybackParameters" -> Unit.also { parameters = args[0] as PlaybackParameters }
                    "getVolume" -> volume
                    "setVolume" -> Unit.also { volume = args[0] as Float }
                    "prepare" -> Unit.also { parametersAtPrepare = parameters }
                    "setMediaItem", "play" -> Unit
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
