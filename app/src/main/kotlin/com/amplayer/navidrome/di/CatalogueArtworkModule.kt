package com.amplayer.navidrome.di

import com.amplayer.navidrome.core.database.dao.AlbumDao
import com.amplayer.navidrome.core.database.dao.SongDao
import com.amplayer.navidrome.core.database.mapper.toDomain
import com.amplayer.navidrome.core.designsystem.cover.CoverArtworkAlbumLookup
import com.amplayer.navidrome.core.subsonic.CoverArtworkAlbum
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/** Indexed, server-scoped Room lookups for existing artwork-only browse requests. */
@Module
@InstallIn(SingletonComponent::class)
internal object CatalogueArtworkModule {
    @Provides
    fun albumLookup(songs: SongDao, albums: AlbumDao): CoverArtworkAlbumLookup =
        CoverArtworkAlbumLookup { server, art ->
            val ids = artworkEntityCandidates(art)
            val song = if (art.startsWith("al-")) null else {
                songs.getSongsByIds(server.value, ids).firstOrNull { it.song.coverArtId == art }
            }
            if (song != null) {
                CoverArtworkAlbum.from(song.toDomain())
            } else {
                ids.firstNotNullOfOrNull { id ->
                    albums.getAlbum(server.value, id)?.takeIf { it.album.coverArtId == art }
                        ?.let { CoverArtworkAlbum.from(it.toDomain()) }
                }
            }
        }
}

// Navidrome can append a cache-busting timestamp to al-<id> and mf-<id>.
// A candidate is used only if the catalogue row confirms the complete artwork ID.
internal fun artworkEntityCandidates(art: String): List<String> {
    if (!art.startsWith("mf-") && !art.startsWith("al-")) return listOf(art)
    val bare = art.substring(3)
    return listOf(bare.substringBeforeLast('_', bare), bare, art).filter(String::isNotBlank).distinct()
}
