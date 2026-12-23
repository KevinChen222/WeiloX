package com.amplayer.navidrome.core.subsonic

import android.content.Context
import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.common.diagnostics.DiagnosticsGate
import com.amplayer.navidrome.core.model.CacheResourceKind
import com.amplayer.navidrome.core.model.CacheRuntimePolicy
import com.amplayer.navidrome.core.model.EndpointRouteMode
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.isCacheTimestampFresh
import com.amplayer.navidrome.core.subsonic.diagnostics.CoverCacheDiagnosticsHook
import com.amplayer.navidrome.core.subsonic.network.newSubsonicCall
import java.io.Closeable
import java.io.IOException
import javax.net.ssl.SSLException
import kotlin.coroutines.resume
import kotlin.random.Random
import kotlinx.coroutines.CancellationException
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
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okio.Buffer

/** A request identity independent of endpoint choice, credentials, and authentication salt. */
data class CoverArtworkKey(val serverId: ServerId, val coverArtId: String, val sizePx: Int?) {
    internal val isOriginal: Boolean get() = sizePx == null

    /**
     * Canonical cover ID used for memory/disk/Coil cache keying. For `plugin:*` sources, harmless
     * unsigned CDN scheme/resize variations normalize to one canonical identity while Subsonic and
     * signed URLs remain verbatim.
     */
    internal val canonicalCoverArtId: String
        get() = if (serverId.isPluginId) PluginCoverKeyNormalizer.normalize(coverArtId) else coverArtId

    internal fun normalizedForCache(): CoverArtworkKey {
        if (!serverId.isPluginId) return this
        val normalized = canonicalCoverArtId
        return if (normalized == coverArtId) this else copy(coverArtId = normalized)
    }

    val stableCacheKey: String get() = "cover:${serverId.value}:$canonicalCoverArtId:${sizePx ?: "original"}"

    companion object {
        fun original(serverId: ServerId, coverArtId: String): CoverArtworkKey =
            CoverArtworkKey(serverId, coverArtId, sizePx = null)
    }
}

/** Encoded bytes are shared with the other waiters. Consumers must treat [bytes] as read-only. */
class EncodedCoverArtwork internal constructor(
    val bytes: ByteArray,
    val mimeType: String?,
    val fromDisk: Boolean,
    val fromMemory: Boolean = false,
)

