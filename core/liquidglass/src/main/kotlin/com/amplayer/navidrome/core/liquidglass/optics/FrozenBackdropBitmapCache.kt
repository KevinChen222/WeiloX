package com.amplayer.navidrome.core.liquidglass.optics

import android.graphics.Bitmap
import android.graphics.BlendMode as AndroidBlendMode
import android.graphics.Color as AndroidColor
import android.graphics.ColorSpace
import android.graphics.HardwareBufferRenderer
import android.graphics.RenderNode
import android.hardware.HardwareBuffer
import android.os.Build
import android.os.Process
import androidx.annotation.RequiresApi
import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import java.time.Duration
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.coroutines.coroutineContext
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal fun shouldUseStandaloneFrozenBitmap(
    isLayer0Frozen: Boolean,
    isRestingScale: Boolean,
    hasFrozenBitmap: Boolean,
    matchesCacheKey: Boolean,
    geometryOrEffectChanged: Boolean,
): Boolean = isLayer0Frozen && isRestingScale && hasFrozenBitmap && matchesCacheKey && !geometryOrEffectChanged

internal fun isStandaloneBackdropRestingScale(
    liveScaleX: Float,
    liveScaleY: Float,
): Boolean = liveScaleX.isFinite() && liveScaleY.isFinite() && abs(liveScaleX - 1f) <= 0.002f && abs(liveScaleY - 1f) <= 0.002f

internal class StandaloneFrozenBackdropState {
    private val cache = FrozenBackdropBitmapCache()
    internal var frozenBitmap: ImageBitmap? = null
        private set
    internal var contentGen: Long = 0L
        private set
    private var lastRestingScale: Boolean = false
    private var lastFullAlpha: Boolean = false
    private var lastEpoch: Long = Long.MIN_VALUE
    private var lastLayerW: Int = -1
    private var lastLayerH: Int = -1
    private var lastTlX: Int = Int.MIN_VALUE
    private var lastTlY: Int = Int.MIN_VALUE
    private var lastBrX: Int = Int.MIN_VALUE
    private var lastBrY: Int = Int.MIN_VALUE
    private var lastPrimaryEffect: RenderEffect? = null
    private var lastHalfEffect: RenderEffect? = null

    fun syncDrawAndResolveBitmap(
        sourceCoords: LayoutCoordinates,
        targetCoords: LayoutCoordinates,
        width: Float,
        height: Float,
        layerW: Int,
        layerH: Int,
        alpha: Float,
        primaryEffect: RenderEffect?,
        halfOverlayEffect: RenderEffect?,
        isLayer0Frozen: Boolean,
        layer0DrawEpoch: Long,
    ): ImageBitmap? {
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
        val resting = isStandaloneBackdropRestingScale(liveScaleX, liveScaleY)
        val tlX = if (topLeft.x.isFinite()) (topLeft.x * 4f).roundToInt() else Int.MIN_VALUE
        val tlY = if (topLeft.y.isFinite()) (topLeft.y * 4f).roundToInt() else Int.MIN_VALUE
        val brX = if (bottomRight.x.isFinite()) (bottomRight.x * 4f).roundToInt() else Int.MIN_VALUE
        val brY = if (bottomRight.y.isFinite()) (bottomRight.y * 4f).roundToInt() else Int.MIN_VALUE
        val changed = tlX != lastTlX || tlY != lastTlY || brX != lastBrX || brY != lastBrY ||
            layerW != lastLayerW || layerH != lastLayerH || layer0DrawEpoch != lastEpoch ||
            primaryEffect !== lastPrimaryEffect || halfOverlayEffect !== lastHalfEffect
        if (!isLayer0Frozen || !resting || changed) {
            invalidate()
            lastTlX = tlX; lastTlY = tlY; lastBrX = brX; lastBrY = brY
            lastLayerW = layerW; lastLayerH = layerH; lastEpoch = layer0DrawEpoch
            lastPrimaryEffect = primaryEffect; lastHalfEffect = halfOverlayEffect
        }
        lastRestingScale = resting
        lastFullAlpha = alpha >= 0.999f
        val bmp = frozenBitmap
        val matches = cache.hasValidSnapshotFor(layer0DrawEpoch, contentGen, IntSize(layerW, layerH))
        return if (shouldUseStandaloneFrozenBitmap(isLayer0Frozen, resting, bmp != null, matches, changed)) bmp else null
    }

