package com.amplayer.navidrome.update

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
    fun `confirm downloads with progress, handles missing install permission, and auto-continues on resume`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val repo = FakeUpdateRepository()
        val installer = FakeUpdateInstaller(canInstall = false)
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
        )

        vm.checkForUpdatesManually()
        scope.advanceUntilIdle()
        assertTrue(vm.uiState.value.dialogState is AppUpdateDialogState.UpdateAvailable)

        // Confirm starts download and reflects live progress
        vm.confirmUpdateAndDownload()
        scope.advanceUntilIdle()
        val downloading = vm.uiState.value.dialogState as AppUpdateDialogState.Downloading
        assertEquals(50, downloading.progress.percent)
        assertEquals(1, repo.downloadCalls)

        // Complete download while permission is NOT granted -> PermissionRequired
        finishDownload.complete(Unit)
        scope.advanceUntilIdle()
        assertTrue(vm.uiState.value.dialogState is AppUpdateDialogState.PermissionRequired)
        assertTrue(installer.launchedApkFiles.isEmpty())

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
        )

        vm.checkForUpdatesManually()
        scope.advanceUntilIdle()
        vm.confirmUpdateAndDownload()
        scope.advanceUntilIdle()

        val errorState = vm.uiState.value.dialogState as AppUpdateDialogState.Error
        assertEquals(UpdateErrorKind.TIMEOUT, errorState.error.kind)
        assertEquals(release, errorState.release)

        vm.retry()
        scope.advanceUntilIdle()
        assertEquals(2, repo.downloadCalls)
        assertTrue(vm.uiState.value.dialogState is AppUpdateDialogState.ReadyToInstall)
        assertEquals(listOf(downloadedFile), installer.launchedApkFiles)
    }

    @Test
    fun `toggling beta updates off clears cached prerelease badge and manual up-to-date emits event`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val repo = FakeUpdateRepository()
        val installer = FakeUpdateInstaller()
        val betaPref = MutableStateFlow(true)
        val prerelease = sampleRelease(tag = "v2.0.64", isPrerelease = true)
        repo.nextCheckResult = UpdateCheckResult.UpdateAvailable(prerelease)

        val vm = AppUpdateViewModel(
            repository = repo,
            installer = installer,
            includePrereleasesFlow = betaPref,
            autoCheckGate = AppUpdateAutoCheckGate(),
            scopeOverride = scope,
            ioDispatcher = dispatcher,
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

        // Manual check now returns UpToDate and emits UpToDate toast event
        repo.nextCheckResult = UpdateCheckResult.UpToDate("2.0.63")
        vm.checkForUpdatesManually()
        scope.advanceUntilIdle()
        assertEquals(false, repo.lastIncludePrereleases)
        assertTrue(vm.uiState.value.checkStatus is UpdateCheckStatus.UpToDate)
        assertEquals(AppUpdateEvent.UpToDate, vm.events.first())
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