/** App-wide remote cover repository, independent of Coil and bitmap decoding. */
class CoverArtworkCache internal constructor(
    private val disk: CoverArtworkDiskStore?,
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000L },
    private val jitterMs: (Long) -> Long = { delayMs -> Random.nextLong(delayMs / 4 + 1) },
    private val wallClockMs: () -> Long = { System.currentTimeMillis() },
    private val ttlMsProvider: () -> Long = { CacheRuntimePolicy.ttlMs(CacheResourceKind.REMOTE_ARTWORK) },
    externalScope: CoroutineScope? = null,
    defaultPluginClient: OkHttpClient? = null,
) : Closeable {
    private val lock = Any()
    private val storageLock = Any()
    private val memory = CoverArtworkMemoryStore()
    private val exactMeta = LinkedHashMap<CoverArtworkKey, ArtworkValidationMeta>(32, 0.75f, true)
    private val albumMeta = LinkedHashMap<CoverArtworkAlbumKey, AlbumValidationMeta>(32, 0.75f, true)
    @Volatile private var storageGeneration = 0L
    @Volatile private var attachedPluginClient: OkHttpClient? = defaultPluginClient

    internal fun attachPluginClient(client: OkHttpClient) {
        attachedPluginClient = client
    }
    private val ownsScope = externalScope == null
    private val scope = externalScope ?: CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val flights = mutableMapOf<FlightKey, Flight>()
    private val albumFlights = mutableMapOf<AlbumFlightKey, MutableSet<Flight>>()
    private val revalidations = mutableMapOf<CoverArtworkKey, Job>()
    private val failures = LinkedHashMap<CoverArtworkKey, FailureWindow>(16, 0.75f, true)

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
        val policy = LoadPolicy(readDisk, writeDisk, allowNetwork, readMemory, writeMemory, storageGeneration)
        val thumbnailAlbum = album.takeUnless { cacheKey.isOriginal }
        val explicitId = !thumbnailAlbum?.albumId.isNullOrBlank()
        val tags = thumbnailAlbum?.tagKeyFor(cacheKey.serverId)
        val alias = if (!explicitId && tags != null) resolveAlias(tags, policy) else null
        // Inferred IDs can only be read. A no-ID fetch must never publish bytes under an explicit ID.
        val albumKey = if (explicitId) thumbnailAlbum.keyFor(cacheKey.serverId) else tags.takeIf { alias == null }
        val group = albumKey?.let { AlbumFlightKey(it, policy) }
        val request = FlightKey(cacheKey, policy, group, (alias as? CoverArtworkAlbumAlias.Unique)?.album)
        val explicitTags = tags.takeIf { explicitId }
        if (!cacheKey.isOriginal && (readDisk || readMemory) && cachedSizes.isNotEmpty()) {
            val cached = withContext(Dispatchers.IO) {
                readCached(request, explicitTags, fetchCoverArtId)?.let { return@withContext it }
                for (size in cachedSizes) {
                    if (size <= 0) continue
                    val alternate = cacheKey.copy(sizePx = size)
                    val hit = readExactMemory(alternate, albumKey, explicitTags, policy, fetchCoverArtId)
                        ?: readExactDisk(alternate, albumKey, explicitTags, policy, fetchCoverArtId)
                    if (hit != null) return@withContext hit
                }
                null
            }
            if (cached != null) {
                if (DiagnosticsGate.isEnabled(DiagnosticsGate.BIT_ARTWORK_COVER)) CoverCacheDiagnosticsHook.recordCacheOutcome(CoverCacheDiagnosticsHook.tierForSizePx(cacheKey.sizePx), if (cached.artwork.fromMemory) { if (cached.targetKey == cacheKey) CoverCacheDiagnosticsHook.CACHE_HIT_MEMORY_EXACT else CoverCacheDiagnosticsHook.CACHE_HIT_MEMORY_FALLBACK } else CoverCacheDiagnosticsHook.CACHE_HIT_DISK, coverKey = cacheKey.stableCacheKey)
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

    private suspend fun resolveAlias(tags: CoverArtworkAlbumKey, policy: LoadPolicy): CoverArtworkAlbumAlias? {
        if (!policy.readDisk || disk == null) return memory.aliasFor(tags)
        return withContext(Dispatchers.IO) {
            synchronized(storageLock) {
                val known = memory.aliasFor(tags)
                val alias = mergeAlbumAliases(known, disk.readAlias(tags))
                if (alias != null && alias != known && policy.writeMemory && policy.generation == storageGeneration) {
                    memory.rememberAlias(tags, alias)
                }
                alias
            }
        }
    }

    private fun acquireFlight(
        request: FlightKey,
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
        request: FlightKey,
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
        readCached(request, explicitTags, fetchCoverArtId)?.let { hit ->
            if (DiagnosticsGate.isEnabled(DiagnosticsGate.BIT_ARTWORK_COVER)) CoverCacheDiagnosticsHook.recordCacheOutcome(CoverCacheDiagnosticsHook.tierForSizePx(key.sizePx), if (hit.artwork.fromMemory) CoverCacheDiagnosticsHook.CACHE_HIT_MEMORY_EXACT else CoverCacheDiagnosticsHook.CACHE_HIT_DISK, coverKey = key.stableCacheKey)
            maybeLaunchRevalidation(hit, policy, client, pluginClient, urlProvider, onRevalidatedUpdated)
            return hit.artwork
        }
        if (policy.readDisk && !key.isOriginal) {
            val legacy = readLegacy?.invoke()?.takeIf { it.size in 1..MAX_RESPONSE_BYTES }
            if (legacy != null) {
                val artwork = EncodedCoverArtwork(legacy, null, fromDisk = true)
                val meta = ArtworkValidationMeta(validatedAtEpochMs = wallClockMs())
                rememberExact(key, album, explicitTags, policy, artwork, meta, writePayload = true)
                return artwork
            }
        }
        if (!policy.allowNetwork || isCoolingDown(key)) return null

        val fetchKey = if (fetchCoverArtId == key.coverArtId) key else key.copy(coverArtId = fetchCoverArtId)
        val result = fetchCoverArtAcrossCandidates(
            key = fetchKey,
            client = client,
            pluginClient = pluginClient,
            urlProvider = urlProvider,
        ) ?: return null
        currentCoroutineContext().ensureActive()
        return when (result) {
            is Download.Success -> {
                val meta = ArtworkValidationMeta(
                    validatedAtEpochMs = wallClockMs(),
                    etag = result.etag,
                    lastModified = result.lastModified,
                )
                rememberExact(key, album, explicitTags, policy, result.artwork, meta, writePayload = true)
                synchronized(lock) { failures.remove(key) }
                if (DiagnosticsGate.isEnabled(DiagnosticsGate.BIT_ARTWORK_COVER)) CoverCacheDiagnosticsHook.recordCacheOutcome(CoverCacheDiagnosticsHook.tierForSizePx(key.sizePx), CoverCacheDiagnosticsHook.CACHE_HIT_NETWORK, coverKey = key.stableCacheKey)
                result.artwork
            }
            is Download.NotModified -> null
            is Download.Failure -> {
                if (DiagnosticsGate.isEnabled(DiagnosticsGate.BIT_ARTWORK_COVER)) CoverCacheDiagnosticsHook.recordCacheOutcome(CoverCacheDiagnosticsHook.tierForSizePx(key.sizePx), CoverCacheDiagnosticsHook.CACHE_HIT_MISS, coverKey = key.stableCacheKey)
                recordFailure(key, result)
                null
            }
        }
    }

    private fun maybeLaunchRevalidation(
        hit: CachedHit,
        policy: LoadPolicy,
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
        hit: CachedHit,
        policy: LoadPolicy,
        client: OkHttpClient,
        pluginClient: OkHttpClient?,
        urlProvider: CoverArtUrlProvider,
        onRevalidatedUpdated: (() -> Unit)?,
    ) {
        if (policy.generation != storageGeneration) return
        val key = hit.targetKey
        val sizePx = key.sizePx
        val fetchKey = if (hit.fetchCoverArtId == key.coverArtId) key else key.copy(coverArtId = hit.fetchCoverArtId)
        val result = fetchCoverArtAcrossCandidates(
            key = fetchKey,
            client = client,
            pluginClient = pluginClient,
            urlProvider = urlProvider,
            configureRequest = { requestBuilder ->
                hit.meta.etag?.takeIf { it.isNotBlank() }?.let { requestBuilder.header("If-None-Match", it) }
                hit.meta.lastModified?.takeIf { it.isNotBlank() }?.let { requestBuilder.header("If-Modified-Since", it) }
            },
        ) ?: return
        currentCoroutineContext().ensureActive()
        when (result) {
            is Download.NotModified -> {
                val updatedMeta = ArtworkValidationMeta(
                    validatedAtEpochMs = wallClockMs(),
                    etag = result.etag ?: hit.meta.etag,
                    lastModified = result.lastModified ?: hit.meta.lastModified,
                )
                synchronized(storageLock) {
                    if (policy.generation != storageGeneration) return
                    if (policy.writeMemory) {
                        putExactMetaLocked(key, updatedMeta)
                        if (sizePx != null && hit.refreshAlbum != null) {
                            refreshAlbumMetaLocked(hit.refreshAlbum, sizePx, updatedMeta, hit.backingFileName)
                        }
                    }
                    if (policy.writeDisk) {
                        try {
                            val refreshedExact = disk?.refreshValidation(
                                key = key,
                                validatedAt = updatedMeta.validatedAtEpochMs,
                                etag = updatedMeta.etag,
                                lastModified = updatedMeta.lastModified,
                            ) ?: false
                            if (!refreshedExact && hit.backingFileName != null) {
                                disk?.refreshValidationByFileName(
                                    artworkFileName = hit.backingFileName,
                                    validatedAt = updatedMeta.validatedAtEpochMs,
                                    etag = updatedMeta.etag,
                                    lastModified = updatedMeta.lastModified,
                                    fallbackServerId = key.serverId.value,
                                )
                            }
                        } catch (_: IOException) {
                            // Metadata refresh failure leaves existing cached bytes intact.
                        }
                    }
                }
                synchronized(lock) { failures.remove(key) }
            }

            is Download.Success -> {
                val updatedMeta = ArtworkValidationMeta(
                    validatedAtEpochMs = wallClockMs(),
                    etag = result.etag,
                    lastModified = result.lastModified,
                )
                var applied = false
                synchronized(storageLock) {
                    if (policy.generation != storageGeneration) return
                    if (policy.writeMemory) {
                        memory.put(key, hit.writeAlbum, result.artwork)
                        putExactMetaLocked(key, updatedMeta)
                        if (sizePx != null && hit.writeAlbum != null) {
                            memory.putAlbum(hit.writeAlbum, sizePx, result.artwork)
                            putAlbumMetaLocked(
                                album = hit.writeAlbum,
                                sizePx = sizePx,
                                meta = updatedMeta,
                                backingFileName = disk?.fileNameFor(key),
                                replaceSameSize = true,
                            )
                        }
                    }
                    if (policy.writeDisk) {
                        try {
                            disk?.write(
                                key = key,
                                bytes = result.artwork.bytes,
                                album = hit.writeAlbum,
                                validatedAtEpochMs = updatedMeta.validatedAtEpochMs,
                                etag = updatedMeta.etag,
                                lastModified = updatedMeta.lastModified,
                                replaceSameSizeAlbum = true,
                            )
                        } catch (_: IOException) {
                            // Keep existing cached bytes if disk volume cannot accept the replacement.
                        }
                    }
                    if (hit.writeAlbum != null) rememberAlias(hit.writeAlbum, hit.explicitTags, policy)
                    applied = true
                }
                synchronized(lock) { failures.remove(key) }
                if (applied) runSuspendCatching { onRevalidatedUpdated?.invoke() }
            }

            is Download.Failure -> {
                // Keep existing cached artwork untouched when offline or server fails.
                recordFailure(key, result)
            }
        }
    }

    private suspend fun fetchCoverArtAcrossCandidates(
        key: CoverArtworkKey,
        client: OkHttpClient,
        pluginClient: OkHttpClient?,
        urlProvider: CoverArtUrlProvider,
        configureRequest: (Request.Builder) -> Unit = {},
    ): Download? {
        val candidates = try {
            urlProvider.buildCoverArtCandidates(key.serverId, key.coverArtId, key.sizePx)
        } catch (e: CancellationException) {
            throw e
        } catch (_: IOException) {
            return Download.Failure(permanent = false)
        } catch (_: IllegalArgumentException) {
            return Download.Failure(permanent = true)
        }
        if (candidates.isEmpty()) return null

        val isPlugin = key.serverId.isPluginId
        val effectiveClient = if (isPlugin) (pluginClient ?: attachedPluginClient ?: client) else client
        val maxBytes = if (key.isOriginal) MAX_ORIGINAL_RESPONSE_BYTES else MAX_RESPONSE_BYTES
        var lastResult: Download = Download.Failure(permanent = false)
        for ((index, candidate) in candidates.withIndex()) {
            val startNs = System.nanoTime()
            val attempt = try {
                val requestBuilder = Request.Builder().url(candidate.url)
                if (candidate.headers.isNotEmpty()) {
                    candidate.headers.forEach { (name, value) -> requestBuilder.header(name, value) }
                }
                configureRequest(requestBuilder)
                val call = if (isPlugin) {
                    // Plugin artwork bypasses Subsonic's 4-slot request budget and TOFU TLS pinning.
                    effectiveClient.newCall(requestBuilder.build())
                } else {
                    effectiveClient.newSubsonicCall(requestBuilder.build())
                }
                call.awaitArtwork(maxBytes)
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                Download.Failure(
                    permanent = false,
                    failoverEligible = !isPlugin && urlProvider.isFailoverEligible(e),
                    cause = e,
                )
            } catch (e: IllegalArgumentException) {
                Download.Failure(permanent = true, failoverEligible = false, cause = e)
            }
            when (attempt) {
                is Download.Success, is Download.NotModified -> {
                    if (!isPlugin) {
                        val latencyMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(0L)
                        urlProvider.reportEndpointSuccess(key.serverId, candidate.endpointId, latencyMs)
                    }
                    return attempt
                }
                is Download.Failure -> {
                    lastResult = attempt
                    val cause = attempt.cause
                    if (!isPlugin && cause != null && (attempt.failoverEligible || !attempt.permanent)) {
                        urlProvider.reportEndpointFailure(key.serverId, candidate.endpointId, cause)
                    }
                    val canFailover = !isPlugin &&
                        index < candidates.lastIndex &&
                        candidate.routeMode != EndpointRouteMode.LOCK_PINNED &&
                        attempt.failoverEligible
                    if (!canFailover) return attempt
                }
            }
        }
        return lastResult
    }

    internal suspend fun awaitIdleRevalidations() {
        while (true) {
            val active = synchronized(lock) { revalidations.values.toList() }
            if (active.isEmpty()) return
            active.forEach { it.join() }
        }
    }

    private fun readCached(
        request: FlightKey,
        explicitTags: CoverArtworkAlbumKey?,
        fetchCoverArtId: String,
    ): CachedHit? {
        val key = request.key
        val policy = request.policy
        val primary = request.group?.album
        val album = request.inferredAlbum ?: primary
        readExactMemory(key, primary, explicitTags, policy, fetchCoverArtId)?.let { return it }
        val sizePx = key.sizePx ?: return readExactDisk(key, album = null, explicitTags = null, policy = policy, fetchCoverArtId = fetchCoverArtId)
        if (policy.readMemory && album != null) {
            val hit = synchronized(storageLock) {
                val artwork = memory.readAlbum(album, sizePx) ?: return@synchronized null
                val metaEntry = albumMeta[album]?.takeIf { it.sizePx >= sizePx }
                val meta = metaEntry?.meta ?: ArtworkValidationMeta(0L)
                CachedHit(
                    artwork = artwork,
                    targetKey = key,
                    fetchCoverArtId = fetchCoverArtId,
                    writeAlbum = primary,
                    refreshAlbum = album,
                    explicitTags = explicitTags,
                    meta = meta,
                    backingFileName = metaEntry?.backingFileName,
                )
            }
            if (hit != null) {
                if (explicitTags != null) rememberAlbum(album, explicitTags, policy.copy(writeDisk = false))
                return hit
            }
        }
        if (!policy.readDisk) return null
        readExactDisk(key, primary, explicitTags, policy, fetchCoverArtId)?.let { return it }
        if (album == null) return null
        val diskHit = disk?.readAlbumEntry(album, sizePx) ?: return null
        val artwork = EncodedCoverArtwork(diskHit.bytes, null, fromDisk = true)
        val meta = ArtworkValidationMeta(
            validatedAtEpochMs = diskHit.validatedAtEpochMs,
            etag = diskHit.etag,
            lastModified = diskHit.lastModified,
        )
        rememberAlbum(
            album = album,
            explicitTags = explicitTags,
            policy = policy,
            sizePx = diskHit.sizePx,
            artwork = artwork,
            meta = meta,
            backingFileName = diskHit.artworkFileName,
        )
        return CachedHit(
            artwork = artwork,
            targetKey = key,
            fetchCoverArtId = fetchCoverArtId,
            writeAlbum = primary,
            refreshAlbum = album,
            explicitTags = explicitTags,
            meta = meta,
            backingFileName = diskHit.artworkFileName,
        )
    }

    private fun readExactMemory(
        key: CoverArtworkKey,
        album: CoverArtworkAlbumKey?,
        explicitTags: CoverArtworkAlbumKey?,
        policy: LoadPolicy,
        fetchCoverArtId: String,
    ): CachedHit? {
        if (!policy.readMemory) return null
        val pair = synchronized(storageLock) {
            val artwork = memory.read(key) ?: return@synchronized null
            val meta = exactMeta[key]
                ?: (if (policy.readDisk) disk?.readMeta(key) else null)
                ?: ArtworkValidationMeta(0L)
            artwork to meta
        } ?: return null
        val (artwork, meta) = pair
        if (album != null) {
            rememberExact(key, album, explicitTags, policy.copy(writeDisk = false), artwork, meta, writePayload = false)
        }
        return CachedHit(
            artwork = artwork,
            targetKey = key,
            fetchCoverArtId = fetchCoverArtId,
            writeAlbum = album,
            refreshAlbum = album,
            explicitTags = explicitTags,
            meta = meta,
            backingFileName = disk?.fileNameFor(key),
        )
    }

    private fun readExactDisk(
        key: CoverArtworkKey,
        album: CoverArtworkAlbumKey?,
        explicitTags: CoverArtworkAlbumKey?,
        policy: LoadPolicy,
        fetchCoverArtId: String,
    ): CachedHit? {
        if (!policy.readDisk) return null
        val stored = disk?.readEntry(key) ?: return null
        val artwork = EncodedCoverArtwork(stored.bytes, null, fromDisk = true)
        val meta = ArtworkValidationMeta(
            validatedAtEpochMs = stored.validatedAtEpochMs,
            etag = stored.etag,
            lastModified = stored.lastModified,
        )
        rememberExact(
            key = key,
            album = album,
            explicitTags = explicitTags,
            policy = policy,
            artwork = artwork,
            meta = meta,
            writePayload = false,
        )
        return CachedHit(
            artwork = artwork,
            targetKey = key,
            fetchCoverArtId = fetchCoverArtId,
            writeAlbum = album,
            refreshAlbum = album,
            explicitTags = explicitTags,
            meta = meta,
            backingFileName = disk.fileNameFor(key),
        )
    }

    private fun rememberExact(
        key: CoverArtworkKey,
        album: CoverArtworkAlbumKey?,
        explicitTags: CoverArtworkAlbumKey?,
        policy: LoadPolicy,
        artwork: EncodedCoverArtwork,
        meta: ArtworkValidationMeta,
        writePayload: Boolean,
    ) {
        if (!policy.writeMemory && !policy.writeDisk) return
        synchronized(storageLock) {
            if (policy.generation != storageGeneration) return
            if (policy.writeMemory) {
                memory.put(key, album, artwork)
                putExactMetaLocked(key, meta)
                val sizePx = key.sizePx
                if (sizePx != null && album != null) {
                    putAlbumMetaLocked(
                        album = album,
                        sizePx = sizePx,
                        meta = meta,
                        backingFileName = disk?.fileNameFor(key),
                        replaceSameSize = writePayload,
                    )
                }
            }
            if (policy.writeDisk) {
                try {
                    if (writePayload) {
                        disk?.write(
                            key = key,
                            bytes = artwork.bytes,
                            album = album,
                            validatedAtEpochMs = meta.validatedAtEpochMs,
                            etag = meta.etag,
                            lastModified = meta.lastModified,
                            replaceSameSizeAlbum = true,
                        )
                    } else if (album != null) {
                        disk?.remember(key, album)
                    }
                } catch (_: IOException) {
                    // A full or unavailable cache volume does not invalidate a successful download.
                }
            }
            if (album != null) rememberAlias(album, explicitTags, policy)
        }
    }

    private fun rememberAlbum(
        album: CoverArtworkAlbumKey,
        explicitTags: CoverArtworkAlbumKey?,
        policy: LoadPolicy,
        sizePx: Int = 0,
        artwork: EncodedCoverArtwork? = null,
        meta: ArtworkValidationMeta? = null,
        backingFileName: String? = null,
    ) {
        if (!policy.writeMemory && !policy.writeDisk) return
        synchronized(storageLock) {
            if (policy.generation != storageGeneration) return
            if (policy.writeMemory && artwork != null) {
                memory.putAlbum(album, sizePx, artwork)
                if (meta != null) {
                    putAlbumMetaLocked(
                        album = album,
                        sizePx = sizePx,
                        meta = meta,
                        backingFileName = backingFileName,
                        replaceSameSize = false,
                    )
                }
            }
            rememberAlias(album, explicitTags, policy)
        }
    }

    private fun rememberAlias(album: CoverArtworkAlbumKey, explicitTags: CoverArtworkAlbumKey?, policy: LoadPolicy) {
        if (explicitTags == null) return
        if (policy.writeMemory) memory.rememberAlias(explicitTags, CoverArtworkAlbumAlias.Unique(album))
        if (policy.writeDisk) disk?.rememberAlias(explicitTags, album)
    }

    private fun putExactMetaLocked(key: CoverArtworkKey, meta: ArtworkValidationMeta) {
        exactMeta[key] = meta
        if (exactMeta.size > MAX_META_ENTRIES) exactMeta.remove(exactMeta.keys.first())
    }

    private fun putAlbumMetaLocked(
        album: CoverArtworkAlbumKey,
        sizePx: Int,
        meta: ArtworkValidationMeta,
        backingFileName: String?,
        replaceSameSize: Boolean,
    ) {
        val previous = albumMeta[album]
        if (previous != null) {
            if (previous.sizePx > sizePx) return
            if (!replaceSameSize && previous.sizePx == sizePx && previous.meta.validatedAtEpochMs > 0L) return
        }
        albumMeta[album] = AlbumValidationMeta(sizePx, meta, backingFileName)
        if (albumMeta.size > MAX_META_ENTRIES) albumMeta.remove(albumMeta.keys.first())
    }

    private fun refreshAlbumMetaLocked(
        album: CoverArtworkAlbumKey,
        minSizePx: Int,
        meta: ArtworkValidationMeta,
        backingFileName: String?,
    ) {
        val previous = albumMeta[album]
        val effectiveSize = maxOf(previous?.sizePx ?: 0, minSizePx)
        albumMeta[album] = AlbumValidationMeta(
            sizePx = effectiveSize,
            meta = meta,
            backingFileName = backingFileName ?: previous?.backingFileName,
        )
        if (albumMeta.size > MAX_META_ENTRIES) albumMeta.remove(albumMeta.keys.first())
    }

    fun diskUsedBytes(): Long = disk?.usedBytes() ?: 0L

    /** Returns cached artwork disk usage in bytes grouped by [ServerId]. */
    fun getUsageByServer(): Map<ServerId, Long> = synchronized(storageLock) {
        disk?.usageByServer().orEmpty()
    }

    /**
     * Clears in-memory and on-disk artwork entries owned by [serverId] without disturbing other
     * servers. Returns total freed disk bytes.
     */
    fun clearForServer(serverId: ServerId): Long {
        if (serverId.isLocalFolderId) return 0L
        val freed = synchronized(storageLock) {
            storageGeneration++
            memory.clearServer(serverId)
            exactMeta.keys.removeIf { it.serverId == serverId }
            albumMeta.keys.removeIf { it.serverId == serverId }
            disk?.clearForServer(serverId) ?: 0L
        }
        synchronized(lock) {
            failures.keys.removeIf { it.serverId == serverId }
        }
        return freed
    }

    fun trimDisk(quotaMb: Int) {
        disk?.trim(CoverArtworkStorage.remoteQuotaBytes(quotaMb))
    }

    fun clearDisk() = synchronized(storageLock) {
        storageGeneration++
        memory.clear()
        exactMeta.clear()
        albumMeta.clear()
        disk?.trim(0L)
    }

    /**
     * Evicts or trims in-memory encoded artwork bytes in response to [android.content.ComponentCallbacks2]
     * memory pressure while keeping the on-disk artwork cache completely intact.
     */
    fun trimMemory(level: Int) = synchronized(storageLock) {
        memory.trimMemory(level)
    }

    internal fun memoryEntryCountForTest(): Int = synchronized(storageLock) { memory.entryCount() }

    internal fun memoryBytesForTest(): Int = synchronized(storageLock) { memory.usedBytes() }

    private fun isCoolingDown(key: CoverArtworkKey): Boolean = synchronized(lock) {
        val previous = failures[key] ?: return@synchronized false
        val now = nowMs()
        if (now - previous.retryAtMs > PERMANENT_COOLDOWN_MS) failures.remove(key)
        now < previous.retryAtMs
    }

    private fun recordFailure(key: CoverArtworkKey, failure: Download.Failure) = synchronized(lock) {
        val attempts = if (failure.permanent) 0 else ((failures[key]?.transientAttempts ?: 0) + 1).coerceAtMost(6)
        val baseMs = minOf(TRANSIENT_MAX_MS, 1_000L shl (attempts - 1).coerceAtLeast(0))
        val delayMs = if (failure.permanent) {
            PERMANENT_COOLDOWN_MS
        } else {
            maxOf((baseMs + jitterMs(baseMs)).coerceAtMost(TRANSIENT_MAX_MS), failure.retryAfterMs)
        }
        failures[key] = FailureWindow(retryAtMs = nowMs() + delayMs, transientAttempts = attempts)
        while (failures.size > MAX_FAILURE_ENTRIES) failures.remove(failures.keys.first())
    }

    private data class LoadPolicy(
        val readDisk: Boolean,
        val writeDisk: Boolean,
        val allowNetwork: Boolean,
        val readMemory: Boolean,
        val writeMemory: Boolean,
        val generation: Long,
    )

    private data class CachedHit(
        val artwork: EncodedCoverArtwork,
        val targetKey: CoverArtworkKey,
        val fetchCoverArtId: String,
        val writeAlbum: CoverArtworkAlbumKey?,
        val refreshAlbum: CoverArtworkAlbumKey?,
        val explicitTags: CoverArtworkAlbumKey?,
        val meta: ArtworkValidationMeta,
        val backingFileName: String? = null,
    )

    private data class AlbumValidationMeta(
        val sizePx: Int,
        val meta: ArtworkValidationMeta,
        val backingFileName: String? = null,
    )

    private data class FlightKey(
        val key: CoverArtworkKey,
        val policy: LoadPolicy,
        val group: AlbumFlightKey?,
        val inferredAlbum: CoverArtworkAlbumKey?,
    )

    private data class AlbumFlightKey(val album: CoverArtworkAlbumKey, val policy: LoadPolicy)

    private class Flight(val request: FlightKey) {
        var waiters = 1
        lateinit var result: Deferred<EncodedCoverArtwork?>
    }

    private data class FailureWindow(val retryAtMs: Long, val transientAttempts: Int)

    companion object {
        const val DETAIL_SIZE_PX = 640
        const val MAX_RESPONSE_BYTES = 4 * 1024 * 1024
        // A 3072px RGBA PNG can encode to slightly more than its 36 MiB of raw pixels.
        internal const val MAX_ORIGINAL_RESPONSE_BYTES = 40 * 1024 * 1024
        internal const val PERMANENT_COOLDOWN_MS = 5 * 60 * 1_000L
        private const val TRANSIENT_MAX_MS = 30_000L
        private const val MAX_FAILURE_ENTRIES = 1024
        private const val MAX_META_ENTRIES = 256
        private val caches = mutableMapOf<java.io.File, CoverArtworkCache>()

        private val withoutDisk = CoverArtworkCache(disk = null)

        /** Creates an isolated in-memory [CoverArtworkCache] without disk backing (primarily for tests). */
        fun inMemory(): CoverArtworkCache = CoverArtworkCache(disk = null)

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

private sealed interface Download {
    class Success(
        val artwork: EncodedCoverArtwork,
        val etag: String? = null,
        val lastModified: String? = null,
    ) : Download

    class NotModified(
        val etag: String? = null,
        val lastModified: String? = null,
    ) : Download

    class Failure(
        val permanent: Boolean,
        val retryAfterMs: Long = 0,
        val failoverEligible: Boolean = false,
        val cause: Throwable? = null,
    ) : Download
}

private suspend fun Call.awaitArtwork(maxBytes: Int): Download = suspendCancellableCoroutine { continuation ->
    continuation.invokeOnCancellation { cancel() }
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            val isSsl = generateSequence<Throwable>(e) { it.cause }.any { it is SSLException }
            continuation.resume(
                Download.Failure(
                    permanent = false,
                    failoverEligible = !isSsl,
                    cause = e,
                ),
            )
        }

        override fun onResponse(call: Call, response: Response) {
            // Consume and close the body before returning the dispatcher slot. Cancellation calls
            // Call.cancel() while this callback is blocked reading headers or body bytes.
            val result = try {
                response.use { it.readArtwork(maxBytes.toLong()) }
            } catch (e: IOException) {
                val isSsl = generateSequence<Throwable>(e) { it.cause }.any { it is SSLException }
                Download.Failure(
                    permanent = false,
                    failoverEligible = !isSsl,
                    cause = e,
                )
            }
            continuation.resume(result)
        }
    })
}

private fun Response.readArtwork(max: Long): Download {
    val etag = header("ETag")?.trim()?.takeIf { it.isNotEmpty() }
    val lastModified = header("Last-Modified")?.trim()?.takeIf { it.isNotEmpty() }
    if (code == 304) {
        return Download.NotModified(etag = etag, lastModified = lastModified)
    }
    if (!isSuccessful) {
        val permanent = code in 400..499 && code !in setOf(408, 425, 429)
        val retryAfterMs = header("Retry-After")?.trim()?.toLongOrNull()?.coerceIn(0, 300)?.times(1_000) ?: 0L
        val failoverEligible = retryAfterMs == 0L && code in 502..504
        return Download.Failure(
            permanent = permanent,
            retryAfterMs = retryAfterMs,
            failoverEligible = failoverEligible,
            cause = IOException("HTTP $code $message".trim()),
        )
    }
    val mime = body.contentType()?.let { "${it.type}/${it.subtype}" }
    if (mime?.contains("json") == true || mime?.contains("xml") == true || mime == "text/html" ||
        body.contentLength() > max
    ) return Download.Failure(permanent = true)

    val bytes = Buffer()
    val source = body.source()
    while (bytes.size <= max) {
        val read = source.read(bytes, minOf(8192L, max + 1 - bytes.size))
        if (read == -1L) break
    }
    if (bytes.size == 0L || bytes.size > max) return Download.Failure(permanent = true)
    val payload = bytes.readByteArray()
    val prefix = payload.decodeToString(endIndex = minOf(payload.size, 32)).trimStart('\uFEFF', ' ', '\t', '\r', '\n')
    if (prefix.startsWith('<') || prefix.startsWith('{') || prefix.startsWith('[')) {
        return Download.Failure(permanent = true)
    }
    return Download.Success(
        artwork = EncodedCoverArtwork(payload, mime, fromDisk = false),
        etag = etag,
        lastModified = lastModified,
    )
}
