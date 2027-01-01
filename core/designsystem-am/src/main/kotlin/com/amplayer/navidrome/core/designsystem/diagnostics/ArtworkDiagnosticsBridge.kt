package com.amplayer.navidrome.core.designsystem.diagnostics

import com.amplayer.navidrome.core.common.diagnostics.DiagnosticsGate
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Priority-ordered owner slots for low-frequency active backdrop seed telemetry (`PLAYER > ALBUM > FLUID`).
 */
enum class ActiveBackdropOwner(val priority: Int) {
    FLUID(1),
    ALBUM(2),
    PLAYER(3),
}

/**
 * Immutable snapshot of cover artwork load gating and animated cover availability.
 */
data class CoverArtworkDiagnosticSnapshot(
    val deferColdLoad: Boolean = false,
    val animatedVideoCoverStatus: String = ArtworkDiagnosticsBridge.ANIMATED_VIDEO_COVER_UNAVAILABLE,
    val activeCoverKey: String? = null,
    val activeTier: String = ArtworkDiagnosticsBridge.TIER_UNKNOWN,
    val deferredLoadCount: Long = 0L,
    val updatedMonoNanos: Long = 0L,
)

/**
 * Immutable snapshot of fluid artwork ping-pong crossfade and palette pipeline state.
 */
data class FluidArtworkDiagnosticSnapshot(
    val activeSlot: Int = 0,
    val incomingProgress: Float = 1f,
    val paletteRevision: Long = 0L,
    val seedArgb: Int = 0,
    val pipeline: String = ArtworkDiagnosticsBridge.PIPELINE_UNKNOWN,
    val coverArtId: String? = null,
    val isAchromatic: Boolean = false,
    val updatedMonoNanos: Long = 0L,
)

/**
 * Lock-free diagnostics bridge for cover load deferral and fluid artwork / palette telemetry.
 *
 * Cover methods are gated by [DiagnosticsGate.BIT_ARTWORK_COVER] and fluid/palette `record*`
 * methods by [DiagnosticsGate.BIT_ARTWORK_FLUID] on their first line so inactive paths incur zero
 * overhead. Low-frequency backdrop seed registrations write a single [AtomicReference] only on
 * song/album/palette changes and serve as fallback inside [snapshotFluid] when diagnostics start
 * mid-session or while an animated melt backdrop is active.
 */
object ArtworkDiagnosticsBridge {

    const val ANIMATED_VIDEO_COVER_UNAVAILABLE: String = "unavailable"
    const val TIER_UNKNOWN: String = "unknown"
    const val PIPELINE_UNKNOWN: String = "unknown"
    const val PIPELINE_ANIMATED_MELT_BACKDROP: String = "animated_melt_backdrop"

    private data class ActiveBackdropSeedEntry(
        val owner: ActiveBackdropOwner,
        val token: Any?,
        val coverArtId: String?,
        val seedArgb: Int,
        val pipeline: String,
        val isAchromatic: Boolean,
        val revision: Long,
        val updatedMonoNanos: Long,
    )

    private val deferredLoadCounter = AtomicLong(0L)
    private val paletteRevisionCounter = AtomicLong(0L)
    private val activeBackdropRevisionCounter = AtomicLong(0L)
    private val playerBackdropSlot = AtomicReference<ActiveBackdropSeedEntry?>(null)
    private val albumBackdropSlot = AtomicReference<ActiveBackdropSeedEntry?>(null)
    private val fluidBackdropSlot = AtomicReference<ActiveBackdropSeedEntry?>(null)

    @Volatile
    private var lastDeferColdLoad: Boolean = false

    @Volatile
    private var lastAnimatedVideoCoverStatus: String = ANIMATED_VIDEO_COVER_UNAVAILABLE

    @Volatile
    private var lastActiveCoverKey: String? = null

    @Volatile
    private var lastActiveTier: String = TIER_UNKNOWN

    @Volatile
    private var lastCoverUpdatedMonoNanos: Long = 0L

    @Volatile
    private var lastActiveSlot: Int = 0

    @Volatile
    private var lastIncomingProgress: Float = 1f

    @Volatile
    private var lastSeedArgb: Int = 0

    @Volatile
    private var lastPipeline: String = PIPELINE_UNKNOWN

    @Volatile
    private var lastFluidCoverArtId: String? = null

    @Volatile
    private var lastIsAchromatic: Boolean = false

    @Volatile
    private var lastFluidUpdatedMonoNanos: Long = 0L

