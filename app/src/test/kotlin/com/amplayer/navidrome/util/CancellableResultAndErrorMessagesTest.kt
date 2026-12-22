package com.amplayer.navidrome.util

import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.subsonic.CertificatePinMismatchException
import com.amplayer.navidrome.core.subsonic.ConflictingCertificatePinException
import com.amplayer.navidrome.core.subsonic.DuplicateServerUrlsException
import com.amplayer.navidrome.core.subsonic.InsecureHttpNotAllowedException
import com.amplayer.navidrome.core.subsonic.InvalidServerUrlQueryOrFragmentException
import com.amplayer.navidrome.core.subsonic.ServerIdentityConflictException
import com.amplayer.navidrome.core.subsonic.SubsonicApiException
import com.amplayer.navidrome.ui.common.ErrorMessages
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException
import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class CancellableResultAndErrorMessagesTest {

    private val resolver: (Int, Array<out Any>) -> String = { id, args ->
        if (args.isEmpty()) "res:$id" else "res:$id(${args.joinToString(",")})"
    }

    @Test
    fun `runSuspendCatching rethrows CancellationException`() {
        val ce = CancellationException("cancelled")
        try {
            runSuspendCatching<Unit> {
                throw ce
            }
            fail("Expected CancellationException to be rethrown")
        } catch (caught: CancellationException) {
            assertSame(ce, caught)
        }
    }

    @Test
    fun `runSuspendCatching captures non-cancellation exceptions`() {
        val err = IllegalStateException("boom")
        val result = runSuspendCatching<Unit> { throw err }
        assertTrue(result.isFailure)
        assertSame(err, result.exceptionOrNull())
    }

    @Test
    fun `findCause locates nested cause and returns null when missing`() {
        val root = SocketTimeoutException("timed out")
        val wrapped = RuntimeException("outer", IOException("mid", root))
        assertSame(root, wrapped.findCause<SocketTimeoutException>())
        assertNull(wrapped.findCause<UnknownHostException>())
    }

    @Test
    fun `findCause enforces depth limit of 32 and guards against cyclic chains`() {
        val leafAtBoundary = SocketTimeoutException("at-32nd-node")
        var atBoundary: Throwable = leafAtBoundary
        repeat(31) {
            atBoundary = RuntimeException("wrap-$it", atBoundary)
        }
        assertSame(leafAtBoundary, atBoundary.findCause<SocketTimeoutException>())

        val beyondBoundary = RuntimeException("wrap-32", atBoundary)
        assertNull(beyondBoundary.findCause<SocketTimeoutException>())

        class CyclicThrowable(var next: Throwable? = null) : RuntimeException("cycle") {
            override val cause: Throwable?
                get() = next
        }

        val selfCycle = CyclicThrowable()
        selfCycle.next = selfCycle
        assertNull(selfCycle.findCause<SocketTimeoutException>())

        val nodeA = CyclicThrowable()
        val nodeB = CyclicThrowable(nodeA)
        nodeA.next = nodeB
        assertNull(nodeA.findCause<SocketTimeoutException>())
    }

    @Test
    fun `formatDetailLoadError maps subsonic and network exceptions to string resources`() {
        assertEquals(
            "res:${R.string.detail_load_error_auth}(40)",
            ErrorMessages.formatDetailLoadError(SubsonicApiException(40, "Wrong creds"), resolver),
        )
        assertEquals(
            "res:${R.string.detail_load_error_not_found}",
            ErrorMessages.formatDetailLoadError(SubsonicApiException(70, "Missing"), resolver),
        )
        assertEquals(
            "res:${R.string.detail_load_error_api_with_message}(50,Forbidden)",
            ErrorMessages.formatDetailLoadError(SubsonicApiException(50, "Forbidden"), resolver),
        )
        assertEquals(
            "res:${R.string.detail_load_error_api}(50)",
            ErrorMessages.formatDetailLoadError(SubsonicApiException(50, "   "), resolver),
        )
        assertEquals(
            "res:${R.string.detail_load_error_timeout}",
            ErrorMessages.formatDetailLoadError(RuntimeException(SocketTimeoutException()), resolver),
        )
        assertEquals(
            "res:${R.string.detail_load_error_unreachable}",
            ErrorMessages.formatDetailLoadError(UnknownHostException("nas.local"), resolver),
        )
        assertEquals(
            "res:${R.string.detail_load_error_unreachable}",
            ErrorMessages.formatDetailLoadError(ConnectException("refused"), resolver),
        )
        assertEquals(
            "res:${R.string.detail_load_error_ssl}",
            ErrorMessages.formatDetailLoadError(SSLException("bad cert"), resolver),
        )
        assertEquals(
            "res:${R.string.detail_load_error_network}",
            ErrorMessages.formatDetailLoadError(IOException("io"), resolver),
        )
        assertEquals(
            "res:${R.string.detail_load_error_generic}",
            ErrorMessages.formatDetailLoadError(IllegalStateException("other"), resolver),
        )
    }

    @Test
    fun `formatConnectionError maps connection and validation exceptions to string resources`() {
        assertEquals(
            "res:${R.string.server_settings_auth_error}(40)",
            ErrorMessages.formatConnectionError(SubsonicApiException(40, "Bad"), resolver),
        )
        assertEquals(
            "res:${R.string.server_settings_api_error}(50,Denied)",
            ErrorMessages.formatConnectionError(SubsonicApiException(50, "Denied"), resolver),
        )
        assertEquals(
            "res:${R.string.daily_recommendations_new_source_required}",
            ErrorMessages.formatConnectionError(ServerIdentityConflictException(ServerId("s"), "conflict"), resolver),
        )
        assertEquals(
            "res:${R.string.server_settings_pin_error}",
            ErrorMessages.formatConnectionError(CertificatePinMismatchException("AA", "BB", "CN=x"), resolver),
        )
        assertEquals(
            "res:${R.string.server_settings_pin_conflict_error}",
            ErrorMessages.formatConnectionError(ConflictingCertificatePinException("h:443"), resolver),
        )
        assertEquals(
            "res:${R.string.server_settings_http_error}",
            ErrorMessages.formatConnectionError(InsecureHttpNotAllowedException("http://a"), resolver),
        )
        assertEquals(
            "res:${R.string.server_settings_url_query_fragment_error}",
            ErrorMessages.formatConnectionError(InvalidServerUrlQueryOrFragmentException("https://a?x=1"), resolver),
        )
        assertEquals(
            "res:${R.string.server_settings_duplicate_url_error}",
            ErrorMessages.formatConnectionError(DuplicateServerUrlsException(), resolver),
        )
        assertEquals(
            "res:${R.string.server_settings_connection_error}(IllegalArgumentException)",
            ErrorMessages.formatConnectionError(IllegalArgumentException("x"), resolver),
        )
    }

    @Test
    fun `formatDetailLoadError and formatConnectionError unwrap nested causes with API priority`() {
        // Nested SubsonicApiException inside IOException takes precedence over generic network IO error.
        val wrappedAuthApi = IOException(
            "wrapper",
            SubsonicApiException(SubsonicApiException.ERROR_INVALID_API_KEY, "Invalid API key"),
        )
        assertEquals(
            "res:${R.string.detail_load_error_auth}(${SubsonicApiException.ERROR_INVALID_API_KEY})",
            ErrorMessages.formatDetailLoadError(wrappedAuthApi, resolver),
        )
        assertEquals(
            "res:${R.string.server_settings_auth_error}(${SubsonicApiException.ERROR_INVALID_API_KEY})",
            ErrorMessages.formatConnectionError(wrappedAuthApi, resolver),
        )

        // Nested SSLException inside IOException maps to SSL error before generic network error.
        val wrappedSsl = IOException("tls failed", SSLException("handshake aborted"))
        assertEquals(
            "res:${R.string.detail_load_error_ssl}",
            ErrorMessages.formatDetailLoadError(wrappedSsl, resolver),
        )

        // Nested ServerIdentityConflictException unwraps cleanly in connection error formatter.
        val wrappedConflict = IllegalStateException(
            "outer",
            ServerIdentityConflictException(ServerId("srv-x"), "mismatch"),
        )
        assertEquals(
            "res:${R.string.daily_recommendations_new_source_required}",
            ErrorMessages.formatConnectionError(wrappedConflict, resolver),
        )

        // SubsonicApiException with null/blank message formats cleanly without null text.
        assertEquals(
            "res:${R.string.server_settings_api_error}(50,)",
            ErrorMessages.formatConnectionError(SubsonicApiException(50, ""), resolver),
        )
    }
}
