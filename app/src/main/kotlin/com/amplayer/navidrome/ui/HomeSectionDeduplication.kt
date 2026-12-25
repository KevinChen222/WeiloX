package com.amplayer.navidrome.ui

import java.util.Locale
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.toImmutableList

internal data class DeduplicatedRecentHomeResult(
    val mergedRecentItems: ImmutableList<HomeShelfItem>,
    val mergedRecentSubtitle: String?,
    val remainingCustomSections: List<HomeSectionSpec>,
    val aliasedRecentSectionIds: Set<String>,
)

/**
 * Identifies plugin custom home sections that represent "Recently Played" so they can be merged
 * into the host container-aware Recently Played shelf instead of rendering two consecutive shelves.
 */
internal fun isRecentPlayedCustomSection(
    section: HomeSectionSpec,
    recentTitle: String,
): Boolean {
    val normId = section.id.trim().lowercase(Locale.ROOT)
    val idMatches = normId == ListenNowSectionIds.RECENT ||
        normId == "recently_played" ||
        normId == "recently-played" ||
        normId == "recent_albums" ||
        normId == "recent_played" ||
        normId.endsWith("_recent") ||
        normId.endsWith("-recent") ||
        normId.endsWith("_recently_played") ||
        normId.endsWith("-recently-played")
    if (idMatches) return true

    val normTitle = section.title.trim()
    if (normTitle.isEmpty()) return false
    val normRecentTitle = recentTitle.trim()
    return (normRecentTitle.isNotEmpty() && normTitle.equals(normRecentTitle, ignoreCase = true)) ||
        normTitle.equals("Recently Played", ignoreCase = true)
}

internal fun deduplicateRecentCustomSections(
    hostRecentItems: ImmutableList<HomeShelfItem>,
    customSections: List<HomeSectionSpec>,
    recentTitle: String,
): DeduplicatedRecentHomeResult {
    if (hostRecentItems.isEmpty() || customSections.isEmpty()) {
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
    for (custom in customSections) {
        if (isRecentPlayedCustomSection(custom, recentTitle)) {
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

internal fun normalizePluginSectionOrderAliases(
    pluginSectionOrder: List<String>,
    aliasedRecentSectionIds: Set<String>,
): List<String> {
    if (pluginSectionOrder.isEmpty() || aliasedRecentSectionIds.isEmpty()) return pluginSectionOrder
    return pluginSectionOrder.map { raw ->
        if (raw.trim() in aliasedRecentSectionIds) ListenNowSectionIds.RECENT else raw
    }
}
