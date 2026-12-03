package com.amplayer.navidrome.core.model

import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.ImmutableMap
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf

/**
 * Lightweight reference to an artist inside OpenSubsonic multi-value `artists[]` / `albumArtists[]`.
 */
data class ArtistRef(
    val id: String,
    val name: String,
) {
    init {
        require(id.isNotBlank()) { "ArtistRef id must not be blank" }
        require(name.isNotBlank()) { "ArtistRef name must not be blank" }
    }
}

/**
 * Immutable domain model for an Artist scoped to a specific [ServerId].
 */
data class Artist(
    val id: String,
    val serverId: ServerId,
    val name: String,
    val sortName: String? = null,
    val albumCount: Int = 0,
    val coverArtId: String? = null,
    val artistImageUrl: String? = null,
    val isStarred: Boolean = false,
    val starredAtEpochMs: Long? = null,
    val roles: ImmutableList<String> = persistentListOf(),
) {
    init {
        require(id.isNotBlank()) { "Artist id must not be blank" }
        require(name.isNotBlank()) { "Artist name must not be blank" }
        require(albumCount >= 0) { "Artist albumCount must be >= 0" }
    }
}

/**
 * Immutable domain model for an Album supporting OpenSubsonic multi-value artists and genres.
 */
data class Album(
    val id: String,
    val serverId: ServerId,
    val title: String,
    val sortName: String? = null,
    val displayArtist: String,
    val artistId: String? = null,
    val artists: ImmutableList<ArtistRef> = persistentListOf(),
    val albumArtists: ImmutableList<ArtistRef> = persistentListOf(),
    val coverArtId: String? = null,
    val year: Int? = null,
    val genres: ImmutableList<String> = persistentListOf(),
    val songCount: Int = 0,
    val durationSec: Int = 0,
    val playCount: Long = 0L,
    val isStarred: Boolean = false,
    val starredAtEpochMs: Long? = null,
    val createdAtEpochMs: Long? = null,
    val isCompilation: Boolean = false,
    val discTitles: ImmutableMap<Int, String> = persistentMapOf(),
    val musicFolderId: String? = null,
    val copyright: String? = null,
) {
    init {
        require(id.isNotBlank()) { "Album id must not be blank" }
        require(title.isNotBlank()) { "Album title must not be blank" }
        require(songCount >= 0) { "Album songCount must be >= 0" }
        require(durationSec >= 0) { "Album durationSec must be >= 0" }
        require(playCount >= 0L) { "Album playCount must be >= 0" }
    }

    val primaryGenre: String?
        get() = genres.firstOrNull()

    /**
     * Resolves navigable artist targets in priority order:
     * OpenSubsonic `albumArtists[]` -> `artists[]` -> legacy `(artistId, displayArtist)`.
     */
    val effectiveArtists: ImmutableList<ArtistRef>
        get() = when {
            albumArtists.isNotEmpty() -> albumArtists
            artists.isNotEmpty() -> artists
            !artistId.isNullOrBlank() && displayArtist.isNotBlank() ->
                persistentListOf(ArtistRef(id = artistId, name = displayArtist))
            else -> persistentListOf()
        }

    val hasMultipleArtists: Boolean
        get() = effectiveArtists.size > 1
}

/**
 * Immutable domain model for a Song / Track scoped to a specific [ServerId].
 */
