package com.amplayer.navidrome.ui

import com.amplayer.navidrome.core.model.Album as DomainAlbum
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.source.PluginHomeSectionDisplayStyle
import com.amplayer.navidrome.core.source.PluginSectionAttribution
import java.util.Locale
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.toImmutableList

internal data class DeduplicatedRecentHomeResult(
    val mergedRecentItems: ImmutableList<HomeShelfItem>,
    val mergedRecentSubtitle: String?,
    val remainingCustomSections: List<HomeSectionSpec>,
    val aliasedRecentSectionIds: Set<String>,
)

internal data class DeduplicatedNewestHomeResult(
    val mergedNewestItems: ImmutableList<HomeShelfItem>,
    val mergedNewestSubtitle: String?,
    val mergedNewestDisplayStyle: PluginHomeSectionDisplayStyle,
    val mergedNewestAttribution: PluginSectionAttribution?,
    val mergedNewestHasMore: Boolean,
    val mergedNewestSeeAllTargetId: String?,
    val remainingCustomSections: List<HomeSectionSpec>,
    val aliasedNewestSectionIds: Set<String>,
)

/**
 * Identifies plugin custom home sections that represent "Recently Played" so they can be merged
 * into the host container-aware Recently Played shelf instead of rendering two consecutive shelves.
 */
internal fun isRecentPlayedCustomSection(
    section: HomeSectionSpec,
    recentTitle: String,
    localizedRecentTitles: Set<String> = emptySet(),
): Boolean {
    val normId = section.id.trim().lowercase(Locale.ROOT)
    val idMatches = normId == ListenNowSectionIds.RECENT ||
        normId == "recently_played" ||
        normId == "recently-played" ||
        normId == "recent_albums" ||
        normId == "recent-albums" ||
        normId == "recent_played" ||
        normId == "recent-played" ||
        normId == "recent_collections" ||
        normId == "recent-collections" ||
        normId.endsWith("_recent") ||
        normId.endsWith("-recent") ||
        normId.endsWith("_recently_played") ||
        normId.endsWith("-recently-played") ||
        normId.endsWith("_recent_played") ||
        normId.endsWith("-recent-played") ||
        normId.endsWith("_recent_albums") ||
        normId.endsWith("-recent-albums") ||
        normId.endsWith("_recent_collections") ||
        normId.endsWith("-recent-collections")
    if (idMatches) return true

    val normTitle = section.title.trim()
    if (normTitle.isEmpty()) return false
    val normRecentTitle = recentTitle.trim()
    return (normRecentTitle.isNotEmpty() && normTitle.equals(normRecentTitle, ignoreCase = true)) ||
        normTitle.equals("Recently Played", ignoreCase = true) ||
        localizedRecentTitles.any { alias ->
            val trimmed = alias.trim()
            trimmed.isNotEmpty() && normTitle.equals(trimmed, ignoreCase = true)
        }
}

/**
 * Identifies plugin custom home sections that represent "Recently Added" / newest albums so
 * full-catalog-sync plugins (e.g., Navidrome) merge with host Room `newest` into a single shelf.
 */
internal fun isNewestAddedCustomSection(
    section: HomeSectionSpec,
    newestTitle: String,
): Boolean {
    val normId = section.id.trim().lowercase(Locale.ROOT)
    val idMatches = normId == ListenNowSectionIds.NEWEST ||
        normId == "recently_added" ||
        normId == "recently-added" ||
        normId == "newest_albums" ||
        normId == "newest-albums" ||
        normId.endsWith("_newest") ||
        normId.endsWith("-newest") ||
        normId.endsWith("_recently_added") ||
        normId.endsWith("-recently-added")
    if (idMatches) return true

    val normTitle = section.title.trim()
    if (normTitle.isEmpty()) return false
    val normNewestTitle = newestTitle.trim()
    return (normNewestTitle.isNotEmpty() && normTitle.equals(normNewestTitle, ignoreCase = true)) ||
        normTitle.equals("Recently Added", ignoreCase = true)
}

