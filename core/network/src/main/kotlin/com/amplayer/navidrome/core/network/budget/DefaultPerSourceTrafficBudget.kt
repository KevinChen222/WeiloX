package com.amplayer.navidrome.core.network.budget

import com.amplayer.navidrome.core.model.ServerId
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Default thread-safe [PerSourceTrafficBudget] implementation supporting both suspending callers
 * (`PluginTrafficController`) and blocking OkHttp interceptor callers (`@PluginOkHttpClient`)
 * on the same priority queues and lane-reservation counters.
 */
class DefaultPerSourceTrafficBudget : PerSourceTrafficBudget {

    private sealed class Waiter(val priority: SourceTrafficPriority) {
        var granted: Boolean = false
        var permit: LeasePermit? = null
        var cancelled: Boolean = false

        abstract fun isStillWaiting(): Boolean
        abstract fun dispatchGranted(grantedPermit: LeasePermit)

        class Suspending(
            priority: SourceTrafficPriority,
            val cont: CancellableContinuation<TrafficPermit>,
        ) : Waiter(priority) {
            override fun isStillWaiting(): Boolean = !cancelled && cont.isActive

            override fun dispatchGranted(grantedPermit: LeasePermit) {
                cont.resume(grantedPermit) { _, _, _ -> grantedPermit.release() }
            }
        }

        class Blocking(
            priority: SourceTrafficPriority,
            val latch: CountDownLatch = CountDownLatch(1),
        ) : Waiter(priority) {
            override fun isStillWaiting(): Boolean = !cancelled

            override fun dispatchGranted(grantedPermit: LeasePermit) {
                latch.countDown()
            }
        }
    }

    private inner class LeasePermit(
        override val serverId: ServerId,
        override val priority: SourceTrafficPriority,
        private val bucket: ServerBucket,
    ) : TrafficPermit {
        private val released = AtomicBoolean(false)

        override fun release() {
            if (!released.compareAndSet(false, true)) return
            releasePermit(bucket, priority)
        }
    }

    private class ServerBucket(
        val serverId: ServerId,
        var policy: SourceBudgetPolicy = SourceBudgetPolicy.DEFAULT,
    ) {
        var activePlayback: Int = 0
        var activeInteractive: Int = 0
        var activeDownload: Int = 0
        var activeBackground: Int = 0
        var removed: Boolean = false

        val playbackWaiters = ArrayDeque<Waiter>()
        val interactiveWaiters = ArrayDeque<Waiter>()
        val downloadWaiters = ArrayDeque<Waiter>()
        val backgroundWaiters = ArrayDeque<Waiter>()

        val activeTotal: Int
            get() = activePlayback + activeInteractive + activeDownload + activeBackground

        val activeNonPlayback: Int
            get() = activeInteractive + activeDownload + activeBackground

        val queuedCount: Int
            get() = playbackWaiters.size + interactiveWaiters.size + downloadWaiters.size + backgroundWaiters.size

        fun queueFor(priority: SourceTrafficPriority): ArrayDeque<Waiter> = when (priority) {
            SourceTrafficPriority.PLAYBACK -> playbackWaiters
            SourceTrafficPriority.INTERACTIVE -> interactiveWaiters
            SourceTrafficPriority.DOWNLOAD -> downloadWaiters
            SourceTrafficPriority.BACKGROUND -> backgroundWaiters
        }

        fun increment(priority: SourceTrafficPriority) {
            when (priority) {
                SourceTrafficPriority.PLAYBACK -> activePlayback++
                SourceTrafficPriority.INTERACTIVE -> activeInteractive++
                SourceTrafficPriority.DOWNLOAD -> activeDownload++
                SourceTrafficPriority.BACKGROUND -> activeBackground++
            }
        }

        fun decrement(priority: SourceTrafficPriority) {
            when (priority) {
                SourceTrafficPriority.PLAYBACK -> activePlayback = (activePlayback - 1).coerceAtLeast(0)
                SourceTrafficPriority.INTERACTIVE -> activeInteractive = (activeInteractive - 1).coerceAtLeast(0)
                SourceTrafficPriority.DOWNLOAD -> activeDownload = (activeDownload - 1).coerceAtLeast(0)
                SourceTrafficPriority.BACKGROUND -> activeBackground = (activeBackground - 1).coerceAtLeast(0)
            }
        }
    }

