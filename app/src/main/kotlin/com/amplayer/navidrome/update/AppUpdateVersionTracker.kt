package com.amplayer.navidrome.update

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.amplayer.navidrome.BuildConfig
import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

data class AppUpdateBuildInfo(
    val versionCode: Long,
    val versionName: String,
)

data class PendingInstallRecord(
    val tagName: String,
    val versionName: String,
    val isPrerelease: Boolean,
    val releaseNotes: String,
)

data class PostUpgradeNotice(
    val versionName: String,
    val isPrerelease: Boolean?,
    val releaseNotes: String,
)

fun interface BundledReleaseNotesProvider {
    fun loadCurrentReleaseNotes(): String
}

fun interface PreTrackerUpgradeDetector {
    fun wasUpgradedFromPreTrackerInstall(): Boolean
}

/**
 * Tracks installed version history in an isolated device-local DataStore under `noBackupFilesDir`
 * (excluded from Android Auto Backup and Backup v6) to drive the one-shot post-update dialog
 * without showing it on fresh installs or repeated launches of the same version.
 */
interface AppUpdateVersionTracker {
    suspend fun evaluateLaunch(): PostUpgradeNotice?
    suspend fun acknowledgeUpgradeNotice()
    suspend fun recordPendingInstall(release: AppUpdateRelease)
    fun loadBundledReleaseNotes(): String
}

object NoOpAppUpdateVersionTracker : AppUpdateVersionTracker {
    override suspend fun evaluateLaunch(): PostUpgradeNotice? = null
    override suspend fun acknowledgeUpgradeNotice() = Unit
    override suspend fun recordPendingInstall(release: AppUpdateRelease) = Unit
    override fun loadBundledReleaseNotes(): String = ""
}

