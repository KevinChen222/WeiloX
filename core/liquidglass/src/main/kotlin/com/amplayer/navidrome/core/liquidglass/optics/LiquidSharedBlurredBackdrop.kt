package com.amplayer.navidrome.core.liquidglass.optics

import android.graphics.RenderEffect as AndroidRenderEffect
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import android.view.View
import android.view.ViewTreeObserver
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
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
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.amplayer.navidrome.core.common.diagnostics.DiagnosticsGate
import com.amplayer.navidrome.core.liquidglass.diagnostics.LiquidGlassDiagnosticsBridge
import com.amplayer.navidrome.core.liquidglass.tuning.LiquidGlassFaceRecipe
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt

internal const val MAX_SHARED_BACKDROP_CAPSULES: Int = 4
private const val SHARED_CAPSULE_APRON_PX: Float = 2.0f

internal class SharedBackdropCapsuleSlot {
    var owner: Any? = null
    var active: Boolean = false
    var rectLeft: Float = 0f
    var rectTop: Float = 0f
    var rectWidth: Float = 0f
    var rectHeight: Float = 0f
    var c0: Float = 0f
    var c1: Float = 0f
    var c2: Float = 0f
    var c3: Float = 0f
    var refrH: Float = 0f
    var refrAmtSigned: Float = 0f
    var depthEffect: Float = 0f
    var applyVibrancy: Float = 0f
    var outerRefrH: Float = 0f
    var outerRefrAmt: Float = 0f
    var outerOpacity: Float = 0f
    var outerBandPx: Float = 1f
    var edgeClearPx: Float = 2f
    var edgeFadeEndPx: Float = 16f
    var faceSat: Float = 1.20f
    var faceBlack: Float = 0.40f
    var faceWhite: Float = 1.03f
    var faceRollOff: Float = 0f
    var faceFillR: Float = 1f
    var faceFillG: Float = 1f
    var faceFillB: Float = 1f
    var faceFillA: Float = 0.20f
    var bakedInStrip: Boolean = false
    var bakedLeft: Float = 0f
    var bakedTop: Float = 0f
    var bakedWidth: Float = 0f
    var bakedHeight: Float = 0f
    var onSlotBaked: (() -> Unit)? = null
}

/**
 * Pure overlap check (with bilinear apron padding) ensuring two sibling capsules baked into the
 * same [SharedBlurredBackdrop] strip never collide in the single-pass multi-capsule lens shader.
 */
internal fun sharedBackdropRectsOverlap(
    leftA: Float,
    topA: Float,
    widthA: Float,
    heightA: Float,
    leftB: Float,
    topB: Float,
    widthB: Float,
    heightB: Float,
    apronPx: Float = SHARED_CAPSULE_APRON_PX,
): Boolean {
    val pad = apronPx.coerceAtLeast(0f)
    val aRight = leftA + widthA + pad
    val aBottom = topA + heightA + pad
    val bRight = leftB + widthB + pad
    val bBottom = topB + heightB + pad
    return (leftA - pad) < bRight &&
        aRight > (leftB - pad) &&
        (topA - pad) < bBottom &&
        aBottom > (topB - pad)
}

/**
 * Shared pre-blurred + pre-refracted half-resolution backdrop strip hosted by a multi-capsule
 * container (such as `AmSplitGlassBottomDock`).
 *
 * Sibling Liquid Glass surfaces (MiniPlayer, TabBar capsule, Search circle) register their optical
 * rounded-rect slots into this strip so HWUI executes **ONE** shared `0.5x` offscreen layer flush
 * (`1` clipped replay of `rawSource` + `2` Gaussian blur passes + `1` fused multi-capsule
 * `lens + vibrancy` AGSL pass) and every registered capsule blits directly from [blurredLayer] onto
 * the main framebuffer with **zero** per-capsule offscreen `GraphicsLayer` or `RenderEffect`.
 */
@Stable
class SharedBlurredBackdrop internal constructor() {
    internal var sourceBackdrop: LiquidBackdrop? = null
    internal var blurredLayer: GraphicsLayer? = null
    internal var frozenBakedBitmap: ImageBitmap? by mutableStateOf(null)
    internal var stripCoordinates: LayoutCoordinates? by mutableStateOf(null)
    internal var stripSize: Size = Size.Zero
    internal var samplingScale: Float = 1f
    internal var blurRadiusPx: Float = 0f
    internal var extraMarginPx: Float = 0f
    internal var scaledPadPx: Int = 0
    internal var hasRecorded: Boolean = false
    internal var lastBakedDrawEpoch: Long = -1L
    internal var multiCapsuleShaderAvailable: Boolean = true

    /** `true` while this shared strip has a live recorded backdrop available for zero-layer blits. */
    val isStripActive: Boolean
        get() = hasRecorded

    internal val slots: Array<SharedBackdropCapsuleSlot> =
        Array(MAX_SHARED_BACKDROP_CAPSULES) { SharedBackdropCapsuleSlot() }
    internal var onSlotsChanged: (() -> Unit)? = null

    /**
     * Registers or updates a capsule's optical lens/vibrancy parameters in [blurredLayer] pixel
     * space. Returns `true` when the capsule fits cleanly without overlapping any sibling slot and
     * can blit directly from [blurredLayer] (zero per-capsule offscreen layer).
     */
    internal fun registerOrUpdateCapsule(
        owner: Any,
        rectLeft: Float,
        rectTop: Float,
        rectWidth: Float,
        rectHeight: Float,
        c0: Float,
        c1: Float,
        c2: Float,
        c3: Float,
        refrH: Float,
        refrAmtSigned: Float,
        depthEffect: Float,
        applyVibrancy: Float,
        outerRefrH: Float = 0f,
        outerRefrAmt: Float = 0f,
        outerOpacity: Float = 0f,
        outerBandPx: Float = 1f,
        faceRecipe: LiquidGlassFaceRecipe = LiquidGlassFaceRecipe.LightRegular,
        edgeClearPx: Float = 2f,
        edgeFadeEndPx: Float = 16f,
    ): Boolean = registerOrUpdateCapsuleForDraw(
        owner, rectLeft, rectTop, rectWidth, rectHeight, c0, c1, c2, c3, refrH, refrAmtSigned,
        depthEffect, applyVibrancy, outerRefrH, outerRefrAmt, outerOpacity, outerBandPx,
        faceRecipe, edgeClearPx, edgeFadeEndPx, onSlotBaked = null,
    ) != SharedCapsuleRegistrationStatus.REJECTED

