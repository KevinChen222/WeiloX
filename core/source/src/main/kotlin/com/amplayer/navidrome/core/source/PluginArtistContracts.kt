package com.amplayer.navidrome.core.source

import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.Song
import java.util.Locale
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf

/**
 * Normalized 2D focal point in `[0f, 1f]` image coordinates (`(0, 0)` top-left, `(1, 1)` bottom-right).
 */
data class PluginNormalizedPoint(
    val x: Float,
    val y: Float,
) {
    init {
        require(x.isFinite() && x in 0f..1f) { "PluginNormalizedPoint x must be in 0..1, was $x" }
        require(y.isFinite() && y in 0f..1f) { "PluginNormalizedPoint y must be in 0..1, was $y" }
    }
}

/**
 * Normalized subject bounding box in `[0f, 1f]` image coordinates that hero cropping should preserve.
 */
data class PluginNormalizedRect(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
) {
    init {
        require(left.isFinite() && left in 0f..1f) { "PluginNormalizedRect left must be in 0..1, was $left" }
        require(top.isFinite() && top in 0f..1f) { "PluginNormalizedRect top must be in 0..1, was $top" }
        require(right.isFinite() && right in 0f..1f) { "PluginNormalizedRect right must be in 0..1, was $right" }
        require(bottom.isFinite() && bottom in 0f..1f) { "PluginNormalizedRect bottom must be in 0..1, was $bottom" }
        require(left < right) { "PluginNormalizedRect left ($left) must be < right ($right)" }
        require(top < bottom) { "PluginNormalizedRect top ($top) must be < bottom ($bottom)" }
    }
}

/**
 * High-resolution artist hero artwork candidate with optional aspect/focal framing metadata.
 */
data class PluginArtistHeroImage(
    val url: String,
    val width: Int? = null,
    val height: Int? = null,
    val aspectRatio: Float? = null,
    val focalPoint: PluginNormalizedPoint? = null,
    val safeBox: PluginNormalizedRect? = null,
) {
    init {
        require(url.isNotBlank()) { "PluginArtistHeroImage url must not be blank" }
    }

    val effectiveAspectRatio: Float?
        get() = aspectRatio?.takeIf { it.isFinite() && it > 0f }
            ?: if (width != null && height != null && width > 0 && height > 0) {
                width.toFloat() / height.toFloat()
            } else {
                null
            }
}

/**
 * Declares whether the source supports reading or mutating server-side artist follow state.
 */
enum class PluginArtistFollowCapability(val wireValue: String) {
    UNSPECIFIED("unspecified"),
    READ_ONLY("readOnly"),
    READ_WRITE("readWrite"),
    NONE("none"),
    ;

    companion object {
        fun fromWireValue(raw: String?): PluginArtistFollowCapability? {
            val cleaned = raw?.trim()?.lowercase(Locale.ROOT)?.replace("-", "_")?.takeIf { it.isNotEmpty() }
                ?: return null
            return when (cleaned) {
                "unspecified" -> UNSPECIFIED
                "readonly", "read_only" -> READ_ONLY
                "readwrite", "read_write" -> READ_WRITE
                "none", "unsupported" -> NONE
                else -> entries.firstOrNull { it.name.equals(cleaned, ignoreCase = true) }
            }
        }
    }
}

/**
 * Optional per-artist action capabilities declared by a plugin `getArtistInfo(artist)` hook.
 */
data class PluginArtistActionCapabilities(
    val canPlay: Boolean? = null,
    val canShare: Boolean? = null,
    val followCapability: PluginArtistFollowCapability = PluginArtistFollowCapability.UNSPECIFIED,
    val isFollowed: Boolean? = null,
    val requiresAuthToFollow: Boolean = false,
)

/**
 * Optional artist biography, similar artists, hero artwork, curated highlights, and action
 * capabilities returned by a plugin `getArtistInfo(artist)` hook.
 */
data class PluginArtistInfo(
    val biography: String? = null,
    val similarArtists: ImmutableList<Artist> = persistentListOf(),
    val musicBrainzId: String? = null,
    val externalUrl: String? = null,
    val avatarUrl: String? = null,
    val heroImages: ImmutableList<PluginArtistHeroImage> = persistentListOf(),
    val aliases: ImmutableList<String> = persistentListOf(),
    val region: String? = null,
    val genres: ImmutableList<String> = persistentListOf(),
    val origin: String? = null,
    val birthDate: String? = null,
    val latestRelease: Album? = null,
    val featuredRelease: Album? = null,
    val topSongs: ImmutableList<Song> = persistentListOf(),
    val actions: PluginArtistActionCapabilities? = null,
) {
    val isEmpty: Boolean
        get() = biography.isNullOrBlank() &&
            similarArtists.isEmpty() &&
            musicBrainzId.isNullOrBlank() &&
            externalUrl.isNullOrBlank() &&
            avatarUrl.isNullOrBlank() &&
            heroImages.isEmpty() &&
            aliases.isEmpty() &&
            region.isNullOrBlank() &&
            genres.isEmpty() &&
            origin.isNullOrBlank() &&
            birthDate.isNullOrBlank() &&
            latestRelease == null &&
            featuredRelease == null &&
            topSongs.isEmpty() &&
            actions == null
}

