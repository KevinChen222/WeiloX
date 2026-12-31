package com.amplayer.navidrome.ui.artwork

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.designsystem.theme.AnimatedArtworkEdgeSample
import com.amplayer.navidrome.core.designsystem.theme.AnimatedArtworkEdgeSampler
import com.amplayer.navidrome.core.designsystem.theme.AnimatedArtworkTopBorderDetector
import com.amplayer.navidrome.core.designsystem.theme.ArtworkContentBounds
import com.amplayer.navidrome.core.designsystem.theme.VideoEdgeMargins
import com.amplayer.navidrome.core.model.Album
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.Song
import com.amplayer.navidrome.core.playback.artwork.AnimatedArtworkCachePolicy
import com.amplayer.navidrome.core.playback.artwork.AnimatedArtworkDiskCache
import com.amplayer.navidrome.core.source.AnimatedArtworkSourceKind
import com.amplayer.navidrome.core.source.InstalledPlugin
import com.amplayer.navidrome.core.source.PluginAnimatedArtworkSpec
import com.amplayer.navidrome.data.AnimatedArtworkPrefsSnapshot
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.FileOutputStream
import java.net.URI
import java.security.MessageDigest
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Synchronous Frame-0 warm-cache entry for an animated album artwork asset. */
@Immutable
data class WarmCachedArtwork(
    val cacheKey: String, val spec: PluginAnimatedArtworkSpec, val edgeSample: AnimatedArtworkEdgeSample? = null,
    val edgeMargins: VideoEdgeMargins = VideoEdgeMargins(), val posterBitmap: ImageBitmap? = null,
    val pluginRevisionKey: String? = null, val videoAspectRatio: Float? = null,
    val posterCapturedAtFrameZero: Boolean = false,
)

@Serializable private data class WarmIndexFileDto(val version: Int = 1, val entries: List<WarmIndexEntryDto> = emptyList())
@Serializable private data class WarmIndexEntryDto(
    val key: String, val spec: PluginAnimatedArtworkSpec, val edgeSample: PersistedEdgeSampleDto? = null,
    val trimTop: Float = 0f, val trimBottom: Float = 0f, val posterHash: String? = null,
    val pluginRevisionKey: String? = null, val lastAccessMs: Long = 0L, val videoAspectRatio: Float? = null,
    val posterCapturedAtFrameZero: Boolean = false,
)
@Serializable private data class PersistedEdgeSampleDto(
    val bL: Int, val bT: Int, val bR: Int, val bB: Int, val top: Int, val bot: Int, val botL: Int, val botR: Int,
    val l: Int, val r: Int, val mood: Int, val split: Boolean, val achromatic: Boolean, val botLum: Float, val topLum: Float,
)

/**
 * Persistent warm metadata + first-frame poster cache under `cacheDir/animated_artwork_cache/`.
 * Enables synchronous Frame-0 hits across restarts and song skips with multi-instance `serverId`
 * isolation, stripped headers, `no-store` bypass, and cross-restart plugin revision eviction.
 */
