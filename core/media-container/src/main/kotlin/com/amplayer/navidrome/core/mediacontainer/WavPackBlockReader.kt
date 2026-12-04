package com.amplayer.navidrome.core.mediacontainer

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** WavPack 4/5 block headers and metadata used by playback and source probing. */
object WavPackBlockReader {
    const val HEADER_SIZE = 32
    const val MAX_BLOCK_BYTES = 16 * 1024 * 1024
    const val MAX_FRAME_BYTES = 32 * 1024 * 1024
    private val sampleRates = intArrayOf(
        6000, 8000, 9600, 11025, 12000, 16000, 22050, 24000,
        32000, 44100, 48000, 64000, 88200, 96000, 192000, 0,
    )

    class Header internal constructor(
        val payloadSize: Int,
        val version: Int,
        val totalSamples: Long,
        val sampleIndex: Long,
        val sampleCount: Long,
        private val flags: Int,
    ) {
        val initial: Boolean get() = flags and 0x0800 != 0
        val final: Boolean get() = flags and 0x1000 != 0
        // False stereo uses one coded channel but still decodes to two channels.
        val channels: Int get() = if (flags and 4 != 0) 1 else 2
        val dsd: Boolean get() = flags < 0
        val integerBitDepth: Int?
            get() {
                // Hybrid, IEEE float and native DSD do not describe a lossless integer PCM stream.
                if (dsd || flags and (0x8 or 0x80) != 0) return null
                val storedBits = ((flags and 3) + 1) * 8
                val paddingBits = (flags ushr 13) and 31
                return (storedBits - paddingBits).takeIf { it > 0 }
            }
        val baseRate: Int get() = sampleRates[(flags ushr 23) and 15]

        fun continues(first: Header): Boolean = !initial && version == first.version &&
            sampleIndex == first.sampleIndex && sampleCount == first.sampleCount && dsd == first.dsd &&
            baseRate == first.baseRate
    }

    class Metadata internal constructor(
        val channels: Int? = null,
        val customRate: Int? = null,
        val dsdShift: Int? = null,
    ) {
        fun merge(next: Metadata): Metadata = Metadata(
            channels ?: next.channels, customRate ?: next.customRate, dsdShift ?: next.dsdShift,
        )

        fun decoderRate(header: Header): Int? {
            val base = header.baseRate.takeIf { it > 0 } ?: customRate ?: return null
            val shift = if (header.dsd) dsdShift ?: return null else 0
            return (base.toLong() shl shift).takeIf { it in 1..Int.MAX_VALUE }?.toInt()
        }
    }

    fun readHeader(bytes: ByteArray): Header? {
        if (bytes.size < HEADER_SIZE) return null
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        if (bb.int != 0x6b707677) return null
        val size = bb.int
        val version = bb.short.toInt() and 0xffff
        if (size !in 24..MAX_BLOCK_BYTES || size and 1 != 0 || version !in 0x402..0x410) return null
        val indexHigh = bb.get().toLong() and 255L
        val totalHigh = bb.get().toLong() and 255L
        val totalLow = bb.int.toLong() and 0xffff_ffffL
        val total = if (totalLow == 0xffff_ffffL) -1 else totalLow + totalHigh * 0xffff_ffffL
        val index = (bb.int.toLong() and 0xffff_ffffL) or (indexHigh shl 32)
        return Header(size - 24, version, total, index, bb.int.toLong() and 0xffff_ffffL, bb.int)
    }

    fun readMetadata(payload: ByteArray): Metadata = readMetadata(payload, 0, payload.size)

    fun readMetadata(payload: ByteArray, start: Int, limit: Int): Metadata {
        require(start in 0..limit && limit <= payload.size)
        fun u8(offset: Int) = payload[offset].toInt() and 255
        fun le(offset: Int, count: Int): Int = (0 until count).sumOf { u8(offset + it) shl (it * 8) }
        var channels: Int? = null
        var customRate: Int? = null
        var shift: Int? = null
        var offset = start
        while (limit - offset >= 2) {
            val id = u8(offset++)
            val sizeField = if (id and 0x80 != 0) 3 else 1
            if (sizeField > limit - offset) break
            val paddedSize = le(offset, sizeField) * 2
            offset += sizeField
            val size = paddedSize - if (id and 0x40 != 0) 1 else 0
            if (size < 0 || paddedSize > limit - offset) break
            when (id and 0x3f) {
                0x0d -> channels = when (size) {
                    in 1..5 -> u8(offset).takeIf { it > 0 }
                    6, 7 -> (u8(offset) or ((u8(offset + 2) and 15) shl 8)) + 1
                    else -> channels
                }
                0x0e -> if (size >= 2) shift = u8(offset).takeIf { it <= 30 }
                0x27 -> if (size == 3 || size == 4) customRate = le(offset, size).takeIf { it > 0 }
            }
            offset += paddedSize
        }
        return Metadata(channels, customRate, shift)
    }
}
