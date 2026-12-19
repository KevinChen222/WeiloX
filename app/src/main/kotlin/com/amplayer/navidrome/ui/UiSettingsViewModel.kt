package com.amplayer.navidrome.ui

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import coil3.SingletonImageLoader
import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.database.OtherCacheRepository
import com.amplayer.navidrome.core.designsystem.theme.AmThemeMode
import com.amplayer.navidrome.core.liquidglass.tokens.LiquidGlassTier
import com.amplayer.navidrome.core.model.ArtistAlbumSortOrder
import com.amplayer.navidrome.core.model.AudioBufferProfile
import com.amplayer.navidrome.core.model.AudioDeviceCategory
import com.amplayer.navidrome.core.model.AudioOutputBackendPreference
import com.amplayer.navidrome.core.model.CacheRefreshPreset
import com.amplayer.navidrome.core.model.CacheRuntimePolicy
import com.amplayer.navidrome.core.model.DsdOutputMode
import com.amplayer.navidrome.core.model.DspSettings
import com.amplayer.navidrome.core.model.LibraryAlbumSortOrder
import com.amplayer.navidrome.core.model.LibrarySongSortOrder
import com.amplayer.navidrome.core.model.LocalDirectorySortOrder
import com.amplayer.navidrome.core.model.PerDeviceAudioProfile
import com.amplayer.navidrome.core.model.ReplayGainMode
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.TranscodeProfile
import com.amplayer.navidrome.core.playback.PlaybackCacheController
import com.amplayer.navidrome.core.playback.PlaybackSettings
import com.amplayer.navidrome.core.playback.PlaybackSettingsRepository
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.source.InstalledPlugin
import com.amplayer.navidrome.core.source.PluginManager
import com.amplayer.navidrome.core.subsonic.CoverArtworkCache
import com.amplayer.navidrome.core.subsonic.ServerRepository
import com.amplayer.navidrome.data.AppLanguagePreference
import com.amplayer.navidrome.data.AppLocaleController
import com.amplayer.navidrome.data.AppUiPreferencesRepository
import com.amplayer.navidrome.data.AppUiPrefsSnapshot
import com.amplayer.navidrome.data.CustomArtworkKey
import com.amplayer.navidrome.data.CustomArtworkKind
import com.amplayer.navidrome.data.CustomArtworkManager
import com.amplayer.navidrome.data.CustomArtworkState
import com.amplayer.navidrome.data.CustomAvatarManager
import com.amplayer.navidrome.data.InvalidAvatar
import com.amplayer.navidrome.data.InvalidAvatarReason
import com.amplayer.navidrome.data.InvalidCustomArtwork
import com.amplayer.navidrome.data.InvalidCustomArtworkReason
import com.amplayer.navidrome.data.CustomFontImportResult
import com.amplayer.navidrome.data.CustomFontManager
import com.amplayer.navidrome.data.HomeSectionKey
import com.amplayer.navidrome.data.LibraryAlbumViewMode
import com.amplayer.navidrome.data.LibraryCategoryKey
import com.amplayer.navidrome.data.NowPlayingBadgeMode
import com.amplayer.navidrome.data.TrackSwipeAction
import com.amplayer.navidrome.shortcuts.AmAppShortcuts
import com.amplayer.navidrome.ui.server.displayName
import com.amplayer.navidrome.ui.settings.PerSourceStorageUiState
import com.amplayer.navidrome.ui.settings.SourceCacheUsageItem
import com.amplayer.navidrome.util.runCatchingCancellable
import com.amplayer.navidrome.widget.GlanceWidgetSync
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.Optional
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.ImmutableSet
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentSetOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Dedicated domain ViewModel for appearance, custom font, library category visibility,
 * recent search history, and playback audio settings.
 *
 * Exposes narrow `distinctUntilChanged` slices (e.g. [customFontPath], [themeMode],
 * [offlineMode]) so root and child Compose hosts only subscribe to the fields they render.
 */
