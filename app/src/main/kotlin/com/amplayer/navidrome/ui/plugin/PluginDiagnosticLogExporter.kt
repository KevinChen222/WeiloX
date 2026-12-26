package com.amplayer.navidrome.ui.plugin

import android.app.Activity
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.core.content.FileProvider
import com.amplayer.navidrome.BuildConfig
import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.playback.PlaybackSettings
import com.amplayer.navidrome.core.playback.sync.ScrobbleDiagnostics
import com.amplayer.navidrome.core.source.DeviceAudioCapabilities
import com.amplayer.navidrome.core.source.InstalledPlugin
import com.amplayer.navidrome.core.source.PluginDiagnosticDeviceInfo
import com.amplayer.navidrome.core.source.PluginDiagnosticLogger
import com.amplayer.navidrome.core.source.PluginDiagnosticPluginSummary
import com.amplayer.navidrome.core.source.PluginDiagnosticReportFormatter
import com.amplayer.navidrome.core.source.PluginManager
import com.amplayer.navidrome.core.source.SabrResolutionHints
import com.amplayer.navidrome.ui.settings.ScrobbleUiEntryPoint
import dagger.hilt.android.EntryPointAccessors
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.flow.first

/**
 * Formats, saves, and shares privacy-redacted plugin runtime diagnostic reports (`.log`).
 */
internal object PluginDiagnosticLogExporter {

    const val EXPORT_DIR_NAME: String = "plugin_diagnostics"
    const val FILE_MIME_TYPE: String = "text/plain"
    private const val MAX_RETAINED_SHARE_FILES: Int = 3
    private val FILE_TIMESTAMP_FORMATTER: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss", Locale.ROOT)
    private val NON_SAFE_SLUG_REGEX = Regex("[^A-Za-z0-9._-]+")

    fun suggestedFileName(
        pluginId: String?,
        exportedAtEpochMs: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): String {
        val scopeSlug = pluginId
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?.replace(NON_SAFE_SLUG_REGEX, "_")
            ?.trim('_', '.')
            ?.take(48)
            ?.takeIf { it.isNotEmpty() }
            ?: "all"
        val stamp = FILE_TIMESTAMP_FORMATTER.format(Instant.ofEpochMilli(exportedAtEpochMs).atZone(zoneId))
        return "WeiloX_plugin_logs_${scopeSlug}_${stamp}.log"
    }

    suspend fun buildReportText(
        pluginManager: PluginManager?,
        diagnosticLogger: PluginDiagnosticLogger?,
        targetPluginId: String? = null,
        appVersion: String = BuildConfig.VERSION_NAME,
        exportedAtEpochMs: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault(),
        maxTimelineBytes: Int = PluginDiagnosticReportFormatter.DEFAULT_MAX_TIMELINE_BYTES,
    ): String {
        val probedCaps = runSuspendCatching { pluginManager?.deviceAudioCapabilities() }
            .getOrNull() ?: DeviceAudioCapabilities()
        val audioCaps = if (probedCaps.supportedSabrVersion == null) {
            probedCaps.copy(
                supportedSabrVersion = SabrResolutionHints.SUPPORTED_VERSION,
                sabrAudioContainers = SabrResolutionHints.DEFAULT_AUDIO_CONTAINERS,
            )
        } else {
            probedCaps
        }
        val deviceInfo = PluginDiagnosticDeviceInfo(
            appVersion = appVersion,
            androidVersion = Build.VERSION.RELEASE.orEmpty().ifBlank { "unknown" },
            androidSdkInt = Build.VERSION.SDK_INT,
            deviceManufacturer = Build.MANUFACTURER.orEmpty().ifBlank { "unknown" },
            deviceModel = Build.MODEL.orEmpty().ifBlank { "unknown" },
            supportedAbis = Build.SUPPORTED_ABIS?.toList().orEmpty(),
            localeTag = Locale.getDefault().toLanguageTag(),
            audioCapabilities = audioCaps,
        )
        val installed = pluginManager?.installedPlugins?.value.orEmpty()
        val summaries = installed.map { plugin ->
            val vars = runSuspendCatching { pluginManager?.getUserVariables(plugin.pluginId) }
                .getOrNull()
                .orEmpty()
            PluginDiagnosticPluginSummary.fromInstalledPlugin(
                plugin = plugin,
                userVariables = vars,
            )
        }
        val entries = diagnosticLogger?.snapshot(
            pluginId = targetPluginId,
            limit = PluginDiagnosticLogger.DEFAULT_EXPORT_SNAPSHOT_LIMIT,
        ).orEmpty()
        val totalRecordedEntries = diagnosticLogger?.entryCount(targetPluginId)
        val latestFailure = diagnosticLogger?.latestFailureSummary(targetPluginId)

        return PluginDiagnosticReportFormatter.formatReport(
            deviceInfo = deviceInfo,
            plugins = summaries,
            entries = entries,
            targetPluginId = targetPluginId,
            exportedAtEpochMs = exportedAtEpochMs,
            zoneId = zoneId,
            latestFailure = latestFailure,
            totalRecordedEntries = totalRecordedEntries,
            maxTimelineBytes = maxTimelineBytes,
        )
    }

