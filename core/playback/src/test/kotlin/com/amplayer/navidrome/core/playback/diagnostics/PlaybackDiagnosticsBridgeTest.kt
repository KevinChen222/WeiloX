package com.amplayer.navidrome.core.playback.diagnostics

import com.amplayer.navidrome.core.common.diagnostics.DiagnosticsGate
import com.amplayer.navidrome.core.model.PlaybackQueueItem
import com.amplayer.navidrome.core.model.PlaybackQueueSnapshot
import com.amplayer.navidrome.core.model.QueueSection
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.playback.PlaybackAudioDecoderMode
import com.amplayer.navidrome.core.playback.PlaybackAudioTelemetry
import com.amplayer.navidrome.core.playback.PlaybackUiState
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.source.PluginDiagnosticFailureSummary
import com.amplayer.navidrome.core.source.PluginErrorCode
import kotlinx.collections.immutable.persistentListOf
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class PlaybackDiagnosticsBridgeTest {

    @Before
    fun setUp() {
        DiagnosticsGate.reset()
        PlaybackDiagnosticsBridge.reset()
    }

    @After
    fun tearDown() {
        DiagnosticsGate.reset()
        PlaybackDiagnosticsBridge.reset()
    }

    private fun sampleState(
        errorPluginCode: PluginErrorCode? = null,
        errorMessage: String? = null,
    ): PlaybackUiState {
        val song = Song(
            id = "song-1",
            serverId = ServerId("srv-1"),
            title = "Track One",
            displayArtist = "Artist One",
            albumTitle = "Album One",
            durationMs = 240_000L,
        )
        val item = PlaybackQueueItem(
            queueItemId = "q-101",
            song = song,
            section = QueueSection.CONTINUATION,
            originalIndex = 0,
        )
        return PlaybackUiState(
            currentSong = song,
            isPlaying = true,
            isBuffering = false,
            queueSnapshot = PlaybackQueueSnapshot(
                items = persistentListOf(item),
                currentIndex = 0,
            ),
            audioTelemetry = PlaybackAudioTelemetry(
                queueItemId = "q-101",
                decoderMode = PlaybackAudioDecoderMode.FFMPEG,
                xRunCount = 2,
                resolvedQualityTier = AudioQualityTier.LOSSLESS,
            ),
            errorMessage = errorMessage,
            errorPluginCode = errorPluginCode,
        )
    }

    @Test
    fun `recording is a no-op when gate is zero or unrelated bit is active`() {
        PlaybackDiagnosticsBridge.recordState(sampleState(), nowMonoNanos = 100L)
        DiagnosticsGate.enable(DiagnosticsGate.BIT_GLASS_BACKDROP or DiagnosticsGate.BIT_ARTWORK_COVER)
        PlaybackDiagnosticsBridge.recordState(
            sampleState(errorPluginCode = PluginErrorCode.AUTH_EXPIRED, errorMessage = "Expired"),
            nowMonoNanos = 200L,
        )
        PlaybackDiagnosticsBridge.recordFailureCode("NETWORK_OFFLINE", nowMonoNanos = 300L)

        val snap = PlaybackDiagnosticsBridge.snapshot()
        assertNull(snap.queueItemId)
        assertEquals(-1, snap.queueIndex)
        assertEquals(0, snap.queueSize)
        assertFalse(snap.isPlaying)
        assertFalse(snap.isBuffering)
        assertNull(snap.decoderMode)
        assertNull(snap.xRunCount)
        assertNull(snap.resolvedQualityTier)
        assertNull(snap.errorCode)
        assertEquals(0L, snap.updatedMonoNanos)
    }

    @Test
    fun `extracts and records playback telemetry and failure code when BIT_PLAYBACK is enabled`() {
        DiagnosticsGate.enable(DiagnosticsGate.BIT_PLAYBACK)

        val summary = PluginDiagnosticFailureSummary(
            timestampEpochMs = 1_000L,
            pluginId = "plugin:demo",
            phase = "SOURCE",
            failureKind = "NETWORK_OFFLINE",
            media3ErrorCode = 2001,
            media3ErrorCodeName = "ERROR_CODE_IO_NETWORK_CONNECTION_FAILED",
            summaryMessage = "Offline",
        )
        PlaybackDiagnosticsBridge.recordState(
            state = sampleState(errorMessage = "Offline"),
            failureSummary = summary,
            nowMonoNanos = 5_000L,
        )

        val snap = PlaybackDiagnosticsBridge.snapshot()
        assertEquals("q-101", snap.queueItemId)
        assertEquals(0, snap.queueIndex)
        assertEquals(1, snap.queueSize)
        assertTrue(snap.isPlaying)
        assertFalse(snap.isBuffering)
        assertEquals("FFMPEG", snap.decoderMode)
        assertEquals(2, snap.xRunCount)
        assertEquals("LOSSLESS", snap.resolvedQualityTier)
        assertEquals("ERROR_CODE_IO_NETWORK_CONNECTION_FAILED", snap.errorCode)
        assertEquals(5_000L, snap.updatedMonoNanos)

        PlaybackDiagnosticsBridge.recordState(
            state = sampleState(errorPluginCode = PluginErrorCode.RATE_LIMITED, errorMessage = "429"),
            nowMonoNanos = 6_000L,
        )
        assertEquals("RATE_LIMITED", PlaybackDiagnosticsBridge.snapshot().errorCode)

        PlaybackDiagnosticsBridge.reset()
        val cleared = PlaybackDiagnosticsBridge.snapshot()
        assertNull(cleared.queueItemId)
        assertEquals(-1, cleared.queueIndex)
        assertNull(cleared.errorCode)
    }
}
