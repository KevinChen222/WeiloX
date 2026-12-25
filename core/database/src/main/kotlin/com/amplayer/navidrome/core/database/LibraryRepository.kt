package com.amplayer.navidrome.core.database

import androidx.paging.PagingData
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.AlbumListType
import com.amplayer.navidrome.core.model.AlbumWithSongs
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.ArtistWithAlbums
import com.amplayer.navidrome.core.model.Genre
import com.amplayer.navidrome.core.model.LibraryAlbumSortOrder
import com.amplayer.navidrome.core.model.LibrarySongSortOrder
import com.amplayer.navidrome.core.model.LibraryTechFilter
import com.amplayer.navidrome.core.model.LocalDirectoryListing
import com.amplayer.navidrome.core.model.LocalTechFacets
import com.amplayer.navidrome.core.model.MusicFolder
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.PlaylistWithSongs
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.StarredItems
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

/**
 * Offline-first SSOT repository coordinating Room storage, Paging 3 incremental sync,
 * and debounced `search3` with seamless Room FTS4 offline fallback.
 */
interface LibraryRepository {

    fun pagedAlbums(
        serverId: ServerId,
        type: AlbumListType,
        genre: String? = null,
        musicFolderId: String? = null,
    ): Flow<PagingData<Album>>

    fun pagedAlbumsByReleaseYear(
        serverId: ServerId,
        descending: Boolean = true,
        musicFolderId: String? = null,
    ): Flow<PagingData<Album>>

    fun pagedAlbums(
        serverId: ServerId,
        sortOrder: LibraryAlbumSortOrder,
        musicFolderId: String? = null,
    ): Flow<PagingData<Album>> = when (sortOrder) {
        LibraryAlbumSortOrder.RECENTLY_ADDED ->
            pagedAlbums(serverId = serverId, type = AlbumListType.NEWEST, musicFolderId = musicFolderId)
        LibraryAlbumSortOrder.RELEASE_YEAR_DESC ->
            pagedAlbumsByReleaseYear(serverId = serverId, descending = true, musicFolderId = musicFolderId)
        LibraryAlbumSortOrder.RELEASE_YEAR_ASC ->
            pagedAlbumsByReleaseYear(serverId = serverId, descending = false, musicFolderId = musicFolderId)
        LibraryAlbumSortOrder.ALPHABETICAL_BY_NAME ->
            pagedAlbums(serverId = serverId, type = AlbumListType.ALPHABETICAL_BY_NAME, musicFolderId = musicFolderId)
        LibraryAlbumSortOrder.FREQUENT ->
            pagedAlbums(serverId = serverId, type = AlbumListType.FREQUENT, musicFolderId = musicFolderId)
        LibraryAlbumSortOrder.RECENT ->
            pagedAlbums(serverId = serverId, type = AlbumListType.RECENT, musicFolderId = musicFolderId)
        LibraryAlbumSortOrder.STARRED ->
            pagedAlbums(serverId = serverId, type = AlbumListType.STARRED, musicFolderId = musicFolderId)
        LibraryAlbumSortOrder.RANDOM ->
            pagedAlbums(serverId = serverId, type = AlbumListType.RANDOM, musicFolderId = musicFolderId)
    }

    fun observeAlbumDetail(
        serverId: ServerId,
        albumId: String,
    ): Flow<AlbumWithSongs?>

    /** One-shot Room read of cached album detail without registering an InvalidationTracker observer. */
    suspend fun getAlbumDetail(
        serverId: ServerId,
        albumId: String,
    ): AlbumWithSongs? = observeAlbumDetail(serverId, albumId).firstOrNull()

    suspend fun refreshAlbumDetail(
        serverId: ServerId,
        albumId: String,
    ): Result<AlbumWithSongs>

    suspend fun isAlbumDetailFresh(
        serverId: ServerId,
        albumId: String,
    ): Boolean = false

    fun observeArtists(serverId: ServerId): Flow<ImmutableList<Artist>>

    suspend fun refreshArtists(
        serverId: ServerId,
        musicFolderId: String? = null,
    ): Result<Unit>

