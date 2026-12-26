package com.amplayer.navidrome.core.mediacontainer

import kotlin.math.abs

/**
 * Pure-Kotlin clean-room decoder for MPEG-4 DST (Direct Stream Transfer, ISO/IEC 14496-3
 * Subpart 10) audio frames.
 *
 * Supports both raw pass-through frames (`DSTCoded == 0`) and full arithmetic-coded FIR
 * prediction frames (`DSTCoded == 1`) with Rice/Golomb filter & probability table coding,
 * segmentation, table mapping, and `HalfProb` initialization across mono, stereo (2ch), and
 * multichannel (up to 6ch/8ch) layouts.
 *
 * Instances reuse internal LUT and history buffers across consecutive frames and are not
 * thread-safe; allocate one decoder per active playback stream.
 */
class DstFrameDecoder {

    private val ac = DstArithmeticDecoder()
    private val header = DstFrameHeaderState()

    private val histLo = LongArray(MAX_CHANNELS)
    private val histHi = LongArray(MAX_CHANNELS)
    private val fSegIndex = IntArray(MAX_CHANNELS)
    private val fSegEndBit = IntArray(MAX_CHANNELS)
    private val pSegIndex = IntArray(MAX_CHANNELS)
    private val pSegEndBit = IntArray(MAX_CHANNELS)
    private val activeFilter = IntArray(MAX_CHANNELS)
    private val activePtable = IntArray(MAX_CHANNELS)

    /**
     * Decodes a single DST frame from [frameData] into a newly allocated byte-interleaved
     * MSB-first raw DSD array of size `bytesPerChannel * channelCount`.
     */
    fun decodeFrame(
        frameData: ByteArray,
        channelCount: Int,
        bytesPerChannel: Int = DSD64_BYTES_PER_CHANNEL,
        offset: Int = 0,
        length: Int = frameData.size - offset,
    ): ByteArray {
        val output = ByteArray(validateFrameDimensions(channelCount, bytesPerChannel))
        decodeFrameInto(
            frameData = frameData,
            channelCount = channelCount,
            output = output,
            bytesPerChannel = bytesPerChannel,
            inputOffset = offset,
            inputLength = length,
            outputOffset = 0,
        )
        return output
    }

    /**
     * Decodes a single DST frame into [output] starting at [outputOffset] in byte-interleaved
     * MSB-first order (`[ch0_b0, ch1_b0, ..., chN_b0, ch0_b1, ...]`) and returns the number
     * of raw DSD bytes written (`bytesPerChannel * channelCount`).
     */
    fun decodeFrameInto(
        frameData: ByteArray,
        channelCount: Int,
        output: ByteArray,
        bytesPerChannel: Int = DSD64_BYTES_PER_CHANNEL,
        inputOffset: Int = 0,
        inputLength: Int = frameData.size - inputOffset,
        outputOffset: Int = 0,
    ): Int {
        val totalOutputBytes = validateFrameDimensions(channelCount, bytesPerChannel)
        if (outputOffset < 0 || outputOffset + totalOutputBytes > output.size) {
            throw DstDecodeException("DST output buffer too small: need $totalOutputBytes bytes at $outputOffset")
        }
        if (inputLength < 1 || inputOffset < 0 || inputOffset + inputLength > frameData.size) {
            throw DstDecodeException("DST frame slice invalid: offset=$inputOffset length=$inputLength")
        }

        val reader = DstBitstreamReader(frameData, inputOffset, inputLength)
        if (reader.readBit() == 0) {
            decodeRawFrame(frameData, inputOffset, inputLength, output, outputOffset, totalOutputBytes)
            return totalOutputBytes
        }

        DstFrameHeaderParser.parseCodedHeader(reader, channelCount, bytesPerChannel * 8, header)
        ac.init(reader, header.filterCoefs[0][0])

        if (header.isSingleSegment(channelCount)) {
            decodeSingleSegmentBody(channelCount, bytesPerChannel, output, outputOffset)
        } else {
            decodeMultiSegmentBody(channelCount, bytesPerChannel, output, outputOffset)
        }
        return totalOutputBytes
    }

