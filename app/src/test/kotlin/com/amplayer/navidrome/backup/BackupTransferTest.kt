package com.amplayer.navidrome.backup

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.amplayer.navidrome.core.database.entity.DailyRecommendationListenEventEntity
import com.amplayer.navidrome.core.database.recommendations.RecommendationListenEvent
import com.amplayer.navidrome.core.designsystem.theme.AmThemeMode
import com.amplayer.navidrome.core.lyrics.data.LyricsPreferences
import com.amplayer.navidrome.core.lyrics.data.LyricsPreferencesRepository
import com.amplayer.navidrome.core.model.AudioBufferProfile
import com.amplayer.navidrome.core.model.AudioFormat
import com.amplayer.navidrome.core.model.AudioOutputBackendPreference
import com.amplayer.navidrome.core.model.AuthMode
import com.amplayer.navidrome.core.model.CacheRefreshPreset
import com.amplayer.navidrome.core.model.DsdOutputMode
import com.amplayer.navidrome.core.model.EndpointNetworkScope
import com.amplayer.navidrome.core.model.EndpointRouteMode
import com.amplayer.navidrome.core.model.EndpointTlsMode
import com.amplayer.navidrome.core.model.ReplayGainMode
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerEndpoint
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.ServerKind
import com.amplayer.navidrome.core.model.TranscodeProfile
import com.amplayer.navidrome.core.playback.OfflineDownloadQuality
import com.amplayer.navidrome.core.playback.PlaybackSettings
import com.amplayer.navidrome.core.playback.PlaybackSettingsRepository
import com.amplayer.navidrome.core.source.AudioQualityTier
import com.amplayer.navidrome.core.source.InstalledPlugin
import com.amplayer.navidrome.core.source.PluginAuthState
import com.amplayer.navidrome.core.source.PluginBackupEntry
import com.amplayer.navidrome.core.source.PluginImportResult
import com.amplayer.navidrome.core.source.PluginKind
import com.amplayer.navidrome.core.source.PluginManager
import com.amplayer.navidrome.core.source.PluginPreviewInfo
import com.amplayer.navidrome.core.source.PluginQrPollResult
import com.amplayer.navidrome.core.source.PluginQrSession
import com.amplayer.navidrome.core.network.ServerBackupEntry
import com.amplayer.navidrome.core.network.ServerDraft
import com.amplayer.navidrome.core.network.ServerRepository
import com.amplayer.navidrome.core.network.normalizeAndValidateServerBackup
import com.amplayer.navidrome.data.AppUiPreferencesRepository
import com.amplayer.navidrome.data.TrackSwipeAction
import com.amplayer.navidrome.local.LocalScannerConfig
import com.amplayer.navidrome.ui.settings.formatBackupRestoreFailureMessage
import com.amplayer.navidrome.ui.settings.formatV2DowngradeWarningMessage
import java.io.File
import java.util.Base64
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * End-to-end pure-JVM tests for [BackupTransfer], [BackupManager.decode], stable wire codecs,
 * legacy v1/v2 restore writes, pre-mutation validation, structured partial-failure reporting,
 * and same-file retry idempotency.
 */
class BackupTransferTest {

    @Test
    fun stableCodecsRoundTripAllPublishedReplayGainAndThemeModes() {
        val expectedReplayGainTokens = mapOf(
            ReplayGainMode.OFF to "OFF",
            ReplayGainMode.TRACK to "TRACK",
            ReplayGainMode.ALBUM to "ALBUM",
            ReplayGainMode.AUTO to "AUTO",
        )
        assertEquals(ReplayGainMode.entries.toSet(), expectedReplayGainTokens.keys)
        for ((mode, token) in expectedReplayGainTokens) {
            assertEquals(token, encodeBackupReplayGainMode(mode))
            assertEquals(mode, decodeBackupReplayGainMode(token))
        }
        assertTrue(runCatching { decodeBackupReplayGainMode("LOUDNESS") }.isFailure)

        val expectedThemeTokens = mapOf(
            AmThemeMode.SYSTEM to "SYSTEM",
            AmThemeMode.LIGHT to "LIGHT",
            AmThemeMode.DARK to "DARK",
            AmThemeMode.OLED_BLACK to "OLED_BLACK",
        )
        assertEquals(AmThemeMode.entries.toSet(), expectedThemeTokens.keys)
        for ((mode, token) in expectedThemeTokens) {
            assertEquals(token, encodeBackupThemeMode(mode))
            assertEquals(mode, decodeBackupThemeMode(token))
        }
        assertTrue(runCatching { decodeBackupThemeMode("SEPIA") }.isFailure)
    }

    @Test
    fun legacyV1BackupRestoresPreferencesEndToEndWithoutTouchingExistingServers() = withTempUiPrefs { uiPrefs ->
        val existingServer = ServerConfig(
            id = ServerId("existing-1"),
            name = "Existing Server",
            primaryUrl = "https://existing.example.com",
            username = "alice",
            isActive = true,
        )
        val playbackRepo = InMemoryPlaybackSettingsRepository(
            PlaybackSettings(offlineMode = true, cacheSizeLimitMb = 768),
        )
        val lyricsRepo = InMemoryLyricsPreferencesRepository()
        val serverRepo = IdempotentServerRepository(
            initial = listOf(ServerBackupEntry(existingServer, "existing-secret")),
        )
        val transfer = BackupTransfer(uiPrefs, playbackRepo, lyricsRepo, serverRepo)

        val legacyV1Json = """
            {
              "schemaVersion": 1,
              "exportedAtEpochMs": 1735000000000,
              "themeModeName": "LIGHT",
              "glassTierName": "ULTRA_LIQUID_GLASS",
              "wifiProfileKey": "flac:0",
              "cellularProfileKey": "opus:128",
              "replayGainModeName": "ALBUM",
              "replayGainPreAmpDb": -2.5,
              "crossfadeDurationSec": 5,
              "lyricsShowTranslation": false,
              "lyricsShowRomanization": true,
              "lyricsEnableLrcLib": true,
              "lyricsEnableAmllTtmlDb": true,
              "backdropStyleName": "COVER_BLUR",
              "servers": [{
                "name": "Legacy Ref Only",
                "primaryUrl": "https://legacy.example.com",
                "username": "listener",
                "authModeName": "SUBSONIC_TOKEN_SALT"
              }]
            }
        """.trimIndent()

        for (raw in listOf(legacyV1Json, legacyV1Json.replace("\"schemaVersion\": 1,", ""))) {
            val payload = BackupManager.decode(raw).getOrThrow()
            assertEquals(1, payload.schemaVersion)
            transfer.restore(payload)

            assertEquals("LIGHT", uiPrefs.preferences.first().themeModeName)
            val audio = playbackRepo.settings.first()
            assertEquals(TranscodeProfile(AudioFormat.FLAC, 0), audio.wifiProfile)
            assertEquals(TranscodeProfile(AudioFormat.OPUS, 128), audio.cellularProfile)
            assertEquals(ReplayGainMode.ALBUM, audio.replayGainMode)
            assertEquals(-2.5, audio.replayGainPreAmpDb, 1e-6)
            assertEquals(5, audio.crossfadeDurationSec)
            assertTrue("Non-backup playback fields must remain intact", audio.offlineMode)
            assertEquals(768, audio.cacheSizeLimitMb)

            val lyrics = lyricsRepo.currentPreferences()
            assertFalse(lyrics.showTranslation)
            assertTrue(lyrics.showRomanization)
            assertTrue(lyrics.enableLrcLib)
            assertTrue(lyrics.enableAmllTtmlDb)

            assertEquals(0, serverRepo.restoreCalls)
            assertEquals(listOf(existingServer.id), serverRepo.currentConfigs().map { it.id })
            assertEquals(existingServer.id, serverRepo.activeServer.first()?.id)
        }
    }

