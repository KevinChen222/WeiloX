package com.amplayer.navidrome.ui.player

import android.media.AudioDeviceInfo
import com.amplayer.navidrome.R
import com.amplayer.navidrome.automation.AppAutomationStateProvider
import com.amplayer.navidrome.core.automation.navigation.UiNavigationPlanner
import com.amplayer.navidrome.core.automation.navigation.UiTargetCatalogSpec
import com.amplayer.navidrome.core.automation.spi.UiHostSnapshot
import com.amplayer.navidrome.core.model.AudioDeviceCategory
import com.amplayer.navidrome.core.model.DsdDeliveryMode
import com.amplayer.navidrome.core.model.DspSettings
import com.amplayer.navidrome.core.model.MixerNegotiationStatus
import com.amplayer.navidrome.core.model.OutputBackendKind
import com.amplayer.navidrome.core.model.ParametricEqSettings
import com.amplayer.navidrome.core.model.PeqBand
import com.amplayer.navidrome.core.model.PeqFilterType
import com.amplayer.navidrome.core.model.PlaybackQueueItem
import com.amplayer.navidrome.core.model.PlaybackQueueSnapshot
import com.amplayer.navidrome.core.model.QueueSection
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.playback.PlaybackAudioInput
import com.amplayer.navidrome.core.playback.PlaybackAudioOutput
import com.amplayer.navidrome.core.playback.PlaybackAudioTelemetry
import com.amplayer.navidrome.core.playback.PlaybackOutputDevice
import com.amplayer.navidrome.core.playback.PlaybackPcmChanges
import com.amplayer.navidrome.core.playback.PlaybackPcmEncoding
import com.amplayer.navidrome.core.playback.PlaybackUiState
import kotlinx.collections.immutable.persistentListOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SignalPathDsdFormatterTest {

    private val localServer = ServerId("local:music")

    private fun dsdSong(
        id: String = "dsd-1",
        rateHz: Int = 2_822_400,
        channels: Int = 2,
        suffix: String = "dsf",
    ): Song = Song(
        id = id,
        serverId = localServer,
        title = "DSD Track",
        displayArtist = "Artist",
        suffix = suffix,
        contentType = "audio/$suffix",
        bitDepth = 1,
        samplingRateHz = rateHz,
        channelCount = channels,
    )

    @Test
    fun formatsExact44_1kAnd48kSourceSpecsAndMultichannelSuffix() {
        assertEquals("DSD64 · 2.8224 MHz · 1-bit", formatDsdSourceSpec(2_822_400))
        assertEquals("DSD128 · 5.6448 MHz · 1-bit", formatDsdSourceSpec(5_644_800))
        assertEquals("DSD256 · 11.2896 MHz · 1-bit", formatDsdSourceSpec(11_289_600))
        assertEquals("DSD512 · 22.5792 MHz · 1-bit", formatDsdSourceSpec(22_579_200))
        assertEquals("DSD64 · 3.072 MHz · 1-bit", formatDsdSourceSpec(3_072_000))
        assertEquals("DSD128 · 6.144 MHz · 1-bit", formatDsdSourceSpec(6_144_000))
        assertEquals("DSD256 · 12.288 MHz · 1-bit", formatDsdSourceSpec(12_288_000))
        assertEquals("DSD512 · 24.576 MHz · 1-bit", formatDsdSourceSpec(24_576_000))
        assertEquals("DSD64 · 2.8224 MHz · 1-bit · 5.1", formatDsdSourceSpec(2_822_400, bitDepth = 1, channelCount = 6))
        assertEquals("DSD64 · 3.072 MHz · 1-bit · 5.0", formatDsdSourceSpec(3_072_000, bitDepth = 1, channelCount = 5))
    }

    @Test
    fun resolves3StageSummaryForDsdToPcmBluetoothEqMultichannelDopAndServerTranscoded() {
        val song64 = dsdSong(rateHz = 2_822_400)
        val queueItem = PlaybackQueueItem(queueItemId = "q-dsd-1", song = song64, section = QueueSection.CURRENT, originalIndex = 0)
        val state = PlaybackUiState(
            directBypass = true,
            currentSong = song64,
            queueSnapshot = PlaybackQueueSnapshot(items = persistentListOf(queueItem), currentIndex = 0),
        )
        val pcmOut = PlaybackAudioOutput(88_200, 2, PlaybackPcmEncoding.PCM_FLOAT)
        val baseTelemetry = PlaybackAudioTelemetry(
            queueItemId = "q-dsd-1",
            input = PlaybackAudioInput(mimeType = "audio/dsd", sampleRateHz = 2_822_400, channelCount = 2, bitDepth = 1),
            decodedPcm = pcmOut,
            output = pcmOut,
            isSourceOriginal = true,
            dsdDeliveryMode = DsdDeliveryMode.DSD_TO_PCM,
            backendKind = OutputBackendKind.AAUDIO_LEGACY_LOW_LATENCY,
            mixerStatus = MixerNegotiationStatus.DEFAULT_MIXER,
        )

        // 1. Bluetooth DSD -> PCM: marks downstream mixer unknown and explains Bluetooth reason
        val btDevice = PlaybackOutputDevice(
            type = AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            productName = "WH-1000XM5",
            category = AudioDeviceCategory.BLUETOOTH,
            mixerStatus = MixerNegotiationStatus.DEFAULT_MIXER,
            backendKind = OutputBackendKind.AAUDIO_LEGACY_LOW_LATENCY,
        )
        val btSummary = checkNotNull(resolveDsdSignalPathSummary(song64, state, btDevice, baseTelemetry, pcmOut))
        assertEquals("DSD64 · 2.8224 MHz · 1-bit", btSummary.sourceFormat.literal)
        assertEquals(R.string.signal_dsd_processing_pcm, btSummary.processing.resource)
        assertEquals(listOf("88.2 kHz · 32-bit float"), btSummary.processing.args)
        assertEquals(R.string.signal_dsd_backend_system_aaudio, btSummary.outputBackend.resource)
        assertTrue(btSummary.downstreamMixerUnknown)
        assertEquals(R.string.signal_dsd_downstream_unknown, btSummary.downstreamStatus.resource)
        assertEquals("bluetooth_output", btSummary.fallbackReasonCode)
        assertEquals(R.string.signal_dsd_reason_bluetooth, btSummary.fallbackReason?.resource)

        // 2. EQ/DSP active reason
        val eqState = state.copy(
            directBypass = false,
            dspSettings = DspSettings(
                parametricEq = ParametricEqSettings(
                    enabled = true,
                    bands = listOf(PeqBand(PeqFilterType.PEAK, 1_000.0, 1.0, 2.0)),
                ),
            ),
        )
        val eqSummary = checkNotNull(resolveDsdSignalPathSummary(song64, eqState, null, baseTelemetry, pcmOut))
        assertEquals("eq_dsp_active", eqSummary.fallbackReasonCode)
        assertEquals(R.string.signal_dsd_reason_eq_dsp, eqSummary.fallbackReason?.resource)

        // 3. 5.1 multi-channel stereo downmix
        val song51 = dsdSong(rateHz = 3_072_000, channels = 6)
        val out96 = PlaybackAudioOutput(96_000, 2, PlaybackPcmEncoding.PCM_FLOAT)
        val mcTelemetry = baseTelemetry.copy(
            input = PlaybackAudioInput(mimeType = "audio/dsd", sampleRateHz = 3_072_000, channelCount = 6, bitDepth = 1),
            decodedPcm = out96,
            output = out96,
            dsdDownmixedToStereo = true,
            dsdConversionReason = "multichannel_downmix_to_stereo",
        )
        val mcSummary = checkNotNull(resolveDsdSignalPathSummary(song51, state.copy(currentSong = song51), null, mcTelemetry, out96))
        assertEquals("DSD64 · 3.072 MHz · 1-bit · 5.1", mcSummary.sourceFormat.literal)
        assertEquals(R.string.signal_dsd_processing_pcm_downmix, mcSummary.processing.resource)
        assertEquals(listOf("96 kHz · 32-bit float", "5.1"), mcSummary.processing.args)
        assertEquals("multichannel_downmix", mcSummary.fallbackReasonCode)
        assertEquals(6, mcSummary.downmixedFromChannels)

        // 4. DoP over Android 14+ Bit-Perfect marks DAC lock status as unknown honestly
        val dopOut = PlaybackAudioOutput(176_400, 2, PlaybackPcmEncoding.PCM_24_BIT)
        val dopDevice = PlaybackOutputDevice(
            type = AudioDeviceInfo.TYPE_USB_DEVICE,
            productName = "Chord Mojo 2",
            category = AudioDeviceCategory.USB_DAC,
            mixerStatus = MixerNegotiationStatus.BIT_PERFECT_ACTIVE,
            backendKind = OutputBackendKind.AAUDIO_MMAP_EXCLUSIVE,
        )
        val dopTelemetry = baseTelemetry.copy(
            dsdDeliveryMode = DsdDeliveryMode.DOP,
            decodedPcm = dopOut,
            output = dopOut,
            mixerStatus = MixerNegotiationStatus.BIT_PERFECT_ACTIVE,
            backendKind = OutputBackendKind.AAUDIO_MMAP_EXCLUSIVE,
        )
        val dopSummary = checkNotNull(resolveDsdSignalPathSummary(song64, state, dopDevice, dopTelemetry, dopOut))
        assertEquals(R.string.signal_dsd_processing_dop, dopSummary.processing.resource)
        assertEquals(listOf("176.4 kHz · 24-bit"), dopSummary.processing.args)
        assertEquals(R.string.signal_dsd_backend_system_bit_perfect, dopSummary.outputBackend.resource)
        assertFalse(dopSummary.downstreamMixerUnknown)
        assertEquals(R.string.signal_dsd_downstream_dop_unknown_lock, dopSummary.downstreamStatus.resource)
        assertEquals("dop_dac_lock_unknown", dopSummary.fallbackReasonCode)

        // 5. Server-transcoded DSD stream retains source metadata while showing received codec
        val txOut = PlaybackAudioOutput(48_000, 2, PlaybackPcmEncoding.PCM_FLOAT)
        val txTelemetry = PlaybackAudioTelemetry(
            queueItemId = "q-dsd-1",
            input = PlaybackAudioInput(mimeType = "audio/opus", sampleRateHz = 48_000, channelCount = 2),
            decodedPcm = txOut,
            output = txOut,
            isSourceOriginal = false,
            dsdDeliveryMode = DsdDeliveryMode.NONE,
            pluginSourceFormat = "DSD64",
        )
        val txSummary = checkNotNull(resolveDsdSignalPathSummary(song64, state, btDevice, txTelemetry, txOut))
        assertTrue(txSummary.isServerTranscoded)
        assertEquals(R.string.signal_dsd_source_transcoded_note, txSummary.sourceFormat.resource)
        assertEquals(R.string.signal_dsd_processing_server_transcoded, txSummary.processing.resource)
        assertEquals("server_transcoded", txSummary.fallbackReasonCode)
    }

    @Test
    fun overallStatusMarksDsdToPcmAsConvertedAndClearsStaleChainOnTrackSwitch() {
        val song64 = dsdSong(rateHz = 2_822_400)
        val out = PlaybackAudioOutput(88_200, 2, PlaybackPcmEncoding.PCM_FLOAT)
        val changes = PlaybackPcmChanges.between(out, out)
        val telemetry = PlaybackAudioTelemetry(
            queueItemId = "q-dsd",
            dsdDeliveryMode = DsdDeliveryMode.DSD_TO_PCM,
            mixerStatus = MixerNegotiationStatus.BIT_PERFECT_ACTIVE,
        )
        val status = resolveSignalPathOverallStatus(
            mediaInfo = PlayerMediaInfo(badgeLabel = "Hi-Res Lossless", isAtmos = false, isLosslessBadge = true, isSourceLossless = true),
            playbackState = PlaybackUiState(directBypass = true),
            appliedGainDb = null,
            output = out,
            changes = changes,
            device = PlaybackOutputDevice(
                type = AudioDeviceInfo.TYPE_USB_DEVICE,
                productName = "DAC",
                mixerStatus = MixerNegotiationStatus.BIT_PERFECT_ACTIVE,
            ),
            telemetry = telemetry,
        )
        assertEquals(R.string.signal_status_converted, status.label.resource)
        assertEquals(SignalPathTone.WARNING, status.tone)

        // Switching to a FLAC track immediately drops DSD summary even if stale DSD telemetry is passed
        val flacSong = Song(
            id = "flac-2",
            serverId = localServer,
            title = "FLAC Track",
            displayArtist = "Artist",
            suffix = "flac",
            contentType = "audio/flac",
            bitDepth = 24,
            samplingRateHz = 96_000,
        )
        val flacState = PlaybackUiState(
            currentSong = flacSong,
            queueSnapshot = PlaybackQueueSnapshot(
                items = persistentListOf(PlaybackQueueItem(queueItemId = "q-flac-2", song = flacSong, section = QueueSection.CURRENT, originalIndex = 0)),
                currentIndex = 0,
            ),
        )
        assertNull(resolveDsdSignalPathSummary(flacSong, flacState, null, telemetry, out))
    }

    @Test
    fun mapsDsdErrorCodesRegistersAutomationTargetAndExposesDsdStateExtras() {
        assertEquals(
            R.string.playback_banner_error_dsd_dst_unsupported,
            resolvePlaybackErrorStringRes("ERROR_CODE_DSD_DST_UNSUPPORTED"),
        )
        assertEquals(
            R.string.playback_banner_error_dsd_malformed,
            resolvePlaybackErrorStringRes("ERROR_CODE_DSD_MALFORMED"),
        )

        // Automation target catalog & planner registration
        val contributorTargets = PlayerAutomationContributor().targets().map { it.id }
        assertTrue("player.signal_path.dsd_fallback_reason" in contributorTargets)
        val catalogDescriptor = UiTargetCatalogSpec.ALL_TARGETS.firstOrNull {
            it.id == "player.signal_path.dsd_fallback_reason"
        }
        assertNotNull(catalogDescriptor)
        assertEquals(listOf("player.signal_path.sheet"), catalogDescriptor!!.supportedVia)

        val plan = UiNavigationPlanner.plan(
            snapshot = UiHostSnapshot(currentTab = "home", currentPage = "player", isPlayerExpanded = true),
            targetId = "player.signal_path.dsd_fallback_reason",
        )
        assertTrue(plan.reachable)
        assertTrue(plan.steps.any { it.to == "player.signal_path.sheet" })

        // /v1/state extras expose dsdDeliveryMode, dsdSampleRateHz, outputBackendKind
        val song = dsdSong(rateHz = 5_644_800)
        val queueItem = PlaybackQueueItem(queueItemId = "q-dsd-128", song = song, section = QueueSection.CURRENT, originalIndex = 0)
        val dsdPlayback = PlaybackUiState(
            isPlaying = true,
            currentSong = song,
            queueSnapshot = PlaybackQueueSnapshot(items = persistentListOf(queueItem), currentIndex = 0),
            audioTelemetry = PlaybackAudioTelemetry(
                queueItemId = "q-dsd-128",
                input = PlaybackAudioInput(mimeType = "audio/dsd", sampleRateHz = 5_644_800, channelCount = 2, bitDepth = 1),
                dsdDeliveryMode = DsdDeliveryMode.DSD_TO_PCM,
                backendKind = OutputBackendKind.AAUDIO_MMAP_EXCLUSIVE,
            ),
        )
        var currentState = dsdPlayback
        val provider = AppAutomationStateProvider(
            activeServerIdProvider = { localServer },
            sessionEpochProvider = { 1L },
            playbackStateProvider = { currentState },
            currentRouteProvider = { "player" },
        )
        val dsdSnap = provider.currentHostState()
        assertEquals("dsd_to_pcm", dsdSnap.extras[AppAutomationStateProvider.EXTRA_DSD_DELIVERY_MODE])
        assertEquals("5644800", dsdSnap.extras[AppAutomationStateProvider.EXTRA_DSD_SAMPLE_RATE_HZ])
        assertEquals("aaudio_mmap_exclusive", dsdSnap.extras[AppAutomationStateProvider.EXTRA_OUTPUT_BACKEND_KIND])

        // Track switch to non-DSD immediately resets dsdDeliveryMode to "none" and omits dsdSampleRateHz
        val mp3 = Song(id = "mp3-1", serverId = localServer, title = "MP3", displayArtist = "A", suffix = "mp3", samplingRateHz = 44_100)
        currentState = dsdPlayback.copy(
            currentSong = mp3,
            queueSnapshot = PlaybackQueueSnapshot(
                items = persistentListOf(PlaybackQueueItem(queueItemId = "q-mp3", song = mp3, section = QueueSection.CURRENT, originalIndex = 0)),
                currentIndex = 0,
            ),
        )
        val switchedSnap = provider.currentHostState()
        assertEquals("none", switchedSnap.extras[AppAutomationStateProvider.EXTRA_DSD_DELIVERY_MODE])
        assertNull(switchedSnap.extras[AppAutomationStateProvider.EXTRA_DSD_SAMPLE_RATE_HZ])
    }
}
