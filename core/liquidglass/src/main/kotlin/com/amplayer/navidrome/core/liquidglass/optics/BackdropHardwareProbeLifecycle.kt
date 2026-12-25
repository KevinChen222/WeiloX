package com.amplayer.navidrome.core.liquidglass.optics

import android.os.Build

internal enum class BackdropHardwareProbeBackend {
    HARDWARE_BUFFER_RENDERER,
    PERSISTENT_IMAGE_READER,
    NONE,
}

internal fun selectBackdropHardwareProbeBackend(sdkInt: Int): BackdropHardwareProbeBackend = when {
    sdkInt >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> BackdropHardwareProbeBackend.HARDWARE_BUFFER_RENDERER
    sdkInt >= Build.VERSION_CODES.TIRAMISU -> BackdropHardwareProbeBackend.PERSISTENT_IMAGE_READER
    else -> BackdropHardwareProbeBackend.NONE
}

/**
 * Single-flight lifecycle coordinator for a persistent offscreen hardware luminance probe.
 *
 * Enforces three hard invariants across rapid tab/route switches, coroutine cancellation, and
 * composition disposal:
 * 1. At most one capture occupies the shared offscreen resource at a time (no concurrent writes).
 * 2. `release()` never closes a buffer or `ImageReader` while an async GPU render is in flight;
 *    teardown is deferred until the active lease finishes.
 * 3. Teardown always stops/detaches/destroys the producer BEFORE closing the consumer, runs at
 *    most once even under concurrent completion + repeated `release()`, and shuts down background
 *    workers only after the resource is fully drained.
 */
internal class BackdropHardwareProbeLifecycle<R : Any>(
    private val createResource: () -> R,
    private val destroyProducer: (R) -> Unit,
    private val closeConsumer: (R) -> Unit,
    private val onAllDrainedAfterRelease: () -> Unit = {},
) {
    internal class Lease<R : Any> internal constructor(
        val resource: R,
        private val lifecycle: BackdropHardwareProbeLifecycle<R>,
    ) {
        private var finished: Boolean = false

        internal fun markFinishedLocked(): Boolean {
            if (finished) return false
            finished = true
            return true
        }

        fun complete() {
            lifecycle.completeLease(this)
        }
    }

    private val lock = Any()
    private var released: Boolean = false
    private var inFlight: Boolean = false
    private var resource: R? = null
    private var activeLease: Lease<R>? = null
    private var drainedNotified: Boolean = false

    fun tryAcquire(): Lease<R>? {
        val existing: R?
        synchronized(lock) {
            if (released || inFlight) return null
            inFlight = true
            existing = resource
        }
        val resolved = existing ?: try {
            createResource()
        } catch (t: Throwable) {
            var notifyDrained = false
            synchronized(lock) {
                inFlight = false
                if (released && !drainedNotified) {
                    drainedNotified = true
                    notifyDrained = true
                }
            }
            if (notifyDrained) {
                onAllDrainedAfterRelease()
            }
            throw t
        }
        var shouldTeardownNow = false
        var notifyDrained = false
        val lease = synchronized(lock) {
            if (released) {
                inFlight = false
                shouldTeardownNow = true
                if (!drainedNotified) {
                    drainedNotified = true
                    notifyDrained = true
                }
                null
            } else {
                resource = resolved
                Lease(resolved, this).also { activeLease = it }
            }
        }
        if (shouldTeardownNow) {
            teardownProducerBeforeConsumer(resolved)
        }
        if (notifyDrained) {
            onAllDrainedAfterRelease()
        }
        return lease
    }

    fun isLeaseActive(lease: Lease<R>): Boolean = synchronized(lock) {
        !released && activeLease === lease
    }

    private fun completeLease(lease: Lease<R>) {
        var toTeardown: R? = null
        var notifyDrained = false
        synchronized(lock) {
            if (!lease.markFinishedLocked()) return
            if (activeLease === lease) {
                activeLease = null
                inFlight = false
            }
            if (released && !inFlight) {
                toTeardown = resource
                resource = null
                if (!drainedNotified) {
                    drainedNotified = true
                    notifyDrained = true
                }
            }
        }
        toTeardown?.let(::teardownProducerBeforeConsumer)
        if (notifyDrained) {
            onAllDrainedAfterRelease()
        }
    }

    fun release() {
        var toTeardown: R? = null
        var notifyDrained = false
        synchronized(lock) {
            if (released) return
            released = true
            if (!inFlight) {
                toTeardown = resource
                resource = null
                if (!drainedNotified) {
                    drainedNotified = true
                    notifyDrained = true
                }
            }
        }
        toTeardown?.let(::teardownProducerBeforeConsumer)
        if (notifyDrained) {
            onAllDrainedAfterRelease()
        }
    }

    private fun teardownProducerBeforeConsumer(target: R) {
        try {
            destroyProducer(target)
        } catch (_: Throwable) {
            // Continue consumer teardown even if producer shutdown reported an error.
        } finally {
            try {
                closeConsumer(target)
            } catch (_: Throwable) {
                // Best-effort consumer close.
            }
        }
    }

    internal fun isReleased(): Boolean = synchronized(lock) { released }

    internal fun isInFlight(): Boolean = synchronized(lock) { inFlight }

    internal fun hasResource(): Boolean = synchronized(lock) { resource != null }
}
