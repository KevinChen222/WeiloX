package com.amplayer.navidrome.core.playback

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Bundle
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioOutput
import androidx.media3.exoplayer.audio.AudioTrackAudioOutputProvider
import androidx.media3.session.CommandButton
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import com.amplayer.navidrome.core.model.QueueSourceContext
import com.amplayer.navidrome.core.model.QueueSourceType
import com.amplayer.navidrome.core.model.RepeatMode
import com.amplayer.navidrome.core.playback.auto.AndroidAutoMediaTree
import com.amplayer.navidrome.core.playback.buffer.AmLoadControlFactory
import com.amplayer.navidrome.core.playback.dsp.AmRenderersFactory
import com.amplayer.navidrome.core.playback.dsp.DspProcessorChain
import com.amplayer.navidrome.core.playback.output.AaudioAudioOutputProvider
import com.amplayer.navidrome.core.playback.output.AaudioRoutingKey
import com.amplayer.navidrome.core.playback.output.Android14MixerAttributeNegotiator
import com.amplayer.navidrome.core.playback.stream.SubsonicMediaSourceFactory
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Standalone foreground [MediaLibraryService] owning the singleton [ExoPlayer] and
 * [MediaLibrarySession] (M2.1, M2.11, M2.12, M6.11, M6.14).
 *
 * Features:
 * - Strict 12 MB [AmLoadControlFactory] audio buffer cap & radio-friendly prefetching.
 * - 3-tier offline-first routing & NAS spin-up resilient [SubsonicMediaSourceFactory].
 * - Real-time [ReplayGainAudioProcessor] DSP pipeline.
 * - Android 15/16 `MediaButtonPreferences` favorite (♥) & repeat slots + ColorOS AOD metadata.
 * - Full Android Auto browse & search tree via [AndroidAutoMediaTree].
 */
@UnstableApi
@AndroidEntryPoint
class PlaybackService : MediaLibraryService() {

    @Inject
    internal lateinit var playbackEngine: PlaybackEngine

    @Inject
    internal lateinit var mediaSourceFactory: SubsonicMediaSourceFactory

    @Inject
    internal lateinit var androidAutoMediaTree: AndroidAutoMediaTree

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var exoPlayer: ExoPlayer? = null
    private var mediaLibrarySession: MediaLibrarySession? = null
    private var mixerNegotiator: Android14MixerAttributeNegotiator? = null
    private var primaryOutputProvider: AaudioAudioOutputProvider? = null

