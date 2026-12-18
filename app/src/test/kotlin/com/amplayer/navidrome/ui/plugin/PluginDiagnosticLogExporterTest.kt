package com.amplayer.navidrome.ui.plugin

import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.source.DeviceAudioCapabilities
import com.amplayer.navidrome.core.source.InstalledPlugin
import com.amplayer.navidrome.core.source.PluginAuthSpec
import com.amplayer.navidrome.core.source.PluginAuthState
import com.amplayer.navidrome.core.source.PluginDiagnosticFailureSummary
import com.amplayer.navidrome.core.source.PluginDiagnosticLogEntry
import com.amplayer.navidrome.core.source.PluginDiagnosticLogger
import com.amplayer.navidrome.core.source.PluginImportResult
import com.amplayer.navidrome.core.source.PluginLogCategory
import com.amplayer.navidrome.core.source.PluginLogLevel
import com.amplayer.navidrome.core.source.PluginManager
import com.amplayer.navidrome.core.source.PluginPreviewInfo
import com.amplayer.navidrome.core.source.PluginQrPollResult
import com.amplayer.navidrome.core.source.PluginQrSession
import com.amplayer.navidrome.core.source.PluginUserVariableSpec
import java.time.ZoneOffset
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PluginDiagnosticLogExporterTest {

    @Test
    fun `suggestedFileName sanitizes scope slug and includes timestamp`() {
        val epochMs = 1_700_000_000_000L // 2023-11-14T22:13:20Z
        assertEquals(
            "WeiloX_plugin_logs_all_20231114_221320.log",
            PluginDiagnosticLogExporter.suggestedFileName(null, epochMs, ZoneOffset.UTC),
        )
        assertEquals(
            "WeiloX_plugin_logs_mf_apple_music_20231114_221320.log",
            PluginDiagnosticLogExporter.suggestedFileName("mf_apple/music", epochMs, ZoneOffset.UTC),
        )
    }

    @Test
    fun `buildReportText outputs capabilities plugin var presence and redacted logs`() = runBlocking {
        val plugin = InstalledPlugin(
            pluginId = "mf_apple",
            serverId = ServerId.forPlugin("mf_apple"),
            name = "Apple Music",
            version = "2.1.0",
            authSpec = PluginAuthSpec(
                userVariables = persistentListOf(
                    PluginUserVariableSpec(key = "media_user_token", name = "Media User Token", secret = true),
                    PluginUserVariableSpec(key = "storefront", name = "Storefront"),
                ),
            ),
        )
        val fakeManager = object : PluginManager {
            override val installedPlugins: StateFlow<ImmutableList<InstalledPlugin>> =
                MutableStateFlow(persistentListOf(plugin))

            override fun deviceAudioCapabilities(): DeviceAudioCapabilities = DeviceAudioCapabilities(
                supportedMimeTypes = listOf("audio/alac", "audio/flac"),
                supportsAlac = true,
                drmSchemes = listOf("widevine"),
            )

            override suspend fun getUserVariables(pluginId: String): Map<String, String> = mapOf(
                "media_user_token" to "NEVER_EXPORT_THIS_SECRET",
                "storefront" to "us",
            )

            override suspend fun previewPluginFromSource(sourceCode: String, srcUrl: String?) =
                Result.failure<PluginPreviewInfo>(UnsupportedOperationException())

            override suspend fun previewPluginFromUrl(url: String) =
                Result.failure<PluginPreviewInfo>(UnsupportedOperationException())

            override suspend fun confirmInstallPlugin(preview: PluginPreviewInfo) =
                Result.failure<PluginImportResult>(UnsupportedOperationException())

            override suspend fun updatePluginFromUrl(pluginId: String) =
                Result.failure<PluginImportResult>(UnsupportedOperationException())

            override suspend fun setPluginEnabled(pluginId: String, enabled: Boolean) = Result.success(Unit)
            override suspend fun uninstallPlugin(pluginId: String) = Result.success(Unit)
            override suspend fun attachEnhancer(primaryPluginId: String, enhancerPluginId: String?) = Result.success(Unit)
            override suspend fun saveUserVariables(pluginId: String, values: Map<String, String>) =
                Result.success(PluginAuthState())

            override suspend fun startQrLogin(pluginId: String) =
                Result.failure<PluginQrSession>(UnsupportedOperationException())

            override suspend fun pollQrLogin(pluginId: String, key: String) =
                Result.failure<PluginQrPollResult>(UnsupportedOperationException())

            override suspend fun submitWebAuthCookies(
                pluginId: String,
                cookiesByDomain: Map<String, Map<String, String>>,
                rawCookieHeader: String?,
            ) = Result.success(PluginAuthState())

            override suspend fun refreshAuthStatus(pluginId: String) = Result.success(PluginAuthState())
            override suspend fun logoutPlugin(pluginId: String) = Result.success(PluginAuthState())
            override suspend fun exportBackupManifest(includeLocalScripts: Boolean) = emptyList<com.amplayer.navidrome.core.source.PluginBackupEntry>()
            override suspend fun restoreBackupManifest(entries: List<com.amplayer.navidrome.core.source.PluginBackupEntry>) =
                Result.success(0)

            override fun onActiveSourceSwitched(nextServerId: ServerId?) = Unit
            override suspend fun getSnapshotCacheUsageByServer(): Map<ServerId, Long> = emptyMap()
            override suspend fun clearSnapshotCache(serverId: ServerId?): Long = 0L
        }

        val fakeLogger = object : PluginDiagnosticLogger {
            private val entries = listOf(
                PluginDiagnosticLogEntry(
                    timestampEpochMs = 1_700_000_000_000L,
                    level = PluginLogLevel.ERROR,
                    category = PluginLogCategory.DRM,
                    pluginId = "mf_apple",
                    event = "drm_license",
                    message = "HTTP 401 with Authorization: Bearer secretDrmBearer",
                ),
                PluginDiagnosticLogEntry(
                    timestampEpochMs = 1_700_000_001_000L,
                    level = PluginLogLevel.INFO,
                    category = PluginLogCategory.STREAM,
                    pluginId = "mf_apple",
                    event = "sabr_session",
                    message = """{"ustreamerConfig":"SECRET_USTREAMER_BLOB","poToken":"SECRET_PO_TOKEN","playbackCookie":"SECRET_COOKIE_BLOB","reloadToken":"SECRET_RELOAD_TOKEN"}""",
                ),
            )

            override fun log(
                level: PluginLogLevel,
                category: PluginLogCategory,
                pluginId: String?,
                event: String,
                message: String,
                detail: String?,
            ) = Unit

            override fun snapshot(pluginId: String?, limit: Int) =
                if (pluginId == null) entries else entries.filter { it.pluginId == pluginId }

            override fun entryCount(pluginId: String?) = snapshot(pluginId).size
            override fun clear(pluginId: String?) = Unit
        }

        val report = PluginDiagnosticLogExporter.buildReportText(
            pluginManager = fakeManager,
            diagnosticLogger = fakeLogger,
            targetPluginId = "mf_apple",
            appVersion = "2.0.51",
            exportedAtEpochMs = 1_700_000_000_000L,
            zoneId = ZoneOffset.UTC,
        )

        assertTrue(report.contains("DrmSchemes: widevine"))
        assertTrue(report.contains("SabrSupport: v1 (containers=audio/mp4, audio/webm)"))
        assertTrue(report.contains("alac=true"))
        assertTrue(report.contains("media_user_token=SET, storefront=SET"))
        assertFalse(report.contains("NEVER_EXPORT_THIS_SECRET"))
        assertFalse(report.contains("secretDrmBearer"))
        assertFalse(report.contains("SECRET_USTREAMER_BLOB"))
        assertFalse(report.contains("SECRET_PO_TOKEN"))
        assertFalse(report.contains("SECRET_COOKIE_BLOB"))
        assertFalse(report.contains("SECRET_RELOAD_TOKEN"))
        assertTrue(report.contains("[DRM] [mf_apple] drm_license"))
        assertTrue(report.contains("[STREAM] [mf_apple] sabr_session"))
    }

    @Test
    fun `buildReportText retains latest DRM failure block and prioritizes failure window with explicit truncation markers`() = runBlocking {
        val failureTs = 1_700_000_050_000L
        val failureSummary = PluginDiagnosticFailureSummary(
            timestampEpochMs = failureTs,
            pluginId = "mf_drm_source",
            correlationId = "drm-a1b2c3d4",
            phase = "PROVISIONING",
            failureKind = "DRM_PROVISION_REQUEST_FAILED",
            media3ErrorCode = 6002,
            media3ErrorCodeName = "ERROR_CODE_DRM_PROVISIONING_FAILED",
            drmScheme = "widevine",
            sessionSecurityLevel = PluginDiagnosticFailureSummary.SECURITY_LEVEL_SESSION_NOT_OPENED,
            failureStage = "getProvisionRequest",
            stageSequence = listOf(
                "openSession(NotProvisionedException)",
                "getProvisionRequest(FAILED:MediaDrmStateException)",
            ),
            mediaDrmDiagnosticInfo = "Failed to get provision request: ERROR_DRM_GENERIC_PLUGIN drmSessionId=RAW_SESSION_SECRET",
            mediaDrmErrorCode = 0,
            mediaDrmVendorError = null,
            mediaDrmOemError = 0,
            mediaDrmErrorContext = 0,
            mediaDrmIsTransient = false,
            redactedStackFrames = listOf(
                "android.media.MediaDrm.getProvisionRequest(MediaDrm.java:1420)",
                "com.amplayer.navidrome.core.playback.stream.drm.ObservingExoMediaDrm.getProvisionRequest(ObservingExoMediaDrm.kt:88)",
            ),
            summaryMessage = "Local Widevine provision request failed with deviceUniqueId=RAW_DEVICE_ID",
        )

        val logEntries = buildList {
            for (i in 0 until 20) {
                add(
                    PluginDiagnosticLogEntry(
                        timestampEpochMs = failureTs - 120_000L + i * 1_000L,
                        level = PluginLogLevel.INFO,
                        category = PluginLogCategory.HTTP,
                        pluginId = "mf_drm_source",
                        event = "old_browse_$i",
                        message = "Earlier browsing event #$i padding=${"x".repeat(80)}",
                    ),
                )
            }
            add(
                PluginDiagnosticLogEntry(
                    timestampEpochMs = failureTs - 200L,
                    level = PluginLogLevel.INFO,
                    category = PluginLogCategory.DRM,
                    pluginId = "mf_drm_source",
                    event = "drm_open_session",
                    message = "openSession threw NotProvisionedException cid=drm-a1b2c3d4",
                ),
            )
            add(
                PluginDiagnosticLogEntry(
                    timestampEpochMs = failureTs,
                    level = PluginLogLevel.ERROR,
                    category = PluginLogCategory.DRM,
                    pluginId = "mf_drm_source",
                    event = "drm_get_provision_request_failed",
                    message = "getProvisionRequest failed ERROR_DRM_GENERIC_PLUGIN cid=drm-a1b2c3d4",
                ),
            )
            for (i in 0 until 25) {
                add(
                    PluginDiagnosticLogEntry(
                        timestampEpochMs = failureTs + 60_000L + i * 1_000L,
                        level = PluginLogLevel.INFO,
                        category = PluginLogCategory.HTTP,
                        pluginId = "mf_drm_source",
                        event = "later_browse_$i",
                        message = "Subsequent browsing event #$i padding=${"y".repeat(80)}",
                    ),
                )
            }
        }

        val fakeLogger = object : PluginDiagnosticLogger {
            override fun log(
                level: PluginLogLevel,
                category: PluginLogCategory,
                pluginId: String?,
                event: String,
                message: String,
                detail: String?,
            ) = Unit

            override fun snapshot(pluginId: String?, limit: Int) =
                if (pluginId == null) logEntries else logEntries.filter { it.pluginId == pluginId }

            override fun entryCount(pluginId: String?) = snapshot(pluginId).size
            override fun clear(pluginId: String?) = Unit
            override fun latestFailureSummary(pluginId: String?): PluginDiagnosticFailureSummary? =
                if (pluginId == null || pluginId == failureSummary.pluginId) failureSummary else null
        }

        val report = PluginDiagnosticLogExporter.buildReportText(
            pluginManager = null,
            diagnosticLogger = fakeLogger,
            targetPluginId = "mf_drm_source",
            appVersion = "2.0.51",
            exportedAtEpochMs = failureTs + 120_000L,
            zoneId = ZoneOffset.UTC,
            maxTimelineBytes = 900,
        )

        // Independent failure summary section is always intact and redacted
        assertTrue(report.contains("[Latest DRM & Playback Failure]"))
        assertTrue(report.contains("CorrelationId: drm-a1b2c3d4"))
        assertTrue(report.contains("SessionSecurityLevel: session_not_opened"))
        assertTrue(report.contains("FailureStage: getProvisionRequest"))
        assertTrue(report.contains("StageSequence: openSession(NotProvisionedException) -> getProvisionRequest(FAILED:MediaDrmStateException)"))
        assertTrue(report.contains("MediaDrmCodes: errorCode=0, vendorError=absent, oemError=0, errorContext=0, isTransient=false"))
        assertFalse(report.contains("RAW_SESSION_SECRET"))
        assertFalse(report.contains("RAW_DEVICE_ID"))

        // Timeline prioritizes records around the failure timestamp and marks omissions explicitly
        assertTrue(report.contains("TimelineCoverage:"))
        assertTrue(report.contains("[TRUNCATED:"))
        assertTrue(report.contains("drm_open_session"))
        assertTrue(report.contains("drm_get_provision_request_failed"))

        // Every rendered timeline entry line is complete (no mid-record tail truncation)
        val timelineBody = report.substringAfter("[Diagnostic Log Timeline")
        val recordLines = timelineBody.lines().filter { it.startsWith("[2023-") }
        assertTrue(recordLines.isNotEmpty())
        assertTrue(recordLines.all { line -> !line.endsWith("padding=") && line.contains(": ") })

        // Scoped export for another plugin must not leak mf_drm_source's failure summary
        val otherPluginReport = PluginDiagnosticLogExporter.buildReportText(
            pluginManager = null,
            diagnosticLogger = fakeLogger,
            targetPluginId = "mf_other",
            appVersion = "2.0.51",
            exportedAtEpochMs = failureTs + 120_000L,
            zoneId = ZoneOffset.UTC,
        )
        assertFalse(otherPluginReport.contains("[Latest DRM & Playback Failure]"))
    }
}
