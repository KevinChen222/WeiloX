package com.amplayer.navidrome.local

import com.amplayer.navidrome.core.mediacontainer.DsdAudioHeaderReader
import com.amplayer.navidrome.core.mediacontainer.DsdContainerFormat
import com.amplayer.navidrome.core.mediacontainer.FlacCuesheet
import com.amplayer.navidrome.core.mediacontainer.FlacCuesheetReader
import com.amplayer.navidrome.core.mediacontainer.FlacMetadataSummary
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.SeekableByteChannel
import java.util.Locale

internal data class LocalExtraAudioTags(
    val title: String? = null,
    val artist: String? = null,
    val album: String? = null,
    val albumArtist: String? = null,
    val genre: String? = null,
    val year: Int? = null,
    val trackNumber: Int? = null,
    val discNumber: Int? = null,
    val composer: String? = null,
    val embeddedLyrics: String? = null,
    val copyright: String? = null,
    val hasEmbeddedArtwork: Boolean = false,
    val samplingRateHz: Int? = null,
    val bitDepth: Int? = null,
    val channelCount: Int? = null,
    val durationMs: Long? = null,
    val bitRateKbps: Int? = null,
    val mimeType: String? = null,
    val replayGainTrackGainDb: Double? = null,
    val replayGainTrackPeak: Double? = null,
    val replayGainAlbumGainDb: Double? = null,
    val replayGainAlbumPeak: Double? = null,
    val recordLabel: String? = null,
    val catalogNumber: String? = null,
    val releaseVersion: String? = null,
    val originalReleaseDate: String? = null,
    val trackMusicBrainzId: String? = null,
    val albumMusicBrainzId: String? = null,
    val dynamicRangeDr: Int? = null,
    val dynamicRangeSource: String? = null,
    val embeddedCueSheet: LocalCueSheet? = null,
    val bpm: Int? = null,
)

/**
 * Unified, bounds-checked audiophile metadata reader for local audio containers:
 * - **FLAC**: `STREAMINFO`, `VORBIS_COMMENT`, `CUESHEET` (type=5), `PICTURE` (type=6), ReplayGain, DR, MBID
 * - **OGG / OPUS**: Vorbis comments & ReplayGain
 * - **MP4 / M4A / ALAC**: freeform `----` ReplayGain/audiophile atoms & `cprt`/`©cpy`
 * - **AIFF / AIFC**: `ID3 ` & `(c) ` chunks
 * - **DSF / DFF**: pure DSD header parameters (2.8–22.5 MHz, 1-bit) + embedded ID3v2 tags
 * - **APE / WavPack / MP3**: trailing `APETAGEX` v2 tags
 */
internal object LocalHiFiTagReader {

    private const val MAX_MP4_BOXES = 512
    private const val MAX_TEXT_ATOM_BYTES = 64 * 1024
    private const val MAX_OGG_SCAN_BYTES = 2 * 1024 * 1024
    private const val MAX_AIFF_CHUNKS = 512
    private const val MAX_APE_TAG_BYTES = 2 * 1024 * 1024
    private const val MAX_STREAM_SCAN_BYTES = 4L * 1024 * 1024

    fun read(
        file: File,
        displayName: String = file.name,
        tagEncoding: String = "AUTO",
    ): LocalExtraAudioTags? = runCatching {
        if (!file.isFile || !file.canRead()) return null
        RandomAccessFile(file, "r").use { raf ->
            read(raf.channel, displayName = displayName, tagEncoding = tagEncoding)
        }
    }.getOrNull()

    fun read(
        channel: SeekableByteChannel,
        displayName: String = "",
        tagEncoding: String = "AUTO",
    ): LocalExtraAudioTags? = runCatching {
        read(channel, startOffset = 0L, length = channel.size(), displayName = displayName, tagEncoding = tagEncoding)
    }.getOrNull()

    fun read(
        channel: SeekableByteChannel,
        startOffset: Long,
        length: Long,
        displayName: String = "",
        tagEncoding: String = "AUTO",
    ): LocalExtraAudioTags? = runCatching {
        val slice = resolveLogicalFileSlice(startOffset, length, channel.size()) ?: return null
        val originalPos = channel.position()
        try {
            val bounded = BoundedSeekableByteChannel(channel, slice.startOffset, slice.length)
            readSource(ChannelSource(bounded), displayName = displayName, tagEncoding = tagEncoding)
        } finally {
            runCatching { channel.position(originalPos) }
        }
    }.getOrNull()

    fun read(
        stream: InputStream,
        displayName: String = "",
        tagEncoding: String = "AUTO",
    ): LocalExtraAudioTags? = runCatching {
        readSource(StreamSource(stream, MAX_STREAM_SCAN_BYTES), displayName = displayName, tagEncoding = tagEncoding)
    }.getOrNull()

    fun read(
        bytes: ByteArray,
        displayName: String = "",
        tagEncoding: String = "AUTO",
    ): LocalExtraAudioTags? = runCatching {
        readSource(ByteArraySource(bytes), displayName = displayName, tagEncoding = tagEncoding)
    }.getOrNull()