    fun observeArtistDetail(
        serverId: ServerId,
        artistId: String,
    ): Flow<ArtistWithAlbums?>

    /** One-shot Room read of cached artist detail without registering an InvalidationTracker observer. */
    suspend fun getArtistDetail(
        serverId: ServerId,
        artistId: String,
    ): ArtistWithAlbums? = observeArtistDetail(serverId, artistId).firstOrNull()

    suspend fun refreshArtistDetail(
        serverId: ServerId,
        artistId: String,
    ): Result<ArtistWithAlbums>

    suspend fun isArtistDetailFresh(
        serverId: ServerId,
        artistId: String,
    ): Boolean = false

    /**
     * Observes albums where [artistId] appears on one or more tracks without being listed as
     * a primary album artist.
     */
    fun observeAppearsOnAlbumsByArtist(
        serverId: ServerId,
        artistId: String,
    ): Flow<ImmutableList<Album>> = flowOf(persistentListOf())

    /**
     * One-shot Room read of top cached songs for [artistId], ranked by play count, starred state,
     * user rating, release year, and title.
     */
    suspend fun getTopSongsByArtist(
        serverId: ServerId,
        artistId: String,
        limit: Int = 20,
    ): ImmutableList<Song> = persistentListOf()

    fun observePlaylists(serverId: ServerId): Flow<ImmutableList<Playlist>>

    suspend fun refreshPlaylists(serverId: ServerId): Result<Unit>

    fun observePlaylistDetail(
        serverId: ServerId,
        playlistId: String,
    ): Flow<PlaylistWithSongs?>

    /** One-shot Room read of cached playlist detail without registering an InvalidationTracker observer. */
    suspend fun getPlaylistDetail(
        serverId: ServerId,
        playlistId: String,
    ): PlaylistWithSongs? = observePlaylistDetail(serverId, playlistId).firstOrNull()

    suspend fun refreshPlaylistDetail(
        serverId: ServerId,
        playlistId: String,
    ): Result<PlaylistWithSongs>

    suspend fun isPlaylistDetailFresh(
        serverId: ServerId,
        playlistId: String,
    ): Boolean = false

    /** Device playlists and the online playlists writable by the configured account. */
    fun observeWritablePlaylists(serverId: ServerId): Flow<ImmutableList<Playlist>> =
        flowOf(persistentListOf())

    /** Creates a server playlist, optionally seeded with same-server songs. */
    suspend fun createOnlinePlaylist(
        serverId: ServerId,
        name: String,
        songs: List<Song> = emptyList(),
    ): Result<PlaylistWithSongs> = Result.failure(UnsupportedOperationException("Online playlist writes unavailable"))

    /** Appends only songs missing from the current server playlist. */
    suspend fun addSongsToOnlinePlaylist(
        serverId: ServerId,
        playlistId: String,
        songs: List<Song>,
    ): Result<PlaylistAddResult> = Result.failure(UnsupportedOperationException("Online playlist writes unavailable"))

    /** Removes one song occurrence from a writable server playlist and syncs the updated detail. */
    suspend fun removeSongFromOnlinePlaylist(
        serverId: ServerId,
        playlistId: String,
        songId: String,
        songIndex: Int,
    ): Result<Boolean> = Result.failure(UnsupportedOperationException("Online playlist writes unavailable"))

    /** Removes all occurrences of [songIds] from a writable server playlist and syncs the updated detail. */
    suspend fun removeSongsFromOnlinePlaylist(
        serverId: ServerId,
        playlistId: String,
        songIds: List<String>,
    ): Result<Int> {
        var removed = 0
        for (songId in songIds.map { it.trim() }.filter { it.isNotEmpty() }.distinct()) {
            val res = removeSongFromOnlinePlaylist(serverId, playlistId, songId, -1)
            if (res.isFailure) return Result.failure(res.exceptionOrNull()!!)
            if (res.getOrDefault(false)) removed++
        }
        return Result.success(removed)
    }

    /** Creates a Room-only playlist scoped to the specified local or online server. */
    suspend fun createDevicePlaylist(
        serverId: ServerId,
        name: String,
        songs: List<Song> = emptyList(),
    ): Result<PlaylistWithSongs> = Result.failure(UnsupportedOperationException("Device playlist writes unavailable"))

