package com.amplayer.navidrome.core.playback.usb

import androidx.media3.common.C
import com.amplayer.navidrome.core.playback.media.dsd.DopEncapsulator
import java.nio.ByteBuffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UsbNativeDsdAndDopBitExactTest {

    @Test
    fun nativeDsdPlanarLsbFirstAndInterleavedMsbFirstRoundTripBitExactBeAndLe() {
        // Planar DSF (LSB-first): 2 channels, 4 bytes per channel (1 native U32 frame)
        val planarDsf = byteArrayOf(
            0x80.toByte(), 0x12, 0xFF.toByte(), 0x00, // Ch0 raw LSB
            0x01, 0x48, 0xAA.toByte(), 0x55,          // Ch1 raw LSB
        )
        // Expected chronological MSB-first interleaved bytes:
        // Ch0 reversed: [0x01, 0x48, 0xFF, 0x00]
        // Ch1 reversed: [0x80, 0x12, 0x55, 0xAA]
        val expectedInterleaved = byteArrayOf(
            0x01, 0x80.toByte(),
            0x48, 0x12,
            0xFF.toByte(), 0x55,
            0x00, 0xAA.toByte(),
        )

        for (bigEndian in listOf(true, false)) {
            val out = ByteBuffer.allocate(8)
            UsbNativeDsdPacker.packPlanarToNative32(
                dsdBytes = planarDsf,
                channelStride = 4,
                offsetInChannel = 0,
                nativeFrames = 1,
                channels = 2,
                lsbFirst = true,
                bigEndian = bigEndian,
                outBuffer = out,
            )
            val unwrapped = UsbNativeDsdPacker.unwrapNative32ToDsdBytes(
                nativeBytes = out.array(),
                channels = 2,
                bigEndian = bigEndian,
            )
            assertArrayEquals("Planar bigEndian=$bigEndian mismatch", expectedInterleaved, unwrapped)

            val outInterleaved = ByteBuffer.allocate(8)
            UsbNativeDsdPacker.packInterleavedToNative32(
                dsdBytes = expectedInterleaved,
                offset = 0,
                nativeFrames = 1,
                channels = 2,
                lsbFirst = false,
                bigEndian = bigEndian,
                outBuffer = outInterleaved,
            )
            assertArrayEquals("Interleaved bigEndian=$bigEndian mismatch", out.array(), outInterleaved.array())
        }
    }

    @Test
    fun dopEncapsulatorAndUnwrapAreBitExactAndRejectCorruptedMarkers() {
        val dffInterleaved = byteArrayOf(
            0x11, 0x22, 0x33, 0x44, // frame 0
            0x55, 0x66, 0x77, 0x88.toByte(), // frame 1
            0x99.toByte(), 0xAA.toByte(), 0xBB.toByte(), 0xCC.toByte(), // frame 2
            0xDD.toByte(), 0xEE.toByte(), 0xF0.toByte(), 0x0F, // frame 3
        )
        for (encoding in listOf(C.ENCODING_PCM_24BIT, C.ENCODING_PCM_32BIT)) {
            val enc = DopEncapsulator(pcmEncoding = encoding, lsbFirst = false)
            val dopBuf = ByteBuffer.allocate(4 * 2 * enc.bytesPerSample)
            enc.encodeInterleaved(dffInterleaved, offset = 0, frames = 4, channels = 2, outBuffer = dopBuf)

            val unwrapped = UsbNativeDsdPacker.unwrapDopToDsdBytes(
                dopBytes = dopBuf.array(),
                channels = 2,
                bytesPerSample = enc.bytesPerSample,
            )
            assertTrue(unwrapped.valid)
            assertArrayEquals(dffInterleaved, unwrapped.dsdBytesPerChannelInterleaved)

            // Corrupt marker on frame 1 -> must fail closed
            val corrupted = dopBuf.array().copyOf()
            corrupted[2 * enc.bytesPerSample + enc.bytesPerSample - 1] = 0x05 // duplicate 0x05 instead of 0xFA
            val badRes = UsbNativeDsdPacker.unwrapDopToDsdBytes(corrupted, channels = 2, bytesPerSample = enc.bytesPerSample)
            assertFalse("Non-alternating DoP marker must fail closed", badRes.valid)
        }
    }

    @Test
    fun liveDopToNativeDsdRepackerPreservesBitExactStreamAcrossSplitBuffersAndResetsCleanly() {
        val dffInterleaved = byteArrayOf(
            0x11, 0x22, 0x33, 0x44, // DoP frame 0
            0x55, 0x66, 0x77, 0x88.toByte(), // DoP frame 1
            0xA1.toByte(), 0xB2.toByte(), 0xC3.toByte(), 0xD4.toByte(), // DoP frame 2
            0xE5.toByte(), 0xF6.toByte(), 0x07, 0x18, // DoP frame 3
        )
        val enc = DopEncapsulator(pcmEncoding = C.ENCODING_PCM_32BIT, lsbFirst = false)
        val dopBuf = ByteBuffer.allocate(4 * 2 * 4)
        enc.encodeInterleaved(dffInterleaved, offset = 0, frames = 4, channels = 2, outBuffer = dopBuf)
        val dopBytes = dopBuf.array()

        // Feed 1 DoP frame first (odd carry), then 3 DoP frames -> produces 2 full Native U32 frames
        val repacker = UsbNativeDsdPacker(bigEndian = true)
        val nativeOut = ByteArray(16)
        val firstChunk = repacker.repackDopToNative32(dopBytes, 0, 8, channels = 2, bytesPerDopSample = 4, outBytes = nativeOut, outOffset = 0)
        assertEquals(0, firstChunk) // carried cleanly
        val secondChunk = repacker.repackDopToNative32(dopBytes, 8, 24, channels = 2, bytesPerDopSample = 4, outBytes = nativeOut, outOffset = 0)
        assertEquals(16, secondChunk)

        val unwrapped = UsbNativeDsdPacker.unwrapNative32ToDsdBytes(nativeOut, channels = 2, bigEndian = true)
        assertArrayEquals(dffInterleaved, unwrapped)

        // Pre-flush reset clears carry & marker phase so a fresh seek/track starting on 0x05 succeeds cleanly
        val halfChunk = repacker.repackDopToNative32(dopBytes, 0, 8, channels = 2, bytesPerDopSample = 4, outBytes = nativeOut)
        assertEquals(0, halfChunk)
        repacker.reset()
        val afterReset = repacker.repackDopToNative32(dopBytes, 0, 16, channels = 2, bytesPerDopSample = 4, outBytes = nativeOut)
        assertEquals(8, afterReset)
        assertArrayEquals(
            dffInterleaved.copyOfRange(0, 8),
            UsbNativeDsdPacker.unwrapNative32ToDsdBytes(nativeOut, offset = 0, length = 8, channels = 2, bigEndian = true),
        )
    }

    @Test
    fun generatesValidNativeDsdAndDopSilence() {
        val nativeSilence = UsbNativeDsdPacker.createNativeDsdSilence(nativeFrames = 2, channels = 2)
        assertEquals(16, nativeSilence.size)
        assertTrue(nativeSilence.all { it == UsbNativeDsdPacker.DSD_SILENCE_BYTE })

        val dopSilence = UsbNativeDsdPacker.createDopSilence(dopFrames = 4, channels = 2, bytesPerSample = 3)
        val unwrapped = UsbNativeDsdPacker.unwrapDopToDsdBytes(dopSilence, channels = 2, bytesPerSample = 3)
        assertTrue(unwrapped.valid)
        assertTrue(unwrapped.dsdBytesPerChannelInterleaved.all { it == UsbNativeDsdPacker.DSD_SILENCE_BYTE })
    }
}
