package com.amplayer.navidrome.core.lyrics.provider

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.SeekableByteChannel
import java.nio.charset.Charset
import java.util.Locale

/**
 * Pure-Kotlin, bounds-checked, zero-external-dependency embedded lyrics extractor for local and
 * offline-downloaded audio containers:
 * - **FLAC** (`fLaC` metadata blocks -> `VORBIS_COMMENT`: `SYNCEDLYRICS`, `SYLT`, `LYRICS`, `LYRICS:*`, `UNSYNCEDLYRICS`, `USLT`)
 * - **OGG / OPUS** (`OggS` pages -> `\x03vorbis` / `OpusTags` Vorbis Comments)
 * - **MP4 / M4A / ALAC** (ISO BMFF `moov -> udta -> meta -> ilst -> ©lyr` and freeform `----` `LYRICS` atoms)
 * - **MP3 / ID3v2** (`ID3` header -> `SYLT`, `USLT`, `TXXX` lyrics frames)
 * - **WAV** (`RIFF` / `RF64` `WAVE` -> `id3 ` / `ID3 ` chunk)
 * - **DSD** (Sony DSF `DSD ` -> trailing `ID3v2` via `metadata_ptr`; Philips DFF `FRM8`/`DSD ` -> `ID3 ` chunk)
 *
 * Uses O(1) seeks past large audio payload / cover-art blocks on [SeekableByteChannel] and strictly
 * bounded reads on forward-only [InputStream]s.
 */
object EmbeddedAudioLyricsExtractor {

    private const val MAX_FLAC_BLOCKS = 256
    private const val MAX_VORBIS_COMMENT_BYTES = 2 * 1024 * 1024
    private const val MAX_MP4_BOXES = 512
    private const val MAX_LYRICS_ATOM_BYTES = 512 * 1024
    private const val MAX_ID3_FRAMES = 512
    private const val MAX_ID3_LYRICS_BYTES = 512 * 1024
    private const val MAX_OGG_SCAN_BYTES = 2 * 1024 * 1024
    private const val MAX_RIFF_CHUNKS = 2_048
    private const val MAX_DFF_CHUNKS = 256
    private const val MAX_STREAM_SCAN_BYTES = 4L * 1024 * 1024

    private val SYNCED_LINE_REGEX = Regex("""\[(?:\d{1,2}:)?\d{1,3}:\d{1,2}(?:[.:,]\d{1,4})?]""")

    fun read(file: File): String? = runCatching {
        if (!file.isFile || !file.canRead()) return null
        RandomAccessFile(file, "r").use { raf -> read(raf.channel) }
    }.getOrNull()

    fun read(channel: SeekableByteChannel): String? = runCatching {
        val originalPos = channel.position()
        try {
            channel.position(0L)
            readSource(ChannelSource(channel))
        } finally {
            runCatching { channel.position(originalPos) }
        }
    }.getOrNull()

    fun read(stream: InputStream): String? = runCatching {
        readSource(StreamSource(stream, MAX_STREAM_SCAN_BYTES))
    }.getOrNull()

    fun read(bytes: ByteArray): String? = runCatching {
        readSource(ByteArraySource(bytes))
    }.getOrNull()

