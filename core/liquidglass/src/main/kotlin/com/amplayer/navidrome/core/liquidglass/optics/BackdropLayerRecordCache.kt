package com.amplayer.navidrome.core.liquidglass.optics

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.GraphicsContext
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.layer.CompositingStrategy as LayerCompositingStrategy
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.unit.IntSize
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Holds an `Auto` effect-source layer paired with a parent `Offscreen` baked output layer.
 *
 * On Android HWUI, setting `Offscreen` on a `RenderNode` that also carries a `RenderEffect` only
 * caches the pre-effect bitmap and still re-runs the blur/AGSL `RenderEffect` on every composite.
 * Wrapping the `Auto` effect-bearing [effectSourceLayer] inside a `renderEffect = null` `Offscreen`
 * [bakedOutputLayer] caches the post-effect blurred/refracted `VkImage` so unchanged frames and
 * alpha fades skip all Gaussian blur and AGSL shader execution.
 */
internal class BakedOffscreenLayerPair {
    private var effectSourceLayer: GraphicsLayer? = null
    private var bakedOutputLayer: GraphicsLayer? = null

    val currentSource: GraphicsLayer? get() = effectSourceLayer
    val currentBaked: GraphicsLayer? get() = bakedOutputLayer

    fun obtainSource(isAttached: Boolean, graphicsContext: GraphicsContext): GraphicsLayer? {
        val existing = effectSourceLayer
        if (existing != null && !existing.isReleased) return existing
        if (!isAttached) return null
        return graphicsContext.createGraphicsLayer().apply {
            compositingStrategy = LayerCompositingStrategy.Auto
        }.also { effectSourceLayer = it }
    }

    fun obtainBaked(isAttached: Boolean, graphicsContext: GraphicsContext): GraphicsLayer? {
        val existing = bakedOutputLayer
        if (existing != null && !existing.isReleased) return existing
        if (!isAttached) return null
        return graphicsContext.createGraphicsLayer().apply {
            compositingStrategy = LayerCompositingStrategy.Offscreen
        }.also { bakedOutputLayer = it }
    }

    fun release(graphicsContext: GraphicsContext) {
        bakedOutputLayer?.let { graphicsContext.releaseGraphicsLayer(it) }
        effectSourceLayer?.let { graphicsContext.releaseGraphicsLayer(it) }
        bakedOutputLayer = null
        effectSourceLayer = null
    }
}

/**
 * Configures [effectSourceLayer] (`Auto` + [primaryEffect]) and [bakedOutputLayer] (`Offscreen` +
 * [alpha]) and updates the cached post-effect texture only when [cache] signals a stale Layer-0
 * epoch, active grace window, or geometry/effect change.
 */
