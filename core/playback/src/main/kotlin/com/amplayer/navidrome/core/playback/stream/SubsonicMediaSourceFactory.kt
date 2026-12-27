package com.amplayer.navidrome.core.playback.stream

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.decoder.ffmpeg.FfmpegLibrary
import androidx.media3.exoplayer.drm.DrmSessionManagerProvider
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.ogg.OggExtractor
import androidx.media3.extractor.text.SubtitleParser
import com.amplayer.navidrome.core.playback.PlaybackAudioSourceObservation
import com.amplayer.navidrome.core.playback.PlaybackOutputRoutes
import com.amplayer.navidrome.core.playback.cache.EncryptedSegmentCacheController
import com.amplayer.navidrome.core.playback.cache.InMemoryAdaptivePrefetchCache
import com.amplayer.navidrome.core.playback.cache.NextTrackDrmPrewarmer
import com.amplayer.navidrome.core.playback.cache.PlaybackStreamUri
import com.amplayer.navidrome.core.playback.cache.StreamResolvingDataSourceFactory
import com.amplayer.navidrome.core.playback.download.AudioRouteTarget
import com.amplayer.navidrome.core.playback.download.UnifiedAudioDataSourceFactory
import com.amplayer.navidrome.core.playback.media.aiff.AiffExtractor
import com.amplayer.navidrome.core.playback.media.ape.ApeExtractor
import com.amplayer.navidrome.core.playback.media.ape.LOCAL_APE_MIME
import com.amplayer.navidrome.core.playback.media.ape.createLocalApeSource
import com.amplayer.navidrome.core.playback.media.ape.isLocalApeItem
import com.amplayer.navidrome.core.playback.media.dsd.DsdExtractor
import com.amplayer.navidrome.core.playback.media.opus.OggOpusPaddingExtractor
import com.amplayer.navidrome.core.playback.media.wavpack.WavPackExtractor
import com.amplayer.navidrome.core.playback.network.NasResilientLoadErrorPolicy
import com.amplayer.navidrome.core.source.NoOpPluginDiagnosticLogger
import com.amplayer.navidrome.core.source.PluginDiagnosticLogger
import com.amplayer.navidrome.core.source.PluginDrmLicenseResolver
import com.amplayer.navidrome.core.source.PluginOutboundUrlGuard
import okhttp3.OkHttpClient

/**
 * Custom Media3 [MediaSource.Factory] coordinating:
 * 1. Three-tier routing via [unifiedDataSourceFactory]:
 *    `Local Offline File (FileDataSource)` > `SimpleCache` > `Remote (@StreamingOkHttpClient)`.
 * 2. Lazy async plugin stream resolution via [PluginAdaptiveMediaSource] supporting native HLS,
 *    DASH, Progressive (including chunked fragmented MP4), and Android MediaDrm (Widevine / ClearKey).
 * 3. NAS HDD spin-up & weak-network resilient exponential backoff via [NasResilientLoadErrorPolicy].
 * 4. [DurationInjectingMediaSource] wrapping so real-time transcoded streams without
 *    `Content-Length` still expose a catalog duration until the extractor reports one.
 */
