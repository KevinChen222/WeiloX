package com.amplayer.navidrome.update

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.amplayer.navidrome.data.AppUiPreferencesRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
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
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch

@HiltViewModel
class AppUpdateViewModel internal constructor(
    private val repository: AppUpdateRepository,
    private val installer: AppUpdateInstaller,
    private val includePrereleasesFlow: Flow<Boolean>,
    private val autoCheckGate: AppUpdateAutoCheckGate,
    scopeOverride: CoroutineScope?,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val nowEpochMs: () -> Long = System::currentTimeMillis,
    private val versionTracker: AppUpdateVersionTracker = NoOpAppUpdateVersionTracker,
    private val automationState: AppUpdateAutomationState = AppUpdateAutomationState(),
) : ViewModel() {

    @Inject
    constructor(
        repository: AppUpdateRepository,
        installer: AppUpdateInstaller,
        uiPreferencesRepository: AppUiPreferencesRepository,
        autoCheckGate: AppUpdateAutoCheckGate,
        versionTracker: AppUpdateVersionTracker,
        automationState: AppUpdateAutomationState,
    ) : this(
        repository = repository,
        installer = installer,
        includePrereleasesFlow = uiPreferencesRepository.preferences
            .map { it.includePrereleaseUpdates }
            .distinctUntilChanged(),
        autoCheckGate = autoCheckGate,
        scopeOverride = null,
        versionTracker = versionTracker,
        automationState = automationState,
    )

    private val scope: CoroutineScope = scopeOverride ?: viewModelScope
    private val _uiState = MutableStateFlow(
        AppUpdateUiState(currentVersionName = repository.currentVersionName),
    )
    val uiState: StateFlow<AppUpdateUiState> = _uiState.asStateFlow()

    private val _events = Channel<AppUpdateEvent>(capacity = Channel.BUFFERED)
    val events: Flow<AppUpdateEvent> = _events.receiveAsFlow()

    private val checkInFlight = AtomicBoolean(false)
    private val launchHandled = AtomicBoolean(false)
    private var deferAutoCheckAfterUpgradeNotice: Boolean = false
    private var downloadJob: Job? = null
    private var dismissedTagInSession: String? = null
    private var cachedDownloadedApk: CachedApk? = null

    private data class CachedApk(
        val tagName: String,
        val apkFile: File,
        val checksumVerified: Boolean,
    )

    init {
        automationState.updateFromDialogState(AppUpdateDialogState.Hidden)
        scope.launch {
            includePrereleasesFlow.collect { includePrereleases ->
                if (!includePrereleases) {
                    updateUiState { current ->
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
     * Startup entry point: evaluates whether this launch is the first open after an upgrade
     * (displaying the one-shot "Update Successful" dialog first) and otherwise triggers the
     * silent cooldown-gated background update check.
     */
    fun onAppLaunch() {
        if (!launchHandled.compareAndSet(false, true)) return
        scope.launch {
            val notice = versionTracker.evaluateLaunch()
            if (notice != null) {
                deferAutoCheckAfterUpgradeNotice = true
                updateUiState { current ->
                    if (current.dialogState is AppUpdateDialogState.Hidden) {
                        current.copy(
                            dialogState = AppUpdateDialogState.UpdateSucceeded(
                                versionName = notice.versionName,
                                isPrerelease = notice.isPrerelease,
                                releaseNotes = notice.releaseNotes,
                            ),
                        )
                    } else {
                        current
                    }
                }
            } else {
                triggerAutoCheckIfNeeded()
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
        performCheck(isManual = true)
    }

    private fun performCheck(isManual: Boolean) {
        if (!checkInFlight.compareAndSet(false, true)) return
        scope.launch {
            if (isManual) {
                updateUiState { it.copy(checkStatus = UpdateCheckStatus.Checking) }
            }
            try {
                val includePrereleases = includePrereleasesFlow.first()
                when (val result = repository.checkForUpdate(includePrereleases)) {
                    is UpdateCheckResult.UpdateAvailable -> handleUpdateAvailable(result.release, isManual)
                    is UpdateCheckResult.UpToDate -> handleUpToDate(result, isManual)
                    is UpdateCheckResult.Failed -> {
                        if (isManual) {
                            updateUiState {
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

    private fun handleUpdateAvailable(release: AppUpdateRelease, isManual: Boolean) {
        if (isManual) {
            dismissedTagInSession = null
        }
        val cached = cachedDownloadedApk
            ?.takeIf { it.tagName == release.tagName && it.apkFile.isFile }
        val shouldShowDialog = isManual || dismissedTagInSession != release.tagName
        updateUiState { current ->
            val nextDialog = when {
                !shouldShowDialog -> current.dialogState
                current.dialogState is AppUpdateDialogState.Downloading -> current.dialogState
                !isManual && current.dialogState is AppUpdateDialogState.UpdateSucceeded -> current.dialogState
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

    private fun handleUpToDate(result: UpdateCheckResult.UpToDate, isManual: Boolean) {
        val checkedAt = nowEpochMs()
        if (!isManual) {
            updateUiState { it.copy(checkStatus = UpdateCheckStatus.UpToDate(checkedAt)) }
            return
        }
        val summary = result.currentRelease
        val versionName = summary?.versionName?.takeIf { it.isNotBlank() } ?: result.currentVersion
        val isPrerelease = summary?.isPrerelease ?: false
        val remoteNotes = ReleaseNotesParser.extractUserFacingNotes(summary?.releaseNotes)
        val resolvedNotes = remoteNotes.ifBlank { versionTracker.loadBundledReleaseNotes() }
        updateUiState {
            it.copy(
                checkStatus = UpdateCheckStatus.UpToDate(checkedAt),
                dialogState = AppUpdateDialogState.UpToDate(
                    versionName = versionName,
                    isPrerelease = isPrerelease,
                    releaseNotes = resolvedNotes,
                ),
            )
        }
    }

    /**
     * Dismisses the update dialog ("Later" / "Got It" / outside tap / back) without downloading.
     * Acknowledges one-shot upgrade notices and suppresses repeat auto-prompts in the same session.
     */
    fun dismissDialog() {
        val current = _uiState.value.dialogState
        if (current is AppUpdateDialogState.Downloading) {
            return
        }
        if (current is AppUpdateDialogState.UpdateAvailable) {
            dismissedTagInSession = current.release.tagName
        }
        updateUiState { it.copy(dialogState = AppUpdateDialogState.Hidden) }
        if (current is AppUpdateDialogState.UpdateSucceeded) {
            val shouldRunDeferredAutoCheck = deferAutoCheckAfterUpgradeNotice
            deferAutoCheckAfterUpgradeNotice = false
            scope.launch {
                versionTracker.acknowledgeUpgradeNotice()
                if (shouldRunDeferredAutoCheck) {
                    triggerAutoCheckIfNeeded()
                }
            }
        }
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
            scope.launch {
                versionTracker.recordPendingInstall(release)
                proceedToInstallOrRequestPermission(
                    release = release,
                    apkFile = cached.apkFile,
                    checksumVerified = cached.checksumVerified,
                )
            }
            return
        }

        downloadJob?.cancel()
        val initialProgress = ApkDownloadProgress(
            downloadedBytes = 0L,
            totalBytes = release.apkAsset.sizeBytes.takeIf { it > 0L } ?: -1L,
        )
        updateUiState {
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
                    updateUiState { current ->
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
                        // Persist downloaded release notes before PackageInstaller can terminate this process.
                        versionTracker.recordPendingInstall(release)
                        proceedToInstallOrRequestPermission(
                            release = release,
                            apkFile = result.apkFile,
                            checksumVerified = result.checksumVerified,
                        )
                    }

                    is ApkDownloadResult.Failed -> {
                        updateUiState {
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
        updateUiState { current ->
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
                updateUiState { it.copy(dialogState = AppUpdateDialogState.Hidden) }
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
            updateUiState {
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
            updateUiState {
                it.copy(
                    dialogState = AppUpdateDialogState.Error(
                        release = release,
                        error = UpdateError(UpdateErrorKind.STORAGE_ERROR, detail = "Cached APK missing"),
                    ),
                )
            }
            return
        }
        proceedToInstallOrRequestPermission(release, apkFile, checksumVerified)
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
            updateUiState {
                it.copy(
                    dialogState = AppUpdateDialogState.ReadyToInstall(
                        release = release,
                        apkFile = apkFile,
                        checksumVerified = checksumVerified,
                    ),
                )
            }
            launchApkInstall(release, apkFile)
        } else {
            updateUiState {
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

    private fun launchApkInstall(release: AppUpdateRelease, apkFile: File) {
        installer.launchInstall(apkFile).onFailure { cause ->
            val error = UpdateError(UpdateErrorKind.INSTALL_UNAVAILABLE, detail = cause.message)
            updateUiState {
                it.copy(dialogState = AppUpdateDialogState.Error(release = release, error = error))
            }
            _events.trySend(AppUpdateEvent.InstallLaunchFailed(error))
        }
    }

    private fun updateUiState(transform: (AppUpdateUiState) -> AppUpdateUiState) {
        val updated = _uiState.updateAndGet(transform)
        automationState.updateFromDialogState(updated.dialogState)
    }

    override fun onCleared() {
        downloadJob?.cancel()
        automationState.updateFromDialogState(AppUpdateDialogState.Hidden)
        super.onCleared()
    }
}
