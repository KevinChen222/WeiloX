package com.amplayer.navidrome.core.playback.stream

import android.net.TestStringUri
import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.DrmInitData
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.TimestampAdjuster
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.hls.HlsExtractorFactory
import androidx.media3.exoplayer.hls.HlsMediaChunkExtractor
import androidx.media3.exoplayer.source.SampleQueue
import androidx.media3.exoplayer.source.chunk.ChunkExtractor
import androidx.media3.exoplayer.upstream.DefaultAllocator
import androidx.media3.extractor.ChunkIndex
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.mp4.FragmentedMp4Extractor
import androidx.media3.extractor.text.SubtitleParser
import java.io.ByteArrayInputStream
import java.nio.ByteBuffer
import java.util.UUID
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@UnstableApi
class DrmZeroKeyIdFallbackTest {

    @Before
    fun setUp() {
        ParsableByteArray.setShouldEnforceLimitOnLegacyMethods(true)
    }

    @After
    fun tearDown() {
        ParsableByteArray.setShouldEnforceLimitOnLegacyMethods(null)
    }

    private val zeroKid = ByteArray(16)
    private val kidA = ByteArray(16) { (0x10 + it).toByte() }
    private val kidB = ByteArray(16) { (0xA0 + it).toByte() }
    private val nonZeroSampleKid = ByteArray(16) { (0x50 + it).toByte() }

    @Test
    fun allZeroKeyIdWithWidevineV0PsshSubstitutesKidAndPreservesCbcsMetadataWithCachedReference() {
        val widevinePssh = buildWidevineV0Pssh(listOf(kidA))
        val drmInitData = DrmInitData(
            DrmInitData.SchemeData(C.WIDEVINE_UUID, MimeTypes.VIDEO_MP4, widevinePssh),
        )
        val recorder = RecordingTrackOutput()
        val trackOutput = ZeroKeyIdFallbackTrackOutput(recorder, C.WIDEVINE_UUID)

        trackOutput.format(
            Format.Builder()
                .setSampleMimeType(MimeTypes.AUDIO_AAC)
                .setDrmInitData(drmInitData)
                .build(),
        )

        val original = TrackOutput.CryptoData(
            C.CRYPTO_MODE_AES_CBC,
            zeroKid.copyOf(),
            /* encryptedBlocks = */ 1,
            /* clearBlocks = */ 9,
        )
        trackOutput.sampleMetadata(0L, C.BUFFER_FLAG_KEY_FRAME, 16, 0, original)
        trackOutput.sampleMetadata(23_219L, C.BUFFER_FLAG_KEY_FRAME, 16, 0, original)

        assertEquals(2, recorder.cryptoSamples.size)
        val first = recorder.cryptoSamples[0]!!
        val second = recorder.cryptoSamples[1]!!
        assertEquals(C.CRYPTO_MODE_AES_CBC, first.cryptoMode)
        assertArrayEquals(kidA, first.encryptionKey)
        assertEquals(1, first.encryptedBlocks)
        assertEquals(9, first.clearBlocks)
        assertSame("Hot path must reuse cached resolved CryptoData instance", first, second)
    }

    @Test
    fun allZeroKeyIdWithV1PsshAndCommonPsshFallbackSubstitutesExactKid() {
        // 1. Explicit v1 PSSH for ClearKey
        val clearKeyV1Pssh = buildV1Pssh(C.CLEARKEY_UUID, listOf(kidA))
        val clearKeyInit = DrmInitData(
            DrmInitData.SchemeData(C.CLEARKEY_UUID, MimeTypes.VIDEO_MP4, clearKeyV1Pssh),
        )
        assertArrayEquals(
            kidA,
            DrmZeroKeyIdFallback.resolveUniqueNonZeroKeyId(clearKeyInit, C.CLEARKEY_UUID),
        )

        val recorder = RecordingTrackOutput()
        val trackOutput = ZeroKeyIdFallbackTrackOutput(recorder, C.CLEARKEY_UUID)
        trackOutput.format(Format.Builder().setDrmInitData(clearKeyInit).build())
        val zeroCrypto = TrackOutput.CryptoData(C.CRYPTO_MODE_AES_CTR, zeroKid.copyOf(), 0, 0)
        trackOutput.sampleMetadata(0L, C.BUFFER_FLAG_KEY_FRAME, 16, 0, zeroCrypto)
        assertArrayEquals(kidA, recorder.cryptoSamples.single()!!.encryptionKey)
        assertEquals(C.CRYPTO_MODE_AES_CTR, recorder.cryptoSamples.single()!!.cryptoMode)

        // 2. Common PSSH fallback when active scheme entry carries no KID
        val emptyWidevinePssh = buildWidevineV0Pssh(emptyList())
        val commonPssh = buildV1Pssh(C.COMMON_PSSH_UUID, listOf(kidB))
        val combined = DrmInitData(
            DrmInitData.SchemeData(C.WIDEVINE_UUID, MimeTypes.VIDEO_MP4, emptyWidevinePssh),
            DrmInitData.SchemeData(C.COMMON_PSSH_UUID, MimeTypes.VIDEO_MP4, commonPssh),
        )
        assertArrayEquals(
            kidB,
            DrmZeroKeyIdFallback.resolveUniqueNonZeroKeyId(combined, C.WIDEVINE_UUID),
        )
    }

