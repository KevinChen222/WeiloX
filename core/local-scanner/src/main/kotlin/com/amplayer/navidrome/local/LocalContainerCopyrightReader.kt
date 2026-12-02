package com.amplayer.navidrome.local

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.SeekableByteChannel
import java.util.Locale

/**
 * Pure-Kotlin, bounds-checked, zero-external-dependency copyright tag extractor for local audio
 * containers that Android's `MediaMetadataRetriever` does not expose:
 * - **FLAC** (`fLaC` metadata block type 4 `VORBIS_COMMENT`: `COPYRIGHT`, `TCOP`, `CPRT`, etc.)
 * - **OGG / OPUS** (`OggS` pages -> `\x03vorbis` / `OpusTags` Vorbis Comments)
 * - **MP4 / M4A / ALAC** (ISO BMFF `moov -> udta -> meta -> ilst -> cprt / ©cpy / ----`,
 *   `moov -> meta -> ilst`, and ISO 14496-12 `moov -> udta -> cprt`)
 * - **AIFF / AIFC** (`FORM` -> `ID3 ` / `(c) ` chunks)
 * - **ID3v2** (`ID3` -> `TCOP`, `TCR`, `TXXX:COPYRIGHT`) and **WAV** (`id3 ` / `LIST/INFO ICOP`)
 *
 * Uses O(1) seeks past large audio payloads (`mdat`, `data`, `PICTURE`) on [SeekableByteChannel]
 * and strictly bounded reads on forward-only [InputStream]s.
 */
object LocalContainerCopyrightReader {

    private const val MAX_FLAC_BLOCKS = 256
    private const val MAX_VORBIS_COMMENT_BYTES = 2 * 1024 * 1024
    private const val MAX_MP4_BOXES = 512
    private const val MAX_TEXT_ATOM_BYTES = 64 * 1024
    private const val MAX_OGG_SCAN_BYTES = 2 * 1024 * 1024
    private const val MAX_AIFF_CHUNKS = 512
    private const val MAX_STREAM_SCAN_BYTES = 4L * 1024 * 1024

    fun read(file: File, tagEncoding: String = "AUTO"): String? = runCatching {
        if (!file.isFile || !file.canRead()) return null
        RandomAccessFile(file, "r").use { raf -> read(raf.channel, tagEncoding) }
    }.getOrNull()

    fun read(channel: SeekableByteChannel, tagEncoding: String = "AUTO"): String? = runCatching {
        read(channel, startOffset = 0L, length = channel.size(), tagEncoding = tagEncoding)
    }.getOrNull()

    fun read(
        channel: SeekableByteChannel,
        startOffset: Long,
        length: Long,
        tagEncoding: String = "AUTO",
    ): String? = runCatching {
        val slice = resolveLogicalFileSlice(startOffset, length, channel.size()) ?: return null
        val originalPos = channel.position()
        try {
            val bounded = BoundedSeekableByteChannel(channel, slice.startOffset, slice.length)
            readSource(ChannelSource(bounded), tagEncoding)
        } finally {
            runCatching { channel.position(originalPos) }
        }
    }.getOrNull()

    fun read(stream: InputStream, tagEncoding: String = "AUTO"): String? = runCatching {
        readSource(StreamSource(stream, MAX_STREAM_SCAN_BYTES), tagEncoding)
    }.getOrNull()

    fun read(bytes: ByteArray, tagEncoding: String = "AUTO"): String? = runCatching {
        readSource(ByteArraySource(bytes), tagEncoding)
    }.getOrNull()

