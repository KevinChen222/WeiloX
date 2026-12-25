package com.amplayer.navidrome.core.liquidglass.optics

import android.os.Build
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
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.DefaultShadowColor
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.DrawTransform
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScrollModifierNode
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.node.DelegatingNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.GlobalPositionAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.PointerInputModifierNode
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.node.requireDensity
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.Velocity
import com.amplayer.navidrome.core.common.diagnostics.DiagnosticsGate
import com.amplayer.navidrome.core.liquidglass.diagnostics.LiquidGlassDiagnosticsBridge
import com.kyant.backdrop.Backdrop
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Pure gate deciding whether [FreezableLayerBackdropNode] should skip re-recording its offscreen
 * [GraphicsLayer] so consumers keep sampling the existing pristine RenderNode content (e.g., while
 * an album zoom transition blanks a source card into a white hole underneath floating glass buttons).
 */
internal fun shouldSkipBackdropRecord(
    isFrozen: Boolean,
    hasRecorded: Boolean,
    isReleased: Boolean,
): Boolean = isFrozen && hasRecorded && !isReleased

/**
 * Returns `true` when [FreezableLayerBackdropNode] can record its child tree into the backdrop
 * `GraphicsLayer` once and replay that `RenderNode` onto the main screen, avoiding a duplicate
 * UI-thread `drawContent()` traversal on every scrolled frame.
 */
internal fun shouldUseSinglePassBackdropRecord(
    isFrozen: Boolean,
    hasOverlay: Boolean,
    isReleased: Boolean,
    isHeightCapped: Boolean = false,
): Boolean = !isFrozen && !hasOverlay && !isReleased && !isHeightCapped

/**
 * Resolves the effective recording height in pixels for [FreezableLayerBackdropNode], returning
 * a smaller top-band cap when `maxRecordHeightPx` is positive and strictly smaller than
 * [fullHeightPx] (e.g., top progressive blur / top corner controls recording only the header
 * band instead of the full 1440x3120 viewport).
 */
internal fun resolveBackdropRecordHeightPx(
    fullHeightPx: Int,
    maxRecordHeightPx: Int?,
): Int {
    if (fullHeightPx <= 0) return 0
    val cap = maxRecordHeightPx ?: return fullHeightPx
    return if (cap > 0 && cap < fullHeightPx) cap else fullHeightPx
}

internal const val LAYER0_DRAW_ACTIVITY_GRACE_NS: Long = 140_000_000L
internal const val LAYER0_SCROLL_ACTIVITY_GRACE_NS: Long = 450_000_000L
internal const val LAYER0_INITIAL_WARMUP_GRACE_NS: Long = 2_500_000_000L

/**
 * Pure gate deciding whether [SharedBlurredBackdropNode]'s `OnPreDrawListener` should re-bake the
 * shared offscreen blurred strip on the current frame.
 *
 * Returns `true` only when Layer 0 recorded a new draw epoch since the last bake OR is within an
 * active Layer-0 scroll / fling / touch / transition grace window, so Layer-1-only animations above
 * the dock (such as `MiniPlayerBar` marquee scrolling or buffering spinners) do not unnecessarily
 * re-run Layer-0 replay, Gaussian blur, and multi-capsule AGSL refraction while Layer 0 is static.
 */
internal fun shouldRefreshSharedBackdropOnPreDraw(
    layer0DrawEpoch: Long,
    lastBakedDrawEpoch: Long,
    nowNs: Long,
    layer0ActiveUntilNs: Long,
    pendingSlotRebake: Boolean = false,
): Boolean =
    pendingSlotRebake ||
        layer0DrawEpoch != lastBakedDrawEpoch ||
        (layer0ActiveUntilNs > 0L && nowNs <= layer0ActiveUntilNs)

/**
 * Pure gate deciding whether consumers may sample [FreezableLayerBackdrop.graphicsLayer].
 *
 * Returning `false` whenever [isSourceEnabled] is `false` preserves exact sampling parity with a
 * disabled `liquidGlassSource` while keeping [FreezableLayerBackdropNode] attached in-place so
 * toggling `enabled` mid-drag never detaches an ancestor `PointerInputModifierNode` or cancels
 * active descendant gestures.
 */
