package com.amplayer.navidrome.core.playback.stream.sabr

import java.io.IOException

/**
 * Thrown when a UMP binary stream is truncated, corrupt, or exceeds safety caps.
 */
internal class UmpParseException(
    message: String,
    cause: Throwable? = null,
) : IOException(message, cause)

/**
 * Authoritative UMP part identifiers (`protos/video_streaming/ump_part_id.proto`).
 */
internal object UmpPartId {
    const val UNKNOWN: Int = 0
    const val ONESIE_HEADER: Int = 10
    const val ONESIE_DATA: Int = 11
    const val ONESIE_ENCRYPTED_MEDIA: Int = 12
    const val MEDIA_HEADER: Int = 20
    const val MEDIA: Int = 21
    const val MEDIA_END: Int = 22
    const val CONFIG: Int = 30
    const val LIVE_METADATA: Int = 31
    const val HOSTNAME_CHANGE_HINT_DEPRECATED: Int = 32
    const val LIVE_METADATA_PROMISE: Int = 33
    const val LIVE_METADATA_PROMISE_CANCELLATION: Int = 34
    const val NEXT_REQUEST_POLICY: Int = 35
    const val USTREAMER_VIDEO_AND_FORMAT_METADATA: Int = 36
    const val FORMAT_SELECTION_CONFIG: Int = 37
    const val USTREAMER_SELECTED_MEDIA_STREAM: Int = 38
    const val FORMAT_INITIALIZATION_METADATA: Int = 42
    const val SABR_REDIRECT: Int = 43
    const val SABR_ERROR: Int = 44
    const val SABR_SEEK: Int = 45
    const val RELOAD_PLAYER_RESPONSE: Int = 46
    const val PLAYBACK_START_POLICY: Int = 47
    const val ALLOWED_CACHED_FORMATS: Int = 48
    const val START_BW_SAMPLING_HINT: Int = 49
    const val PAUSE_BW_SAMPLING_HINT: Int = 50
    const val SELECTABLE_FORMATS: Int = 51
    const val REQUEST_IDENTIFIER: Int = 52
    const val REQUEST_CANCELLATION_POLICY: Int = 53
    const val ONESIE_PREFETCH_REJECTION: Int = 54
    const val TIMELINE_CONTEXT: Int = 55
    const val REQUEST_PIPELINING: Int = 56
    const val SABR_CONTEXT_UPDATE: Int = 57
    const val STREAM_PROTECTION_STATUS: Int = 58
    const val SABR_CONTEXT_SENDING_POLICY: Int = 59
    const val LAWNMOWER_POLICY: Int = 60
    const val SABR_ACK: Int = 61
    const val END_OF_TRACK: Int = 62
    const val CACHE_LOAD_POLICY: Int = 63
    const val LAWNMOWER_MESSAGING_POLICY: Int = 64
    const val PREWARM_CONNECTION: Int = 65
    const val PLAYBACK_DEBUG_INFO: Int = 66
    const val SNACKBAR_MESSAGE: Int = 67
    const val NETWORK_TIMING: Int = 68
    const val CUEPOINT_LIST: Int = 69
    const val STITCHED_REGIONS_OF_INTEREST: Int = 70
    const val STITCHED_SEGMENTS_METADATA_LIST: Int = 71
    const val PROBE_SUCCESS: Int = 72
}

/**
 * YouTube UMP 1–5 byte prefix-coded VarInt codec (distinct from Protobuf Base128 LEB128).
 *
 * First byte `b0` (unsigned `0..255`) determines total encoded length:
 * - `0x00..0x7F` (1B): `b0`
 * - `0x80..0xBF` (2B): `(b0 & 0x3F) | (b1 << 6)`
 * - `0xC0..0xDF` (3B): `(b0 & 0x1F) | (b1 << 5) | (b2 << 13)`
 * - `0xE0..0xEF` (4B): `(b0 & 0x0F) | (b1 << 4) | (b2 << 12) | (b3 << 20)`
 * - `0xF0..0xFF` (5B): discard `b0`, then 4-byte unsigned little-endian uint32 (`b1..b4`).
 */
internal object UmpVarInt {
    const val MAX_UINT32: Long = 0xFFFF_FFFFL

    fun encodedLengthForFirstByte(firstByteUnsigned: Int): Int = when {
        firstByteUnsigned < 0x80 -> 1
        firstByteUnsigned < 0xC0 -> 2
        firstByteUnsigned < 0xE0 -> 3
        firstByteUnsigned < 0xF0 -> 4
        else -> 5
    }

