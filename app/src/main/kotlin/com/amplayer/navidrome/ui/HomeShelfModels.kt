package com.amplayer.navidrome.ui

import android.content.Context
import androidx.compose.runtime.Immutable
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.model.Album as DomainAlbum
import com.amplayer.navidrome.core.model.Artist as DomainArtist
import com.amplayer.navidrome.core.model.Genre as DomainGenre
import com.amplayer.navidrome.core.model.Playlist as DomainPlaylist
import com.amplayer.navidrome.core.model.Podcast as DomainPodcast
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song as DomainSong
import com.amplayer.navidrome.core.model.isPodcastEpisode
import com.amplayer.navidrome.data.HomeSectionKey
import com.amplayer.navidrome.data.recommendations.isHiddenSystemRecommendationPlaylist
import com.amplayer.navidrome.ui.common.formatPodcastCompactMeta
import com.amplayer.navidrome.ui.navigation.AlbumZoomEditorialOverlay
import java.util.Locale
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList

/**
 * Stable section identifiers shared between [HomeSectionSpec] and [ListenNowScrollStates].
 */
internal object ListenNowSectionIds {
    const val RECENT: String = "recent"
    const val NEWEST: String = "newest"
    const val FREQUENT: String = "frequent"
    const val STARRED: String = "starred"
    const val RANDOM: String = "random"
    const val RANDOM_SONGS: String = "random_songs"
    const val RANDOM_ARTISTS: String = "random_artists"
    const val ARTIST_RADIO: String = "artist_radio"
    const val PLAYLISTS: String = "playlists"
    const val GENRES: String = "genres"
    const val STARRED_SONGS: String = "starred_songs"
}

private const val HERO_LABEL_ZH_DAILY_REC = "\u6BCF\u65E5\u63A8\u8350"
private const val HERO_LABEL_ZH_OFFICIAL_DAILY = "\u5B98\u65B9\u65E5\u63A8"
private const val HERO_LABEL_ZH_SHORT_DAILY = "\u65E5\u63A8"

/**
 * Returns `true` when [label] carries a Daily Recommendations badge/eyebrow.
 * Reserved strictly for Slot 0 (`DailyRecommendationsHeroCard`) and stripped from Hero slots `1..N`.
 */
internal fun isDailyRecommendationHeroLabel(label: String?): Boolean {
    val normalized = label?.trim()?.lowercase().orEmpty()
    if (normalized.isEmpty()) return false
    return normalized == HERO_LABEL_ZH_DAILY_REC ||
        normalized.contains(HERO_LABEL_ZH_DAILY_REC) ||
        normalized == HERO_LABEL_ZH_OFFICIAL_DAILY ||
        normalized.contains(HERO_LABEL_ZH_SHORT_DAILY) ||
        normalized == "daily recommendations" ||
        normalized == "official daily"
}

/**
 * Strips any Daily Recommendations eyebrow from non-Slot-0 Hero items while preserving clean
 * genre/chart eyebrows.
 */
internal fun sanitizeHeroCardEyebrow(rawEyebrow: String?): String {
    val trimmed = rawEyebrow?.trim().orEmpty()
    if (trimmed.isEmpty() || isDailyRecommendationHeroLabel(trimmed)) return ""
    return trimmed
}

private fun localizeDefaultEyebrow(raw: String, context: Context? = AppContextMenuLocaleBridge.currentContext): String {
    if (context == null) return raw
    return when (raw) {
        HomeShelfItem.DEFAULT_ALBUM_EYEBROW -> context.getString(R.string.bm_home_eyebrow_featured)
        HomeShelfItem.DEFAULT_PLAYLIST_EYEBROW -> context.getString(R.string.bm_home_eyebrow_playlist)
        HomeShelfItem.DEFAULT_PODCAST_EYEBROW -> context.getString(R.string.bm_home_eyebrow_podcast)
        HomeShelfItem.DEFAULT_SONG_EYEBROW -> context.getString(R.string.bm_home_eyebrow_track)
        HomeShelfItem.DEFAULT_ARTIST_EYEBROW -> context.getString(R.string.bm_home_eyebrow_artist)
        HomeShelfItem.DEFAULT_GENRE_EYEBROW -> context.getString(R.string.home_section_genres)
        HomeShelfItem.DEFAULT_ARTIST_RADIO_EYEBROW -> context.getString(R.string.home_section_artist_radio)
        else -> raw
    }
}

/**
 * Unified Compose-stable card model for Listen Now (Home) Hero cards and horizontal carousels.
 *
 * Allows Navidrome/Subsonic, Local Folder, and plugin home feeds to render both [Album] and
 * [Playlist] cards through one shelf renderer with identical resting geometry and 120Hz scroll
 * performance.
 */
@Immutable
sealed interface HomeShelfItem {
    val stableKey: String
    val id: String
    val serverId: ServerId
    val title: String
    val subtitle: String
    val eyebrow: String

