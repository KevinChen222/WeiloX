package com.amplayer.navidrome.core.playback.dsp

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.DefaultAudioSink
import java.nio.ByteBuffer

internal fun isWideIntegerPcm(encoding: Int): Boolean = encoding == C.ENCODING_PCM_24BIT ||
    encoding == C.ENCODING_PCM_32BIT

internal fun nativePcmEncoding(encoding: Int): Int = when (encoding) {
    C.ENCODING_PCM_24BIT, C.ENCODING_PCM_24BIT_BIG_ENDIAN -> C.ENCODING_PCM_24BIT
    C.ENCODING_PCM_32BIT, C.ENCODING_PCM_32BIT_BIG_ENDIAN -> C.ENCODING_PCM_32BIT
    else -> C.ENCODING_INVALID
}

/**
 * DefaultAudioSink 1.11.1 always converts wide PCM before running custom processors, and
 * only runs them in its integer branch. Use PCM16 slots at the same frame rate, with padding
 * for packed PCM24 when whole PCM16 slots cannot describe each frame or mapping needs to
 * address individual samples. Media3 trims and maps frames, then this last processor restores
 * their real encoding before Media3 configures and writes to the output.
 */
@UnstableApi
internal class WideIntegerPcmChain : DefaultAudioSink.DefaultAudioProcessorChain() {
    private val restore = RestoreWidePcm()
    private val wideProcessors = arrayOf<AudioProcessor>(restore)

    // Read synchronously by configure. BaseAudioProcessor keeps separate pending/active formats.
    var configuringEncoding = C.ENCODING_INVALID
    var configuringPacked24 = false

    override fun getAudioProcessors(): Array<AudioProcessor> =
        if (isWideIntegerPcm(configuringEncoding)) wideProcessors else super.getAudioProcessors()

    private inner class RestoreWidePcm : BaseAudioProcessor() {
        private var passthrough = AudioProcessor.EMPTY_BUFFER

        override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat =
            AudioProcessor.AudioFormat(
                inputAudioFormat.sampleRate,
                if (configuringPacked24) inputAudioFormat.channelCount * 2 / 3 else inputAudioFormat.channelCount / 2,
                configuringEncoding,
            )

        override fun queueInput(inputBuffer: ByteBuffer) {
            if (!inputBuffer.hasRemaining()) return
            if (inputAudioFormat.bytesPerFrame == outputAudioFormat.bytesPerFrame) {
                // Media3 holds upstream output until its position reaches its limit. Sharing
                // that position lets the downstream writer release the data as it consumes it.
                passthrough = inputBuffer
                return
            }
            val output = replaceOutputBuffer(inputBuffer.remaining() / 4 * 3)
            while (inputBuffer.hasRemaining()) {
                output.put(inputBuffer.get()).put(inputBuffer.get()).put(inputBuffer.get())
                inputBuffer.get() // Fourth slot byte for packed PCM24.
            }
            output.flip()
        }

        override fun getOutput(): ByteBuffer {
            if (!passthrough.hasRemaining()) return super.getOutput()
            return passthrough.also { passthrough = AudioProcessor.EMPTY_BUFFER }
        }

        override fun isEnded(): Boolean = super.isEnded() && !passthrough.hasRemaining()

        override fun onFlush(streamMetadata: AudioProcessor.StreamMetadata) {
            passthrough = AudioProcessor.EMPTY_BUFFER
        }

        override fun onReset() {
            passthrough = AudioProcessor.EMPTY_BUFFER
        }
    }
}
