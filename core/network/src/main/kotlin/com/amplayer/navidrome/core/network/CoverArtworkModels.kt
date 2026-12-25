package com.amplayer.navidrome.core.network

import com.amplayer.navidrome.core.common.diagnostics.DiagnosticsGate
import com.amplayer.navidrome.core.model.EndpointRouteMode
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.network.diagnostics.CoverCacheDiagnosticsHook
import java.io.IOException
import javax.net.ssl.SSLException
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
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

internal sealed interface CoverArtworkDownload {
    class Success(
        val artwork: EncodedCoverArtwork,
        val etag: String? = null,
        val lastModified: String? = null,
    ) : CoverArtworkDownload

    class NotModified(
        val etag: String? = null,
        val lastModified: String? = null,
    ) : CoverArtworkDownload

    class Failure(
        val permanent: Boolean,
        val retryAfterMs: Long = 0,
        val failoverEligible: Boolean = false,
        val cause: Throwable? = null,
    ) : CoverArtworkDownload
}

internal suspend fun fetchCoverArtAcrossCandidates(
    key: CoverArtworkKey,
    client: OkHttpClient,
    pluginClient: OkHttpClient?,
    attachedPluginClient: OkHttpClient?,
    urlProvider: CoverArtUrlProvider,
    configureRequest: (Request.Builder) -> Unit = {},
): CoverArtworkDownload? {
    val candidates = try {
        urlProvider.buildCoverArtCandidates(key.serverId, key.coverArtId, key.sizePx)
    } catch (e: CancellationException) {
        throw e
    } catch (_: IOException) {
        return CoverArtworkDownload.Failure(permanent = false)
    } catch (_: IllegalArgumentException) {
        return CoverArtworkDownload.Failure(permanent = true)
    }
    if (candidates.isEmpty()) return null

    val isPlugin = key.serverId.isPluginId
    val effectiveClient = if (isPlugin) (pluginClient ?: attachedPluginClient ?: client) else client
    val maxBytes = if (key.isOriginal) {
        CoverArtworkCache.MAX_ORIGINAL_RESPONSE_BYTES
    } else {
        CoverArtworkCache.MAX_RESPONSE_BYTES
    }
    var lastResult: CoverArtworkDownload = CoverArtworkDownload.Failure(permanent = false)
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
            call.awaitCoverArtwork(maxBytes)
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            CoverArtworkDownload.Failure(
                permanent = false,
                failoverEligible = !isPlugin && urlProvider.isFailoverEligible(e),
                cause = e,
            )
        } catch (e: IllegalArgumentException) {
            CoverArtworkDownload.Failure(permanent = true, failoverEligible = false, cause = e)
        }
        when (attempt) {
            is CoverArtworkDownload.Success, is CoverArtworkDownload.NotModified -> {
                if (!isPlugin) {
                    val latencyMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(0L)
                    urlProvider.reportEndpointSuccess(key.serverId, candidate.endpointId, latencyMs)
                }
                return attempt
            }
            is CoverArtworkDownload.Failure -> {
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

internal suspend fun Call.awaitCoverArtwork(maxBytes: Int): CoverArtworkDownload =
    suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { cancel() }
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                val isSsl = generateSequence<Throwable>(e) { it.cause }.any { it is SSLException }
                continuation.resume(
                    CoverArtworkDownload.Failure(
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
                    response.use { it.readCoverArtwork(maxBytes.toLong()) }
                } catch (e: IOException) {
                    val isSsl = generateSequence<Throwable>(e) { it.cause }.any { it is SSLException }
                    CoverArtworkDownload.Failure(
                        permanent = false,
                        failoverEligible = !isSsl,
                        cause = e,
                    )
                }
                continuation.resume(result)
            }
        })
    }

