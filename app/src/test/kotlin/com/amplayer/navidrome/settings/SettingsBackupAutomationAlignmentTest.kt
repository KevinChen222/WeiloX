package com.amplayer.navidrome.settings

import com.amplayer.navidrome.automation.AppAutomationStateProvider
import com.amplayer.navidrome.automation.ui.AutomationLyricsTelemetry
import com.amplayer.navidrome.backup.AmPlayerBackupPayload
import com.amplayer.navidrome.backup.BackupArchiveCodec
import com.amplayer.navidrome.backup.BackupParametricEq
import com.amplayer.navidrome.backup.BackupPeqBand
import com.amplayer.navidrome.backup.BackupSectionSelection
import com.amplayer.navidrome.backup.encodeBackupArtistPageStyle
import com.amplayer.navidrome.backup.encodeBackupBufferProfile
import com.amplayer.navidrome.backup.encodeBackupCacheRefreshPreset
import com.amplayer.navidrome.backup.encodeBackupCrossfadeMode
import com.amplayer.navidrome.backup.encodeBackupDsdOutputMode
import com.amplayer.navidrome.backup.encodeBackupHomeSectionKeys
import com.amplayer.navidrome.backup.encodeBackupOutputBackendPreference
import com.amplayer.navidrome.backup.encodeBackupPinnedBottomBarTabs
import com.amplayer.navidrome.backup.encodeBackupReplayGainMode
import com.amplayer.navidrome.backup.encodeBackupThemeMode
import com.amplayer.navidrome.backup.encodeBackupTrackSwipeAction
import com.amplayer.navidrome.core.automation.navigation.UiNavigationPlanner
import com.amplayer.navidrome.core.automation.navigation.UiTargetCatalogSpec
import com.amplayer.navidrome.core.automation.registry.NavigationRegistry
import com.amplayer.navidrome.core.automation.registry.TargetRegistry
import com.amplayer.navidrome.core.automation.spi.UiHostSnapshot
import com.amplayer.navidrome.core.automation.spi.UiSourceKind
import com.amplayer.navidrome.core.designsystem.components.AmTabDestination
import com.amplayer.navidrome.core.designsystem.theme.AmThemeMode
import com.amplayer.navidrome.core.lyrics.data.LyricsPreferences
import com.amplayer.navidrome.core.model.AudioBufferProfile
import com.amplayer.navidrome.core.model.AudioOutputBackendPreference
import com.amplayer.navidrome.core.model.CacheRefreshPreset
import com.amplayer.navidrome.core.model.CrossfadeMode
import com.amplayer.navidrome.core.model.DsdOutputMode
import com.amplayer.navidrome.core.model.PeqFilterType
import com.amplayer.navidrome.core.model.ReplayGainMode
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.UsbExclusiveConnectionState
import com.amplayer.navidrome.core.playback.PlaybackSettings
import com.amplayer.navidrome.core.playback.PlaybackUiState
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.data.AnimatedArtworkPrefsSnapshot
import com.amplayer.navidrome.data.AppUiPrefsSnapshot
import com.amplayer.navidrome.data.ArtistPageStyle
import com.amplayer.navidrome.data.HomeSectionKey
import com.amplayer.navidrome.data.TrackSwipeAction
import com.amplayer.navidrome.hygiene.KotlinHygieneScanner
import com.amplayer.navidrome.ui.settings.SettingsAutomationContributor
import com.amplayer.navidrome.ui.settings.SettingsSubPage
import java.io.File
import java.lang.reflect.Modifier
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Four-way alignment guard across Settings UI surfaces ([SettingsSubPage] &
 * `SettingsBackupSection`), persisted preference models ([AppUiPrefsSnapshot], [PlaybackSettings],
 * [LyricsPreferences], [AnimatedArtworkPrefsSnapshot]), Backup v6 ([AmPlayerBackupPayload]),
 * [SettingsAutomationContributor], and [AppAutomationStateProvider].
 *
 * Ensures Backup v6 wire keys remain backward-compatible and that any newly added preference,
 * Settings subpage, or backup UI target cannot silently drift out of sync with Backup v6 or
 * ADB Automation.
 */
class SettingsBackupAutomationAlignmentTest {

    private enum class BackupDisposition {
        BACKED_UP_IN_V6,
        INTENTIONALLY_DEVICE_LOCAL,
        DOCUMENTED_KNOWN_GAP,
    }

    private data class PreferenceFieldRule(
        val disposition: BackupDisposition,
        val backupWireKey: String? = null,
        val note: String = "",
    )

    private data class AlignmentAuditResult(
        val unclassifiedFields: Set<String>,
        val staleClassifiedFields: Set<String>,
        val missingBackupWireKeys: Set<String>,
    ) {
        val isClean: Boolean
            get() = unclassifiedFields.isEmpty() &&
                staleClassifiedFields.isEmpty() &&
                missingBackupWireKeys.isEmpty()
    }

