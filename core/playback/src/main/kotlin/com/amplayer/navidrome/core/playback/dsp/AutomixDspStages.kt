package com.amplayer.navidrome.core.playback.dsp

import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import com.amplayer.navidrome.core.playback.crossfade.AutomixBassSwapPlan
import com.amplayer.navidrome.core.playback.crossfade.AutomixCueAnalysis
import com.amplayer.navidrome.core.playback.crossfade.AutomixCueAnalyzer
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Transient low-frequency low-shelf biquad filter used during long Automix overlaps (`>= 3s`)
 * to swap bass energy cleanly between outgoing primary and incoming secondary players.
 *
 * Uses Direct Form II Transposed delay states so time-varying gain sweeps produce zero clicks,
 * and atomic `@Volatile` coefficient snapshots so [clear] immediately restores 100% transparent
 * passthrough on player promotion without resetting the decoder or altering user PEQ bands.
 */
internal class TransientBassSwapStage : PcmDspStage {

    private data class CoeffsSnapshot(
        val active: Boolean,
        val gainDb: Double,
        val b0: Double,
        val b1: Double,
        val b2: Double,
        val a1: Double,
        val a2: Double,
    ) {
        companion object {
            val INACTIVE = CoeffsSnapshot(
                active = false,
                gainDb = 0.0,
                b0 = 1.0,
                b1 = 0.0,
                b2 = 0.0,
                a1 = 0.0,
                a2 = 0.0,
            )
        }
    }

    @Volatile
    private var coeffs: CoeffsSnapshot = CoeffsSnapshot.INACTIVE

    @Volatile
    private var targetGainDb: Double = 0.0

    @Volatile
    private var targetCutoffHz: Double = AutomixBassSwapPlan.DEFAULT_CUTOFF_HZ

    @Volatile
    private var targetQ: Double = AutomixBassSwapPlan.DEFAULT_Q

    @Volatile
    private var sampleRateHz: Int = 48_000

    @Volatile
    private var channelCount: Int = 2

    @Volatile
    private var resetStatePending: Boolean = false

    // Direct Form II Transposed state per channel: [z1_ch0, z2_ch0, z1_ch1, z2_ch1, ...].
    // Touched only on the audio rendering thread.
    private var state: DoubleArray = DoubleArray(4)

    override val isActive: Boolean
        get() = coeffs.active

    val currentGainDb: Double
        get() = coeffs.gainDb

    fun setLowShelfGainDb(
        gainDb: Double,
        cutoffHz: Double = AutomixBassSwapPlan.DEFAULT_CUTOFF_HZ,
        q: Double = AutomixBassSwapPlan.DEFAULT_Q,
    ) {
        val safeGain = if (gainDb.isFinite()) gainDb.coerceIn(MIN_CUT_DB, 0.0) else 0.0
        val safeCutoff = if (cutoffHz.isFinite()) cutoffHz.coerceIn(40.0, 400.0) else AutomixBassSwapPlan.DEFAULT_CUTOFF_HZ
        val safeQ = if (q.isFinite()) q.coerceIn(0.3, 2.0) else AutomixBassSwapPlan.DEFAULT_Q
        targetGainDb = safeGain
        targetCutoffHz = safeCutoff
        targetQ = safeQ
        publishCoeffs(safeGain, safeCutoff, safeQ, sampleRateHz)
    }

    /**
     * Atomically zeroes transient bass-swap coefficients and schedules delay-state zeroing.
     */
    fun clear() {
        targetGainDb = 0.0
        coeffs = CoeffsSnapshot.INACTIVE
        resetStatePending = true
    }

    override fun configure(sampleRateHz: Int, channelCount: Int) {
        val safeRate = sampleRateHz.coerceAtLeast(8_000)
        val safeChannels = channelCount.coerceAtLeast(1)
        this.sampleRateHz = safeRate
        this.channelCount = safeChannels
        if (state.size < safeChannels * 2) {
            state = DoubleArray(safeChannels * 2)
        } else {
            state.fill(0.0)
        }
        resetStatePending = false
        publishCoeffs(targetGainDb, targetCutoffHz, targetQ, safeRate)
    }

    override fun process(input: ByteBuffer, output: ByteBuffer, encoding: Int) {
        val start = output.position()
        output.put(input)
        val end = output.position()
        if (!coeffs.active) return
        val savedLimit = output.limit()
        output.limit(end)
        output.position(start)
        processInPlace(output, encoding)
        output.limit(savedLimit)
        output.position(end)
    }

    override fun processInPlace(buffer: ByteBuffer, encoding: Int, applyDither: Boolean) {
        val activeCoeffs = coeffs
        if (!activeCoeffs.active) {
            if (resetStatePending) {
                state.fill(0.0)
                resetStatePending = false
            }
            return
        }
        val channels = channelCount.coerceAtLeast(1)
        if (state.size < channels * 2) {
            state = DoubleArray(channels * 2)
        } else if (resetStatePending) {
            state.fill(0.0)
            resetStatePending = false
        }
        when (encoding) {
            C.ENCODING_PCM_FLOAT -> processFloatInPlace(buffer, activeCoeffs, channels)
            C.ENCODING_PCM_16BIT -> processPcm16InPlace(buffer, activeCoeffs, channels)
        }
    }

