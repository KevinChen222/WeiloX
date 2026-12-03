package com.amplayer.navidrome.ui.player

import android.media.AudioDeviceInfo
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.playback.PlaybackAudioInput
import com.amplayer.navidrome.core.playback.PlaybackAudioOutput
import com.amplayer.navidrome.core.playback.PlaybackAudioSourceKind
import com.amplayer.navidrome.core.playback.PlaybackAudioTelemetry
import com.amplayer.navidrome.core.playback.PlaybackOutputDevice
import com.amplayer.navidrome.core.playback.PlaybackPcmChanges
import com.amplayer.navidrome.core.playback.PlaybackPcmEncoding
import com.amplayer.navidrome.core.playback.PlaybackUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class SignalPathRowsTest {
    private val source = Song(
        id = "track", serverId = ServerId("server"), title = "Track", displayArtist = "Artist",
        suffix = "flac", samplingRateHz = 192_000, bitDepth = 24,
    )

    @Test
    fun serverSourceHiResStaysSeparateFromObservedTranscodeAndOfflineOrigin() {
        val telemetry = PlaybackAudioTelemetry(
            queueItemId = "playing",
            input = PlaybackAudioInput(mimeType = "audio/opus", sampleRateHz = 48_000, bitrateBps = 96_000),
            isSourceOriginal = false,
            sourceKind = PlaybackAudioSourceKind.OFFLINE_DOWNLOAD,
        )
        val info = playerMediaInfo(source, track = null, sourceInput = null, telemetry = telemetry)
        val sourceRows = info.sourceRows.toMap()
        val decoderRows = info.decoderRows.toMap()
        assertEquals(listOf(R.string.signal_server_metadata), info.sourceEvidence)
        assertEquals(R.string.signal_hi_res, sourceRows[R.string.signal_source_quality]?.resource)
        assertEquals("192000 Hz", sourceRows[R.string.signal_sample_rate]?.literal)
        assertEquals("Opus", info.badgeLabel)
        assertEquals(R.string.signal_transcoded, decoderRows[R.string.signal_input]?.resource)
        assertEquals(R.string.signal_download, decoderRows[R.string.signal_input_location]?.resource)
        assertEquals("48000 Hz", decoderRows[R.string.signal_input_rate]?.literal)
        assertEquals(R.string.signal_unobserved, decoderRows[R.string.signal_decoded_pcm]?.resource)
    }

    @Test
    fun directModeExposesObservedDegradationAndHidesConfiguredSpeedAndGain() {
        val decoded = PlaybackAudioOutput(192_000, 2, PlaybackPcmEncoding.PCM_FLOAT)
        val actual = PlaybackAudioOutput(48_000, 2, PlaybackPcmEncoding.PCM_16_BIT)
        val changes = PlaybackPcmChanges.between(decoded, actual)
        val processing = signalPathProcessingRows(PlaybackUiState(directBypass = true, playbackSpeed = 2f), -4.0, changes).toMap()
        assertEquals(R.string.signal_enabled, processing[R.string.signal_direct]?.resource)
        assertEquals(R.string.signal_rate_changed, processing[R.string.signal_resampling]?.resource)
        assertFalse(R.string.signal_gain_applied in processing)
        assertFalse(R.string.signal_speed in processing)
        val track = signalPathOutputRows(actual, changes).toMap()
        assertEquals("PCM 16 bit", track[R.string.signal_write_format]?.literal)
        assertEquals(R.string.signal_precision_reduced, track[R.string.signal_precision]?.resource)
    }

    @Test
    fun aRoutedDeviceCanIdentifyUsbButAndroidDoesNotProvideFinalFormatOrBluetoothCodec() {
        val unknown = signalPathRouteRows(null).toMap()
        val usb = signalPathRouteRows(PlaybackOutputDevice(AudioDeviceInfo.TYPE_USB_DEVICE, "DAC model")).toMap()
        val bluetooth = signalPathRouteRows(PlaybackOutputDevice(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, "Headphones")).toMap()
        assertEquals(R.string.signal_unobserved, unknown[R.string.signal_device]?.resource)
        assertEquals(R.string.signal_usb, usb[R.string.signal_device]?.resource)
        assertEquals("DAC model", usb[R.string.signal_device_name]?.literal)
        assertEquals(R.string.signal_system_unavailable, usb[R.string.signal_hardware_format]?.resource)
        assertEquals(R.string.signal_system_unavailable, bluetooth[R.string.signal_bt_codec]?.resource)
    }
}
