package com.amplayer.navidrome.core.subsonic

import android.content.Context
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.subsonic.network.newSubsonicCall
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.random.Random
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okio.Buffer

/** A request identity independent of endpoint choice, credentials, and authentication salt. */
data class CoverArtworkKey(val serverId: ServerId, val coverArtId: String, val sizePx: Int) {
    val stableCacheKey: String get() = "cover:${serverId.value}:$coverArtId:$sizePx"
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
) {
    private val lock = Any()
    private val storageLock = Any()
    private val memory = CoverArtworkMemoryStore()
    @Volatile private var storageGeneration = 0L
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val flights = mutableMapOf<FlightKey, Flight>()
    private val albumFlights = mutableMapOf<AlbumFlightKey, MutableSet<Flight>>()
    private val failures = LinkedHashMap<CoverArtworkKey, FailureWindow>(16, 0.75f, true)

    /**
     * [album] enables reuse across cover IDs when the cached or in-flight tier is large enough.
     * [cachedSizes] also allows the caller to look up its own cover ID at specific alternate sizes.
     * Memory policy defaults to the corresponding disk policy for callers with one cache policy.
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
    ): EncodedCoverArtwork? {
        if (key.serverId.isLocalFolderId || key.coverArtId.isBlank() ||
            key.coverArtId.startsWith("local-art:") || key.sizePx <= 0
        ) return null
        currentCoroutineContext().ensureActive()
        val policy = LoadPolicy(readDisk, writeDisk, allowNetwork, readMemory, writeMemory, storageGeneration)
        val explicitId = !album?.albumId.isNullOrBlank()
        val tags = album?.tagKeyFor(key.serverId)
        val alias = if (!explicitId && tags != null) resolveAlias(tags, policy) else null
        // Inferred IDs can only be read. A no-ID fetch must never publish bytes under an explicit ID.
        val albumKey = if (explicitId) album.keyFor(key.serverId) else tags.takeIf { alias == null }
        val group = albumKey?.let { AlbumFlightKey(it, policy) }
        val request = FlightKey(key, policy, group, (alias as? CoverArtworkAlbumAlias.Unique)?.album)
        val explicitTags = tags.takeIf { explicitId }
        if ((readDisk || readMemory) && cachedSizes.isNotEmpty()) {
            val cached = withContext(Dispatchers.IO) {
                readCached(request, explicitTags)?.let { return@withContext it }
                for (size in cachedSizes) {
                    val alternate = key.copy(sizePx = size)
                    val hit = readExactMemory(alternate, albumKey, explicitTags, policy)
                        ?: readExactDisk(alternate, albumKey, explicitTags, policy)
                    if (hit != null) return@withContext hit
                }
                null
            }
            if (cached != null) return cached
        }
        val flight = acquireFlight(request, client, urlProvider, readLegacy, explicitTags, joinAlbum = true)
        val result = awaitFlight(flight)
        if (result != null || flight.request == request) return result
        // A missing or unavailable cover ID must not suppress a different ID's own request.
        return awaitFlight(acquireFlight(request, client, urlProvider, readLegacy, explicitTags, joinAlbum = false))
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
        client: OkHttpClient,
        urlProvider: CoverArtUrlProvider,
        readLegacy: (() -> ByteArray?)?,
        explicitTags: CoverArtworkAlbumKey?,
        joinAlbum: Boolean,
    ): Flight = synchronized(lock) {
        val group = request.group
        val existing = flights[request] ?: if (joinAlbum && group != null) {
            albumFlights[group]?.asSequence()?.filter { it.request.key.sizePx >= request.key.sizePx }
                ?.minByOrNull { it.request.key.sizePx }
        } else null
        if (existing != null) {
            existing.waiters++
            return@synchronized existing
        }
        val created = Flight(request)
        created.result = scope.async(start = CoroutineStart.LAZY) {
            try {
                loadOnce(request, client, urlProvider, readLegacy, explicitTags)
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
        client: OkHttpClient,
        urlProvider: CoverArtUrlProvider,
        readLegacy: (() -> ByteArray?)?,
        explicitTags: CoverArtworkAlbumKey?,
    ): EncodedCoverArtwork? {
        val key = request.key
        val policy = request.policy
        val album = request.group?.album
        readCached(request, explicitTags)?.let { return it }
        if (policy.readDisk) {
            val legacy = readLegacy?.invoke()?.takeIf { it.size in 1..MAX_RESPONSE_BYTES }
            if (legacy != null) {
                val artwork = EncodedCoverArtwork(legacy, null, fromDisk = true)
                rememberExact(key, album, explicitTags, policy, artwork, writePayload = true)
                return artwork
            }
        }
        if (!policy.allowNetwork || isCoolingDown(key)) return null

        val result = try {
            val url = urlProvider.buildCoverArtUrl(key.serverId, key.coverArtId, key.sizePx) ?: return null
            client.newSubsonicCall(Request.Builder().url(url).build()).awaitArtwork()
        } catch (e: CancellationException) {
            throw e
        } catch (_: IOException) {
            Download.Failure(permanent = false)
        } catch (_: IllegalArgumentException) {
            Download.Failure(permanent = true)
        }
        currentCoroutineContext().ensureActive()
        return when (result) {
            is Download.Success -> {
                rememberExact(key, album, explicitTags, policy, result.artwork, writePayload = true)
                synchronized(lock) { failures.remove(key) }
                result.artwork
            }
            is Download.Failure -> {
                recordFailure(key, result)
                null
            }
        }
    }

    private fun readCached(request: FlightKey, explicitTags: CoverArtworkAlbumKey?): EncodedCoverArtwork? {
        val key = request.key
        val policy = request.policy
        val primary = request.group?.album
        val album = request.inferredAlbum ?: primary
        readExactMemory(key, primary, explicitTags, policy)?.let { return it }
        if (policy.readMemory && album != null) memory.readAlbum(album, key.sizePx)?.let {
            if (explicitTags != null) rememberAlbum(album, explicitTags, policy.copy(writeDisk = false))
            return it
        }
        if (!policy.readDisk) return null
        readExactDisk(key, primary, explicitTags, policy)?.let { return it }
        if (album == null) return null
        val hit = disk?.readAlbum(album, key.sizePx) ?: return null
        val artwork = EncodedCoverArtwork(hit.bytes, null, fromDisk = true)
        rememberAlbum(album, explicitTags, policy, hit.sizePx, artwork)
        return artwork
    }

    private fun readExactMemory(
        key: CoverArtworkKey,
        album: CoverArtworkAlbumKey?,
        explicitTags: CoverArtworkAlbumKey?,
        policy: LoadPolicy,
    ): EncodedCoverArtwork? {
        if (!policy.readMemory) return null
        val artwork = memory.read(key) ?: return null
        if (album != null) rememberExact(key, album, explicitTags, policy.copy(writeDisk = false), artwork, writePayload = false)
        return artwork
    }

    private fun readExactDisk(
        key: CoverArtworkKey,
        album: CoverArtworkAlbumKey?,
        explicitTags: CoverArtworkAlbumKey?,
        policy: LoadPolicy,
    ): EncodedCoverArtwork? {
        if (!policy.readDisk) return null
        val bytes = disk?.read(key) ?: return null
        val artwork = EncodedCoverArtwork(bytes, null, fromDisk = true)
        rememberExact(key, album, explicitTags, policy, artwork, writePayload = false)
        return artwork
    }

    private fun rememberExact(
        key: CoverArtworkKey,
        album: CoverArtworkAlbumKey?,
        explicitTags: CoverArtworkAlbumKey?,
        policy: LoadPolicy,
        artwork: EncodedCoverArtwork,
        writePayload: Boolean,
    ) {
        if (!policy.writeMemory && !policy.writeDisk) return
        synchronized(storageLock) {
            if (policy.generation != storageGeneration) return
            if (policy.writeMemory) memory.put(key, album, artwork)
            if (policy.writeDisk) {
                try {
                    if (writePayload) disk?.write(key, artwork.bytes, album)
                    else if (album != null) disk?.remember(key, album)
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
    ) {
        if (!policy.writeMemory && !policy.writeDisk) return
        synchronized(storageLock) {
            if (policy.generation != storageGeneration) return
            if (policy.writeMemory && artwork != null) memory.putAlbum(album, sizePx, artwork)
            rememberAlias(album, explicitTags, policy)
        }
    }

    private fun rememberAlias(album: CoverArtworkAlbumKey, explicitTags: CoverArtworkAlbumKey?, policy: LoadPolicy) {
        if (explicitTags == null) return
        if (policy.writeMemory) memory.rememberAlias(explicitTags, CoverArtworkAlbumAlias.Unique(album))
        if (policy.writeDisk) disk?.rememberAlias(explicitTags, album)
    }

    internal fun clearDisk() = synchronized(storageLock) {
        storageGeneration++
        memory.clear()
        disk?.trim(0L)
    }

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
        internal const val PERMANENT_COOLDOWN_MS = 5 * 60 * 1_000L
        private const val TRANSIENT_MAX_MS = 30_000L
        private const val MAX_FAILURE_ENTRIES = 1024
        private val caches = mutableMapOf<java.io.File, CoverArtworkCache>()

        private val withoutDisk = CoverArtworkCache(disk = null)

        @Synchronized
        fun forContext(context: Context?): CoverArtworkCache {
            if (context == null) return withoutDisk
            val app = context.applicationContext ?: context
            val directory = CoverArtworkStorage.remoteDirectory(app)
            return caches.getOrPut(directory) {
                CoverArtworkCache(CoverArtworkDiskStore(directory) {
                    CoverArtworkStorage.remoteQuotaBytes(CoverArtworkStorage.readQuotaMb(app))
                })
            }
        }

        fun diskUsedBytes(context: Context): Long = forContext(context).disk?.usedBytes() ?: 0L

        fun trimDisk(context: Context, quotaMb: Int) {
            forContext(context).disk?.trim(CoverArtworkStorage.remoteQuotaBytes(quotaMb))
        }

        fun clearDisk(context: Context) {
            forContext(context).clearDisk()
        }
    }
}

private sealed interface Download {
    class Success(val artwork: EncodedCoverArtwork) : Download
    class Failure(val permanent: Boolean, val retryAfterMs: Long = 0) : Download
}

private suspend fun Call.awaitArtwork(): Download = suspendCancellableCoroutine { continuation ->
    continuation.invokeOnCancellation { cancel() }
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            continuation.resume(Download.Failure(permanent = false))
        }

        override fun onResponse(call: Call, response: Response) {
            // Consume and close the body before returning the dispatcher slot. Cancellation calls
            // Call.cancel() while this callback is blocked reading headers or body bytes.
            val result = try {
                response.use { it.readArtwork() }
            } catch (_: IOException) {
                Download.Failure(permanent = false)
            }
            continuation.resume(result)
        }
    })
}

private fun Response.readArtwork(): Download {
    val max = CoverArtworkCache.MAX_RESPONSE_BYTES.toLong()
    if (!isSuccessful) {
        val permanent = code in 400..499 && code !in setOf(408, 425, 429)
        val retryAfterMs = header("Retry-After")?.trim()?.toLongOrNull()?.coerceIn(0, 300)?.times(1_000) ?: 0L
        return Download.Failure(permanent, retryAfterMs)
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
    return Download.Success(EncodedCoverArtwork(payload, mime, fromDisk = false))
}
