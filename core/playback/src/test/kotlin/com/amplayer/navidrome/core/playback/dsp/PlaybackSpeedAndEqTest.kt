package com.amplayer.navidrome.core.playback.dsp

import androidx.media3.common.C
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackSpeedAndEqTest {

    @Test
    fun playbackSpeedConfig_clampsAndQuantizesIn005Steps() {
        assertEquals(0.5f, PlaybackSpeedConfig.sanitizeSpeed(0.1f), 1e-4f)
        assertEquals(2.5f, PlaybackSpeedConfig.sanitizeSpeed(2.5f), 1e-4f)
        assertEquals(3.0f, PlaybackSpeedConfig.sanitizeSpeed(3.0f), 1e-4f)
        assertEquals(3.0f, PlaybackSpeedConfig.sanitizeSpeed(3.5f), 1e-4f)
        assertEquals(1.25f, PlaybackSpeedConfig.sanitizeSpeed(1.24f), 1e-4f)
        assertEquals(1.30f, PlaybackSpeedConfig.sanitizeSpeed(1.28f), 1e-4f)
        assertEquals(1.0f, PlaybackSpeedConfig.sanitizeSpeed(Float.NaN), 1e-4f)
    }

    @Test
    fun playbackSpeedConfig_lockPitchVsVinylLinkedPitch() {
        val locked = PlaybackSpeedConfig(speed = 1.5f, lockPitch = true).toPlaybackParameters()
        assertEquals(1.5f, locked.speed, 1e-4f)
        assertEquals(1.0f, locked.pitch, 1e-4f)

        val vinyl = PlaybackSpeedConfig(speed = 1.5f, lockPitch = false).toPlaybackParameters()
        assertEquals(1.5f, vinyl.speed, 1e-4f)
        assertEquals(1.5f, vinyl.pitch, 1e-4f)
    }

    @Test
    fun audioEffectsManager_broadcastsOpenCloseSessionsAndAppliesPresetsAndCustomBands() {
        val openedSessions = mutableListOf<Int>()
        val closedSessions = mutableListOf<Int>()
        val broadcaster = object : AudioEffectSessionBroadcaster {
            override fun openSession(audioSessionId: Int) {
                openedSessions.add(audioSessionId)
            }

            override fun closeSession(audioSessionId: Int) {
                closedSessions.add(audioSessionId)
            }
        }

        val fakeBackends = mutableListOf<FakeEqBackend>()
        val manager = AudioEffectsManager(
            sessionBroadcaster = broadcaster,
            hardwareFactory = { FakeEqBackend().also { fakeBackends.add(it) } },
        )

        // Attach audio session 42 -> broadcasts OPEN and binds hardware
        manager.onAudioSessionIdChanged(42)
        assertEquals(listOf(42), openedSessions)
        assertTrue(closedSessions.isEmpty())
        assertTrue(manager.state.value.isHardwareAttached)
        assertEquals(42, manager.state.value.audioSessionId)
        assertEquals(5, manager.state.value.bands.size)

        // Enable EQ and choose BASS_BOOST preset
        manager.setEnabled(true)
        manager.selectPreset(EqPreset.BASS_BOOST)
        val backend = fakeBackends.first()
        assertTrue(backend.isEqEnabled)
        assertEquals(EqPreset.BASS_BOOST, manager.state.value.preset)
        assertEquals(EqPreset.BASS_BOOST.bandLevelsMb, backend.levels.toList())

        // Adjust band 2 manually -> switches to CUSTOM & clamps out-of-range gain
        manager.setBandLevel(bandIndex = 2, levelMb = 5000)
        assertEquals(EqPreset.CUSTOM, manager.state.value.preset)
        assertEquals(1500, manager.state.value.bands[2].levelMb)
        assertEquals(1500, backend.levels[2])

        // Session change closes 42 and opens 99 while preserving user EQ config
        manager.onAudioSessionIdChanged(99)
        assertEquals(listOf(42, 99), openedSessions)
        assertEquals(listOf(42), closedSessions)
        assertTrue(backend.released)
        assertEquals(2, fakeBackends.size)
        assertTrue(fakeBackends[1].isEqEnabled)
        assertEquals(1500, fakeBackends[1].levels[2])

        // Release closes 99 and detaches hardware
        manager.release()
        assertEquals(listOf(42, 99), closedSessions)
        assertTrue(fakeBackends[1].released)
        assertFalse(manager.state.value.isHardwareAttached)
        assertEquals(C.AUDIO_SESSION_ID_UNSET, manager.state.value.audioSessionId)
    }

    @Test
    fun directClosesEffectsAndNeverAdvertisesItsSession() {
        val events = mutableListOf<String>()
        val backends = mutableListOf<FakeEqBackend>()
        val manager = AudioEffectsManager(
            sessionBroadcaster = object : AudioEffectSessionBroadcaster {
                override fun openSession(audioSessionId: Int) { events += "open $audioSessionId" }
                override fun closeSession(audioSessionId: Int) { events += "close $audioSessionId" }
            },
            hardwareFactory = { FakeEqBackend().also(backends::add) },
        )
        manager.onAudioSessionIdChanged(42)
        manager.setEnabled(true)
        manager.setDirectBypass(true)
        manager.onAudioSessionIdChanged(99)
        manager.selectPreset(EqPreset.ROCK)
        assertEquals(listOf("open 42", "close 42"), events)
        assertTrue(backends.single().released)
        assertFalse(backends.single().isEqEnabled)
        assertTrue(manager.state.value.isBypassed)
        assertEquals(C.AUDIO_SESSION_ID_UNSET, manager.state.value.audioSessionId)

        manager.setDirectBypass(false)
        assertEquals(listOf("open 42", "close 42", "open 99"), events)
        assertTrue(backends.last().isEqEnabled)
        assertEquals(EqPreset.ROCK.bandLevelsMb, backends.last().levels.toList())
    }

    @Test
    fun allSixAppleMusicPresetsHaveFiveBands() {
        val standardPresets = EqPreset.entries.filter { it != EqPreset.CUSTOM }
        assertEquals(6, standardPresets.size)
        standardPresets.forEach { preset ->
            assertEquals("Preset $preset must define 5 bands", 5, preset.bandLevelsMb.size)
        }
    }

    private class FakeEqBackend : EqualizerHardwareBackend {
        override val numberOfBands: Int = 5
        override val minBandLevelMb: Int = -1500
        override val maxBandLevelMb: Int = 1500
        val levels = IntArray(5)
        var isEqEnabled: Boolean = false
        var released: Boolean = false

        override fun getCenterFreqHz(bandIndex: Int): Int =
            listOf(60, 230, 910, 3_600, 14_000)[bandIndex]

        override fun setEnabled(enabled: Boolean) {
            this.isEqEnabled = enabled
        }

        override fun setBandLevel(bandIndex: Int, levelMb: Int) {
            levels[bandIndex] = levelMb
        }

        override fun release() {
            released = true
        }
    }
}
