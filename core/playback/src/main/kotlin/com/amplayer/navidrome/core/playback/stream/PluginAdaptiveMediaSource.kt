package com.amplayer.navidrome.core.playback.stream

import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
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
import com.amplayer.navidrome.core.playback.PlaybackAudioSourceObservation
import com.amplayer.navidrome.core.playback.cache.EncryptedHlsSegmentCacheKeyFactory
import com.amplayer.navidrome.core.playback.cache.EncryptedSegmentCacheController
import com.amplayer.navidrome.core.playback.cache.EncryptedSegmentCacheDataSource
import com.amplayer.navidrome.core.playback.cache.InMemoryAdaptivePrefetchCache
import com.amplayer.navidrome.core.playback.cache.NextTrackDrmPrewarmer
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
 * - [StreamMediaFormat.HLS] -> [HlsMediaSource] (bypassing plaintext `SimpleCache`; when
 *   `resolved.allowEncryptedSegmentCache` is true and quota > 0, chains P1 RAM prefetch ->
 *   isolated P2 encrypted ciphertext segment cache for non-manifest segments only -> direct OkHttp)
 * - [StreamMediaFormat.DASH] -> [DashMediaSource] (bypassing `SimpleCache`)
 * - [StreamMediaFormat.SABR] -> [SabrMediaSource] (non-live, non-DRM VoD audio, strictly no-store)
 * - [StreamMediaFormat.PROGRESSIVE] -> [ProgressiveMediaSource] with [AudioExtractorsFactory]
 *   (bypassing `SimpleCache` whenever `drm != null` or `!resolved.allowAudioByteCache`)
 * - When `resolved.drm != null` -> adopts a matching prewarmed `DrmSessionManager` if available or
 *   attaches a fresh [PluginDrmSessionManagerFactory] + [PluginMediaDrmCallback]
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
    private val encryptedSegmentCacheController: EncryptedSegmentCacheController? = null,
    private val drmPrewarmer: NextTrackDrmPrewarmer? = null,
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
    private var activeAdoptedDrmRefRelease: (() -> Unit)? = null
    private var preparationError: IOException? = null
    private var isReleased: Boolean = true

    @Synchronized
    override fun getMediaItem(): MediaItem = currentMediaItem

    override fun canUpdateMediaItem(mediaItem: MediaItem): Boolean {
        val existing = getMediaItem()
        val existingLocal = existing.localConfiguration ?: return false
        val newLocal = mediaItem.localConfiguration ?: return false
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
        clearDrmState()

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
        clearDrmState()
        playbackHandler?.removeCallbacksAndMessages(null)
        playbackHandler = null
        preparationError = null
    }

    private fun clearDrmState() {
        activeAdoptedDrmRefRelease?.let { runCatching { it() } }
        activeAdoptedDrmRefRelease = null
        activeDrmCallback?.cancel()
        activeDrmCallback = null
        activeDrmMetadataStore?.clear()
        activeDrmMetadataStore = null
        activeDrmTracker?.clearPendingProvisionFailure()
        activeDrmTracker = null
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
            val claimed = drmPrewarmer?.claimForPlayback(request, config)
            val prewarmedManager = claimed?.drmSessionManager
            if (claimed != null && prewarmedManager != null) {
                activeDrmCallback = claimed.drmCallback
                activeDrmMetadataStore = claimed.metadataStore
                activeDrmTracker = claimed.diagnosticTracker
                activeAdoptedDrmRefRelease = claimed.onAdoptedByPlayback()
                prewarmedManager
            } else {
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
                val segmentFactory = createHlsSegmentDataSourceFactory(resolved)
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

        val wrappedChild = if (!resolved.isPreview && injectedDurationMs > 0L) {
            DurationInjectingMediaSource(childBase, injectedDurationMs)
        } else {
            childBase
        }
        activeChildSource = wrappedChild
        prepareChildSource(Unit, wrappedChild)
    }

    internal fun createHlsSegmentDataSourceFactory(
        resolved: ResolvedStreamMedia,
    ): DataSource.Factory {
        val encController = encryptedSegmentCacheController
        val useEncryptedCache = resolved.allowEncryptedSegmentCache &&
            encController != null &&
            encController.isCacheEnabled
        if (!useEncryptedCache) {
            return createDirectSegmentDataSourceFactory(resolved, StreamMediaFormat.HLS)
        }
        val baseOkHttpFactory = OkHttpDataSource.Factory(
            Call.Factory { httpRequest -> pluginOkHttpClient.newCall(httpRequest) },
        )
        val manifestOrigin = parseOriginKey(resolved.uri)
        val keyFactory = EncryptedHlsSegmentCacheKeyFactory(
            serverId = request.serverId,
            accountScopeHash = encController.accountScopeHashFor(request.serverId),
            songId = request.songId,
            qualityTier = request.effectiveQualityTier,
            cacheIdentityKey = resolved.effectiveCacheIdentityKey,
        )
        return DataSource.Factory {
            val direct = PluginDirectSegmentDataSource(
                delegate = baseOkHttpFactory.createDataSource(),
                serverId = request.serverId,
                manifestOrigin = manifestOrigin,
                resolvedHeaders = resolved.headers,
                streamFormat = StreamMediaFormat.HLS,
                songId = request.songId,
                qualityTier = request.effectiveQualityTier,
                prefetchCache = adaptivePrefetchCache,
                pluginDiagnosticLogger = diagnosticLogger,
            )
            EncryptedSegmentCacheDataSource(
                controller = encController,
                keyFactory = keyFactory,
                directDataSource = direct,
                isDirectMemoryHit = { direct.isServingMemoryHit },
            )
        }
    }

    private fun createDirectSegmentDataSourceFactory(
        resolved: ResolvedStreamMedia,
        streamFormat: StreamMediaFormat,
    ): DataSource.Factory {
        val baseOkHttpFactory = OkHttpDataSource.Factory(Call.Factory { pluginOkHttpClient.newCall(it) })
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
                onPrefetchHit = { encryptedSegmentCacheController?.recordPrewarmHit() },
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
                useEncryptedSegmentCache = resolved.allowEncryptedSegmentCache,
            )
        }

        internal data class ChildPlaybackPlan(
            val format: StreamMediaFormat,
            val bypassSimpleCache: Boolean,
            val requiresDrmSessionManager: Boolean,
            val injectCatalogDurationFallback: Boolean,
            val useEncryptedSegmentCache: Boolean = false,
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
