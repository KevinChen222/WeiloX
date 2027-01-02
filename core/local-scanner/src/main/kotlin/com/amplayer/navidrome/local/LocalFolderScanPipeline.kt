package com.amplayer.navidrome.local

import com.amplayer.navidrome.core.database.LocalPlaylistMember
import com.amplayer.navidrome.core.database.LocalRootScanIndexSnapshot
import com.amplayer.navidrome.core.database.LocalScanIndexDelta
import com.amplayer.navidrome.core.model.PlaylistWithSongs
import com.amplayer.navidrome.core.model.ServerId
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** A listed audio file or sidecar could not be opened. Do not publish this root's partial build. */
internal class LocalScanReadException(uri: String) : java.io.IOException("Cannot read $uri")

/** A per-server scan pipeline. The manager serializes calls and supplies Android I/O and Room. */
internal class LocalFolderScanPipeline(private val workers: LocalScanWorkers) {
    private val audioCache = LocalScanCache<AudioReadStamp, LocalAudioFileMetadata>()
    private val sidecarCache = LocalScanCache<LocalLibrarySidecar.DecodeStamp, ParsedLibrarySidecar>()
    private var hydratedFromStore: Boolean = false
    private var published: PublishedScan? = null

    suspend fun scan(
        serverId: ServerId,
        revision: LocalScanRevision,
        force: Boolean,
        readAudio: (DiscoveredAudioFile, LocalScannerConfig) -> LocalAudioFileMetadata,
        readSidecar: (LocalLibrarySidecar, LocalScannerConfig) -> ParsedLibrarySidecar?,
        onExternalMembers: (String, List<LocalPlaylistMember>) -> Unit = { _, _ -> },
        publish: suspend (LocalLibraryBuildResult, List<PlaylistWithSongs>) -> Unit,
    ): LocalFolderScanSummary = scan(
        serverId = serverId,
        revision = revision,
        force = force,
        mode = LocalScanMode.INCREMENTAL,
        persistedIndex = null,
        configHash = "",
        revisionHash = "",
        hasUnknownStamps = false,
        readAudio = readAudio,
        readSidecar = readSidecar,
        onExternalMembers = onExternalMembers,
        publish = { built, playlists, _ -> publish(built, playlists) },
    )

