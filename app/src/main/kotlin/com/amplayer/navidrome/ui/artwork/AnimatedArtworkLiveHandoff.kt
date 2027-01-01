package com.amplayer.navidrome.ui.artwork

import android.graphics.Bitmap
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import com.amplayer.navidrome.core.designsystem.theme.AnimatedArtworkEdgeSample
import com.amplayer.navidrome.core.designsystem.theme.AnimatedArtworkEdgeSampler
import com.amplayer.navidrome.core.designsystem.theme.AnimatedArtworkTopBorderDetector
import com.amplayer.navidrome.core.designsystem.theme.VideoEdgeMargins
import com.amplayer.navidrome.core.miniplayer.MiniPlayerDynamicArtworkSnapshot
import com.amplayer.navidrome.core.miniplayer.MiniPlayerDynamicMorphIntent
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.playback.artwork.AnimatedArtworkDecoderState
import com.amplayer.navidrome.core.playback.artwork.AnimatedArtworkOwner
import com.amplayer.navidrome.core.playback.artwork.AnimatedArtworkVideoPoolPolicy
import com.amplayer.navidrome.core.source.PluginAnimatedArtworkSpec
import com.amplayer.navidrome.data.AnimatedArtworkPrefsSnapshot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Off-main analysis outcome for a captured animated video frame: detected baked top/bottom bar
 * margins plus the real trimmed video-frame edge sample (replacing 1:1 static cover estimates).
 */
@Immutable
data class WarmArtworkAnalysisResult(
    val edgeMargins: VideoEdgeMargins = VideoEdgeMargins(),
    val videoEdgeSample: AnimatedArtworkEdgeSample? = null,
)

/** Registered live-surface handoff entry owned by the currently visible Album Detail layer. */
internal data class LiveAnimatedArtworkHandoffEntry(
    val token: Any,
    val albumKey: String,
    val mediaUrl: String?,
    val frameProvider: () -> ImageBitmap?,
    val edgeSample: AnimatedArtworkEdgeSample?,
    val edgeMargins: VideoEdgeMargins = VideoEdgeMargins(),
    val videoAspectRatio: Float? = null,
)

/** Snapshot returned to MiniPlayer / NowPlaying when peeking a live Album Detail handoff slot. */
internal data class LiveAnimatedArtworkHandoffPayload(
    val albumKey: String,
    val mediaUrl: String?,
    val frameBitmap: ImageBitmap?,
    val edgeSample: AnimatedArtworkEdgeSample?,
    val edgeMargins: VideoEdgeMargins = VideoEdgeMargins(),
    val videoAspectRatio: Float? = null,
)

/**
 * Lightweight thread-safe single-slot in-memory handoff bridge held by [AnimatedArtworkRuntime].
 *
 * When `AlbumDetailAnimatedArtworkLayer` is visible, it registers its active album key, media URL,
 * live `TextureView` frame provider, edge sample, margins, and aspect ratio, and auto-unregisters
 * by identity [token] in `onDispose` so switching albums never leaks or wipes a newer screen.
 */