    private fun decodeRawFrame(
        frameData: ByteArray,
        inputOffset: Int,
        inputLength: Int,
        output: ByteArray,
        outputOffset: Int,
        totalOutputBytes: Int,
    ) {
        // ISO/IEC 14496-3 Subpart 10 §10.5.1: DSTCoded=0 (1 bit), DSTXBit (1 bit), 6 reserved zero bits.
        val headerByte = frameData[inputOffset].toInt() and 0xFF
        if ((headerByte and 0x3F) != 0) {
            throw DstDecodeException("Invalid DST uncompressed frame header byte: 0x${headerByte.toString(16)}")
        }
        if (inputLength - 1 < totalOutputBytes) {
            throw DstDecodeException(
                "Truncated uncompressed DST frame: have ${inputLength - 1} bytes, need $totalOutputBytes",
            )
        }
        frameData.copyInto(
            destination = output,
            destinationOffset = outputOffset,
            startIndex = inputOffset + 1,
            endIndex = inputOffset + 1 + totalOutputBytes,
        )
    }

    private fun decodeSingleSegmentBody(
        channelCount: Int,
        bytesPerChannel: Int,
        output: ByteArray,
        outputOffset: Int,
    ) {
        for (ch in 0 until channelCount) {
            histLo[ch] = INIT_HISTORY_BITS
            histHi[ch] = INIT_HISTORY_BITS
            activeFilter[ch] = header.fMap[ch][0]
            activePtable[ch] = header.pMap[ch][0]
        }

        val chAccum = IntArray(channelCount)
        var bitIdx = 0
        for (byteIdx in 0 until bytesPerChannel) {
            for (ch in 0 until channelCount) chAccum[ch] = 0
            for (bitInByte in 0 until 8) {
                for (ch in 0 until channelCount) {
                    val prediction = evaluateFilter(ch, activeFilter[ch])
                    val prob = if (bitIdx < header.halfProbBits[ch]) {
                        DstArithmeticDecoder.HALF_PROBABILITY
                    } else {
                        val ptIdx = activePtable[ch]
                        val idx = (abs(prediction) ushr 3).coerceAtMost(header.ptableLens[ptIdx] - 1)
                        header.ptables[ptIdx][idx]
                    }
                    val actualBit = ac.decodeBit(prob) xor (if (prediction >= 0) 1 else 0)
                    pushHistoryBit(ch, actualBit)
                    chAccum[ch] = (chAccum[ch] shl 1) or actualBit
                }
                bitIdx++
            }
            val rowOffset = outputOffset + byteIdx * channelCount
            for (ch in 0 until channelCount) {
                output[rowOffset + ch] = chAccum[ch].toByte()
            }
        }
    }

    private fun decodeMultiSegmentBody(
        channelCount: Int,
        bytesPerChannel: Int,
        output: ByteArray,
        outputOffset: Int,
    ) {
        for (ch in 0 until channelCount) {
            histLo[ch] = INIT_HISTORY_BITS
            histHi[ch] = INIT_HISTORY_BITS
            fSegIndex[ch] = 0
            fSegEndBit[ch] = header.fSegLengths[ch][0]
            pSegIndex[ch] = 0
            pSegEndBit[ch] = header.pSegLengths[ch][0]
            activeFilter[ch] = header.fMap[ch][0]
            activePtable[ch] = header.pMap[ch][0]
        }

        val chAccum = IntArray(channelCount)
        var bitIdx = 0
        for (byteIdx in 0 until bytesPerChannel) {
            for (ch in 0 until channelCount) chAccum[ch] = 0
            for (bitInByte in 0 until 8) {
                for (ch in 0 until channelCount) {
                    if (bitIdx >= fSegEndBit[ch] && fSegIndex[ch] + 1 < header.fSegCounts[ch]) {
                        val nextF = fSegIndex[ch] + 1
                        fSegIndex[ch] = nextF
                        fSegEndBit[ch] += header.fSegLengths[ch][nextF]
                        activeFilter[ch] = header.fMap[ch][nextF]
                    }
                    if (bitIdx >= pSegEndBit[ch] && pSegIndex[ch] + 1 < header.pSegCounts[ch]) {
                        val nextP = pSegIndex[ch] + 1
                        pSegIndex[ch] = nextP
                        pSegEndBit[ch] += header.pSegLengths[ch][nextP]
                        activePtable[ch] = header.pMap[ch][nextP]
                    }
                    val prediction = evaluateFilter(ch, activeFilter[ch])
                    val prob = if (bitIdx < header.halfProbBits[ch]) {
                        DstArithmeticDecoder.HALF_PROBABILITY
                    } else {
                        val ptIdx = activePtable[ch]
                        val idx = (abs(prediction) ushr 3).coerceAtMost(header.ptableLens[ptIdx] - 1)
                        header.ptables[ptIdx][idx]
                    }
                    val actualBit = ac.decodeBit(prob) xor (if (prediction >= 0) 1 else 0)
                    pushHistoryBit(ch, actualBit)
                    chAccum[ch] = (chAccum[ch] shl 1) or actualBit
                }
                bitIdx++
            }
            val rowOffset = outputOffset + byteIdx * channelCount
            for (ch in 0 until channelCount) {
                output[rowOffset + ch] = chAccum[ch].toByte()
            }
        }
    }

