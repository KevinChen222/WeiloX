package com.amplayer.navidrome.core.playback.cache

import android.util.Log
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

/**
 * Pure-Kotlin HLS playlist parser & prefetch planner (RFC 8216 subset).
 *
 * Detects master vs media `.m3u8` playlists, selects the preferred audio variant URI, and extracts
 * `#EXT-X-MAP` (including optional `BYTERANGE`) plus the initial `#EXTINF` segments (including
 * `#EXT-X-BYTERANGE`) needed for instant startup within a bounded RAM budget.
 */
internal object HlsPrefetchPlanner {

    data class ByteRangeSpec(
        val length: Long,
        val offset: Long,
    ) {
        init {
            require(length > 0L) { "ByteRangeSpec length must be > 0" }
            require(offset >= 0L) { "ByteRangeSpec offset must be >= 0" }
        }

        val endInclusive: Long
            get() = offset + length - 1L
    }

    data class HlsFetchTarget(
        val uri: String,
        val byteRange: ByteRangeSpec? = null,
        val durationSeconds: Double = 0.0,
        val isInitMap: Boolean = false,
    )

    data class HlsMediaPrefetchPlan(
        val initMap: HlsFetchTarget?,
        val segments: List<HlsFetchTarget>,
    )

    private data class AudioRendition(
        val groupId: String?,
        val uri: String,
        val isDefault: Boolean,
        val isAutoSelect: Boolean,
    )

    private data class StreamVariant(
        val uri: String,
        val bandwidth: Long,
        val audioGroupId: String?,
    )

    fun isMasterPlaylist(playlistText: String): Boolean {
        var sawStreamInf = false
        var sawMedia = false
        var sawExtInf = false
        for (rawLine in playlistText.lineSequence()) {
            val line = rawLine.trim()
            if (line.startsWith("#EXT-X-STREAM-INF:")) sawStreamInf = true
            else if (line.startsWith("#EXT-X-MEDIA:")) sawMedia = true
            else if (line.startsWith("#EXTINF:")) sawExtInf = true
        }
        return !sawExtInf && (sawStreamInf || sawMedia)
    }

    /**
     * Selects the best audio media-playlist URI from an HLS master playlist, preferring a matching
     * or default `#EXT-X-MEDIA:TYPE=AUDIO` URI if present, else the highest-bandwidth
     * `#EXT-X-STREAM-INF` URI.
     */
    fun selectBestAudioVariantUri(masterUrl: String, playlistText: String): String? {
        val audioRenditions = mutableListOf<AudioRendition>()
        val variants = mutableListOf<StreamVariant>()

        val lines = playlistText.lineSequence().map { it.trim() }.toList()
        var index = 0
        while (index < lines.size) {
            val line = lines[index]
            if (line.startsWith("#EXT-X-MEDIA:")) {
                val attrs = parseAttributes(line.substringAfter("#EXT-X-MEDIA:"))
                if (attrs["TYPE"].equals("AUDIO", ignoreCase = true)) {
                    val rawUri = attrs["URI"]?.takeIf { it.isNotBlank() }
                    if (rawUri != null) {
                        audioRenditions += AudioRendition(
                            groupId = attrs["GROUP-ID"]?.takeIf { it.isNotBlank() },
                            uri = rawUri,
                            isDefault = attrs["DEFAULT"].equals("YES", ignoreCase = true),
                            isAutoSelect = attrs["AUTOSELECT"].equals("YES", ignoreCase = true),
                        )
                    }
                }
            } else if (line.startsWith("#EXT-X-STREAM-INF:")) {
                val attrs = parseAttributes(line.substringAfter("#EXT-X-STREAM-INF:"))
                val bandwidth = attrs["BANDWIDTH"]?.toLongOrNull()
                    ?: attrs["AVERAGE-BANDWIDTH"]?.toLongOrNull()
                    ?: 0L
                val audioGroupId = attrs["AUDIO"]?.takeIf { it.isNotBlank() }
                var nextIdx = index + 1
                while (nextIdx < lines.size && (lines[nextIdx].isEmpty() || lines[nextIdx].startsWith("#"))) {
                    nextIdx++
                }
                if (nextIdx < lines.size) {
                    variants += StreamVariant(
                        uri = lines[nextIdx],
                        bandwidth = bandwidth,
                        audioGroupId = audioGroupId,
                    )
                    index = nextIdx
                }
            }
            index++
        }

        val bestVariant = variants.maxByOrNull { it.bandwidth }

        if (bestVariant?.audioGroupId != null) {
            val matching = audioRenditions.filter { it.groupId == bestVariant.audioGroupId }
            val chosenRendition = matching.firstOrNull { it.isDefault }
                ?: matching.firstOrNull { it.isAutoSelect }
                ?: matching.firstOrNull()
            if (chosenRendition != null) {
                return resolveRelativeUri(masterUrl, chosenRendition.uri)
            }
        }

        if (audioRenditions.isNotEmpty()) {
            val defaultRendition = audioRenditions.firstOrNull { it.isDefault }
                ?: if (bestVariant == null) {
                    audioRenditions.firstOrNull { it.isAutoSelect } ?: audioRenditions.firstOrNull()
                } else {
                    null
                }
            if (defaultRendition != null) {
                return resolveRelativeUri(masterUrl, defaultRendition.uri)
            }
        }

        if (bestVariant != null) {
            return resolveRelativeUri(masterUrl, bestVariant.uri)
        }

        return null
    }

