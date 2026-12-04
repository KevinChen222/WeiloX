package com.amplayer.navidrome.core.liquidglass.optics

import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.core.liquidglass.tokens.LiquidGlassTier
import com.amplayer.navidrome.core.liquidglass.tokens.LocalLiquidGlassTier
import com.amplayer.navidrome.core.liquidglass.tokens.ResolvedGlassEngine
import com.amplayer.navidrome.core.liquidglass.tokens.resolveGlassEngine
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.effects.vibrancy
import com.kyant.backdrop.highlight.Highlight
import com.kyant.backdrop.highlight.HighlightStyle
import com.kyant.backdrop.shadow.InnerShadow
import com.kyant.backdrop.shadow.Shadow

/**
 * Per-frame optical effect recipe evaluated inside [Modifier.liquidBackdropSurface].
 */
@Immutable
data class LiquidBackdropEffects(
    val blurRadiusPx: Float = 0f,
    val refractionHeightPx: Float = 0f,
    val refractionAmountPx: Float = 0f,
    val depthEffect: Boolean = true,
    val chromaticAberration: Boolean = false,
    val applyVibrancy: Boolean = true,
    val enabled: Boolean = true,
) {
    companion object {
        val Disabled: LiquidBackdropEffects = LiquidBackdropEffects(enabled = false)
    }
}

/**
 * Specular edge highlight parameters for a Liquid Glass backdrop surface.
 */
@Immutable
data class LiquidBackdropHighlight(
    val width: Dp = 0.65.dp,
    val blurRadius: Dp = 0.6.dp,
    val alpha: Float = 0.34f,
    val color: Color = Color.White.copy(alpha = 0.48f),
    val angle: Float = 45f,
    val falloff: Float = 1.2f,
)

/**
 * Outer elevation shadow parameters for a Liquid Glass backdrop surface.
 */
@Immutable
data class LiquidBackdropShadow(
    val radius: Dp,
    val color: Color,
    val alpha: Float = 1f,
)

/**
 * Inner refraction shadow parameters for a Liquid Glass backdrop surface.
 */
@Immutable
data class LiquidBackdropInnerShadow(
    val radius: Dp,
    val alpha: Float,
)

/**
 * Unified, crash-safe optical Liquid Glass primitive owning the `kyant0:backdrop` `drawBackdrop`
 * pipeline for the entire application:
 * - Resolves API 33+ hardware backdrop availability via [resolveGlassEngine].
 * - Enforces [computeSafeLiquidGlassEffects] dimension & shape clamps every frame.
 * - Guards against recursive RenderNode sampling via [LiquidBackdropRecordingGuard].
 * - Routes cleanly to [fallback] (or a translucent clipped `drawWithContent` path) on API 29-32
 *   or when no [LiquidBackdrop] is attached.
 */
