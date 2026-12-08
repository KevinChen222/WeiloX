package com.amplayer.navidrome.core.database.repository

import androidx.room.withTransaction
import com.amplayer.navidrome.core.database.AmPlayerDatabase
import com.amplayer.navidrome.core.database.LocalCatalogCounts
import com.amplayer.navidrome.core.database.LocalCatalogRoot
import com.amplayer.navidrome.core.database.LocalRootCatalog
import com.amplayer.navidrome.core.database.LocalRootPlaylist
import com.amplayer.navidrome.core.database.LocalRootSnapshotStatus
import com.amplayer.navidrome.core.database.SCANNED_PLAYLIST_PREFIX
import com.amplayer.navidrome.core.database.entity.LocalRootEntryEntity
import com.amplayer.navidrome.core.database.entity.LocalRootEntryEntity.Companion.PLAYLIST
import com.amplayer.navidrome.core.database.entity.LocalRootEntryEntity.Companion.SONG
import com.amplayer.navidrome.core.database.entity.LocalRootSnapshotEntity
import com.amplayer.navidrome.core.database.mapper.toArtistCrossRefs
import com.amplayer.navidrome.core.database.mapper.toDomain
import com.amplayer.navidrome.core.database.mapper.toEntity
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.Genre
import com.amplayer.navidrome.core.model.LocalCuePlaybackPath
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import java.net.URI
import kotlinx.collections.immutable.toImmutableList

internal class RoomLocalRootCatalog(private val db: AmPlayerDatabase) {
    private val dao = db.localRootDao()
    private val songs = db.songDao()
    private val albums = db.albumDao()
    private val playlists = db.playlistDao()
    private val folderBrowseDao = db.localFolderBrowseDao()
    private val projection = LocalCatalogProjection(db)
    private val playlistLinks = RoomLocalPlaylistLinks(db)

    suspend fun statuses(serverId: ServerId, roots: List<LocalCatalogRoot>): List<LocalRootSnapshotStatus> =
        db.withTransaction {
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
            roots.map { root ->
                val snapshot = snapshots[root.id]
                val legacyCount = if (snapshot?.lastScannedAtEpochMs == null) {
                    legacy.count { rootContains(root.uri, it.path) }
                } else {
                    0
                }
                LocalRootSnapshotStatus(
                    root.id, byRoot[root.id].orEmpty().map { it.itemId }.distinct().size + legacyCount,
                    snapshot?.pendingReconnect == true, snapshot?.lastScannedAtEpochMs,
                )
            }
        }

    suspend fun pending(serverId: ServerId, root: LocalCatalogRoot) = db.withTransaction {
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
    ): Map<String, String> = db.withTransaction {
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
        val priorUri = snapshots[root.id]?.uri ?: root.uri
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
                playCount = maxOf(old?.playCount ?: 0, incoming.playCount),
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
        val playlistIdsToUpdate = (removed + changedIds).toList().chunked(BIND_LIMIT)
            .flatMap { dao.playlistsReferencing(server, it) }.distinct()
        songs.persistSongs(serverId, updates)
        removed.toList().chunked(BIND_LIMIT).forEach { dao.deleteSongs(server, it) }
        val currentSongs = oldSongs.filterNot { it.id in usedSongIds || it.id in removed } + updated
        playlistIdsToUpdate.chunked(BIND_LIMIT).forEach { dao.updatePlaylistSummaries(server, it) }

        val playlistEntries = playlistLinks.publish(server, root, catalog.playlists, byScanId, aliases, currentSongs)
        val keptPlaylists = (otherRoots + playlistEntries).filter { it.kind == PLAYLIST }.mapTo(hashSetOf()) { it.itemId }
        previous.filter { it.kind == PLAYLIST && it.itemId !in keptPlaylists }.map { it.itemId }
            .chunked(BIND_LIMIT).forEach { playlists.deleteRemoteByIds(server, it) }
        dao.deleteEntries(server, root.id)
        dao.upsertEntries(songEntries + playlistEntries)
        val affectedSongs = oldSongs.filter { it.id in removed || it.id in changedIds } + updates
        projection.refresh(
            serverId = serverId,
            current = currentSongs,
            affected = affectedSongs,
            entries = otherRoots + songEntries,
            suppliedAlbums = suppliedAlbums,
        )
        val nowMs = System.currentTimeMillis()
        val folderNodes = LocalFolderNodeBuilder.buildNodes(
            serverId = server,
            rootId = root.id,
            rootDisplayName = root.displayName,
            rootUri = root.uri,
            songs = updated,
            updatedAtEpochMs = nowMs,
        )
        folderBrowseDao.deleteNodesForRoot(server, root.id)
        folderBrowseDao.upsertNodes(folderNodes)
        dao.upsertSnapshot(LocalRootSnapshotEntity(server, root.id, root.uri, false, nowMs))
        aliases
    }

