package com.amplayer.navidrome.core.model

import java.util.Locale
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
    val sourcePayloadJson: String? = null,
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
    val recordLabel: String? = null,
    val catalogNumber: String? = null,
    val releaseVersion: String? = null,
    val originalReleaseDate: String? = null,
    val musicBrainzId: String? = null,
    val sourcePayloadJson: String? = null,
    val releaseTypes: ImmutableList<String> = persistentListOf(),
    val description: String? = null,
    val isExplicit: Boolean? = null,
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

    @get:JvmSynthetic
    internal val memoizedAudioTraits: AudioTraitSummary by lazy(LazyThreadSafetyMode.PUBLICATION) {
        AudioTraitSummary.parseFromPayloadJson(sourcePayloadJson)
    }

    val audioTraits: AudioTraitSummary
        get() = memoizedAudioTraits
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
    val relativeDirectoryPath: String = "",
    val fileName: String = "",
    val isHiRes: Boolean = false,
    val recordLabel: String? = null,
    val catalogNumber: String? = null,
    val releaseVersion: String? = null,
    val originalReleaseDate: String? = null,
    val musicBrainzId: String? = null,
    val dynamicRangeDr: Int? = null,
    val dynamicRangeSource: String? = null,
    val cueFrameRate75Start: Long? = null,
    val cueFrameRate75End: Long? = null,
    val cuePregapFrames75: Long? = null,
    val bpm: Int? = null,
    val playedAtEpochMs: Long? = null,
    val expandAlbumOnSinglePlay: Boolean = false,
    val sourcePayloadJson: String? = null,
) {
    init {
        require(id.isNotBlank()) { "Song id must not be blank" }
        require(title.isNotBlank()) { "Song title must not be blank" }
        require(discNumber >= 1) { "Song discNumber must be >= 1" }
        require(durationMs >= 0L) { "Song durationMs must be >= 0" }
        require(sizeBytes >= 0L) { "Song sizeBytes must be >= 0" }
        require(playCount >= 0L) { "Song playCount must be >= 0" }
        require(userRating == null || userRating in 1..5) { "userRating must be null or in 1..5" }
        require(bpm == null || bpm > 0) { "Song bpm must be null or > 0" }
    }

    val durationSec: Int
        get() = (durationMs / 1_000L).toInt()

    val primaryGenre: String?
        get() = genres.firstOrNull()

    val audioFormat: AudioFormat
        get() = AudioFormat.fromSuffixOrMime(
            suffix = effectiveSuffix,
            contentType = contentType,
        )

    private val effectiveSuffix: String?
        get() = suffix?.takeIf { it.isNotBlank() } ?: AudioFormat.extractExtensionFromPath(path)

    val isDsdAudio: Boolean
        get() = isDsdAudioSource(effectiveSuffix, contentType)

    val isLosslessAudio: Boolean
        get() = audioFormat.isLossless ||
            AudioFormat.isAdditionalLossless(
                suffix = effectiveSuffix,
                contentType = contentType,
            ) ||
            (audioFormat == AudioFormat.UNKNOWN && (isHiRes || memoizedAudioTraits.hasLossless))

    val isEffectiveHiRes: Boolean
        get() = isHiRes ||
            (isDsdAudio && (samplingRateHz ?: 0) > 0) ||
            (isLosslessAudio &&
                (samplingRateHz ?: 0) >= AudioQualityBadge.HI_RES_MIN_SAMPLING_RATE_HZ)

    val canonicalCodecLabel: String?
        get() = resolveCanonicalCodecLabel(effectiveSuffix, contentType, audioFormat)

    val isDolbyAtmos: Boolean
        get() = DolbyAtmosCodecMatcher.isDolbyAtmos(
            suffix = effectiveSuffix,
            contentType = contentType,
        )

    val audioTraits: AudioTraitSummary
        get() = memoizedAudioTraits

    val hasSpatialAudio: Boolean
        get() = isDolbyAtmos || memoizedAudioTraits.hasDolbyAtmos

    val sourceQualityBadge: AudioQualityBadge
        get() {
            val effSuffix = effectiveSuffix
            val format = audioFormat
            val atmos = DolbyAtmosCodecMatcher.isDolbyAtmos(
                suffix = effSuffix,
                contentType = contentType,
            )
            val lossless = format.isLossless || AudioFormat.isAdditionalLossless(
                suffix = effSuffix,
                contentType = contentType,
            )
            val traits = memoizedAudioTraits
            if (!atmos && (isHiRes || (format == AudioFormat.UNKNOWN && traits.hasHiRes)) &&
                (lossless || format == AudioFormat.UNKNOWN)
            ) {
                return AudioQualityBadge.HiResLossless
            }
            val effectiveLossless = lossless || (format == AudioFormat.UNKNOWN && traits.hasLossless)
            val effectiveAtmos = atmos || (format == AudioFormat.UNKNOWN && !effectiveLossless && traits.hasDolbyAtmos)
            val fallbackCodecLabel = if (format == AudioFormat.UNKNOWN && !effectiveAtmos) {
                AudioFormat.resolveKnownCodecLabel(
                    suffix = effSuffix,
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
                isDolbyAtmos = effectiveAtmos,
                codecLabel = fallbackCodecLabel,
                isLosslessSource = effectiveLossless,
                isDsdSource = isDsdAudio,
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

    @get:JvmSynthetic
    internal val memoizedAudioTraits: AudioTraitSummary by lazy(LazyThreadSafetyMode.PUBLICATION) {
        AudioTraitSummary.parseFromPayloadJson(sourcePayloadJson)
    }

    @get:JvmSynthetic
    internal val memoizedPodcastEpisodeMeta: PodcastEpisodeMeta? by lazy(LazyThreadSafetyMode.PUBLICATION) {
        parsePodcastEpisodeMeta(
            sourcePayloadJson = sourcePayloadJson,
            albumId = albumId,
            albumTitle = albumTitle,
            songId = id,
        )
    }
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
    val sourcePayloadJson: String? = null,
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

/**
 * Persisted directory tree summary node for zero-SAF Room folder browsing.
 */
data class LocalFolderNodeSummary(
    val rootId: String,
    val relativePath: String,
    val parentPath: String,
    val name: String,
    val songCount: Int = 0,
    val subfolderCount: Int = 0,
    val coverSongId: String? = null,
    val coverArtId: String? = null,
    val updatedAtEpochMs: Long = 0L,
)

typealias LocalFolderBrowseNode = LocalFolderNodeSummary

/**
 * Room-backed directory listing for a local library root and relative directory path.
 */
data class LocalDirectoryListing(
    val rootId: String?,
    val currentPath: String,
    val folders: ImmutableList<LocalFolderNodeSummary> = persistentListOf(),
    val songs: ImmutableList<Song> = persistentListOf(),
)

/**
 * Technical specification filter for local library track browsing.
 */
data class LibraryTechFilter(
    val losslessOnly: Boolean = false,
    val hiResOnly: Boolean = false,
    val codec: String? = null,
    val minSampleRateHz: Int? = null,
    val minBitDepth: Int? = null,
    val channels: Int? = null,
) {
    val isActive: Boolean
        get() = losslessOnly ||
            hiResOnly ||
            !codec.isNullOrBlank() ||
            minSampleRateHz != null ||
            minBitDepth != null ||
            channels != null

    fun matches(song: Song): Boolean {
        if (losslessOnly && !song.isLosslessAudio) return false
        if (hiResOnly && !song.isEffectiveHiRes) return false
        val targetCodec = normalizeCodecFilterToken(codec)
        if (targetCodec != null) {
            val songCodec = song.canonicalCodecLabel?.uppercase(Locale.ROOT)
            val songSuffix = (song.suffix ?: AudioFormat.extractExtensionFromPath(song.path))
                ?.trim()
                ?.lowercase(Locale.ROOT)
                ?.removePrefix(".")
                ?.uppercase(Locale.ROOT)
            if (songCodec != targetCodec && songSuffix != targetCodec) {
                return false
            }
        }
        if (minSampleRateHz != null && (song.samplingRateHz ?: 0) < minSampleRateHz) return false
        if (minBitDepth != null && (song.bitDepth ?: 0) < minBitDepth) return false
        if (channels != null && song.channelCount != channels) return false
        return true
    }
}

/**
 * Available technical specification facets observed across the active local library.
 */
data class LocalTechFacets(
    val codecs: ImmutableList<String> = persistentListOf(),
    val sampleRatesHz: ImmutableList<Int> = persistentListOf(),
    val bitDepths: ImmutableList<Int> = persistentListOf(),
    val channelCounts: ImmutableList<Int> = persistentListOf(),
    val hasLossless: Boolean = false,
    val hasHiRes: Boolean = false,
)

fun isDsdAudioSource(suffix: String?, contentType: String?): Boolean {
    val ext = suffix?.trim()?.lowercase(Locale.ROOT)?.removePrefix(".")
    if (ext == "dsf" || ext == "dff") return true
    val mime = contentType?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT).orEmpty()
    return mime == "audio/dsd" || mime == "audio/x-dsd" || mime == "audio/dsf" ||
        mime == "audio/x-dsf" || mime == "audio/dff" || mime == "audio/x-dff"
}

fun resolveCanonicalCodecLabel(
    suffix: String?,
    contentType: String?,
    audioFormat: AudioFormat = AudioFormat.fromSuffixOrMime(suffix = suffix, contentType = contentType),
): String? {
    val ext = suffix?.trim()?.lowercase(Locale.ROOT)?.removePrefix(".")
    val mime = contentType?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT).orEmpty()
    if (isDsdAudioSource(ext, mime)) return "DSD"
    if (ext == "ape" || mime == "audio/ape" || mime == "audio/x-ape") return "APE"
    if (ext == "wv" || mime == "audio/wavpack" || mime == "audio/x-wavpack") return "WV"
    return when (audioFormat) {
        AudioFormat.FLAC -> "FLAC"
        AudioFormat.ALAC -> "ALAC"
        AudioFormat.WAV -> "WAV"
        AudioFormat.AIFF -> "AIFF"
        AudioFormat.OPUS -> "OPUS"
        AudioFormat.AAC -> "AAC"
        AudioFormat.MP3 -> "MP3"
        AudioFormat.OGG -> "OGG"
        AudioFormat.RAW -> null
        AudioFormat.UNKNOWN -> AudioFormat.resolveKnownCodecLabel(ext, contentType)?.uppercase(Locale.ROOT)
            ?: ext?.takeIf { it.isNotEmpty() }?.uppercase(Locale.ROOT)
    }
}

private fun normalizeCodecFilterToken(raw: String?): String? {
    val cleaned = raw?.trim()?.uppercase(Locale.ROOT)?.takeIf { it.isNotEmpty() } ?: return null
    return when (cleaned) {
        "WAVPACK" -> "WV"
        "DSF", "DFF" -> "DSD"
        "VORBIS" -> "OGG"
        "WAVE" -> "WAV"
        "AIF" -> "AIFF"
        else -> cleaned
    }
}
