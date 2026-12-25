package com.amplayer.navidrome.ui.plugin

import com.amplayer.navidrome.core.model.EndpointRouteMode
import com.amplayer.navidrome.core.model.EndpointTlsMode
import com.amplayer.navidrome.core.model.ServerEndpoint
import com.amplayer.navidrome.core.source.PluginEndpointListCodec
import com.amplayer.navidrome.core.source.PluginEndpointListConfig
import com.amplayer.navidrome.core.source.PluginEndpointListSpec
import com.amplayer.navidrome.ui.server.ServerEndpointDraft
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PluginEndpointListVariableEditorTest {

    @Test
    fun `decode and encode preserve multi-endpoint URLs route mode HTTP toggle and TOFU pin`() {
        val spec = PluginEndpointListSpec(
            maxEndpoints = 4,
            allowInsecureHttp = true,
            supportsTofuPinning = true,
        )
        val initial = PluginEndpointListConfig(
            routeMode = EndpointRouteMode.PREFER_PINNED,
            preferredEndpointId = "ep-lan",
            endpoints = listOf(
                ServerEndpoint(
                    id = "ep-lan",
                    label = "Home LAN",
                    url = "http://nas.local:4533",
                    allowInsecureHttp = true,
                ),
                ServerEndpoint(
                    id = "ep-wan",
                    label = "Public HTTPS",
                    url = "https://music.example.com",
                    allowInsecureHttp = false,
                    tlsMode = EndpointTlsMode.PINNED_SHA256,
                    pinnedCertSha256 = "AA:BB:CC",
                ),
            ),
        )
        val raw = PluginEndpointListCodec.encode(initial)
        val decoded = decodeEndpointListVariableState(raw, spec)

        assertEquals(EndpointRouteMode.PREFER_PINNED, decoded.routeMode)
        assertEquals("ep-lan", decoded.preferredEndpointId)
        assertEquals(2, decoded.endpoints.size)
        assertEquals("Home LAN", decoded.endpoints[0].label)
        assertTrue(decoded.endpoints[0].allowInsecureHttp)
        assertEquals("AA:BB:CC", decoded.endpoints[1].pinnedCertSha256)

        val reEncoded = encodeEndpointListVariableState(decoded, spec)
        val parsed = requireNotNull(PluginEndpointListCodec.decodeOrNull(reEncoded))
        assertEquals(EndpointRouteMode.PREFER_PINNED, parsed.routeMode)
        assertEquals("ep-lan", parsed.preferredEndpointId)
        assertEquals(2, parsed.endpoints.size)
        assertEquals("http://nas.local:4533", parsed.endpoints[0].url)
        assertEquals("https://music.example.com", parsed.endpoints[1].url)
        assertEquals("AA:BB:CC", parsed.endpoints[1].pinnedCertSha256)
    }

    @Test
    fun `encode enforces maxEndpoints HTTP policy and TOFU pinning spec restrictions`() {
        val restrictedSpec = PluginEndpointListSpec(
            maxEndpoints = 1,
            allowInsecureHttp = false,
            supportsTofuPinning = false,
        )
        val state = EndpointListEditorState(
            routeMode = EndpointRouteMode.AUTO,
            preferredEndpointId = null,
            endpoints = listOf(
                ServerEndpointDraft(
                    id = "ep-1",
                    label = "First",
                    url = "https://one.example.com",
                    allowInsecureHttp = true,
                    tlsMode = EndpointTlsMode.PINNED_SHA256,
                    pinnedCertSha256 = "11:22:33",
                ),
                ServerEndpointDraft(
                    id = "ep-2",
                    label = "Second",
                    url = "https://two.example.com",
                ),
            ),
        )
        val encoded = encodeEndpointListVariableState(state, restrictedSpec)
        val parsed = PluginEndpointListCodec.decodeOrNull(encoded)
        assertNotNull(parsed)
        assertEquals(1, parsed!!.endpoints.size)
        assertEquals("https://one.example.com", parsed.endpoints.single().url)
        assertFalse(parsed.endpoints.single().allowInsecureHttp)
        assertNull(parsed.endpoints.single().pinnedCertSha256)
    }
}