@HiltViewModel
class UiSettingsViewModel internal constructor(
    private val uiPreferencesRepository: AppUiPreferencesRepository,
    private val playbackSettingsRepository: PlaybackSettingsRepository,
    scopeOverride: CoroutineScope?,
    private val fontManager: CustomFontManager? = null,
    private val avatarManager: CustomAvatarManager? = null,
    private val artworkManager: CustomArtworkManager? = null,
    private val storageDataSource: PerSourceStorageDataSource? = null,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val appContext: Context? = null,
    private val optionalPluginManager: Optional<PluginManager> = Optional.empty(),
    private val glanceWidgetSync: GlanceWidgetSync? = null,
) : ViewModel() {

    @Inject
    constructor(
        @ApplicationContext context: Context,
        uiPreferencesRepository: AppUiPreferencesRepository,
        playbackSettingsRepository: PlaybackSettingsRepository,
        fontManager: CustomFontManager,
        avatarManager: CustomAvatarManager,
        artworkManager: CustomArtworkManager,
        serverRepository: ServerRepository,
        playbackCacheController: PlaybackCacheController,
        coverArtworkCache: CoverArtworkCache,
        otherCacheRepository: OtherCacheRepository,
        optionalPluginManager: Optional<PluginManager>,
        glanceWidgetSync: GlanceWidgetSync,
    ) : this(
        uiPreferencesRepository = uiPreferencesRepository,
        playbackSettingsRepository = playbackSettingsRepository,
        scopeOverride = null,
        fontManager = fontManager,
        avatarManager = avatarManager,
        artworkManager = artworkManager,
        storageDataSource = DefaultPerSourceStorageDataSource(
            context = context,
            serverRepository = serverRepository,
            playbackCacheController = playbackCacheController,
            coverArtworkCache = coverArtworkCache,
            otherCacheRepository = otherCacheRepository,
            pluginManager = optionalPluginManager.orElse(null),
        ),
        appContext = context,
        optionalPluginManager = optionalPluginManager,
        glanceWidgetSync = glanceWidgetSync,
    )

    private val scope: CoroutineScope = scopeOverride ?: viewModelScope
    private val scopedStreamClearInFlight = AtomicBoolean(false)
    private val scopedOtherClearInFlight = AtomicBoolean(false)
    private val _perSourceStorageStats = MutableStateFlow(PerSourceStorageUiState())
    val perSourceStorageStats: StateFlow<PerSourceStorageUiState> = _perSourceStorageStats.asStateFlow()
    private val avatarOperations = CustomAvatarOperations(scope, appContext)
    internal val customAvatarOperation = avatarOperations.state
    private val artworkOperations = CustomArtworkOperations(scope)
    internal val customArtworkEvents: Flow<CustomArtworkFeedbackEvent> = artworkOperations.events
    private val fontOperations = CustomFontOperations(scope, appContext)
    internal val customFontOperation = fontOperations.state

    val uiPrefs: StateFlow<AppUiPrefsSnapshot> = uiPreferencesRepository.preferences
        .stateIn(
            scope = scope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = AppUiPrefsSnapshot(),
        )

    val appLanguage: StateFlow<AppLanguagePreference> = uiPrefs
        .map { it.appLanguage }
        .distinctUntilChanged()
        .stateIn(
            scope = scope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = appContext?.let(AppLocaleController::readCurrentLanguagePreference)
                ?: AppLanguagePreference.SYSTEM,
        )

    val themeMode: StateFlow<AmThemeMode> = uiPrefs
        .map { snapshot ->
            runCatching { AmThemeMode.valueOf(snapshot.themeModeName) }
                .getOrDefault(AmThemeMode.SYSTEM)
        }
        .distinctUntilChanged()
        .stateIn(
            scope = scope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = AmThemeMode.SYSTEM,
        )

    val glassTier: StateFlow<LiquidGlassTier> = uiPrefs
        .map { LiquidGlassTier.fromPersistedName(it.glassTierName) }
        .distinctUntilChanged()
        .stateIn(
            scope = scope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = LiquidGlassTier.Default,
        )

    val glassBlurStrength: StateFlow<Float> = uiPrefs
        .map { it.glassBlurStrength }
        .distinctUntilChanged()
        .stateIn(
            scope = scope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = AppUiPrefsSnapshot.DEFAULT_GLASS_BLUR_STRENGTH,
        )

    val customAvatarPath: StateFlow<String?> = uiPrefs
        .map { it.customAvatarPath }
        .distinctUntilChanged()
        .stateIn(scope, SharingStarted.WhileSubscribed(5_000L), null)

    val customArtworkState: StateFlow<CustomArtworkState> = uiPrefs
        .map { it.customArtworkState }
        .distinctUntilChanged()
        .stateIn(scope, SharingStarted.WhileSubscribed(5_000L), CustomArtworkState())

    val customFontPath: StateFlow<String?> = uiPrefs
        .map { it.customFontPath }
        .distinctUntilChanged()
        .stateIn(
            scope = scope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = null,
        )

    val hiddenLibraryCategories: StateFlow<ImmutableSet<LibraryCategoryKey>> = uiPrefs
        .map { it.hiddenLibraryCategories }
        .distinctUntilChanged()
        .stateIn(
            scope = scope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = persistentSetOf(),
        )

    val libraryCategoryOrder: StateFlow<ImmutableList<LibraryCategoryKey>> = uiPrefs
        .map { it.orderedLibraryCategories }
        .distinctUntilChanged()
        .stateIn(
            scope = scope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = LibraryCategoryKey.DefaultOrder,
        )

    val libraryAlbumSortOrder: StateFlow<LibraryAlbumSortOrder> = uiPrefs
        .map { it.libraryAlbumSortOrder }
        .distinctUntilChanged()
        .stateIn(
            scope = scope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = LibraryAlbumSortOrder.RECENTLY_ADDED,
        )

    val libraryAlbumViewMode: StateFlow<LibraryAlbumViewMode> = uiPrefs
        .map { it.libraryAlbumViewMode }
        .distinctUntilChanged()
        .stateIn(
            scope = scope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = LibraryAlbumViewMode.Default,
        )

    val artistAlbumSortOrder: StateFlow<ArtistAlbumSortOrder> = uiPrefs
        .map { it.artistAlbumSortOrder }
        .distinctUntilChanged()
        .stateIn(
            scope = scope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = ArtistAlbumSortOrder.Default,
        )

    val localDirectorySortOrder: StateFlow<LocalDirectorySortOrder> = uiPrefs
        .map { it.localDirectorySortOrder }
        .distinctUntilChanged()
        .stateIn(
            scope = scope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = LocalDirectorySortOrder.Default,
        )

    val librarySongSortOrder: StateFlow<LibrarySongSortOrder> = uiPrefs
        .map { it.librarySongSortOrder }
        .distinctUntilChanged()
        .stateIn(
            scope = scope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = LibrarySongSortOrder.Default,
        )

    val nowPlayingBadgeMode: StateFlow<NowPlayingBadgeMode> = uiPrefs
        .map { it.nowPlayingBadgeMode }
        .distinctUntilChanged()
        .stateIn(
            scope = scope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = NowPlayingBadgeMode.Default,
        )

    val swipeRightAction: StateFlow<TrackSwipeAction> = uiPrefs
        .map { it.swipeRightAction }
        .distinctUntilChanged()
        .stateIn(
            scope = scope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = TrackSwipeAction.DefaultRight,
        )

    val swipeLeftAction: StateFlow<TrackSwipeAction> = uiPrefs
        .map { it.swipeLeftAction }
        .distinctUntilChanged()
        .stateIn(
            scope = scope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = TrackSwipeAction.DefaultLeft,
        )

    val homeSectionOrder: StateFlow<ImmutableList<HomeSectionKey>> = uiPrefs
        .map { it.orderedHomeSections }
        .distinctUntilChanged()
        .stateIn(
            scope = scope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = HomeSectionKey.DefaultOrder,
        )

    val hiddenHomeSections: StateFlow<ImmutableSet<HomeSectionKey>> = uiPrefs
        .map { it.hiddenHomeSections }
        .distinctUntilChanged()
        .stateIn(
            scope = scope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = HomeSectionKey.DefaultHidden,
        )

    val cloudQueueSyncEnabled: StateFlow<Boolean> = uiPrefs
        .map { it.cloudQueueSyncEnabled }
        .distinctUntilChanged()
        .stateIn(
            scope = scope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = AppUiPrefsSnapshot.DEFAULT_CLOUD_QUEUE_SYNC_ENABLED,
        )

    val cloudQueueAutoResumeEnabled: StateFlow<Boolean> = uiPrefs
        .map { it.cloudQueueAutoResumeEnabled }
        .distinctUntilChanged()
        .stateIn(
            scope = scope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = AppUiPrefsSnapshot.DEFAULT_CLOUD_QUEUE_AUTO_RESUME_ENABLED,
        )

    val recentSearches: StateFlow<ImmutableList<String>> = uiPrefs
        .map { it.recentSearches }
        .distinctUntilChanged()
        .stateIn(
            scope = scope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = persistentListOf(),
        )

    val otherCacheLimitMb: StateFlow<Int> = uiPrefs
        .map { it.otherCacheLimitMb }
        .distinctUntilChanged()
        .stateIn(
            scope = scope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = CacheRuntimePolicy.otherCacheLimitMb,
        )

    val cacheRefreshPreset: StateFlow<CacheRefreshPreset> = uiPrefs
        .map { it.cacheRefreshPreset }
        .distinctUntilChanged()
        .stateIn(
            scope = scope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = CacheRuntimePolicy.refreshPreset,
        )

    val playbackSettings: StateFlow<PlaybackSettings> = playbackSettingsRepository.settings
        .stateIn(
            scope = scope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = PlaybackSettings(),
        )

    val offlineMode: StateFlow<Boolean> = playbackSettings
        .map { it.offlineMode }
        .distinctUntilChanged()
        .stateIn(
            scope = scope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = false,
        )

    fun setThemeMode(mode: AmThemeMode) {
        scope.launch {
            uiPreferencesRepository.setThemeModeName(mode.name)
        }
    }

    fun setAppLanguage(language: AppLanguagePreference) {
        scope.launch {
            uiPreferencesRepository.setAppLanguage(language)
            val ctx = appContext
            if (ctx != null) {
                AppLocaleController.applyLanguage(ctx, language)
                val localizedCtx = AppLocaleController.createLocalizedContext(ctx, language)
                AmAppShortcuts.publishDynamicShortcuts(ctx, stringContext = localizedCtx)
                glanceWidgetSync?.refreshForLocaleChange(localizedCtx)
            }
            optionalPluginManager.ifPresent { manager ->
                scope.launch(ioDispatcher) {
                    runCatchingCancellable { manager.refreshLocalizedMetadata() }
                }
            }
        }
    }

    fun setLibraryAlbumViewMode(mode: LibraryAlbumViewMode) {
        scope.launch {
            uiPreferencesRepository.setLibraryAlbumViewMode(mode)
        }
    }

    fun setNowPlayingBadgeMode(mode: NowPlayingBadgeMode) {
        scope.launch {
            uiPreferencesRepository.setNowPlayingBadgeMode(mode)
        }
    }

    fun setSwipeRightAction(action: TrackSwipeAction) {
        scope.launch {
            uiPreferencesRepository.setSwipeRightAction(action)
        }
    }

    fun setSwipeLeftAction(action: TrackSwipeAction) {
        scope.launch {
            uiPreferencesRepository.setSwipeLeftAction(action)
        }
    }

    fun toggleHomeSection(key: HomeSectionKey) {
        scope.launch {
            uiPreferencesRepository.toggleHomeSection(key)
        }
    }

    fun setHomeSectionOrder(order: List<HomeSectionKey>) {
        scope.launch {
            uiPreferencesRepository.setHomeSectionOrder(order)
        }
    }

    fun resetHomeSectionsToDefault() {
        scope.launch {
            uiPreferencesRepository.resetHomeSectionsToDefault()
        }
    }

    fun setCloudQueueSyncEnabled(enabled: Boolean) {
        scope.launch {
            uiPreferencesRepository.setCloudQueueSyncEnabled(enabled)
        }
    }

    fun setCloudQueueAutoResumeEnabled(enabled: Boolean) {
        scope.launch {
            uiPreferencesRepository.setCloudQueueAutoResumeEnabled(enabled)
        }
    }

    fun setGlassTier(tier: LiquidGlassTier) {
        scope.launch {
            uiPreferencesRepository.setGlassTierName(tier.normalizedMode().name)
        }
    }

    fun setGlassBlurStrength(strength: Float) {
        scope.launch {
            uiPreferencesRepository.setGlassBlurStrength(strength)
        }
    }

    fun importCustomAvatar(uri: Uri) = avatarOperations.run(AvatarOperation.IMPORT) {
        checkNotNull(avatarManager).importAvatar(uri)
    }

    fun clearCustomAvatar() = avatarOperations.run(AvatarOperation.RESET) {
        checkNotNull(avatarManager).clearAvatar()
    }

    fun importPlaylistCover(serverId: ServerId, playlistId: String, uri: Uri) =
        artworkOperations.run(
            kind = CustomArtworkKind.PLAYLIST_COVER,
            serverId = serverId,
            entityId = playlistId,
            operation = CustomArtworkOperationType.IMPORT,
        ) {
            checkNotNull(artworkManager).importPlaylistCover(serverId, playlistId, uri)
        }

    fun resetPlaylistCover(serverId: ServerId, playlistId: String) =
        artworkOperations.run(
            kind = CustomArtworkKind.PLAYLIST_COVER,
            serverId = serverId,
            entityId = playlistId,
            operation = CustomArtworkOperationType.RESET,
        ) {
            checkNotNull(artworkManager).clearPlaylistCover(serverId, playlistId)
        }

    fun importArtistImage(serverId: ServerId, artistId: String, uri: Uri) =
        artworkOperations.run(
            kind = CustomArtworkKind.ARTIST_IMAGE,
            serverId = serverId,
            entityId = artistId,
            operation = CustomArtworkOperationType.IMPORT,
        ) {
            checkNotNull(artworkManager).importArtistImage(serverId, artistId, uri)
        }

    fun resetArtistImage(serverId: ServerId, artistId: String) =
        artworkOperations.run(
            kind = CustomArtworkKind.ARTIST_IMAGE,
            serverId = serverId,
            entityId = artistId,
            operation = CustomArtworkOperationType.RESET,
        ) {
            checkNotNull(artworkManager).clearArtistImage(serverId, artistId)
        }

    fun importCustomFont(uri: Uri) {
        fontOperations.importFont {
            checkNotNull(fontManager).importFont(uri) { result ->
                uiPreferencesRepository.setCustomFont(result.filePath, result.displayName)
            }
        }
    }

    fun setCustomFont(path: String, displayName: String) {
        if (path.isBlank()) {
            clearCustomFont()
        } else {
            fontOperations.setFont(displayName.trim()) {
                uiPreferencesRepository.setCustomFont(path, displayName)
            }
        }
    }

    fun clearCustomFont() {
        fontOperations.reset {
            if (fontManager == null) {
                uiPreferencesRepository.clearCustomFont()
            } else {
                fontManager.clearCustomFont(uiPreferencesRepository::clearCustomFont)
            }
        }
    }

    fun setOtherCacheLimitMb(limitMb: Int) {
        scope.launch {
            uiPreferencesRepository.setOtherCacheLimitMb(limitMb)
        }
    }

    fun setImageCacheLimitMb(limitMb: Int) = setOtherCacheLimitMb(limitMb)

    fun setCacheRefreshPreset(preset: CacheRefreshPreset) {
        scope.launch {
            uiPreferencesRepository.setCacheRefreshPreset(preset)
        }
    }

    fun toggleLibraryCategory(category: LibraryCategoryKey) {
        scope.launch {
            uiPreferencesRepository.toggleLibraryCategoryVisible(category)
        }
    }

    fun setLibraryCategoryOrder(order: List<LibraryCategoryKey>) {
        scope.launch {
            uiPreferencesRepository.setLibraryCategoryOrder(order)
        }
    }

    fun setLibraryAlbumSortOrder(order: LibraryAlbumSortOrder) {
        scope.launch {
            uiPreferencesRepository.setLibraryAlbumSortOrder(order)
        }
    }

    fun setArtistAlbumSortOrder(order: ArtistAlbumSortOrder) {
        scope.launch {
            uiPreferencesRepository.setArtistAlbumSortOrder(order)
        }
    }

    fun setLocalDirectorySortOrder(order: LocalDirectorySortOrder) {
        scope.launch {
            uiPreferencesRepository.setLocalDirectorySortOrder(order)
        }
    }

    fun setLibrarySongSortOrder(order: LibrarySongSortOrder) {
        scope.launch {
            uiPreferencesRepository.setLibrarySongSortOrder(order)
        }
    }

    fun recordRecentSearch(query: String) {
        scope.launch {
            uiPreferencesRepository.recordRecentSearch(query)
        }
    }

    fun clearRecentSearches() {
        scope.launch {
            uiPreferencesRepository.clearRecentSearches()
        }
    }

    fun updateStreamingQualityCeiling(tier: AudioQualityTier) {
        scope.launch { playbackSettingsRepository.updateStreamingQualityCeiling(tier) }
    }

    fun updateWifiProfile(profile: TranscodeProfile) {
        scope.launch { playbackSettingsRepository.updateWifiProfile(profile) }
    }

    fun updateCellularProfile(profile: TranscodeProfile) {
        scope.launch { playbackSettingsRepository.updateCellularProfile(profile) }
    }

    fun updateReplayGainMode(mode: ReplayGainMode) {
        scope.launch { playbackSettingsRepository.updateReplayGainMode(mode) }
    }

    fun updateReplayGainPreAmpDb(preAmpDb: Double) {
        scope.launch { playbackSettingsRepository.updateReplayGainPreAmpDb(preAmpDb) }
    }

    fun setDirectBypass(enabled: Boolean) {
        scope.launch { playbackSettingsRepository.setDirectBypass(enabled) }
    }

    fun updateCrossfadeDurationSec(seconds: Int) {
        scope.launch { playbackSettingsRepository.updateCrossfadeDurationSec(seconds) }
    }

    fun updateOutputBackendPreference(preference: AudioOutputBackendPreference) {
        scope.launch { playbackSettingsRepository.updateOutputBackendPreference(preference) }
    }

    fun updateBufferProfile(profile: AudioBufferProfile) {
        scope.launch { playbackSettingsRepository.updateBufferProfile(profile) }
    }

    fun updateDsdOutputMode(mode: DsdOutputMode) {
        scope.launch { playbackSettingsRepository.updateDsdOutputMode(mode) }
    }

    fun updateDspSettings(dspSettings: DspSettings) {
        scope.launch { playbackSettingsRepository.updateDspSettings(dspSettings) }
    }

    fun setPerDeviceProfilesEnabled(enabled: Boolean) {
        scope.launch { playbackSettingsRepository.updatePerDeviceProfilesEnabled(enabled) }
    }

    fun updatePerDeviceProfile(profile: PerDeviceAudioProfile) {
        scope.launch { playbackSettingsRepository.updatePerDeviceProfile(profile) }
    }

    // --- Per-Source Storage Breakdown & Scoped Cache Clearing ---

    fun clearScopedStorageFeedback() {
        _perSourceStorageStats.update { current ->
            current.copy(
                lastScopedStreamFreedBytes = if (current.isClearingStreamForSource) current.lastScopedStreamFreedBytes else null,
                lastScopedStreamSourceName = if (current.isClearingStreamForSource) current.lastScopedStreamSourceName else null,
                lastScopedOtherFreedBytes = if (current.isClearingOtherForSource) current.lastScopedOtherFreedBytes else null,
                lastScopedOtherSourceName = if (current.isClearingOtherForSource) current.lastScopedOtherSourceName else null,
            )
        }
    }

    fun refreshPerSourceStorageStats() {
        val dataSource = storageDataSource ?: return
        scope.launch(ioDispatcher) {
            val measured = measurePerSourceStorage(dataSource)
            _perSourceStorageStats.update { current ->
                current.copy(
                    streamUsageBySource = measured.streamUsageBySource,
                    otherUsageBySource = measured.otherUsageBySource,
                    totalStreamCacheBytes = measured.totalStreamCacheBytes,
                    totalPluginSnapshotBytes = measured.totalPluginSnapshotBytes,
                    activeSourceId = measured.activeSourceId,
                    activeSourceName = measured.activeSourceName,
                    totalConfiguredSourceCount = measured.totalConfiguredSourceCount,
                    generation = current.generation + 1L,
                )
            }
        }
    }

    fun clearStreamCacheForServer(
        serverId: ServerId,
        displayName: String? = null,
        onCompleted: () -> Unit = {},
    ) {
        val dataSource = storageDataSource ?: return
        if (!scopedStreamClearInFlight.compareAndSet(false, true)) return
        scope.launch(ioDispatcher) {
            _perSourceStorageStats.update {
                it.copy(
                    isClearingStreamForSource = true,
                    lastScopedStreamFreedBytes = null,
                    lastScopedStreamSourceName = null,
                )
            }
            try {
                val beforeForServer = runCatchingCancellable {
                    dataSource.getStreamCacheUsageByServer()[serverId] ?: 0L
                }.getOrDefault(0L)
                val reportedFreed = runCatchingCancellable {
                    dataSource.clearStreamCacheForServer(serverId)
                }.getOrDefault(0L).coerceAtLeast(0L)
                val after = measurePerSourceStorage(dataSource)
                val afterForServer = after.streamUsageBySource
                    .firstOrNull { it.serverId == serverId }
                    ?.bytes
                    ?: 0L
                val freed = maxOf(reportedFreed, (beforeForServer - afterForServer).coerceAtLeast(0L))
                val resolvedLabel = displayName?.takeIf { it.isNotBlank() }
                    ?: after.activeSourceName?.takeIf { after.activeSourceId == serverId }
                    ?: serverId.value
                _perSourceStorageStats.update { current ->
                    current.copy(
                        streamUsageBySource = after.streamUsageBySource,
                        otherUsageBySource = after.otherUsageBySource,
                        totalStreamCacheBytes = after.totalStreamCacheBytes,
                        totalPluginSnapshotBytes = after.totalPluginSnapshotBytes,
                        activeSourceId = after.activeSourceId,
                        activeSourceName = after.activeSourceName,
                        totalConfiguredSourceCount = after.totalConfiguredSourceCount,
                        isClearingStreamForSource = false,
                        lastScopedStreamFreedBytes = freed,
                        lastScopedStreamSourceName = resolvedLabel,
                        generation = current.generation + 1L,
                    )
                }
                onCompleted()
            } finally {
                scopedStreamClearInFlight.set(false)
                _perSourceStorageStats.update { current ->
                    if (current.isClearingStreamForSource) current.copy(isClearingStreamForSource = false) else current
                }
            }
        }
    }

    fun clearOtherCacheForServer(
        serverId: ServerId,
        displayName: String? = null,
        onCompleted: () -> Unit = {},
    ) {
        val dataSource = storageDataSource ?: return
        if (!scopedOtherClearInFlight.compareAndSet(false, true)) return
        scope.launch(ioDispatcher) {
            _perSourceStorageStats.update {
                it.copy(
                    isClearingOtherForSource = true,
                    lastScopedOtherFreedBytes = null,
                    lastScopedOtherSourceName = null,
                )
            }
            try {
                val beforeSnapshot = measurePerSourceStorage(dataSource)
                val beforeForServer = beforeSnapshot.otherUsageBySource
                    .firstOrNull { it.serverId == serverId }
                    ?.bytes
                    ?: 0L
                val coverFreed = runCatchingCancellable {
                    dataSource.clearCoverCacheForServer(serverId)
                }.getOrDefault(0L).coerceAtLeast(0L)
                runCatchingCancellable { dataSource.clearImageMemoryCache() }
                val dbFreed = runCatchingCancellable {
                    dataSource.clearDatabaseOtherCache(serverId)
                }.getOrDefault(0L).coerceAtLeast(0L)
                val snapshotFreed = runCatchingCancellable {
                    dataSource.clearSnapshotCache(serverId)
                }.getOrDefault(0L).coerceAtLeast(0L)

                val after = measurePerSourceStorage(dataSource)
                val afterForServer = after.otherUsageBySource
                    .firstOrNull { it.serverId == serverId }
                    ?.bytes
                    ?: 0L
                val measuredDelta = (beforeForServer - afterForServer).coerceAtLeast(0L)
                val freed = maxOf(measuredDelta, coverFreed + dbFreed + snapshotFreed)
                val resolvedLabel = displayName?.takeIf { it.isNotBlank() }
                    ?: after.activeSourceName?.takeIf { after.activeSourceId == serverId }
                    ?: serverId.value
                _perSourceStorageStats.update { current ->
                    current.copy(
                        streamUsageBySource = after.streamUsageBySource,
                        otherUsageBySource = after.otherUsageBySource,
                        totalStreamCacheBytes = after.totalStreamCacheBytes,
                        totalPluginSnapshotBytes = after.totalPluginSnapshotBytes,
                        activeSourceId = after.activeSourceId,
                        activeSourceName = after.activeSourceName,
                        totalConfiguredSourceCount = after.totalConfiguredSourceCount,
                        isClearingOtherForSource = false,
                        lastScopedOtherFreedBytes = freed,
                        lastScopedOtherSourceName = resolvedLabel,
                        generation = current.generation + 1L,
                    )
                }
                onCompleted()
            } finally {
                scopedOtherClearInFlight.set(false)
                _perSourceStorageStats.update { current ->
                    if (current.isClearingOtherForSource) current.copy(isClearingOtherForSource = false) else current
                }
            }
        }
    }

    fun clearAllPluginSnapshotCache(onCompleted: () -> Unit = {}) {
        val dataSource = storageDataSource ?: return
        scope.launch(ioDispatcher) {
            runCatchingCancellable { dataSource.clearSnapshotCache(serverId = null) }
            val after = measurePerSourceStorage(dataSource)
            _perSourceStorageStats.update { current ->
                current.copy(
                    streamUsageBySource = after.streamUsageBySource,
                    otherUsageBySource = after.otherUsageBySource,
                    totalStreamCacheBytes = after.totalStreamCacheBytes,
                    totalPluginSnapshotBytes = after.totalPluginSnapshotBytes,
                    activeSourceId = after.activeSourceId,
                    activeSourceName = after.activeSourceName,
                    totalConfiguredSourceCount = after.totalConfiguredSourceCount,
                    generation = current.generation + 1L,
                )
            }
            onCompleted()
        }
    }

    private suspend fun measurePerSourceStorage(dataSource: PerSourceStorageDataSource): PerSourceStorageUiState {
        val servers = runCatchingCancellable { dataSource.listServers() }.getOrDefault(emptyList())
        val activeServer = runCatchingCancellable { dataSource.activeServer() }.getOrNull()
        val plugins = runCatchingCancellable { dataSource.installedPlugins() }.getOrDefault(emptyList())
        val streamByServer = runCatchingCancellable { dataSource.getStreamCacheUsageByServer() }.getOrDefault(emptyMap())
        val totalStreamBytes = runCatchingCancellable { dataSource.getTotalStreamCacheBytes() }
            .getOrElse { streamByServer.values.sum() }
            .coerceAtLeast(0L)
        val coverByServer = runCatchingCancellable { dataSource.getCoverCacheUsageByServer() }.getOrDefault(emptyMap())
        val dbOtherByServer = runCatchingCancellable { dataSource.getDatabaseOtherCacheUsageByServer() }.getOrDefault(emptyMap())
        val snapshotByServer = runCatchingCancellable { dataSource.getSnapshotCacheUsageByServer() }.getOrDefault(emptyMap())

        val mergedOtherByServer = mergeOtherCacheUsageByServer(
            coverByServer = coverByServer,
            dbOtherByServerKey = dbOtherByServer,
            snapshotByServer = snapshotByServer,
        )
        val activeId = activeServer?.id
        val unknownPluginLabel: (String) -> String = { id ->
            appContext?.getString(R.string.settings_storage_unknown_plugin, id) ?: "Plugin Source ($id)"
        }
        val localFallbackLabel = appContext?.getString(R.string.settings_storage_local_library)
            ?: "Local Music Library"
        val serverLabel: (ServerConfig) -> String = { server ->
            appContext?.resources?.let { server.displayName(it) } ?: server.name
        }
        return PerSourceStorageUiState(
            streamUsageBySource = buildSourceCacheUsageItems(
                bytesByServer = streamByServer,
                servers = servers,
                plugins = plugins,
                activeServerId = activeId,
                unknownPluginName = unknownPluginLabel,
                localFallbackName = localFallbackLabel,
                serverName = serverLabel,
            ),
            otherUsageBySource = buildSourceCacheUsageItems(
                bytesByServer = mergedOtherByServer,
                servers = servers,
                plugins = plugins,
                activeServerId = activeId,
                unknownPluginName = unknownPluginLabel,
                localFallbackName = localFallbackLabel,
                serverName = serverLabel,
            ),
            totalStreamCacheBytes = maxOf(totalStreamBytes, streamByServer.values.sum().coerceAtLeast(0L)),
            totalPluginSnapshotBytes = snapshotByServer.values.sum().coerceAtLeast(0L),
            activeSourceId = activeId,
            activeSourceName = activeServer?.let(serverLabel),
            totalConfiguredSourceCount = servers.size,
        )
    }
}