    internal fun registerOrUpdateCapsuleForDraw(
        owner: Any,
        rectLeft: Float,
        rectTop: Float,
        rectWidth: Float,
        rectHeight: Float,
        c0: Float,
        c1: Float,
        c2: Float,
        c3: Float,
        refrH: Float,
        refrAmtSigned: Float,
        depthEffect: Float,
        applyVibrancy: Float,
        outerRefrH: Float = 0f,
        outerRefrAmt: Float = 0f,
        outerOpacity: Float = 0f,
        outerBandPx: Float = 1f,
        faceRecipe: LiquidGlassFaceRecipe = LiquidGlassFaceRecipe.LightRegular,
        edgeClearPx: Float = 2f,
        edgeFadeEndPx: Float = 16f,
        onSlotBaked: (() -> Unit)? = null,
    ): SharedCapsuleRegistrationStatus {
        if (
            !multiCapsuleShaderAvailable ||
            !rectLeft.isFinite() || !rectTop.isFinite() ||
            !rectWidth.isFinite() || !rectHeight.isFinite() ||
            rectWidth <= 1f || rectHeight <= 1f
        ) {
            unregisterCapsule(owner)
            return SharedCapsuleRegistrationStatus.REJECTED
        }

        var existingIdx = -1
        var freeIdx = -1
        for (i in 0 until MAX_SHARED_BACKDROP_CAPSULES) {
            val slot = slots[i]
            if (slot.active && slot.owner === owner) {
                existingIdx = i
            } else if (slot.active) {
                if (sharedBackdropRectsOverlap(rectLeft, rectTop, rectWidth, rectHeight, slot.rectLeft, slot.rectTop, slot.rectWidth, slot.rectHeight)) {
                    unregisterCapsule(owner)
                    return SharedCapsuleRegistrationStatus.REJECTED
                }
            } else if (freeIdx == -1) {
                freeIdx = i
            }
        }

        val targetIdx = if (existingIdx != -1) existingIdx else freeIdx
        if (targetIdx == -1) return SharedCapsuleRegistrationStatus.REJECTED

        val slot = slots[targetIdx]
        val wasPreviouslyActive = slot.active && slot.owner === owner
        val readyToBlit = isSharedCapsuleSlotBakedForRect(
            wasPreviouslyActive = wasPreviouslyActive,
            bakedInStrip = slot.bakedInStrip,
            bakedLeft = slot.bakedLeft,
            bakedTop = slot.bakedTop,
            bakedWidth = slot.bakedWidth,
            bakedHeight = slot.bakedHeight,
            rectLeft = rectLeft,
            rectTop = rectTop,
            rectWidth = rectWidth,
            rectHeight = rectHeight,
            stripBakedDrawEpoch = lastBakedDrawEpoch,
        )
        val effectiveApplyFace = if (applyVibrancy > 0.5f && faceRecipe.enabled) 1f else 0f
        val changed = !wasPreviouslyActive ||
            quantizeQuarterPx(slot.rectLeft) != quantizeQuarterPx(rectLeft) ||
            quantizeQuarterPx(slot.rectTop) != quantizeQuarterPx(rectTop) ||
            quantizeQuarterPx(slot.rectWidth) != quantizeQuarterPx(rectWidth) ||
            quantizeQuarterPx(slot.rectHeight) != quantizeQuarterPx(rectHeight) ||
            quantizeQuarterPx(slot.c0) != quantizeQuarterPx(c0) ||
            quantizeQuarterPx(slot.c1) != quantizeQuarterPx(c1) ||
            quantizeQuarterPx(slot.c2) != quantizeQuarterPx(c2) ||
            quantizeQuarterPx(slot.c3) != quantizeQuarterPx(c3) ||
            quantizeQuarterPx(slot.refrH) != quantizeQuarterPx(refrH) ||
            quantizeQuarterPx(slot.refrAmtSigned) != quantizeQuarterPx(refrAmtSigned) ||
            slot.depthEffect != depthEffect ||
            slot.applyVibrancy != effectiveApplyFace ||
            quantizeQuarterPx(slot.outerRefrH) != quantizeQuarterPx(outerRefrH) ||
            quantizeQuarterPx(slot.outerRefrAmt) != quantizeQuarterPx(outerRefrAmt) ||
            quantizeRecipeUnit(slot.outerOpacity) != quantizeRecipeUnit(outerOpacity) ||
            quantizeQuarterPx(slot.outerBandPx) != quantizeQuarterPx(outerBandPx) ||
            quantizeQuarterPx(slot.edgeClearPx) != quantizeQuarterPx(edgeClearPx) ||
            quantizeQuarterPx(slot.edgeFadeEndPx) != quantizeQuarterPx(edgeFadeEndPx) ||
            quantizeRecipeUnit(slot.faceSat) != quantizeRecipeUnit(faceRecipe.saturation) ||
            quantizeRecipeUnit(slot.faceBlack) != quantizeRecipeUnit(faceRecipe.black) ||
            quantizeRecipeUnit(slot.faceWhite) != quantizeRecipeUnit(faceRecipe.white) ||
            quantizeRecipeUnit(slot.faceRollOff) != quantizeRecipeUnit(faceRecipe.lumaRollOff) ||
            quantizeRecipeUnit(slot.faceFillR) != quantizeRecipeUnit(faceRecipe.faceFillRed) ||
            quantizeRecipeUnit(slot.faceFillG) != quantizeRecipeUnit(faceRecipe.faceFillGreen) ||
            quantizeRecipeUnit(slot.faceFillB) != quantizeRecipeUnit(faceRecipe.faceFillBlue) ||
            quantizeRecipeUnit(slot.faceFillA) != quantizeRecipeUnit(faceRecipe.faceFillAlpha)

        slot.owner = owner; slot.active = true
        slot.rectLeft = rectLeft; slot.rectTop = rectTop; slot.rectWidth = rectWidth; slot.rectHeight = rectHeight
        slot.c0 = c0; slot.c1 = c1; slot.c2 = c2; slot.c3 = c3
        slot.refrH = refrH; slot.refrAmtSigned = refrAmtSigned; slot.depthEffect = depthEffect; slot.applyVibrancy = effectiveApplyFace
        slot.outerRefrH = outerRefrH; slot.outerRefrAmt = outerRefrAmt; slot.outerOpacity = outerOpacity
        slot.outerBandPx = outerBandPx.coerceAtLeast(0.5f)
        slot.edgeClearPx = edgeClearPx.coerceAtLeast(0.5f)
        slot.edgeFadeEndPx = edgeFadeEndPx.coerceAtLeast(slot.edgeClearPx + 1f)
        slot.faceSat = faceRecipe.saturation; slot.faceBlack = faceRecipe.black; slot.faceWhite = faceRecipe.white
        slot.faceRollOff = faceRecipe.lumaRollOff
        slot.faceFillR = faceRecipe.faceFillRed; slot.faceFillG = faceRecipe.faceFillGreen
        slot.faceFillB = faceRecipe.faceFillBlue; slot.faceFillA = faceRecipe.faceFillAlpha
        if (!readyToBlit) {
            slot.bakedInStrip = false
            slot.onSlotBaked = onSlotBaked
        } else {
            slot.onSlotBaked = null
        }

        if (changed) onSlotsChanged?.invoke()
        return if (readyToBlit) SharedCapsuleRegistrationStatus.READY_TO_BLIT else SharedCapsuleRegistrationStatus.REGISTERED_PENDING_BAKE
    }

    internal fun markCurrentSlotsBaked(bakedDrawEpoch: Long) {
        lastBakedDrawEpoch = bakedDrawEpoch
        for (i in 0 until MAX_SHARED_BACKDROP_CAPSULES) {
            val slot = slots[i]
            if (slot.active) {
                slot.bakedInStrip = true
                slot.bakedLeft = slot.rectLeft; slot.bakedTop = slot.rectTop
                slot.bakedWidth = slot.rectWidth; slot.bakedHeight = slot.rectHeight
                val cb = slot.onSlotBaked
                if (cb != null) {
                    slot.onSlotBaked = null
                    cb.invoke()
                }
            } else {
                slot.bakedInStrip = false; slot.onSlotBaked = null
            }
        }
    }

    internal fun invalidateBakedSlots() {
        lastBakedDrawEpoch = -1L
        for (i in 0 until MAX_SHARED_BACKDROP_CAPSULES) {
            slots[i].bakedInStrip = false
        }
    }

    internal fun unregisterCapsule(owner: Any) {
        var removed = false
        for (i in 0 until MAX_SHARED_BACKDROP_CAPSULES) {
            val slot = slots[i]
            if (slot.active && slot.owner === owner) {
                slot.active = false; slot.owner = null; slot.bakedInStrip = false; slot.onSlotBaked = null
                removed = true
            }
        }
        if (removed) onSlotsChanged?.invoke()
    }

    internal fun clearSlots() {
        lastBakedDrawEpoch = -1L
        for (i in 0 until MAX_SHARED_BACKDROP_CAPSULES) {
            slots[i].active = false; slots[i].owner = null; slots[i].bakedInStrip = false; slots[i].onSlotBaked = null
        }
    }
}

private fun quantizeQuarterPx(value: Float): Int = (value * 4f).roundToInt()

private fun quantizeRecipeUnit(value: Float): Int = (value * 200f).roundToInt()

val LocalSharedBlurredBackdrop: ProvidableCompositionLocal<SharedBlurredBackdrop?> =
    staticCompositionLocalOf { null }

@Composable
fun rememberSharedBlurredBackdrop(): SharedBlurredBackdrop = remember {
    SharedBlurredBackdrop()
}

/**
 * Pure gate deciding whether a consumer capsule at [relLeft]..[relBottom] (in shared strip local
 * coordinates) can sample directly from a [SharedBlurredBackdrop] strip without falling back to
 * per-capsule full-screen sampling and blur.
 */
internal fun canUseSharedBlurredBackdrop(
    sameSource: Boolean,
    hasRecorded: Boolean,
    isLayerReleased: Boolean,
    requestedBlurPx: Float,
    stripBlurPx: Float,
    chromaticAberration: Boolean,
    relLeft: Float,
    relTop: Float,
    relRight: Float,
    relBottom: Float,
    stripWidth: Float,
    stripHeight: Float,
    extraMarginPx: Float,
): Boolean {
    if (!sameSource || !hasRecorded || isLayerReleased || chromaticAberration) return false
    if (!requestedBlurPx.isFinite() || !stripBlurPx.isFinite() || requestedBlurPx < 0f || stripBlurPx < 0f) {
        return false
    }
    if (abs(requestedBlurPx - stripBlurPx) > 1.5f) return false
    if (
        !relLeft.isFinite() || !relTop.isFinite() ||
        !relRight.isFinite() || !relBottom.isFinite() ||
        !stripWidth.isFinite() || !stripHeight.isFinite() ||
        !extraMarginPx.isFinite()
    ) {
        return false
    }
    val margin = extraMarginPx.coerceAtLeast(0f)
    return relLeft >= -margin &&
        relTop >= -margin &&
        relRight <= stripWidth + margin &&
        relBottom <= stripHeight + margin
}

/**
 * Pure gate deciding whether a capsule consuming [SharedBlurredBackdrop] has uniform enough
 * local-to-strip scale (`|scaleX - scaleY| <= 0.02`) to bake its rounded-rect SDF lens directly
 * into the shared strip's single-pass multi-capsule shader (zero per-capsule offscreen layer).
 */