    @Test
    fun legacyV2SingleFallbackBackupRestoresThemeAudioLyricsAndActiveServerEndToEnd() = withTempUiPrefs { uiPrefs ->
        val playbackRepo = InMemoryPlaybackSettingsRepository()
        val lyricsRepo = InMemoryLyricsPreferencesRepository()
        val serverRepo = IdempotentServerRepository()
        val transfer = BackupTransfer(uiPrefs, playbackRepo, lyricsRepo, serverRepo)

        val legacyV2Json = """
            {
              "schemaVersion": 2,
              "exportedAtEpochMs": 1735000000000,
              "themeModeName": "DARK",
              "wifiProfileKey": "raw:0",
              "cellularProfileKey": "opus:96",
              "replayGainModeName": "TRACK",
              "replayGainPreAmpDb": 1.5,
              "crossfadeDurationSec": 3,
              "lyricsShowTranslation": true,
              "lyricsShowRomanization": true,
              "lyricsEnableLrcLib": false,
              "lyricsEnableAmllTtmlDb": true,
              "servers": [{
                "id": "legacy-v2-server",
                "name": "Legacy V2",
                "primaryUrl": "https://primary.example.com/navidrome/",
                "fallbackUrl": "https://legacy-fallback.example.com/navidrome",
                "username": "listener",
                "authModeName": "SUBSONIC_TOKEN_SALT",
                "isActive": true,
                "credential": "secret-pass"
              }]
            }
        """.trimIndent()

        val payload = BackupManager.decode(legacyV2Json).getOrThrow()
        val summary = transfer.restore(payload)

        assertEquals("DARK", uiPrefs.preferences.first().themeModeName)
        val audio = playbackRepo.settings.first()
        assertEquals(TranscodeProfile(AudioFormat.RAW, 0), audio.wifiProfile)
        assertEquals(TranscodeProfile(AudioFormat.OPUS, 96), audio.cellularProfile)
        assertEquals(ReplayGainMode.TRACK, audio.replayGainMode)
        assertEquals(1.5, audio.replayGainPreAmpDb, 1e-6)
        assertEquals(3, audio.crossfadeDurationSec)

        val lyrics = lyricsRepo.currentPreferences()
        assertTrue(lyrics.showTranslation)
        assertTrue(lyrics.showRomanization)
        assertFalse(lyrics.enableLrcLib)
        assertTrue(lyrics.enableAmllTtmlDb)

        // Without weilox.navidrome plugin installed, legacy SUBSONIC server is safely deferred
        assertEquals(1, summary.deferredLegacySubsonicServerCount)
        assertEquals(listOf("Legacy V2"), summary.deferredLegacySubsonicServerNames)
        assertEquals(0, serverRepo.restoreCalls)
        assertTrue(serverRepo.currentConfigs().isEmpty())
    }

    @Test
    fun invalidSettingsOrServersAreRejectedBeforeConfirmationAndBeforeAnyMutation() = withTempUiPrefs { uiPrefs ->
        uiPrefs.setThemeModeName("LIGHT")
        val initialAudio = PlaybackSettings(
            wifiProfile = TranscodeProfile(AudioFormat.FLAC, 0),
            replayGainMode = ReplayGainMode.TRACK,
            crossfadeDurationSec = 4,
        )
        val playbackRepo = InMemoryPlaybackSettingsRepository(initialAudio)
        val lyricsRepo = InMemoryLyricsPreferencesRepository(
            LyricsPreferences(showTranslation = false, enableLrcLib = true),
        )
        val serverRepo = IdempotentServerRepository()
        val transfer = BackupTransfer(uiPrefs, playbackRepo, lyricsRepo, serverRepo)

        val invalidPayloads = listOf(
            AmPlayerBackupPayload(themeModeName = "INVALID_THEME"),
            AmPlayerBackupPayload(wifiProfileKey = "bogus:128"),
            AmPlayerBackupPayload(cellularProfileKey = "opus:-1"),
            AmPlayerBackupPayload(replayGainModeName = "INVALID_RG"),
            AmPlayerBackupPayload(replayGainPreAmpDb = 24.0),
            AmPlayerBackupPayload(crossfadeDurationSec = 99),
            AmPlayerBackupPayload(
                themeModeName = "DARK",
                servers = listOf(
                    BackupServerProfile(
                        id = null,
                        name = "Broken Server",
                        primaryUrl = "https://broken.example.com",
                        username = "u",
                        authModeName = AuthMode.SUBSONIC_TOKEN_SALT.name,
                        isActive = true,
                        credential = "pw",
                    ),
                ),
            ),
        )

        for (badPayload in invalidPayloads) {
            val encoded = BackupManager.encode(badPayload)
            assertTrue("decode must reject invalid backup before confirmation: $badPayload", BackupManager.decode(encoded).isFailure)

            try {
                transfer.restore(badPayload)
                fail("restore must reject invalid backup before any write: $badPayload")
            } catch (e: BackupRestoreException) {
                assertEquals(BackupRestoreStage.VALIDATION, e.failedStage)
                assertTrue("No stages may have been applied before validation failure", e.appliedStages.isEmpty())
                val notice = formatBackupRestoreFailureMessage(e)
                assertTrue(notice.contains("without modifying existing settings"))
            }
        }

        // Verify zero mutations occurred across all stores
        assertEquals("LIGHT", uiPrefs.preferences.first().themeModeName)
        assertEquals(initialAudio, playbackRepo.settings.first())
        assertEquals(LyricsPreferences(showTranslation = false, enableLrcLib = true), lyricsRepo.currentPreferences())
        assertEquals(0, serverRepo.restoreCalls)
    }

    @Test
    fun finalStepServerRestoreFailureReportsAppliedStagesWithoutLeakingCredentialsAndRetryIsIdempotent() = withTempUiPrefs { uiPrefs ->
        val secretCredential = "SUPER_SECRET_PASSWORD_987654"
        val existingOther = ServerConfig(
            id = ServerId("keep-me"),
            name = "Keep Me",
            primaryUrl = "https://keep.example.com",
            username = "keeper",
            isActive = true,
        )
        val playbackRepo = InMemoryPlaybackSettingsRepository()
        val lyricsRepo = InMemoryLyricsPreferencesRepository()
        val serverRepo = IdempotentServerRepository(
            initial = listOf(ServerBackupEntry(existingOther, "keep-secret")),
            failNextRestoreWith = IllegalStateException("Keystore error encrypting $secretCredential"),
        )
        val transfer = BackupTransfer(uiPrefs, playbackRepo, lyricsRepo, serverRepo)

        val backupJson = """
            {
              "schemaVersion": 2,
              "exportedAtEpochMs": 1735000000000,
              "themeModeName": "OLED_BLACK",
              "wifiProfileKey": "flac:0",
              "cellularProfileKey": "opus:160",
              "replayGainModeName": "ALBUM",
              "replayGainPreAmpDb": -1.0,
              "crossfadeDurationSec": 6,
              "lyricsShowTranslation": false,
              "lyricsShowRomanization": true,
              "lyricsEnableLrcLib": true,
              "lyricsEnableAmllTtmlDb": false,
              "servers": [
                {
                  "id": "local:imported-1",
                  "name": "Primary Local",
                  "primaryUrl": "content://com.android.externalstorage.documents/tree/primary%3AMusic",
                  "username": "local",
                  "authModeName": "SUBSONIC_TOKEN_SALT",
                  "kindName": "LOCAL_FOLDER",
                  "isActive": true
                }
              ]
            }
        """.trimIndent()

        val payload = BackupManager.decode(backupJson).getOrThrow()

        // First attempt: preferences succeed, final server restore fails
        val caught = try {
            transfer.restore(payload)
            fail("Expected BackupRestoreException when server restore fails")
            error("unreachable")
        } catch (e: BackupRestoreException) {
            e
        }

        assertEquals(BackupRestoreStage.SERVERS, caught.failedStage)
        assertEquals(
            setOf(BackupRestoreStage.PLAYBACK, BackupRestoreStage.APPEARANCE, BackupRestoreStage.LYRICS),
            caught.appliedStages,
        )
        assertFalse("Exception message must not leak credentials", caught.message.orEmpty().contains(secretCredential))

        val userNotice = formatBackupRestoreFailureMessage(caught)
        assertTrue(userNotice.contains("playback settings"))
        assertTrue(userNotice.contains("appearance & theme"))
        assertTrue(userNotice.contains("lyrics preferences"))
        assertTrue(userNotice.contains("server list failed to restore"))
        assertTrue(userNotice.contains("retry"))
        assertFalse("User notice must not leak credentials", userNotice.contains(secretCredential))

        // Preferences were already persisted, while servers remain untouched
        assertEquals("OLED_BLACK", uiPrefs.preferences.first().themeModeName)
        assertEquals(ReplayGainMode.ALBUM, playbackRepo.settings.first().replayGainMode)
        assertEquals(6, playbackRepo.settings.first().crossfadeDurationSec)
        assertEquals(listOf(ServerId("keep-me")), serverRepo.currentConfigs().map { it.id })

        // Retry with the exact same backup file -> succeeds cleanly
        val retryPayload = BackupManager.decode(backupJson).getOrThrow()
        transfer.restore(retryPayload)
        // Even a third full restore of the same file must be completely idempotent (no duplicates!)
        transfer.restore(retryPayload)

        assertEquals(2, serverRepo.currentConfigs().size)
        assertEquals(
            listOf(ServerId("local:imported-1"), ServerId("keep-me")),
            serverRepo.currentConfigs().map { it.id },
        )
        assertEquals(ServerId("local:imported-1"), serverRepo.activeServer.first()?.id)
        assertEquals("OLED_BLACK", uiPrefs.preferences.first().themeModeName)
        assertEquals(ReplayGainMode.ALBUM, playbackRepo.settings.first().replayGainMode)
        assertEquals(6, playbackRepo.settings.first().crossfadeDurationSec)
        assertEquals(
            LyricsPreferences(
                enableLrcLib = true,
                enableAmllTtmlDb = false,
                showTranslation = false,
                showRomanization = true,
            ),
            lyricsRepo.currentPreferences(),
        )
    }