internal interface PerSourceStorageDataSource {
    suspend fun listServers(): List<ServerConfig>
    suspend fun activeServer(): ServerConfig?
    fun installedPlugins(): List<InstalledPlugin>
    fun getTotalStreamCacheBytes(): Long
    fun getStreamCacheUsageByServer(): Map<ServerId, Long>
    suspend fun clearStreamCacheForServer(serverId: ServerId): Long
    fun getCoverCacheUsageByServer(): Map<ServerId, Long>
    fun clearCoverCacheForServer(serverId: ServerId): Long
    suspend fun getDatabaseOtherCacheUsageByServer(): Map<String, Long>
    suspend fun clearDatabaseOtherCache(serverId: ServerId?): Long
    suspend fun getSnapshotCacheUsageByServer(): Map<ServerId, Long>
    suspend fun clearSnapshotCache(serverId: ServerId?): Long
    fun clearImageMemoryCache() = Unit
}

private class DefaultPerSourceStorageDataSource(
    private val context: Context,
    private val serverRepository: ServerRepository,
    private val playbackCacheController: PlaybackCacheController,
    private val coverArtworkCache: CoverArtworkCache,
    private val otherCacheRepository: OtherCacheRepository,
    private val pluginManager: PluginManager?,
) : PerSourceStorageDataSource {
    override suspend fun listServers(): List<ServerConfig> = serverRepository.servers.first()

    override suspend fun activeServer(): ServerConfig? = serverRepository.activeServer.first()

    override fun installedPlugins(): List<InstalledPlugin> =
        pluginManager?.installedPlugins?.value.orEmpty()

    override fun getTotalStreamCacheBytes(): Long =
        playbackCacheController.getStreamCacheUsedBytes().coerceAtLeast(0L)

    override fun getStreamCacheUsageByServer(): Map<ServerId, Long> =
        playbackCacheController.getStreamCacheUsageByServer()

    override suspend fun clearStreamCacheForServer(serverId: ServerId): Long =
        playbackCacheController.clearStreamCacheForServer(serverId)

    override fun getCoverCacheUsageByServer(): Map<ServerId, Long> =
        coverArtworkCache.getUsageByServer()

    override fun clearCoverCacheForServer(serverId: ServerId): Long =
        coverArtworkCache.clearForServer(serverId)

    override suspend fun getDatabaseOtherCacheUsageByServer(): Map<String, Long> =
        otherCacheRepository.estimateDatabaseOtherCacheBytesByServer()

    override suspend fun clearDatabaseOtherCache(serverId: ServerId?): Long =
        otherCacheRepository.clearRemoteOtherCache(serverId)

    override suspend fun getSnapshotCacheUsageByServer(): Map<ServerId, Long> =
        pluginManager?.getSnapshotCacheUsageByServer().orEmpty()

    override suspend fun clearSnapshotCache(serverId: ServerId?): Long =
        pluginManager?.clearSnapshotCache(serverId) ?: 0L

    override fun clearImageMemoryCache() {
        runCatching { SingletonImageLoader.get(context).memoryCache?.clear() }
    }
}

