package com.amplayer.navidrome.core.liquidglass.optics

import android.graphics.RenderEffect as AndroidRenderEffect
import android.graphics.RuntimeShader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.layer.CompositingStrategy as LayerCompositingStrategy
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.lerp as lerpColor
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.GlobalPositionAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.node.requireGraphicsContext
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.core.liquidglass.tokens.LiquidGlassTier
import com.amplayer.navidrome.core.liquidglass.tokens.LocalLiquidGlassTier
import com.amplayer.navidrome.core.liquidglass.tokens.ResolvedGlassEngine
import com.amplayer.navidrome.core.liquidglass.tokens.resolveGlassEngine
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.roundToInt

internal const val PROGRESSIVE_TOP_EDGE_FEATHER_START: Float = 0.72f
internal const val PROGRESSIVE_TOP_FAST_KERNEL_MAX_SIGMA: Float = 3.5f
internal const val PROGRESSIVE_TOP_MIN_SIGMA_PX: Float = 0.3f

/**
 * Validated, resolution-scaled optical specification for a single frame of
 * [ProgressiveTopBlurNode].
 */
@Immutable
internal data class ProgressiveTopBlurSpec(
    val active: Boolean,
    val samplingScale: Float = 1f,
    val scaledWidth: Int = 0,
    val scaledActiveHeight: Int = 0,
    val scaledBottomPad: Int = 0,
    val layerHeight: Int = 0,
    val scaledMaxSigma: Float = 0f,
    val useFastKernel: Boolean = true,
)

/**
 * Pure Kotlin solver mapping full-resolution scrim bounds and [maxBlurRadiusPx] into the
 * downsampled layer dimensions, bottom padding apron (so vertical Gaussian taps sample real
 * scrolling content beneath the scrim), and Gaussian sigma for [PROGRESSIVE_TOP_BLUR_AGSL].
 */
internal fun computeProgressiveTopBlurSpec(
    widthPx: Float,
    heightPx: Float,
    maxBlurRadiusPx: Float,
): ProgressiveTopBlurSpec {
    if (
        !widthPx.isFinite() ||
        !heightPx.isFinite() ||
        !maxBlurRadiusPx.isFinite() ||
        min(widthPx, heightPx) < LIQUID_GLASS_MIN_DIMENSION_PX ||
        maxBlurRadiusPx <= LIQUID_GLASS_MIN_BLUR_PX
    ) {
        return ProgressiveTopBlurSpec(active = false)
    }

    val safeRadiusPx = maxBlurRadiusPx.coerceAtMost(heightPx * 0.65f)
    // Match Skia BlurMaskFilter/createBlurEffect radius-to-sigma conversion.
    val fullMaxSigmaPx = (safeRadiusPx * 0.57735f + 0.5f).coerceAtMost(heightPx * 0.35f)
    if (fullMaxSigmaPx < PROGRESSIVE_TOP_MIN_SIGMA_PX) {
        return ProgressiveTopBlurSpec(active = false)
    }

    val samplingScale = resolveBackdropSamplingScale(
        blurRadiusPx = safeRadiusPx,
        chromaticAberration = false,
        allowHalfRes = true,
    )
    val scaledWidth = ceil(widthPx * samplingScale).toInt().coerceAtLeast(1)
    val scaledActiveHeight = ceil(heightPx * samplingScale).toInt().coerceAtLeast(1)
    val scaledMaxSigma = fullMaxSigmaPx * samplingScale
    if (scaledMaxSigma < PROGRESSIVE_TOP_MIN_SIGMA_PX) {
        return ProgressiveTopBlurSpec(active = false)
    }

    // Bottom apron ensures downward vertical blur taps in the active zone read live scrolling
    // content below the scrim instead of clamping/smearing the bottom row.
    val scaledBottomPad = ceil(scaledMaxSigma * 1.6f).toInt().coerceAtLeast(2)
    val layerHeight = scaledActiveHeight + scaledBottomPad

    return ProgressiveTopBlurSpec(
        active = true,
        samplingScale = samplingScale,
        scaledWidth = scaledWidth,
        scaledActiveHeight = scaledActiveHeight,
        scaledBottomPad = scaledBottomPad,
        layerHeight = layerHeight,
        scaledMaxSigma = scaledMaxSigma,
        useFastKernel = scaledMaxSigma <= PROGRESSIVE_TOP_FAST_KERNEL_MAX_SIGMA,
    )
}

