package com.amplayer.navidrome.ui.navigation

import androidx.compose.runtime.MonotonicFrameClock
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * Deterministic [MonotonicFrameClock] test double for frame-stepped JVM navigation and zoom tests.
 *
 * Starts at `1_000_000_000L` ns (1 s) and advances by `deltaMs` (default 8 ms, matching 120 Hz)
 * per [advanceFrame] call. Each frame snapshots the current waiter queue before resuming so any
 * waiter registered re-entrantly during a callback waits for the next frame.
 */
internal class ManualFrameClock : MonotonicFrameClock {
    private var frameTimeNanos: Long = 1_000_000_000L
    private val waiters = ArrayDeque<Pair<CancellableContinuation<Any?>, (Long) -> Any?>>()

    override suspend fun <R> withFrameNanos(onFrame: (frameTimeNanos: Long) -> R): R =
        suspendCancellableCoroutine { cont ->
            @Suppress("UNCHECKED_CAST")
            val entry = (cont as CancellableContinuation<Any?>) to (onFrame as (Long) -> Any?)
            waiters.addLast(entry)
            cont.invokeOnCancellation { waiters.remove(entry) }
        }

    fun advanceFrame(deltaMs: Long = 8L) {
        frameTimeNanos += deltaMs * 1_000_000L
        val batch = ArrayList<Pair<CancellableContinuation<Any?>, (Long) -> Any?>>(waiters.size)
        while (waiters.isNotEmpty()) {
            batch.add(waiters.removeFirst())
        }
        for ((cont, cb) in batch) {
            if (cont.isActive) {
                cont.resume(cb(frameTimeNanos))
            }
        }
    }

    fun advanceFrames(count: Int, deltaMs: Long = 8L) {
        repeat(count) { advanceFrame(deltaMs) }
    }
}
