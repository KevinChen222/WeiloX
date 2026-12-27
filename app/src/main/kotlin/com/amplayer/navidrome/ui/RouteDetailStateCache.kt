package com.amplayer.navidrome.ui

import androidx.compose.runtime.Immutable
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.ui.plugin.PluginErrorRemediation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update

@Immutable
internal data class DetailRouteKey(
    val serverId: ServerId,
    val entityId: String,
)

@Immutable
data class RouteScopedDetailState<Summary, Detail>(
    val summary: Summary? = null,
    val detail: Detail? = null,
    val isLoading: Boolean = false,
    val errorMessage: String? = null,
    val errorRemediation: PluginErrorRemediation? = null,
)

internal enum class RouteDetailFreshness {
    MISS,
    FRESH,
    STALE_REVALIDATE,
    EXPIRED,
}

private data class RouteDetailErrorEntry(
    val message: String,
    val remediation: PluginErrorRemediation? = null,
)

private data class CachedDetailEntry<Detail>(
    val detail: Detail,
    val cachedAtElapsedMs: Long,
)

/**
 * Bounded route-scoped detail state cache isolating concurrent transition layers (e.g., outgoing
 * Album A vs incoming Album B inside `IosParallaxNavHost`) by [DetailRouteKey], with per-entry
 * elapsed timestamps for SWR freshness evaluation and targeted server/key/prefix invalidation.
 */
