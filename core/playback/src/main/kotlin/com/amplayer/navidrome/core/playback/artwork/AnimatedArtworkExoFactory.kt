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
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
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
        val dataSourceFactory: DataSource.Factory = if (isRemote) {
            val httpFactory = OkHttpDataSource.Factory(okHttpClient).apply {
                if (req.headers.isNotEmpty()) setDefaultRequestProperties(req.headers)
            }
            diskCache.wrapDataSourceFactory(httpFactory, allowWrite = req.allowDiskCacheWrite, cacheOnly = req.cacheOnly)
        } else {
            DefaultDataSource.Factory(context)
        }
        val cleanPath = req.mediaUrl.substringBefore('?').substringBefore('#').lowercase()
        return when {
            cleanPath.endsWith(".m3u8") -> HlsMediaSource.Factory(dataSourceFactory).createMediaSource(mediaItem)
            !isRemote || cleanPath.endsWith(".mp4") || cleanPath.endsWith(".mov") ||
                cleanPath.endsWith(".m4v") || cleanPath.endsWith(".webm") ->
                ProgressiveMediaSource.Factory(dataSourceFactory).createMediaSource(mediaItem)
            else -> DefaultMediaSourceFactory(dataSourceFactory).createMediaSource(mediaItem)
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
