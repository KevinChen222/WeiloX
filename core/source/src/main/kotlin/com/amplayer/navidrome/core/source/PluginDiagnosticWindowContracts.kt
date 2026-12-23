package com.amplayer.navidrome.core.source

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.ThreadContextElement
import kotlinx.coroutines.asContextElement
import kotlinx.serialization.Serializable

/**
 * Monotonic-time bounded slice of [PluginDiagnosticLogEntry] records captured from a
 * [PluginDiagnosticLogger], together with cumulative ring-buffer eviction metadata.
 */
@Serializable
data class WindowedPluginLogs(
    val entries: List<PluginDiagnosticLogEntry>,
    val evictedCount: Long,
    val fromMonoNanos: Long,
    val toMonoNanos: Long?,
)

/**
 * Live subscriber invoked synchronously after a [PluginDiagnosticLogEntry] is appended to a
 * [PluginDiagnosticLogger]. Implementations must be fast and non-blocking.
 */
fun interface PluginDiagnosticTap {
    fun onEntry(entry: PluginDiagnosticLogEntry)
}

/**
 * Registration handle returned by [PluginDiagnosticLogger.registerTap]; invoking [close]
 * idempotently unsubscribes the associated listener.
 */
fun interface PluginDiagnosticTapHandle {
    fun close()
}

/**
 * Correlation identifiers attached to [PluginDiagnosticLogEntry] records emitted while a scoped
 * diagnostic request or action step executes on the current thread or coroutine context.
 */
data class PluginDiagnosticCorrelation(
    val requestId: String? = null,
    val stepId: String? = null,
)

/**
 * Thread-local and coroutine-context carrier for [PluginDiagnosticCorrelation].
 *
 * Scoped callers may bind metadata via [withCorrelation] or [asContextElement] so downstream
 * [PluginDiagnosticLogger.log] calls automatically stamp [PluginDiagnosticLogEntry.requestId] and
 * [PluginDiagnosticLogEntry.stepId] without changing logger call sites.
 */
object PluginDiagnosticCorrelationScope {

    private val currentCorrelation = ThreadLocal<PluginDiagnosticCorrelation?>()

    fun current(): PluginDiagnosticCorrelation? = currentCorrelation.get()

    fun asContextElement(
        requestId: String?,
        stepId: String? = null,
    ): ThreadContextElement<PluginDiagnosticCorrelation?> =
        currentCorrelation.asContextElement(value = normalize(requestId, stepId))

    inline fun <T> withCorrelation(
        requestId: String?,
        stepId: String? = null,
        block: () -> T,
    ): T {
        val previous = swap(requestId, stepId)
        return try {
            block()
        } finally {
            restore(previous)
        }
    }

    @PublishedApi
    internal fun swap(requestId: String?, stepId: String?): PluginDiagnosticCorrelation? {
        val previous = currentCorrelation.get()
        val next = normalize(requestId, stepId)
        if (next == null) {
            currentCorrelation.remove()
        } else {
            currentCorrelation.set(next)
        }
        return previous
    }

    @PublishedApi
    internal fun restore(previous: PluginDiagnosticCorrelation?) {
        if (previous == null) {
            currentCorrelation.remove()
        } else {
            currentCorrelation.set(previous)
        }
    }

    private fun normalize(requestId: String?, stepId: String?): PluginDiagnosticCorrelation? {
        val normalizedRequestId = requestId?.trim()?.takeIf { it.isNotEmpty() }
        val normalizedStepId = stepId?.trim()?.takeIf { it.isNotEmpty() }
        return if (normalizedRequestId == null && normalizedStepId == null) {
            null
        } else {
            PluginDiagnosticCorrelation(
                requestId = normalizedRequestId,
                stepId = normalizedStepId,
            )
        }
    }
}

/**
 * Pure-JVM formatter producing human-readable `.log` diagnostic reports with defense-in-depth
 * secret redaction across headers, plugin metadata, and runtime log timelines.
 */
object PluginDiagnosticReportFormatter {

    const val DEFAULT_MAX_TIMELINE_BYTES: Int = PluginDiagnosticFailureFormatter.DEFAULT_MAX_TIMELINE_BYTES

    private val UTC_FORMATTER: DateTimeFormatter = DateTimeFormatter.ISO_INSTANT
    private val LOCAL_FORMATTER: DateTimeFormatter = DateTimeFormatter.ISO_OFFSET_DATE_TIME

