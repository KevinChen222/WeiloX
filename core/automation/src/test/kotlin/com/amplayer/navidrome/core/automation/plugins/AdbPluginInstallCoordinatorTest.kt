package com.amplayer.navidrome.core.automation.plugins

import com.amplayer.navidrome.core.automation.protocol.AutomationJson
import com.amplayer.navidrome.core.automation.session.AdbAutomationScope
import com.amplayer.navidrome.core.automation.session.AdbAutomationSessionManager
import com.amplayer.navidrome.core.automation.session.AdbPreAuthSessionController
import com.amplayer.navidrome.core.automation.session.AdbPreAuthStore
import com.amplayer.navidrome.core.automation.session.AutomationLifecycleGuard
import com.amplayer.navidrome.core.automation.session.MonotonicClock
import com.amplayer.navidrome.core.automation.session.PreAuthExpiryPreset
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.source.InstalledPlugin
import com.amplayer.navidrome.core.source.InstalledPluginPackage
import com.amplayer.navidrome.core.source.PluginAuthSpec
import com.amplayer.navidrome.core.source.PluginAuthState
import com.amplayer.navidrome.core.source.PluginBackupEntry
import com.amplayer.navidrome.core.source.PluginImportResult
import com.amplayer.navidrome.core.source.PluginInstallOptions
import com.amplayer.navidrome.core.source.PluginKind
import com.amplayer.navidrome.core.source.PluginManager
import com.amplayer.navidrome.core.source.PluginNetworkPolicy
import com.amplayer.navidrome.core.source.PluginPreviewInfo
import com.amplayer.navidrome.core.source.PluginQrPollResult
import com.amplayer.navidrome.core.source.PluginQrSession
import com.amplayer.navidrome.core.source.PluginRequestHeaderKind
import com.amplayer.navidrome.core.source.PluginRequestHeaderRule
import com.amplayer.navidrome.core.source.PluginSecurityTrigger
import com.amplayer.navidrome.core.source.PluginUserVariableSpec
import com.amplayer.navidrome.core.source.PluginWebAuthSpec
import com.amplayer.navidrome.core.source.SourceCapabilities
import java.io.File
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AdbPluginInstallCoordinatorTest {

    @get:Rule
    val tempFolder: TemporaryFolder = TemporaryFolder()

    private class FakeMonotonicClock(var nowMs: Long = 10_000L) : MonotonicClock {
        override fun elapsedRealtimeMillis(): Long = nowMs
    }

    private inner class FakePluginManager : PluginManager {
        private val _installed = MutableStateFlow<ImmutableList<InstalledPlugin>>(persistentListOf())
        override val installedPlugins: StateFlow<ImmutableList<InstalledPlugin>> = _installed.asStateFlow()
        private val _installedPackages = MutableStateFlow<ImmutableList<InstalledPluginPackage>>(persistentListOf())
        override val installedPackages: StateFlow<ImmutableList<InstalledPluginPackage>> = _installedPackages.asStateFlow()

        var previewCalls: Int = 0
        var confirmCalls: Int = 0
        var lastInstallOptions: PluginInstallOptions? = null
        var nextPreviewFactory: ((ByteArray) -> Result<PluginPreviewInfo>)? = null
        var nextConfirmFailure: Throwable? = null

        fun seedInstalled(plugin: InstalledPlugin) {
            val updated = _installed.value.filterNot { it.pluginId == plugin.pluginId } + plugin
            _installed.value = updated.toImmutableList()
        }

        override fun onActiveSourceSwitched(nextServerId: ServerId?) = Unit

        override suspend fun previewPluginFromSource(sourceCode: String, srcUrl: String?): Result<PluginPreviewInfo> =
            previewPluginFromBytes(sourceCode.toByteArray(Charsets.UTF_8), null, srcUrl)

        override suspend fun previewPluginFromBytes(
            bytes: ByteArray,
            fileName: String?,
            srcUrl: String?,
        ): Result<PluginPreviewInfo> {
            previewCalls += 1
            return nextPreviewFactory?.invoke(bytes)
                ?: Result.success(defaultPreview(sourceCode = bytes.toString(Charsets.UTF_8)))
        }

        override suspend fun previewPluginFromUrl(url: String): Result<PluginPreviewInfo> =
            Result.failure(UnsupportedOperationException("unused"))

        override suspend fun confirmInstallPlugin(preview: PluginPreviewInfo): Result<PluginImportResult> =
            confirmInstallPlugin(preview, PluginInstallOptions())

        override suspend fun confirmInstallPlugin(
            preview: PluginPreviewInfo,
            options: PluginInstallOptions,
        ): Result<PluginImportResult> {
            confirmCalls += 1
            lastInstallOptions = options
            nextConfirmFailure?.let { return Result.failure(it) }
            val existing = _installed.value.firstOrNull { it.pluginId == preview.pluginId }
            val existingPkg = _installedPackages.value.firstOrNull { it.packageId == preview.pluginId }
            val effectiveSrcUrl = if (options.preserveExistingSrcUrl && preview.srcUrl.isNullOrBlank()) {
                existing?.srcUrl ?: existingPkg?.srcUrl
            } else {
                preview.srcUrl
            }
            val pkg = InstalledPluginPackage(
                packageId = preview.pluginId,
                name = preview.name,
                author = preview.author,
                version = preview.version,
                srcUrl = effectiveSrcUrl,
                kind = preview.kind,
                supportsMultiInstance = preview.supportsMultiInstance,
                packageFormat = preview.packageFormat,
                packageFileCount = preview.packageFileCount,
                contentSha256 = preview.sha256Digest,
                capabilities = preview.capabilities,
                authSpec = preview.authSpec,
                networkPolicy = preview.networkPolicy,
            )
            _installedPackages.value = (_installedPackages.value.filterNot { it.packageId == pkg.packageId } + pkg).toImmutableList()
            val shouldAutoCreate = options.autoCreateInstance ?: !preview.supportsMultiInstance
            val installed = InstalledPlugin(
                pluginId = preview.pluginId,
                serverId = ServerId("plugin:${preview.pluginId}"),
                name = preview.name,
                author = preview.author,
                version = preview.version,
                srcUrl = effectiveSrcUrl,
                kind = preview.kind,
                enabled = if (preview.supportsMultiInstance && !shouldAutoCreate) false else (existing?.enabled ?: true),
                capabilities = preview.capabilities,
                declaredDomains = preview.declaredDomains,
                authSpec = preview.authSpec,
                networkPolicy = preview.networkPolicy,
                requestHeaders = preview.requestHeaders,
                packageFormat = preview.packageFormat,
                packageFileCount = preview.packageFileCount,
                contentSha256 = preview.sha256Digest,
                supportsMultiInstance = preview.supportsMultiInstance,
            )
            val createdInstance = !preview.supportsMultiInstance || shouldAutoCreate || existing != null
            if (createdInstance) {
                seedInstalled(installed)
            }
            return Result.success(
                PluginImportResult(
                    plugin = installed,
                    replacedExisting = existing != null || existingPkg != null,
                    warnings = preview.warnings,
                    installedPackage = pkg,
                    createdInstance = createdInstance,
                ),
            )
        }

        override suspend fun updatePluginFromUrl(pluginId: String): Result<PluginImportResult> =
            Result.failure(UnsupportedOperationException("unused"))

        override suspend fun setPluginEnabled(pluginId: String, enabled: Boolean): Result<Unit> = Result.success(Unit)
        override suspend fun uninstallPlugin(pluginId: String): Result<Unit> = Result.success(Unit)
        override suspend fun attachEnhancer(primaryPluginId: String, enhancerPluginId: String?): Result<Unit> =
            Result.success(Unit)
        override suspend fun getUserVariables(pluginId: String): Map<String, String> = emptyMap()
        override suspend fun saveUserVariables(pluginId: String, values: Map<String, String>): Result<PluginAuthState> =
            Result.success(PluginAuthState())
        override suspend fun startQrLogin(pluginId: String): Result<PluginQrSession> =
            Result.failure(UnsupportedOperationException("unused"))
        override suspend fun pollQrLogin(pluginId: String, key: String): Result<PluginQrPollResult> =
            Result.failure(UnsupportedOperationException("unused"))
        override suspend fun submitWebAuthCookies(
            pluginId: String,
            cookiesByDomain: Map<String, Map<String, String>>,
            rawCookieHeader: String?,
        ): Result<PluginAuthState> = Result.success(PluginAuthState())
        override suspend fun refreshAuthStatus(pluginId: String): Result<PluginAuthState> =
            Result.success(PluginAuthState())
        override suspend fun logoutPlugin(pluginId: String): Result<PluginAuthState> = Result.success(PluginAuthState())
        override suspend fun exportBackupManifest(includeLocalScripts: Boolean): List<PluginBackupEntry> = emptyList()
        override suspend fun restoreBackupManifest(entries: List<PluginBackupEntry>): Result<Int> = Result.success(0)
    }

    private inner class Fixture(
        val storeFile: File = File(tempFolder.root, AdbPreAuthStore.FILE_NAME),
        val pluginManager: FakePluginManager = FakePluginManager(),
        var wallMs: Long = 1_000_000L,
        confirmationTimeoutMs: Long = AdbPluginInstallCoordinator.DEFAULT_CONFIRMATION_TIMEOUT_MS,
        resultTtlMs: Long = AdbPluginInstallCoordinator.DEFAULT_RESULT_TTL_MS,
    ) {
        val monoClock = FakeMonotonicClock()
        val preAuthStore = AdbPreAuthStore(storageFile = storeFile, wallClockMs = { wallMs })
        val sessionManager = AdbAutomationSessionManager(monoClock)
        val lifecycleGuard = AutomationLifecycleGuard(sessionManager, monoClock)
        val preAuthController = AdbPreAuthSessionController.createForTesting(
            preAuthStore = preAuthStore,
            sessionManager = sessionManager,
            lifecycleGuard = lifecycleGuard,
            wallClockMs = { wallMs },
        )
        val coordinator = AdbPluginInstallCoordinator.createForTesting(
            pluginManager = pluginManager,
            sessionManager = sessionManager,
            preAuthSessionController = preAuthController,
            lifecycleGuard = lifecycleGuard,
            clock = monoClock,
            confirmationTimeoutMs = confirmationTimeoutMs,
            resultTtlMs = resultTtlMs,
        )

        fun setForegroundUnlocked() {
            lifecycleGuard.onForegroundChanged(true)
            lifecycleGuard.onWindowFocusChanged(true)
            lifecycleGuard.onKeyguardLockedChanged(false)
            lifecycleGuard.onInteractiveChanged(true)
        }

        fun startPluginSession(
            scopes: Set<AdbAutomationScope> = setOf(AdbAutomationScope.PLUGIN_INSTALL),
            ttlMs: Long = 30L * 60_000L,
        ) {
            sessionManager.startSession(scopes = scopes, ttlMs = ttlMs)
        }
    }

    @Test
    fun `previewOnly validates metadata without mutating installed plugins`() = runTest {
        val fx = Fixture()
        fx.setForegroundUnlocked()
        fx.startPluginSession()
        fx.pluginManager.nextPreviewFactory = {
            Result.success(
                defaultPreview(
                    version = "1.2.0",
                    sha256 = "sha-preview-1",
                    warnings = persistentListOf("Unsigned local dev script"),
                ),
            )
        }

        val result = fx.coordinator.ingestUploadedBytes(
            requestId = "prev-1",
            bytes = "module.exports = {};".toByteArray(),
            previewOnly = true,
        )

        assertTrue(result.ok)
        assertEquals(AdbPluginInstallStatus.VALIDATED, result.status)
        assertEquals("demo.plugin", result.pluginId)
        assertEquals("1.2.0", result.version)
        assertEquals("sha-preview-1", result.contentSha256)
        assertEquals(listOf("Unsigned local dev script"), result.warnings)
        assertEquals(0, fx.pluginManager.confirmCalls)
        assertTrue(fx.pluginManager.installedPlugins.value.isEmpty())
        assertNull(fx.coordinator.pendingConfirmation.value)
    }

    @Test
    fun `new plugin requires user confirmation then installs with preserveExistingSrcUrl`() = runTest {
        val fx = Fixture()
        fx.setForegroundUnlocked()
        fx.startPluginSession()
        fx.pluginManager.nextPreviewFactory = {
            Result.success(defaultPreview(version = "1.0.0", sha256 = "sha-v1"))
        }

        val initial = fx.coordinator.ingestUploadedBytes(
            requestId = "inst-1",
            bytes = "module.exports = { v: 1 };".toByteArray(),
            previewOnly = false,
        )
        assertFalse(initial.ok)
        assertEquals(AdbPluginInstallStatus.CONFIRMATION_REQUIRED, initial.status)
        assertEquals(AdbPluginInstallErrorCodes.HINT_AWAITING_USER_CONFIRMATION, initial.hint)
        assertNotNull(fx.coordinator.pendingConfirmation.value)
        assertTrue("inst-1" in fx.lifecycleGuard.state.value.awaitingUserConfirmationRequestIds)

        val finalResult = fx.coordinator.submitConfirmationDecision(
            requestId = "inst-1",
            decision = PluginInstallConfirmationDecision.INSTALL_ONCE,
        )
        assertTrue(finalResult.ok)
        assertEquals(AdbPluginInstallStatus.INSTALLED, finalResult.status)
        assertEquals(true, finalResult.contentChanged)
        assertEquals("sha-v1", finalResult.contentSha256)
        assertEquals(true, finalResult.enabled)
        assertEquals(PluginInstallOptions(preserveExistingSrcUrl = true), fx.pluginManager.lastInstallOptions)
        assertNull(fx.coordinator.pendingConfirmation.value)
        assertFalse("inst-1" in fx.lifecycleGuard.state.value.awaitingUserConfirmationRequestIds)
    }

    @Test
    fun `session allowlist auto-updates without reconfirmation and unchanged content short-circuits`() = runTest {
        val fx = Fixture()
        fx.setForegroundUnlocked()
        fx.startPluginSession()

        fx.pluginManager.nextPreviewFactory = { Result.success(defaultPreview(version = "1.0.0", sha256 = "sha-v1")) }
        fx.coordinator.ingestUploadedBytes("req-1", "v1".toByteArray(), previewOnly = false)
        val installed = fx.coordinator.submitConfirmationDecision(
            "req-1",
            PluginInstallConfirmationDecision.ALLOW_UPDATES_FOR_SESSION,
        )
        assertEquals(AdbPluginInstallStatus.INSTALLED, installed.status)
        assertEquals(1, fx.pluginManager.confirmCalls)

        // Identical sha256 short-circuits with zero reinstall.
        val unchanged = fx.coordinator.ingestUploadedBytes("req-2", "v1".toByteArray(), previewOnly = false)
        assertTrue(unchanged.ok)
        assertEquals(AdbPluginInstallStatus.UNCHANGED, unchanged.status)
        assertEquals(false, unchanged.contentChanged)
        assertEquals(1, fx.pluginManager.confirmCalls)

        // New sha256 with no security delta auto-commits immediately.
        fx.pluginManager.nextPreviewFactory = { Result.success(defaultPreview(version = "1.1.0", sha256 = "sha-v2")) }
        val updated = fx.coordinator.ingestUploadedBytes("req-3", "v2".toByteArray(), previewOnly = false)
        assertTrue(updated.ok)
        assertEquals(AdbPluginInstallStatus.UPDATED, updated.status)
        assertEquals("1.0.0", updated.previousVersion)
        assertEquals("1.1.0", updated.version)
        assertEquals(true, updated.contentChanged)
        assertEquals(2, fx.pluginManager.confirmCalls)
        assertNull(fx.coordinator.pendingConfirmation.value)
    }

    @Test
    fun `persistent pre-auth plugin allowlist survives simulated app restart`() = runTest {
        val storeFile = File(tempFolder.root, "restart_preauth.json")
        val fx1 = Fixture(storeFile = storeFile)
        fx1.setForegroundUnlocked()
        fx1.preAuthStore.setExpiryPreset(PreAuthExpiryPreset.SEVEN_DAYS)
        fx1.preAuthStore.setAllowedScopes(setOf(AdbAutomationScope.PLUGIN_INSTALL))
        fx1.preAuthStore.setEnabled(true)
        fx1.startPluginSession()

        fx1.pluginManager.nextPreviewFactory = { Result.success(defaultPreview(version = "1.0.0", sha256 = "sha-r1")) }
        fx1.coordinator.ingestUploadedBytes("r-1", "v1".toByteArray(), previewOnly = false)
        assertEquals(true, fx1.coordinator.pendingConfirmation.value?.canPersistAutoUpdate)
        val firstInstall = fx1.coordinator.submitConfirmationDecision(
            "r-1",
            PluginInstallConfirmationDecision.ALLOW_UPDATES_PERSISTENT_PREAUTH,
        )
        assertEquals(AdbPluginInstallStatus.INSTALLED, firstInstall.status)

        // Simulate cold process restart: new store loaded from disk, new session manager, new controller & coordinator.
        val fx2 = Fixture(storeFile = storeFile, pluginManager = fx1.pluginManager, wallMs = fx1.wallMs + 5_000L)
        fx2.setForegroundUnlocked()
        fx2.preAuthController.startSessionViaAdb()

        fx2.pluginManager.nextPreviewFactory = { Result.success(defaultPreview(version = "1.0.1", sha256 = "sha-r2")) }
        val autoUpdated = fx2.coordinator.ingestUploadedBytes("r-2", "v2".toByteArray(), previewOnly = false)
        assertTrue(autoUpdated.ok)
        assertEquals(AdbPluginInstallStatus.UPDATED, autoUpdated.status)
        assertEquals("1.0.1", autoUpdated.version)
        assertNull(fx2.coordinator.pendingConfirmation.value)
    }

    @Test
    fun `all five security delta triggers force reconfirmation even when allowlisted`() = runTest {
        data class TriggerCase(
            val label: String,
            val expectedTrigger: PluginSecurityTrigger,
            val existing: InstalledPlugin,
            val incoming: PluginPreviewInfo,
        )

        val baseExisting = InstalledPlugin(
            pluginId = "demo.plugin",
            serverId = ServerId("plugin:demo.plugin"),
            name = "Demo",
            version = "2.0.0",
            declaredDomains = persistentListOf("api.example.com"),
            networkPolicy = PluginNetworkPolicy(allowedHosts = listOf("api.example.com"), allowPrivateNetwork = false),
            contentSha256 = "sha-base",
        )
        val cases = listOf(
            TriggerCase(
                label = "network",
                expectedTrigger = PluginSecurityTrigger.NETWORK_SCOPE_EXPANDED,
                existing = baseExisting,
                incoming = defaultPreview(
                    version = "2.0.1",
                    sha256 = "sha-net",
                    declaredDomains = persistentListOf("api.example.com", "evil.example.net"),
                    networkPolicy = PluginNetworkPolicy(allowedHosts = listOf("api.example.com", "evil.example.net")),
                ),
            ),
            TriggerCase(
                label = "capability",
                expectedTrigger = PluginSecurityTrigger.SENSITIVE_CAPABILITY_OR_HEADERS_ADDED,
                existing = baseExisting,
                incoming = defaultPreview(
                    version = "2.0.1",
                    sha256 = "sha-cap",
                    requestHeaders = listOf(
                        PluginRequestHeaderRule(
                            hosts = listOf("api.example.com"),
                            kinds = setOf(PluginRequestHeaderKind.AUDIO),
                            headers = mapOf("X-Custom" to "1"),
                        ),
                    ),
                ),
            ),
            TriggerCase(
                label = "auth",
                expectedTrigger = PluginSecurityTrigger.AUTH_METHOD_CHANGED,
                existing = baseExisting,
                incoming = defaultPreview(
                    version = "2.0.1",
                    sha256 = "sha-auth",
                    authSpec = PluginAuthSpec(
                        webAuth = PluginWebAuthSpec(loginUrl = "https://api.example.com/login"),
                    ),
                ),
            ),
            TriggerCase(
                label = "downgrade",
                expectedTrigger = PluginSecurityTrigger.VERSION_DOWNGRADE,
                existing = baseExisting,
                incoming = defaultPreview(version = "1.9.0", sha256 = "sha-down"),
            ),
            TriggerCase(
                label = "source",
                expectedTrigger = PluginSecurityTrigger.SOURCE_CONFLICT,
                existing = baseExisting.copy(srcUrl = "https://official.example.com/demo.zip"),
                incoming = defaultPreview(version = "2.0.1", sha256 = "sha-src", srcUrl = null),
            ),
        )

        for (case in cases) {
            val fx = Fixture(storeFile = File(tempFolder.root, "preauth_${case.label}.json"))
            fx.setForegroundUnlocked()
            fx.preAuthStore.setEnabled(true)
            fx.preAuthStore.addAllowedPluginId("demo.plugin")
            fx.startPluginSession()
            fx.sessionManager.setPluginDevAutoUpdateAllowed("demo.plugin", true)
            fx.pluginManager.seedInstalled(case.existing)
            fx.pluginManager.nextPreviewFactory = { Result.success(case.incoming) }

            val res = fx.coordinator.ingestUploadedBytes("trig-${case.label}", "js".toByteArray(), previewOnly = false)
            assertEquals("Trigger ${case.label} must require confirmation", AdbPluginInstallStatus.CONFIRMATION_REQUIRED, res.status)
            assertEquals(true, res.securityDelta?.requiresReconfirmation)
            assertTrue(
                "Expected ${case.expectedTrigger.toWireName()} in ${res.securityDelta?.triggers}",
                case.expectedTrigger.toWireName() in res.securityDelta?.triggers.orEmpty(),
            )
            assertEquals("Trigger ${case.label} must not auto-install", 0, fx.pluginManager.confirmCalls)
        }
    }

    @Test
    fun `rejected_by_user cancels install and clears awaitingUserConfirmation`() = runTest {
        val fx = Fixture()
        fx.setForegroundUnlocked()
        fx.startPluginSession()
        fx.pluginManager.nextPreviewFactory = { Result.success(defaultPreview(sha256 = "sha-rej")) }

        fx.coordinator.ingestUploadedBytes("rej-1", "js".toByteArray(), previewOnly = false)
        assertTrue("rej-1" in fx.lifecycleGuard.state.value.awaitingUserConfirmationRequestIds)

        val rejected = fx.coordinator.submitConfirmationDecision("rej-1", PluginInstallConfirmationDecision.REJECT)
        assertFalse(rejected.ok)
        assertEquals(AdbPluginInstallStatus.REJECTED_BY_USER, rejected.status)
        assertEquals(AdbPluginInstallErrorCodes.REJECTED_BY_USER, rejected.errorCode)
        assertEquals(0, fx.pluginManager.confirmCalls)
        assertNull(fx.coordinator.pendingConfirmation.value)
        assertFalse("rej-1" in fx.lifecycleGuard.state.value.awaitingUserConfirmationRequestIds)
    }

    @Test
    fun `backgrounded app returns confirmation_required without cancelling dialog and touch preserves confirmation`() = runTest {
        val fx = Fixture()
        fx.lifecycleGuard.onForegroundChanged(false)
        fx.startPluginSession()
        fx.pluginManager.nextPreviewFactory = { Result.success(defaultPreview(sha256 = "sha-bg")) }

        fx.coordinator.ingestUploadedBytes("bg-1", "js".toByteArray(), previewOnly = false)
        val waitingJson = fx.coordinator.awaitResultJson("bg-1", timeoutMs = 50L)
        val waiting = AutomationJson.decodeFromString<AdbPluginInstallResult>(waitingJson)
        assertFalse(waiting.ok)
        assertEquals(AdbPluginInstallStatus.CONFIRMATION_REQUIRED, waiting.status)
        assertEquals(AdbPluginInstallErrorCodes.HINT_APP_NOT_IN_FOREGROUND, waiting.hint)
        assertNotNull(fx.coordinator.pendingConfirmation.value)

        // User brings app to foreground and taps the dialog: touch guard must NOT cancel pending confirmation.
        fx.setForegroundUnlocked()
        fx.lifecycleGuard.onUserTouchDown()
        assertTrue("bg-1" in fx.lifecycleGuard.state.value.awaitingUserConfirmationRequestIds)
        assertNotNull(fx.coordinator.pendingConfirmation.value)

        fx.coordinator.submitConfirmationDecision("bg-1", PluginInstallConfirmationDecision.INSTALL_ONCE)
        val finalJson = fx.coordinator.awaitResultJson("bg-1", timeoutMs = 50L)
        val finalResult = AutomationJson.decodeFromString<AdbPluginInstallResult>(finalJson)
        assertTrue(finalResult.ok)
        assertEquals(AdbPluginInstallStatus.INSTALLED, finalResult.status)
    }

    @Test
    fun `enforces request_id_conflict session_inactive scope_denied invalid_request_id ttl and payload caps`() = runTest {
        val fx = Fixture()
        fx.setForegroundUnlocked()

        // Inactive session.
        val inactive = fx.coordinator.ingestUploadedBytes("id-1", "js".toByteArray(), previewOnly = true)
        assertEquals(AdbPluginInstallErrorCodes.SESSION_INACTIVE, inactive.errorCode)

        // Missing PLUGIN_INSTALL scope.
        fx.startPluginSession(scopes = setOf(AdbAutomationScope.DIAGNOSTICS))
        val denied = fx.coordinator.ingestUploadedBytes("id-1", "js".toByteArray(), previewOnly = true)
        assertEquals(AdbPluginInstallErrorCodes.SCOPE_DENIED, denied.errorCode)

        // Grant scope.
        fx.startPluginSession()

        // Invalid requestId.
        val badId = fx.coordinator.ingestUploadedBytes("../evil", "js".toByteArray(), previewOnly = true)
        assertEquals(AdbPluginInstallErrorCodes.INVALID_REQUEST_ID, badId.errorCode)

        // Empty payload & oversized .js (> 2 MiB) & oversized .zip (> 4.25 MiB).
        val empty = fx.coordinator.ingestUploadedBytes("cap-empty", ByteArray(0), previewOnly = true)
        assertEquals(AdbPluginInstallErrorCodes.PAYLOAD_EMPTY, empty.errorCode)

        val bigJs = fx.coordinator.ingestUploadedBytes(
            "cap-js",
            ByteArray(AdbPluginInstallCoordinator.MAX_SINGLE_JS_BYTES + 1) { 'a'.code.toByte() },
            previewOnly = true,
        )
        assertEquals(AdbPluginInstallErrorCodes.PAYLOAD_TOO_LARGE, bigJs.errorCode)

        val bigZipBytes = ByteArray(AdbPluginInstallCoordinator.MAX_ZIP_BYTES + 1).apply {
            this[0] = 0x50
            this[1] = 0x4B
            this[2] = 0x03
            this[3] = 0x04
        }
        val bigZip = fx.coordinator.ingestUploadedBytes("cap-zip", bigZipBytes, previewOnly = true)
        assertEquals(AdbPluginInstallErrorCodes.PAYLOAD_TOO_LARGE, bigZip.errorCode)
        assertEquals(0, fx.pluginManager.previewCalls)

        // Duplicate requestId conflict.
        val first = fx.coordinator.ingestUploadedBytes("dup-1", "js".toByteArray(), previewOnly = true)
        assertEquals(AdbPluginInstallStatus.VALIDATED, first.status)
        val duplicate = fx.coordinator.ingestUploadedBytes("dup-1", "js2".toByteArray(), previewOnly = true)
        assertEquals(AdbPluginInstallErrorCodes.REQUEST_ID_CONFLICT, duplicate.errorCode)

        // 15-min TTL expiration.
        fx.monoClock.nowMs += AdbPluginInstallCoordinator.DEFAULT_RESULT_TTL_MS + 1L
        val expired = fx.coordinator.awaitResult("dup-1", timeoutMs = 50L)
        assertEquals(AdbPluginInstallStatus.REQUEST_EXPIRED, expired.status)
        assertEquals(AdbPluginInstallErrorCodes.REQUEST_EXPIRED, expired.errorCode)
    }

    @Test
    fun `awaitResultJson waits for in-flight pipe upload barrier and leaks zero secrets or script source`() = runTest {
        val fx = Fixture()
        fx.setForegroundUnlocked()
        fx.startPluginSession()

        val secretSource = "const SUPER_SECRET_SOURCE_TOKEN = 'sk-live-999999'; module.exports = {};"
        val secretHeader = "Bearer top-secret-bearer-88888"
        val secretVarKey = "my_secret_cookie_key"
        fx.pluginManager.nextPreviewFactory = {
            Result.success(
                defaultPreview(
                    sourceCode = secretSource,
                    sha256 = "sha-redact",
                    requestHeaders = listOf(
                        PluginRequestHeaderRule(
                            hosts = listOf("api.example.com"),
                            kinds = setOf(PluginRequestHeaderKind.AUDIO),
                            headers = mapOf("Authorization" to secretHeader),
                        ),
                    ),
                    authSpec = PluginAuthSpec(
                        userVariables = persistentListOf(
                            PluginUserVariableSpec(key = secretVarKey, name = "Cookie", secret = true),
                        ),
                    ),
                    warnings = persistentListOf("Cookie=abc123 leaked warning"),
                ),
            )
        }

        val registration = fx.coordinator.registerIncomingTransfer("pipe-1", previewOnly = true)
        assertTrue(registration is PluginTransferRegistration.Accepted)

        val readerDeferred = async {
            fx.coordinator.awaitResultJson("pipe-1", timeoutMs = 5_000L)
        }
        delay(25L)
        fx.coordinator.ingestUploadedBytes("pipe-1", secretSource.toByteArray(), previewOnly = true)

        val json = readerDeferred.await()
        val parsed = AutomationJson.decodeFromString<AdbPluginInstallResult>(json)
        assertTrue(parsed.ok)
        assertEquals(AdbPluginInstallStatus.VALIDATED, parsed.status)
        assertFalse(json.contains("SUPER_SECRET_SOURCE_TOKEN"))
        assertFalse(json.contains("sk-live-999999"))
        assertFalse(json.contains("top-secret-bearer-88888"))
        assertFalse(json.contains(secretVarKey))
        assertFalse(json.contains("abc123"))
    }

    @Test
    fun `confirmation timeout clears awaitingUserConfirmation and transitions to request_expired`() = runTest {
        val fx = Fixture(confirmationTimeoutMs = 1_000L)
        fx.setForegroundUnlocked()
        fx.startPluginSession()
        fx.pluginManager.nextPreviewFactory = { Result.success(defaultPreview(sha256 = "sha-exp")) }

        fx.coordinator.ingestUploadedBytes("exp-1", "js".toByteArray(), previewOnly = false)
        assertTrue("exp-1" in fx.lifecycleGuard.state.value.awaitingUserConfirmationRequestIds)
        assertNotNull(fx.coordinator.pendingConfirmation.value)

        fx.monoClock.nowMs += 1_001L
        val result = fx.coordinator.awaitResult("exp-1", timeoutMs = 50L)
        assertEquals(AdbPluginInstallStatus.REQUEST_EXPIRED, result.status)
        assertEquals(AdbPluginInstallErrorCodes.REQUEST_EXPIRED, result.errorCode)
        assertNull(fx.coordinator.pendingConfirmation.value)
        assertFalse("exp-1" in fx.lifecycleGuard.state.value.awaitingUserConfirmationRequestIds)
    }

    @Test
    fun `multi-instance package installs without spawning blank ghost slot and reports packageId`() = runTest {
        val fx = Fixture()
        fx.setForegroundUnlocked()
        fx.startPluginSession()
        fx.pluginManager.nextPreviewFactory = {
            Result.success(
                defaultPreview(
                    pluginId = "weilox.navidrome",
                    name = "Navidrome",
                    version = "1.0.0",
                    sha256 = "sha-nav-1",
                    supportsMultiInstance = true,
                ),
            )
        }

        val pending = fx.coordinator.ingestUploadedBytes("mi-1", "zip".toByteArray(), previewOnly = false)
        assertEquals(AdbPluginInstallStatus.CONFIRMATION_REQUIRED, pending.status)
        assertEquals("weilox.navidrome", pending.packageId)
        assertEquals(true, pending.supportsMultiInstance)

        val installed = fx.coordinator.submitConfirmationDecision("mi-1", PluginInstallConfirmationDecision.INSTALL_ONCE)
        assertTrue(installed.ok)
        assertEquals(AdbPluginInstallStatus.INSTALLED, installed.status)
        assertEquals("weilox.navidrome", installed.packageId)
        assertEquals(true, installed.supportsMultiInstance)
        assertNull(installed.enabled)
        assertEquals(
            PluginInstallOptions(preserveExistingSrcUrl = true, autoCreateInstance = false),
            fx.pluginManager.lastInstallOptions,
        )
        assertTrue(fx.pluginManager.installedPlugins.value.isEmpty())
        assertEquals(1, fx.pluginManager.installedPackages.value.size)

        // Re-uploading the identical multi-instance package short-circuits as UNCHANGED.
        val unchanged = fx.coordinator.ingestUploadedBytes("mi-2", "zip".toByteArray(), previewOnly = false)
        assertTrue(unchanged.ok)
        assertEquals(AdbPluginInstallStatus.UNCHANGED, unchanged.status)
        assertEquals("weilox.navidrome", unchanged.packageId)
        assertEquals(true, unchanged.supportsMultiInstance)
        assertEquals(1, fx.pluginManager.confirmCalls)
    }

    @Test
    fun `concurrent hot-install poll returns non-terminal pending during upload and staging instead of failed`() = runTest {
        val fx = Fixture()
        fx.setForegroundUnlocked()
        fx.startPluginSession()
        val previewGate = kotlinx.coroutines.CompletableDeferred<Unit>()
        fx.pluginManager.nextPreviewFactory = {
            // Simulate in-flight staging/parsing delay before confirmation is enqueued.
            Result.success(defaultPreview(version = "2.0.0", sha256 = "sha-race-1"))
        }

        // Step 1: openFile("w") registers request before returning write FD.
        val registration = fx.coordinator.registerIncomingTransfer("race-1", previewOnly = false)
        assertTrue(registration is PluginTransferRegistration.Accepted)

        // Immediate poll with waitMs=0 and short wait must return non-terminal PENDING, never FAILED/REQUEST_NOT_FOUND.
        val immediate = fx.coordinator.awaitResult("race-1", timeoutMs = 0L)
        assertFalse(immediate.ok)
        assertEquals(AdbPluginInstallStatus.PENDING, immediate.status)
        assertFalse(immediate.status.isTerminal)
        assertNull(immediate.errorCode)
        assertEquals(AdbPluginInstallErrorCodes.HINT_UPLOAD_IN_PROGRESS, immediate.hint)
        assertEquals(true, immediate.isForeground)
        assertTrue((immediate.remainingTtlMs ?: 0L) > 0L)

        val shortWait = fx.coordinator.awaitResult("race-1", timeoutMs = 20L)
        assertEquals(AdbPluginInstallStatus.PENDING, shortWait.status)
        assertNull(shortWait.errorCode)

        // Step 2: Concurrent awaitResult unblocks as soon as ingestion completes into confirmation_required.
        val longWaiter = async { fx.coordinator.awaitResult("race-1", timeoutMs = 5_000L) }
        delay(20L)
        val ingestOutcome = fx.coordinator.ingestUploadedBytes("race-1", "module.exports = {};".toByteArray(), previewOnly = false)
        assertEquals(AdbPluginInstallStatus.CONFIRMATION_REQUIRED, ingestOutcome.status)
        previewGate.complete(Unit)

        // Step 3: waitMs=0 returns confirmation_required immediately with securityDelta, remainingTtlMs, isForeground.
        val nonBlockingConfirm = fx.coordinator.awaitResult("race-1", timeoutMs = 0L)
        assertFalse(nonBlockingConfirm.ok)
        assertEquals(AdbPluginInstallStatus.CONFIRMATION_REQUIRED, nonBlockingConfirm.status)
        assertNotNull(nonBlockingConfirm.securityDelta)
        assertEquals(true, nonBlockingConfirm.isForeground)
        assertTrue((nonBlockingConfirm.remainingTtlMs ?: 0L) > 0L)
        assertNotNull(fx.coordinator.pendingConfirmation.value)

        // User approves -> concurrent longWaiter immediately receives terminal INSTALLED.
        val committed = fx.coordinator.submitConfirmationDecision("race-1", PluginInstallConfirmationDecision.INSTALL_ONCE)
        assertTrue(committed.ok)
        assertEquals(AdbPluginInstallStatus.INSTALLED, committed.status)
        val waited = longWaiter.await()
        assertTrue(waited.ok)
        assertEquals(AdbPluginInstallStatus.INSTALLED, waited.status)
    }

    @Test
    fun `waitMs=0 works for preview flow and background confirmation_required metadata`() = runTest {
        val fx = Fixture(confirmationTimeoutMs = 60_000L)
        fx.lifecycleGuard.onForegroundChanged(false)
        fx.startPluginSession()
        fx.pluginManager.nextPreviewFactory = {
            Result.success(defaultPreview(version = "3.0.0", sha256 = "sha-wait0"))
        }

        // Preview flow: pending while uploading, validated once finished with waitMs=0.
        assertTrue(fx.coordinator.registerIncomingTransfer("prev-wait0", previewOnly = true) is PluginTransferRegistration.Accepted)
        val pendingPreview = fx.coordinator.awaitResult("prev-wait0", timeoutMs = 0L)
        assertEquals(AdbPluginInstallStatus.PENDING, pendingPreview.status)
        assertEquals(false, pendingPreview.isForeground)

        fx.coordinator.ingestUploadedBytes("prev-wait0", "module.exports = {};".toByteArray(), previewOnly = true)
        val validatedPreview = fx.coordinator.awaitResult("prev-wait0", timeoutMs = 0L)
        assertTrue(validatedPreview.ok)
        assertEquals(AdbPluginInstallStatus.VALIDATED, validatedPreview.status)

        // Install flow while backgrounded: waitMs=0 returns confirmation_required immediately with isForeground=false and remainingTtlMs.
        fx.coordinator.ingestUploadedBytes("inst-bg-wait0", "module.exports = {};".toByteArray(), previewOnly = false)
        fx.monoClock.nowMs += 10_000L
        val poll = fx.coordinator.awaitResult("inst-bg-wait0", timeoutMs = 0L)
        assertEquals(AdbPluginInstallStatus.CONFIRMATION_REQUIRED, poll.status)
        assertEquals(false, poll.isForeground)
        assertEquals(50_000L, poll.remainingTtlMs)
        assertEquals(AdbPluginInstallErrorCodes.HINT_APP_NOT_IN_FOREGROUND, poll.hint)
        assertNotNull(poll.securityDelta)
    }

    @Test
    fun `listPending returns active uploads and confirmations with strict redaction and scope gating`() = runTest {
        val fx = Fixture(confirmationTimeoutMs = 90_000L)
        fx.setForegroundUnlocked()

        // Inactive session denied.
        val inactive = fx.coordinator.listPending()
        assertFalse(inactive.ok)
        assertEquals(AdbPluginInstallErrorCodes.SESSION_INACTIVE, inactive.errorCode)

        // Missing PLUGIN_INSTALL scope denied.
        fx.startPluginSession(scopes = setOf(AdbAutomationScope.UI_READ_NAV))
        val denied = fx.coordinator.listPending()
        assertFalse(denied.ok)
        assertEquals(AdbPluginInstallErrorCodes.SCOPE_DENIED, denied.errorCode)

        // Grant PLUGIN_INSTALL.
        fx.startPluginSession()
        val secretSource = "const SECRET_TOKEN = 'sk-pending-secret-999';"
        fx.pluginManager.nextPreviewFactory = {
            Result.success(
                defaultPreview(
                    pluginId = "demo.pending",
                    name = "Pending Demo",
                    version = "1.5.0",
                    sha256 = "sha-pend-1",
                    sourceCode = secretSource,
                    warnings = persistentListOf("Authorization: Bearer secret-pending-bearer-777"),
                ),
            )
        }

        // One confirmation_required + one in-flight pending upload + one completed preview.
        fx.coordinator.ingestUploadedBytes("pend-confirm", secretSource.toByteArray(), previewOnly = false)
        assertTrue(fx.coordinator.registerIncomingTransfer("pend-upload", previewOnly = false) is PluginTransferRegistration.Accepted)
        fx.coordinator.ingestUploadedBytes("pend-done", "js".toByteArray(), previewOnly = true)

        val json = fx.coordinator.listPendingJson()
        val parsed = AutomationJson.decodeFromString<AdbPendingPluginInstallsResponse>(json)
        assertTrue(parsed.ok)
        assertTrue(parsed.isForeground)
        assertEquals(2, parsed.totalCount)
        assertEquals(listOf("pend-confirm", "pend-upload"), parsed.items.map { it.requestId })

        val confirmItem = parsed.items[0]
        assertEquals(AdbPluginInstallStatus.CONFIRMATION_REQUIRED, confirmItem.status)
        assertEquals("demo.pending", confirmItem.pluginId)
        assertNotNull(confirmItem.securityDelta)
        assertEquals(90_000L, confirmItem.remainingTtlMs)
        assertTrue(confirmItem.isForeground)

        val uploadItem = parsed.items[1]
        assertEquals(AdbPluginInstallStatus.PENDING, uploadItem.status)
        assertEquals(AdbPluginInstallErrorCodes.HINT_UPLOAD_IN_PROGRESS, uploadItem.hint)
        assertTrue(uploadItem.remainingTtlMs > 0L)

        // Zero secret/source leakage in serialized pending list.
        assertFalse(json.contains("sk-pending-secret-999"))
        assertFalse(json.contains("secret-pending-bearer-777"))

        // Advancing clock past confirmation TTL expires confirmItem cleanly.
        fx.monoClock.nowMs += 90_001L
        val afterExpiry = fx.coordinator.listPending()
        assertEquals(listOf("pend-upload"), afterExpiry.items.map { it.requestId })
    }

    private fun defaultPreview(
        pluginId: String = "demo.plugin",
        name: String = "Demo Plugin",
        version: String = "1.0.0",
        sha256: String = "sha-default",
        srcUrl: String? = null,
        kind: PluginKind = PluginKind.PRIMARY,
        sourceCode: String = "module.exports = {};",
        capabilities: SourceCapabilities = SourceCapabilities.PLUGIN_DEFAULT,
        declaredDomains: ImmutableList<String> = persistentListOf("api.example.com"),
        networkPolicy: PluginNetworkPolicy = PluginNetworkPolicy(allowedHosts = listOf("api.example.com")),
        requestHeaders: List<PluginRequestHeaderRule> = emptyList(),
        authSpec: PluginAuthSpec = PluginAuthSpec(),
        warnings: ImmutableList<String> = persistentListOf(),
        supportsMultiInstance: Boolean = false,
    ): PluginPreviewInfo = PluginPreviewInfo(
        pluginId = pluginId,
        name = name,
        version = version,
        srcUrl = srcUrl,
        kind = kind,
        capabilities = capabilities,
        declaredDomains = declaredDomains,
        authSpec = authSpec,
        sourceCode = sourceCode,
        sha256Digest = sha256,
        warnings = warnings,
        networkPolicy = networkPolicy,
        requestHeaders = requestHeaders,
        supportsMultiInstance = supportsMultiInstance,
    )
}
