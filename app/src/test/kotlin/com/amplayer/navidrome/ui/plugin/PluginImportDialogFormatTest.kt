package com.amplayer.navidrome.ui.plugin

import com.amplayer.navidrome.core.source.PluginNetworkPolicy
import com.amplayer.navidrome.core.source.PluginRequestPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class PluginImportDialogFormatTest {

    @Test
    fun normalizeDeclaredDomainsStripsSchemesLeadingDotsPathsAndDeduplicates() {
        val raw = listOf(
            "https://api.example.com/v1/tracks",
            "api.example.com",
            ".API.EXAMPLE.COM",
            "http://cdn.example.com:8080/media",
            "  ",
            "auth.example.com",
            "https://cdn.example.com",
        )
        assertEquals(
            listOf("api.example.com", "cdn.example.com", "auth.example.com"),
            normalizeDeclaredPluginDomains(raw),
        )
    }

    @Test
    fun formatRequestPolicyReturnsNullForDefaultAndConciseSummaryForCustom() {
        assertNull(formatPluginRequestPolicySummary(PluginRequestPolicy.DEFAULT))

        val paced = PluginRequestPolicy(
            maxConcurrentRequests = 3,
            minRequestIntervalMs = 120L,
            respectRetryAfter = true,
        )
        assertEquals("Concurrency ≤ 3 · Interval 120ms", formatPluginRequestPolicySummary(paced))

        val strict = PluginRequestPolicy(
            maxConcurrentRequests = 2,
            minRequestIntervalMs = 250L,
            respectRetryAfter = false,
            allowPreload = false,
            allowDownload = false,
        )
        assertEquals(
            "Concurrency ≤ 2 · Interval 250ms · Ignore 429 Backoff · Preload Disabled · Downloads Disabled",
            formatPluginRequestPolicySummary(strict),
        )
    }

    @Test
    fun formatNetworkPolicyRendersEndpointDerivedLabelWithoutBlankAllowedHostsGap() {
        val derivedPrivateAllowed = PluginNetworkPolicy(
            allowedHosts = emptyList(),
            allowPrivateNetwork = true,
            deriveHostsFromEndpointVariables = true,
        )
        val summaryAllowed = formatPluginNetworkPolicySummary(derivedPrivateAllowed)
        assertEquals("Derived from configured endpoints · Private Network Allowed", summaryAllowed)
        assertFalse(summaryAllowed.contains("Allowed Hosts:"))

        val derivedPrivateBlocked = PluginNetworkPolicy(
            allowedHosts = emptyList(),
            allowPrivateNetwork = false,
            deriveHostsFromEndpointVariables = true,
        )
        assertEquals(
            "Derived from configured endpoints · Private Network Blocked",
            formatPluginNetworkPolicySummary(derivedPrivateBlocked),
        )

        val staticAllowlist = PluginNetworkPolicy(
            allowedHosts = listOf("api.example.com"),
            allowPrivateNetwork = false,
        )
        assertEquals(
            "Allowed Hosts: api.example.com · Private Network Blocked",
            formatPluginNetworkPolicySummary(staticAllowlist),
        )
    }
}
