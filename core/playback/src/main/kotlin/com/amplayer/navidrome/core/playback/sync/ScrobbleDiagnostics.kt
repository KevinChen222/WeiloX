package com.amplayer.navidrome.core.playback.sync

import com.amplayer.navidrome.core.network.InsecureHttpNotAllowedException
import com.amplayer.navidrome.core.source.PluginErrorCode
import com.amplayer.navidrome.core.source.PluginSourceException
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
        is PluginSourceException -> {
            val category = when (error.code) {
                PluginErrorCode.AUTH_REQUIRED, PluginErrorCode.AUTH_EXPIRED -> "source_authentication"
                PluginErrorCode.RATE_LIMITED -> "rate_limited"
                PluginErrorCode.TIMEOUT -> "timeout"
                PluginErrorCode.NETWORK -> "network_io"
                else -> "source"
            }
            "category=$category source_code=${error.code.name}" +
                (error.httpStatus?.let { " http_status=$it" } ?: "")
        }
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
