package com.amplayer.navidrome.core.model

import java.util.Locale

/**
 * Canonical sort orders for the Library Albums grid (`ALL_ALBUMS`).
 *
 * Includes release-year ordering alongside the Subsonic server list modes so UI, ViewModels,
 * and Room queries share a single sort contract.
 */
enum class LibraryAlbumSortOrder(
    val label: String,
) {
    RECENTLY_ADDED("Recently Added"),
    RELEASE_YEAR_DESC("Release Date"),
    RELEASE_YEAR_ASC("Release Date"),
    ALPHABETICAL_BY_NAME("Title A–Z"),
    FREQUENT("Most Played"),
    RECENT("Recently Played"),
    STARRED("Favorites"),
    RANDOM("Random"),
    ;

    val isReleaseYearSort: Boolean
        get() = this == RELEASE_YEAR_DESC || this == RELEASE_YEAR_ASC

    fun pillLabel(selected: Boolean): String = when (this) {
        RELEASE_YEAR_DESC -> if (selected) "Release Date ↓" else label
        RELEASE_YEAR_ASC -> if (selected) "Release Date ↑" else label
        else -> label
    }

    fun toggledReleaseYearOrder(): LibraryAlbumSortOrder = when (this) {
        RELEASE_YEAR_DESC -> RELEASE_YEAR_ASC
        else -> RELEASE_YEAR_DESC
    }
}

/**
 * Sort orders for an artist's discography on the Artist Detail screen.
 *
 * Defaults to [RELEASE_YEAR_DESC] (newest release first, missing/zero years last).
 */
enum class ArtistAlbumSortOrder(
    val label: String,
    val compactLabel: String,
    val menuGroupId: Int,
) {
    RELEASE_YEAR_DESC(
        label = "Release Date (Newest First)",
        compactLabel = "Release Date ↓",
        menuGroupId = 0,
    ),
    RELEASE_YEAR_ASC(
        label = "Release Date (Oldest First)",
        compactLabel = "Release Date ↑",
        menuGroupId = 0,
    ),
    TITLE_ASC(
        label = "Title (A–Z)",
        compactLabel = "Title A–Z",
        menuGroupId = 1,
    ),
    RECENTLY_ADDED(
        label = "Recently Added",
        compactLabel = "Recently Added",
        menuGroupId = 1,
    ),
    SONG_COUNT_DESC(
        label = "Track Count",
        compactLabel = "Track Count",
        menuGroupId = 1,
    ),
    ;

    companion object {
        val Default: ArtistAlbumSortOrder = RELEASE_YEAR_DESC
    }
}

/**
 * Sort order for tracks inside the local folder browser.
 */
enum class LocalDirectorySortOrder(val label: String) {
    TRACK_NUMBER("Track Number"),
    FILE_NAME("File Name"),
    TITLE("Title"),
    ;

    companion object {
        val Default: LocalDirectorySortOrder = FILE_NAME

        fun fromNameOrDefault(name: String?): LocalDirectorySortOrder =
            entries.firstOrNull { it.name == name } ?: Default
    }
}

/**
 * Canonical sort orders for the Library Songs screen (`ALL_SONGS`).
 */
enum class LibrarySongSortOrder(
    val label: String,
    val compactLabel: String = label,
) {
    TITLE_ASC("By Title", "By Title"),
    ARTIST_ASC("By Artist", "By Artist"),
    RECENTLY_ADDED("Recently Added", "Recently Added"),
    RELEASE_YEAR_DESC("Release Date", "Release Date"),
    DURATION_DESC("Duration", "Duration"),
    ;

    companion object {
        val Default: LibrarySongSortOrder = TITLE_ASC

        fun fromNameOrDefault(name: String?): LibrarySongSortOrder =
            entries.firstOrNull { it.name == name } ?: Default
    }
}

/**
 * Deterministic song comparators whose semantics mirror the Room SQL queries in `:core:database`.
 */
object SongSortComparators {

