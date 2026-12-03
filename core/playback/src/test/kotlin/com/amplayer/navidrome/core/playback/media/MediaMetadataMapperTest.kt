package com.amplayer.navidrome.core.playback.media

import androidx.media3.common.util.UnstableApi
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.TranscodeProfile
import com.amplayer.navidrome.core.subsonic.CoverArtUrlProvider
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.io.RandomAccessFile
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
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