    @Immutable
    data class Album(
        val album: DomainAlbum,
        override val eyebrow: String = album.primaryGenre?.uppercase() ?: DEFAULT_ALBUM_EYEBROW,
    ) : HomeShelfItem {
        override val stableKey: String get() = "album:${album.id}"
        override val id: String get() = album.id
        override val serverId: ServerId get() = album.serverId
        override val title: String get() = album.title
        override val subtitle: String get() = album.displayArtist

        fun toHeroEditorialOverlay(): AlbumZoomEditorialOverlay = AlbumZoomEditorialOverlay(
            genreLabel = localizeDefaultEyebrow(sanitizeHeroCardEyebrow(eyebrow)),
            title = album.title,
            subtitle = buildString {
                append(album.displayArtist)
                album.year?.let { append(" · $it") }
            },
        )
    }

    @Immutable
    data class Playlist(
        val playlist: DomainPlaylist,
        override val eyebrow: String = DEFAULT_PLAYLIST_EYEBROW,
        val subtitleOverride: String? = null,
    ) : HomeShelfItem {
        override val stableKey: String get() = "playlist:${playlist.id}"
        override val id: String get() = playlist.id
        override val serverId: ServerId get() = playlist.serverId
        override val title: String get() = playlist.name
        override val subtitle: String
            get() = subtitleOverride?.takeIf { it.isNotBlank() }
                ?: formatPlaylistShelfSubtitle(playlist)

        fun toHeroEditorialOverlay(): AlbumZoomEditorialOverlay = AlbumZoomEditorialOverlay(
            genreLabel = localizeDefaultEyebrow(sanitizeHeroCardEyebrow(eyebrow)),
            title = playlist.name,
            subtitle = subtitle,
        )
    }

    @Immutable
    data class Podcast(
        val podcast: DomainPodcast,
        override val serverId: ServerId = podcast.serverId ?: ServerId("plugin:unknown"),
        override val eyebrow: String = DEFAULT_PODCAST_EYEBROW,
        val subtitleOverride: String? = null,
    ) : HomeShelfItem {
        override val stableKey: String get() = "podcast:${podcast.id}"
        override val id: String get() = podcast.id
        override val title: String get() = podcast.title
        override val subtitle: String
            get() = subtitleOverride?.takeIf { it.isNotBlank() }
                ?: formatPodcastCompactMeta(podcast, context = AppContextMenuLocaleBridge.currentContext)

        fun toHeroEditorialOverlay(): AlbumZoomEditorialOverlay = AlbumZoomEditorialOverlay(
            genreLabel = localizeDefaultEyebrow(sanitizeHeroCardEyebrow(eyebrow)),
            title = podcast.title,
            subtitle = subtitle,
        )
    }

    @Immutable
    data class SongItem(
        val song: DomainSong,
        override val eyebrow: String = DEFAULT_SONG_EYEBROW,
        val subtitleOverride: String? = null,
    ) : HomeShelfItem {
        override val stableKey: String get() = "song:${song.id}"
        override val id: String get() = song.id
        override val serverId: ServerId get() = song.serverId
        override val title: String get() = song.title
        override val subtitle: String
            get() = subtitleOverride?.takeIf { it.isNotBlank() }
                ?: song.displayArtist.ifBlank {
                    AppContextMenuLocaleBridge.currentContext?.getString(R.string.bm_home_item_track_fallback) ?: "Track"
                }

        fun toHeroEditorialOverlay(): AlbumZoomEditorialOverlay = AlbumZoomEditorialOverlay(
            genreLabel = localizeDefaultEyebrow(sanitizeHeroCardEyebrow(eyebrow)),
            title = song.title,
            subtitle = subtitle,
        )
    }

    @Immutable
    data class ArtistItem(
        val artist: DomainArtist,
        override val eyebrow: String = DEFAULT_ARTIST_EYEBROW,
        val subtitleOverride: String? = null,
    ) : HomeShelfItem {
        override val stableKey: String get() = "artist:${artist.id}"
        override val id: String get() = artist.id
        override val serverId: ServerId get() = artist.serverId
        override val title: String get() = artist.name
        override val subtitle: String
            get() = subtitleOverride?.takeIf { it.isNotBlank() }
                ?: if (artist.albumCount > 0) {
                    AppContextMenuLocaleBridge.currentContext?.getString(R.string.bm_albums_count, artist.albumCount)
                        ?: "${artist.albumCount} Albums"
                } else {
                    AppContextMenuLocaleBridge.currentContext?.getString(R.string.bm_artist) ?: "Artist"
                }

        fun toHeroEditorialOverlay(): AlbumZoomEditorialOverlay = AlbumZoomEditorialOverlay(
            genreLabel = localizeDefaultEyebrow(sanitizeHeroCardEyebrow(eyebrow)),
            title = artist.name,
            subtitle = subtitle,
        )
    }