    suspend fun refreshPlaylistLinks(serverId: ServerId, root: LocalCatalogRoot, catalogs: List<LocalRootPlaylist>) {
        require(serverId.isLocalFolderId && root.enabled)
        if (catalogs.isEmpty()) return
        db.withTransaction {
            val server = serverId.value
            val snapshot = dao.snapshots(server).singleOrNull { it.rootId == root.id }
            if (snapshot?.uri != root.uri || snapshot.pendingReconnect) return@withTransaction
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
            changed = db.withTransaction {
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
                        serverId, previous.filterNot { it.id in songIds }, previous.filter { it.id in songIds }, remaining,
                    )
                }
                playlistIds.chunked(BIND_LIMIT).forEach { playlists.deleteRemoteByIds(server, it) }
                folderBrowseDao.deleteNodesForRoot(server, snapshot.rootId)
                dao.deleteEntries(server, snapshot.rootId)
                dao.deleteSnapshot(server, snapshot.rootId)
                db.dailyRecommendationDao().invalidateCatalog(server)
                db.dailyRecommendationDao().deleteAffinity(server)
                songIds.isNotEmpty() || playlistIds.isNotEmpty()
            } || changed
        }
        return changed
    }

    suspend fun counts(serverId: ServerId): LocalCatalogCounts = db.withTransaction {
        val server = serverId.value
        LocalCatalogCounts(songs.countByServer(server), albums.countByServer(server), dao.countArtists(server))
    }

}

/** Updates the shared catalog projection from surviving songs inside the caller's transaction. */
private class LocalCatalogProjection(db: AmPlayerDatabase) {
    private val dao = db.localRootDao()
    private val albums = db.albumDao()
    private val artists = db.artistDao()
    private val genres = db.genreDao()

