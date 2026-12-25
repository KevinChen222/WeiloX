package com.amplayer.navidrome.core.playback.sync

import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.source.MusicSource
import com.amplayer.navidrome.core.source.PluginAlbumDetail
import com.amplayer.navidrome.core.source.PluginArtistDetail
import com.amplayer.navidrome.core.source.PluginCollectionType
import com.amplayer.navidrome.core.source.PluginHomeShelfFeed
import com.amplayer.navidrome.core.source.PluginPlaylistDetail
import com.amplayer.navidrome.core.source.PluginRandomSongsRequest
import com.amplayer.navidrome.core.source.PluginRemotePlayQueue
import com.amplayer.navidrome.core.source.PluginSavePlayQueueRequest
import com.amplayer.navidrome.core.source.PluginScrobbleRequest
import com.amplayer.navidrome.core.source.PluginSearchResult
import com.amplayer.navidrome.core.source.PluginSearchType
import com.amplayer.navidrome.core.source.ResolvedStreamMedia
import com.amplayer.navidrome.core.source.SourceCapabilities
import com.amplayer.navidrome.core.source.SourceRegistry
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

internal open class StubMusicSource(
    override val serverId: ServerId,
    override val capabilities: SourceCapabilities = NAVIDROME_LIKE_CAPABILITIES,
    override val displayName: String = serverId.value,
) : MusicSource {
    override suspend fun loadHomeFeed(): Result<PluginHomeShelfFeed> = Result.success(PluginHomeShelfFeed())
    override suspend fun search(query: String, type: PluginSearchType, page: Int): Result<PluginSearchResult> =
        Result.success(PluginSearchResult(query = query, type = type, page = page))
    override suspend fun getAlbumDetail(album: Album, page: Int): Result<PluginAlbumDetail> =
        Result.failure(UnsupportedOperationException())
    override suspend fun getPlaylistDetail(playlist: Playlist, page: Int): Result<PluginPlaylistDetail> =
        Result.failure(UnsupportedOperationException())
    override suspend fun getArtistDetail(artist: Artist, page: Int): Result<PluginArtistDetail> =
        Result.failure(UnsupportedOperationException())
    override suspend fun resolveStream(song: Song, qualityTier: AudioQualityTier, forceRefresh: Boolean): ResolvedStreamMedia? =
        null

    companion object {
        val NAVIDROME_LIKE_CAPABILITIES: SourceCapabilities = SourceCapabilities.PLUGIN_DEFAULT.copy(
            supportsDownload = true,
            supportsStreamCache = true,
            supportsPreload = true,
            supportsFullCatalogSync = true,
            supportsScrobble = true,
            supportsSongLikeMutation = true,
            supportsCollectionSaveMutation = true,
            supportsSimilarSongs = true,
            supportsRandomSongs = true,
            supportsRemotePlayQueue = true,
        )
    }
}

internal class MapSourceRegistry(
    initialSources: Map<ServerId, MusicSource> = emptyMap(),
    private val dynamicFactory: ((ServerId) -> MusicSource?)? = null,
) : SourceRegistry {
    private val map = LinkedHashMap<ServerId, MusicSource>(initialSources)
    private val state = MutableStateFlow(map.values.toImmutableList())

    override val sources: StateFlow<ImmutableList<MusicSource>> = state

    fun register(source: MusicSource) {
        map[source.serverId] = source
        state.value = map.values.toImmutableList()
    }

    override fun getSource(serverId: ServerId): MusicSource? {
        map[serverId]?.let { return it }
        val created = dynamicFactory?.invoke(serverId) ?: return null
        map[serverId] = created
        state.value = map.values.toImmutableList()
        return created
    }

    override fun capabilitiesFor(serverId: ServerId): SourceCapabilities? = when {
        serverId.isLocalFolderId -> SourceCapabilities.LOCAL_FOLDER_DEFAULT
        else -> getSource(serverId)?.capabilities
    }

    override fun onActiveSourceSwitched(nextServerId: ServerId?) = Unit
}
