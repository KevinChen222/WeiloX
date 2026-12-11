package com.amplayer.navidrome.ui.plugin

import androidx.compose.runtime.Immutable
import kotlin.math.abs

/**
 * Immutable square QR matrix produced by [QrCodeMatrixEncoder].
 *
 * [modules] is stored in row-major order (`modules[y * size + x] == true` means a dark module).
 */
@Immutable
internal data class QrCodeMatrix(
    val version: Int,
    val size: Int,
    val maskPattern: Int,
    val modules: BooleanArray,
) {
    fun isDark(x: Int, y: Int): Boolean = modules[y * size + x]

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is QrCodeMatrix) return false
        return version == other.version &&
            size == other.size &&
            maskPattern == other.maskPattern &&
            modules.contentEquals(other.modules)
    }

    override fun hashCode(): Int {
        var result = version
        result = 31 * result + size
        result = 31 * result + maskPattern
        result = 31 * result + modules.contentHashCode()
        return result
    }
}

/**
 * Pure-Kotlin ISO/IEC 18004 QR code encoder (Byte mode, Versions 1..15, Error Correction M with
 * automatic fallback to L for longer payloads up to 520 UTF-8 bytes).
 *
 * Keeps APK size lean with zero third-party QR dependencies while producing standard-compliant
 * scannable QR matrices for plugin QR login URLs.
 */
internal object QrCodeMatrixEncoder {

    enum class ErrorCorrectionLevel(internal val formatBits: Int) {
        LOW(0b01),
        MEDIUM(0b00),
    }

    private const val MIN_VERSION = 1
    private const val MAX_VERSION = 15

    // ISO/IEC 18004 Table 9: EC codewords per block and total block count for versions 1..15.
    private val EC_CODEWORDS_PER_BLOCK_L = intArrayOf(
        -1, 7, 10, 15, 20, 26, 18, 20, 24, 30, 18, 20, 24, 26, 30, 22,
    )
    private val NUM_EC_BLOCKS_L = intArrayOf(
        -1, 1, 1, 1, 1, 1, 2, 2, 2, 2, 4, 4, 4, 4, 4, 6,
    )
    private val EC_CODEWORDS_PER_BLOCK_M = intArrayOf(
        -1, 10, 16, 26, 18, 24, 16, 18, 22, 22, 26, 30, 22, 22, 24, 24,
    )
    private val NUM_EC_BLOCKS_M = intArrayOf(
        -1, 1, 1, 1, 2, 2, 4, 4, 4, 5, 5, 5, 8, 9, 9, 10,
    )

    /**
     * Encodes [text] as UTF-8 bytes into an ISO/IEC 18004 [QrCodeMatrix].
     * Prefers [preferredEcLevel] (default [ErrorCorrectionLevel.MEDIUM]) and falls back to
     * [ErrorCorrectionLevel.LOW] if the UTF-8 payload exceeds Version 15 M capacity.
     */
    fun encode(
        text: String,
        preferredEcLevel: ErrorCorrectionLevel = ErrorCorrectionLevel.MEDIUM,
    ): QrCodeMatrix {
        val dataBytes = text.encodeToByteArray()
        val chosen = selectVersionAndLevel(dataBytes.size, preferredEcLevel)
            ?: throw IllegalArgumentException("QR payload too long (${dataBytes.size} bytes)")
        val (version, ecLevel) = chosen
        return encodeBytes(dataBytes, version, ecLevel)
    }

    private fun selectVersionAndLevel(
        byteCount: Int,
        preferred: ErrorCorrectionLevel,
    ): Pair<Int, ErrorCorrectionLevel>? {
        val levels = if (preferred == ErrorCorrectionLevel.MEDIUM) {
            listOf(ErrorCorrectionLevel.MEDIUM, ErrorCorrectionLevel.LOW)
        } else {
            listOf(ErrorCorrectionLevel.LOW)
        }
        for (level in levels) {
            for (v in MIN_VERSION..MAX_VERSION) {
                val dataCapacityBits = numDataCodewords(v, level) * 8
                val headerBits = 4 + byteCountIndicatorBits(v)
                if (headerBits + byteCount * 8 <= dataCapacityBits) {
                    return v to level
                }
            }
        }
        return null
    }

