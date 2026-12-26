package com.amplayer.navidrome.core.playback.dsp

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt

internal interface PcmDspStage {
    val isActive: Boolean
    fun configure(sampleRateHz: Int, channelCount: Int)
    fun process(input: ByteBuffer, output: ByteBuffer, encoding: Int)
    fun processInPlace(buffer: ByteBuffer, encoding: Int, applyDither: Boolean = false)
}

@UnstableApi
internal abstract class StageAudioProcessor(
    private val stage: PcmDspStage,
    private val isDirectBypassed: () -> Boolean,
) : BaseAudioProcessor() {
    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT &&
            inputAudioFormat.encoding != C.ENCODING_PCM_FLOAT
        ) {
            throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
        }
        stage.configure(inputAudioFormat.sampleRate, inputAudioFormat.channelCount)
        return inputAudioFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val size = inputBuffer.remaining()
        if (size == 0) return
        val output = replaceOutputBuffer(size)
        if (isDirectBypassed() || !stage.isActive) {
            output.put(inputBuffer)
        } else {
            stage.process(inputBuffer, output, inputAudioFormat.encoding)
        }
        output.flip()
    }
}

internal class ParametricEqStage : PcmDspStage {
    @Volatile
    private var settings = ParametricEqSettings()

    @Volatile
    private var runtime = EqRuntime(emptyArray(), 1f, 2)

    private var sampleRateHz = 0
    private var channelCount = 2

    override val isActive: Boolean
        get() = settings.enabled && (settings.bands.isNotEmpty() || abs(settings.preampDb) > 1e-5)

    fun setSettings(value: ParametricEqSettings) {
        if (settings == value) return
        settings = value
        rebuildRuntime()
    }

    override fun configure(sampleRateHz: Int, channelCount: Int) {
        this.sampleRateHz = sampleRateHz
        this.channelCount = channelCount.coerceAtLeast(1)
        rebuildRuntime()
    }

    override fun process(input: ByteBuffer, output: ByteBuffer, encoding: Int) {
        if (!isActive) {
            output.put(input)
            return
        }
        val current = runtime
        when (encoding) {
            C.ENCODING_PCM_FLOAT -> processFloat(input, output, current)
            C.ENCODING_PCM_16BIT -> processPcm16(input, output, current)
            else -> output.put(input)
        }
    }

    override fun processInPlace(buffer: ByteBuffer, encoding: Int, applyDither: Boolean) {
        if (!isActive) return
        val current = runtime
        when (encoding) {
            C.ENCODING_PCM_FLOAT -> processFloatInPlace(buffer, current)
            C.ENCODING_PCM_16BIT -> processPcm16InPlace(buffer, current)
        }
    }

    private fun rebuildRuntime() {
        val rate = sampleRateHz
        val currentSettings = settings
        if (rate <= 0 || !currentSettings.enabled) {
            runtime = EqRuntime(emptyArray(), sanitizeDbGain(currentSettings.preampDb), channelCount)
            return
        }
        val coefficients = currentSettings.bands
            .map { BiquadCoefficients.fromBand(it, rate) }
            .toTypedArray()
        runtime = EqRuntime(coefficients, sanitizeDbGain(currentSettings.preampDb), channelCount)
    }

    private fun processFloat(input: ByteBuffer, output: ByteBuffer, current: EqRuntime) {
        val frameBytes = current.channels * Float.SIZE_BYTES
        while (input.remaining() >= frameBytes) {
            for (ch in 0 until current.channels) {
                output.putFloat(current.process(input.float, ch))
            }
        }
        while (input.hasRemaining()) {
            output.put(input.get())
        }
    }

    private fun processPcm16(input: ByteBuffer, output: ByteBuffer, current: EqRuntime) {
        val frameBytes = current.channels * Short.SIZE_BYTES
        while (input.remaining() >= frameBytes) {
            for (ch in 0 until current.channels) {
                val processed = current.process(input.short / 32768f, ch)
                output.putShort(floatToPcm16(processed))
            }
        }
        while (input.hasRemaining()) {
            output.put(input.get())
        }
    }