    fun applyTo(
        base: LocalAudioFileMetadata,
        extra: LocalExtraAudioTags?,
        preferStreamSpecs: Boolean = false,
    ): LocalAudioFileMetadata {
        if (extra == null) return base
        return base.copy(
            title = LocalAudioTagParser.sanitizeTagText(extra.title) ?: LocalAudioTagParser.sanitizeTagText(base.title),
            artist = LocalAudioTagParser.sanitizeTagText(extra.artist) ?: LocalAudioTagParser.sanitizeTagText(base.artist),
            album = LocalAudioTagParser.sanitizeTagText(extra.album) ?: LocalAudioTagParser.sanitizeTagText(base.album),
            albumArtist = LocalAudioTagParser.sanitizeTagText(extra.albumArtist) ?: LocalAudioTagParser.sanitizeTagText(base.albumArtist),
            genre = LocalAudioTagParser.sanitizeTagText(extra.genre) ?: LocalAudioTagParser.sanitizeTagText(base.genre),
            year = extra.year ?: base.year,
            trackNumber = extra.trackNumber ?: base.trackNumber,
            discNumber = extra.discNumber ?: base.discNumber,
            composer = LocalAudioTagParser.sanitizeTagText(extra.composer) ?: LocalAudioTagParser.sanitizeTagText(base.composer),
            embeddedLyrics = base.embeddedLyrics ?: extra.embeddedLyrics,
            copyright = LocalAudioTagParser.sanitizeTagText(extra.copyright) ?: LocalAudioTagParser.sanitizeTagText(base.copyright),
            hasEmbeddedArtwork = base.hasEmbeddedArtwork || extra.hasEmbeddedArtwork,
            samplingRateHz = if (preferStreamSpecs) {
                extra.samplingRateHz ?: base.samplingRateHz
            } else {
                base.samplingRateHz?.takeIf { it > 0 } ?: extra.samplingRateHz
            },
            bitDepth = if (preferStreamSpecs) {
                extra.bitDepth ?: base.bitDepth
            } else {
                base.bitDepth?.takeIf { it > 0 } ?: extra.bitDepth
            },
            channelCount = if (preferStreamSpecs) {
                extra.channelCount ?: base.channelCount
            } else {
                base.channelCount?.takeIf { it > 0 } ?: extra.channelCount
            },
            durationMs = if (preferStreamSpecs) {
                extra.durationMs?.takeIf { it > 0L } ?: base.durationMs
            } else {
                base.durationMs.takeIf { it > 0L } ?: extra.durationMs ?: 0L
            },
            bitRateKbps = if (preferStreamSpecs) {
                extra.bitRateKbps ?: base.bitRateKbps
            } else {
                base.bitRateKbps?.takeIf { it > 0 } ?: extra.bitRateKbps
            },
            mimeType = if (preferStreamSpecs) {
                extra.mimeType ?: base.mimeType
            } else {
                base.mimeType ?: extra.mimeType
            },
            replayGainTrackGainDb = extra.replayGainTrackGainDb ?: base.replayGainTrackGainDb,
            replayGainTrackPeak = extra.replayGainTrackPeak ?: base.replayGainTrackPeak,
            replayGainAlbumGainDb = extra.replayGainAlbumGainDb ?: base.replayGainAlbumGainDb,
            replayGainAlbumPeak = extra.replayGainAlbumPeak ?: base.replayGainAlbumPeak,
            recordLabel = LocalAudioTagParser.sanitizeTagText(extra.recordLabel) ?: LocalAudioTagParser.sanitizeTagText(base.recordLabel),
            catalogNumber = LocalAudioTagParser.sanitizeTagText(extra.catalogNumber) ?: LocalAudioTagParser.sanitizeTagText(base.catalogNumber),
            releaseVersion = LocalAudioTagParser.sanitizeTagText(extra.releaseVersion) ?: LocalAudioTagParser.sanitizeTagText(base.releaseVersion),
            originalReleaseDate = LocalAudioTagParser.sanitizeTagText(extra.originalReleaseDate) ?: LocalAudioTagParser.sanitizeTagText(base.originalReleaseDate),
            trackMusicBrainzId = LocalAudioTagParser.sanitizeTagText(extra.trackMusicBrainzId) ?: LocalAudioTagParser.sanitizeTagText(base.trackMusicBrainzId),
            albumMusicBrainzId = LocalAudioTagParser.sanitizeTagText(extra.albumMusicBrainzId) ?: LocalAudioTagParser.sanitizeTagText(base.albumMusicBrainzId),
            dynamicRangeDr = extra.dynamicRangeDr ?: base.dynamicRangeDr,
            dynamicRangeSource = extra.dynamicRangeSource ?: base.dynamicRangeSource,
            embeddedCueSheet = extra.embeddedCueSheet ?: base.embeddedCueSheet,
            bpm = extra.bpm ?: base.bpm,
        )
    }

