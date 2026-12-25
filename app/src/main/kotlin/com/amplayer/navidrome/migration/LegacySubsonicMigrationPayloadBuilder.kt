package com.amplayer.navidrome.migration

import com.amplayer.navidrome.core.model.AuthMode
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerEndpoint
import com.amplayer.navidrome.core.source.PluginEndpointListCodec
import com.amplayer.navidrome.core.source.PluginEndpointListConfig

/**
 * Translates a legacy [ServerConfig] and its in-memory decrypted credential into the exact
 * `userVariables` map declared by `plugins/navidrome/plugin.json` (`weilox.navidrome`).
 */
internal object LegacySubsonicMigrationPayloadBuilder {
    const val VAR_ENDPOINTS = "endpoints"
    const val VAR_AUTH_MODE = "authMode"
    const val VAR_USERNAME = "username"
    const val VAR_PASSWORD = "password"
    const val VAR_API_KEY = "apiKey"
    const val VAR_MUSIC_FOLDER_ID = "musicFolderId"

    const val AUTH_MODE_TOKEN_SALT = "token_salt"
    const val AUTH_MODE_API_KEY = "api_key"

    data class BuiltPayload(
        val endpointListConfig: PluginEndpointListConfig,
        val resolvedEndpoints: List<ServerEndpoint>,
        val userVariables: Map<String, String>,
    ) {
        override fun toString(): String =
            "BuiltPayload(endpointCount=${resolvedEndpoints.size}, routeMode=${endpointListConfig.routeMode}, credential=<redacted>)"
    }

    fun build(
        config: ServerConfig,
        decryptedSecret: String?,
    ): BuiltPayload {
        require(config.isSubsonic) { "Only legacy SUBSONIC configs can be migrated to Navidrome plugin" }
        val resolvedEndpoints = config.resolvedEndpoints()
        require(resolvedEndpoints.isNotEmpty()) { "Legacy server has no resolvable endpoints" }

        val validPreferredId = config.preferredEndpointId
            ?.trim()
            ?.takeIf { pref -> pref.isNotEmpty() && resolvedEndpoints.any { it.id == pref } }
        val endpointListConfig = PluginEndpointListConfig(
            routeMode = config.routeMode,
            preferredEndpointId = validPreferredId,
            endpoints = resolvedEndpoints,
        )
        val encodedEndpoints = PluginEndpointListCodec.encode(endpointListConfig)
        val authModeWire = when (config.authMode) {
            AuthMode.SUBSONIC_TOKEN_SALT -> AUTH_MODE_TOKEN_SALT
            AuthMode.OPEN_SUBSONIC_API_KEY -> AUTH_MODE_API_KEY
        }

        val variables = LinkedHashMap<String, String>(6)
        variables[VAR_ENDPOINTS] = encodedEndpoints
        variables[VAR_AUTH_MODE] = authModeWire
        val cleanUsername = config.username.trim()
        if (cleanUsername.isNotEmpty()) {
            variables[VAR_USERNAME] = cleanUsername
        }
        val cleanSecret = decryptedSecret?.takeIf { it.isNotBlank() }
        if (cleanSecret != null) {
            when (config.authMode) {
                AuthMode.SUBSONIC_TOKEN_SALT -> variables[VAR_PASSWORD] = cleanSecret
                AuthMode.OPEN_SUBSONIC_API_KEY -> variables[VAR_API_KEY] = cleanSecret
            }
        }
        config.musicFolderId?.trim()?.takeIf { it.isNotEmpty() }?.let { folderId ->
            variables[VAR_MUSIC_FOLDER_ID] = folderId
        }

        return BuiltPayload(
            endpointListConfig = endpointListConfig,
            resolvedEndpoints = resolvedEndpoints,
            userVariables = variables,
        )
    }
}
