package com.amplayer.navidrome.core.playback.stream

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.DrmInitData
import androidx.media3.common.Format
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.TimestampAdjuster
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.hls.DefaultHlsExtractorFactory
import androidx.media3.exoplayer.hls.HlsExtractorFactory
import androidx.media3.exoplayer.hls.HlsMediaChunkExtractor
import androidx.media3.exoplayer.source.SampleQueue
import androidx.media3.exoplayer.source.chunk.BundledChunkExtractor
import androidx.media3.exoplayer.source.chunk.ChunkExtractor
import androidx.media3.extractor.ChunkIndex
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.ForwardingTrackOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.SniffFailure
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.text.SubtitleParser
import java.io.IOException
import java.util.UUID

/**
 * Generic CENC/DRM fallback for encrypted streams whose sample encryption metadata carries an
 * all-zero 16-byte key ID (`tenc.default_KID == 00..00`) while signaling the active DRM scheme's
 * real 16-byte key ID in manifest or initialization `PSSH` data.
 *
 * Substitution happens strictly when:
 * 1. The emitted [TrackOutput.CryptoData.encryptionKey] is an all-zero 16-byte array, AND
 * 2. The track's active [DrmInitData] yields exactly one distinct non-zero 16-byte key ID for the
 *    configured DRM scheme (or Common PSSH fallback when no scheme-specific KID is present).
 *
 * Non-zero key IDs and ambiguous multi-KID PSSHs are never modified.
 */
@UnstableApi
internal object DrmZeroKeyIdFallback {
    private const val KEY_ID_LENGTH_BYTES: Int = 16

    internal fun isAllZeroKeyId(keyId: ByteArray?): Boolean {
        if (keyId == null || keyId.size != KEY_ID_LENGTH_BYTES) return false
        for (b in keyId) {
            if (b != 0.toByte()) return false
        }
        return true
    }

    internal fun resolveUniqueNonZeroKeyId(
        drmInitData: DrmInitData?,
        schemeUuid: UUID,
    ): ByteArray? {
        if (drmInitData == null || drmInitData.schemeDataCount == 0) return null

        val primaryKids = collectDistinctNonZeroKeyIds(
            drmInitData = drmInitData,
            predicate = { schemeData -> schemeData.matches(schemeUuid) },
            allowRawWidevineProtobuf = { schemeData ->
                schemeUuid == C.WIDEVINE_UUID || schemeData.uuid == C.WIDEVINE_UUID
            },
        )
        if (primaryKids.size > 1) return null
        if (primaryKids.size == 1) return primaryKids[0].copyOf()

        val commonPsshKids = collectDistinctNonZeroKeyIds(
            drmInitData = drmInitData,
            predicate = { schemeData -> schemeData.uuid == C.COMMON_PSSH_UUID },
            allowRawWidevineProtobuf = { false },
        )
        return if (commonPsshKids.size == 1) commonPsshKids[0].copyOf() else null
    }

    private fun collectDistinctNonZeroKeyIds(
        drmInitData: DrmInitData,
        predicate: (DrmInitData.SchemeData) -> Boolean,
        allowRawWidevineProtobuf: (DrmInitData.SchemeData) -> Boolean,
    ): List<ByteArray> {
        val unique = ArrayList<ByteArray>(2)
        for (i in 0 until drmInitData.schemeDataCount) {
            val schemeData = drmInitData[i]
            if (!schemeData.hasData() || !predicate(schemeData)) continue
            val data = schemeData.data ?: continue
            val candidates = DrmKeySessionMetadataStore.extractKeyIdBytesFromPssh(
                initData = data,
                allowRawWidevineProtobuf = allowRawWidevineProtobuf(schemeData),
                requireWidevineSystemIdForProtobuf = true,
            )
            for (kid in candidates) {
                if (kid.size != KEY_ID_LENGTH_BYTES || isAllZeroKeyId(kid)) continue
                if (unique.none { existing -> existing.contentEquals(kid) }) {
                    unique.add(kid)
                    if (unique.size > 1) return unique
                }
            }
        }
        return unique
    }
}

/**
 * [TrackOutput] wrapper that substitutes a unique non-zero PSSH key ID whenever an extractor emits
 * an all-zero 16-byte [TrackOutput.CryptoData.encryptionKey].
 *
 * Uses reference-identity caching for `(lastOriginalCryptoData, lastResolvedCryptoData)` so the
 * steady-state per-sample hot path performs zero allocations.
 */
