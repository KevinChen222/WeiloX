package com.amplayer.navidrome.core.designsystem.fluid

/**
 * Decides whether `AgslFluidCanvas` should maintain a full-resolution `Offscreen` `GraphicsLayer`
 * frame cache to avoid re-executing the 60fps AGSL fluid shader on odd 90Hz/120Hz frames (e.g.
 * during 120Hz karaoke word sweep, lyrics waves, seekbar updates, or controls fades):
 * - Returns `false` when collapsed (`!isExpanded`) or backgrounded (`!isLifecycleStarted`) so zero
 *   offscreen VRAM is retained off-screen.
 * - Returns `false` on standard `<= 65Hz` displays outside explicit high-refresh bursts so 60Hz
 *   playback stays zero-offscreen-layer.
 * - Returns `true` on high-refresh displays (`> 65Hz`) throughout active expanded playback (or
 *   during explicit bursts), eliminating both duplicate odd-frame shader work and per-line
 *   offscreen texture allocate/release churn.
 */
internal fun shouldCacheFluidOffscreenFrame(
    isExpanded: Boolean,
    isPlaying: Boolean,
    isLifecycleStarted: Boolean,
    displayRefreshRateHz: Float,
    cacheFramesAcrossHighRefresh: Boolean,
): Boolean {
    if (!isExpanded || !isLifecycleStarted) return false
    if (cacheFramesAcrossHighRefresh) return true
    return isPlaying && displayRefreshRateHz.isFinite() && displayRefreshRateHz > 65f
}

internal class AgslFluidOffscreenCacheState {
    private var initialized: Boolean = false
    private var lastTimeBits: Int = 0
    private var lastCrossfadeBits: Int = 0
    private var lastWidthPx: Int = 0
    private var lastHeightPx: Int = 0
    private var lastSourceSignature: Int = 0
    private var lastRecordedLayer: Any? = null

    fun needsUpdate(
        timeBits: Int,
        crossfadeBits: Int,
        widthPx: Int,
        heightPx: Int,
        sourceSignature: Int,
        layerIdentity: Any? = null,
    ): Boolean = !initialized ||
        lastRecordedLayer !== layerIdentity ||
        lastTimeBits != timeBits ||
        lastCrossfadeBits != crossfadeBits ||
        lastWidthPx != widthPx ||
        lastHeightPx != heightPx ||
        lastSourceSignature != sourceSignature

    fun markUpdated(
        timeBits: Int,
        crossfadeBits: Int,
        widthPx: Int,
        heightPx: Int,
        sourceSignature: Int,
        layerIdentity: Any? = null,
    ) {
        initialized = true
        lastTimeBits = timeBits
        lastCrossfadeBits = crossfadeBits
        lastWidthPx = widthPx
        lastHeightPx = heightPx
        lastSourceSignature = sourceSignature
        lastRecordedLayer = layerIdentity
    }

    fun invalidate() {
        initialized = false
        lastRecordedLayer = null
    }
}
