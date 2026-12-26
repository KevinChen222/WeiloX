package com.amplayer.navidrome.local

import com.amplayer.navidrome.core.database.LocalPlaylistMember
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.PlaylistWithSongs
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** A listed audio file or sidecar could not be opened. Do not publish this root's partial build. */
internal class LocalScanReadException(uri: String) : java.io.IOException("Cannot read $uri")

/** A per-server scan pipeline. The manager serializes calls and supplies Android I/O and Room. */
internal class LocalFolderScanPipeline(private val workers: LocalScanWorkers) {
    private val audioCache = LocalScanCache<AudioReadStamp, LocalAudioFileMetadata>()
    private val sidecarCache = LocalScanCache<LocalLibrarySidecar.DecodeStamp, ParsedLibrarySidecar>()
    private var published: PublishedScan? = null

    suspend fun scan(
        serverId: ServerId,
        revision: LocalScanRevision,
        force: Boolean,
        readAudio: (DiscoveredAudioFile, LocalScannerConfig) -> LocalAudioFileMetadata,
        readSidecar: (LocalLibrarySidecar, LocalScannerConfig) -> ParsedLibrarySidecar?,
        onExternalMembers: (String, List<LocalPlaylistMember>) -> Unit = { _, _ -> },
        publish: suspend (LocalLibraryBuildResult, List<PlaylistWithSongs>) -> Unit,
    ): LocalFolderScanSummary {
        val previous = published
        if (!force && previous?.revision == revision) return previous.summary.copy(changed = false)

        val (config, _, audioFiles, _, sidecarFiles) = revision
        val audio = audioCache.refresh(audioFiles.map { it.cacheInput(config) }, workers) { index ->
            readAudio(audioFiles[index], config)
        }
        val physicalFiles = audioFiles.mapIndexed { index, entry ->
            entry.withCurrentLocation(checkNotNull(audio.values[index]))
        }
        val sidecars = sidecarCache.refresh(sidecarFiles.map { it.cacheInput(config) }, workers) { index ->
            readSidecar(sidecarFiles[index], config)
        }
        val cueSheets = mutableListOf<LocalCueInput>()
        val playlistFiles = mutableListOf<LocalPlaylistFile>()
        val sacdInputs = mutableListOf<LocalSacdIsoInput>()
        for ((index, file) in sidecarFiles.withIndex()) {
            when (val parsed = sidecars.values[index]) {
                is ParsedLibrarySidecar.Cue -> cueSheets += LocalCueInput(
                    file.relativeKey, file.relativeDir, file.sourceFolderUri, parsed.sheet,
                )
                is ParsedLibrarySidecar.Playlist -> playlistFiles += LocalPlaylistFile(
                    file.uri, file.displayName, file.relativeDir, file.sourceFolderUri, parsed.entries,
                )
                is ParsedLibrarySidecar.SacdIso -> sacdInputs += LocalSacdIsoInput(
                    uriString = file.uri,
                    relativeKey = file.relativeKey,
                    relativeDir = file.relativeDir,
                    displayName = file.displayName,
                    parentFolderName = file.parentFolderName,
                    sourceFolderUri = file.sourceFolderUri,
                    sizeBytes = file.fileStamp.sizeBytes,
                    lastModifiedMs = file.fileStamp.lastModifiedMs,
                    folderCoverUri = file.folderCoverUri,
                    sidecarCoverUri = file.sidecarCoverUri,
                    disc = parsed.disc,
                )
                is ParsedLibrarySidecar.EncryptedSacdIso,
                ParsedLibrarySidecar.NonSacdIso,
                ParsedLibrarySidecar.TooLarge,
                null,
                -> Unit
            }
        }

        val embeddedCueSheets = if (config.parseCue) {
            physicalFiles.mapNotNull { file ->
                val embedded = file.embeddedCueSheet ?: return@mapNotNull null
                LocalCueInput(
                    relativeKey = "${file.relativeKey}#embedded-cue",
                    relativeDir = file.relativeDir,
                    sourceFolderUri = file.sourceFolderUri,
                    sheet = embedded,
                    isEmbedded = true,
                )
            }
        } else {
            emptyList()
        }
        val expansion = LocalCueExpander.expand(physicalFiles, cueSheets + embeddedCueSheets)
        val sacdExpansion = LocalSacdIsoExpander.expand(sacdInputs)
        val built = sacdExpansion.applyPlaybackPaths(
            expansion.applyPlaybackPaths(
                LocalAudioTagParser.buildLibrary(
                    serverId = serverId,
                    files = expansion.files + sacdExpansion.files,
                    config = config,
                ),
            ),
        )
        val playlists = LocalPlaylistCatalog.build(serverId, playlistFiles, physicalFiles, built.songs, expansion, onExternalMembers)
        currentCoroutineContext().ensureActive()
        // Publication can update Room and then fail while saving lyrics. Retry in that case.
        published = null
        publish(built, playlists)
        val summary = LocalFolderScanSummary(built.songs.size, built.albums.size, built.artists.size, changed = true)
        if (audio.reusable && sidecars.reusable) published = PublishedScan(revision, summary)
        return summary
    }

    private data class PublishedScan(val revision: LocalScanRevision, val summary: LocalFolderScanSummary)
}

internal data class LocalScanRevision(
    val config: LocalScannerConfig,
    val folders: List<LocalFolderEntry>,
    val audioFiles: List<DiscoveredAudioFile>,
    val lyrics: Map<String, SidecarLyricsEntry>,
    val sidecarFiles: List<LocalLibrarySidecar>,
)

internal data class AudioReadStamp(
    val file: LocalFileStamp,
    val mimeType: String?,
    val extension: String,
    val tagEncoding: String?,
)

internal data class DiscoveredAudioFile(
    val uriString: String,
    val relativeKey: String,
    val relativeDir: String,
    val displayName: String,
    val parentFolderName: String,
    val mimeType: String?,
    val sizeBytes: Long,
    val lastModifiedMs: Long,
    val folderCoverUri: String?,
    val sidecarCoverUri: String?,
    val sourceFolderUri: String,
) {
    val isWav: Boolean get() = WavRiffTagReader.isWavFile(displayName, mimeType)
    val isMp3: Boolean get() = LocalLegacyTagReader.isMp3File(displayName, mimeType)
    val isDsd: Boolean
        get() = displayName.substringAfterLast('.', "").lowercase() in setOf("dsf", "dff")
    val isApeOrWavPack: Boolean
        get() = displayName.substringAfterLast('.', "").lowercase() in setOf("ape", "wv")

    fun cacheInput(config: LocalScannerConfig) = LocalScanCache.Input(
        key = uriString,
        stamp = LocalFileStamp(sizeBytes, lastModifiedMs).takeIfKnown()?.let {
            AudioReadStamp(
                file = it,
                mimeType = mimeType,
                extension = displayName.substringAfterLast('.', "").lowercase(),
                tagEncoding = config.tagEncoding.takeIf { isWav || isMp3 || isDsd },
            )
        },
    )

    fun withCurrentLocation(metadata: LocalAudioFileMetadata) = metadata.copy(
        relativeKey = relativeKey,
        relativeDir = relativeDir,
        displayName = displayName,
        parentFolderName = parentFolderName,
        folderCoverUri = folderCoverUri,
        sidecarCoverUri = sidecarCoverUri,
        sourceFolderUri = sourceFolderUri,
    )
}

internal data class SidecarLyricsEntry(val uriString: String, val sizeBytes: Long, val lastModifiedMs: Long)