    private fun readSource(source: ByteSource, tagEncoding: String): String? {
        val header = ByteArray(12)
        val n = source.peek(header)
        if (n < 4) return null

        val magic4 = ascii(header, 0, 4)
        return when {
            magic4 == "fLaC" -> readFlac(source, startOffset = 0L)
            magic4 == "OggS" -> readOgg(source)
            n >= 8 && ascii(header, 4, 4) == "ftyp" -> readMp4(source)
            magic4 == "FORM" && n >= 12 && (ascii(header, 8, 4) == "AIFF" || ascii(header, 8, 4) == "AIFC") ->
                readAiff(source, tagEncoding)
            (magic4 == "RIFF" || magic4 == "RF64") && n >= 12 && ascii(header, 8, 4) == "WAVE" ->
                readWavViaReader(source, tagEncoding)
            magic4.startsWith("ID3") -> readLeadingId3OrWrappedFlac(source, header, tagEncoding)
            else -> null
        }
    }

    // -------------------------------------------------------------------------
    // FLAC (Vorbis Comment metadata block type 4)
    // -------------------------------------------------------------------------

    private fun readFlac(source: ByteSource, startOffset: Long): String? {
        if (!source.seekOrSkipTo(startOffset + 4L)) return null
        val blockHeader = ByteArray(4)
        var blocks = 0
        while (blocks < MAX_FLAC_BLOCKS && source.readExact(blockHeader)) {
            blocks++
            val isLast = (blockHeader[0].toInt() and 0x80) != 0
            val blockType = blockHeader[0].toInt() and 0x7F
            val length = ((blockHeader[1].toInt() and 0xFF) shl 16) or
                ((blockHeader[2].toInt() and 0xFF) shl 8) or
                (blockHeader[3].toInt() and 0xFF)

            if (blockType == 4 && length in 8..MAX_VORBIS_COMMENT_BYTES) {
                val payload = ByteArray(length)
                if (!source.readExact(payload)) return null
                parseVorbisComments(payload)?.let { return it }
            } else if (!source.skipBytes(length.toLong())) {
                return null
            }
            if (isLast) break
        }
        return null
    }

    private fun readLeadingId3OrWrappedFlac(
        source: ByteSource,
        header: ByteArray,
        tagEncoding: String,
    ): String? {
        val id3TotalSize = if (header.size >= 10 && ascii(header, 0, 3) == "ID3") {
            10L + readSyncSafe32(header, 6).toLong()
        } else {
            0L
        }
        val id3Bytes = if (id3TotalSize in 10L..(2L * 1024L * 1024L)) {
            val buf = ByteArray(id3TotalSize.toInt())
            if (source.readExact(buf)) buf else null
        } else {
            null
        }
        val id3Copyright = id3Bytes?.let { bytes ->
            LocalLegacyTagReader.read(bytes.inputStream(), tagEncoding)?.copyright
        }

        // Some FLAC files carry a leading ID3v2 wrapper before `fLaC`; prefer Vorbis COMMENT if present.
        if (id3TotalSize > 10L && source.position == id3TotalSize) {
            val afterId3 = ByteArray(4)
            if (source.peek(afterId3) == 4 && ascii(afterId3, 0, 4) == "fLaC") {
                readFlac(source, startOffset = id3TotalSize)?.let { return it }
            }
        }
        return LocalAudioTagParser.sanitizeTagText(id3Copyright)
    }

    // -------------------------------------------------------------------------
    // OGG / OPUS (Vorbis Comment packet)
    // -------------------------------------------------------------------------