internal fun canBakeCapsuleIntoSharedStrip(
    relScaleX: Float,
    relScaleY: Float,
): Boolean {
    if (!relScaleX.isFinite() || !relScaleY.isFinite()) return false
    if (relScaleX <= 0.1f || relScaleY <= 0.1f) return false
    return abs(relScaleX - relScaleY) <= 0.02f
}

/**
 * Pure gate deciding whether a consumer capsule should unregister its slot from
 * [SharedBlurredBackdrop]. Only unregisters while the shared strip and Layer 0 are actively
 * recording so temporarily pausing the strip during full-screen overlays preserves registered
 * dock slots and pre-bakes them immediately upon resume.
 */
internal fun shouldUnregisterCapsuleFromSharedStrip(
    registeredInSharedStrip: Boolean,
    isSourceEnabled: Boolean,
    hasStripRecorded: Boolean,
): Boolean = !registeredInSharedStrip && isSourceEnabled && hasStripRecorded

/**
 * Records a single shared `0.5x` blurred + multi-capsule refracted backdrop strip covering this
 * container's bounds plus [extraMargin] on every side (accommodating press swell and
 * omnidirectional elastic drag pull) BEFORE child capsules draw.
 */
fun Modifier.sharedBlurredBackdropHost(
    sharedBackdrop: SharedBlurredBackdrop,
    sourceBackdrop: LiquidBackdrop?,
    blurRadius: Dp,
    enabled: Boolean = true,
    extraMargin: Dp = 18.dp,
    canSampleBackdrop: (() -> Boolean)? = null,
): Modifier =
    if (enabled && sourceBackdrop != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        this.then(
            SharedBlurredBackdropElement(
                sharedBackdrop = sharedBackdrop,
                sourceBackdrop = sourceBackdrop,
                blurRadius = blurRadius,
                extraMargin = extraMargin,
                canSampleBackdrop = canSampleBackdrop,
            ),
        )
    } else {
        this
    }

private class SharedBlurredBackdropElement(
    val sharedBackdrop: SharedBlurredBackdrop,
    val sourceBackdrop: LiquidBackdrop,
    val blurRadius: Dp,
    val extraMargin: Dp,
    val canSampleBackdrop: (() -> Boolean)?,
) : ModifierNodeElement<SharedBlurredBackdropNode>() {
    override fun create(): SharedBlurredBackdropNode = SharedBlurredBackdropNode(
        sharedBackdrop = sharedBackdrop,
        sourceBackdrop = sourceBackdrop,
        blurRadius = blurRadius,
        extraMargin = extraMargin,
        canSampleBackdrop = canSampleBackdrop,
    )

    override fun update(node: SharedBlurredBackdropNode) {
        val sourceChanged = node.sourceBackdrop !== sourceBackdrop
        val changed = node.sharedBackdrop !== sharedBackdrop || sourceChanged || node.blurRadius != blurRadius || node.extraMargin != extraMargin
        if (node.sharedBackdrop !== sharedBackdrop) node.rebindSharedBackdrop(sharedBackdrop)
        if (sourceChanged) node.rebindSourceBackdrop(sourceBackdrop)
        node.blurRadius = blurRadius
        node.extraMargin = extraMargin
        node.canSampleBackdrop = canSampleBackdrop
        if (changed) {
            node.markPendingFullRecord()
            node.invalidateDraw()
        }
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "sharedBlurredBackdropHost"
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is SharedBlurredBackdropElement) return false
        return sharedBackdrop === other.sharedBackdrop &&
            sourceBackdrop === other.sourceBackdrop &&
            blurRadius == other.blurRadius &&
            extraMargin == other.extraMargin &&
            canSampleBackdrop == other.canSampleBackdrop
    }

    override fun hashCode(): Int {
        var result = System.identityHashCode(sharedBackdrop)
        result = 31 * result + System.identityHashCode(sourceBackdrop)
        result = 31 * result + blurRadius.hashCode()
        result = 31 * result + extraMargin.hashCode()
        result = 31 * result + (canSampleBackdrop?.hashCode() ?: 0)
        return result
    }
}