    fun formatReport(
        deviceInfo: PluginDiagnosticDeviceInfo,
        plugins: List<PluginDiagnosticPluginSummary>,
        entries: List<PluginDiagnosticLogEntry>,
        targetPluginId: String? = null,
        exportedAtEpochMs: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault(),
        latestFailure: PluginDiagnosticFailureSummary? = null,
        totalRecordedEntries: Int? = null,
        maxTimelineBytes: Int = DEFAULT_MAX_TIMELINE_BYTES,
    ): String {
        val instant = Instant.ofEpochMilli(exportedAtEpochMs)
        val utcStamp = UTC_FORMATTER.format(instant)
        val localStamp = LOCAL_FORMATTER.format(instant.atZone(zoneId))
        val normalizedTarget = targetPluginId?.trim()?.takeIf { it.isNotEmpty() }
        val filteredEntries = if (normalizedTarget != null) {
            entries.filter { it.pluginId == normalizedTarget }
        } else {
            entries
        }
        val caps = deviceInfo.audioCapabilities
        val mimes = caps.supportedMimeTypes
        val supportsFlac = "audio/flac" in mimes
        val supportsAc4 = "audio/ac4" in mimes

        return buildString(capacity = 4096) {
            appendLine("=== WeiloX Plugin Runtime Diagnostic Report ===")
            appendLine("ExportedAtUTC: $utcStamp")
            appendLine("ExportedAtLocal: $localStamp")
            appendLine("Scope: ${normalizedTarget?.let { "plugin:$it" } ?: "ALL_PLUGINS"}")
            appendLine("PrivacyNote: Credentials, cookies, authorization headers, JWTs, tokens, and secret query values are automatically redacted.")
            appendLine()

            appendLine("[Host & Device]")
            appendLine("WeiloXVersion: ${deviceInfo.appVersion}")
            appendLine("Android: ${deviceInfo.androidVersion} (SDK ${deviceInfo.androidSdkInt})")
            appendLine("Device: ${deviceInfo.deviceManufacturer} ${deviceInfo.deviceModel}")
            appendLine("ABIs: ${deviceInfo.supportedAbis.ifEmpty { listOf("unknown") }.joinToString(", ")}")
            if (deviceInfo.localeTag.isNotBlank()) {
                appendLine("Locale: ${deviceInfo.localeTag}")
            }
            appendLine()

            appendLine("[Device Audio & DRM Capabilities]")
            appendLine("DrmSchemes: ${caps.drmSchemes.ifEmpty { listOf("none") }.joinToString(", ")}")
            if (caps.supportedSabrVersion != null) {
                val sabrContainers = caps.sabrAudioContainers.ifEmpty { listOf("none") }.joinToString(", ")
                appendLine("SabrSupport: v${caps.supportedSabrVersion} (containers=$sabrContainers)")
            }
            appendLine(
                "CodecFlags: dolbyAtmos=${caps.supportsDolbyAtmos}, eac3=${caps.supportsEac3}, " +
                    "ac3=${caps.supportsAc3}, ac4=$supportsAc4, alac=${caps.supportsAlac}, flac=$supportsFlac",
            )
            appendLine(
                "SupportedAudioMimeTypes (${mimes.size}): ${mimes.ifEmpty { listOf("none") }.joinToString(", ")}",
            )
            appendLine()

            val orderedPlugins = if (normalizedTarget != null) {
                plugins.sortedByDescending { it.pluginId == normalizedTarget }
            } else {
                plugins
            }
            appendLine("[Installed Plugins (${orderedPlugins.size})]")
            if (orderedPlugins.isEmpty()) {
                appendLine("(none)")
            } else {
                for (plugin in orderedPlugins) {
                    val targetMarker = if (normalizedTarget != null && plugin.pluginId == normalizedTarget) " *TARGET*" else ""
                    appendLine(
                        "- ${plugin.pluginId}$targetMarker | name=${sanitizeSingleLine(plugin.name)} " +
                            "| version=${plugin.version ?: "unknown"} | kind=${plugin.kind.name} " +
                            "| enabled=${plugin.enabled} | format=${plugin.packageFormat.name}(${plugin.packageFileCount})",
                    )
                    if (!plugin.minHostVersion.isNullOrBlank()) {
                        appendLine("    minHostVersion=${plugin.minHostVersion}")
                    }
                    if (plugin.declaredDomains.isNotEmpty()) {
                        appendLine("    declaredDomains=${plugin.declaredDomains.joinToString(", ")}")
                    }
                    val policyHosts = if (plugin.networkPolicyAllowedHosts.isEmpty()) {
                        "unrestricted"
                    } else {
                        plugin.networkPolicyAllowedHosts.joinToString(", ")
                    }
                    appendLine("    networkPolicy: allowedHosts=[$policyHosts], allowPrivateNetwork=${plugin.allowPrivateNetwork}")
                    val safeNick = plugin.accountNickname?.let { sanitizeSingleLine(PluginDiagnosticRedactor.redactText(it)) }
                    appendLine(
                        "    authState: loggedIn=${plugin.loggedIn}" +
                            (if (safeNick != null) ", account=$safeNick" else ""),
                    )
                    if (!plugin.attachedEnhancerId.isNullOrBlank()) {
                        appendLine("    attachedEnhancerId=${plugin.attachedEnhancerId}")
                    }
                    if (plugin.userVariablePresence.isNotEmpty()) {
                        val varsSummary = plugin.userVariablePresence.entries.joinToString(", ") { (k, isSet) ->
                            "$k=${if (isSet) "SET" else "EMPTY"}"
                        }
                        appendLine("    userVariables (keys only): $varsSummary")
                    }
                }
            }
            appendLine()

            val scopedFailure = latestFailure?.takeIf { failure ->
                normalizedTarget == null || failure.pluginId == normalizedTarget
            }
            if (scopedFailure != null) {
                PluginDiagnosticFailureFormatter.appendLatestFailureSection(this, scopedFailure)
            }

            PluginDiagnosticFailureFormatter.appendTimelineSection(
                out = this,
                filteredEntries = filteredEntries,
                latestFailure = scopedFailure,
                totalRecordedEntries = totalRecordedEntries,
                maxTimelineBytes = maxTimelineBytes,
            )
        }
    }

    private fun sanitizeSingleLine(raw: String): String =
        raw.replace('\r', ' ').replace('\n', ' ').trim()
}
