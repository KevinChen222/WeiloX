package com.amplayer.navidrome.backup

import com.amplayer.navidrome.data.HomeSectionKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupHomeAndCloudQueueTest {

    @Test
    fun `Backup v5 round-trips homeSectionOrder, hiddenHomeSections, and cloudQueue flags`() {
        val payload = AmPlayerBackupPayload(
            schemaVersion = AmPlayerBackupPayload.CURRENT_SCHEMA_VERSION,
            exportedAtEpochMs = 1_700_000_000_000L,
            homeSectionOrder = listOf("artist_radio", "genres", "recent", "future_unknown_key"),
            hiddenHomeSections = listOf("random_albums", "future_unknown_hidden"),
            pluginHomeSectionOrders = mapOf(
                "plugin:alpha" to listOf("plugin_hot", "recent", "plugin_hot"),
                "plugin:beta" to listOf("plugin_podcasts", " "),
            ),
            cloudQueueSyncEnabled = false,
            cloudQueueAutoResumeEnabled = true,
        )

        val encoded = BackupManager.encode(payload)
        val decoded = BackupManager.decode(encoded).getOrThrow()
        val plan = BackupManager.prepareRestorePlan(decoded)

        assertEquals(HomeSectionKey.entries.size, plan.homeSectionOrder?.size)
        assertEquals(HomeSectionKey.ARTIST_RADIO, plan.homeSectionOrder?.get(0))
        assertEquals(HomeSectionKey.GENRES, plan.homeSectionOrder?.get(1))
        assertEquals(HomeSectionKey.RECENT, plan.homeSectionOrder?.get(2))
        assertEquals(setOf(HomeSectionKey.RANDOM_ALBUMS), plan.hiddenHomeSections)
        assertEquals(
            mapOf(
                "plugin:alpha" to listOf("plugin_hot", "recent"),
                "plugin:beta" to listOf("plugin_podcasts"),
            ),
            plan.pluginHomeSectionOrders,
        )
        assertEquals(false, plan.cloudQueueSyncEnabled)
        assertEquals(true, plan.cloudQueueAutoResumeEnabled)
    }

    @Test
    fun `older backups omitting home and cloud queue fields decode cleanly with null plan overrides`() {
        val legacyJson = """
            {
              "schemaVersion": 4,
              "exportedAtEpochMs": 1700000000000,
              "themeModeName": "DARK",
              "servers": []
            }
        """.trimIndent()

        val decoded = BackupManager.decode(legacyJson).getOrThrow()
        val plan = BackupManager.prepareRestorePlan(decoded)

        assertNull(plan.homeSectionOrder)
        assertNull(plan.hiddenHomeSections)
        assertNull(plan.pluginHomeSectionOrders)
        assertNull(plan.cloudQueueSyncEnabled)
        assertNull(plan.cloudQueueAutoResumeEnabled)
    }

    @Test
    fun `assessV2Export strips Phase 2 home and cloud queue fields cleanly`() {
        val v5Payload = AmPlayerBackupPayload(
            schemaVersion = AmPlayerBackupPayload.CURRENT_SCHEMA_VERSION,
            homeSectionOrder = listOf("genres", "recent"),
            hiddenHomeSections = listOf("random_albums"),
            pluginHomeSectionOrders = mapOf("plugin:alpha" to listOf("plugin_hot", "recent")),
            cloudQueueSyncEnabled = false,
            cloudQueueAutoResumeEnabled = true,
        )

        val assessment = BackupManager.assessV2Export(v5Payload)
        assertTrue(assessment is V2ExportAssessment.Lossless)
        val v2 = (assessment as V2ExportAssessment.Lossless).payload
        assertEquals(AmPlayerBackupPayload.V2_SCHEMA_VERSION, v2.schemaVersion)
        assertNull(v2.homeSectionOrder)
        assertNull(v2.hiddenHomeSections)
        assertNull(v2.pluginHomeSectionOrders)
        assertNull(v2.cloudQueueSyncEnabled)
        assertNull(v2.cloudQueueAutoResumeEnabled)
        assertFalse(BackupManager.encode(v2).contains("\"homeSectionOrder\": ["))
        assertFalse(BackupManager.encode(v2).contains("\"pluginHomeSectionOrders\": {"))
    }
}