    @Test
    fun v3SnapshotAndRestorePreservesStage1CachePoliciesMultiEndpointsAndV2DowngradeWarning() = withTempUiPrefs { uiPrefs ->
        uiPrefs.setThemeModeName("OLED_BLACK")
        uiPrefs.setOtherCacheLimitMb(768)
        uiPrefs.setCacheRefreshPreset(CacheRefreshPreset.DATA_SAVER)

        val pinLan = List(32) { "EF" }.joinToString(":")
        val multiEndpointServer = ServerConfig(
            id = ServerId("v3-home-nas"),
            name = "Home NAS v3",
            primaryUrl = "http://192.168.1.20:4533",
            fallbackUrl = "https://nas.example.com",
            fallbackUrls = listOf("https://nas.example.com"),
            username = "alice",
            isActive = true,
            allowInsecureHttp = true,
            endpoints = listOf(
                ServerEndpoint(
                    id = "ep-lan",
                    label = "局域网直连",
                    url = "http://192.168.1.20:4533",
                    enabled = true,
                    allowInsecureHttp = true,
                    tlsMode = EndpointTlsMode.SYSTEM_DEFAULT,
                    networkScope = EndpointNetworkScope.WIFI_OR_LAN,
                ),
                ServerEndpoint(
                    id = "ep-wan",
                    label = "公网反代",
                    url = "https://nas.example.com",
                    enabled = true,
                    allowInsecureHttp = false,
                    tlsMode = EndpointTlsMode.PINNED_SHA256,
                    pinnedCertSha256 = pinLan,
                    networkScope = EndpointNetworkScope.CELLULAR,
                ),
            ),
            routeMode = EndpointRouteMode.LOCK_PINNED,
            preferredEndpointId = "ep-wan",
        )
        val secret = "TOP_SECRET_V3_PASS"
        val sourceServerRepo = IdempotentServerRepository(
            initial = listOf(ServerBackupEntry(multiEndpointServer, secret)),
        )
        val sourceTransfer = BackupTransfer(
            uiPrefs,
            InMemoryPlaybackSettingsRepository(),
            InMemoryLyricsPreferencesRepository(),
            sourceServerRepo,
        )

        val exported = sourceTransfer.snapshot()
        assertEquals(6, exported.schemaVersion)
        assertEquals(768, exported.otherCacheLimitMb)
        assertEquals("DATA_SAVER", exported.cacheRefreshPresetName)

        // Downgrade assessment warns cleanly without leaking secret
        val assessment = sourceTransfer.prepareV2Export()
        assertTrue(assessment is V2ExportAssessment.RequiresDecision)
        val decision = assessment as V2ExportAssessment.RequiresDecision
        val warningText = formatV2DowngradeWarningMessage(decision.issues)
        assertTrue(warningText.contains("Home NAS v3"))
        assertFalse(warningText.contains(secret))

        // Restore into a fresh destination store
        runWithTempUiPrefs { targetUiPrefs ->
            val targetServerRepo = IdempotentServerRepository()
            val targetTransfer = BackupTransfer(
                targetUiPrefs,
                InMemoryPlaybackSettingsRepository(),
                InMemoryLyricsPreferencesRepository(),
                targetServerRepo,
            )
            val decoded = BackupManager.decode(BackupManager.encode(exported)).getOrThrow()
            val summary = targetTransfer.restore(decoded)

            val restoredUi = targetUiPrefs.preferences.first()
            assertEquals("OLED_BLACK", restoredUi.themeModeName)
            assertEquals(768, restoredUi.otherCacheLimitMb)
            assertEquals(CacheRefreshPreset.DATA_SAVER, restoredUi.cacheRefreshPreset)

            // Without weilox.navidrome plugin installed, legacy multi-endpoint server is deferred cleanly
            assertEquals(1, summary.deferredLegacySubsonicServerCount)
            assertEquals(listOf("Home NAS v3"), summary.deferredLegacySubsonicServerNames)
            // Direct BackupManager.restoreServers still preserves full multi-endpoint fields losslessly
            BackupManager.restoreServers(decoded, targetServerRepo)
            val restoredServer = targetServerRepo.activeServer.first()
            assertEquals(ServerId("v3-home-nas"), restoredServer?.id)
            assertEquals(EndpointRouteMode.LOCK_PINNED, restoredServer?.routeMode)
            assertEquals("ep-wan", restoredServer?.preferredEndpointId)
            assertEquals(multiEndpointServer.endpoints, restoredServer?.endpoints)

            // Also verify legacy imageCacheLimitMb field migrates into otherCacheLimitMb
            val legacyImageCacheJson = """
                {
                  "schemaVersion": 2,
                  "exportedAtEpochMs": 1735000000000,
                  "themeModeName": "LIGHT",
                  "imageCacheLimitMb": 512,
                  "servers": []
                }
            """.trimIndent()
            val migratedPayload = BackupManager.decode(legacyImageCacheJson).getOrThrow()
            targetTransfer.restore(migratedPayload)
            assertEquals(512, targetUiPrefs.preferences.first().otherCacheLimitMb)
        }
    }

