package com.amplayer.navidrome.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.pow

class AudioQualityTest {

    @Test
    fun audioFormatDetectsLosslessAndLossyFormats() {
        assertEquals(AudioFormat.FLAC, AudioFormat.fromSuffixOrMime("flac"))
        assertEquals(AudioFormat.ALAC, AudioFormat.fromSuffixOrMime("m4a", "audio/alac"))
        assertEquals(AudioFormat.UNKNOWN, AudioFormat.fromSuffixOrMime("m4a", "audio/mp4"))
        assertEquals(AudioFormat.UNKNOWN, AudioFormat.fromSuffixOrMime("m4a", "audio/eac3-joc"))
        assertEquals(AudioFormat.AAC, AudioFormat.fromSuffixOrMime("m4a", "audio/mp4a-latm"))
        assertEquals(AudioFormat.AAC, AudioFormat.fromSuffixOrMime("m4a", "audio/mp4a-latm; codecs=mp4a.40.2"))
        assertEquals(AudioFormat.OPUS, AudioFormat.fromSuffixOrMime(null, "audio/opus"))
        assertEquals(AudioFormat.MP3, AudioFormat.fromSuffixOrMime(".MP3"))
        assertEquals(AudioFormat.UNKNOWN, AudioFormat.fromSuffixOrMime(null, null))
    }

    @Test
    fun extractExtensionFromPathRecoversSuffixFromPathsUrisAndCueTracks() {
        assertEquals("flac", AudioFormat.extractExtensionFromPath("/music/Utada/Automatic.FLAC"))
        assertEquals("wav", AudioFormat.extractExtensionFromPath("content://com.android.externalstorage.documents/document/primary%3AMusic%2FTrack.wav"))
        assertEquals("m4a", AudioFormat.extractExtensionFromPath("https://example.com/audio/song.m4a?token=abc#t=10"))
        assertEquals(
            "flac",
            AudioFormat.extractExtensionFromPath(
                LocalCuePlaybackPath("file:///storage/emulated/0/Music/Album.flac", 0L, 180_000L).encode(),
            ),
        )
        assertEquals(null, AudioFormat.extractExtensionFromPath("/music/no_extension"))
        assertEquals(null, AudioFormat.extractExtensionFromPath("/music/.hidden"))
        assertEquals(null, AudioFormat.extractExtensionFromPath(null))

        val songWithPathOnly = Song(
            id = "s-path",
            serverId = ServerId("srv"),
            title = "Automatic",
            displayArtist = "宇多田ヒカル",
            path = "/Music/First Love/01 Automatic.flac",
            bitDepth = 24,
            samplingRateHz = 96_000,
        )
        assertEquals(AudioFormat.FLAC, songWithPathOnly.audioFormat)
        assertEquals(AudioQualityBadge.HiResLossless, songWithPathOnly.sourceQualityBadge)
    }

    @Test
    fun transcodeProfilesGenerateStableCacheKeySegments() {
        assertTrue(TranscodeProfile.WiFiDefault.isOriginalStream)
        assertEquals("raw:0", TranscodeProfile.WiFiDefault.cacheKeySegment)

        assertTrue(TranscodeProfile.CellularDefault.isOriginalStream)
        assertEquals("raw:0", TranscodeProfile.CellularDefault.cacheKeySegment)

        assertFalse(TranscodeProfile.DataSaver.isOriginalStream)
        assertEquals("opus:96", TranscodeProfile.DataSaver.cacheKeySegment)

        val customOpus160 = TranscodeProfile(format = AudioFormat.OPUS, maxBitRateKbps = 160)
        assertFalse(customOpus160.isOriginalStream)
        assertEquals("opus:160", customOpus160.cacheKeySegment)

        assertThrows(IllegalArgumentException::class.java) {
            TranscodeProfile(format = AudioFormat.OPUS, maxBitRateKbps = -1)
        }
    }

    @Test
    fun replayGainResolvesModeAndAppliesClippingProtection() {
        val info = ReplayGainInfo(
            trackGainDb = -6.0,
            albumGainDb = 4.0,
            trackPeak = 0.95,
            albumPeak = 0.90,
            fallbackGainDb = -3.0,
        )

        assertEquals(1.0, info.computeLinearGain(ReplayGainMode.OFF), 1e-6)

        val expectedTrackLinear = 10.0.pow(-6.0 / 20.0)
        assertEquals(
            expectedTrackLinear,
            info.computeLinearGain(ReplayGainMode.AUTO, preferAlbumGain = false),
            1e-6,
        )

        // +4dB raw linear is ~1.5849, clamped by 1.0 / 0.90 = 1.1111...
        assertEquals(
            1.0 / 0.90,
            info.computeLinearGain(ReplayGainMode.AUTO, preferAlbumGain = true, preventClipping = true),
            1e-6,
        )

        // Without clipping protection, full +4dB + 2dB preamp = +6dB (~1.9953)
        assertEquals(
            10.0.pow(6.0 / 20.0),
            info.computeLinearGain(
                mode = ReplayGainMode.ALBUM,
                preAmpDb = 2.0,
                preventClipping = false,
            ),
            1e-6,
        )
    }