    val TitleAscending: Comparator<Song> = Comparator { a, b ->
        val titleCmp = a.title.lowercase(Locale.ROOT).compareTo(b.title.lowercase(Locale.ROOT))
        if (titleCmp != 0) return@Comparator titleCmp
        val artistCmp = a.displayArtist.lowercase(Locale.ROOT).compareTo(b.displayArtist.lowercase(Locale.ROOT))
        if (artistCmp != 0) return@Comparator artistCmp
        a.id.compareTo(b.id)
    }

    val ArtistAscending: Comparator<Song> = Comparator { a, b ->
        val artistCmp = a.displayArtist.lowercase(Locale.ROOT).compareTo(b.displayArtist.lowercase(Locale.ROOT))
        if (artistCmp != 0) return@Comparator artistCmp
        val albumCmp = (a.albumTitle ?: "").lowercase(Locale.ROOT).compareTo((b.albumTitle ?: "").lowercase(Locale.ROOT))
        if (albumCmp != 0) return@Comparator albumCmp
        val discCmp = a.discNumber.compareTo(b.discNumber)
        if (discCmp != 0) return@Comparator discCmp
        val trackCmp = (a.trackNumber ?: Int.MAX_VALUE).compareTo(b.trackNumber ?: Int.MAX_VALUE)
        if (trackCmp != 0) return@Comparator trackCmp
        TitleAscending.compare(a, b)
    }

    val RecentlyAddedDescending: Comparator<Song> = Comparator { a, b ->
        val missingCmp = timestampMissingRank(a.createdAtEpochMs)
            .compareTo(timestampMissingRank(b.createdAtEpochMs))
        if (missingCmp != 0) return@Comparator missingCmp
        val createdCmp = (b.createdAtEpochMs ?: 0L).compareTo(a.createdAtEpochMs ?: 0L)
        if (createdCmp != 0) return@Comparator createdCmp
        TitleAscending.compare(a, b)
    }

    val ReleaseYearDescending: Comparator<Song> = Comparator { a, b ->
        val missingCmp = yearMissingRank(a.year).compareTo(yearMissingRank(b.year))
        if (missingCmp != 0) return@Comparator missingCmp
        val yearCmp = effectiveYear(b.year).compareTo(effectiveYear(a.year))
        if (yearCmp != 0) return@Comparator yearCmp
        TitleAscending.compare(a, b)
    }

    val DurationDescending: Comparator<Song> = Comparator { a, b ->
        val durationCmp = b.durationMs.compareTo(a.durationMs)
        if (durationCmp != 0) return@Comparator durationCmp
        TitleAscending.compare(a, b)
    }

    fun comparatorFor(order: LibrarySongSortOrder): Comparator<Song> = when (order) {
        LibrarySongSortOrder.TITLE_ASC -> TitleAscending
        LibrarySongSortOrder.ARTIST_ASC -> ArtistAscending
        LibrarySongSortOrder.RECENTLY_ADDED -> RecentlyAddedDescending
        LibrarySongSortOrder.RELEASE_YEAR_DESC -> ReleaseYearDescending
        LibrarySongSortOrder.DURATION_DESC -> DurationDescending
    }

    fun sortSongs(
        songs: List<Song>,
        order: LibrarySongSortOrder = LibrarySongSortOrder.Default,
    ): List<Song> {
        if (songs.size <= 1) return songs
        return songs.sortedWith(comparatorFor(order))
    }

    private fun yearMissingRank(year: Int?): Int =
        if (year != null && year > 0) 0 else 1

    private fun effectiveYear(year: Int?): Int =
        if (year != null && year > 0) year else 0

    private fun timestampMissingRank(epochMs: Long?): Int =
        if (epochMs != null && epochMs > 0L) 0 else 1
}

/**
 * Deterministic album comparators whose semantics mirror the Room SQL queries in `:core:database`.
 *
 * Missing (`null`) or non-positive (`<= 0`) release years always sort at the end regardless of
 * ascending/descending direction, with stable secondary tie-breaking by sortName/title and id.
 */
