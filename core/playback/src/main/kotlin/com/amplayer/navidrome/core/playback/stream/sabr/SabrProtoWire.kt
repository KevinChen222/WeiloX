package com.amplayer.navidrome.core.playback.stream.sabr

import java.io.IOException
import java.nio.charset.StandardCharsets

/**
 * Thrown when a SABR protobuf payload is truncated, structurally malformed, exceeds safety caps,
 * or contains an invalid wire type.
 */
internal class SabrProtoDecodeException(
    message: String,
    cause: Throwable? = null,
) : IOException(message, cause)

internal object SabrProtoWire {
    const val WIRE_TYPE_VARINT: Int = 0
    const val WIRE_TYPE_FIXED64: Int = 1
    const val WIRE_TYPE_LENGTH_DELIMITED: Int = 2
    const val WIRE_TYPE_START_GROUP: Int = 3
    const val WIRE_TYPE_END_GROUP: Int = 4
    const val WIRE_TYPE_FIXED32: Int = 5

    const val MAX_RECURSION_DEPTH: Int = 32
    const val MAX_DEFAULT_MESSAGE_BYTES: Int = 2 * 1024 * 1024 // 2 MiB

    fun makeTag(fieldNumber: Int, wireType: Int): Int {
        require(fieldNumber > 0) { "Protobuf field number must be > 0" }
        require(wireType in 0..7) { "Protobuf wire type out of range: $wireType" }
        return (fieldNumber shl 3) or wireType
    }

    fun tagFieldNumber(tag: Int): Int = tag ushr 3

    fun tagWireType(tag: Int): Int = tag and 0x07

    fun zigZagEncode32(value: Int): Int = (value shl 1) xor (value shr 31)

    fun zigZagDecode32(value: Int): Int = (value ushr 1) xor -(value and 1)

    fun encodeMessage(build: SabrProtoWriter.() -> Unit): ByteArray {
        val writer = SabrProtoWriter()
        writer.build()
        return writer.toByteArray()
    }
}

/**
 * Zero-dependency minimal Protobuf wire encoder tailored to SABR `proto2` request messages.
 */
