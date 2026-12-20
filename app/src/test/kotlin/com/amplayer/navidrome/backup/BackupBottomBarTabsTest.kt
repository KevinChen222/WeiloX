package com.amplayer.navidrome.backup

import com.amplayer.navidrome.core.designsystem.components.AmTabDestination
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupBottomBarTabsTest {

    @Test
    fun `Backup v5 round-trips pinnedBottomBarTabs with dedup, unknown-key resilience, and max-2 clamping`() {
        val payload = AmPlayerBackupPayload(
            schemaVersion = AmPlayerBackupPayload.CURRENT_SCHEMA_VERSION,
            exportedAtEpochMs = 1_700_000_000_000L,
            pinnedBottomBarTabs = listOf(
                "future_unknown_tab",
                "home",
                "starred",
                "starred",
                "playlists",
                "albums",
            ),
        )

        val encoded = BackupManager.encode(payload)
        val decoded = BackupManager.decode(encoded).getOrThrow()
        val plan = BackupManager.prepareRestorePlan(decoded)

        assertEquals(
            listOf(AmTabDestination.STARRED, AmTabDestination.PLAYLISTS),
            plan.pinnedBottomBarTabs,
        )
    }

    @Test
    fun `explicit empty pinnedBottomBarTabs in v5 restores default 2-tab layout while omitted field stays null`() {
        val emptyPayload = AmPlayerBackupPayload(
            schemaVersion = AmPlayerBackupPayload.CURRENT_SCHEMA_VERSION,
            exportedAtEpochMs = 1_700_000_000_000L,
            pinnedBottomBarTabs = emptyList(),
        )
        val emptyPlan = BackupManager.prepareRestorePlan(
            BackupManager.decode(BackupManager.encode(emptyPayload)).getOrThrow(),
        )
        assertEquals(emptyList<AmTabDestination>(), emptyPlan.pinnedBottomBarTabs)

        val legacyJson = """
            {
              "schemaVersion": 4,
              "exportedAtEpochMs": 1700000000000,
              "themeModeName": "DARK",
              "servers": []
            }
        """.trimIndent()
        val legacyPlan = BackupManager.prepareRestorePlan(
            BackupManager.decode(legacyJson).getOrThrow(),
        )
        assertNull(legacyPlan.pinnedBottomBarTabs)
    }

    @Test
    fun `assessV2Export strips pinnedBottomBarTabs cleanly`() {
        val v5Payload = AmPlayerBackupPayload(
            schemaVersion = AmPlayerBackupPayload.CURRENT_SCHEMA_VERSION,
            pinnedBottomBarTabs = listOf("playlists", "albums"),
        )
        val assessment = BackupManager.assessV2Export(v5Payload)
        assertTrue(assessment is V2ExportAssessment.Lossless)
        val v2 = (assessment as V2ExportAssessment.Lossless).payload
        assertNull(v2.pinnedBottomBarTabs)
        assertFalse(BackupManager.encode(v2).contains("\"pinnedBottomBarTabs\": ["))
    }
}
