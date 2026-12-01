package com.amplayer.navidrome.core.playback.sync

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.Operation
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.await
import androidx.work.workDataOf
import com.amplayer.navidrome.core.playback.PlaybackSettingsRepository
import com.amplayer.navidrome.core.subsonic.ServerRepository
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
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
) : OfflineSyncScheduler {
    private val started = AtomicBoolean()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun scheduleSync() {
        attemptSync { enqueue(context) }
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
        scope.launch {
            settingsRepository.settings.map { it.offlineMode }.distinctUntilChanged()
                .filter { !it }
                .collect { scheduleSync() }
        }
    }

    companion object {
        private const val INITIAL_BACKOFF_SECONDS = 15L
        const val RETRY_LANE = "retry_lane"
        private val connected = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

        fun enqueue(context: Context, retryLane: Boolean = false): Operation {
            val request = OneTimeWorkRequestBuilder<OfflineSyncWorker>()
                .setConstraints(connected)
                .setInputData(workDataOf(RETRY_LANE to retryLane))
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, INITIAL_BACKOFF_SECONDS, TimeUnit.SECONDS)
                .apply { if (retryLane) setInitialDelay(INITIAL_BACKOFF_SECONDS, TimeUnit.SECONDS) }
                .build()
            val name = OfflineSyncWorker.UNIQUE_WORK_NAME + if (retryLane) "_retry" else ""
            // A wakeup after a worker's final empty read still gets its own pass.
            return WorkManager.getInstance(context).enqueueUniqueWork(name, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
        }
    }
}

@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface OfflineSyncWorkerEntryPoint {
    fun serverRepository(): ServerRepository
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
            val serverIds = entryPoint.serverRepository().servers.first().map { it.id }
            entryPoint.offlineSyncDelivery().drain(serverIds) { !settings.settings.first().offlineMode }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            OfflineSyncDelivery.Outcome.RETRY
        }

        return try {
            when (outcome) {
                OfflineSyncDelivery.Outcome.COMPLETE -> Unit
                OfflineSyncDelivery.Outcome.MORE -> WorkManagerOfflineSyncScheduler.enqueue(applicationContext).await()
                OfflineSyncDelivery.Outcome.RETRY -> {
                    if (retryLane) return Result.retry()
                    // Fresh commits and healthy servers can run while failed requests back off.
                    WorkManagerOfflineSyncScheduler.enqueue(applicationContext, retryLane = true).await()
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
