package com.amplayer.navidrome.core.liquidglass.optics

import android.graphics.RenderEffect as AndroidRenderEffect
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.layer.CompositingStrategy as LayerCompositingStrategy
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
import androidx.compose.ui.unit.IntSize
import com.amplayer.navidrome.core.liquidglass.tuning.LiquidGlassFaceRecipe
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

internal class LiquidMorphVesselBackdropElement(
    val backdrop: LiquidBackdrop,
    val blurRadiusPx: Float,
    val refractionHeightPx: Float,
    val refractionAmountPx: Float,
    val depthEffect: Boolean,
    val applyVibrancy: Boolean,
    val faceRecipe: LiquidGlassFaceRecipe,
    val faceRecipeProvider: (() -> LiquidGlassFaceRecipe)?,
    val lensFrameProvider: () -> LiquidMorphVesselLensFrame?,
) : ModifierNodeElement<LiquidMorphVesselBackdropNode>() {
    override fun create(): LiquidMorphVesselBackdropNode = LiquidMorphVesselBackdropNode(
        backdrop = backdrop,
        blurRadiusPx = blurRadiusPx,
        refractionHeightPx = refractionHeightPx,
        refractionAmountPx = refractionAmountPx,
        depthEffect = depthEffect,
        applyVibrancy = applyVibrancy,
        faceRecipe = faceRecipe,
        faceRecipeProvider = faceRecipeProvider,
        lensFrameProvider = lensFrameProvider,
    )

    override fun update(node: LiquidMorphVesselBackdropNode) {
        val backdropChanged = node.backdrop !== backdrop
        val dynamicFaceModeChanged = (node.faceRecipeProvider != null) != (faceRecipeProvider != null)
        val blurChanged = node.blurRadiusPx != blurRadiusPx ||
            node.applyVibrancy != applyVibrancy ||
            node.faceRecipe != faceRecipe ||
            dynamicFaceModeChanged
        node.backdrop = backdrop
        node.blurRadiusPx = blurRadiusPx
        node.refractionHeightPx = refractionHeightPx
        node.refractionAmountPx = refractionAmountPx
        node.depthEffect = depthEffect
        node.applyVibrancy = applyVibrancy
        node.faceRecipe = faceRecipe
        node.faceRecipeProvider = faceRecipeProvider
        node.lensFrameProvider = lensFrameProvider
        if (backdropChanged || dynamicFaceModeChanged) {
            node.invalidateBakedBlur()
        }
        if (backdropChanged || blurChanged) {
            node.invalidateDraw()
        }
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "liquidMorphVesselBackdrop"
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is LiquidMorphVesselBackdropElement) return false
        return backdrop === other.backdrop &&
            blurRadiusPx == other.blurRadiusPx &&
            refractionHeightPx == other.refractionHeightPx &&
            refractionAmountPx == other.refractionAmountPx &&
            depthEffect == other.depthEffect &&
            applyVibrancy == other.applyVibrancy &&
            faceRecipe == other.faceRecipe &&
            faceRecipeProvider == other.faceRecipeProvider &&
            lensFrameProvider == other.lensFrameProvider
    }

    override fun hashCode(): Int {
        var result = System.identityHashCode(backdrop)
        result = 31 * result + blurRadiusPx.hashCode()
        result = 31 * result + refractionHeightPx.hashCode()
        result = 31 * result + refractionAmountPx.hashCode()
        result = 31 * result + depthEffect.hashCode()
        result = 31 * result + applyVibrancy.hashCode()
        result = 31 * result + faceRecipe.hashCode()
        result = 31 * result + (faceRecipeProvider?.hashCode() ?: 0)
        result = 31 * result + lensFrameProvider.hashCode()
        return result
    }
}

