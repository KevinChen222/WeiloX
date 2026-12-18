package com.amplayer.navidrome.core.playback.stream.sabr

/**
 * Shared SABR wire constants and outbound Protobuf request models (`proto2` wire codecs).
 *
 * Field numbers and wire types match `LuanRT/googlevideo@main` (`protos/misc/common.proto` and
 * `protos/video_streaming` proto definitions). Every sensitive field is redacted in `toString()`.
 */
internal object SabrEnabledTrackTypes {
    const val AUDIO_AND_VIDEO: Int = 0
    const val AUDIO_ONLY: Int = 1
    const val VIDEO_ONLY: Int = 2
    const val SERVER_FORMAT_FILTER: Int = 3
    const val AUDIO_VIDEO_AND_CAPTION: Int = 7
}

internal object SabrCompressionType {
    const val UNKNOWN: Int = 0
    const val GZIP: Int = 1
    const val BROTLI: Int = 2
}

internal object SabrContextWritePolicy {
    const val UNSPECIFIED: Int = 0
    const val OVERWRITE: Int = 1
    const val KEEP_EXISTING: Int = 2
}

internal object SabrProtectionStatusCode {
    const val UNKNOWN: Int = 0
    const val OK: Int = 1
    const val ATTESTATION_PENDING: Int = 2
    const val ATTESTATION_REQUIRED: Int = 3
}

/** `misc.FormatId`: `1=itag(int32)`, `2=last_modified(uint64)`, `3=xtags(string)`. */
internal data class SabrFormatId(
    val itag: Int = 0,
    val lastModified: Long? = null,
    val xtags: String = "",
) {
    fun formatKey(): String = "$itag:$xtags"

    fun encodeTo(writer: SabrProtoWriter) {
        if (itag != 0) {
            writer.writeInt32(1, itag)
        }
        if (lastModified != null) {
            writer.writeUInt64(2, lastModified)
        }
        if (xtags.isNotEmpty()) {
            writer.writeString(3, xtags)
        }
    }

    companion object {
        fun decode(reader: SabrProtoReader): SabrFormatId {
            var itag = 0
            var hasLastModified = false
            var lastModified = 0L
            var xtags = ""
            while (reader.hasNext()) {
                val tag = reader.readTag()
                val wireType = SabrProtoWire.tagWireType(tag)
                when (SabrProtoWire.tagFieldNumber(tag)) {
                    1 -> if (wireType == SabrProtoWire.WIRE_TYPE_VARINT) itag = reader.readInt32() else reader.skipField(wireType)
                    2 -> if (wireType == SabrProtoWire.WIRE_TYPE_VARINT) {
                        lastModified = reader.readUInt64()
                        hasLastModified = true
                    } else {
                        reader.skipField(wireType)
                    }
                    3 -> if (wireType == SabrProtoWire.WIRE_TYPE_LENGTH_DELIMITED) xtags = reader.readString() else reader.skipField(wireType)
                    else -> reader.skipField(wireType)
                }
            }
            return SabrFormatId(
                itag = itag,
                lastModified = if (hasLastModified) lastModified else null,
                xtags = xtags,
            )
        }
    }
}

/** `video_streaming.TimeRange`: `1=start_ticks(int64)`, `2=duration_ticks(int64)`, `3=timescale(int32)`. */
internal data class SabrTimeRange(
    val startTicks: Long = 0L,
    val durationTicks: Long = 0L,
    val timescale: Int = 1000,
) {
    fun encodeTo(writer: SabrProtoWriter) {
        writer.writeInt64(1, startTicks)
        writer.writeInt64(2, durationTicks)
        writer.writeInt32(3, timescale)
    }

    companion object {
        fun decode(reader: SabrProtoReader): SabrTimeRange {
            var startTicks = 0L
            var durationTicks = 0L
            var timescale = 0
            while (reader.hasNext()) {
                val tag = reader.readTag()
                val wireType = SabrProtoWire.tagWireType(tag)
                when (SabrProtoWire.tagFieldNumber(tag)) {
                    1 -> if (wireType == SabrProtoWire.WIRE_TYPE_VARINT) startTicks = reader.readInt64() else reader.skipField(wireType)
                    2 -> if (wireType == SabrProtoWire.WIRE_TYPE_VARINT) durationTicks = reader.readInt64() else reader.skipField(wireType)
                    3 -> if (wireType == SabrProtoWire.WIRE_TYPE_VARINT) timescale = reader.readInt32() else reader.skipField(wireType)
                    else -> reader.skipField(wireType)
                }
            }
            return SabrTimeRange(startTicks = startTicks, durationTicks = durationTicks, timescale = timescale)
        }
    }
}

