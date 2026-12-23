package com.amplayer.navidrome.core.common.diagnostics

/**
 * Low-overhead process-wide bitmask gate for opt-in diagnostics collectors.
 *
 * Reads check a single [activeMask] volatile field so inactive paths incur zero locks,
 * zero allocations, and no continuous frame callbacks or tree traversals.
 */
object DiagnosticsGate {

    const val BIT_NONE: Long = 0L
    const val BIT_UI_STATE: Long = 1L shl 0
    const val BIT_NAVIGATION: Long = 1L shl 1
    const val BIT_VISUAL_CAPTURE: Long = 1L shl 2
    const val BIT_PLAYBACK: Long = 1L shl 3
    const val BIT_NETWORK: Long = 1L shl 4
    const val BIT_PLUGIN_SANDBOX: Long = 1L shl 5
    const val BIT_RENDER_METRICS: Long = 1L shl 6
    const val BIT_AUTOMATION_IPC: Long = 1L shl 7
    const val BIT_ARTWORK_COVER: Long = 1L shl 8
    const val BIT_ARTWORK_FLUID: Long = 1L shl 9
    const val BIT_GLASS_BACKDROP: Long = 1L shl 10
    const val BIT_GESTURE_NAV: Long = 1L shl 11
    const val BIT_PERF_RUNTIME: Long = 1L shl 12

    const val BIT_ALL: Long =
        BIT_UI_STATE or
            BIT_NAVIGATION or
            BIT_VISUAL_CAPTURE or
            BIT_PLAYBACK or
            BIT_NETWORK or
            BIT_PLUGIN_SANDBOX or
            BIT_RENDER_METRICS or
            BIT_AUTOMATION_IPC or
            BIT_ARTWORK_COVER or
            BIT_ARTWORK_FLUID or
            BIT_GLASS_BACKDROP or
            BIT_GESTURE_NAV or
            BIT_PERF_RUNTIME

    @Volatile
    var activeMask: Long = BIT_NONE
        private set

    fun isAnyActive(): Boolean = activeMask != BIT_NONE

    fun isEnabled(bit: Long): Boolean = bit != BIT_NONE && (activeMask and bit) == bit

    fun isAnyEnabled(bits: Long): Boolean = (activeMask and bits) != BIT_NONE

    @Synchronized
    fun enable(bits: Long): Long {
        val updated = activeMask or bits
        activeMask = updated
        return updated
    }

    @Synchronized
    fun disable(bits: Long): Long {
        val updated = activeMask and bits.inv()
        activeMask = updated
        return updated
    }

    @Synchronized
    fun setMask(mask: Long): Long {
        activeMask = mask
        return mask
    }

    @Synchronized
    fun reset() {
        activeMask = BIT_NONE
    }
}