    suspend fun scan(
        serverId: ServerId,
        revision: LocalScanRevision,
        force: Boolean,
        mode: LocalScanMode,
        persistedIndex: LocalRootScanIndexSnapshot?,
        configHash: String,
        revisionHash: String,
        hasUnknownStamps: Boolean,
        readAudio: (DiscoveredAudioFile, LocalScannerConfig) -> LocalAudioFileMetadata,
        readSidecar: (LocalLibrarySidecar, LocalScannerConfig) -> ParsedLibrarySidecar?,
        onExternalMembers: (String, List<LocalPlaylistMember>) -> Unit = { _, _ -> },
        publish: suspend (LocalLibraryBuildResult, List<PlaylistWithSongs>, LocalScanIndexDelta) -> Unit,
    ): LocalFolderScanSummary {
        val totalFiles = revision.audioFiles.size + revision.sidecarFiles.size
        val previous = published

        // 1. Warm in-memory fast path (no zero-stamp files, exact revision match).
        if (mode == LocalScanMode.INCREMENTAL && !force && !hasUnknownStamps && previous?.revision == revision) {
            return previous.summary.copy(
                changed = false,
                mode = mode,
                durationMs = 0L,
                parsedFiles = 0,
                skippedFiles = totalFiles,
                removedFiles = 0,
            )
        }

        // 2. Cold-start persistent snapshot fast path: 0 file opens, 0 parses, 0 Room writes.
        val rootSnapshot = persistedIndex?.rootSnapshot
        val folderUri = revision.folders.firstOrNull()?.uri
        if (mode == LocalScanMode.INCREMENTAL &&
            !force &&
            !hasUnknownStamps &&
            rootSnapshot != null &&
            !rootSnapshot.pendingReconnect &&
            rootSnapshot.lastScannedAtEpochMs != null &&
            configHash.isNotEmpty() &&
            revisionHash.isNotEmpty() &&
            rootSnapshot.configHash == configHash &&
            rootSnapshot.revisionHash == revisionHash &&
            (folderUri == null || rootSnapshot.uri == folderUri)
        ) {
            return LocalFolderScanSummary(
                songCount = persistedIndex.audioEntries.size,
                albumCount = 0,
                artistCount = 0,
                changed = false,
                mode = mode,
                durationMs = 0L,
                parsedFiles = 0,
                skippedFiles = totalFiles,
                removedFiles = 0,
            )
        }

        // 3. Hydrate in-memory caches from Room persistent index once on cold start.
        if (!hydratedFromStore && persistedIndex != null) {
            audioCache.hydrate(LocalScanLyricsAndDeltaSupport.hydrateAudioEntries(persistedIndex))
            sidecarCache.hydrate(LocalScanLyricsAndDeltaSupport.hydrateSidecarEntries(persistedIndex))
            hydratedFromStore = true
        }

        val (config, _, audioFiles, _, sidecarFiles) = revision
        val bypassCache = mode == LocalScanMode.FULL
        val audioInputs = audioFiles.map { it.cacheInput(config) }
        val audio = audioCache.refresh(audioInputs, workers, bypassCache = bypassCache) { index ->
            readAudio(audioFiles[index], config)
        }
        val physicalFiles = audioFiles.mapIndexed { index, entry ->
            entry.withCurrentLocation(checkNotNull(audio.values[index]))
        }
        val sidecarInputs = sidecarFiles.map { it.cacheInput(config) }
        val sidecars = sidecarCache.refresh(sidecarInputs, workers, bypassCache = bypassCache) { index ->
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
        val playlists = LocalPlaylistCatalog.build(
            serverId, playlistFiles, physicalFiles, built.songs, expansion, onExternalMembers,
        )
        currentCoroutineContext().ensureActive()

        val nowMs = System.currentTimeMillis()
        val mediaDelta = if (persistedIndex != null) {
            LocalScanLyricsAndDeltaSupport.buildMediaIndexDelta(
                persisted = persistedIndex,
                audioInputs = audioInputs,
                audioValues = audio.values,
                audioParsedIndices = audio.parsedIndices,
                sidecarInputs = sidecarInputs,
                sidecarValues = sidecars.values,
                sidecarParsedIndices = sidecars.parsedIndices,
                nowMs = nowMs,
            )
        } else {
            LocalScanIndexDelta()
        }

        val parsedFiles = audio.parsedCount + sidecars.parsedCount
        val skippedFiles = audio.skippedCount + sidecars.skippedCount
        val removedFiles = maxOf(
            audio.removedCount + sidecars.removedCount,
            mediaDelta.deleteAudioUris.size + mediaDelta.deleteSidecarUris.size,
        )

        // Single-file zero-stamp isolation: if re-reading unknown-stamp files yielded identical
        // catalog & lyrics as the previous published build, skip redundant Room publication.
        if (mode == LocalScanMode.INCREMENTAL &&
            !force &&
            hasUnknownStamps &&
            previous != null &&
            previous.revision == revision &&
            previous.built == built &&
            previous.playlists == playlists &&
            previous.lyrics == revision.lyrics &&
            mediaDelta.isEmpty
        ) {
            return previous.summary.copy(
                changed = false,
                mode = mode,
                parsedFiles = parsedFiles,
                skippedFiles = skippedFiles,
                removedFiles = removedFiles,
            )
        }

        // Publication can update Room and then fail while saving lyrics. Retry in that case.
        published = null
        publish(built, playlists, mediaDelta)
        val summary = LocalFolderScanSummary(
            songCount = built.songs.size,
            albumCount = built.albums.size,
            artistCount = built.artists.size,
            changed = true,
            mode = mode,
            parsedFiles = parsedFiles,
            skippedFiles = skippedFiles,
            removedFiles = removedFiles,
        )
        published = PublishedScan(revision, summary, built, playlists, revision.lyrics)
        return summary
    }

    private data class PublishedScan(
        val revision: LocalScanRevision,
        val summary: LocalFolderScanSummary,
        val built: LocalLibraryBuildResult,
        val playlists: List<PlaylistWithSongs>,
        val lyrics: Map<String, SidecarLyricsEntry>,
    )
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
