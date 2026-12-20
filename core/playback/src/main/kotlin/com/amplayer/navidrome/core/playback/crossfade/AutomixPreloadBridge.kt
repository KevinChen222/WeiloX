package com.amplayer.navidrome.core.playback.crossfade

import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.ContentMetadata
import com.amplayer.navidrome.core.model.LocalCuePlaybackPath
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.model.TranscodeProfile
import com.amplayer.navidrome.core.playback.cache.HlsPrefetchPlanner
import com.amplayer.navidrome.core.playback.cache.InMemoryAdaptivePrefetchCache
import com.amplayer.navidrome.core.playback.cache.NextTrackStreamPreloader
import com.amplayer.navidrome.core.playback.cache.PlaybackStreamRequest
import com.amplayer.navidrome.core.playback.cache.ResolvedPluginStreamTelemetry
import com.amplayer.navidrome.core.playback.dsp.AutomixOutroStatsTap
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.source.ResolvedStreamMedia
import com.amplayer.navidrome.core.source.StreamMediaFormat
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.URI
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Stream-security & transport flags discovered without issuing any network call.
 */
internal data class AutomixStreamFlags(
    val isSabr: Boolean = false,
    val isDrm: Boolean = false,
    val isPreview: Boolean = false,
) {
    val requiresBypass: Boolean
        get() = isSabr || isDrm || isPreview

    operator fun plus(other: AutomixStreamFlags): AutomixStreamFlags = AutomixStreamFlags(
        isSabr = isSabr || other.isSabr,
        isDrm = isDrm || other.isDrm,
        isPreview = isPreview || other.isPreview,
    )
}

@UnstableApi
internal sealed interface AutomixNextTrackSourceResult {
    data class Available(
        val source: AutomixByteSource,
        val startPositionMs: Long = 0L,
    ) : AutomixNextTrackSourceResult

    data class Bypassed(val flags: AutomixStreamFlags) : AutomixNextTrackSourceResult

    data object NotBuffered : AutomixNextTrackSourceResult
}

internal sealed interface AutomixTransitionAnalysisState {
    data object Pending : AutomixTransitionAnalysisState
    data class Bypassed(val flags: AutomixStreamFlags) : AutomixTransitionAnalysisState
    data object NotBuffered : AutomixTransitionAnalysisState
    data class Ready(
        val outgoing: AutomixCueAnalysis?,
        val incoming: AutomixCueAnalysis?,
    ) : AutomixTransitionAnalysisState
}

/**
 * Narrow analyzer interface consumed by [com.amplayer.navidrome.core.playback.dsp.PlaybackEffectsCoordinator]
 * so both real MediaCodec/cache probing and deterministic JVM unit tests plug in cleanly.
 */
internal interface AutomixTransitionAnalyzer {
    fun peekOrStartAnalysis(
        transition: CrossfadeTransition,
        currentSong: Song,
        nextSong: Song,
        transcodeProfile: TranscodeProfile,
        qualityTier: AudioQualityTier?,
        currentDurationMs: Long,
        currentPositionMs: Long,
        isCurrentPreview: Boolean,
        liveOutroTap: AutomixOutroStatsTap?,
        onReady: () -> Unit,
    ): AutomixTransitionAnalysisState

    fun cancelPending()

    fun clear()
}

/**
 * Pure zero-HTTP bridge resolving locally-available intro/outro byte buffers from:
 * 1. Local storage / SAF URI / single-track CUE offset
 * 2. Permanent offline download (`offline_downloads`)
 * 3. `SimpleCache` prefix populated by [NextTrackStreamPreloader]
 * 4. `InMemoryAdaptivePrefetchCache` plaintext HLS `EXT-X-MAP` + first segment(s)
 */
@UnstableApi
internal object AutomixPreloadSourceBridge {

    const val MIN_SIMPLE_CACHE_PROBE_BYTES: Long = 64L * 1024L // 64 KiB
    const val MAX_SIMPLE_CACHE_PROBE_BYTES: Long = 2L * 1024L * 1024L // 2 MiB
    const val MAX_HLS_CONCAT_BYTES: Long = 2L * 1024L * 1024L // 2 MiB

