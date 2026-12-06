package com.amplayer.navidrome.core.subsonic

import com.amplayer.navidrome.core.model.AuthMode
import com.amplayer.navidrome.core.model.EndpointRouteMode
import com.amplayer.navidrome.core.model.ServerEndpoint
import com.amplayer.navidrome.core.model.ServerId

/**
 * Input draft used to test connectivity and persist a Navidrome / OpenSubsonic server.
 *
 * [toString] redacts [secret] so credentials never leak into logs or diagnostics.
 */
data class ServerDraft(
    val id: ServerId? = null,
    val name: String,
    val primaryUrl: String = "",
    val fallbackUrl: String? = null,
    val username: String,
    val secret: String,
    val authMode: AuthMode = AuthMode.SUBSONIC_TOKEN_SALT,
    val allowInsecureHttp: Boolean = false,
    val pinnedCertSha256: String? = null,
    /** Ordered alternate endpoints. Pass an empty list when removing all alternates. */
    val fallbackUrls: List<String> = listOfNotNull(fallbackUrl?.takeIf { it.isNotBlank() }),
    /** Explicit ordered multi-endpoint list. When non-empty, takes precedence over legacy URL fields. */
    val endpoints: List<ServerEndpoint> = emptyList(),
    val routeMode: EndpointRouteMode = EndpointRouteMode.AUTO,
    val preferredEndpointId: String? = null,
    val backgroundCatalogSyncEnabled: Boolean = true,
) {
    override fun toString(): String = buildString {
        append("ServerDraft(")
        append("id=").append(id)
        append(", name=").append(name)
        append(", primaryUrl=").append(primaryUrl)
        append(", fallbackUrls=").append(fallbackUrls)
        append(", endpoints=").append(endpoints)
        append(", routeMode=").append(routeMode)
        append(", preferredEndpointId=").append(preferredEndpointId)
        append(", backgroundCatalogSyncEnabled=").append(backgroundCatalogSyncEnabled)
        append(", username=").append(username)
        append(", secret=<redacted>")
        append(", authMode=").append(authMode)
        append(", allowInsecureHttp=").append(allowInsecureHttp)
        append(", pinnedCertSha256=").append(pinnedCertSha256)
        append(')')
    }
}
