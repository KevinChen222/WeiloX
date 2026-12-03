package com.amplayer.navidrome.local

import com.amplayer.navidrome.core.database.LocalPlaylistMember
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
    fun playlistId(key: String): String = "local-m3u:" + LocalAudioTagParser.stableId("pl", key)
    fun build(
        serverId: ServerId,
        playlists: List<LocalPlaylistFile>,
        physicalFiles: List<LocalAudioFileMetadata>,
        songs: List<Song>,
        expansion: LocalCueExpansion,
        onExternalMembers: (String, List<LocalPlaylistMember>) -> Unit = { _, _ -> },
    ): List<PlaylistWithSongs> {
        if (playlists.isEmpty()) return emptyList()
        val audioIndex = LocalAudioPathIndex(physicalFiles)
        val songsById = songs.associateBy { it.id }
        return playlists.distinctBy { it.uri }.map { file ->
            val id = playlistId(file.uri)
            val members = file.entries.flatMap { entry ->
                val match = audioIndex.match(entry.reference, file.relativeDir, file.sourceFolderUri)
                if (match == null) {
                    listOfNotNull(LocalAudioPathIndex.absoluteSource(entry.reference)?.let(LocalPlaylistMember::Absolute))
                } else {
                    expansion.songIdsFor(match).map(LocalPlaylistMember::Indexed)
                }
            }
            if (members.any { it is LocalPlaylistMember.Absolute }) onExternalMembers(id, members)
            val tracks = members.filterIsInstance<LocalPlaylistMember.Indexed>().mapNotNull { songsById[it.scanId] }
                .toImmutableList()
            PlaylistWithSongs(
                playlist = Playlist(
                    id = id,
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