    @Test
    fun nonZeroKeyIdIsUntouchedAndPreservesReferenceIdentityEvenWithDifferentPsshKid() {
        val drmInitData = DrmInitData(
            DrmInitData.SchemeData(C.WIDEVINE_UUID, MimeTypes.VIDEO_MP4, buildWidevineV0Pssh(listOf(kidA))),
        )
        val recorder = RecordingTrackOutput()
        val trackOutput = ZeroKeyIdFallbackTrackOutput(recorder, C.WIDEVINE_UUID)
        trackOutput.format(Format.Builder().setDrmInitData(drmInitData).build())

        val original = TrackOutput.CryptoData(C.CRYPTO_MODE_AES_CBC, nonZeroSampleKid, 1, 9)
        trackOutput.sampleMetadata(0L, C.BUFFER_FLAG_KEY_FRAME, 16, 0, original)

        assertSame(original, recorder.cryptoSamples.single())
        assertArrayEquals(nonZeroSampleKid, recorder.cryptoSamples.single()!!.encryptionKey)
    }

    @Test
    fun multiKidPsshAndAllZeroOnlyPsshNeverGuessAndLeaveCryptoDataUntouched() {
        // Multi-KID Widevine v0 PSSH (2 distinct non-zero KIDs)
        val multiKidPssh = buildWidevineV0Pssh(listOf(kidA, kidB))
        val multiKidDrm = DrmInitData(
            DrmInitData.SchemeData(C.WIDEVINE_UUID, MimeTypes.VIDEO_MP4, multiKidPssh),
            // Even if a Common PSSH has a single KID, ambiguous scheme-specific PSSH must not guess.
            DrmInitData.SchemeData(C.COMMON_PSSH_UUID, MimeTypes.VIDEO_MP4, buildV1Pssh(C.COMMON_PSSH_UUID, listOf(kidA))),
        )
        assertNull(DrmZeroKeyIdFallback.resolveUniqueNonZeroKeyId(multiKidDrm, C.WIDEVINE_UUID))

        val recorderMulti = RecordingTrackOutput()
        val trackMulti = ZeroKeyIdFallbackTrackOutput(recorderMulti, C.WIDEVINE_UUID)
        trackMulti.format(Format.Builder().setDrmInitData(multiKidDrm).build())
        val zeroCrypto = TrackOutput.CryptoData(C.CRYPTO_MODE_AES_CBC, zeroKid.copyOf(), 1, 9)
        trackMulti.sampleMetadata(0L, C.BUFFER_FLAG_KEY_FRAME, 16, 0, zeroCrypto)
        assertSame(zeroCrypto, recorderMulti.cryptoSamples.single())

        // All-zero-only PSSH
        val allZeroPssh = buildWidevineV0Pssh(listOf(zeroKid))
        val allZeroDrm = DrmInitData(
            DrmInitData.SchemeData(C.WIDEVINE_UUID, MimeTypes.VIDEO_MP4, allZeroPssh),
        )
        assertNull(DrmZeroKeyIdFallback.resolveUniqueNonZeroKeyId(allZeroDrm, C.WIDEVINE_UUID))
        assertTrue(DrmZeroKeyIdFallback.isAllZeroKeyId(zeroKid))
        assertFalse(DrmZeroKeyIdFallback.isAllZeroKeyId(kidA))
        assertFalse(DrmZeroKeyIdFallback.isAllZeroKeyId(ByteArray(8)))
        assertFalse(DrmZeroKeyIdFallback.isAllZeroKeyId(null))

        // Duplicate identical KID in v1 + v0 protobuf collapses to 1 unique KID and succeeds
        val dupV1Widevine = buildV1Pssh(C.WIDEVINE_UUID, listOf(kidA), dataPayload = byteArrayOf(0x12, 0x10) + kidA)
        val dupDrm = DrmInitData(
            DrmInitData.SchemeData(C.WIDEVINE_UUID, MimeTypes.VIDEO_MP4, dupV1Widevine),
        )
        assertArrayEquals(kidA, DrmZeroKeyIdFallback.resolveUniqueNonZeroKeyId(dupDrm, C.WIDEVINE_UUID))
    }

