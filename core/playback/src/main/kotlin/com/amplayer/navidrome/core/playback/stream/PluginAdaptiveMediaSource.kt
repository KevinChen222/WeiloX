package com.amplayer.navidrome.core.playback.stream

import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.dash.DashMediaSource
import androidx.media3.exoplayer.dash.DefaultDashChunkSource
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.CompositeMediaSource
import androidx.media3.exoplayer.source.ForwardingTimeline
import androidx.media3.exoplayer.source.MediaPeriod
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.upstream.Allocator
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.extractor.ExtractorsFactory
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.playback.PlaybackAudioSourceObservation
import com.amplayer.navidrome.core.playback.cache.InMemoryAdaptivePrefetchCache
import com.amplayer.navidrome.core.playback.cache.PlaybackStreamRequest
import com.amplayer.navidrome.core.playback.cache.ResolvedPluginStreamTelemetry
import com.amplayer.navidrome.core.playback.cache.StreamResolvingDataSourceFactory
import com.amplayer.navidrome.core.playback.stream.drm.DrmSessionDiagnosticTracker
import com.amplayer.navidrome.core.playback.stream.sabr.SabrErrorKind
import com.amplayer.navidrome.core.playback.stream.sabr.SabrMediaSource
import com.amplayer.navidrome.core.playback.stream.sabr.SabrSessionController
import com.amplayer.navidrome.core.playback.stream.sabr.SabrSessionException
import com.amplayer.navidrome.core.playback.stream.sabr.SabrSessionReloader
import com.amplayer.navidrome.core.playback.stream.sabr.SabrTrackSelector
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.source.NoOpPluginDiagnosticLogger
import com.amplayer.navidrome.core.source.PluginDiagnosticLogger
import com.amplayer.navidrome.core.source.PluginDrmLicenseResolver
import com.amplayer.navidrome.core.source.PluginLogCategory
import com.amplayer.navidrome.core.source.PluginLogLevel
import com.amplayer.navidrome.core.source.PluginOutboundUrlGuard
import com.amplayer.navidrome.core.source.ResolvedStreamMedia
import com.amplayer.navidrome.core.source.SabrResolutionHints
import com.amplayer.navidrome.core.source.StreamMediaFormat
import java.io.IOException
import java.net.URI
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import okhttp3.Call
import okhttp3.OkHttpClient

/**
 * Lazy [CompositeMediaSource] wrapper for `amplayer://stream` plugin media items.
 *
 * Resolves [ResolvedStreamMedia] asynchronously off the playback/main thread during
 * [prepareSourceInternal] and attaches the concrete child [MediaSource] on the playback thread:
 * - [StreamMediaFormat.HLS] -> [HlsMediaSource] (bypassing `SimpleCache`)
 * - [StreamMediaFormat.DASH] -> [DashMediaSource] (bypassing `SimpleCache`)
 * - [StreamMediaFormat.SABR] -> [SabrMediaSource] (non-live, non-DRM VoD audio, strictly no-store)
 * - [StreamMediaFormat.PROGRESSIVE] -> [ProgressiveMediaSource] with [AudioExtractorsFactory]
 *   (bypassing `SimpleCache` whenever `drm != null` or `!resolved.allowAudioByteCache`)
 * - When `resolved.drm != null` -> attaches [PluginDrmSessionManagerFactory] + [PluginMediaDrmCallback]
 * - Wraps with [DurationInjectingMediaSource] only for non-preview streams with known catalog duration
 *   so preview clips always display their actual decoded clip duration rather than full song metadata.
 */
