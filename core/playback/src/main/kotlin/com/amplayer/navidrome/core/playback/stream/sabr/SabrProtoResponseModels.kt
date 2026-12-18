package com.amplayer.navidrome.core.playback.stream.sabr

import java.util.Base64
import kotlin.math.ceil
import kotlin.math.floor

/**
 * Server-sent SABR UMP Protobuf part models (`proto2` wire decoders).
 *
 * Field numbers and wire types match `LuanRT/googlevideo@main` (`protos/video_streaming` protos).
 * Sensitive payloads (redirect URLs, cookies, reload tokens, context bytes) are redacted in `toString()`.
 */

/** `video_streaming.MediaHeader` (UMP Part 20). */
internal data class SabrMediaHeader(
    val headerId: Int = 0,
    val videoId: String = "",
    val itag: Int = 0,
    val lmt: Long? = null,
    val xtags: String = "",
    val segmentByteRangeStart: Long = 0L,
    val compressionType: Int = SabrCompressionType.UNKNOWN,
    val isInitializationSegment: Boolean = false,
    val segmentNum: Int = 0,
    val bitrateBps: Long = 0L,
    val startMs: Long = 0L,
    val durationMs: Long = 0L,
    val formatId: SabrFormatId? = null,
    val segmentLengthBytes: Long = 0L,
    val timeRange: SabrTimeRange? = null,
) {
    fun effectiveFormatId(): SabrFormatId = formatId ?: SabrFormatId(
        itag = itag,
        lastModified = lmt,
        xtags = xtags,
    )

    fun effectiveFormatKey(): String = effectiveFormatId().formatKey()

    fun effectiveStartMs(): Long {
        if (startMs > 0L) return startMs
        val tr = timeRange ?: return 0L
        if (tr.startTicks > 0L && tr.timescale > 0) {
            return floor((tr.startTicks.toDouble() / tr.timescale.toDouble()) * 1000.0).toLong().coerceAtLeast(0L)
        }
        return 0L
    }

    fun effectiveDurationMs(): Long {
        if (durationMs > 0L) return durationMs
        val tr = timeRange ?: return 0L
        if (tr.durationTicks > 0L && tr.timescale > 0) {
            return ceil((tr.durationTicks.toDouble() / tr.timescale.toDouble()) * 1000.0).toLong().coerceAtLeast(0L)
        }
        return 0L
    }

    companion object {
        fun decode(payload: ByteArray): SabrMediaHeader {
            val reader = SabrProtoReader(payload)
            var headerId = 0
            var videoId = ""
            var itag = 0
            var lmt: Long? = null
            var xtags = ""
            var byteRangeStart = 0L
            var compressionType = SabrCompressionType.UNKNOWN
            var isInit = false
            var segmentNum = 0
            var bitrateBps = 0L
            var startMs = 0L
            var durationMs = 0L
            var formatId: SabrFormatId? = null
            var segmentLengthBytes = 0L
            var timeRange: SabrTimeRange? = null
            while (reader.hasNext()) {
                val tag = reader.readTag()
                val wireType = SabrProtoWire.tagWireType(tag)
                when (SabrProtoWire.tagFieldNumber(tag)) {
                    1 -> if (wireType == SabrProtoWire.WIRE_TYPE_VARINT) headerId = reader.readUInt32() else reader.skipField(wireType)
                    2 -> if (wireType == SabrProtoWire.WIRE_TYPE_LENGTH_DELIMITED) videoId = reader.readString() else reader.skipField(wireType)
                    3 -> if (wireType == SabrProtoWire.WIRE_TYPE_VARINT) itag = reader.readInt32() else reader.skipField(wireType)
                    4 -> if (wireType == SabrProtoWire.WIRE_TYPE_VARINT) lmt = reader.readUInt64() else reader.skipField(wireType)
                    5 -> if (wireType == SabrProtoWire.WIRE_TYPE_LENGTH_DELIMITED) xtags = reader.readString() else reader.skipField(wireType)
                    6 -> if (wireType == SabrProtoWire.WIRE_TYPE_VARINT) byteRangeStart = reader.readInt64() else reader.skipField(wireType)
                    7 -> if (wireType == SabrProtoWire.WIRE_TYPE_VARINT) compressionType = reader.readInt32() else reader.skipField(wireType)
                    8 -> if (wireType == SabrProtoWire.WIRE_TYPE_VARINT) isInit = reader.readBool() else reader.skipField(wireType)
                    9 -> if (wireType == SabrProtoWire.WIRE_TYPE_VARINT) segmentNum = reader.readInt32() else reader.skipField(wireType)
                    10 -> if (wireType == SabrProtoWire.WIRE_TYPE_VARINT) bitrateBps = reader.readInt64() else reader.skipField(wireType)
                    11 -> if (wireType == SabrProtoWire.WIRE_TYPE_VARINT) startMs = reader.readInt64() else reader.skipField(wireType)
                    12 -> if (wireType == SabrProtoWire.WIRE_TYPE_VARINT) durationMs = reader.readInt64() else reader.skipField(wireType)
                    13 -> if (wireType == SabrProtoWire.WIRE_TYPE_LENGTH_DELIMITED) formatId = reader.readSubMessage(SabrFormatId::decode) else reader.skipField(wireType)
                    14 -> if (wireType == SabrProtoWire.WIRE_TYPE_VARINT) segmentLengthBytes = reader.readInt64() else reader.skipField(wireType)
                    15 -> if (wireType == SabrProtoWire.WIRE_TYPE_LENGTH_DELIMITED) timeRange = reader.readSubMessage(SabrTimeRange::decode) else reader.skipField(wireType)
                    else -> reader.skipField(wireType)
                }
            }
            return SabrMediaHeader(
                headerId = headerId,
                videoId = videoId,
                itag = itag,
                lmt = lmt,
                xtags = xtags,
                segmentByteRangeStart = byteRangeStart,
                compressionType = compressionType,
                isInitializationSegment = isInit,
                segmentNum = segmentNum,
                bitrateBps = bitrateBps,
                startMs = startMs,
                durationMs = durationMs,
                formatId = formatId,
                segmentLengthBytes = segmentLengthBytes,
                timeRange = timeRange,
            )
        }
    }
}

