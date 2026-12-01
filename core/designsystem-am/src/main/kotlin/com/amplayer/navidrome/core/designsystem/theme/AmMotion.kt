package com.amplayer.navidrome.core.designsystem.theme

import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.spring
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import com.amplayer.navidrome.core.jelly.JellyTimeScale

/**
 * Centralized iOS 26 motion physics tokens for Apple Music surfaces, sheets, navigation transitions,
 * and tactile controls. Tuned to be gracefully unhurried with crisp settling and zero jitter.
 */
@Immutable
object AmMotion {
    /** Full-screen Now Playing sheet expansion spring. */
    val SheetExpandSpring: SpringSpec<Float> = spring(
        dampingRatio = 0.88f,
        stiffness = 225f,
    )

    /** Full-screen Now Playing sheet collapse spring. */
    val SheetCollapseSpring: SpringSpec<Float> = spring(
        dampingRatio = 0.92f,
        stiffness = 250f,
    )

    /**
     * Calibrated Now Playing sheet expansion spring: poised, unhurried glide at full display
     * refresh rate (`dampingRatio = 0.96f`, `stiffness = 105f`, `visibilityThreshold = 0.0005f`)
     * for silky deceleration without sluggishness or visible settle snap.
     */
    val MeiloXSheetExpandSpring: SpringSpec<Float> = spring(
        dampingRatio = 0.96f,
        stiffness = 105f,
        visibilityThreshold = 0.0005f,
    )

    /**
     * Calibrated Now Playing sheet collapse/release spring (`dampingRatio = 0.94f`,
     * `stiffness = 105f`, `visibilityThreshold = 0.0005f`) so dismissing back into MiniPlayer or
     * navigating via Go-To glides down gracefully.
     */
    val MeiloXSheetCollapseSpring: SpringSpec<Float> = spring(
        dampingRatio = 0.94f,
        stiffness = 105f,
        visibilityThreshold = 0.0005f,
    )

    /** iOS horizontal parallax navigation push/pop spring for album, artist, and detail routes. */
    val PagePushSpring: SpringSpec<Float> = spring(
        dampingRatio = 0.94f,
        stiffness = 155f,
    )

    /** Matching [IntOffset] spring for Compose slide navigation transitions. */
    val PagePushOffsetSpring: SpringSpec<IntOffset> = spring(
        dampingRatio = 0.94f,
        stiffness = 155f,
    )

    /** Liquid Glass bottom tab lens glide & drag-release snap spring. */
    val TabLensSpring: SpringSpec<Float> = spring(
        dampingRatio = 0.80f,
        stiffness = 140f,
    )

    /** Long-press frosted glass context menu presentation spring. */
    val ContextMenuSpring: SpringSpec<Float> = spring(
        dampingRatio = 1.08f,
        stiffness = 220f,
    )

    /** Long-press frosted glass context menu dismiss spring. */
    val ContextMenuDismissSpring: SpringSpec<Float> = spring(
        dampingRatio = 0.92f,
        stiffness = 200f,
    )

    /** Now Playing hero artwork expansion spring when playback starts/resumes. */
    val ArtworkBreathPlaySpring: SpringSpec<Float> = spring(
        dampingRatio = 0.72f,
        stiffness = 130f,
    )

    /** Now Playing hero artwork retraction spring when playback pauses. */
    val ArtworkBreathPauseSpring: SpringSpec<Float> = spring(
        dampingRatio = 0.88f,
        stiffness = 155f,
    )

    /** Micro-interaction tactile press/release spring for pills, buttons, and cards. */
    val TactilePressSpring: SpringSpec<Float> = spring(
        dampingRatio = 0.80f,
        stiffness = 230f,
    )

    /** Smooth Dp spring for segmented control thumb and chrome bar height transitions. */
    val LayoutDpSpring: SpringSpec<Dp> = spring(
        dampingRatio = 0.86f,
        stiffness = 165f,
    )