@UnstableApi
internal class PluginAdaptiveMediaSource(
    private val mediaItem: MediaItem,
    private val request: PlaybackStreamRequest,
    private val injectedDurationMs: Long,
    private val streamResolvingFactory: StreamResolvingDataSourceFactory,
    private val cacheableProgressiveDataSourceFactory: DataSource.Factory,
    private val directProgressiveDataSourceFactory: DataSource.Factory,
    private val pluginOkHttpClient: OkHttpClient,
    private val drmLicenseResolver: PluginDrmLicenseResolver?,
    private val loadErrorHandlingPolicy: LoadErrorHandlingPolicy,
    private val extractorsFactory: ExtractorsFactory,
    private val sourceObservation: PlaybackAudioSourceObservation? = null,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val resolveTimeoutMs: Long = StreamResolvingDataSourceFactory.DEFAULT_RESOLVE_TIMEOUT_MS,
    private val playbackThreadPoster: ((() -> Unit) -> Unit)? = null,
    private val adaptivePrefetchCache: InMemoryAdaptivePrefetchCache? = null,
    private val diagnosticLogger: PluginDiagnosticLogger = NoOpPluginDiagnosticLogger,
    private val outboundUrlGuard: PluginOutboundUrlGuard = PluginOutboundUrlGuard.DEFAULT,
    private val allowLoopbackSabrHttpForTests: Boolean = false,
) : CompositeMediaSource<Unit>() {

    private var currentMediaItem: MediaItem = mediaItem
    private var resolveScope: CoroutineScope? = null
    private var resolveJob: Job? = null
    private var playbackHandler: Handler? = null
    private var activeChildSource: MediaSource? = null
    private var activeDrmCallback: PluginMediaDrmCallback? = null
    private var activeDrmMetadataStore: DrmKeySessionMetadataStore? = null
    private var activeDrmTracker: DrmSessionDiagnosticTracker? = null
    private var preparationError: IOException? = null
    private var isReleased: Boolean = true

    @Synchronized
    override fun getMediaItem(): MediaItem = currentMediaItem

    override fun canUpdateMediaItem(mediaItem: MediaItem): Boolean {
        val existing = getMediaItem()
        val existingLocal = existing.localConfiguration ?: return false
        val newLocal = mediaItem.localConfiguration ?: return false
        // Support in-place MediaMetadata updates (e.g. artwork/lyrics overlays) without tearing
        // down active HLS/DASH/DRM sessions, while forcing a full MediaSource rebuild whenever
        // retry/fallback allocates a fresh observation tag or changes stream URI/cache key.
        return existing.mediaId == mediaItem.mediaId &&
            existingLocal.uri == newLocal.uri &&
            existingLocal.mimeType == newLocal.mimeType &&
            existingLocal.customCacheKey == newLocal.customCacheKey &&
            existingLocal.drmConfiguration == newLocal.drmConfiguration &&
            existingLocal.streamKeys == newLocal.streamKeys &&
            existingLocal.tag === newLocal.tag &&
            existing.liveConfiguration == mediaItem.liveConfiguration
    }

    @Synchronized
    override fun updateMediaItem(mediaItem: MediaItem) {
        currentMediaItem = mediaItem
    }

    override fun prepareSourceInternal(mediaTransferListener: TransferListener?) {
        super.prepareSourceInternal(mediaTransferListener)
        val poster: (() -> Unit) -> Unit = playbackThreadPoster ?: run {
            val handler = Handler(Looper.myLooper() ?: Looper.getMainLooper())
            playbackHandler = handler
            { block -> handler.post(block) }
        }
        launchStreamResolve(poster)
    }

    internal fun launchStreamResolve(poster: (() -> Unit) -> Unit) {
        isReleased = false
        preparationError = null
        activeChildSource = null
        activeDrmCallback?.cancel()
        activeDrmCallback = null
        activeDrmMetadataStore?.clear()
        activeDrmMetadataStore = null
        activeDrmTracker?.clearPendingProvisionFailure()
        activeDrmTracker = null

        resolveJob?.cancel()
        val scope = CoroutineScope(SupervisorJob() + ioDispatcher)
        resolveScope = scope
        val sessionCorrelationId = SabrSessionController.newCorrelationId()
        resolveJob = scope.launch {
            val outcome = try {
                val resolvedOutcome = withTimeout(resolveTimeoutMs) {
                    streamResolvingFactory.resolvePluginStreamWithContext(
                        request = request,
                        forceRefresh = false,
                        sabrHints = SabrResolutionHints(
                            version = SabrResolutionHints.SUPPORTED_VERSION,
                            audioContainers = SabrResolutionHints.DEFAULT_AUDIO_CONTAINERS,
                            sessionCorrelationId = sessionCorrelationId,
                        ),
                    )
                }
                if (resolvedOutcome != null) {
                    Result.success(resolvedOutcome)
                } else {
                    Result.failure(
                        IOException(
                            "Unable to resolve plugin stream for song=${request.songId} server=${request.serverId.value}",
                        ),
                    )
                }
            } catch (timeout: TimeoutCancellationException) {
                coroutineContext.ensureActive()
                Result.failure(
                    IOException(
                        "Timed out resolving plugin stream for server=${request.serverId.value}",
                        timeout,
                    ),
                )
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Throwable) {
                Result.failure(error)
            }

            poster {
                if (isReleased) return@poster
                outcome.onSuccess { resolvedOutcome ->
                    attachResolvedChildSourceOnPlaybackThread(resolvedOutcome, sessionCorrelationId)
                }.onFailure { error ->
                    diagnosticLogger.log(
                        level = PluginLogLevel.ERROR,
                        category = PluginLogCategory.STREAM,
                        pluginId = request.serverId.pluginIdOrNull,
                        event = "adaptive_prepare_failed",
                        message = "Failed preparing plugin media source for song=${request.songId}: ${error.javaClass.simpleName}: ${error.message.orEmpty()}",
                    )
                    preparationError = error as? IOException
                        ?: IOException(error.message ?: error.javaClass.simpleName, error)
                }
            }
        }
    }

    override fun maybeThrowSourceInfoRefreshError() {
        preparationError?.let { throw it }
        super.maybeThrowSourceInfoRefreshError()
    }

    override fun onChildSourceInfoRefreshed(
        childSourceId: Unit,
        mediaSource: MediaSource,
        newTimeline: Timeline,
    ) {
        // Keep the outer amplayer://stream MediaItem on Timeline windows so later metadata-only
        // replaceMediaItem calls never observe the resolved child manifest URI (which lacks the
        // outer plugin routing URI and DRM session factory wiring).
        refreshSourceInfo(newTimeline.withOuterMediaItem(getMediaItem()))
    }

    override fun createPeriod(
        id: MediaSource.MediaPeriodId,
        allocator: Allocator,
        startPositionUs: Long,
    ): MediaPeriod {
        val child = requireNotNull(activeChildSource) {
            "PluginAdaptiveMediaSource child source is not prepared"
        }
        return child.createPeriod(id, allocator, startPositionUs)
    }

    override fun releasePeriod(mediaPeriod: MediaPeriod) {
        activeChildSource?.releasePeriod(mediaPeriod)
    }

    override fun releaseSourceInternal() {
        cancelStreamResolve()
        super.releaseSourceInternal()
        activeChildSource = null
    }

    internal fun cancelStreamResolve() {
        isReleased = true
        resolveJob?.cancel()
        resolveJob = null
        resolveScope = null
        activeDrmCallback?.cancel()
        activeDrmCallback = null
        activeDrmMetadataStore?.clear()
        activeDrmMetadataStore = null
        activeDrmTracker?.clearPendingProvisionFailure()
        activeDrmTracker = null
        playbackHandler?.removeCallbacksAndMessages(null)
        playbackHandler = null
        preparationError = null
    }

    private fun attachResolvedChildSourceOnPlaybackThread(
        resolvedOutcome: StreamResolvingDataSourceFactory.ResolvedPluginStreamOutcome,
        sessionCorrelationId: String,
    ) {
        val resolved = resolvedOutcome.media
        val effectiveFormat = resolved.effectiveStreamFormat
        val selectedSabrTrack = if (effectiveFormat == StreamMediaFormat.SABR) {
            val sabrConfig = resolved.sabr
            if (sabrConfig == null || resolved.drm != null) {
                preparationError = SabrSessionException(
                    kind = SabrErrorKind.INVALID_CONFIG,
                    correlationId = sessionCorrelationId,
                    stage = "attach_validate",
                    detail = "SABR stream missing launch config or carries unsupported DRM",
                )
                return
            }
            val chosen = SabrTrackSelector.selectTrack(
                candidates = sabrConfig.audioFormats,
                qualityTier = resolvedOutcome.effectiveQualityTier,
                excludeCodecs = resolvedOutcome.excludeCodecs,
                preferCompatibleAudio = resolvedOutcome.preferCompatibleAudio,
                supportedContainers = SabrResolutionHints.DEFAULT_AUDIO_CONTAINERS,
            )
            if (chosen == null) {
                preparationError = SabrSessionException(
                    kind = SabrErrorKind.UNSUPPORTED_FORMAT,
                    correlationId = sessionCorrelationId,
                    stage = "track_select",
                    detail = "No supported SABR audio track matched container/codec constraints",
                )
                return
            }
            chosen
        } else {
            null
        }

        val telemetry = ResolvedPluginStreamTelemetry(
            actualQuality = resolved.actualQuality,
            mimeType = selectedSabrTrack?.sampleMimeType
                ?: resolved.mimeType?.trim()?.takeIf { it.isNotEmpty() },
            bitrateBps = selectedSabrTrack?.effectiveBitrateBps?.takeIf { it > 0 }
                ?: resolved.bitrateBps?.takeIf { it > 0 },
            sampleRateHz = selectedSabrTrack?.format?.sampleRateHz?.takeIf { it > 0 }
                ?: resolved.sampleRateHz?.takeIf { it > 0 },
            bitDepth = resolved.bitDepth?.takeIf { it > 0 },
            isPreview = resolved.isPreview,
        )
        sourceObservation?.onOpened(
            original = true,
            stream = true,
            pluginTelemetry = telemetry,
        )

        val drmConfig = resolved.drm
        val drmSchemeUuid = drmConfig?.let { PluginDrmSessionManagerFactory.uuidFor(it.scheme) }
        val drmSessionManager = drmConfig?.let { config ->
            val metadataStore = DrmKeySessionMetadataStore()
            val tracker = DrmSessionDiagnosticTracker(
                serverId = request.serverId,
                scheme = config.scheme,
                diagnosticLogger = diagnosticLogger,
            )
            val callback = PluginMediaDrmCallback(
                serverId = request.serverId,
                drmConfig = config,
                pluginOkHttpClient = pluginOkHttpClient,
                drmLicenseResolver = drmLicenseResolver,
                metadataStore = metadataStore,
                diagnosticLogger = diagnosticLogger,
                diagnosticTracker = tracker,
            )
            activeDrmCallback = callback
            activeDrmMetadataStore = metadataStore
            activeDrmTracker = tracker
            PluginDrmSessionManagerFactory.create(
                drmConfig = config,
                callback = callback,
                metadataStore = metadataStore,
                diagnosticTracker = tracker,
            )
        }

        val activeItem = getMediaItem()
        diagnosticLogger.log(
            level = PluginLogLevel.INFO,
            category = PluginLogCategory.PLAYBACK,
            pluginId = request.serverId.pluginIdOrNull,
            event = "media_source_attach",
            message = "Attaching ${effectiveFormat.wireKey} MediaSource for song=${request.songId}",
            detail = "quality=${resolved.actualQuality.wireKey} drm=${drmConfig?.scheme?.wireKey ?: "none"} " +
                "preview=${resolved.isPreview} mime=${telemetry.mimeType ?: "unknown"}" +
                (if (selectedSabrTrack != null) " cid=$sessionCorrelationId itag=${selectedSabrTrack.format.itag}" else ""),
        )
        val childBase: MediaSource = when (effectiveFormat) {
            StreamMediaFormat.SABR -> {
                val chosenTrack = requireNotNull(selectedSabrTrack)
                val sabrReloader = SabrSessionReloader { positionMs, reloadContextBase64, reloadToken, cid ->
                    withTimeout(resolveTimeoutMs) {
                        streamResolvingFactory.resolvePluginStreamWithContext(
                            request = request,
                            forceRefresh = true,
                            sabrHints = SabrResolutionHints(
                                version = SabrResolutionHints.SUPPORTED_VERSION,
                                audioContainers = SabrResolutionHints.DEFAULT_AUDIO_CONTAINERS,
                                positionMs = positionMs,
                                reloadContextBase64 = reloadContextBase64,
                                reloadToken = reloadToken,
                                sessionCorrelationId = cid,
                            ),
                        )?.media
                    }
                }
                val sabrItem = activeItem.buildUpon()
                    .setCustomCacheKey(null)
                    .build()
                SabrMediaSource(
                    mediaItem = sabrItem,
                    serverId = request.serverId,
                    songId = request.songId,
                    initialResolved = resolved,
                    selectedTrack = chosenTrack,
                    pluginOkHttpClient = pluginOkHttpClient,
                    outboundUrlGuard = outboundUrlGuard,
                    reloader = sabrReloader,
                    diagnosticLogger = diagnosticLogger,
                    injectedDurationMs = injectedDurationMs,
                    initialCorrelationId = sessionCorrelationId,
                    allowLoopbackHttpForTests = allowLoopbackSabrHttpForTests,
                )
            }

            StreamMediaFormat.HLS -> {
                val segmentFactory = createDirectSegmentDataSourceFactory(resolved, StreamMediaFormat.HLS)
                val hlsFactory = HlsMediaSource.Factory(segmentFactory)
                    .setLoadErrorHandlingPolicy(loadErrorHandlingPolicy)
                if (drmSessionManager != null && drmSchemeUuid != null) {
                    hlsFactory.setExtractorFactory(
                        ZeroKeyIdFallbackHlsExtractorFactory(schemeUuid = drmSchemeUuid),
                    )
                    hlsFactory.setDrmSessionManagerProvider { drmSessionManager }
                }
                val hlsItem = activeItem.buildUpon()
                    .setUri(Uri.parse(resolved.uri))
                    .setMimeType(MimeTypes.APPLICATION_M3U8)
                    .setCustomCacheKey(null)
                    .build()
                hlsFactory.createMediaSource(hlsItem)
            }

            StreamMediaFormat.DASH -> {
                val segmentFactory = createDirectSegmentDataSourceFactory(resolved, StreamMediaFormat.DASH)
                val dashFactory = if (drmSessionManager != null && drmSchemeUuid != null) {
                    val chunkSourceFactory = DefaultDashChunkSource.Factory(
                        ZeroKeyIdFallbackChunkExtractorFactory(schemeUuid = drmSchemeUuid),
                        segmentFactory,
                        /* maxSegmentsPerLoad = */ 1,
                    )
                    DashMediaSource.Factory(chunkSourceFactory, segmentFactory)
                        .setLoadErrorHandlingPolicy(loadErrorHandlingPolicy)
                        .setDrmSessionManagerProvider { drmSessionManager }
                } else {
                    DashMediaSource.Factory(segmentFactory)
                        .setLoadErrorHandlingPolicy(loadErrorHandlingPolicy)
                }
                val dashItem = activeItem.buildUpon()
                    .setUri(Uri.parse(resolved.uri))
                    .setMimeType(MimeTypes.APPLICATION_MPD)
                    .setCustomCacheKey(null)
                    .build()
                dashFactory.createMediaSource(dashItem)
            }

            StreamMediaFormat.PROGRESSIVE -> {
                val bypassSimpleCache = resolved.drm != null || !resolved.allowAudioByteCache
                val dataSourceFactory = if (bypassSimpleCache) {
                    directProgressiveDataSourceFactory
                } else {
                    cacheableProgressiveDataSourceFactory
                }
                val effectiveExtractorsFactory = if (drmSessionManager != null && drmSchemeUuid != null) {
                    ZeroKeyIdFallbackExtractorsFactory(
                        delegate = extractorsFactory,
                        schemeUuid = drmSchemeUuid,
                    )
                } else {
                    extractorsFactory
                }
                val progressiveFactory = ProgressiveMediaSource.Factory(
                    dataSourceFactory,
                    effectiveExtractorsFactory,
                ).setLoadErrorHandlingPolicy(loadErrorHandlingPolicy)
                if (drmSessionManager != null) {
                    progressiveFactory.setDrmSessionManagerProvider { drmSessionManager }
                }
                val progressiveItem = if (bypassSimpleCache) {
                    activeItem.buildUpon().setCustomCacheKey(null).build()
                } else {
                    activeItem
                }
                progressiveFactory.createMediaSource(progressiveItem)
            }
        }

        // Preview clips must expose their actual decoded clip duration (e.g. 30s) rather than the
        // full track metadata duration. Non-preview chunked streams without Content-Length/sidx
        // retain fallback duration injection until the extractor reports an authoritative duration.
        val wrappedChild = if (!resolved.isPreview && injectedDurationMs > 0L) {
            DurationInjectingMediaSource(childBase, injectedDurationMs)
        } else {
            childBase
        }
        activeChildSource = wrappedChild
        prepareChildSource(Unit, wrappedChild)
    }

    private fun createDirectSegmentDataSourceFactory(
        resolved: ResolvedStreamMedia,
        streamFormat: StreamMediaFormat,
    ): DataSource.Factory {
        val baseOkHttpFactory = OkHttpDataSource.Factory(
            Call.Factory { httpRequest -> pluginOkHttpClient.newCall(httpRequest) },
        )
        val manifestOrigin = parseOriginKey(resolved.uri)
        return DataSource.Factory {
            PluginDirectSegmentDataSource(
                delegate = baseOkHttpFactory.createDataSource(),
                serverId = request.serverId,
                manifestOrigin = manifestOrigin,
                resolvedHeaders = resolved.headers,
                streamFormat = streamFormat,
                songId = request.songId,
                qualityTier = request.effectiveQualityTier,
                prefetchCache = adaptivePrefetchCache,
                pluginDiagnosticLogger = diagnosticLogger,
            )
        }
    }

    companion object {
        internal fun Timeline.withOuterMediaItem(outerMediaItem: MediaItem): Timeline =
            object : ForwardingTimeline(this) {
                override fun getWindow(
                    windowIndex: Int,
                    window: Timeline.Window,
                    defaultPositionProjectionUs: Long,
                ): Timeline.Window {
                    super.getWindow(windowIndex, window, defaultPositionProjectionUs)
                    window.mediaItem = outerMediaItem
                    @Suppress("DEPRECATION")
                    window.tag = outerMediaItem.localConfiguration?.tag
                    return window
                }
            }

        internal fun selectChildMode(resolved: ResolvedStreamMedia): ChildPlaybackPlan {
            val format = resolved.effectiveStreamFormat
            val bypassSimpleCache = resolved.drm != null ||
                !resolved.allowAudioByteCache ||
                format != StreamMediaFormat.PROGRESSIVE
            return ChildPlaybackPlan(
                format = format,
                bypassSimpleCache = bypassSimpleCache,
                requiresDrmSessionManager = resolved.drm != null,
                injectCatalogDurationFallback = !resolved.isPreview,
            )
        }

        internal data class ChildPlaybackPlan(
            val format: StreamMediaFormat,
            val bypassSimpleCache: Boolean,
            val requiresDrmSessionManager: Boolean,
            val injectCatalogDurationFallback: Boolean,
        )

        private fun parseOriginKey(rawUrl: String): String? = runCatching {
            val uri = URI(rawUrl.trim())
            val scheme = uri.scheme?.lowercase() ?: return@runCatching null
            val host = uri.host?.lowercase() ?: return@runCatching null
            val port = if (uri.port > 0) uri.port else if (scheme == "https") 443 else 80
            "$scheme://$host:$port"
        }.getOrNull()
    }
}

