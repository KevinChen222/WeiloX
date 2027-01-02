package com.amplayer.navidrome.core.database.repository

import androidx.room.withTransaction
import com.amplayer.navidrome.core.database.AmPlayerDatabase
import com.amplayer.navidrome.core.database.LocalCatalogCounts
import com.amplayer.navidrome.core.database.LocalCatalogRoot
import com.amplayer.navidrome.core.database.LocalRootCatalog
import com.amplayer.navidrome.core.database.LocalRootPlaylist
import com.amplayer.navidrome.core.database.LocalRootSnapshotStatus
import com.amplayer.navidrome.core.database.SCANNED_PLAYLIST_PREFIX
import com.amplayer.navidrome.core.database.entity.LocalFolderNodeEntity
import com.amplayer.navidrome.core.database.entity.LocalRootEntryEntity
import com.amplayer.navidrome.core.database.entity.LocalRootEntryEntity.Companion.PLAYLIST
import com.amplayer.navidrome.core.database.entity.LocalRootEntryEntity.Companion.SONG
import com.amplayer.navidrome.core.database.entity.LocalRootSnapshotEntity
import com.amplayer.navidrome.core.database.mapper.toDomain
import com.amplayer.navidrome.core.model.LocalCuePlaybackPath
import com.amplayer.navidrome.core.model.ServerId
import java.net.URI