    @Test
    fun v4SnapshotAndRestoreRebindsListeningProfileAcrossNewDeviceUuidIdempotently() = withTempUiPrefs { sourceUiPrefs ->
        val fixedNow = 1_735_000_000_000L
        val sourceServer = ServerConfig(
            id = ServerId("old-phone-uuid"),
            name = "Mefun",
            primaryUrl = "https://music.example.com:4533/navidrome",
            username = "Alice",
            isActive = true,
        )
        val sourceListeningStore = InMemoryListeningProfileBackupStore(
            initial = mapOf(
                sourceServer.id to listOf(
                    RecommendationListenEvent("ev-1", "s-1", fixedNow - 1000L, 195_000L, false, DailyRecommendationListenEventEntity.COMPLETED),
                    RecommendationListenEvent("ev-dislike", "s-bad", fixedNow - 200L * 86_400_000L, 0L, false, DailyRecommendationListenEventEntity.DISLIKE),
                ),
            ),
        )
        val sourceTransfer = BackupTransfer(
            uiPreferences = sourceUiPrefs,
            playback = InMemoryPlaybackSettingsRepository(),
            lyrics = InMemoryLyricsPreferencesRepository(),
            servers = IdempotentServerRepository(listOf(ServerBackupEntry(sourceServer, "secret"))),
            listeningStore = sourceListeningStore,
            nowMsProvider = { fixedNow },
        )

        val exported = sourceTransfer.snapshot()
        assertEquals(6, exported.schemaVersion)
        assertEquals(1, exported.listeningProfiles.size)
        assertEquals(2, exported.listeningProfiles.single().events.size)

        // V2 downgrade strips listeningProfiles cleanly
        val v2Assessment = sourceTransfer.prepareV2Export()
        assertTrue(v2Assessment is V2ExportAssessment.Lossless)
        assertTrue((v2Assessment as V2ExportAssessment.Lossless).payload.listeningProfiles.isEmpty())

        // Restore onto a new device where the user already configured the same server under a DIFFERENT UUID
        runWithTempUiPrefs { targetUiPrefs ->
            val newDeviceServer = sourceServer.copy(
                id = ServerId("new-phone-uuid"),
                primaryUrl = "https://MUSIC.EXAMPLE.COM:4533/navidrome/",
                username = "alice",
            )
            val targetServerRepo = IdempotentServerRepository(
                initial = listOf(ServerBackupEntry(newDeviceServer, "secret")),
            )
            val existingLocalEvent = RecommendationListenEvent(
                "ev-existing-new-phone", "s-local", fixedNow - 500L, 120_000L, false, DailyRecommendationListenEventEntity.QUALIFIED,
            )
            val targetListeningStore = InMemoryListeningProfileBackupStore(
                initial = mapOf(newDeviceServer.id to listOf(existingLocalEvent)),
            )
            val targetTransfer = BackupTransfer(
                uiPreferences = targetUiPrefs,
                playback = InMemoryPlaybackSettingsRepository(),
                lyrics = InMemoryLyricsPreferencesRepository(),
                servers = targetServerRepo,
                listeningStore = targetListeningStore,
            )

            // Simulate a v4 payload carrying only preferences + listeningProfiles (without overwriting server UUID)
            val decoded = BackupManager.decode(
                BackupManager.encode(exported.copy(servers = emptyList())),
            ).getOrThrow()
            targetTransfer.restore(decoded)
            // Idempotent repeat restore
            targetTransfer.restore(decoded)

            val mergedEvents = targetListeningStore.eventsFor(newDeviceServer.id)
            assertEquals(
                setOf("ev-1", "ev-dislike", "ev-existing-new-phone"),
                mergedEvents.map { it.eventId }.toSet(),
            )
        }
    }

    @Test
    fun v5SnapshotAndRestorePluginManifestExcludesSecretsAndSyncsPluginServers() = withTempUiPrefs { sourceUiPrefs ->
        val sourceServer = ServerConfig(
            id = ServerId("srv-v5-transfer"),
            name = "Main NAS",
            primaryUrl = "https://music.example.com:4533",
            username = "alice",
            isActive = true,
        )
        val sourcePlugins = InMemoryPluginManager(
            manifest = listOf(
                PluginBackupEntry(
                    pluginId = "demo-source",
                    name = "Demo Source",
                    srcUrl = "https://plugins.example.com/demo-source.js",
                    version = "1.0.0",
                    enabled = true,
                    attachedEnhancerId = "demo-enhancer",
                    kind = PluginKind.PRIMARY,
                ),
                PluginBackupEntry(
                    pluginId = "demo-enhancer",
                    name = "Demo Enhancer",
                    srcUrl = "https://plugins.example.com/demo-enhancer.js",
                    version = "2.0.0",
                    enabled = true,
                    kind = PluginKind.LX_ENHANCER,
                ),
            ),
            secretValues = mapOf("cookie" to "SUPER_SECRET_SESSION_COOKIE_VALUE"),
        )
        val sourceTransfer = BackupTransfer(
            uiPreferences = sourceUiPrefs,
            playback = InMemoryPlaybackSettingsRepository(),
            lyrics = InMemoryLyricsPreferencesRepository(),
            servers = IdempotentServerRepository(listOf(ServerBackupEntry(sourceServer, "nas-secret"))),
            pluginManager = sourcePlugins,
        )

        val exported = sourceTransfer.snapshot()
        assertEquals(6, exported.schemaVersion)
        assertEquals(2, exported.plugins.size)
        val encoded = BackupManager.encode(exported)
        assertFalse("Plugin secrets must NEVER appear in exported JSON", encoded.contains("SUPER_SECRET_SESSION_COOKIE_VALUE"))

        runWithTempUiPrefs { targetUiPrefs ->
            val targetServerRepo = IdempotentServerRepository()
            val targetPluginManager = InMemoryPluginManager()
            val targetTransfer = BackupTransfer(
                uiPreferences = targetUiPrefs,
                playback = InMemoryPlaybackSettingsRepository(),
                lyrics = InMemoryLyricsPreferencesRepository(),
                servers = targetServerRepo,
                pluginManager = targetPluginManager,
            )

            val decoded = BackupManager.decode(encoded).getOrThrow()
            targetTransfer.restore(decoded)

            assertEquals(exported.plugins, targetPluginManager.restoredManifest)
            assertTrue(
                "Restored enabled primary plugin must be synced to ServerRepository",
                targetServerRepo.currentConfigs().any { it.id == ServerId.forPlugin("demo-source") && it.isPlugin },
            )
            assertFalse(
                "Enhancer plugin must NOT be added as a primary ServerConfig",
                targetServerRepo.currentConfigs().any { it.id == ServerId.forPlugin("demo-enhancer") },
            )
        }
    }

