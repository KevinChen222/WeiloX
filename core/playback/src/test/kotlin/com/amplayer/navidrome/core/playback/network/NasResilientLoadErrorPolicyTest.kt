package com.amplayer.navidrome.core.playback.network

import androidx.media3.common.C
import androidx.media3.common.ParserException
import androidx.media3.common.util.UnstableApi
import com.amplayer.navidrome.core.playback.download.OfflineModeUnavailableException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.EOFException
import java.io.FileNotFoundException
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException

@UnstableApi
class NasResilientLoadErrorPolicyTest {

    private val policy = NasResilientLoadErrorPolicy()

    @Test fun honorsServerCooldownOrDefersToExplicitPlayback() {
        assertEquals(12_000L, NasResilientLoadErrorPolicy.streamRetryDelay(2_000, "12"))
        assertEquals(2_000L, NasResilientLoadErrorPolicy.streamRetryDelay(2_000, "1"))
        assertEquals(2_000L, NasResilientLoadErrorPolicy.streamRetryDelay(2_000, "invalid"))
        assertEquals(C.TIME_UNSET, NasResilientLoadErrorPolicy.streamRetryDelay(2_000, "3600"))
    }

    @Test
    fun minimumRetryCountIsAtLeastFour() {
        assertTrue(policy.getMinimumLoadableRetryCount(C.DATA_TYPE_MEDIA) >= 4)
        assertEquals(4, NasResilientLoadErrorPolicy.MINIMUM_RETRY_COUNT)
    }

    @Test
    fun exponentialBackoffScheduleMatches1s2s4s8sForNasSpinUpTimeout() {
        val timeout = SocketTimeoutException("NAS HDD spinning up")
        assertEquals(1_000L, NasResilientLoadErrorPolicy.computeRetryDelayMs(timeout, errorCount = 1))
        assertEquals(2_000L, NasResilientLoadErrorPolicy.computeRetryDelayMs(timeout, errorCount = 2))
        assertEquals(4_000L, NasResilientLoadErrorPolicy.computeRetryDelayMs(timeout, errorCount = 3))
        assertEquals(8_000L, NasResilientLoadErrorPolicy.computeRetryDelayMs(timeout, errorCount = 4))
        assertEquals(C.TIME_UNSET, NasResilientLoadErrorPolicy.computeRetryDelayMs(timeout, errorCount = 5))
    }

    @Test
    fun retriesTransientGatewayErrors502_503_504AndNetworkDropouts() {
        listOf(502, 503, 504).forEach { code ->
            assertTrue("HTTP $code must be retryable", NasResilientLoadErrorPolicy.isRetryableHttpStatus(code))
            assertEquals(1_000L, NasResilientLoadErrorPolicy.computeRetryDelayMsForHttpStatus(code, 1))
            assertEquals(2_000L, NasResilientLoadErrorPolicy.computeRetryDelayMsForHttpStatus(code, 2))
            assertEquals(4_000L, NasResilientLoadErrorPolicy.computeRetryDelayMsForHttpStatus(code, 3))
            assertEquals(8_000L, NasResilientLoadErrorPolicy.computeRetryDelayMsForHttpStatus(code, 4))
            assertEquals(C.TIME_UNSET, NasResilientLoadErrorPolicy.computeRetryDelayMsForHttpStatus(code, 5))
        }

        assertEquals(1_000L, NasResilientLoadErrorPolicy.computeRetryDelayMs(ConnectException("switch"), 1))
        assertEquals(2_000L, NasResilientLoadErrorPolicy.computeRetryDelayMs(EOFException("stream cut"), 2))
    }

    @Test
    fun failsFastOnOfflineBlockClientErrorsAndParserErrors() {
        assertEquals(
            C.TIME_UNSET,
            NasResilientLoadErrorPolicy.computeRetryDelayMs(OfflineModeUnavailableException(), 1),
        )
        assertEquals(
            C.TIME_UNSET,
            NasResilientLoadErrorPolicy.computeRetryDelayMs(FileNotFoundException("missing"), 1),
        )
        assertEquals(
            C.TIME_UNSET,
            NasResilientLoadErrorPolicy.computeRetryDelayMs(
                ParserException.createForMalformedContainer("corrupt", null),
                1,
            ),
        )

        listOf(401, 403, 404).forEach { code ->
            assertFalse("HTTP $code must not be retried", NasResilientLoadErrorPolicy.isRetryableHttpStatus(code))
            assertEquals(C.TIME_UNSET, NasResilientLoadErrorPolicy.computeRetryDelayMsForHttpStatus(code, 1))
        }

        // Unrelated non-network IOException should not spin retries blindly
        assertEquals(
            C.TIME_UNSET,
            NasResilientLoadErrorPolicy.computeRetryDelayMs(IOException("disk full"), 1),
        )
    }
}
