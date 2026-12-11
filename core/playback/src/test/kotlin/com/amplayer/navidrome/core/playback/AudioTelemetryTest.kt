package com.amplayer.navidrome.core.playback

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.util.UnstableApi
import com.amplayer.navidrome.core.model.AudioFormat
import com.amplayer.navidrome.core.model.DsdDeliveryMode
import com.amplayer.navidrome.core.model.TranscodeProfile
import com.amplayer.navidrome.core.playback.cache.ResolvedPluginStreamTelemetry
import com.amplayer.navidrome.core.source.AudioQualityTier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@UnstableApi
class AudioTelemetryTest {
    private val tracker = AudioTelemetryTracker<Int>()
    private val first = AudioPeriodKey("queue-1", 1)
    private val next = AudioPeriodKey("queue-2", 2)
    private val aac = PlaybackAudioInput(mimeType = "audio/mp4a-latm", codecs = "mp4a.40.2", bitrateBps = 192_000)
    private val flac = PlaybackAudioInput(mimeType = "audio/flac")
    private val output = PlaybackAudioOutput(48_000, 2, PlaybackPcmEncoding.PCM_16_BIT)
    private val codec = ObservedAudioDecoder("c2.vendor.aac.decoder", PlaybackAudioDecoderMode.MEDIA_CODEC_HARDWARE)
    private val ffmpeg = ObservedAudioDecoder("ffmpeg6.0-flac", PlaybackAudioDecoderMode.FFMPEG)

    @Test
    fun readingAheadAndLateEventsStayWithTheirOwnPeriod() {
        tracker.onDecoderInitialized(first, codec)
        tracker.onInput(first, aac, null, null)
        tracker.onOutput(first, output, null)
        tracker.onDecoderInitialized(next, ffmpeg)
        tracker.onInput(next, flac, null, null)

        assertEquals(PlaybackAudioTelemetry("queue-1", aac, codec.name, codec.mode, output), tracker.snapshot(first))
        assertEquals(PlaybackAudioTelemetry("queue-2", flac, ffmpeg.name, ffmpeg.mode), tracker.snapshot(next))

        tracker.onDecoderReleased(first, codec.name)
        tracker.onOutput(first, output, null)
        assertEquals(PlaybackAudioTelemetry("queue-2", flac, ffmpeg.name, ffmpeg.mode), tracker.snapshot(next))
    }

    @Test
    fun sameQueueEntryWithRecreatedSourceDoesNotInheritDecoderOrSink() {
        tracker.onDecoderInitialized(first, codec)
        tracker.onInput(first, aac, null, null)
        tracker.onOutput(first, output, null)
        val rebuilt = AudioPeriodKey(first.queueItemId, 3)

        assertEquals(PlaybackAudioTelemetry(first.queueItemId, flac), tracker.snapshot(rebuilt, flac))
        tracker.clear()
        assertNull(tracker.snapshot(first))
    }

    @Test
    fun platformReuseMustBeReportedToCarryDecoderAcrossPeriods() {
        tracker.onDecoderInitialized(first, codec)
        tracker.onInput(first, aac, null, null)
        tracker.onOutput(first, output, null)
        tracker.onInput(next, aac, null, codec)

        assertEquals(codec.mode, tracker.snapshot(next)?.decoderMode)
        assertEquals(codec.name, tracker.snapshot(next)?.decoderName)
        assertNull(tracker.snapshot(next)?.output)
    }

    @Test
    fun changedInputInvalidatesPreviousDecoderAndOutput() {
        tracker.onDecoderInitialized(first, codec)
        tracker.onInput(first, aac, null, null)
        tracker.onOutput(first, output, null)
        tracker.onInput(first, flac, null, null)

        assertEquals(PlaybackAudioTelemetry(first.queueItemId, flac), tracker.snapshot(first))
        tracker.onDecoderInitialized(first, ffmpeg)
        tracker.onDecoderReleased(first, codec.name)
        tracker.onOutput(first, output, null)
        assertEquals(PlaybackAudioTelemetry(first.queueItemId, flac, ffmpeg.name, ffmpeg.mode, output), tracker.snapshot(first))
    }