    private companion object {
        val BACKUP_TARGET_REGEX = Regex(
            """(?:automationTarget|RegisterAutomationOverlay)\s*\(\s*"(settings\.backup(?:\.[a-z0-9_]+)+)"|automationTargetId\s*=\s*"(settings\.backup(?:\.[a-z0-9_]+)+)"""",
        )

        val LOCKED_V6_WIRE_KEYS: Set<String> = linkedSetOf(
            "schemaVersion",
            "exportedAtEpochMs",
            "themeModeName",
            "glassTierName",
            "wifiProfileKey",
            "cellularProfileKey",
            "streamingQualityCeilingKey",
            "replayGainModeName",
            "replayGainPreAmpDb",
            "crossfadeDurationSec",
            "crossfadeModeName",
            "playPauseFadeEnabled",
            "playPauseFadeDurationMs",
            "lyricsShowTranslation",
            "lyricsShowRomanization",
            "lyricsEnableLrcLib",
            "lyricsEnableAmllTtmlDb",
            "otherCacheLimitMb",
            "cacheRefreshPresetName",
            "imageCacheLimitMb",
            "servers",
            "directBypass",
            "plugins",
            "includedSections",
            "audioCacheLimitMb",
            "outputBackendPreferenceName",
            "bufferProfileName",
            "dsdOutputModeName",
            "pauseOnDirectOutputFailure",
            "perDeviceProfilesEnabled",
            "localScannerConfig",
            "swipeRightAction",
            "swipeLeftAction",
            "homeSectionOrder",
            "hiddenHomeSections",
            "pluginHomeSectionOrders",
            "cloudQueueSyncEnabled",
            "cloudQueueAutoResumeEnabled",
            "predictiveBackEnabled",
            "pinnedBottomBarTabs",
            "includePrereleaseUpdates",
            "artistPageStyle",
            "animatedArtworkEnabled",
            "animatedArtworkWifiOnly",
            "animatedArtworkExternalEnabled",
            "scrobbleHistorySyncEnabled",
            "disabledScrobbleServerIds",
            "parametricEq",
            "pluginInstanceConfigs",
        )

        val APP_UI_PREFS_ALIGNMENT: Map<String, PreferenceFieldRule> = linkedMapOf(
            // Backed up in Backup v6 (appearanceAndPrefs)
            "themeModeName" to PreferenceFieldRule(BackupDisposition.BACKED_UP_IN_V6, "themeModeName"),
            "glassTierName" to PreferenceFieldRule(BackupDisposition.BACKED_UP_IN_V6, "glassTierName"),
            "otherCacheLimitMb" to PreferenceFieldRule(BackupDisposition.BACKED_UP_IN_V6, "otherCacheLimitMb"),
            "cacheRefreshPreset" to PreferenceFieldRule(BackupDisposition.BACKED_UP_IN_V6, "cacheRefreshPresetName"),
            "swipeRightAction" to PreferenceFieldRule(BackupDisposition.BACKED_UP_IN_V6, "swipeRightAction"),
            "swipeLeftAction" to PreferenceFieldRule(BackupDisposition.BACKED_UP_IN_V6, "swipeLeftAction"),
            "homeSectionOrder" to PreferenceFieldRule(BackupDisposition.BACKED_UP_IN_V6, "homeSectionOrder"),
            "hiddenHomeSections" to PreferenceFieldRule(BackupDisposition.BACKED_UP_IN_V6, "hiddenHomeSections"),
            "pluginHomeSectionOrders" to PreferenceFieldRule(BackupDisposition.BACKED_UP_IN_V6, "pluginHomeSectionOrders"),
            "cloudQueueSyncEnabled" to PreferenceFieldRule(BackupDisposition.BACKED_UP_IN_V6, "cloudQueueSyncEnabled"),
            "cloudQueueAutoResumeEnabled" to PreferenceFieldRule(BackupDisposition.BACKED_UP_IN_V6, "cloudQueueAutoResumeEnabled"),
            "predictiveBackEnabled" to PreferenceFieldRule(BackupDisposition.BACKED_UP_IN_V6, "predictiveBackEnabled"),
            "pinnedBottomBarTabs" to PreferenceFieldRule(BackupDisposition.BACKED_UP_IN_V6, "pinnedBottomBarTabs"),
            "includePrereleaseUpdates" to PreferenceFieldRule(BackupDisposition.BACKED_UP_IN_V6, "includePrereleaseUpdates"),
            "artistPageStyle" to PreferenceFieldRule(BackupDisposition.BACKED_UP_IN_V6, "artistPageStyle"),
            // Intentionally device-local (local file paths / ephemeral history)
            "recentSearches" to PreferenceFieldRule(BackupDisposition.INTENTIONALLY_DEVICE_LOCAL, note = "Ephemeral local search history"),
            "customFontPath" to PreferenceFieldRule(BackupDisposition.INTENTIONALLY_DEVICE_LOCAL, note = "Device-local imported font file path"),
            "customFontName" to PreferenceFieldRule(BackupDisposition.INTENTIONALLY_DEVICE_LOCAL, note = "Paired with device-local font file"),
            "customAvatarPath" to PreferenceFieldRule(BackupDisposition.INTENTIONALLY_DEVICE_LOCAL, note = "Device-local avatar image file path"),
            "customPlaylistCovers" to PreferenceFieldRule(BackupDisposition.INTENTIONALLY_DEVICE_LOCAL, note = "Device-local cover file paths"),
            "customArtistImages" to PreferenceFieldRule(BackupDisposition.INTENTIONALLY_DEVICE_LOCAL, note = "Device-local artist image paths"),
            // Documented portable gaps (not yet in Backup v6 payload)
            "appLanguage" to PreferenceFieldRule(BackupDisposition.DOCUMENTED_KNOWN_GAP, note = "Managed via Android per-app locale API"),
            "glassBlurStrength" to PreferenceFieldRule(BackupDisposition.DOCUMENTED_KNOWN_GAP, note = "Derived/optional visual tuning"),
            "hiddenLibraryCategories" to PreferenceFieldRule(BackupDisposition.DOCUMENTED_KNOWN_GAP, note = "Library category visibility not yet in v6"),
            "libraryCategoryOrder" to PreferenceFieldRule(BackupDisposition.DOCUMENTED_KNOWN_GAP, note = "Library category order not yet in v6"),
            "libraryAlbumSortOrder" to PreferenceFieldRule(BackupDisposition.DOCUMENTED_KNOWN_GAP, note = "View sort preference not yet in v6"),
            "libraryAlbumViewMode" to PreferenceFieldRule(BackupDisposition.DOCUMENTED_KNOWN_GAP, note = "View layout preference not yet in v6"),
            "artistAlbumSortOrder" to PreferenceFieldRule(BackupDisposition.DOCUMENTED_KNOWN_GAP, note = "View sort preference not yet in v6"),
            "localDirectorySortOrder" to PreferenceFieldRule(BackupDisposition.DOCUMENTED_KNOWN_GAP, note = "View sort preference not yet in v6"),
            "librarySongSortOrder" to PreferenceFieldRule(BackupDisposition.DOCUMENTED_KNOWN_GAP, note = "View sort preference not yet in v6"),
            "nowPlayingBadgeMode" to PreferenceFieldRule(BackupDisposition.DOCUMENTED_KNOWN_GAP, note = "Badge mode preference not yet in v6"),
        )

        val PLAYBACK_SETTINGS_ALIGNMENT: Map<String, PreferenceFieldRule> = linkedMapOf(
            // Backed up in Backup v6
            "wifiProfile" to PreferenceFieldRule(BackupDisposition.BACKED_UP_IN_V6, "wifiProfileKey"),
            "cellularProfile" to PreferenceFieldRule(BackupDisposition.BACKED_UP_IN_V6, "cellularProfileKey"),
            "streamingQualityCeiling" to PreferenceFieldRule(BackupDisposition.BACKED_UP_IN_V6, "streamingQualityCeilingKey"),
            "replayGainMode" to PreferenceFieldRule(BackupDisposition.BACKED_UP_IN_V6, "replayGainModeName"),
            "replayGainPreAmpDb" to PreferenceFieldRule(BackupDisposition.BACKED_UP_IN_V6, "replayGainPreAmpDb"),
            "crossfadeDurationSec" to PreferenceFieldRule(BackupDisposition.BACKED_UP_IN_V6, "crossfadeDurationSec"),
            "crossfadeMode" to PreferenceFieldRule(BackupDisposition.BACKED_UP_IN_V6, "crossfadeModeName"),
            "cacheSizeLimitMb" to PreferenceFieldRule(BackupDisposition.BACKED_UP_IN_V6, "audioCacheLimitMb"),
            "directBypass" to PreferenceFieldRule(BackupDisposition.BACKED_UP_IN_V6, "directBypass"),
            "outputBackendPreference" to PreferenceFieldRule(BackupDisposition.BACKED_UP_IN_V6, "outputBackendPreferenceName"),
            "bufferProfile" to PreferenceFieldRule(BackupDisposition.BACKED_UP_IN_V6, "bufferProfileName"),
            "dspSettings" to PreferenceFieldRule(BackupDisposition.BACKED_UP_IN_V6, "parametricEq"),
            "perDeviceProfilesEnabled" to PreferenceFieldRule(BackupDisposition.BACKED_UP_IN_V6, "perDeviceProfilesEnabled"),
            "dsdOutputMode" to PreferenceFieldRule(BackupDisposition.BACKED_UP_IN_V6, "dsdOutputModeName"),
            "pauseOnDirectOutputFailure" to PreferenceFieldRule(BackupDisposition.BACKED_UP_IN_V6, "pauseOnDirectOutputFailure"),
            "playPauseFadeEnabled" to PreferenceFieldRule(BackupDisposition.BACKED_UP_IN_V6, "playPauseFadeEnabled"),
            "playPauseFadeDurationMs" to PreferenceFieldRule(BackupDisposition.BACKED_UP_IN_V6, "playPauseFadeDurationMs"),
            "scrobbleHistorySyncEnabled" to PreferenceFieldRule(BackupDisposition.BACKED_UP_IN_V6, "scrobbleHistorySyncEnabled"),
            "disabledScrobbleServerIds" to PreferenceFieldRule(BackupDisposition.BACKED_UP_IN_V6, "disabledScrobbleServerIds"),
            // Intentionally device-local / hardware-specific / transient
            "offlineMode" to PreferenceFieldRule(BackupDisposition.INTENTIONALLY_DEVICE_LOCAL, note = "Transient network connectivity toggle"),
            "perPodcastPlaybackSpeeds" to PreferenceFieldRule(BackupDisposition.INTENTIONALLY_DEVICE_LOCAL, note = "Per-channel runtime speed map"),
            "usbExclusiveEnabled" to PreferenceFieldRule(BackupDisposition.INTENTIONALLY_DEVICE_LOCAL, note = "Hardware-specific USB DAC exclusive mode"),
            "selectedUsbDeviceKey" to PreferenceFieldRule(BackupDisposition.INTENTIONALLY_DEVICE_LOCAL, note = "Attached USB DAC hardware identifier"),
            "usbDevicePreferences" to PreferenceFieldRule(BackupDisposition.INTENTIONALLY_DEVICE_LOCAL, note = "Attached USB DAC hardware profiles"),
            "perDeviceProfiles" to PreferenceFieldRule(BackupDisposition.INTENTIONALLY_DEVICE_LOCAL, note = "Device-bound audio route profile map"),
            // Documented portable gaps
            "encryptedSegmentCacheQuotaMb" to PreferenceFieldRule(BackupDisposition.DOCUMENTED_KNOWN_GAP, note = "Exposed in Settings UI + Automation + State; not yet in v6"),
            "wifiOnlyDownloads" to PreferenceFieldRule(BackupDisposition.DOCUMENTED_KNOWN_GAP, note = "Download network policy not yet in v6"),
            "offlineDownloadQuality" to PreferenceFieldRule(BackupDisposition.DOCUMENTED_KNOWN_GAP, note = "Download quality tier not yet in v6"),
            "playbackSpeed" to PreferenceFieldRule(BackupDisposition.DOCUMENTED_KNOWN_GAP, note = "Default playback speed not yet in v6"),
            "lockPitch" to PreferenceFieldRule(BackupDisposition.DOCUMENTED_KNOWN_GAP, note = "Pitch lock toggle not yet in v6"),
            "statusBarLyricsEnabled" to PreferenceFieldRule(BackupDisposition.DOCUMENTED_KNOWN_GAP, note = "OEM status-bar lyrics toggle not yet in v6"),
            "lockscreenLyricsEnabled" to PreferenceFieldRule(BackupDisposition.DOCUMENTED_KNOWN_GAP, note = "Lockscreen lyrics toggle not yet in v6"),
        )

        val LYRICS_PREFS_ALIGNMENT: Map<String, PreferenceFieldRule> = linkedMapOf(
            "enableLrcLib" to PreferenceFieldRule(BackupDisposition.BACKED_UP_IN_V6, "lyricsEnableLrcLib"),
            "enableAmllTtmlDb" to PreferenceFieldRule(BackupDisposition.BACKED_UP_IN_V6, "lyricsEnableAmllTtmlDb"),
            "showTranslation" to PreferenceFieldRule(BackupDisposition.BACKED_UP_IN_V6, "lyricsShowTranslation"),
            "showRomanization" to PreferenceFieldRule(BackupDisposition.BACKED_UP_IN_V6, "lyricsShowRomanization"),
            "inactiveLineBlurEnabled" to PreferenceFieldRule(BackupDisposition.DOCUMENTED_KNOWN_GAP, note = "Exposed in Automation + State; not yet in v6"),
            "keepScreenOn" to PreferenceFieldRule(BackupDisposition.DOCUMENTED_KNOWN_GAP, note = "Exposed in Automation; not yet in v6"),
        )

        val ANIMATED_ARTWORK_PREFS_ALIGNMENT: Map<String, PreferenceFieldRule> = linkedMapOf(
            "enabled" to PreferenceFieldRule(BackupDisposition.BACKED_UP_IN_V6, "animatedArtworkEnabled"),
            "wifiOnly" to PreferenceFieldRule(BackupDisposition.BACKED_UP_IN_V6, "animatedArtworkWifiOnly"),
            "externalSourceEnabled" to PreferenceFieldRule(BackupDisposition.BACKED_UP_IN_V6, "animatedArtworkExternalEnabled"),
            "externalEndpointUrl" to PreferenceFieldRule(
                BackupDisposition.INTENTIONALLY_DEVICE_LOCAL,
                note = "Protected human-only custom endpoint URL omitted from backup archives",
            ),
        )
    }