    private fun processFloatInPlace(buffer: ByteBuffer, current: EqRuntime) {
        val end = buffer.limit()
        var offset = buffer.position()
        val frameBytes = current.channels * Float.SIZE_BYTES
        while (offset + frameBytes <= end) {
            for (ch in 0 until current.channels) {
                val sampleOffset = offset + ch * Float.SIZE_BYTES
                val value = current.process(buffer.getFloat(sampleOffset), ch)
                buffer.putFloat(sampleOffset, value)
            }
            offset += frameBytes
        }
    }

    private fun processPcm16InPlace(buffer: ByteBuffer, current: EqRuntime) {
        val end = buffer.limit()
        var offset = buffer.position()
        val frameBytes = current.channels * Short.SIZE_BYTES
        while (offset + frameBytes <= end) {
            for (ch in 0 until current.channels) {
                val sampleOffset = offset + ch * Short.SIZE_BYTES
                val value = current.process(buffer.getShort(sampleOffset) / 32768f, ch)
                buffer.putShort(sampleOffset, floatToPcm16(value))
            }
            offset += frameBytes
        }
    }

    internal class EqRuntime(
        coefficients: Array<BiquadCoefficients>,
        private val preamp: Float,
        val channels: Int,
    ) {
        private val bandCount: Int = coefficients.size
        private val flatCoeffs: DoubleArray = DoubleArray(bandCount * 5).also { dst ->
            for (band in 0 until bandCount) {
                val c = coefficients[band]
                val base = band * 5
                dst[base] = c.b0
                dst[base + 1] = c.b1
                dst[base + 2] = c.b2
                dst[base + 3] = c.a1
                dst[base + 4] = c.a2
            }
        }
        private val state: DoubleArray = DoubleArray(channels * bandCount * 4)

        fun process(input: Float, channel: Int): Float {
            var value = input.toDouble() * preamp
            val bands = bandCount
            if (bands == 0) return value.toFloat()
            val coeffs = flatCoeffs
            val st = state
            var coeffBase = 0
            var stateBase = channel * bands * 4
            for (band in 0 until bands) {
                val sx1 = st[stateBase]
                val sx2 = st[stateBase + 1]
                val sy1 = st[stateBase + 2]
                val sy2 = st[stateBase + 3]
                val output = coeffs[coeffBase] * value +
                    coeffs[coeffBase + 1] * sx1 +
                    coeffs[coeffBase + 2] * sx2 -
                    coeffs[coeffBase + 3] * sy1 -
                    coeffs[coeffBase + 4] * sy2
                st[stateBase + 1] = sx1
                st[stateBase] = value
                st[stateBase + 3] = sy1
                st[stateBase + 2] = output
                value = output
                coeffBase += 5
                stateBase += 4
            }
            return value.toFloat()
        }
    }
}

@UnstableApi
internal class ParametricEqAudioProcessor(
    internal val stage: ParametricEqStage,
    isDirectBypassed: () -> Boolean,
) : StageAudioProcessor(stage, isDirectBypassed)

internal class StereoDspStage : PcmDspStage {
    @Volatile
    private var balance = 0f

    @Volatile
    private var mono = false

    @Volatile
    private var crossfeed = 0f

    private var channels = 2

    override val isActive: Boolean
        get() = channels >= 2 && (balance != 0f || mono || crossfeed > 0f)

    fun setSettings(balance: Float, mono: Boolean, crossfeed: Float) {
        this.balance = DspSettings.sanitizeBalance(balance)
        this.mono = mono
        this.crossfeed = DspSettings.sanitizeCrossfeed(crossfeed)
    }

    override fun configure(sampleRateHz: Int, channelCount: Int) {
        channels = channelCount.coerceAtLeast(1)
    }

    override fun process(input: ByteBuffer, output: ByteBuffer, encoding: Int) {
        val start = output.position()
        output.put(input)
        val end = output.position()
        if (!isActive) return
        val savedLimit = output.limit()
        output.limit(end)
        output.position(start)
        processInPlace(output, encoding)
        output.limit(savedLimit)
        output.position(end)
    }