@Singleton
class DataStoreAppUpdateVersionTracker internal constructor(
    private val dataStore: DataStore<Preferences>,
    private val currentBuild: AppUpdateBuildInfo,
    private val bundledNotesProvider: BundledReleaseNotesProvider,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val preTrackerUpgradeDetector: PreTrackerUpgradeDetector = PreTrackerUpgradeDetector { false },
) : AppUpdateVersionTracker {

    @Inject
    constructor(
        @ApplicationContext context: Context,
    ) : this(
        dataStore = PreferenceDataStoreFactory.create(
            scope = CoroutineScope(Dispatchers.IO + SupervisorJob()),
            produceFile = { File(context.noBackupFilesDir, HISTORY_DATASTORE_FILE_NAME) },
        ),
        currentBuild = AppUpdateBuildInfo(
            versionCode = BuildConfig.VERSION_CODE.toLong(),
            versionName = BuildConfig.VERSION_NAME,
        ),
        bundledNotesProvider = BundledReleaseNotesProvider {
            readBundledAssetNotes(context)
        },
        ioDispatcher = Dispatchers.IO,
        preTrackerUpgradeDetector = PreTrackerUpgradeDetector {
            detectPackageUpdatedSinceFirstInstall(context)
        },
    )

    private val acknowledgedInSession = AtomicBoolean(false)

    override suspend fun evaluateLaunch(): PostUpgradeNotice? = withContext(ioDispatcher) {
        if (acknowledgedInSession.get()) return@withContext null

        val prefs = readPreferencesSafely()
        val storedCode = prefs[KEY_LAST_LAUNCHED_VERSION_CODE]
        val storedName = prefs[KEY_LAST_LAUNCHED_VERSION_NAME]

        // No history yet: distinguish true fresh install from an upgrade over a pre-tracker release.
        if (storedCode == null && storedName == null) {
            if (!preTrackerUpgradeDetector.wasUpgradedFromPreTrackerInstall()) {
                persistCurrentVersionAndClearPending()
                return@withContext null
            }
            return@withContext PostUpgradeNotice(
                versionName = currentBuild.versionName,
                isPrerelease = SemanticVersion.parse(currentBuild.versionName)?.isPrerelease?.takeIf { it },
                releaseNotes = loadBundledReleaseNotes(),
            )
        }

        // Exact same build relaunched: already seen.
        if (storedCode == currentBuild.versionCode && storedName == currentBuild.versionName) {
            return@withContext null
        }

        // Strict downgrade (e.g. developer rollback): update baseline silently without claiming upgrade.
        if (storedCode != null && storedCode > currentBuild.versionCode) {
            persistCurrentVersionAndClearPending()
            return@withContext null
        }

        val pendingVersionName = prefs[KEY_PENDING_INSTALL_VERSION_NAME]
        val pendingMatchesCurrent = pendingVersionName != null &&
            versionsMatch(pendingVersionName, currentBuild.versionName)

        val resolvedIsPrerelease: Boolean? = if (pendingMatchesCurrent) {
            prefs[KEY_PENDING_INSTALL_IS_PRERELEASE]
        } else {
            SemanticVersion.parse(currentBuild.versionName)?.isPrerelease?.takeIf { it }
        }

        val pendingNotes = if (pendingMatchesCurrent) {
            ReleaseNotesParser.extractUserFacingNotes(prefs[KEY_PENDING_INSTALL_RELEASE_NOTES])
        } else {
            ""
        }
        val resolvedNotes = pendingNotes.ifBlank { loadBundledReleaseNotes() }

        PostUpgradeNotice(
            versionName = currentBuild.versionName,
            isPrerelease = resolvedIsPrerelease,
            releaseNotes = resolvedNotes,
        )
    }

    override suspend fun acknowledgeUpgradeNotice() {
        acknowledgedInSession.set(true)
        withContext(ioDispatcher) {
            persistCurrentVersionAndClearPending()
        }
    }

    override suspend fun recordPendingInstall(release: AppUpdateRelease) {
        withContext(ioDispatcher) {
            val cleanedNotes = ReleaseNotesParser.extractUserFacingNotes(release.releaseNotes)
            runSuspendCatching {
                dataStore.edit { prefs ->
                    prefs[KEY_PENDING_INSTALL_TAG_NAME] = release.tagName
                    prefs[KEY_PENDING_INSTALL_VERSION_NAME] = release.version.rawNormalized
                    prefs[KEY_PENDING_INSTALL_IS_PRERELEASE] = release.isPrerelease
                    prefs[KEY_PENDING_INSTALL_RELEASE_NOTES] = cleanedNotes
                }
            }
        }
    }

    override fun loadBundledReleaseNotes(): String =
        ReleaseNotesParser.extractUserFacingNotes(bundledNotesProvider.loadCurrentReleaseNotes())

    internal suspend fun seedPreviousVersionForTesting(
        versionCode: Long,
        versionName: String,
        pendingInstall: PendingInstallRecord? = null,
    ) {
        acknowledgedInSession.set(false)
        withContext(ioDispatcher) {
            dataStore.edit { prefs ->
                prefs[KEY_LAST_LAUNCHED_VERSION_CODE] = versionCode
                prefs[KEY_LAST_LAUNCHED_VERSION_NAME] = versionName
                if (pendingInstall != null) {
                    prefs[KEY_PENDING_INSTALL_TAG_NAME] = pendingInstall.tagName
                    prefs[KEY_PENDING_INSTALL_VERSION_NAME] = pendingInstall.versionName
                    prefs[KEY_PENDING_INSTALL_IS_PRERELEASE] = pendingInstall.isPrerelease
                    prefs[KEY_PENDING_INSTALL_RELEASE_NOTES] = pendingInstall.releaseNotes
                } else {
                    prefs.remove(KEY_PENDING_INSTALL_TAG_NAME)
                    prefs.remove(KEY_PENDING_INSTALL_VERSION_NAME)
                    prefs.remove(KEY_PENDING_INSTALL_IS_PRERELEASE)
                    prefs.remove(KEY_PENDING_INSTALL_RELEASE_NOTES)
                }
            }
        }
    }

    private suspend fun readPreferencesSafely(): Preferences =
        dataStore.data
            .catch { cause ->
                if (cause is IOException) emit(emptyPreferences()) else throw cause
            }
            .first()

    private suspend fun persistCurrentVersionAndClearPending() {
        runSuspendCatching {
            dataStore.edit { prefs ->
                prefs[KEY_LAST_LAUNCHED_VERSION_CODE] = currentBuild.versionCode
                prefs[KEY_LAST_LAUNCHED_VERSION_NAME] = currentBuild.versionName
                prefs.remove(KEY_PENDING_INSTALL_TAG_NAME)
                prefs.remove(KEY_PENDING_INSTALL_VERSION_NAME)
                prefs.remove(KEY_PENDING_INSTALL_IS_PRERELEASE)
                prefs.remove(KEY_PENDING_INSTALL_RELEASE_NOTES)
            }
        }
    }

    companion object {
        const val HISTORY_DATASTORE_FILE_NAME: String = "app_update_history.preferences_pb"
        const val BUNDLED_RELEASE_NOTES_ASSET_PATH: String = "release_notes_current.md"

        private val KEY_LAST_LAUNCHED_VERSION_CODE = longPreferencesKey("last_launched_version_code")
        private val KEY_LAST_LAUNCHED_VERSION_NAME = stringPreferencesKey("last_launched_version_name")
        private val KEY_PENDING_INSTALL_TAG_NAME = stringPreferencesKey("pending_install_tag_name")
        private val KEY_PENDING_INSTALL_VERSION_NAME = stringPreferencesKey("pending_install_version_name")
        private val KEY_PENDING_INSTALL_IS_PRERELEASE = booleanPreferencesKey("pending_install_is_prerelease")
        private val KEY_PENDING_INSTALL_RELEASE_NOTES = stringPreferencesKey("pending_install_release_notes")

        internal fun versionsMatch(first: String, second: String): Boolean {
            val parsedFirst = SemanticVersion.parse(first)
            val parsedSecond = SemanticVersion.parse(second)
            if (parsedFirst != null && parsedSecond != null) {
                return parsedFirst == parsedSecond
            }
            return first.trim().removePrefix("v").removePrefix("V")
                .equals(second.trim().removePrefix("v").removePrefix("V"), ignoreCase = true)
        }

        private fun readBundledAssetNotes(context: Context): String = try {
            context.assets.open(BUNDLED_RELEASE_NOTES_ASSET_PATH).bufferedReader(Charsets.UTF_8).use {
                it.readText().trim()
            }
        } catch (_: IOException) {
            ""
        }

        private fun detectPackageUpdatedSinceFirstInstall(context: Context): Boolean = try {
            val packageInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.getPackageInfo(
                    context.packageName,
                    PackageManager.PackageInfoFlags.of(0L),
                )
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo(context.packageName, 0)
            }
            packageInfo.firstInstallTime > 0L && packageInfo.lastUpdateTime > packageInfo.firstInstallTime
        } catch (_: Exception) {
            false
        }
    }
}

@Module
@InstallIn(SingletonComponent::class)
internal abstract class AppUpdateVersionTrackerBindingsModule {
    @Binds
    @Singleton
    abstract fun bindAppUpdateVersionTracker(
        impl: DataStoreAppUpdateVersionTracker,
    ): AppUpdateVersionTracker
}
