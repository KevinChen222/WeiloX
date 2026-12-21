package com.amplayer.navidrome.core.liquidglass.optics

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.Rect as AndroidRect
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.view.PixelCopy
import android.view.Window
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

/**
 * Tracks exclusive occupancy of a reusable `PixelCopy` destination bitmap across cancellable
 * coroutines, asynchronous `PixelCopy` callbacks, and `release()` lifecycle teardown.
 *
 * - An in-flight bitmap lease is never handed to another request and never recycled while in-flight.
 * - If a new sample starts while a prior request is still in-flight (e.g. after coroutine
 *   cancellation), a fresh bitmap is allocated and the superseded bitmap is recycled once its late
 *   callback finishes.
 * - `release()` recycles any idle pooled bitmap immediately and defers recycling in-flight leases
 *   until their callbacks (or synchronous submission failures) complete.
 */
internal class PixelCopyBitmapLeasePool<B : Any>(
    private val createBitmap: () -> B,
    private val isRecycled: (B) -> Boolean,
    private val recycleBitmap: (B) -> Unit,
    private val onAllDrainedAfterRelease: () -> Unit = {},
) {
    internal class Lease<B : Any> internal constructor(
        val bitmap: B,
        private val pool: PixelCopyBitmapLeasePool<B>,
    ) {
        private var finished = false

        internal fun markFinishedLocked(): Boolean {
            if (finished) return false
            finished = true
            return true
        }

        fun complete() {
            pool.completeLease(this)
        }
    }

    private val lock = Any()
    private var released = false
    private var idleBitmap: B? = null
    private val activeLeases = LinkedHashSet<Lease<B>>()

    fun acquire(): Lease<B>? = synchronized(lock) {
        if (released) return null
        val candidate = idleBitmap?.also { idleBitmap = null }?.takeUnless(isRecycled)
            ?: createBitmap()
        val lease = Lease(candidate, this)
        activeLeases.add(lease)
        lease
    }

    fun <R> withBitmapIfValid(lease: Lease<B>, block: (B) -> R): R? = synchronized(lock) {
        if (released || !activeLeases.contains(lease) || isRecycled(lease.bitmap)) {
            return null
        }
        block(lease.bitmap)
    }

    private fun completeLease(lease: Lease<B>) {
        var bitmapToRecycle: B? = null
        var notifyDrained = false
        synchronized(lock) {
            if (!lease.markFinishedLocked()) return
            activeLeases.remove(lease)
            val bmp = lease.bitmap
            if (!isRecycled(bmp)) {
                if (released || idleBitmap != null || activeLeases.isNotEmpty()) {
                    bitmapToRecycle = bmp
                } else {
                    idleBitmap = bmp
                }
            }
            if (released && activeLeases.isEmpty()) {
                notifyDrained = true
            }
        }
        bitmapToRecycle?.let { bmp ->
            if (!isRecycled(bmp)) {
                recycleBitmap(bmp)
            }
        }
        if (notifyDrained) {
            onAllDrainedAfterRelease()
        }
    }

    fun release() {
        var bitmapToRecycle: B? = null
        var notifyDrained = false
        synchronized(lock) {
            if (released) return
            released = true
            bitmapToRecycle = idleBitmap
            idleBitmap = null
            if (activeLeases.isEmpty()) {
                notifyDrained = true
            }
        }
        bitmapToRecycle?.let { bmp ->
            if (!isRecycled(bmp)) {
                recycleBitmap(bmp)
            }
        }
        if (notifyDrained) {
            onAllDrainedAfterRelease()
        }
    }

    internal fun activeLeaseCount(): Int = synchronized(lock) { activeLeases.size }

    internal fun hasIdleBitmap(): Boolean = synchronized(lock) { idleBitmap != null }
}

/**
 * Pre-allocated reusable `PixelCopy` bitmap & background `HandlerThread` so fallback sampling
 * never allocates per frame and never blocks the 120Hz UI thread.
 */
internal class PixelCopyProbeResources(
    private val width: Int,
    private val height: Int,
) {
    private val threadLock = Any()
    private var released = false
    private var thread: HandlerThread? = null
    private var handler: Handler? = null

    private val bitmapPool = PixelCopyBitmapLeasePool(
        createBitmap = { Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888) },
        isRecycled = { it.isRecycled },
        recycleBitmap = { it.recycle() },
        onAllDrainedAfterRelease = ::quitHandlerThreadSafely,
    )

    private fun ensureHandler(): Handler? = synchronized(threadLock) {
        if (released) return null
        handler ?: HandlerThread(
            "am-dock-luma",
            Process.THREAD_PRIORITY_BACKGROUND,
        ).let { ht ->
            ht.start()
            thread = ht
            Handler(ht.looper).also { handler = it }
        }
    }

    private fun quitHandlerThreadSafely() {
        synchronized(threadLock) {
            thread?.quitSafely()
            thread = null
            handler = null
        }
    }

    suspend fun sampleWindowRect(
        window: Window,
        srcRect: AndroidRect,
        sampleRegions: List<BackdropSampleRegion>,
        surfaceVeil: BackdropSurfaceVeil,
        config: BackdropLuminanceConfig,
    ): BackdropLuminanceSample? {
        val bgHandler = ensureHandler() ?: return null
        val lease = bitmapPool.acquire() ?: return null
        val copiedPixels = suspendCancellableCoroutine<IntArray?> { cont ->
            val started = try {
                PixelCopy.request(
                    window,
                    srcRect,
                    lease.bitmap,
                    { resultCode ->
                        val pixels = try {
                            if (resultCode == PixelCopy.SUCCESS && cont.isActive) {
                                bitmapPool.withBitmapIfValid(lease) { bmp ->
                                    IntArray(width * height).also { buf ->
                                        bmp.getPixels(buf, 0, width, 0, 0, width, height)
                                    }
                                }
                            } else {
                                null
                            }
                        } finally {
                            lease.complete()
                        }
                        if (cont.isActive) {
                            cont.resume(pixels)
                        }
                    },
                    bgHandler,
                )
                true
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                false
            }
            if (!started) {
                lease.complete()
                if (cont.isActive) {
                    cont.resume(null)
                }
            }
        }
        val pixels = copiedPixels ?: return null
        return withContext(Dispatchers.Default) {
            analyzeBackdropPixels(
                argbPixels = pixels,
                width = width,
                height = height,
                sampleRegions = sampleRegions,
                surfaceVeil = surfaceVeil,
                config = config,
            )
        }
    }

    fun release() {
        synchronized(threadLock) {
            if (released) return
            released = true
        }
        bitmapPool.release()
    }
}

internal tailrec fun Context.findHostWindow(): Window? = when (this) {
    is Activity -> window
    is ContextWrapper -> baseContext?.findHostWindow()
    else -> null
}