    private fun readOgg(source: ByteSource): String? {
        val raw = source.readUpTo(MAX_OGG_SCAN_BYTES)
        if (raw.size < 27) return null

        val packets = ArrayList<ByteArray>(4)
        val currentPacket = ByteArrayOutputStream(4096)
        var pos = 0
        while (pos + 27 <= raw.size) {
            if (raw[pos] != 'O'.code.toByte() ||
                raw[pos + 1] != 'g'.code.toByte() ||
                raw[pos + 2] != 'g'.code.toByte() ||
                raw[pos + 3] != 'S'.code.toByte()
            ) {
                break
            }
            val segCount = raw[pos + 26].toInt() and 0xFF
            val tableStart = pos + 27
            val bodyStart = tableStart + segCount
            if (bodyStart > raw.size) break

            var bodyCursor = bodyStart
            for (s in 0 until segCount) {
                val segLen = raw[tableStart + s].toInt() and 0xFF
                if (bodyCursor + segLen > raw.size) {
                    bodyCursor = raw.size
                    break
                }
                if (segLen > 0) {
                    currentPacket.write(raw, bodyCursor, segLen)
                }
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
            if (pkt.size > 7 && pkt[0] == 3.toByte() && ascii(pkt, 1, 6) == "vorbis") {
                parseVorbisComments(pkt, offset = 7)?.let { return it }
            } else if (pkt.size > 8 && ascii(pkt, 0, 8) == "OpusTags") {
                parseVorbisComments(pkt, offset = 8)?.let { return it }
            }
        }
        return null
    }

    private fun parseVorbisComments(data: ByteArray, offset: Int = 0): String? {
        var pos = offset
        if (pos + 4 > data.size) return null
        val vendorLen = readUInt32LE(data, pos)
        pos += 4
        if (vendorLen < 0 || pos + vendorLen + 4 > data.size) return null
        pos += vendorLen.toInt()

        val commentCount = readUInt32LE(data, pos)
        pos += 4
        if (commentCount <= 0 || commentCount > 10_000) return null

        val candidates = ArrayList<CopyrightCandidate>(2)
        for (i in 0 until commentCount.toInt()) {
            if (pos + 4 > data.size) break
            val len = readUInt32LE(data, pos)
            pos += 4
            if (len < 0 || pos + len > data.size) break
            val entry = String(data, pos, len.toInt(), Charsets.UTF_8)
            pos += len.toInt()
            val eq = entry.indexOf('=')
            if (eq <= 0) continue
            val key = entry.substring(0, eq).trim().uppercase(Locale.ROOT)
            val priority = copyrightKeyPriority(key)
            if (priority >= 0) {
                val value = LocalAudioTagParser.sanitizeTagText(entry.substring(eq + 1)) ?: continue
                candidates.add(CopyrightCandidate(text = value, priority = priority))
            }
        }
        return candidates.minByOrNull { it.priority }?.text
    }

    private fun copyrightKeyPriority(upperKey: String): Int =
        when (upperKey.replace(" ", "").replace("_", "").replace("-", "")) {
            "COPYRIGHT" -> 0
            "COPYRIGHTMESSAGE", "TCOP", "CPRT" -> 1
            "PLINE", "PHONOGRAPHICCOPYRIGHT" -> 2
            else -> -1
        }

    // -------------------------------------------------------------------------
    // MP4 / M4A / ALAC (`ilst/cprt`, `ilst/©cpy`, `udta/cprt`, `----/COPYRIGHT`)
    // -------------------------------------------------------------------------

    private fun readMp4(source: ByteSource): String? {
        val candidates = ArrayList<CopyrightCandidate>(2)
        scanMp4Boxes(
            source = source,
            startOffset = 0L,
            endOffset = source.size ?: MAX_STREAM_SCAN_BYTES,
            depth = 0,
            parentType = "",
            out = candidates,
        )
        return candidates.minByOrNull { it.priority }?.text
    }

    private fun scanMp4Boxes(
        source: ByteSource,
        startOffset: Long,
        endOffset: Long,
        depth: Int,
        parentType: String,
        out: MutableList<CopyrightCandidate>,
    ) {
        if (depth > 6 || !source.seekOrSkipTo(startOffset)) return
        val hdr = ByteArray(8)
        val extSize = ByteArray(8)
        var boxCount = 0

        while (boxCount < MAX_MP4_BOXES && source.position + 8 <= endOffset) {
            boxCount++
            val boxStart = source.position
            if (!source.readExact(hdr)) return
            val rawSize = readUInt32BE(hdr, 0)
            val type = ascii(hdr, 4, 4)

            val headerLen: Long
            val boxSize: Long
            when (rawSize) {
                0L -> {
                    headerLen = 8L
                    boxSize = endOffset - boxStart
                }
                1L -> {
                    if (!source.readExact(extSize)) return
                    headerLen = 16L
                    boxSize = readInt64BE(extSize, 0)
                }
                else -> {
                    headerLen = 8L
                    boxSize = rawSize
                }
            }
            if (boxSize < headerLen) return
            val boxEnd = (boxStart + boxSize).coerceAtMost(endOffset)
            val payloadStart = boxStart + headerLen
            val payloadSize = boxEnd - payloadStart

            when {
                type == "moov" || type == "udta" || type == "ilst" -> {
                    scanMp4Boxes(source, payloadStart, boxEnd, depth + 1, type, out)
                }
                type == "meta" -> {
                    val childStart = if (payloadSize >= 12) {
                        val probe = ByteArray(8)
                        if (source.peek(probe) == 8 && isKnownMp4MetaChild(ascii(probe, 4, 4))) {
                            payloadStart
                        } else {
                            payloadStart + 4L
                        }
                    } else {
                        payloadStart
                    }
                    scanMp4Boxes(source, childStart, boxEnd, depth + 1, "meta", out)
                }
                (hdr[4].toInt() and 0xFF) == 0xA9 && ascii(hdr, 5, 3) == "cpy" -> {
                    if (payloadSize in 8L..MAX_TEXT_ATOM_BYTES) {
                        val buf = ByteArray(payloadSize.toInt())
                        if (source.readExact(buf)) {
                            extractMp4DataAtomText(buf)?.let { text ->
                                out.add(CopyrightCandidate(text = text, priority = 0))
                            }
                        }
                    }
                }
                type == "cprt" -> {
                    if (payloadSize in 7L..MAX_TEXT_ATOM_BYTES) {
                        val buf = ByteArray(payloadSize.toInt())
                        if (source.readExact(buf)) {
                            if (parentType == "ilst") {
                                extractMp4DataAtomText(buf)?.let { text ->
                                    out.add(CopyrightCandidate(text = text, priority = 0))
                                }
                            } else {
                                (extractMp4DataAtomText(buf) ?: extractIsoUdtaCprtText(buf))?.let { text ->
                                    out.add(CopyrightCandidate(text = text, priority = 1))
                                }
                            }
                        }
                    }
                }
                type == "----" -> {
                    if (payloadSize in 16L..MAX_TEXT_ATOM_BYTES) {
                        val buf = ByteArray(payloadSize.toInt())
                        if (source.readExact(buf)) {
                            extractMp4FreeformCopyright(buf)?.let(out::add)
                        }
                    }
                }
            }

            if (source.position != boxEnd) {
                if (!source.seekOrSkipTo(boxEnd)) return
            }
        }
    }

    private fun isKnownMp4MetaChild(type: String): Boolean =
        type == "hdlr" || type == "ilst" || type == "keys"

    private fun extractMp4DataAtomText(payload: ByteArray): String? {
        var pos = 0
        while (pos + 8 <= payload.size) {
            val size = readUInt32BE(payload, pos).toInt()
            if (size < 8 || pos + size > payload.size) break
            val type = ascii(payload, pos + 4, 4)
            if (type == "data" && size > 16) {
                val typeIndicator = readUInt32BE(payload, pos + 8).toInt()
                val charset = when (typeIndicator) {
                    2 -> Charsets.UTF_16BE
                    else -> Charsets.UTF_8
                }
                val text = String(payload, pos + 16, size - 16, charset)
                return LocalAudioTagParser.sanitizeTagText(text)
            }
            pos += size
        }
        return null
    }

    /**
     * Parses an ISO/IEC 14496-12 `moov -> udta -> cprt` FullBox:
     * 4 bytes version/flags + 2 bytes packed ISO-639-2 language + NUL-terminated UTF-8 or UTF-16
     * (with BOM) notice string.
     */
    private fun extractIsoUdtaCprtText(payload: ByteArray): String? {
        if (payload.size <= 6 || payload[0] != 0.toByte()) return null
        val textOffset = 6
        val textLen = payload.size - textOffset
        val decoded = if (textLen >= 2) {
            val b0 = payload[textOffset].toInt() and 0xFF
            val b1 = payload[textOffset + 1].toInt() and 0xFF
            when {
                b0 == 0xFE && b1 == 0xFF -> String(payload, textOffset + 2, textLen - 2, Charsets.UTF_16BE)
                b0 == 0xFF && b1 == 0xFE -> String(payload, textOffset + 2, textLen - 2, Charsets.UTF_16LE)
                else -> String(payload, textOffset, textLen, Charsets.UTF_8)
            }
        } else {
            String(payload, textOffset, textLen, Charsets.UTF_8)
        }
        return LocalAudioTagParser.sanitizeTagText(decoded)
    }

    private fun extractMp4FreeformCopyright(payload: ByteArray): CopyrightCandidate? {
        var name: String? = null
        var value: String? = null
        var pos = 0
        while (pos + 8 <= payload.size) {
            val size = readUInt32BE(payload, pos).toInt()
            if (size < 8 || pos + size > payload.size) break
            val type = ascii(payload, pos + 4, 4)
            when (type) {
                "name" -> if (size > 12) {
                    name = String(payload, pos + 12, size - 12, Charsets.UTF_8).trim().uppercase(Locale.ROOT)
                }
                "data" -> if (size > 16) {
                    val typeIndicator = readUInt32BE(payload, pos + 8).toInt()
                    val charset = if (typeIndicator == 2) Charsets.UTF_16BE else Charsets.UTF_8
                    value = LocalAudioTagParser.sanitizeTagText(String(payload, pos + 16, size - 16, charset))
                }
            }
            pos += size
        }
        val key = name ?: return null
        val text = value ?: return null
        val prio = copyrightKeyPriority(key)
        return if (prio >= 0) CopyrightCandidate(text = text, priority = 2 + prio) else null
    }

    // -------------------------------------------------------------------------
    // AIFF / AIFC (`FORM` -> `ID3 ` / `(c) `)
    // -------------------------------------------------------------------------

    private fun readAiff(source: ByteSource, tagEncoding: String): String? {
        if (!source.seekOrSkipTo(12L)) return null
        val chunkHdr = ByteArray(8)
        var id3Copyright: String? = null
        var iffCopyright: String? = null
        var chunks = 0
        while (chunks < MAX_AIFF_CHUNKS && source.readExact(chunkHdr)) {
            chunks++
            val chunkId = ascii(chunkHdr, 0, 4)
            val chunkSize = readUInt32BE(chunkHdr, 4)
            val chunkStart = source.position
            val pad = chunkSize and 1L

            when {
                chunkId.equals("ID3 ", ignoreCase = true) && chunkSize in 10L..(2L * 1024L * 1024L) -> {
                    val buf = ByteArray(chunkSize.toInt())
                    if (source.readExact(buf)) {
                        id3Copyright = LocalLegacyTagReader.read(buf.inputStream(), tagEncoding)?.copyright
                    }
                }
                chunkId == "(c) " && chunkSize in 1L..MAX_TEXT_ATOM_BYTES -> {
                    val buf = ByteArray(chunkSize.toInt())
                    if (source.readExact(buf)) {
                        iffCopyright = LocalAudioTagParser.sanitizeTagText(
                            LocalTextDecoder.decoding(tagEncoding).decode(buf),
                        )
                    }
                }
            }

            if (id3Copyright != null) return LocalAudioTagParser.sanitizeTagText(id3Copyright)
            val nextPos = chunkStart + chunkSize + pad
            if (!source.seekOrSkipTo(nextPos)) break
        }
        return LocalAudioTagParser.sanitizeTagText(id3Copyright ?: iffCopyright)
    }

    private fun readWavViaReader(source: ByteSource, tagEncoding: String): String? {
        val wavTags = when (source) {
            is ChannelSource -> {
                source.seekOrSkipTo(0L)
                WavRiffTagReader.read(source.channel, tagEncoding)
            }
            is ByteArraySource -> WavRiffTagReader.read(source.rawBytes, tagEncoding)
            else -> WavRiffTagReader.read(source.readUpTo(MAX_OGG_SCAN_BYTES), tagEncoding)
        }
        return LocalAudioTagParser.sanitizeTagText(wavTags?.copyright)
    }

    // -------------------------------------------------------------------------
    // Helpers & ByteSource implementations
    // -------------------------------------------------------------------------

    private data class CopyrightCandidate(
        val text: String,
        val priority: Int,
    )

    private fun ascii(bytes: ByteArray, offset: Int, len: Int): String =
        String(bytes, offset, len, Charsets.US_ASCII)

    private fun readUInt32LE(b: ByteArray, o: Int): Long =
        (b[o].toLong() and 0xFFL) or
            ((b[o + 1].toLong() and 0xFFL) shl 8) or
            ((b[o + 2].toLong() and 0xFFL) shl 16) or
            ((b[o + 3].toLong() and 0xFFL) shl 24)

    private fun readUInt32BE(b: ByteArray, o: Int): Long =
        ((b[o].toLong() and 0xFFL) shl 24) or
            ((b[o + 1].toLong() and 0xFFL) shl 16) or
            ((b[o + 2].toLong() and 0xFFL) shl 8) or
            (b[o + 3].toLong() and 0xFFL)

    private fun readInt64BE(b: ByteArray, o: Int): Long =
        (readUInt32BE(b, o) shl 32) or readUInt32BE(b, o + 4)

    private fun readSyncSafe32(b: ByteArray, o: Int): Int =
        ((b[o].toInt() and 0x7F) shl 21) or
            ((b[o + 1].toInt() and 0x7F) shl 14) or
            ((b[o + 2].toInt() and 0x7F) shl 7) or
            (b[o + 3].toInt() and 0x7F)

    private interface ByteSource {
        val position: Long
        val size: Long?
        fun peek(dest: ByteArray): Int
        fun readExact(dest: ByteArray): Boolean
        fun skipBytes(count: Long): Boolean
        fun seekOrSkipTo(target: Long): Boolean
        fun readUpTo(maxBytes: Int): ByteArray
    }

    private class ChannelSource(val channel: SeekableByteChannel) : ByteSource {
        override val position: Long get() = channel.position()
        override val size: Long get() = channel.size()

        override fun peek(dest: ByteArray): Int {
            val saved = channel.position()
            val buf = ByteBuffer.wrap(dest)
            var total = 0
            while (buf.hasRemaining()) {
                val r = channel.read(buf)
                if (r <= 0) break
                total += r
            }
            channel.position(saved)
            return total
        }

        override fun readExact(dest: ByteArray): Boolean {
            val buf = ByteBuffer.wrap(dest)
            while (buf.hasRemaining()) {
                val r = channel.read(buf)
                if (r <= 0) return false
            }
            return true
        }

        override fun skipBytes(count: Long): Boolean {
            if (count < 0L) return false
            val target = channel.position() + count
            if (target > channel.size()) return false
            channel.position(target)
            return true
        }

        override fun seekOrSkipTo(target: Long): Boolean {
            if (target < 0L || target > channel.size()) return false
            channel.position(target)
            return true
        }

        override fun readUpTo(maxBytes: Int): ByteArray {
            val toRead = minOf(maxBytes.toLong(), (channel.size() - channel.position()).coerceAtLeast(0L)).toInt()
            val out = ByteArray(toRead)
            val buf = ByteBuffer.wrap(out)
            var total = 0
            while (buf.hasRemaining()) {
                val r = channel.read(buf)
                if (r <= 0) break
                total += r
            }
            return if (total == toRead) out else out.copyOf(total)
        }
    }

    private class ByteArraySource(val rawBytes: ByteArray) : ByteSource {
        private var pos = 0
        override val position: Long get() = pos.toLong()
        override val size: Long get() = rawBytes.size.toLong()

        override fun peek(dest: ByteArray): Int {
            val avail = (rawBytes.size - pos).coerceAtLeast(0)
            val n = minOf(dest.size, avail)
            rawBytes.copyInto(dest, 0, pos, pos + n)
            return n
        }

        override fun readExact(dest: ByteArray): Boolean {
            if (pos + dest.size > rawBytes.size) return false
            rawBytes.copyInto(dest, 0, pos, pos + dest.size)
            pos += dest.size
            return true
        }

        override fun skipBytes(count: Long): Boolean {
            if (count < 0L || pos + count > rawBytes.size) return false
            pos += count.toInt()
            return true
        }

        override fun seekOrSkipTo(target: Long): Boolean {
            if (target < 0L || target > rawBytes.size) return false
            pos = target.toInt()
            return true
        }

        override fun readUpTo(maxBytes: Int): ByteArray {
            val toRead = minOf(maxBytes, (rawBytes.size - pos).coerceAtLeast(0))
            val out = rawBytes.copyOfRange(pos, pos + toRead)
            pos += toRead
            return out
        }
    }

    private class StreamSource(
        private val input: InputStream,
        private val maxBytes: Long,
    ) : ByteSource {
        private val buffered = ByteArrayOutputStream(8192)
        private var data: ByteArray = ByteArray(0)
        private var eof = false
        private var pos = 0

        override val position: Long get() = pos.toLong()
        override val size: Long? get() = if (eof) data.size.toLong() else null

        private fun ensureBuffered(targetSize: Int): Boolean {
            if (targetSize <= data.size) return true
            if (eof || targetSize.toLong() > maxBytes) return false
            val needed = minOf(targetSize.toLong(), maxBytes).toInt()
            val chunk = ByteArray(8192)
            while (buffered.size() < needed) {
                val maxRead = minOf(chunk.size.toLong(), maxBytes - buffered.size().toLong()).toInt()
                if (maxRead <= 0) {
                    eof = true
                    break
                }
                val r = input.read(chunk, 0, maxRead)
                if (r <= 0) {
                    eof = true
                    break
                }
                buffered.write(chunk, 0, r)
            }
            data = buffered.toByteArray()
            return data.size >= targetSize
        }

        override fun peek(dest: ByteArray): Int {
            ensureBuffered(pos + dest.size)
            val avail = (data.size - pos).coerceAtLeast(0)
            val n = minOf(dest.size, avail)
            data.copyInto(dest, 0, pos, pos + n)
            return n
        }

        override fun readExact(dest: ByteArray): Boolean {
            if (!ensureBuffered(pos + dest.size)) return false
            data.copyInto(dest, 0, pos, pos + dest.size)
            pos += dest.size
            return true
        }

        override fun skipBytes(count: Long): Boolean {
            if (count < 0L) return false
            val target = pos.toLong() + count
            if (target > maxBytes) return false
            if (!ensureBuffered(target.toInt())) return false
            pos = target.toInt()
            return true
        }

        override fun seekOrSkipTo(target: Long): Boolean {
            if (target < 0L || target > maxBytes) return false
            if (target > data.size && !ensureBuffered(target.toInt())) return false
            pos = target.toInt()
            return true
        }

        override fun readUpTo(maxBytes: Int): ByteArray {
            val limit = minOf(maxBytes.toLong(), (this.maxBytes - pos.toLong()).coerceAtLeast(0L)).toInt()
            ensureBuffered(pos + limit)
            val avail = minOf(limit, (data.size - pos).coerceAtLeast(0))
            val out = data.copyOfRange(pos, pos + avail)
            pos += avail
            return out
        }
    }
}