    private fun encodeBytes(
        dataBytes: ByteArray,
        version: Int,
        ecLevel: ErrorCorrectionLevel,
    ): QrCodeMatrix {
        val dataCodewordsCapacity = numDataCodewords(version, ecLevel)
        val bits = BitBuffer()
        // Byte mode indicator (0100)
        bits.appendBits(0b0100, 4)
        bits.appendBits(dataBytes.size, byteCountIndicatorBits(version))
        for (b in dataBytes) {
            bits.appendBits(b.toInt() and 0xFF, 8)
        }

        val capacityBits = dataCodewordsCapacity * 8
        val terminatorBits = minOf(4, capacityBits - bits.bitLength)
        bits.appendBits(0, terminatorBits)
        bits.appendBits(0, (8 - (bits.bitLength % 8)) % 8)

        var padToggle = 0
        while (bits.bitLength < capacityBits) {
            bits.appendBits(if (padToggle == 0) 0xEC else 0x11, 8)
            padToggle = padToggle xor 1
        }
        val rawDataCodewords = bits.toByteArray()
        val allCodewords = addEccAndInterleave(rawDataCodewords, version, ecLevel)

        val size = version * 4 + 17
        val modules = BooleanArray(size * size)
        val isFunction = BooleanArray(size * size)

        drawFunctionPatterns(version, size, modules, isFunction)
        drawCodewords(size, allCodewords, modules, isFunction)

        var bestMask = 0
        var bestPenalty = Int.MAX_VALUE
        var bestModules = modules.copyOf()

        for (mask in 0 until 8) {
            val candidate = modules.copyOf()
            applyMask(size, mask, candidate, isFunction)
            drawFormatBits(size, ecLevel, mask, candidate, isFunction)
            val penalty = computePenaltyScore(size, candidate)
            if (penalty < bestPenalty) {
                bestPenalty = penalty
                bestMask = mask
                bestModules = candidate
            }
        }

        return QrCodeMatrix(
            version = version,
            size = size,
            maskPattern = bestMask,
            modules = bestModules,
        )
    }

    internal fun numRawDataModules(version: Int): Int {
        var result = (16 * version + 128) * version + 64
        if (version >= 2) {
            val numAlign = version / 7 + 2
            result -= (25 * numAlign - 10) * numAlign - 55
            if (version >= 7) {
                result -= 36
            }
        }
        return result
    }

    internal fun numDataCodewords(version: Int, ecLevel: ErrorCorrectionLevel): Int {
        val totalCodewords = numRawDataModules(version) / 8
        return totalCodewords - ecCodewordsPerBlock(version, ecLevel) * numEcBlocks(version, ecLevel)
    }

    internal fun ecCodewordsPerBlock(version: Int, ecLevel: ErrorCorrectionLevel): Int = when (ecLevel) {
        ErrorCorrectionLevel.LOW -> EC_CODEWORDS_PER_BLOCK_L[version]
        ErrorCorrectionLevel.MEDIUM -> EC_CODEWORDS_PER_BLOCK_M[version]
    }

    internal fun numEcBlocks(version: Int, ecLevel: ErrorCorrectionLevel): Int = when (ecLevel) {
        ErrorCorrectionLevel.LOW -> NUM_EC_BLOCKS_L[version]
        ErrorCorrectionLevel.MEDIUM -> NUM_EC_BLOCKS_M[version]
    }

    private fun byteCountIndicatorBits(version: Int): Int = if (version <= 9) 8 else 16

