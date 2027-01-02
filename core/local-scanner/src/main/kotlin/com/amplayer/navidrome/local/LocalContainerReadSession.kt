package com.amplayer.navidrome.local

import android.content.Context
import android.net.Uri
import com.amplayer.navidrome.core.lyrics.provider.EmbeddedAudioLyricsExtractor
import com.amplayer.navidrome.core.mediacontainer.FlacCuesheetReader
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.channels.SeekableByteChannel
import java.util.Locale
import kotlinx.coroutines.CancellationException

/**
 * Single-open container reader session that shares one [FileChannel] (or bounded stream prefix)
 * across HiFi, ISO, legacy ID3, WAV, embedded lyrics, copyright, and zero-allocation artwork
 * presence probes so each audio file is opened at most once for container parsing.
 */
internal sealed class LocalContainerReadSession {

    abstract fun readWavTags(tagEncoding: String): WavTagMetadata?
    abstract fun readLegacyTags(tagEncoding: String): LocalLegacyTags?
    abstract fun readHiFiTags(displayName: String, tagEncoding: String): LocalExtraAudioTags?
    abstract fun readIsoAudioTrack(): LocalIsoAudioTrackSummary?
    abstract fun readEmbeddedLyrics(): String?
    abstract fun readCopyright(tagEncoding: String): String?
    abstract fun probeEmbeddedArtworkPresence(ext: String): Boolean?

    class Seekable(
        private val channel: FileChannel,
        private val slice: LogicalFileSlice,
    ) : LocalContainerReadSession() {

        override fun readWavTags(tagEncoding: String): WavTagMetadata? =
            WavRiffTagReader.read(channel, slice.startOffset, slice.length, tagEncoding)

        override fun readLegacyTags(tagEncoding: String): LocalLegacyTags? =
            LocalLegacyTagReader.read(channel, tagEncoding, slice.startOffset, slice.length)

        override fun readHiFiTags(displayName: String, tagEncoding: String): LocalExtraAudioTags? =
            LocalHiFiTagReader.read(channel, slice.startOffset, slice.length, displayName, tagEncoding)

        override fun readIsoAudioTrack(): LocalIsoAudioTrackSummary? =
            LocalIsoAudioTrackReader.read(channel, slice.startOffset, slice.length)

        override fun readEmbeddedLyrics(): String? =
            EmbeddedAudioLyricsExtractor.read(
                BoundedSeekableByteChannel(channel, slice.startOffset, slice.length),
            )

        override fun readCopyright(tagEncoding: String): String? =
            LocalContainerCopyrightReader.read(channel, slice.startOffset, slice.length, tagEncoding)

        override fun probeEmbeddedArtworkPresence(ext: String): Boolean? {
            val saved = runCatching { channel.position() }.getOrNull()
            return try {
                val bounded = BoundedSeekableByteChannel(channel, slice.startOffset, slice.length)
                LocalContainerArtworkProbe.hasEmbeddedArtwork(bounded, ext)
            } finally {
                if (saved != null) runCatching { channel.position(saved) }
            }
        }
    }

    class Buffered(private val prefixBytes: ByteArray) : LocalContainerReadSession() {

        override fun readWavTags(tagEncoding: String): WavTagMetadata? =
            WavRiffTagReader.read(prefixBytes, tagEncoding)

        override fun readLegacyTags(tagEncoding: String): LocalLegacyTags? =
            LocalLegacyTagReader.read(prefixBytes.inputStream(), tagEncoding)

        override fun readHiFiTags(displayName: String, tagEncoding: String): LocalExtraAudioTags? =
            LocalHiFiTagReader.read(prefixBytes, displayName, tagEncoding)

        override fun readIsoAudioTrack(): LocalIsoAudioTrackSummary? = null

        override fun readEmbeddedLyrics(): String? =
            EmbeddedAudioLyricsExtractor.read(prefixBytes)

        override fun readCopyright(tagEncoding: String): String? =
            LocalContainerCopyrightReader.read(prefixBytes, tagEncoding)

        override fun probeEmbeddedArtworkPresence(ext: String): Boolean? =
            LocalContainerArtworkProbe.hasEmbeddedArtwork(prefixBytes, ext)
    }

