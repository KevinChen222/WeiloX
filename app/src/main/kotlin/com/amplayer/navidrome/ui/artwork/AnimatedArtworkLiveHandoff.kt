package com.amplayer.navidrome.ui.artwork

import android.graphics.Bitmap
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import com.amplayer.navidrome.core.designsystem.theme.AnimatedArtworkEdgeSample
import com.amplayer.navidrome.core.designsystem.theme.AnimatedArtworkEdgeSampler
import com.amplayer.navidrome.core.designsystem.theme.AnimatedArtworkTopBorderDetector
import com.amplayer.navidrome.core.designsystem.theme.VideoEdgeMargins
import com.amplayer.navidrome.core.miniplayer.MiniPlayerDynamicArtworkSnapshot
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.playback.artwork.AnimatedArtworkDecoderState
import com.amplayer.navidrome.core.playback.artwork.AnimatedArtworkOwner
import com.amplayer.navidrome.core.source.PluginAnimatedArtworkSpec
import com.amplayer.navidrome.data.AnimatedArtworkPrefsSnapshot
import java.util.WeakHashMap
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

/** Lightweight immutable handoff entry owned by Now Playing for 0ms swipe-down collapse. */
internal data class PlayerAnimatedArtworkHandoffEntry(
    val token: Any, val albumKey: String, val mediaUrl: String?,
    val frameBitmap: ImageBitmap?, val frameProvider: (() -> ImageBitmap?)?,
    val edgeSample: AnimatedArtworkEdgeSample?, val edgeMargins: VideoEdgeMargins = VideoEdgeMargins(),
    val videoAspectRatio: Float? = null,
)

/**
 * Decoupled single-slot handoff bridge for Now Playing -> MiniPlayer collapse morphs.
 * Never collides with Album Detail's [AnimatedArtworkLiveHandoffSlot]; reads pre-staged frames
 * non-blockingly with 0 GPU readback and auto-clears by identity [token] on exit or song change.
 */
class NowPlayingAnimatedArtworkHandoffSlot {
    private val lock = Any()
    private var activeEntry: PlayerAnimatedArtworkHandoffEntry? = null

    fun register(
        token: Any, albumKey: String, frameBitmap: ImageBitmap? = null,
        edgeSample: AnimatedArtworkEdgeSample? = null, edgeMargins: VideoEdgeMargins = VideoEdgeMargins(),
        videoAspectRatio: Float? = null, mediaUrl: String? = null, frameProvider: (() -> ImageBitmap?)? = null,
    ) {
        if (albumKey.isBlank()) return
        synchronized(lock) {
            activeEntry = PlayerAnimatedArtworkHandoffEntry(
                token = token, albumKey = albumKey, mediaUrl = mediaUrl?.takeIf { it.isNotBlank() },
                frameBitmap = frameBitmap, frameProvider = frameProvider, edgeSample = edgeSample,
                edgeMargins = edgeMargins, videoAspectRatio = AnimatedArtworkWarmCache.sanitizeVideoAspectRatio(videoAspectRatio),
            )
        }
    }

    fun unregister(token: Any) { synchronized(lock) { if (activeEntry?.token === token) activeEntry = null } }
    fun clear() { synchronized(lock) { activeEntry = null } }

    internal fun matchesAlbumOrMedia(albumKey: String?, mediaUrl: String? = null): Boolean {
        val entry = synchronized(lock) { activeEntry } ?: return false
        return entryMatches(entry, albumKey, mediaUrl)
    }

    internal fun peekFor(albumKey: String?, mediaUrl: String? = null): LiveAnimatedArtworkHandoffPayload? {
        val entry = synchronized(lock) { activeEntry } ?: return null
        if (!entryMatches(entry, albumKey, mediaUrl)) return null
        val frame = try { entry.frameProvider?.invoke() } catch (_: Throwable) { null } ?: entry.frameBitmap
        return LiveAnimatedArtworkHandoffPayload(
            albumKey = entry.albumKey, mediaUrl = entry.mediaUrl, frameBitmap = frame,
            edgeSample = entry.edgeSample, edgeMargins = entry.edgeMargins, videoAspectRatio = entry.videoAspectRatio,
        )
    }

