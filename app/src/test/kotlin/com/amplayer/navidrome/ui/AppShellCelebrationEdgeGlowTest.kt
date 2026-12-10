package com.amplayer.navidrome.ui

import androidx.compose.ui.graphics.Color
import com.amplayer.navidrome.core.model.AudioDeviceCategory
import com.amplayer.navidrome.core.model.MixerNegotiationStatus
import com.amplayer.navidrome.core.model.OutputBackendKind
import com.amplayer.navidrome.core.model.PlaybackQueueItem
import com.amplayer.navidrome.core.model.PlaybackQueueSnapshot
import com.amplayer.navidrome.core.model.QueueSection
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.playback.PlaybackAudioTelemetry
import com.amplayer.navidrome.core.playback.PlaybackUiState
import kotlinx.collections.immutable.persistentListOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppShellCelebrationEdgeGlowTest {
    private val song1 = Song(
        id = "s1",
        serverId = ServerId("srv-1"),
        title = "Track 1",
        displayArtist = "Artist",
    )
    private val song2 = Song(
        id = "s2",
        serverId = ServerId("srv-1"),
        title = "Track 2",
        displayArtist = "Artist",
    )

    private fun snapshotFor(queueItemId: String, song: Song) = PlaybackQueueSnapshot(
        items = persistentListOf(
            PlaybackQueueItem(
                queueItemId = queueItemId,
                song = song,
                section = QueueSection.CURRENT,
                originalIndex = 0,
            ),
        ),
        currentIndex = 0,
    )

    @Test
    fun `resolveUsbDacExclusiveHandshakeSignal classifies active, inactive, and transient null states`() {
        val bitPerfect = PlaybackUiState(
            currentSong = song1,
            queueSnapshot = snapshotFor("q1", song1),
            activeDeviceCategory = AudioDeviceCategory.USB_DAC,
            audioTelemetry = PlaybackAudioTelemetry(
                queueItemId = "q1",
                mixerStatus = MixerNegotiationStatus.BIT_PERFECT_ACTIVE,
            ),
        )
        assertEquals(true, resolveUsbDacExclusiveHandshakeSignal(bitPerfect))

        val usbExclusive = PlaybackUiState(
            currentSong = song1,
            queueSnapshot = snapshotFor("q1", song1),
            activeDeviceCategory = AudioDeviceCategory.USB_DAC,
            audioTelemetry = PlaybackAudioTelemetry(
                queueItemId = "q1",
                backendKind = OutputBackendKind.AAUDIO_MMAP_EXCLUSIVE,
                mixerStatus = MixerNegotiationStatus.DEFAULT_MIXER,
            ),
        )
        assertEquals(true, resolveUsbDacExclusiveHandshakeSignal(usbExclusive))

        val speakerExclusive = usbExclusive.copy(activeDeviceCategory = AudioDeviceCategory.SPEAKER)
        assertEquals(false, resolveUsbDacExclusiveHandshakeSignal(speakerExclusive))

        // Track skip while USB DAC remains connected has stale/null telemetry -> indeterminate (null).
        val trackSkipSkew = bitPerfect.copy(
            currentSong = song2,
            queueSnapshot = snapshotFor("q2", song2),
            audioTelemetry = PlaybackAudioTelemetry(
                queueItemId = "q1",
                mixerStatus = MixerNegotiationStatus.BIT_PERFECT_ACTIVE,
            ),
        )
        assertNull(resolveUsbDacExclusiveHandshakeSignal(trackSkipSkew))

        // Route switched to speaker with null telemetry -> explicitly inactive (false).
        val unpluggedToSpeaker = trackSkipSkew.copy(
            activeDeviceCategory = AudioDeviceCategory.SPEAKER,
            audioTelemetry = null,
        )
        assertEquals(false, resolveUsbDacExclusiveHandshakeSignal(unpluggedToSpeaker))
    }

    @Test
    fun `UsbDacHandshakeTransitionTracker preserves active state across track skips and resets on route switch`() {
        val tracker = UsbDacHandshakeTransitionTracker()
        val speakerState = PlaybackUiState(
            currentSong = song1,
            queueSnapshot = snapshotFor("q1", song1),
            activeDeviceCategory = AudioDeviceCategory.SPEAKER,
            audioTelemetry = null,
        )
        val dacTrack1 = PlaybackUiState(
            currentSong = song1,
            queueSnapshot = snapshotFor("q1", song1),
            activeDeviceCategory = AudioDeviceCategory.USB_DAC,
            audioTelemetry = PlaybackAudioTelemetry(
                queueItemId = "q1",
                mixerStatus = MixerNegotiationStatus.BIT_PERFECT_ACTIVE,
            ),
        )
        val dacTrack2Buffering = PlaybackUiState(
            currentSong = song2,
            queueSnapshot = snapshotFor("q2", song2),
            activeDeviceCategory = AudioDeviceCategory.USB_DAC,
            audioTelemetry = null,
        )
        val dacTrack2Active = dacTrack2Buffering.copy(
            audioTelemetry = PlaybackAudioTelemetry(
                queueItemId = "q2",
                mixerStatus = MixerNegotiationStatus.BIT_PERFECT_ACTIVE,
            ),
        )

        // Initial speaker state -> no pulse; connecting USB DAC Bit-Perfect -> pulses once.
        assertFalse(tracker.onState(speakerState))
        assertTrue(tracker.onState(dacTrack1))

        // Skipping to track 2 (transient null telemetry then active) must NOT re-trigger pulse.
        assertFalse(tracker.onState(dacTrack2Buffering))
        assertFalse(tracker.onState(dacTrack2Active))

        // Switching route to speaker resets active state so reconnecting USB DAC pulses again.
        assertFalse(tracker.onState(speakerState))
        assertTrue(tracker.onState(dacTrack2Active))
    }

    @Test
    fun `UsbDacHandshakeTransitionTracker does not fire spuriously on cold launch with restored USB DAC`() {
        val tracker = UsbDacHandshakeTransitionTracker()
        val restoredBuffering = PlaybackUiState(
            currentSong = song1,
            queueSnapshot = snapshotFor("q1", song1),
            activeDeviceCategory = AudioDeviceCategory.USB_DAC,
            audioTelemetry = null,
        )
        val restoredActive = restoredBuffering.copy(
            audioTelemetry = PlaybackAudioTelemetry(
                queueItemId = "q1",
                mixerStatus = MixerNegotiationStatus.BIT_PERFECT_ACTIVE,
            ),
        )
        assertFalse(tracker.onState(restoredBuffering))
        assertFalse(tracker.onState(restoredActive))
    }

    @Test
    fun `buildCelebrationEdgeGlowPalette anchors on provided accent and builds 4 smooth stops`() {
        val accent = Color(0xFFFA243C)
        val palette = buildCelebrationEdgeGlowPalette(accentColor = accent)
        assertEquals(4, palette.colors.size)
        assertEquals(accent, palette.colors.first())
    }
}