@UnstableApi
class SubsonicMediaSourceFactory internal constructor(
    private val unifiedDataSourceFactory: DataSource.Factory,
    private var loadErrorHandlingPolicy: LoadErrorHandlingPolicy = NasResilientLoadErrorPolicy(),
    private val streamResolvingFactory: StreamResolvingDataSourceFactory? = null,
    private val pluginOkHttpClient: OkHttpClient? = null,
    private val drmLicenseResolver: PluginDrmLicenseResolver? = null,
    private val adaptivePrefetchCache: InMemoryAdaptivePrefetchCache? = null,
    private val encryptedSegmentCacheController: EncryptedSegmentCacheController? = null,
    private val drmPrewarmer: NextTrackDrmPrewarmer? = null,
    private val diagnosticLogger: PluginDiagnosticLogger = NoOpPluginDiagnosticLogger,
    private val outboundUrlGuard: PluginOutboundUrlGuard = PluginOutboundUrlGuard.DEFAULT,
) : MediaSource.Factory {

    constructor(
        unifiedDataSourceFactory: DataSource.Factory,
        loadErrorHandlingPolicy: LoadErrorHandlingPolicy = NasResilientLoadErrorPolicy(),
        streamResolvingFactory: StreamResolvingDataSourceFactory? = null,
        pluginOkHttpClient: OkHttpClient? = null,
        drmLicenseResolver: PluginDrmLicenseResolver? = null,
        adaptivePrefetchCache: InMemoryAdaptivePrefetchCache? = null,
        encryptedSegmentCacheController: EncryptedSegmentCacheController? = null,
        diagnosticLogger: PluginDiagnosticLogger = NoOpPluginDiagnosticLogger,
        outboundUrlGuard: PluginOutboundUrlGuard = PluginOutboundUrlGuard.DEFAULT,
    ) : this(
        unifiedDataSourceFactory = unifiedDataSourceFactory,
        loadErrorHandlingPolicy = loadErrorHandlingPolicy,
        streamResolvingFactory = streamResolvingFactory,
        pluginOkHttpClient = pluginOkHttpClient,
        drmLicenseResolver = drmLicenseResolver,
        adaptivePrefetchCache = adaptivePrefetchCache,
        encryptedSegmentCacheController = encryptedSegmentCacheController,
        drmPrewarmer = null,
        diagnosticLogger = diagnosticLogger,
        outboundUrlGuard = outboundUrlGuard,
    )

    private var drmSessionManagerProvider: DrmSessionManagerProvider? = null
    private val extractorsFactory = AudioExtractorsFactory()
    private val sourceFactory = progressiveSources(unifiedDataSourceFactory)

    private fun progressiveSources(dataSources: DataSource.Factory) =
        DefaultMediaSourceFactory(dataSources, extractorsFactory)
            .setLoadErrorHandlingPolicy(loadErrorHandlingPolicy)
            .apply { drmSessionManagerProvider?.let(::setDrmSessionManagerProvider) }

    override fun setDrmSessionManagerProvider(
        drmSessionManagerProvider: DrmSessionManagerProvider,
    ): MediaSource.Factory {
        this.drmSessionManagerProvider = drmSessionManagerProvider
        sourceFactory.setDrmSessionManagerProvider(drmSessionManagerProvider)
        return this
    }

    override fun setLoadErrorHandlingPolicy(
        loadErrorHandlingPolicy: LoadErrorHandlingPolicy,
    ): MediaSource.Factory {
        this.loadErrorHandlingPolicy = loadErrorHandlingPolicy
        sourceFactory.setLoadErrorHandlingPolicy(loadErrorHandlingPolicy)
        return this
    }

    override fun getSupportedTypes(): IntArray = intArrayOf(
        C.CONTENT_TYPE_DASH,
        C.CONTENT_TYPE_HLS,
        C.CONTENT_TYPE_OTHER,
    )

    override fun createMediaSource(mediaItem: MediaItem): MediaSource {
        if (mediaItem.isLocalApeItem() && !runCatching { FfmpegLibrary.supportsFormat(LOCAL_APE_MIME) }.getOrDefault(false)) {
            return createLocalApeSource(mediaItem, unifiedDataSourceFactory, loadErrorHandlingPolicy)
        }

        val uriString = mediaItem.localConfiguration?.uri?.toString().orEmpty()
        val request = PlaybackStreamUri.decode(uriString)

        val sourceObservation = mediaItem.localConfiguration?.tag as? PlaybackAudioSourceObservation
        val routingFactory = unifiedDataSourceFactory as? UnifiedAudioDataSourceFactory

        // For non-downloaded plugin streams, use PluginAdaptiveMediaSource so HLS/DASH manifests
        // and Widevine/ClearKey MediaDrm configs are resolved asynchronously before child attach.
        // Bypass PluginAdaptiveMediaSource (zero QuickJS / network calls) when:
        // - track is permanently downloaded (`LOCAL_OFFLINE_FILE`), OR
        // - offline mode is active (`STREAM_CACHE_ONLY_OFFLINE` / `OFFLINE_OFFSET_UNAVAILABLE`), OR
        // - a cacheable progressive stream is 100% present in SimpleCache (full contentLength,
        //   strictly excluding partial 15s preloads from NextTrackStreamPreloader).
        var bypassedCompletePluginCache = false
        if (request != null &&
            request.serverId.isPluginId &&
            streamResolvingFactory != null &&
            pluginOkHttpClient != null
        ) {
            val prePlan = routingFactory?.resolvePlan(uriString)
            val bypassAdaptive = when (prePlan?.target) {
                AudioRouteTarget.LOCAL_OFFLINE_FILE,
                AudioRouteTarget.STREAM_CACHE_ONLY_OFFLINE,
                AudioRouteTarget.OFFLINE_OFFSET_UNAVAILABLE,
                -> true
                AudioRouteTarget.STREAM_CACHE_WITH_NETWORK ->
                    !request.isOffsetStream &&
                        routingFactory.isCompletelyCached(
                            rawUri = uriString,
                            explicitKey = mediaItem.localConfiguration?.customCacheKey,
                        )
                else -> false
            }
            if (bypassAdaptive) {
                bypassedCompletePluginCache = prePlan?.target == AudioRouteTarget.STREAM_CACHE_WITH_NETWORK ||
                    prePlan?.target == AudioRouteTarget.STREAM_CACHE_ONLY_OFFLINE
            } else {
                val observedCacheableFactory = if (sourceObservation != null && routingFactory != null) {
                    DataSource.Factory {
                        routingFactory.createDataSource { plan ->
                            sourceObservation.onOpened(
                                original = plan.isSourceOriginal,
                                stream = plan.target != AudioRouteTarget.LOCAL_OFFLINE_FILE,
                                pluginTelemetry = plan.pluginStreamTelemetry,
                            )
                        }
                    }
                } else {
                    unifiedDataSourceFactory
                }
                val directProgressiveFactory = DataSource.Factory {
                    streamResolvingFactory.createDataSource()
                }
                return PluginAdaptiveMediaSource(
                    mediaItem = mediaItem,
                    request = request,
                    injectedDurationMs = request.durationMs.coerceAtLeast(0L),
                    streamResolvingFactory = streamResolvingFactory,
                    cacheableProgressiveDataSourceFactory = observedCacheableFactory,
                    directProgressiveDataSourceFactory = directProgressiveFactory,
                    pluginOkHttpClient = pluginOkHttpClient,
                    drmLicenseResolver = drmLicenseResolver,
                    loadErrorHandlingPolicy = loadErrorHandlingPolicy,
                    extractorsFactory = extractorsFactory,
                    sourceObservation = sourceObservation,
                    adaptivePrefetchCache = adaptivePrefetchCache,
                    encryptedSegmentCacheController = encryptedSegmentCacheController,
                    drmPrewarmer = drmPrewarmer,
                    diagnosticLogger = diagnosticLogger,
                    outboundUrlGuard = outboundUrlGuard,
                )
            }
        }

        val effectiveMediaItem = if (bypassedCompletePluginCache &&
            request != null &&
            mediaItem.localConfiguration?.customCacheKey.isNullOrBlank()
        ) {
            mediaItem.buildUpon().setCustomCacheKey(request.cacheKey).build()
        } else {
            mediaItem
        }

        val baseSource = if (sourceObservation != null && routingFactory != null) {
            val observedDataSource = DataSource.Factory {
                routingFactory.createDataSource { plan ->
                    sourceObservation.onOpened(
                        original = plan.isSourceOriginal,
                        stream = plan.target != AudioRouteTarget.LOCAL_OFFLINE_FILE,
                        pluginTelemetry = plan.pluginStreamTelemetry,
                    )
                }
            }
            progressiveSources(observedDataSource).createMediaSource(effectiveMediaItem)
        } else {
            sourceFactory.createMediaSource(effectiveMediaItem)
        }

        if (request == null || request.durationMs <= 0L) {
            return baseSource
        }

        val offsetMs = (request.timeOffsetSec ?: 0).toLong() * 1_000L
        return DurationInjectingMediaSource(baseSource, request.durationMs - offsetMs)
    }
}

