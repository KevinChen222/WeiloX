package com.amplayer.navidrome.core.playback.usb

import com.amplayer.navidrome.core.playback.media.dsd.DopEncapsulator
import java.nio.ByteBuffer

data class DopUnwrapResult(
    val valid: Boolean,
    val dsdBytesPerChannelInterleaved: ByteArray = ByteArray(0),
    val errorReason: String? = null,
)

/**
 * Bit-exact Native DSD (32-bit BE / LE interleaved) packer and DoP v1.1 marker validator/unwrapper.
 *
 * Native DSD USB `U32_BE` packs 4 chronological MSB-first DSD bytes `[b0, b1, b2, b3]` per channel
 * in wire order `[b0, b1, b2, b3]`; `U32_LE` writes `[b3, b2, b1, b0]`.
 *
 * Stateful streaming repacking (`repackDopToNative32`) converts DoP frames into Native DSD frames
 * (2 DoP frames -> 1 32-bit Native DSD frame) while verifying strict `0x05`/`0xFA` marker alternation
 * and clearing all buffered state on [reset] so residual DSD/DoP bytes never bleed across seeks or tracks.
 */
class UsbNativeDsdPacker(
    private val bigEndian: Boolean = true,
) {
    private var hasPendingDopFrame: Boolean = false
    private var pendingChannelCount: Int = 0
    private var pendingBytes: ByteArray = ByteArray(0)
    private var expectedOddMarker: Boolean? = null

    fun reset() {
        hasPendingDopFrame = false
        pendingChannelCount = 0
        pendingBytes.fill(0)
        expectedOddMarker = null
    }

    /**
     * Converts a DoP v1.1 integer PCM buffer (24-bit packed LE or 32-bit LE) into Native DSD
     * 32-bit BE/LE frames. Returns the number of output bytes written, or `-1` if any DoP marker
     * fails integrity verification (fail-closed).
     */
    fun repackDopToNative32(
        dopBytes: ByteArray,
        offset: Int,
        length: Int,
        channels: Int,
        bytesPerDopSample: Int,
        outBytes: ByteArray,
        outOffset: Int = 0,
    ): Int {
        if (channels <= 0 || (bytesPerDopSample != 3 && bytesPerDopSample != 4)) return -1
        val dopFrameBytes = channels * bytesPerDopSample
        if (length == 0) return 0
        if (length < 0 || offset < 0 || offset + length > dopBytes.size || length % dopFrameBytes != 0) {
            return -1
        }
        if (pendingChannelCount != channels) {
            hasPendingDopFrame = false
            pendingChannelCount = channels
            pendingBytes = ByteArray(channels * 2)
        }

        val frameCount = length / dopFrameBytes
        var outCursor = outOffset
        val lsbSkip = if (bytesPerDopSample == 4) 1 else 0

        for (f in 0 until frameCount) {
            val frameBase = offset + f * dopFrameBytes
            val firstMarker = dopBytes[frameBase + lsbSkip + 2]
            val isOdd = when (firstMarker) {
                DopEncapsulator.MARKER_EVEN -> false
                DopEncapsulator.MARKER_ODD -> true
                else -> return -1
            }
            val expected = expectedOddMarker
            if (expected != null && isOdd != expected) {
                return -1
            }
            expectedOddMarker = !isOdd

            // Verify all channels in the frame share the exact same DoP marker.
            for (ch in 1 until channels) {
                val marker = dopBytes[frameBase + ch * bytesPerDopSample + lsbSkip + 2]
                if (marker != firstMarker) return -1
            }

            if (!hasPendingDopFrame) {
                for (ch in 0 until channels) {
                    val sampleBase = frameBase + ch * bytesPerDopSample + lsbSkip
                    // DoP LE layout: [newerMsb, olderMsb, marker] -> chronological [olderMsb, newerMsb]
                    pendingBytes[ch * 2] = dopBytes[sampleBase + 1]
                    pendingBytes[ch * 2 + 1] = dopBytes[sampleBase]
                }
                hasPendingDopFrame = true
            } else {
                val neededOut = channels * 4
                if (outCursor + neededOut > outBytes.size) return -1
                for (ch in 0 until channels) {
                    val sampleBase = frameBase + ch * bytesPerDopSample + lsbSkip
                    val b0 = pendingBytes[ch * 2]
                    val b1 = pendingBytes[ch * 2 + 1]
                    val b2 = dopBytes[sampleBase + 1]
                    val b3 = dopBytes[sampleBase]
                    if (bigEndian) {
                        outBytes[outCursor++] = b0
                        outBytes[outCursor++] = b1
                        outBytes[outCursor++] = b2
                        outBytes[outCursor++] = b3
                    } else {
                        outBytes[outCursor++] = b3
                        outBytes[outCursor++] = b2
                        outBytes[outCursor++] = b1
                        outBytes[outCursor++] = b0
                    }
                }
                hasPendingDopFrame = false
            }
        }
        return outCursor - outOffset
    }

    companion object {
        const val DSD_SILENCE_BYTE: Byte = 0x69

        private val BIT_REVERSE_TABLE = ByteArray(256) { value ->
            var b = value
            var rev = 0
            repeat(8) {
                rev = (rev shl 1) or (b and 1)
                b = b ushr 1
            }
            rev.toByte()
        }

        fun normalizeDsdByte(raw: Byte, lsbFirst: Boolean): Byte =
            if (lsbFirst) BIT_REVERSE_TABLE[raw.toInt() and 0xFF] else raw

        /**
         * Packs planar DSD blocks (e.g. DSF) directly into 32-bit Native DSD frames.
         * Consumes `nativeFrames * 4` DSD bytes per channel starting at `offsetInChannel`.
         */
        fun packPlanarToNative32(
            dsdBytes: ByteArray,
            channelStride: Int,
            offsetInChannel: Int,
            nativeFrames: Int,
            channels: Int,
            lsbFirst: Boolean,
            bigEndian: Boolean,
            outBuffer: ByteBuffer,
        ) {
            for (f in 0 until nativeFrames) {
                val chOff = offsetInChannel + f * 4
                for (ch in 0 until channels) {
                    val base = ch * channelStride + chOff
                    val b0 = normalizeDsdByte(dsdBytes[base], lsbFirst)
                    val b1 = normalizeDsdByte(dsdBytes[base + 1], lsbFirst)
                    val b2 = normalizeDsdByte(dsdBytes[base + 2], lsbFirst)
                    val b3 = normalizeDsdByte(dsdBytes[base + 3], lsbFirst)
                    writeNativeWord(outBuffer, b0, b1, b2, b3, bigEndian)
                }
            }
        }

        /**
         * Packs byte-interleaved DSD frames (e.g. DFF) directly into 32-bit Native DSD frames.
         * Consumes `nativeFrames * 4 * channels` DSD bytes starting at `offset`.
         */
        fun packInterleavedToNative32(
            dsdBytes: ByteArray,
            offset: Int,
            nativeFrames: Int,
            channels: Int,
            lsbFirst: Boolean,
            bigEndian: Boolean,
            outBuffer: ByteBuffer,
        ) {
            val groupBytes = channels * 4
            for (f in 0 until nativeFrames) {
                val frameBase = offset + f * groupBytes
                for (ch in 0 until channels) {
                    val b0 = normalizeDsdByte(dsdBytes[frameBase + ch], lsbFirst)
                    val b1 = normalizeDsdByte(dsdBytes[frameBase + channels + ch], lsbFirst)
                    val b2 = normalizeDsdByte(dsdBytes[frameBase + channels * 2 + ch], lsbFirst)
                    val b3 = normalizeDsdByte(dsdBytes[frameBase + channels * 3 + ch], lsbFirst)
                    writeNativeWord(outBuffer, b0, b1, b2, b3, bigEndian)
                }
            }
        }

        /**
         * Unwraps 32-bit Native DSD frames back to chronological byte-interleaved MSB-first DSD
         * bytes (`[ch0_b0, ch1_b0, ch0_b1, ch1_b1, ...]`) for bit-exact verification.
         */
        fun unwrapNative32ToDsdBytes(
            nativeBytes: ByteArray,
            offset: Int = 0,
            length: Int = nativeBytes.size - offset,
            channels: Int,
            bigEndian: Boolean,
        ): ByteArray {
            val frameBytes = channels * 4
            require(channels > 0 && length >= 0 && length % frameBytes == 0) {
                "Invalid native DSD slice length=$length for channels=$channels"
            }
            val nativeFrames = length / frameBytes
            val out = ByteArray(length)
            for (f in 0 until nativeFrames) {
                val inBase = offset + f * frameBytes
                val outBase = f * frameBytes
                for (ch in 0 until channels) {
                    val wBase = inBase + ch * 4
                    val b0 = if (bigEndian) nativeBytes[wBase] else nativeBytes[wBase + 3]
                    val b1 = if (bigEndian) nativeBytes[wBase + 1] else nativeBytes[wBase + 2]
                    val b2 = if (bigEndian) nativeBytes[wBase + 2] else nativeBytes[wBase + 1]
                    val b3 = if (bigEndian) nativeBytes[wBase + 3] else nativeBytes[wBase]
                    out[outBase + ch] = b0
                    out[outBase + channels + ch] = b1
                    out[outBase + channels * 2 + ch] = b2
                    out[outBase + channels * 3 + ch] = b3
                }
            }
            return out
        }

        /**
         * Validates alternating DoP v1.1 markers (`0x05` / `0xFA`) and extracts the exact underlying
         * chronological MSB-first byte-interleaved DSD stream.
         */
        fun unwrapDopToDsdBytes(
            dopBytes: ByteArray,
            offset: Int = 0,
            length: Int = dopBytes.size - offset,
            channels: Int,
            bytesPerSample: Int,
        ): DopUnwrapResult {
            if (channels <= 0 || (bytesPerSample != 3 && bytesPerSample != 4)) {
                return DopUnwrapResult(valid = false, errorReason = "Unsupported DoP sample width")
            }
            val frameBytes = channels * bytesPerSample
            if (length < 0 || offset < 0 || offset + length > dopBytes.size || length % frameBytes != 0) {
                return DopUnwrapResult(valid = false, errorReason = "Unaligned DoP frame slice")
            }
            val frames = length / frameBytes
            val out = ByteArray(frames * channels * 2)
            val lsbSkip = if (bytesPerSample == 4) 1 else 0
            var expectedOdd: Boolean? = null

            for (f in 0 until frames) {
                val frameBase = offset + f * frameBytes
                val marker = dopBytes[frameBase + lsbSkip + 2]
                val isOdd = when (marker) {
                    DopEncapsulator.MARKER_EVEN -> false
                    DopEncapsulator.MARKER_ODD -> true
                    else -> return DopUnwrapResult(
                        valid = false,
                        errorReason = "Invalid DoP marker 0x${(marker.toInt() and 0xFF).toString(16)} at frame $f",
                    )
                }
                if (expectedOdd != null && isOdd != expectedOdd) {
                    return DopUnwrapResult(
                        valid = false,
                        errorReason = "Non-alternating DoP marker at frame $f",
                    )
                }
                expectedOdd = !isOdd

                val outBase = f * channels * 2
                for (ch in 0 until channels) {
                    val sampleBase = frameBase + ch * bytesPerSample + lsbSkip
                    if (dopBytes[sampleBase + 2] != marker) {
                        return DopUnwrapResult(
                            valid = false,
                            errorReason = "Channel marker mismatch at frame $f channel $ch",
                        )
                    }
                    out[outBase + ch] = dopBytes[sampleBase + 1]
                    out[outBase + channels + ch] = dopBytes[sampleBase]
                }
            }
            return DopUnwrapResult(valid = true, dsdBytesPerChannelInterleaved = out)
        }

        fun createNativeDsdSilence(nativeFrames: Int, channels: Int): ByteArray =
            ByteArray(nativeFrames * channels * 4) { DSD_SILENCE_BYTE }

        fun createDopSilence(dopFrames: Int, channels: Int, bytesPerSample: Int): ByteArray {
            require(bytesPerSample == 3 || bytesPerSample == 4)
            val out = ByteArray(dopFrames * channels * bytesPerSample)
            var pos = 0
            for (f in 0 until dopFrames) {
                val marker = if (f % 2 == 0) DopEncapsulator.MARKER_EVEN else DopEncapsulator.MARKER_ODD
                for (ch in 0 until channels) {
                    if (bytesPerSample == 4) out[pos++] = 0x00
                    out[pos++] = DSD_SILENCE_BYTE
                    out[pos++] = DSD_SILENCE_BYTE
                    out[pos++] = marker
                }
            }
            return out
        }

        private fun writeNativeWord(
            outBuffer: ByteBuffer,
            b0: Byte,
            b1: Byte,
            b2: Byte,
            b3: Byte,
            bigEndian: Boolean,
        ) {
            if (bigEndian) {
                outBuffer.put(b0)
                outBuffer.put(b1)
                outBuffer.put(b2)
                outBuffer.put(b3)
            } else {
                outBuffer.put(b3)
                outBuffer.put(b2)
                outBuffer.put(b1)
                outBuffer.put(b0)
            }
        }
    }
}
