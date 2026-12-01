package com.amplayer.navidrome

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin

/**
 * Generates a valid, ExoPlayer-playable 16-bit PCM mono WAV byte array in memory for
 * instrumentation tests without committing any binary audio fixtures to the repository.
 */
internal object WavTestAudioGenerator {

    fun generateSineWaveWav(
        durationSec: Int = 6,
        sampleRateHz: Int = 16_000,
        frequencyHz: Double = 440.0,
        amplitude: Double = 0.08,
    ): ByteArray {
        val numSamples = durationSec * sampleRateHz
        val dataSize = numSamples * 2 // 16-bit mono = 2 bytes/sample
        val fileSizeMinus8 = 36 + dataSize

        val buffer = ByteBuffer.allocate(44 + dataSize).order(ByteOrder.LITTLE_ENDIAN)

        // RIFF header
        buffer.put('R'.code.toByte())
        buffer.put('I'.code.toByte())
        buffer.put('F'.code.toByte())
        buffer.put('F'.code.toByte())
        buffer.putInt(fileSizeMinus8)
        buffer.put('W'.code.toByte())
        buffer.put('A'.code.toByte())
        buffer.put('V'.code.toByte())
        buffer.put('E'.code.toByte())

        // fmt chunk (PCM = 1, mono = 1, 16-bit)
        buffer.put('f'.code.toByte())
        buffer.put('m'.code.toByte())
        buffer.put('t'.code.toByte())
        buffer.put(' '.code.toByte())
        buffer.putInt(16) // PCM chunk size
        buffer.putShort(1) // AudioFormat = PCM
        buffer.putShort(1) // NumChannels = 1
        buffer.putInt(sampleRateHz)
        buffer.putInt(sampleRateHz * 2) // ByteRate
        buffer.putShort(2) // BlockAlign
        buffer.putShort(16) // BitsPerSample

        // data chunk
        buffer.put('d'.code.toByte())
        buffer.put('a'.code.toByte())
        buffer.put('t'.code.toByte())
        buffer.put('a'.code.toByte())
        buffer.putInt(dataSize)

        val angularFreq = 2.0 * PI * frequencyHz / sampleRateHz
        for (i in 0 until numSamples) {
            val sample = (sin(angularFreq * i) * amplitude * Short.MAX_VALUE).toInt()
                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                .toShort()
            buffer.putShort(sample)
        }

        return buffer.array()
    }
}
