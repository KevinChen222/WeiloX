package com.amplayer.navidrome.ui

/**
 * Tracks optimistic in-place favorite toggles on route-scoped detail entities (albums / artists)
 * so stale in-flight detail refreshes and pre-write Room upstream emissions cannot clobber the
 * user's star toggle while still allowing refreshed tracks, albums, and metadata to apply cleanly.
 */
internal class DetailRouteStarOverlay {
    internal data class RefreshHandle(
        val token: Long,
        val startedSeq: Long,
    )

    private data class OverlayEntry(
        val isStarred: Boolean,
        val mutationSeq: Long,
        val confirmedByUpstream: Boolean,
    )

    private val lock = Any()
    private var nextMutationSeq: Long = 0L
    private var nextRefreshToken: Long = 0L
    private val overlays = mutableMapOf<DetailRouteKey, OverlayEntry>()
    private val activeRefreshes = mutableMapOf<DetailRouteKey, MutableMap<Long, Long>>()

    fun recordToggle(key: DetailRouteKey, nextStarred: Boolean): Long = synchronized(lock) {
        val seq = ++nextMutationSeq
        overlays[key] = OverlayEntry(
            isStarred = nextStarred,
            mutationSeq = seq,
            confirmedByUpstream = false,
        )
        seq
    }

    fun beginRefresh(key: DetailRouteKey): RefreshHandle = synchronized(lock) {
        val token = ++nextRefreshToken
        val startedSeq = overlays[key]?.mutationSeq ?: 0L
        activeRefreshes.getOrPut(key) { mutableMapOf() }[token] = startedSeq
        RefreshHandle(token = token, startedSeq = startedSeq)
    }

    fun endRefresh(key: DetailRouteKey, handle: RefreshHandle) {
        synchronized(lock) {
            val perKey = activeRefreshes[key] ?: return
            perKey.remove(handle.token)
            if (perKey.isEmpty()) {
                activeRefreshes.remove(key)
            }
        }
    }

    /**
     * Resolves the effective `isStarred` value for a detail payload produced by a refresh started
     * at [handle]. Preserves optimistic star toggles recorded after [handle.startedSeq] or still
     * unconfirmed by Room upstream.
     */
    fun resolveForRefresh(
        key: DetailRouteKey,
        incomingStarred: Boolean,
        handle: RefreshHandle,
        isAuthoritativeServerRefresh: Boolean,
    ): Boolean = synchronized(lock) {
        val entry = overlays[key] ?: return incomingStarred

        // Refresh started before the user's latest toggle: never roll back the star flag.
        if (entry.mutationSeq > handle.startedSeq) {
            // If this stale refresh carries a conflicting flag and just wrote to Room, mark
            // unconfirmed so the trailing async Room emission from this refresh is also masked.
            if (incomingStarred != entry.isStarred) {
                overlays[key] = entry.copy(confirmedByUpstream = false)
            }
            return entry.isStarred
        }

        // Toggle happened before this refresh started, but Room hasn't confirmed it yet.
        if (!entry.confirmedByUpstream) {
            if (incomingStarred == entry.isStarred) {
                overlays[key] = entry.copy(confirmedByUpstream = true)
            }
            return entry.isStarred
        }

        // Refresh started after the toggle and Room already confirmed the toggle.
        if (isAuthoritativeServerRefresh) {
            overlays.remove(key)
        }
        return incomingStarred
    }

    /**
     * Reconciles a continuous Room upstream emission against any pending optimistic toggle or
     * in-flight pre-toggle refresh.
     */
    fun resolveForUpstream(
        key: DetailRouteKey,
        observedStarred: Boolean,
    ): Boolean = synchronized(lock) {
        val entry = overlays[key] ?: return observedStarred
        val hasStaleInFlightRefresh = activeRefreshes[key]
            ?.values
            ?.any { startedSeq -> startedSeq < entry.mutationSeq } == true

        if (!entry.confirmedByUpstream) {
            if (observedStarred == entry.isStarred) {
                overlays[key] = entry.copy(confirmedByUpstream = true)
                return observedStarred
            }
            return entry.isStarred
        }

        if (observedStarred != entry.isStarred) {
            if (hasStaleInFlightRefresh) {
                // Protect against an in-flight pre-toggle refresh persisting stale Room state.
                return entry.isStarred
            }
            overlays.remove(key)
        }
        return observedStarred
    }

    fun clear() = synchronized(lock) {
        overlays.clear()
        activeRefreshes.clear()
    }
}
