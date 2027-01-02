package com.amplayer.navidrome.core.pluginruntime.manager

import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Artist
import com.amplayer.navidrome.core.model.Podcast
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.pluginruntime.cache.PluginSnapshotCacheStore
import com.amplayer.navidrome.core.pluginruntime.http.PluginReadOnlyHttpCacheManager
import com.amplayer.navidrome.core.source.EpisodeResumeProgress
import com.amplayer.navidrome.core.source.PluginAuthState
import com.amplayer.navidrome.core.source.PluginCatalogPage
import com.amplayer.navidrome.core.source.PluginDailyRecommendSongs
import com.amplayer.navidrome.core.source.PluginHomeShelfFeed
import com.amplayer.navidrome.core.source.PluginShelfItem
import com.amplayer.navidrome.core.source.PluginSnapshotEntry
import com.amplayer.navidrome.core.source.PluginSnapshotStorageController
import com.amplayer.navidrome.core.source.PluginUninstallCleanupListener
import com.amplayer.navidrome.core.source.PluginUserPlaylistsPage
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArraySet
import kotlinx.collections.immutable.ImmutableList
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal data class ResolvedPluginScope(
    val pluginId: String,
    val scopeKey: String,
    val loggedIn: Boolean = false,
    val accountId: String? = null,
    val nickname: String? = null,
) {
    val nicknameFallbackScopeKey: String?
        get() {
            if (!loggedIn || accountId.isNullOrBlank()) return null
            val nick = nickname?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            val nickScope = PluginSnapshotCacheStore.accountScopeKey(loggedIn = true, accountId = nick)
            return nickScope.takeIf { it != scopeKey }
        }

    companion object {
        fun fromAuthState(pluginId: String, authState: PluginAuthState): ResolvedPluginScope = ResolvedPluginScope(
            pluginId = pluginId,
            scopeKey = PluginSnapshotCacheStore.accountScopeKey(authState),
            loggedIn = authState.loggedIn,
            accountId = authState.account?.id?.trim()?.takeIf { it.isNotEmpty() },
            nickname = authState.account?.nickname?.trim()?.takeIf { it.isNotEmpty() },
        )
    }
}

/**
 * Delegates [PluginSnapshotStorageController] operations to [PluginSnapshotCacheStore] scoped by
 * `(pluginScopeKey, accountScopeKey)` and manages [PluginUninstallCleanupListener] registrations.
 */
