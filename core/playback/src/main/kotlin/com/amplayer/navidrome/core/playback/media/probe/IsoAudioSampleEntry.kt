package com.amplayer.navidrome.core.playback.media.probe

import java.nio.ByteBuffer

internal fun parseAudioSampleEntry(entry: ProbeBox): AudioTrackInfo {
    val codec = when (entry.type) {
        "alac" -> AudioCodec.ALAC
        "ac-3" -> AudioCodec.AC3
        "ec-3" -> AudioCodec.EAC3
        "ac-4" -> AudioCodec.AC4
        "mlpa" -> AudioCodec.TRUEHD
        "fLaC" -> AudioCodec.FLAC
        "Opus" -> AudioCodec.OPUS
        ".mp3", "mp3 " -> AudioCodec.MP3
        "dtsc", "dtse", "dtsh", "dtsl" -> AudioCodec.DTS
        "samr" -> AudioCodec.AMR_NB
        "sawb" -> AudioCodec.AMR_WB
        "lpcm", "sowt", "twos", "in24", "in32", "fl32", "fl64", "ipcm", "fpcm" -> AudioCodec.PCM
        else -> AudioCodec.UNKNOWN
    }
    val base = AudioTrackInfo(codec, sampleEntry = entry.type)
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
        when (entry.type) {
            "mp4a" -> extensions.payload("esds")?.let { parseEsDescriptor(base, it) } ?: base
            "alac" -> extensions.payload("alac")?.let { parseAlacConfig(base, it) } ?: base
            "ac-3" -> base.withDolby(extensions.payload("dac3")?.let(::parseAc3Config))
            "ec-3" -> base.withDolby(extensions.payload("dec3")?.let(::parseEc3Config))
            "ac-4" -> base.withDolby(extensions.payload("dac4")?.let(::parseAc4Config))
            "Opus" -> extensions.payload("dOps")?.let { config ->
                if (config.u8 == 0) base.copy(sampleRateHz = 48000, channelCount = config.u8.takeIf { it > 0 }) else base
            } ?: base
            "fLaC" -> extensions.payload("dfLa")?.let { config ->
                if (config.int != 0 || config.u8 and 0x7f != 0 || config.u8 != 0 || config.u16 != 34) base
                else base.withFlacConfig(config.slice())
            } ?: base
            else -> if (version <= 1 && codec == AudioCodec.PCM) {
                header.position(16)
                val channels = header.u16
                val sampleSize = header.u16
                val explicitSize = when (entry.type) {
                    "in24" -> 24
                    "in32", "fl32" -> 32
                    "fl64" -> 64
                    else -> null
                }
                base.copy(
                    channelCount = channels.takeIf { it > 0 },
                    sampleRateHz = header.apply { position(24) }.u16.takeIf { it > 0 },
                    bitDepth = explicitSize ?: sampleSize.takeIf { it > 0 && entry.type in listOf("sowt", "twos") },
                )
            } else base
        }
    } ?: base
}

private fun AudioTrackInfo.withDolby(config: DolbyConfig?): AudioTrackInfo = if (config == null) this else copy(
    profile = config.profile,
    sampleRateHz = config.sampleRateHz,
    channelCount = config.channelCount,
    dolbyAtmos = config.atmos,
    channelLayout = config.channelLayout,
)

private fun parseAlacConfig(base: AudioTrackInfo, data: ByteBuffer): AudioTrackInfo {
    // ALACSpecificConfig is 24 bytes after the full box header. QuickTime cookies may omit the header.
    if (data.remaining() >= 28) require(data.int == 0)
    require(data.remaining() >= 24)
    val start = data.position()
    data.position(start + 4)
    require(data.u8 == 0) // compatibleVersion
    val bitDepth = data.u8.takeIf { it in setOf(16, 20, 24, 32) }
    val channels = (data.get(start + 9).toInt() and 0xff).takeIf { it in 1..8 }
    val rate = data.getInt(start + 20).takeIf { it > 0 }
    return base.copy(bitDepth = bitDepth, channelCount = channels, sampleRateHz = rate)
}

internal fun AudioTrackInfo.withFlacConfig(streamInfo: ByteBuffer): AudioTrackInfo {
    if (streamInfo.remaining() < 34) return this
    val layout = streamInfo.getInt(streamInfo.position() + 10)
    return copy(
        sampleRateHz = (layout ushr 12).takeIf { it > 0 },
        channelCount = ((layout ushr 9) and 7) + 1,
        bitDepth = ((layout ushr 4) and 31) + 1,
    )
}

