package com.amplayer.navidrome.ui.common

import androidx.compose.runtime.Stable
import androidx.compose.runtime.staticCompositionLocalOf
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.ArtistRef
import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.Podcast
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import kotlinx.collections.immutable.ImmutableList

/**
 * Shell-provided song action facade exposed through [LocalSongActions] so browse, search,
 * detail, and player screens share one stable callback contract without repeating per-screen
 * song action lambdas.
 */
@Stable
interface SongActions {
    fun playNext(song: Song) {}
    fun playLater(song: Song) {}
    fun playSingleSongOnly(song: Song) {}
    fun toggleStar(song: Song) {}
    fun toggleStarAlbum(album: Album) {}
    fun toggleStarArtist(artist: Artist) {}
    fun showMediaInfo(song: Song) {}
    fun goToAlbum(serverId: ServerId, albumId: String) {}
    fun goToPodcast(serverId: ServerId, podcastId: String, fallbackPodcast: Podcast? = null) {}
    fun goToArtists(serverId: ServerId, artists: ImmutableList<ArtistRef>) {}
    fun downloadSong(song: Song) {}
    fun shareSong(song: Song) {}
    fun shareAlbum(album: Album) {}
    fun sharePlaylist(playlist: Playlist) {}
    fun rateSong(song: Song, rating: Int) {}
    fun canRateSong(song: Song): Boolean = false
    fun requestRateSong(song: Song) {}
}

internal fun SongActions.rateSongCallbackFor(song: Song): ((Song) -> Unit)? =
    if (canRateSong(song)) ::requestRateSong else null

internal object NoOpSongActions : SongActions

internal val LocalSongActions = staticCompositionLocalOf<SongActions> { NoOpSongActions }