internal fun canSampleFreezableBackdrop(
    isSourceEnabled: Boolean,
    hasRecorded: Boolean,
    isReleased: Boolean,
): Boolean = isSourceEnabled && hasRecorded && !isReleased

/**
 * [Backdrop] implementation matching `kyant0:backdrop`'s `LayerBackdrop` coordinate & inverse-layer
 * transform semantics while allowing callers to freeze [graphicsLayer] recording on demand without
 * detaching [layerCoordinates] or wiping the existing RenderNode.
 */
@Stable
internal class FreezableLayerBackdrop(
    val graphicsLayer: GraphicsLayer,
    val recordingToken: Any,
) : Backdrop {
    override val isCoordinatesDependent: Boolean = true

    internal var layerCoordinates: LayoutCoordinates? by mutableStateOf(null)
    internal var hasRecorded: Boolean by mutableStateOf(false)
    internal var isSourceEnabled: Boolean by mutableStateOf(true)
    internal var isRecordingFrozen: Boolean = false
    internal var layer0DrawEpoch: Long = 0L
    internal var layer0ActiveUntilNs: Long = 0L
    private var inverseLayerScope: BackdropInverseLayerScope? = null

    internal fun markLayer0Draw(nowNs: Long = System.nanoTime()) {
        layer0DrawEpoch += 1L
        layer0ActiveUntilNs = max(layer0ActiveUntilNs, nowNs + LAYER0_DRAW_ACTIVITY_GRACE_NS)
        if (DiagnosticsGate.isEnabled(DiagnosticsGate.BIT_GLASS_BACKDROP)) LiquidGlassDiagnosticsBridge.recordLayer0Draw(LiquidGlassDiagnosticsBridge.backdropIdFor(recordingToken), layer0DrawEpoch, nowNs)
    }

    internal fun markLayer0Active(
        graceNs: Long,
        nowNs: Long = System.nanoTime(),
    ) {
        if (graceNs <= 0L) return
        layer0ActiveUntilNs = max(layer0ActiveUntilNs, nowNs + graceNs)
    }

    override fun DrawScope.drawBackdrop(
        density: Density,
        coordinates: LayoutCoordinates?,
        layerBlock: (GraphicsLayerScope.() -> Unit)?,
    ) {
        val targetCoords = coordinates ?: return
        val sourceCoords = layerCoordinates ?: return
        if (!canSampleFreezableBackdrop(isSourceEnabled, hasRecorded, graphicsLayer.isReleased)) return
        val offset = try {
            sourceCoords.localPositionOf(targetCoords, Offset.Zero)
        } catch (_: Exception) {
            targetCoords.positionInWindow() - sourceCoords.positionInWindow()
        }
        withTransform({
            if (layerBlock != null) {
                val scope = inverseLayerScope?.also { it.reset() }
                    ?: BackdropInverseLayerScope().also { inverseLayerScope = it }
                applyInverseLayerTransform(
                    drawTransform = this,
                    scope = scope,
                    density = density,
                    layerBlock = layerBlock,
                )
            }
            translate(-offset.x, -offset.y)
        }) {
            drawLayer(graphicsLayer)
        }
    }
}

internal class BackdropInverseLayerScope : GraphicsLayerScope {
    override var size: Size = Size.Unspecified
    override var density: Float = 1f
    override var fontScale: Float = 1f
    override var scaleX: Float = 1f
    override var scaleY: Float = 1f
    override var alpha: Float = 1f
    override var translationX: Float = 0f
    override var translationY: Float = 0f
    override var shadowElevation: Float = 0f
    override var ambientShadowColor: Color = DefaultShadowColor
    override var spotShadowColor: Color = DefaultShadowColor
    override var rotationX: Float = 0f
    override var rotationY: Float = 0f
    override var rotationZ: Float = 0f
    override var cameraDistance: Float = 8f
    override var transformOrigin: TransformOrigin = TransformOrigin.Center
    override var shape: Shape = RectangleShape
    override var clip: Boolean = false
    override var renderEffect: RenderEffect? = null
    override var compositingStrategy: CompositingStrategy = CompositingStrategy.Auto
    override var colorFilter: ColorFilter? = null
    override var blendMode: BlendMode = BlendMode.SrcOver

