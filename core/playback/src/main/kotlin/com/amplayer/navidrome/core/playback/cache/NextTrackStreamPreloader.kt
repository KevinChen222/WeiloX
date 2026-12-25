package com.amplayer.navidrome.core.playback.cache

import android.net.Uri
import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheKeyFactory
import androidx.media3.datasource.cache.CacheWriter
import androidx.media3.datasource.cache.ContentMetadata
import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.model.PlaybackQueueItem
import com.amplayer.navidrome.core.model.PlaybackQueueSnapshot
import com.amplayer.navidrome.core.model.RepeatMode
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.TranscodeProfile
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.source.ResolvedStreamMedia
import com.amplayer.navidrome.core.source.SourceCapabilities
import com.amplayer.navidrome.core.source.StreamMediaFormat
import java.io.Closeable
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible

/**
 * Snapshot of playback state relevant to deciding whether and what to preload next into
 * the stream-while-listening `SimpleCache`.
 */
internal data class NextTrackPreloadContext(
    val isReadyAndPlaying: Boolean,
    val currentQueueItemId: String?,
    val currentSong: Song?,
    val nextQueueItemId: String?,
    val nextSong: Song?,
    val transcodeProfile: TranscodeProfile,
    val estimateContentLength: Boolean = transcodeProfile.estimateContentLength,
    val isOfflineMode: Boolean = false,
    val hasNetwork: Boolean = true,
    val isStreamCacheEnabled: Boolean = true,
    val qualityTier: AudioQualityTier? = null,
    val crossfadeDurationSec: Int = 0,
    val approachingTransition: Boolean = false,
)

@UnstableApi
internal fun interface StreamPreloadExecutor {
    suspend fun preload(
        request: PlaybackStreamRequest,
        targetBytes: Long,
        onCancelHandle: (cancelAction: () -> Unit) -> Unit,
    )
}

