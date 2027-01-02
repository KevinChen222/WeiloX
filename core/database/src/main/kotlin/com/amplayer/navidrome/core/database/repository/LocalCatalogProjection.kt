package com.amplayer.navidrome.core.database.repository

import com.amplayer.navidrome.core.database.AmPlayerDatabase
import com.amplayer.navidrome.core.database.entity.AlbumEntity
import com.amplayer.navidrome.core.database.entity.LocalRootEntryEntity
import com.amplayer.navidrome.core.database.entity.LocalRootEntryEntity.Companion.SONG
import com.amplayer.navidrome.core.database.mapper.toArtistCrossRefs
import com.amplayer.navidrome.core.database.mapper.toEntity
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.Genre
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList

/** Updates the shared catalog projection from surviving songs inside the caller's transaction. */
internal class LocalCatalogProjection(db: AmPlayerDatabase) {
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
        extraChangedAlbumIds: Set<String> = emptySet(),
    ): Boolean {
        val server = serverId.value
        val oldAlbums = albums.getAllByServer(server).associateBy { it.id }
        val affectedAlbumIds = affected.mapNotNullTo(hashSetOf()) { it.albumId }
        val suppliedChangedAlbumIds = suppliedAlbums.entries.mapNotNullTo(hashSetOf()) { (id, supplied) ->
            val old = oldAlbums[id] ?: return@mapNotNullTo id
            if (suppliedAlbumDiffersFromEntity(supplied, old)) id else null
        }
        val changedAlbumIds = affectedAlbumIds + extraChangedAlbumIds + suppliedChangedAlbumIds
        if (changedAlbumIds.isEmpty() && affected.isEmpty()) {
            if (oldAlbums.isNotEmpty() && !dao.hasAlbumListEntries(server)) {
                val allAlbums = oldAlbums.values.map { it.toLocalListAlbum() }
                albums.rebuildLocalAlbumLists(server, allAlbums, current, genres.getAllByServer(server).map { it.name })
                return true
            }
            return false
        }

        val tracksByAlbum = current.groupBy { it.albumId }
        val provenance = entries.filter { it.kind == SONG }.groupBy { it.itemId }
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
                releaseTypes = supplied?.releaseTypes?.takeIf { it.isNotEmpty() }
                    ?: old?.releaseTypes?.takeIf { hasLegacy }?.toImmutableList()
                    ?: persistentListOf(),
                description = supplied?.description
                    ?: old?.description?.takeIf { hasLegacy },
                isExplicit = supplied?.isExplicit
                    ?: old?.isExplicit?.takeIf { hasLegacy },
                isStarred = old?.isStarred ?: false,
                starredAtEpochMs = old?.starredAtEpochMs,
                playCount = old?.playCount ?: 0L,
            )
        }
        val deletedAlbumIds = changedAlbumIds - updatedAlbums.mapTo(hashSetOf()) { it.id }
        deletedAlbumIds.toList().chunked(PROJECTION_BIND_LIMIT).forEach { dao.deleteAlbums(server, it) }
        val albumsToWrite = updatedAlbums.filter { it.toEntity() != oldAlbums[it.id] || it.id in affectedAlbumIds }
        if (albumsToWrite.isNotEmpty()) {
            albums.upsertAlbumsWithRefs(
                server,
                albumsToWrite.map { it.toEntity() },
                albumsToWrite.flatMap { it.toArtistCrossRefs() },
            )
        }

        fun Song.credits() = (albumArtists + artists).distinctBy { it.id }
        val affectedArtists = affected.flatMap { it.credits() }.mapTo(hashSetOf()) { it.id }
        var artistsMutated = false
        if (affectedArtists.isNotEmpty()) {
            val artistTracks = current.flatMap { track -> track.credits().map { it to track } }.groupBy { it.first.id }
            val oldArtists = artists.getAllByServer(server).associateBy { it.id }
            val artistsToWrite = affectedArtists.mapNotNull { id ->
                val matches = artistTracks[id] ?: return@mapNotNull null
                val old = oldArtists[id]
                val name = matches.first().first.name
                Artist(
                    id, serverId, name, sortName = name.lowercase(),
                    coverArtId = matches.firstNotNullOfOrNull { it.second.coverArtId },
                    albumCount = matches.mapNotNull { it.second.albumId }.distinct().size,
                    isStarred = old?.isStarred ?: false, starredAtEpochMs = old?.starredAtEpochMs,
                ).toEntity()
            }.filter { it != oldArtists[it.id] }
            if (artistsToWrite.isNotEmpty()) {
                artists.upsertArtists(artistsToWrite)
                artistsMutated = true
            }
            val deletedArtistIds = (affectedArtists - artistTracks.keys).toList()
            if (deletedArtistIds.isNotEmpty()) {
                deletedArtistIds.chunked(PROJECTION_BIND_LIMIT).forEach { dao.deleteArtists(server, it) }
                artistsMutated = true
            }
        }

        val affectedGenres = affected.flatMap { it.genres }.groupBy { it.lowercase() }
        var genresMutated = false
        if (affectedGenres.isNotEmpty()) {
            val genreTracks = current.flatMap { track -> track.genres.distinctBy { it.lowercase() }.map { it to track } }
                .groupBy { it.first.lowercase() }
            val allExistingGenres = genres.getAllByServer(server)
            val allGenreNames = allExistingGenres.groupBy { it.name.lowercase() }
            val existingByName = allExistingGenres.associateBy { it.name }
            val genresToWrite = affectedGenres.keys.mapNotNull { key ->
                val matches = genreTracks[key] ?: return@mapNotNull null
                Genre(
                    name = allGenreNames[key]?.firstOrNull()?.name ?: matches.first().first,
                    serverId = serverId, songCount = matches.size,
                    albumCount = matches.mapNotNull { it.second.albumId }.distinct().size,
                ).toEntity()
            }.filter { it != existingByName[it.name] }
            val deletedGenreNames = (affectedGenres.keys - genreTracks.keys)
                .flatMap { key -> allGenreNames[key].orEmpty().map { it.name } }
            if (deletedGenreNames.isNotEmpty()) {
                deletedGenreNames.chunked(PROJECTION_BIND_LIMIT).forEach { dao.deleteGenres(server, it) }
                genresMutated = true
            }
            if (genresToWrite.isNotEmpty()) {
                genres.upsertGenres(genresToWrite)
                genresMutated = true
            }
        }

        val listRebuildNeeded = deletedAlbumIds.isNotEmpty() ||
            albumsToWrite.isNotEmpty() ||
            genresMutated ||
            (oldAlbums.isNotEmpty() && !dao.hasAlbumListEntries(server))
        if (listRebuildNeeded) {
            val allAlbums = oldAlbums.filterKeys { it !in changedAlbumIds }.values.map { it.toLocalListAlbum() } + updatedAlbums
            albums.rebuildLocalAlbumLists(server, allAlbums, current, genres.getAllByServer(server).map { it.name })
        }
        return listRebuildNeeded || artistsMutated
    }
}

private fun suppliedAlbumDiffersFromEntity(supplied: Album, old: AlbumEntity): Boolean =
    (supplied.sortName != null && supplied.sortName != old.sortName) ||
        (supplied.recordLabel != null && supplied.recordLabel != old.recordLabel) ||
        (supplied.catalogNumber != null && supplied.catalogNumber != old.catalogNumber) ||
        (supplied.releaseVersion != null && supplied.releaseVersion != old.releaseVersion) ||
        (supplied.originalReleaseDate != null && supplied.originalReleaseDate != old.originalReleaseDate) ||
        (supplied.musicBrainzId != null && supplied.musicBrainzId != old.musicBrainzId) ||
        (supplied.description != null && supplied.description != old.description) ||
        (supplied.isExplicit != null && supplied.isExplicit != old.isExplicit) ||
        (supplied.releaseTypes.isNotEmpty() && supplied.releaseTypes.toList() != old.releaseTypes)

private const val PROJECTION_BIND_LIMIT = 900