    @Test
    fun localApeKeepsOriginalTrackObservationFromItsPlatformDecoder() {
        val pcm = PlaybackAudioInput(mimeType = "audio/raw", formatId = "ape-track")
        val ape = PlaybackAudioInput(mimeType = "audio/x-ape", bitrateBps = 535_000)
        val apeCodec = ObservedAudioDecoder("c2.vendor.ape.decoder", PlaybackAudioDecoderMode.MEDIA_CODEC_SOFTWARE)
        tracker.onInput(first, pcm, ApeDecoderObservation(ape, apeCodec), null)
        tracker.onOutput(first, output, null)

        assertEquals(
            PlaybackAudioTelemetry(first.queueItemId, ape.copy(formatId = "ape-track"), apeCodec.name, apeCodec.mode, output),
            tracker.snapshot(first),
        )
    }

    @Test
    fun trackFormatUsesAverageBitrateAndExposesPcmDepthWhenReported() {
        val format = Format.Builder()
            .setId("2")
            .setContainerMimeType("audio/wav")
            .setSampleMimeType("audio/raw")
            .setCodecs("test-codec")
            .setAverageBitrate(2_304_000)
            .setPeakBitrate(2_500_000)
            .setSampleRate(48_000)
            .setChannelCount(2)
            .setPcmEncoding(C.ENCODING_PCM_24BIT)
            .build()
        assertEquals(
            PlaybackAudioInput("audio/raw", "test-codec", 2_304_000, 48_000, 2, "2", "audio/wav", PlaybackPcmEncoding.PCM_24_BIT),
            format.toAudioInput(),
        )
        assertEquals(24, format.toAudioInput().bitDepth)
        assertEquals(PlaybackAudioInput(), Format.Builder().setPeakBitrate(200_000).build().toAudioInput())
    }

    @Test
    fun decodedPcmIsScopedToItsPeriodAndCanBeObservedWithoutTrackInitialization() {
        tracker.onInput(first, flac, null, null)
        val decoded = PlaybackAudioOutput(192_000, 6, PlaybackPcmEncoding.PCM_24_BIT)
        tracker.onDecodedPcm(first, decoded)
        tracker.onOutput(first, output, null)
        assertEquals(decoded, tracker.snapshot(first)?.decodedPcm)
        assertNull(tracker.snapshot(next, flac)?.decodedPcm)
        tracker.onOutputReleased(first)
        assertEquals(PlaybackAudioTelemetry(first.queueItemId, flac, decodedPcm = decoded), tracker.snapshot(first))
        tracker.onInput(first, aac, null, null)
        assertNull(tracker.snapshot(first)?.decodedPcm)
    }

    @Test
    fun pcmChangesRequireObservationsAndDetectNarrowingAndRateConversion() {
        val decoded = PlaybackAudioOutput(192_000, 6, PlaybackPcmEncoding.PCM_24_BIT)
        assertEquals(PlaybackPcmChanges(null, null, null), PlaybackPcmChanges.between(null, output))
        assertEquals(PlaybackPcmChanges(true, true, true), PlaybackPcmChanges.between(decoded, output))
        val float = decoded.copy(pcmEncoding = PlaybackPcmEncoding.PCM_FLOAT)
        assertEquals(PlaybackPcmChanges(false, false, false), PlaybackPcmChanges.between(decoded, float))
        assertEquals(true, PlaybackPcmChanges.between(decoded.copy(pcmEncoding = PlaybackPcmEncoding.PCM_32_BIT), float).precisionReduced)
        assertEquals(true, PlaybackPcmChanges.between(float, output).precisionReduced)
    }

    @Test
    fun dsdSourceClockAndDepthAreIndependentOfPcmCarrier() {
        val format = Format.Builder().setSampleMimeType("audio/raw").setChannelCount(2)
            .setSampleRate(176_400).setPcmEncoding(C.ENCODING_PCM_FLOAT)
            .setCustomData(DsdDeliveryObservation(DsdDeliveryMode.DSD_TO_PCM, 11_289_600)).build()
        val input = format.toAudioInput()
        assertEquals("audio/dsd", input.mimeType)
        assertEquals(11_289_600, input.sampleRateHz)
        assertEquals(1, input.bitDepth)
        assertNull(input.pcmEncoding)
        assertEquals(PlaybackAudioOutput(176_400, 2, PlaybackPcmEncoding.PCM_FLOAT), format.toDecodedPcm())
    }