private class SharedBlurredBackdropNode(
    var sharedBackdrop: SharedBlurredBackdrop,
    var sourceBackdrop: LiquidBackdrop,
    var blurRadius: Dp,
    var extraMargin: Dp,
    var canSampleBackdrop: (() -> Boolean)?,
) : Modifier.Node(), DrawModifierNode, GlobalPositionAwareModifierNode,
    CompositionLocalConsumerModifierNode, Layer0BackdropConsumer {

    private var halfBlurSourceLayer: GraphicsLayer? = null
    private var blurSourceLayer: GraphicsLayer? = null
    private var bakedBlurredLayer: GraphicsLayer? = null
    private var attachedView: View? = null
    private var stripCoords: LayoutCoordinates? = null
    private var lastPosInWindow: Offset = Offset.Unspecified
    private var lastCoordSize: IntSize = IntSize.Zero
    private var lastLayerSize: IntSize = IntSize.Zero
    private var lastHalfLayerSize: IntSize = IntSize.Zero
    private var lastBlurScale: Float = 1f
    private var lastScaledBlur: Float = 0f
    private var lastRecordedWidth: Float = Float.NaN
    private var lastRecordedHeight: Float = Float.NaN
    private var lastRecordedBlurPx: Float = Float.NaN
    private var lastRecordedMarginPx: Float = Float.NaN
    private var lastBakedLayer0DrawEpoch: Long = -1L
    private var pendingFullRecord: Boolean = true
    private var pendingSlotRebake: Boolean = false
    private var didBakeOnCurrentPreDraw: Boolean = false
    private var isDrawingChildren: Boolean = false
    private var slotsChangedDuringDraw: Boolean = false
    private var cachedFullResBlurKey: Int = -1
    private var cachedFullResMidBlur: AndroidRenderEffect? = null
    private var cachedFullResFullBlur: AndroidRenderEffect? = null
    private var cachedHalfResBlurKey: Int = -1
    private var cachedHalfResMidBlur: AndroidRenderEffect? = null
    private var cachedHalfResFullBlur: AndroidRenderEffect? = null
    private var multiLensShader: RuntimeShader? = null
    private var pyramidMask1: RuntimeShader? = null
    private var pyramidMask2: RuntimeShader? = null
    private var cachedHalfOverlayEffect: RenderEffect? = null
    private var cachedPreRefractEffect: RenderEffect? = null
    private var cachedHalfLayerActive: Boolean = false
    private var cachedEffectValid: Boolean = false
    private val frozenBitmapCache = FrozenBackdropBitmapCache()
    private var slotGeneration: Long = 0L
    private val slotEffectKeyBuf: IntArray = IntArray(5 + MAX_SHARED_BACKDROP_CAPSULES * 26)
    private val cachedSlotEffectKey: IntArray = IntArray(5 + MAX_SHARED_BACKDROP_CAPSULES * 26)

    private fun clearFrozenSnapshot() {
        frozenBitmapCache.invalidate { if (sharedBackdrop.frozenBakedBitmap != null) sharedBackdrop.frozenBakedBitmap = null }
    }

    private fun maybeCaptureFrozenSnapshot(baked: GraphicsLayer, rawSource: FreezableLayerBackdrop) {
        if (!rawSource.isRecordingFrozen) { clearFrozenSnapshot(); return }
        val epoch = rawSource.layer0DrawEpoch; val slotGen = slotGeneration; val size = lastLayerSize
        frozenBitmapCache.requestCaptureIfNeeded(
            scope = coroutineScope, isAttached = isAttached, isLayer0Frozen = rawSource.isRecordingFrozen,
            hasRecorded = sharedBackdrop.hasRecorded, pendingFullRecord = pendingFullRecord, pendingSlotRebake = pendingSlotRebake,
            bakedLayer = baked, epoch = epoch, slotGen = slotGen, size = size,
            density = requireDensity(), layoutDirection = requireLayoutDirection(),
            isStillValid = { isAttached && sourceBackdrop.raw.isRecordingFrozen && sourceBackdrop.raw.layer0DrawEpoch == epoch && slotGeneration == slotGen && lastLayerSize == size && !pendingFullRecord && !pendingSlotRebake },
            onCaptured = { bitmap -> sharedBackdrop.frozenBakedBitmap = bitmap },
        )
    }

    private val slotsChangedCallback: () -> Unit = {
        slotGeneration += 1L
        clearFrozenSnapshot()
        if (isDrawingChildren) slotsChangedDuringDraw = true else syncMultiCapsuleEffectAndRebake()
    }

    private val preDrawListener = ViewTreeObserver.OnPreDrawListener {
        didBakeOnCurrentPreDraw = false
        if (
            isAttached && !pendingFullRecord && sharedBackdrop.hasRecorded &&
            lastLayerSize.width > 0 && lastLayerSize.height > 0 &&
            (canSampleBackdrop?.invoke() != false) &&
            !LiquidBackdropRecordingGuard.isRecording(sourceBackdrop.recordingToken)
        ) {
            val baked = bakedBlurredLayer; val blurSrc = blurSourceLayer; val halfBlurSrc = halfBlurSourceLayer; val rawSource = sourceBackdrop.raw
            if (
                baked != null && !baked.isReleased && blurSrc != null && !blurSrc.isReleased && halfBlurSrc != null && !halfBlurSrc.isReleased &&
                canSampleFreezableBackdrop(rawSource.isSourceEnabled, rawSource.hasRecorded, rawSource.graphicsLayer.isReleased)
            ) {
                if (shouldRefreshSharedBackdropOnPreDraw(rawSource.layer0DrawEpoch, lastBakedLayer0DrawEpoch, System.nanoTime(), rawSource.layer0ActiveUntilNs, pendingSlotRebake, rawSource.isRecordingFrozen)) {
                    clearFrozenSnapshot()
                    if (pendingSlotRebake) applyComposedStripEffects(halfBlurSrc, blurSrc, lastScaledBlur, lastBlurScale, lastLayerSize.width, lastLayerSize.height, lastHalfLayerSize.width, lastHalfLayerSize.height)
                    baked.record(density = requireDensity(), layoutDirection = requireLayoutDirection(), size = lastLayerSize) { drawLayer(blurSrc) }
                    lastBakedLayer0DrawEpoch = rawSource.layer0DrawEpoch; pendingSlotRebake = false; didBakeOnCurrentPreDraw = true
                    sharedBackdrop.markCurrentSlotsBaked(lastBakedLayer0DrawEpoch)
                    if (DiagnosticsGate.isEnabled(DiagnosticsGate.BIT_GLASS_BACKDROP)) LiquidGlassDiagnosticsBridge.recordSharedBake(LiquidGlassDiagnosticsBridge.backdropIdFor(rawSource.recordingToken), lastBakedLayer0DrawEpoch, sharedBackdrop.blurRadiusPx, sharedBackdrop.samplingScale)
                } else {
                    maybeCaptureFrozenSnapshot(baked, rawSource)
                }
            }
        }
        true
    }

    internal fun rebindSharedBackdrop(next: SharedBlurredBackdrop) {
        clearFrozenSnapshot()
        if (sharedBackdrop.onSlotsChanged === slotsChangedCallback) sharedBackdrop.onSlotsChanged = null
        sharedBackdrop = next
        if (isAttached) {
            sharedBackdrop.blurredLayer = bakedBlurredLayer; sharedBackdrop.sourceBackdrop = sourceBackdrop
            sharedBackdrop.onSlotsChanged = slotsChangedCallback; cachedEffectValid = false
        }
    }

    internal fun rebindSourceBackdrop(next: LiquidBackdrop) {
        clearFrozenSnapshot()
        if (isAttached) sourceBackdrop.raw.consumerRegistry.unregister(this)
        sourceBackdrop = next
        if (isAttached) { sharedBackdrop.sourceBackdrop = next; next.raw.consumerRegistry.register(this) }
    }

    override fun onLayer0Draw(layer0DrawEpoch: Long) = Unit

    override fun onLayer0Invalidated() {
        clearFrozenSnapshot()
        if (shouldInvalidateSharedBackdropOnLayer0Invalidation(isAttached, sharedBackdrop.hasRecorded, lastBakedLayer0DrawEpoch, sourceBackdrop.raw.layer0DrawEpoch)) invalidateDraw()
    }

    internal fun markPendingFullRecord() { pendingFullRecord = true; clearFrozenSnapshot() }

    override fun onAttach() {
        val graphicsContext = requireGraphicsContext()
        val halfBlurSrc = graphicsContext.createGraphicsLayer().apply { compositingStrategy = LayerCompositingStrategy.Auto }
        val blurSrc = graphicsContext.createGraphicsLayer().apply { compositingStrategy = LayerCompositingStrategy.Auto }
        val baked = graphicsContext.createGraphicsLayer().apply { compositingStrategy = LayerCompositingStrategy.Offscreen }
        halfBlurSourceLayer = halfBlurSrc
        blurSourceLayer = blurSrc
        bakedBlurredLayer = baked
        sharedBackdrop.blurredLayer = baked
        sharedBackdrop.sourceBackdrop = sourceBackdrop
        sharedBackdrop.onSlotsChanged = slotsChangedCallback
        sourceBackdrop.raw.consumerRegistry.register(this)
        pendingFullRecord = true
        pendingSlotRebake = false
        didBakeOnCurrentPreDraw = false
        isDrawingChildren = false
        slotsChangedDuringDraw = false
        cachedEffectValid = false
        val view = runCatching { currentValueOf(LocalView) }.getOrNull()
        attachedView = view
        val vto = view?.viewTreeObserver
        if (vto != null && vto.isAlive) vto.addOnPreDrawListener(preDrawListener)
    }

    override fun onDetach() {
        frozenBitmapCache.release { if (sharedBackdrop.frozenBakedBitmap != null) sharedBackdrop.frozenBakedBitmap = null }
        sourceBackdrop.raw.consumerRegistry.unregister(this)
        val vto = attachedView?.viewTreeObserver
        if (vto != null && vto.isAlive) vto.removeOnPreDrawListener(preDrawListener)
        attachedView = null
        if (sharedBackdrop.onSlotsChanged === slotsChangedCallback) sharedBackdrop.onSlotsChanged = null
        sharedBackdrop.hasRecorded = false
        sharedBackdrop.stripCoordinates = null
        sharedBackdrop.clearSlots()
        if (sharedBackdrop.blurredLayer === bakedBlurredLayer) sharedBackdrop.blurredLayer = null
        val graphicsContext = requireGraphicsContext()
        bakedBlurredLayer?.let { graphicsContext.releaseGraphicsLayer(it) }
        blurSourceLayer?.let { graphicsContext.releaseGraphicsLayer(it) }
        halfBlurSourceLayer?.let { graphicsContext.releaseGraphicsLayer(it) }
        bakedBlurredLayer = null
        blurSourceLayer = null
        halfBlurSourceLayer = null
        stripCoords = null
        lastPosInWindow = Offset.Unspecified
        lastCoordSize = IntSize.Zero
        lastLayerSize = IntSize.Zero
        lastHalfLayerSize = IntSize.Zero
        lastBlurScale = 1f
        lastScaledBlur = 0f
        lastRecordedWidth = Float.NaN
        lastRecordedHeight = Float.NaN
        lastRecordedBlurPx = Float.NaN
        lastRecordedMarginPx = Float.NaN
        lastBakedLayer0DrawEpoch = -1L
        pendingFullRecord = true
        pendingSlotRebake = false
        didBakeOnCurrentPreDraw = false
        isDrawingChildren = false
        slotsChangedDuringDraw = false
        cachedFullResBlurKey = -1
        cachedFullResMidBlur = null
        cachedFullResFullBlur = null
        cachedHalfResBlurKey = -1
        cachedHalfResMidBlur = null
        cachedHalfResFullBlur = null
        multiLensShader = null
        pyramidMask1 = null
        pyramidMask2 = null
        cachedHalfOverlayEffect = null
        cachedPreRefractEffect = null
        cachedHalfLayerActive = false
        cachedEffectValid = false
    }

    override fun onGloballyPositioned(coordinates: LayoutCoordinates) {
        if (!coordinates.isAttached) {
            stripCoords = null
            sharedBackdrop.stripCoordinates = null
            return
        }
        stripCoords = coordinates
        sharedBackdrop.stripCoordinates = coordinates
        val pos = coordinates.positionInWindow()
        val sz = coordinates.size
        if (pos != lastPosInWindow || sz != lastCoordSize) {
            lastPosInWindow = pos; lastCoordSize = sz; pendingFullRecord = true; clearFrozenSnapshot(); invalidateDraw()
        }
    }

    override fun ContentDrawScope.draw() {
        val halfBlurSrc = halfBlurSourceLayer
        val blurSrc = blurSourceLayer
        val baked = bakedBlurredLayer
        val targetCoords = stripCoords
        val rawSource = sourceBackdrop.raw
        val sourceCoords = rawSource.layerCoordinates
        val width = size.width
        val height = size.height
        val blurPx = blurRadius.toPx().let { if (it.isFinite()) it.coerceAtLeast(0f) else 0f }
        // Keep L0 (sharp clear rim) and multi-capsule lens at native 1.0x while running L1/L2
        // Gaussian blur pyramid levels on a Nyquist-lossless 0.5x halfBlurSourceLayer (4x fewer px).
        val samplingScale = 1f
        val blurScale = resolvePyramidBlurLayerScale(fullBlurPx = blurPx, chromaticAberration = false)
        val canRecord = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            halfBlurSrc != null &&
            !halfBlurSrc.isReleased &&
            blurSrc != null &&
            !blurSrc.isReleased &&
            baked != null &&
            !baked.isReleased &&
            targetCoords != null &&
            targetCoords.isAttached &&
            sourceCoords != null &&
            sourceCoords.isAttached &&
            canSampleFreezableBackdrop(rawSource.isSourceEnabled, rawSource.hasRecorded, rawSource.graphicsLayer.isReleased) &&
            !LiquidBackdropRecordingGuard.isRecording(sourceBackdrop.recordingToken) &&
            width.isFinite() && height.isFinite() && width >= 4f && height >= 4f &&
            (canSampleBackdrop?.invoke() != false)

        if (canRecord) {
            val marginPx = extraMargin.toPx().coerceAtLeast(0f)
            val scaledW = ceil(width * samplingScale).toInt().coerceAtLeast(1)
            val scaledH = ceil(height * samplingScale).toInt().coerceAtLeast(1)
            val scaledBlur = blurPx * samplingScale
            // Include both elastic drag/press margin and Gaussian kernel bleed inside the shared strip.
            val scaledPad = ceil((marginPx + blurPx) * samplingScale).toInt().coerceAtLeast(1)
            val layerW = scaledW + scaledPad * 2
            val layerH = scaledH + scaledPad * 2
            val layerSize = IntSize(layerW, layerH)
            val halfW = ceil(layerW * blurScale).toInt().coerceAtLeast(1)
            val halfH = ceil(layerH * blurScale).toInt().coerceAtLeast(1)
            val halfLayerSize = IntSize(halfW, halfH)

            val alreadyBakedThisFrame = shouldSkipSharedBackdropHostRedraw(
                didBakeOnCurrentPreDraw = didBakeOnCurrentPreDraw,
                hasRecorded = sharedBackdrop.hasRecorded,
                pendingFullRecord = pendingFullRecord,
                pendingSlotRebake = pendingSlotRebake,
                isLayer0Frozen = rawSource.isRecordingFrozen,
                layer0DrawEpoch = rawSource.layer0DrawEpoch,
                lastBakedDrawEpoch = lastBakedLayer0DrawEpoch,
                geometryMatches = lastLayerSize == layerSize &&
                    lastHalfLayerSize == halfLayerSize &&
                    lastBlurScale == blurScale &&
                    lastRecordedWidth == width &&
                    lastRecordedHeight == height &&
                    lastRecordedBlurPx == blurPx &&
                    lastRecordedMarginPx == marginPx,
            )

            if (!alreadyBakedThisFrame) {
                lastScaledBlur = scaledBlur
                lastBlurScale = blurScale
                lastLayerSize = layerSize
                lastHalfLayerSize = halfLayerSize
                applyComposedStripEffects(
                    halfBlurSrc = halfBlurSrc,
                    blurSrc = blurSrc,
                    scaledBlur = scaledBlur,
                    blurScale = blurScale,
                    layerW = layerW,
                    layerH = layerH,
                    halfW = halfW,
                    halfH = halfH,
                )
                if (baked.renderEffect != null) {
                    baked.renderEffect = null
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
                val invSx = samplingScale / liveScaleX
                val invSy = samplingScale / liveScaleY

                if (blurScale < 0.99f) {
                    val halfPad = scaledPad * blurScale
                    halfBlurSrc.record(size = halfLayerSize) {
                        withTransform({
                            translate(left = halfPad, top = halfPad)
                            scale(scaleX = invSx * blurScale, scaleY = invSy * blurScale, pivot = Offset.Zero)
                            translate(left = -topLeft.x, top = -topLeft.y)
                        }) {
                            drawLayer(rawSource.graphicsLayer)
                        }
                    }
                }

                blurSrc.record(size = layerSize) {
                    withTransform({
                        translate(left = scaledPad.toFloat(), top = scaledPad.toFloat())
                        scale(scaleX = invSx, scaleY = invSy, pivot = Offset.Zero)
                        translate(left = -topLeft.x, top = -topLeft.y)
                    }) {
                        drawLayer(rawSource.graphicsLayer)
                    }
                    if (blurScale < 0.99f) {
                        val invBlurScale = 1f / blurScale
                        withTransform({ scale(invBlurScale, invBlurScale, Offset.Zero) }) { drawLayer(halfBlurSrc) }
                    }
                }
                baked.record(size = layerSize) {
                    drawLayer(blurSrc)
                }

                lastRecordedWidth = width; lastRecordedHeight = height
                lastRecordedBlurPx = blurPx; lastRecordedMarginPx = marginPx
                lastBakedLayer0DrawEpoch = rawSource.layer0DrawEpoch
                pendingFullRecord = false; pendingSlotRebake = false
                sharedBackdrop.markCurrentSlotsBaked(lastBakedLayer0DrawEpoch)
            }
            if ((didBakeOnCurrentPreDraw || !alreadyBakedThisFrame) && DiagnosticsGate.isEnabled(DiagnosticsGate.BIT_GLASS_BACKDROP)) LiquidGlassDiagnosticsBridge.recordSharedBake(LiquidGlassDiagnosticsBridge.backdropIdFor(rawSource.recordingToken), lastBakedLayer0DrawEpoch, blurPx, samplingScale)
            didBakeOnCurrentPreDraw = false
            sharedBackdrop.sourceBackdrop = sourceBackdrop; sharedBackdrop.blurredLayer = baked
            sharedBackdrop.stripSize = size; sharedBackdrop.samplingScale = samplingScale
            sharedBackdrop.blurRadiusPx = blurPx; sharedBackdrop.extraMarginPx = marginPx
            sharedBackdrop.scaledPadPx = scaledPad; sharedBackdrop.hasRecorded = true
            if (!alreadyBakedThisFrame) clearFrozenSnapshot()
            maybeCaptureFrozenSnapshot(baked, rawSource)
        } else {
            lastLayerSize = IntSize.Zero; lastHalfLayerSize = IntSize.Zero
            pendingFullRecord = false; didBakeOnCurrentPreDraw = false
            sharedBackdrop.hasRecorded = false; sharedBackdrop.invalidateBakedSlots(); clearFrozenSnapshot()
        }

        isDrawingChildren = true
        slotsChangedDuringDraw = false
        try {
            drawContent()
        } finally {
            isDrawingChildren = false
        }
        if (slotsChangedDuringDraw) {
            slotsChangedDuringDraw = false
            syncMultiCapsuleEffectAndRebake()
        }
    }

    /**
     * Commits updated capsule slots into [halfBlurSourceLayer] and [blurSourceLayer] and re-records
     * [bakedBlurredLayer]'s 1-op DisplayList before RenderThread sync, batching sibling slot updates
     * that occur during the same `drawContent()` pass into a single rebuild and bake.
     */
    private fun syncMultiCapsuleEffectAndRebake() {
        if (
            !isAttached ||
            !sharedBackdrop.hasRecorded ||
            lastLayerSize.width <= 0 ||
            lastLayerSize.height <= 0
        ) {
            return
        }
        val halfBlurSrc = halfBlurSourceLayer ?: return
        val blurSrc = blurSourceLayer ?: return
        val baked = bakedBlurredLayer ?: return
        if (halfBlurSrc.isReleased || blurSrc.isReleased || baked.isReleased) return

        applyComposedStripEffects(
            halfBlurSrc = halfBlurSrc,
            blurSrc = blurSrc,
            scaledBlur = lastScaledBlur,
            blurScale = lastBlurScale,
            layerW = lastLayerSize.width,
            layerH = lastLayerSize.height,
            halfW = lastHalfLayerSize.width.coerceAtLeast(1),
            halfH = lastHalfLayerSize.height.coerceAtLeast(1),
        )
        baked.record(
            density = requireDensity(),
            layoutDirection = requireLayoutDirection(),
            size = lastLayerSize,
        ) {
            drawLayer(blurSrc)
        }
        // Schedule one clean pre-draw / host-draw commit outside child RenderNode recording so
        // Android 17 HWUI always flushes the updated Offscreen VkImage even past the 650ms idle grace.
        if (!pendingSlotRebake) {
            pendingSlotRebake = true
            invalidateDraw()
        }
    }

    private fun applyComposedStripEffects(
        halfBlurSrc: GraphicsLayer,
        blurSrc: GraphicsLayer,
        scaledBlur: Float,
        blurScale: Float,
        layerW: Int,
        layerH: Int,
        halfW: Int,
        halfH: Int,
    ) {
        updateCachedStripEffects(
            scaledBlur = scaledBlur,
            blurScale = blurScale,
            layerW = layerW,
            layerH = layerH,
            halfW = halfW,
            halfH = halfH,
        )
        val targetHalfAlpha = if (cachedHalfLayerActive) 1f else 0f
        if (halfBlurSrc.alpha != targetHalfAlpha) {
            halfBlurSrc.alpha = targetHalfAlpha
        }
        val targetHalfEffect = if (cachedHalfLayerActive) cachedHalfOverlayEffect else null
        if (halfBlurSrc.renderEffect !== targetHalfEffect) {
            halfBlurSrc.renderEffect = targetHalfEffect
        }
        if (blurSrc.renderEffect !== cachedPreRefractEffect) {
            blurSrc.renderEffect = cachedPreRefractEffect
        }
    }

    private fun obtainCachedFullResBlurs(
        scaledBlur: Float,
        blurKey: Int,
    ): Pair<AndroidRenderEffect, AndroidRenderEffect> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            error("obtainCachedFullResBlurs requires API 33+")
        }
        val existingMid = cachedFullResMidBlur
        val existingFull = cachedFullResFullBlur
        if (blurKey == cachedFullResBlurKey && existingMid != null && existingFull != null) {
            return existingMid to existingFull
        }
        val clampedFull = scaledBlur.coerceAtLeast(0.5f)
        val midBlur = resolvePyramidMidBlurPx(clampedFull)
        val mid = AndroidRenderEffect.createBlurEffect(midBlur, midBlur, Shader.TileMode.CLAMP)
        val full = AndroidRenderEffect.createBlurEffect(clampedFull, clampedFull, Shader.TileMode.CLAMP)
        cachedFullResBlurKey = blurKey
        cachedFullResMidBlur = mid
        cachedFullResFullBlur = full
        return mid to full
    }

    private fun obtainCachedHalfResBlurs(
        halfBlurPx: Float,
        halfBlurKey: Int,
    ): Pair<AndroidRenderEffect, AndroidRenderEffect> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            error("obtainCachedHalfResBlurs requires API 33+")
        }
        val existingMid = cachedHalfResMidBlur
        val existingFull = cachedHalfResFullBlur
        if (halfBlurKey == cachedHalfResBlurKey && existingMid != null && existingFull != null) {
            return existingMid to existingFull
        }
        val clampedFull = halfBlurPx.coerceAtLeast(0.5f)
        val midBlur = resolvePyramidMidBlurPx(clampedFull)
        val mid = AndroidRenderEffect.createBlurEffect(midBlur, midBlur, Shader.TileMode.CLAMP)
        val full = AndroidRenderEffect.createBlurEffect(clampedFull, clampedFull, Shader.TileMode.CLAMP)
        cachedHalfResBlurKey = halfBlurKey
        cachedHalfResMidBlur = mid
        cachedHalfResFullBlur = full
        return mid to full
    }

    private fun updateCachedStripEffects(
        scaledBlur: Float,
        blurScale: Float,
        layerW: Int,
        layerH: Int,
        halfW: Int,
        halfH: Int,
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            cachedHalfLayerActive = false
            cachedHalfOverlayEffect = null
            cachedPreRefractEffect = null
            return
        }
        val blurKey = quantizeQuarterPx(scaledBlur)
        val blurScaleKey = (blurScale * 100f).roundToInt()
        val slots = sharedBackdrop.slots
        var activeCount = 0
        var k = 0
        slotEffectKeyBuf[k++] = blurKey
        slotEffectKeyBuf[k++] = blurScaleKey
        slotEffectKeyBuf[k++] = layerW
        slotEffectKeyBuf[k++] = layerH
        val countSlotIdx = k++
        for (i in 0 until MAX_SHARED_BACKDROP_CAPSULES) {
            val s = slots[i]
            if (s.active) {
                activeCount++
                slotEffectKeyBuf[k++] = quantizeQuarterPx(s.rectLeft)
                slotEffectKeyBuf[k++] = quantizeQuarterPx(s.rectTop)
                slotEffectKeyBuf[k++] = quantizeQuarterPx(s.rectWidth)
                slotEffectKeyBuf[k++] = quantizeQuarterPx(s.rectHeight)
                slotEffectKeyBuf[k++] = quantizeQuarterPx(s.c0)
                slotEffectKeyBuf[k++] = quantizeQuarterPx(s.c1)
                slotEffectKeyBuf[k++] = quantizeQuarterPx(s.c2)
                slotEffectKeyBuf[k++] = quantizeQuarterPx(s.c3)
                slotEffectKeyBuf[k++] = quantizeQuarterPx(s.refrH)
                slotEffectKeyBuf[k++] = quantizeQuarterPx(s.refrAmtSigned)
                slotEffectKeyBuf[k++] = if (s.depthEffect > 0.5f) 1 else 0
                slotEffectKeyBuf[k++] = if (s.applyVibrancy > 0.5f) 1 else 0
                slotEffectKeyBuf[k++] = quantizeQuarterPx(s.outerRefrH)
                slotEffectKeyBuf[k++] = quantizeQuarterPx(s.outerRefrAmt)
                slotEffectKeyBuf[k++] = quantizeRecipeUnit(s.outerOpacity)
                slotEffectKeyBuf[k++] = quantizeQuarterPx(s.outerBandPx)
                slotEffectKeyBuf[k++] = quantizeQuarterPx(s.edgeClearPx)
                slotEffectKeyBuf[k++] = quantizeQuarterPx(s.edgeFadeEndPx)
                slotEffectKeyBuf[k++] = quantizeRecipeUnit(s.faceSat)
                slotEffectKeyBuf[k++] = quantizeRecipeUnit(s.faceBlack)
                slotEffectKeyBuf[k++] = quantizeRecipeUnit(s.faceWhite)
                slotEffectKeyBuf[k++] = quantizeRecipeUnit(s.faceRollOff)
                slotEffectKeyBuf[k++] = quantizeRecipeUnit(s.faceFillR)
                slotEffectKeyBuf[k++] = quantizeRecipeUnit(s.faceFillG)
                slotEffectKeyBuf[k++] = quantizeRecipeUnit(s.faceFillB)
                slotEffectKeyBuf[k++] = quantizeRecipeUnit(s.faceFillA)
            }
        }
        slotEffectKeyBuf[countSlotIdx] = activeCount
        while (k < slotEffectKeyBuf.size) {
            slotEffectKeyBuf[k++] = 0
        }

        if (cachedEffectValid && slotEffectKeyBuf.contentEquals(cachedSlotEffectKey)) {
            return
        }

        val hasBlur = scaledBlur > LIQUID_GLASS_MIN_BLUR_PX
        val useHalfResBlur = hasBlur && blurScale < 0.99f && activeCount > 0

        if (activeCount == 0) {
            cachedHalfLayerActive = false
            cachedHalfOverlayEffect = null
            cachedPreRefractEffect = if (hasBlur) {
                obtainCachedFullResBlurs(scaledBlur, blurKey).second.asComposeRenderEffect()
            } else {
                null
            }
            slotEffectKeyBuf.copyInto(cachedSlotEffectKey)
            cachedEffectValid = true
            return
        }

        val lensEffect = run {
            val shader = multiLensShader ?: runCatching {
                RuntimeShader(LIQUID_GLASS_MULTI_CAPSULE_REFRACTION_AGSL)
            }.getOrNull()?.also { multiLensShader = it }
            if (shader != null) {
                shader.setFloatUniform("uCount", activeCount.toFloat())
                var packedIdx = 0
                for (i in 0 until MAX_SHARED_BACKDROP_CAPSULES) {
                    val s = slots[i]
                    if (s.active) {
                        setPackedSlotUniforms(shader, packedIdx, s)
                        packedIdx++
                    }
                }
                while (packedIdx < MAX_SHARED_BACKDROP_CAPSULES) {
                    clearPackedSlotUniforms(shader, packedIdx)
                    packedIdx++
                }
                AndroidRenderEffect.createRuntimeShaderEffect(shader, "content")
            } else {
                sharedBackdrop.multiCapsuleShaderAvailable = false
                null
            }
        }

        var nextHalfActive = false
        var nextHalfOverlay: RenderEffect? = null
        var nextPreRefractAndroid: AndroidRenderEffect? = null

        if (useHalfResBlur) {
            val halfBlurPx = scaledBlur * blurScale
            val halfBlurKey = quantizeQuarterPx(halfBlurPx)
            val (halfMidBlur, halfFullBlur) = obtainCachedHalfResBlurs(halfBlurPx, halfBlurKey)
            val halfOverlayAndroid = runCatching {
                val m1 = pyramidMask1 ?: RuntimeShader(LIQUID_GLASS_MULTI_PYRAMID_MASK_AGSL).also { pyramidMask1 = it }
                val m2 = pyramidMask2 ?: RuntimeShader(LIQUID_GLASS_MULTI_PYRAMID_MASK_AGSL).also { pyramidMask2 = it }
                configureMultiCapsulePyramidMaskShader(
                    shader = m1,
                    activeCount = activeCount,
                    layerW = halfW,
                    layerH = halfH,
                    slots = slots,
                    level = 1f,
                    coordScale = blurScale,
                )
                configureMultiCapsulePyramidMaskShader(
                    shader = m2,
                    activeCount = activeCount,
                    layerW = halfW,
                    layerH = halfH,
                    slots = slots,
                    level = 2f,
                    coordScale = blurScale,
                )
                buildLiquidPyramidBlurOverlayEffect(
                    mask1 = m1,
                    mask2 = m2,
                    fullBlurPx = halfBlurPx,
                    cachedMidBlur = halfMidBlur,
                    cachedFullBlur = halfFullBlur,
                )
            }.getOrNull()
            if (halfOverlayAndroid != null) {
                nextHalfActive = true
                nextHalfOverlay = halfOverlayAndroid.asComposeRenderEffect()
                nextPreRefractAndroid = lensEffect
            }
        }

        if (!nextHalfActive) {
            val blurEffect = if (hasBlur) {
                val (midBlur, fullBlur) = obtainCachedFullResBlurs(scaledBlur, blurKey)
                runCatching {
                    val m1 = pyramidMask1 ?: RuntimeShader(LIQUID_GLASS_MULTI_PYRAMID_MASK_AGSL).also { pyramidMask1 = it }
                    val m2 = pyramidMask2 ?: RuntimeShader(LIQUID_GLASS_MULTI_PYRAMID_MASK_AGSL).also { pyramidMask2 = it }
                    configureMultiCapsulePyramidMaskShader(
                        shader = m1,
                        activeCount = activeCount,
                        layerW = layerW,
                        layerH = layerH,
                        slots = slots,
                        level = 1f,
                        coordScale = 1f,
                    )
                    configureMultiCapsulePyramidMaskShader(
                        shader = m2,
                        activeCount = activeCount,
                        layerW = layerW,
                        layerH = layerH,
                        slots = slots,
                        level = 2f,
                        coordScale = 1f,
                    )
                    buildLiquidPyramidBlurEffect(
                        mask1 = m1,
                        mask2 = m2,
                        fullBlurPx = scaledBlur,
                        cachedMidBlur = midBlur,
                        cachedFullBlur = fullBlur,
                    )
                }.getOrNull() ?: fullBlur
            } else {
                null
            }
            nextPreRefractAndroid = when {
                lensEffect != null && blurEffect != null ->
                    AndroidRenderEffect.createChainEffect(lensEffect, blurEffect)
                lensEffect != null -> lensEffect
                else -> blurEffect
            }
        }

        slotEffectKeyBuf.copyInto(cachedSlotEffectKey)
        cachedHalfLayerActive = nextHalfActive
        cachedHalfOverlayEffect = nextHalfOverlay
        cachedPreRefractEffect = nextPreRefractAndroid?.asComposeRenderEffect()
        cachedEffectValid = true
    }

    private fun configureMultiCapsulePyramidMaskShader(
        shader: RuntimeShader,
        activeCount: Int,
        layerW: Int,
        layerH: Int,
        slots: Array<SharedBackdropCapsuleSlot>,
        level: Float,
        coordScale: Float = 1f,
    ) {
        shader.setFloatUniform("uCount", activeCount.toFloat())
        shader.setFloatUniform("uLayerBounds", layerW - 1f, layerH - 1f)
        shader.setFloatUniform("uLevel", level)
        var packedIdx = 0
        for (i in 0 until MAX_SHARED_BACKDROP_CAPSULES) {
            val slot = slots[i]
            if (slot.active) {
                setPackedPyramidMaskUniforms(shader, packedIdx, slot, coordScale)
                packedIdx++
            }
        }
        while (packedIdx < MAX_SHARED_BACKDROP_CAPSULES) {
            clearPackedPyramidMaskUniforms(shader, packedIdx)
            packedIdx++
        }
    }

    private fun setPackedPyramidMaskUniforms(
        shader: RuntimeShader,
        index: Int,
        slot: SharedBackdropCapsuleSlot,
        coordScale: Float,
    ) {
        val left = slot.rectLeft * coordScale; val top = slot.rectTop * coordScale
        val w = slot.rectWidth * coordScale; val h = slot.rectHeight * coordScale
        val c0 = slot.c0 * coordScale; val c1 = slot.c1 * coordScale
        val c2 = slot.c2 * coordScale; val c3 = slot.c3 * coordScale
        val edgeClear = slot.edgeClearPx * coordScale; val edgeFadeEnd = slot.edgeFadeEndPx * coordScale
        when (index) {
            0 -> { shader.setFloatUniform("uRect0", left, top, w, h); shader.setFloatUniform("uRadii0", c0, c1, c2, c3); shader.setFloatUniform("uEdge0", edgeClear, edgeFadeEnd) }
            1 -> { shader.setFloatUniform("uRect1", left, top, w, h); shader.setFloatUniform("uRadii1", c0, c1, c2, c3); shader.setFloatUniform("uEdge1", edgeClear, edgeFadeEnd) }
            2 -> { shader.setFloatUniform("uRect2", left, top, w, h); shader.setFloatUniform("uRadii2", c0, c1, c2, c3); shader.setFloatUniform("uEdge2", edgeClear, edgeFadeEnd) }
            3 -> { shader.setFloatUniform("uRect3", left, top, w, h); shader.setFloatUniform("uRadii3", c0, c1, c2, c3); shader.setFloatUniform("uEdge3", edgeClear, edgeFadeEnd) }
        }
    }

    private fun clearPackedPyramidMaskUniforms(shader: RuntimeShader, index: Int) {
        when (index) {
            0 -> { shader.setFloatUniform("uRect0", 0f, 0f, 0f, 0f); shader.setFloatUniform("uRadii0", 0f, 0f, 0f, 0f); shader.setFloatUniform("uEdge0", 0f, 1f) }
            1 -> { shader.setFloatUniform("uRect1", 0f, 0f, 0f, 0f); shader.setFloatUniform("uRadii1", 0f, 0f, 0f, 0f); shader.setFloatUniform("uEdge1", 0f, 1f) }
            2 -> { shader.setFloatUniform("uRect2", 0f, 0f, 0f, 0f); shader.setFloatUniform("uRadii2", 0f, 0f, 0f, 0f); shader.setFloatUniform("uEdge2", 0f, 1f) }
            3 -> { shader.setFloatUniform("uRect3", 0f, 0f, 0f, 0f); shader.setFloatUniform("uRadii3", 0f, 0f, 0f, 0f); shader.setFloatUniform("uEdge3", 0f, 1f) }
        }
    }

    private fun setPackedSlotUniforms(shader: RuntimeShader, index: Int, slot: SharedBackdropCapsuleSlot) {
        when (index) {
            0 -> {
                shader.setFloatUniform("uRect0", slot.rectLeft, slot.rectTop, slot.rectWidth, slot.rectHeight)
                shader.setFloatUniform("uRadii0", slot.c0, slot.c1, slot.c2, slot.c3)
                shader.setFloatUniform("uParams0", slot.refrH, slot.refrAmtSigned, slot.depthEffect, slot.applyVibrancy)
                shader.setFloatUniform("uOuter0", slot.outerRefrH, slot.outerRefrAmt, slot.outerOpacity, slot.outerBandPx)
                shader.setFloatUniform("uFace0", slot.faceSat, slot.faceBlack, slot.faceWhite, slot.faceRollOff)
                shader.setFloatUniform("uFaceFill0", slot.faceFillR, slot.faceFillG, slot.faceFillB, slot.faceFillA)
            }
            1 -> {
                shader.setFloatUniform("uRect1", slot.rectLeft, slot.rectTop, slot.rectWidth, slot.rectHeight)
                shader.setFloatUniform("uRadii1", slot.c0, slot.c1, slot.c2, slot.c3)
                shader.setFloatUniform("uParams1", slot.refrH, slot.refrAmtSigned, slot.depthEffect, slot.applyVibrancy)
                shader.setFloatUniform("uOuter1", slot.outerRefrH, slot.outerRefrAmt, slot.outerOpacity, slot.outerBandPx)
                shader.setFloatUniform("uFace1", slot.faceSat, slot.faceBlack, slot.faceWhite, slot.faceRollOff)
                shader.setFloatUniform("uFaceFill1", slot.faceFillR, slot.faceFillG, slot.faceFillB, slot.faceFillA)
            }
            2 -> {
                shader.setFloatUniform("uRect2", slot.rectLeft, slot.rectTop, slot.rectWidth, slot.rectHeight)
                shader.setFloatUniform("uRadii2", slot.c0, slot.c1, slot.c2, slot.c3)
                shader.setFloatUniform("uParams2", slot.refrH, slot.refrAmtSigned, slot.depthEffect, slot.applyVibrancy)
                shader.setFloatUniform("uOuter2", slot.outerRefrH, slot.outerRefrAmt, slot.outerOpacity, slot.outerBandPx)
                shader.setFloatUniform("uFace2", slot.faceSat, slot.faceBlack, slot.faceWhite, slot.faceRollOff)
                shader.setFloatUniform("uFaceFill2", slot.faceFillR, slot.faceFillG, slot.faceFillB, slot.faceFillA)
            }
            3 -> {
                shader.setFloatUniform("uRect3", slot.rectLeft, slot.rectTop, slot.rectWidth, slot.rectHeight)
                shader.setFloatUniform("uRadii3", slot.c0, slot.c1, slot.c2, slot.c3)
                shader.setFloatUniform("uParams3", slot.refrH, slot.refrAmtSigned, slot.depthEffect, slot.applyVibrancy)
                shader.setFloatUniform("uOuter3", slot.outerRefrH, slot.outerRefrAmt, slot.outerOpacity, slot.outerBandPx)
                shader.setFloatUniform("uFace3", slot.faceSat, slot.faceBlack, slot.faceWhite, slot.faceRollOff)
                shader.setFloatUniform("uFaceFill3", slot.faceFillR, slot.faceFillG, slot.faceFillB, slot.faceFillA)
            }
        }
    }

    private fun clearPackedSlotUniforms(shader: RuntimeShader, index: Int) {
        when (index) {
            0 -> {
                shader.setFloatUniform("uRect0", 0f, 0f, 0f, 0f); shader.setFloatUniform("uRadii0", 0f, 0f, 0f, 0f)
                shader.setFloatUniform("uParams0", 0f, 0f, 0f, 0f); shader.setFloatUniform("uOuter0", 0f, 0f, 0f, 1f)
                shader.setFloatUniform("uFace0", 1f, 0f, 1f, 0f); shader.setFloatUniform("uFaceFill0", 0f, 0f, 0f, 0f)
            }
            1 -> {
                shader.setFloatUniform("uRect1", 0f, 0f, 0f, 0f); shader.setFloatUniform("uRadii1", 0f, 0f, 0f, 0f)
                shader.setFloatUniform("uParams1", 0f, 0f, 0f, 0f); shader.setFloatUniform("uOuter1", 0f, 0f, 0f, 1f)
                shader.setFloatUniform("uFace1", 1f, 0f, 1f, 0f); shader.setFloatUniform("uFaceFill1", 0f, 0f, 0f, 0f)
            }
            2 -> {
                shader.setFloatUniform("uRect2", 0f, 0f, 0f, 0f); shader.setFloatUniform("uRadii2", 0f, 0f, 0f, 0f)
                shader.setFloatUniform("uParams2", 0f, 0f, 0f, 0f); shader.setFloatUniform("uOuter2", 0f, 0f, 0f, 1f)
                shader.setFloatUniform("uFace2", 1f, 0f, 1f, 0f); shader.setFloatUniform("uFaceFill2", 0f, 0f, 0f, 0f)
            }
            3 -> {
                shader.setFloatUniform("uRect3", 0f, 0f, 0f, 0f); shader.setFloatUniform("uRadii3", 0f, 0f, 0f, 0f)
                shader.setFloatUniform("uParams3", 0f, 0f, 0f, 0f); shader.setFloatUniform("uOuter3", 0f, 0f, 0f, 1f)
                shader.setFloatUniform("uFace3", 1f, 0f, 1f, 0f); shader.setFloatUniform("uFaceFill3", 0f, 0f, 0f, 0f)
            }
        }
    }
}

