package com.amplayer.navidrome.ui.artwork

import android.content.Context
import android.graphics.Bitmap
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.PowerManager
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.amplayer.navidrome.core.designsystem.components.AnimatedArtworkHandoffSnapshot
import com.amplayer.navidrome.core.designsystem.components.AnimatedArtworkTransitionMath
import com.amplayer.navidrome.core.designsystem.components.AnimatedArtworkTransitionPhase
import com.amplayer.navidrome.core.designsystem.components.AnimatedArtworkTransitionState
import com.amplayer.navidrome.core.designsystem.theme.AlbumDetailMeltGradientSpec
import com.amplayer.navidrome.core.designsystem.theme.AnimatedArtworkEdgeSample
import com.amplayer.navidrome.core.designsystem.theme.AnimatedArtworkEdgeSampler
import com.amplayer.navidrome.core.designsystem.theme.NowPlayingMeltGradientSpec
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.playback.artwork.AnimatedArtworkCachePolicy
import com.amplayer.navidrome.core.playback.artwork.AnimatedArtworkDiagnosticsBridge
import com.amplayer.navidrome.core.playback.artwork.AnimatedArtworkEligibilityInput
import com.amplayer.navidrome.core.playback.artwork.AnimatedArtworkOwner
import com.amplayer.navidrome.core.playback.artwork.AnimatedArtworkPlaybackPhase
import com.amplayer.navidrome.core.playback.artwork.AnimatedArtworkVideoPool
import com.amplayer.navidrome.core.playback.artwork.AnimatedArtworkVideoPoolPolicy
import com.amplayer.navidrome.core.source.PluginAnimatedArtworkSpec
import com.amplayer.navidrome.data.AnimatedArtworkPreferencesRepository
import com.amplayer.navidrome.data.AnimatedArtworkPrefsSnapshot
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import ui.feice.mochi.anim.mochiReduceMotion

/** Draw-phase handoff progress provider (`0f` = pure static, `1f` = full animated) for AlbumHeroSection. */
val LocalAlbumHeroAnimatedHandoffProgress = staticCompositionLocalOf<(() -> Float)?> { null }

/** Draw-phase handoff progress provider (`0f` = pure static, `1f` = full animated) for NowPlayingControlsView. */
val LocalNowPlayingAnimatedHandoffProgress = staticCompositionLocalOf<(() -> Float)?> { null }

@EntryPoint
@InstallIn(SingletonComponent::class)
interface AnimatedArtworkEntryPoint {
    fun animatedArtworkRuntime(): AnimatedArtworkRuntime
    fun animatedArtworkPreferencesRepository(): AnimatedArtworkPreferencesRepository
}

/**
 * Process-wide singleton coordinator bridging [AnimatedArtworkVideoPool], [AnimatedArtworkResolver],
 * [AnimatedArtworkPreferencesRepository], and exclusive foreground ownership between Album Detail
 * and full-screen Now Playing.
 */
@Singleton
class AnimatedArtworkRuntime @Inject constructor(
    @ApplicationContext private val context: Context,
    val videoPool: AnimatedArtworkVideoPool,
    val resolver: AnimatedArtworkResolver,
    val preferencesRepository: AnimatedArtworkPreferencesRepository,
) {
    private val _nowPlayingExpanded = MutableStateFlow(false)
    val nowPlayingExpanded: StateFlow<Boolean> = _nowPlayingExpanded.asStateFlow()

    fun setNowPlayingExpanded(expanded: Boolean) {
        if (_nowPlayingExpanded.value == expanded) return
        _nowPlayingExpanded.value = expanded
        if (expanded) {
            // Immediately pause occluded AlbumDetail before NowPlaying takes over the sole decoder.
            videoPool.pauseOwner(
                owner = AnimatedArtworkOwner.ALBUM,
                reason = AnimatedArtworkVideoPoolPolicy.REASON_OCCLUDED_BY_NOW_PLAYING,
            )
        } else {
            // Deterministically release PLAYER immediately so AlbumDetail re-acquire never drops.
            videoPool.releaseOwner(
                owner = AnimatedArtworkOwner.PLAYER,
                reason = AnimatedArtworkVideoPoolPolicy.REASON_NO_VISIBLE_OWNER,
            )
        }
    }

    fun isWifiConnected(): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return true
        val activeNetwork = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(activeNetwork) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
    }

    fun isScreenInteractive(): Boolean {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return true
        return pm.isInteractive
    }
}

