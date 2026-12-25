package com.amplayer.navidrome.automation.streaming

import com.amplayer.navidrome.automation.PluginDevUriRoute
import com.amplayer.navidrome.backup.AmPlayerBackupPayload
import com.amplayer.navidrome.backup.BackupRestoreSummary
import com.amplayer.navidrome.core.automation.session.AdbAutomationSessionManager
import com.amplayer.navidrome.core.automation.session.AutomationLifecycleGuard
import com.amplayer.navidrome.core.automation.session.MonotonicClock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AdbStreamingTransferRouterTest {

    @Test
    fun matchesStreamingRoutesAndFallsThroughForExistingDebugRoutes() {
        val clock = MonotonicClock { 1_000L }
        val sessionManager = AdbAutomationSessionManager(clock)
        val lifecycleGuard = AutomationLifecycleGuard.createForTesting(clock)
        val router = AdbStreamingTransferRouter(
            backupExporter = AdbBackupStreamingExporter(
                snapshotProvider = BackupSnapshotProvider { _, _ -> AmPlayerBackupPayload() },
                sessionManager = sessionManager,
            ),
            backupImporter = AdbBackupStreamingImporter(
                restoreExecutor = BackupRestoreExecutor { _, _ -> BackupRestoreSummary() },
                sessionManager = sessionManager,
                authorizationGate = AdbBackupImportAuthorizationGate(sessionManager, lifecycleGuard, clock),
            ),
            pluginExporter = AdbPluginExportStreamer(
                artifactSource = object : InstalledPluginArtifactSource {
                    override suspend fun readInstalledArtifact(packageId: String): ExportedPluginArtifact? = null
                    override fun resolveInstalledMimeType(packageId: String): String? = null
                },
                sessionManager = sessionManager,
            ),
        )

        assertEquals(StreamingTransferRoute.BACKUP_EXPORT, router.matchRoute("/v1/backup/export"))
        assertEquals(StreamingTransferRoute.BACKUP_EXPORT, router.matchRoute("/v1/backup/export/"))
        assertEquals(StreamingTransferRoute.BACKUP_IMPORT, router.matchRoute("/v1/backup/import"))
        assertEquals(StreamingTransferRoute.BACKUP_IMPORT_RESULT, router.matchRoute("/v1/backup/import/result"))
        assertEquals(StreamingTransferRoute.PLUGIN_EXPORT, router.matchRoute("/v1/plugins/export"))

        // Non-streaming routes must return null so WeiloDebugContentProvider falls through cleanly.
        assertNull(router.matchRoute("/v1/state"))
        assertNull(router.matchRoute("/v1/visible"))
        assertNull(router.matchRoute("/v1/targets"))
        assertNull(router.matchRoute("/v1/artifacts/req-123"))
        assertNull(router.matchRoute("/v1/shots/req-123/1"))
        assertNull(router.matchRoute("/v1/recording/req-123"))
        assertNull(router.matchRoute("/v1/capabilities"))
        assertNull(router.matchRoute("/v1/unknown"))
    }

    @Test
    fun pluginDevUriRouteParsesExportAlongsideInstallAndPreviewRoutes() {
        assertEquals(PluginDevUriRoute.PluginExport, PluginDevUriRoute.parse("/v1/plugins/export"))
        assertEquals(PluginDevUriRoute.PluginExport, PluginDevUriRoute.parse("/v1/plugins/export/"))
        assertEquals(
            PluginDevUriRoute.Upload(requestId = "req-1", previewOnly = false),
            PluginDevUriRoute.parse("/v1/install/req-1"),
        )
        assertEquals(
            PluginDevUriRoute.Result(requestId = "req-1", previewOnly = false),
            PluginDevUriRoute.parse("/v1/install/req-1/result"),
        )
        assertEquals(
            PluginDevUriRoute.Upload(requestId = "req-2", previewOnly = true),
            PluginDevUriRoute.parse("/v1/preview/req-2"),
        )
        assertEquals(
            PluginDevUriRoute.Result(requestId = "req-2", previewOnly = true),
            PluginDevUriRoute.parse("/v1/preview/req-2/result"),
        )
        assertNull(PluginDevUriRoute.parse("/v1/plugins/export/extra"))
        assertNull(PluginDevUriRoute.parse("/v1/plugins/other"))
        assertNull(PluginDevUriRoute.parse("/v2/plugins/export"))
    }
}
