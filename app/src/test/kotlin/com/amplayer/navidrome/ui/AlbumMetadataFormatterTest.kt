package com.amplayer.navidrome.ui

import com.amplayer.navidrome.core.model.AudioQualityBadge
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import kotlinx.collections.immutable.persistentListOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
            "国语流行 / 电子 · 2015年",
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
            "2015年",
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
    fun `resolveAlbumQualityBadge and label prioritize Hi-Res then Lossless then known lossy`() {
        val mp3Song = sampleSong(id = "s1", suffix = "mp3", bitRateKbps = 320)
        val flacSong = sampleSong(id = "s2", suffix = "flac", bitDepth = 16, samplingRateHz = 44_100)
        val hiResSong = sampleSong(id = "s3", suffix = "flac", bitDepth = 24, samplingRateHz = 96_000)
        val unknownSong = sampleSong(id = "s4", suffix = null, bitRateKbps = null)

        assertNull(AlbumMetadataFormatter.resolveAlbumQualityBadge(emptyList()))
        assertNull(AlbumMetadataFormatter.resolveAlbumQualityBadge(listOf(unknownSong)))

        val hiResBadge = AlbumMetadataFormatter.resolveAlbumQualityBadge(listOf(mp3Song, flacSong, hiResSong))
        assertEquals(AudioQualityBadge.HiResLossless, hiResBadge)
        assertEquals("高解析度无损", AlbumMetadataFormatter.resolveQualityLabel(hiResBadge))

        val losslessBadge = AlbumMetadataFormatter.resolveAlbumQualityBadge(listOf(mp3Song, flacSong))
        assertEquals(AudioQualityBadge.Lossless, losslessBadge)
        assertEquals("无损", AlbumMetadataFormatter.resolveQualityLabel(losslessBadge))

        val lossyBadge = AlbumMetadataFormatter.resolveAlbumQualityBadge(listOf(unknownSong, mp3Song))
        assertEquals("MP3 320k", AlbumMetadataFormatter.resolveQualityLabel(lossyBadge))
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
        assertEquals("10 首歌曲", AlbumMetadataFormatter.formatAlbumFooterSummary(songCount = 10, totalDurationMs = 0L))
        assertEquals("1 首歌曲 · 约 1 分钟", AlbumMetadataFormatter.formatAlbumFooterSummary(songCount = 1, totalDurationMs = 35_000L))
        assertEquals("10 首歌曲 · 约 42 分钟", AlbumMetadataFormatter.formatAlbumFooterSummary(songCount = 10, totalDurationMs = 42L * 60_000L))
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

    private fun sampleSong(
        id: String,
        suffix: String?,
        bitRateKbps: Int? = null,
        bitDepth: Int? = null,
        samplingRateHz: Int? = null,
    ): Song = Song(
        id = id,
        serverId = testServerId,
        title = "Track $id",
        displayArtist = "蔡健雅",
        genres = persistentListOf(),
        suffix = suffix,
        bitRateKbps = bitRateKbps,
        bitDepth = bitDepth,
        samplingRateHz = samplingRateHz,
    )
}
