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
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import java.time.Duration
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine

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

    private val executorLock = Any()
    private var released: Boolean = false
    private var executor: ExecutorService? = null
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
        capturedEpoch = epoch
        capturedSlotGen = slotGen
        capturedWidth = size.width
        capturedHeight = size.height
        hasCaptured = true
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
                isAttached = isAttached,
                isLayer0Frozen = isLayer0Frozen,
                hasRecorded = hasRecorded,
                pendingFullRecord = pendingFullRecord,
                pendingSlotRebake = pendingSlotRebake,
                layerWidth = size.width,
                layerHeight = size.height,
                hasValidSnapshotForKey = hasValidSnapshotFor(epoch, slotGen, size),
                isCaptureInFlightForKey = isCaptureInFlightFor(epoch, slotGen, size),
            )
        ) {
            return
        }
        captureJob?.cancel()
        inFlightEpoch = epoch
        inFlightSlotGen = slotGen
        inFlightWidth = size.width
        inFlightHeight = size.height
        captureJob = scope.launch(Dispatchers.Main.immediate) {
            val bitmap = try {
                captureHardwareBitmap(bakedLayer, size.width, size.height, density, layoutDirection)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                null
            }
            if (recordAttemptCompletion(epoch, slotGen, size, isStillValid()) && bitmap != null) {
                onCaptured(bitmap)
            }
        }
    }

    fun invalidate(onCleared: () -> Unit) {
        captureJob?.cancel()
        captureJob = null
        inFlightEpoch = Long.MIN_VALUE
        hasCaptured = false
        capturedEpoch = Long.MIN_VALUE
        onCleared()
    }

    fun release(onCleared: () -> Unit) {
        invalidate(onCleared)
        val toShutdown = synchronized(executorLock) {
            released = true
            executor.also { executor = null }
        }
        toShutdown?.shutdown()
    }

    private fun ensureExecutor(): ExecutorService? = synchronized(executorLock) {
        if (released) return null
        executor ?: Executors.newSingleThreadExecutor { runnable ->
            Thread(
                {
                    Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
                    runnable.run()
                },
                "am-frozen-glass-snap",
            ).apply { isDaemon = true }
        }.also { executor = it }
    }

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
        } else {
            null
        }
    } catch (_: Throwable) {
        null
    } finally {
        if (!res.renderer.isClosed) res.renderer.close()
        res.rootNode.discardDisplayList()
        if (!res.buffer.isClosed) res.buffer.close()
    }

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private suspend fun captureWithApi34HardwareBuffer(
        bakedLayer: GraphicsLayer,
        width: Int,
        height: Int,
        density: Density,
        layoutDirection: LayoutDirection,
    ): ImageBitmap? {
        val bgExecutor = ensureExecutor() ?: return null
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
                if (!res.renderer.isClosed) res.renderer.close()
                res.rootNode.discardDisplayList()
                if (!res.buffer.isClosed) res.buffer.close()
                throw ce
            } catch (_: Throwable) {
                false
            }
            if (!submitted) {
                if (!res.renderer.isClosed) res.renderer.close()
                res.rootNode.discardDisplayList()
                if (!res.buffer.isClosed) res.buffer.close()
                if (cont.isActive) cont.resume(null)
            }
        }
    }

    private companion object {
        private const val FENCE_AWAIT_TIMEOUT_MS: Long = 250L
    }
}
