package com.amplayer.navidrome.core.subsonic

import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.Genre
import com.amplayer.navidrome.core.model.MusicFolder
import com.amplayer.navidrome.core.model.OpenSubsonicCapabilities
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.subsonic.model.AlbumListType
import com.amplayer.navidrome.core.subsonic.model.AlbumWithSongs
import com.amplayer.navidrome.core.subsonic.model.ArtistWithAlbums
import com.amplayer.navidrome.core.subsonic.model.IndexesResult
import com.amplayer.navidrome.core.subsonic.model.PingResult
import com.amplayer.navidrome.core.subsonic.model.PlaylistWithSongs
import com.amplayer.navidrome.core.subsonic.model.SearchResults
import com.amplayer.navidrome.core.subsonic.model.StarredItems
import com.amplayer.navidrome.core.subsonic.model.SubsonicArtistInfo2
import com.amplayer.navidrome.core.subsonic.model.SubsonicLegacyLyrics
import com.amplayer.navidrome.core.subsonic.model.SubsonicPlayQueue
import com.amplayer.navidrome.core.subsonic.model.SubsonicShare
import com.amplayer.navidrome.core.subsonic.model.SubsonicStructuredLyrics
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf

/**
 * Full OpenSubsonic / Navidrome REST client backed by the shared `@Singleton` OkHttp pool,
 * dynamic MD5 salt / API Key auth, `formPost` negotiation, and dual-URL automatic failover.
 */
interface SubsonicApiClient {
    suspend fun getOpenSubsonicExtensions(
        baseUrl: String,
        fallbackUrl: String? = null,
        allowInsecureHttp: Boolean = false,
        pinnedCertSha256: String? = null,
    ): OpenSubsonicCapabilities

    suspend fun ping(
        server: ServerConfig,
        secret: String,
    ): PingResult

    suspend fun ping(serverId: ServerId): PingResult

    suspend fun getAlbumList2(
        serverId: ServerId,
        type: AlbumListType,
        size: Int = 50,
        offset: Int = 0,
        genre: String? = null,
        musicFolderId: String? = null,
        fromYear: Int? = null,
        toYear: Int? = null,
    ): ImmutableList<Album>

    suspend fun getAlbumList2Background(
        serverId: ServerId,
        type: AlbumListType,
        size: Int = 50,
        offset: Int = 0,
        genre: String? = null,
        musicFolderId: String? = null,
        fromYear: Int? = null,
        toYear: Int? = null,
    ): ImmutableList<Album> = getAlbumList2(
        serverId = serverId,
        type = type,
        size = size,
        offset = offset,
        genre = genre,
        musicFolderId = musicFolderId,
        fromYear = fromYear,
        toYear = toYear,
    )

    suspend fun getAlbum(
        serverId: ServerId,
        albumId: String,
    ): AlbumWithSongs
    suspend fun getArtists(
        serverId: ServerId,
        musicFolderId: String? = null,
    ): ImmutableList<Artist>

    suspend fun getArtist(
        serverId: ServerId,
        artistId: String,
    ): ArtistWithAlbums

    suspend fun getPlaylists(
        serverId: ServerId,
        username: String? = null,
    ): ImmutableList<Playlist>

    suspend fun getPlaylist(
        serverId: ServerId,
        playlistId: String,
    ): PlaylistWithSongs

    /** Resolves the account used for playlist ownership checks, or null if it cannot be verified. */
    suspend fun getPlaylistUsername(serverId: ServerId): String? = null

    /**
     * Creates a private playlist, or replaces all tracks of an existing playlist when [playlistId]
     * is provided. An unsupported server fails before any write on new private playlist creation.
     */
    suspend fun createPlaylist(
        serverId: ServerId,
        name: String,
        songIds: List<String> = emptyList(),
        playlistId: String? = null,
    ): PlaylistWithSongs = throw PrivatePlaylistCreationUnsupportedException()

    /** Updates a writable playlist. Omitted metadata and empty track lists leave those fields unchanged. */
    suspend fun updatePlaylist(
        serverId: ServerId,
        playlistId: String,
        name: String? = null,
        comment: String? = null,
        isPublic: Boolean? = null,
        songIdsToAdd: List<String> = emptyList(),
        songIndexesToRemove: List<Int> = emptyList(),
    ): Unit = throw UnsupportedOperationException("Playlist updates are not supported by this client")