    /**
     * Extracts `#EXT-X-MAP` (with optional `BYTERANGE`) and the initial `#EXTINF` segments
     * (with optional `#EXT-X-BYTERANGE`) whose cumulative duration reaches [targetDurationSeconds]
     * capped at [maxSegments] segments.
     */
    fun planMediaPlaylist(
        mediaPlaylistUrl: String,
        playlistText: String,
        targetDurationSeconds: Double = DEFAULT_TARGET_DURATION_SECONDS,
        maxSegments: Int = DEFAULT_MAX_SEGMENTS,
    ): HlsMediaPrefetchPlan {
        val safeMaxSegments = maxSegments.coerceAtLeast(1)
        val safeTargetDuration = targetDurationSeconds.coerceAtLeast(1.0)

        var initMap: HlsFetchTarget? = null
        val segments = mutableListOf<HlsFetchTarget>()
        var pendingDuration: Double? = null
        var pendingByteRange: ByteRangeSpec? = null
        var lastSegmentRangeEnd: Long = 0L
        var cumulativeDuration = 0.0

        for (rawLine in playlistText.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            when {
                line.startsWith("#EXT-X-MAP:") -> {
                    if (initMap == null && segments.isEmpty()) {
                        val attrs = parseAttributes(line.substringAfter("#EXT-X-MAP:"))
                        val rawUri = attrs["URI"]?.takeIf { it.isNotBlank() }
                        val resolvedUri = rawUri?.let { resolveRelativeUri(mediaPlaylistUrl, it) }
                        if (resolvedUri != null) {
                            val byteRange = attrs["BYTERANGE"]?.let { parseByteRange(it, defaultOffset = 0L) }
                            initMap = HlsFetchTarget(
                                uri = resolvedUri,
                                byteRange = byteRange,
                                durationSeconds = 0.0,
                                isInitMap = true,
                            )
                        }
                    }
                }

                line.startsWith("#EXTINF:") -> {
                    val rawDuration = line.substringAfter("#EXTINF:").substringBefore(',').trim()
                    pendingDuration = rawDuration.toDoubleOrNull()?.coerceAtLeast(0.0) ?: 0.0
                }

                line.startsWith("#EXT-X-BYTERANGE:") -> {
                    val spec = parseByteRange(
                        raw = line.substringAfter("#EXT-X-BYTERANGE:").trim(),
                        defaultOffset = lastSegmentRangeEnd,
                    )
                    if (spec != null) {
                        pendingByteRange = spec
                        lastSegmentRangeEnd = spec.offset + spec.length
                    }
                }

                line.startsWith("#") -> {
                    // Other HLS tags ignored for prefetch planning.
                }

                else -> {
                    val resolvedUri = resolveRelativeUri(mediaPlaylistUrl, line)
                    val segDuration = pendingDuration ?: 0.0
                    val segRange = pendingByteRange
                    pendingDuration = null
                    pendingByteRange = null

                    if (resolvedUri != null) {
                        segments += HlsFetchTarget(
                            uri = resolvedUri,
                            byteRange = segRange,
                            durationSeconds = segDuration,
                            isInitMap = false,
                        )
                        cumulativeDuration += segDuration
                        if (segments.size >= safeMaxSegments || cumulativeDuration >= safeTargetDuration) {
                            break
                        }
                    }
                }
            }
        }

        return HlsMediaPrefetchPlan(
            initMap = initMap,
            segments = segments,
        )
    }

    internal fun parseByteRange(raw: String, defaultOffset: Long): ByteRangeSpec? {
        val cleaned = raw.trim().trim('"')
        if (cleaned.isEmpty()) return null
        val atIdx = cleaned.indexOf('@')
        return if (atIdx >= 0) {
            val length = cleaned.substring(0, atIdx).toLongOrNull() ?: return null
            val offset = cleaned.substring(atIdx + 1).toLongOrNull() ?: return null
            if (length <= 0L || offset < 0L) null else ByteRangeSpec(length = length, offset = offset)
        } else {
            val length = cleaned.toLongOrNull() ?: return null
            if (length <= 0L || defaultOffset < 0L) null else ByteRangeSpec(length = length, offset = defaultOffset)
        }
    }

