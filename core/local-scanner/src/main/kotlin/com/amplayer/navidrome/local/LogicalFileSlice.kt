package com.amplayer.navidrome.local

import java.nio.ByteBuffer
import java.nio.channels.ClosedChannelException
import java.nio.channels.FileChannel
import java.nio.channels.NonWritableChannelException
import java.nio.channels.SeekableByteChannel

internal data class LogicalFileSlice(
    val startOffset: Long,
    val length: Long,
)

/**
 * Resolves a logical byte slice `[startOffset, startOffset + length)` within a physical file of
 * [physicalSize] bytes. Negative [declaredLength] (such as `AssetFileDescriptor.UNKNOWN_LENGTH`)
 * spans through the end of the physical file; positive values are clamped to remaining bytes.
 */
internal fun resolveLogicalFileSlice(
    startOffset: Long,
    declaredLength: Long,
    physicalSize: Long,
): LogicalFileSlice? {
    if (startOffset < 0L || physicalSize <= 0L || startOffset >= physicalSize) return null
    val available = physicalSize - startOffset
    val length = if (declaredLength < 0L) {
        available
    } else {
        minOf(declaredLength, available)
    }
    if (length <= 0L) return null
    return LogicalFileSlice(startOffset = startOffset, length = length)
}

/**
 * Read-only [SeekableByteChannel] view restricted to `[startOffset, startOffset + sliceLength)`.
 * Closing this view marks only the view closed and does not close [delegate].
 */
internal class BoundedSeekableByteChannel(
    private val delegate: SeekableByteChannel,
    private val startOffset: Long,
    private val sliceLength: Long,
) : SeekableByteChannel {
    private var open = true
    private var logicalPos = 0L

    init {
        require(startOffset >= 0L) { "startOffset must be >= 0: $startOffset" }
        require(sliceLength >= 0L) { "sliceLength must be >= 0: $sliceLength" }
    }

    override fun isOpen(): Boolean = open && delegate.isOpen

    override fun close() {
        open = false
    }

    override fun read(dst: ByteBuffer): Int {
        if (!open) throw ClosedChannelException()
        if (logicalPos >= sliceLength) return -1
        val maxReadable = minOf(dst.remaining().toLong(), sliceLength - logicalPos).toInt()
        if (maxReadable == 0) return 0

        val oldLimit = dst.limit()
        val physicalPos = startOffset + logicalPos
        val bytesRead = try {
            dst.limit(dst.position() + maxReadable)
            if (delegate is FileChannel) {
                delegate.read(dst, physicalPos)
            } else {
                val savedPos = delegate.position()
                try {
                    delegate.position(physicalPos)
                    delegate.read(dst)
                } finally {
                    delegate.position(savedPos)
                }
            }
        } finally {
            dst.limit(oldLimit)
        }
        if (bytesRead > 0) {
            logicalPos += bytesRead.toLong()
        }
        return bytesRead
    }

    override fun write(src: ByteBuffer): Int = throw NonWritableChannelException()

    override fun position(): Long {
        if (!open) throw ClosedChannelException()
        return logicalPos
    }

    override fun position(newPosition: Long): SeekableByteChannel {
        if (!open) throw ClosedChannelException()
        require(newPosition >= 0L) { "newPosition must be >= 0: $newPosition" }
        logicalPos = newPosition
        return this
    }

    override fun size(): Long {
        if (!open) throw ClosedChannelException()
        return sliceLength
    }

    override fun truncate(size: Long): SeekableByteChannel = throw NonWritableChannelException()
}
