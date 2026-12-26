package com.amplayer.navidrome.ui.artwork

import android.content.Context
import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.PowerManager
import android.view.Surface
import android.view.TextureView
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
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
import com.amplayer.navidrome.core.designsystem.theme.MeltGradientStop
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
    val handoffProgress: Float,
    val spec: PluginAnimatedArtworkSpec?,
    val edgeSample: AnimatedArtworkEdgeSample?,
    val albumMeltSpec: AlbumDetailMeltGradientSpec?,
    val nowPlayingMeltSpec: NowPlayingMeltGradientSpec?,
    val videoAspectRatio: Float?,
) {
    val snapshot: AnimatedArtworkHandoffSnapshot
        get() = AnimatedArtworkTransitionMath.evaluateHandoff(handoffProgress)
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
    LaunchedEffect(requestKey, prefs.enabled, prefs.externalSourceEnabled, prefs.externalEndpointUrl) {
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
    LaunchedEffect(pageTransitionSettled) {
        transition = AnimatedArtworkTransitionMath.onPageTransitionSettled(transition, pageTransitionSettled)
    }
    LaunchedEffect(isOwnerEligible, resolvedSpec, preferredUrl, transition.requestGeneration) {
        transition = AnimatedArtworkTransitionMath.onEligibilityChanged(transition, isOwnerEligible)
        if (runtime == null) return@LaunchedEffect
        if (isOwnerEligible && resolvedSpec != null && preferredUrl != null && requestKey != null) {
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
            )
        } else {
            runtime.videoPool.pauseOwner(owner, decision.pauseReason ?: "ineligible")
        }
    }
    LaunchedEffect(decoderState, transition.requestGeneration) {
        if (decoderState.owner != owner) return@LaunchedEffect
        if (decoderState.hasError) {
            transition = AnimatedArtworkTransitionMath.onError(transition, decoderState.requestGeneration)
        } else if (decoderState.firstFrameRendered) {
            transition = AnimatedArtworkTransitionMath.onFirstFrameRendered(
                state = transition,
                generation = decoderState.requestGeneration,
                rendered = true,
            )
        }
    }

    // 4. Drive single continuous progress t in [0, 1] and publish live diagnostics/state.
    LaunchedEffect(transition.targetHandoffProgress) {
        val target = transition.targetHandoffProgress
        val duration = if (target > handoffAnim.value) {
            AnimatedArtworkTransitionMath.HANDOFF_FORWARD_DURATION_MS
        } else {
            AnimatedArtworkTransitionMath.HANDOFF_ROLLBACK_DURATION_MS
        }
        handoffAnim.animateTo(
            targetValue = target,
            animationSpec = tween(durationMillis = duration, easing = FastOutSlowInEasing),
        )
        transition = AnimatedArtworkTransitionMath.onProgressUpdated(transition, handoffAnim.value)
    }
    LaunchedEffect(transition.phase, decision.activeOwner, decision.activeDecoderCount, decoderState.firstFrameRendered) {
        val bridgePhase = when (transition.phase) {
            AnimatedArtworkTransitionPhase.IDLE -> AnimatedArtworkPlaybackPhase.IDLE
            AnimatedArtworkTransitionPhase.LOADING -> AnimatedArtworkPlaybackPhase.LOADING
            AnimatedArtworkTransitionPhase.HANDOFF -> AnimatedArtworkPlaybackPhase.HANDOFF
            AnimatedArtworkTransitionPhase.PLAYING -> AnimatedArtworkPlaybackPhase.PLAYING
            AnimatedArtworkTransitionPhase.PAUSED_FALLBACK -> AnimatedArtworkPlaybackPhase.PAUSED_FALLBACK
            AnimatedArtworkTransitionPhase.ERROR -> AnimatedArtworkPlaybackPhase.ERROR
        }
        if (isVisible) {
            AnimatedArtworkDiagnosticsBridge.updateState(
                owner = if (transition.hasAsset) owner else AnimatedArtworkOwner.NONE,
                phase = bridgePhase,
                activeDecoders = if (isOwnerEligible && decoderState.isDecoding) 1 else 0,
                firstFrameRendered = decoderState.owner == owner && decoderState.firstFrameRendered,
                pauseReason = decision.pauseReason,
            )
        }
    }

    val albumMelt = remember(edgeSample) { edgeSample?.let(AnimatedArtworkEdgeSampler::buildAlbumDetailMeltSpec) }
    val playerMelt = remember(edgeSample) { edgeSample?.let(AnimatedArtworkEdgeSampler::buildNowPlayingMeltSpec) }
    return AnimatedArtworkPageState(
        transition = transition,
        handoffProgress = handoffAnim.value,
        spec = resolvedSpec,
        edgeSample = edgeSample,
        albumMeltSpec = albumMelt,
        nowPlayingMeltSpec = playerMelt,
        videoAspectRatio = decoderState.videoAspectRatio ?: resolvedSpec?.normalizedAspectRatio,
    )
}