    private fun entryMatches(entry: PlayerAnimatedArtworkHandoffEntry, albumKey: String?, mediaUrl: String?): Boolean =
        if (!albumKey.isNullOrBlank()) entry.albumKey == albumKey
        else !mediaUrl.isNullOrBlank() && entry.mediaUrl != null && entry.mediaUrl == mediaUrl
}

private val playerHandoffSlotsLock = Any()
private val playerHandoffSlots = WeakHashMap<AnimatedArtworkRuntime, NowPlayingAnimatedArtworkHandoffSlot>()

/** Decoupled Now Playing handoff slot on [AnimatedArtworkRuntime] (never overwrites `liveHandoff`). */
internal val AnimatedArtworkRuntime.playerHandoff: NowPlayingAnimatedArtworkHandoffSlot
    get() = synchronized(playerHandoffSlotsLock) {
        playerHandoffSlots.getOrPut(this) { NowPlayingAnimatedArtworkHandoffSlot() }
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
 * Pure snapshot combiner prioritizing Now Playing [playerHit] -> Album Detail [liveHit] ->
 * [warmHit] (with persisted `videoAspectRatio`), enriched by active [decoderVideoAspectRatio].
 */
internal fun buildDynamicArtworkSnapshotFromSources(
    liveHit: LiveAnimatedArtworkHandoffPayload?,
    warmHit: WarmCachedArtwork?,
    fallbackEdgeSample: AnimatedArtworkEdgeSample? = null,
    viewportAspectRatio: Float = 0.45f,
    expectedAlbumKey: String? = null,
    playerHit: LiveAnimatedArtworkHandoffPayload? = null,
    decoderVideoAspectRatio: Float? = null,
): MiniPlayerDynamicArtworkSnapshot? {
    val verifiedPlayerHit = playerHit?.takeIf { expectedAlbumKey.isNullOrBlank() || it.albumKey == expectedAlbumKey }
    val verifiedLiveHit = liveHit?.takeIf { expectedAlbumKey.isNullOrBlank() || it.albumKey == expectedAlbumKey }
    if (verifiedPlayerHit == null && verifiedLiveHit == null && warmHit == null) return null
    val posterBitmap = verifiedPlayerHit?.frameBitmap ?: verifiedLiveHit?.frameBitmap ?: warmHit?.posterBitmap
    val edgeMargins = when {
        verifiedPlayerHit != null && verifiedPlayerHit.edgeMargins.hasTrim -> verifiedPlayerHit.edgeMargins
        verifiedLiveHit != null && verifiedLiveHit.edgeMargins.hasTrim -> verifiedLiveHit.edgeMargins
        warmHit != null && warmHit.edgeMargins.hasTrim -> warmHit.edgeMargins
        verifiedPlayerHit != null -> verifiedPlayerHit.edgeMargins
        verifiedLiveHit != null -> verifiedLiveHit.edgeMargins
        else -> warmHit?.edgeMargins ?: VideoEdgeMargins()
    }
    val videoAspectRatio = AnimatedArtworkWarmCache.sanitizeVideoAspectRatio(verifiedPlayerHit?.videoAspectRatio)
        ?: AnimatedArtworkWarmCache.sanitizeVideoAspectRatio(decoderVideoAspectRatio)
        ?: AnimatedArtworkWarmCache.sanitizeVideoAspectRatio(verifiedLiveHit?.videoAspectRatio)
        ?: AnimatedArtworkWarmCache.sanitizeVideoAspectRatio(warmHit?.videoAspectRatio)
        ?: warmHit?.spec?.normalizedAspectRatio
        ?: posterBitmap?.takeIf { it.height > 0 }?.let { it.width.toFloat() / it.height.toFloat() }
    val resolvedEdgeSample = verifiedPlayerHit?.edgeSample
        ?: verifiedLiveHit?.edgeSample
        ?: warmHit?.edgeSample
        ?: fallbackEdgeSample
    val stageFraction = AnimatedArtworkEdgeSampler.computeVideoStageHeightFraction(
        videoAspectRatio = videoAspectRatio,
        viewportAspectRatio = viewportAspectRatio,
        isNowPlaying = true,
    )
    val meltSpec = resolvedEdgeSample?.let {
        AnimatedArtworkEdgeSampler.buildNowPlayingMeltSpec(it, stageFraction = stageFraction)
    }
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

/** Pure-JVM orchestration backing [peekActiveDynamicSnapshotForSongSync] with zero-readback short-circuit. */
internal fun peekActiveDynamicSnapshotFromSlots(
    song: Song?,
    prefs: AnimatedArtworkPrefsSnapshot,
    playerHandoff: NowPlayingAnimatedArtworkHandoffSlot,
    liveHandoff: AnimatedArtworkLiveHandoffSlot,
    decoderState: AnimatedArtworkDecoderState?,
    warmLookup: (includePoster: Boolean) -> WarmCachedArtwork?,
    fallbackStaticEdgeProvider: () -> AnimatedArtworkEdgeSample? = { null },
    viewportAspectRatio: Float = 0.45f,
): MiniPlayerDynamicArtworkSnapshot? {
    if (song == null || !prefs.enabled) return null
    val albumKey = buildAnimatedArtworkAlbumKey(song)
    val resolvedAlbumId = song.albumId?.takeIf { it.isNotBlank() } ?: song.id
    val expectedWarmKeyPrefix = "${song.serverId.value}|$resolvedAlbumId|"
    val playerHit = playerHandoff.peekFor(albumKey = albumKey)?.takeIf { it.albumKey == albumKey }
    val needsFallbackFrame = playerHit?.frameBitmap == null
    val warmHit = warmLookup(needsFallbackFrame)?.takeIf { it.cacheKey.startsWith(expectedWarmKeyPrefix) }
    val warmUrl = warmHit?.spec?.preferredVideoUrl(preferTall = true)
    val liveHit = liveHandoff.peekFor(albumKey = albumKey, mediaUrl = warmUrl, captureFrame = needsFallbackFrame)
        ?.takeIf { it.albumKey == albumKey }
    if (playerHit == null && liveHit == null && warmHit == null) return null
    val decoderRatio = resolveDecoderVideoAspectRatioForAlbum(decoderState, albumKey)
    val fallbackSample = if (playerHit?.edgeSample == null && liveHit?.edgeSample == null && warmHit?.edgeSample == null) {
        fallbackStaticEdgeProvider()
    } else null
    return buildDynamicArtworkSnapshotFromSources(
        liveHit = liveHit, warmHit = warmHit, fallbackEdgeSample = fallbackSample,
        viewportAspectRatio = viewportAspectRatio, expectedAlbumKey = albumKey,
        playerHit = playerHit, decoderVideoAspectRatio = decoderRatio,
    )
}

/**
 * Synchronous Frame-0 snapshot lookup for MiniPlayer <-> Now Playing dynamic tall-card morphs.
 * Priority: `playerHandoff` (0ms swipe-down) -> `AlbumDetail liveHandoff` -> `warmHit`
 * (with persisted `videoAspectRatio`), enriched by live `videoPool.state.value` aspect ratio.
 */
internal fun AnimatedArtworkRuntime.peekActiveDynamicSnapshotForSongSync(
    song: Song?,
    fallbackStaticBitmap: Bitmap? = null,
    viewportAspectRatio: Float = 0.45f,
    prefs: AnimatedArtworkPrefsSnapshot = preferencesRepository.latestSnapshot,
): MiniPlayerDynamicArtworkSnapshot? = peekActiveDynamicSnapshotFromSlots(
    song = song,
    prefs = prefs,
    playerHandoff = playerHandoff,
    liveHandoff = liveHandoff,
    decoderState = videoPool.state.value,
    warmLookup = { includePoster -> lookupCachedForSongSync(song, prefs, includePoster = includePoster, loadPosterFromRamOnly = true) },
    fallbackStaticEdgeProvider = { fallbackStaticBitmap?.let(::extractEdgeSampleFromBitmap) },
    viewportAspectRatio = viewportAspectRatio,
)

/** Returns true when Now Playing should persist warm artwork (including legacy aspectRatio backfill). */
internal fun shouldRecordNowPlayingWarmArtwork(
    warmRecordedForKey: Boolean, isCachedHit: Boolean, hasCachedPoster: Boolean,
    hasEdgeSample: Boolean, warmVideoAspectRatio: Float?, liveVideoAspectRatio: Float?,
): Boolean = !warmRecordedForKey && (
    !isCachedHit || !hasCachedPoster || !hasEdgeSample ||
        (warmVideoAspectRatio == null && AnimatedArtworkWarmCache.sanitizeVideoAspectRatio(liveVideoAspectRatio) != null)
    )

/** Persists a captured live frame + detected border margins + edge sample + decoded [videoAspectRatio]. */
internal suspend fun AnimatedArtworkRuntime.recordWarmArtwork(
    album: Album, songs: List<Song>, spec: PluginAnimatedArtworkSpec, capturedImageBitmap: ImageBitmap?,
    videoAspectRatio: Float?, edgeSample: AnimatedArtworkEdgeSample? = null,
    explicitEdgeMargins: VideoEdgeMargins? = null, prefs: AnimatedArtworkPrefsSnapshot = preferencesRepository.latestSnapshot,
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
    )
    WarmArtworkAnalysisResult(edgeMargins = persistedMargins, videoEdgeSample = effectiveSample)
}

/** Binds Now Playing's non-blocking [frameHolder] & live metadata into `runtime.playerHandoff`. */
@Composable
internal fun BindNowPlayingPlayerHandoff(
    runtime: AnimatedArtworkRuntime, albumKey: String?, requestKey: String?,
    binding: NowPlayingAnimatedArtworkBinding, activeFrozenFrame: ImageBitmap?,
    videoAspectRatio: Float?, isActive: Boolean,
) {
    val token = remember { Any() }
    DisposableEffect(runtime, albumKey) {
        onDispose { runtime.playerHandoff.unregister(token) }
    }
    SideEffect {
        val pageState = binding.pageState
        val frameHolder = binding.frameHolder
        if (isActive && albumKey != null && requestKey != null) {
            runtime.playerHandoff.register(
                token = token, albumKey = albumKey, frameBitmap = activeFrozenFrame,
                edgeSample = pageState.edgeSample, edgeMargins = pageState.edgeMargins,
                videoAspectRatio = videoAspectRatio, mediaUrl = pageState.spec?.preferredVideoUrl(preferTall = true),
                frameProvider = { frameHolder.frameFor(requestKey) ?: activeFrozenFrame },
            )
        } else {
            runtime.playerHandoff.unregister(token)
        }
    }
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

internal fun analyzeVideoFrameBitmap(
    bitmap: Bitmap?,
    explicitEdgeMargins: VideoEdgeMargins? = null,
): WarmArtworkAnalysisResult {
    if (bitmap == null || bitmap.isRecycled) {
        return WarmArtworkAnalysisResult(explicitEdgeMargins ?: VideoEdgeMargins(), null)
    }
    val safe = (if (bitmap.config == Bitmap.Config.HARDWARE) bitmap.copy(Bitmap.Config.ARGB_8888, false) else bitmap)
        ?: return WarmArtworkAnalysisResult(explicitEdgeMargins ?: VideoEdgeMargins(), null)
    return try {
        val w = safe.width.coerceAtLeast(1)
        val h = safe.height.coerceAtLeast(1)
        val pixels = IntArray(w * h)
        safe.getPixels(pixels, 0, w, 0, 0, w, h)
        analyzeVideoFramePixels(pixels, w, h, explicitEdgeMargins)
    } catch (_: Throwable) {
        WarmArtworkAnalysisResult(explicitEdgeMargins ?: VideoEdgeMargins(), null)
    } finally {
        if (safe !== bitmap) safe.recycle()
    }
}

internal fun extractEdgeSampleFromBitmap(bitmap: Bitmap): AnimatedArtworkEdgeSample? {
    if (bitmap.isRecycled) return null
    val safeBitmap = if (bitmap.config == Bitmap.Config.HARDWARE) bitmap.copy(Bitmap.Config.ARGB_8888, false) else bitmap
    if (safeBitmap == null) return null
    return try {
        val w = safeBitmap.width.coerceAtLeast(1)
        val h = safeBitmap.height.coerceAtLeast(1)
        val pixels = IntArray(w * h)
        safeBitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        AnimatedArtworkEdgeSampler.sampleEdges(pixels, w, h)
    } catch (_: Throwable) {
        null
    } finally {
        if (safeBitmap !== bitmap) safeBitmap.recycle()
    }
}
