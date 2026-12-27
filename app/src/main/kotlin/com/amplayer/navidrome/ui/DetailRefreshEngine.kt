package com.amplayer.navidrome.ui

import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.ui.plugin.PluginErrorRemediation
import com.amplayer.navidrome.ui.plugin.resolvePluginErrorRemediation
import java.util.EnumMap
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Generic route-scoped detail refresh state machine shared by album, artist, and playlist routes.
 *
 * Enforces per-route serialization (bypassed on explicit forced retries), session/generation
 * commit fencing via [commitIfCurrent], optimistic star overlay reconciliation, persistent
 * lazy-TTL gating, and bounded in-memory freshness tracking.
 */
internal class DetailRefreshEngine(
    private val scope: CoroutineScope,
    private val sessionCoordinator: ServerSessionCoordinator,
    private val isOfflineMode: () -> Boolean,
    private val formatError: (Throwable) -> String,
    private val offlineErrorMessage: () -> String = { "Offline mode is active; online tracks cannot be loaded" },
    private val classifyErrorRemediation: (Throwable) -> PluginErrorRemediation? = ::resolvePluginErrorRemediation,
    private val cacheLimit: Int,
    private val clockMs: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    enum class DetailType { ALBUM, ARTIST, PLAYLIST, PODCAST }

    private data class DetailRefreshKey(val type: DetailType, val route: DetailRouteKey)
    private data class DetailRefreshJob(val epoch: Long, val job: Job)
    private class DetailRefreshLane {
        val mutex = Mutex()
        var latest: DetailRefreshJob? = null
        var latestGeneration: Long = 0L
        var users = 0
    }

    private data class FreshDetail(val epoch: Long, val loadedAtMs: Long)

    private val detailLoadGeneration = AtomicLong(0L)
    internal val commitLock = Any()
    private val lanes = mutableMapOf<DetailRefreshKey, DetailRefreshLane>()
    private val freshDetails = LinkedHashMap<DetailRefreshKey, FreshDetail>(16, 0.75f, true)
    private val registeredCaches = EnumMap<DetailType, RouteDetailStateCache<*, *>>(DetailType::class.java)

    fun <S, D> launch(
        type: DetailType,
        key: DetailRouteKey,
        force: Boolean,
        cache: RouteDetailStateCache<S, D>,
        readCached: suspend (ServerId, String) -> D?,
        refresh: suspend (ServerId, String) -> Result<D>,
        isFreshInLedger: suspend (ServerId, String) -> Boolean,
        isDetailComplete: (D) -> Boolean,
        hasDisplayableContent: (D) -> Boolean = { true },
        summary: (D) -> S,
        matchesRoute: (S) -> Boolean,
        starOverlay: DetailRouteStarOverlay? = null,
        extractStarred: ((D) -> Boolean)? = null,
        withStarred: ((D, Boolean) -> D)? = null,
        reconcileBeforeCommit: ((D) -> D)? = null,
        inMemoryFreshTtlMs: () -> Long = { 0L },
    ) {
        val epoch = sessionCoordinator.currentEpoch()
        val refreshKey = DetailRefreshKey(type, key)
        val job = synchronized(commitLock) {
            if (!sessionCoordinator.isSessionCurrent(epoch, key.serverId)) return
            registeredCaches[type] = cache
            val latest = lanes[refreshKey]?.latest
            if (latest?.epoch == epoch && !latest.job.isCompleted && !latest.job.isCancelled) {
                if (!force) return
                latest.job.cancel()
            }

            val lane = lanes.getOrPut(refreshKey) { DetailRefreshLane() }
            lane.users++
            val generation = detailLoadGeneration.incrementAndGet()
            lane.latestGeneration = generation
            val initialCached = cache.snapshot(key, summary).detail
            val initialHasContent = initialCached != null && hasDisplayableContent(initialCached)
            // Mark loading synchronously BEFORE any Room read when content is missing or on
            // explicit retry so the UI never flashes or stalls on empty track list while Room is busy.
            val preMarkedLoading = !initialHasContent || force
            if (preMarkedLoading) {
                cache.markLoading(key, generation)
            }
            val next = scope.launch(start = CoroutineStart.LAZY) {
                fun commitIfCurrent(
                    extraGuard: Boolean = true,
                    block: () -> Unit,
                ) {
                    synchronized(commitLock) {
                        if (lane.latestGeneration == generation &&
                            sessionCoordinator.isSessionCurrent(epoch, key.serverId) &&
                            extraGuard
                        ) {
                            block()
                        }
                    }
                }

                suspend fun executeRefreshBody() {
                    if (!sessionCoordinator.isSessionCurrent(epoch, key.serverId)) return
                    val starRefreshHandle = starOverlay?.beginRefresh(key)
                    var markedLoading = preMarkedLoading
                    try {
                        var cachedDetail = cache.snapshot(key, summary).detail
                        // On explicit forced retry, skip Room read completely so a busy
                        // SQLite executor can never delay or block the interactive network fetch.
                        if (!force && cachedDetail == null) {
                            val observed = runSuspendCatching {
                                readCached(key.serverId, key.entityId)
                            }.getOrNull()
                            currentCoroutineContext().ensureActive()
                            if (observed != null) {
                                commitIfCurrent(extraGuard = matchesRoute(summary(observed))) {
                                    val reconciled = reconcileDetailStar(
                                        key = key,
                                        detail = observed,
                                        starOverlay = starOverlay,
                                        refreshHandle = starRefreshHandle,
                                        extractStarred = extractStarred,
                                        withStarred = withStarred,
                                        isAuthoritativeServerRefresh = false,
                                    )
                                    cache.putDetailWithFreshness(key, reconciled, summary, recordFresh = false)
                                    cachedDetail = reconciled
                                }
                            }
                        }

                        val currentCached = cachedDetail
                        val hasContent = currentCached != null && hasDisplayableContent(currentCached)
                        if (!key.serverId.isLocalFolderId && isOfflineMode()) {
                            if (!hasContent) {
                                commitIfCurrent {
                                    cache.markError(key, offlineErrorMessage())
                                }
                            }
                            return
                        }

                        // In-memory SWR freshness gate (for plugin details & podcasts) and persistent
                        // lazy-TTL gate (for Room-backed Subsonic details): serve directly with 0 network calls.
                        val hasCompleteCache = currentCached != null && isDetailComplete(currentCached)
                        if (!force && hasCompleteCache) {
                            val ttlMs = inMemoryFreshTtlMs()
                            val nowMs = clockMs()
                            val freshInMemory = if (ttlMs > 0L) {
                                synchronized(commitLock) {
                                    isFreshInMemoryLocked(refreshKey, epoch, ttlMs, nowMs) ||
                                        cache.isDetailFresh(key, freshTtlMs = ttlMs, nowMs = nowMs)
                                }
                            } else {
                                false
                            }
                            if (freshInMemory) {
                                commitIfCurrent {
                                    cache.clearError(key)
                                }
                                return
                            }
                            val freshInLedger = runSuspendCatching {
                                isFreshInLedger(key.serverId, key.entityId)
                            }.getOrDefault(false)
                            currentCoroutineContext().ensureActive()
                            if (freshInLedger) {
                                commitIfCurrent {
                                    cache.clearError(key)
                                    val verifiedNowMs = clockMs()
                                    cache.markDetailFresh(key, nowMs = verifiedNowMs)
                                    recordFreshDetailLocked(refreshKey, epoch, verifiedNowMs)
                                }
                                return
                            }
                        }

                        // Stale-While-Revalidate: if Room already had displayable content on a non-forced
                        // refresh, clear the provisional loading indicator while revalidating silently;
                        // otherwise ensure loading is marked before the network call.
                        if (!hasContent || force) {
                            if (!markedLoading) {
                                cache.markLoading(key, generation)
                                markedLoading = true
                            }
                        } else if (markedLoading) {
                            cache.clearLoading(key, generation)
                            markedLoading = false
                        }
                        val refreshResult = refresh(key.serverId, key.entityId)
                        currentCoroutineContext().ensureActive()
                        val detail = refreshResult.getOrElse { error ->
                            commitIfCurrent(extraGuard = !hasContent) {
                                cache.markError(
                                    key = key,
                                    message = formatError(error),
                                    remediation = classifyErrorRemediation(error),
                                )
                            }
                            return
                        }
                        commitIfCurrent(extraGuard = matchesRoute(summary(detail))) {
                            val reconciled = reconcileDetailStar(
                                key = key,
                                detail = detail,
                                starOverlay = starOverlay,
                                refreshHandle = starRefreshHandle,
                                extractStarred = extractStarred,
                                withStarred = withStarred,
                                isAuthoritativeServerRefresh = true,
                            )
                            val committed = reconcileBeforeCommit?.invoke(reconciled) ?: reconciled
                            // Guard against silent empty-payload overwrite when upstream soft-rate-limits
                            // while valid cached content is already present.
                            if (!force && hasContent && !hasDisplayableContent(committed) && !isDetailComplete(committed)) {
                                return@commitIfCurrent
                            }
                            val committedNowMs = clockMs()
                            cache.clearError(key)
                            cache.putDetailWithFreshness(key, committed, summary, recordFresh = true, cachedAtElapsedMs = committedNowMs)
                            recordFreshDetailLocked(refreshKey, epoch, committedNowMs)
                        }
                    } finally {
                        if (starOverlay != null && starRefreshHandle != null) {
                            starOverlay.endRefresh(key, starRefreshHandle)
                        }
                        if (markedLoading) {
                            cache.clearLoading(key, generation)
                        }
                    }
                }

                // Forced retry ("重新拉取") bypasses lane.mutex so it can never be stalled behind a
                // cancelled previous attempt still blocked inside a non-interruptible SQLite query;
                // commit ordering is fenced by lane.latestGeneration under commitLock.
                if (force) {
                    executeRefreshBody()
                } else {
                    lane.mutex.withLock {
                        executeRefreshBody()
                    }
                }
            }
            lane.latest = DetailRefreshJob(epoch, next)
            next.invokeOnCompletion {
                if (preMarkedLoading) {
                    cache.clearLoading(key, generation)
                }
                synchronized(commitLock) {
                    if (lane.latest?.job === next) lane.latest = null
                    if (--lane.users == 0) lanes.remove(refreshKey)
                }
            }
            next
        }
        job.start()
    }

    suspend fun awaitPending() {
        while (true) {
            val activeJobs = synchronized(commitLock) {
                lanes.values.mapNotNull { it.latest?.job }.filterNot { it.isCompleted }
            }
            if (activeJobs.isEmpty()) return
            activeJobs.forEach { it.join() }
        }
    }

    fun invalidate(type: DetailType, key: DetailRouteKey) {
        synchronized(commitLock) {
            freshDetails.remove(DetailRefreshKey(type, key))
            registeredCaches[type]?.invalidateFreshness(key)
        }
    }

    fun invalidateByServer(serverId: ServerId) {
        synchronized(commitLock) {
            val freshIter = freshDetails.keys.iterator()
            while (freshIter.hasNext()) {
                if (freshIter.next().route.serverId == serverId) freshIter.remove()
            }
            for ((refreshKey, lane) in lanes) {
                if (refreshKey.route.serverId == serverId) {
                    lane.latest?.job?.cancel()
                }
            }
        }
    }

    fun cancelAll() {
        synchronized(commitLock) {
            freshDetails.clear()
            lanes.values.mapNotNull { it.latest?.job }.forEach { it.cancel() }
        }
    }

    private fun isFreshInMemoryLocked(
        refreshKey: DetailRefreshKey,
        epoch: Long,
        ttlMs: Long,
        nowMs: Long = clockMs(),
    ): Boolean {
        if (ttlMs <= 0L) return false
        val entry = freshDetails[refreshKey] ?: return false
        if (entry.epoch != epoch) return false
        val ageMs = nowMs - entry.loadedAtMs
        return if (ageMs in 0L until ttlMs) {
            true
        } else {
            freshDetails.remove(refreshKey)
            false
        }
    }

    private fun recordFreshDetailLocked(
        refreshKey: DetailRefreshKey,
        epoch: Long,
        nowMs: Long = clockMs(),
    ) {
        freshDetails[refreshKey] = FreshDetail(epoch, nowMs)
        if (freshDetails.size > cacheLimit * DetailType.entries.size) {
            freshDetails.remove(freshDetails.keys.first())
        }
    }

    private fun <D> reconcileDetailStar(
        key: DetailRouteKey,
        detail: D,
        starOverlay: DetailRouteStarOverlay?,
        refreshHandle: DetailRouteStarOverlay.RefreshHandle?,
        extractStarred: ((D) -> Boolean)?,
        withStarred: ((D, Boolean) -> D)?,
        isAuthoritativeServerRefresh: Boolean,
    ): D {
        if (starOverlay == null || refreshHandle == null || extractStarred == null || withStarred == null) {
            return detail
        }
        val incomingStarred = extractStarred(detail)
        val effectiveStarred = starOverlay.resolveForRefresh(
            key = key,
            incomingStarred = incomingStarred,
            handle = refreshHandle,
            isAuthoritativeServerRefresh = isAuthoritativeServerRefresh,
        )
        return if (effectiveStarred == incomingStarred) detail else withStarred(detail, effectiveStarred)
    }
}
