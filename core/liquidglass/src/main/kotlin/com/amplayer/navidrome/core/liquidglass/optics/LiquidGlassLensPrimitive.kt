package com.amplayer.navidrome.core.liquidglass.optics

import android.graphics.BlurMaskFilter
import android.graphics.Color as AndroidColor
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint as AndroidPaint
import android.graphics.RenderEffect as AndroidRenderEffect
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.GlobalPositionAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.node.requireGraphicsContext
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.core.liquidglass.tokens.LiquidGlassTier
import com.amplayer.navidrome.core.liquidglass.tokens.LocalLiquidGlassTier
import com.amplayer.navidrome.core.liquidglass.tokens.ResolvedGlassEngine
import com.amplayer.navidrome.core.liquidglass.tokens.resolveGlassEngine
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.drawPlainBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.effects.vibrancy
import com.kyant.backdrop.highlight.Highlight
import com.kyant.backdrop.highlight.HighlightStyle
import com.kyant.backdrop.shadow.InnerShadow
import com.kyant.backdrop.shadow.Shadow
import com.kyant.capsule.ContinuousCapsule
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.min
import kotlin.math.roundToInt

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
 * Unified, crash-safe optical Liquid Glass primitive owning the API 33+ backdrop pipeline for the
 * entire application:
 * - Resolves API 33+ hardware backdrop availability via [resolveGlassEngine].
 * - Enforces [computeSafeLiquidGlassEffects] dimension & shape clamps every frame.
 * - Guards against recursive RenderNode sampling via [LiquidBackdropRecordingGuard].
 * - When [allowHalfResBackdrop] is `true` (and no `kyant0:backdrop` `highlight`/`shadow`/`innerShadow`/
 *   `layerBlock` overrides are supplied), routes to [HalfResLiquidBackdropElement] which runs
 *   Nyquist-lossless `0.5x` vibrancy + blur + SDF lens on FHD+/QHD+ displays (`blurRadiusPx >= 8px`)
 *   with cached `RenderEffect` and hardware RRect clipping.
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
    onDrawBehind: (DrawScope.() -> Unit)? = null,
    onDrawSurface: (DrawScope.() -> Unit)? = null,
    onDrawFront: (DrawScope.() -> Unit)? = null,
    allowHalfResBackdrop: Boolean = false,
    fallback: (@Composable Modifier.() -> Modifier)? = null,
): Modifier {
    val engine = resolveGlassEngine(
        tier = glassTier,
        sdkInt = Build.VERSION.SDK_INT,
        blurEnabled = blurEnabled,
        hasBackdrop = backdrop != null,
    )

    if (engine == ResolvedGlassEngine.LIQUID_GLASS_BACKDROP && backdrop != null) {
        if (
            allowHalfResBackdrop &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            highlight == null &&
            shadow == null &&
            innerShadow == null &&
            layerBlock == null
        ) {
            val sharedBlurredBackdrop = LocalSharedBlurredBackdrop.current
            return this.then(
                HalfResLiquidBackdropElement(
                    backdrop = backdrop,
                    sharedBlurredBackdrop = sharedBlurredBackdrop,
                    shape = shape,
                    effects = effects,
                    canSampleBackdrop = canSampleBackdrop,
                    backdropAlpha = backdropAlpha,
                    onDrawBehind = onDrawBehind,
                    onDrawSurface = onDrawSurface,
                    onDrawFront = onDrawFront,
                ),
            )
        }

        val drawBackdropEffects: com.kyant.backdrop.BackdropEffectScope.() -> Unit = {
            val fx = effects(this, size)
            if (fx.enabled) {
                val safe = computeSafeLiquidGlassEffects(
                    widthPx = size.width,
                    heightPx = size.height,
                    blurRadiusPx = fx.blurRadiusPx,
                    refractionHeightPx = fx.refractionHeightPx,
                    refractionAmountPx = fx.refractionAmountPx,
                    shapeSupportedForLens = isLiquidGlassLensSupportedShape(shape()),
                )
                if (!safe.skipAllEffects) {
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
                }
            }
        }
        val drawBackdropGuard: DrawScope.(DrawScope.() -> Unit) -> Unit = { drawBg ->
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
        }

        if (highlight == null && shadow == null && innerShadow == null) {
            return this.drawPlainBackdrop(
                backdrop = backdrop.raw,
                shape = shape,
                effects = drawBackdropEffects,
                layerBlock = layerBlock,
                onDrawBehind = onDrawBehind,
                onDrawBackdrop = drawBackdropGuard,
                onDrawSurface = onDrawSurface,
                onDrawFront = onDrawFront,
            )
        }

        return this.drawBackdrop(
            backdrop = backdrop.raw,
            shape = shape,
            effects = drawBackdropEffects,
            highlight = highlight?.let { provider ->
                {
                    val spec = provider()
                    if (spec == null || !isLiquidGlassLensSupportedShape(shape()) || spec.alpha <= 0.001f) {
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
                }
            } ?: { null },
            shadow = shadow?.let { provider ->
                {
                    val spec = provider()
                    if (spec == null || spec.alpha <= 0.001f || spec.radius <= 0.dp) {
                        null
                    } else {
                        Shadow(
                            radius = spec.radius,
                            color = spec.color,
                            alpha = spec.alpha.coerceIn(0f, 1f),
                        )
                    }
                }
            } ?: { null },
            innerShadow = innerShadow?.let { provider ->
                {
                    val spec = provider()
                    if (spec == null || spec.alpha <= 0.001f || spec.radius <= 0.dp) {
                        null
                    } else {
                        InnerShadow(
                            radius = spec.radius,
                            alpha = spec.alpha.coerceIn(0f, 1f),
                        )
                    }
                }
            } ?: { null },
            layerBlock = layerBlock,
            onDrawBehind = onDrawBehind,
            onDrawBackdrop = drawBackdropGuard,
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
            onDrawBehind?.invoke(this)
            onDrawSurface?.invoke(this)
            drawContent()
            onDrawFront?.invoke(this)
        }
}

private class HalfResLiquidBackdropElement(
    val backdrop: LiquidBackdrop,
    val sharedBlurredBackdrop: SharedBlurredBackdrop?,
    val shape: () -> Shape,
    val effects: Density.(Size) -> LiquidBackdropEffects,
    val canSampleBackdrop: (DrawScope.() -> Boolean)?,
    val backdropAlpha: (DrawScope.() -> Float)?,
    val onDrawBehind: (DrawScope.() -> Unit)?,
    val onDrawSurface: (DrawScope.() -> Unit)?,
    val onDrawFront: (DrawScope.() -> Unit)?,
) : ModifierNodeElement<HalfResLiquidBackdropNode>() {
    override fun create(): HalfResLiquidBackdropNode = HalfResLiquidBackdropNode(
        backdrop = backdrop,
        sharedBlurredBackdrop = sharedBlurredBackdrop,
        shape = shape,
        effects = effects,
        canSampleBackdrop = canSampleBackdrop,
        backdropAlpha = backdropAlpha,
        onDrawBehind = onDrawBehind,
        onDrawSurface = onDrawSurface,
        onDrawFront = onDrawFront,
    )

    override fun update(node: HalfResLiquidBackdropNode) {
        val backdropChanged = node.backdrop !== backdrop || node.sharedBlurredBackdrop !== sharedBlurredBackdrop
        if (node.sharedBlurredBackdrop !== sharedBlurredBackdrop) {
            node.sharedBlurredBackdrop?.unregisterCapsule(node)
        }
        node.backdrop = backdrop
        node.sharedBlurredBackdrop = sharedBlurredBackdrop
        node.shape = shape
        node.effects = effects
        node.canSampleBackdrop = canSampleBackdrop
        node.backdropAlpha = backdropAlpha
        node.onDrawBehind = onDrawBehind
        node.onDrawSurface = onDrawSurface
        node.onDrawFront = onDrawFront
        if (backdropChanged) {
            node.invalidateDraw()
        }
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "halfResLiquidBackdrop"
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is HalfResLiquidBackdropElement) return false
        return backdrop === other.backdrop &&
            sharedBlurredBackdrop === other.sharedBlurredBackdrop &&
            shape == other.shape &&
            effects == other.effects &&
            canSampleBackdrop == other.canSampleBackdrop &&
            backdropAlpha == other.backdropAlpha &&
            onDrawBehind == other.onDrawBehind &&
            onDrawSurface == other.onDrawSurface &&
            onDrawFront == other.onDrawFront
    }

    override fun hashCode(): Int {
        var result = System.identityHashCode(backdrop)
        result = 31 * result + System.identityHashCode(sharedBlurredBackdrop)
        result = 31 * result + shape.hashCode()
        result = 31 * result + effects.hashCode()
        result = 31 * result + (canSampleBackdrop?.hashCode() ?: 0)
        result = 31 * result + (backdropAlpha?.hashCode() ?: 0)
        result = 31 * result + (onDrawBehind?.hashCode() ?: 0)
        result = 31 * result + (onDrawSurface?.hashCode() ?: 0)
        result = 31 * result + (onDrawFront?.hashCode() ?: 0)
        return result
    }
}

private class HalfResLiquidBackdropNode(
    var backdrop: LiquidBackdrop,
    var sharedBlurredBackdrop: SharedBlurredBackdrop?,
    var shape: () -> Shape,
    var effects: Density.(Size) -> LiquidBackdropEffects,
    var canSampleBackdrop: (DrawScope.() -> Boolean)?,
    var backdropAlpha: (DrawScope.() -> Float)?,
    var onDrawBehind: (DrawScope.() -> Unit)?,
    var onDrawSurface: (DrawScope.() -> Unit)?,
    var onDrawFront: (DrawScope.() -> Unit)?,
) : Modifier.Node(), DrawModifierNode, GlobalPositionAwareModifierNode {

    private var backdropLayer: GraphicsLayer? = null
    private var targetCoordinates: LayoutCoordinates? = null
    private var lastPosInWindow: Offset = Offset.Unspecified
    private var lastCoordSize: IntSize = IntSize.Zero

    private val cornerRadiiBuf = FloatArray(4)
    private val clipPath = Path()
    private var cachedClipWidth: Float = Float.NaN
    private var cachedClipHeight: Float = Float.NaN
    private var cachedClipC0: Float = Float.NaN
    private var cachedClipC1: Float = Float.NaN
    private var cachedClipC2: Float = Float.NaN
    private var cachedClipC3: Float = Float.NaN

    private var lensShader: RuntimeShader? = null
    private var cachedEffect: RenderEffect? = null
    private var cachedEffectValid: Boolean = false
    private var cachedEffectScale: Float = Float.NaN
    private var cachedEffectScaledW: Int = -1
    private var cachedEffectScaledH: Int = -1
    private var cachedEffectPad: Int = -1
    private var cachedEffectBlurKey: Int = -1
    private var cachedEffectRefrHKey: Int = -1
    private var cachedEffectRefrAmtKey: Int = -1
    private var cachedEffectDepth: Boolean = false
    private var cachedEffectVibrancy: Boolean = false
    private var cachedEffectApplyLens: Boolean = false
    private var cachedEffectC0Key: Int = -1
    private var cachedEffectC1Key: Int = -1
    private var cachedEffectC2Key: Int = -1
    private var cachedEffectC3Key: Int = -1

    override fun onAttach() {
        // Lazily allocate backdropLayer only if the direct SharedBlurredBackdrop blit cannot be used.
    }

    override fun onDetach() {
        sharedBlurredBackdrop?.unregisterCapsule(this)
        backdropLayer?.let { requireGraphicsContext().releaseGraphicsLayer(it) }
        backdropLayer = null
        targetCoordinates = null
        lastPosInWindow = Offset.Unspecified
        lastCoordSize = IntSize.Zero
        cachedEffect = null
        cachedEffectValid = false
        lensShader = null
    }

    private fun obtainOrCreateBackdropLayer(): GraphicsLayer? {
        val existing = backdropLayer
        if (existing != null && !existing.isReleased) return existing
        if (!isAttached) return null
        return requireGraphicsContext().createGraphicsLayer().also { backdropLayer = it }
    }

    override fun onGloballyPositioned(coordinates: LayoutCoordinates) {
        if (!coordinates.isAttached) {
            targetCoordinates = null
            return
        }
        targetCoordinates = coordinates
        val pos = coordinates.positionInWindow()
        val sz = coordinates.size
        if (pos != lastPosInWindow || sz != lastCoordSize) {
            lastPosInWindow = pos
            lastCoordSize = sz
            invalidateDraw()
        }
    }

    override fun ContentDrawScope.draw() {
        onDrawBehind?.invoke(this)

        val width = size.width
        val height = size.height
        val validBounds = width.isFinite() &&
            height.isFinite() &&
            min(width, height) >= LIQUID_GLASS_MIN_DIMENSION_PX
        if (!validBounds) {
            sharedBlurredBackdrop?.unregisterCapsule(this)
            drawContent()
            onDrawFront?.invoke(this)
            return
        }

        val currentShape = shape()
        resolveCornerRadiiInto(currentShape, size, this, cornerRadiiBuf)
        updateHardwareClipPath(width, height, cornerRadiiBuf)

        val rawBackdrop = backdrop.raw
        val sourceCoords = rawBackdrop.layerCoordinates
        val targetCoords = targetCoordinates
        val canSample = !LiquidBackdropRecordingGuard.isRecording(backdrop.recordingToken) &&
            canSampleFreezableBackdrop(
                isSourceEnabled = rawBackdrop.isSourceEnabled,
                hasRecorded = rawBackdrop.hasRecorded,
                isReleased = rawBackdrop.graphicsLayer.isReleased,
            ) &&
            sourceCoords != null &&
            sourceCoords.isAttached &&
            targetCoords != null &&
            targetCoords.isAttached &&
            (canSampleBackdrop?.invoke(this) ?: true)

        val alpha = if (canSample) {
            (backdropAlpha?.invoke(this) ?: 1f).let { if (it.isFinite()) it.coerceIn(0f, 1f) else 0f }
        } else {
            0f
        }

        clipPath(clipPath) {
            var registeredInSharedStrip = false
            if (canSample && alpha > 0.001f) {
                val safeSourceCoords = sourceCoords
                val safeTargetCoords = targetCoords
                val fx = effects(this, size)
                if (fx.enabled) {
                    val safe = computeSafeLiquidGlassEffects(
                        widthPx = width,
                        heightPx = height,
                        blurRadiusPx = fx.blurRadiusPx,
                        refractionHeightPx = fx.refractionHeightPx,
                        refractionAmountPx = fx.refractionAmountPx,
                        shapeSupportedForLens = isLiquidGlassLensSupportedShape(currentShape),
                    )
                    if (!safe.skipAllEffects) {
                        val shared = sharedBlurredBackdrop
                        val sharedStripCoords = shared?.stripCoordinates
                        val sharedLayer = shared?.blurredLayer
                        var usedSharedStrip = false
                        if (
                            shared != null &&
                            sharedStripCoords != null &&
                            sharedStripCoords.isAttached &&
                            sharedLayer != null
                        ) {
                            val relTopLeft = try {
                                sharedStripCoords.localPositionOf(safeTargetCoords, Offset.Zero)
                            } catch (_: Exception) {
                                Offset(Float.NaN, Float.NaN)
                            }
                            val relBottomRight = try {
                                sharedStripCoords.localPositionOf(safeTargetCoords, Offset(width, height))
                            } catch (_: Exception) {
                                Offset(Float.NaN, Float.NaN)
                            }
                            val relLeft = min(relTopLeft.x, relBottomRight.x)
                            val relTop = min(relTopLeft.y, relBottomRight.y)
                            val relRight = kotlin.math.max(relTopLeft.x, relBottomRight.x)
                            val relBottom = kotlin.math.max(relTopLeft.y, relBottomRight.y)
                            val relSpanX = relBottomRight.x - relTopLeft.x
                            val relSpanY = relBottomRight.y - relTopLeft.y
                            val relScaleX = if (relSpanX.isFinite() && abs(relSpanX) > 1f) relSpanX / width else 1f
                            val relScaleY = if (relSpanY.isFinite() && abs(relSpanY) > 1f) relSpanY / height else 1f
                            if (
                                canUseSharedBlurredBackdrop(
                                    sameSource = shared.sourceBackdrop === backdrop,
                                    hasRecorded = shared.hasRecorded,
                                    isLayerReleased = sharedLayer.isReleased,
                                    requestedBlurPx = safe.blurRadiusPx,
                                    stripBlurPx = shared.blurRadiusPx,
                                    chromaticAberration = fx.chromaticAberration,
                                    relLeft = relLeft,
                                    relTop = relTop,
                                    relRight = relRight,
                                    relBottom = relBottom,
                                    stripWidth = shared.stripSize.width,
                                    stripHeight = shared.stripSize.height,
                                    extraMarginPx = shared.extraMarginPx,
                                ) &&
                                canBakeCapsuleIntoSharedStrip(
                                    relScaleX = relScaleX,
                                    relScaleY = relScaleY,
                                )
                            ) {
                                val samplingScale = shared.samplingScale
                                val uniformScale = (relScaleX + relScaleY) * 0.5f
                                val combinedScale = samplingScale * uniformScale
                                val slotLeft = shared.scaledPadPx + relLeft * samplingScale
                                val slotTop = shared.scaledPadPx + relTop * samplingScale
                                val slotW = (relRight - relLeft) * samplingScale
                                val slotH = (relBottom - relTop) * samplingScale
                                val refrH = if (safe.applyLens) safe.refractionHeightPx * combinedScale else 0f
                                val refrAmtSigned = if (safe.applyLens) -safe.refractionAmountPx * combinedScale else 0f
                                val registered = shared.registerOrUpdateCapsule(
                                    owner = this@HalfResLiquidBackdropNode,
                                    rectLeft = slotLeft,
                                    rectTop = slotTop,
                                    rectWidth = slotW,
                                    rectHeight = slotH,
                                    c0 = cornerRadiiBuf[0] * combinedScale,
                                    c1 = cornerRadiiBuf[1] * combinedScale,
                                    c2 = cornerRadiiBuf[2] * combinedScale,
                                    c3 = cornerRadiiBuf[3] * combinedScale,
                                    refrH = refrH,
                                    refrAmtSigned = refrAmtSigned,
                                    depthEffect = if (fx.depthEffect) 1f else 0f,
                                    applyVibrancy = if (fx.applyVibrancy) 1f else 0f,
                                )
                                if (registered) {
                                    // Direct zero-layer blit from the shared pre-blurred + pre-refracted
                                    // VkImage onto the main canvas (zero per-capsule GraphicsLayer or RenderEffect).
                                    val drawScaleX = 1f / (samplingScale * relScaleX)
                                    val drawScaleY = 1f / (samplingScale * relScaleY)
                                    val shiftX = -(shared.scaledPadPx + relTopLeft.x * samplingScale)
                                    val shiftY = -(shared.scaledPadPx + relTopLeft.y * samplingScale)
                                    val drawBakedStrip: DrawScope.() -> Unit = {
                                        withTransform({
                                            scale(scaleX = drawScaleX, scaleY = drawScaleY, pivot = Offset.Zero)
                                            translate(left = shiftX, top = shiftY)
                                        }) {
                                            drawLayer(sharedLayer)
                                        }
                                    }
                                    if (alpha >= 0.999f) {
                                        drawBakedStrip()
                                    } else {
                                        val paint = ReusableBackdropAlphaPaint.get() ?: Paint().also {
                                            ReusableBackdropAlphaPaint.set(it)
                                        }
                                        paint.alpha = alpha
                                        drawContext.canvas.saveLayer(
                                            bounds = Rect(Offset.Zero, size),
                                            paint = paint,
                                        )
                                        try {
                                            drawBakedStrip()
                                        } finally {
                                            drawContext.canvas.restore()
                                        }
                                    }
                                    usedSharedStrip = true
                                    registeredInSharedStrip = true
                                }
                            }
                        }

                        if (!usedSharedStrip) {
                            val safeLayer = obtainOrCreateBackdropLayer()
                            if (safeLayer != null) {
                                val samplingScale = resolveBackdropSamplingScale(
                                    blurRadiusPx = safe.blurRadiusPx,
                                    chromaticAberration = fx.chromaticAberration,
                                    allowHalfRes = true,
                                )
                                val scaledW = ceil(width * samplingScale).toInt().coerceAtLeast(1)
                                val scaledH = ceil(height * samplingScale).toInt().coerceAtLeast(1)
                                val scaledBlur = safe.blurRadiusPx * samplingScale
                                val scaledPad = if (scaledBlur > 0f) ceil(scaledBlur).toInt().coerceAtLeast(1) else 0
                                val layerW = scaledW + scaledPad * 2
                                val layerH = scaledH + scaledPad * 2

                                val renderEffect = obtainCachedRenderEffect(
                                    samplingScale = samplingScale,
                                    scaledW = scaledW,
                                    scaledH = scaledH,
                                    scaledPad = scaledPad,
                                    scaledBlur = scaledBlur,
                                    scaledRefrH = safe.refractionHeightPx * samplingScale,
                                    scaledRefrAmt = safe.refractionAmountPx * samplingScale,
                                    applyLens = safe.applyLens,
                                    depthEffect = fx.depthEffect,
                                    applyVibrancy = fx.applyVibrancy,
                                    radii = cornerRadiiBuf,
                                )
                                if (safeLayer.renderEffect !== renderEffect) {
                                    safeLayer.renderEffect = renderEffect
                                }
                                if (safeLayer.alpha != alpha) {
                                    safeLayer.alpha = alpha
                                }

                                val topLeft = try {
                                    safeSourceCoords.localPositionOf(safeTargetCoords, Offset.Zero)
                                } catch (_: Exception) {
                                    safeTargetCoords.positionInWindow() - safeSourceCoords.positionInWindow()
                                }
                                val bottomRight = try {
                                    safeSourceCoords.localPositionOf(safeTargetCoords, Offset(width, height))
                                } catch (_: Exception) {
                                    topLeft + Offset(width, height)
                                }
                                val spanX = bottomRight.x - topLeft.x
                                val spanY = bottomRight.y - topLeft.y
                                val liveScaleX = if (spanX.isFinite() && abs(spanX) > 1f) spanX / width else 1f
                                val liveScaleY = if (spanY.isFinite() && abs(spanY) > 1f) spanY / height else 1f

                                safeLayer.record(size = IntSize(layerW, layerH)) {
                                    val invSx = samplingScale / liveScaleX
                                    val invSy = samplingScale / liveScaleY
                                    withTransform({
                                        translate(left = scaledPad.toFloat(), top = scaledPad.toFloat())
                                        scale(scaleX = invSx, scaleY = invSy, pivot = Offset.Zero)
                                        translate(left = -topLeft.x, top = -topLeft.y)
                                    }) {
                                        drawLayer(rawBackdrop.graphicsLayer)
                                    }
                                }

                                val invScale = 1f / samplingScale
                                withTransform({
                                    scale(scaleX = invScale, scaleY = invScale, pivot = Offset.Zero)
                                    translate(left = -scaledPad.toFloat(), top = -scaledPad.toFloat())
                                }) {
                                    drawLayer(safeLayer)
                                }
                            }
                        }
                    }
                }
            }
            if (!registeredInSharedStrip) {
                sharedBlurredBackdrop?.unregisterCapsule(this@HalfResLiquidBackdropNode)
            }
            onDrawSurface?.invoke(this)
        }

        drawContent()
        onDrawFront?.invoke(this)
    }

    private fun updateHardwareClipPath(width: Float, height: Float, radii: FloatArray) {
        if (
            cachedClipWidth == width &&
            cachedClipHeight == height &&
            cachedClipC0 == radii[0] &&
            cachedClipC1 == radii[1] &&
            cachedClipC2 == radii[2] &&
            cachedClipC3 == radii[3]
        ) {
            return
        }
        clipPath.rewind()
        clipPath.addRoundRect(
            RoundRect(
                left = 0f,
                top = 0f,
                right = width,
                bottom = height,
                topLeftCornerRadius = CornerRadius(radii[0], radii[0]),
                topRightCornerRadius = CornerRadius(radii[1], radii[1]),
                bottomRightCornerRadius = CornerRadius(radii[2], radii[2]),
                bottomLeftCornerRadius = CornerRadius(radii[3], radii[3]),
            ),
        )
        cachedClipWidth = width
        cachedClipHeight = height
        cachedClipC0 = radii[0]
        cachedClipC1 = radii[1]
        cachedClipC2 = radii[2]
        cachedClipC3 = radii[3]
    }

    private fun obtainCachedRenderEffect(
        samplingScale: Float,
        scaledW: Int,
        scaledH: Int,
        scaledPad: Int,
        scaledBlur: Float,
        scaledRefrH: Float,
        scaledRefrAmt: Float,
        applyLens: Boolean,
        depthEffect: Boolean,
        applyVibrancy: Boolean,
        radii: FloatArray,
    ): RenderEffect? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return null
        val blurKey = (scaledBlur * 4f).roundToInt()
        val refrHKey = (scaledRefrH * 4f).roundToInt()
        val refrAmtKey = (scaledRefrAmt * 4f).roundToInt()
        val c0 = radii[0] * samplingScale
        val c1 = radii[1] * samplingScale
        val c2 = radii[2] * samplingScale
        val c3 = radii[3] * samplingScale
        val c0Key = (c0 * 4f).roundToInt()
        val c1Key = (c1 * 4f).roundToInt()
        val c2Key = (c2 * 4f).roundToInt()
        val c3Key = (c3 * 4f).roundToInt()

        if (
            cachedEffectValid &&
            cachedEffectScale == samplingScale &&
            cachedEffectScaledW == scaledW &&
            cachedEffectScaledH == scaledH &&
            cachedEffectPad == scaledPad &&
            cachedEffectBlurKey == blurKey &&
            cachedEffectRefrHKey == refrHKey &&
            cachedEffectRefrAmtKey == refrAmtKey &&
            cachedEffectDepth == depthEffect &&
            cachedEffectVibrancy == applyVibrancy &&
            cachedEffectApplyLens == applyLens &&
            cachedEffectC0Key == c0Key &&
            cachedEffectC1Key == c1Key &&
            cachedEffectC2Key == c2Key &&
            cachedEffectC3Key == c3Key
        ) {
            return cachedEffect
        }

        val canRunLensShader = applyLens && scaledRefrH > 0.5f && scaledRefrAmt > 0.5f
        val shader = if (canRunLensShader) {
            lensShader ?: runCatching {
                RuntimeShader(LIQUID_GLASS_ROUNDED_REFRACTION_AGSL)
            }.getOrNull()?.also { lensShader = it }
        } else {
            null
        }
        val vibrancyFusedIntoLens = applyVibrancy && shader != null

        var current: AndroidRenderEffect? = null
        if (applyVibrancy && !vibrancyFusedIntoLens) {
            current = AndroidRenderEffect.createColorFilterEffect(SharedVibrantColorFilter)
        }
        if (scaledBlur > 0.05f) {
            current = if (current != null) {
                AndroidRenderEffect.createBlurEffect(
                    scaledBlur,
                    scaledBlur,
                    current,
                    Shader.TileMode.CLAMP,
                )
            } else {
                AndroidRenderEffect.createBlurEffect(
                    scaledBlur,
                    scaledBlur,
                    Shader.TileMode.CLAMP,
                )
            }
        }
        if (shader != null) {
            shader.setFloatUniform("uSize", scaledW.toFloat(), scaledH.toFloat())
            shader.setFloatUniform("uOffset", -scaledPad.toFloat(), -scaledPad.toFloat())
            shader.setFloatUniform("uCornerRadii", c0, c1, c2, c3)
            shader.setFloatUniform("uRefractionHeight", scaledRefrH)
            shader.setFloatUniform("uRefractionAmount", -scaledRefrAmt)
            shader.setFloatUniform("uDepthEffect", if (depthEffect) 1f else 0f)
            shader.setFloatUniform("uVibrancy", if (vibrancyFusedIntoLens) 1f else 0f)
            val lensEffect = AndroidRenderEffect.createRuntimeShaderEffect(shader, "content")
            current = if (current != null) {
                AndroidRenderEffect.createChainEffect(lensEffect, current)
            } else {
                lensEffect
            }
        }

        val composed = current?.asComposeRenderEffect()
        cachedEffect = composed
        cachedEffectValid = true
        cachedEffectScale = samplingScale
        cachedEffectScaledW = scaledW
        cachedEffectScaledH = scaledH
        cachedEffectPad = scaledPad
        cachedEffectBlurKey = blurKey
        cachedEffectRefrHKey = refrHKey
        cachedEffectRefrAmtKey = refrAmtKey
        cachedEffectDepth = depthEffect
        cachedEffectVibrancy = applyVibrancy
        cachedEffectApplyLens = applyLens
        cachedEffectC0Key = c0Key
        cachedEffectC1Key = c1Key
        cachedEffectC2Key = c2Key
        cachedEffectC3Key = c3Key
        return composed
    }
}

