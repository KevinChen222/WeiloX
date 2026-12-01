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
        assertEquals("Opus 160k", cellularTranscoded.label)
        assertFalse(cellularTranscoded.isLossless)

        val mp3Lossy = AudioQualityBadge.resolve(
            sourceFormat = AudioFormat.MP3,
            bitRateKbps = 320,
        )
        assertEquals("MP3 320k", mp3Lossy.label)
    }
}
