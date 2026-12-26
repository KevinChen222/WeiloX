package com.amplayer.navidrome.core.playback.sync

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.await
import androidx.work.workDataOf
import com.amplayer.navidrome.core.playback.PlaybackSettingsRepository
import com.amplayer.navidrome.core.network.ServerRepository
import com.amplayer.navidrome.core.source.SourceRegistry
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import java.util.Optional
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.Closeable
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

fun interface OfflineSyncScheduler {
    fun scheduleSync()

    /** Call on application startup so commits from a previous process are picked up. */
    fun startRecovery() = scheduleSync()
}

internal class WorkManagerOfflineSyncScheduler(
    private val context: Context,
    private val settingsRepository: PlaybackSettingsRepository,
    externalScope: CoroutineScope? = null,
) : OfflineSyncScheduler, Closeable {
    private val started = AtomicBoolean()
    private val ownsScope = externalScope == null
    private val scope = externalScope ?: CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val wakeups = Channel<Unit>(Channel.CONFLATED)
    private val wakeupJob: Job = scope.launch {
        for (wake in wakeups) {
            attemptSync { enqueue(context) }
        }
    }
    @Volatile
    private var recoveryJob: Job? = null

    override fun scheduleSync() {
        wakeups.trySend(Unit)
    }

    override fun startRecovery() {
        if (!started.compareAndSet(false, true)) return
        attemptSync {
            val request = PeriodicWorkRequestBuilder<OfflineSyncWorker>(15L, TimeUnit.MINUTES)
                .setConstraints(connected)
                .setInputData(workDataOf(RETRY_LANE to true))
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                "${OfflineSyncWorker.UNIQUE_WORK_NAME}_recovery",
                ExistingPeriodicWorkPolicy.KEEP,
                request,
            )
        }
        recoveryJob = scope.launch {
            settingsRepository.settings
                .map { Triple(it.offlineMode, it.scrobbleHistorySyncEnabled, it.disabledScrobbleServerIds) }
                .distinctUntilChanged()
                .filter { (offline, _, _) -> !offline }
                .collect { scheduleSync() }
        }
    }

    override fun close() {
        wakeups.close()
        wakeupJob.cancel()
        recoveryJob?.cancel()
        recoveryJob = null
        if (ownsScope) {
            scope.cancel()
        }
    }

    companion object {
        private const val INITIAL_BACKOFF_SECONDS = 15L
        const val RETRY_LANE = "retry_lane"
        private val connected = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
        private val eventWakeups = CoalescedSyncWakeups()

        suspend fun enqueue(context: Context, retryLane: Boolean = false) {
            val request = OneTimeWorkRequestBuilder<OfflineSyncWorker>()
                .setConstraints(connected)
                .setInputData(workDataOf(RETRY_LANE to retryLane))
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, INITIAL_BACKOFF_SECONDS, TimeUnit.SECONDS)
                .apply { if (retryLane) setInitialDelay(INITIAL_BACKOFF_SECONDS, TimeUnit.SECONDS) }
                .build()
            val name = OfflineSyncWorker.UNIQUE_WORK_NAME + if (retryLane) "_retry" else ""
            val workManager = WorkManager.getInstance(context)
            if (retryLane) {
                workManager.enqueueUniqueWork(name, ExistingWorkPolicy.KEEP, request).await()
                return
            }
            eventWakeups.enqueue(
                hasWaitingWork = {
                    workManager.getWorkInfosForUniqueWorkFlow(name).first().any {
                        it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.BLOCKED
                    }
                },
                append = { workManager.enqueueUniqueWork(name, ExistingWorkPolicy.APPEND_OR_REPLACE, request).await() },
            )
        }
    }
}

/** One waiting pass is enough. A running pass may have made its final read already. */
internal class CoalescedSyncWakeups {
    private val lock = Mutex()

    suspend fun enqueue(hasWaitingWork: suspend () -> Boolean, append: suspend () -> Unit) {
        lock.withLock {
            if (!hasWaitingWork()) append()
        }
    }
}

@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface OfflineSyncWorkerEntryPoint {
    fun serverRepository(): ServerRepository
    fun optionalSourceRegistry(): Optional<SourceRegistry>
    fun settingsRepository(): PlaybackSettingsRepository
    fun offlineSyncDelivery(): OfflineSyncDelivery
}

class OfflineSyncWorker(appContext: Context, workerParams: WorkerParameters) : CoroutineWorker(appContext, workerParams) {
    override suspend fun doWork(): Result {
        val retryLane = inputData.getBoolean(WorkManagerOfflineSyncScheduler.RETRY_LANE, false)
        val outcome = try {
            val entryPoint = EntryPointAccessors.fromApplication(applicationContext, OfflineSyncWorkerEntryPoint::class.java)
            val settings = entryPoint.settingsRepository()
            if (settings.settings.first().offlineMode) return Result.success()
            val configuredIds = entryPoint.serverRepository().servers.first().map { it.id }
            val activeSourceIds = entryPoint.optionalSourceRegistry().orElse(null)?.sources?.value?.map { it.serverId }.orEmpty()
            val serverIds = (configuredIds + activeSourceIds).distinct()
            entryPoint.offlineSyncDelivery().drain(serverIds) { !settings.settings.first().offlineMode }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            OfflineSyncDelivery.Outcome.RETRY
        }

        return try {
            when (outcome) {
                OfflineSyncDelivery.Outcome.COMPLETE -> Unit
                OfflineSyncDelivery.Outcome.MORE -> WorkManagerOfflineSyncScheduler.enqueue(applicationContext)
                OfflineSyncDelivery.Outcome.RETRY -> {
                    if (retryLane) return Result.retry()
                    // Fresh commits and healthy servers can run while failed requests back off.
                    WorkManagerOfflineSyncScheduler.enqueue(applicationContext, retryLane = true)
                }
            }
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            Result.retry()
        }
    }

    companion object {
        const val UNIQUE_WORK_NAME = "amplayer_offline_sync_mutations"
    }
}
