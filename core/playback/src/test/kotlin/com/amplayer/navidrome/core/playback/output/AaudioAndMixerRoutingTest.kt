package com.amplayer.navidrome.core.playback.output

import android.bluetooth.BluetoothCodecConfig
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioTrack
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioOutput
import androidx.media3.exoplayer.audio.AudioOutputProvider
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

    @Test
    fun usbDacAndNegotiatedMixerAvoidAaudioMmap() {
        // USB DACs under AUTO or ANDROID14_BIT_PERFECT must route via AudioTrack so hifi_playback /
        // direct_pcm and Android 14+ AudioMixerAttributes take effect without hitting USB MMAP.
        assertFalse(
            AaudioOutputRoutingDecision.shouldUseAaudio(
                preference = AudioOutputBackendPreference.AUTO,
                isBackendAvailable = true,
                isOffload = false,
                isTunneling = false,
                isPlaybackSpeedActive = false,
                encoding = C.ENCODING_PCM_FLOAT,
                deviceCategory = AudioDeviceCategory.USB_DAC,
            ),
        )
        assertFalse(
            AaudioOutputRoutingDecision.shouldUseAaudio(
                preference = AudioOutputBackendPreference.ANDROID14_BIT_PERFECT,
                isBackendAvailable = true,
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
                isBackendAvailable = true,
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
                isBackendAvailable = true,
                isOffload = false,
                isTunneling = false,
                isPlaybackSpeedActive = false,
                encoding = C.ENCODING_PCM_24BIT,
                deviceCategory = AudioDeviceCategory.WIRED,
                mixerStatus = MixerNegotiationStatus.BIT_PERFECT_ACTIVE,
            ),
        )
        // Explicit AAUDIO_LOW_LATENCY on USB DAC without mixer negotiation allows AAudio,
        // but must disable EXCLUSIVE and LOW_LATENCY to avoid unstable mmap_no_irq_out endpoints.
        assertTrue(
            AaudioOutputRoutingDecision.shouldUseAaudio(
                preference = AudioOutputBackendPreference.AAUDIO_LOW_LATENCY,
                isBackendAvailable = true,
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
        // Non-USB speaker keeps normal AAudio Exclusive/LowLatency behavior unless circuit breaker tripped.
        assertTrue(
            AaudioOutputRoutingDecision.shouldRequestExclusive(
                preference = AudioOutputBackendPreference.AUTO,
                directBypass = true,
                deviceCategory = AudioDeviceCategory.SPEAKER,
            ),
        )
        assertTrue(
            AaudioOutputRoutingDecision.shouldRequestLowLatency(
                preference = AudioOutputBackendPreference.AUTO,
                deviceCategory = AudioDeviceCategory.SPEAKER,
            ),
        )
        assertFalse(
            AaudioOutputRoutingDecision.shouldUseAaudio(
                preference = AudioOutputBackendPreference.AUTO,
                isBackendAvailable = true,
                isOffload = false,
                isTunneling = false,
                isPlaybackSpeedActive = false,
                encoding = C.ENCODING_PCM_FLOAT,
                deviceCategory = AudioDeviceCategory.SPEAKER,
                aaudioFallbackActive = true,
            ),
        )
    }

    @Test
    @UnstableApi
    fun usbDacAutoPreferenceRoutesDirectlyToAudioTrackFallback() {
        var openStreamCalls = 0
        var fallbackCalls = 0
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
            onAaudioStreamInfo = {},
            minAudioTrackBufferSize = { _, _, _ -> 4096 },
            onFallbackBackendSelected = {},
            deviceCategoryResolver = { AudioDeviceCategory.USB_DAC },
            deviceIdResolver = { 525 },
            mainThreadDispatcher = { it() },
        )

        val output = provider.getAudioOutput(stereoFloat44kConfig())
        assertSame(fallbackOutput, output)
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
            onAaudioStreamInfo = {},
            minAudioTrackBufferSize = { _, _, _ -> 4096 },
            onFallbackBackendSelected = {},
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
        assertTrue(firstOutput is AaudioAudioOutput)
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
        val recoveredOutput = provider.getAudioOutput(config)
        assertSame(fallbackOutput, recoveredOutput)
        assertEquals(1, openStreamCalls)
        assertEquals(1, fallbackCalls)
    }

    @UnstableApi
    private fun stereoFloat44kConfig(): AudioOutputProvider.OutputConfig =
        AudioOutputProvider.OutputConfig.Builder()
            .setEncoding(C.ENCODING_PCM_FLOAT)
            .setSampleRate(44_100)
            .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
            .setBufferSize(8192)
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
    private fun proxyAudioOutputProvider(onGetAudioOutput: () -> AudioOutput): AudioOutputProvider =
        Proxy.newProxyInstance(
            AudioOutputProvider::class.java.classLoader,
            arrayOf(AudioOutputProvider::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "getAudioOutput" -> onGetAudioOutput()
                "hasPendingReleases" -> false
                else -> null
            }
        } as AudioOutputProvider

    private class FakeAaudioNativeBackend(
        private val onOpen: (Int, Int, Int, Boolean, Boolean, Int, Int, Int) -> Long,
        private val playResult: Int = AaudioNativeBridge.AAUDIO_OK,
        private val streamDeviceId: Int = 0,
    ) : AaudioNativeBackend {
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
        ): Int = sizeBytes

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
            xRunCount = 0,
            isMmapUsed = false,
            sessionId = 0,
            deviceId = streamDeviceId,
            hardwareSampleRate = 44_100,
            hardwarePcmEncoding = C.ENCODING_PCM_32BIT,
            isDisconnected = playResult != AaudioNativeBridge.AAUDIO_OK,
        )
    }
}
