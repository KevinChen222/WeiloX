package com.amplayer.navidrome.core.lyrics.provider

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.channels.SeekableByteChannel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EmbeddedAudioLyricsExtractorWavTest {

    @Test
    fun `readWav seeks past large data chunk and extracts ID3 USLT lyrics`() {
        val uslt = buildUsltFrame("[00:05.00]Hello from WAV")
        val id3 = buildId3Header(3, uslt.size) + uslt
        val wav = buildRiffWave(
            riffChunk("data", ByteArray(512 * 1024)),
            riffChunk("id3 ", id3),
        )

        val channel = RangeTrackingChannel(wav)
        assertEquals("[00:05.00]Hello from WAV", EmbeddedAudioLyricsExtractor.read(channel))
        assertTrue(
            "Must seek past 512KB data chunk rather than reading it; bytesRead=${channel.bytesRead}",
            channel.bytesRead < 2_048L,
        )
    }

    @Test
    fun `readWav clamps ID3 tagSize to RIFF id3 chunk end and never reads into adjacent chunk`() {
        val fakeAdjacentUslt = buildUsltFrame("[00:99.00]LEAKED FROM ADJACENT CHUNK")
        // Build an id3 chunk with a valid 10-byte ID3 header + empty 10-byte padding,
        // but declare tagSize large enough to span into the following RIFF chunk!
        val inflatedDeclaredTagSize = 10 + 8 + fakeAdjacentUslt.size + 64
        val truncatedId3ChunkPayload = buildId3Header(3, inflatedDeclaredTagSize) + ByteArray(10) { 0x58 } // non-zero junk, not valid frames
        // Also test a valid TXXX/padding prefix where the second frame header would sit inside the next chunk:
        val id3Chunk = riffChunk("id3 ", truncatedId3ChunkPayload)
        val adjacentChunk = riffChunk("JUNK", fakeAdjacentUslt)
        val wav = buildRiffWave(id3Chunk, adjacentChunk)

        val adjacentPayloadStart = 12L + id3Chunk.size + 8L
        val adjacentPayloadEnd = adjacentPayloadStart + fakeAdjacentUslt.size

        // 1. SeekableByteChannel: must never read adjacentChunk's payload and must not leak fake lyrics
        val channel = RangeTrackingChannel(wav)
        assertNull(EmbeddedAudioLyricsExtractor.read(channel))
        assertFalse(
            "Must not read adjacent RIFF chunk payload [$adjacentPayloadStart, $adjacentPayloadEnd); reads=${channel.readRanges}",
            channel.readRanges.any { (start, end) -> start < adjacentPayloadEnd && end > adjacentPayloadStart },
        )

        // 2. Forward-only InputStream: must also stay bounded and return null
        assertNull(EmbeddedAudioLyricsExtractor.read(ByteArrayInputStream(wav)))

        // 3. Truncated USLT frame header inside id3 chunk whose body spills into the adjacent chunk:
        // without chunk-end clamping, parseId3Frames would read the lyric text straight out of the next chunk.
        val spilledUslt = buildUsltFrame("[00:77.00]SPILLED LYRICS")
        val prefixInId3 = spilledUslt.copyOfRange(0, 14) // 10-byte USLT header + encoding + "eng" (missing desc+text)
        val suffixInNextChunk = spilledUslt.copyOfRange(14, spilledUslt.size)
        val spillId3Chunk = riffChunk("id3 ", buildId3Header(3, spilledUslt.size + 16) + prefixInId3)
        val spillAdjChunk = riffChunk("JUNK", suffixInNextChunk)
        val spillWav = buildRiffWave(spillId3Chunk, spillAdjChunk)
        val spillAdjPayloadStart = 12L + spillId3Chunk.size + 8L
        val spillAdjPayloadEnd = spillAdjPayloadStart + suffixInNextChunk.size
        val spillChannel = RangeTrackingChannel(spillWav)
        assertNull(EmbeddedAudioLyricsExtractor.read(spillChannel))
        assertFalse(
            "Truncated USLT frame must not read into adjacent RIFF chunk payload",
            spillChannel.readRanges.any { (start, end) -> start < spillAdjPayloadEnd && end > spillAdjPayloadStart },
        )

        // 4. Global unsync flag with oversized tagSize must also stay strictly inside id3 chunk
        val unsyncHeader = buildId3Header(3, inflatedDeclaredTagSize, flags = 0x80)
        val unsyncId3Chunk = riffChunk("id3 ", unsyncHeader + ByteArray(4) { 0x41 })
        val unsyncWav = buildRiffWave(unsyncId3Chunk, adjacentChunk)
        val unsyncAdjStart = 12L + unsyncId3Chunk.size + 8L
        val unsyncAdjEnd = unsyncAdjStart + fakeAdjacentUslt.size
        val unsyncChannel = RangeTrackingChannel(unsyncWav)
        assertNull(EmbeddedAudioLyricsExtractor.read(unsyncChannel))
        assertFalse(
            "Global-unsync read must not spill into adjacent chunk payload",
            unsyncChannel.readRanges.any { (start, end) -> start < unsyncAdjEnd && end > unsyncAdjStart },
        )
    }

    @Test
    fun `readWav skips tiny sub-10-byte id3 chunk cleanly and still extracts lyrics from later id3 chunk`() {
        val validUslt = buildUsltFrame("[00:12.34]Recovered from second chunk")
        val validId3 = buildId3Header(3, validUslt.size) + validUslt
        val wav = buildRiffWave(
            riffChunk("id3 ", byteArrayOf('I'.code.toByte(), 'D'.code.toByte(), '3'.code.toByte(), 0x03)), // 4 bytes (< 10)
            riffChunk("JUNK", ByteArray(16)),
            riffChunk("ID3 ", validId3),
        )

        assertEquals("[00:12.34]Recovered from second chunk", EmbeddedAudioLyricsExtractor.read(RangeTrackingChannel(wav)))
        assertEquals("[00:12.34]Recovered from second chunk", EmbeddedAudioLyricsExtractor.read(ByteArrayInputStream(wav)))
    }

    @Test
    fun `readWav bounds extended header skip to chunk end and handles RF64 ds64`() {
        // Extended header declares 10000 bytes inside a 24-byte id3 chunk -> must not skip into adjacent chunk
        val extBody = int32BE(10_000) + ByteArray(10)
        val badExtId3 = buildId3Header(3, extBody.size + 10_000, flags = 0x40) + extBody
        val leakedUslt = buildUsltFrame("[00:44.00]Should never be read")
        val badChunk = riffChunk("id3 ", badExtId3)
        val adjChunk = riffChunk("JUNK", leakedUslt)
        val badWav = buildRiffWave(badChunk, adjChunk)
        val adjStart = 12L + badChunk.size + 8L
        val adjEnd = adjStart + leakedUslt.size
        val badChannel = RangeTrackingChannel(badWav)
        assertNull(EmbeddedAudioLyricsExtractor.read(badChannel))
        assertFalse(
            "Extended header skip must not read adjacent chunk payload",
            badChannel.readRanges.any { (start, end) -> start < adjEnd && end > adjStart },
        )

        // RF64 with ds64 data size followed by valid id3 lyrics
        val dataSize = 64 * 1024
        val ds64Payload = ByteArrayOutputStream().apply {
            write(int64LE(0L))
            write(int64LE(dataSize.toLong()))
            write(int64LE(0L))
            write(int32LE(0))
        }.toByteArray()
        val rf64Uslt = buildUsltFrame("[00:08.00]RF64 lyric line")
        val rf64Body = ByteArrayOutputStream().apply {
            write("WAVE".toByteArray(Charsets.US_ASCII))
            write(riffChunk("ds64", ds64Payload))
            write("data".toByteArray(Charsets.US_ASCII))
            write(int32LE(-1))
            write(ByteArray(dataSize))
            write(riffChunk("id3 ", buildId3Header(3, rf64Uslt.size) + rf64Uslt))
        }.toByteArray()
        val rf64 = ByteArrayOutputStream().apply {
            write("RF64".toByteArray(Charsets.US_ASCII))
            write(int32LE(-1))
            write(rf64Body)
        }.toByteArray()

        val rf64Channel = RangeTrackingChannel(rf64)
        assertEquals("[00:08.00]RF64 lyric line", EmbeddedAudioLyricsExtractor.read(rf64Channel))
        assertTrue(rf64Channel.bytesRead < 2_048L)
    }

    @Test
    fun `extracts synced USLT lyrics from DSF trailing ID3v2 and DFF ID3 chunk via O(1) seek`() {
        val syncedText = "[00:14.10]Well, I never kept a dollar past sunset\n[00:18.30]It always burned a hole in my pants"
        val utf16Uslt = buildUtf16BomUsltFrame(syncedText)
        val fakeApic = ByteArrayOutputStream().apply {
            write("APIC".toByteArray(Charsets.US_ASCII))
            write(int32BE(256 * 1024))
            write(byteArrayOf(0x00, 0x00))
            write(ByteArray(256 * 1024))
        }.toByteArray()
        val id3Body = utf16Uslt + fakeApic
        val id3Tag = buildId3Header(3, id3Body.size) + id3Body

        // Sony DSF with 512KB DSD payload before trailing ID3v2.3
        val dsdPayload = 512 * 1024
        val dataChunkSize = 12L + dsdPayload.toLong()
        val id3Pointer = 28L + 52L + dataChunkSize
        val totalSize = id3Pointer + id3Tag.size.toLong()
        val dsf = ByteArrayOutputStream().apply {
            write("DSD ".toByteArray(Charsets.US_ASCII))
            write(int64LE(28L))
            write(int64LE(totalSize))
            write(int64LE(id3Pointer))
            write("fmt ".toByteArray(Charsets.US_ASCII))
            write(int64LE(52L))
            write(ByteArray(40))
            write("data".toByteArray(Charsets.US_ASCII))
            write(int64LE(dataChunkSize))
            write(ByteArray(dsdPayload))
            write(id3Tag)
        }.toByteArray()

        val dsfChannel = RangeTrackingChannel(dsf)
        assertEquals(syncedText, EmbeddedAudioLyricsExtractor.read(dsfChannel))
        assertTrue(
            "DSF lyrics extraction must seek past DSD payload and APIC frame; read=${dsfChannel.bytesRead}",
            dsfChannel.bytesRead < 4_096L,
        )

        // Philips DFF with 256KB DSD chunk before ID3 chunk
        fun dffChunk(id: String, payload: ByteArray): ByteArray = ByteArrayOutputStream().apply {
            write(id.toByteArray(Charsets.US_ASCII))
            write(int64BE(payload.size.toLong()))
            write(payload)
            if ((payload.size and 1) == 1) write(0)
        }.toByteArray()

        val dffUslt = buildUsltFrame("[00:01.00]DFF synced lyric")
        val dffId3 = buildId3Header(3, dffUslt.size) + dffUslt
        val formBody = ByteArrayOutputStream().apply {
            write("DSD ".toByteArray(Charsets.US_ASCII))
            write(dffChunk("DSD ", ByteArray(256 * 1024)))
            write(dffChunk("ID3 ", dffId3))
        }.toByteArray()
        val dff = ByteArrayOutputStream().apply {
            write("FRM8".toByteArray(Charsets.US_ASCII))
            write(int64BE(formBody.size.toLong()))
            write(formBody)
        }.toByteArray()

        val dffChannel = RangeTrackingChannel(dff)
        assertEquals("[00:01.00]DFF synced lyric", EmbeddedAudioLyricsExtractor.read(dffChannel))
        assertTrue(
            "DFF lyrics extraction must seek past DSD payload; read=${dffChannel.bytesRead}",
            dffChannel.bytesRead < 2_048L,
        )
    }

    private fun buildUtf16BomUsltFrame(lyricsText: String): ByteArray {
        val payload = ByteArrayOutputStream().apply {
            write(0x01) // UTF-16 with BOM
            write("XXX".toByteArray(Charsets.US_ASCII))
            write(byteArrayOf(0xFF.toByte(), 0xFE.toByte(), 0x00, 0x00)) // empty UTF-16LE description
            write(byteArrayOf(0xFF.toByte(), 0xFE.toByte())) // UTF-16LE BOM
            write(lyricsText.toByteArray(Charsets.UTF_16LE))
        }.toByteArray()
        return ByteArrayOutputStream().apply {
            write("USLT".toByteArray(Charsets.US_ASCII))
            write(int32BE(payload.size))
            write(byteArrayOf(0x00, 0x00))
            write(payload)
        }.toByteArray()
    }

    private fun int64BE(v: Long): ByteArray = ByteArray(8) { idx ->
        ((v ushr ((7 - idx) * 8)) and 0xFFL).toByte()
    }

    private fun buildUsltFrame(lyricsText: String): ByteArray {
        val payload = ByteArrayOutputStream().apply {
            write(0x03) // UTF-8
            write("eng".toByteArray(Charsets.US_ASCII))
            write(0x00) // empty description terminator
            write(lyricsText.toByteArray(Charsets.UTF_8))
        }.toByteArray()
        return ByteArrayOutputStream().apply {
            write("USLT".toByteArray(Charsets.US_ASCII))
            write(int32BE(payload.size))
            write(byteArrayOf(0x00, 0x00))
            write(payload)
        }.toByteArray()
    }

    private fun buildRiffWave(vararg chunks: ByteArray): ByteArray {
        val body = ByteArrayOutputStream().apply {
            write("WAVE".toByteArray(Charsets.US_ASCII))
            chunks.forEach { write(it) }
        }.toByteArray()
        return ByteArrayOutputStream().apply {
            write("RIFF".toByteArray(Charsets.US_ASCII))
            write(int32LE(body.size))
            write(body)
        }.toByteArray()
    }

    private fun riffChunk(id: String, payload: ByteArray): ByteArray = ByteArrayOutputStream().apply {
        write(id.toByteArray(Charsets.US_ASCII))
        write(int32LE(payload.size))
        write(payload)
        if ((payload.size and 1) == 1) write(0)
    }.toByteArray()

    private fun buildId3Header(ver: Int, bodySize: Int, flags: Int = 0): ByteArray = byteArrayOf(
        'I'.code.toByte(), 'D'.code.toByte(), '3'.code.toByte(), ver.toByte(), 0x00, flags.toByte(),
        ((bodySize ushr 21) and 0x7F).toByte(),
        ((bodySize ushr 14) and 0x7F).toByte(),
        ((bodySize ushr 7) and 0x7F).toByte(),
        (bodySize and 0x7F).toByte(),
    )

    private fun int32LE(v: Int): ByteArray = byteArrayOf(
        (v and 0xFF).toByte(), ((v ushr 8) and 0xFF).toByte(),
        ((v ushr 16) and 0xFF).toByte(), ((v ushr 24) and 0xFF).toByte(),
    )

    private fun int64LE(v: Long): ByteArray = ByteArray(8) { idx ->
        ((v ushr (idx * 8)) and 0xFFL).toByte()
    }

    private fun int32BE(v: Int): ByteArray = byteArrayOf(
        ((v ushr 24) and 0xFF).toByte(), ((v ushr 16) and 0xFF).toByte(),
        ((v ushr 8) and 0xFF).toByte(), (v and 0xFF).toByte(),
    )

    private class RangeTrackingChannel(private val data: ByteArray) : SeekableByteChannel {
        private var open = true
        private var pos = 0
        var bytesRead: Long = 0L
        val readRanges = mutableListOf<Pair<Long, Long>>()

        override fun isOpen(): Boolean = open
        override fun close() { open = false }
        override fun read(dst: ByteBuffer): Int {
            if (pos >= data.size) return -1
            val start = pos.toLong()
            val n = minOf(dst.remaining(), data.size - pos)
            dst.put(data, pos, n)
            pos += n
            bytesRead += n.toLong()
            readRanges += start to pos.toLong()
            return n
        }
        override fun write(src: ByteBuffer): Int = throw UnsupportedOperationException()
        override fun position(): Long = pos.toLong()
        override fun position(newPosition: Long): SeekableByteChannel {
            require(newPosition in 0L..data.size.toLong())
            pos = newPosition.toInt()
            return this
        }
        override fun size(): Long = data.size.toLong()
        override fun truncate(size: Long): SeekableByteChannel = throw UnsupportedOperationException()
    }
}
