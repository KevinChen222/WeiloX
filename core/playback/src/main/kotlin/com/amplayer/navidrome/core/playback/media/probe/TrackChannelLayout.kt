package com.amplayer.navidrome.core.playback.media.probe

// Android AudioFormat.CHANNEL_OUT_* position bits, in ascending order starting at bit 2.
private val androidPositions = listOf(
    "FL", "FR", "FC", "LFE", "BL", "BR", "FLC", "FRC", "BC", "SL", "SR", "TC",
    "TFL", "TFC", "TFR", "TBL", "TBC", "TBR", "TSL", "TSR", "BFL", "BFC", "BFR", "LFE2", "FWL", "FWR",
)

internal fun androidChannelLayout(mask: Int?, channelCount: Int?): String? {
    if (mask == null || channelCount == null || channelCount <= 0) return null
    // CHANNEL_OUT_MONO aliases FRONT_LEFT. A mono track may not target a specific speaker.
    if (mask == 4 || mask and ANDROID_POSITION_BITS != mask || Integer.bitCount(mask) != channelCount) return null
    return androidPositions.filterIndexed { bit, _ -> mask and (1 shl (bit + 2)) != 0 }.joinToString(" / ")
}

private const val ANDROID_POSITION_BITS = 0x0fff_fffc

internal fun aacChannelLayout(channelConfiguration: Int, stereoFromPs: Boolean): String? {
    if (stereoFromPs) return "FL / FR"
    return when (channelConfiguration) {
        1 -> "FC"
        2 -> "FL / FR"
        3 -> "FL / FR / FC"
        4 -> "FL / FR / FC / BC"
        5 -> "FL / FR / FC / SL / SR"
        6 -> "FL / FR / FC / LFE / SL / SR"
        else -> null
    }
}

private val dolbyBasePositions = listOf(
    emptyList(), listOf("FC"), listOf("FL", "FR"), listOf("FL", "FR", "FC"), listOf("FL", "FR", "BC"),
    listOf("FL", "FR", "FC", "BC"), listOf("FL", "FR", "SL", "SR"), listOf("FL", "FR", "FC", "SL", "SR"),
)

private val dolbyDependentPositions = listOf(
    listOf("FLC", "FRC"), listOf("BL", "BR"), listOf("BC"), listOf("TC"), listOf("Lsd", "Rsd"),
    listOf("FWL", "FWR"), listOf("TFL", "TFR"), listOf("TFC"), listOf("LFE2"),
)

internal fun dolbyChannelLayout(mode: Int, lfe: Boolean, locations: Int = 0): String? {
    if (mode == 0) return null // Dual mono channels have independent program content.
    val positions = dolbyBasePositions[mode].toMutableList()
    if (lfe) {
        val firstSurround = positions.indexOfFirst { it == "SL" || it == "BC" }
        positions.add(if (firstSurround >= 0) firstSurround else positions.size, "LFE")
    }
    dolbyDependentPositions.forEachIndexed { bit, speakers ->
        if (locations and (1 shl bit) != 0) positions.addAll(speakers)
    }
    return positions.takeIf { it.distinct().size == it.size }?.joinToString(" / ")
}
