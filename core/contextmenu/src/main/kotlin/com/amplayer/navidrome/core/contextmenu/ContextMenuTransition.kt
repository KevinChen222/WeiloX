package com.amplayer.navidrome.core.contextmenu

import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.util.lerp
import com.amplayer.navidrome.core.designsystem.theme.AmMotionConfig
import com.amplayer.navidrome.core.jelly.JellyBloomConfig
import com.amplayer.navidrome.core.jelly.JellyBloomOverlayTransition
import com.amplayer.navidrome.core.jelly.JellyOverlayTransition
import com.amplayer.navidrome.core.jelly.JellyOverlayTransitionContext
import com.amplayer.navidrome.core.jelly.JellyOverlayTransitionFrame

/**
 * Compatibility typealias over `:core:jelly`'s Layer-0 [JellyOverlayTransitionContext].
 */
typealias ContextMenuTransitionContext = JellyOverlayTransitionContext

/**
 * Compatibility typealias over `:core:jelly`'s Layer-0 [JellyOverlayTransitionFrame].
 */
typealias ContextMenuTransitionFrame = JellyOverlayTransitionFrame

/**
 * Optional design-system-aware specialization of Layer-0 [JellyOverlayTransition] for transitions
 * that also inspect Motion Lab's [AmMotionConfig] spring overrides.
 *
 * Standalone animation modules that depend ONLY on `:core:liquidglass` (or `:core:jelly`) do NOT
 * need to depend on `:core:contextmenu` or `:core:designsystem-am` — they simply implement
 * [JellyOverlayTransition] and plug directly into [LocalContextMenuTransition] or
 * [AmContextMenuRequest.transition].
 */
@Immutable
interface ContextMenuTransition : JellyOverlayTransition {
    fun openAnimationSpec(timeScale: Float, motionConfig: AmMotionConfig): AnimationSpec<Float> =
        openAnimationSpec(timeScale)

    fun closeAnimationSpec(timeScale: Float, motionConfig: AmMotionConfig): AnimationSpec<Float> =
        closeAnimationSpec(timeScale)
}

/**
 * Default iOS 26 context menu presentation preserving scale, glide, and Motion Lab spring
 * compatibility with zero full-screen background blur and zero background recede scaling.
 */
@Immutable
object DefaultContextMenuTransition : ContextMenuTransition {

    override fun openAnimationSpec(timeScale: Float): AnimationSpec<Float> =
        openAnimationSpec(timeScale = timeScale, motionConfig = AmMotionConfig.Default.copy(slowMotionFactor = timeScale))

    override fun closeAnimationSpec(timeScale: Float): AnimationSpec<Float> =
        closeAnimationSpec(timeScale = timeScale, motionConfig = AmMotionConfig.Default.copy(slowMotionFactor = timeScale))

    override fun openAnimationSpec(
        timeScale: Float,
        motionConfig: AmMotionConfig,
    ): AnimationSpec<Float> = motionConfig.contextMenuSpring()

    override fun closeAnimationSpec(
        timeScale: Float,
        motionConfig: AmMotionConfig,
    ): AnimationSpec<Float> {
        val usingLabCloseOverride =
            motionConfig.contextMenuDismissStiffness != AmMotionConfig.Default.contextMenuDismissStiffness ||
                motionConfig.contextMenuDismissDamping != AmMotionConfig.Default.contextMenuDismissDamping
        return if (usingLabCloseOverride) {
            motionConfig.contextMenuDismissSpring()
        } else {
            tween(
                durationMillis = AmContextMenuMotionMath.closeDurationMs(timeScale),
                easing = AmContextMenuMotionMath.CloseEasing,
            )
        }
    }

    override fun computeFrame(context: ContextMenuTransitionContext): ContextMenuTransitionFrame {
        val raw = if (context.rawProgress.isFinite()) context.rawProgress else 0f
        val density = if (context.densityPxPerDp.isFinite()) context.densityPxPerDp.coerceAtLeast(1f) else 1f
        val scale = if (context.isAnchored) lerp(0.84f, 1f, raw) else lerp(0.86f, 1f, raw)
        val glidePx = if (context.isAnchored) {
            0f
        } else {
            val offset = 12f * density * (1f - raw)
            if (context.flipUpward) offset else -offset
        }
        return ContextMenuTransitionFrame(
            scaleX = scale.coerceIn(0.25f, 1.25f),
            scaleY = scale.coerceIn(0.25f, 1.25f),
            translationXPx = 0f,
            translationYPx = glidePx,
            alpha = (raw * 1.35f).coerceIn(0f, 1f),
            contentAlpha = 1f,
            pivotX = context.defaultPivotX,
            pivotY = context.defaultPivotY,
            backdropBlurFraction = 0f,
            backdropRecedeScale = 1f,
            glassOpticsWeight = 1f,
        )
    }
}

/**
 * Convenience [ContextMenuTransition] wrapper over Layer-0 [JellyBloomOverlayTransition].
 *
 * Can be enabled globally via `CompositionLocalProvider(LocalContextMenuTransition provides ...)`
 * or per call via `contextMenuState.show(..., transition = JellyBloomContextMenuTransition())`
 * (or directly with `JellyBloomOverlayTransition()` from `:core:jelly`).
 */
@Immutable
data class JellyBloomContextMenuTransition(
    val config: JellyBloomConfig = JellyBloomConfig.Default,
) : ContextMenuTransition {

    private val delegate: JellyBloomOverlayTransition = JellyBloomOverlayTransition(config)

    override fun openAnimationSpec(timeScale: Float): AnimationSpec<Float> =
        delegate.openAnimationSpec(timeScale)

    override fun closeAnimationSpec(timeScale: Float): AnimationSpec<Float> =
        delegate.closeAnimationSpec(timeScale)

    override fun computeFrame(context: ContextMenuTransitionContext): ContextMenuTransitionFrame =
        delegate.computeFrame(context)
}

/**
 * Ambient open/close transition strategy consumed by [AmContextMenuHost] when a request does not
 * specify an explicit [AmContextMenuRequest.transition] override. Accepts any Layer-0
 * [JellyOverlayTransition] so future standalone Jelly + LiquidGlass animation modules can be
 * provided directly without depending on `:core:contextmenu`.
 */
val LocalContextMenuTransition: ProvidableCompositionLocal<JellyOverlayTransition> =
    staticCompositionLocalOf { DefaultContextMenuTransition }