/** `misc.Range`: `1=legacy_start`, `2=legacy_end`, `3=start`, `4=end`. */
internal data class SabrByteRange(
    val start: Int = 0,
    val end: Int = 0,
) {
    companion object {
        fun decode(reader: SabrProtoReader): SabrByteRange {
            var legacyStart: Int? = null
            var legacyEnd: Int? = null
            var start: Int? = null
            var end: Int? = null
            while (reader.hasNext()) {
                val tag = reader.readTag()
                val wireType = SabrProtoWire.tagWireType(tag)
                when (SabrProtoWire.tagFieldNumber(tag)) {
                    1 -> if (wireType == SabrProtoWire.WIRE_TYPE_VARINT) legacyStart = reader.readInt32() else reader.skipField(wireType)
                    2 -> if (wireType == SabrProtoWire.WIRE_TYPE_VARINT) legacyEnd = reader.readInt32() else reader.skipField(wireType)
                    3 -> if (wireType == SabrProtoWire.WIRE_TYPE_VARINT) start = reader.readInt32() else reader.skipField(wireType)
                    4 -> if (wireType == SabrProtoWire.WIRE_TYPE_VARINT) end = reader.readInt32() else reader.skipField(wireType)
                    else -> reader.skipField(wireType)
                }
            }
            return SabrByteRange(
                start = start ?: legacyStart ?: 0,
                end = end ?: legacyEnd ?: 0,
            )
        }
    }
}

/**
 * `video_streaming.BufferedRange`:
 * `1=format_id(req)`, `2=start_time_ms(req int64)`, `3=duration_ms(req int64)`,
 * `4=start_segment_index(req int32)`, `5=end_segment_index(req int32)`, `6=time_range(opt)`.
 */
internal data class SabrBufferedRange(
    val formatId: SabrFormatId,
    val startTimeMs: Long,
    val durationMs: Long,
    val startSegmentIndex: Int,
    val endSegmentIndex: Int,
    val timeRange: SabrTimeRange? = SabrTimeRange(
        startTicks = startTimeMs,
        durationTicks = durationMs,
        timescale = 1000,
    ),
) {
    fun encodeTo(writer: SabrProtoWriter) {
        writer.writeMessage(1) { formatId.encodeTo(this) }
        writer.writeInt64(2, startTimeMs)
        writer.writeInt64(3, durationMs)
        writer.writeInt32(4, startSegmentIndex)
        writer.writeInt32(5, endSegmentIndex)
        if (timeRange != null) {
            writer.writeMessage(6) { timeRange.encodeTo(this) }
        }
    }
}

/** `video_streaming.MediaCapabilities.AudioFormatCapability`. */
internal data class SabrAudioFormatCapability(
    val audioCodec: Int,
    val numChannels: Int? = null,
    val maxBitrateBps: Int? = null,
    val spatialCapabilityBitmask: Int? = null,
) {
    fun encodeTo(writer: SabrProtoWriter) {
        writer.writeInt32(1, audioCodec)
        numChannels?.let { writer.writeInt32(2, it) }
        maxBitrateBps?.let { writer.writeInt32(3, it) }
        spatialCapabilityBitmask?.let { writer.writeInt32(6, it) }
    }

    companion object {
        const val CODEC_AAC: Int = 1
        const val CODEC_OPUS: Int = 3
        const val CODEC_EAC3: Int = 5
        const val CODEC_AC3: Int = 7

        fun audioCodecIdForMimeAndCodecs(codecs: String?, mimeType: String?): Int? {
            val normalizedCodecs = codecs?.trim()?.lowercase().orEmpty()
            val normalizedMime = mimeType?.trim()?.lowercase().orEmpty()
            return when {
                "opus" in normalizedCodecs || "opus" in normalizedMime -> CODEC_OPUS
                "mp4a" in normalizedCodecs || "aac" in normalizedCodecs || "aac" in normalizedMime -> CODEC_AAC
                "ec-3" in normalizedCodecs || "eac3" in normalizedCodecs || "eac3" in normalizedMime -> CODEC_EAC3
                "ac-3" in normalizedCodecs || "ac3" in normalizedCodecs || "ac3" in normalizedMime -> CODEC_AC3
                else -> null
            }
        }
    }
}