    @Immutable
    data class GenreItem(
        val genre: DomainGenre,
        override val serverId: ServerId,
        val coverArtId: String? = null,
        override val eyebrow: String = DEFAULT_GENRE_EYEBROW,
        val subtitleOverride: String? = null,
    ) : HomeShelfItem {
        override val stableKey: String get() = "genre:${genre.name}"
        override val id: String get() = genre.name
        override val title: String get() = genre.name
        override val subtitle: String
            get() = subtitleOverride?.takeIf { it.isNotBlank() }
                ?: when {
                    genre.albumCount > 0 ->
                        AppContextMenuLocaleBridge.currentContext?.getString(R.string.bm_albums_count, genre.albumCount)
                            ?: "${genre.albumCount} Albums"
                    genre.songCount > 0 ->
                        AppContextMenuLocaleBridge.currentContext?.getString(R.string.bm_tracks_count, genre.songCount)
                            ?: "${genre.songCount} Tracks"
                    else -> AppContextMenuLocaleBridge.currentContext?.getString(R.string.home_section_genres) ?: "Genres"
                }

        fun toHeroEditorialOverlay(): AlbumZoomEditorialOverlay = AlbumZoomEditorialOverlay(
            genreLabel = localizeDefaultEyebrow(sanitizeHeroCardEyebrow(eyebrow)),
            title = genre.name,
            subtitle = subtitle,
        )
    }

    @Immutable
    data class ArtistRadioItem(
        val artist: DomainArtist,
        override val eyebrow: String = DEFAULT_ARTIST_RADIO_EYEBROW,
        val subtitleOverride: String? = null,
    ) : HomeShelfItem {
        override val stableKey: String get() = "artist_radio:${artist.id}"
        override val id: String get() = artist.id
        override val serverId: ServerId get() = artist.serverId
        override val title: String get() = artist.name
        override val subtitle: String
            get() = subtitleOverride?.takeIf { it.isNotBlank() }
                ?: AppContextMenuLocaleBridge.currentContext?.getString(R.string.home_artist_radio_card_subtitle)
                ?: "Artist Radio"

        fun toHeroEditorialOverlay(): AlbumZoomEditorialOverlay = AlbumZoomEditorialOverlay(
            genreLabel = localizeDefaultEyebrow(sanitizeHeroCardEyebrow(eyebrow)),
            title = artist.name,
            subtitle = subtitle,
        )
    }

    companion object {
        const val DEFAULT_ALBUM_EYEBROW: String = "FEATURED"
        const val DEFAULT_PLAYLIST_EYEBROW: String = "PLAYLIST"
        const val DEFAULT_PODCAST_EYEBROW: String = "PODCAST"
        const val DEFAULT_SONG_EYEBROW: String = "TRACK"
        const val DEFAULT_ARTIST_EYEBROW: String = "ARTIST"
        const val DEFAULT_GENRE_EYEBROW: String = "GENRE"
        const val DEFAULT_ARTIST_RADIO_EYEBROW: String = "RADIO"

        fun formatPlaylistShelfSubtitle(
            playlist: DomainPlaylist,
            context: Context? = AppContextMenuLocaleBridge.currentContext,
        ): String {
            val owner = playlist.owner?.trim().orEmpty()
            val comment = playlist.comment?.trim().orEmpty()
            return when {
                owner.isNotEmpty() && playlist.songCount > 0 ->
                    context?.getString(R.string.bm_home_playlist_owner_tracks, owner, playlist.songCount)
                        ?: "$owner · ${playlist.songCount} Tracks"
                playlist.songCount > 0 ->
                    context?.getString(R.string.bm_tracks_count, playlist.songCount)
                        ?: "${playlist.songCount} Tracks"
                owner.isNotEmpty() -> owner
                comment.isNotEmpty() -> comment
                else -> context?.getString(R.string.bm_home_item_playlist_fallback) ?: "Playlist"
            }
        }
    }
}

/**
 * Immutable descriptor for a horizontal shelf carousel on the Listen Now (Home) screen.
 */
@Immutable
data class HomeSectionSpec(
    val id: String,
    val title: String,
    val items: ImmutableList<HomeShelfItem> = persistentListOf(),
    val testTagPrefix: String = "${id}_",
    val subtitle: String? = null,
) {
    val isEmpty: Boolean get() = items.isEmpty()
}

/**
 * Ordered display rows below the Hero carousel on the Listen Now (Home) screen.
 * All rows—including Recently Played—render strictly [HomeShelfItem.Album] and [HomeShelfItem.Playlist]
 * cards through [HomeSectionSpec] (never loose single-track cards).
 */
@Immutable
internal sealed interface ListenNowDisplaySection {
    val key: String

    @Immutable
    data class Shelf(val spec: HomeSectionSpec) : ListenNowDisplaySection {
        override val key: String get() = "section_${spec.id}"
    }
}

internal fun List<DomainAlbum>.toHomeAlbumShelfItems(): ImmutableList<HomeShelfItem> =
    if (isEmpty()) persistentListOf() else map { HomeShelfItem.Album(it) }.toImmutableList()

internal fun List<DomainPlaylist>.toHomePlaylistShelfItems(
    eyebrow: String = HomeShelfItem.DEFAULT_PLAYLIST_EYEBROW,
): ImmutableList<HomeShelfItem> =
    if (isEmpty()) persistentListOf() else map { HomeShelfItem.Playlist(it, eyebrow = eyebrow) }.toImmutableList()

