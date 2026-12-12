package com.amplayer.navidrome.core.pluginruntime.sandbox

import java.util.concurrent.atomic.AtomicLong

/**
 * Content-addressed `(pluginId, codeSha256)` LRU cache residing inside `:source_sandbox`
 * ([QuickJsSandboxService]) and [InProcessQuickJsEngine].
 *
 * Eliminates repeated multi-megabyte script/package transfers across Binder pipes while keeping
 * memory bounded to [maxEntries] distinct plugin bundles.
 */
internal class SandboxBundleCache(
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
) {
    private data class CacheKey(
        val pluginId: String,
        val codeSha256: String,
    )

    data class CachedBundle(
        val scriptCode: String,
        val entryModulePath: String?,
        val packageModules: Map<String, String>,
        val packageLocalesJson: String?,
    )

    private val lock = Any()
    private val lru = object : LinkedHashMap<CacheKey, CachedBundle>(24, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<CacheKey, CachedBundle>?): Boolean =
            size > maxEntries.coerceAtLeast(1)
    }
    private val hits = AtomicLong(0L)
    private val misses = AtomicLong(0L)

    /**
     * Resolves omitted code payloads from the LRU cache, or populates the cache when full code
     * is supplied alongside a non-blank [PluginJsEvalRequest.codeSha256].
     *
     * Returns `null` on an omitted-payload cache miss so the caller can reply with
     * [PluginJsEvalResult.ERROR_BUNDLE_CACHE_MISS] and trigger a transparent full-payload retry.
     */
    fun hydrateOrStore(request: PluginJsEvalRequest): PluginJsEvalRequest? {
        val sha = request.codeSha256?.trim()?.takeIf { it.isNotEmpty() }
        if (request.omitCodePayload) {
            if (sha == null) {
                misses.incrementAndGet()
                return null
            }
            val cached = synchronized(lock) { lru[CacheKey(request.pluginId, sha)] }
            if (cached == null) {
                misses.incrementAndGet()
                return null
            }
            hits.incrementAndGet()
            return request.copy(
                omitCodePayload = false,
                scriptCode = cached.scriptCode,
                entryModulePath = request.entryModulePath ?: cached.entryModulePath,
                packageModules = cached.packageModules,
                packageLocalesJson = request.packageLocalesJson ?: cached.packageLocalesJson,
            )
        }

        if (sha != null && (request.scriptCode.isNotEmpty() || request.packageModules.isNotEmpty())) {
            val snapshotModules = if (request.packageModules.isEmpty()) {
                emptyMap()
            } else {
                LinkedHashMap(request.packageModules)
            }
            synchronized(lock) {
                lru[CacheKey(request.pluginId, sha)] = CachedBundle(
                    scriptCode = request.scriptCode,
                    entryModulePath = request.entryModulePath,
                    packageModules = snapshotModules,
                    packageLocalesJson = request.packageLocalesJson,
                )
            }
        }
        return request
    }

    fun size(): Int = synchronized(lock) { lru.size }

    fun hitCount(): Long = hits.get()

    fun missCount(): Long = misses.get()

    fun contains(pluginId: String, codeSha256: String): Boolean =
        synchronized(lock) { CacheKey(pluginId, codeSha256) in lru }

    fun clear() = synchronized(lock) {
        lru.clear()
        hits.set(0L)
        misses.set(0L)
    }

    companion object {
        const val DEFAULT_MAX_ENTRIES: Int = 16
    }
}