    private val lock = Any()
    private val policies = HashMap<ServerId, SourceBudgetPolicy>()
    private val buckets = HashMap<ServerId, ServerBucket>()

    override fun configure(serverId: ServerId, policy: SourceBudgetPolicy) {
        val woken = synchronized(lock) {
            policies[serverId] = policy
            val bucket = buckets[serverId]
            if (bucket != null) {
                bucket.policy = policy
                bucket.removed = false
                promoteLocked(bucket)
            } else {
                emptyList()
            }
        }
        woken.forEach { (waiter, permit) -> waiter.dispatchGranted(permit) }
    }

    override fun remove(serverId: ServerId) {
        val woken = synchronized(lock) {
            policies.remove(serverId)
            val bucket = buckets[serverId] ?: return
            if (bucket.activeTotal == 0 && bucket.queuedCount == 0) {
                buckets.remove(serverId)
                emptyList()
            } else {
                bucket.removed = true
                bucket.policy = SourceBudgetPolicy.DEFAULT
                promoteLocked(bucket)
            }
        }
        woken.forEach { (waiter, permit) -> waiter.dispatchGranted(permit) }
    }

    override suspend fun acquire(
        serverId: ServerId,
        priority: SourceTrafficPriority,
        waitTimeoutMs: Long?,
    ): TrafficPermit {
        if (waitTimeoutMs != null) {
            require(waitTimeoutMs >= 0L) { "waitTimeoutMs must be >= 0" }
            val immediate = tryAcquireImmediate(serverId, priority)
            if (immediate != null) return immediate
            if (waitTimeoutMs == 0L) {
                throw TrafficBudgetTimeoutException(serverId, priority, waitTimeoutMs)
            }
            return withTimeoutOrNull(waitTimeoutMs) {
                acquireSuspending(serverId, priority)
            } ?: throw TrafficBudgetTimeoutException(serverId, priority, waitTimeoutMs)
        }
        return tryAcquireImmediate(serverId, priority) ?: acquireSuspending(serverId, priority)
    }

    override fun acquireBlocking(
        serverId: ServerId,
        priority: SourceTrafficPriority,
        waitTimeoutMs: Long,
        isCanceled: () -> Boolean,
    ): TrafficPermit {
        require(waitTimeoutMs >= 0L) { "waitTimeoutMs must be >= 0" }
        if (isCanceled()) throw IOException("Canceled")
        tryAcquireImmediate(serverId, priority)?.let { return it }
        if (waitTimeoutMs == 0L) {
            throw TrafficBudgetTimeoutException(serverId, priority, waitTimeoutMs)
        }

        val waiter = Waiter.Blocking(priority)
        val bucket = synchronized(lock) {
            val b = getOrCreateBucketLocked(serverId)
            if (canGrantLocked(b, priority)) {
                val permit = grantLocked(b, priority)
                waiter.granted = true
                waiter.permit = permit
                waiter.latch.countDown()
            } else {
                b.queueFor(priority).addLast(waiter)
            }
            b
        }
        waiter.permit?.let { granted ->
            if (isCanceled()) {
                granted.release()
                throw IOException("Canceled")
            }
            return granted
        }

        val deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(waitTimeoutMs)
        try {
            while (true) {
                if (isCanceled()) {
                    cancelBlockingWaiter(bucket, waiter)
                    throw IOException("Canceled")
                }
                val remainingNanos = deadlineNanos - System.nanoTime()
                if (remainingNanos <= 0L) {
                    val latePermit = cancelBlockingWaiter(bucket, waiter)
                    if (latePermit != null && !isCanceled()) return latePermit
                    latePermit?.release()
                    throw TrafficBudgetTimeoutException(serverId, priority, waitTimeoutMs)
                }
                val stepNanos = minOf(remainingNanos, BLOCKING_POLL_STEP_NANOS)
                if (waiter.latch.await(stepNanos, TimeUnit.NANOSECONDS)) {
                    val granted = synchronized(lock) { waiter.permit }
                    if (granted != null) {
                        if (isCanceled()) {
                            granted.release()
                            throw IOException("Canceled")
                        }
                        return granted
                    }
                }
            }
        } catch (interrupted: InterruptedException) {
            Thread.currentThread().interrupt()
            cancelBlockingWaiter(bucket, waiter)?.release()
            throw InterruptedIOException("Interrupted while awaiting $priority traffic slot for ${serverId.value}")
                .apply { initCause(interrupted) }
        }
    }

