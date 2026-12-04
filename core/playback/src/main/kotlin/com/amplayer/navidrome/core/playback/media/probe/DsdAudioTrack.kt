package com.amplayer.navidrome.core.playback.media.probe

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel

/** Sony DSF file format and Philips DSDIFF 1.5. */
internal object DsdAudioTrack {
    fun read(channel: FileChannel, start: Long, length: Long): AudioTrackInfo? = parseOrNull {
        if (start < 0 || length < 12 || length > Long.MAX_VALUE - start) return@parseOrNull null
        val asset = DsdAsset(channel, start, length)
        when (asset.read(0, 4).fourCc()) {
            "DSD " -> readDsf(asset)
            "FRM8" -> readDff(asset)
            else -> null
        }
    }

    private fun readDsf(asset: DsdAsset): AudioTrackInfo? {
        val header = asset.read(4, 24).order(ByteOrder.LITTLE_ENDIAN)
        if (header.long != 28L || header.long != asset.length) return null
        val metadataOffset = header.long
        val fmt = asset.read(28, 52).order(ByteOrder.LITTLE_ENDIAN)
        if (fmt.fourCc() != "fmt " || fmt.long != 52L || fmt.int != 1 || fmt.int != 0) return null
        val channelType = fmt.int
        val channels = fmt.int
        val rate = fmt.int
        val bitOrder = fmt.int // Both supported values describe one bit per channel sample.
        val samples = fmt.long
        val blockSize = fmt.int
        if (channels !in 1..7 || rate <= 0 || samples <= 0 || bitOrder !in setOf(1, 8) || blockSize <= 0) return null
        val data = asset.read(80, 12).order(ByteOrder.LITTLE_ENDIAN)
        if (data.fourCc() != "data") return null
        val dataSize = data.long
        val requiredBytes = Math.multiplyExact((samples - 1) / 8 + 1, channels.toLong())
        if (dataSize !in 12..(asset.length - 80) || dataSize - 12 < requiredBytes) return null
        if (metadataOffset != 0L && metadataOffset !in (80 + dataSize)..asset.length) return null
        val layout = dsfLayouts.getOrNull(channelType)?.takeIf { it.size == channels }?.joinToString(" / ")
        return dsdInfo(AudioCodec.DSD, rate, channels, layout)
    }

    private fun readDff(asset: DsdAsset): AudioTrackInfo? {
        val header = asset.read(4, 12)
        val size = header.long
        if (size !in 4..(asset.length - 12) || header.fourCc() != "DSD ") return null
        val chunks = asset.chunks(16, 12 + size)
        val properties = chunks.singleOrNull { it.type == "PROP" } ?: return null
        if (properties.size < 4 || asset.read(properties.start, 4).fourCc() != "SND ") return null
        val sound = asset.chunks(properties.start + 4, properties.start + properties.size)
        val rateChunk = sound.singleOrNull { it.type == "FS  " && it.size == 4L } ?: return null
        val channelsChunk = sound.singleOrNull { it.type == "CHNL" && it.size >= 2 } ?: return null
        val compression = sound.singleOrNull { it.type == "CMPR" && it.size >= 5 } ?: return null
        val rate = asset.read(rateChunk.start, 4).int
        val channels = asset.read(channelsChunk.start, 2).u16
        if (rate <= 0 || channels == 0 || channelsChunk.size != 2L + channels * 4L) return null
        val layout = if (channels <= dffSpeakers.values.toSet().size) {
            val ids = asset.read(channelsChunk.start + 2, channels * 4)
            val speakers = List(channels) { dffSpeakers[ids.fourCc()] }
            speakers.filterNotNull().takeIf { it.size == channels && it.distinct().size == channels }
                ?.joinToString(" / ")
        } else null
        return when (asset.read(compression.start, 4).fourCc()) {
            "DSD " -> {
                val payload = chunks.singleOrNull { it.type == "DSD " } ?: return null
                if (payload.size <= 0 || payload.size % channels != 0L) return null
                dsdInfo(AudioCodec.DSD, rate, channels, layout)
            }
            "DST " -> {
                if (chunks.none { it.type == "DST " && it.size > 0 }) return null
                dsdInfo(AudioCodec.DST, rate, channels, layout)
            }
            else -> null
        }
    }

    private val dsfLayouts = listOf(
        emptyList(), listOf("FC"), listOf("FL", "FR"), listOf("FL", "FR", "FC"),
        listOf("FL", "FR", "BL", "BR"), listOf("FL", "FR", "FC", "BC"),
        listOf("FL", "FR", "FC", "BL", "BR"), listOf("FL", "FR", "FC", "LFE", "BL", "BR"),
    )
    private val dffSpeakers = mapOf(
        "SLFT" to "FL", "SRGT" to "FR", "MLFT" to "FL", "MRGT" to "FR",
        "C   " to "FC", "LFE " to "LFE", "LS  " to "SL", "RS  " to "SR",
    )

    private fun dsdInfo(codec: AudioCodec, rate: Int, channels: Int, layout: String?): AudioTrackInfo = AudioTrackInfo(
        codec = codec,
        sampleRateHz = rate,
        channelCount = channels,
        channelLayout = layout,
        bitDepth = 1,
        averageBitrateBps = (rate.toLong() * channels).takeIf { codec == AudioCodec.DSD },
    )

    private data class Chunk(val type: String, val start: Long, val size: Long)

    private class DsdAsset(private val channel: FileChannel, private val start: Long, val length: Long) {
        fun read(offset: Long, count: Int): ByteBuffer {
            require(offset >= 0 && offset <= length && count <= length - offset)
            val buffer = ByteBuffer.allocate(count)
            while (buffer.hasRemaining()) {
                if (channel.read(buffer, start + offset + buffer.position()) <= 0) throw java.io.EOFException()
            }
            return buffer.apply { flip() }
        }

        fun chunks(start: Long, end: Long): List<Chunk> = buildList {
            var offset = start
            while (offset < end) {
                require(size < 4096 && end - offset >= 12)
                val header = read(offset, 12)
                val type = header.fourCc()
                val size = header.long
                val payload = offset + 12
                require(size in 0..(end - payload) && (size and 1) <= end - payload - size)
                add(Chunk(type, payload, size))
                offset = payload + size + (size and 1)
            }
        }
    }
}