    fun decode(buffer: ByteArray, offset: Int, length: Int): Long = when (length) {
        1 -> (buffer[offset].toInt() and 0xFF).toLong()
        2 -> {
            val b0 = buffer[offset].toInt() and 0x3F
            val b1 = buffer[offset + 1].toInt() and 0xFF
            (b0 or (b1 shl 6)).toLong()
        }
        3 -> {
            val b0 = buffer[offset].toInt() and 0x1F
            val b1 = buffer[offset + 1].toInt() and 0xFF
            val b2 = buffer[offset + 2].toInt() and 0xFF
            (b0 or (b1 shl 5) or (b2 shl 13)).toLong()
        }
        4 -> {
            val b0 = buffer[offset].toInt() and 0x0F
            val b1 = buffer[offset + 1].toInt() and 0xFF
            val b2 = buffer[offset + 2].toInt() and 0xFF
            val b3 = buffer[offset + 3].toInt() and 0xFF
            (b0 or (b1 shl 4) or (b2 shl 12) or (b3 shl 20)).toLong()
        }
        5 -> {
            val b1 = buffer[offset + 1].toLong() and 0xFFL
            val b2 = buffer[offset + 2].toLong() and 0xFFL
            val b3 = buffer[offset + 3].toLong() and 0xFFL
            val b4 = buffer[offset + 4].toLong() and 0xFFL
            b1 or (b2 shl 8) or (b3 shl 16) or (b4 shl 24)
        }
        else -> throw UmpParseException("Invalid UMP varint length: $length")
    }

    fun encode(value: Long): ByteArray {
        require(value in 0L..MAX_UINT32) { "UMP varint out of uint32 range: $value" }
        val v = value.toInt()
        return when {
            value < 128L -> byteArrayOf(v.toByte())
            value < 16_384L -> byteArrayOf(
                ((v and 0x3F) or 0x80).toByte(),
                ((v ushr 6) and 0xFF).toByte(),
            )
            value < 2_097_152L -> byteArrayOf(
                ((v and 0x1F) or 0xC0).toByte(),
                ((v ushr 5) and 0xFF).toByte(),
                ((v ushr 13) and 0xFF).toByte(),
            )
            value < 268_435_456L -> byteArrayOf(
                ((v and 0x0F) or 0xE0).toByte(),
                ((v ushr 4) and 0xFF).toByte(),
                ((v ushr 12) and 0xFF).toByte(),
                ((v ushr 20) and 0xFF).toByte(),
            )
            else -> byteArrayOf(
                0xF0.toByte(),
                (value and 0xFFL).toByte(),
                ((value ushr 8) and 0xFFL).toByte(),
                ((value ushr 16) and 0xFFL).toByte(),
                ((value ushr 24) and 0xFFL).toByte(),
            )
        }
    }
}

/**
 * Callback sink for [UmpStreamParser].
 */
internal interface UmpPartListener {
    /**
     * Returns `true` if a non-[UmpPartId.MEDIA] part should be buffered and delivered to [onPart],
     * or `false` to skip its payload in O(1) without allocating.
     */
    fun shouldBufferPart(partType: Int): Boolean

    /** Called when a complete buffered control/metadata UMP part is assembled. */
    fun onPart(partType: Int, payload: ByteArray)

    /**
     * Called incrementally as payload bytes arrive for a [UmpPartId.MEDIA] part after its leading
     * unsigned 8-bit [headerId] byte has been parsed.
     */
    fun onMediaData(headerId: Int, buffer: ByteArray, offset: Int, length: Int)
}

/**
 * Streaming, incremental UMP frame parser resilient to arbitrary chunk boundaries (including
 * 1-byte reads), multi-part interleaved segments, unknown skippable parts, size-limit enforcement,
 * and truncated-stream detection.
 */
