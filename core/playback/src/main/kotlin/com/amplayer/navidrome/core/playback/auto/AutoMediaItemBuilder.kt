package com.amplayer.navidrome.core.playback.auto

import android.content.Context
import android.net.Uri
import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.playback.R
import com.amplayer.navidrome.core.subsonic.CoverArtUrlProvider

/**
 * Builds Android Auto / WearOS Media3 [MediaItem] descriptors with bounded artwork URIs.
 */
@UnstableApi
internal class AutoMediaItemBuilder(
    private val coverArtUrlProvider: CoverArtUrlProvider,
    private val context: Context? = null,
) {
    fun browsableCategory(
        id: String,
        title: String,
        mediaType: Int,
    ): MediaItem = MediaItem.Builder()
        .setMediaId(id)
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(title)
                .setMediaType(mediaType)
                .setIsBrowsable(true)
                .setIsPlayable(false)
                .build(),
        )
        .build()

    suspend fun toPlayableSongItem(serverId: ServerId, song: Song): MediaItem {
        val artworkUri = song.coverArtId?.takeIf { it.isNotBlank() }?.let { coverId ->
            coverArtUrlProvider.buildCoverArtUrl(serverId, coverId, sizePx = AUTO_ARTWORK_SIZE_PX)
        }
        val metadata = MediaMetadata.Builder()
            .setTitle(song.title)
            .setArtist(song.displayArtist)
            .setAlbumTitle(song.albumTitle)
            .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
            .setIsBrowsable(false)
            .setIsPlayable(true)
            .apply {
                if (!artworkUri.isNullOrBlank()) setArtworkUri(Uri.parse(artworkUri))
            }
            .setExtras(
                Bundle().apply {
                    putString("amplayer.song_id", song.id)
                    putString("amplayer.server_id", serverId.value)
                },
            )
            .build()
        return MediaItem.Builder()
            .setMediaId("${AndroidAutoMediaTree.SONG_PREFIX}${song.id}")
            .setMediaMetadata(metadata)
            .build()
    }

    suspend fun toBrowsableAlbumItem(serverId: ServerId, album: Album): MediaItem {
        val artworkUri = album.coverArtId?.takeIf { it.isNotBlank() }?.let { coverId ->
            coverArtUrlProvider.buildCoverArtUrl(serverId, coverId, sizePx = AUTO_ARTWORK_SIZE_PX)
        }
        val metadata = MediaMetadata.Builder()
            .setTitle(album.title)
            .setArtist(album.displayArtist)
            .setMediaType(MediaMetadata.MEDIA_TYPE_ALBUM)
            .setIsBrowsable(true)
            .setIsPlayable(false)
            .apply {
                if (!artworkUri.isNullOrBlank()) setArtworkUri(Uri.parse(artworkUri))
            }
            .build()
        return MediaItem.Builder()
            .setMediaId("${AndroidAutoMediaTree.ALBUM_PREFIX}${album.id}")
            .setMediaMetadata(metadata)
            .build()
    }

    suspend fun toBrowsablePlaylistItem(serverId: ServerId, playlist: Playlist): MediaItem {
        val artworkUri = playlist.coverArtId?.takeIf { it.isNotBlank() }?.let { coverId ->
            coverArtUrlProvider.buildCoverArtUrl(serverId, coverId, sizePx = AUTO_ARTWORK_SIZE_PX)
        }
        val subtitle = context?.getString(R.string.playback_auto_playlist_song_count, playlist.songCount)
            ?: "${playlist.songCount} songs"
        val metadata = MediaMetadata.Builder()
            .setTitle(playlist.name)
            .setSubtitle(subtitle)
            .setMediaType(MediaMetadata.MEDIA_TYPE_PLAYLIST)
            .setIsBrowsable(true)
            .setIsPlayable(false)
            .apply {
                if (!artworkUri.isNullOrBlank()) setArtworkUri(Uri.parse(artworkUri))
            }
            .build()
        return MediaItem.Builder()
            .setMediaId("${AndroidAutoMediaTree.PLAYLIST_PREFIX}${playlist.id}")
            .setMediaMetadata(metadata)
            .build()
    }

    companion object {
        private const val AUTO_ARTWORK_SIZE_PX: Int = 512
    }
}
