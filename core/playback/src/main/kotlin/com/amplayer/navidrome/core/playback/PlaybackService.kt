package com.amplayer.navidrome.core.playback

import android.app.KeyguardManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Bundle
import android.os.PowerManager
import androidx.core.content.ContextCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioOutput
import androidx.media3.exoplayer.audio.AudioOutputProvider
import androidx.media3.exoplayer.audio.AudioTrackAudioOutputProvider
import androidx.media3.session.CommandButton
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import com.amplayer.navidrome.core.model.MixerNegotiationStatus
import com.amplayer.navidrome.core.model.QueueSourceContext
import com.amplayer.navidrome.core.model.QueueSourceType
import com.amplayer.navidrome.core.model.RepeatMode
import com.amplayer.navidrome.core.playback.auto.AndroidAutoMediaTree
import com.amplayer.navidrome.core.playback.buffer.AmLoadControlFactory
import com.amplayer.navidrome.core.playback.dsp.AmRenderersFactory
import com.amplayer.navidrome.core.playback.dsp.DspProcessorChain
import com.amplayer.navidrome.core.playback.dsp.PlaybackSpeedConfig
import com.amplayer.navidrome.core.playback.output.AaudioAudioOutputProvider
import com.amplayer.navidrome.core.playback.output.AaudioRoutingKey
import com.amplayer.navidrome.core.playback.output.AaudioStreamInfo
import com.amplayer.navidrome.core.playback.output.Android14MixerAttributeNegotiator
import com.amplayer.navidrome.core.playback.output.MixerNegotiationResult
import com.amplayer.navidrome.core.playback.output.UsbMixerNegotiator
import com.amplayer.navidrome.core.playback.stream.SubsonicMediaSourceFactory
import com.amplayer.navidrome.core.playback.usb.UsbExclusiveAudioOutputProvider
import com.amplayer.navidrome.core.playback.usb.UsbExclusiveServiceBridge
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject

