package com.amplayer.navidrome.core.mediacontainer

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WavPackBlockReaderTest {
    @Test
    fun readsFortyBitCountersAndDoesNotTreatFalseStereoAsMono() {
        val block = header(flags = 0x4000_1800 or (9 shl 23))
        assertEquals(2, block.channels)
        assertEquals((2L shl 32) + 19, block.sampleIndex)
        assertEquals(3L * 0xffff_ffffL + 21, block.totalSamples)
        assertEquals(-1L, header(0, totalLow = -1).totalSamples)
    }

    @Test
    fun readsOddCustomRateAndDsdShiftAndRejectsMissingOrOverflowingRates() {
        val dsd = header(Int.MIN_VALUE or (15 shl 23))
        // The custom rate occupies 3 bytes plus padding. The DSD block then gives the shift.
        val metadata = byteArrayOf(0x67, 2, 0x44, 0xac.toByte(), 0, 0, 0x0e, 1, 3, 0)
        assertEquals(352_800, WavPackBlockReader.readMetadata(metadata).decoderRate(dsd))
        assertNull(WavPackBlockReader.readMetadata(metadata.copyOf(5)).decoderRate(dsd))
        assertNull(WavPackBlockReader.readMetadata(metadata.copyOf().apply { this[8] = 30 }).decoderRate(dsd))
    }

    @Test
    fun readsValidIntegerBitsOnlyForLosslessPcm() {
        assertEquals(16, header(1).integerBitDepth)
        assertEquals(24, header(2).integerBitDepth)
        assertEquals(20, header(2 or (4 shl 13)).integerBitDepth)
        assertEquals(32, header(3).integerBitDepth)
        assertNull(header(3 or 0x80).integerBitDepth)
        assertNull(header(2 or 0x08).integerBitDepth)
        assertNull(header(Int.MIN_VALUE).integerBitDepth)
        assertNull(header(31 shl 13).integerBitDepth)
    }

    @Test
    fun readsExtendedChannelCount() {
        val channelInfo = byteArrayOf(0x0d, 3, 3, 2, 1, 0, 0, 0)
        assertEquals(260, WavPackBlockReader.readMetadata(channelInfo).channels)
        val packet = ByteArray(32) + channelInfo + byteArrayOf(0x67, 2, 0x44, 0xac.toByte(), 0, 0)
        val info = WavPackBlockReader.readMetadata(packet, 32, 32 + channelInfo.size)
        assertEquals(260, info.channels)
        assertNull(info.customRate)
    }

    private fun header(flags: Int, totalLow: Int = 21): WavPackBlockReader.Header =
        WavPackBlockReader.readHeader(ByteBuffer.allocate(32).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(0x6b707677)
            putInt(24)
            putShort(0x410)
            put(2)
            put(3)
            putInt(totalLow)
            putInt(19)
            putInt(1)
            putInt(flags)
        }.array())!!
}
