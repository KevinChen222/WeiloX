package com.amplayer.navidrome.core.playback.cache

import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.source.PluginOutboundUrlGuard
import com.amplayer.navidrome.core.source.ResolvedStreamMedia
import com.amplayer.navidrome.core.source.StreamMediaFormat
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URI
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request

/** Result summary of a single memory-only adaptive pre-warm execution. */
internal data class AdaptivePrewarmResult(
    val format: StreamMediaFormat,
    val cachedItemCount: Int,
    val cachedBytes: Long,
    val elapsedMs: Long,
    val skippedDiskCachedCount: Int = 0,
    val widevinePsshBytes: ByteArray? = null,
)

/**
 * Strictly in-memory next-track pre-warmer for adaptive (`HLS` / `DASH`) and DRM plugin streams.
 *
 * Uses `@PluginOkHttpClient` so every outbound manifest and segment fetch enforces
 * [PluginOutboundUrlGuard], `LoopbackBypassProxySelector`, `X-WeiloX-Internal-Server-Id`, and
 * cross-origin sensitive header stripping (`Cookie`, `Authorization`, `Proxy-Authorization`)
 * identically to `PluginDirectSegmentDataSource`.
 *
 * When [encryptedSegmentCacheController] already holds an encrypted HLS `#EXT-X-MAP` or media
 * segment on disk, skips the redundant network fetch while still warming the fresh `.m3u8`
 * playlist in RAM. Writes ZERO bytes to disk (`SimpleCache` or filesystem).
 */