/**
 * Exact Kotlin mirror of the AGSL variable-radius progressive blur mask curve:
 * smoothstep falloff from `1.0` at `t = 0` (top edge) to `0.0` at `t = 1` (bottom edge).
 */
internal fun evaluateProgressiveTopBlurMask(t: Float): Float {
    if (!t.isFinite()) return 0f
    val u = (1f - t.coerceIn(0f, 1f)).coerceIn(0f, 1f)
    return u * u * (3f - 2f * u)
}

/**
 * Exact Kotlin mirror of the AGSL bottom alpha feather curve:
 * - `1.0` across the top `72%` (`t <= 0.72`) where variable blur is strong, preventing sharp-under-blur
 *   double-vision halos.
 * - C1-smooth falloff `1.0 -> 0.0` across the bottom `28%` (`t in [0.72, 1.0]`) where blur sigma is
 *   already very light, eliminating any `0.5x`/`1.0x` boundary step and reaching exact `0.0` at `t = 1`.
 */
internal fun evaluateProgressiveTopEdgeAlpha(t: Float): Float {
    if (!t.isFinite()) return 0f
    if (t <= PROGRESSIVE_TOP_EDGE_FEATHER_START) return 1f
    if (t >= 1f) return 0f
    val u = ((1f - t) / (1f - PROGRESSIVE_TOP_EDGE_FEATHER_START)).coerceIn(0f, 1f)
    return u * u * (3f - 2f * u)
}

/**
 * Edge-free vertical progressive top blur + protective gradient scrim for top navigation headers.
 *
 * - **API 33+ with live [LiquidBackdrop]**: renders a `0.5x` half-resolution two-pass separable
 *   variable-radius Gaussian blur (`sigma` smoothly varies from [maxBlurRadius] at `y = 0` down to
 *   exact `0` at `y = height`, with C1 bottom feathering across the lowest 28% for zero resolution
 *   seam and zero double-vision halo). Protected by [LiquidBackdropRecordingGuard] per-backdrop
 *   recursion guard, cached `RenderEffect` (zero per-frame allocations), zero `OnPreDrawListener`
 *   (idle = 0 frames), and zero extra `BlendMode.DstIn` offscreen layer.
 * - **API 29–32 / static fallback / disabled**: bypasses GPU blur completely and invokes
 *   [onDrawOverlay] (with `isBlurActive = false`) or draws a smooth vertical [scrimColor] fallback.
 * - Reads [alphaProvider] and [canSampleBackdrop] strictly in draw phase for zero recomposition.
 */
@Composable
fun Modifier.liquidProgressiveTopBlur(
    backdrop: LiquidBackdrop? = LocalLiquidBackdrop.current,
    maxBlurRadius: Dp = 14.dp,
    scrimColor: Color = Color.Transparent,
    alphaProvider: () -> Float = { 1f },
    blurEnabled: Boolean = true,
    glassTier: LiquidGlassTier = LocalLiquidGlassTier.current,
    topBackdropDarkness: Float? = null,
    canSampleBackdrop: (() -> Boolean)? = null,
    onDrawOverlay: (DrawScope.(isBlurActive: Boolean, alpha: Float) -> Unit)? = null,
): Modifier {
    val effectiveScrimColor = resolveAdaptiveProgressiveTopScrimColor(
        baseScrimColor = scrimColor,
        topBackdropDarkness = topBackdropDarkness,
    )
    val engine = resolveGlassEngine(
        tier = glassTier,
        sdkInt = Build.VERSION.SDK_INT,
        blurEnabled = blurEnabled,
        hasBackdrop = backdrop != null,
    )

    if (
        engine == ResolvedGlassEngine.LIQUID_GLASS_BACKDROP &&
        backdrop != null &&
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
    ) {
        return this.then(
            ProgressiveTopBlurElement(
                backdrop = backdrop,
                maxBlurRadius = maxBlurRadius,
                scrimColor = effectiveScrimColor,
                alphaProvider = alphaProvider,
                canSampleBackdrop = canSampleBackdrop,
                onDrawOverlay = onDrawOverlay,
            ),
        )
    }

    if (onDrawOverlay != null) {
        return this.drawBehind {
            val a = sanitizeProgressiveAlpha(alphaProvider())
            if (a > 0.001f && size.width > 0f && size.height > 0f) {
                onDrawOverlay(false, a)
            }
        }
    }

    return this.drawProgressiveFallbackScrim(
        scrimColor = effectiveScrimColor,
        alphaProvider = alphaProvider,
    )
}