/** `video_streaming.MediaCapabilities`: `2=audio_format_capabilities(rep)`. */
internal data class SabrMediaCapabilities(
    val audioFormatCapabilities: List<SabrAudioFormatCapability> = emptyList(),
) {
    fun encodeTo(writer: SabrProtoWriter) {
        for (cap in audioFormatCapabilities) {
            writer.writeMessage(2) { cap.encodeTo(this) }
        }
    }
}

/** `video_streaming.ClientAbrState` (audio-only VoD fields). */
internal data class SabrClientAbrState(
    val playerTimeMs: Long = 0L,
    val bandwidthEstimateBytesPerSec: Long? = null,
    val timeSinceLastSeekMs: Long = 0L,
    val elapsedWallTimeMs: Long = 0L,
    val timeSinceLastActionMs: Long = 0L,
    val playbackRate: Float = 1.0f,
    val visibility: Int = 2,
    val clientViewportIsFlexible: Boolean = false,
    val enabledTrackTypesBitfield: Int = SabrEnabledTrackTypes.AUDIO_ONLY,
    val drcEnabled: Boolean = false,
    val audioTrackId: String? = null,
    val enableSabrHostFallback: Boolean = true,
    val enableVoiceBoost: Boolean? = null,
    val supportsChangeType: Boolean = false,
    val mediaCapabilities: SabrMediaCapabilities? = null,
    val lastManualDirection: Int? = null,
) {
    fun encodeTo(writer: SabrProtoWriter) {
        lastManualDirection?.let { writer.writeSInt32(14, it) }
        writer.writeBool(22, clientViewportIsFlexible)
        bandwidthEstimateBytesPerSec?.takeIf { it > 0L }?.let { writer.writeInt64(23, it) }
        writer.writeInt64(28, playerTimeMs.coerceAtLeast(0L))
        writer.writeInt64(29, timeSinceLastSeekMs.coerceAtLeast(0L))
        writer.writeInt32(34, visibility)
        writer.writeFloat(35, playbackRate)
        writer.writeInt64(36, elapsedWallTimeMs.coerceAtLeast(0L))
        if (mediaCapabilities != null && mediaCapabilities.audioFormatCapabilities.isNotEmpty()) {
            writer.writeMessage(38) { mediaCapabilities.encodeTo(this) }
        }
        writer.writeInt64(39, timeSinceLastActionMs.coerceAtLeast(0L))
        writer.writeInt32(40, enabledTrackTypesBitfield)
        writer.writeBool(46, drcEnabled)
        audioTrackId?.takeIf { it.isNotBlank() }?.let { writer.writeString(69, it) }
        writer.writeBool(71, enableSabrHostFallback)
        enableVoiceBoost?.let { writer.writeBool(76, it) }
        writer.writeBool(85, supportsChangeType)
    }
}

/** `video_streaming.StreamerContext.ClientInfo`. */
internal data class SabrClientInfoProto(
    val clientName: Int,
    val clientVersion: String,
    val hl: String? = null,
    val deviceMake: String? = null,
    val deviceModel: String? = null,
    val osName: String? = null,
    val osVersion: String? = null,
) {
    fun encodeTo(writer: SabrProtoWriter) {
        hl?.takeIf { it.isNotBlank() }?.let { writer.writeString(1, it) }
        deviceMake?.takeIf { it.isNotBlank() }?.let { writer.writeString(12, it) }
        deviceModel?.takeIf { it.isNotBlank() }?.let { writer.writeString(13, it) }
        writer.writeInt32(16, clientName)
        if (clientVersion.isNotBlank()) {
            writer.writeString(17, clientVersion)
        }
        osName?.takeIf { it.isNotBlank() }?.let { writer.writeString(18, it) }
        osVersion?.takeIf { it.isNotBlank() }?.let { writer.writeString(19, it) }
    }
}

