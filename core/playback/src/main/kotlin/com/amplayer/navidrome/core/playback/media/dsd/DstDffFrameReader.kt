package com.amplayer.navidrome.core.playback.media.dsd

import androidx.media3.common.ParserException
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.SeekPoint
import com.amplayer.navidrome.core.mediacontainer.DstDecodeException
import com.amplayer.navidrome.core.mediacontainer.DstFrameDecoder
import com.amplayer.navidrome.core.playback.media.dsd.DsdFormatSupport.durationUs
import com.amplayer.navidrome.core.playback.media.dsd.DsdFormatSupport.frameTimeUs
import java.io.EOFException
import java.nio.ByteBuffer
import java.nio.ByteOrder

internal data class DstFrameIndexEntry(
    val chunkHeaderOffset: Long,
    val length: Int,
)

internal data class DstDffMetadata(
    val numFrames: Long,
    val frameRateHz: Int,
    val bytesPerChannel: Int,
    val dstChunkStart: Long,
    val dstChunkEnd: Long,
    val firstFrameOffset: Long,
    val frameIndex: List<DstFrameIndexEntry>?,
)

/**
 * Stateful DSDIFF (`FRM8`/`DSD ` + `DST `) reader & seeker that parses `FRTE`, `DSTF`, optional
 * `DSTC`, and optional `DSTI` chunks and decompresses 1/75s MPEG-4 DST frames into interleaved
 * MSB-first raw DSD bytes for [DsdExtractor].
 */