    @Test
    fun partialExportHonorsSixCategoriesExcludesSecretsAndGatesLocalPluginScripts() = withTempUiPrefs { sourceUiPrefs ->
        sourceUiPrefs.setThemeModeName("OLED_BLACK")
        sourceUiPrefs.setOtherCacheLimitMb(1024)
        sourceUiPrefs.setCacheRefreshPreset(CacheRefreshPreset.FAST)

        val nasSecret = "SUPER_SECRET_NAS_CREDENTIAL_XYZ"
        val pluginCookieSecret = "SUPER_SECRET_PLUGIN_COOKIE_999"
        val localScriptText = "module.exports = { platform: 'local-only-demo', version: '1.2.3' };"

        val remoteServer = ServerConfig(
            id = ServerId("srv-partial-1"),
            name = "Home NAS",
            primaryUrl = "https://nas.example.com:4533",
            username = "alice",
            kind = ServerKind.SUBSONIC,
            isActive = true,
        )
        val localServer = ServerConfig(
            id = ServerId("local:library"),
            name = "On-Device FLAC",
            primaryUrl = "content://com.android.externalstorage.documents/tree/primary%3AMusic",
            username = "本地音乐",
            kind = ServerKind.LOCAL_FOLDER,
            isActive = false,
        )
        val listeningStore = InMemoryListeningProfileBackupStore(
            initial = mapOf(
                remoteServer.id to listOf(
                    RecommendationListenEvent("ev-p1", "s-1", 1_735_000_000_000L, 180_000L, false, DailyRecommendationListenEventEntity.COMPLETED),
                ),
            ),
        )
        val sourcePlugins = InMemoryPluginManager(
            manifest = listOf(
                PluginBackupEntry(
                    pluginId = "remote-plugin",
                    name = "Remote Plugin",
                    srcUrl = "https://plugins.example.com/remote.js",
                    version = "1.0.0",
                    enabled = true,
                    kind = PluginKind.PRIMARY,
                ),
                PluginBackupEntry(
                    pluginId = "local-plugin",
                    name = "Local Plugin",
                    srcUrl = null,
                    version = "1.2.3",
                    enabled = true,
                    kind = PluginKind.PRIMARY,
                ),
            ),
            localScriptSources = mapOf("local-plugin" to localScriptText),
            secretValues = mapOf("cookie" to pluginCookieSecret),
        )
        val sourcePlayback = InMemoryPlaybackSettingsRepository(
            PlaybackSettings(
                wifiProfile = TranscodeProfile(AudioFormat.FLAC, 0),
                streamingQualityCeiling = AudioQualityTier.LOSSLESS,
                cacheSizeLimitMb = 2048,
                directBypass = true,
                outputBackendPreference = AudioOutputBackendPreference.ANDROID14_BIT_PERFECT,
                bufferProfile = AudioBufferProfile.HIRES_RESILIENT,
                dsdOutputMode = DsdOutputMode.DOP_WHEN_VERIFIED_BIT_PERFECT,
                perDeviceProfilesEnabled = true,
            ),
        )

        val transfer = BackupTransfer(
            uiPreferences = sourceUiPrefs,
            playback = sourcePlayback,
            lyrics = InMemoryLyricsPreferencesRepository(LyricsPreferences(showTranslation = false, enableLrcLib = true)),
            servers = IdempotentServerRepository(
                initial = listOf(
                    ServerBackupEntry(remoteServer, nasSecret),
                    ServerBackupEntry(localServer, null),
                ),
            ),
            listeningStore = listeningStore,
            nowMsProvider = { 1_735_000_000_000L },
            pluginManager = sourcePlugins,
        )

        // Live counts reflect all installed categories accurately
        val counts = transfer.inspectExportCounts()
        assertEquals(1, counts.remoteServerCount)
        assertEquals(1, counts.localFolderCount)
        assertEquals(2, counts.pluginCount)
        assertEquals(1, counts.localOnlyPluginCount)
        assertEquals(1, counts.listeningEventCount)

        // 1. Export ONLY appearance + plugins (includeLocalPluginScripts = false by default)
        val noScriptsExport = transfer.snapshot(
            BackupSectionSelection(
                appearanceAndPrefs = true,
                audioAndHiFi = false,
                servers = false,
                localFolders = false,
                plugins = true,
                includeLocalPluginScripts = false,
                listeningProfiles = false,
            ),
        )
        val noScriptsJson = BackupManager.encode(noScriptsExport)
        assertEquals(
            setOf(BackupSectionSelection.SECTION_APPEARANCE_AND_PREFS, BackupSectionSelection.SECTION_PLUGINS),
            noScriptsExport.includedSections,
        )
        assertFalse("Unchecked servers must NEVER export server password", noScriptsJson.contains(nasSecret))
        assertFalse("Unchecked servers must NEVER export Subsonic URL", noScriptsJson.contains("nas.example.com"))
        assertFalse("Plugin secrets must NEVER export", noScriptsJson.contains(pluginCookieSecret))
        assertFalse("Local plugin JS text must NOT export when toggle is OFF", noScriptsJson.contains("local-only-demo"))
        assertTrue(noScriptsExport.plugins.all { it.localScriptSource == null })
        assertTrue(noScriptsExport.listeningProfiles.isEmpty())
        assertEquals(2048, noScriptsExport.audioCacheLimitMb)
        assertEquals(null, noScriptsExport.streamingQualityCeilingKey)
        assertEquals(null, noScriptsExport.directBypass)

        // 2. Export plugins with includeLocalPluginScripts = true (STILL zero secrets!)
        val withScriptsExport = transfer.snapshot(
            BackupSectionSelection(
                appearanceAndPrefs = false,
                audioAndHiFi = false,
                servers = false,
                localFolders = false,
                plugins = true,
                includeLocalPluginScripts = true,
                listeningProfiles = false,
            ),
        )
        val withScriptsJson = BackupManager.encode(withScriptsExport)
        assertFalse("Plugin secrets must STILL NEVER export", withScriptsJson.contains(pluginCookieSecret))
        assertFalse("Unchecked servers must STILL NEVER export", withScriptsJson.contains(nasSecret))
        val exportedLocal = withScriptsExport.plugins.single { it.pluginId == "local-plugin" }
        val exportedRemote = withScriptsExport.plugins.single { it.pluginId == "remote-plugin" }
        assertEquals(localScriptText, exportedLocal.localScriptSource)
        assertEquals(null, exportedRemote.localScriptSource)
        assertEquals(1, BackupManager.decode(withScriptsJson).getOrThrow().computeRestoreAvailability().embeddedLocalScriptCount)

        // 3. Export ONLY listeningProfiles without exporting server credentials
        val listeningOnlyExport = transfer.snapshot(
            BackupSectionSelection(
                appearanceAndPrefs = false,
                audioAndHiFi = false,
                servers = false,
                localFolders = false,
                plugins = false,
                includeLocalPluginScripts = false,
                listeningProfiles = true,
            ),
        )
        val listeningOnlyJson = BackupManager.encode(listeningOnlyExport)
        assertFalse(listeningOnlyJson.contains(nasSecret))
        assertTrue(listeningOnlyExport.servers.isEmpty())
        assertEquals(1, listeningOnlyExport.listeningProfiles.size)
    }

