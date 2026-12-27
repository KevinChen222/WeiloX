package com.amplayer.navidrome.core.playback.cache

import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.DrmInitData
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.drm.DrmSessionManager
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.playback.stream.DrmKeySessionMetadataStore
import com.amplayer.navidrome.core.playback.stream.PluginDrmSessionManagerFactory
import com.amplayer.navidrome.core.playback.stream.PluginMediaDrmCallback
import com.amplayer.navidrome.core.playback.stream.drm.DrmSessionDiagnosticTracker
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.source.NoOpPluginDiagnosticLogger
import com.amplayer.navidrome.core.source.PluginDiagnosticLogger
import com.amplayer.navidrome.core.source.PluginDrmConfig
import com.amplayer.navidrome.core.source.PluginDrmLicenseResolver
import com.amplayer.navidrome.core.source.PluginDrmScheme
import com.amplayer.navidrome.core.source.ResolvedStreamMedia
import java.io.Closeable
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient

/**
 * Guarded single-slot next-track `DrmSession` pre-warmer.
 *
 * Guarantees:
 * - Only triggers when the current track enters the near-end handoff window
 *   (`remainingMs <= handoffWindowMs`, default `15_000L` ms) and the next track has an eligible
 *   Widevine/ClearKey [PluginDrmConfig] + `effectiveAllowAdaptivePrewarm == true`.
 * - Strictly holds at most **1** prewarmed `DrmSession` slot at any instant; acquiring a new slot
 *   immediately releases any previous slot first.
 * - Immediately releases the prewarmed slot on queue change, pause, track switch (unless adopted by
 *   the newly active track), server logout/uninstall, or TTL expiry (`defaultTtlMs = 25_000L` ms).
 * - Isolates all `MediaDrm` / license errors so active playback is never blocked or disrupted.
 */
