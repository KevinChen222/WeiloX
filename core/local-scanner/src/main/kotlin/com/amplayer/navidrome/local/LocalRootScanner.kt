package com.amplayer.navidrome.local

import com.amplayer.navidrome.core.database.LocalCatalogRoot
import com.amplayer.navidrome.core.database.LocalPlaylistMember
import com.amplayer.navidrome.core.database.LocalRootCatalog
import com.amplayer.navidrome.core.database.LocalRootPlaylist
import com.amplayer.navidrome.core.database.LocalRootScanIndexSnapshot
import com.amplayer.navidrome.core.database.LocalRootSnapshotStatus
import com.amplayer.navidrome.core.database.LocalScanIndexDelta
import com.amplayer.navidrome.core.model.ServerId

/** Builds and publishes one root. Unreadable snapshots never reach the catalog writer. */
internal class LocalRootScanner(
    workers: LocalScanWorkers,
    private val enumerate: suspend (LocalFolderEntry, Boolean) -> LocalFolderDiscovery.DiscoveredFolder?,
    private val readAudio: (DiscoveredAudioFile, LocalScannerConfig) -> LocalAudioFileMetadata,
    private val readSidecar: (LocalLibrarySidecar, LocalScannerConfig) -> ParsedLibrarySidecar?,
) {
    private val pipeline = LocalFolderScanPipeline(workers)
    var externalPlaylists: List<LocalRootPlaylist> = emptyList()
        private set

    suspend fun scan(
        serverId: ServerId,
        folder: LocalFolderEntry,
        config: LocalScannerConfig,
        force: Boolean,
        publish: suspend (LocalRootCatalog, LocalLibraryBuildResult, Map<String, SidecarLyricsEntry>) -> Unit,
    ): LocalFolderScanSummary? = scan(
        serverId = serverId,
        folder = folder,
        config = config,
        force = force,
        mode = LocalScanMode.INCREMENTAL,
        persistedIndex = null,
        publish = { catalog, built, lyrics, _ -> publish(catalog, built, lyrics) },
    )

    suspend fun scan(
        serverId: ServerId,
        folder: LocalFolderEntry,
        config: LocalScannerConfig,
        force: Boolean,
        mode: LocalScanMode,
        persistedIndex: LocalRootScanIndexSnapshot?,
        publish: suspend (
            LocalRootCatalog,
            LocalLibraryBuildResult,
            Map<String, SidecarLyricsEntry>,
            LocalScanIndexDelta,
        ) -> Unit,
    ): LocalFolderScanSummary? {
        val discovered = enumerate(folder, config.parseCue) ?: return null
        val revision = LocalScanRevision(
            config, listOf(folder), discovered.audioFiles, discovered.sidecarLyricsByAudioUri, discovered.librarySidecars,
        )
        val configHash = LocalScanFingerprints.configHash(config)
        val revisionHash = LocalScanFingerprints.revisionHash(folder, discovered)
        val hasUnknownStamps = LocalScanFingerprints.hasUnknownStamps(discovered)
        return try {
            val externalMembers = mutableMapOf<String, List<LocalPlaylistMember>>()
            pipeline.scan(
                serverId = serverId,
                revision = revision,
                force = force,
                mode = mode,
                persistedIndex = persistedIndex,
                configHash = configHash,
                revisionHash = revisionHash,
                hasUnknownStamps = hasUnknownStamps,
                readAudio = readAudio,
                readSidecar = { file, rules -> readSidecar(file, rules) ?: throw LocalScanReadException(file.uri) },
                onExternalMembers = { id, members -> externalMembers[id] = members },
            ) { built, playlists, mediaDelta ->
                val sidecars = discovered.librarySidecars.associateBy { LocalPlaylistCatalog.playlistId(it.uri) }
                val indexedPlaylists = playlists.map { value ->
                    val legacyId = value.playlist.id
                    val id = LocalPlaylistCatalog.playlistId(sidecars.getValue(legacyId).relativeKey)
                    LocalRootPlaylist(
                        value.copy(playlist = value.playlist.copy(id = id)), legacyId, externalMembers[legacyId].orEmpty(),
                    )
                }
                val catalog = LocalRootCatalog(
                    songs = built.songs,
                    albums = built.albums,
                    playlists = indexedPlaylists,
                    configHash = configHash,
                    revisionHash = revisionHash,
                )
                publish(catalog, built, discovered.sidecarLyricsByAudioUri, mediaDelta)
                externalPlaylists = indexedPlaylists.filter { it.members.isNotEmpty() }
            }
        } catch (_: LocalScanReadException) {
            null
        }
    }
}

internal fun LocalFolderEntry.catalogRoot() = LocalCatalogRoot(rootId, uri, enabled, displayName)

internal fun LocalFolderEntry.scanStats(previous: LocalRootSnapshotStatus?, scanning: Boolean = false) = LocalFolderStats(
    uri = uri,
    displayName = displayName,
    subtitlePath = LocalFolderManifestCodec.formatSingleFolderPath(uri),
    enabled = enabled,
    songCount = if (enabled) previous?.songCount ?: 0 else 0,
    status = when {
        !enabled -> LocalFolderScanStatus.DISABLED
        scanning -> LocalFolderScanStatus.SCANNING
        previous?.pendingReconnect == true -> LocalFolderScanStatus.PENDING_RECONNECT
        previous?.lastScannedAtEpochMs != null -> LocalFolderScanStatus.READY
        else -> LocalFolderScanStatus.IDLE
    },
    lastScannedAtEpochMs = previous?.lastScannedAtEpochMs,
    rootId = rootId,
)
