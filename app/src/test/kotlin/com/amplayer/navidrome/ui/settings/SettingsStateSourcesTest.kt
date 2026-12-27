package com.amplayer.navidrome.ui.settings

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.amplayer.navidrome.core.database.DatabaseOtherCacheBytes
import com.amplayer.navidrome.core.database.LibraryRepository
import com.amplayer.navidrome.core.database.OtherCacheRepository
import com.amplayer.navidrome.core.database.dao.SongDao
import com.amplayer.navidrome.core.designsystem.components.AmTabDestination
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.playback.PlaybackController
import com.amplayer.navidrome.core.playback.PlaybackSettings
import com.amplayer.navidrome.core.playback.PlaybackSettingsRepository
import com.amplayer.navidrome.core.playback.PlaybackUiState
import com.amplayer.navidrome.core.playback.dsp.EqualizerState
import com.amplayer.navidrome.core.playback.timer.SleepTimerState
import com.amplayer.navidrome.core.source.InstalledPlugin
import com.amplayer.navidrome.core.source.InstalledPluginPackage
import com.amplayer.navidrome.core.source.PluginManager
import com.amplayer.navidrome.core.network.ServerRepository
import com.amplayer.navidrome.data.AppLanguagePreference
import com.amplayer.navidrome.data.AppUiPreferencesRepository
import com.amplayer.navidrome.data.AppUiPrefsSnapshot
import com.amplayer.navidrome.data.ArtistPageStyle
import com.amplayer.navidrome.data.HomeSectionKey
import com.amplayer.navidrome.data.TrackSwipeAction
import com.amplayer.navidrome.ui.ServerSessionCoordinator
import com.amplayer.navidrome.ui.UiSettingsViewModel
import com.amplayer.navidrome.ui.downloads.DownloadsViewModel
import com.amplayer.navidrome.ui.plugin.PluginSourceViewModel
import java.io.File
import java.lang.reflect.Proxy
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentSetOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SettingsStateSourcesTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun explicitOverridesWinOverViewModelIncludingFalseEmptyListAndEmptySet() {
        val vmSnapshot = AppUiPrefsSnapshot(
            appLanguage = AppLanguagePreference.ZH_CN,
            swipeRightAction = TrackSwipeAction.ADD_TO_PLAYLIST,
            swipeLeftAction = TrackSwipeAction.PLAY_NEXT,
            homeSectionOrder = persistentListOf(HomeSectionKey.RECENT, HomeSectionKey.NEWEST),
            hiddenHomeSections = persistentSetOf(HomeSectionKey.FREQUENT),
            cloudQueueSyncEnabled = true,
            cloudQueueAutoResumeEnabled = true,
            predictiveBackEnabled = true,
            pinnedBottomBarTabs = persistentListOf(AmTabDestination.LIBRARY),
            includePrereleaseUpdates = true,
            artistPageStyle = ArtistPageStyle.IOS_27,
        )
        val explicit = SettingsPersonalizationOverrides(
            appLanguage = AppLanguagePreference.EN,
            swipeRightAction = TrackSwipeAction.NONE,
            swipeLeftAction = TrackSwipeAction.NONE,
            homeSectionOrder = persistentListOf(),
            hiddenHomeSections = persistentSetOf(),
            cloudQueueSyncEnabled = false,
            cloudQueueAutoResumeEnabled = false,
            predictiveBackEnabled = false,
            pinnedBottomBarTabs = persistentListOf(),
            includePrereleaseUpdates = false,
            artistPageStyle = ArtistPageStyle.IOS_26,
        )

        val resolved = resolveSettingsPersonalizationState(
            explicit = explicit,
            vmSnapshot = vmSnapshot,
            localLanguageFallback = { AppLanguagePreference.SYSTEM },
        )

        assertEquals(AppLanguagePreference.EN, resolved.appLanguage)
        assertEquals(TrackSwipeAction.NONE, resolved.swipeRightAction)
        assertEquals(TrackSwipeAction.NONE, resolved.swipeLeftAction)
        assertEquals(persistentListOf<HomeSectionKey>(), resolved.homeSectionOrder)
        assertEquals(persistentSetOf<HomeSectionKey>(), resolved.hiddenHomeSections)
        assertFalse(resolved.cloudQueueSyncEnabled)
        assertFalse(resolved.cloudQueueAutoResumeEnabled)
        assertFalse(resolved.predictiveBackEnabled)
        assertEquals(persistentListOf<AmTabDestination>(), resolved.pinnedBottomBarTabs)
        assertFalse(resolved.includePrereleaseUpdates)
        assertEquals(ArtistPageStyle.IOS_26, resolved.artistPageStyle)
    }

    @Test
    fun nullExplicitValuesFallBackToViewModelAndThenToLocalOrDefaults() {
        val vmSnapshot = AppUiPrefsSnapshot(
            appLanguage = AppLanguagePreference.ZH_CN,
            swipeRightAction = TrackSwipeAction.PLAY_LATER,
            swipeLeftAction = TrackSwipeAction.TOGGLE_FAVORITE,
            homeSectionOrder = persistentListOf(HomeSectionKey.NEWEST),
            hiddenHomeSections = persistentSetOf(HomeSectionKey.RECENT),
            cloudQueueSyncEnabled = false,
            cloudQueueAutoResumeEnabled = true,
            predictiveBackEnabled = false,
            pinnedBottomBarTabs = persistentListOf(AmTabDestination.LIBRARY),
            includePrereleaseUpdates = true,
            artistPageStyle = ArtistPageStyle.IOS_27,
        )

        val fromVm = resolveSettingsPersonalizationState(
            explicit = SettingsPersonalizationOverrides(),
            vmSnapshot = vmSnapshot,
            localLanguageFallback = { AppLanguagePreference.EN },
        )
        assertEquals(AppLanguagePreference.ZH_CN, fromVm.appLanguage)
        assertEquals(TrackSwipeAction.PLAY_LATER, fromVm.swipeRightAction)
        assertEquals(TrackSwipeAction.TOGGLE_FAVORITE, fromVm.swipeLeftAction)
        assertEquals(vmSnapshot.orderedHomeSections, fromVm.homeSectionOrder)
        assertEquals(persistentSetOf(HomeSectionKey.RECENT), fromVm.hiddenHomeSections)
        assertFalse(fromVm.cloudQueueSyncEnabled)
        assertTrue(fromVm.cloudQueueAutoResumeEnabled)
        assertFalse(fromVm.predictiveBackEnabled)
        assertEquals(persistentListOf(AmTabDestination.LIBRARY), fromVm.pinnedBottomBarTabs)
        assertTrue(fromVm.includePrereleaseUpdates)
        assertEquals(ArtistPageStyle.IOS_27, fromVm.artistPageStyle)

        val noHost = resolveSettingsPersonalizationState(
            explicit = SettingsPersonalizationOverrides(),
            vmSnapshot = null,
            localLanguageFallback = { AppLanguagePreference.EN },
        )
        assertEquals(AppLanguagePreference.EN, noHost.appLanguage)
        assertEquals(TrackSwipeAction.DefaultRight, noHost.swipeRightAction)
        assertEquals(TrackSwipeAction.DefaultLeft, noHost.swipeLeftAction)
        assertEquals(HomeSectionKey.DefaultOrder, noHost.homeSectionOrder)
        assertEquals(HomeSectionKey.DefaultHidden, noHost.hiddenHomeSections)
        assertEquals(AppUiPrefsSnapshot.DEFAULT_CLOUD_QUEUE_SYNC_ENABLED, noHost.cloudQueueSyncEnabled)
        assertEquals(AppUiPrefsSnapshot.DEFAULT_CLOUD_QUEUE_AUTO_RESUME_ENABLED, noHost.cloudQueueAutoResumeEnabled)
        assertEquals(AppUiPrefsSnapshot.DEFAULT_PREDICTIVE_BACK_ENABLED, noHost.predictiveBackEnabled)
        assertEquals(persistentListOf<AmTabDestination>(), noHost.pinnedBottomBarTabs)
        assertEquals(AppUiPrefsSnapshot.DEFAULT_INCLUDE_PRERELEASE_UPDATES, noHost.includePrereleaseUpdates)
        assertEquals(ArtistPageStyle.IOS_27, noHost.artistPageStyle)
    }

    @Test
    fun languageHandlerPreservesExplicitViewModelAndNonHiltLocalFallbackPrecedence() {
        val log = mutableListOf<String>()

        val explicitHandler = resolveAppLanguageSelectionHandler(
            explicitHandler = { log += "explicit:${it.wireKey}" },
            vmHandler = { log += "vm:${it.wireKey}" },
            localFallback = { log += "local:${it.wireKey}" },
            logSelection = { log += "debug:${it.wireKey}" },
        )
        explicitHandler(AppLanguagePreference.EN)
        assertEquals(listOf("explicit:en"), log)

        log.clear()
        val vmBackedHandler = resolveAppLanguageSelectionHandler(
            explicitHandler = null,
            vmHandler = { log += "vm:${it.wireKey}" },
            localFallback = { log += "local:${it.wireKey}" },
            logSelection = { log += "debug:${it.wireKey}" },
        )
        vmBackedHandler(AppLanguagePreference.ZH_CN)
        assertEquals(listOf("debug:zh-CN", "vm:zh-CN"), log)

        log.clear()
        val nonHiltFallbackHandler = resolveAppLanguageSelectionHandler(
            explicitHandler = null,
            vmHandler = null,
            localFallback = { log += "local:${it.wireKey}" },
            logSelection = { log += "debug:${it.wireKey}" },
        )
        nonHiltFallbackHandler(AppLanguagePreference.SYSTEM)
        assertEquals(listOf("debug:system", "local:system"), log)
    }

    @Test
    fun personalizationBindingRestoresPersistedCloudQueueAndUiPreferences() = runBlocking {
        withTimeout(5_000L) {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
            try {
                val prefsFile = File(tempFolder.root, "settings_state_sources.preferences_pb")
                val dataStore = PreferenceDataStoreFactory.create(scope = scope) { prefsFile }
                val uiPrefsRepo = AppUiPreferencesRepository(dataStore = dataStore, context = null)
                val vm = UiSettingsViewModel(
                    uiPreferencesRepository = uiPrefsRepo,
                    playbackSettingsRepository = FakePlaybackSettingsRepository(),
                    scopeOverride = scope,
                )

                val loggedLanguages = mutableListOf<AppLanguagePreference>()
                val actions = bindSettingsPersonalizationActions(
                    uiSettingsViewModel = vm,
                    logLanguageSelection = { loggedLanguages += it },
                )
                actions.onSelectAppLanguage?.invoke(AppLanguagePreference.EN)
                assertEquals(listOf(AppLanguagePreference.EN), loggedLanguages)
                actions.onSelectSwipeRightAction(TrackSwipeAction.PLAY_LATER)
                actions.onSelectSwipeLeftAction(TrackSwipeAction.NONE)
                actions.onSetCloudQueueSyncEnabled(false)
                actions.onSetCloudQueueAutoResumeEnabled(false)
                actions.onSetPredictiveBackEnabled(false)
                actions.onSetIncludePrereleaseUpdates(true)
                actions.onSetArtistPageStyle(ArtistPageStyle.IOS_26)

                val persisted = uiPrefsRepo.preferences.first { snap ->
                    snap.appLanguage == AppLanguagePreference.EN &&
                        snap.swipeRightAction == TrackSwipeAction.PLAY_LATER &&
                        snap.swipeLeftAction == TrackSwipeAction.NONE &&
                        !snap.cloudQueueSyncEnabled &&
                        !snap.cloudQueueAutoResumeEnabled &&
                        !snap.predictiveBackEnabled &&
                        snap.includePrereleaseUpdates &&
                        snap.artistPageStyle == ArtistPageStyle.IOS_26
                }

                // Simulates re-entering Settings and binding fresh state from persisted prefs.
                val restored = bindSettingsPersonalizationState(persisted)
                assertEquals(AppLanguagePreference.EN, restored.appLanguage)
                assertEquals(TrackSwipeAction.PLAY_LATER, restored.swipeRightAction)
                assertEquals(TrackSwipeAction.NONE, restored.swipeLeftAction)
                assertFalse(restored.cloudQueueSyncEnabled)
                assertFalse(restored.cloudQueueAutoResumeEnabled)
                assertFalse(restored.predictiveBackEnabled)
                assertTrue(restored.includePrereleaseUpdates)
                assertEquals(ArtistPageStyle.IOS_26, restored.artistPageStyle)
                assertEquals(ArtistPageStyle.IOS_26, vm.artistPageStyle.first { it == ArtistPageStyle.IOS_26 })
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun pluginDiagnosticsBindingReflectsNullUnavailableAndAvailableRuntime() = runBlocking {
        withTimeout(5_000L) {
            val nullOwner = bindSettingsPluginDiagnosticsActions(null)
            assertFalse(nullOwner.isAvailable)
            assertEquals(0, nullOwner.getDiagnosticLogCount())
            assertEquals("", nullOwner.suggestedDiagnosticFileName())
            assertEquals("", nullOwner.buildDiagnosticReport())
            nullOwner.clearDiagnosticLogs()

            val unavailableVm = PluginSourceViewModel(
                pluginManager = null,
                serverRepository = EmptyServerRepository(),
                libraryRepository = unusedProxy<LibraryRepository>(),
                sessionCoordinator = ServerSessionCoordinator(
                    disconnectAllConnections = {},
                    stopLocalWatching = {},
                    currentPlaybackServerId = { null },
                    stopAndClearPlaybackQueue = {},
                ),
                readUriBytes = { Result.failure(UnsupportedOperationException()) },
                getString = { _, _ -> "" },
            )
            val unavailable = bindSettingsPluginDiagnosticsActions(unavailableVm)
            assertFalse(unavailable.isAvailable)

            val availableVm = PluginSourceViewModel(
                pluginManager = FakeMinimalPluginManager(),
                serverRepository = EmptyServerRepository(),
                libraryRepository = unusedProxy<LibraryRepository>(),
                sessionCoordinator = ServerSessionCoordinator(
                    disconnectAllConnections = {},
                    stopLocalWatching = {},
                    currentPlaybackServerId = { null },
                    stopAndClearPlaybackQueue = {},
                ),
                readUriBytes = { Result.failure(UnsupportedOperationException()) },
                getString = { _, _ -> "" },
            )
            val available = bindSettingsPluginDiagnosticsActions(availableVm)
            assertTrue(available.isAvailable)
            assertTrue(available.suggestedDiagnosticFileName().isNotBlank())
            assertEquals(0, available.getDiagnosticLogCount())
            assertTrue(available.buildDiagnosticReport().isNotBlank())
            available.clearDiagnosticLogs()
        }
    }

    @Test
    fun storageActionsBindingPreservesMethodReferenceEqualityForSameOwnerAndChangesAcrossOwners() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val prefsFile1 = File(tempFolder.root, "owner_1.preferences_pb")
            val prefsFile2 = File(tempFolder.root, "owner_2.preferences_pb")
            val uiPrefs1 = AppUiPreferencesRepository(PreferenceDataStoreFactory.create(scope = scope) { prefsFile1 }, null)
            val uiPrefs2 = AppUiPreferencesRepository(PreferenceDataStoreFactory.create(scope = scope) { prefsFile2 }, null)
            val vm1 = UiSettingsViewModel(uiPrefs1, FakePlaybackSettingsRepository(), scopeOverride = scope)
            val vm2 = UiSettingsViewModel(uiPrefs2, FakePlaybackSettingsRepository(), scopeOverride = scope)
            val downloadsVm = DownloadsViewModel(
                serverRepository = EmptyServerRepository(),
                playbackController = MinimalPlaybackController(),
                playbackSettingsRepository = FakePlaybackSettingsRepository(),
                uiPreferencesRepository = uiPrefs1,
                otherCacheRepository = EmptyOtherCacheRepository(),
                songDao = unusedProxy<SongDao>(),
                remoteCoverCacheBytesProvider = { 0L },
                localPreviewCacheBytesProvider = { 0L },
                clearRemoteCoverCacheAction = {},
                scopeOverride = scope,
                ioDispatcher = Dispatchers.Unconfined,
                streamClearSettleDelaysMs = emptyList(),
            )

            val firstBuild = bindSettingsStorageActions(vm1, downloadsVm, onOpenDownloads = {})
            val rebuildSameOwner = bindSettingsStorageActions(vm1, downloadsVm, onOpenDownloads = {})
            val switchOwner = bindSettingsStorageActions(vm2, downloadsVm, onOpenDownloads = {})

            assertTrue(firstBuild.hasPerSourceStorageOwner)
            assertEquals(firstBuild.refreshPerSourceStorageStats, rebuildSameOwner.refreshPerSourceStorageStats)
            assertEquals(firstBuild.clearScopedStorageFeedback, rebuildSameOwner.clearScopedStorageFeedback)
            assertNotEquals(firstBuild.refreshPerSourceStorageStats, switchOwner.refreshPerSourceStorageStats)
            assertNotEquals(firstBuild.clearScopedStorageFeedback, switchOwner.clearScopedStorageFeedback)
        } finally {
            scope.cancel()
        }
    }

    private class FakePlaybackSettingsRepository : PlaybackSettingsRepository by unusedProxy() {
        override val settings: Flow<PlaybackSettings> = MutableStateFlow(PlaybackSettings())
    }

    private class EmptyServerRepository : ServerRepository by unusedProxy() {
        override val servers: Flow<ImmutableList<ServerConfig>> = flowOf(persistentListOf())
        override val activeServer: Flow<ServerConfig?> = flowOf(null)
    }

    private class FakeMinimalPluginManager : PluginManager by unusedProxy() {
        override val installedPackages: StateFlow<ImmutableList<InstalledPluginPackage>> =
            MutableStateFlow(persistentListOf())
        override val installedPlugins: StateFlow<ImmutableList<InstalledPlugin>> =
            MutableStateFlow(persistentListOf())
    }

    private class EmptyOtherCacheRepository : OtherCacheRepository by unusedProxy() {
        override suspend fun estimateDatabaseOtherCacheBytes(serverId: ServerId?): DatabaseOtherCacheBytes =
            DatabaseOtherCacheBytes()
    }

    private class MinimalPlaybackController : PlaybackController by unusedProxy() {
        override val playbackState: StateFlow<PlaybackUiState> = MutableStateFlow(PlaybackUiState())
        override val sleepTimerState: StateFlow<SleepTimerState> = MutableStateFlow(SleepTimerState())
        override val eqState: StateFlow<EqualizerState> = MutableStateFlow(EqualizerState())
        override fun getStreamCacheUsedBytes(): Long = 0L
        override fun getEncryptedSegmentCacheUsedBytes(): Long = 0L
        override fun getOfflineDownloadsUsedBytes(): Long = 0L
    }

    companion object {
        private inline fun <reified T : Any> unusedProxy(): T = Proxy.newProxyInstance(
            T::class.java.classLoader,
            arrayOf(T::class.java),
        ) { _, method, _ ->
            error("Unexpected call to ${T::class.simpleName}.${method.name}")
        } as T
    }
}