    private fun readSource(source: ByteSource): String? {
        val header = ByteArray(16)
        val n = source.peek(header)
        if (n < 4) return null

        val magic4 = ascii(header, 0, 4)
        return when {
            magic4 == "fLaC" -> readFlac(source, startOffset = 0L)
            magic4 == "OggS" -> readOgg(source)
            (magic4 == "RIFF" || magic4 == "RF64") && n >= 12 && ascii(header, 8, 4) == "WAVE" -> readWav(source)
            magic4 == "DSD " -> readDsf(source)
            magic4 == "FRM8" && n >= 16 && ascii(header, 12, 4) == "DSD " -> readDff(source)
            n >= 8 && ascii(header, 4, 4) == "ftyp" -> readMp4(source)
            magic4.startsWith("ID3") -> {
                val id3Size = readId3HeaderTotalSize(header)
                val id3Lyrics = readId3At(source, 0L)
                if (!id3Lyrics.isNullOrBlank()) return id3Lyrics
                // Some FLAC files carry a leading ID3v2 wrapper before `fLaC`.
                if (id3Size > 10L && source.seekOrSkipTo(id3Size)) {
                    val afterId3 = ByteArray(4)
                    if (source.peek(afterId3) == 4 && ascii(afterId3, 0, 4) == "fLaC") {
                        return readFlac(source, startOffset = id3Size)
                    }
                }
                null
            }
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

        val candidates = ArrayList<LyricsCandidate>()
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
            val value = cleanLyrics(entry.substring(eq + 1)) ?: continue
            val keyPriority = vorbisLyricsKeyPriority(key)
            if (keyPriority >= 0) {
                candidates.add(LyricsCandidate(text = value, priority = keyPriority))
            }
        }
        return selectBestCandidate(candidates)
    }

    private fun vorbisLyricsKeyPriority(upperKey: String): Int = when {
        upperKey == "SYNCEDLYRICS" || upperKey == "SYNCED_LYRICS" || upperKey == "LYRICS_SYNCED" || upperKey == "SYLT" -> 0
        upperKey == "LYRICS" -> 1
        upperKey.startsWith("LYRICS:") || upperKey.startsWith("LYRICS-") || upperKey.startsWith("LYRICS_") -> 2
        upperKey == "UNSYNCEDLYRICS" || upperKey == "UNSYNCED LYRICS" || upperKey == "UNSYNCED_LYRICS" || upperKey == "USLT" -> 3
        else -> -1
    }

    // -------------------------------------------------------------------------
    // MP4 / M4A / ALAC (ISO BMFF `moov -> udta -> meta -> ilst -> ©lyr` & `----`)
    // -------------------------------------------------------------------------

    private fun readMp4(source: ByteSource): String? {
        val candidates = ArrayList<LyricsCandidate>()
        scanMp4Boxes(
            source = source,
            startOffset = 0L,
            endOffset = source.size ?: MAX_STREAM_SCAN_BYTES,
            depth = 0,
            out = candidates,
        )
        return selectBestCandidate(candidates)
    }