    /** Appends to a Room-only playlist. Scanned and remote playlists are not device targets. */
    suspend fun addSongsToDevicePlaylist(
        serverId: ServerId,
        playlistId: String,
        songs: List<Song>,
    ): Result<PlaylistAddResult> = Result.failure(UnsupportedOperationException("Device playlist writes unavailable"))

    /** Removes one song occurrence from a Room-only playlist. */
    suspend fun removeSongFromDevicePlaylist(
        serverId: ServerId,
        playlistId: String,
        songId: String,
        songIndex: Int,
    ): Result<Boolean> = Result.failure(UnsupportedOperationException("Device playlist writes unavailable"))

    /** Removes all occurrences of [songIds] from a Room-only playlist. */
    suspend fun removeSongsFromDevicePlaylist(
        serverId: ServerId,
        playlistId: String,
        songIds: List<String>,
    ): Result<Int> {
        var removed = 0
        for (songId in songIds.map { it.trim() }.filter { it.isNotEmpty() }.distinct()) {
            val res = removeSongFromDevicePlaylist(serverId, playlistId, songId, -1)
            if (res.isFailure) return Result.failure(res.exceptionOrNull()!!)
            if (res.getOrDefault(false)) removed++
        }
        return Result.success(removed)
    }

    /**
     * Returns playlist IDs scoped to [serverId] whose cached entries contain every song ID in
     * [songIds].
     */
    suspend fun getPlaylistIdsContainingAllSongs(
        serverId: ServerId,
        songIds: List<String>,
    ): Set<String> = emptySet()

    /**
     * Returns the number of cached song cross-ref rows stored in Room per playlist ID in
     * [playlistIds] for [serverId].
     */
    suspend fun getCachedPlaylistSongCounts(
        serverId: ServerId,
        playlistIds: List<String>,
    ): Map<String, Int> = emptyMap()

    fun observeGenres(serverId: ServerId): Flow<ImmutableList<Genre>>

    suspend fun refreshGenres(serverId: ServerId): Result<Unit>

    fun observeStarred(serverId: ServerId): Flow<StarredItems>

    fun observeStarredSongs(serverId: ServerId): Flow<ImmutableList<Song>> =
        observeStarred(serverId).map { it.songs }.distinctUntilChanged()

    fun observeStarredAlbums(serverId: ServerId): Flow<ImmutableList<Album>> =
        observeStarred(serverId).map { it.albums }.distinctUntilChanged()

    fun observeStarredArtists(serverId: ServerId): Flow<ImmutableList<Artist>> =
        observeStarred(serverId).map { it.artists }.distinctUntilChanged()

    suspend fun refreshStarred(
        serverId: ServerId,
        musicFolderId: String? = null,
    ): Result<Unit>

    /** Reconciles favorites under a shared TTL. Queue drains may supersede an older in-flight snapshot. */
    suspend fun reconcileStarred(
        serverId: ServerId,
        musicFolderId: String? = null,
        afterQueueDrain: Boolean = false,
    ): Result<Unit> = refreshStarred(serverId, musicFolderId)

    fun observeMusicFolders(serverId: ServerId): Flow<ImmutableList<MusicFolder>>

    suspend fun refreshMusicFolders(serverId: ServerId): Result<Unit>

    fun search(
        serverId: ServerId,
        queryFlow: Flow<String>,
        offlineOnly: Boolean = false,
        musicFolderId: String? = null,
    ): Flow<SearchUiResult>

    /** Invalidates cached search results so the next collection can explicitly refresh them. */
    fun invalidateSearch(serverId: ServerId) {}

    /** Loads the head of the same NEWEST list used by album paging. */
    suspend fun loadNewestAlbumsForHome(
        serverId: ServerId,
        musicFolderId: String?,
        limit: Int,
    ): Result<ImmutableList<Album>> = Result.failure(UnsupportedOperationException("Shared album paging unavailable"))

    /** Loads cached home section albums from Room without triggering any network request. */
    suspend fun loadCachedHomeAlbums(
        serverId: ServerId,
        type: AlbumListType,
        musicFolderId: String?,
        limit: Int,
    ): ImmutableList<Album> = persistentListOf()