/**
 * Synthesizes deduplicated [HomeShelfItem.Album] cards from recently played [songs] when explicit
 * recent album/playlist records are sparse. Requires a non-blank `albumId`, a displayable album
 * title, and non-blank `coverArtId` so Home Recently Played never displays broken or loose-song stubs.
 */
internal fun synthesizeRecentAlbumsFromSongs(
    songs: List<DomainSong>,
    limit: Int = ListenNowLoader.HOME_SECTION_PAGE_SIZE,
): ImmutableList<HomeShelfItem.Album> {
    if (songs.isEmpty() || limit <= 0) return persistentListOf()
    val seenAlbumIds = HashSet<String>(limit)
    val result = ArrayList<HomeShelfItem.Album>(minOf(songs.size, limit))
    for (song in songs) {
        if (result.size >= limit) break
        if (song.isPodcastEpisode) continue
        val albumId = song.albumId?.trim()?.takeIf { it.isNotEmpty() } ?: continue
        val coverArtId = song.coverArtId?.trim()?.takeIf { it.isNotEmpty() } ?: continue
        val albumTitle = song.albumTitle?.trim()?.takeIf { it.isNotEmpty() } ?: continue
        if (!seenAlbumIds.add(albumId)) continue
        result.add(
            HomeShelfItem.Album(
                album = DomainAlbum(
                    id = albumId,
                    serverId = song.serverId,
                    title = albumTitle,
                    displayArtist = song.displayAlbumArtist?.takeIf { it.isNotBlank() } ?: song.displayArtist,
                    artistId = song.artistId,
                    artists = if (song.albumArtists.isNotEmpty()) song.albumArtists else song.artists,
                    coverArtId = coverArtId,
                    year = song.year,
                    genres = song.genres,
                    sourcePayloadJson = song.sourcePayloadJson,
                ),
            ),
        )
    }
    return result.toImmutableList()
}

/**
 * Builds the strictly Album/Playlist Recently Played shelf list for Home:
 * 1. Explicitly recorded recently played playlists & albums (most recent first).
 * 2. Server/Local recent albums ([recentAlbums]).
 * 3. Unique albums synthesized from [recentSongs] (deduplicated by `albumId` with valid artwork).
 * 4. Active created/subscribed [accountPlaylists] when still sparse.
 */
internal fun buildHomeRecentlyPlayedShelfItems(
    recordedRecentItems: List<HomeShelfItem> = emptyList(),
    recentAlbums: List<DomainAlbum> = emptyList(),
    recentSongs: List<DomainSong> = emptyList(),
    accountPlaylists: List<DomainPlaylist> = emptyList(),
    limit: Int = ListenNowLoader.HOME_SECTION_PAGE_SIZE,
): ImmutableList<HomeShelfItem> {
    if (limit <= 0) return persistentListOf()
    val seenKeys = HashSet<String>(limit)
    val items = ArrayList<HomeShelfItem>(limit)

    fun appendUnique(item: HomeShelfItem) {
        if (items.size < limit && seenKeys.add(item.stableKey)) {
            items.add(item)
        }
    }

    for (item in recordedRecentItems) {
        appendUnique(item)
        if (items.size >= limit) return items.toImmutableList()
    }
    for (album in recentAlbums) {
        appendUnique(HomeShelfItem.Album(album))
        if (items.size >= limit) return items.toImmutableList()
    }
    if (recentSongs.isNotEmpty()) {
        for (albumItem in synthesizeRecentAlbumsFromSongs(recentSongs, limit = limit)) {
            appendUnique(albumItem)
            if (items.size >= limit) return items.toImmutableList()
        }
    }
    if (accountPlaylists.isNotEmpty() && items.size < limit) {
        val prioritized = accountPlaylists.sortedByDescending { !it.coverArtId.isNullOrBlank() }
        for (playlist in prioritized) {
            appendUnique(HomeShelfItem.Playlist(playlist = playlist, eyebrow = ""))
            if (items.size >= limit) break
        }
    }
    return items.toImmutableList()
}

internal fun resolveEffectiveRecentShelfItems(
    recentRecordedItems: List<HomeShelfItem>,
    listenNowRecentItems: List<HomeShelfItem>,
    listenNowRecentAlbums: List<DomainAlbum>,
    recentHistory: List<DomainSong>,
    recentAccountPlaylists: List<DomainPlaylist>,
): ImmutableList<HomeShelfItem> {
    val combinedRecorded = when {
        recentRecordedItems.isNotEmpty() && listenNowRecentItems.isNotEmpty() ->
            (recentRecordedItems + listenNowRecentItems).distinctBy { it.stableKey }
        recentRecordedItems.isNotEmpty() -> recentRecordedItems
        else -> listenNowRecentItems
    }
    return buildHomeRecentlyPlayedShelfItems(
        recordedRecentItems = combinedRecorded,
        recentAlbums = listenNowRecentAlbums,
        recentSongs = recentHistory,
        accountPlaylists = recentAccountPlaylists,
    )
}

