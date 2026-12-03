package com.amplayer.navidrome.core.playback.dsp

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.AudioProcessor.UnhandledAudioFormatException
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import com.amplayer.navidrome.core.model.ReplayGainInfo
import com.amplayer.navidrome.core.model.ReplayGainMode
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.roundToInt

/**
 * Media3 [BaseAudioProcessor] implementing real-time ReplayGain loudness scaling for
 * `C.ENCODING_PCM_16BIT` and `C.ENCODING_PCM_FLOAT` streams (M2.7).
 *
 * Supports both attenuation (`< 0 dB`) and positive boost (`> 0 dB`) with peak-aware calculation
 * via [ReplayGainInfo.computeLinearGain] and per-sample hard clipping protection to prevent
 * digital overflow distortion.
 */
@UnstableApi
class ReplayGainAudioProcessor : BaseAudioProcessor() {

    @Volatile
    private var linearGain: Float = 1.0f

    @Volatile
    private var appliedGainDb: Double? = null

    @Volatile
    var directBypass: Boolean = false
        internal set

    @Volatile
    private var preventClippingEnabled: Boolean = true

    private var lastInfo: ReplayGainInfo? = null
    private var lastMode: ReplayGainMode = ReplayGainMode.OFF
    private var lastPreferAlbumGain: Boolean = false
    private var lastPreAmpDb: Double = 0.0

    internal val effectiveLinearGain: Float
        get() = if (directBypass) 1f else linearGain

    val currentLinearGain: Double
        get() = effectiveLinearGain.toDouble()

    val currentAppliedGainDb: Double?
        get() = if (directBypass) null else appliedGainDb

    internal fun setPreventClipping(enabled: Boolean) {
        if (preventClippingEnabled == enabled) return
        preventClippingEnabled = enabled
        updateReplayGain(
            info = lastInfo,
            mode = lastMode,
            preferAlbumGain = lastPreferAlbumGain,
            preAmpDb = lastPreAmpDb,
            preventClipping = enabled,
        )
    }

    /**
     * Updates active gain from OpenSubsonic [ReplayGainInfo] and user ReplayGain settings.
     * Safe to invoke from the main thread while audio is rendering on the Media3 audio thread.
     */
    fun updateReplayGain(
        info: ReplayGainInfo?,
        mode: ReplayGainMode,
        preferAlbumGain: Boolean,
        preAmpDb: Double,
        preventClipping: Boolean = preventClippingEnabled,
    ): Double? {
        lastInfo = info
        lastMode = mode
        lastPreferAlbumGain = preferAlbumGain
        lastPreAmpDb = preAmpDb
        preventClippingEnabled = preventClipping
        if (mode == ReplayGainMode.OFF || info == null) {
            linearGain = 1.0f
            appliedGainDb = null
            return null
        }
        val gain = info.computeLinearGain(
            mode = mode,
            preferAlbumGain = preferAlbumGain,
            preAmpDb = preAmpDb,
            preventClipping = preventClipping,
        )
        setLinearGain(gain)
        val effectiveDb = if (gain > 0.0) 20.0 * log10(gain) else null
        appliedGainDb = effectiveDb
        return effectiveDb
    }

    /** Directly sets the linear amplitude multiplier (useful for tests and manual overrides). */
    fun setLinearGain(gain: Double) {
        val safeGain = if (gain.isFinite() && gain > 0.0) gain else 1.0
        linearGain = safeGain.toFloat()
        appliedGainDb = if (abs(safeGain - 1.0) < UNITY_EPSILON) {
            null
        } else {
            20.0 * log10(safeGain)
        }
    }

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        val encoding = inputAudioFormat.encoding
        if (encoding != C.ENCODING_PCM_16BIT && encoding != C.ENCODING_PCM_FLOAT) {
            throw UnhandledAudioFormatException(inputAudioFormat)
        }
        return inputAudioFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining == 0) return

        val gain = effectiveLinearGain
        val output = replaceOutputBuffer(remaining)

        if (abs(gain - 1.0f) < UNITY_EPSILON) {
            output.put(inputBuffer)
            output.flip()
            return
        }

        when (inputAudioFormat.encoding) {
            C.ENCODING_PCM_16BIT -> processPcm16(inputBuffer, output, gain)
            C.ENCODING_PCM_FLOAT -> processPcmFloat(inputBuffer, output, gain)
            else -> output.put(inputBuffer)
        }

        output.flip()
    }

    private fun processPcm16(
        input: ByteBuffer,
        output: ByteBuffer,
        gain: Float,
    ) {
        val position = input.position()
        val limit = input.limit()
        var offset = position
        val gainDouble = gain.toDouble()
        while (offset + 1 < limit) {
            val low = input.get(offset).toInt() and 0xFF
            val high = input.get(offset + 1).toInt()
            val sample = (high shl 8) or low
            val scaled = (sample * gainDouble)
                .roundToInt()
                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
            output.put((scaled and 0xFF).toByte())
            output.put(((scaled ushr 8) and 0xFF).toByte())
            offset += 2
        }
        input.position(limit)
    }

    private fun processPcmFloat(
        input: ByteBuffer,
        output: ByteBuffer,
        gain: Float,
    ) {
        while (input.remaining() >= 4) {
            val sample = input.float
            val scaled = (sample * gain).coerceIn(-1.0f, 1.0f)
            output.putFloat(scaled)
        }
    }

    private companion object {
        const val UNITY_EPSILON: Double = 1e-5
    }
}