internal fun mergeOtherCacheUsageByServer(
    coverByServer: Map<ServerId, Long>,
    dbOtherByServerKey: Map<String, Long>,
    snapshotByServer: Map<ServerId, Long>,
): Map<ServerId, Long> {
    val merged = LinkedHashMap<ServerId, Long>()
    fun addBytes(id: ServerId, delta: Long) {
        if (delta <= 0L) return
        merged[id] = (merged[id] ?: 0L) + delta
    }
    coverByServer.forEach { (id, bytes) -> addBytes(id, bytes) }
    dbOtherByServerKey.forEach { (rawId, bytes) ->
        val trimmed = rawId.trim()
        if (trimmed.isNotEmpty()) addBytes(ServerId(trimmed), bytes)
    }
    snapshotByServer.forEach { (id, bytes) -> addBytes(id, bytes) }
    return merged
}

internal fun buildSourceCacheUsageItems(
    bytesByServer: Map<ServerId, Long>,
    servers: List<ServerConfig>,
    plugins: List<InstalledPlugin>,
    activeServerId: ServerId?,
    unknownPluginName: (pluginId: String) -> String = { id -> "Plugin Source ($id)" },
    localFallbackName: String = "Local Music Library",
    serverName: (ServerConfig) -> String = { it.name },
): ImmutableList<SourceCacheUsageItem> {
    val nameByServerId = HashMap<ServerId, String>(servers.size + plugins.size)
    plugins.forEach { plugin ->
        if (plugin.name.isNotBlank()) nameByServerId[plugin.serverId] = plugin.name
    }
    servers.forEach { server ->
        val label = serverName(server)
        if (label.isNotBlank()) nameByServerId[server.id] = label
    }
    return bytesByServer.entries
        .asSequence()
        .filter { (_, bytes) -> bytes > 0L }
        .map { (serverId, bytes) ->
            val displayName = nameByServerId[serverId] ?: when {
                serverId.isPluginId -> unknownPluginName(serverId.pluginIdOrNull ?: serverId.value)
                serverId.isLocalFolderId -> localFallbackName
                else -> serverId.value
            }
            SourceCacheUsageItem(
                serverId = serverId,
                displayName = displayName,
                isActive = serverId == activeServerId,
                isPlugin = serverId.isPluginId,
                bytes = bytes,
            )
        }
        .sortedWith(
            compareByDescending<SourceCacheUsageItem> { it.bytes }
                .thenByDescending { it.isActive }
                .thenBy { it.displayName },
        )
        .toImmutableList()
}