/** `video_streaming.FormatInitializationMetadata` (UMP Part 42). */
internal data class SabrFormatInitMetadata(
    val videoId: String = "",
    val formatId: SabrFormatId? = null,
    val endTimeMs: Long = 0L,
    val endSegmentNum: Long = 0L,
    val mimeType: String = "",
    val initSegmentRange: SabrByteRange? = null,
    val indexRange: SabrByteRange? = null,
    val endTimeTicks: Long = 0L,
    val endTimeTimescale: Long = 0L,
) {
    fun effectiveDurationMs(): Long {
        if (endTimeMs > 0L) return endTimeMs
        if (endTimeTicks > 0L && endTimeTimescale > 0L) {
            return ceil((endTimeTicks.toDouble() / endTimeTimescale.toDouble()) * 1000.0).toLong().coerceAtLeast(0L)
        }
        return 0L
    }

    companion object {
        fun decode(payload: ByteArray): SabrFormatInitMetadata {
            val reader = SabrProtoReader(payload)
            var videoId = ""
            var formatId: SabrFormatId? = null
            var endTimeMs = 0L
            var endSegmentNum = 0L
            var mimeType = ""
            var initRange: SabrByteRange? = null
            var indexRange: SabrByteRange? = null
            var endTimeTicks = 0L
            var endTimeTimescale = 0L
            while (reader.hasNext()) {
                val tag = reader.readTag()
                val wireType = SabrProtoWire.tagWireType(tag)
                when (SabrProtoWire.tagFieldNumber(tag)) {
                    1 -> if (wireType == SabrProtoWire.WIRE_TYPE_LENGTH_DELIMITED) videoId = reader.readString() else reader.skipField(wireType)
                    2 -> if (wireType == SabrProtoWire.WIRE_TYPE_LENGTH_DELIMITED) formatId = reader.readSubMessage(SabrFormatId::decode) else reader.skipField(wireType)
                    3 -> if (wireType == SabrProtoWire.WIRE_TYPE_VARINT) endTimeMs = reader.readInt64() else reader.skipField(wireType)
                    4 -> if (wireType == SabrProtoWire.WIRE_TYPE_VARINT) endSegmentNum = reader.readInt64() else reader.skipField(wireType)
                    5 -> if (wireType == SabrProtoWire.WIRE_TYPE_LENGTH_DELIMITED) mimeType = reader.readString() else reader.skipField(wireType)
                    6 -> if (wireType == SabrProtoWire.WIRE_TYPE_LENGTH_DELIMITED) initRange = reader.readSubMessage(SabrByteRange::decode) else reader.skipField(wireType)
                    7 -> if (wireType == SabrProtoWire.WIRE_TYPE_LENGTH_DELIMITED) indexRange = reader.readSubMessage(SabrByteRange::decode) else reader.skipField(wireType)
                    9 -> if (wireType == SabrProtoWire.WIRE_TYPE_VARINT) endTimeTicks = reader.readInt64() else reader.skipField(wireType)
                    10 -> if (wireType == SabrProtoWire.WIRE_TYPE_VARINT) endTimeTimescale = reader.readInt64() else reader.skipField(wireType)
                    else -> reader.skipField(wireType)
                }
            }
            return SabrFormatInitMetadata(
                videoId = videoId,
                formatId = formatId,
                endTimeMs = endTimeMs,
                endSegmentNum = endSegmentNum,
                mimeType = mimeType,
                initSegmentRange = initRange,
                indexRange = indexRange,
                endTimeTicks = endTimeTicks,
                endTimeTimescale = endTimeTimescale,
            )
        }
    }
}

