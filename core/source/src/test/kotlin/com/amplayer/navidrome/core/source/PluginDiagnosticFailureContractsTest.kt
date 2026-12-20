package com.amplayer.navidrome.core.source

import java.time.ZoneOffset
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PluginDiagnosticFailureContractsTest {

    private val deviceInfo = PluginDiagnosticDeviceInfo(
        appVersion = "2.0.51",
        androidVersion = "14",
        androidSdkInt = 34,
        deviceManufacturer = "TestOEM",
        deviceModel = "ModelX",
        supportedAbis = listOf("arm64-v8a"),
        audioCapabilities = DeviceAudioCapabilities(
            supportedMimeTypes = listOf("audio/mp4a-latm", "audio/opus"),
            drmSchemes = listOf("clearkey", "widevine"),
            supportedSabrVersion = 1,
            sabrAudioContainers = listOf("audio/mp4", "audio/webm"),
        ),
    )

    @Test
    fun `latest failure section distinguishes zero vs absent MediaDrm codes and redacts DRM secrets`() {
        val failure = PluginDiagnosticFailureSummary(
            timestampEpochMs = 1_700_000_050_000L,
            pluginId = "am_plugin",
            correlationId = "drm-a1b2c3d4",
            phase = "DRM",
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
            mediaDrmDiagnosticInfo = "Failed to get provision request: ERROR_DRM_GENERIC_PLUGIN deviceUniqueId=SECRET_DEV_ID_999",
            mediaDrmErrorCode = 0,
            mediaDrmVendorError = null,
            mediaDrmOemError = 0,
            mediaDrmErrorContext = 0,
            mediaDrmIsTransient = false,
            redactedStackFrames = listOf(
                "android.media.MediaDrm.getProvisionRequest(Native Method)",
                "com.amplayer.navidrome.core.playback.stream.drm.ObservingExoMediaDrm.getProvisionRequest(ObservingExoMediaDrm.kt:120)",
            ),
            summaryMessage = "Local provision failed signedRequest=SECRET_PROV_BODY licenseBase64=SECRET_LIC_B64",
        )

        val report = PluginDiagnosticReportFormatter.formatReport(
            deviceInfo = deviceInfo,
            plugins = emptyList(),
            entries = emptyList(),
            targetPluginId = "am_plugin",
            exportedAtEpochMs = 1_700_000_060_000L,
            zoneId = ZoneOffset.UTC,
            latestFailure = failure,
        )

        assertTrue(report.contains("[Latest DRM & Playback Failure]"))
        assertTrue(report.contains("CorrelationId: drm-a1b2c3d4"))
        assertTrue(report.contains("SessionSecurityLevel: session_not_opened"))
        assertTrue(report.contains("FailureStage: getProvisionRequest"))
        assertTrue(report.contains("StageSequence: openSession(NotProvisionedException) -> getProvisionRequest(FAILED:MediaDrmStateException)"))
        // Explicitly distinguishes explicit 0 from missing (absent).
        assertTrue(
            report.contains("MediaDrmCodes: errorCode=0, vendorError=absent, oemError=0, errorContext=0, isTransient=false"),
        )
        assertTrue(report.contains("at android.media.MediaDrm.getProvisionRequest(Native Method)"))
        // Secrets must be redacted.
        assertFalse(report.contains("SECRET_DEV_ID_999"))
        assertFalse(report.contains("SECRET_PROV_BODY"))
        assertFalse(report.contains("SECRET_LIC_B64"))
        // Single-plugin scope isolation: another plugin's export must NOT show am_plugin's failure.
        val otherReport = PluginDiagnosticReportFormatter.formatReport(
            deviceInfo = deviceInfo,
            plugins = emptyList(),
            entries = emptyList(),
            targetPluginId = "other_plugin",
            exportedAtEpochMs = 1_700_000_060_000L,
            zoneId = ZoneOffset.UTC,
            latestFailure = failure,
        )
        assertFalse(otherReport.contains("[Latest DRM & Playback Failure]"))
    }

    @Test
    fun `long timeline prioritizes failure-anchored records with explicit truncation markers and zero mid-record cutoff`() {
        val baseTs = 1_700_000_000_000L
        val entries = ArrayList<PluginDiagnosticLogEntry>(300)
        for (i in 0 until 120) {
            entries.add(
                PluginDiagnosticLogEntry(
                    timestampEpochMs = baseTs + i * 1_000L,
                    level = PluginLogLevel.INFO,
                    category = PluginLogCategory.HTTP,
                    pluginId = "am_plugin",
                    event = "http_browse_$i",
                    message = "Browsing catalog page $i " + "x".repeat(80),
                    detail = "end_marker_before_$i",
                ),
            )
        }
        val failureTs = baseTs + 125_000L
        entries.add(
            PluginDiagnosticLogEntry(
                timestampEpochMs = failureTs - 200L,
                level = PluginLogLevel.INFO,
                category = PluginLogCategory.DRM,
                pluginId = "am_plugin",
                event = "drm_open_session",
                message = "openSession NotProvisionedException cid=drm-99887766",
                detail = "end_marker_open_session",
            ),
        )
        entries.add(
            PluginDiagnosticLogEntry(
                timestampEpochMs = failureTs,
                level = PluginLogLevel.ERROR,
                category = PluginLogCategory.DRM,
                pluginId = "am_plugin",
                event = "drm_get_provision_request_failed",
                message = "getProvisionRequest threw MediaDrmStateException cid=drm-99887766",
                detail = "end_marker_failure_anchor",
            ),
        )
        for (i in 0 until 120) {
            entries.add(
                PluginDiagnosticLogEntry(
                    timestampEpochMs = failureTs + (i + 1) * 1_000L,
                    level = PluginLogLevel.INFO,
                    category = PluginLogCategory.HTTP,
                    pluginId = "am_plugin",
                    event = "http_after_$i",
                    message = "Subsequent browsing event $i " + "y".repeat(80),
                    detail = "end_marker_after_$i",
                ),
            )
        }

        val failure = PluginDiagnosticFailureSummary(
            timestampEpochMs = failureTs,
            pluginId = "am_plugin",
            correlationId = "drm-99887766",
            phase = "DRM",
            failureKind = "DRM_PROVISION_REQUEST_FAILED",
            sessionSecurityLevel = PluginDiagnosticFailureSummary.SECURITY_LEVEL_SESSION_NOT_OPENED,
            failureStage = "getProvisionRequest",
            summaryMessage = "Widevine getProvisionRequest failed",
        )

        val report = PluginDiagnosticReportFormatter.formatReport(
            deviceInfo = deviceInfo,
            plugins = emptyList(),
            entries = entries,
            targetPluginId = "am_plugin",
            exportedAtEpochMs = failureTs + 200_000L,
            zoneId = ZoneOffset.UTC,
            latestFailure = failure,
            totalRecordedEntries = entries.size + 50,
            maxTimelineBytes = 4_096,
        )

        val failureSectionIdx = report.indexOf("[Latest DRM & Playback Failure]")
        val timelineSectionIdx = report.indexOf("[Diagnostic Log Timeline")
        assertTrue("Failure section must appear before timeline", failureSectionIdx in 0 until timelineSectionIdx)
        assertTrue("Failure anchor record must be retained", report.contains("end_marker_failure_anchor"))
        assertTrue("Pre-failure openSession record must be retained", report.contains("end_marker_open_session"))
        assertTrue("Newest tail entry should be retained if budget permits", report.contains("end_marker_after_119"))
        assertTrue("Explicit older-entries truncation marker required", report.contains("... [TRUNCATED: omitted "))
        assertTrue("Explicit TimelineCoverage header required", report.contains("TimelineCoverage: showing "))

        // Verify ZERO mid-record cutoff: every rendered timeline log line ends with its full end_marker_* token!
        val timelineLines = report.substring(timelineSectionIdx).lines()
        val entryLines = timelineLines.filter { it.startsWith("[20") }
        assertTrue("Must contain formatted entry lines", entryLines.size >= 5)
        for (line in entryLines) {
            assertTrue("Line appears truncated mid-record: $line", line.contains("| end_marker_"))
        }
    }

    @Test
    fun `default timeline budget exports full 1500-entry realistic verbose session without premature truncation`() {
        val baseTs = 1_700_000_000_000L
        val entries = ArrayList<PluginDiagnosticLogEntry>(1_500)
        // 650 pre-incident realistic browsing/stream/JS entries
        for (i in 0 until 650) {
            entries.add(
                PluginDiagnosticLogEntry(
                    timestampEpochMs = baseTs + i * 500L,
                    level = PluginLogLevel.INFO,
                    category = if (i % 3 == 0) PluginLogCategory.STREAM else PluginLogCategory.HTTP,
                    pluginId = "am_plugin",
                    event = if (i % 3 == 0) "stream_resolved" else "http_response",
                    message = "GET https://amp-api.music.example.com/v1/catalog/us/playlists/pl-$i/tracks?limit=100 -> 200 (145ms)",
                    detail = "contentType=application/json bytes=48210 redirects=0 headerKeys=[accept-language,origin,user-agent]",
                ),
            )
        }
        // Complete trigger -> error -> retry -> final outcome sequence in the middle of the session
        val incidentTs = baseTs + 650 * 500L
        entries.add(
            PluginDiagnosticLogEntry(
                timestampEpochMs = incidentTs + 100L,
                level = PluginLogLevel.INFO,
                category = PluginLogCategory.JS_CONSOLE,
                pluginId = "am_plugin",
                event = "console(getMediaSource)",
                message = "trigger_resolve_start song=track-42 quality=hires",
            ),
        )
        entries.add(
            PluginDiagnosticLogEntry(
                timestampEpochMs = incidentTs + 200L,
                level = PluginLogLevel.WARN,
                category = PluginLogCategory.HTTP,
                pluginId = "am_plugin",
                event = "http_rate_limited",
                message = "error_http_429_rate_limited retryAfter=2s",
            ),
        )
        entries.add(
            PluginDiagnosticLogEntry(
                timestampEpochMs = incidentTs + 300L,
                level = PluginLogLevel.ERROR,
                category = PluginLogCategory.SANDBOX,
                pluginId = "am_plugin",
                event = "method_failed",
                message = "error_js_method_failed getMediaSource failed: HTTP 403",
                detail = "code=NETWORK_ERROR stack=[stack] Error: HTTP 403 at index.js:412",
            ),
        )
        entries.add(
            PluginDiagnosticLogEntry(
                timestampEpochMs = incidentTs + 400L,
                level = PluginLogLevel.WARN,
                category = PluginLogCategory.PLAYBACK,
                pluginId = "am_plugin",
                event = "stream_reresolve_retry",
                message = "retry_stream_reresolve attempt=1 song=track-42",
            ),
        )
        entries.add(
            PluginDiagnosticLogEntry(
                timestampEpochMs = incidentTs + 500L,
                level = PluginLogLevel.INFO,
                category = PluginLogCategory.PLAYBACK,
                pluginId = "am_plugin",
                event = "media_source_attach",
                message = "final_outcome_recovered song=track-42 format=hls quality=lossless",
            ),
        )
        // 845 post-incident entries to fill the full 1,500-entry ring buffer
        for (i in 0 until 845) {
            entries.add(
                PluginDiagnosticLogEntry(
                    timestampEpochMs = incidentTs + 1_000L + i * 500L,
                    level = PluginLogLevel.INFO,
                    category = PluginLogCategory.HTTP,
                    pluginId = "am_plugin",
                    event = "http_post_$i",
                    message = "GET https://amp-api.music.example.com/v1/catalog/us/songs/$i -> 200 (112ms)",
                    detail = "contentType=application/json bytes=12400 redirects=0",
                ),
            )
        }

        val report = PluginDiagnosticReportFormatter.formatReport(
            deviceInfo = deviceInfo,
            plugins = emptyList(),
            entries = entries,
            targetPluginId = "am_plugin",
            exportedAtEpochMs = incidentTs + 500_000L,
            zoneId = ZoneOffset.UTC,
            totalRecordedEntries = entries.size,
        )

        assertTrue(
            "Default 768 KiB timeline budget must export all 1,500 realistic entries without truncation",
            report.contains("TimelineCoverage: showing 1500 of 1500 entries (truncated=false)"),
        )
        assertFalse("Should not emit truncation markers for 1,500 realistic entries", report.contains("[TRUNCATED:"))
        assertTrue(report.contains("trigger_resolve_start"))
        assertTrue(report.contains("error_http_429_rate_limited"))
        assertTrue(report.contains("error_js_method_failed"))
        assertTrue(report.contains("retry_stream_reresolve"))
        assertTrue(report.contains("final_outcome_recovered"))
    }

    @Test
    fun `constrained timeline anchors on non-DRM network or JS errors and ignores evicted stale failure timestamp`() {
        val baseTs = 1_700_000_000_000L
        val entries = ArrayList<PluginDiagnosticLogEntry>(260)
        for (i in 0 until 100) {
            entries.add(
                PluginDiagnosticLogEntry(
                    timestampEpochMs = baseTs + i * 1_000L,
                    level = PluginLogLevel.INFO,
                    category = PluginLogCategory.HTTP,
                    pluginId = "am_plugin",
                    event = "browse_before_$i",
                    message = "Browsing #$i " + "a".repeat(90),
                    detail = "marker_before_$i",
                ),
            )
        }
        val jsFailTs = baseTs + 105_000L
        entries.add(
            PluginDiagnosticLogEntry(
                timestampEpochMs = jsFailTs - 500L,
                level = PluginLogLevel.INFO,
                category = PluginLogCategory.JS_CONSOLE,
                pluginId = "am_plugin",
                event = "console(getMediaSource)",
                message = "js_trigger_request song=777",
                detail = "marker_js_trigger",
            ),
        )
        entries.add(
            PluginDiagnosticLogEntry(
                timestampEpochMs = jsFailTs,
                level = PluginLogLevel.ERROR,
                category = PluginLogCategory.SANDBOX,
                pluginId = "am_plugin",
                event = "method_failed",
                message = "js_sandbox_failure ReferenceError in getMediaSource",
                detail = "marker_js_error",
            ),
        )
        entries.add(
            PluginDiagnosticLogEntry(
                timestampEpochMs = jsFailTs + 500L,
                level = PluginLogLevel.INFO,
                category = PluginLogCategory.STREAM,
                pluginId = "am_plugin",
                event = "stream_resolved",
                message = "js_retry_recovered song=777",
                detail = "marker_js_recovery",
            ),
        )
        for (i in 0 until 120) {
            entries.add(
                PluginDiagnosticLogEntry(
                    timestampEpochMs = jsFailTs + (i + 2) * 1_000L,
                    level = PluginLogLevel.INFO,
                    category = PluginLogCategory.HTTP,
                    pluginId = "am_plugin",
                    event = "browse_after_$i",
                    message = "Post browse #$i " + "b".repeat(90),
                    detail = "marker_after_$i",
                ),
            )
        }

        // Case 1: No latestFailure summary — must anchor on the SANDBOX ERROR, not entries.lastIndex!
        val noSummaryReport = PluginDiagnosticReportFormatter.formatReport(
            deviceInfo = deviceInfo,
            plugins = emptyList(),
            entries = entries,
            targetPluginId = "am_plugin",
            exportedAtEpochMs = jsFailTs + 200_000L,
            zoneId = ZoneOffset.UTC,
            latestFailure = null,
            maxTimelineBytes = 3_072,
        )
        assertTrue(noSummaryReport.contains("marker_js_trigger"))
        assertTrue(noSummaryReport.contains("marker_js_error"))
        assertTrue(noSummaryReport.contains("marker_js_recovery"))
        assertTrue(noSummaryReport.contains("marker_after_119"))

        // Case 2: Evicted stale DRM failure (1 hour earlier) — failure summary stays intact, while
        // timeline anchoring falls through to the retained SANDBOX ERROR instead of pinning to entries[0].
        val evictedDrmFailure = PluginDiagnosticFailureSummary(
            timestampEpochMs = baseTs - 3_600_000L,
            pluginId = "am_plugin",
            correlationId = "drm-evicted-01",
            phase = "DRM",
            failureKind = "DRM_SESSION_FAILED",
            summaryMessage = "Older evicted Widevine failure",
        )
        val staleSummaryReport = PluginDiagnosticReportFormatter.formatReport(
            deviceInfo = deviceInfo,
            plugins = emptyList(),
            entries = entries,
            targetPluginId = "am_plugin",
            exportedAtEpochMs = jsFailTs + 200_000L,
            zoneId = ZoneOffset.UTC,
            latestFailure = evictedDrmFailure,
            maxTimelineBytes = 3_072,
        )
        assertTrue(staleSummaryReport.contains("[Latest DRM & Playback Failure]"))
        assertTrue(staleSummaryReport.contains("drm-evicted-01"))
        assertTrue(staleSummaryReport.contains("marker_js_trigger"))
        assertTrue(staleSummaryReport.contains("marker_js_error"))
        assertTrue(staleSummaryReport.contains("marker_js_recovery"))
        assertFalse(
            "Timeline must not pin 80% of budget onto unrelated entries[0] when latestFailure was evicted",
            staleSummaryReport.contains("marker_before_0"),
        )
    }
}
