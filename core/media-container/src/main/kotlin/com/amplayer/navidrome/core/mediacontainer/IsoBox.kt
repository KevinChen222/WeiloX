package com.amplayer.navidrome.core.mediacontainer

import java.nio.BufferUnderflowException
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** An ISO BMFF box (atom) with its 4-character [type] and sliced [payload] buffer. */
data class IsoBox(
    val type: String,
    val payload: ByteBuffer,
)

/**
 * Parses sequential ISO BMFF boxes from the remaining bytes of this buffer using big-endian box
 * sizes without mutating this buffer's [ByteOrder], advancing its position to its limit. Throws
 * [IllegalArgumentException] on malformed box bounds or when more than
 * [IsoContainerWalker.MAX_BOX_COUNT] boxes are encountered.
 */
fun ByteBuffer.boxes(): List<IsoBox> = buildList {
    while (hasRemaining()) {
        require(size < IsoContainerWalker.MAX_BOX_COUNT && remaining() >= 8)
        val size32 = u32()
        val type = fourCc()
        val payloadSize = when (size32) {
            0L -> remaining().toLong()
            1L -> {
                require(remaining() >= 8)
                val extendedSize = i64BigEndian()
                require(extendedSize >= 16L)
                extendedSize - 16L
            }
            else -> size32 - 8L
        }
        require(payloadSize in 0L..remaining().toLong())
        val end = position() + payloadSize.toInt()
        add(IsoBox(type, duplicate().apply { limit(end) }.slice()))
        position(end)
    }
}

/**
 * Returns a big-endian duplicate of the unique child box payload matching [type], or `null` if no
 * box or multiple boxes share that type.
 */
fun List<IsoBox>.payload(type: String): ByteBuffer? =
    singleOrNull { it.type == type }?.payload?.duplicate()?.order(ByteOrder.BIG_ENDIAN)

/** Reads an unsigned 8-bit integer and advances the buffer position by 1 byte. */
fun ByteBuffer.u8(): Int = get().toInt() and 0xff

/**
 * Reads a big-endian unsigned 16-bit integer without mutating this buffer's [ByteOrder] and
 * advances its position by 2 bytes.
 */
fun ByteBuffer.u16(): Int {
    if (order() == ByteOrder.BIG_ENDIAN) return short.toInt() and 0xffff
    val value = duplicate().order(ByteOrder.BIG_ENDIAN).short.toInt() and 0xffff
    position(position() + 2)
    return value
}

/**
 * Reads a big-endian unsigned 32-bit integer without mutating this buffer's [ByteOrder] and
 * advances its position by 4 bytes.
 */
fun ByteBuffer.u32(): Long {
    if (order() == ByteOrder.BIG_ENDIAN) return int.toLong() and 0xffff_ffffL
    val value = duplicate().order(ByteOrder.BIG_ENDIAN).int.toLong() and 0xffff_ffffL
    position(position() + 4)
    return value
}

/** Reads a 4-byte ISO-8859-1 FourCC tag and advances the buffer position by 4 bytes. */
fun ByteBuffer.fourCc(): String {
    if (remaining() < 4) throw BufferUnderflowException()
    val b0 = get().toInt() and 0xff
    val b1 = get().toInt() and 0xff
    val b2 = get().toInt() and 0xff
    val b3 = get().toInt() and 0xff
    val packed = (b0 shl 24) or (b1 shl 16) or (b2 shl 8) or b3
    return when (packed) {
        0x66747970 -> "ftyp"
        0x6D6F6F76 -> "moov"
        0x7472616B -> "trak"
        0x6D646961 -> "mdia"
        0x6D696E66 -> "minf"
        0x7374626C -> "stbl"
        0x73747364 -> "stsd"
        0x75647461 -> "udta"
        0x6D657461 -> "meta"
        0x696C7374 -> "ilst"
        0x66726565 -> "free"
        0x736B6970 -> "skip"
        0x6D646174 -> "mdat"
        0x6D646864 -> "mdhd"
        0x68646C72 -> "hdlr"
        0x6D703461 -> "mp4a"
        0x616C6163 -> "alac"
        0x664C6143 -> "fLaC"
        0x4F707573 -> "Opus"
        else -> String(
            charArrayOf(
                b0.toChar(),
                b1.toChar(),
                b2.toChar(),
                b3.toChar(),
            ),
        )
    }
}

private fun ByteBuffer.i64BigEndian(): Long {
    if (order() == ByteOrder.BIG_ENDIAN) return long
    val value = duplicate().order(ByteOrder.BIG_ENDIAN).long
    position(position() + 8)
    return value
}