object AlbumSortComparators {

    val ReleaseYearDescending: Comparator<Album> = Comparator { a, b ->
        val missingCmp = yearMissingRank(a.year).compareTo(yearMissingRank(b.year))
        if (missingCmp != 0) return@Comparator missingCmp
        val yearCmp = effectiveYear(b.year).compareTo(effectiveYear(a.year))
        if (yearCmp != 0) return@Comparator yearCmp
        compareTitleAndId(a, b)
    }

    val ReleaseYearAscending: Comparator<Album> = Comparator { a, b ->
        val missingCmp = yearMissingRank(a.year).compareTo(yearMissingRank(b.year))
        if (missingCmp != 0) return@Comparator missingCmp
        val yearCmp = effectiveYear(a.year).compareTo(effectiveYear(b.year))
        if (yearCmp != 0) return@Comparator yearCmp
        compareTitleAndId(a, b)
    }

    val TitleAscending: Comparator<Album> = Comparator { a, b ->
        compareTitleAndId(a, b)
    }

    val RecentlyAddedDescending: Comparator<Album> = Comparator { a, b ->
        val missingCmp = timestampMissingRank(a.createdAtEpochMs)
            .compareTo(timestampMissingRank(b.createdAtEpochMs))
        if (missingCmp != 0) return@Comparator missingCmp
        val createdCmp = (b.createdAtEpochMs ?: 0L).compareTo(a.createdAtEpochMs ?: 0L)
        if (createdCmp != 0) return@Comparator createdCmp
        ReleaseYearDescending.compare(a, b)
    }

    val SongCountDescending: Comparator<Album> = Comparator { a, b ->
        val countCmp = b.songCount.compareTo(a.songCount)
        if (countCmp != 0) return@Comparator countCmp
        ReleaseYearDescending.compare(a, b)
    }

    fun comparatorFor(order: ArtistAlbumSortOrder): Comparator<Album> = when (order) {
        ArtistAlbumSortOrder.RELEASE_YEAR_DESC -> ReleaseYearDescending
        ArtistAlbumSortOrder.RELEASE_YEAR_ASC -> ReleaseYearAscending
        ArtistAlbumSortOrder.TITLE_ASC -> TitleAscending
        ArtistAlbumSortOrder.RECENTLY_ADDED -> RecentlyAddedDescending
        ArtistAlbumSortOrder.SONG_COUNT_DESC -> SongCountDescending
    }

    fun sortArtistAlbums(
        albums: List<Album>,
        order: ArtistAlbumSortOrder = ArtistAlbumSortOrder.Default,
    ): List<Album> {
        if (albums.size <= 1) return albums
        return albums.sortedWith(comparatorFor(order))
    }

    fun sortByReleaseYear(
        albums: List<Album>,
        descending: Boolean = true,
    ): List<Album> {
        if (albums.size <= 1) return albums
        val comparator = if (descending) ReleaseYearDescending else ReleaseYearAscending
        return albums.sortedWith(comparator)
    }

    private fun yearMissingRank(year: Int?): Int =
        if (year != null && year > 0) 0 else 1

    private fun effectiveYear(year: Int?): Int =
        if (year != null && year > 0) year else 0

    private fun timestampMissingRank(epochMs: Long?): Int =
        if (epochMs != null && epochMs > 0L) 0 else 1

    private fun compareTitleAndId(a: Album, b: Album): Int {
        val sortKeyCmp = effectiveSortTitle(a).compareTo(effectiveSortTitle(b))
        if (sortKeyCmp != 0) return sortKeyCmp
        val titleCmp = a.title.lowercase(Locale.ROOT).compareTo(b.title.lowercase(Locale.ROOT))
        if (titleCmp != 0) return titleCmp
        return a.id.compareTo(b.id)
    }

    private fun effectiveSortTitle(album: Album): String =
        (album.sortName?.takeIf { it.isNotEmpty() } ?: album.title).lowercase(Locale.ROOT)
}
