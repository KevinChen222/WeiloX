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
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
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
import com.amplayer.navidrome.core.designsystem.theme.VideoEdgeMargins
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.playback.artwork.AnimatedArtworkCachePolicy
import com.amplayer.navidrome.core.playback.artwork.AnimatedArtworkDecoderState
import com.amplayer.navidrome.core.playback.artwork.AnimatedArtworkDiagnosticsBridge
import com.amplayer.navidrome.core.playback.artwork.AnimatedArtworkOwner
import com.amplayer.navidrome.core.playback.artwork.AnimatedArtworkPlaybackPhase
import com.amplayer.navidrome.core.playback.artwork.AnimatedArtworkVideoPool
import com.amplayer.navidrome.core.playback.artwork.AnimatedArtworkVideoPoolPolicy
import com.amplayer.navidrome.core.source.AnimatedArtworkSourceKind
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
import kotlin.math.abs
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
 * [AnimatedArtworkWarmCache], [AnimatedArtworkPreferencesRepository], and exclusive foreground
 * ownership between Album Detail and full-screen Now Playing.
 */
@Singleton
class AnimatedArtworkRuntime @Inject constructor(
    @ApplicationContext private val context: Context,
    val videoPool: AnimatedArtworkVideoPool,
    val resolver: AnimatedArtworkResolver,
    val warmCache: AnimatedArtworkWarmCache,
    val preferencesRepository: AnimatedArtworkPreferencesRepository,
) {
    val liveHandoff: AnimatedArtworkLiveHandoffSlot = AnimatedArtworkLiveHandoffSlot()

    private val _nowPlayingExpanded = MutableStateFlow(false)
    val nowPlayingExpanded: StateFlow<Boolean> = _nowPlayingExpanded.asStateFlow()
    private val expandedStateLock = Any()
    private var layerNowPlayingExpanded: Boolean = false
    private var overlayNowPlayingOccluding: Boolean = false

    fun setNowPlayingExpanded(expanded: Boolean) {
        applyNowPlayingExpanded(synchronized(expandedStateLock) { layerNowPlayingExpanded = expanded; layerNowPlayingExpanded || overlayNowPlayingOccluding })
    }

    internal fun setNowPlayingOverlayOccluding(occluding: Boolean) {
        applyNowPlayingExpanded(synchronized(expandedStateLock) { overlayNowPlayingOccluding = occluding; layerNowPlayingExpanded || overlayNowPlayingOccluding })
    }

    private fun applyNowPlayingExpanded(expanded: Boolean) {
        if (_nowPlayingExpanded.value == expanded) return
        _nowPlayingExpanded.value = expanded
        AnimatedArtworkDiagnosticsBridge.setNowPlayingExpanded(expanded)
        if (expanded) videoPool.pauseOwner(AnimatedArtworkOwner.ALBUM, AnimatedArtworkVideoPoolPolicy.REASON_OCCLUDED_BY_NOW_PLAYING)
        else videoPool.releaseOwner(AnimatedArtworkOwner.PLAYER, AnimatedArtworkVideoPoolPolicy.REASON_NO_VISIBLE_OWNER)
    }

    /** Synchronous Frame-0 warm-cache lookup for an album + optional songs. */
    fun lookupCachedSync(
        album: Album?, songs: List<Song> = emptyList(),
        prefs: AnimatedArtworkPrefsSnapshot = preferencesRepository.latestSnapshot,
        includePoster: Boolean = true, loadPosterFromRamOnly: Boolean = false,
    ): WarmCachedArtwork? = when {
        album == null || !prefs.enabled -> null
        loadPosterFromRamOnly -> warmCache.lookupCachedSync(album, songs, prefs, includePoster, loadPosterFromRamOnly = true)
        else -> resolver.peekCachedSync(album, songs, prefs, includePoster)
    }

    /** Zero-I/O metadata-only warm-cache presence check for an album (never decodes disk JPEGs). */
    fun hasCachedSync(
        album: Album?, songs: List<Song> = emptyList(),
        prefs: AnimatedArtworkPrefsSnapshot = preferencesRepository.latestSnapshot,
    ): Boolean = lookupCachedSync(album, songs, prefs, includePoster = false) != null

    /** Synchronous Frame-0 warm-cache lookup for a currently playing song (MiniPlayer / NowPlaying). */
    fun lookupCachedForSongSync(
        song: Song?, prefs: AnimatedArtworkPrefsSnapshot = preferencesRepository.latestSnapshot,
        includePoster: Boolean = true, loadPosterFromRamOnly: Boolean = false,
    ): WarmCachedArtwork? {
        if (song == null || !prefs.enabled) return null
        val album = Album(
            id = song.albumId?.takeIf { it.isNotBlank() } ?: song.id, serverId = song.serverId,
            title = song.albumTitle?.takeIf { it.isNotBlank() } ?: song.title, displayArtist = song.displayArtist,
            artistId = song.artistId, coverArtId = song.coverArtId, year = song.year, sourcePayloadJson = song.sourcePayloadJson,
        )
        return lookupCachedSync(album, listOf(song), prefs, includePoster, loadPosterFromRamOnly)
    }

    /** Zero-I/O metadata-only warm-cache presence check for a song (never decodes disk JPEGs). */
    fun hasCachedForSongSync(song: Song?, prefs: AnimatedArtworkPrefsSnapshot = preferencesRepository.latestSnapshot): Boolean =
        lookupCachedForSongSync(song, prefs, includePoster = false) != null

    /** Persists a captured live frame + detected border margins + 3:4 video edge sample off main thread. */
    suspend fun recordWarmArtwork(
        album: Album, songs: List<Song>, spec: PluginAnimatedArtworkSpec, capturedBitmap: Bitmap?,
        edgeSample: AnimatedArtworkEdgeSample? = null, explicitEdgeMargins: VideoEdgeMargins? = null,
        prefs: AnimatedArtworkPrefsSnapshot = preferencesRepository.latestSnapshot, isTrueFirstFrame: Boolean = false,
    ): WarmArtworkAnalysisResult = withContext(Dispatchers.Default) {
        val analyzed = if (capturedBitmap != null && (edgeSample == null || explicitEdgeMargins == null)) {
            analyzeVideoFrameBitmap(capturedBitmap, explicitEdgeMargins)
        } else WarmArtworkAnalysisResult(explicitEdgeMargins ?: VideoEdgeMargins(), edgeSample)
        val effectiveMargins = explicitEdgeMargins ?: analyzed.edgeMargins
        val effectiveSample = edgeSample ?: analyzed.videoEdgeSample
        val revKey = if (!album.serverId.isLocalFolderId) resolver.currentPluginRevisionKey(album.serverId) else null
        val persistedMargins = warmCache.recordWarmArtwork(
            album, songs, prefs, spec, capturedBitmap, effectiveSample, effectiveMargins, revKey, isTrueFirstFrame = isTrueFirstFrame,
        )
        WarmArtworkAnalysisResult(edgeMargins = persistedMargins, videoEdgeSample = effectiveSample)
    }

    /** Overload accepting Compose [ImageBitmap] directly from UI layers (analyzes off main thread). */
    suspend fun recordWarmArtwork(
        album: Album, songs: List<Song>, spec: PluginAnimatedArtworkSpec, capturedImageBitmap: ImageBitmap?,
        edgeSample: AnimatedArtworkEdgeSample? = null, explicitEdgeMargins: VideoEdgeMargins? = null,
        prefs: AnimatedArtworkPrefsSnapshot = preferencesRepository.latestSnapshot, isTrueFirstFrame: Boolean = false,
    ): WarmArtworkAnalysisResult = withContext(Dispatchers.Default) {
        recordWarmArtwork(album, songs, spec, capturedImageBitmap?.toAndroidBitmapOrNull(), edgeSample, explicitEdgeMargins, prefs, isTrueFirstFrame)
    }

    fun trimMemory() { warmCache.trimMemory() }

    fun isWifiConnected(): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return true
        val caps = cm.getNetworkCapabilities(cm.activeNetwork ?: return false) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
    }

    fun isScreenInteractive(): Boolean =
        (context.getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isInteractive ?: true
}