    companion object {
        private const val MAX_BUFFERED_PREFIX_BYTES = 2 * 1024 * 1024

        fun <T> open(
            context: Context?,
            uri: Uri?,
            directFile: File?,
            onOpen: () -> Unit = {},
            block: (LocalContainerReadSession) -> T,
        ): T? {
            if (directFile != null) {
                return try {
                    onOpen()
                    FileInputStream(directFile).use { fis ->
                        val channel = fis.channel
                        val slice = LogicalFileSlice(0L, channel.size())
                        block(Seekable(channel, slice))
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Exception) {
                    null
                }
            }
            if (context == null || uri == null) return null
            if (uri.scheme == "content") {
                try {
                    onOpen()
                    val afd = context.contentResolver.openAssetFileDescriptor(uri, "r")
                    if (afd != null) {
                        afd.use { descriptor ->
                            descriptor.createInputStream().use { fis ->
                                val channel = fis.channel
                                val seekableSlice = runCatching {
                                    resolveLogicalFileSlice(
                                        startOffset = descriptor.startOffset,
                                        declaredLength = descriptor.declaredLength,
                                        physicalSize = channel.size(),
                                    )
                                }.getOrNull()
                                return if (seekableSlice != null) {
                                    block(Seekable(channel, seekableSlice))
                                } else {
                                    block(Buffered(fis.readBoundedPrefix(MAX_BUFFERED_PREFIX_BYTES)))
                                }
                            }
                        }
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Exception) {
                    // Fall through to openInputStream fallback.
                }
            }
            return try {
                onOpen()
                context.contentResolver.openInputStream(uri)?.use { stream ->
                    block(Buffered(stream.readBoundedPrefix(MAX_BUFFERED_PREFIX_BYTES)))
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                null
            }
        }

        private fun InputStream.readBoundedPrefix(maxBytes: Int): ByteArray {
            val out = ByteArrayOutputStream(minOf(maxBytes, 16 * 1024))
            val buf = ByteArray(8192)
            while (out.size() < maxBytes) {
                val n = read(buf, 0, minOf(buf.size, maxBytes - out.size()))
                if (n <= 0) break
                out.write(buf, 0, n)
            }
            return out.toByteArray()
        }
    }
}

/**
 * Zero-allocation embedded cover art presence probes for MP4 (`covr` atom) and OGG/OPUS
 * (`METADATA_BLOCK_PICTURE` Vorbis comment) without allocating or copying image payloads.
 */
internal object LocalContainerArtworkProbe {
    private const val MAX_MP4_BOXES = 512
    private const val MAX_OGG_SCAN_BYTES = 512 * 1024

    fun hasEmbeddedArtwork(channel: SeekableByteChannel, ext: String): Boolean? = runCatching {
        val header = ByteArray(12)
        channel.position(0L)
        if (!readFully(channel, header, 8)) return null
        val magic4 = ascii(header, 0, 4)
        when {
            ascii(header, 4, 4) == "ftyp" -> scanMp4ForCovr(channel, 0L, channel.size(), 0)
            magic4 == "OggS" -> {
                channel.position(0L)
                val maxRead = minOf(channel.size(), MAX_OGG_SCAN_BYTES.toLong()).toInt()
                val buf = ByteArray(maxRead)
                val actual = readUpTo(channel, buf)
                scanOggForArtworkComment(buf, actual)
            }
            else -> null
        }
    }.getOrNull()

    fun hasEmbeddedArtwork(bytes: ByteArray, ext: String): Boolean? {
        if (bytes.size < 8) return null
        val magic4 = ascii(bytes, 0, 4)
        return when {
            ascii(bytes, 4, 4) == "ftyp" -> scanMp4BytesForCovr(bytes, 0, bytes.size, 0)
            magic4 == "OggS" -> scanOggForArtworkComment(bytes, minOf(bytes.size, MAX_OGG_SCAN_BYTES))
            else -> null
        }
    }

    private fun scanMp4ForCovr(
        channel: SeekableByteChannel,
        startOffset: Long,
        endOffset: Long,
        depth: Int,
    ): Boolean {
        if (depth > 6 || startOffset >= endOffset) return false
        channel.position(startOffset)
        val hdr = ByteArray(8)
        val extSize = ByteArray(8)
        var boxes = 0
        while (boxes < MAX_MP4_BOXES && channel.position() + 8L <= endOffset) {
            boxes++
            val boxStart = channel.position()
            if (!readFully(channel, hdr, 8)) return false
            val rawSize = u32be(hdr, 0)
            val type = ascii(hdr, 4, 4)
            val headerLen: Long
            val boxSize: Long
            when (rawSize) {
                0L -> {
                    headerLen = 8L
                    boxSize = endOffset - boxStart
                }
                1L -> {
                    if (!readFully(channel, extSize, 8)) return false
                    headerLen = 16L
                    boxSize = i64be(extSize, 0)
                }
                else -> {
                    headerLen = 8L
                    boxSize = rawSize
                }
            }
            if (boxSize < headerLen) return false
            val boxEnd = (boxStart + boxSize).coerceAtMost(endOffset)
            val payloadStart = boxStart + headerLen
            val payloadSize = boxEnd - payloadStart

            when (type) {
                "covr" -> if (payloadSize > 16L) return true
                "moov", "udta", "ilst" -> {
                    if (scanMp4ForCovr(channel, payloadStart, boxEnd, depth + 1)) return true
                }
                "meta" -> {
                    val childStart = if (payloadSize >= 12L) {
                        val probe = ByteArray(8)
                        channel.position(payloadStart)
                        if (readFully(channel, probe, 8) && ascii(probe, 4, 4) in setOf("hdlr", "ilst", "keys")) {
                            payloadStart
                        } else {
                            payloadStart + 4L
                        }
                    } else {
                        payloadStart
                    }
                    if (scanMp4ForCovr(channel, childStart, boxEnd, depth + 1)) return true
                }
            }
            channel.position(boxEnd)
        }
        return false
    }

    private fun scanMp4BytesForCovr(
        bytes: ByteArray,
        startOffset: Int,
        endOffset: Int,
        depth: Int,
    ): Boolean {
        if (depth > 6 || startOffset >= endOffset) return false
        var pos = startOffset
        var boxes = 0
        while (boxes < MAX_MP4_BOXES && pos + 8 <= endOffset) {
            boxes++
            val rawSize = u32be(bytes, pos)
            val type = ascii(bytes, pos + 4, 4)
            val headerLen: Int
            val boxSize: Long
            when (rawSize) {
                0L -> {
                    headerLen = 8
                    boxSize = (endOffset - pos).toLong()
                }
                1L -> {
                    if (pos + 16 > endOffset) return false
                    headerLen = 16
                    boxSize = i64be(bytes, pos + 8)
                }
                else -> {
                    headerLen = 8
                    boxSize = rawSize
                }
            }
            if (boxSize < headerLen) return false
            val boxEnd = (pos.toLong() + boxSize).coerceAtMost(endOffset.toLong()).toInt()
            val payloadStart = pos + headerLen
            val payloadSize = boxEnd - payloadStart

            when (type) {
                "covr" -> if (payloadSize > 16) return true
                "moov", "udta", "ilst" -> {
                    if (scanMp4BytesForCovr(bytes, payloadStart, boxEnd, depth + 1)) return true
                }
                "meta" -> {
                    val childStart = if (payloadSize >= 12 &&
                        ascii(bytes, payloadStart + 4, 4) in setOf("hdlr", "ilst", "keys")
                    ) {
                        payloadStart
                    } else {
                        payloadStart + 4
                    }
                    if (scanMp4BytesForCovr(bytes, childStart, boxEnd, depth + 1)) return true
                }
            }
            pos = boxEnd
        }
        return false
    }

    private fun scanOggForArtworkComment(raw: ByteArray, size: Int): Boolean {
        val packets = ArrayList<ByteArray>(4)
        val currentPacket = ByteArrayOutputStream(2048)
        var pos = 0
        while (pos + 27 <= size) {
            if (ascii(raw, pos, 4) != "OggS") break
            val segCount = raw[pos + 26].toInt() and 0xFF
            val tableStart = pos + 27
            val bodyStart = tableStart + segCount
            if (bodyStart > size) break
            var bodyCursor = bodyStart
            for (s in 0 until segCount) {
                val segLen = raw[tableStart + s].toInt() and 0xFF
                if (bodyCursor + segLen > size) {
                    bodyCursor = size
                    break
                }
                if (segLen > 0) currentPacket.write(raw, bodyCursor, segLen)
                bodyCursor += segLen
                if (segLen < 255) {
                    packets.add(currentPacket.toByteArray())
                    currentPacket.reset()
                    if (packets.size >= 3) break
                }
            }
            pos = bodyCursor
            if (packets.size >= 3) break
        }
        for (pkt in packets) {
            val comments = when {
                pkt.size > 7 && pkt[0] == 3.toByte() && ascii(pkt, 1, 6) == "vorbis" ->
                    FlacCuesheetReader.parseVorbisComments(pkt, offset = 7)?.second
                pkt.size > 8 && ascii(pkt, 0, 8) == "OpusTags" ->
                    FlacCuesheetReader.parseVorbisComments(pkt, offset = 8)?.second
                else -> null
            } ?: continue
            return comments.keys.any { key ->
                val norm = key.uppercase(Locale.ROOT)
                norm == "METADATA_BLOCK_PICTURE" || norm == "COVERART"
            }
        }
        return false
    }

    private fun readFully(channel: SeekableByteChannel, dst: ByteArray, count: Int): Boolean {
        val bb = ByteBuffer.wrap(dst, 0, count)
        while (bb.hasRemaining()) {
            if (channel.read(bb) <= 0) return false
        }
        return true
    }

    private fun readUpTo(channel: SeekableByteChannel, dst: ByteArray): Int {
        val bb = ByteBuffer.wrap(dst)
        var total = 0
        while (bb.hasRemaining()) {
            val n = channel.read(bb)
            if (n <= 0) break
            total += n
        }
        return total
    }

    private fun ascii(buf: ByteArray, off: Int, len: Int): String =
        if (off < 0 || off + len > buf.size) "" else String(buf, off, len, Charsets.ISO_8859_1)

    private fun u32be(buf: ByteArray, off: Int): Long =
        ((buf[off].toLong() and 0xFF) shl 24) or
            ((buf[off + 1].toLong() and 0xFF) shl 16) or
            ((buf[off + 2].toLong() and 0xFF) shl 8) or
            (buf[off + 3].toLong() and 0xFF)

    private fun i64be(buf: ByteArray, off: Int): Long =
        (u32be(buf, off) shl 32) or u32be(buf, off + 4)
}