    /**
     * Loads home section albums, returning Room cache immediately when fresh (0 network) or
     * refreshing lazily when stale/empty or when [force] is true.
     */
    suspend fun loadHomeAlbumsIfStale(
        serverId: ServerId,
        type: AlbumListType,
        musicFolderId: String?,
        limit: Int,
        force: Boolean = false,
    ): Result<ImmutableList<Album>> = if (type == AlbumListType.NEWEST) {
        loadNewestAlbumsForHome(serverId, musicFolderId, limit)
    } else {
        Result.failure(UnsupportedOperationException("Home album cache unavailable"))
    }

    /** Refreshes the requested catalog section when its last successful refresh has expired. */
    suspend fun refreshDirectoryIfStale(
        serverId: ServerId,
        section: LibraryDirectorySection,
        musicFolderId: String? = null,
    ): Result<Unit> = when (section) {
        LibraryDirectorySection.MUSIC_FOLDERS -> refreshMusicFolders(serverId)
        LibraryDirectorySection.GENRES -> refreshGenres(serverId)
        LibraryDirectorySection.PLAYLISTS -> refreshPlaylists(serverId)
        LibraryDirectorySection.ARTISTS -> refreshArtists(serverId, musicFolderId)
    }

    suspend fun clearServerData(serverId: ServerId)

    /**
     * Opt-in catalog index rebuild for a remote server: safely clears unprotected synced catalog
     * rows (`songs`, `albums`, `artists`, cross-refs, `genres`, `remote_keys`, `album_list_entries`,
     * remote playlists, and freshness ledger) while preserving offline downloads, device playlists,
     * queues, history, pending scrobbles/stars, and local libraries.
     */
    suspend fun rebuildServerCatalogIndex(serverId: ServerId): Result<Unit> = Result.success(Unit)

    /**
     * Atomically replaces the indexed catalog for an on-device local music folder server while
     * preserving existing user favorites (`isStarred`/`starredAtEpochMs`) and `playCount` on
     * matching IDs, and populates `album_list_entries` across standard & genre lists.
     */
    suspend fun replaceLocalFolderLibrary(
        serverId: ServerId,
        songs: List<Song>,
        albums: List<Album>,
        artists: List<Artist>,
        genres: List<Genre>,
        playlists: List<PlaylistWithSongs> = emptyList(),
    )

    suspend fun localRootStatuses(serverId: ServerId, roots: List<LocalCatalogRoot>): List<LocalRootSnapshotStatus> =
        throw UnsupportedOperationException()

    suspend fun markLocalRootPendingReconnect(serverId: ServerId, root: LocalCatalogRoot) {
        throw UnsupportedOperationException()
    }

    suspend fun publishLocalRoot(
        serverId: ServerId,
        root: LocalCatalogRoot,
        roots: List<LocalCatalogRoot>,
        catalog: LocalRootCatalog,
    ): Map<String, String> = throw UnsupportedOperationException()

    suspend fun refreshLocalRootPlaylistLinks(serverId: ServerId, root: LocalCatalogRoot, playlists: List<LocalRootPlaylist>) {
        throw UnsupportedOperationException()
    }

    suspend fun reconcileLocalRoots(serverId: ServerId, roots: List<LocalCatalogRoot>): Boolean =
        throw UnsupportedOperationException()

    suspend fun localCatalogCounts(serverId: ServerId): LocalCatalogCounts = throw UnsupportedOperationException()

    /**
     * Loads up to [limit] albums from `album_list_entries` for a local folder server in list order.
     */
    suspend fun loadLocalAlbums(
        serverId: ServerId,
        listType: AlbumListType,
        limit: Int = 12,
    ): ImmutableList<Album>

    /**
     * Pure Room query observing direct subfolders and tracks inside `(rootId, relativePath)` with
     * zero SAF directory traversal.
     */
    fun observeLocalDirectoryListing(
        serverId: ServerId,
        rootId: String? = null,
        relativePath: String = "",
    ): Flow<LocalDirectoryListing> = flowOf(
        LocalDirectoryListing(
            rootId = rootId,
            currentPath = relativePath,
            folders = persistentListOf(),
            songs = persistentListOf(),
        ),
    )