    private fun readSource(
        source: ByteSource,
        displayName: String,
        tagEncoding: String,
    ): LocalExtraAudioTags? {
        val header = ByteArray(16)
        val n = source.peek(header)
        if (n < 4) return null
        val magic4 = ascii(header, 0, 4)
        val ext = displayName.substringAfterLast('.', "").lowercase(Locale.ROOT)

        return when {
            magic4 == "fLaC" -> readFlac(source, displayName, id3Fallback = null)
            magic4 == "OggS" -> readOgg(source)
            n >= 8 && ascii(header, 4, 4) == "ftyp" -> readMp4(source)
            magic4 == "FORM" && n >= 12 && (ascii(header, 8, 4) == "AIFF" || ascii(header, 8, 4) == "AIFC") ->
                readAiff(source, tagEncoding)
            magic4 == "DSD " || (magic4 == "FRM8" && n >= 16 && ascii(header, 12, 4) == "DSD ") ->
                readDsd(source, tagEncoding)
            magic4.startsWith("ID3") -> readLeadingId3OrWrappedFlac(source, header, displayName, tagEncoding)
            magic4 == "MAC " || magic4 == "wvpk" || ext == "ape" || ext == "wv" ->
                readTrailingApeV2(source)
            else -> null
        }
    }

    // -------------------------------------------------------------------------
    // FLAC
    // -------------------------------------------------------------------------

    private fun readFlac(
        source: ByteSource,
        displayName: String,
        id3Fallback: LocalLegacyTags?,
    ): LocalExtraAudioTags? {
        val summary: FlacMetadataSummary? = when (source) {
            is ChannelSource -> FlacCuesheetReader.readMetadata(source.channel, 0L, source.channel.size())
            is ByteArraySource -> FlacCuesheetReader.readMetadata(source.rawBytes)
            is StreamSource -> {
                val bytes = source.readUpTo(MAX_STREAM_SCAN_BYTES.toInt())
                FlacCuesheetReader.readMetadata(bytes)
            }
        }
        val base = summary?.let { flacSummaryToExtra(it, displayName) }
        return mergeWithLegacy(base, id3Fallback)
    }

    private fun readLeadingId3OrWrappedFlac(
        source: ByteSource,
        header: ByteArray,
        displayName: String,
        tagEncoding: String,
    ): LocalExtraAudioTags? {
        val id3TotalSize = if (header.size >= 10 && ascii(header, 0, 3) == "ID3") {
            10L + readSyncSafe32(header, 6).toLong()
        } else {
            0L
        }
        val id3Tags = if (id3TotalSize in 10L..(2L * 1024L * 1024L)) {
            val buf = ByteArray(id3TotalSize.toInt())
            if (source.readExact(buf)) LocalLegacyTagReader.read(buf.inputStream(), tagEncoding) else null
        } else {
            null
        }
        if (id3TotalSize > 10L && source.position == id3TotalSize) {
            val afterId3 = ByteArray(4)
            if (source.peek(afterId3) == 4 && ascii(afterId3, 0, 4) == "fLaC") {
                return readFlac(source, displayName, id3Tags)
            }
        }
        val apeFallback = if (source is ChannelSource) readTrailingApeV2(source) else null
        return mergeWithLegacy(apeFallback, id3Tags)
    }

    private fun flacSummaryToExtra(
        summary: FlacMetadataSummary,
        displayName: String,
    ): LocalExtraAudioTags {
        val acc = ExtraAccumulator()
        applyTagMap(summary.vorbisComments, acc)
        val embeddedCue = resolveEmbeddedFlacCue(summary, displayName, acc)
        val stream = summary.streamInfo
        return acc.toExtra(
            hasEmbeddedArtwork = summary.hasEmbeddedArtwork,
            samplingRateHz = stream?.sampleRateHz,
            bitDepth = stream?.bitsPerSample,
            channelCount = stream?.channels,
            durationMs = stream?.durationMs?.takeIf { it > 0L },
            embeddedCueSheet = embeddedCue,
        )
    }

    private fun resolveEmbeddedFlacCue(
        summary: FlacMetadataSummary,
        displayName: String,
        acc: ExtraAccumulator,
    ): LocalCueSheet? {
        val hostRef = displayName.ifBlank { "audio.flac" }
        val rawCueText = summary.embeddedCueText
        if (rawCueText != null) {
            val parsed = LocalCueParser.parse(rawCueText)
            val audioCount = parsed.files.sumOf { file -> file.tracks.count { it.isAudio } }
            if (audioCount >= 2) {
                val reboundFiles = if (parsed.files.size == 1) {
                    listOf(parsed.files.single().copy(reference = hostRef))
                } else {
                    parsed.files
                }
                return parsed.copy(
                    title = parsed.title ?: acc.album,
                    performer = parsed.performer ?: acc.albumArtist ?: acc.artist,
                    genre = parsed.genre ?: acc.genre,
                    year = parsed.year ?: acc.year,
                    files = reboundFiles,
                    copyright = parsed.copyright ?: acc.copyright,
                    recordLabel = parsed.recordLabel ?: acc.recordLabel,
                    catalogNumber = parsed.catalogNumber ?: acc.catalogNumber,
                    originalReleaseDate = parsed.originalReleaseDate ?: acc.originalReleaseDate,
                )
            }
        }
        val binaryCue = summary.cuesheet ?: return null
        val sampleRate = summary.streamInfo?.sampleRateHz?.takeIf { it > 0 } ?: return null
        return cuesheetBlockToLocalCueSheet(binaryCue, sampleRate, hostRef, summary, acc)
    }

