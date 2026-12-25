package com.amplayer.navidrome.automation.streaming

import com.amplayer.navidrome.backup.AmPlayerBackupPayload
import com.amplayer.navidrome.backup.BackupManager
import com.amplayer.navidrome.backup.BackupPluginInstanceConfig
import com.amplayer.navidrome.backup.BackupSectionSelection
import com.amplayer.navidrome.backup.BackupServerEndpoint
import com.amplayer.navidrome.backup.BackupServerProfile
import com.amplayer.navidrome.core.model.AuthMode
import com.amplayer.navidrome.core.model.EndpointRouteMode
import com.amplayer.navidrome.core.model.EndpointTlsMode
import com.amplayer.navidrome.core.model.ServerEndpoint
import com.amplayer.navidrome.core.model.ServerKind
import com.amplayer.navidrome.core.source.PluginBackupEntry
import com.amplayer.navidrome.core.source.PluginEndpointListCodec
import com.amplayer.navidrome.core.source.PluginEndpointListConfig
import com.amplayer.navidrome.core.source.PluginKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class AdbBackupRedactionGuardTest {

    @Test
    fun encodeSanitizedAndVerifyStripsAllCredentialsAcrossServersPluginsUrlsAndNestedJson() {
        val serverPassword = "SERVER_PLAIN_PASSWORD_999"
        val urlEmbeddedPass = "URL_USERINFO_PASS_888"
        val urlQueryApiKey = "URL_QUERY_API_KEY_777"
        val pluginPassword = "PLUGIN_SELF_HOSTED_PASS_666"
        val pluginApiKey = "PLUGIN_SELF_HOSTED_API_KEY_555"
        val leakedCookie = "SID=LEAKED_COOKIE_VALUE_444"
        val leakedToken = "eyJhbGciOiJIUzI1NiJ9.LEAKED_TOKEN_333"
        val leakedEnvStorage = "ENV_STORAGE_SECRET_222"
        val leakedUserVars = "USER_VARS_SECRET_111"
        val bearerSecret = "Bearer super_secret_bearer_token_000"
        val tlsPin = List(32) { "AB" }.joinToString(":")

        val endpointConfig = PluginEndpointListConfig(
            routeMode = EndpointRouteMode.PREFER_PINNED,
            preferredEndpointId = "ep-1",
            endpoints = listOf(
                ServerEndpoint(
                    id = "ep-1",
                    label = "Home NAS",
                    url = "https://alice:$urlEmbeddedPass@nas.example.com:4533/navidrome?apiKey=$urlQueryApiKey&v=1.16.1",
                    enabled = true,
                    allowInsecureHttp = false,
                    tlsMode = EndpointTlsMode.PINNED_SHA256,
                    pinnedCertSha256 = tlsPin,
                ),
            ),
        )

        val payload = AmPlayerBackupPayload(
            schemaVersion = AmPlayerBackupPayload.CURRENT_SCHEMA_VERSION,
            exportedAtEpochMs = 1_750_000_000_000L,
            includedSections = setOf(
                BackupSectionSelection.SECTION_APPEARANCE_AND_PREFS,
                BackupSectionSelection.SECTION_LOCAL_FOLDERS,
                BackupSectionSelection.SECTION_PLUGINS,
            ),
            themeModeName = "OLED_BLACK",
            servers = listOf(
                BackupServerProfile(
                    id = "legacy-subsonic-1",
                    name = "Legacy NAS",
                    primaryUrl = "https://alice:$urlEmbeddedPass@legacy.example.com?p=$serverPassword",
                    username = "alice",
                    authModeName = AuthMode.SUBSONIC_TOKEN_SALT.name,
                    kindName = ServerKind.SUBSONIC.name,
                    isActive = true,
                    credential = serverPassword,
                    endpoints = listOf(
                        BackupServerEndpoint(
                            id = "ep-legacy",
                            url = "https://alice:$urlEmbeddedPass@legacy.example.com?token=$leakedToken",
                        ),
                    ),
                ),
                BackupServerProfile(
                    id = "local:music",
                    name = "Local FLAC",
                    primaryUrl = "content://com.android.externalstorage.documents/tree/primary%3AMusic",
                    username = "local",
                    authModeName = AuthMode.SUBSONIC_TOKEN_SALT.name,
                    kindName = ServerKind.LOCAL_FOLDER.name,
                    isActive = false,
                    credential = null,
                ),
            ),
            plugins = listOf(
                PluginBackupEntry(
                    pluginId = "weilox.navidrome@home",
                    packageId = "weilox.navidrome",
                    instanceId = "home",
                    instanceName = "Home Navidrome",
                    supportsMultiInstance = true,
                    name = "Home Navidrome",
                    version = "1.0.0",
                    enabled = true,
                    kind = PluginKind.PRIMARY,
                    localScriptSource = "module.exports = { platform: 'navidrome', tokenField: 'ok' };",
                ),
            ),
            pluginInstanceConfigs = listOf(
                BackupPluginInstanceConfig(
                    pluginId = "weilox.navidrome@home",
                    packageId = "weilox.navidrome",
                    instanceId = "home",
                    instanceName = "Home Navidrome",
                    endpointListJson = PluginEndpointListCodec.encode(endpointConfig),
                    nonSecretVariables = mapOf(
                        "username" to "alice",
                        "authMode" to "token",
                        "cookie" to leakedCookie,
                        "accessToken" to leakedToken,
                        "env.storage" to leakedEnvStorage,
                        "userVariables" to leakedUserVars,
                        "notes" to bearerSecret,
                    ),
                    selfHostedCredentials = mapOf(
                        "password" to pluginPassword,
                        "apiKey" to pluginApiKey,
                    ),
                ),
            ),
        )

        val encoded = AdbBackupRedactionGuard.encodeSanitizedAndVerify(payload)

        val allForbiddenSecrets = listOf(
            serverPassword,
            urlEmbeddedPass,
            urlQueryApiKey,
            pluginPassword,
            pluginApiKey,
            leakedCookie,
            leakedToken,
            leakedEnvStorage,
            leakedUserVars,
            "super_secret_bearer_token_000",
        )
        for (secret in allForbiddenSecrets) {
            assertFalse("Secret '$secret' must NEVER appear in ADB backup JSON", encoded.contains(secret))
        }

        // Non-sensitive metadata & static plugin code remain intact and decodable.
        val decoded = BackupManager.decode(encoded).getOrThrow()
        assertEquals(AmPlayerBackupPayload.CURRENT_SCHEMA_VERSION, decoded.schemaVersion)
        assertEquals("OLED_BLACK", decoded.themeModeName)
        assertEquals(1, decoded.servers.size)
        assertEquals("local:music", decoded.servers.single().id)
        assertTrue(decoded.servers.single().isActive)
        assertEquals(null, decoded.servers.single().credential)

        val restoredCfg = decoded.pluginInstanceConfigs.single()
        assertTrue(restoredCfg.selfHostedCredentials.isEmpty())
        assertEquals(mapOf("username" to "alice", "authMode" to "token"), restoredCfg.nonSecretVariables)
        val decodedEndpoints = PluginEndpointListCodec.decodeOrNull(restoredCfg.endpointListJson)!!
        assertEquals("https://nas.example.com:4533/navidrome?v=1.16.1", decodedEndpoints.endpoints.single().url)
        assertEquals(tlsPin, decodedEndpoints.endpoints.single().pinnedCertSha256)
        assertTrue(decoded.plugins.single().localScriptSource.orEmpty().contains("platform: 'navidrome'"))
    }

    @Test
    fun verifyZeroCredentialLeakageFailsClosedOnResidualSecrets() {
        val violatingJsonSamples = listOf(
            """{"schemaVersion":6,"servers":[{"id":"s1","credential":"leak-pass"}]}""",
            """{"schemaVersion":6,"pluginInstanceConfigs":[{"pluginId":"p","selfHostedCredentials":{"password":"leak"}}]}""",
            """{"schemaVersion":6,"pluginInstanceConfigs":[{"pluginId":"p","nonSecretVariables":{"cookie":"SID=abc"}}]}""",
            """{"schemaVersion":6,"pluginInstanceConfigs":[{"pluginId":"p","nonSecretVariables":{"env.storage":"secret"}}]}""",
            """{"schemaVersion":6,"pluginInstanceConfigs":[{"pluginId":"p","nonSecretVariables":{"userVariables":"secret"}}]}""",
            """{"schemaVersion":6,"pluginInstanceConfigs":[{"pluginId":"p","nonSecretVariables":{"apiKey":"k-123"}}]}""",
            """{"schemaVersion":6,"servers":[{"id":"s1","primaryUrl":"https://user:pass@example.com"}]}""",
            """{"schemaVersion":6,"servers":[{"id":"s1","primaryUrl":"https://example.com?token=abc12345"}]}""",
            """{"schemaVersion":6,"note":"Bearer abcdefgh12345678"}""",
        )

        for (sample in violatingJsonSamples) {
            try {
                AdbBackupRedactionGuard.verifyZeroCredentialLeakage(sample)
                fail("Expected BackupRedactionViolationException for sample: $sample")
            } catch (_: BackupRedactionViolationException) {
                // Expected fail-closed rejection.
            }
        }
    }
}
