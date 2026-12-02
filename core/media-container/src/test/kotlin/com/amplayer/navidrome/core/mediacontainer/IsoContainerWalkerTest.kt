package com.amplayer.navidrome.core.mediacontainer

import java.io.EOFException
import java.io.IOException
import java.nio.BufferUnderflowException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.nio.file.Files
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class IsoContainerWalkerTest {

    @Test
    fun standardMp4ExtractsMoovMediaBytesAndChildBoxPrimitives() {
        val mvhdPayload = byteArrayOf(0x01, 0x02, 0x03, 0x04)
        val trakPayload = byteArrayOf(0xde.toByte(), 0xad.toByte(), 0xbe.toByte(), 0xef.toByte())
        val moovPayload = box("mvhd", mvhdPayload) + box("trak", trakPayload)
        val ftyp = box("ftyp", "isom\u0000\u0000\u0002\u0000".toByteArray(Charsets.ISO_8859_1))
        val mdat = box("mdat", ByteArray(512))
        val moov = box("moov", moovPayload)
        val file = ftyp + mdat + moov

        val mdatPayloadStart = ftyp.size + 8L
        val mdatPayloadEnd = ftyp.size + mdat.size.toLong()
        val reads = mutableListOf<Pair<Long, Int>>()

        val summary = IsoContainerWalker.read(file.size.toLong()) { offset, target ->
            reads += offset to target.remaining()
            target.put(file, offset.toInt(), target.remaining())
        }

        assertNotNull(summary)
        summary!!
        assertFalse(summary.fragmented)
        assertEquals(512L, summary.mediaBytes)
        assertFalse(reads.any { (offset, count) -> offset < mdatPayloadEnd && offset + count > mdatPayloadStart })

        val moovBuf = requireNotNull(summary.moov)
        assertTrue(moovBuf.isReadOnly)
        assertEquals(0, moovBuf.position())
        assertEquals(moovPayload.size, moovBuf.limit())
        assertArrayEquals(moovPayload, moovBuf.duplicate().toByteArray())

        val children = moovBuf.duplicate().boxes()
        assertEquals(listOf("mvhd", "trak"), children.map { it.type })

        val mvhd = requireNotNull(children.payload("mvhd"))
        assertEquals(0x01, mvhd.u8())
        assertEquals(0x0203, mvhd.u16())
        assertEquals(0x04, mvhd.u8())

        val trak = requireNotNull(children.payload("trak"))
        assertEquals(0xdead_beefL, trak.u32())
        assertNull(children.payload("missing"))

        val duplicateChildren = ByteBuffer.wrap(box("free", byteArrayOf(1)) + box("free", byteArrayOf(2))).boxes()
        assertEquals(2, duplicateChildren.size)
        assertNull(duplicateChildren.payload("free"))
    }

    @Test
    fun fileChannelNonZeroStartOffsetPreservesChannelPosition() {
        val moovPayload = box("mvhd", ints(1, 2, 3))
        val mp4 = box("ftyp", "M4A ".toByteArray()) + box("mdat", ByteArray(256)) + box("moov", moovPayload)
        val prefix = ByteArray(17) { 0x5a }
        val suffix = ByteArray(11) { 0x3c }

        withTempFile(prefix + mp4 + suffix) { channel ->
            channel.position(5L)
            val summary = IsoContainerWalker.read(channel, start = prefix.size.toLong(), length = mp4.size.toLong())
            assertEquals(5L, channel.position())
            assertNotNull(summary)
            assertFalse(summary!!.fragmented)
            assertEquals(256L, summary.mediaBytes)
            assertArrayEquals(moovPayload, summary.moov!!.duplicate().toByteArray())
        }

        withTempFile(prefix + mp4) { channel ->
            channel.position(3L)
            val summary = IsoContainerWalker.read(channel, start = prefix.size.toLong())
            assertEquals(3L, channel.position())
            assertNotNull(summary)
            assertEquals(256L, summary!!.mediaBytes)
            assertArrayEquals(moovPayload, summary.moov!!.duplicate().toByteArray())
        }
    }

    @Test
    fun sixtyFourBitExtendedBoxesSupportOver4GiBMdatAndExtendedMoov() {
        val ftyp = box("ftyp", "isom".toByteArray())
        val largeMdatPayload = 5L * 1024L * 1024L * 1024L
        val mdatTotal = 16L + largeMdatPayload
        val moovPayload = box("mvhd", ints(42))
        val moovBox = box64("moov", moovPayload)
        val moovOffset = ftyp.size.toLong() + mdatTotal
        val totalLength = moovOffset + moovBox.size.toLong()

        val mdatHeader = boxHeader64("mdat", mdatTotal)
        val summary = IsoContainerWalker.read(totalLength) { offset, target ->
            val count = target.remaining()
            when {
                offset >= 0L && offset + count <= ftyp.size ->
                    target.put(ftyp, offset.toInt(), count)
                offset >= ftyp.size && offset + count <= ftyp.size + 16L ->
                    target.put(mdatHeader, (offset - ftyp.size).toInt(), count)
                offset >= moovOffset && offset + count <= totalLength ->
                    target.put(moovBox, (offset - moovOffset).toInt(), count)
                else -> throw AssertionError("Unexpected read inside mdat payload: offset=$offset count=$count")
            }
        }

        assertNotNull(summary)
        assertFalse(summary!!.fragmented)
        assertEquals(largeMdatPayload, summary.mediaBytes)
        assertArrayEquals(moovPayload, summary.moov!!.duplicate().toByteArray())

        val channelFile = ftyp + box64("mdat", ByteArray(128)) + moovBox
        withTempFile(channelFile) { channel ->
            val fromChannel = IsoContainerWalker.read(channel)
            assertNotNull(fromChannel)
            assertEquals(128L, fromChannel!!.mediaBytes)
            assertArrayEquals(moovPayload, fromChannel.moov!!.duplicate().toByteArray())
        }
    }

    @Test
    fun sizeZeroBoxExtendsToEndOfContainer() {
        val moovPayload = box("mvhd", ints(7, 8))
        val tailMdatPayload = ByteArray(200)
        val tailMdatFile = box("ftyp", ByteArray(4)) +
            box("moov", moovPayload) +
            boxHeader("mdat", 0) + tailMdatPayload

        val tailMdatSummary = readBytes(tailMdatFile)
        assertNotNull(tailMdatSummary)
        assertEquals(200L, tailMdatSummary!!.mediaBytes)
        assertArrayEquals(moovPayload, tailMdatSummary.moov!!.duplicate().toByteArray())

        val tailMoovFile = box("ftyp", ByteArray(4)) +
            box("mdat", ByteArray(64)) +
            boxHeader("moov", 0) + moovPayload

        val tailMoovSummary = readBytes(tailMoovFile)
        assertNotNull(tailMoovSummary)
        assertEquals(64L, tailMoovSummary!!.mediaBytes)
        assertArrayEquals(moovPayload, tailMoovSummary.moov!!.duplicate().toByteArray())
    }

    @Test
    fun fragmentedMp4SetsFragmentedFlagAndAccumulatesMdat() {
        val moovPayload = box("mvex", byteArrayOf())
        val fragmented = box("ftyp", ByteArray(4)) +
            box("moov", moovPayload) +
            box("moof", ByteArray(16)) +
            box("mdat", ByteArray(100)) +
            box("moof", ByteArray(16)) +
            box("mdat", ByteArray(250))

        val summary = readBytes(fragmented)
        assertNotNull(summary)
        assertTrue(summary!!.fragmented)
        assertEquals(350L, summary.mediaBytes)
        assertArrayEquals(moovPayload, summary.moov!!.duplicate().toByteArray())

        val mediaSegmentOnly = box("ftyp", ByteArray(4)) + box("moof", ByteArray(8)) + box("mdat", ByteArray(128))
        val segmentSummary = readBytes(mediaSegmentOnly)
        assertNotNull(segmentSummary)
        assertNull(segmentSummary!!.moov)
        assertTrue(segmentSummary.fragmented)
        assertEquals(128L, segmentSummary.mediaBytes)
    }

    @Test
    fun oversizedMoovIsRejectedWithoutAllocatingOrReadingPayload() {
        val ftyp = box("ftyp", ByteArray(0))
        val oversizedPayload = IsoContainerWalker.MAX_MOOV_BYTES + 1L
        val moovHeader = boxHeader64("moov", 16L + oversizedPayload)
        val totalLength = ftyp.size.toLong() + 16L + oversizedPayload
        var readCalls = 0

        val summary = IsoContainerWalker.read(totalLength) { offset, target ->
            val count = target.remaining()
            assertTrue("Must not request oversized moov payload (count=$count)", count <= 8)
            readCalls++
            when (offset) {
                0L -> target.put(ftyp, 0, count)
                8L -> target.put(moovHeader, 0, count)
                16L -> target.put(moovHeader, 8, count)
                else -> throw AssertionError("Unexpected read offset=$offset")
            }
        }

        assertNull(summary)
        assertEquals(3, readCalls)

        val duplicateMoov = box("moov", ByteArray(0)) + box("moov", ByteArray(0))
        assertNull(readBytes(duplicateMoov))
    }

    @Test
    fun truncatedReadsAndIoExceptionsPropagate() {
        val valid = box("ftyp", ByteArray(8)) + box("moov", ByteArray(16))

        assertThrows(EOFException::class.java) {
            IsoContainerWalker.read(valid.size.toLong()) { _, target ->
                target.put(0)
            }
        }

        val ioError = IOException("network reset")
        assertSame(
            ioError,
            assertThrows(IOException::class.java) {
                IsoContainerWalker.read(valid.size.toLong()) { _, _ -> throw ioError }
            },
        )

        withTempFile(valid.copyOf(valid.size - 4)) { channel ->
            assertThrows(EOFException::class.java) {
                IsoContainerWalker.read(channel, start = 0L, length = valid.size.toLong())
            }
        }
    }

    @Test
    fun enforcesMax4096BoxCap() {
        val freeBox = box("free", ByteArray(0))
        val moovPayload = box("mvhd", ints(1))
        val moovBox = box("moov", moovPayload)

        val atCap = ByteArray(freeBox.size * 4095 + moovBox.size).also { out ->
            repeat(4095) { i -> freeBox.copyInto(out, i * freeBox.size) }
            moovBox.copyInto(out, 4095 * freeBox.size)
        }
        val summary = readBytes(atCap)
        assertNotNull(summary)
        assertArrayEquals(moovPayload, summary!!.moov!!.duplicate().toByteArray())

        val overCap = ByteArray(freeBox.size * 4096 + moovBox.size).also { out ->
            repeat(4096) { i -> freeBox.copyInto(out, i * freeBox.size) }
            moovBox.copyInto(out, 4096 * freeBox.size)
        }
        assertNull(readBytes(overCap))

        val childAtCap = ByteArray(freeBox.size * 4096).also { out ->
            repeat(4096) { i -> freeBox.copyInto(out, i * freeBox.size) }
        }
        assertEquals(4096, ByteBuffer.wrap(childAtCap).boxes().size)

        val childOverCap = ByteArray(freeBox.size * 4097).also { out ->
            repeat(4097) { i -> freeBox.copyInto(out, i * freeBox.size) }
        }
        assertThrows(IllegalArgumentException::class.java) {
            ByteBuffer.wrap(childOverCap).boxes()
        }
    }

    @Test
    fun rejectsMalformedBoxSizesAndInvalidBounds() {
        assertNull(IsoContainerWalker.read(7L) { _, _ -> throw AssertionError("Should not read") })

        // size32 < 8
        assertNull(readBytes(boxHeader("ftyp", 4) + ByteArray(8)))
        // size64 < 16
        assertNull(readBytes(boxHeader64("ftyp", 12)))
        // negative size64
        assertNull(readBytes(boxHeader64("ftyp", -1L)))
        // 64-bit box header truncated (< 16 remaining)
        assertNull(readBytes(boxHeader("ftyp", 1) + ByteArray(4)))
        // box extends beyond remaining container length
        assertNull(readBytes(boxHeader("ftyp", 32) + ByteArray(8)))
        // trailing bytes shorter than an 8-byte header
        assertNull(readBytes(box("ftyp", ByteArray(0)) + ByteArray(4)))

        withTempFile(box("ftyp", ByteArray(8))) { channel ->
            assertNull(IsoContainerWalker.read(channel, start = -1L, length = 8L))
            assertNull(IsoContainerWalker.read(channel, start = 10L, length = Long.MAX_VALUE))
            assertNull(IsoContainerWalker.read(channel, start = 100L))
        }
    }

    @Test
    fun enforcesBigEndianAcrossLittleEndianBuffersAndMutatingReadAtCallbacks() {
        val raw = ByteBuffer.wrap(
            byteArrayOf(0x12, 0x34, 0xde.toByte(), 0xad.toByte(), 0xbe.toByte(), 0xef.toByte(), 0x77),
        ).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(0x1234, raw.u16())
        assertEquals(2, raw.position())
        assertEquals(ByteOrder.LITTLE_ENDIAN, raw.order())
        assertEquals(0xdead_beefL, raw.u32())
        assertEquals(6, raw.position())
        assertEquals(ByteOrder.LITTLE_ENDIAN, raw.order())

        assertThrows(BufferUnderflowException::class.java) { raw.u16() }
        assertEquals(6, raw.position())
        assertEquals(ByteOrder.LITTLE_ENDIAN, raw.order())

        val shortForU32 = ByteBuffer.wrap(byteArrayOf(0x01, 0x02, 0x03)).order(ByteOrder.LITTLE_ENDIAN)
        assertThrows(BufferUnderflowException::class.java) { shortForU32.u32() }
        assertEquals(0, shortForU32.position())
        assertEquals(ByteOrder.LITTLE_ENDIAN, shortForU32.order())

        val payload32 = byteArrayOf(0x01, 0x02, 0x03, 0x04)
        val payload64 = byteArrayOf(0x05, 0x06, 0x07, 0x08)
        val leContainer = ByteBuffer.wrap(box("mvhd", payload32) + box64("trak", payload64))
            .order(ByteOrder.LITTLE_ENDIAN)
        val parsed = leContainer.boxes()
        assertEquals(ByteOrder.LITTLE_ENDIAN, leContainer.order())
        assertEquals(listOf("mvhd", "trak"), parsed.map { it.type })
        assertEquals(ByteOrder.BIG_ENDIAN, parsed[0].payload.order())
        assertEquals(ByteOrder.BIG_ENDIAN, parsed[1].payload.order())
        assertArrayEquals(payload32, parsed.payload("mvhd")!!.toByteArray())
        assertArrayEquals(payload64, parsed.payload("trak")!!.toByteArray())

        val leBoxPayload = ByteBuffer.wrap(byteArrayOf(0x00, 0x01, 0x00, 0x02)).order(ByteOrder.LITTLE_ENDIAN)
        val manualBox = listOf(IsoBox("test", leBoxPayload))
        val returnedPayload = requireNotNull(manualBox.payload("test"))
        assertEquals(ByteOrder.BIG_ENDIAN, returnedPayload.order())
        assertEquals(0x0001_0002, returnedPayload.int)
        assertEquals(ByteOrder.LITTLE_ENDIAN, leBoxPayload.order())

        val moovPayload = box("mvhd", payload32) + box64("trak", payload64)
        val file = box("ftyp", "M4A ".toByteArray()) + box64("mdat", ByteArray(128)) + box64("moov", moovPayload)
        val summary = IsoContainerWalker.read(file.size.toLong()) { offset, target ->
            target.order(ByteOrder.LITTLE_ENDIAN)
            target.put(file, offset.toInt(), target.remaining())
        }
        assertNotNull(summary)
        summary!!
        assertEquals(128L, summary.mediaBytes)
        assertFalse(summary.fragmented)
        val moov = requireNotNull(summary.moov)
        assertEquals(ByteOrder.BIG_ENDIAN, moov.order())
        assertArrayEquals(moovPayload, moov.duplicate().toByteArray())
    }

    private fun readBytes(bytes: ByteArray): IsoContainerSummary? =
        IsoContainerWalker.read(bytes.size.toLong()) { offset, target ->
            target.put(bytes, offset.toInt(), target.remaining())
        }

    private fun <T> withTempFile(bytes: ByteArray, block: (FileChannel) -> T): T {
        val path = Files.createTempFile("iso-walker-test", ".mp4")
        return try {
            Files.write(path, bytes)
            FileChannel.open(path).use(block)
        } finally {
            Files.deleteIfExists(path)
        }
    }

    private fun ByteBuffer.toByteArray(): ByteArray = ByteArray(remaining()).also(::get)

    private fun ints(vararg values: Int): ByteArray = ByteBuffer.allocate(values.size * 4).apply {
        values.forEach { putInt(it) }
    }.array()

    private fun boxHeader(type: String, size32: Int): ByteArray =
        ByteBuffer.allocate(8).putInt(size32).put(type.toByteArray(Charsets.ISO_8859_1)).array()

    private fun boxHeader64(type: String, size64: Long): ByteArray =
        ByteBuffer.allocate(16).putInt(1).put(type.toByteArray(Charsets.ISO_8859_1)).putLong(size64).array()

    private fun box(type: String, payload: ByteArray): ByteArray = boxHeader(type, payload.size + 8) + payload

    private fun box64(type: String, payload: ByteArray): ByteArray =
        boxHeader64(type, payload.size.toLong() + 16L) + payload
}
