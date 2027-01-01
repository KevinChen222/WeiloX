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
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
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
    epochDirty: Boolean = false,
): Boolean = isFrozen && hasRecorded && !isReleased && !epochDirty

internal fun isBackdropInvalidationEpochDirty(
    invalidationEpoch: Int,
    lastRecordedInvalidationEpoch: Long,
): Boolean = invalidationEpoch.toLong() != lastRecordedInvalidationEpoch

/** Returns `true` when [FreezableLayerBackdropNode] can record once and replay onto the main screen. */
internal fun shouldUseSinglePassBackdropRecord(
    isFrozen: Boolean,
    hasOverlay: Boolean,
    isReleased: Boolean,
    isHeightCapped: Boolean = false,
    hasLiveTextureStage: Boolean = false,
): Boolean = !isFrozen && !hasOverlay && !isReleased && !isHeightCapped && !hasLiveTextureStage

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
 * shared offscreen blurred strip on the current frame. Returns `true` on slot rebake or new Layer-0
 * draw epoch, `false` when Layer 0 is frozen, else checks the active Layer-0 grace window.
 */
internal fun shouldRefreshSharedBackdropOnPreDraw(
    layer0DrawEpoch: Long,
    lastBakedDrawEpoch: Long,
    nowNs: Long,
    layer0ActiveUntilNs: Long,
    pendingSlotRebake: Boolean = false,
    isLayer0Frozen: Boolean = false,
): Boolean {
    if (pendingSlotRebake || layer0DrawEpoch != lastBakedDrawEpoch) return true
    if (isLayer0Frozen) return false
    return layer0ActiveUntilNs > 0L && nowNs <= layer0ActiveUntilNs
}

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
    internal var syncStandaloneConsumers: Boolean = false
    internal var layer0DrawEpoch: Long = 0L
    internal var layer0ActiveUntilNs: Long = 0L
    internal val consumerRegistry = Layer0DrawObserverRegistry()
    private var inverseLayerScope: BackdropInverseLayerScope? = null

    internal fun markLayer0Draw(nowNs: Long = System.nanoTime()) {
        layer0DrawEpoch += 1L
        layer0ActiveUntilNs = max(layer0ActiveUntilNs, nowNs + LAYER0_DRAW_ACTIVITY_GRACE_NS)
        if (syncStandaloneConsumers) {
            consumerRegistry.notifyDraw(layer0DrawEpoch)
        }
        if (DiagnosticsGate.isEnabled(DiagnosticsGate.BIT_GLASS_BACKDROP)) LiquidGlassDiagnosticsBridge.recordLayer0Draw(LiquidGlassDiagnosticsBridge.backdropIdFor(recordingToken), layer0DrawEpoch, nowNs)
    }

    internal fun invalidateConsumers() {
        consumerRegistry.notifyInvalidated()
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

internal class FreezableLayerBackdropElement(
    val backdrop: FreezableLayerBackdrop?,
    val enabled: Boolean,
    val freezeRecording: (() -> Boolean)?,
    val onDrawOverlay: (DrawScope.(backdropOriginInRoot: Offset) -> Unit)?,
    val maxRecordHeightPxProvider: (() -> Int)? = null,
    val invalidationEpoch: Int = 0,
    val syncStandaloneConsumers: Boolean = false,
) : ModifierNodeElement<FreezableLayerBackdropNode>() {
    override fun create(): FreezableLayerBackdropNode =
        FreezableLayerBackdropNode(
            backdrop = backdrop,
            enabled = enabled,
            freezeRecording = freezeRecording,
            onDrawOverlay = onDrawOverlay,
            maxRecordHeightPxProvider = maxRecordHeightPxProvider,
            invalidationEpoch = invalidationEpoch,
            syncStandaloneConsumers = syncStandaloneConsumers,
        )

    override fun update(node: FreezableLayerBackdropNode) {
        val previousBackdrop = node.backdrop
        val backdropChanged = previousBackdrop !== backdrop
        val enabledChanged = node.enabled != enabled
        val heightCapChanged = node.maxRecordHeightPxProvider != maxRecordHeightPxProvider
        val invalidationEpochChanged = node.invalidationEpoch != invalidationEpoch
        val nextFrozen = freezeRecording?.invoke() == true
        val unfroze = node.lastFreezeState && !nextFrozen
        if (backdropChanged && previousBackdrop != null) {
            if (previousBackdrop.isSourceEnabled) previousBackdrop.isSourceEnabled = false
            previousBackdrop.syncStandaloneConsumers = false
            previousBackdrop.layerCoordinates = null
        }
        if (backdropChanged) node.lastRecordedInvalidationEpoch = Long.MIN_VALUE
        node.backdrop = backdrop; node.enabled = enabled; node.freezeRecording = freezeRecording
        node.onDrawOverlay = onDrawOverlay; node.maxRecordHeightPxProvider = maxRecordHeightPxProvider
        node.invalidationEpoch = invalidationEpoch; node.syncStandaloneConsumers = syncStandaloneConsumers
        if (!enabled || !unfroze || backdropChanged) node.lastFreezeState = nextFrozen
        node.pendingReenableInvalidation = enabled && (enabledChanged || backdropChanged || node.pendingReenableInvalidation)
        if (backdrop != null) {
            if (backdrop.isSourceEnabled != enabled) backdrop.isSourceEnabled = enabled
            backdrop.isRecordingFrozen = nextFrozen
            backdrop.syncStandaloneConsumers = enabled && syncStandaloneConsumers
            val coords = node.latestCoordinates
            if (backdropChanged && coords != null && coords.isAttached) backdrop.layerCoordinates = coords
            if (enabled && (enabledChanged || backdropChanged || unfroze || heightCapChanged || invalidationEpochChanged)) {
                backdrop.markLayer0Active(LAYER0_DRAW_ACTIVITY_GRACE_NS)
            }
            if (enabled && (unfroze || invalidationEpochChanged)) backdrop.invalidateConsumers()
        }
        if (backdropChanged || enabledChanged || unfroze || heightCapChanged || invalidationEpochChanged) node.invalidateDraw()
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
            maxRecordHeightPxProvider == other.maxRecordHeightPxProvider &&
            invalidationEpoch == other.invalidationEpoch &&
            syncStandaloneConsumers == other.syncStandaloneConsumers
    }

    override fun hashCode(): Int {
        var result = System.identityHashCode(backdrop)
        result = 31 * result + enabled.hashCode()
        result = 31 * result + (freezeRecording?.hashCode() ?: 0)
        result = 31 * result + (onDrawOverlay?.hashCode() ?: 0)
        result = 31 * result + (maxRecordHeightPxProvider?.hashCode() ?: 0)
        result = 31 * result + invalidationEpoch
        result = 31 * result + syncStandaloneConsumers.hashCode()
        return result
    }
}

internal class FreezableLayerBackdropNode(
    var backdrop: FreezableLayerBackdrop?,
    var enabled: Boolean,
    var freezeRecording: (() -> Boolean)?,
    var onDrawOverlay: (DrawScope.(backdropOriginInRoot: Offset) -> Unit)?,
    var maxRecordHeightPxProvider: (() -> Int)? = null,
    var invalidationEpoch: Int = 0,
    var syncStandaloneConsumers: Boolean = false,
) : DelegatingNode(),
    DrawModifierNode,
    GlobalPositionAwareModifierNode,
    PointerInputModifierNode {

    internal var latestCoordinates: LayoutCoordinates? = null
    internal var lastFreezeState: Boolean = false
    internal var lastRecordedInvalidationEpoch: Long = Long.MIN_VALUE
    internal var pendingReenableInvalidation: Boolean = false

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
        current.syncStandaloneConsumers = enabled && syncStandaloneConsumers
        if (enabled) {
            current.markLayer0Active(LAYER0_INITIAL_WARMUP_GRACE_NS)
        }
    }

    override fun onPointerEvent(
        pointerEvent: PointerEvent,
        pass: PointerEventPass,
        bounds: IntSize,
    ) {
        if (enabled && pass == PointerEventPass.Initial) backdrop?.markLayer0Active(LAYER0_DRAW_ACTIVITY_GRACE_NS)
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
        val unfroze = lastFreezeState && !isFrozen
        lastFreezeState = isFrozen
        activeBackdrop.isRecordingFrozen = isFrozen
        if (DiagnosticsGate.isEnabled(DiagnosticsGate.BIT_GLASS_BACKDROP)) LiquidGlassDiagnosticsBridge.recordFreezeState(LiquidGlassDiagnosticsBridge.backdropIdFor(activeBackdrop.recordingToken), isFrozen)
        val epochDirty = isBackdropInvalidationEpochDirty(invalidationEpoch, lastRecordedInvalidationEpoch)
        if (shouldSkipBackdropRecord(isFrozen, activeBackdrop.hasRecorded, activeBackdrop.graphicsLayer.isReleased, epochDirty)) {
            drawContent()
            return
        }
        val widthPx = size.width.roundToInt()
        val heightPx = size.height.roundToInt()
        if (widthPx <= 0 || heightPx <= 0 || activeBackdrop.graphicsLayer.isReleased) {
            drawContent()
            return
        }
        val recordHeightPx = resolveBackdropRecordHeightPx(heightPx, maxRecordHeightPxProvider?.invoke())
        val isHeightCapped = recordHeightPx in 1 until heightPx
        val density = requireDensity()
        val overlay = onDrawOverlay
        if (shouldUseSinglePassBackdropRecord(isFrozen, overlay != null, activeBackdrop.graphicsLayer.isReleased, isHeightCapped, BackdropLayerRecordingScope.hasMountedLiveTextureStage)) {
            activeBackdrop.graphicsLayer.record(size = IntSize(widthPx, heightPx)) {
                val prevDensity = drawContext.density
                drawContext.density = density
                try {
                    LiquidBackdropRecordingGuard.whileRecording(activeBackdrop.recordingToken) { this@draw.drawContent() }
                } finally {
                    drawContext.density = prevDensity
                }
            }
            val reenabled = pendingReenableInvalidation; pendingReenableInvalidation = false
            lastRecordedInvalidationEpoch = invalidationEpoch.toLong()
            if (!activeBackdrop.hasRecorded) activeBackdrop.hasRecorded = true
            activeBackdrop.markLayer0Draw()
            if (shouldNotifyConsumersAfterLayer0Record(unfroze, epochDirty, reenabled)) activeBackdrop.invalidateConsumers()
            drawLayer(activeBackdrop.graphicsLayer)
            return
        }
        drawContent()
        val backdropOrigin = if (overlay != null) {
            activeBackdrop.layerCoordinates?.takeIf { it.isAttached }?.positionInRoot() ?: Offset.Zero
        } else Offset.Zero
        activeBackdrop.graphicsLayer.record(size = IntSize(widthPx, recordHeightPx)) {
            val prevDensity = drawContext.density
            drawContext.density = density
            try {
                BackdropLayerRecordingScope.withRecording {
                    LiquidBackdropRecordingGuard.whileRecording(activeBackdrop.recordingToken) {
                        if (isHeightCapped) {
                            clipRect(0f, 0f, widthPx.toFloat(), recordHeightPx.toFloat()) { this@draw.drawContent(); overlay?.invoke(this, backdropOrigin) }
                        } else { this@draw.drawContent(); overlay?.invoke(this, backdropOrigin) }
                    }
                }
            } finally {
                drawContext.density = prevDensity
            }
        }
        val reenabled = pendingReenableInvalidation; pendingReenableInvalidation = false
        lastRecordedInvalidationEpoch = invalidationEpoch.toLong()
        if (!activeBackdrop.hasRecorded) activeBackdrop.hasRecorded = true
        activeBackdrop.markLayer0Draw()
        if (shouldNotifyConsumersAfterLayer0Record(unfroze, epochDirty, reenabled)) activeBackdrop.invalidateConsumers()
    }

    override fun onGloballyPositioned(coordinates: LayoutCoordinates) {
        if (coordinates.isAttached) {
            latestCoordinates = coordinates
            backdrop?.layerCoordinates = coordinates
        } else latestCoordinates = null
    }

    override fun onDetach() {
        backdrop?.let {
            it.isSourceEnabled = false
            it.syncStandaloneConsumers = false
            it.layerCoordinates = null
        }
        latestCoordinates = null
        lastRecordedInvalidationEpoch = Long.MIN_VALUE
        pendingReenableInvalidation = false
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
    invalidationEpoch: Int = 0,
    syncStandaloneConsumers: Boolean = false,
): Modifier = liquidGlassSourceForSdk(
    backdrop = backdrop,
    enabled = enabled,
    freezeRecording = freezeRecording,
    onDrawOverlay = onDrawOverlay,
    maxRecordHeightPxProvider = maxRecordHeightPxProvider,
    invalidationEpoch = invalidationEpoch,
    syncStandaloneConsumers = syncStandaloneConsumers,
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
    invalidationEpoch: Int = 0,
    syncStandaloneConsumers: Boolean = false,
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
                invalidationEpoch = invalidationEpoch,
                syncStandaloneConsumers = syncStandaloneConsumers,
            ),
        )
    } else {
        this
    }
