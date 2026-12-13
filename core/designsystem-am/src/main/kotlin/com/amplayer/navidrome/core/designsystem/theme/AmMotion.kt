package com.amplayer.navidrome.core.designsystem.theme

import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import com.amplayer.navidrome.core.jelly.JellyTimeScale
import com.amplayer.navidrome.core.jelly.LocalJellyTimeScale
import kotlin.math.sqrt
import ui.feice.mochi.anim.mochiReduceMotion

/**
 * Compose-ready spring parameters converted from Core Animation's mass/stiffness/damping triple.
 */
@Immutable
data class CaSpringParams(
    val dampingRatio: Float,
    val stiffness: Float,
)

/**
 * Converts Core Animation spring parameters into Compose `spring()` parameters:
 * `stiffness = k / m` and `dampingRatio = c / (2 * sqrt(k * m))`.
 *
 * Non-finite or non-positive masses/stiffnesses are safely replaced, while out-of-range damping
 * ratios are kept finite and non-negative so callers can pass the result straight to `spring()`.
 */
fun convertCaSpring(mass: Float, stiffness: Float, damping: Float): CaSpringParams {
    val safeMass = mass.takeIf { it.isFinite() && it > 0f } ?: 1f
    val safeStiffness = stiffness.takeIf { it.isFinite() && it > 0f } ?: safeMass
    val safeDamping = damping.takeIf { it.isFinite() && it >= 0f } ?: 0f
    val convertedStiffness = safeStiffness / safeMass
    val denominator = 2f * sqrt(safeStiffness * safeMass)
    val convertedDamping = if (denominator.isFinite() && denominator > 0f) {
        safeDamping / denominator
    } else {
        1f
    }
    return CaSpringParams(
        dampingRatio = if (convertedDamping.isFinite()) convertedDamping.coerceAtLeast(0f) else 1f,
        stiffness = if (convertedStiffness.isFinite() && convertedStiffness > 0f) {
            convertedStiffness
        } else {
            1f
        },
    )
}

/**
 * Centralized iOS 26 / Mochi motion physics tokens for Apple Music surfaces, sheets, navigation
 * transitions, and tactile controls.
 *
 * General spatial springs align with Mochi's `MochiMotionTokens` choreography tiers (`Page`,
 * `Present`, `Pop`, `Control`, `Settle`, `Bounce`, `PressDown`, `PressRelease`), while opacity
 * fades use independent short durations ([FadeDurationMs] = 150ms, [FadeOutDurationMs] = 120ms)
 * and calibrated navigation/Now Playing sheet springs remain preserved.
 */
@Immutable
object AmMotion {
    private const val DEFAULT_VISIBILITY_THRESHOLD: Float = 0.0005f

    // --- Mochi iOS 26 Standard Motion Tokens (§2.2) ---

    /** Page-level spatial motion: response 0.42s, critical damping (`1.00f / 223.80f`). */
    val Page: SpringSpec<Float> = spring(
        dampingRatio = 1.00f,
        stiffness = 223.80f,
        visibilityThreshold = DEFAULT_VISIBILITY_THRESHOLD,
    )

    /** Surface presentation (sheet rise, toast expand, search reveal): response 0.42s (`0.86f / 223.80f`). */
    val Present: SpringSpec<Float> = spring(
        dampingRatio = 0.86f,
        stiffness = 223.80f,
        visibilityThreshold = DEFAULT_VISIBILITY_THRESHOLD,
    )

    /** Compact popover / dialog / index bubble pop: response 0.36s (`0.78f / 304.62f`). */
    val Pop: SpringSpec<Float> = spring(
        dampingRatio = 0.78f,
        stiffness = 304.62f,
        visibilityThreshold = DEFAULT_VISIBILITY_THRESHOLD,
    )

    /** Control displacement (edit mode, reorder shift, swipe snap, segmented thumb): response 0.34s (`0.86f / 341.51f`). */
    val Control: SpringSpec<Float> = spring(
        dampingRatio = 0.86f,
        stiffness = 341.51f,
        visibilityThreshold = DEFAULT_VISIBILITY_THRESHOLD,
    )

    /** Crisp critically damped settle (dismiss, card height, disclosure chevron, checkmark): response 0.28s (`1.00f / 503.55f`). */
    val Settle: SpringSpec<Float> = spring(
        dampingRatio = 1.00f,
        stiffness = 503.55f,
        visibilityThreshold = DEFAULT_VISIBILITY_THRESHOLD,
    )

