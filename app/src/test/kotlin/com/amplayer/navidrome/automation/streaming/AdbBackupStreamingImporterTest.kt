package com.amplayer.navidrome.automation.streaming

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.amplayer.navidrome.backup.AmPlayerBackupPayload
import com.amplayer.navidrome.backup.BackupManager
import com.amplayer.navidrome.backup.BackupSectionSelection
import com.amplayer.navidrome.backup.BackupTransfer
import com.amplayer.navidrome.core.automation.protocol.AutomationJson
import com.amplayer.navidrome.core.automation.session.AdbAutomationScope
import com.amplayer.navidrome.core.automation.session.AdbAutomationSessionManager
import com.amplayer.navidrome.core.automation.session.AutomationLifecycleGuard
import com.amplayer.navidrome.core.automation.session.MonotonicClock
import com.amplayer.navidrome.core.model.AudioFormat
import com.amplayer.navidrome.core.model.ReplayGainMode
import com.amplayer.navidrome.core.model.TranscodeProfile
import com.amplayer.navidrome.core.playback.PlaybackSettings
import com.amplayer.navidrome.data.AppUiPreferencesRepository
import java.io.ByteArrayInputStream
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class AdbBackupStreamingImporterTest {

    @Test
    fun rejectsDefaultAndUnconfirmedSessionsAndProtectsDailyDriverData() = withImportFixture { fixture ->
        // 1. Inactive session rejected
        assertSecurityFailure("session_inactive") {
            fixture.importer.prepareImport(
                mapOf(
                    "sections" to "appearance_and_prefs",
                    "confirm" to AdbBackupImportAuthorizationGate.REQUIRED_CONFIRM_INTENT,
                    "confirm_token" to "bogus",
                ),
            )
        }

        // 2. Default manual session (ui_read_nav) rejected
        fixture.sessionManager.startSession(setOf(AdbAutomationScope.UI_READ_NAV))
        assertSecurityFailure("scope_denied") {
            fixture.importer.prepareImport(
                mapOf(
                    "sections" to "appearance_and_prefs",
                    "confirm" to AdbBackupImportAuthorizationGate.REQUIRED_CONFIRM_INTENT,
                    "confirm_token" to "bogus",
                ),
            )
        }

        // 3. Default pre-auth session (ui_read_nav + diagnostics + screenshots) rejected
        fixture.sessionManager.startSession(
            setOf(
                AdbAutomationScope.UI_READ_NAV,
                AdbAutomationScope.DIAGNOSTICS,
                AdbAutomationScope.SCREENSHOTS,
            ),
        )
        assertSecurityFailure("scope_denied") {
            fixture.importer.prepareImport(
                mapOf(
                    "sections" to "appearance_and_prefs",
                    "confirm" to AdbBackupImportAuthorizationGate.REQUIRED_CONFIRM_INTENT,
                    "confirm_token" to "bogus",
                ),
            )
        }

        // 4. High-risk scopes WITHOUT explicit opt-in confirmation grant rejected
        fixture.sessionManager.startSession(
            setOf(AdbAutomationScope.UI_ACT, AdbAutomationScope.PLUGIN_INSTALL),
        )
        assertSecurityFailure(AdbBackupImportAuthorizationGate.ERROR_IMPORT_CONFIRMATION_REQUIRED) {
            fixture.importer.prepareImport(
                mapOf(
                    "sections" to "appearance_and_prefs",
                    "confirm" to AdbBackupImportAuthorizationGate.REQUIRED_CONFIRM_INTENT,
                    "confirm_token" to "not-issued",
                ),
            )
        }

        // 5. Opt-in grant issued, but device locked/background rejected
        val grant = fixture.authGate.authorizeStreamingImport(
            allowedSections = setOf(BackupSectionSelection.SECTION_APPEARANCE_AND_PREFS),
        )
        fixture.lifecycleGuard.onKeyguardLockedChanged(true)
        assertSecurityFailure(AdbBackupImportAuthorizationGate.ERROR_DEVICE_NOT_READY) {
            fixture.importer.prepareImport(
                mapOf(
                    "sections" to "appearance_and_prefs",
                    "confirm" to AdbBackupImportAuthorizationGate.REQUIRED_CONFIRM_INTENT,
                    "confirm_token" to grant.confirmToken,
                ),
            )
        }
        fixture.lifecycleGuard.onKeyguardLockedChanged(false)

        // 6. Missing explicit destructive intent rejected
        assertSecurityFailure(AdbBackupImportAuthorizationGate.ERROR_IMPORT_CONFIRMATION_REQUIRED) {
            fixture.importer.prepareImport(
                mapOf(
                    "sections" to "appearance_and_prefs",
                    "confirm_token" to grant.confirmToken,
                ),
            )
        }

        // 7. Wrong token rejected
        assertSecurityFailure(AdbBackupImportAuthorizationGate.ERROR_INVALID_CONFIRMATION_TOKEN) {
            fixture.importer.prepareImport(
                mapOf(
                    "sections" to "appearance_and_prefs",
                    "confirm" to AdbBackupImportAuthorizationGate.REQUIRED_CONFIRM_INTENT,
                    "confirm_token" to "wrong-token-value",
                ),
            )
        }

        // 8. Requesting unauthorized section outside grant rejected
        assertSecurityFailure(AdbBackupImportAuthorizationGate.ERROR_SECTION_NOT_AUTHORIZED) {
            fixture.importer.prepareImport(
                mapOf(
                    "sections" to "appearance_and_prefs,plugins",
                    "confirm" to AdbBackupImportAuthorizationGate.REQUIRED_CONFIRM_INTENT,
                    "confirm_token" to grant.confirmToken,
                ),
            )
        }

        // 9. Grant expires with monotonic clock
        fixture.advanceClock(AdbBackupImportAuthorizationGate.DEFAULT_GRANT_TTL_MS + 1L)
        assertSecurityFailure(AdbBackupImportAuthorizationGate.ERROR_CONFIRMATION_EXPIRED) {
            fixture.importer.prepareImport(
                mapOf(
                    "sections" to "appearance_and_prefs",
                    "confirm" to AdbBackupImportAuthorizationGate.REQUIRED_CONFIRM_INTENT,
                    "confirm_token" to grant.confirmToken,
                ),
            )
        }
        assertFalse(fixture.authGate.hasActiveAuthorization())

        // Verify zero target settings were mutated across all rejected attempts.
        assertEquals("LIGHT", fixture.uiPrefs.preferences.first().themeModeName)
        assertEquals(ReplayGainMode.OFF, fixture.playbackRepo.settings.first().replayGainMode)
    }

    @Test
    fun controlledImportSucceedsOnceUnderHighRiskGrantAndRejectsReplayOrSessionRevocation() = withImportFixture { fixture ->
        fixture.sessionManager.startSession(
            setOf(
                AdbAutomationScope.UI_ACT,
                AdbAutomationScope.PLUGIN_INSTALL,
                AdbAutomationScope.DIAGNOSTICS,
            ),
        )

        // Session revocation invalidates any pending grant immediately.
        val revokedGrant = fixture.authGate.authorizeStreamingImport(
            allowedSections = setOf(BackupSectionSelection.SECTION_APPEARANCE_AND_PREFS),
        )
        assertTrue(fixture.authGate.hasActiveAuthorization())
        fixture.sessionManager.revokeSession("test_revoke")
        assertFalse(fixture.authGate.hasActiveAuthorization())

        // Re-start high-risk session and issue a fresh grant limited to appearance_and_prefs only.
        fixture.sessionManager.startSession(
            setOf(
                AdbAutomationScope.UI_ACT,
                AdbAutomationScope.PLUGIN_INSTALL,
                AdbAutomationScope.DIAGNOSTICS,
            ),
        )
        val grant = fixture.authGate.authorizeStreamingImport(
            allowedSections = setOf(BackupSectionSelection.SECTION_APPEARANCE_AND_PREFS),
        )

        // Old token from previous session must fail
        assertSecurityFailure(AdbBackupImportAuthorizationGate.ERROR_INVALID_CONFIRMATION_TOKEN) {
            fixture.importer.prepareImport(
                mapOf(
                    "sections" to "appearance_and_prefs",
                    "confirm" to AdbBackupImportAuthorizationGate.REQUIRED_CONFIRM_INTENT,
                    "confirm_token" to revokedGrant.confirmToken,
                ),
            )
        }

        // Prepare valid controlled import for appearance_and_prefs only (audio_and_hifi must remain untouched!)
        val ticket = fixture.importer.prepareImport(
            mapOf(
                "sections" to "appearance_and_prefs,listening",
                "confirm" to AdbBackupImportAuthorizationGate.REQUIRED_CONFIRM_INTENT,
                "confirm_token" to grant.confirmToken,
                "requestId" to "import-req-001",
            ),
        )

        // Single-use token is already consumed; replay attempt must fail immediately!
        assertFalse(fixture.authGate.hasActiveAuthorization())
        assertSecurityFailure(AdbBackupImportAuthorizationGate.ERROR_IMPORT_CONFIRMATION_REQUIRED) {
            fixture.importer.prepareImport(
                mapOf(
                    "sections" to "appearance_and_prefs",
                    "confirm" to AdbBackupImportAuthorizationGate.REQUIRED_CONFIRM_INTENT,
                    "confirm_token" to grant.confirmToken,
                    "requestId" to "import-req-replay",
                ),
            )
        }

        // Stream a valid Backup v6 JSON carrying both appearance and audio changes
        val backupJson = BackupManager.encode(
            AmPlayerBackupPayload(
                schemaVersion = AmPlayerBackupPayload.CURRENT_SCHEMA_VERSION,
                exportedAtEpochMs = 1_750_000_000_000L,
                includedSections = setOf(
                    BackupSectionSelection.SECTION_APPEARANCE_AND_PREFS,
                    BackupSectionSelection.SECTION_AUDIO_AND_HIFI,
                ),
                themeModeName = "OLED_BLACK",
                replayGainModeName = ReplayGainMode.ALBUM.name,
                crossfadeDurationSec = 7,
            ),
        )
        val result = fixture.importer.ingestAndRestore(
            ticket = ticket,
            inputStream = ByteArrayInputStream(backupJson.toByteArray(Charsets.UTF_8)),
        )

        assertTrue(result.ok)
        assertEquals("import-req-001", result.requestId)
        assertEquals(AdbBackupStreamingImporter.STATUS_RESTORED, result.status)
        assertEquals(listOf(BackupSectionSelection.SECTION_APPEARANCE_AND_PREFS), result.restoredSections)

        // Appearance was updated; audio was NOT touched because only appearance_and_prefs was selected!
        assertEquals("OLED_BLACK", fixture.uiPrefs.preferences.first().themeModeName)
        assertEquals(ReplayGainMode.OFF, fixture.playbackRepo.settings.first().replayGainMode)
        assertEquals(0, fixture.playbackRepo.settings.first().crossfadeDurationSec)

        // Sanitized receipt is readable via awaitResultJson
        val receiptJson = fixture.importer.awaitResultJson("import-req-001")
        val decodedReceipt = AutomationJson.decodeFromString<AdbBackupImportResult>(receiptJson)
        assertTrue(decodedReceipt.ok)
        assertEquals("import-req-001", decodedReceipt.requestId)
        assertEquals(AmPlayerBackupPayload.CURRENT_SCHEMA_VERSION, decodedReceipt.restoredSchemaVersion)
    }

    @Test
    fun malformedBackupPayloadFailsWithoutMutatingDeviceSettings() = withImportFixture { fixture ->
        fixture.sessionManager.startSession(setOf(AdbAutomationScope.UI_ACT, AdbAutomationScope.PLUGIN_INSTALL))
        val grant = fixture.authGate.authorizeStreamingImport(
            allowedSections = setOf(BackupSectionSelection.SECTION_APPEARANCE_AND_PREFS),
        )
        val ticket = fixture.importer.prepareImport(
            mapOf(
                "sections" to "appearance_and_prefs",
                "confirm" to AdbBackupImportAuthorizationGate.REQUIRED_CONFIRM_INTENT,
                "confirm_token" to grant.confirmToken,
                "requestId" to "import-bad-json",
            ),
        )
        val result = fixture.importer.ingestAndRestore(
            ticket = ticket,
            inputStream = ByteArrayInputStream("""{"schemaVersion":99,"themeModeName":"BAD"}""".toByteArray()),
        )
        assertFalse(result.ok)
        assertEquals(AdbBackupStreamingImporter.STATUS_FAILED, result.status)
        assertEquals("LIGHT", fixture.uiPrefs.preferences.first().themeModeName)
    }

    @Test
    fun credentialStrippedExportRoundTripsIntoControlledStreamingImport() = withImportFixture { fixture ->
        fixture.sessionManager.startSession(
            setOf(
                AdbAutomationScope.DIAGNOSTICS,
                AdbAutomationScope.UI_ACT,
                AdbAutomationScope.PLUGIN_INSTALL,
            ),
        )
        val sourceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val sourceTemp = File.createTempFile("adb-roundtrip-src-", ".preferences_pb")
        sourceTemp.delete()
        try {
            val sourceStore = PreferenceDataStoreFactory.create(scope = sourceScope) { sourceTemp }
            val sourceUiPrefs = AppUiPreferencesRepository(dataStore = sourceStore, context = null)
            sourceUiPrefs.setThemeModeName("DARK")
            val sourcePlayback = AdbBackupStreamingExporterTest.FakePlaybackRepo(
                PlaybackSettings(
                    wifiProfile = TranscodeProfile(AudioFormat.FLAC, 0),
                    replayGainMode = ReplayGainMode.TRACK,
                    crossfadeDurationSec = 6,
                ),
            )
            val sourceTransfer = BackupTransfer(
                uiPreferences = sourceUiPrefs,
                playback = sourcePlayback,
                lyrics = AdbBackupStreamingExporterTest.FakeLyricsRepo(),
                servers = AdbBackupStreamingExporterTest.FakeServerRepo(),
            )
            val exporter = AdbBackupStreamingExporter(
                backupTransfer = sourceTransfer,
                sessionManager = fixture.sessionManager,
            )
            val exportedJson = exporter.exportBackupJson(
                mapOf("sections" to "appearance_and_prefs,audio_and_hifi"),
            )

            val grant = fixture.authGate.authorizeStreamingImport(
                allowedSections = setOf(
                    BackupSectionSelection.SECTION_APPEARANCE_AND_PREFS,
                    BackupSectionSelection.SECTION_AUDIO_AND_HIFI,
                ),
            )
            val ticket = fixture.importer.prepareImport(
                mapOf(
                    "sections" to "appearance_and_prefs,audio_and_hifi",
                    "confirm" to AdbBackupImportAuthorizationGate.REQUIRED_CONFIRM_INTENT,
                    "confirm_token" to grant.confirmToken,
                    "requestId" to "roundtrip-001",
                ),
            )
            val importResult = fixture.importer.ingestAndRestore(
                ticket = ticket,
                inputStream = ByteArrayInputStream(exportedJson.toByteArray(Charsets.UTF_8)),
            )
            assertTrue(importResult.ok)
            assertEquals("DARK", fixture.uiPrefs.preferences.first().themeModeName)
            assertEquals(ReplayGainMode.TRACK, fixture.playbackRepo.settings.first().replayGainMode)
            assertEquals(6, fixture.playbackRepo.settings.first().crossfadeDurationSec)
        } finally {
            sourceScope.cancel()
            sourceTemp.delete()
        }
    }

    private fun assertSecurityFailure(expectedToken: String, block: () -> Unit) {
        try {
            block()
            fail("Expected SecurityException containing '$expectedToken'")
        } catch (e: SecurityException) {
            assertTrue(
                "Expected '$expectedToken' in '${e.message}'",
                e.message.orEmpty().contains(expectedToken),
            )
        }
    }

    private data class ImportTestFixture(
        val sessionManager: AdbAutomationSessionManager,
        val lifecycleGuard: AutomationLifecycleGuard,
        val authGate: AdbBackupImportAuthorizationGate,
        val importer: AdbBackupStreamingImporter,
        val uiPrefs: AppUiPreferencesRepository,
        val playbackRepo: AdbBackupStreamingExporterTest.FakePlaybackRepo,
        val advanceClock: (Long) -> Unit,
    )

    private fun withImportFixture(block: suspend (ImportTestFixture) -> Unit) = runBlocking {
        val tempFile = File.createTempFile("adb-backup-import-test-", ".preferences_pb")
        tempFile.delete()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val dataStore = PreferenceDataStoreFactory.create(scope = scope) { tempFile }
            val uiPrefs = AppUiPreferencesRepository(dataStore = dataStore, context = null)
            uiPrefs.setThemeModeName("LIGHT")
            val playbackRepo = AdbBackupStreamingExporterTest.FakePlaybackRepo(
                PlaybackSettings(
                    wifiProfile = TranscodeProfile(AudioFormat.RAW, 0),
                    replayGainMode = ReplayGainMode.OFF,
                    crossfadeDurationSec = 0,
                ),
            )
            val transfer = BackupTransfer(
                uiPreferences = uiPrefs,
                playback = playbackRepo,
                lyrics = AdbBackupStreamingExporterTest.FakeLyricsRepo(),
                servers = AdbBackupStreamingExporterTest.FakeServerRepo(),
            )
            var nowMs = 100_000L
            val clock = MonotonicClock { nowMs }
            val sessionManager = AdbAutomationSessionManager(clock)
            val lifecycleGuard = AutomationLifecycleGuard.createForTesting(clock).apply {
                onForegroundChanged(true)
                onWindowFocusChanged(true)
                onKeyguardLockedChanged(false)
                onInteractiveChanged(true)
            }
            val authGate = AdbBackupImportAuthorizationGate(
                sessionManager = sessionManager,
                lifecycleGuard = lifecycleGuard,
                clock = clock,
            )
            val importer = AdbBackupStreamingImporter(
                backupTransfer = transfer,
                sessionManager = sessionManager,
                authorizationGate = authGate,
            )
            block(
                ImportTestFixture(
                    sessionManager = sessionManager,
                    lifecycleGuard = lifecycleGuard,
                    authGate = authGate,
                    importer = importer,
                    uiPrefs = uiPrefs,
                    playbackRepo = playbackRepo,
                    advanceClock = { delta -> nowMs += delta },
                ),
            )
        } finally {
            scope.cancel()
            tempFile.delete()
        }
    }
}