    /** Checks ownership on the current snapshot and appends missing IDs in one batch. */
    suspend fun appendMissingPlaylistSongs(
        serverId: ServerId,
        playlistId: String,
        songIds: List<String>,
    ): PlaylistAppendSnapshot {
        require(playlistId.isNotBlank() && songIds.all { it.isNotBlank() })
        val username = getPlaylistUsername(serverId)?.takeIf { it.isNotBlank() }
            ?: throw SubsonicApiException(SubsonicApiException.ERROR_NOT_AUTHORIZED, "Could not verify the playlist account")
        val current = getPlaylist(serverId, playlistId)
        val missing = current.missingWritablePlaylistSongs(serverId, playlistId, username, songIds)
        if (missing.isNotEmpty()) updatePlaylist(serverId, playlistId, songIdsToAdd = missing)
        return PlaylistAppendSnapshot(current, missing)
    }

    suspend fun getGenres(
        serverId: ServerId,
    ): ImmutableList<Genre>

    suspend fun getStarred2(
        serverId: ServerId,
        musicFolderId: String? = null,
    ): StarredItems

    suspend fun getMusicFolders(
        serverId: ServerId,
    ): ImmutableList<MusicFolder>

    suspend fun getIndexes(
        serverId: ServerId,
        musicFolderId: String? = null,
        ifModifiedSince: Long? = null,
    ): IndexesResult

    suspend fun search3(
        serverId: ServerId,
        query: String,
        artistCount: Int = 20,
        artistOffset: Int = 0,
        albumCount: Int = 20,
        albumOffset: Int = 0,
        songCount: Int = 50,
        songOffset: Int = 0,
        musicFolderId: String? = null,
    ): SearchResults

    /** Same endpoint as [search3], explicitly classified as resumable background work. */
    suspend fun search3Background(
        serverId: ServerId,
        query: String = "",
        artistCount: Int = 0,
        artistOffset: Int = 0,
        albumCount: Int = 0,
        albumOffset: Int = 0,
        songCount: Int = 500,
        songOffset: Int = 0,
        musicFolderId: String? = null,
    ): SearchResults = search3(
        serverId = serverId,
        query = query,
        artistCount = artistCount,
        artistOffset = artistOffset,
        albumCount = albumCount,
        albumOffset = albumOffset,
        songCount = songCount,
        songOffset = songOffset,
        musicFolderId = musicFolderId,
    )
    suspend fun getSimilarSongs2(
        serverId: ServerId,
        songId: String,
        count: Int = 20,
    ): ImmutableList<Song>

    /** Background-only variant. Legacy doubles remain source-compatible without becoming interactive. */
    suspend fun getSimilarSongs2Background(
        serverId: ServerId,
        songId: String,
        count: Int = 20,
    ): ImmutableList<Song> = throw UnsupportedOperationException(
        "Background similar-song requests are not supported by this client",
    )

    suspend fun getRandomSongs(
        serverId: ServerId,
        size: Int = 20,
        genre: String? = null,
        musicFolderId: String? = null,
    ): ImmutableList<Song>

    /** Background-only variant. Legacy doubles remain source-compatible without becoming interactive. */
    suspend fun getRandomSongsBackground(
        serverId: ServerId,
        size: Int = 20,
        genre: String? = null,
        musicFolderId: String? = null,
    ): ImmutableList<Song> = throw UnsupportedOperationException(
        "Background random-song requests are not supported by this client",
    )

    /** Recommendation read with route attribution and Retry-After, even on an empty success. */
    suspend fun getSimilarSongs2BackgroundWithRoute(
        serverId: ServerId,
        songId: String,
        count: Int = 20,
    ): SubsonicRouteResult<ImmutableList<Song>> = throw UnsupportedOperationException(
        "Routed background similar-song requests are not supported by this client",
    )

    /** The folder filter is only a request; returned [Song.musicFolderId] is DTO evidence only. */
    suspend fun getRandomSongsBackgroundWithRoute(
        serverId: ServerId,
        size: Int = 20,
        genre: String? = null,
        musicFolderId: String? = null,
    ): SubsonicRouteResult<ImmutableList<Song>> = throw UnsupportedOperationException(
        "Routed background random-song requests are not supported by this client",
    )

    /** Song-only, single-page recommendation fallback. No folder attribution is synthesized. */
    suspend fun searchSongsBackgroundWithRoute(
        serverId: ServerId,
        query: String,
        songCount: Int = 40,
        musicFolderId: String? = null,
    ): SubsonicRouteResult<ImmutableList<Song>> = throw UnsupportedOperationException(
        "Routed background search requests are not supported by this client",
    )

    suspend fun star(
        serverId: ServerId,
        songId: String? = null,
        albumId: String? = null,
        artistId: String? = null,
    )

    suspend fun unstar(
        serverId: ServerId,
        songId: String? = null,
        albumId: String? = null,
        artistId: String? = null,
    )

    /**
     * Sets or clears (`rating == 0`) a 1..5 star rating on a song, album, or artist via `/rest/setRating`.
     */
    suspend fun setRating(
        serverId: ServerId,
        id: String,
        rating: Int,
    ): Unit = throw UnsupportedOperationException("Rating updates are not supported by this client")

