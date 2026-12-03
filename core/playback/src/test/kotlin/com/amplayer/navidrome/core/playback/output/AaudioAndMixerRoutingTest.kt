package com.amplayer.navidrome.core.playback.output

import android.bluetooth.BluetoothCodecConfig
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import androidx.media3.common.C
import com.amplayer.navidrome.core.model.AudioDeviceCategory
import com.amplayer.navidrome.core.model.AudioOutputBackendPreference
import com.amplayer.navidrome.core.model.DspSettings
import com.amplayer.navidrome.core.model.MixerNegotiationStatus
import com.amplayer.navidrome.core.model.ParametricEqSettings
import com.amplayer.navidrome.core.model.PerDeviceAudioProfile
import com.amplayer.navidrome.core.model.PeqBand
import com.amplayer.navidrome.core.model.PeqFilterType
import com.amplayer.navidrome.core.model.ReplayGainMode
import com.amplayer.navidrome.core.playback.OutputDeviceDescriptor
import com.amplayer.navidrome.core.playback.OutputDeviceSelector
import com.amplayer.navidrome.core.playback.PlaybackSettings
import com.amplayer.navidrome.core.playback.categorizeAudioDeviceType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AaudioAndMixerRoutingTest {

    @Test
    fun aaudioRoutingDecisionFallsBackCleanlyForUnsupportedCases() {
        assertTrue(
            AaudioOutputRoutingDecision.shouldUseAaudio(
                preference = AudioOutputBackendPreference.AUTO,
                isBackendAvailable = true,
                isOffload = false,
                isTunneling = false,
                isPlaybackSpeedActive = false,
                encoding = C.ENCODING_PCM_FLOAT,
            ),
        )
        assertTrue(
            AaudioOutputRoutingDecision.shouldUseAaudio(
                preference = AudioOutputBackendPreference.ANDROID14_BIT_PERFECT,
                isBackendAvailable = true,
                isOffload = false,
                isTunneling = false,
                isPlaybackSpeedActive = false,
                encoding = C.ENCODING_PCM_24BIT,
            ),
        )
        assertFalse(
            AaudioOutputRoutingDecision.shouldUseAaudio(
                preference = AudioOutputBackendPreference.AUDIOTRACK_STANDARD,
                isBackendAvailable = true,
                isOffload = false,
                isTunneling = false,
                isPlaybackSpeedActive = false,
                encoding = C.ENCODING_PCM_16BIT,
            ),
        )
        assertFalse(
            AaudioOutputRoutingDecision.shouldUseAaudio(
                preference = AudioOutputBackendPreference.AAUDIO_LOW_LATENCY,
                isBackendAvailable = false,
                isOffload = false,
                isTunneling = false,
                isPlaybackSpeedActive = false,
                encoding = C.ENCODING_PCM_16BIT,
            ),
        )
        assertFalse(
            AaudioOutputRoutingDecision.shouldUseAaudio(
                preference = AudioOutputBackendPreference.AUTO,
                isBackendAvailable = true,
                isOffload = true,
                isTunneling = false,
                isPlaybackSpeedActive = false,
                encoding = C.ENCODING_PCM_16BIT,
            ),
        )
        assertFalse(
            AaudioOutputRoutingDecision.shouldUseAaudio(
                preference = AudioOutputBackendPreference.AUTO,
                isBackendAvailable = true,
                isOffload = false,
                isTunneling = false,
                isPlaybackSpeedActive = true,
                encoding = C.ENCODING_PCM_FLOAT,
            ),
        )
        assertFalse(
            AaudioOutputRoutingDecision.shouldUseAaudio(
                preference = AudioOutputBackendPreference.AUTO,
                isBackendAvailable = true,
                isOffload = false,
                isTunneling = false,
                isPlaybackSpeedActive = false,
                encoding = C.ENCODING_AC3,
            ),
        )
    }

    @Test
    fun android14MixerSelectorPrefersBitPerfectExactMatchThenNativeRate() {
        val candidates = listOf(
            MixerCandidate(48_000, AudioFormat.ENCODING_PCM_16BIT, AudioFormat.CHANNEL_OUT_STEREO, isBitPerfect = false),
            MixerCandidate(96_000, AudioFormat.ENCODING_PCM_24BIT_PACKED, AudioFormat.CHANNEL_OUT_STEREO, isBitPerfect = false),
            MixerCandidate(44_100, AudioFormat.ENCODING_PCM_16BIT, AudioFormat.CHANNEL_OUT_STEREO, isBitPerfect = true),
            MixerCandidate(96_000, AudioFormat.ENCODING_PCM_24BIT_PACKED, AudioFormat.CHANNEL_OUT_STEREO, isBitPerfect = true),
            MixerCandidate(96_000, AudioFormat.ENCODING_PCM_32BIT, AudioFormat.CHANNEL_OUT_STEREO, isBitPerfect = true),
        )

        val exactBitPerfect = MixerAttributeSelector.selectPreferredCandidate(
            candidates = candidates,
            targetSampleRateHz = 96_000,
            targetPcmEncoding = AudioFormat.ENCODING_PCM_24BIT_PACKED,
            preferBitPerfect = true,
        )
        assertEquals(MixerNegotiationStatus.BIT_PERFECT_ACTIVE, exactBitPerfect.status)
        assertEquals(96_000, exactBitPerfect.selectedCandidate?.sampleRateHz)
        assertEquals(AudioFormat.ENCODING_PCM_24BIT_PACKED, exactBitPerfect.selectedCandidate?.encoding)

        val nonBitPerfectNativeRate = MixerAttributeSelector.selectPreferredCandidate(
            candidates = listOf(
                MixerCandidate(48_000, AudioFormat.ENCODING_PCM_16BIT, AudioFormat.CHANNEL_OUT_STEREO, isBitPerfect = false),
                MixerCandidate(96_000, AudioFormat.ENCODING_PCM_24BIT_PACKED, AudioFormat.CHANNEL_OUT_STEREO, isBitPerfect = false),
            ),
            targetSampleRateHz = 96_000,
            targetPcmEncoding = AudioFormat.ENCODING_PCM_FLOAT,
            preferBitPerfect = true,
        )
        assertEquals(MixerNegotiationStatus.NATIVE_RATE_MATCHED, nonBitPerfectNativeRate.status)
        assertEquals(96_000, nonBitPerfectNativeRate.selectedCandidate?.sampleRateHz)

        val empty = MixerAttributeSelector.selectPreferredCandidate(
            candidates = emptyList(),
            targetSampleRateHz = 44_100,
            targetPcmEncoding = AudioFormat.ENCODING_PCM_16BIT,
            preferBitPerfect = true,
        )
        assertEquals(MixerNegotiationStatus.NOT_APPLICABLE, empty.status)
    }

    @Test
    fun bluetoothCodecFormatterFormatsKnownCodecsAndReturnsNullWhenUnexposed() {
        assertEquals(
            "LDAC (96 kHz / 24-bit)",
            BluetoothCodecFormatter.format(
                codecType = BluetoothCodecConfig.SOURCE_CODEC_TYPE_LDAC,
                extendedCodecName = null,
                sampleRateFlags = BluetoothCodecConfig.SAMPLE_RATE_96000,
                bitsPerSampleFlags = BluetoothCodecConfig.BITS_PER_SAMPLE_24,
            ),
        )
        assertEquals(
            "aptX HD (48 kHz / 24-bit)",
            BluetoothCodecFormatter.format(
                codecType = BluetoothCodecConfig.SOURCE_CODEC_TYPE_APTX_HD,
                extendedCodecName = null,
                sampleRateFlags = BluetoothCodecConfig.SAMPLE_RATE_48000,
                bitsPerSampleFlags = BluetoothCodecConfig.BITS_PER_SAMPLE_24,
            ),
        )
        assertEquals(
            "LHDC V5 (96 kHz / 24-bit)",
            BluetoothCodecFormatter.format(
                codecType = BluetoothCodecConfig.SOURCE_CODEC_TYPE_INVALID,
                extendedCodecName = "LHDC V5",
                sampleRateFlags = BluetoothCodecConfig.SAMPLE_RATE_96000,
                bitsPerSampleFlags = BluetoothCodecConfig.BITS_PER_SAMPLE_24,
            ),
        )
        assertNull(
            BluetoothCodecFormatter.format(
                codecType = BluetoothCodecConfig.SOURCE_CODEC_TYPE_INVALID,
                extendedCodecName = null,
                sampleRateFlags = BluetoothCodecConfig.SAMPLE_RATE_NONE,
                bitsPerSampleFlags = BluetoothCodecConfig.BITS_PER_SAMPLE_NONE,
            ),
        )
    }

    @Test
    fun perDeviceProfileCoordinatorAppliesCategoryProfileAndSafeVolumeCap() {
        val usbPeq = ParametricEqSettings(
            enabled = true,
            preampDb = -3.0,
            bands = listOf(PeqBand(PeqFilterType.PEAK, 250.0, 1.2, 3.0)),
        )
        val usbProfile = PerDeviceAudioProfile(
            category = AudioDeviceCategory.USB_DAC,
            directBypass = true,
            peq = usbPeq,
            replayGainMode = ReplayGainMode.ALBUM,
            crossfeed = 0.25f,
            safeVolumeRestorePercent = 55,
        )
        val speakerProfile = PerDeviceAudioProfile(
            category = AudioDeviceCategory.SPEAKER,
            directBypass = false,
            safeVolumeRestorePercent = 50,
        )
        val settings = PlaybackSettings(
            directBypass = false,
            perDeviceProfilesEnabled = true,
            dspSettings = DspSettings(),
            perDeviceProfiles = mapOf(
                AudioDeviceCategory.USB_DAC to usbProfile,
                AudioDeviceCategory.SPEAKER to speakerProfile,
            ),
        )

        val usbResolution = PerDeviceProfileCoordinator.resolveDeviceSwitch(settings, AudioDeviceCategory.USB_DAC)!!
        assertTrue(usbResolution.updatedSettings.directBypass)
        assertEquals(ReplayGainMode.ALBUM, usbResolution.updatedSettings.replayGainMode)
        assertEquals(usbPeq, usbResolution.updatedSettings.dspSettings.parametricEq)
        assertEquals(0.25f, usbResolution.updatedSettings.dspSettings.crossfeed, 0f)
        assertEquals(55, usbResolution.safeVolumeMaxPercent)

        val speakerResolution = PerDeviceProfileCoordinator.resolveDeviceSwitch(settings, AudioDeviceCategory.SPEAKER)!!
        assertFalse(speakerResolution.updatedSettings.directBypass)
        assertNull(speakerResolution.safeVolumeMaxPercent)
    }

    @Test
    fun outputDeviceSelectorPrefersMediaSpeakerOverEarpieceAndTelephony() {
        assertEquals(AudioDeviceCategory.SPEAKER, categorizeAudioDeviceType(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER))
        assertEquals(AudioDeviceCategory.OTHER, categorizeAudioDeviceType(AudioDeviceInfo.TYPE_BUILTIN_EARPIECE))

        // Earpiece and Telephony appear first in GET_DEVICES_OUTPUTS on phones; speaker must win.
        val phoneOutputs = listOf(
            OutputDeviceDescriptor(id = 1, type = AudioDeviceInfo.TYPE_BUILTIN_EARPIECE),
            OutputDeviceDescriptor(id = 2, type = AudioDeviceInfo.TYPE_TELEPHONY),
            OutputDeviceDescriptor(id = 3, type = AudioDeviceInfo.TYPE_REMOTE_SUBMIX),
            OutputDeviceDescriptor(id = 4, type = AudioDeviceInfo.TYPE_BUILTIN_SPEAKER),
            OutputDeviceDescriptor(id = 99, type = AudioDeviceInfo.TYPE_USB_DEVICE, isSink = false),
        )
        assertEquals(4, OutputDeviceSelector.selectBestMediaOutputId(phoneOutputs))

        // Full priority order: USB_DAC > WIRED > BLUETOOTH A2DP > BT SCO > SPEAKER > other media > earpiece/telephony
        val withBtAndWired = phoneOutputs + listOf(
            OutputDeviceDescriptor(id = 5, type = AudioDeviceInfo.TYPE_BLUETOOTH_SCO),
            OutputDeviceDescriptor(id = 6, type = AudioDeviceInfo.TYPE_BLUETOOTH_A2DP),
        )
        assertEquals(6, OutputDeviceSelector.selectBestMediaOutputId(withBtAndWired))

        val withUsb = withBtAndWired + OutputDeviceDescriptor(id = 7, type = AudioDeviceInfo.TYPE_USB_DEVICE)
        assertEquals(7, OutputDeviceSelector.selectBestMediaOutputId(withUsb))

        // Unrequested Media3 preferred device maps to AAUDIO_UNSPECIFIED (0); explicit positive id passes through.
        assertEquals(0, AaudioOutputRoutingDecision.resolveRequestedDeviceId(null))
        assertEquals(0, AaudioOutputRoutingDecision.resolveRequestedDeviceId(0))
        assertEquals(18, AaudioOutputRoutingDecision.resolveRequestedDeviceId(18))
    }
}
