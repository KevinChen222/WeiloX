package com.amplayer.navidrome.core.liquidglass.optics

/**
 * Tracks whether a [FreezableLayerBackdropNode] offscreen pass is currently recording its
 * offscreen [androidx.compose.ui.graphics.layer.GraphicsLayer], and whether any live hardware
 * `TextureView` stage is mounted inside the hierarchy (requiring two-pass recording so live
 * playback renders on the main screen while the offscreen backdrop records a static fallback free
 * of HWUI dirty-flag propagation).
 */
object BackdropLayerRecordingScope {
    var isRecording: Boolean = false
        internal set

    @Volatile
    private var mountedLiveTextureStageCount: Int = 0

    val hasMountedLiveTextureStage: Boolean
        get() = mountedLiveTextureStageCount > 0

    fun registerLiveTextureStage() {
        mountedLiveTextureStageCount += 1
    }

    fun unregisterLiveTextureStage() {
        mountedLiveTextureStageCount = (mountedLiveTextureStageCount - 1).coerceAtLeast(0)
    }

    internal inline fun <T> withRecording(block: () -> T): T {
        val previous = isRecording
        isRecording = true
        return try {
            block()
        } finally {
            isRecording = previous
        }
    }
}