    /**
     * Loads all tracks recursively under `(rootId, relativePath)` in deterministic directory and
     * disc/track order for one-tap folder or subtree playback.
     */
    suspend fun getLocalDirectorySongsRecursive(
        serverId: ServerId,
        rootId: String? = null,
        relativePath: String = "",
    ): ImmutableList<Song> = persistentListOf()

    /**
     * Resolves `(rootId, relativeDirectoryPath)` for [songId] to locate the currently playing track
     * in the local folder browser.
     */
    suspend fun findSongDirectoryLocation(
        serverId: ServerId,
        songId: String,
    ): Pair<String, String>? = null

    /**
     * Observes local tracks matching [filter] (lossless, Hi-Res, codec, sample rate, bit depth,
     * channels) from Room.
     */
    fun observeLocalSongsFiltered(
        serverId: ServerId,
        filter: LibraryTechFilter,
    ): Flow<ImmutableList<Song>> = flowOf(persistentListOf())

    /**
     * Observes available audio codec, sample-rate, bit-depth, and channel facets present in Room
     * for [serverId].
     */
    fun observeAvailableLocalTechFacets(
        serverId: ServerId,
    ): Flow<LocalTechFacets> = flowOf(LocalTechFacets())

    /**
     * Pure Room observation of all indexed songs for [serverId] sorted by [sortOrder].
     */
    fun observeAllSongs(
        serverId: ServerId,
        sortOrder: LibrarySongSortOrder = LibrarySongSortOrder.Default,
    ): Flow<ImmutableList<Song>> = flowOf(persistentListOf())

    /**
     * Paging 3 stream over all indexed songs for [serverId] sorted by [sortOrder].
     */
    fun pagedAllSongs(
        serverId: ServerId,
        sortOrder: LibrarySongSortOrder = LibrarySongSortOrder.Default,
    ): Flow<PagingData<Song>> = flowOf(PagingData.empty())

    /**
     * Resolves the 0-based Paging offset of the first song at or after [initial] (`"A"`..`"Z"` or
     * `"#"`) for alphabetical [sortOrder] (`TITLE_ASC` / `ARTIST_ASC`) via a lightweight SQLite
     * `COUNT(*)` query without loading songs into RAM.
     */
    suspend fun findSongIndexOffsetForInitial(
        serverId: ServerId,
        sortOrder: LibrarySongSortOrder,
        initial: String,
    ): Int? = null

    /** Observes the total indexed song count for [serverId]. */
    fun observeSongCount(serverId: ServerId): Flow<Int> = flowOf(0)

    /** Observes the number of indexed albums in the selected folder scope. */
    fun observeAlbumCount(
        serverId: ServerId,
        musicFolderId: String? = null,
    ): Flow<Int> = flowOf(0)

    /** Lightweight SQLite COUNT(*) observer for indexed artists. */
    fun observeArtistCount(serverId: ServerId): Flow<Int> =
        observeArtists(serverId).map { it.size }.distinctUntilChanged()

    /** Lightweight SQLite COUNT(*) observer for playlists. */
    fun observePlaylistCount(serverId: ServerId): Flow<Int> =
        observePlaylists(serverId).map { it.size }.distinctUntilChanged()

    /** Lightweight SQLite COUNT(*) observer for genres. */
    fun observeGenreCount(serverId: ServerId): Flow<Int> =
        observeGenres(serverId).map { it.size }.distinctUntilChanged()

    /** Lightweight SQLite COUNT(*) observer for total starred artists + albums + songs. */
    fun observeStarredCount(serverId: ServerId): Flow<Int> =
        observeStarred(serverId).map { it.artists.size + it.albums.size + it.songs.size }.distinctUntilChanged()

    /** Lightweight SQLite COUNT(*) observer for music folders. */
    fun observeMusicFolderCount(serverId: ServerId): Flow<Int> =
        observeMusicFolders(serverId).map { it.size }.distinctUntilChanged()

