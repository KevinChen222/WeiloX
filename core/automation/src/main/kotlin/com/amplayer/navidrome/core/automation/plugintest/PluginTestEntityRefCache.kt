package com.amplayer.navidrome.core.automation.plugintest

import com.amplayer.navidrome.core.automation.session.AdbAutomationSessionManager
import com.amplayer.navidrome.core.automation.session.MonotonicClock
import com.amplayer.navidrome.core.source.plugin.testing.PluginTestEntityKind
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.serialization.Serializable

/**
 * Sanitized summary exposed to automation callers for a cached opaque entity reference.
 * Strictly excludes `sourcePayloadJson` and any plugin-private credentials.
 */
@Serializable
data class PluginTestEntityRefSummary(
    val refId: String,
    val kind: PluginTestEntityKind,
    val entityId: String,
    val title: String,
    val subtitle: String? = null,
)

/**
 * Host-memory-only cached entity carrying the plugin's opaque [sourcePayloadJson].
 * [toString] never prints [sourcePayloadJson].
 */
data class PluginTestCachedEntity(
    val refId: String,
    val kind: PluginTestEntityKind,
    val pluginId: String,
    val serverId: String,
    val accountRef: String,
    val entityId: String,
    val title: String,
    val subtitle: String? = null,
    val sourcePayloadJson: String? = null,
    val runId: String? = null,
    val createdAtElapsedMs: Long = 0L,
) {
    fun toSummary(): PluginTestEntityRefSummary = PluginTestEntityRefSummary(
        refId = refId,
        kind = kind,
        entityId = entityId,
        title = title,
        subtitle = subtitle,
    )

    override fun toString(): String =
        "PluginTestCachedEntity(refId=$refId, kind=$kind, pluginId=$pluginId, entityId=$entityId, hasPayload=${sourcePayloadJson != null})"
}

/**
 * Resolution result when dereferencing an opaque entity ref handle from [PluginTestEntityRefCache].
 */
sealed interface EntityRefLookupResult {
    data class Found(val entity: PluginTestCachedEntity) : EntityRefLookupResult

    data class ScopeMismatch(
        val refId: String,
        val expectedPluginId: String,
        val expectedServerId: String,
        val expectedAccountRef: String,
    ) : EntityRefLookupResult

    data class Expired(val refId: String) : EntityRefLookupResult

    data class Unknown(val refId: String) : EntityRefLookupResult
}

/**
 * Short-TTL, bounded in-memory cache issuing opaque handle IDs (`ref_<n>`) bound to
 * `(pluginId, serverId, accountRef)` so chained test steps (artist -> album -> song -> lyric ->
 * mediaSource -> playback) pass `sourcePayloadJson` strictly inside host memory and never expose
 * raw payloads over ADB or MCP.
 */