    private fun extractInstanceFieldNames(clazz: Class<*>): Set<String> =
        clazz.declaredFields
            .asSequence()
            .filter { !Modifier.isStatic(it.modifiers) && !it.isSynthetic && '$' !in it.name }
            .map { it.name }
            .toCollection(LinkedHashSet())

    private fun extractBackupPayloadWireKeys(): Set<String> {
        val descriptor = AmPlayerBackupPayload.serializer().descriptor
        return (0 until descriptor.elementsCount)
            .mapTo(LinkedHashSet()) { descriptor.getElementName(it) }
    }

    private fun auditPreferenceClass(
        actualFields: Set<String>,
        classification: Map<String, PreferenceFieldRule>,
        validBackupWireKeys: Set<String>,
    ): AlignmentAuditResult {
        val unclassified = actualFields - classification.keys
        val stale = classification.keys - actualFields
        val missingWireKeys = classification.values
            .mapNotNull { rule ->
                if (rule.disposition == BackupDisposition.BACKED_UP_IN_V6) {
                    val key = rule.backupWireKey
                    if (key == null || key !in validBackupWireKeys) key ?: "<null>" else null
                } else {
                    null
                }
            }
            .toSet()
        return AlignmentAuditResult(
            unclassifiedFields = unclassified,
            staleClassifiedFields = stale,
            missingBackupWireKeys = missingWireKeys,
        )
    }

