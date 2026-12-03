package com.amplayer.navidrome.core.playback.media.ape

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.ParserException
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.SeekPoint
import androidx.media3.extractor.TrackOutput
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Progressive Monkey's Audio (`.ape`) Media3 [Extractor] parsing `MAC ` headers & seektable
 * and emitting FFmpeg-compatible APE packets (for both local and remote Subsonic streams).
 */
@UnstableApi
internal class ApeExtractor : Extractor {

    private data class ApeFrameEntry(
        val pos: Long,
        val size: Int,
        val nBlocks: Int,
        val skip: Int,
        val ptsSamples: Long,
    )

    private lateinit var output: ExtractorOutput
    private lateinit var track: TrackOutput

    private var frames: List<ApeFrameEntry> = emptyList()
    private var currentFrameIndex = 0
    private var sampleRateHz = 44_100
    private var totalSamples = 0L
    private var pendingSeekPos = -1L

    private val packet = ParsableByteArray()

    override fun sniff(input: ExtractorInput): Boolean = sniffApe(input)

    override fun init(output: ExtractorOutput) {
        this.output = output
        this.track = output.track(0, C.TRACK_TYPE_AUDIO)
    }

    override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int {
        if (frames.isEmpty()) {
            parseHeaderAndSeekTable(input)
            if (frames.isEmpty()) return Extractor.RESULT_END_OF_INPUT
        }

        if (pendingSeekPos >= 0L) {
            val target = pendingSeekPos
            pendingSeekPos = -1L
            if (input.position != target) {
                seekPosition.position = target
                return Extractor.RESULT_SEEK
            }
        }

        if (currentFrameIndex >= frames.size) {
            return Extractor.RESULT_END_OF_INPUT
        }

        val entry = frames[currentFrameIndex]
        if (input.position != entry.pos) {
            seekPosition.position = entry.pos
            return Extractor.RESULT_SEEK
        }

        val rawSize = entry.size
        if (rawSize <= 0 || rawSize > MAX_APE_FRAME_BYTES) {
            throw ParserException.createForMalformedContainer("Invalid APE frame size: $rawSize", null)
        }
        val pktSize = 8 + rawSize
        val bytes = ByteArray(pktSize)
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        bb.putInt(0, entry.nBlocks)
        bb.putInt(4, entry.skip)
        input.readFully(bytes, 8, rawSize)

        packet.reset(bytes, pktSize)
        track.sampleData(packet, pktSize)
        val ptsUs = (entry.ptsSamples * C.MICROS_PER_SECOND) / sampleRateHz.coerceAtLeast(1)
        track.sampleMetadata(ptsUs, C.BUFFER_FLAG_KEY_FRAME, pktSize, 0, null)
        currentFrameIndex++
        return Extractor.RESULT_CONTINUE
    }

    override fun seek(position: Long, timeUs: Long) {
        if (frames.isEmpty()) return
        val targetSample = (timeUs.coerceAtLeast(0L) * sampleRateHz) / C.MICROS_PER_SECOND
        var low = 0
        var high = frames.lastIndex
        var best = 0
        while (low <= high) {
            val mid = (low + high) ushr 1
            if (frames[mid].ptsSamples <= targetSample) {
                best = mid
                low = mid + 1
            } else {
                high = mid - 1
            }
        }
        currentFrameIndex = best
        pendingSeekPos = frames[best].pos
    }

    override fun release() = Unit

