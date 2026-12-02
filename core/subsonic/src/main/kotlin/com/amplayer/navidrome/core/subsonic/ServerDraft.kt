package com.amplayer.navidrome.core.subsonic

import com.amplayer.navidrome.core.model.AuthMode
import com.amplayer.navidrome.core.model.ServerId

/**
 * Input draft used to test connectivity and persist a Navidrome / OpenSubsonic server.
 *
 * [toString] redacts [secret] so credentials never leak into logs or diagnostics.
 */
data class ServerDraft(
    val id: ServerId? = null,
    val name: String,
    val primaryUrl: String,
    val fallbackUrl: String? = null,
    val username: String,
    val secret: String,
    val authMode: AuthMode = AuthMode.SUBSONIC_TOKEN_SALT,
    val allowInsecureHttp: Boolean = false,
    val pinnedCertSha256: String? = null,
    /** Ordered alternate endpoints. Pass an empty list when removing all alternates. */
    val fallbackUrls: List<String> = listOfNotNull(fallbackUrl?.takeIf { it.isNotBlank() }),
) {
    override fun toString(): String = buildString {
        append("ServerDraft(")
        append("id=").append(id)
        append(", name=").append(name)
        append(", primaryUrl=").append(primaryUrl)
        append(", fallbackUrls=").append(fallbackUrls)
        append(", username=").append(username)
        append(", secret=<redacted>")
        append(", authMode=").append(authMode)
        append(", allowInsecureHttp=").append(allowInsecureHttp)
        append(", pinnedCertSha256=").append(pinnedCertSha256)
        append(')')
    }
}
