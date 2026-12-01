package com.amplayer.navidrome.local

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.Charset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class LocalTextDecoderTest {
    @Test
    fun `auto detects common legacy encodings for cue sheet contents`() {
        for ((encoding, title) in listOf(
            "GB18030" to "简体中文歌曲",
            "Big5" to "繁體中文歌曲",
            "Shift_JIS" to "君の知らない物語",
            "windows-1251" to "Город дорог",
        )) {
            val cue = "TITLE \"$title\"\r\nFILE \"$title.wav\" WAVE\r\n"
            val bytes = cue.toByteArray(Charset.forName(encoding))
            assertEquals(encoding, cue, LocalTextDecoder.decodeCue(bytes))
            assertEquals(cue, LocalTextDecoder.decodeCue(bytes, encoding))
        }
    }

    @Test
    fun `BOM and explicit charset are respected and invalid charset falls back to auto`() {
        val title = "夜に駆ける"
        val utf16 = byteArrayOf(0xff.toByte(), 0xfe.toByte()) + title.toByteArray(Charsets.UTF_16LE)
        assertEquals(title, LocalTextDecoder.decodeCue(utf16, "GB18030"))
        assertEquals(title, LocalTextDecoder.decodeCue(title.toByteArray(), "not-a-charset"))
        val ambiguous = byteArrayOf(0xc2.toByte(), 0xa9.toByte())
        assertEquals("©", LocalTextDecoder.decodeCue(ambiguous))
        assertEquals("Â©", LocalTextDecoder.decodeCue(ambiguous, "ISO-8859-1"))
    }

    @Test
    fun `WAV INFO title detects kana from GBK and Shift JIS bytes`() {
        val title = "テノヒラ"
        for (encoding in listOf("GBK", "Shift_JIS")) {
            val payload = title.toByteArray(Charset.forName(encoding)) + byteArrayOf(0)
            val wave = "WAVE".toByteArray() + riffChunk("LIST", "INFO".toByteArray() + riffChunk("INAM", payload))
            assertEquals(encoding, title, WavRiffTagReader.read(riffChunk("RIFF", wave))?.title)
        }
    }

    private fun riffChunk(id: String, payload: ByteArray): ByteArray =
        id.toByteArray(Charsets.US_ASCII) +
            ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(payload.size).array() +
            payload + ByteArray(payload.size % 2)

    @Test
    fun `m3u8 and forced m3u use UTF8 and normal m3u follows tag encoding`() {
        val text = "#EXTM3U\n周杰伦.mp3\n"
        val legacy = text.toByteArray(Charset.forName("GB18030"))
        val utf8 = byteArrayOf(0xef.toByte(), 0xbb.toByte(), 0xbf.toByte()) + text.toByteArray()
        assertEquals(text, LocalTextDecoder.decodePlaylist(legacy, "list.M3U", "GB18030", false))
        assertNotEquals(text, LocalTextDecoder.decodePlaylist(legacy, "list.m3u", "GB18030", true))
        assertNotEquals(text, LocalTextDecoder.decodePlaylist(legacy, "list.M3U8", "GB18030", false))
        assertEquals(text, LocalTextDecoder.decodePlaylist(utf8, "list.M3U8", "GB18030", false))
        assertEquals(text, LocalTextDecoder.decodePlaylist(utf8, "list.m3u", "GB18030", true))
    }
}