    fun reset() {
        size = Size.Unspecified
        density = 1f
        fontScale = 1f
        scaleX = 1f
        scaleY = 1f
        alpha = 1f
        translationX = 0f
        translationY = 0f
        shadowElevation = 0f
        ambientShadowColor = DefaultShadowColor
        spotShadowColor = DefaultShadowColor
        rotationX = 0f
        rotationY = 0f
        rotationZ = 0f
        cameraDistance = 8f
        transformOrigin = TransformOrigin.Center
        shape = RectangleShape
        clip = false
        renderEffect = null
        compositingStrategy = CompositingStrategy.Auto
        colorFilter = null
        blendMode = BlendMode.SrcOver
    }
}

internal fun applyInverseLayerTransform(
    drawTransform: DrawTransform,
    scope: BackdropInverseLayerScope,
    density: Density,
    layerBlock: GraphicsLayerScope.() -> Unit,
) {
    val layerSize = drawTransform.size
    scope.size = layerSize
    scope.density = density.density
    scope.fontScale = density.fontScale
    scope.layerBlock()

    val sx = scope.scaleX
    val sy = scope.scaleY
    val rz = scope.rotationZ
    if (sx == 1f && sy == 1f && rz == 0f) return

    // `DrawBackdropNode` sits inside `Modifier.graphicsLayer(layerBlock)`, so
    // `sourceCoords.localPositionOf(targetCoords, Offset.Zero)` already includes translation and
    // transformOrigin pivot shift. Invert only the linear scale/rotation at top-left, matching
    // `com.kyant.backdrop.InverseLayerScope.inverseTransformAtTopLeft`.
    if ((sx != 1f || sy != 1f) && abs(sx) > 1e-4f && abs(sy) > 1e-4f) {
        drawTransform.scale(1f / sx, 1f / sy, pivot = Offset.Zero)
    }
    if (rz != 0f) {
        drawTransform.rotate(-rz, pivot = Offset.Zero)
    }
}

internal class FreezableLayerBackdropElement(
    val backdrop: FreezableLayerBackdrop?,
    val enabled: Boolean,
    val freezeRecording: (() -> Boolean)?,
    val onDrawOverlay: (DrawScope.(backdropOriginInRoot: Offset) -> Unit)?,
    val maxRecordHeightPxProvider: (() -> Int)? = null,
) : ModifierNodeElement<FreezableLayerBackdropNode>() {
    override fun create(): FreezableLayerBackdropNode =
        FreezableLayerBackdropNode(
            backdrop = backdrop,
            enabled = enabled,
            freezeRecording = freezeRecording,
            onDrawOverlay = onDrawOverlay,
            maxRecordHeightPxProvider = maxRecordHeightPxProvider,
        )

    override fun update(node: FreezableLayerBackdropNode) {
        val previousBackdrop = node.backdrop
        val backdropChanged = previousBackdrop !== backdrop
        val enabledChanged = node.enabled != enabled
        val heightCapChanged = node.maxRecordHeightPxProvider != maxRecordHeightPxProvider
        val nextFrozen = freezeRecording?.invoke() == true
        val unfroze = node.lastFreezeState && !nextFrozen
        if (backdropChanged && previousBackdrop != null) {
            if (previousBackdrop.isSourceEnabled) {
                previousBackdrop.isSourceEnabled = false
            }
            previousBackdrop.layerCoordinates = null
        }
        node.backdrop = backdrop
        node.enabled = enabled
        node.freezeRecording = freezeRecording
        node.onDrawOverlay = onDrawOverlay
        node.maxRecordHeightPxProvider = maxRecordHeightPxProvider
        node.lastFreezeState = nextFrozen
        if (backdrop != null) {
            if (backdrop.isSourceEnabled != enabled) backdrop.isSourceEnabled = enabled
            backdrop.isRecordingFrozen = nextFrozen
            val coords = node.latestCoordinates
            if (backdropChanged && coords != null && coords.isAttached) backdrop.layerCoordinates = coords
            if (enabled && (enabledChanged || backdropChanged || unfroze || heightCapChanged)) {
                backdrop.markLayer0Active(LAYER0_DRAW_ACTIVITY_GRACE_NS)
            }
        }
        if (backdropChanged || enabledChanged || unfroze || heightCapChanged) {
            node.invalidateDraw()
        }
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "liquidGlassSource"
        properties["enabled"] = enabled
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is FreezableLayerBackdropElement) return false
        return backdrop === other.backdrop &&
            enabled == other.enabled &&
            freezeRecording == other.freezeRecording &&
            onDrawOverlay == other.onDrawOverlay &&
            maxRecordHeightPxProvider == other.maxRecordHeightPxProvider
    }

    override fun hashCode(): Int {
        var result = System.identityHashCode(backdrop)
        result = 31 * result + enabled.hashCode()
        result = 31 * result + (freezeRecording?.hashCode() ?: 0)
        result = 31 * result + (onDrawOverlay?.hashCode() ?: 0)
        result = 31 * result + (maxRecordHeightPxProvider?.hashCode() ?: 0)
        return result
    }
}