    @Test
    fun partialRestoreLeavesUncheckedSettingsServersLocalFoldersPluginsAndProfilesUntouched() = withTempUiPrefs { sourceUiPrefs ->
        sourceUiPrefs.setThemeModeName("OLED_BLACK")
        sourceUiPrefs.setOtherCacheLimitMb(1024)
        sourceUiPrefs.setCacheRefreshPreset(CacheRefreshPreset.FAST)

        val backupRemote = ServerConfig(
            id = ServerId("srv-from-backup"),
            name = "Backup NAS",
            primaryUrl = "https://backup-nas.example.com",
            username = "bob",
            kind = ServerKind.SUBSONIC,
            isActive = true,
        )
        val backupLocal = ServerConfig(
            id = ServerId("local:backup-dir"),
            name = "Backup Local",
            primaryUrl = "content://com.android.externalstorage.documents/tree/primary%3ABackupMusic",
            username = "本地音乐",
            kind = ServerKind.LOCAL_FOLDER,
            isActive = false,
        )
        val localScriptText = "module.exports = { platform: 'restored-local' };"
        val backupScannerConfig = LocalScannerConfig(
            artistSeparators = listOf("/", ";"),
            tagEncoding = "GB18030",
            parseCue = false,
        )
        val sourceTransfer = BackupTransfer(
            uiPreferences = sourceUiPrefs,
            playback = InMemoryPlaybackSettingsRepository(
                PlaybackSettings(
                    wifiProfile = TranscodeProfile(AudioFormat.FLAC, 0),
                    cellularProfile = TranscodeProfile(AudioFormat.OPUS, 96),
                    streamingQualityCeiling = AudioQualityTier.LOSSLESS,
                    replayGainMode = ReplayGainMode.TRACK,
                    crossfadeDurationSec = 7,
                    cacheSizeLimitMb = 2048,
                    directBypass = true,
                    outputBackendPreference = AudioOutputBackendPreference.AAUDIO_LOW_LATENCY,
                    bufferProfile = AudioBufferProfile.HIRES_RESILIENT,
                    dsdOutputMode = DsdOutputMode.DOP_WHEN_VERIFIED_BIT_PERFECT,
                    perDeviceProfilesEnabled = true,
                ),
            ),
            lyrics = InMemoryLyricsPreferencesRepository(
                LyricsPreferences(showTranslation = false, showRomanization = true, enableLrcLib = true, enableAmllTtmlDb = true),
            ),
            servers = IdempotentServerRepository(
                initial = listOf(
                    ServerBackupEntry(backupRemote, "backup-secret"),
                    ServerBackupEntry(backupLocal, null),
                ),
            ),
            listeningStore = InMemoryListeningProfileBackupStore(
                initial = mapOf(
                    backupRemote.id to listOf(
                        RecommendationListenEvent("ev-backup", "s-99", 1_735_000_000_000L, 120_000L, false, DailyRecommendationListenEventEntity.DISLIKE),
                    ),
                ),
            ),
            pluginManager = InMemoryPluginManager(
                manifest = listOf(
                    PluginBackupEntry(
                        pluginId = "restored-local",
                        name = "Restored Local",
                        srcUrl = null,
                        version = "1.0.0",
                        enabled = true,
                        kind = PluginKind.PRIMARY,
                    ),
                ),
                localScriptSources = mapOf("restored-local" to localScriptText),
            ),
            localScannerStore = InMemoryLocalScannerBackupStore(backupScannerConfig),
        )
        val fullBackup = BackupManager.decode(
            BackupManager.encode(
                sourceTransfer.snapshot(BackupSectionSelection.All.copy(includeLocalPluginScripts = true)),
            ),
        ).getOrThrow()

        // Set up target device with distinct state across all 6 categories
        runWithTempUiPrefs { targetUiPrefs ->
            targetUiPrefs.setThemeModeName("LIGHT")
            targetUiPrefs.setOtherCacheLimitMb(256)
            targetUiPrefs.setCacheRefreshPreset(CacheRefreshPreset.DATA_SAVER)

            val existingServer = ServerConfig(
                id = ServerId("srv-keep-existing"),
                name = "Existing Active NAS",
                primaryUrl = "https://existing.example.com",
                username = "alice",
                kind = ServerKind.SUBSONIC,
                isActive = true,
            )
            val targetPlayback = InMemoryPlaybackSettingsRepository(
                PlaybackSettings(
                    wifiProfile = TranscodeProfile(AudioFormat.RAW, 0),
                    streamingQualityCeiling = AudioQualityTier.STANDARD,
                    replayGainMode = ReplayGainMode.OFF,
                    crossfadeDurationSec = 2,
                    cacheSizeLimitMb = 512,
                    directBypass = false,
                ),
            )
            val targetLyrics = InMemoryLyricsPreferencesRepository(
                LyricsPreferences(showTranslation = true, showRomanization = false, enableLrcLib = false, enableAmllTtmlDb = false),
            )
            val targetServers = IdempotentServerRepository(
                initial = listOf(ServerBackupEntry(existingServer, "existing-secret")),
            )
            val targetListening = InMemoryListeningProfileBackupStore()
            val targetPlugins = InMemoryPluginManager()
            val targetScannerInitial = LocalScannerConfig(tagEncoding = "UTF-8", parseCue = true)
            val targetScannerStore = InMemoryLocalScannerBackupStore(targetScannerInitial)
            val targetTransfer = BackupTransfer(
                uiPreferences = targetUiPrefs,
                playback = targetPlayback,
                lyrics = targetLyrics,
                servers = targetServers,
                listeningStore = targetListening,
                pluginManager = targetPlugins,
                localScannerStore = targetScannerStore,
            )

            // Step 1: Restore ONLY audioAndHiFi -> everything else MUST stay 100% untouched!
            targetTransfer.restore(
                payload = fullBackup,
                selection = BackupSectionSelection.None.copy(audioAndHiFi = true),
            )

            val afterAudioOnly = targetPlayback.settings.first()
            assertEquals(TranscodeProfile(AudioFormat.FLAC, 0), afterAudioOnly.wifiProfile)
            assertEquals(AudioQualityTier.LOSSLESS, afterAudioOnly.streamingQualityCeiling)
            assertEquals(ReplayGainMode.TRACK, afterAudioOnly.replayGainMode)
            assertEquals(7, afterAudioOnly.crossfadeDurationSec)
            assertTrue(afterAudioOnly.directBypass)
            assertEquals(AudioOutputBackendPreference.AAUDIO_LOW_LATENCY, afterAudioOnly.outputBackendPreference)
            assertEquals(AudioBufferProfile.HIRES_RESILIENT, afterAudioOnly.bufferProfile)
            assertEquals(DsdOutputMode.DOP_WHEN_VERIFIED_BIT_PERFECT, afterAudioOnly.dsdOutputMode)
            assertTrue(afterAudioOnly.perDeviceProfilesEnabled)
            // Cache limit belongs to appearanceAndPrefs so it must NOT have changed!
            assertEquals(512, afterAudioOnly.cacheSizeLimitMb)
            assertEquals("LIGHT", targetUiPrefs.preferences.first().themeModeName)
            assertEquals(256, targetUiPrefs.preferences.first().otherCacheLimitMb)
            assertEquals(CacheRefreshPreset.DATA_SAVER, targetUiPrefs.preferences.first().cacheRefreshPreset)
            assertTrue(targetLyrics.currentPreferences().showTranslation)
            assertEquals(listOf(existingServer.id), targetServers.currentConfigs().map { it.id })
            assertEquals(targetScannerInitial, targetScannerStore.current)
            assertTrue(targetPlugins.restoredManifest.isEmpty())
            assertTrue(targetListening.eventsFor(backupRemote.id).isEmpty())

            // Step 2: Restore ONLY localFolders + plugins -> existing Subsonic server stays active & backup Subsonic NOT imported!
            targetTransfer.restore(
                payload = fullBackup,
                selection = BackupSectionSelection.None.copy(localFolders = true, plugins = true),
            )

            assertEquals("LIGHT", targetUiPrefs.preferences.first().themeModeName)
            assertEquals(existingServer.id, targetServers.activeServer.first()?.id)
            assertFalse(
                "Unchecked Subsonic servers must NOT be restored",
                targetServers.currentConfigs().any { it.id == backupRemote.id },
            )
            assertTrue(
                "Checked local folder must be restored",
                targetServers.currentConfigs().any { it.id == backupLocal.id && it.isLocalFolder },
            )
            assertEquals(backupScannerConfig, targetScannerStore.current)
            assertEquals(1, targetPlugins.restoredManifest.size)
            assertEquals(localScriptText, targetPlugins.restoredManifest.single().localScriptSource)
            assertTrue(
                "Checked primary plugin must sync into ServerRepository",
                targetServers.currentConfigs().any { it.id == ServerId.forPlugin("restored-local") },
            )
            assertTrue(targetListening.eventsFor(backupRemote.id).isEmpty())
        }
    }

    @Test
    fun localZipPackageBase64RespectsDefaultOffToggleAndRoundTripsWhenOptedIn() = withTempUiPrefs { uiPrefs ->
        val zipBytes = byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0x14, 0x00, 0x00, 0x00, 0x0A, 0x0B)
        val zipBase64 = Base64.getEncoder().encodeToString(zipBytes)
        val secretToken = "TOP_SECRET_PLUGIN_COOKIE_VALUE"
        val sourcePlugins = InMemoryPluginManager(
            manifest = listOf(
                PluginBackupEntry(
                    pluginId = "local-zip-demo",
                    name = "Local Zip Demo",
                    srcUrl = null,
                    version = "3.0.0",
                    enabled = true,
                    kind = PluginKind.PRIMARY,
                ),
            ),
            localPackageBase64ById = mapOf("local-zip-demo" to zipBase64),
            secretValues = mapOf("cookie" to secretToken),
        )
        val sourceTransfer = BackupTransfer(
            uiPreferences = uiPrefs,
            playback = InMemoryPlaybackSettingsRepository(),
            lyrics = InMemoryLyricsPreferencesRepository(),
            servers = IdempotentServerRepository(),
            pluginManager = sourcePlugins,
        )

        val counts = sourceTransfer.inspectExportCounts()
        assertEquals(1, counts.pluginCount)
        assertEquals(1, counts.localOnlyPluginCount)
        assertTrue(counts.hasLocalOnlyPlugins)

        // Default selection (includeLocalPluginScripts = false) MUST strip localPackageBase64 and secrets
        val defaultExport = sourceTransfer.snapshot(BackupSectionSelection.All)
        val defaultJson = BackupManager.encode(defaultExport)
        assertFalse(defaultJson.contains(secretToken))
        assertEquals(null, defaultExport.plugins.single().localPackageBase64)
        assertEquals(null, defaultExport.plugins.single().localScriptSource)

        // Opt-in selection preserves localPackageBase64 end-to-end while STILL excluding secrets
        val optedInExport = sourceTransfer.snapshot(
            BackupSectionSelection.All.copy(includeLocalPluginScripts = true),
        )
        val optedInJson = BackupManager.encode(optedInExport)
        assertFalse(optedInJson.contains(secretToken))
        assertEquals(zipBase64, optedInExport.plugins.single().localPackageBase64)

        val decoded = BackupManager.decode(optedInJson).getOrThrow()
        assertEquals(1, decoded.computeRestoreAvailability().embeddedLocalScriptCount)

