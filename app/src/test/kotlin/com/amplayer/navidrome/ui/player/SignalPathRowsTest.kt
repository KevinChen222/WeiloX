package com.amplayer.navidrome.ui.player

import android.media.AudioDeviceInfo
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.model.AudioDeviceCategory
import com.amplayer.navidrome.core.model.DitherMode
import com.amplayer.navidrome.core.model.DsdDeliveryMode
import com.amplayer.navidrome.core.model.DspSettings
import com.amplayer.navidrome.core.model.LimiterSettings
import com.amplayer.navidrome.core.model.MixerNegotiationStatus
import com.amplayer.navidrome.core.model.OutputBackendKind
import com.amplayer.navidrome.core.model.ParametricEqSettings
import com.amplayer.navidrome.core.model.PeqBand
import com.amplayer.navidrome.core.model.PeqFilterType
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.playback.PlaybackAudioDecoderMode
import com.amplayer.navidrome.core.playback.PlaybackAudioInput
import com.amplayer.navidrome.core.playback.PlaybackAudioOutput
import com.amplayer.navidrome.core.playback.PlaybackAudioSourceKind
import com.amplayer.navidrome.core.playback.PlaybackAudioTelemetry
import com.amplayer.navidrome.core.playback.PlaybackOutputDevice
import com.amplayer.navidrome.core.playback.PlaybackPcmChanges
import com.amplayer.navidrome.core.playback.PlaybackPcmEncoding
import com.amplayer.navidrome.core.playback.PlaybackUiState
import com.amplayer.navidrome.core.playback.media.probe.AudioCodec
import com.amplayer.navidrome.core.playback.media.probe.AudioTrackInfo
import com.amplayer.navidrome.data.NowPlayingBadgeMode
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
        assertEquals("Opus 96kbps", info.badgeLabel)
        assertEquals(
            "Opus",
            playerMediaInfo(
                source,
                track = null,
                sourceInput = null,
                telemetry = telemetry,
                badgeMode = NowPlayingBadgeMode.CODEC_FORMAT,
            ).badgeLabel,
        )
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

    @Test
    fun aaudioBackendBufferXrunsAndMixerNegotiationAndBtCodecRenderAccurately() {
        val device = PlaybackOutputDevice(
            type = AudioDeviceInfo.TYPE_USB_DEVICE,
            productName = "Chord Mojo 2",
            category = AudioDeviceCategory.USB_DAC,
            mixerStatus = MixerNegotiationStatus.BIT_PERFECT_ACTIVE,
            mixerDetail = "192000 Hz · PCM_24_BIT_PACKED",
            backendKind = OutputBackendKind.AAUDIO_MMAP_EXCLUSIVE,
            bufferCapacityFrames = 2048,
            xRunCount = 1,
        )
        val actual = PlaybackAudioOutput(192_000, 2, PlaybackPcmEncoding.PCM_24_BIT)
        val changes = PlaybackPcmChanges.between(actual, actual)
        val outputRows = signalPathOutputRows(actual, changes, device).toMap()
        assertEquals(R.string.signal_backend_aaudio_mmap_exclusive, outputRows[R.string.signal_output_backend]?.resource)
        assertEquals(R.string.signal_buffer_frames_value, outputRows[R.string.signal_buffer_frames]?.resource)
        assertEquals(listOf(2048), outputRows[R.string.signal_buffer_frames]?.args)
        assertEquals("1", outputRows[R.string.signal_xrun_count]?.literal)

        val routeRows = signalPathRouteRows(device).toMap()
        assertEquals(R.string.signal_mixer_bit_perfect, routeRows[R.string.signal_mixer_negotiation]?.resource)
        assertEquals("192000 Hz · PCM_24_BIT_PACKED", routeRows[R.string.signal_mixer_detail]?.literal)

        val btDevice = PlaybackOutputDevice(
            type = AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            productName = "WH-1000XM5",
            bluetoothCodecLabel = "LDAC",
            mixerStatus = MixerNegotiationStatus.DEFAULT_MIXER,
            backendKind = OutputBackendKind.AAUDIO_LEGACY_LOW_LATENCY,
        )
        val btRouteRows = signalPathRouteRows(btDevice).toMap()
        assertEquals("LDAC", btRouteRows[R.string.signal_bt_codec]?.literal)
        assertEquals(R.string.signal_mixer_default, btRouteRows[R.string.signal_mixer_negotiation]?.resource)
    }

    @Test
    fun dspProcessingRowsListActiveStagesAndBypassAllInDirectMode() {
        val activeDsp = DspSettings(
            parametricEq = ParametricEqSettings(
                enabled = true,
                bands = listOf(
                    PeqBand(PeqFilterType.PEAK, 100.0, 1.4, 3.0),
                    PeqBand(PeqFilterType.HIGH_SHELF, 8000.0, 0.7, -1.5),
                ),
            ),
            crossfeed = 0.35f,
            balance = -0.25f,
            mono = true,
            limiter = LimiterSettings(enabled = true, thresholdDb = -1.5),
            dither = DitherMode.TPDF,
        )
        val output = PlaybackAudioOutput(96_000, 2, PlaybackPcmEncoding.PCM_FLOAT)
        val changes = PlaybackPcmChanges.between(output, output)
        val activeRows = signalPathProcessingRows(
            PlaybackUiState(directBypass = false, dspSettings = activeDsp),
            appliedGainDb = -3.2,
            changes = changes,
        ).toMap()
        assertEquals(R.string.signal_disabled, activeRows[R.string.signal_direct]?.resource)
        assertEquals(R.string.signal_peq_active_bands, activeRows[R.string.signal_peq]?.resource)
        assertEquals(listOf(2), activeRows[R.string.signal_peq]?.args)
        assertEquals("35%", activeRows[R.string.signal_crossfeed]?.literal)
        assertEquals("L 25%", activeRows[R.string.signal_balance]?.literal)
        assertEquals(R.string.signal_enabled, activeRows[R.string.signal_mono]?.resource)
        assertEquals(R.string.signal_limiter_active_db, activeRows[R.string.signal_limiter]?.resource)
        assertEquals(listOf(-1.5), activeRows[R.string.signal_limiter]?.args)
        assertEquals(R.string.signal_enabled, activeRows[R.string.signal_dither]?.resource)

        val directRows = signalPathProcessingRows(
            PlaybackUiState(directBypass = true, dspSettings = activeDsp),
            appliedGainDb = -3.2,
            changes = changes,
        ).toMap()
        assertEquals(R.string.signal_enabled, directRows[R.string.signal_direct]?.resource)
        assertEquals(R.string.signal_direct_bypassed_all, directRows[R.string.signal_dsp_status]?.resource)
        assertFalse(R.string.signal_peq in directRows)
        assertFalse(R.string.signal_crossfeed in directRows)
        assertFalse(R.string.signal_limiter in directRows)
    }

    @Test
    fun dsdDeliveryModePcmConversionAppearsInOutputRowsWhenPlayingDsd() {
        val output = PlaybackAudioOutput(176_400, 2, PlaybackPcmEncoding.PCM_24_BIT)
        val changes = PlaybackPcmChanges.between(output, output)
        val telemetry = PlaybackAudioTelemetry(
            queueItemId = "dsd-pcm",
            dsdDeliveryMode = DsdDeliveryMode.DSD_TO_PCM,
        )
        val rows = signalPathOutputRows(output, changes, device = null, telemetry = telemetry).toMap()
        assertEquals(R.string.signal_dsd_delivery_pcm, rows[R.string.signal_dsd_delivery]?.resource)

        val nonDsdRows = signalPathOutputRows(
            output,
            changes,
            device = null,
            telemetry = telemetry.copy(dsdDeliveryMode = DsdDeliveryMode.NONE),
        ).toMap()
        assertFalse(R.string.signal_dsd_delivery in nonDsdRows)
    }

    @Test
    fun dsdDeliveryModeDopAppearsInOutputRowsWhenVerifiedBitPerfect() {
        val device = PlaybackOutputDevice(
            type = AudioDeviceInfo.TYPE_USB_DEVICE,
            productName = "Chord Mojo 2",
            category = AudioDeviceCategory.USB_DAC,
            mixerStatus = MixerNegotiationStatus.BIT_PERFECT_ACTIVE,
            backendKind = OutputBackendKind.AAUDIO_MMAP_EXCLUSIVE,
        )
        val output = PlaybackAudioOutput(176_400, 2, PlaybackPcmEncoding.PCM_24_BIT)
        val changes = PlaybackPcmChanges.between(output, output)
        val telemetry = PlaybackAudioTelemetry(
            queueItemId = "dsd-dop",
            backendKind = OutputBackendKind.AAUDIO_MMAP_EXCLUSIVE,
            mixerStatus = MixerNegotiationStatus.BIT_PERFECT_ACTIVE,
            dsdDeliveryMode = DsdDeliveryMode.DOP,
        )
        val rows = signalPathOutputRows(output, changes, device = device, telemetry = telemetry).toMap()
        assertEquals(R.string.signal_dsd_delivery_dop, rows[R.string.signal_dsd_delivery]?.resource)
        assertEquals(R.string.signal_backend_aaudio_mmap_exclusive, rows[R.string.signal_output_backend]?.resource)
    }

    @Test
    fun dsd64TrackRendersHiResFormattedMHzBitrateAndBuiltInDsdDecoderInSignalPath() {
        val song = Song(
            id = "dsd64-happy",
            serverId = ServerId("local-folder"),
            title = "Happy",
            displayArtist = "The Rolling Stones",
            suffix = "dsf",
            contentType = "audio/dsf",
            bitDepth = 1,
            samplingRateHz = 2_822_400,
            channelCount = 2,
            bitRateKbps = 5644,
        )
        val probedTrack = AudioTrackInfo(
            codec = AudioCodec.DSD,
            sampleRateHz = 2_822_400,
            channelCount = 2,
            channelLayout = "FL / FR",
            bitDepth = 1,
            averageBitrateBps = 5_644_800L,
        )
        val input = PlaybackAudioInput(
            mimeType = "audio/dsd",
            sampleRateHz = 2_822_400,
            channelCount = 2,
            bitDepth = 1,
            bitrateBps = 5_644_800,
        )
        val telemetry = PlaybackAudioTelemetry(
            queueItemId = "q-dsd",
            input = input,
            decoderName = "DsdExtractor",
            decoderMode = PlaybackAudioDecoderMode.DSD_EXTRACTOR,
            decodedPcm = PlaybackAudioOutput(88_200, 2, PlaybackPcmEncoding.PCM_FLOAT),
            isSourceOriginal = true,
            sourceKind = PlaybackAudioSourceKind.LOCAL_FILE,
            dsdDeliveryMode = DsdDeliveryMode.DSD_TO_PCM,
        )

        val info = playerMediaInfo(
            song = song,
            track = probedTrack,
            sourceInput = input,
            telemetry = telemetry,
            includeDetails = true,
        )
        assertEquals("Hi-Res Lossless", info.badgeLabel)
        assertEquals(true, info.isLosslessBadge)
        assertEquals(
            "DSD",
            playerMediaInfo(
                song = song,
                track = probedTrack,
                sourceInput = input,
                telemetry = telemetry,
                includeDetails = false,
                badgeMode = NowPlayingBadgeMode.CODEC_FORMAT,
            ).badgeLabel,
        )
        val source = info.sourceRows.toMap()
        assertEquals(R.string.signal_hi_res, source[R.string.signal_source_quality]?.resource)
        assertEquals("DSF", source[R.string.signal_container]?.literal)
        assertEquals("DSD", source[R.string.signal_codec]?.literal)
        assertEquals("2.8224 MHz (DSD64)", source[R.string.signal_sample_rate]?.literal)
        assertEquals("1 bit", source[R.string.signal_source_depth]?.literal)
        assertEquals("5644.8 kb/s", source[R.string.signal_bitrate]?.literal)

        val decoder = info.decoderRows.toMap()
        assertEquals(R.string.signal_dsd_extractor, decoder[R.string.signal_decoder_state]?.resource)
        assertEquals("DsdExtractor", decoder[R.string.signal_decoder_name]?.literal)
        assertEquals("2.8224 MHz (DSD64)", decoder[R.string.signal_input_rate]?.literal)
        assertEquals("5644.8 kb/s", decoder[R.string.signal_bitrate]?.literal)
        assertEquals("88200 Hz", decoder[R.string.signal_decoded_rate]?.literal)

        val dsd128 = playerMediaInfo(
            song = song.copy(samplingRateHz = 5_644_800),
            track = probedTrack.copy(sampleRateHz = 5_644_800, averageBitrateBps = 11_289_600L),
            sourceInput = null,
            telemetry = null,
            includeDetails = true,
        ).sourceRows.toMap()
        assertEquals("5.6448 MHz (DSD128)", dsd128[R.string.signal_sample_rate]?.literal)
        assertEquals("11289.6 kb/s", dsd128[R.string.signal_bitrate]?.literal)

        val dsd256 = playerMediaInfo(
            song = song.copy(samplingRateHz = 11_289_600),
            track = probedTrack.copy(sampleRateHz = 11_289_600),
            sourceInput = null,
            telemetry = null,
            includeDetails = true,
        ).sourceRows.toMap()
        assertEquals("11.2896 MHz (DSD256)", dsd256[R.string.signal_sample_rate]?.literal)
    }

    @Test
    fun usbDacCapabilitiesNegotiatedHardwareFormatAndDopFallbackRenderInSignalPath() {
        val device = PlaybackOutputDevice(
            type = AudioDeviceInfo.TYPE_USB_HEADSET,
            productName = "USB-Audio - SIMGOT DEW0",
            category = AudioDeviceCategory.USB_DAC,
            supportedSampleRatesHz = listOf(44_100, 48_000, 96_000, 192_000),
            supportedPcmEncodings = listOf(
                PlaybackPcmEncoding.PCM_16_BIT,
                PlaybackPcmEncoding.PCM_24_BIT,
                PlaybackPcmEncoding.PCM_32_BIT,
                PlaybackPcmEncoding.PCM_FLOAT,
            ),
            supportsBitPerfectMixer = false,
            mixerStatus = MixerNegotiationStatus.DEFAULT_MIXER,
            backendKind = OutputBackendKind.AUDIOTRACK,
            dopFallbackReason = "HAL does not expose Bit-Perfect mixer",
        )
        val output = PlaybackAudioOutput(44_100, 2, PlaybackPcmEncoding.PCM_FLOAT)
        val changes = PlaybackPcmChanges.between(output, output)
        val telemetry = PlaybackAudioTelemetry(
            queueItemId = "dsd-fallback",
            dsdDeliveryMode = DsdDeliveryMode.DSD_TO_PCM,
            supportsBitPerfectMixer = false,
            dopFallbackReason = "HAL does not expose Bit-Perfect mixer",
        )
        val outputRows = signalPathOutputRows(output, changes, device = device, telemetry = telemetry).toMap()
        assertEquals(R.string.signal_dsd_delivery_pcm, outputRows[R.string.signal_dsd_delivery]?.resource)
        assertEquals("HAL does not expose Bit-Perfect mixer", outputRows[R.string.signal_dsd_dop_fallback]?.literal)

        val routeRows = signalPathRouteRows(device, telemetry).toMap()
        assertEquals("44.1 / 48 / 96 / 192 kHz", routeRows[R.string.signal_dac_supported_rates]?.literal)
        assertEquals("16 / 24 / 32-bit · Float", routeRows[R.string.signal_dac_supported_depths]?.literal)
        assertEquals(R.string.signal_dac_bit_perfect_no, routeRows[R.string.signal_dac_bit_perfect_support]?.resource)
        assertEquals(R.string.signal_system_unavailable, routeRows[R.string.signal_hardware_format]?.resource)

        // When Bit-Perfect negotiated or AAudio hardware format is observed, render it instead of unavailable.
        val bitPerfectDevice = device.copy(
            supportsBitPerfectMixer = true,
            mixerStatus = MixerNegotiationStatus.BIT_PERFECT_ACTIVE,
            negotiatedSampleRateHz = 192_000,
            negotiatedPcmEncoding = PlaybackPcmEncoding.PCM_32_BIT,
        )
        val bpRows = signalPathRouteRows(bitPerfectDevice).toMap()
        assertEquals(R.string.signal_dac_bit_perfect_yes, bpRows[R.string.signal_dac_bit_perfect_support]?.resource)
        assertEquals("192000 Hz · PCM 32 bit", bpRows[R.string.signal_hardware_format]?.literal)
    }

    @Test
    fun overallSignalPathStatusClassifiesBitPerfectDirectEnhancedAndWarningStates() {
        val output = PlaybackAudioOutput(192_000, 2, PlaybackPcmEncoding.PCM_24_BIT)
        val sameChanges = PlaybackPcmChanges.between(output, output)
        val hiResMedia = PlayerMediaInfo(badgeLabel = "Hi-Res Lossless", isAtmos = false)

        val bitPerfectStatus = resolveSignalPathOverallStatus(
            mediaInfo = hiResMedia,
            playbackState = PlaybackUiState(directBypass = true),
            appliedGainDb = null,
            output = output,
            changes = sameChanges,
            device = PlaybackOutputDevice(
                type = AudioDeviceInfo.TYPE_USB_DEVICE,
                productName = "Chord Mojo 2",
                mixerStatus = MixerNegotiationStatus.BIT_PERFECT_ACTIVE,
                backendKind = OutputBackendKind.AAUDIO_MMAP_EXCLUSIVE,
            ),
            telemetry = null,
        )
        assertEquals(R.string.signal_status_bit_perfect, bitPerfectStatus.label.resource)
        assertEquals(SignalPathTone.BIT_PERFECT, bitPerfectStatus.tone)
        assertEquals(5, bitPerfectStatus.stageTones.size)
        assertEquals(SignalPathTone.BIT_PERFECT, bitPerfectStatus.stageTones[4])
        assertEquals(R.string.signal_badge_mixer_bit_perfect, bitPerfectStatus.stageStatusLabels[4]?.resource)

        val activeDspStatus = resolveSignalPathOverallStatus(
            mediaInfo = hiResMedia,
            playbackState = PlaybackUiState(
                directBypass = false,
                dspSettings = DspSettings(
                    parametricEq = ParametricEqSettings(
                        enabled = true,
                        bands = listOf(PeqBand(PeqFilterType.PEAK, 1_000.0, 1.4, 3.0)),
                    ),
                ),
            ),
            appliedGainDb = null,
            output = output,
            changes = sameChanges,
            device = null,
            telemetry = null,
        )
        assertEquals(R.string.signal_status_dsp_enhanced, activeDspStatus.label.resource)
        assertEquals(SignalPathTone.ENHANCED, activeDspStatus.tone)
        assertEquals(SignalPathTone.ENHANCED, activeDspStatus.stageTones[2])
        assertEquals(R.string.signal_badge_dsp_active, activeDspStatus.stageStatusLabels[2]?.resource)

        val resampledChanges = PlaybackPcmChanges.between(
            decoded = PlaybackAudioOutput(192_000, 2, PlaybackPcmEncoding.PCM_24_BIT),
            written = PlaybackAudioOutput(48_000, 2, PlaybackPcmEncoding.PCM_16_BIT),
        )
        val warningStatus = resolveSignalPathOverallStatus(
            mediaInfo = hiResMedia,
            playbackState = PlaybackUiState(directBypass = true),
            appliedGainDb = null,
            output = PlaybackAudioOutput(48_000, 2, PlaybackPcmEncoding.PCM_16_BIT),
            changes = resampledChanges,
            device = null,
            telemetry = null,
        )
        assertEquals(R.string.signal_status_converted, warningStatus.label.resource)
        assertEquals(SignalPathTone.WARNING, warningStatus.tone)
        assertEquals(SignalPathTone.WARNING, warningStatus.stageTones[2])
        assertEquals(SignalPathTone.WARNING, warningStatus.stageTones[3])

        // Localized quality-label mode ("无损" / "高解析度无损") preserves Stage 1 BIT_PERFECT tone
        val localizedLosslessMedia = PlayerMediaInfo(
            badgeLabel = "无损",
            isAtmos = false,
            isLosslessBadge = true,
            isSourceLossless = true,
        )
        val localizedStatus = resolveSignalPathOverallStatus(
            mediaInfo = localizedLosslessMedia,
            playbackState = PlaybackUiState(directBypass = false),
            appliedGainDb = null,
            output = PlaybackAudioOutput(44_100, 2, PlaybackPcmEncoding.PCM_16_BIT),
            changes = PlaybackPcmChanges.between(
                PlaybackAudioOutput(44_100, 2, PlaybackPcmEncoding.PCM_16_BIT),
                PlaybackAudioOutput(44_100, 2, PlaybackPcmEncoding.PCM_16_BIT),
            ),
            device = null,
            telemetry = null,
        )
        assertEquals(SignalPathTone.BIT_PERFECT, localizedStatus.stageTones[0])
        assertEquals(R.string.signal_status_lossless_path, localizedStatus.label.resource)
        assertEquals(SignalPathTone.BIT_PERFECT, localizedStatus.tone)

        // Lossy source (e.g. MP3) on a clean pass-through path must label the DSP path without a green lossless badge.
        val lossyMp3Media = PlayerMediaInfo(
            badgeLabel = "MP3",
            isAtmos = false,
            isLosslessBadge = false,
            isSourceLossless = false,
        )
        val lossyStatus = resolveSignalPathOverallStatus(
            mediaInfo = lossyMp3Media,
            playbackState = PlaybackUiState(directBypass = false),
            appliedGainDb = null,
            output = PlaybackAudioOutput(44_100, 2, PlaybackPcmEncoding.PCM_16_BIT),
            changes = PlaybackPcmChanges.between(
                PlaybackAudioOutput(44_100, 2, PlaybackPcmEncoding.PCM_16_BIT),
                PlaybackAudioOutput(44_100, 2, PlaybackPcmEncoding.PCM_16_BIT),
            ),
            device = null,
            telemetry = null,
        )
        assertEquals(SignalPathTone.NEUTRAL, lossyStatus.stageTones[0])
        assertEquals(R.string.signal_status_lossless_dsp_path, lossyStatus.label.resource)
        assertEquals(SignalPathTone.NEUTRAL, lossyStatus.tone)
    }

    @Test
    fun overlayScrimDismissesOnlyOnCleanUnconsumedTapWhileVisible() {
        assertEquals(
            true,
            NowPlayingGlassOverlayMath.shouldDismissOnScrimRelease(
                isVisible = true,
                exceededTouchSlop = false,
                childConsumedGesture = false,
            ),
        )
        assertFalse(
            NowPlayingGlassOverlayMath.shouldDismissOnScrimRelease(
                isVisible = true,
                exceededTouchSlop = true,
                childConsumedGesture = false,
            ),
        )
        assertFalse(
            NowPlayingGlassOverlayMath.shouldDismissOnScrimRelease(
                isVisible = true,
                exceededTouchSlop = false,
                childConsumedGesture = true,
            ),
        )
        assertFalse(
            NowPlayingGlassOverlayMath.shouldDismissOnScrimRelease(
                isVisible = false,
                exceededTouchSlop = false,
                childConsumedGesture = false,
            ),
        )
    }
}