    private fun addEccAndInterleave(
        data: ByteArray,
        version: Int,
        ecLevel: ErrorCorrectionLevel,
    ): ByteArray {
        val numBlocks = numEcBlocks(version, ecLevel)
        val blockEccLen = ecCodewordsPerBlock(version, ecLevel)
        val rawCodewords = numRawDataModules(version) / 8
        val numShortBlocks = numBlocks - (rawCodewords % numBlocks)
        val shortBlockLen = rawCodewords / numBlocks

        val rsDivisor = reedSolomonComputeDivisor(blockEccLen)
        val blocks = ArrayList<ByteArray>(numBlocks)
        var offset = 0
        for (i in 0 until numBlocks) {
            val dataLen = shortBlockLen - blockEccLen + if (i < numShortBlocks) 0 else 1
            val dat = data.copyOfRange(offset, offset + dataLen)
            offset += dataLen
            val ecc = reedSolomonComputeRemainder(dat, rsDivisor)
            val fullBlock = ByteArray(shortBlockLen + 1)
            dat.copyInto(fullBlock, 0)
            ecc.copyInto(fullBlock, shortBlockLen - blockEccLen + 1)
            blocks.add(fullBlock)
        }

        val result = ByteArray(rawCodewords)
        var outIdx = 0
        // Interleave data codewords
        for (i in 0 until shortBlockLen - blockEccLen + 1) {
            for (b in 0 until numBlocks) {
                if (i == shortBlockLen - blockEccLen && b < numShortBlocks) continue
                result[outIdx++] = blocks[b][i]
            }
        }
        // Interleave EC codewords
        for (i in 0 until blockEccLen) {
            for (b in 0 until numBlocks) {
                result[outIdx++] = blocks[b][shortBlockLen - blockEccLen + 1 + i]
            }
        }
        return result
    }

    private fun drawFunctionPatterns(
        version: Int,
        size: Int,
        modules: BooleanArray,
        isFunction: BooleanArray,
    ) {
        fun setFn(x: Int, y: Int, dark: Boolean) {
            val idx = y * size + x
            modules[idx] = dark
            isFunction[idx] = true
        }

        // Timing patterns
        for (i in 0 until size) {
            setFn(6, i, i % 2 == 0)
            setFn(i, 6, i % 2 == 0)
        }

        // 3 Finder patterns + separators
        drawFinderPattern(3, 3, size, ::setFn)
        drawFinderPattern(size - 4, 3, size, ::setFn)
        drawFinderPattern(3, size - 4, size, ::setFn)

        // Alignment patterns
        val alignPositions = alignmentPatternPositions(version, size)
        val numAlign = alignPositions.size
        for (i in 0 until numAlign) {
            for (j in 0 until numAlign) {
                val isFinderCorner = (i == 0 && j == 0) ||
                    (i == 0 && j == numAlign - 1) ||
                    (i == numAlign - 1 && j == 0)
                if (!isFinderCorner) {
                    drawAlignmentPattern(alignPositions[i], alignPositions[j], ::setFn)
                }
            }
        }

        // Reserve format info + dark module (actual bits written per mask candidate)
        drawFormatBits(size, ErrorCorrectionLevel.MEDIUM, 0, modules, isFunction)

        // Version info (versions 7..15)
        if (version >= 7) {
            drawVersionBits(version, size, ::setFn)
        }
    }

    private fun drawFinderPattern(
        cx: Int,
        cy: Int,
        size: Int,
        setFn: (Int, Int, Boolean) -> Unit,
    ) {
        for (dy in -4..4) {
            for (dx in -4..4) {
                val x = cx + dx
                val y = cy + dy
                if (x in 0 until size && y in 0 until size) {
                    val dist = maxOf(abs(dx), abs(dy))
                    setFn(x, y, dist != 2 && dist != 4)
                }
            }
        }
    }

    private fun drawAlignmentPattern(
        cx: Int,
        cy: Int,
        setFn: (Int, Int, Boolean) -> Unit,
    ) {
        for (dy in -2..2) {
            for (dx in -2..2) {
                setFn(cx + dx, cy + dy, maxOf(abs(dx), abs(dy)) != 1)
            }
        }
    }

    internal fun alignmentPatternPositions(version: Int, size: Int): IntArray {
        if (version == 1) return IntArray(0)
        val numAlign = version / 7 + 2
        val step = ((version * 4 + numAlign * 2 + 1) / (numAlign * 2 - 2)) * 2
        val result = IntArray(numAlign)
        result[0] = 6
        var pos = size - 7
        for (i in numAlign - 1 downTo 1) {
            result[i] = pos
            pos -= step
        }
        return result
    }