    /** Expressive bounce (selection check, badge pop, favorite star): response 0.34s (`0.55f / 341.51f`). */
    val Bounce: SpringSpec<Float> = spring(
        dampingRatio = 0.55f,
        stiffness = 341.51f,
        visibilityThreshold = DEFAULT_VISIBILITY_THRESHOLD,
    )

    /** Tactile control press-down: response 0.22s (`0.62f / 815.67f`). */
    val PressDown: SpringSpec<Float> = spring(
        dampingRatio = 0.62f,
        stiffness = 815.67f,
        visibilityThreshold = DEFAULT_VISIBILITY_THRESHOLD,
    )

    /** Tactile control press-release rebound: response 0.38s (`0.62f / 273.40f`). */
    val PressRelease: SpringSpec<Float> = spring(
        dampingRatio = 0.62f,
        stiffness = 273.40f,
        visibilityThreshold = DEFAULT_VISIBILITY_THRESHOLD,
    )

    /** Opacity fade-in duration (ms), decoupled from spatial springs. */
    const val FadeDurationMs: Int = 150

    /** Opacity fade-out duration (ms), faster than fade-in so exiting content yields cleanly. */
    const val FadeOutDurationMs: Int = 120

    /** Standard 150ms opacity fade-in spec (`FastOutSlowInEasing`). */
    val Fade: FiniteAnimationSpec<Float> = tween(
        durationMillis = FadeDurationMs,
        easing = FastOutSlowInEasing,
    )

    /** Standard 120ms opacity fade-out spec (`FastOutLinearInEasing`). */
    val FadeOut: FiniteAnimationSpec<Float> = tween(
        durationMillis = FadeOutDurationMs,
        easing = FastOutLinearInEasing,
    )

    // --- iOS 26 Music.app CA-spring calibrated presets ---

    /** Standard slide damping (`m=2.0, k=300.0, c=30.0` -> `0.6124f / 150f`). */
    const val AppleStandardSlideDamping: Float = 0.6124f
    const val AppleStandardSlideStiffness: Float = 150f

    /** Critically damped snap-in (`m=1.0, k=845.74, c=58.1632` -> `1.0f / 845.74f`). */
    const val AppleSnapInDamping: Float = 1.0f
    const val AppleSnapInStiffness: Float = 845.74f

    /** Soft breathe (`m=1.4, k=111.0, c=11.0` -> `0.441f / 79.29f`). */
    const val AppleSoftBreatheDamping: Float = 0.441f
    const val AppleSoftBreatheStiffness: Float = 79.29f

    /** Music.app standard horizontal slide spring. */
    val AppleStandardSlideSpring: SpringSpec<Float> = spring(
        dampingRatio = AppleStandardSlideDamping,
        stiffness = AppleStandardSlideStiffness,
        visibilityThreshold = DEFAULT_VISIBILITY_THRESHOLD,
    )

    /** Music.app crisp play/pause snap-in spring. */
    val AppleSnapInSpring: SpringSpec<Float> = spring(
        dampingRatio = AppleSnapInDamping,
        stiffness = AppleSnapInStiffness,
        visibilityThreshold = DEFAULT_VISIBILITY_THRESHOLD,
    )

    /** Music.app soft artwork breathe spring. */
    val AppleSoftBreatheSpring: SpringSpec<Float> = spring(
        dampingRatio = AppleSoftBreatheDamping,
        stiffness = AppleSoftBreatheStiffness,
        visibilityThreshold = DEFAULT_VISIBILITY_THRESHOLD,
    )

    // --- Calibrated WeiloX Domain & Control Springs ---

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
     * refresh rate (`dampingRatio = 0.88f`, `stiffness = 92f`, `visibilityThreshold = 0.0005f`)
     * for silky deceleration without sluggishness or visible settle snap.
     */
    val MeiloXSheetExpandSpring: SpringSpec<Float> = spring(
        dampingRatio = 0.88f,
        stiffness = 92f,
        visibilityThreshold = DEFAULT_VISIBILITY_THRESHOLD,
    )

    /**
     * Calibrated Now Playing sheet collapse/release spring (`dampingRatio = 0.88f`,
     * `stiffness = 92f`, `visibilityThreshold = 0.0005f`) so dismissing back into MiniPlayer or
     * navigating via Go-To glides down gracefully.
     */
    val MeiloXSheetCollapseSpring: SpringSpec<Float> = spring(
        dampingRatio = 0.88f,
        stiffness = 92f,
        visibilityThreshold = DEFAULT_VISIBILITY_THRESHOLD,
    )

