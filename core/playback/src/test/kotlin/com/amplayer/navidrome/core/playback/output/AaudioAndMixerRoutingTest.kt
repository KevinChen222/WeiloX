package com.amplayer.navidrome.core.playback.output

import android.bluetooth.BluetoothCodecConfig
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioTrack
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioOutput
import androidx.media3.exoplayer.audio.AudioOutputProvider
import com.amplayer.navidrome.core.model.AudioDeviceCategory
import com.amplayer.navidrome.core.model.AudioOutputBackendPreference
import com.amplayer.navidrome.core.model.DsdDeliveryMode
import com.amplayer.navidrome.core.model.DsdOutputMode
import com.amplayer.navidrome.core.model.DspSettings
import com.amplayer.navidrome.core.model.MixerNegotiationStatus
import com.amplayer.navidrome.core.model.ParametricEqSettings
import com.amplayer.navidrome.core.model.PerDeviceAudioProfile
import com.amplayer.navidrome.core.model.PeqBand
import com.amplayer.navidrome.core.model.PeqFilterType
import com.amplayer.navidrome.core.model.ReplayGainMode
import com.amplayer.navidrome.core.playback.BitPerfectPcmFormat
import com.amplayer.navidrome.core.playback.OutputDeviceDescriptor
import com.amplayer.navidrome.core.playback.OutputDeviceSelector
import com.amplayer.navidrome.core.playback.PlaybackOutputDeviceCapabilities
import com.amplayer.navidrome.core.playback.PlaybackOutputRoutes
import com.amplayer.navidrome.core.playback.PlaybackSettings
import com.amplayer.navidrome.core.playback.categorizeAudioDeviceType
import java.lang.reflect.Proxy
import java.nio.ByteBuffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class AaudioAndMixerRoutingTest {

    @Test
    fun aaudioRoutingDecisionFallsBackCleanlyForUnsupportedCases() {
        assertTrue(
            AaudioOutputRoutingDecision.shouldUseAaudio(
                preference = AudioOutputBackendPreference.AUTO,
                isBackendAvailable = { true },
                isOffload = false,
                isTunneling = false,
                isPlaybackSpeedActive = false,
                encoding = C.ENCODING_PCM_FLOAT,
                directBypass = true,
            ),
        )
        assertTrue(
            AaudioOutputRoutingDecision.shouldUseAaudio(
                preference = AudioOutputBackendPreference.ANDROID14_BIT_PERFECT,
                isBackendAvailable = { true },
                isOffload = false,
                isTunneling = false,
                isPlaybackSpeedActive = false,
                encoding = C.ENCODING_PCM_24BIT,
            ),
        )
        assertFalse(
            AaudioOutputRoutingDecision.shouldUseAaudio(
                preference = AudioOutputBackendPreference.AUDIOTRACK_STANDARD,
                isBackendAvailable = { true },
                isOffload = false,
                isTunneling = false,
                isPlaybackSpeedActive = false,
                encoding = C.ENCODING_PCM_16BIT,
            ),
        )
        assertFalse(
            AaudioOutputRoutingDecision.shouldUseAaudio(
                preference = AudioOutputBackendPreference.AAUDIO_LOW_LATENCY,
                isBackendAvailable = { false },
                isOffload = false,
                isTunneling = false,
                isPlaybackSpeedActive = false,
                encoding = C.ENCODING_PCM_16BIT,
            ),
        )
        assertFalse(
            AaudioOutputRoutingDecision.shouldUseAaudio(
                preference = AudioOutputBackendPreference.AAUDIO_LOW_LATENCY,
                isBackendAvailable = { true },
                isOffload = true,
                isTunneling = false,
                isPlaybackSpeedActive = false,
                encoding = C.ENCODING_PCM_16BIT,
            ),
        )
        assertFalse(
            AaudioOutputRoutingDecision.shouldUseAaudio(
                preference = AudioOutputBackendPreference.AAUDIO_LOW_LATENCY,
                isBackendAvailable = { true },
                isOffload = false,
                isTunneling = true,
                isPlaybackSpeedActive = false,
                encoding = C.ENCODING_PCM_16BIT,
            ),
        )
        assertFalse(
            AaudioOutputRoutingDecision.shouldUseAaudio(
                preference = AudioOutputBackendPreference.AAUDIO_LOW_LATENCY,
                isBackendAvailable = { true },
                isOffload = false,
                isTunneling = false,
                isPlaybackSpeedActive = true,
                encoding = C.ENCODING_PCM_FLOAT,
            ),
        )
        assertFalse(
            AaudioOutputRoutingDecision.shouldUseAaudio(
                preference = AudioOutputBackendPreference.AAUDIO_LOW_LATENCY,
                isBackendAvailable = { true },
                isOffload = false,
                isTunneling = false,
                isPlaybackSpeedActive = false,
                encoding = C.ENCODING_AC3,
            ),
        )
    }

    @Test
    fun android14MixerRequiresExactRateEncodingAndPositionalMask() {
        val exact = bitPerfectSelection().selectedCandidate!!
        val mismatches = listOf(
            exact.copy(sampleRateHz = 48_000),
            exact.copy(encoding = AudioFormat.ENCODING_PCM_32BIT),
            exact.copy(channelMask = AudioFormat.CHANNEL_OUT_MONO),
            exact.copy(channelMask = AudioFormat.CHANNEL_OUT_BACK_LEFT or AudioFormat.CHANNEL_OUT_BACK_RIGHT),
        )
        fun select(
            candidates: List<MixerCandidate>,
            preferBitPerfect: Boolean = true,
            allowDefaultMixerFallback: Boolean = false,
        ) = MixerAttributeSelector.selectPreferredCandidate(
            candidates = candidates,
            targetSampleRateHz = exact.sampleRateHz,
            targetPcmEncoding = exact.encoding,
            targetChannelMask = exact.channelMask,
            preferBitPerfect = preferBitPerfect,
            allowDefaultMixerFallback = allowDefaultMixerFallback,
        )

        val nativeRate = exact.copy(isBitPerfect = false)
        assertEquals(MixerNegotiationStatus.BIT_PERFECT_ACTIVE, select(mismatches + nativeRate + exact).status)
        assertEquals(exact, select(mismatches + exact).selectedCandidate)
        // By default, MIXER_BEHAVIOR_DEFAULT-only HALs must NOT override the system mixer.
        val defaultOnlyResult = select(mismatches + nativeRate)
        assertEquals(MixerNegotiationStatus.DEFAULT_MIXER, defaultOnlyResult.status)
        assertNull(defaultOnlyResult.selectedCandidate)
        assertTrue(defaultOnlyResult.detail.orEmpty().contains("Bit-Perfect"))
        // Explicit opt-in still preserves legacy native-rate selection math if needed.
        assertEquals(
            MixerNegotiationStatus.NATIVE_RATE_MATCHED,
            select(mismatches + nativeRate, allowDefaultMixerFallback = true).status,
        )
        assertEquals(
            nativeRate,
            select(listOf(exact, nativeRate), preferBitPerfect = false, allowDefaultMixerFallback = true).selectedCandidate,
        )
        assertEquals(MixerNegotiationStatus.DEFAULT_MIXER, select(mismatches).status)
        assertNull(select(mismatches).selectedCandidate)
        assertEquals(MixerNegotiationStatus.NOT_APPLICABLE, select(emptyList()).status)
    }

    @Test
    fun mixerPreferenceSessionReusesIdenticalLeaseWithoutChurn() {
        val session = MixerPreferenceSession()
        val actions = mutableListOf<String>()
        val c96 = bitPerfectSelection()
        val c44 = MixerNegotiationResult(
            MixerNegotiationStatus.BIT_PERFECT_ACTIVE,
            MixerCandidate(44_100, AudioFormat.ENCODING_PCM_24BIT_PACKED, AudioFormat.CHANNEL_OUT_STEREO, true),
        )

        fun apply(generation: Long, result: MixerNegotiationResult) = session.apply(
            generation = generation,
            deviceId = 7,
            select = { result },
            set = { actions += "set ${it.sampleRateHz}"; true },
            clearPreference = { actions += "clear"; true },
        )

        assertEquals(7, apply(1, c96).deviceId)
        // Same device + same Bit-Perfect candidate renews generation without clear/set churn.
        assertEquals(7, apply(2, c96).deviceId)
        // Old generation 1 release must be ignored now that generation 2 owns the lease.
        assertTrue(session.clear(1))
        assertEquals(listOf("set 96000"), actions)

        // Switching sample rate clears old preference once and sets the new one.
        assertEquals(7, apply(3, c44).deviceId)
        assertEquals(listOf("set 96000", "clear", "set 44100"), actions)

        // Selecting a track with no Bit-Perfect candidate clears the lease.
        val noCandidate = apply(4, MixerNegotiationResult(MixerNegotiationStatus.DEFAULT_MIXER))
        assertEquals(MixerNegotiationStatus.DEFAULT_MIXER, noCandidate.status)
        assertEquals(listOf("set 96000", "clear", "set 44100", "clear"), actions)
    }

    @Test
    fun mixerLeaseClearsPreviousDeviceAndIgnoresOldOutputRelease() {
        val session = MixerPreferenceSession()
        val actions = mutableListOf<String>()
        fun apply(generation: Long, deviceId: Int) = session.apply(
            generation = generation,
            deviceId = deviceId,
            select = ::bitPerfectSelection,
            set = { actions += "set $deviceId"; true },
            clearPreference = { actions += "clear $deviceId"; true },
        )
        assertEquals(1, apply(1, 1).deviceId)
        assertEquals(2, apply(2, 2).deviceId)
        session.clear(1)
        session.onRouteChanged(2, emptySet())
        assertEquals(listOf("set 1", "clear 1", "set 2"), actions)
        session.onRouteChanged(2, setOf(2))
        session.clear(2)
        assertEquals(listOf("set 1", "clear 1", "set 2", "clear 2"), actions)
    }

    @Test
    fun failedCleanupKeepsOldLeaseAndBlocksNewPreferenceUntilRetry() {
        val session = MixerPreferenceSession()
        var oldClearResult = false
        var oldClearCalls = 0
        var newQueryCalls = 0
        var newClearCalls = 0
        session.apply(
            1, 1, ::bitPerfectSelection, set = { true },
            clearPreference = { oldClearCalls++; oldClearResult },
        )
        fun applyNew() = session.apply(
            2, 2,
            select = { newQueryCalls++; bitPerfectSelection() },
            set = { true },
            clearPreference = { newClearCalls++; true },
        )
        assertEquals(MixerNegotiationStatus.FAILED_FALLBACK, applyNew().status)
        assertEquals(1, oldClearCalls)
        assertEquals(0, newQueryCalls)
        oldClearResult = true
        assertEquals(MixerNegotiationStatus.BIT_PERFECT_ACTIVE, applyNew().status)
        assertEquals(2, oldClearCalls)
        assertEquals(1, newQueryCalls)
        session.clear(1)
        assertEquals(0, newClearCalls)
        assertTrue(session.clear(2))
        assertEquals(1, newClearCalls)
    }

    @Test
    fun mixerQueryAndSetFailuresClearOwnedPreferences() {
        val session = MixerPreferenceSession()
        var clears = 0
        val clear = { clears++; true }
        session.apply(1, 1, ::bitPerfectSelection, set = { true }, clearPreference = clear)
        val queryFailure = session.apply(2, 1, { error("query failed") }, set = { fail("set called"); false }, clear)
        assertEquals(MixerNegotiationStatus.FAILED_FALLBACK, queryFailure.status)
        assertEquals(1, clears)
        val rejected = session.apply(3, 1, ::bitPerfectSelection, set = { false }, clear)
        assertEquals(MixerNegotiationStatus.FAILED_FALLBACK, rejected.status)
        assertEquals(2, clears)
        val thrown = session.apply(4, 1, ::bitPerfectSelection, set = { error("set failed") }, clear)
        assertEquals(MixerNegotiationStatus.FAILED_FALLBACK, thrown.status)
        assertEquals(3, clears)
    }

    @Test
    @UnstableApi
    fun productionDopGateAlwaysConvertsToPcmWhenUnboundOrWithoutBitPerfect() {
        PlaybackOutputRoutes.stop()
        try {
            for (rate in listOf(0, 2_822_400, 5_644_800, 11_289_600)) {
                val decision = PlaybackOutputRoutes.evaluateDopGate(rate)
                assertFalse(decision.allowed)
                assertEquals(DsdDeliveryMode.DSD_TO_PCM, decision.deliveryMode)
                assertNull(decision.targetSampleRateHz)
                assertNull(decision.targetPcmEncoding)
                assertTrue(decision.reason.contains("converting DSD to PCM"))
            }

            // USB DAC without Bit-Perfect HAL support (e.g. MTK hifi_playback) must fail closed.
            var settings = PlaybackSettings(
                directBypass = true,
                dsdOutputMode = DsdOutputMode.DOP_WHEN_VERIFIED_BIT_PERFECT,
            )
            var volume = 1.0f
            var invalidations = 0
            PlaybackOutputRoutes.bindDopRuntime(
                settingsProvider = { settings },
                volumeProvider = { volume },
                onInvalidatedMidStream = { invalidations++ },
            )
            PlaybackOutputRoutes.setTargetCapabilitiesForTesting(
                PlaybackOutputDeviceCapabilities(
                    deviceId = 3201,
                    category = AudioDeviceCategory.USB_DAC,
                    supportedSampleRatesHz = listOf(44_100, 48_000, 96_000, 192_000),
                    supportedPcmEncodings = listOf(C.ENCODING_PCM_16BIT, C.ENCODING_PCM_24BIT, C.ENCODING_PCM_32BIT),
                    supportedBitDepths = listOf(16, 24, 32),
                    supportsBitPerfectMixer = false,
                    bitPerfectFormats = emptyList(),
                ),
            )
            val mtkDecision = PlaybackOutputRoutes.evaluateDopGate(2_822_400)
            assertFalse(mtkDecision.allowed)
            assertFalse(PlaybackOutputRoutes.isDopAllowedNow(2_822_400))
            assertTrue(mtkDecision.reason.contains("Bit-Perfect"))

            // Mono-only Bit-Perfect format must NOT pass stereo DoP.
            PlaybackOutputRoutes.setTargetCapabilitiesForTesting(
                PlaybackOutputDeviceCapabilities(
                    deviceId = 3203,
                    category = AudioDeviceCategory.USB_DAC,
                    supportedSampleRatesHz = listOf(176_400),
                    supportedPcmEncodings = listOf(C.ENCODING_PCM_32BIT),
                    supportedBitDepths = listOf(32),
                    supportsBitPerfectMixer = true,
                    bitPerfectFormats = listOf(
                        BitPerfectPcmFormat(176_400, C.ENCODING_PCM_32BIT, AudioFormat.CHANNEL_OUT_MONO),
                    ),
                ),
            )
            assertFalse(PlaybackOutputRoutes.isDopAllowedNow(2_822_400))
            assertFalse(PlaybackOutputRoutes.isDopAllowedNow())
            assertFalse(PlaybackOutputRoutes.evaluateDopGate(2_822_400).allowed)

            // Verified Bit-Perfect USB DAC supporting 176.4 kHz 32-bit allows DSD64 DoP.
            PlaybackOutputRoutes.setTargetCapabilitiesForTesting(
                PlaybackOutputDeviceCapabilities(
                    deviceId = 3202,
                    category = AudioDeviceCategory.USB_DAC,
                    supportedSampleRatesHz = listOf(44_100, 48_000, 176_400, 192_000),
                    supportedPcmEncodings = listOf(C.ENCODING_PCM_24BIT, C.ENCODING_PCM_32BIT),
                    supportedBitDepths = listOf(24, 32),
                    supportsBitPerfectMixer = true,
                    bitPerfectFormats = listOf(
                        BitPerfectPcmFormat(176_400, C.ENCODING_PCM_32BIT, AudioFormat.CHANNEL_OUT_STEREO),
                    ),
                ),
            )
            val allowedDecision = PlaybackOutputRoutes.evaluateDopGate(2_822_400)
            assertTrue(allowedDecision.allowed)
            assertEquals(DsdDeliveryMode.DOP, allowedDecision.deliveryMode)
            assertEquals(176_400, allowedDecision.targetSampleRateHz)
            assertEquals(C.ENCODING_PCM_32BIT, allowedDecision.targetPcmEncoding)
            assertTrue(PlaybackOutputRoutes.isDopAllowedNow(2_822_400))

            // Non-unity volume immediately fails closed.
            volume = 0.8f
            assertFalse(PlaybackOutputRoutes.isDopAllowedNow(2_822_400))
            assertFalse(PlaybackOutputRoutes.evaluateDopGate(2_822_400).allowed)
            PlaybackOutputRoutes.notifyDopInvalidatedMidStream()
            assertEquals(1, invalidations)
        } finally {
            PlaybackOutputRoutes.stop()
        }
    }

    private fun bitPerfectSelection(): MixerNegotiationResult = MixerNegotiationResult(
        MixerNegotiationStatus.BIT_PERFECT_ACTIVE,
        MixerCandidate(96_000, AudioFormat.ENCODING_PCM_24BIT_PACKED, AudioFormat.CHANNEL_OUT_STEREO, true),
    )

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

    @Test
    fun usbDacAndNegotiatedMixerAvoidAaudioMmap() {
        // USB DACs under AUTO or ANDROID14_BIT_PERFECT must route via AudioTrack so hifi_playback /
        // direct_pcm and Android 14+ AudioMixerAttributes take effect without hitting USB MMAP.
        assertFalse(
            AaudioOutputRoutingDecision.shouldUseAaudio(
                preference = AudioOutputBackendPreference.AUTO,
                isBackendAvailable = { true },
                isOffload = false,
                isTunneling = false,
                isPlaybackSpeedActive = false,
                encoding = C.ENCODING_PCM_FLOAT,
                deviceCategory = AudioDeviceCategory.USB_DAC,
                directBypass = true,
            ),
        )
        assertFalse(
            AaudioOutputRoutingDecision.shouldUseAaudio(
                preference = AudioOutputBackendPreference.ANDROID14_BIT_PERFECT,
                isBackendAvailable = { true },
                isOffload = false,
                isTunneling = false,
                isPlaybackSpeedActive = false,
                encoding = C.ENCODING_PCM_32BIT,
                deviceCategory = AudioDeviceCategory.USB_DAC,
            ),
        )
        // Any active Android 14+ mixer negotiation must use AudioTrack rather than AAudio.
        assertFalse(
            AaudioOutputRoutingDecision.shouldUseAaudio(
                preference = AudioOutputBackendPreference.AAUDIO_LOW_LATENCY,
                isBackendAvailable = { true },
                isOffload = false,
                isTunneling = false,
                isPlaybackSpeedActive = false,
                encoding = C.ENCODING_PCM_FLOAT,
                deviceCategory = AudioDeviceCategory.USB_DAC,
                mixerStatus = MixerNegotiationStatus.NATIVE_RATE_MATCHED,
            ),
        )
        assertFalse(
            AaudioOutputRoutingDecision.shouldUseAaudio(
                preference = AudioOutputBackendPreference.AUTO,
                isBackendAvailable = { true },
                isOffload = false,
                isTunneling = false,
                isPlaybackSpeedActive = false,
                encoding = C.ENCODING_PCM_24BIT,
                deviceCategory = AudioDeviceCategory.WIRED,
                directBypass = true,
                mixerStatus = MixerNegotiationStatus.BIT_PERFECT_ACTIVE,
            ),
        )
        // Explicit AAUDIO_LOW_LATENCY on USB DAC without mixer negotiation allows AAudio,
        // but must disable EXCLUSIVE and LOW_LATENCY to avoid unstable mmap_no_irq_out endpoints.
        assertTrue(
            AaudioOutputRoutingDecision.shouldUseAaudio(
                preference = AudioOutputBackendPreference.AAUDIO_LOW_LATENCY,
                isBackendAvailable = { true },
                isOffload = false,
                isTunneling = false,
                isPlaybackSpeedActive = false,
                encoding = C.ENCODING_PCM_FLOAT,
                deviceCategory = AudioDeviceCategory.USB_DAC,
                mixerStatus = MixerNegotiationStatus.DEFAULT_MIXER,
            ),
        )
        assertFalse(
            AaudioOutputRoutingDecision.shouldRequestExclusive(
                preference = AudioOutputBackendPreference.AAUDIO_LOW_LATENCY,
                directBypass = true,
                deviceCategory = AudioDeviceCategory.USB_DAC,
            ),
        )
        assertFalse(
            AaudioOutputRoutingDecision.shouldRequestLowLatency(
                preference = AudioOutputBackendPreference.AAUDIO_LOW_LATENCY,
                deviceCategory = AudioDeviceCategory.USB_DAC,
            ),
        )
        // AUTO with direct bypass retains the non-USB Exclusive/LowLatency path.
        assertTrue(
            AaudioOutputRoutingDecision.shouldRequestExclusive(
                preference = AudioOutputBackendPreference.AUTO,
                directBypass = true,
                deviceCategory = AudioDeviceCategory.SPEAKER,
            ),
        )
        assertTrue(AaudioOutputRoutingDecision.shouldRequestLowLatency(
            AudioOutputBackendPreference.AAUDIO_LOW_LATENCY, AudioDeviceCategory.SPEAKER,
        ))
        assertFalse(
            AaudioOutputRoutingDecision.shouldRequestLowLatency(
                preference = AudioOutputBackendPreference.AUTO,
                deviceCategory = AudioDeviceCategory.SPEAKER,
            ),
        )
        assertFalse(
            AaudioOutputRoutingDecision.shouldUseAaudio(
                preference = AudioOutputBackendPreference.AUTO,
                isBackendAvailable = { true },
                isOffload = false,
                isTunneling = false,
                isPlaybackSpeedActive = false,
                encoding = C.ENCODING_PCM_FLOAT,
                deviceCategory = AudioDeviceCategory.SPEAKER,
                directBypass = true,
                aaudioFallbackActive = true,
            ),
        )
    }

    @Test
    @UnstableApi
    fun autoUsesTheUnmodifiedAudioTrackConfigurationWithoutLoadingAaudio() {
        val config = stereoFloat44kConfig().buildUpon().setUsePlaybackParameters(true).build()
        val configWithoutPlaybackParameters = config.buildUpon().setUsePlaybackParameters(false).build()
        val fallbackOutput = proxyAudioOutput()
        val attempts = mutableListOf<AudioOutputProvider.OutputConfig>()
        var category = AudioDeviceCategory.SPEAKER
        val provider = AaudioAudioOutputProvider(
            fallback = proxyAudioOutputProvider(config) { attempts += it; fallbackOutput },
            nativeBackend = object : AaudioNativeBackend by AaudioNativeBridge {
                override fun isAvailable(): Boolean = error("Normal AUTO playback should not probe AAudio")
            },
            routingStateProvider = { AaudioRoutingKey(AudioOutputBackendPreference.AUTO, false, false) },
            deviceCategoryResolver = { category },
            mainThreadDispatcher = { it() },
        )

        for (device in listOf(AudioDeviceCategory.SPEAKER, AudioDeviceCategory.BLUETOOTH)) {
            category = device
            val selected = provider.getOutputConfig(stereoFloatFormat())
            assertSame(config, selected)
            provider.getAudioOutput(selected)
            provider.getAudioOutput(configWithoutPlaybackParameters)
        }
        assertEquals(listOf(config, configWithoutPlaybackParameters, config, configWithoutPlaybackParameters), attempts)
    }

    @Test
    @UnstableApi
    fun usbDacAutoPreferenceRoutesDirectlyToAudioTrackFallback() {
        var openStreamCalls = 0
        var fallbackCalls = 0
        var createdOutput: AudioOutput? = null
        val fallbackOutput = proxyAudioOutput()
        val fallbackProvider = proxyAudioOutputProvider { fallbackCalls++; fallbackOutput }
        val nativeBackend = FakeAaudioNativeBackend(
            onOpen = { _, _, _, _, _, _, _, _ ->
                openStreamCalls++
                101L
            },
        )
        val provider = AaudioAudioOutputProvider(
            fallback = fallbackProvider,
            nativeBackend = nativeBackend,
            routingStateProvider = {
                AaudioRoutingKey(
                    preference = AudioOutputBackendPreference.AUTO,
                    directBypass = true,
                    playbackSpeedActive = false,
                )
            },
            routedDeviceProvider = { null },
            onOutputCreated = { output, _ -> createdOutput = output },
            deviceCategoryResolver = { AudioDeviceCategory.USB_DAC },
            deviceIdResolver = { 525 },
            mainThreadDispatcher = { it() },
        )

        provider.getAudioOutput(stereoFloat44kConfig())
        assertSame(fallbackOutput, createdOutput)
        assertEquals(0, openStreamCalls)
        assertEquals(1, fallbackCalls)
    }

    @Test
    @UnstableApi
    fun aaudioStartFailureTriggersRecoverableWriteExceptionAndFallsBackToAudioTrack() {
        var openStreamCalls = 0
        var lastPreferExclusive: Boolean? = null
        var lastLowLatency: Boolean? = null
        var fallbackCalls = 0
        var rerouteNotifications = 0
        var createdOutput: AudioOutput? = null
        val fallbackOutput = proxyAudioOutput()
        val fallbackProvider = proxyAudioOutputProvider { fallbackCalls++; fallbackOutput }
        val nativeBackend = FakeAaudioNativeBackend(
            onOpen = { _, _, _, preferExclusive, lowLatency, _, _, _ ->
                openStreamCalls++
                lastPreferExclusive = preferExclusive
                lastLowLatency = lowLatency
                202L
            },
            playResult = -899, // AAUDIO_ERROR_DISCONNECTED (Samsung USB MMAP requestStart rejection)
            streamDeviceId = 525,
        )
        val provider = AaudioAudioOutputProvider(
            fallback = fallbackProvider,
            nativeBackend = nativeBackend,
            routingStateProvider = {
                AaudioRoutingKey(
                    preference = AudioOutputBackendPreference.AAUDIO_LOW_LATENCY,
                    directBypass = false,
                    playbackSpeedActive = false,
                )
            },
            routedDeviceProvider = { null },
            onOutputCreated = { output, _ -> createdOutput = output },
            deviceCategoryResolver = { AudioDeviceCategory.USB_DAC },
            deviceIdResolver = { 525 },
            mainThreadDispatcher = { it() },
        )
        provider.addListener(
            AudioOutputProvider.Listener {
                rerouteNotifications++
            },
        )

        val config = stereoFloat44kConfig()
        val firstOutput = provider.getAudioOutput(config)
        assertTrue(createdOutput is AaudioAudioOutput)
        assertEquals(1, openStreamCalls)
        assertEquals(false, lastPreferExclusive)
        assertEquals(false, lastLowLatency)

        firstOutput.play()
        assertEquals(1, rerouteNotifications)
        assertTrue(firstOutput.isStalled())

        val pcm = ByteBuffer.allocateDirect(64)
        try {
            firstOutput.write(pcm, 1, 0L)
            fail("Expected recoverable WriteException after AAudio requestStart failure")
        } catch (expected: AudioOutput.WriteException) {
            assertEquals(AudioTrack.ERROR_DEAD_OBJECT, expected.errorCode)
            assertTrue(expected.isRecoverable)
        }

        // Subsequent stream creation for the same device must bypass AAudio via circuit breaker.
        provider.getAudioOutput(config)
        assertSame(fallbackOutput, createdOutput)
        assertEquals(1, openStreamCalls)
        assertEquals(1, fallbackCalls)
    }

    @Test
    @UnstableApi
    fun aaudioOpenFailureUsesTheSameAudioTrackConfigurationAndSuppressesRepeatAttempts() {
        val trackConfig = stereoFloat44kConfig().buildUpon().setAudioSessionId(42).setUsePlaybackParameters(true).build()
        val attempts = mutableListOf<AudioOutputProvider.OutputConfig>()
        var aaudioOpens = 0
        val fallbackOutput = proxyAudioOutput()
        val provider = AaudioAudioOutputProvider(
            fallback = proxyAudioOutputProvider(trackConfig) { attempts += it; fallbackOutput },
            nativeBackend = FakeAaudioNativeBackend(onOpen = { rate, channels, encoding, exclusive, lowLatency, deviceId, sessionId, capacity ->
                aaudioOpens++
                assertFalse(exclusive)
                assertTrue(lowLatency)
                assertEquals(44_100, rate)
                assertEquals(2, channels)
                assertEquals(C.ENCODING_PCM_FLOAT, encoding)
                assertEquals(0, deviceId)
                assertEquals(42, sessionId)
                assertEquals(trackConfig.bufferSize / 8, capacity)
                0L
            }),
            routingStateProvider = { AaudioRoutingKey(AudioOutputBackendPreference.AAUDIO_LOW_LATENCY, false, false) },
            mainThreadDispatcher = { it() },
        )
        val format = stereoFloatFormat().buildUpon().setEnablePlaybackParameters(true).build()
        val config = provider.getOutputConfig(format)
        assertEquals(trackConfig, config.buildUpon().setUsePlaybackParameters(true).build())
        assertFalse(config.usePlaybackParameters)
        provider.getAudioOutput(config)
        assertSame(config, attempts.single())
        assertSame(trackConfig, provider.getOutputConfig(format))
        provider.getAudioOutput(config)
        assertEquals(1, aaudioOpens)
    }

    @Test
    @UnstableApi
    fun routeGenerationRejectsReuseAndDiscardsLateAaudioTelemetry() {
        val config = stereoFloat44kConfig()
        val queued = ArrayDeque<() -> Unit>()
        var createdOutputs = 0
        var infoUpdates = 0
        var preference = AudioOutputBackendPreference.AAUDIO_LOW_LATENCY
        val backend = FakeAaudioNativeBackend(onOpen = { _, _, _, _, _, _, _, _ -> 1L })
        val provider = AaudioAudioOutputProvider(
            fallback = proxyAudioOutputProvider(config) { proxyAudioOutput() },
            nativeBackend = backend,
            routingStateProvider = { AaudioRoutingKey(preference, false, false) },
            onOutputCreated = { _, _ -> createdOutputs++ },
            onAaudioStreamInfo = { infoUpdates++ },
            mainThreadDispatcher = { queued.addLast(it) },
        )
        val format = stereoFloatFormat()
        val first = provider.getAudioOutput(provider.getOutputConfig(format))
        assertTrue(first.canReuseAudioOutput(config, format, config))
        backend.xRunCount++
        first.play()
        assertEquals(2, queued.size) // Creation and changed telemetry both need generation checks.
        provider.onRouteChanged(525, emptySet())
        assertFalse(first.canReuseAudioOutput(config, format, config))
        preference = AudioOutputBackendPreference.AUDIOTRACK_STANDARD
        provider.getAudioOutput(provider.getOutputConfig(format))
        first.release()
        while (queued.isNotEmpty()) queued.removeFirst().invoke()
        assertEquals(1, createdOutputs)
        assertEquals(0, infoUpdates)
        provider.release()
    }

    @Test
    @UnstableApi
    fun deferredMixerClearWaitsForAsyncAudioOutputReleaseAndIgnoresStaleGeneration() {
        val clearGenerations = mutableListOf<Long?>()
        var negotiateCount = 0
        val negotiator = object : UsbMixerNegotiator {
            override fun isAvailable(): Boolean = true
            override fun negotiate(
                generation: Long,
                device: AudioDeviceInfo?,
                config: AudioOutputProvider.OutputConfig,
                routing: AaudioRoutingKey,
            ): MixerNegotiationResult {
                negotiateCount++
                return bitPerfectSelection().copy(deviceId = 3201)
            }

            override fun clear(generation: Long?): Boolean {
                clearGenerations += generation
                return true
            }

            override fun onRouteChanged(deviceId: Int?, disconnectedIds: Set<Int>) = Unit
        }

        val createdOutputs = mutableListOf<FakeTrackOutput>()
        val provider = AaudioAudioOutputProvider(
            fallback = proxyAudioOutputProvider(stereoFloat44kConfig()) {
                FakeTrackOutput().also { createdOutputs += it }
            },
            routingStateProvider = { AaudioRoutingKey(AudioOutputBackendPreference.ANDROID14_BIT_PERFECT, true, false) },
            mixerNegotiator = negotiator,
            deviceCategoryResolver = { AudioDeviceCategory.USB_DAC },
            deviceIdResolver = { 3201 },
            mainThreadDispatcher = { it() },
            deferMixerClearUntilReleased = { true },
        )

        val first = provider.getAudioOutput(stereoFloat44kConfig())
        assertEquals(1, negotiateCount)
        first.release()
        // Async AudioTrack release has not finished yet -> clearPreferredMixerAttributes must be deferred.
        assertTrue(clearGenerations.isEmpty())
        createdOutputs.first().dispatchOnReleased()
        assertEquals(listOf<Long?>(1L), clearGenerations)

        // Second output: if already released after a third output took over, onReleased passes old generation.
        val second = provider.getAudioOutput(stereoFloat44kConfig())
        second.release()
        provider.getAudioOutput(stereoFloat44kConfig())
        createdOutputs[1].dispatchOnReleased()
        assertEquals(listOf<Long?>(1L, 3L), clearGenerations)
        provider.release()
    }

    @Test
    @UnstableApi
    fun stalledMixerAudioTrackTripsPerDeviceCircuitBreakerAndFallsBackCleanly() {
        var nowMs = 1_000L
        var playState = AudioTrack.PLAYSTATE_PLAYING
        var negotiateCalls = 0
        var clearCalls = 0
        var mixerInvalidations = 0
        var formatChanges = 0
        val negotiator = object : UsbMixerNegotiator {
            override fun isAvailable(): Boolean = true
            override fun negotiate(
                generation: Long,
                device: AudioDeviceInfo?,
                config: AudioOutputProvider.OutputConfig,
                routing: AaudioRoutingKey,
            ): MixerNegotiationResult {
                negotiateCalls++
                return bitPerfectSelection().copy(deviceId = 3201)
            }

            override fun clear(generation: Long?): Boolean {
                clearCalls++
                return true
            }

            override fun onRouteChanged(deviceId: Int?, disconnectedIds: Set<Int>) = Unit
        }

        val fakeOutputs = mutableListOf<FakeTrackOutput>()
        val provider = AaudioAudioOutputProvider(
            fallback = proxyAudioOutputProvider(stereoFloat44kConfig()) {
                FakeTrackOutput().also { fakeOutputs += it }
            },
            routingStateProvider = { AaudioRoutingKey(AudioOutputBackendPreference.ANDROID14_BIT_PERFECT, true, false) },
            mixerNegotiator = negotiator,
            onMixerInvalidated = { mixerInvalidations++ },
            deviceCategoryResolver = { AudioDeviceCategory.USB_DAC },
            deviceIdResolver = { 3201 },
            mainThreadDispatcher = { it() },
            elapsedRealtimeMs = { nowMs },
            mixerStallTimeoutMs = 1_500L,
            stoppedTrackGraceMs = 500L,
            deferMixerClearUntilReleased = { false },
            audioTrackPlayStateReader = { playState },
        )
        provider.addListener(AudioOutputProvider.Listener { formatChanges++ })

        // Case 1: Playhead advances normally — and backward reset after track restore does NOT falsely stall.
        val healthy = provider.getAudioOutput(stereoFloat44kConfig())
        healthy.play()
        val pcm = ByteBuffer.allocateDirect(64)
        assertTrue(healthy.write(pcm, 1, 0L))
        nowMs += 1_000L
        fakeOutputs.last().currentPositionUs = 500_000L
        assertFalse(healthy.isStalled())
        nowMs += 1_000L
        fakeOutputs.last().currentPositionUs = 1_500_000L
        assertFalse(healthy.isStalled())
        // Simulate internal AudioTrack restore resetting playhead back to 0 and resuming normally.
        nowMs += 1_000L
        fakeOutputs.last().currentPositionUs = 0L
        assertFalse(healthy.isStalled())
        nowMs += 1_000L
        fakeOutputs.last().currentPositionUs = 200_000L
        assertFalse(healthy.isStalled())
        healthy.release()

        // Case 2: Wedged track refusing writes from byte 0 (returns false, 0 bytes consumed) STILL arms watchdog.
        val zeroWriteStalled = provider.getAudioOutput(stereoFloat44kConfig())
        fakeOutputs.last().refuseWrites = true
        assertEquals(2, negotiateCalls)
        zeroWriteStalled.play()
        pcm.rewind()
        assertFalse(zeroWriteStalled.write(pcm, 1, 0L))
        nowMs += 1_400L
        assertFalse(zeroWriteStalled.isStalled())
        nowMs += 100L
        assertTrue(zeroWriteStalled.isStalled())
        assertTrue(provider.isMixerBlockedForDevice(3201))
        assertTrue(clearCalls >= 1)
        assertTrue(mixerInvalidations >= 1)
        assertTrue(formatChanges >= 1)
        zeroWriteStalled.release()

        // Next output on same USB DAC bypasses mixer negotiation (falls back to plain AudioTrack).
        val recovered = provider.getAudioOutput(stereoFloat44kConfig())
        assertEquals(2, negotiateCalls)
        recovered.play()
        pcm.rewind()
        assertTrue(recovered.write(pcm, 1, 0L))
        nowMs += 5_000L
        assertFalse(recovered.isStalled())
        recovered.release()

        // Disconnecting USB DAC resets circuit breaker; STOPPED track after play() stalls at 500ms grace.
        provider.onRouteChanged(null, setOf(3201))
        assertFalse(provider.isMixerBlockedForDevice(3201))
        playState = AudioTrack.PLAYSTATE_STOPPED
        val stopped = provider.getAudioOutput(stereoFloat44kConfig())
        assertEquals(3, negotiateCalls)
        stopped.play()
        pcm.rewind()
        assertTrue(stopped.write(pcm, 1, 0L))
        nowMs += 500L
        assertTrue(stopped.isStalled())
        assertTrue(provider.isMixerBlockedForDevice(3201))
        stopped.release()
        provider.release()
    }

    @Test
    @UnstableApi
    fun stalledAaudioStreamTripsPlayheadWatchdogAndCircuitBreaker() {
        var nowNanos = 1_000_000_000L
        var startFailedCount = 0
        var rerouteCount = 0
        val backend = FakeAaudioNativeBackend(onOpen = { _, _, _, _, _, _, _, _ -> 77L }, writeZero = true)
        val output = AaudioAudioOutput(
            backend = backend,
            streamHandle = 77L,
            outputConfig = stereoFloat44kConfig(),
            routingSnapshot = AaudioRoutingKey(AudioOutputBackendPreference.AAUDIO_LOW_LATENCY, false, false),
            initialDeviceId = 0,
            onInfoUpdated = {},
            onReleased = {},
            onRerouteRequested = { rerouteCount++ },
            onStartFailed = { startFailedCount++ },
            nanoTime = { nowNanos },
        )
        output.play()
        val pcm = ByteBuffer.allocateDirect(64)
        // Even if write returns 0 bytes on byte 0, the stall watchdog must arm and trip at 1.5s.
        assertFalse(output.write(pcm, 1, 0L))
        nowNanos += 1_000_000_000L
        assertFalse(output.isStalled())
        nowNanos += 500_000_000L
        assertTrue(output.isStalled())
        assertEquals(1, startFailedCount)
        assertEquals(1, rerouteCount)
        output.release()
    }

    @Test
    fun outputDeviceSelectorTieBreaksMultipleUsbSinksAndBuildsCapabilities() {
        val usbSinks = listOf(
            OutputDeviceDescriptor(id = 10, type = AudioDeviceInfo.TYPE_USB_ACCESSORY),
            OutputDeviceDescriptor(id = 11, type = AudioDeviceInfo.TYPE_USB_DEVICE, supportsBitPerfect = true),
            OutputDeviceDescriptor(id = 12, type = AudioDeviceInfo.TYPE_USB_HEADSET, isMediaRouted = true),
        )
        // Media-routed USB sink wins over non-routed USB sinks.
        assertEquals(12, OutputDeviceSelector.selectBestMediaOutputId(usbSinks))

        // When media-routed tie exists (or API < 33), Bit-Perfect capability wins.
        val tieBreakByBitPerfect = listOf(
            OutputDeviceDescriptor(id = 20, type = AudioDeviceInfo.TYPE_USB_HEADSET, supportsBitPerfect = false),
            OutputDeviceDescriptor(id = 21, type = AudioDeviceInfo.TYPE_USB_DEVICE, supportsBitPerfect = true),
        )
        assertEquals(21, OutputDeviceSelector.selectBestMediaOutputId(tieBreakByBitPerfect))

        // Capability merger deduplicates and orders rates, encodings, and bit depths.
        val caps = PlaybackOutputRoutes.buildDeviceCapabilities(
            deviceId = 3201,
            category = AudioDeviceCategory.USB_DAC,
            legacySampleRates = listOf(48_000, 44_100, 0),
            legacyEncodings = listOf(AudioFormat.ENCODING_PCM_16BIT, AudioFormat.ENCODING_PCM_24BIT_PACKED),
            profileSampleRates = listOf(96_000, 192_000),
            profileEncodings = listOf(AudioFormat.ENCODING_PCM_32BIT, AudioFormat.ENCODING_PCM_FLOAT),
            bitPerfectFormats = listOf(
                BitPerfectPcmFormat(0, C.ENCODING_PCM_16BIT, AudioFormat.CHANNEL_OUT_STEREO),
                BitPerfectPcmFormat(-48_000, C.ENCODING_PCM_16BIT, AudioFormat.CHANNEL_OUT_STEREO),
                BitPerfectPcmFormat(192_000, C.ENCODING_PCM_32BIT, AudioFormat.CHANNEL_OUT_STEREO),
            ),
        )
        assertEquals(listOf(44_100, 48_000, 96_000, 192_000), caps.supportedSampleRatesHz)
        assertEquals(
            listOf(C.ENCODING_PCM_16BIT, C.ENCODING_PCM_24BIT, C.ENCODING_PCM_32BIT, C.ENCODING_PCM_FLOAT),
            caps.supportedPcmEncodings,
        )
        assertEquals(listOf(16, 24, 32), caps.supportedBitDepths)
        assertTrue(caps.supportsBitPerfectMixer)

        // Leased mixer telemetry stays intact when actualDeviceId is still unobserved (null),
        // and only clears once an actual conflicting routedDevice id is observed.
        val leased = bitPerfectSelection().copy(deviceId = 3201)
        assertEquals(
            MixerNegotiationStatus.BIT_PERFECT_ACTIVE,
            PlaybackOutputRoutes.resolveEffectiveMixer(leased, actualDeviceId = null).status,
        )
        assertEquals(
            MixerNegotiationStatus.BIT_PERFECT_ACTIVE,
            PlaybackOutputRoutes.resolveEffectiveMixer(leased, actualDeviceId = 3201).status,
        )
        assertEquals(
            MixerNegotiationStatus.NOT_APPLICABLE,
            PlaybackOutputRoutes.resolveEffectiveMixer(leased, actualDeviceId = 9999).status,
        )
    }

    @UnstableApi
    private class FakeTrackOutput : AudioOutput {
        private val listeners = mutableListOf<AudioOutput.Listener>()
        var currentPositionUs: Long = 0L
        var refuseWrites: Boolean = false

        fun dispatchOnReleased() {
            listeners.toList().forEach { it.onReleased() }
        }

        override fun write(buffer: ByteBuffer, encodedAccessUnitCount: Int, presentationTimeUs: Long): Boolean {
            if (refuseWrites) return false
            buffer.position(buffer.limit())
            return true
        }

        override fun play() = Unit
        override fun pause() = Unit
        override fun flush() = Unit
        override fun stop() = Unit
        override fun release() = Unit
        override fun setVolume(volume: Float) = Unit
        override fun isOffloadedPlayback(): Boolean = false
        override fun getAudioSessionId(): Int = C.AUDIO_SESSION_ID_UNSET
        override fun getSampleRate(): Int = 44_100
        override fun getBufferSizeInFrames(): Long = 2048L
        override fun getPositionUs(): Long = currentPositionUs
        override fun getPlaybackParameters(): androidx.media3.common.PlaybackParameters =
            androidx.media3.common.PlaybackParameters.DEFAULT
        override fun isStalled(): Boolean = false
        override fun addListener(listener: AudioOutput.Listener) { listeners += listener }
        override fun removeListener(listener: AudioOutput.Listener) { listeners -= listener }
        override fun setPlaybackParameters(playbackParameters: androidx.media3.common.PlaybackParameters) = Unit
        override fun setOffloadDelayPadding(delayInFrames: Int, paddingInFrames: Int) = Unit
        override fun setOffloadEndOfStream() = Unit
        override fun attachAuxEffect(effectId: Int) = Unit
        override fun setAuxEffectSendLevel(level: Float) = Unit
        override fun setPreferredDevice(audioDeviceInfo: AudioDeviceInfo?) = Unit
    }

    @UnstableApi
    private fun stereoFloatFormat(): AudioOutputProvider.FormatConfig = AudioOutputProvider.FormatConfig.Builder(
        Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_RAW)
            .setSampleRate(44_100)
            .setChannelCount(2)
            .setPcmEncoding(C.ENCODING_PCM_FLOAT)
            .build(),
    ).build()

    @UnstableApi
    private fun stereoFloat44kConfig(): AudioOutputProvider.OutputConfig =
        AudioOutputProvider.OutputConfig.Builder()
            .setEncoding(C.ENCODING_PCM_FLOAT)
            .setSampleRate(44_100)
            .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
            .setBufferSize(8192)
            .setAudioAttributes(AudioAttributes.Builder().setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build())
            .build()

    @UnstableApi
    private fun proxyAudioOutput(): AudioOutput =
        Proxy.newProxyInstance(
            AudioOutput::class.java.classLoader,
            arrayOf(AudioOutput::class.java),
        ) { _, method, _ ->
            when (method.returnType) {
                Boolean::class.javaPrimitiveType -> false
                Int::class.javaPrimitiveType -> 0
                Long::class.javaPrimitiveType -> 0L
                else -> null
            }
        } as AudioOutput

    @UnstableApi
    private fun proxyAudioOutputProvider(
        outputConfig: AudioOutputProvider.OutputConfig? = null,
        onGetAudioOutput: (AudioOutputProvider.OutputConfig) -> AudioOutput,
    ): AudioOutputProvider = Proxy.newProxyInstance(
        AudioOutputProvider::class.java.classLoader,
        arrayOf(AudioOutputProvider::class.java),
    ) { _, method, args ->
        when (method.name) {
            "getOutputConfig" -> outputConfig
            "getAudioOutput" -> onGetAudioOutput(args[0] as AudioOutputProvider.OutputConfig)
            "hasPendingReleases" -> false
            else -> null
        }
    } as AudioOutputProvider

    private class FakeAaudioNativeBackend(
        private val onOpen: (Int, Int, Int, Boolean, Boolean, Int, Int, Int) -> Long,
        private val playResult: Int = AaudioNativeBridge.AAUDIO_OK,
        private val streamDeviceId: Int = 0,
        private val writeZero: Boolean = false,
    ) : AaudioNativeBackend {
        var xRunCount = 0

        override fun isAvailable(): Boolean = true

        override fun openStream(
            sampleRate: Int,
            channelCount: Int,
            pcmEncoding: Int,
            preferExclusive: Boolean,
            lowLatency: Boolean,
            deviceId: Int,
            sessionId: Int,
            bufferCapacityFrames: Int,
        ): Long = onOpen(
            sampleRate,
            channelCount,
            pcmEncoding,
            preferExclusive,
            lowLatency,
            deviceId,
            sessionId,
            bufferCapacityFrames,
        )

        override fun write(
            handle: Long,
            directBuffer: ByteBuffer?,
            byteArray: ByteArray?,
            offsetBytes: Int,
            sizeBytes: Int,
        ): Int = if (writeZero) 0 else sizeBytes

        override fun play(handle: Long): Int = playResult
        override fun pause(handle: Long): Int = AaudioNativeBridge.AAUDIO_OK
        override fun flush(handle: Long): Int = AaudioNativeBridge.AAUDIO_OK
        override fun stop(handle: Long): Int = AaudioNativeBridge.AAUDIO_OK
        override fun close(handle: Long) = Unit
        override fun setVolume(handle: Long, volume: Float) = Unit
        override fun getPositionUs(handle: Long): Long = 0L
        override fun isStalled(handle: Long): Boolean = false
        override fun getStreamInfo(handle: Long): AaudioStreamInfo = AaudioStreamInfo(
            sampleRate = 44_100,
            channelCount = 2,
            pcmEncoding = C.ENCODING_PCM_FLOAT,
            sharingMode = AaudioNativeBridge.SHARING_MODE_SHARED,
            performanceMode = AaudioNativeBridge.PERFORMANCE_MODE_NONE,
            framesPerBurst = 96,
            bufferCapacityFrames = 4096,
            bufferSizeFrames = 384,
            xRunCount = xRunCount,
            isMmapUsed = false,
            sessionId = 0,
            deviceId = streamDeviceId,
            hardwareSampleRate = 44_100,
            hardwarePcmEncoding = C.ENCODING_PCM_32BIT,
            isDisconnected = playResult != AaudioNativeBridge.AAUDIO_OK,
        )
    }
}
