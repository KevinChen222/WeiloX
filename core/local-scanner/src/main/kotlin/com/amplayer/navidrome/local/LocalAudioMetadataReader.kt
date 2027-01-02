package com.amplayer.navidrome.local

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import com.amplayer.navidrome.core.model.AudioFormat
import java.io.File
import java.util.Locale
import kotlinx.coroutines.CancellationException

/**
 * Single-session metadata reader for local audio files.
 *
 * Minimizes SAF / filesystem open syscalls:
 * - **FLAC / WAV / DSD**: 1 container open (skips `MediaMetadataRetriever` & `MediaExtractor`
 *   when headers supply stream specs, and never allocates `embeddedPicture` byte arrays).
 * - **MP3 / OGG / OPUS / MP4 / M4A / ALAC / AIFF / APE / WV**: 1 shared container open
 *   (reusing one [LocalContainerReadSession] across ISO/HiFi/legacy/lyrics/copyright/artwork
 *   probes) + at most 1 retriever open without `embeddedPicture` byte-array copying.
 */
internal class LocalAudioMetadataReader(
    private val context: Context?,
    private val onFileOpen: () -> Unit = {},
    private val retrieverReader: ((DiscoveredAudioFile, Uri?, File?, Boolean) -> LocalAudioFileMetadata)? = null,
    private val extractorReader: ((Uri?, File?) -> ExtractedAudioTrackProperties?)? = null,
) {
    constructor(context: Context) : this(context = context, onFileOpen = {})

    fun read(entry: DiscoveredAudioFile, tagEncoding: String): LocalAudioFileMetadata {
        val directFile = resolveDirectFile(entry.uriString)
        val uri = if (directFile == null) Uri.parse(entry.uriString) else null
        val ext = entry.displayName.substringAfterLast('.', "").lowercase(Locale.ROOT)

        if (entry.isDsd) return readDsdMetadata(entry, uri, directFile, tagEncoding)
        if (entry.isWav) return readWavMetadata(entry, uri, directFile, tagEncoding)
        if (isFlacCandidate(ext, entry.mimeType)) return readFlacMetadata(entry, uri, directFile, tagEncoding)
        if (entry.isMp3) return readMp3Metadata(entry, uri, directFile, tagEncoding)
        return readGenericMetadata(entry, ext, uri, directFile, tagEncoding)
    }

    private fun readDsdMetadata(
        entry: DiscoveredAudioFile,
        uri: Uri?,
        directFile: File?,
        tagEncoding: String,
    ): LocalAudioFileMetadata {
        val extra = LocalContainerReadSession.open(context, uri, directFile, onFileOpen) { session ->
            session.readHiFiTags(entry.displayName, tagEncoding)
        } ?: throw LocalScanReadException(entry.uriString)
        return LocalHiFiTagReader.applyTo(
            base = emptyBaseMetadata(entry).copy(bitDepth = 1),
            extra = extra,
            preferStreamSpecs = true,
        )
    }

    private fun readWavMetadata(
        entry: DiscoveredAudioFile,
        uri: Uri?,
        directFile: File?,
        tagEncoding: String,
    ): LocalAudioFileMetadata {
        var sessionOpened = false
        val wavTags = LocalContainerReadSession.open(context, uri, directFile, onFileOpen) { session ->
            sessionOpened = true
            session.readWavTags(tagEncoding)
        }
        if (!sessionOpened) throw LocalScanReadException(entry.uriString)
        if (wavTags != null && ((wavTags.durationMs ?: 0L) > 0L || wavTags.samplingRateHz != null)) {
            return LocalAudioTagParser.applyWavTagFallback(emptyBaseMetadata(entry), wavTags)
        }
        val base = readBaseWithRetriever(entry, uri, directFile, readEmbeddedArtwork = false)
        return LocalAudioTagParser.applyWavTagFallback(base, wavTags)
    }

    private fun readFlacMetadata(
        entry: DiscoveredAudioFile,
        uri: Uri?,
        directFile: File?,
        tagEncoding: String,
    ): LocalAudioFileMetadata {
        var sessionOpened = false
        val probed = LocalContainerReadSession.open(context, uri, directFile, onFileOpen) { session ->
            sessionOpened = true
            val extra = session.readHiFiTags(entry.displayName, tagEncoding)
            val lyrics = extra?.embeddedLyrics ?: session.readEmbeddedLyrics()
            val copyright = extra?.copyright ?: session.readCopyright(tagEncoding)
            ContainerProbeResult(extra = extra, embeddedLyrics = lyrics, copyright = copyright)
        }
        if (!sessionOpened || probed == null) throw LocalScanReadException(entry.uriString)
        val extra = probed.extra
        val durationMs = extra?.durationMs ?: 0L
        if (extra != null && extra.samplingRateHz != null && durationMs > 0L) {
            val estimatedBitRate = if (entry.sizeBytes > 0L) {
                AudioFormat.bpsToRoundedKbps((entry.sizeBytes * 8_000L) / durationMs)
            } else {
                null
            }
            val base = emptyBaseMetadata(entry).copy(
                mimeType = entry.mimeType ?: "audio/flac",
                bitRateKbps = extra.bitRateKbps ?: estimatedBitRate,
            )
            val applied = LocalHiFiTagReader.applyTo(base, extra, preferStreamSpecs = true)
            return applied.copy(
                embeddedLyrics = applied.embeddedLyrics ?: probed.embeddedLyrics,
                copyright = applied.copyright ?: probed.copyright,
            )
        }
        val base = readBaseWithRetriever(entry, uri, directFile, readEmbeddedArtwork = false)
        val enriched = enrichWithAudioTrackProperties(base, entry, uri, directFile, isoPreloaded = null)
        val withHiFi = LocalHiFiTagReader.applyTo(enriched, extra, preferStreamSpecs = false)
        return withHiFi.copy(
            embeddedLyrics = withHiFi.embeddedLyrics ?: probed.embeddedLyrics,
            copyright = withHiFi.copyright ?: probed.copyright,
        )
    }

    private fun readMp3Metadata(
        entry: DiscoveredAudioFile,
        uri: Uri?,
        directFile: File?,
        tagEncoding: String,
    ): LocalAudioFileMetadata {
        var sessionOpened = false
        val probed = LocalContainerReadSession.open(context, uri, directFile, onFileOpen) { session ->
            sessionOpened = true
            val legacy = session.readLegacyTags(tagEncoding)
            val extraApe = if (legacy?.replayGainTrackGainDb == null && legacy?.recordLabel == null) {
                session.readHiFiTags(entry.displayName, tagEncoding)
            } else {
                null
            }
            val lyrics = legacy?.embeddedLyrics ?: extraApe?.embeddedLyrics ?: session.readEmbeddedLyrics()
            ContainerProbeResult(legacy = legacy, extra = extraApe, embeddedLyrics = lyrics)
        }
        if (!sessionOpened || probed == null) throw LocalScanReadException(entry.uriString)
        val base = readBaseWithRetriever(entry, uri, directFile, readEmbeddedArtwork = false)
        val enriched = if (base.samplingRateHz != null) {
            base
        } else {
            enrichWithAudioTrackProperties(base, entry, uri, directFile, isoPreloaded = null)
        }
        val applied = LocalLegacyTagReader.applyTo(enriched, probed.legacy)
        val withApe = if (probed.extra != null) LocalHiFiTagReader.applyTo(applied, probed.extra) else applied
        return if (withApe.embeddedLyrics != null || probed.embeddedLyrics == null) {
            withApe
        } else {
            withApe.copy(embeddedLyrics = probed.embeddedLyrics)
        }
    }

    private fun readGenericMetadata(
        entry: DiscoveredAudioFile,
        ext: String,
        uri: Uri?,
        directFile: File?,
        tagEncoding: String,
    ): LocalAudioFileMetadata {
        var sessionOpened = false
        val probed = LocalContainerReadSession.open(context, uri, directFile, onFileOpen) { session ->
            sessionOpened = true
            val iso = if (isIsoBmffCandidate(entry, entry.mimeType)) session.readIsoAudioTrack() else null
            val extra = session.readHiFiTags(entry.displayName, tagEncoding)
            val lyrics = extra?.embeddedLyrics ?: session.readEmbeddedLyrics()
            val copyright = extra?.copyright ?: session.readCopyright(tagEncoding)
            val artwork = if (extra?.hasEmbeddedArtwork == true) {
                true
            } else {
                session.probeEmbeddedArtworkPresence(ext)
            }
            ContainerProbeResult(
                isoTrack = iso,
                extra = extra,
                embeddedLyrics = lyrics,
                copyright = copyright,
                hasEmbeddedArtwork = artwork,
            )
        }
        if (!sessionOpened || probed == null) throw LocalScanReadException(entry.uriString)
        val needsRetrieverArt = probed.hasEmbeddedArtwork == null && ext !in CONTAINER_ARTWORK_PROBED_EXTENSIONS
        val base = readBaseWithRetriever(entry, uri, directFile, readEmbeddedArtwork = needsRetrieverArt)
        val withArt = if (probed.hasEmbeddedArtwork == true && !base.hasEmbeddedArtwork) {
            base.copy(hasEmbeddedArtwork = true)
        } else {
            base
        }
        val enriched = enrichWithAudioTrackProperties(withArt, entry, uri, directFile, isoPreloaded = probed.isoTrack)
        val withHiFi = LocalHiFiTagReader.applyTo(
            base = enriched,
            extra = probed.extra,
            preferStreamSpecs = entry.isApeOrWavPack,
        )
        return withHiFi.copy(
            embeddedLyrics = withHiFi.embeddedLyrics ?: probed.embeddedLyrics,
            copyright = withHiFi.copyright ?: probed.copyright,
        )
    }

    private fun readBaseWithRetriever(
        entry: DiscoveredAudioFile,
        uri: Uri?,
        directFile: File?,
        readEmbeddedArtwork: Boolean,
    ): LocalAudioFileMetadata {
        retrieverReader?.let { custom ->
            onFileOpen()
            return custom(entry, uri, directFile, readEmbeddedArtwork)
        }
        val retriever = MediaMetadataRetriever()
        return try {
            onFileOpen()
            if (directFile != null) {
                retriever.setDataSource(directFile.absolutePath)
            } else {
                retriever.setDataSource(checkNotNull(context), checkNotNull(uri))
            }
            val title = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)
            val artist = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)
            val album = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM)
            val albumArtist = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST)
            val genre = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_GENRE)
            val composer = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_COMPOSER)
            val year = LocalAudioTagParser.parseYear(
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_YEAR)
                    ?: retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DATE),
            )
            val track = LocalAudioTagParser.parseIndexNumber(
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CD_TRACK_NUMBER),
            )
            val disc = LocalAudioTagParser.parseIndexNumber(
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DISC_NUMBER),
            )
            val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull()
                ?.coerceAtLeast(0L)
                ?: 0L
            val retrieverBitRateKbps = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)
                ?.toLongOrNull()
                ?.let(AudioFormat::bpsToRoundedKbps)
            val sampleRateHz = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_SAMPLERATE)
                    ?.toIntOrNull()
                    ?.takeIf { it > 0 }
            } else {
                null
            }
            val bitDepth = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITS_PER_SAMPLE)
                    ?.toIntOrNull()
                    ?.takeIf { it > 0 }
            } else {
                null
            }
            val mimeType = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_MIMETYPE)
                ?: entry.mimeType
            val hasEmbedded = if (readEmbeddedArtwork) {
                runCatching {
                    val art = retriever.embeddedPicture
                    art != null && art.isNotEmpty()
                }.getOrDefault(false)
            } else {
                false
            }
            emptyBaseMetadata(entry).copy(
                title = title,
                artist = artist,
                album = album,
                albumArtist = albumArtist,
                genre = genre,
                year = year,
                trackNumber = track,
                discNumber = disc,
                durationMs = durationMs,
                bitRateKbps = retrieverBitRateKbps,
                samplingRateHz = sampleRateHz,
                mimeType = mimeType,
                hasEmbeddedArtwork = hasEmbedded,
                composer = composer,
                bitDepth = bitDepth,
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            emptyBaseMetadata(entry)
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun enrichWithAudioTrackProperties(
        base: LocalAudioFileMetadata,
        entry: DiscoveredAudioFile,
        uri: Uri?,
        directFile: File?,
        isoPreloaded: LocalIsoAudioTrackSummary?,
    ): LocalAudioFileMetadata {
        if (isoPreloaded != null) {
            return base.copy(
                mimeType = isoPreloaded.mimeType ?: base.mimeType,
                bitRateKbps = isoPreloaded.bitRateKbps ?: base.bitRateKbps,
                samplingRateHz = isoPreloaded.sampleRateHz ?: base.samplingRateHz,
                bitDepth = isoPreloaded.bitDepth ?: base.bitDepth,
                channelCount = isoPreloaded.channelCount ?: base.channelCount,
            )
        }
        if (entry.isWav) return base
        val baseMime = base.mimeType?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT)
        val needsContainerMimeResolution = baseMime.isNullOrBlank() || baseMime in CONTAINER_MIMES
        if (base.samplingRateHz != null && !needsContainerMimeResolution) return base

        val extracted = readMediaExtractorAudioTrack(uri, directFile) ?: return base
        val resolvedMime = when {
            extracted.mimeType == null -> base.mimeType
            needsContainerMimeResolution -> extracted.mimeType
            else -> base.mimeType
        }
        return base.copy(
            mimeType = resolvedMime,
            bitRateKbps = extracted.bitRateKbps ?: base.bitRateKbps,
            samplingRateHz = extracted.sampleRateHz ?: base.samplingRateHz,
            bitDepth = extracted.bitDepth ?: base.bitDepth,
            channelCount = extracted.channelCount ?: base.channelCount,
        )
    }

    private fun isIsoBmffCandidate(entry: DiscoveredAudioFile, mimeType: String?): Boolean {
        val ext = entry.displayName.substringAfterLast('.', "").lowercase(Locale.ROOT)
        if (ext in ISO_EXTENSIONS) return true
        val baseMime = mimeType?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT)
        return baseMime in CONTAINER_MIMES
    }

    private fun isFlacCandidate(ext: String, mimeType: String?): Boolean =
        ext == "flac" || mimeType?.lowercase(Locale.ROOT) in FLAC_MIMES

    internal data class ExtractedAudioTrackProperties(
        val mimeType: String?,
        val bitRateKbps: Int?,
        val sampleRateHz: Int?,
        val bitDepth: Int?,
        val channelCount: Int?,
    )

    private fun readMediaExtractorAudioTrack(uri: Uri?, directFile: File?): ExtractedAudioTrackProperties? {
        extractorReader?.let { custom ->
            onFileOpen()
            return custom(uri, directFile)
        }
        val extractor = MediaExtractor()
        return try {
            onFileOpen()
            if (directFile != null) {
                extractor.setDataSource(directFile.absolutePath)
            } else {
                extractor.setDataSource(checkNotNull(context), checkNotNull(uri), null)
            }
            for (index in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(index)
                val mime = format.getString(MediaFormat.KEY_MIME)?.takeIf { it.startsWith("audio/", ignoreCase = true) }
                    ?: continue
                val bitRateBps = runCatching { format.getInteger(MediaFormat.KEY_BIT_RATE) }
                    .getOrNull()?.takeIf { it > 0 }?.toLong()
                val sampleRate = runCatching { format.getInteger(MediaFormat.KEY_SAMPLE_RATE) }
                    .getOrNull()?.takeIf { it > 0 }
                val channelCount = runCatching { format.getInteger(MediaFormat.KEY_CHANNEL_COUNT) }
                    .getOrNull()?.takeIf { it > 0 }
                val bitDepth = runCatching { format.getInteger(MediaFormat.KEY_PCM_ENCODING) }
                    .getOrNull()?.let(::pcmEncodingBitDepth)
                return ExtractedAudioTrackProperties(
                    mimeType = mime,
                    bitRateKbps = AudioFormat.bpsToRoundedKbps(bitRateBps),
                    sampleRateHz = sampleRate,
                    bitDepth = bitDepth,
                    channelCount = channelCount,
                )
            }
            null
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            null
        } finally {
            runCatching { extractor.release() }
        }
    }

    private fun pcmEncodingBitDepth(encoding: Int): Int? = when (encoding) {
        android.media.AudioFormat.ENCODING_PCM_8BIT -> 8
        android.media.AudioFormat.ENCODING_PCM_16BIT -> 16
        android.media.AudioFormat.ENCODING_PCM_24BIT_PACKED -> 24
        android.media.AudioFormat.ENCODING_PCM_32BIT, android.media.AudioFormat.ENCODING_PCM_FLOAT -> 32
        else -> null
    }

    private fun emptyBaseMetadata(entry: DiscoveredAudioFile) = LocalAudioFileMetadata(
        uriString = entry.uriString,
        relativeKey = entry.relativeKey,
        displayName = entry.displayName,
        parentFolderName = entry.parentFolderName,
        sizeBytes = entry.sizeBytes,
        lastModifiedMs = entry.lastModifiedMs,
        title = null,
        artist = null,
        album = null,
        albumArtist = null,
        genre = null,
        year = null,
        trackNumber = null,
        discNumber = null,
        durationMs = 0L,
        bitRateKbps = null,
        samplingRateHz = null,
        mimeType = entry.mimeType,
        hasEmbeddedArtwork = false,
        folderCoverUri = entry.folderCoverUri,
        relativeDir = entry.relativeDir,
        sidecarCoverUri = entry.sidecarCoverUri,
        sourceFolderUri = entry.sourceFolderUri,
    )

    private data class ContainerProbeResult(
        val isoTrack: LocalIsoAudioTrackSummary? = null,
        val legacy: LocalLegacyTags? = null,
        val extra: LocalExtraAudioTags? = null,
        val embeddedLyrics: String? = null,
        val copyright: String? = null,
        val hasEmbeddedArtwork: Boolean? = null,
    )

    private companion object {
        val ISO_EXTENSIONS = setOf("m4a", "mp4", "m4b", "alac")
        val FLAC_MIMES = setOf("audio/flac", "audio/x-flac")
        val CONTAINER_MIMES = setOf("audio/mp4", "video/mp4", "application/mp4", "audio/m4a", "audio/x-m4a")
        val CONTAINER_ARTWORK_PROBED_EXTENSIONS = setOf(
            "flac", "wav", "wave", "mp3", "dsf", "dff",
            "ogg", "oga", "opus", "m4a", "mp4", "m4b", "alac",
            "aif", "aiff", "ape", "wv",
        )
    }
}
