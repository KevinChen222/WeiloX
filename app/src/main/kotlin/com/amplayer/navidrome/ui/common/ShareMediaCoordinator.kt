package com.amplayer.navidrome.ui.common

import android.content.Context
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.database.isDevicePlaylist
import com.amplayer.navidrome.core.designsystem.mochi.WeiloToastController
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.isPodcastEpisode
import com.amplayer.navidrome.core.pluginruntime.adapter.PluginShareUrlExtractor
import com.amplayer.navidrome.core.source.PluginShareTargetType
import com.amplayer.navidrome.core.source.SourceRegistry
import com.amplayer.navidrome.core.subsonic.SubsonicApiClient
import com.amplayer.navidrome.core.subsonic.SubsonicApiException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException

/**
 * Pure JVM decision output describing how a share action should be executed.
 */
internal sealed interface ShareResolutionDecision {
    data class ShareLink(
        val url: String,
        val title: String?,
        val text: String?,
        val createdOnServer: Boolean,
    ) : ShareResolutionDecision

    data class FallbackToText(
        val reason: FallbackReason,
    ) : ShareResolutionDecision

    enum class FallbackReason {
        SERVER_SHARING_DISABLED,
        NETWORK_OR_API_ERROR,
        OFFLINE_MODE,
        DIRECT_TEXT,
    }
}

/**
 * Unified coordinator for sharing songs, albums, and playlists across Subsonic servers,
 * plugin sources, and local folders.
 *
 * - Online Subsonic: creates a public share link via `SubsonicApiClient.createShare`, copies and
 *   opens the system share chooser, and falls back to plain-text share with an informative toast
 *   when sharing is disabled on the server or the request fails.
 * - Online Plugin: invokes `SourceRegistry.getShareLink` when supported, falls back to entity-level
 *   `shareUrl`/`webUrl`/`externalUrl`/`shareLink` in `sourcePayloadJson`, and falls back to
 *   plain-text share if no valid HTTP(S) URL is available.
 * - Local folder or Offline mode: shares formatted text directly via [ShareMediaHelper].
 */
