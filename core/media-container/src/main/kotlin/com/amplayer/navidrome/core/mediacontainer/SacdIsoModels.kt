package com.amplayer.navidrome.core.mediacontainer

/**
 * Thrown when an SACD ISO image uses copy-protection / PSP encryption. Only unencrypted
 * Scarlet Book SACD ISO images are supported.
 */
class SacdEncryptedIsoException(
    message: String = "Encrypted SACD ISO images are not supported",
) : IllegalStateException(message)

/**
 * Thrown when an SACD ISO container or audio sector is structurally malformed or truncated.
 */
class SacdIsoFormatException(
    message: String,
    cause: Throwable? = null,
) : IllegalArgumentException(message, cause)

enum class SacdAreaType(val code: String, val badgeLabel: String) {
    STEREO(code = "2ch", badgeLabel = "Stereo"),
    MULTICHANNEL(code = "mch", badgeLabel = "Multi-Ch"),
    ;

    companion object {
        fun fromCode(code: String): SacdAreaType? = when (code.lowercase()) {
            "2ch", "stereo" -> STEREO
            "mch", "multich", "multichannel" -> MULTICHANNEL
            else -> null
        }
    }
}

enum class SacdFrameFormat(val code: Int, val isDst: Boolean) {
    DST(code = 0, isDst = true),
    DSD_3_IN_14(code = 2, isDst = false),
    DSD_3_IN_16(code = 3, isDst = false),
    ;

    companion object {
        fun fromCode(code: Int): SacdFrameFormat? = when (code) {
            0 -> DST
            2 -> DSD_3_IN_14
            3 -> DSD_3_IN_16
            else -> null
        }
    }
}

data class SacdTrackInfo(
    val trackNumber: Int,
    val areaType: SacdAreaType,
    val startLsn: Long,
    val lengthLsn: Long,
    val startTimeFrames75: Long,
    val durationMs: Long,
    val title: String? = null,
    val performer: String? = null,
    val songwriter: String? = null,
    val composer: String? = null,
    val arranger: String? = null,
    val message: String? = null,
    val extraMessage: String? = null,
    val isrc: String? = null,
    val channelCount: Int,
    val sampleRateHz: Int,
    val frameFormat: SacdFrameFormat,
) {
    val isDst: Boolean get() = frameFormat.isDst
}

data class SacdAreaInfo(
    val areaType: SacdAreaType,
    val channelCount: Int,
    val loudspeakerConfig: Int,
    val sampleRateHz: Int,
    val frameFormat: SacdFrameFormat,
    val maxByteRate: Long,
    val totalPlaytimeMs: Long,
    val trackStartLsn: Long,
    val trackEndLsn: Long,
    val tracks: List<SacdTrackInfo>,
) {
    val isDst: Boolean get() = frameFormat.isDst
}

data class SacdIsoDiscInfo(
    val sectorSize: Int,
    val sectorDataOffset: Int,
    val isHybrid: Boolean,
    val isEncrypted: Boolean,
    val encryptionReason: String? = null,
    val albumTitle: String? = null,
    val albumArtist: String? = null,
    val albumPublisher: String? = null,
    val albumCopyright: String? = null,
    val discTitle: String? = null,
    val discArtist: String? = null,
    val discPublisher: String? = null,
    val discCopyright: String? = null,
    val albumCatalogNumber: String? = null,
    val discCatalogNumber: String? = null,
    val discSequenceNumber: Int = 1,
    val albumSetSize: Int = 1,
    val releaseYear: Int? = null,
    val releaseMonth: Int? = null,
    val releaseDay: Int? = null,
    val genre: String? = null,
    val areas: List<SacdAreaInfo> = emptyList(),
) {
    /**
     * Deterministic default area: Stereo 2-channel when present, otherwise Multi-Channel.
     */
    val preferredArea: SacdAreaInfo?
        get() = areas.firstOrNull { it.areaType == SacdAreaType.STEREO }
            ?: areas.firstOrNull { it.areaType == SacdAreaType.MULTICHANNEL }

    val stereoArea: SacdAreaInfo?
        get() = areas.firstOrNull { it.areaType == SacdAreaType.STEREO }

    val multichannelArea: SacdAreaInfo?
        get() = areas.firstOrNull { it.areaType == SacdAreaType.MULTICHANNEL }
}

/**
 * Decoded SACD audio sector header and packet descriptors for a single 2048-byte sector payload.
 */
data class SacdAudioPacketDescriptor(
    val frameStart: Boolean,
    val dataType: Int,
    val payloadOffset: Int,
    val payloadLength: Int,
)

data class SacdAudioSectorLayout(
    val dstEncoded: Boolean,
    val frameInfoCount: Int,
    val packets: List<SacdAudioPacketDescriptor>,
)

object SacdAudioSectorParser {
    const val SECTOR_PAYLOAD_BYTES: Int = 2048
    const val RAW_SECTOR_BYTES: Int = 2064
    const val RAW_SECTOR_DATA_OFFSET: Int = 12
    const val DATA_TYPE_AUDIO: Int = 2
    const val DATA_TYPE_SUPPLEMENTARY: Int = 3
    const val DATA_TYPE_PADDING: Int = 7

    /**
     * Parses a 2048-byte SACD audio sector header and packet table. Returns `null` when the
     * header violates Scarlet Book bounds or mismatches [expectedDst] (e.g. encrypted sector).
     */
    fun parse(
        sectorPayload: ByteArray,
        offset: Int = 0,
        expectedDst: Boolean? = null,
    ): SacdAudioSectorLayout? {
        if (offset < 0 || offset + SECTOR_PAYLOAD_BYTES > sectorPayload.size) return null
        val b0 = sectorPayload[offset].toInt() and 0xFF
        val packetInfoCount = (b0 ushr 5) and 0x07
        val frameInfoCount = (b0 ushr 2) and 0x07
        val dstEncoded = (b0 and 0x01) == 1
        if (expectedDst != null && dstEncoded != expectedDst) return null
        if (packetInfoCount == 0) return null

        val frameInfoEntryBytes = if (dstEncoded) 4 else 3
        val headerSize = 1 + packetInfoCount * 2 + frameInfoCount * frameInfoEntryBytes
        if (headerSize >= SECTOR_PAYLOAD_BYTES) return null

        var payloadCursor = headerSize
        val packets = ArrayList<SacdAudioPacketDescriptor>(packetInfoCount)
        var hasAudio = false
        for (i in 0 until packetInfoCount) {
            val infoPos = offset + 1 + i * 2
            val word = ((sectorPayload[infoPos].toInt() and 0xFF) shl 8) or
                (sectorPayload[infoPos + 1].toInt() and 0xFF)
            val frameStart = ((word ushr 15) and 1) == 1
            val dataType = (word ushr 11) and 0x07
            val length = word and 0x07FF
            if (dataType != DATA_TYPE_AUDIO && dataType != DATA_TYPE_SUPPLEMENTARY && dataType != DATA_TYPE_PADDING) {
                return null
            }
            if (payloadCursor + length > SECTOR_PAYLOAD_BYTES) return null
            if (dataType == DATA_TYPE_AUDIO && length > 0) {
                hasAudio = true
            }
            packets += SacdAudioPacketDescriptor(
                frameStart = frameStart,
                dataType = dataType,
                payloadOffset = offset + payloadCursor,
                payloadLength = length,
            )
            payloadCursor += length
        }
        if (!hasAudio) return null
        return SacdAudioSectorLayout(
            dstEncoded = dstEncoded,
            frameInfoCount = frameInfoCount,
            packets = packets,
        )
    }
}