private class ProgressiveTopBlurElement(
    val backdrop: LiquidBackdrop,
    val maxBlurRadius: Dp,
    val scrimColor: Color,
    val alphaProvider: () -> Float,
    val canSampleBackdrop: (() -> Boolean)?,
    val onDrawOverlay: (DrawScope.(isBlurActive: Boolean, alpha: Float) -> Unit)?,
) : ModifierNodeElement<ProgressiveTopBlurNode>() {
    override fun create(): ProgressiveTopBlurNode = ProgressiveTopBlurNode(
        backdrop = backdrop,
        maxBlurRadius = maxBlurRadius,
        scrimColor = scrimColor,
        alphaProvider = alphaProvider,
        canSampleBackdrop = canSampleBackdrop,
        onDrawOverlay = onDrawOverlay,
    )

    override fun update(node: ProgressiveTopBlurNode) {
        val changed = node.backdrop !== backdrop ||
            node.maxBlurRadius != maxBlurRadius ||
            node.scrimColor != scrimColor ||
            node.alphaProvider != alphaProvider ||
            node.canSampleBackdrop != canSampleBackdrop ||
            node.onDrawOverlay != onDrawOverlay
        node.backdrop = backdrop
        node.maxBlurRadius = maxBlurRadius
        node.scrimColor = scrimColor
        node.alphaProvider = alphaProvider
        node.canSampleBackdrop = canSampleBackdrop
        node.onDrawOverlay = onDrawOverlay
        if (changed) {
            node.invalidateDraw()
        }
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "liquidProgressiveTopBlur"
        properties["maxBlurRadius"] = maxBlurRadius
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ProgressiveTopBlurElement) return false
        return backdrop === other.backdrop &&
            maxBlurRadius == other.maxBlurRadius &&
            scrimColor == other.scrimColor &&
            alphaProvider == other.alphaProvider &&
            canSampleBackdrop == other.canSampleBackdrop &&
            onDrawOverlay == other.onDrawOverlay
    }

    override fun hashCode(): Int {
        var result = System.identityHashCode(backdrop)
        result = 31 * result + maxBlurRadius.hashCode()
        result = 31 * result + scrimColor.hashCode()
        result = 31 * result + alphaProvider.hashCode()
        result = 31 * result + (canSampleBackdrop?.hashCode() ?: 0)
        result = 31 * result + (onDrawOverlay?.hashCode() ?: 0)
        return result
    }
}