/**
 * Applies a persisted per-plugin section ID order [savedOrder] to the currently provided
 * [sections]:
 * - Known IDs present in [savedOrder] appear first in saved order (deduplicated).
 * - Removed/absent IDs in [savedOrder] are ignored gracefully.
 * - Newly introduced sections not in [savedOrder] are appended in their original default order.
 */
internal fun orderPluginHomeSections(
    sections: List<HomeSectionSpec>,
    savedOrder: List<String>,
): ImmutableList<HomeSectionSpec> {
    if (sections.size <= 1 || savedOrder.isEmpty()) return sections.toImmutableList()
    val byId = LinkedHashMap<String, HomeSectionSpec>(sections.size)
    for (section in sections) {
        byId.putIfAbsent(section.id, section)
    }
    val ordered = ArrayList<HomeSectionSpec>(sections.size)
    val seen = HashSet<String>(sections.size)
    for (rawId in savedOrder) {
        val id = rawId.trim()
        val match = byId[id]
        if (match != null && seen.add(id)) {
            ordered.add(match)
        }
    }
    for (section in sections) {
        if (seen.add(section.id)) {
            ordered.add(section)
        }
    }
    return ordered.toImmutableList()
}

private const val HERO_RECOMMENDED_ALBUM_LIMIT = 8

private fun HomeShelfItem.withSanitizedHeroEyebrow(): HomeShelfItem {
    val sanitized = sanitizeHeroCardEyebrow(eyebrow)
    if (sanitized == eyebrow) return this
    return when (this) {
        is HomeShelfItem.Album -> copy(eyebrow = sanitized)
        is HomeShelfItem.Playlist -> copy(eyebrow = sanitized)
        is HomeShelfItem.Podcast -> copy(eyebrow = sanitized)
        is HomeShelfItem.SongItem -> copy(eyebrow = sanitized)
        is HomeShelfItem.ArtistItem -> copy(eyebrow = sanitized)
        is HomeShelfItem.GenreItem -> copy(eyebrow = sanitized)
        is HomeShelfItem.ArtistRadioItem -> copy(eyebrow = sanitized)
    }
}

private fun HomeShelfItem.heroAlbumIdOrNull(): String? = when (this) {
    is HomeShelfItem.Album -> album.id.trim().takeIf { it.isNotEmpty() }
    is HomeShelfItem.SongItem -> song.albumId?.trim()?.takeIf { it.isNotEmpty() }
    is HomeShelfItem.Playlist,
    is HomeShelfItem.Podcast,
    is HomeShelfItem.ArtistItem,
    is HomeShelfItem.GenreItem,
    is HomeShelfItem.ArtistRadioItem,
    -> null
}

private fun HomeShelfItem.heroCoverArtIdOrNull(): String? = when (this) {
    is HomeShelfItem.Album -> album.coverArtId?.trim()?.takeIf { it.isNotEmpty() }
    is HomeShelfItem.Playlist -> playlist.coverArtId?.trim()?.takeIf { it.isNotEmpty() }
    is HomeShelfItem.Podcast -> podcast.coverArt?.trim()?.takeIf { it.isNotEmpty() }
    is HomeShelfItem.SongItem -> song.coverArtId?.trim()?.takeIf { it.isNotEmpty() }
    is HomeShelfItem.ArtistItem -> artist.coverArtId?.trim()?.takeIf { it.isNotEmpty() }
    is HomeShelfItem.GenreItem -> coverArtId?.trim()?.takeIf { it.isNotEmpty() }
    is HomeShelfItem.ArtistRadioItem -> artist.coverArtId?.trim()?.takeIf { it.isNotEmpty() }
}

private fun filterAndDeduplicateHeroItems(
    items: List<HomeShelfItem>,
    excludedLeadAlbumId: String?,
    excludedLeadCoverArtId: String?,
    limit: Int? = null,
): List<HomeShelfItem> {
    val seenCoverArtIds = HashSet<String>(items.size)
    val result = ArrayList<HomeShelfItem>(limit?.let { minOf(items.size, it) } ?: items.size)
    for (item in items) {
        val albumId = item.heroAlbumIdOrNull()
        if (excludedLeadAlbumId != null && albumId == excludedLeadAlbumId) continue
        val coverArtId = item.heroCoverArtIdOrNull()
        if (excludedLeadCoverArtId != null && coverArtId == excludedLeadCoverArtId) continue
        if (coverArtId != null && !seenCoverArtIds.add(coverArtId)) continue
        result.add(item.withSanitizedHeroEyebrow())
        if (limit != null && result.size >= limit) break
    }
    return result
}

