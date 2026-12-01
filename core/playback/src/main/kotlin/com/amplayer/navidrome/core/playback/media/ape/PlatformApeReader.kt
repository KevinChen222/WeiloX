package com.amplayer.navidrome.core.playback.media.ape

import android.media.MediaCodec
import android.media.MediaCodecList
import android.media.MediaDataSource
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.ParserException
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import com.amplayer.navidrome.core.playback.ApeDecoderObservation
import com.amplayer.navidrome.core.playback.ObservedAudioDecoder
import com.amplayer.navidrome.core.playback.PlaybackAudioDecoderMode
import com.amplayer.navidrome.core.playback.PlaybackAudioInput
import com.amplayer.navidrome.core.playback.playbackDecoderMode
import java.io.IOException
import java.nio.ByteBuffer

/** Reads one clear platform audio track and supplies PCM to Media3's ordinary audio renderer. */
@UnstableApi
internal class PlatformApeReader private constructor(
    private val data: LocalMediaDataSource,
    private val extractor: MediaExtractor,
    private val inputFormat: MediaFormat,
    private val mime: String,
    val durationUs: Long,
) : AutoCloseable {
    private var codec: MediaCodec? = null
    private var format: Format? = null
    private var decoderObservation: ApeDecoderObservation? = null
    private val info = MediaCodec.BufferInfo()
    private var inputEnded = false
    private var lastOutputEndFrame = 0L
    private var idlePolls = 0
    private var rawBuffer = ByteBuffer.allocate(0)

    private fun start(seekUs: Long) {
        if (mime == MimeTypes.AUDIO_RAW) {
            format = pcmFormat(inputFormat)
            if (seekUs > 0) extractor.seekTo(seekUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            return
        }
        val name = MediaCodecList(MediaCodecList.REGULAR_CODECS).findDecoderForFormat(inputFormat)
            ?: unsupported("No Android decoder for $mime")
        if (seekUs > 0) extractor.seekTo(seekUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
        val decoder = MediaCodec.createByCodecName(name)
        codec = decoder
        // Forward codec-specific data and the complete track format to Android.
        decoder.configure(inputFormat, null, null, 0)
        decoder.start()
        decoderObservation = ApeDecoderObservation(
            input = PlaybackAudioInput(
                mimeType = mime,
                containerMimeType = LOCAL_APE_MIME,
                codecs = inputFormat.getString(MediaFormat.KEY_CODECS_STRING)?.takeIf(String::isNotBlank),
                // MediaFormat.KEY_BIT_RATE belongs to the selected audio track.
                bitrateBps = inputFormat.getInteger(MediaFormat.KEY_BIT_RATE, 0).takeIf { it > 0 },
                sampleRateHz = inputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE, 0).takeIf { it > 0 },
                channelCount = inputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT, 0).takeIf { it > 0 },
            ),
            decoder = ObservedAudioDecoder(
                name,
                runCatching { decoder.codecInfo.playbackDecoderMode() }.getOrDefault(PlaybackAudioDecoderMode.MEDIA_CODEC),
            ),
        )
    }

    fun readPcm(clipEndUs: Long?, consume: (Format, ByteBuffer, Long) -> Unit): Boolean {
        val decoder = codec
        return if (decoder == null) readRaw(clipEndUs, consume) else readCodec(decoder, clipEndUs, consume)
    }

    private fun readRaw(clipEndUs: Long?, consume: (Format, ByteBuffer, Long) -> Unit): Boolean {
        val pcm = checkNotNull(format)
        val size = extractor.sampleSize
        if (size < 0) {
            checkEnd(lastOutputEndFrame, pcm.sampleRate, expectedEnd(clipEndUs))
            return false
        }
        val timeUs = extractor.sampleTime
        if (size !in 1..MAX_RAW_PACKET_BYTES || timeUs < 0 ||
            extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_ENCRYPTED != 0
        ) unsupported("Unsupported Android APE PCM packet")
        val first = apeFrameAtTime(timeUs, pcm.sampleRate)
        if (rawBuffer.capacity() < size) rawBuffer = ByteBuffer.allocateDirect(size.toInt())
        rawBuffer.clear()
        val read = extractor.readSampleData(rawBuffer, 0)
        if (read.toLong() != size) unsupported("Incomplete Android APE PCM packet")
        rawBuffer.position(0)
        rawBuffer.limit(read)
        lastOutputEndFrame = first + frameCount(pcm, read)
        consume(pcm, rawBuffer, first)
        if (reachedClipEnd(lastOutputEndFrame, pcm.sampleRate, clipEndUs)) return false
        extractor.advance()
        return true
    }

    private fun readCodec(
        decoder: MediaCodec,
        clipEndUs: Long?,
        consume: (Format, ByteBuffer, Long) -> Unit,
    ): Boolean {
        var progressed = false
        if (!inputEnded) {
            val index = decoder.dequeueInputBuffer(0)
            if (index >= 0) {
                val timeUs = extractor.sampleTime
                if (timeUs < 0) {
                    inputEnded = true
                    decoder.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                } else {
                    val buffer = checkNotNull(decoder.getInputBuffer(index))
                    val size = extractor.sampleSize
                    if (size !in 1..buffer.capacity().toLong() ||
                        extractor.sampleFlags and (MediaExtractor.SAMPLE_FLAG_ENCRYPTED or MediaExtractor.SAMPLE_FLAG_PARTIAL_FRAME) != 0
                    ) unsupported("Unsupported Android APE compressed packet")
                    buffer.clear()
                    if (extractor.readSampleData(buffer, 0).toLong() != size) unsupported("Incomplete Android APE packet")
                    decoder.queueInputBuffer(index, 0, size.toInt(), timeUs, 0)
                    extractor.advance()
                }
                progressed = true
            }
        }
        when (val index = decoder.dequeueOutputBuffer(info, 10_000)) {
            MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                val updated = pcmFormat(decoder.outputFormat).buildUpon()
                    .setCustomData(decoderObservation)
                    .build()
                if (format != null && format != updated) unsupported("Changing Android APE PCM format")
                format = updated
                progressed = true
            }
            else -> if (index >= 0) {
                try {
                    val pcm = checkNotNull(format)
                    if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                        val bytes = checkNotNull(decoder.getOutputBuffer(index))
                        bytes.limit(info.offset + info.size)
                        bytes.position(info.offset)
                        if (info.presentationTimeUs < 0) unsupported("Invalid Android APE PCM timestamp")
                        val first = apeFrameAtTime(info.presentationTimeUs, pcm.sampleRate)
                        lastOutputEndFrame = first + frameCount(pcm, info.size)
                        consume(pcm, bytes, first)
                        if (reachedClipEnd(lastOutputEndFrame, pcm.sampleRate, clipEndUs)) return false
                    }
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                        checkEnd(lastOutputEndFrame, pcm.sampleRate, expectedEnd(clipEndUs))
                        return false
                    }
                    progressed = true
                } finally {
                    decoder.releaseOutputBuffer(index, false)
                }
            }
        }
        idlePolls = if (progressed) 0 else idlePolls + 1
        if (idlePolls >= 300) unsupported("Android APE decoder stopped producing output")
        return true
    }

    private fun expectedEnd(clipEndUs: Long?): Long =
        minOf(clipEndUs ?: durationUs, durationUs)

    private fun checkEnd(frame: Long, rate: Int, expectedUs: Long) {
        if (frame == 0L || apeFrameTimeUs(frame, rate) + END_TOLERANCE_US < expectedUs) {
            unsupported("Android APE playback ended before the requested position")
        }
    }

    override fun close() {
        // Also used after a failed configure/start. Keep cleanup failures from masking the error.
        runCatching { codec?.release() }
        runCatching { extractor.release() }
        runCatching { data.close() }
    }

    companion object {
        private const val MAX_RAW_PACKET_BYTES = 4L * 1024 * 1024
        private const val END_TOLERANCE_US = 2_000L // Some extractors round duration to milliseconds.

        fun open(dataSources: DataSource.Factory, uri: Uri, length: Long, seekUs: Long): PlatformApeReader {
            val data = LocalMediaDataSource(dataSources, uri, length)
            val extractor = MediaExtractor()
            var reader: PlatformApeReader? = null
            try {
                extractor.setDataSource(data)
                for (index in 0 until extractor.trackCount) {
                    val format = extractor.getTrackFormat(index)
                    val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
                    if (!isApeMime(mime) && mime != MimeTypes.AUDIO_RAW) continue
                    val duration = format.getLong(MediaFormat.KEY_DURATION, 0)
                    if (duration <= 0 || seekUs >= duration) unsupported("Invalid duration or seek position for local APE")
                    extractor.selectTrack(index)
                    reader = PlatformApeReader(data, extractor, format, mime, duration)
                    reader.start(seekUs)
                    return reader
                }
                unsupported("Android does not expose an APE audio track")
            } catch (e: Exception) {
                if (reader != null) {
                    reader.close()
                } else {
                    runCatching { extractor.release() }
                    runCatching { data.close() }
                }
                throw e
            }
        }

        private fun pcmFormat(format: MediaFormat): Format {
            val encoding = format.getInteger(MediaFormat.KEY_PCM_ENCODING, C.ENCODING_PCM_16BIT)
            val sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE, 0)
            val channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT, 0)
            if (!Util.isEncodingLinearPcm(encoding) || sampleRate !in 1..768_000 || channels !in 1..32) {
                unsupported("Unsupported Android APE PCM format")
            }
            return Util.getPcmFormat(encoding, channels, sampleRate).buildUpon()
                .setContainerMimeType(LOCAL_APE_MIME)
                .build()
        }

        private fun frameCount(format: Format, byteCount: Int): Int {
            val bytesPerFrame = Util.getPcmFrameSize(format.pcmEncoding, format.channelCount)
            if (byteCount % bytesPerFrame != 0) unsupported("Misaligned Android APE PCM packet")
            return byteCount / bytesPerFrame
        }

        private fun reachedClipEnd(frame: Long, rate: Int, clipEndUs: Long?): Boolean =
            clipEndUs != null && frame >= apeClipFrame(clipEndUs, rate)

        private fun unsupported(message: String): Nothing =
            throw ParserException.createForUnsupportedContainerFeature(message)
    }
}

/** Random reads reuse the app's existing local file/content data source and URI permissions. */
@UnstableApi
private class LocalMediaDataSource(
    private val factory: DataSource.Factory,
    private val uri: Uri,
    private val length: Long,
) : MediaDataSource() {
    private var source: DataSource? = null
    private var position = 0L
    private var closed = false

    override fun getSize(): Long = length

    @Synchronized
    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        if (closed) throw IOException("APE data source is closed")
        if (size == 0) return 0
        if (length >= 0 && position >= length) return -1
        if (source == null || this.position != position) {
            closeSource()
            val next = factory.createDataSource()
            try {
                next.open(DataSpec.Builder().setUri(uri).setPosition(position).build())
            } catch (e: Exception) {
                runCatching { next.close() }
                throw e
            }
            source = next
            this.position = position
        }
        val count = checkNotNull(source).read(buffer, offset, size)
        if (count > 0) this.position += count
        return count
    }

    @Synchronized
    override fun close() {
        closed = true
        closeSource()
    }

    private fun closeSource() {
        val active = source
        source = null
        active?.close()
    }
}