internal class UmpStreamParser(
    private val listener: UmpPartListener,
    private val maxMediaPartBytes: Long = DEFAULT_MAX_MEDIA_PART_BYTES,
    private val maxControlPartBytes: Long = DEFAULT_MAX_CONTROL_PART_BYTES,
    private val maxResponseBytes: Long = DEFAULT_MAX_RESPONSE_BYTES,
) {
    private enum class State {
        READ_PART_TYPE,
        READ_PART_SIZE,
        READ_MEDIA_HEADER_ID,
        STREAM_MEDIA_PAYLOAD,
        BUFFER_CONTROL_PAYLOAD,
        SKIP_PAYLOAD,
    }

    private var state: State = State.READ_PART_TYPE
    private val varintBuf = ByteArray(5)
    private var varintPos: Int = 0
    private var varintExpectedLen: Int = 0

    private var currentPartType: Int = 0
    private var remainingPartBytes: Long = 0L
    private var currentMediaHeaderId: Int = 0

    private var controlBuffer: ByteArray? = null
    private var controlOffset: Int = 0

    var totalBytesFed: Long = 0L
        private set

    fun feed(data: ByteArray, offset: Int = 0, length: Int = data.size - offset) {
        if (length <= 0) return
        if (offset < 0 || offset + length > data.size) {
            throw UmpParseException("Invalid feed slice bounds")
        }
        totalBytesFed += length.toLong()
        if (totalBytesFed > maxResponseBytes) {
            throw UmpParseException("UMP response exceeded max size cap ($maxResponseBytes bytes)")
        }

        var cursor = offset
        val end = offset + length

        while (cursor < end) {
            when (state) {
                State.READ_PART_TYPE -> {
                    val consumed = consumeVarIntByte(data[cursor++])
                    if (consumed != null) {
                        if (consumed > Int.MAX_VALUE.toLong()) {
                            throw UmpParseException("UMP part type out of int32 range")
                        }
                        currentPartType = consumed.toInt()
                        state = State.READ_PART_SIZE
                    }
                }

                State.READ_PART_SIZE -> {
                    val partSize = consumeVarIntByte(data[cursor++])
                    if (partSize != null) {
                        beginPartPayload(currentPartType, partSize)
                    }
                }

                State.READ_MEDIA_HEADER_ID -> {
                    currentMediaHeaderId = data[cursor++].toInt() and 0xFF
                    remainingPartBytes -= 1L
                    if (remainingPartBytes == 0L) {
                        // A 1-byte MEDIA part containing only headerId has zero media bytes.
                        state = State.READ_PART_TYPE
                    } else {
                        state = State.STREAM_MEDIA_PAYLOAD
                    }
                }

                State.STREAM_MEDIA_PAYLOAD -> {
                    val available = end - cursor
                    val toDeliver = minOf(available.toLong(), remainingPartBytes).toInt()
                    listener.onMediaData(currentMediaHeaderId, data, cursor, toDeliver)
                    cursor += toDeliver
                    remainingPartBytes -= toDeliver.toLong()
                    if (remainingPartBytes == 0L) {
                        state = State.READ_PART_TYPE
                    }
                }

                State.BUFFER_CONTROL_PAYLOAD -> {
                    val dest = controlBuffer!!
                    val available = end - cursor
                    val toCopy = minOf(available.toLong(), remainingPartBytes).toInt()
                    System.arraycopy(data, cursor, dest, controlOffset, toCopy)
                    cursor += toCopy
                    controlOffset += toCopy
                    remainingPartBytes -= toCopy.toLong()
                    if (remainingPartBytes == 0L) {
                        controlBuffer = null
                        controlOffset = 0
                        val completedType = currentPartType
                        state = State.READ_PART_TYPE
                        listener.onPart(completedType, dest)
                    }
                }

                State.SKIP_PAYLOAD -> {
                    val available = end - cursor
                    val toSkip = minOf(available.toLong(), remainingPartBytes).toInt()
                    cursor += toSkip
                    remainingPartBytes -= toSkip.toLong()
                    if (remainingPartBytes == 0L) {
                        state = State.READ_PART_TYPE
                    }
                }
            }
        }
    }

    /**
     * Asserts that the stream terminated cleanly on a complete UMP part boundary.
     */
    fun finish() {
        if (state != State.READ_PART_TYPE || varintPos != 0) {
            throw UmpParseException(
                "Truncated UMP stream at EOF (state=$state, varintBytes=$varintPos, remaining=$remainingPartBytes)",
            )
        }
    }

    private fun consumeVarIntByte(byte: Byte): Long? {
        if (varintPos == 0) {
            varintExpectedLen = UmpVarInt.encodedLengthForFirstByte(byte.toInt() and 0xFF)
        }
        varintBuf[varintPos++] = byte
        if (varintPos < varintExpectedLen) {
            return null
        }
        val decoded = UmpVarInt.decode(varintBuf, 0, varintExpectedLen)
        varintPos = 0
        varintExpectedLen = 0
        return decoded
    }

    private fun beginPartPayload(partType: Int, partSize: Long) {
        if (partSize < 0L || partSize > maxResponseBytes) {
            throw UmpParseException("UMP part $partType size $partSize exceeds response limit")
        }
        if (partType == UmpPartId.MEDIA) {
            if (partSize == 0L) {
                throw UmpParseException("Empty MEDIA part missing leading headerId byte")
            }
            if (partSize > maxMediaPartBytes) {
                throw UmpParseException("MEDIA part size $partSize exceeds cap ($maxMediaPartBytes)")
            }
            remainingPartBytes = partSize
            state = State.READ_MEDIA_HEADER_ID
            return
        }

        if (listener.shouldBufferPart(partType)) {
            if (partSize > maxControlPartBytes) {
                throw UmpParseException("Control part $partType size $partSize exceeds cap ($maxControlPartBytes)")
            }
            if (partSize == 0L) {
                state = State.READ_PART_TYPE
                listener.onPart(partType, EMPTY_BYTES)
            } else {
                controlBuffer = ByteArray(partSize.toInt())
                controlOffset = 0
                remainingPartBytes = partSize
                state = State.BUFFER_CONTROL_PAYLOAD
            }
            return
        }

        // Unknown / ignored part: skip in O(1) without allocating, still bounded by maxResponseBytes.
        if (partSize == 0L) {
            state = State.READ_PART_TYPE
        } else {
            remainingPartBytes = partSize
            state = State.SKIP_PAYLOAD
        }
    }

    companion object {
        const val DEFAULT_MAX_MEDIA_PART_BYTES: Long = 16L * 1024L * 1024L // 16 MiB
        const val DEFAULT_MAX_CONTROL_PART_BYTES: Long = 1L * 1024L * 1024L // 1 MiB
        const val DEFAULT_MAX_RESPONSE_BYTES: Long = 32L * 1024L * 1024L // 32 MiB
        private val EMPTY_BYTES = ByteArray(0)
    }
}