    private fun drawFormatBits(
        size: Int,
        ecLevel: ErrorCorrectionLevel,
        mask: Int,
        modules: BooleanArray,
        isFunction: BooleanArray,
    ) {
        val data = (ecLevel.formatBits shl 3) or mask
        var rem = data
        repeat(10) {
            rem = (rem shl 1) xor ((rem ushr 9) * 0x537)
        }
        val bits = ((data shl 10) or rem) xor 0x5412

        fun setFn(x: Int, y: Int, dark: Boolean) {
            val idx = y * size + x
            modules[idx] = dark
            isFunction[idx] = true
        }

        // Copy 1: around top-left finder
        for (i in 0..5) setFn(8, i, getBit(bits, i))
        setFn(8, 7, getBit(bits, 6))
        setFn(8, 8, getBit(bits, 7))
        setFn(7, 8, getBit(bits, 8))
        for (i in 9..14) setFn(14 - i, 8, getBit(bits, i))

        // Copy 2: top-right and bottom-left
        for (i in 0..7) setFn(size - 1 - i, 8, getBit(bits, i))
        for (i in 8..14) setFn(8, size - 15 + i, getBit(bits, i))
        // Fixed dark module
        setFn(8, size - 8, true)
    }

    private fun drawVersionBits(
        version: Int,
        size: Int,
        setFn: (Int, Int, Boolean) -> Unit,
    ) {
        var rem = version
        repeat(12) {
            rem = (rem shl 1) xor ((rem ushr 11) * 0x1F25)
        }
        val bits = (version shl 12) or rem
        for (i in 0 until 18) {
            val dark = getBit(bits, i)
            val a = size - 11 + i % 3
            val b = i / 3
            setFn(a, b, dark)
            setFn(b, a, dark)
        }
    }

    private fun drawCodewords(
        size: Int,
        data: ByteArray,
        modules: BooleanArray,
        isFunction: BooleanArray,
    ) {
        var bitIdx = 0
        var right = size - 1
        while (right >= 1) {
            if (right == 6) right = 5
            for (vert in 0 until size) {
                for (j in 0 until 2) {
                    val x = right - j
                    val upward = ((right + 1) and 2) == 0
                    val y = if (upward) size - 1 - vert else vert
                    val idx = y * size + x
                    if (!isFunction[idx] && bitIdx < data.size * 8) {
                        val byteVal = data[bitIdx ushr 3].toInt() and 0xFF
                        modules[idx] = ((byteVal ushr (7 - (bitIdx and 7))) and 1) != 0
                        bitIdx++
                    }
                }
            }
            right -= 2
        }
    }

