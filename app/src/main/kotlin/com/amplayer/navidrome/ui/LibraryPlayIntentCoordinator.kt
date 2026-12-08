package com.amplayer.navidrome.ui

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

/**
 * Coordinates queue-replacing ("play now" / "shuffle") and additive ("play next" / "play later")
 * playback intents in [LibraryBrowseViewModel] without Compose dependencies.
 *
 * Semantics:
 * - Replace-queue intents follow strict last-click-wins: every direct or async replace-queue action
 *   advances a monotonic generation token and cancels any in-flight async replace-queue fetch.
 *   Stale completions that resume after being superseded (even if non-cancellable) are dropped
 *   before touching [com.amplayer.navidrome.core.playback.PlaybackController] or emitting notices.
 * - Additive intents (`PLAY_NEXT` / `PLAY_LATER`) never invalidate or cancel replace-queue intents.
 *   Multiple rapid additive fetches run concurrently and commit strictly in click order; a failed
 *   or empty fetch always releases the chain so subsequent additive actions proceed.
 */
internal class LibraryPlayIntentCoordinator(
    private val scope: CoroutineScope,
) {
    // Strict lock hierarchy: commitLock -> stateLock (never stateLock -> commitLock).
    private val commitLock = Any()
    private val stateLock = Any()

    private var replaceGeneration: Long = 0L
    private var activeReplaceJob: Job? = null
    private var additiveCommitTail: CompletableDeferred<Unit>? = null
    private val pendingFetchJobs = LinkedHashSet<Job>()

    /**
     * Atomically claims the latest replace-queue generation, executes [action], and cancels any
     * superseded in-flight async replace-queue fetch.
     */
    fun commitDirectReplace(action: () -> Unit) {
        val jobToCancel: Job?
        synchronized(commitLock) {
            synchronized(stateLock) {
                replaceGeneration += 1L
                jobToCancel = activeReplaceJob
                activeReplaceJob = null
            }
            action()
        }
        jobToCancel?.cancel()
    }

    /**
     * Launches an async replace-queue fetch (e.g. album or playlist quick play) bound to a new
     * monotonic replace-queue generation. Supersedes and cancels any prior in-flight replace fetch.
     */
    fun <T> launchReplaceFetch(
        isSessionCurrent: () -> Boolean,
        fetch: suspend () -> T,
        onCommit: (T) -> Unit,
    ) = launchGuardedReplaceFetch(isSessionCurrent, fetch) { result, _ -> onCommit(result) }

    /** Passes the originating fetch's guard on to a controller which may defer the commit. */
    fun <T> launchGuardedReplaceFetch(
        isSessionCurrent: () -> Boolean,
        fetch: suspend () -> T,
        onCommit: (T, () -> Boolean) -> Unit,
    ) {
        val token: Long
        val previousJob: Job?
        val job: Job
        synchronized(stateLock) {
            replaceGeneration += 1L
            token = replaceGeneration
            previousJob = activeReplaceJob
            lateinit var launched: Job
            launched = scope.launch(start = CoroutineStart.LAZY) {
                try {
                    val result = fetch()
                    coroutineContext.ensureActive()
                    synchronized(commitLock) {
                        val guard = { synchronized(stateLock) { token == replaceGeneration } && isSessionCurrent() }
                        if (!guard()) return@launch
                        onCommit(result, guard)
                    }
                } finally {
                    synchronized(stateLock) {
                        if (activeReplaceJob === launched) activeReplaceJob = null
                        pendingFetchJobs.remove(launched)
                    }
                }
            }
            job = launched
            activeReplaceJob = job
            pendingFetchJobs.add(job)
            job.invokeOnCompletion {
                synchronized(stateLock) {
                    if (activeReplaceJob === job) activeReplaceJob = null
                    pendingFetchJobs.remove(job)
                }
            }
        }
        previousJob?.cancel()
        job.start()
    }

    /**
     * Executes a suspending replace-queue action (such as `shuffleFavoriteSongs`) that participates
     * in the same last-click-wins generation sequence as direct and async quick-play entries.
     */
    suspend fun <T> runSuspendReplace(
        isSessionCurrent: () -> Boolean,
        fetch: suspend () -> T,
        onCommit: (T) -> Boolean,
    ): Boolean {
        val token: Long
        val previousJob: Job?
        synchronized(stateLock) {
            replaceGeneration += 1L
            token = replaceGeneration
            previousJob = activeReplaceJob
            activeReplaceJob = null
        }
        previousJob?.cancel()

        val result = fetch()
        return synchronized(commitLock) {
            val isLatest = synchronized(stateLock) { token == replaceGeneration }
            if (!isLatest || !isSessionCurrent()) {
                false
            } else {
                onCommit(result)
            }
        }
    }

    /**
     * Launches an additive queue fetch (`PLAY_NEXT` / `PLAY_LATER`). Does not cancel or supersede
     * replace-queue intents; fetches concurrently and commits in click submission order.
     */
    fun <T> launchAdditiveFetch(
        isSessionCurrent: () -> Boolean,
        fetch: suspend () -> T,
        onCommit: (T) -> Unit,
    ) {
        val myGate = CompletableDeferred<Unit>()
        val previousGate: CompletableDeferred<Unit>?
        val job: Job
        synchronized(stateLock) {
            previousGate = additiveCommitTail
            additiveCommitTail = myGate
            lateinit var launched: Job
            launched = scope.launch(start = CoroutineStart.LAZY) {
                try {
                    val result = fetch()
                    previousGate?.await()
                    coroutineContext.ensureActive()
                    synchronized(commitLock) {
                        if (!isSessionCurrent()) return@launch
                        onCommit(result)
                    }
                } finally {
                    myGate.complete(Unit)
                    synchronized(stateLock) {
                        if (additiveCommitTail === myGate) {
                            additiveCommitTail = null
                        }
                        pendingFetchJobs.remove(launched)
                    }
                }
            }
            job = launched
            pendingFetchJobs.add(job)
            job.invokeOnCompletion {
                myGate.complete(Unit)
                synchronized(stateLock) {
                    if (additiveCommitTail === myGate) {
                        additiveCommitTail = null
                    }
                    pendingFetchJobs.remove(job)
                }
            }
        }
        job.start()
    }

    /**
     * Invalidates all in-flight replace-queue generations and cancels all pending fetch jobs
     * (called on cross-server switch, sign-out, or ViewModel clear).
     */
    fun cancelAll() {
        val jobsToCancel: List<Job>
        val tailToRelease: CompletableDeferred<Unit>?
        synchronized(stateLock) {
            replaceGeneration += 1L
            activeReplaceJob = null
            tailToRelease = additiveCommitTail
            additiveCommitTail = null
            jobsToCancel = pendingFetchJobs.toList()
        }
        tailToRelease?.complete(Unit)
        jobsToCancel.forEach { it.cancel() }
    }

    /**
     * Deterministically awaits completion of all currently pending async play-fetch coroutines
     * (past their session and generation commit decisions) for pure-JVM unit tests.
     */
    suspend fun awaitPendingFetches() {
        while (true) {
            val activeSnapshot = synchronized(stateLock) {
                pendingFetchJobs.filterNot { it.isCompleted }
            }
            if (activeSnapshot.isEmpty()) return
            activeSnapshot.forEach { it.join() }
        }
    }
}
