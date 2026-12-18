package com.amplayer.navidrome.core.playback.stream.sabr

import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.ParserException
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.TrackOutput
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.source.PluginSabrAudioFormat
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPOutputStream
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

@UnstableApi
class SabrTrackSelectorAndDemuxerTest {

    @Before
    fun setUp() {
        ParsableByteArray.setShouldEnforceLimitOnLegacyMethods(true)
    }

    @After
    fun tearDown() {
        ParsableByteArray.setShouldEnforceLimitOnLegacyMethods(null)
    }

    @Test
    fun trackSelectorHonorsQualityCapExcludeCodecsPreferCompatibleAndOriginalNonDrc() {
        val candidates = listOf(
            PluginSabrAudioFormat(
                itag = 249,
                mimeType = "audio/webm",
                codecs = "opus",
                bitrateBps = 55_000,
                channels = 2,
                isOriginal = true,
            ),
            PluginSabrAudioFormat(
                itag = 140,
                mimeType = "audio/mp4",
                codecs = "mp4a.40.2",
                bitrateBps = 129_000,
                sampleRateHz = 44_100,
                channels = 2,
                isOriginal = true,
            ),
            PluginSabrAudioFormat(
                itag = 251,
                mimeType = "audio/webm",
                codecs = "opus",
                bitrateBps = 152_000,
                sampleRateHz = 48_000,
                channels = 2,
                isOriginal = true,
            ),
            PluginSabrAudioFormat(
                itag = 141,
                mimeType = "audio/mp4",
                codecs = "mp4a.40.2",
                bitrateBps = 256_000,
                sampleRateHz = 44_100,
                channels = 2,
                isOriginal = true,
            ),
            PluginSabrAudioFormat(
                itag = 251,
                xtags = "drc=1",
                mimeType = "audio/webm",
                codecs = "opus",
                bitrateBps = 160_000,
                channels = 2,
                isOriginal = true,
                isDrc = true,
            ),
            PluginSabrAudioFormat(
                itag = 774,
                mimeType = "audio/webm",
                codecs = "opus",
                bitrateBps = 256_000,
                channels = 2,
                isOriginal = false,
                isDefault = false,
            ),
        )

        // HIGH prefers original non-DRC highest quality -> 256k AAC (141) beats 152k Opus (251)
        val high = SabrTrackSelector.selectTrack(candidates, qualityTier = AudioQualityTier.HIGH)
        assertNotNull(high)
        assertEquals(141, high!!.format.itag)
        assertEquals(SabrAudioContainer.MP4, high.container)

        // STANDARD (<= 160k) picks 152k Opus (251) over 129k AAC (140), ignoring DRC & non-original
        val standard = SabrTrackSelector.selectTrack(candidates, qualityTier = AudioQualityTier.STANDARD)
        assertNotNull(standard)
        assertEquals(251, standard!!.format.itag)
        assertEquals(SabrAudioContainer.WEBM, standard.container)

        // LOW (<= 96k) picks 55k Opus (249)
        val low = SabrTrackSelector.selectTrack(candidates, qualityTier = AudioQualityTier.LOW)
        assertNotNull(low)
        assertEquals(249, low!!.format.itag)

        // Excluding opus forces AAC selection even at STANDARD
        val noOpus = SabrTrackSelector.selectTrack(
            candidates = candidates,
            qualityTier = AudioQualityTier.STANDARD,
            excludeCodecs = listOf("audio/opus"),
        )
        assertNotNull(noOpus)
        assertEquals(140, noOpus!!.format.itag)

        // Excluding both opus & aac returns null (never falls back to invalid track)
        val none = SabrTrackSelector.selectTrack(
            candidates = candidates,
            excludeCodecs = listOf("audio/opus", "audio/mp4a-latm"),
        )
        assertNull(none)

        // preferCompatibleAudio prefers AAC over Opus
        val compat = SabrTrackSelector.selectTrack(
            candidates = listOf(candidates[1], candidates[2]),
            qualityTier = AudioQualityTier.STANDARD,
            preferCompatibleAudio = true,
        )
        assertNotNull(compat)
        assertEquals(140, compat!!.format.itag)
    }