    private fun applyMask(
        size: Int,
        mask: Int,
        modules: BooleanArray,
        isFunction: BooleanArray,
    ) {
        for (y in 0 until size) {
            for (x in 0 until size) {
                val idx = y * size + x
                if (isFunction[idx]) continue
                val invert = when (mask) {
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
                if (invert) {
                    modules[idx] = !modules[idx]
                }
            }
        }
    }

    private fun computePenaltyScore(size: Int, modules: BooleanArray): Int {
        var penalty = 0

        // Rule 1: 5+ same-colored adjacent modules in row or column
        for (y in 0 until size) {
            var runColor = false
            var runLen = 0
            for (x in 0 until size) {
                val c = modules[y * size + x]
                if (x == 0 || c != runColor) {
                    runColor = c
                    runLen = 1
                } else {
                    runLen++
                    if (runLen == 5) penalty += 3
                    else if (runLen > 5) penalty += 1
                }
            }
        }
        for (x in 0 until size) {
            var runColor = false
            var runLen = 0
            for (y in 0 until size) {
                val c = modules[y * size + x]
                if (y == 0 || c != runColor) {
                    runColor = c
                    runLen = 1
                } else {
                    runLen++
                    if (runLen == 5) penalty += 3
                    else if (runLen > 5) penalty += 1
                }
            }
        }

        // Rule 2: 2x2 blocks of same color
        for (y in 0 until size - 1) {
            for (x in 0 until size - 1) {
                val c = modules[y * size + x]
                if (c == modules[y * size + x + 1] &&
                    c == modules[(y + 1) * size + x] &&
                    c == modules[(y + 1) * size + x + 1]
                ) {
                    penalty += 3
                }
            }
        }

        // Rule 3: Finder-like 1:1:3:1:1 patterns with 4 light modules on either side
        for (y in 0 until size) {
            for (x in 0..size - 11) {
                if (matchesFinderPenaltyHorizontal(modules, size, x, y)) {
                    penalty += 40
                }
            }
        }
        for (x in 0 until size) {
            for (y in 0..size - 11) {
                if (matchesFinderPenaltyVertical(modules, size, x, y)) {
                    penalty += 40
                }
            }
        }

        // Rule 4: Dark/light ratio balance
        var darkCount = 0
        for (m in modules) if (m) darkCount++
        val total = size * size
        val k = (abs(darkCount * 20 - total * 10) + total - 1) / total - 1
        penalty += k.coerceAtLeast(0) * 10

        return penalty
    }

    private fun matchesFinderPenaltyHorizontal(m: BooleanArray, size: Int, x: Int, y: Int): Boolean {
        val base = y * size + x
        val pat1 = m[base] && !m[base + 1] && m[base + 2] && m[base + 3] && m[base + 4] &&
            !m[base + 5] && m[base + 6] && !m[base + 7] && !m[base + 8] && !m[base + 9] && !m[base + 10]
        if (pat1) return true
        return !m[base] && !m[base + 1] && !m[base + 2] && !m[base + 3] && m[base + 4] &&
            !m[base + 5] && m[base + 6] && m[base + 7] && m[base + 8] && !m[base + 9] && m[base + 10]
    }

    private fun matchesFinderPenaltyVertical(m: BooleanArray, size: Int, x: Int, y: Int): Boolean {
        val pat1 = m[y * size + x] && !m[(y + 1) * size + x] && m[(y + 2) * size + x] &&
            m[(y + 3) * size + x] && m[(y + 4) * size + x] && !m[(y + 5) * size + x] &&
            m[(y + 6) * size + x] && !m[(y + 7) * size + x] && !m[(y + 8) * size + x] &&
            !m[(y + 9) * size + x] && !m[(y + 10) * size + x]
        if (pat1) return true
        return !m[y * size + x] && !m[(y + 1) * size + x] && !m[(y + 2) * size + x] &&
            !m[(y + 3) * size + x] && m[(y + 4) * size + x] && !m[(y + 5) * size + x] &&
            m[(y + 6) * size + x] && m[(y + 7) * size + x] && m[(y + 8) * size + x] &&
            !m[(y + 9) * size + x] && m[(y + 10) * size + x]
    }

    private fun reedSolomonComputeDivisor(degree: Int): ByteArray {
        val result = ByteArray(degree)
        result[degree - 1] = 1
        var root = 1
        for (i in 0 until degree) {
            for (j in 0 until degree) {
                result[j] = gfMultiply(result[j].toInt() and 0xFF, root).toByte()
                if (j + 1 < degree) {
                    result[j] = (result[j].toInt() xor result[j + 1].toInt()).toByte()
                }
            }
            root = gfMultiply(root, 0x02)
        }
        return result
    }

    private fun reedSolomonComputeRemainder(data: ByteArray, divisor: ByteArray): ByteArray {
        val result = ByteArray(divisor.size)
        for (b in data) {
            val factor = (b.toInt() xor result[0].toInt()) and 0xFF
            System.arraycopy(result, 1, result, 0, result.size - 1)
            result[result.size - 1] = 0
            for (i in divisor.indices) {
                result[i] = (result[i].toInt() xor gfMultiply(divisor[i].toInt() and 0xFF, factor)).toByte()
            }
        }
        return result
    }

    internal fun gfMultiply(x: Int, y: Int): Int {
        var z = 0
        for (i in 7 downTo 0) {
            z = (z shl 1) xor ((z ushr 7) * 0x11D)
            z = z xor (((y ushr i) and 1) * x)
        }
        return z
    }

    private fun getBit(value: Int, index: Int): Boolean = ((value ushr index) and 1) != 0

    private class BitBuffer {
        private var bytes = ByteArray(64)
        var bitLength: Int = 0
            private set

        fun appendBits(value: Int, count: Int) {
            for (i in count - 1 downTo 0) {
                val byteIdx = bitLength ushr 3
                if (byteIdx >= bytes.size) {
                    bytes = bytes.copyOf(bytes.size * 2)
                }
                if (((value ushr i) and 1) != 0) {
                    bytes[byteIdx] = (bytes[byteIdx].toInt() or (1 shl (7 - (bitLength and 7)))).toByte()
                }
                bitLength++
            }
        }

        fun toByteArray(): ByteArray = bytes.copyOf((bitLength + 7) / 8)
    }
}