    @Test
    fun allSettingsSubPagesAlignAcrossSettingsCenterSheetCatalogContributorAndPlanner() {
        val repoRoot = KotlinHygieneScanner.resolveRepoRoot()
        val settingsCenterFile = File(
            repoRoot,
            "app/src/main/kotlin/com/amplayer/navidrome/ui/SettingsCenterSheet.kt",
        )
        assertTrue("Missing SettingsCenterSheet.kt", settingsCenterFile.isFile)
        val settingsCenterStripped = KotlinHygieneScanner.stripCommentsOnly(settingsCenterFile.readText())

        val contributor = SettingsAutomationContributor()
        val contributorTargetsById = contributor.targets().associateBy { it.id }
        val contributorEdgesByNodeId = contributor.edges().associateBy { it.nodeId }
        val targetRegistry = TargetRegistry.createForTesting(setOf(contributor))
        val navRegistry = NavigationRegistry.createForTesting(setOf(contributor))

        assertEquals(
            "SettingsSubPage enum count changed; update SettingsCenterSheet + SettingsAutomation alignment",
            18,
            SettingsSubPage.entries.size,
        )

        val homeSnapshot = UiHostSnapshot(
            revision = 1L,
            currentPage = "home",
            currentTab = "home",
            activeSourceKind = UiSourceKind.LOCAL,
            hasLocalSource = true,
        )

        for (page in SettingsSubPage.entries) {
            assertEquals(
                "SettingsSubPage.fromSubPageParam must round-trip for ${page.name}",
                page,
                SettingsSubPage.fromSubPageParam(page.subPageParam),
            )
            val pageId = page.automationPageId

            val contribDescriptor = contributorTargetsById[pageId]
            assertNotNull("SettingsSubPage.${page.name} ('$pageId') missing from SettingsAutomationContributor", contribDescriptor)
            assertEquals(
                "protectedFromMutation mismatch on SettingsAutomationContributor for '$pageId'",
                page.protectedFromMutation,
                contribDescriptor!!.protectedFromMutation,
            )

            val specDescriptor = UiTargetCatalogSpec.findTarget(pageId)
            assertNotNull("SettingsSubPage.${page.name} ('$pageId') missing from UiTargetCatalogSpec", specDescriptor)
            assertEquals(
                "protectedFromMutation mismatch on UiTargetCatalogSpec for '$pageId'",
                page.protectedFromMutation,
                specDescriptor!!.protectedFromMutation,
            )

            val mergedDescriptor = targetRegistry.findTarget(pageId)
            assertNotNull("SettingsSubPage.${page.name} ('$pageId') missing from merged TargetRegistry", mergedDescriptor)
            assertEquals(
                "protectedFromMutation mismatch on merged TargetRegistry for '$pageId'",
                page.protectedFromMutation,
                mergedDescriptor!!.protectedFromMutation,
            )

            if (page != SettingsSubPage.ROOT) {
                assertTrue(
                    "SettingsCenterSheet.kt must route SettingsSubPage.${page.name}",
                    "SettingsSubPage.${page.name}" in settingsCenterStripped,
                )
                val edge = contributorEdgesByNodeId[pageId]
                assertNotNull("SettingsSubPage.${page.name} ('$pageId') missing NavigationNodeEdge", edge)
                assertEquals(page.parent?.automationPageId ?: "settings", edge!!.parentId)
                assertEquals(UiNavigationPlanner.STEP_OPEN_SETTINGS_SUBPAGE, edge.entryAction)
                assertEquals(page.subPageParam, edge.entryParams["subPage"])
            }

            val plan = UiNavigationPlanner.plan(
                snapshot = homeSnapshot,
                targetId = pageId,
                targetRegistry = targetRegistry,
                navigationRegistry = navRegistry,
            )
            assertTrue("UiNavigationPlanner failed for SettingsSubPage.${page.name} ('$pageId'): $plan", plan.ok && plan.reachable)
        }
    }