    override fun onCreate() {
        super.onCreate()
        PlaybackOutputRoutes.initContext(applicationContext)
        val audioManager = applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val negotiator = Android14MixerAttributeNegotiator(audioManager)
        mixerNegotiator = negotiator
        PlaybackOutputRoutes.registerDopRuntime(
            mixerNegotiator = negotiator,
            settingsProvider = { playbackEngine.currentPlaybackSettings },
            playerVolumeProvider = { playbackEngine.currentPlayerVolume },
            onDopInvalidatedMidStream = playbackEngine::onDopInvalidatedMidStream,
        )
        val audioAnalytics = PlaybackAudioAnalytics()
        val decoderRetry = AudioDecoderRetryState()
        val primary = buildConfiguredExoPlayer(
            handleAudioFocus = true,
            audioAnalytics = audioAnalytics,
            decoderRetry = decoderRetry,
            onOutputCreated = PlaybackOutputRoutes::onOutputCreated,
            isPrimary = true,
        )
        playbackEngine.onOutputBackendConfigChanged = {
            primaryOutputProvider?.notifyFormatSupportChanged()
        }
        val primaryPlayer = primary.player
        exoPlayer = primaryPlayer

        val initialState = playbackEngine.uiState.value
        val initialButtons = buildCustomButtons(
            isStarred = initialState.isCurrentSongStarred,
            repeatMode = initialState.repeatMode,
        )
        val sessionBuilder = MediaLibrarySession.Builder(
            this,
            primaryPlayer,
            PlaybackLibrarySessionCallback(),
        )
            .setCustomLayout(initialButtons)
            .setMediaButtonPreferences(initialButtons)
        packageManager.getLaunchIntentForPackage(packageName)?.let { launchIntent ->
            val pendingIntent = PendingIntent.getActivity(
                this,
                0,
                launchIntent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            sessionBuilder.setSessionActivity(pendingIntent)
        }
        val session = sessionBuilder.build()
        mediaLibrarySession = session

        playbackEngine.attachServicePlayer(
            primary = primary,
            audioAnalytics = audioAnalytics,
            decoderRetry = decoderRetry,
            secondaryPlayerFactory = { buildConfiguredExoPlayer(handleAudioFocus = false) },
            onSessionLayoutChanged = { isStarred, repeatMode ->
                val buttons = buildCustomButtons(isStarred, repeatMode)
                session.setCustomLayout(buttons)
                session.setMediaButtonPreferences(buttons)
            },
        )
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? =
        mediaLibrarySession

    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = exoPlayer
        if (player == null || !player.playWhenReady || player.mediaItemCount == 0) {
            stopSelf()
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        PlaybackOutputRoutes.clearDopRuntime()
        playbackEngine.onOutputBackendConfigChanged = null
        playbackEngine.detachServicePlayer()
        mixerNegotiator?.clear()
        mixerNegotiator = null
        primaryOutputProvider = null
        mediaLibrarySession?.release()
        mediaLibrarySession = null
        exoPlayer?.release()
        exoPlayer = null
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun buildConfiguredExoPlayer(
        handleAudioFocus: Boolean,
        audioAnalytics: PlaybackAudioAnalytics? = null,
        decoderRetry: AudioDecoderRetryState? = null,
        onOutputCreated: (AudioOutput) -> Unit = {},
        isPrimary: Boolean = false,
    ): PlayerAudioChain {
        val dspChain = DspProcessorChain()
        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()

        val renderersFactory = AmRenderersFactory(
            context = applicationContext,
            dspChain = dspChain,
            onOutputCreated = onOutputCreated,
            onDecodedPcmConfigured = audioAnalytics?.let { it::onDecodedPcmConfigured },
            createAudioOutputProvider = { ctx ->
                val audioTrackProvider = AudioTrackAudioOutputProvider.Builder(ctx).build()
                val provider = AaudioAudioOutputProvider(
                    fallback = audioTrackProvider,
                    routingStateProvider = {
                        val settings = playbackEngine.currentPlaybackSettings
                        val speedActive = !settings.directBypass && settings.playbackSpeed != 1f
                        AaudioRoutingKey(
                            preference = settings.outputBackendPreference,
                            directBypass = settings.directBypass,
                            playbackSpeedActive = speedActive,
                        )
                    },
                    mixerNegotiator = if (isPrimary) mixerNegotiator else null,
                )
                if (isPrimary) {
                    primaryOutputProvider = provider
                }
                provider
            },
        )

        val bufferProfile = playbackEngine.currentPlaybackSettings.bufferProfile
        val player = ExoPlayer.Builder(applicationContext, renderersFactory)
            .apply {
                audioAnalytics?.let { setAnalyticsCollector(it) }
                decoderRetry?.let { setTrackSelector(AudioDecoderRetryTrackSelector(applicationContext, it)) }
            }
            .setMediaSourceFactory(mediaSourceFactory)
            .setLoadControl(AmLoadControlFactory.create(bufferProfile))
            .setAudioAttributes(audioAttributes, handleAudioFocus)
            .setHandleAudioBecomingNoisy(handleAudioFocus)
            .build()
        return PlayerAudioChain(player, dspChain)
    }

    private fun buildCustomButtons(
        isStarred: Boolean,
        repeatMode: RepeatMode,
    ): List<CommandButton> {
        val favoriteButton = CommandButton.Builder(
            if (isStarred) CommandButton.ICON_HEART_FILLED else CommandButton.ICON_HEART_UNFILLED,
        )
            .setDisplayName(if (isStarred) "Unfavorite" else "Favorite")
            .setCustomIconResId(
                if (isStarred) R.drawable.ic_playback_favorite_filled
                else R.drawable.ic_playback_favorite_outline,
            )
            .setSessionCommand(COMMAND_TOGGLE_FAVORITE)
            .setSlots(CommandButton.SLOT_BACK_SECONDARY, CommandButton.SLOT_OVERFLOW)
            .build()

        val repeatIconRes = when (repeatMode) {
            RepeatMode.OFF -> R.drawable.ic_playback_repeat_off
            RepeatMode.ALL -> R.drawable.ic_playback_repeat_all
            RepeatMode.ONE -> R.drawable.ic_playback_repeat_one
        }
        val repeatIconConst = when (repeatMode) {
            RepeatMode.OFF -> CommandButton.ICON_REPEAT_OFF
            RepeatMode.ALL -> CommandButton.ICON_REPEAT_ALL
            RepeatMode.ONE -> CommandButton.ICON_REPEAT_ONE
        }
        val repeatButton = CommandButton.Builder(repeatIconConst)
            .setDisplayName("Repeat")
            .setCustomIconResId(repeatIconRes)
            .setSessionCommand(COMMAND_CYCLE_REPEAT)
            .setSlots(CommandButton.SLOT_FORWARD_SECONDARY, CommandButton.SLOT_OVERFLOW)
            .build()

        return listOf(favoriteButton, repeatButton)
    }

    private inner class PlaybackLibrarySessionCallback : MediaLibrarySession.Callback {

        override fun onConnect(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): MediaSession.ConnectionResult {
            val sessionCommands = MediaSession.ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS
                .buildUpon()
                .add(COMMAND_TOGGLE_FAVORITE)
                .add(COMMAND_CYCLE_REPEAT)
                .build()
            val state = playbackEngine.uiState.value
            val customButtons = buildCustomButtons(
                isStarred = state.isCurrentSongStarred,
                repeatMode = state.repeatMode,
            )
            return MediaSession.ConnectionResult.AcceptedResultBuilder(session, controller)
                .setAvailableSessionCommands(sessionCommands)
                .setAvailablePlayerCommands(MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS)
                .setCustomLayout(customButtons)
                .setMediaButtonPreferences(customButtons)
                .build()
        }

        @Suppress("OVERRIDE_DEPRECATION", "DEPRECATION")
        override fun onPlayerCommandRequest(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            playerCommand: Int,
        ): Int = if (playerCommand == Player.COMMAND_SET_SPEED_AND_PITCH && playbackEngine.uiState.value.directBypass) {
            SessionResult.RESULT_ERROR_NOT_SUPPORTED
        } else {
            super.onPlayerCommandRequest(session, controller, playerCommand)
        }

        override fun onCustomCommand(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            customCommand: SessionCommand,
            args: Bundle,
        ): ListenableFuture<SessionResult> = when (customCommand.customAction) {
            ACTION_TOGGLE_FAVORITE -> {
                playbackEngine.toggleFavoriteCurrent()
                Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
            }

            ACTION_CYCLE_REPEAT -> {
                playbackEngine.cycleRepeatMode()
                Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
            }

            else -> super.onCustomCommand(session, controller, customCommand, args)
        }

        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
        ): ListenableFuture<MutableList<MediaItem>> {
            val resolvedSongs = mediaItems.mapNotNull { androidAutoMediaTree.findResolvedSong(it.mediaId) }
            if (resolvedSongs.isNotEmpty()) {
                playbackEngine.playSongs(
                    songs = resolvedSongs,
                    startIndex = 0,
                    sourceContext = QueueSourceContext(
                        title = "Android Auto",
                        type = QueueSourceType.SEARCH,
                    ),
                )
            }
            return Futures.immediateFuture(mediaItems)
        }

        override fun onGetLibraryRoot(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<MediaItem>> =
            Futures.immediateFuture(LibraryResult.ofItem(androidAutoMediaTree.buildRootItem(), params))

        override fun onGetChildren(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            parentId: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
            val future = SettableFuture.create<LibraryResult<ImmutableList<MediaItem>>>()
            serviceScope.launch {
                val items = runCatching {
                    androidAutoMediaTree.getChildren(parentId, page, pageSize)
                }.getOrDefault(emptyList())
                future.set(LibraryResult.ofItemList(ImmutableList.copyOf(items), params))
            }
            return future
        }

        override fun onGetItem(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            mediaId: String,
        ): ListenableFuture<LibraryResult<MediaItem>> {
            val future = SettableFuture.create<LibraryResult<MediaItem>>()
            serviceScope.launch {
                val item = runCatching { androidAutoMediaTree.getItem(mediaId) }.getOrNull()
                if (item != null) {
                    future.set(LibraryResult.ofItem(item, null))
                } else {
                    future.set(LibraryResult.ofError(SessionResult.RESULT_ERROR_BAD_VALUE))
                }
            }
            return future
        }

        override fun onSearch(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<Void>> {
            serviceScope.launch {
                val count = runCatching { androidAutoMediaTree.search(query) }.getOrDefault(0)
                session.notifySearchResultChanged(browser, query, count, params)
            }
            return Futures.immediateFuture(LibraryResult.ofVoid(params))
        }

        override fun onGetSearchResult(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
            val future = SettableFuture.create<LibraryResult<ImmutableList<MediaItem>>>()
            serviceScope.launch {
                val items = runCatching {
                    androidAutoMediaTree.getSearchResult(query, page, pageSize)
                }.getOrDefault(emptyList())
                future.set(LibraryResult.ofItemList(ImmutableList.copyOf(items), params))
            }
            return future
        }
    }

    companion object {
        const val ACTION_TOGGLE_FAVORITE: String = "com.amplayer.navidrome.action.TOGGLE_FAVORITE"
        const val ACTION_CYCLE_REPEAT: String = "com.amplayer.navidrome.action.CYCLE_REPEAT"

        val COMMAND_TOGGLE_FAVORITE: SessionCommand = SessionCommand(ACTION_TOGGLE_FAVORITE, Bundle.EMPTY)
        val COMMAND_CYCLE_REPEAT: SessionCommand = SessionCommand(ACTION_CYCLE_REPEAT, Bundle.EMPTY)

        const val BROWSE_ROOT_ID: String = AndroidAutoMediaTree.ROOT_ID
        const val BROWSE_CONTINUE_ID: String = AndroidAutoMediaTree.CONTINUE_LISTENING_ID
        const val BROWSE_RECENT_ALBUMS_ID: String = AndroidAutoMediaTree.RECENT_ALBUMS_ID
        const val BROWSE_PLAYLISTS_ID: String = AndroidAutoMediaTree.PLAYLISTS_ID
        const val BROWSE_ALBUMS_ID: String = AndroidAutoMediaTree.ALBUMS_ID
        const val BROWSE_STARRED_ID: String = AndroidAutoMediaTree.STARRED_ID
    }
}
