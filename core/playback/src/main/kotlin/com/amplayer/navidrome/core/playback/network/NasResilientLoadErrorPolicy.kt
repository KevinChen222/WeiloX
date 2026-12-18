package com.amplayer.navidrome.core.playback.network

import androidx.media3.common.C
import androidx.media3.common.ParserException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import com.amplayer.navidrome.core.playback.download.OfflineModeUnavailableException
import com.amplayer.navidrome.core.playback.stream.drm.DrmNativeStageException
import com.amplayer.navidrome.core.playback.stream.drm.MediaDrmErrorExtractor
import com.amplayer.navidrome.core.playback.stream.sabr.SabrSessionException
import com.amplayer.navidrome.core.source.PluginLocalHelperUnavailableException
import com.amplayer.navidrome.core.source.PluginSourceException
import com.amplayer.navidrome.core.subsonic.PluginOutboundBlockedException
import com.amplayer.navidrome.core.subsonic.httpRetryAfterMillis
import java.io.EOFException
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/**
 * NAS HDD spin-up & weak-network resilient [LoadErrorHandlingPolicy] (M7.5).
 *
 * Home NAS drives often take 6–12 seconds to spin up from standby, returning initial timeouts
 * or transient HTTP 502/503/504 responses from reverse proxies (Caddy / Nginx / Cloudflare Tunnel).
 * Retries transient errors with deterministic exponential backoff `1s -> 2s -> 4s -> 8s`
 * across at least 4 retries while failing fast on unrecoverable errors (offline-mode block,
 * parser errors, 401/403/404).
 */
@UnstableApi
class NasResilientLoadErrorPolicy(
    private val maxRetryCount: Int = MINIMUM_RETRY_COUNT,
) : DefaultLoadErrorHandlingPolicy(maxRetryCount) {

    override fun getMinimumLoadableRetryCount(dataType: Int): Int =
        maxRetryCount.coerceAtLeast(MINIMUM_RETRY_COUNT)

    override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long =
        computeRetryDelayMs(
            exception = loadErrorInfo.exception,
            errorCount = loadErrorInfo.errorCount,
            maxRetries = maxRetryCount,
        )

    companion object {
        const val MINIMUM_RETRY_COUNT: Int = 4
        val BACKOFF_DELAYS_MS: LongArray = longArrayOf(1_000L, 2_000L, 4_000L, 8_000L)

        private val RETRYABLE_HTTP_CODES: Set<Int> = setOf(408, 429, 500, 502, 503, 504)

        /**
         * Pure-Kotlin retry decision and backoff calculation for JVM testing and ExoPlayer wiring.
         */
        fun computeRetryDelayMs(
            exception: IOException,
            errorCount: Int,
            maxRetries: Int = MINIMUM_RETRY_COUNT,
        ): Long {
            if (errorCount < 1 || errorCount > maxRetries.coerceAtLeast(MINIMUM_RETRY_COUNT)) {
                return C.TIME_UNSET
            }
            if (!isRetryableException(exception)) {
                return C.TIME_UNSET
            }
            val index = (errorCount - 1).coerceIn(0, BACKOFF_DELAYS_MS.lastIndex)
            val rejection = generateSequence<Throwable>(exception) { it.cause }
                .filterIsInstance<HttpDataSource.InvalidResponseCodeException>().firstOrNull()
            val header = rejection?.headerFields?.entries?.firstOrNull { it.key.equals("Retry-After", true) }?.value?.firstOrNull()
            return streamRetryDelay(BACKOFF_DELAYS_MS[index], header)
        }

        internal fun streamRetryDelay(baseMs: Long, retryAfter: String?): Long {
            val wait = httpRetryAfterMillis(retryAfter) ?: return baseMs
            // Leave long server cooldowns to an explicit later play action.
            return if (wait > 60_000L) C.TIME_UNSET else maxOf(wait, baseMs)
        }

        fun isRetryableHttpStatus(responseCode: Int): Boolean =
            responseCode in RETRYABLE_HTTP_CODES || responseCode in 500..599

        fun computeRetryDelayMsForHttpStatus(
            responseCode: Int,
            errorCount: Int,
            maxRetries: Int = MINIMUM_RETRY_COUNT,
        ): Long {
            if (errorCount < 1 || errorCount > maxRetries.coerceAtLeast(MINIMUM_RETRY_COUNT)) {
                return C.TIME_UNSET
            }
            if (!isRetryableHttpStatus(responseCode)) {
                return C.TIME_UNSET
            }
            val index = (errorCount - 1).coerceIn(0, BACKOFF_DELAYS_MS.lastIndex)
            return BACKOFF_DELAYS_MS[index]
        }

        fun isRetryableException(exception: Throwable): Boolean {
            var current: Throwable? = exception
            while (current != null) {
                if (current is DrmNativeStageException || MediaDrmErrorExtractor.isMediaDrmStateThrowable(current)) {
                    return false
                }
                when (current) {
                    is OfflineModeUnavailableException,
                    is PluginLocalHelperUnavailableException,
                    is PluginOutboundBlockedException,
                    is PluginSourceException,
                    is ParserException,
                    is FileNotFoundException,
                    -> return false

                    is SabrSessionException -> return current.isRetryable

                    is HttpDataSource.InvalidResponseCodeException -> {
                        return isRetryableHttpStatus(current.responseCode)
                    }

                    is SocketTimeoutException,
                    is ConnectException,
                    is UnknownHostException,
                    is InterruptedIOException,
                    is SocketException,
                    is EOFException,
                    is HttpDataSource.HttpDataSourceException,
                    -> return true
                }
                current = current.cause
            }
            return false
        }
    }
}
