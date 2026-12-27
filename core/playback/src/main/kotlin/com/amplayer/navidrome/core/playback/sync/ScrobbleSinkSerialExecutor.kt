package com.amplayer.navidrome.core.playback.sync

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch

/**
 * Serializes asynchronous [ScrobbleSubmissionSink] operations in FIFO order on [scope] so
 * `upsertDraft`, `submitEvent`, and `deleteDraft` never overtake one another.
 */
internal class ScrobbleSinkSerialExecutor(
    private val scope: CoroutineScope,
) {
    private val pendingSinkOpsLock = Any()
    private val pendingSinkOps = ArrayDeque<suspend () -> Unit>()
    private var sinkDrainJob: Job? = null

    fun enqueue(op: suspend () -> Unit) {
        val jobToStart: Job? = synchronized(pendingSinkOpsLock) {
            pendingSinkOps.addLast(op)
            val existing = sinkDrainJob
            if (existing == null || existing.isCompleted) {
                scope.launch(start = CoroutineStart.LAZY) { drain() }.also {
                    sinkDrainJob = it
                }
            } else {
                null
            }
        }
        jobToStart?.start()
    }

    private suspend fun drain() {
        val selfJob = currentCoroutineContext()[Job]
        try {
            while (true) {
                val next = synchronized(pendingSinkOpsLock) {
                    if (pendingSinkOps.isEmpty()) {
                        if (sinkDrainJob === selfJob) {
                            sinkDrainJob = null
                        }
                        return
                    }
                    pendingSinkOps.removeFirst()
                }
                try {
                    next()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Submission sink owns persistence retries; keep draining queued follow-up ops.
                }
            }
        } finally {
            synchronized(pendingSinkOpsLock) {
                if (sinkDrainJob === selfJob) {
                    sinkDrainJob = null
                }
            }
        }
    }
}
