// Copyright 2026, mochi-compose contributors
// SPDX-License-Identifier: Apache-2.0

package ui.feice.mochi.effect.content

import android.graphics.BlendMode
import android.graphics.Color
import android.graphics.ColorSpace
import android.graphics.HardwareBufferRenderer
import android.graphics.HardwareRenderer
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.Shader
import android.hardware.HardwareBuffer
import android.media.ImageReader
import android.os.Build
import android.os.Looper
import android.os.MessageQueue
import androidx.annotation.RequiresApi
import java.time.Duration
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import ui.feice.mochi.effect.glass.GlassScroll

/**
 * 启动后在主线程空闲且无滚动时，拆散预热代表性的 Skia 高斯核桶（见 [mochiCachedBlur] / [mochiBlur]）。
 *
 * 渲染线程第一次用到某个核宽桶时要现编着色器程序，编译要几毫秒到十几毫秒；去重后仅预热 7 个代表性半径，
 * 每次之间间隔 120ms 并通过主线程 `IdleHandler` 等待空闲期逐个提交 1 次 64×64 小绘制，
 * 绝不在冷启动或用户刚进入首页滑动时连续锁死 RenderThread。
 */
@RequiresApi(31)
internal object MochiBlurWarmup {
    private val started = AtomicBoolean(false)

    // 覆盖 Skia 高斯卷积核宽分桶的代表性半径（同时涵盖降采样 lowRadius 1..6.5 与大半径降采样桶）
    private val RepresentativeRadii = floatArrayOf(1.0f, 2.25f, 4.0f, 6.5f, 11.5f, 18.0f, 28.0f)

    private const val InitialDelayMs = 1_000L
    private const val StepIntervalMs = 120L
    private const val ScrollWaitMs = 150L
    private const val IdleWaitTimeoutMs = 2_000L