internal class RouteDetailStateCache<Summary, Detail>(
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
    private val clockMs: () -> Long = DEFAULT_ELAPSED_CLOCK_MS,
) {
    private val summaries = MutableStateFlow<Map<DetailRouteKey, Summary>>(emptyMap())
    private val details = MutableStateFlow<Map<DetailRouteKey, CachedDetailEntry<Detail>>>(emptyMap())
    private val loadingGenerations = MutableStateFlow<Map<DetailRouteKey, Long>>(emptyMap())
    private val errors = MutableStateFlow<Map<DetailRouteKey, RouteDetailErrorEntry>>(emptyMap())

    private val flowLock = Any()
    private val observedFlows =
        LinkedHashMap<DetailRouteKey, StateFlow<RouteScopedDetailState<Summary, Detail>>>(
            maxEntries + 2,
            0.75f,
            true,
        )

    fun seedSummary(
        key: DetailRouteKey,
        summary: Summary,
        overwrite: Boolean = true,
    ) {
        summaries.update { current ->
            if (!overwrite && current.containsKey(key)) {
                current
            } else {
                putBounded(current, key, summary, maxEntries)
            }
        }
    }

    fun seedOrMergeSummary(
        key: DetailRouteKey,
        summary: Summary,
        merge: (existing: Summary, incoming: Summary) -> Summary,
    ) {
        summaries.update { current ->
            val existing = current[key]
            val next = if (existing == null) summary else merge(existing, summary)
            if (next == existing) {
                current
            } else {
                putBounded(current, key, next, maxEntries)
            }
        }
    }

    fun putDetail(
        key: DetailRouteKey,
        detail: Detail,
        extractSummary: (Detail) -> Summary,
    ) {
        putDetailWithFreshness(
            key = key,
            detail = detail,
            extractSummary = extractSummary,
            recordFresh = true,
            cachedAtElapsedMs = clockMs(),
        )
    }

    fun putDetailWithFreshness(
        key: DetailRouteKey,
        detail: Detail,
        extractSummary: (Detail) -> Summary,
        recordFresh: Boolean = true,
        cachedAtElapsedMs: Long = if (recordFresh) clockMs() else STALE_TIMESTAMP_MS,
    ) {
        val entry = CachedDetailEntry(
            detail = detail,
            cachedAtElapsedMs = if (recordFresh) cachedAtElapsedMs else STALE_TIMESTAMP_MS,
        )
        details.update { current -> putBounded(current, key, entry, maxEntries) }
        summaries.update { current -> putBounded(current, key, extractSummary(detail), maxEntries) }
    }

    fun updateSummaryIfPresent(
        key: DetailRouteKey,
        transform: (Summary) -> Summary,
    ) {
        summaries.update { current ->
            val existing = current[key] ?: return@update current
            putBounded(current, key, transform(existing), maxEntries)
        }
    }

    fun updateDetailIfPresent(
        key: DetailRouteKey,
        transform: (Detail) -> Detail,
    ) {
        details.update { current ->
            val existing = current[key] ?: return@update current
            val updated = transform(existing.detail)
            putBounded(current, key, existing.copy(detail = updated), maxEntries)
        }
    }

    fun markDetailFresh(
        key: DetailRouteKey,
        nowMs: Long = clockMs(),
    ) {
        details.update { current ->
            val existing = current[key] ?: return@update current
            putBounded(current, key, existing.copy(cachedAtElapsedMs = nowMs), maxEntries)
        }
    }

    fun cachedAtElapsedMs(key: DetailRouteKey): Long? =
        details.value[key]?.cachedAtElapsedMs?.takeIf { it >= 0L }

    fun evaluateFreshness(
        key: DetailRouteKey,
        freshTtlMs: Long = FRESH_TTL_MS,
        staleRevalidateTtlMs: Long = STALE_REVALIDATE_TTL_MS,
        nowMs: Long = clockMs(),
    ): RouteDetailFreshness {
        val entry = details.value[key] ?: return RouteDetailFreshness.MISS
        val cachedAt = entry.cachedAtElapsedMs
        if (cachedAt < 0L) return RouteDetailFreshness.STALE_REVALIDATE
        val ageMs = nowMs - cachedAt
        if (ageMs < 0L) return RouteDetailFreshness.STALE_REVALIDATE
        if (freshTtlMs > 0L && ageMs < freshTtlMs) return RouteDetailFreshness.FRESH
        val effectiveStaleWindow = maxOf(freshTtlMs, staleRevalidateTtlMs)
        if (effectiveStaleWindow > 0L && ageMs < effectiveStaleWindow) {
            return RouteDetailFreshness.STALE_REVALIDATE
        }
        return RouteDetailFreshness.EXPIRED
    }

    fun isDetailFresh(
        key: DetailRouteKey,
        freshTtlMs: Long = FRESH_TTL_MS,
        nowMs: Long = clockMs(),
    ): Boolean = evaluateFreshness(
        key = key,
        freshTtlMs = freshTtlMs,
        staleRevalidateTtlMs = maxOf(freshTtlMs, STALE_REVALIDATE_TTL_MS),
        nowMs = nowMs,
    ) == RouteDetailFreshness.FRESH

    fun isDetailStaleUsable(
        key: DetailRouteKey,
        freshTtlMs: Long = FRESH_TTL_MS,
        staleRevalidateTtlMs: Long = STALE_REVALIDATE_TTL_MS,
        nowMs: Long = clockMs(),
    ): Boolean = evaluateFreshness(
        key = key,
        freshTtlMs = freshTtlMs,
        staleRevalidateTtlMs = staleRevalidateTtlMs,
        nowMs = nowMs,
    ) == RouteDetailFreshness.STALE_REVALIDATE

    /**
     * Marks [key] as stale while preserving its cached detail in memory so the UI renders cached
     * content immediately without flashing a skeleton while background revalidation runs.
     */
    fun invalidateFreshness(key: DetailRouteKey) {
        details.update { current ->
            val existing = current[key] ?: return@update current
            if (existing.cachedAtElapsedMs == STALE_TIMESTAMP_MS) {
                current
            } else {
                putBounded(current, key, existing.copy(cachedAtElapsedMs = STALE_TIMESTAMP_MS), maxEntries)
            }
        }
    }

    fun invalidateKey(key: DetailRouteKey) {
        synchronized(flowLock) {
            observedFlows.remove(key)
        }
        summaries.update { current -> if (key in current) current - key else current }
        details.update { current -> if (key in current) current - key else current }
        loadingGenerations.update { current -> if (key in current) current - key else current }
        errors.update { current -> if (key in current) current - key else current }
    }

    fun invalidatePrefix(prefix: String, serverId: ServerId? = null) {
        if (prefix.isEmpty()) {
            if (serverId != null) invalidateByServer(serverId)
            return
        }
        evictMatching { key ->
            (serverId == null || key.serverId == serverId) &&
                (key.entityId.startsWith(prefix) || "${key.serverId.value}:${key.entityId}".startsWith(prefix))
        }
    }

    fun invalidateByServer(serverId: ServerId) {
        evictMatching { key -> key.serverId == serverId }
    }

    fun markLoading(key: DetailRouteKey, generation: Long) {
        errors.update { current -> if (key in current) current - key else current }
        loadingGenerations.update { current -> current + (key to generation) }
    }

    fun clearLoading(key: DetailRouteKey, generation: Long) {
        loadingGenerations.update { current ->
            if (current[key] == generation) current - key else current
        }
    }

    fun markError(
        key: DetailRouteKey,
        message: String,
        remediation: PluginErrorRemediation? = null,
    ) {
        errors.update { current ->
            putBounded(current, key, RouteDetailErrorEntry(message, remediation), maxEntries)
        }
    }

    fun clearError(key: DetailRouteKey) {
        errors.update { current -> if (key in current) current - key else current }
    }

    fun hasDetail(key: DetailRouteKey): Boolean = details.value.containsKey(key)

    fun detailCount(): Int = details.value.size

    fun isLoading(key: DetailRouteKey): Boolean = loadingGenerations.value.containsKey(key)

    fun snapshot(
        key: DetailRouteKey,
        extractSummary: (Detail) -> Summary,
    ): RouteScopedDetailState<Summary, Detail> {
        val detail = details.value[key]?.detail
        val summary = summaries.value[key] ?: detail?.let(extractSummary)
        val loading = loadingGenerations.value.containsKey(key)
        val error = errors.value[key]
        return RouteScopedDetailState(
            summary = summary,
            detail = detail,
            isLoading = loading,
            errorMessage = error?.message,
            errorRemediation = error?.remediation,
        )
    }

    fun observe(
        key: DetailRouteKey,
        scope: CoroutineScope,
        upstreamDetail: () -> Flow<Detail?>,
        extractSummary: (Detail) -> Summary,
        reconcileUpstream: (Detail) -> Detail = { it },
        commitUpstreamDetail: (Detail) -> Unit = { observed ->
            putDetail(key, reconcileUpstream(observed), extractSummary)
        },
    ): StateFlow<RouteScopedDetailState<Summary, Detail>> = synchronized(flowLock) {
        observedFlows[key]?.let { return it }

        val upstreamMirror = upstreamDetail()
            .onEach { observed ->
                if (observed != null) {
                    commitUpstreamDetail(observed)
                }
            }
            .map { Unit }
            .onStart { emit(Unit) }

        val flow = combine(
            summaries.map { it[key] }.distinctUntilChanged(),
            details.map { it[key]?.detail }.distinctUntilChanged(),
            loadingGenerations.map { key in it }.distinctUntilChanged(),
            errors.map { it[key] }.distinctUntilChanged(),
            upstreamMirror,
        ) { summary, detail, loading, error, _ ->
            RouteScopedDetailState(
                summary = summary ?: detail?.let(extractSummary),
                detail = detail,
                isLoading = loading,
                errorMessage = error?.message,
                errorRemediation = error?.remediation,
            )
        }
            .distinctUntilChanged()
            .stateIn(
                scope = scope,
                started = SharingStarted.WhileSubscribed(5_000L),
                initialValue = snapshot(key, extractSummary),
            )

        observedFlows[key] = flow
        if (observedFlows.size > maxEntries) {
            val eldestKey = observedFlows.entries.firstOrNull()?.key
            if (eldestKey != null && eldestKey != key) {
                observedFlows.remove(eldestKey)
            }
        }
        flow
    }

    fun clear() {
        synchronized(flowLock) {
            observedFlows.clear()
        }
        summaries.value = emptyMap()
        details.value = emptyMap()
        loadingGenerations.value = emptyMap()
        errors.value = emptyMap()
    }

    private inline fun evictMatching(crossinline predicate: (DetailRouteKey) -> Boolean) {
        synchronized(flowLock) {
            val iter = observedFlows.keys.iterator()
            while (iter.hasNext()) {
                if (predicate(iter.next())) iter.remove()
            }
        }
        summaries.update { current -> filterOutKeys(current, predicate) }
        details.update { current -> filterOutKeys(current, predicate) }
        loadingGenerations.update { current -> filterOutKeys(current, predicate) }
        errors.update { current -> filterOutKeys(current, predicate) }
    }

    private inline fun <V> filterOutKeys(
        current: Map<DetailRouteKey, V>,
        predicate: (DetailRouteKey) -> Boolean,
    ): Map<DetailRouteKey, V> {
        if (current.isEmpty() || current.keys.none(predicate)) return current
        val next = LinkedHashMap<DetailRouteKey, V>(current.size)
        for ((k, v) in current) {
            if (!predicate(k)) next[k] = v
        }
        return next
    }

    companion object {
        internal const val DEFAULT_MAX_ENTRIES: Int = 48
        internal const val FRESH_TTL_MS: Long = 120_000L
        internal const val STALE_REVALIDATE_TTL_MS: Long = 900_000L
        private const val STALE_TIMESTAMP_MS: Long = -1L
        private val DEFAULT_ELAPSED_CLOCK_MS: () -> Long = { System.nanoTime() / 1_000_000L }

        internal fun <K, V> putBounded(
            current: Map<K, V>,
            key: K,
            value: V,
            maxEntries: Int,
        ): Map<K, V> {
            val next = LinkedHashMap<K, V>(current.size + 1)
            for ((k, v) in current) {
                if (k != key) next[k] = v
            }
            next[key] = value
            while (next.size > maxEntries) {
                val eldest = next.keys.firstOrNull() ?: break
                next.remove(eldest)
            }
            return next
        }
    }
}
