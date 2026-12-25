package com.amplayer.navidrome.core.network

import android.content.Context
import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.model.CacheResourceKind
import com.amplayer.navidrome.core.model.CacheRuntimePolicy
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.isCacheTimestampFresh
import com.amplayer.navidrome.core.network.diagnostics.CoverCacheDiagnosticsHook
import java.io.Closeable
import java.io.File
import kotlin.random.Random
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient

/** App-wide remote cover repository, independent of Coil and bitmap decoding. */
class CoverArtworkCache internal constructor(
    disk: CoverArtworkDiskStore?,
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000L },
    private val jitterMs: (Long) -> Long = { delayMs -> Random.nextLong(delayMs / 4 + 1) },
    private val wallClockMs: () -> Long = { System.currentTimeMillis() },
    private val ttlMsProvider: () -> Long = { CacheRuntimePolicy.ttlMs(CacheResourceKind.REMOTE_ARTWORK) },
    externalScope: CoroutineScope? = null,
    defaultPluginClient: OkHttpClient? = null,
) : Closeable {
    private val lock = Any()
    private val store = CoverArtworkStoreState(disk)
    @Volatile private var attachedPluginClient: OkHttpClient? = defaultPluginClient

    internal fun attachPluginClient(client: OkHttpClient) {
        attachedPluginClient = client
    }

    private val ownsScope = externalScope == null
    private val scope = externalScope ?: CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val flights = mutableMapOf<CoverFlightKey, Flight>()
    private val albumFlights = mutableMapOf<CoverAlbumFlightKey, MutableSet<Flight>>()
    private val revalidations = mutableMapOf<CoverArtworkKey, Job>()
    private val failureTracker = CoverArtworkFailureTracker(nowMs, jitterMs)

    override fun close() {
        val activeFlights: List<Flight>
        val activeRevalidations: List<Job>
        synchronized(lock) {
            activeFlights = flights.values.toList()
            flights.clear()
            albumFlights.clear()
            activeRevalidations = revalidations.values.toList()
            revalidations.clear()
        }
        activeFlights.forEach { it.result.cancel() }
        activeRevalidations.forEach { it.cancel() }
        if (ownsScope) {
            scope.cancel()
        }
    }

    /**
     * [album] and [cachedSizes] enable thumbnail reuse across cover IDs and sizes, respectively.
     * Originals use exact hits only and never consult the thumbnail [readLegacy] callback.
     * Memory policy defaults to the corresponding disk policy for callers with one cache policy.
     * Stale cache hits return existing bytes immediately and trigger deduplicated conditional
     * background revalidation when [allowNetwork] is true.
     */
    suspend fun load(
        key: CoverArtworkKey,
        client: OkHttpClient,
        urlProvider: CoverArtUrlProvider,
        cachedSizes: List<Int> = emptyList(),
        readDisk: Boolean = true,
        writeDisk: Boolean = true,
        allowNetwork: Boolean = true,
        readLegacy: (() -> ByteArray?)? = null,
        album: CoverArtworkAlbum? = null,
        readMemory: Boolean = readDisk,
        writeMemory: Boolean = writeDisk,
        onRevalidatedUpdated: (() -> Unit)? = null,
        pluginClient: OkHttpClient? = null,
    ): EncodedCoverArtwork? {
        if (key.serverId.isLocalFolderId || key.coverArtId.isBlank() ||
            key.coverArtId.startsWith("local-art:") || (key.sizePx != null && key.sizePx <= 0)
        ) return null
        currentCoroutineContext().ensureActive()
        val fetchCoverArtId = key.coverArtId
        val cacheKey = key.normalizedForCache()
        val effectivePluginClient = pluginClient ?: attachedPluginClient
        val policy = CoverLoadPolicy(readDisk, writeDisk, allowNetwork, readMemory, writeMemory, store.storageGeneration)
        val thumbnailAlbum = album.takeUnless { cacheKey.isOriginal }
        val explicitId = !thumbnailAlbum?.albumId.isNullOrBlank()
        val tags = thumbnailAlbum?.tagKeyFor(cacheKey.serverId)
        val alias = if (!explicitId && tags != null) store.resolveAlias(tags, policy) else null
        // Inferred IDs can only be read. A no-ID fetch must never publish bytes under an explicit ID.
        val albumKey = if (explicitId) thumbnailAlbum.keyFor(cacheKey.serverId) else tags.takeIf { alias == null }
        val group = albumKey?.let { CoverAlbumFlightKey(it, policy) }
        val request = CoverFlightKey(cacheKey, policy, group, (alias as? CoverArtworkAlbumAlias.Unique)?.album)
        val explicitTags = tags.takeIf { explicitId }
        if (!cacheKey.isOriginal && (readDisk || readMemory) && cachedSizes.isNotEmpty()) {
            val cached = withContext(Dispatchers.IO) {
                store.readCached(request, explicitTags, fetchCoverArtId)?.let { return@withContext it }
                for (size in cachedSizes) {
                    if (size <= 0) continue
                    val alternate = cacheKey.copy(sizePx = size)
                    val hit = store.readExactMemory(alternate, albumKey, explicitTags, policy, fetchCoverArtId)
                        ?: store.readExactDisk(alternate, albumKey, explicitTags, policy, fetchCoverArtId)
                    if (hit != null) return@withContext hit
                }
                null
            }
            if (cached != null) {
                recordCoverCacheHitDiagnostic(cacheKey, cached)
                maybeLaunchRevalidation(cached, policy, client, effectivePluginClient, urlProvider, onRevalidatedUpdated)
                return cached.artwork
            }
        }
        val flight = acquireFlight(
            request = request,
            fetchCoverArtId = fetchCoverArtId,
            client = client,
            pluginClient = effectivePluginClient,
            urlProvider = urlProvider,
            readLegacy = readLegacy,
            explicitTags = explicitTags,
            joinAlbum = true,
            onRevalidatedUpdated = onRevalidatedUpdated,
        )
        val result = awaitFlight(flight)
        if (result != null || flight.request == request) return result
        // A missing or unavailable cover ID must not suppress a different ID's own request.
        return awaitFlight(
            acquireFlight(
                request = request,
                fetchCoverArtId = fetchCoverArtId,
                client = client,
                pluginClient = effectivePluginClient,
                urlProvider = urlProvider,
                readLegacy = readLegacy,
                explicitTags = explicitTags,
                joinAlbum = false,
                onRevalidatedUpdated = onRevalidatedUpdated,
            ),
        )
    }

    private fun acquireFlight(
        request: CoverFlightKey,
        fetchCoverArtId: String,
        client: OkHttpClient,
        pluginClient: OkHttpClient?,
        urlProvider: CoverArtUrlProvider,
        readLegacy: (() -> ByteArray?)?,
        explicitTags: CoverArtworkAlbumKey?,
        joinAlbum: Boolean,
        onRevalidatedUpdated: (() -> Unit)?,
    ): Flight = synchronized(lock) {
        val group = request.group
        val sizePx = request.key.sizePx
        val existing = flights[request] ?: if (joinAlbum && group != null && sizePx != null) {
            albumFlights[group]?.asSequence()?.filter { (it.request.key.sizePx ?: 0) >= sizePx }
                ?.minByOrNull { it.request.key.sizePx ?: 0 }
        } else null
        if (existing != null) {
            existing.waiters++
            return@synchronized existing
        }
        val created = Flight(request)
        created.result = scope.async(start = CoroutineStart.LAZY) {
            try {
                loadOnce(request, fetchCoverArtId, client, pluginClient, urlProvider, readLegacy, explicitTags, onRevalidatedUpdated)
            } finally {
                synchronized(lock) { removeFlight(created) }
            }
        }
        flights[request] = created
        if (group != null) albumFlights.getOrPut(group) { mutableSetOf() }.add(created)
        created
    }

    private suspend fun awaitFlight(flight: Flight): EncodedCoverArtwork? {
        return try {
            flight.result.await()
        } finally {
            synchronized(lock) {
                if (--flight.waiters == 0 && removeFlight(flight)) flight.result.cancel()
            }
        }
    }

    private fun removeFlight(flight: Flight): Boolean {
        if (!flights.remove(flight.request, flight)) return false
        flight.request.group?.let { group ->
            val members = albumFlights[group] ?: return@let
            members.remove(flight)
            if (members.isEmpty()) albumFlights.remove(group)
        }
        return true
    }

    private suspend fun loadOnce(
        request: CoverFlightKey,
        fetchCoverArtId: String,
        client: OkHttpClient,
        pluginClient: OkHttpClient?,
        urlProvider: CoverArtUrlProvider,
        readLegacy: (() -> ByteArray?)?,
        explicitTags: CoverArtworkAlbumKey?,
        onRevalidatedUpdated: (() -> Unit)?,
    ): EncodedCoverArtwork? {
        val key = request.key
        val policy = request.policy
        val album = request.group?.album
        store.readCached(request, explicitTags, fetchCoverArtId)?.let { hit ->
            recordCoverCacheOutcome(
                key,
                if (hit.artwork.fromMemory) CoverCacheDiagnosticsHook.CACHE_HIT_MEMORY_EXACT
                else CoverCacheDiagnosticsHook.CACHE_HIT_DISK,
            )
            maybeLaunchRevalidation(hit, policy, client, pluginClient, urlProvider, onRevalidatedUpdated)
            return hit.artwork
        }
        if (policy.readDisk && !key.isOriginal) {
            val legacy = readLegacy?.invoke()?.takeIf { it.size in 1..MAX_RESPONSE_BYTES }
            if (legacy != null) {
                val artwork = EncodedCoverArtwork(legacy, null, fromDisk = true)
                val meta = ArtworkValidationMeta(validatedAtEpochMs = wallClockMs())
                store.rememberExact(key, album, explicitTags, policy, artwork, meta, writePayload = true)
                return artwork
            }
        }
        if (!policy.allowNetwork || isCoolingDown(key)) return null

        val fetchKey = if (fetchCoverArtId == key.coverArtId) key else key.copy(coverArtId = fetchCoverArtId)
        val result = fetchCoverArtAcrossCandidates(
            key = fetchKey,
            client = client,
            pluginClient = pluginClient,
            attachedPluginClient = attachedPluginClient,
            urlProvider = urlProvider,
        ) ?: return null
        currentCoroutineContext().ensureActive()
        return when (result) {
            is CoverArtworkDownload.Success -> {
                val meta = ArtworkValidationMeta(
                    validatedAtEpochMs = wallClockMs(),
                    etag = result.etag,
                    lastModified = result.lastModified,
                )
                store.rememberExact(key, album, explicitTags, policy, result.artwork, meta, writePayload = true)
                synchronized(lock) { failureTracker.remove(key) }
                recordCoverCacheOutcome(key, CoverCacheDiagnosticsHook.CACHE_HIT_NETWORK)
                result.artwork
            }
            is CoverArtworkDownload.NotModified -> null
            is CoverArtworkDownload.Failure -> {
                recordCoverCacheOutcome(key, CoverCacheDiagnosticsHook.CACHE_HIT_MISS)
                recordFailure(key, result)
                null
            }
        }
    }

    private fun maybeLaunchRevalidation(
        hit: CoverCachedHit,
        policy: CoverLoadPolicy,
        client: OkHttpClient,
        pluginClient: OkHttpClient?,
        urlProvider: CoverArtUrlProvider,
        onRevalidatedUpdated: (() -> Unit)?,
    ) {
        if (!policy.allowNetwork || (!policy.writeDisk && !policy.writeMemory)) return
        if (isCacheTimestampFresh(hit.meta.validatedAtEpochMs, wallClockMs(), ttlMsProvider())) return
        val key = hit.targetKey
        if (isCoolingDown(key)) return
        val job = synchronized(lock) {
            if (revalidations.containsKey(key)) return
            var selfRef: Job? = null
            val created = scope.launch(start = CoroutineStart.LAZY) {
                try {
                    revalidateOnce(hit, policy, client, pluginClient, urlProvider, onRevalidatedUpdated)
                } finally {
                    synchronized(lock) {
                        if (revalidations[key] === selfRef) {
                            revalidations.remove(key)
                        }
                    }
                }
            }
            selfRef = created
            revalidations[key] = created
            created
        }
        job.start()
    }

    private suspend fun revalidateOnce(
        hit: CoverCachedHit,
        policy: CoverLoadPolicy,
        client: OkHttpClient,
        pluginClient: OkHttpClient?,
        urlProvider: CoverArtUrlProvider,
        onRevalidatedUpdated: (() -> Unit)?,
    ) {
        if (policy.generation != store.storageGeneration) return
        val key = hit.targetKey
        val fetchKey = if (hit.fetchCoverArtId == key.coverArtId) key else key.copy(coverArtId = hit.fetchCoverArtId)
        val result = fetchCoverArtAcrossCandidates(
            key = fetchKey,
            client = client,
            pluginClient = pluginClient,
            attachedPluginClient = attachedPluginClient,
            urlProvider = urlProvider,
            configureRequest = { requestBuilder ->
                hit.meta.etag?.takeIf { it.isNotBlank() }?.let { requestBuilder.header("If-None-Match", it) }
                hit.meta.lastModified?.takeIf { it.isNotBlank() }?.let { requestBuilder.header("If-Modified-Since", it) }
            },
        ) ?: return
        currentCoroutineContext().ensureActive()
        when (result) {
            is CoverArtworkDownload.NotModified -> {
                val updatedMeta = ArtworkValidationMeta(
                    validatedAtEpochMs = wallClockMs(),
                    etag = result.etag ?: hit.meta.etag,
                    lastModified = result.lastModified ?: hit.meta.lastModified,
                )
                store.applyNotModified(hit, policy, updatedMeta)
                synchronized(lock) { failureTracker.remove(key) }
            }

            is CoverArtworkDownload.Success -> {
                val updatedMeta = ArtworkValidationMeta(
                    validatedAtEpochMs = wallClockMs(),
                    etag = result.etag,
                    lastModified = result.lastModified,
                )
                val applied = store.applyRevalidatedSuccess(hit, policy, result.artwork, updatedMeta)
                synchronized(lock) { failureTracker.remove(key) }
                if (applied) runSuspendCatching { onRevalidatedUpdated?.invoke() }
            }

            is CoverArtworkDownload.Failure -> {
                // Keep existing cached artwork untouched when offline or server fails.
                recordFailure(key, result)
            }
        }
    }

    internal suspend fun awaitIdleRevalidations() {
        while (true) {
            val active = synchronized(lock) { revalidations.values.toList() }
            if (active.isEmpty()) return
            active.forEach { it.join() }
        }
    }

    fun diskUsedBytes(): Long = store.diskUsedBytes()

    /** Returns cached artwork disk usage in bytes grouped by [ServerId]. */
    fun getUsageByServer(): Map<ServerId, Long> = store.getUsageByServer()

    /**
     * Clears in-memory and on-disk artwork entries owned by [serverId] without disturbing other
     * servers. Returns total freed disk bytes.
     */
    fun clearForServer(serverId: ServerId): Long {
        if (serverId.isLocalFolderId) return 0L
        val freed = store.clearForServer(serverId)
        synchronized(lock) {
            failureTracker.removeServer(serverId)
        }
        return freed
    }

    fun trimDisk(quotaMb: Int) = store.trimDisk(quotaMb)

    fun clearDisk() = store.clearDisk()

    /**
     * Evicts or trims in-memory encoded artwork bytes in response to [android.content.ComponentCallbacks2]
     * memory pressure while keeping the on-disk artwork cache completely intact.
     */
    fun trimMemory(level: Int) = store.trimMemory(level)

    internal fun memoryEntryCountForTest(): Int = store.memoryEntryCountForTest()

    internal fun memoryBytesForTest(): Int = store.memoryBytesForTest()

    private fun isCoolingDown(key: CoverArtworkKey): Boolean = synchronized(lock) {
        failureTracker.isCoolingDown(key)
    }

    private fun recordFailure(key: CoverArtworkKey, failure: CoverArtworkDownload.Failure) = synchronized(lock) {
        failureTracker.record(key, failure)
    }

    private class Flight(val request: CoverFlightKey) {
        var waiters = 1
        lateinit var result: Deferred<EncodedCoverArtwork?>
    }

    companion object {
        const val DETAIL_SIZE_PX = 640
        const val MAX_RESPONSE_BYTES = 4 * 1024 * 1024
        // A 3072px RGBA PNG can encode to slightly more than its 36 MiB of raw pixels.
        internal const val MAX_ORIGINAL_RESPONSE_BYTES = 40 * 1024 * 1024
        internal const val PERMANENT_COOLDOWN_MS = 5 * 60 * 1_000L
        private val caches = mutableMapOf<File, CoverArtworkCache>()

        private val withoutDisk = CoverArtworkCache(disk = null)

        /** Creates an isolated in-memory [CoverArtworkCache] without disk backing (primarily for tests). */
        fun inMemory(defaultPluginClient: OkHttpClient? = null): CoverArtworkCache =
            CoverArtworkCache(disk = null, defaultPluginClient = defaultPluginClient)

        /** Creates a disk-backed [CoverArtworkCache] rooted at [directory] (primarily for tests). */
        fun forDirectory(
            directory: File,
            maxBytes: () -> Long,
            defaultPluginClient: OkHttpClient? = null,
        ): CoverArtworkCache = CoverArtworkCache(
            disk = CoverArtworkDiskStore(directory, maxBytes),
            defaultPluginClient = defaultPluginClient,
        )

        /**
         * Trims all active [CoverArtworkCache] instances in-memory stores without touching disk caches.
         */
        @Synchronized
        fun trimMemory(level: Int) {
            withoutDisk.trimMemory(level)
            caches.values.forEach { it.trimMemory(level) }
        }

        @Synchronized
        internal fun getOrCreate(context: Context): CoverArtworkCache {
            val app = context.applicationContext ?: context
            val directory = CoverArtworkStorage.remoteDirectory(app)
            return caches.getOrPut(directory) {
                CoverArtworkCache(CoverArtworkDiskStore(directory) {
                    CoverArtworkStorage.remoteQuotaBytes(CoverArtworkStorage.readQuotaMb(app))
                })
            }
        }

        @Deprecated(
            message = "Inject CoverArtworkCache via Hilt instead.",
            replaceWith = ReplaceWith("coverArtworkCache"),
        )
        @Synchronized
        fun forContext(context: Context?): CoverArtworkCache {
            if (context == null) return withoutDisk
            return getOrCreate(context)
        }

        @Deprecated(
            message = "Inject CoverArtworkCache via Hilt and call diskUsedBytes() instead.",
            replaceWith = ReplaceWith("coverArtworkCache.diskUsedBytes()"),
        )
        fun diskUsedBytes(context: Context): Long = getOrCreate(context).diskUsedBytes()

        @Deprecated(
            message = "Inject CoverArtworkCache via Hilt and call trimDisk(quotaMb) instead.",
            replaceWith = ReplaceWith("coverArtworkCache.trimDisk(quotaMb)"),
        )
        fun trimDisk(context: Context, quotaMb: Int) {
            getOrCreate(context).trimDisk(quotaMb)
        }

        @Deprecated(
            message = "Inject CoverArtworkCache via Hilt and call clearDisk() instead.",
            replaceWith = ReplaceWith("coverArtworkCache.clearDisk()"),
        )
        fun clearDisk(context: Context) {
            getOrCreate(context).clearDisk()
        }
    }
}