/**
 * Standalone foreground [MediaLibraryService] owning the singleton [ExoPlayer] and
 * [MediaLibrarySession].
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

    private class ManagedPlayerHandle(
        @Volatile var isPrimary: Boolean,
        var outputProvider: AaudioAudioOutputProvider? = null,
        var usbOutputProvider: UsbExclusiveAudioOutputProvider? = null,
        @Volatile var activeOutput: AudioOutput? = null,
        @Volatile var activeMixer: MixerNegotiationResult? = null,
        @Volatile var latestAaudioInfo: AaudioStreamInfo? = null,
    )

    private class GatedUsbMixerNegotiator(
        private val delegate: UsbMixerNegotiator,
        private val isPrimary: () -> Boolean,
    ) : UsbMixerNegotiator {
        override fun isAvailable(): Boolean = isPrimary() && delegate.isAvailable()

        override fun negotiate(
            generation: Long,
            device: AudioDeviceInfo?,
            config: AudioOutputProvider.OutputConfig,
            routing: AaudioRoutingKey,
        ): MixerNegotiationResult = if (isPrimary()) {
            delegate.negotiate(generation, device, config, routing)
        } else {
            MixerNegotiationResult(MixerNegotiationStatus.NOT_APPLICABLE)
        }

        override fun clear(generation: Long?): Boolean =
            if (isPrimary()) delegate.clear(generation) else true

        override fun onRouteChanged(deviceId: Int?, disconnectedIds: Set<Int>) {
            if (isPrimary()) delegate.onRouteChanged(deviceId, disconnectedIds)
        }
    }

    private var screenReceiverRegistered: Boolean = false
    private var exoPlayer: ExoPlayer? = null
    private var sessionPlayer: PlaybackSessionForwardingPlayer? = null
    private var mediaLibrarySession: MediaLibrarySession? = null
    private var mixerNegotiator: Android14MixerAttributeNegotiator? = null
    private var primaryHandle: ManagedPlayerHandle? = null
    private var secondaryHandle: ManagedPlayerHandle? = null
    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val powerManager = context.getSystemService(PowerManager::class.java)
            val keyguardManager = context.getSystemService(KeyguardManager::class.java)
            val isInteractive = when (intent.action) {
                Intent.ACTION_SCREEN_OFF -> false
                Intent.ACTION_SCREEN_ON, Intent.ACTION_USER_PRESENT -> true
                else -> powerManager?.isInteractive != false
            }
            val isKeyguardLocked = when (intent.action) {
                Intent.ACTION_USER_PRESENT -> false
                else -> keyguardManager?.isKeyguardLocked == true
            }
            playbackEngine.setDeviceLockScreenState(
                isInteractive = isInteractive,
                isKeyguardLocked = isKeyguardLocked,
            )
        }
    }

    override fun onCreate() {
        super.onCreate()
        val audioManager = applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        mixerNegotiator = Android14MixerAttributeNegotiator(audioManager)
        playbackEngine.usbSessionManager.startMonitoring()
        PlaybackOutputRoutes.start(applicationContext, audioManager) { deviceId, disconnectedIds ->
            primaryHandle?.outputProvider?.onRouteChanged(deviceId, disconnectedIds)
            secondaryHandle?.outputProvider?.onRouteChanged(deviceId, disconnectedIds)
        }
        PlaybackOutputRoutes.bindDopRuntime(
            settingsProvider = { playbackEngine.currentPlaybackSettings },
            volumeProvider = { playbackEngine.currentPlayerVolume },
            onInvalidatedMidStream = { playbackEngine.onDopInvalidatedMidStream() },
            isMixerBlockedForDevice = { deviceId -> primaryHandle?.outputProvider?.isMixerBlockedForDevice(deviceId) == true },
        )
        val initialPrimaryHandle = ManagedPlayerHandle(isPrimary = true)
        primaryHandle = initialPrimaryHandle
        val primary = buildConfiguredExoPlayer(
            handle = initialPrimaryHandle,
            handleAudioFocus = true,
        )
        playbackEngine.onOutputBackendConfigChanged = {
            primaryHandle?.usbOutputProvider?.invalidateUsbRouting(); primaryHandle?.outputProvider?.invalidateRouting()
            secondaryHandle?.usbOutputProvider?.invalidateUsbRouting(); secondaryHandle?.outputProvider?.invalidateRouting()
        }
        val primaryPlayer = primary.player
        exoPlayer = primaryPlayer
        val initialState = playbackEngine.uiState.value
        val initialButtons = buildCustomButtons(initialState.isCurrentSongStarred, initialState.repeatMode)
        val wrappedPrimary = wrapSessionPlayer(primaryPlayer)
        playbackEngine.onSessionPlaybackIntentChanged = { sessionPlayer?.notifyEffectivePlaybackIntentChanged() }
        val sessionBuilder = MediaLibrarySession.Builder(this, wrappedPrimary, PlaybackLibrarySessionCallback())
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

        val powerManager = getSystemService(PowerManager::class.java)
        val keyguardManager = getSystemService(KeyguardManager::class.java)
        playbackEngine.setDeviceLockScreenState(
            isInteractive = powerManager?.isInteractive != false,
            isKeyguardLocked = keyguardManager?.isKeyguardLocked == true,
        )
        playbackEngine.attachServicePlayer(
            primary = primary,
            audioAnalytics = primary.audioAnalytics,
            decoderRetry = requireNotNull(primary.decoderRetry),
            secondaryPlayerFactory = ::buildSecondaryPlayer,
            onSecondaryPlayerReleased = ::releaseSecondaryOutputProvider,
            onPrimaryPlayerPromoted = ::onPrimaryPlayerPromoted,
            isScreenInteractive = { powerManager?.isInteractive != false },
            onSessionLayoutChanged = { isStarred, repeatMode ->
                val buttons = buildCustomButtons(isStarred, repeatMode)
                session.setCustomLayout(buttons)
                session.setMediaButtonPreferences(buttons)
            },
        )
        ContextCompat.registerReceiver(
            this,
            screenReceiver,
            IntentFilter(Intent.ACTION_SCREEN_ON).apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_USER_PRESENT)
            },
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        screenReceiverRegistered = true
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? = mediaLibrarySession

    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = exoPlayer
        if (player == null || !player.playWhenReady || player.mediaItemCount == 0) stopSelf()
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        try {
            if (screenReceiverRegistered) {
                runCatching { unregisterReceiver(screenReceiver) }
                screenReceiverRegistered = false
            }
            playbackEngine.onOutputBackendConfigChanged = null; playbackEngine.onSessionPlaybackIntentChanged = null
            playbackEngine.detachServicePlayer()
            playbackEngine.usbSessionManager.stopMonitoringAndRelease()
            mediaLibrarySession?.release(); mediaLibrarySession = null; sessionPlayer = null
            exoPlayer?.release(); exoPlayer = null
            primaryHandle?.usbOutputProvider?.release(); primaryHandle?.outputProvider?.release()
            primaryHandle?.usbOutputProvider = null; primaryHandle?.outputProvider = null; primaryHandle = null
            releaseSecondaryOutputProvider()
            mixerNegotiator?.clear(); mixerNegotiator = null
            PlaybackOutputRoutes.stop()
        } finally {
            serviceScope.cancel()
            super.onDestroy()
        }
    }

    private fun buildSecondaryPlayer(): PlayerAudioChain {
        val handle = ManagedPlayerHandle(isPrimary = false)
        secondaryHandle = handle
        return try {
            buildConfiguredExoPlayer(handle = handle, handleAudioFocus = false)
        } catch (error: Exception) {
            if (secondaryHandle === handle) {
                secondaryHandle = null
            }
            handle.outputProvider?.release()
            handle.outputProvider = null
            throw error
        }
    }

    private fun releaseSecondaryOutputProvider() {
        val handle = secondaryHandle ?: return
        secondaryHandle = null
        handle.outputProvider?.release()
        handle.outputProvider = null
    }

    private fun onPrimaryPlayerPromoted(
        oldPrimary: PlayerAudioChain,
        newPrimary: PlayerAudioChain,
    ) {
        // Atomically zero any transient Automix bass-swap coefficients so user 32-band PEQ and
        // normal DSP are 100% restored on the promoted primary with zero seekTo and zero decoder reset.
        newPrimary.dspChain.clearTransientAutomixDsp()
        oldPrimary.dspChain.clearTransientAutomixDsp()

        val oldHandle = primaryHandle
        val newHandle = secondaryHandle
        oldHandle?.isPrimary = false
        mixerNegotiator?.clear()
        if (newHandle != null) {
            newHandle.isPrimary = true
            primaryHandle = newHandle
            secondaryHandle = null
        }
        exoPlayer = newPrimary.player

        // Upgrade promoted player before releasing old primary so audio focus transfers cleanly
        // and identical AudioAttributes skip AudioRenderer/AudioSink flush (zero stutter).
        newPrimary.player.setAudioAttributes(MUSIC_AUDIO_ATTRIBUTES, /* handleAudioFocus = */ true)
        newPrimary.player.setHandleAudioBecomingNoisy(true)
        newPrimary.player.setWakeMode(C.WAKE_MODE_LOCAL)

        // Hot-swap MediaLibrarySession onto the already-playing promoted player.
        mediaLibrarySession?.setPlayer(wrapSessionPlayer(newPrimary.player))

        // Replay promoted output telemetry into PlaybackOutputRoutes for Signal Path.
        val promotedOutput = newHandle?.activeOutput
        if (promotedOutput != null) {
            PlaybackOutputRoutes.onOutputCreated(
                promotedOutput,
                newHandle.activeMixer ?: MixerNegotiationResult(MixerNegotiationStatus.NOT_APPLICABLE),
            )
            newHandle.latestAaudioInfo?.let(PlaybackOutputRoutes::onAaudioInfoUpdated)
        }

        // Demote and release the silent faded-out old primary player.
        oldPrimary.player.setHandleAudioBecomingNoisy(false)
        oldPrimary.player.setWakeMode(C.WAKE_MODE_NONE)
        oldPrimary.player.release()
        oldHandle?.outputProvider?.release()
        oldHandle?.outputProvider = null
    }

    private fun buildConfiguredExoPlayer(
        handle: ManagedPlayerHandle,
        handleAudioFocus: Boolean,
    ): PlayerAudioChain {
        val dspChain = DspProcessorChain()
        val audioAnalytics = PlaybackAudioAnalytics()
        val decoderRetry = AudioDecoderRetryState()
        val gatedMixerNegotiator = mixerNegotiator?.let { delegate ->
            GatedUsbMixerNegotiator(delegate = delegate, isPrimary = { handle.isPrimary })
        }

        val outputStreamOffsetUs = AtomicLong(0L)
        val renderersFactory = AmRenderersFactory(
            context = applicationContext,
            dspChain = dspChain,
            onDecodedPcmConfigured = audioAnalytics::onDecodedPcmConfigured,
            createAudioOutputProvider = { ctx ->
                val audioTrackProvider = AudioTrackAudioOutputProvider.Builder(ctx)
                    .setMaxPlaybackSpeed(PlaybackSpeedConfig.MAX_SPEED)
                    .build()
                val provider = AaudioAudioOutputProvider(
                    fallback = audioTrackProvider,
                    routingStateProvider = {
                        val settings = playbackEngine.currentPlaybackSettings
                        val speedActive = !settings.directBypass &&
                            playbackEngine.currentEffectivePlaybackSpeed != PlaybackSpeedConfig.DEFAULT_SPEED
                        AaudioRoutingKey(
                            preference = settings.outputBackendPreference,
                            directBypass = settings.directBypass,
                            playbackSpeedActive = speedActive,
                        )
                    },
                    mixerNegotiator = gatedMixerNegotiator,
                    routedDeviceProvider = PlaybackOutputRoutes::deviceForNewOutput,
                    onOutputCreated = { output, mixer ->
                        handle.activeOutput = output
                        handle.activeMixer = mixer
                        if (handle.isPrimary) PlaybackOutputRoutes.onOutputCreated(output, mixer)
                    },
                    onOutputReleased = { output ->
                        if (handle.activeOutput === output) {
                            handle.activeOutput = null
                            handle.activeMixer = null
                            handle.latestAaudioInfo = null
                        }
                        if (handle.isPrimary) PlaybackOutputRoutes.onOutputReleased(output)
                    },
                    onAaudioStreamInfo = { info ->
                        handle.latestAaudioInfo = info
                        if (handle.isPrimary) PlaybackOutputRoutes.onAaudioInfoUpdated(info)
                    },
                    onMixerInvalidated = { if (handle.isPrimary) PlaybackOutputRoutes.onMixerInvalidated() },
                    streamOffsetUsProvider = outputStreamOffsetUs::get,
                    onOutputStalledFallback = { lostBufferedMs, resumePositionMs ->
                        if (handle.isPrimary) playbackEngine.onAudioOutputStallFallback(lostBufferedMs, resumePositionMs)
                    },
                )
                handle.outputProvider = provider
                val wrapped = UsbExclusiveServiceBridge.wrapOutputProvider(provider, playbackEngine) { handle.isPrimary }
                handle.usbOutputProvider = wrapped as? UsbExclusiveAudioOutputProvider
                wrapped
            },
            onOutputStreamOffsetChanged = outputStreamOffsetUs::set,
        )

        val bufferProfile = playbackEngine.currentPlaybackSettings.bufferProfile
        val player = ExoPlayer.Builder(applicationContext, renderersFactory)
            .setAnalyticsCollector(audioAnalytics)
            .setTrackSelector(
                AudioDecoderRetryTrackSelector(
                    context = applicationContext,
                    retry = decoderRetry,
                    directPlayback = { playbackEngine.currentPlaybackSettings.directBypass },
                ),
            )
            .setMediaSourceFactory(mediaSourceFactory)
            .setLoadControl(AmLoadControlFactory.create(bufferProfile))
            .setAudioAttributes(MUSIC_AUDIO_ATTRIBUTES, handleAudioFocus)
            .setHandleAudioBecomingNoisy(handleAudioFocus)
            .setWakeMode(if (handle.isPrimary) C.WAKE_MODE_LOCAL else C.WAKE_MODE_NONE)
            .build()
        return PlayerAudioChain(
            player = player,
            dspChain = dspChain,
            audioAnalytics = audioAnalytics,
            decoderRetry = decoderRetry,
        )
    }

    private fun wrapSessionPlayer(player: ExoPlayer): PlaybackSessionForwardingPlayer =
        PlaybackSessionForwardingPlayer(player, playbackEngine::play, playbackEngine::pause) {
            playbackEngine.effectiveSessionPlayingOverride
        }.also { sessionPlayer = it }

    private fun buildCustomButtons(
        isStarred: Boolean,
        repeatMode: RepeatMode,
    ): List<CommandButton> {
        val favoriteButton = CommandButton.Builder(
            if (isStarred) CommandButton.ICON_HEART_FILLED else CommandButton.ICON_HEART_UNFILLED,
        )
            .setDisplayName(
                getString(
                    if (isStarred) R.string.playback_action_unfavorite
                    else R.string.playback_action_favorite,
                ),
            )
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
            .setDisplayName(getString(R.string.playback_action_repeat))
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
                val items = try {
                    androidAutoMediaTree.getChildren(parentId, page, pageSize)
                } catch (ce: CancellationException) {
                    future.cancel(false)
                    throw ce
                } catch (_: Exception) {
                    emptyList()
                }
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
                val item = try {
                    androidAutoMediaTree.getItem(mediaId)
                } catch (ce: CancellationException) {
                    future.cancel(false)
                    throw ce
                } catch (_: Exception) {
                    null
                }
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
                val count = try {
                    androidAutoMediaTree.search(query)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Exception) {
                    0
                }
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
                val items = try {
                    androidAutoMediaTree.getSearchResult(query, page, pageSize)
                } catch (ce: CancellationException) {
                    future.cancel(false)
                    throw ce
                } catch (_: Exception) {
                    emptyList()
                }
                future.set(LibraryResult.ofItemList(ImmutableList.copyOf(items), params))
            }
            return future
        }
    }

    companion object {
        private val MUSIC_AUDIO_ATTRIBUTES: AudioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()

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
