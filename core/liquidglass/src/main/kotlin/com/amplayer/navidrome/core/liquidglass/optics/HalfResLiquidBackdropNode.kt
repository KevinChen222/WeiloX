package com.amplayer.navidrome.core.liquidglass.optics

import android.graphics.RenderEffect as AndroidRenderEffect
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.GlobalPositionAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.node.requireGraphicsContext
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.core.liquidglass.tuning.LiquidGlassFaceRecipe
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

internal class HalfResLiquidBackdropElement(
    val backdrop: LiquidBackdrop,
    val sharedBlurredBackdrop: SharedBlurredBackdrop?,
    val shape: () -> Shape,
    val effects: Density.(Size) -> LiquidBackdropEffects,
    val defaultIsDark: Boolean,
    val defaultIsOled: Boolean,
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
        defaultIsDark = defaultIsDark,
        defaultIsOled = defaultIsOled,
        canSampleBackdrop = canSampleBackdrop,
        backdropAlpha = backdropAlpha,
        onDrawBehind = onDrawBehind,
        onDrawSurface = onDrawSurface,
        onDrawFront = onDrawFront,
    )

    override fun update(node: HalfResLiquidBackdropNode) {
        val backdropChanged = node.backdrop !== backdrop ||
            node.sharedBlurredBackdrop !== sharedBlurredBackdrop ||
            node.defaultIsDark != defaultIsDark ||
            node.defaultIsOled != defaultIsOled
        if (node.sharedBlurredBackdrop !== sharedBlurredBackdrop) {
            node.sharedBlurredBackdrop?.unregisterCapsule(node)
        }
        node.backdrop = backdrop
        node.sharedBlurredBackdrop = sharedBlurredBackdrop
        node.shape = shape
        node.effects = effects
        node.defaultIsDark = defaultIsDark
        node.defaultIsOled = defaultIsOled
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
            defaultIsDark == other.defaultIsDark &&
            defaultIsOled == other.defaultIsOled &&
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
        result = 31 * result + defaultIsDark.hashCode()
        result = 31 * result + defaultIsOled.hashCode()
        result = 31 * result + (canSampleBackdrop?.hashCode() ?: 0)
        result = 31 * result + (backdropAlpha?.hashCode() ?: 0)
        result = 31 * result + (onDrawBehind?.hashCode() ?: 0)
        result = 31 * result + (onDrawSurface?.hashCode() ?: 0)
        result = 31 * result + (onDrawFront?.hashCode() ?: 0)
        return result
    }
}