@UnstableApi
internal class Media3CacheWriterExecutor(
    private val cache: Cache,
    private val backgroundUpstreamFactory: DataSource.Factory,
    private val cacheKeyFactory: CacheKeyFactory,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : StreamPreloadExecutor {

    override suspend fun preload(
        request: PlaybackStreamRequest,
        targetBytes: Long,
        onCancelHandle: (cancelAction: () -> Unit) -> Unit,
    ) {
        val streamUri = PlaybackStreamUri.encode(request)
        val dataSpec = DataSpec.Builder()
            .setUri(Uri.parse(streamUri))
            .setKey(request.cacheKey)
            .setPosition(0L)
            .setLength(targetBytes)
            .build()
        val cacheDataSource = CacheDataSource.Factory()
            .setCache(cache)
            .setUpstreamDataSourceFactory(backgroundUpstreamFactory)
            .setCacheKeyFactory(cacheKeyFactory)
            .createDataSource()
        val writer = CacheWriter(
            cacheDataSource,
            dataSpec,
            ByteArray(PRELOAD_BUFFER_BYTES),
            null,
        )
        onCancelHandle { writer.cancel() }
        runInterruptible(ioDispatcher) {
            writer.cache()
        }
    }

    private companion object {
        private const val PRELOAD_BUFFER_BYTES: Int = 32 * 1024
    }
}

/**
 * Speculatively preloads the first 15 seconds of the next playable queue track into the shared
 * Media3 `SimpleCache` after the current track settles into `STATE_READY` + playing.
 *
 * Guarantees:
 * - Waits [settleDelayMs] (default 1.5s) after `STATE_READY` so the current track's startup gets
 *   100% bandwidth priority.
 * - Uses the exact same `SimpleCache`, cache key (`AudioCacheKeyFactory`), and `amplayer://stream`
 *   descriptor as `UnifiedAudioDataSourceFactory`.
 * - Runs on [ioDispatcher] with `SourceTrafficPriority.BACKGROUND` upstream priority so it never
 *   occupies the reserved playback slot or starves interactive browsing.
 * - Immediately cancels any in-flight `CacheWriter` when the current track changes, queue order
 *   changes, playback pauses/buffers/stops, cache is disabled/cleared, or the service is destroyed.
 * - Isolates all non-cancellation failures without affecting playback or endpoint health.
 */
@UnstableApi
internal class NextTrackStreamPreloader internal constructor(
    private val cache: Cache,
    private val executor: StreamPreloadExecutor,
    private val offlineFileLookup: (ServerId, String) -> File?,
    private val isStreamCacheEnabled: () -> Boolean,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + ioDispatcher),
    private val ownsScope: Boolean = false,
    private val settleDelayMs: Long = DEFAULT_SETTLE_DELAY_MS,
    private val preloadDurationSeconds: Int = DEFAULT_PRELOAD_DURATION_SECONDS,
    private val logError: (String, Throwable) -> Unit = { message, error ->
        runCatching { Log.w(TAG, message, error) }
    },
    private val sourceCapabilitiesLookup: (ServerId) -> SourceCapabilities? = { null },
    private val onPluginSongPrepared: ((Song) -> Unit)? = null,
    private val pluginPreloadPolicyChecker: (suspend (PlaybackStreamRequest) -> Boolean)? = null,
    private val pluginStreamResolver: (suspend (PlaybackStreamRequest) -> ResolvedStreamMedia?)? = null,
    private val onAdaptiveStreamPrewarmed: ((PlaybackStreamRequest, ResolvedStreamMedia) -> Unit)? = null,
    private val adaptivePrewarmer: AdaptiveNextTrackPrewarmer? = null,
) : Closeable {

    constructor(
        cache: Cache,
        backgroundUpstreamFactory: DataSource.Factory,
        cacheKeyFactory: CacheKeyFactory = AudioCacheKeyFactory(),
        offlineFileLookup: (ServerId, String) -> File?,
        isStreamCacheEnabled: () -> Boolean,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
        settleDelayMs: Long = DEFAULT_SETTLE_DELAY_MS,
        preloadDurationSeconds: Int = DEFAULT_PRELOAD_DURATION_SECONDS,
        sourceCapabilitiesLookup: (ServerId) -> SourceCapabilities? = { null },
        onPluginSongPrepared: ((Song) -> Unit)? = null,
        pluginPreloadPolicyChecker: (suspend (PlaybackStreamRequest) -> Boolean)? = null,
        pluginStreamResolver: (suspend (PlaybackStreamRequest) -> ResolvedStreamMedia?)? = null,
        onAdaptiveStreamPrewarmed: ((PlaybackStreamRequest, ResolvedStreamMedia) -> Unit)? = null,
        adaptivePrewarmer: AdaptiveNextTrackPrewarmer? = null,
    ) : this(
        cache = cache,
        executor = Media3CacheWriterExecutor(
            cache = cache,
            backgroundUpstreamFactory = backgroundUpstreamFactory,
            cacheKeyFactory = cacheKeyFactory,
            ioDispatcher = ioDispatcher,
        ),
        offlineFileLookup = offlineFileLookup,
        isStreamCacheEnabled = isStreamCacheEnabled,
        ioDispatcher = ioDispatcher,
        scope = CoroutineScope(SupervisorJob() + ioDispatcher),
        ownsScope = true,
        settleDelayMs = settleDelayMs,
        preloadDurationSeconds = preloadDurationSeconds,
        sourceCapabilitiesLookup = sourceCapabilitiesLookup,
        onPluginSongPrepared = onPluginSongPrepared,
        pluginPreloadPolicyChecker = pluginPreloadPolicyChecker,
        pluginStreamResolver = pluginStreamResolver,
        onAdaptiveStreamPrewarmed = onAdaptiveStreamPrewarmed,
        adaptivePrewarmer = adaptivePrewarmer,
    )

    private data class PreloadTargetKey(
        val currentQueueItemId: String?,
        val nextQueueItemId: String?,
        val serverId: ServerId,
        val songId: String,
        val transcodeProfile: TranscodeProfile,
        val qualityTier: AudioQualityTier?,
        val effectivePreloadDurationSeconds: Int,
    )

    private val lock = Any()
    private var activeJob: Job? = null
    private var activeCancelAction: AtomicReference<(() -> Unit)?>? = null
    private var activeCanceledFlag: AtomicBoolean? = null
    private var activeOrAttemptedKey: PreloadTargetKey? = null
    private var preHandoffRefreshAttemptedKey: PreloadTargetKey? = null
    private var nonRefreshableKey: PreloadTargetKey? = null

    /**
     * Reconciles the current playback state with the active preload job. Safe to call repeatedly
     * from the main thread: performs no blocking I/O and is a no-op when the target is unchanged.
     */
    fun updatePlaybackContext(context: NextTrackPreloadContext) {
        val nextSong = context.nextSong
        if (nextSong == null) {
            cancel()
            return
        }
        val currentSong = context.currentSong
        val effectiveQualityTier = if (nextSong.serverId.isPluginId) {
            context.qualityTier ?: context.transcodeProfile.toPluginQualityTier()
        } else {
            context.qualityTier
        }
        val diskEligible = context.isStreamCacheEnabled &&
            isStreamCacheEnabled() &&
            sourceAllowsDiskPreload(nextSong.serverId)
        val memoryEligible = sourceAllowsMemoryPrewarm(nextSong.serverId)
        val eligible = context.isReadyAndPlaying &&
            !context.isOfflineMode &&
            context.hasNetwork &&
            !isSameTrack(currentSong, nextSong) &&
            !isLocalSong(nextSong) &&
            (diskEligible || memoryEligible)

        if (!eligible) {
            cancel()
            return
        }

        val effectivePreloadSeconds = resolveEffectivePreloadDurationSeconds(
            basePreloadDurationSeconds = preloadDurationSeconds,
            crossfadeDurationSec = context.crossfadeDurationSec,
        )
        val targetKey = PreloadTargetKey(
            currentQueueItemId = context.currentQueueItemId,
            nextQueueItemId = context.nextQueueItemId,
            serverId = nextSong.serverId,
            songId = nextSong.id,
            transcodeProfile = context.transcodeProfile,
            qualityTier = effectiveQualityTier,
            effectivePreloadDurationSeconds = effectivePreloadSeconds,
        )

        val jobToCancel: Job?
        val cancelActionToInvoke: (() -> Unit)?
        synchronized(lock) {
            val skipSettleDelay: Boolean
            if (activeOrAttemptedKey == targetKey) {
                val canRefreshBeforeHandoff = context.approachingTransition &&
                    nextSong.serverId.isPluginId &&
                    activeJob == null &&
                    preHandoffRefreshAttemptedKey != targetKey &&
                    nonRefreshableKey != targetKey
                if (!canRefreshBeforeHandoff) {
                    return
                }
                preHandoffRefreshAttemptedKey = targetKey
                skipSettleDelay = true
            } else {
                preHandoffRefreshAttemptedKey = null
                nonRefreshableKey = null
                skipSettleDelay = false
            }
            jobToCancel = activeJob
            activeCanceledFlag?.set(true)
            cancelActionToInvoke = activeCancelAction?.getAndSet(null)
            activeJob = null
            activeCancelAction = null
            activeCanceledFlag = null
            activeOrAttemptedKey = targetKey

            val cancelRef = AtomicReference<(() -> Unit)?>(null)
            val canceledFlag = AtomicBoolean(false)
            activeCancelAction = cancelRef
            activeCanceledFlag = canceledFlag

            val launched = scope.launch {
                runPreload(
                    targetKey = targetKey,
                    nextSong = nextSong,
                    transcodeProfile = context.transcodeProfile,
                    estimateContentLength = context.estimateContentLength,
                    qualityTier = effectiveQualityTier,
                    effectivePreloadSeconds = effectivePreloadSeconds,
                    skipSettleDelay = skipSettleDelay,
                    cancelRef = cancelRef,
                    canceledFlag = canceledFlag,
                )
            }
            launched.invokeOnCompletion { cause ->
                if (cause != null) {
                    canceledFlag.set(true)
                    cancelRef.getAndSet(null)?.let { runCatching { it() } }
                }
                synchronized(lock) {
                    if (activeJob === launched) {
                        activeJob = null
                        activeCancelAction = null
                        activeCanceledFlag = null
                    }
                }
            }
            activeJob = launched
        }

        cancelActionToInvoke?.let { runCatching { it() } }
        jobToCancel?.cancel()
    }

    /** Cancels any pending or in-flight preload immediately and resets attempt deduplication. */
    fun cancel() {
        val jobToCancel: Job?
        val cancelActionToInvoke: (() -> Unit)?
        synchronized(lock) {
            jobToCancel = activeJob
            activeCanceledFlag?.set(true)
            cancelActionToInvoke = activeCancelAction?.getAndSet(null)
            activeJob = null
            activeCancelAction = null
            activeCanceledFlag = null
            activeOrAttemptedKey = null
            preHandoffRefreshAttemptedKey = null
            nonRefreshableKey = null
        }
        cancelActionToInvoke?.let { runCatching { it() } }
        jobToCancel?.cancel()
    }

    /** Clears strictly in-memory adaptive/DRM prefetch entries for [serverId] (or all if `null`). */
    fun clearPrefetchCache(serverId: ServerId? = null) {
        adaptivePrewarmer?.clearPrefetchCache(serverId)
    }

    override fun close() {
        cancel()
        adaptivePrewarmer?.clearPrefetchCache(null)
        if (ownsScope) {
            scope.cancel()
        }
    }

    private fun sourceAllowsDiskPreload(serverId: ServerId): Boolean {
        if (!serverId.isPluginId) return true
        val capabilities = sourceCapabilitiesLookup(serverId) ?: return false
        return capabilities.supportsPreload &&
            capabilities.supportsStreamCache &&
            !capabilities.isDelegatedDrm
    }

    private fun sourceAllowsMemoryPrewarm(serverId: ServerId): Boolean {
        if (!serverId.isPluginId) return false
        if (adaptivePrewarmer == null || pluginStreamResolver == null) return false
        val capabilities = sourceCapabilitiesLookup(serverId) ?: return false
        return capabilities.supportsPreload || capabilities.isDelegatedDrm
    }

    private fun markNonRefreshable(targetKey: PreloadTargetKey) {
        synchronized(lock) {
            if (activeOrAttemptedKey == targetKey) {
                nonRefreshableKey = targetKey
            }
        }
    }

    private suspend fun runPreload(
        targetKey: PreloadTargetKey,
        nextSong: Song,
        transcodeProfile: TranscodeProfile,
        estimateContentLength: Boolean,
        qualityTier: AudioQualityTier?,
        effectivePreloadSeconds: Int,
        skipSettleDelay: Boolean,
        cancelRef: AtomicReference<(() -> Unit)?>,
        canceledFlag: AtomicBoolean,
    ) {
        try {
            if (!skipSettleDelay && settleDelayMs > 0L) {
                delay(settleDelayMs)
            }
            currentCoroutineContext().ensureActive()

            if (isLocalSong(nextSong)) return
            val diskAllowed = isStreamCacheEnabled() && sourceAllowsDiskPreload(nextSong.serverId)
            val memoryAllowed = sourceAllowsMemoryPrewarm(nextSong.serverId)
            if (!diskAllowed && !memoryAllowed) return

            val offlineFile = offlineFileLookup(nextSong.serverId, nextSong.id)
            if (offlineFile != null && offlineFile.exists() && offlineFile.isFile && offlineFile.length() > 0L) {
                markNonRefreshable(targetKey)
                return
            }

            val effectiveProfile = if (nextSong.serverId.isPluginId) TranscodeProfile.WiFiDefault else transcodeProfile
            val request = PlaybackStreamRequest(
                serverId = nextSong.serverId,
                songId = nextSong.id,
                transcodeProfile = effectiveProfile,
                timeOffsetSec = null,
                estimateContentLength = estimateContentLength,
                durationMs = nextSong.durationMs,
                qualityTier = qualityTier,
            )

            val registerCancelHandle: (() -> Unit) -> Unit = { cancelAction ->
                cancelRef.set(cancelAction)
                if (canceledFlag.get()) runSuspendCatching { cancelAction() }
            }

            if (!nextSong.serverId.isPluginId) {
                if (!diskAllowed) return
                val targetBytes = estimatePreloadBytesForDuration(
                    song = nextSong,
                    durationSeconds = effectivePreloadSeconds,
                    transcodeProfile = effectiveProfile,
                )
                if (targetBytes <= 0L) return
                if (isPrefixAlreadyCached(cache, request.cacheKey, targetBytes)) return

                currentCoroutineContext().ensureActive()
                executor.preload(
                    request = request,
                    targetBytes = targetBytes,
                    onCancelHandle = registerCancelHandle,
                )
                return
            }

            val targetBytes = if (diskAllowed) {
                estimatePreloadBytesForDuration(
                    song = nextSong,
                    durationSeconds = effectivePreloadSeconds,
                    transcodeProfile = effectiveProfile,
                )
            } else {
                0L
            }

            if (diskAllowed && targetBytes > 0L && isPrefixAlreadyCached(cache, request.cacheKey, targetBytes)) {
                return
            }
            if (memoryAllowed && adaptivePrewarmer?.isAlreadyPrewarmed(request) == true) {
                return
            }

            onPluginSongPrepared?.invoke(nextSong)

            val streamResolver = pluginStreamResolver
            if (streamResolver != null) {
                val resolved = streamResolver(request) ?: return
                if (resolved.isPreview || resolved.isSabr) {
                    markNonRefreshable(targetKey)
                    return
                }

                val isAdaptiveOrDrm = resolved.effectiveStreamFormat != StreamMediaFormat.PROGRESSIVE ||
                    resolved.drm != null
                if (isAdaptiveOrDrm) {
                    if (!memoryAllowed) {
                        markNonRefreshable(targetKey)
                        return
                    }
                    val prewarmer = adaptivePrewarmer ?: return
                    onAdaptiveStreamPrewarmed?.invoke(request, resolved)
                    currentCoroutineContext().ensureActive()
                    prewarmer.prewarm(
                        request = request,
                        resolved = resolved,
                        onCancelHandle = registerCancelHandle,
                    )
                    return
                }

                // Progressive non-DRM plugin track -> preserve existing SimpleCache preload path.
                if (!diskAllowed || !isStreamCacheEnabled() || !resolved.effectiveAllowPreload) {
                    markNonRefreshable(targetKey)
                    return
                }
                if (targetBytes <= 0L || isPrefixAlreadyCached(cache, request.cacheKey, targetBytes)) return

                currentCoroutineContext().ensureActive()
                executor.preload(
                    request = request,
                    targetBytes = targetBytes,
                    onCancelHandle = registerCancelHandle,
                )
                return
            }

            // Legacy policy-checker path (disk SimpleCache only).
            if (!diskAllowed || !isStreamCacheEnabled()) {
                markNonRefreshable(targetKey)
                return
            }
            if (targetBytes <= 0L || isPrefixAlreadyCached(cache, request.cacheKey, targetBytes)) return
            val policyChecker = pluginPreloadPolicyChecker
            if (policyChecker != null && !policyChecker(request)) {
                markNonRefreshable(targetKey)
                return
            }

            currentCoroutineContext().ensureActive()
            executor.preload(
                request = request,
                targetBytes = targetBytes,
                onCancelHandle = registerCancelHandle,
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            if (!canceledFlag.get() && currentCoroutineContext().isActive) {
                logError(
                    "Next-track preload failed for song=${nextSong.id} server=${nextSong.serverId.value}",
                    error,
                )
            }
        } finally {
            cancelRef.set(null)
        }
    }

    companion object {
        private const val TAG: String = "NextTrackStreamPreloader"

        const val DEFAULT_SETTLE_DELAY_MS: Long = 1_500L
        const val DEFAULT_PRELOAD_DURATION_SECONDS: Int = 15
        const val CROSSFADE_PRELOAD_MARGIN_SECONDS: Int = 8
        const val HEADER_MARGIN_BYTES: Long = 131_072L // 128 KiB container/header margin
        const val MIN_PRELOAD_BYTES: Long = 262_144L // 256 KiB
        const val MAX_PRELOAD_BYTES: Long = 6L * 1024L * 1024L // 6 MiB
        const val UNKNOWN_BITRATE_LOSSLESS_15S_BYTES: Long = 2L * 1024L * 1024L // 2 MiB
        const val UNKNOWN_BITRATE_COMPRESSED_15S_BYTES: Long = 640L * 1024L // 640 KiB
        private const val MAX_BITRATE_KBPS_FOR_MATH: Long = 100_000L
        private const val MAX_CROSSFADE_DURATION_FOR_PRELOAD_SECONDS: Int = 30

        /**
         * Scales the preload duration budget when a long fixed-seconds crossfade (e.g. 8–12s) is
         * configured so `SimpleCache` holds the entire crossfade overlap window plus post-promotion
         * headroom (`maxOf(base, crossfadeSec + 8)`), still bounded by [MAX_PRELOAD_BYTES].
         */
        fun resolveEffectivePreloadDurationSeconds(
            basePreloadDurationSeconds: Int = DEFAULT_PRELOAD_DURATION_SECONDS,
            crossfadeDurationSec: Int = 0,
        ): Int {
            val safeBase = basePreloadDurationSeconds.coerceAtLeast(1)
            val safeCrossfade = crossfadeDurationSec.coerceIn(0, MAX_CROSSFADE_DURATION_FOR_PRELOAD_SECONDS)
            if (safeCrossfade <= 0) return safeBase
            return maxOf(safeBase, safeCrossfade + CROSSFADE_PRELOAD_MARGIN_SECONDS)
        }

        /**
         * Resolves the next playable [PlaybackQueueItem] in [snapshot] according to queue order
         * and [RepeatMode].
         *
         * - [RepeatMode.ONE] returns `null` because the current track repeats itself.
         * - [RepeatMode.OFF] returns `items[currentIndex + 1]` if present.
         * - [RepeatMode.ALL] wraps from the last item back to index 0.
         * - Returns `null` if the resolved next track has the same `(serverId, id)` as current.
         */
        fun resolveNextPlayableItem(snapshot: PlaybackQueueSnapshot): PlaybackQueueItem? {
            if (snapshot.items.isEmpty() || snapshot.currentIndex !in snapshot.items.indices) {
                return null
            }
            if (snapshot.repeatMode == RepeatMode.ONE) {
                return null
            }
            val currentSong = snapshot.items[snapshot.currentIndex].song
            val nextIndex = snapshot.currentIndex + 1
            val candidate = when {
                nextIndex in snapshot.items.indices -> snapshot.items[nextIndex]
                snapshot.repeatMode == RepeatMode.ALL -> snapshot.items.firstOrNull()
                else -> null
            } ?: return null

            return candidate.takeUnless { isSameTrack(currentSong, it.song) }
        }

        fun resolveNextQueueSong(snapshot: PlaybackQueueSnapshot): Song? =
            resolveNextPlayableItem(snapshot)?.song

        fun isSameTrack(first: Song?, second: Song?): Boolean =
            first != null && second != null &&
                first.serverId == second.serverId &&
                first.id == second.id

        fun isLocalSong(song: Song): Boolean {
            if (song.serverId.isLocalFolderId) return true
            val rawPath = song.path?.trim() ?: return false
            return rawPath.startsWith("file:", ignoreCase = true) ||
                rawPath.startsWith("content://", ignoreCase = true)
        }

        /**
         * Pure byte-budget estimator for preloading the first [durationSeconds] (default 15s) of
         * [song] under [transcodeProfile].
         *
         * - Known positive bitrate: `(bitRateKbps * 1000 / 8) * durationSeconds + 128 KiB`, clamped
         *   to `[256 KiB, 6 MiB]`, and capped to `song.sizeBytes` for original streams when known.
         * - Unknown/zero bitrate: format-aware estimate (`2 MiB` lossless, `640 KiB` compressed at
         *   15s, scaled proportionally for other durations and clamped to `[256 KiB, 6 MiB]`),
         *   capped to `song.sizeBytes` for original streams when known.
         */
        fun estimatePreloadBytesForDuration(
            song: Song,
            durationSeconds: Int = DEFAULT_PRELOAD_DURATION_SECONDS,
            transcodeProfile: TranscodeProfile = TranscodeProfile.WiFiDefault,
        ): Long {
            val safeDurationSec = durationSeconds.coerceAtLeast(1)
            val isTranscoded = !transcodeProfile.isOriginalStream
            if (isTranscoded) {
                val targetKbps = transcodeProfile.maxBitRateKbps
                return if (targetKbps > 0) {
                    computeBitrateEstimateBytes(targetKbps, safeDurationSec)
                } else {
                    computeFormatFallbackBytes(
                        isLossless = transcodeProfile.format.isLossless,
                        durationSeconds = safeDurationSec,
                    )
                }
            }

            val knownBitRateKbps = song.bitRateKbps?.takeIf { it > 0 }
            val estimate = if (knownBitRateKbps != null) {
                computeBitrateEstimateBytes(knownBitRateKbps, safeDurationSec)
            } else {
                computeFormatFallbackBytes(
                    isLossless = song.isLosslessAudio,
                    durationSeconds = safeDurationSec,
                )
            }

            return if (song.sizeBytes > 0L) {
                minOf(estimate, song.sizeBytes)
            } else {
                estimate
            }
        }

        internal fun isPrefixAlreadyCached(
            cache: Cache,
            cacheKey: String,
            targetBytes: Long,
        ): Boolean {
            if (targetBytes <= 0L) return true
            val contiguousPrefix = cache.getCachedLength(cacheKey, 0L, targetBytes)
            if (contiguousPrefix >= targetBytes) return true
            val contentLength = ContentMetadata.getContentLength(cache.getContentMetadata(cacheKey))
            if (contentLength > 0L && contentLength != C.LENGTH_UNSET.toLong()) {
                val effectiveTarget = minOf(targetBytes, contentLength)
                if (contiguousPrefix >= effectiveTarget) return true
                if (cache.getCachedBytes(cacheKey, 0L, effectiveTarget) >= effectiveTarget) return true
            }
            return cache.getCachedBytes(cacheKey, 0L, targetBytes) >= targetBytes
        }

        private fun computeBitrateEstimateBytes(bitRateKbps: Int, durationSeconds: Int): Long {
            val safeKbps = bitRateKbps.toLong().coerceAtMost(MAX_BITRATE_KBPS_FOR_MATH)
            val payloadBytes = (safeKbps * 1_000L / 8L) * durationSeconds.toLong()
            return (payloadBytes + HEADER_MARGIN_BYTES).coerceIn(MIN_PRELOAD_BYTES, MAX_PRELOAD_BYTES)
        }

        private fun computeFormatFallbackBytes(isLossless: Boolean, durationSeconds: Int): Long {
            val base15s = if (isLossless) {
                UNKNOWN_BITRATE_LOSSLESS_15S_BYTES
            } else {
                UNKNOWN_BITRATE_COMPRESSED_15S_BYTES
            }
            if (durationSeconds == DEFAULT_PRELOAD_DURATION_SECONDS) {
                return base15s
            }
            val scaled = (base15s * durationSeconds.toLong()) / DEFAULT_PRELOAD_DURATION_SECONDS.toLong()
            return scaled.coerceIn(MIN_PRELOAD_BYTES, MAX_PRELOAD_BYTES)
        }
    }
}