internal class RoomLocalRootCatalog(
    private val db: AmPlayerDatabase,
    private val runInTransaction: suspend (suspend () -> Unit) -> Unit = { block ->
        db.withTransaction { block() }
    },
    private val clockMs: () -> Long = System::currentTimeMillis,
) {
    private val dao = db.localRootDao()
    private val songs = db.songDao()
    private val albums = db.albumDao()
    private val playlists = db.playlistDao()
    private val folderBrowseDao = db.localFolderBrowseDao()
    private val scanIndexDao = db.localScanIndexDao()
    private val projection = LocalCatalogProjection(db)
    private val playlistLinks = RoomLocalPlaylistLinks(db)

    suspend fun statuses(serverId: ServerId, roots: List<LocalCatalogRoot>): List<LocalRootSnapshotStatus> {
        var result: List<LocalRootSnapshotStatus> = emptyList()
        runInTransaction {
            val server = serverId.value
            val snapshots = dao.snapshots(server).associateBy { it.rootId }
            val entries = dao.entries(server).filter { it.kind == SONG }
            val mapped = entries.mapTo(hashSetOf()) { it.itemId }
            val byRoot = entries.groupBy { it.rootId }
            val legacy = if (roots.any { snapshots[it.id]?.lastScannedAtEpochMs == null }) {
                songs.getAllByServer(server).filterNot { it.id in mapped }
            } else {
                emptyList()
            }
            result = roots.map { root ->
                val snapshot = snapshots[root.id]
                val legacyCount = if (snapshot?.lastScannedAtEpochMs == null) {
                    legacy.count { rootContains(root.uri, it.path) }
                } else {
                    0
                }
                LocalRootSnapshotStatus(
                    rootId = root.id,
                    songCount = byRoot[root.id].orEmpty().map { it.itemId }.distinct().size + legacyCount,
                    pendingReconnect = snapshot?.pendingReconnect == true,
                    lastScannedAtEpochMs = snapshot?.lastScannedAtEpochMs,
                    configHash = snapshot?.configHash.orEmpty(),
                    revisionHash = snapshot?.revisionHash.orEmpty(),
                )
            }
        }
        return result
    }

    suspend fun pending(serverId: ServerId, root: LocalCatalogRoot) = runInTransaction {
        require(serverId.isLocalFolderId && root.enabled)
        val server = serverId.value
        val snapshot = dao.snapshots(server).firstOrNull { it.rootId == root.id }
            ?: LocalRootSnapshotEntity(server, root.id, root.uri, false, null)
        if (!snapshot.pendingReconnect) dao.upsertSnapshot(snapshot.copy(pendingReconnect = true))
    }

    suspend fun publish(
        serverId: ServerId,
        root: LocalCatalogRoot,
        roots: List<LocalCatalogRoot>,
        catalog: LocalRootCatalog,
    ): Map<String, String> {
        var result: Map<String, String> = emptyMap()
        runInTransaction {
            require(serverId.isLocalFolderId && root.enabled && root in roots)
            require(catalog.songs.all { it.serverId == serverId } && catalog.albums.all { it.serverId == serverId })
            require(catalog.playlists.all {
                it.catalog.playlist.serverId == serverId && it.catalog.playlist.id.startsWith(SCANNED_PLAYLIST_PREFIX) &&
                    it.legacyId.startsWith(SCANNED_PLAYLIST_PREFIX)
            })
            val server = serverId.value
            val entries = dao.entries(server)
            val previous = entries.filter { it.rootId == root.id }
            val otherRoots = entries.filterNot { it.rootId == root.id }
            val byScanId = previous.associateBy { it.kind to it.scanId }
            val snapshots = dao.snapshots(server).associateBy { it.rootId }
            val existingSnapshot = snapshots[root.id]
            val priorUri = existingSnapshot?.uri ?: root.uri
            val oldSongs = dao.catalogSongs(server).map { it.toDomain() }
            val byId = oldSongs.associateBy { it.id }
            val byPath = oldSongs.filter { it.path != null }.groupBy { it.path }
            val mappedSongIds = entries.filter { it.kind == SONG }.mapTo(hashSetOf()) { it.itemId }
            val priorLegacy = oldSongs.filter { it.id !in mappedSongIds && rootContains(priorUri, it.path) }
            val legacyIds = priorLegacy.mapTo(hashSetOf()) { it.id }
            val exactIds = catalog.songs.mapNotNull { incoming ->
                byScanId[SONG to incoming.id]?.itemId ?: incoming.id.takeIf { it in legacyIds }
            }.toSet()
            val usedSongIds = hashSetOf<String>()
            val albumAliases = mutableMapOf<String, String>()
            val aliases = catalog.songs.associate { incoming ->
                val oldId = byScanId[SONG to incoming.id]?.itemId
                // Exact playback paths also deduplicate a file in overlapping direct roots.
                val old = oldId?.let(byId::get) ?: byId[incoming.id]?.takeIf { it.id in legacyIds }
                    ?: byPath[incoming.path]?.singleOrNull()?.takeUnless { it.id in exactIds || it.id in usedSongIds }
                val id = old?.id ?: incoming.id
                check(usedSongIds.add(id)) { "Ambiguous local song identity in root ${root.id}" }
                val oldAlbumId = old?.albumId
                val newAlbumId = incoming.albumId
                if (oldAlbumId?.startsWith("al-single-") == true && newAlbumId?.startsWith("al-single-") == true) {
                    albumAliases[newAlbumId] = oldAlbumId
                }
                incoming.id to id
            }
            val updated = catalog.songs.map { incoming ->
                val id = aliases.getValue(incoming.id)
                val old = byId[id]
                incoming.copy(
                    id = id,
                    albumId = albumAliases[incoming.albumId] ?: incoming.albumId,
                    isStarred = old?.isStarred ?: incoming.isStarred,
                    starredAtEpochMs = old?.starredAtEpochMs ?: incoming.starredAtEpochMs,
                    playCount = maxOf(old?.playCount ?: 0L, incoming.playCount),
                    playedAtEpochMs = listOfNotNull(old?.playedAtEpochMs, incoming.playedAtEpochMs).maxOrNull(),
                    userRating = old?.userRating ?: incoming.userRating,
                )
            }
            val suppliedAlbums = catalog.albums.associate { incoming ->
                val id = albumAliases[incoming.id] ?: incoming.id
                id to incoming.copy(id = id)
            }
            val incomingAlbums = catalog.albums.associateBy { it.id }
            val songEntries = catalog.songs.map { incoming ->
                val copyright = incomingAlbums[incoming.albumId]?.copyright
                LocalRootEntryEntity(server, root.id, SONG, incoming.id, aliases.getValue(incoming.id), copyright)
            }
            val ownedElsewhere = otherRoots.filter { it.kind == SONG }.mapTo(hashSetOf()) { it.itemId }
            val retained = usedSongIds + ownedElsewhere
            val removed = previous.filter { it.kind == SONG }.map { it.itemId }.toMutableSet()
            // During a rolling migration, only prune unclaimed paths exclusive to this verified root.
            priorLegacy.filter { song ->
                roots.none { it.id != root.id && rootContains(snapshots[it.id]?.uri ?: it.uri, song.path) }
            }.mapTo(removed) { it.id }
            removed.removeAll(retained)

            val updates = updated.filter { it != byId[it.id] }
            val changedIds = updates.mapTo(hashSetOf()) { it.id }
            val playlistIdsToUpdate = if (removed.isEmpty() && changedIds.isEmpty()) {
                emptyList()
            } else {
                (removed + changedIds).toList().chunked(BIND_LIMIT)
                    .flatMap { dao.playlistsReferencing(server, it) }.distinct()
            }
            if (updates.isNotEmpty()) {
                songs.persistSongs(serverId, updates)
            }
            removed.toList().chunked(BIND_LIMIT).forEach { dao.deleteSongs(server, it) }
            val currentSongs = oldSongs.filterNot { it.id in usedSongIds || it.id in removed } + updated
            playlistIdsToUpdate.chunked(BIND_LIMIT).forEach { dao.updatePlaylistSummaries(server, it) }

            val playlistEntries = playlistLinks.publish(server, root, catalog.playlists, byScanId, aliases, currentSongs)
            val keptPlaylists = (otherRoots + playlistEntries).filter { it.kind == PLAYLIST }.mapTo(hashSetOf()) { it.itemId }
            val removedPlaylistIds = previous.filter { it.kind == PLAYLIST && it.itemId !in keptPlaylists }.map { it.itemId }
            removedPlaylistIds.chunked(BIND_LIMIT).forEach { playlists.deleteRemoteByIds(server, it) }

            val desiredEntries = songEntries + playlistEntries
            val desiredByKey = desiredEntries.associateBy { it.kind to it.scanId }
            val entriesToUpsert = desiredEntries.filter { byScanId[it.kind to it.scanId] != it }
            val removedSongScanIds = previous.filter { it.kind == SONG && (SONG to it.scanId) !in desiredByKey }.map { it.scanId }
            val removedPlaylistScanIds = previous.filter { it.kind == PLAYLIST && (PLAYLIST to it.scanId) !in desiredByKey }.map { it.scanId }
            removedSongScanIds.chunked(BIND_LIMIT).forEach { dao.deleteEntriesByScanIds(server, root.id, SONG, it) }
            removedPlaylistScanIds.chunked(BIND_LIMIT).forEach { dao.deleteEntriesByScanIds(server, root.id, PLAYLIST, it) }
            entriesToUpsert.chunked(BIND_LIMIT).forEach { dao.upsertEntries(it) }

            val copyrightChangedSongIds = songEntries
                .filter { entry -> byScanId[SONG to entry.scanId]?.copyright != entry.copyright }
                .mapTo(hashSetOf()) { it.itemId }
            previous.filter { it.kind == SONG && (SONG to it.scanId) !in desiredByKey && it.copyright != null }
                .mapTo(copyrightChangedSongIds) { it.itemId }
            val copyrightAffectedAlbumIds = if (copyrightChangedSongIds.isEmpty()) {
                emptySet()
            } else {
                (oldSongs + updated).filter { it.id in copyrightChangedSongIds }.mapNotNullTo(hashSetOf()) { it.albumId }
            }

            val affectedSongs = oldSongs.filter { it.id in removed || it.id in changedIds } + updates
            val projectionChanged = projection.refresh(
                serverId = serverId,
                current = currentSongs,
                affected = affectedSongs,
                entries = otherRoots + songEntries,
                suppliedAlbums = suppliedAlbums,
                extraChangedAlbumIds = copyrightAffectedAlbumIds,
            )

            val nowMs = clockMs()
            val existingNodes = folderBrowseDao.getNodesForRoot(server, root.id).associateBy { it.relativePath }
            val desiredNodes = LocalFolderNodeBuilder.buildNodes(
                serverId = server,
                rootId = root.id,
                rootDisplayName = root.displayName,
                rootUri = root.uri,
                songs = updated,
                updatedAtEpochMs = nowMs,
            )
            val desiredNodePaths = desiredNodes.mapTo(hashSetOf()) { it.relativePath }
            val removedNodePaths = existingNodes.keys.filter { it !in desiredNodePaths }
            val nodesToUpsert = desiredNodes.filter { existingNodes[it.relativePath]?.sameStructureAs(it) != true }
            removedNodePaths.chunked(BIND_LIMIT).forEach { folderBrowseDao.deleteNodesByPaths(server, root.id, it) }
            nodesToUpsert.chunked(BIND_LIMIT).forEach { folderBrowseDao.upsertNodes(it) }

            val catalogChanged = updates.isNotEmpty() ||
                removed.isNotEmpty() ||
                removedPlaylistIds.isNotEmpty() ||
                entriesToUpsert.isNotEmpty() ||
                removedSongScanIds.isNotEmpty() ||
                removedPlaylistScanIds.isNotEmpty() ||
                nodesToUpsert.isNotEmpty() ||
                removedNodePaths.isNotEmpty() ||
                projectionChanged
            val effectiveConfigHash = catalog.configHash.ifEmpty { existingSnapshot?.configHash.orEmpty() }
            val effectiveRevisionHash = catalog.revisionHash.ifEmpty { existingSnapshot?.revisionHash.orEmpty() }
            val nextLastScanned = if (catalogChanged || existingSnapshot?.lastScannedAtEpochMs == null || existingSnapshot.pendingReconnect) {
                nowMs
            } else {
                existingSnapshot.lastScannedAtEpochMs
            }
            val nextSnapshot = LocalRootSnapshotEntity(
                serverId = server,
                rootId = root.id,
                uri = root.uri,
                pendingReconnect = false,
                lastScannedAtEpochMs = nextLastScanned,
                configHash = effectiveConfigHash,
                revisionHash = effectiveRevisionHash,
            )
            if (existingSnapshot != nextSnapshot) {
                dao.upsertSnapshot(nextSnapshot)
            }
            result = aliases
        }
        return result
    }

    suspend fun refreshPlaylistLinks(serverId: ServerId, root: LocalCatalogRoot, catalogs: List<LocalRootPlaylist>) {
        require(serverId.isLocalFolderId && root.enabled)
        if (catalogs.isEmpty()) return
        runInTransaction {
            val server = serverId.value
            val snapshot = dao.snapshots(server).singleOrNull { it.rootId == root.id }
            if (snapshot?.uri != root.uri || snapshot.pendingReconnect) return@runInTransaction
            val entries = dao.entries(server).filter { it.rootId == root.id }
            playlistLinks.refresh(server, catalogs, entries, dao.catalogSongs(server).map { it.toDomain() })
        }
    }

    suspend fun reconcile(serverId: ServerId, roots: List<LocalCatalogRoot>): Boolean {
        require(serverId.isLocalFolderId)
        val server = serverId.value
        val enabled = roots.filter { it.enabled }.mapTo(hashSetOf()) { it.id }
        var changed = false
        for (snapshot in dao.snapshots(server).filterNot { it.rootId in enabled }) {
            var rootChanged = false
            runInTransaction {
                val entries = dao.entries(server)
                val removed = entries.filter { it.rootId == snapshot.rootId }
                val remaining = entries.filterNot { it.rootId == snapshot.rootId }
                val keep = remaining.groupBy({ it.kind }, { it.itemId }).mapValues { it.value.toHashSet() }
                val songIds = removed.filter { it.kind == SONG && it.itemId !in keep[SONG].orEmpty() }
                    .mapTo(hashSetOf()) { it.itemId }
                val playlistIds = removed.filter { it.kind == PLAYLIST && it.itemId !in keep[PLAYLIST].orEmpty() }
                    .map { it.itemId }
                if (songIds.isNotEmpty()) {
                    val affectedPlaylists = songIds.toList().chunked(BIND_LIMIT)
                        .flatMap { dao.playlistsReferencing(server, it) }.distinct()
                    val previous = dao.catalogSongs(server).map { it.toDomain() }
                    songIds.toList().chunked(BIND_LIMIT).forEach { dao.deleteSongs(server, it) }
                    affectedPlaylists.chunked(BIND_LIMIT).forEach { dao.updatePlaylistSummaries(server, it) }
                    projection.refresh(
                        serverId = serverId,
                        current = previous.filterNot { it.id in songIds },
                        affected = previous.filter { it.id in songIds },
                        entries = remaining,
                    )
                }
                playlistIds.chunked(BIND_LIMIT).forEach { playlists.deleteRemoteByIds(server, it) }
                folderBrowseDao.deleteNodesForRoot(server, snapshot.rootId)
                scanIndexDao.deleteAllForRoot(server, snapshot.rootId)
                dao.deleteEntries(server, snapshot.rootId)
                dao.deleteSnapshot(server, snapshot.rootId)
                rootChanged = songIds.isNotEmpty() || playlistIds.isNotEmpty()
            }
            changed = rootChanged || changed
        }
        return changed
    }

    suspend fun counts(serverId: ServerId): LocalCatalogCounts {
        var result = LocalCatalogCounts(0, 0, 0)
        runInTransaction {
            val server = serverId.value
            result = LocalCatalogCounts(songs.countByServer(server), albums.countByServer(server), dao.countArtists(server))
        }
        return result
    }
}