    fun inspectStreamFlags(
        resolvedMedia: ResolvedStreamMedia?,
        telemetry: ResolvedPluginStreamTelemetry?,
        isPreviewObserved: Boolean = false,
    ): AutomixStreamFlags = AutomixStreamFlags(
        isSabr = resolvedMedia?.isSabr == true,
        isDrm = resolvedMedia?.drm != null,
        isPreview = isPreviewObserved || resolvedMedia?.isPreview == true || telemetry?.isPreview == true,
    )

    fun resolveNextTrackIntroSource(
        song: Song,
        transcodeProfile: TranscodeProfile,
        qualityTier: AudioQualityTier?,
        offlineFileLookup: (ServerId, String) -> File?,
        simpleCache: Cache?,
        adaptivePrefetchCache: InMemoryAdaptivePrefetchCache?,
        peekPluginStream: (PlaybackStreamRequest) -> ResolvedStreamMedia?,
        peekPluginTelemetry: (PlaybackStreamRequest) -> ResolvedPluginStreamTelemetry?,
    ): AutomixNextTrackSourceResult {
        // 1. Local file / SAF content URI / CUE offset
        resolveLocalSource(song)?.let { return it }

        // 2. Permanent offline download
        val offlineFile = offlineFileLookup(song.serverId, song.id)
        if (offlineFile != null && offlineFile.exists() && offlineFile.isFile && offlineFile.length() > 0L) {
            return AutomixNextTrackSourceResult.Available(AutomixByteSource.LocalFile(offlineFile))
        }

        val effectiveProfile = if (song.serverId.isPluginId) TranscodeProfile.WiFiDefault else transcodeProfile
        val effectiveQuality = if (song.serverId.isPluginId) {
            qualityTier ?: AudioQualityTier.HI_RES
        } else {
            qualityTier
        }
        val request = PlaybackStreamRequest(
            serverId = song.serverId,
            songId = song.id,
            transcodeProfile = effectiveProfile,
            durationMs = song.durationMs,
            qualityTier = effectiveQuality,
        )

        // 3. Plugin streams: check SABR / DRM / Preview bypass first, then plaintext HLS RAM prefetch.
        if (song.serverId.isPluginId) {
            val resolved = peekPluginStream(request)
            val telemetry = peekPluginTelemetry(request)
            val flags = inspectStreamFlags(resolved, telemetry)
            if (flags.requiresBypass) {
                return AutomixNextTrackSourceResult.Bypassed(flags)
            }
            if (resolved != null && resolved.effectiveStreamFormat == StreamMediaFormat.HLS) {
                return resolvePlaintextHlsIntroFromRam(
                    request = request,
                    resolved = resolved,
                    prefetchCache = adaptivePrefetchCache,
                )
            }
            if (resolved != null && resolved.effectiveStreamFormat == StreamMediaFormat.DASH) {
                // DASH prewarm stores manifest only, not audio segments.
                return AutomixNextTrackSourceResult.NotBuffered
            }
        }

        // 4. SimpleCache prefix (populated by NextTrackStreamPreloader, strictly read-only)
        val cache = simpleCache ?: return AutomixNextTrackSourceResult.NotBuffered
        val cacheKey = request.cacheKey
        val contentLength = ContentMetadata.getContentLength(cache.getContentMetadata(cacheKey))
        val cachedPrefix = cache.getCachedLength(cacheKey, 0L, MAX_SIMPLE_CACHE_PROBE_BYTES)
        val hasCompleteSmallFile = contentLength > 0L && cachedPrefix >= contentLength
        if (cachedPrefix >= MIN_SIMPLE_CACHE_PROBE_BYTES || hasCompleteSmallFile) {
            return AutomixNextTrackSourceResult.Available(
                source = AutomixByteSource.ReadOnlySimpleCache(
                    cache = cache,
                    cacheKey = cacheKey,
                    maxReadableBytes = cachedPrefix.coerceAtMost(MAX_SIMPLE_CACHE_PROBE_BYTES),
                    totalContentLength = if (hasCompleteSmallFile) contentLength else C.LENGTH_UNSET.toLong(),
                ),
            )
        }

        return AutomixNextTrackSourceResult.NotBuffered
    }

    internal data class ResolvedOutroSource(
        val source: AutomixByteSource,
        val seekStartPositionMs: Long,
        val trackBaseOffsetMs: Long = 0L,
    )