    /** Soft alpha/opacity settle spring for pinned glass bars and chrome crossfades. */
    val SoftFadeSpring: SpringSpec<Float> = spring(
        dampingRatio = 0.96f,
        stiffness = 180f,
    )
}

/**
 * Live-tunable per-scene spring physics configuration shared between production Apple Music UI and
 * isolated Debug Motion Lab harnesses via [LocalAmMotionConfig].
 *
 * [slowMotionFactor] (`0.25f` = 4x slow-mo, `0.5f` = 2x slow-mo, `1.0f` = real time) scales
 * natural frequency linearly by scaling stiffness by `factor * factor` (`k' = k * f^2`),
 * stretching animation time cleanly by `1 / f` while preserving every spring's damping ratio.
 */
@Immutable
data class AmMotionConfig(
    val slowMotionFactor: Float = 1.0f,
    val sheetExpandStiffness: Float = 225f,
    val sheetExpandDamping: Float = 0.88f,
    val sheetCollapseStiffness: Float = 250f,
    val sheetCollapseDamping: Float = 0.92f,
    val pagePushStiffness: Float = 155f,
    val pagePushDamping: Float = 0.94f,
    val tabLensStiffness: Float = 140f,
    val tabLensDamping: Float = 0.80f,
    val contextMenuStiffness: Float = 220f,
    val contextMenuDamping: Float = 1.08f,
    val contextMenuDismissStiffness: Float = 200f,
    val contextMenuDismissDamping: Float = 0.92f,
    val artworkBreathPlayStiffness: Float = 130f,
    val artworkBreathPlayDamping: Float = 0.72f,
    val artworkBreathPauseStiffness: Float = 155f,
    val artworkBreathPauseDamping: Float = 0.88f,
    val tactilePressStiffness: Float = 230f,
    val tactilePressDamping: Float = 0.80f,
    val layoutDpStiffness: Float = 165f,
    val layoutDpDamping: Float = 0.86f,
    val softFadeStiffness: Float = 180f,
    val softFadeDamping: Float = 0.96f,
) {
    /**
     * Applies [slowMotionFactor] to [baseStiffness] via `k' = k * factor^2`, clamped safely so
     * Compose `spring()` invariants (`stiffness > 0`) always hold. Delegates to [JellyTimeScale].
     */
    fun effectiveStiffness(baseStiffness: Float): Float = JellyTimeScale.effectiveSpringStiffness(
        baseStiffness = baseStiffness,
        timeScale = slowMotionFactor,
        maxScale = MAX_SLOW_MOTION_FACTOR,
    )

    private fun safeDamping(dampingRatio: Float): Float =
        JellyTimeScale.clampDampingRatio(dampingRatio, fallback = 0.85f)

    fun sheetExpandSpring(): SpringSpec<Float> = spring(
        dampingRatio = safeDamping(sheetExpandDamping),
        stiffness = effectiveStiffness(sheetExpandStiffness),
    )

    fun sheetCollapseSpring(): SpringSpec<Float> = spring(
        dampingRatio = safeDamping(sheetCollapseDamping),
        stiffness = effectiveStiffness(sheetCollapseStiffness),
    )

    /**
     * Returns the calibrated graceful Now Playing expand spring (`stiffness = 105f, damping = 0.96f`,
     * `visibilityThreshold = 0.0005f`), honoring [slowMotionFactor] and custom Motion Lab overrides.
     */
    fun meiloXSheetExpandSpring(): SpringSpec<Float> {
        val usingLabOverride = sheetExpandStiffness != Default.sheetExpandStiffness ||
            sheetExpandDamping != Default.sheetExpandDamping
        val threshold = AmMotion.MeiloXSheetExpandSpring.visibilityThreshold ?: 0.0005f
        return if (usingLabOverride) {
            spring(
                dampingRatio = safeDamping(sheetExpandDamping),
                stiffness = effectiveStiffness(sheetExpandStiffness),
                visibilityThreshold = threshold,
            )
        } else {
            spring(
                dampingRatio = AmMotion.MeiloXSheetExpandSpring.dampingRatio,
                stiffness = effectiveStiffness(AmMotion.MeiloXSheetExpandSpring.stiffness),
                visibilityThreshold = threshold,
            )
        }
    }

    /**
     * Returns the calibrated graceful Now Playing collapse spring (`stiffness = 105f, damping = 0.94f`,
     * `visibilityThreshold = 0.0005f`), honoring [slowMotionFactor] and custom Motion Lab overrides.
     */
    fun meiloXSheetCollapseSpring(): SpringSpec<Float> {
        val usingLabOverride = sheetCollapseStiffness != Default.sheetCollapseStiffness ||
            sheetCollapseDamping != Default.sheetCollapseDamping
        val threshold = AmMotion.MeiloXSheetCollapseSpring.visibilityThreshold ?: 0.0005f
        return if (usingLabOverride) {
            spring(
                dampingRatio = safeDamping(sheetCollapseDamping),
                stiffness = effectiveStiffness(sheetCollapseStiffness),
                visibilityThreshold = threshold,
            )
        } else {
            spring(
                dampingRatio = AmMotion.MeiloXSheetCollapseSpring.dampingRatio,
                stiffness = effectiveStiffness(AmMotion.MeiloXSheetCollapseSpring.stiffness),
                visibilityThreshold = threshold,
            )
        }
    }

    fun pagePushSpring(): SpringSpec<Float> = spring(
        dampingRatio = safeDamping(pagePushDamping),
        stiffness = effectiveStiffness(pagePushStiffness),
    )

    fun pagePushOffsetSpring(): SpringSpec<IntOffset> = spring(
        dampingRatio = safeDamping(pagePushDamping),
        stiffness = effectiveStiffness(pagePushStiffness),
    )

    fun tabLensSpring(): SpringSpec<Float> = spring(
        dampingRatio = safeDamping(tabLensDamping),
        stiffness = effectiveStiffness(tabLensStiffness),
    )

    fun contextMenuSpring(): SpringSpec<Float> = spring(
        dampingRatio = safeDamping(contextMenuDamping),
        stiffness = effectiveStiffness(contextMenuStiffness),
    )

    fun contextMenuDismissSpring(): SpringSpec<Float> = spring(
        dampingRatio = safeDamping(contextMenuDismissDamping),
        stiffness = effectiveStiffness(contextMenuDismissStiffness),
    )

    fun artworkBreathPlaySpring(): SpringSpec<Float> = spring(
        dampingRatio = safeDamping(artworkBreathPlayDamping),
        stiffness = effectiveStiffness(artworkBreathPlayStiffness),
    )

    fun artworkBreathPauseSpring(): SpringSpec<Float> = spring(
        dampingRatio = safeDamping(artworkBreathPauseDamping),
        stiffness = effectiveStiffness(artworkBreathPauseStiffness),
    )

    fun tactilePressSpring(): SpringSpec<Float> = spring(
        dampingRatio = safeDamping(tactilePressDamping),
        stiffness = effectiveStiffness(tactilePressStiffness),
    )

    fun layoutDpSpring(): SpringSpec<Dp> = spring(
        dampingRatio = safeDamping(layoutDpDamping),
        stiffness = effectiveStiffness(layoutDpStiffness),
    )

    fun softFadeSpring(): SpringSpec<Float> = spring(
        dampingRatio = safeDamping(softFadeDamping),
        stiffness = effectiveStiffness(softFadeStiffness),
    )

    companion object {
        const val MIN_SLOW_MOTION_FACTOR: Float = JellyTimeScale.MIN_TIME_SCALE
        const val MAX_SLOW_MOTION_FACTOR: Float = 2.0f

        val Default: AmMotionConfig = AmMotionConfig()
    }
}

/**
 * CompositionLocal providing the active [AmMotionConfig] so production components and isolated
 * Motion Lab sandboxes share identical physics with zero business coupling.
 */
val LocalAmMotionConfig: ProvidableCompositionLocal<AmMotionConfig> =
    compositionLocalOf { AmMotionConfig.Default }
