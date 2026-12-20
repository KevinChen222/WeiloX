package com.amplayer.navidrome.update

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

class AppUpdatePreferencesAndBackupTest {

    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun `includePrereleaseUpdates defaults to false and persists across DataStore restarts`() = runBlocking {
        assertFalse(AppUiPrefsSnapshot().includePrereleaseUpdates)

        val file = File(folder.root, "update_prefs.preferences_pb")
        withDataStore(file) { store ->
            val repo = AppUiPreferencesRepository(dataStore = store, context = null)
            assertFalse(repo.preferences.first().includePrereleaseUpdates)
            repo.setIncludePrereleaseUpdates(true)
            assertTrue(repo.preferences.first().includePrereleaseUpdates)
        }

        // Re-open DataStore to verify persistence across restarts
        withDataStore(file) { store ->
            val repo = AppUiPreferencesRepository(dataStore = store, context = null)
            assertTrue(repo.preferences.first().includePrereleaseUpdates)
            repo.setIncludePrereleaseUpdates(false)
            assertFalse(repo.preferences.first().includePrereleaseUpdates)
        }
    }

    @Test
    fun `Backup v5 round-trips includePrereleaseUpdates while keeping legacy backups backward compatible`() {
        val v5Payload = AmPlayerBackupPayload(
            schemaVersion = AmPlayerBackupPayload.CURRENT_SCHEMA_VERSION,
            exportedAtEpochMs = 1_700_000_000_000L,
            includePrereleaseUpdates = true,
        )
        val encoded = BackupManager.encode(v5Payload)
        val decoded = BackupManager.decode(encoded).getOrThrow()
        val plan = BackupManager.prepareRestorePlan(decoded)
        assertEquals(true, plan.includePrereleaseUpdates)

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
        assertNull(legacyPlan.includePrereleaseUpdates)

        val assessment = BackupManager.assessV2Export(v5Payload)
        assertTrue(assessment is V2ExportAssessment.Lossless)
        assertNull((assessment as V2ExportAssessment.Lossless).payload.includePrereleaseUpdates)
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
