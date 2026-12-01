package com.amplayer.navidrome.local

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import com.amplayer.navidrome.core.lyrics.provider.EmbeddedAudioLyricsExtractor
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
            val bitRateKbps = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)
                ?.toIntOrNull()
                ?.takeIf { it > 0 }
                ?.let { it / 1_000 }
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
                bitRateKbps = bitRateKbps,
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

        return when {
            entry.isWav -> {
                val wavTags = readWavTags(uri, directFile, tagEncoding)
                LocalAudioTagParser.applyWavTagFallback(baseMetadata, wavTags)
            }
            entry.isMp3 -> {
                val legacyTags = if (directFile != null) {
                    LocalLegacyTagReader.read(directFile, tagEncoding)
                } else {
                    LocalLegacyTagReader.read(context, uri, tagEncoding)
                }
                val applied = LocalLegacyTagReader.applyTo(baseMetadata, legacyTags)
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
                if (embedded != null) baseMetadata.copy(embeddedLyrics = embedded) else baseMetadata
            }
        }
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
}