/** `video_streaming.NextRequestPolicy` (UMP Part 35). */
internal class SabrNextRequestPolicy(
    val targetAudioReadaheadMs: Int = 0,
    val targetVideoReadaheadMs: Int = 0,
    val maxTimeSinceLastRequestMs: Int = 0,
    val backoffTimeMs: Int = 0,
    val minAudioReadaheadMs: Int = 0,
    val minVideoReadaheadMs: Int = 0,
    val playbackCookie: ByteArray? = null,
    val videoId: String = "",
    val sendInitialSabrRequest: Boolean = false,
) {
    override fun toString(): String =
        "SabrNextRequestPolicy(targetAudioMs=$targetAudioReadaheadMs, minAudioMs=$minAudioReadaheadMs, " +
            "backoffMs=$backoffTimeMs, hasCookie=${playbackCookie != null})"

    companion object {
        fun decode(payload: ByteArray): SabrNextRequestPolicy {
            val reader = SabrProtoReader(payload)
            var targetAudio = 0
            var targetVideo = 0
            var maxSinceLast = 0
            var backoff = 0
            var minAudio = 0
            var minVideo = 0
            var cookie: ByteArray? = null
            var videoId = ""
            var sendInitial = false
            while (reader.hasNext()) {
                val tag = reader.readTag()
                val wireType = SabrProtoWire.tagWireType(tag)
                when (SabrProtoWire.tagFieldNumber(tag)) {
                    1 -> if (wireType == SabrProtoWire.WIRE_TYPE_VARINT) targetAudio = reader.readInt32() else reader.skipField(wireType)
                    2 -> if (wireType == SabrProtoWire.WIRE_TYPE_VARINT) targetVideo = reader.readInt32() else reader.skipField(wireType)
                    3 -> if (wireType == SabrProtoWire.WIRE_TYPE_VARINT) maxSinceLast = reader.readInt32() else reader.skipField(wireType)
                    4 -> if (wireType == SabrProtoWire.WIRE_TYPE_VARINT) backoff = reader.readInt32() else reader.skipField(wireType)
                    5 -> if (wireType == SabrProtoWire.WIRE_TYPE_VARINT) minAudio = reader.readInt32() else reader.skipField(wireType)
                    6 -> if (wireType == SabrProtoWire.WIRE_TYPE_VARINT) minVideo = reader.readInt32() else reader.skipField(wireType)
                    7 -> if (wireType == SabrProtoWire.WIRE_TYPE_LENGTH_DELIMITED) cookie = reader.readBytes() else reader.skipField(wireType)
                    8 -> if (wireType == SabrProtoWire.WIRE_TYPE_LENGTH_DELIMITED) videoId = reader.readString() else reader.skipField(wireType)
                    9 -> if (wireType == SabrProtoWire.WIRE_TYPE_VARINT) sendInitial = reader.readBool() else reader.skipField(wireType)
                    else -> reader.skipField(wireType)
                }
            }
            return SabrNextRequestPolicy(
                targetAudioReadaheadMs = targetAudio,
                targetVideoReadaheadMs = targetVideo,
                maxTimeSinceLastRequestMs = maxSinceLast,
                backoffTimeMs = backoff,
                minAudioReadaheadMs = minAudio,
                minVideoReadaheadMs = minVideo,
                playbackCookie = cookie,
                videoId = videoId,
                sendInitialSabrRequest = sendInitial,
            )
        }
    }
}

/** `video_streaming.SabrRedirect` (UMP Part 43). */
internal class SabrRedirectProto(
    val url: String = "",
) {
    override fun toString(): String = "SabrRedirectProto(url=[REDACTED len=${url.length}])"

    companion object {
        fun decode(payload: ByteArray): SabrRedirectProto {
            val reader = SabrProtoReader(payload)
            var url = ""
            while (reader.hasNext()) {
                val tag = reader.readTag()
                val wireType = SabrProtoWire.tagWireType(tag)
                if (SabrProtoWire.tagFieldNumber(tag) == 1 && wireType == SabrProtoWire.WIRE_TYPE_LENGTH_DELIMITED) {
                    url = reader.readString()
                } else {
                    reader.skipField(wireType)
                }
            }
            return SabrRedirectProto(url = url)
        }
    }
}

