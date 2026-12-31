package com.amplayer.navidrome.core.playback.artwork

import android.content.Context
import android.net.Uri
import android.view.Surface
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import java.io.IOException
import okhttp3.OkHttpClient

/**
 * Factory and playback-control helpers for the single muted, zero-audio-focus [ExoPlayer] instance
 * owned by [AnimatedArtworkVideoPool].
 */
@OptIn(UnstableApi::class)
internal object AnimatedArtworkExoFactory {

    fun createPlayer(context: Context, listener: Player.Listener): ExoPlayer {
        val trackSelector = DefaultTrackSelector(context).apply {
            parameters = buildUponParameters()
                .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true)
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                .setForceLowestBitrate(false)
                .build()
        }
        return ExoPlayer.Builder(context)
            .setTrackSelector(trackSelector)
            .setHandleAudioBecomingNoisy(false)
            // Hard invariant: animated artwork MUST NEVER request or hijack Android audio focus.
            .setAudioAttributes(AudioAttributes.DEFAULT, /* handleAudioFocus = */ false)
            .build()
            .apply {
                volume = 0f
                repeatMode = Player.REPEAT_MODE_ONE
                addListener(listener)
            }
    }

    fun buildMediaSource(
        context: Context,
        okHttpClient: OkHttpClient,
        diskCache: AnimatedArtworkDiskCache,
        req: AnimatedArtworkAcquireRequest,
    ): MediaSource {
        val mediaItem = MediaItem.Builder()
            .setUri(Uri.parse(req.mediaUrl))
            .apply { if (!req.mimeType.isNullOrBlank()) setMimeType(req.mimeType) }
            .build()
        val isRemote = AnimatedArtworkCachePolicy.isRemoteUrl(req.mediaUrl)
        val baseDataSourceFactory: DataSource.Factory = if (isRemote) {
            val httpFactory = OkHttpDataSource.Factory(okHttpClient).apply {
                if (req.headers.isNotEmpty()) setDefaultRequestProperties(req.headers)
            }
            diskCache.wrapDataSourceFactory(httpFactory, allowWrite = req.allowDiskCacheWrite, cacheOnly = req.cacheOnly)
        } else {
            DefaultDataSource.Factory(context)
        }
        val dataSourceFactory = wrapWithTestFaultPolicyIfActive(baseDataSourceFactory)
        val cleanPath = req.mediaUrl.substringBefore('?').substringBefore('#').lowercase()
        return when {
            cleanPath.endsWith(".m3u8") -> HlsMediaSource.Factory(dataSourceFactory).createMediaSource(mediaItem)
            !isRemote || cleanPath.endsWith(".mp4") || cleanPath.endsWith(".mov") ||
                cleanPath.endsWith(".m4v") || cleanPath.endsWith(".webm") ->
                ProgressiveMediaSource.Factory(dataSourceFactory).createMediaSource(mediaItem)
            else -> DefaultMediaSourceFactory(dataSourceFactory).createMediaSource(mediaItem)
        }
    }

    /**
     * Returns [delegateFactory] untouched on the production fast path (`null` policy -> zero
     * wrapper allocation); wraps `DataSource.open` only while [AnimatedArtworkTestFaultPolicy] has
     * an active non-expired video fault configured.
     */
    internal fun wrapWithTestFaultPolicyIfActive(
        delegateFactory: DataSource.Factory,
    ): DataSource.Factory {
        if (!AnimatedArtworkTestFaultPolicy.hasActiveVideoFault()) return delegateFactory
        return FaultInjectingDataSourceFactory(delegateFactory)
    }

    private class FaultInjectingDataSourceFactory(
        private val delegateFactory: DataSource.Factory,
    ) : DataSource.Factory {
        override fun createDataSource(): DataSource =
            FaultInjectingDataSource(delegateFactory.createDataSource())
    }

    private class FaultInjectingDataSource(
        private val delegate: DataSource,
    ) : DataSource {
        override fun addTransferListener(transferListener: TransferListener) {
            delegate.addTransferListener(transferListener)
        }

        override fun open(dataSpec: DataSpec): Long {
            val decision = AnimatedArtworkTestFaultPolicy.consumeVideoOpenDecision()
            if (decision != null) {
                if (decision.delayMs > 0L) {
                    try {
                        Thread.sleep(decision.delayMs)
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                        throw IOException("Animated artwork fault delay interrupted")
                    }
                }
                if (decision.failOpen) {
                    throw IOException("Simulated animated artwork video load failure (fault_inject)")
                }
            }
            return delegate.open(dataSpec)
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
            delegate.read(buffer, offset, length)

        override fun getUri(): Uri? = delegate.uri

        override fun getResponseHeaders(): Map<String, List<String>> = delegate.responseHeaders

        override fun close() {
            delegate.close()
        }
    }

    fun prepareColdMedia(exo: ExoPlayer, mediaSource: MediaSource, surface: Surface?) {
        exo.stop()
        exo.clearMediaItems()
        if (surface != null) exo.setVideoSurface(surface)
        exo.apply {
            setMediaSource(mediaSource)
            repeatMode = Player.REPEAT_MODE_ONE
            volume = 0f
            playWhenReady = true
            prepare()
        }
    }

    fun resumePreparedPlayer(exo: ExoPlayer) {
        exo.apply {
            repeatMode = Player.REPEAT_MODE_ONE
            volume = 0f
            if (playbackState == Player.STATE_IDLE) prepare() else if (playbackState == Player.STATE_ENDED) seekTo(0L)
            playWhenReady = true
            play()
        }
    }

    fun seekToBeginningPaused(exo: ExoPlayer) {
        exo.apply { playWhenReady = false; pause(); seekTo(0L) }
    }

    fun pausePlayer(exo: ExoPlayer?) {
        exo?.apply { playWhenReady = false; pause() }
    }

    fun warmPausePlayer(exo: ExoPlayer?) {
        exo?.apply { playWhenReady = false; pause(); clearVideoSurface() }
    }

    fun stopAndClearPlayer(exo: ExoPlayer?) {
        exo?.apply { playWhenReady = false; pause(); stop(); clearMediaItems(); clearVideoSurface() }
    }

    fun releasePlayer(exo: ExoPlayer?, listener: Player.Listener) {
        exo?.apply { removeListener(listener); playWhenReady = false; clearVideoSurface(); release() }
    }

    fun safeCurrentPositionMs(exo: ExoPlayer?): Long {
        val pos = exo?.currentPosition ?: return 0L
        return if (pos > 0L) pos else 0L
    }
}