/**
 * Single-pass analytical exterior drop shadow painter for translucent Liquid Glass capsules:
 * - **API 33+**: evaluates exact Gaussian `erfc()` falloff outside the rounded-rectangle SDF
 *   (strictly `0` inside the glass body so translucent capsules never darken from underneath),
 *   eliminating per-capsule offscreen `shadowLayer` FBOs, `BlurMaskFilter`, and `DstOut` masks.
 * - **API 29-32**: quantized `BlurMaskFilter` fallback with cached filter reuse.
 */
class LiquidGlassExteriorShadowPainter {
    private val agslShader: RuntimeShader? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        runCatching { RuntimeShader(LIQUID_GLASS_EXTERIOR_SHADOW_AGSL) }.getOrNull()
    } else {
        null
    }
    private val paint: AndroidPaint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
        style = AndroidPaint.Style.FILL
    }
    private val radiiBuf = FloatArray(4)
    private var cachedBlurKeyPx: Int = -1
    private var cachedBlurFilter: BlurMaskFilter? = null

    fun draw(
        drawScope: DrawScope,
        shape: Shape,
        shadow: LiquidBackdropShadow,
    ) {
        val width = drawScope.size.width
        val height = drawScope.size.height
        if (width <= 2f || height <= 2f) return
        resolveCornerRadiiInto(shape, drawScope.size, drawScope, radiiBuf)
        drawInternal(
            drawScope = drawScope,
            left = 0f,
            top = 0f,
            width = width,
            height = height,
            c0 = radiiBuf[0],
            c1 = radiiBuf[1],
            c2 = radiiBuf[2],
            c3 = radiiBuf[3],
            shadow = shadow,
        )
    }

    /**
     * Draws the identical analytical exterior drop shadow around an arbitrary [rect] with uniform
     * [cornerRadiusPx] (used by morph containers so handoff to resting [liquidGlassSurface] has
     * exact pixel parity with zero shadow jump).
     */
    fun drawRect(
        drawScope: DrawScope,
        rect: Rect,
        cornerRadiusPx: Float,
        shadow: LiquidBackdropShadow,
    ) {
        val width = rect.width
        val height = rect.height
        if (
            !rect.left.isFinite() ||
            !rect.top.isFinite() ||
            !width.isFinite() ||
            !height.isFinite() ||
            width <= 2f ||
            height <= 2f
        ) {
            return
        }
        val maxR = min(width, height) * 0.5f
        val r = if (cornerRadiusPx.isFinite()) cornerRadiusPx.coerceIn(0f, maxR) else 0f
        drawInternal(
            drawScope = drawScope,
            left = rect.left,
            top = rect.top,
            width = width,
            height = height,
            c0 = r,
            c1 = r,
            c2 = r,
            c3 = r,
            shadow = shadow,
        )
    }

    private fun drawInternal(
        drawScope: DrawScope,
        left: Float,
        top: Float,
        width: Float,
        height: Float,
        c0: Float,
        c1: Float,
        c2: Float,
        c3: Float,
        shadow: LiquidBackdropShadow,
    ) {
        val effectiveAlpha = (shadow.color.alpha * shadow.alpha).let {
            if (it.isFinite()) it.coerceIn(0f, 1f) else 0f
        }
        val radiusPx = with(drawScope) { shadow.radius.toPx() }
        if (
            effectiveAlpha <= 0.002f ||
            !radiusPx.isFinite() ||
            radiusPx <= 0.5f ||
            width <= 2f ||
            height <= 2f
        ) {
            return
        }

        val shader = agslShader
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && shader != null) {
            // Matches Skia BlurMaskFilter(radius, NORMAL): sigma = radius * 0.57735 + 0.5
            val sigma = (radiusPx * 0.57735f + 0.5f).coerceAtLeast(1f)
            val pad = (sigma * 3.0f).coerceAtLeast(radiusPx * 1.75f)
            shader.setFloatUniform("uRectCenter", left + width * 0.5f, top + height * 0.5f)
            shader.setFloatUniform("uHalfSize", width * 0.5f, height * 0.5f)
            shader.setFloatUniform("uCornerRadii", c0, c1, c2, c3)
            shader.setFloatUniform("uSigma", sigma)
            shader.setFloatUniform(
                "uShadowColor",
                shadow.color.red,
                shadow.color.green,
                shadow.color.blue,
                effectiveAlpha,
            )
            // Re-bind shader so Android 13-16 HWUI snapshots updated RuntimeShader uniforms.
            paint.shader = null
            paint.shader = shader
            paint.maskFilter = null
            paint.alpha = 255
            drawScope.drawIntoCanvas { canvas ->
                canvas.nativeCanvas.drawRect(
                    left - pad,
                    top - pad,
                    left + width + pad,
                    top + height + pad,
                    paint,
                )
            }
            return
        }

        val quantizedBlur = radiusPx.roundToInt().coerceIn(1, 160)
        if (quantizedBlur != cachedBlurKeyPx || cachedBlurFilter == null) {
            cachedBlurKeyPx = quantizedBlur
            cachedBlurFilter = BlurMaskFilter(quantizedBlur.toFloat(), BlurMaskFilter.Blur.NORMAL)
        }
        paint.shader = null
        paint.maskFilter = cachedBlurFilter
        paint.color = AndroidColor.argb(
            (effectiveAlpha * 255f).roundToInt().coerceIn(0, 255),
            (shadow.color.red * 255f).roundToInt().coerceIn(0, 255),
            (shadow.color.green * 255f).roundToInt().coerceIn(0, 255),
            (shadow.color.blue * 255f).roundToInt().coerceIn(0, 255),
        )
        drawScope.drawIntoCanvas { canvas ->
            canvas.nativeCanvas.drawRoundRect(
                left,
                top,
                left + width,
                top + height,
                c0,
                c0,
                paint,
            )
        }
    }
}

