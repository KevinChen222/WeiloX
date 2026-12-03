package com.amplayer.navidrome.core.designsystem.cover

import java.io.ByteArrayInputStream
import java.io.InputStream
import java.io.RandomAccessFile
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SubsonicCoverFetcherBoundsTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `readBoundedBytes stops at cap + 1 on oversized streams and returns exact-size payloads`() {
        val cap = 2_048
        val hugeStream = CountingStream(totalLength = 64L * 1024 * 1024)
        assertNull(SubsonicCoverFetcher.readBoundedBytes(hugeStream, maxBytes = cap))
        assertEquals((cap + 1).toLong(), hugeStream.bytesRead)

        val exact = ByteArray(cap) { (it * 7 and 0xFF).toByte() }
        val exactStream = CountingStream(bytes = exact)
        assertArrayEquals(exact, SubsonicCoverFetcher.readBoundedBytes(exactStream, maxBytes = cap))
        assertEquals(cap.toLong(), exactStream.bytesRead)

        assertNull(SubsonicCoverFetcher.readBoundedBytes(ByteArrayInputStream(ByteArray(0)), maxBytes = cap))
    }

    @Test
    fun `readBoundedFileBytes rejects files over 16 MiB cap without reading`() {
        assertEquals(16 * 1024 * 1024, SubsonicCoverFetcher.MAX_LOCAL_ARTWORK_BYTES)
        val sparse = tempFolder.newFile("giant_cover.png")
        RandomAccessFile(sparse, "rw").use { raf ->
            raf.setLength(SubsonicCoverFetcher.MAX_LOCAL_ARTWORK_BYTES.toLong() + 1L)
        }
        assertNull(SubsonicCoverFetcher.readBoundedFileBytes(sparse))

        val valid = tempFolder.newFile("small_cover.jpg").apply { writeBytes(byteArrayOf(1, 2, 3, 4, 5)) }
        assertArrayEquals(byteArrayOf(1, 2, 3, 4, 5), SubsonicCoverFetcher.readBoundedFileBytes(valid, maxBytes = 5))
        assertNull(SubsonicCoverFetcher.readBoundedFileBytes(valid, maxBytes = 4))
    }

    private class CountingStream(
        private val bytes: ByteArray? = null,
        private val totalLength: Long = bytes?.size?.toLong() ?: 0L,
    ) : InputStream() {
        var bytesRead: Long = 0L
            private set

        override fun read(): Int {
            if (bytesRead >= totalLength) return -1
            val v = bytes?.get(bytesRead.toInt())?.toInt()?.and(0xFF) ?: 0x42
            bytesRead++
            return v
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (bytesRead >= totalLength) return -1
            val count = minOf(len.toLong(), totalLength - bytesRead).toInt()
            if (bytes != null) {
                bytes.copyInto(b, off, bytesRead.toInt(), bytesRead.toInt() + count)
            } else {
                b.fill(0x42, off, off + count)
            }
            bytesRead += count.toLong()
            return count
        }
    }
}