@Singleton
class PluginTestEntityRefCache private constructor(
    private val clock: MonotonicClock,
    private val ttlMs: Long,
    private val maxScopes: Int,
    private val maxEntriesPerScope: Int,
) {
    @Inject
    constructor(
        clock: MonotonicClock,
        sessionManager: AdbAutomationSessionManager,
    ) : this(
        clock = clock,
        ttlMs = DEFAULT_TTL_MS,
        maxScopes = DEFAULT_MAX_SCOPES,
        maxEntriesPerScope = DEFAULT_MAX_ENTRIES_PER_SCOPE,
    ) {
        sessionManager.addRevocationListener { clearAll() }
    }

    private data class ScopeKey(
        val pluginId: String,
        val serverId: String,
        val accountRef: String,
    )

    private val lock = Any()
    private val seq = AtomicLong(0L)
    private val scopes = LinkedHashMap<ScopeKey, LinkedHashMap<String, PluginTestCachedEntity>>(8, 0.75f, true)

    fun putAll(
        pluginId: String,
        serverId: String,
        accountRef: String?,
        entities: List<PluginTestProducedEntity>,
        runId: String? = null,
    ): List<PluginTestEntityRefSummary> {
        val cleanPlugin = pluginId.trim()
        val cleanServer = serverId.trim()
        val cleanAccount = normalizeAccountRef(accountRef)
        if (cleanPlugin.isEmpty() || cleanServer.isEmpty() || entities.isEmpty()) return emptyList()

        return synchronized(lock) {
            val now = clock.elapsedRealtimeMillis()
            evictExpiredLocked(now)
            val scopeKey = ScopeKey(cleanPlugin, cleanServer, cleanAccount)
            val bucket = getOrCreateBucketLocked(scopeKey)
            val summaries = ArrayList<PluginTestEntityRefSummary>(entities.size)
            for (entity in entities) {
                val cleanEntityId = entity.entityId.trim()
                if (cleanEntityId.isEmpty()) continue
                val refId = "$REF_PREFIX${seq.incrementAndGet()}"
                val cached = PluginTestCachedEntity(
                    refId = refId,
                    kind = entity.kind,
                    pluginId = cleanPlugin,
                    serverId = cleanServer,
                    accountRef = cleanAccount,
                    entityId = cleanEntityId,
                    title = entity.title.trim(),
                    subtitle = entity.subtitle?.trim()?.takeIf { it.isNotEmpty() },
                    sourcePayloadJson = entity.sourcePayloadJson,
                    runId = runId?.trim()?.takeIf { it.isNotEmpty() },
                    createdAtElapsedMs = now,
                )
                bucket[refId] = cached
                trimBucketLocked(bucket)
                summaries += cached.toSummary()
            }
            summaries
        }
    }

    fun resolve(
        pluginId: String,
        serverId: String,
        accountRef: String?,
        refId: String,
    ): EntityRefLookupResult {
        val cleanRef = refId.trim()
        if (cleanRef.isEmpty()) return EntityRefLookupResult.Unknown(refId)
        val cleanPlugin = pluginId.trim()
        val cleanServer = serverId.trim()
        val cleanAccount = normalizeAccountRef(accountRef)
        val expectedKey = ScopeKey(cleanPlugin, cleanServer, cleanAccount)

        return synchronized(lock) {
            val now = clock.elapsedRealtimeMillis()
            val expectedBucket = scopes[expectedKey]
            val direct = expectedBucket?.get(cleanRef)
            if (direct != null) {
                if (isExpired(direct, now)) {
                    expectedBucket.remove(cleanRef)
                    if (expectedBucket.isEmpty()) scopes.remove(expectedKey)
                    return@synchronized EntityRefLookupResult.Expired(cleanRef)
                }
                return@synchronized EntityRefLookupResult.Found(direct)
            }

            evictExpiredLocked(now)
            for ((otherKey, bucket) in scopes) {
                if (otherKey != expectedKey && cleanRef in bucket) {
                    return@synchronized EntityRefLookupResult.ScopeMismatch(
                        refId = cleanRef,
                        expectedPluginId = cleanPlugin,
                        expectedServerId = cleanServer,
                        expectedAccountRef = cleanAccount,
                    )
                }
            }
            EntityRefLookupResult.Unknown(cleanRef)
        }
    }

    fun inspectByRefId(refId: String): EntityRefLookupResult {
        val cleanRef = refId.trim()
        if (cleanRef.isEmpty()) return EntityRefLookupResult.Unknown(refId)
        return synchronized(lock) {
            val now = clock.elapsedRealtimeMillis()
            val scopeIter = scopes.entries.iterator()
            while (scopeIter.hasNext()) {
                val bucket = scopeIter.next().value
                val match = bucket[cleanRef]
                if (match != null) {
                    if (isExpired(match, now)) {
                        bucket.remove(cleanRef)
                        if (bucket.isEmpty()) scopeIter.remove()
                        return@synchronized EntityRefLookupResult.Expired(cleanRef)
                    }
                    return@synchronized EntityRefLookupResult.Found(match)
                }
            }
            EntityRefLookupResult.Unknown(cleanRef)
        }
    }

    fun remainingTtlMs(entity: PluginTestCachedEntity): Long =
        (ttlMs - (clock.elapsedRealtimeMillis() - entity.createdAtElapsedMs)).coerceAtLeast(0L)

    fun invalidatePlugin(pluginId: String): Int {
        val clean = pluginId.trim()
        if (clean.isEmpty()) return 0
        return synchronized(lock) {
            var removed = 0
            val iterator = scopes.entries.iterator()
            while (iterator.hasNext()) {
                val (key, bucket) = iterator.next()
                if (key.pluginId == clean) {
                    removed += bucket.size
                    iterator.remove()
                }
            }
            removed
        }
    }

    fun onAccountChanged(serverId: String, newAccountRef: String?): Int {
        val cleanServer = serverId.trim()
        if (cleanServer.isEmpty()) return 0
        val normalizedNew = normalizeAccountRef(newAccountRef)
        return synchronized(lock) {
            var removed = 0
            val iterator = scopes.entries.iterator()
            while (iterator.hasNext()) {
                val (key, bucket) = iterator.next()
                if (key.serverId == cleanServer && key.accountRef != normalizedNew) {
                    removed += bucket.size
                    iterator.remove()
                }
            }
            removed
        }
    }

    fun invalidateRun(runId: String): Int {
        val cleanRunId = runId.trim()
        if (cleanRunId.isEmpty()) return 0
        return synchronized(lock) {
            var removed = 0
            val scopeIter = scopes.entries.iterator()
            while (scopeIter.hasNext()) {
                val bucket = scopeIter.next().value
                val entryIter = bucket.entries.iterator()
                while (entryIter.hasNext()) {
                    if (entryIter.next().value.runId == cleanRunId) {
                        entryIter.remove()
                        removed++
                    }
                }
                if (bucket.isEmpty()) scopeIter.remove()
            }
            removed
        }
    }

    fun clearAll() {
        synchronized(lock) { scopes.clear() }
    }

    fun size(): Int = synchronized(lock) {
        evictExpiredLocked(clock.elapsedRealtimeMillis())
        scopes.values.sumOf { it.size }
    }

    private fun normalizeAccountRef(accountRef: String?): String =
        accountRef?.trim()?.takeIf { it.isNotEmpty() } ?: GUEST_ACCOUNT_REF

    private fun isExpired(entity: PluginTestCachedEntity, now: Long): Boolean =
        now - entity.createdAtElapsedMs >= ttlMs

    private fun evictExpiredLocked(now: Long) {
        val scopeIter = scopes.entries.iterator()
        while (scopeIter.hasNext()) {
            val bucket = scopeIter.next().value
            val entryIter = bucket.entries.iterator()
            while (entryIter.hasNext()) {
                if (isExpired(entryIter.next().value, now)) {
                    entryIter.remove()
                }
            }
            if (bucket.isEmpty()) scopeIter.remove()
        }
    }

    private fun getOrCreateBucketLocked(key: ScopeKey): LinkedHashMap<String, PluginTestCachedEntity> {
        scopes[key]?.let { return it }
        val created = LinkedHashMap<String, PluginTestCachedEntity>(16, 0.75f, true)
        scopes[key] = created
        val iter = scopes.entries.iterator()
        while (scopes.size > maxScopes && iter.hasNext()) {
            iter.next()
            iter.remove()
        }
        return created
    }

    private fun trimBucketLocked(bucket: LinkedHashMap<String, PluginTestCachedEntity>) {
        val iter = bucket.entries.iterator()
        while (bucket.size > maxEntriesPerScope && iter.hasNext()) {
            iter.next()
            iter.remove()
        }
    }

    companion object {
        const val REF_PREFIX: String = "ref_"
        const val GUEST_ACCOUNT_REF: String = "__guest__"
        const val DEFAULT_TTL_MS: Long = 5L * 60_000L
        const val DEFAULT_MAX_SCOPES: Int = 32
        const val DEFAULT_MAX_ENTRIES_PER_SCOPE: Int = 128

        fun createForTesting(
            clock: MonotonicClock,
            sessionManager: AdbAutomationSessionManager? = null,
            ttlMs: Long = DEFAULT_TTL_MS,
            maxScopes: Int = DEFAULT_MAX_SCOPES,
            maxEntriesPerScope: Int = DEFAULT_MAX_ENTRIES_PER_SCOPE,
        ): PluginTestEntityRefCache {
            val cache = PluginTestEntityRefCache(clock, ttlMs, maxScopes, maxEntriesPerScope)
            sessionManager?.addRevocationListener { cache.clearAll() }
            return cache
        }
    }
}