private class ProgressiveTopBlurNode(
    var backdrop: LiquidBackdrop,
    var maxBlurRadius: Dp,
    var scrimColor: Color,
    var alphaProvider: () -> Float,
    var canSampleBackdrop: (() -> Boolean)?,
    var onDrawOverlay: (DrawScope.(isBlurActive: Boolean, alpha: Float) -> Unit)?,
) : Modifier.Node(), DrawModifierNode, GlobalPositionAwareModifierNode {

    private var blurLayer: GraphicsLayer? = null
    private var targetCoordinates: LayoutCoordinates? = null
    private var lastPosInWindow: Offset = Offset.Unspecified
    private var lastCoordSize: IntSize = IntSize.Zero

    private var cachedEffect: RenderEffect? = null
    private var cachedEffectValid: Boolean = false
    private var cachedLayerW: Int = -1
    private var cachedLayerH: Int = -1
    private var cachedActiveH: Int = -1
    private var cachedSigmaKey: Int = -1
    private var cachedFastKernel: Boolean = false

    private var cachedDefaultScrimColor: Color = Color.Unspecified
    private var cachedDefaultScrimHeight: Float = Float.NaN
    private var cachedDefaultBlurredBrush: Brush? = null
    private var cachedDefaultFallbackBrush: Brush? = null

    override fun onDetach() {
        blurLayer?.let { requireGraphicsContext().releaseGraphicsLayer(it) }
        blurLayer = null
        targetCoordinates = null
        lastPosInWindow = Offset.Unspecified
        lastCoordSize = IntSize.Zero
        cachedEffect = null
        cachedEffectValid = false
        cachedDefaultBlurredBrush = null
        cachedDefaultFallbackBrush = null
    }

    private fun obtainOrCreateBlurLayer(): GraphicsLayer? {
        val existing = blurLayer
        if (existing != null && !existing.isReleased) return existing
        if (!isAttached) return null
        return requireGraphicsContext().createGraphicsLayer().apply {
            compositingStrategy = LayerCompositingStrategy.Auto
        }.also { blurLayer = it }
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
        val a = sanitizeProgressiveAlpha(alphaProvider())
        val width = size.width
        val height = size.height
        if (a <= 0.001f || !width.isFinite() || !height.isFinite() || width <= 0f || height <= 0f) {
            drawContent()
            return
        }

        val rawBackdrop = backdrop.raw
        val sourceCoords = rawBackdrop.layerCoordinates
        val targetCoords = targetCoordinates
        var didDrawBlur = false

        if (
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            !LiquidBackdropRecordingGuard.isRecording(backdrop.recordingToken) &&
            canSampleFreezableBackdrop(
                isSourceEnabled = rawBackdrop.isSourceEnabled,
                hasRecorded = rawBackdrop.hasRecorded,
                isReleased = rawBackdrop.graphicsLayer.isReleased,
            ) &&
            sourceCoords != null &&
            sourceCoords.isAttached &&
            targetCoords != null &&
            targetCoords.isAttached &&
            (canSampleBackdrop?.invoke() != false)
        ) {
            val spec = computeProgressiveTopBlurSpec(
                widthPx = width,
                heightPx = height,
                maxBlurRadiusPx = maxBlurRadius.toPx(),
            )
            if (spec.active) {
                val layer = obtainOrCreateBlurLayer()
                val effect = obtainCachedProgressiveBlurEffect(spec)
                if (layer != null && effect != null) {
                    if (layer.renderEffect !== effect) {
                        layer.renderEffect = effect
                    }
                    if (layer.alpha != a) {
                        layer.alpha = a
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
                    val invSx = spec.samplingScale / liveScaleX
                    val invSy = spec.samplingScale / liveScaleY

                    layer.record(size = IntSize(spec.scaledWidth, spec.layerHeight)) {
                        withTransform({
                            scale(scaleX = invSx, scaleY = invSy, pivot = Offset.Zero)
                            translate(left = -topLeft.x, top = -topLeft.y)
                        }) {
                            drawLayer(rawBackdrop.graphicsLayer)
                        }
                    }

                    val invScale = 1f / spec.samplingScale
                    clipRect(left = 0f, top = 0f, right = width, bottom = height) {
                        withTransform({
                            scale(scaleX = invScale, scaleY = invScale, pivot = Offset.Zero)
                        }) {
                            drawLayer(layer)
                        }
                    }
                    didDrawBlur = true
                }
            }
        }

        val customOverlay = onDrawOverlay
        if (customOverlay != null) {
            customOverlay(didDrawBlur, a)
        } else if (scrimColor.alpha > 0.001f) {
            val brush = obtainDefaultScrimBrush(scrimColor, height, didDrawBlur)
            drawRect(brush = brush, alpha = a)
        }

        drawContent()
    }

    private fun obtainDefaultScrimBrush(color: Color, height: Float, blurred: Boolean): Brush {
        if (cachedDefaultScrimColor != color || cachedDefaultScrimHeight != height) {
            cachedDefaultScrimColor = color
            cachedDefaultScrimHeight = height
            cachedDefaultBlurredBrush = Brush.verticalGradient(
                0.00f to color.copy(alpha = 0.74f),
                0.45f to color.copy(alpha = 0.46f),
                0.80f to color.copy(alpha = 0.14f),
                1.00f to Color.Transparent,
                startY = 0f,
                endY = height,
            )
            cachedDefaultFallbackBrush = Brush.verticalGradient(
                0.00f to color.copy(alpha = 0.94f),
                0.42f to color.copy(alpha = 0.72f),
                0.78f to color.copy(alpha = 0.30f),
                1.00f to Color.Transparent,
                startY = 0f,
                endY = height,
            )
        }
        return if (blurred) cachedDefaultBlurredBrush!! else cachedDefaultFallbackBrush!!
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun obtainCachedProgressiveBlurEffect(spec: ProgressiveTopBlurSpec): RenderEffect? {
        val sigmaKey = (spec.scaledMaxSigma * 4f).roundToInt()
        if (
            cachedEffectValid &&
            cachedLayerW == spec.scaledWidth &&
            cachedLayerH == spec.layerHeight &&
            cachedActiveH == spec.scaledActiveHeight &&
            cachedSigmaKey == sigmaKey &&
            cachedFastKernel == spec.useFastKernel
        ) {
            return cachedEffect
        }

        val pair = runCatching {
            if (spec.useFastKernel) {
                ProgressiveTopBlurFastShaders.get()
            } else {
                ProgressiveTopBlurShaders.get()
            }
        }.getOrNull() ?: return null

        val layerW = spec.scaledWidth.toFloat()
        val layerH = spec.layerHeight.toFloat()
        val activeH = spec.scaledActiveHeight.toFloat()

        val effect = runCatching {
            val hShader = pair[0]
            hShader.setFloatUniform("uLayerSize", layerW, layerH)
            hShader.setFloatUniform("uActiveHeight", activeH)
            hShader.setFloatUniform("uMaxSigma", spec.scaledMaxSigma)
            hShader.setFloatUniform("uDir", 1f, 0f)
            hShader.setFloatUniform("uApplyEdgeFade", 0f)
            val hEffect = AndroidRenderEffect.createRuntimeShaderEffect(hShader, "content")

            val vShader = pair[1]
            vShader.setFloatUniform("uLayerSize", layerW, layerH)
            vShader.setFloatUniform("uActiveHeight", activeH)
            vShader.setFloatUniform("uMaxSigma", spec.scaledMaxSigma)
            vShader.setFloatUniform("uDir", 0f, 1f)
            vShader.setFloatUniform("uApplyEdgeFade", 1f)
            val vEffect = AndroidRenderEffect.createRuntimeShaderEffect(vShader, "content")

            AndroidRenderEffect.createChainEffect(vEffect, hEffect).asComposeRenderEffect()
        }.getOrNull() ?: return null

        cachedEffect = effect
        cachedEffectValid = true
        cachedLayerW = spec.scaledWidth
        cachedLayerH = spec.layerHeight
        cachedActiveH = spec.scaledActiveHeight
        cachedSigmaKey = sigmaKey
        cachedFastKernel = spec.useFastKernel
        return effect
    }
}

/**
 * Adapts the progressive top blur's protective mist hue to the live luminance of content scrolling
 * beneath the top chrome (`topBackdropDarkness = 0f` -> bright light mist, `1f` -> soft dark mist)
 * while preserving a subtle 20% tie to [baseScrimColor] so dark covers under a light top bar (or
 * light covers under a dark top bar) blend organically without harsh contrast slabs.
 */
fun resolveAdaptiveProgressiveTopScrimColor(
    baseScrimColor: Color,
    topBackdropDarkness: Float?,
): Color {
    if (baseScrimColor.alpha <= 0.001f || topBackdropDarkness == null || !topBackdropDarkness.isFinite()) {
        return baseScrimColor
    }
    val darkness = topBackdropDarkness.coerceIn(0f, 1f)
    val adaptiveMist = lerpColor(Color(0xFFF6F6FA), Color(0xFF121216), darkness)
    return lerpColor(adaptiveMist, baseScrimColor.copy(alpha = 1f), 0.20f)
        .copy(alpha = baseScrimColor.alpha)
}

private fun Modifier.drawProgressiveFallbackScrim(
    scrimColor: Color,
    alphaProvider: () -> Float,
): Modifier = this.drawBehind {
    val a = sanitizeProgressiveAlpha(alphaProvider())
    if (a <= 0.001f || scrimColor.alpha <= 0.001f || size.height <= 0f || size.width <= 0f) {
        return@drawBehind
    }
    drawRect(
        brush = Brush.verticalGradient(
            0.00f to scrimColor.copy(alpha = 0.94f * a),
            0.42f to scrimColor.copy(alpha = 0.72f * a),
            0.78f to scrimColor.copy(alpha = 0.30f * a),
            1.00f to Color.Transparent,
        ),
    )
}

internal fun sanitizeProgressiveAlpha(raw: Float): Float =
    if (raw.isFinite()) raw.coerceIn(0f, 1f) else 0f

/**
 * Generates a separable hardware-bilinear-paired variable-radius Gaussian blur AGSL shader.
 *
 * - `halfTaps = 16` -> 17 bilinear evaluations (equivalent to 33-tap ±3σ Gaussian) for larger radii.
 * - `halfTaps = 8`  -> 9 bilinear evaluations (equivalent to 17-tap ±3σ Gaussian) for small radii.
 */
internal fun buildProgressiveTopBlurAgsl(halfTaps: Int): String {
    require(halfTaps > 0 && halfTaps % 2 == 0) { "halfTaps must be a positive even integer" }
    fun buildBilinearTapKernel(
        kernelHalfTaps: Int,
        accName: String,
        stepName: String,
    ): Pair<String, String> {
        val stepFactor = 3.0 / kernelHalfTaps
        val raw = DoubleArray(kernelHalfTaps + 1) { i ->
            val x = i * stepFactor
            exp(-0.5 * x * x)
        }
        var sum = raw[0]
        for (i in 1..kernelHalfTaps) {
            sum += 2.0 * raw[i]
        }
        val w0Str = String.format(Locale.US, "%.8f", raw[0] / sum)
        val stepStr = String.format(Locale.US, "%.6f", stepFactor)
        val pairs = kernelHalfTaps / 2
        val taps = (0 until pairs).joinToString("\n        ") { pair ->
            val i1 = pair * 2 + 1
            val i2 = i1 + 1
            val w1 = raw[i1]
            val w2 = raw[i2]
            val wPair = (w1 + w2) / sum
            val offset = (i1 * w1 + i2 * w2) / (w1 + w2)
            val wStr = String.format(Locale.US, "%.8f", wPair)
            val oStr = String.format(Locale.US, "%.6f", offset)
            "$accName += tap(p, $stepName * $oStr, lo, hi) * half($wStr);"
        }
        return "$w0Str|$stepStr" to taps
    }

    val stepFactor = 3.0 / halfTaps
    val raw = DoubleArray(halfTaps + 1) { i ->
        val x = i * stepFactor
        exp(-0.5 * x * x)
    }
    var sum = raw[0]
    for (i in 1..halfTaps) {
        sum += 2.0 * raw[i]
    }
    val w0 = String.format(Locale.US, "%.8f", raw[0] / sum)
    val stepStr = String.format(Locale.US, "%.6f", stepFactor)
    val featherStartStr = String.format(Locale.US, "%.4f", PROGRESSIVE_TOP_EDGE_FEATHER_START)
    val minSigmaStr = String.format(Locale.US, "%.4f", PROGRESSIVE_TOP_MIN_SIGMA_PX)
    val pairs = halfTaps / 2
    val unrolledTaps = (0 until pairs).joinToString("\n    ") { pair ->
        val i1 = pair * 2 + 1
        val i2 = i1 + 1
        val w1 = raw[i1]
        val w2 = raw[i2]
        val wPair = (w1 + w2) / sum
        val offset = (i1 * w1 + i2 * w2) / (w1 + w2)
        val wStr = String.format(Locale.US, "%.8f", wPair)
        val oStr = String.format(Locale.US, "%.6f", offset)
        "acc += tap(p, stepVec * $oStr, lo, hi) * half($wStr);"
    }
    val adaptiveLowSigmaBranches = if (halfTaps > 8) {
        val (meta4, taps4) = buildBilinearTapKernel(kernelHalfTaps = 4, accName = "fast4", stepName = "step4")
        val (w04, step4) = meta4.split("|")
        val (meta8, taps8) = buildBilinearTapKernel(kernelHalfTaps = 8, accName = "fast8", stepName = "step8")
        val (w08, step8) = meta8.split("|")
        """
    if (s < 1.5) {
        float2 step4 = uDir * (s * $step4);
        half4 c4 = content.eval(clamp(p, lo, hi));
        half4 fast4 = c4 * half($w04);
        $taps4
        return fast4 * fade;
    }
    if (s < 3.6) {
        float2 step8 = uDir * (s * $step8);
        half4 c8 = content.eval(clamp(p, lo, hi));
        half4 fast8 = c8 * half($w08);
        $taps8
        return fast8 * fade;
    }"""
    } else {
        ""
    }
    return """
uniform shader content;
uniform float2 uLayerSize;
uniform float uActiveHeight;
uniform float uMaxSigma;
uniform float2 uDir;
uniform float uApplyEdgeFade;

half blurMask(half t) {
    half u = clamp(half(1.0) - t, half(0.0), half(1.0));
    return u * u * (half(3.0) - half(2.0) * u);
}

half edgeAlpha(half t) {
    if (t <= half($featherStartStr)) return half(1.0);
    if (t >= half(1.0)) return half(0.0);
    half u = clamp((half(1.0) - t) / half(1.0 - $featherStartStr), half(0.0), half(1.0));
    return u * u * (half(3.0) - half(2.0) * u);
}

half4 tap(float2 p, float2 d, float2 lo, float2 hi) {
    float2 p1 = clamp(uLayerSize - abs(uLayerSize - abs(p + d)), lo, hi);
    float2 p2 = clamp(uLayerSize - abs(uLayerSize - abs(p - d)), lo, hi);
    return content.eval(p1) + content.eval(p2);
}

half4 main(float2 p) {
    if (p.x < 0.0 || p.y < 0.0 || p.x > uLayerSize.x || p.y > uLayerSize.y) {
        return half4(0.0);
    }
    half t = clamp(half(p.y / max(uActiveHeight, 1.0)), half(0.0), half(1.0));
    half fade = uApplyEdgeFade > 0.5 ? edgeAlpha(t) : half(1.0);
    if (fade <= half(0.001)) {
        return half4(0.0);
    }
    float2 lo = float2(0.5);
    float2 hi = max(lo, uLayerSize - 0.5);
    float s = uMaxSigma * float(blurMask(t));
    if (s < $minSigmaStr) {
        return content.eval(clamp(p, lo, hi)) * fade;
    }$adaptiveLowSigmaBranches
    float2 stepVec = uDir * (s * $stepStr);
    half4 acc = content.eval(clamp(p, lo, hi)) * half($w0);
    $unrolledTaps
    return acc * fade;
}
""".trimIndent()
}

private val PROGRESSIVE_TOP_BLUR_AGSL: String = buildProgressiveTopBlurAgsl(halfTaps = 16)
private val PROGRESSIVE_TOP_BLUR_FAST_AGSL: String = buildProgressiveTopBlurAgsl(halfTaps = 8)

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private val ProgressiveTopBlurShaders: ThreadLocal<Array<RuntimeShader>> =
    object : ThreadLocal<Array<RuntimeShader>>() {
        override fun initialValue(): Array<RuntimeShader> = arrayOf(
            RuntimeShader(PROGRESSIVE_TOP_BLUR_AGSL),
            RuntimeShader(PROGRESSIVE_TOP_BLUR_AGSL),
        )
    }

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private val ProgressiveTopBlurFastShaders: ThreadLocal<Array<RuntimeShader>> =
    object : ThreadLocal<Array<RuntimeShader>>() {
        override fun initialValue(): Array<RuntimeShader> = arrayOf(
            RuntimeShader(PROGRESSIVE_TOP_BLUR_FAST_AGSL),
            RuntimeShader(PROGRESSIVE_TOP_BLUR_FAST_AGSL),
        )
    }