internal fun DrawScope.recordCachedBackdropLayers(
    cache: BackdropLayerRecordCache,
    bakedLayer: GraphicsLayer,
    sourceLayer: GraphicsLayer,
    backdrop: LiquidBackdrop,
    sourceCoords: LayoutCoordinates,
    targetCoords: LayoutCoordinates,
    width: Float,
    height: Float,
    samplingScale: Float,
    layerW: Int,
    layerH: Int,
    scaledPad: Int,
    alpha: Float,
    primaryEffect: RenderEffect?,
    halfLayer: GraphicsLayer? = null,
    halfOverlayEffect: RenderEffect? = null,
    halfW: Int = 0,
    halfH: Int = 0,
    blurScale: Float = 1f,
    alreadyRefreshedThisFrame: Boolean = false,
) {
    if (sourceLayer.renderEffect !== primaryEffect) sourceLayer.renderEffect = primaryEffect
    if (sourceLayer.alpha != 1f) sourceLayer.alpha = 1f
    if (bakedLayer.renderEffect != null) bakedLayer.renderEffect = null
    if (bakedLayer.alpha != alpha) bakedLayer.alpha = alpha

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
    val invSx = samplingScale / liveScaleX
    val invSy = samplingScale / liveScaleY
    val useTwoTierHalfBlur = halfLayer != null && halfOverlayEffect != null
    val targetSize = IntSize(layerW, layerH)

    cache.recordIfNeeded(
        layerIdentity = bakedLayer,
        secondaryLayerIdentity = sourceLayer,
        tertiaryLayerIdentity = if (useTwoTierHalfBlur) halfLayer else null,
        backdrop = backdrop,
        topLeft = topLeft,
        bottomRight = bottomRight,
        layerW = layerW,
        layerH = layerH,
        secondaryW = if (useTwoTierHalfBlur) halfW else 0,
        secondaryH = if (useTwoTierHalfBlur) halfH else 0,
        variantFlag = useTwoTierHalfBlur,
        primaryEffect = primaryEffect,
        secondaryEffect = if (useTwoTierHalfBlur) halfOverlayEffect else null,
        alreadyRefreshedThisFrame = alreadyRefreshedThisFrame,
    ) {
        val rawLayer = backdrop.raw.graphicsLayer
        if (useTwoTierHalfBlur) {
            if (halfLayer.renderEffect !== halfOverlayEffect) {
                halfLayer.renderEffect = halfOverlayEffect
            }
            val halfPad = scaledPad * blurScale
            halfLayer.record(size = IntSize(halfW, halfH)) {
                withTransform({
                    translate(left = halfPad, top = halfPad)
                    scale(scaleX = invSx * blurScale, scaleY = invSy * blurScale, pivot = Offset.Zero)
                    translate(left = -topLeft.x, top = -topLeft.y)
                }) {
                    drawLayer(rawLayer)
                }
            }
        }
        sourceLayer.record(size = targetSize) {
            withTransform({
                if (scaledPad != 0) translate(left = scaledPad.toFloat(), top = scaledPad.toFloat())
                scale(scaleX = invSx, scaleY = invSy, pivot = Offset.Zero)
                translate(left = -topLeft.x, top = -topLeft.y)
            }) {
                drawLayer(rawLayer)
            }
            if (useTwoTierHalfBlur) {
                val invBlurScale = 1f / blurScale
                withTransform({
                    scale(scaleX = invBlurScale, scaleY = invBlurScale, pivot = Offset.Zero)
                }) {
                    drawLayer(halfLayer)
                }
            }
        }
        bakedLayer.record(size = targetSize) {
            drawLayer(sourceLayer)
        }
    }
}

internal fun shouldRefreshStandaloneBackdropOnPreDraw(
    isAttached: Boolean,
    registeredInSharedStrip: Boolean,
    canSampleStandalone: Boolean,
    hasRecorded: Boolean,
    layerW: Int,
    layerH: Int,
    isRecordingSource: Boolean,
    canSampleSource: Boolean,
    layer0DrawEpoch: Long,
    lastBakedDrawEpoch: Long,
    nowNs: Long,
    layer0ActiveUntilNs: Long,
    isLayer0Frozen: Boolean,
): Boolean =
    isAttached && !registeredInSharedStrip && canSampleStandalone && hasRecorded && layerW > 0 && layerH > 0 &&
        !isRecordingSource && canSampleSource &&
        shouldRefreshSharedBackdropOnPreDraw(layer0DrawEpoch, lastBakedDrawEpoch, nowNs, layer0ActiveUntilNs, false, isLayer0Frozen)

/**
 * Pure gate deciding whether a standalone offscreen glass/progressive-blur `GraphicsLayer` needs
 * to re-record from its Layer-0 source on the current draw pass.
 *
 * Skips redundant DisplayList re-recording and GPU blur/refraction re-execution whenever:
 * - The offscreen layer was already recorded for the exact same layer handles, backdrop token,
 *   Layer-0 draw epoch, relative bounds (`0.25px` tolerance), layer dimensions, and `RenderEffect`
 *   pipeline, AND
 * - Layer 0 is either explicitly frozen (`isLayer0Frozen == true`, e.g., Lyrics 2.5Hz throttle /
 *   Focus Mode) OR outside its active scroll/touch/warmup grace window.
 */
internal fun shouldRerecordStandaloneBackdropLayer(
    hasRecorded: Boolean,
    sameLayerHandles: Boolean,
    sameBackdropToken: Boolean,
    layer0DrawEpoch: Long,
    lastLayer0DrawEpoch: Long,
    isLayer0Frozen: Boolean,
    nowNs: Long,
    layer0ActiveUntilNs: Long,
    geometryOrEffectChanged: Boolean,
    alreadyRefreshedThisFrame: Boolean = false,
): Boolean {
    if (!hasRecorded || !sameLayerHandles || !sameBackdropToken || geometryOrEffectChanged) {
        return true
    }
    if (layer0DrawEpoch != lastLayer0DrawEpoch) {
        return true
    }
    if (alreadyRefreshedThisFrame || isLayer0Frozen) {
        return false
    }
    return layer0ActiveUntilNs > 0L && nowNs <= layer0ActiveUntilNs
}

