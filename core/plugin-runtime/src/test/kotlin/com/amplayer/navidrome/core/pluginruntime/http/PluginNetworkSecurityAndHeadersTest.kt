package com.amplayer.navidrome.core.pluginruntime.http

import com.amplayer.navidrome.core.pluginruntime.security.AesGcmJvmPluginSecretCipher
import com.amplayer.navidrome.core.pluginruntime.security.PluginCookieJarRegistry
import com.amplayer.navidrome.core.pluginruntime.security.PluginEncryptedFileStore
import com.amplayer.navidrome.core.source.PluginNetworkPolicy
import com.amplayer.navidrome.core.source.PluginRequestHeaderKind
import com.amplayer.navidrome.core.source.PluginRequestHeaderRule
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.file.Files
import java.util.Collections
import javax.net.SocketFactory
import kotlinx.coroutines.runBlocking
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Clean-room unit tests for P0-1 (network allowlist, per-hop redirect verification, SSRF
 * private/loopback/link-local & DNS-rebinding protection, cross-host sensitive header stripping)
 * and P0-2 (`PluginRequestHeadersMatcher` rule validation, placeholder substitution, `{size}` cover
 * templating, and stream header override merging).
 */
class PluginNetworkSecurityAndHeadersTest {

    private lateinit var tempDir: File
    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("plugin_sec_test").toFile()
        server = MockWebServer()
    }

    @After
    fun tearDown() {
        runCatching { server.shutdown() }
        tempDir.deleteRecursively()
    }

    @Test
    fun `blocks private, loopback, and link-local addresses by default unless allowPrivateNetwork is true`() =
        runBlocking {
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse =
                    MockResponse().setResponseCode(200).setBody("lan-ok")
            }
            server.start()

            val store = PluginEncryptedFileStore(tempDir, AesGcmJvmPluginSecretCipher())
            val proxy = OkHttpPluginHttpProxy(PluginCookieJarRegistry(store))

            val blockedUrls = listOf(
                "http://127.0.0.1:${server.port}/secret",
                "http://localhost:${server.port}/secret",
                "http://[::1]:${server.port}/secret",
                "http://169.254.169.254/latest/meta-data/",
                "http://10.0.0.1/internal",
                "http://172.16.0.5/internal",
                "http://192.168.1.1/admin",
                "http://198.18.1.147/fake-ip-literal",
                "http://198.19.0.1/fake-ip-literal",
            )
            for (url in blockedUrls) {
                val res = proxy.execute(PluginHttpRequest(pluginId = "p_strict", url = url))
                assertEquals("Expected SSRF block for $url", 0, res.status)
                val err = res.error
                assertNotNull("Expected error message for $url", err)
                assertTrue(
                    "Expected private/SSRF error for $url, got $err",
                    err!!.contains("private", ignoreCase = true) || err.contains("SSRF", ignoreCase = true),
                )
            }
            assertEquals(0, server.requestCount)

            // Explicitly granting allowPrivateNetwork permits LAN / loopback access.
            proxy.updatePluginNetworkPolicy(
                "p_lan",
                PluginNetworkPolicy(allowedHosts = listOf("localhost", "127.0.0.1"), allowPrivateNetwork = true),
            )
            val okRes = proxy.execute(
                PluginHttpRequest(pluginId = "p_lan", url = "http://127.0.0.1:${server.port}/secret"),
            )
            assertEquals(200, okRes.status)
            assertEquals("lan-ok", okRes.bodyText)
        }

    @Test
    fun `blocks DNS rebinding to private IPs while allowing TUN Fake-IP 198_18 resolution for public domain names`() =
        runBlocking {
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse =
                    MockResponse().setResponseCode(200).setBody("fake-ip-proxy-ok")
            }
            server.start()

            val fakeIpBytes = byteArrayOf(198.toByte(), 18, 1, 147.toByte())
            val customDns = Dns { hostname ->
                when (hostname) {
                    "example.com" -> listOf(InetAddress.getByAddress(hostname, fakeIpBytes))
                    "rebind-meta.example.com" -> listOf(InetAddress.getByAddress(byteArrayOf(169.toByte(), 254.toByte(), 169.toByte(), 254.toByte())))
                    "rebind-loop.example.com" -> listOf(InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)))
                    "rebind-lan10.example.com" -> listOf(InetAddress.getByAddress(byteArrayOf(10, 0, 0, 1)))
                    "rebind-lan192.example.com" -> listOf(InetAddress.getByAddress(byteArrayOf(192.toByte(), 168.toByte(), 1, 1)))
                    else -> Dns.SYSTEM.lookup(hostname)
                }
            }
            // Route synthetic TUN Fake-IP socket connects to local MockWebServer so the test runs
            // end-to-end through OkHttp's real Dns + ConnectInterceptor stack without external I/O.
            val tunRedirectSocketFactory = object : SocketFactory() {
                private val delegate = getDefault()
                override fun createSocket(): Socket = object : Socket() {
                    override fun connect(endpoint: java.net.SocketAddress?, timeout: Int) {
                        val inet = endpoint as? InetSocketAddress
                        if (inet?.address?.hostAddress == "198.18.1.147") {
                            super.connect(InetSocketAddress(server.hostName, server.port), timeout)
                        } else {
                            super.connect(endpoint, timeout)
                        }
                    }
                }
                override fun createSocket(host: String?, port: Int): Socket = delegate.createSocket(host, port)
                override fun createSocket(host: String?, port: Int, localHost: InetAddress?, localPort: Int): Socket =
                    delegate.createSocket(host, port, localHost, localPort)
                override fun createSocket(host: InetAddress?, port: Int): Socket = delegate.createSocket(host, port)
                override fun createSocket(address: InetAddress?, port: Int, localAddress: InetAddress?, localPort: Int): Socket =
                    delegate.createSocket(address, port, localAddress, localPort)
            }

            val store = PluginEncryptedFileStore(tempDir, AesGcmJvmPluginSecretCipher())
            val proxy = OkHttpPluginHttpProxy(
                cookieJarRegistry = PluginCookieJarRegistry(store),
                baseClient = OkHttpClient.Builder().socketFactory(tunRedirectSocketFactory).build(),
                dns = customDns,
            )
            proxy.updatePluginNetworkPolicy(
                "p_rebind",
                PluginNetworkPolicy(allowedHosts = listOf("example.com", "*.example.com"), allowPrivateNetwork = false),
            )

            // 1. Public domain resolved to TUN Fake-IP 198.18.1.147 is ALLOWED (Clash/Mihomo/sing-box).
            val fakeIpRes = proxy.execute(
                PluginHttpRequest(pluginId = "p_rebind", url = "http://example.com:${server.port}/test.js"),
            )
            assertEquals("Expected TUN Fake-IP public domain fetch to succeed, got ${fakeIpRes.error}", 200, fakeIpRes.status)
            assertEquals("fake-ip-proxy-ok", fakeIpRes.bodyText)

            // 2. Literal 198.18.1.147 host remains BLOCKED even for installer / unrestricted plugin.
            val literalFakeIpRes = proxy.execute(
                PluginHttpRequest(pluginId = "_installer", url = "http://198.18.1.147:${server.port}/test.js"),
            )
            assertEquals(0, literalFakeIpRes.status)
            assertTrue("Expected literal 198.18 block, got ${literalFakeIpRes.error}", literalFakeIpRes.error!!.contains("SSRF", ignoreCase = true))

            // 3. DNS rebinding to loopback, RFC1918, and link-local metadata remains strictly BLOCKED.
            for (rebindHost in listOf(
                "rebind-meta.example.com",
                "rebind-loop.example.com",
                "rebind-lan10.example.com",
                "rebind-lan192.example.com",
            )) {
                val res = proxy.execute(
                    PluginHttpRequest(pluginId = "p_rebind", url = "https://$rebindHost/data"),
                )
                assertEquals("Expected DNS SSRF block for $rebindHost", 0, res.status)
                assertTrue("Expected DNS SSRF error for $rebindHost, got ${res.error}", res.error!!.contains("SSRF", ignoreCase = true))
            }
        }

    @Test
    fun `enforces host allowlist on initial request and every 301 302 303 307 308 redirect hop`() =
        runBlocking {
            val hitPaths = Collections.synchronizedList(mutableListOf<String>())
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val path = request.path.orEmpty()
                    hitPaths.add(path)
                    return when (path) {
                        "/hop-to-disallowed-ip" -> MockResponse()
                            .setResponseCode(302)
                            .addHeader("Location", "http://127.0.0.1:${server.port}/secret-ip")
                        "/hop-to-evil-domain" -> MockResponse()
                            .setResponseCode(307)
                            .addHeader("Location", "https://evil.other.example.com/steal")
                        "/hop-same-allowed" -> MockResponse()
                            .setResponseCode(301)
                            .addHeader("Location", "http://localhost:${server.port}/final-ok")
                        "/final-ok" -> MockResponse().setResponseCode(200).setBody("allowed-final")
                        else -> MockResponse().setResponseCode(200).setBody("unexpected")
                    }
                }
            }
            server.start()

            val store = PluginEncryptedFileStore(tempDir, AesGcmJvmPluginSecretCipher())
            val proxy = OkHttpPluginHttpProxy(PluginCookieJarRegistry(store))
            proxy.updatePluginNetworkPolicy(
                "p_allow",
                PluginNetworkPolicy(allowedHosts = listOf("localhost"), allowPrivateNetwork = true),
            )

            // 1. Initial request to disallowed host blocked before connecting.
            val directBlocked = proxy.execute(
                PluginHttpRequest(pluginId = "p_allow", url = "http://127.0.0.1:${server.port}/secret-ip"),
            )
            assertEquals(0, directBlocked.status)
            assertTrue(directBlocked.error!!.contains("allowedHosts", ignoreCase = true))
            assertFalse(hitPaths.contains("/secret-ip"))

            // 2. 302 redirect from allowed `localhost` to disallowed `127.0.0.1` is blocked on the hop.
            val hopBlocked = proxy.execute(
                PluginHttpRequest(pluginId = "p_allow", url = "http://localhost:${server.port}/hop-to-disallowed-ip"),
            )
            assertEquals(0, hopBlocked.status)
            assertTrue(hopBlocked.error!!.contains("allowedHosts", ignoreCase = true))
            assertFalse("Redirect target /secret-ip must never be contacted", hitPaths.contains("/secret-ip"))

            // 3. 307 redirect to external disallowed domain is blocked on the hop.
            val externalHopBlocked = proxy.execute(
                PluginHttpRequest(pluginId = "p_allow", url = "http://localhost:${server.port}/hop-to-evil-domain"),
            )
            assertEquals(0, externalHopBlocked.status)
            assertTrue(externalHopBlocked.error!!.contains("allowedHosts", ignoreCase = true))

            // 4. 301 redirect staying within allowed `localhost` succeeds cleanly.
            val allowedRedirect = proxy.execute(
                PluginHttpRequest(pluginId = "p_allow", url = "http://localhost:${server.port}/hop-same-allowed"),
            )
            assertEquals(200, allowedRedirect.status)
            assertEquals("allowed-final", allowedRedirect.bodyText)
        }

    @Test
    fun `strips Authorization and Cookie on cross-host redirects while preserving on same-host redirects`() =
        runBlocking {
            val observedHeadersByPath = Collections.synchronizedMap(LinkedHashMap<String, Map<String, String?>>())
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val path = request.path.orEmpty()
                    observedHeadersByPath[path] = mapOf(
                        "Authorization" to request.getHeader("Authorization"),
                        "Proxy-Authorization" to request.getHeader("Proxy-Authorization"),
                        "Cookie" to request.getHeader("Cookie"),
                        "X-Custom" to request.getHeader("X-Custom"),
                    )
                    return when (path) {
                        "/start-cross" -> MockResponse()
                            .setResponseCode(302)
                            .addHeader("Location", "http://127.0.0.1:${server.port}/target-cross")
                        "/start-same" -> MockResponse()
                            .setResponseCode(302)
                            .addHeader("Location", "http://localhost:${server.port}/target-same")
                        else -> MockResponse().setResponseCode(200).setBody("done")
                    }
                }
            }
            server.start()

            val store = PluginEncryptedFileStore(tempDir, AesGcmJvmPluginSecretCipher())
            val cookieRegistry = PluginCookieJarRegistry(store)
            cookieRegistry.cookieJarFor("p_redir").importCookies(
                cookiesByDomain = mapOf(
                    "localhost" to mapOf("JAR_SID" to "jar_secret"),
                    "127.0.0.1" to mapOf("JAR_SID" to "jar_secret_ip"),
                ),
            )
            val proxy = OkHttpPluginHttpProxy(cookieRegistry)
            proxy.updatePluginNetworkPolicy(
                "p_redir",
                PluginNetworkPolicy(allowedHosts = listOf("localhost", "127.0.0.1"), allowPrivateNetwork = true),
            )

            // Cross-host redirect: localhost -> 127.0.0.1 MUST strip Authorization, Proxy-Authorization, Cookie.
            val crossRes = proxy.execute(
                PluginHttpRequest(
                    pluginId = "p_redir",
                    url = "http://localhost:${server.port}/start-cross",
                    headers = mapOf(
                        "Authorization" to "Bearer top_secret",
                        "Proxy-Authorization" to "Basic proxy_secret",
                        "Cookie" to "EXPLICIT=val1",
                        "X-Custom" to "keep-me",
                    ),
                ),
            )
            assertEquals(200, crossRes.status)
            assertEquals("Bearer top_secret", observedHeadersByPath["/start-cross"]?.get("Authorization"))
            assertTrue(observedHeadersByPath["/start-cross"]?.get("Cookie")?.contains("EXPLICIT=val1") == true)
            assertNull("Authorization must be stripped cross-host", observedHeadersByPath["/target-cross"]?.get("Authorization"))
            assertNull("Proxy-Authorization must be stripped cross-host", observedHeadersByPath["/target-cross"]?.get("Proxy-Authorization"))
            assertNull("Cookie must be stripped cross-host", observedHeadersByPath["/target-cross"]?.get("Cookie"))
            assertEquals("keep-me", observedHeadersByPath["/target-cross"]?.get("X-Custom"))

            // Same-host redirect: localhost -> localhost preserves Authorization & Cookie.
            val sameRes = proxy.execute(
                PluginHttpRequest(
                    pluginId = "p_redir",
                    url = "http://localhost:${server.port}/start-same",
                    headers = mapOf(
                        "Authorization" to "Bearer top_secret",
                        "Cookie" to "EXPLICIT=val1",
                    ),
                ),
            )
            assertEquals(200, sameRes.status)
            assertEquals("Bearer top_secret", observedHeadersByPath["/target-same"]?.get("Authorization"))
            assertTrue(observedHeadersByPath["/target-same"]?.get("Cookie")?.contains("EXPLICIT=val1") == true)
        }

    @Test
    fun `requestHeaders matcher validates forbidden headers, CRLF, wildcard star, scope, placeholders, and size template`() {
        val policy = PluginNetworkPolicy(
            allowedHosts = listOf("img.example.com", "*.cdn.example.com"),
            allowPrivateNetwork = false,
        )
        val rawRules = listOf(
            // Valid rule with mixed safe & unsafe headers
            PluginRequestHeaderRule(
                hosts = listOf("img.example.com", "*.cdn.example.com", "*", "evil.other.com"),
                kinds = setOf(PluginRequestHeaderKind.IMAGE, PluginRequestHeaderKind.AUDIO),
                headers = mapOf(
                    "Referer" to "https://example.com/",
                    "Authorization" to "Bearer {var:apiToken}",
                    "X-Device" to "{storage:deviceId}",
                    "Host" to "spoof.example.com",
                    "Content-Length" to "999",
                    "X-Injected" to "ok\r\nX-Evil: 1",
                ),
            ),
            // Rule completely out of scope -> dropped
            PluginRequestHeaderRule(
                hosts = listOf("outside.example.org"),
                kinds = setOf(PluginRequestHeaderKind.IMAGE),
                headers = mapOf("Referer" to "https://outside.example.org/"),
            ),
        )

        val validated = PluginRequestHeadersMatcher.validateRules(
            rawRules = rawRules,
            declaredDomains = listOf("img.example.com"),
            networkPolicy = policy,
        )
        assertEquals(1, validated.rules.size)
        val rule = validated.rules.single()
        assertEquals(listOf("img.example.com", "*.cdn.example.com"), rule.hosts)
        assertEquals(setOf("Referer", "Authorization", "X-Device"), rule.headers.keys)
        assertTrue(validated.warnings.size >= 4)

        // When variables/storage are missing, templated headers are omitted cleanly while static Referer remains.
        val anonymousHeaders = PluginRequestHeadersMatcher.resolveHeaders(
            url = "https://img.example.com/art/1.jpg",
            kind = PluginRequestHeaderKind.IMAGE,
            rules = validated.rules,
            userVariables = emptyMap(),
            storageLookup = { null },
        )
        assertEquals(mapOf("Referer" to "https://example.com/"), anonymousHeaders)

        // When populated, both {var:...} and {storage:...} resolve cleanly on subdomain wildcard.
        val authedHeaders = PluginRequestHeadersMatcher.resolveHeaders(
            url = "https://edge1.cdn.example.com/stream/1.flac",
            kind = PluginRequestHeaderKind.AUDIO,
            rules = validated.rules,
            userVariables = mapOf("apiToken" to "tok_abc"),
            storageLookup = { k -> if (k == "deviceId") "dev_42" else null },
        )
        assertEquals(
            mapOf(
                "Referer" to "https://example.com/",
                "Authorization" to "Bearer tok_abc",
                "X-Device" to "dev_42",
            ),
            authedHeaders,
        )

        // Poisoned CR/LF inside a userVariable is still blocked at runtime.
        val poisonedHeaders = PluginRequestHeadersMatcher.resolveHeaders(
            url = "https://img.example.com/art/1.jpg",
            kind = PluginRequestHeaderKind.IMAGE,
            rules = validated.rules,
            userVariables = mapOf("apiToken" to "abc\r\nX-Pwn: 1"),
        )
        assertFalse(poisonedHeaders.containsKey("Authorization"))

        // Plugin stream headers override declarative defaults case-insensitively.
        val merged = PluginRequestHeadersMatcher.mergeHeaders(
            defaults = mapOf("Referer" to "https://default.example.com/", "X-Device" to "dev_42"),
            overrides = mapOf("referer" to "https://override.example.com/"),
        )
        assertEquals("https://override.example.com/", merged["referer"])
        assertNull(merged["Referer"])
        assertEquals("dev_42", merged["X-Device"])

        // {size} and %7Bsize%7D cover templating.
        assertEquals(
            "https://img.example.com/pic.jpg?param=400y400",
            PluginRequestHeadersMatcher.substituteArtworkSize("https://img.example.com/pic.jpg?param={size}y%7Bsize%7D", 400),
        )
        assertEquals(
            "https://img.example.com/pic.jpg?w=640",
            PluginRequestHeadersMatcher.substituteArtworkSize("https://img.example.com/pic.jpg?w={size}", null),
        )
    }
}
