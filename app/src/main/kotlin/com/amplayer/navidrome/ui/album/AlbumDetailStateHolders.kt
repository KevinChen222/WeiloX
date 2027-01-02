package com.amplayer.navidrome.ui.album

import androidx.compose.runtime.Immutable
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.AudioQualityBadge
import com.amplayer.navidrome.core.model.Song
import kotlinx.collections.immutable.ImmutableSet
import kotlinx.collections.immutable.persistentSetOf

@Immutable
data class AlbumDownloadState(
    val offlineMode: Boolean = false,
    val downloadedSongIds: ImmutableSet<String> = persistentSetOf(),
    val onDownloadAlbum: ((Album, List<Song>) -> Unit)? = null,
    val onDownloadSong: ((Song) -> Unit)? = null,
)

@Immutable
data class AlbumDetailCollectionActions(
    val onPlayAlbum: (Album, List<Song>, startIndex: Int, shuffle: Boolean) -> Unit,
    val onToggleFavoriteAlbum: ((Album) -> Unit)? = null,
    val onPlayAlbumNext: ((List<Song>) -> Unit)? = null,
    val onPlayAlbumLater: ((List<Song>) -> Unit)? = null,
    val onOpenLyricsShare: ((Song) -> Unit)? = null,
)

@Immutable
data class AlbumHeroPresentationState(
    val albumDescription: String? = null,
    val albumQualityBadge: AudioQualityBadge? = null,
)
