package com.amplayer.navidrome.local

import android.content.Context
import android.net.Uri
import com.amplayer.navidrome.core.mediacontainer.SacdAreaType
import com.amplayer.navidrome.core.mediacontainer.SacdIsoDiscInfo
import com.amplayer.navidrome.core.mediacontainer.SacdIsoParser
import com.amplayer.navidrome.core.mediacontainer.SacdIsoPlaybackPath
import java.io.File
import java.io.FileInputStream
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CancellationException

internal data class LocalSacdIsoInput(
    val uriString: String,
    val relativeKey: String,
    val relativeDir: String,
    val displayName: String,
    val parentFolderName: String?,
    val sourceFolderUri: String?,
    val sizeBytes: Long,
    val lastModifiedMs: Long,
    val folderCoverUri: String?,
    val sidecarCoverUri: String?,
    val disc: SacdIsoDiscInfo,
)

class LocalSacdIsoExpansion internal constructor(
    val files: List<LocalAudioFileMetadata>,
    private val playbackPathsBySongId: Map<String, String>,
) {
    /** Attaches `local-sacd:v1:...` virtual track playback URIs after tag normalization. */
    fun applyPlaybackPaths(built: LocalLibraryBuildResult): LocalLibraryBuildResult {
        if (playbackPathsBySongId.isEmpty()) return built
        return built.copy(
            songs = built.songs.map { song ->
                playbackPathsBySongId[song.id]?.let { song.copy(path = it) } ?: song
            }.toImmutableList(),
        )
    }
}

/**
 * Discovers and expands unencrypted Scarlet Book SACD `.iso` images into virtual DSD64 tracks
 * (matching [LocalCueExpander]'s virtual sub-track architecture).
 *
 * Non-SACD `.iso` files are skipped in `< 1 ms` via LSN-510 header seek, and encrypted SACD ISOs
 * are refused without emitting broken entries.
 */
object LocalSacdIsoExpander {

    const val MIME_SACD_DSD: String = "audio/dsd; codecs=sacd-dsd"
    const val MIME_SACD_DST: String = "audio/dsd; codecs=sacd-dst"
    const val BADGE_STEREO: String = "SACD Stereo"
    const val BADGE_MULTICHANNEL: String = "SACD Multi-Ch"