    override fun processInPlace(buffer: ByteBuffer, encoding: Int, applyDither: Boolean) {
        if (!isActive) return
        val start = buffer.position()
        val end = buffer.limit()
        when (encoding) {
            C.ENCODING_PCM_FLOAT -> processFloat(buffer, start, end)
            C.ENCODING_PCM_16BIT -> processPcm16(buffer, start, end)
        }
    }

    private fun processFloat(buffer: ByteBuffer, start: Int, end: Int) {
        val frameBytes = channels * Float.SIZE_BYTES
        var offset = start
        val feed = crossfeed * 0.35f
        val leftGain = if (balance > 0f) 1f - balance else 1f
        val rightGain = if (balance < 0f) 1f + balance else 1f
        while (offset + frameBytes <= end) {
            var left = buffer.getFloat(offset)
            var right = buffer.getFloat(offset + 4)
            if (feed > 0f) {
                val mixedLeft = left * (1f - feed) + right * feed
                val mixedRight = right * (1f - feed) + left * feed
                left = mixedLeft
                right = mixedRight
            }
            if (mono) {
                val center = (left + right) * 0.5f
                left = center
                right = center
            }
            left *= leftGain
            right *= rightGain
            buffer.putFloat(offset, left)
            buffer.putFloat(offset + 4, right)
            offset += frameBytes
        }
    }

    private fun processPcm16(buffer: ByteBuffer, start: Int, end: Int) {
        val frameBytes = channels * Short.SIZE_BYTES
        var offset = start
        val feed = crossfeed * 0.35f
        val leftGain = if (balance > 0f) 1f - balance else 1f
        val rightGain = if (balance < 0f) 1f + balance else 1f
        while (offset + frameBytes <= end) {
            var left = buffer.getShort(offset) / 32768f
            var right = buffer.getShort(offset + 2) / 32768f
            if (feed > 0f) {
                val mixedLeft = left * (1f - feed) + right * feed
                val mixedRight = right * (1f - feed) + left * feed
                left = mixedLeft
                right = mixedRight
            }
            if (mono) {
                val center = (left + right) * 0.5f
                left = center
                right = center
            }
            left *= leftGain
            right *= rightGain
            buffer.putShort(offset, floatToPcm16(left))
            buffer.putShort(offset + 2, floatToPcm16(right))
            offset += frameBytes
        }
    }
}

@UnstableApi
internal class StereoDspAudioProcessor(
    internal val stage: StereoDspStage,
    isDirectBypassed: () -> Boolean,
) : StageAudioProcessor(stage, isDirectBypassed)

internal class LimiterStage : PcmDspStage {
    @Volatile
    private var enabled = false

    @Volatile
    private var threshold = 1f

    @Volatile
    private var transientGuardEnabled = false

    @Volatile
    private var transientGuardThreshold = 0.96605f // -0.3 dBFS

    override val isActive: Boolean
        get() = enabled || transientGuardEnabled

    fun setSettings(settings: LimiterSettings) {
        enabled = settings.enabled
        threshold = 10.0.pow(settings.thresholdDb / 20.0).toFloat().coerceIn(0.01f, 1f)
    }

    fun setTransientGuard(enabled: Boolean, ceilingDb: Double = -0.3) {
        transientGuardThreshold = 10.0.pow(ceilingDb.coerceIn(-6.0, 0.0) / 20.0).toFloat().coerceIn(0.1f, 1f)
        transientGuardEnabled = enabled
    }

    private fun effectiveLimit(): Float = when {
        enabled && transientGuardEnabled -> minOf(threshold, transientGuardThreshold)
        enabled -> threshold
        else -> transientGuardThreshold
    }

    override fun configure(sampleRateHz: Int, channelCount: Int) = Unit

