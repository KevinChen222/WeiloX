package com.amplayer.navidrome.core.pluginruntime.cache

import com.amplayer.navidrome.core.source.EpisodeResumeProgress
import com.amplayer.navidrome.core.source.PluginShelfItem
import com.amplayer.navidrome.core.source.PluginSnapshotEntry
import java.util.concurrent.ConcurrentHashMap
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.toImmutableList

private data class RecentCollectionMergeSource(
    val items: List<PluginShelfItem>,
    val savedAtEpochMs: Long,
    val isProvisional: Boolean,
    val sourceOrder: Int,
)

internal fun recentCollectionKey(item: PluginShelfItem): String = when (item) {
    is PluginShelfItem.AlbumItem -> "album:${item.album.id}"
    is PluginShelfItem.PlaylistItem -> "playlist:${item.playlist.id}"
    is PluginShelfItem.PodcastItem -> "podcast:${item.podcast.id}"
    is PluginShelfItem.SongItem -> "song:${item.song.id}"
    is PluginShelfItem.ArtistItem -> "artist:${item.artist.id}"
}

internal fun dedupeRecentCollections(
    items: List<PluginShelfItem>,
    maxItems: Int = PluginSnapshotCacheStore.MAX_RECENT_COLLECTIONS,
): ImmutableList<PluginShelfItem> = buildList(maxItems) {
    val seen = HashSet<String>(maxItems)
    for (item in items) {
        if (size >= maxItems) break
        if (seen.add(recentCollectionKey(item))) add(item)
    }
}.toImmutableList()

internal fun prependRecentCollection(
    existing: ImmutableList<PluginShelfItem>,
    item: PluginShelfItem,
    maxItems: Int = PluginSnapshotCacheStore.MAX_RECENT_COLLECTIONS,
): ImmutableList<PluginShelfItem> {
    val targetKey = recentCollectionKey(item)
    return buildList(maxItems) {
        add(item)
        for (entry in existing) {
            if (size >= maxItems) break
            if (recentCollectionKey(entry) != targetKey) add(entry)
        }
    }.toImmutableList()
}

internal fun provisionalRecentSourcesForScope(targetScopeKey: String): List<String> = when {
    PluginSnapshotCacheStore.isAnonymousOrGuestScope(targetScopeKey) -> emptyList()
    targetScopeKey == PluginSnapshotCacheStore.AUTHENTICATED_FALLBACK_SCOPE_KEY -> listOf(
        PluginSnapshotCacheStore.GUEST_ACCOUNT_SCOPE_KEY,
        PluginSnapshotEntry.ANONYMOUS_ACCOUNT_SCOPE,
    )
    else -> listOf(
        PluginSnapshotCacheStore.AUTHENTICATED_FALLBACK_SCOPE_KEY,
        PluginSnapshotCacheStore.GUEST_ACCOUNT_SCOPE_KEY,
        PluginSnapshotEntry.ANONYMOUS_ACCOUNT_SCOPE,
    )
}

internal fun adoptProvisionalRecentCollectionsInternal(
    pluginId: String,
    targetScopeKey: String,
    adoptionLocks: ConcurrentHashMap<String, Any>,
    loadSnapshot: (String, String) -> CachedPluginSnapshot<ImmutableList<PluginShelfItem>>?,
    saveMerged: (String, String, List<PluginShelfItem>) -> ImmutableList<PluginShelfItem>,
    deleteSlot: (String, String) -> Unit,
    maxItems: Int = PluginSnapshotCacheStore.MAX_RECENT_COLLECTIONS,
): CachedPluginSnapshot<ImmutableList<PluginShelfItem>>? {
    val provisionalSources = provisionalRecentSourcesForScope(targetScopeKey)
    if (provisionalSources.isEmpty()) {
        return loadSnapshot(pluginId, targetScopeKey)
    }
    val lock = adoptionLocks.computeIfAbsent(pluginId) { Any() }
    return synchronized(lock) {
        val nonEmptyProvisional = ArrayList<Pair<String, CachedPluginSnapshot<ImmutableList<PluginShelfItem>>>>(
            provisionalSources.size,
        )
        for (fromScope in provisionalSources) {
            val snap = loadSnapshot(pluginId, fromScope)
            if (snap != null && snap.value.isNotEmpty()) {
                nonEmptyProvisional.add(fromScope to snap)
            }
        }
        if (nonEmptyProvisional.isEmpty()) {
            return@synchronized loadSnapshot(pluginId, targetScopeKey)
        }

        val existingTarget = loadSnapshot(pluginId, targetScopeKey)
        val sources = ArrayList<RecentCollectionMergeSource>(nonEmptyProvisional.size + 1)
        nonEmptyProvisional.forEachIndexed { idx, (_, snap) ->
            sources.add(
                RecentCollectionMergeSource(
                    items = snap.value,
                    savedAtEpochMs = snap.savedAtEpochMs,
                    isProvisional = true,
                    sourceOrder = idx,
                ),
            )
        }
        if (existingTarget != null && existingTarget.value.isNotEmpty()) {
            sources.add(
                RecentCollectionMergeSource(
                    items = existingTarget.value,
                    savedAtEpochMs = existingTarget.savedAtEpochMs,
                    isProvisional = false,
                    sourceOrder = Int.MAX_VALUE,
                ),
            )
        }

        sources.sortWith(
            compareByDescending<RecentCollectionMergeSource> { it.savedAtEpochMs }
                .thenByDescending { it.isProvisional }
                .thenBy { it.sourceOrder },
        )

        val merged = buildList(maxItems) {
            val seen = HashSet<String>(maxItems)
            for (src in sources) {
                for (item in src.items) {
                    if (size >= maxItems) break
                    if (seen.add(recentCollectionKey(item))) add(item)
                }
                if (size >= maxItems) break
            }
        }.toImmutableList()

        saveMerged(pluginId, targetScopeKey, merged)
        for ((fromScope, _) in nonEmptyProvisional) {
            deleteSlot(pluginId, fromScope)
        }
        loadSnapshot(pluginId, targetScopeKey)
    }
}