    /**
     * Resolves a local/offline/fully-cached byte source for the current track's tail (`12s–15s`),
     * returning `null` for streaming tracks so the caller uses [AutomixOutroStatsTap] instead.
     */
    fun resolveCurrentTrackOutroSource(
        song: Song,
        transcodeProfile: TranscodeProfile,
        qualityTier: AudioQualityTier?,
        currentDurationMs: Long,
        offlineFileLookup: (ServerId, String) -> File?,
        simpleCache: Cache?,
    ): ResolvedOutroSource? {
        val outroStartMs = (currentDurationMs - AndroidMediaCodecAutomixDecoder.OUTRO_PROBE_WINDOW_MS)
            .coerceAtLeast(0L)

        // 1. Local file / content URI
        val local = resolveLocalSource(song)
        if (local is AutomixNextTrackSourceResult.Available) {
            return ResolvedOutroSource(
                source = local.source,
                seekStartPositionMs = local.startPositionMs + outroStartMs,
                trackBaseOffsetMs = local.startPositionMs,
            )
        }

        // 2. Permanent offline download
        val offlineFile = offlineFileLookup(song.serverId, song.id)
        if (offlineFile != null && offlineFile.exists() && offlineFile.isFile && offlineFile.length() > 0L) {
            return ResolvedOutroSource(
                source = AutomixByteSource.LocalFile(offlineFile),
                seekStartPositionMs = outroStartMs,
            )
        }

        // 3. Fully cached track in SimpleCache (only when complete contentLength is present locally)
        val cache = simpleCache ?: return null
        val effectiveProfile = if (song.serverId.isPluginId) TranscodeProfile.WiFiDefault else transcodeProfile
        val effectiveQuality = if (song.serverId.isPluginId) {
            qualityTier ?: AudioQualityTier.HI_RES
        } else {
            qualityTier
        }
        val request = PlaybackStreamRequest(
            serverId = song.serverId,
            songId = song.id,
            transcodeProfile = effectiveProfile,
            durationMs = song.durationMs,
            qualityTier = effectiveQuality,
        )
        val contentLength = ContentMetadata.getContentLength(cache.getContentMetadata(request.cacheKey))
        if (contentLength > 0L && cache.getCachedBytes(request.cacheKey, 0L, contentLength) >= contentLength) {
            return ResolvedOutroSource(
                source = AutomixByteSource.ReadOnlySimpleCache(
                    cache = cache,
                    cacheKey = request.cacheKey,
                    maxReadableBytes = contentLength,
                    totalContentLength = contentLength,
                ),
                seekStartPositionMs = outroStartMs,
            )
        }

        return null
    }