    override fun process(input: ByteBuffer, output: ByteBuffer, encoding: Int) {
        val start = output.position()
        output.put(input)
        val end = output.position()
        if (!isActive) return
        val savedLimit = output.limit()
        output.limit(end)
        output.position(start)
        processInPlace(output, encoding)
        output.limit(savedLimit)
        output.position(end)
    }

    override fun processInPlace(buffer: ByteBuffer, encoding: Int, applyDither: Boolean) {
        if (!isActive) return
        val limit = effectiveLimit()
        when (encoding) {
            C.ENCODING_PCM_FLOAT -> {
                var offset = buffer.position()
                while (offset + 4 <= buffer.limit()) {
                    buffer.putFloat(offset, buffer.getFloat(offset).coerceIn(-limit, limit))
                    offset += 4
                }
            }
            C.ENCODING_PCM_16BIT -> {
                val ceiling = (limit * 32767f).roundToInt().coerceIn(1, Short.MAX_VALUE.toInt())
                var offset = buffer.position()
                while (offset + 2 <= buffer.limit()) {
                    buffer.putShort(offset, buffer.getShort(offset).toInt().coerceIn(-ceiling, ceiling).toShort())
                    offset += 2
                }
            }
        }
    }
}

@UnstableApi
internal class LimiterAudioProcessor(
    internal val stage: LimiterStage,
    isDirectBypassed: () -> Boolean,
) : StageAudioProcessor(stage, isDirectBypassed)

internal class DitherStage : PcmDspStage {
    @Volatile
    private var mode = DitherMode.OFF
    private var randomState = 0x13579BDF

    override val isActive: Boolean
        get() = mode != DitherMode.OFF

    fun setMode(value: DitherMode) {
        mode = value
    }

    override fun configure(sampleRateHz: Int, channelCount: Int) = Unit

    override fun process(input: ByteBuffer, output: ByteBuffer, encoding: Int) {
        output.put(input)
    }

    override fun processInPlace(buffer: ByteBuffer, encoding: Int, applyDither: Boolean) {
        if (mode == DitherMode.OFF || encoding != C.ENCODING_PCM_FLOAT || !applyDither) return
        var offset = buffer.position()
        while (offset + 4 <= buffer.limit()) {
            // Standard 1-LSB triangular PDF dither before float->16-bit quantization.
            val noise = (nextRandom() + nextRandom()) * (1f / 32768f)
            buffer.putFloat(offset, (buffer.getFloat(offset) + noise).coerceIn(-1f, 1f))
            offset += 4
        }
    }

    private fun nextRandom(): Float {
        randomState = randomState * 1664525 + 1013904223
        return ((randomState ushr 8) and 0x00FF_FFFF) * (1f / 16_777_216f) - 0.5f
    }
}

@UnstableApi
internal class DitherAudioProcessor(
    internal val stage: DitherStage,
    isDirectBypassed: () -> Boolean,
) : StageAudioProcessor(stage, isDirectBypassed)

private fun floatToPcm16(sample: Float): Short {
    if (sample.isNaN()) return 0
    return (sample.coerceIn(-1f, 1f) * 32768f).roundToInt()
        .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
        .toShort()
}