internal fun deduplicateRecentCustomSections(
    hostRecentItems: ImmutableList<HomeShelfItem>,
    customSections: List<HomeSectionSpec>,
    recentTitle: String,
    localizedRecentTitles: Set<String> = emptySet(),
): DeduplicatedRecentHomeResult {
    if (customSections.isEmpty()) {
        return DeduplicatedRecentHomeResult(
            mergedRecentItems = hostRecentItems,
            mergedRecentSubtitle = null,
            remainingCustomSections = customSections,
            aliasedRecentSectionIds = emptySet(),
        )
    }

    val matchingRecent = ArrayList<HomeSectionSpec>()
    val remaining = ArrayList<HomeSectionSpec>(customSections.size)
    val aliasedIds = HashSet<String>()
    var firstRecentIndexInRemaining = -1
    for (custom in customSections) {
        if (isRecentPlayedCustomSection(custom, recentTitle, localizedRecentTitles)) {
            if (matchingRecent.isEmpty()) {
                firstRecentIndexInRemaining = remaining.size
            }
            matchingRecent.add(custom)
            aliasedIds.add(custom.id)
        } else {
            remaining.add(custom)
        }
    }
    if (matchingRecent.isEmpty()) {
        return DeduplicatedRecentHomeResult(
            mergedRecentItems = hostRecentItems,
            mergedRecentSubtitle = null,
            remainingCustomSections = customSections,
            aliasedRecentSectionIds = emptySet(),
        )
    }

    // When host history is still empty, collapse duplicate remote recent sections and deduplicate
    // their items while preserving the primary remote section's identity and order.
    if (hostRecentItems.isEmpty()) {
        val primary = matchingRecent.first()
        val limit = maxOf(ListenNowLoader.HOME_SECTION_PAGE_SIZE, primary.items.size)
        val seenKeys = HashSet<String>(limit)
        val dedupedItems = ArrayList<HomeShelfItem>(limit)
        var subtitle = primary.subtitle?.takeIf { it.isNotBlank() }
        for (section in matchingRecent) {
            if (subtitle == null && !section.subtitle.isNullOrBlank()) {
                subtitle = section.subtitle
            }
            for (item in section.items) {
                if (dedupedItems.size >= limit) break
                if (seenKeys.add(item.stableKey)) {
                    dedupedItems.add(item)
                }
            }
        }
        val collapsedPrimary = primary.copy(
            items = dedupedItems.toImmutableList(),
            subtitle = subtitle,
        )
        val nextRemaining = ArrayList<HomeSectionSpec>(remaining.size + 1).apply {
            addAll(remaining)
            add(firstRecentIndexInRemaining.coerceIn(0, size), collapsedPrimary)
        }
        val secondaryAliases = matchingRecent.drop(1).mapTo(HashSet()) { it.id }
        return DeduplicatedRecentHomeResult(
            mergedRecentItems = hostRecentItems,
            mergedRecentSubtitle = null,
            remainingCustomSections = nextRemaining,
            aliasedRecentSectionIds = secondaryAliases,
        )
    }

    val limit = maxOf(ListenNowLoader.HOME_SECTION_PAGE_SIZE, hostRecentItems.size)
    val seenKeys = HashSet<String>(limit)
    val merged = ArrayList<HomeShelfItem>(limit)
    for (item in hostRecentItems) {
        if (merged.size < limit && seenKeys.add(item.stableKey)) {
            merged.add(item)
        }
    }
    var subtitle: String? = null
    for (section in matchingRecent) {
        if (subtitle == null && !section.subtitle.isNullOrBlank()) {
            subtitle = section.subtitle
        }
        for (item in section.items) {
            if (merged.size >= limit) break
            if (seenKeys.add(item.stableKey)) {
                merged.add(item)
            }
        }
    }

    return DeduplicatedRecentHomeResult(
        mergedRecentItems = merged.toImmutableList(),
        mergedRecentSubtitle = subtitle,
        remainingCustomSections = remaining,
        aliasedRecentSectionIds = aliasedIds,
    )
}

/**
 * Merges host `newest` albums with any matching plugin `Recently Added` / `*_newest` custom section
 * into one canonical shelf. Prefers the plugin's server-sorted newest items first so full-sync
 * plugins surface true newest additions rather than alphabetical local catalog rows.
 */