@Composable
internal fun rememberAnimatedArtworkRuntime(): AnimatedArtworkRuntime? {
    val context = LocalContext.current
    return remember(context) {
        try { EntryPointAccessors.fromApplication(context.applicationContext, AnimatedArtworkEntryPoint::class.java).animatedArtworkRuntime() }
        catch (_: Throwable) { null }
    }
}

@Immutable
internal data class AnimatedArtworkPageState(
    val transition: AnimatedArtworkTransitionState, val handoffProgressProvider: () -> Float = { 0f },
    val spec: PluginAnimatedArtworkSpec?, val edgeSample: AnimatedArtworkEdgeSample?,
    val albumMeltSpec: AlbumDetailMeltGradientSpec?, val nowPlayingMeltSpec: NowPlayingMeltGradientSpec?,
    val videoAspectRatio: Float?, val isDecoderFirstFrameLive: Boolean = false, val isDecoderActivelyDecoding: Boolean = false,
    val cachedPosterBitmap: ImageBitmap? = null, val edgeMargins: VideoEdgeMargins = VideoEdgeMargins(),
    val isCachedHit: Boolean = false, val isVisualDynamicActive: Boolean = false,
    val onVideoArtworkAnalyzed: (WarmArtworkAnalysisResult) -> Unit = {},
    val posterCapturedAtFrameZero: Boolean = false, val decoderCurrentPositionMs: Long = 0L,
    val gateDecision: AnimatedArtworkPlaybackGateDecision = AnimatedArtworkPlaybackGateDecision(
        false, null, AnimatedArtworkPlayStartMode.RESTART_FROM_ZERO, AnimatedArtworkDisplayFrameRole.FIRST_FRAME,
    ),
    val onWarmPosterRecorded: (ImageBitmap?, Boolean) -> Unit = { _, _ -> },
) {
    val firstFramePoster: ImageBitmap? get() = cachedPosterBitmap
    val playStartMode: AnimatedArtworkPlayStartMode get() = gateDecision.playStartMode
    val displayFrameRole: AnimatedArtworkDisplayFrameRole get() = gateDecision.displayFrameRole
    val handoffProgress: Float get() = handoffProgressProvider()
    val snapshot: AnimatedArtworkHandoffSnapshot get() = AnimatedArtworkTransitionMath.evaluateHandoff(handoffProgressProvider())
}