data class Song(
    val id: String,
    val serverId: ServerId,
    val title: String,
    val albumId: String? = null,
    val albumTitle: String? = null,
    val displayArtist: String,
    val artistId: String? = null,
    val artists: ImmutableList<ArtistRef> = persistentListOf(),
    val albumArtists: ImmutableList<ArtistRef> = persistentListOf(),
    val displayAlbumArtist: String? = null,
    val genres: ImmutableList<String> = persistentListOf(),
    val coverArtId: String? = null,
    val trackNumber: Int? = null,
    val discNumber: Int = 1,
    val year: Int? = null,
    val durationMs: Long = 0L,
    val sizeBytes: Long = 0L,
    val suffix: String? = null,
    val contentType: String? = null,
    val bitRateKbps: Int? = null,
    val bitDepth: Int? = null,
    val samplingRateHz: Int? = null,
    val channelCount: Int? = null,
    val replayGain: ReplayGainInfo? = null,
    val playCount: Long = 0L,
    val isStarred: Boolean = false,
    val starredAtEpochMs: Long? = null,
    val userRating: Int? = null,
    val path: String? = null,
    val musicFolderId: String? = null,
    val isExplicit: Boolean = false,
    val composers: ImmutableList<String> = persistentListOf(),
    val createdAtEpochMs: Long? = null,
) {
    init {
        require(id.isNotBlank()) { "Song id must not be blank" }
        require(title.isNotBlank()) { "Song title must not be blank" }
        require(discNumber >= 1) { "Song discNumber must be >= 1" }
        require(durationMs >= 0L) { "Song durationMs must be >= 0" }
        require(sizeBytes >= 0L) { "Song sizeBytes must be >= 0" }
        require(playCount >= 0L) { "Song playCount must be >= 0" }
        require(userRating == null || userRating in 1..5) { "userRating must be null or in 1..5" }
    }

    val durationSec: Int
        get() = (durationMs / 1_000L).toInt()

    val primaryGenre: String?
        get() = genres.firstOrNull()

    val audioFormat: AudioFormat
        get() = AudioFormat.fromSuffixOrMime(
            suffix = suffix?.takeIf { it.isNotBlank() } ?: AudioFormat.extractExtensionFromPath(path),
            contentType = contentType,
        )

    val isDolbyAtmos: Boolean
        get() = DolbyAtmosCodecMatcher.isDolbyAtmos(
            suffix = suffix?.takeIf { it.isNotBlank() } ?: AudioFormat.extractExtensionFromPath(path),
            contentType = contentType,
        )

    val sourceQualityBadge: AudioQualityBadge
        get() {
            val effectiveSuffix = suffix?.takeIf { it.isNotBlank() } ?: AudioFormat.extractExtensionFromPath(path)
            val format = audioFormat
            val atmos = DolbyAtmosCodecMatcher.isDolbyAtmos(
                suffix = effectiveSuffix,
                contentType = contentType,
            )
            val lossless = format.isLossless || AudioFormat.isAdditionalLossless(
                suffix = effectiveSuffix,
                contentType = contentType,
            )
            val fallbackCodecLabel = if (format == AudioFormat.UNKNOWN && !lossless && !atmos) {
                AudioFormat.resolveKnownCodecLabel(
                    suffix = effectiveSuffix,
                    contentType = contentType,
                )
            } else {
                null
            }
            return AudioQualityBadge.resolve(
                sourceFormat = format,
                bitRateKbps = bitRateKbps,
                bitDepth = bitDepth,
                samplingRateHz = samplingRateHz,
                isDolbyAtmos = atmos,
                codecLabel = fallbackCodecLabel,
                isLosslessSource = lossless,
            )
        }

    /**
     * Resolves navigable track artist targets: OpenSubsonic `artists[]`, falling back to
     * `albumArtists[]` or legacy `(artistId, displayArtist)`.
     */
    val effectiveArtists: ImmutableList<ArtistRef>
        get() = when {
            artists.isNotEmpty() -> artists
            albumArtists.isNotEmpty() -> albumArtists
            !artistId.isNullOrBlank() && displayArtist.isNotBlank() ->
                persistentListOf(ArtistRef(id = artistId, name = displayArtist))
            else -> persistentListOf()
        }

    val hasMultipleArtists: Boolean
        get() = effectiveArtists.size > 1
}

/**
 * Immutable domain model for a Playlist scoped to a specific [ServerId].
 */
data class Playlist(
    val id: String,
    val serverId: ServerId,
    val name: String,
    val comment: String? = null,
    val owner: String? = null,
    val isPublic: Boolean = false,
    val songCount: Int = 0,
    val durationSec: Int = 0,
    val coverArtId: String? = null,
    val createdAtEpochMs: Long? = null,
    val changedAtEpochMs: Long? = null,
    val isSmart: Boolean = false,
    val isReadOnly: Boolean = false,
) {
    init {
        require(id.isNotBlank()) { "Playlist id must not be blank" }
        require(name.isNotBlank()) { "Playlist name must not be blank" }
        require(songCount >= 0) { "Playlist songCount must be >= 0" }
        require(durationSec >= 0) { "Playlist durationSec must be >= 0" }
    }
}

/**
 * Immutable domain model for a Genre entry returned by `getGenres`.
 */
data class Genre(
    val name: String,
    val serverId: ServerId,
    val songCount: Int = 0,
    val albumCount: Int = 0,
) {
    init {
        require(name.isNotBlank()) { "Genre name must not be blank" }
        require(songCount >= 0) { "Genre songCount must be >= 0" }
        require(albumCount >= 0) { "Genre albumCount must be >= 0" }
    }
}

/**
 * Immutable domain model for a top-level Music Folder returned by `getMusicFolders`.
 */
data class MusicFolder(
    val id: String,
    val serverId: ServerId,
    val name: String,
) {
    init {
        require(id.isNotBlank()) { "MusicFolder id must not be blank" }
        require(name.isNotBlank()) { "MusicFolder name must not be blank" }
    }
}