    internal fun resolvePlaintextHlsIntroFromRam(
        request: PlaybackStreamRequest,
        resolved: ResolvedStreamMedia,
        prefetchCache: InMemoryAdaptivePrefetchCache?,
    ): AutomixNextTrackSourceResult {
        val cache = prefetchCache ?: return AutomixNextTrackSourceResult.NotBuffered
        val qualityTier = request.effectiveQualityTier
        val firstManifest = cache.read(
            serverId = request.serverId,
            songId = request.songId,
            uri = resolved.uri,
            qualityTier = qualityTier,
        ) ?: return AutomixNextTrackSourceResult.NotBuffered

        val firstText = firstManifest.copySlice().toString(Charsets.UTF_8)
        val mediaPlaylistUrl: String
        val mediaPlaylistText: String
        if (HlsPrefetchPlanner.isMasterPlaylist(firstText)) {
            val variantUrl = HlsPrefetchPlanner.selectBestAudioVariantUri(
                masterUrl = resolved.uri,
                playlistText = firstText,
            ) ?: return AutomixNextTrackSourceResult.NotBuffered
            val variantEntry = cache.read(
                serverId = request.serverId,
                songId = request.songId,
                uri = variantUrl,
                qualityTier = qualityTier,
            ) ?: return AutomixNextTrackSourceResult.NotBuffered
            mediaPlaylistUrl = variantUrl
            mediaPlaylistText = variantEntry.copySlice().toString(Charsets.UTF_8)
        } else {
            mediaPlaylistUrl = resolved.uri
            mediaPlaylistText = firstText
        }

        if (isEncryptedHlsPlaylist(mediaPlaylistText)) {
            return AutomixNextTrackSourceResult.Bypassed(AutomixStreamFlags(isDrm = true))
        }

        val plan = HlsPrefetchPlanner.planMediaPlaylist(
            mediaPlaylistUrl = mediaPlaylistUrl,
            playlistText = mediaPlaylistText,
            targetDurationSeconds = 12.0,
            maxSegments = 2,
        )
        if (plan.segments.isEmpty()) return AutomixNextTrackSourceResult.NotBuffered

        val out = ByteArrayOutputStream()
        var totalBytes = 0L

        plan.initMap?.let { initTarget ->
            val initSlice = readHlsTargetFromRam(cache, request, initTarget) ?: return AutomixNextTrackSourceResult.NotBuffered
            if (initSlice.length.toLong() > MAX_HLS_CONCAT_BYTES) return AutomixNextTrackSourceResult.NotBuffered
            out.write(initSlice.bytes, initSlice.offset, initSlice.length)
            totalBytes += initSlice.length.toLong()
        }

        var appendedSegments = 0
        for (segment in plan.segments) {
            val segSlice = readHlsTargetFromRam(cache, request, segment) ?: break
            if (totalBytes + segSlice.length.toLong() > MAX_HLS_CONCAT_BYTES) {
                if (appendedSegments == 0) return AutomixNextTrackSourceResult.NotBuffered
                break
            }
            out.write(segSlice.bytes, segSlice.offset, segSlice.length)
            totalBytes += segSlice.length.toLong()
            appendedSegments++
        }

        if (appendedSegments == 0 || totalBytes <= 0L) {
            return AutomixNextTrackSourceResult.NotBuffered
        }
        return AutomixNextTrackSourceResult.Available(
            source = AutomixByteSource.MemoryBytes(
                bytes = out.toByteArray(),
                label = "hls:${request.songId}",
            ),
        )
    }

    internal fun isEncryptedHlsPlaylist(playlistText: String): Boolean {
        for (rawLine in playlistText.lineSequence()) {
            val line = rawLine.trim()
            if (line.startsWith("#EXT-X-KEY:", ignoreCase = true) ||
                line.startsWith("#EXT-X-SESSION-KEY:", ignoreCase = true)
            ) {
                val attrs = HlsPrefetchPlanner.parseAttributes(line.substringAfter(':'))
                val method = attrs["METHOD"]?.trim()
                if (!method.isNullOrEmpty() && !method.equals("NONE", ignoreCase = true)) {
                    return true
                }
            }
        }
        return false
    }

    private fun readHlsTargetFromRam(
        cache: InMemoryAdaptivePrefetchCache,
        request: PlaybackStreamRequest,
        target: HlsPrefetchPlanner.HlsFetchTarget,
    ): InMemoryAdaptivePrefetchCache.PrefetchReadResult? {
        val range = target.byteRange
        return cache.read(
            serverId = request.serverId,
            songId = request.songId,
            uri = target.uri,
            position = range?.offset ?: 0L,
            length = range?.length ?: C.LENGTH_UNSET.toLong(),
            qualityTier = request.effectiveQualityTier,
        )
    }

    private fun resolveLocalSource(song: Song): AutomixNextTrackSourceResult? {
        val rawPath = song.path?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val cue = LocalCuePlaybackPath.decode(rawPath)
        val effectiveUri = cue?.sourceUri ?: rawPath
        val cueStartMs = cue?.startMs ?: 0L
        return when {
            effectiveUri.startsWith("content://", ignoreCase = true) ->
                AutomixNextTrackSourceResult.Available(
                    source = AutomixByteSource.ContentUri(effectiveUri),
                    startPositionMs = cueStartMs,
                )

            effectiveUri.startsWith("file:", ignoreCase = true) -> {
                val file = runCatching { File(URI(effectiveUri)) }.getOrNull()
                if (file != null && file.exists() && file.isFile && file.length() > 0L) {
                    AutomixNextTrackSourceResult.Available(
                        source = AutomixByteSource.LocalFile(file),
                        startPositionMs = cueStartMs,
                    )
                } else {
                    null
                }
            }

            song.serverId.isLocalFolderId -> {
                val file = File(effectiveUri)
                if (file.exists() && file.isFile && file.length() > 0L) {
                    AutomixNextTrackSourceResult.Available(
                        source = AutomixByteSource.LocalFile(file),
                        startPositionMs = cueStartMs,
                    )
                } else {
                    null
                }
            }

            else -> null
        }
    }
}

