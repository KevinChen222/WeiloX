package com.amplayer.navidrome.core.playback.cache

import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheKeyFactory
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

/**
 * Speculatively preloads the next playable queue track after the current track settles into
 * `STATE_READY` + playing:
 * - Progressive non-DRM tracks preload into the shared Media3 `SimpleCache`.
 * - Adaptive (`HLS`/`DASH`) and DRM tracks pre-resolve `getMediaSource`, warm `#EXT-X-MAP` +
 *   initial encrypted segment(s) into [InMemoryAdaptivePrefetchCache] (skipping segments already in
 *   the isolated encrypted segment disk cache), and optionally pre-acquire a guarded single-slot
 *   `DrmSession` via [NextTrackDrmPrewarmer] only when entering the near-end handoff window.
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
    private val drmPrewarmer: NextTrackDrmPrewarmer? = null,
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
        drmPrewarmer: NextTrackDrmPrewarmer? = null,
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
        drmPrewarmer = drmPrewarmer,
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

    private data class ResolvedAdaptiveTarget(
        val targetKey: PreloadTargetKey,
        val request: PlaybackStreamRequest,
        val resolved: ResolvedStreamMedia,
        val widevinePsshBytes: ByteArray?,
    )

    private val lock = Any()
    private var activeJob: Job? = null
    private var activeCancelAction: AtomicReference<(() -> Unit)?>? = null
    private var activeCanceledFlag: AtomicBoolean? = null
    private var activeOrAttemptedKey: PreloadTargetKey? = null
    private var preHandoffRefreshAttemptedKey: PreloadTargetKey? = null
    private var nonRefreshableKey: PreloadTargetKey? = null
    private var lastResolvedAdaptiveTarget: ResolvedAdaptiveTarget? = null
    private var latestRemainingMs: Long? = null

    /**
     * Reconciles the current playback state with the active preload job. Safe to call repeatedly
     * from the main thread: performs no blocking I/O and is a no-op when the target is unchanged.
     */
    fun updatePlaybackContext(context: NextTrackPreloadContext) {
        val nextSong = context.nextSong
        if (nextSong == null) {
            cancelWithDrmPolicy(
                preserveForActiveTrack = context.isReadyAndPlaying,
                currentSong = context.currentSong,
                reason = "no_next_song",
            )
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
            cancelWithDrmPolicy(
                preserveForActiveTrack = context.isReadyAndPlaying,
                currentSong = currentSong,
                reason = if (!context.isReadyAndPlaying) "playback_not_active" else "not_eligible",
            )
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
        var drmTargetToPrewarm: ResolvedAdaptiveTarget? = null
        var releaseDrmForTargetChange = false
        synchronized(lock) {
            latestRemainingMs = context.currentTrackRemainingMs
            val skipSettleDelay: Boolean
            if (activeOrAttemptedKey == targetKey) {
                val savedAdaptive = lastResolvedAdaptiveTarget?.takeIf { it.targetKey == targetKey }
                if (savedAdaptive != null &&
                    savedAdaptive.resolved.drm != null &&
                    drmPrewarmer?.isWithinHandoffWindow(context.currentTrackRemainingMs) == true
                ) {
                    drmTargetToPrewarm = savedAdaptive
                }
                val canRefreshBeforeHandoff = context.approachingTransition &&
                    nextSong.serverId.isPluginId &&
                    activeJob == null &&
                    preHandoffRefreshAttemptedKey != targetKey &&
                    nonRefreshableKey != targetKey
                if (!canRefreshBeforeHandoff) {
                    drmTargetToPrewarm?.let { saved ->
                        triggerDrmPrewarmAsync(saved, context.currentTrackRemainingMs)
                    }
                    return
                }
                preHandoffRefreshAttemptedKey = targetKey
                skipSettleDelay = true
            } else {
                preHandoffRefreshAttemptedKey = null
                nonRefreshableKey = null
                lastResolvedAdaptiveTarget = null
                releaseDrmForTargetChange = true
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

        if (releaseDrmForTargetChange) {
            drmPrewarmer?.releaseUnlessMatching(
                preserveServerId = currentSong?.serverId,
                preserveSongId = currentSong?.id,
                reason = "target_changed",
            )
        }
        drmTargetToPrewarm?.let { saved ->
            triggerDrmPrewarmAsync(saved, context.currentTrackRemainingMs)
        }
        cancelActionToInvoke?.let { runCatching { it() } }
        jobToCancel?.cancel()
    }

    /** Cancels any pending or in-flight preload immediately and resets attempt deduplication. */
    fun cancel() {
        cancelWithDrmPolicy(preserveForActiveTrack = false, currentSong = null, reason = "preloader_canceled")
    }

    private fun cancelWithDrmPolicy(
        preserveForActiveTrack: Boolean,
        currentSong: Song?,
        reason: String,
    ) {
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
            lastResolvedAdaptiveTarget = null
            latestRemainingMs = null
        }
        if (preserveForActiveTrack && currentSong != null) {
            drmPrewarmer?.releaseUnlessMatching(currentSong.serverId, currentSong.id, reason)
        } else {
            drmPrewarmer?.release(reason)
        }
        cancelActionToInvoke?.let { runCatching { it() } }
        jobToCancel?.cancel()
    }

    /** Clears strictly in-memory adaptive/DRM prefetch entries for [serverId] (or all if `null`). */
    fun clearPrefetchCache(serverId: ServerId? = null) {
        adaptivePrewarmer?.clearPrefetchCache(serverId)
        if (serverId == null) {
            drmPrewarmer?.release("prefetch_cache_cleared")
        } else {
            drmPrewarmer?.releaseForServer(serverId, "server_prefetch_cleared")
        }
    }

    override fun close() {
        cancel()
        adaptivePrewarmer?.clearPrefetchCache(null)
        drmPrewarmer?.release("preloader_closed")
        if (ownsScope) {
            scope.cancel()
        }
    }

    private fun triggerDrmPrewarmAsync(saved: ResolvedAdaptiveTarget, remainingMs: Long?) {
        val prewarmer = drmPrewarmer ?: return
        if (!prewarmer.isWithinHandoffWindow(remainingMs)) return
        scope.launch {
            val stillCurrent = synchronized(lock) { activeOrAttemptedKey == saved.targetKey }
            if (!stillCurrent) return@launch
            prewarmer.prewarmIfEligible(
                request = saved.request,
                resolved = saved.resolved,
                remainingMs = remainingMs,
                psshBytes = saved.widevinePsshBytes,
            )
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
                val (saved, remMs) = synchronized(lock) { lastResolvedAdaptiveTarget to latestRemainingMs }
                if (saved != null && saved.targetKey == targetKey && saved.resolved.drm != null) {
                    drmPrewarmer?.prewarmIfEligible(saved.request, saved.resolved, remMs, saved.widevinePsshBytes)
                }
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
                    if (!memoryAllowed || !resolved.effectiveAllowAdaptivePrewarm) {
                        markNonRefreshable(targetKey)
                        return
                    }
                    val prewarmer = adaptivePrewarmer ?: return
                    onAdaptiveStreamPrewarmed?.invoke(request, resolved)
                    currentCoroutineContext().ensureActive()
                    val result = prewarmer.prewarm(
                        request = request,
                        resolved = resolved,
                        onCancelHandle = registerCancelHandle,
                    )
                    val savedTarget = ResolvedAdaptiveTarget(
                        targetKey = targetKey,
                        request = request,
                        resolved = resolved,
                        widevinePsshBytes = result.widevinePsshBytes,
                    )
                    val remainingAtCompletion = synchronized(lock) {
                        if (activeOrAttemptedKey == targetKey) {
                            lastResolvedAdaptiveTarget = savedTarget
                            latestRemainingMs
                        } else {
                            null
                        }
                    }
                    if (resolved.drm != null && drmPrewarmer?.isWithinHandoffWindow(remainingAtCompletion) == true) {
                        drmPrewarmer.prewarmIfEligible(
                            request = request,
                            resolved = resolved,
                            remainingMs = remainingAtCompletion,
                            psshBytes = result.widevinePsshBytes,
                        )
                    }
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
        const val HEADER_MARGIN_BYTES: Long = 131_072L
        const val MIN_PRELOAD_BYTES: Long = 262_144L
        const val MAX_PRELOAD_BYTES: Long = 6L * 1024L * 1024L
        const val UNKNOWN_BITRATE_LOSSLESS_15S_BYTES: Long = 2L * 1024L * 1024L
        const val UNKNOWN_BITRATE_COMPRESSED_15S_BYTES: Long = 640L * 1024L

        fun resolveEffectivePreloadDurationSeconds(
            basePreloadDurationSeconds: Int = DEFAULT_PRELOAD_DURATION_SECONDS,
            crossfadeDurationSec: Int = 0,
        ): Int = NextTrackPreloadBudget.resolveEffectivePreloadDurationSeconds(
            basePreloadDurationSeconds = basePreloadDurationSeconds,
            crossfadeDurationSec = crossfadeDurationSec,
        )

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

        fun estimatePreloadBytesForDuration(
            song: Song,
            durationSeconds: Int = DEFAULT_PRELOAD_DURATION_SECONDS,
            transcodeProfile: TranscodeProfile = TranscodeProfile.WiFiDefault,
        ): Long = NextTrackPreloadBudget.estimatePreloadBytesForDuration(
            song = song,
            durationSeconds = durationSeconds,
            transcodeProfile = transcodeProfile,
        )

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
    }
}