internal class SabrProtoWriter(
    initialCapacity: Int = 128,
) {
    private var buffer = ByteArray(initialCapacity.coerceAtLeast(16))
    private var size = 0

    val byteSize: Int
        get() = size

    fun writeTag(fieldNumber: Int, wireType: Int) {
        writeRawVarint32(SabrProtoWire.makeTag(fieldNumber, wireType))
    }

    /** Proto2 `int32`: negative values sign-extend to 64-bit varint (10 bytes). */
    fun writeInt32(fieldNumber: Int, value: Int) {
        writeTag(fieldNumber, SabrProtoWire.WIRE_TYPE_VARINT)
        writeRawVarint64(value.toLong())
    }

    fun writeUInt32(fieldNumber: Int, value: Int) {
        writeTag(fieldNumber, SabrProtoWire.WIRE_TYPE_VARINT)
        writeRawVarint64(value.toLong() and 0xFFFF_FFFFL)
    }

    fun writeSInt32(fieldNumber: Int, value: Int) {
        writeTag(fieldNumber, SabrProtoWire.WIRE_TYPE_VARINT)
        writeRawVarint32(SabrProtoWire.zigZagEncode32(value))
    }

    fun writeInt64(fieldNumber: Int, value: Long) {
        writeTag(fieldNumber, SabrProtoWire.WIRE_TYPE_VARINT)
        writeRawVarint64(value)
    }

    fun writeUInt64(fieldNumber: Int, value: Long) {
        writeTag(fieldNumber, SabrProtoWire.WIRE_TYPE_VARINT)
        writeRawVarint64(value)
    }

    fun writeBool(fieldNumber: Int, value: Boolean) {
        writeTag(fieldNumber, SabrProtoWire.WIRE_TYPE_VARINT)
        writeRawByte(if (value) 1 else 0)
    }

    fun writeFixed32(fieldNumber: Int, value: Int) {
        writeTag(fieldNumber, SabrProtoWire.WIRE_TYPE_FIXED32)
        ensureCapacity(4)
        buffer[size++] = (value and 0xFF).toByte()
        buffer[size++] = ((value ushr 8) and 0xFF).toByte()
        buffer[size++] = ((value ushr 16) and 0xFF).toByte()
        buffer[size++] = ((value ushr 24) and 0xFF).toByte()
    }

    fun writeFloat(fieldNumber: Int, value: Float) {
        writeFixed32(fieldNumber, java.lang.Float.floatToRawIntBits(value))
    }

    fun writeBytes(fieldNumber: Int, value: ByteArray) {
        writeTag(fieldNumber, SabrProtoWire.WIRE_TYPE_LENGTH_DELIMITED)
        writeRawVarint32(value.size)
        writeRawBytes(value, 0, value.size)
    }

    fun writeString(fieldNumber: Int, value: String) {
        writeBytes(fieldNumber, value.toByteArray(StandardCharsets.UTF_8))
    }

    fun writeMessage(fieldNumber: Int, build: SabrProtoWriter.() -> Unit) {
        val nested = SabrProtoWriter(initialCapacity = 64)
        nested.build()
        writeTag(fieldNumber, SabrProtoWire.WIRE_TYPE_LENGTH_DELIMITED)
        writeRawVarint32(nested.size)
        writeRawBytes(nested.buffer, 0, nested.size)
    }

    fun writeRawVarint32(value: Int) {
        writeRawVarint64(value.toLong() and 0xFFFF_FFFFL)
    }

    fun writeRawVarint64(value: Long) {
        var remaining = value
        ensureCapacity(10)
        while (true) {
            if ((remaining and 0x7FL.inv()) == 0L) {
                buffer[size++] = remaining.toByte()
                return
            }
            buffer[size++] = ((remaining.toInt() and 0x7F) or 0x80).toByte()
            remaining = remaining ushr 7
        }
    }

    fun writeRawByte(byte: Int) {
        ensureCapacity(1)
        buffer[size++] = byte.toByte()
    }

    fun writeRawBytes(src: ByteArray, offset: Int, length: Int) {
        if (length <= 0) return
        ensureCapacity(length)
        System.arraycopy(src, offset, buffer, size, length)
        size += length
    }

    fun toByteArray(): ByteArray = buffer.copyOf(size)

    private fun ensureCapacity(extraBytes: Int) {
        val required = size + extraBytes
        if (required <= buffer.size) return
        var nextCapacity = buffer.size shl 1
        while (nextCapacity < required) {
            nextCapacity = nextCapacity shl 1
        }
        buffer = buffer.copyOf(nextCapacity)
    }
}

/**
 * Zero-dependency bounds-checked Protobuf wire decoder supporting `proto2` messages,
 * packed & unpacked repeated scalar fields, unknown-field skipping, and recursion limits.
 */
