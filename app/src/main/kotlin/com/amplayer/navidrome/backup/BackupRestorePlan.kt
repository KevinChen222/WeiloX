package com.amplayer.navidrome.backup

import com.amplayer.navidrome.core.database.recommendations.RecommendationListenEvent
import com.amplayer.navidrome.core.designsystem.components.AmTabDestination
import com.amplayer.navidrome.core.designsystem.theme.AmThemeMode
import com.amplayer.navidrome.core.model.AudioBufferProfile
import com.amplayer.navidrome.core.model.AudioOutputBackendPreference
import com.amplayer.navidrome.core.model.CacheRefreshPreset
import com.amplayer.navidrome.core.model.CrossfadeMode
import com.amplayer.navidrome.core.model.DsdOutputMode
import com.amplayer.navidrome.core.model.ReplayGainMode
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.ServerKind
import com.amplayer.navidrome.core.model.TranscodeProfile
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.source.PluginBackupEntry
import com.amplayer.navidrome.core.network.ServerBackupEntry
import com.amplayer.navidrome.data.ArtistPageStyle
import com.amplayer.navidrome.data.HomeSectionKey
import com.amplayer.navidrome.data.TrackSwipeAction
import com.amplayer.navidrome.local.LocalScannerConfig

internal data class ValidatedListeningProfile(
    val serverId: ServerId?,
    val serverName: String,
    val serverKind: ServerKind,
    val canonicalServerKey: String?,
    val events: List<RecommendationListenEvent>,
)

internal data class ValidatedBackupRestorePlan(
    val schemaVersion: Int,
    val includedSections: Set<String>? = null,
    val availableSelection: BackupSectionSelection = BackupSectionSelection.All,
    val themeMode: AmThemeMode,
    val glassTierName: String,
    val wifiProfile: TranscodeProfile,
    val cellularProfile: TranscodeProfile,
    val streamingQualityCeiling: AudioQualityTier? = null,
    val replayGainMode: ReplayGainMode,
    val replayGainPreAmpDb: Double,
    val crossfadeDurationSec: Int,
    val crossfadeMode: CrossfadeMode? = null,
    val directBypass: Boolean?,
    val audioCacheLimitMb: Int? = null,
    val outputBackendPreference: AudioOutputBackendPreference? = null,
    val bufferProfile: AudioBufferProfile? = null,
    val dsdOutputMode: DsdOutputMode? = null,
    val perDeviceProfilesEnabled: Boolean? = null,
    val lyricsShowTranslation: Boolean,
    val lyricsShowRomanization: Boolean,
    val lyricsEnableLrcLib: Boolean,
    val lyricsEnableAmllTtmlDb: Boolean,
    val otherCacheLimitMb: Int? = null,
    val cacheRefreshPreset: CacheRefreshPreset? = null,
    val swipeRightAction: TrackSwipeAction? = null,
    val swipeLeftAction: TrackSwipeAction? = null,
    val homeSectionOrder: List<HomeSectionKey>? = null,
    val hiddenHomeSections: Set<HomeSectionKey>? = null,
    val pluginHomeSectionOrders: Map<String, List<String>>? = null,
    val cloudQueueSyncEnabled: Boolean? = null,
    val cloudQueueAutoResumeEnabled: Boolean? = null,
    val predictiveBackEnabled: Boolean? = null,
    val pinnedBottomBarTabs: List<AmTabDestination>? = null,
    val includePrereleaseUpdates: Boolean? = null,
    val artistPageStyle: ArtistPageStyle? = null,
    val serverEntries: List<ServerBackupEntry>,
    val localScannerConfig: LocalScannerConfig? = null,
    val listeningProfiles: List<ValidatedListeningProfile> = emptyList(),
    val plugins: List<PluginBackupEntry> = emptyList(),
    val pluginInstanceConfigs: List<BackupPluginInstanceConfig> = emptyList(),
) {
    override fun toString(): String =
        "ValidatedBackupRestorePlan(schemaVersion=$schemaVersion, serverCount=${serverEntries.size}, listeningProfileCount=${listeningProfiles.size}, pluginCount=${plugins.size}, pluginInstanceConfigCount=${pluginInstanceConfigs.size})"
}