    private fun slotFor(owner: ActiveBackdropOwner): AtomicReference<ActiveBackdropSeedEntry?> = when (owner) {
        ActiveBackdropOwner.PLAYER -> playerBackdropSlot
        ActiveBackdropOwner.ALBUM -> albumBackdropSlot
        ActiveBackdropOwner.FLUID -> fluidBackdropSlot
    }

    /**
     * Ultra-lightweight low-frequency registration of the currently visible adaptive backdrop seed.
     * Writes a single [AtomicReference] only when song/album/palette changes (0 per-frame cost).
     */
    fun registerActiveBackdropSeed(
        owner: ActiveBackdropOwner,
        coverArtId: String?,
        seedArgb: Int,
        pipeline: String,
        isAchromatic: Boolean = false,
        token: Any? = null,
        nowMonoNanos: Long = System.nanoTime(),
    ) {
        if (seedArgb == 0) return
        val safePipeline = pipeline.trim().ifEmpty { PIPELINE_UNKNOWN }
        val safeCoverId = coverArtId?.takeIf { it.isNotBlank() }
        val slot = slotFor(owner)
        val prev = slot.get()
        if (prev != null &&
            prev.token === token &&
            prev.seedArgb == seedArgb &&
            prev.pipeline == safePipeline &&
            prev.coverArtId == safeCoverId &&
            prev.isAchromatic == isAchromatic
        ) {
            return
        }
        val rev = if (prev == null || prev.seedArgb != seedArgb || prev.coverArtId != safeCoverId) {
            activeBackdropRevisionCounter.incrementAndGet()
        } else {
            prev.revision
        }
        slot.set(
            ActiveBackdropSeedEntry(
                owner = owner,
                token = token,
                coverArtId = safeCoverId,
                seedArgb = seedArgb,
                pipeline = safePipeline,
                isAchromatic = isAchromatic,
                revision = rev,
                updatedMonoNanos = nowMonoNanos,
            ),
        )
    }

    /** Clears the active backdrop seed slot for [owner] (token-safe when [token] is supplied). */
    fun clearActiveBackdropSeed(
        owner: ActiveBackdropOwner,
        token: Any? = null,
    ) {
        val slot = slotFor(owner)
        if (token == null) {
            slot.set(null)
            return
        }
        val prev = slot.get()
        if (prev != null && prev.token === token) {
            slot.compareAndSet(prev, null)
        }
    }

    /**
     * Records cover artwork load deferral and animated video cover availability state.
     */
    fun recordCoverLoadState(
        deferColdLoad: Boolean,
        coverKey: String? = null,
        tier: String = TIER_UNKNOWN,
        animatedVideoCoverStatus: String = ANIMATED_VIDEO_COVER_UNAVAILABLE,
        nowMonoNanos: Long = System.nanoTime(),
    ) {
        if (!DiagnosticsGate.isEnabled(DiagnosticsGate.BIT_ARTWORK_COVER)) return
        if (deferColdLoad) {
            deferredLoadCounter.incrementAndGet()
        }
        lastDeferColdLoad = deferColdLoad
        lastAnimatedVideoCoverStatus = animatedVideoCoverStatus
        if (coverKey != null) {
            lastActiveCoverKey = coverKey
        }
        lastActiveTier = tier
        lastCoverUpdatedMonoNanos = nowMonoNanos
    }

    /**
     * Records ping-pong artwork slot and crossfade progress state.
     */
    fun recordFluidPingPongState(
        activeSlot: Int,
        incomingProgress: Float,
        pipeline: String? = null,
        coverArtId: String? = null,
        seedArgb: Int? = null,
        nowMonoNanos: Long = System.nanoTime(),
    ) {
        if (!DiagnosticsGate.isEnabled(DiagnosticsGate.BIT_ARTWORK_FLUID)) return
        lastActiveSlot = activeSlot.coerceIn(0, 1)
        lastIncomingProgress = if (incomingProgress.isFinite()) incomingProgress.coerceIn(0f, 1f) else 1f
        if (pipeline != null) {
            lastPipeline = pipeline
        }
        if (coverArtId != null) {
            lastFluidCoverArtId = coverArtId
        }
        if (seedArgb != null) {
            lastSeedArgb = seedArgb
        }
        lastFluidUpdatedMonoNanos = nowMonoNanos
    }