@Composable
fun Modifier.liquidBackdropSurface(
    shape: () -> Shape,
    effects: Density.(Size) -> LiquidBackdropEffects,
    backdrop: LiquidBackdrop? = LocalLiquidBackdrop.current,
    blurEnabled: Boolean = true,
    glassTier: LiquidGlassTier = LocalLiquidGlassTier.current,
    highlight: (() -> LiquidBackdropHighlight?)? = null,
    shadow: (() -> LiquidBackdropShadow?)? = null,
    innerShadow: (() -> LiquidBackdropInnerShadow?)? = null,
    layerBlock: (GraphicsLayerScope.() -> Unit)? = null,
    canSampleBackdrop: (DrawScope.() -> Boolean)? = null,
    backdropAlpha: (DrawScope.() -> Float)? = null,
    onDrawSurface: (DrawScope.() -> Unit)? = null,
    onDrawFront: (DrawScope.() -> Unit)? = null,
    fallback: (@Composable Modifier.() -> Modifier)? = null,
): Modifier {
    val engine = resolveGlassEngine(
        tier = glassTier,
        sdkInt = Build.VERSION.SDK_INT,
        blurEnabled = blurEnabled,
        hasBackdrop = backdrop != null,
    )

    if (engine == ResolvedGlassEngine.LIQUID_GLASS_BACKDROP && backdrop != null) {
        return this.drawBackdrop(
            backdrop = backdrop.raw,
            shape = shape,
            effects = {
                val fx = effects(this, size)
                if (!fx.enabled) return@drawBackdrop
                val safe = computeSafeLiquidGlassEffects(
                    widthPx = size.width,
                    heightPx = size.height,
                    blurRadiusPx = fx.blurRadiusPx,
                    refractionHeightPx = fx.refractionHeightPx,
                    refractionAmountPx = fx.refractionAmountPx,
                    shapeSupportedForLens = isLiquidGlassLensSupportedShape(shape()),
                )
                if (safe.skipAllEffects) return@drawBackdrop
                if (fx.applyVibrancy) {
                    vibrancy()
                }
                if (safe.blurRadiusPx > 0f) {
                    blur(safe.blurRadiusPx)
                }
                if (safe.applyLens) {
                    lens(
                        refractionHeight = safe.refractionHeightPx,
                        refractionAmount = safe.refractionAmountPx,
                        depthEffect = fx.depthEffect,
                        chromaticAberration = fx.chromaticAberration,
                    )
                }
            },
            highlight = {
                val spec = highlight?.invoke() ?: return@drawBackdrop null
                if (!isLiquidGlassLensSupportedShape(shape()) || spec.alpha <= 0.001f) {
                    null
                } else {
                    Highlight(
                        width = spec.width,
                        blurRadius = spec.blurRadius,
                        alpha = spec.alpha.coerceIn(0f, 1f),
                        style = HighlightStyle.Default(
                            color = spec.color,
                            angle = spec.angle,
                            falloff = spec.falloff,
                        ),
                    )
                }
            },
            shadow = {
                val spec = shadow?.invoke() ?: return@drawBackdrop null
                if (spec.alpha <= 0.001f || spec.radius <= 0.dp) {
                    null
                } else {
                    Shadow(
                        radius = spec.radius,
                        color = spec.color,
                        alpha = spec.alpha.coerceIn(0f, 1f),
                    )
                }
            },
            innerShadow = {
                val spec = innerShadow?.invoke() ?: return@drawBackdrop null
                if (spec.alpha <= 0.001f || spec.radius <= 0.dp) {
                    null
                } else {
                    InnerShadow(
                        radius = spec.radius,
                        alpha = spec.alpha.coerceIn(0f, 1f),
                    )
                }
            },
            layerBlock = layerBlock,
            onDrawBackdrop = { drawBg ->
                val safeToSample = !LiquidBackdropRecordingGuard.isRecording(backdrop.recordingToken) &&
                    size.width.isFinite() &&
                    size.height.isFinite() &&
                    size.minDimension >= LIQUID_GLASS_MIN_DIMENSION_PX &&
                    (canSampleBackdrop?.invoke(this) ?: true)
                if (safeToSample) {
                    val alpha = (backdropAlpha?.invoke(this) ?: 1f).let {
                        if (it.isFinite()) it.coerceIn(0f, 1f) else 0f
                    }
                    if (alpha >= 0.999f) {
                        drawBg()
                    } else if (alpha > 0.001f) {
                        val paint = ReusableBackdropAlphaPaint.get() ?: Paint().also {
                            ReusableBackdropAlphaPaint.set(it)
                        }
                        paint.alpha = alpha
                        drawContext.canvas.saveLayer(
                            bounds = Rect(Offset.Zero, size),
                            paint = paint,
                        )
                        try {
                            drawBg()
                        } finally {
                            drawContext.canvas.restore()
                        }
                    }
                }
            },
            onDrawSurface = onDrawSurface,
            onDrawFront = onDrawFront,
        )
    }

    if (fallback != null) {
        return this.fallback()
    }

    val withLayer = if (layerBlock != null) {
        this.graphicsLayer { layerBlock() }
    } else {
        this
    }
    return withLayer
        .clip(shape())
        .drawWithContent {
            onDrawSurface?.invoke(this)
            drawContent()
            onDrawFront?.invoke(this)
        }
}

private val ReusableBackdropAlphaPaint: ThreadLocal<Paint> = object : ThreadLocal<Paint>() {
    override fun initialValue(): Paint = Paint()
}