    @Test
    fun demuxerExtractsFmp4AacSegmentsHandlesDuplicateInitAndConfigChangeReinit() {
        val sink = RecordingTrackOutput()
        val manifest = Format.Builder()
            .setId("140")
            .setContainerMimeType("audio/mp4")
            .setSampleMimeType(MimeTypes.AUDIO_AAC)
            .setCodecs("mp4a.40.2")
            .build()
        val demuxer = SabrSegmentDemuxer(
            container = SabrAudioContainer.MP4,
            manifestFormat = manifest,
            audioTrackOutput = sink,
        )

        val init48k = SabrTestMediaFixtures.buildFmp4AacInitSegment(sampleRateHz = 48_000, channels = 2)
        val parsedFormat = demuxer.consumeInitSegment(init48k)
        assertEquals(MimeTypes.AUDIO_AAC, parsedFormat.sampleMimeType)
        assertEquals(48_000, parsedFormat.sampleRate)
        assertEquals(2, parsedFormat.channelCount)
        assertEquals(1, sink.formats.size)

        // Identical duplicate init segment is deduplicated cleanly
        demuxer.consumeInitSegment(init48k.copyOf())
        assertEquals(1, sink.formats.size)

        val seg1 = SabrTestMediaFixtures.buildFmp4AacMediaSegment(sequenceNumber = 1, baseDecodeTimeTicks = 0L, sampleCount = 4)
        val seg2 = SabrTestMediaFixtures.buildFmp4AacMediaSegment(sequenceNumber = 2, baseDecodeTimeTicks = 4096L, sampleCount = 4)
        val r1 = demuxer.consumeMediaSegment(seg1)
        val r2 = demuxer.consumeMediaSegment(seg2)

        assertEquals(4, r1.sampleCount)
        assertEquals(0L, r1.firstSampleTimeUs)
        assertEquals(4, r2.sampleCount)
        assertTrue("Second segment should advance timestamp", r2.firstSampleTimeUs > r1.lastSampleTimeUs)
        assertEquals(8, sink.sampleTimestampsUs.size)

        // Config-changing re-init (44.1 kHz) rebuilds extractor cleanly
        val init44k = SabrTestMediaFixtures.buildFmp4AacInitSegment(sampleRateHz = 44_100, channels = 2)
        val updatedFormat = demuxer.consumeInitSegment(init44k)
        assertEquals(44_100, updatedFormat.sampleRate)
        assertEquals(listOf(48_000, 44_100), sink.formats.map { it.sampleRate }.distinct())
        assertEquals(44_100, sink.formats.last().sampleRate)

        val seg3 = SabrTestMediaFixtures.buildFmp4AacMediaSegment(sequenceNumber = 3, baseDecodeTimeTicks = 88_200L, sampleCount = 2)
        val r3 = demuxer.consumeMediaSegment(seg3)
        assertEquals(2, r3.sampleCount)
        assertEquals(2_000_000L, r3.firstSampleTimeUs)
        demuxer.release()
    }

    @Test
    fun demuxerExtractsWebmOpusSegmentsAndHandlesGzipAndRejectsBrotli() {
        val sink = RecordingTrackOutput()
        val manifest = Format.Builder()
            .setId("251")
            .setContainerMimeType("audio/webm")
            .setSampleMimeType(MimeTypes.AUDIO_OPUS)
            .setCodecs("opus")
            .build()
        val demuxer = SabrSegmentDemuxer(
            container = SabrAudioContainer.WEBM,
            manifestFormat = manifest,
            audioTrackOutput = sink,
        )

        val initWebm = SabrTestMediaFixtures.buildWebmOpusInitSegment(channels = 2)
        val parsed = demuxer.consumeInitSegment(initWebm)
        assertEquals(MimeTypes.AUDIO_OPUS, parsed.sampleMimeType)
        assertEquals(48_000, parsed.sampleRate)
        assertEquals(2, parsed.channelCount)

        val cluster1 = SabrTestMediaFixtures.buildWebmOpusMediaCluster(clusterTimestampMs = 0L, packetCount = 4, packetDurationMs = 20)
        val cluster2 = SabrTestMediaFixtures.buildWebmOpusMediaCluster(clusterTimestampMs = 5_000L, packetCount = 4, packetDurationMs = 20)

        // Feed cluster 1 raw and cluster 2 GZIP-compressed
        val r1 = demuxer.consumeMediaSegment(cluster1)
        val gzipCluster2 = ByteArrayOutputStream().apply {
            GZIPOutputStream(this).use { it.write(cluster2) }
        }.toByteArray()
        val r2 = demuxer.consumeMediaSegment(gzipCluster2, compressionType = SabrCompressionType.GZIP)

        assertEquals(4, r1.sampleCount)
        assertEquals(0L, r1.firstSampleTimeUs)
        assertEquals(60_000L, r1.lastSampleTimeUs)
        assertEquals(4, r2.sampleCount)
        assertEquals(5_000_000L, r2.firstSampleTimeUs)
        assertEquals(5_060_000L, r2.lastSampleTimeUs)

        // Brotli-compressed segment fails cleanly
        try {
            demuxer.consumeMediaSegment(cluster2, compressionType = SabrCompressionType.BROTLI)
            fail("Expected Brotli compression to throw ParserException")
        } catch (_: ParserException) {
            // Expected
        }
        demuxer.release()
    }

    private class RecordingTrackOutput : TrackOutput {
        val formats = mutableListOf<Format>()
        val sampleTimestampsUs = mutableListOf<Long>()
        var totalSampleBytes: Int = 0

        override fun format(format: Format) {
            formats.add(format)
        }

        override fun sampleData(
            input: DataReader,
            length: Int,
            allowEndOfInput: Boolean,
            sampleDataPart: Int,
        ): Int {
            val buf = ByteArray(length)
            val read = input.read(buf, 0, length)
            if (read > 0) totalSampleBytes += read
            return read
        }

        override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) {
            data.skipBytes(length)
            totalSampleBytes += length
        }

        override fun sampleMetadata(
            timeUs: Long,
            flags: Int,
            size: Int,
            offset: Int,
            cryptoData: TrackOutput.CryptoData?,
        ) {
            sampleTimestampsUs.add(timeUs)
        }
    }
}
