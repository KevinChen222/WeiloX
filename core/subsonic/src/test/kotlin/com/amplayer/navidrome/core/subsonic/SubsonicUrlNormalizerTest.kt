package com.amplayer.navidrome.core.subsonic

import org.junit.Assert.assertEquals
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
}