/**
 * Low-priority background coordinator managing single-flight Automix cue analysis with a bounded
 * 16-entry metadata LRU cache and zero idle work when paused or stopped.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@UnstableApi
internal class AutomixAnalysisCoordinator(
    private val decoder: AutomixCueDecoder,
    private val offlineFileLookup: (ServerId, String) -> File?,
    private val simpleCache: Cache?,
    private val adaptivePrefetchCache: InMemoryAdaptivePrefetchCache?,
    private val peekPluginStream: (PlaybackStreamRequest) -> ResolvedStreamMedia? = { null },
    private val peekPluginTelemetry: (PlaybackStreamRequest) -> ResolvedPluginStreamTelemetry? = { null },
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(1),
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + ioDispatcher),
    private val ownsScope: Boolean = false,
) : AutomixTransitionAnalyzer {

    private data class CueCacheKey(
        val serverId: ServerId,
        val songId: String,
        val durationMs: Long,
        val isOutro: Boolean,
    )

    private val lock = Any()
    private val cueLru = object : LinkedHashMap<CueCacheKey, AutomixCueAnalysis>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<CueCacheKey, AutomixCueAnalysis>?): Boolean =
            size > MAX_CACHED_ANALYSES
    }
    private val attemptedIntroMisses = HashSet<String>()
    private var activeTransitionKey: String? = null
    private var activeJob: Job? = null

    override fun peekOrStartAnalysis(
        transition: CrossfadeTransition,
        currentSong: Song,
        nextSong: Song,
        transcodeProfile: TranscodeProfile,
        qualityTier: AudioQualityTier?,
        currentDurationMs: Long,
        currentPositionMs: Long,
        isCurrentPreview: Boolean,
        liveOutroTap: AutomixOutroStatsTap?,
        onReady: () -> Unit,
    ): AutomixTransitionAnalysisState {
        // 1. Check current track stream flags first (zero HTTP)
        val currentFlags = inspectCurrentTrackFlags(currentSong, transcodeProfile, qualityTier, isCurrentPreview)
        if (currentFlags.requiresBypass) {
            return AutomixTransitionAnalysisState.Bypassed(currentFlags)
        }

        // 2. Check next track intro source / flags (zero HTTP)
        val nextKey = CueCacheKey(nextSong.serverId, nextSong.id, nextSong.durationMs, isOutro = false)
        val currentKey = CueCacheKey(currentSong.serverId, currentSong.id, currentDurationMs, isOutro = true)
        val transitionKey = "${transition.currentId}->${transition.nextId}"

        val cachedIncoming: AutomixCueAnalysis?
        val cachedOutgoing: AutomixCueAnalysis?
        val previouslyFailedIntro: Boolean
        synchronized(lock) {
            cachedIncoming = cueLru[nextKey]
            cachedOutgoing = cueLru[currentKey]
            previouslyFailedIntro = transitionKey in attemptedIntroMisses
        }

        val resolvedNextSource = if (cachedIncoming == null) {
            AutomixPreloadSourceBridge.resolveNextTrackIntroSource(
                song = nextSong,
                transcodeProfile = transcodeProfile,
                qualityTier = qualityTier,
                offlineFileLookup = offlineFileLookup,
                simpleCache = simpleCache,
                adaptivePrefetchCache = adaptivePrefetchCache,
                peekPluginStream = peekPluginStream,
                peekPluginTelemetry = peekPluginTelemetry,
            )
        } else {
            null
        }

        when (resolvedNextSource) {
            is AutomixNextTrackSourceResult.Bypassed ->
                return AutomixTransitionAnalysisState.Bypassed(currentFlags + resolvedNextSource.flags)
            AutomixNextTrackSourceResult.NotBuffered ->
                return AutomixTransitionAnalysisState.NotBuffered
            else -> Unit
        }

        if (cachedIncoming != null) {
            val outgoing = cachedOutgoing ?: liveOutroTap?.snapshotAnalysis(currentPositionMs)
            return AutomixTransitionAnalysisState.Ready(
                outgoing = outgoing,
                incoming = cachedIncoming,
            )
        }

        if (previouslyFailedIntro) {
            return AutomixTransitionAnalysisState.NotBuffered
        }

        val nextSourceAvailable = resolvedNextSource as? AutomixNextTrackSourceResult.Available
            ?: return AutomixTransitionAnalysisState.NotBuffered

        val outroSource = if (cachedOutgoing == null) {
            AutomixPreloadSourceBridge.resolveCurrentTrackOutroSource(
                song = currentSong,
                transcodeProfile = transcodeProfile,
                qualityTier = qualityTier,
                currentDurationMs = currentDurationMs,
                offlineFileLookup = offlineFileLookup,
                simpleCache = simpleCache,
            )
        } else {
            null
        }

        synchronized(lock) {
            if (activeTransitionKey == transitionKey && activeJob?.isActive == true) {
                return AutomixTransitionAnalysisState.Pending
            }
            activeJob?.cancel()
            activeTransitionKey = transitionKey
            activeJob = scope.launch {
                try {
                    val decodedIncoming = decoder.analyzeWindow(
                        source = nextSourceAvailable.source,
                        startPositionMs = nextSourceAvailable.startPositionMs,
                        maxDurationMs = AndroidMediaCodecAutomixDecoder.INTRO_PROBE_WINDOW_MS,
                        analyzeIntro = true,
                        analyzeOutro = false,
                        trackBaseOffsetMs = nextSourceAvailable.startPositionMs,
                    )
                    val decodedOutgoing = if (outroSource != null) {
                        decoder.analyzeWindow(
                            source = outroSource.source,
                            startPositionMs = outroSource.seekStartPositionMs,
                            maxDurationMs = AndroidMediaCodecAutomixDecoder.OUTRO_PROBE_WINDOW_MS,
                            analyzeIntro = false,
                            analyzeOutro = true,
                            trackBaseOffsetMs = outroSource.trackBaseOffsetMs,
                        )
                    } else {
                        null
                    }
                    synchronized(lock) {
                        if (decodedIncoming != null) {
                            cueLru[nextKey] = decodedIncoming
                        } else {
                            attemptedIntroMisses.add(transitionKey)
                        }
                        if (decodedOutgoing != null) {
                            cueLru[currentKey] = decodedOutgoing
                        }
                    }
                    onReady()
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    synchronized(lock) {
                        attemptedIntroMisses.add(transitionKey)
                    }
                    onReady()
                } finally {
                    synchronized(lock) {
                        if (activeTransitionKey == transitionKey) {
                            activeJob = null
                        }
                    }
                }
            }
        }
        return AutomixTransitionAnalysisState.Pending
    }

    override fun cancelPending() {
        val jobToCancel: Job?
        synchronized(lock) {
            jobToCancel = activeJob
            activeJob = null
            activeTransitionKey = null
        }
        jobToCancel?.cancel()
    }

    override fun clear() {
        cancelPending()
        synchronized(lock) {
            cueLru.clear()
            attemptedIntroMisses.clear()
        }
    }

    fun close() {
        clear()
        if (ownsScope) scope.cancel()
    }

    private fun inspectCurrentTrackFlags(
        song: Song,
        transcodeProfile: TranscodeProfile,
        qualityTier: AudioQualityTier?,
        isCurrentPreview: Boolean,
    ): AutomixStreamFlags {
        if (!song.serverId.isPluginId) {
            return AutomixStreamFlags(isPreview = isCurrentPreview)
        }
        val effectiveQuality = qualityTier ?: AudioQualityTier.HI_RES
        val request = PlaybackStreamRequest(
            serverId = song.serverId,
            songId = song.id,
            transcodeProfile = TranscodeProfile.WiFiDefault,
            durationMs = song.durationMs,
            qualityTier = effectiveQuality,
        )
        return AutomixPreloadSourceBridge.inspectStreamFlags(
            resolvedMedia = peekPluginStream(request),
            telemetry = peekPluginTelemetry(request),
            isPreviewObserved = isCurrentPreview,
        )
    }

    private companion object {
        private const val MAX_CACHED_ANALYSES: Int = 16
    }
}
