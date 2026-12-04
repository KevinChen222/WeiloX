package com.amplayer.navidrome.core.playback.media.ape

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.ParserException
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.source.ClippingMediaSource
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaExtractor
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.SeekPoint
import androidx.media3.extractor.TrackOutput
import java.io.EOFException
import java.io.IOException

@UnstableApi
internal fun MediaItem.isLocalApeItem(): Boolean {
    val local = localConfiguration ?: return false
    return isLocalApe(local.uri.scheme, local.uri.path, local.mimeType)
}

@UnstableApi
internal fun createLocalApeSource(
    item: MediaItem,
    dataSources: DataSource.Factory,
    loadPolicy: LoadErrorHandlingPolicy,
): MediaSource {
    val clip = item.clippingConfiguration
    val factory = ProgressiveMediaExtractor.Factory {
        PlatformApeProgressiveExtractor(dataSources, clip.startPositionUs, clip.endPositionUs)
    }
    val source = ProgressiveMediaSource.Factory(dataSources, factory)
        .setLoadErrorHandlingPolicy(loadPolicy)
        .createMediaSource(item)
    return if (clip.startPositionUs == 0L && clip.endPositionUs == C.TIME_END_OF_SOURCE) {
        source
    } else {
        ClippingMediaSource.Builder(source).setClippingConfiguration(clip).build()
    }
}

/** Bridges one explicitly routed APE source to Media3's progressive sample queues. */
@UnstableApi
internal class PlatformApeProgressiveExtractor(
    private val dataSources: DataSource.Factory,
    private val clipStartUs: Long,
    clipEndUs: Long,
) : ProgressiveMediaExtractor {
    private lateinit var uri: Uri
    private lateinit var output: ExtractorOutput
    private var track: TrackOutput? = null
    private var trackFormat: Format? = null
    private val clipEndUs: Long? = clipEndUs.takeUnless { it == C.TIME_END_OF_SOURCE }
    private var headerVerified = false
    private var length = C.LENGTH_UNSET.toLong()
    private var reader: PlatformApeReader? = null
    private var seekUs = clipStartUs
    private var bytesPublished = 0L
    private var finished = false
    private val packet = ParsableByteArray()

    override fun init(
        dataReader: DataReader,
        uri: Uri,
        responseHeaders: Map<String, List<String>>,
        position: Long,
        length: Long,
        output: ExtractorOutput,
    ) {
        this.uri = uri
        this.output = output
        this.length = length
        if (!headerVerified) {
            val probe = DefaultExtractorInput(dataReader, position, length)
            if (!sniffApe(probe)) throw ParserException.createForMalformedContainer("Invalid local APE header", null)
            headerVerified = true
        }
    }

    override fun read(seekPosition: PositionHolder): Int {
        if (finished) return Extractor.RESULT_END_OF_INPUT
        try {
            val active = reader ?: PlatformApeReader.open(dataSources, uri, length, seekUs).also {
                reader = it
                if (track == null) {
                    track = output.track(0, C.TRACK_TYPE_AUDIO)
                    val durationUs = it.durationUs
                    output.seekMap(object : SeekMap {
                        override fun isSeekable(): Boolean = true
                        override fun getDurationUs(): Long = durationUs
                        // Android owns physical seeks. Media3 always reopens at byte zero.
                        override fun getSeekPoints(timeUs: Long) = SeekMap.SeekPoints(SeekPoint(timeUs, 0L))
                    })
                    output.endTracks()
                }
            }
            val continuation = active.readPcm(clipEndUs) { format, pcm, firstFrame ->
                val target = checkNotNull(track)
                if (trackFormat != format) {
                    target.format(format)
                    trackFormat = format
                }
                val bytesPerFrame = Util.getPcmFrameSize(format.pcmEncoding, format.channelCount)
                val window = apePcmWindow(
                    firstFrame, pcm.remaining() / bytesPerFrame, format.sampleRate, seekUs, clipEndUs,
                )
                val pcmStart = pcm.position()
                // Batch up to 20 ms, bounded by the raw input buffer size for wide channel layouts.
                val packetFrames = minOf((format.sampleRate / 50).coerceAtLeast(1), 8192 / bytesPerFrame)
                var offsetFrames = window.first
                while (offsetFrames < window.last + 1) {
                    val frames = minOf(packetFrames, window.last + 1 - offsetFrames)
                    val size = frames * bytesPerFrame
                    packet.reset(size)
                    pcm.position(pcmStart + offsetFrames * bytesPerFrame)
                    pcm.get(packet.data, 0, size)
                    target.sampleData(packet, size)
                    val timeUs = apeFrameTimeUs(firstFrame + offsetFrames, format.sampleRate)
                    target.sampleMetadata(timeUs, C.BUFFER_FLAG_KEY_FRAME, size, 0, null)
                    bytesPublished += size
                    offsetFrames += frames
                }
            }
            if (continuation) return Extractor.RESULT_CONTINUE
            finished = true
            closeReader()
            return Extractor.RESULT_END_OF_INPUT
        } catch (e: ParserException) {
            closeReader()
            throw e
        } catch (e: IOException) {
            closeReader()
            throw ParserException.createForMalformedContainer("Could not read local APE", e)
        } catch (e: RuntimeException) {
            closeReader()
            throw ParserException.createForMalformedContainer("Android APE extraction or decoding failed", e)
        }
    }

    // ProgressiveMediaPeriod uses this counter for loader backpressure. APE failures are fatal
    // parser errors, so it never reopens the original file at this decoded-byte counter.
    override fun getCurrentInputPosition(): Long = bytesPublished

    override fun seek(position: Long, timeUs: Long) {
        closeReader()
        seekUs = maxOf(clipStartUs, timeUs)
        bytesPublished = 0L
        finished = false
    }

    override fun disableSeekingOnMp3Streams() = Unit

    override fun release() = closeReader()

    private fun closeReader() {
        val active = reader
        reader = null
        active?.close()
    }
}

@UnstableApi
internal fun sniffApe(input: ExtractorInput): Boolean {
    val header = ByteArray(10)
    return try {
        input.peekFully(header, 0, 4)
        while (true) {
            if (header[0] == 0x4d.toByte() && header[1] == 0x41.toByte() &&
                header[2] == 0x43.toByte() && header[3] == 0x20.toByte()) return true
            if (header[0] != 0x49.toByte() || header[1] != 0x44.toByte() || header[2] != 0x33.toByte()) return false
            input.peekFully(header, 4, 6)
            var size = 0
            for (index in 6..9) {
                val byte = header[index].toInt()
                if (byte < 0) return false
                size = (size shl 7) or byte
            }
            val footer = if (header[3].toInt() == 4 && header[5].toInt() and 0x10 != 0) 10 else 0
            if (input.peekPosition - input.position + size + footer > 1024 * 1024) return false
            input.advancePeekPosition(size + footer)
            input.peekFully(header, 0, 4)
        }
        @Suppress("UNREACHABLE_CODE")
        false
    } catch (_: EOFException) {
        false
    } finally {
        input.resetPeekPosition()
    }
}