    suspend fun run() {
        if (!started.compareAndSet(false, true)) return
        try {
            delay(InitialDelayMs)
            waitUntilIdleAndNotScrolling()
            val size = 64
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                runWithHardwareBufferRenderer(size)
            } else {
                runWithHardwareRenderer(size)
            }
        } catch (e: CancellationException) {
            started.set(false)
            throw e
        } catch (_: Throwable) {
            // 预热失败不影响任何功能，只是第一次过渡可能多编一次着色器
        }
    }

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private suspend fun runWithHardwareBufferRenderer(size: Int) {
        val buffer = HardwareBuffer.create(
            size,
            size,
            HardwareBuffer.RGBA_8888,
            1,
            HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE or HardwareBuffer.USAGE_GPU_COLOR_OUTPUT,
        )
        val renderer = HardwareBufferRenderer(buffer)
        val root = RenderNode("mochi-blur-warmup").apply { setPosition(0, 0, size, size) }
        val content = RenderNode("mochi-blur-warmup-content").apply { setPosition(0, 0, size, size) }
        val paint = Paint().apply { color = Color.BLACK }
        val srgb = ColorSpace.get(ColorSpace.Named.SRGB)
        try {
            renderer.setContentRoot(root)
            for (i in RepresentativeRadii.indices) {
                if (i > 0) {
                    delay(StepIntervalMs)
                    waitUntilIdleAndNotScrolling()
                }
                recordBlurStep(root, content, paint, size, RepresentativeRadii[i])
                val pendingResult = AtomicReference<HardwareBufferRenderer.RenderResult?>(null)
                try {
                    withTimeoutOrNull(300L) {
                        suspendCancellableCoroutine<HardwareBufferRenderer.RenderResult> { cont ->
                            val completed = AtomicBoolean(false)
                            renderer.obtainRenderRequest()
                                .setColorSpace(srgb)
                                .draw({ it.run() }) { result ->
                                    if (completed.compareAndSet(false, true) && cont.isActive) {
                                        pendingResult.set(result)
                                        cont.resume(result)
                                    } else {
                                        closeFenceQuietly(result)
                                    }
                                }
                        }
                    }
                    pendingResult.getAndSet(null)?.let(::awaitAndCloseWarmupFence)
                } finally {
                    pendingResult.getAndSet(null)?.let(::closeFenceQuietly)
                }
            }
        } finally {
            closeApi34Resources(renderer, buffer, root, content)
        }
    }

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun awaitAndCloseWarmupFence(result: HardwareBufferRenderer.RenderResult) {
        val fence = result.fence
        try {
            if (result.status == HardwareBufferRenderer.RenderResult.SUCCESS && fence.isValid) {
                fence.await(Duration.ofMillis(250L))
            }
        } catch (_: Throwable) {
        } finally {
            try {
                fence.close()
            } catch (_: Throwable) {
            }
        }
    }

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun closeFenceQuietly(result: HardwareBufferRenderer.RenderResult) {
        try {
            result.fence.close()
        } catch (_: Throwable) {
        }
    }

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun closeApi34Resources(
        renderer: HardwareBufferRenderer,
        buffer: HardwareBuffer,
        root: RenderNode,
        content: RenderNode,
    ) {
        try {
            if (!renderer.isClosed) renderer.close()
        } catch (_: Throwable) {
        }
        root.discardDisplayList()
        content.discardDisplayList()
        try {
            if (!buffer.isClosed) buffer.close()
        } catch (_: Throwable) {
        }
    }

    private suspend fun runWithHardwareRenderer(size: Int) {
        val reader = ImageReader.newInstance(
            size,
            size,
            PixelFormat.RGBA_8888,
            3,
            HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE or HardwareBuffer.USAGE_GPU_COLOR_OUTPUT,
        )
        val renderer = HardwareRenderer()
        val root = RenderNode("mochi-blur-warmup").apply { setPosition(0, 0, size, size) }
        val content = RenderNode("mochi-blur-warmup-content").apply { setPosition(0, 0, size, size) }
        val paint = Paint().apply { color = Color.BLACK }
        try {
            renderer.setSurface(reader.surface)
            renderer.setContentRoot(root)
            for (i in RepresentativeRadii.indices) {
                if (i > 0) {
                    delay(StepIntervalMs)
                    waitUntilIdleAndNotScrolling()
                }
                recordBlurStep(root, content, paint, size, RepresentativeRadii[i])
                renderer.createRenderRequest().setWaitForPresent(true).syncAndDraw()
                reader.acquireLatestImage()?.close()
            }
            reader.acquireLatestImage()?.close()
        } finally {
            closeApi33Resources(renderer, reader, root, content)
        }
    }

    private fun closeApi33Resources(
        renderer: HardwareRenderer,
        reader: ImageReader,
        root: RenderNode,
        content: RenderNode,
    ) {
        try {
            renderer.stop()
        } catch (_: Throwable) {
        }
        try {
            renderer.setSurface(null)
        } catch (_: Throwable) {
        }
        try {
            renderer.destroy()
        } catch (_: Throwable) {
        }
        root.discardDisplayList()
        content.discardDisplayList()
        try {
            while (true) {
                val img = reader.acquireNextImage() ?: break
                img.close()
            }
        } catch (_: Throwable) {
        }
        try {
            reader.close()
        } catch (_: Throwable) {
        }
    }

    private fun recordBlurStep(
        root: RenderNode,
        content: RenderNode,
        paint: Paint,
        size: Int,
        radius: Float,
    ) {
        content.setRenderEffect(RenderEffect.createBlurEffect(radius, radius, Shader.TileMode.DECAL))
        content.beginRecording().apply { drawCircle(size / 2f, size / 2f, size / 4f, paint) }
        content.endRecording()
        root.beginRecording().apply {
            drawColor(Color.TRANSPARENT, BlendMode.CLEAR)
            drawRenderNode(content)
        }
        root.endRecording()
    }

    private suspend fun waitUntilIdleAndNotScrolling() {
        while (true) {
            while (GlassScroll.active) {
                delay(ScrollWaitMs)
            }
            withTimeoutOrNull(IdleWaitTimeoutMs) {
                awaitMainThreadIdle()
            }
            if (!GlassScroll.active) return
            delay(ScrollWaitMs)
        }
    }

    private suspend fun awaitMainThreadIdle() {
        val mainLooper = try {
            Looper.getMainLooper()
        } catch (_: Throwable) {
            null
        } ?: return
        val queue = mainLooper.queue
        suspendCancellableCoroutine<Unit> { cont ->
            val resumed = AtomicBoolean(false)
            val handler = MessageQueue.IdleHandler {
                if (resumed.compareAndSet(false, true) && cont.isActive) {
                    cont.resume(Unit)
                }
                false
            }
            queue.addIdleHandler(handler)
            cont.invokeOnCancellation {
                queue.removeIdleHandler(handler)
            }
        }
    }
}