internal class FreezableLayerBackdropNode(
    var backdrop: FreezableLayerBackdrop?,
    var enabled: Boolean,
    var freezeRecording: (() -> Boolean)?,
    var onDrawOverlay: (DrawScope.(backdropOriginInRoot: Offset) -> Unit)?,
    var maxRecordHeightPxProvider: (() -> Int)? = null,
) : DelegatingNode(),
    DrawModifierNode,
    GlobalPositionAwareModifierNode,
    PointerInputModifierNode {

    internal var latestCoordinates: LayoutCoordinates? = null
    internal var lastFreezeState: Boolean = false

    /**
     * Pure passive scroll/fling observer on Layer 0: never consumes scroll deltas or velocity,
     * only extends [FreezableLayerBackdrop.layer0ActiveUntilNs] so descendant `LazyColumn` and
     * `LazyRow` drags/flings keep the shared dock blurred strip updating at native 120Hz.
     */
    private val layer0ScrollObserver = object : NestedScrollConnection {
        override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
            val activeBackdrop = if (enabled) backdrop else null
            if (activeBackdrop != null && available != Offset.Zero) {
                activeBackdrop.markLayer0Active(LAYER0_SCROLL_ACTIVITY_GRACE_NS)
            }
            return Offset.Zero
        }

        override fun onPostScroll(
            consumed: Offset,
            available: Offset,
            source: NestedScrollSource,
        ): Offset {
            val activeBackdrop = if (enabled) backdrop else null
            if (activeBackdrop != null && (consumed != Offset.Zero || available != Offset.Zero)) {
                activeBackdrop.markLayer0Active(LAYER0_SCROLL_ACTIVITY_GRACE_NS)
            }
            return Offset.Zero
        }

        override suspend fun onPreFling(available: Velocity): Velocity {
            val activeBackdrop = if (enabled) backdrop else null
            if (activeBackdrop != null && available != Velocity.Zero) {
                activeBackdrop.markLayer0Active(LAYER0_DRAW_ACTIVITY_GRACE_NS)
            }
            return Velocity.Zero
        }

        override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
            val activeBackdrop = if (enabled) backdrop else null
            if (activeBackdrop != null && (consumed != Velocity.Zero || available != Velocity.Zero)) {
                activeBackdrop.markLayer0Active(LAYER0_DRAW_ACTIVITY_GRACE_NS)
            }
            return Velocity.Zero
        }
    }

    init {
        delegate(nestedScrollModifierNode(layer0ScrollObserver, dispatcher = null))
    }

    override fun onAttach() {
        val current = backdrop ?: return
        if (current.isSourceEnabled != enabled) {
            current.isSourceEnabled = enabled
        }
        if (enabled) {
            current.markLayer0Active(LAYER0_INITIAL_WARMUP_GRACE_NS)
        }
    }

    override fun onPointerEvent(
        pointerEvent: PointerEvent,
        pass: PointerEventPass,
        bounds: IntSize,
    ) {
        if (!enabled) return
        if (pass == PointerEventPass.Initial) {
            backdrop?.markLayer0Active(LAYER0_DRAW_ACTIVITY_GRACE_NS)
        }
    }

    override fun onCancelPointerInput() {
        // Passive observer; no gesture state to cancel.
    }

    override fun ContentDrawScope.draw() {
        val activeBackdrop = if (enabled) backdrop else null
        if (activeBackdrop == null) {
            drawContent()
            return
        }
        val isFrozen = freezeRecording?.invoke() == true
        lastFreezeState = isFrozen
        activeBackdrop.isRecordingFrozen = isFrozen
        if (DiagnosticsGate.isEnabled(DiagnosticsGate.BIT_GLASS_BACKDROP)) LiquidGlassDiagnosticsBridge.recordFreezeState(LiquidGlassDiagnosticsBridge.backdropIdFor(activeBackdrop.recordingToken), isFrozen)
        if (
            shouldSkipBackdropRecord(
                isFrozen = isFrozen,
                hasRecorded = activeBackdrop.hasRecorded,
                isReleased = activeBackdrop.graphicsLayer.isReleased,
            )
        ) {
            drawContent()
            return
        }
        val widthPx = size.width.roundToInt()
        val heightPx = size.height.roundToInt()
        if (widthPx <= 0 || heightPx <= 0 || activeBackdrop.graphicsLayer.isReleased) {
            drawContent()
            return
        }
        val recordHeightPx = resolveBackdropRecordHeightPx(
            fullHeightPx = heightPx,
            maxRecordHeightPx = maxRecordHeightPxProvider?.invoke(),
        )
        val isHeightCapped = recordHeightPx in 1 until heightPx
        val density = requireDensity()
        val overlay = onDrawOverlay
        if (
            shouldUseSinglePassBackdropRecord(
                isFrozen = isFrozen,
                hasOverlay = overlay != null,
                isReleased = activeBackdrop.graphicsLayer.isReleased,
                isHeightCapped = isHeightCapped,
            )
        ) {
            activeBackdrop.graphicsLayer.record(size = IntSize(widthPx, heightPx)) {
                val prevDensity = drawContext.density
                drawContext.density = density
                try {
                    LiquidBackdropRecordingGuard.whileRecording(activeBackdrop.recordingToken) {
                        this@draw.drawContent()
                    }
                } finally {
                    drawContext.density = prevDensity
                }
            }
            if (!activeBackdrop.hasRecorded) {
                activeBackdrop.hasRecorded = true
            }
            activeBackdrop.markLayer0Draw()
            drawLayer(activeBackdrop.graphicsLayer)
            return
        }
        drawContent()
        val backdropOrigin = if (overlay != null) {
            activeBackdrop.layerCoordinates?.takeIf { it.isAttached }?.positionInRoot() ?: Offset.Zero
        } else {
            Offset.Zero
        }
        activeBackdrop.graphicsLayer.record(size = IntSize(widthPx, recordHeightPx)) {
            val prevDensity = drawContext.density
            drawContext.density = density
            try {
                LiquidBackdropRecordingGuard.whileRecording(activeBackdrop.recordingToken) {
                    if (isHeightCapped) {
                        clipRect(0f, 0f, widthPx.toFloat(), recordHeightPx.toFloat()) {
                            this@draw.drawContent()
                            overlay?.invoke(this, backdropOrigin)
                        }
                    } else {
                        this@draw.drawContent()
                        overlay?.invoke(this, backdropOrigin)
                    }
                }
            } finally {
                drawContext.density = prevDensity
            }
        }
        if (!activeBackdrop.hasRecorded) {
            activeBackdrop.hasRecorded = true
        }
        activeBackdrop.markLayer0Draw()
    }

    override fun onGloballyPositioned(coordinates: LayoutCoordinates) {
        if (coordinates.isAttached) {
            latestCoordinates = coordinates
            backdrop?.layerCoordinates = coordinates
        } else {
            latestCoordinates = null
        }
    }

    override fun onDetach() {
        backdrop?.let {
            it.isSourceEnabled = false
            it.layerCoordinates = null
        }
        latestCoordinates = null
    }
}

