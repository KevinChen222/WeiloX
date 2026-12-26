package com.amplayer.navidrome.core.mediacontainer

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64

/**
 * Deterministic virtual-track playback URI and compact stream-header codec for unencrypted
 * SACD ISO tracks.
 *
 * Encoded into `Song.path` during local library expansion (matching `LocalCuePlaybackPath`'s
 * virtual sub-track pattern) so `:core:playback` opens only the exact sector range
 * `[startLsn, startLsn + lengthLsn)` of the underlying ISO without bleeding across tracks.
 */
data class SacdIsoPlaybackPath(
    val sourceUri: String,
    val areaType: SacdAreaType,
    val trackNumber: Int,
    val startLsn: Long,
    val lengthLsn: Long,
    val sectorSize: Int,
    val sectorDataOffset: Int,
    val frameFormat: SacdFrameFormat,
    val channelCount: Int,
    val sampleRateHz: Int,
    val durationMs: Long,
    val encrypted: Boolean = false,
) {
    val trackStartByteOffset: Long get() = startLsn * sectorSize.toLong()
    val trackByteLength: Long get() = lengthLsn * sectorSize.toLong()

    fun encode(): String {
        val encodedUri = Base64.getUrlEncoder().withoutPadding()
            .encodeToString(sourceUri.toByteArray(Charsets.UTF_8))
        return buildString {
            append(PREFIX)
            append(encodedUri)
            append(':').append(areaType.code)
            append(':').append(trackNumber)
            append(':').append(startLsn)
            append(':').append(lengthLsn)
            append(':').append(sectorSize)
            append(':').append(sectorDataOffset)
            append(':').append(frameFormat.code)
            append(':').append(channelCount)
            append(':').append(sampleRateHz)
            append(':').append(durationMs)
            append(':').append(if (encrypted) 1 else 0)
        }
    }

    /**
     * Serializes a fixed 64-byte `"WLXSACD1"` binary header emitted at byte 0 of the virtual
     * SACD track stream so `DsdExtractor` can sniff and decode bounded SACD tracks identically
     * across `file://` and SAF `content://` sources.
     */
    fun toStreamHeaderBytes(): ByteArray {
        val buf = ByteBuffer.allocate(STREAM_HEADER_BYTES).order(ByteOrder.BIG_ENDIAN)
        buf.put(STREAM_MAGIC_BYTES) // 0..7
        buf.putInt(sectorSize) // 8..11
        buf.putInt(sectorDataOffset) // 12..15
        buf.putLong(startLsn) // 16..23
        buf.putLong(lengthLsn) // 24..31
        buf.putInt(sampleRateHz) // 32..35
        buf.put(channelCount.toByte()) // 36
        buf.put(frameFormat.code.toByte()) // 37
        buf.put((if (areaType == SacdAreaType.STEREO) 0 else 1).toByte()) // 38
        buf.put((if (encrypted) 1 else 0).toByte()) // 39
        buf.putLong(durationMs) // 40..47
        buf.putInt(trackNumber) // 48..51
        buf.putInt(0) // 52..55 reserved
        buf.putLong(0L) // 56..63 reserved
        return buf.array()
    }

    companion object {
        const val PREFIX: String = "local-sacd:v1:"
        const val STREAM_HEADER_BYTES: Int = 64
        const val STREAM_MAGIC_HI: Int = 0x574C5853 // "WLXS"
        const val STREAM_MAGIC_LO: Int = 0x41434431 // "ACD1"
        private val STREAM_MAGIC_BYTES: ByteArray = "WLXSACD1".toByteArray(Charsets.ISO_8859_1)

        fun isSacdUri(raw: String?): Boolean = raw != null && raw.startsWith(PREFIX)

        fun sourceUri(raw: String?): String? = decode(raw)?.sourceUri ?: raw

        fun decode(raw: String?): SacdIsoPlaybackPath? {
            if (raw == null || !raw.startsWith(PREFIX)) return null
            val parts = raw.removePrefix(PREFIX).split(':')
            if (parts.size != 12) return null
            val uri = runCatching {
                String(Base64.getUrlDecoder().decode(parts[0]), Charsets.UTF_8)
            }.getOrNull()?.takeIf { it.isNotBlank() } ?: return null
            val area = SacdAreaType.fromCode(parts[1]) ?: return null
            val trackNumber = parts[2].toIntOrNull()?.takeIf { it in 1..255 } ?: return null
            val startLsn = parts[3].toLongOrNull()?.takeIf { it >= 0L } ?: return null
            val lengthLsn = parts[4].toLongOrNull()?.takeIf { it > 0L } ?: return null
            val sectorSize = parts[5].toIntOrNull()?.takeIf {
                it == SacdIsoParser.SECTOR_SIZE_2048 || it == SacdIsoParser.SECTOR_SIZE_2064
            } ?: return null
            val dataOffset = parts[6].toIntOrNull()?.takeIf { it in 0..(sectorSize - 2048) } ?: return null
            val frameFormat = parts[7].toIntOrNull()?.let(SacdFrameFormat::fromCode) ?: return null
            val channels = parts[8].toIntOrNull()?.takeIf { it in 1..8 } ?: return null
            val sampleRateHz = parts[9].toIntOrNull()?.takeIf { it > 0 } ?: return null
            val durationMs = parts[10].toLongOrNull()?.takeIf { it >= 0L } ?: return null
            val encrypted = when (parts[11]) {
                "0" -> false
                "1" -> true
                else -> return null
            }
            return SacdIsoPlaybackPath(
                sourceUri = uri,
                areaType = area,
                trackNumber = trackNumber,
                startLsn = startLsn,
                lengthLsn = lengthLsn,
                sectorSize = sectorSize,
                sectorDataOffset = dataOffset,
                frameFormat = frameFormat,
                channelCount = channels,
                sampleRateHz = sampleRateHz,
                durationMs = durationMs,
                encrypted = encrypted,
            )
        }

        fun fromStreamHeaderBytes(header: ByteArray, offset: Int = 0): SacdIsoPlaybackPath? {
            if (offset < 0 || offset + STREAM_HEADER_BYTES > header.size) return null
            val buf = ByteBuffer.wrap(header, offset, STREAM_HEADER_BYTES).order(ByteOrder.BIG_ENDIAN)
            if (buf.getInt(offset) != STREAM_MAGIC_HI || buf.getInt(offset + 4) != STREAM_MAGIC_LO) {
                return null
            }
            val sectorSize = buf.getInt(offset + 8)
            val dataOffset = buf.getInt(offset + 12)
            val startLsn = buf.getLong(offset + 16)
            val lengthLsn = buf.getLong(offset + 24)
            val sampleRateHz = buf.getInt(offset + 32)
            val channels = buf.get(offset + 36).toInt() and 0xFF
            val frameFormat = SacdFrameFormat.fromCode(buf.get(offset + 37).toInt() and 0xFF) ?: return null
            val area = if ((buf.get(offset + 38).toInt() and 0xFF) == 0) {
                SacdAreaType.STEREO
            } else {
                SacdAreaType.MULTICHANNEL
            }
            val encrypted = (buf.get(offset + 39).toInt() and 0xFF) != 0
            val durationMs = buf.getLong(offset + 40)
            val trackNumber = buf.getInt(offset + 48)
            if (sectorSize != SacdIsoParser.SECTOR_SIZE_2048 && sectorSize != SacdIsoParser.SECTOR_SIZE_2064) {
                return null
            }
            if (dataOffset !in 0..(sectorSize - 2048) || startLsn < 0L || lengthLsn <= 0L) return null
            if (channels !in 1..8 || sampleRateHz <= 0 || durationMs < 0L) return null
            return SacdIsoPlaybackPath(
                sourceUri = "",
                areaType = area,
                trackNumber = trackNumber.coerceAtLeast(1),
                startLsn = startLsn,
                lengthLsn = lengthLsn,
                sectorSize = sectorSize,
                sectorDataOffset = dataOffset,
                frameFormat = frameFormat,
                channelCount = channels,
                sampleRateHz = sampleRateHz,
                durationMs = durationMs,
                encrypted = encrypted,
            )
        }
    }
}
