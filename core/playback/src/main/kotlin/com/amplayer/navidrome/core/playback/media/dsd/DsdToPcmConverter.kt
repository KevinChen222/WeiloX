package com.amplayer.navidrome.core.playback.media.dsd

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Lookup-table polyphase Blackman-windowed sinc FIR DSD-to-PCM-Float decimator.
 * Operates with zero per-sample heap allocations.
 */
internal class DsdToPcmConverter(
    private val channels: Int,
    private val decimationBytesPerSample: Int,
    private val lsbFirst: Boolean,
) {
    // Preserve a minimum of four output samples of filter history at every supported ratio.
    private val historyBytes = maxOf(16, decimationBytesPerSample * 4)
    private val historyMask = historyBytes - 1
    private val silenceByte = if (lsbFirst) 0x96.toByte() else 0x69.toByte()
    private val ring = Array(channels) { ByteArray(historyBytes) { silenceByte } }
    private val ringPos = IntArray(channels)
    private val lut = lookupTable(historyBytes, decimationBytesPerSample, lsbFirst)

    fun reset() {
        for (ch in 0 until channels) {
            ring[ch].fill(silenceByte)
            ringPos[ch] = 0
        }
    }

    fun decimateOneSample(channel: Int, dsdBytes: ByteArray, offset: Int, stride: Int = 1): Float {
        val chRing = ring[channel]
        val pos = ringPos[channel]
        var src = offset
        // Writes are always one whole decimation group, and the ring holds whole groups.
        for (i in 0 until decimationBytesPerSample) {
            chRing[pos + i] = dsdBytes[src]
            src += stride
        }
        val next = (pos + decimationBytesPerSample) and historyMask
        ringPos[channel] = next

        var acc = 0.0
        var tap = 0
        for (i in next until historyBytes) acc += lut[tap++][chRing[i].toInt() and 255]
        for (i in 0 until next) acc += lut[tap++][chRing[i].toInt() and 255]
        return acc.coerceIn(-1.0, 1.0).toFloat()
    }

    companion object {
        // Consecutive tracks can share immutable coefficients. Each channel keeps its own history.
        private val tables = LinkedHashMap<Pair<Int, Boolean>, Array<DoubleArray>>(2, 0.75f, true)

        @Synchronized
        private fun lookupTable(historyBytes: Int, decimationBytes: Int, lsbFirst: Boolean): Array<DoubleArray> {
            val key = decimationBytes to lsbFirst
            tables[key]?.let { return it }
            if (tables.size == 2) tables.remove(tables.keys.first())
            return buildLookupTable(historyBytes, decimationBytes, lsbFirst).also { tables[key] = it }
        }

        private fun buildLookupTable(
            historyBytes: Int,
            decimationBytes: Int,
            lsbFirst: Boolean,
        ): Array<DoubleArray> {
            val numTaps = historyBytes * 8
            val taps = DoubleArray(numTaps)
            // Normalized cutoff below Nyquist of decimated PCM (0.42 / (decimationBytes * 8)).
            val fc = 0.42 / (decimationBytes * 8).toDouble()
            val mid = (numTaps - 1) / 2.0
            var sum = 0.0
            for (i in 0 until numTaps) {
                val n = i - mid
                val sinc = if (n == 0.0) 2.0 * fc else sin(2.0 * PI * fc * n) / (PI * n)
                val w = 0.42 - 0.5 * cos(2.0 * PI * i / (numTaps - 1)) +
                    0.08 * cos(4.0 * PI * i / (numTaps - 1))
                val valTap = sinc * w
                taps[i] = valTap
                sum += valTap
            }
            // Compensate DSD 50% modulation depth (+3.5 dB safe headroom) so SACD levels align near PCM.
            val gainScale = if (sum != 0.0) 1.5 / sum else 1.0
            for (i in 0 until numTaps) {
                taps[i] *= gainScale
            }

            return Array(historyBytes) { byteIdx ->
                DoubleArray(256) { byteVal ->
                    var acc = 0.0
                    for (bit in 0 until 8) {
                        val isOne = if (lsbFirst) {
                            ((byteVal ushr bit) and 1) != 0
                        } else {
                            ((byteVal ushr (7 - bit)) and 1) != 0
                        }
                        val sample = if (isOne) 1.0 else -1.0
                        acc += sample * taps[byteIdx * 8 + bit]
                    }
                    acc
                }
            }
        }
    }
}