/**
 * Zero-allocation memoization tracker for standalone `Offscreen` glass and progressive-blur
 * `GraphicsLayer` caches.
 */
internal class BackdropLayerRecordCache {
    private var hasRecorded: Boolean = false
    private var lastLayerIdentity: Any? = null
    private var lastSecondaryLayerIdentity: Any? = null
    private var lastTertiaryLayerIdentity: Any? = null
    private var lastBackdropToken: Any? = null
    private var lastLayer0DrawEpoch: Long = -1L
    private var lastTopLeftXKey: Int = Int.MIN_VALUE
    private var lastTopLeftYKey: Int = Int.MIN_VALUE
    private var lastBottomRightXKey: Int = Int.MIN_VALUE
    private var lastBottomRightYKey: Int = Int.MIN_VALUE
    private var lastLayerW: Int = -1
    private var lastLayerH: Int = -1
    private var lastSecondaryW: Int = -1
    private var lastSecondaryH: Int = -1
    private var lastVariantFlag: Boolean = false
    private var lastPrimaryEffect: RenderEffect? = null
    private var lastSecondaryEffect: RenderEffect? = null

    val isRecorded: Boolean get() = hasRecorded
    val recordedLayer0DrawEpoch: Long get() = lastLayer0DrawEpoch
    val recordedLayerWidth: Int get() = lastLayerW
    val recordedLayerHeight: Int get() = lastLayerH

    fun markPreDrawRefreshed(layer0DrawEpoch: Long) {
        lastLayer0DrawEpoch = layer0DrawEpoch
    }

    fun needsRecord(
        layerIdentity: Any,
        secondaryLayerIdentity: Any?,
        backdropToken: Any,
        layer0DrawEpoch: Long,
        isLayer0Frozen: Boolean,
        nowNs: Long,
        layer0ActiveUntilNs: Long,
        topLeft: Offset,
        bottomRight: Offset,
        layerW: Int,
        layerH: Int,
        secondaryW: Int = 0,
        secondaryH: Int = 0,
        variantFlag: Boolean = false,
        primaryEffect: RenderEffect? = null,
        secondaryEffect: RenderEffect? = null,
        tertiaryLayerIdentity: Any? = null,
        alreadyRefreshedThisFrame: Boolean = false,
    ): Boolean {
        val tlX = quantizeCoord(topLeft.x)
        val tlY = quantizeCoord(topLeft.y)
        val brX = quantizeCoord(bottomRight.x)
        val brY = quantizeCoord(bottomRight.y)
        val geometryOrEffectChanged =
            tlX != lastTopLeftXKey ||
                tlY != lastTopLeftYKey ||
                brX != lastBottomRightXKey ||
                brY != lastBottomRightYKey ||
                layerW != lastLayerW ||
                layerH != lastLayerH ||
                secondaryW != lastSecondaryW ||
                secondaryH != lastSecondaryH ||
                variantFlag != lastVariantFlag ||
                primaryEffect !== lastPrimaryEffect ||
                secondaryEffect !== lastSecondaryEffect
        return shouldRerecordStandaloneBackdropLayer(
            hasRecorded = hasRecorded,
            sameLayerHandles = layerIdentity === lastLayerIdentity &&
                secondaryLayerIdentity === lastSecondaryLayerIdentity &&
                tertiaryLayerIdentity === lastTertiaryLayerIdentity,
            sameBackdropToken = backdropToken === lastBackdropToken,
            layer0DrawEpoch = layer0DrawEpoch,
            lastLayer0DrawEpoch = lastLayer0DrawEpoch,
            isLayer0Frozen = isLayer0Frozen,
            nowNs = nowNs,
            layer0ActiveUntilNs = layer0ActiveUntilNs,
            geometryOrEffectChanged = geometryOrEffectChanged,
            alreadyRefreshedThisFrame = alreadyRefreshedThisFrame,
        )
    }