/** `video_streaming.SabrError` (UMP Part 44). */
internal data class SabrErrorProto(
    val type: String = "",
    val code: Int = 0,
) {
    companion object {
        fun decode(payload: ByteArray): SabrErrorProto {
            val reader = SabrProtoReader(payload)
            var type = ""
            var code = 0
            while (reader.hasNext()) {
                val tag = reader.readTag()
                val wireType = SabrProtoWire.tagWireType(tag)
                when (SabrProtoWire.tagFieldNumber(tag)) {
                    1 -> if (wireType == SabrProtoWire.WIRE_TYPE_LENGTH_DELIMITED) type = reader.readString() else reader.skipField(wireType)
                    2 -> if (wireType == SabrProtoWire.WIRE_TYPE_VARINT) code = reader.readInt32() else reader.skipField(wireType)
                    else -> reader.skipField(wireType)
                }
            }
            return SabrErrorProto(type = type, code = code)
        }
    }
}

/** `video_streaming.SabrSeek` (UMP Part 45). */
internal data class SabrSeekProto(
    val seekMediaTime: Long = 0L,
    val seekMediaTimescale: Int = 1000,
    val seekSource: Int = 0,
) {
    companion object {
        fun decode(payload: ByteArray): SabrSeekProto {
            val reader = SabrProtoReader(payload)
            var time = 0L
            var timescale = 1000
            var source = 0
            while (reader.hasNext()) {
                val tag = reader.readTag()
                val wireType = SabrProtoWire.tagWireType(tag)
                when (SabrProtoWire.tagFieldNumber(tag)) {
                    1 -> if (wireType == SabrProtoWire.WIRE_TYPE_VARINT) time = reader.readInt64() else reader.skipField(wireType)
                    2 -> if (wireType == SabrProtoWire.WIRE_TYPE_VARINT) timescale = reader.readInt32() else reader.skipField(wireType)
                    3 -> if (wireType == SabrProtoWire.WIRE_TYPE_VARINT) source = reader.readInt32() else reader.skipField(wireType)
                    else -> reader.skipField(wireType)
                }
            }
            return SabrSeekProto(seekMediaTime = time, seekMediaTimescale = timescale, seekSource = source)
        }
    }
}

/** `video_streaming.ReloadPlaybackContext` (UMP Part 46). */
internal class SabrReloadPlaybackContext(
    val rawBytes: ByteArray,
    val token: String? = null,
) {
    val rawBase64: String
        get() = Base64.getEncoder().encodeToString(rawBytes)

    override fun toString(): String =
        "SabrReloadPlaybackContext(rawLen=${rawBytes.size}, hasToken=${!token.isNullOrEmpty()})"

    companion object {
        fun decode(payload: ByteArray): SabrReloadPlaybackContext {
            val reader = SabrProtoReader(payload)
            var token: String? = null
            while (reader.hasNext()) {
                val tag = reader.readTag()
                val wireType = SabrProtoWire.tagWireType(tag)
                if (SabrProtoWire.tagFieldNumber(tag) == 1 && wireType == SabrProtoWire.WIRE_TYPE_LENGTH_DELIMITED) {
                    token = reader.readSubMessage { sub ->
                        var innerToken: String? = null
                        while (sub.hasNext()) {
                            val subTag = sub.readTag()
                            val subWire = SabrProtoWire.tagWireType(subTag)
                            if (SabrProtoWire.tagFieldNumber(subTag) == 1 && subWire == SabrProtoWire.WIRE_TYPE_LENGTH_DELIMITED) {
                                innerToken = sub.readString()
                            } else {
                                sub.skipField(subWire)
                            }
                        }
                        innerToken
                    }
                } else {
                    reader.skipField(wireType)
                }
            }
            return SabrReloadPlaybackContext(
                rawBytes = payload.copyOf(),
                token = token?.takeIf { it.isNotEmpty() },
            )
        }
    }
}