    @Test
    fun allSettingsBackupSectionTargetsAlignOneToOneWithSettingsAutomationContributor() {
        val repoRoot = KotlinHygieneScanner.resolveRepoRoot()
        val backupSectionFile = File(
            repoRoot,
            "app/src/main/kotlin/com/amplayer/navidrome/ui/settings/SettingsBackupSection.kt",
        )
        assertTrue("Missing SettingsBackupSection.kt", backupSectionFile.isFile)
        val stripped = KotlinHygieneScanner.stripCommentsOnly(backupSectionFile.readText())

        val uiBackupTargets = BACKUP_TARGET_REGEX.findAll(stripped)
            .mapNotNull { match -> match.groupValues[1].ifEmpty { match.groupValues[2] }.takeIf { it.isNotEmpty() } }
            .toCollection(LinkedHashSet())

        val contributor = SettingsAutomationContributor()
        val contributorBackupTargets = contributor.targets()
            .filter { it.id.startsWith("settings.backup.") }
            .associateBy { it.id }
        val targetRegistry = TargetRegistry.createForTesting(setOf(contributor))

        assertEquals(
            "SettingsBackupSection UI backup targets must match SettingsAutomationContributor 1:1",
            contributorBackupTargets.keys,
            uiBackupTargets,
        )
        assertEquals("Expected all 23 backup UI targets to be verified", 23, uiBackupTargets.size)

        for (id in uiBackupTargets) {
            assertNotNull("Backup target '$id' missing from TargetRegistry", targetRegistry.findTarget(id))
        }

        val mustBeProtected = setOf(
            "settings.backup.import",
            "settings.backup.export.section_servers",
            "settings.backup.export.include_self_hosted_credentials",
            "settings.backup.restore.confirm",
        )
        for (id in mustBeProtected) {
            assertTrue(
                "Sensitive backup target '$id' must remain protectedFromMutation=true",
                contributorBackupTargets.getValue(id).protectedFromMutation,
            )
        }
    }

