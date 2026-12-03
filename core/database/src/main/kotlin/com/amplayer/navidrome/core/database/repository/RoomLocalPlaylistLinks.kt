package com.amplayer.navidrome.core.database.repository

import com.amplayer.navidrome.core.database.AmPlayerDatabase
import com.amplayer.navidrome.core.database.LocalCatalogRoot
import com.amplayer.navidrome.core.database.LocalPlaylistMember
import com.amplayer.navidrome.core.database.LocalRootPlaylist
import com.amplayer.navidrome.core.database.entity.LocalRootEntryEntity
import com.amplayer.navidrome.core.database.entity.LocalRootEntryEntity.Companion.PLAYLIST
import com.amplayer.navidrome.core.database.entity.LocalRootEntryEntity.Companion.SONG
import com.amplayer.navidrome.core.database.entity.PlaylistSongCrossRef
import com.amplayer.navidrome.core.database.mapper.toEntity
import com.amplayer.navidrome.core.model.LocalCuePlaybackPath
import com.amplayer.navidrome.core.model.Song

/** Writes imported playlist membership inside the root transaction. */
internal class RoomLocalPlaylistLinks(db: AmPlayerDatabase) {
    private val playlists = db.playlistDao()
    private val localRoots = db.localRootDao()

    suspend fun publish(
        server: String,
        root: LocalCatalogRoot,
        catalogs: List<LocalRootPlaylist>,
        previous: Map<Pair<String, String>, LocalRootEntryEntity>,
        aliases: Map<String, String>,
        songs: List<Song>,
    ): List<LocalRootEntryEntity> {
        if (catalogs.isEmpty()) return emptyList()
        val index = SongIndex(songs, aliases)
        return catalogs.map { playlist ->
            val scanId = playlist.catalog.playlist.id
            val id = previous[PLAYLIST to scanId]?.itemId
                ?: playlists.getPlaylist(server, playlist.legacyId)?.id ?: scanId
            write(server, playlist, id, index.tracks(playlist))
            LocalRootEntryEntity(server, root.id, PLAYLIST, scanId, id)
        }
    }

    /** Rechecks absolute references after other roots have published in this same scan. */
    suspend fun refresh(
        server: String,
        catalogs: List<LocalRootPlaylist>,
        entries: List<LocalRootEntryEntity>,
        songs: List<Song>,
    ) {
        val playlistIds = entries.filter { it.kind == PLAYLIST }.associate { it.scanId to it.itemId }
        val index = SongIndex(songs, entries.filter { it.kind == SONG }.associate { it.scanId to it.itemId })
        for (catalog in catalogs) {
            val id = playlistIds[catalog.catalog.playlist.id] ?: continue
            write(server, catalog, id, index.tracks(catalog))
        }
    }

    private suspend fun write(server: String, catalog: LocalRootPlaylist, id: String, tracks: List<Song>) {
        val summary = catalog.catalog.playlist.copy(
            id = id,
            songCount = tracks.size,
            durationSec = (tracks.sumOf { it.durationMs } / 1_000).coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
            coverArtId = tracks.firstNotNullOfOrNull { it.coverArtId },
        ).toEntity()
        if (playlists.getPlaylist(server, id) != summary) playlists.upsertPlaylist(summary)
        if (localRoots.getOrderedSongIds(server, id) == tracks.map { it.id }) return
        playlists.clearPlaylistSongs(server, id)
        playlists.upsertPlaylistSongs(tracks.mapIndexed { index, song ->
            PlaylistSongCrossRef(server, id, song.id, index)
        })
    }

    private class SongIndex(songs: List<Song>, private val aliases: Map<String, String>) {
        private val byId = songs.associateBy { it.id }
        private val bySource by lazy {
            songs.mapNotNull { song ->
                val uri = LocalCuePlaybackPath.sourceUri(song.path) ?: return@mapNotNull null
                val key = if (uri.startsWith("content://", ignoreCase = true)) uri else directLocalPath(uri)
                key?.let { it to song }
            }.groupBy({ it.first }, { it.second })
        }

        fun tracks(playlist: LocalRootPlaylist): List<Song> = if (playlist.members.isEmpty()) {
            playlist.catalog.songs.mapNotNull { byId[aliases[it.id] ?: it.id] }
        } else {
            playlist.members.flatMap { member ->
                when (member) {
                    is LocalPlaylistMember.Indexed -> listOfNotNull(aliases[member.scanId]?.let(byId::get))
                    is LocalPlaylistMember.Absolute -> resolveAbsolute(member.source)
                }
            }
        }

        private fun resolveAbsolute(source: String): List<Song> {
            val matches = bySource[source].orEmpty()
            if (matches.size <= 1) return matches
            if (matches.any { LocalCuePlaybackPath.decode(it.path) == null }) return emptyList()
            return matches.sortedBy { LocalCuePlaybackPath.decode(it.path)?.startMs }
        }
    }
}