private fun LocalFolderNodeEntity.sameStructureAs(other: LocalFolderNodeEntity): Boolean =
    serverId == other.serverId &&
        rootId == other.rootId &&
        relativePath == other.relativePath &&
        parentPath == other.parentPath &&
        name == other.name &&
        songCount == other.songCount &&
        subfolderCount == other.subfolderCount &&
        coverSongId == other.coverSongId

private const val BIND_LIMIT = 900

/** SAF document URIs carry the tree grant, while direct roots use decoded, segment-bounded paths. */
internal fun rootContains(rootUri: String, playbackPath: String?): Boolean {
    val source = LocalCuePlaybackPath.sourceUri(playbackPath) ?: return false
    if (rootUri.startsWith("content://")) {
        val tree = runCatching { URI(rootUri) }.getOrNull() ?: return false
        val document = runCatching { URI(source) }.getOrNull() ?: return false
        val treeId = tree.rawPath?.split('/')?.takeIf { it.getOrNull(1) == "tree" }?.getOrNull(2) ?: return false
        val documentTreeId = document.rawPath?.split('/')?.takeIf { it.getOrNull(1) == "tree" }?.getOrNull(2)
        return tree.scheme == document.scheme && tree.authority == document.authority &&
            URI("/$treeId").path == documentTreeId?.let { URI("/$it").path }
    }
    val root = directLocalPath(rootUri)?.trimEnd('/') ?: return false
    return directLocalPath(source)?.startsWith("$root/") == true
}

internal fun directLocalPath(raw: String): String? = runCatching {
    when {
        raw.startsWith('/') -> java.io.File(raw).toPath().normalize().toString()
        raw.startsWith("file:", ignoreCase = true) -> {
            val uri = URI(raw)
            if (!uri.authority.isNullOrEmpty() && !uri.authority.equals("localhost", ignoreCase = true)) return null
            uri.path?.takeIf { it.startsWith('/') }?.let { java.io.File(it).toPath().normalize().toString() }
        }
        else -> null
    }
}.getOrNull()
