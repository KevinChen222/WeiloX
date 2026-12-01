package com.amplayer.navidrome.local

import java.io.ByteArrayInputStream
import java.io.RandomAccessFile
import java.nio.charset.Charset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LocalLegacyTagReaderTest {
    @get:Rule val temp = TemporaryFolder()

    @Test
    fun `reads v2 text and v1 gaps from an asset slice without reading large art or audio`() {
        val file = temp.newFile()
        val charset = Charset.forName("GB18030")
        val artSize = 5 * 1024 * 1024
        val title = frame("TIT2", byteArrayOf(0) + "周杰伦".toByteArray(charset))
        val composer = frame("TCOM", byteArrayOf(0) + "方文山".toByteArray(charset))
        val bytesBeforeAudio = tagHeader(3, title.size + 10 + artSize + composer.size) + title +
            frameHeader("APIC", artSize)
        val assetOffset = 42L
        RandomAccessFile(file, "rw").use { raf ->
            raf.seek(assetOffset)
            raf.write(bytesBeforeAudio)
            raf.seek(raf.filePointer + artSize)
            raf.write(composer)
            raf.seek(raf.filePointer + 50 * 1024 * 1024)
            raf.write(v1("过时标题", "华语歌手", charset))
            val assetLength = raf.filePointer - assetOffset
            raf.write(v1("外部标签", "错误歌手", charset))

            val channel = raf.channel
            channel.position(3L)
            var readBytes = 0
            val counting = object : java.nio.channels.SeekableByteChannel by channel {
                override fun read(dst: java.nio.ByteBuffer): Int {
                    val n = channel.read(dst)
                    if (n > 0) readBytes += n
                    return n
                }
            }
            val tags = checkNotNull(LocalLegacyTagReader.read(counting, "GB18030", assetOffset, assetLength))
            assertEquals("周杰伦", tags.title)
            assertEquals("方文山", tags.composer)
            assertEquals("华语歌手", tags.artist)
            assertEquals(1999, tags.year)
            assertEquals(7, tags.trackNumber)
            assertEquals("Rock", tags.genre)
            assertEquals(3L, channel.position())
            assertTrue("Read $readBytes bytes", readBytes < 512)
        }
    }

    @Test
    fun `file and pipe inputs read only tags they can reach`() {
        val charset = Charset.forName("Shift_JIS")
        val artist = "中島みゆき"
        val footer = v1("夜", artist, charset)
        val file = temp.newFile().apply { writeBytes(ByteArray(1024) + footer) }
        assertEquals(artist, LocalLegacyTagReader.read(file)?.artist)
        assertNull(file.inputStream().use { LocalLegacyTagReader.read(it) })

        val frame = frame("TPE1", byteArrayOf(0) + artist.toByteArray(charset))
        val pipe = (tagHeader(3, frame.size) + frame + ByteArray(1024) + footer).inputStream()
        assertEquals(artist, LocalLegacyTagReader.read(pipe)?.artist)
        assertEquals(1024 + footer.size, pipe.available())
    }

    @Test
    fun `pipe does not traverse oversized art and malformed leading tag preserves seekable footer`() {
        val title = frame("TIT2", byteArrayOf(3) + "title".toByteArray())
        val hugeArt = frameHeader("APIC", 32 * 1024 * 1024)
        val prefix = tagHeader(3, title.size + hugeArt.size + 32 * 1024 * 1024) + title + hugeArt
        val pipe = object : ByteArrayInputStream(prefix) {
            override fun skip(n: Long): Long = error("Oversized frame must never be skipped on a pipe")
        }
        assertEquals("title", LocalLegacyTagReader.read(pipe)?.title)

        val file = temp.newFile().apply {
            writeBytes(prefix + v1("fallback", "artist", Charsets.ISO_8859_1))
        }
        assertEquals("fallback", LocalLegacyTagReader.read(file)?.title)
    }

    @Test
    fun `manual legacy charset never overrides declared Unicode frames and recognizes TXXX`() {
        val cp1251 = Charset.forName("windows-1251")
        val title = frame("TIT2", byteArrayOf(1) + "夜に駆ける".toByteArray(Charsets.UTF_16))
        val artist = frame("TPE1", byteArrayOf(0) + "Город дорог".toByteArray(cp1251))
        val txxx = frame("TXXX", byteArrayOf(0) + "ALBUM_ARTIST\u0000Анна".toByteArray(cp1251))
        val albumArtist = frame("TPE2", byteArrayOf(3) + "正しいアルバムアーティスト".toByteArray())
        val body = title + artist + txxx
        val tags = checkNotNull(LocalLegacyTagReader.read(
            (tagHeader(3, body.size) + body).inputStream(), "windows-1251",
        ))
        assertEquals("夜に駆ける", tags.title)
        assertEquals("Город дорог", tags.artist)
        assertEquals("Анна", tags.albumArtist)
        val withStandardFrame = body + albumArtist
        assertEquals("正しいアルバムアーティスト", LocalLegacyTagReader.read(
            (tagHeader(3, withStandardFrame.size) + withStandardFrame).inputStream(), "windows-1251",
        )?.albumArtist)
    }

    @Test
    fun `a frame mislabeled UTF-8 can use the selected legacy encoding`() {
        val bytes = "中文歌曲".toByteArray(Charset.forName("GB18030"))
        val body = frame("TIT2", byteArrayOf(3) + bytes)
        val stream = (tagHeader(3, body.size) + body).inputStream()
        assertEquals("中文歌曲", LocalLegacyTagReader.read(stream, "GB18030")?.title)
    }

    private fun frame(id: String, payload: ByteArray): ByteArray = frameHeader(id, payload.size) + payload

    private fun frameHeader(id: String, size: Int): ByteArray = id.toByteArray(Charsets.US_ASCII) +
        ByteArray(4) { (size ushr ((3 - it) * 8)).toByte() } + byteArrayOf(0, 0)

    private fun tagHeader(version: Int, size: Int): ByteArray = "ID3".toByteArray() +
        byteArrayOf(version.toByte(), 0, 0) + ByteArray(4) { ((size ushr ((3 - it) * 7)) and 127).toByte() }

    private fun v1(title: String, artist: String, charset: Charset): ByteArray = ByteArray(128).apply {
        "TAG".toByteArray().copyInto(this)
        title.toByteArray(charset).copyInto(this, 3)
        artist.toByteArray(charset).copyInto(this, 33)
        "1999".toByteArray().copyInto(this, 93)
        this[126] = 7
        this[127] = 17
    }
}
