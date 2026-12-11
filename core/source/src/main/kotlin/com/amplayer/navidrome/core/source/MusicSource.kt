package com.amplayer.navidrome.core.source

import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.PlaylistWithSongs
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.ImmutableSet
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentSetOf
import kotlinx.coroutines.flow.StateFlow

/**
 * Session-switch isolation hook wired into `ServerSessionCoordinator.registerIsolationListener`
 * so switching active sources immediately cancels in-flight JS/HTTP work from the previous source.
 */
interface PluginSessionIsolator {
    fun onActiveSourceSwitched(nextServerId: ServerId?)
}

/**
 * Playback state snapshot published by a [DelegatedPlaybackBackend].
 */
data class DelegatedPlaybackSnapshot(
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val currentSongId: String? = null,
    val errorMessage: String? = null,
)

/**
 * Narrow, 0-Media3 playback contract reserved for source-owned DRM backends
 * (`PlaybackBackendMode.DELEGATED_DRM`).
 */
interface DelegatedPlaybackBackend {
    val serverId: ServerId
    val state: StateFlow<DelegatedPlaybackSnapshot>

    suspend fun prepareAndPlay(song: Song, startPositionMs: Long = 0L): Result<Unit>
    suspend fun play(): Result<Unit>
    suspend fun pause(): Result<Unit>
    suspend fun seekTo(positionMs: Long): Result<Unit>
    suspend fun stop(): Result<Unit>
    fun release()
}

/**
 * Unified platform-agnostic contract for a dynamically pluggable audio source (`plugin:<id>` or
 * future external backends).
 */
interface MusicSource {
    val serverId: ServerId
    val displayName: String
    val capabilities: SourceCapabilities
    val supportedSearchTypes: ImmutableSet<PluginSearchType>
        get() = persistentSetOf()

    suspend fun loadHomeFeed(): Result<PluginHomeShelfFeed> =
        Result.success(PluginHomeShelfFeed())

    suspend fun search(
        query: String,
        type: PluginSearchType,
        page: Int = 1,
    ): Result<PluginSearchResult> =
        Result.success(PluginSearchResult(query = query, type = type, page = page, isEnd = true))

    suspend fun getAlbumDetail(
        album: Album,
        page: Int = 1,
    ): Result<PluginAlbumDetail> =
        Result.failure(UnsupportedOperationException("Album detail unsupported by ${serverId.value}"))

    suspend fun getPlaylistDetail(
        playlist: Playlist,
        page: Int = 1,
    ): Result<PluginPlaylistDetail> =
        Result.failure(UnsupportedOperationException("Playlist detail unsupported by ${serverId.value}"))

    suspend fun getArtistDetail(
        artist: Artist,
        page: Int = 1,
    ): Result<PluginArtistDetail> =
        Result.failure(UnsupportedOperationException("Artist detail unsupported by ${serverId.value}"))

    suspend fun getArtistWorks(
        artist: Artist,
        type: PluginSearchType = PluginSearchType.SONG,
        page: Int = 1,
    ): Result<PluginSearchResult> =
        Result.failure(UnsupportedOperationException("Artist works unsupported by ${serverId.value}"))

    suspend fun getRecommendSheetTags(): Result<PluginRecommendTagGroups> =
        Result.success(PluginRecommendTagGroups())

    suspend fun getRecommendSheetsByTag(
        tag: PluginRecommendTag?,
        page: Int = 1,
    ): Result<PluginCatalogPage<Playlist>> =
        Result.success(PluginCatalogPage(items = persistentListOf(), page = page, isEnd = true))

    suspend fun getTopLists(): Result<ImmutableList<PluginTopListGroup>> =
        Result.success(persistentListOf())

    suspend fun getTopListDetail(
        topList: Playlist,
        page: Int = 1,
    ): Result<PluginPlaylistDetail> = getPlaylistDetail(topList, page)

    suspend fun importMusicSheet(urlLike: String): Result<PlaylistWithSongs> =
        Result.failure(UnsupportedOperationException("Import music sheet unsupported by ${serverId.value}"))

    suspend fun importMusicItem(urlLike: String): Result<Song> =
        Result.failure(UnsupportedOperationException("Import music item unsupported by ${serverId.value}"))

    suspend fun resolveStream(
        song: Song,
        qualityTier: AudioQualityTier = AudioQualityTier.HIGH,
        forceRefresh: Boolean = false,
    ): ResolvedStreamMedia?

    suspend fun resolveArtwork(
        coverArtId: String,
        sizePx: Int? = null,
    ): ResolvedArtworkMedia? = null

    suspend fun fetchRawLyrics(song: Song): PluginRawLyrics? = null

    fun cancelInFlightWork() {}
}

/**
 * Live registry of active pluggable [MusicSource] instances, providing synchronous capability
 * queries for playback/cache/preload paths and delegating browse/search/detail operations by [ServerId].
 */
interface SourceRegistry : PluginSessionIsolator {
    val sources: StateFlow<ImmutableList<MusicSource>>

    fun getSource(serverId: ServerId): MusicSource?

    /**
     * Non-blocking capability lookup safe to call from synchronous playback planning and preload
     * checks. Returns `null` when [serverId] is an unregistered or disabled plugin source.
     */
    fun capabilitiesFor(serverId: ServerId): SourceCapabilities? = when {
        serverId.isLocalFolderId -> SourceCapabilities.LOCAL_FOLDER_DEFAULT
        serverId.isSubsonicServerId -> SourceCapabilities.SUBSONIC_DEFAULT
        else -> getSource(serverId)?.capabilities
    }

    fun delegatedPlaybackBackend(serverId: ServerId): DelegatedPlaybackBackend? = null

    suspend fun loadHomeFeed(serverId: ServerId): Result<PluginHomeShelfFeed> =
        getSource(serverId)?.loadHomeFeed()
            ?: Result.failure(IllegalStateException("No active source registered for ${serverId.value}"))

    suspend fun search(
        serverId: ServerId,
        query: String,
        type: PluginSearchType,
        page: Int = 1,
    ): Result<PluginSearchResult> =
        getSource(serverId)?.search(query = query, type = type, page = page)
            ?: Result.failure(IllegalStateException("No active source registered for ${serverId.value}"))

    suspend fun getAlbumDetail(
        serverId: ServerId,
        album: Album,
        page: Int = 1,
    ): Result<PluginAlbumDetail> =
        getSource(serverId)?.getAlbumDetail(album = album, page = page)
            ?: Result.failure(IllegalStateException("No active source registered for ${serverId.value}"))

    suspend fun getPlaylistDetail(
        serverId: ServerId,
        playlist: Playlist,
        page: Int = 1,
    ): Result<PluginPlaylistDetail> =
        getSource(serverId)?.getPlaylistDetail(playlist = playlist, page = page)
            ?: Result.failure(IllegalStateException("No active source registered for ${serverId.value}"))

    suspend fun getArtistDetail(
        serverId: ServerId,
        artist: Artist,
        page: Int = 1,
    ): Result<PluginArtistDetail> =
        getSource(serverId)?.getArtistDetail(artist = artist, page = page)
            ?: Result.failure(IllegalStateException("No active source registered for ${serverId.value}"))
}