/**
 * Opaque handle to a recorded Liquid Glass backdrop layer.
 *
 * Encapsulates `com.kyant.backdrop` inside `:core:liquidglass` so downstream UI modules never
 * import or depend directly on `kyant0:backdrop`.
 */
@Stable
class LiquidBackdrop internal constructor(
    internal val raw: FreezableLayerBackdrop,
    internal val recordingToken: Any = raw.recordingToken,
)

/**
 * Exposes the underlying opaque backdrop handle for zero-duplicate-recording bridging into external
 * glass engines (such as Mochi's `mochiBackdropFromRaw`) while keeping `:core:liquidglass` free of
 * third-party UI framework imports.
 */
fun LiquidBackdrop.asRawBackdrop(): Any = raw

/**
 * Returns `0L` while this backdrop is disabled, released, or has not yet recorded its first frame,
 * and a positive monotonic draw epoch (`>= 1L`) once live pixels are ready to sample.
 *
 * Reads snapshot-backed readiness flags (`isSourceEnabled`, `hasRecorded`) so lazy overlay
 * consumers automatically invalidate on the first recorded frame without triggering idle redraws.
 */
fun LiquidBackdrop.backdropEpoch(): Long =
    if (canSampleFreezableBackdrop(raw.isSourceEnabled, raw.hasRecorded, raw.graphicsLayer.isReleased)) {
        raw.layer0DrawEpoch + 1L
    } else {
        0L
    }