    private fun cuesheetBlockToLocalCueSheet(
        cuesheet: FlacCuesheet,
        sampleRateHz: Int,
        hostRef: String,
        summary: FlacMetadataSummary,
        acc: ExtraAccumulator,
    ): LocalCueSheet? {
        val audioTracks = cuesheet.audioTracks
        if (audioTracks.size < 2) return null
        val tracks = audioTracks.map { track ->
            val startFrames75 = track.startFrame75(sampleRateHz)
            val idx01Ms = startFrames75?.let(LocalCueParser::frames75ToMs)
                ?: ((track.index01SampleOffset * 1_000L) / sampleRateHz.toLong())
            val idx00Frames75 = track.index00SampleOffset?.let { offset ->
                if (sampleRateHz == 44_100) offset / 588L else (offset * 75L) / sampleRateHz.toLong()
            }
            val padded = track.number.toString().padStart(2, '0')
            val trackTitle = summary.firstComment(
                "TRACK${padded}_TITLE",
                "TRACK_${padded}_TITLE",
                "TRACK $padded TITLE",
                "TITLE$padded",
            )
            val trackPerformer = summary.firstComment(
                "TRACK${padded}_PERFORMER",
                "TRACK${padded}_ARTIST",
                "TRACK_${padded}_ARTIST",
            )
            LocalCueTrack(
                number = track.number,
                isAudio = true,
                title = trackTitle,
                performer = trackPerformer,
                index01Ms = idx01Ms,
                index00Frames75 = idx00Frames75,
                index01Frames75 = startFrames75,
                pregapFrames75 = track.pregapFrames75(sampleRateHz),
                isrc = track.isrc,
            )
        }
        return LocalCueSheet(
            title = acc.album,
            performer = acc.albumArtist ?: acc.artist,
            genre = acc.genre,
            year = acc.year,
            files = listOf(LocalCueFile(reference = hostRef, tracks = tracks)),
            copyright = acc.copyright,
            recordLabel = acc.recordLabel,
            catalogNumber = cuesheet.mediaCatalogNumber ?: acc.catalogNumber,
            originalReleaseDate = acc.originalReleaseDate,
        )
    }

    // -------------------------------------------------------------------------
    // OGG / OPUS
    // -------------------------------------------------------------------------