internal fun resolveStageVideoAspectRatio(
    spec: PluginAnimatedArtworkSpec?, decodedRatio: Float?, cachedRatio: Float?,
): Float? {
    decodedRatio?.let { return it }
    cachedRatio?.let { return it }
    spec?.normalizedAspectRatio?.let { return it }
    // Local sidecars use the square slot for arbitrary video shapes. Only remote square-only
    // results imply 1:1 while we wait for the decoder to report the actual display ratio.
    return if (spec != null && spec.tallVideoUrl.isNullOrBlank() && spec.isRemoteAsset()) 1f else null
}

@Composable
internal fun rememberAnimatedArtworkPageState(
    runtime: AnimatedArtworkRuntime?, owner: AnimatedArtworkOwner, album: Album?, songs: List<Song>,
    staticBitmap: Bitmap?, pageTransitionSettled: Boolean, isVisible: Boolean, isAudioPlaying: Boolean,
    isSubViewBlocking: Boolean, preserveActivePlaybackDuringTransition: Boolean = false, isExiting: Boolean = false,
    isDragging: Boolean = false, playStartMode: AnimatedArtworkPlayStartMode = AnimatedArtworkPlayStartMode.RESTART_FROM_ZERO,
    entryOrigin: AnimatedArtworkEntryOrigin? = null,
): AnimatedArtworkPageState {
    val reduceMotion = mochiReduceMotion()
    val lifecycleOwner = LocalLifecycleOwner.current
    var isAppForeground by remember(lifecycleOwner) { mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) }
    DisposableEffect(lifecycleOwner, runtime) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> isAppForeground = true
                Lifecycle.Event.ON_STOP -> {
                    isAppForeground = false
                    runtime?.videoPool?.pauseOwner(owner, AnimatedArtworkVideoPoolPolicy.REASON_BACKGROUND_OR_SCREEN_OFF)
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer); runtime?.videoPool?.releaseOwner(owner) }
    }

    val initialPrefs = runtime?.preferencesRepository?.latestSnapshot ?: AnimatedArtworkPrefsSnapshot()
    val prefs by (runtime?.preferencesRepository?.preferences ?: remember { MutableStateFlow(initialPrefs) }).collectAsStateWithLifecycle(initialValue = initialPrefs)
    val nowPlayingExpanded by (runtime?.nowPlayingExpanded ?: remember { MutableStateFlow(false) }).collectAsStateWithLifecycle()
    val decoderState by (runtime?.videoPool?.state ?: remember { MutableStateFlow(AnimatedArtworkDecoderState()) }).collectAsStateWithLifecycle()

    val requestKey = album?.let { "${it.serverId.value}:${it.id}:${owner.wireKey}" }
    val localSongPathHint = remember(album?.serverId, songs) { if (album?.serverId?.isLocalFolderId == true) songs.firstOrNull()?.path else null }
    val lastActiveKeyRef = remember { arrayOfNulls<String>(1) }
    val lastVisibleRef = remember { booleanArrayOf(false) }
    val effectiveKey = if (requestKey == null && prefs.enabled && lastVisibleRef[0]) lastActiveKeyRef[0] else requestKey
    if (requestKey != null) lastActiveKeyRef[0] = requestKey

    val initialWarmHit = remember(runtime, effectiveKey, localSongPathHint, prefs.enabled, prefs.externalSourceEnabled, prefs.externalEndpointUrl, reduceMotion) {
        if (!prefs.enabled || reduceMotion || requestKey == null || album == null) null
        else runtime?.lookupCachedSync(album, songs, prefs, includePoster = true, loadPosterFromRamOnly = true)
    }
    val startCached = initialWarmHit != null && prefs.enabled && !reduceMotion && effectiveKey != null
    val generationRef = remember { longArrayOf(0L) }
    var transition by remember(effectiveKey) {
        val nextGen = generationRef[0] + 1L; generationRef[0] = nextGen
        val base = AnimatedArtworkTransitionState(requestGeneration = nextGen - 1L)
        mutableStateOf(
            if (startCached && effectiveKey != null) AnimatedArtworkTransitionMath.beginCachedRequest(
                base, effectiveKey,
                pageTransitionSettled && !isDragging && !isExiting && isVisible && (owner != AnimatedArtworkOwner.PLAYER || (isAudioPlaying && !isSubViewBlocking)),
                pageTransitionSettled,
            ) else base,
        )
    }
    var resolvedSpec by remember(effectiveKey) { mutableStateOf(if (startCached) initialWarmHit?.spec else null) }
    var cachedVideoAspectRatio by remember(effectiveKey) { mutableStateOf(initialWarmHit?.videoAspectRatio) }
    var edgeSample by remember(effectiveKey) { mutableStateOf(if (startCached) initialWarmHit?.edgeSample else null) }
    var hasVideoEdgeSample by remember(effectiveKey) { mutableStateOf(startCached && initialWarmHit?.edgeSample != null) }
    var edgeMargins by remember(effectiveKey) { mutableStateOf(if (startCached) initialWarmHit?.edgeMargins ?: VideoEdgeMargins() else VideoEdgeMargins()) }
    var cachedPosterBitmap by remember(effectiveKey) { mutableStateOf(if (startCached) initialWarmHit?.posterBitmap else null) }
    var posterCapturedAtFrameZero by remember(effectiveKey) { mutableStateOf(startCached && initialWarmHit?.posterCapturedAtFrameZero == true) }
    var isCachedHit by remember(effectiveKey) { mutableStateOf(startCached) }
    var isResolving by remember(effectiveKey) { mutableStateOf(!startCached && prefs.enabled && !reduceMotion && requestKey != null && album != null) }
    val handoffAnim = remember(effectiveKey) { Animatable(if (startCached) 1f else 0f) }

    val preferredUrl = resolvedSpec?.preferredVideoUrl(preferTall = true)
    val isRemote = AnimatedArtworkCachePolicy.isRemoteUrl(preferredUrl)
    val isDiskCached = remember(runtime, preferredUrl) { preferredUrl != null && runtime?.videoPool?.diskCache?.isCached(preferredUrl) == true }
    val wifiOnlyBlocked = isRemote && prefs.wifiOnly && !(runtime?.isWifiConnected() ?: true) && !isDiskCached
    val effectiveOrigin = entryOrigin ?: if (playStartMode == AnimatedArtworkPlayStartMode.RESUME_IN_PLACE) AnimatedArtworkEntryOrigin.DRAG_CANCEL else AnimatedArtworkEntryOrigin.FRESH_ENTRY
    val gateDecision = AnimatedArtworkPlaybackGate.evaluatePlaybackGate(
        AnimatedArtworkPlaybackGateInput(
            owner, prefs.enabled, reduceMotion, isAppForeground, runtime?.isScreenInteractive() ?: true,
            isVisible, resolvedSpec?.hasPlayableVideo == true, owner == AnimatedArtworkOwner.ALBUM && nowPlayingExpanded,
            wifiOnlyBlocked, pageTransitionSettled, isDragging, isExiting, isSubViewBlocking,
            owner == AnimatedArtworkOwner.PLAYER, isAudioPlaying, effectiveOrigin,
        ),
    )
    val isCurrentDecoder = decoderState.owner == owner && decoderState.requestKey == requestKey &&
        decoderState.requestGeneration == transition.requestGeneration
    val hasCurrentDecoderError = isCurrentDecoder && decoderState.hasError
    val effectiveOwnerEligible = gateDecision.shouldDecodeNow
    val preserveVisualOnPause = shouldPreserveAnimatedVisualOnPause(
        owner, prefs.enabled, reduceMotion, isCachedHit || resolvedSpec?.hasPlayableVideo == true, hasCurrentDecoderError, gateDecision.pauseReason,
    )

    // 1. Resolve uncached requests asynchronously; warm hits stay on Frame 0 without static rollback.
    LaunchedEffect(requestKey, localSongPathHint, prefs.enabled, prefs.externalSourceEnabled, prefs.externalEndpointUrl) {
        if (requestKey == null && prefs.enabled && (transition.handoffProgress > AnimatedArtworkTransitionMath.VISIBLE_THRESHOLD || handoffAnim.value > AnimatedArtworkTransitionMath.VISIBLE_THRESHOLD)) {
            isResolving = false; return@LaunchedEffect
        }
        if (isCachedHit && resolvedSpec != null && transition.requestKey == requestKey && prefs.enabled && !reduceMotion) {
            isResolving = false
            if (cachedPosterBitmap == null && runtime != null && album != null) {
                val diskHit = withContext(Dispatchers.IO) { runtime.lookupCachedSync(album, songs, prefs) }
                if (diskHit?.posterBitmap != null) {
                    cachedPosterBitmap = diskHit.posterBitmap; posterCapturedAtFrameZero = diskHit.posterCapturedAtFrameZero
                } else if (resolvedSpec?.sourceKind == AnimatedArtworkSourceKind.LOCAL_SIDECAR && !effectiveOwnerEligible) {
                    resolvedSpec?.preferredVideoUrl(true)?.let { url ->
                        runtime.warmCache.extractLocalSidecarPoster(url)?.let { bmp ->
                            val analysis = runtime.recordWarmArtwork(album, songs, resolvedSpec!!, bmp, edgeSample = null, prefs = prefs, isTrueFirstFrame = true)
                            edgeMargins = analysis.edgeMargins; analysis.videoEdgeSample?.let { edgeSample = it; hasVideoEdgeSample = true }
                            cachedPosterBitmap = bmp.asImageBitmap(); posterCapturedAtFrameZero = true
                        }
                    }
                }
            }
            return@LaunchedEffect
        }
        val lateWarmHit = if (prefs.enabled && !reduceMotion && requestKey != null && album != null) withContext(Dispatchers.IO) { runtime?.lookupCachedSync(album, songs, prefs) } else null
        if (lateWarmHit != null && requestKey != null) {
            isResolving = false; val nextGen = generationRef[0] + 1L; generationRef[0] = nextGen; resolvedSpec = lateWarmHit.spec
            cachedVideoAspectRatio = lateWarmHit.videoAspectRatio
            if (lateWarmHit.edgeSample != null) { edgeSample = lateWarmHit.edgeSample; hasVideoEdgeSample = true }
            edgeMargins = lateWarmHit.edgeMargins; cachedPosterBitmap = lateWarmHit.posterBitmap
            posterCapturedAtFrameZero = lateWarmHit.posterCapturedAtFrameZero; isCachedHit = true
            transition = AnimatedArtworkTransitionMath.beginCachedRequest(AnimatedArtworkTransitionState(requestGeneration = nextGen - 1L), requestKey, effectiveOwnerEligible, pageTransitionSettled)
            handoffAnim.snapTo(1f); return@LaunchedEffect
        }
        if (transition.requestKey == requestKey && resolvedSpec?.sourceKind == AnimatedArtworkSourceKind.LOCAL_SIDECAR && prefs.enabled) { isResolving = false; return@LaunchedEffect }
        val next = AnimatedArtworkTransitionMath.beginRequest(transition.copy(requestGeneration = generationRef[0]), requestKey, prefs.enabled && !reduceMotion && isVisible, pageTransitionSettled)
        generationRef[0] = next.requestGeneration; transition = next; resolvedSpec = null; hasVideoEdgeSample = false
        cachedVideoAspectRatio = null
        edgeMargins = VideoEdgeMargins(); cachedPosterBitmap = null; posterCapturedAtFrameZero = false; isCachedHit = false; handoffAnim.snapTo(0f)
        if (runtime == null || album == null || !prefs.enabled) { isResolving = false; runtime?.videoPool?.releaseOwner(owner); return@LaunchedEffect }
        isResolving = true
        val spec = try { runtime.resolver.resolve(album, songs, prefs, runtime.isWifiConnected()) } finally { isResolving = false }
        resolvedSpec = spec; transition = AnimatedArtworkTransitionMath.onAssetResolved(transition, next.requestGeneration, spec?.hasPlayableVideo == true)
        if (spec?.hasPlayableVideo == true && owner == AnimatedArtworkOwner.PLAYER && !isAudioPlaying &&
            prefs.enabled && !reduceMotion && isVisible && !isSubViewBlocking && spec.sourceKind == AnimatedArtworkSourceKind.LOCAL_SIDECAR && requestKey != null
        ) {
            val extracted = spec.preferredVideoUrl(true)?.let { runtime.warmCache.extractLocalSidecarPoster(it) }
            if (extracted != null && transition.requestGeneration == next.requestGeneration) {
                val analysis = runtime.recordWarmArtwork(album, songs, spec, extracted, edgeSample = null, prefs = prefs, isTrueFirstFrame = true)
                edgeMargins = analysis.edgeMargins; analysis.videoEdgeSample?.let { edgeSample = it; hasVideoEdgeSample = true }
                cachedPosterBitmap = extracted.asImageBitmap(); posterCapturedAtFrameZero = true
                val nextGen = generationRef[0] + 1L; generationRef[0] = nextGen
                transition = AnimatedArtworkTransitionMath.beginCachedRequest(AnimatedArtworkTransitionState(requestGeneration = nextGen - 1L), requestKey, isEligible = false, pageTransitionSettled = pageTransitionSettled)
            }
        }
    }

    // 2. Sample seam-aware edge colors off main thread from the static cover bitmap when absent.
    LaunchedEffect(requestKey, staticBitmap, transition.requestGeneration) {
        val gen = transition.requestGeneration
        if (staticBitmap == null || staticBitmap.isRecycled) return@LaunchedEffect
        if ((isCachedHit || hasVideoEdgeSample) && edgeSample != null) { transition = AnimatedArtworkTransitionMath.onEdgeGradientReady(transition, gen, true); return@LaunchedEffect }
        withContext(Dispatchers.Default) { extractEdgeSampleFromBitmap(staticBitmap) }?.let { sample ->
            if (!hasVideoEdgeSample) edgeSample = sample; transition = AnimatedArtworkTransitionMath.onEdgeGradientReady(transition, gen, true)
        }
    }

    // 3. Synchronize page transition settle, strict zero-decoder scaling gate, and decoder events.
    LaunchedEffect(pageTransitionSettled, preserveActivePlaybackDuringTransition, isCachedHit, preserveVisualOnPause) {
        transition = AnimatedArtworkTransitionMath.onPageTransitionSettled(transition, pageTransitionSettled, preserveActivePlaybackDuringTransition || isCachedHit || preserveVisualOnPause)
    }
    val shouldRestorePausedVisual = shouldRestorePausedPlayerHeldVisual(
        owner, isVisible, effectiveOwnerEligible, preserveVisualOnPause, transition.hasAsset,
        isCachedHit, cachedPosterBitmap != null, transition.phase, handoffAnim.value, isAudioPlaying,
    )
    LaunchedEffect(
        effectiveOwnerEligible, gateDecision.pauseReason, preserveVisualOnPause, isVisible, nowPlayingExpanded,
        isAudioPlaying, shouldRestorePausedVisual, resolvedSpec, preferredUrl, transition.requestGeneration, isResolving,
    ) {
        if (shouldRestorePausedVisual) {
            if (cachedPosterBitmap == null && runtime != null && album != null) {
                withContext(Dispatchers.IO) { runtime.lookupCachedSync(album, songs, prefs) }?.let { hit ->
                    if (hit.edgeSample != null && edgeSample == null) edgeSample = hit.edgeSample
                    if (hit.edgeMargins.hasTrim && !edgeMargins.hasTrim) edgeMargins = hit.edgeMargins
                    cachedPosterBitmap = hit.posterBitmap; posterCapturedAtFrameZero = hit.posterCapturedAtFrameZero; isCachedHit = true
                }
            }
            transition = AnimatedArtworkTransitionMath.restoreHeldVisualState(transition, isEligible = false); handoffAnim.snapTo(1f)
        } else transition = AnimatedArtworkTransitionMath.onEligibilityChanged(transition, effectiveOwnerEligible, preserveVisualOnPause)
        if (runtime != null) {
            if (effectiveOwnerEligible && resolvedSpec != null && preferredUrl != null && requestKey != null) {
                runtime.videoPool.acquireAndPlay(
                    owner, requestKey, transition.requestGeneration, preferredUrl, resolvedSpec!!.headers,
                    AnimatedArtworkCachePolicy.shouldWriteToDiskCache(resolvedSpec!!, preferredUrl),
                    isRemote && prefs.wifiOnly && !runtime.isWifiConnected() && isDiskCached, resolvedSpec!!.mimeType,
                    restartFromBeginning = gateDecision.restartFromBeginning,
                )
            } else if (owner == AnimatedArtworkOwner.ALBUM && nowPlayingExpanded) {
                if (runtime.videoPool.state.value.owner == AnimatedArtworkOwner.ALBUM) runtime.videoPool.pauseOwner(AnimatedArtworkOwner.ALBUM, AnimatedArtworkVideoPoolPolicy.REASON_OCCLUDED_BY_NOW_PLAYING)
            } else if (!(isResolving && !transition.hasAsset && gateDecision.pauseReason == AnimatedArtworkVideoPoolPolicy.REASON_NO_ASSET)) {
                val pauseReason = if (!isVisible && owner == AnimatedArtworkOwner.ALBUM) AnimatedArtworkVideoPoolPolicy.REASON_OCCLUDED_BY_MODAL else gateDecision.pauseReason ?: "ineligible"
                runtime.videoPool.pauseOwner(owner, pauseReason)
            }
        }
        if (shouldRestorePausedVisual) {
            val pausedReason = gateDecision.pauseReason ?: if (!isAudioPlaying) AnimatedArtworkVideoPoolPolicy.REASON_AUDIO_PAUSED else "ineligible"
            AnimatedArtworkDiagnosticsBridge.updateState(AnimatedArtworkOwner.PLAYER, AnimatedArtworkPlaybackPhase.PAUSED_FALLBACK, 0, false, pausedReason, cacheHit = isCachedHit, visualDynamicActive = true)
        }
    }
    LaunchedEffect(decoderState, effectiveOwnerEligible, transition.requestGeneration) {
        if (decoderState.owner != owner) return@LaunchedEffect
        if (isCurrentDecoder) decoderState.videoAspectRatio?.let { cachedVideoAspectRatio = it }
        if (decoderState.hasError) transition = AnimatedArtworkTransitionMath.onError(transition, decoderState.requestGeneration)
        else if (decoderState.firstFrameRendered && decoderState.hasAttachedSurface) transition = AnimatedArtworkTransitionMath.onFirstFrameRendered(transition, decoderState.requestGeneration, true)
    }

    // 4. Drive linear progress t in [0, 1] and publish reconciled live + visual diagnostics.
    LaunchedEffect(effectiveKey, transition.targetHandoffProgress) {
        val target = transition.targetHandoffProgress
        if (abs(handoffAnim.value - target) <= 0.0005f) { transition = AnimatedArtworkTransitionMath.onProgressUpdated(transition, handoffAnim.value); return@LaunchedEffect }
        val duration = if (target > handoffAnim.value) AnimatedArtworkTransitionMath.HANDOFF_FORWARD_DURATION_MS else AnimatedArtworkTransitionMath.HANDOFF_ROLLBACK_DURATION_MS
        handoffAnim.animateTo(target, tween(durationMillis = duration, easing = LinearEasing))
        transition = AnimatedArtworkTransitionMath.onProgressUpdated(transition, handoffAnim.value)
    }

    val isVisualDynamicActive = transition.hasAsset && prefs.enabled && !reduceMotion && !hasCurrentDecoderError &&
        transition.phase != AnimatedArtworkTransitionPhase.ERROR && (transition.phase == AnimatedArtworkTransitionPhase.HANDOFF || transition.phase == AnimatedArtworkTransitionPhase.PLAYING)
    lastVisibleRef[0] = isVisualDynamicActive || handoffAnim.value > AnimatedArtworkTransitionMath.VISIBLE_THRESHOLD

    LaunchedEffect(
        transition.phase, transition.hasAsset, isVisible, nowPlayingExpanded, effectiveOwnerEligible, isCachedHit, isResolving,
        isVisualDynamicActive, hasCurrentDecoderError, gateDecision.pauseReason, decoderState.owner,
        decoderState.isDecoding, decoderState.hasAttachedSurface, decoderState.firstFrameRendered, decoderState.hasError,
    ) {
        if (!isVisible || (owner == AnimatedArtworkOwner.ALBUM && nowPlayingExpanded)) return@LaunchedEffect
        if (isResolving && !transition.hasAsset && gateDecision.pauseReason == AnimatedArtworkVideoPoolPolicy.REASON_NO_ASSET) return@LaunchedEffect
        val effectiveReason = resolveSurfaceHostPublishedPauseReason(owner, transition.hasAsset, isResolving, gateDecision.pauseReason, AnimatedArtworkDiagnosticsBridge.snapshot().lastPauseReason, nowPlayingExpanded)
        val reconciled = AnimatedArtworkVideoPoolPolicy.reconcilePublishedState(
            owner, transition.phase.toPlaybackPhase(), effectiveOwnerEligible, decoderState.owner == owner && decoderState.isDecoding,
            decoderState.owner == owner && decoderState.hasAttachedSurface, decoderState.owner == owner && decoderState.firstFrameRendered,
            hasCurrentDecoderError || transition.phase == AnimatedArtworkTransitionPhase.ERROR, transition.hasAsset, effectiveReason,
        )
        AnimatedArtworkDiagnosticsBridge.updateState(reconciled.owner, reconciled.phase, reconciled.activeDecoders, reconciled.firstFrameRendered, reconciled.pauseReason, cacheHit = isCachedHit, visualDynamicActive = isVisualDynamicActive)
    }

    val isDecoderFirstFrameLive = isCurrentDecoder && decoderState.firstFrameRendered && decoderState.hasAttachedSurface && !decoderState.hasError
    val handoffProgressProvider = remember(handoffAnim) { { handoffAnim.value } }
    val onVideoAnalyzed: (WarmArtworkAnalysisResult) -> Unit = remember(effectiveKey) {
        { res: WarmArtworkAnalysisResult ->
            if (res.edgeMargins != edgeMargins) edgeMargins = res.edgeMargins
            res.videoEdgeSample?.let { edgeSample = it; hasVideoEdgeSample = true }
        }
    }
    val onWarmPosterRecorded: (ImageBitmap?, Boolean) -> Unit = remember(effectiveKey) {
        { poster: ImageBitmap?, isTrueFirstFrame: Boolean ->
            if (poster != null && (isTrueFirstFrame || cachedPosterBitmap == null)) cachedPosterBitmap = poster
            if (isTrueFirstFrame) posterCapturedAtFrameZero = true
        }
    }
    return AnimatedArtworkPageState(
        transition = transition, handoffProgressProvider = handoffProgressProvider, spec = resolvedSpec, edgeSample = edgeSample,
        albumMeltSpec = remember(edgeSample) { edgeSample?.let(AnimatedArtworkEdgeSampler::buildAlbumDetailMeltSpec) },
        nowPlayingMeltSpec = remember(edgeSample) { edgeSample?.let(AnimatedArtworkEdgeSampler::buildNowPlayingMeltSpec) },
        videoAspectRatio = resolveStageVideoAspectRatio(
            resolvedSpec, decoderState.videoAspectRatio.takeIf { isCurrentDecoder }, cachedVideoAspectRatio,
        ),
        isDecoderFirstFrameLive = isDecoderFirstFrameLive, isDecoderActivelyDecoding = isDecoderFirstFrameLive && decoderState.isDecoding,
        cachedPosterBitmap = cachedPosterBitmap, edgeMargins = edgeMargins, isCachedHit = isCachedHit,
        isVisualDynamicActive = isVisualDynamicActive, onVideoArtworkAnalyzed = onVideoAnalyzed,
        posterCapturedAtFrameZero = posterCapturedAtFrameZero,
        decoderCurrentPositionMs = if (decoderState.owner == owner) decoderState.currentPositionMs else 0L,
        gateDecision = gateDecision, onWarmPosterRecorded = onWarmPosterRecorded,
    )
}

private fun ImageBitmap.toAndroidBitmapOrNull(): Bitmap? = try { asAndroidBitmap() } catch (_: Throwable) { null }
