package com.amplayer.navidrome.ui

import androidx.compose.runtime.Immutable
import com.amplayer.navidrome.core.model.Album as DomainAlbum
import com.amplayer.navidrome.core.model.Playlist as DomainPlaylist
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.ui.navigation.AlbumZoomEditorialOverlay
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList

/**
 * Stable section identifiers shared between [HomeSectionSpec] and [ListenNowScrollStates].
 */
internal object ListenNowSectionIds {
    const val RECENT: String = "recent"
    const val RECENT_HISTORY: String = "recent_history"
    const val NEWEST: String = "newest"
    const val FREQUENT: String = "frequent"
    const val STARRED: String = "starred"
    const val RANDOM: String = "random"
}

/**
 * Unified Compose-stable card model for Listen Now ("主页") Hero cards and horizontal carousels.
 *
 * Allows Navidrome/Subsonic, Local Folder, and future plugin home feeds to render both [Album]
 * and [Playlist] cards through one shelf renderer with identical resting geometry and 120Hz scroll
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
            genreLabel = eyebrow,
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
            genreLabel = eyebrow,
            title = playlist.name,
            subtitle = subtitle,
        )
    }

    companion object {
        const val DEFAULT_ALBUM_EYEBROW: String = "FEATURED"
        const val DEFAULT_PLAYLIST_EYEBROW: String = "PLAYLIST"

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
) {
    val isEmpty: Boolean get() = items.isEmpty()
}

/**
 * Ordered display rows below the Hero carousel on the Listen Now ("主页") screen.
 */
@Immutable
internal sealed interface ListenNowDisplaySection {
    val key: String

    @Immutable
    data class Shelf(val spec: HomeSectionSpec) : ListenNowDisplaySection {
        override val key: String get() = "section_${spec.id}"
    }

    @Immutable
    data object RecentSongs : ListenNowDisplaySection {
        override val key: String get() = "section_${ListenNowSectionIds.RECENT_HISTORY}"
    }
}

internal fun List<DomainAlbum>.toHomeAlbumShelfItems(): ImmutableList<HomeShelfItem> =
    if (isEmpty()) persistentListOf() else map { HomeShelfItem.Album(it) }.toImmutableList()

internal fun List<DomainPlaylist>.toHomePlaylistShelfItems(
    eyebrow: String = HomeShelfItem.DEFAULT_PLAYLIST_EYEBROW,
): ImmutableList<HomeShelfItem> =
    if (isEmpty()) persistentListOf() else map { HomeShelfItem.Playlist(it, eyebrow = eyebrow) }.toImmutableList()

/**
 * Resolves the Hero carousel cards rendered in slots `1..N` (after slot 0's Daily Recommendations).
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
): ImmutableList<HomeShelfItem> = when {
    listenNow.heroItems.isNotEmpty() -> listenNow.heroItems
    recommendedHeroAlbums.isNotEmpty() -> recommendedHeroAlbums.toHomeAlbumShelfItems()
    listenNow.heroAlbums.isNotEmpty() -> listenNow.heroAlbums.toHomeAlbumShelfItems()
    effectiveNewest.isNotEmpty() -> effectiveNewest.take(ListenNowLoader.HOME_HERO_LIMIT).toHomeAlbumShelfItems()
    else -> persistentListOf()
}

/**
 * Resolves the ordered list of bottom horizontal sections for Listen Now ("主页"), preserving
 * exact Subsonic & Local Audio section ordering, titles, and testTag prefixes while appending
 * any non-empty [ListenNowSectionsState.customSections].
 */
internal fun resolveListenNowDisplaySections(
    listenNow: ListenNowSectionsState,
    effectiveNewest: ImmutableList<DomainAlbum>,
    hasRecentHistory: Boolean,
    favoritesTitle: String,
): ImmutableList<ListenNowDisplaySection> {
    val standardOrder = resolveListenNowSectionOrder(
        hasRecentAlbums = listenNow.recentAlbums.isNotEmpty(),
        hasRecentHistory = hasRecentHistory,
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
                            items = listenNow.recentAlbums.toHomeAlbumShelfItems(),
                            testTagPrefix = "recent_album_",
                        ),
                    ),
                )
            }

            ListenNowSection.RECENT_HISTORY -> {
                seenIds.add(ListenNowSectionIds.RECENT_HISTORY)
                rows.add(ListenNowDisplaySection.RecentSongs)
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
