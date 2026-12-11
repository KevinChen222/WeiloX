package com.amplayer.navidrome.ui.plugin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Independent round-trip verifier for [QrCodeMatrixEncoder] checking ISO/IEC 18004 structure,
 * format/version BCH bits, Reed-Solomon syndromes, and full UTF-8 byte-mode decoding across
 * versions 1..15.
 */
class QrCodeMatrixEncoderTest {

    @Test
    fun encode_shortAndLongUrls_roundTripWithZeroReedSolomonSyndrome() {
        val samples = listOf(
            "HELLO",
            "https://example.org/login?code=abc123",
            "https://example.org/login?codekey=01234567-89ab-cdef-0123-456789abcdef&ts=1710000000",
            "https://example.org/auth/qr?token=" + "a".repeat(140),
            "https://example.org/auth/qr?token=" + "b".repeat(260),
            "https://example.org/auth/qr?token=" + "c".repeat(420), // forces EC Level L fallback
            "测试中文UTF-8登录链接?id=42",
        )
        for (sample in samples) {
            val matrix = QrCodeMatrixEncoder.encode(sample)
            assertEquals(matrix.version * 4 + 17, matrix.size)
            assertTrue("mask in 0..7", matrix.maskPattern in 0..7)
            verifyFinderAndTimingPatterns(matrix)
            val decoded = decodeMatrixAndVerifySyndrome(matrix)
            assertEquals("Round-trip mismatch for sample length=${sample.length}", sample, decoded)
        }
    }

    @Test(expected = IllegalArgumentException::class)
    fun encode_payloadOverMaxCapacity_throws() {
        QrCodeMatrixEncoder.encode("x".repeat(600))
    }

    private fun verifyFinderAndTimingPatterns(matrix: QrCodeMatrix) {
        val s = matrix.size
        // Dark module at (8, size - 8)
        assertTrue(matrix.isDark(8, s - 8))
        // Finder centers (3,3), (s-4,3), (3,s-4) must be dark
        assertTrue(matrix.isDark(3, 3))
        assertTrue(matrix.isDark(s - 4, 3))
        assertTrue(matrix.isDark(3, s - 4))
        // Separators around top-left finder
        for (i in 0..7) {
            assertFalse(matrix.isDark(7, i))
            assertFalse(matrix.isDark(i, 7))
        }
        // Timing patterns between separators
        for (i in 8 until s - 8) {
            assertEquals(i % 2 == 0, matrix.isDark(6, i))
            assertEquals(i % 2 == 0, matrix.isDark(i, 6))
        }
    }