@UnstableApi
internal class NextTrackDrmPrewarmer internal constructor(
    private val driver: DrmPrewarmSessionDriver,
    private val cacheStats: EncryptedSegmentCacheController? = null,
    private val nowMs: () -> Long = { System.currentTimeMillis() },
    private val handoffWindowMs: Long = DEFAULT_HANDOFF_WINDOW_MS,
    private val defaultTtlMs: Long = DEFAULT_TTL_MS,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    private val ownsScope: Boolean = false,
    private val diagnosticsLogger: (String) -> Unit = { message ->
        runCatching { Log.i(TAG, message) }
    },
) : Closeable {

    constructor(
        pluginOkHttpClient: OkHttpClient,
        drmLicenseResolver: PluginDrmLicenseResolver?,
        playbackLooperProvider: () -> Looper?,
        cacheStats: EncryptedSegmentCacheController? = null,
        diagnosticLogger: PluginDiagnosticLogger = NoOpPluginDiagnosticLogger,
    ) : this(
        driver = Media3DrmPrewarmSessionDriver(
            pluginOkHttpClient = pluginOkHttpClient,
            drmLicenseResolver = drmLicenseResolver,
            playbackLooperProvider = playbackLooperProvider,
            diagnosticLogger = diagnosticLogger,
        ),
        cacheStats = cacheStats,
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
        ownsScope = true,
    )

    data class SlotKey(
        val serverId: ServerId,
        val songId: String,
        val qualityTier: AudioQualityTier,
        val scheme: PluginDrmScheme,
    )

    internal interface PrewarmedDrmHandle {
        val drmSessionManager: DrmSessionManager?
        val drmCallback: PluginMediaDrmCallback?
        val metadataStore: DrmKeySessionMetadataStore?
        val diagnosticTracker: DrmSessionDiagnosticTracker?

        /**
         * Marks the manager as adopted by active playback and returns an idempotent callback to
         * immediately drop the prewarmer's own preacquire reference when playback releases early.
         */
        fun onAdoptedByPlayback(): () -> Unit

        /** Fully cancels in-flight license requests and releases the underlying MediaDrm session. */
        fun release()
    }

    internal fun interface DrmPrewarmSessionDriver {
        fun acquire(
            request: PlaybackStreamRequest,
            drmConfig: PluginDrmConfig,
            psshBytes: ByteArray?,
        ): PrewarmedDrmHandle?
    }

    private data class ActiveSlot(
        val key: SlotKey,
        val handle: PrewarmedDrmHandle,
        val expiresAtMs: Long,
        val expiryJob: Job,
    )

    private val lock = Any()
    private var activeSlot: ActiveSlot? = null

    /** Returns `true` when [remainingMs] falls inside the guarded near-end handoff window. */
    fun isWithinHandoffWindow(remainingMs: Long?): Boolean =
        remainingMs != null && remainingMs in 0L..handoffWindowMs

    /** Returns the currently held prewarmed slot key, or `null` if idle or expired. */
    fun activeSlotKey(): SlotKey? {
        val expiredHandle: PrewarmedDrmHandle?
        val key: SlotKey?
        synchronized(lock) {
            val current = activeSlot
            if (current != null && nowMs() >= current.expiresAtMs) {
                current.expiryJob.cancel()
                activeSlot = null
                expiredHandle = current.handle
                key = null
            } else {
                expiredHandle = null
                key = current?.key
            }
        }
        if (expiredHandle != null) {
            releaseHandleSafely(expiredHandle, "ttl_expired_read")
        }
        return key
    }

    /**
     * Attempts to pre-acquire a single guarded `DrmSession` for [request] when [remainingMs] is
     * within [handoffWindowMs] and [resolved] is eligible.
     *
     * @return `true` if a prewarmed slot is active for this target after the call.
     */
    fun prewarmIfEligible(
        request: PlaybackStreamRequest,
        resolved: ResolvedStreamMedia,
        remainingMs: Long?,
        psshBytes: ByteArray? = null,
    ): Boolean {
        val drmConfig = resolved.drm ?: return false
        if (!resolved.effectiveAllowAdaptivePrewarm || !isWithinHandoffWindow(remainingMs)) {
            return false
        }
        val targetKey = SlotKey(
            serverId = request.serverId,
            songId = request.songId,
            qualityTier = request.effectiveQualityTier,
            scheme = drmConfig.scheme,
        )
        val now = nowMs()
        val existingToRelease: PrewarmedDrmHandle?
        synchronized(lock) {
            val current = activeSlot
            if (current != null && current.key == targetKey && now < current.expiresAtMs) {
                return true
            }
            existingToRelease = current?.let {
                it.expiryJob.cancel()
                activeSlot = null
                it.handle
            }
        }
        if (existingToRelease != null) {
            releaseHandleSafely(existingToRelease, "replaced_by_new_target")
        }

        val acquired = runCatching { driver.acquire(request, drmConfig, psshBytes) }.getOrNull()
            ?: return false
        val effectiveTtlMs = minOf(
            defaultTtlMs,
            resolved.expiresAtMs?.let { (it - now).coerceAtLeast(1_000L) } ?: defaultTtlMs,
        )
        val expiresAtMs = now + effectiveTtlMs
        val expiryJob = scope.launch {
            delay(effectiveTtlMs)
            releaseIfMatching(targetKey, "ttl_expired")
        }

        var superseded: PrewarmedDrmHandle? = null
        synchronized(lock) {
            val raced = activeSlot
            if (raced != null) {
                raced.expiryJob.cancel()
                superseded = raced.handle
            }
            activeSlot = ActiveSlot(
                key = targetKey,
                handle = acquired,
                expiresAtMs = expiresAtMs,
                expiryJob = expiryJob,
            )
        }
        if (superseded != null) {
            releaseHandleSafely(superseded!!, "superseded")
        }
        cacheStats?.recordDrmPrewarmSuccess()
        diagnosticsLogger("drm_prewarm_acquired scheme=${drmConfig.scheme.wireKey} ttlMs=$effectiveTtlMs")
        return true
    }

    /**
     * Claims and removes the prewarmed `DrmSession` handle for immediate playback adoption when
     * `(serverId, songId, qualityTier, drmConfig.scheme)` matches and the slot is unexpired.
     */
    fun claimForPlayback(
        request: PlaybackStreamRequest,
        drmConfig: PluginDrmConfig,
    ): PrewarmedDrmHandle? {
        val targetKey = SlotKey(
            serverId = request.serverId,
            songId = request.songId,
            qualityTier = request.effectiveQualityTier,
            scheme = drmConfig.scheme,
        )
        val now = nowMs()
        val claimed: PrewarmedDrmHandle?
        val expired: PrewarmedDrmHandle?
        synchronized(lock) {
            val current = activeSlot
            if (current == null) {
                claimed = null
                expired = null
            } else if (now >= current.expiresAtMs) {
                current.expiryJob.cancel()
                activeSlot = null
                claimed = null
                expired = current.handle
            } else if (current.key == targetKey) {
                current.expiryJob.cancel()
                activeSlot = null
                claimed = current.handle
                expired = null
            } else {
                claimed = null
                expired = null
            }
        }
        if (expired != null) {
            releaseHandleSafely(expired, "ttl_expired_on_claim")
        }
        return claimed
    }

    /**
     * Releases any active prewarmed slot unless it matches [preserveSong] (used during track
     * handoff so transitioning into the prewarmed track doesn't race and destroy its session before
     * `PluginAdaptiveMediaSource` claims it).
     */
    fun releaseUnlessMatching(
        preserveServerId: ServerId?,
        preserveSongId: String?,
        reason: String,
    ) {
        val toRelease: PrewarmedDrmHandle?
        synchronized(lock) {
            val current = activeSlot
            if (current == null) {
                toRelease = null
            } else if (
                preserveServerId != null &&
                !preserveSongId.isNullOrBlank() &&
                current.key.serverId == preserveServerId &&
                current.key.songId == preserveSongId
            ) {
                toRelease = null
            } else {
                current.expiryJob.cancel()
                activeSlot = null
                toRelease = current.handle
            }
        }
        if (toRelease != null) {
            releaseHandleSafely(toRelease, reason)
        }
    }

    /** Immediately releases the prewarmed DRM slot if it belongs to [serverId]. */
    fun releaseForServer(serverId: ServerId, reason: String = "server_cleanup") {
        val toRelease: PrewarmedDrmHandle?
        synchronized(lock) {
            val current = activeSlot
            if (current != null && current.key.serverId == serverId) {
                current.expiryJob.cancel()
                activeSlot = null
                toRelease = current.handle
            } else {
                toRelease = null
            }
        }
        if (toRelease != null) {
            releaseHandleSafely(toRelease, reason)
        }
    }

    /** Immediately releases any active prewarmed DRM slot. */
    fun release(reason: String = "canceled") {
        val toRelease: PrewarmedDrmHandle?
        synchronized(lock) {
            val current = activeSlot
            if (current != null) {
                current.expiryJob.cancel()
                activeSlot = null
                toRelease = current.handle
            } else {
                toRelease = null
            }
        }
        if (toRelease != null) {
            releaseHandleSafely(toRelease, reason)
        }
    }

    override fun close() {
        release("closed")
        if (ownsScope) {
            scope.cancel()
        }
    }

    private fun releaseIfMatching(key: SlotKey, reason: String) {
        val toRelease: PrewarmedDrmHandle?
        synchronized(lock) {
            val current = activeSlot
            if (current != null && current.key == key) {
                current.expiryJob.cancel()
                activeSlot = null
                toRelease = current.handle
            } else {
                toRelease = null
            }
        }
        if (toRelease != null) {
            releaseHandleSafely(toRelease, reason)
        }
    }

    private fun releaseHandleSafely(handle: PrewarmedDrmHandle, reason: String) {
        runCatching { handle.release() }
        cacheStats?.recordDrmPrewarmRelease()
        diagnosticsLogger("drm_prewarm_released reason=$reason")
    }

    private class Media3DrmPrewarmSessionDriver(
        private val pluginOkHttpClient: OkHttpClient,
        private val drmLicenseResolver: PluginDrmLicenseResolver?,
        private val playbackLooperProvider: () -> Looper?,
        private val diagnosticLogger: PluginDiagnosticLogger,
    ) : DrmPrewarmSessionDriver {
        override fun acquire(
            request: PlaybackStreamRequest,
            drmConfig: PluginDrmConfig,
            psshBytes: ByteArray?,
        ): PrewarmedDrmHandle? {
            if (drmConfig.scheme != PluginDrmScheme.WIDEVINE) return null
            val initBytes = psshBytes?.takeIf { it.isNotEmpty() } ?: return null
            val looper = playbackLooperProvider() ?: return null
            val metadataStore = DrmKeySessionMetadataStore()
            val tracker = DrmSessionDiagnosticTracker(
                serverId = request.serverId,
                scheme = drmConfig.scheme,
                diagnosticLogger = diagnosticLogger,
            )
            val callback = PluginMediaDrmCallback(
                serverId = request.serverId,
                drmConfig = drmConfig,
                pluginOkHttpClient = pluginOkHttpClient,
                drmLicenseResolver = drmLicenseResolver,
                metadataStore = metadataStore,
                diagnosticLogger = diagnosticLogger,
                diagnosticTracker = tracker,
            )
            val manager = PluginDrmSessionManagerFactory.create(
                drmConfig = drmConfig,
                callback = callback,
                metadataStore = metadataStore,
                diagnosticTracker = tracker,
            )
            val format = Format.Builder()
                .setSampleMimeType(MimeTypes.AUDIO_AAC)
                .setDrmInitData(
                    DrmInitData(
                        DrmInitData.SchemeData(
                            C.WIDEVINE_UUID,
                            MimeTypes.VIDEO_MP4,
                            initBytes,
                        ),
                    ),
                )
                .build()
            val handler = Handler(looper)
            val released = AtomicBoolean(false)
            val adopted = AtomicBoolean(false)
            val adoptionRefReleased = AtomicBoolean(false)
            var preacquireRef: DrmSessionManager.DrmSessionReference? = null

            fun releaseAdoptionRefOnLooper() {
                if (!adoptionRefReleased.compareAndSet(false, true)) return
                handler.post {
                    runCatching { preacquireRef?.release() }
                    preacquireRef = null
                    runCatching { manager.release() }
                }
            }

            handler.post {
                if (released.get()) return@post
                runCatching {
                    manager.setPlayer(looper, PlayerId.UNSET)
                    manager.prepare()
                    preacquireRef = manager.preacquireSession(/* eventDispatcher = */ null, format)
                }.onFailure {
                    released.set(true)
                    runCatching { callback.cancel() }
                    runCatching { manager.release() }
                }
            }

            return object : PrewarmedDrmHandle {
                override val drmSessionManager: DrmSessionManager = manager
                override val drmCallback: PluginMediaDrmCallback = callback
                override val metadataStore: DrmKeySessionMetadataStore = metadataStore
                override val diagnosticTracker: DrmSessionDiagnosticTracker = tracker

                override fun onAdoptedByPlayback(): () -> Unit {
                    if (adopted.compareAndSet(false, true)) {
                        handler.postDelayed(::releaseAdoptionRefOnLooper, ADOPTION_REF_RELEASE_DELAY_MS)
                    }
                    return ::releaseAdoptionRefOnLooper
                }

                override fun release() {
                    if (!released.compareAndSet(false, true)) return
                    if (adopted.get()) {
                        releaseAdoptionRefOnLooper()
                        return
                    }
                    runCatching { callback.cancel() }
                    handler.post {
                        runCatching { preacquireRef?.release() }
                        preacquireRef = null
                        runCatching { manager.release() }
                        metadataStore.clear()
                        tracker.clearPendingProvisionFailure()
                    }
                }
            }
        }
    }

    companion object {
        private const val TAG: String = "NextTrackDrmPrewarmer"
        const val DEFAULT_HANDOFF_WINDOW_MS: Long = 15_000L
        const val DEFAULT_TTL_MS: Long = 25_000L
        private const val ADOPTION_REF_RELEASE_DELAY_MS: Long = 2_000L
    }
}