@Composable
internal fun AnimatedArtworkTextureLayer(
    runtime: AnimatedArtworkRuntime,
    owner: AnimatedArtworkOwner,
    alphaProvider: () -> Float,
    modifier: Modifier = Modifier,
) {
    val activeSurfaceRef = remember { arrayOfNulls<Surface>(1) }
    DisposableEffect(runtime, owner) {
        onDispose {
            val surface = activeSurfaceRef[0]
            activeSurfaceRef[0] = null
            runtime.videoPool.detachSurface(owner, surface)
            surface?.release()
        }
    }
    AndroidView(
        factory = { ctx ->
            TextureView(ctx).apply {
                isOpaque = false
                surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                    override fun onSurfaceTextureAvailable(st: SurfaceTexture, width: Int, height: Int) {
                        val nextSurface = Surface(st)
                        activeSurfaceRef[0]?.release()
                        activeSurfaceRef[0] = nextSurface
                        runtime.videoPool.attachSurface(owner, nextSurface)
                    }

                    override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, width: Int, height: Int) = Unit

                    override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                        val old = activeSurfaceRef[0]
                        activeSurfaceRef[0] = null
                        runtime.videoPool.detachSurface(owner, old)
                        old?.release()
                        return true
                    }

                    override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
                }
            }
        },
        modifier = modifier.graphicsLayer {
            alpha = alphaProvider().coerceIn(0f, 1f)
        },
    )
}

@Composable
internal fun AnimatedArtworkMeltGradientCanvas(
    centerStops: List<MeltGradientStop>,
    leftStops: List<MeltGradientStop>,
    rightStops: List<MeltGradientStop>,
    hasHorizontalHueSplit: Boolean,
    topScrimStops: List<MeltGradientStop> = emptyList(),
    alphaProvider: () -> Float,
    modifier: Modifier = Modifier,
) {
    val centerPairs = remember(centerStops) { centerStops.map { it.fraction to it.color }.toTypedArray() }
    val leftPairs = remember(leftStops) { leftStops.map { it.fraction to it.color }.toTypedArray() }
    val rightPairs = remember(rightStops) { rightStops.map { it.fraction to it.color }.toTypedArray() }
    val topPairs = remember(topScrimStops) { topScrimStops.map { it.fraction to it.color }.toTypedArray() }

    Canvas(
        modifier = modifier
            .fillMaxSize()
            .graphicsLayer { alpha = alphaProvider().coerceIn(0f, 1f) },
    ) {
        if (size.width <= 1f || size.height <= 1f) return@Canvas
        if (topPairs.isNotEmpty()) {
            drawRect(brush = Brush.verticalGradient(colorStops = topPairs, startY = 0f, endY = size.height))
        }
        drawRect(brush = Brush.verticalGradient(colorStops = centerPairs, startY = 0f, endY = size.height))
        if (hasHorizontalHueSplit && leftPairs.isNotEmpty() && rightPairs.isNotEmpty()) {
            val leftBottom = leftPairs.last().second
            val rightBottom = rightPairs.last().second
            drawRect(
                brush = Brush.horizontalGradient(
                    colorStops = arrayOf(
                        0f to leftBottom.copy(alpha = 0.28f),
                        0.5f to Color.Transparent,
                        1f to rightBottom.copy(alpha = 0.28f),
                    ),
                    startX = 0f,
                    endX = size.width,
                ),
                topLeft = Offset(0f, size.height * 0.42f),
            )
        }
    }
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
