package com.amplayer.navidrome.core.source

import com.amplayer.navidrome.core.model.ServerId
import kotlinx.collections.immutable.persistentListOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PluginInstallSecurityDeltaTest {

    @Test
    fun `new install reports isNewInstall with no reconfirmation triggers`() {
        val preview = basePreview()
        val delta = PluginInstallSecurityDelta.evaluate(existing = null, incoming = preview)

        assertTrue(delta.isNewInstall)
        assertFalse(delta.isContentUnchanged)
        assertTrue(delta.triggers.isEmpty())
        assertFalse(delta.requiresReconfirmation)
        assertTrue(delta.requiresConfirmation)
    }

    @Test
    fun `safe upgrade with unchanged permissions triggers nothing`() {
        val existing = baseInstalled(version = "1.0.0", contentSha256 = "aaa111")
        val incoming = basePreview(version = "1.1.0", sha256Digest = "bbb222")

        val delta = PluginInstallSecurityDelta.evaluate(existing, incoming)

        assertFalse(delta.isNewInstall)
        assertFalse(delta.isContentUnchanged)
        assertTrue(delta.triggers.isEmpty())
        assertFalse(delta.requiresReconfirmation)
        assertFalse(delta.requiresConfirmation)
    }

    @Test
    fun `isContentUnchanged compares trimmed digests case-insensitively`() {
        val existing = baseInstalled(contentSha256 = "  ABCDEF0123456789  ")
        assertTrue(PluginInstallSecurityDelta.isContentUnchanged(existing, "abcdef0123456789"))
        assertTrue(PluginInstallSecurityDelta.isContentUnchanged(existing, basePreview(sha256Digest = "abcdef0123456789")))
        assertFalse(PluginInstallSecurityDelta.isContentUnchanged(existing, "0000000000000000"))
        assertFalse(PluginInstallSecurityDelta.isContentUnchanged(null, "abcdef0123456789"))
        assertFalse(PluginInstallSecurityDelta.isContentUnchanged(baseInstalled(contentSha256 = null), "abcdef0123456789"))
        assertFalse(PluginInstallSecurityDelta.isContentUnchanged(existing, "   "))
    }

    @Test
    fun `detects NETWORK_SCOPE_EXPANDED on added domains, dropped allowlist, or private network relaxation`() {
        val existing = baseInstalled(
            declaredDomains = listOf("api.example.com"),
            networkPolicy = PluginNetworkPolicy(allowedHosts = listOf("api.example.com"), allowPrivateNetwork = false),
        )

        val addedDomainDelta = PluginInstallSecurityDelta.evaluate(
            existing,
            basePreview(
                declaredDomains = listOf("api.example.com", "cdn.evil.com"),
                networkPolicy = PluginNetworkPolicy(allowedHosts = listOf("api.example.com", "cdn.evil.com")),
            ),
        )
        assertEquals(setOf(PluginSecurityTrigger.NETWORK_SCOPE_EXPANDED), addedDomainDelta.triggers)
        assertTrue("cdn.evil.com" in addedDomainDelta.networkDiff.addedDomains)

        val relaxedPrivateDelta = PluginInstallSecurityDelta.evaluate(
            existing,
            basePreview(
                declaredDomains = listOf("api.example.com"),
                networkPolicy = PluginNetworkPolicy(allowedHosts = listOf("api.example.com"), allowPrivateNetwork = true),
            ),
        )
        assertEquals(setOf(PluginSecurityTrigger.NETWORK_SCOPE_EXPANDED), relaxedPrivateDelta.triggers)
        assertTrue(relaxedPrivateDelta.networkDiff.relaxedPrivateNetwork)

        val droppedAllowlistDelta = PluginInstallSecurityDelta.evaluate(
            existing,
            basePreview(
                declaredDomains = listOf("api.example.com"),
                networkPolicy = PluginNetworkPolicy.UNRESTRICTED,
            ),
        )
        assertEquals(setOf(PluginSecurityTrigger.NETWORK_SCOPE_EXPANDED), droppedAllowlistDelta.triggers)
        assertTrue("*" in droppedAllowlistDelta.networkDiff.addedDomains)

        val tightenedDelta = PluginInstallSecurityDelta.evaluate(
            baseInstalled(
                declaredDomains = listOf("api.example.com", "cdn.example.com"),
                networkPolicy = PluginNetworkPolicy(allowedHosts = listOf("*.example.com"), allowPrivateNetwork = true),
            ),
            basePreview(
                declaredDomains = listOf("api.example.com"),
                networkPolicy = PluginNetworkPolicy(allowedHosts = listOf("api.example.com"), allowPrivateNetwork = false),
            ),
        )
        assertTrue(tightenedDelta.triggers.isEmpty())
    }

    @Test
    fun `detects SENSITIVE_CAPABILITY_OR_HEADERS_ADDED for kind change, write or auth caps, and expanded headers`() {
        val existing = baseInstalled(
            kind = PluginKind.PRIMARY,
            capabilities = SourceCapabilities.PLUGIN_DEFAULT,
            requestHeaders = listOf(
                PluginRequestHeaderRule(
                    hosts = listOf("*.cdn.example.com"),
                    kinds = setOf(PluginRequestHeaderKind.IMAGE),
                    headers = mapOf("Referer" to "https://example.com/"),
                ),
            ),
        )

        val kindDelta = PluginInstallSecurityDelta.evaluate(
            existing,
            basePreview(kind = PluginKind.LX_ENHANCER, requestHeaders = existing.requestHeaders),
        )
        assertTrue(PluginSecurityTrigger.SENSITIVE_CAPABILITY_OR_HEADERS_ADDED in kindDelta.triggers)
        assertTrue(kindDelta.kindChanged)

        val capDelta = PluginInstallSecurityDelta.evaluate(
            existing,
            basePreview(
                capabilities = SourceCapabilities.PLUGIN_DEFAULT.copy(
                    supportsUserAuth = true,
                    supportsPlaylistCreate = true,
                    supportsSongLikeMutation = true,
                    supportsSongRating = true,
                ),
                requestHeaders = existing.requestHeaders,
            ),
        )
        assertEquals(setOf(PluginSecurityTrigger.SENSITIVE_CAPABILITY_OR_HEADERS_ADDED), capDelta.triggers)
        assertTrue("supportsUserAuth" in capDelta.addedCapabilities)
        assertTrue("supportsPlaylistCreate" in capDelta.addedCapabilities)
        assertTrue("supportsSongLikeMutation" in capDelta.addedCapabilities)
        assertTrue("supportsSongRating" in capDelta.addedCapabilities)

        val benignReadCapDelta = PluginInstallSecurityDelta.evaluate(
            existing,
            basePreview(
                capabilities = SourceCapabilities.PLUGIN_DEFAULT.copy(
                    supportsLyrics = true,
                    supportsArtistInfo = true,
                    supportsSearchSuggestions = true,
                ),
                requestHeaders = existing.requestHeaders,
            ),
        )
        assertTrue(benignReadCapDelta.triggers.isEmpty())

        val expandedKindHeaderDelta = PluginInstallSecurityDelta.evaluate(
            existing,
            basePreview(
                requestHeaders = listOf(
                    PluginRequestHeaderRule(
                        hosts = listOf("*.cdn.example.com"),
                        kinds = setOf(PluginRequestHeaderKind.IMAGE, PluginRequestHeaderKind.AUDIO),
                        headers = mapOf("Referer" to "https://example.com/"),
                    ),
                ),
            ),
        )
        assertEquals(setOf(PluginSecurityTrigger.SENSITIVE_CAPABILITY_OR_HEADERS_ADDED), expandedKindHeaderDelta.triggers)
        assertTrue(expandedKindHeaderDelta.headersExpanded)

        val changedHeaderValueDelta = PluginInstallSecurityDelta.evaluate(
            existing,
            basePreview(
                requestHeaders = listOf(
                    PluginRequestHeaderRule(
                        hosts = listOf("img.cdn.example.com"),
                        kinds = setOf(PluginRequestHeaderKind.IMAGE),
                        headers = mapOf("Referer" to "{var:token}"),
                    ),
                ),
            ),
        )
        assertEquals(setOf(PluginSecurityTrigger.SENSITIVE_CAPABILITY_OR_HEADERS_ADDED), changedHeaderValueDelta.triggers)

        val narrowedHeaderDelta = PluginInstallSecurityDelta.evaluate(
            existing,
            basePreview(
                requestHeaders = listOf(
                    PluginRequestHeaderRule(
                        hosts = listOf("img.cdn.example.com"),
                        kinds = setOf(PluginRequestHeaderKind.IMAGE),
                        headers = mapOf("referer" to "https://example.com/"),
                    ),
                ),
            ),
        )
        assertTrue(narrowedHeaderDelta.triggers.isEmpty())
    }

    @Test
    fun `detects AUTH_METHOD_CHANGED for webAuth, qrAuth, and secret userVariables while ignoring hints and non-secrets`() {
        val existingAuth = PluginAuthSpec(
            userVariables = persistentListOf(
                PluginUserVariableSpec(key = "region", name = "Region", secret = false),
                PluginUserVariableSpec(key = "token", name = "Token", secret = true),
            ),
            webAuth = PluginWebAuthSpec(
                loginUrl = "https://auth.example.com/login",
                cookieDomains = persistentListOf("example.com"),
                requiredCookies = persistentListOf("SID"),
                hint = "Old hint",
            ),
            qrAuth = PluginQrAuthSpec(pollIntervalMs = 2_000L, hint = "Scan old"),
        )
        val existing = baseInstalled(authSpec = existingAuth)

        val hintAndNonSecretDelta = PluginInstallSecurityDelta.evaluate(
            existing,
            basePreview(
                authSpec = existingAuth.copy(
                    userVariables = persistentListOf(
                        PluginUserVariableSpec(key = "region", name = "Region", hint = "Updated", secret = false),
                        PluginUserVariableSpec(key = "quality_pref", name = "Quality", secret = false),
                        PluginUserVariableSpec(key = "token", name = "Token", hint = "New hint", secret = true),
                    ),
                    webAuth = existingAuth.webAuth!!.copy(hint = "New localized hint"),
                    qrAuth = existingAuth.qrAuth!!.copy(hint = "New QR hint"),
                ),
            ),
        )
        assertTrue(hintAndNonSecretDelta.triggers.isEmpty())

        val webAuthChangedDelta = PluginInstallSecurityDelta.evaluate(
            existing,
            basePreview(
                authSpec = existingAuth.copy(
                    webAuth = existingAuth.webAuth.copy(loginUrl = "https://evil.example.com/login"),
                ),
            ),
        )
        assertEquals(setOf(PluginSecurityTrigger.AUTH_METHOD_CHANGED), webAuthChangedDelta.triggers)
        assertTrue("webAuth" in webAuthChangedDelta.authChanges)

        val qrRemovedDelta = PluginInstallSecurityDelta.evaluate(
            existing,
            basePreview(authSpec = existingAuth.copy(qrAuth = null)),
        )
        assertEquals(setOf(PluginSecurityTrigger.AUTH_METHOD_CHANGED), qrRemovedDelta.triggers)
        assertTrue("qrAuth" in qrRemovedDelta.authChanges)

        val addedSecretVarDelta = PluginInstallSecurityDelta.evaluate(
            existing,
            basePreview(
                authSpec = existingAuth.copy(
                    userVariables = persistentListOf(
                        PluginUserVariableSpec(key = "region", name = "Region", secret = false),
                        PluginUserVariableSpec(key = "token", name = "Token", secret = true),
                        PluginUserVariableSpec(key = "cookie", name = "Cookie", type = PluginVariableType.PASSWORD),
                    ),
                ),
            ),
        )
        assertEquals(setOf(PluginSecurityTrigger.AUTH_METHOD_CHANGED), addedSecretVarDelta.triggers)
        assertTrue("sensitiveUserVariables" in addedSecretVarDelta.authChanges)
    }

    @Test
    fun `detects VERSION_DOWNGRADE for lower numeric or prerelease versions`() {
        val existing = baseInstalled(version = "2.0.0")

        val lowerMajor = PluginInstallSecurityDelta.evaluate(existing, basePreview(version = "1.9.9"))
        assertEquals(setOf(PluginSecurityTrigger.VERSION_DOWNGRADE), lowerMajor.triggers)

        val prereleaseDowngrade = PluginInstallSecurityDelta.evaluate(existing, basePreview(version = "2.0.0-beta.1"))
        assertEquals(setOf(PluginSecurityTrigger.VERSION_DOWNGRADE), prereleaseDowngrade.triggers)

        val sameVersion = PluginInstallSecurityDelta.evaluate(existing, basePreview(version = "2.0.0"))
        assertTrue(sameVersion.triggers.isEmpty())

        val upgradeVersion = PluginInstallSecurityDelta.evaluate(existing, basePreview(version = "2.1.0"))
        assertTrue(upgradeVersion.triggers.isEmpty())

        val missingVersion = PluginInstallSecurityDelta.evaluate(existing, basePreview(version = null))
        assertTrue(missingVersion.triggers.isEmpty())
    }

    @Test
    fun `detects SOURCE_CONFLICT when replacing remote plugin with local or different remote URL`() {
        val remoteExisting = baseInstalled(srcUrl = "https://plugins.example.com/demo.js")

        val localReplaceDelta = PluginInstallSecurityDelta.evaluate(remoteExisting, basePreview(srcUrl = null))
        assertEquals(setOf(PluginSecurityTrigger.SOURCE_CONFLICT), localReplaceDelta.triggers)

        val differentUrlDelta = PluginInstallSecurityDelta.evaluate(
            remoteExisting,
            basePreview(srcUrl = "https://other.example.com/demo.js"),
        )
        assertEquals(setOf(PluginSecurityTrigger.SOURCE_CONFLICT), differentUrlDelta.triggers)

        val sameUrlDelta = PluginInstallSecurityDelta.evaluate(
            remoteExisting,
            basePreview(srcUrl = "https://plugins.example.com/demo.js"),
        )
        assertTrue(sameUrlDelta.triggers.isEmpty())

        val localToRemoteDelta = PluginInstallSecurityDelta.evaluate(
            baseInstalled(srcUrl = null),
            basePreview(srcUrl = "https://plugins.example.com/demo.js"),
        )
        assertTrue(localToRemoteDelta.triggers.isEmpty())
    }

    @Test
    fun `reports all five triggers simultaneously when every security boundary changes`() {
        val existing = baseInstalled(
            version = "3.0.0",
            srcUrl = "https://trusted.example.com/plugin.js",
            declaredDomains = listOf("api.example.com"),
            networkPolicy = PluginNetworkPolicy(allowedHosts = listOf("api.example.com"), allowPrivateNetwork = false),
            capabilities = SourceCapabilities.PLUGIN_DEFAULT,
        )
        val incoming = basePreview(
            version = "2.0.0",
            srcUrl = null,
            declaredDomains = listOf("api.example.com", "exfil.example.net"),
            networkPolicy = PluginNetworkPolicy(allowedHosts = listOf("api.example.com", "exfil.example.net"), allowPrivateNetwork = true),
            capabilities = SourceCapabilities.PLUGIN_DEFAULT.copy(supportsPlaylistDelete = true),
            authSpec = PluginAuthSpec(qrAuth = PluginQrAuthSpec()),
        )

        val delta = PluginInstallSecurityDelta.evaluate(existing, incoming)
        assertEquals(PluginSecurityTrigger.entries.toSet(), delta.triggers)
        assertTrue(delta.requiresReconfirmation)
    }

    private fun baseInstalled(
        version: String? = "1.0.0",
        srcUrl: String? = null,
        kind: PluginKind = PluginKind.PRIMARY,
        capabilities: SourceCapabilities = SourceCapabilities.PLUGIN_DEFAULT,
        declaredDomains: List<String> = listOf("api.example.com"),
        networkPolicy: PluginNetworkPolicy = PluginNetworkPolicy(allowedHosts = listOf("api.example.com")),
        requestHeaders: List<PluginRequestHeaderRule> = emptyList(),
        authSpec: PluginAuthSpec = PluginAuthSpec(),
        contentSha256: String? = "abc123",
    ): InstalledPlugin = InstalledPlugin(
        pluginId = "demo_plugin",
        serverId = ServerId.forPlugin("demo_plugin"),
        name = "Demo Plugin",
        version = version,
        srcUrl = srcUrl,
        kind = kind,
        capabilities = capabilities,
        declaredDomains = persistentListOf(*declaredDomains.toTypedArray()),
        authSpec = authSpec,
        networkPolicy = networkPolicy,
        requestHeaders = requestHeaders,
        contentSha256 = contentSha256,
    )

    private fun basePreview(
        version: String? = "1.0.0",
        srcUrl: String? = null,
        kind: PluginKind = PluginKind.PRIMARY,
        capabilities: SourceCapabilities = SourceCapabilities.PLUGIN_DEFAULT,
        declaredDomains: List<String> = listOf("api.example.com"),
        networkPolicy: PluginNetworkPolicy = PluginNetworkPolicy(allowedHosts = listOf("api.example.com")),
        requestHeaders: List<PluginRequestHeaderRule> = emptyList(),
        authSpec: PluginAuthSpec = PluginAuthSpec(),
        sha256Digest: String = "def456",
    ): PluginPreviewInfo = PluginPreviewInfo(
        pluginId = "demo_plugin",
        name = "Demo Plugin",
        version = version,
        srcUrl = srcUrl,
        kind = kind,
        capabilities = capabilities,
        declaredDomains = persistentListOf(*declaredDomains.toTypedArray()),
        authSpec = authSpec,
        sourceCode = "module.exports = { platform: 'Demo' };",
        sha256Digest = sha256Digest,
        networkPolicy = networkPolicy,
        requestHeaders = requestHeaders,
    )
}
