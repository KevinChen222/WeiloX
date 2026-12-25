package com.amplayer.navidrome.automation.streaming

import com.amplayer.navidrome.core.automation.session.AdbAutomationScope
import com.amplayer.navidrome.core.automation.session.AdbAutomationSessionManager
import com.amplayer.navidrome.core.automation.session.MonotonicClock
import com.amplayer.navidrome.core.pluginruntime.pkg.PluginZipExtractor
import com.amplayer.navidrome.core.pluginruntime.security.PluginEncryptedFileStore
import com.amplayer.navidrome.core.pluginruntime.security.PluginSecretCipher
import com.amplayer.navidrome.core.source.InstalledPlugin
import com.amplayer.navidrome.core.source.InstalledPluginPackage
import com.amplayer.navidrome.core.source.PluginPackageFormat
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class AdbPluginExportStreamerTest {

    @Test
    fun exportsInstalledZipAndSingleJsArtifactsWithoutTouchingSecrets() = runBlocking {
        val rootDir = createTempPluginDir()
        try {
            val fileStore = PluginEncryptedFileStore(rootDir = rootDir, cipher = PassThroughCipher)
            val cookieSecret = "SUPER_SECRET_COOKIE_NEVER_EXPORTED"
            val userVarSecret = "SUPER_SECRET_USER_VAR_NEVER_EXPORTED"

            // Write encrypted secrets for both plugins — must never be exported.
            fileStore.writeEncryptedText("weilox.navidrome@home", "cookies.json", cookieSecret)
            fileStore.writeEncryptedText("weilox.navidrome@home", "user_vars.json", userVarSecret)
            fileStore.writeEncryptedText("demo.single", "cookies.json", cookieSecret)

            // Write versioned modular ZIP package files (`weilox.navidrome` @ rev-100-abc)
            val revZip = "rev-100-abc"
            val manifestRaw = """{"schemaVersion":1,"id":"weilox.navidrome","name":"Navidrome","version":"1.2.0","entry":"index.js","supportsMultiInstance":true}"""
            val indexJs = "module.exports = { platform: 'Navidrome', version: '1.2.0' };"
            val helperJs = "module.exports = { ping: () => 'pong' };"
            fileStore.writePlainText("packages/weilox.navidrome/$revZip/plugin.json", manifestRaw)
            fileStore.writePlainText("packages/weilox.navidrome/$revZip/index.js", indexJs)
            fileStore.writePlainText("packages/weilox.navidrome/$revZip/lib/helper.js", helperJs)
            fileStore.writePlainText(
                "packages/weilox.navidrome/$revZip/package_index.json",
                """{"entryModulePath":"index.js","modulePaths":["index.js","lib/helper.js","plugin.json"],"localeLangs":[],"fileCount":3}""",
            )

            // Write versioned single-JS plugin (`demo.single` @ rev-200-xyz) — even with remote srcUrl!
            val revJs = "rev-200-xyz"
            val singleJsCode = "module.exports = { platform: 'DemoSingle', version: '2.0.0' };"
            fileStore.writePlainText("scripts/demo.single/$revJs.js", singleJsCode)

            // Write registry.json pointing to active revisions
            fileStore.writePlainText(
                "registry.json",
                """
                {
                  "version": 1,
                  "packages": [
                    {
                      "packageId": "weilox.navidrome",
                      "name": "Navidrome",
                      "version": "1.2.0",
                      "packageFormat": "ZIP_PACKAGE",
                      "activeRevision": "$revZip"
                    },
                    {
                      "packageId": "demo.single",
                      "name": "DemoSingle",
                      "version": "2.0.0",
                      "srcUrl": "https://plugins.example.com/demo.js",
                      "packageFormat": "SINGLE_JS",
                      "activeRevision": "$revJs"
                    }
                  ],
                  "plugins": []
                }
                """.trimIndent(),
            )

            val fakePluginManager = object : AdbBackupStreamingExporterTest.FakePluginManagerForExport(
                plugins = listOf(
                    InstalledPlugin(
                        pluginId = "weilox.navidrome@home",
                        packageId = "weilox.navidrome",
                        instanceId = "home",
                        name = "Home Navidrome",
                        version = "1.2.0",
                        packageFormat = PluginPackageFormat.ZIP_PACKAGE,
                        supportsMultiInstance = true,
                    ),
                    InstalledPlugin(
                        pluginId = "demo.single",
                        packageId = "demo.single",
                        name = "DemoSingle",
                        version = "2.0.0",
                        srcUrl = "https://plugins.example.com/demo.js",
                        packageFormat = PluginPackageFormat.SINGLE_JS,
                    ),
                ),
            ) {
                override val installedPackages: StateFlow<ImmutableList<InstalledPluginPackage>> =
                    MutableStateFlow(
                        persistentListOf(
                            InstalledPluginPackage(
                                packageId = "weilox.navidrome",
                                name = "Navidrome",
                                version = "1.2.0",
                                packageFormat = PluginPackageFormat.ZIP_PACKAGE,
                                supportsMultiInstance = true,
                            ),
                            InstalledPluginPackage(
                                packageId = "demo.single",
                                name = "DemoSingle",
                                version = "2.0.0",
                                srcUrl = "https://plugins.example.com/demo.js",
                                packageFormat = PluginPackageFormat.SINGLE_JS,
                            ),
                        ),
                    )
            }

            val sessionManager = AdbAutomationSessionManager(MonotonicClock { 5_000L })
            sessionManager.startSession(setOf(AdbAutomationScope.PLUGIN_INSTALL))

            val streamer = AdbPluginExportStreamer(
                artifactSource = DiskInstalledPluginArtifactSource(fakePluginManager, fileStore),
                sessionManager = sessionManager,
            )

            // 1. Export modular .wlxplugin ZIP package
            val zipArtifact = streamer.resolveArtifact("weilox.navidrome")
            assertEquals("weilox.navidrome", zipArtifact.packageId)
            assertEquals("1.2.0", zipArtifact.version)
            assertEquals(AdbPluginExportStreamer.EXT_WLXPLUGIN, zipArtifact.fileExtension)
            assertEquals(AdbPluginExportStreamer.MIME_TYPE_ZIP, zipArtifact.mimeType)
            assertTrue(PluginZipExtractor.isZipBytes(zipArtifact.bytes))
            val extracted = PluginZipExtractor.extractFromZipBytes(zipArtifact.bytes)
            assertEquals("weilox.navidrome", extracted.manifest.id)
            assertEquals(indexJs, extracted.modules["index.js"])
            assertEquals(helperJs, extracted.modules["lib/helper.js"])
            val rawZipStr = zipArtifact.bytes.toString(Charsets.ISO_8859_1)
            assertFalse(rawZipStr.contains(cookieSecret))
            assertFalse(rawZipStr.contains(userVarSecret))

            val zipStreamOut = ByteArrayOutputStream()
            val writtenZip = streamer.writeArtifactToStream(zipArtifact, zipStreamOut)
            assertEquals(zipArtifact.bytes.size, writtenZip)
            assertArrayEquals(zipArtifact.bytes, zipStreamOut.toByteArray())

            // 2. Export single .js plugin (even URL-installed!)
            val jsArtifact = streamer.resolveArtifact("demo.single")
            assertEquals("demo.single", jsArtifact.packageId)
            assertEquals(AdbPluginExportStreamer.EXT_JS, jsArtifact.fileExtension)
            assertEquals(AdbPluginExportStreamer.MIME_TYPE_JAVASCRIPT, jsArtifact.mimeType)
            assertEquals(singleJsCode, jsArtifact.bytes.toString(Charsets.UTF_8))
            assertFalse(jsArtifact.bytes.toString(Charsets.UTF_8).contains(cookieSecret))

            // 3. MIME type inspection
            assertEquals(AdbPluginExportStreamer.MIME_TYPE_ZIP, streamer.resolveMimeType("weilox.navidrome"))
            assertEquals(AdbPluginExportStreamer.MIME_TYPE_JAVASCRIPT, streamer.resolveMimeType("demo.single"))
            assertEquals(AdbPluginExportStreamer.MIME_TYPE_OCTET_STREAM, streamer.resolveMimeType("../etc/passwd"))
        } finally {
            rootDir.deleteRecursively()
        }
    }

    @Test
    fun rejectsPathTraversalMalformedIdsUnknownPackagesAndUnauthorizedSessions() = runBlocking {
        val rootDir = createTempPluginDir()
        try {
            val fileStore = PluginEncryptedFileStore(rootDir = rootDir, cipher = PassThroughCipher)
            val emptyManager = AdbBackupStreamingExporterTest.FakePluginManagerForExport(emptyList())
            val sessionManager = AdbAutomationSessionManager(MonotonicClock { 5_000L })
            val streamer = AdbPluginExportStreamer(
                artifactSource = DiskInstalledPluginArtifactSource(emptyManager, fileStore),
                sessionManager = sessionManager,
            )

            // 1. Inactive session rejected
            try {
                streamer.resolveArtifact("weilox.navidrome")
                fail("Expected SecurityException for inactive session")
            } catch (e: SecurityException) {
                assertTrue(e.message.orEmpty().contains("session_inactive"))
            }

            // 2. Session without plugin_install or plugin_test_read rejected
            sessionManager.startSession(setOf(AdbAutomationScope.UI_READ_NAV, AdbAutomationScope.DIAGNOSTICS))
            try {
                streamer.resolveArtifact("weilox.navidrome")
                fail("Expected SecurityException for missing plugin scope")
            } catch (e: SecurityException) {
                assertTrue(e.message.orEmpty().contains("scope_denied"))
            }

            // 3. plugin_test_read is allowed for read-only export
            sessionManager.startSession(setOf(AdbAutomationScope.PLUGIN_TEST_READ))

            // 4. Path traversal and unsafe packageId inputs rejected
            val badIds = listOf(
                null,
                "",
                "   ",
                ".",
                "..",
                "../secrets/navidrome",
                "../../etc/passwd",
                "foo/bar",
                "foo\\bar",
                "weilox.navidrome@home",
                "weilox%2fnavidrome",
                ".leadingdot",
                "trailingdot.",
                "space id",
                "a".repeat(129),
            )
            for (badId in badIds) {
                try {
                    streamer.resolveArtifact(badId)
                    fail("Expected IllegalArgumentException for unsafe packageId: $badId")
                } catch (e: IllegalArgumentException) {
                    assertTrue(e.message.orEmpty().contains("invalid_package_id"))
                }
            }

            // 5. Unknown installed packageId throws FileNotFoundException (404)
            try {
                streamer.resolveArtifact("nonexistent.plugin")
                fail("Expected FileNotFoundException for unknown packageId")
            } catch (e: FileNotFoundException) {
                assertTrue(e.message.orEmpty().contains("plugin_not_found"))
            }
        } finally {
            rootDir.deleteRecursively()
        }
    }

    private fun createTempPluginDir(): File =
        File(System.getProperty("java.io.tmpdir"), "adb-plugin-export-test-${System.nanoTime()}").apply {
            mkdirs()
        }

    private object PassThroughCipher : PluginSecretCipher {
        override fun encrypt(plaintext: String): String = plaintext
        override fun decrypt(ciphertext: String): String = ciphertext
    }
}
