package com.amplayer.navidrome.update

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import com.amplayer.navidrome.backup.AmPlayerBackupPayload
import com.amplayer.navidrome.backup.BackupManager
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AppUpdateVersionTrackerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `fresh install records current build silently and never shows post-upgrade notice`() = runBlocking {
        val file = File(tempFolder.root, "fresh.preferences_pb")

        withDataStore(file) { store ->
            val tracker = DataStoreAppUpdateVersionTracker(
                dataStore = store,
                currentBuild = AppUpdateBuildInfo(versionCode = 145L, versionName = "2.0.80"),
                bundledNotesProvider = { "- 打包中文日志" },
            )
            assertNull(tracker.evaluateLaunch())
            assertNull(tracker.evaluateLaunch())
        }

        // Relaunching same version in a fresh process still returns null.
        withDataStore(file) { store ->
            val tracker = DataStoreAppUpdateVersionTracker(
                dataStore = store,
                currentBuild = AppUpdateBuildInfo(versionCode = 145L, versionName = "2.0.80"),
                bundledNotesProvider = { "- 打包中文日志" },
            )
            assertNull(tracker.evaluateLaunch())
        }
    }

    @Test
    fun `sideloaded upgrade emits one-shot notice with bundled notes and never repeats after acknowledge`() = runBlocking {
        val file = File(tempFolder.root, "sideload_upgrade.preferences_pb")

        // Previous launch on v2.0.79 (144)
        withDataStore(file) { store ->
            val oldTracker = DataStoreAppUpdateVersionTracker(
                dataStore = store,
                currentBuild = AppUpdateBuildInfo(versionCode = 144L, versionName = "2.0.79"),
                bundledNotesProvider = { "- 旧版本日志" },
            )
            assertNull(oldTracker.evaluateLaunch())
        }

        // First launch after upgrading to v2.0.80 (145)
        withDataStore(file) { store ->
            val newTracker = DataStoreAppUpdateVersionTracker(
                dataStore = store,
                currentBuild = AppUpdateBuildInfo(versionCode = 145L, versionName = "2.0.80"),
                bundledNotesProvider = { "- 新版本内置中文日志\n- 修复了已知问题" },
            )
            val notice = newTracker.evaluateLaunch()
            assertNotNull(notice)
            assertEquals("2.0.80", notice!!.versionName)
            assertNull(notice.isPrerelease)
            assertEquals("- 新版本内置中文日志\n- 修复了已知问题", notice.releaseNotes)

            newTracker.acknowledgeUpgradeNotice()
            assertNull(newTracker.evaluateLaunch())
        }

        // Subsequent cold start on same v2.0.80 never shows again
        withDataStore(file) { store ->
            val relaunched = DataStoreAppUpdateVersionTracker(
                dataStore = store,
                currentBuild = AppUpdateBuildInfo(versionCode = 145L, versionName = "2.0.80"),
                bundledNotesProvider = { "- 新版本内置中文日志" },
            )
            assertNull(relaunched.evaluateLaunch())
        }
    }

    @Test
    fun `upgrade from pre-tracker release emits one-shot notice via package update detector and never repeats`() = runBlocking {
        val file = File(tempFolder.root, "pre_tracker_upgrade.preferences_pb")

        // Empty DataStore + lastUpdateTime > firstInstallTime -> shows one-shot notice with bundled notes
        withDataStore(file) { store ->
            val upgraded = DataStoreAppUpdateVersionTracker(
                dataStore = store,
                currentBuild = AppUpdateBuildInfo(versionCode = 145L, versionName = "2.0.80"),
                bundledNotesProvider = { "- 2.0.80 中文更新日志" },
                preTrackerUpgradeDetector = PreTrackerUpgradeDetector { true },
            )
            val notice = upgraded.evaluateLaunch()
            assertNotNull(notice)
            assertEquals("2.0.80", notice!!.versionName)
            assertNull(notice.isPrerelease)
            assertEquals("- 2.0.80 中文更新日志", notice.releaseNotes)

            upgraded.acknowledgeUpgradeNotice()
            assertNull(upgraded.evaluateLaunch())
        }

        // Subsequent cold start still has lastUpdateTime > firstInstallTime, but stored version suppresses repeat
        withDataStore(file) { store ->
            val relaunched = DataStoreAppUpdateVersionTracker(
                dataStore = store,
                currentBuild = AppUpdateBuildInfo(versionCode = 145L, versionName = "2.0.80"),
                bundledNotesProvider = { "- 2.0.80 中文更新日志" },
                preTrackerUpgradeDetector = PreTrackerUpgradeDetector { true },
            )
            assertNull(relaunched.evaluateLaunch())
        }
    }

    @Test
    fun `in-app upgrade prefers cached GitHub release notes and channel over bundled fallback`() = runBlocking {
        val file = File(tempFolder.root, "inapp_upgrade.preferences_pb")

        withDataStore(file) { store ->
            val oldTracker = DataStoreAppUpdateVersionTracker(
                dataStore = store,
                currentBuild = AppUpdateBuildInfo(versionCode = 144L, versionName = "2.0.79"),
                bundledNotesProvider = { "- 旧版本日志" },
            )
            assertNull(oldTracker.evaluateLaunch())
            oldTracker.recordPendingInstall(
                sampleRelease(
                    tag = "v2.0.80",
                    isPrerelease = true,
                    notes = "## WeiloX v2.0.80 (Test)\n\n### 更新内容\n\n- 来自 GitHub 的测试版中文说明\n\n### SHA-256 Checksums\n```text\nabc\n```",
                ),
            )
        }

        withDataStore(file) { store ->
            val upgraded = DataStoreAppUpdateVersionTracker(
                dataStore = store,
                currentBuild = AppUpdateBuildInfo(versionCode = 145L, versionName = "2.0.80"),
                bundledNotesProvider = { "- 兜底内置日志" },
            )
            val notice = upgraded.evaluateLaunch()
            assertNotNull(notice)
            assertEquals("2.0.80", notice!!.versionName)
            assertEquals(true, notice.isPrerelease)
            assertEquals("- 来自 GitHub 的测试版中文说明", notice.releaseNotes)
            upgraded.acknowledgeUpgradeNotice()
        }
    }

    @Test
    fun `mismatched pending install or blank cached notes fall back to bundled release notes`() = runBlocking {
        val file = File(tempFolder.root, "mismatch_fallback.preferences_pb")

        withDataStore(file) { store ->
            val tracker = DataStoreAppUpdateVersionTracker(
                dataStore = store,
                currentBuild = AppUpdateBuildInfo(versionCode = 145L, versionName = "2.0.80"),
                bundledNotesProvider = { "- 2.0.80 内置中文日志" },
            )
            tracker.seedPreviousVersionForTesting(
                versionCode = 144L,
                versionName = "2.0.79",
                pendingInstall = PendingInstallRecord(
                    tagName = "v2.0.81",
                    versionName = "2.0.81",
                    isPrerelease = true,
                    releaseNotes = "- 2.0.81 日志",
                ),
            )
            val notice = tracker.evaluateLaunch()
            assertNotNull(notice)
            assertEquals("2.0.80", notice!!.versionName)
            assertNull(notice.isPrerelease)
            assertEquals("- 2.0.80 内置中文日志", notice.releaseNotes)
        }
    }

    @Test
    fun `downgrade updates stored version silently and backup v6 excludes device-local update history`() = runBlocking {
        val file = File(tempFolder.root, "downgrade.preferences_pb")

        withDataStore(file) { store ->
            val tracker = DataStoreAppUpdateVersionTracker(
                dataStore = store,
                currentBuild = AppUpdateBuildInfo(versionCode = 144L, versionName = "2.0.79"),
                bundledNotesProvider = { "- 日志" },
            )
            tracker.seedPreviousVersionForTesting(versionCode = 146L, versionName = "2.0.81")
            assertNull(tracker.evaluateLaunch())
        }

        val encodedBackup = BackupManager.encode(
            AmPlayerBackupPayload(
                schemaVersion = AmPlayerBackupPayload.CURRENT_SCHEMA_VERSION,
                exportedAtEpochMs = 1_700_000_000_000L,
            ),
        )
        assertFalse(encodedBackup.contains("last_launched_version"))
        assertFalse(encodedBackup.contains("pending_install"))
        assertTrue(DataStoreAppUpdateVersionTracker.HISTORY_DATASTORE_FILE_NAME.endsWith(".preferences_pb"))
    }

    private suspend fun withDataStore(file: File, block: suspend (DataStore<Preferences>) -> Unit) {
        val job = Job()
        try {
            val store = PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + job)) { file }
            block(store)
        } finally {
            job.cancelAndJoin()
        }
    }

    private fun sampleRelease(tag: String, isPrerelease: Boolean, notes: String) = AppUpdateRelease(
        tagName = tag,
        version = SemanticVersion.parse(tag)!!,
        displayName = "WeiloX $tag",
        releaseNotes = notes,
        htmlUrl = "https://github.com/KevinChen222/WeiloX/releases/tag/$tag",
        publishedAt = null,
        isPrerelease = isPrerelease,
        apkAsset = AppUpdateAsset(
            name = "WeiloX-$tag-arm64-v8a-release.apk",
            downloadUrl = "https://example.invalid/$tag.apk",
            sizeBytes = 1024L,
            matchedAbi = "arm64-v8a",
            isUniversalFallback = false,
        ),
    )
}
