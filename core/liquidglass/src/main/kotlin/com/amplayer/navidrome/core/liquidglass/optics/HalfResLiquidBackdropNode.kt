package com.amplayer.navidrome.core.liquidglass.optics

import android.graphics.RenderEffect as AndroidRenderEffect
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import android.view.View
import android.view.ViewTreeObserver
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.layer.CompositingStrategy as LayerCompositingStrategy
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.GlobalPositionAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.node.requireDensity
import androidx.compose.ui.node.requireGraphicsContext
import androidx.compose.ui.node.requireLayoutDirection
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.core.liquidglass.tokens.DynamicGlassTint
import com.amplayer.navidrome.core.liquidglass.tuning.LiquidGlassFaceRecipe
import kotlin.math.abs
import kotlin.math.ceil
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
        val sourceBackdropChanged = node.backdrop !== backdrop
        val backdropChanged = sourceBackdropChanged ||
            node.sharedBlurredBackdrop !== sharedBlurredBackdrop ||
            node.defaultIsDark != defaultIsDark ||
            node.defaultIsOled != defaultIsOled
        if (sourceBackdropChanged) {
            node.backdrop.raw.consumerRegistry.unregister(node)
        }
        if (node.sharedBlurredBackdrop !== sharedBlurredBackdrop) {
            node.sharedBlurredBackdrop?.unregisterCapsule(node)
        }
        node.backdrop = backdrop
        if (sourceBackdropChanged && node.isAttached) {
            backdrop.raw.consumerRegistry.register(node)
        }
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
            node.invalidateStandaloneRecordCache()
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
) : Modifier.Node(), DrawModifierNode, GlobalPositionAwareModifierNode,
    CompositionLocalConsumerModifierNode, Layer0BackdropConsumer {

    private val bakedBackdropLayers = BakedOffscreenLayerPair()
    private var halfBlurLayer: GraphicsLayer? = null
    private val standaloneRecordCache = BackdropLayerRecordCache()
    private val standaloneFrozen = StandaloneFrozenBackdropState()
    private var attachedView: View? = null
    private var registeredInSharedStripOnLastDraw: Boolean = false
    private var lastDrawCanSampleStandalone: Boolean = false
    private var didRefreshStandaloneOnPreDraw: Boolean = false
    private val sharedSlotBakedCallback: () -> Unit = { if (isAttached) invalidateDraw() }
    private var targetCoordinates: LayoutCoordinates? = null
    private var lastPosInWindow: Offset = Offset.Unspecified
    private var lastCoordSize: IntSize = IntSize.Zero

    private val cornerRadiiBuf = FloatArray(4)
    private val fallbackClipPath = Path()
    private var cachedClipPath: Path? = null
    private var cachedClipShape: Shape? = null
    private var cachedClipWidth: Float = Float.NaN
    private var cachedClipHeight: Float = Float.NaN
    private var cachedClipLayoutDirection: LayoutDirection? = null
    private var cachedClipDensity: Float = Float.NaN
    private var cachedClipFontScale: Float = Float.NaN

    private var lensShader: RuntimeShader? = null
    private var planarFaceShader: RuntimeShader? = null
    private var pyramidMask1: RuntimeShader? = null
    private var pyramidMask2: RuntimeShader? = null
    private var cachedFullBlurKey: Int = -1
    private var cachedFullMidBlur: AndroidRenderEffect? = null
    private var cachedFullDeepBlur: AndroidRenderEffect? = null
    private var cachedHalfBlurKey: Int = -1
    private var cachedHalfMidBlur: AndroidRenderEffect? = null
    private var cachedHalfDeepBlur: AndroidRenderEffect? = null

    private var cachedHalfOverlayEffect: RenderEffect? = null
    private var cachedHalfOverlayValid: Boolean = false
    private var cachedHalfOverlayWKey: Int = -1
    private var cachedHalfOverlayHKey: Int = -1
    private var cachedHalfOverlayPadKey: Int = -1
    private var cachedHalfOverlayLayerW: Int = -1
    private var cachedHalfOverlayLayerH: Int = -1
    private var cachedHalfOverlayBlurKey: Int = -1
    private var cachedHalfOverlayEdgeClearKey: Int = -1
    private var cachedHalfOverlayEdgeFadeKey: Int = -1
    private var cachedHalfOverlayC0Key: Int = -1
    private var cachedHalfOverlayC1Key: Int = -1
    private var cachedHalfOverlayC2Key: Int = -1
    private var cachedHalfOverlayC3Key: Int = -1

    private var cachedEffect: RenderEffect? = null
    private var cachedEffectValid: Boolean = false
    private var cachedEffectIncludeBlur: Boolean = false
    private var cachedEffectScale: Float = Float.NaN
    private var cachedEffectScaledW: Int = -1
    private var cachedEffectScaledH: Int = -1
    private var cachedEffectLayerW: Int = -1
    private var cachedEffectLayerH: Int = -1
    private var cachedEffectPad: Int = -1
    private var cachedEffectBlurKey: Int = -1
    private var cachedEffectEdgeClearKey: Int = -1
    private var cachedEffectEdgeFadeKey: Int = -1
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

    private val preDrawListener = ViewTreeObserver.OnPreDrawListener {
        didRefreshStandaloneOnPreDraw = false
        val rawSource = backdrop.raw
        val layerW = standaloneRecordCache.recordedLayerWidth
        val layerH = standaloneRecordCache.recordedLayerHeight
        if (shouldRefreshStandaloneBackdropOnPreDraw(
                isAttached, registeredInSharedStripOnLastDraw, lastDrawCanSampleStandalone, standaloneRecordCache.isRecorded,
                layerW, layerH, LiquidBackdropRecordingGuard.isRecording(backdrop.recordingToken),
                canSampleFreezableBackdrop(rawSource.isSourceEnabled, rawSource.hasRecorded, rawSource.graphicsLayer.isReleased),
                rawSource.layer0DrawEpoch, standaloneRecordCache.recordedLayer0DrawEpoch,
                System.nanoTime(), rawSource.layer0ActiveUntilNs, rawSource.isRecordingFrozen,
            )
        ) {
            val baked = bakedBackdropLayers.currentBaked
            val src = bakedBackdropLayers.currentSource
            if (baked != null && !baked.isReleased && src != null && !src.isReleased) {
                val hadFrozen = standaloneFrozen.frozenBitmap != null; standaloneFrozen.invalidate(); if (hadFrozen) invalidateDraw()
                baked.record(density = requireDensity(), layoutDirection = requireLayoutDirection(), size = IntSize(layerW, layerH)) { drawLayer(src) }
                standaloneRecordCache.markPreDrawRefreshed(rawSource.layer0DrawEpoch)
                didRefreshStandaloneOnPreDraw = true
            }
        } else if (isAttached && !registeredInSharedStripOnLastDraw && lastDrawCanSampleStandalone && standaloneRecordCache.isRecorded && rawSource.layer0DrawEpoch == standaloneRecordCache.recordedLayer0DrawEpoch) {
            standaloneFrozen.maybeCapture(
                coroutineScope, isAttached, registeredInSharedStripOnLastDraw, lastDrawCanSampleStandalone, standaloneRecordCache.isRecorded,
                bakedBackdropLayers.currentBaked, rawSource, layerW, layerH, requireDensity(), requireLayoutDirection(),
                { isAttached && !registeredInSharedStripOnLastDraw && lastDrawCanSampleStandalone && standaloneRecordCache.isRecorded },
                ::invalidateDraw,
            )
        }
        true
    }

    override fun onAttach() {
        backdrop.raw.consumerRegistry.register(this)
        val view = runCatching { currentValueOf(LocalView) }.getOrNull(); attachedView = view
        val vto = view?.viewTreeObserver; if (vto != null && vto.isAlive) vto.addOnPreDrawListener(preDrawListener)
    }

    override fun onDetach() {
        standaloneFrozen.release()
        val vto = attachedView?.viewTreeObserver; if (vto != null && vto.isAlive) vto.removeOnPreDrawListener(preDrawListener)
        attachedView = null; backdrop.raw.consumerRegistry.unregister(this); sharedBlurredBackdrop?.unregisterCapsule(this)
        registeredInSharedStripOnLastDraw = false; lastDrawCanSampleStandalone = false; didRefreshStandaloneOnPreDraw = false
        val graphicsContext = requireGraphicsContext()
        bakedBackdropLayers.release(graphicsContext)
        halfBlurLayer?.let { graphicsContext.releaseGraphicsLayer(it) }; halfBlurLayer = null
        targetCoordinates = null; lastPosInWindow = Offset.Unspecified; lastCoordSize = IntSize.Zero
        cachedClipPath = null; cachedClipShape = null; cachedClipWidth = Float.NaN; cachedClipHeight = Float.NaN
        cachedClipLayoutDirection = null; cachedClipDensity = Float.NaN; cachedClipFontScale = Float.NaN
        cachedEffect = null; cachedEffectValid = false; cachedHalfOverlayEffect = null; cachedHalfOverlayValid = false
        cachedFullBlurKey = -1; cachedFullMidBlur = null; cachedFullDeepBlur = null
        cachedHalfBlurKey = -1; cachedHalfMidBlur = null; cachedHalfDeepBlur = null
        lensShader = null; planarFaceShader = null; pyramidMask1 = null; pyramidMask2 = null
        standaloneRecordCache.invalidate()
    }

    internal fun invalidateStandaloneRecordCache() { standaloneFrozen.invalidate(); standaloneRecordCache.invalidate() }

    override fun onLayer0Draw(layer0DrawEpoch: Long) {
        if (!isAttached || registeredInSharedStripOnLastDraw || standaloneRecordCache.matchesLayer0DrawEpoch(layer0DrawEpoch)) return
        standaloneFrozen.invalidate(); invalidateDraw()
    }

    override fun onLayer0Invalidated() {
        if (!isAttached || registeredInSharedStripOnLastDraw) return
        standaloneFrozen.invalidate(); standaloneRecordCache.invalidate(); invalidateDraw()
    }

    private fun obtainOrCreateHalfBlurLayer(): GraphicsLayer? {
        val existing = halfBlurLayer
        if (existing != null && !existing.isReleased) return existing
        if (!isAttached) return null
        return requireGraphicsContext().createGraphicsLayer().apply {
            compositingStrategy = LayerCompositingStrategy.Auto
        }.also { halfBlurLayer = it }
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
            lastPosInWindow = pos; lastCoordSize = sz; standaloneFrozen.invalidate(); invalidateDraw()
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
            registeredInSharedStripOnLastDraw = false; lastDrawCanSampleStandalone = false; didRefreshStandaloneOnPreDraw = false
            standaloneFrozen.invalidate(); sharedBlurredBackdrop?.unregisterCapsule(this); drawContent(); onDrawFront?.invoke(this); return
        }

        val currentShape = shape()
        resolveCornerRadiiInto(currentShape, size, this, cornerRadiiBuf)
        val activeClipPath = resolveClipPath(currentShape, size, layoutDirection, this)

        val rawBackdrop = backdrop.raw
        val sourceCoords = rawBackdrop.layerCoordinates
        val targetCoords = targetCoordinates
        val isRecordingSelf = LiquidBackdropRecordingGuard.isRecording(backdrop.recordingToken)
        val callerAllowsSampling = canSampleBackdrop?.invoke(this) ?: true
        val isBackdropReady = canSampleFreezableBackdrop(rawBackdrop.isSourceEnabled, rawBackdrop.hasRecorded, rawBackdrop.graphicsLayer.isReleased) &&
            sourceCoords != null && sourceCoords.isAttached && targetCoords != null && targetCoords.isAttached
        val canSample = !isRecordingSelf && isBackdropReady && callerAllowsSampling
        val rawAlpha = if (!isRecordingSelf && callerAllowsSampling) {
            (backdropAlpha?.invoke(this) ?: 1f).let { if (it.isFinite()) it.coerceIn(0f, 1f) else 0f }
        } else {
            0f
        }
        val alpha = if (canSample) rawAlpha else 0f

        clipPath(activeClipPath) {
            var registeredInSharedStrip = false
            var keepSlotRegistered = false
            var sampledStandalone = false
            if (shouldDrawUnreadyBackdropFallbackFill(callerAllowsSampling, isRecordingSelf, isBackdropReady, rawAlpha)) {
                val fill = DynamicGlassTint.resolveStaticFallbackFill(defaultIsDark, defaultIsOled)
                drawRect(color = fill.copy(alpha = (fill.alpha * rawAlpha).coerceIn(0f, 1f)))
            }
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
                                val registration = shared.registerOrUpdateCapsuleForDraw(
                                    owner = this@HalfResLiquidBackdropNode,
                                    rectLeft = slotLeft, rectTop = slotTop, rectWidth = slotW, rectHeight = slotH,
                                    c0 = cornerRadiiBuf[0] * combinedScale, c1 = cornerRadiiBuf[1] * combinedScale,
                                    c2 = cornerRadiiBuf[2] * combinedScale, c3 = cornerRadiiBuf[3] * combinedScale,
                                    refrH = refrH, refrAmtSigned = refrAmtSigned,
                                    depthEffect = if (fx.depthEffect) 1f else 0f,
                                    applyVibrancy = if (fx.applyVibrancy) 1f else 0f,
                                    outerRefrH = outerH, outerRefrAmt = outerAmt,
                                    outerOpacity = safeOuterOpacity, outerBandPx = outerBandPx,
                                    faceRecipe = resolvedFace,
                                    edgeClearPx = edgeBand.clearRimPx, edgeFadeEndPx = edgeBand.fadeEndPx,
                                    onSlotBaked = sharedSlotBakedCallback,
                                )
                                keepSlotRegistered = registration != SharedCapsuleRegistrationStatus.REJECTED
                                if (registration == SharedCapsuleRegistrationStatus.READY_TO_BLIT) {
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
                                            val frozenStrip = if (rawBackdrop.isRecordingFrozen) shared.frozenBakedBitmap else null
                                            if (frozenStrip != null) drawImage(frozenStrip) else drawLayer(sharedLayer)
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
                            val graphicsContext = requireGraphicsContext()
                            val safeLayer = bakedBackdropLayers.obtainSource(isAttached, graphicsContext)
                            val bakedLayer = bakedBackdropLayers.obtainBaked(isAttached, graphicsContext)
                            if (safeLayer != null && bakedLayer != null) {
                                // Keep L0 (sharp clear rim) & lens at 1.0x while running L1/L2
                                // Gaussian pyramid levels at 0.5x whenever blur >= 8px.
                                val samplingScale = 1f
                                val scaledW = ceil(width * samplingScale).toInt().coerceAtLeast(1)
                                val scaledH = ceil(height * samplingScale).toInt().coerceAtLeast(1)
                                val scaledBlur = safe.blurRadiusPx * samplingScale
                                val scaledPad = if (scaledBlur > 0f) ceil(scaledBlur).toInt().coerceAtLeast(1) else 0
                                val layerW = scaledW + scaledPad * 2
                                val layerH = scaledH + scaledPad * 2

                                val blurScale = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                    resolvePyramidBlurLayerScale(
                                        fullBlurPx = scaledBlur,
                                        chromaticAberration = fx.chromaticAberration,
                                    )
                                } else {
                                    1f
                                }
                                val halfW = ceil(layerW * blurScale).toInt().coerceAtLeast(1)
                                val halfH = ceil(layerH * blurScale).toInt().coerceAtLeast(1)
                                val halfLayer = if (blurScale < 0.99f) obtainOrCreateHalfBlurLayer() else null
                                val halfOverlayEffect = if (halfLayer != null && blurScale < 0.99f) {
                                    obtainCachedHalfBlurOverlayEffect(
                                        scaledW, scaledH, scaledPad, scaledBlur, blurScale, cornerRadiiBuf, density, halfW, halfH,
                                    )
                                } else null
                                val useTwoTierHalfBlur = halfLayer != null && halfOverlayEffect != null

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
                                    includePyramidBlur = !useTwoTierHalfBlur,
                                )
                                recordCachedBackdropLayers(
                                    cache = standaloneRecordCache,
                                    bakedLayer = bakedLayer,
                                    sourceLayer = safeLayer,
                                    backdrop = backdrop,
                                    sourceCoords = safeSourceCoords,
                                    targetCoords = safeTargetCoords,
                                    width = width,
                                    height = height,
                                    samplingScale = samplingScale,
                                    layerW = layerW,
                                    layerH = layerH,
                                    scaledPad = scaledPad,
                                    alpha = alpha,
                                    primaryEffect = renderEffect,
                                    halfLayer = if (useTwoTierHalfBlur) halfLayer else null,
                                    halfOverlayEffect = if (useTwoTierHalfBlur) halfOverlayEffect else null,
                                    halfW = halfW,
                                    halfH = halfH,
                                    blurScale = blurScale,
                                    alreadyRefreshedThisFrame = didRefreshStandaloneOnPreDraw,
                                )
                                val frozenStandaloneBmp = standaloneFrozen.syncDrawAndResolveBitmap(
                                    safeSourceCoords, safeTargetCoords, width, height, layerW, layerH, alpha,
                                    renderEffect, if (useTwoTierHalfBlur) halfOverlayEffect else null,
                                    rawBackdrop.isRecordingFrozen, rawBackdrop.layer0DrawEpoch,
                                )
                                sampledStandalone = true

                                val invScale = 1f / samplingScale
                                withTransform({
                                    scale(scaleX = invScale, scaleY = invScale, pivot = Offset.Zero)
                                    translate(left = -scaledPad.toFloat(), top = -scaledPad.toFloat())
                                }) {
                                    if (frozenStandaloneBmp != null) drawImage(frozenStandaloneBmp, alpha = alpha) else drawLayer(bakedLayer)
                                }
                                if (frozenStandaloneBmp == null && rawBackdrop.isRecordingFrozen && standaloneRecordCache.isRecorded) {
                                    standaloneFrozen.maybeCapture(
                                        coroutineScope, isAttached, false, true, true, bakedLayer, rawBackdrop, layerW, layerH,
                                        this, layoutDirection,
                                        { isAttached && !registeredInSharedStripOnLastDraw && lastDrawCanSampleStandalone && standaloneRecordCache.isRecorded },
                                        ::invalidateDraw,
                                    )
                                }
                            }
                        }
                    }
                }
            }
            registeredInSharedStripOnLastDraw = registeredInSharedStrip
            lastDrawCanSampleStandalone = sampledStandalone
            if (!sampledStandalone) standaloneFrozen.invalidate()
            didRefreshStandaloneOnPreDraw = false
            val sharedStrip = sharedBlurredBackdrop
            if (sharedStrip != null && shouldUnregisterCapsuleFromSharedStrip(keepSlotRegistered, rawBackdrop.isSourceEnabled, sharedStrip.hasRecorded)) {
                sharedStrip.unregisterCapsule(this@HalfResLiquidBackdropNode)
            }
            onDrawSurface?.invoke(this)
        }

        drawContent()
        onDrawFront?.invoke(this)
    }

    /**
     * Resolves and caches the exact clip [Path] for [shape], preserving G2 continuous curvature
     * convex paths (`Outline.Generic` from `MochiRoundedRectangle` / `MochiCapsule` /
     * `ContinuousRoundedRectangle`) with zero per-frame allocations when geometry matches.
     */
    private fun resolveClipPath(
        shape: Shape,
        size: Size,
        layoutDirection: LayoutDirection,
        density: Density,
    ): Path {
        val existing = cachedClipPath
        if (
            existing != null &&
            cachedClipShape == shape &&
            cachedClipWidth == size.width &&
            cachedClipHeight == size.height &&
            cachedClipLayoutDirection == layoutDirection &&
            cachedClipDensity == density.density &&
            cachedClipFontScale == density.fontScale
        ) {
            return existing
        }
        val resolved = when (val outline = shape.createOutline(size, layoutDirection, density)) {
            is Outline.Generic -> outline.path
            is Outline.Rounded -> fallbackClipPath.apply {
                rewind()
                addRoundRect(outline.roundRect)
            }
            is Outline.Rectangle -> fallbackClipPath.apply {
                rewind()
                addRect(outline.rect)
            }
        }
        cachedClipPath = resolved
        cachedClipShape = shape
        cachedClipWidth = size.width
        cachedClipHeight = size.height
        cachedClipLayoutDirection = layoutDirection
        cachedClipDensity = density.density
        cachedClipFontScale = density.fontScale
        return resolved
    }

    private fun obtainCachedHalfBlurOverlayEffect(
        scaledW: Int,
        scaledH: Int,
        scaledPad: Int,
        scaledBlur: Float,
        blurScale: Float,
        radii: FloatArray,
        density: Float,
        halfLayerW: Int,
        halfLayerH: Int,
    ): RenderEffect? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return null
        val halfBlurPx = scaledBlur * blurScale
        if (halfBlurPx <= LIQUID_GLASS_MIN_BLUR_PX) return null
        val halfW = scaledW * blurScale
        val halfH = scaledH * blurScale
        val halfPad = scaledPad * blurScale
        val edgeBand = resolveEdgeClearBlurBand(min(scaledW.toFloat(), scaledH.toFloat()), density)
        val halfEdgeClear = edgeBand.clearRimPx * blurScale
        val halfEdgeFadeEnd = edgeBand.fadeEndPx * blurScale
        val c0 = radii[0] * blurScale
        val c1 = radii[1] * blurScale
        val c2 = radii[2] * blurScale
        val c3 = radii[3] * blurScale

        val wKey = (halfW * 4f).roundToInt()
        val hKey = (halfH * 4f).roundToInt()
        val padKey = (halfPad * 4f).roundToInt()
        val blurKey = (halfBlurPx * 4f).roundToInt()
        val clearKey = (halfEdgeClear * 4f).roundToInt()
        val fadeKey = (halfEdgeFadeEnd * 4f).roundToInt()
        val c0Key = (c0 * 4f).roundToInt()
        val c1Key = (c1 * 4f).roundToInt()
        val c2Key = (c2 * 4f).roundToInt()
        val c3Key = (c3 * 4f).roundToInt()

        if (
            cachedHalfOverlayValid &&
            cachedHalfOverlayWKey == wKey &&
            cachedHalfOverlayHKey == hKey &&
            cachedHalfOverlayPadKey == padKey &&
            cachedHalfOverlayLayerW == halfLayerW &&
            cachedHalfOverlayLayerH == halfLayerH &&
            cachedHalfOverlayBlurKey == blurKey &&
            cachedHalfOverlayEdgeClearKey == clearKey &&
            cachedHalfOverlayEdgeFadeKey == fadeKey &&
            cachedHalfOverlayC0Key == c0Key &&
            cachedHalfOverlayC1Key == c1Key &&
            cachedHalfOverlayC2Key == c2Key &&
            cachedHalfOverlayC3Key == c3Key
        ) {
            return cachedHalfOverlayEffect
        }

        val (midBlur, deepBlur) = if (blurKey == cachedHalfBlurKey && cachedHalfMidBlur != null && cachedHalfDeepBlur != null) {
            cachedHalfMidBlur!! to cachedHalfDeepBlur!!
        } else {
            val clampedFull = halfBlurPx.coerceAtLeast(0.5f)
            val mid = resolvePyramidMidBlurPx(clampedFull)
            val midEff = AndroidRenderEffect.createBlurEffect(mid, mid, Shader.TileMode.CLAMP)
            val deepEff = AndroidRenderEffect.createBlurEffect(clampedFull, clampedFull, Shader.TileMode.CLAMP)
            cachedHalfBlurKey = blurKey
            cachedHalfMidBlur = midEff
            cachedHalfDeepBlur = deepEff
            midEff to deepEff
        }

        val overlay = runCatching {
            val m1 = pyramidMask1 ?: RuntimeShader(LIQUID_GLASS_PYRAMID_MASK_AGSL).also { pyramidMask1 = it }
            val m2 = pyramidMask2 ?: RuntimeShader(LIQUID_GLASS_PYRAMID_MASK_AGSL).also { pyramidMask2 = it }
            configurePyramidMaskShader(
                shader = m1,
                widthPx = halfW,
                heightPx = halfH,
                padPx = halfPad,
                c0 = c0,
                c1 = c1,
                c2 = c2,
                c3 = c3,
                layerW = halfLayerW,
                layerH = halfLayerH,
                edgeClearPx = halfEdgeClear,
                edgeFadeEndPx = halfEdgeFadeEnd,
                level = 1f,
            )
            configurePyramidMaskShader(
                shader = m2,
                widthPx = halfW,
                heightPx = halfH,
                padPx = halfPad,
                c0 = c0,
                c1 = c1,
                c2 = c2,
                c3 = c3,
                layerW = halfLayerW,
                layerH = halfLayerH,
                edgeClearPx = halfEdgeClear,
                edgeFadeEndPx = halfEdgeFadeEnd,
                level = 2f,
            )
            buildLiquidPyramidBlurOverlayEffect(
                mask1 = m1,
                mask2 = m2,
                fullBlurPx = halfBlurPx,
                cachedMidBlur = midBlur,
                cachedFullBlur = deepBlur,
            ).asComposeRenderEffect()
        }.getOrNull()

        cachedHalfOverlayEffect = overlay; cachedHalfOverlayValid = true
        cachedHalfOverlayWKey = wKey; cachedHalfOverlayHKey = hKey; cachedHalfOverlayPadKey = padKey
        cachedHalfOverlayLayerW = halfLayerW; cachedHalfOverlayLayerH = halfLayerH; cachedHalfOverlayBlurKey = blurKey
        cachedHalfOverlayEdgeClearKey = clearKey; cachedHalfOverlayEdgeFadeKey = fadeKey
        cachedHalfOverlayC0Key = c0Key; cachedHalfOverlayC1Key = c1Key; cachedHalfOverlayC2Key = c2Key; cachedHalfOverlayC3Key = c3Key
        return overlay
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
        includePyramidBlur: Boolean = true,
    ): RenderEffect? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return null
        val blurKey = if (includePyramidBlur) (scaledBlur * 4f).roundToInt() else 0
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
        val edgeBand = resolveEdgeClearBlurBand(min(scaledW.toFloat(), scaledH.toFloat()), density)
        val edgeClearKey = if (includePyramidBlur) (edgeBand.clearRimPx * 4f).roundToInt() else 0
        val edgeFadeKey = if (includePyramidBlur) (edgeBand.fadeEndPx * 4f).roundToInt() else 0

        if (
            cachedEffectValid &&
            cachedEffectIncludeBlur == includePyramidBlur &&
            cachedEffectScale == samplingScale &&
            cachedEffectScaledW == scaledW &&
            cachedEffectScaledH == scaledH &&
            cachedEffectLayerW == layerW &&
            cachedEffectLayerH == layerH &&
            cachedEffectPad == scaledPad &&
            cachedEffectBlurKey == blurKey &&
            cachedEffectEdgeClearKey == edgeClearKey &&
            cachedEffectEdgeFadeKey == edgeFadeKey &&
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
        if (includePyramidBlur && scaledBlur > 0.05f) {
            val (midBlur, deepBlur) = if (blurKey == cachedFullBlurKey && cachedFullMidBlur != null && cachedFullDeepBlur != null) {
                cachedFullMidBlur!! to cachedFullDeepBlur!!
            } else {
                val clampedFull = scaledBlur.coerceAtLeast(0.5f)
                val mid = resolvePyramidMidBlurPx(clampedFull)
                val midEff = AndroidRenderEffect.createBlurEffect(mid, mid, Shader.TileMode.CLAMP)
                val deepEff = AndroidRenderEffect.createBlurEffect(clampedFull, clampedFull, Shader.TileMode.CLAMP)
                cachedFullBlurKey = blurKey
                cachedFullMidBlur = midEff
                cachedFullDeepBlur = deepEff
                midEff to deepEff
            }
            val pyramidBlur = runCatching {
                val m1 = pyramidMask1 ?: RuntimeShader(LIQUID_GLASS_PYRAMID_MASK_AGSL).also { pyramidMask1 = it }
                val m2 = pyramidMask2 ?: RuntimeShader(LIQUID_GLASS_PYRAMID_MASK_AGSL).also { pyramidMask2 = it }
                configurePyramidMaskShader(
                    shader = m1,
                    widthPx = scaledW.toFloat(),
                    heightPx = scaledH.toFloat(),
                    padPx = scaledPad.toFloat(),
                    c0 = c0,
                    c1 = c1,
                    c2 = c2,
                    c3 = c3,
                    layerW = layerW,
                    layerH = layerH,
                    edgeClearPx = edgeBand.clearRimPx,
                    edgeFadeEndPx = edgeBand.fadeEndPx,
                    level = 1f,
                )
                configurePyramidMaskShader(
                    shader = m2,
                    widthPx = scaledW.toFloat(),
                    heightPx = scaledH.toFloat(),
                    padPx = scaledPad.toFloat(),
                    c0 = c0,
                    c1 = c1,
                    c2 = c2,
                    c3 = c3,
                    layerW = layerW,
                    layerH = layerH,
                    edgeClearPx = edgeBand.clearRimPx,
                    edgeFadeEndPx = edgeBand.fadeEndPx,
                    level = 2f,
                )
                buildLiquidPyramidBlurEffect(
                    mask1 = m1,
                    mask2 = m2,
                    fullBlurPx = scaledBlur,
                    cachedMidBlur = midBlur,
                    cachedFullBlur = deepBlur,
                )
            }.getOrNull()
            current = pyramidBlur ?: deepBlur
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
        cachedEffect = composed; cachedEffectValid = true; cachedEffectIncludeBlur = includePyramidBlur
        cachedEffectScale = samplingScale; cachedEffectScaledW = scaledW; cachedEffectScaledH = scaledH
        cachedEffectLayerW = layerW; cachedEffectLayerH = layerH; cachedEffectPad = scaledPad
        cachedEffectBlurKey = blurKey; cachedEffectEdgeClearKey = edgeClearKey; cachedEffectEdgeFadeKey = edgeFadeKey
        cachedEffectRefrHKey = refrHKey; cachedEffectRefrAmtKey = refrAmtKey
        cachedEffectOuterHKey = outerHKey; cachedEffectOuterAmtKey = outerAmtKey; cachedEffectOuterOpacityKey = outerOpacityKey
        cachedEffectOuterBandKey = outerBandKey; cachedEffectFaceKey = faceKey; cachedEffectDepth = depthEffect
        cachedEffectVibrancy = applyVibrancy; cachedEffectApplyLens = applyLens
        cachedEffectC0Key = c0Key; cachedEffectC1Key = c1Key; cachedEffectC2Key = c2Key; cachedEffectC3Key = c3Key
        return composed
    }
}
