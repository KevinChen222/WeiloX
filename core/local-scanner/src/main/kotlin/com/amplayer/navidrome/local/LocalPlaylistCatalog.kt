package com.amplayer.navidrome.local

import com.amplayer.navidrome.core.model.Playlist
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.subsonic.model.PlaylistWithSongs
import kotlinx.collections.immutable.toImmutableList

internal data class LocalPlaylistFile(
    val uri: String,
    val displayName: String,
    val relativeDir: String,
    val sourceFolderUri: String,
    val entries: List<LocalM3uEntry>,
)

/** Joins playlist references to this scan's catalog without opening the audio a second time. */
internal object LocalPlaylistCatalog {
    fun build(
        serverId: ServerId,
        playlists: List<LocalPlaylistFile>,
        physicalFiles: List<LocalAudioFileMetadata>,
        songs: List<Song>,
        expansion: LocalCueExpansion,
    ): List<PlaylistWithSongs> {
        if (playlists.isEmpty()) return emptyList()
        val audioIndex = LocalAudioPathIndex(physicalFiles)
        val songsById = songs.associateBy { it.id }
        return playlists.distinctBy { it.uri }.map { file ->
            val tracks = LocalM3uParser.match(file.entries, file.relativeDir, file.sourceFolderUri, audioIndex)
                .flatMap { expansion.songIdsFor(it) }.mapNotNull(songsById::get).toImmutableList()
            PlaylistWithSongs(
                playlist = Playlist(
                    id = "local-m3u:" + LocalAudioTagParser.stableId("pl", file.uri),
                    serverId = serverId,
                    name = file.displayName.substringBeforeLast('.').ifBlank { file.displayName },
                    songCount = tracks.size,
                    durationSec = (tracks.sumOf { it.durationMs } / 1_000).coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
                    coverArtId = tracks.firstNotNullOfOrNull { it.coverArtId },
                ),
                songs = tracks,
            )
        }
    }
}