    /** iOS horizontal parallax navigation push/pop spring for album, artist, and detail routes. */
    val PagePushSpring: SpringSpec<Float> = spring(
        dampingRatio = 0.98f,
        stiffness = 310f,
    )

    /** Matching [IntOffset] spring for Compose slide navigation transitions. */
    val PagePushOffsetSpring: SpringSpec<IntOffset> = spring(
        dampingRatio = 0.98f,
        stiffness = 310f,
    )

    /** Liquid Glass bottom tab lens glide & drag-release snap spring (Mochi `TabBarState`: `0.72f / 223.80f`). */
    val TabLensSpring: SpringSpec<Float> = spring(
        dampingRatio = 0.72f,
        stiffness = 223.80f,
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

    /** Tactile press-down spring aligned with Mochi [PressDown] (`0.62f / 815.67f`). */
    val TactilePressDownSpring: SpringSpec<Float> = PressDown

    /** Micro-interaction tactile press spring aligned with Mochi [PressDown] (`0.62f / 815.67f`). */
    val TactilePressSpring: SpringSpec<Float> = PressDown

    /** Micro-interaction tactile release rebound spring aligned with Mochi [PressRelease] (`0.62f / 273.40f`). */
    val TactilePressReleaseSpring: SpringSpec<Float> = PressRelease

    /** Smooth Dp spring for segmented control thumb and chrome bar height transitions (Mochi [Control]: `0.86f / 341.51f`). */
    val LayoutDpSpring: SpringSpec<Dp> = spring(
        dampingRatio = 0.86f,
        stiffness = 341.51f,
    )

    /** Soft critically damped settle spring aligned with Mochi [Settle] (`1.00f / 503.55f`); pure opacity fades should prefer [Fade]/[FadeOut]. */
    val SoftFadeSpring: SpringSpec<Float> = Settle
}

/**
 * Pure helper building a Mochi-aligned spring whose stiffness is quadratically scaled by
 * [timeScale] via `JellyTimeScale.scaleStiffness` (`k' = max(k * f^2, 0.5f)`).
 *
 * When [reduceMotion] is `true`, returns `snap()` so overshoot and spring bounces settle
 * immediately under system Reduce Motion.
 */
fun <T> scaledMochiSpring(
    stiffness: Float,
    dampingRatio: Float,
    timeScale: Float = JellyTimeScale.DEFAULT_TIME_SCALE,
    visibilityThreshold: T? = null,
    reduceMotion: Boolean = false,
): FiniteAnimationSpec<T> {
    if (reduceMotion) return snap()
    return spring(
        dampingRatio = JellyTimeScale.clampDampingRatio(dampingRatio, fallback = 0.86f),
        stiffness = JellyTimeScale.scaleStiffness(baseStiffness = stiffness, timeScale = timeScale),
        visibilityThreshold = visibilityThreshold,
    )
}

/**
 * Scales an existing [SpringSpec] by [timeScale] via `JellyTimeScale.scaleStiffness` while
 * preserving its damping ratio and visibility threshold, or collapses to `snap()` under
 * [reduceMotion].
 */
fun <T> scaledMochiSpring(
    spec: SpringSpec<T>,
    timeScale: Float = JellyTimeScale.DEFAULT_TIME_SCALE,
    reduceMotion: Boolean = false,
): FiniteAnimationSpec<T> = scaledMochiSpring(
    stiffness = spec.stiffness,
    dampingRatio = spec.dampingRatio,
    timeScale = timeScale,
    visibilityThreshold = spec.visibilityThreshold,
    reduceMotion = reduceMotion,
)

/**
 * Remembers a Mochi spring scaled by [LocalJellyTimeScale] and honoring [ui.feice.mochi.anim.LocalMochiReduceMotion].
 */
@Composable
fun <T> rememberScaledMochiSpring(
    stiffness: Float,
    dampingRatio: Float,
    visibilityThreshold: T? = null,
): FiniteAnimationSpec<T> {
    val timeScale = LocalJellyTimeScale.current
    val reduceMotion = mochiReduceMotion()
    return remember(stiffness, dampingRatio, visibilityThreshold, timeScale, reduceMotion) {
        scaledMochiSpring(
            stiffness = stiffness,
            dampingRatio = dampingRatio,
            timeScale = timeScale,
            visibilityThreshold = visibilityThreshold,
            reduceMotion = reduceMotion,
        )
    }
}

/**
 * Remembers a scaled version of [spec] (e.g. `AmMotion.Settle`, `AmMotion.Control`, `AmMotion.Pop`)
 * honoring [LocalJellyTimeScale] and [ui.feice.mochi.anim.LocalMochiReduceMotion].
 */
@Composable
fun <T> rememberScaledMochiSpring(
    spec: SpringSpec<T>,
): FiniteAnimationSpec<T> = rememberScaledMochiSpring(
    stiffness = spec.stiffness,
    dampingRatio = spec.dampingRatio,
    visibilityThreshold = spec.visibilityThreshold,
)

/**
 * Remembers an opacity fade spec ([AmMotion.FadeDurationMs] 150ms in / [AmMotion.FadeOutDurationMs]
 * 120ms out) scaled by [LocalJellyTimeScale] and snapping immediately under Reduce Motion.
 */
@Composable
fun rememberScaledFadeSpec(fadeOut: Boolean = false): FiniteAnimationSpec<Float> {
    val timeScale = LocalJellyTimeScale.current
    val reduceMotion = mochiReduceMotion()
    return remember(fadeOut, timeScale, reduceMotion) {
        if (reduceMotion) {
            snap()
        } else {
            val baseMs = if (fadeOut) AmMotion.FadeOutDurationMs else AmMotion.FadeDurationMs
            val easing = if (fadeOut) FastOutLinearInEasing else FastOutSlowInEasing
            tween(
                durationMillis = JellyTimeScale.scaleDurationMs(baseMs, timeScale),
                easing = easing,
            )
        }
    }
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
    val pagePushStiffness: Float = 310f,
    val pagePushDamping: Float = 0.98f,
    val tabLensStiffness: Float = 223.80f,
    val tabLensDamping: Float = 0.72f,
    val contextMenuStiffness: Float = 220f,
    val contextMenuDamping: Float = 1.08f,
    val contextMenuDismissStiffness: Float = 200f,
    val contextMenuDismissDamping: Float = 0.92f,
    val artworkBreathPlayStiffness: Float = 130f,
    val artworkBreathPlayDamping: Float = 0.72f,
    val artworkBreathPauseStiffness: Float = 155f,
    val artworkBreathPauseDamping: Float = 0.88f,
    val tactilePressStiffness: Float = 815.67f,
    val tactilePressDamping: Float = 0.62f,
    val tactilePressReleaseStiffness: Float = 273.40f,
    val tactilePressReleaseDamping: Float = 0.62f,
    val layoutDpStiffness: Float = 341.51f,
    val layoutDpDamping: Float = 0.86f,
    val softFadeStiffness: Float = 503.55f,
    val softFadeDamping: Float = 1.00f,
) {
    /**
     * Applies [slowMotionFactor] to [baseStiffness] via `k' = max(k * factor^2, 0.5f)`, clamped
     * safely so Compose `spring()` invariants (`stiffness > 0`) always hold.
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
     * Returns the calibrated graceful Now Playing expand spring (`stiffness = 92f, damping = 0.88f`,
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
     * Returns the calibrated graceful Now Playing collapse spring (`stiffness = 92f, damping = 0.88f`,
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

    /**
     * Returns the calibrated Music.app snap-in spring (`1.0f / 845.74f`), honoring
     * [slowMotionFactor] while preserving its critical damping and visibility threshold.
     */
    fun appleSnapInSpring(): SpringSpec<Float> = spring(
        dampingRatio = safeDamping(AmMotion.AppleSnapInDamping),
        stiffness = effectiveStiffness(AmMotion.AppleSnapInStiffness),
        visibilityThreshold = AmMotion.AppleSnapInSpring.visibilityThreshold ?: 0.0005f,
    )

    /**
     * Returns the calibrated Music.app standard slide spring (`0.6124f / 150f`), honoring
     * [slowMotionFactor] while preserving its damping and visibility threshold.
     */
    fun appleStandardSlideSpring(): SpringSpec<Float> = spring(
        dampingRatio = safeDamping(AmMotion.AppleStandardSlideDamping),
        stiffness = effectiveStiffness(AmMotion.AppleStandardSlideStiffness),
        visibilityThreshold = AmMotion.AppleStandardSlideSpring.visibilityThreshold ?: 0.0005f,
    )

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

    fun tactilePressReleaseSpring(): SpringSpec<Float> = spring(
        dampingRatio = safeDamping(tactilePressReleaseDamping),
        stiffness = effectiveStiffness(tactilePressReleaseStiffness),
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