    private fun evaluateFilter(ch: Int, filterIndex: Int): Int {
        val groups = header.filterByteGroups[filterIndex]
        val lut = header.filterLut[filterIndex]
        val lo = histLo[ch]
        var sum = 0
        val loGroups = if (groups < 8) groups else 8
        for (g in 0 until loGroups) {
            sum += lut[g][((lo ushr (g shl 3)).toInt() and 0xFF)].toInt()
        }
        if (groups > 8) {
            val hi = histHi[ch]
            for (g in 8 until groups) {
                sum += lut[g][((hi ushr ((g - 8) shl 3)).toInt() and 0xFF)].toInt()
            }
        }
        return sum
    }

    private fun pushHistoryBit(ch: Int, bit: Int) {
        val lo = histLo[ch]
        histHi[ch] = (histHi[ch] shl 1) or (lo ushr 63)
        histLo[ch] = (lo shl 1) or bit.toLong()
    }

    private fun validateFrameDimensions(channelCount: Int, bytesPerChannel: Int): Int {
        if (channelCount !in 1..MAX_CHANNELS) {
            throw DstDecodeException("Unsupported DST channel count: $channelCount")
        }
        if (bytesPerChannel !in 1..MAX_BYTES_PER_CHANNEL) {
            throw DstDecodeException("Unsupported DST frame bytesPerChannel: $bytesPerChannel")
        }
        return channelCount * bytesPerChannel
    }

    companion object {
        const val DSD64_BYTES_PER_CHANNEL: Int = 4_704
        const val MAX_DST_FRAME_BYTES: Int = DstBitstreamReader.MAX_DST_FRAME_BYTES
        const val MAX_CHANNELS: Int = 8
        const val MAX_BYTES_PER_CHANNEL: Int = 37_632 // Supports up to DSD512 @ 75 fps
        const val MAX_PRED_ORDER: Int = 128
        const val MAX_PTABLE_LEN: Int = 64
        const val MAX_TABLES: Int = 16

        // ISO/IEC 14496-3 Subpart 10 §10.5.7: 128-bit filter shift registers initialize to 0xAA bytes.
        private const val INIT_HISTORY_BITS: Long = -0x5555_5555_5555_5556L

        /** Computes exact raw DSD bytes per channel for a DST frame at [dsdSampleRateHz] and [frameRateHz]. */
        fun bytesPerChannelForRate(dsdSampleRateHz: Int, frameRateHz: Int = 75): Int {
            if (dsdSampleRateHz <= 0 || frameRateHz <= 0) {
                throw DstDecodeException("Invalid DST rate parameters: dsd=$dsdSampleRateHz frameRate=$frameRateHz")
            }
            val bitsPerCh = dsdSampleRateHz / frameRateHz
            if (bitsPerCh <= 0 || (dsdSampleRateHz % frameRateHz) != 0 || (bitsPerCh % 8) != 0) {
                throw DstDecodeException("Non-integral DST frame size for $dsdSampleRateHz Hz / $frameRateHz fps")
            }
            return bitsPerCh / 8
        }
    }
}
