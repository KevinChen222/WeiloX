package com.amplayer.navidrome.core.database.repository

import com.amplayer.navidrome.core.database.dao.AlbumDao
import com.amplayer.navidrome.core.database.entity.AlbumEntity
import com.amplayer.navidrome.core.database.entity.AlbumListEntryEntity
import com.amplayer.navidrome.core.database.paging.AlbumRemoteMediator
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.subsonic.model.AlbumListType
import kotlinx.collections.immutable.toImmutableList
import kotlin.random.Random

internal fun AlbumEntity.toLocalListAlbum(): Album = Album(
    id = id, serverId = ServerId(serverId), title = title, sortName = sortName, displayArtist = displayArtist,
    genres = genres.toImmutableList(), playCount = playCount, isStarred = isStarred,
    starredAtEpochMs = starredAtEpochMs, createdAtEpochMs = createdAtEpochMs,
)

/** Rebuild positions for the shared Home and genre lists inside the catalog transaction. */
internal suspend fun AlbumDao.rebuildLocalAlbumLists(
    server: String,
    albums: List<Album>,
    songs: List<Song>,
    genreNames: List<String>,
) {
    deleteAllListEntriesByServer(server)
    val defaultKey = AlbumRemoteMediator.buildFilterKey(genre = null, musicFolderId = null)
    val rows = ArrayList<AlbumListEntryEntity>(albums.size * 6)
    fun append(type: AlbumListType, ordered: List<Album>, key: String = defaultKey) {
        ordered.forEachIndexed { index, album ->
            rows += AlbumListEntryEntity(server, type.name, key, album.id, index)
        }
    }

    val newest = albums.sortedWith(compareByDescending<Album> { it.createdAtEpochMs ?: 0L }
        .thenBy { it.title.lowercase() }.thenBy { it.id })
    val alphabetical = albums.sortedWith(compareBy<Album> { (it.sortName ?: it.title).lowercase() }
        .thenBy { it.title.lowercase() }.thenBy { it.id })
    append(AlbumListType.NEWEST, newest)
    append(AlbumListType.RECENT, newest)
    append(AlbumListType.FREQUENT, newest.sortedByDescending { it.playCount })
    append(AlbumListType.ALPHABETICAL_BY_NAME, alphabetical)
    append(AlbumListType.RANDOM, alphabetical.shuffled(Random(server.hashCode() xor albums.size)))
    append(AlbumListType.STARRED, newest.filter { it.isStarred }.sortedWith(
        compareByDescending<Album> { it.starredAtEpochMs ?: 0L }.thenBy { it.title.lowercase() },
    ))
    val byGenre = mutableMapOf<String, MutableSet<String>>()
    for (album in albums) for (genre in album.genres) {
        byGenre.getOrPut(genre.trim().lowercase(), ::mutableSetOf).add(album.id)
    }
    for (song in songs) {
        val albumId = song.albumId ?: continue
        for (genre in song.genres) byGenre.getOrPut(genre.trim().lowercase(), ::mutableSetOf).add(albumId)
    }
    for (name in (genreNames + albums.flatMap { it.genres }).map { it.trim() }.filter { it.isNotEmpty() }.distinct()) {
        val ids = byGenre[name.lowercase()].orEmpty()
        append(AlbumListType.BY_GENRE, alphabetical.filter { it.id in ids },
            AlbumRemoteMediator.buildFilterKey(genre = name, musicFolderId = null))
    }
    rows.chunked(900).forEach { upsertListEntries(it) }
}