internal class SabrProtoReader(
    private val bytes: ByteArray,
    offset: Int = 0,
    length: Int = bytes.size - offset,
    private val depth: Int = 0,
) {
    private var position: Int = offset
    private val limit: Int = offset + length

    init {
        if (offset < 0 || length < 0 || limit > bytes.size) {
            throw SabrProtoDecodeException("Invalid protobuf slice bounds")
        }
        if (depth > SabrProtoWire.MAX_RECURSION_DEPTH) {
            throw SabrProtoDecodeException("Protobuf recursion depth limit exceeded")
        }
    }

    fun hasNext(): Boolean = position < limit

    fun readTag(): Int {
        if (position >= limit) return 0
        val raw = readRawVarint64()
        if (raw <= 0L || raw > 0xFFFF_FFFFL) {
            throw SabrProtoDecodeException("Invalid protobuf field tag")
        }
        val tag = raw.toInt()
        if (SabrProtoWire.tagFieldNumber(tag) <= 0) {
            throw SabrProtoDecodeException("Protobuf field number must be > 0")
        }
        return tag
    }

    fun readInt32(): Int = readRawVarint64().toInt()

    fun readUInt32(): Int = readRawVarint64().toInt()

    fun readSInt32(): Int = SabrProtoWire.zigZagDecode32(readRawVarint64().toInt())

    fun readInt64(): Long = readRawVarint64()

    fun readUInt64(): Long = readRawVarint64()

    fun readBool(): Boolean = readRawVarint64() != 0L

    fun readFixed32(): Int {
        ensureRemaining(4)
        val b0 = bytes[position++].toInt() and 0xFF
        val b1 = bytes[position++].toInt() and 0xFF
        val b2 = bytes[position++].toInt() and 0xFF
        val b3 = bytes[position++].toInt() and 0xFF
        return b0 or (b1 shl 8) or (b2 shl 16) or (b3 shl 24)
    }

    fun readFloat(): Float = java.lang.Float.intBitsToFloat(readFixed32())

    fun readFixed64(): Long {
        ensureRemaining(8)
        var result = 0L
        for (shift in 0 until 64 step 8) {
            result = result or ((bytes[position++].toLong() and 0xFFL) shl shift)
        }
        return result
    }

    fun readBytes(): ByteArray {
        val len = readLengthPrefix()
        val copy = bytes.copyOfRange(position, position + len)
        position += len
        return copy
    }

    fun readString(): String {
        val len = readLengthPrefix()
        val str = String(bytes, position, len, StandardCharsets.UTF_8)
        position += len
        return str
    }

    inline fun <T> readSubMessage(parse: (SabrProtoReader) -> T): T {
        val len = readLengthPrefix()
        val start = position
        position += len
        val child = SabrProtoReader(
            bytes = bytes,
            offset = start,
            length = len,
            depth = depth + 1,
        )
        return parse(child)
    }

    fun readPackedInt32Into(target: MutableList<Int>) {
        val len = readLengthPrefix()
        val end = position + len
        while (position < end) {
            target.add(readRawVarint64().toInt())
        }
        if (position != end) {
            throw SabrProtoDecodeException("Packed int32 field overran length boundary")
        }
    }

    fun skipField(wireType: Int) {
        when (wireType) {
            SabrProtoWire.WIRE_TYPE_VARINT -> {
                readRawVarint64()
            }
            SabrProtoWire.WIRE_TYPE_FIXED64 -> {
                ensureRemaining(8)
                position += 8
            }
            SabrProtoWire.WIRE_TYPE_LENGTH_DELIMITED -> {
                val len = readLengthPrefix()
                position += len
            }
            SabrProtoWire.WIRE_TYPE_FIXED32 -> {
                ensureRemaining(4)
                position += 4
            }
            SabrProtoWire.WIRE_TYPE_START_GROUP -> {
                if (depth + 1 > SabrProtoWire.MAX_RECURSION_DEPTH) {
                    throw SabrProtoDecodeException("Protobuf group recursion depth exceeded")
                }
                skipGroup()
            }
            else -> throw SabrProtoDecodeException("Unsupported protobuf wire type: $wireType")
        }
    }

    private fun skipGroup() {
        val groupReader = SabrProtoReader(
            bytes = bytes,
            offset = position,
            length = limit - position,
            depth = depth + 1,
        )
        while (groupReader.hasNext()) {
            val tag = groupReader.readTag()
            val wireType = SabrProtoWire.tagWireType(tag)
            if (wireType == SabrProtoWire.WIRE_TYPE_END_GROUP) {
                position = groupReader.position
                return
            }
            groupReader.skipField(wireType)
        }
        throw SabrProtoDecodeException("Unterminated protobuf group")
    }

    private fun readLengthPrefix(): Int {
        val raw = readRawVarint64()
        if (raw < 0L || raw > Int.MAX_VALUE.toLong()) {
            throw SabrProtoDecodeException("Invalid length-delimited field size")
        }
        val len = raw.toInt()
        ensureRemaining(len)
        return len
    }

    private fun readRawVarint64(): Long {
        var result = 0L
        var shift = 0
        while (shift < 64) {
            if (position >= limit) {
                throw SabrProtoDecodeException("Truncated protobuf varint")
            }
            val b = bytes[position++].toInt() and 0xFF
            if (shift == 63 && (b and 0xFE) != 0) {
                throw SabrProtoDecodeException("Malformed 64-bit protobuf varint overflow")
            }
            result = result or ((b and 0x7F).toLong() shl shift)
            if ((b and 0x80) == 0) {
                return result
            }
            shift += 7
        }
        throw SabrProtoDecodeException("Protobuf varint exceeded 10 bytes")
    }

    private fun ensureRemaining(count: Int) {
        if (count < 0 || position + count > limit) {
            throw SabrProtoDecodeException("Truncated protobuf payload")
        }
    }
}