    @Test
    fun mixedDrmInitDataExtractsOnlyActiveSchemeKeyId() {
        val otherSchemeUuid = UUID.fromString("9a04f079-9840-4286-ab92-e65be0885f95") // PlayReady
        // Non-Widevine payload intentionally containing bytes 0x12 0x10 <kidB> that resemble protobuf field 2
        val nonWidevinePsshWithDeceptivePayload = buildRawPssh(
            systemId = otherSchemeUuid,
            version = 0,
            explicitKids = emptyList(),
            dataPayload = byteArrayOf(0x12, 0x10) + kidB,
        )
        val widevinePssh = buildWidevineV0Pssh(listOf(kidA))

        // Case 1: Separate SchemeData entries
        val mixedDrm = DrmInitData(
            DrmInitData.SchemeData(otherSchemeUuid, MimeTypes.VIDEO_MP4, nonWidevinePsshWithDeceptivePayload),
            DrmInitData.SchemeData(C.WIDEVINE_UUID, MimeTypes.VIDEO_MP4, widevinePssh),
        )
        assertArrayEquals(
            kidA,
            DrmZeroKeyIdFallback.resolveUniqueNonZeroKeyId(mixedDrm, C.WIDEVINE_UUID),
        )

        // Case 2: Concatenated PSSH boxes under UUID_NIL must only run Widevine protobuf on Widevine systemId
        val concatenated = nonWidevinePsshWithDeceptivePayload + widevinePssh
        val genericDrm = DrmInitData(
            DrmInitData.SchemeData(C.UUID_NIL, MimeTypes.VIDEO_MP4, concatenated),
        )
        assertArrayEquals(
            kidA,
            DrmZeroKeyIdFallback.resolveUniqueNonZeroKeyId(genericDrm, C.WIDEVINE_UUID),
        )
    }

    @Test
    fun sampleQueueSimulatingHlsOverridingDrmInitDataSubstitutesSegment0AndUpdatesOnKeyRotation() {
        val sampleQueue = FakeHlsSampleQueue()
        try {
            val wrapped = ZeroKeyIdFallbackTrackOutput(sampleQueue, C.WIDEVINE_UUID)
            val seg0Drm = DrmInitData(
                DrmInitData.SchemeData(C.WIDEVINE_UUID, MimeTypes.VIDEO_MP4, buildWidevineV0Pssh(listOf(kidA))),
            )
            val seg1RotatedDrm = DrmInitData(
                DrmInitData.SchemeData(C.WIDEVINE_UUID, MimeTypes.VIDEO_MP4, buildWidevineV0Pssh(listOf(kidB))),
            )

            // Segment 0: HlsMediaChunk sets #EXT-X-KEY DrmInitData BEFORE moov format() (where moov has drmInitData == null)
            sampleQueue.setOverridingDrmInitData(seg0Drm)
            wrapped.format(Format.Builder().setSampleMimeType(MimeTypes.AUDIO_AAC).build())

            val sharedZeroCrypto = TrackOutput.CryptoData(C.CRYPTO_MODE_AES_CBC, zeroKid.copyOf(), 1, 9)
            wrapped.sampleData(ParsableByteArray(ByteArray(16)), 16)
            wrapped.sampleMetadata(0L, C.BUFFER_FLAG_KEY_FRAME, 16, 0, sharedZeroCrypto)
            wrapped.sampleData(ParsableByteArray(ByteArray(16)), 16)
            wrapped.sampleMetadata(23_219L, C.BUFFER_FLAG_KEY_FRAME, 16, 0, sharedZeroCrypto)

            // Segment 1: Reused extractor does NOT call format() again; HlsSampleStreamWrapper updates
            // overriding DrmInitData (invalidating upstream adjustment) and extractor wrapper marks segment boundary.
            sampleQueue.setOverridingDrmInitData(seg1RotatedDrm)
            wrapped.markSegmentBoundary()

            wrapped.sampleData(ParsableByteArray(ByteArray(16)), 16)
            wrapped.sampleMetadata(46_439L, C.BUFFER_FLAG_KEY_FRAME, 16, 0, sharedZeroCrypto)
            wrapped.sampleData(ParsableByteArray(ByteArray(16)), 16)
            wrapped.sampleMetadata(69_659L, C.BUFFER_FLAG_KEY_FRAME, 16, 0, sharedZeroCrypto)

            assertEquals(4, sampleQueue.receivedCryptoData.size)
            assertArrayEquals(kidA, sampleQueue.receivedCryptoData[0]!!.encryptionKey)
            assertArrayEquals(kidA, sampleQueue.receivedCryptoData[1]!!.encryptionKey)
            assertSame(sampleQueue.receivedCryptoData[0], sampleQueue.receivedCryptoData[1])
            assertArrayEquals(kidB, sampleQueue.receivedCryptoData[2]!!.encryptionKey)
            assertArrayEquals(kidB, sampleQueue.receivedCryptoData[3]!!.encryptionKey)
            assertSame(sampleQueue.receivedCryptoData[2], sampleQueue.receivedCryptoData[3])
            assertEquals(seg1RotatedDrm, sampleQueue.upstreamFormat?.drmInitData)
        } finally {
            sampleQueue.release()
        }
    }

