package com.amplayer.navidrome.core.playback

/** Changes visible between decoded PCM and AudioTrack. The system mixer is downstream of both. */
data class PlaybackPcmChanges(
    val sampleRateChanged: Boolean?,
    val precisionReduced: Boolean?,
    val channelsReduced: Boolean?,
) {
    companion object {
        fun between(decoded: PlaybackAudioOutput?, written: PlaybackAudioOutput?): PlaybackPcmChanges {
            val before = decoded?.pcmEncoding
            val after = written?.pcmEncoding
            val rateChanged = compare(decoded?.sampleRateHz, written?.sampleRateHz) { a, b -> a != b }
            val precisionReduced = if (before == null || after == null) null else {
                // Float can represent 24-bit integers, but a float-to-integer conversion can
                // still round fractional values (even when the integer container is wider).
                (before.isFloatingPoint && !after.isFloatingPoint) || before.precisionBits > after.precisionBits
            }
            val channelsReduced = compare(decoded?.channelCount, written?.channelCount) { a, b -> a > b }
            return PlaybackPcmChanges(rateChanged, precisionReduced, channelsReduced)
        }

        private inline fun compare(before: Int?, after: Int?, compare: (Int, Int) -> Boolean): Boolean? =
            if (before == null || after == null) null else compare(before, after)
    }
}