    @Test
    fun replayGainHandlesMissingAndInvalidBoundaryValuesSafely() {
        val fallbackOnly = ReplayGainInfo(
            fallbackGainDb = -2.0,
            trackPeak = 0.0,
        )
        assertTrue(fallbackOnly.hasData)
        assertEquals(
            10.0.pow(-2.0 / 20.0),
            fallbackOnly.computeLinearGain(ReplayGainMode.TRACK),
            1e-6,
        )

        val invalidValues = ReplayGainInfo(
            trackGainDb = Double.NaN,
            trackPeak = -1.0,
        )
        assertEquals(1.0, invalidValues.computeLinearGain(ReplayGainMode.TRACK), 1e-6)

        val empty = ReplayGainInfo()
        assertFalse(empty.hasData)
        assertEquals(1.0, empty.computeLinearGain(ReplayGainMode.AUTO), 1e-6)
    }

    @Test
    fun audioQualityBadgeClassifiesHiResLosslessAndTranscoded() {
        val hiRes = AudioQualityBadge.resolve(
            sourceFormat = AudioFormat.FLAC,
            bitDepth = 24,
            samplingRateHz = 96_000,
        )
        assertEquals(AudioQualityBadge.HiResLossless, hiRes)
        assertEquals("Hi-Res Lossless", hiRes.label)
        assertTrue(hiRes.isLossless)

        val cdLossless = AudioQualityBadge.resolve(
            sourceFormat = AudioFormat.FLAC,
            bitDepth = 16,
            samplingRateHz = 44_100,
        )
        assertEquals(AudioQualityBadge.Lossless, cdLossless)

        val cellularDefaultRaw = AudioQualityBadge.resolve(
            sourceFormat = AudioFormat.FLAC,
            bitDepth = 24,
            samplingRateHz = 96_000,
            activeTranscodeProfile = TranscodeProfile.CellularDefault,
        )
        assertEquals(AudioQualityBadge.HiResLossless, cellularDefaultRaw)
        assertTrue(cellularDefaultRaw.isLossless)

        val cellularTranscoded = AudioQualityBadge.resolve(
            sourceFormat = AudioFormat.FLAC,
            bitDepth = 24,
            samplingRateHz = 96_000,
            activeTranscodeProfile = TranscodeProfile(format = AudioFormat.OPUS, maxBitRateKbps = 160),
        )
        assertEquals(AudioQualityBadge.Transcoded(AudioFormat.OPUS, 160), cellularTranscoded)
        assertEquals("Opus 160kbps", cellularTranscoded.label)
        assertFalse(cellularTranscoded.isLossless)

        val mp3Lossy = AudioQualityBadge.resolve(
            sourceFormat = AudioFormat.MP3,
            bitRateKbps = 320,
        )
        assertEquals("MP3 320kbps", mp3Lossy.label)

        val aacLossy = AudioQualityBadge.resolve(
            sourceFormat = AudioFormat.AAC,
            bitRateKbps = 256,
        )
        assertEquals("AAC 256kbps", aacLossy.label)

        val vorbisLossy = AudioQualityBadge.resolve(
            sourceFormat = AudioFormat.OGG,
            bitRateKbps = 192,
        )
        assertEquals("Vorbis 192kbps", vorbisLossy.label)
    }

