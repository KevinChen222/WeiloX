package com.amplayer.navidrome.core.pluginruntime.http

import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * 3-tier priority concurrency gate (`HIGH > NORMAL > LOW`).
 *
 * When [reserveHighSlot] is enabled and [maxTotalPermits] >= 2, one slot is permanently reserved
 * for [PluginTrafficPriority.HIGH]. [PluginTrafficPriority.LOW] is always capped to at most one
 * active permit and yields to both `HIGH` and `NORMAL` waiters.
 */
internal class PriorityPermitGate(
    private val maxTotalPermits: Int,
    reserveHighSlot: Boolean,
) {
    private val maxNormalAndLowPermits: Int = if (reserveHighSlot && maxTotalPermits >= 2) {
        maxTotalPermits - 1
    } else {
        maxTotalPermits.coerceAtLeast(1)
    }
    private val lock = Any()
    private var activeTotal: Int = 0
    private var activeNormalAndLow: Int = 0
    private var activeLow: Int = 0
    private val highWaiters = ArrayDeque<Waiter>()
    private val normalWaiters = ArrayDeque<Waiter>()
    private val lowWaiters = ArrayDeque<Waiter>()

    private class Waiter(
        val priority: PluginTrafficPriority,
        val cont: CancellableContinuation<Unit>,
        var granted: Boolean = false,
    )

    @OptIn(ExperimentalCoroutinesApi::class)
    suspend fun acquire(priority: PluginTrafficPriority) {
        val acquiredImmediately = synchronized(lock) {
            if (canGrantLocked(priority)) {
                grantLocked(priority)
                true
            } else {
                false
            }
        }
        if (acquiredImmediately) return

        suspendCancellableCoroutine<Unit> { cont ->
            val waiter = Waiter(priority, cont)
            var grantNow = false
            synchronized(lock) {
                if (canGrantLocked(priority)) {
                    grantLocked(priority)
                    waiter.granted = true
                    grantNow = true
                } else {
                    queueFor(priority).addLast(waiter)
                }
            }
            if (grantNow) {
                cont.resume(Unit) { release(priority) }
                return@suspendCancellableCoroutine
            }
            cont.invokeOnCancellation {
                val toWake = synchronized(lock) {
                    if (waiter.granted) {
                        emptyList()
                    } else {
                        queueFor(priority).remove(waiter)
                        pollGrantableWaitersLocked()
                    }
                }
                toWake.forEach { next ->
                    next.cont.resume(Unit) { release(next.priority) }
                }
            }
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    fun release(priority: PluginTrafficPriority) {
        val toWake = synchronized(lock) {
            activeTotal = (activeTotal - 1).coerceAtLeast(0)
            if (priority != PluginTrafficPriority.HIGH) {
                activeNormalAndLow = (activeNormalAndLow - 1).coerceAtLeast(0)
            }
            if (priority == PluginTrafficPriority.LOW) {
                activeLow = (activeLow - 1).coerceAtLeast(0)
            }
            pollGrantableWaitersLocked()
        }
        toWake.forEach { next ->
            next.cont.resume(Unit) { release(next.priority) }
        }
    }

    private fun queueFor(priority: PluginTrafficPriority): ArrayDeque<Waiter> = when (priority) {
        PluginTrafficPriority.HIGH -> highWaiters
        PluginTrafficPriority.NORMAL -> normalWaiters
        PluginTrafficPriority.LOW -> lowWaiters
    }

    private fun canGrantLocked(priority: PluginTrafficPriority): Boolean {
        if (activeTotal >= maxTotalPermits) return false
        return when (priority) {
            PluginTrafficPriority.HIGH -> true
            PluginTrafficPriority.NORMAL ->
                highWaiters.isEmpty() && activeNormalAndLow < maxNormalAndLowPermits
            PluginTrafficPriority.LOW ->
                highWaiters.isEmpty() &&
                    normalWaiters.isEmpty() &&
                    activeLow < MAX_LOW_CONCURRENT_PERMITS &&
                    activeNormalAndLow < maxNormalAndLowPermits
        }
    }

    private fun grantLocked(priority: PluginTrafficPriority) {
        activeTotal += 1
        if (priority != PluginTrafficPriority.HIGH) {
            activeNormalAndLow += 1
        }
        if (priority == PluginTrafficPriority.LOW) {
            activeLow += 1
        }
    }

    private fun pollGrantableWaitersLocked(): List<Waiter> {
        var woken: MutableList<Waiter>? = null
        while (true) {
            val next = pollNextGrantableWaiterLocked() ?: break
            if (woken == null) woken = ArrayList(2)
            woken.add(next)
        }
        return woken ?: emptyList()
    }

    private fun pollNextGrantableWaiterLocked(): Waiter? {
        while (highWaiters.isNotEmpty() && activeTotal < maxTotalPermits) {
            val candidate = highWaiters.removeFirst()
            if (candidate.cont.isActive) {
                grantLocked(PluginTrafficPriority.HIGH)
                candidate.granted = true
                return candidate
            }
        }
        if (highWaiters.isEmpty()) {
            while (
                normalWaiters.isNotEmpty() &&
                activeTotal < maxTotalPermits &&
                activeNormalAndLow < maxNormalAndLowPermits
            ) {
                val candidate = normalWaiters.removeFirst()
                if (candidate.cont.isActive) {
                    grantLocked(PluginTrafficPriority.NORMAL)
                    candidate.granted = true
                    return candidate
                }
            }
        }
        if (highWaiters.isEmpty() && normalWaiters.isEmpty()) {
            while (
                lowWaiters.isNotEmpty() &&
                activeTotal < maxTotalPermits &&
                activeLow < MAX_LOW_CONCURRENT_PERMITS &&
                activeNormalAndLow < maxNormalAndLowPermits
            ) {
                val candidate = lowWaiters.removeFirst()
                if (candidate.cont.isActive) {
                    grantLocked(PluginTrafficPriority.LOW)
                    candidate.granted = true
                    return candidate
                }
            }
        }
        return null
    }

    private companion object {
        const val MAX_LOW_CONCURRENT_PERMITS: Int = 1
    }
}
