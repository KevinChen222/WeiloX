package com.amplayer.navidrome.ui.plugin

import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.pluginruntime.diagnostics.PluginDiagnosticLogStore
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
import java.io.File
import java.nio.file.Files
import java.time.ZoneOffset
import java.util.concurrent.atomic.AtomicLong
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

    @Test
    fun `end to end store disk reload and default exporter align across realistic 1450-entry troubleshooting flow`() = runBlocking {
        val tempDir = Files.createTempDirectory("weilox-diag-e2e").toFile()
        try {
            val logFile = File(tempDir, "plugin_diagnostics/${PluginDiagnosticLogStore.LOG_FILE_NAME}")
            val clock = AtomicLong(1_700_000_000_000L)
            val store = PluginDiagnosticLogStore(
                storageFile = logFile,
                clockMs = { clock.getAndAdd(250L) },
                asyncPersistence = false,
            )

            // 1) High-volume normal browsing & stream resolution before incident (700 entries)
            for (i in 0 until 700) {
                store.log(
                    level = PluginLogLevel.INFO,
                    category = if (i % 4 == 0) PluginLogCategory.STREAM else PluginLogCategory.HTTP,
                    pluginId = "mf_apple",
                    event = if (i % 4 == 0) "stream_resolved" else "http_response",
                    message = "GET https://amp-api.music.example.com/v1/catalog/us/playlists/pl-$i/tracks?limit=100 -> 200 (135ms)",
                    detail = "contentType=application/json bytes=32768 redirects=0 headerKeys=[accept-language,origin,user-agent]",
                )
            }

            // 2) Realistic multi-step network -> JS -> DRM -> playback failure -> retry -> recovery flow
            store.log(
                PluginLogLevel.INFO,
                PluginLogCategory.JS_CONSOLE,
                "mf_apple",
                "console(getMediaSource)",
                "repro_trigger_play song=1748293012 tier=hires",
            )
            store.log(
                PluginLogLevel.WARN,
                PluginLogCategory.HTTP,
                "mf_apple",
                "http_rate_limited",
                "repro_network_429 host=amp-api.music.example.com cooldownMs=2000",
            )
            store.log(
                PluginLogLevel.ERROR,
                PluginLogCategory.SANDBOX,
                "mf_apple",
                "method_failed",
                "repro_js_error getMediaSource failed: HTTP 403 token expired",
                detail = "code=NETWORK_ERROR stack=[stack] Error: HTTP 403 at index.js:412",
            )
            store.log(
                PluginLogLevel.WARN,
                PluginLogCategory.PLAYBACK,
                "mf_apple",
                "stream_reresolve_retry",
                "repro_retry_reresolve song=1748293012 attempt=1",
            )
            val drmFailTs = clock.get()
            store.log(
                PluginLogLevel.ERROR,
                PluginLogCategory.DRM,
                "mf_apple",
                "drm_stage_failed",
                "repro_drm_error cid=drm-e2e-01 stage=getKeyRequest error=MediaDrmStateException",
                detail = "scheme=widevine secLevel=L1 seq=openSession(ok) -> getKeyRequest(FAILED)",
            )
            store.recordFailureSummary(
                PluginDiagnosticFailureSummary(
                    timestampEpochMs = drmFailTs,
                    pluginId = "mf_apple",
                    correlationId = "drm-e2e-01",
                    phase = "LICENSE",
                    failureKind = "DRM_SESSION_FAILED",
                    media3ErrorCode = 6004,
                    drmScheme = "widevine",
                    sessionSecurityLevel = "L1",
                    failureStage = "getKeyRequest",
                    stageSequence = listOf("openSession(ok)", "getKeyRequest(FAILED)"),
                    summaryMessage = "Key request failed prior to fallback retry",
                ),
            )
            store.log(
                PluginLogLevel.WARN,
                PluginLogCategory.PLAYBACK,
                "mf_apple",
                "codec_fallback_step",
                "repro_fallback_retry step=1 excludeCodecs=[audio/eac3-joc]",
            )
            store.log(
                PluginLogLevel.INFO,
                PluginLogCategory.PLAYBACK,
                "mf_apple",
                "media_source_attach",
                "repro_final_outcome_recovered song=1748293012 format=hls quality=lossless",
            )

            // 3) Post-incident browsing before user opens settings to export (743 entries => 1,450 total)
            for (i in 0 until 743) {
                store.log(
                    level = PluginLogLevel.INFO,
                    category = PluginLogCategory.HTTP,
                    pluginId = "mf_apple",
                    event = "http_after_$i",
                    message = "GET https://amp-api.music.example.com/v1/catalog/us/songs/$i -> 200 (95ms)",
                    detail = "contentType=application/json bytes=8192 redirects=0",
                )
            }

            assertEquals(1_450, store.entryCount("mf_apple"))
            assertTrue("Disk JSONL must remain <= 1 MiB", logFile.length() <= PluginDiagnosticLogStore.DEFAULT_MAX_FILE_BYTES)

            // Simulate process restart reload from disk before exporting with default exporter limits
            val reloadedStore = PluginDiagnosticLogStore(
                storageFile = logFile,
                asyncPersistence = false,
            )
            assertEquals(1_450, reloadedStore.entryCount("mf_apple"))

            val report = PluginDiagnosticLogExporter.buildReportText(
                pluginManager = null,
                diagnosticLogger = reloadedStore,
                targetPluginId = "mf_apple",
                appVersion = "2.0.62",
                exportedAtEpochMs = clock.get(),
                zoneId = ZoneOffset.UTC,
            )

            // Zero premature truncation at memory, disk, OR export stage
            assertTrue(report.contains("[Latest DRM & Playback Failure]"))
            assertTrue(report.contains("CorrelationId: drm-e2e-01"))
            assertTrue(report.contains("TimelineCoverage: showing 1450 of 1450 entries (truncated=false)"))
            assertFalse(report.contains("[TRUNCATED:"))
            assertTrue(report.contains("repro_trigger_play"))
            assertTrue(report.contains("repro_network_429"))
            assertTrue(report.contains("repro_js_error"))
            assertTrue(report.contains("repro_retry_reresolve"))
            assertTrue(report.contains("repro_drm_error"))
            assertTrue(report.contains("repro_fallback_retry"))
            assertTrue(report.contains("repro_final_outcome_recovered"))
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `end to end extreme flood rotation keeps disk and export bounded while retaining failure summary and window`() = runBlocking {
        val tempDir = Files.createTempDirectory("weilox-diag-flood-e2e").toFile()
        try {
            val logFile = File(tempDir, "plugin_diagnostics/${PluginDiagnosticLogStore.LOG_FILE_NAME}")
            val clock = AtomicLong(1_700_000_000_000L)
            val store = PluginDiagnosticLogStore(
                storageFile = logFile,
                clockMs = { clock.getAndAdd(100L) },
                asyncPersistence = false,
            )

            // Huge ~1.3 KiB entries (worst-case verbose JS/detail flood) so 1,500 entries exceed both 1 MiB disk and 768 KiB export budget
            val bigMsg = "M".repeat(600)
            val bigDetail = "D".repeat(600)
            for (i in 0 until 1_200) {
                store.log(PluginLogLevel.INFO, PluginLogCategory.JS_CONSOLE, "mf_heavy", "pre_$i", "pre_$i $bigMsg", "end_pre_$i $bigDetail")
            }

            // Record failure + retry + outcome inside the retained disk/memory tail
            store.log(PluginLogLevel.INFO, PluginLogCategory.STREAM, "mf_heavy", "stream_trigger", "flood_trigger_stream", "end_trigger")
            val failTs = clock.get()
            store.log(PluginLogLevel.ERROR, PluginLogCategory.PLAYBACK, "mf_heavy", "player_error", "flood_player_error code=6002", "end_error")
            store.recordFailureSummary(
                PluginDiagnosticFailureSummary(
                    timestampEpochMs = failTs,
                    pluginId = "mf_heavy",
                    correlationId = "play-flood-01",
                    phase = "PLAYBACK",
                    failureKind = "DRM_PROVISION_REQUEST_FAILED",
                    media3ErrorCode = 6002,
                    summaryMessage = "Playback failed during heavy flood",
                ),
            )
            store.log(PluginLogLevel.WARN, PluginLogCategory.PLAYBACK, "mf_heavy", "adaptive_url_refresh_retry", "flood_retry_refresh", "end_retry")
            store.log(PluginLogLevel.INFO, PluginLogCategory.PLAYBACK, "mf_heavy", "media_source_attach", "flood_final_outcome", "end_outcome")

            for (i in 0 until 450) {
                store.log(PluginLogLevel.INFO, PluginLogCategory.JS_CONSOLE, "mf_heavy", "post_$i", "post_$i $bigMsg", "end_post_$i $bigDetail")
            }

            assertEquals(PluginDiagnosticLogStore.DEFAULT_MAX_ENTRIES, store.entryCount("mf_heavy"))
            assertTrue("Disk JSONL must stay <= 1 MiB", logFile.length() <= PluginDiagnosticLogStore.DEFAULT_MAX_FILE_BYTES)

            val report = PluginDiagnosticLogExporter.buildReportText(
                pluginManager = null,
                diagnosticLogger = store,
                targetPluginId = "mf_heavy",
                appVersion = "2.0.62",
                exportedAtEpochMs = clock.get(),
                zoneId = ZoneOffset.UTC,
            )

            assertTrue(report.contains("[Latest DRM & Playback Failure]"))
            assertTrue(report.contains("CorrelationId: play-flood-01"))
            assertTrue(report.contains("flood_trigger_stream"))
            assertTrue(report.contains("flood_player_error"))
            assertTrue(report.contains("flood_retry_refresh"))
            assertTrue(report.contains("flood_final_outcome"))
            assertTrue("Extreme ~1.8 MiB formatted flood must engage explicit truncation markers", report.contains("[TRUNCATED:"))
            assertTrue("Total exported report should remain well under 1 MiB", report.toByteArray(Charsets.UTF_8).size < 1024 * 1024)
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