    @Test
    fun alacUsesIdenticalLosslessAndHiResStrategyAsFlac() {
        val cases = listOf(
            Triple(16, 44_100, AudioQualityBadge.Lossless),
            Triple(24, 44_100, AudioQualityBadge.Lossless),
            Triple(16, 48_000, AudioQualityBadge.Lossless),
            Triple(24, 48_000, AudioQualityBadge.Lossless),
            Triple(32, 48_000, AudioQualityBadge.Lossless),
            Triple(16, 88_199, AudioQualityBadge.Lossless),
            Triple(16, 88_200, AudioQualityBadge.HiResLossless),
            Triple(16, 96_000, AudioQualityBadge.HiResLossless),
            Triple(24, 88_200, AudioQualityBadge.HiResLossless),
            Triple(24, 96_000, AudioQualityBadge.HiResLossless),
            Triple(24, 192_000, AudioQualityBadge.HiResLossless),
            Triple(null, 88_200, AudioQualityBadge.HiResLossless),
            Triple(null, 96_000, AudioQualityBadge.HiResLossless),
            Triple(null, 44_100, AudioQualityBadge.Lossless),
            Triple(null, null, AudioQualityBadge.Lossless),
        )
        for ((depth, rate, expected) in cases) {
            val flacBadge = AudioQualityBadge.resolve(AudioFormat.FLAC, bitDepth = depth, samplingRateHz = rate)
            val alacBadge = AudioQualityBadge.resolve(AudioFormat.ALAC, bitDepth = depth, samplingRateHz = rate)
            assertEquals("ALAC must match FLAC for $depth-bit / $rate Hz", flacBadge, alacBadge)
            assertEquals("Unexpected badge for $depth-bit / $rate Hz", expected, alacBadge)
            assertTrue(alacBadge.isLossless)
        }

        // Lossless files explicitly below 44.1 kHz do not qualify as Lossless and report codec + bitrate
        val lowRateWav = AudioQualityBadge.resolve(
            sourceFormat = AudioFormat.WAV,
            bitRateKbps = 512,
            bitDepth = 16,
            samplingRateHz = 32_000,
        )
        assertEquals(AudioQualityBadge.Lossy(AudioFormat.WAV, bitRateKbps = 512), lowRateWav)
        assertEquals("WAV 512kbps", lowRateWav.label)
        assertFalse(lowRateWav.isLossless)

        // Lossy codecs never classify as Lossless or Hi-Res even at high sample rates
        val highRateAac = AudioQualityBadge.resolve(
            sourceFormat = AudioFormat.AAC,
            bitRateKbps = 256,
            bitDepth = 24,
            samplingRateHz = 96_000,
        )
        assertEquals(AudioQualityBadge.Lossy(AudioFormat.AAC, bitRateKbps = 256), highRateAac)
        assertEquals("AAC 256kbps", highRateAac.label)
        assertFalse(highRateAac.isLossless)

        // DSD without explicit sampleRate still classifies as Hi-Res Lossless
        val dsdNoRate = Song(
            id = "dsd-no-rate",
            serverId = ServerId("srv"),
            title = "DSD Track",
            displayArtist = "Artist",
            suffix = "dsf",
            contentType = "audio/dsf",
            bitDepth = 1,
            samplingRateHz = null,
        )
        assertEquals(AudioQualityBadge.HiResLossless, dsdNoRate.sourceQualityBadge)

        // ALAC signaled via audio/alac or RFC 6381 codecs=alac inside .m4a
        val alacM4aSong = Song(
            id = "alac-m4a-hires",
            serverId = ServerId("srv"),
            title = "ALAC Hi-Res",
            displayArtist = "Artist",
            suffix = "m4a",
            contentType = "audio/mp4; codecs=\"alac\"",
            bitDepth = 24,
            samplingRateHz = 96_000,
        )
        assertEquals(AudioFormat.ALAC, alacM4aSong.audioFormat)
        assertEquals(AudioQualityBadge.HiResLossless, alacM4aSong.sourceQualityBadge)
    }