@Singleton
class ShareMediaCoordinator @Inject constructor(
    private val subsonicApiClient: SubsonicApiClient,
    private val sourceRegistry: SourceRegistry,
) {
    suspend fun shareSong(
        context: Context,
        song: Song,
        isOfflineMode: Boolean,
        toastController: WeiloToastController? = null,
    ): Boolean {
        val fallbackText = ShareMediaHelper.formatSongShareText(
            songTitle = song.title,
            artist = song.displayArtist,
            albumTitle = song.albumTitle,
        )
        val chooserTitle = context.getString(R.string.bm_share_song_chooser)
        val targetType = if (song.isPodcastEpisode) {
            PluginShareTargetType.PODCAST_EPISODE
        } else {
            PluginShareTargetType.SONG
        }
        val decision = resolveShareDecision(
            serverId = song.serverId,
            targetType = targetType,
            itemId = song.id,
            itemTitle = song.title,
            description = fallbackText,
            sourcePayloadJson = song.sourcePayloadJson,
            isOfflineMode = isOfflineMode,
        )
        return executeDecision(
            context = context,
            decision = decision,
            defaultTitle = song.title,
            fallbackText = fallbackText,
            chooserTitle = chooserTitle,
            toastController = toastController,
            textShareAction = { ShareMediaHelper.shareSong(context, song, chooserTitle) },
        )
    }

    suspend fun shareAlbum(
        context: Context,
        album: Album,
        isOfflineMode: Boolean,
        toastController: WeiloToastController? = null,
    ): Boolean {
        val fallbackText = ShareMediaHelper.formatAlbumShareText(
            albumTitle = album.title,
            artist = album.displayArtist,
        )
        val chooserTitle = context.getString(R.string.bm_share_album_chooser)
        val decision = resolveShareDecision(
            serverId = album.serverId,
            targetType = PluginShareTargetType.ALBUM,
            itemId = album.id,
            itemTitle = album.title,
            description = fallbackText,
            sourcePayloadJson = album.sourcePayloadJson,
            isOfflineMode = isOfflineMode,
        )
        return executeDecision(
            context = context,
            decision = decision,
            defaultTitle = album.title,
            fallbackText = fallbackText,
            chooserTitle = chooserTitle,
            toastController = toastController,
            textShareAction = { ShareMediaHelper.shareAlbum(context, album, chooserTitle) },
        )
    }

    suspend fun sharePlaylist(
        context: Context,
        playlist: Playlist,
        isOfflineMode: Boolean,
        toastController: WeiloToastController? = null,
    ): Boolean {
        val fallbackText = ShareMediaHelper.formatPlaylistShareText(
            playlistName = playlist.name,
            owner = playlist.owner,
        )
        val chooserTitle = context.getString(R.string.share_playlist_chooser)
        val decision = if (playlist.isDevicePlaylist) {
            ShareResolutionDecision.FallbackToText(ShareResolutionDecision.FallbackReason.DIRECT_TEXT)
        } else {
            resolveShareDecision(
                serverId = playlist.serverId,
                targetType = PluginShareTargetType.PLAYLIST,
                itemId = playlist.id,
                itemTitle = playlist.name,
                description = fallbackText,
                sourcePayloadJson = playlist.sourcePayloadJson,
                isOfflineMode = isOfflineMode,
            )
        }
        return executeDecision(
            context = context,
            decision = decision,
            defaultTitle = playlist.name,
            fallbackText = fallbackText,
            chooserTitle = chooserTitle,
            toastController = toastController,
            textShareAction = { ShareMediaHelper.sharePlaylist(context, playlist, chooserTitle) },
        )
    }

    suspend fun shareArtist(
        context: Context,
        artist: com.amplayer.navidrome.core.model.Artist,
        isOfflineMode: Boolean,
        externalUrl: String? = null,
        toastController: WeiloToastController? = null,
    ): Boolean {
        val fallbackText = ShareMediaHelper.formatArtistShareText(artist.name)
        val chooserTitle = context.getString(R.string.share_artist_chooser)
        val decision = ArtistShareSupport.resolveArtistShareDecision(
            artist = artist,
            externalUrl = externalUrl,
            isOfflineMode = isOfflineMode,
            sourceRegistry = sourceRegistry,
        )
        return executeDecision(
            context = context,
            decision = decision,
            defaultTitle = artist.name,
            fallbackText = fallbackText,
            chooserTitle = chooserTitle,
            toastController = toastController,
            textShareAction = { ShareMediaHelper.shareArtist(context, artist, chooserTitle) },
        )
    }

    internal suspend fun resolveShareDecision(
        serverId: ServerId,
        targetType: PluginShareTargetType,
        itemId: String,
        itemTitle: String,
        description: String?,
        sourcePayloadJson: String?,
        isOfflineMode: Boolean,
    ): ShareResolutionDecision {
        if (serverId.isLocalFolderId) {
            return ShareResolutionDecision.FallbackToText(ShareResolutionDecision.FallbackReason.DIRECT_TEXT)
        }
        if (isOfflineMode) {
            return ShareResolutionDecision.FallbackToText(ShareResolutionDecision.FallbackReason.OFFLINE_MODE)
        }

        if (serverId.isSubsonicServerId) {
            return resolveSubsonicShare(
                serverId = serverId,
                itemId = itemId,
                itemTitle = itemTitle,
                description = description,
            )
        }

        if (serverId.isPluginId) {
            return resolvePluginShare(
                serverId = serverId,
                targetType = targetType,
                itemId = itemId,
                itemTitle = itemTitle,
                sourcePayloadJson = sourcePayloadJson,
            )
        }

        return ShareResolutionDecision.FallbackToText(ShareResolutionDecision.FallbackReason.DIRECT_TEXT)
    }

    private suspend fun resolveSubsonicShare(
        serverId: ServerId,
        itemId: String,
        itemTitle: String,
        description: String?,
    ): ShareResolutionDecision {
        return try {
            val share = subsonicApiClient.createShare(
                serverId = serverId,
                ids = listOf(itemId),
                description = description,
            )
            val validUrl = PluginShareUrlExtractor.normalizeValidHttpShareUrl(share.url)
            if (validUrl != null) {
                ShareResolutionDecision.ShareLink(
                    url = validUrl,
                    title = share.description ?: itemTitle,
                    text = description,
                    createdOnServer = true,
                )
            } else {
                ShareResolutionDecision.FallbackToText(
                    ShareResolutionDecision.FallbackReason.NETWORK_OR_API_ERROR,
                )
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (err: Throwable) {
            val reason = if (isSubsonicSharingDisabled(err)) {
                ShareResolutionDecision.FallbackReason.SERVER_SHARING_DISABLED
            } else {
                ShareResolutionDecision.FallbackReason.NETWORK_OR_API_ERROR
            }
            ShareResolutionDecision.FallbackToText(reason)
        }
    }

    private suspend fun resolvePluginShare(
        serverId: ServerId,
        targetType: PluginShareTargetType,
        itemId: String,
        itemTitle: String,
        sourcePayloadJson: String?,
    ): ShareResolutionDecision {
        val caps = sourceRegistry.capabilitiesFor(serverId)
        if (caps?.supportsShareLink == true) {
            val hookResult = try {
                sourceRegistry.getShareLink(
                    serverId = serverId,
                    targetType = targetType,
                    targetId = itemId,
                    targetPayloadJson = sourcePayloadJson,
                ).getOrNull()
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                null
            }
            val validHookUrl = PluginShareUrlExtractor.normalizeValidHttpShareUrl(hookResult?.url)
            if (validHookUrl != null) {
                return ShareResolutionDecision.ShareLink(
                    url = validHookUrl,
                    title = hookResult?.title ?: itemTitle,
                    text = hookResult?.text,
                    createdOnServer = false,
                )
            }
        }

        val payloadUrl = PluginShareUrlExtractor.extractShareUrl(sourcePayloadJson)
        if (payloadUrl != null) {
            return ShareResolutionDecision.ShareLink(
                url = payloadUrl,
                title = itemTitle,
                text = null,
                createdOnServer = false,
            )
        }

        return ShareResolutionDecision.FallbackToText(ShareResolutionDecision.FallbackReason.DIRECT_TEXT)
    }

    private fun executeDecision(
        context: Context,
        decision: ShareResolutionDecision,
        defaultTitle: String,
        fallbackText: String,
        chooserTitle: String,
        toastController: WeiloToastController?,
        textShareAction: () -> Boolean,
    ): Boolean = when (decision) {
        is ShareResolutionDecision.ShareLink -> {
            val launched = ShareMediaHelper.shareLink(
                context = context,
                url = decision.url,
                title = decision.title ?: defaultTitle,
                fallbackText = decision.text ?: fallbackText,
                chooserTitle = chooserTitle,
            )
            toastController?.showSuccess(
                context.getString(
                    if (decision.createdOnServer) {
                        R.string.share_link_created_copied
                    } else {
                        R.string.share_link_copied
                    },
                ),
            )
            launched
        }
        is ShareResolutionDecision.FallbackToText -> {
            val launched = textShareAction()
            when (decision.reason) {
                ShareResolutionDecision.FallbackReason.SERVER_SHARING_DISABLED ->
                    toastController?.showInfo(context.getString(R.string.share_link_server_disabled_fallback))
                ShareResolutionDecision.FallbackReason.NETWORK_OR_API_ERROR ->
                    toastController?.showInfo(context.getString(R.string.share_link_network_fallback))
                ShareResolutionDecision.FallbackReason.OFFLINE_MODE ->
                    toastController?.showInfo(context.getString(R.string.share_link_offline_fallback))
                ShareResolutionDecision.FallbackReason.DIRECT_TEXT -> Unit
            }
            launched
        }
    }

    companion object {
        internal fun isSubsonicSharingDisabled(error: Throwable): Boolean = when (error) {
            is SubsonicApiException -> error.code == SubsonicApiException.ERROR_NOT_AUTHORIZED ||
                error.code == SubsonicApiException.ERROR_GENERIC ||
                error.isAuthorizationError
            is UnsupportedOperationException -> true
            else -> false
        }
    }
}
