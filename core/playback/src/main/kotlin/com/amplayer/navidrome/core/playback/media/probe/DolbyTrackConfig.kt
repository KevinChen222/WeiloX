package com.amplayer.navidrome.core.playback.media.probe

import java.nio.ByteBuffer

internal class ProbeBits(private val bytes: ByteBuffer) {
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

    fun takeBytes(count: Int): ProbeBits {
        require(position % 8 == 0 && count in 0..remaining / 8)
        val start = bytes.position() + position / 8
        val payload = bytes.duplicate().apply {
            limit(start + count)
            position(start)
        }.slice()
        skip(count * 8)
        return ProbeBits(payload)
    }
}

internal data class DolbyConfig(
    val sampleRateHz: Int? = null,
    val channelCount: Int? = null,
    val profile: AudioTrackProfile? = null,
    val atmos: Boolean? = null,
    val channelLayout: String? = null,
)

private val dolbyRates = intArrayOf(48000, 44100, 32000)
private val dolbyChannels = intArrayOf(2, 1, 2, 3, 3, 4, 4, 5)

internal fun parseAc3Config(data: ByteBuffer): DolbyConfig? = parseDolby(data) {
    val rate = dolbyRates.getOrNull(read(2))
    require(read(5) <= 10) // bsid
    skip(3)
    val mode = read(3)
    val lfe = flag()
    require(remaining >= 10)
    DolbyConfig(rate, dolbyChannels[mode] + lfe.toInt(), channelLayout = dolbyChannelLayout(mode, lfe))
}

// ETSI TS 102 366 Annex F. The optional JOC extension follows *all* independent substreams.
internal fun parseEc3Config(data: ByteBuffer): DolbyConfig? = parseDolby(data) {
    skip(13) // data_rate is a maximum for VBR.
    val independentCount = read(3) + 1
    var sampleRate: Int? = null
    var channelCount: Int? = null
    var channelLayout: String? = null
    repeat(independentCount) { index ->
        val rate = dolbyRates.getOrNull(read(2))
        require(read(5) in 11..16) // bsid
        skip(5)
        val mode = read(3)
        val lfe = flag()
        skip(3)
        val dependentCount = read(4)
        val locations = if (dependentCount != 0) read(9) else { skip(1); 0 }
        if (index == 0) {
            sampleRate = rate
            // chan_loc bits represent pairs at 0, 1, 4, 5, 6 and single channels elsewhere.
            channelCount = dolbyChannels[mode] + lfe.toInt() + Integer.bitCount(locations) +
                Integer.bitCount(locations and 0x73)
            channelLayout = dolbyChannelLayout(mode, lfe, locations)
        }
    }
    val joc = remaining >= 16 && read(7) == 0 && flag() && read(8) in 1..255
    DolbyConfig(sampleRate, channelCount, AudioTrackProfile.EAC3_JOC.takeIf { joc }, true.takeIf { joc }, channelLayout)
}

// ETSI TS 103 190-2 Annex E and the Dolby DSI extensions for presentation v2 and Atmos.
internal fun parseAc4Config(data: ByteBuffer): DolbyConfig? = parseDolby(data) {
    val dsiVersion = read(3)
    require(dsiVersion <= 1)
    val bitstreamVersion = read(7)
    val sampleRate = if (flag()) 48000 else 44100
    skip(4) // frame_rate_index
    val count = read(9)
    if (dsiVersion == 0 || bitstreamVersion < 2) return@parseDolby DolbyConfig(sampleRate)
    if (flag()) {
        skip(16)
        if (flag()) skip(128)
    }
    skip(66) // ac4_bitrate_dsi, which does not supply a measured track average.
    align()
    var hasIms = false
    var hasAjoc = false
    var hasAtmos = false
    repeat(count) {
        val version = read(8)
        val firstLength = read(8)
        val length = if (firstLength == 255) firstLength + read(16) else firstLength
        val presentation = takeBytes(length)
        if (version == 1 || version == 2) {
            val evidence = presentation.readAc4Presentation() ?: return@repeat
            hasIms = hasIms || version == 2
            hasAjoc = hasAjoc || evidence.first
            hasAtmos = hasAtmos || evidence.second
        }
    }
    val profile = when {
        hasIms -> AudioTrackProfile.AC4_IMS
        hasAjoc -> AudioTrackProfile.AC4_A_JOC
        else -> null
    }
    DolbyConfig(sampleRate, profile = profile, atmos = true.takeIf { hasAtmos })
}

private fun ProbeBits.readAc4Presentation(): Pair<Boolean, Boolean>? {
    val config = read(5)
    if (config == 6) return null // Carries additional EMDF substreams only.
    skip(3) // mdcompat
    if (flag()) skip(5) // presentation_id
    skip(19) // frame rate information and EMDF version/key
    if (flag()) {
        if (read(5) in 11..14) skip(3)
        skip(24)
    }
    if (flag() && flag()) skip(2) // core differs and is channel-coded
    if (flag()) {
        skip(1)
        skip(read(8) * 8)
    }
    val groups = if (config == 31) {
        1
    } else {
        skip(1) // b_multi_pid
        when (config) {
            0, 1, 2 -> 2
            3, 4 -> 3
            5 -> read(3) + 2
            else -> return null // Reserved configuration with opaque group data.
        }
    }
    var ajoc = false
    repeat(groups) {
        if (readAc4Group()) ajoc = true
    }
    skip(1) // b_pre_virtualized
    if (flag()) skip(read(7) * 15)
    if (flag()) skip(66)
    if (flag()) {
        align()
        skip(read(16) * 8)
        skip(read(5) * 11)
    }
    align()
    val atmos = if (remaining >= 8) {
        skip(1) // de_indicator
        val signaled = flag()
        skip(4)
        if (flag()) skip(9) else skip(1)
        signaled
    } else {
        false
    }
    return ajoc to atmos
}

private fun ProbeBits.readAc4Group(): Boolean {
    val substreamsPresent = flag()
    skip(1) // b_hsf_ext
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
                if (!flag()) skip(4) // non-static downmix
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

private fun Boolean.toInt(): Int = if (this) 1 else 0

private inline fun parseDolby(data: ByteBuffer, block: ProbeBits.() -> DolbyConfig): DolbyConfig? =
    try {
        ProbeBits(data).block()
    } catch (_: IllegalArgumentException) {
        null
    }