    suspend fun isFullSongSyncComplete(serverId: ServerId, musicFolderId: String? = null): Boolean = true
    /**
     * On-demand catalog backfill for online servers to populate Room's `songs` table.
     * Local folder servers are already indexed directly and return their current Room count.
     */
    suspend fun refreshAllSongs(
        serverId: ServerId,
        musicFolderId: String? = null,
        maxSongs: Int = 500,
        resetProgress: Boolean = false,
    ): Result<Int> = Result.success(0)

    /** Resumes the persisted full album-list cursor for the selected folder scope. */
    suspend fun refreshAllAlbums(
        serverId: ServerId,
        musicFolderId: String? = null,
        maxAlbums: Int = 500,
    ): Result<Int> = Result.success(0)

    /** Loads up to [maxCandidates] albums and aggregated Room signals for Home "Top Picks for You". */
    suspend fun loadTopPickAlbumCandidates(
        serverId: ServerId, musicFolderId: String? = null, nowEpochMs: Long = System.currentTimeMillis(),
        dailySeed: Long = 0L, maxCandidates: Int = 200,
    ): ImmutableList<HomeTopPickAlbumCandidate> = persistentListOf()

    /**
     * Inserts missing on-demand song stubs (including `sourcePayloadJson` and cross-refs) without
     * overwriting existing catalog metadata or favorite state.
     */
    suspend fun ensureSongStubs(songs: List<Song>) {}

    /**
     * One-shot Room read of a single persisted song (including `sourcePayloadJson`) by
     * `(serverId, songId)`.
     */
    suspend fun getSong(serverId: ServerId, songId: String): Song? = null

    /**
     * Persists a 1..5 star rating for `(serverId, songId)` in Room, or clears it (`null`) when
     * [rating] is `null` or `<= 0`.
     */
    suspend fun setSongRating(
        serverId: ServerId,
        songId: String,
        rating: Int?,
    ) {}

    /**
     * One-shot Room read of cached songs across [albumIds], grouped by `albumId`.
     */
    suspend fun getCachedSongsByAlbumIds(
        serverId: ServerId,
        albumIds: List<String>,
    ): Map<String, ImmutableList<Song>> = buildMap {
        albumIds.distinct().forEach { albumId ->
            val songs = getAlbumDetail(serverId, albumId)?.songs.orEmpty()
            if (songs.isNotEmpty()) put(albumId, songs.toImmutableList())
        }
    }

    /**
     * One-shot Room read of cached songs belonging to [artistId].
     */
    suspend fun getCachedSongsByArtist(
        serverId: ServerId,
        artistId: String,
    ): ImmutableList<Song> = persistentListOf()

    /**
     * Samples up to [limit] random cached artists scoped to [serverId] from Room with zero network traffic.
     */
    suspend fun getRandomArtists(
        serverId: ServerId,
        limit: Int = 16,
    ): ImmutableList<Artist> = persistentListOf()

    /**
     * Samples up to [limit] random cached songs scoped to [serverId] from Room with zero network traffic.
     */
    suspend fun getRandomSongs(
        serverId: ServerId,
        limit: Int = 20,
    ): ImmutableList<Song> = persistentListOf()

    /**
     * Pure Room read resolving cached `coverArtId` per normalized (trimmed lowercase) genre name
     * from local albums (`album_list_entries` BY_GENRE + `albums.genres`) and songs
     * (`song_genre_cross_ref`). Zero network traffic.
     */
    suspend fun getCachedGenreCoverArtIds(
        serverId: ServerId,
        musicFolderId: String? = null,
    ): Map<String, String> = emptyMap()

    /**
     * Lazily fetches a genre-matched `coverArtId` from Navidrome/OpenSubsonic using
     * background-priority `getAlbumList2(BY_GENRE, size = 1)` with `getRandomSongs(genre, size = 1)`
     * fallback (respecting `SubsonicRequestBudget`). Returns `null` when unavailable or empty.
     */
    suspend fun fetchRemoteGenreCoverArtId(
        serverId: ServerId,
        genre: String,
        musicFolderId: String? = null,
    ): String? = null
}

enum class LibraryDirectorySection { MUSIC_FOLDERS, GENRES, PLAYLISTS, ARTISTS }
