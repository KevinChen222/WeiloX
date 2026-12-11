package com.amplayer.navidrome.ui

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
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
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.TranscodeProfile
import com.amplayer.navidrome.core.playback.PlaybackSettings
import com.amplayer.navidrome.core.playback.PlaybackSettingsRepository
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.data.AppUiPreferencesRepository
import com.amplayer.navidrome.data.AppUiPrefsSnapshot
import com.amplayer.navidrome.data.CustomArtworkKey
import com.amplayer.navidrome.data.CustomArtworkKind
import com.amplayer.navidrome.data.CustomArtworkManager
import com.amplayer.navidrome.data.CustomArtworkState
import com.amplayer.navidrome.data.CustomAvatarManager
import com.amplayer.navidrome.data.InvalidAvatar
import com.amplayer.navidrome.data.InvalidCustomArtwork
import com.amplayer.navidrome.data.InvalidCustomArtworkReason
import com.amplayer.navidrome.data.CustomFontImportResult
import com.amplayer.navidrome.data.CustomFontManager
import com.amplayer.navidrome.data.LibraryAlbumViewMode
import com.amplayer.navidrome.data.LibraryCategoryKey
import com.amplayer.navidrome.data.NowPlayingBadgeMode
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.ImmutableSet
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentSetOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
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
) : ViewModel() {

    @Inject
    constructor(
        uiPreferencesRepository: AppUiPreferencesRepository,
        playbackSettingsRepository: PlaybackSettingsRepository,
        fontManager: CustomFontManager,
        avatarManager: CustomAvatarManager,
        artworkManager: CustomArtworkManager,
    ) : this(
        uiPreferencesRepository = uiPreferencesRepository,
        playbackSettingsRepository = playbackSettingsRepository,
        scopeOverride = null,
        fontManager = fontManager,
        avatarManager = avatarManager,
        artworkManager = artworkManager,
    )

    private val scope: CoroutineScope = scopeOverride ?: viewModelScope
    private val avatarOperations = CustomAvatarOperations(scope)
    internal val customAvatarOperation = avatarOperations.state
    private val artworkOperations = CustomArtworkOperations(scope)
    internal val customArtworkEvents: Flow<CustomArtworkFeedbackEvent> = artworkOperations.events
    private val fontOperations = CustomFontOperations(scope)
    internal val customFontOperation = fontOperations.state

    val uiPrefs: StateFlow<AppUiPrefsSnapshot> = uiPreferencesRepository.preferences
        .stateIn(
            scope = scope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = AppUiPrefsSnapshot(),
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
        .map { LiquidGlassTier.ULTRA_LIQUID_GLASS }
        .distinctUntilChanged()
        .stateIn(
            scope = scope,
            started = SharingStarted.WhileSubscribed(5_000L),
            initialValue = LiquidGlassTier.ULTRA_LIQUID_GLASS,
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

    @Suppress("UNUSED_PARAMETER")
    fun setGlassTier(tier: LiquidGlassTier) {
        scope.launch {
            uiPreferencesRepository.setGlassTierName(AppUiPrefsSnapshot.DEFAULT_GLASS_TIER_NAME)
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
}

internal enum class AvatarOperation { IMPORT, RESET }
internal data class AvatarOperationState(
    val busy: AvatarOperation? = null,
    val message: String? = null,
    val isError: Boolean = false,
)

internal class CustomAvatarOperations(private val scope: CoroutineScope) {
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
                result = AvatarOperationState(message = if (operation == AvatarOperation.IMPORT) "已应用自定义头像" else "已恢复默认头像")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                val message = when (e) {
                    is InvalidAvatar -> e.message
                    is SecurityException -> "没有权限读取或保存头像"
                    else -> if (operation == AvatarOperation.IMPORT) "无法导入头像，请重试" else "无法恢复默认头像，请重试"
                }
                result = AvatarOperationState(message = message, isError = true)
            } finally {
                mutableState.value = result
            }
        }
    }
}

internal enum class CustomFontOperation { IMPORT, RESET }

internal data class CustomFontFeedback(val text: String, val isError: Boolean = false)

internal data class CustomFontOperationState(
    val busy: CustomFontOperation? = null,
    val feedback: CustomFontFeedback? = null,
)

internal class CustomFontOperations(private val scope: CoroutineScope) {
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
        CustomFontFeedback("已恢复系统默认字体")
    }

    private fun importedFeedback(displayName: String) = CustomFontFeedback(
        if (displayName.isBlank()) "已应用自定义字体" else "已应用字体：$displayName",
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
                        CustomFontOperation.IMPORT -> "无法应用字体，请重试"
                        CustomFontOperation.RESET -> "无法恢复默认字体，请重试"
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