/**
 * Thrown strictly by [PluginDirectSegmentDataSource] when an adaptive manifest or segment URL
 * expires with HTTP 403/410, signaling the playback coordinator to perform at most one forced
 * stream re-resolution and MediaSource rebuild for the current item without substituting a
 * master playlist into an individual segment request or conflating DRM license denials.
 */
@UnstableApi
internal class AdaptiveMediaUrlExpiredException(
    val streamFormat: StreamMediaFormat,
    val responseCode: Int,
    cause: HttpDataSource.InvalidResponseCodeException,
) : IOException("Adaptive ${streamFormat.wireKey} URL expired with HTTP $responseCode", cause)

/**
 * Wraps an `OkHttpDataSource` for HLS/DASH manifest + segment fetches so every request carries the
 * internal plugin [ServerId] header (enforcing [PluginOutboundUrlGuard] on every segment hop) and
 * forwards non-sensitive resolved headers while scoping sensitive credential headers to the
 * manifest's origin.
 */
@UnstableApi
internal class PluginDirectSegmentDataSource(
    private val delegate: DataSource,
    private val serverId: ServerId,
    private val manifestOrigin: String?,
    private val resolvedHeaders: Map<String, String>,
    private val streamFormat: StreamMediaFormat = StreamMediaFormat.HLS,
    private val songId: String? = null,
    private val qualityTier: AudioQualityTier? = null,
    private val prefetchCache: InMemoryAdaptivePrefetchCache? = null,
    private val diagnosticsLogger: (String) -> Unit = { message ->
        runCatching { Log.i(TAG, message) }
    },
    private val pluginDiagnosticLogger: PluginDiagnosticLogger = NoOpPluginDiagnosticLogger,
) : DataSource {

    private val transferListeners = ArrayList<TransferListener>(2)
    private var memoryHit: InMemoryAdaptivePrefetchCache.PrefetchReadResult? = null
    private var memoryReadOffset: Int = 0
    private var memoryBytesRemaining: Int = 0
    private var memoryUri: Uri? = null
    private var memoryOpenedSpec: DataSpec? = null

    override fun addTransferListener(transferListener: TransferListener) {
        transferListeners.add(transferListener)
        delegate.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        clearMemoryState()
        val cache = prefetchCache
        val activeSongId = songId
        if (cache != null && !activeSongId.isNullOrBlank()) {
            val hit = cache.read(
                serverId = serverId,
                songId = activeSongId,
                uri = dataSpec.uri.toString(),
                position = dataSpec.position,
                length = dataSpec.length,
                qualityTier = qualityTier,
            )
            if (hit != null) {
                memoryHit = hit
                memoryReadOffset = hit.offset
                memoryBytesRemaining = hit.length
                memoryUri = dataSpec.uri
                memoryOpenedSpec = dataSpec
                transferListeners.forEach { listener ->
                    listener.onTransferInitializing(this, dataSpec, /* isNetwork = */ false)
                    listener.onTransferStart(this, dataSpec, /* isNetwork = */ false)
                }
                diagnosticsLogger("prefetch_hit bytes=${hit.length}")
                return hit.length.toLong()
            }
        }

        val targetOrigin = parseUriOrigin(dataSpec.uri)
        val sameOrigin = manifestOrigin == null || targetOrigin == manifestOrigin
        val merged = LinkedHashMap<String, String>(dataSpec.httpRequestHeaders.size + resolvedHeaders.size + 1)
        dataSpec.httpRequestHeaders.forEach { (k, v) ->
            if (k.isNotBlank()) merged[k] = v
        }
        resolvedHeaders.forEach { (k, v) ->
            if (k.isBlank()) return@forEach
            val isSensitive = k.equals("Cookie", ignoreCase = true) ||
                k.equals("Authorization", ignoreCase = true) ||
                k.equals("Proxy-Authorization", ignoreCase = true)
            if (!isSensitive || sameOrigin) {
                merged[k] = v
            }
        }
        val guardedHeaders = PluginOutboundUrlGuard.attachInternalServerIdHeader(merged, serverId)
        val guardedSpec = dataSpec.buildUpon()
            .setHttpRequestHeaders(guardedHeaders)
            .setKey(null)
            .build()
        return try {
            delegate.open(guardedSpec)
        } catch (e: HttpDataSource.InvalidResponseCodeException) {
            if (e.responseCode == 403 || e.responseCode == 410) {
                pluginDiagnosticLogger.log(
                    level = PluginLogLevel.WARN,
                    category = PluginLogCategory.PLAYBACK,
                    pluginId = serverId.pluginIdOrNull,
                    event = "adaptive_url_expired",
                    message = "Adaptive ${streamFormat.wireKey} fetch returned HTTP ${e.responseCode} for song=${songId.orEmpty()}",
                )
                throw AdaptiveMediaUrlExpiredException(
                    streamFormat = streamFormat,
                    responseCode = e.responseCode,
                    cause = e,
                )
            }
            throw e
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val activeHit = memoryHit
        if (activeHit != null) {
            if (length == 0) return 0
            if (memoryBytesRemaining <= 0) return C.RESULT_END_OF_INPUT
            val bytesToCopy = minOf(length, memoryBytesRemaining)
            System.arraycopy(activeHit.bytes, memoryReadOffset, buffer, offset, bytesToCopy)
            memoryReadOffset += bytesToCopy
            memoryBytesRemaining -= bytesToCopy
            val spec = memoryOpenedSpec
            if (spec != null && bytesToCopy > 0) {
                transferListeners.forEach { listener ->
                    listener.onBytesTransferred(this, spec, /* isNetwork = */ false, bytesToCopy)
                }
            }
            return bytesToCopy
        }
        return delegate.read(buffer, offset, length)
    }

    override fun getUri(): Uri? = memoryUri ?: delegate.uri

    override fun getResponseHeaders(): Map<String, List<String>> =
        if (memoryHit != null) emptyMap() else delegate.responseHeaders

    override fun close() {
        if (memoryHit != null) {
            val spec = memoryOpenedSpec
            clearMemoryState()
            if (spec != null) {
                transferListeners.forEach { listener ->
                    listener.onTransferEnd(this, spec, /* isNetwork = */ false)
                }
            }
            return
        }
        delegate.close()
    }

    private fun clearMemoryState() {
        memoryHit = null
        memoryReadOffset = 0
        memoryBytesRemaining = 0
        memoryUri = null
        memoryOpenedSpec = null
    }

    private fun parseUriOrigin(uri: Uri): String? {
        val scheme = uri.scheme?.lowercase() ?: return null
        val host = uri.host?.lowercase() ?: return null
        val port = if (uri.port > 0) uri.port else if (scheme == "https") 443 else 80
        return "$scheme://$host:$port"
    }

    private companion object {
        private const val TAG: String = "PluginAdaptiveSource"
    }
}