    private fun scanMp4Boxes(
        source: ByteSource,
        startOffset: Long,
        endOffset: Long,
        depth: Int,
        out: MutableList<LyricsCandidate>,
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
                    scanMp4Boxes(source, payloadStart, boxEnd, depth + 1, out)
                }
                type == "meta" -> {
                    // FullBox `meta` starts with 4-byte version/flags; some legacy taggers omit it.
                    val childStart = if (payloadSize >= 12) {
                        val probe = ByteArray(8)
                        if (source.peek(probe) == 8 && isKnownMp4Child(ascii(probe, 4, 4))) {
                            payloadStart
                        } else {
                            payloadStart + 4L
                        }
                    } else {
                        payloadStart
                    }
                    scanMp4Boxes(source, childStart, boxEnd, depth + 1, out)
                }
                (hdr[4].toInt() and 0xFF) == 0xA9 && ascii(hdr, 5, 3) == "lyr" -> {
                    if (payloadSize in 8L..MAX_LYRICS_ATOM_BYTES) {
                        val buf = ByteArray(payloadSize.toInt())
                        if (source.readExact(buf)) {
                            extractMp4DataAtomText(buf)?.let { text ->
                                out.add(LyricsCandidate(text = text, priority = 1))
                            }
                        }
                    }
                }
                type == "----" -> {
                    if (payloadSize in 16L..MAX_LYRICS_ATOM_BYTES) {
                        val buf = ByteArray(payloadSize.toInt())
                        if (source.readExact(buf)) {
                            extractMp4FreeformLyrics(buf)?.let(out::add)
                        }
                    }
                }
            }

            if (source.position != boxEnd) {
                if (!source.seekOrSkipTo(boxEnd)) return
            }
        }
    }

    private fun isKnownMp4Child(type: String): Boolean =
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
                return cleanLyrics(text)
            }
            pos += size
        }
        return null
    }

    private fun extractMp4FreeformLyrics(payload: ByteArray): LyricsCandidate? {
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
                    value = cleanLyrics(String(payload, pos + 16, size - 16, Charsets.UTF_8))
                }
            }
            pos += size
        }
        val key = name ?: return null
        val text = value ?: return null
        val prio = vorbisLyricsKeyPriority(key)
        return if (prio >= 0) LyricsCandidate(text = text, priority = prio) else null
    }

    // -------------------------------------------------------------------------
    // WAV (`RIFF` / `RF64` `WAVE` -> `id3 ` / `ID3 `)
    // -------------------------------------------------------------------------

    private fun readWav(source: ByteSource): String? {
        val header = ByteArray(12)
        if (!source.seekOrSkipTo(0L) || !source.readExact(header)) return null
        val containerId = ascii(header, 0, 4)
        var rf64DataSize: Long? = null
        val chunkHdr = ByteArray(8)
        var count = 0
        while (count < MAX_RIFF_CHUNKS && source.readExact(chunkHdr)) {
            count++
            val chunkId = ascii(chunkHdr, 0, 4)
            val rawSize = readUInt32LE(chunkHdr, 4)
            val effectiveSize = if (containerId == "RF64" && chunkId == "data" && rawSize == 0xFFFF_FFFFL && rf64DataSize != null) {
                rf64DataSize
            } else {
                rawSize
            }
            if (effectiveSize < 0L) break
            val chunkStart = source.position
            if (effectiveSize > Long.MAX_VALUE - chunkStart) break
            val chunkEnd = minOf(chunkStart + effectiveSize, source.size ?: Long.MAX_VALUE)
            val pad = effectiveSize and 1L
            when {
                chunkId == "ds64" && containerId == "RF64" && effectiveSize >= 24L -> {
                    val buf = ByteArray(24)
                    if (!source.readExact(buf)) return null
                    rf64DataSize = readInt64LE(buf, 8).takeIf { it >= 0L }
                }
                chunkId.equals("id3 ", ignoreCase = true) -> {
                    if (effectiveSize >= 10L) {
                        readId3At(source, chunkStart, maxEndOffset = chunkEnd)?.let { return it }
                    }
                }
            }
            if (pad > Long.MAX_VALUE - (chunkStart + effectiveSize)) break
            val nextChunk = chunkStart + effectiveSize + pad
            if (!source.seekOrSkipTo(nextChunk)) break
        }
        return null
    }

    // -------------------------------------------------------------------------
    // DSD (Sony DSF trailing ID3v2 & Philips DSDIFF `ID3 ` chunk)
    // -------------------------------------------------------------------------

    private fun readDsf(source: ByteSource): String? {
        val dsdHdr = ByteArray(28)
        if (!source.seekOrSkipTo(0L) || !source.readExact(dsdHdr)) return null
        if (ascii(dsdHdr, 0, 4) != "DSD ") return null
        val chunkSize = readInt64LE(dsdHdr, 4)
        if (chunkSize < 28L || chunkSize > 1024L) return null
        val totalFileSize = readInt64LE(dsdHdr, 12)
        val id3Pointer = readInt64LE(dsdHdr, 20)
        val containerEnd = source.size ?: totalFileSize.takeIf { it > 0L }
        if (id3Pointer <= 80L || (containerEnd != null && id3Pointer >= containerEnd)) return null
        return readId3At(source, id3Pointer, maxEndOffset = containerEnd)
    }

    private fun readDff(source: ByteSource): String? {
        val frm8Hdr = ByteArray(16)
        if (!source.seekOrSkipTo(0L) || !source.readExact(frm8Hdr)) return null
        if (ascii(frm8Hdr, 0, 4) != "FRM8" || ascii(frm8Hdr, 12, 4) != "DSD ") return null
        val formDataSize = readInt64BE(frm8Hdr, 4)
        if (formDataSize < 4L || formDataSize > Long.MAX_VALUE - 12L) return null
        val formEnd = minOf(source.size ?: Long.MAX_VALUE, 12L + formDataSize)

        val chunkHdr = ByteArray(12)
        var chunks = 0
        while (chunks < MAX_DFF_CHUNKS && source.position + 12L <= formEnd && source.readExact(chunkHdr)) {
            chunks++
            val chunkId = ascii(chunkHdr, 0, 4)
            val dataSize = readInt64BE(chunkHdr, 4)
            if (dataSize < 0L) break
            val payloadStart = source.position
            if (dataSize > formEnd - payloadStart) break
            val pad = dataSize and 1L

            if (chunkId == "ID3 " && dataSize >= 10L) {
                readId3At(source, payloadStart, maxEndOffset = payloadStart + dataSize)?.let { return it }
            }
            if (pad > formEnd - (payloadStart + dataSize)) break
            val nextChunk = payloadStart + dataSize + pad
            if (nextChunk <= payloadStart || nextChunk > formEnd) break
            if (!source.seekOrSkipTo(nextChunk)) break
        }
        return null
    }

    // -------------------------------------------------------------------------
    // ID3v2 (`SYLT`, `USLT`, `TXXX:LYRICS`)
    // -------------------------------------------------------------------------

    private fun readId3HeaderTotalSize(header: ByteArray): Long {
        if (header.size < 10 || ascii(header, 0, 3) != "ID3") return 0L
        return 10L + readSyncSafe32(header, 6).toLong()
    }

    private fun readId3At(
        source: ByteSource,
        offset: Long,
        maxEndOffset: Long? = null,
    ): String? {
        val limitEnd = minOf(maxEndOffset ?: Long.MAX_VALUE, source.size ?: Long.MAX_VALUE)
        if (offset < 0L || limitEnd - offset < 10L) return null
        if (!source.seekOrSkipTo(offset)) return null
        val hdr = ByteArray(10)
        if (!source.readExact(hdr) || ascii(hdr, 0, 3) != "ID3") return null

        val major = hdr[3].toInt() and 0xFF
        if (major !in 2..4) return null
        val flags = hdr[5].toInt() and 0xFF
        val unsyncAll = (flags and 0x80) != 0
        val hasExtended = (flags and 0x40) != 0
        if (major == 2 && hasExtended) return null
        val tagSize = readSyncSafe32(hdr, 6)
        if (tagSize <= 0) return null

        val bodyStart = source.position
        val maxAvailable = (limitEnd - bodyStart).coerceAtLeast(0L)
        val clampedBodySize = minOf(tagSize.toLong(), maxAvailable)
        if (clampedBodySize <= 0L) return null
        val tagEnd = bodyStart + clampedBodySize

        if (unsyncAll && major <= 3) {
            if (clampedBodySize > 2L * 1024 * 1024) return null
            val raw = ByteArray(clampedBodySize.toInt())
            if (!source.readExact(raw)) return null
            val deUnsynced = removeUnsync(raw)
            return parseId3Frames(
                source = ByteArraySource(deUnsynced),
                major = major,
                hasExtended = hasExtended,
                tagEnd = deUnsynced.size.toLong(),
                unsyncGlobal = false,
            )
        }
        return parseId3Frames(
            source = source,
            major = major,
            hasExtended = hasExtended,
            tagEnd = tagEnd,
            unsyncGlobal = unsyncAll,
        )
    }

    private fun parseId3Frames(
        source: ByteSource,
        major: Int,
        hasExtended: Boolean,
        tagEnd: Long,
        unsyncGlobal: Boolean = false,
    ): String? {
        if (hasExtended && major >= 3) {
            if (tagEnd - source.position < 4L) return null
            val extHdr = ByteArray(4)
            if (!source.readExact(extHdr)) return null
            val extSize = if (major == 4) {
                val totalExt = readSyncSafe32(extHdr, 0).toLong()
                if (totalExt < 4L) return null
                totalExt - 4L
            } else {
                readUInt32BE(extHdr, 0)
            }
            if (extSize < 0L || extSize > tagEnd - source.position) return null
            if (extSize > 0L && !source.skipBytes(extSize)) return null
        }

        val frameHeaderSize = if (major == 2) 6 else 10
        val frameHdr = ByteArray(frameHeaderSize)
        val candidates = ArrayList<LyricsCandidate>()
        var frames = 0

        while (frames < MAX_ID3_FRAMES && source.position + frameHeaderSize <= tagEnd) {
            frames++
            if (!source.readExact(frameHdr)) break
            if (frameHdr[0] == 0.toByte()) break

            val frameId = if (major == 2) ascii(frameHdr, 0, 3) else ascii(frameHdr, 0, 4)
            val rawFrameSize: Long = when (major) {
                2 -> (((frameHdr[3].toInt() and 0xFF) shl 16) or
                    ((frameHdr[4].toInt() and 0xFF) shl 8) or
                    (frameHdr[5].toInt() and 0xFF)).toLong()
                4 -> {
                    val hasNonSyncSafeBit = (frameHdr[4].toInt() and 0x80) != 0 ||
                        (frameHdr[5].toInt() and 0x80) != 0 ||
                        (frameHdr[6].toInt() and 0x80) != 0 ||
                        (frameHdr[7].toInt() and 0x80) != 0
                    if (hasNonSyncSafeBit) {
                        readUInt32BE(frameHdr, 4)
                    } else {
                        readSyncSafe32(frameHdr, 4).toLong()
                    }
                }
                else -> readUInt32BE(frameHdr, 4)
            }
            val frameStart = source.position
            val remaining = tagEnd - frameStart
            if (rawFrameSize <= 0L || rawFrameSize > remaining) break
            val frameEnd = frameStart + rawFrameSize
            val frameFlags = if (major >= 3) {
                ((frameHdr[8].toInt() and 0xFF) shl 8) or (frameHdr[9].toInt() and 0xFF)
            } else {
                0
            }

            val isLyricsFrame = frameId == "USLT" || frameId == "ULT" ||
                frameId == "SYLT" || frameId == "SLT" ||
                frameId == "TXXX" || frameId == "TXX"

            if (isLyricsFrame && rawFrameSize <= MAX_ID3_LYRICS_BYTES) {
                val payload = ByteArray(rawFrameSize.toInt())
                if (source.readExact(payload)) {
                    var bodyStart = 0
                    if (major == 4) {
                        // Skip optional 1-byte Grouping Identity (`0x0040`) and 4-byte Data Length Indicator (`0x0001`).
                        if ((frameFlags and 0x0040) != 0) bodyStart += 1
                        if ((frameFlags and 0x0001) != 0) bodyStart += 4
                    }
                    val trimmedPayload = if (bodyStart in 1 until payload.size) {
                        payload.copyOfRange(bodyStart, payload.size)
                    } else if (bodyStart >= payload.size) {
                        ByteArray(0)
                    } else {
                        payload
                    }
                    val decodedPayload = if (major == 4 && (unsyncGlobal || (frameFlags and 0x0002) != 0)) {
                        removeUnsync(trimmedPayload)
                    } else {
                        trimmedPayload
                    }
                    when (frameId) {
                        "SYLT", "SLT" -> parseSyltFrame(decodedPayload)?.let {
                            candidates.add(LyricsCandidate(text = it, priority = 0))
                        }
                        "USLT", "ULT" -> parseUsltFrame(decodedPayload)?.let {
                            candidates.add(LyricsCandidate(text = it, priority = 1))
                        }
                        "TXXX", "TXX" -> parseTxxxLyricsFrame(decodedPayload)?.let(candidates::add)
                    }
                }
            }

            if (source.position != frameEnd) {
                if (!source.seekOrSkipTo(frameEnd)) break
            }
        }
        return selectBestCandidate(candidates)
    }

    private fun parseUsltFrame(data: ByteArray): String? {
        if (data.size < 5) return null
        val encoding = data[0].toInt() and 0xFF
        val charset = id3Charset(encoding) ?: return null
        val isUtf16 = encoding == 1 || encoding == 2
        val descStart = 4 // 1 byte encoding + 3 bytes language
        val textStart = skipNullTerminated(data, descStart, isUtf16)
        if (textStart >= data.size) return null
        return cleanLyrics(decodeId3String(data, textStart, data.size - textStart, encoding, charset))
    }

    private fun parseTxxxLyricsFrame(data: ByteArray): LyricsCandidate? {
        if (data.size < 3) return null
        val encoding = data[0].toInt() and 0xFF
        val charset = id3Charset(encoding) ?: return null
        val isUtf16 = encoding == 1 || encoding == 2
        val valueStart = skipNullTerminated(data, 1, isUtf16)
        val descEnd = if (isUtf16) (valueStart - 2).coerceAtLeast(1) else (valueStart - 1).coerceAtLeast(1)
        val desc = decodeId3String(data, 1, descEnd - 1, encoding, charset).trim().uppercase(Locale.ROOT)
        val prio = vorbisLyricsKeyPriority(desc)
        if (prio < 0 || valueStart >= data.size) return null
        val value = cleanLyrics(decodeId3String(data, valueStart, data.size - valueStart, encoding, charset)) ?: return null
        return LyricsCandidate(text = value, priority = prio)
    }

    private fun parseSyltFrame(data: ByteArray): String? {
        if (data.size < 7) return null
        val encoding = data[0].toInt() and 0xFF
        val charset = id3Charset(encoding) ?: return null
        val isUtf16 = encoding == 1 || encoding == 2
        val timestampFormat = data[4].toInt() and 0xFF
        if (timestampFormat != 2) return null // 2 = milliseconds
        // byte 5 = content type; byte 6.. = null-terminated descriptor
        var pos = skipNullTerminated(data, 6, isUtf16)
        val sb = StringBuilder()
        while (pos < data.size) {
            val nextPos = skipNullTerminated(data, pos, isUtf16)
            val strEnd = if (isUtf16) (nextPos - 2).coerceAtLeast(pos) else (nextPos - 1).coerceAtLeast(pos)
            if (nextPos + 4 > data.size) break
            val segment = decodeId3String(data, pos, strEnd - pos, encoding, charset)
                .replace("\r\n", "\n")
                .replace('\r', '\n')
                .trim()
            val timeMs = readUInt32BE(data, nextPos)
            pos = nextPos + 4
            if (segment.isNotEmpty()) {
                val mins = timeMs / 60_000L
                val secs = (timeMs % 60_000L) / 1_000L
                val millis = timeMs % 1_000L
                val stamp = String.format(Locale.US, "[%02d:%02d.%03d]", mins, secs, millis)
                for (subLine in segment.lineSequence()) {
                    val cleanedLine = subLine.trim()
                    if (cleanedLine.isNotEmpty()) {
                        sb.append(stamp).append(cleanedLine).append('\n')
                    }
                }
            }
        }
        return cleanLyrics(sb.toString())
    }

    private fun skipNullTerminated(data: ByteArray, start: Int, isUtf16: Boolean): Int {
        var pos = start
        if (isUtf16) {
            while (pos + 1 < data.size) {
                if (data[pos] == 0.toByte() && data[pos + 1] == 0.toByte()) return pos + 2
                pos += 2
            }
            return data.size
        }
        while (pos < data.size) {
            if (data[pos] == 0.toByte()) return pos + 1
            pos++
        }
        return data.size
    }

    private fun id3Charset(encoding: Int): Charset? = when (encoding) {
        0 -> Charsets.ISO_8859_1
        1 -> Charsets.UTF_16
        2 -> Charsets.UTF_16BE
        3 -> Charsets.UTF_8
        else -> null
    }

    private fun decodeId3String(
        data: ByteArray,
        offset: Int,
        length: Int,
        encoding: Int,
        charset: Charset,
    ): String {
        if (length <= 0) return ""
        val effectiveCharset = if (encoding == 1 && length >= 2) {
            val b0 = data[offset].toInt() and 0xFF
            val b1 = data[offset + 1].toInt() and 0xFF
            when {
                b0 == 0xFF && b1 == 0xFE -> Charsets.UTF_16LE
                b0 == 0xFE && b1 == 0xFF -> Charsets.UTF_16BE
                else -> charset
            }
        } else {
            charset
        }
        return String(data, offset, length, effectiveCharset).trimStart('\uFEFF')
    }

    private fun removeUnsync(data: ByteArray): ByteArray {
        val out = ByteArray(data.size)
        var w = 0
        var i = 0
        while (i < data.size) {
            val b = data[i]
            out[w++] = b
            if ((b.toInt() and 0xFF) == 0xFF && i + 1 < data.size && data[i + 1] == 0.toByte()) {
                i += 2
            } else {
                i++
            }
        }
        return out.copyOf(w)
    }

    // -------------------------------------------------------------------------
    // Candidate selection & helpers
    // -------------------------------------------------------------------------

    private data class LyricsCandidate(
        val text: String,
        val priority: Int,
    )

    private fun selectBestCandidate(candidates: List<LyricsCandidate>): String? {
        if (candidates.isEmpty()) return null
        return candidates.minWith(
            compareBy<LyricsCandidate>(
                { if (looksSyncedOrRich(it.text)) 0 else 1 },
                { it.priority },
            ),
        ).text
    }

    private fun looksSyncedOrRich(text: String): Boolean =
        SYNCED_LINE_REGEX.containsMatchIn(text) ||
            text.trimStart().startsWith("<tt", ignoreCase = true) ||
            text.contains("-->")

    private fun cleanLyrics(raw: String?): String? {
        if (raw.isNullOrEmpty()) return null
        val cleaned = raw
            .replace("\u0000", "")
            .trimStart('\uFEFF')
            .trim()
        return cleaned.takeIf { it.isNotEmpty() }
    }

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

    private fun readInt64LE(b: ByteArray, o: Int): Long =
        readUInt32LE(b, o) or (readUInt32LE(b, o + 4) shl 32)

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

    private class ChannelSource(private val ch: SeekableByteChannel) : ByteSource {
        override val position: Long get() = ch.position()
        override val size: Long get() = ch.size()

        override fun peek(dest: ByteArray): Int {
            val saved = ch.position()
            val buf = ByteBuffer.wrap(dest)
            var total = 0
            while (buf.hasRemaining()) {
                val r = ch.read(buf)
                if (r <= 0) break
                total += r
            }
            ch.position(saved)
            return total
        }

        override fun readExact(dest: ByteArray): Boolean {
            val buf = ByteBuffer.wrap(dest)
            while (buf.hasRemaining()) {
                val r = ch.read(buf)
                if (r <= 0) return false
            }
            return true
        }

        override fun skipBytes(count: Long): Boolean {
            if (count < 0L) return false
            val target = ch.position() + count
            if (target > ch.size()) return false
            ch.position(target)
            return true
        }

        override fun seekOrSkipTo(target: Long): Boolean {
            if (target < 0L || target > ch.size()) return false
            ch.position(target)
            return true
        }

        override fun readUpTo(maxBytes: Int): ByteArray {
            val toRead = minOf(maxBytes.toLong(), (ch.size() - ch.position()).coerceAtLeast(0L)).toInt()
            val out = ByteArray(toRead)
            val buf = ByteBuffer.wrap(out)
            var total = 0
            while (buf.hasRemaining()) {
                val r = ch.read(buf)
                if (r <= 0) break
                total += r
            }
            return if (total == toRead) out else out.copyOf(total)
        }
    }

    private class ByteArraySource(private val bytes: ByteArray) : ByteSource {
        private var pos = 0
        override val position: Long get() = pos.toLong()
        override val size: Long get() = bytes.size.toLong()

        override fun peek(dest: ByteArray): Int {
            val avail = (bytes.size - pos).coerceAtLeast(0)
            val n = minOf(dest.size, avail)
            bytes.copyInto(dest, 0, pos, pos + n)
            return n
        }

        override fun readExact(dest: ByteArray): Boolean {
            if (pos + dest.size > bytes.size) return false
            bytes.copyInto(dest, 0, pos, pos + dest.size)
            pos += dest.size
            return true
        }

        override fun skipBytes(count: Long): Boolean {
            if (count < 0L || pos + count > bytes.size) return false
            pos += count.toInt()
            return true
        }

        override fun seekOrSkipTo(target: Long): Boolean {
            if (target < 0L || target > bytes.size) return false
            pos = target.toInt()
            return true
        }

        override fun readUpTo(maxBytes: Int): ByteArray {
            val n = minOf(maxBytes, (bytes.size - pos).coerceAtLeast(0))
            val out = bytes.copyOfRange(pos, pos + n)
            pos += n
            return out
        }
    }

    private class StreamSource(
        private val input: InputStream,
        private val limit: Long,
    ) : ByteSource {
        private var pos: Long = 0L
        private val peekBuf = ArrayDeque<Byte>()
        override val position: Long get() = pos
        override val size: Long? = null

        override fun peek(dest: ByteArray): Int {
            while (peekBuf.size < dest.size && pos + peekBuf.size < limit) {
                val b = input.read()
                if (b < 0) break
                peekBuf.addLast(b.toByte())
            }
            val n = minOf(dest.size, peekBuf.size)
            for (i in 0 until n) dest[i] = peekBuf[i]
            return n
        }

        override fun readExact(dest: ByteArray): Boolean {
            if (pos + dest.size > limit) return false
            var idx = 0
            while (idx < dest.size && peekBuf.isNotEmpty()) {
                dest[idx++] = peekBuf.removeFirst()
                pos++
            }
            while (idx < dest.size) {
                val r = input.read(dest, idx, dest.size - idx)
                if (r <= 0) return false
                idx += r
                pos += r
            }
            return true
        }

        override fun skipBytes(count: Long): Boolean {
            if (count < 0L || pos + count > limit) return false
            var rem = count
            while (rem > 0L && peekBuf.isNotEmpty()) {
                peekBuf.removeFirst()
                pos++
                rem--
            }
            val scratch = ByteArray(8192)
            while (rem > 0L) {
                val toRead = minOf(rem, scratch.size.toLong()).toInt()
                val r = input.read(scratch, 0, toRead)
                if (r <= 0) return false
                pos += r
                rem -= r
            }
            return true
        }

        override fun seekOrSkipTo(target: Long): Boolean {
            if (target < pos) return false
            return skipBytes(target - pos)
        }

        override fun readUpTo(maxBytes: Int): ByteArray {
            val allowed = minOf(maxBytes.toLong(), (limit - pos).coerceAtLeast(0L)).toInt()
            val out = ByteArray(allowed)
            var idx = 0
            while (idx < allowed && peekBuf.isNotEmpty()) {
                out[idx++] = peekBuf.removeFirst()
                pos++
            }
            while (idx < allowed) {
                val r = input.read(out, idx, allowed - idx)
                if (r <= 0) break
                idx += r
                pos += r
            }
            return if (idx == allowed) out else out.copyOf(idx)
        }
    }
}