internal class HalfResLiquidBackdropNode(
    var backdrop: LiquidBackdrop,
    var sharedBlurredBackdrop: SharedBlurredBackdrop?,
    var shape: () -> Shape,
    var effects: Density.(Size) -> LiquidBackdropEffects,
    var defaultIsDark: Boolean,
    var defaultIsOled: Boolean,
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
    private var planarFaceShader: RuntimeShader? = null
    private var varBlurHFast: RuntimeShader? = null
    private var varBlurVFast: RuntimeShader? = null
    private var varBlurHHigh: RuntimeShader? = null
    private var varBlurVHigh: RuntimeShader? = null
    private var cachedEffect: RenderEffect? = null
    private var cachedEffectValid: Boolean = false
    private var cachedEffectScale: Float = Float.NaN
    private var cachedEffectScaledW: Int = -1
    private var cachedEffectScaledH: Int = -1
    private var cachedEffectLayerW: Int = -1
    private var cachedEffectLayerH: Int = -1
    private var cachedEffectPad: Int = -1
    private var cachedEffectBlurKey: Int = -1
    private var cachedEffectEdgeClearKey: Int = -1
    private var cachedEffectEdgeFadeKey: Int = -1
    private var cachedEffectHighTap: Boolean = false
    private var cachedEffectRefrHKey: Int = -1
    private var cachedEffectRefrAmtKey: Int = -1
    private var cachedEffectOuterHKey: Int = -1
    private var cachedEffectOuterAmtKey: Int = -1
    private var cachedEffectOuterOpacityKey: Int = -1
    private var cachedEffectOuterBandKey: Int = -1
    private var cachedEffectFaceKey: Int = -1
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
        planarFaceShader = null
        varBlurHFast = null
        varBlurVFast = null
        varBlurHHigh = null
        varBlurVHigh = null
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
                        val isLargeFace = (min(width, height) / density) > LiquidGlassFaceRecipe.LARGE_FACE_MIN_DIM_DP
                        val resolvedFace = fx.faceRecipe ?: if (fx.applyVibrancy) {
                            LiquidGlassFaceRecipe.resolve(
                                isDark = defaultIsDark,
                                isOled = defaultIsOled,
                                isLarge = isLargeFace,
                            )
                        } else {
                            LiquidGlassFaceRecipe.Disabled
                        }
                        val safeOuterH = if (safe.applyLens && fx.outerRefractionHeightPx.isFinite()) {
                            fx.outerRefractionHeightPx.coerceAtLeast(0f)
                        } else {
                            0f
                        }
                        val safeOuterAmt = if (safe.applyLens && fx.outerRefractionAmountPx.isFinite()) {
                            fx.outerRefractionAmountPx.coerceAtLeast(0f)
                        } else {
                            0f
                        }
                        val safeOuterOpacity = if (safe.applyLens && fx.outerRefractionOpacity.isFinite()) {
                            fx.outerRefractionOpacity.coerceIn(0f, 1f)
                        } else {
                            0f
                        }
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
                                val outerH = safeOuterH * combinedScale
                                val outerAmt = safeOuterAmt * combinedScale
                                val outerBandPx = (1.dp.toPx() * combinedScale).coerceAtLeast(0.5f)
                                val edgeBand = resolveEdgeClearBlurBand(min(slotW, slotH), density)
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
                                    outerRefrH = outerH,
                                    outerRefrAmt = outerAmt,
                                    outerOpacity = safeOuterOpacity,
                                    outerBandPx = outerBandPx,
                                    faceRecipe = resolvedFace,
                                    edgeClearPx = edgeBand.clearRimPx,
                                    edgeFadeEndPx = edgeBand.fadeEndPx,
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
                                    allowHalfRes = !(
                                        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                                            safe.blurRadiusPx > LIQUID_GLASS_MIN_BLUR_PX
                                        ),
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
                                    scaledOuterH = safeOuterH * samplingScale,
                                    scaledOuterAmt = safeOuterAmt * samplingScale,
                                    outerOpacity = safeOuterOpacity,
                                    scaledOuterBand = (1.dp.toPx() * samplingScale).coerceAtLeast(0.5f),
                                    faceRecipe = resolvedFace,
                                    applyLens = safe.applyLens,
                                    depthEffect = fx.depthEffect,
                                    applyVibrancy = fx.applyVibrancy,
                                    radii = cornerRadiiBuf,
                                    density = density,
                                    layerW = layerW,
                                    layerH = layerH,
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
            val sharedStrip = sharedBlurredBackdrop
            if (
                sharedStrip != null &&
                shouldUnregisterCapsuleFromSharedStrip(
                    registeredInSharedStrip = registeredInSharedStrip,
                    isSourceEnabled = rawBackdrop.isSourceEnabled,
                    hasStripRecorded = sharedStrip.hasRecorded,
                )
            ) {
                sharedStrip.unregisterCapsule(this@HalfResLiquidBackdropNode)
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
        scaledOuterH: Float,
        scaledOuterAmt: Float,
        outerOpacity: Float,
        scaledOuterBand: Float,
        faceRecipe: LiquidGlassFaceRecipe,
        applyLens: Boolean,
        depthEffect: Boolean,
        applyVibrancy: Boolean,
        radii: FloatArray,
        density: Float,
        layerW: Int,
        layerH: Int,
    ): RenderEffect? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return null
        val blurKey = (scaledBlur * 4f).roundToInt()
        val refrHKey = (scaledRefrH * 4f).roundToInt()
        val refrAmtKey = (scaledRefrAmt * 4f).roundToInt()
        val outerHKey = (scaledOuterH * 4f).roundToInt()
        val outerAmtKey = (scaledOuterAmt * 4f).roundToInt()
        val outerOpacityKey = (outerOpacity * 200f).roundToInt()
        val outerBandKey = (scaledOuterBand * 4f).roundToInt()
        val faceKey = if (applyVibrancy && faceRecipe.enabled) faceRecipe.quantizedHashKey() else 0
        val c0 = radii[0] * samplingScale
        val c1 = radii[1] * samplingScale
        val c2 = radii[2] * samplingScale
        val c3 = radii[3] * samplingScale
        val c0Key = (c0 * 4f).roundToInt()
        val c1Key = (c1 * 4f).roundToInt()
        val c2Key = (c2 * 4f).roundToInt()
        val c3Key = (c3 * 4f).roundToInt()
        val sigma = computeVariableBlurSigmaPx(scaledBlur)
        val highTap = shouldUseHighTapVariableBlur(sigma)
        val edgeBand = resolveEdgeClearBlurBand(min(scaledW.toFloat(), scaledH.toFloat()), density)
        val edgeClearKey = (edgeBand.clearRimPx * 4f).roundToInt()
        val edgeFadeKey = (edgeBand.fadeEndPx * 4f).roundToInt()

        if (
            cachedEffectValid &&
            cachedEffectScale == samplingScale &&
            cachedEffectScaledW == scaledW &&
            cachedEffectScaledH == scaledH &&
            cachedEffectLayerW == layerW &&
            cachedEffectLayerH == layerH &&
            cachedEffectPad == scaledPad &&
            cachedEffectBlurKey == blurKey &&
            cachedEffectEdgeClearKey == edgeClearKey &&
            cachedEffectEdgeFadeKey == edgeFadeKey &&
            cachedEffectHighTap == highTap &&
            cachedEffectRefrHKey == refrHKey &&
            cachedEffectRefrAmtKey == refrAmtKey &&
            cachedEffectOuterHKey == outerHKey &&
            cachedEffectOuterAmtKey == outerAmtKey &&
            cachedEffectOuterOpacityKey == outerOpacityKey &&
            cachedEffectOuterBandKey == outerBandKey &&
            cachedEffectFaceKey == faceKey &&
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
        val effectiveFaceActive = applyVibrancy && faceRecipe.enabled
        val faceFusedIntoLens = effectiveFaceActive && shader != null

        var current: AndroidRenderEffect? = null
        if (scaledBlur > 0.05f) {
            val variableBlur = runCatching {
                val hShader = if (highTap) {
                    varBlurHHigh ?: RuntimeShader(LIQUID_GLASS_VAR_BLUR_HIGH_AGSL).also { varBlurHHigh = it }
                } else {
                    varBlurHFast ?: RuntimeShader(LIQUID_GLASS_VAR_BLUR_FAST_AGSL).also { varBlurHFast = it }
                }
                val vShader = if (highTap) {
                    varBlurVHigh ?: RuntimeShader(LIQUID_GLASS_VAR_BLUR_HIGH_AGSL).also { varBlurVHigh = it }
                } else {
                    varBlurVFast ?: RuntimeShader(LIQUID_GLASS_VAR_BLUR_FAST_AGSL).also { varBlurVFast = it }
                }
                configureVariableBlurShader(
                    shader = hShader,
                    scaledW = scaledW,
                    scaledH = scaledH,
                    scaledPad = scaledPad,
                    radii = floatArrayOf(c0, c1, c2, c3),
                    layerW = layerW,
                    layerH = layerH,
                    sigma = sigma,
                    edgeBand = edgeBand,
                    dirX = 1f,
                    dirY = 0f,
                )
                configureVariableBlurShader(
                    shader = vShader,
                    scaledW = scaledW,
                    scaledH = scaledH,
                    scaledPad = scaledPad,
                    radii = floatArrayOf(c0, c1, c2, c3),
                    layerW = layerW,
                    layerH = layerH,
                    sigma = sigma,
                    edgeBand = edgeBand,
                    dirX = 0f,
                    dirY = 1f,
                )
                val hEffect = AndroidRenderEffect.createRuntimeShaderEffect(hShader, "content")
                val vEffect = AndroidRenderEffect.createRuntimeShaderEffect(vShader, "content")
                AndroidRenderEffect.createChainEffect(vEffect, hEffect)
            }.getOrNull()
            current = variableBlur ?: AndroidRenderEffect.createBlurEffect(
                scaledBlur,
                scaledBlur,
                Shader.TileMode.CLAMP,
            )
        }
        if (shader != null) {
            shader.setFloatUniform("uSize", scaledW.toFloat(), scaledH.toFloat())
            shader.setFloatUniform("uOffset", -scaledPad.toFloat(), -scaledPad.toFloat())
            shader.setFloatUniform("uCornerRadii", c0, c1, c2, c3)
            shader.setFloatUniform("uRefractionHeight", scaledRefrH)
            shader.setFloatUniform("uRefractionAmount", -scaledRefrAmt)
            shader.setFloatUniform("uDepthEffect", if (depthEffect) 1f else 0f)
            shader.setFloatUniform("uOuterLens", scaledOuterH, scaledOuterAmt, outerOpacity, scaledOuterBand)
            shader.setFloatUniform(
                "uFaceParams",
                faceRecipe.saturation,
                faceRecipe.black,
                faceRecipe.white,
                faceRecipe.lumaRollOff,
            )
            shader.setFloatUniform(
                "uFaceFill",
                faceRecipe.faceFillRed,
                faceRecipe.faceFillGreen,
                faceRecipe.faceFillBlue,
                faceRecipe.faceFillAlpha,
            )
            shader.setFloatUniform("uVibrancy", if (faceFusedIntoLens) 1f else 0f)
            val lensEffect = AndroidRenderEffect.createRuntimeShaderEffect(shader, "content")
            current = if (current != null) {
                AndroidRenderEffect.createChainEffect(lensEffect, current)
            } else {
                lensEffect
            }
        } else if (effectiveFaceActive) {
            val planarShader = planarFaceShader ?: runCatching {
                RuntimeShader(LIQUID_GLASS_PLANAR_FACE_AGSL)
            }.getOrNull()?.also { planarFaceShader = it }
            if (planarShader != null) {
                planarShader.setFloatUniform(
                    "uFaceParams",
                    faceRecipe.saturation,
                    faceRecipe.black,
                    faceRecipe.white,
                    faceRecipe.lumaRollOff,
                )
                planarShader.setFloatUniform(
                    "uFaceFill",
                    faceRecipe.faceFillRed,
                    faceRecipe.faceFillGreen,
                    faceRecipe.faceFillBlue,
                    faceRecipe.faceFillAlpha,
                )
                val faceEffect = AndroidRenderEffect.createRuntimeShaderEffect(planarShader, "content")
                current = if (current != null) {
                    AndroidRenderEffect.createChainEffect(faceEffect, current)
                } else {
                    faceEffect
                }
            }
        }

        val composed = current?.asComposeRenderEffect()
        cachedEffect = composed
        cachedEffectValid = true
        cachedEffectScale = samplingScale
        cachedEffectScaledW = scaledW
        cachedEffectScaledH = scaledH
        cachedEffectLayerW = layerW
        cachedEffectLayerH = layerH
        cachedEffectPad = scaledPad
        cachedEffectBlurKey = blurKey
        cachedEffectEdgeClearKey = edgeClearKey
        cachedEffectEdgeFadeKey = edgeFadeKey
        cachedEffectHighTap = highTap
        cachedEffectRefrHKey = refrHKey
        cachedEffectRefrAmtKey = refrAmtKey
        cachedEffectOuterHKey = outerHKey
        cachedEffectOuterAmtKey = outerAmtKey
        cachedEffectOuterOpacityKey = outerOpacityKey
        cachedEffectOuterBandKey = outerBandKey
        cachedEffectFaceKey = faceKey
        cachedEffectDepth = depthEffect
        cachedEffectVibrancy = applyVibrancy
        cachedEffectApplyLens = applyLens
        cachedEffectC0Key = c0Key
        cachedEffectC1Key = c1Key
        cachedEffectC2Key = c2Key
        cachedEffectC3Key = c3Key
        return composed
    }

    private fun configureVariableBlurShader(
        shader: RuntimeShader,
        scaledW: Int,
        scaledH: Int,
        scaledPad: Int,
        radii: FloatArray,
        layerW: Int,
        layerH: Int,
        sigma: Float,
        edgeBand: EdgeClearBlurBand,
        dirX: Float,
        dirY: Float,
    ) {
        shader.setFloatUniform("uSize", scaledW.toFloat(), scaledH.toFloat())
        shader.setFloatUniform("uOffset", -scaledPad.toFloat(), -scaledPad.toFloat())
        shader.setFloatUniform("uCornerRadii", radii[0], radii[1], radii[2], radii[3])
        shader.setFloatUniform("uLayerBounds", layerW - 1f, layerH - 1f)
        shader.setFloatUniform("uMaxSigma", sigma)
        shader.setFloatUniform("uEdgeClearPx", edgeBand.clearRimPx)
        shader.setFloatUniform("uEdgeFadeEndPx", edgeBand.fadeEndPx)
        shader.setFloatUniform("uDir", dirX, dirY)
    }
}