    override fun snapshot(serverId: ServerId): SourceBudgetSnapshot = synchronized(lock) {
        val policy = policies[serverId] ?: SourceBudgetPolicy.DEFAULT
        val bucket = buckets[serverId]
        SourceBudgetSnapshot(
            serverId = serverId,
            maxConcurrent = (bucket?.policy ?: policy).effectiveMaxConcurrent,
            activeTotal = bucket?.activeTotal ?: 0,
            activePlayback = bucket?.activePlayback ?: 0,
            activeInteractive = bucket?.activeInteractive ?: 0,
            activeDownload = bucket?.activeDownload ?: 0,
            activeBackground = bucket?.activeBackground ?: 0,
            queuedCount = bucket?.queuedCount ?: 0,
        )
    }

    private fun tryAcquireImmediate(serverId: ServerId, priority: SourceTrafficPriority): TrafficPermit? =
        synchronized(lock) {
            val bucket = getOrCreateBucketLocked(serverId)
            if (canGrantLocked(bucket, priority)) {
                grantLocked(bucket, priority)
            } else {
                null
            }
        }

    private suspend fun acquireSuspending(
        serverId: ServerId,
        priority: SourceTrafficPriority,
    ): TrafficPermit = suspendCancellableCoroutine { cont ->
        val waiter = Waiter.Suspending(priority, cont)
        var immediatePermit: LeasePermit? = null
        val bucket = synchronized(lock) {
            val b = getOrCreateBucketLocked(serverId)
            if (canGrantLocked(b, priority)) {
                val permit = grantLocked(b, priority)
                waiter.granted = true
                waiter.permit = permit
                immediatePermit = permit
            } else {
                b.queueFor(priority).addLast(waiter)
            }
            b
        }
        immediatePermit?.let { permit ->
            waiter.dispatchGranted(permit)
            return@suspendCancellableCoroutine
        }
        cont.invokeOnCancellation {
            val woken = synchronized(lock) {
                waiter.cancelled = true
                if (waiter.granted) {
                    emptyList()
                } else {
                    bucket.queueFor(priority).remove(waiter)
                    val promoted = promoteLocked(bucket)
                    cleanupBucketIfIdleLocked(bucket)
                    promoted
                }
            }
            woken.forEach { (next, permit) -> next.dispatchGranted(permit) }
        }
    }

    private fun cancelBlockingWaiter(bucket: ServerBucket, waiter: Waiter.Blocking): LeasePermit? {
        var grantedPermit: LeasePermit? = null
        val woken = synchronized(lock) {
            waiter.cancelled = true
            if (waiter.granted) {
                grantedPermit = waiter.permit
                emptyList()
            } else {
                bucket.queueFor(waiter.priority).remove(waiter)
                val promoted = promoteLocked(bucket)
                cleanupBucketIfIdleLocked(bucket)
                promoted
            }
        }
        woken.forEach { (next, permit) -> next.dispatchGranted(permit) }
        return grantedPermit
    }

    private fun releasePermit(bucket: ServerBucket, priority: SourceTrafficPriority) {
        val woken = synchronized(lock) {
            bucket.decrement(priority)
            val promoted = promoteLocked(bucket)
            cleanupBucketIfIdleLocked(bucket)
            promoted
        }
        woken.forEach { (next, permit) -> next.dispatchGranted(permit) }
    }