@Singleton
class AnimatedArtworkWarmCache internal constructor(
    private val cacheRootDir: File,
    private val isVideoDiskCached: (String) -> Boolean,
    private val appContext: Context? = null,
    private val bitmapDecoder: (File) -> ImageBitmap? = ::decodePosterFileDefault,
    private val posterEncoder: (Bitmap, File) -> Boolean = ::encodePosterFileDefault,
    private val persistAsync: Boolean = true,
) {
    @Inject constructor(@ApplicationContext context: Context, diskCache: AnimatedArtworkDiskCache) : this(
        diskCache.cacheDirectory(), diskCache::isCached, context,
    ) { diskCache.addClearListener { clearCache() } }

    private data class StoredEntry(
        val key: String, val spec: PluginAnimatedArtworkSpec, val edgeSample: AnimatedArtworkEdgeSample?,
        val edgeMargins: VideoEdgeMargins, val posterHash: String?, val pluginRevisionKey: String?,
        val restoredFromDisk: Boolean, var localFileVerified: Boolean, var lastAccessMs: Long,
        val videoAspectRatio: Float? = null, val posterCapturedAtFrameZero: Boolean = false,
    )

    private val lock = Any()
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val entries = LinkedHashMap<String, StoredEntry>(MAX_INDEX_ENTRIES + 1, 0.75f, true)
    private val ramPosters = object : LinkedHashMap<String, ImageBitmap>(MAX_RAM_POSTERS + 1, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ImageBitmap>?): Boolean = size > MAX_RAM_POSTERS
    }
    private val activePluginRevisions = HashMap<ServerId, String>()
    @Volatile private var loadedFromDisk = false
    private val indexFile: File get() = File(cacheRootDir, INDEX_FILE_NAME)
    private val postersDir: File get() = File(cacheRootDir, POSTERS_DIR_NAME)

    init { if (persistAsync) ioScope.launch { runSuspendCatching { ensureLoaded() } } }

    /**
     * Synchronous Frame-0 warm lookup.
     * Pass [includePoster] = `false` for metadata checks, or [loadPosterFromRamOnly] = `true` to
     * reuse RAM posters without synchronous main-thread disk JPEG decoding (`BitmapFactory.decodeFile`).
     */
    fun lookupCachedSync(
        album: Album,
        songs: List<Song>,
        prefs: AnimatedArtworkPrefsSnapshot,
        includePoster: Boolean = true,
        loadPosterFromRamOnly: Boolean = false,
    ): WarmCachedArtwork? {
        if (!prefs.enabled) return null
        ensureLoaded()
        val exactKey = buildCacheKey(album, songs, prefs)
        val candidate = synchronized(lock) { entries[exactKey] ?: findLocalPrefixFallbackLocked(album, songs, prefs) } ?: return null
        if (!album.serverId.isLocalFolderId) {
            val expectedRev = synchronized(lock) { activePluginRevisions[album.serverId] }
            if (expectedRev != null && candidate.pluginRevisionKey != null && candidate.pluginRevisionKey != expectedRev) {
                invalidateForServer(album.serverId); return null
            }
        }
        val preferredUrl = candidate.spec.preferredVideoUrl(preferTall = true) ?: return null
        if (candidate.spec.sourceKind == AnimatedArtworkSourceKind.LOCAL_SIDECAR) {
            if (!candidate.localFileVerified && preferredUrl.startsWith("file://", true)) {
                if (!isLocalFilePresent(preferredUrl)) { evictKey(candidate.key); return null }
                candidate.localFileVerified = true
            }
        } else if (candidate.restoredFromDisk && !isVideoDiskCached(preferredUrl)) return null
        val posterBitmap = if (includePoster) loadPosterSync(candidate.posterHash, ramOnly = loadPosterFromRamOnly) else null
        synchronized(lock) { candidate.lastAccessMs = System.currentTimeMillis() }
        return WarmCachedArtwork(
            candidate.key, candidate.spec, candidate.edgeSample, candidate.edgeMargins,
            posterBitmap, candidate.pluginRevisionKey, candidate.videoAspectRatio,
            candidate.posterCapturedAtFrameZero,
        )
    }

    /**
     * Strictly zero-side-effect read-only check for whether [album] has a warm-cached animated
     * artwork entry already loaded in memory. Never loads disk index, never mutates `entries` LRU
     * `accessOrder`, never modifies `lastAccessMs`, never evicts/invalidates, never decodes posters,
     * never performs disk/network I/O, and never touches `SimpleCache` (`isVideoDiskCached`).
     */
    fun peekHasCachedReadOnly(
        album: Album,
        prefs: AnimatedArtworkPrefsSnapshot,
    ): Boolean {
        if (!prefs.enabled || !loadedFromDisk) return false
        val ep = if (prefs.externalSourceEnabled) prefs.sanitizedExternalEndpointUrl else null
        val prefix = "${album.serverId.value}|${album.id}|${ep.orEmpty()}|"
        val exactKey = buildCacheKey(album, emptyList(), prefs)
        return synchronized(lock) {
            val expectedRev = if (album.serverId.isLocalFolderId) null else activePluginRevisions[album.serverId]
            var matched: StoredEntry? = null
            for (entry in entries.values) {
                if (entry.key == exactKey) {
                    matched = entry
                    break
                }
                if (entry.key.startsWith(prefix)) {
                    matched = entry
                }
            }
            val candidate = matched ?: return@synchronized false
            if (expectedRev != null && candidate.pluginRevisionKey != null && candidate.pluginRevisionKey != expectedRev) {
                return@synchronized false
            }
            candidate.spec.preferredVideoUrl(preferTall = true) != null
        }
    }

    /**
     * Records a live/extracted frame into RAM and (when allowed) disk, detecting baked video borders.
     * Poster pixels are written ONLY when [isTrueFirstFrame] is `true` OR no poster exists yet.
     */
    fun recordWarmArtwork(
        album: Album, songs: List<Song>, prefs: AnimatedArtworkPrefsSnapshot, spec: PluginAnimatedArtworkSpec,
        capturedBitmap: Bitmap?, edgeSample: AnimatedArtworkEdgeSample? = null,
        explicitEdgeMargins: VideoEdgeMargins? = null, pluginRevisionKey: String? = null,
        videoAspectRatio: Float? = null, isTrueFirstFrame: Boolean = false,
    ): VideoEdgeMargins {
        if (!spec.hasPlayableVideo) return VideoEdgeMargins()
        ensureLoaded()
        val key = buildCacheKey(album, songs, prefs)
        val (detectedMargins, detectedEdge) = capturedBitmap?.let { analyzeBitmap(it, explicitEdgeMargins, edgeSample) }
            ?: (VideoEdgeMargins() to edgeSample)
        val margins = explicitEdgeMargins ?: detectedMargins
        val existing = synchronized(lock) { entries[key] }
        val shouldWritePoster = shouldWriteWarmPoster(capturedBitmap != null, existing?.posterHash != null, isTrueFirstFrame)
        val ramBitmap = if (shouldWritePoster) capturedBitmap?.let { downscaleForPoster(it, MAX_POSTER_DIM_PX) } else null
        val ramImage = ramBitmap?.let { runCatching { it.asImageBitmap() }.getOrNull() }
        val resolvedEdge = edgeSample ?: if (shouldWritePoster) (detectedEdge ?: existing?.edgeSample) else (existing?.edgeSample ?: detectedEdge)
        commitWarmEntry(
            key, album, spec, existing, resolvedEdge, margins, pluginRevisionKey, videoAspectRatio,
            shouldWritePoster, isTrueFirstFrame, ramImage,
            diskPosterWriter = ramBitmap?.let { bmp -> { tmp: File -> posterEncoder(bmp, tmp) } },
            onFinished = { inRam -> if (!inRam && ramBitmap != null && ramBitmap !== capturedBitmap && !ramBitmap.isRecycled) ramBitmap.recycle() },
        )
        return margins
    }

    internal fun recordWarmPosterForTest(
        album: Album, songs: List<Song>, prefs: AnimatedArtworkPrefsSnapshot, spec: PluginAnimatedArtworkSpec,
        posterImage: ImageBitmap?, diskPosterBytes: ByteArray? = null,
        isTrueFirstFrame: Boolean = false, pluginRevisionKey: String? = null, videoAspectRatio: Float? = null,
    ) {
        if (!spec.hasPlayableVideo) return
        ensureLoaded()
        val key = buildCacheKey(album, songs, prefs)
        val existing = synchronized(lock) { entries[key] }
        val shouldWritePoster = shouldWriteWarmPoster(posterImage != null || diskPosterBytes != null, existing?.posterHash != null, isTrueFirstFrame)
        commitWarmEntry(
            key, album, spec, existing, existing?.edgeSample, existing?.edgeMargins ?: VideoEdgeMargins(),
            pluginRevisionKey, videoAspectRatio, shouldWritePoster, isTrueFirstFrame,
            ramImage = if (shouldWritePoster) posterImage else null,
            diskPosterWriter = if (shouldWritePoster && diskPosterBytes != null) { tmp: File -> tmp.writeBytes(diskPosterBytes); true } else null,
        )
    }

    private fun commitWarmEntry(
        key: String, album: Album, spec: PluginAnimatedArtworkSpec, existing: StoredEntry?,
        edgeSample: AnimatedArtworkEdgeSample?, margins: VideoEdgeMargins, pluginRevisionKey: String?,
        videoAspectRatio: Float?, shouldWritePoster: Boolean, isTrueFirstFrame: Boolean,
        ramImage: ImageBitmap?, diskPosterWriter: ((File) -> Boolean)?, onFinished: (Boolean) -> Unit = {},
    ) {
        val posterHash = if (shouldWritePoster) sha256Hex16(key) else existing?.posterHash
        val frameZeroVerified = if (shouldWritePoster) isTrueFirstFrame else (existing?.posterCapturedAtFrameZero ?: false)
        val effectiveRev = pluginRevisionKey ?: synchronized(lock) { activePluginRevisions[album.serverId] }
        val effectiveAspectRatio = sanitizeVideoAspectRatio(videoAspectRatio) ?: existing?.videoAspectRatio ?: spec.normalizedAspectRatio
        val entry = StoredEntry(
            key, spec, edgeSample, margins, posterHash, effectiveRev,
            false, true, System.currentTimeMillis(), effectiveAspectRatio, frameZeroVerified,
        )
        var storedInRam = false
        synchronized(lock) {
            entries[key] = entry; trimEntriesLocked()
            if (shouldWritePoster && posterHash != null && ramImage != null) { ramPosters[posterHash] = ramImage; storedInRam = true }
        }
        if (shouldPersistToDisk(spec)) {
            dispatchIo {
                if (shouldWritePoster && posterHash != null && diskPosterWriter != null) {
                    writePosterToDisk(posterHash, diskPosterWriter); onFinished(storedInRam)
                }
                persistIndexToDisk()
            }
        } else onFinished(storedInRam)
    }

    /** Reconciles installed plugin revisions across restarts, evicting stale RAM + disk entries. */
    fun reconcileInstalledPlugins(plugins: List<InstalledPlugin>): Int {
        ensureLoaded()
        val nextRev = HashMap<ServerId, String>(plugins.size).apply { for (p in plugins) put(p.serverId, formatPluginRevisionKey(p)) }
        val removedHashes = ArrayList<String>()
        return synchronized(lock) {
            activePluginRevisions.clear(); activePluginRevisions.putAll(nextRev)
            removeMatchingLocked(removedHashes) { e ->
                val srv = ServerId(e.key.substringBefore('|'))
                srv.isPluginId && (nextRev[srv] == null || e.pluginRevisionKey != nextRev[srv])
            }
        }.also { if (it > 0) scheduleDiskCleanup(removedHashes) }
    }

    fun invalidateForServer(serverId: ServerId): Int {
        ensureLoaded(); val prefix = "${serverId.value}|"; val removedHashes = ArrayList<String>()
        return synchronized(lock) { removeMatchingLocked(removedHashes) { it.key.startsWith(prefix) } }
            .also { if (it > 0) scheduleDiskCleanup(removedHashes) }
    }

    fun invalidateForPluginPackage(pluginPackageId: String): Int {
        ensureLoaded()
        val pkg = pluginPackageId.trim().removePrefix(ServerId.PLUGIN_PREFIX).substringBefore(ServerId.INSTANCE_SEPARATOR).trim()
        if (pkg.isEmpty()) return 0
        val exact = "${ServerId.PLUGIN_PREFIX}$pkg|"; val inst = "${ServerId.PLUGIN_PREFIX}$pkg${ServerId.INSTANCE_SEPARATOR}"
        val removedHashes = ArrayList<String>()
        return synchronized(lock) { removeMatchingLocked(removedHashes) { it.key.startsWith(exact) || it.key.startsWith(inst) } }
            .also { if (it > 0) scheduleDiskCleanup(removedHashes) }
    }

    fun trimMemory() { synchronized(lock) { ramPosters.clear() } }

    fun clearCache() {
        synchronized(lock) { entries.clear(); ramPosters.clear(); loadedFromDisk = true }
        dispatchIo { try { indexFile.delete(); postersDir.deleteRecursively() } catch (_: Throwable) {} }
    }

    /** Extracts a bounded Frame-0 poster for a cold-paused local sidecar on `Dispatchers.IO`. */
    suspend fun extractLocalSidecarPoster(mediaUrl: String, maxDim: Int = MAX_POSTER_DIM_PX): Bitmap? = withContext(Dispatchers.IO) {
        val ctx = appContext ?: return@withContext null
        if (!AnimatedArtworkCachePolicy.isLocalUrl(mediaUrl)) return@withContext null
        runSuspendCatching { extractLocalPosterBlocking(ctx, mediaUrl, maxDim) }.getOrNull()
    }

    private fun extractLocalPosterBlocking(ctx: Context, mediaUrl: String, maxDim: Int): Bitmap? {
        val retriever = MediaMetadataRetriever()
        return try {
            if (mediaUrl.startsWith("content://", true)) retriever.setDataSource(ctx, Uri.parse(mediaUrl))
            else retriever.setDataSource(File(URI(mediaUrl)).absolutePath)
            val raw = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                retriever.getScaledFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, maxDim, maxDim)
            } else retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            raw?.let { downscaleForPoster(it, maxDim, recycleSourceIfScaled = true) }
        } finally { try { retriever.release() } catch (_: Throwable) {} }
    }

    private fun ensureLoaded() {
        if (loadedFromDisk) return
        synchronized(lock) {
            if (loadedFromDisk) return; loadedFromDisk = true
            val file = indexFile.takeIf { it.isFile && it.length() in 1L..(MAX_INDEX_JSON_BYTES * 2L) } ?: return
            val dto = try { JSON.decodeFromString<WarmIndexFileDto>(file.readText()) } catch (_: Throwable) { null } ?: return
            for (item in dto.entries) {
                if (item.key.isBlank() || !item.spec.hasPlayableVideo) continue
                // Older parsers discarded url_tall. A warm hit would bypass resolution indefinitely.
                if (dto.version < INDEX_VERSION && item.spec.tallVideoUrl.isNullOrBlank() && item.spec.isRemoteAsset()) continue
                entries[item.key] = StoredEntry(
                    item.key, item.spec.copy(headers = emptyMap()), item.edgeSample?.toModel(),
                    VideoEdgeMargins(item.trimTop, item.trimBottom), item.posterHash, item.pluginRevisionKey,
                    true, false, item.lastAccessMs, sanitizeVideoAspectRatio(item.videoAspectRatio),
                    item.posterCapturedAtFrameZero,
                )
            }
            trimEntriesLocked()
        }
    }

    private fun findLocalPrefixFallbackLocked(album: Album, songs: List<Song>, prefs: AnimatedArtworkPrefsSnapshot): StoredEntry? {
        if (!album.serverId.isLocalFolderId || songs.isNotEmpty()) return null
        val ep = if (prefs.externalSourceEnabled) prefs.sanitizedExternalEndpointUrl else null
        return entries.values.lastOrNull { it.key.startsWith("${album.serverId.value}|${album.id}|${ep.orEmpty()}|") }
    }

    internal fun snapshotEntryOrderForTest(): List<Pair<String, Long>> =
        synchronized(lock) { entries.values.map { it.key to it.lastAccessMs } }

    private fun loadPosterSync(posterHash: String?, ramOnly: Boolean = false): ImageBitmap? {
        if (posterHash.isNullOrBlank()) return null
        synchronized(lock) { ramPosters[posterHash] }?.let { return it }
        if (ramOnly) return null
        val file = File(postersDir, "$posterHash.jpg").takeIf { it.isFile } ?: return null
        return bitmapDecoder(file)?.also { img -> synchronized(lock) { ramPosters[posterHash] = img } }
    }

    private fun evictKey(key: String) {
        val hash = synchronized(lock) { entries.remove(key)?.posterHash }
        if (hash != null) scheduleDiskCleanup(listOf(hash)) else dispatchIo { persistIndexToDisk() }
    }

    private fun removeMatchingLocked(removedHashes: MutableList<String>, predicate: (StoredEntry) -> Boolean): Int {
        var removed = 0; val it = entries.values.iterator()
        while (it.hasNext()) {
            val e = it.next()
            if (predicate(e)) { e.posterHash?.let { h -> ramPosters.remove(h); removedHashes.add(h) }; it.remove(); removed++ }
        }
        return removed
    }

    private fun trimEntriesLocked() {
        while (entries.size > MAX_INDEX_ENTRIES) entries.remove(entries.entries.firstOrNull()?.key ?: break)?.posterHash?.let(ramPosters::remove)
    }

    private fun dispatchIo(block: () -> Unit) { if (persistAsync) ioScope.launch { runSuspendCatching { block() } } else block() }
    private fun scheduleDiskCleanup(removedHashes: List<String>) = dispatchIo {
        for (h in removedHashes) { try { File(postersDir, "$h.jpg").delete() } catch (_: Throwable) {} }; persistIndexToDisk()
    }

    private fun persistIndexToDisk() {
        val snapshot = synchronized(lock) {
            entries.values.filter { shouldPersistToDisk(it.spec) }.map { e ->
                WarmIndexEntryDto(
                    e.key, e.spec.copy(headers = emptyMap()), e.edgeSample?.toDto(),
                    e.edgeMargins.sanitizedTop, e.edgeMargins.sanitizedBottom, e.posterHash,
                    e.pluginRevisionKey, e.lastAccessMs, e.videoAspectRatio, e.posterCapturedAtFrameZero,
                )
            }.toMutableList()
        }
        try {
            cacheRootDir.mkdirs()
            val index = WarmIndexFileDto(INDEX_VERSION, snapshot)
            var encoded = JSON.encodeToString(index)
            while (encoded.toByteArray(Charsets.UTF_8).size > MAX_INDEX_JSON_BYTES && snapshot.isNotEmpty()) {
                snapshot.removeAt(0); encoded = JSON.encodeToString(index)
            }
            val tmp = File(cacheRootDir, "$INDEX_FILE_NAME.tmp").apply { writeText(encoded) }
            if (!tmp.renameTo(indexFile)) { indexFile.writeText(encoded); tmp.delete() }
        } catch (_: Throwable) {}
    }

    private fun writePosterToDisk(posterHash: String, posterWriter: (File) -> Boolean) {
        try {
            postersDir.mkdirs()
            val target = File(postersDir, "$posterHash.jpg"); val tmp = File(postersDir, "$posterHash.jpg.tmp")
            if (posterWriter(tmp)) { if (!tmp.renameTo(target)) { tmp.copyTo(target, overwrite = true); tmp.delete() } } else tmp.delete()
            val files = postersDir.listFiles { f -> f.isFile && f.name.endsWith(".jpg") } ?: return
            if (files.size > MAX_POSTER_FILES) { files.sortBy { it.lastModified() }; for (i in 0 until (files.size - MAX_POSTER_FILES)) files[i].delete() }
        } catch (_: Throwable) {}
    }

    private fun analyzeBitmap(bitmap: Bitmap, explicitMargins: VideoEdgeMargins?, existingEdge: AnimatedArtworkEdgeSample?): Pair<VideoEdgeMargins, AnimatedArtworkEdgeSample?> {
        val safe = (if (bitmap.config == Bitmap.Config.HARDWARE) bitmap.copy(Bitmap.Config.ARGB_8888, false) else bitmap)
            ?: return (explicitMargins ?: VideoEdgeMargins()) to existingEdge
        return try {
            val w = safe.width.coerceAtLeast(1); val h = safe.height.coerceAtLeast(1)
            val pixels = IntArray(w * h); safe.getPixels(pixels, 0, w, 0, 0, w, h)
            val margins = explicitMargins ?: AnimatedArtworkTopBorderDetector.detectUniformVideoEdgeMargins(pixels, w, h)
            margins to (existingEdge ?: sampleEdgesWithMargins(pixels, w, h, margins))
        } catch (_: Throwable) { (explicitMargins ?: VideoEdgeMargins()) to existingEdge } finally { if (safe !== bitmap) safe.recycle() }
    }

    companion object {
        private const val INDEX_VERSION = 2
        const val INDEX_FILE_NAME: String = "metadata_index_v1.json"
        const val POSTERS_DIR_NAME: String = "posters"
        const val MAX_INDEX_ENTRIES: Int = 128
        const val MAX_INDEX_JSON_BYTES: Int = 40 * 1024
        const val MAX_POSTER_FILES: Int = 64
        const val MAX_POSTER_DIM_PX: Int = 540
        const val MAX_RAM_POSTERS: Int = 6
        private val JSON = Json { ignoreUnknownKeys = true; encodeDefaults = false }

        fun shouldPersistToDisk(spec: PluginAnimatedArtworkSpec): Boolean = spec.hasPlayableVideo &&
            (spec.sourceKind == AnimatedArtworkSourceKind.LOCAL_SIDECAR || spec.cacheControl?.trim()?.lowercase(Locale.ROOT).let { it != "no-store" && it != "no_store" })

        internal fun shouldWriteWarmPoster(hasCapturedPoster: Boolean, hasExistingPoster: Boolean, isTrueFirstFrame: Boolean): Boolean =
            hasCapturedPoster && (isTrueFirstFrame || !hasExistingPoster)

        internal fun sanitizeVideoAspectRatio(ratio: Float?): Float? = ratio?.takeIf {
            it.isFinite() && it in PluginAnimatedArtworkSpec.MIN_ASPECT_RATIO..PluginAnimatedArtworkSpec.MAX_ASPECT_RATIO
        }

        fun formatPluginRevisionKey(plugin: InstalledPlugin): String =
            "${plugin.version.orEmpty()}|${plugin.contentSha256.orEmpty()}|${plugin.updatedAtEpochMs}|${plugin.enabled}|${plugin.capabilities.supportsAnimatedArtwork}"

        /** Canonical multi-instance key `"${serverId.value}|${albumId}|${endpoint}|${localHint}"`. */
        fun buildCacheKey(album: Album, songs: List<Song>, prefs: AnimatedArtworkPrefsSnapshot): String =
            "${album.serverId.value}|${album.id}|${(if (prefs.externalSourceEnabled) prefs.sanitizedExternalEndpointUrl else null).orEmpty()}|${deriveLocalHint(album, songs)}"

        internal fun deriveLocalHint(album: Album, songs: List<Song>): String {
            val p = songs.firstOrNull()?.path?.trim().orEmpty()
            return when {
                p.startsWith("content://", true) -> LocalAnimatedArtworkSidecarResolver.parseSafContentUri(p)?.let { LocalAnimatedArtworkSidecarResolver.deriveSafParentDocumentId(it.documentId, it.treeDocumentId) } ?: p
                p.startsWith("/") || p.startsWith("file://", true) -> LocalAnimatedArtworkSidecarResolver.extractLocalParentDir(p)?.absolutePath ?: p
                album.serverId.isLocalFolderId -> album.coverArtId.orEmpty()
                else -> ""
            }
        }

        private fun sha256Hex16(raw: String) = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8)).take(8).joinToString("") { "%02x".format(it) }
        private fun isLocalFilePresent(fileUrl: String) = try { File(URI(fileUrl)).isFile } catch (_: Throwable) { false }
        private fun sampleEdgesWithMargins(pixels: IntArray, w: Int, h: Int, margins: VideoEdgeMargins): AnimatedArtworkEdgeSample {
            if (!margins.hasTrim) return AnimatedArtworkEdgeSampler.sampleEdges(pixels, w, h)
            val yTop = (h * margins.sanitizedTop).toInt().coerceIn(0, (h - 2).coerceAtLeast(0))
            val sliceH = ((h * (1f - margins.sanitizedBottom)).toInt().coerceIn(yTop + 1, h) - yTop).coerceAtLeast(1)
            return AnimatedArtworkEdgeSampler.sampleEdges(pixels.copyOfRange(yTop * w, (yTop + sliceH) * w), w, sliceH)
        }
        internal fun downscaleForPoster(
            src: Bitmap,
            maxDim: Int,
            recycleSourceIfScaled: Boolean = false,
        ): Bitmap {
            val w = src.width.coerceAtLeast(1); val h = src.height.coerceAtLeast(1); val longest = maxOf(w, h)
            if (longest <= maxDim) return src
            val s = maxDim.toFloat() / longest.toFloat()
            val scaled = Bitmap.createScaledBitmap(src, (w * s).toInt().coerceAtLeast(1), (h * s).toInt().coerceAtLeast(1), true)
            if (recycleSourceIfScaled && scaled !== src && !src.isRecycled) src.recycle()
            return scaled
        }
        private fun decodePosterFileDefault(file: File): ImageBitmap? {
            val raw = try { BitmapFactory.decodeFile(file.absolutePath) } catch (_: Throwable) { null } ?: return null
            val bounded = try {
                downscaleForPoster(raw, MAX_POSTER_DIM_PX, recycleSourceIfScaled = true)
            } catch (_: Throwable) {
                if (!raw.isRecycled) raw.recycle()
                return null
            }
            return try {
                bounded.asImageBitmap()
            } catch (_: Throwable) {
                if (!bounded.isRecycled) bounded.recycle()
                null
            }
        }
        private fun encodePosterFileDefault(bitmap: Bitmap, outFile: File): Boolean = try { FileOutputStream(outFile).use { bitmap.compress(Bitmap.CompressFormat.JPEG, 82, it) } } catch (_: Throwable) { false }
        private fun AnimatedArtworkEdgeSample.toDto() = PersistedEdgeSampleDto(
            contentBounds.left, contentBounds.top, contentBounds.right, contentBounds.bottom, topEdgeColor.toArgb(), bottomEdgeColor.toArgb(),
            bottomLeftColor.toArgb(), bottomRightColor.toArgb(), leftEdgeColor.toArgb(), rightEdgeColor.toArgb(), overallMoodColor.toArgb(),
            hasHorizontalHueSplit, isAchromatic, bottomLuminance, topLuminance)
        private fun PersistedEdgeSampleDto.toModel() = AnimatedArtworkEdgeSample(
            ArtworkContentBounds(bL, bT, bR, bB), Color(top), Color(bot), Color(botL), Color(botR), Color(l), Color(r), Color(mood), split, achromatic, botLum, topLum)
    }
}