    fun markRecorded(
        layerIdentity: Any,
        secondaryLayerIdentity: Any?,
        backdropToken: Any,
        layer0DrawEpoch: Long,
        topLeft: Offset,
        bottomRight: Offset,
        layerW: Int,
        layerH: Int,
        secondaryW: Int = 0,
        secondaryH: Int = 0,
        variantFlag: Boolean = false,
        primaryEffect: RenderEffect? = null,
        secondaryEffect: RenderEffect? = null,
        tertiaryLayerIdentity: Any? = null,
    ) {
        hasRecorded = true
        lastLayerIdentity = layerIdentity
        lastSecondaryLayerIdentity = secondaryLayerIdentity
        lastTertiaryLayerIdentity = tertiaryLayerIdentity
        lastBackdropToken = backdropToken
        lastLayer0DrawEpoch = layer0DrawEpoch
        lastTopLeftXKey = quantizeCoord(topLeft.x)
        lastTopLeftYKey = quantizeCoord(topLeft.y)
        lastBottomRightXKey = quantizeCoord(bottomRight.x)
        lastBottomRightYKey = quantizeCoord(bottomRight.y)
        lastLayerW = layerW
        lastLayerH = layerH
        lastSecondaryW = secondaryW
        lastSecondaryH = secondaryH
        lastVariantFlag = variantFlag
        lastPrimaryEffect = primaryEffect
        lastSecondaryEffect = secondaryEffect
    }

    inline fun recordIfNeeded(
        layerIdentity: Any,
        secondaryLayerIdentity: Any?,
        backdrop: LiquidBackdrop,
        topLeft: Offset,
        bottomRight: Offset,
        layerW: Int,
        layerH: Int,
        secondaryW: Int = 0,
        secondaryH: Int = 0,
        variantFlag: Boolean = false,
        primaryEffect: RenderEffect? = null,
        secondaryEffect: RenderEffect? = null,
        tertiaryLayerIdentity: Any? = null,
        alreadyRefreshedThisFrame: Boolean = false,
        block: () -> Unit,
    ) {
        val raw = backdrop.raw
        if (
            !needsRecord(
                layerIdentity = layerIdentity,
                secondaryLayerIdentity = secondaryLayerIdentity,
                backdropToken = backdrop.recordingToken,
                layer0DrawEpoch = raw.layer0DrawEpoch,
                isLayer0Frozen = raw.isRecordingFrozen,
                nowNs = System.nanoTime(),
                layer0ActiveUntilNs = raw.layer0ActiveUntilNs,
                topLeft = topLeft,
                bottomRight = bottomRight,
                layerW = layerW,
                layerH = layerH,
                secondaryW = secondaryW,
                secondaryH = secondaryH,
                variantFlag = variantFlag,
                primaryEffect = primaryEffect,
                secondaryEffect = secondaryEffect,
                tertiaryLayerIdentity = tertiaryLayerIdentity,
                alreadyRefreshedThisFrame = alreadyRefreshedThisFrame,
            )
        ) {
            return
        }
        block()
        markRecorded(
            layerIdentity = layerIdentity,
            secondaryLayerIdentity = secondaryLayerIdentity,
            backdropToken = backdrop.recordingToken,
            layer0DrawEpoch = raw.layer0DrawEpoch,
            topLeft = topLeft,
            bottomRight = bottomRight,
            layerW = layerW,
            layerH = layerH,
            secondaryW = secondaryW,
            secondaryH = secondaryH,
            variantFlag = variantFlag,
            primaryEffect = primaryEffect,
            secondaryEffect = secondaryEffect,
            tertiaryLayerIdentity = tertiaryLayerIdentity,
        )
    }

    fun matchesLayer0DrawEpoch(layer0DrawEpoch: Long): Boolean =
        hasRecorded && lastLayer0DrawEpoch == layer0DrawEpoch

    fun invalidate() {
        hasRecorded = false
        lastLayerIdentity = null
        lastSecondaryLayerIdentity = null
        lastTertiaryLayerIdentity = null
        lastBackdropToken = null
        lastLayer0DrawEpoch = -1L
        lastPrimaryEffect = null
        lastSecondaryEffect = null
    }

    private fun quantizeCoord(v: Float): Int =
        if (v.isFinite()) (v * 4f).roundToInt() else Int.MIN_VALUE
}