@UnstableApi
internal class ZeroKeyIdFallbackTrackOutput(
    private val delegate: TrackOutput,
    private val schemeUuid: UUID,
) : ForwardingTrackOutput(delegate) {

    private var lastUnadjustedFormat: Format? = null
    private var needsFormatSync: Boolean = false
    private var hasInspectedDrmInitData: Boolean = false
    private var lastInspectedDrmInitData: DrmInitData? = null
    private var lastFallbackKeyId: ByteArray? = null
    private var lastOriginalCryptoData: TrackOutput.CryptoData? = null
    private var lastResolvedCryptoData: TrackOutput.CryptoData? = null

    internal fun isWrapping(candidate: TrackOutput): Boolean = delegate === candidate

    fun markSegmentBoundary() {
        needsFormatSync = true
    }

    override fun format(format: Format) {
        lastUnadjustedFormat = format
        needsFormatSync = false
        lastOriginalCryptoData = null
        lastResolvedCryptoData = null
        super.format(format)
    }

    override fun sampleMetadata(
        timeUs: Long,
        flags: Int,
        size: Int,
        offset: Int,
        cryptoData: TrackOutput.CryptoData?,
    ) {
        if (cryptoData == null) {
            super.sampleMetadata(timeUs, flags, size, offset, null)
            return
        }
        if (!needsFormatSync && cryptoData === lastOriginalCryptoData) {
            super.sampleMetadata(timeUs, flags, size, offset, lastResolvedCryptoData)
            return
        }
        if (!DrmZeroKeyIdFallback.isAllZeroKeyId(cryptoData.encryptionKey)) {
            lastOriginalCryptoData = cryptoData
            lastResolvedCryptoData = cryptoData
            needsFormatSync = false
            super.sampleMetadata(timeUs, flags, size, offset, cryptoData)
            return
        }

        if (needsFormatSync) {
            val unadjusted = lastUnadjustedFormat
            if (delegate is SampleQueue && unadjusted != null) {
                // Synchronize any deferred upstream format adjustment (e.g. rotated HLS key data)
                // before reading SampleQueue.upstreamFormat so the very first sample of the new
                // segment sees the updated DrmInitData.
                super.format(unadjusted)
            }
            needsFormatSync = false
        }

        val effectiveDrm = (delegate as? SampleQueue)?.upstreamFormat?.drmInitData
            ?: lastUnadjustedFormat?.drmInitData
        if (!hasInspectedDrmInitData || effectiveDrm !== lastInspectedDrmInitData) {
            lastFallbackKeyId = DrmZeroKeyIdFallback.resolveUniqueNonZeroKeyId(effectiveDrm, schemeUuid)
            lastInspectedDrmInitData = effectiveDrm
            hasInspectedDrmInitData = true
        }

        val fallbackKeyId = lastFallbackKeyId
        val resolved = if (fallbackKeyId != null) {
            TrackOutput.CryptoData(
                cryptoData.cryptoMode,
                fallbackKeyId,
                cryptoData.encryptedBlocks,
                cryptoData.clearBlocks,
            )
        } else {
            cryptoData
        }
        lastOriginalCryptoData = cryptoData
        lastResolvedCryptoData = resolved
        super.sampleMetadata(timeUs, flags, size, offset, resolved)
    }
}

/**
 * [ExtractorOutput] wrapper that wraps each created track in [ZeroKeyIdFallbackTrackOutput] and
 * propagates segment boundaries to all created tracks.
 */
@UnstableApi
internal class ZeroKeyIdFallbackExtractorOutput(
    private val delegate: ExtractorOutput,
    private val schemeUuid: UUID,
) : ExtractorOutput {

    private val trackOutputs = ArrayList<ZeroKeyIdFallbackTrackOutput>(2)

    fun markSegmentBoundary() {
        for (i in 0 until trackOutputs.size) {
            trackOutputs[i].markSegmentBoundary()
        }
    }

    override fun track(id: Int, type: Int): TrackOutput {
        val delegateTrack = delegate.track(id, type)
        for (i in 0 until trackOutputs.size) {
            val existing = trackOutputs[i]
            if (existing.isWrapping(delegateTrack)) {
                return existing
            }
        }
        val wrapped = ZeroKeyIdFallbackTrackOutput(delegateTrack, schemeUuid)
        trackOutputs.add(wrapped)
        return wrapped
    }

    override fun endTracks() {
        delegate.endTracks()
    }

    override fun seekMap(seekMap: SeekMap) {
        delegate.seekMap(seekMap)
    }
}