    @Test
    fun backupV6WireKeysRemainLockedAndRoundTripCleanly() {
        assertEquals(6, AmPlayerBackupPayload.CURRENT_SCHEMA_VERSION)

        val actualWireKeys = extractBackupPayloadWireKeys()
        assertEquals(
            "Backup v6 AmPlayerBackupPayload wire keys changed! Maintain additive backward compatibility " +
                "and explicitly update LOCKED_V6_WIRE_KEYS when introducing a new Backup field.",
            LOCKED_V6_WIRE_KEYS,
            actualWireKeys,
        )

        val populated = AmPlayerBackupPayload(
            schemaVersion = AmPlayerBackupPayload.CURRENT_SCHEMA_VERSION,
            exportedAtEpochMs = 1_770_000_000_000L,
            themeModeName = encodeBackupThemeMode(AmThemeMode.OLED_BLACK),
            glassTierName = AppUiPrefsSnapshot.DEFAULT_GLASS_TIER_NAME,
            wifiProfileKey = "raw:0",
            cellularProfileKey = "opus:192",
            streamingQualityCeilingKey = AudioQualityTier.entries.last().wireKey,
            replayGainModeName = encodeBackupReplayGainMode(ReplayGainMode.TRACK),
            replayGainPreAmpDb = -1.5,
            crossfadeDurationSec = 4,
            crossfadeModeName = encodeBackupCrossfadeMode(CrossfadeMode.FIXED),
            playPauseFadeEnabled = true,
            playPauseFadeDurationMs = 450,
            lyricsShowTranslation = true,
            lyricsShowRomanization = true,
            lyricsEnableLrcLib = true,
            lyricsEnableAmllTtmlDb = true,
            otherCacheLimitMb = 512,
            cacheRefreshPresetName = encodeBackupCacheRefreshPreset(CacheRefreshPreset.FAST),
            imageCacheLimitMb = null,
            directBypass = true,
            includedSections = BackupSectionSelection.All.toIncludedSectionKeys(),
            audioCacheLimitMb = 2048,
            outputBackendPreferenceName = encodeBackupOutputBackendPreference(AudioOutputBackendPreference.AAUDIO_LOW_LATENCY),
            bufferProfileName = encodeBackupBufferProfile(AudioBufferProfile.entries.first()),
            dsdOutputModeName = encodeBackupDsdOutputMode(DsdOutputMode.PREFER_DOP),
            pauseOnDirectOutputFailure = true,
            perDeviceProfilesEnabled = true,
            swipeRightAction = encodeBackupTrackSwipeAction(TrackSwipeAction.PLAY_NEXT),
            swipeLeftAction = encodeBackupTrackSwipeAction(TrackSwipeAction.PLAY_LATER),
            homeSectionOrder = encodeBackupHomeSectionKeys(HomeSectionKey.entries.take(2)),
            hiddenHomeSections = encodeBackupHomeSectionKeys(listOf(HomeSectionKey.entries.last())),
            pluginHomeSectionOrders = mapOf("plugin:demo" to listOf("featured", "recent")),
            cloudQueueSyncEnabled = true,
            cloudQueueAutoResumeEnabled = false,
            predictiveBackEnabled = true,
            pinnedBottomBarTabs = encodeBackupPinnedBottomBarTabs(AmTabDestination.entries.take(1)),
            includePrereleaseUpdates = true,
            artistPageStyle = encodeBackupArtistPageStyle(ArtistPageStyle.IOS_27),
            animatedArtworkEnabled = true,
            animatedArtworkWifiOnly = false,
            animatedArtworkExternalEnabled = false,
            scrobbleHistorySyncEnabled = true,
            disabledScrobbleServerIds = listOf("plugin:demo"),
            parametricEq = BackupParametricEq(
                enabled = true,
                preampDb = -2.0,
                bands = listOf(
                    BackupPeqBand(
                        typeName = PeqFilterType.PEAK.name,
                        frequencyHz = 1000.0,
                        q = 1.4,
                        gainDb = 2.5,
                    ),
                ),
            ),
        )

        val encoded = BackupArchiveCodec.encode(populated)
        val jsonKeys = Json.parseToJsonElement(encoded).jsonObject.keys
        assertEquals(
            "Serialized Backup v6 JSON must contain every locked wire key",
            LOCKED_V6_WIRE_KEYS,
            jsonKeys,
        )

        val decoded = BackupArchiveCodec.decode(encoded).getOrThrow()
        assertEquals("Backup v6 encode/decode round-trip must be lossless", populated, decoded)
    }

