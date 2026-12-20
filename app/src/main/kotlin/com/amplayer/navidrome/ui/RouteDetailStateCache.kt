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

private data class RouteDetailErrorEntry(
    val message: String,
    val remediation: PluginErrorRemediation? = null,
)

/**
 * Bounded route-scoped detail state cache isolating concurrent transition layers (e.g., outgoing
 * Album A vs incoming Album B inside `IosParallaxNavHost`) by [DetailRouteKey].
 */
internal class RouteDetailStateCache<Summary, Detail>(
    private val maxEntries: Int = 16,
) {
    private val summaries = MutableStateFlow<Map<DetailRouteKey, Summary>>(emptyMap())
    private val details = MutableStateFlow<Map<DetailRouteKey, Detail>>(emptyMap())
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
        details.update { current -> putBounded(current, key, detail, maxEntries) }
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
            putBounded(current, key, transform(existing), maxEntries)
        }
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

    fun isLoading(key: DetailRouteKey): Boolean = loadingGenerations.value.containsKey(key)

    fun snapshot(
        key: DetailRouteKey,
        extractSummary: (Detail) -> Summary,
    ): RouteScopedDetailState<Summary, Detail> {
        val detail = details.value[key]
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
            details.map { it[key] }.distinctUntilChanged(),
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

    companion object {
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
