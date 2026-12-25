package com.amplayer.navidrome.core.source

import com.amplayer.navidrome.core.model.EndpointNetworkScope
import com.amplayer.navidrome.core.model.EndpointRouteMode
import com.amplayer.navidrome.core.model.EndpointTlsMode
import com.amplayer.navidrome.core.model.ServerEndpoint
import com.amplayer.navidrome.core.model.ServerId
import java.net.InetAddress
import kotlinx.collections.immutable.persistentListOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PluginEndpointListAndDynamicPolicyTest {

    private val publicIp = InetAddress.getByAddress(byteArrayOf(93.toByte(), 184.toByte(), 216.toByte(), 34.toByte()))
    private val rfc1918Ip = InetAddress.getByAddress(byteArrayOf(192.toByte(), 168.toByte(), 1, 50))

    @Test
    fun `PluginVariableType parses endpoint_list aliases and PluginEndpointListCodec round-trips deterministically`() {
        assertEquals(PluginVariableType.ENDPOINT_LIST, PluginVariableType.fromWireKey("endpoint_list"))
        assertEquals(PluginVariableType.ENDPOINT_LIST, PluginVariableType.fromWireKey("endpointList"))
        assertEquals(PluginVariableType.ENDPOINT_LIST, PluginVariableType.fromWireKey("endpoints"))
        assertEquals(16, PluginEndpointListSpec(maxEndpoints = 99).clampedMaxEndpoints)
        assertEquals(1, PluginEndpointListSpec(maxEndpoints = 0).clampedMaxEndpoints)

        val config = PluginEndpointListConfig(
            routeMode = EndpointRouteMode.PREFER_PINNED,
            preferredEndpointId = "lan",
            endpoints = listOf(
                ServerEndpoint(
                    id = "lan",
                    label = "Home NAS",
                    url = "http://192.168.1.50:4533/navidrome",
                    enabled = true,
                    allowInsecureHttp = true,
                    tlsMode = EndpointTlsMode.SYSTEM_DEFAULT,
                    networkScope = EndpointNetworkScope.WIFI_OR_LAN,
                ),
                ServerEndpoint(
                    id = "public",
                    label = "Public HTTPS",
                    url = "https://Music.Example.COM:8443/sub",
                    enabled = true,
                    allowInsecureHttp = false,
                    tlsMode = EndpointTlsMode.PINNED_SHA256,
                    pinnedCertSha256 = "AA:BB:CC",
                    networkScope = EndpointNetworkScope.ANY,
                ),
                ServerEndpoint(
                    id = "disabled_ipv6",
                    label = "Disabled IPv6",
                    url = "https://[2001:db8::1]:4533",
                    enabled = false,
                ),
            ),
        )

        val encoded = PluginEndpointListCodec.encode(config)
        val decoded = PluginEndpointListCodec.decodeOrNull(encoded)
        assertNotNull(decoded)
        assertEquals(config, decoded)

        assertEquals(
            setOf("192.168.1.50", "music.example.com", "2001:db8::1"),
            PluginEndpointListCodec.extractExactHosts(decoded!!, enabledOnly = false),
        )
        assertEquals(
            setOf("192.168.1.50", "music.example.com"),
            PluginEndpointListCodec.extractExactHosts(decoded, enabledOnly = true),
        )

        assertNull(PluginEndpointListCodec.decodeOrNull(null))
        assertNull(PluginEndpointListCodec.decodeOrNull("   "))
        assertNull(PluginEndpointListCodec.decodeOrNull("{malformed"))

        val authSpec = PluginAuthSpec(
            userVariables = persistentListOf(
                PluginUserVariableSpec(
                    key = "endpoints",
                    name = "Endpoints",
                    type = PluginVariableType.ENDPOINT_LIST,
                    endpointListSpec = PluginEndpointListSpec(maxEndpoints = 8),
                ),
            ),
        )
        assertEquals(
            setOf("192.168.1.50", "music.example.com"),
            PluginEndpointListCodec.extractExactHostsFromVariables(
                authSpec = authSpec,
                userVariables = mapOf("endpoints" to encoded),
                enabledOnly = true,
            ),
        )
    }

    @Test
    fun `deriveHostsFromEndpointVariables fails closed when zero endpoints are configured`() {
        val policy = PluginNetworkPolicy(
            allowedHosts = emptyList(),
            allowPrivateNetwork = true,
            deriveHostsFromEndpointVariables = true,
        )
        assertTrue(policy.hasExplicitHostAllowlist)
        assertTrue(policy.isRestricted)
        assertFalse(policy.allowsAnyPublicHost)

        val effectiveEmpty = policy.resolveEffectiveForInstance(emptySet())
        assertTrue(effectiveEmpty.strictEmptyAllowlist)
        assertFalse(effectiveEmpty.isHostAllowed("music.example.com"))
        assertFalse(effectiveEmpty.isHostAllowed("192.168.1.50"))
        assertFalse(effectiveEmpty.isPrivateNetworkAllowedForHost("192.168.1.50"))
        assertEquals(
            HostAccessDecision.BLOCKED_NOT_IN_ALLOWLIST,
            effectiveEmpty.checkHostAccess("music.example.com"),
        )
        assertEquals(
            HostAccessDecision.BLOCKED_NOT_IN_ALLOWLIST,
            effectiveEmpty.checkHostAccess("192.168.1.50"),
        )
    }

    @Test
    fun `scoped SSRF allows exact user endpoints including LAN and blocks unconfigured private targets and DNS rebinding`() {
        val policy = PluginNetworkPolicy(
            allowedHosts = listOf("cdn.example.com"),
            allowPrivateNetwork = false,
            deriveHostsFromEndpointVariables = true,
        )
        val effective = policy.resolveEffectiveForInstance(
            userEndpointHosts = listOf("192.168.1.50", "NAS.HOME.ARPA", "*.wildcard.rejected.example"),
        )
        assertEquals(setOf("192.168.1.50", "nas.home.arpa"), effective.userEndpointHosts)

        assertTrue(effective.isHostAllowed("192.168.1.50"))
        assertTrue(effective.isPrivateNetworkAllowedForHost("192.168.1.50"))
        assertEquals(HostAccessDecision.ALLOWED, effective.checkHostAccess("192.168.1.50", listOf(rfc1918Ip)))

        // Split-horizon DNS for an explicit user endpoint host is allowed.
        assertEquals(HostAccessDecision.ALLOWED, effective.checkHostAccess("nas.home.arpa", listOf(rfc1918Ip)))

        // Static public host allows public IP but still blocks private DNS rebinding.
        assertEquals(HostAccessDecision.ALLOWED, effective.checkHostAccess("cdn.example.com", listOf(publicIp)))
        assertEquals(
            HostAccessDecision.BLOCKED_PRIVATE_NETWORK,
            effective.checkHostAccess("cdn.example.com", listOf(rfc1918Ip)),
        )

        // Unconfigured private IP or arbitrary domain stays blocked.
        assertEquals(HostAccessDecision.BLOCKED_PRIVATE_NETWORK, effective.checkHostAccess("10.0.0.1"))
        assertEquals(HostAccessDecision.BLOCKED_NOT_IN_ALLOWLIST, effective.checkHostAccess("evil.example.com"))
    }

    @Test
    fun `PluginInstallSecurityDelta flags deriveHostsFromEndpointVariables escalation from false to true`() {
        val existing = InstalledPlugin(
            pluginId = "selfhosted.demo",
            serverId = ServerId.forPlugin("selfhosted.demo"),
            name = "SelfHosted",
            version = "1.0.0",
            networkPolicy = PluginNetworkPolicy(
                allowedHosts = listOf("api.example.com"),
                allowPrivateNetwork = false,
                deriveHostsFromEndpointVariables = false,
            ),
            contentSha256 = "aaa",
        )
        val incoming = PluginPreviewInfo(
            pluginId = "selfhosted.demo",
            name = "SelfHosted",
            version = "1.1.0",
            networkPolicy = PluginNetworkPolicy(
                allowedHosts = listOf("api.example.com"),
                allowPrivateNetwork = false,
                deriveHostsFromEndpointVariables = true,
            ),
            sourceCode = "module.exports = {};",
            sha256Digest = "bbb",
        )

        val delta = PluginInstallSecurityDelta.evaluate(existing, incoming)
        assertTrue(delta.networkDiff.enabledEndpointDerivedHosts)
        assertTrue(delta.networkDiff.requiresConfirmation)
        assertTrue(PluginSecurityTrigger.NETWORK_SCOPE_EXPANDED in delta.triggers)
        assertTrue(delta.requiresReconfirmation)
    }

    @Test
    fun `PluginEffectiveNetworkPolicyRegistry isolates effective policies per plugin scopeKey`() {
        val registry = PluginEffectiveNetworkPolicyRegistry()
        val wrapped = registry.wrap(PluginOutboundUrlGuard.DEFAULT)

        val instA = ServerId.forPlugin("weilox.navidrome@home")
        val instB = ServerId.forPlugin("weilox.navidrome@office")
        val basePolicy = PluginNetworkPolicy(deriveHostsFromEndpointVariables = true)

        registry.update("weilox.navidrome@home", basePolicy.resolveEffectiveForInstance(listOf("192.168.1.50")))
        registry.update("weilox.navidrome@office", basePolicy.resolveEffectiveForInstance(listOf("10.20.30.40")))

        assertEquals(HostAccessDecision.ALLOWED, wrapped.checkUrlAccess(instA, "http", "192.168.1.50", 4533))
        assertEquals(HostAccessDecision.BLOCKED_PRIVATE_NETWORK, wrapped.checkUrlAccess(instA, "http", "10.20.30.40", 4533))
        assertEquals(HostAccessDecision.ALLOWED, wrapped.checkUrlAccess(instB, "http", "10.20.30.40", 4533))
        assertEquals(HostAccessDecision.BLOCKED_PRIVATE_NETWORK, wrapped.checkUrlAccess(instB, "http", "192.168.1.50", 4533))

        registry.remove("weilox.navidrome@home")
        assertNull(registry.get("weilox.navidrome@home"))
    }
}
