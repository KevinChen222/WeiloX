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
 * service detach flushes.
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

        data class UpdatePosition(
            val serverId: ServerId,
            val currentIndex: Int,
            val positionMs: Long,
        ) : Command

        data class LoadSnapshot(
            val serverId: ServerId,
            val result: CompletableDeferred<PlaybackQueueSnapshot?>,
        ) : Command

        data class Barrier(
            val done: CompletableDeferred<Unit>,
        ) : Command
    }

    private val commands = Channel<Command>(Channel.UNLIMITED)

    private val consumerJob: Job = scope.launch {
        for (command in commands) {
            process(command)
        }
    }.also { job ->
        job.invokeOnCompletion { cause ->
            commands.close(cause)
            drainAndCancelPending(cause)
        }
    }

    fun enqueueSnapshot(serverId: ServerId, snapshot: PlaybackQueueSnapshot) {
        commands.trySend(Command.SaveSnapshot(serverId = serverId, snapshot = snapshot))
    }

    fun enqueuePosition(serverId: ServerId, currentIndex: Int, positionMs: Long) {
        commands.trySend(
            Command.UpdatePosition(
                serverId = serverId,
                currentIndex = currentIndex,
                positionMs = positionMs,
            ),
        )
    }

    suspend fun loadQueueSnapshot(serverId: ServerId): PlaybackQueueSnapshot? {
        val result = CompletableDeferred<PlaybackQueueSnapshot?>()
        if (!consumerJob.isActive || !commands.trySend(Command.LoadSnapshot(serverId, result)).isSuccess) {
            throw CancellationException("QueuePersistenceWriter is closed")
        }
        return result.await()
    }

    internal suspend fun awaitIdle() {
        val done = CompletableDeferred<Unit>()
        if (!consumerJob.isActive || !commands.trySend(Command.Barrier(done)).isSuccess) {
            throw CancellationException("QueuePersistenceWriter is closed")
        }
        done.await()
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
        while (true) {
            val pending = commands.tryReceive().getOrNull() ?: break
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
