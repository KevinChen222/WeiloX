package com.amplayer.navidrome.core.mediacontainer

/**
 * Typed exception thrown when a compressed MPEG-4 DST (ISO/IEC 14496-3 Subpart 10) frame is
 * malformed, truncated, or violates codec structural bounds.
 */
class DstDecodeException(
    message: String,
    cause: Throwable? = null,
) : IllegalArgumentException(message, cause)

/**
 * Bounded MSB-first bitstream reader for ISO/IEC 14496-3 Subpart 10 DST frames.
 *
 * All reads enforce strict bit-length bounds so corrupted or truncated frames fail fast with
 * [DstDecodeException] without infinite loops or unbounded memory allocation.
 */
internal class DstBitstreamReader(
    private val data: ByteArray,
    private val byteOffset: Int = 0,
    byteLength: Int = data.size - byteOffset,
) {
    private val totalBits: Int
    private var bitPos: Int = 0

    init {
        if (byteOffset < 0 || byteLength < 0 || byteOffset + byteLength > data.size) {
            throw DstDecodeException("DST frame slice out of bounds: offset=$byteOffset length=$byteLength size=${data.size}")
        }
        if (byteLength > MAX_DST_FRAME_BYTES) {
            throw DstDecodeException("DST frame exceeds maximum allowed size: $byteLength bytes")
        }
        totalBits = byteLength * 8
    }

    val bitsRemaining: Int
        get() = (totalBits - bitPos).coerceAtLeast(0)

    val bitsRead: Int
        get() = bitPos

    fun readBit(): Int {
        if (bitPos >= totalBits) {
            throw DstDecodeException("Unexpected end of DST bitstream at bit $bitPos")
        }
        val b = data[byteOffset + (bitPos ushr 3)].toInt() and 0xFF
        val shift = 7 - (bitPos and 7)
        bitPos++
        return (b ushr shift) and 1
    }

    /**
     * Reads the next bit for arithmetic coder renormalization, zero-padding past frame end as
     * permitted by ISO/IEC 14496-3 Subpart 10 §10.5.10 flush rules, while bounding over-reads so
     * truncated frames cannot loop indefinitely.
     */
    fun readBitZeroPadded(): Int {
        if (bitPos >= totalBits) {
            if (bitPos - totalBits > MAX_ZERO_PAD_BITS) {
                throw DstDecodeException("DST arithmetic stream truncated (exhausted zero-pad budget)")
            }
            bitPos++
            return 0
        }
        val b = data[byteOffset + (bitPos ushr 3)].toInt() and 0xFF
        val shift = 7 - (bitPos and 7)
        bitPos++
        return (b ushr shift) and 1
    }

    fun readBits(count: Int): Int {
        if (count == 0) return 0
        if (count < 0 || count > 31) {
            throw DstDecodeException("Invalid DST bit read count: $count")
        }
        if (bitPos + count > totalBits) {
            throw DstDecodeException("Unexpected end of DST bitstream requesting $count bits at bit $bitPos/$totalBits")
        }
        var value = 0
        var remaining = count
        while (remaining > 0) {
            val byteIdx = byteOffset + (bitPos ushr 3)
            val bitInByte = bitPos and 7
            val avail = 8 - bitInByte
            val take = if (remaining < avail) remaining else avail
            val mask = (1 shl take) - 1
            val chunk = (data[byteIdx].toInt() ushr (avail - take)) and mask
            value = (value shl take) or chunk
            bitPos += take
            remaining -= take
        }
        return value
    }

    fun readSignedBits(count: Int): Int {
        val raw = readBits(count)
        val signBit = 1 shl (count - 1)
        return if ((raw and signBit) != 0) raw - (1 shl count) else raw
    }

    /**
     * Decodes a signed Golomb-Rice value per ISO/IEC 14496-3 Subpart 10: unary zero count
     * terminated by a `1` bit, [m] remainder LSBs, and a trailing sign bit (`1` = negative)
     * when magnitude is non-zero.
     */
    fun readRiceSigned(m: Int): Int {
        if (m !in 0..7) {
            throw DstDecodeException("Invalid DST Rice parameter m=$m")
        }
        var quotient = 0
        while (readBit() == 0) {
            quotient++
            if (quotient > MAX_RICE_QUOTIENT) {
                throw DstDecodeException("Corrupted DST Rice code: unary quotient exceeds $MAX_RICE_QUOTIENT")
            }
        }
        val remainder = if (m > 0) readBits(m) else 0
        val magnitude = (quotient shl m) or remainder
        if (magnitude == 0) return 0
        val negative = readBit() == 1
        return if (negative) -magnitude else magnitude
    }

    companion object {
        const val MAX_DST_FRAME_BYTES: Int = 512 * 1024
        private const val MAX_RICE_QUOTIENT: Int = 1024
        private const val MAX_ZERO_PAD_BITS: Int = 256

        /** Returns ceil(log2(value)) for positive integers, matching ISO 14496-3 `Log2RoundUp`. */
        fun log2RoundUp(value: Int): Int {
            if (value <= 1) return 0
            return 32 - Integer.numberOfLeadingZeros(value - 1)
        }
    }
}
