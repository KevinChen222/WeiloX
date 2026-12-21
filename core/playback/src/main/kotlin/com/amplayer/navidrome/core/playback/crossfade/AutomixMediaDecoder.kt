package com.amplayer.navidrome.core.playback.crossfade

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaDataSource
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Process
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.FileDataSource
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheDataSource
import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Strictly local / already-buffered byte source for zero-HTTP Automix cue analysis.
 */
@UnstableApi
internal sealed interface AutomixByteSource {
    data class LocalFile(val file: File) : AutomixByteSource
    data class ContentUri(val uriString: String) : AutomixByteSource
    data class MemoryBytes(val bytes: ByteArray, val label: String) : AutomixByteSource
    data class ReadOnlySimpleCache(
        val cache: Cache,
        val cacheKey: String,
        val maxReadableBytes: Long,
        val totalContentLength: Long = C.LENGTH_UNSET.toLong(),
    ) : AutomixByteSource
}

/**
 * Decodes a bounded intro or outro window directly into an [AutomixCueAnalysis] without writing
 * to disk or making network requests. Abstracted so JVM tests can supply a deterministic fake.
 */
@UnstableApi
internal interface AutomixCueDecoder {
    suspend fun analyzeWindow(
        source: AutomixByteSource,
        startPositionMs: Long,
        maxDurationMs: Long,
        analyzeIntro: Boolean,
        analyzeOutro: Boolean,
        trackBaseOffsetMs: Long = 0L,
    ): AutomixCueAnalysis?
}

/**
 * Streaming 10ms RMS + first-difference transient accumulator used during MediaCodec decoding so
 * peak memory stays under ~32 KiB regardless of track format or sample rate.
 */
internal class AutomixEnvelopeAccumulator(
    sampleRateHz: Int,
    channelCount: Int,
    maxDurationMs: Long,
) {
    private val channels = channelCount.coerceAtLeast(1)
    private val invChannels = 1f / channels.toFloat()
    private val samplesPerFrame = ((sampleRateHz.coerceAtLeast(8_000) * AutomixCueAnalyzer.FRAME_MS) / 1_000L)
        .toInt()
        .coerceAtLeast(1)
    private val maxFrames = ((maxDurationMs.coerceAtLeast(AutomixCueAnalyzer.FRAME_MS) / AutomixCueAnalyzer.FRAME_MS) + 1L)
        .coerceIn(1L, 3_000L)
        .toInt()

    private val rmsFrames = FloatArray(maxFrames)
    private val diffRmsFrames = FloatArray(maxFrames)
    private var frameCount = 0
    private var bucketSamples = 0
    private var sumSq = 0.0
    private var sumDiffSq = 0.0
    private var prevMono = 0f

    val isFull: Boolean
        get() = frameCount >= maxFrames

    val capturedFrameCount: Int
        get() = frameCount

    fun feed(buffer: ByteBuffer, pcmEncoding: Int) {
        if (isFull || !buffer.hasRemaining()) return
        val slice = buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        when (pcmEncoding) {
            AudioFormat.ENCODING_PCM_FLOAT -> {
                val frameBytes = channels * Float.SIZE_BYTES
                while (!isFull && slice.remaining() >= frameBytes) {
                    var mono = 0f
                    for (ch in 0 until channels) {
                        val s = slice.float
                        if (s.isFinite()) mono += s
                    }
                    pushMono(mono * invChannels)
                }
            }

            else -> {
                // Default MediaCodec decoded PCM is 16-bit signed little-endian.
                val frameBytes = channels * Short.SIZE_BYTES
                val scale = invChannels / 32768f
                while (!isFull && slice.remaining() >= frameBytes) {
                    var monoSum = 0
                    for (ch in 0 until channels) {
                        monoSum += slice.short.toInt()
                    }
                    pushMono(monoSum * scale)
                }
            }
        }
    }

    private fun pushMono(mono: Float) {
        val diff = mono - prevMono
        prevMono = mono
        sumSq += mono * mono
        sumDiffSq += diff * diff
        bucketSamples++
        if (bucketSamples >= samplesPerFrame) {
            rmsFrames[frameCount] = sqrt(sumSq / bucketSamples).toFloat()
            diffRmsFrames[frameCount] = sqrt(sumDiffSq / bucketSamples).toFloat()
            frameCount++
            bucketSamples = 0
            sumSq = 0.0
            sumDiffSq = 0.0
        }
    }

    fun finish(
        windowStartOffsetMs: Long,
        analyzeIntro: Boolean,
        analyzeOutro: Boolean,
    ): AutomixCueAnalysis? {
        if (frameCount < MIN_USEFUL_FRAMES) return null
        return AutomixCueAnalyzer.analyzeEnvelopeWindow(
            rmsFrames = rmsFrames.copyOf(frameCount),
            diffRmsFrames = diffRmsFrames.copyOf(frameCount),
            windowStartOffsetMs = windowStartOffsetMs,
            analyzeIntro = analyzeIntro,
            analyzeOutro = analyzeOutro,
        )
    }

    private companion object {
        private const val MIN_USEFUL_FRAMES: Int = 50 // 0.5s
    }
}

