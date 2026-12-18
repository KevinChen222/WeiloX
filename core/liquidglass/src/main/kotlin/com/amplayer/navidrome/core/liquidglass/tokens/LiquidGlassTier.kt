package com.amplayer.navidrome.core.liquidglass.tokens

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.staticCompositionLocalOf

/**
 * Glass rendering tier preference.
 *
 * Enum entry names (`BALANCED_HAZE`, `ULTRA_LIQUID_GLASS`, `FEATHER_STATIC`) are preserved for
 * backward compatibility with persisted user settings and backup payloads.
 */
@Immutable
enum class LiquidGlassTier {
    BALANCED_HAZE,
    ULTRA_LIQUID_GLASS,
    FEATHER_STATIC;

    /** Collapses legacy tier names onto the two rendering styles supported by the tuned pipeline. */
    fun normalizedMode(): LiquidGlassTier = when (this) {
        ULTRA_LIQUID_GLASS -> ULTRA_LIQUID_GLASS
        BALANCED_HAZE, FEATHER_STATIC -> BALANCED_HAZE
    }

    /** `true` when this tier renders the tinted (denser, higher-roll-off) glass style. */
    fun isTintedStyle(): Boolean = normalizedMode() == BALANCED_HAZE

    companion object {
        val Default: LiquidGlassTier = ULTRA_LIQUID_GLASS

        /** Maps a persisted enum name back to the current tier model, tolerating legacy names. */
        fun fromPersistedName(name: String?): LiquidGlassTier = when (name) {
            ULTRA_LIQUID_GLASS.name -> ULTRA_LIQUID_GLASS
            BALANCED_HAZE.name, FEATHER_STATIC.name -> BALANCED_HAZE
            else -> Default
        }
    }
}

/**
 * Concrete rendering backend resolved for a single Liquid Glass surface frame.
 */
@Immutable
enum class ResolvedGlassEngine {
    LIQUID_GLASS_BACKDROP,
    FEATHER_STATIC,
}

/**
 * Pure Kotlin decision function determining which Liquid Glass backend executes on the current
 * frame. Resolves to live optical [ResolvedGlassEngine.LIQUID_GLASS_BACKDROP] whenever a backdrop
 * is attached, blur is enabled, and the device runs Android 13 (API 33)+ — never flashing opaque
 * static surfaces during drags or transitions.
 */
fun resolveGlassEngine(
    tier: LiquidGlassTier = LiquidGlassTier.ULTRA_LIQUID_GLASS,
    sdkInt: Int,
    blurEnabled: Boolean = true,
    hasBackdrop: Boolean,
): ResolvedGlassEngine {
    if (hasBackdrop && blurEnabled && sdkInt >= ANDROID_13_API) {
        return ResolvedGlassEngine.LIQUID_GLASS_BACKDROP
    }
    return ResolvedGlassEngine.FEATHER_STATIC
}

val LocalLiquidGlassTier: ProvidableCompositionLocal<LiquidGlassTier> =
    staticCompositionLocalOf { LiquidGlassTier.ULTRA_LIQUID_GLASS }

private const val ANDROID_13_API: Int = 33