    /**
     * Records active fluid render pipeline and crossfade transition progress.
     */
    fun recordFluidPipelineState(
        pipeline: String,
        incomingProgress: Float,
        seedArgb: Int,
        coverArtId: String? = null,
        activeSlot: Int? = null,
        nowMonoNanos: Long = System.nanoTime(),
    ) {
        if (!DiagnosticsGate.isEnabled(DiagnosticsGate.BIT_ARTWORK_FLUID)) return
        lastPipeline = pipeline
        lastIncomingProgress = if (incomingProgress.isFinite()) incomingProgress.coerceIn(0f, 1f) else 1f
        lastSeedArgb = seedArgb
        if (coverArtId != null) {
            lastFluidCoverArtId = coverArtId
        }
        if (activeSlot != null) {
            lastActiveSlot = activeSlot.coerceIn(0, 1)
        }
        lastFluidUpdatedMonoNanos = nowMonoNanos
    }

    /**
     * Records a completed Now Playing palette extraction and advances `paletteRevision`.
     */
    fun recordPaletteComputed(
        coverArtId: String,
        seedArgb: Int,
        isAchromatic: Boolean = false,
        nowMonoNanos: Long = System.nanoTime(),
    ) {
        if (!DiagnosticsGate.isEnabled(DiagnosticsGate.BIT_ARTWORK_FLUID)) return
        paletteRevisionCounter.incrementAndGet()
        lastFluidCoverArtId = coverArtId
        lastSeedArgb = seedArgb
        lastIsAchromatic = isAchromatic
        lastFluidUpdatedMonoNanos = nowMonoNanos
    }

    fun snapshotCover(): CoverArtworkDiagnosticSnapshot = CoverArtworkDiagnosticSnapshot(
        deferColdLoad = lastDeferColdLoad,
        animatedVideoCoverStatus = lastAnimatedVideoCoverStatus,
        activeCoverKey = lastActiveCoverKey,
        activeTier = lastActiveTier,
        deferredLoadCount = deferredLoadCounter.get(),
        updatedMonoNanos = lastCoverUpdatedMonoNanos,
    )

    fun snapshotFluid(): FluidArtworkDiagnosticSnapshot {
        val gatedRev = paletteRevisionCounter.get()
        val gatedSeed = lastSeedArgb
        val gatedPipeline = lastPipeline
        val gatedCover = lastFluidCoverArtId
        val gatedAchromatic = lastIsAchromatic
        val gatedUpdated = lastFluidUpdatedMonoNanos
        val activeEntry = playerBackdropSlot.get() ?: albumBackdropSlot.get() ?: fluidBackdropSlot.get()
        if (activeEntry != null && (gatedSeed == 0 || activeEntry.updatedMonoNanos > gatedUpdated)) {
            return FluidArtworkDiagnosticSnapshot(
                activeSlot = lastActiveSlot,
                incomingProgress = lastIncomingProgress,
                paletteRevision = maxOf(gatedRev, activeEntry.revision),
                seedArgb = activeEntry.seedArgb,
                pipeline = activeEntry.pipeline,
                coverArtId = activeEntry.coverArtId ?: gatedCover,
                isAchromatic = activeEntry.isAchromatic,
                updatedMonoNanos = maxOf(gatedUpdated, activeEntry.updatedMonoNanos),
            )
        }
        return FluidArtworkDiagnosticSnapshot(
            activeSlot = lastActiveSlot,
            incomingProgress = lastIncomingProgress,
            paletteRevision = if (activeEntry != null) maxOf(gatedRev, activeEntry.revision) else gatedRev,
            seedArgb = gatedSeed,
            pipeline = if (gatedPipeline != PIPELINE_UNKNOWN) gatedPipeline else activeEntry?.pipeline ?: PIPELINE_UNKNOWN,
            coverArtId = gatedCover ?: activeEntry?.coverArtId,
            isAchromatic = gatedAchromatic,
            updatedMonoNanos = gatedUpdated,
        )
    }

    fun reset() {
        deferredLoadCounter.set(0L)
        paletteRevisionCounter.set(0L)
        activeBackdropRevisionCounter.set(0L)
        playerBackdropSlot.set(null)
        albumBackdropSlot.set(null)
        fluidBackdropSlot.set(null)
        lastDeferColdLoad = false
        lastAnimatedVideoCoverStatus = ANIMATED_VIDEO_COVER_UNAVAILABLE
        lastActiveCoverKey = null
        lastActiveTier = TIER_UNKNOWN
        lastCoverUpdatedMonoNanos = 0L
        lastActiveSlot = 0
        lastIncomingProgress = 1f
        lastSeedArgb = 0
        lastPipeline = PIPELINE_UNKNOWN
        lastFluidCoverArtId = null
        lastIsAchromatic = false
        lastFluidUpdatedMonoNanos = 0L
    }
}
