package com.amplayer.navidrome.core.mediacontainer

import java.util.Random
import kotlin.math.abs
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class DstFrameDecoderTest {

    @Test
    fun decodesUncompressedDstCoded0StereoAndMultichannelFramesBitExact() {
        val decoder = DstFrameDecoder()
        for (channels in intArrayOf(2, 5, 6)) {
            val raw = ByteArray(DstFrameDecoder.DSD64_BYTES_PER_CHANNEL * channels) { i ->
                ((i * 73 + 19) and 0xFF).toByte()
            }
            val frame = ByteArray(1 + raw.size)
            frame[0] = 0x40.toByte() // DSTCoded=0, DSTXBit=1, reserved=0
            raw.copyInto(frame, destinationOffset = 1)

            val decoded = decoder.decodeFrame(frame, channelCount = channels)
            assertArrayEquals("Raw dstCoded=0 roundtrip failed for ${channels}ch", raw, decoded)
        }
    }

    @Test
    fun decodesArithmeticCodedDstFrameWithFirPredictorAndHalfProbBitExact() {
        val decoder = DstFrameDecoder()
        val rng = Random(20260401L)
        val raw = ByteArray(DstFrameDecoder.DSD64_BYTES_PER_CHANNEL * 2)
        rng.nextBytes(raw)

        for (halfProb in booleanArrayOf(false, true)) {
            val encoded = encodeDstFrame(
                rawInterleavedDsd = raw,
                channelCount = 2,
                filters = listOf(intArrayOf(60, -30, 15, -7)),
                ptables = listOf(intArrayOf(10, 28, 46, 64, 82, 100, 118, 127)),
                halfProb = BooleanArray(2) { halfProb },
                riceFilterMethod = null,
                ricePtableMethod = null,
            )
            val decoded = decoder.decodeFrame(encoded, channelCount = 2)
            assertArrayEquals("Uncoded FIR dstCoded=1 (halfProb=$halfProb) mismatch", raw, decoded)
        }
    }

    @Test
    fun decodesRiceCodedFiltersAndPtablesAcrossAllMethodsStereoAnd51() {
        val decoder = DstFrameDecoder()
        val filterCoefs = intArrayOf(64, 48, 33, 21, 12, 4, -5, -11, -6, 2)
        val ptable = intArrayOf(122, 110, 96, 80, 62, 44, 28, 14, 6)

        for (channels in intArrayOf(2, 6)) {
            val rng = Random(1000L + channels)
            val raw = ByteArray(DstFrameDecoder.DSD64_BYTES_PER_CHANNEL * channels)
            rng.nextBytes(raw)

            for (method in 0..2) {
                val encoded = encodeDstFrame(
                    rawInterleavedDsd = raw,
                    channelCount = channels,
                    filters = listOf(filterCoefs),
                    ptables = listOf(ptable),
                    halfProb = BooleanArray(channels) { (it and 1) == 1 },
                    riceFilterMethod = method,
                    ricePtableMethod = method,
                )
                val decoded = decoder.decodeFrame(encoded, channelCount = channels)
                assertArrayEquals("Rice method=$method ${channels}ch roundtrip mismatch", raw, decoded)
            }
        }
    }

    @Test
    fun decodesMultiSegmentAndPerChannelTableMappedDstFrameBitExact() {
        val decoder = DstFrameDecoder()
        val rng = Random(778899L)
        val raw = ByteArray(DstFrameDecoder.DSD64_BYTES_PER_CHANNEL * 2)
        rng.nextBytes(raw)

        val f0 = intArrayOf(58, -28, 14, -6)
        val f1 = intArrayOf(-44, 26, -12, 5, -2)
        val p0 = intArrayOf(12, 34, 56, 78, 100, 120)
        val p1 = intArrayOf(118, 96, 74, 52, 30, 10)

        // Two segments split at bit 18816 (half of 37632), distinct filter/ptable maps across channels.
        val encoded = encodeMultiSegmentStereoFrame(
            rawInterleavedDsd = raw,
            splitBit = 18_816,
            filters = listOf(f0, f1),
            ptables = listOf(p0, p1),
        )
        val decoded = decoder.decodeFrame(encoded, channelCount = 2)
        assertArrayEquals("Multi-segment + multi-table DST roundtrip mismatch", raw, decoded)
    }

    @Test
    fun rejectsCorruptedTruncatedAndOutOfBoundsFramesWithDstDecodeException() {
        val decoder = DstFrameDecoder()

        // 1. Empty payload
        assertThrows(DstDecodeException::class.java) {
            decoder.decodeFrame(ByteArray(0), channelCount = 2)
        }
        // 2. Truncated uncompressed dstCoded=0 frame
        assertThrows(DstDecodeException::class.java) {
            decoder.decodeFrame(ByteArray(100), channelCount = 2)
        }
        // 3. Invalid reserved bits in uncompressed header byte
        assertThrows(DstDecodeException::class.java) {
            val bad = ByteArray(1 + DstFrameDecoder.DSD64_BYTES_PER_CHANNEL * 2)
            bad[0] = 0x05 // dstCoded=0 but reserved bits non-zero
            decoder.decodeFrame(bad, channelCount = 2)
        }
        // 4. Corrupted Rice all-zero bitstream (must throw cleanly, never infinite loop)
        val badRice = BitWriter().apply {
            put(1, 1) // DSTCoded=1
            put(1, 1) // PSameSegAsF=1
            put(1, 1) // SameSegAllCh=1
            put(1, 1) // EndOfCh=1
            put(1, 1) // PSameMapAsF=1
            put(1, 1) // SameMapAllCh=1
            put(0, 1); put(0, 1) // HalfProb
            put(7, 7) // PredOrder=8
            put(1, 1) // Coded=1
            put(0, 2) // BestMethod=0
            putSigned(10, 9)
            put(0, 3) // m=0
            repeat(200) { put(0, 8) } // Unterminated unary zeros
        }.toByteArray()
        assertThrows(DstDecodeException::class.java) {
            decoder.decodeFrame(badRice, channelCount = 2)
        }
        // 5. Invalid BestMethod == 3
        val badMethod = BitWriter().apply {
            put(1, 1); put(1, 1); put(1, 1); put(1, 1); put(1, 1); put(1, 1)
            put(0, 1); put(0, 1)
            put(3, 7); put(1, 1); put(3, 2) // invalid method 3
        }.toByteArray()
        assertThrows(DstDecodeException::class.java) {
            decoder.decodeFrame(badMethod, channelCount = 2)
        }
        // 6. Invalid channel count
        assertThrows(DstDecodeException::class.java) {
            decoder.decodeFrame(ByteArray(10), channelCount = 0)
        }
        assertThrows(DstDecodeException::class.java) {
            decoder.decodeFrame(ByteArray(10), channelCount = 9)
        }
        // 7. Helper rate calculation check
        assertEquals(4704, DstFrameDecoder.bytesPerChannelForRate(2_822_400, 75))
        assertEquals(9408, DstFrameDecoder.bytesPerChannelForRate(5_644_800, 75))
    }

    companion object {
        internal fun encodeDstFrame(
            rawInterleavedDsd: ByteArray,
            channelCount: Int,
            filters: List<IntArray>,
            ptables: List<IntArray>,
            halfProb: BooleanArray,
            riceFilterMethod: Int?,
            ricePtableMethod: Int?,
            bytesPerChannel: Int = DstFrameDecoder.DSD64_BYTES_PER_CHANNEL,
        ): ByteArray {
            val bw = BitWriter()
            bw.put(1, 1) // DSTCoded=1
            bw.put(1, 1) // PSameSegAsF=1
            bw.put(1, 1) // SameSegAllCh=1
            bw.put(1, 1) // EndOfCh=1 (single segment)
            bw.put(1, 1) // PSameMapAsF=1
            bw.put(if (filters.size == 1) 1 else 0, 1) // SameMapAllCh
            if (filters.size > 1) {
                var nr = 1
                for (ch in 1 until channelCount) {
                    val tIdx = ch % filters.size
                    val bits = DstBitstreamReader.log2RoundUp(nr + 1)
                    bw.put(tIdx, bits)
                    if (tIdx == nr) nr++
                }
            }
            for (ch in 0 until channelCount) bw.put(if (halfProb[ch]) 1 else 0, 1)

            val filterCpred = arrayOf(intArrayOf(-8), intArrayOf(-16, 8), intArrayOf(-9, -5, 6))
            for (f in filters) {
                bw.put(f.size - 1, 7)
                if (riceFilterMethod == null) {
                    bw.put(0, 1)
                    for (c in f) bw.putSigned(c, 9)
                } else {
                    bw.put(1, 1)
                    bw.put(riceFilterMethod, 2)
                    val cp = filterCpred[riceFilterMethod]
                    val rawCount = minOf(cp.size, f.size)
                    for (i in 0 until rawCount) bw.putSigned(f[i], 9)
                    val m = 3
                    bw.put(m, 3)
                    for (i in rawCount until f.size) {
                        var sum = 0
                        for (k in cp.indices) sum += cp[k] * f[i - 1 - k]
                        val pred = -((sum + 4) shr 3)
                        bw.putRiceSigned(f[i] - pred, m)
                    }
                }
            }

            val ptableCpred = arrayOf(intArrayOf(-8), intArrayOf(-16, 8), intArrayOf(-24, 24, -8))
            for (pt in ptables) {
                bw.put(pt.size - 1, 6)
                if (ricePtableMethod == null) {
                    bw.put(0, 1)
                    for (v in pt) bw.put(v, 7)
                } else {
                    bw.put(1, 1)
                    bw.put(ricePtableMethod, 2)
                    val cp = ptableCpred[ricePtableMethod]
                    val rawCount = minOf(cp.size, pt.size)
                    for (i in 0 until rawCount) bw.put(pt[i], 7)
                    val m = 2
                    bw.put(m, 3)
                    for (i in rawCount until pt.size) {
                        var sum = 0
                        for (k in cp.indices) sum += cp[k] * pt[i - 1 - k]
                        val pred = -((sum + 4) shr 3)
                        bw.putRiceSigned(pt[i] - pred, m)
                    }
                }
            }

            val ac = DstArithmeticEncoder(filters[0][0])
            val histLo = LongArray(channelCount) { -0x5555_5555_5555_5556L }
            val histHi = LongArray(channelCount) { -0x5555_5555_5555_5556L }
            val bitsPerCh = bytesPerChannel * 8
            for (bitIdx in 0 until bitsPerCh) {
                val byteIdx = bitIdx ushr 3
                val shift = 7 - (bitIdx and 7)
                for (ch in 0 until channelCount) {
                    val f = filters[if (filters.size == 1) 0 else ch % filters.size]
                    val pt = ptables[if (ptables.size == 1) 0 else ch % ptables.size]
                    val pred = computeFirPrediction(histLo[ch], histHi[ch], f)
                    val prob = if (halfProb[ch] && bitIdx < f.size) {
                        128
                    } else {
                        pt[(abs(pred) ushr 3).coerceAtMost(pt.size - 1)] + 1
                    }
                    val actual = (rawInterleavedDsd[byteIdx * channelCount + ch].toInt() ushr shift) and 1
                    val residual = actual xor (if (pred >= 0) 1 else 0)
                    ac.encodeBit(residual, prob)
                    val lo = histLo[ch]
                    histHi[ch] = (histHi[ch] shl 1) or (lo ushr 63)
                    histLo[ch] = (lo shl 1) or actual.toLong()
                }
            }
            for (b in ac.flush()) bw.put(b, 1)
            return bw.toByteArray()
        }

        private fun encodeMultiSegmentStereoFrame(
            rawInterleavedDsd: ByteArray,
            splitBit: Int,
            filters: List<IntArray>,
            ptables: List<IntArray>,
        ): ByteArray {
            val bitsPerCh = DstFrameDecoder.DSD64_BYTES_PER_CHANNEL * 8
            val bw = BitWriter()
            bw.put(1, 1) // DSTCoded=1
            bw.put(1, 1) // PSameSegAsF=1
            bw.put(1, 1) // SameSegAllCh=1
            // Segment 0 (not end of channel)
            bw.put(0, 1) // EndOfCh=0
            val resBits = DstBitstreamReader.log2RoundUp(bitsPerCh / 8)
            val resolution = 64
            bw.put(resolution, resBits)
            val maxUnits = (bitsPerCh - 1024) / resolution
            bw.put(splitBit / resolution, DstBitstreamReader.log2RoundUp(maxUnits))
            bw.put(1, 1) // EndOfCh=1 (segment 1 takes remainder)

            // Mapping: PSameMapAsF=0, FMap SameMapAllCh=0 (ch0: [0,1], ch1: [1,0]), PMap SameMapAllCh=1 ([0,1])
            bw.put(0, 1) // PSameMapAsF=0
            bw.put(0, 1) // FMap SameMapAllCh=0
            bw.put(1, DstBitstreamReader.log2RoundUp(2)) // ch0 seg1 -> 1 (nr=2)
            bw.put(1, DstBitstreamReader.log2RoundUp(3)) // ch1 seg0 -> 1
            bw.put(0, DstBitstreamReader.log2RoundUp(3)) // ch1 seg1 -> 0
            bw.put(1, 1) // PMap SameMapAllCh=1
            bw.put(1, DstBitstreamReader.log2RoundUp(2)) // seg1 -> 1

            bw.put(1, 1); bw.put(0, 1) // HalfProb: ch0=true, ch1=false
            for (f in filters) {
                bw.put(f.size - 1, 7); bw.put(0, 1)
                for (c in f) bw.putSigned(c, 9)
            }
            for (pt in ptables) {
                bw.put(pt.size - 1, 6); bw.put(0, 1)
                for (v in pt) bw.put(v, 7)
            }

            val ac = DstArithmeticEncoder(filters[0][0])
            val histLo = LongArray(2) { -0x5555_5555_5555_5556L }
            val histHi = LongArray(2) { -0x5555_5555_5555_5556L }
            val fMap = arrayOf(intArrayOf(0, 1), intArrayOf(1, 0))
            val pMap = arrayOf(intArrayOf(0, 1), intArrayOf(0, 1))
            val hpBits = intArrayOf(filters[0].size, 0)
            for (bitIdx in 0 until bitsPerCh) {
                val seg = if (bitIdx < splitBit) 0 else 1
                val byteIdx = bitIdx ushr 3
                val shift = 7 - (bitIdx and 7)
                for (ch in 0 until 2) {
                    val f = filters[fMap[ch][seg]]
                    val pt = ptables[pMap[ch][seg]]
                    val pred = computeFirPrediction(histLo[ch], histHi[ch], f)
                    val prob = if (bitIdx < hpBits[ch]) 128 else pt[(abs(pred) ushr 3).coerceAtMost(pt.size - 1)] + 1
                    val actual = (rawInterleavedDsd[byteIdx * 2 + ch].toInt() ushr shift) and 1
                    ac.encodeBit(actual xor (if (pred >= 0) 1 else 0), prob)
                    val lo = histLo[ch]
                    histHi[ch] = (histHi[ch] shl 1) or (lo ushr 63)
                    histLo[ch] = (lo shl 1) or actual.toLong()
                }
            }
            for (b in ac.flush()) bw.put(b, 1)
            return bw.toByteArray()
        }

        private fun computeFirPrediction(lo: Long, hi: Long, coefs: IntArray): Int {
            var sum = 0
            for (k in coefs.indices) {
                val bit = if (k < 64) ((lo ushr k) and 1L).toInt() else ((hi ushr (k - 64)) and 1L).toInt()
                sum += if (bit != 0) coefs[k] else -coefs[k]
            }
            return sum
        }
    }

    internal class BitWriter {
        private val bits = ArrayList<Int>(4096)
        fun put(value: Int, count: Int) {
            for (i in count - 1 downTo 0) bits += (value ushr i) and 1
        }
        fun putSigned(value: Int, count: Int) {
            val masked = if (value < 0) (1 shl count) + value else value
            put(masked, count)
        }
        fun putRiceSigned(value: Int, m: Int) {
            val mag = abs(value)
            val q = mag ushr m
            val r = mag and ((1 shl m) - 1)
            repeat(q) { put(0, 1) }
            put(1, 1)
            if (m > 0) put(r, m)
            if (mag != 0) put(if (value < 0) 1 else 0, 1)
        }
        fun toByteArray(): ByteArray {
            val padded = (bits.size + 7) / 8
            val out = ByteArray(padded)
            for (i in bits.indices) {
                if (bits[i] != 0) {
                    out[i ushr 3] = (out[i ushr 3].toInt() or (1 shl (7 - (i and 7)))).toByte()
                }
            }
            return out
        }
    }

    internal class DstArithmeticEncoder(firstFilterCoef0: Int) {
        private var a = 4095
        private var c = 0
        private val out = ArrayList<Int>(4096).apply { add(0) } // Leading guard 0 bit

        init {
            encodeBit(0, DstArithmeticDecoder.probDstXBit(firstFilterCoef0))
        }

        fun encodeBit(bit: Int, probability: Int) {
            val ap = ((a ushr 8) or ((a ushr 7) and 1)) * probability
            val h = a - ap
            if (bit == 1) {
                c += h
                a = ap
            } else {
                a = h
            }
            while (a < 2048) {
                a = a shl 1
                if (c >= 4096) {
                    c -= 4096
                    var idx = out.size - 1
                    while (idx >= 0 && out[idx] == 1) {
                        out[idx] = 0
                        idx--
                    }
                    check(idx >= 0) { "AC carry overflow" }
                    out[idx] = 1
                }
                out += (c ushr 11) and 1
                c = (c shl 1) and 0xFFF
            }
        }

        fun flush(): List<Int> {
            for (i in 11 downTo 0) out += (c ushr i) and 1
            return out
        }
    }
}
