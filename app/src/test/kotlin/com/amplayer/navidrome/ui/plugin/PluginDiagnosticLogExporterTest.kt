package com.amplayer.navidrome.ui.plugin

import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.source.DeviceAudioCapabilities
import com.amplayer.navidrome.core.source.InstalledPlugin
import com.amplayer.navidrome.core.source.PluginAuthSpec
import com.amplayer.navidrome.core.source.PluginAuthState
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
            appVersion = "2.0.43",
            exportedAtEpochMs = 1_700_000_000_000L,
            zoneId = ZoneOffset.UTC,
        )

        assertTrue(report.contains("DrmSchemes: widevine"))
        assertTrue(report.contains("alac=true"))
        assertTrue(report.contains("media_user_token=SET, storefront=SET"))
        assertFalse(report.contains("NEVER_EXPORT_THIS_SECRET"))
        assertFalse(report.contains("secretDrmBearer"))
        assertTrue(report.contains("[DRM] [mf_apple] drm_license"))
    }
}
