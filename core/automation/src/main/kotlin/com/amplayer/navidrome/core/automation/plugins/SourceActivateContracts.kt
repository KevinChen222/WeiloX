package com.amplayer.navidrome.core.automation.plugins

import kotlinx.serialization.Serializable

/**
 * Canonical tool identifier and argument names for programmatic source switching.
 */
object SourceActivateToolNames {
    const val SOURCE_ACTIVATE: String = "source.activate"
    const val ARG_SERVER_ID: String = "serverId"
    const val ARG_SILENT: String = "silent"
}

/**
 * Domain outcome returned by [SourceActivationSpi.activateSource].
 * Never contains credentials, URLs, cookies, or local filesystem paths.
 */
data class SourceActivationOutcome(
    val ok: Boolean,
    val activeServerId: String? = null,
    val previousServerId: String? = null,
    val serverKind: String? = null,
    val switched: Boolean = false,
    val alreadyActive: Boolean = false,
    val silent: Boolean = false,
    val settled: Boolean = false,
    val sessionEpoch: Long? = null,
    val errorCode: String? = null,
    val message: String? = null,
)

/**
 * Host SPI implemented by `:app` to switch the active music source programmatically without
 * driving UI navigation or risking UI watchdog stalls.
 */
interface SourceActivationSpi {
    suspend fun activateSource(
        serverId: String,
        silent: Boolean = false,
    ): SourceActivationOutcome
}

/**
 * Redacted wire payload returned by `source.activate` over both ADB `invoke` and loopback MCP.
 */
@Serializable
data class SourceActivateToolResponse(
    val schemaVersion: Int = SCHEMA_VERSION,
    val ok: Boolean,
    val requestId: String? = null,
    val activeServerId: String? = null,
    val previousServerId: String? = null,
    val serverKind: String? = null,
    val switched: Boolean = false,
    val alreadyActive: Boolean = false,
    val silent: Boolean = false,
    val settled: Boolean = false,
    val sessionEpoch: Long? = null,
    val errorCode: String? = null,
    val message: String? = null,
) {
    companion object {
        const val SCHEMA_VERSION: Int = 1
    }
}