/** One independent chain per player. All mutating methods are called off the audio callback. */
@UnstableApi
internal class DspProcessorChain(
    val replayGain: ReplayGainAudioProcessor = ReplayGainAudioProcessor(),
) {
    val eqStage = ParametricEqStage()
    val bassSwapStage = TransientBassSwapStage()
    val stereoStage = StereoDspStage()
    val limiterStage = LimiterStage()
    val ditherStage = DitherStage()
    val outroStatsTap = AutomixOutroStatsTap()

    @Volatile
    var directBypass: Boolean = false
        private set

    val isDirectBypassed: Boolean
        get() = directBypass || replayGain.directBypass || com.amplayer.navidrome.core.playback.usb.UsbExclusiveOutputBridge.isDirectDsdOrDopActive

    @Volatile
    var settings: DspSettings = DspSettings()
        private set

    val audioProcessors: Array<AudioProcessor> = arrayOf(
        replayGain,
        ParametricEqAudioProcessor(eqStage) { isDirectBypassed },
        TransientBassSwapAudioProcessor(bassSwapStage) { isDirectBypassed },
        StereoDspAudioProcessor(stereoStage) { isDirectBypassed },
        LimiterAudioProcessor(limiterStage) { isDirectBypassed },
        DitherAudioProcessor(ditherStage) { isDirectBypassed },
    )

    val hasActiveStage: Boolean
        get() = !isDirectBypassed && (
            !isUnity(replayGain.effectiveLinearGain) ||
                eqStage.isActive ||
                bassSwapStage.isActive ||
                stereoStage.isActive ||
                limiterStage.isActive ||
                ditherStage.isActive
            )

    fun configureStages(sampleRateHz: Int, channelCount: Int) {
        eqStage.configure(sampleRateHz, channelCount)
        bassSwapStage.configure(sampleRateHz, channelCount)
        stereoStage.configure(sampleRateHz, channelCount)
        limiterStage.configure(sampleRateHz, channelCount)
        ditherStage.configure(sampleRateHz, channelCount)
        outroStatsTap.configure(sampleRateHz, channelCount)
    }

    fun applySettings(settings: DspSettings, directBypass: Boolean) {
        this.settings = settings
        this.directBypass = directBypass
        replayGain.setPreventClipping(settings.replayGainPreventClipping)
        replayGain.directBypass = directBypass
        eqStage.setSettings(settings.parametricEq)
        stereoStage.setSettings(settings.balance, settings.mono, settings.crossfeed)
        limiterStage.setSettings(settings.limiter)
        ditherStage.setMode(settings.dither)
        if (directBypass) {
            clearTransientAutomixDsp()
            setOutroStatsEnabled(false)
        }
    }

    fun setTransientAutomixBassSwap(
        lowShelfGainDb: Double,
        cutoffHz: Double = com.amplayer.navidrome.core.playback.crossfade.AutomixBassSwapPlan.DEFAULT_CUTOFF_HZ,
        q: Double = com.amplayer.navidrome.core.playback.crossfade.AutomixBassSwapPlan.DEFAULT_Q,
    ) {
        if (isDirectBypassed) {
            clearTransientAutomixDsp()
            return
        }
        bassSwapStage.setLowShelfGainDb(gainDb = lowShelfGainDb, cutoffHz = cutoffHz, q = q)
        limiterStage.setTransientGuard(enabled = bassSwapStage.isActive)
    }

    fun clearTransientAutomixDsp() {
        bassSwapStage.clear()
        limiterStage.setTransientGuard(enabled = false)
    }

    fun setOutroStatsEnabled(enabled: Boolean) {
        val active = enabled && !isDirectBypassed
        if (outroStatsTap.enabled != active) {
            outroStatsTap.enabled = active
            if (!active) outroStatsTap.reset()
        }
    }

    fun resetOutroStats() {
        outroStatsTap.reset()
    }

    fun processFloatBuffer(buffer: ByteBuffer, outputPcm16: Boolean) {
        if (isDirectBypassed) return
        val gain = replayGain.effectiveLinearGain
        if (!isUnity(gain)) {
            var offset = buffer.position()
            val end = buffer.limit()
            while (offset + 4 <= end) {
                // Keep headroom for downstream EQ/stereo/limiter. Quantize only at output.
                buffer.putFloat(offset, buffer.getFloat(offset) * gain)
                offset += 4
            }
        }
        eqStage.processInPlace(buffer, C.ENCODING_PCM_FLOAT)
        bassSwapStage.processInPlace(buffer, C.ENCODING_PCM_FLOAT)
        stereoStage.processInPlace(buffer, C.ENCODING_PCM_FLOAT)
        limiterStage.processInPlace(buffer, C.ENCODING_PCM_FLOAT)
        ditherStage.processInPlace(buffer, C.ENCODING_PCM_FLOAT, outputPcm16)
        if (outroStatsTap.enabled) {
            outroStatsTap.observeFloatBuffer(buffer)
        }
    }
}