@UnstableApi
internal class ZeroKeyIdFallbackHlsMediaChunkExtractor(
    private val delegate: HlsMediaChunkExtractor,
    private val schemeUuid: UUID,
) : HlsMediaChunkExtractor {

    private var wrappedOutput: ZeroKeyIdFallbackExtractorOutput? = null
    private var lastInput: ExtractorInput? = null

    override fun init(extractorOutput: ExtractorOutput) {
        val wrapped = ZeroKeyIdFallbackExtractorOutput(extractorOutput, schemeUuid)
        wrappedOutput = wrapped
        lastInput = null
        delegate.init(wrapped)
    }

    @Throws(IOException::class)
    override fun read(extractorInput: ExtractorInput): Boolean {
        if (extractorInput !== lastInput) {
            if (lastInput != null) {
                wrappedOutput?.markSegmentBoundary()
            }
            lastInput = extractorInput
        }
        return delegate.read(extractorInput)
    }

    override fun isPackedAudioExtractor(): Boolean = delegate.isPackedAudioExtractor()

    override fun isReusable(): Boolean = delegate.isReusable()

    override fun recreate(): HlsMediaChunkExtractor =
        ZeroKeyIdFallbackHlsMediaChunkExtractor(delegate.recreate(), schemeUuid)

    override fun onTruncatedSegmentParsed() {
        delegate.onTruncatedSegmentParsed()
    }
}

@UnstableApi
internal class ZeroKeyIdFallbackHlsExtractorFactory(
    private val delegate: HlsExtractorFactory = DefaultHlsExtractorFactory(),
    private val schemeUuid: UUID,
) : HlsExtractorFactory {

    @Throws(IOException::class)
    override fun createExtractor(
        uri: Uri,
        format: Format,
        muxedCaptionFormats: MutableList<Format>?,
        timestampAdjuster: TimestampAdjuster,
        responseHeaders: MutableMap<String, MutableList<String>>,
        sniffingExtractorInput: ExtractorInput,
        playerId: PlayerId,
    ): HlsMediaChunkExtractor {
        val base = delegate.createExtractor(
            uri,
            format,
            muxedCaptionFormats,
            timestampAdjuster,
            responseHeaders,
            sniffingExtractorInput,
            playerId,
        )
        return ZeroKeyIdFallbackHlsMediaChunkExtractor(base, schemeUuid)
    }

    override fun setSubtitleParserFactory(
        subtitleParserFactory: SubtitleParser.Factory,
    ): HlsExtractorFactory {
        delegate.setSubtitleParserFactory(subtitleParserFactory)
        return this
    }

    override fun experimentalParseSubtitlesDuringExtraction(
        parseSubtitlesDuringExtraction: Boolean,
    ): HlsExtractorFactory {
        delegate.experimentalParseSubtitlesDuringExtraction(parseSubtitlesDuringExtraction)
        return this
    }

    override fun experimentalSetCodecsToParseWithinGopSampleDependencies(
        codecsToParseWithinGopSampleDependencies: Int,
    ): HlsExtractorFactory {
        delegate.experimentalSetCodecsToParseWithinGopSampleDependencies(
            codecsToParseWithinGopSampleDependencies,
        )
        return this
    }

    override fun getOutputTextFormat(sourceFormat: Format): Format =
        delegate.getOutputTextFormat(sourceFormat)
}

@UnstableApi
internal class ZeroKeyIdFallbackChunkExtractor(
    private val delegate: ChunkExtractor,
    private val schemeUuid: UUID,
) : ChunkExtractor {

    private val trackOutputs = ArrayList<ZeroKeyIdFallbackTrackOutput>(2)
    private var lastInput: ExtractorInput? = null

    override fun getChunkIndex(): ChunkIndex? = delegate.chunkIndex

    override fun getSampleFormats(): Array<Format>? = delegate.sampleFormats

    override fun init(
        trackOutputProvider: ChunkExtractor.TrackOutputProvider?,
        startTimeUs: Long,
        endTimeUs: Long,
    ) {
        trackOutputs.clear()
        lastInput = null
        val wrappedProvider = trackOutputProvider?.let { provider ->
            ChunkExtractor.TrackOutputProvider { id, type ->
                val wrapped = ZeroKeyIdFallbackTrackOutput(provider.track(id, type), schemeUuid)
                trackOutputs.add(wrapped)
                wrapped
            }
        }
        delegate.init(wrappedProvider, startTimeUs, endTimeUs)
    }

    override fun release() {
        trackOutputs.clear()
        lastInput = null
        delegate.release()
    }

    @Throws(IOException::class)
    override fun read(input: ExtractorInput): Boolean {
        if (input !== lastInput) {
            if (lastInput != null) {
                for (i in 0 until trackOutputs.size) {
                    trackOutputs[i].markSegmentBoundary()
                }
            }
            lastInput = input
        }
        return delegate.read(input)
    }
}