internal fun deduplicateNewestCustomSections(
    hostNewestAlbums: ImmutableList<DomainAlbum>,
    customSections: List<HomeSectionSpec>,
    newestTitle: String,
): DeduplicatedNewestHomeResult {
    val hostNewestItems = hostNewestAlbums.toHomeAlbumShelfItems()
    if (hostNewestItems.isEmpty() || customSections.isEmpty()) {
        return DeduplicatedNewestHomeResult(
            mergedNewestItems = hostNewestItems,
            mergedNewestSubtitle = null,
            mergedNewestDisplayStyle = PluginHomeSectionDisplayStyle.AUTO,
            mergedNewestAttribution = null,
            mergedNewestHasMore = false,
            mergedNewestSeeAllTargetId = null,
            remainingCustomSections = customSections,
            aliasedNewestSectionIds = emptySet(),
        )
    }

    val matchingNewest = ArrayList<HomeSectionSpec>()
    val remaining = ArrayList<HomeSectionSpec>(customSections.size)
    val aliasedIds = HashSet<String>()
    for (custom in customSections) {
        if (isNewestAddedCustomSection(custom, newestTitle)) {
            matchingNewest.add(custom)
            aliasedIds.add(custom.id)
        } else {
            remaining.add(custom)
        }
    }
    if (matchingNewest.isEmpty()) {
        return DeduplicatedNewestHomeResult(
            mergedNewestItems = hostNewestItems,
            mergedNewestSubtitle = null,
            mergedNewestDisplayStyle = PluginHomeSectionDisplayStyle.AUTO,
            mergedNewestAttribution = null,
            mergedNewestHasMore = false,
            mergedNewestSeeAllTargetId = null,
            remainingCustomSections = customSections,
            aliasedNewestSectionIds = emptySet(),
        )
    }

    val limit = maxOf(ListenNowLoader.HOME_SECTION_PAGE_SIZE, hostNewestItems.size)
    val seenKeys = HashSet<String>(limit)
    val merged = ArrayList<HomeShelfItem>(limit)
    var subtitle: String? = null
    var displayStyle = PluginHomeSectionDisplayStyle.AUTO
    var attribution: PluginSectionAttribution? = null
    var hasMore = false
    var seeAllTargetId: String? = null
    for (section in matchingNewest) {
        if (subtitle == null && !section.subtitle.isNullOrBlank()) subtitle = section.subtitle
        if (displayStyle == PluginHomeSectionDisplayStyle.AUTO) displayStyle = section.displayStyle
        if (attribution == null && section.attribution != null) attribution = section.attribution
        if (section.hasMore) hasMore = true
        if (seeAllTargetId == null && !section.seeAllTargetId.isNullOrBlank()) seeAllTargetId = section.seeAllTargetId
        for (item in section.items) {
            if (merged.size >= limit) break
            if (seenKeys.add(item.stableKey)) {
                merged.add(item)
            }
        }
    }
    for (item in hostNewestItems) {
        if (merged.size >= limit) break
        if (seenKeys.add(item.stableKey)) {
            merged.add(item)
        }
    }

    return DeduplicatedNewestHomeResult(
        mergedNewestItems = merged.toImmutableList(),
        mergedNewestSubtitle = subtitle,
        mergedNewestDisplayStyle = displayStyle,
        mergedNewestAttribution = attribution,
        mergedNewestHasMore = hasMore,
        mergedNewestSeeAllTargetId = seeAllTargetId,
        remainingCustomSections = remaining,
        aliasedNewestSectionIds = aliasedIds,
    )
}

internal fun normalizePluginSectionOrderAliases(
    pluginSectionOrder: List<String>,
    aliasedRecentSectionIds: Set<String>,
    aliasedNewestSectionIds: Set<String> = emptySet(),
): List<String> {
    if (pluginSectionOrder.isEmpty() || (aliasedRecentSectionIds.isEmpty() && aliasedNewestSectionIds.isEmpty())) {
        return pluginSectionOrder
    }
    return pluginSectionOrder.map { raw ->
        val trimmed = raw.trim()
        when {
            trimmed in aliasedRecentSectionIds -> ListenNowSectionIds.RECENT
            trimmed in aliasedNewestSectionIds -> ListenNowSectionIds.NEWEST
            else -> raw
        }
    }
}

