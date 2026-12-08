package com.amplayer.navidrome.local

import android.content.Context
import android.net.Uri
import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.SeekableByteChannel

data class LocalLegacyTags(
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
    val bpm: Int? = null,
)

/** Reads the leading ID3v2 tag and, on seekable MP3s, the trailing 128-byte ID3v1 tag. */
object LocalLegacyTagReader {
    fun isMp3File(displayName: String, mimeType: String? = null): Boolean =
        displayName.endsWith(".mp3", ignoreCase = true) ||
            mimeType?.lowercase() in setOf("audio/mpeg", "audio/mp3", "audio/x-mp3")

    fun read(file: File, tagEncoding: String = "AUTO"): LocalLegacyTags? = runCatching {
        RandomAccessFile(file, "r").use { read(it.channel, tagEncoding) }
    }.getOrNull()

    /** Reads an asset slice, restores the original position, and leaves the channel open. */
    fun read(
        channel: SeekableByteChannel,
        tagEncoding: String = "AUTO",
        startOffset: Long = 0L,
        length: Long = -1L,
    ): LocalLegacyTags? = runCatching {
        val size = channel.size()
        if (startOffset !in 0L..size || length < -1L || length > size - startOffset) return null
        val end = if (length == -1L) size else startOffset + length
        val originalPosition = channel.position()
        val decoding = LocalTextDecoder.decoding(tagEncoding)
        try {
            channel.position(startOffset)
            val v2 = WavRiffTagReader.readLeadingId3(channel, end, decoding)
            val v1 = if (end - startOffset >= ID3V1_BYTES) readTrailingId3v1(channel, end, decoding) else null
            v2.copy(
                title = v2.title ?: v1?.title,
                artist = v2.artist ?: v1?.artist,
                album = v2.album ?: v1?.album,
                genre = v2.genre ?: v1?.genre,
                year = v2.year ?: v1?.year,
                trackNumber = v2.trackNumber ?: v1?.trackNumber,
            ).takeUnless { it == EMPTY_TAGS }
        } finally {
            channel.position(originalPosition)
        }
    }.getOrNull()

    /** A non-seekable source can supply leading ID3v2, within a bounded scan. */
    fun read(stream: InputStream, tagEncoding: String = "AUTO"): LocalLegacyTags? = runCatching {
        WavRiffTagReader.readLeadingId3(stream, LocalTextDecoder.decoding(tagEncoding))
            .takeUnless { it == EMPTY_TAGS }
    }.getOrNull()

    /** Opens the SAF asset once and uses the same stream if the provider returns a pipe. */
    fun read(context: Context, uri: Uri, tagEncoding: String = "AUTO"): LocalLegacyTags? = runCatching {
        context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { asset ->
            asset.createInputStream().use { stream ->
                val channel = stream.channel
                val seekable = runCatching { channel.size() > 0L && channel.position() >= 0L }
                    .getOrDefault(false)
                if (seekable) {
                    read(channel, tagEncoding, asset.startOffset, asset.declaredLength)
                } else {
                    read(stream, tagEncoding)
                }
            }
        }
    }.getOrNull()

    fun applyTo(base: LocalAudioFileMetadata, tags: LocalLegacyTags?): LocalAudioFileMetadata {
        if (tags == null) return base
        return base.copy(
            title = tags.title ?: base.title,
            artist = tags.artist ?: base.artist,
            album = tags.album ?: base.album,
            albumArtist = tags.albumArtist ?: base.albumArtist,
            genre = tags.genre ?: base.genre,
            year = tags.year ?: base.year,
            trackNumber = tags.trackNumber ?: base.trackNumber,
            discNumber = tags.discNumber ?: base.discNumber,
            composer = tags.composer ?: base.composer,
            embeddedLyrics = base.embeddedLyrics ?: tags.embeddedLyrics,
            copyright = tags.copyright ?: base.copyright,
            hasEmbeddedArtwork = base.hasEmbeddedArtwork || tags.hasEmbeddedArtwork,
            replayGainTrackGainDb = tags.replayGainTrackGainDb ?: base.replayGainTrackGainDb,
            replayGainTrackPeak = tags.replayGainTrackPeak ?: base.replayGainTrackPeak,
            replayGainAlbumGainDb = tags.replayGainAlbumGainDb ?: base.replayGainAlbumGainDb,
            replayGainAlbumPeak = tags.replayGainAlbumPeak ?: base.replayGainAlbumPeak,
            recordLabel = tags.recordLabel ?: base.recordLabel,
            catalogNumber = tags.catalogNumber ?: base.catalogNumber,
            releaseVersion = tags.releaseVersion ?: base.releaseVersion,
            originalReleaseDate = tags.originalReleaseDate ?: base.originalReleaseDate,
            trackMusicBrainzId = tags.trackMusicBrainzId ?: base.trackMusicBrainzId,
            albumMusicBrainzId = tags.albumMusicBrainzId ?: base.albumMusicBrainzId,
            dynamicRangeDr = tags.dynamicRangeDr ?: base.dynamicRangeDr,
            dynamicRangeSource = tags.dynamicRangeSource ?: base.dynamicRangeSource,
            bpm = tags.bpm ?: base.bpm,
        )
    }

    private fun readTrailingId3v1(
        channel: SeekableByteChannel,
        end: Long,
        decoding: LegacyTextDecoding,
    ): LocalLegacyTags? {
        channel.position(end - ID3V1_BYTES)
        val bytes = ByteArray(ID3V1_BYTES)
        val buffer = ByteBuffer.wrap(bytes)
        while (buffer.hasRemaining()) if (channel.read(buffer) <= 0) return null
        if (String(bytes, 0, 3, Charsets.US_ASCII) != "TAG") return null

        fun text(start: Int, end: Int): String? {
            val limit = (start until end).firstOrNull { bytes[it] == 0.toByte() } ?: end
            return sanitizeDecodedTag(decoding.decode(bytes.copyOfRange(start, limit)))
        }

        return LocalLegacyTags(
            title = text(3, 33),
            artist = text(33, 63),
            album = text(63, 93),
            year = LocalAudioTagParser.parseYear(text(93, 97)),
            trackNumber = (bytes[126].toInt() and 0xff).takeIf { bytes[125] == 0.toByte() && it > 0 },
            genre = ID3V1_GENRES.getOrNull(bytes[127].toInt() and 0xff),
        )
    }

    private const val ID3V1_BYTES = 128
    private val EMPTY_TAGS = LocalLegacyTags()
    private val ID3V1_GENRES = (
        "Blues|Classic Rock|Country|Dance|Disco|Funk|Grunge|Hip-Hop|Jazz|Metal|New Age|Oldies|Other|Pop|R&B|Rap|Reggae|Rock|Techno|Industrial|Alternative|Ska|Death Metal|Pranks|Soundtrack|Euro-Techno|Ambient|Trip-Hop|Vocal|Jazz+Funk|Fusion|Trance|Classical|Instrumental|Acid|House|Game|Sound Clip|Gospel|Noise|AlternRock|Bass|Soul|Punk|Space|Meditative|Instrumental Pop|Instrumental Rock|Ethnic|Gothic|Darkwave|Techno-Industrial|Electronic|Pop-Folk|Eurodance|Dream|Southern Rock|Comedy|Cult|Gangsta|Top 40|Christian Rap|Pop/Funk|Jungle|Native American|Cabaret|New Wave|Psychedelic|Rave|Showtunes|Trailer|Lo-Fi|Tribal|Acid Punk|Acid Jazz|Polka|Retro|Musical|Rock & Roll|Hard Rock"
        ).split('|')
}