    @Test
    fun allPersistedPreferenceFieldsAreExplicitlyClassifiedAgainstBackupV6() {
        val validWireKeys = extractBackupPayloadWireKeys()
        val suites = listOf(
            "AppUiPrefsSnapshot" to (extractInstanceFieldNames(AppUiPrefsSnapshot::class.java) to APP_UI_PREFS_ALIGNMENT),
            "PlaybackSettings" to (extractInstanceFieldNames(PlaybackSettings::class.java) to PLAYBACK_SETTINGS_ALIGNMENT),
            "LyricsPreferences" to (extractInstanceFieldNames(LyricsPreferences::class.java) to LYRICS_PREFS_ALIGNMENT),
            "AnimatedArtworkPrefsSnapshot" to (extractInstanceFieldNames(AnimatedArtworkPrefsSnapshot::class.java) to ANIMATED_ARTWORK_PREFS_ALIGNMENT),
        )

        val failures = mutableListOf<String>()
        for ((name, pair) in suites) {
            val (actualFields, classification) = pair
            val audit = auditPreferenceClass(actualFields, classification, validWireKeys)
            if (!audit.isClean) {
                failures += "$name alignment failure: " +
                    "unclassified=${audit.unclassifiedFields}, " +
                    "stale=${audit.staleClassifiedFields}, " +
                    "missingBackupWireKeys=${audit.missingBackupWireKeys}"
            }
        }
        assertTrue(
            "Persisted preference <-> Backup v6 alignment violations:\n${failures.joinToString("\n")}",
            failures.isEmpty(),
        )
    }