class AnimatedArtworkLiveHandoffSlot internal constructor(
    private val clockMs: () -> Long = System::currentTimeMillis,
) {
    constructor() : this(System::currentTimeMillis)

    private val lock = Any()
    private var activeEntry: LiveAnimatedArtworkHandoffEntry? = null
    private var cachedFrameAlbumKey: String? = null
    private var cachedFrameBitmap: ImageBitmap? = null
    private var cachedFrameAtMs: Long = 0L

    fun register(
        token: Any, albumKey: String, mediaUrl: String?, frameProvider: () -> ImageBitmap?,
        edgeSample: AnimatedArtworkEdgeSample?, edgeMargins: VideoEdgeMargins = VideoEdgeMargins(),
        videoAspectRatio: Float? = null,
    ) {
        if (albumKey.isBlank()) return
        synchronized(lock) {
            if (cachedFrameAlbumKey != albumKey) clearFrameCacheLocked()
            activeEntry = LiveAnimatedArtworkHandoffEntry(
                token, albumKey, mediaUrl?.takeIf { it.isNotBlank() }, frameProvider, edgeSample, edgeMargins, videoAspectRatio,
            )
        }
    }

    fun unregister(token: Any) {
        synchronized(lock) {
            if (activeEntry?.token === token) { activeEntry = null; clearFrameCacheLocked() }
        }
    }

    fun clear() {
        synchronized(lock) { activeEntry = null; clearFrameCacheLocked() }
    }

    internal fun cacheCapturedFrame(albumKey: String, frame: ImageBitmap) {
        if (albumKey.isBlank()) return
        val now = clockMs()
        synchronized(lock) { cachedFrameAlbumKey = albumKey; cachedFrameBitmap = frame; cachedFrameAtMs = now }
    }

    internal fun matchesAlbumOrMedia(albumKey: String?, mediaUrl: String? = null): Boolean {
        val entry = synchronized(lock) { activeEntry } ?: return false
        return entryMatches(entry, albumKey, mediaUrl)
    }

    internal fun peekFor(
        albumKey: String?, mediaUrl: String? = null, captureFrame: Boolean = true,
    ): LiveAnimatedArtworkHandoffPayload? {
        val now = clockMs()
        val (entry, freshCached) = synchronized(lock) {
            val current = activeEntry ?: return null
            if (!entryMatches(current, albumKey, mediaUrl)) return null
            val hit = cachedFrameBitmap?.takeIf {
                cachedFrameAlbumKey == current.albumKey && (now - cachedFrameAtMs) in 0L..FRAME_CACHE_TTL_MS
            }
            current to hit
        }
        val frame = freshCached ?: if (captureFrame) {
            val captured = try { entry.frameProvider() } catch (_: Throwable) { null }
            if (captured != null) {
                val capturedAt = clockMs()
                synchronized(lock) {
                    if (activeEntry?.albumKey == entry.albumKey) {
                        cachedFrameAlbumKey = entry.albumKey; cachedFrameBitmap = captured; cachedFrameAtMs = capturedAt
                    }
                }
            }
            captured
        } else null
        return LiveAnimatedArtworkHandoffPayload(
            entry.albumKey, entry.mediaUrl, frame, entry.edgeSample, entry.edgeMargins, entry.videoAspectRatio,
        )
    }

    private fun clearFrameCacheLocked() { cachedFrameAlbumKey = null; cachedFrameBitmap = null; cachedFrameAtMs = 0L }

    private fun entryMatches(entry: LiveAnimatedArtworkHandoffEntry, albumKey: String?, mediaUrl: String?): Boolean =
        if (!albumKey.isNullOrBlank()) entry.albumKey == albumKey
        else !mediaUrl.isNullOrBlank() && entry.mediaUrl != null && entry.mediaUrl == mediaUrl

    companion object {
        const val FRAME_CACHE_TTL_MS: Long = 350L
    }
}

/**
 * Decoupled single-slot handoff bridge for Now Playing -> MiniPlayer collapse morphs and
 * Player -> AlbumDetail RAM-only frozen frame handoff (`publishedFrozenFrame`).
 * Never collides with Album Detail's [AnimatedArtworkLiveHandoffSlot] or `WarmCache.firstFramePoster`.
 */