    fun maybeCapture(
        scope: CoroutineScope,
        isAttached: Boolean,
        registeredInSharedStrip: Boolean,
        canSampleStandalone: Boolean,
        hasRecorded: Boolean,
        bakedLayer: GraphicsLayer?,
        rawSource: FreezableLayerBackdrop,
        layerW: Int,
        layerH: Int,
        density: Density,
        layoutDirection: LayoutDirection,
        isStillAttachedAndStandalone: () -> Boolean,
        onReady: () -> Unit,
    ) {
        if (!rawSource.isRecordingFrozen || registeredInSharedStrip || !canSampleStandalone || !lastRestingScale || !lastFullAlpha) {
            if (!rawSource.isRecordingFrozen) invalidate()
            return
        }
        val baked = bakedLayer?.takeIf { !it.isReleased } ?: return
        val epoch = rawSource.layer0DrawEpoch
        val gen = contentGen
        val size = IntSize(layerW, layerH)
        cache.requestCaptureIfNeeded(
            scope = scope, isAttached = isAttached, isLayer0Frozen = true, hasRecorded = hasRecorded,
            pendingFullRecord = false, pendingSlotRebake = false, bakedLayer = baked,
            epoch = epoch, slotGen = gen, size = size, density = density, layoutDirection = layoutDirection,
            isStillValid = {
                isStillAttachedAndStandalone() && rawSource.isRecordingFrozen && rawSource.layer0DrawEpoch == epoch &&
                    contentGen == gen && lastRestingScale && lastFullAlpha && lastLayerW == layerW && lastLayerH == layerH
            },
            onCaptured = { bitmap -> frozenBitmap = bitmap; onReady() },
        )
    }

    fun invalidate() {
        contentGen += 1L
        cache.invalidate { frozenBitmap = null }
    }

    fun release() {
        contentGen += 1L
        cache.release { frozenBitmap = null }
        lastRestingScale = false; lastFullAlpha = false; lastEpoch = Long.MIN_VALUE
        lastLayerW = -1; lastLayerH = -1; lastPrimaryEffect = null; lastHalfEffect = null
    }
}

internal fun shouldRequestFrozenBackdropBitmap(
    isAttached: Boolean,
    isLayer0Frozen: Boolean,
    hasRecorded: Boolean,
    pendingFullRecord: Boolean,
    pendingSlotRebake: Boolean,
    layerWidth: Int,
    layerHeight: Int,
    hasValidSnapshotForKey: Boolean,
    isCaptureInFlightForKey: Boolean,
): Boolean =
    isAttached &&
        isLayer0Frozen &&
        hasRecorded &&
        !pendingFullRecord &&
        !pendingSlotRebake &&
        layerWidth > 0 &&
        layerHeight > 0 &&
        !hasValidSnapshotForKey &&
        !isCaptureInFlightForKey

/**
 * One-shot asynchronous GPU `Bitmap.Config.HARDWARE` snapshot cache for a frozen post-effect
 * [GraphicsLayer] (`SharedBlurredBackdropNode.bakedBlurredLayer`).
 *
 * Once captured, dock capsules blit `drawImage(frozenBitmap)` instead of `drawLayer(bakedLayer)`,
 * detaching the frozen `Offscreen` layer graph from HWUI's active DisplayList so unrelated 24fps
 * `TextureView` updates elsewhere in Layer 0 cannot propagate dirty flags into the dock blur strip.
 */
internal suspend fun awaitSettledFramesForFrozenSnapshot(frames: Int = 2) {
    if (frames <= 0) return
    if (coroutineContext[MonotonicFrameClock] != null) repeat(frames) { withFrameNanos { } } else delay(frames * 17L)
}

internal fun runSafeApi34SnapshotTeardown(
    discardRootDisplayList: () -> Unit,
    detachRendererContentRoot: () -> Unit,
    closeRenderer: () -> Unit,
    closeBuffer: () -> Unit,
) {
    try { discardRootDisplayList() } catch (_: Throwable) {}
    try { detachRendererContentRoot() } catch (_: Throwable) {}
    try { closeRenderer() } catch (_: Throwable) {}
    try { closeBuffer() } catch (_: Throwable) {}
}