    @Test
    fun hlsMediaChunkExtractorWrapperPreservesWrapperOnRecreateAndPropagatesSegmentBoundaries() {
        val sampleQueue = FakeHlsSampleQueue()
        try {
            val sharedZeroCrypto = TrackOutput.CryptoData(C.CRYPTO_MODE_AES_CBC, zeroKid.copyOf(), 1, 9)
            val truncatedCalls = mutableListOf<Boolean>()
            val delegateExtractor = FakeHlsChunkExtractor(
                reusable = true,
                packedAudio = false,
                onTruncated = { truncatedCalls += true },
                emitSample = { output, isFirstCall ->
                    val track = output.track(1, C.TRACK_TYPE_AUDIO)
                    if (isFirstCall) {
                        track.format(Format.Builder().setSampleMimeType(MimeTypes.AUDIO_AAC).build())
                    }
                    track.sampleData(ParsableByteArray(ByteArray(8)), 8)
                    track.sampleMetadata(0L, C.BUFFER_FLAG_KEY_FRAME, 8, 0, sharedZeroCrypto)
                },
            )

            var subtitleFactoryForwarded = false
            var parseSubtitlesForwarded: Boolean? = null
            var gopCodecsForwarded: Int? = null
            val fakeFactory = object : HlsExtractorFactory {
                override fun createExtractor(
                    uri: android.net.Uri,
                    format: Format,
                    muxedCaptionFormats: MutableList<Format>?,
                    timestampAdjuster: TimestampAdjuster,
                    responseHeaders: MutableMap<String, MutableList<String>>,
                    sniffingExtractorInput: ExtractorInput,
                    playerId: PlayerId,
                ): HlsMediaChunkExtractor = delegateExtractor

                override fun setSubtitleParserFactory(
                    subtitleParserFactory: SubtitleParser.Factory,
                ): HlsExtractorFactory {
                    subtitleFactoryForwarded = true
                    return this
                }

                override fun experimentalParseSubtitlesDuringExtraction(
                    parseSubtitlesDuringExtraction: Boolean,
                ): HlsExtractorFactory {
                    parseSubtitlesForwarded = parseSubtitlesDuringExtraction
                    return this
                }

                override fun experimentalSetCodecsToParseWithinGopSampleDependencies(
                    codecsToParseWithinGopSampleDependencies: Int,
                ): HlsExtractorFactory {
                    gopCodecsForwarded = codecsToParseWithinGopSampleDependencies
                    return this
                }

                override fun getOutputTextFormat(sourceFormat: Format): Format =
                    sourceFormat.buildUpon().setLabel("forwarded-text").build()
            }

            val factory = ZeroKeyIdFallbackHlsExtractorFactory(fakeFactory, C.WIDEVINE_UUID)
            assertSame(factory, factory.setSubtitleParserFactory(SubtitleParser.Factory.UNSUPPORTED))
            assertSame(factory, factory.experimentalParseSubtitlesDuringExtraction(true))
            assertSame(factory, factory.experimentalSetCodecsToParseWithinGopSampleDependencies(3))
            assertTrue(subtitleFactoryForwarded)
            assertEquals(true, parseSubtitlesForwarded)
            assertEquals(3, gopCodecsForwarded)
            assertEquals(
                "forwarded-text",
                factory.getOutputTextFormat(Format.Builder().build()).label,
            )

            val input0 = extractorInputOf(ByteArray(16))
            val input1 = extractorInputOf(ByteArray(16))
            val extractor = factory.createExtractor(
                TestStringUri("https://cdn.example.com/seg0.m4s"),
                Format.Builder().build(),
                null,
                TimestampAdjuster(0L),
                mutableMapOf(),
                input0,
                PlayerId.UNSET,
            )
            assertTrue(extractor.isReusable())
            assertFalse(extractor.isPackedAudioExtractor())
            extractor.onTruncatedSegmentParsed()
            assertEquals(1, truncatedCalls.size)

            val singleTrackOutput = object : ExtractorOutput {
                override fun track(id: Int, type: Int): TrackOutput = sampleQueue
                override fun endTracks() = Unit
                override fun seekMap(seekMap: SeekMap) = Unit
            }

            val seg0Drm = DrmInitData(
                DrmInitData.SchemeData(C.WIDEVINE_UUID, MimeTypes.VIDEO_MP4, buildWidevineV0Pssh(listOf(kidA))),
            )
            val seg1Drm = DrmInitData(
                DrmInitData.SchemeData(C.WIDEVINE_UUID, MimeTypes.VIDEO_MP4, buildWidevineV0Pssh(listOf(kidB))),
            )

            extractor.init(singleTrackOutput)
            sampleQueue.setOverridingDrmInitData(seg0Drm)
            extractor.read(input0)

            sampleQueue.setOverridingDrmInitData(seg1Drm)
            extractor.read(input1)

            assertEquals(2, sampleQueue.receivedCryptoData.size)
            assertArrayEquals(kidA, sampleQueue.receivedCryptoData[0]!!.encryptionKey)
            assertArrayEquals(kidB, sampleQueue.receivedCryptoData[1]!!.encryptionKey)

            // recreate() must preserve wrapper & delegation
            val recreated = extractor.recreate()
            assertTrue(recreated is ZeroKeyIdFallbackHlsMediaChunkExtractor)
            assertTrue(recreated.isReusable())
            assertFalse(recreated.isPackedAudioExtractor())
        } finally {
            sampleQueue.release()
        }
    }

