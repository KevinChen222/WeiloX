package com.amplayer.navidrome.update

import com.amplayer.navidrome.automation.AppAutomationStateProvider
import com.amplayer.navidrome.automation.ui.RegisteredLocalOverlay
import com.amplayer.navidrome.automation.ui.UiAutomationRegistry
import com.amplayer.navidrome.automation.ui.isTargetOccludedByShellState
import com.amplayer.navidrome.core.automation.registry.NavigationRegistry
import com.amplayer.navidrome.core.automation.registry.TargetRegistry
import com.amplayer.navidrome.core.playback.PlaybackUiState
import com.amplayer.navidrome.ui.navigation.AppShellModalOverlay
import com.amplayer.navidrome.ui.settings.SettingsAutomationContributor
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class AppUpdateViewModelTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private class FakeUpdateRepository(
        override val currentVersionName: String = "2.0.63",
    ) : AppUpdateRepository {
        var checkCalls: Int = 0
        var lastIncludePrereleases: Boolean? = null
        var downloadCalls: Int = 0
        var nextCheckResult: UpdateCheckResult = UpdateCheckResult.UpToDate(currentVersionName)
        var downloadHandler: suspend (AppUpdateRelease, (ApkDownloadProgress) -> Unit) -> ApkDownloadResult =
            { _, _ -> ApkDownloadResult.Failed(UpdateError(UpdateErrorKind.NETWORK)) }

        override suspend fun checkForUpdate(includePrereleases: Boolean): UpdateCheckResult {
            checkCalls++
            lastIncludePrereleases = includePrereleases
            return nextCheckResult
        }

        override suspend fun downloadApk(
            release: AppUpdateRelease,
            onProgress: (ApkDownloadProgress) -> Unit,
        ): ApkDownloadResult {
            downloadCalls++
            return downloadHandler(release, onProgress)
        }
    }

    private class FakeUpdateInstaller(
        var canInstall: Boolean = true,
    ) : AppUpdateInstaller {
        val launchedApkFiles = mutableListOf<File>()
        var openSettingsCalls: Int = 0

        override fun canRequestPackageInstalls(): Boolean = canInstall

        override fun launchInstall(apkFile: File): Result<Unit> {
            launchedApkFiles += apkFile
            return Result.success(Unit)
        }

        override fun openUnknownAppSourcesSettings(): Result<Unit> {
            openSettingsCalls++
            return Result.success(Unit)
        }
    }

    private class FakeVersionTracker(
        var nextNotice: PostUpgradeNotice? = null,
        var bundledNotes: String = "- 内置中文日志",
    ) : AppUpdateVersionTracker {
        var acknowledgeCalls: Int = 0
        val recordedPendingInstalls = mutableListOf<AppUpdateRelease>()

        override suspend fun evaluateLaunch(): PostUpgradeNotice? =
            if (acknowledgeCalls > 0) null else nextNotice

        override suspend fun acknowledgeUpgradeNotice() {
            acknowledgeCalls++
            nextNotice = null
        }

        override suspend fun recordPendingInstall(release: AppUpdateRelease) {
            recordedPendingInstalls += release
        }

        override fun loadBundledReleaseNotes(): String = bundledNotes
    }

    @Test
    fun `auto-check runs once per cooldown, stays silent on network error, and Later never downloads`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val repo = FakeUpdateRepository()
        val installer = FakeUpdateInstaller()
        val betaPref = MutableStateFlow(false)
        val gate = AppUpdateAutoCheckGate()
        var nowMs = 1_000_000L

        repo.nextCheckResult = UpdateCheckResult.Failed(UpdateError(UpdateErrorKind.NETWORK))

        val vm = AppUpdateViewModel(
            repository = repo,
            installer = installer,
            includePrereleasesFlow = betaPref,
            autoCheckGate = gate,
            scopeOverride = scope,
            ioDispatcher = dispatcher,
            nowEpochMs = { nowMs },
        )

        // First auto-check fails silently (no dialog, status remains Idle)
        vm.triggerAutoCheckIfNeeded()
        scope.advanceUntilIdle()
        assertEquals(1, repo.checkCalls)
        assertEquals(AppUpdateDialogState.Hidden, vm.uiState.value.dialogState)
        assertEquals(UpdateCheckStatus.Idle, vm.uiState.value.checkStatus)

        // Second auto-check within cooldown is skipped
        vm.triggerAutoCheckIfNeeded()
        scope.advanceUntilIdle()
        assertEquals(1, repo.checkCalls)

        // After cooldown elapses, auto-check finds an update and opens dialog
        nowMs += AppUpdateAutoCheckGate.DEFAULT_COOLDOWN_MS + 1L
        val release = sampleRelease(tag = "v2.0.64")
        repo.nextCheckResult = UpdateCheckResult.UpdateAvailable(release)

        vm.triggerAutoCheckIfNeeded()
        scope.advanceUntilIdle()
        assertEquals(2, repo.checkCalls)
        assertEquals(AppUpdateDialogState.UpdateAvailable(release), vm.uiState.value.dialogState)

        // Pressing "Later" dismisses dialog WITHOUT downloading, and suppresses repeat auto-prompt
        vm.dismissDialog()
        scope.advanceUntilIdle()
        assertEquals(0, repo.downloadCalls)
        assertEquals(AppUpdateDialogState.Hidden, vm.uiState.value.dialogState)
        assertEquals(UpdateCheckStatus.UpdateAvailable(release), vm.uiState.value.checkStatus)

        // Even after another cooldown, auto-check does not re-prompt the same dismissed tag in this session
        nowMs += AppUpdateAutoCheckGate.DEFAULT_COOLDOWN_MS + 1L
        vm.triggerAutoCheckIfNeeded()
        scope.advanceUntilIdle()
        assertEquals(AppUpdateDialogState.Hidden, vm.uiState.value.dialogState)

        // Explicit manual check overrides Later suppression and opens dialog again
        vm.checkForUpdatesManually()
        scope.advanceUntilIdle()
        assertEquals(AppUpdateDialogState.UpdateAvailable(release), vm.uiState.value.dialogState)
        assertEquals(0, repo.downloadCalls)
    }

    @Test
    fun `confirm downloads with progress, records pending install, handles permission, and auto-continues`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val repo = FakeUpdateRepository()
        val installer = FakeUpdateInstaller(canInstall = false)
        val tracker = FakeVersionTracker()
        val automationState = AppUpdateAutomationState()
        val release = sampleRelease(tag = "v2.0.64")
        val downloadedFile = File(tempFolder.root, "WeiloX-v2.0.64-arm64-v8a-release.apk").apply {
            writeBytes("apk".toByteArray())
        }
        val finishDownload = CompletableDeferred<Unit>()

        repo.nextCheckResult = UpdateCheckResult.UpdateAvailable(release)
        repo.downloadHandler = { _, onProgress ->
            onProgress(ApkDownloadProgress(500L, 1000L))
            finishDownload.await()
            onProgress(ApkDownloadProgress(1000L, 1000L))
            ApkDownloadResult.Success(downloadedFile, "a".repeat(64), checksumVerified = true)
        }

        val vm = AppUpdateViewModel(
            repository = repo,
            installer = installer,
            includePrereleasesFlow = MutableStateFlow(false),
            autoCheckGate = AppUpdateAutoCheckGate(),
            scopeOverride = scope,
            ioDispatcher = dispatcher,
            versionTracker = tracker,
            automationState = automationState,
        )

        vm.checkForUpdatesManually()
        scope.advanceUntilIdle()
        assertTrue(vm.uiState.value.dialogState is AppUpdateDialogState.UpdateAvailable)
        assertEquals(AppUpdateAutomationState.KIND_AVAILABLE, automationState.dialogKind)

        // Confirm starts download and reflects live progress
        vm.confirmUpdateAndDownload()
        scope.advanceUntilIdle()
        val downloading = vm.uiState.value.dialogState as AppUpdateDialogState.Downloading
        assertEquals(50, downloading.progress.percent)
        assertEquals(1, repo.downloadCalls)
        assertEquals(AppUpdateAutomationState.KIND_DOWNLOADING, automationState.dialogKind)

        // Complete download while permission is NOT granted -> PermissionRequired & pending install persisted
        finishDownload.complete(Unit)
        scope.advanceUntilIdle()
        assertTrue(vm.uiState.value.dialogState is AppUpdateDialogState.PermissionRequired)
        assertTrue(installer.launchedApkFiles.isEmpty())
        assertEquals(listOf(release), tracker.recordedPendingInstalls)

        // User opens unknown-app-sources settings, grants permission, and returns to app
        vm.openUnknownAppSourcesSettings()
        assertEquals(1, installer.openSettingsCalls)

        installer.canInstall = true
        vm.onAppResumed()
        scope.advanceUntilIdle()

        assertTrue(vm.uiState.value.dialogState is AppUpdateDialogState.ReadyToInstall)
        assertEquals(listOf(downloadedFile), installer.launchedApkFiles)
        assertEquals("Should not re-download after permission grant", 1, repo.downloadCalls)
    }

    @Test
    fun `retry after download failure restarts download and succeeds`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val repo = FakeUpdateRepository()
        val installer = FakeUpdateInstaller(canInstall = true)
        val automationState = AppUpdateAutomationState()
        val release = sampleRelease(tag = "v2.0.64")
        val downloadedFile = File(tempFolder.root, "WeiloX-v2.0.64-arm64-v8a-release.apk").apply {
            writeBytes("apk".toByteArray())
        }

        repo.nextCheckResult = UpdateCheckResult.UpdateAvailable(release)
        var attempt = 0
        repo.downloadHandler = { _, _ ->
            attempt++
            if (attempt == 1) {
                ApkDownloadResult.Failed(UpdateError(UpdateErrorKind.TIMEOUT))
            } else {
                ApkDownloadResult.Success(downloadedFile, "b".repeat(64), checksumVerified = false)
            }
        }

        val vm = AppUpdateViewModel(
            repository = repo,
            installer = installer,
            includePrereleasesFlow = MutableStateFlow(false),
            autoCheckGate = AppUpdateAutoCheckGate(),
            scopeOverride = scope,
            ioDispatcher = dispatcher,
            automationState = automationState,
        )

        vm.checkForUpdatesManually()
        scope.advanceUntilIdle()
        vm.confirmUpdateAndDownload()
        scope.advanceUntilIdle()

        val errorState = vm.uiState.value.dialogState as AppUpdateDialogState.Error
        assertEquals(UpdateErrorKind.TIMEOUT, errorState.error.kind)
        assertEquals(release, errorState.release)
        assertEquals(AppUpdateAutomationState.KIND_ERROR, automationState.dialogKind)

        vm.retry()
        scope.advanceUntilIdle()
        assertEquals(2, repo.downloadCalls)
        assertTrue(vm.uiState.value.dialogState is AppUpdateDialogState.ReadyToInstall)
        assertEquals(listOf(downloadedFile), installer.launchedApkFiles)
    }

    @Test
    fun `toggling beta off clears prerelease badge and manual UpToDate opens stable or beta dialog with fallback`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val repo = FakeUpdateRepository(currentVersionName = "2.0.80")
        val installer = FakeUpdateInstaller()
        val tracker = FakeVersionTracker(bundledNotes = "- 内置兜底中文日志")
        val automationState = AppUpdateAutomationState()
        val betaPref = MutableStateFlow(true)
        val prerelease = sampleRelease(tag = "v2.0.81", isPrerelease = true)
        repo.nextCheckResult = UpdateCheckResult.UpdateAvailable(prerelease)

        val vm = AppUpdateViewModel(
            repository = repo,
            installer = installer,
            includePrereleasesFlow = betaPref,
            autoCheckGate = AppUpdateAutoCheckGate(),
            scopeOverride = scope,
            ioDispatcher = dispatcher,
            versionTracker = tracker,
            automationState = automationState,
        )

        vm.checkForUpdatesManually()
        scope.advanceUntilIdle()
        assertEquals(true, repo.lastIncludePrereleases)
        assertTrue(vm.uiState.value.checkStatus is UpdateCheckStatus.UpdateAvailable)

        // Turning beta switch OFF clears prerelease badge & dialog
        betaPref.value = false
        scope.advanceUntilIdle()
        assertEquals(UpdateCheckStatus.Idle, vm.uiState.value.checkStatus)
        assertEquals(AppUpdateDialogState.Hidden, vm.uiState.value.dialogState)

        // Manual check now returns UpToDate (Stable) with CI-wrapped notes -> opens UpToDate dialog
        repo.nextCheckResult = UpdateCheckResult.UpToDate(
            currentVersion = "2.0.80",
            currentRelease = CurrentReleaseSummary(
                tagName = "v2.0.80",
                versionName = "2.0.80",
                isPrerelease = false,
                releaseNotes = "## WeiloX v2.0.80\n\n### 更新内容\n\n- 正式版更新内容\n\n### SHA-256 Checksums\n```text\n123\n```",
                channelIsPrerelease = false,
            ),
        )
        vm.checkForUpdatesManually()
        scope.advanceUntilIdle()
        assertEquals(false, repo.lastIncludePrereleases)
        assertTrue(vm.uiState.value.checkStatus is UpdateCheckStatus.UpToDate)
        val stableDialog = vm.uiState.value.dialogState as AppUpdateDialogState.UpToDate
        assertEquals("2.0.80", stableDialog.versionName)
        assertFalse(stableDialog.isPrerelease)
        assertEquals("- 正式版更新内容", stableDialog.releaseNotes)
        assertEquals(AppUpdateAutomationState.KIND_UP_TO_DATE, automationState.dialogKind)

        // Dismiss closes dialog cleanly
        vm.dismissDialog()
        assertEquals(AppUpdateDialogState.Hidden, vm.uiState.value.dialogState)
        assertEquals(AppUpdateAutomationState.KIND_NONE, automationState.dialogKind)

        // Manual check on prerelease with empty remote notes falls back to bundled Chinese notes
        betaPref.value = true
        repo.nextCheckResult = UpdateCheckResult.UpToDate(
            currentVersion = "2.0.80",
            currentRelease = CurrentReleaseSummary(
                tagName = "v2.0.80",
                versionName = "2.0.80",
                isPrerelease = true,
                releaseNotes = "",
                channelIsPrerelease = true,
            ),
        )
        vm.checkForUpdatesManually()
        scope.advanceUntilIdle()
        val betaDialog = vm.uiState.value.dialogState as AppUpdateDialogState.UpToDate
        assertTrue(betaDialog.isPrerelease)
        assertEquals("- 内置兜底中文日志", betaDialog.releaseNotes)

        // Network failure during manual check emits CheckFailed event and never shows false UpToDate
        vm.dismissDialog()
        val error = UpdateError(UpdateErrorKind.NETWORK, detail = "offline")
        repo.nextCheckResult = UpdateCheckResult.Failed(error)
        vm.checkForUpdatesManually()
        scope.advanceUntilIdle()
        assertEquals(AppUpdateDialogState.Hidden, vm.uiState.value.dialogState)
        assertEquals(AppUpdateEvent.CheckFailed(error), vm.events.first())
    }

    @Test
    fun `onAppLaunch shows one-shot UpdateSucceeded on upgrade, acknowledges on dismiss, and defers auto-check`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val repo = FakeUpdateRepository(currentVersionName = "2.0.80")
        val installer = FakeUpdateInstaller()
        val tracker = FakeVersionTracker(
            nextNotice = PostUpgradeNotice(
                versionName = "2.0.80",
                isPrerelease = false,
                releaseNotes = "- 升级后首开中文日志",
            ),
        )
        val automationState = AppUpdateAutomationState()
        val newerRelease = sampleRelease(tag = "v2.0.81")
        repo.nextCheckResult = UpdateCheckResult.UpdateAvailable(newerRelease)

        val vm = AppUpdateViewModel(
            repository = repo,
            installer = installer,
            includePrereleasesFlow = MutableStateFlow(false),
            autoCheckGate = AppUpdateAutoCheckGate(),
            scopeOverride = scope,
            ioDispatcher = dispatcher,
            versionTracker = tracker,
            automationState = automationState,
        )

        vm.onAppLaunch()
        scope.advanceUntilIdle()

        // Shows UpdateSucceeded first and defers background auto-check
        val succeeded = vm.uiState.value.dialogState as AppUpdateDialogState.UpdateSucceeded
        assertEquals("2.0.80", succeeded.versionName)
        assertEquals(false, succeeded.isPrerelease)
        assertEquals("- 升级后首开中文日志", succeeded.releaseNotes)
        assertEquals(AppUpdateAutomationState.KIND_SUCCEEDED, automationState.dialogKind)
        assertEquals(0, repo.checkCalls)

        // Dismiss acknowledges tracker so same version never re-prompts, then triggers deferred auto-check
        vm.dismissDialog()
        scope.advanceUntilIdle()
        assertEquals(1, tracker.acknowledgeCalls)
        assertEquals(1, repo.checkCalls)
        assertEquals(AppUpdateDialogState.UpdateAvailable(newerRelease), vm.uiState.value.dialogState)
        assertEquals(AppUpdateAutomationState.KIND_AVAILABLE, automationState.dialogKind)
    }

    @Test
    fun `onAppLaunch on fresh install skips UpdateSucceeded and auto-check UpToDate stays silent`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val repo = FakeUpdateRepository(currentVersionName = "2.0.80")
        val tracker = FakeVersionTracker(nextNotice = null)
        val automationState = AppUpdateAutomationState()
        repo.nextCheckResult = UpdateCheckResult.UpToDate("2.0.80")

        val vm = AppUpdateViewModel(
            repository = repo,
            installer = FakeUpdateInstaller(),
            includePrereleasesFlow = MutableStateFlow(false),
            autoCheckGate = AppUpdateAutoCheckGate(),
            scopeOverride = scope,
            ioDispatcher = dispatcher,
            versionTracker = tracker,
            automationState = automationState,
        )

        vm.onAppLaunch()
        scope.advanceUntilIdle()

        assertEquals(1, repo.checkCalls)
        assertEquals(AppUpdateDialogState.Hidden, vm.uiState.value.dialogState)
        assertEquals(AppUpdateAutomationState.KIND_NONE, automationState.dialogKind)
    }

    @Test
    fun `automation catalog registers About update targets, protected confirm action, and state extra`() {
        val contributor = SettingsAutomationContributor()
        val targetRegistry = TargetRegistry.createForTesting(setOf(contributor))
        val navRegistry = NavigationRegistry.createForTesting(setOf(contributor))

        assertTrue(targetRegistry.isKnownTarget("settings.about.check_updates"))
        assertTrue(targetRegistry.isKnownTarget("settings.about.include_prereleases"))
        assertTrue(targetRegistry.isKnownTarget("app.update.dialog"))
        assertTrue(targetRegistry.isKnownTarget("app.update.dialog.version"))
        assertTrue(targetRegistry.isKnownTarget("app.update.dialog.notes"))
        assertTrue(targetRegistry.isKnownTarget("app.update.dialog.dismiss"))
        val confirmDescriptor = requireNotNull(targetRegistry.findTarget("app.update.dialog.confirm"))
        assertTrue(confirmDescriptor.protectedFromMutation)
        assertTrue(navRegistry.hasEdge("settings.about.check_updates"))
        assertTrue(navRegistry.hasEdge("settings.about.include_prereleases"))

        val automationState = AppUpdateAutomationState()
        val provider = AppAutomationStateProvider(
            activeServerIdProvider = { null },
            sessionEpochProvider = { 0L },
            playbackStateProvider = { PlaybackUiState() },
            currentRouteProvider = { "settings.about" },
            updateDialogKindProvider = automationState::dialogKind,
        )
        assertEquals(
            AppUpdateAutomationState.KIND_NONE,
            provider.currentHostState().extras[AppAutomationStateProvider.EXTRA_UPDATE_DIALOG_KIND],
        )
        automationState.updateFromDialogState(
            AppUpdateDialogState.UpToDate("2.0.80", isPrerelease = false, releaseNotes = "- 改动"),
        )
        assertEquals(
            AppUpdateAutomationState.KIND_UP_TO_DATE,
            provider.currentHostState().extras[AppAutomationStateProvider.EXTRA_UPDATE_DIALOG_KIND],
        )
        automationState.updateFromDialogState(
            AppUpdateDialogState.UpdateSucceeded("2.0.80", isPrerelease = true, releaseNotes = "- 改动"),
        )
        assertEquals(
            AppUpdateAutomationState.KIND_SUCCEEDED,
            provider.currentHostState().extras[AppAutomationStateProvider.EXTRA_UPDATE_DIALOG_KIND],
        )

        // Verify app.update.dialog targets are NOT occluded while Settings modal overlay is active beneath it,
        // whereas underlying Settings and Shell targets ARE occluded.
        val registry = UiAutomationRegistry()
        val overlay = RegisteredLocalOverlay(
            token = registry.nextToken(),
            overlayId = "app.update.dialog",
            occludedTargetPrefix = "*",
            onBack = {},
            allowedTargetPrefixes = listOf("app.update."),
        )
        registry.registerLocalOverlay(overlay)
        for (dialogTarget in listOf(
            "app.update.dialog",
            "app.update.dialog.version",
            "app.update.dialog.notes",
            "app.update.dialog.dismiss",
            "app.update.dialog.confirm",
        )) {
            assertFalse(
                "$dialogTarget must remain unoccluded above Settings modal",
                isTargetOccludedByShellState(
                    targetId = dialogTarget,
                    modalOverlay = AppShellModalOverlay.SETTINGS,
                    playerExpanded = false,
                    activeMenuVisible = false,
                    registry = registry,
                ),
            )
        }
        for (underlyingTarget in listOf("settings.about.check_updates", "settings.about.include_prereleases", "tab.home")) {
            assertTrue(
                "$underlyingTarget must be occluded while update dialog is open",
                isTargetOccludedByShellState(
                    targetId = underlyingTarget,
                    modalOverlay = AppShellModalOverlay.SETTINGS,
                    playerExpanded = false,
                    activeMenuVisible = false,
                    registry = registry,
                ),
            )
        }
        registry.unregisterLocalOverlay(overlay)
    }

    private fun sampleRelease(tag: String, isPrerelease: Boolean = false) = AppUpdateRelease(
        tagName = tag,
        version = SemanticVersion.parse(tag)!!,
        displayName = "WeiloX $tag",
        releaseNotes = "- New feature",
        htmlUrl = "https://github.com/KevinChen222/WeiloX/releases/tag/$tag",
        publishedAt = null,
        isPrerelease = isPrerelease,
        apkAsset = AppUpdateAsset(
            name = "WeiloX-$tag-arm64-v8a-release.apk",
            downloadUrl = "https://example.invalid/$tag.apk",
            sizeBytes = 1000L,
            matchedAbi = "arm64-v8a",
            isUniversalFallback = false,
        ),
    )
}