private fun Response.readCoverArtwork(max: Long): CoverArtworkDownload {
    val etag = header("ETag")?.trim()?.takeIf { it.isNotEmpty() }
    val lastModified = header("Last-Modified")?.trim()?.takeIf { it.isNotEmpty() }
    if (code == 304) {
        return CoverArtworkDownload.NotModified(etag = etag, lastModified = lastModified)
    }
    if (!isSuccessful) {
        val permanent = code in 400..499 && code !in setOf(408, 425, 429)
        val retryAfterMs = header("Retry-After")?.trim()?.toLongOrNull()?.coerceIn(0, 300)?.times(1_000) ?: 0L
        val failoverEligible = retryAfterMs == 0L && code in 502..504
        return CoverArtworkDownload.Failure(
            permanent = permanent,
            retryAfterMs = retryAfterMs,
            failoverEligible = failoverEligible,
            cause = IOException("HTTP $code $message".trim()),
        )
    }
    val mime = body.contentType()?.let { "${it.type}/${it.subtype}" }
    if (mime?.contains("json") == true || mime?.contains("xml") == true || mime == "text/html" ||
        body.contentLength() > max
    ) return CoverArtworkDownload.Failure(permanent = true)

    val bytes = Buffer()
    val source = body.source()
    while (bytes.size <= max) {
        val read = source.read(bytes, minOf(8192L, max + 1 - bytes.size))
        if (read == -1L) break
    }
    if (bytes.size == 0L || bytes.size > max) return CoverArtworkDownload.Failure(permanent = true)
    val payload = bytes.readByteArray()
    val prefix = payload.decodeToString(endIndex = minOf(payload.size, 32)).trimStart('\uFEFF', ' ', '\t', '\r', '\n')
    if (prefix.startsWith('<') || prefix.startsWith('{') || prefix.startsWith('[')) {
        return CoverArtworkDownload.Failure(permanent = true)
    }
    return CoverArtworkDownload.Success(
        artwork = EncodedCoverArtwork(payload, mime, fromDisk = false),
        etag = etag,
        lastModified = lastModified,
    )
}

/**
 * Bounded per-key failure cooldown tracker (exponential transient backoff + fixed permanent window).
 */
internal class CoverArtworkFailureTracker(
    private val nowMs: () -> Long,
    private val jitterMs: (Long) -> Long,
) {
    private data class FailureWindow(val retryAtMs: Long, val transientAttempts: Int)

    private val failures = LinkedHashMap<CoverArtworkKey, FailureWindow>(16, 0.75f, true)

    fun isCoolingDown(key: CoverArtworkKey): Boolean {
        val previous = failures[key] ?: return false
        val now = nowMs()
        if (now - previous.retryAtMs > CoverArtworkCache.PERMANENT_COOLDOWN_MS) failures.remove(key)
        return now < previous.retryAtMs
    }

    fun record(key: CoverArtworkKey, failure: CoverArtworkDownload.Failure) {
        val attempts = if (failure.permanent) 0 else ((failures[key]?.transientAttempts ?: 0) + 1).coerceAtMost(6)
        val baseMs = minOf(TRANSIENT_MAX_MS, 1_000L shl (attempts - 1).coerceAtLeast(0))
        val delayMs = if (failure.permanent) {
            CoverArtworkCache.PERMANENT_COOLDOWN_MS
        } else {
            maxOf((baseMs + jitterMs(baseMs)).coerceAtMost(TRANSIENT_MAX_MS), failure.retryAfterMs)
        }
        failures[key] = FailureWindow(retryAtMs = nowMs() + delayMs, transientAttempts = attempts)
        while (failures.size > MAX_FAILURE_ENTRIES) failures.remove(failures.keys.first())
    }

    fun remove(key: CoverArtworkKey) {
        failures.remove(key)
    }

    fun removeServer(serverId: ServerId) {
        failures.keys.removeIf { it.serverId == serverId }
    }

    private companion object {
        const val TRANSIENT_MAX_MS = 30_000L
        const val MAX_FAILURE_ENTRIES = 1024
    }
}

internal fun recordCoverCacheOutcome(key: CoverArtworkKey, outcome: String) {
    if (!DiagnosticsGate.isEnabled(DiagnosticsGate.BIT_ARTWORK_COVER)) return
    CoverCacheDiagnosticsHook.recordCacheOutcome(
        tier = CoverCacheDiagnosticsHook.tierForSizePx(key.sizePx),
        cacheHit = outcome,
        coverKey = key.stableCacheKey,
    )
}

internal fun recordCoverCacheHitDiagnostic(cacheKey: CoverArtworkKey, cached: CoverCachedHit) {
    val outcome = when {
        !cached.artwork.fromMemory -> CoverCacheDiagnosticsHook.CACHE_HIT_DISK
        cached.targetKey == cacheKey -> CoverCacheDiagnosticsHook.CACHE_HIT_MEMORY_EXACT
        else -> CoverCacheDiagnosticsHook.CACHE_HIT_MEMORY_FALLBACK
    }
    recordCoverCacheOutcome(cacheKey, outcome)
}


