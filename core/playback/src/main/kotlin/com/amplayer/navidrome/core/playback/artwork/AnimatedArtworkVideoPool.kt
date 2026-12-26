package com.amplayer.navidrome.core.playback.artwork

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Surface
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import com.amplayer.navidrome.core.network.SharedOkHttpClient
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.OkHttpClient

/**
 * Immutable live state exposed by [AnimatedArtworkVideoPool] to UI hosts.
 * [firstFrameRendered] transitions to `true` STRICTLY inside `Player.Listener.onRenderedFirstFrame()`
 * (never on `Player.STATE_READY`) so static-to-dynamic handoff never flashes black or blank frames.
 */
data class AnimatedArtworkDecoderState(
    val owner: AnimatedArtworkOwner = AnimatedArtworkOwner.NONE,
    val requestKey: String? = null,
    val requestGeneration: Long = 0L,
    val firstFrameRendered: Boolean = false,
    val isDecoding: Boolean = false,
    val hasAttachedSurface: Boolean = false,
    val videoAspectRatio: Float? = null,
    val hasError: Boolean = false,
    val errorCode: String? = null,
) {
    val activeDecoderCount: Int
        get() = if (isDecoding && hasAttachedSurface && !hasError) 1 else 0
}

/**
 * Single-decoder muted, zero-audio-focus Media3 video pool shared exclusively between
 * Album Detail and full-screen Now Playing.
 *
 * Hard invariants enforced by construction:
 * - At most ONE [ExoPlayer] video decoder exists process-wide (`maxActiveDecoders <= 1`).
 * - Audio and text tracks are disabled in [DefaultTrackSelector], `volume = 0f`,
 *   `setHandleAudioBecomingNoisy(false)`, and `setAudioAttributes(..., handleAudioFocus = false)`
 *   so animated artwork NEVER requests or hijacks Android audio focus.
 * - Expanded [AnimatedArtworkOwner.PLAYER] exclusively preempts [AnimatedArtworkOwner.ALBUM].
 */