internal enum class AvatarOperation { IMPORT, RESET }
internal data class AvatarOperationState(
    val busy: AvatarOperation? = null,
    val message: String? = null,
    val isError: Boolean = false,
)

internal class CustomAvatarOperations(
    private val scope: CoroutineScope,
    private val context: Context? = null,
) {
    private val mutableState = MutableStateFlow(AvatarOperationState())
    val state = mutableState.asStateFlow()

    fun run(operation: AvatarOperation, action: suspend () -> Unit) {
        val previous = state.value
        if (previous.busy != null || !mutableState.compareAndSet(previous, AvatarOperationState(busy = operation))) return
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            var result = AvatarOperationState()
            try {
                currentCoroutineContext().ensureActive()
                action()
                val successMsg = if (operation == AvatarOperation.IMPORT) {
                    context?.getString(R.string.settings_avatar_applied) ?: "Custom avatar applied"
                } else {
                    context?.getString(R.string.settings_avatar_restored) ?: "Default avatar restored"
                }
                result = AvatarOperationState(message = successMsg)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                val message = when (e) {
                    is InvalidAvatar -> resolveInvalidAvatarMessage(e)
                    is SecurityException -> context?.getString(R.string.settings_avatar_error_no_permission)
                        ?: "No permission to read or save avatar"
                    else -> if (operation == AvatarOperation.IMPORT) {
                        context?.getString(R.string.settings_avatar_error_import_failed)
                            ?: "Unable to import avatar. Please try again."
                    } else {
                        context?.getString(R.string.settings_avatar_error_reset_failed)
                            ?: "Unable to restore default avatar. Please try again."
                    }
                }
                result = AvatarOperationState(message = message, isError = true)
            } finally {
                mutableState.value = result
            }
        }
    }

    private fun resolveInvalidAvatarMessage(e: InvalidAvatar): String? {
        val ctx = context ?: return e.message
        return when (e.reason) {
            InvalidAvatarReason.INVALID_DIMENSIONS -> ctx.getString(R.string.settings_avatar_error_invalid_dimensions)
            InvalidAvatarReason.TOO_LARGE -> ctx.getString(R.string.settings_avatar_error_too_large)
            InvalidAvatarReason.EMPTY -> ctx.getString(R.string.settings_avatar_error_empty)
            InvalidAvatarReason.UNSUPPORTED_URI -> ctx.getString(R.string.settings_avatar_error_unsupported_uri)
            InvalidAvatarReason.UNREADABLE -> ctx.getString(R.string.settings_avatar_error_unreadable)
            InvalidAvatarReason.CORRUPT -> ctx.getString(R.string.settings_avatar_error_corrupt)
            InvalidAvatarReason.CUSTOM -> e.message
        }
    }
}

