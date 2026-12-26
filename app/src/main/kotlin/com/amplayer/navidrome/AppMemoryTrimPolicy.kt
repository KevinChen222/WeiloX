package com.amplayer.navidrome

import android.content.ComponentCallbacks2
import coil3.memory.MemoryCache

internal enum class CoilMemoryCacheTrimAction {
    NONE,
    TRIM_TO_HALF,
    CLEAR,
}

internal data class AppMemoryTrimPlan(
    val shouldHandle: Boolean,
    val coilCacheAction: CoilMemoryCacheTrimAction,
    val trimArtworkCaches: Boolean,
    val clearAdaptivePrefetch: Boolean,
    val aggressiveDiagnosticsTrim: Boolean,
    val keepActivePlugin: Boolean,
)

/**
 * Pure tiered memory-trim policy for [AmPlayerApp.onTrimMemory] and [AmPlayerApp.onLowMemory].
 *
 * Preserves decoded covers across routine `TRIM_MEMORY_UI_HIDDEN (20)` events (screen lock, app
 * switch, share sheets), halves Coil's memory cache under moderate pressure (`RUNNING_LOW` and
 * `BACKGROUND`) so evicted entries demote into `WeakMemoryCache` rather than wiping live bitmaps,
 * and reserves full cache clears for `RUNNING_CRITICAL`, `MODERATE`, `COMPLETE`, and `onLowMemory`.
 */
internal object AppMemoryTrimPolicy {

    @Suppress("DEPRECATION")
    fun planForTrimLevel(level: Int): AppMemoryTrimPlan {
        val isCriticalOrSevereBackground =
            level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
                level >= ComponentCallbacks2.TRIM_MEMORY_MODERATE
        val isUiHidden = level == ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN
        val isRunningLow = level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW
        val isBackground = level > ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN &&
            level < ComponentCallbacks2.TRIM_MEMORY_MODERATE
        if (!isCriticalOrSevereBackground && !isUiHidden && !isRunningLow && !isBackground) {
            return AppMemoryTrimPlan(
                shouldHandle = false,
                coilCacheAction = CoilMemoryCacheTrimAction.NONE,
                trimArtworkCaches = false,
                clearAdaptivePrefetch = false,
                aggressiveDiagnosticsTrim = false,
                keepActivePlugin = true,
            )
        }
        val coilAction = when {
            isCriticalOrSevereBackground -> CoilMemoryCacheTrimAction.CLEAR
            isUiHidden -> CoilMemoryCacheTrimAction.NONE
            else -> CoilMemoryCacheTrimAction.TRIM_TO_HALF
        }
        val aggressiveTrim = isCriticalOrSevereBackground || isUiHidden || isBackground
        return AppMemoryTrimPlan(
            shouldHandle = true,
            coilCacheAction = coilAction,
            trimArtworkCaches = true,
            clearAdaptivePrefetch = true,
            aggressiveDiagnosticsTrim = aggressiveTrim,
            keepActivePlugin = !aggressiveTrim,
        )
    }

    fun planForLowMemory(): AppMemoryTrimPlan = AppMemoryTrimPlan(
        shouldHandle = true,
        coilCacheAction = CoilMemoryCacheTrimAction.CLEAR,
        trimArtworkCaches = true,
        clearAdaptivePrefetch = true,
        aggressiveDiagnosticsTrim = true,
        keepActivePlugin = false,
    )

    fun applyToCoilMemoryCache(memoryCache: MemoryCache?, action: CoilMemoryCacheTrimAction) {
        val cache = memoryCache ?: return
        when (action) {
            CoilMemoryCacheTrimAction.NONE -> Unit
            CoilMemoryCacheTrimAction.TRIM_TO_HALF -> cache.trimToSize((cache.size / 2L).coerceAtLeast(0L))
            CoilMemoryCacheTrimAction.CLEAR -> cache.clear()
        }
    }
}