    suspend fun refresh(
        serverId: ServerId,
        current: List<Song>,
        affected: List<Song>,
        entries: List<LocalRootEntryEntity>,
        suppliedAlbums: Map<String, Album> = emptyMap(),
    ) {
        val server = serverId.value
        val tracksByAlbum = current.groupBy { it.albumId }
        val provenance = entries.filter { it.kind == SONG }.groupBy { it.itemId }
        val oldAlbums = albums.getAllByServer(server).associateBy { it.id }
        val changedAlbumIds = affected.mapNotNull { it.albumId }.toSet() + suppliedAlbums.keys
        val updatedAlbums = changedAlbumIds.mapNotNull { id ->
            val tracks = tracksByAlbum[id].orEmpty().sortedWith(compareBy(Song::discNumber, Song::trackNumber, Song::id))
            val first = tracks.firstOrNull() ?: return@mapNotNull null
            val old = oldAlbums[id]
            val supplied = suppliedAlbums[id]
            val hasLegacy = tracks.any { it.id !in provenance }
            val copyrights = tracks.flatMap { provenance[it.id].orEmpty().map { entry -> entry.copyright } }
                .plus(if (hasLegacy) listOf(old?.copyright) else emptyList()).filterNotNull().distinct()
            val credits = tracks.flatMap { it.albumArtists }.distinctBy { it.id }.toImmutableList()
            Album(
                id = id,
                serverId = serverId,
                title = first.albumTitle ?: supplied?.title ?: old?.title ?: first.title,
                sortName = supplied?.sortName ?: old?.sortName,
                displayArtist = first.displayAlbumArtist ?: supplied?.displayArtist ?: first.displayArtist,
                artistId = credits.firstOrNull()?.id ?: supplied?.artistId ?: first.artistId,
                artists = (credits + tracks.flatMap { it.artists }).distinctBy { it.id }.toImmutableList(),
                albumArtists = credits,
                coverArtId = tracks.firstNotNullOfOrNull { it.coverArtId },
                year = tracks.firstNotNullOfOrNull { it.year },
                genres = tracks.flatMap { it.genres }.distinctBy { it.lowercase() }.toImmutableList(),
                songCount = tracks.size,
                durationSec = (tracks.sumOf { it.durationMs } / 1_000).coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
                createdAtEpochMs = listOfNotNull(
                    tracks.mapNotNull { it.createdAtEpochMs }.maxOrNull(), old?.createdAtEpochMs?.takeIf { hasLegacy },
                ).maxOrNull(),
                copyright = copyrights.singleOrNull(),
                recordLabel = supplied?.recordLabel
                    ?: tracks.firstNotNullOfOrNull { it.recordLabel }
                    ?: old?.recordLabel?.takeIf { hasLegacy },
                catalogNumber = supplied?.catalogNumber
                    ?: tracks.firstNotNullOfOrNull { it.catalogNumber }
                    ?: old?.catalogNumber?.takeIf { hasLegacy },
                releaseVersion = supplied?.releaseVersion
                    ?: tracks.firstNotNullOfOrNull { it.releaseVersion }
                    ?: old?.releaseVersion?.takeIf { hasLegacy },
                originalReleaseDate = supplied?.originalReleaseDate
                    ?: tracks.firstNotNullOfOrNull { it.originalReleaseDate }
                    ?: old?.originalReleaseDate?.takeIf { hasLegacy },
                musicBrainzId = supplied?.musicBrainzId
                    ?: old?.musicBrainzId?.takeIf { hasLegacy },
                isStarred = old?.isStarred ?: false,
                starredAtEpochMs = old?.starredAtEpochMs,
                playCount = old?.playCount ?: 0L,
            )
        }
        (changedAlbumIds - updatedAlbums.map { it.id }.toSet()).toList().chunked(BIND_LIMIT)
            .forEach { dao.deleteAlbums(server, it) }
        albums.upsertAlbumsWithRefs(server, updatedAlbums.map { it.toEntity() }, updatedAlbums.flatMap { it.toArtistCrossRefs() })

        fun Song.credits() = (albumArtists + artists).distinctBy { it.id }
        val affectedArtists = affected.flatMap { it.credits() }.mapTo(hashSetOf()) { it.id }
        val artistTracks = current.flatMap { track -> track.credits().map { it to track } }.groupBy { it.first.id }
        val oldArtists = artists.getAllByServer(server).associateBy { it.id }
        artists.upsertArtists(affectedArtists.mapNotNull { id ->
            val matches = artistTracks[id] ?: return@mapNotNull null
            val old = oldArtists[id]
            val name = matches.first().first.name
            Artist(
                id, serverId, name, sortName = name.lowercase(),
                coverArtId = matches.firstNotNullOfOrNull { it.second.coverArtId },
                albumCount = matches.mapNotNull { it.second.albumId }.distinct().size,
                isStarred = old?.isStarred ?: false, starredAtEpochMs = old?.starredAtEpochMs,
            ).toEntity()
        })
        (affectedArtists - artistTracks.keys).toList().chunked(BIND_LIMIT).forEach { dao.deleteArtists(server, it) }

        val affectedGenres = affected.flatMap { it.genres }.groupBy { it.lowercase() }
        val genreTracks = current.flatMap { track -> track.genres.distinctBy { it.lowercase() }.map { it to track } }
            .groupBy { it.first.lowercase() }
        val allGenreNames = genres.getAllByServer(server).groupBy { it.name.lowercase() }
        val updatedGenres = affectedGenres.keys.mapNotNull { key ->
            val matches = genreTracks[key] ?: return@mapNotNull null
            Genre(
                name = allGenreNames[key]?.firstOrNull()?.name ?: matches.first().first,
                serverId = serverId, songCount = matches.size,
                albumCount = matches.mapNotNull { it.second.albumId }.distinct().size,
            )
        }
        (affectedGenres.keys - genreTracks.keys).flatMap { key -> allGenreNames[key].orEmpty().map { it.name } }
            .chunked(BIND_LIMIT).forEach { dao.deleteGenres(server, it) }
        genres.upsertGenres(updatedGenres.map { it.toEntity() })

        val allAlbums = (oldAlbums.filterKeys { it !in changedAlbumIds }.values.map { it.toLocalListAlbum() } + updatedAlbums)
        albums.rebuildLocalAlbumLists(server, allAlbums, current, genres.getAllByServer(server).map { it.name })
    }
}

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
