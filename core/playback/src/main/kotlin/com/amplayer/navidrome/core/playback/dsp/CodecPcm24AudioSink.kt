package com.amplayer.navidrome.core.playback.dsp

import android.media.AudioTrack
import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.AudioSink.AudioSinkConfig
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import java.nio.ByteBuffer
import java.nio.ByteOrder

internal object CodecFloatRepackedTo24

/** Restores packed PCM24 when a platform decoder returns float for an integer source. */
@UnstableApi
internal class CodecPcm24AudioSink(
    delegate: AudioSink,
    private val onSilentTruncationDetected: ((sourceBitDepth: Int) -> Unit)? = null,
) : ForwardingAudioSink(delegate) {
    var sourceBitDepth = 0
    var wasSilentlyTruncated = false
        private set
    private var floatConfig: AudioSinkConfig? = null
    private var pendingInput: ByteBuffer? = null
    private var packed = ByteBuffer.allocateDirect(0).order(ByteOrder.LITTLE_ENDIAN)

    override fun configure(config: AudioSinkConfig) {
        val format = config.format
        wasSilentlyTruncated = sourceBitDepth > 16 &&
            format.sampleMimeType == MimeTypes.AUDIO_RAW &&
            format.pcmEncoding == C.ENCODING_PCM_16BIT
        if (wasSilentlyTruncated) {
            onSilentTruncationDetected?.invoke(sourceBitDepth)
        }
        if (sourceBitDepth in 17..24 && format.sampleMimeType == MimeTypes.AUDIO_RAW &&
            format.pcmEncoding == C.ENCODING_PCM_FLOAT && format.channelCount > 0
        ) {
            val packedFormat = format.buildUpon()
                .setPcmEncoding(C.ENCODING_PCM_24BIT)
                .setCustomData(CodecFloatRepackedTo24)
                .build()
            if (supportsFormat(packedFormat)) {
                val packedConfig = AudioSinkConfig.Builder(packedFormat)
                    .setPreferredBufferSizeOverride(config.preferredBufferSizeOverride)
                    .setOutputChannelMapping(config.outputChannelMapping)
                    .setTimeline(config.timeline)
                    .setMediaPeriodId(config.mediaPeriodId)
                    .build()
                try {
                    super.configure(packedConfig)
                    floatConfig = config
                    return
                } catch (_: AudioSink.ConfigurationException) {
                    // Try the decoder's original output when the sink rejects packed PCM.
                }
            }
        }
        super.configure(config)
        floatConfig = null
    }

    override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
        val config = floatConfig ?: return super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
        if (pendingInput == null) {
            if (buffer.remaining() % (Float.SIZE_BYTES * config.format.channelCount) != 0) {
                throw AudioSink.WriteException(AudioTrack.ERROR_BAD_VALUE, config.format, false)
            }
            val requiredBytes = buffer.remaining() / Float.SIZE_BYTES * 3
            if (packed.capacity() < requiredBytes) packed = ByteBuffer.allocateDirect(requiredBytes).order(ByteOrder.LITTLE_ENDIAN)
            packed.clear()
            val samples = buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
            while (samples.hasRemaining()) {
                val sample = Math.round(samples.float.toDouble() * 8_388_608.0)
                    .coerceIn(-8_388_608L, 8_388_607L).toInt()
                packed.put(sample.toByte()).put((sample shr 8).toByte()).put((sample shr 16).toByte())
            }
            packed.flip()
            pendingInput = buffer
        }
        check(pendingInput === buffer)
        if (!super.handleBuffer(packed, presentationTimeUs, encodedAccessUnitCount)) return false
        buffer.position(buffer.limit())
        pendingInput = null
        return true
    }

    override fun flush() {
        super.flush()
        pendingInput = null
    }

    override fun reset() {
        super.reset()
        pendingInput = null
        floatConfig = null
        sourceBitDepth = 0
        wasSilentlyTruncated = false
    }
}