    private fun parseHeaderAndSeekTable(input: ExtractorInput) {
        val junkLen = skipOptionalId3v2(input)
        val prefix = ByteArray(8)
        input.readFully(prefix, 0, 8)
        val pbb = ByteBuffer.wrap(prefix).order(ByteOrder.LITTLE_ENDIAN)
        if (pbb.getInt(0) != MAC_MAGIC_LE) {
            throw ParserException.createForMalformedContainer("Invalid APE MAC header", null)
        }
        val fileVersion = pbb.getShort(4).toInt() and 0xFFFF

        val descriptorLen: Int
        val headerLen: Int
        val seekTableLen: Int
        val wavHeaderLen: Int
        val wavTailLen: Long
        val compressionType: Int
        val formatFlags: Int
        val blocksPerFrame: Int
        val finalFrameBlocks: Int
        val totalFrames: Int
        val bps: Int
        val channels: Int

        if (fileVersion >= 3980) {
            val descRest = ByteArray(44)
            input.readFully(descRest, 0, 44)
            val dbb = ByteBuffer.wrap(descRest).order(ByteOrder.LITTLE_ENDIAN)
            descriptorLen = dbb.getInt(0)
            headerLen = dbb.getInt(4)
            seekTableLen = dbb.getInt(8)
            wavHeaderLen = dbb.getInt(12)
            // skip audioDataLen (16), audioDataLenHigh (20), wavTailLen (24)
            wavTailLen = dbb.getInt(24).toLong() and 0xFFFF_FFFFL
            if (descriptorLen > 52) {
                skipExact(input, (descriptorLen - 52).toLong())
            }

            if (headerLen < 24) {
                throw ParserException.createForMalformedContainer("Incomplete APE header", null)
            }
            val hdrBytes = ByteArray(headerLen)
            input.readFully(hdrBytes, 0, headerLen)
            val hbb = ByteBuffer.wrap(hdrBytes).order(ByteOrder.LITTLE_ENDIAN)
            compressionType = hbb.getShort(0).toInt() and 0xFFFF
            formatFlags = hbb.getShort(2).toInt() and 0xFFFF
            blocksPerFrame = hbb.getInt(4)
            finalFrameBlocks = hbb.getInt(8)
            totalFrames = hbb.getInt(12)
            bps = hbb.getShort(16).toInt() and 0xFFFF
            channels = hbb.getShort(18).toInt() and 0xFFFF
            sampleRateHz = hbb.getInt(20)
        } else {
            descriptorLen = 0
            val oldRest = ByteArray(24)
            input.readFully(oldRest, 0, 24)
            val obb = ByteBuffer.wrap(oldRest).order(ByteOrder.LITTLE_ENDIAN)
            compressionType = pbb.getShort(6).toInt() and 0xFFFF
            formatFlags = obb.getShort(0).toInt() and 0xFFFF
            channels = obb.getShort(2).toInt() and 0xFFFF
            sampleRateHz = obb.getInt(4)
            wavHeaderLen = obb.getInt(8)
            wavTailLen = obb.getInt(12).toLong() and 0xFFFF_FFFFL
            totalFrames = obb.getInt(16)
            finalFrameBlocks = obb.getInt(20)
            var extraHdrLen = 32
            if ((formatFlags and 0x04) != 0) {
                skipExact(input, 4L)
                extraHdrLen += 4
            }
            seekTableLen = if ((formatFlags and 0x10) != 0) {
                val lenBuf = ByteArray(4)
                input.readFully(lenBuf, 0, 4)
                extraHdrLen += 4
                ByteBuffer.wrap(lenBuf).order(ByteOrder.LITTLE_ENDIAN).getInt(0) * 4
            } else {
                totalFrames * 4
            }
            headerLen = extraHdrLen
            bps = when {
                (formatFlags and 0x01) != 0 -> 8
                (formatFlags and 0x08) != 0 -> 24
                else -> 16
            }
            blocksPerFrame = when {
                fileVersion >= 3950 -> 73728 * 4
                fileVersion >= 3900 || (fileVersion >= 3800 && compressionType >= 4000) -> 73728
                else -> 9216
            }
            if ((formatFlags and 0x20) == 0 && wavHeaderLen > 0) {
                skipExact(input, wavHeaderLen.toLong())
            }
        }

        if (totalFrames <= 0 || totalFrames > 2_000_000 || channels !in 1..2 || sampleRateHz <= 0 ||
            seekTableLen / 4 < totalFrames
        ) {
            throw ParserException.createForMalformedContainer("Invalid APE stream parameters", null)
        }

        val seekTableBytes = ByteArray(seekTableLen)
        input.readFully(seekTableBytes, 0, seekTableLen)
        val sbb = ByteBuffer.wrap(seekTableBytes).order(ByteOrder.LITTLE_ENDIAN)

        val firstFramePos = junkLen + descriptorLen.toLong() + headerLen.toLong() +
            seekTableLen.toLong() + wavHeaderLen.toLong() + if (fileVersion < 3810) totalFrames.toLong() else 0L

        val positions = LongArray(totalFrames)
        val sizes = IntArray(totalFrames)
        val skips = IntArray(totalFrames)
        val nBlocksList = IntArray(totalFrames)

        positions[0] = firstFramePos
        nBlocksList[0] = if (totalFrames == 1) finalFrameBlocks else blocksPerFrame
        skips[0] = 0
        for (i in 1 until totalFrames) {
            val entry = sbb.getInt(i * 4).toLong() and 0xFFFF_FFFFL
            positions[i] = entry + junkLen
            nBlocksList[i] = if (i == totalFrames - 1) finalFrameBlocks else blocksPerFrame
            sizes[i - 1] = (positions[i] - positions[i - 1]).toInt()
            skips[i] = ((positions[i] - positions[0]) and 3L).toInt()
        }

        val fileLen = input.length
        var finalSize = if (fileLen > 0L) {
            val raw = fileLen - positions[totalFrames - 1] - wavTailLen
            raw - (raw and 3L)
        } else {
            -1L
        }
        if (finalSize <= 0L) {
            finalSize = finalFrameBlocks.toLong() * 8L
        }
        sizes[totalFrames - 1] = finalSize.toInt()

        for (i in 0 until totalFrames) {
            if (skips[i] != 0) {
                positions[i] -= skips[i].toLong()
                sizes[i] += skips[i]
            }
            sizes[i] = (sizes[i] + 3) and 3.inv()
        }

        if (fileVersion < 3810) {
            val bitTable = ByteArray(totalFrames)
            input.readFully(bitTable, 0, totalFrames)
            for (i in 0 until totalFrames) {
                val bits = bitTable[i].toInt() and 0xFF
                if (i > 0 && bits != 0) sizes[i - 1] += 4
                skips[i] = (skips[i] shl 3) + bits
            }
        }

        val built = ArrayList<ApeFrameEntry>(totalFrames)
        var pts = 0L
        for (i in 0 until totalFrames) {
            built += ApeFrameEntry(
                pos = positions[i],
                size = sizes[i],
                nBlocks = nBlocksList[i],
                skip = skips[i],
                ptsSamples = pts,
            )
            pts += nBlocksList[i].toLong()
        }
        frames = built
        totalSamples = pts

        val extraData = ByteArray(8)
        ByteBuffer.wrap(extraData).order(ByteOrder.LITTLE_ENDIAN).apply {
            putShort(0, fileVersion.toShort())
            putShort(2, compressionType.toShort())
            putShort(4, formatFlags.toShort())
            putShort(6, bps.toShort())
        }
        track.format(
            Format.Builder()
                .setSampleMimeType(LOCAL_APE_MIME)
                .setSampleRate(sampleRateHz)
                .setChannelCount(channels)
                .setInitializationData(listOf(extraData))
                .build(),
        )
        output.seekMap(ApeSeekMap())
        output.endTracks()
    }