    private fun publishCoeffs(gainDb: Double, cutoffHz: Double, q: Double, rateHz: Int) {
        if (abs(gainDb) < BYPASS_EPSILON_DB || rateHz <= 0) {
            coeffs = CoeffsSnapshot.INACTIVE
            return
        }
        val bq = BiquadCoefficients.fromBand(
            band = PeqBand(
                type = PeqFilterType.LOW_SHELF,
                frequencyHz = cutoffHz,
                q = q,
                gainDb = gainDb,
            ),
            sampleRateHz = rateHz,
        )
        coeffs = CoeffsSnapshot(
            active = true,
            gainDb = gainDb,
            b0 = bq.b0,
            b1 = bq.b1,
            b2 = bq.b2,
            a1 = bq.a1,
            a2 = bq.a2,
        )
    }

    private fun processFloatInPlace(buffer: ByteBuffer, c: CoeffsSnapshot, channels: Int) {
        val end = buffer.limit()
        var offset = buffer.position()
        val frameBytes = channels * Float.SIZE_BYTES
        val st = state
        val b0 = c.b0
        val b1 = c.b1
        val b2 = c.b2
        val a1 = c.a1
        val a2 = c.a2
        while (offset + frameBytes <= end) {
            for (ch in 0 until channels) {
                val sampleOffset = offset + ch * Float.SIZE_BYTES
                val x = buffer.getFloat(sampleOffset).toDouble()
                val idx = ch * 2
                val z1 = st[idx]
                val z2 = st[idx + 1]
                val y = b0 * x + z1
                st[idx] = b1 * x - a1 * y + z2
                st[idx + 1] = b2 * x - a2 * y
                buffer.putFloat(sampleOffset, y.toFloat())
            }
            offset += frameBytes
        }
    }

    private fun processPcm16InPlace(buffer: ByteBuffer, c: CoeffsSnapshot, channels: Int) {
        val end = buffer.limit()
        var offset = buffer.position()
        val frameBytes = channels * Short.SIZE_BYTES
        val st = state
        val b0 = c.b0
        val b1 = c.b1
        val b2 = c.b2
        val a1 = c.a1
        val a2 = c.a2
        while (offset + frameBytes <= end) {
            for (ch in 0 until channels) {
                val sampleOffset = offset + ch * Short.SIZE_BYTES
                val x = buffer.getShort(sampleOffset) / 32768.0
                val idx = ch * 2
                val z1 = st[idx]
                val z2 = st[idx + 1]
                val y = b0 * x + z1
                st[idx] = b1 * x - a1 * y + z2
                st[idx + 1] = b2 * x - a2 * y
                val clamped = if (y.isNaN()) 0 else (y.coerceIn(-1.0, 1.0) * 32768.0)
                    .roundToInt()
                    .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                buffer.putShort(sampleOffset, clamped.toShort())
            }
            offset += frameBytes
        }
    }

    private companion object {
        private const val MIN_CUT_DB: Double = -18.0
        private const val BYPASS_EPSILON_DB: Double = 0.05
    }
}

@UnstableApi
internal class TransientBassSwapAudioProcessor(
    internal val stage: TransientBassSwapStage,
    isDirectBypassed: () -> Boolean,
) : StageAudioProcessor(stage, isDirectBypassed)

/**
 * Zero-allocation circular sliding RMS & transient stats tap attached to the end of the primary
 * [DspProcessorChain] so streaming tracks (whose tails are not cached on disk) still provide
 * real-time 12s–15s outro envelope, decay, and tempo estimates for Automix with zero HTTP calls.
 */