class NowPlayingAnimatedArtworkHandoffSlot internal constructor(
    private val isBitmapValid: (ImageBitmap) -> Boolean = ::isValidHandoffImageBitmap,
) {
    constructor() : this(::isValidHandoffImageBitmap)

    private val lock = Any()
    private var activeEntry: PlayerAnimatedArtworkHandoffEntry? = null
    private var publishedFrozenFrameState by mutableStateOf<PublishedPlayerFrozenFrame?>(null)
    private var publishedGeneration: Long = 0L

    /** Observable RAM-only frozen frame published on freeze/collapse for same-album Album Detail adoption. */
    internal val publishedFrozenFrame: PublishedPlayerFrozenFrame? get() = publishedFrozenFrameState

    fun register(
        token: Any, albumKey: String, frameBitmap: ImageBitmap? = null,
        edgeSample: AnimatedArtworkEdgeSample? = null, edgeMargins: VideoEdgeMargins = VideoEdgeMargins(),
        videoAspectRatio: Float? = null, mediaUrl: String? = null, frameProvider: (() -> ImageBitmap?)? = null,
        hasFreshPausedFrame: Boolean = false, onCapturedFrame: ((ImageBitmap) -> Unit)? = null,
    ) {
        if (albumKey.isBlank()) return
        val normalizedUrl = mediaUrl?.takeIf { it.isNotBlank() }
        synchronized(lock) {
            if (shouldClearPublishedFrozenFrameOnRegister(publishedFrozenFrameState, albumKey, normalizedUrl, isBitmapValid)) {
                publishedFrozenFrameState = null
            }
            activeEntry = PlayerAnimatedArtworkHandoffEntry(
                token, albumKey, normalizedUrl, frameBitmap, frameProvider, edgeSample, edgeMargins,
                AnimatedArtworkWarmCache.sanitizeVideoAspectRatio(videoAspectRatio), hasFreshPausedFrame, onCapturedFrame,
            )
        }
    }

    internal fun publishFrozenFrame(
        albumKey: String?, mediaUrl: String?, frameBitmap: ImageBitmap?, reason: String = "freeze_transition",
    ): PublishedPlayerFrozenFrame? {
        val key = albumKey?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val url = mediaUrl?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (frameBitmap == null || !isBitmapValid(frameBitmap)) return null
        val published = synchronized(lock) {
            val current = publishedFrozenFrameState
            if (current != null && current.albumKey == key && current.mediaUrl == url && current.frameBitmap === frameBitmap) return current
            PublishedPlayerFrozenFrame(key, url, frameBitmap, ++publishedGeneration).also { publishedFrozenFrameState = it }
        }
        recordPlayerFreezeHandoffEvent(reason)
        return published
    }

    internal fun clearPublishedFrozenFrame() {
        if (publishedFrozenFrameState == null) return
        synchronized(lock) { publishedFrozenFrameState = null }
    }

    fun unregister(token: Any) {
        synchronized(lock) {
            if (activeEntry?.token === token) {
                activeEntry = null
                if (publishedFrozenFrameState?.let { !isBitmapValid(it.frameBitmap) } == true) publishedFrozenFrameState = null
            }
        }
    }

    fun clear() { synchronized(lock) { activeEntry = null; publishedFrozenFrameState = null } }

    internal fun matchesAlbumOrMedia(albumKey: String?, mediaUrl: String? = null): Boolean =
        synchronized(lock) { activeEntry }?.let { entryMatches(it, albumKey, mediaUrl) } == true

    internal fun captureForCollapseHandoff(albumKey: String?, mediaUrl: String? = null): LiveAnimatedArtworkHandoffPayload? {
        val entry = synchronized(lock) { activeEntry } ?: return null
        if (!entryMatches(entry, albumKey, mediaUrl)) return null
        val resolvedUrl = entry.mediaUrl ?: mediaUrl?.takeIf { it.isNotBlank() }
        val freshExisting = entry.frameBitmap?.takeIf { entry.hasFreshPausedFrame && isBitmapValid(it) }
        val captured = freshExisting ?: try { entry.frameProvider?.invoke() } catch (_: Throwable) { null }?.also { bmp ->
            if (isBitmapValid(bmp)) {
                synchronized(lock) { if (activeEntry === entry) activeEntry = entry.copy(frameBitmap = bmp, hasFreshPausedFrame = true) }
                entry.onCapturedFrame?.invoke(bmp)
            }
        }
        if (captured != null && resolvedUrl != null) publishFrozenFrame(entry.albumKey, resolvedUrl, captured, "collapse_handoff")
        return LiveAnimatedArtworkHandoffPayload(
            entry.albumKey, entry.mediaUrl, captured ?: entry.frameBitmap, entry.edgeSample, entry.edgeMargins, entry.videoAspectRatio,
        )
    }

    internal fun peekFor(albumKey: String?, mediaUrl: String? = null, captureFrame: Boolean = true): LiveAnimatedArtworkHandoffPayload? {
        if (captureFrame) return captureForCollapseHandoff(albumKey, mediaUrl)
        val entry = synchronized(lock) { activeEntry } ?: return null
        if (!entryMatches(entry, albumKey, mediaUrl)) return null
        return LiveAnimatedArtworkHandoffPayload(
            entry.albumKey, entry.mediaUrl, entry.frameBitmap, entry.edgeSample, entry.edgeMargins, entry.videoAspectRatio,
        )
    }

    private fun entryMatches(entry: PlayerAnimatedArtworkHandoffEntry, albumKey: String?, mediaUrl: String?): Boolean =
        if (!albumKey.isNullOrBlank()) entry.albumKey == albumKey
        else !mediaUrl.isNullOrBlank() && entry.mediaUrl != null && entry.mediaUrl == mediaUrl
}

internal fun buildAnimatedArtworkAlbumKey(serverId: ServerId, albumId: String): String =
    "${serverId.value}:$albumId"