private fun resolveCornerRadiiInto(
    shape: Shape,
    size: Size,
    density: Density,
    out: FloatArray,
) {
    val maxR = min(size.width, size.height) * 0.5f
    if (shape == CircleShape || shape == ContinuousCapsule) {
        out[0] = maxR
        out[1] = maxR
        out[2] = maxR
        out[3] = maxR
        return
    }
    if (shape is CornerBasedShape) {
        out[0] = shape.topStart.toPx(size, density).coerceIn(0f, maxR)
        out[1] = shape.topEnd.toPx(size, density).coerceIn(0f, maxR)
        out[2] = shape.bottomEnd.toPx(size, density).coerceIn(0f, maxR)
        out[3] = shape.bottomStart.toPx(size, density).coerceIn(0f, maxR)
        return
    }
    out[0] = 0f
    out[1] = 0f
    out[2] = 0f
    out[3] = 0f
}

private val SharedVibrantColorFilter: ColorMatrixColorFilter by lazy {
    ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(1.5f) })
}

internal const val LIQUID_GLASS_ROUNDED_REFRACTION_AGSL: String = """
uniform shader content;
uniform float2 uSize;
uniform float2 uOffset;
uniform float4 uCornerRadii;
uniform float uRefractionHeight;
uniform float uRefractionAmount;
uniform float uDepthEffect;
uniform float uVibrancy;

float sdRoundedRect(float2 p, float2 b, float r) {
    float2 q = abs(p) - b + r;
    return min(max(q.x, q.y), 0.0) + length(max(q, 0.0)) - r;
}

float2 gradSdRoundedRect(float2 p, float2 b, float r) {
    float2 s = float2(p.x >= 0.0 ? 1.0 : -1.0, p.y >= 0.0 ? 1.0 : -1.0);
    float2 q = abs(p) - b + r;
    if (q.x > 0.0 || q.y > 0.0) {
        float2 mq = max(q, 0.0);
        float l = length(mq);
        return s * (l > 0.0001 ? mq / l : float2(0.0));
    }
    return q.x > q.y ? float2(s.x, 0.0) : float2(0.0, s.y);
}

half4 main(float2 coord) {
    float2 local = coord + uOffset;
    float2 halfSize = uSize * 0.5;
    float2 centered = local - halfSize;
    float r = centered.x < 0.0
        ? (centered.y < 0.0 ? uCornerRadii.x : uCornerRadii.w)
        : (centered.y < 0.0 ? uCornerRadii.y : uCornerRadii.z);
    r = min(r, min(halfSize.x, halfSize.y));
    float sd = sdRoundedRect(centered, halfSize, r);
    float2 sampleCoord = coord;
    if (sd < 0.0 && -sd < uRefractionHeight) {
        float h = max(uRefractionHeight, 1.0);
        float circleH = h + sd;
        float d = (1.0 - sqrt(max(0.0, 1.0 - (circleH * circleH) / (h * h)))) * uRefractionAmount;
        float2 g = gradSdRoundedRect(centered, halfSize, r);
        float cLen = length(centered);
        float2 depthDir = cLen > 0.0001 ? (centered / cLen) : float2(0.0);
        float2 dir = g + uDepthEffect * depthDir;
        float dirLen = length(dir);
        float2 unitDir = dirLen > 0.0001 ? (dir / dirLen) : float2(0.0);
        sampleCoord = coord + d * unitDir;
    }
    half4 sampled = content.eval(sampleCoord);
    if (uVibrancy > 0.5) {
        half luma = dot(sampled.rgb, half3(0.213, 0.715, 0.072));
        sampled.rgb = clamp(mix(half3(luma), sampled.rgb, 1.5), half3(0.0), half3(sampled.a));
    }
    return sampled;
}
"""