    internal fun parseAttributes(raw: String): Map<String, String> {
        val result = LinkedHashMap<String, String>()
        var i = 0
        val n = raw.length
        while (i < n) {
            while (i < n && (raw[i] == ',' || raw[i].isWhitespace())) i++
            if (i >= n) break
            val eqIdx = raw.indexOf('=', i)
            if (eqIdx < 0) break
            val key = raw.substring(i, eqIdx).trim().uppercase(Locale.ROOT)
            var vStart = eqIdx + 1
            while (vStart < n && raw[vStart].isWhitespace()) vStart++
            if (vStart >= n) {
                if (key.isNotEmpty()) result[key] = ""
                break
            }
            val value: String
            if (raw[vStart] == '"') {
                val closeQuote = raw.indexOf('"', vStart + 1)
                if (closeQuote < 0) {
                    value = raw.substring(vStart + 1)
                    i = n
                } else {
                    value = raw.substring(vStart + 1, closeQuote)
                    i = closeQuote + 1
                }
            } else {
                val nextComma = raw.indexOf(',', vStart)
                if (nextComma < 0) {
                    value = raw.substring(vStart).trim()
                    i = n
                } else {
                    value = raw.substring(vStart, nextComma).trim()
                    i = nextComma + 1
                }
            }
            if (key.isNotEmpty()) {
                result[key] = value
            }
        }
        return result
    }

    internal fun resolveRelativeUri(baseUrl: String, relativeOrAbsolute: String): String? {
        val candidate = relativeOrAbsolute.trim().trim('"')
        if (candidate.isEmpty()) return null
        return runCatching {
            val resolved = URI(baseUrl.trim()).resolve(candidate)
            val scheme = resolved.scheme?.lowercase(Locale.ROOT)
            if (scheme == "http" || scheme == "https") resolved.toString() else null
        }.getOrNull()
    }

    const val DEFAULT_TARGET_DURATION_SECONDS: Double = 12.0
    const val DEFAULT_MAX_SEGMENTS: Int = 3
}

/** Result summary of a single memory-only adaptive pre-warm execution. */
internal data class AdaptivePrewarmResult(
    val format: StreamMediaFormat,
    val cachedItemCount: Int,
    val cachedBytes: Long,
    val elapsedMs: Long,
)

/**
 * Strictly in-memory next-track pre-warmer for adaptive (`HLS` / `DASH`) and DRM plugin streams.
 *
 * Uses `@PluginOkHttpClient` so every outbound manifest and segment fetch enforces
 * [PluginOutboundUrlGuard], `LoopbackBypassProxySelector`, `X-WeiloX-Internal-Server-Id`, and
 * cross-origin sensitive header stripping (`Cookie`, `Authorization`, `Proxy-Authorization`)
 * identically to `PluginDirectSegmentDataSource`.
 *
 * Writes ZERO bytes to disk (`SimpleCache` or filesystem).
 */
internal class AdaptiveNextTrackPrewarmer(
    private val pluginOkHttpClient: OkHttpClient,
    private val prefetchCache: InMemoryAdaptivePrefetchCache,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val nowMs: () -> Long = { System.currentTimeMillis() },
    private val maxBudgetBytes: Long = InMemoryAdaptivePrefetchCache.DEFAULT_MAX_TOTAL_BYTES,
    private val maxTtlMs: Long = InMemoryAdaptivePrefetchCache.DEFAULT_MAX_TTL_MS,
    private val targetDurationSeconds: Double = HlsPrefetchPlanner.DEFAULT_TARGET_DURATION_SECONDS,
    private val maxSegments: Int = HlsPrefetchPlanner.DEFAULT_MAX_SEGMENTS,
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
                    ) ?: return finishAndLog(format, cachedCount, cachedBytes, startedMs)

                    if (!storeEntry(trackKey, resolved.uri, firstFetch, effectiveExpiryMs)) {
                        return finishAndLog(format, cachedCount, cachedBytes, startedMs)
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
                        ) ?: return finishAndLog(format, cachedCount, cachedBytes, startedMs)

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
                        ) ?: return finishAndLog(format, cachedCount, cachedBytes, startedMs)

                        if (!storeEntry(trackKey, variantUrl, mediaFetch, effectiveExpiryMs)) {
                            return finishAndLog(format, cachedCount, cachedBytes, startedMs)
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

                    val initTarget = plan.initMap
                    if (initTarget != null && remainingBudget > 0L) {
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

                    for (segment in plan.segments) {
                        if (canceled.get() || remainingBudget <= 0L) break
                        currentCoroutineContext().ensureActive()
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

            return finishAndLog(format, cachedCount, cachedBytes, startedMs)
        } catch (cancelled: CancellationException) {
            prefetchCache.invalidateSong(request.serverId, request.songId)
            throw cancelled
        } finally {
            activeCall.getAndSet(null)?.let { call ->
                if (canceled.get()) runSuspendCatching { call.cancel() }
            }
        }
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
    ): AdaptivePrewarmResult {
        val elapsedMs = (nowMs() - startedMs).coerceAtLeast(0L)
        diagnosticsLogger(
            "prewarm_done format=${format.wireKey} items=$cachedCount bytes=$cachedBytes elapsedMs=$elapsedMs",
        )
        return AdaptivePrewarmResult(
            format = format,
            cachedItemCount = cachedCount,
            cachedBytes = cachedBytes,
            elapsedMs = elapsedMs,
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