internal class FrozenBackdropBitmapCache {
    private var capturedEpoch: Long = Long.MIN_VALUE
    private var capturedSlotGen: Long = Long.MIN_VALUE
    private var capturedWidth: Int = 0
    private var capturedHeight: Int = 0
    private var hasCaptured: Boolean = false

    private var inFlightEpoch: Long = Long.MIN_VALUE
    private var inFlightSlotGen: Long = Long.MIN_VALUE
    private var inFlightWidth: Int = 0
    private var inFlightHeight: Int = 0
    private var captureJob: Job? = null

    private val canvasDrawScope = CanvasDrawScope()

    fun hasValidSnapshotFor(epoch: Long, slotGen: Long, size: IntSize): Boolean =
        hasCaptured &&
            capturedEpoch == epoch &&
            capturedSlotGen == slotGen &&
            capturedWidth == size.width &&
            capturedHeight == size.height

    private fun isCaptureInFlightFor(epoch: Long, slotGen: Long, size: IntSize): Boolean =
        captureJob?.isActive == true &&
            inFlightEpoch == epoch &&
            inFlightSlotGen == slotGen &&
            inFlightWidth == size.width &&
            inFlightHeight == size.height

    internal fun recordAttemptCompletion(epoch: Long, slotGen: Long, size: IntSize, isStillValid: Boolean): Boolean {
        if (!isStillValid) return false
        capturedEpoch = epoch; capturedSlotGen = slotGen; capturedWidth = size.width; capturedHeight = size.height; hasCaptured = true
        return true
    }

    fun requestCaptureIfNeeded(
        scope: CoroutineScope,
        isAttached: Boolean,
        isLayer0Frozen: Boolean,
        hasRecorded: Boolean,
        pendingFullRecord: Boolean,
        pendingSlotRebake: Boolean,
        bakedLayer: GraphicsLayer,
        epoch: Long,
        slotGen: Long,
        size: IntSize,
        density: Density,
        layoutDirection: LayoutDirection,
        isStillValid: () -> Boolean,
        onCaptured: (ImageBitmap) -> Unit,
    ) {
        if (
            !shouldRequestFrozenBackdropBitmap(
                isAttached, isLayer0Frozen, hasRecorded, pendingFullRecord, pendingSlotRebake,
                size.width, size.height, hasValidSnapshotFor(epoch, slotGen, size), isCaptureInFlightFor(epoch, slotGen, size),
            )
        ) {
            return
        }
        captureJob?.cancel()
        inFlightEpoch = epoch; inFlightSlotGen = slotGen; inFlightWidth = size.width; inFlightHeight = size.height
        captureJob = scope.launch {
            awaitSettledFramesForFrozenSnapshot(SETTLE_FRAMES_BEFORE_CAPTURE)
            if (!isStillValid()) return@launch
            val bitmap = captureMutex.withLock {
                if (!isStillValid()) return@withLock null
                try {
                    captureHardwareBitmap(bakedLayer, size.width, size.height, density, layoutDirection)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    null
                }
            }
            if (recordAttemptCompletion(epoch, slotGen, size, isStillValid()) && bitmap != null) onCaptured(bitmap)
        }
    }

    fun invalidate(onCleared: () -> Unit) {
        captureJob?.cancel(); captureJob = null
        inFlightEpoch = Long.MIN_VALUE; hasCaptured = false; capturedEpoch = Long.MIN_VALUE
        onCleared()
    }

    fun release(onCleared: () -> Unit) = invalidate(onCleared)

