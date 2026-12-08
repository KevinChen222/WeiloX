package com.amplayer.navidrome.ui

import com.amplayer.navidrome.core.model.AuthMode
import com.amplayer.navidrome.core.model.EndpointNetworkScope
import com.amplayer.navidrome.core.model.EndpointRouteMode
import com.amplayer.navidrome.core.model.ServerConfig
import com.amplayer.navidrome.core.model.ServerEndpoint
import com.amplayer.navidrome.core.model.ServerId
import com.amplayer.navidrome.core.subsonic.ServerDraft
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerDraftIdentityTest {

    private val epLan = ServerEndpoint(
        id = "ep-lan",
        label = "LAN",
        url = "http://192.168.1.10:4533",
        enabled = true,
        allowInsecureHttp = true,
        networkScope = EndpointNetworkScope.WIFI_OR_LAN,
    )
    private val epPublic = ServerEndpoint(
        id = "ep-public",
        label = "Public",
        url = "https://music.example.com",
        enabled = true,
        allowInsecureHttp = false,
        networkScope = EndpointNetworkScope.ANY,
    )
    private val epBackup = ServerEndpoint(
        id = "ep-backup",
        label = "Backup",
        url = "https://backup.example.com",
        enabled = true,
        allowInsecureHttp = false,
        networkScope = EndpointNetworkScope.ANY,
    )

    private val existing = ServerConfig(
        id = ServerId("srv-1"),
        name = "Home NAS",
        primaryUrl = epLan.url,
        fallbackUrls = listOf(epPublic.url),
        username = "alice",
        authMode = AuthMode.SUBSONIC_TOKEN_SALT,
        allowInsecureHttp = true,
        endpoints = listOf(epLan, epPublic),
        routeMode = EndpointRouteMode.AUTO,
    )

    private fun baseDraft() = ServerDraft(
        id = existing.id,
        name = existing.name,
        primaryUrl = epLan.url,
        fallbackUrls = listOf(epPublic.url),
        username = existing.username,
        secret = "",
        authMode = existing.authMode,
        allowInsecureHttp = true,
        endpoints = listOf(epLan, epPublic),
        routeMode = EndpointRouteMode.AUTO,
    )

    @Test
    fun `renaming server returns false`() {
        val draft = baseDraft().copy(name = "Studio NAS")
        assertFalse(draft.changesCredentialsOrIdentityFrom(existing))
    }

    @Test
    fun `reordering adding or removing alternate endpoints while keeping one overlapping URL returns false`() {
        val reordered = baseDraft().copy(
            endpoints = listOf(epPublic, epLan),
            routeMode = EndpointRouteMode.PREFER_PINNED,
            preferredEndpointId = epPublic.id,
        )
        assertFalse(reordered.changesCredentialsOrIdentityFrom(existing))

        val added = baseDraft().copy(endpoints = listOf(epLan, epPublic, epBackup))
        assertFalse(added.changesCredentialsOrIdentityFrom(existing))

        val removedOne = baseDraft().copy(endpoints = listOf(epPublic))
        assertFalse(removedOne.changesCredentialsOrIdentityFrom(existing))
    }

    @Test
    fun `changing endpoint label or network scope returns false`() {
        val updatedMeta = baseDraft().copy(
            endpoints = listOf(
                epLan.copy(label = "Office LAN", networkScope = EndpointNetworkScope.ANY),
                epPublic,
            ),
        )
        assertFalse(updatedMeta.changesCredentialsOrIdentityFrom(existing))
    }

    @Test
    fun `changing username authMode or non-blank secret returns true`() {
        assertTrue(baseDraft().copy(username = "bob").changesCredentialsOrIdentityFrom(existing))
        assertTrue(baseDraft().copy(authMode = AuthMode.OPEN_SUBSONIC_API_KEY).changesCredentialsOrIdentityFrom(existing))
        assertTrue(baseDraft().copy(secret = "new-secret").changesCredentialsOrIdentityFrom(existing))
    }

    @Test
    fun `replacing all endpoint URLs with zero overlap returns true`() {
        val completelyNew = baseDraft().copy(
            primaryUrl = epBackup.url,
            fallbackUrls = emptyList(),
            endpoints = listOf(epBackup),
        )
        assertTrue(completelyNew.changesCredentialsOrIdentityFrom(existing))
    }

    @Test
    fun `legacy primaryUrl and fallbackUrls without explicit endpoints follow overlap rule`() {
        val overlap = baseDraft().copy(
            primaryUrl = epPublic.url,
            fallbackUrls = listOf("https://another.example.com"),
            endpoints = emptyList(),
        )
        assertFalse(overlap.changesCredentialsOrIdentityFrom(existing))

        val disjoint = baseDraft().copy(
            primaryUrl = "https://other.example.com",
            fallbackUrls = emptyList(),
            endpoints = emptyList(),
        )
        assertTrue(disjoint.changesCredentialsOrIdentityFrom(existing))
    }
}
