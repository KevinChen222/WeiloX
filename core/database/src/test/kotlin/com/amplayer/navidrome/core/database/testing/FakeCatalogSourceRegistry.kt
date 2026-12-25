package com.amplayer.navidrome.core.database.testing

import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.AlbumWithSongs
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.ArtistWithAlbums
import com.amplayer.navidrome.core.model.Genre
import com.amplayer.navidrome.core.model.MusicFolder
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.PlaylistWithSongs
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.source.CatalogSyncPageRequest
import com.amplayer.navidrome.core.source.CatalogSyncPageResult
import com.amplayer.navidrome.core.source.MusicSource
import com.amplayer.navidrome.core.source.PluginAlbumDetail
import com.amplayer.navidrome.core.source.PluginArtistDetail
import com.amplayer.navidrome.core.source.PluginCatalogPage
import com.amplayer.navidrome.core.source.PluginPlaylistCreateRequest
import com.amplayer.navidrome.core.source.PluginPlaylistDetail
import com.amplayer.navidrome.core.source.PluginRandomSongsRequest
import com.amplayer.navidrome.core.source.PluginSearchResult
import com.amplayer.navidrome.core.source.PluginSearchType
import com.amplayer.navidrome.core.source.PluginUserPlaylistsPage
import com.amplayer.navidrome.core.source.ResolvedStreamMedia
import com.amplayer.navidrome.core.source.SourceCapabilities
import com.amplayer.navidrome.core.source.SourceRegistry
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

internal val FULL_SYNC_PLUGIN_CAPABILITIES: SourceCapabilities = SourceCapabilities.PLUGIN_DEFAULT.copy(
    supportsFullCatalogSync = true,
    supportsSearch = true,
    supportsMusicFolders = true,
    supportsGenres = true,
    supportsRandomSongs = true,
    supportsSimilarSongs = true,
    supportsUserPlaylists = true,
    supportsPlaylistCreate = true,
    supportsPlaylistEditTracks = true,
    supportsPlaylistMetadataUpdate = true,
    supportsPlaylistTrackReplacement = true,
)

internal class FakeCatalogMusicSource(
    override val serverId: ServerId,
    override val displayName: String = serverId.value,
    override val capabilities: SourceCapabilities = FULL_SYNC_PLUGIN_CAPABILITIES,
    var onSyncCatalogPage: (suspend (CatalogSyncPageRequest) -> CatalogSyncPageResult)? = null,
    var onGetAlbumDetail: (suspend (Album, Int) -> AlbumWithSongs)? = null,
    var onGetArtistDetail: (suspend (Artist, Int) -> ArtistWithAlbums)? = null,
    var onGetPlaylistDetail: (suspend (Playlist, Int) -> PlaylistWithSongs)? = null,
    var onGetUserPlaylists: (suspend (Int) -> PluginUserPlaylistsPage)? = null,
    var onGetGenres: (suspend () -> ImmutableList<Genre>)? = null,
    var onGetMusicFolders: (suspend () -> ImmutableList<MusicFolder>)? = null,
    var onGetRandomSongs: (suspend (PluginRandomSongsRequest) -> ImmutableList<Song>)? = null,
    var onSearch: (suspend (String, PluginSearchType, Int) -> PluginSearchResult)? = null,
) : MusicSource {
    var totalCalls: Int = 0
        private set

    override suspend fun resolveStream(
        song: Song,
        qualityTier: AudioQualityTier,
        forceRefresh: Boolean,
    ): ResolvedStreamMedia? = null

    override suspend fun syncCatalogPage(request: CatalogSyncPageRequest): Result<CatalogSyncPageResult> {
        totalCalls++
        val handler = onSyncCatalogPage
            ?: return Result.success(CatalogSyncPageResult(scope = request.scope, isEnd = true))
        return runCatching { handler(request) }
    }

    override suspend fun getAlbumDetail(album: Album, page: Int): Result<PluginAlbumDetail> {
        totalCalls++
        val handler = onGetAlbumDetail
            ?: return Result.failure(UnsupportedOperationException("No fake album detail"))
        return runCatching {
            val detail = handler(album, page)
            PluginAlbumDetail(album = detail.album, page = PluginCatalogPage(items = detail.songs, isEnd = true))
        }
    }

    override suspend fun getArtistDetail(artist: Artist, page: Int): Result<PluginArtistDetail> {
        totalCalls++
        val handler = onGetArtistDetail
            ?: return Result.failure(UnsupportedOperationException("No fake artist detail"))
        return runCatching {
            val detail = handler(artist, page)
            PluginArtistDetail(artist = detail.artist, albums = PluginCatalogPage(items = detail.albums, isEnd = true))
        }
    }

    override suspend fun getPlaylistDetail(playlist: Playlist, page: Int): Result<PluginPlaylistDetail> {
        totalCalls++
        val handler = onGetPlaylistDetail
            ?: return Result.failure(UnsupportedOperationException("No fake playlist detail"))
        return runCatching {
            val detail = handler(playlist, page)
            PluginPlaylistDetail(playlist = detail.playlist, page = PluginCatalogPage(items = detail.songs, isEnd = true))
        }
    }

    override suspend fun getUserPlaylists(page: Int): Result<PluginUserPlaylistsPage> {
        totalCalls++
        val handler = onGetUserPlaylists
            ?: return Result.success(PluginUserPlaylistsPage(created = persistentListOf(), isEnd = true))
        return runCatching { handler(page) }
    }

    override suspend fun getGenres(): Result<ImmutableList<Genre>> {
        totalCalls++
        val handler = onGetGenres ?: return Result.success(persistentListOf())
        return runCatching { handler() }
    }

    override suspend fun getMusicFolders(): Result<ImmutableList<MusicFolder>> {
        totalCalls++
        val handler = onGetMusicFolders ?: return Result.success(persistentListOf())
        return runCatching { handler() }
    }

    override suspend fun getRandomSongs(request: PluginRandomSongsRequest): Result<ImmutableList<Song>> {
        totalCalls++
        val handler = onGetRandomSongs ?: return Result.success(persistentListOf())
        return runCatching { handler(request) }
    }

    override suspend fun search(
        query: String,
        type: PluginSearchType,
        page: Int,
    ): Result<PluginSearchResult> {
        totalCalls++
        val handler = onSearch
            ?: return Result.success(PluginSearchResult(query = query, type = type, page = page, isEnd = true))
        return runCatching { handler(query, type, page) }
    }

    override suspend fun createPlaylist(request: PluginPlaylistCreateRequest): Result<Playlist> {
        totalCalls++
        return Result.failure(UnsupportedOperationException("createPlaylist not configured"))
    }
}

internal class FakeCatalogSourceRegistry(
    vararg initialSources: MusicSource,
) : SourceRegistry {
    private val map = LinkedHashMap<ServerId, MusicSource>().apply {
        initialSources.forEach { put(it.serverId, it) }
    }
    private val _sources = MutableStateFlow(map.values.toImmutableList())
    override val sources: StateFlow<ImmutableList<MusicSource>> = _sources.asStateFlow()

    fun register(source: MusicSource) {
        map[source.serverId] = source
        _sources.value = map.values.toImmutableList()
    }

    override fun getSource(serverId: ServerId): MusicSource? = map[serverId]

    override fun capabilitiesFor(serverId: ServerId): SourceCapabilities? =
        map[serverId]?.capabilities ?: super.capabilitiesFor(serverId)

    override fun onActiveSourceSwitched(nextServerId: ServerId?) = Unit
}