    private fun readOgg(source: ByteSource): LocalExtraAudioTags? {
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
            val commentMap = when {
                pkt.size > 7 && pkt[0] == 3.toByte() && ascii(pkt, 1, 6) == "vorbis" ->
                    FlacCuesheetReader.parseVorbisComments(pkt, offset = 7)?.second
                pkt.size > 8 && ascii(pkt, 0, 8) == "OpusTags" ->
                    FlacCuesheetReader.parseVorbisComments(pkt, offset = 8)?.second
                else -> null
            } ?: continue
            val acc = ExtraAccumulator()
            applyTagMap(commentMap, acc)
            return acc.toExtra()
        }
        return null
    }

    // -------------------------------------------------------------------------
    // MP4 / M4A / ALAC
    // -------------------------------------------------------------------------

    private fun readMp4(source: ByteSource): LocalExtraAudioTags? {
        val acc = ExtraAccumulator()
        scanMp4Boxes(
            source = source,
            startOffset = 0L,
            endOffset = source.size ?: MAX_STREAM_SCAN_BYTES,
            depth = 0,
            parentType = "",
            acc = acc,
        )
        return acc.toExtraOrNull()
    }

    private fun scanMp4Boxes(
        source: ByteSource,
        startOffset: Long,
        endOffset: Long,
        depth: Int,
        parentType: String,
        acc: ExtraAccumulator,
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
                    scanMp4Boxes(source, payloadStart, boxEnd, depth + 1, type, acc)
                }
                type == "meta" -> {
                    val childStart = if (payloadSize >= 12) {
                        val probe = ByteArray(8)
                        if (source.peek(probe) == 8 && ascii(probe, 4, 4) in setOf("hdlr", "ilst", "keys")) {
                            payloadStart
                        } else {
                            payloadStart + 4L
                        }
                    } else {
                        payloadStart
                    }
                    scanMp4Boxes(source, childStart, boxEnd, depth + 1, "meta", acc)
                }
                (hdr[4].toInt() and 0xFF) == 0xA9 && ascii(hdr, 5, 3) == "cpy" -> {
                    if (payloadSize in 8L..MAX_TEXT_ATOM_BYTES) {
                        val buf = ByteArray(payloadSize.toInt())
                        if (source.readExact(buf)) {
                            extractMp4DataAtomText(buf)?.let { if (acc.copyright == null) acc.copyright = it }
                        }
                    }
                }
                type == "cprt" -> {
                    if (payloadSize in 7L..MAX_TEXT_ATOM_BYTES) {
                        val buf = ByteArray(payloadSize.toInt())
                        if (source.readExact(buf)) {
                            val text = if (parentType == "ilst") {
                                extractMp4DataAtomText(buf)
                            } else {
                                extractMp4DataAtomText(buf) ?: extractIsoUdtaCprtText(buf)
                            }
                            if (text != null && acc.copyright == null) acc.copyright = text
                        }
                    }
                }
                type == "tmpo" -> {
                    if (payloadSize in 16L..MAX_TEXT_ATOM_BYTES) {
                        val buf = ByteArray(payloadSize.toInt())
                        if (source.readExact(buf)) {
                            extractMp4TmpoBpm(buf)?.let { if (acc.bpm == null) acc.bpm = it }
                        }
                    }
                }
                type == "----" -> {
                    if (payloadSize in 16L..MAX_TEXT_ATOM_BYTES) {
                        val buf = ByteArray(payloadSize.toInt())
                        if (source.readExact(buf)) {
                            parseMp4FreeformAtom(buf)?.let { (key, value) ->
                                applyKeyValue(key, value, acc)
                            }
                        }
                    }
                }
            }

            if (source.position != boxEnd && !source.seekOrSkipTo(boxEnd)) return
        }
    }

    private fun extractMp4DataAtomText(payload: ByteArray): String? {
        var pos = 0
        while (pos + 8 <= payload.size) {
            val size = readUInt32BE(payload, pos).toInt()
            if (size < 8 || pos + size > payload.size) break
            val type = ascii(payload, pos + 4, 4)
            if (type == "data" && size > 16) {
                val typeIndicator = readUInt32BE(payload, pos + 8).toInt()
                val charset = if (typeIndicator == 2) Charsets.UTF_16BE else Charsets.UTF_8
                return LocalAudioTagParser.sanitizeTagText(String(payload, pos + 16, size - 16, charset))
            }
            pos += size
        }
        return null
    }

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

    private fun extractMp4TmpoBpm(payload: ByteArray): Int? {
        var pos = 0
        while (pos + 8 <= payload.size) {
            val size = readUInt32BE(payload, pos).toInt()
            if (size < 8 || pos + size > payload.size) break
            val type = ascii(payload, pos + 4, 4)
            if (type == "data" && size > 16) {
                val typeIndicator = readUInt32BE(payload, pos + 8).toInt()
                val dataStart = pos + 16
                val dataLen = size - 16
                if (typeIndicator == 1 || typeIndicator == 2) {
                    val charset = if (typeIndicator == 2) Charsets.UTF_16BE else Charsets.UTF_8
                    return LocalAudioTagParser.parseBpm(String(payload, dataStart, dataLen, charset))
                }
                val parsed = when (dataLen) {
                    1 -> payload[dataStart].toInt() and 0xFF
                    2 -> ((payload[dataStart].toInt() and 0xFF) shl 8) or (payload[dataStart + 1].toInt() and 0xFF)
                    4 -> readUInt32BE(payload, dataStart).toInt()
                    else -> null
                }
                return parsed?.takeIf { it in 20..300 }
            }
            pos += size
        }
        return null
    }

    private fun parseMp4FreeformAtom(payload: ByteArray): Pair<String, String>? {
        var name: String? = null
        var value: String? = null
        var pos = 0
        while (pos + 8 <= payload.size) {
            val size = readUInt32BE(payload, pos).toInt()
            if (size < 8 || pos + size > payload.size) break
            val type = ascii(payload, pos + 4, 4)
            when (type) {
                "name" -> if (size > 12) {
                    name = String(payload, pos + 12, size - 12, Charsets.UTF_8).trim()
                }
                "data" -> if (size > 16) {
                    val typeIndicator = readUInt32BE(payload, pos + 8).toInt()
                    val charset = if (typeIndicator == 2) Charsets.UTF_16BE else Charsets.UTF_8
                    value = LocalAudioTagParser.sanitizeTagText(String(payload, pos + 16, size - 16, charset))
                }
            }
            pos += size
        }
        val key = name?.takeIf { it.isNotEmpty() } ?: return null
        val text = value ?: return null
        return key to text
    }

    // -------------------------------------------------------------------------
    // AIFF / AIFC
    // -------------------------------------------------------------------------

    private fun readAiff(source: ByteSource, tagEncoding: String): LocalExtraAudioTags? {
        if (!source.seekOrSkipTo(12L)) return null
        val chunkHdr = ByteArray(8)
        var id3Tags: LocalLegacyTags? = null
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
                        id3Tags = LocalLegacyTagReader.read(buf.inputStream(), tagEncoding)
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
            val nextPos = chunkStart + chunkSize + pad
            if (!source.seekOrSkipTo(nextPos)) break
        }
        val merged = mergeWithLegacy(null, id3Tags)
        return if (iffCopyright != null && merged?.copyright == null) {
            (merged ?: LocalExtraAudioTags()).copy(copyright = iffCopyright)
        } else {
            merged
        }
    }

    // -------------------------------------------------------------------------
    // DSD (DSF / DFF)
    // -------------------------------------------------------------------------

    private fun readDsd(source: ByteSource, tagEncoding: String): LocalExtraAudioTags? {
        val dsdHeader = when (source) {
            is ChannelSource -> DsdAudioHeaderReader.read(source.channel, 0L, source.channel.size())
            is ByteArraySource -> DsdAudioHeaderReader.read(source.rawBytes)
            is StreamSource -> DsdAudioHeaderReader.read(source.readUpTo(MAX_STREAM_SCAN_BYTES.toInt()))
        } ?: return null

        val mime = when (dsdHeader.format) {
            DsdContainerFormat.DSF -> "audio/dsf"
            DsdContainerFormat.DFF -> "audio/dff"
        }

        val id3Tags = if (dsdHeader.id3Offset != null) {
            val offset = dsdHeader.id3Offset!!
            val id3Len = dsdHeader.id3Size ?: -1L
            when (source) {
                is ChannelSource -> LocalLegacyTagReader.read(
                    channel = source.channel,
                    tagEncoding = tagEncoding,
                    startOffset = offset,
                    length = id3Len,
                )
                is ByteArraySource -> if (offset < source.rawBytes.size) {
                    val end = if (id3Len > 0L) minOf(source.rawBytes.size.toLong(), offset + id3Len).toInt() else source.rawBytes.size
                    LocalLegacyTagReader.read(source.rawBytes.copyOfRange(offset.toInt(), end).inputStream(), tagEncoding)
                } else {
                    null
                }
                is StreamSource -> null
            }
        } else {
            null
        }

        val base = LocalExtraAudioTags(
            samplingRateHz = dsdHeader.samplingRateHz,
            bitDepth = dsdHeader.bitsPerSample,
            channelCount = dsdHeader.channelCount,
            durationMs = dsdHeader.durationMs,
            bitRateKbps = dsdHeader.bitRateKbps,
            mimeType = mime,
        )
        return mergeWithLegacy(base, id3Tags)
    }

    // -------------------------------------------------------------------------
    // APEv2 (`APETAGEX` footer)
    // -------------------------------------------------------------------------

    private fun readTrailingApeV2(source: ByteSource): LocalExtraAudioTags? {
        val totalSize = source.size ?: return null
        if (totalSize < 32L) return null

        // Check EOF - 32 first, then EOF - 160 (when followed by 128-byte ID3v1 tag).
        val candidateFooterOffsets = buildList {
            add(totalSize - 32L)
            if (totalSize >= 160L) add(totalSize - 160L)
        }
        val footer = ByteArray(32)
        for (footerOffset in candidateFooterOffsets) {
            if (!source.seekOrSkipTo(footerOffset) || !source.readExact(footer)) continue
            if (ascii(footer, 0, 8) != "APETAGEX") continue
            val tagSize = readUInt32LE(footer, 12)
            val itemCount = readUInt32LE(footer, 16)
            if (tagSize < 32L || tagSize > MAX_APE_TAG_BYTES || itemCount <= 0L || itemCount > 4096L) continue
            val itemsSize = (tagSize - 32L).toInt()
            val itemsStart = footerOffset - itemsSize.toLong()
            if (itemsStart < 0L || !source.seekOrSkipTo(itemsStart)) continue
            val itemsBytes = ByteArray(itemsSize)
            if (!source.readExact(itemsBytes)) continue
            return parseApeItems(itemsBytes, itemCount.toInt())
        }
        return null
    }

    private fun parseApeItems(data: ByteArray, itemCount: Int): LocalExtraAudioTags? {
        val acc = ExtraAccumulator()
        var hasArtwork = false
        var pos = 0
        for (i in 0 until itemCount) {
            if (pos + 8 > data.size) break
            val valueLen = readUInt32LE(data, pos)
            val flags = readUInt32LE(data, pos + 4)
            pos += 8
            if (valueLen < 0L || valueLen > MAX_APE_TAG_BYTES) break
            var keyEnd = pos
            while (keyEnd < data.size && data[keyEnd] != 0.toByte()) {
                keyEnd++
            }
            if (keyEnd >= data.size) break
            val key = String(data, pos, keyEnd - pos, Charsets.ISO_8859_1).trim()
            pos = keyEnd + 1
            if (pos + valueLen > data.size.toLong()) break
            val itemType = ((flags ushr 1) and 0x03L).toInt()
            if (itemType == 1) {
                // Binary item (e.g., Cover Art (Front))
                if (key.startsWith("cover art", ignoreCase = true) && valueLen > 10L) {
                    hasArtwork = true
                }
            } else if (itemType == 0 && valueLen > 0L) {
                val rawVal = String(data, pos, valueLen.toInt(), Charsets.UTF_8)
                    .split('\u0000')
                    .mapNotNull(LocalAudioTagParser::sanitizeTagText)
                    .joinToString(" / ")
                if (rawVal.isNotEmpty()) {
                    applyKeyValue(key, rawVal, acc)
                }
            }
            pos += valueLen.toInt()
        }
        return acc.toExtraOrNull(hasEmbeddedArtwork = hasArtwork)
    }

    // -------------------------------------------------------------------------
    // Shared key normalization & merging
    // -------------------------------------------------------------------------

    private fun applyTagMap(comments: Map<String, List<String>>, acc: ExtraAccumulator) {
        for ((key, values) in comments) {
            for (raw in values) {
                val cleaned = LocalAudioTagParser.sanitizeTagText(raw) ?: continue
                applyKeyValue(key, cleaned, acc)
            }
        }
    }

    private fun applyKeyValue(rawKey: String, value: String, acc: ExtraAccumulator) {
        when (rawKey.uppercase(Locale.ROOT).replace(" ", "").replace("_", "").replace("-", "")) {
            "TITLE" -> if (acc.title == null) acc.title = value
            "ARTIST" -> acc.artist = mergeMultiValue(acc.artist, value)
            "ALBUM" -> if (acc.album == null) acc.album = value
            "ALBUMARTIST" -> acc.albumArtist = mergeMultiValue(acc.albumArtist, value)
            "COMPOSER" -> acc.composer = mergeMultiValue(acc.composer, value)
            "GENRE" -> acc.genre = mergeMultiValue(acc.genre, value)
            "DATE", "YEAR" -> if (acc.year == null) acc.year = LocalAudioTagParser.parseYear(value)
            "TRACK", "TRACKNUMBER" -> if (acc.trackNumber == null) acc.trackNumber = LocalAudioTagParser.parseIndexNumber(value)
            "DISC", "DISCNUMBER" -> if (acc.discNumber == null) acc.discNumber = LocalAudioTagParser.parseIndexNumber(value)
            "LYRICS", "UNSYNCEDLYRICS" -> if (acc.embeddedLyrics == null) acc.embeddedLyrics = value
            "COPYRIGHT", "COPYRIGHTMESSAGE", "TCOP", "CPRT", "PLINE", "PHONOGRAPHICCOPYRIGHT" ->
                if (acc.copyright == null) acc.copyright = value
            "REPLAYGAINTRACKGAIN" -> if (acc.replayGainTrackGainDb == null) {
                acc.replayGainTrackGainDb = LocalAudioTagParser.parseReplayGainDb(value)
            }
            "REPLAYGAINTRACKPEAK" -> if (acc.replayGainTrackPeak == null) {
                acc.replayGainTrackPeak = LocalAudioTagParser.parseReplayGainPeak(value)
            }
            "REPLAYGAINALBUMGAIN" -> if (acc.replayGainAlbumGainDb == null) {
                acc.replayGainAlbumGainDb = LocalAudioTagParser.parseReplayGainDb(value)
            }
            "REPLAYGAINALBUMPEAK" -> if (acc.replayGainAlbumPeak == null) {
                acc.replayGainAlbumPeak = LocalAudioTagParser.parseReplayGainPeak(value)
            }
            "LABEL", "RECORDLABEL", "PUBLISHER", "ORGANIZATION" ->
                if (acc.recordLabel == null) acc.recordLabel = value
            "CATALOGNUMBER", "CATALOG", "CATALOG#", "CATALOGNO", "LABELNO" ->
                if (acc.catalogNumber == null) acc.catalogNumber = value
            "RELEASEVERSION", "EDITION", "VERSION", "ALBUMVERSION", "RELEASESUBTITLE" ->
                if (acc.releaseVersion == null) acc.releaseVersion = value
            "ORIGINALDATE", "ORIGINALRELEASEDATE", "ORIGINALYEAR", "TDOR", "TORY" ->
                if (acc.originalReleaseDate == null) acc.originalReleaseDate = value
            "MUSICBRAINZALBUMID" ->
                if (acc.albumMusicBrainzId == null) acc.albumMusicBrainzId = value
            "MUSICBRAINZTRACKID", "MUSICBRAINZRELEASETRACKID" ->
                if (acc.trackMusicBrainzId == null) acc.trackMusicBrainzId = value
            "DR", "DYNAMICRANGE", "ALBUMDYNAMICRANGE" ->
                if (acc.dynamicRangeDr == null) acc.dynamicRangeDr = LocalAudioTagParser.parseDynamicRangeDr(value)
            "BPM", "TBPM", "TMPO", "TEMPO" ->
                if (acc.bpm == null) acc.bpm = LocalAudioTagParser.parseBpm(value)
        }
    }

    private fun mergeMultiValue(existing: String?, next: String): String {
        if (existing.isNullOrBlank()) return next
        val parts = existing.split(" / ")
        return if (parts.any { it.equals(next, ignoreCase = true) }) existing else "$existing / $next"
    }

    private fun mergeWithLegacy(
        base: LocalExtraAudioTags?,
        legacy: LocalLegacyTags?,
    ): LocalExtraAudioTags? {
        if (legacy == null) return base
        val target = base ?: LocalExtraAudioTags()
        return target.copy(
            title = target.title ?: legacy.title,
            artist = target.artist ?: legacy.artist,
            album = target.album ?: legacy.album,
            albumArtist = target.albumArtist ?: legacy.albumArtist,
            genre = target.genre ?: legacy.genre,
            year = target.year ?: legacy.year,
            trackNumber = target.trackNumber ?: legacy.trackNumber,
            discNumber = target.discNumber ?: legacy.discNumber,
            composer = target.composer ?: legacy.composer,
            embeddedLyrics = target.embeddedLyrics ?: legacy.embeddedLyrics,
            copyright = target.copyright ?: legacy.copyright,
            hasEmbeddedArtwork = target.hasEmbeddedArtwork || legacy.hasEmbeddedArtwork,
            replayGainTrackGainDb = target.replayGainTrackGainDb ?: legacy.replayGainTrackGainDb,
            replayGainTrackPeak = target.replayGainTrackPeak ?: legacy.replayGainTrackPeak,
            replayGainAlbumGainDb = target.replayGainAlbumGainDb ?: legacy.replayGainAlbumGainDb,
            replayGainAlbumPeak = target.replayGainAlbumPeak ?: legacy.replayGainAlbumPeak,
            recordLabel = target.recordLabel ?: legacy.recordLabel,
            catalogNumber = target.catalogNumber ?: legacy.catalogNumber,
            releaseVersion = target.releaseVersion ?: legacy.releaseVersion,
            originalReleaseDate = target.originalReleaseDate ?: legacy.originalReleaseDate,
            trackMusicBrainzId = target.trackMusicBrainzId ?: legacy.trackMusicBrainzId,
            albumMusicBrainzId = target.albumMusicBrainzId ?: legacy.albumMusicBrainzId,
            dynamicRangeDr = target.dynamicRangeDr ?: legacy.dynamicRangeDr,
            dynamicRangeSource = target.dynamicRangeSource ?: legacy.dynamicRangeSource,
            bpm = target.bpm ?: legacy.bpm,
        )
    }

    private class ExtraAccumulator {
        var title: String? = null
        var artist: String? = null
        var album: String? = null
        var albumArtist: String? = null
        var genre: String? = null
        var year: Int? = null
        var trackNumber: Int? = null
        var discNumber: Int? = null
        var composer: String? = null
        var embeddedLyrics: String? = null
        var copyright: String? = null
        var replayGainTrackGainDb: Double? = null
        var replayGainTrackPeak: Double? = null
        var replayGainAlbumGainDb: Double? = null
        var replayGainAlbumPeak: Double? = null
        var recordLabel: String? = null
        var catalogNumber: String? = null
        var releaseVersion: String? = null
        var originalReleaseDate: String? = null
        var trackMusicBrainzId: String? = null
        var albumMusicBrainzId: String? = null
        var dynamicRangeDr: Int? = null
        var bpm: Int? = null

        fun toExtra(
            hasEmbeddedArtwork: Boolean = false,
            samplingRateHz: Int? = null,
            bitDepth: Int? = null,
            channelCount: Int? = null,
            durationMs: Long? = null,
            bitRateKbps: Int? = null,
            mimeType: String? = null,
            embeddedCueSheet: LocalCueSheet? = null,
        ): LocalExtraAudioTags = LocalExtraAudioTags(
            title = title,
            artist = artist,
            album = album,
            albumArtist = albumArtist,
            genre = genre,
            year = year,
            trackNumber = trackNumber,
            discNumber = discNumber,
            composer = composer,
            embeddedLyrics = embeddedLyrics,
            copyright = copyright,
            hasEmbeddedArtwork = hasEmbeddedArtwork,
            samplingRateHz = samplingRateHz,
            bitDepth = bitDepth,
            channelCount = channelCount,
            durationMs = durationMs,
            bitRateKbps = bitRateKbps,
            mimeType = mimeType,
            replayGainTrackGainDb = replayGainTrackGainDb,
            replayGainTrackPeak = replayGainTrackPeak,
            replayGainAlbumGainDb = replayGainAlbumGainDb,
            replayGainAlbumPeak = replayGainAlbumPeak,
            recordLabel = recordLabel,
            catalogNumber = catalogNumber,
            releaseVersion = releaseVersion,
            originalReleaseDate = originalReleaseDate,
            trackMusicBrainzId = trackMusicBrainzId,
            albumMusicBrainzId = albumMusicBrainzId,
            dynamicRangeDr = dynamicRangeDr,
            dynamicRangeSource = if (dynamicRangeDr != null) "TAG" else null,
            embeddedCueSheet = embeddedCueSheet,
            bpm = bpm,
        )

        fun toExtraOrNull(hasEmbeddedArtwork: Boolean = false): LocalExtraAudioTags? {
            val hasAny = hasEmbeddedArtwork ||
                title != null || artist != null || album != null || albumArtist != null ||
                genre != null || year != null || trackNumber != null || discNumber != null ||
                composer != null || embeddedLyrics != null || copyright != null ||
                replayGainTrackGainDb != null || replayGainTrackPeak != null ||
                replayGainAlbumGainDb != null || replayGainAlbumPeak != null ||
                recordLabel != null || catalogNumber != null || releaseVersion != null ||
                originalReleaseDate != null || trackMusicBrainzId != null ||
                albumMusicBrainzId != null || dynamicRangeDr != null || bpm != null
            return if (hasAny) toExtra(hasEmbeddedArtwork = hasEmbeddedArtwork) else null
        }
    }

    private fun ascii(bytes: ByteArray, offset: Int, len: Int): String =
        String(bytes, offset, len, Charsets.ISO_8859_1)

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

    private sealed interface ByteSource {
        val position: Long
        val size: Long?
        fun peek(dest: ByteArray): Int
        fun readExact(dest: ByteArray): Boolean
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