internal enum class CustomFontOperation { IMPORT, RESET }

internal data class CustomFontFeedback(val text: String, val isError: Boolean = false)

internal data class CustomFontOperationState(
    val busy: CustomFontOperation? = null,
    val feedback: CustomFontFeedback? = null,
)

internal class CustomFontOperations(
    private val scope: CoroutineScope,
    private val context: Context? = null,
) {
    private val mutableState = MutableStateFlow(CustomFontOperationState())
    val state = mutableState.asStateFlow()

    fun importFont(performImport: suspend () -> CustomFontImportResult) = start(CustomFontOperation.IMPORT) {
        when (val result = performImport()) {
            is CustomFontImportResult.Failure -> CustomFontFeedback(result.message, isError = true)
            is CustomFontImportResult.Success -> importedFeedback(result.displayName)
        }
    }

    fun setFont(displayName: String, saveFont: suspend () -> Unit) = start(CustomFontOperation.IMPORT) {
        saveFont()
        importedFeedback(displayName)
    }

    fun reset(clearFont: suspend () -> Unit) = start(CustomFontOperation.RESET) {
        clearFont()
        CustomFontFeedback(
            context?.getString(R.string.settings_font_restored) ?: "System default font restored",
        )
    }

    private fun importedFeedback(displayName: String) = CustomFontFeedback(
        if (displayName.isBlank()) {
            context?.getString(R.string.settings_font_applied_generic) ?: "Custom font applied"
        } else {
            context?.getString(R.string.settings_font_applied_named, displayName) ?: "Font applied: $displayName"
        },
    )

    private fun start(operation: CustomFontOperation, run: suspend () -> CustomFontFeedback) {
        val previous = state.value
        val inProgress = CustomFontOperationState(busy = operation)
        if (previous.busy != null || !mutableState.compareAndSet(previous, inProgress)) return
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            var feedback: CustomFontFeedback? = null
            try {
                currentCoroutineContext().ensureActive()
                feedback = run()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                feedback = CustomFontFeedback(
                    text = when (operation) {
                        CustomFontOperation.IMPORT -> context?.getString(R.string.settings_font_error_apply_failed)
                            ?: "Unable to apply font. Please try again."
                        CustomFontOperation.RESET -> context?.getString(R.string.settings_font_error_reset_failed)
                            ?: "Unable to restore default font. Please try again."
                    },
                    isError = true,
                )
            } finally {
                mutableState.value = CustomFontOperationState(feedback = feedback)
            }
        }
    }
}