@UnstableApi
internal class DstDffFrameReader(
    val metadata: DstDffMetadata,
    private val sourceChannels: Int,
) {
    private val decoder = DstFrameDecoder()
    private val chunkHdr = ByteArray(12)
    private val chunkBb = ByteBuffer.wrap(chunkHdr).order(ByteOrder.BIG_ENDIAN)
    private var compressedBuf = ByteArray(16 * 1024)
    private val decodedFrameBytes = metadata.bytesPerChannel * sourceChannels
    private val decodedFrameBuf = ByteArray(decodedFrameBytes)
    private var decodedReadPos: Int = decodedFrameBytes
    private var decodedValidLen: Int = 0
    private var currentDstFrame: Long = 0L
    private var pendingSkipDstFrames: Long = 0L

    /**
     * Reads decoded interleaved raw DSD bytes into [dest] (up to [maxBytes], aligned to
     * [alignmentBytes]). Returns `0` on end of stream.
     */
    fun readDecodedBytes(
        input: ExtractorInput,
        dest: ByteArray,
        maxBytes: Int,
        alignmentBytes: Int,
    ): Int {
        if (pendingSkipDstFrames > 0L) {
            skipDstFrames(input, pendingSkipDstFrames)
            pendingSkipDstFrames = 0L
        }
        var written = 0
        val alignedMax = (maxBytes / alignmentBytes) * alignmentBytes
        if (alignedMax <= 0) return 0

        while (written < alignedMax) {
            val avail = decodedValidLen - decodedReadPos
            if (avail > 0) {
                val take = minOf(avail, alignedMax - written)
                decodedFrameBuf.copyInto(dest, written, decodedReadPos, decodedReadPos + take)
                decodedReadPos += take
                written += take
            } else {
                if (!decodeNextFrame(input)) break
            }
        }
        return (written / alignmentBytes) * alignmentBytes
    }

    /**
     * Prepares a seek to [targetPcmFrame] and returns the exact file byte offset to seek to
     * (using `DSTI` frame index when present, or linear frame-skip from `firstFrameOffset`).
     */
    fun prepareSeek(
        targetPcmFrame: Long,
        decimationBytesPerSample: Int,
    ): Pair<Long, Long> {
        decodedReadPos = 0
        decodedValidLen = 0
        val pcmFramesPerDstFrame = (metadata.bytesPerChannel / decimationBytesPerSample).coerceAtLeast(1)
        val targetDstFrame = (targetPcmFrame / pcmFramesPerDstFrame.toLong())
            .coerceIn(0L, (metadata.numFrames - 1L).coerceAtLeast(0L))
        val alignedPcmFrame = targetDstFrame * pcmFramesPerDstFrame.toLong()
        currentDstFrame = targetDstFrame

        val index = metadata.frameIndex
        if (index != null && targetDstFrame < index.size.toLong()) {
            pendingSkipDstFrames = 0L
            return alignedPcmFrame to index[targetDstFrame.toInt()].chunkHeaderOffset
        }
        pendingSkipDstFrames = targetDstFrame
        return alignedPcmFrame to metadata.firstFrameOffset
    }

    private fun skipDstFrames(input: ExtractorInput, count: Long) {
        var skipped = 0L
        while (skipped < count && input.position + 12L <= metadata.dstChunkEnd) {
            input.readFully(chunkHdr, 0, 12)
            val id = chunkBb.getInt(0)
            val size = chunkBb.getLong(4)
            if (size < 0L || size > metadata.dstChunkEnd - input.position) {
                throw malformed("Corrupted DST sub-chunk size $size while seeking")
            }
            val totalSkip = size + if ((size and 1L) != 0L && input.position + size < metadata.dstChunkEnd) 1L else 0L
            skipExact(input, totalSkip)
            if (id == DSTF_MAGIC) {
                skipped++
            }
        }
    }

    private fun decodeNextFrame(input: ExtractorInput): Boolean {
        if (currentDstFrame >= metadata.numFrames) return false
        while (input.position + 12L <= metadata.dstChunkEnd) {
            try {
                input.readFully(chunkHdr, 0, 12)
            } catch (_: EOFException) {
                return false
            }
            val id = chunkBb.getInt(0)
            val size = chunkBb.getLong(4)
            if (size < 0L || size > metadata.dstChunkEnd - input.position) {
                throw malformed("Truncated DST sub-chunk (size=$size)")
            }
            val padded = (size and 1L) != 0L && input.position + size < metadata.dstChunkEnd
            if (id != DSTF_MAGIC) {
                // Skip optional DSTC (CRC) or unknown sub-chunks cleanly.
                skipExact(input, size + if (padded) 1L else 0L)
                continue
            }
            if (size == 0L || size > DstFrameDecoder.MAX_DST_FRAME_BYTES.toLong()) {
                throw malformed("Invalid DSTF frame size: $size")
            }
            val frameLen = size.toInt()
            if (compressedBuf.size < frameLen) {
                compressedBuf = ByteArray(frameLen)
            }
            try {
                input.readFully(compressedBuf, 0, frameLen)
                if (padded) input.skipFully(1)
            } catch (eof: EOFException) {
                throw malformed("Truncated DSTF frame payload", eof)
            }
            try {
                decodedValidLen = decoder.decodeFrameInto(
                    frameData = compressedBuf,
                    channelCount = sourceChannels,
                    output = decodedFrameBuf,
                    bytesPerChannel = metadata.bytesPerChannel,
                    inputOffset = 0,
                    inputLength = frameLen,
                    outputOffset = 0,
                )
            } catch (ex: DstDecodeException) {
                throw malformed("Corrupted DST frame #$currentDstFrame: ${ex.message}", ex)
            }
            decodedReadPos = 0
            currentDstFrame++
            return true
        }
        return false
    }

    class DstSeekMap(
        private val info: DsdExtractor.DsdHeaderInfo,
        private val metadata: DstDffMetadata,
    ) : SeekMap {
        override fun isSeekable(): Boolean = true
        override fun getDurationUs(): Long = info.durationUs()
        override fun getSeekPoints(timeUs: Long): SeekMap.SeekPoints {
            val clamped = timeUs.coerceIn(0L, info.durationUs())
            val pcmFramesPerDstFrame = (metadata.bytesPerChannel / info.decimationBytesPerSample).coerceAtLeast(1)
            val rawPcmFrame = (clamped / 1_000_000L) * info.pcmSampleRateHz +
                ((clamped % 1_000_000L) * info.pcmSampleRateHz) / 1_000_000L
            val dstFrame = (rawPcmFrame / pcmFramesPerDstFrame.toLong())
                .coerceIn(0L, (metadata.numFrames - 1L).coerceAtLeast(0L))
            val alignedPcmFrame = dstFrame * pcmFramesPerDstFrame.toLong()
            val bytePos = metadata.frameIndex
                ?.getOrNull(dstFrame.toInt())
                ?.chunkHeaderOffset
                ?: metadata.firstFrameOffset
            return SeekMap.SeekPoints(SeekPoint(info.frameTimeUs(alignedPcmFrame), bytePos))
        }
    }

    companion object {
        private const val FRTE_MAGIC = 0x46525445 // "FRTE"
        private const val DSTF_MAGIC = 0x44535446 // "DSTF"
        private const val DSTI_MAGIC = 0x44535449 // "DSTI"
        private const val MAX_DSTI_ENTRIES = 500_000

        fun parseMetadata(
            input: ExtractorInput,
            formEnd: Long,
            dstChunkStart: Long,
            dstChunkEnd: Long,
            dsdRateHz: Int,
            channels: Int,
            initialDstiEntries: List<Pair<Long, Int>>? = null,
        ): DstDffMetadata {
            val hdr = ByteArray(12)
            val bb = ByteBuffer.wrap(hdr).order(ByteOrder.BIG_ENDIAN)
            var numFrames = 0L
            var frameRate = 0
            var firstFrameOffset = -1L

            if (input.position != dstChunkStart) {
                throw malformed("DST chunk position mismatch")
            }

            // Read FRTE and locate first DSTF without reading the entire DST chunk payload.
            var scannedSubChunks = 0
            while (scannedSubChunks < 16 && input.position + 12L <= dstChunkEnd) {
                scannedSubChunks++
                val subStart = input.position
                input.readFully(hdr, 0, 12)
                val subId = bb.getInt(0)
                val subSize = bb.getLong(4)
                if (subSize < 0L || subSize > dstChunkEnd - input.position) {
                    throw malformed("Invalid DST sub-chunk size: $subSize")
                }
                when (subId) {
                    FRTE_MAGIC -> {
                        if (subSize < 6L) throw malformed("Truncated DST FRTE chunk")
                        val frteBuf = ByteArray(6)
                        input.readFully(frteBuf, 0, 6)
                        val fb = ByteBuffer.wrap(frteBuf).order(ByteOrder.BIG_ENDIAN)
                        numFrames = fb.getInt(0).toLong() and 0xFFFF_FFFFL
                        frameRate = fb.getShort(4).toInt() and 0xFFFF
                        if (subSize > 6L) skipExact(input, subSize - 6L)
                        if ((subSize and 1L) != 0L && input.position < dstChunkEnd) skipExact(input, 1L)
                    }
                    DSTF_MAGIC -> {
                        firstFrameOffset = subStart
                        break
                    }
                    else -> {
                        val padded = (subSize and 1L) != 0L && input.position + subSize < dstChunkEnd
                        skipExact(input, subSize + if (padded) 1L else 0L)
                    }
                }
            }

            if (numFrames <= 0L || frameRate <= 0 || firstFrameOffset < 0L) {
                throw malformed("Missing FRTE or DSTF frames inside DFF DST chunk")
            }
            val bytesPerCh = try {
                DstFrameDecoder.bytesPerChannelForRate(dsdRateHz, frameRate)
            } catch (ex: DstDecodeException) {
                throw malformed("Invalid DST frame geometry: ${ex.message}", ex)
            }

            // Probe trailing DSTI chunk if already provided or if small enough to scan cheaply.
            var rawDsti = initialDstiEntries
            val totalLen = input.length.takeIf { it > 0L } ?: formEnd
            val remainingAfterDst = minOf(formEnd, totalLen) - dstChunkEnd
            if (rawDsti == null && remainingAfterDst >= 12L && dstChunkEnd - input.position <= 4L * 1024L * 1024L) {
                // Only scan forward to trailing DSTI when DST chunk is small (avoids multi-GB forward skip on open).
                val paddedDst = if (((dstChunkEnd - dstChunkStart) and 1L) != 0L) 1L else 0L
                val afterDstPos = dstChunkEnd + paddedDst
                if (afterDstPos >= input.position && afterDstPos + 12L <= minOf(formEnd, totalLen)) {
                    skipExact(input, afterDstPos - input.position)
                    rawDsti = scanTrailingDsti(input, minOf(formEnd, totalLen))
                }
            }

            val normalizedIndex = normalizeDstiEntries(rawDsti, firstFrameOffset, dstChunkEnd)
            return DstDffMetadata(
                numFrames = numFrames,
                frameRateHz = frameRate,
                bytesPerChannel = bytesPerCh,
                dstChunkStart = dstChunkStart,
                dstChunkEnd = dstChunkEnd,
                firstFrameOffset = firstFrameOffset,
                frameIndex = normalizedIndex,
            )
        }

        fun parseDstiChunk(input: ExtractorInput, chunkSize: Long): List<Pair<Long, Int>>? {
            if (chunkSize < 12L || chunkSize % 12L != 0L) {
                skipExact(input, chunkSize)
                return null
            }
            val count = (chunkSize / 12L).toInt()
            if (count <= 0 || count > MAX_DSTI_ENTRIES) {
                skipExact(input, chunkSize)
                return null
            }
            val bytes = ByteArray(chunkSize.toInt())
            input.readFully(bytes, 0, bytes.size)
            val bb = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
            return List(count) { i ->
                val off = bb.getLong(i * 12)
                val len = bb.getInt(i * 12 + 8)
                off to len
            }
        }

        private fun scanTrailingDsti(input: ExtractorInput, limit: Long): List<Pair<Long, Int>>? {
            val hdr = ByteArray(12)
            val bb = ByteBuffer.wrap(hdr).order(ByteOrder.BIG_ENDIAN)
            var chunks = 0
            while (chunks++ < 32 && input.position + 12L <= limit) {
                input.readFully(hdr, 0, 12)
                val id = bb.getInt(0)
                val size = bb.getLong(4)
                if (size < 0L || size > limit - input.position) break
                val padded = (size and 1L) != 0L && input.position + size < limit
                if (id == DSTI_MAGIC) {
                    val entries = parseDstiChunk(input, size)
                    if (padded) skipExact(input, 1L)
                    return entries
                }
                skipExact(input, size + if (padded) 1L else 0L)
            }
            return null
        }

        private fun normalizeDstiEntries(
            rawEntries: List<Pair<Long, Int>>?,
            firstFrameOffset: Long,
            dstChunkEnd: Long,
        ): List<DstFrameIndexEntry>? {
            if (rawEntries.isNullOrEmpty()) return null
            val firstOffset = rawEntries[0].first
            // Philips DSDIFF 1.5 points DSTI offsets to the DSTF payload (header + 12);
            // tolerate encoders that store the DSTF header offset directly.
            val headerDelta = when (firstOffset) {
                firstFrameOffset + 12L -> -12L
                firstFrameOffset -> 0L
                else -> return null
            }
            val out = ArrayList<DstFrameIndexEntry>(rawEntries.size)
            for ((off, len) in rawEntries) {
                val hdrOff = off + headerDelta
                if (hdrOff < firstFrameOffset || hdrOff >= dstChunkEnd || len <= 0) return null
                out += DstFrameIndexEntry(hdrOff, len)
            }
            return out
        }

        private fun skipExact(input: ExtractorInput, count: Long) {
            var remaining = count
            while (remaining > 0L) {
                val step = minOf(remaining, Int.MAX_VALUE.toLong()).toInt()
                input.skipFully(step)
                remaining -= step
            }
        }

        private fun malformed(message: String, cause: Throwable? = null): ParserException =
            ParserException.createForMalformedContainer(
                message,
                DsdMalformedContainerException(message, cause),
            )
    }
}