internal class AutomixOutroStatsTap(
    private val capacityFrames: Int = DEFAULT_CAPACITY_FRAMES,
) {
    @Volatile
    var enabled: Boolean = false

    private val lock = Any()
    private val rmsRing = FloatArray(capacityFrames)
    private val diffRmsRing = FloatArray(capacityFrames)
    private var writePos: Int = 0
    private var filledCount: Int = 0

    @Volatile
    private var channels: Int = 2

    @Volatile
    private var samplesPerFrame: Int = 480 // 10ms at 48 kHz

    // Audio-thread-local accumulators (zero allocation during write).
    private var bucketSamples: Int = 0
    private var sumSq: Double = 0.0
    private var sumDiffSq: Double = 0.0
    private var prevMono: Float = 0f

    fun configure(sampleRateHz: Int, channelCount: Int) {
        val safeRate = sampleRateHz.coerceAtLeast(8_000)
        val safeChannels = channelCount.coerceAtLeast(1)
        channels = safeChannels
        samplesPerFrame = ((safeRate * AutomixCueAnalyzer.FRAME_MS) / 1_000L).toInt().coerceAtLeast(1)
        reset()
    }

    fun reset() {
        synchronized(lock) {
            writePos = 0
            filledCount = 0
            bucketSamples = 0
            sumSq = 0.0
            sumDiffSq = 0.0
            prevMono = 0f
        }
    }

    fun observeFloatBuffer(buffer: ByteBuffer) {
        if (!enabled) return
        val chCount = channels.coerceAtLeast(1)
        val frameBytes = chCount * Float.SIZE_BYTES
        val invCh = 1f / chCount.toFloat()
        var offset = buffer.position()
        val limit = buffer.limit()
        while (offset + frameBytes <= limit) {
            var mono = 0f
            for (ch in 0 until chCount) {
                val s = buffer.getFloat(offset + ch * Float.SIZE_BYTES)
                if (s.isFinite()) mono += s
            }
            pushMonoSample(mono * invCh)
            offset += frameBytes
        }
    }

    fun observePcmBuffer(buffer: ByteBuffer, encoding: Int) {
        if (!enabled) return
        if (encoding == C.ENCODING_PCM_FLOAT) {
            observeFloatBuffer(buffer)
            return
        }
        val chCount = channels.coerceAtLeast(1)
        val sampleBytes = when (encoding) {
            C.ENCODING_PCM_16BIT -> 2
            C.ENCODING_PCM_24BIT -> 3
            C.ENCODING_PCM_32BIT -> 4
            else -> return
        }
        val frameBytes = chCount * sampleBytes
        val invCh = 1f / chCount.toFloat()
        var offset = buffer.position()
        val limit = buffer.limit()
        while (offset + frameBytes <= limit) {
            var mono = 0f
            for (ch in 0 until chCount) {
                val sampleOffset = offset + ch * sampleBytes
                val sample = when (encoding) {
                    C.ENCODING_PCM_16BIT -> buffer.getShort(sampleOffset) * (1f / 32768f)
                    C.ENCODING_PCM_24BIT -> {
                        val packed = ((buffer.get(sampleOffset).toInt() and 0xff) shl 8) or
                            ((buffer.get(sampleOffset + 1).toInt() and 0xff) shl 16) or
                            (buffer.get(sampleOffset + 2).toInt() shl 24)
                        packed * (1f / 2147483648f)
                    }
                    else -> buffer.getInt(sampleOffset) * (1f / 2147483648f)
                }
                mono += sample
            }
            pushMonoSample(mono * invCh)
            offset += frameBytes
        }
    }

    private fun pushMonoSample(mono: Float) {
        val diff = mono - prevMono
        prevMono = mono
        sumSq += mono * mono
        sumDiffSq += diff * diff
        bucketSamples++
        val target = samplesPerFrame
        if (bucketSamples >= target) {
            val rms = sqrt(sumSq / bucketSamples).toFloat()
            val diffRms = sqrt(sumDiffSq / bucketSamples).toFloat()
            bucketSamples = 0
            sumSq = 0.0
            sumDiffSq = 0.0
            synchronized(lock) {
                rmsRing[writePos] = rms
                diffRmsRing[writePos] = diffRms
                writePos = (writePos + 1) % capacityFrames
                if (filledCount < capacityFrames) filledCount++
            }
        }
    }

    fun capturedFrameCount(): Int = synchronized(lock) { filledCount }

    /**
     * Produces an [AutomixCueAnalysis] over the latest circular window (`<= 15s`) without blocking
     * the audio thread beyond a tiny primitive array copy.
     */
    fun snapshotAnalysis(
        currentPositionMs: Long,
        maxWindowFrames: Int = DEFAULT_SNAPSHOT_FRAMES,
    ): AutomixCueAnalysis? {
        val rmsCopy: FloatArray
        val diffCopy: FloatArray
        synchronized(lock) {
            val count = minOf(filledCount, maxWindowFrames.coerceIn(1, capacityFrames))
            if (count < MIN_ANALYSIS_FRAMES) return null
            rmsCopy = FloatArray(count)
            diffCopy = FloatArray(count)
            val startIdx = (writePos - count + capacityFrames) % capacityFrames
            for (i in 0 until count) {
                val src = (startIdx + i) % capacityFrames
                rmsCopy[i] = rmsRing[src]
                diffCopy[i] = diffRmsRing[src]
            }
        }
        val windowDurationMs = rmsCopy.size * AutomixCueAnalyzer.FRAME_MS
        val windowStartMs = (currentPositionMs - windowDurationMs).coerceAtLeast(0L)
        return AutomixCueAnalyzer.analyzeEnvelopeWindow(
            rmsFrames = rmsCopy,
            diffRmsFrames = diffCopy,
            windowStartOffsetMs = windowStartMs,
            analyzeIntro = false,
            analyzeOutro = true,
        )
    }

    companion object {
        const val DEFAULT_CAPACITY_FRAMES: Int = 1_600 // 16s at 10ms/frame
        const val DEFAULT_SNAPSHOT_FRAMES: Int = 1_500 // 15s outro window
        private const val MIN_ANALYSIS_FRAMES: Int = 150 // 1.5s minimum
    }
}
