package com.amplayer.navidrome.ui.browse

import androidx.compose.runtime.compositionLocalOf
import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.database.LibraryDirectorySection
import com.amplayer.navidrome.core.database.LibraryRepository
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.source.SourceCapabilities
import com.amplayer.navidrome.core.source.SourceRegistry

/**
 * Capability gate for Room catalog mirroring and observation.
 *
 * Ordinary streaming plugins (`supportsFullCatalogSync == false`) must remain 0 Room writes and
 * 0 Room catalog observations; only Local Folder, legacy Subsonic, and plugins declaring
 * `supportsFullCatalogSync == true` mirror and observe Room catalog tables.
 */
internal fun ServerConfig.usesRoomCatalogMirror(
    sourceRegistry: SourceRegistry? = null,
    pluginCapabilities: SourceCapabilities? = null,
): Boolean = when {
    isLocalFolder -> true
    !isPlugin -> true
    else -> (sourceRegistry?.capabilitiesFor(id) ?: pluginCapabilities)?.supportsFullCatalogSync == true
}

internal fun ServerConfig.supportsRemoteFullCatalogSync(
    sourceRegistry: SourceRegistry? = null,
    pluginCapabilities: SourceCapabilities? = null,
): Boolean = !isLocalFolder && usesRoomCatalogMirror(sourceRegistry, pluginCapabilities)

internal fun ServerId.usesRoomCatalogMirror(
    sourceRegistry: SourceRegistry? = null,
    pluginCapabilities: SourceCapabilities? = null,
): Boolean = when {
    isLocalFolderId -> true
    !isPluginId -> true
    else -> (sourceRegistry?.capabilitiesFor(this) ?: pluginCapabilities)?.supportsFullCatalogSync == true
}

internal fun ServerConfig.supportsOfflineDownload(
    sourceRegistry: SourceRegistry? = null,
    pluginCapabilities: SourceCapabilities? = null,
): Boolean = when {
    isLocalFolder -> false
    !isPlugin -> true
    else -> (sourceRegistry?.capabilitiesFor(id) ?: pluginCapabilities)?.supportsDownload == true
}

/**
 * Mirrors directory metadata (music folders, genres, playlists, starred, artists) into Room for
 * remote sources with `supportsFullCatalogSync == true` so library tabs populate full catalogs.
 */
internal suspend fun syncRemoteCatalogDirectoryMetadata(
    libraryRepository: LibraryRepository,
    serverId: ServerId,
    musicFolderId: String?,
    force: Boolean,
    isCurrent: () -> Boolean,
) {
    if (!isCurrent()) return
    runSuspendCatching {
        if (force) {
            libraryRepository.refreshMusicFolders(serverId)
        } else {
            libraryRepository.refreshDirectoryIfStale(serverId, LibraryDirectorySection.MUSIC_FOLDERS, musicFolderId)
        }
    }
    if (!isCurrent()) return
    runSuspendCatching {
        if (force) {
            libraryRepository.refreshGenres(serverId)
        } else {
            libraryRepository.refreshDirectoryIfStale(serverId, LibraryDirectorySection.GENRES, musicFolderId)
        }
    }
    if (!isCurrent()) return
    runSuspendCatching {
        if (force) {
            libraryRepository.refreshPlaylists(serverId)
        } else {
            libraryRepository.refreshDirectoryIfStale(serverId, LibraryDirectorySection.PLAYLISTS, musicFolderId)
        }
    }
    if (!isCurrent()) return
    runSuspendCatching {
        libraryRepository.reconcileStarred(serverId, musicFolderId, afterQueueDrain = force)
    }
    if (!isCurrent()) return
    runSuspendCatching {
        if (force) {
            libraryRepository.refreshArtists(serverId, musicFolderId)
        } else {
            libraryRepository.refreshDirectoryIfStale(serverId, LibraryDirectorySection.ARTISTS, musicFolderId)
        }
    }
}

internal val LocalActiveSourceSupportsDownload = compositionLocalOf { true }
