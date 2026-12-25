package com.amplayer.navidrome.util

import com.amplayer.navidrome.R
import com.amplayer.navidrome.core.common.coroutines.runSuspendCatching
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.network.CertificatePinMismatchException
import com.amplayer.navidrome.core.network.ConflictingCertificatePinException
import com.amplayer.navidrome.core.network.DuplicateServerUrlsException
import com.amplayer.navidrome.core.network.InsecureHttpNotAllowedException
import com.amplayer.navidrome.core.network.InvalidServerUrlQueryOrFragmentException
import com.amplayer.navidrome.core.network.ServerIdentityConflictException
import com.amplayer.navidrome.core.source.PluginErrorCode
import com.amplayer.navidrome.core.source.PluginSourceException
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
    fun `formatDetailLoadError maps plugin and network exceptions to string resources`() {
        assertEquals(
            "res:${R.string.plugin_error_auth_required}",
            ErrorMessages.formatDetailLoadError(PluginSourceException(PluginErrorCode.AUTH_REQUIRED, ""), resolver),
        )
        assertEquals(
            "Wrong creds",
            ErrorMessages.formatDetailLoadError(PluginSourceException(PluginErrorCode.AUTH_REQUIRED, "Wrong creds"), resolver),
        )
        assertEquals(
            "res:${R.string.plugin_error_unavailable}",
            ErrorMessages.formatDetailLoadError(PluginSourceException(PluginErrorCode.UNAVAILABLE, ""), resolver),
        )
        assertEquals(
            "Forbidden",
            ErrorMessages.formatDetailLoadError(PluginSourceException(PluginErrorCode.UNSUPPORTED, "Forbidden"), resolver),
        )
        assertEquals(
            "res:${R.string.plugin_error_unsupported}",
            ErrorMessages.formatDetailLoadError(PluginSourceException(PluginErrorCode.UNSUPPORTED, "   "), resolver),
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
            "Bad",
            ErrorMessages.formatConnectionError(PluginSourceException(PluginErrorCode.AUTH_REQUIRED, "Bad"), resolver),
        )
        assertEquals(
            "res:${R.string.plugin_error_auth_required}",
            ErrorMessages.formatConnectionError(PluginSourceException(PluginErrorCode.AUTH_EXPIRED, "   "), resolver),
        )
        assertEquals(
            "Denied",
            ErrorMessages.formatConnectionError(PluginSourceException(PluginErrorCode.UNSUPPORTED, "Denied"), resolver),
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
    fun `formatDetailLoadError and formatConnectionError unwrap nested causes with plugin priority`() {
        // Nested PluginSourceException inside IOException takes precedence over generic network IO error.
        val wrappedAuthApi = IOException(
            "wrapper",
            PluginSourceException(PluginErrorCode.AUTH_EXPIRED, ""),
        )
        assertEquals(
            "res:${R.string.plugin_error_auth_expired}",
            ErrorMessages.formatDetailLoadError(wrappedAuthApi, resolver),
        )
        assertEquals(
            "res:${R.string.plugin_error_auth_required}",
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

        // PluginSourceException with blank message formats cleanly via error code fallback.
        assertEquals(
            "res:${R.string.server_settings_connection_error}(${PluginErrorCode.UNSUPPORTED.name})",
            ErrorMessages.formatConnectionError(PluginSourceException(PluginErrorCode.UNSUPPORTED, ""), resolver),
        )
    }
}