/**
 * Finalizes default Home shelf order: applies explicit user plugin order when provided, or promotes
 * a non-empty `Recently Played` shelf ahead of `Recently Added` on default Home so F0 always opens
 * with `Recently Played` immediately beneath `Top Picks for You`.
 */
internal fun finalizeListenNowDisplaySections(
    rows: List<ListenNowDisplaySection>,
    applySectionCustomization: Boolean,
    pluginSectionOrder: List<String>,
    aliasedRecentSectionIds: Set<String>,
    aliasedNewestSectionIds: Set<String>,
    recentTitle: String,
    localizedRecentTitles: Set<String> = emptySet(),
): ImmutableList<ListenNowDisplaySection> {
    if (!applySectionCustomization && pluginSectionOrder.isNotEmpty() && rows.size > 1) {
        val specs = rows.filterIsInstance<ListenNowDisplaySection.Shelf>().map { it.spec }
        val normalizedOrder = normalizePluginSectionOrderAliases(
            pluginSectionOrder = pluginSectionOrder,
            aliasedRecentSectionIds = aliasedRecentSectionIds,
            aliasedNewestSectionIds = aliasedNewestSectionIds,
        )
        val presentIds = specs.mapTo(HashSet(specs.size)) { it.id }
        val fallbackRecentId = if (ListenNowSectionIds.RECENT !in presentIds) {
            specs.firstOrNull { isRecentPlayedCustomSection(it, recentTitle, localizedRecentTitles) }?.id
        } else {
            null
        }
        val fallbackNewestId = if (ListenNowSectionIds.NEWEST !in presentIds) {
            specs.firstOrNull { isNewestAddedCustomSection(it, "") }?.id
        } else {
            null
        }
        val resolvedOrder = if (fallbackRecentId != null || fallbackNewestId != null) {
            normalizedOrder.map { raw ->
                when (raw.trim()) {
                    ListenNowSectionIds.RECENT -> fallbackRecentId ?: raw
                    ListenNowSectionIds.NEWEST -> fallbackNewestId ?: raw
                    else -> raw
                }
            }
        } else {
            normalizedOrder
        }
        return orderPluginHomeSections(specs, resolvedOrder)
            .map { ListenNowDisplaySection.Shelf(it) }
            .toImmutableList()
    }
    if (!applySectionCustomization && rows.size > 1) {
        val recentIndex = rows.indexOfFirst { row ->
            row is ListenNowDisplaySection.Shelf && isRecentPlayedCustomSection(row.spec, recentTitle, localizedRecentTitles)
        }
        if (recentIndex > 0) {
            val reordered = ArrayList<ListenNowDisplaySection>(rows.size)
            reordered.add(rows[recentIndex])
            for (index in rows.indices) {
                if (index != recentIndex) reordered.add(rows[index])
            }
            return reordered.toImmutableList()
        }
    }
    return rows.toImmutableList()
}

/**
 * Pure guard deciding when `ListenNowHeroCarouselSection`'s `LazyRow` should reset to index 0 after
 * an async scan or Top Picks reorder changes the head item, while never fighting active or resting
 * manual user swipes when the head item has not changed.
 */
internal fun shouldAutoResetHeroCarouselToHead(
    previousServerId: ServerId?,
    previousHeadKey: String?,
    currentServerId: ServerId,
    currentHeadKey: String?,
    isScrollInProgress: Boolean,
    firstVisibleItemIndex: Int = 0,
    firstVisibleItemScrollOffset: Int = 0,
): Boolean {
    if (isScrollInProgress || currentHeadKey == null) return false
    val hasDrifted = firstVisibleItemIndex > 0 || firstVisibleItemScrollOffset > 0
    if (previousServerId != null && previousServerId != currentServerId) return hasDrifted
    if (previousHeadKey == null) return hasDrifted
    return previousHeadKey != currentHeadKey
}