/**
 * Low-priority Android [MediaExtractor] + [MediaCodec] envelope decoder for Automix.
 *
 * Strictly zero disk writes, zero network access, hard wall-clock time cap ([WALL_TIMEOUT_MS]),
 * and immediate resource release in `finally`.
 */
@UnstableApi
internal class AndroidMediaCodecAutomixDecoder(
    private val context: Context,
) : AutomixCueDecoder {

    override suspend fun analyzeWindow(
        source: AutomixByteSource,
        startPositionMs: Long,
        maxDurationMs: Long,
        analyzeIntro: Boolean,
        analyzeOutro: Boolean,
        trackBaseOffsetMs: Long,
    ): AutomixCueAnalysis? {
        currentCoroutineContext().ensureActive()
        val prevPriority = runSuspendCatching { Process.getThreadPriority(Process.myTid()) }.getOrNull()
        runSuspendCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND) }

        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        var dataSourceToClose: MediaDataSource? = null
        try {
            when (source) {
                is AutomixByteSource.LocalFile -> {
                    if (!source.file.exists() || !source.file.isFile || source.file.length() <= 0L) return null
                    extractor.setDataSource(source.file.path)
                }

                is AutomixByteSource.ContentUri -> {
                    extractor.setDataSource(context, Uri.parse(source.uriString), null)
                }

                is AutomixByteSource.MemoryBytes -> {
                    if (source.bytes.isEmpty()) return null
                    val memSource = ByteArrayMediaDataSource(source.bytes)
                    dataSourceToClose = memSource
                    extractor.setDataSource(memSource)
                }

                is AutomixByteSource.ReadOnlySimpleCache -> {
                    if (source.maxReadableBytes <= 0L) return null
                    val cacheSource = SimpleCacheReadOnlyMediaDataSource(
                        cache = source.cache,
                        cacheKey = source.cacheKey,
                        maxReadableBytes = source.maxReadableBytes,
                        totalContentLength = source.totalContentLength,
                    )
                    dataSourceToClose = cacheSource
                    extractor.setDataSource(cacheSource)
                }
            }

            val audioTrackIndex = findAudioTrackIndex(extractor)
            if (audioTrackIndex < 0) return null
            extractor.selectTrack(audioTrackIndex)
            val trackFormat = extractor.getTrackFormat(audioTrackIndex)
            val mime = trackFormat.getString(MediaFormat.KEY_MIME) ?: return null
            var sampleRateHz = trackFormat.getIntegerOrDefault(MediaFormat.KEY_SAMPLE_RATE, 44_100)
            var channelCount = trackFormat.getIntegerOrDefault(MediaFormat.KEY_CHANNEL_COUNT, 2)
            var pcmEncoding = AudioFormat.ENCODING_PCM_16BIT

            val requestedStartUs = startPositionMs.coerceAtLeast(0L) * 1_000L
            if (requestedStartUs > 0L) {
                extractor.seekTo(requestedStartUs, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
            }
            val actualStartMs = (extractor.sampleTime.takeIf { it >= 0L } ?: requestedStartUs) / 1_000L

            val activeCodec = MediaCodec.createDecoderByType(mime)
            codec = activeCodec
            activeCodec.configure(trackFormat, null, null, 0)
            activeCodec.start()

            var accumulator = AutomixEnvelopeAccumulator(
                sampleRateHz = sampleRateHz,
                channelCount = channelCount,
                maxDurationMs = maxDurationMs,
            )
            val bufferInfo = MediaCodec.BufferInfo()
            val deadlineNs = System.nanoTime() + WALL_TIMEOUT_MS * 1_000_000L
            var inputDone = false
            var outputDone = false

            while (!outputDone && !accumulator.isFull && System.nanoTime() < deadlineNs) {
                currentCoroutineContext().ensureActive()
                if (!inputDone) {
                    val inIndex = activeCodec.dequeueInputBuffer(CODEC_POLL_TIMEOUT_US)
                    if (inIndex >= 0) {
                        val inBuf = activeCodec.getInputBuffer(inIndex)
                        val sampleSize = if (inBuf != null) extractor.readSampleData(inBuf, 0) else -1
                        if (sampleSize < 0) {
                            activeCodec.queueInputBuffer(
                                inIndex,
                                0,
                                0,
                                0L,
                                MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                            )
                            inputDone = true
                        } else {
                            val ptsUs = extractor.sampleTime.coerceAtLeast(0L)
                            activeCodec.queueInputBuffer(inIndex, 0, sampleSize, ptsUs, 0)
                            extractor.advance()
                        }
                    }
                }

                val outIndex = activeCodec.dequeueOutputBuffer(bufferInfo, CODEC_POLL_TIMEOUT_US)
                when {
                    outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val outFmt = activeCodec.outputFormat
                        sampleRateHz = outFmt.getIntegerOrDefault(MediaFormat.KEY_SAMPLE_RATE, sampleRateHz)
                        channelCount = outFmt.getIntegerOrDefault(MediaFormat.KEY_CHANNEL_COUNT, channelCount)
                        pcmEncoding = outFmt.getIntegerOrDefault(
                            MediaFormat.KEY_PCM_ENCODING,
                            AudioFormat.ENCODING_PCM_16BIT,
                        )
                        if (accumulator.capturedFrameCount == 0) {
                            accumulator = AutomixEnvelopeAccumulator(
                                sampleRateHz = sampleRateHz,
                                channelCount = channelCount,
                                maxDurationMs = maxDurationMs,
                            )
                        }
                    }

                    outIndex >= 0 -> {
                        try {
                            if (bufferInfo.size > 0) {
                                val outBuf = activeCodec.getOutputBuffer(outIndex)
                                if (outBuf != null) {
                                    outBuf.position(bufferInfo.offset)
                                    outBuf.limit(bufferInfo.offset + bufferInfo.size)
                                    accumulator.feed(outBuf, pcmEncoding)
                                }
                            }
                        } finally {
                            activeCodec.releaseOutputBuffer(outIndex, false)
                        }
                        if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            outputDone = true
                        }
                    }
                }
            }

            return accumulator.finish(
                windowStartOffsetMs = (actualStartMs - trackBaseOffsetMs).coerceAtLeast(0L),
                analyzeIntro = analyzeIntro,
                analyzeOutro = analyzeOutro,
            )
        } catch (ce: kotlinx.coroutines.CancellationException) {
            throw ce
        } catch (_: Throwable) {
            // Never fail playback on unsupported container/truncated prefix; fall back gracefully.
            return null
        } finally {
            runSuspendCatching { codec?.stop() }
            runSuspendCatching { codec?.release() }
            runSuspendCatching { extractor.release() }
            runSuspendCatching { dataSourceToClose?.close() }
            if (prevPriority != null) {
                runSuspendCatching { Process.setThreadPriority(prevPriority) }
            }
        }
    }

    private fun findAudioTrackIndex(extractor: MediaExtractor): Int {
        for (i in 0 until extractor.trackCount) {
            val mime = runCatching { extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME) }.getOrNull()
            if (mime != null && mime.startsWith("audio/", ignoreCase = true)) {
                return i
            }
        }
        return -1
    }

    private fun MediaFormat.getIntegerOrDefault(key: String, default: Int): Int =
        if (containsKey(key)) runCatching { getInteger(key) }.getOrDefault(default) else default

    private class ByteArrayMediaDataSource(
        private var data: ByteArray?,
    ) : MediaDataSource() {
        override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
            val bytes = data ?: return -1
            if (position < 0L || position >= bytes.size) return -1
            val available = (bytes.size - position.toInt()).coerceAtMost(size)
            if (available <= 0) return -1
            System.arraycopy(bytes, position.toInt(), buffer, offset, available)
            return available
        }

        override fun getSize(): Long = data?.size?.toLong() ?: -1L

        override fun close() {
            data = null
        }
    }

    /**
     * Strictly read-only [MediaDataSource] backed exclusively by Media3 [Cache] spans.
     * Uses a throwing zero-network upstream so it is physically incapable of issuing HTTP calls.
     */
    private class SimpleCacheReadOnlyMediaDataSource(
        private val cache: Cache,
        private val cacheKey: String,
        private val maxReadableBytes: Long,
        private val totalContentLength: Long,
    ) : MediaDataSource() {
        private val cacheDataSource = CacheDataSource(
            cache,
            ZeroNetworkDataSource(),
            FileDataSource(),
            null,
            CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR,
            null,
        )

        override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
            if (position < 0L || size <= 0) return -1
            val readableEnd = if (totalContentLength > 0L) totalContentLength else maxReadableBytes
            if (position >= readableEnd) return -1
            val requested = minOf(size.toLong(), readableEnd - position)
            val cachedAtPos = cache.getCachedLength(cacheKey, position, requested)
            if (cachedAtPos <= 0L) return -1
            val toRead = minOf(requested, cachedAtPos).toInt()
            val spec = DataSpec.Builder()
                .setUri(Uri.parse("amplayer://automix-cache/$cacheKey"))
                .setKey(cacheKey)
                .setPosition(position)
                .setLength(toRead.toLong())
                .build()
            return try {
                cacheDataSource.open(spec)
                var totalRead = 0
                while (totalRead < toRead) {
                    val read = cacheDataSource.read(buffer, offset + totalRead, toRead - totalRead)
                    if (read <= 0) break
                    totalRead += read
                }
                if (totalRead > 0) totalRead else -1
            } catch (_: IOException) {
                -1
            } finally {
                runCatching { cacheDataSource.close() }
            }
        }

        override fun getSize(): Long = if (totalContentLength > 0L) totalContentLength else maxReadableBytes

        override fun close() {
            runCatching { cacheDataSource.close() }
        }
    }

    private class ZeroNetworkDataSource : BaseDataSource(/* isNetwork = */ false) {
        override fun open(dataSpec: DataSpec): Long {
            throw IOException("Zero-network Automix cache probe forbids upstream access")
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int = C.RESULT_END_OF_INPUT
        override fun getUri(): Uri? = null
        override fun close() = Unit
    }

    companion object {
        const val INTRO_PROBE_WINDOW_MS: Long = 12_000L
        const val OUTRO_PROBE_WINDOW_MS: Long = 15_000L
        private const val WALL_TIMEOUT_MS: Long = 1_500L
        private const val CODEC_POLL_TIMEOUT_US: Long = 10_000L
    }
}
