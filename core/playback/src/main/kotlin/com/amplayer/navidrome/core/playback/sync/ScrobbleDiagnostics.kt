package com.amplayer.navidrome.core.playback.sync

import com.amplayer.navidrome.core.subsonic.InsecureHttpNotAllowedException
import com.amplayer.navidrome.core.subsonic.SubsonicApiException
import com.amplayer.navidrome.core.subsonic.network.SubsonicHttpStatusException
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

internal class ScrobbleDiagnostics(private val write: (String) -> Unit = {}) {
    fun queued() = write("outbox_queued items=1")

    fun delivered(batches: Int, items: Int) {
        if (batches > 0) write("outbox_delivered batches=$batches items=$items")
    }

    fun nowPlaying(error: Exception?) {
        write(if (error == null) "now_playing_delivered" else "now_playing_failed ${reason(error)}")
    }

    fun retained(items: Int, error: Exception) = write("outbox_retained batches=1 items=$items ${reason(error)}")

    fun quarantined(error: Exception) = write("outbox_quarantined items=1 ${reason(error)}")

    private fun reason(error: Exception): String = when (error) {
        is SubsonicApiException -> {
            val category = when {
                error.isAuthenticationError -> "subsonic_authentication"
                error.isAuthorizationError -> "subsonic_authorization"
                else -> "subsonic"
            }
            "category=$category subsonic_code=${error.code}" +
                (error.httpStatusCode?.let { " http_status=$it" } ?: "")
        }
        is SubsonicHttpStatusException -> "category=http http_status=${error.statusCode}"
        is SSLException -> "category=tls"
        is InsecureHttpNotAllowedException -> "category=insecure_http"
        is SocketTimeoutException -> "category=timeout"
        is UnknownHostException -> "category=dns"
        is IOException -> "category=network_io"
        else -> "category=unexpected"
    }

    companion object {
        const val TAG = "WeiloXScrobble"
    }
}
