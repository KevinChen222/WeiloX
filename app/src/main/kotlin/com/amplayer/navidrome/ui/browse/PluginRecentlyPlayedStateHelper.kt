package com.amplayer.navidrome.ui.browse

import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.source.EpisodeResumeProgress
import com.amplayer.navidrome.core.source.PluginAuthState
import com.amplayer.navidrome.core.source.PluginManager
import com.amplayer.navidrome.core.source.PluginShelfItem
import com.amplayer.navidrome.core.source.PluginSnapshotStorageController
import com.amplayer.navidrome.ui.HomeShelfItem
import com.amplayer.navidrome.ui.plugin.PluginLibraryState
import com.amplayer.navidrome.ui.plugin.toHomeShelfItem
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.ImmutableMap
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal data class RecentAuthTransitionDecision(
    val preservedRecentItems: ImmutableList<HomeShelfItem>,
    val preservedEpisodeResumeMap: ImmutableMap<String, EpisodeResumeProgress>,
    val isAnonToAuthCarryOver: Boolean,
    val isIdentityEnrichmentCarryOver: Boolean = false,
)

/**
 * Manages per-server plugin recently-played mutexes, live record timestamps, timestamp-ordered
 * hydration merges, and account-identity preservation rules across auth transitions.
 */
internal class PluginRecentlyPlayedStateHelper(
    private val clockMs: () -> Long,
) {
    private data class RecentItemTimestamp(
        val playedAtEpochMs: Long,
        val sequence: Long,
        val isLiveRecord: Boolean,
    )

    private data class RecentMergeCandidate(
        val item: HomeShelfItem,
        val playedAtEpochMs: Long,
        val isLiveRecord: Boolean,
        val tieOrder: Long,
    )

    private val mutexByServer = ConcurrentHashMap<ServerId, Mutex>()
    private val timestampsByServer = ConcurrentHashMap<ServerId, ConcurrentHashMap<String, RecentItemTimestamp>>()
    private val sequence = AtomicLong(0L)
    private val lastAuthenticatedIdentityByServer =
        ConcurrentHashMap<ServerId, PluginLibraryCoordinator.PluginRecentAccountIdentity>()

    fun mutexFor(serverId: ServerId): Mutex =
        mutexByServer.computeIfAbsent(serverId) { Mutex() }

    fun clearTracking(serverId: ServerId) {
        timestampsByServer.remove(serverId)
    }

    fun clearAll() {
        timestampsByServer.clear()
        lastAuthenticatedIdentityByServer.clear()
    }

    fun currentAccountIdentity(
        serverId: ServerId,
        pluginManager: PluginManager?,
        state: PluginLibraryState,
    ): PluginLibraryCoordinator.PluginRecentAccountIdentity {
        val installed = pluginManager?.installedPlugins?.value?.firstOrNull { it.serverId == serverId }
        if (installed != null) {
            return fromAuthState(installed.authState)
        }
        return if (state.serverId == serverId) {
            PluginLibraryCoordinator.PluginRecentAccountIdentity(isLoggedIn = state.isLoggedIn, accountKey = null)
        } else {
            PluginLibraryCoordinator.PluginRecentAccountIdentity(isLoggedIn = false, accountKey = null)
        }
    }

    fun isPersistAllowed(
        serverId: ServerId,
        expectedIdentity: PluginLibraryCoordinator.PluginRecentAccountIdentity,
        expectedAuthRevision: Long?,
        pluginManager: PluginManager?,
        state: PluginLibraryState,
    ): Boolean {
        if (pluginManager != null) {
            return shouldPreserveAcrossAuthTransition(
                previous = expectedIdentity,
                next = currentAccountIdentity(serverId, pluginManager, state),
                lastAuthenticatedIdentity = lastAuthenticatedIdentityByServer[serverId],
            )
        }
        if (state.serverId != serverId) return true
        if (expectedIdentity.isLoggedIn && !state.isLoggedIn) return false
        return expectedAuthRevision == null || state.authRevision == expectedAuthRevision
    }

    fun recordInMemory(
        serverId: ServerId,
        item: HomeShelfItem,
        updateState: ((PluginLibraryState) -> PluginLibraryState) -> Unit,
    ) {
        val playedAtMs = clockMs()
        val seq = sequence.incrementAndGet()
        timestampsByServer
            .computeIfAbsent(serverId) { ConcurrentHashMap() }[item.stableKey] =
            RecentItemTimestamp(playedAtEpochMs = playedAtMs, sequence = seq, isLiveRecord = true)
        updateState { state ->
            if (state.serverId == serverId) state.withRecentlyPlayedItem(item) else state
        }
    }

    fun resolveAuthTransition(
        serverId: ServerId,
        isSameServer: Boolean,
        previousIdentity: PluginLibraryCoordinator.PluginRecentAccountIdentity?,
        nextIdentity: PluginLibraryCoordinator.PluginRecentAccountIdentity,
        currentState: PluginLibraryState,
    ): RecentAuthTransitionDecision {
        val lastAuthenticatedIdentity = lastAuthenticatedIdentityByServer[serverId]
        val preserveRecent = if (isSameServer) {
            shouldPreserveAcrossAuthTransition(
                previous = previousIdentity,
                next = nextIdentity,
                lastAuthenticatedIdentity = lastAuthenticatedIdentity,
            )
        } else {
            // Preserve items recorded on the same server before observer's initial emission.
            currentState.serverId == serverId
        }
        val isAnonToAuthCarryOver = isSameServer &&
            previousIdentity?.isLoggedIn == false &&
            nextIdentity.isLoggedIn &&
            preserveRecent
        val isIdentityEnrichmentCarryOver = isSameServer &&
            previousIdentity != null &&
            previousIdentity.isLoggedIn &&
            nextIdentity.isLoggedIn &&
            previousIdentity.accountKey != nextIdentity.accountKey &&
            preserveRecent

        if (nextIdentity.isLoggedIn && nextIdentity.accountKey != null) {
            lastAuthenticatedIdentityByServer.compute(serverId) { _, existing ->
                if (existing != null &&
                    !existing.accountId.isNullOrBlank() &&
                    nextIdentity.accountId.isNullOrBlank() &&
                    !existing.nickname.isNullOrBlank() &&
                    existing.nickname == nextIdentity.nickname
                ) {
                    existing
                } else {
                    nextIdentity
                }
            }
        }

        val preservedRecentItems = if (preserveRecent) {
            currentState.takeIf { it.serverId == serverId }?.recentlyPlayedItems ?: persistentListOf()
        } else {
            timestampsByServer.remove(serverId)
            persistentListOf()
        }
        val preservedEpisodeResumeMap = if (preserveRecent) {
            currentState.takeIf { it.serverId == serverId }?.episodeResumeMap ?: persistentMapOf()
        } else {
            persistentMapOf()
        }
        return RecentAuthTransitionDecision(
            preservedRecentItems = preservedRecentItems,
            preservedEpisodeResumeMap = preservedEpisodeResumeMap,
            isAnonToAuthCarryOver = isAnonToAuthCarryOver,
            isIdentityEnrichmentCarryOver = isIdentityEnrichmentCarryOver,
        )
    }

    suspend fun hydrateFromStorage(
        serverId: ServerId,
        storage: PluginSnapshotStorageController,
        isCurrent: () -> Boolean,
        isStateCurrent: (PluginLibraryState) -> Boolean,
        persistPreservedToStorage: Boolean,
        updateState: ((PluginLibraryState) -> PluginLibraryState) -> Unit,
    ) {
        mutexFor(serverId).withLock {
            if (!isCurrent()) return@withLock
            val recentSnap = runSuspendCatching { storage.loadRecentlyPlayedItems(serverId) }.getOrNull()
            if (!isCurrent()) return@withLock
            val mappedRecent = recentSnap?.data
                ?.map { it.toHomeShelfItem(fallbackServerId = serverId) }
                .orEmpty()
            val savedAtMs = recentSnap?.savedAtEpochMs ?: 0L
            var mergedForCarryOverPersist: List<HomeShelfItem>? = null
            updateState { state ->
                if (!isStateCurrent(state)) return@updateState state
                val merged = mergeByTimestamp(
                    serverId = serverId,
                    inMemoryItems = state.recentlyPlayedItems,
                    persistedItems = mappedRecent,
                    persistedSavedAtMs = savedAtMs,
                )
                if (persistPreservedToStorage &&
                    merged.isNotEmpty() &&
                    merged.map { it.stableKey } != mappedRecent.map { it.stableKey }
                ) {
                    mergedForCarryOverPersist = merged
                }
                if (merged == state.recentlyPlayedItems) state else state.copy(recentlyPlayedItems = merged)
            }
            val toPersist = mergedForCarryOverPersist
            if (toPersist != null && isCurrent()) {
                val pluginItems = toPersist.mapNotNull(::toPluginShelfItemOrNull)
                if (pluginItems.isNotEmpty()) {
                    runSuspendCatching { storage.saveRecentlyPlayedItems(serverId, pluginItems) }
                }
            }
        }
    }

    fun mergeByTimestamp(
        serverId: ServerId,
        inMemoryItems: List<HomeShelfItem>,
        persistedItems: List<HomeShelfItem>,
        persistedSavedAtMs: Long,
        maxItems: Int = PluginLibraryState.MAX_RECENTLY_PLAYED_ITEMS,
    ): ImmutableList<HomeShelfItem> {
        if (inMemoryItems.isEmpty() && persistedItems.isEmpty()) return persistentListOf()
        val timestamps = timestampsByServer.computeIfAbsent(serverId) { ConcurrentHashMap() }
        val candidates = LinkedHashMap<String, RecentMergeCandidate>(inMemoryItems.size + persistedItems.size)
        val fallbackLiveMs = maxOf(clockMs(), persistedSavedAtMs)

        inMemoryItems.forEachIndexed { idx, item ->
            val recorded = timestamps[item.stableKey]
            val candidate = if (recorded != null) {
                RecentMergeCandidate(
                    item = item,
                    playedAtEpochMs = recorded.playedAtEpochMs,
                    isLiveRecord = recorded.isLiveRecord,
                    tieOrder = recorded.sequence,
                )
            } else {
                RecentMergeCandidate(
                    item = item,
                    playedAtEpochMs = fallbackLiveMs,
                    isLiveRecord = true,
                    tieOrder = (inMemoryItems.size - idx).toLong(),
                )
            }
            candidates.putIfAbsent(item.stableKey, candidate)
        }

        persistedItems.forEachIndexed { idx, item ->
            val diskOrder = (persistedItems.size - idx).toLong()
            val diskCandidate = RecentMergeCandidate(
                item = item,
                playedAtEpochMs = persistedSavedAtMs,
                isLiveRecord = false,
                tieOrder = diskOrder,
            )
            val existing = candidates[item.stableKey]
            if (existing == null || persistedSavedAtMs > existing.playedAtEpochMs) {
                candidates[item.stableKey] = diskCandidate
                val record = RecentItemTimestamp(
                    playedAtEpochMs = persistedSavedAtMs,
                    sequence = -idx.toLong() - 1L,
                    isLiveRecord = false,
                )
                if (existing == null) timestamps.putIfAbsent(item.stableKey, record)
                else timestamps[item.stableKey] = record
            }
        }

        return candidates.values
            .sortedWith(
                compareByDescending<RecentMergeCandidate> { it.playedAtEpochMs }
                    .thenByDescending { it.isLiveRecord }
                    .thenByDescending { it.tieOrder },
            )
            .take(maxItems)
            .map { it.item }
            .toImmutableList()
    }

    companion object {
        fun normalizeAccountKey(authState: PluginAuthState?): String? =
            if (authState?.loggedIn == true) {
                authState.account?.id?.trim()?.takeIf { it.isNotEmpty() }
                    ?: authState.account?.nickname?.trim()?.takeIf { it.isNotEmpty() }
            } else {
                null
            }

        fun fromAuthState(authState: PluginAuthState?): PluginLibraryCoordinator.PluginRecentAccountIdentity {
            if (authState?.loggedIn != true) {
                return PluginLibraryCoordinator.PluginRecentAccountIdentity(
                    isLoggedIn = false,
                    accountKey = null,
                    accountId = null,
                    nickname = null,
                )
            }
            val accountId = authState.account?.id?.trim()?.takeIf { it.isNotEmpty() }
            val nickname = authState.account?.nickname?.trim()?.takeIf { it.isNotEmpty() }
            return PluginLibraryCoordinator.PluginRecentAccountIdentity(
                isLoggedIn = true,
                accountKey = accountId ?: nickname,
                accountId = accountId,
                nickname = nickname,
            )
        }

        fun shouldPreserveAcrossAuthTransition(
            previous: PluginLibraryCoordinator.PluginRecentAccountIdentity?,
            next: PluginLibraryCoordinator.PluginRecentAccountIdentity,
            lastAuthenticatedAccountKey: String?,
        ): Boolean = shouldPreserveAcrossAuthTransition(
            previous = previous,
            next = next,
            lastAuthenticatedIdentity = lastAuthenticatedAccountKey?.let {
                PluginLibraryCoordinator.PluginRecentAccountIdentity(
                    isLoggedIn = true,
                    accountKey = it,
                )
            },
        )

        fun shouldPreserveAcrossAuthTransition(
            previous: PluginLibraryCoordinator.PluginRecentAccountIdentity?,
            next: PluginLibraryCoordinator.PluginRecentAccountIdentity,
            lastAuthenticatedIdentity: PluginLibraryCoordinator.PluginRecentAccountIdentity?,
        ): Boolean {
            if (previous == null) return true
            if (previous.isLoggedIn && !next.isLoggedIn) return false
            if (!previous.isLoggedIn && !next.isLoggedIn) return true
            if (!previous.isLoggedIn && next.isLoggedIn) {
                return lastAuthenticatedIdentity == null ||
                    next.accountKey == null ||
                    isSameAccountOrEnrichment(lastAuthenticatedIdentity, next)
            }
            val prevAccount = previous.accountKey
            val nextAccount = next.accountKey
            if (prevAccount == null || nextAccount == null) return true
            return isSameAccountOrEnrichment(previous, next)
        }

        private fun isSameAccountOrEnrichment(
            first: PluginLibraryCoordinator.PluginRecentAccountIdentity,
            second: PluginLibraryCoordinator.PluginRecentAccountIdentity,
        ): Boolean {
            val firstId = first.accountId?.trim()?.takeIf { it.isNotEmpty() }
            val secondId = second.accountId?.trim()?.takeIf { it.isNotEmpty() }
            if (firstId != null && secondId != null) {
                return firstId == secondId
            }
            val firstNick = first.nickname?.trim()?.takeIf { it.isNotEmpty() }
            val secondNick = second.nickname?.trim()?.takeIf { it.isNotEmpty() }
            if (firstNick != null && secondNick != null && firstNick == secondNick) {
                return true
            }
            val firstKey = first.accountKey?.trim()?.takeIf { it.isNotEmpty() }
            val secondKey = second.accountKey?.trim()?.takeIf { it.isNotEmpty() }
            return firstKey != null && secondKey != null && firstKey == secondKey
        }

        fun toPluginShelfItemOrNull(item: HomeShelfItem): PluginShelfItem? = when (item) {
            is HomeShelfItem.Album -> PluginShelfItem.AlbumItem(
                album = item.album,
                eyebrow = item.eyebrow.takeIf { it.isNotBlank() },
                isExplicit = item.explicitOverride,
            )
            is HomeShelfItem.Playlist -> PluginShelfItem.PlaylistItem(
                playlist = item.playlist,
                eyebrow = item.eyebrow.takeIf { it.isNotBlank() },
                subtitleOverride = item.subtitleOverride,
                isExplicit = item.explicitOverride,
            )
            is HomeShelfItem.Podcast -> PluginShelfItem.PodcastItem(
                podcast = item.podcast,
                eyebrow = item.eyebrow.takeIf { it.isNotBlank() },
                subtitleOverride = item.subtitleOverride,
                isExplicit = item.explicitOverride,
            )
            is HomeShelfItem.SongItem -> PluginShelfItem.SongItem(
                song = item.song,
                eyebrow = item.eyebrow.takeIf { it.isNotBlank() },
                subtitleOverride = item.subtitleOverride,
                isExplicit = item.explicitOverride,
            )
            is HomeShelfItem.ArtistItem -> PluginShelfItem.ArtistItem(
                artist = item.artist,
                eyebrow = item.eyebrow.takeIf { it.isNotBlank() },
                subtitleOverride = item.subtitleOverride,
            )
            is HomeShelfItem.GenreItem,
            is HomeShelfItem.ArtistRadioItem,
            -> null
        }
    }
}
