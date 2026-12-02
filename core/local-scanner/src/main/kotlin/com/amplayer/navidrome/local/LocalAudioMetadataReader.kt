package com.amplayer.navidrome.local

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import com.amplayer.navidrome.core.lyrics.provider.EmbeddedAudioLyricsExtractor
import com.amplayer.navidrome.core.model.AudioFormat
import java.io.File
import java.io.FileInputStream
import kotlinx.coroutines.CancellationException

internal class LocalAudioMetadataReader(private val context: Context) {
    fun read(entry: DiscoveredAudioFile, tagEncoding: String): LocalAudioFileMetadata {
        val directFile = resolveDirectFile(entry.uriString)
        val uri = Uri.parse(entry.uriString)
        val retriever = MediaMetadataRetriever()
        val baseMetadata = try {
            if (directFile != null) {
                retriever.setDataSource(directFile.absolutePath)
            } else {
                retriever.setDataSource(context, uri)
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
            // MediaMetadataRetriever.METADATA_KEY_BITRATE often reports overall container bitrate
            // (including embedded cover art and atoms); refined below using audio-track metadata.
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
            val hasEmbedded = runCatching {
                val art = retriever.embeddedPicture
                art != null && art.isNotEmpty()
            }.getOrDefault(false)

            LocalAudioFileMetadata(
                uriString = entry.uriString,
                relativeKey = entry.relativeKey,
                displayName = entry.displayName,
                parentFolderName = entry.parentFolderName,
                sizeBytes = entry.sizeBytes,
                lastModifiedMs = entry.lastModifiedMs,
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
                folderCoverUri = entry.folderCoverUri,
                relativeDir = entry.relativeDir,
                sidecarCoverUri = entry.sidecarCoverUri,
                sourceFolderUri = entry.sourceFolderUri,
                composer = composer,
                bitDepth = bitDepth,
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            LocalAudioFileMetadata(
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
        } finally {
            runCatching { retriever.release() }
        }

        val trackEnriched = enrichWithAudioTrackProperties(
            base = baseMetadata,
            entry = entry,
            uri = uri,
            directFile = directFile,
        )

        return when {
            entry.isWav -> {
                val wavTags = readWavTags(uri, directFile, tagEncoding)
                LocalAudioTagParser.applyWavTagFallback(trackEnriched, wavTags)
            }
            entry.isMp3 -> {
                val legacyTags = if (directFile != null) {
                    LocalLegacyTagReader.read(directFile, tagEncoding)
                } else {
                    LocalLegacyTagReader.read(context, uri, tagEncoding)
                }
                val applied = LocalLegacyTagReader.applyTo(trackEnriched, legacyTags)
                if (applied.embeddedLyrics != null) {
                    applied
                } else {
                    readEmbeddedContainerLyrics(uri, directFile)?.let {
                        applied.copy(embeddedLyrics = it)
                    } ?: applied
                }
            }
            else -> {
                val embedded = readEmbeddedContainerLyrics(uri, directFile)
                val copyright = readEmbeddedContainerCopyright(uri, directFile, tagEncoding)
                if (embedded != null || copyright != null) {
                    trackEnriched.copy(
                        embeddedLyrics = embedded ?: trackEnriched.embeddedLyrics,
                        copyright = copyright ?: trackEnriched.copyright,
                    )
                } else {
                    trackEnriched
                }
            }
        }
    }

    private fun enrichWithAudioTrackProperties(
        base: LocalAudioFileMetadata,
        entry: DiscoveredAudioFile,
        uri: Uri,
        directFile: File?,
    ): LocalAudioFileMetadata {
        if (isIsoBmffCandidate(entry, base.mimeType)) {
            val iso = readIsoAudioTrack(uri, directFile)
            if (iso != null) {
                return base.copy(
                    mimeType = iso.mimeType ?: base.mimeType,
                    bitRateKbps = iso.bitRateKbps ?: base.bitRateKbps,
                    samplingRateHz = iso.sampleRateHz ?: base.samplingRateHz,
                    bitDepth = iso.bitDepth ?: base.bitDepth,
                    channelCount = iso.channelCount ?: base.channelCount,
                )
            }
        }
        if (entry.isWav) return base

        val extracted = readMediaExtractorAudioTrack(uri, directFile) ?: return base
        val resolvedMime = when {
            extracted.mimeType == null -> base.mimeType
            base.mimeType.isNullOrBlank() || base.mimeType.substringBefore(';').trim().lowercase() in CONTAINER_MIMES ->
                extracted.mimeType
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
        val ext = entry.displayName.substringAfterLast('.', "").lowercase()
        if (ext in ISO_EXTENSIONS) return true
        val baseMime = mimeType?.substringBefore(';')?.trim()?.lowercase()
        return baseMime in CONTAINER_MIMES
    }

    private fun readIsoAudioTrack(uri: Uri, directFile: File?): LocalIsoAudioTrackSummary? {
        if (directFile != null) {
            return runCatching {
                FileInputStream(directFile).use { fis ->
                    LocalIsoAudioTrackReader.read(fis.channel, 0L, fis.channel.size())
                }
            }.getOrNull()
        }
        if (uri.scheme == "content") {
            return runCatching {
                context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { afd ->
                    afd.createInputStream().use { fis ->
                        val length = afd.declaredLength.takeIf { it >= 0L }
                            ?: (fis.channel.size() - afd.startOffset)
                        LocalIsoAudioTrackReader.read(fis.channel, afd.startOffset, length)
                    }
                }
            }.getOrNull()
        }
        return null
    }

    private data class ExtractedAudioTrackProperties(
        val mimeType: String?,
        val bitRateKbps: Int?,
        val sampleRateHz: Int?,
        val bitDepth: Int?,
        val channelCount: Int?,
    )

    private fun readMediaExtractorAudioTrack(uri: Uri, directFile: File?): ExtractedAudioTrackProperties? {
        val extractor = MediaExtractor()
        return try {
            if (directFile != null) {
                extractor.setDataSource(directFile.absolutePath)
            } else {
                extractor.setDataSource(context, uri, null)
            }
            for (index in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(index)
                val mime = format.getString(MediaFormat.KEY_MIME)?.takeIf { it.startsWith("audio/", ignoreCase = true) }
                    ?: continue
                val bitRateBps = runCatching { format.getInteger(MediaFormat.KEY_BIT_RATE) }
                    .getOrNull()
                    ?.takeIf { it > 0 }
                    ?.toLong()
                val sampleRate = runCatching { format.getInteger(MediaFormat.KEY_SAMPLE_RATE) }
                    .getOrNull()
                    ?.takeIf { it > 0 }
                val channelCount = runCatching { format.getInteger(MediaFormat.KEY_CHANNEL_COUNT) }
                    .getOrNull()
                    ?.takeIf { it > 0 }
                val bitDepth = runCatching { format.getInteger(MediaFormat.KEY_PCM_ENCODING) }
                    .getOrNull()
                    ?.let(::pcmEncodingBitDepth)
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

    private fun readEmbeddedContainerLyrics(uri: Uri, directFile: File?): String? {
        if (directFile != null) return EmbeddedAudioLyricsExtractor.read(directFile)
        if (uri.scheme == "content") {
            var seekableAttempted = false
            val seekableResult = runCatching {
                context.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                    FileInputStream(pfd.fileDescriptor).use { fis ->
                        val channel = fis.channel
                        if (channel.size() > 0L) {
                            seekableAttempted = true
                            EmbeddedAudioLyricsExtractor.read(channel)
                        } else {
                            null
                        }
                    }
                }
            }.getOrNull()
            if (seekableAttempted) return seekableResult
        }
        return runCatching {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                EmbeddedAudioLyricsExtractor.read(stream)
            }
        }.getOrNull()
    }

    private fun readEmbeddedContainerCopyright(
        uri: Uri,
        directFile: File?,
        tagEncoding: String,
    ): String? {
        if (directFile != null) return LocalContainerCopyrightReader.read(directFile, tagEncoding)
        if (uri.scheme == "content") {
            var seekableAttempted = false
            val seekableResult = runCatching {
                context.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                    FileInputStream(pfd.fileDescriptor).use { fis ->
                        val channel = fis.channel
                        if (channel.size() > 0L) {
                            seekableAttempted = true
                            LocalContainerCopyrightReader.read(channel, tagEncoding)
                        } else {
                            null
                        }
                    }
                }
            }.getOrNull()
            if (seekableAttempted) return seekableResult
        }
        return runCatching {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                LocalContainerCopyrightReader.read(stream, tagEncoding)
            }
        }.getOrNull()
    }

    private fun readWavTags(uri: Uri, directFile: File?, tagEncoding: String): WavTagMetadata? {
        if (directFile != null) return WavRiffTagReader.read(directFile, tagEncoding)
        if (uri.scheme == "content") {
            var seekableAttempted = false
            val seekableResult = runCatching {
                context.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                    FileInputStream(pfd.fileDescriptor).use { fis ->
                        val channel = fis.channel
                        if (channel.size() > 0L) {
                            seekableAttempted = true
                            WavRiffTagReader.read(channel, tagEncoding)
                        } else {
                            null
                        }
                    }
                }
            }.getOrNull()
            if (seekableAttempted) return seekableResult
        }
        return runCatching {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                WavRiffTagReader.read(stream, tagEncoding)
            }
        }.getOrNull()
    }

    private companion object {
        val ISO_EXTENSIONS = setOf("m4a", "mp4", "m4b", "alac")
        val CONTAINER_MIMES = setOf("audio/mp4", "video/mp4", "application/mp4", "audio/m4a", "audio/x-m4a")
    }
}