    @Test
    fun dashChunkExtractorAndProgressiveExtractorsFactorySubstituteAllZeroKeyIds() {
        val drmInitData = DrmInitData(
            DrmInitData.SchemeData(C.WIDEVINE_UUID, MimeTypes.VIDEO_MP4, buildWidevineV0Pssh(listOf(kidA))),
        )
        val zeroCrypto = TrackOutput.CryptoData(C.CRYPTO_MODE_AES_CBC, zeroKid.copyOf(), 1, 9)

        // DASH ChunkExtractor wrapper
        val dashRecorder = RecordingTrackOutput()
        val fakeChunkExtractor = object : ChunkExtractor {
            private var provider: ChunkExtractor.TrackOutputProvider? = null
            override fun getChunkIndex(): ChunkIndex? = null
            override fun getSampleFormats(): Array<Format>? = null
            override fun init(
                trackOutputProvider: ChunkExtractor.TrackOutputProvider?,
                startTimeUs: Long,
                endTimeUs: Long,
            ) {
                provider = trackOutputProvider
            }
            override fun release() = Unit
            override fun read(input: ExtractorInput): Boolean {
                val track = provider?.track(1, C.TRACK_TYPE_AUDIO) ?: return false
                track.format(Format.Builder().setDrmInitData(drmInitData).build())
                track.sampleMetadata(0L, C.BUFFER_FLAG_KEY_FRAME, 16, 0, zeroCrypto)
                return false
            }
        }
        val dashFactory = ZeroKeyIdFallbackChunkExtractorFactory(
            delegate = object : ChunkExtractor.Factory {
                override fun createProgressiveMediaExtractor(
                    primaryTrackType: Int,
                    representationFormat: Format,
                    enableEventMessageTrack: Boolean,
                    closedCaptionFormats: MutableList<Format>,
                    playerEmsgTrackOutput: TrackOutput?,
                    playerId: PlayerId,
                ): ChunkExtractor = fakeChunkExtractor
            },
            schemeUuid = C.WIDEVINE_UUID,
        )
        val chunkExtractor = dashFactory.createProgressiveMediaExtractor(
            C.TRACK_TYPE_AUDIO,
            Format.Builder().build(),
            false,
            mutableListOf(),
            null,
            PlayerId.UNSET,
        )!!
        chunkExtractor.init(null, C.TIME_UNSET, C.TIME_UNSET) // init chunk with null provider must not throw
        chunkExtractor.init(ChunkExtractor.TrackOutputProvider { _, _ -> dashRecorder }, 0L, C.TIME_UNSET)
        chunkExtractor.read(extractorInputOf(ByteArray(4)))
        assertArrayEquals(kidA, dashRecorder.cryptoSamples.single()!!.encryptionKey)

        // Progressive ExtractorsFactory wrapper
        val progressiveRecorder = RecordingTrackOutput()
        val baseExtractor = object : Extractor {
            private lateinit var out: ExtractorOutput
            override fun sniff(input: ExtractorInput): Boolean = true
            override fun init(output: ExtractorOutput) {
                out = output
            }
            override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int {
                val track = out.track(1, C.TRACK_TYPE_AUDIO)
                track.format(Format.Builder().setDrmInitData(drmInitData).build())
                track.sampleMetadata(0L, C.BUFFER_FLAG_KEY_FRAME, 16, 0, zeroCrypto)
                return Extractor.RESULT_END_OF_INPUT
            }
            override fun seek(position: Long, timeUs: Long) = Unit
            override fun release() = Unit
        }
        val progressiveFactory = ZeroKeyIdFallbackExtractorsFactory(
            delegate = ExtractorsFactory { arrayOf(baseExtractor) },
            schemeUuid = C.WIDEVINE_UUID,
        )
        val wrappedExtractors = progressiveFactory.createExtractors()
        assertEquals(1, wrappedExtractors.size)
        assertSame(baseExtractor, wrappedExtractors[0].underlyingImplementation)
        wrappedExtractors[0].init(
            object : ExtractorOutput {
                override fun track(id: Int, type: Int): TrackOutput = progressiveRecorder
                override fun endTracks() = Unit
                override fun seekMap(seekMap: SeekMap) = Unit
            },
        )
        wrappedExtractors[0].read(extractorInputOf(ByteArray(4)), PositionHolder())
        assertArrayEquals(kidA, progressiveRecorder.cryptoSamples.single()!!.encryptionKey)
    }