@UnstableApi
internal class AdaptiveNextTrackPrewarmer(
    private val pluginOkHttpClient: OkHttpClient,
    private val prefetchCache: InMemoryAdaptivePrefetchCache,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val nowMs: () -> Long = { System.currentTimeMillis() },
    private val maxBudgetBytes: Long = InMemoryAdaptivePrefetchCache.DEFAULT_MAX_TOTAL_BYTES,
    private val maxTtlMs: Long = InMemoryAdaptivePrefetchCache.DEFAULT_MAX_TTL_MS,
    private val targetDurationSeconds: Double = HlsPrefetchPlanner.DEFAULT_TARGET_DURATION_SECONDS,
    private val maxSegments: Int = HlsPrefetchPlanner.DEFAULT_MAX_SEGMENTS,
    private val encryptedSegmentCacheController: EncryptedSegmentCacheController? = null,
    private val diagnosticsLogger: (String) -> Unit = { message ->
        runCatching { Log.i(TAG, message) }
    },
) {

    fun isAlreadyPrewarmed(request: PlaybackStreamRequest): Boolean =
        prefetchCache.hasEntriesFor(
            serverId = request.serverId,
            songId = request.songId,
            qualityTier = request.effectiveQualityTier,
        )

    fun clearPrefetchCache(serverId: ServerId? = null) {
        prefetchCache.invalidateServer(serverId)
    }

    suspend fun prewarm(
        request: PlaybackStreamRequest,
        resolved: ResolvedStreamMedia,
        onCancelHandle: (cancelAction: () -> Unit) -> Unit = {},
    ): AdaptivePrewarmResult {
        val startedMs = nowMs()
        val format = resolved.effectiveStreamFormat
        if (resolved.isPreview || resolved.isSabr) {
            return AdaptivePrewarmResult(format = format, cachedItemCount = 0, cachedBytes = 0L, elapsedMs = 0L)
        }

        val effectiveExpiryMs = minOf(
            resolved.expiresAtMs ?: (startedMs + maxTtlMs),
            startedMs + maxTtlMs,
        )
        if (effectiveExpiryMs <= startedMs || resolved.isExpiredAt(startedMs)) {
            return AdaptivePrewarmResult(format = format, cachedItemCount = 0, cachedBytes = 0L, elapsedMs = 0L)
        }

        if (resolved.drm != null) {
            encryptedSegmentCacheController?.recordPrewarmAttempt()
        }

        val trackKey = InMemoryAdaptivePrefetchCache.TrackKey(
            serverId = request.serverId,
            songId = request.songId,
            qualityTier = request.effectiveQualityTier,
        )
        val manifestOrigin = parseOriginKey(resolved.uri)
        val canceled = AtomicBoolean(false)
        val activeCall = AtomicReference<Call?>(null)

        onCancelHandle {
            canceled.set(true)
            activeCall.getAndSet(null)?.cancel()
        }

        var remainingBudget = maxBudgetBytes.coerceAtLeast(0L)
        var cachedCount = 0
        var cachedBytes = 0L
        var skippedDiskCount = 0
        var widevinePssh: ByteArray? = null

        try {
            when (format) {
                StreamMediaFormat.HLS -> {
                    val readBuffer = ByteArray(READ_BUFFER_BYTES)
                    val masterCap = minOf(remainingBudget, MAX_MANIFEST_BYTES)
                    val firstFetch = fetchIntoMemory(
                        serverId = request.serverId,
                        targetUrl = resolved.uri,
                        manifestOrigin = manifestOrigin,
                        resolvedHeaders = resolved.headers,
                        byteRange = null,
                        maxBytes = masterCap,
                        canceled = canceled,
                        activeCall = activeCall,
                        readBuffer = readBuffer,
                    ) ?: return finishAndLog(format, cachedCount, cachedBytes, startedMs, skippedDiskCount, widevinePssh)

                    if (!storeEntry(trackKey, resolved.uri, firstFetch, effectiveExpiryMs)) {
                        return finishAndLog(format, cachedCount, cachedBytes, startedMs, skippedDiskCount, widevinePssh)
                    }
                    cachedCount++
                    cachedBytes += firstFetch.bytes.size.toLong()
                    remainingBudget = (remainingBudget - firstFetch.bytes.size.toLong()).coerceAtLeast(0L)

                    val firstText = firstFetch.bytes.toString(Charsets.UTF_8)
                    val mediaPlaylistUrl: String
                    val mediaPlaylistBaseUrl: String
                    val mediaPlaylistText: String

                    if (HlsPrefetchPlanner.isMasterPlaylist(firstText)) {
                        val variantUrl = HlsPrefetchPlanner.selectBestAudioVariantUri(
                            masterUrl = firstFetch.finalUrl,
                            playlistText = firstText,
                        ) ?: return finishAndLog(format, cachedCount, cachedBytes, startedMs, skippedDiskCount, widevinePssh)

                        val mediaCap = minOf(remainingBudget, MAX_MANIFEST_BYTES)
                        val mediaFetch = fetchIntoMemory(
                            serverId = request.serverId,
                            targetUrl = variantUrl,
                            manifestOrigin = manifestOrigin,
                            resolvedHeaders = resolved.headers,
                            byteRange = null,
                            maxBytes = mediaCap,
                            canceled = canceled,
                            activeCall = activeCall,
                            readBuffer = readBuffer,
                        ) ?: return finishAndLog(format, cachedCount, cachedBytes, startedMs, skippedDiskCount, widevinePssh)

                        if (!storeEntry(trackKey, variantUrl, mediaFetch, effectiveExpiryMs)) {
                            return finishAndLog(format, cachedCount, cachedBytes, startedMs, skippedDiskCount, widevinePssh)
                        }
                        cachedCount++
                        cachedBytes += mediaFetch.bytes.size.toLong()
                        remainingBudget = (remainingBudget - mediaFetch.bytes.size.toLong()).coerceAtLeast(0L)

                        mediaPlaylistUrl = variantUrl
                        mediaPlaylistBaseUrl = mediaFetch.finalUrl
                        mediaPlaylistText = mediaFetch.bytes.toString(Charsets.UTF_8)
                    } else {
                        mediaPlaylistUrl = resolved.uri
                        mediaPlaylistBaseUrl = firstFetch.finalUrl
                        mediaPlaylistText = firstText
                    }

                    val plan = HlsPrefetchPlanner.planMediaPlaylist(
                        mediaPlaylistUrl = mediaPlaylistBaseUrl.ifBlank { mediaPlaylistUrl },
                        playlistText = mediaPlaylistText,
                        targetDurationSeconds = targetDurationSeconds,
                        maxSegments = maxSegments,
                    )
                    widevinePssh = plan.widevinePsshBytes

                    val initTarget = plan.initMap
                    if (initTarget != null && remainingBudget > 0L) {
                        if (isSegmentAlreadyInEncryptedDiskCache(request, resolved, initTarget)) {
                            skippedDiskCount++
                            encryptedSegmentCacheController?.recordPrewarmDiskSkip()
                        } else {
                            val initFetch = fetchIntoMemory(
                                serverId = request.serverId,
                                targetUrl = initTarget.uri,
                                manifestOrigin = manifestOrigin,
                                resolvedHeaders = resolved.headers,
                                byteRange = initTarget.byteRange,
                                maxBytes = remainingBudget,
                                canceled = canceled,
                                activeCall = activeCall,
                                readBuffer = readBuffer,
                            )
                            if (initFetch != null && storeEntry(trackKey, initTarget.uri, initFetch, effectiveExpiryMs)) {
                                cachedCount++
                                cachedBytes += initFetch.bytes.size.toLong()
                                remainingBudget = (remainingBudget - initFetch.bytes.size.toLong()).coerceAtLeast(0L)
                            }
                        }
                    }

                    for (segment in plan.segments) {
                        if (canceled.get() || remainingBudget <= 0L) break
                        currentCoroutineContext().ensureActive()
                        if (isSegmentAlreadyInEncryptedDiskCache(request, resolved, segment)) {
                            skippedDiskCount++
                            encryptedSegmentCacheController?.recordPrewarmDiskSkip()
                            continue
                        }
                        val segFetch = fetchIntoMemory(
                            serverId = request.serverId,
                            targetUrl = segment.uri,
                            manifestOrigin = manifestOrigin,
                            resolvedHeaders = resolved.headers,
                            byteRange = segment.byteRange,
                            maxBytes = remainingBudget,
                            canceled = canceled,
                            activeCall = activeCall,
                            readBuffer = readBuffer,
                        ) ?: continue

                        if (storeEntry(trackKey, segment.uri, segFetch, effectiveExpiryMs)) {
                            cachedCount++
                            cachedBytes += segFetch.bytes.size.toLong()
                            remainingBudget = (remainingBudget - segFetch.bytes.size.toLong()).coerceAtLeast(0L)
                        }
                    }
                }

                StreamMediaFormat.DASH -> {
                    val readBuffer = ByteArray(READ_BUFFER_BYTES)
                    val mpdCap = minOf(remainingBudget, MAX_MANIFEST_BYTES)
                    val mpdFetch = fetchIntoMemory(
                        serverId = request.serverId,
                        targetUrl = resolved.uri,
                        manifestOrigin = manifestOrigin,
                        resolvedHeaders = resolved.headers,
                        byteRange = null,
                        maxBytes = mpdCap,
                        canceled = canceled,
                        activeCall = activeCall,
                        readBuffer = readBuffer,
                    )
                    if (mpdFetch != null && storeEntry(trackKey, resolved.uri, mpdFetch, effectiveExpiryMs)) {
                        cachedCount++
                        cachedBytes += mpdFetch.bytes.size.toLong()
                    }
                }

                StreamMediaFormat.PROGRESSIVE -> {
                    // Progressive DRM streams rely on PluginStreamResolutionCache (0ms resolve)
                    // without writing any bytes to SimpleCache or disk.
                }

                StreamMediaFormat.SABR -> {
                    // Stateful SABR sessions are strictly no-store and excluded from next-track prewarming.
                }
            }

            if (canceled.get()) {
                prefetchCache.invalidateSong(request.serverId, request.songId)
                throw CancellationException("Adaptive prewarm canceled")
            }

            return finishAndLog(format, cachedCount, cachedBytes, startedMs, skippedDiskCount, widevinePssh)
        } catch (cancelled: CancellationException) {
            prefetchCache.invalidateSong(request.serverId, request.songId)
            throw cancelled
        } finally {
            activeCall.getAndSet(null)?.let { call ->
                if (canceled.get()) runSuspendCatching { call.cancel() }
            }
        }
    }

    private fun isSegmentAlreadyInEncryptedDiskCache(
        request: PlaybackStreamRequest,
        resolved: ResolvedStreamMedia,
        target: HlsPrefetchPlanner.HlsFetchTarget,
    ): Boolean {
        val diskController = encryptedSegmentCacheController ?: return false
        if (!resolved.allowEncryptedSegmentCache || !diskController.isCacheEnabled) return false
        val position = target.byteRange?.offset ?: 0L
        val length = target.byteRange?.length ?: C.LENGTH_UNSET.toLong()
        val key = EncryptedHlsSegmentCacheKeyFactory.buildSegmentCacheKeyOrNull(
            serverId = request.serverId,
            accountScopeHash = diskController.accountScopeHashFor(request.serverId),
            songId = request.songId,
            qualityTier = request.effectiveQualityTier,
            cacheIdentityKey = resolved.effectiveCacheIdentityKey,
            segmentUri = target.uri,
            position = position,
            length = length,
        ) ?: return false
        return diskController.isSegmentCached(key, position = position, length = length)
    }

    private fun storeEntry(
        trackKey: InMemoryAdaptivePrefetchCache.TrackKey,
        requestUrl: String,
        fetched: FetchedPayload,
        expiresAtMs: Long,
    ): Boolean = prefetchCache.put(
        trackKey = trackKey,
        url = requestUrl,
        entry = InMemoryAdaptivePrefetchCache.CachedSegmentEntry(
            bytes = fetched.bytes,
            rangeStart = fetched.rangeStart,
            isCompleteEntity = fetched.isCompleteEntity,
            contentType = fetched.contentType,
            expiresAtMs = expiresAtMs,
        ),
    )

    private fun finishAndLog(
        format: StreamMediaFormat,
        cachedCount: Int,
        cachedBytes: Long,
        startedMs: Long,
        skippedDiskCount: Int,
        widevinePssh: ByteArray?,
    ): AdaptivePrewarmResult {
        val elapsedMs = (nowMs() - startedMs).coerceAtLeast(0L)
        diagnosticsLogger(
            "prewarm_done format=${format.wireKey} items=$cachedCount bytes=$cachedBytes " +
                "skippedDisk=$skippedDiskCount elapsedMs=$elapsedMs",
        )
        return AdaptivePrewarmResult(
            format = format,
            cachedItemCount = cachedCount,
            cachedBytes = cachedBytes,
            elapsedMs = elapsedMs,
            skippedDiskCachedCount = skippedDiskCount,
            widevinePsshBytes = widevinePssh,
        )
    }

    private data class FetchedPayload(
        val bytes: ByteArray,
        val rangeStart: Long,
        val isCompleteEntity: Boolean,
        val contentType: String?,
        val finalUrl: String,
    )

    private class SingleUseByteArrayOutputStream(initialSize: Int) : ByteArrayOutputStream(initialSize) {
        fun takeBytes(): ByteArray = if (count == buf.size) buf else buf.copyOf(count)
    }

    private suspend fun fetchIntoMemory(
        serverId: ServerId,
        targetUrl: String,
        manifestOrigin: String?,
        resolvedHeaders: Map<String, String>,
        byteRange: HlsPrefetchPlanner.ByteRangeSpec?,
        maxBytes: Long,
        canceled: AtomicBoolean,
        activeCall: AtomicReference<Call?>,
        readBuffer: ByteArray,
    ): FetchedPayload? {
        if (maxBytes <= 0L) return null
        if (canceled.get()) throw CancellationException("Adaptive prewarm canceled")
        currentCoroutineContext().ensureActive()

        val httpHeaders = buildOutboundHeaders(
            serverId = serverId,
            targetUrl = targetUrl,
            manifestOrigin = manifestOrigin,
            resolvedHeaders = resolvedHeaders,
            byteRange = byteRange,
        )
        val requestBuilder = try {
            Request.Builder().url(targetUrl).get()
        } catch (_: IllegalArgumentException) {
            return null
        }
        httpHeaders.forEach { (name, value) ->
            requestBuilder.header(name, value)
        }

        val call = pluginOkHttpClient.newCall(requestBuilder.build())
        activeCall.set(call)
        if (canceled.get()) {
            activeCall.compareAndSet(call, null)
            call.cancel()
            throw CancellationException("Adaptive prewarm canceled")
        }

        return try {
            runInterruptible(ioDispatcher) {
                call.execute().use { response ->
                    if (!response.isSuccessful) return@use null
                    val body = response.body ?: return@use null
                    val advertisedLength = body.contentLength()
                    if (advertisedLength > maxBytes) {
                        return@use null
                    }
                    val initialCapacity = if (advertisedLength in 1L..maxBytes && advertisedLength <= Int.MAX_VALUE) {
                        advertisedLength.toInt()
                    } else {
                        minOf(16 * 1024L, maxBytes).toInt().coerceAtLeast(256)
                    }
                    val out = SingleUseByteArrayOutputStream(initialCapacity)
                    val input = body.byteStream()
                    var totalRead = 0L
                    while (true) {
                        if (canceled.get() || Thread.currentThread().isInterrupted) {
                            throw InterruptedException("Adaptive prewarm canceled")
                        }
                        val read = input.read(readBuffer)
                        if (read < 0) break
                        if (read == 0) continue
                        totalRead += read.toLong()
                        if (totalRead > maxBytes) {
                            return@use null
                        }
                        out.write(readBuffer, 0, read)
                    }
                    val bytes = out.takeBytes()
                    if (bytes.isEmpty()) return@use null
                    val isPartial = byteRange != null && response.code == 206
                    val finalUrl = response.request.url.toString()
                    FetchedPayload(
                        bytes = bytes,
                        rangeStart = if (isPartial) byteRange!!.offset else 0L,
                        isCompleteEntity = !isPartial,
                        contentType = response.header("Content-Type"),
                        finalUrl = finalUrl,
                    )
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: IOException) {
            if (canceled.get()) throw CancellationException("Adaptive prewarm canceled")
            null
        } finally {
            activeCall.compareAndSet(call, null)
        }
    }

    companion object {
        private const val TAG: String = "AdaptivePrewarmer"
        private const val READ_BUFFER_BYTES: Int = 16 * 1024
        private const val MAX_MANIFEST_BYTES: Long = 512L * 1024L

        internal fun buildOutboundHeaders(
            serverId: ServerId,
            targetUrl: String,
            manifestOrigin: String?,
            resolvedHeaders: Map<String, String>,
            byteRange: HlsPrefetchPlanner.ByteRangeSpec? = null,
        ): Map<String, String> {
            val targetOrigin = parseOriginKey(targetUrl)
            val sameOrigin = manifestOrigin == null || targetOrigin == manifestOrigin
            val merged = LinkedHashMap<String, String>(resolvedHeaders.size + 2)
            resolvedHeaders.forEach { (key, value) ->
                if (key.isBlank()) return@forEach
                val isSensitive = key.equals("Cookie", ignoreCase = true) ||
                    key.equals("Authorization", ignoreCase = true) ||
                    key.equals("Proxy-Authorization", ignoreCase = true)
                if (!isSensitive || sameOrigin) {
                    merged[key] = value
                }
            }
            if (byteRange != null) {
                merged["Range"] = "bytes=${byteRange.offset}-${byteRange.endInclusive}"
            }
            return PluginOutboundUrlGuard.attachInternalServerIdHeader(merged, serverId)
        }

        internal fun parseOriginKey(rawUrl: String): String? = runCatching {
            val uri = URI(rawUrl.trim())
            val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return@runCatching null
            val host = uri.host?.lowercase(Locale.ROOT) ?: return@runCatching null
            val port = if (uri.port > 0) uri.port else if (scheme == "https") 443 else 80
            "$scheme://$host:$port"
        }.getOrNull()
    }
}