internal fun buildAnimatedArtworkAlbumKey(album: Album): String =
    buildAnimatedArtworkAlbumKey(album.serverId, album.id)

internal fun buildAnimatedArtworkAlbumKey(song: Song): String =
    buildAnimatedArtworkAlbumKey(song.serverId, song.albumId?.takeIf { it.isNotBlank() } ?: song.id)

/** Extracts sanitized live decoder aspect ratio when [decoderState] is decoding [albumKey]. */
internal fun resolveDecoderVideoAspectRatioForAlbum(
    decoderState: AnimatedArtworkDecoderState?,
    albumKey: String,
): Float? {
    if (decoderState == null || decoderState.hasError || albumKey.isBlank()) return null
    val key = decoderState.requestKey ?: return null
    val matchesAlbum = key == "$albumKey:${AnimatedArtworkOwner.PLAYER.wireKey}" ||
        key == "$albumKey:${AnimatedArtworkOwner.ALBUM.wireKey}"
    return if (matchesAlbum) AnimatedArtworkWarmCache.sanitizeVideoAspectRatio(decoderState.videoAspectRatio) else null
}

/**
 * Pure snapshot combiner routing poster priority strictly by [intent]:
 * - [MiniPlayerDynamicMorphIntent.EXPAND_FROM_MINI]: prefers `warmHit.posterBitmap` (frame 0) so
 *   fresh expands never steal mid-playback Album Detail frames, falling back to `liveHit`/`playerHit`
 *   only when no cached frame-0 poster exists yet.
 * - [MiniPlayerDynamicMorphIntent.COLLAPSE_OR_DRAG_FROM_EXPANDED]: prioritizes Now Playing
 *   `playerHit` (`pausedCurrentFrame`) -> Album Detail `liveHit` -> `warmHit`.
 */
internal fun buildDynamicArtworkSnapshotFromSources(
    liveHit: LiveAnimatedArtworkHandoffPayload?,
    warmHit: WarmCachedArtwork?,
    fallbackEdgeSample: AnimatedArtworkEdgeSample? = null,
    viewportAspectRatio: Float = 0.45f,
    expectedAlbumKey: String? = null,
    playerHit: LiveAnimatedArtworkHandoffPayload? = null,
    decoderVideoAspectRatio: Float? = null,
    intent: MiniPlayerDynamicMorphIntent = MiniPlayerDynamicMorphIntent.COLLAPSE_OR_DRAG_FROM_EXPANDED,
): MiniPlayerDynamicArtworkSnapshot? {
    val verifiedPlayerHit = playerHit?.takeIf { expectedAlbumKey.isNullOrBlank() || it.albumKey == expectedAlbumKey }
    val verifiedLiveHit = liveHit?.takeIf { expectedAlbumKey.isNullOrBlank() || it.albumKey == expectedAlbumKey }
    if (verifiedPlayerHit == null && verifiedLiveHit == null && warmHit == null) return null
    val isExpandFromMini = intent == MiniPlayerDynamicMorphIntent.EXPAND_FROM_MINI
    val posterBitmap = if (isExpandFromMini) {
        warmHit?.posterBitmap ?: verifiedLiveHit?.frameBitmap ?: verifiedPlayerHit?.frameBitmap
    } else {
        verifiedPlayerHit?.frameBitmap ?: verifiedLiveHit?.frameBitmap ?: warmHit?.posterBitmap
    }
    val firstMargins = if (isExpandFromMini) warmHit?.edgeMargins else verifiedPlayerHit?.edgeMargins
    val secondMargins = verifiedLiveHit?.edgeMargins
    val thirdMargins = if (isExpandFromMini) verifiedPlayerHit?.edgeMargins else warmHit?.edgeMargins
    val edgeMargins = firstMargins?.takeIf { it.hasTrim }
        ?: secondMargins?.takeIf { it.hasTrim }
        ?: thirdMargins?.takeIf { it.hasTrim }
        ?: firstMargins ?: secondMargins ?: thirdMargins ?: VideoEdgeMargins()
    val primaryRatio = AnimatedArtworkWarmCache.sanitizeVideoAspectRatio(if (isExpandFromMini) warmHit?.videoAspectRatio else verifiedPlayerHit?.videoAspectRatio)
    val secondaryRatio = AnimatedArtworkWarmCache.sanitizeVideoAspectRatio(if (isExpandFromMini) verifiedPlayerHit?.videoAspectRatio else warmHit?.videoAspectRatio)
    val videoAspectRatio = primaryRatio
        ?: AnimatedArtworkWarmCache.sanitizeVideoAspectRatio(decoderVideoAspectRatio)
        ?: AnimatedArtworkWarmCache.sanitizeVideoAspectRatio(verifiedLiveHit?.videoAspectRatio)
        ?: secondaryRatio
        ?: warmHit?.spec?.normalizedAspectRatio
        ?: posterBitmap?.takeIf { it.height > 0 }?.let { it.width.toFloat() / it.height.toFloat() }
    val resolvedEdgeSample = if (isExpandFromMini) {
        warmHit?.edgeSample ?: verifiedLiveHit?.edgeSample ?: verifiedPlayerHit?.edgeSample ?: fallbackEdgeSample
    } else {
        verifiedPlayerHit?.edgeSample ?: verifiedLiveHit?.edgeSample ?: warmHit?.edgeSample ?: fallbackEdgeSample
    }
    val stageFraction = AnimatedArtworkEdgeSampler.computeVideoStageHeightFraction(
        videoAspectRatio = videoAspectRatio, viewportAspectRatio = viewportAspectRatio, isNowPlaying = true,
    )
    val meltSpec = resolvedEdgeSample?.let { AnimatedArtworkEdgeSampler.buildNowPlayingMeltSpec(it, stageFraction = stageFraction) }
    return MiniPlayerDynamicArtworkSnapshot(
        posterBitmap = posterBitmap, meltSpec = meltSpec, edgeMargins = edgeMargins,
        videoAspectRatio = videoAspectRatio, isActive = true,
    )
}

