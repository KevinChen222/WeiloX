package com.amplayer.navidrome.core.liquidglass.optics

import android.graphics.Bitmap
import android.graphics.BlendMode as AndroidBlendMode
import android.graphics.Color as AndroidColor
import android.graphics.ColorSpace
import android.graphics.HardwareBufferRenderer
import android.graphics.HardwareRenderer
import android.graphics.PixelFormat
import android.graphics.RenderNode
import android.hardware.HardwareBuffer
import android.media.ImageReader
import android.os.Build
import android.os.Process
import androidx.annotation.RequiresApi
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import java.time.Duration
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * Reused asynchronous hardware luminance probe replacing Compose's `GraphicsLayer.toImageBitmap()`.
 *
 * - **API 34+ (Android 14–17)**: renders directly into a single reused `24x8` [HardwareBuffer] via
 *   [HardwareBufferRenderer] (zero `ImageReader`, zero `BufferQueue`/`ConsumerBase`, zero
 *   `abandonLocked` errors, zero main-thread GPU stall).
 * - **API 33 (Android 13)**: reuses a single persistent [HardwareRenderer] + [ImageReader] on a
 *   background worker with strict producer-before-consumer teardown on disposal.
 */
internal class BackdropLayerProbeRenderer(
    private val width: Int,
    private val height: Int,
) {
    private val executorLock = Any()
    private var released: Boolean = false
    private var executor: ExecutorService? = null
    private val canvasDrawScope = CanvasDrawScope()
    private val pixelBuffer = IntArray(width * height)

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private class Api34ProbeResource(width: Int, height: Int) {
        val buffer: HardwareBuffer = HardwareBuffer.create(
            width,
            height,
            HardwareBuffer.RGBA_8888,
            1,
            HardwareBuffer.USAGE_GPU_COLOR_OUTPUT or HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE,
        )
        val renderer: HardwareBufferRenderer = HardwareBufferRenderer(buffer)
        val rootNode: RenderNode = RenderNode("am-dock-luma-probe").apply {
            setPosition(0, 0, width, height)
            setClipToBounds(true)
            setForceDarkAllowed(false)
        }

        init {
            renderer.setContentRoot(rootNode)
        }
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private class Api33ProbeResource(width: Int, height: Int) {
        val reader: ImageReader = ImageReader.newInstance(
            width,
            height,
            PixelFormat.RGBA_8888,
            2,
            HardwareBuffer.USAGE_GPU_COLOR_OUTPUT or HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE,
        )
        val renderer: HardwareRenderer = HardwareRenderer().apply {
            setName("am-dock-luma-probe")
            setOpaque(false)
            setSurface(reader.surface)
        }
        val rootNode: RenderNode = RenderNode("am-dock-luma-probe").apply {
            setPosition(0, 0, width, height)
            setClipToBounds(true)
            setForceDarkAllowed(false)
        }

        init {
            renderer.setContentRoot(rootNode)
        }
    }

    private val api34Lifecycle: BackdropHardwareProbeLifecycle<Api34ProbeResource>? =
        if (selectBackdropHardwareProbeBackend(Build.VERSION.SDK_INT) == BackdropHardwareProbeBackend.HARDWARE_BUFFER_RENDERER) {
            BackdropHardwareProbeLifecycle(
                createResource = { Api34ProbeResource(width, height) },
                destroyProducer = { res ->
                    if (!res.renderer.isClosed) res.renderer.close()
                    res.rootNode.discardDisplayList()
                },
                closeConsumer = { res ->
                    if (!res.buffer.isClosed) res.buffer.close()
                },
                onAllDrainedAfterRelease = ::shutdownExecutorSafely,
            )
        } else {
            null
        }

    private val api33Lifecycle: BackdropHardwareProbeLifecycle<Api33ProbeResource>? =
        if (selectBackdropHardwareProbeBackend(Build.VERSION.SDK_INT) == BackdropHardwareProbeBackend.PERSISTENT_IMAGE_READER) {
            BackdropHardwareProbeLifecycle(
                createResource = { Api33ProbeResource(width, height) },
                destroyProducer = { res ->
                    try { res.renderer.stop() } catch (_: Throwable) {}
                    try { res.renderer.setSurface(null) } catch (_: Throwable) {}
                    res.renderer.destroy()
                    res.rootNode.discardDisplayList()
                },
                closeConsumer = { res ->
                    drainImageReader(res.reader)
                    res.reader.close()
                },
                onAllDrainedAfterRelease = ::shutdownExecutorSafely,
            )
        } else {
            null
        }

    private fun ensureExecutor(): ExecutorService? = synchronized(executorLock) {
        if (released) return null
        executor ?: Executors.newSingleThreadExecutor { runnable ->
            Thread(
                {
                    Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
                    runnable.run()
                },
                "am-dock-luma-hw",
            ).apply { isDaemon = true }
        }.also { executor = it }
    }

    private fun shutdownExecutorSafely() {
        val toShutdown = synchronized(executorLock) { executor.also { executor = null } }
        toShutdown?.shutdown()
    }

    suspend fun sampleBackdropRect(
        sourceLayer: GraphicsLayer,
        rootRect: Rect,
        density: Density,
        layoutDirection: LayoutDirection,
        sampleRegions: List<BackdropSampleRegion>,
        surfaceVeil: BackdropSurfaceVeil,
        config: BackdropLuminanceConfig,
    ): BackdropLuminanceSample? = when (selectBackdropHardwareProbeBackend(Build.VERSION.SDK_INT)) {
        BackdropHardwareProbeBackend.HARDWARE_BUFFER_RENDERER ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                sampleWithApi34Renderer(sourceLayer, rootRect, density, layoutDirection, sampleRegions, surfaceVeil, config)
            } else {
                null
            }
        BackdropHardwareProbeBackend.PERSISTENT_IMAGE_READER ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                sampleWithApi33Renderer(sourceLayer, rootRect, density, layoutDirection, sampleRegions, surfaceVeil, config)
            } else {
                null
            }
        BackdropHardwareProbeBackend.NONE -> null
    }

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private suspend fun sampleWithApi34Renderer(
        sourceLayer: GraphicsLayer,
        rootRect: Rect,
        density: Density,
        layoutDirection: LayoutDirection,
        sampleRegions: List<BackdropSampleRegion>,
        surfaceVeil: BackdropSurfaceVeil,
        config: BackdropLuminanceConfig,
    ): BackdropLuminanceSample? {
        val lifecycle = api34Lifecycle ?: return null
        val bgExecutor = ensureExecutor() ?: return null
        val lease = try {
            lifecycle.tryAcquire()
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            null
        } ?: return null

        if (!recordScaledBackdropIntoNode(lease.resource.rootNode, sourceLayer, rootRect, density, layoutDirection)) {
            lease.complete()
            return null
        }

        return suspendCancellableCoroutine { cont ->
            val submitted = try {
                lease.resource.renderer
                    .obtainRenderRequest()
                    .setColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
                    .draw(bgExecutor) { result ->
                        val sample = completeApi34RenderResult(
                            result = result,
                            lifecycle = lifecycle,
                            lease = lease,
                            isCallerActive = cont.isActive,
                            sampleRegions = sampleRegions,
                            surfaceVeil = surfaceVeil,
                            config = config,
                        )
                        if (cont.isActive) cont.resume(sample)
                    }
                true
            } catch (ce: CancellationException) {
                lease.complete()
                throw ce
            } catch (_: Throwable) {
                false
            }
            if (!submitted) {
                lease.complete()
                if (cont.isActive) cont.resume(null)
            }
        }
    }

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun completeApi34RenderResult(
        result: HardwareBufferRenderer.RenderResult,
        lifecycle: BackdropHardwareProbeLifecycle<Api34ProbeResource>,
        lease: BackdropHardwareProbeLifecycle.Lease<Api34ProbeResource>,
        isCallerActive: Boolean,
        sampleRegions: List<BackdropSampleRegion>,
        surfaceVeil: BackdropSurfaceVeil,
        config: BackdropLuminanceConfig,
    ): BackdropLuminanceSample? = try {
        val fence = result.fence
        try {
            if (result.status == HardwareBufferRenderer.RenderResult.SUCCESS && fence.isValid) {
                fence.await(Duration.ofMillis(FENCE_AWAIT_TIMEOUT_MS))
            }
        } finally {
            fence.close()
        }
        if (
            result.status == HardwareBufferRenderer.RenderResult.SUCCESS &&
            isCallerActive &&
            lifecycle.isLeaseActive(lease) &&
            !lease.resource.buffer.isClosed
        ) {
            readHardwareBufferSample(lease.resource.buffer, sampleRegions, surfaceVeil, config)
        } else {
            null
        }
    } catch (_: Throwable) {
        null
    } finally {
        lease.complete()
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private suspend fun sampleWithApi33Renderer(
        sourceLayer: GraphicsLayer,
        rootRect: Rect,
        density: Density,
        layoutDirection: LayoutDirection,
        sampleRegions: List<BackdropSampleRegion>,
        surfaceVeil: BackdropSurfaceVeil,
        config: BackdropLuminanceConfig,
    ): BackdropLuminanceSample? {
        val lifecycle = api33Lifecycle ?: return null
        val bgExecutor = ensureExecutor() ?: return null
        val lease = try {
            lifecycle.tryAcquire()
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            null
        } ?: return null

        if (!recordScaledBackdropIntoNode(lease.resource.rootNode, sourceLayer, rootRect, density, layoutDirection)) {
            lease.complete()
            return null
        }

        return suspendCancellableCoroutine { cont ->
            val submitted = try {
                bgExecutor.execute {
                    val sample = executeApi33RenderAndRead(
                        lifecycle = lifecycle,
                        lease = lease,
                        isCallerActive = cont.isActive,
                        sampleRegions = sampleRegions,
                        surfaceVeil = surfaceVeil,
                        config = config,
                    )
                    if (cont.isActive) cont.resume(sample)
                }
                true
            } catch (ce: CancellationException) {
                lease.complete()
                throw ce
            } catch (_: Throwable) {
                false
            }
            if (!submitted) {
                lease.complete()
                if (cont.isActive) cont.resume(null)
            }
        }
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun executeApi33RenderAndRead(
        lifecycle: BackdropHardwareProbeLifecycle<Api33ProbeResource>,
        lease: BackdropHardwareProbeLifecycle.Lease<Api33ProbeResource>,
        isCallerActive: Boolean,
        sampleRegions: List<BackdropSampleRegion>,
        surfaceVeil: BackdropSurfaceVeil,
        config: BackdropLuminanceConfig,
    ): BackdropLuminanceSample? = try {
        if (!isCallerActive || !lifecycle.isLeaseActive(lease)) {
            null
        } else {
            val res = lease.resource
            res.renderer.createRenderRequest().setWaitForPresent(true).syncAndDraw()
            val image = res.reader.acquireLatestImage()
            if (image == null) {
                null
            } else {
                try {
                    val buffer = if (lifecycle.isLeaseActive(lease)) image.hardwareBuffer else null
                    if (buffer == null) {
                        null
                    } else {
                        try {
                            readHardwareBufferSample(buffer, sampleRegions, surfaceVeil, config)
                        } finally {
                            buffer.close()
                        }
                    }
                } finally {
                    image.close()
                }
            }
        }
    } catch (_: Throwable) {
        null
    } finally {
        lease.complete()
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun recordScaledBackdropIntoNode(
        rootNode: RenderNode,
        sourceLayer: GraphicsLayer,
        rootRect: Rect,
        density: Density,
        layoutDirection: LayoutDirection,
    ): Boolean {
        val sampleWidth = rootRect.width.coerceAtLeast(8f)
        val sampleHeight = rootRect.height.coerceAtLeast(8f)
        return try {
            val recordingCanvas = rootNode.beginRecording(width, height)
            try {
                recordingCanvas.drawColor(AndroidColor.TRANSPARENT, AndroidBlendMode.CLEAR)
                canvasDrawScope.draw(
                    density = density,
                    layoutDirection = layoutDirection,
                    canvas = Canvas(recordingCanvas),
                    size = Size(width.toFloat(), height.toFloat()),
                ) {
                    scale(
                        scaleX = width.toFloat() / sampleWidth,
                        scaleY = height.toFloat() / sampleHeight,
                        pivot = Offset.Zero,
                    ) {
                        translate(left = -rootRect.left, top = -rootRect.top) {
                            drawLayer(sourceLayer)
                        }
                    }
                }
            } finally {
                rootNode.endRecording()
            }
            true
        } catch (_: Throwable) {
            false
        }
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun readHardwareBufferSample(
        buffer: HardwareBuffer,
        sampleRegions: List<BackdropSampleRegion>,
        surfaceVeil: BackdropSurfaceVeil,
        config: BackdropLuminanceConfig,
    ): BackdropLuminanceSample? {
        val hwBitmap = Bitmap.wrapHardwareBuffer(buffer, ColorSpace.get(ColorSpace.Named.SRGB))
            ?: return null
        val swBitmap = try {
            hwBitmap.copy(Bitmap.Config.ARGB_8888, false)
        } finally {
            hwBitmap.recycle()
        } ?: return null
        return try {
            if (swBitmap.width == width && swBitmap.height == height) {
                swBitmap.getPixels(pixelBuffer, 0, width, 0, 0, width, height)
                analyzeBackdropPixels(
                    argbPixels = pixelBuffer,
                    width = width,
                    height = height,
                    sampleRegions = sampleRegions,
                    surfaceVeil = surfaceVeil,
                    config = config,
                )
            } else {
                null
            }
        } finally {
            swBitmap.recycle()
        }
    }

    private fun drainImageReader(reader: ImageReader) {
        while (true) {
            val img = try { reader.acquireNextImage() } catch (_: Throwable) { null } ?: break
            try { img.close() } catch (_: Throwable) {}
        }
    }

    fun release() {
        synchronized(executorLock) {
            if (released) return
            released = true
        }
        val activeApi34 = api34Lifecycle
        val activeApi33 = api33Lifecycle
        when {
            activeApi34 != null -> activeApi34.release()
            activeApi33 != null -> activeApi33.release()
            else -> shutdownExecutorSafely()
        }
    }

    private companion object {
        private const val FENCE_AWAIT_TIMEOUT_MS: Long = 250L
    }
}
