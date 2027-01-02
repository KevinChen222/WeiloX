package com.amplayer.navidrome.ui

import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.AudioFormat
import com.amplayer.navidrome.core.model.AudioQualityBadge
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.playback.media.probe.AudioCodec
import com.amplayer.navidrome.core.playback.media.probe.AudioTrackInfo
import com.amplayer.navidrome.core.playback.media.probe.AudioTrackProfile
import com.amplayer.navidrome.ui.album.AlbumDetailMetadataHelper
import kotlinx.collections.immutable.persistentListOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AlbumMetadataFormatterTest {

    private val testServerId = ServerId("srv-album-ui-test")

    @Test
    fun `resolveDisplayGenres handles single and two genres cleanly`() {
        assertEquals(
            listOf("国语流行"),
            AlbumMetadataFormatter.resolveDisplayGenres(listOf("国语流行")),
        )
        assertEquals(
            "国语流行",
            AlbumMetadataFormatter.formatDisplayGenres(listOf("国语流行")),
        )
        assertEquals(
            listOf("国语流行", "电子"),
            AlbumMetadataFormatter.resolveDisplayGenres(listOf("国语流行", "电子")),
        )
        assertEquals(
            "国语流行 / 电子",
            AlbumMetadataFormatter.formatDisplayGenres(listOf("国语流行", "电子")),
        )
    }

    @Test
    fun `resolveDisplayGenres truncates three or more list genres to first two`() {
        val result = AlbumMetadataFormatter.resolveDisplayGenres(
            listOf("国语流行", "电子", "摇滚", "民谣"),
        )
        assertEquals(listOf("国语流行", "电子"), result)
        assertEquals(
            "国语流行 / 电子",
            AlbumMetadataFormatter.formatDisplayGenres(listOf("国语流行", "电子", "摇滚", "民谣")),
        )
    }

    @Test
    fun `resolveDisplayGenres splits common multi-genre delimiters and caps at two`() {
        assertEquals(
            listOf("Mandopop", "Electronic"),
            AlbumMetadataFormatter.resolveDisplayGenres(listOf("Mandopop / Electronic / Indie / Rock")),
        )
        assertEquals(
            listOf("Pop", "Synthpop"),
            AlbumMetadataFormatter.resolveDisplayGenres(listOf("Pop, Synthpop, Dance")),
        )
        assertEquals(
            listOf("国语流行", "电子"),
            AlbumMetadataFormatter.resolveDisplayGenres(listOf("国语流行，电子，另类摇滚")),
        )
        assertEquals(
            listOf("Jazz", "Soul"),
            AlbumMetadataFormatter.resolveDisplayGenres(listOf("Jazz; Soul; Funk; Blues")),
        )
        assertEquals(
            listOf("民谣", "独立"),
            AlbumMetadataFormatter.resolveDisplayGenres(listOf("民谣；独立；摇滚")),
        )
        assertEquals(
            listOf("Ambient", "Downtempo"),
            AlbumMetadataFormatter.resolveDisplayGenres(listOf("Ambient · Downtempo · Chillout")),
        )
        assertEquals(
            listOf("国风", "流行"),
            AlbumMetadataFormatter.resolveDisplayGenres(listOf("国风、流行、古风")),
        )
        assertEquals(
            listOf("Classical", "Soundtrack"),
            AlbumMetadataFormatter.resolveDisplayGenres(listOf("Classical\u0000Soundtrack\u0000Instrumental")),
        )
        assertEquals(
            listOf("Electronic", "House"),
            AlbumMetadataFormatter.resolveDisplayGenres(listOf("Electronic | House ／ Techno • Trance")),
        )
    }

    @Test
    fun `resolveDisplayGenres deduplicates case-insensitively and preserves first casing`() {
        val result = AlbumMetadataFormatter.resolveDisplayGenres(
            listOf("Pop / pop,  POP ; Electronic / electronic ; Rock"),
        )
        assertEquals(listOf("Pop", "Electronic"), result)
    }

    @Test
    fun `resolveDisplayGenres keeps ampersand and hyphenated genres intact`() {
        val result = AlbumMetadataFormatter.resolveDisplayGenres(
            listOf("R&B / Hip-Hop / Post-Rock / Drum & Bass"),
        )
        assertEquals(listOf("R&B", "Hip-Hop"), result)
    }

    @Test
    fun `resolveDisplayGenres ignores blanks and delimiter-only strings and falls back to song genres`() {
        assertEquals(
            emptyList<String>(),
            AlbumMetadataFormatter.resolveDisplayGenres(listOf("", "   ", " / , ; · ")),
        )
        assertNull(
            AlbumMetadataFormatter.formatDisplayGenres(listOf("", "  /  ")),
        )

        val fallback = AlbumMetadataFormatter.resolveDisplayGenres(
            albumGenres = listOf("  "),
            fallbackSongGenres = listOf("Indie Pop, Dream Pop, Shoegaze"),
        )
        assertEquals(listOf("Indie Pop", "Dream Pop"), fallback)

        // Album genres take precedence over song fallback genres
        val albumWins = AlbumMetadataFormatter.resolveDisplayGenres(
            albumGenres = listOf("国语流行"),
            fallbackSongGenres = listOf("Electronic", "Rock"),
        )
        assertEquals(listOf("国语流行"), albumWins)
    }

    @Test
    fun `formatMetadataPrefix combines max-2 genres and valid year without dangling separators`() {
        assertEquals(
            "国语流行 / 电子 · 2015",
            AlbumMetadataFormatter.formatMetadataPrefix(
                albumGenres = listOf("国语流行 / 电子 / 另类"),
                year = 2015,
            ),
        )
        assertEquals(
            "国语流行",
            AlbumMetadataFormatter.formatMetadataPrefix(
                albumGenres = listOf("国语流行"),
                year = null,
            ),
        )
        assertEquals(
            "2015",
            AlbumMetadataFormatter.formatMetadataPrefix(
                albumGenres = emptyList(),
                year = 2015,
            ),
        )
        assertEquals(
            "国语流行",
            AlbumMetadataFormatter.formatMetadataPrefix(
                albumGenres = listOf("国语流行"),
                year = 0,
            ),
        )
        assertEquals(
            "",
            AlbumMetadataFormatter.formatMetadataPrefix(
                albumGenres = listOf("  "),
                year = null,
            ),
        )
    }

    @Test
    fun `resolveAlbumQualityBadge and label prioritize Atmos then Hi-Res then Lossless then known lossy`() {
        val mp3Song = sampleSong(id = "s1", suffix = "mp3", bitRateKbps = 320)
        val flacSong = sampleSong(id = "s2", suffix = "flac", bitDepth = 16, samplingRateHz = 44_100)
        val hiResSong = sampleSong(id = "s3", suffix = "flac", bitDepth = 24, samplingRateHz = 96_000)
        val unknownSong = sampleSong(id = "s4", suffix = null, bitRateKbps = null)
        val unknownWithBitrate = sampleSong(id = "s5", suffix = null, bitRateKbps = 258)

        assertNull(AlbumMetadataFormatter.resolveAlbumQualityBadge(emptyList()))
        assertNull(AlbumMetadataFormatter.resolveAlbumQualityBadge(listOf(unknownSong)))
        assertNull(
            "Unknown format without codec must never emit generic Audio 258kbps",
            AlbumMetadataFormatter.resolveAlbumQualityBadge(listOf(unknownWithBitrate)),
        )

        val hiResBadge = AlbumMetadataFormatter.resolveAlbumQualityBadge(listOf(mp3Song, flacSong, hiResSong))
        assertEquals(AudioQualityBadge.HiResLossless, hiResBadge)
        assertEquals("Hi-Res Lossless", AlbumMetadataFormatter.resolveQualityLabel(hiResBadge))

        val losslessBadge = AlbumMetadataFormatter.resolveAlbumQualityBadge(listOf(mp3Song, flacSong))
        assertEquals(AudioQualityBadge.Lossless, losslessBadge)
        assertEquals("Lossless", AlbumMetadataFormatter.resolveQualityLabel(losslessBadge))

        val lossyBadge = AlbumMetadataFormatter.resolveAlbumQualityBadge(listOf(unknownSong, mp3Song))
        assertEquals("MP3 320kbps", AlbumMetadataFormatter.resolveQualityLabel(lossyBadge))
    }

    @Test
    fun `album page formats lossy codecs as Codec plus audio bitrate and never generic Audio`() {
        val aacSong = sampleSong(id = "aac", suffix = "aac", bitRateKbps = 256)
        assertEquals("AAC 256kbps", AlbumMetadataFormatter.resolveQualityLabel(AlbumMetadataFormatter.resolveAlbumQualityBadge(listOf(aacSong))))

        val opusSong = sampleSong(id = "opus", suffix = "opus", bitRateKbps = 160)
        assertEquals("Opus 160kbps", AlbumMetadataFormatter.resolveQualityLabel(AlbumMetadataFormatter.resolveAlbumQualityBadge(listOf(opusSong))))

        val oggSong = sampleSong(id = "ogg", suffix = "ogg", bitRateKbps = 192)
        assertEquals("Vorbis 192kbps", AlbumMetadataFormatter.resolveQualityLabel(AlbumMetadataFormatter.resolveAlbumQualityBadge(listOf(oggSong))))

        // Unprobed M4A container with server whole-file bitrate 258 never shows "Audio 258k",
        // and once probed with true audio-track bitrate (256,000 bps) resolves to "AAC 256kbps".
        val m4aAacSong = sampleSong(
            id = "m4a-aac",
            suffix = "m4a",
            contentType = "audio/mp4",
            bitRateKbps = 258,
        )
        val unprobedLabel = AlbumMetadataFormatter.resolveQualityLabel(
            AlbumMetadataFormatter.resolveAlbumQualityBadge(listOf(m4aAacSong)),
        )
        assertFalse("Must never show generic Audio label, got $unprobedLabel", unprobedLabel.orEmpty().startsWith("Audio"))
        assertEquals("M4A 258kbps", unprobedLabel)

        val probedAacBadge = AlbumMetadataFormatter.resolveAlbumQualityBadge(
            songs = listOf(m4aAacSong),
            probedTracksBySongId = mapOf(
                "m4a-aac" to AudioTrackInfo(
                    codec = AudioCodec.AAC,
                    profile = AudioTrackProfile.AAC_LC,
                    averageBitrateBps = 256_000L,
                    sampleRateHz = 44_100,
                    channelCount = 2,
                ),
            ),
        )
        assertEquals(AudioQualityBadge.Lossy(AudioFormat.AAC, bitRateKbps = 256), probedAacBadge)
        assertEquals("AAC 256kbps", AlbumMetadataFormatter.resolveQualityLabel(probedAacBadge))
    }

    @Test
    fun `album page classifies ALAC identically to FLAC for Lossless and Hi-Res Lossless`() {
        val alacCd = sampleSong(id = "alac-cd", suffix = "m4a", contentType = "audio/alac", bitDepth = 16, samplingRateHz = 44_100)
        val alac48 = sampleSong(id = "alac-48", suffix = "alac", bitDepth = 24, samplingRateHz = 48_000)
        val alacHiRes = sampleSong(id = "alac-hires", suffix = "m4a", contentType = "audio/alac", bitDepth = 24, samplingRateHz = 96_000)

        assertEquals(AudioQualityBadge.Lossless, AlbumMetadataFormatter.resolveAlbumQualityBadge(listOf(alacCd)))
        assertEquals("Lossless", AlbumMetadataFormatter.resolveQualityLabel(AlbumMetadataFormatter.resolveAlbumQualityBadge(listOf(alacCd))))
        assertEquals(AudioQualityBadge.Lossless, AlbumMetadataFormatter.resolveAlbumQualityBadge(listOf(alac48)))
        assertEquals(AudioQualityBadge.HiResLossless, AlbumMetadataFormatter.resolveAlbumQualityBadge(listOf(alacHiRes)))
        assertEquals("Hi-Res Lossless", AlbumMetadataFormatter.resolveQualityLabel(AlbumMetadataFormatter.resolveAlbumQualityBadge(listOf(alacHiRes))))

        // Probed ALAC inside generic audio/mp4 container resolves identically to FLAC
        val m4aAlacSong = sampleSong(id = "m4a-alac", suffix = "m4a", contentType = "audio/mp4", bitRateKbps = 2400)
        val probedCd = AlbumMetadataFormatter.resolveAlbumQualityBadge(
            songs = listOf(m4aAlacSong),
            probedTracksBySongId = mapOf(
                "m4a-alac" to AudioTrackInfo(codec = AudioCodec.ALAC, bitDepth = 16, sampleRateHz = 44_100),
            ),
        )
        assertEquals(AudioQualityBadge.Lossless, probedCd)
        val probedHiRes = AlbumMetadataFormatter.resolveAlbumQualityBadge(
            songs = listOf(m4aAlacSong),
            probedTracksBySongId = mapOf(
                "m4a-alac" to AudioTrackInfo(codec = AudioCodec.ALAC, bitDepth = 24, sampleRateHz = 96_000),
            ),
        )
        assertEquals(AudioQualityBadge.HiResLossless, probedHiRes)
    }

    @Test
    fun `album page recognizes eac3joc ac4ims ac4ajoc variants and probed tracks as Dolby Atmos`() {
        val variants = listOf(
            "eac3joc" to null,
            "ac4ims" to null,
            "ac4ajoc" to null,
            "eac3-joc" to null,
            "ec-3 joc" to null,
            "ac-4 ims" to null,
            "ac-4 ajoc" to null,
            "eac3_joc" to null,
            "m4a" to "audio/eac3-joc",
            "m4a" to "audio/ac4-ims",
            "m4a" to "audio/ac4-ajoc",
            "m4a" to "audio/mp4; codecs=ac-4.02.02.00",
            "m4a" to "audio/mp4; codecs=ac-4.02.01.00",
            "m4a" to "audio/mp4; codecs=ec+3",
        )
        for ((suffix, contentType) in variants) {
            val song = sampleSong(id = "atmos-$suffix-$contentType", suffix = suffix, contentType = contentType, bitRateKbps = 768)
            val badge = AlbumMetadataFormatter.resolveAlbumQualityBadge(listOf(song))
            assertEquals("Expected DolbyAtmos for suffix=$suffix contentType=$contentType", AudioQualityBadge.DolbyAtmos, badge)
            assertEquals("Dolby Atmos", AlbumMetadataFormatter.resolveQualityLabel(badge))
        }

        // Probed tracks with EAC3_JOC, AC4_IMS, AC4_A_JOC profiles
        val m4aSong = sampleSong(id = "m4a-atmos", suffix = "m4a", contentType = "audio/mp4", bitRateKbps = 768)
        for (profile in listOf(AudioTrackProfile.EAC3_JOC, AudioTrackProfile.AC4_IMS, AudioTrackProfile.AC4_A_JOC)) {
            val codec = if (profile == AudioTrackProfile.EAC3_JOC) AudioCodec.EAC3 else AudioCodec.AC4
            val badge = AlbumMetadataFormatter.resolveAlbumQualityBadge(
                songs = listOf(m4aSong),
                probedTracksBySongId = mapOf("m4a-atmos" to AudioTrackInfo(codec = codec, profile = profile)),
            )
            assertEquals(AudioQualityBadge.DolbyAtmos, badge)
        }
    }

    @Test
    fun `selectSongForQualityProbe picks highest-rate m4a container or local lossy and skips conclusive hi-res or all-atmos`() {
        val m4a44 = sampleSong(id = "m4a-44", suffix = "m4a", contentType = "audio/mp4", samplingRateHz = 44_100, bitRateKbps = 258)
        val m4a96 = sampleSong(id = "m4a-96", suffix = "m4a", contentType = "audio/mp4", samplingRateHz = 96_000, bitRateKbps = 2400)
        val flacHiRes = sampleSong(id = "hires", suffix = "flac", bitDepth = 16, samplingRateHz = 96_000)
        val atmosSong1 = sampleSong(id = "atmos-1", suffix = "eac3joc", bitRateKbps = 768)
        val atmosSong2 = sampleSong(id = "atmos-2", suffix = "ac4ims", bitRateKbps = 768)
        val onlineMp3 = sampleSong(id = "mp3", suffix = "mp3", bitRateKbps = 320)
        val localMp3 = onlineMp3.copy(id = "local-mp3", serverId = ServerId("${ServerId.LOCAL_PREFIX}music"))

        assertEquals(m4a44, AlbumMetadataFormatter.selectSongForQualityProbe(listOf(onlineMp3, m4a44)))
        assertEquals(m4a96, AlbumMetadataFormatter.selectSongForQualityProbe(listOf(m4a44, m4a96)))
        assertNull(AlbumMetadataFormatter.selectSongForQualityProbe(listOf(flacHiRes, m4a44)))
        // Partial Atmos + opaque M4A must still probe the M4A to determine whether the whole album is Atmos
        assertEquals(m4a44, AlbumMetadataFormatter.selectSongForQualityProbe(listOf(atmosSong1, m4a44)))
        assertNull(AlbumMetadataFormatter.selectSongForQualityProbe(listOf(atmosSong1, atmosSong2)))
        assertNull(AlbumMetadataFormatter.selectSongForQualityProbe(listOf(onlineMp3)))
        assertEquals(localMp3, AlbumMetadataFormatter.selectSongForQualityProbe(listOf(localMp3)))
    }

    @Test
    fun `album badge requires all tracks Dolby Atmos and selects by highest sample rate independent of bit depth`() {
        val atmos1 = sampleSong(id = "a1", suffix = "eac3joc", samplingRateHz = 48_000, bitRateKbps = 768)
        val atmos2 = sampleSong(id = "a2", suffix = "ac4ims", samplingRateHz = 48_000, bitRateKbps = 768)
        val flac16_44 = sampleSong(id = "f44", suffix = "flac", bitDepth = 16, samplingRateHz = 44_100)
        val flac24_48 = sampleSong(id = "f48", suffix = "flac", bitDepth = 24, samplingRateHz = 48_000)
        val flac16_88 = sampleSong(id = "f88", suffix = "flac", bitDepth = 16, samplingRateHz = 88_200)
        val wav32 = sampleSong(id = "w32", suffix = "wav", bitDepth = 16, samplingRateHz = 32_000, bitRateKbps = 512)
        val mp3_44 = sampleSong(id = "mp3", suffix = "mp3", samplingRateHz = 44_100, bitRateKbps = 320)
        val aac_48 = sampleSong(id = "aac", suffix = "aac", samplingRateHz = 48_000, bitRateKbps = 256)
        val unknown = sampleSong(id = "unk", suffix = null, bitRateKbps = null)

        // All-Dolby album -> Dolby Atmos
        assertEquals(AudioQualityBadge.DolbyAtmos, AlbumMetadataFormatter.resolveAlbumQualityBadge(listOf(atmos1, atmos2)))

        // Partial-Dolby albums NEVER display Dolby Atmos
        assertEquals(AudioQualityBadge.Lossless, AlbumMetadataFormatter.resolveAlbumQualityBadge(listOf(atmos1, flac16_44)))
        assertEquals(AudioQualityBadge.HiResLossless, AlbumMetadataFormatter.resolveAlbumQualityBadge(listOf(atmos1, flac16_88)))
        assertEquals(
            "AAC 256kbps",
            AlbumMetadataFormatter.resolveQualityLabel(AlbumMetadataFormatter.resolveAlbumQualityBadge(listOf(atmos1, aac_48))),
        )
        assertEquals(
            "EAC-3 768kbps",
            AlbumMetadataFormatter.resolveQualityLabel(AlbumMetadataFormatter.resolveAlbumQualityBadge(listOf(atmos1, unknown))),
        )

        // Bit-depth independent sample-rate thresholds
        assertEquals(AudioQualityBadge.HiResLossless, AlbumMetadataFormatter.resolveAlbumQualityBadge(listOf(flac24_48, flac16_88)))
        assertEquals(AudioQualityBadge.Lossless, AlbumMetadataFormatter.resolveAlbumQualityBadge(listOf(flac16_44, flac24_48)))
        assertEquals("WAV 512kbps", AlbumMetadataFormatter.resolveQualityLabel(AlbumMetadataFormatter.resolveAlbumQualityBadge(listOf(wav32))))

        // Lossy-only album picks the highest-sample-rate track
        assertEquals(
            "AAC 256kbps",
            AlbumMetadataFormatter.resolveQualityLabel(AlbumMetadataFormatter.resolveAlbumQualityBadge(listOf(mp3_44, aac_48))),
        )
    }

    @Test
    fun `formatTrackNumber uses positive metadata track number or 1-based fallback`() {
        assertEquals("3", AlbumMetadataFormatter.formatTrackNumber(trackNumber = 3, fallbackZeroBasedIndex = 0))
        assertEquals("1", AlbumMetadataFormatter.formatTrackNumber(trackNumber = null, fallbackZeroBasedIndex = 0))
        assertEquals("5", AlbumMetadataFormatter.formatTrackNumber(trackNumber = 0, fallbackZeroBasedIndex = 4))
        assertEquals("2", AlbumMetadataFormatter.formatTrackNumber(trackNumber = -2, fallbackZeroBasedIndex = 1))
    }

    @Test
    fun `formatAlbumFooterSummary handles normal, short, zero duration, and empty album`() {
        assertEquals("", AlbumMetadataFormatter.formatAlbumFooterSummary(songCount = 0, totalDurationMs = 120_000L))
        assertEquals("10 Songs", AlbumMetadataFormatter.formatAlbumFooterSummary(songCount = 10, totalDurationMs = 0L))
        assertEquals("1 Song · About 1 min", AlbumMetadataFormatter.formatAlbumFooterSummary(songCount = 1, totalDurationMs = 35_000L))
        assertEquals("10 Songs · About 42 min", AlbumMetadataFormatter.formatAlbumFooterSummary(songCount = 10, totalDurationMs = 42L * 60_000L))
    }

    @Test
    fun `normalizeAlbumDescription trims blanks and collapses excessive blank lines`() {
        assertNull(AlbumMetadataFormatter.normalizeAlbumDescription(null))
        assertNull(AlbumMetadataFormatter.normalizeAlbumDescription("   \n\t  "))
        assertEquals(
            "不同于以往的蔡健雅，她在《失语者》这张专辑中有了不小的突破。\n\n音乐风格上，首次尝试了电子加流行的结合。",
            AlbumMetadataFormatter.normalizeAlbumDescription(
                "  不同于以往的蔡健雅，她在《失语者》这张专辑中有了不小的突破。\r\n\r\n\r\n音乐风格上，首次尝试了电子加流行的结合。  ",
            ),
        )
    }

    @Test
    fun `normalizeAlbumCopyright returns null for null or blank and preserves clean copyright lines`() {
        assertNull(AlbumMetadataFormatter.normalizeAlbumCopyright(null))
        assertNull(AlbumMetadataFormatter.normalizeAlbumCopyright(""))
        assertNull(AlbumMetadataFormatter.normalizeAlbumCopyright("   \t\r\n  "))
        assertNull(AlbumMetadataFormatter.normalizeAlbumCopyright("\u0000\uFEFF   "))

        assertEquals(
            "℗ 2023 Universal Music Taiwan Ltd.",
            AlbumMetadataFormatter.normalizeAlbumCopyright("  \uFEFF℗ 2023   Universal Music Taiwan Ltd.\u0000  "),
        )
        assertEquals(
            "℗ 2013 Daft Life Ltd.\n© 2013 Columbia Records",
            AlbumMetadataFormatter.normalizeAlbumCopyright("℗ 2013 Daft Life Ltd.\r\n\r\n  © 2013 Columbia Records  "),
        )
    }

    @Test
    fun `resolveAlbumCacheConfirmOutcome handles online, local folder, empty, downloaded, and unavailable paths without starring`() {
        assertEquals(
            AlbumCacheConfirmOutcome.START_DOWNLOAD,
            resolveAlbumCacheConfirmOutcome(
                isLocalFolder = false,
                allDownloaded = false,
                hasSongs = true,
                canDownload = true,
            ),
        )
        assertEquals(
            AlbumCacheConfirmOutcome.LOCAL_ALBUM_ALREADY_ON_DEVICE,
            resolveAlbumCacheConfirmOutcome(
                isLocalFolder = true,
                allDownloaded = false,
                hasSongs = true,
                canDownload = true,
            ),
        )
        assertEquals(
            AlbumCacheConfirmOutcome.LOCAL_ALBUM_ALREADY_ON_DEVICE,
            resolveAlbumCacheConfirmOutcome(
                isLocalFolder = true,
                allDownloaded = false,
                hasSongs = false,
                canDownload = false,
            ),
        )
        assertEquals(
            AlbumCacheConfirmOutcome.ALREADY_DOWNLOADED,
            resolveAlbumCacheConfirmOutcome(
                isLocalFolder = false,
                allDownloaded = true,
                hasSongs = true,
                canDownload = true,
            ),
        )
        assertEquals(
            AlbumCacheConfirmOutcome.EMPTY_ALBUM,
            resolveAlbumCacheConfirmOutcome(
                isLocalFolder = false,
                allDownloaded = false,
                hasSongs = false,
                canDownload = true,
            ),
        )
        assertEquals(
            AlbumCacheConfirmOutcome.DOWNLOAD_UNAVAILABLE,
            resolveAlbumCacheConfirmOutcome(
                isLocalFolder = false,
                allDownloaded = false,
                hasSongs = true,
                canDownload = false,
            ),
        )
    }

    @Test
    fun `resolveSongDownloadActionOutcome guards local folder songs and prevents misleading download toasts`() {
        assertEquals(
            SongDownloadActionOutcome.LOCAL_SONG_ALREADY_ON_DEVICE,
            resolveSongDownloadActionOutcome(
                isLocalFolder = true,
                isDownloaded = false,
                canDownload = true,
            ),
        )
        assertEquals(
            SongDownloadActionOutcome.LOCAL_SONG_ALREADY_ON_DEVICE,
            resolveSongDownloadActionOutcome(
                isLocalFolder = true,
                isDownloaded = true,
                canDownload = false,
            ),
        )
        assertEquals(
            SongDownloadActionOutcome.ALREADY_DOWNLOADED,
            resolveSongDownloadActionOutcome(
                isLocalFolder = false,
                isDownloaded = true,
                canDownload = true,
            ),
        )
        assertEquals(
            SongDownloadActionOutcome.START_DOWNLOAD,
            resolveSongDownloadActionOutcome(
                isLocalFolder = false,
                isDownloaded = false,
                canDownload = true,
            ),
        )
        assertEquals(
            SongDownloadActionOutcome.DOWNLOAD_UNAVAILABLE,
            resolveSongDownloadActionOutcome(
                isLocalFolder = false,
                isDownloaded = false,
                canDownload = false,
            ),
        )
    }

    @Test
    fun `resolveAudiophileMetadata extracts album fields with song fallback and omits blanks`() {
        val album = Album(
            id = "al-hifi",
            serverId = testServerId,
            title = "Kind of Blue",
            displayArtist = "Miles Davis",
            recordLabel = "Columbia",
            catalogNumber = "  ",
            releaseVersion = "2013 Remaster",
            originalReleaseDate = "1959-08-17",
            musicBrainzId = "",
        )
        val song = Song(
            id = "s-1",
            serverId = testServerId,
            title = "So What",
            displayArtist = "Miles Davis",
            catalogNumber = "CS 8163",
            musicBrainzId = "mbid-1234",
            dynamicRangeDr = 14,
            dynamicRangeSource = "TAG",
        )
        val meta = AlbumMetadataFormatter.resolveAudiophileMetadata(album, listOf(song))
        assertTrue(meta.hasAny)
        assertEquals("Columbia", meta.recordLabel)
        assertEquals("CS 8163", meta.catalogNumber)
        assertEquals("2013 Remaster", meta.releaseVersion)
        assertEquals("1959-08-17", meta.originalReleaseDate)
        assertEquals("mbid-1234", meta.musicBrainzId)
        assertEquals(14, meta.dynamicRangeDr)
        assertEquals("TAG", meta.dynamicRangeSource)

        val emptyMeta = AlbumMetadataFormatter.resolveAudiophileMetadata(
            album = Album(id = "al-empty", serverId = testServerId, title = "Empty", displayArtist = "Artist"),
            songs = emptyList(),
        )
        assertFalse(emptyMeta.hasAny)
        assertNull(emptyMeta.musicBrainzId)
        assertNull(emptyMeta.dynamicRangeDr)
    }

    @Test
    fun `resolveAlbumQualityBadges returns dual Dolby Atmos and Lossless or Hi-Res badges when both apply`() {
        val dualLossless1 = sampleSong(
            id = "tv1",
            suffix = "flac",
            samplingRateHz = 44_100,
            sourcePayloadJson = """{"audioTraits":["atmos","lossless"]}""",
        )
        val dualLossless2 = sampleSong(
            id = "tv2",
            suffix = "flac",
            samplingRateHz = 48_000,
            sourcePayloadJson = """{"audioTraits":["atmos","lossless"]}""",
        )
        assertEquals(
            listOf(AudioQualityBadge.DolbyAtmos, AudioQualityBadge.Lossless),
            AlbumMetadataFormatter.resolveAlbumQualityBadges(listOf(dualLossless1, dualLossless2)),
        )

        val dualHiRes = sampleSong(
            id = "tv-hr",
            suffix = "flac",
            isHiRes = true,
            sourcePayloadJson = """{"qualities":["atmos","hires","lossless"]}""",
        )
        assertEquals(
            listOf(AudioQualityBadge.DolbyAtmos, AudioQualityBadge.HiResLossless),
            AlbumMetadataFormatter.resolveAlbumQualityBadges(listOf(dualLossless1, dualHiRes)),
        )

        val atmosSuffixWithLosslessTrait = sampleSong(
            id = "atmos-ll",
            suffix = "eac3joc",
            sourcePayloadJson = """{"audioTraits":["atmos","lossless"]}""",
        )
        assertEquals(
            listOf(AudioQualityBadge.DolbyAtmos, AudioQualityBadge.Lossless),
            AlbumMetadataFormatter.resolveAlbumQualityBadges(listOf(atmosSuffixWithLosslessTrait)),
        )
    }

    @Test
    fun `resolveAlbumQualityBadges preserves single-badge behavior and never pairs Dolby Atmos with lossy`() {
        val atmosOnly = sampleSong(id = "a1", suffix = "eac3joc", samplingRateHz = 48_000, bitRateKbps = 768)
        val flacOnly = sampleSong(id = "f1", suffix = "flac", samplingRateHz = 44_100)
        val hiResOnly = sampleSong(id = "h1", suffix = "flac", samplingRateHz = 96_000)
        val mp3Only = sampleSong(id = "m1", suffix = "mp3", bitRateKbps = 320)
        val atmosPlusLossy = sampleSong(
            id = "al1",
            suffix = "aac",
            bitRateKbps = 256,
            sourcePayloadJson = """{"audioTraits":["atmos","lossy-stereo"]}""",
        )

        assertEquals(emptyList<AudioQualityBadge>(), AlbumMetadataFormatter.resolveAlbumQualityBadges(emptyList()))
        assertEquals(listOf(AudioQualityBadge.DolbyAtmos), AlbumMetadataFormatter.resolveAlbumQualityBadges(listOf(atmosOnly)))
        assertEquals(listOf(AudioQualityBadge.Lossless), AlbumMetadataFormatter.resolveAlbumQualityBadges(listOf(flacOnly)))
        assertEquals(listOf(AudioQualityBadge.HiResLossless), AlbumMetadataFormatter.resolveAlbumQualityBadges(listOf(hiResOnly)))
        assertEquals(
            listOf(AudioQualityBadge.Lossy(AudioFormat.MP3, bitRateKbps = 320)),
            AlbumMetadataFormatter.resolveAlbumQualityBadges(listOf(mp3Only)),
        )
        // Partial-Dolby album (without dual traits or album-level spatial metadata) stays single Lossless.
        assertEquals(
            listOf(AudioQualityBadge.Lossless),
            AlbumMetadataFormatter.resolveAlbumQualityBadges(listOf(atmosOnly, flacOnly)),
        )
        // Spatial + lossy stereo only shows Dolby Atmos (never pairs Atmos with AAC 256kbps).
        assertEquals(
            listOf(AudioQualityBadge.DolbyAtmos),
            AlbumMetadataFormatter.resolveAlbumQualityBadges(listOf(atmosPlusLossy)),
        )

        // Album-level audioTraits supports dual badges even before tracks load or with probed primary badge.
        val albumWithTraits = Album(
            id = "alb-1989",
            serverId = testServerId,
            title = "1989 (Taylor's Version)",
            displayArtist = "Taylor Swift",
            sourcePayloadJson = """{"audioTraits":["atmos","lossless"]}""",
        )
        assertEquals(
            listOf(AudioQualityBadge.DolbyAtmos, AudioQualityBadge.Lossless),
            AlbumMetadataFormatter.resolveAlbumQualityBadges(songs = emptyList(), album = albumWithTraits),
        )
        assertEquals(
            listOf(AudioQualityBadge.DolbyAtmos, AudioQualityBadge.HiResLossless),
            AlbumMetadataFormatter.resolveAlbumQualityBadges(
                songs = listOf(flacOnly),
                primaryResolvedBadge = AudioQualityBadge.HiResLossless,
                album = albumWithTraits,
            ),
        )
    }

    @Test
    fun `resolveAlbumHeaderMaxGenres caps to 1 under dual quality badges and preserves 2 otherwise`() {
        assertEquals(AlbumMetadataFormatter.MAX_DISPLAY_GENRES, AlbumMetadataFormatter.resolveAlbumHeaderMaxGenres(0))
        assertEquals(AlbumMetadataFormatter.MAX_DISPLAY_GENRES, AlbumMetadataFormatter.resolveAlbumHeaderMaxGenres(1))
        assertEquals(1, AlbumMetadataFormatter.resolveAlbumHeaderMaxGenres(2))
        assertEquals(1, AlbumMetadataFormatter.resolveAlbumHeaderMaxGenres(3))

        val genres = listOf("Pop", "Synthpop", "Electronic")
        assertEquals(
            "Pop / Synthpop",
            AlbumMetadataFormatter.formatDisplayGenres(
                albumGenres = genres,
                maxGenres = AlbumMetadataFormatter.resolveAlbumHeaderMaxGenres(qualityBadgeCount = 1),
            ),
        )
        assertEquals(
            "Pop",
            AlbumMetadataFormatter.formatDisplayGenres(
                albumGenres = genres,
                maxGenres = AlbumMetadataFormatter.resolveAlbumHeaderMaxGenres(qualityBadgeCount = 2),
            ),
        )
    }

    @Test
    fun `normalizeAlbumDescription decodes HTML entities converts paragraphs and strips tags safely`() {
        val raw = """
            <p>First &amp; &quot;best&quot; album &#39;ever&#39; &mdash; A &lt; B &gt; C.</p>
            <p>Line 1<br/>Line 2<br>Line 3 &nbsp; with <b>bold</b> and <a href="https://example.com">link</a>.</p>
            <script>alert('xss')</script><style>.x{color:red}</style><!-- hidden -->
            Plain math 1 < 2 and heart <3 and hex &#x00A9; &#169; and non-double &amp;lt;tag&amp;gt;.
        """.trimIndent()
        val normalized = AlbumMetadataFormatter.normalizeAlbumDescription(raw)
        assertEquals(
            "First & \"best\" album 'ever' \u2014 A < B > C.\n\n" +
                "Line 1\nLine 2\nLine 3 with bold and link.\n\n" +
                "Plain math 1 < 2 and heart <3 and hex \u00A9 \u00A9 and non-double &lt;tag&gt;.",
            normalized,
        )
        assertNull(AlbumMetadataFormatter.normalizeAlbumDescription("<p><br/>&nbsp;<!-- empty --></p>"))
    }

    @Test
    fun `resolveAlbumExplicit strictly enforces tri-state rule without leaking clean override`() {
        val cleanSong = sampleSong(id = "s-clean", suffix = "flac")
        val explicitSong = cleanSong.copy(id = "s-exp", isExplicit = true)

        val explicitAlbum = Album(id = "a1", serverId = testServerId, title = "A", displayArtist = "X", isExplicit = true)
        val cleanAlbum = explicitAlbum.copy(id = "a2", isExplicit = false)
        val unknownAlbum = explicitAlbum.copy(id = "a3", isExplicit = null)

        assertTrue(AlbumMetadataFormatter.resolveAlbumExplicit(explicitAlbum, listOf(cleanSong)))
        assertFalse(
            "Explicitly clean album (isExplicit == false) must NOT infer explicit from tracks",
            AlbumMetadataFormatter.resolveAlbumExplicit(cleanAlbum, listOf(explicitSong)),
        )
        assertTrue(AlbumMetadataFormatter.resolveAlbumExplicit(unknownAlbum, listOf(cleanSong, explicitSong)))
        assertFalse(AlbumMetadataFormatter.resolveAlbumExplicit(unknownAlbum, listOf(cleanSong)))
    }

    @Test
    fun `formatPagedAlbumFooterSummary distinguishes loaded of total vs loaded plus vs complete`() {
        assertEquals(
            "",
            AlbumMetadataFormatter.formatPagedAlbumFooterSummary(0, 120, hasMoreSongs = true, totalDurationMs = 0L),
        )
        assertEquals(
            "Loaded 50 / 120 tracks",
            AlbumMetadataFormatter.formatPagedAlbumFooterSummary(50, 120, hasMoreSongs = true, totalDurationMs = 900_000L),
        )
        assertEquals(
            "Loaded 50+ tracks",
            AlbumMetadataFormatter.formatPagedAlbumFooterSummary(50, 0, hasMoreSongs = true, totalDurationMs = 900_000L),
        )
        assertEquals(
            "Loaded 50+ tracks",
            AlbumMetadataFormatter.formatPagedAlbumFooterSummary(50, 50, hasMoreSongs = true, totalDurationMs = 900_000L),
        )
        assertEquals(
            "10 Songs · About 42 min",
            AlbumMetadataFormatter.formatPagedAlbumFooterSummary(10, 10, hasMoreSongs = false, totalDurationMs = 42L * 60_000L),
        )
    }

    @Test
    fun `precision release date preserves year, year-month, and full date without fabricating parts`() {
        val full = Album(id = "a1", serverId = testServerId, title = "A", displayArtist = "X", year = 1959, originalReleaseDate = "1959-08-17")
        val ym = Album(id = "a2", serverId = testServerId, title = "A", displayArtist = "X", year = 2023, originalReleaseDate = "2023-10")
        val yearOnly = Album(id = "a3", serverId = testServerId, title = "A", displayArtist = "X", year = 2023)
        val none = Album(id = "a4", serverId = testServerId, title = "A", displayArtist = "X")

        assertEquals("1959-08-17", AlbumDetailMetadataHelper.formatPrecisionReleaseDate(full))
        assertEquals("2023-10", AlbumDetailMetadataHelper.formatPrecisionReleaseDate(ym))
        assertEquals("2023", AlbumDetailMetadataHelper.formatPrecisionReleaseDate(yearOnly))
        assertNull(AlbumDetailMetadataHelper.formatPrecisionReleaseDate(none))
    }

    @Test
    fun `deduplicateRecordLabelAgainstCopyright omits verbatim duplicates and preserves distinct labels`() {
        assertNull(
            AlbumMetadataFormatter.deduplicateRecordLabelAgainstCopyright(
                recordLabel = "Universal Music Taiwan Ltd.",
                copyright = "℗ 2023 Universal Music Taiwan Ltd.",
            ),
        )
        assertNull(
            AlbumMetadataFormatter.deduplicateRecordLabelAgainstCopyright(
                recordLabel = "republic   records",
                copyright = "℗ 2023 Taylor Swift\n© 2023 Republic Records",
            ),
        )
        assertEquals(
            "Blue Note Records",
            AlbumMetadataFormatter.deduplicateRecordLabelAgainstCopyright(
                recordLabel = "Blue Note Records",
                copyright = "℗ 1965 EMI Music",
            ),
        )
        assertEquals(
            "Columbia",
            AlbumMetadataFormatter.deduplicateRecordLabelAgainstCopyright("Columbia", null),
        )

        val dedupedAlbum = Album(
            id = "a-dedup",
            serverId = testServerId,
            title = "Album",
            displayArtist = "Artist",
            copyright = "℗ 2023 Columbia Records",
            recordLabel = "Columbia Records",
            genres = persistentListOf("Pop"),
        )
        val details = AlbumDetailMetadataHelper.resolveAlbumReleaseDetails(dedupedAlbum, emptyList())
        assertNull(details.recordLabel)
        assertFalse("Single genre + deduped label should not spawn empty Release Details", details.hasAny)

        val richAlbum = dedupedAlbum.copy(
            genres = persistentListOf("Pop", "Synthpop", "Electronic"),
            isCompilation = true,
            releaseTypes = persistentListOf("Album", "Remaster"),
            catalogNumber = "CAT-01",
        )
        val richDetails = AlbumDetailMetadataHelper.resolveAlbumReleaseDetails(richAlbum, emptyList())
        assertTrue(richDetails.hasAny)
        assertEquals(listOf("Pop", "Synthpop", "Electronic"), richDetails.genres)
        assertEquals(listOf("Album", "Remaster"), richDetails.releaseTypes)
        assertTrue(richDetails.isCompilation)
    }

    private fun sampleSong(
        id: String,
        suffix: String?,
        contentType: String? = null,
        bitRateKbps: Int? = null,
        bitDepth: Int? = null,
        samplingRateHz: Int? = null,
        isHiRes: Boolean = false,
        sourcePayloadJson: String? = null,
    ): Song = Song(
        id = id,
        serverId = testServerId,
        title = "Track $id",
        displayArtist = "蔡健雅",
        genres = persistentListOf(),
        suffix = suffix,
        contentType = contentType,
        bitRateKbps = bitRateKbps,
        bitDepth = bitDepth,
        samplingRateHz = samplingRateHz,
        isHiRes = isHiRes,
        sourcePayloadJson = sourcePayloadJson,
    )
}