/** Zero-I/O check returning whether [song] has an active player/album handoff or warm-cache hit. */
internal fun AnimatedArtworkRuntime.hasActiveDynamicArtworkForSongSync(
    song: Song?,
    prefs: AnimatedArtworkPrefsSnapshot = preferencesRepository.latestSnapshot,
): Boolean {
    if (song == null || !prefs.enabled) return false
    val albumKey = buildAnimatedArtworkAlbumKey(song)
    if (playerHandoff.matchesAlbumOrMedia(albumKey = albumKey)) return true
    if (liveHandoff.matchesAlbumOrMedia(albumKey = albumKey)) return true
    return hasCachedForSongSync(song, prefs)
}

/** Pure-JVM intent-aware orchestration backing [peekActiveDynamicSnapshotForSongSync]. */
internal fun peekActiveDynamicSnapshotFromSlots(
    song: Song?,
    prefs: AnimatedArtworkPrefsSnapshot,
    playerHandoff: NowPlayingAnimatedArtworkHandoffSlot,
    liveHandoff: AnimatedArtworkLiveHandoffSlot,
    decoderState: AnimatedArtworkDecoderState?,
    warmLookup: (includePoster: Boolean) -> WarmCachedArtwork?,
    fallbackStaticEdgeProvider: () -> AnimatedArtworkEdgeSample? = { null },
    viewportAspectRatio: Float = 0.45f,
    intent: MiniPlayerDynamicMorphIntent = MiniPlayerDynamicMorphIntent.COLLAPSE_OR_DRAG_FROM_EXPANDED,
    onCollapseOrDragPausePlayer: (() -> Unit)? = null,
    onExpandPauseAlbum: (() -> Unit)? = null,
): MiniPlayerDynamicArtworkSnapshot? {
    if (song == null || !prefs.enabled) return null
    val albumKey = buildAnimatedArtworkAlbumKey(song)
    val resolvedAlbumId = song.albumId?.takeIf { it.isNotBlank() } ?: song.id
    val expectedWarmKeyPrefix = "${song.serverId.value}|$resolvedAlbumId|"
    val playerHit: LiveAnimatedArtworkHandoffPayload?
    val warmHit: WarmCachedArtwork?
    val liveHit: LiveAnimatedArtworkHandoffPayload?
    if (intent == MiniPlayerDynamicMorphIntent.EXPAND_FROM_MINI) {
        warmHit = warmLookup(true)?.takeIf { it.cacheKey.startsWith(expectedWarmKeyPrefix) }
        val warmUrl = warmHit?.spec?.preferredVideoUrl(preferTall = true)
        val needsFallbackFrame = warmHit?.posterBitmap == null
        liveHit = liveHandoff.peekFor(albumKey = albumKey, mediaUrl = warmUrl, captureFrame = needsFallbackFrame)
            ?.takeIf { it.albumKey == albumKey }
        onExpandPauseAlbum?.invoke()
        playerHit = if (needsFallbackFrame && liveHit?.frameBitmap == null) {
            playerHandoff.peekFor(albumKey = albumKey, mediaUrl = warmUrl, captureFrame = false)?.takeIf { it.albumKey == albumKey }
        } else null
    } else {
        onCollapseOrDragPausePlayer?.invoke()
        playerHit = playerHandoff.peekFor(albumKey = albumKey, captureFrame = true)?.takeIf { it.albumKey == albumKey }
        val needsFallbackFrame = playerHit?.frameBitmap == null
        warmHit = warmLookup(needsFallbackFrame)?.takeIf { it.cacheKey.startsWith(expectedWarmKeyPrefix) }
        val warmUrl = warmHit?.spec?.preferredVideoUrl(preferTall = true)
        liveHit = liveHandoff.peekFor(albumKey = albumKey, mediaUrl = warmUrl, captureFrame = needsFallbackFrame)
            ?.takeIf { it.albumKey == albumKey }
    }
    if (playerHit == null && liveHit == null && warmHit == null) return null
    val decoderRatio = resolveDecoderVideoAspectRatioForAlbum(decoderState, albumKey)
    val fallbackSample = if (playerHit?.edgeSample == null && liveHit?.edgeSample == null && warmHit?.edgeSample == null) {
        fallbackStaticEdgeProvider()
    } else null
    return buildDynamicArtworkSnapshotFromSources(
        liveHit = liveHit, warmHit = warmHit, fallbackEdgeSample = fallbackSample,
        viewportAspectRatio = viewportAspectRatio, expectedAlbumKey = albumKey,
        playerHit = playerHit, decoderVideoAspectRatio = decoderRatio, intent = intent,
    )
}