internal const val LIQUID_GLASS_EXTERIOR_SHADOW_AGSL: String = """
uniform float2 uRectCenter;
uniform float2 uHalfSize;
uniform float4 uCornerRadii;
uniform float uSigma;
uniform float4 uShadowColor;

float sdRoundedRect(float2 p, float2 b, float r) {
    float2 q = abs(p) - max(b - float2(r), float2(0.0));
    return length(max(q, float2(0.0))) + min(max(q.x, q.y), 0.0) - r;
}

float erfApprox(float x) {
    float s = sign(x);
    float a = abs(x);
    float t = 1.0 / (1.0 + 0.3275911 * a);
    float poly = (((((1.061405429 * t - 1.453152027) * t) + 1.421413741) * t - 0.284496736) * t + 0.254829592) * t;
    return s * (1.0 - poly * exp(-a * a));
}

half4 main(float2 coord) {
    float2 p = coord - uRectCenter;
    float r = p.x < 0.0
        ? (p.y < 0.0 ? uCornerRadii.x : uCornerRadii.w)
        : (p.y < 0.0 ? uCornerRadii.y : uCornerRadii.z);
    r = min(r, min(uHalfSize.x, uHalfSize.y));
    float sdf = sdRoundedRect(p, uHalfSize, r);
    if (sdf <= -0.75) {
        return half4(0.0);
    }
    float s = max(uSigma, 1.0);
    float falloff = 0.5 * (1.0 - erfApprox(sdf / (s * 1.41421356)));
    float exterior = smoothstep(-0.75, 0.5, sdf);
    float a = clamp(uShadowColor.a * falloff * exterior, 0.0, 1.0);
    return half4(uShadowColor.rgb * a, a);
}
"""

private val ReusableBackdropAlphaPaint: ThreadLocal<Paint> = object : ThreadLocal<Paint>() {
    override fun initialValue(): Paint = Paint()
}
