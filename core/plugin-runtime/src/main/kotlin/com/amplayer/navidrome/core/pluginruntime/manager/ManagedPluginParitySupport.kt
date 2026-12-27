package com.amplayer.navidrome.core.pluginruntime.manager

import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Genre
import com.amplayer.navidrome.core.model.MusicFolder
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.PlaylistWithSongs
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.pluginruntime.adapter.MusicFreePluginAdapter
import com.amplayer.navidrome.core.pluginruntime.adapter.PluginShareUrlExtractor
import com.amplayer.navidrome.core.pluginruntime.cache.PluginSnapshotCacheStore
import com.amplayer.navidrome.core.pluginruntime.pkg.PluginCodeBundle
import com.amplayer.navidrome.core.pluginruntime.security.PluginEncryptedStorage
import com.amplayer.navidrome.core.source.CatalogSyncPageRequest
import com.amplayer.navidrome.core.source.CatalogSyncPageResult
import com.amplayer.navidrome.core.source.InstalledPlugin
import com.amplayer.navidrome.core.source.PluginAnimatedArtworkSpec
import com.amplayer.navidrome.core.source.PluginPlaybackContinuationContext
import com.amplayer.navidrome.core.source.PluginPlaybackContinuationResult
import com.amplayer.navidrome.core.source.PluginPlaylistMetadataPatch
import com.amplayer.navidrome.core.source.PluginPlaylistReplaceRequest
import com.amplayer.navidrome.core.source.PluginRandomSongsRequest
import com.amplayer.navidrome.core.source.PluginScrobbleRequest
import com.amplayer.navidrome.core.source.PluginShareCreateOptions
import com.amplayer.navidrome.core.source.PluginShareLinkResult
import com.amplayer.navidrome.core.source.PluginShareRecord
import com.amplayer.navidrome.core.source.PluginShareTargetType
import com.amplayer.navidrome.core.source.ResolvedArtworkMedia
import kotlinx.collections.immutable.ImmutableList

/**
 * Helper delegate backing cover art resolution, scrobble, radio discovery, extended playlist
 * mutations, share management, and `CatalogSyncFacet` calls for [ManagedPluginMusicSource].
 */