    @Test
    fun appAutomationStateProviderExposesKeySettingsObservabilityExtrasAndDetails() {
        val provider = AppAutomationStateProvider(
            activeServerIdProvider = { ServerId.forPluginInstance("demo", "primary") },
            sessionEpochProvider = { 7L },
            playbackStateProvider = {
                PlaybackUiState(
                    offlineMode = true,
                    playbackSpeed = 1.25f,
                    usbExclusiveState = UsbExclusiveConnectionState.CONNECTED,
                    dsdOutputMode = DsdOutputMode.PREFER_DOP,
                    pauseOnDirectOutputFailure = true,
                    playPauseFadeEnabled = true,
                    playPauseFadeDurationMs = 350,
                )
            },
            currentRouteProvider = { "settings.appearance" },
            uiRevisionProvider = { "r12" },
            artistPageStyleProvider = { "ios27" },
            lyricsTelemetryProvider = {
                AutomationLyricsTelemetry(
                    blurEnabled = true,
                    showTranslation = true,
                    showRomanization = true,
                )
            },
            scrobbleGlobalSyncEnabledProvider = { false },
            encryptedSegmentCacheQuotaBytesProvider = { 512L * 1024L * 1024L },
            encryptedSegmentCacheUsedBytesProvider = { 4096L },
            themeModeProvider = { "oled_black" },
            animatedArtworkPrefsProvider = {
                AnimatedArtworkPrefsSnapshot(
                    enabled = true,
                    wifiOnly = false,
                    externalSourceEnabled = true,
                )
            },
            effectiveReduceMotionProvider = { true },
        )

        val snapshot = provider.currentHostState()
        assertEquals("settings.appearance", snapshot.currentRoute)
        assertEquals("oled_black", snapshot.extras[AppAutomationStateProvider.EXTRA_THEME_MODE])
        assertEquals("ios27", snapshot.extras[AppAutomationStateProvider.EXTRA_ARTIST_PAGE_STYLE])
        assertEquals("true", snapshot.extras[AppAutomationStateProvider.EXTRA_OFFLINE_MODE])
        assertEquals("connected", snapshot.extras[AppAutomationStateProvider.EXTRA_USB_EXCLUSIVE_STATE])
        assertEquals("prefer_dop", snapshot.extras[AppAutomationStateProvider.EXTRA_DSD_OUTPUT_MODE_PREFERENCE])
        assertEquals("true", snapshot.extras[AppAutomationStateProvider.EXTRA_PAUSE_ON_DIRECT_OUTPUT_FAILURE])
        assertEquals("true", snapshot.extras[AppAutomationStateProvider.EXTRA_PLAY_PAUSE_FADE_ENABLED])
        assertEquals("350", snapshot.extras[AppAutomationStateProvider.EXTRA_PLAY_PAUSE_FADE_DURATION_MS])
        assertEquals("false", snapshot.extras[AppAutomationStateProvider.EXTRA_SCROBBLE_HISTORY_SYNC_ENABLED])
        assertEquals((512L * 1024L * 1024L).toString(), snapshot.extras[AppAutomationStateProvider.EXTRA_ENCRYPTED_SEGMENT_CACHE_QUOTA_BYTES])
        assertEquals("4096", snapshot.extras[AppAutomationStateProvider.EXTRA_ENCRYPTED_SEGMENT_CACHE_USED_BYTES])
        assertEquals("true", snapshot.extras[AppAutomationStateProvider.EXTRA_ANIMATED_ARTWORK_ENABLED])
        assertEquals("false", snapshot.extras[AppAutomationStateProvider.EXTRA_ANIMATED_ARTWORK_WIFI_ONLY])
        assertEquals("true", snapshot.extras[AppAutomationStateProvider.EXTRA_ANIMATED_ARTWORK_EXTERNAL_ENABLED])
        assertEquals("true", snapshot.extras[AppAutomationStateProvider.EXTRA_EFFECTIVE_REDUCE_MOTION])
        val details = requireNotNull(snapshot.details)
        assertEquals(true, details.lyricsBlurEnabled)
        assertEquals(true, details.lyricsShowTranslation)
        assertEquals(true, details.lyricsShowRomanization)
        assertEquals(1.25f, requireNotNull(details.playbackSpeed), 0.0001f)
    }

    @Test
    fun counterexampleUnclassifiedSettingOrBrokenBackupWireKeyFailsAudit() {
        val validWireKeys = extractBackupPayloadWireKeys()
        val withNewUnclassifiedSetting = extractInstanceFieldNames(LyricsPreferences::class.java) + "brandNewToggle"
        val unclassifiedAudit = auditPreferenceClass(
            actualFields = withNewUnclassifiedSetting,
            classification = LYRICS_PREFS_ALIGNMENT,
            validBackupWireKeys = validWireKeys,
        )
        assertFalse("Unclassified setting must fail alignment audit", unclassifiedAudit.isClean)
        assertEquals(setOf("brandNewToggle"), unclassifiedAudit.unclassifiedFields)

        val brokenWireMap = LYRICS_PREFS_ALIGNMENT + (
            "showTranslation" to PreferenceFieldRule(BackupDisposition.BACKED_UP_IN_V6, "nonExistentBackupKey")
            )
        val brokenWireAudit = auditPreferenceClass(
            actualFields = extractInstanceFieldNames(LyricsPreferences::class.java),
            classification = brokenWireMap,
            validBackupWireKeys = validWireKeys,
        )
        assertFalse("Missing Backup v6 wire key must fail alignment audit", brokenWireAudit.isClean)
        assertEquals(setOf("nonExistentBackupKey"), brokenWireAudit.missingBackupWireKeys)
    }
}