    @Test
    fun dolbyAtmosMatcherRecognizesEac3JocAc4ImsAc4AjocAndVariants() {
        val eac3Variants = listOf(
            "eac3joc",
            "EAC3JOC",
            "eac3-joc",
            "eac3_joc",
            "ec-3 joc",
            "E-AC-3 JOC",
            "ec3joc",
            "audio/eac3-joc",
            "audio/e-ac3-joc",
            "ec+3",
        )
        for (variant in eac3Variants) {
            assertEquals(
                "Expected EAC3_JOC for $variant",
                DolbyAtmosCodecProfile.EAC3_JOC,
                DolbyAtmosCodecMatcher.detect(suffix = variant),
            )
            assertTrue(DolbyAtmosCodecMatcher.isDolbyAtmos(contentType = variant))
        }

        val ac4ImsVariants = listOf(
            "ac4ims",
            "AC4IMS",
            "ac4-ims",
            "ac4_ims",
            "ac-4 ims",
            "AC-4 IMS",
            "audio/ac4-ims",
            "ac-4.02.02",
            "ac-4.02.02.00",
        )
        for (variant in ac4ImsVariants) {
            assertEquals(
                "Expected AC4_IMS for $variant",
                DolbyAtmosCodecProfile.AC4_IMS,
                DolbyAtmosCodecMatcher.detect(codecs = variant),
            )
        }

        val ac4AjocVariants = listOf(
            "ac4ajoc",
            "AC4AJOC",
            "ac4-ajoc",
            "ac4_ajoc",
            "ac-4 ajoc",
            "AC-4 A-JOC",
            "audio/ac4-ajoc",
            "ac-4.02.01",
            "ac-4.02.01.00",
        )
        for (variant in ac4AjocVariants) {
            assertEquals(
                "Expected AC4_A_JOC for $variant",
                DolbyAtmosCodecProfile.AC4_A_JOC,
                DolbyAtmosCodecMatcher.detect(codecs = variant),
            )
        }

        // Content-Type with RFC 6381 codecs parameter
        assertEquals(
            DolbyAtmosCodecProfile.AC4_IMS,
            DolbyAtmosCodecMatcher.detect(contentType = "audio/ac4; codecs=\"ac-4.02.02.00\""),
        )
        assertEquals(
            DolbyAtmosCodecProfile.AC4_A_JOC,
            DolbyAtmosCodecMatcher.detect(contentType = "audio/mp4; codecs=ac-4.02.01.00"),
        )
        assertEquals(
            DolbyAtmosCodecProfile.EAC3_JOC,
            DolbyAtmosCodecMatcher.detect(contentType = "audio/mp4; codecs=ec+3"),
        )

        // Plain non-Atmos codecs must not falsely match Atmos
        for (nonAtmos in listOf("eac3", "ec-3", "ac4", "ac-4", "ac3", "aac", "alac", "flac", "mp3", "m4a", "audio/mp4")) {
            assertFalse("Must not classify $nonAtmos as Dolby Atmos", DolbyAtmosCodecMatcher.isDolbyAtmos(suffix = nonAtmos, contentType = nonAtmos))
        }

        // Song.sourceQualityBadge resolves Dolby Atmos for eac3joc/ac4ims/ac4ajoc
        for (suffix in listOf("eac3joc", "ac4ims", "ac4ajoc")) {
            val atmosSong = Song(
                id = "atmos-$suffix",
                serverId = ServerId("srv"),
                title = "Spatial Track",
                displayArtist = "Artist",
                suffix = suffix,
                bitRateKbps = 768,
            )
            assertTrue(atmosSong.isDolbyAtmos)
            assertEquals(AudioQualityBadge.DolbyAtmos, atmosSong.sourceQualityBadge)
        }
    }

    @Test
    fun dsdOneBitHighSampleRateClassifiesAsHiResLosslessAndSupportsDffMimes() {
        for (rate in listOf(2_822_400, 5_644_800, 11_289_600, 22_579_200)) {
            val badge = AudioQualityBadge.resolve(
                sourceFormat = AudioFormat.UNKNOWN,
                bitDepth = 1,
                samplingRateHz = rate,
                isLosslessSource = true,
            )
            assertEquals("1-bit DSD at $rate Hz must be Hi-Res Lossless", AudioQualityBadge.HiResLossless, badge)
            assertTrue(badge.isLossless)
        }

        val dsfSong = Song(
            id = "dsd64-happy",
            serverId = ServerId("local"),
            title = "Happy",
            displayArtist = "The Rolling Stones",
            suffix = "dsf",
            contentType = "audio/dsf",
            bitDepth = 1,
            samplingRateHz = 2_822_400,
            bitRateKbps = 5644,
        )
        assertEquals(AudioQualityBadge.HiResLossless, dsfSong.sourceQualityBadge)

        val dffSong = dsfSong.copy(id = "dsd128-dff", suffix = null, contentType = "audio/dff", samplingRateHz = 5_644_800)
        assertTrue(AudioFormat.isAdditionalLossless(suffix = null, contentType = "audio/dff"))
        assertTrue(AudioFormat.isAdditionalLossless(suffix = null, contentType = "audio/x-dff"))
        assertEquals("DSD", AudioFormat.resolveKnownCodecLabel(suffix = null, contentType = "audio/x-dff"))
        assertEquals(AudioQualityBadge.HiResLossless, dffSong.sourceQualityBadge)
    }

    @Test
    fun bpsToRoundedKbpsRoundsToNearestKbpsWithoutTruncating() {
        assertEquals(256, AudioFormat.bpsToRoundedKbps(256_000L))
        assertEquals(256, AudioFormat.bpsToRoundedKbps(255_800L))
        assertEquals(256, AudioFormat.bpsToRoundedKbps(256_499L))
        assertEquals(257, AudioFormat.bpsToRoundedKbps(256_500L))
        assertEquals(null, AudioFormat.bpsToRoundedKbps(0L))
        assertEquals(null, AudioFormat.bpsToRoundedKbps(-128_000L))
        assertEquals(null, AudioFormat.bpsToRoundedKbps(null))
    }
}
