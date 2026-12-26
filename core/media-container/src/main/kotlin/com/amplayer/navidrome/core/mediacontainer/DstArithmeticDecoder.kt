package com.amplayer.navidrome.core.mediacontainer

/**
 * ISO/IEC 14496-3 Subpart 10 §10.5.10 binary arithmetic decoder for MPEG-4 DST frames.
 *
 * Uses 12-bit interval precision (`A` in `[2048, 4095]`, `C` in `[0, 4095]`) and 8-bit
 * probability resolution (`p` in `1..128`), including the mandatory initial `DSTXBit`
 * synchronization symbol seeded from filter 0's leading coefficient.
 */
internal class DstArithmeticDecoder {
    private var a: Int = INITIAL_A
    private var c: Int = 0
    private var reader: DstBitstreamReader? = null

    /**
     * Initializes the arithmetic decoder from [bitstream] and validates the leading guard bit
     * and initial `DSTXBit` using [firstFilterCoef0].
     */
    fun init(bitstream: DstBitstreamReader, firstFilterCoef0: Int) {
        reader = bitstream
        if (bitstream.readBit() != 0) {
            throw DstDecodeException("Invalid DST arithmetic header: leading guard bit must be 0")
        }
        a = INITIAL_A
        c = bitstream.readBits(ABITS)
        val xBit = decodeBit(probDstXBit(firstFilterCoef0))
        if (xBit != 0) {
            throw DstDecodeException("Invalid DST arithmetic sync: DSTXBit decoded as $xBit")
        }
    }

    /**
     * Decodes a single residual bit using [probability] in `1..128` (where `128` represents 0.5).
     */
    fun decodeBit(probability: Int): Int {
        val bitstream = reader ?: throw DstDecodeException("DST arithmetic decoder not initialized")
        val ap = ((a ushr 8) or ((a ushr 7) and 1)) * probability
        val h = a - ap
        val bit: Int
        if (c >= h) {
            bit = 1
            c -= h
            a = ap
        } else {
            bit = 0
            a = h
        }
        while (a < HALF) {
            a = a shl 1
            c = (c shl 1) or bitstream.readBitZeroPadded()
        }
        return bit
    }

    companion object {
        const val ABITS: Int = 12
        const val HALF: Int = 1 shl (ABITS - 1) // 2048
        const val INITIAL_A: Int = (1 shl ABITS) - 1 // 4095
        const val HALF_PROBABILITY: Int = 128

        private val REVERSE_7BIT: IntArray = IntArray(128) { value ->
            var x = value
            var reversed = 0
            repeat(7) {
                reversed = (reversed shl 1) or (x and 1)
                x = x ushr 1
            }
            reversed
        }

        /**
         * Computes the ISO/IEC 14496-3 Subpart 10 `DSTXBit` probability from filter 0's first
         * coefficient (`reverse7(coef0 & 0x7F) + 1`, in `1..128`).
         */
        fun probDstXBit(coef0: Int): Int = REVERSE_7BIT[coef0 and 0x7F] + 1
    }
}
