package com.amplayer.navidrome.core.subsonic

import com.amplayer.navidrome.core.network.InsecureHttpNotAllowedException
import com.amplayer.navidrome.core.network.InvalidServerUrlQueryOrFragmentException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class SubsonicUrlNormalizerTest {

    @Test
    fun `preserves reverse proxy subpath and collapses duplicate slashes`() {
        val base = SubsonicUrlNormalizer.normalizeBaseUrl(
            rawUrl = "  https://nas.example.com:4533/navidrome///  ",
            allowInsecureHttp = false,
        )
        assertEquals("https://nas.example.com:4533/navidrome", base)

        val endpointUrl = SubsonicUrlNormalizer.buildEndpointUrl(
            baseUrl = "https://nas.example.com:4533/navidrome/",
            endpoint = "getAlbumList2",
            allowInsecureHttp = false,
        )
        assertEquals(
            "https://nas.example.com:4533/navidrome/rest/getAlbumList2",
            endpointUrl.toString(),
        )
    }

    @Test
    fun `preserves nested subpath and strips accidental trailing rest segment`() {
        val url = SubsonicUrlNormalizer.buildEndpointUrl(
            baseUrl = "https://home.example.com/media//navidrome/rest/",
            endpoint = "/rest/ping/",
            allowInsecureHttp = false,
        )
        assertEquals("https://home.example.com/media/navidrome/rest/ping", url.toString())
    }

    @Test
    fun `enforces allowInsecureHttp policy for plaintext http urls`() {
        assertThrows(InsecureHttpNotAllowedException::class.java) {
            SubsonicUrlNormalizer.normalizeBaseUrl(
                rawUrl = "http://192.168.1.50:4533/music/",
                allowInsecureHttp = false,
            )
        }

        val allowed = SubsonicUrlNormalizer.buildEndpointUrl(
            baseUrl = "http://192.168.1.50:4533/music/",
            endpoint = "getOpenSubsonicExtensions",
            allowInsecureHttp = true,
        )
        assertEquals(
            "http://192.168.1.50:4533/music/rest/getOpenSubsonicExtensions",
            allowed.toString(),
        )
    }

    @Test
    fun `preserves explicit default ports including https 443 and keeps omitted ports omitted`() {
        val matrix = listOf(
            "https://music.example.com:443" to "https://music.example.com:443",
            "  https://MUSIC.example.com:443/sub///rest/  " to "https://music.example.com:443/sub",
            "https://[2001:db8::1]:443/navidrome/" to "https://[2001:db8::1]:443/navidrome",
            "https://music.example.com/sub/" to "https://music.example.com/sub",
            "https://music.example.com" to "https://music.example.com",
            "https://[2001:db8::1]/navidrome/" to "https://[2001:db8::1]/navidrome",
            "http://192.168.1.50:80/music/" to "http://192.168.1.50:80/music",
            "http://192.168.1.50/music/" to "http://192.168.1.50/music",
        )
        for ((input, expected) in matrix) {
            val normalized = SubsonicUrlNormalizer.normalizeBaseUrl(input, allowInsecureHttp = true)
            assertEquals("Failed for input=$input", expected, normalized)
            // Normalization must be idempotent when re-applied to persisted URLs.
            assertEquals(expected, SubsonicUrlNormalizer.normalizeBaseUrl(normalized, allowInsecureHttp = true))
        }

        val explicit443Endpoint = SubsonicUrlNormalizer.buildEndpointUrl(
            baseUrl = "https://music.example.com:443/sub",
            endpoint = "ping",
            allowInsecureHttp = false,
        )
        assertEquals("https", explicit443Endpoint.scheme)
        assertEquals("music.example.com", explicit443Endpoint.host)
        assertEquals(443, explicit443Endpoint.port)
        assertEquals("/sub/rest/ping", explicit443Endpoint.encodedPath)

        val implicit443Endpoint = SubsonicUrlNormalizer.buildEndpointUrl(
            baseUrl = "https://music.example.com/sub",
            endpoint = "ping",
            allowInsecureHttp = false,
        )
        assertEquals(explicit443Endpoint, implicit443Endpoint)
    }

    @Test
    fun `rejects query and fragment components as well as embedded credentials`() {
        val queryOrFragmentUrls = listOf(
            "https://music.example.com?a=1",
            "https://music.example.com:443/sub?token=abc",
            "https://music.example.com?",
            "https://music.example.com/app/#/login",
            "https://music.example.com:443/#/login",
            "https://music.example.com#",
            "https://music.example.com/sub?a=1#frag",
        )
        for (url in queryOrFragmentUrls) {
            assertThrows(
                "Expected query/fragment rejection for $url",
                InvalidServerUrlQueryOrFragmentException::class.java,
            ) {
                SubsonicUrlNormalizer.normalizeBaseUrl(url, allowInsecureHttp = true)
            }
        }

        val credentialUrls = listOf(
            "https://user:pass@music.example.com/sub",
            "https://user@music.example.com:443/sub",
        )
        for (url in credentialUrls) {
            assertThrows(
                "Expected credential rejection for $url",
                IllegalArgumentException::class.java,
            ) {
                SubsonicUrlNormalizer.normalizeBaseUrl(url, allowInsecureHttp = true)
            }
        }
    }

    @Test
    fun `computes port-aware canonicalEndpointKey and httpsAuthorityOrNull consistently`() {
        assertEquals(
            SubsonicUrlNormalizer.canonicalEndpointKey("https://music.example.com/sub", allowInsecureHttp = false),
            SubsonicUrlNormalizer.canonicalEndpointKey("https://MUSIC.example.com:443/sub/rest/", allowInsecureHttp = false),
        )
        assertEquals(
            "music.example.com:443",
            SubsonicUrlNormalizer.httpsAuthorityOrNull("https://music.example.com/sub"),
        )
        assertEquals(
            "music.example.com:443",
            SubsonicUrlNormalizer.httpsAuthorityOrNull("https://MUSIC.EXAMPLE.COM:443/sub/rest/"),
        )
        assertEquals(
            "[2001:db8::1]:443",
            SubsonicUrlNormalizer.httpsAuthorityOrNull("https://[2001:db8::1]/sub"),
        )
        assertEquals(
            "[2001:db8::1]:443",
            SubsonicUrlNormalizer.httpsAuthorityOrNull("https://[2001:db8::1]:443/sub"),
        )
        assertEquals(
            "music.example.com:4533",
            SubsonicUrlNormalizer.httpsAuthorityOrNull("https://music.example.com:4533"),
        )
        assertNull(SubsonicUrlNormalizer.httpsAuthorityOrNull("http://192.168.1.10:4533"))
        assertNull(SubsonicUrlNormalizer.httpsAuthorityOrNull("https://music.example.com?a=1"))
        assertNull(SubsonicUrlNormalizer.httpsAuthorityOrNull("not-a-url"))
    }
}
