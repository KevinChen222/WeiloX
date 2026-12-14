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
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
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
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.effect
import com.kyant.backdrop.effects.lens
import kotlin.math.abs
import kotlin.math.ceil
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

    private var blurSourceLayer: GraphicsLayer? = null
    private var cachedBlurredLayer: GraphicsLayer? = null
    private var lensLayer: GraphicsLayer? = null
    private var targetCoordinates: LayoutCoordinates? = null

    private var hasBakedBlur: Boolean = false
    private var lastLayerWidth: Int = -1
    private var lastLayerHeight: Int = -1
    private var lastBlurKey: Int = -1
    private var lastApplyVibrancy: Boolean = false
    private var lastFaceRecipeKey: Int = -1
    private var lastBakedRawForVarBlur: Boolean = false
    private var lastBakedLayer0DrawEpoch: Long = -1L

    private var planarFaceShader: RuntimeShader? = null
    private var cachedBlurEffect: RenderEffect? = null
    private var cachedBlurEffectKey: Int = -1
    private var cachedBlurEffectVibrancy: Boolean = false
    private var cachedBlurEffectFaceKey: Int = -1
    private var cachedBlurEffectValid: Boolean = false
    private var cachedPlanarFaceEffect: RenderEffect? = null
    private var cachedPlanarFaceKey: Int = -1
    private var cachedPlanarFaceValid: Boolean = false

    private var lensShader: RuntimeShader? = null
    private var varBlurHFast: RuntimeShader? = null
    private var varBlurVFast: RuntimeShader? = null
    private var varBlurHHigh: RuntimeShader? = null
    private var varBlurVHigh: RuntimeShader? = null
    private var cachedLensEffect: RenderEffect? = null
    private var cachedLensEffectValid: Boolean = false
    private var cachedLensVarBlur: Boolean = false
    private var cachedLensBlurKey: Int = -1
    private var cachedLensLayerW: Int = -1
    private var cachedLensLayerH: Int = -1
    private var cachedLensEdgeClearKey: Int = -1
    private var cachedLensEdgeFadeKey: Int = -1
    private var cachedLensHighTap: Boolean = false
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
    }

    override fun onAttach() {
        val graphicsContext = requireGraphicsContext()
        blurSourceLayer = graphicsContext.createGraphicsLayer().apply {
            compositingStrategy = LayerCompositingStrategy.Auto
        }
        cachedBlurredLayer = graphicsContext.createGraphicsLayer().apply {
            compositingStrategy = LayerCompositingStrategy.Offscreen
        }
        lensLayer = graphicsContext.createGraphicsLayer().apply {
            compositingStrategy = LayerCompositingStrategy.Auto
        }
        hasBakedBlur = false
        cachedBlurEffectValid = false
        cachedPlanarFaceValid = false
        cachedLensEffectValid = false
    }

    override fun onDetach() {
        val graphicsContext = requireGraphicsContext()
        lensLayer?.let { graphicsContext.releaseGraphicsLayer(it) }
        cachedBlurredLayer?.let { graphicsContext.releaseGraphicsLayer(it) }
        blurSourceLayer?.let { graphicsContext.releaseGraphicsLayer(it) }
        lensLayer = null
        cachedBlurredLayer = null
        blurSourceLayer = null
        targetCoordinates = null
        hasBakedBlur = false
        lastLayerWidth = -1
        lastLayerHeight = -1
        lastBlurKey = -1
        lastFaceRecipeKey = -1
        lastBakedRawForVarBlur = false
        lastBakedLayer0DrawEpoch = -1L
        planarFaceShader = null
        cachedBlurEffect = null
        cachedBlurEffectValid = false
        cachedPlanarFaceEffect = null
        cachedPlanarFaceKey = -1
        cachedPlanarFaceValid = false
        lensShader = null
        varBlurHFast = null
        varBlurVFast = null
        varBlurHHigh = null
        varBlurVHigh = null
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
        val blurSrc = blurSourceLayer
        val cachedBlurred = cachedBlurredLayer
        val lens = lensLayer
        val rawBackdrop = backdrop.raw
        val sourceCoords = rawBackdrop.layerCoordinates
        val targetCoords = targetCoordinates
        val canSample = validBounds &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            blurSrc != null &&
            !blurSrc.isReleased &&
            cachedBlurred != null &&
            !cachedBlurred.isReleased &&
            lens != null &&
            !lens.isReleased &&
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
            val samplingScale = resolveBackdropSamplingScale(
                blurRadiusPx = safeBlurPx,
                chromaticAberration = false,
                allowHalfRes = !(
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                        safeBlurPx > LIQUID_GLASS_MIN_BLUR_PX
                    ),
            )
            val scaledW = ceil(width * samplingScale).toInt().coerceAtLeast(1)
            val scaledH = ceil(height * samplingScale).toInt().coerceAtLeast(1)
            val scaledBlur = safeBlurPx * samplingScale
            val blurKey = (scaledBlur * 4f).roundToInt()
            val lensFrame = lensFrameProvider()
            val uniforms = if (lensFrame != null) {
                computeMorphVesselLensUniforms(
                    rect = lensFrame.rect,
                    cornerRadiusPx = lensFrame.cornerRadiusPx,
                    lensWeight = lensFrame.lensWeight,
                    samplingScale = samplingScale,
                    blurRadiusPx = safeBlurPx,
                    refractionHeightPx = refractionHeightPx,
                    refractionAmountPx = refractionAmountPx,
                    depthEffect = depthEffect,
                )
            } else {
                MorphVesselLensUniforms(active = false)
            }
            val useVariableBlur = uniforms.active &&
                safeBlurPx > LIQUID_GLASS_MIN_BLUR_PX &&
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
            val dynamicFaceProvider = faceRecipeProvider
            val useDynamicFace = dynamicFaceProvider != null
            val bakeVibrancy = !useDynamicFace && applyVibrancy
            val bakeFaceRecipe = if (bakeVibrancy) faceRecipe else LiquidGlassFaceRecipe.Disabled
            val faceKey = if (bakeVibrancy && bakeFaceRecipe.enabled) bakeFaceRecipe.quantizedHashKey() else 0

            if (
                shouldRebakeMorphVesselBlur(
                    hasBakedBlur = hasBakedBlur,
                    layerWidth = scaledW,
                    layerHeight = scaledH,
                    lastLayerWidth = lastLayerWidth,
                    lastLayerHeight = lastLayerHeight,
                    blurKey = blurKey,
                    lastBlurKey = lastBlurKey,
                    applyVibrancy = bakeVibrancy,
                    lastApplyVibrancy = lastApplyVibrancy,
                    layer0DrawEpoch = rawBackdrop.layer0DrawEpoch,
                    lastBakedLayer0DrawEpoch = lastBakedLayer0DrawEpoch,
                    faceRecipeKey = faceKey,
                    lastFaceRecipeKey = lastFaceRecipeKey,
                ) ||
                lastBakedRawForVarBlur != useVariableBlur
            ) {
                val blurEffect = if (useVariableBlur) {
                    null
                } else {
                    obtainCachedBlurVibrancyEffect(
                        scaledBlur = scaledBlur,
                        blurKey = blurKey,
                        vibrancy = bakeVibrancy,
                        recipe = bakeFaceRecipe,
                        faceKey = faceKey,
                    )
                }
                if (blurSrc.renderEffect !== blurEffect) {
                    blurSrc.renderEffect = blurEffect
                }
                if (cachedBlurred.renderEffect != null) {
                    cachedBlurred.renderEffect = null
                }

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

                val layerSize = IntSize(scaledW, scaledH)
                blurSrc.record(size = layerSize) {
                    val invSx = samplingScale / liveScaleX
                    val invSy = samplingScale / liveScaleY
                    withTransform({
                        scale(scaleX = invSx, scaleY = invSy, pivot = Offset.Zero)
                        translate(left = -topLeft.x, top = -topLeft.y)
                    }) {
                        drawLayer(rawBackdrop.graphicsLayer)
                    }
                }
                cachedBlurred.record(size = layerSize) {
                    drawLayer(blurSrc)
                }
                lens.record(size = layerSize) {
                    drawLayer(cachedBlurred)
                }

                hasBakedBlur = true
                lastLayerWidth = scaledW
                lastLayerHeight = scaledH
                lastBlurKey = blurKey
                lastApplyVibrancy = bakeVibrancy
                lastFaceRecipeKey = faceKey
                lastBakedRawForVarBlur = useVariableBlur
                lastBakedLayer0DrawEpoch = rawBackdrop.layer0DrawEpoch
            }

            val liveDynamicFace = if (useDynamicFace && applyVibrancy) {
                dynamicFaceProvider.invoke()
            } else {
                LiquidGlassFaceRecipe.Disabled
            }
            val dynamicFaceActive = useDynamicFace && applyVibrancy && liveDynamicFace.enabled
            val layerToDraw = if (uniforms.active) {
                if (cachedBlurred.renderEffect != null) {
                    cachedBlurred.renderEffect = null
                }
                val lensEffect = obtainCachedLensEffect(
                    uniforms = uniforms,
                    dynamicFace = liveDynamicFace,
                    dynamicFaceActive = dynamicFaceActive,
                    safeBlurPx = safeBlurPx,
                    samplingScale = samplingScale,
                    density = density,
                    layerW = scaledW,
                    layerH = scaledH,
                    useVariableBlur = useVariableBlur,
                )
                if (lensEffect != null) {
                    if (lens.renderEffect !== lensEffect) {
                        lens.renderEffect = lensEffect
                    }
                    lens
                } else {
                    if (dynamicFaceActive) {
                        val planarEffect = obtainCachedPlanarFaceEffect(liveDynamicFace)
                        if (cachedBlurred.renderEffect !== planarEffect) {
                            cachedBlurred.renderEffect = planarEffect
                        }
                    }
                    cachedBlurred
                }
            } else {
                val targetEffect = if (dynamicFaceActive) {
                    obtainCachedPlanarFaceEffect(liveDynamicFace)
                } else {
                    null
                }
                if (cachedBlurred.renderEffect !== targetEffect) {
                    cachedBlurred.renderEffect = targetEffect
                }
                cachedBlurred
            }

            val invScale = 1f / samplingScale
            withTransform({
                scale(scaleX = invScale, scaleY = invScale, pivot = Offset.Zero)
            }) {
                drawLayer(layerToDraw)
            }
        }

        drawContent()
    }

    private fun obtainCachedBlurVibrancyEffect(
        scaledBlur: Float,
        blurKey: Int,
        vibrancy: Boolean,
        recipe: LiquidGlassFaceRecipe,
        faceKey: Int,
    ): RenderEffect? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return null
        if (
            cachedBlurEffectValid &&
            cachedBlurEffectKey == blurKey &&
            cachedBlurEffectVibrancy == vibrancy &&
            cachedBlurEffectFaceKey == faceKey
        ) {
            return cachedBlurEffect
        }
        val blurEffect = if (scaledBlur > LIQUID_GLASS_MIN_BLUR_PX) {
            AndroidRenderEffect.createBlurEffect(
                scaledBlur,
                scaledBlur,
                Shader.TileMode.CLAMP,
            )
        } else {
            null
        }
        val faceEffect = if (vibrancy && recipe.enabled) {
            val shader = planarFaceShader ?: runCatching {
                RuntimeShader(LIQUID_GLASS_PLANAR_FACE_AGSL)
            }.getOrNull()?.also { planarFaceShader = it }
            if (shader != null) {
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
                AndroidRenderEffect.createRuntimeShaderEffect(shader, "content")
            } else {
                null
            }
        } else {
            null
        }
        // Match SharedBlurredBackdropNode's exact blur -> Glasmio face transfer order.
        val chained = when {
            blurEffect != null && faceEffect != null ->
                AndroidRenderEffect.createChainEffect(faceEffect, blurEffect)
            blurEffect != null -> blurEffect
            faceEffect != null -> faceEffect
            else -> null
        }
        val composed = chained?.asComposeRenderEffect()
        cachedBlurEffect = composed
        cachedBlurEffectKey = blurKey
        cachedBlurEffectVibrancy = vibrancy
        cachedBlurEffectFaceKey = faceKey
        cachedBlurEffectValid = true
        return composed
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

    private fun obtainCachedLensEffect(
        uniforms: MorphVesselLensUniforms,
        dynamicFace: LiquidGlassFaceRecipe,
        dynamicFaceActive: Boolean,
        safeBlurPx: Float,
        samplingScale: Float,
        density: Float,
        layerW: Int,
        layerH: Int,
        useVariableBlur: Boolean,
    ): RenderEffect? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return null
        val scaledBlur = safeBlurPx * samplingScale
        val blurKey = (scaledBlur * 4f).roundToInt()
        val sigma = computeVariableBlurSigmaPx(scaledBlur)
        val highTap = shouldUseHighTapVariableBlur(sigma)
        val edgeBand = resolveEdgeClearBlurBand(min(uniforms.uSizeX, uniforms.uSizeY), density)
        val edgeClearKey = (edgeBand.clearRimPx * 4f).roundToInt()
        val edgeFadeKey = (edgeBand.fadeEndPx * 4f).roundToInt()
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
            cachedLensVarBlur == useVariableBlur &&
            cachedLensBlurKey == blurKey &&
            cachedLensLayerW == layerW &&
            cachedLensLayerH == layerH &&
            cachedLensEdgeClearKey == edgeClearKey &&
            cachedLensEdgeFadeKey == edgeFadeKey &&
            cachedLensHighTap == highTap &&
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

        val variableBlurEffect = if (useVariableBlur) {
            runCatching {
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
                    uniforms = uniforms,
                    layerW = layerW,
                    layerH = layerH,
                    sigma = sigma,
                    edgeBand = edgeBand,
                    dirX = 1f,
                    dirY = 0f,
                )
                configureVariableBlurShader(
                    shader = vShader,
                    uniforms = uniforms,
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
        } else {
            null
        }
        if (useVariableBlur && variableBlurEffect == null) {
            return null
        }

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
            // Glasmio face transfer is already baked into cachedBlurredLayer when faceRecipeProvider is null.
            shader.setFloatUniform("uVibrancy", 0f)
        }

        // Create a fresh RenderEffect wrapper on quantized uniform changes so Android 13-16 HWUI snapshots uniforms.
        val lensEffect = AndroidRenderEffect.createRuntimeShaderEffect(shader, "content")
        val chained = if (variableBlurEffect != null) {
            AndroidRenderEffect.createChainEffect(lensEffect, variableBlurEffect)
        } else {
            lensEffect
        }
        val effect = chained.asComposeRenderEffect()
        cachedLensEffect = effect
        cachedLensEffectValid = true
        cachedLensVarBlur = useVariableBlur
        cachedLensBlurKey = blurKey
        cachedLensLayerW = layerW
        cachedLensLayerH = layerH
        cachedLensEdgeClearKey = edgeClearKey
        cachedLensEdgeFadeKey = edgeFadeKey
        cachedLensHighTap = highTap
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

    private fun configureVariableBlurShader(
        shader: RuntimeShader,
        uniforms: MorphVesselLensUniforms,
        layerW: Int,
        layerH: Int,
        sigma: Float,
        edgeBand: EdgeClearBlurBand,
        dirX: Float,
        dirY: Float,
    ) {
        shader.setFloatUniform("uSize", uniforms.uSizeX, uniforms.uSizeY)
        shader.setFloatUniform("uOffset", uniforms.uOffsetX, uniforms.uOffsetY)
        val r = uniforms.cornerRadiusScaled
        shader.setFloatUniform("uCornerRadii", r, r, r, r)
        shader.setFloatUniform("uLayerBounds", layerW - 1f, layerH - 1f)
        shader.setFloatUniform("uMaxSigma", sigma)
        shader.setFloatUniform("uEdgeClearPx", edgeBand.clearRimPx)
        shader.setFloatUniform("uEdgeFadeEndPx", edgeBand.fadeEndPx)
        shader.setFloatUniform("uDir", dirX, dirY)
    }
}