    internal fun readSidecar(context: Context, uriString: String): ParsedLibrarySidecar? {
        val directFile = resolveDirectFile(uriString)
        if (directFile != null) {
            return readDirectFile(directFile)
        }
        if (!uriString.startsWith("content://")) return null
        val uri = runCatching { Uri.parse(uriString) }.getOrNull() ?: return null
        return try {
            context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { afd ->
                afd.createInputStream().use { fis ->
                    val channel = fis.channel
                    val slice = resolveLogicalFileSlice(
                        startOffset = afd.startOffset,
                        declaredLength = afd.declaredLength,
                        physicalSize = channel.size(),
                    ) ?: return ParsedLibrarySidecar.NonSacdIso
                    classifyParsedDisc(SacdIsoParser.parse(channel, slice.startOffset, slice.length))
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            null
        }
    }

    internal fun readDirectFileSidecar(uriString: String): ParsedLibrarySidecar? {
        val directFile = resolveDirectFile(uriString) ?: return null
        return readDirectFile(directFile)
    }

    private fun readDirectFile(file: File): ParsedLibrarySidecar? = try {
        if (!file.isFile || !file.canRead()) {
            null
        } else {
            FileInputStream(file).use { fis ->
                val channel = fis.channel
                classifyParsedDisc(SacdIsoParser.parse(channel, 0L, channel.size()))
            }
        }
    } catch (ce: CancellationException) {
        throw ce
    } catch (_: Exception) {
        null
    }

    private fun classifyParsedDisc(disc: SacdIsoDiscInfo?): ParsedLibrarySidecar = when {
        disc == null -> ParsedLibrarySidecar.NonSacdIso
        disc.isEncrypted -> ParsedLibrarySidecar.EncryptedSacdIso(disc.encryptionReason)
        disc.areas.none { it.tracks.isNotEmpty() } -> ParsedLibrarySidecar.NonSacdIso
        else -> ParsedLibrarySidecar.SacdIso(disc)
    }

    /**
     * Expands parsed unencrypted SACD discs into virtual [LocalAudioFileMetadata] tracks and
     * corresponding [SacdIsoPlaybackPath] URIs.
     *
     * Stereo 2ch is expanded first (default area); when both Stereo and Multi-Channel areas exist,
     * both areas are exposed as distinct virtual albums with `SACD Stereo` and `SACD Multi-Ch`
     * badges so listeners can choose either area cleanly.
     */
    internal fun expand(inputs: List<LocalSacdIsoInput>): LocalSacdIsoExpansion {
        if (inputs.isEmpty()) return LocalSacdIsoExpansion(emptyList(), emptyMap())
        val virtual = mutableListOf<LocalAudioFileMetadata>()
        val playbackPaths = mutableMapOf<String, String>()

        for (input in inputs.sortedBy { it.relativeKey }) {
            val disc = input.disc
            if (disc.isEncrypted || disc.areas.isEmpty()) continue

            val fallbackName = LocalAudioTagParser.stripAudioExtension(input.displayName)
                .ifBlank { "SACD" }
            val baseAlbum = LocalAudioTagParser.sanitizeAlbumTag(disc.albumTitle)
                ?: LocalAudioTagParser.sanitizeAlbumTag(disc.discTitle)
                ?: LocalAudioTagParser.sanitizeAlbumTag(fallbackName)
                ?: fallbackName
            val baseAlbumArtist = LocalAudioTagParser.sanitizeTagText(disc.albumArtist)
                ?: LocalAudioTagParser.sanitizeTagText(disc.discArtist)
                ?: LocalAudioTagParser.defaultArtistName()
            val discArtist = LocalAudioTagParser.sanitizeTagText(disc.discArtist)
            val copyright = LocalAudioTagParser.sanitizeTagText(disc.discCopyright)
                ?: LocalAudioTagParser.sanitizeTagText(disc.albumCopyright)
            val publisher = LocalAudioTagParser.sanitizeTagText(disc.discPublisher)
                ?: LocalAudioTagParser.sanitizeTagText(disc.albumPublisher)
            val catalogNumber = LocalAudioTagParser.sanitizeTagText(disc.discCatalogNumber)
                ?: LocalAudioTagParser.sanitizeTagText(disc.albumCatalogNumber)
            val genre = LocalAudioTagParser.sanitizeTagText(disc.genre)
            val hasBothAreas = disc.stereoArea != null && disc.multichannelArea != null

            for (area in disc.areas) {
                if (area.tracks.isEmpty()) continue
                val areaBadge = if (area.areaType == SacdAreaType.STEREO) BADGE_STEREO else BADGE_MULTICHANNEL
                val areaAlbumTitle = if (hasBothAreas && area.areaType == SacdAreaType.MULTICHANNEL) {
                    "$baseAlbum (${area.areaType.badgeLabel})"
                } else {
                    baseAlbum
                }
                val virtualAlbumKey = "${input.relativeKey}#${area.areaType.code}"
                val virtualDir = "\u0000sacd/${input.relativeKey}/${area.areaType.code}"

                for (track in area.tracks) {
                    val key = "$virtualDir/${track.trackNumber}"
                    val id = LocalAudioTagParser.stableId("sg", key)
                    val mimeType = if (track.isDst) MIME_SACD_DST else MIME_SACD_DSD
                    val bitRateKbps = ((track.sampleRateHz.toLong() * track.channelCount.toLong()) / 1_000L)
                        .toInt()
                        .takeIf { it > 0 }
                    val trackTitle = LocalAudioTagParser.sanitizeTagText(track.title)
                        ?: "Track ${track.trackNumber}"
                    val trackArtist = LocalAudioTagParser.sanitizeTagText(track.performer)
                        ?: discArtist
                        ?: baseAlbumArtist
                    val composer = LocalAudioTagParser.sanitizeTagText(track.composer)
                        ?: LocalAudioTagParser.sanitizeTagText(track.songwriter)
                    val trackByteSize = (track.lengthLsn * disc.sectorSize.toLong()).coerceAtLeast(0L)

                    virtual += LocalAudioFileMetadata(
                        uriString = input.uriString,
                        relativeKey = key,
                        displayName = input.displayName,
                        parentFolderName = areaAlbumTitle,
                        sizeBytes = trackByteSize,
                        lastModifiedMs = input.lastModifiedMs,
                        title = trackTitle,
                        artist = trackArtist,
                        album = areaAlbumTitle,
                        albumArtist = baseAlbumArtist,
                        genre = genre,
                        year = disc.releaseYear,
                        trackNumber = track.trackNumber,
                        discNumber = disc.discSequenceNumber,
                        durationMs = track.durationMs,
                        bitRateKbps = bitRateKbps,
                        samplingRateHz = track.sampleRateHz,
                        mimeType = mimeType,
                        hasEmbeddedArtwork = false,
                        folderCoverUri = input.folderCoverUri,
                        relativeDir = virtualDir,
                        sidecarCoverUri = input.sidecarCoverUri,
                        sourceFolderUri = input.sourceFolderUri,
                        composer = composer,
                        virtualAlbumKey = virtualAlbumKey,
                        bitDepth = 1,
                        channelCount = track.channelCount,
                        copyright = copyright,
                        directoryPath = input.relativeDir,
                        recordLabel = publisher,
                        catalogNumber = catalogNumber,
                        releaseVersion = areaBadge,
                        cueFrameRate75Start = track.startTimeFrames75,
                    )
                    playbackPaths[id] = SacdIsoPlaybackPath(
                        sourceUri = input.uriString,
                        areaType = area.areaType,
                        trackNumber = track.trackNumber,
                        startLsn = track.startLsn,
                        lengthLsn = track.lengthLsn,
                        sectorSize = disc.sectorSize,
                        sectorDataOffset = disc.sectorDataOffset,
                        frameFormat = track.frameFormat,
                        channelCount = track.channelCount,
                        sampleRateHz = track.sampleRateHz,
                        durationMs = track.durationMs,
                        encrypted = disc.isEncrypted,
                    ).encode()
                }
            }
        }
        return LocalSacdIsoExpansion(virtual, playbackPaths)
    }
}
