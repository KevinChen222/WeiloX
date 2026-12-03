package com.amplayer.navidrome.core.playback.stream

import android.net.Uri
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
import com.amplayer.navidrome.core.playback.cache.PlaybackStreamUri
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

/**
 * Custom Media3 [MediaSource.Factory] coordinating:
 * 1. Three-tier routing via [unifiedDataSourceFactory]:
 *    `Local Offline File (FileDataSource)` > `SimpleCache` > `Remote (@StreamingOkHttpClient)` (M6.2/M6.3).
 * 2. NAS HDD spin-up & weak-network resilient exponential backoff via [NasResilientLoadErrorPolicy] (M7.5).
 * 3. [DurationInjectingMediaSource] wrapping so real-time transcoded streams without
 *    `Content-Length` still report accurate duration and `isSeekable = true` (M2.4).
 */
@UnstableApi
class SubsonicMediaSourceFactory(
    private val unifiedDataSourceFactory: DataSource.Factory,
    private var loadErrorHandlingPolicy: LoadErrorHandlingPolicy = NasResilientLoadErrorPolicy(),
) : MediaSource.Factory {

    private var drmSessionManagerProvider: DrmSessionManagerProvider? = null
    private val sourceFactory = progressiveSources(unifiedDataSourceFactory)

    private fun progressiveSources(dataSources: DataSource.Factory) =
        DefaultMediaSourceFactory(dataSources, AudioExtractorsFactory())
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

    override fun getSupportedTypes(): IntArray = sourceFactory.supportedTypes

    override fun createMediaSource(mediaItem: MediaItem): MediaSource {
        if (mediaItem.isLocalApeItem() && !runCatching { FfmpegLibrary.supportsFormat(LOCAL_APE_MIME) }.getOrDefault(false)) {
            return createLocalApeSource(mediaItem, unifiedDataSourceFactory, loadErrorHandlingPolicy)
        }

        val uriString = mediaItem.localConfiguration?.uri?.toString().orEmpty()
        val request = PlaybackStreamUri.decode(uriString)
        val isOffsetStream = request?.isOffsetStream == true

        val sourceObservation = mediaItem.localConfiguration?.tag as? PlaybackAudioSourceObservation
        val routingFactory = unifiedDataSourceFactory as? UnifiedAudioDataSourceFactory
        val baseSource = if (sourceObservation != null && routingFactory != null) {
            val observedDataSource = DataSource.Factory {
                routingFactory.createDataSource { plan ->
                    sourceObservation.onOpened(plan.isSourceOriginal, plan.target != AudioRouteTarget.LOCAL_OFFLINE_FILE)
                }
            }
            progressiveSources(observedDataSource).createMediaSource(mediaItem)
        } else {
            sourceFactory.createMediaSource(mediaItem)
        }

        if (request == null || request.durationMs <= 0L) {
            return baseSource
        }

        val isTranscoded = !request.transcodeProfile.isOriginalStream
        val remainingDurationMs = if (isOffsetStream) {
            val offsetMs = (request.timeOffsetSec ?: 0).toLong() * 1_000L
            (request.durationMs - offsetMs).coerceAtLeast(1_000L)
        } else {
            request.durationMs
        }

        return DurationInjectingMediaSource(
            mediaSource = baseSource,
            injectedDurationMs = remainingDurationMs,
            forceInjectDuration = isTranscoded || isOffsetStream,
        )
    }
}

@UnstableApi
private class AudioExtractorsFactory(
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