    suspend fun appendScrobbleDiagnostics(
        context: Context,
        baseReport: String,
        plugin: InstalledPlugin,
    ): String {
        val entryPoint = runSuspendCatching {
            EntryPointAccessors.fromApplication(context.applicationContext, ScrobbleUiEntryPoint::class.java)
        }.getOrNull() ?: return baseReport
        val settings = entryPoint.playbackSettingsRepository().settings.first()
        val diagnostics = entryPoint.scrobbleDiagnostics()
        val repo = entryPoint.syncMutationRepository()
        val section = formatScrobbleDiagnosticsSection(
            plugin = plugin,
            settings = settings,
            diagnostics = diagnostics,
            pendingCountProvider = { serverId ->
                runSuspendCatching { repo.countPendingScrobbles(serverId) }.getOrDefault(0)
            },
        )
        return "$baseReport\n$section"
    }

    suspend fun formatScrobbleDiagnosticsSection(
        plugin: InstalledPlugin,
        settings: PlaybackSettings,
        diagnostics: ScrobbleDiagnostics,
        pendingCountProvider: suspend (ServerId) -> Int,
    ): String {
        val snap = diagnostics.snapshotFor(plugin.serverId)
        val pendingCount = pendingCountProvider(plugin.serverId)
        val policy = plugin.scrobblePolicy
        return buildString {
            appendLine("=== Scrobble Sync Diagnostics ===")
            appendLine("globalSyncEnabled=${settings.scrobbleHistorySyncEnabled}")
            appendLine("pluginSyncEnabled=${settings.isServerScrobbleSyncEnabled(plugin.serverId)}")
            appendLine("supportsScrobble=${plugin.capabilities.supportsScrobble}")
            appendLine(
                "policy=timing:${policy.submissionTiming.wireKey},nowPlaying:${policy.supportsNowPlaying}," +
                    "maxBatch:${policy.effectiveMaxBatchSize},minSec:${policy.effectiveMinListenSeconds}," +
                    "minRatio:${policy.effectiveMinListenRatio},podcastProgress:${policy.supportsPodcastProgress}," +
                    "podcastIntervalSec:${policy.effectivePodcastProgressIntervalSec},requiresAuth:${policy.requiresAuth}",
            )
            appendLine("pendingQueueCount=$pendingCount")
            appendLine(
                "counters=queued:${snap.queuedItemsCount},delivered:${snap.deliveredItemsCount}," +
                    "quarantined:${snap.quarantinedItemsCount}",
            )
            appendLine(
                "state=pausedForAuth:${snap.isPausedForAuth},coolingDown:${snap.isCoolingDown}," +
                    "lastFailureCode:${snap.lastFailureCode ?: "none"}",
            )
        }
    }

    fun writeShareFileAndCreateIntent(
        context: Context,
        fileName: String,
        reportText: String,
        chooserTitle: String,
    ): Intent {
        val dir = File(context.cacheDir, EXPORT_DIR_NAME).apply { mkdirs() }
        val outFile = File(dir, fileName)
        outFile.writeText(reportText, Charsets.UTF_8)
        pruneOldShareFiles(dir, keepFile = outFile)

        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            outFile,
        )
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = FILE_MIME_TYPE
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, fileName)
            clipData = ClipData.newRawUri(fileName, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return Intent.createChooser(sendIntent, chooserTitle).apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if (context !is Activity) {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
    }

    fun writeReportToUri(
        context: Context,
        uri: Uri,
        reportText: String,
    ): Result<Unit> = runCatching {
        val outputStream = context.contentResolver.openOutputStream(uri, "wt")
            ?: error("Unable to open target output stream")
        outputStream.use { out ->
            out.write(reportText.toByteArray(Charsets.UTF_8))
            out.flush()
        }
    }

    private fun pruneOldShareFiles(dir: File, keepFile: File) {
        runCatching {
            val shareFiles = dir.listFiles { file ->
                file.isFile && file.name.startsWith("WeiloX_plugin_logs_") && file.name.endsWith(".log")
            }.orEmpty()
                .sortedByDescending { it.lastModified() }
            shareFiles.drop(MAX_RETAINED_SHARE_FILES).forEach { stale ->
                if (stale.absolutePath != keepFile.absolutePath) {
                    stale.delete()
                }
            }
        }
    }
}
