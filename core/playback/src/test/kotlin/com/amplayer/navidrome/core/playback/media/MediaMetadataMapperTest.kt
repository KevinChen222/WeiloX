package com.amplayer.navidrome.core.playback.media

import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.TranscodeProfile
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.subsonic.CoverArtUrlProvider
import com.amplayer.navidrome.core.subsonic.CoverArtworkCache
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.io.RandomAccessFile
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@UnstableApi
class MediaMetadataMapperTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `readBoundedBytes stops immediately at maxBytes + 1 without draining unbounded stream`() {
        val cap = 1_024
        val infinite = CountingPatternStream(totalLength = 100 * 1024 * 1024L)
        assertNull(MediaMetadataMapper.readBoundedBytes(infinite, maxBytes = cap))
        assertEquals(
            "Must abort at cap + 1 without draining oversized stream",
            (cap + 1).toLong(),
            infinite.bytesRead,
        )

        val exactPayload = ByteArray(cap) { (it and 0xFF).toByte() }
        val exactStream = CountingPatternStream(bytes = exactPayload)
        assertArrayEquals(exactPayload, MediaMetadataMapper.readBoundedBytes(exactStream, maxBytes = cap))
        assertEquals(cap.toLong(), exactStream.bytesRead)

        assertNull(MediaMetadataMapper.readBoundedBytes(ByteArrayInputStream(ByteArray(0)), maxBytes = cap))
        assertNull(MediaMetadataMapper.readBoundedBytes(ByteArrayInputStream(byteArrayOf(1)), maxBytes = 0))
    }

    @Test
    fun `readBoundedFileBytes enforces file length cap and handles missing or empty files`() {
        val cap = 512
        val okBytes = ByteArray(cap) { 0x2A }
        val okFile = tempFolder.newFile("ok.jpg").apply { writeBytes(okBytes) }
        assertArrayEquals(okBytes, MediaMetadataMapper.readBoundedFileBytes(okFile, maxBytes = cap))

        val tooBig = tempFolder.newFile("oversized.jpg").apply { writeBytes(ByteArray(cap + 1) { 0x3B }) }
        assertNull(MediaMetadataMapper.readBoundedFileBytes(tooBig, maxBytes = cap))

        val empty = tempFolder.newFile("empty.jpg")
        assertNull(MediaMetadataMapper.readBoundedFileBytes(empty, maxBytes = cap))
        assertNull(MediaMetadataMapper.readBoundedFileBytes(tempFolder.root.resolve("missing.jpg"), maxBytes = cap))
    }

    @Test
    fun `fetchBoundedArtworkBytes returns null gracefully on oversized local cover file and decode errors`() = runTest {
        val mapper = MediaMetadataMapper(
            okHttpClient = OkHttpClient(),
            coverArtUrlProvider = UnusedCoverArtUrlProvider,
            coverArtworkCache = CoverArtworkCache.inMemory(),
            context = null,
        )
        val localServerId = ServerId("${ServerId.LOCAL_PREFIX}music")

        val sparseOversized = tempFolder.newFile("huge_cover.png")
        RandomAccessFile(sparseOversized, "rw").use { raf ->
            raf.setLength(MediaMetadataMapper.MAX_LOCAL_ARTWORK_BYTES.toLong() + 1L)
        }
        val oversizedSong = Song(
            id = "local-1",
            serverId = localServerId,
            title = "Track",
            displayArtist = "Artist",
            coverArtId = "${MediaMetadataMapper.LOCAL_IMAGE_ART_PREFIX}${sparseOversized.toURI()}",
        )
        assertEquals(null to null, mapper.fetchBoundedArtworkBytes(oversizedSong))

        // Small corrupt/unmocked image must also fall back cleanly without interrupting playback
        val smallInvalid = tempFolder.newFile("small_cover.jpg").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
        val invalidSong = oversizedSong.copy(
            id = "local-2",
            coverArtId = "${MediaMetadataMapper.LOCAL_IMAGE_ART_PREFIX}${smallInvalid.toURI()}",
        )
        assertEquals(null to null, mapper.fetchBoundedArtworkBytes(invalidSong))
    }

    @Test
    fun `colorOs lyricInfo key and revision discriminator break Media3 MediaMetadata equality without changing visible fields`() {
        assertEquals("lyricInfo", MediaMetadataMapper.EXTRA_COLOROS_LYRIC_INFO)

        val rev1 = MediaMetadata.Builder()
            .setTitle("Thriller")
            .setDisplayTitle("Thriller")
            .setSubtitle("Michael Jackson")
            .setArtist("Michael Jackson")
            .setAlbumTitle("Thriller")
            .setTotalDiscCount(10_001)
            .build()
        val rev2 = rev1.buildUpon()
            .setTotalDiscCount(10_002)
            .build()

        assertNotEquals(
            "Distinct lyricInfoRevision values must produce distinct MediaMetadata hashCodes & totalDiscCount",
            rev1.totalDiscCount,
            rev2.totalDiscCount,
        )
        assertNotEquals(rev1.hashCode(), rev2.hashCode())
        assertEquals(rev1.title, rev2.title)
        assertEquals(rev1.artist, rev2.artist)
        assertEquals(rev1.albumTitle, rev2.albumTitle)
    }

    @Test
    fun `artistOverride replaces artist and subtitle while preserving title album and lyricInfo revision`() {
        val song = Song(
            id = "s-1",
            serverId = ServerId("srv-1"),
            title = "P.Y.T. (Pretty Young Thing)",
            displayArtist = "Michael Jackson",
            displayAlbumArtist = "MJ Album Artist",
            albumTitle = "Thriller",
        )
        assertEquals(
            "Michael Jackson",
            MediaMetadataMapper.resolveEffectiveArtist(song, artistOverride = null),
        )
        assertEquals(
            "MJ Album Artist",
            MediaMetadataMapper.resolveEffectiveAlbumArtist(song, artistOverride = null),
        )
        assertEquals(
            "Michael Jackson",
            MediaMetadataMapper.resolveEffectiveArtist(song, artistOverride = "   "),
        )
        assertEquals(
            "MJ Album Artist",
            MediaMetadataMapper.resolveEffectiveAlbumArtist(song, artistOverride = "   "),
        )
        assertEquals(
            "Where did you come from lady",
            MediaMetadataMapper.resolveEffectiveArtist(song, artistOverride = "  Where did you come from lady  "),
        )
        assertEquals(
            "Where did you come from lady",
            MediaMetadataMapper.resolveEffectiveAlbumArtist(song, artistOverride = "  Where did you come from lady  "),
        )

        val base = MediaMetadata.Builder()
            .setTitle(song.title)
            .setArtist(MediaMetadataMapper.resolveEffectiveArtist(song, null))
            .setSubtitle(MediaMetadataMapper.resolveEffectiveArtist(song, null))
            .setAlbumArtist(MediaMetadataMapper.resolveEffectiveAlbumArtist(song, null))
            .setAlbumTitle(song.albumTitle)
            .setTotalDiscCount(10_001)
            .build()
        val overridden = base.buildUpon()
            .setArtist(MediaMetadataMapper.resolveEffectiveArtist(song, "Where did you come from lady"))
            .setSubtitle(MediaMetadataMapper.resolveEffectiveArtist(song, "Where did you come from lady"))
            .setAlbumArtist(MediaMetadataMapper.resolveEffectiveAlbumArtist(song, "Where did you come from lady"))
            .build()

        assertEquals(base.title, overridden.title)
        assertEquals(base.albumTitle, overridden.albumTitle)
        assertEquals(base.totalDiscCount, overridden.totalDiscCount)
        assertEquals("Where did you come from lady", overridden.artist)
        assertEquals("Where did you come from lady", overridden.subtitle)
        assertEquals("Where did you come from lady", overridden.albumArtist)
        assertNotEquals(base.hashCode(), overridden.hashCode())
    }

    @Test
    fun `buildStreamRequest uses streaming quality ceiling including HI_RES for plugins without capping via transcodeProfile`() {
        var preparedSong: Song? = null
        val mapper = MediaMetadataMapper(
            okHttpClient = OkHttpClient(),
            coverArtUrlProvider = UnusedCoverArtUrlProvider,
            coverArtworkCache = CoverArtworkCache.inMemory(),
            context = null,
            onPluginSongPrepared = { preparedSong = it },
        )
        val pluginSong = Song(
            id = "trk-hires",
            serverId = ServerId.forPlugin("demo"),
            title = "Hi-Res Track",
            displayArtist = "Artist",
            durationMs = 240_000L,
        )

        val hiResReq = mapper.buildStreamRequest(
            song = pluginSong,
            transcodeProfile = TranscodeProfile.DataSaver,
            qualityTier = AudioQualityTier.HI_RES,
        )
        assertEquals(pluginSong, preparedSong)
        assertEquals(AudioQualityTier.HI_RES, hiResReq.qualityTier)
        assertEquals(AudioQualityTier.HI_RES, hiResReq.effectiveQualityTier)
        assertEquals(
            "Plugin requests normalize transcodeProfile to WiFiDefault so Wi-Fi/Cellular switches hit SimpleCache",
            TranscodeProfile.WiFiDefault,
            hiResReq.transcodeProfile,
        )
        assertEquals("audio:plugin:demo:trk-hires:raw:0:hires", hiResReq.cacheKey)

        val defaultPluginReq = mapper.buildStreamRequest(
            song = pluginSong,
            transcodeProfile = TranscodeProfile.DataSaver,
            qualityTier = null,
        )
        assertEquals(AudioQualityTier.HI_RES, defaultPluginReq.qualityTier)

        val standardReq = mapper.buildStreamRequest(
            song = pluginSong,
            transcodeProfile = TranscodeProfile.WiFiDefault,
            qualityTier = AudioQualityTier.STANDARD,
        )
        assertEquals(AudioQualityTier.STANDARD, standardReq.qualityTier)

        val subsonicSong = pluginSong.copy(serverId = ServerId("nas-1"))
        val subsonicReq = mapper.buildStreamRequest(
            song = subsonicSong,
            transcodeProfile = TranscodeProfile.DataSaver,
            qualityTier = null,
        )
        assertNull(subsonicReq.qualityTier)
    }

    private object UnusedCoverArtUrlProvider : CoverArtUrlProvider {
        override suspend fun buildCoverArtUrl(serverId: ServerId, coverArtId: String, sizePx: Int?): String? = null
        override suspend fun buildStreamUrl(
            serverId: ServerId,
            songId: String,
            transcodeProfile: TranscodeProfile,
            timeOffsetSec: Int?,
            estimateContentLength: Boolean,
        ): String? = null
    }

    private class CountingPatternStream(
        private val bytes: ByteArray? = null,
        private val totalLength: Long = bytes?.size?.toLong() ?: 0L,
    ) : InputStream() {
        var bytesRead: Long = 0L
            private set

        override fun read(): Int {
            if (bytesRead >= totalLength) return -1
            val value = bytes?.get(bytesRead.toInt())?.toInt()?.and(0xFF) ?: 0x55
            bytesRead++
            return value
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (bytesRead >= totalLength) return -1
            val remaining = totalLength - bytesRead
            val count = minOf(len.toLong(), remaining).toInt()
            if (bytes != null) {
                bytes.copyInto(b, off, bytesRead.toInt(), bytesRead.toInt() + count)
            } else {
                b.fill(0x55, off, off + count)
            }
            bytesRead += count.toLong()
            return count
        }
    }
}