    /**
     * Returns top songs for the given [artistName] via `/rest/getTopSongs`.
     */
    suspend fun getTopSongs(
        serverId: ServerId,
        artistName: String,
        count: Int = 20,
    ): ImmutableList<Song> = persistentListOf()

    /**
     * Returns biography, external links, and similar artists for [artistId] via `/rest/getArtistInfo2`.
     */
    suspend fun getArtistInfo2(
        serverId: ServerId,
        artistId: String,
        count: Int = 10,
    ): SubsonicArtistInfo2 = SubsonicArtistInfo2()

    /**
     * Reports playback (`submission = false` for Now Playing, `submission = true` for completed
     * plays or offline batch replay) via `/rest/scrobble`, using `formPost` when supported.
     * Local libraries are skipped. Each call sends at most once. A reachability failure can
     * change the endpoint selected for a later call.
     */
    suspend fun scrobble(
        serverId: ServerId,
        songIds: List<String>,
        timesEpochMs: List<Long> = emptyList(),
        submission: Boolean = true,
    ) {}

    /**
     * OpenSubsonic `getLyricsBySongId` (v1 line-synced and v2 `enhanced=true` word-synced).
     * Automatically appends `enhanced=true` when the server advertises `songLyrics >= 2`.
     */
    suspend fun getLyricsBySongId(
        serverId: ServerId,
        songId: String,
    ): ImmutableList<SubsonicStructuredLyrics> = persistentListOf()

    /**
     * Legacy Subsonic `getLyrics` fallback by artist and title.
     */
    suspend fun getLyrics(
        serverId: ServerId,
        artist: String? = null,
        title: String? = null,
    ): SubsonicLegacyLyrics? = null

    /**
     * Creates a public share link for one or more media item IDs (songs, albums, or playlists)
     * via `/rest/createShare`.
     */
    suspend fun createShare(
        serverId: ServerId,
        ids: List<String>,
        description: String? = null,
        expiresEpochMs: Long? = null,
    ): SubsonicShare = throw UnsupportedOperationException("Share creation is not supported by this client")

    /**
     * Lists existing public shares on the server via `/rest/getShares`.
     */
    suspend fun getShares(
        serverId: ServerId,
    ): ImmutableList<SubsonicShare> = persistentListOf()

    /**
     * Deletes an existing public share on the server via `/rest/deleteShare`.
     */
    suspend fun deleteShare(
        serverId: ServerId,
        shareId: String,
    ): Unit = throw UnsupportedOperationException("Share deletion is not supported by this client")

    /**
     * Fetches the server-saved play queue for the current user via `/rest/getPlayQueue`.
     * Returns `null` when the server has no saved queue.
     */
    suspend fun getPlayQueue(
        serverId: ServerId,
    ): SubsonicPlayQueue? = null

    /**
     * Saves the play queue on the server via `/rest/savePlayQueue`.
     * An empty [songIds] list clears the remote play queue.
     */
    suspend fun savePlayQueue(
        serverId: ServerId,
        songIds: List<String>,
        currentSongId: String? = null,
        positionMs: Long? = null,
    ): Unit = Unit

    /**
     * Fetches the OpenSubsonic index-addressed play queue via `/rest/getPlayQueueByIndex`.
     * Returns `null` when the server has no saved queue.
     */
    suspend fun getPlayQueueByIndex(
        serverId: ServerId,
    ): SubsonicPlayQueue? = null

    /**
     * Saves the play queue using the OpenSubsonic `indexBasedQueue` v1 extension via
     * `/rest/savePlayQueueByIndex`, preserving duplicate track positions cleanly.
     */
    suspend fun savePlayQueueByIndex(
        serverId: ServerId,
        songIds: List<String>,
        currentIndex: Int? = null,
        positionMs: Long? = null,
    ): Unit = Unit
}

data class PlaylistAppendSnapshot(val before: PlaylistWithSongs, val addedSongIds: List<String>)

internal fun PlaylistWithSongs.missingWritablePlaylistSongs(
    serverId: ServerId,
    playlistId: String,
    username: String,
    requestedIds: List<String>,
): List<String> {
    check(playlist.id == playlistId && playlist.serverId == serverId && songs.all { it.serverId == serverId }) {
        "Playlist detail does not match the requested server and ID"
    }
    if (playlist.writeRestriction(username) != null) {
        throw SubsonicApiException(SubsonicApiException.ERROR_NOT_AUTHORIZED, "Playlist is not writable by this account")
    }
    val existing = songs.mapTo(HashSet()) { it.id }
    return requestedIds.filter(existing::add)
}