/**
 * Safely merges persistent user state (`RECENT_COLLECTIONS` + `EPISODE_RESUME`) from a legacy or
 * provisional same-account scope (such as a `nickname`-only scope prior to `account.id` resolution)
 * into [targetScopeKey], then deletes the consumed source slots.
 *
 * Callers MUST verify that [fromScopeKey] and [targetScopeKey] belong to the same account
 * (never two distinct concrete `account.id`s).
 */
internal fun migrateScopePersistentStateInternal(
    pluginId: String,
    fromScopeKey: String,
    targetScopeKey: String,
    adoptionLocks: ConcurrentHashMap<String, Any>,
    loadRecentSnapshot: (String, String) -> CachedPluginSnapshot<ImmutableList<PluginShelfItem>>?,
    saveRecentMerged: (String, String, List<PluginShelfItem>) -> ImmutableList<PluginShelfItem>,
    deleteRecentSlot: (String, String) -> Unit,
    loadEpisodeResume: (String, String) -> Map<String, EpisodeResumeProgress>,
    saveEpisodeResumeMerged: (String, String, Map<String, EpisodeResumeProgress>) -> Unit,
    deleteEpisodeResumeSlot: (String, String) -> Unit,
    maxRecentItems: Int = PluginSnapshotCacheStore.MAX_RECENT_COLLECTIONS,
    maxEpisodeEntries: Int = PluginSnapshotCacheStore.MAX_EPISODE_RESUME_ENTRIES,
): Boolean {
    if (fromScopeKey == targetScopeKey) return false
    if (PluginSnapshotCacheStore.isAnonymousOrGuestScope(targetScopeKey)) return false
    val lock = adoptionLocks.computeIfAbsent(pluginId) { Any() }
    return synchronized(lock) {
        var migrated = false

        val fromRecent = loadRecentSnapshot(pluginId, fromScopeKey)
        if (fromRecent != null && fromRecent.value.isNotEmpty()) {
            val existingTarget = loadRecentSnapshot(pluginId, targetScopeKey)
            val sources = ArrayList<RecentCollectionMergeSource>(2)
            sources.add(
                RecentCollectionMergeSource(
                    items = fromRecent.value,
                    savedAtEpochMs = fromRecent.savedAtEpochMs,
                    isProvisional = true,
                    sourceOrder = 0,
                ),
            )
            if (existingTarget != null && existingTarget.value.isNotEmpty()) {
                sources.add(
                    RecentCollectionMergeSource(
                        items = existingTarget.value,
                        savedAtEpochMs = existingTarget.savedAtEpochMs,
                        isProvisional = false,
                        sourceOrder = 1,
                    ),
                )
            }
            sources.sortWith(
                compareByDescending<RecentCollectionMergeSource> { it.savedAtEpochMs }
                    .thenByDescending { it.isProvisional }
                    .thenBy { it.sourceOrder },
            )
            val merged = buildList(maxRecentItems) {
                val seen = HashSet<String>(maxRecentItems)
                for (src in sources) {
                    for (item in src.items) {
                        if (size >= maxRecentItems) break
                        if (seen.add(recentCollectionKey(item))) add(item)
                    }
                    if (size >= maxRecentItems) break
                }
            }.toImmutableList()
            saveRecentMerged(pluginId, targetScopeKey, merged)
            deleteRecentSlot(pluginId, fromScopeKey)
            migrated = true
        }

        val fromResume = loadEpisodeResume(pluginId, fromScopeKey)
        if (fromResume.isNotEmpty()) {
            val targetResume = loadEpisodeResume(pluginId, targetScopeKey)
            val combined = LinkedHashMap<String, EpisodeResumeProgress>(fromResume.size + targetResume.size)
            combined.putAll(targetResume)
            for ((episodeId, candidate) in fromResume) {
                val current = combined[episodeId]
                if (current == null || candidate.updatedAtMs > current.updatedAtMs) {
                    combined[episodeId] = candidate
                }
            }
            val bounded = combined.values
                .sortedByDescending { it.updatedAtMs }
                .take(maxEpisodeEntries)
            val boundedMap = LinkedHashMap<String, EpisodeResumeProgress>(bounded.size).apply {
                for (entry in bounded) put(entry.episodeId, entry)
            }
            saveEpisodeResumeMerged(pluginId, targetScopeKey, boundedMap)
            deleteEpisodeResumeSlot(pluginId, fromScopeKey)
            migrated = true
        }

        migrated
    }
}
