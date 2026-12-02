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
)

/** App-wide remote cover repository, independent of Coil and bitmap decoding. */
class CoverArtworkCache internal constructor(
    private val disk: CoverArtworkDiskStore?,
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000L },
    private val jitterMs: (Long) -> Long = { delayMs -> Random.nextLong(delayMs / 4 + 1) },
) {
    private val lock = Any()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val flights = mutableMapOf<FlightKey, Flight>()
    private val failures = LinkedHashMap<CoverArtworkKey, FailureWindow>(16, 0.75f, true)

    /**
     * Only the primary size may go to the network. [cachedSizes] can satisfy a request from disk
     * at other acceptable sizes without warming those sizes on a miss.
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
    ): EncodedCoverArtwork? {
        if (key.serverId.isLocalFolderId || key.coverArtId.isBlank() || key.sizePx <= 0) return null
        currentCoroutineContext().ensureActive()
        if (readDisk && cachedSizes.isNotEmpty()) {
            val cached = withContext(Dispatchers.IO) {
                readDisk(key)?.let { return@withContext it }
                for (size in cachedSizes) {
                    readDisk(key.copy(sizePx = size))?.let { return@withContext it }
                }
                null
            }
            if (cached != null) return cached
        }
        val flightKey = FlightKey(key, readDisk, writeDisk, allowNetwork)
        val flight = synchronized(lock) {
            val existing = flights[flightKey]
            if (existing != null) {
                existing.waiters++
                existing
            } else {
                val created = Flight()
                created.result = scope.async(start = CoroutineStart.LAZY) {
                    try {
                        loadOnce(flightKey, client, urlProvider, readLegacy)
                    } finally {
                        synchronized(lock) { flights.remove(flightKey, created) }
                    }
                }
                flights[flightKey] = created
                created
            }
        }
        return try {
            flight.result.await()
        } finally {
            synchronized(lock) {
                if (--flight.waiters == 0 && flights.remove(flightKey, flight)) {
                    flight.result.cancel()
                }
            }
        }
    }

    private suspend fun loadOnce(
        request: FlightKey,
        client: OkHttpClient,
        urlProvider: CoverArtUrlProvider,
        readLegacy: (() -> ByteArray?)?,
    ): EncodedCoverArtwork? {
        val key = request.key
        if (request.readDisk) {
            readDisk(key)?.let { return it }
            val legacy = readLegacy?.invoke()?.takeIf { it.size in 1..MAX_RESPONSE_BYTES }
            if (legacy != null) {
                if (request.writeDisk) writeDisk(key, legacy)
                return EncodedCoverArtwork(legacy, null, fromDisk = true)
            }
        }
        if (!request.allowNetwork || isCoolingDown(key)) return null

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
                if (request.writeDisk) writeDisk(key, result.artwork.bytes)
                synchronized(lock) { failures.remove(key) }
                result.artwork
            }
            is Download.Failure -> {
                recordFailure(key, result)
                null
            }
        }
    }

    private fun readDisk(key: CoverArtworkKey): EncodedCoverArtwork? =
        disk?.read(key)?.let { EncodedCoverArtwork(it, null, fromDisk = true) }

    private fun writeDisk(key: CoverArtworkKey, bytes: ByteArray) {
        try {
            disk?.write(key, bytes)
        } catch (_: IOException) {
            // A full or unavailable cache volume does not invalidate a successful download.
        }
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

    private data class FlightKey(
        val key: CoverArtworkKey,
        val readDisk: Boolean,
        val writeDisk: Boolean,
        val allowNetwork: Boolean,
    )

    private class Flight {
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
            forContext(context).disk?.trim(0L)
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