    @Test
    fun decodedFormatRejectsCompressedInput() {
        val builder = Format.Builder().setSampleRate(48_000).setChannelCount(2).setPcmEncoding(C.ENCODING_PCM_FLOAT)
        assertNull(builder.setSampleMimeType("audio/flac").build().toDecodedPcm())
        assertEquals(PlaybackAudioOutput(48_000, 2, PlaybackPcmEncoding.PCM_FLOAT), builder.setSampleMimeType("audio/raw").build().toDecodedPcm())
    }

    @Test
    fun decoderModeComesFromDecoderIdentityAndPlatformFlags() {
        assertEquals(ffmpeg, ObservedAudioDecoder.fromRenderer(ffmpeg.name) { error("FFmpeg is not a platform codec") })
        assertEquals(codec, ObservedAudioDecoder.fromRenderer(codec.name) { mediaCodecDecoderMode(false, true) })
        assertEquals(PlaybackAudioDecoderMode.MEDIA_CODEC_SOFTWARE, mediaCodecDecoderMode(true, false))
        assertEquals(PlaybackAudioDecoderMode.MEDIA_CODEC, mediaCodecDecoderMode(false, false))
    }

    @Test
    fun originalAndTranscodedDownloadsOverrideNetworkPreference() {
        val original = PlaybackAudioTelemetry("id", isSourceOriginal = true,
            sourceKind = PlaybackAudioSourceKind.OFFLINE_DOWNLOAD)
        assertTrue(effectiveSourceProfile(TranscodeProfile.DataSaver, false, original).isOriginalStream)
        val downloaded = original.copy(input = PlaybackAudioInput(mimeType = "audio/mpeg", bitrateBps = 128_000),
            isSourceOriginal = false)
        assertEquals(TranscodeProfile(AudioFormat.MP3, 128),
            effectiveSourceProfile(TranscodeProfile.WiFiDefault, false, downloaded))
        assertEquals(TranscodeProfile.DataSaver, effectiveSourceProfile(TranscodeProfile.DataSaver, false, null))
    }

    @Test
    fun sourceObservationIsScopedAndOnlyReportsConsistentOpenedQuality() {
        val outgoing = PlaybackAudioSourceObservation()
        val upcoming = PlaybackAudioSourceObservation()
        assertNull(outgoing.isSourceOriginal)
        outgoing.onOpened(original = true, stream = true)
        upcoming.onOpened(original = false, stream = false)
        assertTrue(outgoing.isSourceOriginal == true)
        assertFalse(upcoming.isSourceOriginal!!)
        outgoing.onOpened(original = false, stream = false)
        outgoing.onOpened(original = false, stream = false)
        assertNull(outgoing.isSourceOriginal)
        assertNull(outgoing.routedToStream)
    }

    @Test
    fun dsdDeliveryObservationPropagatesPerPeriodIntoTelemetry() {
        val dsdInput = PlaybackAudioInput(mimeType = "audio/raw", sampleRateHz = 176_400, channelCount = 2)
        tracker.onInput(
            key = first,
            input = dsdInput,
            upstreamDecoder = null,
            reusedDecoder = null,
            dsdDelivery = DsdDeliveryObservation(DsdDeliveryMode.DOP),
        )
        assertEquals(DsdDeliveryMode.DOP, tracker.snapshot(first)?.dsdDeliveryMode)
        assertEquals(DsdDeliveryMode.NONE, tracker.snapshot(next, flac)?.dsdDeliveryMode)

        tracker.onInput(
            key = first,
            input = dsdInput,
            upstreamDecoder = null,
            reusedDecoder = null,
            dsdDelivery = DsdDeliveryObservation(DsdDeliveryMode.DSD_TO_PCM),
        )
        assertEquals(DsdDeliveryMode.DSD_TO_PCM, tracker.snapshot(first)?.dsdDeliveryMode)
        tracker.onInput(first, flac, null, null)
        assertEquals(DsdDeliveryMode.NONE, tracker.snapshot(first, selectedDsdDelivery =
            DsdDeliveryObservation(DsdDeliveryMode.DOP))?.dsdDeliveryMode)
    }