    @Test
    fun endToEndRealFragmentedMp4ExtractorWithCbcsZeroDefaultKidSubstitutesMoovPsshAndHlsExtXKey() {
        // Case 1: moov/pssh carries Widevine v0 KID while tenc.default_KID is all zeros (cbcs + constant IV)
        val fmp4WithMoovPssh = buildSyntheticCbcsZeroKidFmp4(
            psshBoxInMoov = buildWidevineV0Pssh(listOf(kidA)),
            encryptedBlocks = 1,
            clearBlocks = 9,
        )
        val recorder = RecordingTrackOutput()
        val extractorOutput = ZeroKeyIdFallbackExtractorOutput(
            delegate = object : ExtractorOutput {
                override fun track(id: Int, type: Int): TrackOutput = recorder
                override fun endTracks() = Unit
                override fun seekMap(seekMap: SeekMap) = Unit
            },
            schemeUuid = C.WIDEVINE_UUID,
        )
        val extractor = FragmentedMp4Extractor(SubtitleParser.Factory.UNSUPPORTED, FragmentedMp4Extractor.FLAG_EMIT_RAW_SUBTITLE_DATA)
        extractor.init(extractorOutput)
        drainExtractor(extractor, fmp4WithMoovPssh)

        assertEquals("Expected 2 extracted audio samples", 2, recorder.cryptoSamples.size)
        for (crypto in recorder.cryptoSamples) {
            assertNotNull(crypto)
            assertEquals(C.CRYPTO_MODE_AES_CBC, crypto!!.cryptoMode)
            assertArrayEquals(kidA, crypto.encryptionKey)
            assertEquals(1, crypto.encryptedBlocks)
            assertEquals(9, crypto.clearBlocks)
        }
        assertSame(recorder.cryptoSamples[0], recorder.cryptoSamples[1])

        // Case 2: moov has NO pssh box (format.drmInitData == null); #EXT-X-KEY supplies Widevine PSSH
        // via SampleQueue.getAdjustedUpstreamFormat (exact HLS cbcs stream shape)
        val fmp4WithoutMoovPssh = buildSyntheticCbcsZeroKidFmp4(
            psshBoxInMoov = null,
            encryptedBlocks = 1,
            clearBlocks = 9,
        )
        val hlsSampleQueue = FakeHlsSampleQueue()
        try {
            hlsSampleQueue.setOverridingDrmInitData(
                DrmInitData(
                    DrmInitData.SchemeData(C.WIDEVINE_UUID, MimeTypes.VIDEO_MP4, buildWidevineV0Pssh(listOf(kidB))),
                ),
            )
            val hlsExtractorOutput = ZeroKeyIdFallbackExtractorOutput(
                delegate = object : ExtractorOutput {
                    override fun track(id: Int, type: Int): TrackOutput = hlsSampleQueue
                    override fun endTracks() = Unit
                    override fun seekMap(seekMap: SeekMap) = Unit
                },
                schemeUuid = C.WIDEVINE_UUID,
            )
            val hlsExtractor = FragmentedMp4Extractor(SubtitleParser.Factory.UNSUPPORTED, FragmentedMp4Extractor.FLAG_EMIT_RAW_SUBTITLE_DATA)
            hlsExtractor.init(hlsExtractorOutput)
            drainExtractor(hlsExtractor, fmp4WithoutMoovPssh)

            assertEquals(2, hlsSampleQueue.receivedCryptoData.size)
            for (crypto in hlsSampleQueue.receivedCryptoData) {
                assertNotNull(crypto)
                assertEquals(C.CRYPTO_MODE_AES_CBC, crypto!!.cryptoMode)
                assertArrayEquals(kidB, crypto.encryptionKey)
                assertEquals(1, crypto.encryptedBlocks)
                assertEquals(9, crypto.clearBlocks)
            }
        } finally {
            hlsSampleQueue.release()
        }
    }

    private fun drainExtractor(extractor: Extractor, data: ByteArray) {
        val input = extractorInputOf(data)
        val pos = PositionHolder()
        var iterations = 0
        while (iterations < 64) {
            iterations++
            val result = extractor.read(input, pos)
            if (result == Extractor.RESULT_END_OF_INPUT) break
            assertEquals(Extractor.RESULT_CONTINUE, result)
        }
    }

    private fun extractorInputOf(bytes: ByteArray): ExtractorInput {
        val stream = ByteArrayInputStream(bytes)
        val reader = DataReader { buffer, offset, length ->
            val read = stream.read(buffer, offset, length)
            if (read == -1) C.RESULT_END_OF_INPUT else read
        }
        return DefaultExtractorInput(reader, 0L, bytes.size.toLong())
    }

    private fun buildWidevineV0Pssh(kids: List<ByteArray>): ByteArray {
        val proto = ByteBuffer.allocate(kids.size * 18)
        for (kid in kids) {
            proto.put(0x12.toByte())
            proto.put(0x10.toByte())
            proto.put(kid)
        }
        return buildRawPssh(
            systemId = C.WIDEVINE_UUID,
            version = 0,
            explicitKids = emptyList(),
            dataPayload = proto.array(),
        )
    }

    private fun buildV1Pssh(
        systemId: UUID,
        kids: List<ByteArray>,
        dataPayload: ByteArray = ByteArray(0),
    ): ByteArray = buildRawPssh(
        systemId = systemId,
        version = 1,
        explicitKids = kids,
        dataPayload = dataPayload,
    )

    private fun buildRawPssh(
        systemId: UUID,
        version: Int,
        explicitKids: List<ByteArray>,
        dataPayload: ByteArray,
    ): ByteArray {
        val kidSectionSize = if (version >= 1) 4 + explicitKids.size * 16 else 0
        val body = ByteBuffer.allocate(4 + 16 + kidSectionSize + 4 + dataPayload.size)
        body.putInt(version shl 24)
        body.putLong(systemId.mostSignificantBits)
        body.putLong(systemId.leastSignificantBits)
        if (version >= 1) {
            body.putInt(explicitKids.size)
            for (kid in explicitKids) {
                body.put(kid)
            }
        }
        body.putInt(dataPayload.size)
        body.put(dataPayload)
        return mp4Box("pssh", body.array())
    }