val LocalLiquidBackdrop: ProvidableCompositionLocal<LiquidBackdrop?> =
    staticCompositionLocalOf { null }

/**
 * Remembers a single offscreen [LiquidBackdrop] capture handle wrapped with a per-backdrop
 * [LiquidBackdropRecordingGuard] token so nested glass surfaces never self-sample while this
 * backdrop layer is recording, while sibling nested backdrops inside an outer source remain safe
 * to sample.
 */
@Composable
fun rememberLiquidBackdrop(): LiquidBackdrop {
    val graphicsLayer = rememberGraphicsLayer()
    val recordingToken = remember { Any() }
    val raw = remember(graphicsLayer, recordingToken) {
        FreezableLayerBackdrop(
            graphicsLayer = graphicsLayer,
            recordingToken = recordingToken,
        )
    }
    return remember(raw, recordingToken) { LiquidBackdrop(raw, recordingToken) }
}

/**
 * Marks a container as a Liquid Glass capture source on Android 13 (API 33)+.
 *
 * Pass `enabled = false` when no consumer is actively sampling this backdrop (e.g., an idle menu
 * backdrop or during high-speed page transitions) to eliminate unnecessary full-screen offscreen
 * RenderNode recording and reduce GPU thermal load.
 *
 * Pass [freezeRecording] to temporarily skip re-recording into the backdrop's `GraphicsLayer`
 * while keeping its last pristine RenderNode and layout coordinates intact.
 *
 * Pass [onDrawOverlay] to draw supplemental content strictly into the offscreen backdrop
 * `GraphicsLayer` (never onto the main screen) — e.g., patching a blanked shared-element card slot
 * so floating Liquid Glass controls refract real artwork rather than a white hole.
 * Pass [maxRecordHeightPxProvider] to restrict offscreen recording to a top band (e.g., top scrim
 * + pinned navigation bar) rather than recording the full viewport height on every scroll frame.
 */
fun Modifier.liquidGlassSource(
    backdrop: LiquidBackdrop?,
    enabled: Boolean = true,
    freezeRecording: (() -> Boolean)? = null,
    onDrawOverlay: (DrawScope.(backdropOriginInRoot: Offset) -> Unit)? = null,
    maxRecordHeightPxProvider: (() -> Int)? = null,
): Modifier = liquidGlassSourceForSdk(
    backdrop = backdrop,
    enabled = enabled,
    freezeRecording = freezeRecording,
    onDrawOverlay = onDrawOverlay,
    maxRecordHeightPxProvider = maxRecordHeightPxProvider,
    sdkInt = Build.VERSION.SDK_INT,
)

/**
 * Always keeps [FreezableLayerBackdropElement] attached on API 33+ and updates [enabled] and
 * [backdrop] in-place inside [FreezableLayerBackdropNode], preventing mid-gesture node detachment
 * from cancelling descendant `PointerInputModifierNode`s (e.g. album cover swipe-to-dismiss).
 */
internal fun Modifier.liquidGlassSourceForSdk(
    backdrop: LiquidBackdrop?,
    enabled: Boolean,
    freezeRecording: (() -> Boolean)? = null,
    onDrawOverlay: (DrawScope.(backdropOriginInRoot: Offset) -> Unit)? = null,
    maxRecordHeightPxProvider: (() -> Int)? = null,
    sdkInt: Int = Build.VERSION.SDK_INT,
): Modifier =
    if (sdkInt >= Build.VERSION_CODES.TIRAMISU) {
        this.then(
            FreezableLayerBackdropElement(
                backdrop = backdrop?.raw,
                enabled = enabled && backdrop != null,
                freezeRecording = freezeRecording,
                onDrawOverlay = onDrawOverlay,
                maxRecordHeightPxProvider = maxRecordHeightPxProvider,
            ),
        )
    } else {
        this
    }