/**
 * Resolves the Hero carousel cards rendered in slots `1..N` (after slot 0's Daily Recommendations),
 * ensuring no Hero card in slots `1..N` carries a Daily Recommendations eyebrow/badge, duplicates
 * Slot 0's lead album/cover art, or repeats identical cover art across hero cards.
 *
 * When excluding Slot 0's lead album/cover empties a non-empty list (e.g. a 1-album library),
 * falls back safely to the unfiltered cover-deduplicated list so the Hero shelf stays populated.
 *
 * Priority:
 * 1. Explicit [ListenNowSectionsState.heroItems] when supplied (supports mixed Album & Playlist cards).
 * 2. Personalized [recommendedHeroAlbums] from today's Daily Recommendations snapshot.
 * 3. Staged [ListenNowSectionsState.heroAlbums].
 * 4. Fallback head of [effectiveNewest] capped at [ListenNowLoader.HOME_HERO_LIMIT].
 */
internal fun resolveListenNowHeroItems(
    listenNow: ListenNowSectionsState,
    effectiveNewest: ImmutableList<DomainAlbum>,
    recommendedHeroAlbums: ImmutableList<DomainAlbum> = persistentListOf(),
    excludedLeadAlbumId: String? = null,
    excludedLeadCoverArtId: String? = null,
): ImmutableList<HomeShelfItem> {
    val normLeadAlbumId = excludedLeadAlbumId?.trim()?.takeIf { it.isNotEmpty() }
    val normLeadCoverArtId = excludedLeadCoverArtId?.trim()?.takeIf { it.isNotEmpty() }

    val raw: ImmutableList<HomeShelfItem>
    val resultLimit: Int?
    when {
        listenNow.heroItems.isNotEmpty() -> {
            raw = listenNow.heroItems
            resultLimit = null
        }
        recommendedHeroAlbums.isNotEmpty() -> {
            raw = recommendedHeroAlbums.toHomeAlbumShelfItems()
            resultLimit = HERO_RECOMMENDED_ALBUM_LIMIT
        }
        listenNow.heroAlbums.isNotEmpty() -> {
            raw = listenNow.heroAlbums.toHomeAlbumShelfItems()
            resultLimit = null
        }
        effectiveNewest.isNotEmpty() -> {
            raw = effectiveNewest.toHomeAlbumShelfItems()
            resultLimit = ListenNowLoader.HOME_HERO_LIMIT
        }
        else -> return persistentListOf()
    }

    val filtered = filterAndDeduplicateHeroItems(
        items = raw,
        excludedLeadAlbumId = normLeadAlbumId,
        excludedLeadCoverArtId = normLeadCoverArtId,
        limit = resultLimit,
    )
    val resolved = if (filtered.isEmpty() && (normLeadAlbumId != null || normLeadCoverArtId != null)) {
        filterAndDeduplicateHeroItems(
            items = raw,
            excludedLeadAlbumId = null,
            excludedLeadCoverArtId = null,
            limit = resultLimit,
        )
    } else {
        filtered
    }

    // Preserve exact reference when no item was filtered, truncated, or mutated.
    if (resolved.size == raw.size && resolved.indices.all { resolved[it] === raw[it] }) {
        return raw
    }
    return resolved.toImmutableList()
}

/**
 * Resolves the ordered list of bottom horizontal sections for Listen Now (Home), preserving
 * exact Subsonic & Local Audio section ordering, titles, and testTag prefixes while appending
 * any non-empty [ListenNowSectionsState.customSections].
 *
 * Home Recently Played strictly renders [HomeShelfItem.Album] and [HomeShelfItem.Playlist] cards
 * (never bare single-track cards).
 */
