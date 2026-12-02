package com.amplayer.navidrome.local

import com.amplayer.navidrome.core.model.AudioFormat
import java.io.EOFException
import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

/**
 * Pure-Kotlin ISO BMFF (`.m4a`/`.mp4`) audio track metadata extracted strictly from the `"soun"`
 * track's sample description (`stsd`) and sample tables (`stsz`/`stz2`/`stts`/`mdhd`), excluding
 * container atoms, cover artwork (`covr`), and non-audio tracks from bitrate math.
 */
internal data class LocalIsoAudioTrackSummary(
    val mimeType: String? = null,
    val averageBitrateBps: Long? = null,
    val sampleRateHz: Int? = null,
    val bitDepth: Int? = null,
    val channelCount: Int? = null,
    val isDolbyAtmos: Boolean = false,
) {
    val bitRateKbps: Int?
        get() = AudioFormat.bpsToRoundedKbps(averageBitrateBps)
}

internal object LocalIsoAudioTrackReader {
    fun read(channel: FileChannel, start: Long = 0L, length: Long = channel.size() - start): LocalIsoAudioTrackSummary? {
        if (start < 0L || length < 8L || length > Long.MAX_VALUE - start) return null
        return read(length) { offset, target ->
            val initialPosition = target.position()
            while (target.hasRemaining()) {
                val filePosition = start + offset + (target.position() - initialPosition)
                if (channel.read(target, filePosition) <= 0) throw EOFException()
            }
        }
    }