/** `video_streaming.SabrContextUpdate` (UMP Part 57): `1=type`, `2=scope`, `3=value`, `4=send_by_default`, `5=write_policy`. */
internal class SabrContextUpdateProto(
    val type: Int? = null,
    val scope: Int = 0,
    val value: ByteArray = ByteArray(0),
    val sendByDefault: Boolean = false,
    val writePolicy: Int = SabrContextWritePolicy.UNSPECIFIED,
) {
    override fun toString(): String =
        "SabrContextUpdateProto(type=$type, scope=$scope, value=[REDACTED len=${value.size}], " +
            "sendByDefault=$sendByDefault, writePolicy=$writePolicy)"

    companion object {
        fun decode(payload: ByteArray): SabrContextUpdateProto {
            val reader = SabrProtoReader(payload)
            var type: Int? = null
            var scope = 0
            var value = ByteArray(0)
            var sendByDefault = false
            var writePolicy = SabrContextWritePolicy.UNSPECIFIED
            while (reader.hasNext()) {
                val tag = reader.readTag()
                val wireType = SabrProtoWire.tagWireType(tag)
                when (SabrProtoWire.tagFieldNumber(tag)) {
                    1 -> if (wireType == SabrProtoWire.WIRE_TYPE_VARINT) type = reader.readInt32() else reader.skipField(wireType)
                    2 -> if (wireType == SabrProtoWire.WIRE_TYPE_VARINT) scope = reader.readInt32() else reader.skipField(wireType)
                    3 -> if (wireType == SabrProtoWire.WIRE_TYPE_LENGTH_DELIMITED) value = reader.readBytes() else reader.skipField(wireType)
                    4 -> if (wireType == SabrProtoWire.WIRE_TYPE_VARINT) sendByDefault = reader.readBool() else reader.skipField(wireType)
                    5 -> if (wireType == SabrProtoWire.WIRE_TYPE_VARINT) writePolicy = reader.readInt32() else reader.skipField(wireType)
                    else -> reader.skipField(wireType)
                }
            }
            return SabrContextUpdateProto(
                type = type,
                scope = scope,
                value = value,
                sendByDefault = sendByDefault,
                writePolicy = writePolicy,
            )
        }
    }
}

/** `video_streaming.StreamProtectionStatus` (UMP Part 58). */
internal data class SabrStreamProtectionStatus(
    val status: Int = SabrProtectionStatusCode.UNKNOWN,
    val maxRetries: Int = 0,
) {
    companion object {
        fun decode(payload: ByteArray): SabrStreamProtectionStatus {
            val reader = SabrProtoReader(payload)
            var status = SabrProtectionStatusCode.UNKNOWN
            var maxRetries = 0
            while (reader.hasNext()) {
                val tag = reader.readTag()
                val wireType = SabrProtoWire.tagWireType(tag)
                when (SabrProtoWire.tagFieldNumber(tag)) {
                    1 -> if (wireType == SabrProtoWire.WIRE_TYPE_VARINT) status = reader.readInt32() else reader.skipField(wireType)
                    2 -> if (wireType == SabrProtoWire.WIRE_TYPE_VARINT) maxRetries = reader.readInt32() else reader.skipField(wireType)
                    else -> reader.skipField(wireType)
                }
            }
            return SabrStreamProtectionStatus(status = status, maxRetries = maxRetries)
        }
    }
}

/** `video_streaming.SabrContextSendingPolicy` (UMP Part 59). Accepts both unpacked and packed repeated int32. */
internal data class SabrContextSendingPolicyProto(
    val startPolicy: List<Int> = emptyList(),
    val stopPolicy: List<Int> = emptyList(),
    val discardPolicy: List<Int> = emptyList(),
) {
    companion object {
        fun decode(payload: ByteArray): SabrContextSendingPolicyProto {
            val reader = SabrProtoReader(payload)
            val start = ArrayList<Int>(4)
            val stop = ArrayList<Int>(4)
            val discard = ArrayList<Int>(4)
            while (reader.hasNext()) {
                val tag = reader.readTag()
                val wireType = SabrProtoWire.tagWireType(tag)
                when (SabrProtoWire.tagFieldNumber(tag)) {
                    1 -> readRepeatedInt32(reader, wireType, start)
                    2 -> readRepeatedInt32(reader, wireType, stop)
                    3 -> readRepeatedInt32(reader, wireType, discard)
                    else -> reader.skipField(wireType)
                }
            }
            return SabrContextSendingPolicyProto(
                startPolicy = start,
                stopPolicy = stop,
                discardPolicy = discard,
            )
        }

        private fun readRepeatedInt32(reader: SabrProtoReader, wireType: Int, target: MutableList<Int>) {
            when (wireType) {
                SabrProtoWire.WIRE_TYPE_VARINT -> target.add(reader.readInt32())
                SabrProtoWire.WIRE_TYPE_LENGTH_DELIMITED -> reader.readPackedInt32Into(target)
                else -> reader.skipField(wireType)
            }
        }
    }
}