internal class ManagedPluginParitySupport(
    private val pluginSnapshot: InstalledPlugin,
    private val serverId: ServerId,
    private val bundleProvider: () -> PluginCodeBundle,
    private val musicFreeAdapter: MusicFreePluginAdapter,
    private val snapshotCacheStore: PluginSnapshotCacheStore?,
    private val encryptedStorage: PluginEncryptedStorage?,
    private val vars: () -> Map<String, String>,
    private val accountScope: () -> String,
    private val isScopeStillActive: (String) -> Boolean,
) {
    private val pluginId: String = pluginSnapshot.pluginId

    suspend fun resolveCoverArtCandidates(coverArtId: String, sizePx: Int?): Result<List<ResolvedArtworkMedia>> =
        runSuspendCatching {
            val bundle = bundleProvider()
            musicFreeAdapter.getCoverArt(
                pluginId = pluginId,
                scriptCode = bundle.entryCode,
                userVariables = vars(),
                coverArtId = coverArtId,
                sizePx = sizePx,
                requestHeaders = pluginSnapshot.requestHeaders,
                storageLookup = { key -> encryptedStorage?.getString(pluginId, key) },
                codeBundle = bundle,
            )
        }

    suspend fun scrobble(request: PluginScrobbleRequest): Result<Boolean> = runSuspendCatching {
        val bundle = bundleProvider()
        musicFreeAdapter.scrobble(pluginId, bundle.entryCode, vars(), request, bundle)
    }

    suspend fun getSimilarSongs(song: Song, count: Int): Result<ImmutableList<Song>> = runSuspendCatching {
        val bundle = bundleProvider()
        musicFreeAdapter.getSimilarSongs(pluginId, serverId, bundle.entryCode, vars(), song, count, bundle)
    }

    suspend fun getPlaybackContinuation(
        song: Song,
        context: PluginPlaybackContinuationContext,
    ): Result<PluginPlaybackContinuationResult> = runSuspendCatching {
        val bundle = bundleProvider()
        musicFreeAdapter.getPlaybackContinuation(pluginId, serverId, bundle.entryCode, vars(), song, context, bundle)
    }

    suspend fun getRandomSongs(request: PluginRandomSongsRequest): Result<ImmutableList<Song>> = runSuspendCatching {
        val bundle = bundleProvider()
        musicFreeAdapter.getRandomSongs(pluginId, serverId, bundle.entryCode, vars(), request, bundle)
    }

    suspend fun updatePlaylistMetadata(playlist: Playlist, patch: PluginPlaylistMetadataPatch): Result<Playlist> {
        val scopeBefore = accountScope()
        return runSuspendCatching {
            val bundle = bundleProvider()
            musicFreeAdapter.updatePlaylistMetadata(pluginId, serverId, bundle.entryCode, vars(), playlist, patch, bundle)
        }.onSuccess {
            if (isScopeStillActive(scopeBefore)) snapshotCacheStore?.invalidateUserPlaylists(pluginId, scopeBefore)
        }
    }

    suspend fun replacePlaylistTracks(
        playlist: Playlist,
        songs: List<Song>,
        request: PluginPlaylistReplaceRequest,
    ): Result<PlaylistWithSongs> {
        val scopeBefore = accountScope()
        return runSuspendCatching {
            val bundle = bundleProvider()
            musicFreeAdapter.replacePlaylistTracks(pluginId, serverId, bundle.entryCode, vars(), playlist, songs, request, bundle)
        }.onSuccess {
            if (isScopeStillActive(scopeBefore)) snapshotCacheStore?.invalidateUserPlaylists(pluginId, scopeBefore)
        }
    }

    suspend fun removeSongsFromPlaylist(playlist: Playlist, songs: List<Song>, songIndexes: List<Int>): Result<Unit> {
        val scopeBefore = accountScope()
        return runSuspendCatching {
            val bundle = bundleProvider()
            musicFreeAdapter.removeSongsFromPlaylist(pluginId, bundle.entryCode, vars(), playlist, songs, bundle, songIndexes)
        }.onSuccess {
            if (isScopeStillActive(scopeBefore)) snapshotCacheStore?.invalidateUserPlaylists(pluginId, scopeBefore)
        }
    }

    suspend fun getShareLink(
        targetType: PluginShareTargetType,
        targetId: String,
        targetPayloadJson: String?,
        options: PluginShareCreateOptions?,
    ): Result<PluginShareLinkResult?> = runSuspendCatching {
        val bundle = bundleProvider()
        musicFreeAdapter.getShareLink(pluginId, bundle.entryCode, vars(), targetType, targetId, targetPayloadJson, bundle, options)
            ?: PluginShareUrlExtractor.extractShareUrl(targetPayloadJson)?.let { PluginShareLinkResult(url = it) }
    }

    suspend fun listShares(): Result<ImmutableList<PluginShareRecord>> = runSuspendCatching {
        val bundle = bundleProvider()
        musicFreeAdapter.listShares(pluginId, serverId, bundle.entryCode, vars(), bundle)
    }

    suspend fun deleteShare(shareId: String): Result<Boolean> = runSuspendCatching {
        val bundle = bundleProvider()
        musicFreeAdapter.deleteShare(pluginId, bundle.entryCode, vars(), shareId, bundle)
    }

    suspend fun getMusicFolders(): Result<ImmutableList<MusicFolder>> = runSuspendCatching {
        val bundle = bundleProvider()
        musicFreeAdapter.getMusicFolders(pluginId, serverId, bundle.entryCode, vars(), bundle)
    }

    suspend fun getGenres(): Result<ImmutableList<Genre>> = runSuspendCatching {
        val bundle = bundleProvider()
        musicFreeAdapter.getGenres(pluginId, serverId, bundle.entryCode, vars(), bundle)
    }

    suspend fun syncCatalogPage(request: CatalogSyncPageRequest): Result<CatalogSyncPageResult> = runSuspendCatching {
        val bundle = bundleProvider()
        musicFreeAdapter.syncCatalogPage(pluginId, serverId, bundle.entryCode, vars(), request, bundle)
    }

    suspend fun getAnimatedArtwork(album: Album): Result<PluginAnimatedArtworkSpec?> = runSuspendCatching {
        val bundle = bundleProvider()
        musicFreeAdapter.getAnimatedArtwork(
            pluginId = pluginId,
            scriptCode = bundle.entryCode,
            userVariables = vars(),
            album = album,
            requestHeaders = pluginSnapshot.requestHeaders,
            storageLookup = { key -> encryptedStorage?.getString(pluginId, key) },
            codeBundle = bundle,
        )
    }
}
