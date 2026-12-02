package com.amplayer.navidrome.core.mediacontainer

import java.io.EOFException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel

/**
 * Top-level ISO BMFF container summary returned by [IsoContainerWalker].
 *
 * [moov] is a read-only big-endian buffer positioned at `0` with `limit == payloadSize`, or `null`
 * when the container does not include a top-level `moov` box.
 */
data class IsoContainerSummary(
    val moov: ByteBuffer?,
    val fragmented: Boolean,
    val mediaBytes: Long,
)

/**
 * Walks top-level ISO BMFF boxes from a seekable asset, extracting the single `moov` payload while
 * tracking `moof` fragmentation and total `mdat` payload bytes without reading `mdat` payloads.
 */
object IsoContainerWalker {
    const val MAX_BOX_COUNT: Int = 4096
    const val MAX_MOOV_BYTES: Long = 24L * 1024L * 1024L

    /**
     * Walks top-level boxes in `[start, start + length)` using positional reads so [channel]'s
     * current position is never modified. I/O errors and short reads ([EOFException]) propagate.
     */
    fun read(
        channel: FileChannel,
        start: Long = 0L,
        length: Long = (channel.size() - start).coerceAtLeast(0L),
    ): IsoContainerSummary? {
        if (start < 0L || length < 8L || length > Long.MAX_VALUE - start) return null
        return read(length) { offset, target ->
            val initialPosition = target.position()
            while (target.hasRemaining()) {
                val filePosition = start + offset + (target.position() - initialPosition)
                if (channel.read(target, filePosition) <= 0) {
                    throw EOFException("Unexpected end of ISO BMFF channel")
                }
            }
        }
    }

    /**
     * Walks top-level boxes across an asset of [length] bytes.
     *
     * [readAt] receives an asset-relative [offset] and a [target] buffer whose remaining bytes must
     * be filled up to its original limit without flipping it. I/O errors and short reads
     * ([EOFException]) propagate; structurally invalid containers or oversized `moov` boxes return
     * `null` without allocating the rejected payload.
     */
    fun read(
        length: Long,
        readAt: (offset: Long, target: ByteBuffer) -> Unit,
    ): IsoContainerSummary? {
        if (length < 8L) return null
        fun readFully(offset: Long, target: ByteBuffer) {
            val end = target.limit()
            if (!target.hasRemaining()) return
            target.order(ByteOrder.BIG_ENDIAN)
            readAt(offset, target)
            if (target.limit() != end || target.position() != end) {
                throw EOFException("Incomplete ISO BMFF range")
            }
            target.flip().order(ByteOrder.BIG_ENDIAN)
        }

        var position = 0L
        var mediaBytes = 0L
        var movie: ByteBuffer? = null
        var fragmented = false
        val header = ByteBuffer.allocate(16)
        var boxCount = 0
        while (position < length) {
            if (++boxCount > MAX_BOX_COUNT || length - position < 8L) return null
            header.clear().limit(8)
            readFully(position, header)
            val size32 = header.u32()
            val type = header.fourCc()
            var headerSize = 8
            val size = when (size32) {
                0L -> length - position
                1L -> {
                    if (length - position < 16L) return null
                    header.clear().limit(8)
                    readFully(position + 8L, header)
                    headerSize = 16
                    header.long
                }
                else -> size32
            }
            if (size < headerSize || size > length - position) return null
            val payloadSize = size - headerSize
            when (type) {
                "moov" -> {
                    if (movie != null || payloadSize > MAX_MOOV_BYTES) return null
                    movie = ByteBuffer.allocate(payloadSize.toInt())
                    readFully(position + headerSize, movie)
                }
                "moof" -> fragmented = true
                "mdat" -> mediaBytes += payloadSize
            }
            position += size
        }
        return IsoContainerSummary(
            moov = movie?.asReadOnlyBuffer()?.order(ByteOrder.BIG_ENDIAN),
            fragmented = fragmented,
            mediaBytes = mediaBytes,
        )
    }
}