@UnstableApi
internal class ZeroKeyIdFallbackChunkExtractorFactory(
    private val delegate: ChunkExtractor.Factory = BundledChunkExtractor.Factory(),
    private val schemeUuid: UUID,
) : ChunkExtractor.Factory {

    override fun setSubtitleParserFactory(
        subtitleParserFactory: SubtitleParser.Factory,
    ): ChunkExtractor.Factory {
        delegate.setSubtitleParserFactory(subtitleParserFactory)
        return this
    }

    override fun experimentalParseSubtitlesDuringExtraction(
        parseSubtitlesDuringExtraction: Boolean,
    ): ChunkExtractor.Factory {
        delegate.experimentalParseSubtitlesDuringExtraction(parseSubtitlesDuringExtraction)
        return this
    }

    override fun experimentalSetCodecsToParseWithinGopSampleDependencies(
        codecsToParseWithinGopSampleDependencies: Int,
    ): ChunkExtractor.Factory {
        delegate.experimentalSetCodecsToParseWithinGopSampleDependencies(
            codecsToParseWithinGopSampleDependencies,
        )
        return this
    }

    override fun getOutputTextFormat(sourceFormat: Format): Format =
        delegate.getOutputTextFormat(sourceFormat)

    override fun createProgressiveMediaExtractor(
        primaryTrackType: Int,
        representationFormat: Format,
        enableEventMessageTrack: Boolean,
        closedCaptionFormats: MutableList<Format>,
        playerEmsgTrackOutput: TrackOutput?,
        playerId: PlayerId,
    ): ChunkExtractor? {
        val base = delegate.createProgressiveMediaExtractor(
            primaryTrackType,
            representationFormat,
            enableEventMessageTrack,
            closedCaptionFormats,
            playerEmsgTrackOutput,
            playerId,
        ) ?: return null
        return ZeroKeyIdFallbackChunkExtractor(base, schemeUuid)
    }
}

@UnstableApi
internal class ZeroKeyIdFallbackExtractor(
    private val delegate: Extractor,
    private val schemeUuid: UUID,
) : Extractor {

    @Throws(IOException::class)
    override fun sniff(input: ExtractorInput): Boolean = delegate.sniff(input)

    override fun getSniffFailureDetails(): MutableList<SniffFailure> =
        delegate.sniffFailureDetails

    override fun init(output: ExtractorOutput) {
        delegate.init(ZeroKeyIdFallbackExtractorOutput(output, schemeUuid))
    }

    @Throws(IOException::class)
    override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int =
        delegate.read(input, seekPosition)

    override fun seek(position: Long, timeUs: Long) {
        delegate.seek(position, timeUs)
    }

    override fun release() {
        delegate.release()
    }

    override fun getUnderlyingImplementation(): Extractor =
        delegate.underlyingImplementation
}

@UnstableApi
internal class ZeroKeyIdFallbackExtractorsFactory(
    private val delegate: ExtractorsFactory,
    private val schemeUuid: UUID,
) : ExtractorsFactory {

    @Deprecated("Deprecated in Media3 ExtractorsFactory")
    @Suppress("DEPRECATION")
    override fun experimentalSetTextTrackTranscodingEnabled(
        textTrackTranscodingEnabled: Boolean,
    ): ExtractorsFactory {
        delegate.experimentalSetTextTrackTranscodingEnabled(textTrackTranscodingEnabled)
        return this
    }

    override fun setSubtitleParserFactory(
        subtitleParserFactory: SubtitleParser.Factory,
    ): ExtractorsFactory {
        delegate.setSubtitleParserFactory(subtitleParserFactory)
        return this
    }

    override fun experimentalSetCodecsToParseWithinGopSampleDependencies(
        codecsToParseWithinGopSampleDependencies: Int,
    ): ExtractorsFactory {
        delegate.experimentalSetCodecsToParseWithinGopSampleDependencies(
            codecsToParseWithinGopSampleDependencies,
        )
        return this
    }

    override fun setParseHagcMetadata(parseHagcMetadata: Boolean): ExtractorsFactory {
        delegate.setParseHagcMetadata(parseHagcMetadata)
        return this
    }

    override fun createExtractors(): Array<Extractor> =
        delegate.createExtractors().map { ZeroKeyIdFallbackExtractor(it, schemeUuid) }.toTypedArray()

    override fun createExtractors(
        uri: Uri,
        responseHeaders: MutableMap<String, MutableList<String>>,
    ): Array<Extractor> =
        delegate.createExtractors(uri, responseHeaders)
            .map { ZeroKeyIdFallbackExtractor(it, schemeUuid) }
            .toTypedArray()
}