internal class PluginSnapshotControllerDelegate(
    private val snapshotCacheStore: PluginSnapshotCacheStore?,
    private val httpCacheManager: PluginReadOnlyHttpCacheManager? = null,
) : PluginSnapshotStorageController {

    private data class ConcreteAccountRecord(
        val scopeKey: String,
        val accountId: String?,
        val nickname: String?,
    )

    private data class RecentAdoptionPlan(
        val adoptProvisional: Boolean,
        val nicknameUpgradeFromScope: String?,
    )

    internal val uninstallCleanupListeners = CopyOnWriteArraySet<PluginUninstallCleanupListener>()
    private val recentLocksByPlugin = ConcurrentHashMap<String, Mutex>()
    private val lastConcreteAccountByPlugin = ConcurrentHashMap<String, ConcreteAccountRecord>()
    private val provisionalAdoptionDisabledByPlugin: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val explicitLogoutPendingByPlugin: MutableSet<String> = ConcurrentHashMap.newKeySet()

    @Volatile
    internal var scopeResolver: (ServerId) -> Pair<String, String>? = { null }

    @Volatile
    internal var richScopeResolver: ((ServerId) -> ResolvedPluginScope?)? = null

    private fun resolveScope(serverId: ServerId): Pair<String, String>? =
        richScopeResolver?.invoke(serverId)?.let { it.pluginId to it.scopeKey } ?: scopeResolver(serverId)

    private fun resolveRichScope(serverId: ServerId): ResolvedPluginScope? {
        richScopeResolver?.invoke(serverId)?.let { return it }
        val (pluginId, scopeKey) = scopeResolver(serverId) ?: return null
        val loggedIn = !PluginSnapshotCacheStore.isAnonymousOrGuestScope(scopeKey)
        val syntheticAccountId = scopeKey.takeUnless { PluginSnapshotCacheStore.isProvisionalRecentScope(it) }
        return ResolvedPluginScope(
            pluginId = pluginId,
            scopeKey = scopeKey,
            loggedIn = loggedIn,
            accountId = syntheticAccountId,
            nickname = null,
        )
    }

    private fun recentMutexFor(pluginId: String): Mutex =
        recentLocksByPlugin.computeIfAbsent(pluginId) { Mutex() }

    /**
     * Marks an explicit user-initiated logout so subsequent guest plays or another account login
     * cannot adopt pre-logout or post-logout provisional records. Transient `getAuthStatus() ->
     * loggedIn=false` drops do NOT call this method.
     */
    internal fun markExplicitLogout(pluginId: String) {
        provisionalAdoptionDisabledByPlugin.add(pluginId)
        explicitLogoutPendingByPlugin.add(pluginId)
    }

    /**
     * Resets per-plugin adoption tracking when a plugin/instance and all its persistent user data
     * are uninstalled or deleted.
     */
    internal fun onPluginDataDeleted(pluginId: String) {
        lastConcreteAccountByPlugin.remove(pluginId)
        provisionalAdoptionDisabledByPlugin.remove(pluginId)
        explicitLogoutPendingByPlugin.remove(pluginId)
    }

    internal fun clearPluginVolatileCaches(pluginId: String) {
        snapshotCacheStore?.clearPluginVolatileCaches(pluginId)
        httpCacheManager?.clearPlugin(pluginId)
    }

    internal fun clearScopeVolatileCaches(pluginId: String, previousScope: String, nextScope: String) {
        snapshotCacheStore?.clearScopeVolatileCaches(pluginId, previousScope)
        httpCacheManager?.clearScope(pluginId, previousScope)
        if (nextScope != previousScope) {
            snapshotCacheStore?.clearScopeVolatileCaches(pluginId, nextScope)
            httpCacheManager?.clearScope(pluginId, nextScope)
        }
    }

    internal fun deletePluginCachesAndUserState(pluginId: String) {
        onPluginDataDeleted(pluginId)
        snapshotCacheStore?.deletePluginData(pluginId)
        httpCacheManager?.clearPlugin(pluginId)
    }

    internal suspend fun notifyUninstallListeners(scopeKey: String, serverId: ServerId) {
        for (listener in uninstallCleanupListeners) {
            runSuspendCatching { listener.onPluginUninstalled(scopeKey, serverId) }
        }
    }

    internal suspend fun maybeMigrateSameAccountNicknameScope(
        pluginId: String,
        previousAuthState: PluginAuthState,
        nextAuthState: PluginAuthState,
    ) {
        if (!previousAuthState.loggedIn || !nextAuthState.loggedIn) return
        if (!previousAuthState.account?.id.isNullOrBlank()) return
        val prevNick = previousAuthState.account?.nickname?.trim()?.takeIf { it.isNotEmpty() } ?: return
        val nextId = nextAuthState.account?.id?.trim()?.takeIf { it.isNotEmpty() } ?: return
        val nextNick = nextAuthState.account?.nickname?.trim()?.takeIf { it.isNotEmpty() } ?: return
        if (prevNick != nextNick) return
        val fromScope = PluginSnapshotCacheStore.accountScopeKey(loggedIn = true, accountId = prevNick)
        val toScope = PluginSnapshotCacheStore.accountScopeKey(loggedIn = true, accountId = nextId)
        migrateSameAccountNicknameScope(pluginId, fromScope, toScope, nextId, nextNick)
    }

    internal suspend fun migrateSameAccountNicknameScope(
        pluginId: String,
        fromScopeKey: String,
        toScopeKey: String,
        newAccountId: String,
        nickname: String,
    ) {
        val store = snapshotCacheStore ?: return
        if (fromScopeKey == toScopeKey) return
        recentMutexFor(pluginId).withLock {
            val previous = lastConcreteAccountByPlugin[pluginId]
            if (previous != null && previous.accountId != null && previous.accountId != newAccountId) {
                return@withLock
            }
            if (explicitLogoutPendingByPlugin.contains(pluginId)) return@withLock
            store.migrateScopePersistentState(pluginId, fromScopeKey, toScopeKey)
            lastConcreteAccountByPlugin[pluginId] = ConcreteAccountRecord(
                scopeKey = toScopeKey,
                accountId = newAccountId,
                nickname = nickname,
            )
        }
    }

    private fun isSameAccountEnrichment(
        previous: ConcreteAccountRecord,
        current: ResolvedPluginScope,
    ): Boolean {
        if (!previous.accountId.isNullOrBlank()) return false
        val prevNick = previous.nickname?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        val nextNick = current.nickname?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        val nextId = current.accountId?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        return prevNick == nextNick && nextId.isNotEmpty()
    }

    /**
     * Decides whether [resolved] may adopt cold-start provisional `RECENT_COLLECTIONS` buckets
     * and/or migrate a same-account `nickname`-only bucket into a newly resolved `account.id`
     * bucket. Must be invoked under [recentMutexFor].
     */
    private fun resolveAdoptionPlanLocked(resolved: ResolvedPluginScope): RecentAdoptionPlan {
        val pluginId = resolved.pluginId
        val currentScope = resolved.scopeKey
        if (PluginSnapshotCacheStore.isAnonymousOrGuestScope(currentScope)) {
            return RecentAdoptionPlan(adoptProvisional = false, nicknameUpgradeFromScope = null)
        }
        if (currentScope == PluginSnapshotCacheStore.AUTHENTICATED_FALLBACK_SCOPE_KEY) {
            val allowed = !provisionalAdoptionDisabledByPlugin.contains(pluginId) &&
                !lastConcreteAccountByPlugin.containsKey(pluginId)
            return RecentAdoptionPlan(adoptProvisional = allowed, nicknameUpgradeFromScope = null)
        }

        val currentRecord = ConcreteAccountRecord(
            scopeKey = currentScope,
            accountId = resolved.accountId?.trim()?.takeIf { it.isNotEmpty() },
            nickname = resolved.nickname?.trim()?.takeIf { it.isNotEmpty() },
        )
        if (explicitLogoutPendingByPlugin.remove(pluginId)) {
            lastConcreteAccountByPlugin[pluginId] = currentRecord
            return RecentAdoptionPlan(adoptProvisional = false, nicknameUpgradeFromScope = null)
        }

        val previous = lastConcreteAccountByPlugin[pluginId]
        val disabled = provisionalAdoptionDisabledByPlugin.contains(pluginId)
        if (previous == null || previous.scopeKey == currentScope) {
            lastConcreteAccountByPlugin[pluginId] = currentRecord
            return RecentAdoptionPlan(
                adoptProvisional = !disabled,
                nicknameUpgradeFromScope = if (!disabled) resolved.nicknameFallbackScopeKey else null,
            )
        }
        if (isSameAccountEnrichment(previous, resolved)) {
            lastConcreteAccountByPlugin[pluginId] = currentRecord
            return RecentAdoptionPlan(
                adoptProvisional = !disabled,
                nicknameUpgradeFromScope = previous.scopeKey,
            )
        }
        provisionalAdoptionDisabledByPlugin.add(pluginId)
        lastConcreteAccountByPlugin[pluginId] = currentRecord
        return RecentAdoptionPlan(adoptProvisional = false, nicknameUpgradeFromScope = null)
    }

    override suspend fun getSnapshotCacheUsageByServer(): Map<ServerId, Long> =
        snapshotCacheStore?.getSnapshotCacheUsageByServer().orEmpty()

    override suspend fun clearSnapshotCache(serverId: ServerId?): Long {
        val snapshotFreed = snapshotCacheStore?.clearSnapshotCache(serverId) ?: 0L
        val httpFreed = if (serverId == null) {
            httpCacheManager?.clearAll() ?: 0L
        } else {
            serverId.pluginIdOrNull?.let { httpCacheManager?.clearPlugin(it) } ?: 0L
        }
        return snapshotFreed + httpFreed
    }

    override fun registerPluginUninstallCleanupListener(listener: PluginUninstallCleanupListener) {
        uninstallCleanupListeners.add(listener)
    }

    override fun unregisterPluginUninstallCleanupListener(listener: PluginUninstallCleanupListener) {
        uninstallCleanupListeners.remove(listener)
    }

    override suspend fun loadHomeFeedSnapshot(serverId: ServerId): PluginSnapshotEntry<PluginHomeShelfFeed>? =
        resolveScope(serverId)?.let { (id, s) -> snapshotCacheStore?.loadHomeFeed(id, s)?.toSnapshotEntry() }

    override suspend fun saveHomeFeedSnapshot(serverId: ServerId, feed: PluginHomeShelfFeed) {
        resolveScope(serverId)?.let { (id, s) -> snapshotCacheStore?.saveHomeFeed(id, s, feed) }
    }

    override suspend fun loadDailyRecommendSongsSnapshot(serverId: ServerId): PluginSnapshotEntry<PluginDailyRecommendSongs>? =
        resolveScope(serverId)?.let { (id, s) -> snapshotCacheStore?.loadDailyRecommendSongs(id, s)?.toSnapshotEntry() }

    override suspend fun saveDailyRecommendSongsSnapshot(serverId: ServerId, daily: PluginDailyRecommendSongs) {
        resolveScope(serverId)?.let { (id, s) -> snapshotCacheStore?.saveDailyRecommendSongs(id, s, daily) }
    }

    override suspend fun loadUserPlaylistsSnapshot(serverId: ServerId): PluginSnapshotEntry<PluginUserPlaylistsPage>? =
        resolveScope(serverId)?.let { (id, s) -> snapshotCacheStore?.loadUserPlaylists(id, s)?.toSnapshotEntry() }

    override suspend fun saveUserPlaylistsSnapshot(serverId: ServerId, page: PluginUserPlaylistsPage) {
        resolveScope(serverId)?.let { (id, s) -> snapshotCacheStore?.saveUserPlaylists(id, s, page) }
    }

    override suspend fun loadUserSavedAlbumsSnapshot(serverId: ServerId): PluginSnapshotEntry<PluginCatalogPage<Album>>? =
        resolveScope(serverId)?.let { (id, s) -> snapshotCacheStore?.loadSavedAlbums(id, s)?.toSnapshotEntry() }

    override suspend fun saveUserSavedAlbumsSnapshot(serverId: ServerId, page: PluginCatalogPage<Album>) {
        resolveScope(serverId)?.let { (id, s) -> snapshotCacheStore?.saveSavedAlbums(id, s, page) }
    }

    override suspend fun loadUserFollowedArtistsSnapshot(serverId: ServerId): PluginSnapshotEntry<PluginCatalogPage<Artist>>? =
        resolveScope(serverId)?.let { (id, s) -> snapshotCacheStore?.loadFollowedArtists(id, s)?.toSnapshotEntry() }

    override suspend fun saveUserFollowedArtistsSnapshot(serverId: ServerId, page: PluginCatalogPage<Artist>) {
        resolveScope(serverId)?.let { (id, s) -> snapshotCacheStore?.saveFollowedArtists(id, s, page) }
    }

    override suspend fun loadUserLikedSongsSnapshot(serverId: ServerId): PluginSnapshotEntry<PluginCatalogPage<Song>>? =
        resolveScope(serverId)?.let { (id, s) -> snapshotCacheStore?.loadLikedSongs(id, s)?.toSnapshotEntry() }

    override suspend fun saveUserLikedSongsSnapshot(serverId: ServerId, page: PluginCatalogPage<Song>) {
        resolveScope(serverId)?.let { (id, s) -> snapshotCacheStore?.saveLikedSongs(id, s, page) }
    }

    override suspend fun loadUserSubscribedPodcastsSnapshot(serverId: ServerId): PluginSnapshotEntry<PluginCatalogPage<Podcast>>? =
        resolveScope(serverId)?.let { (id, s) -> snapshotCacheStore?.loadSubscribedPodcasts(id, s)?.toSnapshotEntry() }

    override suspend fun saveUserSubscribedPodcastsSnapshot(serverId: ServerId, page: PluginCatalogPage<Podcast>) {
        resolveScope(serverId)?.let { (id, s) -> snapshotCacheStore?.saveSubscribedPodcasts(id, s, page) }
    }

    override suspend fun loadRecentlyPlayedItems(serverId: ServerId): PluginSnapshotEntry<ImmutableList<PluginShelfItem>>? {
        val store = snapshotCacheStore ?: return null
        val resolved = resolveRichScope(serverId) ?: return null
        return recentMutexFor(resolved.pluginId).withLock {
            val plan = resolveAdoptionPlanLocked(resolved)
            plan.nicknameUpgradeFromScope?.let { fromScope ->
                store.migrateScopePersistentState(resolved.pluginId, fromScope, resolved.scopeKey)
            }
            val snapshot = if (plan.adoptProvisional) {
                store.adoptProvisionalRecentCollections(resolved.pluginId, resolved.scopeKey)
            } else {
                store.loadRecentCollectionsSnapshot(resolved.pluginId, resolved.scopeKey)
            }
            snapshot?.toSnapshotEntry()
        }
    }

    override suspend fun recordRecentlyPlayedItem(serverId: ServerId, item: PluginShelfItem) {
        val store = snapshotCacheStore ?: return
        val resolved = resolveRichScope(serverId) ?: return
        recentMutexFor(resolved.pluginId).withLock {
            val plan = resolveAdoptionPlanLocked(resolved)
            plan.nicknameUpgradeFromScope?.let { fromScope ->
                store.migrateScopePersistentState(resolved.pluginId, fromScope, resolved.scopeKey)
            }
            if (plan.adoptProvisional) {
                store.adoptProvisionalRecentCollections(resolved.pluginId, resolved.scopeKey)
            }
            store.recordRecentCollection(resolved.pluginId, resolved.scopeKey, item)
        }
    }

    override suspend fun saveRecentlyPlayedItems(serverId: ServerId, items: List<PluginShelfItem>) {
        val store = snapshotCacheStore ?: return
        val resolved = resolveRichScope(serverId) ?: return
        recentMutexFor(resolved.pluginId).withLock {
            val plan = resolveAdoptionPlanLocked(resolved)
            plan.nicknameUpgradeFromScope?.let { fromScope ->
                store.migrateScopePersistentState(resolved.pluginId, fromScope, resolved.scopeKey)
            }
            if (plan.adoptProvisional) {
                store.adoptProvisionalRecentCollections(resolved.pluginId, resolved.scopeKey)
            }
            store.saveRecentCollections(resolved.pluginId, resolved.scopeKey, items)
        }
    }

    override suspend fun loadEpisodeResumeMap(serverId: ServerId): Map<String, EpisodeResumeProgress> {
        val store = snapshotCacheStore ?: return emptyMap()
        val resolved = resolveRichScope(serverId) ?: return emptyMap()
        return recentMutexFor(resolved.pluginId).withLock {
            val plan = resolveAdoptionPlanLocked(resolved)
            plan.nicknameUpgradeFromScope?.let { fromScope ->
                store.migrateScopePersistentState(resolved.pluginId, fromScope, resolved.scopeKey)
            }
            store.loadEpisodeResumeMap(resolved.pluginId, resolved.scopeKey)
        }
    }

    override suspend fun saveEpisodeResumeProgress(serverId: ServerId, progress: EpisodeResumeProgress) {
        val store = snapshotCacheStore ?: return
        val resolved = resolveRichScope(serverId) ?: return
        recentMutexFor(resolved.pluginId).withLock {
            val plan = resolveAdoptionPlanLocked(resolved)
            plan.nicknameUpgradeFromScope?.let { fromScope ->
                store.migrateScopePersistentState(resolved.pluginId, fromScope, resolved.scopeKey)
            }
            store.saveEpisodeResumeProgress(resolved.pluginId, resolved.scopeKey, progress)
        }
    }
}