internal enum class CustomArtworkOperationType { IMPORT, RESET }

internal enum class CustomArtworkFeedbackMessage {
    PLAYLIST_COVER_APPLIED,
    PLAYLIST_COVER_RESET,
    ARTIST_PHOTO_APPLIED,
    ARTIST_PHOTO_RESET,
    ERROR_UNSUPPORTED_URI,
    ERROR_UNREADABLE,
    ERROR_EMPTY,
    ERROR_TOO_LARGE,
    ERROR_INVALID_DIMENSIONS,
    ERROR_DECODE_FAILED,
    ERROR_NO_PERMISSION,
    ERROR_PLAYLIST_IMPORT_FAILED,
    ERROR_PLAYLIST_RESET_FAILED,
    ERROR_ARTIST_IMPORT_FAILED,
    ERROR_ARTIST_RESET_FAILED,
}

internal data class CustomArtworkFeedbackEvent(
    val message: CustomArtworkFeedbackMessage,
    val isError: Boolean = false,
)

internal class CustomArtworkOperations(private val scope: CoroutineScope) {
    private val inFlight = MutableStateFlow<Set<String>>(emptySet())
    private val feedback = Channel<CustomArtworkFeedbackEvent>(Channel.BUFFERED)
    val busyTargets: StateFlow<Set<String>> = inFlight.asStateFlow()
    val events: Flow<CustomArtworkFeedbackEvent> = feedback.receiveAsFlow()

