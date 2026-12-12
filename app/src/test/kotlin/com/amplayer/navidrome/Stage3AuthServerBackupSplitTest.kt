package com.amplayer.navidrome

import com.amplayer.navidrome.backup.AmPlayerBackupPayload
import com.amplayer.navidrome.backup.BackupArchiveCodec
import com.amplayer.navidrome.backup.BackupListenEvent
import com.amplayer.navidrome.backup.BackupListeningProfile
import com.amplayer.navidrome.backup.BackupManager
import com.amplayer.navidrome.backup.BackupSectionMigrators
import com.amplayer.navidrome.backup.BackupServerEndpoint
import com.amplayer.navidrome.backup.BackupServerProfile
import com.amplayer.navidrome.backup.V2ExportAssessment
import com.amplayer.navidrome.core.database.entity.DailyRecommendationListenEventEntity
import com.amplayer.navidrome.core.model.AuthMode
import com.amplayer.navidrome.core.model.EndpointNetworkScope
import com.amplayer.navidrome.core.model.EndpointRouteMode
import com.amplayer.navidrome.core.model.EndpointTlsMode
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.model.ServerKind
import com.amplayer.navidrome.core.source.InstalledPlugin
import com.amplayer.navidrome.core.source.PluginAccountInfo
import com.amplayer.navidrome.core.source.PluginBackupEntry
import com.amplayer.navidrome.core.source.PluginKind
import com.amplayer.navidrome.core.source.PluginQrAuthSpec
import com.amplayer.navidrome.core.source.PluginQrPollResult
import com.amplayer.navidrome.core.source.PluginQrSession
import com.amplayer.navidrome.core.source.PluginQrStatus
import com.amplayer.navidrome.ui.ServerManagementSubPage
import com.amplayer.navidrome.ui.plugin.MAX_QR_MATRIX_PAYLOAD_BYTES
import com.amplayer.navidrome.ui.plugin.PluginSourceViewModel
import com.amplayer.navidrome.ui.plugin.QrPanelPhase
import com.amplayer.navidrome.ui.plugin.QrPanelState
import com.amplayer.navidrome.ui.plugin.QrRenderablePayload
import com.amplayer.navidrome.ui.plugin.WebAuthAutoCaptureGate
import com.amplayer.navidrome.ui.plugin.classifyQrPayload
import com.amplayer.navidrome.ui.plugin.purgeCookiesThenLoadLoginUrl
import com.amplayer.navidrome.ui.plugin.runPluginQrPollingSession
import com.amplayer.navidrome.ui.resolveServerManagementSubPage
import java.io.ByteArrayInputStream
import java.util.Base64
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Stage3AuthServerBackupSplitTest {

    @Test
    fun `QR polling loop uses monotonic clock and terminates as EXPIRED when elapsed reaches totalWindowMs`() = runTest {
        var monotonicNowMs = 10_000L
        var pollCalls = 0
        val observedStates = mutableListOf<QrPanelState>()
        var authorizedCalled = false

        runPluginQrPollingSession(
            pluginId = "demo-qr",
            qrSpec = PluginQrAuthSpec(pollIntervalMs = 2_000L),
            onStartQrLogin = {
                Result.success(
                    PluginQrSession(
                        key = "qr-session-1",
                        qrUrl = "https://auth.example.invalid/qr/1",
                        expiresInSec = 6,
                    ),
                )
            },
            onPollQrLogin = { _, _ ->
                pollCalls += 1
                Result.success(PluginQrPollResult(status = PluginQrStatus.WAITING))
            },
            onStateChanged = { state ->
                observedStates += state
                if (state.phase == QrPanelPhase.WAITING && observedStates.size >= 2) {
                    monotonicNowMs += 2_000L
                }
            },
            onAuthorized = { authorizedCalled = true },
            monotonicClockMs = { monotonicNowMs },
        )

        assertFalse(authorizedCalled)
        assertEquals(QrPanelPhase.LOADING, observedStates.first().phase)
        assertEquals(QrPanelPhase.EXPIRED, observedStates.last().phase)
        assertEquals(0f, observedStates.last().remainingFraction ?: -1f, 0.0001f)
        // Initial WAITING emits +2s (2_000ms), Poll #1 emits +2s (4_000ms), Poll #2 emits +2s (6_000ms -> expires before Poll #3)
        assertEquals(2, pollCalls)
    }

    @Test
    fun `QR polling background resume past window permits final authorization check then expires if still waiting`() = runTest {
        var monotonicNowMs = 50_000L
        var started = false
        var pollCount = 0
        val states = mutableListOf<QrPanelState>()

        runPluginQrPollingSession(
            pluginId = "demo-qr-resume",
            qrSpec = PluginQrAuthSpec(pollIntervalMs = 2_000L),
            onStartQrLogin = {
                Result.success(
                    PluginQrSession(
                        key = "qr-key-resume",
                        qrUrl = "https://auth.example.invalid/qr/resume",
                        expiresInSec = 30,
                    ),
                )
            },
            onPollQrLogin = { _, _ ->
                pollCount += 1
                Result.success(
                    PluginQrPollResult(
                        status = PluginQrStatus.SCANNED,
                        account = PluginAccountInfo(id = "u1", nickname = "Alice"),
                    ),
                )
            },
            onStateChanged = { states += it },
            onAuthorized = {},
            monotonicClockMs = { monotonicNowMs },
            isLifecycleStarted = { started },
            awaitLifecycleStarted = {
                monotonicNowMs += 45_000L
                started = true
            },
        )

        assertEquals(1, pollCount)
        assertEquals(QrPanelPhase.EXPIRED, states.last().phase)
        assertEquals(0f, states.last().remainingFraction ?: -1f, 0.0001f)
        assertEquals("Alice", states.last().scannedAccount?.nickname)
    }

    @Test
    fun `classifyQrPayload handles standard matrix data-image bitmaps and oversized login URLs`() {
        val standard = classifyQrPayload("https://login.example.invalid/qr?token=abc123")
        assertTrue(standard is QrRenderablePayload.Matrix)
        assertTrue(standard.isSavableAsQrImage)

        // Minimal valid 1x1 PNG header + payload bytes (>= 12 bytes)
        val pngBytes = byteArrayOf(
            0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
            0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52,
        )
        val dataUri = "data:image/png;charset=utf-8;base64,${Base64.getEncoder().encodeToString(pngBytes)}"
        val classifiedImage = classifyQrPayload(dataUri)
        assertTrue(classifiedImage is QrRenderablePayload.DataImage)
        assertTrue(classifiedImage.isSavableAsQrImage)
        val dataImage = classifiedImage as QrRenderablePayload.DataImage
        assertEquals("image/png", dataImage.mimeType)
        assertArrayEquals(pngBytes, dataImage.imageBytes)

        // SVG or malformed data:image must be rejected cleanly instead of blank plate
        val svgUri = "data:image/svg+xml;base64,${Base64.getEncoder().encodeToString("<svg></svg>".encodeToByteArray())}"
        val classifiedSvg = classifyQrPayload(svgUri)
        assertTrue(classifiedSvg is QrRenderablePayload.InvalidDataImage)
        assertFalse(classifiedSvg.isSavableAsQrImage)

        // >520-byte URL triggers actionable OversizedContent fallback with HTTP URL preserved
        val longToken = "a".repeat(MAX_QR_MATRIX_PAYLOAD_BYTES + 40)
        val oversizedUrl = "https://oauth.example.invalid/authorize?state=$longToken"
        val classifiedOversized = classifyQrPayload(oversizedUrl)
        assertTrue(classifiedOversized is QrRenderablePayload.OversizedContent)
        assertFalse(classifiedOversized.isSavableAsQrImage)
        val oversized = classifiedOversized as QrRenderablePayload.OversizedContent
        assertTrue(oversized.utf8ByteCount > MAX_QR_MATRIX_PAYLOAD_BYTES)
        assertEquals(oversizedUrl, oversized.actionableHttpUrl)

        // >520-byte opaque non-HTTP token exposes copyable rawContent with null actionableHttpUrl
        val opaquePayload = "weilox-opaque-token:" + "x".repeat(MAX_QR_MATRIX_PAYLOAD_BYTES + 20)
        val classifiedOpaque = classifyQrPayload(opaquePayload) as QrRenderablePayload.OversizedContent
        assertNull(classifiedOpaque.actionableHttpUrl)
        assertEquals(opaquePayload, classifiedOpaque.rawContent)
    }

    @Test
    fun `purgeCookiesThenLoadLoginUrl waits for removeAllCookies callback and skips destroyed WebView`() {
        val events = mutableListOf<String>()
        var pendingCookieCallback: (() -> Unit)? = null

        purgeCookiesThenLoadLoginUrl(
            loginUrl = "https://auth.example.invalid/login",
            removeAllCookies = { cb ->
                events += "removeAllCookies:start"
                pendingCookieCallback = cb
            },
            flushCookies = { events += "flushCookies" },
            clearWebStorage = { events += "clearWebStorage" },
            isWebViewAlive = { true },
            onCookiesPurged = { events += "cookiesPurgedFlag" },
            loadUrl = { url -> events += "loadUrl:$url" },
        )

        // Before async callback completes, loadUrl MUST NOT have been called!
        assertEquals(listOf("clearWebStorage", "removeAllCookies:start"), events)
        assertNotNull(pendingCookieCallback)

        pendingCookieCallback?.invoke()
        assertEquals(
            listOf(
                "clearWebStorage",
                "removeAllCookies:start",
                "flushCookies",
                "cookiesPurgedFlag",
                "loadUrl:https://auth.example.invalid/login",
            ),
            events,
        )

        // Duplicate callback invocation is idempotent
        pendingCookieCallback?.invoke()
        assertEquals(5, events.size)

        // If WebView was disposed while removeAllCookies was in flight, loadUrl is skipped safely
        val disposedEvents = mutableListOf<String>()
        var disposedCb: (() -> Unit)? = null
        purgeCookiesThenLoadLoginUrl(
            loginUrl = "https://auth.example.invalid/login",
            removeAllCookies = { cb -> disposedCb = cb },
            flushCookies = { disposedEvents += "flush" },
            clearWebStorage = {},
            isWebViewAlive = { false },
            onCookiesPurged = { disposedEvents += "purged" },
            loadUrl = { disposedEvents += "loadUrl" },
        )
        disposedCb?.invoke()
        assertEquals(listOf("flush", "purged"), disposedEvents)
    }

    @Test
    fun `WebAuthAutoCaptureGate resets autoCaptured when loggedIn is false and re-captures on new cookies or navigation`() {
        val gate = WebAuthAutoCaptureGate()
        assertFalse(gate.autoCaptured)

        // 1. Pre-login landing page sets a guest cookie; auto-capture triggers once.
        assertTrue(
            gate.tryAcquireSubmit(
                manualTrigger = false,
                currentUrl = "https://auth.example.invalid/login",
                rawCookieHeader = "CSRF=guest1",
            ),
        )
        assertTrue(gate.autoCaptured)

        // 2. Plugin rejects guest cookie (authState.loggedIn == false) -> autoCaptured MUST reset to false!
        gate.onSubmitResolved(
            loggedIn = false,
            submittedUrl = "https://auth.example.invalid/login",
            submittedCookieHeader = "CSRF=guest1",
        )
        assertFalse(gate.autoCaptured)

        // 3. Spurious history update on the exact same URL & guest cookie does NOT spam-loop.
        assertFalse(
            gate.tryAcquireSubmit(
                manualTrigger = false,
                currentUrl = "https://auth.example.invalid/login",
                rawCookieHeader = "CSRF=guest1",
            ),
        )

        // 4. User signs in and receives authenticated cookie -> auto-capture fires immediately!
        assertTrue(
            gate.tryAcquireSubmit(
                manualTrigger = false,
                currentUrl = "https://auth.example.invalid/login",
                rawCookieHeader = "CSRF=guest1; MUSIC_U=authed_token",
            ),
        )
        assertTrue(gate.autoCaptured)

        // 5. Also verify server-side session upgrade where cookie string stays same but URL redirects to /home
        gate.onSubmitResolved(
            loggedIn = false,
            submittedUrl = "https://auth.example.invalid/step1",
            submittedCookieHeader = "JSESSIONID=fixed",
        )
        assertFalse(gate.autoCaptured)
        assertTrue(
            gate.tryAcquireSubmit(
                manualTrigger = false,
                currentUrl = "https://auth.example.invalid/home",
                rawCookieHeader = "JSESSIONID=fixed",
            ),
        )
    }

    @Test
    fun `PluginSourceViewModel removes dead updatePluginFromUrl while keeping checkPluginUpdateFromUrl`() {
        val methodNames = PluginSourceViewModel::class.java.declaredMethods.map { it.name }.toSet()
        assertFalse("Dead updatePluginFromUrl must be removed", "updatePluginFromUrl" in methodNames)
        assertTrue("checkPluginUpdateFromUrl must remain intact", "checkPluginUpdateFromUrl" in methodNames)
    }

    @Test
    fun `ServerManagement sub-page router and BackupManager v1-v5 split preserve full compatibility`() {
        // 1. Verify ServerManagementSubPage routing remains intact
        val pluginServer = ServerConfig(
            id = ServerId.forPlugin("demo-plugin"),
            name = "Demo Plugin",
            primaryUrl = "plugin://demo-plugin",
            username = "",
            kind = ServerKind.PLUGIN,
        )
        val installed = InstalledPlugin(
            pluginId = "demo-plugin",
            serverId = pluginServer.id,
            name = "Demo Plugin",
            version = "1.0.0",
            author = "Tester",
            description = null,
            srcUrl = null,
            kind = PluginKind.PRIMARY,
            enabled = true,
        )
        val resolvedPage = resolveServerManagementSubPage(
            showAddServer = false,
            editServerId = pluginServer.id.value,
            editPluginId = null,
            servers = listOf(pluginServer),
            installedPlugins = listOf(installed),
            hasPluginManager = true,
        )
        assertEquals(ServerManagementSubPage.PluginDetail("demo-plugin"), resolvedPage)

        // 2. Verify Backup v1 legacy JSON decoding via BackupArchiveCodec / BackupManager
        val legacyV1Json = """{"exportedAtEpochMs":1700000000000,"themeModeName":"DARK","wifiProfileKey":"raw:0","cellularProfileKey":"opus:128"}"""
        val decodedV1 = BackupManager.decode(legacyV1Json).getOrThrow()
        assertEquals(AmPlayerBackupPayload.LEGACY_V1_SCHEMA_VERSION, decodedV1.schemaVersion)
        assertTrue(BackupManager.prepareRestorePlan(decodedV1).serverEntries.isEmpty())

        // 3. Verify Backup v5 full round-trip across BackupArchiveCodec + BackupSectionMigrators
        val pinA = List(32) { "AA" }.joinToString(":")
        val v5Payload = AmPlayerBackupPayload(
            schemaVersion = AmPlayerBackupPayload.CURRENT_SCHEMA_VERSION,
            exportedAtEpochMs = 1_740_000_000_000L,
            themeModeName = "OLED_BLACK",
            wifiProfileKey = "raw:0",
            cellularProfileKey = "opus:160",
            servers = listOf(
                BackupServerProfile(
                    id = "srv-remote-1",
                    name = "NAS",
                    primaryUrl = "https://nas.example.invalid:4533",
                    username = "kevin",
                    authModeName = AuthMode.SUBSONIC_TOKEN_SALT.name,
                    isActive = true,
                    credential = "secret-token",
                    routeModeName = EndpointRouteMode.PREFER_PINNED.name,
                    preferredEndpointId = "ep-1",
                    endpoints = listOf(
                        BackupServerEndpoint(
                            id = "ep-1",
                            label = "LAN",
                            url = "https://nas.example.invalid:4533",
                            enabled = true,
                            allowInsecureHttp = false,
                            tlsModeName = EndpointTlsMode.PINNED_SHA256.name,
                            pinnedCertSha256 = pinA,
                            networkScopeName = EndpointNetworkScope.WIFI_OR_LAN.name,
                        ),
                    ),
                ),
            ),
            listeningProfiles = listOf(
                BackupListeningProfile(
                    serverId = "old-uuid",
                    serverName = "NAS",
                    serverKindName = ServerKind.SUBSONIC.name,
                    canonicalServerKey = BackupSectionMigrators.computeCanonicalServerKey(
                        kind = ServerKind.SUBSONIC,
                        primaryUrl = "https://nas.example.invalid:4533",
                        username = "kevin",
                    ),
                    events = listOf(
                        BackupListenEvent(
                            id = "ev-1",
                            songId = "song-42",
                            at = 1_739_999_000_000L,
                            heardMs = 180_000L,
                            outcome = DailyRecommendationListenEventEntity.COMPLETED,
                        ),
                    ),
                ),
            ),
            plugins = listOf(
                PluginBackupEntry(
                    pluginId = "demo-zip-plugin",
                    name = "Demo Zip",
                    srcUrl = "https://plugins.example.invalid/demo.zip",
                    version = "1.2.0",
                    enabled = true,
                    kind = PluginKind.PRIMARY,
                    localPackageBase64 = Base64.getEncoder().encodeToString(byteArrayOf(0x50, 0x4B, 0x03, 0x04)),
                ),
            ),
        )

        val wireJson = BackupArchiveCodec.encode(v5Payload)
        // Compact JSON must be selected when listening events are non-empty
        assertFalse(wireJson.contains("\n"))

        val streamDecoded = BackupManager.readFromStream(
            ByteArrayInputStream(wireJson.toByteArray(Charsets.UTF_8)),
        ).getOrThrow()
        assertEquals(v5Payload, streamDecoded)

        val restorePlan = BackupManager.prepareRestorePlan(streamDecoded)
        assertEquals(1, restorePlan.serverEntries.size)
        assertEquals(1, restorePlan.plugins.size)
        assertEquals(1, restorePlan.listeningProfiles.size)

        // Cross-device canonical key re-binds old-uuid listening profile to srv-remote-1
        val reboundId = BackupManager.resolveListeningProfileTargetServerId(
            profile = restorePlan.listeningProfiles.single(),
            targetServers = restorePlan.serverEntries.map { it.config },
        )
        assertEquals(ServerId("srv-remote-1"), reboundId)

        // Lossless v2 downgrade assessment strips v5-only plugin & listening fields cleanly
        val v2Assessment = BackupManager.assessV2Export(streamDecoded)
        assertTrue(v2Assessment is V2ExportAssessment.Lossless)
        val downgradedV2 = (v2Assessment as V2ExportAssessment.Lossless).payload
        assertEquals(AmPlayerBackupPayload.V2_SCHEMA_VERSION, downgradedV2.schemaVersion)
        assertTrue(downgradedV2.plugins.isEmpty())
        assertTrue(downgradedV2.listeningProfiles.isEmpty())
    }
}
