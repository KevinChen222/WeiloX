package com.amplayer.navidrome.core.playback

import android.util.Log
import com.amplayer.navidrome.core.database.PlaybackPersistenceRepository
import com.amplayer.navidrome.core.model.PlaybackQueueSnapshot
import com.amplayer.navidrome.core.model.ServerId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch

/**
 * Serializes queue snapshot writes, position updates, and read-after-write snapshot loads in strict
 * FIFO caller order on a single background consumer coroutine.
 *
 * Callers freeze arguments synchronously on their thread via [enqueueSnapshot] / [enqueuePosition]
 * before handing off to [scope], preventing multi-threaded IO reordering across rapid mutations or
 * service detach flushes. Redundant pending position updates for the same server within a segment
 * (not separated by a snapshot write, snapshot load, or barrier) coalesce to the latest position.
 */
internal class QueuePersistenceWriter(
    private val repository: PlaybackPersistenceRepository,
    scope: CoroutineScope,
    private val onError: (operation: String, error: Throwable) -> Unit = ::defaultErrorLogger,
) {
    private sealed interface Command {
        data class SaveSnapshot(
            val serverId: ServerId,
            val snapshot: PlaybackQueueSnapshot,
        ) : Command

        class UpdatePosition(
            val serverId: ServerId,
            var currentIndex: Int,
            var positionMs: Long,
        ) : Command

        data class LoadSnapshot(
            val serverId: ServerId,
            val result: CompletableDeferred<PlaybackQueueSnapshot?>,
        ) : Command

        data class Barrier(
            val done: CompletableDeferred<Unit>,
        ) : Command
    }

    private val queueLock = Any()
    private val pendingCommands = ArrayDeque<Command>()
    private val latestPendingPositionByServer = HashMap<ServerId, Command.UpdatePosition>()
    private var isClosed: Boolean = false
    private val wakeup = Channel<Unit>(Channel.CONFLATED)

    private val consumerJob: Job = scope.launch {
        while (true) {
            val next = pollNextCommand()
            if (next != null) {
                process(next)
            } else {
                wakeup.receiveCatching().getOrNull() ?: break
            }
        }
    }.also { job ->
        job.invokeOnCompletion { cause ->
            drainAndCancelPending(cause)
        }
    }

    fun enqueueSnapshot(serverId: ServerId, snapshot: PlaybackQueueSnapshot) {
        val accepted = synchronized(queueLock) {
            if (isClosed) {
                false
            } else {
                latestPendingPositionByServer.remove(serverId)
                pendingCommands.addLast(Command.SaveSnapshot(serverId = serverId, snapshot = snapshot))
                true
            }
        }
        if (accepted) wakeup.trySend(Unit)
    }

    fun enqueuePosition(serverId: ServerId, currentIndex: Int, positionMs: Long) {
        val accepted = synchronized(queueLock) {
            if (isClosed) {
                false
            } else {
                val existing = latestPendingPositionByServer[serverId]
                if (existing != null) {
                    existing.currentIndex = currentIndex
                    existing.positionMs = positionMs
                } else {
                    val command = Command.UpdatePosition(
                        serverId = serverId,
                        currentIndex = currentIndex,
                        positionMs = positionMs,
                    )
                    latestPendingPositionByServer[serverId] = command
                    pendingCommands.addLast(command)
                }
                true
            }
        }
        if (accepted) wakeup.trySend(Unit)
    }

    suspend fun loadQueueSnapshot(serverId: ServerId): PlaybackQueueSnapshot? {
        val result = CompletableDeferred<PlaybackQueueSnapshot?>()
        val accepted = synchronized(queueLock) {
            if (isClosed || !consumerJob.isActive) {
                false
            } else {
                latestPendingPositionByServer.remove(serverId)
                pendingCommands.addLast(Command.LoadSnapshot(serverId, result))
                true
            }
        }
        if (!accepted) {
            throw CancellationException("QueuePersistenceWriter is closed")
        }
        wakeup.trySend(Unit)
        return try {
            result.await()
        } catch (ce: CancellationException) {
            result.cancel(ce)
            throw ce
        }
    }

    internal suspend fun awaitIdle() {
        val done = CompletableDeferred<Unit>()
        val accepted = synchronized(queueLock) {
            if (isClosed || !consumerJob.isActive) {
                false
            } else {
                latestPendingPositionByServer.clear()
                pendingCommands.addLast(Command.Barrier(done))
                true
            }
        }
        if (!accepted) {
            throw CancellationException("QueuePersistenceWriter is closed")
        }
        wakeup.trySend(Unit)
        try {
            done.await()
        } catch (ce: CancellationException) {
            done.cancel(ce)
            throw ce
        }
    }

    private fun pollNextCommand(): Command? = synchronized(queueLock) {
        val next = pendingCommands.removeFirstOrNull() ?: return null
        if (next is Command.UpdatePosition && latestPendingPositionByServer[next.serverId] === next) {
            latestPendingPositionByServer.remove(next.serverId)
        }
        next
    }

    private suspend fun process(command: Command) {
        when (command) {
            is Command.SaveSnapshot -> {
                try {
                    repository.saveQueueSnapshot(command.serverId, command.snapshot)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    onError("saveQueueSnapshot(${command.serverId.value})", t)
                }
            }

            is Command.UpdatePosition -> {
                try {
                    repository.updatePlaybackPosition(
                        serverId = command.serverId,
                        currentIndex = command.currentIndex,
                        positionMs = command.positionMs,
                    )
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    onError("updatePlaybackPosition(${command.serverId.value})", t)
                }
            }

            is Command.LoadSnapshot -> {
                if (!command.result.isActive) return
                try {
                    command.result.complete(repository.loadQueueSnapshot(command.serverId))
                } catch (ce: CancellationException) {
                    command.result.cancel(ce)
                    throw ce
                } catch (t: Throwable) {
                    onError("loadQueueSnapshot(${command.serverId.value})", t)
                    command.result.completeExceptionally(t)
                }
            }

            is Command.Barrier -> {
                command.done.complete(Unit)
            }
        }
    }

    private fun drainAndCancelPending(cause: Throwable?) {
        val cancellation = (cause as? CancellationException)
            ?: CancellationException("QueuePersistenceWriter closed").apply {
                if (cause != null) initCause(cause)
            }
        val drained = synchronized(queueLock) {
            isClosed = true
            latestPendingPositionByServer.clear()
            val copy = pendingCommands.toList()
            pendingCommands.clear()
            copy
        }
        wakeup.close(cause)
        drained.forEach { pending ->
            when (pending) {
                is Command.LoadSnapshot -> pending.result.cancel(cancellation)
                is Command.Barrier -> pending.done.cancel(cancellation)
                is Command.SaveSnapshot,
                is Command.UpdatePosition,
                -> Unit
            }
        }
    }

    private companion object {
        const val TAG = "QueuePersistenceWriter"

        fun defaultErrorLogger(operation: String, error: Throwable) {
            try {
                Log.w(TAG, "Queue persistence $operation failed", error)
            } catch (_: RuntimeException) {
                // Ignore unmocked android.util.Log when exercised under JVM unit tests.
            }
        }
    }
}
