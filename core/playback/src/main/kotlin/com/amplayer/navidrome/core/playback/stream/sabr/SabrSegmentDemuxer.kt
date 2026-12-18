package com.amplayer.navidrome.core.playback.stream.sabr

import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.ParserException
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.source.chunk.BundledChunkExtractor
import androidx.media3.exoplayer.source.chunk.ChunkExtractor
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.DiscardingTrackOutput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.mkv.MatroskaExtractor
import androidx.media3.extractor.mp4.FragmentedMp4Extractor
import androidx.media3.extractor.text.SubtitleParser
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.zip.GZIPInputStream

internal enum class SabrAudioContainer(val canonicalMime: String) {
    MP4("audio/mp4"),
    WEBM("audio/webm"),
    ;

    companion object {
        fun fromMimeOrCodec(mimeType: String?, codecs: String? = null): SabrAudioContainer? {
            val baseMime = mimeType?.substringBefore(';')?.trim()?.lowercase().orEmpty()
            return when {
                baseMime == "audio/mp4" || baseMime == "video/mp4" || baseMime == "audio/m4a" || baseMime == "audio/x-m4a" || baseMime == "mp4" -> MP4
                baseMime == "audio/webm" || baseMime == "video/webm" || baseMime == "audio/x-matroska" || baseMime == "webm" -> WEBM
                baseMime.isEmpty() && codecs != null -> {
                    val c = codecs.trim().lowercase()
                    when {
                        "mp4a" in c || "aac" in c || "ec-3" in c || "ac-3" in c -> MP4
                        "opus" in c || "vorbis" in c -> WEBM
                        else -> null
                    }
                }
                else -> null
            }
        }
    }
}

internal data class DemuxedSegmentResult(
    val sampleCount: Int,
    val firstSampleTimeUs: Long,
    val lastSampleTimeUs: Long,
    val resolvedFormat: Format?,
)

/**
 * Demuxes discrete SABR initialization and media segments for both **fMP4**
 * ([FragmentedMp4Extractor]) and **WebM/Matroska** ([MatroskaExtractor] with
 * [MatroskaExtractor.FLAG_DISABLE_SEEK_FOR_CUES]) via Media3's [BundledChunkExtractor].
 *
 * Handles:
 * - Init segment caching & duplicate-init deduplication.
 * - Clean extractor rebuild when a config-changing re-init segment arrives.
 * - Bounded GZIP decompression (rejecting unsupported Brotli or zip bombs).
 * - Non-audio track discarding & per-segment sample/timestamp telemetry.
 */