    private fun decodeMatrixAndVerifySyndrome(matrix: QrCodeMatrix): String {
        val s = matrix.size
        val v = matrix.version

        // Read Copy 1 format bits and verify Copy 2 matches identically
        var fmt1 = 0
        for (i in 0..5) if (matrix.isDark(8, i)) fmt1 = fmt1 or (1 shl i)
        if (matrix.isDark(8, 7)) fmt1 = fmt1 or (1 shl 6)
        if (matrix.isDark(8, 8)) fmt1 = fmt1 or (1 shl 7)
        if (matrix.isDark(7, 8)) fmt1 = fmt1 or (1 shl 8)
        for (i in 9..14) if (matrix.isDark(14 - i, 8)) fmt1 = fmt1 or (1 shl i)

        var fmt2 = 0
        for (i in 0..7) if (matrix.isDark(s - 1 - i, 8)) fmt2 = fmt2 or (1 shl i)
        for (i in 8..14) if (matrix.isDark(8, s - 15 + i)) fmt2 = fmt2 or (1 shl i)

        assertEquals("Format info copy 1 and 2 must match", fmt1, fmt2)
        val unmaskedFmt = fmt1 xor 0x5412
        // Check BCH(15, 5) remainder == 0
        var rem = unmaskedFmt ushr 10
        repeat(10) { rem = (rem shl 1) xor ((rem ushr 9) * 0x537) }
        assertEquals("Format BCH remainder mismatch", unmaskedFmt and 0x3FF, rem)

        val ecFormatBits = (unmaskedFmt ushr 13) and 0x03
        val mask = (unmaskedFmt ushr 10) and 0x07
        assertEquals(matrix.maskPattern, mask)
        val ecLevel = when (ecFormatBits) {
            0b01 -> QrCodeMatrixEncoder.ErrorCorrectionLevel.LOW
            0b00 -> QrCodeMatrixEncoder.ErrorCorrectionLevel.MEDIUM
            else -> throw AssertionError("Unexpected ecFormatBits=$ecFormatBits")
        }

        // Verify version info for v >= 7
        if (v >= 7) {
            var v1 = 0
            var v2 = 0
            for (i in 0 until 18) {
                val a = s - 11 + i % 3
                val b = i / 3
                if (matrix.isDark(a, b)) v1 = v1 or (1 shl i)
                if (matrix.isDark(b, a)) v2 = v2 or (1 shl i)
            }
            assertEquals("Version info copy 1 and 2 must match", v1, v2)
            assertEquals(v, v1 ushr 12)
        }

        // Mark function modules to read unmasked data/EC stream
        val isFn = BooleanArray(s * s)
        fun markRect(x0: Int, y0: Int, x1: Int, y1: Int) {
            for (y in maxOf(0, y0)..minOf(s - 1, y1)) {
                for (x in maxOf(0, x0)..minOf(s - 1, x1)) {
                    isFn[y * s + x] = true
                }
            }
        }
        markRect(0, 0, 8, 8)
        markRect(s - 8, 0, s - 1, 8)
        markRect(0, s - 8, 8, s - 1)
        for (i in 0 until s) {
            isFn[i * s + 6] = true
            isFn[6 * s + i] = true
        }
        val aligns = QrCodeMatrixEncoder.alignmentPatternPositions(v, s)
        for (i in aligns.indices) {
            for (j in aligns.indices) {
                if ((i == 0 && j == 0) || (i == 0 && j == aligns.lastIndex) || (i == aligns.lastIndex && j == 0)) continue
                markRect(aligns[i] - 2, aligns[j] - 2, aligns[i] + 2, aligns[j] + 2)
            }
        }
        if (v >= 7) {
            markRect(s - 11, 0, s - 9, 5)
            markRect(0, s - 11, 5, s - 9)
        }

        val totalCodewords = QrCodeMatrixEncoder.numRawDataModules(v) / 8
        val rawCodewords = ByteArray(totalCodewords)
        var bitIdx = 0
        var right = s - 1
        while (right >= 1) {
            if (right == 6) right = 5
            for (vert in 0 until s) {
                for (j in 0 until 2) {
                    val x = right - j
                    val upward = ((right + 1) and 2) == 0
                    val y = if (upward) s - 1 - vert else vert
                    if (!isFn[y * s + x] && bitIdx < totalCodewords * 8) {
                        val inv = when (mask) {
                            0 -> (x + y) % 2 == 0
                            1 -> y % 2 == 0
                            2 -> x % 3 == 0
                            3 -> (x + y) % 3 == 0
                            4 -> ((y / 2) + (x / 3)) % 2 == 0
                            5 -> (x * y) % 2 + (x * y) % 3 == 0
                            6 -> ((x * y) % 2 + (x * y) % 3) % 2 == 0
                            7 -> ((x + y) % 2 + (x * y) % 3) % 2 == 0
                            else -> false
                        }
                        val bit = matrix.isDark(x, y) xor inv
                        if (bit) {
                            rawCodewords[bitIdx ushr 3] =
                                (rawCodewords[bitIdx ushr 3].toInt() or (1 shl (7 - (bitIdx and 7)))).toByte()
                        }
                        bitIdx++
                    }
                }
            }
            right -= 2
        }

        // Deinterleave blocks and verify Reed-Solomon syndromes == 0 at roots alpha^0 .. alpha^(ecLen-1)
        val numBlocks = QrCodeMatrixEncoder.numEcBlocks(v, ecLevel)
        val ecLen = QrCodeMatrixEncoder.ecCodewordsPerBlock(v, ecLevel)
        val numShortBlocks = numBlocks - (totalCodewords % numBlocks)
        val shortBlockLen = totalCodewords / numBlocks
        val shortDataLen = shortBlockLen - ecLen

        val blockData = Array(numBlocks) { b ->
            ByteArray(shortDataLen + if (b < numShortBlocks) 0 else 1)
        }
        val blockEc = Array(numBlocks) { ByteArray(ecLen) }
        var inIdx = 0
        for (i in 0 until shortDataLen + 1) {
            for (b in 0 until numBlocks) {
                if (i == shortDataLen && b < numShortBlocks) continue
                blockData[b][i] = rawCodewords[inIdx++]
            }
        }
        for (i in 0 until ecLen) {
            for (b in 0 until numBlocks) {
                blockEc[b][i] = rawCodewords[inIdx++]
            }
        }

        // Evaluate polynomial C(x) at x = 2^r for r in 0 until ecLen (Horner's method in GF(256))
        for (b in 0 until numBlocks) {
            val codeword = blockData[b] + blockEc[b]
            var root = 1
            for (r in 0 until ecLen) {
                var eval = 0
                for (c in codeword) {
                    eval = QrCodeMatrixEncoder.gfMultiply(eval, root) xor (c.toInt() and 0xFF)
                }
                assertEquals("Non-zero RS syndrome at block $b root $r (v=$v, ec=$ecLevel)", 0, eval)
                root = QrCodeMatrixEncoder.gfMultiply(root, 0x02)
            }
        }

        // Concatenate data blocks and decode Byte mode payload
        val dataStream = blockData.fold(ByteArray(0)) { acc, arr -> acc + arr }
        var cursor = 0
        fun readBits(n: Int): Int {
            var acc = 0
            repeat(n) {
                val bit = ((dataStream[cursor ushr 3].toInt() ushr (7 - (cursor and 7))) and 1)
                acc = (acc shl 1) or bit
                cursor++
            }
            return acc
        }
        val mode = readBits(4)
        assertEquals("Expected Byte mode (0100)", 0b0100, mode)
        val countBits = if (v <= 9) 8 else 16
        val len = readBits(countBits)
        val payload = ByteArray(len) { readBits(8).toByte() }
        return payload.decodeToString()
    }
}