/**
 * `video_streaming.StreamerContext.SabrContext`:
 * `1=type(int32)`, `2=value(bytes)` (note field 2 vs `SabrContextUpdate`'s field 3!).
 */
internal class SabrContextProto(
    val type: Int,
    val value: ByteArray,
) {
    fun encodeTo(writer: SabrProtoWriter) {
        writer.writeInt32(1, type)
        writer.writeBytes(2, value)
    }

    override fun toString(): String = "SabrContextProto(type=$type, value=[REDACTED len=${value.size}])"
}

/** `video_streaming.StreamerContext`. */
internal class SabrStreamerContextProto(
    val clientInfo: SabrClientInfoProto? = null,
    val poToken: ByteArray? = null,
    val playbackCookie: ByteArray? = null,
    val sabrContexts: List<SabrContextProto> = emptyList(),
    val unsentSabrContexts: List<Int> = emptyList(),
) {
    fun encodeTo(writer: SabrProtoWriter) {
        if (clientInfo != null) {
            writer.writeMessage(1) { clientInfo.encodeTo(this) }
        }
        if (poToken != null && poToken.isNotEmpty()) {
            writer.writeBytes(2, poToken)
        }
        if (playbackCookie != null && playbackCookie.isNotEmpty()) {
            writer.writeBytes(3, playbackCookie)
        }
        for (ctx in sabrContexts) {
            writer.writeMessage(5) { ctx.encodeTo(this) }
        }
        for (unsentType in unsentSabrContexts) {
            writer.writeInt32(6, unsentType)
        }
    }

    override fun toString(): String =
        "SabrStreamerContextProto(hasClientInfo=${clientInfo != null}, hasPoToken=${poToken != null}, " +
            "hasPlaybackCookie=${playbackCookie != null}, sabrContexts=${sabrContexts.size}, " +
            "unsentSabrContexts=${unsentSabrContexts.size})"
}

/** `video_streaming.VideoPlaybackAbrRequest`. */
internal class VideoPlaybackAbrRequestProto(
    val clientAbrState: SabrClientAbrState,
    val initializationFormatIds: List<SabrFormatId> = emptyList(),
    val bufferedRanges: List<SabrBufferedRange> = emptyList(),
    val mediaStartTimeMs: Long? = null,
    val videoPlaybackUstreamerConfig: ByteArray,
    val selectedAudioFormatIds: List<SabrFormatId> = emptyList(),
    val selectedVideoFormatIds: List<SabrFormatId> = emptyList(),
    val selectedCaptionFormatIds: List<SabrFormatId> = emptyList(),
    val streamerContext: SabrStreamerContextProto? = null,
    val lastAudioItag: Int? = null,
) {
    fun encode(): ByteArray = SabrProtoWire.encodeMessage {
        writeMessage(1) { clientAbrState.encodeTo(this) }
        for (fmt in initializationFormatIds) {
            writeMessage(2) { fmt.encodeTo(this) }
        }
        for (range in bufferedRanges) {
            writeMessage(3) { range.encodeTo(this) }
        }
        mediaStartTimeMs?.let { writeUInt64(4, it) }
        if (videoPlaybackUstreamerConfig.isNotEmpty()) {
            writeBytes(5, videoPlaybackUstreamerConfig)
        }
        for (fmt in selectedAudioFormatIds) {
            writeMessage(16) { fmt.encodeTo(this) }
        }
        for (fmt in selectedVideoFormatIds) {
            writeMessage(17) { fmt.encodeTo(this) }
        }
        for (fmt in selectedCaptionFormatIds) {
            writeMessage(18) { fmt.encodeTo(this) }
        }
        if (streamerContext != null) {
            writeMessage(19) { streamerContext.encodeTo(this) }
        }
        lastAudioItag?.takeIf { it > 0 }?.let { writeInt32(23, it) }
    }

    override fun toString(): String =
        "VideoPlaybackAbrRequestProto(playerTimeMs=${clientAbrState.playerTimeMs}, " +
            "initFormats=${initializationFormatIds.size}, bufferedRanges=${bufferedRanges.size}, " +
            "selectedAudio=${selectedAudioFormatIds.size}, configLen=${videoPlaybackUstreamerConfig.size})"
}