/** Synchronous Frame-0 intent-aware snapshot lookup for MiniPlayer <-> Now Playing morphs. */
internal fun AnimatedArtworkRuntime.peekActiveDynamicSnapshotForSongSync(
    song: Song?, fallbackStaticBitmap: Bitmap? = null, viewportAspectRatio: Float = 0.45f,
    prefs: AnimatedArtworkPrefsSnapshot = preferencesRepository.latestSnapshot,
    intent: MiniPlayerDynamicMorphIntent = MiniPlayerDynamicMorphIntent.COLLAPSE_OR_DRAG_FROM_EXPANDED,
    pauseReason: String = AnimatedArtworkPlaybackGate.REASON_TRANSITION_SCALING,
): MiniPlayerDynamicArtworkSnapshot? = peekActiveDynamicSnapshotFromSlots(
    song = song, prefs = prefs, playerHandoff = playerHandoff, liveHandoff = liveHandoff,
    decoderState = videoPool.state.value,
    warmLookup = { includePoster -> lookupCachedForSongSync(song, prefs, includePoster = includePoster, loadPosterFromRamOnly = true) },
    fallbackStaticEdgeProvider = { fallbackStaticBitmap?.let(::extractEdgeSampleFromBitmap) },
    viewportAspectRatio = viewportAspectRatio, intent = intent,
    onCollapseOrDragPausePlayer = {
        if (videoPool.state.value.owner == AnimatedArtworkOwner.PLAYER) videoPool.pauseOwner(AnimatedArtworkOwner.PLAYER, pauseReason)
    },
    onExpandPauseAlbum = {
        if (videoPool.state.value.owner == AnimatedArtworkOwner.ALBUM) {
            videoPool.pauseOwner(AnimatedArtworkOwner.ALBUM, AnimatedArtworkVideoPoolPolicy.REASON_OCCLUDED_BY_NOW_PLAYING)
        }
    },
)