@Composable
internal fun rememberAnimatedArtworkRuntime(): AnimatedArtworkRuntime? {
    val context = LocalContext.current
    return remember(context) {
        try {
            EntryPointAccessors.fromApplication(
                context.applicationContext,
                AnimatedArtworkEntryPoint::class.java,
            ).animatedArtworkRuntime()
        } catch (_: Throwable) {
            null
        }
    }
}

@Immutable
internal data class AnimatedArtworkPageState(
    val transition: AnimatedArtworkTransitionState,
    val handoffProgressProvider: () -> Float = { 0f },
    val spec: PluginAnimatedArtworkSpec?,
    val edgeSample: AnimatedArtworkEdgeSample?,
    val albumMeltSpec: AlbumDetailMeltGradientSpec?,
    val nowPlayingMeltSpec: NowPlayingMeltGradientSpec?,
    val videoAspectRatio: Float?,
    val isDecoderFirstFrameLive: Boolean = false,
    val isDecoderActivelyDecoding: Boolean = false,
) {
    val handoffProgress: Float
        get() = handoffProgressProvider()

    val snapshot: AnimatedArtworkHandoffSnapshot
        get() = AnimatedArtworkTransitionMath.evaluateHandoff(handoffProgressProvider())
}

@Composable
internal fun rememberAnimatedArtworkPageState(
    runtime: AnimatedArtworkRuntime?,
    owner: AnimatedArtworkOwner,
    album: Album?,
    songs: List<Song>,
    staticBitmap: Bitmap?,
    pageTransitionSettled: Boolean,
    isVisible: Boolean,
    isAudioPlaying: Boolean,
    isSubViewBlocking: Boolean,
    preserveActivePlaybackDuringTransition: Boolean = false,
    isExiting: Boolean = false,
): AnimatedArtworkPageState {
    val reduceMotion = mochiReduceMotion()
    val lifecycleOwner = LocalLifecycleOwner.current
    var isAppForeground by remember(lifecycleOwner) {
        mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
    }
    DisposableEffect(lifecycleOwner, runtime) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> isAppForeground = true
                Lifecycle.Event.ON_STOP -> {
                    isAppForeground = false
                    runtime?.videoPool?.pauseOwner(
                        owner = owner,
                        reason = AnimatedArtworkVideoPoolPolicy.REASON_BACKGROUND_OR_SCREEN_OFF,
                    )
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            runtime?.videoPool?.releaseOwner(owner)
        }
    }

    val prefs by (runtime?.preferencesRepository?.preferences ?: remember { MutableStateFlow(AnimatedArtworkPrefsSnapshot()) })
        .collectAsStateWithLifecycle(initialValue = AnimatedArtworkPrefsSnapshot())
    val nowPlayingExpanded by (runtime?.nowPlayingExpanded ?: remember { MutableStateFlow(false) })
        .collectAsStateWithLifecycle()
    val decoderState by (runtime?.videoPool?.state ?: remember { MutableStateFlow(com.amplayer.navidrome.core.playback.artwork.AnimatedArtworkDecoderState()) })
        .collectAsStateWithLifecycle()

    val requestKey = album?.let { "${it.serverId.value}:${it.id}:${owner.wireKey}" }
    val localSongPathHint = remember(album?.serverId, songs) {
        if (album?.serverId?.isLocalFolderId == true) songs.firstOrNull()?.path else null
    }
    var transition by remember { mutableStateOf(AnimatedArtworkTransitionState()) }
    var resolvedSpec by remember(requestKey) { mutableStateOf<PluginAnimatedArtworkSpec?>(null) }
    var edgeSample by remember(requestKey) { mutableStateOf<AnimatedArtworkEdgeSample?>(null) }
    val handoffAnim = remember { Animatable(0f) }

    val preferredUrl = resolvedSpec?.preferredVideoUrl(preferTall = true)
    val isRemote = AnimatedArtworkCachePolicy.isRemoteUrl(preferredUrl)
    val isDiskCached = remember(runtime, preferredUrl) {
        preferredUrl != null && runtime?.videoPool?.diskCache?.isCached(preferredUrl) == true
    }
    val decision = AnimatedArtworkVideoPoolPolicy.evaluate(
        AnimatedArtworkEligibilityInput(
            featureEnabled = prefs.enabled,
            reduceMotionEnabled = reduceMotion,
            isAppForeground = isAppForeground,
            isScreenInteractive = runtime?.isScreenInteractive() ?: true,
            wifiOnlyEnabled = prefs.wifiOnly,
            isWifiConnected = runtime?.isWifiConnected() ?: true,
            albumDetailVisible = owner == AnimatedArtworkOwner.ALBUM && isVisible,
            albumDetailHasAsset = owner == AnimatedArtworkOwner.ALBUM && resolvedSpec?.hasPlayableVideo == true,
            albumDetailIsRemoteAsset = owner == AnimatedArtworkOwner.ALBUM && isRemote,
            albumDetailIsDiskCached = owner == AnimatedArtworkOwner.ALBUM && isDiskCached,
            nowPlayingExpanded = if (owner == AnimatedArtworkOwner.PLAYER) isVisible else nowPlayingExpanded,
            nowPlayingHasAsset = owner == AnimatedArtworkOwner.PLAYER && resolvedSpec?.hasPlayableVideo == true,
            nowPlayingIsRemoteAsset = owner == AnimatedArtworkOwner.PLAYER && isRemote,
            nowPlayingIsDiskCached = owner == AnimatedArtworkOwner.PLAYER && isDiskCached,
            nowPlayingAudioPlaying = isAudioPlaying,
            nowPlayingSubViewBlocking = isSubViewBlocking,
        ),
    )
    val isOwnerEligible = decision.activeOwner == owner && decision.shouldDecode

    // 1. Reset generation on album/owner change so stale late responses are strictly ignored.
    LaunchedEffect(requestKey, localSongPathHint, prefs.enabled, prefs.externalSourceEnabled, prefs.externalEndpointUrl) {
        if (transition.requestKey == requestKey &&
            resolvedSpec?.sourceKind == com.amplayer.navidrome.core.source.AnimatedArtworkSourceKind.LOCAL_SIDECAR &&
            prefs.enabled
        ) {
            return@LaunchedEffect
        }
        // On exit / transient null album while dynamic artwork is already visible, preserve the
        // rendered frame & handoff progress until disposal instead of snapping to static (white flash).
        if (requestKey == null &&
            prefs.enabled &&
            transition.handoffProgress > AnimatedArtworkTransitionMath.VISIBLE_THRESHOLD
        ) {
            return@LaunchedEffect
        }
        val next = AnimatedArtworkTransitionMath.beginRequest(
            previous = transition,
            requestKey = requestKey,
            isEligible = prefs.enabled && !reduceMotion && isVisible,
            pageTransitionSettled = pageTransitionSettled,
        )
        transition = next
        resolvedSpec = null
        handoffAnim.snapTo(0f)
        if (runtime == null || album == null || !prefs.enabled) {
            runtime?.videoPool?.releaseOwner(owner)
            return@LaunchedEffect
        }
        val spec = runtime.resolver.resolve(
            album = album,
            songs = songs,
            prefs = prefs,
            isWifiConnected = runtime.isWifiConnected(),
        )
        resolvedSpec = spec
        transition = AnimatedArtworkTransitionMath.onAssetResolved(
            state = transition,
            generation = next.requestGeneration,
            hasAsset = spec?.hasPlayableVideo == true,
        )
    }

    // 2. Sample seam-aware edge colors off main thread from the static cover bitmap.
    LaunchedEffect(requestKey, staticBitmap, transition.requestGeneration) {
        val gen = transition.requestGeneration
        if (staticBitmap == null || staticBitmap.isRecycled) return@LaunchedEffect
        val sample = withContext(Dispatchers.Default) {
            extractEdgeSampleFromBitmap(staticBitmap)
        }
        if (sample != null) {
            edgeSample = sample
            transition = AnimatedArtworkTransitionMath.onEdgeGradientReady(transition, gen, true)
        }
    }

    // 3. Synchronize page transition settle, eligibility, decoder first-frame, and error signals.
    LaunchedEffect(pageTransitionSettled, preserveActivePlaybackDuringTransition) {
        transition = AnimatedArtworkTransitionMath.onPageTransitionSettled(
            state = transition,
            settled = pageTransitionSettled,
            preserveActivePlayback = preserveActivePlaybackDuringTransition,
        )
    }
    val preserveVisualOnPause = when (owner) {
        AnimatedArtworkOwner.ALBUM ->
            prefs.enabled && !reduceMotion && resolvedSpec?.hasPlayableVideo == true
        AnimatedArtworkOwner.PLAYER ->
            prefs.enabled &&
                !reduceMotion &&
                resolvedSpec?.hasPlayableVideo == true &&
                isVisible &&
                decision.pauseReason != AnimatedArtworkVideoPoolPolicy.REASON_WIFI_ONLY_BLOCKED
        AnimatedArtworkOwner.NONE -> false
    }
    val effectiveOwnerEligible = isOwnerEligible && !isExiting
    LaunchedEffect(effectiveOwnerEligible, preserveVisualOnPause, resolvedSpec, preferredUrl, transition.requestGeneration) {
        transition = AnimatedArtworkTransitionMath.onEligibilityChanged(
            state = transition,
            isEligible = effectiveOwnerEligible,
            preserveVisualState = preserveVisualOnPause,
        )
        if (runtime == null) return@LaunchedEffect
        if (effectiveOwnerEligible && resolvedSpec != null && preferredUrl != null && requestKey != null) {
            val allowWrite = AnimatedArtworkCachePolicy.shouldWriteToDiskCache(resolvedSpec!!, preferredUrl)
            val cacheOnly = isRemote && prefs.wifiOnly && !runtime.isWifiConnected() && isDiskCached
            runtime.videoPool.acquireAndPlay(
                owner = owner,
                requestKey = requestKey,
                generation = transition.requestGeneration,
                mediaUrl = preferredUrl,
                headers = resolvedSpec!!.headers,
                allowDiskCacheWrite = allowWrite,
                cacheOnly = cacheOnly,
                mimeType = resolvedSpec!!.mimeType,
            )
        } else {
            val pauseReason = if (!isVisible && owner == AnimatedArtworkOwner.ALBUM && !nowPlayingExpanded) {
                AnimatedArtworkVideoPoolPolicy.REASON_OCCLUDED_BY_MODAL
            } else {
                decision.pauseReason ?: "ineligible"
            }
            runtime.videoPool.pauseOwner(owner, pauseReason)
        }
    }
    LaunchedEffect(decoderState, isOwnerEligible, transition.requestGeneration) {
        if (decoderState.owner != owner) return@LaunchedEffect
        if (decoderState.hasError) {
            transition = AnimatedArtworkTransitionMath.onError(transition, decoderState.requestGeneration)
        } else if (decoderState.firstFrameRendered && decoderState.hasAttachedSurface) {
            transition = AnimatedArtworkTransitionMath.onFirstFrameRendered(
                state = transition,
                generation = decoderState.requestGeneration,
                rendered = true,
            )
        }
    }

    // 4. Drive single linear progress t in [0, 1] (AnimatedArtworkTransitionMath owns easing) and publish live diagnostics.
    LaunchedEffect(transition.targetHandoffProgress) {
        val target = transition.targetHandoffProgress
        val duration = if (target > handoffAnim.value) {
            AnimatedArtworkTransitionMath.HANDOFF_FORWARD_DURATION_MS
        } else {
            AnimatedArtworkTransitionMath.HANDOFF_ROLLBACK_DURATION_MS
        }
        handoffAnim.animateTo(
            targetValue = target,
            animationSpec = tween(durationMillis = duration, easing = LinearEasing),
        )
        transition = AnimatedArtworkTransitionMath.onProgressUpdated(transition, handoffAnim.value)
    }
    LaunchedEffect(
        transition.phase,
        transition.hasAsset,
        isVisible,
        nowPlayingExpanded,
        isOwnerEligible,
        decision.activeOwner,
        decision.pauseReason,
        decoderState.owner,
        decoderState.isDecoding,
        decoderState.hasAttachedSurface,
        decoderState.firstFrameRendered,
        decoderState.hasError,
    ) {
        val bridgePhase = when (transition.phase) {
            AnimatedArtworkTransitionPhase.IDLE -> AnimatedArtworkPlaybackPhase.IDLE
            AnimatedArtworkTransitionPhase.LOADING -> AnimatedArtworkPlaybackPhase.LOADING
            AnimatedArtworkTransitionPhase.HANDOFF -> AnimatedArtworkPlaybackPhase.HANDOFF
            AnimatedArtworkTransitionPhase.PLAYING -> AnimatedArtworkPlaybackPhase.PLAYING
            AnimatedArtworkTransitionPhase.PAUSED_FALLBACK -> AnimatedArtworkPlaybackPhase.PAUSED_FALLBACK
            AnimatedArtworkTransitionPhase.ERROR -> AnimatedArtworkPlaybackPhase.ERROR
        }
        val ownsForegroundTelemetry = isVisible && (owner != AnimatedArtworkOwner.ALBUM || !nowPlayingExpanded)
        if (ownsForegroundTelemetry) {
            val reconciled = AnimatedArtworkVideoPoolPolicy.reconcilePublishedState(
                owner = owner,
                requestedPhase = bridgePhase,
                isOwnerEligible = isOwnerEligible,
                isDecoding = decoderState.owner == owner && decoderState.isDecoding,
                hasAttachedSurface = decoderState.owner == owner && decoderState.hasAttachedSurface,
                hasFirstFrame = decoderState.owner == owner && decoderState.firstFrameRendered,
                hasError = decoderState.owner == owner && decoderState.hasError,
                hasAsset = transition.hasAsset,
                pauseReason = decision.pauseReason,
            )
            AnimatedArtworkDiagnosticsBridge.updateState(
                owner = reconciled.owner,
                phase = reconciled.phase,
                activeDecoders = reconciled.activeDecoders,
                firstFrameRendered = reconciled.firstFrameRendered,
                pauseReason = reconciled.pauseReason,
            )
        }
    }

    val isDecoderFirstFrameLive = decoderState.owner == owner &&
        decoderState.requestKey == requestKey &&
        decoderState.requestGeneration == transition.requestGeneration &&
        decoderState.firstFrameRendered &&
        decoderState.hasAttachedSurface &&
        !decoderState.hasError
    val isDecoderActivelyDecoding = isDecoderFirstFrameLive && decoderState.isDecoding
    val handoffProgressProvider = remember(handoffAnim) { { handoffAnim.value } }
    val albumMelt = remember(edgeSample) { edgeSample?.let(AnimatedArtworkEdgeSampler::buildAlbumDetailMeltSpec) }
    val playerMelt = remember(edgeSample) { edgeSample?.let(AnimatedArtworkEdgeSampler::buildNowPlayingMeltSpec) }
    return AnimatedArtworkPageState(
        transition = transition,
        handoffProgressProvider = handoffProgressProvider,
        spec = resolvedSpec,
        edgeSample = edgeSample,
        albumMeltSpec = albumMelt,
        nowPlayingMeltSpec = playerMelt,
        videoAspectRatio = decoderState.videoAspectRatio ?: resolvedSpec?.normalizedAspectRatio,
        isDecoderFirstFrameLive = isDecoderFirstFrameLive,
        isDecoderActivelyDecoding = isDecoderActivelyDecoding,
    )
}

private fun extractEdgeSampleFromBitmap(bitmap: Bitmap): AnimatedArtworkEdgeSample? {
    val safeBitmap = if (bitmap.config == Bitmap.Config.HARDWARE) {
        bitmap.copy(Bitmap.Config.ARGB_8888, false)
    } else {
        bitmap
    } ?: return null
    return try {
        val w = safeBitmap.width.coerceAtLeast(1)
        val h = safeBitmap.height.coerceAtLeast(1)
        val pixels = IntArray(w * h)
        safeBitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        AnimatedArtworkEdgeSampler.sampleEdges(pixels, w, h)
    } catch (_: Throwable) {
        null
    } finally {
        if (safeBitmap !== bitmap) {
            safeBitmap.recycle()
        }
    }
}
