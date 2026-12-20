package com.amplayer.navidrome.ui.navigation

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import com.amplayer.navidrome.backup.AmPlayerBackupPayload
import com.amplayer.navidrome.backup.BackupManager
import com.amplayer.navidrome.backup.V2ExportAssessment
import com.amplayer.navidrome.data.AppUiPreferencesRepository
import com.amplayer.navidrome.data.AppUiPrefsSnapshot
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PredictiveBackPolicyAndPrefsTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun `AppUiPrefsSnapshot defaults predictiveBackEnabled to false`() {
        assertFalse(AppUiPrefsSnapshot.DEFAULT_PREDICTIVE_BACK_ENABLED)
        assertFalse(AppUiPrefsSnapshot().predictiveBackEnabled)
    }

    @Test
    fun `AppUiPreferencesRepository persists predictiveBackEnabled across restarts`() = runBlocking {
        val file = File(folder.root, "predictive_back.preferences_pb")

        withDataStore(file) { store ->
            val repo = AppUiPreferencesRepository(dataStore = store, context = null)
            assertFalse(repo.preferences.first().predictiveBackEnabled)

            repo.setPredictiveBackEnabled(true)
            assertTrue(repo.preferences.first().predictiveBackEnabled)
        }

        // Reopen DataStore to verify ON state survived restart
        withDataStore(file) { store ->
            val repo = AppUiPreferencesRepository(dataStore = store, context = null)
            assertTrue(repo.preferences.first().predictiveBackEnabled)

            repo.setPredictiveBackEnabled(false)
            assertFalse(repo.preferences.first().predictiveBackEnabled)
        }

        // Reopen DataStore again to verify OFF state survived restart
        withDataStore(file) { store ->
            val repo = AppUiPreferencesRepository(dataStore = store, context = null)
            assertFalse(repo.preferences.first().predictiveBackEnabled)
        }
    }

    @Test
    fun `Backup v5 round-trips predictiveBackEnabled, preserves null on legacy v4, and strips on v2 downgrade`() {
        val enabledPayload = AmPlayerBackupPayload(
            schemaVersion = AmPlayerBackupPayload.CURRENT_SCHEMA_VERSION,
            exportedAtEpochMs = 1_700_000_000_000L,
            predictiveBackEnabled = true,
        )
        val encoded = BackupManager.encode(enabledPayload)
        val decoded = BackupManager.decode(encoded).getOrThrow()
        val plan = BackupManager.prepareRestorePlan(decoded)
        assertEquals(true, plan.predictiveBackEnabled)

        val disabledPayload = enabledPayload.copy(predictiveBackEnabled = false)
        val disabledPlan = BackupManager.prepareRestorePlan(
            BackupManager.decode(BackupManager.encode(disabledPayload)).getOrThrow(),
        )
        assertEquals(false, disabledPlan.predictiveBackEnabled)

        val legacyV4Json = """
            {
              "schemaVersion": 4,
              "exportedAtEpochMs": 1700000000000,
              "themeModeName": "DARK",
              "servers": []
            }
        """.trimIndent()
        val legacyPlan = BackupManager.prepareRestorePlan(
            BackupManager.decode(legacyV4Json).getOrThrow(),
        )
        assertNull(legacyPlan.predictiveBackEnabled)

        val v2Assessment = BackupManager.assessV2Export(enabledPayload)
        assertTrue(v2Assessment is V2ExportAssessment.Lossless)
        assertNull((v2Assessment as V2ExportAssessment.Lossless).payload.predictiveBackEnabled)
    }

    @Test
    fun `PredictiveBackPolicy gates root back interceptor, anchor predictive back, and player back cleanly`() {
        // Root back interceptor: enabled when toggle is OFF to suppress system back-to-home animation
        assertTrue(PredictiveBackPolicy.shouldEnableRootBackInterceptor(predictiveBackEnabled = false))
        assertFalse(PredictiveBackPolicy.shouldEnableRootBackInterceptor(predictiveBackEnabled = true))

        // Anchor predictive back: strictly disabled when toggle is OFF
        assertFalse(
            PredictiveBackPolicy.shouldEnableAnchorPredictiveBack(
                predictiveBackEnabled = false,
                reduceMotion = false,
                hasAnchorKey = true,
                isInLocalSubfolder = false,
                backStackSize = 2,
                hasUnderlayEntry = true,
                hasRegisteredAnchor = true,
                isModalOpen = false,
                isContextMenuVisible = false,
                isPlayerExpanded = false,
                isAlbumZoomBlockingBack = false,
            ),
        )

        // Anchor predictive back: enabled when toggle is ON and all prerequisites hold
        assertTrue(
            PredictiveBackPolicy.shouldEnableAnchorPredictiveBack(
                predictiveBackEnabled = true,
                reduceMotion = false,
                hasAnchorKey = true,
                isInLocalSubfolder = false,
                backStackSize = 2,
                hasUnderlayEntry = true,
                hasRegisteredAnchor = true,
                isModalOpen = false,
                isContextMenuVisible = false,
                isPlayerExpanded = false,
                isAlbumZoomBlockingBack = false,
            ),
        )

        // Anchor predictive back: still blocked by reduceMotion, modal, player, or shallow stack even when ON
        assertFalse(
            PredictiveBackPolicy.shouldEnableAnchorPredictiveBack(
                predictiveBackEnabled = true,
                reduceMotion = true,
                hasAnchorKey = true,
                isInLocalSubfolder = false,
                backStackSize = 2,
                hasUnderlayEntry = true,
                hasRegisteredAnchor = true,
                isModalOpen = false,
                isContextMenuVisible = false,
                isPlayerExpanded = false,
                isAlbumZoomBlockingBack = false,
            ),
        )
        assertFalse(
            PredictiveBackPolicy.shouldEnableAnchorPredictiveBack(
                predictiveBackEnabled = true,
                reduceMotion = false,
                hasAnchorKey = true,
                isInLocalSubfolder = false,
                backStackSize = 1,
                hasUnderlayEntry = false,
                hasRegisteredAnchor = true,
                isModalOpen = false,
                isContextMenuVisible = false,
                isPlayerExpanded = false,
                isAlbumZoomBlockingBack = false,
            ),
        )

        // Player back: OFF uses plain fallback BackHandler; ON uses PredictiveBackHandler
        assertFalse(
            PredictiveBackPolicy.shouldEnablePlayerPredictiveBack(
                predictiveBackEnabled = false,
                hostEnabled = true,
                isExpanded = true,
                interceptBackForSubView = false,
            ),
        )
        assertTrue(
            PredictiveBackPolicy.shouldEnablePlayerFallbackBack(
                predictiveBackEnabled = false,
                hostEnabled = true,
                isExpanded = true,
                interceptBackForSubView = false,
            ),
        )

        assertTrue(
            PredictiveBackPolicy.shouldEnablePlayerPredictiveBack(
                predictiveBackEnabled = true,
                hostEnabled = true,
                isExpanded = true,
                interceptBackForSubView = false,
            ),
        )
        assertFalse(
            PredictiveBackPolicy.shouldEnablePlayerFallbackBack(
                predictiveBackEnabled = true,
                hostEnabled = true,
                isExpanded = true,
                interceptBackForSubView = false,
            ),
        )

        // When collapsed or sub-view intercepts back, neither player back handler is active
        assertFalse(
            PredictiveBackPolicy.shouldEnablePlayerPredictiveBack(
                predictiveBackEnabled = true,
                hostEnabled = true,
                isExpanded = false,
                interceptBackForSubView = false,
            ),
        )
        assertFalse(
            PredictiveBackPolicy.shouldEnablePlayerFallbackBack(
                predictiveBackEnabled = false,
                hostEnabled = true,
                isExpanded = true,
                interceptBackForSubView = true,
            ),
        )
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
}