internal fun resolveListenNowDisplaySections(
    listenNow: ListenNowSectionsState,
    effectiveNewest: ImmutableList<DomainAlbum>,
    favoritesTitle: String,
    recentShelfItemsOverride: ImmutableList<HomeShelfItem> = persistentListOf(),
    recentTitle: String = "Recently Played",
    newestTitle: String = "Recently Added",
    frequentTitle: String = "Heavy Rotation",
    randomTitle: String = "Discover Random",
    sectionOrder: List<HomeSectionKey> = HomeSectionKey.DefaultOrder,
    hiddenSections: Set<HomeSectionKey> = HomeSectionKey.DefaultHidden,
    applySectionCustomization: Boolean = true,
    pluginSectionOrder: List<String> = emptyList(),
    playlists: ImmutableList<DomainPlaylist> = persistentListOf(),
    genres: ImmutableList<DomainGenre> = persistentListOf(),
    genreCoverArtIds: Map<String, String> = emptyMap(),
    starredSongs: ImmutableList<DomainSong> = persistentListOf(),
    activeServerId: ServerId? = null,
    randomSongsTitle: String = "Random Songs",
    randomArtistsTitle: String = "Random Artists",
    artistRadioTitle: String = "Artist Radio",
    playlistsTitle: String = "Playlists",
    genresTitle: String = "Genres",
    starredSongsTitle: String = "Favorite Songs",
): ImmutableList<ListenNowDisplaySection> {
    val effectiveRecentItems = when {
        recentShelfItemsOverride.isNotEmpty() -> recentShelfItemsOverride
        listenNow.recentItems.isNotEmpty() -> listenNow.recentItems
        else -> listenNow.recentAlbums.toHomeAlbumShelfItems()
    }
    val rows = ArrayList<ListenNowDisplaySection>(HomeSectionKey.entries.size + listenNow.customSections.size)
    val seenIds = HashSet<String>(HomeSectionKey.entries.size + listenNow.customSections.size)

    if (!applySectionCustomization) {
        val standardOrder = resolveListenNowSectionOrder(
            hasRecentItems = effectiveRecentItems.isNotEmpty(),
            hasNewestAlbums = effectiveNewest.isNotEmpty(),
            hasFrequentAlbums = listenNow.frequentAlbums.isNotEmpty(),
            hasStarredAlbums = listenNow.starredAlbums.isNotEmpty(),
            hasRandomAlbums = listenNow.randomAlbums.isNotEmpty(),
        )
        for (section in standardOrder) {
            when (section) {
                ListenNowSection.RECENT_ALBUMS -> {
                    seenIds.add(ListenNowSectionIds.RECENT)
                    rows.add(
                        ListenNowDisplaySection.Shelf(
                            HomeSectionSpec(
                                id = ListenNowSectionIds.RECENT,
                                title = recentTitle,
                                items = effectiveRecentItems,
                                testTagPrefix = "recent_album_",
                            ),
                        ),
                    )
                }

                ListenNowSection.NEWEST -> {
                    seenIds.add(ListenNowSectionIds.NEWEST)
                    rows.add(
                        ListenNowDisplaySection.Shelf(
                            HomeSectionSpec(
                                id = ListenNowSectionIds.NEWEST,
                                title = newestTitle,
                                items = effectiveNewest.toHomeAlbumShelfItems(),
                                testTagPrefix = "album_card_",
                            ),
                        ),
                    )
                }

                ListenNowSection.FREQUENT -> {
                    seenIds.add(ListenNowSectionIds.FREQUENT)
                    rows.add(
                        ListenNowDisplaySection.Shelf(
                            HomeSectionSpec(
                                id = ListenNowSectionIds.FREQUENT,
                                title = frequentTitle,
                                items = listenNow.frequentAlbums.toHomeAlbumShelfItems(),
                                testTagPrefix = "frequent_album_",
                            ),
                        ),
                    )
                }

                ListenNowSection.STARRED -> {
                    seenIds.add(ListenNowSectionIds.STARRED)
                    rows.add(
                        ListenNowDisplaySection.Shelf(
                            HomeSectionSpec(
                                id = ListenNowSectionIds.STARRED,
                                title = favoritesTitle,
                                items = listenNow.starredAlbums.toHomeAlbumShelfItems(),
                                testTagPrefix = "starred_album_",
                            ),
                        ),
                    )
                }

                ListenNowSection.RANDOM -> {
                    seenIds.add(ListenNowSectionIds.RANDOM)
                    rows.add(
                        ListenNowDisplaySection.Shelf(
                            HomeSectionSpec(
                                id = ListenNowSectionIds.RANDOM,
                                title = randomTitle,
                                items = listenNow.randomAlbums.toHomeAlbumShelfItems(),
                                testTagPrefix = "random_album_",
                            ),
                        ),
                    )
                }
            }
        }
    } else {
        val normalizedOrder = HomeSectionKey.normalizeOrder(sectionOrder)
        val genreCoverByNormalizedName: Map<String, String> = if (
            HomeSectionKey.GENRES !in hiddenSections && genres.isNotEmpty()
        ) {
            buildMap {
                genreCoverArtIds.forEach { (rawGenre, rawCover) ->
                    val normKey = rawGenre.trim().lowercase(Locale.ROOT)
                    val cover = rawCover.trim()
                    if (normKey.isNotEmpty() && cover.isNotEmpty()) {
                        put(normKey, cover)
                    }
                }
                for (album in effectiveNewest) {
                    val cover = album.coverArtId?.trim()?.takeIf { it.isNotEmpty() } ?: continue
                    for (rawGenre in album.genres) {
                        val normKey = rawGenre.trim().lowercase(Locale.ROOT)
                        if (normKey.isNotEmpty()) {
                            putIfAbsent(normKey, cover)
                        }
                    }
                }
            }
        } else {
            emptyMap()
        }
        val resolvedServerId = activeServerId
            ?: effectiveNewest.firstOrNull()?.serverId
            ?: listenNow.recentAlbums.firstOrNull()?.serverId
            ?: listenNow.frequentAlbums.firstOrNull()?.serverId
            ?: ServerId("unknown")

        for (key in normalizedOrder) {
            if (key in hiddenSections) continue
            val spec: HomeSectionSpec? = when (key) {
                HomeSectionKey.RECENT -> effectiveRecentItems.takeIf { it.isNotEmpty() }?.let {
                    HomeSectionSpec(
                        id = ListenNowSectionIds.RECENT,
                        title = recentTitle,
                        items = it,
                        testTagPrefix = "recent_album_",
                    )
                }

                HomeSectionKey.NEWEST -> effectiveNewest.takeIf { it.isNotEmpty() }?.let {
                    HomeSectionSpec(
                        id = ListenNowSectionIds.NEWEST,
                        title = newestTitle,
                        items = it.toHomeAlbumShelfItems(),
                        testTagPrefix = "album_card_",
                    )
                }

                HomeSectionKey.FREQUENT -> listenNow.frequentAlbums.takeIf { it.isNotEmpty() }?.let {
                    HomeSectionSpec(
                        id = ListenNowSectionIds.FREQUENT,
                        title = frequentTitle,
                        items = it.toHomeAlbumShelfItems(),
                        testTagPrefix = "frequent_album_",
                    )
                }

                HomeSectionKey.STARRED_ALBUMS -> listenNow.starredAlbums.takeIf { it.isNotEmpty() }?.let {
                    HomeSectionSpec(
                        id = ListenNowSectionIds.STARRED,
                        title = favoritesTitle,
                        items = it.toHomeAlbumShelfItems(),
                        testTagPrefix = "starred_album_",
                    )
                }

                HomeSectionKey.RANDOM_ALBUMS -> listenNow.randomAlbums.takeIf { it.isNotEmpty() }?.let {
                    HomeSectionSpec(
                        id = ListenNowSectionIds.RANDOM,
                        title = randomTitle,
                        items = it.toHomeAlbumShelfItems(),
                        testTagPrefix = "random_album_",
                    )
                }

                HomeSectionKey.RANDOM_SONGS -> listenNow.randomSongs.takeIf { it.isNotEmpty() }?.let { songs ->
                    HomeSectionSpec(
                        id = ListenNowSectionIds.RANDOM_SONGS,
                        title = randomSongsTitle,
                        items = songs.map { HomeShelfItem.SongItem(it) }.toImmutableList(),
                        testTagPrefix = "random_song_",
                    )
                }

                HomeSectionKey.RANDOM_ARTISTS -> listenNow.randomArtists.takeIf { it.isNotEmpty() }?.let { artists ->
                    HomeSectionSpec(
                        id = ListenNowSectionIds.RANDOM_ARTISTS,
                        title = randomArtistsTitle,
                        items = artists.map { HomeShelfItem.ArtistItem(it) }.toImmutableList(),
                        testTagPrefix = "random_artist_",
                    )
                }

                HomeSectionKey.ARTIST_RADIO -> listenNow.artistRadioSeeds.takeIf { it.isNotEmpty() }?.let { artists ->
                    HomeSectionSpec(
                        id = ListenNowSectionIds.ARTIST_RADIO,
                        title = artistRadioTitle,
                        items = artists.map { HomeShelfItem.ArtistRadioItem(it) }.toImmutableList(),
                        testTagPrefix = "artist_radio_",
                    )
                }

                HomeSectionKey.PLAYLISTS -> playlists
                    .filterNot(::isHiddenSystemRecommendationPlaylist)
                    .takeIf { it.isNotEmpty() }
                    ?.let { visiblePlaylists ->
                        HomeSectionSpec(
                            id = ListenNowSectionIds.PLAYLISTS,
                            title = playlistsTitle,
                            items = visiblePlaylists.toHomePlaylistShelfItems(),
                            testTagPrefix = "home_playlist_",
                        )
                    }

                HomeSectionKey.GENRES -> genres.takeIf { it.isNotEmpty() }?.let { genreList ->
                    HomeSectionSpec(
                        id = ListenNowSectionIds.GENRES,
                        title = genresTitle,
                        items = genreList.map { genre ->
                            val normKey = genre.name.trim().lowercase(Locale.ROOT)
                            HomeShelfItem.GenreItem(
                                genre = genre,
                                serverId = resolvedServerId,
                                coverArtId = genreCoverByNormalizedName[normKey],
                            )
                        }.toImmutableList(),
                        testTagPrefix = "home_genre_",
                    )
                }

                HomeSectionKey.STARRED_SONGS -> starredSongs.takeIf { it.isNotEmpty() }?.let { songs ->
                    HomeSectionSpec(
                        id = ListenNowSectionIds.STARRED_SONGS,
                        title = starredSongsTitle,
                        items = songs.map { HomeShelfItem.SongItem(it) }.toImmutableList(),
                        testTagPrefix = "starred_song_",
                    )
                }
            }
            if (spec != null && !spec.isEmpty && seenIds.add(spec.id)) {
                rows.add(ListenNowDisplaySection.Shelf(spec))
            }
        }
    }

    for (custom in listenNow.customSections) {
        if (!custom.isEmpty && seenIds.add(custom.id)) {
            rows.add(ListenNowDisplaySection.Shelf(custom))
        }
    }

    if (!applySectionCustomization && pluginSectionOrder.isNotEmpty() && rows.size > 1) {
        val specs = rows.filterIsInstance<ListenNowDisplaySection.Shelf>().map { it.spec }
        val orderedSpecs = orderPluginHomeSections(specs, pluginSectionOrder)
        return orderedSpecs.map { ListenNowDisplaySection.Shelf(it) }.toImmutableList()
    }

    return rows.toImmutableList()
}
