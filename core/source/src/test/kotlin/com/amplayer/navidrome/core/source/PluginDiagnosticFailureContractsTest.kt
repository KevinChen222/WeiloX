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
}