    fun run(
        kind: CustomArtworkKind,
        serverId: ServerId,
        entityId: String,
        operation: CustomArtworkOperationType,
        action: suspend () -> Unit,
    ) {
        if (entityId.isBlank()) return
        val targetKey = "${kind.name}:${CustomArtworkKey.encode(serverId, entityId)}"
        var claimed = false
        inFlight.update { current ->
            if (targetKey in current) {
                current
            } else {
                claimed = true
                current + targetKey
            }
        }
        if (!claimed) return

        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                currentCoroutineContext().ensureActive()
                action()
                feedback.trySend(
                    CustomArtworkFeedbackEvent(
                        message = successMessage(kind, operation),
                        isError = false,
                    ),
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                feedback.trySend(
                    CustomArtworkFeedbackEvent(
                        message = errorMessage(kind, operation, e),
                        isError = true,
                    ),
                )
            } finally {
                inFlight.update { it - targetKey }
            }
        }
    }

    private fun successMessage(
        kind: CustomArtworkKind,
        operation: CustomArtworkOperationType,
    ): CustomArtworkFeedbackMessage = when (kind) {
        CustomArtworkKind.PLAYLIST_COVER -> when (operation) {
            CustomArtworkOperationType.IMPORT -> CustomArtworkFeedbackMessage.PLAYLIST_COVER_APPLIED
            CustomArtworkOperationType.RESET -> CustomArtworkFeedbackMessage.PLAYLIST_COVER_RESET
        }
        CustomArtworkKind.ARTIST_IMAGE -> when (operation) {
            CustomArtworkOperationType.IMPORT -> CustomArtworkFeedbackMessage.ARTIST_PHOTO_APPLIED
            CustomArtworkOperationType.RESET -> CustomArtworkFeedbackMessage.ARTIST_PHOTO_RESET
        }
    }

    private fun errorMessage(
        kind: CustomArtworkKind,
        operation: CustomArtworkOperationType,
        error: Exception,
    ): CustomArtworkFeedbackMessage = when (error) {
        is InvalidCustomArtwork -> when (error.reason) {
            InvalidCustomArtworkReason.UNSUPPORTED_URI -> CustomArtworkFeedbackMessage.ERROR_UNSUPPORTED_URI
            InvalidCustomArtworkReason.UNREADABLE -> CustomArtworkFeedbackMessage.ERROR_UNREADABLE
            InvalidCustomArtworkReason.EMPTY -> CustomArtworkFeedbackMessage.ERROR_EMPTY
            InvalidCustomArtworkReason.TOO_LARGE -> CustomArtworkFeedbackMessage.ERROR_TOO_LARGE
            InvalidCustomArtworkReason.INVALID_DIMENSIONS -> CustomArtworkFeedbackMessage.ERROR_INVALID_DIMENSIONS
            InvalidCustomArtworkReason.DECODE_FAILED -> CustomArtworkFeedbackMessage.ERROR_DECODE_FAILED
        }
        is SecurityException -> CustomArtworkFeedbackMessage.ERROR_NO_PERMISSION
        else -> when (kind) {
            CustomArtworkKind.PLAYLIST_COVER -> when (operation) {
                CustomArtworkOperationType.IMPORT -> CustomArtworkFeedbackMessage.ERROR_PLAYLIST_IMPORT_FAILED
                CustomArtworkOperationType.RESET -> CustomArtworkFeedbackMessage.ERROR_PLAYLIST_RESET_FAILED
            }
            CustomArtworkKind.ARTIST_IMAGE -> when (operation) {
                CustomArtworkOperationType.IMPORT -> CustomArtworkFeedbackMessage.ERROR_ARTIST_IMPORT_FAILED
                CustomArtworkOperationType.RESET -> CustomArtworkFeedbackMessage.ERROR_ARTIST_RESET_FAILED
            }
        }
    }
}