    @Test
    fun resolveObservedDecoderReportsDsdExtractorForPcmAndDopDelivery() {
        val dsdPcmTelemetry = PlaybackAudioTelemetry(
            queueItemId = "dsd-1",
            input = PlaybackAudioInput(mimeType = "audio/dsd", sampleRateHz = 2_822_400, channelCount = 2, bitDepth = 1),
            output = PlaybackAudioOutput(sampleRateHz = 88_200, channelCount = 2, pcmEncoding = PlaybackPcmEncoding.PCM_FLOAT),
            dsdDeliveryMode = DsdDeliveryMode.DSD_TO_PCM,
        )
        assertEquals(
            PlaybackAudioDecoderMode.DSD_EXTRACTOR to "DsdExtractor",
            resolveObservedDecoder(dsdPcmTelemetry),
        )

        val dsdDopTelemetry = dsdPcmTelemetry.copy(dsdDeliveryMode = DsdDeliveryMode.DOP)
        assertEquals(
            PlaybackAudioDecoderMode.DSD_EXTRACTOR to "DsdExtractor",
            resolveObservedDecoder(dsdDopTelemetry),
        )

        val rawPcmTelemetry = PlaybackAudioTelemetry(
            queueItemId = "wav-1",
            input = PlaybackAudioInput(mimeType = "audio/raw", sampleRateHz = 44_100, channelCount = 2),
            output = PlaybackAudioOutput(sampleRateHz = 44_100, channelCount = 2, pcmEncoding = PlaybackPcmEncoding.PCM_16_BIT),
            dsdDeliveryMode = DsdDeliveryMode.NONE,
        )
        assertEquals(PlaybackAudioDecoderMode.PCM to null, resolveObservedDecoder(rawPcmTelemetry))
    }

    @Test
    fun mergePluginStreamTelemetryFillsGapsWithoutOverridingDecodedFormat() {
        val pluginTelemetry = ResolvedPluginStreamTelemetry(
            actualQuality = AudioQualityTier.HI_RES,
            mimeType = "audio/flac",
            bitrateBps = 2_822_400,
            sampleRateHz = 96_000,
            bitDepth = 24,
        )

        // Before Media3 selects a track format, plugin telemetry supplies Stage 1 metadata.
        val fallbackOnly = mergePluginStreamTelemetry(observed = null, pluginTelemetry = pluginTelemetry)
        assertEquals("audio/flac", fallbackOnly?.mimeType)
        assertEquals(2_822_400, fallbackOnly?.bitrateBps)
        assertEquals(96_000, fallbackOnly?.sampleRateHz)
        assertEquals(24, fallbackOnly?.bitDepth)

        // Observed Media3 fields take precedence while missing fields fall back cleanly.
        val partialObserved = PlaybackAudioInput(
            mimeType = "audio/flac",
            sampleRateHz = 192_000,
            channelCount = 2,
            bitrateBps = null,
            bitDepth = null,
        )
        val merged = mergePluginStreamTelemetry(observed = partialObserved, pluginTelemetry = pluginTelemetry)
        assertEquals("audio/flac", merged?.mimeType)
        assertEquals(192_000, merged?.sampleRateHz)
        assertEquals(2, merged?.channelCount)
        assertEquals(2_822_400, merged?.bitrateBps)
        assertEquals(24, merged?.bitDepth)

        // Source observation retains plugin telemetry when opened.
        val observation = PlaybackAudioSourceObservation()
        observation.onOpened(original = true, stream = true, pluginTelemetry = pluginTelemetry)
        assertEquals(pluginTelemetry, observation.pluginStreamTelemetry)
    }
}
