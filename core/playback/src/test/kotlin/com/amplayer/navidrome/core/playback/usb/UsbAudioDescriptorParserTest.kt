package com.amplayer.navidrome.core.playback.usb

import java.io.ByteArrayOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UsbAudioDescriptorParserTest {

    @Test
    fun parsesUac1DiscreteAndContinuousPcmWithAsyncFeedbackEndpoint() {
        val raw = buildUac1Descriptor(
            sampleRates = listOf(44_100, 48_000, 88_200, 96_000, 176_400, 192_000),
            includeFeedbackIn = true,
        )
        // Unknown VID/PID supporting 176.4/192 kHz PCM MUST NOT be treated as verified DoP!
        val caps = UsbAudioDescriptorParser.parse(
            rawDescriptors = raw,
            vendorId = 0x1234,
            productId = 0x5678,
            displayName = "Generic UAC1 DAC",
        )
        assertNotNull(caps)
        caps!!
        assertEquals(UsbAudioClassVersion.UAC1, caps.uacVersion)
        assertEquals("usb:1234:5678:uac1", caps.deviceKey)
        assertEquals(listOf(44_100, 48_000, 88_200, 96_000, 176_400, 192_000), caps.supportedPcmSampleRatesHz)
        assertEquals(listOf(16, 24), caps.supportedPcmBitDepths)
        assertFalse("Unknown DAC with 176.4 kHz PCM must NOT imply DoP support", caps.supportsVerifiedDop)
        assertFalse(caps.supportsVerifiedNativeDsd)

        val alt24 = caps.pcmAltSettings.first { it.bitResolution == 24 }
        assertNotNull(alt24.outEndpoint)
        assertEquals(0x01, alt24.outEndpoint!!.address)
        assertEquals(UsbSyncType.ASYNCHRONOUS, alt24.outEndpoint!!.syncType)
        assertTrue(alt24.outEndpoint!!.hasExplicitFeedback)
        assertEquals(0x81, alt24.outEndpoint!!.feedbackEndpointAddress)
        assertEquals(3, alt24.outEndpoint!!.feedbackMaxPacketSize)
    }

    @Test
    fun parsesUac2ClockSourcesRangeAndExplicitNativeDsdAltSetting() {
        val raw = buildUac2DescriptorWithPcmAndNativeDsd()
        val uac2RangeResp = buildUac2RangeResponse(
            listOf(44_100, 48_000, 88_200, 96_000, 176_400, 192_000, 352_800, 384_000, 705_600, 768_000),
        )
        val parsedRates = UsbAudioDescriptorParser.parseUac2SampleRateRange(uac2RangeResp)
        assertEquals(
            listOf(44_100, 48_000, 88_200, 96_000, 176_400, 192_000, 352_800, 384_000, 705_600, 768_000),
            parsedRates,
        )

        val caps = UsbAudioDescriptorParser.parse(
            rawDescriptors = raw,
            vendorId = 0x20B1,
            productId = 0x3008,
            displayName = "Reference UAC2 DAC",
            uac2ClockRatesByClockId = mapOf(41 to parsedRates),
        )
        assertNotNull(caps)
        caps!!
        assertEquals(UsbAudioClassVersion.UAC2, caps.uacVersion)
        assertEquals("usb:20b1:3008:uac2", caps.deviceKey)
        assertEquals(1, caps.clockSources.size)
        assertEquals(41, caps.clockSources.first().clockId)
        assertTrue(caps.supportsVerifiedNativeDsd)
        assertTrue(caps.supportsVerifiedDop)
        assertEquals(768_000, caps.maxPcmSampleRateHz)

        // Native DSD alt-setting supports DSD64 (88.2k), DSD128 (176.4k), DSD256 (352.8k)
        val native64 = caps.selectNativeDsdAltSetting(2_822_400, 2)
        val native128 = caps.selectNativeDsdAltSetting(5_644_800, 2)
        val native256 = caps.selectNativeDsdAltSetting(11_289_600, 2)
        assertNotNull(native64)
        assertNotNull(native128)
        assertNotNull(native256)
        assertEquals(UsbAudioFormatKind.NATIVE_DSD_BE, native64!!.formatKind)
        assertEquals(3, native64.alternateSetting)
        assertEquals(0x81, native64.outEndpoint!!.feedbackEndpointAddress)
    }

    @Test
    fun unknownUac2DacWith352_8kPcmStillNeverImpliesDopSupport() {
        val raw = buildUac2DescriptorPcmOnly()
        val caps = UsbAudioDescriptorParser.parse(
            rawDescriptors = raw,
            vendorId = 0x9999,
            productId = 0x0001,
            displayName = "Unverified Hi-Res Dongle",
            uac2ClockRatesByClockId = mapOf(41 to listOf(44_100, 48_000, 176_400, 352_800)),
        )
        assertNotNull(caps)
        caps!!
        assertEquals(352_800, caps.maxPcmSampleRateHz)
        assertFalse("High PCM sample rate MUST NOT infer DoP", caps.supportsVerifiedDop)
        assertFalse(caps.supportsVerifiedNativeDsd)
    }

    @Test
    fun encodesUac1AndUac2SampleRateControlTransferPayloads() {
        assertArrayEquals(
            byteArrayOf(0x44, 0xAC.toByte(), 0x00),
            UsbAudioDescriptorParser.encodeUac1SampleRatePayload(44_100),
        )
        assertArrayEquals(
            byteArrayOf(0x80.toByte(), 0xBB.toByte(), 0x00, 0x00),
            UsbAudioDescriptorParser.encodeUac2SampleRatePayload(48_000),
        )
        assertEquals((41 shl 8) or 0, UsbAudioDescriptorParser.buildUac2ClockIndex(41, 0))
        assertEquals(0x0100, UsbAudioDescriptorParser.buildSampleRateControlValue())
    }

    companion object {
        fun buildUac1Descriptor(
            sampleRates: List<Int>,
            includeFeedbackIn: Boolean = true,
        ): ByteArray {
            val out = ByteArrayOutputStream()
            // Config descriptor (9 bytes)
            out.write(byteArrayOf(9, 0x02, 0x00, 0x00, 2, 1, 0, 0x80.toByte(), 50))
            // Interface 0: AudioControl UAC1
            out.write(byteArrayOf(9, 0x04, 0, 0, 0, 0x01, 0x01, 0x00, 0))
            // CS_INTERFACE AC_HEADER (bcdADC = 0x0100)
            out.write(byteArrayOf(9, 0x24, 0x01, 0x00, 0x01, 9, 0, 1, 1))
            // Interface 1 Alt 0 (zero bandwidth)
            out.write(byteArrayOf(9, 0x04, 1, 0, 0, 0x01, 0x02, 0x00, 0))

            // Alt 1: 16-bit PCM
            writeUac1Alt(out, alt = 1, subframe = 2, bits = 16, rates = sampleRates, feedbackIn = includeFeedbackIn)
            // Alt 2: 24-bit PCM
            writeUac1Alt(out, alt = 2, subframe = 3, bits = 24, rates = sampleRates, feedbackIn = includeFeedbackIn)
            return out.toByteArray()
        }

        private fun writeUac1Alt(
            out: ByteArrayOutputStream,
            alt: Int,
            subframe: Int,
            bits: Int,
            rates: List<Int>,
            feedbackIn: Boolean,
        ) {
            out.write(byteArrayOf(9, 0x04, 1, alt.toByte(), if (feedbackIn) 2 else 1, 0x01, 0x02, 0x00, 0))
            // AS_GENERAL (wFormatTag = 0x0001 PCM)
            out.write(byteArrayOf(7, 0x24, 0x01, 1, 1, 0x01, 0x00))
            // FORMAT_TYPE I
            val fmtLen = 8 + rates.size * 3
            out.write(byteArrayOf(fmtLen.toByte(), 0x24, 0x02, 0x01, 2, subframe.toByte(), bits.toByte(), rates.size.toByte()))
            for (r in rates) {
                out.write(byteArrayOf((r and 0xFF).toByte(), ((r ushr 8) and 0xFF).toByte(), ((r ushr 16) and 0xFF).toByte()))
            }
            // Endpoint OUT 0x01, async iso (bmAttr=0x05), maxPkt=576, interval=1, synchAddr=0x81
            out.write(byteArrayOf(9, 0x05, 0x01, 0x05, 0x40, 0x02, 1, 0, if (feedbackIn) 0x81.toByte() else 0))
            if (feedbackIn) {
                out.write(byteArrayOf(9, 0x05, 0x81.toByte(), 0x11, 3, 0, 1, 0, 0))
            }
        }

        fun buildUac2DescriptorPcmOnly(): ByteArray = buildUac2DescriptorInternal(includeNativeDsd = false)

        fun buildUac2DescriptorWithPcmAndNativeDsd(): ByteArray = buildUac2DescriptorInternal(includeNativeDsd = true)

        private fun buildUac2DescriptorInternal(includeNativeDsd: Boolean): ByteArray {
            val out = ByteArrayOutputStream()
            out.write(byteArrayOf(9, 0x02, 0x00, 0x00, 2, 1, 0, 0x80.toByte(), 50))
            // Interface 0: AudioControl UAC2 (protocol=0x20)
            out.write(byteArrayOf(9, 0x04, 0, 0, 0, 0x01, 0x01, 0x20, 0))
            // AC_HEADER UAC2 (bcdADC = 0x0200)
            out.write(byteArrayOf(9, 0x24, 0x01, 0x00, 0x02, 0x01, 32, 0, 0))
            // Clock source ID=41, freq R/W control
            out.write(byteArrayOf(8, 0x24, 0x0A, 41, 0x03, 0x03, 0, 0))
            // Input Terminal ID=1 linked to clock source 41
            out.write(byteArrayOf(17, 0x24, 0x02, 1, 0x01, 0x01, 0, 41, 2, 0x03, 0, 0, 0, 0, 0, 0, 0))
            // Interface 1 Alt 0
            out.write(byteArrayOf(9, 0x04, 1, 0, 0, 0x01, 0x02, 0x20, 0))

            // Alt 1: 24-bit PCM (subslot=3, bits=24)
            writeUac2Alt(out, alt = 1, bmFormats = 0x00000001L, subslot = 3, bits = 24)
            // Alt 2: 32-bit PCM (subslot=4, bits=32)
            writeUac2Alt(out, alt = 2, bmFormats = 0x00000001L, subslot = 4, bits = 32)
            if (includeNativeDsd) {
                // Alt 3: Explicit Native DSD Raw Data (bmFormats = 0x80000000, 32-bit raw)
                writeUac2Alt(out, alt = 3, bmFormats = 0x80000000L, subslot = 4, bits = 32)
            }
            return out.toByteArray()
        }

        private fun writeUac2Alt(out: ByteArrayOutputStream, alt: Int, bmFormats: Long, subslot: Int, bits: Int) {
            out.write(byteArrayOf(9, 0x04, 1, alt.toByte(), 2, 0x01, 0x02, 0x20, 0))
            // AS_GENERAL UAC2 (16 bytes): terminal=1, controls=0, formatType=1, bmFormats(4), channels=2
            out.write(
                byteArrayOf(
                    16, 0x24, 0x01, 1, 0, 1,
                    (bmFormats and 0xFF).toByte(),
                    ((bmFormats ushr 8) and 0xFF).toByte(),
                    ((bmFormats ushr 16) and 0xFF).toByte(),
                    ((bmFormats ushr 24) and 0xFF).toByte(),
                    2, 0x03, 0, 0, 0, 0,
                ),
            )
            // FORMAT_TYPE I UAC2 (6 bytes)
            out.write(byteArrayOf(6, 0x24, 0x02, 0x01, subslot.toByte(), bits.toByte()))
            // ISO OUT endpoint 0x01 async (maxPkt=1024, bInterval=1 -> 8000 uframes/s)
            out.write(byteArrayOf(7, 0x05, 0x01, 0x05, 0x00, 0x04, 1))
            // ISO IN feedback endpoint 0x81 (maxPkt=4)
            out.write(byteArrayOf(7, 0x05, 0x81.toByte(), 0x11, 4, 0, 4))
        }

        fun buildUac2RangeResponse(rates: List<Int>): ByteArray {
            val out = ByteArrayOutputStream()
            out.write(rates.size and 0xFF)
            out.write((rates.size ushr 8) and 0xFF)
            for (r in rates) {
                fun writeU32(v: Int) {
                    out.write(v and 0xFF)
                    out.write((v ushr 8) and 0xFF)
                    out.write((v ushr 16) and 0xFF)
                    out.write((v ushr 24) and 0xFF)
                }
                writeU32(r) // min
                writeU32(r) // max
                writeU32(0) // res
            }
            return out.toByteArray()
        }
    }
}