@UnstableApi
internal class SabrSegmentDemuxer(
    private val container: SabrAudioContainer,
    private val manifestFormat: Format,
    private val audioTrackOutput: TrackOutput,
    private val maxDecompressedBytes: Int = DEFAULT_MAX_DECOMPRESSED_BYTES,
) {
    private val discardingOutput = DiscardingTrackOutput()
    private var chunkExtractor: BundledChunkExtractor? = null
    private var lastInitBytes: ByteArray? = null

    var resolvedFormat: Format? = null
        private set

    fun consumeInitSegment(
        rawBytes: ByteArray,
        compressionType: Int = SabrCompressionType.UNKNOWN,
    ): Format {
        val bytes = decompressIfNeeded(rawBytes, compressionType)
        if (bytes.isEmpty()) {
            throw ParserException.createForMalformedContainer("Empty SABR initialization segment", null)
        }
        val existingInit = lastInitBytes
        val existingFormat = resolvedFormat
        if (existingInit != null && existingFormat != null && existingInit.contentEquals(bytes)) {
            return existingFormat
        }

        // First init or config-changing re-init: allocate a clean BundledChunkExtractor.
        chunkExtractor?.release()
        val freshExtractor = BundledChunkExtractor(
            createUnderlyingExtractor(container),
            C.TRACK_TYPE_AUDIO,
            manifestFormat,
        )
        chunkExtractor = freshExtractor

        val capturingOutput = CapturingTrackOutput(audioTrackOutput)
        val provider = ChunkExtractor.TrackOutputProvider { _, trackType ->
            if (trackType == C.TRACK_TYPE_AUDIO) capturingOutput else discardingOutput
        }
        freshExtractor.init(provider, C.TIME_UNSET, C.TIME_UNSET)
        drainSegmentInto(freshExtractor, bytes)

        val parsedFormat = freshExtractor.sampleFormats
            ?.firstOrNull { MimeTypes.isAudio(it.sampleMimeType) }
            ?: freshExtractor.sampleFormats?.firstOrNull()
            ?: capturingOutput.lastFormat
            ?: throw ParserException.createForMalformedContainer(
                "SABR ${container.canonicalMime} init segment contained no audio track",
                null,
            )

        lastInitBytes = bytes.copyOf()
        resolvedFormat = parsedFormat
        return parsedFormat
    }

    fun consumeMediaSegment(
        rawBytes: ByteArray,
        compressionType: Int = SabrCompressionType.UNKNOWN,
    ): DemuxedSegmentResult {
        val bytes = decompressIfNeeded(rawBytes, compressionType)
        if (bytes.isEmpty()) {
            return DemuxedSegmentResult(
                sampleCount = 0,
                firstSampleTimeUs = C.TIME_UNSET,
                lastSampleTimeUs = C.TIME_UNSET,
                resolvedFormat = resolvedFormat,
            )
        }

        val activeExtractor = chunkExtractor ?: run {
            // Defensive support for self-initializing media segments if server omitted isInitSeg.
            val fresh = BundledChunkExtractor(
                createUnderlyingExtractor(container),
                C.TRACK_TYPE_AUDIO,
                manifestFormat,
            )
            chunkExtractor = fresh
            fresh
        }

        val countingOutput = CapturingTrackOutput(audioTrackOutput)
        val provider = ChunkExtractor.TrackOutputProvider { _, trackType ->
            if (trackType == C.TRACK_TYPE_AUDIO) countingOutput else discardingOutput
        }
        // BundledChunkExtractor.init calls extractor.seek(0, 0) once initialized, resetting box/EBML
        // framing while preserving parsed track tables for both FragmentedMp4Extractor & MatroskaExtractor.
        activeExtractor.init(provider, C.TIME_UNSET, C.TIME_UNSET)
        drainSegmentInto(activeExtractor, bytes)

        if (resolvedFormat == null) {
            resolvedFormat = activeExtractor.sampleFormats
                ?.firstOrNull { MimeTypes.isAudio(it.sampleMimeType) }
                ?: activeExtractor.sampleFormats?.firstOrNull()
                ?: countingOutput.lastFormat
        }

        return DemuxedSegmentResult(
            sampleCount = countingOutput.sampleCount,
            firstSampleTimeUs = countingOutput.firstSampleTimeUs,
            lastSampleTimeUs = countingOutput.lastSampleTimeUs,
            resolvedFormat = resolvedFormat,
        )
    }

    fun release() {
        chunkExtractor?.release()
        chunkExtractor = null
        lastInitBytes = null
    }

    private fun drainSegmentInto(extractor: BundledChunkExtractor, bytes: ByteArray) {
        val input = DefaultExtractorInput(
            ByteArrayDataReader(bytes),
            /* position = */ 0L,
            /* length = */ bytes.size.toLong(),
        )
        while (extractor.read(input)) {
            // Continue until BundledChunkExtractor signals RESULT_END_OF_INPUT.
        }
    }

    private fun decompressIfNeeded(rawBytes: ByteArray, compressionType: Int): ByteArray = when (compressionType) {
        SabrCompressionType.UNKNOWN -> rawBytes
        SabrCompressionType.GZIP -> gunzipBounded(rawBytes, maxDecompressedBytes)
        SabrCompressionType.BROTLI -> throw ParserException.createForUnsupportedContainerFeature(
            "Unsupported Brotli-compressed SABR media segment",
        )
        else -> throw ParserException.createForUnsupportedContainerFeature(
            "Unsupported SABR segment compression type: $compressionType",
        )
    }

    private class CapturingTrackOutput(
        private val delegate: TrackOutput,
    ) : TrackOutput {
        var sampleCount: Int = 0
        var firstSampleTimeUs: Long = C.TIME_UNSET
        var lastSampleTimeUs: Long = C.TIME_UNSET
        var lastFormat: Format? = null

        override fun format(format: Format) {
            lastFormat = format
            delegate.format(format)
        }

        override fun sampleData(
            input: DataReader,
            length: Int,
            allowEndOfInput: Boolean,
            sampleDataPart: Int,
        ): Int = delegate.sampleData(input, length, allowEndOfInput, sampleDataPart)

        override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) {
            delegate.sampleData(data, length, sampleDataPart)
        }

        override fun sampleMetadata(
            timeUs: Long,
            flags: Int,
            size: Int,
            offset: Int,
            cryptoData: TrackOutput.CryptoData?,
        ) {
            if (sampleCount == 0) {
                firstSampleTimeUs = timeUs
            }
            lastSampleTimeUs = timeUs
            sampleCount++
            delegate.sampleMetadata(timeUs, flags, size, offset, cryptoData)
        }
    }

    private class ByteArrayDataReader(
        private val data: ByteArray,
    ) : DataReader {
        private var offset: Int = 0

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            val remaining = data.size - this.offset
            if (remaining <= 0) return C.RESULT_END_OF_INPUT
            val toCopy = minOf(remaining, length)
            System.arraycopy(data, this.offset, buffer, offset, toCopy)
            this.offset += toCopy
            return toCopy
        }
    }

    companion object {
        const val DEFAULT_MAX_DECOMPRESSED_BYTES: Int = 16 * 1024 * 1024 // 16 MiB

        internal fun createUnderlyingExtractor(container: SabrAudioContainer): Extractor = when (container) {
            SabrAudioContainer.MP4 -> FragmentedMp4Extractor(
                SubtitleParser.Factory.UNSUPPORTED,
                FragmentedMp4Extractor.FLAG_EMIT_RAW_SUBTITLE_DATA,
            )
            SabrAudioContainer.WEBM -> MatroskaExtractor(
                SubtitleParser.Factory.UNSUPPORTED,
                MatroskaExtractor.FLAG_DISABLE_SEEK_FOR_CUES,
            )
        }

        internal fun gunzipBounded(compressed: ByteArray, maxBytes: Int): ByteArray {
            val out = ByteArrayOutputStream(minOf(compressed.size * 2, maxBytes).coerceAtLeast(256))
            val scratch = ByteArray(8192)
            var total = 0
            try {
                GZIPInputStream(ByteArrayInputStream(compressed)).use { gzip ->
                    while (true) {
                        val read = gzip.read(scratch)
                        if (read < 0) break
                        if (read == 0) continue
                        total += read
                        if (total > maxBytes) {
                            throw IOException("Decompressed SABR segment exceeded cap ($maxBytes bytes)")
                        }
                        out.write(scratch, 0, read)
                    }
                }
            } catch (e: IOException) {
                throw ParserException.createForMalformedContainer("Failed decompressing SABR segment", e)
            }
            return out.toByteArray()
        }
    }
}