    private suspend fun captureHardwareBitmap(
        bakedLayer: GraphicsLayer,
        width: Int,
        height: Int,
        density: Density,
        layoutDirection: LayoutDirection,
    ): ImageBitmap? {
        if (bakedLayer.isReleased || width <= 0 || height <= 0) return null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            return captureWithApi34HardwareBuffer(bakedLayer, width, height, density, layoutDirection)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return try {
                bakedLayer.toImageBitmap()
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                null
            }
        }
        return null
    }

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private data class Api34SnapshotResources(
        val rootNode: RenderNode,
        val buffer: HardwareBuffer,
        val renderer: HardwareBufferRenderer,
    )

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun prepareApi34Resources(
        bakedLayer: GraphicsLayer,
        width: Int,
        height: Int,
        density: Density,
        layoutDirection: LayoutDirection,
    ): Api34SnapshotResources? {
        val rootNode = RenderNode("am-frozen-glass-snap").apply {
            setPosition(0, 0, width, height)
            setClipToBounds(true)
            setForceDarkAllowed(false)
        }
        val recorded = try {
            val canvas = rootNode.beginRecording(width, height)
            try {
                canvas.drawColor(AndroidColor.TRANSPARENT, AndroidBlendMode.CLEAR)
                canvasDrawScope.draw(
                    density = density,
                    layoutDirection = layoutDirection,
                    canvas = Canvas(canvas),
                    size = Size(width.toFloat(), height.toFloat()),
                ) {
                    drawLayer(bakedLayer)
                }
            } finally {
                rootNode.endRecording()
            }
            true
        } catch (_: Throwable) {
            rootNode.discardDisplayList()
            false
        }
        if (!recorded) return null
        val buffer = try {
            HardwareBuffer.create(
                width,
                height,
                HardwareBuffer.RGBA_8888,
                1,
                HardwareBuffer.USAGE_GPU_COLOR_OUTPUT or HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE,
            )
        } catch (_: Throwable) {
            rootNode.discardDisplayList()
            return null
        }
        val renderer = try {
            HardwareBufferRenderer(buffer).apply { setContentRoot(rootNode) }
        } catch (_: Throwable) {
            rootNode.discardDisplayList()
            if (!buffer.isClosed) buffer.close()
            return null
        }
        return Api34SnapshotResources(rootNode, buffer, renderer)
    }

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun detachAndCloseApi34Resources(res: Api34SnapshotResources) = runSafeApi34SnapshotTeardown(
        discardRootDisplayList = { res.rootNode.discardDisplayList() },
        detachRendererContentRoot = { if (!res.renderer.isClosed) res.renderer.setContentRoot(RenderNode("am-frozen-glass-detach")) },
        closeRenderer = { if (!res.renderer.isClosed) res.renderer.close() },
        closeBuffer = { if (!res.buffer.isClosed) res.buffer.close() },
    )

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun completeApi34SnapshotResult(
        result: HardwareBufferRenderer.RenderResult,
        res: Api34SnapshotResources,
        isCallerActive: Boolean,
    ): ImageBitmap? = try {
        val fence = result.fence
        try {
            if (result.status == HardwareBufferRenderer.RenderResult.SUCCESS && fence.isValid) {
                fence.await(Duration.ofMillis(FENCE_AWAIT_TIMEOUT_MS))
            }
        } finally {
            fence.close()
        }
        if (result.status == HardwareBufferRenderer.RenderResult.SUCCESS && isCallerActive && !res.buffer.isClosed) {
            Bitmap.wrapHardwareBuffer(res.buffer, ColorSpace.get(ColorSpace.Named.SRGB))?.asImageBitmap()
        } else null
    } catch (_: Throwable) {
        null
    } finally {
        detachAndCloseApi34Resources(res)
    }

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private suspend fun captureWithApi34HardwareBuffer(
        bakedLayer: GraphicsLayer,
        width: Int,
        height: Int,
        density: Density,
        layoutDirection: LayoutDirection,
    ): ImageBitmap? {
        val bgExecutor = sharedExecutor
        val res = prepareApi34Resources(bakedLayer, width, height, density, layoutDirection) ?: return null
        return suspendCancellableCoroutine { cont ->
            val submitted = try {
                res.renderer
                    .obtainRenderRequest()
                    .setColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
                    .draw(bgExecutor) { result ->
                        val image = completeApi34SnapshotResult(result, res, cont.isActive)
                        if (cont.isActive) cont.resume(image)
                    }
                true
            } catch (ce: CancellationException) {
                detachAndCloseApi34Resources(res)
                throw ce
            } catch (_: Throwable) {
                false
            }
            if (!submitted) {
                detachAndCloseApi34Resources(res)
                if (cont.isActive) cont.resume(null)
            }
        }
    }

    internal companion object {
        private const val FENCE_AWAIT_TIMEOUT_MS: Long = 250L
        internal const val SETTLE_FRAMES_BEFORE_CAPTURE: Int = 2
        internal val captureMutex: Mutex = Mutex()
        private val sharedExecutor: ExecutorService by lazy {
            Executors.newSingleThreadExecutor { runnable ->
                Thread({ Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND); runnable.run() }, "am-frozen-glass-snap").apply { isDaemon = true }
            }
        }
    }
}