    private fun buildSyntheticCbcsZeroKidFmp4(
        psshBoxInMoov: ByteArray?,
        encryptedBlocks: Int,
        clearBlocks: Int,
    ): ByteArray {
        val ftyp = mp4Box(
            "ftyp",
            concat(
                ascii("isom"),
                u32(0x200),
                ascii("isom"),
                ascii("iso5"),
                ascii("dash"),
            ),
        )

        val mvhd = mp4Box("mvhd", ByteArray(96).also { buf ->
            // timescale = 44100 at offset 12, next_track_id = 2 at offset 92
            ByteBuffer.wrap(buf).apply {
                position(12)
                putInt(44_100)
                position(92)
                putInt(2)
            }
        })

        val tkhd = mp4Box("tkhd", ByteArray(84).also { buf ->
            ByteBuffer.wrap(buf).apply {
                putInt(0x00000003) // flags: track enabled + in movie
                position(12)
                putInt(1) // track_id = 1
            }
        })

        val mdhd = mp4Box("mdhd", ByteArray(24).also { buf ->
            ByteBuffer.wrap(buf).apply {
                position(12)
                putInt(44_100) // timescale
            }
        })

        val hdlr = mp4Box(
            "hdlr",
            concat(
                ByteArray(8), // version/flags + pre_defined
                ascii("soun"),
                ByteArray(12),
                "SoundHandler\u0000".toByteArray(Charsets.ISO_8859_1),
            ),
        )

        val smhd = mp4Box("smhd", ByteArray(8))
        val urlBox = mp4Box("url ", u32(1))
        val dref = mp4Box("dref", concat(u32(0), u32(1), urlBox))
        val dinf = mp4Box("dinf", dref)

        val esds = mp4Box(
            "esds",
            byteArrayOf(
                0x00, 0x00, 0x00, 0x00, // version/flags
                0x03, 0x19, 0x00, 0x01, 0x00, // ES_DescrTag
                0x04, 0x11, 0x40, 0x15, 0x00, 0x00, 0x00, // DecoderConfigDescrTag (AAC-LC)
                0x00, 0x01, 0xF4.toByte(), 0x00, // maxBitrate 128000
                0x00, 0x01, 0xF4.toByte(), 0x00, // avgBitrate 128000
                0x05, 0x02, 0x12, 0x10, // DecoderSpecificInfo: AAC-LC 44100Hz stereo
                0x06, 0x01, 0x02, // SLConfigDescriptor
            ),
        )

        val constantIv = ByteArray(16) { (0xC0 + it).toByte() }
        val tencBody = ByteBuffer.allocate(4 + 1 + 1 + 1 + 1 + 16 + 1 + 16).apply {
            putInt(1 shl 24) // version 1, flags 0
            put(0.toByte()) // reserved
            put((((encryptedBlocks and 0x0F) shl 4) or (clearBlocks and 0x0F)).toByte())
            put(1.toByte()) // default_isProtected = 1
            put(0.toByte()) // default_Per_Sample_IV_Size = 0 (constant IV)
            put(ByteArray(16)) // default_KID = all zeros
            put(16.toByte()) // default_constant_IV_size = 16
            put(constantIv)
        }.array()
        val tenc = mp4Box("tenc", tencBody)
        val schi = mp4Box("schi", tenc)
        val schm = mp4Box("schm", concat(u32(0), ascii("cbcs"), u32(0x00010000)))
        val frma = mp4Box("frma", ascii("mp4a"))
        val sinf = mp4Box("sinf", concat(frma, schm, schi))

        val encaHeader = ByteBuffer.allocate(28).apply {
            position(6)
            putShort(1) // data_reference_index
            position(16)
            putShort(2) // channelcount
            putShort(16) // samplesize
            position(24)
            putInt(44_100 shl 16) // samplerate 16.16 fixed-point
        }.array()
        val enca = mp4Box("enca", concat(encaHeader, esds, sinf))
        val stsd = mp4Box("stsd", concat(u32(0), u32(1), enca))
        val stts = mp4Box("stts", ByteArray(8))
        val stsc = mp4Box("stsc", ByteArray(8))
        val stsz = mp4Box("stsz", ByteArray(12))
        val stco = mp4Box("stco", ByteArray(8))
        val stbl = mp4Box("stbl", concat(stsd, stts, stsc, stsz, stco))
        val minf = mp4Box("minf", concat(smhd, dinf, stbl))
        val mdia = mp4Box("mdia", concat(mdhd, hdlr, minf))
        val trak = mp4Box("trak", concat(tkhd, mdia))

        val trex = mp4Box(
            "trex",
            ByteBuffer.allocate(24).apply {
                putInt(0) // version/flags
                putInt(1) // track_id
                putInt(1) // default_sample_description_index
                putInt(1024) // default_sample_duration
                putInt(16) // default_sample_size
                putInt(0) // default_sample_flags
            }.array(),
        )
        val mvex = mp4Box("mvex", trex)

        val moovChildren = mutableListOf(mvhd, trak, mvex)
        if (psshBoxInMoov != null) {
            moovChildren += psshBoxInMoov
        }
        val moov = mp4Box("moov", concat(*moovChildren.toTypedArray()))

        // Build moof with accurate trun data_offset pointing to mdat payload
        val mfhd = mp4Box("mfhd", concat(u32(0), u32(1)))
        val tfhd = mp4Box("tfhd", concat(u32(0x020000), u32(1))) // default-base-is-moof
        val tfdt = mp4Box(
            "tfdt",
            ByteBuffer.allocate(12).apply {
                putInt(1 shl 24) // version 1
                putLong(0L)
            }.array(),
        )
        // First pass with placeholder data_offset=0 to compute exact moof size
        val trunPlaceholder = mp4Box("trun", concat(u32(0x000001), u32(2), u32(0)))
        val moofSize = mp4Box("moof", concat(mfhd, mp4Box("traf", concat(tfhd, tfdt, trunPlaceholder)))).size
        val trun = mp4Box("trun", concat(u32(0x000001), u32(2), u32(moofSize + 8)))
        val traf = mp4Box("traf", concat(tfhd, tfdt, trun))
        val moof = mp4Box("moof", concat(mfhd, traf))
        val mdat = mp4Box("mdat", ByteArray(32) { it.toByte() })

        return concat(ftyp, moov, moof, mdat)
    }