/**
 * Single-pass multi-capsule AGSL dual-ray refraction + Glasmio face transfer (`lumaRollOff` with
 * chroma compensation + level/saturation matrix + white frost mix) executed directly inside
 * [SharedBlurredBackdropNode]'s single shared `0.5x` offscreen layer. Evaluates up to 4 disjoint
 * rounded-rect capsules (with a `2px` bilinear boundary apron) so every dock capsule blits
 * directly from the baked `VkImage` with zero per-capsule offscreen layers.
 */
internal const val LIQUID_GLASS_MULTI_CAPSULE_REFRACTION_AGSL: String = """
uniform shader content;
uniform float uCount;
uniform float4 uRect0;
uniform float4 uRadii0;
uniform float4 uParams0;
uniform float4 uOuter0;
uniform float4 uFace0;
uniform float4 uFaceFill0;
uniform float4 uRect1;
uniform float4 uRadii1;
uniform float4 uParams1;
uniform float4 uOuter1;
uniform float4 uFace1;
uniform float4 uFaceFill1;
uniform float4 uRect2;
uniform float4 uRadii2;
uniform float4 uParams2;
uniform float4 uOuter2;
uniform float4 uFace2;
uniform float4 uFaceFill2;
uniform float4 uRect3;
uniform float4 uRadii3;
uniform float4 uParams3;
uniform float4 uOuter3;
uniform float4 uFace3;
uniform float4 uFaceFill3;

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

bool inExpandedRect(float2 coord, float4 rect) {
    return rect.z > 1.0 && rect.w > 1.0 &&
        coord.x >= rect.x - 2.0 && coord.x <= rect.x + rect.z + 2.0 &&
        coord.y >= rect.y - 2.0 && coord.y <= rect.y + rect.w + 2.0;
}

half4 applyGlasmioFace(half4 sampled, float4 faceParams, float4 faceFill) {
    if (sampled.a <= half(0.004)) {
        return half4(0.0);
    }
    half3 c = clamp(sampled.rgb / sampled.a, half3(0.0), half3(1.0));
    half3 lumaW = half3(0.2126, 0.7152, 0.0722);
    half Y = dot(c, lumaW);
    half4 fp = half4(faceParams);
    half4 ff = half4(faceFill);
    if (fp.w > half(0.0001)) {
        half scale = half(1.0) / (half(1.0) + Y * fp.w * half(2.2));
        half compressedY = Y * scale;
        c = c * scale;
        half chromaDamp = clamp(half(1.0) - Y * fp.w * half(0.25), half(0.70), half(1.0));
        c = mix(half3(compressedY), c, chromaDamp);
        Y = compressedY;
    }
    half mappedY = Y * (fp.z - fp.y) + fp.y;
    c = half3(mappedY) + (c - half3(Y)) * fp.x;
    half maxC = max(c.r, max(c.g, c.b));
    if (maxC > half(1.0)) {
        c = c / maxC;
    }
    c = max(c, half3(0.0));
    c = mix(c, ff.rgb, ff.a);
    c = clamp(c, half3(0.0), half3(1.0));
    return half4(c * sampled.a, sampled.a);
}

half4 evalCapsule(
    float2 coord,
    float4 rect,
    float4 radii,
    float4 params,
    float4 outerLens,
    float4 faceParams,
    float4 faceFill
) {
    float2 local = coord - rect.xy;
    float2 halfSize = rect.zw * 0.5;
    float2 centered = local - halfSize;
    float r = centered.x < 0.0
        ? (centered.y < 0.0 ? radii.x : radii.w)
        : (centered.y < 0.0 ? radii.y : radii.z);
    r = min(r, min(halfSize.x, halfSize.y));
    float sd = sdRoundedRect(centered, halfSize, r);
    if (sd > 4.0) {
        return half4(0.0);
    }
    float2 sampleCoord = coord;
    float2 grad = float2(0.0);
    bool hasGrad = false;
    if (params.x > 0.5 && abs(params.y) > 0.5 && sd < 0.0 && -sd < params.x) {
        float h = max(params.x, 1.0);
        float t = (h + sd) / h;
        float d = (1.0 - sqrt(max(0.0, 1.0 - t * t))) * params.y;
        grad = gradSdRoundedRect(centered, halfSize, r);
        hasGrad = true;
        float cLen = length(centered);
        float2 depthDir = cLen > 0.0001 ? (centered / cLen) : float2(0.0);
        float2 dir = grad + params.z * depthDir;
        float dirLen = length(dir);
        float2 unitDir = dirLen > 0.0001 ? (dir / dirLen) : float2(0.0);
        sampleCoord = coord + d * unitDir;
    }
    half4 sampled = content.eval(sampleCoord);
    float outerBand = max(outerLens.w, 0.5);
    if (outerLens.z > 0.001 && outerLens.x > 0.5 && outerLens.y > 0.5 && sd < 0.0 && sd > -outerBand) {
        float ow = outerLens.z * clamp((sd + outerBand) / outerBand, 0.0, 1.0);
        if (ow > 0.001) {
            if (!hasGrad) {
                grad = gradSdRoundedRect(centered, halfSize, r);
            }
            float ou = clamp(-sd / max(outerLens.x, 1.0), 0.0, 1.0);
            float od = outerLens.y * (1.0 - clamp(sqrt(ou * (2.0 - ou)), 0.0, 1.0));
            float gLen = length(grad);
            float2 oUnit = gLen > 0.0001 ? (grad / gLen) : float2(0.0);
            half4 outerSample = content.eval(coord + od * oUnit);
            sampled = mix(sampled, outerSample, half(ow));
        }
    }
    if (params.w > 0.5) {
        sampled = applyGlasmioFace(sampled, faceParams, faceFill);
    }
    return sampled;
}

half4 main(float2 coord) {
    if (uCount > 0.5 && inExpandedRect(coord, uRect0)) {
        return evalCapsule(coord, uRect0, uRadii0, uParams0, uOuter0, uFace0, uFaceFill0);
    }
    if (uCount > 1.5 && inExpandedRect(coord, uRect1)) {
        return evalCapsule(coord, uRect1, uRadii1, uParams1, uOuter1, uFace1, uFaceFill1);
    }
    if (uCount > 2.5 && inExpandedRect(coord, uRect2)) {
        return evalCapsule(coord, uRect2, uRadii2, uParams2, uOuter2, uFace2, uFaceFill2);
    }
    if (uCount > 3.5 && inExpandedRect(coord, uRect3)) {
        return evalCapsule(coord, uRect3, uRadii3, uParams3, uOuter3, uFace3, uFaceFill3);
    }
    return half4(0.0);
}
"""