        runWithTempUiPrefs { targetUiPrefs ->
            val targetPlugins = InMemoryPluginManager()
            val targetServers = IdempotentServerRepository()
            val targetTransfer = BackupTransfer(
                uiPreferences = targetUiPrefs,
                playback = InMemoryPlaybackSettingsRepository(),
                lyrics = InMemoryLyricsPreferencesRepository(),
                servers = targetServers,
                pluginManager = targetPlugins,
            )
            targetTransfer.restore(
                payload = decoded,
                selection = BackupSectionSelection.None.copy(plugins = true),
            )
            assertEquals(1, targetPlugins.restoredManifest.size)
            assertEquals(zipBase64, targetPlugins.restoredManifest.single().localPackageBase64)
            assertTrue(targetServers.currentConfigs().any { it.id == ServerId.forPlugin("local-zip-demo") })
        }
    }

    private class InMemoryLocalScannerBackupStore(
        var current: LocalScannerConfig = LocalScannerConfig(),
    ) : LocalScannerBackupStore {
        override suspend fun readConfig(): LocalScannerConfig = current
        override suspend fun writeConfig(config: LocalScannerConfig) {
            current = config
        }
    }

    private class InMemoryPluginManager(
        private val manifest: List<PluginBackupEntry> = emptyList(),
        private val localScriptSources: Map<String, String> = emptyMap(),
        private val localPackageBase64ById: Map<String, String> = emptyMap(),
        private val secretValues: Map<String, String> = emptyMap(),
    ) : PluginManager {
        private val _installedPlugins = MutableStateFlow<ImmutableList<InstalledPlugin>>(
            manifest.map { entry ->
                InstalledPlugin(
                    pluginId = entry.pluginId,
                    serverId = ServerId.forPlugin(entry.pluginId),
                    name = entry.name.ifBlank { entry.pluginId },
                    srcUrl = entry.srcUrl,
                    version = entry.version,
                    kind = entry.kind,
                    enabled = entry.enabled,
                    attachedEnhancerId = entry.attachedEnhancerId,
                )
            }.toImmutableList(),
        )
        override val installedPlugins: StateFlow<ImmutableList<InstalledPlugin>> = _installedPlugins
        var restoredManifest: List<PluginBackupEntry> = emptyList()
            private set

        override suspend fun exportBackupManifest(includeLocalScripts: Boolean): List<PluginBackupEntry> =
            manifest.map { entry ->
                if (includeLocalScripts && entry.srcUrl.isNullOrBlank()) {
                    entry.copy(
                        localScriptSource = localScriptSources[entry.pluginId],
                        localPackageBase64 = localPackageBase64ById[entry.pluginId],
                    )
                } else {
                    entry.copy(localScriptSource = null, localPackageBase64 = null)
                }
            }

        override suspend fun restoreBackupManifest(entries: List<PluginBackupEntry>): Result<Int> {
            restoredManifest = entries
            val installable = entries.filter { entry ->
                !entry.srcUrl.isNullOrBlank() ||
                    !entry.localScriptSource.isNullOrBlank() ||
                    !entry.localPackageBase64.isNullOrBlank()
            }
            _installedPlugins.value = installable.map { entry ->
                InstalledPlugin(
                    pluginId = entry.pluginId,
                    serverId = ServerId.forPlugin(entry.pluginId),
                    name = entry.name.ifBlank { entry.pluginId },
                    srcUrl = entry.srcUrl,
                    version = entry.version,
                    kind = entry.kind,
                    enabled = entry.enabled,
                    attachedEnhancerId = entry.attachedEnhancerId,
                )
            }.toImmutableList()
            return Result.success(installable.size)
        }

        override suspend fun getUserVariables(pluginId: String): Map<String, String> = secretValues
        override fun onActiveSourceSwitched(nextServerId: ServerId?) = Unit
        override suspend fun previewPluginFromSource(sourceCode: String, srcUrl: String?): Result<PluginPreviewInfo> = error("unused")
        override suspend fun previewPluginFromUrl(url: String): Result<PluginPreviewInfo> = error("unused")
        override suspend fun confirmInstallPlugin(preview: PluginPreviewInfo): Result<PluginImportResult> = error("unused")
        override suspend fun updatePluginFromUrl(pluginId: String): Result<PluginImportResult> = error("unused")
        override suspend fun setPluginEnabled(pluginId: String, enabled: Boolean): Result<Unit> = error("unused")
        override suspend fun uninstallPlugin(pluginId: String): Result<Unit> = error("unused")
        override suspend fun attachEnhancer(primaryPluginId: String, enhancerPluginId: String?): Result<Unit> = error("unused")
        override suspend fun saveUserVariables(pluginId: String, values: Map<String, String>): Result<PluginAuthState> = error("unused")
        override suspend fun startQrLogin(pluginId: String): Result<PluginQrSession> = error("unused")
        override suspend fun pollQrLogin(pluginId: String, key: String): Result<PluginQrPollResult> = error("unused")
        override suspend fun submitWebAuthCookies(
            pluginId: String,
            cookiesByDomain: Map<String, Map<String, String>>,
            rawCookieHeader: String?,
        ): Result<PluginAuthState> = error("unused")
        override suspend fun refreshAuthStatus(pluginId: String): Result<PluginAuthState> = error("unused")
        override suspend fun logoutPlugin(pluginId: String): Result<PluginAuthState> = error("unused")
    }

    private class InMemoryListeningProfileBackupStore(
        initial: Map<ServerId, List<RecommendationListenEvent>> = emptyMap(),
    ) : ListeningProfileBackupStore {
        private val byServer = LinkedHashMap<ServerId, LinkedHashMap<String, RecommendationListenEvent>>().apply {
            for ((serverId, list) in initial) {
                val map = LinkedHashMap<String, RecommendationListenEvent>()
                list.forEach { map[it.eventId] = it }
                put(serverId, map)
            }
        }

        fun eventsFor(serverId: ServerId): List<RecommendationListenEvent> =
            byServer[serverId]?.values?.toList().orEmpty()

        override suspend fun exportListeningEvents(serverId: ServerId, nowMs: Long): List<RecommendationListenEvent> =
            eventsFor(serverId)

        override suspend fun importListeningEvents(
            serverId: ServerId,
            events: List<RecommendationListenEvent>,
        ): Int {
            val map = byServer.getOrPut(serverId) { LinkedHashMap() }
            events.forEach { map[it.eventId] = it }
            return events.size
        }
    }

    @Test
    fun backupV5RoundTripsTrackSwipeActionsAndOlderBackupsWithoutSwipeKeysRestoreSafely() = withTempUiPrefs { sourceUiPrefs ->
        sourceUiPrefs.setSwipeRightAction(TrackSwipeAction.TOGGLE_FAVORITE)
        sourceUiPrefs.setSwipeLeftAction(TrackSwipeAction.ADD_TO_PLAYLIST)

        val sourceTransfer = BackupTransfer(
            uiPreferences = sourceUiPrefs,
            playback = InMemoryPlaybackSettingsRepository(),
            lyrics = InMemoryLyricsPreferencesRepository(),
            servers = IdempotentServerRepository(),
        )
        val exported = sourceTransfer.snapshot(BackupSectionSelection.All)
        assertEquals("toggle_favorite", exported.swipeRightAction)
        assertEquals("add_to_playlist", exported.swipeLeftAction)

        val wireJson = BackupManager.encode(exported)
        val decoded = BackupManager.decode(wireJson).getOrThrow()
        assertEquals("toggle_favorite", decoded.swipeRightAction)
        assertEquals("add_to_playlist", decoded.swipeLeftAction)

        runWithTempUiPrefs { targetUiPrefs ->
            val targetTransfer = BackupTransfer(
                uiPreferences = targetUiPrefs,
                playback = InMemoryPlaybackSettingsRepository(),
                lyrics = InMemoryLyricsPreferencesRepository(),
                servers = IdempotentServerRepository(),
            )
            targetTransfer.restore(decoded)
            val restored = targetUiPrefs.preferences.first()
            assertEquals(TrackSwipeAction.TOGGLE_FAVORITE, restored.swipeRightAction)
            assertEquals(TrackSwipeAction.ADD_TO_PLAYLIST, restored.swipeLeftAction)
        }

        // Legacy backup JSON omitting swipeRightAction/swipeLeftAction restores cleanly with defaults intact
        val legacyJsonWithoutSwipe = """
            {
              "schemaVersion": 5,
              "exportedAtEpochMs": 1735000000000,
              "themeModeName": "DARK",
              "servers": []
            }
        """.trimIndent()
        val legacyDecoded = BackupManager.decode(legacyJsonWithoutSwipe).getOrThrow()
        assertEquals(null, legacyDecoded.swipeRightAction)
        assertEquals(null, legacyDecoded.swipeLeftAction)

        runWithTempUiPrefs { legacyTargetUiPrefs ->
            val legacyTransfer = BackupTransfer(
                uiPreferences = legacyTargetUiPrefs,
                playback = InMemoryPlaybackSettingsRepository(),
                lyrics = InMemoryLyricsPreferencesRepository(),
                servers = IdempotentServerRepository(),
            )
            legacyTransfer.restore(legacyDecoded)
            val prefs = legacyTargetUiPrefs.preferences.first()
            assertEquals("DARK", prefs.themeModeName)
            assertEquals(TrackSwipeAction.PLAY_NEXT, prefs.swipeRightAction)
            assertEquals(TrackSwipeAction.PLAY_LATER, prefs.swipeLeftAction)
        }

        // Unknown swipe action values in tampered backups are rejected before mutation
        assertTrue(
            BackupManager.decode(
                """
                {
                  "schemaVersion": 5,
                  "exportedAtEpochMs": 1735000000000,
                  "themeModeName": "DARK",
                  "swipeRightAction": "unsupported_gesture",
                  "servers": []
                }
                """.trimIndent(),
            ).isFailure,
        )

        // V2 downgrade strips v5-only swipe keys cleanly
        val v2Assessment = BackupManager.assessV2Export(exported)
        assertTrue(v2Assessment is V2ExportAssessment.Lossless)
        val v2Payload = (v2Assessment as V2ExportAssessment.Lossless).payload
        assertEquals(null, v2Payload.swipeRightAction)
        assertEquals(null, v2Payload.swipeLeftAction)
    }

    private fun withTempUiPrefs(block: suspend (AppUiPreferencesRepository) -> Unit) = runBlocking {
        runWithTempUiPrefs(block)
    }

    private suspend fun <T> runWithTempUiPrefs(block: suspend (AppUiPreferencesRepository) -> T): T {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val tempFile = File.createTempFile("backup_transfer_test", ".preferences_pb")
        tempFile.delete()
        return try {
            val dataStore = PreferenceDataStoreFactory.create(
                scope = scope,
                produceFile = { tempFile },
            )
            val uiPrefs = AppUiPreferencesRepository(dataStore = dataStore, context = null)
            block(uiPrefs)
        } finally {
            scope.cancel()
            tempFile.delete()
        }
    }

    private class InMemoryPlaybackSettingsRepository(
        initial: PlaybackSettings = PlaybackSettings(),
    ) : PlaybackSettingsRepository {
        private val state = MutableStateFlow(initial)
        override val settings: Flow<PlaybackSettings> = state
        override suspend fun updateWifiProfile(profile: TranscodeProfile) = state.update { it.copy(wifiProfile = profile) }
        override suspend fun updateCellularProfile(profile: TranscodeProfile) = state.update { it.copy(cellularProfile = profile) }
        override suspend fun updateReplayGainMode(mode: ReplayGainMode) = state.update { it.copy(replayGainMode = mode) }
        override suspend fun updateReplayGainPreAmpDb(preAmpDb: Double) = state.update { it.copy(replayGainPreAmpDb = preAmpDb) }
        override suspend fun updateCrossfadeDurationSec(seconds: Int) = state.update { it.copy(crossfadeDurationSec = seconds) }
        override suspend fun updateCacheSizeLimitMb(limitMb: Int) = state.update { it.copy(cacheSizeLimitMb = limitMb) }
        override suspend fun updateOfflineMode(enabled: Boolean) = state.update { it.copy(offlineMode = enabled) }
        override suspend fun updateWifiOnlyDownloads(wifiOnly: Boolean) = state.update { it.copy(wifiOnlyDownloads = wifiOnly) }
        override suspend fun updateOfflineDownloadQuality(quality: OfflineDownloadQuality) =
            state.update { it.copy(offlineDownloadQuality = quality) }
        override suspend fun updatePlaybackSpeed(speed: Float) = state.update { it.copy(playbackSpeed = speed) }
        override suspend fun updateLockPitch(lockPitch: Boolean) = state.update { it.copy(lockPitch = lockPitch) }
        override suspend fun updateStatusBarLyricsEnabled(enabled: Boolean) =
            state.update { it.copy(statusBarLyricsEnabled = enabled) }
        override suspend fun updateSettings(transform: (PlaybackSettings) -> PlaybackSettings) = state.update(transform)
    }

    private class InMemoryLyricsPreferencesRepository(
        initial: LyricsPreferences = LyricsPreferences(),
    ) : LyricsPreferencesRepository {
        private val state = MutableStateFlow(initial)
        override val preferences: Flow<LyricsPreferences> = state
        override suspend fun currentPreferences(): LyricsPreferences = state.value
        override suspend fun setEnableLrcLib(enabled: Boolean) = state.update { it.copy(enableLrcLib = enabled) }
        override suspend fun setEnableAmllTtmlDb(enabled: Boolean) = state.update { it.copy(enableAmllTtmlDb = enabled) }
        override suspend fun setShowTranslation(show: Boolean) = state.update { it.copy(showTranslation = show) }
        override suspend fun setShowRomanization(show: Boolean) = state.update { it.copy(showRomanization = show) }
        override suspend fun setInactiveLineBlurEnabled(enabled: Boolean) =
            state.update { it.copy(inactiveLineBlurEnabled = enabled) }
        override suspend fun setKeepScreenOn(enabled: Boolean) =
            state.update { it.copy(keepScreenOn = enabled) }
    }

    /** Mirrors [com.amplayer.navidrome.core.network.storage.DataStoreServerRepository.restoreBackupServers] merge-by-ID semantics. */
    private class IdempotentServerRepository(
        initial: List<ServerBackupEntry> = emptyList(),
        private var failNextRestoreWith: Throwable? = null,
    ) : ServerRepository {
        private val entriesById = LinkedHashMap<ServerId, ServerBackupEntry>().apply {
            initial.forEach { put(it.config.id, it) }
        }
        private val serversFlow = MutableStateFlow(initial.map { it.config }.toImmutableList())
        private val activeFlow = MutableStateFlow(initial.firstOrNull { it.config.isActive }?.config)

        var restoreCalls: Int = 0
            private set

        fun currentConfigs(): List<ServerConfig> = serversFlow.value

        override val servers: Flow<ImmutableList<ServerConfig>> = serversFlow
        override val activeServer: Flow<ServerConfig?> = activeFlow

        override suspend fun exportBackupServers(): List<ServerBackupEntry> = entriesById.values.toList()

        override suspend fun restoreBackupServers(entries: List<ServerBackupEntry>) {
            restoreCalls++
            failNextRestoreWith?.let { failure ->
                failNextRestoreWith = null
                throw failure
            }
            if (entries.isEmpty()) return
            val normalized = normalizeAndValidateServerBackup(entries)
            val importedIds = normalized.map { it.config.id }.toSet()
            val activeId = normalized.single { it.config.isActive }.config.id
            val existingRemaining = entriesById.values.filterNot { it.config.id in importedIds }
            entriesById.clear()
            (normalized + existingRemaining).forEach { entry ->
                val updated = entry.copy(config = entry.config.copy(isActive = entry.config.id == activeId))
                entriesById[updated.config.id] = updated
            }
            val configs = entriesById.values.map { it.config }.toImmutableList()
            serversFlow.value = configs
            activeFlow.value = configs.firstOrNull { it.isActive }
        }

        override suspend fun testAndSaveServer(draft: ServerDraft): Result<ServerConfig> = error("unused")
        override suspend fun saveLocalFolderServer(name: String, folderUri: String, existingId: ServerId?): Result<ServerConfig> = error("unused")
        override suspend fun savePluginServer(
            serverId: ServerId,
            name: String,
            activateImmediately: Boolean,
        ): Result<ServerConfig> {
            val existing = entriesById[serverId]?.config
            val shouldActivate = when {
                activateImmediately -> true
                existing != null -> existing.isActive
                else -> entriesById.isEmpty()
            }
            val config = ServerConfig(
                id = serverId,
                name = name,
                primaryUrl = "",
                username = "",
                kind = ServerKind.PLUGIN,
                isActive = shouldActivate,
                backgroundCatalogSyncEnabled = false,
            )
            entriesById[serverId] = ServerBackupEntry(config, null)
            val configs = entriesById.values.map { it.config }.toImmutableList()
            serversFlow.value = configs
            activeFlow.value = configs.firstOrNull { it.isActive }
            return Result.success(config)
        }
        override suspend fun setActiveServer(serverId: ServerId) {
            entriesById.entries.forEach { (id, entry) ->
                entriesById[id] = entry.copy(config = entry.config.copy(isActive = id == serverId))
            }
            val configs = entriesById.values.map { it.config }.toImmutableList()
            serversFlow.value = configs
            activeFlow.value = configs.firstOrNull { it.isActive }
        }
        override suspend fun deleteServer(serverId: ServerId) = error("unused")
        override suspend fun updateMusicFolder(serverId: ServerId, folderId: String?) = error("unused")
        override suspend fun getDecryptedSecret(serverId: ServerId): String? = entriesById[serverId]?.credential
    }
}