/**
 * Semantic category for a declarative section returned by `getArtistSections(artistItem)`.
 */
enum class PluginArtistSectionKind(val wireValue: String) {
    TOP_SONGS("topSongs"),
    LATEST_RELEASE("latestRelease"),
    ALBUMS("albums"),
    SINGLES_AND_EPS("singlesAndEps"),
    SINGLES("singles"),
    EPS("eps"),
    COMPILATIONS("compilations"),
    LIVE("live"),
    REMIXES("remixes"),
    MIXTAPES("mixtapes"),
    APPEARS_ON("appearsOn"),
    ESSENTIAL_ALBUMS("essentialAlbums"),
    PLAYLISTS("playlists"),
    EDITORIAL("editorial"),
    SIMILAR_ARTISTS("similarArtists"),
    CUSTOM("custom"),
    ;

    companion object {
        fun fromWireValue(raw: String?): PluginArtistSectionKind {
            val cleaned = raw?.trim()?.lowercase(Locale.ROOT)?.replace("-", "_")?.takeIf { it.isNotEmpty() }
                ?: return CUSTOM
            return when (cleaned) {
                "topsongs", "top_songs" -> TOP_SONGS
                "latestrelease", "latest_release" -> LATEST_RELEASE
                "albums", "album" -> ALBUMS
                "singlesandeps", "singles_and_eps" -> SINGLES_AND_EPS
                "singles", "single" -> SINGLES
                "eps", "ep" -> EPS
                "compilations", "compilation" -> COMPILATIONS
                "live", "live_albums" -> LIVE
                "remixes", "remix" -> REMIXES
                "mixtapes", "mixtape" -> MIXTAPES
                "appearson", "appears_on" -> APPEARS_ON
                "essentialalbums", "essential_albums" -> ESSENTIAL_ALBUMS
                "playlists", "playlist", "sheets" -> PLAYLISTS
                "editorial", "picks", "featured" -> EDITORIAL
                "similarartists", "similar_artists" -> SIMILAR_ARTISTS
                else -> entries.firstOrNull {
                    it.wireValue.equals(cleaned, ignoreCase = true) ||
                        it.name.equals(cleaned, ignoreCase = true)
                } ?: CUSTOM
            }
        }
    }
}

/**
 * Pagination mode selected by a declarative artist section (`page` number or opaque `cursor`).
 */
enum class PluginArtistPaginationMode(val wireValue: String) {
    PAGE("page"),
    CURSOR("cursor"),
}

/**
 * Single declarative section on an artist detail page returned by `getArtistSections(artistItem)`.
 */
data class PluginArtistSectionSpec(
    val id: String,
    val kind: PluginArtistSectionKind,
    val title: String,
    val subtitle: String? = null,
    val itemType: PluginItemType,
    val items: ImmutableList<PluginShelfItem> = persistentListOf(),
    val isEnd: Boolean = true,
    val hasMore: Boolean = false,
    val paginationMode: PluginArtistPaginationMode = PluginArtistPaginationMode.PAGE,
    val nextPage: Int? = null,
    val nextCursor: String? = null,
) {
    init {
        require(id.isNotBlank()) { "PluginArtistSectionSpec id must not be blank" }
        require(title.isNotBlank()) { "PluginArtistSectionSpec title must not be blank" }
    }
}

/**
 * Complete declarative artist-page composition returned by `getArtistSections(artistItem)`.
 */
data class PluginArtistSectionsResult(
    val sections: ImmutableList<PluginArtistSectionSpec> = persistentListOf(),
    val latestRelease: Album? = null,
    val featuredRelease: Album? = null,
    val heroImages: ImmutableList<PluginArtistHeroImage> = persistentListOf(),
) {
    val isEmpty: Boolean
        get() = sections.isEmpty() &&
            latestRelease == null &&
            featuredRelease == null &&
            heroImages.isEmpty()
}

/**
 * Paginated follow-up page for a single declarative artist section returned by
 * `getArtistSectionItems(artistItem, sectionId, pageOrCursor)`.
 */
data class PluginArtistSectionPage(
    val sectionId: String,
    val itemType: PluginItemType,
    val items: ImmutableList<PluginShelfItem> = persistentListOf(),
    val page: Int? = null,
    val nextPage: Int? = null,
    val nextCursor: String? = null,
    val isEnd: Boolean = true,
) {
    init {
        require(sectionId.isNotBlank()) { "PluginArtistSectionPage sectionId must not be blank" }
    }
}