    private fun getOrCreateBucketLocked(serverId: ServerId): ServerBucket =
        buckets.getOrPut(serverId) {
            ServerBucket(serverId = serverId, policy = policies[serverId] ?: SourceBudgetPolicy.DEFAULT)
        }

    private fun cleanupBucketIfIdleLocked(bucket: ServerBucket) {
        if (bucket.activeTotal == 0 && bucket.queuedCount == 0 &&
            (bucket.removed || bucket.serverId !in policies)
        ) {
            buckets.remove(bucket.serverId, bucket)
        }
    }

    private fun canGrantLocked(bucket: ServerBucket, priority: SourceTrafficPriority): Boolean {
        val policy = bucket.policy
        if (bucket.activeTotal >= policy.effectiveMaxConcurrent) return false
        val nonPlaybackCap = policy.nonPlaybackCap
        return when (priority) {
            SourceTrafficPriority.PLAYBACK -> true
            SourceTrafficPriority.INTERACTIVE ->
                bucket.playbackWaiters.isEmpty() && bucket.activeNonPlayback < nonPlaybackCap
            SourceTrafficPriority.DOWNLOAD ->
                bucket.playbackWaiters.isEmpty() &&
                    bucket.interactiveWaiters.isEmpty() &&
                    bucket.activeNonPlayback < nonPlaybackCap &&
                    bucket.activeDownload < policy.effectiveMaxDownload
            SourceTrafficPriority.BACKGROUND ->
                bucket.playbackWaiters.isEmpty() &&
                    bucket.interactiveWaiters.isEmpty() &&
                    (bucket.downloadWaiters.isEmpty() || bucket.activeDownload >= policy.effectiveMaxDownload) &&
                    bucket.activeNonPlayback < nonPlaybackCap
        }
    }

    private fun grantLocked(bucket: ServerBucket, priority: SourceTrafficPriority): LeasePermit {
        bucket.increment(priority)
        return LeasePermit(bucket.serverId, priority, bucket)
    }

    private fun promoteLocked(bucket: ServerBucket): List<Pair<Waiter, LeasePermit>> {
        var woken: MutableList<Pair<Waiter, LeasePermit>>? = null
        while (true) {
            val next = pollNextGrantableLocked(bucket) ?: break
            if (woken == null) woken = ArrayList(2)
            woken.add(next)
        }
        return woken ?: emptyList()
    }

    private fun pollNextGrantableLocked(bucket: ServerBucket): Pair<Waiter, LeasePermit>? {
        val policy = bucket.policy
        val maxTotal = policy.effectiveMaxConcurrent
        if (bucket.activeTotal >= maxTotal) return null

        pollEligibleFromQueueLocked(bucket, bucket.playbackWaiters)?.let { return it }
        if (bucket.playbackWaiters.isNotEmpty()) return null
        if (bucket.activeNonPlayback >= policy.nonPlaybackCap) return null

        pollEligibleFromQueueLocked(bucket, bucket.interactiveWaiters)?.let { return it }
        if (bucket.interactiveWaiters.isNotEmpty()) return null

        if (bucket.activeDownload < policy.effectiveMaxDownload) {
            pollEligibleFromQueueLocked(bucket, bucket.downloadWaiters)?.let { return it }
            if (bucket.downloadWaiters.isNotEmpty()) return null
        }

        return pollEligibleFromQueueLocked(bucket, bucket.backgroundWaiters)
    }

    private fun pollEligibleFromQueueLocked(
        bucket: ServerBucket,
        queue: ArrayDeque<Waiter>,
    ): Pair<Waiter, LeasePermit>? {
        while (queue.isNotEmpty()) {
            val candidate = queue.removeFirst()
            if (candidate.isStillWaiting()) {
                val permit = grantLocked(bucket, candidate.priority)
                candidate.granted = true
                candidate.permit = permit
                return candidate to permit
            }
        }
        return null
    }

    private companion object {
        const val BLOCKING_POLL_STEP_NANOS: Long = 50_000_000L
    }
}