    internal fun read(length: Long, readAt: (Long, ByteBuffer) -> Unit): LocalIsoAudioTrackSummary? {
        if (length < 8L) return null
        fun readFully(offset: Long, target: ByteBuffer) {
            val end = target.limit()
            if (!target.hasRemaining()) return
            readAt(offset, target)
            if (target.limit() != end || target.position() != end) throw EOFException()
            target.flip()
        }

        var position = 0L
        var mediaBytes = 0L
        var movie: ByteBuffer? = null
        var fragmented = false
        val header = ByteBuffer.allocate(16)
        var boxCount = 0
        try {
            while (position < length) {
                if (++boxCount > 4096 || length - position < 8L) return null
                header.clear().limit(8)
                readFully(position, header)
                val size32 = header.u32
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
        } catch (_: Exception) {
            return null
        }

        val moov = movie ?: return null
        val tracks = parseOrNull {
            val children = moov.boxes()
            val complete = !fragmented && children.none { it.type == "mvex" }
            children.filter { it.type == "trak" }.mapNotNull { trak ->
                parseOrNull { parseAudioTrack(trak.payload, complete, mediaBytes) }
            }
        }.orEmpty()
        if (tracks.isEmpty()) return null
        return tracks.firstOrNull { it.isDolbyAtmos }
            ?: tracks.firstOrNull { it.mimeType != null }
            ?: tracks.first()
    }

    private fun parseAudioTrack(
        track: ByteBuffer,
        complete: Boolean,
        mediaBytes: Long,
    ): LocalIsoAudioTrackSummary? {
        val boxes = track.boxes()
        val mdia = boxes.payload("mdia")?.boxes() ?: return null
        val handler = mdia.payload("hdlr") ?: return null
        handler.position(8)
        if (handler.fourCc() != "soun") return null
        val table = mdia.payload("minf")?.boxes()?.payload("stbl")?.boxes().orEmpty()
        val entry = table.payload("stsd")?.let { parseOrNull { parseFirstAudioEntry(it) } }
            ?: ParsedSampleEntry()
        val measuredBitrate = if (complete) {
            parseOrNull { trackBitrate(table, mdia.payload("mdhd"), entry, mediaBytes) }
        } else {
            null
        }
        return LocalIsoAudioTrackSummary(
            mimeType = entry.mimeType,
            averageBitrateBps = measuredBitrate ?: entry.fallbackBitrateBps,
            sampleRateHz = entry.sampleRateHz,
            bitDepth = entry.bitDepth,
            channelCount = entry.channelCount,
            isDolbyAtmos = entry.isDolbyAtmos,
        )
    }

    private data class ParsedSampleEntry(
        val fourCc: String? = null,
        val mimeType: String? = null,
        val sampleRateHz: Int? = null,
        val bitDepth: Int? = null,
        val channelCount: Int? = null,
        val isDolbyAtmos: Boolean = false,
        val fallbackBitrateBps: Long? = null,
    )

    private fun parseFirstAudioEntry(stsd: ByteBuffer): ParsedSampleEntry? {
        require(stsd.int == 0)
        val count = stsd.u32
        val entries = stsd.boxes()
        require(count == entries.size.toLong())
        val first = entries.firstOrNull() ?: return null
        return parseAudioSampleEntry(first)
    }

    private fun parseAudioSampleEntry(entry: IsoBox): ParsedSampleEntry {
        val baseMime = when (entry.type) {
            "alac" -> "audio/alac"
            "ac-3" -> "audio/ac3"
            "ec-3" -> "audio/eac3"
            "ac-4" -> "audio/ac4"
            "mlpa" -> "audio/true-hd"
            "fLaC" -> "audio/flac"
            "Opus" -> "audio/opus"
            ".mp3", "mp3 " -> "audio/mpeg"
            "dtsc", "dtse", "dtsh", "dtsl" -> "audio/vnd.dts"
            "lpcm", "sowt", "twos", "in24", "in32", "fl32", "fl64", "ipcm", "fpcm" -> "audio/raw"
            else -> null
        }
        val base = ParsedSampleEntry(fourCc = entry.type, mimeType = baseMime)
        return parseOrNull {
            val header = entry.payload.duplicate()
            val version = header.apply { position(8) }.u16
            val extensionStart = when (version) {
                0 -> 28
                1 -> 44
                2 -> 64
                else -> return@parseOrNull base
            }
            val extensions = header.apply { position(extensionStart) }.boxes().let { boxes ->
                boxes + boxes.payload("wave")?.let { parseOrNull { it.boxes() } }.orEmpty()
            }
            val btrtAvg = extensions.payload("btrt")?.let { parseOrNull { parseBtrtAvgBitrate(it) } }
            when (entry.type) {
                "mp4a" -> extensions.payload("esds")?.let { parseEsds(base, it, btrtAvg) }
                    ?: base.copy(fallbackBitrateBps = btrtAvg)
                "alac" -> extensions.payload("alac")?.let { parseAlac(base, it) }
                    ?.copy(fallbackBitrateBps = btrtAvg)
                    ?: base.copy(fallbackBitrateBps = btrtAvg)
                "ac-3" -> parseAc3(base, extensions.payload("dac3"), btrtAvg)
                "ec-3" -> parseEc3(base, extensions.payload("dec3"), btrtAvg)
                "ac-4" -> parseAc4(base, extensions.payload("dac4"), btrtAvg)
                "Opus" -> extensions.payload("dOps")?.let { config ->
                    if (config.u8 == 0) {
                        base.copy(
                            sampleRateHz = 48_000,
                            channelCount = config.u8.takeIf { it > 0 },
                            fallbackBitrateBps = btrtAvg,
                        )
                    } else {
                        base.copy(fallbackBitrateBps = btrtAvg)
                    }
                } ?: base.copy(fallbackBitrateBps = btrtAvg)
                "fLaC" -> extensions.payload("dfLa")?.let { config ->
                    if (config.int != 0 || config.u8 and 0x7f != 0 || config.u8 != 0 || config.u16 != 34) {
                        base.copy(fallbackBitrateBps = btrtAvg)
                    } else {
                        parseFlacStreamInfo(base, config.slice()).copy(fallbackBitrateBps = btrtAvg)
                    }
                } ?: base.copy(fallbackBitrateBps = btrtAvg)
                else -> if (version <= 1 && baseMime == "audio/raw") {
                    header.position(16)
                    val channels = header.u16.takeIf { it > 0 }
                    val sampleSize = header.u16
                    val explicitSize = when (entry.type) {
                        "in24" -> 24
                        "in32", "fl32" -> 32
                        "fl64" -> 64
                        else -> null
                    }
                    base.copy(
                        channelCount = channels,
                        sampleRateHz = header.apply { position(24) }.u16.takeIf { it > 0 },
                        bitDepth = explicitSize ?: sampleSize.takeIf { it > 0 && entry.type in setOf("sowt", "twos") },
                        fallbackBitrateBps = btrtAvg,
                    )
                } else {
                    base.copy(fallbackBitrateBps = btrtAvg)
                }
            }
        } ?: base
    }

    private fun parseBtrtAvgBitrate(data: ByteBuffer): Long? {
        if (data.remaining() < 12) return null
        data.int // bufferSizeDB
        data.int // maxBitrate
        return data.u32.takeIf { it > 0L }
    }

    private fun parseAlac(base: ParsedSampleEntry, data: ByteBuffer): ParsedSampleEntry {
        if (data.remaining() >= 28) require(data.int == 0)
        require(data.remaining() >= 24)
        val start = data.position()
        data.position(start + 4)
        require(data.u8 == 0)
        val bitDepth = data.u8.takeIf { it in setOf(16, 20, 24, 32) }
        val channels = (data.get(start + 9).toInt() and 0xff).takeIf { it in 1..8 }
        val rate = data.getInt(start + 20).takeIf { it > 0 }
        return base.copy(bitDepth = bitDepth, channelCount = channels, sampleRateHz = rate)
    }

    private fun parseFlacStreamInfo(base: ParsedSampleEntry, streamInfo: ByteBuffer): ParsedSampleEntry {
        if (streamInfo.remaining() < 34) return base
        val layout = streamInfo.getInt(streamInfo.position() + 10)
        return base.copy(
            sampleRateHz = (layout ushr 12).takeIf { it > 0 },
            channelCount = ((layout ushr 9) and 7) + 1,
            bitDepth = ((layout ushr 4) and 31) + 1,
        )
    }

    private fun parseEsds(base: ParsedSampleEntry, data: ByteBuffer, btrtAvg: Long?): ParsedSampleEntry {
        require(data.int == 0)
        val es = data.readDescriptor(3) ?: return base.copy(fallbackBitrateBps = btrtAvg)
        es.short // ES_ID
        val flags = es.u8
        if (flags and 0x80 != 0) es.short
        if (flags and 0x40 != 0) es.position(es.position() + 1 + (es.get(es.position()).toInt() and 0xff))
        if (flags and 0x20 != 0) es.short
        val config = es.readDescriptor(4) ?: return base.copy(fallbackBitrateBps = btrtAvg)
        val objectType = config.u8
        val esdsAvgBitrate = if (config.remaining() >= 12) {
            config.position(config.position() + 8) // streamType(1) + bufferSizeDB(3) + maxBitrate(4)
            config.u32.takeIf { it > 0L }
        } else {
            null
        }
        val fallbackBitrate = esdsAvgBitrate ?: btrtAvg
        if (objectType == 0x6b || objectType == 0x69) {
            return base.copy(
                mimeType = if (objectType == 0x6b) "audio/mpeg" else null,
                fallbackBitrateBps = fallbackBitrate,
            )
        }
        if (objectType in 0x66..0x68) {
            return base.copy(mimeType = "audio/mp4a-latm", fallbackBitrateBps = fallbackBitrate)
        }
        if (objectType != 0x40) return base.copy(fallbackBitrateBps = fallbackBitrate)
        val asc = config.readDescriptor(5)
            ?: return base.copy(mimeType = "audio/mp4a-latm", fallbackBitrateBps = fallbackBitrate)
        return parseAacSpecificConfig(base.copy(mimeType = "audio/mp4a-latm", fallbackBitrateBps = fallbackBitrate), asc)
    }

    private fun parseAacSpecificConfig(base: ParsedSampleEntry, asc: ByteBuffer): ParsedSampleEntry =
        parseOrNull {
            val bits = IsoBits(asc)
            val audioObjectType = bits.aacObjectType()
            var sampleRate = bits.aacRate()
            val channelConfig = bits.read(4)
            var isHeAacV2 = audioObjectType == 29
            if (audioObjectType == 5 || audioObjectType == 29) {
                sampleRate = bits.aacRate()
                require(bits.aacObjectType() > 0)
            } else if (audioObjectType in 1..4) {
                bits.skip(1)
                if (bits.flag()) bits.skip(14)
                val extensionFlag = bits.flag()
                if (channelConfig != 0) {
                    if (extensionFlag) bits.skip(1)
                    if (bits.remaining >= 16 && bits.read(11) == 0x2b7 && bits.aacObjectType() == 5 && bits.flag()) {
                        sampleRate = bits.aacRate()
                        if (bits.remaining >= 12 && bits.read(11) == 0x548 && bits.flag()) {
                            isHeAacV2 = true
                        }
                    }
                }
            }
            val channels = if (isHeAacV2) 2 else when (channelConfig) {
                in 1..6 -> channelConfig
                7 -> 8
                11 -> 7
                12, 14 -> 8
                else -> null
            }
            base.copy(
                mimeType = "audio/mp4a-latm",
                sampleRateHz = sampleRate,
                channelCount = channels ?: base.channelCount,
            )
        } ?: base

    private fun parseAc3(base: ParsedSampleEntry, data: ByteBuffer?, btrtAvg: Long?): ParsedSampleEntry {
        if (data == null) return base.copy(fallbackBitrateBps = btrtAvg)
        return parseOrNull {
            val bits = IsoBits(data)
            val rate = DOLBY_RATES.getOrNull(bits.read(2))
            require(bits.read(5) <= 10)
            bits.skip(3)
            val mode = bits.read(3)
            val lfe = bits.flag()
            require(bits.remaining >= 10)
            base.copy(
                sampleRateHz = rate,
                channelCount = DOLBY_CHANNELS[mode] + if (lfe) 1 else 0,
                fallbackBitrateBps = btrtAvg,
            )
        } ?: base.copy(fallbackBitrateBps = btrtAvg)
    }

    private fun parseEc3(base: ParsedSampleEntry, data: ByteBuffer?, btrtAvg: Long?): ParsedSampleEntry {
        if (data == null) return base.copy(fallbackBitrateBps = btrtAvg)
        return parseOrNull {
            val bits = IsoBits(data)
            bits.skip(13)
            val independentCount = bits.read(3) + 1
            var sampleRate: Int? = null
            var channelCount: Int? = null
            repeat(independentCount) { index ->
                val rate = DOLBY_RATES.getOrNull(bits.read(2))
                require(bits.read(5) in 11..16)
                bits.skip(5)
                val mode = bits.read(3)
                val lfe = bits.flag()
                bits.skip(3)
                val dependentCount = bits.read(4)
                val locations = if (dependentCount != 0) bits.read(9) else {
                    bits.skip(1)
                    0
                }
                if (index == 0) {
                    sampleRate = rate
                    channelCount = DOLBY_CHANNELS[mode] + (if (lfe) 1 else 0) +
                        Integer.bitCount(locations) + Integer.bitCount(locations and 0x73)
                }
            }
            val isJoc = bits.remaining >= 16 && bits.read(7) == 0 && bits.flag() && bits.read(8) in 1..255
            base.copy(
                mimeType = if (isJoc) "audio/eac3-joc" else "audio/eac3",
                sampleRateHz = sampleRate,
                channelCount = channelCount,
                isDolbyAtmos = isJoc,
                fallbackBitrateBps = btrtAvg,
            )
        } ?: base.copy(fallbackBitrateBps = btrtAvg)
    }

    private fun parseAc4(base: ParsedSampleEntry, data: ByteBuffer?, btrtAvg: Long?): ParsedSampleEntry {
        if (data == null) return base.copy(fallbackBitrateBps = btrtAvg)
        return parseOrNull {
            val bits = IsoBits(data)
            val dsiVersion = bits.read(3)
            require(dsiVersion <= 1)
            val bitstreamVersion = bits.read(7)
            val sampleRate = if (bits.flag()) 48_000 else 44_100
            bits.skip(4)
            val count = bits.read(9)
            if (dsiVersion == 0 || bitstreamVersion < 2) {
                return@parseOrNull base.copy(sampleRateHz = sampleRate, fallbackBitrateBps = btrtAvg)
            }
            if (bits.flag()) {
                bits.skip(16)
                if (bits.flag()) bits.skip(128)
            }
            bits.skip(66)
            bits.align()
            var hasIms = false
            var hasAjoc = false
            var hasAtmos = false
            repeat(count) {
                val version = bits.read(8)
                val firstLen = bits.read(8)
                val len = if (firstLen == 255) firstLen + bits.read(16) else firstLen
                val presentation = bits.takeBytes(len)
                if (version == 1 || version == 2) {
                    val (ajoc, atmos) = presentation.readAc4Presentation() ?: return@repeat
                    hasIms = hasIms || version == 2
                    hasAjoc = hasAjoc || ajoc
                    hasAtmos = hasAtmos || atmos
                }
            }
            val mime = when {
                hasIms -> "audio/ac4; codecs=ac-4.02.02"
                hasAjoc -> "audio/ac4; codecs=ac-4.02.01"
                else -> "audio/ac4"
            }
            base.copy(
                mimeType = mime,
                sampleRateHz = sampleRate,
                isDolbyAtmos = hasIms || hasAjoc || hasAtmos,
                fallbackBitrateBps = btrtAvg,
            )
        } ?: base.copy(fallbackBitrateBps = btrtAvg)
    }

    private fun IsoBits.readAc4Presentation(): Pair<Boolean, Boolean>? {
        val config = read(5)
        if (config == 6) return null
        skip(3)
        if (flag()) skip(5)
        skip(19)
        if (flag()) {
            if (read(5) in 11..14) skip(3)
            skip(24)
        }
        if (flag() && flag()) skip(2)
        if (flag()) {
            skip(1)
            skip(read(8) * 8)
        }
        val groups = if (config == 31) {
            1
        } else {
            skip(1)
            when (config) {
                0, 1, 2 -> 2
                3, 4 -> 3
                5 -> read(3) + 2
                else -> return null
            }
        }
        var ajoc = false
        repeat(groups) {
            if (readAc4Group()) ajoc = true
        }
        skip(1)
        if (flag()) skip(read(7) * 15)
        if (flag()) skip(66)
        if (flag()) {
            align()
            skip(read(16) * 8)
            skip(read(5) * 11)
        }
        align()
        val atmos = if (remaining >= 8) {
            skip(1)
            val signaled = flag()
            skip(4)
            if (flag()) skip(9) else skip(1)
            signaled
        } else {
            false
        }
        return ajoc to atmos
    }

    private fun IsoBits.readAc4Group(): Boolean {
        val substreamsPresent = flag()
        skip(1)
        val channelCoded = flag()
        var ajoc = false
        repeat(read(8)) {
            skip(2)
            if (flag()) skip(5)
            if (channelCoded) {
                skip(24)
            } else {
                if (flag()) {
                    ajoc = ajoc || substreamsPresent
                    if (!flag()) skip(4)
                    skip(6)
                }
                skip(4)
            }
        }
        if (flag()) {
            skip(3)
            if (flag()) skip(read(6) * 8)
        }
        return ajoc
    }

    private fun trackBitrate(
        table: List<IsoBox>,
        mdhd: ByteBuffer?,
        entry: ParsedSampleEntry,
        mediaBytes: Long,
    ): Long? {
        val timeScale = mdhd?.readTimeScale() ?: return null
        val sizes = table.filter { it.type == "stsz" || it.type == "stz2" }.singleOrNull() ?: return null
        val (count, bytes) = sizes.readSampleSizes()
        if (count == 0L || bytes > mediaBytes) return null
        val times = table.payload("stts") ?: return null
        require(times.int == 0)
        val entries = times.u32
        require(entries * 8L == times.remaining().toLong())
        var samplesTimed = 0L
        var duration = 0L
        val dolbyUnit = dolbyAccessUnitDuration(entry, timeScale)
        repeat(entries.toInt()) { index ->
            val samples = times.u32
            val delta = times.u32
            require(samples > 0L && delta > 0L && samples <= count - samplesTimed)
            if (dolbyUnit != null && delta != dolbyUnit) {
                require(index == entries.toInt() - 1 && samples == 1L && delta < dolbyUnit)
            }
            samplesTimed += samples
            duration = Math.addExact(duration, Math.multiplyExact(samples, dolbyUnit ?: delta))
        }
        if (samplesTimed != count) return null
        return averageBitrate(bytes, duration, timeScale)
    }

    private fun dolbyAccessUnitDuration(entry: ParsedSampleEntry, timeScale: Long): Long? {
        if (entry.fourCc != "ac-3" && entry.fourCc != "ec-3") return null
        val sampleRate = entry.sampleRateHz ?: return null
        val ticksPerUnit = timeScale * 1536L
        return (ticksPerUnit / sampleRate).takeIf { ticksPerUnit % sampleRate == 0L }
    }

    private fun IsoBox.readSampleSizes(): Pair<Long, Long> {
        val data = payload
        require(data.int == 0)
        val field = data.u32
        val count = data.u32
        if (type == "stsz" && field != 0L) {
            require(!data.hasRemaining())
            return count to Math.multiplyExact(count, field)
        }
        val width = if (type == "stsz") 32L else field
        require(width == 4L || width == 8L || width == 16L || type == "stsz")
        require((width * count + 7L) / 8L == data.remaining().toLong())
        var bytes = 0L
        when (width) {
            4L -> repeat(data.remaining()) { i ->
                val packed = data.u8
                bytes += packed ushr 4
                if (i * 2L + 1 < count) bytes += packed and 0x0f
            }
            8L -> repeat(count.toInt()) { bytes += data.u8 }
            16L -> repeat(count.toInt()) { bytes += data.u16 }
            32L -> repeat(count.toInt()) { bytes += data.u32 }
        }
        return count to bytes
    }

    private fun averageBitrate(bytes: Long, durationUnits: Long, unitsPerSecond: Long): Long? {
        if (bytes <= 0L || durationUnits <= 0L || unitsPerSecond <= 0L) return null
        val denominator = BigInteger.valueOf(durationUnits)
        val rounded = BigInteger.valueOf(bytes).shiftLeft(3)
            .multiply(BigInteger.valueOf(unitsPerSecond))
            .add(denominator.shiftRight(1))
            .divide(denominator)
        return rounded.takeIf { it.signum() > 0 && it.bitLength() <= 63 }?.toLong()
    }

    private fun ByteBuffer.readDescriptor(expectedTag: Int): ByteBuffer? {
        if (!hasRemaining() || u8 != expectedTag) return null
        var length = 0
        repeat(4) {
            val next = u8
            length = (length shl 7) or (next and 0x7f)
            if (next and 0x80 == 0) {
                require(length <= remaining())
                return slice().apply { limit(length) }
            }
        }
        return null
    }

    private fun ByteBuffer.readTimeScale(): Long? = when (u8) {
        0 -> apply { position(12) }.u32.takeIf { it > 0L }
        1 -> apply { position(20) }.u32.takeIf { it > 0L }
        else -> null
    }

    private data class IsoBox(val type: String, val payload: ByteBuffer)

    private fun ByteBuffer.boxes(): List<IsoBox> = buildList {
        while (hasRemaining()) {
            require(size < 4096 && remaining() >= 8)
            val size32 = u32
            val type = fourCc()
            val payloadSize = when (size32) {
                0L -> remaining().toLong()
                1L -> {
                    val extended = long
                    require(extended >= 16L)
                    extended - 16L
                }
                else -> size32 - 8L
            }
            require(payloadSize in 0L..remaining().toLong())
            val end = position() + payloadSize.toInt()
            add(IsoBox(type, duplicate().apply { limit(end) }.slice()))
            position(end)
        }
    }

    private fun List<IsoBox>.payload(type: String): ByteBuffer? =
        singleOrNull { it.type == type }?.payload?.duplicate()

    private class IsoBits(private val bytes: ByteBuffer) {
        private var position = 0
        val remaining get() = bytes.remaining() * 8 - position

        fun read(count: Int): Int {
            require(count in 0..31 && count <= remaining)
            var value = 0
            repeat(count) {
                val byte = bytes.get(bytes.position() + position / 8).toInt()
                value = (value shl 1) or ((byte ushr (7 - position % 8)) and 1)
                position++
            }
            return value
        }

        fun flag(): Boolean = read(1) != 0

        fun skip(count: Int) {
            require(count in 0..remaining)
            position += count
        }

        fun align() = skip((8 - position % 8) % 8)

        fun takeBytes(count: Int): IsoBits {
            require(position % 8 == 0 && count in 0..remaining / 8)
            val start = bytes.position() + position / 8
            val payload = bytes.duplicate().apply {
                limit(start + count)
                position(start)
            }.slice()
            skip(count * 8)
            return IsoBits(payload)
        }

        fun aacObjectType(): Int = read(5).let { if (it == 31) 32 + read(6) else it }

        fun aacRate(): Int = read(4).let {
            (if (it == 15) read(24) else AAC_RATES.getOrNull(it) ?: 0).also { rate -> require(rate > 0) }
        }
    }

    private val ByteBuffer.u8 get() = get().toInt() and 0xff
    private val ByteBuffer.u16 get() = short.toInt() and 0xffff
    private val ByteBuffer.u32 get() = int.toLong() and 0xffff_ffffL
    private fun ByteBuffer.fourCc(): String = ByteArray(4).also(::get).toString(Charsets.ISO_8859_1)

    private inline fun <T> parseOrNull(parse: () -> T): T? = try {
        parse()
    } catch (_: IllegalArgumentException) {
        null
    } catch (_: IndexOutOfBoundsException) {
        null
    } catch (_: java.nio.BufferUnderflowException) {
        null
    } catch (_: ArithmeticException) {
        null
    }

    private const val MAX_MOOV_BYTES = 24L * 1024L * 1024L
    private val AAC_RATES = intArrayOf(96000, 88200, 64000, 48000, 44100, 32000, 24000, 22050, 16000, 12000, 11025, 8000, 7350)
    private val DOLBY_RATES = intArrayOf(48000, 44100, 32000)
    private val DOLBY_CHANNELS = intArrayOf(2, 1, 2, 3, 3, 4, 4, 5)
}
