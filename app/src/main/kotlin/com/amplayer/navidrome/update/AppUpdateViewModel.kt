package com.amplayer.navidrome.update

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.amplayer.navidrome.data.AppUiPreferencesRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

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
    data object UpToDate : AppUpdateEvent
    data class CheckFailed(val error: UpdateError) : AppUpdateEvent
    data class InstallLaunchFailed(val error: UpdateError) : AppUpdateEvent
}

@HiltViewModel
class AppUpdateViewModel internal constructor(
    private val repository: AppUpdateRepository,
    private val installer: AppUpdateInstaller,
    private val includePrereleasesFlow: Flow<Boolean>,
    private val autoCheckGate: AppUpdateAutoCheckGate,
    scopeOverride: CoroutineScope?,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val nowEpochMs: () -> Long = System::currentTimeMillis,
) : ViewModel() {

    @Inject
    constructor(
        repository: AppUpdateRepository,
        installer: AppUpdateInstaller,
        uiPreferencesRepository: AppUiPreferencesRepository,
        autoCheckGate: AppUpdateAutoCheckGate,
    ) : this(
        repository = repository,
        installer = installer,
        includePrereleasesFlow = uiPreferencesRepository.preferences
            .map { it.includePrereleaseUpdates }
            .distinctUntilChanged(),
        autoCheckGate = autoCheckGate,
        scopeOverride = null,
    )

    private val scope: CoroutineScope = scopeOverride ?: viewModelScope
    private val _uiState = MutableStateFlow(
        AppUpdateUiState(currentVersionName = repository.currentVersionName),
    )
    val uiState: StateFlow<AppUpdateUiState> = _uiState.asStateFlow()

    private val _events = Channel<AppUpdateEvent>(capacity = Channel.BUFFERED)
    val events: Flow<AppUpdateEvent> = _events.receiveAsFlow()

    private val checkInFlight = AtomicBoolean(false)
    private var downloadJob: Job? = null
    private var dismissedTagInSession: String? = null
    private var cachedDownloadedApk: CachedApk? = null

    private data class CachedApk(
        val tagName: String,
        val apkFile: File,
        val checksumVerified: Boolean,
    )

    init {
        scope.launch {
            includePrereleasesFlow.collect { includePrereleases ->
                if (!includePrereleases) {
                    _uiState.update { current ->
                        val nextStatus = when (val status = current.checkStatus) {
                            is UpdateCheckStatus.UpdateAvailable if status.release.isPrerelease ->
                                UpdateCheckStatus.Idle
                            else -> status
                        }
                        val nextDialog = when (val dialog = current.dialogState) {
                            is AppUpdateDialogState.UpdateAvailable if dialog.release.isPrerelease ->
                                AppUpdateDialogState.Hidden
                            else -> dialog
                        }
                        current.copy(checkStatus = nextStatus, dialogState = nextDialog)
                    }
                }
            }
        }
    }

    /**
     * Performs a non-blocking startup check at most once per process/cooldown.
     * Network/API failures stay completely silent so offline users are never nagged.
     */
    fun triggerAutoCheckIfNeeded() {
        if (!autoCheckGate.tryClaim(nowEpochMs())) return
        performCheck(isManual = false)
    }

    /**
     * Explicit user-initiated check from Settings -> About -> Check for Updates.
     */
    fun checkForUpdatesManually() {
        val currentDialog = _uiState.value.dialogState
        if (currentDialog is AppUpdateDialogState.Downloading ||
            currentDialog is AppUpdateDialogState.ReadyToInstall ||
            currentDialog is AppUpdateDialogState.PermissionRequired
        ) {
            return
        }
        // If we already finished downloading a valid APK in this session and the user had closed
        // the dialog, let a manual check verify fresh releases (or reopen if same).
        performCheck(isManual = true)
    }

    private fun performCheck(isManual: Boolean) {
        if (!checkInFlight.compareAndSet(false, true)) return
        scope.launch {
            if (isManual) {
                _uiState.update { it.copy(checkStatus = UpdateCheckStatus.Checking) }
            }
            try {
                val includePrereleases = includePrereleasesFlow.first()
                when (val result = repository.checkForUpdate(includePrereleases)) {
                    is UpdateCheckResult.UpdateAvailable -> {
                        val release = result.release
                        if (isManual) {
                            dismissedTagInSession = null
                        }
                        val cached = cachedDownloadedApk
                            ?.takeIf { it.tagName == release.tagName && it.apkFile.isFile }
                        val shouldShowDialog = isManual || dismissedTagInSession != release.tagName
                        _uiState.update { current ->
                            val nextDialog = when {
                                !shouldShowDialog -> current.dialogState
                                current.dialogState is AppUpdateDialogState.Downloading -> current.dialogState
                                cached != null -> {
                                    if (installer.canRequestPackageInstalls()) {
                                        AppUpdateDialogState.ReadyToInstall(
                                            release = release,
                                            apkFile = cached.apkFile,
                                            checksumVerified = cached.checksumVerified,
                                        )
                                    } else {
                                        AppUpdateDialogState.PermissionRequired(
                                            release = release,
                                            apkFile = cached.apkFile,
                                            checksumVerified = cached.checksumVerified,
                                        )
                                    }
                                }
                                else -> AppUpdateDialogState.UpdateAvailable(release)
                            }
                            current.copy(
                                checkStatus = UpdateCheckStatus.UpdateAvailable(release),
                                dialogState = nextDialog,
                            )
                        }
                    }

                    is UpdateCheckResult.UpToDate -> {
                        _uiState.update {
                            it.copy(checkStatus = UpdateCheckStatus.UpToDate(nowEpochMs()))
                        }
                        if (isManual) {
                            _events.trySend(AppUpdateEvent.UpToDate)
                        }
                    }

                    is UpdateCheckResult.Failed -> {
                        if (isManual) {
                            _uiState.update {
                                it.copy(checkStatus = UpdateCheckStatus.Failed(result.error))
                            }
                            _events.trySend(AppUpdateEvent.CheckFailed(result.error))
                        }
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } finally {
                checkInFlight.set(false)
            }
        }
    }

    /**
     * Dismisses the update dialog ("Later" / outside tap / back) without starting any download.
     * Records the dismissed tag so automatic checks do not re-prompt in the same session.
     */
    fun dismissDialog() {
        val current = _uiState.value.dialogState
        if (current is AppUpdateDialogState.Downloading) {
            return
        }
        if (current is AppUpdateDialogState.UpdateAvailable) {
            dismissedTagInSession = current.release.tagName
        }
        _uiState.update { it.copy(dialogState = AppUpdateDialogState.Hidden) }
    }

    /**
     * Starts streaming download for the currently presented release (or retries a failed download).
     */
    fun confirmUpdateAndDownload() {
        val release = when (val state = _uiState.value.dialogState) {
            is AppUpdateDialogState.UpdateAvailable -> state.release
            is AppUpdateDialogState.Error -> state.release
            else -> null
        } ?: return

        val cached = cachedDownloadedApk
            ?.takeIf { it.tagName == release.tagName && it.apkFile.isFile }
        if (cached != null) {
            proceedToInstallOrRequestPermission(
                release = release,
                apkFile = cached.apkFile,
                checksumVerified = cached.checksumVerified,
            )
            return
        }

        downloadJob?.cancel()
        val initialProgress = ApkDownloadProgress(
            downloadedBytes = 0L,
            totalBytes = release.apkAsset.sizeBytes.takeIf { it > 0L } ?: -1L,
        )
        _uiState.update {
            it.copy(
                dialogState = AppUpdateDialogState.Downloading(
                    release = release,
                    progress = initialProgress,
                ),
            )
        }

        downloadJob = scope.launch(ioDispatcher) {
            try {
                val result = repository.downloadApk(release) { progress ->
                    _uiState.update { current ->
                        val active = current.dialogState
                        if (active is AppUpdateDialogState.Downloading && active.release.tagName == release.tagName) {
                            current.copy(dialogState = active.copy(progress = progress))
                        } else {
                            current
                        }
                    }
                }
                when (result) {
                    is ApkDownloadResult.Success -> {
                        cachedDownloadedApk = CachedApk(
                            tagName = release.tagName,
                            apkFile = result.apkFile,
                            checksumVerified = result.checksumVerified,
                        )
                        proceedToInstallOrRequestPermission(
                            release = release,
                            apkFile = result.apkFile,
                            checksumVerified = result.checksumVerified,
                        )
                    }

                    is ApkDownloadResult.Failed -> {
                        _uiState.update {
                            it.copy(
                                dialogState = AppUpdateDialogState.Error(
                                    release = release,
                                    error = result.error,
                                ),
                            )
                        }
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            }
        }
    }

    /**
     * Cancels an active download immediately and closes the dialog.
     */
    fun cancelDownload() {
        downloadJob?.cancel()
        downloadJob = null
        _uiState.update { current ->
            if (current.dialogState is AppUpdateDialogState.Downloading) {
                current.copy(dialogState = AppUpdateDialogState.Hidden)
            } else {
                current
            }
        }
    }

    /**
     * Retries after an error (re-downloads if a release was selected, otherwise re-checks).
     */
    fun retry() {
        val current = _uiState.value.dialogState
        if (current is AppUpdateDialogState.Error) {
            if (current.release != null) {
                confirmUpdateAndDownload()
            } else {
                _uiState.update { it.copy(dialogState = AppUpdateDialogState.Hidden) }
                checkForUpdatesManually()
            }
        }
    }

    /**
     * Opens Android's "Install unknown apps" settings screen for WeiloX.
     */
    fun openUnknownAppSourcesSettings() {
        installer.openUnknownAppSourcesSettings().onFailure { cause ->
            val release = when (val state = _uiState.value.dialogState) {
                is AppUpdateDialogState.PermissionRequired -> state.release
                is AppUpdateDialogState.ReadyToInstall -> state.release
                else -> null
            }
            val error = UpdateError(UpdateErrorKind.INSTALL_UNAVAILABLE, detail = cause.message)
            _uiState.update {
                it.copy(dialogState = AppUpdateDialogState.Error(release = release, error = error))
            }
        }
    }

    /**
     * Launches Android's APK installer for the downloaded APK without re-downloading.
     */
    fun installDownloadedApk() {
        val (release, apkFile, checksumVerified) = when (val state = _uiState.value.dialogState) {
            is AppUpdateDialogState.ReadyToInstall -> Triple(state.release, state.apkFile, state.checksumVerified)
            is AppUpdateDialogState.PermissionRequired -> Triple(state.release, state.apkFile, state.checksumVerified)
            else -> return
        }
        if (!apkFile.isFile) {
            cachedDownloadedApk = null
            _uiState.update {
                it.copy(
                    dialogState = AppUpdateDialogState.Error(
                        release = release,
                        error = UpdateError(UpdateErrorKind.STORAGE_ERROR, detail = "Cached APK missing"),
                    ),
                )
            }
            return
        }
        if (!installer.canRequestPackageInstalls()) {
            _uiState.update {
                it.copy(
                    dialogState = AppUpdateDialogState.PermissionRequired(
                        release = release,
                        apkFile = apkFile,
                        checksumVerified = checksumVerified,
                    ),
                )
            }
            return
        }
        _uiState.update {
            it.copy(
                dialogState = AppUpdateDialogState.ReadyToInstall(
                    release = release,
                    apkFile = apkFile,
                    checksumVerified = checksumVerified,
                ),
            )
        }
        installer.launchInstall(apkFile).onFailure { cause ->
            val error = UpdateError(UpdateErrorKind.INSTALL_UNAVAILABLE, detail = cause.message)
            _uiState.update {
                it.copy(dialogState = AppUpdateDialogState.Error(release = release, error = error))
            }
            _events.trySend(AppUpdateEvent.InstallLaunchFailed(error))
        }
    }

    /**
     * Invoked when the app returns to the foreground (e.g. after granting "Install unknown apps").
     * Automatically continues to Android's package installer without re-downloading.
     */
    fun onAppResumed() {
        val state = _uiState.value.dialogState
        if (state is AppUpdateDialogState.PermissionRequired &&
            state.apkFile.isFile &&
            installer.canRequestPackageInstalls()
        ) {
            installDownloadedApk()
        }
    }

    private fun proceedToInstallOrRequestPermission(
        release: AppUpdateRelease,
        apkFile: File,
        checksumVerified: Boolean,
    ) {
        if (installer.canRequestPackageInstalls()) {
            _uiState.update {
                it.copy(
                    dialogState = AppUpdateDialogState.ReadyToInstall(
                        release = release,
                        apkFile = apkFile,
                        checksumVerified = checksumVerified,
                    ),
                )
            }
            installer.launchInstall(apkFile).onFailure { cause ->
                val error = UpdateError(UpdateErrorKind.INSTALL_UNAVAILABLE, detail = cause.message)
                _uiState.update {
                    it.copy(dialogState = AppUpdateDialogState.Error(release = release, error = error))
                }
                _events.trySend(AppUpdateEvent.InstallLaunchFailed(error))
            }
        } else {
            _uiState.update {
                it.copy(
                    dialogState = AppUpdateDialogState.PermissionRequired(
                        release = release,
                        apkFile = apkFile,
                        checksumVerified = checksumVerified,
                    ),
                )
            }
        }
    }

    override fun onCleared() {
        downloadJob?.cancel()
        super.onCleared()
    }
}
