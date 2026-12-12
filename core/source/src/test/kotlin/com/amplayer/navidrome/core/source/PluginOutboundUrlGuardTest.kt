package com.amplayer.navidrome.core.source

import com.amplayer.navidrome.core.model.ServerId
import java.net.InetAddress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PluginOutboundUrlGuardTest {

    private val publicIp = InetAddress.getByAddress(byteArrayOf(93.toByte(), 184.toByte(), 216.toByte(), 34.toByte()))
    private val loopbackIp = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
    private val rfc1918Ip = InetAddress.getByAddress(byteArrayOf(10, 0, 0, 8))
    private val tunFakeIp = InetAddress.getByAddress(byteArrayOf(198.toByte(), 18.toByte(), 0, 42))

    @Test
    fun `enforces per-plugin allowedHosts schemes ports and DNS-rebinding SSRF blocks`() {
        val restrictedServer = ServerId.forPlugin("restricted_cdn")
        val lanServer = ServerId.forPlugin("lan_bridge")
        val policies = mapOf(
            restrictedServer to PluginNetworkPolicy(
                allowedHosts = listOf("api.music.example", "*.cdn.music.example"),
                allowPrivateNetwork = false,
            ),
            lanServer to PluginNetworkPolicy(
                allowedHosts = listOf("nas.local"),
                allowPrivateNetwork = true,
            ),
        )
        val guard = object : PluginOutboundUrlGuard {
            override fun networkPolicyFor(serverId: ServerId?): PluginNetworkPolicy =
                policies[serverId] ?: PluginNetworkPolicy.UNRESTRICTED
        }

        // Allowed hosts & schemes
        assertEquals(
            HostAccessDecision.ALLOWED,
            guard.checkUrlAccess(restrictedServer, "https", "api.music.example", 443),
        )
        assertEquals(
            HostAccessDecision.ALLOWED,
            guard.checkUrlAccess(restrictedServer, "https", "img.cdn.music.example", 443),
        )
        assertEquals(
            HostAccessDecision.BLOCKED_NOT_IN_ALLOWLIST,
            guard.checkUrlAccess(restrictedServer, "https", "other.example", 443),
        )
        assertEquals(
            HostAccessDecision.INVALID_HOST,
            guard.checkUrlAccess(restrictedServer, "file", "api.music.example", 443),
        )
        assertEquals(
            HostAccessDecision.BLOCKED_PRIVATE_NETWORK,
            guard.checkUrlAccess(restrictedServer, "http", "localhost", 8080),
        )

        // DNS resolution: public IP and TUN Fake-IP for domain pass; loopback / RFC1918 rebinding blocked.
        assertEquals(
            HostAccessDecision.ALLOWED,
            guard.checkResolvedAddresses(restrictedServer, "img.cdn.music.example", listOf(publicIp)),
        )
        assertEquals(
            HostAccessDecision.ALLOWED,
            guard.checkResolvedAddresses(restrictedServer, "img.cdn.music.example", listOf(tunFakeIp)),
        )
        assertEquals(
            HostAccessDecision.BLOCKED_PRIVATE_NETWORK,
            guard.checkResolvedAddresses(restrictedServer, "img.cdn.music.example", listOf(loopbackIp)),
        )
        assertEquals(
            HostAccessDecision.BLOCKED_PRIVATE_NETWORK,
            guard.checkResolvedAddresses(restrictedServer, "img.cdn.music.example", listOf(publicIp, rfc1918Ip)),
        )

        // Explicit allowPrivateNetwork = true permits LAN host on its allowlist, still blocks unallowed host.
        assertEquals(
            HostAccessDecision.ALLOWED,
            guard.checkUrlAccess(lanServer, "http", "nas.local", 4533),
        )
        assertEquals(
            HostAccessDecision.ALLOWED,
            guard.checkResolvedAddresses(lanServer, "nas.local", listOf(rfc1918Ip)),
        )
        assertEquals(
            HostAccessDecision.BLOCKED_NOT_IN_ALLOWLIST,
            guard.checkUrlAccess(lanServer, "http", "other.local", 4533),
        )

        // Null or unknown serverId falls back to UNRESTRICTED (public allowed, private/loopback blocked).
        assertEquals(
            HostAccessDecision.ALLOWED,
            guard.checkUrlAccess(null, "https", "public.example", 443),
        )
        assertEquals(
            HostAccessDecision.BLOCKED_PRIVATE_NETWORK,
            guard.checkUrlAccess(null, "http", "localhost", 80),
        )
    }

    @Test
    fun `attachInternalServerIdHeader overwrites case-insensitive spoofed headers and skips non-plugin servers`() {
        val pluginServer = ServerId.forPlugin("real_plugin")
        val untrusted = mapOf(
            "Referer" to "https://music.example/",
            "x-weilox-internal-server-id" to "plugin:spoofed_other",
            "X-WEILOX-INTERNAL-SERVER-ID" to "plugin:spoofed_two",
        )
        val attached = PluginOutboundUrlGuard.attachInternalServerIdHeader(untrusted, pluginServer)
        assertEquals(2, attached.size)
        assertEquals("https://music.example/", attached["Referer"])
        assertEquals("plugin:real_plugin", attached[INTERNAL_PLUGIN_SERVER_ID_HEADER])
        assertFalse(attached.containsKey("x-weilox-internal-server-id"))

        val subsonicServer = ServerId("subsonic-main")
        val untouched = PluginOutboundUrlGuard.attachInternalServerIdHeader(mapOf("X-Test" to "1"), subsonicServer)
        assertEquals(mapOf("X-Test" to "1"), untouched)
        assertTrue(INTERNAL_PLUGIN_SERVER_ID_HEADER !in untouched)
    }
}