internal class LiquidMorphVesselBackdropNode(
    var backdrop: LiquidBackdrop,
    var blurRadiusPx: Float,
    var refractionHeightPx: Float,
    var refractionAmountPx: Float,
    var depthEffect: Boolean,
    var applyVibrancy: Boolean,
    var faceRecipe: LiquidGlassFaceRecipe,
    var faceRecipeProvider: (() -> LiquidGlassFaceRecipe)?,
    var lensFrameProvider: () -> LiquidMorphVesselLensFrame?,
) : Modifier.Node(), DrawModifierNode, GlobalPositionAwareModifierNode {

    private var cachedRawLayer: GraphicsLayer? = null
    private var midBlurSourceLayer: GraphicsLayer? = null
    private var cachedMidLayer: GraphicsLayer? = null
    private var fullBlurSourceLayer: GraphicsLayer? = null
    private var cachedFullLayer: GraphicsLayer? = null
    private var midMaskLayer: GraphicsLayer? = null
    private var fullMaskLayer: GraphicsLayer? = null
    private var lensLayer: GraphicsLayer? = null
    private var targetCoordinates: LayoutCoordinates? = null

    private var hasBakedBlur: Boolean = false
    private var hasBakedMidBlur: Boolean = false
    private var lastLayerWidth: Int = -1
    private var lastLayerHeight: Int = -1
    private var lastBlurKey: Int = -1
    private var lastBlurScale: Float = 1f
    private var lastHasBlur: Boolean = false
    private var lastBakedLayer0DrawEpoch: Long = -1L

    private var cachedStaticBlurKey: Int = -1
    private var cachedStaticMidBlur: RenderEffect? = null
    private var cachedStaticFullBlur: RenderEffect? = null

    private var planarFaceShader: RuntimeShader? = null
    private var cachedPlanarFaceEffect: RenderEffect? = null
    private var cachedPlanarFaceKey: Int = -1
    private var cachedPlanarFaceValid: Boolean = false

    private var pyramidMask1: RuntimeShader? = null
    private var pyramidMask2: RuntimeShader? = null
    private var cachedMidMaskEffect: RenderEffect? = null
    private var cachedFullMaskEffect: RenderEffect? = null
    private var cachedMasksValid: Boolean = false
    private var cachedMaskBlurScaleKey: Int = -1
    private var cachedMaskLayerW: Int = -1
    private var cachedMaskLayerH: Int = -1
    private var cachedMaskEdgeClearKey: Int = -1
    private var cachedMaskEdgeFadeKey: Int = -1
    private var cachedMaskSizeXKey: Int = -1
    private var cachedMaskSizeYKey: Int = -1
    private var cachedMaskOffsetXKey: Int = -1
    private var cachedMaskOffsetYKey: Int = -1
    private var cachedMaskCornerKey: Int = -1

    private var lensShader: RuntimeShader? = null
    private var cachedLensEffect: RenderEffect? = null
    private var cachedLensEffectValid: Boolean = false
    private var cachedLensSizeXKey: Int = -1
    private var cachedLensSizeYKey: Int = -1
    private var cachedLensOffsetXKey: Int = -1
    private var cachedLensOffsetYKey: Int = -1
    private var cachedLensCornerKey: Int = -1
    private var cachedLensRefrHKey: Int = -1
    private var cachedLensRefrAmtKey: Int = -1
    private var cachedLensDepth: Boolean = false
    private var cachedLensFaceActive: Boolean = false
    private var cachedLensFaceKey: Int = -1

    internal fun invalidateBakedBlur() {
        hasBakedBlur = false
        hasBakedMidBlur = false
    }

    override fun onAttach() {
        val graphicsContext = requireGraphicsContext()
        fun newLayer(strategy: LayerCompositingStrategy) =
            graphicsContext.createGraphicsLayer().apply { compositingStrategy = strategy }
        cachedRawLayer = newLayer(LayerCompositingStrategy.Offscreen)
        midBlurSourceLayer = newLayer(LayerCompositingStrategy.Auto)
        cachedMidLayer = newLayer(LayerCompositingStrategy.Offscreen)
        fullBlurSourceLayer = newLayer(LayerCompositingStrategy.Auto)
        cachedFullLayer = newLayer(LayerCompositingStrategy.Offscreen)
        midMaskLayer = newLayer(LayerCompositingStrategy.Auto)
        fullMaskLayer = newLayer(LayerCompositingStrategy.Auto)
        lensLayer = newLayer(LayerCompositingStrategy.Auto)
        hasBakedBlur = false
        hasBakedMidBlur = false
        cachedPlanarFaceValid = false
        cachedMasksValid = false
        cachedLensEffectValid = false
    }

    override fun onDetach() {
        val graphicsContext = requireGraphicsContext()
        lensLayer?.let { graphicsContext.releaseGraphicsLayer(it) }
        fullMaskLayer?.let { graphicsContext.releaseGraphicsLayer(it) }
        midMaskLayer?.let { graphicsContext.releaseGraphicsLayer(it) }
        cachedFullLayer?.let { graphicsContext.releaseGraphicsLayer(it) }
        fullBlurSourceLayer?.let { graphicsContext.releaseGraphicsLayer(it) }
        cachedMidLayer?.let { graphicsContext.releaseGraphicsLayer(it) }
        midBlurSourceLayer?.let { graphicsContext.releaseGraphicsLayer(it) }
        cachedRawLayer?.let { graphicsContext.releaseGraphicsLayer(it) }
        lensLayer = null
        fullMaskLayer = null
        midMaskLayer = null
        cachedFullLayer = null
        fullBlurSourceLayer = null
        cachedMidLayer = null
        midBlurSourceLayer = null
        cachedRawLayer = null
        targetCoordinates = null
        hasBakedBlur = false
        hasBakedMidBlur = false
        lastLayerWidth = -1
        lastLayerHeight = -1
        lastBlurKey = -1
        lastBlurScale = 1f
        lastHasBlur = false
        lastBakedLayer0DrawEpoch = -1L
        cachedStaticBlurKey = -1
        cachedStaticMidBlur = null
        cachedStaticFullBlur = null
        planarFaceShader = null
        cachedPlanarFaceEffect = null
        cachedPlanarFaceKey = -1
        cachedPlanarFaceValid = false
        pyramidMask1 = null
        pyramidMask2 = null
        cachedMidMaskEffect = null
        cachedFullMaskEffect = null
        cachedMasksValid = false
        lensShader = null
        cachedLensEffect = null
        cachedLensEffectValid = false
        cachedLensFaceActive = false
        cachedLensFaceKey = -1
    }

    override fun onGloballyPositioned(coordinates: LayoutCoordinates) {
        if (!coordinates.isAttached) {
            targetCoordinates = null
            return
        }
        targetCoordinates = coordinates
        if (!hasBakedBlur) {
            invalidateDraw()
        }
    }

    override fun ContentDrawScope.draw() {
        val width = size.width
        val height = size.height
        val validBounds = width.isFinite() &&
            height.isFinite() &&
            min(width, height) >= LIQUID_GLASS_MIN_DIMENSION_PX
        val rawLayer = cachedRawLayer
        val midSrc = midBlurSourceLayer
        val midLayer = cachedMidLayer
        val fullSrc = fullBlurSourceLayer
        val fullLayer = cachedFullLayer
        val midMask = midMaskLayer
        val fullMask = fullMaskLayer
        val lens = lensLayer
        val rawBackdrop = backdrop.raw
        val sourceCoords = rawBackdrop.layerCoordinates
        val targetCoords = targetCoordinates
        val canSample = validBounds &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            rawLayer != null && !rawLayer.isReleased &&
            midSrc != null && !midSrc.isReleased &&
            midLayer != null && !midLayer.isReleased &&
            fullSrc != null && !fullSrc.isReleased &&
            fullLayer != null && !fullLayer.isReleased &&
            midMask != null && !midMask.isReleased &&
            fullMask != null && !fullMask.isReleased &&
            lens != null && !lens.isReleased &&
            !LiquidBackdropRecordingGuard.isRecording(backdrop.recordingToken) &&
            canSampleFreezableBackdrop(
                isSourceEnabled = rawBackdrop.isSourceEnabled,
                hasRecorded = rawBackdrop.hasRecorded,
                isReleased = rawBackdrop.graphicsLayer.isReleased,
            ) &&
            sourceCoords != null &&
            sourceCoords.isAttached &&
            targetCoords != null &&
            targetCoords.isAttached

        if (canSample) {
            val safeBlurPx = if (blurRadiusPx.isFinite() && blurRadiusPx > LIQUID_GLASS_MIN_BLUR_PX) {
                blurRadiusPx.coerceAtMost(min(width, height) * 0.65f)
            } else {
                0f
            }
            val fullW = ceil(width).toInt().coerceAtLeast(1)
            val fullH = ceil(height).toInt().coerceAtLeast(1)
            val hasBlur = safeBlurPx > LIQUID_GLASS_MIN_BLUR_PX
            val blurScale = if (hasBlur) {
                resolvePyramidBlurLayerScale(fullBlurPx = safeBlurPx, chromaticAberration = false)
            } else {
                1f
            }
            val blurW = ceil(fullW * blurScale).toInt().coerceAtLeast(1)
            val blurH = ceil(fullH * blurScale).toInt().coerceAtLeast(1)
            val scaledBlur = safeBlurPx * blurScale
            val blurKey = if (hasBlur) (scaledBlur * 4f).roundToInt() else 0

            // Pre-bake raw 1.0x + single-path full-blurred 0.5x ONCE per mount / Layer-0 epoch,
            // halving mount GPU burst; mid-blur pyramid layers bake lazily only if the lens activates.
            if (
                shouldRebakeMorphVesselBlur(
                    hasBakedBlur = hasBakedBlur,
                    layerWidth = fullW,
                    layerHeight = fullH,
                    lastLayerWidth = lastLayerWidth,
                    lastLayerHeight = lastLayerHeight,
                    blurKey = blurKey,
                    lastBlurKey = lastBlurKey,
                    applyVibrancy = hasBlur,
                    lastApplyVibrancy = lastHasBlur,
                    layer0DrawEpoch = rawBackdrop.layer0DrawEpoch,
                    lastBakedLayer0DrawEpoch = lastBakedLayer0DrawEpoch,
                    faceRecipeKey = (blurScale * 100f).roundToInt(),
                    lastFaceRecipeKey = (lastBlurScale * 100f).roundToInt(),
                )
            ) {
                val topLeft = try {
                    sourceCoords.localPositionOf(targetCoords, Offset.Zero)
                } catch (_: Exception) {
                    targetCoords.positionInWindow() - sourceCoords.positionInWindow()
                }
                val bottomRight = try {
                    sourceCoords.localPositionOf(targetCoords, Offset(width, height))
                } catch (_: Exception) {
                    topLeft + Offset(width, height)
                }
                val spanX = bottomRight.x - topLeft.x
                val spanY = bottomRight.y - topLeft.y
                val liveScaleX = if (spanX.isFinite() && abs(spanX) > 1f) spanX / width else 1f
                val liveScaleY = if (spanY.isFinite() && abs(spanY) > 1f) spanY / height else 1f
                val invSx = 1f / liveScaleX
                val invSy = 1f / liveScaleY

                val fullSize = IntSize(fullW, fullH)
                if (rawLayer.renderEffect != null) rawLayer.renderEffect = null
                rawLayer.record(size = fullSize) {
                    withTransform({
                        scale(scaleX = invSx, scaleY = invSy, pivot = Offset.Zero)
                        translate(left = -topLeft.x, top = -topLeft.y)
                    }) {
                        drawLayer(rawBackdrop.graphicsLayer)
                    }
                }

                hasBakedMidBlur = false
                if (hasBlur) {
                    val fullBlurEff = obtainCachedStaticFullBlurEffect(scaledBlur, blurKey)
                    if (fullSrc.renderEffect !== fullBlurEff) fullSrc.renderEffect = fullBlurEff
                    if (fullLayer.renderEffect != null) fullLayer.renderEffect = null
                    val blurSize = IntSize(blurW, blurH)
                    fullSrc.record(size = blurSize) {
                        withTransform({
                            scale(scaleX = blurScale, scaleY = blurScale, pivot = Offset.Zero)
                        }) {
                            drawLayer(rawLayer)
                        }
                    }
                    fullLayer.record(size = blurSize) { drawLayer(fullSrc) }
                    fullMask.record(size = blurSize) { drawLayer(fullLayer) }
                }

                hasBakedBlur = true
                lastLayerWidth = fullW
                lastLayerHeight = fullH
                lastBlurKey = blurKey
                lastBlurScale = blurScale
                lastHasBlur = hasBlur
                lastBakedLayer0DrawEpoch = rawBackdrop.layer0DrawEpoch
            }

            val lensFrame = lensFrameProvider()
            val uniforms = if (lensFrame != null) {
                computeMorphVesselLensUniforms(
                    rect = lensFrame.rect,
                    cornerRadiusPx = lensFrame.cornerRadiusPx,
                    lensWeight = lensFrame.lensWeight,
                    samplingScale = 1f,
                    blurRadiusPx = safeBlurPx,
                    refractionHeightPx = refractionHeightPx,
                    refractionAmountPx = refractionAmountPx,
                    depthEffect = depthEffect,
                )
            } else {
                MorphVesselLensUniforms(active = false)
            }

            val liveFace = if (applyVibrancy) {
                faceRecipeProvider?.invoke() ?: faceRecipe
            } else {
                LiquidGlassFaceRecipe.Disabled
            }
            val liveFaceActive = applyVibrancy && liveFace.enabled

            if (uniforms.active && lensFrame != null) {
                val useVarBlur = hasBlur
                var masksReady = false
                if (useVarBlur) {
                    if (shouldBakeMorphVesselMidBlur(hasBlur = true, lensActive = true, hasBakedMidBlur = hasBakedMidBlur)) {
                        val midBlurEff = obtainCachedStaticMidBlurEffect(scaledBlur, blurKey)
                        if (midSrc.renderEffect !== midBlurEff) midSrc.renderEffect = midBlurEff
                        if (midLayer.renderEffect != null) midLayer.renderEffect = null
                        val blurSize = IntSize(blurW, blurH)
                        midSrc.record(size = blurSize) {
                            withTransform({
                                scale(scaleX = blurScale, scaleY = blurScale, pivot = Offset.Zero)
                            }) {
                                drawLayer(rawLayer)
                            }
                        }
                        midLayer.record(size = blurSize) { drawLayer(midSrc) }
                        midMask.record(size = blurSize) { drawLayer(midLayer) }
                        hasBakedMidBlur = true
                    }
                    masksReady = updateCachedMorphPyramidMasks(
                        uniforms = uniforms,
                        blurScale = blurScale,
                        density = density,
                        blurLayerW = blurW,
                        blurLayerH = blurH,
                    )
                    if (masksReady) {
                        if (midMask.renderEffect !== cachedMidMaskEffect) {
                            midMask.renderEffect = cachedMidMaskEffect
                        }
                        if (fullMask.renderEffect !== cachedFullMaskEffect) {
                            fullMask.renderEffect = cachedFullMaskEffect
                        }
                    }
                }

                val lensEffect = obtainCachedLensOnlyEffect(
                    uniforms = uniforms,
                    dynamicFace = liveFace,
                    dynamicFaceActive = liveFaceActive,
                )
                if (lensEffect != null) {
                    if (lens.renderEffect !== lensEffect) {
                        lens.renderEffect = lensEffect
                    }
                    // Clip tightly to the morphing capsule + refraction pad so the 1.0x composite
                    // only touches the visible capsule rather than the full 1440x3120 viewport.
                    val refrPad = max(refractionAmountPx.let { if (it.isFinite()) it else 0f }, 8f) + 8f
                    val clipL = (lensFrame.rect.left - refrPad).coerceIn(0f, width)
                    val clipT = (lensFrame.rect.top - refrPad).coerceIn(0f, height)
                    val clipR = (lensFrame.rect.right + refrPad).coerceIn(clipL, width)
                    val clipB = (lensFrame.rect.bottom + refrPad).coerceIn(clipT, height)
                    lens.record(size = IntSize(fullW, fullH)) {
                        clipRect(clipL, clipT, clipR, clipB) {
                            if (useVarBlur && masksReady) {
                                // Exact 3-level partition of unity via sequential in-tile SrcOver:
                                // SrcOver(SrcOver(I0, I1 * u01), I2 * u12) == w0*I0 + w1*I1 + w2*I2.
                                drawLayer(rawLayer)
                                val invBlurScale = 1f / blurScale
                                withTransform({
                                    scale(scaleX = invBlurScale, scaleY = invBlurScale, pivot = Offset.Zero)
                                }) {
                                    drawLayer(midMask)
                                    drawLayer(fullMask)
                                }
                            } else if (hasBlur) {
                                val invBlurScale = 1f / blurScale
                                withTransform({
                                    scale(scaleX = invBlurScale, scaleY = invBlurScale, pivot = Offset.Zero)
                                }) {
                                    drawLayer(fullLayer)
                                }
                            } else {
                                drawLayer(rawLayer)
                            }
                        }
                    }
                    drawLayer(lens)
                } else {
                    drawSettledBlurOrRaw(
                        hasBlur = hasBlur,
                        blurScale = blurScale,
                        liveFace = liveFace,
                        liveFaceActive = liveFaceActive,
                        rawLayer = rawLayer,
                        fullMask = fullMask,
                        lens = lens,
                        fullSize = IntSize(fullW, fullH),
                    )
                }
            } else {
                drawSettledBlurOrRaw(
                    hasBlur = hasBlur,
                    blurScale = blurScale,
                    liveFace = liveFace,
                    liveFaceActive = liveFaceActive,
                    rawLayer = rawLayer,
                    fullMask = fullMask,
                    lens = lens,
                    fullSize = IntSize(fullW, fullH),
                )
            }
        }

        drawContent()
    }

    private fun ContentDrawScope.drawSettledBlurOrRaw(
        hasBlur: Boolean,
        blurScale: Float,
        liveFace: LiquidGlassFaceRecipe,
        liveFaceActive: Boolean,
        rawLayer: GraphicsLayer,
        fullMask: GraphicsLayer,
        lens: GraphicsLayer,
        fullSize: IntSize,
    ) {
        val faceEffect = if (liveFaceActive) obtainCachedPlanarFaceEffect(liveFace) else null
        if (hasBlur) {
            if (fullMask.renderEffect !== faceEffect) {
                fullMask.renderEffect = faceEffect
            }
            val invBlurScale = 1f / blurScale
            withTransform({
                scale(scaleX = invBlurScale, scaleY = invBlurScale, pivot = Offset.Zero)
            }) {
                drawLayer(fullMask)
            }
        } else {
            if (faceEffect != null) {
                if (lens.renderEffect !== faceEffect) {
                    lens.renderEffect = faceEffect
                }
                lens.record(size = fullSize) {
                    drawLayer(rawLayer)
                }
                drawLayer(lens)
            } else {
                drawLayer(rawLayer)
            }
        }
    }

    private fun syncStaticBlurCacheKey(blurKey: Int) {
        if (blurKey != cachedStaticBlurKey) {
            cachedStaticBlurKey = blurKey
            cachedStaticMidBlur = null
            cachedStaticFullBlur = null
        }
    }

    private fun obtainCachedStaticFullBlurEffect(scaledBlur: Float, blurKey: Int): RenderEffect? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return null
        syncStaticBlurCacheKey(blurKey)
        cachedStaticFullBlur?.let { return it }
        val r = scaledBlur.coerceAtLeast(0.5f)
        return AndroidRenderEffect.createBlurEffect(r, r, Shader.TileMode.CLAMP).asComposeRenderEffect()
            .also { cachedStaticFullBlur = it }
    }

    private fun obtainCachedStaticMidBlurEffect(scaledBlur: Float, blurKey: Int): RenderEffect? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return null
        syncStaticBlurCacheKey(blurKey)
        cachedStaticMidBlur?.let { return it }
        val r = resolvePyramidMidBlurPx(scaledBlur.coerceAtLeast(0.5f))
        return AndroidRenderEffect.createBlurEffect(r, r, Shader.TileMode.CLAMP).asComposeRenderEffect()
            .also { cachedStaticMidBlur = it }
    }

    private fun obtainCachedPlanarFaceEffect(recipe: LiquidGlassFaceRecipe): RenderEffect? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || !recipe.enabled) return null
        val faceKey = recipe.quantizedHashKey()
        if (cachedPlanarFaceValid && cachedPlanarFaceKey == faceKey) {
            return cachedPlanarFaceEffect
        }
        val shader = planarFaceShader ?: runCatching {
            RuntimeShader(LIQUID_GLASS_PLANAR_FACE_AGSL)
        }.getOrNull()?.also { planarFaceShader = it } ?: return null
        shader.setFloatUniform(
            "uFaceParams",
            recipe.saturation,
            recipe.black,
            recipe.white,
            recipe.lumaRollOff,
        )
        shader.setFloatUniform(
            "uFaceFill",
            recipe.faceFillRed,
            recipe.faceFillGreen,
            recipe.faceFillBlue,
            recipe.faceFillAlpha,
        )
        val composed = AndroidRenderEffect.createRuntimeShaderEffect(shader, "content").asComposeRenderEffect()
        cachedPlanarFaceEffect = composed
        cachedPlanarFaceKey = faceKey
        cachedPlanarFaceValid = true
        return composed
    }

    private fun updateCachedMorphPyramidMasks(
        uniforms: MorphVesselLensUniforms,
        blurScale: Float,
        density: Float,
        blurLayerW: Int,
        blurLayerH: Int,
    ): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
        val edgeBand = resolveEdgeClearBlurBand(min(uniforms.uSizeX, uniforms.uSizeY), density)
        val scaledEdgeClear = edgeBand.clearRimPx * blurScale
        val scaledEdgeFade = edgeBand.fadeEndPx * blurScale
        val scaledSizeX = uniforms.uSizeX * blurScale
        val scaledSizeY = uniforms.uSizeY * blurScale
        val scaledOffsetX = uniforms.uOffsetX * blurScale
        val scaledOffsetY = uniforms.uOffsetY * blurScale
        val scaledCorner = uniforms.cornerRadiusScaled * blurScale

        val scaleKey = (blurScale * 100f).roundToInt()
        val edgeClearKey = (scaledEdgeClear * 4f).roundToInt()
        val edgeFadeKey = (scaledEdgeFade * 4f).roundToInt()
        val sizeXKey = (scaledSizeX * 4f).roundToInt()
        val sizeYKey = (scaledSizeY * 4f).roundToInt()
        val offsetXKey = (scaledOffsetX * 4f).roundToInt()
        val offsetYKey = (scaledOffsetY * 4f).roundToInt()
        val cornerKey = (scaledCorner * 4f).roundToInt()

        if (
            cachedMasksValid &&
            cachedMaskBlurScaleKey == scaleKey &&
            cachedMaskLayerW == blurLayerW &&
            cachedMaskLayerH == blurLayerH &&
            cachedMaskEdgeClearKey == edgeClearKey &&
            cachedMaskEdgeFadeKey == edgeFadeKey &&
            cachedMaskSizeXKey == sizeXKey &&
            cachedMaskSizeYKey == sizeYKey &&
            cachedMaskOffsetXKey == offsetXKey &&
            cachedMaskOffsetYKey == offsetYKey &&
            cachedMaskCornerKey == cornerKey
        ) {
            return cachedMidMaskEffect != null && cachedFullMaskEffect != null
        }

        val built = runCatching {
            val m1 = pyramidMask1 ?: RuntimeShader(LIQUID_GLASS_PYRAMID_MASK_AGSL).also { pyramidMask1 = it }
            val m2 = pyramidMask2 ?: RuntimeShader(LIQUID_GLASS_PYRAMID_MASK_AGSL).also { pyramidMask2 = it }
            // Level 3 = cumulative u01 weight for sequential SrcOver(I0, I1 * u01).
            configureMorphPyramidMaskShader(
                shader = m1,
                sizeX = scaledSizeX,
                sizeY = scaledSizeY,
                offsetX = scaledOffsetX,
                offsetY = scaledOffsetY,
                cornerRadius = scaledCorner,
                layerW = blurLayerW,
                layerH = blurLayerH,
                edgeClearPx = scaledEdgeClear,
                edgeFadeEndPx = scaledEdgeFade,
                level = 3f,
            )
            // Level 2 = u12 weight for sequential SrcOver(..., I2 * u12).
            configureMorphPyramidMaskShader(
                shader = m2,
                sizeX = scaledSizeX,
                sizeY = scaledSizeY,
                offsetX = scaledOffsetX,
                offsetY = scaledOffsetY,
                cornerRadius = scaledCorner,
                layerW = blurLayerW,
                layerH = blurLayerH,
                edgeClearPx = scaledEdgeClear,
                edgeFadeEndPx = scaledEdgeFade,
                level = 2f,
            )
            val midEff = AndroidRenderEffect.createRuntimeShaderEffect(m1, "content").asComposeRenderEffect()
            val fullEff = AndroidRenderEffect.createRuntimeShaderEffect(m2, "content").asComposeRenderEffect()
            midEff to fullEff
        }.getOrNull()

        cachedMidMaskEffect = built?.first
        cachedFullMaskEffect = built?.second
        cachedMasksValid = true
        cachedMaskBlurScaleKey = scaleKey
        cachedMaskLayerW = blurLayerW
        cachedMaskLayerH = blurLayerH
        cachedMaskEdgeClearKey = edgeClearKey
        cachedMaskEdgeFadeKey = edgeFadeKey
        cachedMaskSizeXKey = sizeXKey
        cachedMaskSizeYKey = sizeYKey
        cachedMaskOffsetXKey = offsetXKey
        cachedMaskOffsetYKey = offsetYKey
        cachedMaskCornerKey = cornerKey
        return built != null
    }

    private fun obtainCachedLensOnlyEffect(
        uniforms: MorphVesselLensUniforms,
        dynamicFace: LiquidGlassFaceRecipe,
        dynamicFaceActive: Boolean,
    ): RenderEffect? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return null
        val sizeXKey = (uniforms.uSizeX * 4f).roundToInt()
        val sizeYKey = (uniforms.uSizeY * 4f).roundToInt()
        val offsetXKey = (uniforms.uOffsetX * 4f).roundToInt()
        val offsetYKey = (uniforms.uOffsetY * 4f).roundToInt()
        val cornerKey = (uniforms.cornerRadiusScaled * 4f).roundToInt()
        val refrHKey = (uniforms.refractionHeightScaled * 4f).roundToInt()
        val refrAmtKey = (uniforms.refractionAmountSignedScaled * 4f).roundToInt()
        val faceKey = if (dynamicFaceActive) dynamicFace.quantizedHashKey() else 0

        if (
            cachedLensEffectValid &&
            cachedLensSizeXKey == sizeXKey &&
            cachedLensSizeYKey == sizeYKey &&
            cachedLensOffsetXKey == offsetXKey &&
            cachedLensOffsetYKey == offsetYKey &&
            cachedLensCornerKey == cornerKey &&
            cachedLensRefrHKey == refrHKey &&
            cachedLensRefrAmtKey == refrAmtKey &&
            cachedLensDepth == uniforms.depthEffect &&
            cachedLensFaceActive == dynamicFaceActive &&
            cachedLensFaceKey == faceKey
        ) {
            return cachedLensEffect
        }

        val shader = lensShader ?: runCatching {
            RuntimeShader(LIQUID_GLASS_ROUNDED_REFRACTION_AGSL)
        }.getOrNull()?.also { lensShader = it } ?: return null

        shader.setFloatUniform("uSize", uniforms.uSizeX, uniforms.uSizeY)
        shader.setFloatUniform("uOffset", uniforms.uOffsetX, uniforms.uOffsetY)
        val r = uniforms.cornerRadiusScaled
        shader.setFloatUniform("uCornerRadii", r, r, r, r)
        shader.setFloatUniform("uRefractionHeight", uniforms.refractionHeightScaled)
        shader.setFloatUniform("uRefractionAmount", uniforms.refractionAmountSignedScaled)
        shader.setFloatUniform("uDepthEffect", if (uniforms.depthEffect) 1f else 0f)
        shader.setFloatUniform("uOuterLens", 0f, 0f, 0f, 1f)
        if (dynamicFaceActive) {
            shader.setFloatUniform(
                "uFaceParams",
                dynamicFace.saturation,
                dynamicFace.black,
                dynamicFace.white,
                dynamicFace.lumaRollOff,
            )
            shader.setFloatUniform(
                "uFaceFill",
                dynamicFace.faceFillRed,
                dynamicFace.faceFillGreen,
                dynamicFace.faceFillBlue,
                dynamicFace.faceFillAlpha,
            )
            shader.setFloatUniform("uVibrancy", 1f)
        } else {
            shader.setFloatUniform("uFaceParams", 1f, 0f, 1f, 0f)
            shader.setFloatUniform("uFaceFill", 0f, 0f, 0f, 0f)
            shader.setFloatUniform("uVibrancy", 0f)
        }

        val effect = AndroidRenderEffect.createRuntimeShaderEffect(shader, "content").asComposeRenderEffect()
        cachedLensEffect = effect
        cachedLensEffectValid = true
        cachedLensSizeXKey = sizeXKey
        cachedLensSizeYKey = sizeYKey
        cachedLensOffsetXKey = offsetXKey
        cachedLensOffsetYKey = offsetYKey
        cachedLensCornerKey = cornerKey
        cachedLensRefrHKey = refrHKey
        cachedLensRefrAmtKey = refrAmtKey
        cachedLensDepth = uniforms.depthEffect
        cachedLensFaceActive = dynamicFaceActive
        cachedLensFaceKey = faceKey
        return effect
    }

    private fun configureMorphPyramidMaskShader(
        shader: RuntimeShader,
        sizeX: Float,
        sizeY: Float,
        offsetX: Float,
        offsetY: Float,
        cornerRadius: Float,
        layerW: Int,
        layerH: Int,
        edgeClearPx: Float,
        edgeFadeEndPx: Float,
        level: Float,
    ) {
        shader.setFloatUniform("uSize", sizeX, sizeY)
        shader.setFloatUniform("uOffset", offsetX, offsetY)
        shader.setFloatUniform("uCornerRadii", cornerRadius, cornerRadius, cornerRadius, cornerRadius)
        shader.setFloatUniform("uLayerBounds", layerW - 1f, layerH - 1f)
        shader.setFloatUniform("uEdgeClearPx", edgeClearPx)
        shader.setFloatUniform("uEdgeFadeEndPx", edgeFadeEndPx)
        shader.setFloatUniform("uLevel", level)
    }
}

internal fun shouldBakeMorphVesselMidBlur(hasBlur: Boolean, lensActive: Boolean, hasBakedMidBlur: Boolean): Boolean =
    hasBlur && lensActive && !hasBakedMidBlur