/** Persists a captured live frame + detected border margins + edge sample + decoded [videoAspectRatio]. */
internal suspend fun AnimatedArtworkRuntime.recordWarmArtwork(
    album: Album, songs: List<Song>, spec: PluginAnimatedArtworkSpec, capturedImageBitmap: ImageBitmap?,
    videoAspectRatio: Float?, edgeSample: AnimatedArtworkEdgeSample? = null,
    explicitEdgeMargins: VideoEdgeMargins? = null, prefs: AnimatedArtworkPrefsSnapshot = preferencesRepository.latestSnapshot,
    isTrueFirstFrame: Boolean = false,
): WarmArtworkAnalysisResult = withContext(Dispatchers.Default) {
    val capturedBitmap = capturedImageBitmap?.toAndroidBitmapSafe()
    val analyzed = if (capturedBitmap != null && (edgeSample == null || explicitEdgeMargins == null)) {
        analyzeVideoFrameBitmap(capturedBitmap, explicitEdgeMargins)
    } else WarmArtworkAnalysisResult(explicitEdgeMargins ?: VideoEdgeMargins(), edgeSample)
    val effectiveMargins = explicitEdgeMargins ?: analyzed.edgeMargins
    val effectiveSample = edgeSample ?: analyzed.videoEdgeSample
    val revKey = if (!album.serverId.isLocalFolderId) resolver.currentPluginRevisionKey(album.serverId) else null
    val persistedMargins = warmCache.recordWarmArtwork(
        album, songs, prefs, spec, capturedBitmap, effectiveSample, effectiveMargins, revKey, videoAspectRatio,
        isTrueFirstFrame = isTrueFirstFrame,
    )
    WarmArtworkAnalysisResult(edgeMargins = persistedMargins, videoEdgeSample = effectiveSample)
}

private fun ImageBitmap.toAndroidBitmapSafe(): Bitmap? = try { asAndroidBitmap() } catch (_: Throwable) { null }

/** Pure-JVM pixel analyzer cropping baked black bars before sampling the real video-frame edges. */
internal fun analyzeVideoFramePixels(
    pixels: IntArray,
    width: Int,
    height: Int,
    explicitEdgeMargins: VideoEdgeMargins? = null,
): WarmArtworkAnalysisResult {
    if (pixels.isEmpty() || width <= 0 || height <= 0 || pixels.size < width * height) {
        return WarmArtworkAnalysisResult(explicitEdgeMargins ?: VideoEdgeMargins(), null)
    }
    val margins = explicitEdgeMargins
        ?: AnimatedArtworkTopBorderDetector.detectUniformVideoEdgeMargins(pixels, width, height)
    val sample = sampleVideoEdgeSampleWithMargins(pixels, width, height, margins)
    return WarmArtworkAnalysisResult(edgeMargins = margins, videoEdgeSample = sample)
}

internal fun sampleVideoEdgeSampleWithMargins(
    pixels: IntArray,
    width: Int,
    height: Int,
    margins: VideoEdgeMargins,
): AnimatedArtworkEdgeSample {
    if (!margins.hasTrim) return AnimatedArtworkEdgeSampler.sampleEdges(pixels, width, height)
    val yTop = (height * margins.sanitizedTop).toInt().coerceIn(0, (height - 2).coerceAtLeast(0))
    val yBottom = (height * (1f - margins.sanitizedBottom)).toInt().coerceIn(yTop + 1, height)
    val sliceH = (yBottom - yTop).coerceAtLeast(1)
    return AnimatedArtworkEdgeSampler.sampleEdges(
        pixels.copyOfRange(yTop * width, (yTop + sliceH) * width),
        width,
        sliceH,
    )
}

private inline fun <R> withReadableBitmapPixels(bitmap: Bitmap?, block: (IntArray, Int, Int) -> R): R? {
    if (bitmap == null || bitmap.isRecycled) return null
    val safe = (if (bitmap.config == Bitmap.Config.HARDWARE) bitmap.copy(Bitmap.Config.ARGB_8888, false) else bitmap) ?: return null
    return try {
        val w = safe.width.coerceAtLeast(1); val h = safe.height.coerceAtLeast(1)
        val pixels = IntArray(w * h)
        safe.getPixels(pixels, 0, w, 0, 0, w, h)
        block(pixels, w, h)
    } catch (_: Throwable) { null } finally { if (safe !== bitmap) safe.recycle() }
}

internal fun analyzeVideoFrameBitmap(
    bitmap: Bitmap?, explicitEdgeMargins: VideoEdgeMargins? = null,
): WarmArtworkAnalysisResult = withReadableBitmapPixels(bitmap) { pixels, w, h ->
    analyzeVideoFramePixels(pixels, w, h, explicitEdgeMargins)
} ?: WarmArtworkAnalysisResult(explicitEdgeMargins ?: VideoEdgeMargins(), null)

internal fun extractEdgeSampleFromBitmap(bitmap: Bitmap): AnimatedArtworkEdgeSample? =
    withReadableBitmapPixels(bitmap, AnimatedArtworkEdgeSampler::sampleEdges)