@UnstableApi
internal class AudioExtractorsFactory(
    private val defaults: ExtractorsFactory = DefaultExtractorsFactory(),
) : ExtractorsFactory by defaults {
    override fun createExtractors(): Array<Extractor> = withAudioExtractors(defaults.createExtractors())

    override fun createExtractors(uri: Uri, responseHeaders: Map<String, List<String>>): Array<Extractor> =
        withAudioExtractors(defaults.createExtractors(uri, responseHeaders))

    private fun withAudioExtractors(extractors: Array<Extractor>): Array<Extractor> = arrayOf(
        AiffExtractor(),
        DsdExtractor(
            dopGateProvider = PlaybackOutputRoutes::evaluateDopGate,
            onDopInvalidatedMidStream = PlaybackOutputRoutes::notifyDopInvalidatedMidStream,
        ),
        WavPackExtractor(),
        ApeExtractor(),
        *extractors.map { if (it is OggExtractor) OggOpusPaddingExtractor(it) else it }.toTypedArray(),
    )

    override fun setSubtitleParserFactory(factory: SubtitleParser.Factory): ExtractorsFactory {
        defaults.setSubtitleParserFactory(factory)
        return this
    }

    override fun experimentalSetTextTrackTranscodingEnabled(enabled: Boolean): ExtractorsFactory {
        defaults.experimentalSetTextTrackTranscodingEnabled(enabled)
        return this
    }
}
