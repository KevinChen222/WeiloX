package com.amplayer.navidrome.update

import java.io.File
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Process-scoped cooldown gate ensuring automatic startup update checks execute at most once
 * per process (or after [cooldownMs] elapses), never nagging users across Activity recreations.
 */
@Singleton
class AppUpdateAutoCheckGate @Inject constructor() {
    private val lastAttemptEpochMs = AtomicLong(NEVER)

    fun tryClaim(nowEpochMs: Long, cooldownMs: Long = DEFAULT_COOLDOWN_MS): Boolean {
        while (true) {
            val prev = lastAttemptEpochMs.get()
            if (prev != NEVER && nowEpochMs - prev < cooldownMs) {
                return false
            }
            if (lastAttemptEpochMs.compareAndSet(prev, nowEpochMs)) {
                return true
            }
        }
    }

    companion object {
        private const val NEVER: Long = Long.MIN_VALUE
        const val DEFAULT_COOLDOWN_MS: Long = 6L * 60L * 60L * 1000L
    }
}

/**
 * Singleton state bridge exposing the active update dialog kind to `/v1/state` automation snapshots
 * without coupling [com.amplayer.navidrome.automation.AppAutomationStateProvider] to ViewModels.
 */
@Singleton
class AppUpdateAutomationState @Inject constructor() {
    @Volatile
    var dialogKind: String = KIND_NONE
        private set

    fun updateFromDialogState(state: AppUpdateDialogState) {
        dialogKind = mapDialogKind(state)
    }

    companion object {
        const val KIND_NONE: String = "none"
        const val KIND_AVAILABLE: String = "available"
        const val KIND_UP_TO_DATE: String = "up_to_date"
        const val KIND_SUCCEEDED: String = "succeeded"
        const val KIND_DOWNLOADING: String = "downloading"
        const val KIND_PERMISSION_REQUIRED: String = "permission_required"
        const val KIND_READY_TO_INSTALL: String = "ready_to_install"
        const val KIND_ERROR: String = "error"

        fun mapDialogKind(state: AppUpdateDialogState): String = when (state) {
            AppUpdateDialogState.Hidden -> KIND_NONE
            is AppUpdateDialogState.UpdateAvailable -> KIND_AVAILABLE
            is AppUpdateDialogState.UpToDate -> KIND_UP_TO_DATE
            is AppUpdateDialogState.UpdateSucceeded -> KIND_SUCCEEDED
            is AppUpdateDialogState.Downloading -> KIND_DOWNLOADING
            is AppUpdateDialogState.PermissionRequired -> KIND_PERMISSION_REQUIRED
            is AppUpdateDialogState.ReadyToInstall -> KIND_READY_TO_INSTALL
            is AppUpdateDialogState.Error -> KIND_ERROR
        }
    }
}

sealed interface UpdateCheckStatus {
    data object Idle : UpdateCheckStatus
    data object Checking : UpdateCheckStatus
    data class UpToDate(val checkedAtEpochMs: Long) : UpdateCheckStatus
    data class UpdateAvailable(val release: AppUpdateRelease) : UpdateCheckStatus
    data class Failed(val error: UpdateError) : UpdateCheckStatus
}

sealed interface AppUpdateDialogState {
    data object Hidden : AppUpdateDialogState
    data class UpdateAvailable(val release: AppUpdateRelease) : AppUpdateDialogState
    data class UpToDate(
        val versionName: String,
        val isPrerelease: Boolean,
        val releaseNotes: String,
    ) : AppUpdateDialogState

    data class UpdateSucceeded(
        val versionName: String,
        val isPrerelease: Boolean?,
        val releaseNotes: String,
    ) : AppUpdateDialogState

    data class Downloading(
        val release: AppUpdateRelease,
        val progress: ApkDownloadProgress,
    ) : AppUpdateDialogState

    data class PermissionRequired(
        val release: AppUpdateRelease,
        val apkFile: File,
        val checksumVerified: Boolean,
    ) : AppUpdateDialogState

    data class ReadyToInstall(
        val release: AppUpdateRelease,
        val apkFile: File,
        val checksumVerified: Boolean,
    ) : AppUpdateDialogState

    data class Error(
        val release: AppUpdateRelease?,
        val error: UpdateError,
    ) : AppUpdateDialogState
}

data class AppUpdateUiState(
    val currentVersionName: String,
    val checkStatus: UpdateCheckStatus = UpdateCheckStatus.Idle,
    val dialogState: AppUpdateDialogState = AppUpdateDialogState.Hidden,
)

sealed interface AppUpdateEvent {
    data class CheckFailed(val error: UpdateError) : AppUpdateEvent
    data class InstallLaunchFailed(val error: UpdateError) : AppUpdateEvent
}