    private fun skipOptionalId3v2(input: ExtractorInput): Long {
        val header = ByteArray(10)
        var skipped = 0L
        while (true) {
            input.peekFully(header, 0, 4)
            if (header[0] == 'I'.code.toByte() && header[1] == 'D'.code.toByte() && header[2] == '3'.code.toByte()) {
                input.peekFully(header, 4, 6)
                val size = ((header[6].toInt() and 0x7F) shl 21) or
                    ((header[7].toInt() and 0x7F) shl 14) or
                    ((header[8].toInt() and 0x7F) shl 7) or
                    (header[9].toInt() and 0x7F)
                val footer = if ((header[5].toInt() and 0x10) != 0) 10 else 0
                val totalTag = 10L + size + footer
                input.resetPeekPosition()
                skipExact(input, totalTag)
                skipped += totalTag
            } else {
                input.resetPeekPosition()
                break
            }
        }
        return skipped
    }

    private fun skipExact(input: ExtractorInput, count: Long) {
        var remaining = count
        while (remaining > 0L) {
            val step = minOf(remaining, Int.MAX_VALUE.toLong()).toInt()
            input.skipFully(step)
            remaining -= step
        }
    }

    private inner class ApeSeekMap : SeekMap {
        override fun isSeekable(): Boolean = frames.isNotEmpty()
        override fun getDurationUs(): Long =
            if (totalSamples > 0L) (totalSamples * C.MICROS_PER_SECOND) / sampleRateHz.coerceAtLeast(1)
            else C.TIME_UNSET

        override fun getSeekPoints(timeUs: Long): SeekMap.SeekPoints {
            if (frames.isEmpty()) return SeekMap.SeekPoints(SeekPoint.START)
            val targetSample = (timeUs.coerceAtLeast(0L) * sampleRateHz) / C.MICROS_PER_SECOND
            val idx = frames.indexOfLast { it.ptsSamples <= targetSample }.coerceAtLeast(0)
            val entry = frames[idx]
            val ptsUs = (entry.ptsSamples * C.MICROS_PER_SECOND) / sampleRateHz.coerceAtLeast(1)
            return SeekMap.SeekPoints(SeekPoint(ptsUs, entry.pos))
        }
    }

    companion object {
        private const val MAC_MAGIC_LE = 0x2043414D // "MAC " LE
        private const val MAX_APE_FRAME_BYTES = 16 * 1024 * 1024
    }
}