// ISO/IEC 14496-1 ES_Descriptor -> DecoderConfigDescriptor -> DecoderSpecificInfo.
private fun parseEsDescriptor(base: AudioTrackInfo, data: ByteBuffer): AudioTrackInfo {
    require(data.int == 0)
    val es = data.readDescriptor(3) ?: return base
    es.short // ES_ID
    val flags = es.u8
    if (flags and 0x80 != 0) es.short
    if (flags and 0x40 != 0) es.position(es.position() + 1 + (es.get(es.position()).toInt() and 0xff))
    if (flags and 0x20 != 0) es.short
    val config = es.readDescriptor(4) ?: return base
    val type = config.u8
    if (type == 0x6b || type == 0x69) return base.copy(codec = AudioCodec.MP3.takeIf { type == 0x6b } ?: AudioCodec.UNKNOWN)
    if (type in 0x66..0x68) return base.copy(codec = AudioCodec.AAC, profile = aacProfile(type - 0x65))
    if (type != 0x40) return base
    config.position(13)
    val asc = config.readDescriptor(5) ?: return base
    return base.withAacConfig(asc)
}

private fun ByteBuffer.readDescriptor(expectedTag: Int): ByteBuffer? {
    if (u8 != expectedTag) return null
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

internal fun aacProfile(type: Int): AudioTrackProfile? = when (type) {
    1 -> AudioTrackProfile.AAC_MAIN
    2 -> AudioTrackProfile.AAC_LC
    3 -> AudioTrackProfile.AAC_SSR
    4 -> AudioTrackProfile.AAC_LTP
    5 -> AudioTrackProfile.HE_AAC
    23 -> AudioTrackProfile.AAC_LD
    29 -> AudioTrackProfile.HE_AAC_V2
    39 -> AudioTrackProfile.AAC_ELD
    42 -> AudioTrackProfile.XHE_AAC
    else -> null
}

internal fun AudioTrackInfo.withAacConfig(data: ByteBuffer): AudioTrackInfo = parseOrNull {
    val bits = ProbeBits(data)
    val type = bits.audioObjectType()
    var profile = aacProfile(type) ?: return@parseOrNull this
    var sampleRate = bits.aacRate()
    val channelConfig = bits.read(4)
    if (type == 5 || type == 29) {
        sampleRate = bits.aacRate()
        require(bits.audioObjectType() > 0)
    } else if (type in 1..4) {
        bits.skip(1) // frameLengthFlag
        if (bits.flag()) bits.skip(14)
        val extensionFlag = bits.flag()
        if (channelConfig != 0) {
            if (extensionFlag) bits.skip(1) // extensionFlag3
            if (bits.remaining >= 16 && bits.read(11) == 0x2b7 && bits.audioObjectType() == 5 && bits.flag()) {
                sampleRate = bits.aacRate()
                profile = AudioTrackProfile.HE_AAC
                if (bits.remaining >= 12 && bits.read(11) == 0x548 && bits.flag()) {
                    profile = AudioTrackProfile.HE_AAC_V2
                }
            }
        }
    }
    val channels = if (profile == AudioTrackProfile.HE_AAC_V2) 2 else when (channelConfig) {
        in 1..6 -> channelConfig
        7 -> 8
        11 -> 7
        12, 14 -> 8
        else -> null
    }
    val configuredLayout = aacChannelLayout(channelConfig, profile == AudioTrackProfile.HE_AAC_V2)
    return@parseOrNull copy(
        codec = AudioCodec.AAC,
        profile = profile,
        sampleRateHz = sampleRate,
        channelCount = channels ?: channelCount,
        channelLayout = configuredLayout ?: channelLayout.takeIf { channels == null || channels == channelCount },
    )
} ?: this

private fun ProbeBits.audioObjectType(): Int = read(5).let { if (it == 31) 32 + read(6) else it }
private val aacRates = intArrayOf(96000, 88200, 64000, 48000, 44100, 32000, 24000, 22050, 16000, 12000, 11025, 8000, 7350)
private fun ProbeBits.aacRate(): Int = read(4).let {
    (if (it == 15) read(24) else aacRates.getOrNull(it) ?: 0).also { rate -> require(rate > 0) }
}
