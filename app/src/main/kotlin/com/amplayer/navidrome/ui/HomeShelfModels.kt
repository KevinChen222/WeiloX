package com.amplayer.navidrome.ui

import androidx.compose.runtime.Immutable
import com.amplayer.navidrome.core.model.Album as DomainAlbum
import com.amplayer.navidrome.core.model.Artist as DomainArtist
import com.amplayer.navidrome.core.model.Playlist as DomainPlaylist
import com.amplayer.navidrome.core.model.Podcast as DomainPodcast
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song as DomainSong
import com.amplayer.navidrome.core.model.isPodcastEpisode
import com.amplayer.navidrome.ui.common.formatPodcastCompactMeta
import com.amplayer.navidrome.ui.navigation.AlbumZoomEditorialOverlay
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
}

/**
 * Returns `true` when [label] carries a Daily Recommendations badge/eyebrow ("每日推荐" / "官方日推").
 * Reserved strictly for Slot 0 (`DailyRecommendationsHeroCard`) and stripped from Hero slots `1..N`.
 */
internal fun isDailyRecommendationHeroLabel(label: String?): Boolean {
    val normalized = label?.trim()?.lowercase().orEmpty()
    if (normalized.isEmpty()) return false
    return normalized == "每日推荐" ||
        normalized.contains("每日推荐") ||
        normalized == "官方日推" ||
        normalized.contains("日推") ||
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

/**
 * Unified Compose-stable card model for Listen Now ("主页") Hero cards and horizontal carousels.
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
            genreLabel = sanitizeHeroCardEyebrow(eyebrow),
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
            genreLabel = sanitizeHeroCardEyebrow(eyebrow),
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
                ?: formatPodcastCompactMeta(podcast)

        fun toHeroEditorialOverlay(): AlbumZoomEditorialOverlay = AlbumZoomEditorialOverlay(
            genreLabel = sanitizeHeroCardEyebrow(eyebrow),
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
                ?: song.displayArtist.ifBlank { "曲目" }

        fun toHeroEditorialOverlay(): AlbumZoomEditorialOverlay = AlbumZoomEditorialOverlay(
            genreLabel = sanitizeHeroCardEyebrow(eyebrow),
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
                ?: if (artist.albumCount > 0) "${artist.albumCount} 张专辑" else "艺人"

        fun toHeroEditorialOverlay(): AlbumZoomEditorialOverlay = AlbumZoomEditorialOverlay(
            genreLabel = sanitizeHeroCardEyebrow(eyebrow),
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

        fun formatPlaylistShelfSubtitle(playlist: DomainPlaylist): String {
            val owner = playlist.owner?.trim().orEmpty()
            val comment = playlist.comment?.trim().orEmpty()
            return when {
                owner.isNotEmpty() && playlist.songCount > 0 -> "$owner · ${playlist.songCount} 首曲目"
                playlist.songCount > 0 -> "${playlist.songCount} 首曲目"
                owner.isNotEmpty() -> owner
                comment.isNotEmpty() -> comment
                else -> "歌单"
            }
        }
    }
}

/**
 * Immutable descriptor for a horizontal shelf carousel on the Listen Now ("主页") screen.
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
 * Ordered display rows below the Hero carousel on the Listen Now ("主页") screen.
 * All rows—including "最近播放"—render strictly [HomeShelfItem.Album] and [HomeShelfItem.Playlist]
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
 * title, and non-blank `coverArtId` so Home "最近播放" never displays broken or loose-song stubs.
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
 * Builds the strictly Album/Playlist "最近播放" shelf list for Home:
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

private fun HomeShelfItem.withSanitizedHeroEyebrow(): HomeShelfItem {
    val sanitized = sanitizeHeroCardEyebrow(eyebrow)
    if (sanitized == eyebrow) return this
    return when (this) {
        is HomeShelfItem.Album -> copy(eyebrow = sanitized)
        is HomeShelfItem.Playlist -> copy(eyebrow = sanitized)
        is HomeShelfItem.Podcast -> copy(eyebrow = sanitized)
        is HomeShelfItem.SongItem -> copy(eyebrow = sanitized)
        is HomeShelfItem.ArtistItem -> copy(eyebrow = sanitized)
    }
}

/**
 * Resolves the Hero carousel cards rendered in slots `1..N` (after slot 0's Daily Recommendations),
 * ensuring no Hero card in slots `1..N` carries a "每日推荐" eyebrow or badge.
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
): ImmutableList<HomeShelfItem> {
    val raw: ImmutableList<HomeShelfItem> = when {
        listenNow.heroItems.isNotEmpty() -> listenNow.heroItems
        recommendedHeroAlbums.isNotEmpty() -> recommendedHeroAlbums.toHomeAlbumShelfItems()
        listenNow.heroAlbums.isNotEmpty() -> listenNow.heroAlbums.toHomeAlbumShelfItems()
        effectiveNewest.isNotEmpty() -> effectiveNewest.take(ListenNowLoader.HOME_HERO_LIMIT).toHomeAlbumShelfItems()
        else -> persistentListOf()
    }
    if (raw.none { isDailyRecommendationHeroLabel(it.eyebrow) }) return raw
    return raw.map { it.withSanitizedHeroEyebrow() }.toImmutableList()
}

/**
 * Resolves the ordered list of bottom horizontal sections for Listen Now ("主页"), preserving
 * exact Subsonic & Local Audio section ordering, titles, and testTag prefixes while appending
 * any non-empty [ListenNowSectionsState.customSections].
 *
 * Home "最近播放" strictly renders [HomeShelfItem.Album] and [HomeShelfItem.Playlist] cards
 * (never bare single-track cards).
 */
internal fun resolveListenNowDisplaySections(
    listenNow: ListenNowSectionsState,
    effectiveNewest: ImmutableList<DomainAlbum>,
    favoritesTitle: String,
    recentShelfItemsOverride: ImmutableList<HomeShelfItem> = persistentListOf(),
): ImmutableList<ListenNowDisplaySection> {
    val effectiveRecentItems = when {
        recentShelfItemsOverride.isNotEmpty() -> recentShelfItemsOverride
        listenNow.recentItems.isNotEmpty() -> listenNow.recentItems
        else -> listenNow.recentAlbums.toHomeAlbumShelfItems()
    }
    val standardOrder = resolveListenNowSectionOrder(
        hasRecentItems = effectiveRecentItems.isNotEmpty(),
        hasNewestAlbums = effectiveNewest.isNotEmpty(),
        hasFrequentAlbums = listenNow.frequentAlbums.isNotEmpty(),
        hasStarredAlbums = listenNow.starredAlbums.isNotEmpty(),
        hasRandomAlbums = listenNow.randomAlbums.isNotEmpty(),
    )
    val rows = ArrayList<ListenNowDisplaySection>(standardOrder.size + listenNow.customSections.size)
    val seenIds = HashSet<String>(standardOrder.size + listenNow.customSections.size)

    for (section in standardOrder) {
        when (section) {
            ListenNowSection.RECENT_ALBUMS -> {
                seenIds.add(ListenNowSectionIds.RECENT)
                rows.add(
                    ListenNowDisplaySection.Shelf(
                        HomeSectionSpec(
                            id = ListenNowSectionIds.RECENT,
                            title = "最近播放",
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
                            title = "最近添加",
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
                            title = "常听精选",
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
                            title = "随机漫游",
                            items = listenNow.randomAlbums.toHomeAlbumShelfItems(),
                            testTagPrefix = "random_album_",
                        ),
                    ),
                )
            }
        }
    }

    for (custom in listenNow.customSections) {
        if (!custom.isEmpty && seenIds.add(custom.id)) {
            rows.add(ListenNowDisplaySection.Shelf(custom))
        }
    }

    return rows.toImmutableList()
}