    private fun mp4Box(type: String, payload: ByteArray): ByteArray {
        val size = 8 + payload.size
        return ByteBuffer.allocate(size)
            .putInt(size)
            .put(ascii(type))
            .put(payload)
            .array()
    }

    private fun ascii(value: String): ByteArray = value.toByteArray(Charsets.ISO_8859_1)

    private fun u32(value: Int): ByteArray = ByteBuffer.allocate(4).putInt(value).array()

    private fun concat(vararg chunks: ByteArray): ByteArray {
        val total = chunks.sumOf { it.size }
        val out = ByteArray(total)
        var offset = 0
        for (chunk in chunks) {
            System.arraycopy(chunk, 0, out, offset, chunk.size)
            offset += chunk.size
        }
        return out
    }

    private class RecordingTrackOutput : TrackOutput {
        val formats = mutableListOf<Format>()
        val cryptoSamples = mutableListOf<TrackOutput.CryptoData?>()

        override fun format(format: Format) {
            formats += format
        }

        override fun sampleData(
            input: DataReader,
            length: Int,
            allowEndOfInput: Boolean,
            sampleDataPart: Int,
        ): Int {
            val sink = ByteArray(length)
            return input.read(sink, 0, length)
        }

        override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) {
            data.skipBytes(length)
        }

        override fun sampleMetadata(
            timeUs: Long,
            flags: Int,
            size: Int,
            offset: Int,
            cryptoData: TrackOutput.CryptoData?,
        ) {
            cryptoSamples += cryptoData
        }
    }

    /**
     * Minimal `SampleQueue` subclass mirroring Media3's `HlsSampleQueue` behavior: overrides
     * `getAdjustedUpstreamFormat` to merge `#EXT-X-KEY` `DrmInitData` and invalidates upstream
     * format adjustment when rotated keys arrive between segments.
     */
    private class FakeHlsSampleQueue : SampleQueue(
        DefaultAllocator(/* trimOnReset = */ true, C.DEFAULT_BUFFER_SEGMENT_SIZE),
        /* drmSessionManager = */ null,
        /* drmEventDispatcher = */ null,
    ) {
        private var overridingDrmInitData: DrmInitData? = null
        val receivedCryptoData = mutableListOf<TrackOutput.CryptoData?>()

        fun setOverridingDrmInitData(drmInitData: DrmInitData?) {
            overridingDrmInitData = drmInitData
            invalidateUpstreamFormatAdjustment()
        }

        override fun getAdjustedUpstreamFormat(format: Format): Format {
            val base = super.getAdjustedUpstreamFormat(format)
            val override = overridingDrmInitData ?: return base
            return base.buildUpon().setDrmInitData(override).build()
        }

        override fun sampleMetadata(
            timeUs: Long,
            flags: Int,
            size: Int,
            offset: Int,
            cryptoData: TrackOutput.CryptoData?,
        ) {
            receivedCryptoData += cryptoData
            super.sampleMetadata(timeUs, flags, size, offset, cryptoData)
        }
    }

    private class FakeHlsChunkExtractor(
        private val reusable: Boolean,
        private val packedAudio: Boolean,
        private val onTruncated: () -> Unit,
        private val emitSample: (ExtractorOutput, Boolean) -> Unit,
    ) : HlsMediaChunkExtractor {
        private lateinit var output: ExtractorOutput
        private var readCount = 0

        override fun init(extractorOutput: ExtractorOutput) {
            output = extractorOutput
        }

        override fun read(extractorInput: ExtractorInput): Boolean {
            readCount++
            emitSample(output, readCount == 1)
            return false
        }

        override fun isPackedAudioExtractor(): Boolean = packedAudio

        override fun isReusable(): Boolean = reusable

        override fun recreate(): HlsMediaChunkExtractor =
            FakeHlsChunkExtractor(reusable, packedAudio, onTruncated, emitSample)

        override fun onTruncatedSegmentParsed() {
            onTruncated()
        }
    }
}