@OptIn(UnstableApi::class)
@Singleton
class AnimatedArtworkVideoPool @Inject constructor(
    @ApplicationContext private val context: Context,
    @SharedOkHttpClient private val okHttpClient: OkHttpClient,
    val diskCache: AnimatedArtworkDiskCache,
) {
    private val mainHandler = Handler(Looper.getMainLooper())

    private var player: ExoPlayer? = null
    private var session = AnimatedArtworkPoolSessionState()
    private var boundSurface: Surface? = null

    private val _state = MutableStateFlow(AnimatedArtworkDecoderState())
    val state: StateFlow<AnimatedArtworkDecoderState> = _state.asStateFlow()

    private val playerListener = object : Player.Listener {
        override fun onRenderedFirstFrame() {
            session = session.onFirstFrameRendered()
            val current = _state.value
            if (current.owner == session.activeOwner && current.requestGeneration == session.generation && !current.hasError) {
                _state.value = current.copy(
                    firstFrameRendered = session.firstFrameReady,
                    isDecoding = session.isDecoding,
                    hasAttachedSurface = session.hasValidSurface && session.boundSurfaceOwner == session.activeOwner,
                )
            }
        }

        override fun onVideoSizeChanged(videoSize: VideoSize) {
            if (videoSize.width <= 0 || videoSize.height <= 0) return
            val ratio = (videoSize.width.toFloat() * videoSize.pixelWidthHeightRatio) / videoSize.height.toFloat()
            if (!ratio.isFinite() || ratio <= 0f) return
            val current = _state.value
            if (current.owner == session.activeOwner && current.requestGeneration == session.generation) {
                _state.value = current.copy(videoAspectRatio = ratio)
            }
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            session = session.onIsPlayingChanged(isPlaying)
            val current = _state.value
            if (current.owner == session.activeOwner && current.requestGeneration == session.generation) {
                _state.value = current.copy(
                    isDecoding = session.isDecoding,
                    firstFrameRendered = if (isPlaying) session.firstFrameReady else current.firstFrameRendered,
                    hasAttachedSurface = session.hasValidSurface && session.boundSurfaceOwner == session.activeOwner,
                )
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            val code = error.errorCodeName
            Log.w(TAG, "Animated artwork decode failed (owner=${session.activeOwner.wireKey}, code=$code)")
            session = session.copy(
                desiredPlayingOwner = AnimatedArtworkOwner.NONE,
                hasRenderedFrameForMedia = false,
                isDecoding = false,
                hasError = true,
            )
            val current = _state.value
            _state.value = current.copy(
                firstFrameRendered = false,
                isDecoding = false,
                hasError = true,
                errorCode = code,
            )
            AnimatedArtworkDiagnosticsBridge.updateState(
                owner = session.activeOwner,
                phase = AnimatedArtworkPlaybackPhase.ERROR,
                activeDecoders = 0,
                firstFrameRendered = false,
                pauseReason = code,
                eventName = "decode_error",
            )
            pauseInternal()
        }
    }

    /**
     * Claims exclusive decoder ownership for [owner] and prepares/starts muted looping playback.
     * [AnimatedArtworkOwner.ALBUM] requests are rejected while [AnimatedArtworkOwner.PLAYER] holds
     * exclusive foreground ownership so occluded Album Detail never steals the decoder.
     */
    fun acquireAndPlay(
        owner: AnimatedArtworkOwner,
        requestKey: String,
        generation: Long,
        mediaUrl: String,
        headers: Map<String, String>,
        allowDiskCacheWrite: Boolean,
        cacheOnly: Boolean = false,
        mimeType: String? = null,
    ) {
        runOnMain {
            if (owner == AnimatedArtworkOwner.NONE) return@runOnMain
            if (owner == AnimatedArtworkOwner.ALBUM && session.activeOwner == AnimatedArtworkOwner.PLAYER) {
                return@runOnMain
            }

            val sameOwnerAndMedia = session.isSamePreparedMedia(owner, requestKey, mediaUrl, generation)
            val previousOwner = session.activeOwner
            session = session.onAcquire(owner, requestKey, mediaUrl, generation)
            val exo = ensurePlayer()
            val surfaceReady = session.boundSurfaceOwner == owner && boundSurface?.isValid == true

            if (sameOwnerAndMedia) {
                if (surfaceReady) {
                    exo.setVideoSurface(boundSurface)
                }
                resumePreparedPlayer(exo)
                val nowPlaying = exo.isPlaying
                session = session.onIsPlayingChanged(nowPlaying)
                _state.value = _state.value.copy(
                    owner = owner,
                    requestKey = requestKey,
                    requestGeneration = generation,
                    isDecoding = session.isDecoding,
                    firstFrameRendered = session.firstFrameReady && (nowPlaying || _state.value.firstFrameRendered),
                    hasAttachedSurface = surfaceReady,
                    hasError = false,
                )
                return@runOnMain
            }

            if (previousOwner != owner) {
                exo.clearVideoSurface()
            }

            _state.value = AnimatedArtworkDecoderState(
                owner = owner,
                requestKey = requestKey,
                requestGeneration = generation,
                firstFrameRendered = false,
                isDecoding = false,
                hasAttachedSurface = surfaceReady,
                videoAspectRatio = null,
                hasError = false,
                errorCode = null,
            )

            try {
                val mediaSource = buildMediaSource(
                    mediaUrl = mediaUrl,
                    headers = headers,
                    allowDiskCacheWrite = allowDiskCacheWrite,
                    cacheOnly = cacheOnly,
                    mimeType = mimeType,
                )
                exo.stop()
                exo.clearMediaItems()
                if (surfaceReady) {
                    exo.setVideoSurface(boundSurface)
                }
                exo.setMediaSource(mediaSource)
                exo.repeatMode = Player.REPEAT_MODE_ONE
                exo.volume = 0f
                exo.playWhenReady = true
                exo.prepare()
            } catch (t: Throwable) {
                Log.w(TAG, "Failed to prepare animated artwork media source: ${t.javaClass.simpleName}")
                session = session.copy(
                    desiredPlayingOwner = AnimatedArtworkOwner.NONE,
                    isDecoding = false,
                    hasError = true,
                )
                _state.value = _state.value.copy(
                    firstFrameRendered = false,
                    isDecoding = false,
                    hasError = true,
                    errorCode = t.javaClass.simpleName,
                )
            }
        }
    }

    /** Attaches a [TextureView] [Surface] for [owner], resuming decoding if [owner] desires playback. */
    fun attachSurface(owner: AnimatedArtworkOwner, surface: Surface?) {
        runOnMain {
            if (owner == AnimatedArtworkOwner.NONE) return@runOnMain
            if (owner == AnimatedArtworkOwner.ALBUM && session.activeOwner == AnimatedArtworkOwner.PLAYER) {
                return@runOnMain
            }
            val isValid = surface?.isValid == true
            val surfaceChanged = boundSurface !== surface || session.boundSurfaceOwner != owner
            boundSurface = if (isValid) surface else null
            session = session.onSurfaceAttached(owner, isValid)
            if (session.activeOwner == owner) {
                player?.let { exo ->
                    if (surfaceChanged) {
                        exo.setVideoSurface(boundSurface)
                    }
                    if (session.shouldResumeOnSurfaceAttach(owner)) {
                        resumePreparedPlayer(exo)
                        session = session.onIsPlayingChanged(exo.isPlaying)
                    }
                }
                val current = _state.value
                _state.value = current.copy(
                    hasAttachedSurface = isValid,
                    isDecoding = session.isDecoding,
                    firstFrameRendered = if (session.isDecoding) session.firstFrameReady else current.firstFrameRendered,
                )
            }
        }
    }

    /** Detaches [surface] if still bound to [owner] and marks decoder inactive until re-attached. */
    fun detachSurface(owner: AnimatedArtworkOwner, surface: Surface?) {
        runOnMain {
            if (session.boundSurfaceOwner == owner && (surface == null || boundSurface === surface)) {
                boundSurface = null
                session = session.onSurfaceDetached(owner)
                if (session.activeOwner == owner) {
                    player?.clearVideoSurface()
                    _state.value = _state.value.copy(
                        hasAttachedSurface = false,
                        isDecoding = false,
                    )
                }
            }
        }
    }

    /** Pauses decoding for [owner] while keeping the last rendered texture frame intact for smooth rollback. */
    fun pauseOwner(owner: AnimatedArtworkOwner, reason: String) {
        runOnMain {
            if (session.activeOwner != owner) return@runOnMain
            pauseInternal()
            session = session.onPause(owner)
            val current = _state.value
            _state.value = current.copy(isDecoding = false)
            AnimatedArtworkDiagnosticsBridge.updateState(
                owner = owner,
                phase = AnimatedArtworkPlaybackPhase.PAUSED_FALLBACK,
                activeDecoders = 0,
                firstFrameRendered = false,
                pauseReason = reason,
                eventName = "owner_paused",
            )
        }
    }

    /** Releases ownership held by [owner], immediately freeing the decoder slot for another visible host. */
    fun releaseOwner(owner: AnimatedArtworkOwner, reason: String = "owner_released") {
        runOnMain {
            if (session.boundSurfaceOwner == owner) {
                boundSurface = null
            }
            val wasActive = session.activeOwner == owner
            session = session.onRelease(owner)
            if (!wasActive) return@runOnMain
            player?.let { exo ->
                exo.playWhenReady = false
                exo.pause()
                exo.stop()
                exo.clearMediaItems()
                exo.clearVideoSurface()
            }
            _state.value = AnimatedArtworkDecoderState()
            AnimatedArtworkDiagnosticsBridge.updateState(
                owner = AnimatedArtworkOwner.NONE,
                phase = AnimatedArtworkPlaybackPhase.IDLE,
                activeDecoders = 0,
                firstFrameRendered = false,
                pauseReason = reason,
                eventName = "owner_released",
            )
        }
    }

    /** Immediately pauses and releases the underlying MediaCodec decoder (background / screen off / trimMemory). */
    fun releaseDecoder(reason: String = "decoder_released") {
        runOnMain {
            player?.let { exo ->
                exo.removeListener(playerListener)
                exo.playWhenReady = false
                exo.clearVideoSurface()
                exo.release()
            }
            player = null
            val previousOwner = session.activeOwner
            session = AnimatedArtworkPoolSessionState()
            boundSurface = null
            _state.value = AnimatedArtworkDecoderState()
            AnimatedArtworkDiagnosticsBridge.updateState(
                owner = AnimatedArtworkOwner.NONE,
                phase = if (previousOwner == AnimatedArtworkOwner.NONE) {
                    AnimatedArtworkPlaybackPhase.IDLE
                } else {
                    AnimatedArtworkPlaybackPhase.PAUSED_FALLBACK
                },
                activeDecoders = 0,
                firstFrameRendered = false,
                pauseReason = reason,
                eventName = "decoder_released",
            )
        }
    }

    private fun resumePreparedPlayer(exo: ExoPlayer) {
        exo.repeatMode = Player.REPEAT_MODE_ONE
        exo.volume = 0f
        when (exo.playbackState) {
            Player.STATE_IDLE -> exo.prepare()
            Player.STATE_ENDED -> exo.seekTo(0L)
        }
        exo.playWhenReady = true
        exo.play()
    }

    private fun pauseInternal() {
        player?.let { exo ->
            exo.playWhenReady = false
            exo.pause()
        }
    }

    private fun ensurePlayer(): ExoPlayer {
        player?.let { return it }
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
                addListener(playerListener)
                player = this
            }
    }

    private fun buildMediaSource(
        mediaUrl: String,
        headers: Map<String, String>,
        allowDiskCacheWrite: Boolean,
        cacheOnly: Boolean,
        mimeType: String? = null,
    ): androidx.media3.exoplayer.source.MediaSource {
        val uri = Uri.parse(mediaUrl)
        val mediaItem = MediaItem.Builder()
            .setUri(uri)
            .apply {
                if (!mimeType.isNullOrBlank()) {
                    setMimeType(mimeType)
                }
            }
            .build()
        val isRemote = AnimatedArtworkCachePolicy.isRemoteUrl(mediaUrl)
        val dataSourceFactory: DataSource.Factory = if (isRemote) {
            val httpFactory = OkHttpDataSource.Factory(okHttpClient).apply {
                if (headers.isNotEmpty()) {
                    setDefaultRequestProperties(headers)
                }
            }
            diskCache.wrapDataSourceFactory(
                upstreamFactory = httpFactory,
                allowWrite = allowDiskCacheWrite,
                cacheOnly = cacheOnly,
            )
        } else {
            DefaultDataSource.Factory(context)
        }
        val cleanPath = mediaUrl.substringBefore('?').substringBefore('#').lowercase()
        return when {
            cleanPath.endsWith(".m3u8") -> HlsMediaSource.Factory(dataSourceFactory).createMediaSource(mediaItem)
            !isRemote || cleanPath.endsWith(".mp4") || cleanPath.endsWith(".mov") || cleanPath.endsWith(".m4v") || cleanPath.endsWith(".webm") ->
                ProgressiveMediaSource.Factory(dataSourceFactory).createMediaSource(mediaItem)
            else -> DefaultMediaSourceFactory(dataSourceFactory).createMediaSource(mediaItem)
        }
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }

    private companion object {
        const val TAG = "AnimatedArtworkPool"
    }
}
